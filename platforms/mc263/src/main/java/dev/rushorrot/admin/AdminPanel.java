package dev.rushorrot.admin;

import dev.rushorrot.core.admin.AdminAction;
import dev.rushorrot.permission.RushOrRotPermissions;
import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.DialogStamps;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.storage.RecoveryRuntime;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.level.ServerPlayer;

/**
 * The operator panel (docs/plan/管理员命令与面板.md 3, docs/plan/管理面板二期.md 2): native dialogs a vanilla client opens
 * with {@code /ror admin}. Every button is a request, never a capability: it runs the matching
 * {@link AdminCommands} operation (or {@link RecoveryRuntime} step) with the clicking player's own command source, which
 * re-checks permission and state, and the panel reopens once the outcome is known. Outcomes go to chat like the
 * commands'. Pages are built by {@link AdminPages}.
 *
 * <p>The panel stays open after a click and answers only the first click of each panel shown ({@link DialogStamps});
 * whatever is accepted is answered with another page or a clear.
 */
public final class AdminPanel {
    private static final DialogStamps STAMPS = new DialogStamps(AdminPages.ACTIONS);
    private static AdminCommands commands;
    private static Function<MinecraftServer, RoundSession> sessions;

    static { DialogClicks.registerWithPayload(AdminPages.ACTIONS, AdminPanel::clicked); }

    private AdminPanel() {}

    public static void install(AdminCommands adminCommands, Function<MinecraftServer, RoundSession> roundSessions) {
        commands = adminCommands; sessions = roundSessions;
    }

    /**
     * Opens the main panel for an operator of level 3 or more; false when the panel cannot serve this player. Without a
     * loaded round it still opens on the fault that explains why, never falling back to the diagnostic status.
     */
    public static boolean open(ServerPlayer player) {
        if (!admin(player) || session(player) == null || commands == null) return false;
        var server = player.level().getServer();
        if (session(player).snapshot().isEmpty() && commands.fault(server).isEmpty()) return false;
        main(player);
        return true;
    }

    /** {@code /ror admin} as the player typed it: the panel, or the status in chat when the panel cannot serve them. */
    public static void openOrStatus(ServerPlayer player) {
        if (commands != null) commands.panelOrStatus(player.createCommandSourceStack());
    }

    // ---- Pages ----------------------------------------------------------------------------------------------------

    private static void main(ServerPlayer player) {
        var session = session(player);
        var round = session == null ? null : session.snapshot().orElse(null);
        if (session == null || commands == null) { clear(player); return; }
        var server = player.level().getServer();
        var fault = commands.fault(server);
        if (round == null && fault.isEmpty()) { clear(player); return; }
        var recovery = RecoveryRuntime.offer(server).isPresent() ? AdminPages.Recovery.OFFERED
                : RecoveryRuntime.searching(server) ? AdminPages.Recovery.SEARCHING : AdminPages.Recovery.NONE;
        send(player, AdminPages.main(new AdminPages.Main(round, session.view().orElse(round), fault,
                session.startupRecoveryMessage(), recovery, owner(player))));
    }

    private static void playerPage(ServerPlayer player, UUID id) {
        var session = session(player);
        var round = snapshot(player);
        if (round == null) { clear(player); return; }
        var p = round.participants().get(id);
        if (p == null) { playersPage(player); return; }
        var body = player.level().getServer().getPlayerList().getPlayer(id);
        send(player, AdminPages.player(round, session.view().orElse(round), p, body != null,
                body != null && dev.rushorrot.lobby.RevivalAltar.blessed(body)));
    }

    private static void playersPage(ServerPlayer player) {
        var round = snapshot(player);
        if (round == null) { clear(player); return; }
        var server = player.level().getServer();
        send(player, AdminPages.players(round, p -> server.getPlayerList().getPlayer(p.id()) != null));
    }

    /** Builds and sends a page from the committed round, or closes the panel when there is none any more. */
    private static void withRound(ServerPlayer player, Function<RoundSnapshot, MultiActionDialog> page) {
        var round = snapshot(player);
        if (round == null) clear(player); else send(player, page.apply(round));
    }

    /** {@code scope} is {@code current} or a round id; {@code back} is where the page returns to. */
    private static void auditPage(ServerPlayer player, String scope, int page, String back) {
        var session = session(player);
        var round = snapshot(player);
        if (session == null || round == null) { clear(player); return; }
        UUID roundId = scope.equals("current") ? round.roundId() : uuid(scope).orElse(null);
        if (roundId == null) { main(player); return; }
        session.records().audits(roundId, AdminPages.AUDIT_PAGE + 1, (page - 1) * AdminPages.AUDIT_PAGE).whenComplete((rows, error) -> {
            if (!present(player)) return;
            if (error != null) { player.sendSystemMessage(Component.literal("审计查询失败，请稍后再试。")); main(player); return; }
            var names = snapshot(player);
            send(player, AdminPages.audit(scope.equals("current") ? "本轮管理审计" : "管理审计", scope, rows, page, back,
                    actor -> actorName(player.level().getServer(), names, actor), names));
        });
    }

    private static void reviewPage(ServerPlayer player) {
        var session = session(player);
        var round = snapshot(player);
        if (session == null || round == null || !owner(player)) { clear(player); return; }
        if (!AdminPages.reviewable(round)) { main(player); return; }
        session.records().audits(round.roundId(), AdminPages.AUDIT_PAGE + 1, 0).whenComplete((rows, error) -> {
            if (!present(player)) return;
            if (error != null) { player.sendSystemMessage(Component.literal("审计查询失败，请稍后再试。")); main(player); return; }
            var now = snapshot(player);
            if (now == null || !now.roundId().equals(round.roundId()) || !AdminPages.reviewable(now)) { main(player); return; }
            send(player, AdminPages.review(now, rows, actor -> actorName(player.level().getServer(), now, actor)));
        });
    }

    // ---- Recovery -------------------------------------------------------------------------------------------------

    private static void recover(ServerPlayer player, CommandSourceStack source) {
        if (!owner(player)) { main(player); return; }
        var server = player.level().getServer();
        if (RecoveryRuntime.offer(server).isPresent()) { recoverStatus(player); return; }
        // The runtime reports each step to the panel of whoever asked; a refusal is said in chat and the panel returns.
        if (RecoveryRuntime.request(source, progress -> progress(player, progress)) == 0) main(player);
    }

    /** Shows the page for where the recovery stands now, for the refresh buttons and a reopened panel. */
    private static void recoverStatus(ServerPlayer player) {
        var server = player.level().getServer();
        var offer = RecoveryRuntime.offer(server);
        if (offer.isPresent()) send(player, AdminPages.recoverOffer(offer.get().savedAtEpochMillis(), offer.get().sequence(),
                offer.get().token(), System.currentTimeMillis()));
        else if (RecoveryRuntime.busy(server)) send(player, AdminPages.recoverRestoring());
        else if (RecoveryRuntime.searching(server)) send(player, AdminPages.recoverSearching());
        else main(player);
    }

    private static void progress(ServerPlayer player, RecoveryRuntime.Progress progress) {
        if (!present(player) || !admin(player)) return;
        boolean owner = owner(player);
        send(player, switch (progress) {
            case RecoveryRuntime.Progress.Searching s -> AdminPages.recoverSearching();
            case RecoveryRuntime.Progress.Offered o -> AdminPages.recoverOffer(o.savedAtEpochMillis(), o.sequence(), o.token(),
                    System.currentTimeMillis());
            case RecoveryRuntime.Progress.Unavailable u -> AdminPages.recoverUnavailable(u.reason(), owner);
            case RecoveryRuntime.Progress.Declined d -> null;
            case RecoveryRuntime.Progress.Restoring r -> AdminPages.recoverRestoring();
            case RecoveryRuntime.Progress.Restored r -> AdminPages.recoverRestored(r.savedAtEpochMillis());
            case RecoveryRuntime.Progress.Failed f -> AdminPages.recoverFailed(f.reason(), f.tryingOlder(), owner);
        });
    }

    // ---- Clicks ---------------------------------------------------------------------------------------------------

    private static void clicked(ServerPlayer player, String path, Optional<Tag> payload) {
        // A second click on the same panel, or a click on one already replaced, is dropped: the answer to the first
        // click replaces the panel anyway. Anything accepted that does not reopen a dialog closes it.
        var accepted = STAMPS.accept(player, path);
        if (accepted.isEmpty()) return;
        String action = accepted.get();
        if (commands == null || !admin(player)) { clear(player); return; }
        var source = player.createCommandSourceStack();
        var values = payload.filter(CompoundTag.class::isInstance).map(CompoundTag.class::cast).orElseGet(CompoundTag::new);
        String reason = reason(values);
        int slash = action.indexOf('/');
        String verb = slash < 0 ? action : action.substring(0, slash);
        String rest = slash < 0 ? "" : action.substring(slash + 1);
        Runnable back = () -> main(player);
        switch (verb) {
            case DialogStamps.CLOSE -> clear(player);
            case "main" -> main(player);
            case "players" -> playersPage(player);
            case "timer" -> withRound(player, AdminPages::timer);
            case "start" -> commands.current(source, AdminAction.START, reason, back);
            case "skip" -> commands.skip(source, reason, back);
            case "pause" -> commands.pause(source, true, reason, back);
            case "resume" -> commands.pause(source, false, reason, back);
            case "timer-set" -> commands.timer(source, (int) number(values, "seconds", 0, 600), reason, back);
            case "abort" -> withRound(player, AdminPages::abort);
            case "abort-yes" -> {
                // Ending a round cannot be undone: the reason stays mandatory, as for the command.
                if (reason.equals(AdminCommands.DEFAULT_REASON)) {
                    player.sendSystemMessage(Component.literal("中止本轮必须填写原因。"));
                    withRound(player, AdminPages::abort);
                } else commands.current(source, AdminAction.ABORT, reason, back);
            }
            case "review" -> reviewPage(player);
            case "review-yes" -> uuid(rest).ifPresentOrElse(id -> commands.revise(source, id.toString(), 0, "none", reason, true, back), back);
            case "audit" -> {
                var parts = rest.split("/", -1);
                if (parts.length != 2) { back.run(); return; }
                // A round's audit returns to that round's page in 战绩管理.
                auditPage(player, parts[0], (int) Math.max(1, Math.min(10_000, parse(parts[1]))),
                        parts[0].equals("current") ? "main" : "record/" + parts[0]);
            }
            case "recover" -> recover(player, source);
            case "recover-status", "recover-offer" -> recoverStatus(player);
            // An accepted answer is reported back as progress; a refused one (expired, not yours) is said in chat.
            case "recover-yes" -> { if (RecoveryRuntime.decide(source, "yes", rest) == 0) main(player); }
            case "recover-no" -> { if (RecoveryRuntime.decide(source, "no", rest) == 0) main(player); }
            case "giveup" -> withRound(player, AdminPages::giveUp);
            case "giveup-yes" -> commands.current(source, AdminAction.CLOSE_RECOVERY,
                    reason.equals(AdminCommands.DEFAULT_REASON) ? "管理员放弃故障轮并开始新轮" : reason, back);
            case "recheck" -> commands.current(source, AdminAction.RECHECK_STORAGE, reason, back);
            case "retry-world" -> commands.current(source, AdminAction.RETRY, reason, back);
            case "player" -> uuid(rest).ifPresentOrElse(id -> playerPage(player, id), back);
            case "dq" -> uuid(rest).ifPresentOrElse(id -> {
                var p = Optional.ofNullable(snapshot(player)).map(r -> r.participants().get(id));
                if (p.isPresent()) send(player, AdminPages.disqualify(p.get())); else back.run();
            }, back);
            case "bounty" -> uuid(rest).ifPresentOrElse(id -> {
                var session = session(player);
                var view = session == null ? null : session.view().orElse(null);
                var p = view == null ? null : view.participants().get(id);
                if (p != null && AdminPages.bounty(view, id).isPresent()) send(player, AdminPages.bounty(view, p));
                else playerPage(player, id);
            }, back);
            case "dq-yes" -> uuid(rest).ifPresentOrElse(id -> dev.rushorrot.participation.ParticipationControl.administrativeExit(
                    source, id.toString(), reason, ParticipantRole.DISQUALIFIED, () -> playerPage(player, id)), back);
            case "do" -> perform(player, source, rest, values, reason);
            default -> { if (!AdminRecords.clicked(player, source, commands, verb, rest, values, reason)) clear(player); }
        }
    }

    private static void perform(ServerPlayer player, CommandSourceStack source, String rest, CompoundTag values, String reason) {
        int slash = rest.indexOf('/');
        var id = slash < 0 ? Optional.<UUID>empty() : uuid(rest.substring(slash + 1));
        if (id.isEmpty()) { main(player); return; }
        String target = id.get().toString();
        Runnable refresh = () -> playerPage(player, id.get());
        int count = (int) number(values, "count", 1, 64);
        switch (rest.substring(0, slash)) {
            case "totem-give" -> commands.adjust(source, target, AdminCommands.Item.TOTEM, count, reason, refresh);
            case "totem-take" -> commands.adjust(source, target, AdminCommands.Item.TOTEM, -count, reason, refresh);
            case "coins-give" -> commands.adjust(source, target, AdminCommands.Item.COINS, count, reason, refresh);
            case "coins-take" -> commands.adjust(source, target, AdminCommands.Item.COINS, -count, reason, refresh);
            case "totem-clear" -> commands.takeAll(source, target, AdminCommands.Item.TOTEM, reason, refresh);
            case "coins-clear" -> commands.takeAll(source, target, AdminCommands.Item.COINS, reason, refresh);
            case "emeralds-give" -> commands.adjust(source, target, AdminCommands.Item.EMERALDS, count, reason, refresh);
            case "emeralds-take" -> commands.adjust(source, target, AdminCommands.Item.EMERALDS, -count, reason, refresh);
            case "emeralds-clear" -> commands.takeAll(source, target, AdminCommands.Item.EMERALDS, reason, refresh);
            case "bounty-lock" -> commands.bounty(source, target, (int) number(values, "stars", 1, Bounty.MAX_STARS), reason, refresh);
            case "bounty-unlock" -> commands.bounty(source, target, HumanThreat.UNLOCKED, reason, refresh);
            case "cooldown" -> commands.cooldown(source, target, 0, reason, refresh);
            case "unlock" -> commands.unlock(source, target, null, reason, refresh);
            case "shelter" -> commands.shelter(source, target, reason, refresh);
            case "pull" -> {
                var body = player.level().getServer().getPlayerList().getPlayer(id.get());
                if (body != null) commands.pull(source, body.getScoreboardName());
                refresh.run();
            }
            default -> main(player);
        }
    }

    // ---- Helpers --------------------------------------------------------------------------------------------------

    /** Back to the main panel, whatever it shows now. */
    static void reopen(ServerPlayer player) { main(player); }

    private static void clear(ServerPlayer player) {
        STAMPS.forget(player);
        AdminRecords.forget(player);
        player.connection.send(ClientboundClearDialogPacket.INSTANCE);
    }

    /** A null page leaves whatever the player sees; the dialogs shown are always stamped. */
    static void send(ServerPlayer player, MultiActionDialog dialog) {
        if (dialog == null) { main(player); return; }
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(STAMPS.stamp(player, dialog))));
    }

    /** The player still holds the connection a late answer was meant for. */
    static boolean present(ServerPlayer player) {
        return player.connection.isAcceptingMessages()
                && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }

    /** An audit actor as an operator reads it: a name when one is known, otherwise a short id. */
    static String actorName(MinecraftServer server, RoundSnapshot round, String actor) {
        if (actor.startsWith("console:")) return "控制台";
        var itself = dev.rushorrot.core.admin.ServerActors.name(actor);
        if (itself.isPresent()) return itself.get();
        if (!actor.startsWith("entity:")) return actor;
        var id = uuid(actor.substring("entity:".length()));
        if (id.isEmpty()) return actor;
        var online = server.getPlayerList().getPlayer(id.get());
        if (online != null) return online.getScoreboardName();
        if (round != null && round.participants().containsKey(id.get())) return round.participants().get(id.get()).name();
        return id.get().toString().substring(0, 8);
    }

    /** Client text: blank means the default reason; anything unsafe is refused later by the operation itself. */
    private static String reason(CompoundTag values) {
        var text = values.getString("reason").orElse("").strip();
        return text.isEmpty() ? AdminCommands.DEFAULT_REASON : text;
    }

    /** A slider value, clamped: the client may send anything. */
    private static long number(CompoundTag values, String key, long min, long max) {
        double value = values.get(key) instanceof NumericTag n ? n.doubleValue() : min;
        if (!Double.isFinite(value)) value = min;
        return Math.max(min, Math.min(max, Math.round(value)));
    }

    private static long parse(String text) {
        try { return Long.parseLong(text); } catch (NumberFormatException forged) { return 1; }
    }

    private static Optional<UUID> uuid(String text) {
        try { return Optional.of(UUID.fromString(text)); } catch (IllegalArgumentException invalid) { return Optional.empty(); }
    }

    static RoundSession session(ServerPlayer player) {
        return sessions == null ? null : sessions.apply(player.level().getServer());
    }

    static RoundSnapshot snapshot(ServerPlayer player) {
        var session = session(player);
        return session == null ? null : session.snapshot().orElse(null);
    }

    private static boolean admin(ServerPlayer player) {
        return RushOrRotPermissions.isRealOp(player, RushOrRotPermissions.OP_ADMIN);
    }

    static boolean owner(ServerPlayer player) {
        return RushOrRotPermissions.isRealOp(player, RushOrRotPermissions.OP_OWNER);
    }
}
