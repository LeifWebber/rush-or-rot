package dev.rushorrot.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import dev.rushorrot.persistence.IncompatibleStoreException;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Issue #185: competition data a start cannot use (another store schema, another snapshot format, or unreadable) moves
 * aside with everything naming its rounds; nothing else moves, and the competition never stops on it.
 */
class UnusableCompetitionDataTest {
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
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, true);
        var discarded = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        String name = "rush_or_rot/discarded/20261213-080910-store" + (SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1);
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
        assertFalse(Files.exists(target.resolve(UnusableCompetitionData.MARKER)), "A finished move leaves no marker");
        try (var left = Files.list(world.resolve("players/data"))) { assertEquals(0, left.count(), "Vanilla gets its directory back, empty"); }
        // The moved store is the old one, whole: the WAL it carried is still readable there.
        assertEquals(java.util.OptionalInt.of(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1),
                SqliteRoundStore.incompatibleSchema(target.resolve(RoundStoragePaths.DATABASE)));
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + target.resolve(RoundStoragePaths.DATABASE));
             var rows = raw.createStatement().executeQuery("SELECT COUNT(*) FROM old_data")) {
            assertTrue(rows.next()); assertEquals(20, rows.getInt(1));
        }
        assertTrue(discarded.notice().contains("战绩和历史已清空") && discarded.notice().contains("不兼容"), discarded.notice());
        plain(discarded.notice());
        assertTrue(discarded.logLine().contains(name) && discarded.logLine().contains("schema " + (SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1)),
                discarded.logLine());
        // The competition now starts over on a fresh store; the next start finds nothing to discard.
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test").close();
        assertTrue(UnusableCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty());
    }

    @Test void aNewerStoreMovesAsideTooAndSaysItCanGoBack() throws Exception {
        database(SqliteRoundStore.RECORDS_VERSION + 1, false);
        var discarded = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertTrue(discarded.newer());
        assertTrue(discarded.notice().contains("换回新版本"), discarded.notice());
        plain(discarded.notice());
        assertTrue(discarded.logLine().contains("先移走新比赛在原位置生成的同名文件"), discarded.logLine());
        assertFalse(Files.exists(world.resolve(RoundStoragePaths.DATABASE)));
    }

    @Test void aStoreOfThisSchemaHoldingAnotherSnapshotFormatMovesAsideBeforeTheRestore() throws Exception {
        // As after an update that changed only the snapshot format: the tables open, their latest round does not.
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        var round = RoundEngine.create(UUID.randomUUID(), 3, 5, RulesConfig.defaults(), () -> 0).committed();
        byte[] payload = RoundSnapshotCodec.encode(round);
        try (var store = new SqliteRoundStore(database, "test")) {
            store.commit(new SnapshotWrite(round.roundId(), -1, 0, payload, UUID.randomUUID(), "TEST_PREPARING"));
        }
        int stored = ByteBuffer.wrap(payload).getInt(4) - 1;
        ByteBuffer.wrap(payload).putInt(4, stored);
        // Whole and consistent, as the older build wrote it: only the format version differs.
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + database);
             var update = raw.prepareStatement("UPDATE round_snapshots SET payload = ?");
             var digest = raw.prepareStatement("UPDATE store_events SET payload_digest = ?")) {
            update.setBytes(1, payload);
            assertEquals(1, update.executeUpdate());
            digest.setBytes(1, java.security.MessageDigest.getInstance("SHA-256").digest(payload));
            assertEquals(1, digest.executeUpdate());
        }
        var discarded = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertEquals(new UnusableCompetitionData.Reason(UnusableCompetitionData.Cause.SNAPSHOT_VERSION, stored, stored + 1), discarded.reason());
        assertEquals("rush_or_rot/discarded/20261213-080910-snapshot" + stored, discarded.directory());
        assertTrue(Files.isRegularFile(world.resolve(discarded.directory()).resolve(RoundStoragePaths.DATABASE)));
        for (String path : MOVED) assertFalse(Files.exists(world.resolve(path)), path);
        assertTrue(discarded.notice().contains("不兼容"), discarded.notice());
        plain(discarded.notice());
        assertTrue(discarded.logLine().contains("轮次快照格式 schema " + stored), discarded.logLine());
    }

    @Test void aCurrentBlankOrMissingStoreMovesNothing() throws Exception {
        assertTrue(UnusableCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty(), "No store yet");
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test").close();
        assertTrue(UnusableCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty(), "The current schema");
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(UnusableCompetitionData.DISCARDED)));
    }

    @Test void aDamagedStoreWaitsForTheRestoreThenMovesAsideTooAndNeverStopsTheStart() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        Files.write(database, "not a database at all, long enough to fill a header ..........................................."
                .getBytes(StandardCharsets.UTF_8));
        // Before the full checkpoint restore, which may still repair it, a damaged store stays where it is.
        assertTrue(UnusableCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty());
        assertTrue(Files.isRegularFile(database));
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertFalse(Files.exists(world.resolve(UnusableCompetitionData.DISCARDED)));
        // After it, the competition starts over instead of stopping on a store nobody in game can repair.
        var heard = new ArrayList<Exception>();
        var discarded = UnusableCompetitionData.discardIfUnreadable(world, CLOCK, heard::add).orElseThrow();
        assertEquals(1, heard.size(), "Why it could not be read reaches the log");
        assertEquals(UnusableCompetitionData.Cause.UNREADABLE, discarded.reason().cause());
        assertEquals("rush_or_rot/discarded/20261213-080910-unreadable", discarded.directory());
        assertTrue(Files.isRegularFile(world.resolve(discarded.directory()).resolve(RoundStoragePaths.DATABASE)));
        for (String path : MOVED) assertFalse(Files.exists(world.resolve(path)), path);
        for (String path : KEPT) assertTrue(Files.isRegularFile(world.resolve(path)), path);
        assertTrue(discarded.notice().contains("读不出来"), discarded.notice());
        plain(discarded.notice());
        // A fresh store opens; the next start finds nothing more to move.
        new SqliteRoundStore(database, "test").close();
        assertTrue(UnusableCompetitionData.discardIfUnreadable(world, CLOCK, heard::add).isEmpty());
        assertEquals(1, heard.size());
    }

    @Test void aStoreThatOpensIsNeverMovedByEitherPass() throws Exception {
        Path database = world.resolve(RoundStoragePaths.DATABASE);
        Files.createDirectories(database.getParent());
        var round = RoundEngine.create(UUID.randomUUID(), 3, 5, RulesConfig.defaults(), () -> 0).committed();
        try (var store = new SqliteRoundStore(database, "test")) {
            store.commit(new SnapshotWrite(round.roundId(), -1, 0, RoundSnapshotCodec.encode(round), UUID.randomUUID(), "TEST_PREPARING"));
        }
        assertTrue(UnusableCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty());
        assertTrue(UnusableCompetitionData.discardIfUnreadable(world, CLOCK, failure -> fail(failure)).isEmpty());
        for (String path : MOVED) assertTrue(Files.isRegularFile(world.resolve(path)), path);
    }

    @Test void aMoveCutShortIsFinishedByTheNextStart() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        // As a start that died after moving the profiles: the marker stands, the rest is still in place.
        Path target = world.resolve(UnusableCompetitionData.DISCARDED).resolve("20261212-000000-store9");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(UnusableCompetitionData.MARKER), "STORE_VERSION\n9\n" + SqliteRoundStore.RECORDS_VERSION + "\n");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        var discarded = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertEquals("rush_or_rot/discarded/20261212-000000-store9", discarded.directory());
        for (String path : MOVED) assertTrue(Files.isRegularFile(target.resolve(path)), path);
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(UnusableCompetitionData.MARKER)));
        try (var entries = Files.list(world.resolve(UnusableCompetitionData.DISCARDED))) { assertEquals(1, entries.count()); }
    }

    @Test void aPathRecreatedAfterAFailedMoveGoesBesideTheMovedOneAndNeverBlocks() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        Path target = world.resolve(UnusableCompetitionData.DISCARDED).resolve("20261212-000000-store9");
        Files.createDirectories(target.resolve("rush_or_rot"));
        Files.writeString(target.resolve(UnusableCompetitionData.MARKER), "STORE_VERSION\n9\n" + SqliteRoundStore.RECORDS_VERSION + "\n");
        Files.move(world.resolve("rush_or_rot/profiles"), target.resolve("rush_or_rot/profiles"));
        // The failed start went on: the session failed on the old store, but the profiles directory came back, empty.
        Files.createDirectories(world.resolve("rush_or_rot/profiles"));
        var discarded = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertEquals("rush_or_rot/discarded/20261212-000000-store9", discarded.directory());
        assertTrue(Files.isRegularFile(target.resolve("rush_or_rot/profiles/p/transition.bin")), "The first move is untouched");
        assertTrue(Files.isDirectory(target.resolve("rush_or_rot/profiles~2")), "The recreated one goes beside it");
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(world.resolve("rush_or_rot/profiles")));
        assertFalse(Files.exists(target.resolve(UnusableCompetitionData.MARKER)));
    }

    @Test void aFinishThatFailedAfterTheDatabaseMovedLeavesTheNewCompetitionAlone() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        var first = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        Path target = world.resolve(first.directory());
        // As if deleting the marker had failed: the competition started over and wrote its own state.
        Files.writeString(target.resolve(UnusableCompetitionData.MARKER), "STORE_VERSION\n9\n" + SqliteRoundStore.RECORDS_VERSION + "\n");
        new SqliteRoundStore(world.resolve(RoundStoragePaths.DATABASE), "test").close();
        touch("rush_or_rot/profiles/q/transition.bin");
        UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertTrue(Files.isRegularFile(world.resolve(RoundStoragePaths.DATABASE)), "The new store stays");
        assertTrue(Files.isRegularFile(world.resolve("rush_or_rot/profiles/q/transition.bin")), "The new profiles stay");
        assertFalse(Files.exists(target.resolve("rush_or_rot/profiles~2")));
        assertFalse(Files.exists(target.resolve(UnusableCompetitionData.MARKER)));
        assertTrue(UnusableCompetitionData.discardIfIncompatible(world, CLOCK).isEmpty());
    }

    @Test void aMarkerThatCannotBeReadStillHasItsMoveFinished() throws Exception {
        database(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, false);
        Path target = world.resolve(UnusableCompetitionData.DISCARDED).resolve("20261212-000000-store9");
        Files.createDirectories(target);
        Files.writeString(target.resolve(UnusableCompetitionData.MARKER), "9\n");
        var discarded = UnusableCompetitionData.discardIfIncompatible(world, CLOCK).orElseThrow();
        assertEquals(UnusableCompetitionData.Cause.UNREADABLE, discarded.reason().cause(), "Only the explanation is lost");
        assertTrue(Files.isRegularFile(target.resolve(RoundStoragePaths.DATABASE)));
        assertFalse(Files.exists(target.resolve(UnusableCompetitionData.MARKER)));
    }

    @Test void adviceForAStoreThatCouldNotBeMovedNamesNoStorageRepair() {
        String advice = StorageFailure.advice(new java.util.concurrent.CompletionException(
                new IncompatibleStoreException(SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, SqliteRoundStore.RECORDS_VERSION)));
        assertTrue(advice.contains("版本不兼容") && advice.contains("rush_or_rot/discarded"), advice);
        assertFalse(advice.contains("recheck-storage") || advice.contains("retry-world") || advice.contains("保留原始文件"), advice);
    }

    /** What an operator reads in game names no version number, path, command or exception. */
    private static void plain(String text) {
        for (String technical : List.of("schema", "rush_or_rot", "/", "Exception", "recheck", "SQL", "Rush or Rot")) {
            assertFalse(text.contains(technical), technical + " in: " + text);
        }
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
