package dev.rushorrot.admin;

import dev.rushorrot.core.record.RaceTime;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.round.RoundSession;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.level.ServerPlayer;

/**
 * The records management pages of the operator panel (战绩管理, docs/plan/管理面板二期.md 4, 5): routing and reads for
 * {@link RecordPages}, for owners (level 4) only. Every change runs the matching {@link AdminCommands} operation with
 * the clicking player's own source, which checks permission and state again and announces what it did.
 * Server thread only.
 */
final class AdminRecords {
    /** Each owner's place in the list, so a round's page returns to it. Forgotten with the server, never persisted. */
    private static final Map<UUID, RecordPages.ListState> PLACES = new HashMap<>();

    private AdminRecords() {}

    /** Answers {@code verb} when it is one of these pages'; false when it is not. */
    static boolean clicked(ServerPlayer player, CommandSourceStack source, AdminCommands commands, String verb, String rest,
            CompoundTag values, String reason) {
        switch (verb) {
            case "records", "rec-seasons", "record", "rec-verify", "rec-void", "rec-void-yes", "rec-unvoid", "rec-unvoid-yes",
                 "rec-correct", "rec-correct-yes", "season", "season-next", "season-yes" -> { }
            default -> { return false; }
        }
        var session = AdminPanel.session(player);
        if (session == null || !AdminPanel.owner(player)) { AdminPanel.reopen(player); return true; }
        switch (verb) {
            case "records" -> list(player, session, place(rest));
            case "rec-seasons" -> session.records().seasons().whenComplete((seasons, error) -> {
                if (!AdminPanel.present(player)) return;
                if (error != null) { failed(player); return; }
                int current = Optional.ofNullable(PLACES.get(player.getUUID())).map(RecordPages.ListState::season).orElse(seasons.getLast().number());
                AdminPanel.send(player, RecordPages.seasons(seasons, current));
            });
            case "record" -> uuid(rest).ifPresentOrElse(id -> detail(player, session, id), () -> list(player, session, Optional.empty()));
            case "rec-verify" -> round(player, rest, id -> commands.revise(source, id.toString(), 0, "none", reason, true,
                    () -> detail(player, session, id)));
            case "rec-void" -> page(player, session, rest, (round, seasons, roster) ->
                    round.result().kind() == RoundResult.Kind.COMPLETED && !round.voided() ? RecordPages.voiding(round, seasons) : null);
            case "rec-void-yes" -> round(player, rest, id -> commands.setVoided(source, id.toString(), true, reason,
                    () -> detail(player, session, id)));
            case "rec-unvoid" -> page(player, session, rest, (round, seasons, roster) ->
                    round.voided() ? RecordPages.unvoiding(round, seasons) : null);
            case "rec-unvoid-yes" -> round(player, rest, id -> commands.setVoided(source, id.toString(), false, reason,
                    () -> detail(player, session, id)));
            case "rec-correct" -> page(player, session, rest, (round, seasons, roster) ->
                    round.result().kind() == RoundResult.Kind.COMPLETED && !round.voided() ? RecordPages.correcting(round, seasons, roster) : null);
            case "rec-correct-yes" -> correct(player, session, source, commands, rest, values, reason);
            case "season" -> newSeason(player, session, null);
            case "season-next" -> {
                if (reason.equals(AdminCommands.DEFAULT_REASON)) {
                    player.sendSystemMessage(Component.literal("开新赛季必须填写原因。"));
                    newSeason(player, session, null);
                } else newSeason(player, session, reason);
            }
            case "season-yes" -> commands.newSeason(source, reason, () -> list(player, session, Optional.empty()));
            default -> AdminPanel.reopen(player);
        }
        return true;
    }

    static void forget(ServerPlayer player) { PLACES.remove(player.getUUID()); }

    // ---- Pages ----------------------------------------------------------------------------------------------------

    /** A page of the list: the place given, the owner's last place, or the season in play from its first page. */
    private static void list(ServerPlayer player, RoundSession session, Optional<RecordPages.ListState> asked) {
        var known = asked.or(() -> Optional.ofNullable(PLACES.get(player.getUUID())));
        CompletableFuture<RecordPages.ListState> place = known.isPresent() ? CompletableFuture.completedFuture(known.get())
                : session.records().seasonInPlay().thenApply(season -> new RecordPages.ListState(season.number(), false, 1));
        place.thenCompose(at -> session.records().seasons().thenCompose(seasons -> {
            // A season that has not started (a forged path) falls back to the latest.
            var shown = seasons.stream().anyMatch(s -> s.number() == at.season()) ? at
                    : new RecordPages.ListState(seasons.getLast().number(), at.pendingOnly(), 1);
            return session.records().roundListings(shown.season(), RecordPages.SCAN, 0)
                    .thenApply(rows -> { PLACES.put(player.getUUID(), shown); return RecordPages.list(shown, seasons, rows); });
        })).whenComplete((dialog, error) -> show(player, dialog, error));
    }

    private static void detail(ServerPlayer player, RoundSession session, UUID id) {
        var back = Optional.ofNullable(PLACES.get(player.getUUID())).orElse(null);
        session.records().roster(id, 1000, 0).thenCompose(roster -> session.records().seasons().thenCombine(
                session.records().audits(id, AdminPages.AUDIT_PAGE + 1, 0), (seasons, audits) -> roster.map(r -> {
                    var at = back != null ? back : new RecordPages.ListState(dev.rushorrot.core.record.Season.of(seasons, r.round().sequence()).number(), false, 1);
                    var names = AdminPanel.snapshot(player);
                    return RecordPages.detail(seasons, r.round(), r.participants(), audits,
                            actor -> AdminPanel.actorName(player.level().getServer(), names, actor), at);
                }).orElse(null))).whenComplete((dialog, error) -> {
                    if (error == null && dialog == null) { list(player, session, Optional.empty()); return; }
                    show(player, dialog, error);
                });
    }

    private interface RoundPage {
        MultiActionDialog build(RoundHistory round, java.util.List<dev.rushorrot.core.record.Season> seasons,
                java.util.List<dev.rushorrot.core.record.ParticipantRecord> roster);
    }

    /** A confirmation page about one round; {@code page} answers null when it does not apply, which shows the round. */
    private static void page(ServerPlayer player, RoundSession session, String rest, RoundPage page) {
        var id = uuid(rest).orElse(null);
        if (id == null) { list(player, session, Optional.empty()); return; }
        session.records().roster(id, 1000, 0).thenCombine(session.records().seasons(), (roster, seasons) ->
                roster.map(r -> page.build(r.round(), seasons, r.participants())).orElse(null)).whenComplete((dialog, error) -> {
                    if (error == null && dialog == null) { detail(player, session, id); return; }
                    show(player, dialog, error);
                });
    }

    private static void correct(ServerPlayer player, RoundSession session, CommandSourceStack source, AdminCommands commands,
            String rest, CompoundTag values, String reason) {
        var part = rest.split("/", -1);
        var id = part.length == 2 ? uuid(part[0]).orElse(null) : null;
        var winner = part.length == 2 && (part[1].equals("none") || uuid(part[1]).isPresent()) ? part[1] : null;
        if (id == null || winner == null) { list(player, session, Optional.empty()); return; }
        String typed = values.getString("time").orElse("");
        var millis = RaceTime.parse(typed);
        String refusal = millis.isEmpty() ? "用时的格式是 h:mm:ss 或 h:mm:ss.SSS，例如 0:42:07.350。"
                : reason.equals(AdminCommands.DEFAULT_REASON) ? "修正成绩必须填写原因。" : null;
        if (refusal != null) {
            player.sendSystemMessage(Component.literal(refusal));
            String kept = reason.equals(AdminCommands.DEFAULT_REASON) ? "" : reason;
            page(player, session, id.toString(), (round, seasons, roster) -> RecordPages.correcting(round, seasons, roster, typed, kept));
            return;
        }
        commands.revise(source, id.toString(), millis.getAsLong(), winner, reason, false, () -> detail(player, session, id));
    }

    /** The new season's confirmations: the first without a reason yet, the second carrying it. */
    private static void newSeason(ServerPlayer player, RoundSession session, String reason) {
        var round = AdminPanel.snapshot(player);
        if (round == null) { AdminPanel.reopen(player); return; }
        session.records().seasons().whenComplete((seasons, error) -> show(player,
                error != null ? null : reason == null ? RecordPages.newSeason(seasons, round) : RecordPages.confirmSeason(seasons, round, reason), error));
    }

    // ---- Helpers --------------------------------------------------------------------------------------------------

    private static void show(ServerPlayer player, MultiActionDialog dialog, Throwable error) {
        if (!AdminPanel.present(player)) return;
        if (error != null || dialog == null) { failed(player); return; }
        AdminPanel.send(player, dialog);
    }

    private static void failed(ServerPlayer player) {
        player.sendSystemMessage(Component.literal("战绩查询失败，请稍后再试。"));
        AdminPanel.reopen(player);
    }

    private static void round(ServerPlayer player, String rest, java.util.function.Consumer<UUID> action) {
        uuid(rest).ifPresentOrElse(action, () -> AdminPanel.reopen(player));
    }

    /** {@code <season>/<all|pending>/<page>}, or nothing for the last place. */
    private static Optional<RecordPages.ListState> place(String rest) {
        var part = rest.split("/", -1);
        if (part.length != 3 || !(part[1].equals("all") || part[1].equals("pending"))) return Optional.empty();
        try {
            int season = Integer.parseInt(part[0]), page = Integer.parseInt(part[2]);
            if (season < 1 || season > 10_000 || page < 1 || page > 10_000) return Optional.empty();
            return Optional.of(new RecordPages.ListState(season, part[1].equals("pending"), page));
        } catch (NumberFormatException forged) { return Optional.empty(); }
    }

    private static Optional<UUID> uuid(String text) {
        try { return Optional.of(UUID.fromString(text)); } catch (IllegalArgumentException invalid) { return Optional.empty(); }
    }
}
