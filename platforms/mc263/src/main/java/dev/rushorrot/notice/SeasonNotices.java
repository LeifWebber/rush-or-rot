package dev.rushorrot.notice;

import dev.rushorrot.RulesVersion;
import dev.rushorrot.core.record.ModVersions;
import dev.rushorrot.core.record.SeasonEdition;
import dev.rushorrot.round.RoundSession;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * The two chat lines that tell a joining player the server opened a new season because the mod's rules changed
 * (docs/plan/赛季与版本升级.md, section 4). Like the dusk pact's lessons they open with a white "系统：", the rest gray;
 * the second line's "这里" opens the season's own section of the rules sheet.
 */
public final class SeasonNotices {
    /** The clickable word of the second line. */
    public static final String LINK = "这里";
    /** Vanilla's look of a web link in chat: an underlined colour of its own, here aqua. */
    public static final Style LINK_STYLE = Notices.BODY.withColor(ChatFormatting.AQUA).withUnderlined(true);

    private SeasonNotices() {}

    /** The lines told of {@code edition}'s season: its mod release and number, then a link to the rules it runs on. */
    public static List<Component> lines(SeasonEdition edition) {
        var opened = Notices.format("**系统：**「怪猎速通」模组已经升级到 v" + Notices.plain(ModVersions.release(edition.modVersion()))
                + "，自动开启第 " + edition.season() + " 赛季");
        var link = Component.literal(LINK).setStyle(LINK_STYLE
                .withClickEvent(new ClickEvent.OpenUrl(RulesVersion.url(edition.rulesVersion())))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(RulesVersion.linkHover(edition.rulesVersion())))));
        var rules = Component.empty().append(Notices.format("**系统：**该版本的模组规则可见")).append(link);
        return List.of(opened, rules);
    }

    /** How one attempt to tell a player ended. */
    enum Attempt {
        /** Told, and the notice marked seen (or the mark failed, logged: they may be told again on a later join). */
        SENT,
        /** Nothing to tell: no season the rules opened, or the player was already told. */
        NOT_DUE,
        /** The player is no longer on the server. */
        LEFT,
        /** The round session is not open (still opening after a start, or failed): it could not be asked. */
        UNAVAILABLE,
        /** The records could not be read; logged, and the next join tries again. */
        FAILED
    }

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("ror-season-notice");
    private static final Map<MinecraftServer, NoticeRetries> RETRIES = new IdentityHashMap<>();

    /**
     * On {@code player}'s join: they are told of the latest season once, when the server opened it automatically and they
     * have not been told yet. While the session cannot answer (it is still opening after a start), the attempt is made
     * again every five seconds for two minutes, until the player leaves ({@link #tick}).
     */
    public static void joined(MinecraftServer server, ServerPlayer player) {
        RETRIES.computeIfAbsent(server, ignored -> new NoticeRetries()).joined(player.getUUID(), System.nanoTime());
    }

    /** Each server tick: makes the attempts due, for players still on the server. */
    public static void tick(MinecraftServer server, RoundSession session) {
        var retries = RETRIES.get(server);
        if (retries == null) return;
        for (var due : retries.due(System.nanoTime())) {
            var player = server.getPlayerList().getPlayer(due.player());
            if (player == null) { retries.settled(due); continue; }
            attempt(session, player).whenComplete((result, error) -> {
                if (result == Attempt.UNAVAILABLE) retries.unavailable(due, System.nanoTime());
                else retries.settled(due);
            });
        }
    }

    public static void stop(MinecraftServer server) { RETRIES.remove(server); }

    /**
     * One attempt to tell {@code player}: whether it is due is read on the session's IO thread, without marking anything;
     * back on the main thread, a player still online is sent the lines and only then is the notice marked seen. Completes
     * on the main thread with whether the lines were sent; a player who left in the meantime is not told.
     */
    public static CompletableFuture<Boolean> greet(RoundSession session, ServerPlayer player) {
        return attempt(session, player).thenApply(result -> result == Attempt.SENT);
    }

    static CompletableFuture<Attempt> attempt(RoundSession session, ServerPlayer player) {
        if (!present(player)) return CompletableFuture.completedFuture(Attempt.LEFT);
        if (session.state() != RoundSession.State.OPEN) return CompletableFuture.completedFuture(Attempt.UNAVAILABLE);
        UUID id = player.getUUID();
        return session.records().seasonNoticeDue(id).handle((edition, error) -> {
            if (error != null) {
                if (session.state() != RoundSession.State.OPEN) return CompletableFuture.completedFuture(Attempt.UNAVAILABLE);
                LOGGER.warn("读取赛季开启通知失败，玩家下次进服时再试：{}", error.getMessage(), error);
                return CompletableFuture.completedFuture(Attempt.FAILED);
            }
            if (edition.isEmpty()) return CompletableFuture.completedFuture(Attempt.NOT_DUE);
            if (!present(player)) return CompletableFuture.completedFuture(Attempt.LEFT);
            for (var line : lines(edition.get())) player.sendSystemMessage(line);
            return session.records().markSeasonNoticeSeen(edition.get().season(), id).handle((marked, failure) -> {
                if (failure != null) LOGGER.warn("记录玩家 {} 已看过第 {} 赛季开启通知失败，下次进服可能再发一次：{}",
                        player.getGameProfile().name(), edition.get().season(), failure.getMessage(), failure);
                return Attempt.SENT;
            });
        }).thenCompose(attempt -> attempt);
    }

    private static boolean present(ServerPlayer player) {
        return player.connection != null && player.connection.isAcceptingMessages()
                && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }
}
