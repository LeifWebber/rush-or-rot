package dev.rushorrot.persistence;

import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.core.round.DragonDeathArbiter;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import dev.rushorrot.core.round.UnsupportedSnapshotSchemaException;
import dev.rushorrot.core.record.*;
import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.rushorrot.core.book.HistoryBookComposer;
import dev.rushorrot.core.book.ReportFacts;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Durable, Minecraft-independent storage. Calls serialize on one connection and may block for IO.
 *
 * <p>One SQLite file holds two groups of tables, versioned apart so that the round in play can be given up without
 * touching a single record:
 * <ul>
 *   <li><b>Live</b>: store events, round snapshots, operations, evidence and first-dragon terminals, at
 *       {@link #LIVE_VERSION} (kept in the one-row {@code live_schema} table). When they change shape, or the latest
 *       snapshot is in a {@link RoundSnapshotCodec} format this build no longer reads, {@link #resetLive} rebuilds them
 *       empty; only the round in play is lost.</li>
 *   <li><b>Records</b>: histories and their originals and revisions, participants, progress, advancements, the report
 *       ledger, finisher looks, crown ceremonies, seasons, their editions and notices, and the administrator ledger, at {@link #RECORDS_VERSION}
 *       ({@code PRAGMA user_version}). Never discarded by this build: a change of their format raises the version and
 *       comes with a migration, which the store runs as it opens the file for writing. They store nothing in the round
 *       snapshot format and reference no live table.</li>
 * </ul>
 * Both groups stay in one file because settling a round writes both in one transaction, which SQLite only makes atomic
 * within a file.
 */
public final class SqliteRoundStore implements AutoCloseable {
    /** The records version this build reads and writes. A fresh database is created at it in one step. */
    public static final int RECORDS_VERSION = 12;
    /** The oldest records version this build migrates to {@link #RECORDS_VERSION}; anything older is refused. */
    public static final int OLDEST_MIGRATABLE_VERSION = RecordsMigration.FROM;
    /** The live tables' version this build reads and writes; any other is refused until {@link #resetLive}. */
    public static final int LIVE_VERSION = 1;
    public static final int DEFAULT_BUSY_TIMEOUT_MILLIS = 1_000;

    private final Path databasePath;
    private final Connection connection;
    private final SqliteRecordIndex records;
    private final SqliteAdminIndex admins;
    /** The running build's whole mod version and rules version, recorded with every season it starts. */
    private final String modVersion;
    private final String rulesVersion;

    /**
     * {@code modVersion} is the running mod's version, recorded with every round this store settles; with
     * {@code rulesVersion}, the running build's rules version, it is the edition of every season this store starts.
     */
    public SqliteRoundStore(Path databasePath, String modVersion, String rulesVersion) throws IOException, SQLException {
        this(databasePath, DEFAULT_BUSY_TIMEOUT_MILLIS, modVersion, rulesVersion);
    }

    /**
     * Opens the database for writing: a blank one gets this build's schema; records from {@link #OLDEST_MIGRATABLE_VERSION}
     * up to this build's are migrated first, in one transaction ({@link UnmigratableRecordsException} when they cannot be). Refused with
     * {@link IncompatibleStoreException} for records of another version, and with {@link IncompatibleLiveDataException}
     * for live tables of another version.
     */
    public SqliteRoundStore(Path databasePath, int busyTimeoutMillis, String modVersion, String rulesVersion)
            throws IOException, SQLException {
        this(databasePath, busyTimeoutMillis, false, modVersion, rulesVersion, true);
    }

    /** A store opened for a tool or a check rather than a running build: it starts no season, so it has no versions to record. */
    private static SqliteRoundStore tool(Path databasePath, boolean readOnly, String purpose, boolean requireLive)
            throws IOException, SQLException {
        return new SqliteRoundStore(databasePath, DEFAULT_BUSY_TIMEOUT_MILLIS, readOnly, purpose, purpose, requireLive);
    }

    private SqliteRoundStore(Path databasePath, int busyTimeoutMillis, boolean readOnly, String modVersion, String rulesVersion,
            boolean requireLive) throws IOException, SQLException {
        if (busyTimeoutMillis < 0) throw new IllegalArgumentException("Negative busy timeout");
        this.modVersion = StoreValues.text(modVersion, "modVersion", 64);
        this.rulesVersion = StoreValues.text(rulesVersion, "rulesVersion", 64);
        this.databasePath = SafeDatabasePath.prepare(Objects.requireNonNull(databasePath, "databasePath"));
        var config = new SQLiteConfig();
        config.setBusyTimeout(busyTimeoutMillis);
        config.setReadOnly(readOnly);
        // Fabric/Knot can initialize the store before JDBC's service loader sees the mod class loader.
        // Connect directly through the bundled driver instead of depending on TCCL/SPI registration order.
        connection = new org.sqlite.JDBC().connect("jdbc:sqlite:" + this.databasePath, config.toProperties());
        records = new SqliteRecordIndex(connection, modVersion);
        admins = new SqliteAdminIndex(connection);
        try {
            var version = schemaVersion();
            requireSupported(version);
            if (readOnly) {
                // A read-only connection never migrates; schema 10's live tables are live version 1's, and from 11 on
                // live_schema says which they are.
                if (!migratable(version) && version != RECORDS_VERSION) {
                    throw new SQLException("Checkpoint inspection requires records schema " + OLDEST_MIGRATABLE_VERSION + " to "
                            + RECORDS_VERSION + ": " + version);
                }
                if (requireLive && version > RecordsMigration.FROM) requireLiveVersion();
                return;
            }
            try (var statement = connection.createStatement()) {
                try (var mode = statement.executeQuery("PRAGMA journal_mode=WAL")) {
                    if (!mode.next() || !"wal".equalsIgnoreCase(mode.getString(1))) {
                        throw new SQLException("SQLite WAL mode is unavailable");
                    }
                }
                statement.execute("PRAGMA synchronous=FULL");
            }
            // Foreign keys are still off, as rebuilding a table needs them, and cannot be switched inside a transaction.
            if (migratable(version)) transaction(() -> {
                // Another connection may have migrated the records while this one waited for the write lock.
                int lockedVersion = schemaVersion();
                if (migratable(lockedVersion)) migrateRecords(lockedVersion);
                else if (lockedVersion != RECORDS_VERSION) requireSupported(lockedVersion);
                return null;
            });
            try (var statement = connection.createStatement()) { statement.execute("PRAGMA foreign_keys=ON"); }
            if (version == 0) transaction(() -> {
                // Another connection may have created the schema while this one waited for the write lock.
                int lockedVersion = schemaVersion();
                if (lockedVersion == 0) createSchema();
                else requireSupported(lockedVersion);
                return null;
            });
            if (requireLive) requireLiveVersion();
        } catch (SQLException | RuntimeException | Error failure) {
            try { connection.close(); } catch (SQLException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    /**
     * Refuses a database this build cannot use: one from a newer build, or records older than any this build migrates.
     * Only {@code PRAGMA user_version} has been read; closing the connection may still checkpoint a leftover WAL into the main
     * file, which keeps the content and changes the files.
     */
    private static void requireSupported(int version) throws IncompatibleStoreException {
        if (!opens(version)) throw new IncompatibleStoreException(version, RECORDS_VERSION);
    }

    /**
     * This build opens a blank database, which it creates its schema in, one of its own records version, and one it
     * migrates; never any other.
     */
    private static boolean opens(int version) {
        return version == 0 || version == RECORDS_VERSION || migratable(version);
    }

    /** A records version this build migrates to {@link #RECORDS_VERSION} as it opens the file for writing. */
    private static boolean migratable(int version) {
        return version >= OLDEST_MIGRATABLE_VERSION && version < RECORDS_VERSION;
    }

    /** Every table and index of {@link #RECORDS_VERSION} and {@link #LIVE_VERSION}, created with the versions inside the caller's transaction. */
    private void createSchema() throws SQLException {
        createLiveTables();
        records.createTables();
        admins.createTables();
        createLiveSchema(LIVE_VERSION, null);
        try (var statement = connection.createStatement()) { statement.execute("PRAGMA user_version=" + RECORDS_VERSION); }
    }

    /**
     * The one-row {@code live_schema} table: the live tables' version and, after a live reset, the id of the reset that
     * made them, so a start resuming an interrupted reset can tell from the database alone whether it committed.
     */
    private void createLiveSchema(int version, UUID resetId) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE live_schema (id INTEGER PRIMARY KEY CHECK(id=1), version INTEGER NOT NULL CHECK(version>=1),
                        reset_id TEXT)
                    """);
        }
        try (var statement = connection.prepareStatement("INSERT INTO live_schema(id, version, reset_id) VALUES (1, ?, ?)")) {
            statement.setInt(1, version);
            statement.setString(2, resetId == null ? null : resetId.toString());
            statement.executeUpdate();
        }
    }

    /**
     * Records schema {@code from} to {@link #RECORDS_VERSION}, step by step in the caller's transaction with foreign keys
     * off, and before anything commits, every history verified as this build reads it and every foreign key checked:
     * <ul>
     *   <li>10 to 11: the conversion itself ({@link RecordsMigration}) and the live version (schema 10's live tables are
     *       live version 1's);</li>
     *   <li>11 to 12: the season editions and season notices, empty. A season without an edition is one that started
     *       before editions existed; the session records the running build's on it.</li>
     * </ul>
     */
    private void migrateRecords(int from) throws SQLException {
        if (from == RecordsMigration.FROM) {
            RecordsMigration.migrate(connection, this::terminalPayload);
            createLiveSchema(1, null);
        }
        if (from <= 11) records.createEditionTables();
        try (var statement = connection.createStatement()) { statement.execute("PRAGMA user_version=" + RECORDS_VERSION); }
        for (var history : records.allHistories()) verifyHistory(history);
        requireForeignKeys();
    }

    /** The live tables' version, as {@code live_schema} keeps it. */
    private int liveVersion() throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT version FROM live_schema WHERE id=1")) {
            if (!rows.next()) throw new SQLException("The live tables' version is missing");
            return rows.getInt(1);
        }
    }

    private void requireLiveVersion() throws SQLException {
        int live = liveVersion();
        if (live != LIVE_VERSION) throw new IncompatibleLiveDataException(live, LIVE_VERSION);
    }

    /**
     * The records version of an existing database this build refuses to open, or empty when it opens one: blank, of
     * {@link #RECORDS_VERSION}, or from {@link #OLDEST_MIGRATABLE_VERSION} up, which it migrates (a migration that finds a history
     * it cannot convert still fails as the store opens: {@link #probe} tells that apart). Says nothing of the live tables.
     * The version is read through SQLite on a read-only connection, so a version still in an unmerged WAL counts and the
     * WAL is never checkpointed; SQLite may still create or rebuild its {@code -wal}/{@code -shm} sidecars. A database that
     * cannot be read at all throws instead: damage is never mistaken for a version mismatch.
     */
    public static OptionalInt incompatibleSchema(Path database) throws IOException, SQLException {
        try (var connection = readOnly(database, "比赛数据库缺失：" + database)) {
            int version = userVersion(connection);
            return opens(version) ? OptionalInt.empty() : OptionalInt.of(version);
        }
    }

    /**
     * What this build makes of an existing database, read without writing it, migrating it or checkpointing its WAL: whether
     * its records stay (as they are, or migrated) or the whole file has to be set aside, and whether the round in play
     * resumes or the live tables need {@link #resetLive}. A database whose records stay passes SQLite's integrity checks
     * first; one that cannot be read or fails them throws, as do records an older version that fail any check the migration
     * makes before it writes ({@link #verifyMigratable}) for damage rather than for an old snapshot format, which is
     * {@link StoreProbe.Records#UNMIGRATABLE}. What passes here, a writing open migrates.
     */
    public static StoreProbe probe(Path database) throws IOException, SQLException {
        int version;
        try (var connection = readOnly(database, "比赛数据库缺失：" + database)) { version = userVersion(connection); }
        if (version > RECORDS_VERSION) return new StoreProbe(StoreProbe.Records.NEWER, version, false);
        if (version != 0 && version < OLDEST_MIGRATABLE_VERSION) return new StoreProbe(StoreProbe.Records.OBSOLETE, version, false);
        if (version == 0) return new StoreProbe(StoreProbe.Records.CURRENT, 0, true);
        try (var store = tool(database, true, "probe", false)) {
            store.checkIntegrity();
            var records = migratable(version) ? StoreProbe.Records.MIGRATABLE : StoreProbe.Records.CURRENT;
            if (migratable(version)) {
                try { store.verifyMigratable(version); }
                catch (UnmigratableRecordsException unmigratable) { return new StoreProbe(StoreProbe.Records.UNMIGRATABLE, version, false); }
            }
            // Schema 10 keeps no live_schema: its live tables are live version 1's.
            if (version != RecordsMigration.FROM && store.liveVersion() != LIVE_VERSION) return new StoreProbe(records, version, false);
            return new StoreProbe(records, version, store.latestDecodes());
        }
    }

    /**
     * Every check the migration from records {@code version} makes before it writes anything, without writing: the schema
     * 10 conversion's (digests, revision chains and their replay, and each original's first-dragon terminal as schema 10
     * verified it), and for later versions every history as this build verifies it. Throws
     * {@link UnmigratableRecordsException} for a history in a snapshot format this build no longer reads, an
     * {@link SQLException} for anything else. The migration runs the same checks again inside its transaction.
     */
    private void verifyMigratable(int version) throws SQLException {
        if (version == RecordsMigration.FROM) RecordsMigration.verify(connection, this::terminalPayload);
        else for (var history : records.allHistories()) verifyHistory(history);
    }

    /**
     * The SETTLING snapshot of {@code round}'s first-dragon terminal, verified with every event and evidence row it rests on
     * ({@link #storedTerminal}); empty when the round has no terminal. Reads the live tables, which a migration finds as the
     * older build left them.
     */
    private Optional<byte[]> terminalPayload(String round) throws SQLException {
        UUID roundId;
        try { roundId = UUID.fromString(round); }
        catch (IllegalArgumentException invalid) { throw new SQLException("Invalid round id: " + round, invalid); }
        return storedTerminal(roundId).map(terminal -> terminal.data().snapshot().payload());
    }

    /**
     * Whether this build reads the latest round snapshot: false for one in a {@link RoundSnapshotCodec} format it no longer
     * reads, true with no snapshot at all. Any other failure is damage.
     */
    private boolean latestDecodes() throws SQLException {
        var latest = latestRow();
        if (latest.isEmpty()) return true;
        try { RoundSnapshotCodec.decode(latest.orElseThrow().payload()); return true; }
        catch (UnsupportedSnapshotSchemaException old) { return false; }
        catch (IllegalArgumentException invalid) { throw new SQLException("Stored round snapshot cannot be decoded", invalid); }
    }

    /**
     * Gives up the round in play and keeps every record: in one transaction, drops every live table (whatever live version
     * made them) and recreates this build's, empty, at {@link #LIVE_VERSION}, and deletes what rounds that never settled left
     * in the records (participants, progress, advancements). Settled rounds, seasons and the whole administrator ledger
     * stay. Records of an older version this build migrates are migrated first, as for any writing open; records this build
     * cannot open are refused, unchanged. The database passes SQLite's integrity checks before this returns.
     */
    public static void resetLive(Path database) throws IOException, SQLException { resetLive(database, Optional.empty()); }

    /** {@link #resetLive(Path, Optional, UUID)} under an id of its own, for a caller that never resumes it. */
    public static SeasonUpgrade.Result resetLive(Path database, Optional<SeasonUpgrade> upgrade) throws IOException, SQLException {
        return resetLive(database, upgrade, UUID.randomUUID());
    }

    /**
     * {@link #resetLive(Path)}, and with an {@code upgrade}, in the same transaction, the current season moves onto its
     * rules (docs/plan/赛季与版本升级.md, section 3):
     * <ul>
     *   <li>the season's edition already carries them: nothing more ({@link SeasonUpgrade.Outcome#UNCHANGED}), so a reset
     *       done again after an interruption changes nothing;</li>
     *   <li>a round of the season has settled since its first: a new season starts with the round the server opens next,
     *       audited as {@code NEW_SEASON} by {@link SeasonUpgrade#ACTOR}, its edition marked automatic
     *       ({@link SeasonUpgrade.Outcome#NEW_SEASON});</li>
     *   <li>none has: the season carries the new versions from now on, its automatic flag kept
     *       ({@link SeasonUpgrade.Outcome#RELABELLED}). So does a season with no edition yet, whose rules are unknown: as
     *       for any season that started before editions existed, the running build's is recorded and no season opens.</li>
     * </ul>
     * {@code resetId} names this reset: the same transaction records it in {@code live_schema} (and as the operation id of
     * the season it opens), so {@link #liveResetResult} tells from the database alone whether it committed.
     */
    public static SeasonUpgrade.Result resetLive(Path database, Optional<SeasonUpgrade> upgrade, UUID resetId)
            throws IOException, SQLException {
        Objects.requireNonNull(upgrade); Objects.requireNonNull(resetId);
        if (!java.nio.file.Files.isRegularFile(database, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("比赛数据库缺失：" + database);
        }
        try (var store = tool(database, false, "live-reset", false)) {
            var result = store.resetLiveTables(upgrade, resetId);
            store.checkIntegrity();
            return result;
        }
    }

    /**
     * What the live reset {@code resetId} made of the database, when it committed: read without writing, empty when the
     * live tables were not made by that reset (it never ran, it rolled back, or the database is of another version).
     * {@code upgrade} is the one the reset was given; the outcome is read back from the records: {@code NEW_SEASON} when
     * the reset's id opened a season, otherwise {@code RELABELLED} with an upgrade and {@code UNCHANGED} without one.
     */
    public static Optional<SeasonUpgrade.Result> liveResetResult(Path database, UUID resetId, Optional<SeasonUpgrade> upgrade)
            throws IOException, SQLException {
        Objects.requireNonNull(resetId); Objects.requireNonNull(upgrade);
        try (var connection = readOnly(database, "比赛数据库缺失：" + database)) {
            if (userVersion(connection) != RECORDS_VERSION) return Optional.empty();
            boolean named = false;
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA table_info(live_schema)")) {
                while (rows.next()) named |= "reset_id".equals(rows.getString("name"));
            }
            if (!named) return Optional.empty();
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT reset_id FROM live_schema WHERE id=1")) {
                if (!rows.next() || !resetId.toString().equals(rows.getString(1))) return Optional.empty();
            }
        }
        try (var store = tool(database, true, "live-reset", false)) {
            int current = store.current();
            var opened = store.records.seasonStartedBy(resetId);
            if (opened.isPresent()) {
                int season = opened.orElseThrow().number();
                if (season != current) throw new SQLException("A season opened after the live reset's own");
                return Optional.of(new SeasonUpgrade.Result(SeasonUpgrade.Outcome.NEW_SEASON, season,
                        store.records.edition(season - 1).map(SeasonEdition::rulesVersion)));
            }
            return Optional.of(new SeasonUpgrade.Result(upgrade.isPresent() ? SeasonUpgrade.Outcome.RELABELLED : SeasonUpgrade.Outcome.UNCHANGED,
                    current, Optional.empty()));
        }
    }

    /**
     * Copies {@code database} whole into {@code destination}, a new file, through a read-only connection: never a copy of
     * the raw files, so a committed transaction still in the WAL is in the copy and the source is never checkpointed. The
     * copy is a standalone database at the source's own versions, whatever they are.
     */
    public static void backup(Path database, Path destination) throws IOException, SQLException {
        Path target = SafeDatabasePath.prepare(destination);
        if (java.nio.file.Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup destination already exists: " + target);
        }
        try (var connection = readOnly(database, "比赛数据库缺失：" + database);
             var statement = connection.prepareStatement("VACUUM INTO ?")) {
            statement.setString(1, target.toString());
            statement.execute();
        }
    }

    /**
     * The edition of the current season, read without writing: empty for records that keep no editions yet (older than
     * 12, which a writing open migrates) and for a season that started before editions existed.
     */
    public static Optional<SeasonEdition> currentEdition(Path database) throws IOException, SQLException {
        try (var connection = readOnly(database, "比赛数据库缺失：" + database)) {
            if (userVersion(connection) != RECORDS_VERSION) return Optional.empty();
        }
        try (var store = tool(database, true, "edition", false)) {
            return store.records.edition(store.records.seasons().getLast().number());
        }
    }

    private synchronized SeasonUpgrade.Result resetLiveTables(Optional<SeasonUpgrade> upgrade, UUID resetId) throws SQLException {
        checkOpenPath();
        // Live tables of another version may reference one another in any order: dropped with foreign keys off, then
        // every key checked before the transaction commits.
        try (var statement = connection.createStatement()) { statement.execute("PRAGMA foreign_keys=OFF"); }
        try {
            return transaction(() -> {
                if (schemaVersion() != RECORDS_VERSION) throw new SQLException("Live reset requires records schema " + RECORDS_VERSION);
                var live = new ArrayList<String>();
                try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                    while (rows.next()) if (!RECORD_TABLES.contains(rows.getString(1))) live.add(rows.getString(1));
                }
                try (var statement = connection.createStatement()) {
                    for (String table : live) statement.execute("DROP TABLE \"" + table.replace("\"", "\"\"") + "\"");
                }
                createLiveTables();
                records.deleteUnsettled();
                createLiveSchema(LIVE_VERSION, resetId);
                var result = upgrade.isPresent() ? upgrade(upgrade.orElseThrow(), resetId)
                        : new SeasonUpgrade.Result(SeasonUpgrade.Outcome.UNCHANGED, current(), Optional.empty());
                requireForeignKeys();
                return result;
            });
        } finally {
            try (var statement = connection.createStatement()) { statement.execute("PRAGMA foreign_keys=ON"); }
        }
    }

    /**
     * The current season onto {@code upgrade}'s rules, inside a live reset's transaction once the live tables are empty; a
     * season it opens is audited under {@code resetId}.
     */
    private SeasonUpgrade.Result upgrade(SeasonUpgrade upgrade, UUID resetId) throws SQLException {
        var season = records.seasons().getLast();
        var edition = records.edition(season.number());
        var previous = edition.map(SeasonEdition::rulesVersion);
        if (previous.filter(upgrade.rulesVersion()::equals).isPresent()) {
            return new SeasonUpgrade.Result(SeasonUpgrade.Outcome.UNCHANGED, season.number(), previous);
        }
        if (edition.isPresent() && records.settledFrom(season.firstSequence())) {
            // With the live tables empty, the next round follows every settled round: at least the season's second.
            long first = nextSequenceWithoutLive();
            var audit = new AdminAudit(resetId, null, SeasonUpgrade.ACTOR, "NEW_SEASON",
                    "模组升级到 v" + upgrade.release() + "，规则版本 " + previous.orElseThrow() + " → " + upgrade.rulesVersion(),
                    "", "firstSequence=" + first, upgrade.occurredAtEpochMillis());
            var started = createSeason(first, audit, WriteDigest.payload(RecordEncoding.season(first, audit.operationId())),
                    upgrade.modVersion(), upgrade.rulesVersion(), true);
            return new SeasonUpgrade.Result(SeasonUpgrade.Outcome.NEW_SEASON, started.number(), previous);
        }
        records.putEdition(new SeasonEdition(season.number(), upgrade.modVersion(), upgrade.rulesVersion(),
                edition.map(SeasonEdition::automatic).orElse(false)));
        return new SeasonUpgrade.Result(SeasonUpgrade.Outcome.RELABELLED, season.number(), previous);
    }

    /** Every table of the records group: what a live reset keeps. {@code live_schema} is the live group's own. */
    private static final java.util.Set<String> RECORD_TABLES = java.util.Set.of("history_rounds", "participant_records",
            "progress_events", "round_advancements", "advancement_sets", "book_deliveries", "round_finishers", "crown_ceremonies",
            "seasons", "admin_audits", "history_originals", "history_revisions", "season_editions", "season_notices");

    private static Connection readOnly(Path database, String missing) throws IOException, SQLException {
        if (!java.nio.file.Files.isRegularFile(database, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException(missing);
        var config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(DEFAULT_BUSY_TIMEOUT_MILLIS);
        return new org.sqlite.JDBC().connect("jdbc:sqlite:" + SafeDatabasePath.prepare(database), config.toProperties());
    }

    private static int userVersion(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA user_version")) {
            if (!rows.next()) throw new SQLException("SQLite schema version is missing");
            return rows.getInt(1);
        }
    }

    /**
     * Inspect a stopped server without writing to it, migrating it or checkpointing its WAL: its latest round snapshot,
     * empty when it has none. Opens records of {@link #RECORDS_VERSION}, and of the older versions a writing open would
     * migrate, whose live tables are at {@link #LIVE_VERSION} (schema 10's are live version 1's); refuses any other version. A snapshot this build cannot decode throws.
     */
    public static Optional<RoundSnapshot> inspectLatest(Path database) throws IOException, SQLException {
        if (!java.nio.file.Files.isRegularFile(database, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("比赛数据库缺失，禁止创建空库代替恢复");
        }
        // A read-only store settles nothing, so the version it would record is never written.
        try (var store = tool(database, true, "inspection", true)) {
            store.checkIntegrity();
            var latest = store.latest();
            if (latest.isEmpty()) return Optional.empty();
            var snapshot = RoundSnapshotCodec.decode(latest.get().payload());
            // The same test a round session makes when it opens the store: what passes here, it opens.
            if (!snapshot.roundId().equals(latest.get().roundId()) || snapshot.version() != latest.get().version()) {
                throw new SQLException("Latest round snapshot does not match its labels");
            }
            return Optional.of(snapshot);
        }
    }

    /** A standalone SQLite image includes committed WAL content, never a raw copy of a live main file. */
    public synchronized void exportCheckpoint(Path destination) throws IOException, SQLException {
        checkOpenPath();
        checkIntegrity();
        Path target = SafeDatabasePath.prepare(destination);
        if (target.equals(databasePath) || java.nio.file.Files.exists(target)) {
            throw new IOException("Checkpoint destination already exists");
        }
        try (var statement = connection.prepareStatement("VACUUM main INTO ?")) {
            statement.setString(1, target.toString());
            statement.execute();
        }
    }

    public synchronized CommitResult commit(SnapshotWrite write) throws SQLException {
        Objects.requireNonNull(write, "write");
        RoundSnapshot after = decodeWrite(write);
        checkOpenPath();
        var digest = WriteDigest.snapshot(write);
        return transaction(() -> commitInternal(write, after, digest));
    }

    /** {@code after} is {@code write}'s payload, decoded once by {@link #decodeWrite} and reused by every check and the index. */
    private CommitResult commitInternal(SnapshotWrite write, RoundSnapshot after, byte[] digest) throws SQLException {
        if (duplicate(write.eventId(), digest)) return CommitResult.DUPLICATE;
        var current = loadInternal(write.roundId());
        if (current.map(SnapshotData::version).orElse(-1L) != write.expectedVersion()) return CommitResult.STALE;
        requireTags(write, after);
        // A round with no snapshot yet has no terminal (round_terminals references round_snapshots) and nothing to preserve.
        if (current.isPresent()) {
            RoundSnapshot before = storedSnapshot(current.orElseThrow().payload());
            var terminal = storedTerminal(write.roundId());
            preserveRoundIdentity(after, before);
            if (terminal.isPresent()) preserveTerminal(after, terminal.orElseThrow().settling());
            // A round settled without a terminal record (a failed or aborted round, which has no first-dragon evidence)
            // keeps its result and stopped time just as a terminal round does; no terminal record is invented for it.
            else if (before.result() != null) preserveTerminal(after, before);
        }
        insertSnapshot(write, digest);
        index(after, null);
        return CommitResult.APPLIED;
    }

    /**
     * The snapshot {@code write} carries, decoded before any transaction begins. The store keeps only snapshots this build
     * can read back, so one it cannot decode is refused here, leaving no row, rather than surfacing at the next recovery.
     */
    private static RoundSnapshot decodeWrite(SnapshotWrite write) {
        try { return RoundSnapshotCodec.decode(write.payload()); }
        catch (IllegalArgumentException undecodable) {
            throw new IllegalArgumentException("快照负载无法被当前版本解码，拒绝写入：" + undecodable.getMessage(), undecodable);
        }
    }

    private static void requireTags(SnapshotWrite write, RoundSnapshot after) {
        if (!after.roundId().equals(write.roundId()) || after.version() != write.newVersion()) {
            throw new IllegalArgumentException("Snapshot payload does not match its round/version tags");
        }
    }

    /**
     * A snapshot already in the store. Every one was decoded on its way in ({@link #decodeWrite}), so one that no longer
     * decodes is a damaged database, never a payload to step over.
     */
    private static RoundSnapshot storedSnapshot(byte[] payload) throws SQLException {
        try { return RoundSnapshotCodec.decode(payload); }
        catch (IllegalArgumentException invalid) { throw new SQLException("Stored round snapshot cannot be decoded", invalid); }
    }

    /** The administrator snapshot and complete audit either both commit or both roll back. */
    public synchronized CommitResult commitAdmin(SnapshotWrite write, AdminAudit audit) throws SQLException {
        Objects.requireNonNull(write); validateAdminOwner(write.eventId(), write.roundId(), audit);
        RoundSnapshot after = decodeWrite(write);
        checkOpenPath();
        byte[] digest = WriteDigest.snapshot(write);
        return transaction(() -> {
            boolean audited = admins.duplicate(audit, digest);
            if (audited) {
                verifyAdminOwnerEvent(write.eventId(), digest);
                return CommitResult.DUPLICATE;
            }
            CommitResult result = commitInternal(write, after, digest);
            if (result == CommitResult.DUPLICATE) throw new EventCollisionException(write.eventId());
            if (result == CommitResult.APPLIED) admins.insert(audit, digest);
            return result;
        });
    }

    public synchronized CommitResult recordAdminAudit(AdminAudit audit) throws SQLException {
        Objects.requireNonNull(audit); checkOpenPath(); byte[] digest = WriteDigest.payload(RecordEncoding.audit(audit));
        return transaction(() -> {
            if (admins.duplicate(audit, digest)) return CommitResult.DUPLICATE;
            if (duplicate(audit.operationId(), digest)) throw new EventCollisionException(audit.operationId());
            admins.insert(audit, digest); return CommitResult.APPLIED;
        });
    }

    /** Null round ID requests the global ledger; the query never creates an audit of itself. */
    public synchronized List<AdminAudit> audits(UUID roundId, int limit, int offset) throws SQLException {
        checkOpenPath(); return admins.audits(roundId, limit, offset);
    }

    public synchronized CommitResult reviseHistory(HistoryRevision request, AdminAudit audit) throws SQLException {
        Objects.requireNonNull(request); validateAdminOwner(request.operationId(), request.roundId(), audit); checkOpenPath();
        byte[] digest = WriteDigest.payload(RecordEncoding.revision(request));
        return transaction(() -> {
            if (admins.duplicate(audit, digest)) {
                RoundHistory current = records.history(request.roundId()).orElseThrow(() -> new SQLException("Revised history missing"));
                verifyHistory(current);
                if (!admins.revisions(request.roundId(), 1000, 0).contains(request)) throw new SQLException("Audited revision missing");
                return CommitResult.DUPLICATE;
            }
            if (duplicate(request.operationId(), digest)) throw new EventCollisionException(request.operationId());
            var current = records.history(request.roundId());
            if (current.isEmpty() || current.orElseThrow().edition() != request.expectedEdition()) return CommitResult.STALE;
            verifyHistory(current.orElseThrow());
            // A correction establishes the winner it names, so it may only name someone who played the round.
            UUID winner = request.result().winner();
            if (request.action() == HistoryRevision.Action.CORRECT && winner != null
                    && records.participant(request.roundId(), winner).isEmpty()) {
                throw new IllegalArgumentException("修正的胜者不是这一轮的参赛者：" + winner);
            }
            SqliteAdminIndex.Original original = admins.original(request.roundId());
            // A history settled without first-dragon evidence (a failed or aborted round) cannot be verified into one that has it.
            if (request.action() == HistoryRevision.Action.VERIFY && !original.firstDragonEvidence()) {
                throw new IllegalArgumentException("Verification requires original first-dragon evidence");
            }
            admins.revise(request, audit, current.orElseThrow(), original); return CommitResult.APPLIED;
        });
    }

    /**
     * The sequence of the round the server opens next: after the round in play when there is one, otherwise after every
     * settled round and every season already started (so a round opened after a live reset continues the count and falls
     * in the current season).
     */
    public synchronized long nextRoundSequence() throws SQLException {
        checkOpenPath();
        var latest = latest();
        return latest.isPresent() ? storedSnapshot(latest.orElseThrow().payload()).sequence() + 1 : nextSequenceWithoutLive();
    }

    private long nextSequenceWithoutLive() throws SQLException {
        long last = records.lastSettledSequence();
        for (var season : records.seasons()) last = Math.max(last, season.firstSequence() - 1);
        return last + 1;
    }

    // ---- Seasons ----------------------------------------------------------------------------------------------------

    /** Every season by number, the first (which needs no row) included. */
    public synchronized List<Season> seasons() throws SQLException { checkOpenPath(); return records.seasons(); }

    /** Every season's edition that was recorded, by season. */
    public synchronized List<SeasonEdition> seasonEditions() throws SQLException { checkOpenPath(); return records.editions(); }

    /**
     * Records the build the current season runs under when it has no edition yet (a fresh database's first season, or one
     * that started before editions existed), not opened automatically. False when it already has one, which stays.
     */
    public synchronized boolean recordEdition(String modVersion, String rulesVersion) throws SQLException {
        StoreValues.text(modVersion, "modVersion", 64); StoreValues.text(rulesVersion, "rulesVersion", 64); checkOpenPath();
        return transaction(() -> {
            int season = current();
            if (records.edition(season).isPresent()) return false;
            records.putEdition(new SeasonEdition(season, modVersion, rulesVersion, false));
            return true;
        });
    }

    /** Whether {@code player} has been told that season {@code season} opened. */
    public synchronized boolean noticeSeen(int season, UUID player) throws SQLException {
        Objects.requireNonNull(player); checkOpenPath(); return records.noticeSeen(season, player);
    }

    /** Records that {@code player} has been told that season {@code season} opened; false when that was already recorded. */
    public synchronized boolean markNoticeSeen(int season, UUID player) throws SQLException {
        Objects.requireNonNull(player); checkOpenPath();
        if (season < 1) throw new IllegalArgumentException("Invalid season");
        return transaction(() -> records.markNoticeSeen(season, player));
    }

    /** The latest season started: the one boards and titles count unless asked for another. */
    public synchronized Season currentSeason() throws SQLException { checkOpenPath(); return records.seasons().getLast(); }

    /** The season {@code sequence} belongs to: the latest one starting at or before it. */
    public synchronized Season seasonOf(long sequence) throws SQLException {
        checkOpenPath(); return SqliteRecordIndex.seasonOf(records.seasons(), sequence);
    }

    /**
     * Starts the next season at round {@code firstSequence}, with its audit ({@code NEW_SEASON}) and its edition (this
     * store's mod and rules versions, not automatic), in one transaction.
     * {@code firstSequence} must be {@link Season#firstRoundStartedDuring} the round in play, so a round never changes
     * season once it has begun; with no round in play (none yet, or after a live reset) it must be
     * {@link #nextRoundSequence}, the round the server opens next. Refused as well when the season would not start after the current one's first round,
     * or when a round from {@code firstSequence} on has already settled. Replaying the same operation is a duplicate.
     */
    public synchronized CommitResult startSeason(long firstSequence, AdminAudit audit) throws SQLException {
        Objects.requireNonNull(audit); checkOpenPath();
        if (firstSequence < 2) throw new IllegalArgumentException("新赛季最早从第 2 轮开始");
        if (!"NEW_SEASON".equals(audit.action())) throw new IllegalArgumentException("Season starts are audited as NEW_SEASON");
        byte[] digest = WriteDigest.payload(RecordEncoding.season(firstSequence, audit.operationId()));
        return transaction(() -> {
            if (admins.duplicate(audit, digest)) {
                var started = records.seasonStartedBy(audit.operationId());
                if (started.isEmpty() || started.orElseThrow().firstSequence() != firstSequence) {
                    throw new SQLException("Audited season start has no matching season");
                }
                return CommitResult.DUPLICATE;
            }
            if (duplicate(audit.operationId(), digest)) throw new EventCollisionException(audit.operationId());
            var current = records.seasons().getLast();
            if (firstSequence <= current.firstSequence()) {
                throw new IllegalArgumentException("新赛季的首轮第 " + firstSequence + " 轮不在第 " + current.number()
                        + " 赛季的首轮第 " + current.firstSequence() + " 轮之后");
            }
            var playing = latest();
            long expected = playing.isPresent()
                    ? Season.firstRoundStartedDuring(storedSnapshot(playing.orElseThrow().payload())) : nextSequenceWithoutLive();
            if (firstSequence != expected) {
                throw new IllegalArgumentException("新赛季应从第 " + expected + " 轮开始：已经开局的轮次不换赛季");
            }
            if (records.settledFrom(firstSequence)) {
                throw new IllegalArgumentException("第 " + firstSequence + " 轮或之后的轮次已经结算，不能划入新赛季");
            }
            createSeason(firstSequence, audit, digest, modVersion, rulesVersion, false);
            return CommitResult.APPLIED;
        });
    }

    /**
     * Opens the season after the current one at round {@code firstSequence}, inside the caller's transaction: its audit,
     * the season and its edition, the build it starts under. Every season start goes through here, an administrator's and
     * a rules upgrade's alike, so no season is left without the rules it runs on.
     */
    private Season createSeason(long firstSequence, AdminAudit audit, byte[] digest, String modVersion, String rulesVersion,
            boolean automatic) throws SQLException {
        var started = new Season(current() + 1, firstSequence, audit.occurredAtEpochMillis());
        admins.insert(audit, digest);
        records.insertSeason(started, audit.operationId());
        records.putEdition(new SeasonEdition(started.number(), modVersion, rulesVersion, automatic));
        return started;
    }

    /** The rounds of season {@code season}; refused for a season that has not started. */
    private SqliteRecordIndex.Span span(int season) throws SQLException {
        return SqliteRecordIndex.span(records.seasons(), season);
    }
    private int current() throws SQLException { return records.seasons().getLast().number(); }
    /** The rounds of the season {@code sequence} belongs to. */
    private SqliteRecordIndex.Span spanOf(long sequence) throws SQLException {
        var seasons = records.seasons();
        return SqliteRecordIndex.span(seasons, SqliteRecordIndex.seasonOf(seasons, sequence).number());
    }

    public synchronized List<HistoryRevision> historyRevisions(UUID roundId, int limit, int offset) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath();
        var history = records.history(roundId); if (history.isPresent()) verifyHistory(history.orElseThrow());
        return admins.revisions(roundId, limit, offset);
    }

    private static void validateAdminOwner(UUID operationId, UUID roundId, AdminAudit audit) {
        Objects.requireNonNull(audit);
        if (!operationId.equals(audit.operationId()) || !Objects.equals(roundId, audit.roundId())) {
            throw new IllegalArgumentException("Administrator audit must match the mutation operation and round");
        }
    }

    /**
     * First-dragon evidence, original SETTLING snapshot and unique terminal row share one CAS transaction.
     * {@code finisher}, when the platform captured it, is the look of the dragon's killer: the result's winner.
     */
    public synchronized CommitResult commitTerminal(SnapshotWrite write, EvidenceWrite evidence,
                                                    UUID firstDragonId, FinisherLook finisher) throws SQLException {
        Objects.requireNonNull(write); Objects.requireNonNull(evidence); Objects.requireNonNull(firstDragonId);
        Terminal decoded = validateTerminalTags(write, evidence, firstDragonId);
        RoundSnapshot settling = decoded.settling();
        if (finisher != null && !finisher.playerId().equals(settling.result().winner())) {
            throw new IllegalArgumentException("The finisher's look must be the first-dragon winner's");
        }
        checkOpenPath();
        byte[] digest = WriteDigest.terminal(write, evidence, firstDragonId);
        return transaction(() -> {
            if (duplicate(write.eventId(), digest)) {
                var stored = terminalInternal(write.roundId());
                if (stored.isEmpty() || !stored.orElseThrow().eventId().equals(write.eventId())) {
                    throw new SQLException("Terminal event has no owning terminal record");
                }
                return CommitResult.DUPLICATE;
            }
            boolean existingEvidence = duplicate(evidence.eventId(), WriteDigest.evidence(evidence));
            if (existingEvidence) evidenceInternal(evidence.eventId());
            var current = loadInternal(write.roundId());
            if (current.isEmpty() || current.orElseThrow().version() != write.expectedVersion()) return CommitResult.STALE;
            if (terminalInternal(write.roundId()).isPresent()) return CommitResult.STALE;
            RoundSnapshot before = storedSnapshot(current.orElseThrow().payload());
            if (before.result() != null) return CommitResult.STALE;
            if (!settling.result().equals(DragonDeathArbiter.adjudicate(before, decoded.death(), firstDragonId))) {
                throw new IllegalArgumentException("SETTLING result does not match actual dragon-death evidence");
            }
            if (before.sequence() != settling.sequence() || before.seed() != settling.seed()
                    || !before.rules().equals(settling.rules()) || settling.challengeNanos() < before.challengeNanos()) {
                throw new IllegalArgumentException("Terminal snapshot changed the round identity or reversed time");
            }
            if (!existingEvidence) insertEvidence(evidence);
            insertSnapshot(write, digest);
            try (var statement = connection.prepareStatement("""
                    INSERT INTO round_terminals(round_id, event_id, combat_event_id, first_dragon_id, payload, payload_digest)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, write.roundId().toString()); statement.setString(2, write.eventId().toString());
                statement.setString(3, evidence.eventId().toString()); statement.setString(4, firstDragonId.toString());
                statement.setBytes(5, write.payload()); statement.setBytes(6, WriteDigest.payload(write.payload()));
                statement.executeUpdate();
            }
            index(settling, firstDragonId);
            if (finisher != null) records.saveFinisher(write.roundId(), finisher);
            return CommitResult.APPLIED;
        });
    }

    /** Indexes a committed snapshot and, when it settles its round, keeps the history's original in the same transaction. */
    private void index(RoundSnapshot snapshot, UUID firstDragonId) throws SQLException {
        var settled = records.index(snapshot, firstDragonId);
        if (settled.isPresent()) admins.captureOriginal(settled.orElseThrow());
    }

    public synchronized Optional<TerminalData> terminal(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath();
        return terminalInternal(roundId);
    }

    /** Settled, audited history projections only. Active seeds are never returned by these APIs. */
    public synchronized Optional<RoundHistory> roundHistory(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath();
        var value = records.history(roundId); if (value.isPresent()) verifyHistory(value.orElseThrow()); return value;
    }
    public synchronized Optional<RoundHistory> historyBySequence(long sequence) throws SQLException {
        checkOpenPath(); return historyMatching(sequence, SqliteRecordIndex.SequenceMatch.AT);
    }
    public synchronized Optional<RoundHistory> roundBySequence(long sequence) throws SQLException { return historyBySequence(sequence); }
    public synchronized Optional<RoundHistory> latestHistoryBefore(long sequence) throws SQLException {
        checkOpenPath(); return historyMatching(sequence, SqliteRecordIndex.SequenceMatch.BEFORE);
    }
    /** The nearest settled round after {@code sequence}, stepping over sequences that never settled. */
    public synchronized Optional<RoundHistory> nextHistoryAfter(long sequence) throws SQLException {
        checkOpenPath(); return historyMatching(sequence, SqliteRecordIndex.SequenceMatch.AFTER);
    }
    private Optional<RoundHistory> historyMatching(long sequence, SqliteRecordIndex.SequenceMatch match) throws SQLException {
        var value = records.bySequence(sequence, match);
        if (value.isPresent()) verifyHistory(value.orElseThrow()); return value;
    }

    /*
     * One settled round of a season for the camp's archive, with every participant and the finisher's look, read in one
     * read transaction so a round settling or a correction landing in between cannot mix two states. Empty when no
     * settled round of the season answers: the latest, the one at a sequence, or the nearest before or after one (stepping
     * over sequences that never settled); paging stops at the season's edges. Without a season, the current one.
     */
    public synchronized Optional<ArchiveRound> latestArchiveRound() throws SQLException {
        checkOpenPath(); return latestArchiveRound(current());
    }
    public synchronized Optional<ArchiveRound> latestArchiveRound(int season) throws SQLException {
        checkOpenPath(); return readTransaction(() -> archiveRound(records.histories(span(season), 1, 0).stream().findFirst()));
    }
    public synchronized Optional<ArchiveRound> archiveRoundAt(long sequence) throws SQLException {
        checkOpenPath(); return archiveRoundAt(current(), sequence);
    }
    public synchronized Optional<ArchiveRound> archiveRoundBefore(long sequence) throws SQLException {
        checkOpenPath(); return archiveRoundBefore(current(), sequence);
    }
    public synchronized Optional<ArchiveRound> archiveRoundAfter(long sequence) throws SQLException {
        checkOpenPath(); return archiveRoundAfter(current(), sequence);
    }
    public synchronized Optional<ArchiveRound> archiveRoundAt(int season, long sequence) throws SQLException {
        return archiveRound(season, sequence, SqliteRecordIndex.SequenceMatch.AT);
    }
    public synchronized Optional<ArchiveRound> archiveRoundBefore(int season, long sequence) throws SQLException {
        return archiveRound(season, sequence, SqliteRecordIndex.SequenceMatch.BEFORE);
    }
    public synchronized Optional<ArchiveRound> archiveRoundAfter(int season, long sequence) throws SQLException {
        return archiveRound(season, sequence, SqliteRecordIndex.SequenceMatch.AFTER);
    }
    private Optional<ArchiveRound> archiveRound(int season, long sequence, SqliteRecordIndex.SequenceMatch match) throws SQLException {
        checkOpenPath(); return readTransaction(() -> archiveRound(records.bySequence(sequence, match, span(season))));
    }
    private Optional<ArchiveRound> archiveRound(Optional<RoundHistory> found) throws SQLException {
        if (found.isEmpty()) return Optional.empty();
        var round = found.orElseThrow(); verifyHistory(round);
        return Optional.of(new ArchiveRound(round, records.allParticipants(round.roundId()), records.finisher(round.roundId())));
    }
    /*
     * Every query below counts one season: the one given by number, or the current one without it. A season that has not
     * started is refused.
     */

    /** A page of a season's settled rounds, the latest first, voided ones included. */
    public synchronized List<RoundHistory> history(int limit, int offset) throws SQLException {
        checkOpenPath(); return history(current(), limit, offset);
    }
    public synchronized List<RoundHistory> history(int season, int limit, int offset) throws SQLException {
        checkOpenPath(); var values = records.histories(span(season), limit, offset); for (var value : values) verifyHistory(value); return values;
    }
    /** A page of a season's fastest-clear board: each player's best eligible clear of the season, fastest first. */
    public synchronized List<LeaderboardEntry> leaderboard(int limit, int offset) throws SQLException {
        checkOpenPath(); return leaderboard(current(), limit, offset);
    }
    public synchronized List<LeaderboardEntry> leaderboard(int season, int limit, int offset) throws SQLException {
        checkOpenPath(); var values = records.leaderboard(span(season), limit, offset);
        for (var value : values) verifyHistory(value.round()); return values;
    }
    /** Players on a season's fastest-clear board. */
    public synchronized long leaderboardSize() throws SQLException { checkOpenPath(); return leaderboardSize(current()); }
    public synchronized long leaderboardSize(int season) throws SQLException { checkOpenPath(); return records.leaderboardSize(span(season)); }

    /**
     * The reigning champion of a season: the winner of its latest round with an established winner; empty until one has.
     * Defenses count the season's later rounds.
     */
    public synchronized Optional<Champion> champion() throws SQLException { checkOpenPath(); return champion(current()); }
    public synchronized Optional<Champion> champion(int season) throws SQLException {
        checkOpenPath(); var span = span(season);
        var round = records.latestCrowned(span); if (round.isEmpty()) return Optional.empty();
        var value = round.orElseThrow(); verifyHistory(value);
        UUID winner = value.effectiveWinner().orElseThrow();
        var record = records.participant(value.roundId(), winner).orElseThrow(() -> new SQLException("Champion record is missing"));
        return Optional.of(new Champion(winner, record.playerName(), record.skin(), value, records.settledAfter(span, value.sequence())));
    }

    /**
     * Everyone with standing in a season, read in one call: its winners with their championship counts, its reigning
     * champion, and every holder of first place on its fastest-clear board.
     */
    public synchronized HonourRoll honourRoll() throws SQLException { checkOpenPath(); return honourRoll(current()); }
    public synchronized HonourRoll honourRoll(int season) throws SQLException {
        checkOpenPath(); var span = span(season);
        var crown = records.latestCrowned(span).flatMap(round -> round.effectiveWinner()
                .map(winner -> new HonourRoll.Crown(winner, round.roundId())));
        return new HonourRoll(records.allChampionships(span), crown, records.recordHolders(span));
    }

    /** A page of a season's settled rounds, the latest first, each with its established winner's record. */
    public synchronized List<RoundListing> roundListings(int limit, int offset) throws SQLException {
        checkOpenPath(); return roundListings(current(), limit, offset);
    }
    public synchronized List<RoundListing> roundListings(int season, int limit, int offset) throws SQLException {
        checkOpenPath(); var result = new ArrayList<RoundListing>();
        for (var value : records.histories(span(season), limit, offset)) {
            verifyHistory(value);
            Optional<ParticipantRecord> winner = Optional.empty();
            if (value.effectiveWinner().isPresent()) winner = records.participant(value.roundId(), value.effectiveWinner().orElseThrow());
            result.add(new RoundListing(value, winner));
        }
        return List.copyOf(result);
    }

    /** One settled round's score card; empty for a round that has not settled. */
    public synchronized Optional<RoundCard> roundCard(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath();
        var round = records.history(roundId); if (round.isEmpty()) return Optional.empty();
        var value = round.orElseThrow(); verifyHistory(value);
        var participants = records.allParticipants(roundId);
        var winner = participants.stream().filter(record -> value.effectiveWinner().map(record.playerId()::equals).orElse(false)).findFirst();
        return Optional.of(new RoundCard(value, records.rushOrRotVersion(roundId), participants.size(), winner,
                RoundHighlights.of(value, participants), records.finisher(roundId)));
    }

    /** The look of the first dragon's killer at the blow, when the platform captured it. */
    public synchronized Optional<FinisherLook> finisherLook(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath(); return records.finisher(roundId);
    }

    /** One player's record over a season's settled rounds; empty when they have taken part in none of them. */
    public synchronized Optional<Career> career(UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId); checkOpenPath(); return career(current(), playerId);
    }
    public synchronized Optional<Career> career(int season, UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId); checkOpenPath(); var span = span(season);
        var played = records.settledRecords(span, playerId); if (played.isEmpty()) return Optional.empty();
        var best = records.personalBest(span, playerId); if (best.isPresent()) verifyHistory(best.orElseThrow());
        var latest = played.getFirst();
        var skin = played.stream().map(ParticipantRecord::skin).filter(Objects::nonNull).findFirst().orElse(null);
        long kills = 0; for (var record : played) kills = Math.addExact(kills, record.monsterKills());
        return Optional.of(new Career(playerId, latest.playerName(), skin, played.size(), records.championships(span, playerId),
                best, best.isPresent() ? records.rank(span, playerId) : Optional.empty(),
                played.stream().filter(ParticipantRecord::reachedEnd).count(), kills));
    }
    public synchronized List<ParticipantRecord> participantRecords(UUID roundId, int limit, int offset) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath(); return records.participants(roundId, limit, offset);
    }
    public synchronized Optional<ParticipantRecord> participantRecord(UUID roundId, UUID playerId) throws SQLException {
        Objects.requireNonNull(roundId); Objects.requireNonNull(playerId); checkOpenPath(); return records.participant(roundId, playerId);
    }
    public synchronized long participantCount(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath(); return records.participantCount(roundId);
    }
    public synchronized long endEntrantCount(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath(); return records.endCount(roundId);
    }
    public synchronized CommitResult recordProgress(ProgressWrite write) throws SQLException {
        Objects.requireNonNull(write); checkOpenPath();
        byte[] digest = WriteDigest.payload(RecordEncoding.progress(write));
        return transaction(() -> {
            if (duplicate(write.eventId(), digest)) {
                records.verifyProgress(write.eventId());
                return CommitResult.DUPLICATE;
            }
            var snapshot = loadInternal(write.roundId());
            if (snapshot.isEmpty()) return CommitResult.STALE;
            return records.progress(write, snapshot.orElseThrow());
        });
    }
    public synchronized List<String> advancementIds(UUID roundId, UUID playerId, int limit, int offset) throws SQLException {
        Objects.requireNonNull(roundId); Objects.requireNonNull(playerId); checkOpenPath();
        return records.advancementIds(roundId, playerId, limit, offset);
    }
    /** The ledger of automatic report copies; a desk copy is never recorded in it. Empty when {@code edition} is stale. */
    public synchronized Optional<BookClaim> ensureAutomaticBookClaim(UUID playerId, UUID roundId, int edition) throws SQLException {
        Objects.requireNonNull(playerId); Objects.requireNonNull(roundId); checkOpenPath();
        return transaction(() -> records.ensureClaim(playerId, roundId, edition));
    }
    public synchronized Optional<BookClaim> latestAutomaticBookClaim(UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId); checkOpenPath(); return records.latestClaim(playerId);
    }
    public synchronized boolean markBookDelivered(UUID playerId, UUID roundId, int edition) throws SQLException {
        Objects.requireNonNull(playerId); Objects.requireNonNull(roundId); checkOpenPath();
        return transaction(() -> records.deliver(playerId, roundId, edition));
    }

    /**
     * What a settled round's clear did to its season's and its winner's records when it was played, against the earlier
     * rounds of its own season only; {@link RecordBreak#NONE} for any round that has not settled or did not stand on the
     * board (a voided one included).
     */
    public synchronized RecordBreak recordBreak(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId); checkOpenPath();
        var round = records.history(roundId); if (round.isEmpty()) return RecordBreak.NONE;
        verifyHistory(round.orElseThrow());
        return records.recordBreak(round.orElseThrow(), spanOf(round.orElseThrow().sequence()));
    }

    /**
     * The record round {@code sequence} races against: the fastest eligible clear of an earlier round of its own season,
     * in milliseconds; empty when that season has none yet.
     */
    public synchronized OptionalLong recordBefore(long sequence) throws SQLException {
        checkOpenPath(); return records.fastestBefore(spanOf(sequence), sequence, null);
    }

    /** Whether the camp has played {@code player}'s crown ceremony for {@code roundId}. */
    public synchronized boolean crownCeremonyPlayed(UUID roundId, UUID player) throws SQLException {
        Objects.requireNonNull(roundId); Objects.requireNonNull(player); checkOpenPath();
        return records.crownCeremonyPlayed(roundId, player);
    }

    /** Records that the camp played {@code player}'s crown ceremony for the settled {@code roundId}; false when already recorded. */
    public synchronized boolean recordCrownCeremony(UUID roundId, UUID player) throws SQLException {
        Objects.requireNonNull(roundId); Objects.requireNonNull(player); checkOpenPath();
        return transaction(() -> records.recordCrownCeremony(roundId, player, System.currentTimeMillis()));
    }

    /**
     * Everything a settled round's report shows {@code reader}, read in one go: its every record, the head of the board,
     * whether it set a new record and the reader's career, all of the round's own season. Empty for a round that has not
     * settled.
     */
    public synchronized Optional<ReportFacts> reportFacts(UUID roundId, UUID reader) throws SQLException {
        Objects.requireNonNull(roundId); Objects.requireNonNull(reader); checkOpenPath();
        var round = records.history(roundId); if (round.isEmpty()) return Optional.empty();
        var value = round.orElseThrow(); verifyHistory(value);
        int season = seasonOf(value.sequence()).number();
        return Optional.of(new ReportFacts(value, records.allParticipants(roundId), leaderboard(season, HistoryBookComposer.BOARD_SIZE, 0),
                records.recordBreak(value, span(season)).serverRecord(), reader, career(season, reader)));
    }

    /**
     * A history read from the records alone, never from the live tables, which a live reset may have emptied: its revisions
     * replayed from its original, and the original's trust as only first-dragon evidence gives it (the original keeps
     * whether its round settled through {@link #commitTerminal}).
     */
    private void verifyHistory(RoundHistory history) throws SQLException {
        var source = admins.verifyProjection(history);
        if (!source.firstDragonEvidence()) {
            // Only first-dragon evidence establishes an original winner; a correction's trust was replayed above.
            if (source.trusted()) throw new SQLException("Trusted history has no original first-dragon evidence");
            return; // A failed or aborted round settles without dragon-death evidence.
        }
        // With the evidence, the original's winner is established exactly when the dragon's death named one.
        if (source.trusted() != (source.record().result().winner() != null)) {
            throw new SQLException("History original does not match its first-dragon evidence");
        }
    }

    public synchronized Optional<SnapshotData> load(UUID roundId) throws SQLException {
        Objects.requireNonNull(roundId, "roundId");
        checkOpenPath();
        var stored = loadInternal(roundId);
        if (stored.isPresent()) verifyTerminalCurrent(stored.orElseThrow());
        return stored;
    }

    /** Run on the IO worker during an explicit repair attempt, before testing an audited write. */
    public synchronized void checkIntegrity() throws SQLException {
        checkOpenPath();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA quick_check")) {
            if (!rows.next() || !"ok".equals(rows.getString(1)) || rows.next()) {
                throw new SQLException("SQLite quick_check failed; preserve the database for offline repair");
            }
        }
        requireForeignKeys();
    }

    private void requireForeignKeys() throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
            if (rows.next()) throw new SQLException("SQLite foreign key check failed; preserve the database for offline repair");
        }
    }

    /**
     * {@code COMBAT} evidence must decode as a {@link CombatEvent} of this build whose round and event ids are the write's
     * own tags, checked before any transaction so refused evidence leaves no row; every other kind is opaque bytes to the
     * store.
     */
    public synchronized CommitResult recordEvidence(EvidenceWrite write) throws SQLException {
        Objects.requireNonNull(write);
        if ("COMBAT".equals(write.kind())) requireTaggedCombat(write);
        checkOpenPath();
        byte[] digest = WriteDigest.evidence(write);
        return transaction(() -> {
            if (duplicate(write.eventId(), digest)) return CommitResult.DUPLICATE;
            if (loadInternal(write.roundId()).isEmpty()) throw new SQLException("Evidence round is not committed");
            insertEvidence(write);
            return CommitResult.APPLIED;
        });
    }

    /** Bounded, insertion-ordered query; payload integrity is checked before returning evidence. */
    public synchronized List<EvidenceWrite> evidence(UUID roundId, String kind, int limit) throws SQLException {
        Objects.requireNonNull(roundId); StoreValues.text(kind, "kind", 64);
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Evidence limit must be 1..1000");
        checkOpenPath();
        var result = new ArrayList<EvidenceWrite>();
        try (var statement = connection.prepareStatement("""
                SELECT * FROM evidence_events WHERE round_id=? AND kind=? ORDER BY sequence LIMIT ?
                """)) {
            statement.setString(1, roundId.toString()); statement.setString(2, kind); statement.setInt(3, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] payload = rows.getBytes("payload");
                    validatePayload(payload, rows.getBytes("payload_digest"), "Evidence");
                    var write = new EvidenceWrite(roundId, UUID.fromString(rows.getString("event_id")), kind, payload);
                    if (!java.security.MessageDigest.isEqual(WriteDigest.evidence(write), rows.getBytes("write_digest"))) {
                        throw new SQLException("Evidence labels or digest do not match");
                    }
                    result.add(write);
                }
            }
        }
        return List.copyOf(result);
    }

    public synchronized Optional<SnapshotData> latest() throws SQLException {
        checkOpenPath();
        var stored = latestRow();
        if (stored.isPresent()) verifyTerminalCurrent(stored.orElseThrow());
        return stored;
    }

    /** The latest round's snapshot, its digest and owning events checked, before any of it is decoded. */
    private Optional<SnapshotData> latestRow() throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT snapshots.round_id, snapshots.version, snapshots.payload,
                    committed.payload_digest,
                    committed.round_id AS event_round_id, committed.new_version AS event_version,
                    creation.event_id AS creation_event_id
                FROM round_snapshots AS snapshots
                LEFT JOIN store_events AS committed ON committed.sequence=snapshots.revision
                LEFT JOIN store_events AS creation ON creation.round_id=snapshots.round_id
                    AND creation.new_version=0
                ORDER BY (creation.sequence IS NULL) DESC, creation.sequence DESC LIMIT 1
                """); var rows = statement.executeQuery()) {
            if (!rows.next()) return Optional.empty();
            if (rows.getString("creation_event_id") == null) {
                throw new SQLException("Round snapshot has no owning creation event");
            }
            return Optional.of(snapshot(rows));
        }
    }

    public synchronized List<OperationData> operations(UUID roundId) throws SQLException {
        return readOperations(roundId, false);
    }

    public synchronized List<OperationData> pendingOperations(UUID roundId) throws SQLException {
        return readOperations(roundId, true);
    }

    public synchronized Optional<OperationData> operation(UUID roundId, UUID operationId) throws SQLException {
        Objects.requireNonNull(roundId, "roundId");
        Objects.requireNonNull(operationId, "operationId");
        checkOpenPath();
        return operationInternal(roundId, operationId);
    }

    /** Stage CAS uses the operation's version, independently of later round snapshot versions. */
    public synchronized OperationAdvanceResult advanceOperation(UUID roundId, UUID operationId,
            long expectedOperationVersion, OperationStage target) throws SQLException {
        Objects.requireNonNull(roundId, "roundId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(target, "target");
        if (expectedOperationVersion < 0) throw new IllegalArgumentException("Negative expected operation version");
        checkOpenPath();
        return transaction(() -> {
            var operation = operationInternal(roundId, operationId);
            if (operation.isEmpty()) return OperationAdvanceResult.STALE;
            var current = operation.orElseThrow();
            if (target.ordinal() < current.stage().ordinal()) {
                // A retried historical CAS is already satisfied even if verification completed later.
                if (target != OperationStage.PREPARED && expectedOperationVersion == target.ordinal() - 1L) {
                    return OperationAdvanceResult.DUPLICATE;
                }
                throw new IllegalArgumentException("Operation stage cannot move backwards");
            }
            if (target == current.stage()) {
                return expectedOperationVersion == current.version()
                        || expectedOperationVersion == current.version() - 1
                        ? OperationAdvanceResult.DUPLICATE : OperationAdvanceResult.STALE;
            }
            if (current.version() != expectedOperationVersion) return OperationAdvanceResult.STALE;
            if (target.ordinal() != current.stage().ordinal() + 1) {
                throw new IllegalArgumentException("Operation stage must advance by exactly one");
            }
            try (var statement = connection.prepareStatement("""
                    UPDATE operations SET stage=?, version=version+1
                    WHERE round_id=? AND operation_id=? AND version=?
                    """)) {
                statement.setString(1, target.name());
                statement.setString(2, roundId.toString());
                statement.setString(3, operationId.toString());
                statement.setLong(4, expectedOperationVersion);
                return statement.executeUpdate() == 1 ? OperationAdvanceResult.APPLIED : OperationAdvanceResult.STALE;
            }
        });
    }

    @Override
    public synchronized void close() throws SQLException { connection.close(); }

    /**
     * The live tables of {@link #LIVE_VERSION}: the event log, round snapshots, operations, evidence and first-dragon
     * terminals. No record table references them. Changing them raises {@link #LIVE_VERSION}.
     */
    private void createLiveTables() throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE store_events (
                        sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_id TEXT NOT NULL UNIQUE,
                        round_id TEXT,
                        event_type TEXT NOT NULL,
                        expected_version INTEGER,
                        new_version INTEGER,
                        write_digest BLOB NOT NULL CHECK(length(write_digest)=32),
                        payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32),
                        UNIQUE(round_id, new_version),
                        CHECK(round_id IS NOT NULL
                            AND expected_version>=-1 AND new_version=expected_version+1)
                    )
                    """);
            statement.execute("""
                    CREATE TABLE round_snapshots (
                        round_id TEXT PRIMARY KEY,
                        version INTEGER NOT NULL CHECK(version>=0),
                        payload BLOB NOT NULL,
                        revision INTEGER NOT NULL UNIQUE REFERENCES store_events(sequence)
                    )
                    """);
            statement.execute("""
                    CREATE TABLE operations (
                        operation_id TEXT PRIMARY KEY,
                        round_id TEXT NOT NULL REFERENCES round_snapshots(round_id),
                        event_id TEXT NOT NULL REFERENCES store_events(event_id),
                        operation_type TEXT NOT NULL,
                        expected_version INTEGER NOT NULL CHECK(expected_version>=0),
                        payload BLOB NOT NULL,
                        stage TEXT NOT NULL CHECK(stage IN ('PREPARED', 'APPLIED', 'VERIFIED')),
                        version INTEGER NOT NULL CHECK(version>=0)
                    )
                    """);
            statement.execute("CREATE INDEX operations_by_round ON operations(round_id, stage)");
            statement.execute("""
                    CREATE TABLE evidence_events (
                        sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_id TEXT NOT NULL UNIQUE,
                        round_id TEXT NOT NULL REFERENCES round_snapshots(round_id),
                        kind TEXT NOT NULL,
                        payload BLOB NOT NULL,
                        write_digest BLOB NOT NULL CHECK(length(write_digest)=32),
                        payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32)
                    )
                    """);
            statement.execute("CREATE INDEX evidence_by_round ON evidence_events(round_id, kind, sequence)");
            statement.execute("""
                    CREATE TABLE round_terminals (
                        round_id TEXT PRIMARY KEY REFERENCES round_snapshots(round_id),
                        event_id TEXT NOT NULL UNIQUE REFERENCES store_events(event_id),
                        combat_event_id TEXT NOT NULL UNIQUE REFERENCES evidence_events(event_id),
                        first_dragon_id TEXT NOT NULL,
                        payload BLOB NOT NULL,
                        payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32)
                    )
                    """);
        }
    }

    /**
     * Refuses, before any transaction begins, {@code COMBAT} evidence this build cannot decode or whose content names another
     * round or event than its tags: the write digest covers tags and content separately, so a mismatch stored here would
     * pass every later integrity check.
     */
    private static void requireTaggedCombat(EvidenceWrite evidence) {
        CombatEvent event;
        try { event = CombatEventCodec.decode(evidence.payload()); }
        catch (IllegalArgumentException undecodable) {
            throw new IllegalArgumentException("战斗证据无法被当前版本解码，拒绝写入：" + undecodable.getMessage(), undecodable);
        }
        if (!event.roundId().equals(evidence.roundId()) || !event.eventId().equals(evidence.eventId())) {
            throw new IllegalArgumentException("战斗证据内容与写入标签不一致，拒绝写入：内容为轮次 " + event.roundId() + " 事件 "
                    + event.eventId() + "，标签为轮次 " + evidence.roundId() + " 事件 " + evidence.eventId());
        }
    }

    /** A first-dragon terminal's SETTLING snapshot and the dragon's death, each decoded once. */
    private record Terminal(RoundSnapshot settling, CombatEvent death) {}

    /** A stored terminal with its original SETTLING snapshot, decoded while its tags were validated. */
    private record StoredTerminal(TerminalData data, RoundSnapshot settling) {}

    private static Terminal validateTerminalTags(SnapshotWrite write, EvidenceWrite evidence, UUID firstDragonId) {
        if (write.expectedVersion() < 0 || !("FINISH".equals(write.eventType()) || "DEATH_BATCH".equals(write.eventType()))
                || !"COMBAT".equals(evidence.kind()) || !write.roundId().equals(evidence.roundId())
                || write.eventId().equals(evidence.eventId())) {
            throw new IllegalArgumentException("Invalid first-dragon terminal write tags");
        }
        // commitTerminal runs this before its transaction, so undecodable payloads are refused leaving no row; storedTerminal
        // runs it on stored rows and reports a failure as a damaged database.
        var snapshot = RoundSnapshotCodec.decode(write.payload());
        var death = CombatEventCodec.decode(evidence.payload());
        if (!snapshot.roundId().equals(write.roundId()) || snapshot.version() != write.newVersion()
                || snapshot.phase() != RoundPhase.SETTLING || snapshot.cleanShutdown()
                || !death.roundId().equals(write.roundId()) || !death.eventId().equals(evidence.eventId())
                || !death.victimId().equals(firstDragonId) || !death.lethal()) {
            throw new IllegalArgumentException("Terminal must contain this round's SETTLING snapshot and actual first-dragon death");
        }
        return new Terminal(snapshot, death);
    }

    /**
     * A snapshot keeps only its round's difficulty and is decoded onto this build's rules, so comparing two decoded
     * snapshots' rules compares their difficulties.
     */
    private static void preserveRoundIdentity(RoundSnapshot after, RoundSnapshot before) {
        if (after.sequence() != before.sequence() || after.seed() != before.seed() || !after.rules().equals(before.rules())) {
            throw new IllegalArgumentException("A round's identity, seed and difficulty cannot change");
        }
    }

    private static void preserveTerminal(RoundSnapshot after, RoundSnapshot original) {
        if (!Objects.equals(after.result(), original.result())
                || after.challengeNanos() != original.challengeNanos()
                || after.sequence() != original.sequence() || after.seed() != original.seed()
                || !after.rules().equals(original.rules())) {
            throw new IllegalArgumentException("A committed terminal result and stopped challenge time cannot be replaced");
        }
    }

    private void verifyTerminalCurrent(SnapshotData current) throws SQLException {
        var terminal = storedTerminal(current.roundId());
        if (terminal.isPresent()) {
            try {
                var snapshot = RoundSnapshotCodec.decode(current.payload());
                if (snapshot.version() != current.version() || !snapshot.roundId().equals(current.roundId())) {
                    throw new IllegalArgumentException("Snapshot payload does not match its round/version tags");
                }
                preserveTerminal(snapshot, terminal.orElseThrow().settling());
            } catch (IllegalArgumentException invalid) {
                throw new SQLException("Current snapshot does not preserve its original terminal result", invalid);
            }
        }
    }

    private EvidenceWrite evidenceInternal(UUID eventId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM evidence_events WHERE event_id=?")) {
            statement.setString(1, eventId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Existing evidence event is missing its evidence row");
                byte[] payload = rows.getBytes("payload");
                validatePayload(payload, rows.getBytes("payload_digest"), "Existing combat evidence");
                try {
                    var evidence = new EvidenceWrite(UUID.fromString(rows.getString("round_id")), eventId,
                            rows.getString("kind"), payload);
                    if (!java.security.MessageDigest.isEqual(WriteDigest.evidence(evidence), rows.getBytes("write_digest"))) {
                        throw new SQLException("Existing evidence labels or digest do not match");
                    }
                    return evidence;
                } catch (IllegalArgumentException invalid) {
                    throw new SQLException("Existing evidence tags are invalid", invalid);
                }
            }
        }
    }

    private Optional<TerminalData> terminalInternal(UUID roundId) throws SQLException {
        return storedTerminal(roundId).map(StoredTerminal::data);
    }

    private Optional<StoredTerminal> storedTerminal(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT terminal.*, committed.round_id AS event_round_id,
                    committed.expected_version, committed.new_version, committed.event_type, committed.write_digest,
                    committed.payload_digest AS event_payload_digest,
                    evidence.round_id AS evidence_round_id, evidence.kind AS evidence_kind,
                    evidence.payload AS evidence_payload, evidence.write_digest AS evidence_write_digest,
                    evidence.payload_digest AS evidence_payload_digest
                FROM round_terminals AS terminal
                LEFT JOIN store_events AS committed ON committed.event_id=terminal.event_id
                LEFT JOIN evidence_events AS evidence ON evidence.event_id=terminal.combat_event_id
                WHERE terminal.round_id=?
                """)) {
            statement.setString(1, roundId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                if (!roundId.toString().equals(rows.getString("event_round_id"))
                        || !roundId.toString().equals(rows.getString("evidence_round_id"))) {
                    throw new SQLException("Terminal record has missing or inconsistent owning events");
                }
                byte[] payload = rows.getBytes("payload");
                byte[] evidencePayload = rows.getBytes("evidence_payload");
                validatePayload(payload, rows.getBytes("payload_digest"), "Terminal snapshot");
                validatePayload(payload, rows.getBytes("event_payload_digest"), "Terminal event snapshot");
                validatePayload(evidencePayload, rows.getBytes("evidence_payload_digest"), "Terminal combat evidence");
                try {
                    UUID eventId = UUID.fromString(rows.getString("event_id"));
                    var operations = readOperations(roundId, false).stream().filter(value -> value.eventId().equals(eventId))
                            .map(value -> new PreparedOperation(value.operationId(), value.operationType(),
                                    value.expectedVersion(), value.payload())).toList();
                    var snapshot = new SnapshotWrite(roundId, rows.getLong("expected_version"), rows.getLong("new_version"),
                            payload, eventId, rows.getString("event_type"), operations);
                    var evidence = new EvidenceWrite(roundId, UUID.fromString(rows.getString("combat_event_id")),
                            rows.getString("evidence_kind"), evidencePayload);
                    UUID firstDragonId = UUID.fromString(rows.getString("first_dragon_id"));
                    var decoded = validateTerminalTags(snapshot, evidence, firstDragonId);
                    if (!java.security.MessageDigest.isEqual(WriteDigest.evidence(evidence), rows.getBytes("evidence_write_digest"))
                            || !java.security.MessageDigest.isEqual(WriteDigest.terminal(snapshot, evidence, firstDragonId), rows.getBytes("write_digest"))) {
                        throw new SQLException("Terminal labels or owning write digests do not match");
                    }
                    return Optional.of(new StoredTerminal(new TerminalData(snapshot, evidence, firstDragonId,
                            records.finisher(roundId).orElse(null)), decoded.settling()));
                } catch (IllegalArgumentException malformed) {
                    throw new SQLException("Terminal payload or tags are invalid", malformed);
                }
            }
        }
    }

    private int schemaVersion() throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA user_version")) {
            if (!rows.next()) throw new SQLException("SQLite schema version is missing");
            return rows.getInt(1);
        }
    }

    private Optional<SnapshotData> loadInternal(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT snapshots.round_id, snapshots.version, snapshots.payload,
                    committed.payload_digest,
                    committed.round_id AS event_round_id, committed.new_version AS event_version
                FROM round_snapshots AS snapshots
                LEFT JOIN store_events AS committed ON committed.sequence=snapshots.revision
                WHERE snapshots.round_id=?
                """)) {
            statement.setString(1, roundId.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(snapshot(rows)) : Optional.empty(); }
        }
    }

    private static SnapshotData snapshot(ResultSet rows) throws SQLException {
        String roundId = rows.getString("round_id");
        long version = rows.getLong("version");
        Object eventVersion = rows.getObject("event_version");
        if (!Objects.equals(roundId, rows.getString("event_round_id"))
                || !(eventVersion instanceof Number number) || number.longValue() != version) {
            throw new SQLException("Round snapshot has missing or inconsistent owning event tags");
        }
        byte[] payload = rows.getBytes("payload");
        validatePayload(payload, rows.getBytes("payload_digest"), "Round snapshot");
        try { return new SnapshotData(UUID.fromString(roundId), version, payload); }
        catch (IllegalArgumentException invalidTags) { throw new SQLException("Round snapshot tags are invalid", invalidTags); }
    }

    private static void validatePayload(byte[] payload, byte[] digest, String subject) throws SQLException {
        if (payload == null || digest == null || digest.length != 32
                || !java.security.MessageDigest.isEqual(WriteDigest.payload(payload), digest)) {
            throw new SQLException(subject + " payload digest is missing or does not match");
        }
    }

    private boolean duplicate(UUID eventId, byte[] digest) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT write_digest FROM store_events WHERE event_id=?
                UNION ALL SELECT write_digest FROM evidence_events WHERE event_id=?
                UNION ALL SELECT write_digest FROM progress_events WHERE event_id=?
                UNION ALL SELECT write_digest FROM admin_audits WHERE operation_id=?
                """)) {
            statement.setString(1, eventId.toString());
            statement.setString(2, eventId.toString());
            statement.setString(3, eventId.toString());
            statement.setString(4, eventId.toString());
            try (var rows = statement.executeQuery()) {
                boolean found = false;
                while (rows.next()) {
                    found = true;
                    if (!java.security.MessageDigest.isEqual(rows.getBytes(1), digest)) throw new EventCollisionException(eventId);
                }
                return found;
            }
        }
    }

    /**
     * An audited administrator snapshot's owning event, when it is still there: a live reset drops the event log and keeps
     * the audit, which then has nothing left to match.
     */
    private void verifyAdminOwnerEvent(UUID eventId, byte[] digest) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT write_digest FROM store_events WHERE event_id=?")) {
            statement.setString(1, eventId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return;
                if (!java.security.MessageDigest.isEqual(digest, rows.getBytes("write_digest"))) {
                    throw new SQLException("Administrator audit has no matching owning mutation");
                }
            }
        }
    }

    private long insertEvent(UUID eventId, UUID roundId, String eventType,
            long expectedVersion, long newVersion, byte[] digest, byte[] payloadDigest) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO store_events(event_id, round_id, event_type,
                    expected_version, new_version, write_digest, payload_digest) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, eventId.toString());
            statement.setString(2, roundId.toString());
            statement.setString(3, eventType);
            statement.setLong(4, expectedVersion);
            statement.setLong(5, newVersion);
            statement.setBytes(6, digest);
            statement.setBytes(7, payloadDigest);
            statement.executeUpdate();
        }
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT last_insert_rowid()")) {
            if (!rows.next()) throw new SQLException("Inserted event revision is missing");
            return rows.getLong(1);
        }
    }

    private void insertSnapshot(SnapshotWrite write, byte[] digest) throws SQLException {
        long revision = insertEvent(write.eventId(), write.roundId(), write.eventType(),
                write.expectedVersion(), write.newVersion(), digest, WriteDigest.payload(write.payload()));
        try (var statement = connection.prepareStatement("""
                INSERT INTO round_snapshots(round_id, version, payload, revision) VALUES (?, ?, ?, ?)
                ON CONFLICT(round_id) DO UPDATE SET version=excluded.version,
                    payload=excluded.payload, revision=excluded.revision
                """)) {
            statement.setString(1, write.roundId().toString()); statement.setLong(2, write.newVersion());
            statement.setBytes(3, write.payload()); statement.setLong(4, revision); statement.executeUpdate();
        }
        for (var operation : write.operations()) insertOperation(write, operation);
    }

    private void insertEvidence(EvidenceWrite write) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO evidence_events(event_id, round_id, kind, payload, write_digest, payload_digest)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, write.eventId().toString()); statement.setString(2, write.roundId().toString());
            statement.setString(3, write.kind()); statement.setBytes(4, write.payload());
            statement.setBytes(5, WriteDigest.evidence(write)); statement.setBytes(6, WriteDigest.payload(write.payload()));
            statement.executeUpdate();
        }
    }

    private void insertOperation(SnapshotWrite write, PreparedOperation operation) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO operations(operation_id, round_id, event_id, operation_type,
                    expected_version, payload, stage, version) VALUES (?, ?, ?, ?, ?, ?, 'PREPARED', 0)
                """)) {
            statement.setString(1, operation.operationId().toString());
            statement.setString(2, write.roundId().toString());
            statement.setString(3, write.eventId().toString());
            statement.setString(4, operation.operationType());
            statement.setLong(5, operation.expectedVersion());
            statement.setBytes(6, operation.payload());
            statement.executeUpdate();
        }
    }

    private List<OperationData> readOperations(UUID roundId, boolean pendingOnly) throws SQLException {
        Objects.requireNonNull(roundId, "roundId");
        checkOpenPath();
        var result = new ArrayList<OperationData>();
        String sql = "SELECT * FROM operations WHERE round_id=?"
                + (pendingOnly ? " AND stage<>'VERIFIED'" : "") + " ORDER BY operation_id";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, roundId.toString());
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(operation(rows)); }
        }
        return List.copyOf(result);
    }

    private Optional<OperationData> operationInternal(UUID roundId, UUID operationId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM operations WHERE round_id=? AND operation_id=?")) {
            statement.setString(1, roundId.toString());
            statement.setString(2, operationId.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(operation(rows)) : Optional.empty(); }
        }
    }

    private static OperationData operation(ResultSet rows) throws SQLException {
        return new OperationData(UUID.fromString(rows.getString("round_id")), UUID.fromString(rows.getString("operation_id")),
                UUID.fromString(rows.getString("event_id")), rows.getString("operation_type"), rows.getLong("expected_version"),
                rows.getBytes("payload"), OperationStage.valueOf(rows.getString("stage")), rows.getLong("version"));
    }

    private void checkOpenPath() throws SQLException {
        if (connection.isClosed()) throw new SQLException("Round store is closed");
        try { SafeDatabasePath.validate(databasePath); }
        catch (IOException unsafePath) { throw new SQLException("Database path is no longer safe", unsafePath); }
    }

    private <T> T transaction(SqlAction<T> action) throws SQLException { return transaction("BEGIN IMMEDIATE", action); }

    /** Several reads that see one snapshot of the database; takes no write lock, so writers on other connections go on. */
    private <T> T readTransaction(SqlAction<T> action) throws SQLException { return transaction("BEGIN DEFERRED", action); }

    private <T> T transaction(String begin, SqlAction<T> action) throws SQLException {
        // Xerial's Connection.commit/rollback restart a transaction while autoCommit is false.
        // Explicit SQL avoids a second lock attempt after a commit already became durable.
        boolean began = false;
        try (var statement = connection.createStatement()) {
            statement.execute(begin);
            began = true;
            T value = action.run();
            statement.execute("COMMIT");
            return value;
        } catch (SQLException | RuntimeException | Error transactionFailure) {
            if (began) {
                try (var statement = connection.createStatement()) { statement.execute("ROLLBACK"); }
                catch (SQLException rollbackFailure) { transactionFailure.addSuppressed(rollbackFailure); }
            }
            throw transactionFailure;
        }
    }

    @FunctionalInterface
    private interface SqlAction<T> { T run() throws SQLException; }
}
