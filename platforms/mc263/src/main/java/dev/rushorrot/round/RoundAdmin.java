package dev.rushorrot.round;

import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundTransition;
import dev.rushorrot.persistence.CommitResult;
import dev.rushorrot.persistence.SqliteRoundStore;
import dev.rushorrot.round.RoundSession.Reply;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The admin operations of a {@link RoundSession}: audited round adjustments (start, abort, revival charges, coins, deploy
 * cooldown, hunt locks, shelter, bounty lock, phase timer, pause), history revisions, season starts and audited world
 * retries. What each operation proposes, how it reads back and what its audit records are decided here; when it may run
 * and how it is written are the session's, through {@link AdminLine}.
 *
 * <p>Threading follows the session's: every method is called on the server main thread, each reply is delivered on it,
 * and the store is touched only on the session's IO thread.
 */
public final class RoundAdmin {
    /** One audited admin write against the session's store, run on the IO thread. */
    @FunctionalInterface
    interface StoreWrite { CommitResult write(SqliteRoundStore store) throws Exception; }

    /** How the session commits an admin operation; every method is called on the main thread. */
    interface AdminLine {
        /**
         * Validates the actor and reason, proposes on the live engine and commits the transition with its audit
         * ({@code action}, with {@code values} of the round before and after); {@code abort} also seals the round's
         * event boundary at acceptance. The reply comes once the write has applied or been refused.
         */
        void transition(String actor, String reason, boolean abort, Function<RoundEngine, RoundTransition> proposal,
                Consumer<Reply> reply, String success, String action, Function<RoundSnapshot, String> values);
        /**
         * Runs {@code write} as the session's one admin write; once it applies, {@code applied} runs and the reply
         * carries {@code success}, read on the main thread.
         */
        void io(StoreWrite write, Consumer<Reply> reply, Supplier<String> success, Runnable applied);
        /** The committed round, if any. */
        Optional<RoundSnapshot> committed();
        /** Tells the session's listeners that the records changed. */
        void recordsChanged();
    }

    private final AdminLine line;

    RoundAdmin(AdminLine line) { this.line = Objects.requireNonNull(line); }

    /** Commits any revision, a void or its undoing included; the store refuses one its constraints do not allow. */
    public void reviseHistory(HistoryRevision revision, AdminAudit audit, Consumer<Reply> reply) {
        var sequence = new java.util.concurrent.atomic.AtomicLong();
        line.io(store -> {
            sequence.set(store.roundHistory(revision.roundId()).map(RoundHistory::sequence).orElse(0L));
            return store.reviseHistory(revision, audit);
        }, reply, () -> switch (revision.action()) {
            case VOID -> "第 " + sequence.get() + " 轮成绩已作废：这一轮不再计入最快榜、冠军和荣誉，参赛记录照常保留。";
            case UNVOID -> "第 " + sequence.get() + " 轮成绩已恢复，重新计入最快榜、冠军和荣誉。";
            case CORRECT, VERIFY -> "成绩修订与审计已持久化；营地里的玩家会收到新版战报，替换旧版。";
        }, line::recordsChanged);
    }

    /**
     * Starts the next season at round {@code firstSequence}, with its audit. The caller picks the first round: the current
     * one while it has not begun, otherwise the next. Refused when that round is not after the current season's first,
     * or when a round from it on has already settled.
     */
    public void startSeason(long firstSequence, AdminAudit audit, Consumer<Reply> reply) {
        Objects.requireNonNull(audit);
        var started = new java.util.concurrent.atomic.AtomicReference<dev.rushorrot.core.record.Season>();
        line.io(store -> {
            var result = store.startSeason(firstSequence, audit);
            started.set(store.seasonOf(firstSequence));
            return result;
        }, reply, () -> "第 " + started.get().number() + " 赛季已开始，从第 " + firstSequence + " 轮起计入新赛季。",
                line::recordsChanged);
    }

    /** Persist a retry intent before touching external world tasks; never clears a failed session. */
    public void auditWorldRetry(AdminAudit audit, Runnable retry, Consumer<Reply> reply) {
        var committed = line.committed();
        if (committed.isEmpty() || !committed.get().roundId().equals(audit.roundId())
                || committed.get().phase() != RoundPhase.PREPARING) {
            reply.accept(new Reply(false, "仅允许重试当前 PREPARING 轮次的世界准备。")); return;
        }
        line.io(store -> store.recordAdminAudit(audit), reply,
                () -> "世界重试请求已审计；继续按原轮次、原种子准备，完成后才允许加入。", retry);
    }

    public void adminStart(String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false, engine -> engine.proposeAdminStart(UUID.randomUUID()), reply,
                "管理员开赛已持久化；只带已就绪的玩家出发。", "START", RoundSession::adminValue);
    }

    public void adminAbort(String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, true, engine -> engine.proposeAbort(UUID.randomUUID(), reason), reply,
                "本轮已中止并保存原因与审计；立即回大厅，安全释放旧世界后轮换。", "ABORT", RoundSession::adminValue);
    }

    /** Gives ({@code delta > 0}) or takes back revival charges; see docs/plan/管理员命令与面板.md. */
    public void adminRevival(UUID roundId, UUID playerId, int lifeSequence, int expectedCharges,
            int delta, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminRevival(UUID.randomUUID(), roundId, playerId, lifeSequence, expectedCharges, delta),
                reply, (delta > 0 ? "已发放 " + delta : "已收回 " + -delta) + " 个命运图腾，剩余 " + ((long) expectedCharges + delta)
                        + " 个；本轮成绩标记待核验。", "REVIVAL_ADJUST", r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    public void adminCoins(UUID roundId, UUID playerId, int lifeSequence, int expectedCoins,
            int delta, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminCoins(UUID.randomUUID(), roundId, playerId, lifeSequence, expectedCoins, delta),
                reply, (delta > 0 ? "已发放 " + delta : "已收回 " + -delta) + " 枚怪物币，现有 " + ((long) expectedCoins + delta)
                        + " 枚；本轮成绩标记待核验。", "COINS_ADJUST", r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    /** Gives ({@code delta > 0}) or takes back a monster's camp emeralds (docs/plan/流浪商人与绿宝石.md). */
    public void adminEmeralds(UUID roundId, UUID playerId, int lifeSequence, int expectedEmeralds,
            int delta, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminEmeralds(UUID.randomUUID(), roundId, playerId, lifeSequence, expectedEmeralds, delta),
                reply, (delta > 0 ? "已发放 " + delta : "已收回 " + -delta) + " 颗绿宝石，现有 " + ((long) expectedEmeralds + delta)
                        + " 颗；本轮成绩标记待核验。", "EMERALDS_ADJUST", r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    public void adminDeployCooldown(UUID roundId, UUID playerId, int lifeSequence, long cooldownNanos,
            String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminDeployCooldown(UUID.randomUUID(), roundId, playerId, lifeSequence, cooldownNanos),
                reply, (cooldownNanos == 0 ? "出击冷却已清零" : "出击冷却已设为 " + cooldownNanos / 1_000_000_000L + " 秒")
                        + "；本轮成绩标记待核验。", "DEPLOY_COOLDOWN", r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    /** {@code human} null lifts every lock the monster holds. */
    public void adminHuntUnlock(UUID roundId, UUID playerId, UUID human, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminHuntUnlock(UUID.randomUUID(), roundId, playerId, human),
                reply, "击败锁定已清除；本轮成绩标记待核验。", "HUNT_UNLOCK",
                r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    public void adminEndShelter(UUID roundId, UUID playerId, int lifeSequence, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminEndShelter(UUID.randomUUID(), roundId, playerId, lifeSequence),
                reply, "初入荒野已结束；本轮成绩标记待核验。", "SHELTER_END",
                r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    /** Locks an active human's bounty at {@code stars} for this life, or lifts the lock with {@link HumanThreat#UNLOCKED}. */
    public void adminBountyLock(UUID roundId, UUID playerId, int lifeSequence, int stars, String actor, String reason,
            Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminBountyLock(UUID.randomUUID(), roundId, playerId, lifeSequence, stars),
                reply, (stars == HumanThreat.UNLOCKED ? "悬赏锁定已解除" : "悬赏已锁定为 " + Bounty.starText(stars))
                        + "；本轮成绩标记待核验。", "BOUNTY_LOCK", r -> RoundSession.adminValue(r) + participantValue(r, playerId));
    }

    public void adminPhaseTimer(UUID roundId, long remainingNanos, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminPhaseTimer(UUID.randomUUID(), roundId, remainingNanos),
                reply, "当前阶段剩余时间已设为 " + remainingNanos / 1_000_000_000L + " 秒。", "PHASE_TIMER",
                r -> RoundSession.adminValue(r) + ",remainingNanos=" + r.remainingPhaseNanos());
    }

    public void adminPause(UUID roundId, boolean paused, String actor, String reason, Consumer<Reply> reply) {
        line.transition(actor, reason, false,
                engine -> engine.proposeAdminPause(UUID.randomUUID(), roundId, paused),
                reply, paused ? "比赛已暂停，计时已冻结；本轮成绩标记待核验。" : "比赛已继续。", paused ? "PAUSE" : "RESUME",
                r -> RoundSession.adminValue(r) + ",adminPaused=" + r.adminPaused());
    }

    private static String participantValue(RoundSnapshot round, UUID playerId) {
        var p = round.participants().get(playerId);
        if (p == null) return ",player=" + playerId;
        return ",player=" + playerId + ",role=" + p.role() + ",life=" + p.lifeSequence() + ",revivalCharges=" + p.revivalCharges()
                + ",coins=" + p.wallet().coins() + ",emeralds=" + p.wallet().emeralds() + ",deployCooldownNanos=" + p.monsterCooldownNanos()
                + ",huntLocks=" + p.huntLocks().size() + ",shelterWaived=" + p.shelterWaived()
                + ",bountyStars=" + Bounty.stars(round.rules(), p) + ",bountyLock=" + p.threat().forLife(p.lifeSequence()).lockedStars();
    }
}
