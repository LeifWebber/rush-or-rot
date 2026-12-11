package dev.hardrush.core.lobby.plan;

import static dev.hardrush.core.lobby.plan.LobbyFunction.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class LobbyFunctionTest {
    @Test void requiredFunctionsAreEitherEnforcedAtPublishOrHaveAFallback() {
        var enforced = EnumSet.of(ASSEMBLY, COURTYARD, ALTAR_PAD, LANDING_CENTRAL, LANDING_MONSTER, LANDING_ALTAR, DISPLAY_SLOT);
        for (var f : LobbyFunction.values()) {
            if (!f.required()) continue;
            if (f.fallback() == Fallback.NONE) assertTrue(enforced.contains(f), f.id());
            else assertFalse(f.publishEnforced(), f.id());
        }
        assertEquals(enforced, EnumSet.copyOf(Arrays.stream(values()).filter(LobbyFunction::publishEnforced).toList()));
        assertEquals(29, values().length);
    }
    @Test void idsAreUniqueAndRoundTrip() {
        var ids = new HashSet<String>();
        for (var f : values()) { assertTrue(ids.add(f.id())); assertEquals(Optional.of(f), byId(f.id())); assertTrue(f.min() <= f.max()); }
        assertTrue(byId("nope").isEmpty());
    }
    @Test void blockRequirementsMatchTheTable() {
        assertTrue(VAULT.block().orElseThrow().matches("minecraft:vault", Map.of("ominous", "false", "facing", "north")));
        assertFalse(VAULT.block().orElseThrow().matches("minecraft:vault", Map.of("ominous", "true")));
        assertTrue(OMINOUS_VAULT.block().orElseThrow().matches("minecraft:vault", Map.of("ominous", "true")));
        assertTrue(LOCKER.block().orElseThrow().matches("minecraft:ender_chest", Map.of("facing", "north", "waterlogged", "false")));
        assertFalse(LOCKER.block().orElseThrow().matches("minecraft:chest", Map.of()));
        assertEquals(Set.of(Binding.BLOCK), LOCKER.bindings());
        assertTrue(LOCKER.required());
        assertEquals(Fallback.ENDER_CHEST, LOCKER.fallback());
        assertFalse(LOCKER.publishEnforced(), "Like the vaults: a draft needs one, an old pack gets a stand-in");
        assertEquals(1, LOCKER.min());
        assertEquals(Integer.MAX_VALUE, LOCKER.max());
        assertTrue(ALTAR_LIGHT.block().orElseThrow().matches("minecraft:tinted_glass", Map.of()));
        assertTrue(STATUS.block().isEmpty() && CREDITS.block().isEmpty());
        assertEquals(Set.of(Binding.MODEL, Binding.CLICK), MERCHANT.bindings());
        assertTrue(LANDING_ALTAR.publishEnforced());
        assertFalse(PODIUM.required());
        assertEquals(Set.of(Binding.POINT), PODIUM.bindings());
        for (var archive : List.of(ARCHIVE_SLOT, ARCHIVE_PREV, ARCHIVE_NEXT, ARCHIVE_INDEX, ARCHIVE_TITLE)) {
            assertFalse(archive.required(), archive.id());
            assertEquals(0, archive.min(), archive.id());
            assertEquals(Fallback.NONE, archive.fallback(), archive.id());
        }
        assertEquals(60, ARCHIVE_SLOT.max());
        assertEquals(Set.of(Binding.POINT), ARCHIVE_SLOT.bindings());
        assertEquals(Set.of(Binding.TEXT), ARCHIVE_TITLE.bindings());
        assertEquals(Integer.MAX_VALUE, RULES.max());
        for (var stand : List.of(AUTHOR_SLOT, COAUTHOR_SLOT)) {
            assertFalse(stand.required(), stand.id());
            assertEquals(0, stand.min(), stand.id());
            assertEquals(Set.of(Binding.POINT), stand.bindings());
            assertTrue(BoothSpacing.FUNCTIONS.contains(stand), stand.id());
        }
        assertEquals(8, AUTHOR_SLOT.max());
        assertEquals(32, COAUTHOR_SLOT.max());
    }
}
