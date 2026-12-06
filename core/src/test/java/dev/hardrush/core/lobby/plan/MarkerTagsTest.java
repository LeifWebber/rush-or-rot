package dev.hardrush.core.lobby.plan;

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
        var spec = ok(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.flood",
                "hardrush.mat.minecraft+lime_wool", "other_plugin_tag"));
        assertEquals(Set.of("minecraft:lime_wool"), spec.materials());
        assertEquals(new MarkerSpec(LobbyFunction.COURTYARD, Binding.ZONE, ZoneShape.BOX, Set.of(), 4, 3, 5),
                ok(tags("hardrush.marker", "hardrush.fn.courtyard", "hardrush.as.zone", "hardrush.shape.box", "hardrush.box.4.3.5")));
    }
    /** Issue #162: a box keeps only its materials' blocks as floor; the tags are the flood's. */
    @Test void boxZonesTakeMaterialsToo() {
        var spec = ok(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.box", "hardrush.box.6.4.6",
                "hardrush.mat.minecraft+oak_slab"));
        assertEquals(MarkerSpec.box(LobbyFunction.ASSEMBLY, 6, 4, 6, Set.of("minecraft:oak_slab")), spec);
        assertTrue(MarkerTags.format(spec).contains("hardrush.mat.minecraft+oak_slab"));
        assertThrows(IllegalArgumentException.class, () -> new MarkerSpec(LobbyFunction.RULES, Binding.CLICK, null, Set.of("minecraft:stone"), 0, 0, 0),
                "Only zones carry materials");
    }
    /** Design 4.6: an archive stand's rank, one tag, 1 to 5, and on archive stands alone. */
    @Test void archiveStandsTakeARank() {
        var ranked = MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT).withRank(2);
        assertEquals(ranked, ok(MarkerTags.format(ranked)));
        assertTrue(MarkerTags.format(ranked).contains("hardrush.rank.2"));
        assertEquals(0, ok(MarkerTags.format(MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT))).rank());
        var stand = new String[] {"hardrush.marker", "hardrush.fn.archive_slot", "hardrush.as.point"};
        for (var bad : List.of("hardrush.rank.0", "hardrush.rank.6", "hardrush.rank.x", "hardrush.rank.01"))
            assertTrue(errors(MarkerTags.parseMarker(with(stand, bad))).getFirst().contains("名次写法不对"), bad);
        errors(MarkerTags.parseMarker(with(stand, "hardrush.rank.1", "hardrush.rank.2")));
        assertTrue(errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.podium", "hardrush.as.point", "hardrush.rank.1")))
                .getFirst().contains("档案展位"));
    }
    private static Set<String> with(String[] base, String... more) {
        var out = tags(base);
        out.addAll(List.of(more));
        return out;
    }
    @Test void eachRuleRejects() {
        assertTrue(errors(MarkerTags.parseMarker(tags("hardrush.fn.rules", "hardrush.as.click"))).getFirst().contains("hardrush.marker"));
        assertEquals(1, errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.as.click"))).size());
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.rules", "hardrush.fn.history", "hardrush.as.click")));
        assertTrue(errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.bogus", "hardrush.as.click"))).getFirst().contains("未知的功能"));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.rules")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.rules", "hardrush.as.click", "hardrush.as.model")));
        assertTrue(errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.rules", "hardrush.as.wave"))).getFirst().contains("未知的绑定形态"));
        assertTrue(errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.rules", "hardrush.as.point"))).getFirst().contains("【规则】"));
        // Zone shape rules.
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.flood", "hardrush.shape.box")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.blob")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.flood", "hardrush.box.1.1.1")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.flood", "hardrush.mat.minecraft:lime_wool")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.flood", "hardrush.mat.Lime")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.box")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.box", "hardrush.box.1.1.1", "hardrush.box.2.2.2")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.box", "hardrush.box.1.1.1", "hardrush.mat.minecraft:stone")));
        for (var bad : List.of("65.1.1", "1.1", "1.1.1.1", "-1.1.1", "a.1.1", "1..1"))
            errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.zone", "hardrush.shape.box", "hardrush.box." + bad)));
        // Non-zone bindings carry no shape data.
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.landing_central", "hardrush.as.point", "hardrush.shape.box")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.landing_central", "hardrush.as.point", "hardrush.mat.minecraft+stone")));
        errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.landing_central", "hardrush.as.point", "hardrush.box.1.1.1")));
        assertTrue(errors(MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.rules", "hardrush.as.click", "hardrush.colour.red")))
                .getFirst().contains("无法识别的标签"));
    }
    @Test void triggersDeriveTheirBinding() {
        assertTrue(MarkerTags.parseTrigger(tags("some_tag"), false).isEmpty());
        assertEquals(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK), ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("hardrush.fn.rules"), false).orElseThrow()).spec());
        assertEquals(MarkerSpec.simple(LobbyFunction.MERCHANT, Binding.CLICK), ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("hardrush.fn.merchant", "x"), false).orElseThrow()).spec());
        assertEquals(MarkerSpec.simple(LobbyFunction.CREDITS, Binding.TEXT), ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("hardrush.fn.credits"), false).orElseThrow()).spec());
        errors(MarkerTags.parseTrigger(tags("hardrush.fn.assembly"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("hardrush.fn.vault"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("hardrush.fn.rules", "hardrush.fn.history"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("hardrush.fn.rules", "hardrush.as.click"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("hardrush.marker", "hardrush.fn.rules"), false).orElseThrow());
        errors(MarkerTags.parseTrigger(tags("hardrush.fn.nope"), false).orElseThrow());
    }
    @Test void aSeatEntityBindsAsASeatOnlyForFunctionsTakingSeats() {
        assertEquals(MarkerSpec.simple(LobbyFunction.ASSEMBLY, Binding.SEAT),
                ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("hardrush.fn.assembly"), true).orElseThrow()).spec());
        assertEquals(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK),
                ((MarkerTags.Ok) MarkerTags.parseTrigger(tags("hardrush.fn.rules"), true).orElseThrow()).spec(), "A cushion can still be a click trigger");
        assertTrue(errors(MarkerTags.parseTrigger(tags("hardrush.fn.assembly"), false).orElseThrow()).getFirst().contains("能坐的实体"),
                "An armor stand is no seat");
        errors(MarkerTags.parseTrigger(tags("hardrush.fn.courtyard"), true).orElseThrow());
        assertEquals("席位", MarkerTags.bindingName(Binding.SEAT));
        assertEquals(MarkerSpec.simple(LobbyFunction.ASSEMBLY, Binding.SEAT),
                ((MarkerTags.Ok) MarkerTags.parseMarker(tags("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.seat"))).spec(), "A bed's marker");
    }
    @Test void triggerGivesTheSpecOnlyWhenTheTagsParse() {
        assertEquals(Optional.of(MarkerSpec.simple(LobbyFunction.ASSEMBLY, Binding.SEAT)), MarkerTags.trigger(tags("hardrush.fn.assembly"), true));
        assertTrue(MarkerTags.trigger(tags("some_tag"), true).isEmpty());
        assertTrue(MarkerTags.trigger(tags("hardrush.fn.assembly", "hardrush.fn.rules"), true).isEmpty(), "Two functions bind none");
        assertTrue(MarkerTags.trigger(tags("hardrush.fn.assembly", "hardrush.native-body"), true).isEmpty());
    }
    @Test void lobbyBindingTagsAreTheMarkersAndTheirPrefixes() {
        for (var tag : List.of("hardrush.marker", "hardrush.fn.assembly", "hardrush.as.click", "hardrush.shape.box", "hardrush.mat.minecraft+stone", "hardrush.box.1.1.1"))
            assertTrue(MarkerTags.lobbyBinding(tag), tag);
        for (var tag : List.of("hardrush.native-body", "hardrush.summon-owner=abc", "hardrush.foo", "hardrush.markers", "fn.assembly", "hardrush"))
            assertFalse(MarkerTags.lobbyBinding(tag), tag);
        assertTrue(MarkerTags.ours("hardrush.foo"));
        assertFalse(MarkerTags.ours("hardrushfoo"));
    }
    @Test void materialTagsSwapColons() {
        assertEquals("hardrush.mat.minecraft+lime_wool", MarkerTags.materialTag("minecraft:lime_wool"));
        assertEquals(Optional.of("mymod:deco/floor_1"), MarkerTags.materialId("hardrush.mat.mymod+deco/floor_1"));
        assertTrue(MarkerTags.materialId("hardrush.mat.lime_wool").isEmpty());
        assertTrue(MarkerTags.materialId("hardrush.mat.a+b+c").isEmpty());
        assertTrue(MarkerTags.materialId("hardrush.fn.a+b").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> MarkerTags.materialTag("Lime"));
    }
}
