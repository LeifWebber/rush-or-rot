package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;
import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.core.round.*;
import org.junit.jupiter.api.Test;

class LobbyFoundationTest {
    @Test void campPlanHasSafePurposeSeparationAndStableSpacedSlots() {
        var plan = CampPlanFixture.build(8, 4, 8);
        for (var purpose : Landing.values())
            for (var point : LandingRules.candidates(plan, purpose))
                assertEquals(purpose == Landing.RESTORE_READY, plan.inZone(LobbyFunction.ASSEMBLY, point.x(), point.y(), point.z(), false), purpose.name());
        var slots = plan.points(LobbyFunction.DISPLAY_SLOT);
        assertEquals(20, slots.stream().distinct().count());
        for (var a : slots) for (var b : slots) {
            if (!a.equals(b)) assertTrue(Math.hypot(a.x()-b.x(), a.z()-b.z()) >= 3);
            assertTrue(plan.bounds().contains(a.x(), a.y(), a.z()));
        }
        var pad = plan.zones(LobbyFunction.ALTAR_PAD).getFirst();
        var center = pad.center();
        assertFalse(pad.contains(center.x(), center.y(), center.z(), false), "The beacon is not a standing cell");
        for (var foot : LandingRules.candidates(plan, Landing.ALTAR))
            assertFalse(plan.inZone(LobbyFunction.ALTAR_PAD, foot.x(), foot.y() + 1, foot.z(), true), "Arrival never starts a rite");
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            double x = center.x() + dx, z = center.z() + dz;
            assertEquals(Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && (dx != 0 || dz != 0), pad.contains(x, center.y(), z, false));
            assertFalse(plan.inZone(LobbyFunction.ASSEMBLY, x, center.y() - 1, z, true));
            assertFalse(plan.inZone(LobbyFunction.COURTYARD, x, center.y() - 1, z, true));
        }
    }
    @Test void progressAndRecoveryBeatFacilityHintsAndExpireDeterministically() {
        var hints = new LobbyHints();
        hints.offer("facility", LobbyHints.Priority.FACILITY, "入口", 100);
        hints.offer("search", LobbyHints.Priority.PROGRESS, "搜索中", 20);
        hints.offer("target", LobbyHints.Priority.TARGET, "目标", 30);
        assertEquals("搜索中", hints.current(10).orElseThrow());
        hints.offer("recovery", LobbyHints.Priority.RECOVERY, "隔离", 15);
        assertEquals("隔离", hints.current(10).orElseThrow());
        assertEquals("目标", hints.current(20).orElseThrow());
        hints.clear("target"); assertEquals("入口", hints.current(21).orElseThrow());
        assertTrue(hints.current(100).isEmpty());
    }
}
