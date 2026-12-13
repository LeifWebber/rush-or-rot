package dev.rushorrot.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.persistence.IncompatibleStoreException;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Issue #185: a round store of another schema moves aside with everything naming its rounds; nothing else moves. */
class IncompatibleCompetitionDataTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T08:09:10Z"), ZoneOffset.UTC);
    private static final List<String> MOVED = List.of("rush_or_rot/profiles/p/transition.bin", "rush_or_rot/full-checkpoints/latest",
            "rush_or_rot/round-worlds/r.json", "dimensions/rush_or_rot/round_abc/overworld/level.dat", "players/data/p.dat");
    private static final List<String> KEPT = List.of("rush_or_rot/lobby/current.json", "rush_or_rot/workshop/permissions.json",
            "dimensions/rush_or_rot/lobby_1/region.mca", "dimensions/rush_or_rot/workshop_2/region.mca",
            "players/advancements/p.json", "players/stats/p.json", "level.dat", "region/r.0.0.mca");
    @TempDir Path temporary;
    private Path world;

    @BeforeEach void world() throws Exception {
        world = temporary.toRealPath().resolve("world");
        for (String path : MOVED) touch(path);
        for (String path : KEPT) touch(path);
    }

    @Test void anOlderStoreMovesAsideWithEverythingNamingItsRounds() throws Exception {
        database(SqliteRoundStore.SCHEMA_VERSION - 1, true);
        var discarded = IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        String name = "rush_or_rot/discarded/20261213-080910-schema" + (SqliteRoundStore.SCHEMA_VERSION - 1);
        assertEquals(name, discarded.directory());
        assertFalse(discarded.newer());
        Path target = world.resolve(name);
        for (String path : MOVED) {
            assertFalse(Files.exists(world.resolve(path)), path);
            assertTrue(Files.isRegularFile(target.resolve(path)), path);
        }
        for (String path : KEPT) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE + "-wal")));
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(IncompatibleCompetitionData.MARKER)), "A finished move leaves no marker");
        try (var left = Files.list(world.resolve("players/data"))) { assertEquals(0, left.count(), "Vanilla gets its directory back, empty"); }
        // The moved store is the old one, whole: the WAL it carried is still readable there.
        assertEquals(java.util.OptionalInt.of(SqliteRoundStore.SCHEMA_VERSION - 1),
                SqliteRoundStore.incompatibleSchema(target.resolve(RoundStoragePaths.DATABASE)));
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + target.resolve(RoundStoragePaths.DATABASE));
             var rows = raw.createStatement().executeQuery("SELECT COUNT(*) FROM old_data")) {
            assertTrue(rows.next()); assertEquals(20, rows.getInt(1));
        }
        assertTrue(discarded.notice().contains("战绩和历史已清空") && discarded.notice().contains(name), discarded.notice());
        assertFalse(discarded.notice().contains("Rush or Rot"));
        // The competition now starts over on a fresh store; the next start finds nothing to discard.
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test").close();
        assertTrue(IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty());
    }

    @Test void aNewerStoreMovesAsideTooAndSaysItCanGoBack() throws Exception {
        database(SqliteRoundStore.SCHEMA_VERSION + 1, false);
        var discarded = IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertTrue(discarded.newer());
        assertTrue(discarded.notice().contains("换回新版本"), discarded.notice());
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE)));
    }

    @Test void aCurrentBlankOrMissingStoreMovesNothing() throws Exception {
        assertTrue(IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty(), "No store yet");
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test").close();
        assertTrue(IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty(), "The current schema");
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(IncompatibleCompetitionData.DISCARDED)));
    }

    @Test void aDamagedStoreIsNeverDiscarded() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.write(database, "not a database at all, long enough to fill a header ..........................................."
                .getBytes(StandardCharsets.UTF_8));
        assertThrows(SQLException.class, () -> IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK));
        assertTrue(Files.isRegularFile(database));
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(IncompatibleCompetitionData.DISCARDED)));
    }

    @Test void aMoveCutShortIsFinishedByTheNextStart() throws Exception {
        database(SqliteRoundStore.SCHEMA_VERSION - 1, false);
        // As a start that died after moving the profiles: the marker stands, the rest is still in place.
        Path target = world.resolve(IncompatibleCompetitionData.DISCARDED).resolve("20261212-000000-schema9");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(IncompatibleCompetitionData.MARKER), "9\n" + SqliteRoundStore.SCHEMA_VERSION + "\n");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        var discarded = IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertEquals("rush_or_rot/discarded/20261212-000000-schema9", discarded.directory());
        for (String path : MOVED) assertTrue(Files.isRegularFile(target.resolve(path)), path);
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(IncompatibleCompetitionData.MARKER)));
        try (var entries = Files.list(world.resolve(IncompatibleCompetitionData.DISCARDED))) { assertEquals(1, entries.count()); }
    }

    @Test void aPathRecreatedAfterAFailedMoveGoesBesideTheMovedOneAndNeverBlocks() throws Exception {
        database(SqliteRoundStore.SCHEMA_VERSION - 1, false);
        Path target = world.resolve(IncompatibleCompetitionData.DISCARDED).resolve("20261212-000000-schema9");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(IncompatibleCompetitionData.MARKER), "9\n" + SqliteRoundStore.SCHEMA_VERSION + "\n");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        // The failed start went on: the session failed on the old store, but the profiles directory came back, empty.
        Files.createDirectories(world.resolve("rush_or_rot/profiles"));
        var discarded = IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertEquals("rush_or_rot/discarded/20261212-000000-schema9", discarded.directory());
        assertTrue(Files.isRegularFile(target.resolve("rush_or_rot/profiles/p/transition.bin")), "The first move is untouched");
        assertTrue(Files.isDirectory(target.resolve("rush_or_rot/profiles~2")), "The recreated one goes beside it");
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(world.resolve("rush_or_rot/profiles")));
        assertFalse(Files.exists(target.resolve(IncompatibleCompetitionData.MARKER)));
    }

    @Test void aFinishThatFailedAfterTheDatabaseMovedLeavesTheNewCompetitionAlone() throws Exception {
        database(SqliteRoundStore.SCHEMA_VERSION - 1, false);
        var first = IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        Path target = world.resolve(first.directory());
        // As if deleting the marker had failed: the competition started over and wrote its own state.
        Files.writeString(target.resolve(IncompatibleCompetitionData.MARKER), "9\n" + SqliteRoundStore.SCHEMA_VERSION + "\n");
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test").close();
        touch("rush_or_rot/profiles/q/transition.bin");
        IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertTrue(Files.isRegularFile(world.resolve(RoundStoragePaths.DATABASE)), "The new store stays");
        assertTrue(Files.isRegularFile(world.resolve("rush_or_rot/profiles/q/transition.bin")), "The new profiles stay");
        assertFalse(Files.exists(target.resolve("rush_or_rot/profiles~2")));
        assertFalse(Files.exists(target.resolve(IncompatibleCompetitionData.MARKER)));
        assertTrue(IncompatibleCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty());
    }

    @Test void adviceForAStoreThatCouldNotBeMovedNamesNoStorageRepair() {
        String advice = StorageFailure.advice(new java.util.concurrent.CompletionException(
                new IncompatibleStoreException(SqliteRoundStore.SCHEMA_VERSION - 1, SqliteRoundStore.SCHEMA_VERSION)));
        assertTrue(advice.contains("版本不兼容") && advice.contains("rush_or_rot/discarded"), advice);
        assertFalse(advice.contains("recheck-storage") || advice.contains("retry-world") || advice.contains("保留原始文件"), advice);
    }

    /** An old store in WAL mode; with {@code unmerged}, its rows are still only in the WAL, as after a crash. */
    private void database(int version, boolean unmerged) throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Path live = unmerged ? temporary.toRealPath().resolve("live.sqlite") : database;
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + live); var sql = raw.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA wal_autocheckpoint=0");
            sql.execute("CREATE TABLE old_data(value TEXT)");
            sql.execute("PRAGMA user_version=" + version);
            for (int i = 0; i < 20; i++) sql.execute("INSERT INTO old_data VALUES ('row " + i + "')");
            if (unmerged) for (String suffix : new String[] {"", "-wal", "-shm"}) Files.copy(Path.of(live + suffix), Path.of(database + suffix));
        }
    }

    private void touch(String path) throws IOException {
        Path file = world.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, path, StandardCharsets.UTF_8);
    }
}
