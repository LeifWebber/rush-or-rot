package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.DialogStamps;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.pack.StandData;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.ItemLooks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;

/**
 * A person stand marker's settings (design 自定义假人 6.2), opened by sneaking and right-clicking a custom figure's,
 * an author's or a co-author's marker: who a figure shows, how every styled stand looks at people, whether it can be
 * hit, its pose and its gear, and a figure's page. What it saves is the marker's own {@link StandData}, so any builder
 * of the draft may change it, as they may move or break the marker.
 *
 * <p>As the lobby info dialog: leaving a page by any button but "不保存" saves it first, Esc included, and saves only
 * the boxes changed from what the page showed when it was opened; a value that cannot be kept brings the page back as
 * typed with the reason in red. What somebody else saved meanwhile is never undone: a box both changed, or a page
 * somebody else saved, brings the page back with what is saved now ({@link SaveOutcome#STALE}). The marker is found again by its UUID at every click, and must still be a marker of the same function
 * in the same draft; a marker gone meanwhile is told, never an error.
 *
 * <p>A figure's player is looked for when its player name is saved (design 3): among the draft's participants first,
 * then Mojang ({@link ProfileLookup}); the UUID found is kept on the marker. An offline server's UUIDs are its own,
 * so there nothing is kept and the camp goes by the name.
 */
final class StandDialog {
    static final String ACTIONS = "stand";
    static final String GONE = "这个标记已经不在了";
    private static final DialogStamps STAMPS = new DialogStamps(ACTIONS);
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    /** Every slot of {@link StandStyle#gear}, in its order. */
    private static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET,
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND);

    static { DialogClicks.registerWithPayload(ACTIONS, StandDialog::clicked); }

    /**
     * Figures whose player is being asked of Mojang, as marker UUID and lower-case player name: a second save of the
     * same name while the first answer is on its way asks nothing more. Server thread only.
     */
    private static final Set<String> ASKING = new HashSet<>();

    /**
     * One player's dialog: the marker it edits and what its pages showed when they were opened, the base a save is
     * judged against ({@link SaveOutcome}). A page brought back refused keeps its base.
     */
    private static final class Session {
        final String draftId;
        final UUID marker;
        final LobbyFunction function;
        StandForm shown;
        PageForm pageShown;

        Session(String draftId, UUID marker, LobbyFunction function) { this.draftId = draftId; this.marker = marker; this.function = function; }
    }

    /** A marker found again: still there, still the same function's, still in the session's draft. */
    private record Found(ArmorStand stand, MarkerSpec spec) {}

    private StandDialog() {}

    /** Opens the settings of {@code stand}, a styled marker the builder {@code player} clicked in their draft. */
    static void open(Workshop workshop, ServerPlayer player, ArmorStand stand, MarkerSpec spec) {
        var draft = workshop.buildingIn(player).orElse(null);
        if (draft == null) { Notices.refuse(player, "只能在草稿里设置这个标记"); return; }
        // The client shows one screen: a chest left open underneath would keep answering clicks nobody sees.
        if (ButtonMenu.isMenu(player)) player.closeContainer();
        var session = new Session(draft.id(), stand.getUUID(), spec.function());
        SESSIONS.put(player.getUUID(), session);
        settings(workshop, player, session, null, null, null);
    }

    /** The player left the server: their dialog answers nothing any more. */
    static void forget(ServerPlayer player) {
        SESSIONS.remove(player.getUUID());
        STAMPS.forget(player);
    }

    // ---- Pages ---------------------------------------------------------------------------------------------------

    /** The settings page, as saved or as {@code typed}; {@code told}: what the last click did, {@code error}: why it was refused. */
    private static void settings(Workshop workshop, ServerPlayer player, Session session, StandForm typed, String told, String error) {
        var found = find(workshop, player, session);
        if (found == null) { gone(player, session); return; }
        var data = StandData.of(found.stand());
        if (typed == null) session.shown = StandForm.of(data);
        var form = typed == null ? session.shown : typed;
        boolean figure = session.function == LobbyFunction.FIGURE_SLOT;
        var who = figure ? found(data.who(), ProfileLookup.of(player.level().getServer()).identifies())
                : Toolkit.creditText(player, found.stand(), session.function);
        if (told != null) who = who == null ? told : told + "\n" + who;
        show(player, StandPages.settings(ACTIONS, new StandPages.Settings(session.function, form, who,
                StandForm.worn(data.style(), session.function), figure ? data.who().page() : null, error)));
    }

    /** Whether a figure's player was found, for its settings page. */
    private static String found(Credit who, boolean identifies) {
        if (who.account() == null) return "没填游戏 ID：显示默认皮肤";
        if (!identifies) return "离线服务器：营地按游戏 ID " + who.account() + " 去取正版皮肤";
        return who.id() != null ? "已找到玩家 " + who.account() : "还没找到玩家 " + who.account() + "：保存时会再找";
    }

    private static void page(Workshop workshop, ServerPlayer player, Session session, PageForm typed, String error) {
        var found = find(workshop, player, session);
        if (found == null) { gone(player, session); return; }
        var data = StandData.of(found.stand());
        if (typed == null) session.pageShown = PageForm.of(data.who().page());
        var title = Figure.title(data.who());
        show(player, StandPages.pageEditor(ACTIONS, "工坊", title.isEmpty() ? "这个假人" : "「" + title + "」",
                typed == null ? session.pageShown : typed, error, "page-save", "settings"));
    }

    private static void show(ServerPlayer player, MultiActionDialog dialog) {
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(STAMPS.stamp(player, dialog))));
    }

    private static void end(ServerPlayer player, Session session) {
        SESSIONS.remove(player.getUUID(), session);
        STAMPS.forget(player);
        player.connection.send(ClientboundClearDialogPacket.INSTANCE);
    }

    private static void gone(ServerPlayer player, Session session) {
        end(player, session);
        Notices.refuse(player, GONE);
    }

    /**
     * The session's marker, when {@code player} still builds in its draft and it is still there: a marker of the same
     * function inside the draft's range. Null otherwise: broken, rebound, or the builder left.
     */
    private static Found find(Workshop workshop, ServerPlayer player, Session session) {
        if (!PlayerProfiles.building(player)) return null;
        var draft = workshop.buildingIn(player).filter(d -> d.id().equals(session.draftId)).orElse(null);
        var level = workshop.level(session.draftId).orElse(null);
        if (draft == null || level == null || player.level() != level) return null;
        if (!(level.getEntity(session.marker) instanceof ArmorStand stand) || stand.isRemoved() || !MarkerStands.is(stand)) return null;
        if (!(MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok) || ok.spec().function() != session.function) return null;
        var range = draft.range(level.getMinY(), level.getMinY() + level.getHeight() - 1);
        if (!range.contains(new Cell(stand.getBlockX(), stand.getBlockY(), stand.getBlockZ()))) return null;
        return new Found(stand, ok.spec());
    }

    // ---- Clicks --------------------------------------------------------------------------------------------------

    private static void clicked(ServerPlayer player, String path, Optional<Tag> payload) {
        // A second click on the same page, or one on a page already replaced, is dropped.
        var accepted = STAMPS.accept(player, path);
        if (accepted.isEmpty()) return;
        var session = SESSIONS.get(player.getUUID());
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        if (session == null || workshop == null) {
            forget(player);
            player.connection.send(ClientboundClearDialogPacket.INSTANCE);
            return;
        }
        var values = payload.filter(CompoundTag.class::isInstance).map(CompoundTag.class::cast).orElseGet(CompoundTag::new);
        switch (accepted.get()) {
            case DialogStamps.CLOSE -> end(player, session);
            case "save" -> { if (save(workshop, player, session, values)) { end(player, session); Notices.hint(player, "已保存"); } }
            case "copy-gear" -> { if (save(workshop, player, session, values)) gear(workshop, player, session, true); }
            case "clear-gear" -> { if (save(workshop, player, session, values)) gear(workshop, player, session, false); }
            case "page" -> {
                if (session.function == LobbyFunction.FIGURE_SLOT && save(workshop, player, session, values)) page(workshop, player, session, null, null);
            }
            case "page-save" -> savePage(workshop, player, session, values);
            case "settings" -> settings(workshop, player, session, null, null, null);
            default -> end(player, session);
        }
    }

    /**
     * Saves the settings page's boxes onto the marker, as {@link StandForm#save} judges them. Returns whether the
     * player may go on (nothing changed counts): when not, the page is back with what was typed and the reason, with
     * what somebody else saved meanwhile, or closed when the marker is gone.
     */
    private static boolean save(Workshop workshop, ServerPlayer player, Session session, CompoundTag values) {
        var found = find(workshop, player, session);
        if (found == null) { gone(player, session); return false; }
        if (session.shown == null) { settings(workshop, player, session, null, null, null); return false; }
        var typed = StandForm.read(values, session.shown);
        var now = StandData.of(found.stand());
        boolean figure = session.function == LobbyFunction.FIGURE_SLOT;
        var saved = typed.save(now, session.shown, figure);
        switch (saved.outcome()) {
            case REFUSED -> { settings(workshop, player, session, typed, null, saved.refusal()); return false; }
            case STALE -> { settings(workshop, player, session, null, null, saved.refusal()); return false; }
            case UNCHANGED -> {
                // The settings page says a player not found yet is looked for again on saving.
                var who = now.who();
                if (figure && who.account() != null && who.id() == null) identify(workshop, player, session, who.account(), false);
                return true;
            }
            case SAVED -> {
                write(found, saved.data());
                var who = saved.data().who();
                if (figure && who.account() != null && (saved.newAccount() || who.id() == null)) identify(workshop, player, session, who.account(), saved.newAccount());
                return true;
            }
        }
        return true;
    }

    private static void write(Found found, StandData data) {
        data.writeTo(found.stand());
        MarkerStands.restyle(found.stand(), found.spec());
    }

    /** Puts on what {@code player} wears now ({@code copy}), or takes everything off; the settings page comes back saying so. */
    private static void gear(Workshop workshop, ServerPlayer player, Session session, boolean copy) {
        var found = find(workshop, player, session);
        if (found == null) { gone(player, session); return; }
        var data = StandData.of(found.stand());
        boolean figure = session.function == LobbyFunction.FIGURE_SLOT;
        var worn = copy ? worn(player, figure) : StandStyle.NO_GEAR;
        // An author's main hand holds their book whatever the style says (design 2.4).
        var style = figure ? data.style().withGear(worn) : data.style().withGearBesidesMainHand(worn);
        write(found, data.withStyle(style));
        int count = StandForm.worn(style, session.function);
        var told = !copy ? "装备已清空" : count == 0 ? "你身上没有能照抄的装备（工坊工具和标记不算），装备已清空" : "已照抄 " + count + " 件装备";
        settings(workshop, player, session, null, told, null);
    }

    /**
     * What {@code player} wears, as {@link StandStyle#gear} keeps it: each slot's appearance only ({@link ItemLooks#display});
     * workshop tools and markers count as nothing. Without {@code everything}, armour and the off hand alone.
     */
    static List<String> worn(Player player, boolean everything) {
        var out = new ArrayList<String>(StandStyle.SLOTS);
        for (var slot : SLOTS) {
            var stack = player.getItemBySlot(slot);
            boolean skipped = stack.isEmpty() || Toolkit.kind(stack).isPresent() || MarkerStands.spec(stack).isPresent()
                    || !everything && slot == EquipmentSlot.MAINHAND;
            out.add(skipped ? null : ItemLooks.encode(ItemLooks.display(stack), player.registryAccess()));
        }
        return out;
    }

    private static void savePage(Workshop workshop, ServerPlayer player, Session session, CompoundTag values) {
        if (session.function != LobbyFunction.FIGURE_SLOT || session.pageShown == null) { settings(workshop, player, session, null, null, null); return; }
        var found = find(workshop, player, session);
        if (found == null) { gone(player, session); return; }
        var typed = PageForm.read(values, session.pageShown);
        var data = StandData.of(found.stand());
        var read = typed.save(session.pageShown, data.who().page());
        switch (read.outcome()) {
            case UNCHANGED -> settings(workshop, player, session, null, null, null);
            case REFUSED -> page(workshop, player, session, typed, read.refusal());
            case STALE -> page(workshop, player, session, null, read.refusal());
            case SAVED -> {
                write(found, data.withWho(data.who().withPage(read.page())));
                settings(workshop, player, session, null, "说明页面已保存", null);
            }
        }
    }

    // ---- Finding the figure's player -----------------------------------------------------------------------------

    /**
     * Looks for the player {@code account} names and keeps their UUID on the session's marker, telling {@code player}
     * in chat what came of it. A participant of the draft is found at once; anybody else is asked of Mojang and the
     * answer kept only while the marker still stands and still names {@code account}. A name already being asked about
     * for this marker is not asked again; no answer clears anything, as the UUID of a former name was cleared when the
     * name was saved ({@link StandForm#apply}).
     */
    private static void identify(Workshop workshop, ServerPlayer player, Session session, String account, boolean newAccount) {
        var server = player.level().getServer();
        var lookup = ProfileLookup.of(server);
        if (!lookup.identifies()) {
            if (newAccount) Notices.personal(player, "离线服务器无法确认这个玩家，营地里会按 " + Notices.key(account) + " 这个名字去取正版皮肤");
            return;
        }
        var participant = workshop.draft(session.draftId).flatMap(d -> d.contributors().stream()
                .filter(p -> p.name().equalsIgnoreCase(account)).findFirst()).orElse(null);
        if (participant != null) {
            identified(workshop, session, account, participant.id());
            Notices.personal(player, "找到了玩家 " + Notices.key(account) + "（这份草稿的建设者）");
            return;
        }
        if (!Credit.isPlayerName(account)) {
            Notices.personal(player, "游戏 ID " + Notices.key(account) + " 不是正版玩家名，会显示默认皮肤");
            return;
        }
        var key = session.marker + "/" + account.toLowerCase(Locale.ROOT);
        if (!ASKING.add(key)) return;
        var asker = player.getUUID();
        lookup.byNames(List.of(account)).whenComplete((found, failed) -> server.execute(() -> {
            ASKING.remove(key);
            var answer = found == null ? null : found.get(account.toLowerCase(Locale.ROOT));
            var id = answer == null || !ProfileLookup.isMojangId(answer.id()) ? null : answer.id();
            boolean kept = id != null ? identified(workshop, session, account, id) : named(workshop, session, account) != null;
            var to = server.getPlayerList().getPlayer(asker);
            if (to == null || !kept) return;
            Notices.personal(to, id != null ? "找到了玩家 " + Notices.key(account)
                    : "没找到正版玩家 " + Notices.key(account) + "，营地里会显示默认皮肤");
        }));
    }

    /**
     * Keeps {@code id} as the player of the session's marker, when it still stands and still names {@code account}
     * (in any case): a name changed meanwhile was looked for anew. Returns whether it did.
     */
    private static boolean identified(Workshop workshop, Session session, String account, UUID id) {
        var found = named(workshop, session, account);
        if (found == null) return false;
        var data = StandData.of(found.stand());
        if (!id.equals(data.who().id())) write(found, data.withWho(data.who().withIdentity(id, null)));
        return true;
    }

    /**
     * Gives {@code entity}, when it is a custom figure's marker that names a player but knows none, the player one of
     * {@code figures} on its spot was published as ({@link PublishIdentities#foundAt}). Returns whether it did.
     */
    static boolean rememberPublished(Entity entity, List<Figure> figures) {
        if (figures.isEmpty() || !(entity instanceof ArmorStand stand) || stand.isRemoved() || !MarkerStands.is(stand)) return false;
        if (!(MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok) || ok.spec().function() != LobbyFunction.FIGURE_SLOT) return false;
        var data = StandData.of(stand);
        if (data.who().id() != null) return false;
        var id = PublishIdentities.foundAt(figures, new Point(stand.getX(), stand.getY(), stand.getZ(), stand.getYRot()), data.who().account());
        if (id == null) return false;
        write(new Found(stand, ok.spec()), data.withWho(data.who().withIdentity(id, null)));
        return true;
    }

    /** The session's marker, when it still stands as a custom figure naming {@code account} in any case; null otherwise. */
    private static Found named(Workshop workshop, Session session, String account) {
        var level = workshop.level(session.draftId).orElse(null);
        if (level == null || !(level.getEntity(session.marker) instanceof ArmorStand stand) || stand.isRemoved()) return null;
        if (!(MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok) || ok.spec().function() != LobbyFunction.FIGURE_SLOT) return null;
        return account.equalsIgnoreCase(StandData.of(stand).who().account()) ? new Found(stand, ok.spec()) : null;
    }
}
