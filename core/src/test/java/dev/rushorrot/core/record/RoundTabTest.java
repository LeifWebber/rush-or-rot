package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class RoundTabTest {
    @Test void durationFloorsMillisAndSupportsRoundsLongerThanADay() {
        assertEquals("0:00:00", RoundTab.duration(999));
        assertEquals("1:02:03", RoundTab.duration(3_723_999));
        assertEquals("100:00:00", RoundTab.duration(360_000_000));
        assertThrows(IllegalArgumentException.class, () -> RoundTab.duration(-1));
    }
    @Test void offlineAndMonsterCountsFollowCommittedIdentity() {
        var online = human("Online", true);
        var offline = human("Offline", false);
        var id = UUID.randomUUID();
        var monster = Participant.of(id, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true;
        });
        var round = snapshot(RoundPhase.RUNNING, PauseReason.NONE, 0,
                Map.of(online.id(), online, offline.id(), offline, id, monster), false, null);
        var text = RoundTab.from(round, 2, null);
        assertTrue(text.header().lines().findFirst().orElseThrow().matches("怪猎速通 · 第 \\d+ 轮"), text.header());
        assertTrue(text.footer().contains("人类 1（离线 1）· 怪物 1\n"));
        assertTrue(text.footer().contains("进入过末地 2 人"));
        assertThrows(IllegalArgumentException.class, () -> RoundTab.from(round, -1, null));
    }
    @Test void countdownsRoundUpAndPauseAndRecoveryProblemsArePlainStatus() {
        var countdown = RoundTab.from(snapshot(RoundPhase.COUNTDOWN, PauseReason.NOT_RUNNING, 2_001_000_000L,
                Map.of(), false, null), 0, null);
        assertTrue(countdown.header().contains("开局倒计时 · 剩余 3 秒"));
        var paused = RoundTab.from(snapshot(RoundPhase.RUNNING, PauseReason.NO_ONLINE_HUMANS, 0,
                Map.of(), true, null), 0, "database-password-must-not-appear");
        assertTrue(paused.header().contains("计时暂停 · 等待人类上线"));
        assertTrue(paused.footer().contains("用时有待管理员核实"));
        assertTrue(paused.footer().contains("比赛出了点问题"));
        assertFalse(paused.footer().contains("database-password"));
    }
    @Test void committedTerminalResultIncludesSanitizedWinnerAndFrozenCountdown() {
        var winner = human("甲§乙", true);
        var result = new RoundResult(RoundResult.Kind.COMPLETED, winner.id(), "trusted");
        var text = RoundTab.from(snapshot(RoundPhase.CELEBRATING, PauseReason.SETTLED, 600_000_000_000L,
                Map.of(winner.id(), winner), false, result), 5, null);
        assertTrue(text.header().contains("通关庆祝"));
        assertTrue(text.footer().contains("胜者 甲乙"));
        assertFalse(text.footer().contains("§"));
        assertTrue(text.header().contains("剩余 600 秒"));
        var failed = RoundTab.from(snapshot(RoundPhase.SETTLING, PauseReason.SETTLED, 1,
                Map.of(), false, new RoundResult(RoundResult.Kind.FAILED, null, "no humans")), 0, null);
        assertTrue(failed.header().contains("挑战失败"));
        assertTrue(failed.header().contains("剩余 1 秒"));
    }
    @Test void unsuccessfulDisplayShowsItsActualOutcome() {
        for (var kind : java.util.List.of(RoundResult.Kind.FAILED, RoundResult.Kind.ABORTED)) {
            var result = new RoundResult(kind, null, "terminal");
            var text = RoundTab.from(snapshot(RoundPhase.SETTLING, PauseReason.SETTLED, 29_000_000_000L,
                    Map.of(), false, result), 0, null);
            String expected = kind == RoundResult.Kind.FAILED ? "挑战失败" : "本轮已中止";
            assertTrue(text.header().contains(expected));
            assertFalse(text.footer().contains(expected), "The outcome is the header's stage, not repeated");
            assertTrue(text.header().contains("剩余 29 秒"));
            assertFalse((text.header() + text.footer()).contains("庆祝"));
            assertFalse(text.footer().contains("胜者"));
        }
    }
    @Test void rescueShowsRemainingTimeWithoutInventingOnlineHumansOrExposingEntitlementOwners() {
        var entitled = Participant.of(UUID.randomUUID(), "SecretOwner", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 12_000_000_000L;
            d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; d.revivalCharges = 1;
        });
        var outside = TestHunts.deployed(Participant.of(UUID.randomUUID(), "Outside", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 5_000_000_000L; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        }));
        var text = RoundTab.from(snapshot(RoundPhase.RESCUE, PauseReason.RESCUE, 59_000_000_001L,
                Map.of(entitled.id(), entitled, outside.id(), outside), false, null), 1, null);
        assertTrue(text.header().contains("救场中"));
        assertTrue(text.header().contains("救场中 · 剩余 60 秒"));
        assertTrue(text.footer().contains("人类 0 · 怪物 1（离线 1）"));
        assertTrue(text.footer().contains("进入过末地 1 人"));
        assertFalse(text.footer().contains("SecretOwner"));
        assertFalse(text.footer().contains("胜者"));
    }
    @Test void theServerRecordStandsBesideTheClockOnlyWhileTheChallengeIsOn() {
        var record = java.util.OptionalLong.of(2_232_084);
        for (var phase : java.util.List.of(RoundPhase.RUNNING, RoundPhase.RESCUE)) {
            var racing = RoundTab.from(snapshot(phase, PauseReason.NONE, 0, Map.of(), false, null), 0, null, record);
            assertTrue(racing.header().contains("用时 1:02:03 · 纪录 0:37:12.084"), racing.header());
        }
        var paused = RoundTab.from(snapshot(RoundPhase.RUNNING, PauseReason.NO_ONLINE_HUMANS, 0, Map.of(), false, null), 0, null, record);
        assertTrue(paused.header().contains("纪录 0:37:12.084"), "A paused challenge is still on");
        var none = RoundTab.from(snapshot(RoundPhase.RUNNING, PauseReason.NONE, 0, Map.of(), false, null), 0, null, java.util.OptionalLong.empty());
        assertFalse(none.header().contains("纪录"), "No record yet, nothing to show");
        assertEquals(RoundTab.from(snapshot(RoundPhase.RUNNING, PauseReason.NONE, 0, Map.of(), false, null), 0, null).header().lines().skip(1).findFirst(),
                none.header().lines().skip(1).findFirst());
        for (var phase : java.util.List.of(RoundPhase.WAITING, RoundPhase.COUNTDOWN, RoundPhase.SETTLING, RoundPhase.CELEBRATING, RoundPhase.ROTATING)) {
            var result = phase == RoundPhase.WAITING || phase == RoundPhase.COUNTDOWN ? null
                    : new RoundResult(phase == RoundPhase.CELEBRATING ? RoundResult.Kind.COMPLETED : RoundResult.Kind.FAILED, null, "terminal");
            var text = RoundTab.from(snapshot(phase, PauseReason.NOT_RUNNING, 0, Map.of(), false, result), 0, null, record);
            assertFalse(text.header().contains("纪录"), phase + " is not the challenge");
        }
    }
    private static Participant human(String name, boolean online) {
        return Participant.of(UUID.randomUUID(), name, d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = online; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
    }
    private static RoundSnapshot snapshot(RoundPhase phase, PauseReason pause, long remaining,
            Map<UUID, Participant> players, boolean uncertain, RoundResult result) {
        return new RoundSnapshot(UUID.randomUUID(), 1, 12345, 1, RulesConfig.defaults(),
                phase, pause, 3_723_999_000_000L, remaining, players, false, uncertain, result);
    }
}
