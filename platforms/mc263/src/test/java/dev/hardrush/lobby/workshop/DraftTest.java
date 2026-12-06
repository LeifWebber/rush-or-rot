package dev.hardrush.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.lobby.plan.Box;
import dev.hardrush.core.lobby.plan.Cell;
import dev.hardrush.core.lobby.plan.PackLook;
import dev.hardrush.core.lobby.plan.PackManifest;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.lobby.workshop.DraftCredits;
import dev.hardrush.lobby.pack.PackException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DraftTest {
    @Test
    void rangeIsTheWorldBorderSquare() {
        var draft = Draft.create("draft1", "测试", "空白", 256);
        assertEquals(new Box(new Cell(-128, -64, -128), new Cell(127, 319, 127)), draft.range(-64, 319));
        var moved = draft.withBorder(8, -8, 96);
        assertEquals(new Box(new Cell(-40, 0, -56), new Cell(55, 10, 39)), moved.range(0, 10));
    }

    @Test
    void rangeFromAPackCoversItsBoundsFarFromTheOrigin() {
        for (var bounds : List.of(new Box(new Cell(4990, 63, -20), new Cell(5053, 70, 43)),
                new Box(new Cell(-7001, 0, 300), new Cell(-6997, 5, 300)), new Box(new Cell(10, 0, 10), new Cell(265, 0, 265)))) {
            var center = DraftImport.horizontalCenter(bounds);
            for (int diameter : List.of(64, 128, 256)) {
                int size = DraftImport.diameterFor(diameter, bounds, 256);
                var range = Draft.create("draft1", "测试", "包库", diameter).withBorder(center.x(), center.z(), size).range(0, 100);
                assertTrue(range.contains(new Cell(bounds.min().x(), 50, bounds.min().z())) && range.contains(new Cell(bounds.max().x(), 50, bounds.max().z())),
                        bounds + " in " + range);
                assertTrue(size >= diameter && size <= 256);
            }
        }
        assertEquals(96, DraftImport.diameterFor(64, new Box(new Cell(0, 0, 0), new Cell(63, 0, 9)), 256));
    }

    @Test
    void namesFollowThePackNameRules() throws PackException {
        var draft = Draft.create("draft1", "旧名", "空白", 256).ready().withPack("old-camp-3f9a", 3);
        var renamed = draft.withName("新营地");
        assertEquals("新营地", renamed.name());
        assertEquals(draft, renamed.withName("旧名"), "Renaming touches nothing else");
        assertEquals(renamed, WorkshopStorage.fromJson(WorkshopStorage.toJson(renamed)));
        assertThrows(IllegalArgumentException.class, () -> draft.withName(" "));
        var longest = "名".repeat(dev.hardrush.core.lobby.plan.PackManifest.MAX_NAME);
        assertEquals(longest, draft.withName(longest).name());
        assertThrows(IllegalArgumentException.class, () -> draft.withName(longest + "名"));
    }

    @Test
    void draftJsonKeepsEntryBottomAndRange() throws PackException {
        var draft = Draft.create("draft2", "名字", "存档 a", 256).ready()
                .withParticipant(UUID.randomUUID(), "A").withBorder(3, 4, 64).withBottomY(60)
                .withEntry(new Point(1.5, 65, -2.5, 90)).withPack("cherry-sanctum", 2);
        assertEquals(draft, WorkshopStorage.fromJson(WorkshopStorage.toJson(draft)));
        var bare = Draft.create("draft3", "空", "空白", 128);
        assertEquals(bare, WorkshopStorage.fromJson(WorkshopStorage.toJson(bare)));
    }

    @Test
    void packIdRoundTripsAndIsNullWithoutTheField() throws PackException {
        var fresh = Draft.create("draft1", "雪地营地", "空白", 128).ready();
        assertNull(fresh.packId());
        assertEquals(0, fresh.publishedVersion());
        var json = WorkshopStorage.toJson(fresh);
        assertTrue(json.get("pack_id").isJsonNull());
        assertEquals(fresh, WorkshopStorage.fromJson(json));
        var inherited = fresh.withPack("cherry-sanctum", 1);
        assertEquals("cherry-sanctum", WorkshopStorage.fromJson(WorkshopStorage.toJson(inherited)).packId());
        var old = WorkshopStorage.toJson(inherited);
        old.remove("pack_id");
        assertNull(WorkshopStorage.fromJson(old).packId(), "A draft.json from before pack ids reads as having none");
    }

    @Test
    void publishingMovesTheDraftAlongItsPack() {
        var draft = Draft.create("draft2", "樱花圣所", "包库 cherry-sanctum-v1.hrlobby", 128).ready().withPack("cherry-sanctum", 1);
        var next = draft.withPack("cherry-sanctum", 2);
        assertEquals("cherry-sanctum", next.packId());
        assertEquals(2, next.publishedVersion());
        var renamed = next.withName("新名字");
        assertEquals("cherry-sanctum", renamed.packId(), "Renaming keeps the pack id");
        var forked = renamed.withPack("xin-camp-0a1b", 1);
        assertEquals("xin-camp-0a1b", forked.packId());
        assertEquals(1, forked.publishedVersion());
        assertThrows(IllegalArgumentException.class, () -> draft.withPack("Not An Id", 1));
    }

    @Test
    void creditsLookAndNewLobbyDefaultAndValidate() {
        var draft = Draft.create("draft1", "营地", "空白", 128);
        assertSame(DraftCredits.FOLLOW, draft.credits());
        assertEquals(PackLook.NONE, draft.look());
        assertFalse(draft.newLobby());
        var longest = "字".repeat(PackLook.MAX_DESCRIPTION);
        assertEquals(longest, draft.withLook(PackLook.NONE.withDescription(longest)).look().description());
        assertThrows(IllegalArgumentException.class, () -> draft.withLook(PackLook.NONE.withDescription(longest + "字")));
        assertThrows(NullPointerException.class, () -> draft.withCredits(null));
        var set = draft.withCredits(DraftCredits.seeded(List.of("原作者"))).withLook(PackLook.NONE.withDescription("简介")).withNewLobby(true);
        var moved = set.ready().withName("新名").withBorder(1, 2, 64).withBottomY(3).withEntry(new Point(0, 64, 0, 0))
                .withParticipant(UUID.randomUUID(), "A");
        assertEquals(set.credits(), moved.credits(), "other changes keep the new fields");
        assertEquals("简介", moved.look().description());
        assertTrue(moved.newLobby());
    }

    @Test
    void newLobbyDropsThePackIdUntilPublished() {
        var draft = Draft.create("draft1", "樱花圣所", "包库", 128).ready().withPack("cherry-sanctum", 1);
        assertEquals("cherry-sanctum", draft.continuedPackId());
        var fork = draft.withNewLobby(true);
        assertNull(fork.continuedPackId());
        assertEquals("cherry-sanctum", fork.packId(), "the old id stays for people to see");
        var published = fork.withPack("ying-hua-0a1b", 1);
        assertFalse(published.newLobby(), "after publishing as a new lobby the draft continues that new id");
        assertEquals("ying-hua-0a1b", published.continuedPackId());
    }

    @Test
    void authorsApplyTheCreditsToTheParticipants() {
        UUID alex = new UUID(0, 1), bea = new UUID(0, 2), cy = new UUID(0, 3);
        var draft = Draft.create("draft1", "营地", "空白", 128).ready().withParticipant(alex, "Alex").withParticipant(bea, "Bea");
        assertEquals(List.of("Alex", "Bea"), draft.authors());
        var edited = draft.withCredits(DraftCredits.edited(List.of("Alex", "外援"), List.of(alex, bea))).withParticipant(cy, "Cy");
        assertEquals(List.of("Alex", "外援", "Cy"), edited.authors());
    }

    @Test
    void newFieldsRoundTripAndOldFilesReadAsDefaults() throws PackException {
        var draft = Draft.create("draft1", "营地", "空白", 128).ready()
                .withCredits(new DraftCredits(List.of("Alex", "外援"), Set.of(new UUID(0, 1), new UUID(0, 2))))
                .withLook(new PackLook("minecraft:bundle", true, "第一行\n  第二行")).withNewLobby(true);
        var json = WorkshopStorage.toJson(draft);
        assertEquals(draft, WorkshopStorage.fromJson(json));
        assertTrue(json.get("credits").isJsonObject());
        var follow = WorkshopStorage.toJson(Draft.create("draft2", "营地", "空白", 128));
        assertTrue(follow.get("credits").isJsonNull());
        assertFalse(follow.has("description"));
        assertFalse(follow.get("new_lobby").getAsBoolean());
        var old = WorkshopStorage.toJson(draft);
        old.remove("credits");
        old.remove("description");
        old.remove("icon");
        old.remove("new_lobby");
        var read = WorkshopStorage.fromJson(old);
        assertSame(DraftCredits.FOLLOW, read.credits());
        assertEquals(PackLook.NONE, read.look());
        assertFalse(read.newLobby());
        var tooLong = WorkshopStorage.toJson(draft);
        tooLong.addProperty("description", "字".repeat(PackLook.MAX_DESCRIPTION + 1));
        assertThrows(PackException.class, () -> WorkshopStorage.fromJson(tooLong));
    }
}
