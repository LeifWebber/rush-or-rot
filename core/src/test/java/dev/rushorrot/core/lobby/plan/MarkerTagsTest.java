package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class MarkerTagsTest {
    static MarkerSpec ok(Set<String> tags) {
        var parsed = MarkerTags.parseMarker(tags);
        if (parsed instanceof MarkerTags.Failed f) fail(f.errors().toString());
        return ((MarkerTags.Ok) parsed).spec();
    }
    static List<String> errors(MarkerTags.Parsed parsed) {
        return assertInstanceOf(MarkerTags.Failed.class, parsed).errors();
    }
    static Set<String> tags(String... tags) { return new HashSet<>(List.of(tags)); }

    @Test void everyFunctionAndBindingRoundTrips() {
        for (var f : LobbyFunction.values())
            for (var b : f.bindings()) {
                var specs = b == Binding.ZONE
                        ? List.of(MarkerSpec.flood(f, Set.of()), MarkerSpec.flood(f, Set.of("minecraft:lime_wool", "minecraft:green_wool")), MarkerSpec.box(f, 3, 2, 64),
                                MarkerSpec.box(f, 8, 6, 8, Set.of("minecraft:oak_slab", "minecraft:oak_stairs")))
                        : List.of(MarkerSpec.simple(f, b));
                for (var spec : specs) assertEquals(spec, ok(MarkerTags.format(spec)), f + " " + b);
            }
    }
    @Test void parsesTagsAsWrittenByHandAndIgnoresForeignTags() {
        var spec = ok(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.flood",
                "ror.mat.minecraft+lime_wool", "other_plugin_tag"));
        assertEquals(Set.of("minecraft:lime_wool"), spec.materials());
        assertEquals(new MarkerSpec(LobbyFunction.COURTYARD, Binding.ZONE, ZoneShape.BOX, Set.of(), 4, 3, 5),
                ok(tags("ror.marker", "ror.fn.courtyard", "ror.as.zone", "ror.shape.box", "ror.box.4.3.5")));
    }
    /** Issue #162: a box keeps only its materials' blocks as floor; the tags are the flood's. */
    @Test void boxZonesTakeMaterialsToo() {
        var spec = ok(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box", "ror.box.6.4.6",
                "ror.mat.minecraft+oak_slab"));
        assertEquals(MarkerSpec.box(LobbyFunction.ASSEMBLY, 6, 4, 6, Set.of("minecraft:oak_slab")), spec);
        assertTrue(MarkerTags.format(spec).contains("ror.mat.minecraft+oak_slab"));
        assertThrows(IllegalArgumentException.class, () -> new MarkerSpec(LobbyFunction.RULES, Binding.CLICK, null, Set.of("minecraft:stone"), 0, 0, 0),
                "Only zones carry materials");
    }
    /** Design 4.6: an archive stand's rank, one tag, 1 to 5, and on archive stands alone. */
    @Test void archiveStandsTakeARank() {
        var ranked = MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT).withRank(2);
        assertEquals(ranked, ok(MarkerTags.format(ranked)));
        assertTrue(MarkerTags.format(ranked).contains("ror.rank.2"));
        assertEquals(0, ok(MarkerTags.format(MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT))).rank());
        var stand = new String[] {"ror.marker", "ror.fn.archive_slot", "ror.as.point"};
        for (var bad : List.of("ror.rank.0", "ror.rank.6", "ror.rank.x", "ror.rank.01"))
            assertTrue(errors(MarkerTags.parseMarker(with(stand, bad))).getFirst().contains("名次写法不对"), bad);
        errors(MarkerTags.parseMarker(with(stand, "ror.rank.1", "ror.rank.2")));
        assertTrue(errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.podium", "ror.as.point", "ror.rank.1")))
                .getFirst().contains("档案展位"));
    }
    private static Set<String> with(String[] base, String... more) {
        var out = tags(base);
        out.addAll(List.of(more));
        return out;
    }
    @Test void eachRuleRejects() {
        assertTrue(errors(MarkerTags.parseMarker(tags("ror.fn.rules", "ror.as.click"))).getFirst().contains("ror.marker"));
        assertEquals(1, errors(MarkerTags.parseMarker(tags("ror.marker", "ror.as.click"))).size());
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.rules", "ror.fn.history", "ror.as.click")));
        assertTrue(errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.bogus", "ror.as.click"))).getFirst().contains("未知的功能"));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.rules")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.rules", "ror.as.click", "ror.as.model")));
        assertTrue(errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.rules", "ror.as.wave"))).getFirst().contains("未知的绑定形态"));
        assertTrue(errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.rules", "ror.as.point"))).getFirst().contains("【规则】"));
        // Zone shape rules.
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.flood", "ror.shape.box")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.blob")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.flood", "ror.box.1.1.1")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.flood", "ror.mat.minecraft:lime_wool")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.flood", "ror.mat.Lime")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box", "ror.box.1.1.1", "ror.box.2.2.2")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box", "ror.box.1.1.1", "ror.mat.minecraft:stone")));
        for (var bad : List.of("65.1.1", "1.1", "1.1.1.1", "-1.1.1", "a.1.1", "1..1"))
            errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box", "ror.box." + bad)));
        // Non-zone bindings carry no shape data.
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.landing_central", "ror.as.point", "ror.shape.box")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.landing_central", "ror.as.point", "ror.mat.minecraft+stone")));
        errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.landing_central", "ror.as.point", "ror.box.1.1.1")));
        assertTrue(errors(MarkerTags.parseMarker(tags("ror.marker", "ror.fn.rules", "ror.as.click", "ror.colour.red")))
                .getFirst().contains("无法识别的标签"));
    }
    @Test void triggersDeriveTheirBinding() {
        assertTrue(MarkerTags.parseTrigger(tags("some_tag"), false).isEmpty());
        assertEquals(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK), ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("ror.fn.rules"), false).orElseThrow()).spec());
        assertEquals(MarkerSpec.simple(LobbyFunction.MERCHANT, Binding.CLICK), ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("ror.fn.merchant", "x"), false).orElseThrow()).spec());
        assertEquals(MarkerSpec.simple(LobbyFunction.CREDITS, Binding.TEXT), ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("ror.fn.credits"), false).orElseThrow()).spec());
        errors(MarkerTags.parseTrigger(tags("ror.fn.assembly"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("ror.fn.vault"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("ror.fn.rules", "ror.fn.history"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("ror.fn.rules", "ror.as.click"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("ror.marker", "ror.fn.rules"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("ror.fn.nope"), false).orElseThrow());
    }
    @Test void aSeatEntityBindsAsASeatOnlyForFunctionsTakingSeats() {
        assertEquals(MarkerSpec.simple(LobbyFunction.ASSEMBLY, Binding.SEAT),
                ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("ror.fn.assembly"), true).orElseThrow()).spec());
        assertEquals(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK),
                ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("ror.fn.rules"), true).orElseThrow()).spec(), "A cushion can still be a click trigger");
        assertTrue(errors(MarkerTags.parseTrigger(tags("ror.fn.assembly"), false).orElseThrow()).getFirst().contains("能坐的实体"),
                "An armor stand is no seat");
        errors(MarkerTags.parseTrigger(tags("ror.fn.courtyard"), true).orElseThrow());
        assertEquals("席位", MarkerTags.bindingName(Binding.SEAT));
        assertEquals(MarkerSpec.simple(LobbyFunction.ASSEMBLY, Binding.SEAT),
                ((MarkerTags.Ok) MarkerTags.parseMarker(tags("ror.marker", "ror.fn.assembly", "ror.as.seat"))).spec(), "A bed's marker");
    }
    @Test void triggerGivesTheSpecOnlyWhenTheTagsParse() {
        assertEquals(Optional.of(MarkerSpec.simple(LobbyFunction.ASSEMBLY, Binding.SEAT)), MarkerTags.trigger(tags("ror.fn.assembly"), true));
        assertTrue(MarkerTags.trigger(tags("some_tag"), true).isEmpty());
        assertTrue(MarkerTags.trigger(tags("ror.fn.assembly", "ror.fn.rules"), true).isEmpty(), "Two functions bind none");
        assertTrue(MarkerTags.trigger(tags("ror.fn.assembly", "ror.native-body"), true).isEmpty());
    }
    @Test void lobbyBindingTagsAreTheMarkersAndTheirPrefixes() {
        for (var tag : List.of("ror.marker", "ror.fn.assembly", "ror.as.click", "ror.shape.box", "ror.mat.minecraft+stone", "ror.box.1.1.1", "ror.rank.2"))
            assertTrue(MarkerTags.lobbyBinding(tag), tag);
        for (var tag : List.of("ror.native-body", "ror.summon-owner=abc", "ror.foo", "ror.markers", "fn.assembly", "ror"))
            assertFalse(MarkerTags.lobbyBinding(tag), tag);
        assertTrue(MarkerTags.ours("ror.foo"));
        assertFalse(MarkerTags.ours("rorfoo"));
    }
    @Test void materialTagsSwapColons() {
        assertEquals("ror.mat.minecraft+lime_wool", MarkerTags.materialTag("minecraft:lime_wool"));
        assertEquals(Optional.of("mymod:deco/floor_1"), MarkerTags.materialId("ror.mat.mymod+deco/floor_1"));
        assertTrue(MarkerTags.materialId("ror.mat.lime_wool").isEmpty());
        assertTrue(MarkerTags.materialId("ror.mat.a+b+c").isEmpty());
        assertTrue(MarkerTags.materialId("ror.fn.a+b").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> MarkerTags.materialTag("Lime"));
    }
}
