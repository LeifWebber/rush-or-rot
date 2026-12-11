package dev.rushorrot.lobby.pack;

import static dev.rushorrot.lobby.pack.PackFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import org.junit.jupiter.api.Test;

final class LobbyPlanJsonTest {
    @Test void planRoundTripsThroughText() throws PackException {
        var plan = plan();
        var text = LobbyPlanJson.write(LobbyPlanJson.planToJson(plan));
        assertEquals(plan, LobbyPlanJson.planFromJson(LobbyPlanJson.parse(text), BOUNDS));
        // Stable: writing what was read gives the same text.
        assertEquals(text, LobbyPlanJson.write(LobbyPlanJson.planToJson(LobbyPlanJson.planFromJson(LobbyPlanJson.parse(text), BOUNDS))));
        assertTrue(text.contains("\"cells\": [\n"), text);
        assertTrue(text.contains("[0, 63, -1]"), text);
        assertTrue(text.contains("\"type\": \"box\""), text);
    }

    /** Design 4.6: the ranked archive stands, and only they, are written; a plan without any reads as before. */
    @Test void archiveRanksRoundTrip() throws PackException {
        var base = plan();
        var first = new dev.rushorrot.core.lobby.plan.Point(-2.5, 65, 4.5, 180);
        var second = new dev.rushorrot.core.lobby.plan.Point(-4.5, 64, 4.5, 180);
        var auto = new dev.rushorrot.core.lobby.plan.Point(-0.5, 64, 4.5, 180);
        var points = new java.util.EnumMap<>(base.points());
        points.put(dev.rushorrot.core.lobby.plan.LobbyFunction.ARCHIVE_SLOT, java.util.List.of(auto, second, first));
        var plan = new dev.rushorrot.core.lobby.plan.LobbyPlan(base.bounds(), base.triggers(), base.models(), points, base.zones(),
                base.altarLights(), base.texts(), base.seats(), java.util.Map.of(first, 1, second, 2));
        var text = LobbyPlanJson.write(LobbyPlanJson.planToJson(plan));
        var read = LobbyPlanJson.planFromJson(LobbyPlanJson.parse(text), BOUNDS);
        assertEquals(plan, read);
        assertEquals(java.util.List.of(first, second, auto), read.archiveStands());
        assertEquals(2, LobbyPlanJson.planToJson(plan).getAsJsonArray("archive_ranks").size());
        assertFalse(LobbyPlanJson.planToJson(base).has("archive_ranks"));
        // A rank out of range, or for a point that is no stand, is a broken pack, not a crash.
        var json = LobbyPlanJson.planToJson(plan);
        json.getAsJsonArray("archive_ranks").get(0).getAsJsonObject().addProperty("rank", 6);
        reject(json);
        json = LobbyPlanJson.planToJson(plan);
        json.getAsJsonArray("archive_ranks").get(0).getAsJsonObject().add("point", JsonParser.parseString("[9.5, 64, 9.5, 0]"));
        reject(json);
    }

    @Test void packRoundTripsManifestAndPlan() throws PackException {
        var json = LobbyPlanJson.parse(new String(json(manifest(), plan()), java.nio.charset.StandardCharsets.UTF_8));
        var manifest = LobbyPlanJson.manifestFromJson(json);
        assertEquals(manifest(), manifest);
        assertEquals(plan(), LobbyPlanJson.planFromPack(json, manifest.bounds()));
    }

    @Test void packLookRoundTripsAndIsLeftOutWhenUnset() throws PackException {
        var m = manifest();
        var looked = new dev.rushorrot.core.lobby.plan.PackManifest(m.format(), m.id(), m.name(), m.credits(), m.version(), m.created(),
                m.modVersion(), m.dataVersion(), m.bounds(), new dev.rushorrot.core.lobby.plan.PackLook("minecraft:cherry_sapling", true, "樱花林里的营地"));
        var text = new String(json(looked, plan()), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(text.contains("\"item\": \"minecraft:cherry_sapling\""), text);
        assertEquals(looked, LobbyPlanJson.manifestFromJson(LobbyPlanJson.parse(text)));
        // A pack without a look writes neither key, and one from before looks existed reads as NONE.
        var plain = new String(json(m, plan()), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(plain.contains("\"icon\""), plain);
        assertFalse(plain.contains("\"description\""), plain);
        assertEquals(dev.rushorrot.core.lobby.plan.PackLook.NONE, LobbyPlanJson.manifestFromJson(LobbyPlanJson.parse(plain)).look());
        // Glint alone is kept without an item.
        var glintOnly = new dev.rushorrot.core.lobby.plan.PackLook(null, true, null);
        var o = new JsonObject();
        LobbyPlanJson.lookToJson(glintOnly, o);
        assertEquals(glintOnly, LobbyPlanJson.lookFromJson(o));
        var broken = LobbyPlanJson.parse(text);
        broken.add("icon", JsonParser.parseString("\"minecraft:stone\""));
        assertThrows(PackException.class, () -> LobbyPlanJson.manifestFromJson(broken));
    }

    @Test void descriptionRoundTripsAndMayBeLongerThanOtherStrings() throws PackException {
        var m = manifest();
        var described = new dev.rushorrot.core.lobby.plan.PackManifest(m.format(), m.id(), m.name(), m.credits(), m.version(), m.created(),
                m.modVersion(), m.dataVersion(), m.bounds(), new dev.rushorrot.core.lobby.plan.PackLook(null, false, "樱花树下的大厅\n第二行 有空格"));
        var text = new String(json(described, plan()), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(described, LobbyPlanJson.manifestFromJson(LobbyPlanJson.parse(text)));
        var plain = new String(json(m, plan()), java.nio.charset.StandardCharsets.UTF_8);
        var nulled = LobbyPlanJson.parse(plain);
        nulled.add("description", com.google.gson.JsonNull.INSTANCE);
        assertNull(LobbyPlanJson.manifestFromJson(nulled).look().description());
        var wrong = LobbyPlanJson.parse(plain);
        wrong.addProperty("description", 3);
        assertThrows(PackException.class, () -> LobbyPlanJson.manifestFromJson(wrong));
        // Longer than other strings may be, up to the cap the look itself reports.
        var long_ = LobbyPlanJson.parse(plain);
        long_.addProperty("description", "字".repeat(1001));
        assertEquals(1, LobbyPlanJson.manifestFromJson(long_).problems(256, DATA_VERSION).size());
        var huge = LobbyPlanJson.parse(plain);
        huge.addProperty("description", "字".repeat(2001));
        assertThrows(PackException.class, () -> LobbyPlanJson.manifestFromJson(huge));
    }

    @Test void creditsReadStringsAndObjectsAndDropBrokenIdentities() throws PackException {
        var plain = LobbyPlanJson.parse(new String(json(manifest(), plan()), java.nio.charset.StandardCharsets.UTF_8));
        // Every credit an object; optional parts left out.
        assertEquals("{\"name\":\"LeifWebber\",\"account\":\"LeifWebber\"}", plain.getAsJsonArray("authors").get(0).toString());
        assertFalse(plain.has("coauthors"), "no co-authors, no key");
        var o = LobbyPlanJson.parse("""
                {"authors": ["Steve", "Steve Builder", {"name": "小叶", "account": "LeifWebber", "uuid": "not-a-uuid",
                   "skin": {"value": "", "signature": "x"}}],
                 "coauthors": [{"name": "阿明", "uuid": "00000000-0000-0001-0000-000000000002", "skin": {"value": "dGV4"}},
                   {"name": "坏皮肤", "skin": {"value": "%s"}}, {"name": "怪签名", "skin": {"value": "dGV4", "signature": 3}}]}
                """.formatted("x".repeat(dev.rushorrot.core.round.PlayerSkin.MAX_BYTES + 1)));
        var credits = LobbyPlanJson.creditsFromJson(o);
        assertEquals(java.util.List.of(Credit.named("Steve"), new Credit("Steve Builder", null, null, null), new Credit("小叶", "LeifWebber", null, null)),
                credits.authors(), "a string is the name and, when it can be, the account; a broken uuid or skin is dropped");
        assertEquals(new Credit("阿明", null, new java.util.UUID(1, 2), new dev.rushorrot.core.round.PlayerSkin("dGV4", null)), credits.coauthors().get(0));
        assertNull(credits.coauthors().get(1).skin(), "too long a skin is dropped");
        assertNull(credits.coauthors().get(2).skin());
        // Round trip with every field, and the manifest refuses what is not a name.
        var full = new PackCredits(java.util.List.of(new Credit("小叶", "LeifWebber", new java.util.UUID(1, 2), new dev.rushorrot.core.round.PlayerSkin("dGV4", "c2ln"))),
                java.util.List.of(Credit.named("Bea")));
        var written = new JsonObject();
        LobbyPlanJson.creditsToJson(full, written);
        assertEquals(full, LobbyPlanJson.creditsFromJson(LobbyPlanJson.parse(LobbyPlanJson.write(written))));
        assertThrows(PackException.class, () -> LobbyPlanJson.creditsFromJson(LobbyPlanJson.parse("{\"authors\": [{\"account\": \"a\"}]}")));
        assertThrows(PackException.class, () -> LobbyPlanJson.creditsFromJson(LobbyPlanJson.parse("{\"authors\": [3]}")));
        assertThrows(PackException.class, () -> LobbyPlanJson.creditsFromJson(LobbyPlanJson.parse("{\"coauthors\": \"Bea\"}")));
    }

    @Test void creditsDropUnsendableSkinsAndNonCanonicalUuids() throws PackException {
        var o = LobbyPlanJson.parse("""
                {"authors": [{"name": "长签名", "uuid": "00000000-0000-0001-0000-000000000002", "skin": {"value": "dGV4", "signature": "%s"}},
                   {"name": "刚好", "skin": {"value": "dGV4", "signature": "%s"}},
                   {"name": "短组", "uuid": "1-2-3-4-5"}, {"name": "大写", "uuid": "0000000A-0000-0001-0000-000000000002"}]}
                """.formatted("s".repeat(dev.rushorrot.record.PlayerSkins.MAX_SIGNATURE + 1), "s".repeat(dev.rushorrot.record.PlayerSkins.MAX_SIGNATURE)));
        var authors = LobbyPlanJson.creditsFromJson(o).authors();
        assertEquals(new Credit("长签名", null, new java.util.UUID(1, 2), null), authors.get(0),
                "a signature no client could be sent drops the skin, never the credit or its UUID");
        assertNotNull(authors.get(1).skin(), "a signature of exactly 1024 is sent");
        assertNull(authors.get(2).id(), "a short-grouped UUID is not taken");
        assertEquals(new java.util.UUID(0xA00000001L, 2), authors.get(3).id(), "the canonical form in any case is");
    }

    @Test void thirtyTwoCreditsWithSkinsFitTheManifestCap() {
        var skin = new dev.rushorrot.core.round.PlayerSkin("v".repeat(dev.rushorrot.core.round.PlayerSkin.MAX_BYTES), "s".repeat(dev.rushorrot.core.round.PlayerSkin.MAX_BYTES));
        var credits = java.util.stream.IntStream.range(0, 32).mapToObj(i -> new Credit("名".repeat(32), "Player" + i, new java.util.UUID(0, i), skin)).toList();
        var m = manifest();
        var crowded = new dev.rushorrot.core.lobby.plan.PackManifest(m.format(), m.id(), m.name(), new PackCredits(credits.subList(0, 8), credits.subList(8, 32)),
                m.version(), m.created(), m.modVersion(), m.dataVersion(), m.bounds(), m.look());
        // The longest skins PlayerSkin accepts (real ones are about 3 KB) still leave 400 KB of the cap for the plan.
        assertTrue(json(crowded, plan()).length < PackFile.MAX_MANIFEST_BYTES * 3 / 5, String.valueOf(json(crowded, plan()).length));
    }

    @Test void installationRoundTripsThroughCurrentJson() throws PackException {
        var installation = new LobbyInstallation(3, "rush_or_rot:lobby_3",
                new LobbyInstallation.Pack("default", "默认营地", 2, new dev.rushorrot.core.lobby.plan.PackCredits(
                        java.util.List.of(new dev.rushorrot.core.lobby.plan.Credit("小叶", "LeifWebber", new java.util.UUID(1, 2),
                                new dev.rushorrot.core.round.PlayerSkin("dGV4dHVyZXM=", "c2ln"))),
                        java.util.List.of(dev.rushorrot.core.lobby.plan.Credit.named("粉丝"))), "ab".repeat(32),
                        new dev.rushorrot.core.lobby.plan.PackLook("minecraft:bundle", true, "云海之上的营地")),
                plan(), LobbyInstallation.State.COMPLETE);
        var text = LobbyPlanJson.write(LobbyPlanJson.installationToJson(installation));
        assertEquals(installation, LobbyPlanJson.installationFromJson(LobbyPlanJson.parse(text)));
        assertTrue(text.contains("\"state\": \"COMPLETE\""), text);
        var unknown = LobbyPlanJson.parse(text.replace("\"COMPLETE\"", "\"PREPARED\""));
        assertTrue(assertThrows(PackException.class, () -> LobbyPlanJson.installationFromJson(unknown)).getMessage().contains("PREPARED"));
        var noPlan = LobbyPlanJson.parse(text);
        noPlan.remove("plan");
        assertThrows(PackException.class, () -> LobbyPlanJson.installationFromJson(noPlan));
    }

    @Test void entityTriggersHaveNoBlockFields() {
        var trigger = LobbyPlanJson.planToJson(plan()).getAsJsonArray("triggers").get(1).getAsJsonObject();
        assertEquals("history", trigger.get("function").getAsString());
        assertFalse(trigger.has("block"));
        assertFalse(trigger.has("block_id"));
    }

    @Test void unknownFunctionsAndZoneTypesAreRejected() {
        var json = LobbyPlanJson.planToJson(plan());
        json.getAsJsonArray("triggers").get(0).getAsJsonObject().addProperty("function", "teleporter");
        assertTrue(reject(json).contains("teleporter"));

        json = LobbyPlanJson.planToJson(plan());
        json.getAsJsonObject("points").add("spawn_pad", new JsonArray());
        assertTrue(reject(json).contains("spawn_pad"));

        json = LobbyPlanJson.planToJson(plan());
        json.getAsJsonObject("zones").getAsJsonArray("assembly").get(0).getAsJsonObject().addProperty("type", "sphere");
        assertTrue(reject(json).contains("sphere"));
    }

    @Test void malformedShapesAreRejectedNotThrown() {
        var json = LobbyPlanJson.planToJson(plan());
        // A point function under zones breaks a LobbyPlan invariant.
        json.getAsJsonObject("zones").add("landing_central", json.getAsJsonObject("zones").get("assembly"));
        reject(json);
        json = LobbyPlanJson.planToJson(plan());
        json.getAsJsonArray("altar_lights").set(0, JsonParser.parseString("[1.5, 2, 3]"));
        reject(json);
        json = LobbyPlanJson.planToJson(plan());
        json.getAsJsonArray("models").get(0).getAsJsonObject().add("point", JsonParser.parseString("[1, 2, 3]"));
        reject(json);
        json = LobbyPlanJson.planToJson(plan());
        json.add("triggers", new JsonObject());
        reject(json);
    }

    @Test void oversizedArraysAreRejected() {
        var json = LobbyPlanJson.planToJson(plan());
        var cells = new JsonArray();
        for (int i = 0; i <= LobbyPlanJson.MAX_CELLS; i++) cells.add(JsonParser.parseString("[" + i + ", 63, 0]"));
        json.getAsJsonObject("zones").getAsJsonArray("assembly").get(0).getAsJsonObject().add("cells", cells);
        assertTrue(reject(json).contains("上限"));

        json = LobbyPlanJson.planToJson(plan());
        var triggers = new JsonArray();
        var one = json.getAsJsonArray("triggers").get(0);
        for (int i = 0; i <= LobbyPlanJson.MAX_ITEMS; i++) triggers.add(one);
        json.add("triggers", triggers);
        assertTrue(reject(json).contains("上限"));
    }

    @Test void seatsRoundTripAndArePlainlyAbsentWhenNone() throws PackException {
        assertFalse(LobbyPlanJson.planToJson(plan()).has("seats"));
        var plan = plan().withSeats(dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, java.util.List.of(
                new dev.rushorrot.core.lobby.plan.Seat.Ride(new dev.rushorrot.core.lobby.plan.Point(4.5, 64, 4.5, 90), 2),
                new dev.rushorrot.core.lobby.plan.Seat.Bed(new dev.rushorrot.core.lobby.plan.Cell(6, 64, 6))))
                // Issue #161: the altar's seats travel the same way.
                .withSeats(dev.rushorrot.core.lobby.plan.LobbyFunction.ALTAR_PAD, java.util.List.of(
                        new dev.rushorrot.core.lobby.plan.Seat.Bed(new dev.rushorrot.core.lobby.plan.Cell(8, 64, 6))));
        var text = LobbyPlanJson.write(LobbyPlanJson.planToJson(plan));
        assertEquals(plan, LobbyPlanJson.planFromJson(LobbyPlanJson.parse(text), BOUNDS));
        assertTrue(text.contains("\"type\": \"bed\"") && text.contains("\"altar_pad\""), text);
    }

    @Test void malformedSeatsAreRejected() {
        var plan = plan().withSeats(dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, java.util.List.of(
                new dev.rushorrot.core.lobby.plan.Seat.Ride(new dev.rushorrot.core.lobby.plan.Point(4.5, 64, 4.5, 90), 1)));
        var json = LobbyPlanJson.planToJson(plan);
        seat(json).addProperty("capacity", 3);
        reject(json);
        json = LobbyPlanJson.planToJson(plan);
        seat(json).addProperty("type", "hammock");
        assertTrue(reject(json).contains("hammock"));
        json = LobbyPlanJson.planToJson(plan);
        json.getAsJsonObject("seats").add("rules", json.getAsJsonObject("seats").remove("assembly"));
        reject(json);
    }

    private static JsonObject seat(JsonObject plan) {
        return plan.getAsJsonObject("seats").getAsJsonArray("assembly").get(0).getAsJsonObject();
    }

    private static String reject(JsonObject plan) {
        return assertThrows(PackException.class, () -> LobbyPlanJson.planFromJson(plan, BOUNDS)).getMessage();
    }
}
