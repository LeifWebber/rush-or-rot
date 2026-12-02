package dev.hardrush.record;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.hardrush.core.book.HistoryBookComposer;
import dev.hardrush.core.record.LibraryText;
import dev.hardrush.core.record.ParticipantProfile;
import dev.hardrush.dialog.DialogClicks;
import dev.hardrush.record.HistoryPages.Page;
import dev.hardrush.round.RoundSession;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * The camp's history desk (战绩台, issue #10): native dialogs a vanilla client opens by right-clicking the desk. Every
 * page is read afresh when it opens, from {@link RoundSession}'s bounded queries, and drawn from {@link HistoryPages}.
 *
 * <p>Buttons answer through {@link DialogClicks}, never a command. A click is a request: any client can send any
 * path, so every one is parsed and bounded again, and a book claim goes through the same checks as the command. Only
 * a player's latest request may answer: an older read finishing late, or one whose dialog was closed or whose
 * connection was replaced, shows nothing.
 *
 * <p>Pages keep the screen while the next one loads ({@link DialogAction#NONE}), so the rules link returns to the card
 * after the client's link confirmation. Closing is a request too, answered with a clear.
 */
public final class HistoryDialog {
    static final String ACTIONS = "history";
    private static final int WIDTH = 300;
    private static final int BUTTON = 148;
    private static final int MAX_PAGE = 100_000;
    private static final String UNKNOWN = "这名玩家";
    /** Each player's latest request still loading; an answer whose request is no longer here is dropped. */
    private static final Map<UUID, Request> PENDING = new HashMap<>();
    private static Function<MinecraftServer, RoundSession> sessions;

    /** Told apart by identity: two requests on one connection are still two requests. */
    private static final class Request {
        final ServerGamePacketListenerImpl connection;
        Request(ServerGamePacketListenerImpl connection) { this.connection = connection; }
    }
    /** A page with the saved skins its faces are drawn from. */
    private record Shown(Page page, Map<UUID, ParticipantProfile> skins) {}

    static { DialogClicks.register(ACTIONS, HistoryDialog::clicked); }

    private HistoryDialog() {}

    public static void install(Function<MinecraftServer, RoundSession> roundSessions) { sessions = roundSessions; }

    /** The first page: the reigning champion and the head of the fastest board. */
    public static void open(ServerPlayer player) { load(player, "home", HistoryDialog::home); }

    /**
     * {@code target}'s career page, for any player who ever entered a round (or none, which says so). Shared with
     * other entrances that show a player's record; its back button leads to the desk's first page.
     */
    public static void openCareer(ServerPlayer viewer, UUID target) {
        load(viewer, "career/" + target, session -> career(session, viewer, target));
    }

    // ---- Clicks ---------------------------------------------------------------------------------------------------

    private static void clicked(ServerPlayer player, String path) {
        var parts = path.split("/", -1);
        switch (parts[0]) {
            case "close" -> { PENDING.remove(player.getUUID()); clear(player); }
            case "home" -> open(player);
            case "board" -> number(parts, 1).ifPresentOrElse(page -> load(player, path, s -> board(s, page)), () -> open(player));
            case "rounds" -> number(parts, 1).ifPresentOrElse(page -> load(player, path, s -> rounds(s, page)), () -> open(player));
            case "career" -> {
                if (parts.length == 2 && parts[1].equals("self")) openCareer(player, player.getUUID());
                else uuid(parts, 1).ifPresentOrElse(id -> openCareer(player, id), () -> open(player));
            }
            case "round" -> {
                var id = uuid(parts, 1);
                var back = number(parts, 2);
                if (parts.length == 3 && id.isPresent() && back.isPresent()) load(player, path, s -> card(s, id.get(), back.get()));
                else open(player);
            }
            case "roster", "volumes" -> {
                var id = uuid(parts, 1);
                var page = number(parts, 2);
                var back = number(parts, 3);
                if (parts.length != 4 || id.isEmpty() || page.isEmpty() || back.isEmpty()) { open(player); return; }
                load(player, path, parts[0].equals("roster") ? s -> roster(s, id.get(), page.get(), back.get())
                        : s -> volumes(s, id.get(), page.get(), back.get()));
            }
            case "book" -> {
                var id = uuid(parts, 1);
                var volume = number(parts, 2);
                if (parts.length != 3 || id.isEmpty() || volume.isEmpty()) { open(player); return; }
                // The answer belongs on the action bar and in the inventory, which the dialog would cover.
                PENDING.remove(player.getUUID());
                clear(player);
                dev.hardrush.round.RoundRuntime.manualBook(player, id.get(), volume.get());
            }
            default -> open(player);
        }
    }

    // ---- Loading --------------------------------------------------------------------------------------------------

    /** Reads a page and shows it if this is still the player's latest request; a failed read offers to retry {@code path}. */
    private static void load(ServerPlayer player, String path, Function<RoundSession, CompletableFuture<Shown>> read) {
        var session = sessions == null ? null : sessions.apply(player.level().getServer());
        var request = new Request(player.connection);
        PENDING.put(player.getUUID(), request);
        CompletableFuture<Shown> future;
        try {
            future = session == null ? CompletableFuture.failedFuture(new IllegalStateException("比赛模式未启用")) : read.apply(session);
        } catch (RuntimeException invalid) {
            future = CompletableFuture.failedFuture(invalid);
        }
        future.whenComplete((shown, error) -> {
            if (!PENDING.remove(player.getUUID(), request)) return;
            if (player.connection != request.connection || !request.connection.isAcceptingMessages()
                    || player.level().getServer().getPlayerList().getPlayer(player.getUUID()) != player) return;
            send(player, error == null ? dialog(shown.page(), shown.skins()) : dialog(HistoryPages.failure(path), Map.of()));
        });
    }

    private static CompletableFuture<Shown> home(RoundSession session) {
        var champion = session.currentChampion();
        var leaders = session.leaderboard(HistoryPages.HOME_LEADERS, 0);
        return champion.thenCombine(leaders, HistoryPages::home).thenCompose(page -> faces(session, page));
    }

    private static CompletableFuture<Shown> board(RoundSession session, int page) {
        return session.leaderboardSize().thenCompose(total -> {
            int pages = LibraryText.pages(total, HistoryPages.BOARD_PAGE);
            int at = LibraryText.clampPage(page, total, HistoryPages.BOARD_PAGE);
            return session.leaderboard(HistoryPages.BOARD_PAGE, (at - 1) * HistoryPages.BOARD_PAGE)
                    .thenApply(rows -> HistoryPages.board(rows, at, pages));
        }).thenCompose(shown -> faces(session, shown));
    }

    private static CompletableFuture<Shown> rounds(RoundSession session, int page) {
        return session.historyPage(HistoryPages.ROUNDS_PAGE, page).thenCompose(found -> session.winners(found.rounds())
                .thenApply(winners -> HistoryPages.rounds(found.page(), found.rounds(), found.more(), winners)))
                .thenCompose(shown -> faces(session, shown));
    }

    private static CompletableFuture<Shown> card(RoundSession session, UUID round, int back) {
        return session.history(round).thenCompose(found -> {
            if (found.isEmpty()) return CompletableFuture.completedFuture(new Shown(missing(back), Map.of()));
            var history = found.get();
            var highlights = session.highlights(round);
            var count = session.participantCount(round);
            var winners = session.winners(List.of(history));
            return CompletableFuture.allOf(highlights, count, winners).thenCompose(ignored -> faces(session, HistoryPages.card(history,
                    Optional.ofNullable(winners.join().get(round)), highlights.join(), count.join(), back)));
        });
    }

    private static CompletableFuture<Shown> roster(RoundSession session, UUID round, int page, int back) {
        var found = session.history(round);
        var count = session.participantCount(round);
        return CompletableFuture.allOf(found, count).thenCompose(ignored -> {
            var history = found.join();
            long total = count.join();
            if (history.isEmpty()) return CompletableFuture.completedFuture(new Shown(missing(back), Map.of()));
            int pages = LibraryText.pages(total, HistoryPages.ROSTER_PAGE);
            int at = LibraryText.clampPage(page, total, HistoryPages.ROSTER_PAGE);
            var rows = session.participants(round, HistoryPages.ROSTER_PAGE, (at - 1) * HistoryPages.ROSTER_PAGE);
            // Faces as each player entered this round.
            var skins = session.participantProfiles(round);
            return rows.thenCombine(skins, (list, profiles) -> {
                var byPlayer = new HashMap<UUID, ParticipantProfile>();
                for (var profile : profiles) byPlayer.put(profile.playerId(), profile);
                return new Shown(HistoryPages.roster(history.get(), list, at, pages, back), byPlayer);
            });
        });
    }

    private static CompletableFuture<Shown> volumes(RoundSession session, UUID round, int page, int back) {
        var found = session.history(round);
        var count = session.participantCount(round);
        return found.thenCombine(count, (history, total) -> {
            if (history.isEmpty()) return new Shown(missing(back), Map.of());
            int volumes = HistoryBookComposer.volumeCount(Math.min(total,
                    (long) HistoryBookComposer.MAX_VOLUMES * HistoryBookComposer.PARTICIPANTS_PER_VOLUME));
            int at = LibraryText.clampPage(page, volumes, HistoryPages.VOLUMES_PAGE);
            return new Shown(HistoryPages.volumes(history.get(), volumes, at, back), Map.of());
        });
    }

    private static CompletableFuture<Shown> career(RoundSession session, ServerPlayer viewer, UUID target) {
        var online = viewer.level().getServer().getPlayerList().getPlayer(target);
        String name = online == null ? UNKNOWN : online.getScoreboardName();
        return session.career(target).thenCompose(found -> faces(session, HistoryPages.career(target, name, found)));
    }

    private static Page missing(int back) {
        return new Page("战绩台", List.of(new HistoryPages.Block(List.of(new HistoryPages.Line(List.of(
                new HistoryPages.Text("没有找到这一轮的记录", HistoryPages.Look.WARNING)))))),
                List.of(new HistoryPages.Button("返回", new HistoryPages.Go("rounds/" + back))));
    }

    /** The page with the latest saved skin of every face on it. */
    private static CompletableFuture<Shown> faces(RoundSession session, Page page) {
        var ids = new LinkedHashSet<UUID>();
        for (var block : page.blocks()) for (var line : block.lines()) for (var span : line.spans())
            if (span instanceof HistoryPages.Face face) ids.add(face.id());
        if (ids.isEmpty()) return CompletableFuture.completedFuture(new Shown(page, Map.of()));
        return session.latestProfiles(ids).thenApply(skins -> new Shown(page, skins));
    }

    // ---- Drawing --------------------------------------------------------------------------------------------------

    /** The native dialog for {@code page}; faces without a saved skin get the default one. */
    public static MultiActionDialog dialog(Page page, Map<UUID, ParticipantProfile> skins) {
        var body = new ArrayList<DialogBody>();
        for (var block : page.blocks()) {
            var text = Component.empty();
            for (int i = 0; i < block.lines().size(); i++) {
                if (i > 0) text.append("\n");
                for (var span : block.lines().get(i).spans()) text.append(span(span, skins));
            }
            body.add(new PlainMessage(text, WIDTH));
        }
        var buttons = page.buttons().stream().map(HistoryDialog::button).toList();
        var common = new CommonDialogData(Component.literal(page.title()), Optional.of(Component.literal("战绩台")), true, false,
                DialogAction.NONE, body, List.of());
        var close = new ActionButton(new CommonButtonData(Component.literal("关闭"), BUTTON),
                Optional.of(new StaticAction(DialogClicks.click(ACTIONS, "close"))));
        return new MultiActionDialog(common, buttons, Optional.of(close), 2);
    }

    private static ActionButton button(HistoryPages.Button button) {
        ClickEvent click = switch (button.action()) {
            case HistoryPages.Go go -> DialogClicks.click(ACTIONS, go.path());
            case HistoryPages.Open open -> new ClickEvent.OpenUrl(URI.create(open.url()));
        };
        return new ActionButton(new CommonButtonData(Component.literal(button.label()), BUTTON), Optional.of(new StaticAction(click)));
    }

    private static MutableComponent span(HistoryPages.Span span, Map<UUID, ParticipantProfile> skins) {
        return switch (span) {
            case HistoryPages.Face face -> Component.object(new PlayerSprite(profile(face.id(), face.name(), skins.get(face.id())), true));
            case HistoryPages.Link link -> Component.literal(link.text()).withStyle(Style.EMPTY.applyFormats(ChatFormatting.AQUA, ChatFormatting.UNDERLINE)
                    .withClickEvent(new ClickEvent.OpenUrl(URI.create(link.url()))));
            case HistoryPages.Text text -> Component.literal(text.text()).withStyle(switch (text.look()) {
                case PLAIN -> Style.EMPTY;
                case HEADING -> Style.EMPTY.applyFormats(ChatFormatting.GOLD, ChatFormatting.BOLD);
                case KEY -> Style.EMPTY.applyFormat(ChatFormatting.YELLOW);
                case ASIDE -> Style.EMPTY.applyFormat(ChatFormatting.GRAY);
                case WARNING -> Style.EMPTY.applyFormat(ChatFormatting.RED);
            });
        };
    }

    /**
     * A resolved profile wearing the saved skin, so the client fetches only the skin image and never asks Mojang who
     * this is. Without a saved skin the client draws the default skin for {@code id}.
     */
    private static ResolvableProfile profile(UUID id, String name, ParticipantProfile skin) {
        var textures = skin == null || skin.skinValue() == null ? ImmutableMultimap.<String, Property>of()
                : ImmutableMultimap.of("textures", new Property("textures", skin.skinValue(), skin.skinSignature()));
        return ResolvableProfile.createResolved(new GameProfile(id, profileName(name), new PropertyMap(textures)));
    }

    /** The profile codec takes at most 16 characters, none of them spaces or controls. */
    private static String profileName(String name) {
        var out = new StringBuilder();
        name.chars().filter(c -> c > 32 && c < 127).limit(16).forEach(c -> out.append((char) c));
        return out.isEmpty() ? "player" : out.toString();
    }

    // ---- Helpers --------------------------------------------------------------------------------------------------

    private static void send(ServerPlayer player, MultiActionDialog dialog) {
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
    }

    private static void clear(ServerPlayer player) { player.connection.send(ClientboundClearDialogPacket.INSTANCE); }

    private static Optional<Integer> number(String[] parts, int index) {
        if (index >= parts.length || !parts[index].matches("[1-9][0-9]{0,5}")) return Optional.empty();
        int value = Integer.parseInt(parts[index]);
        return value <= MAX_PAGE ? Optional.of(value) : Optional.empty();
    }

    private static Optional<UUID> uuid(String[] parts, int index) {
        if (index >= parts.length) return Optional.empty();
        try { return Optional.of(UUID.fromString(parts[index])); } catch (IllegalArgumentException invalid) { return Optional.empty(); }
    }
}
