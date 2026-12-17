package dev.rushorrot.storage;

import dev.rushorrot.persistence.SeasonUpgrade;
import dev.rushorrot.persistence.SqliteRoundStore;
import dev.rushorrot.persistence.StoreProbe;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * What a start makes of the competition data an earlier build left (docs/plan/赛季与版本升级.md, section 3; issue #185),
 * before anything opens it. Competition data must never stop the competition: whatever this build cannot carry on is set
 * aside into {@code rush_or_rot/discarded/<time>-<why>/}, laid out as in the world so it can be moved back.
 * <ul>
 *   <li><b>Discard</b>: a database this build cannot keep the records of (a newer build's, one older than any it
 *       migrates, one holding histories it cannot convert, or one that cannot be read at all) moves aside whole with
 *       every state naming its rounds, and the competition starts again from round 1.</li>
 *   <li><b>Live reset</b>: the records stay but the round in play cannot (its live tables or latest snapshot are another
 *       build's), or this build's rules version differs from the current season's: the database is backed up, every state
 *       naming the round in play moves aside, and {@link SqliteRoundStore#resetLive(Path, Optional)} gives the round up in
 *       the database, opening a new season when the rules changed after the season settled a round.</li>
 *   <li><b>Migration</b>: records of an older version this build migrates are backed up before the session opens and
 *       migrates them; nothing else changes.</li>
 * </ul>
 * A season with no edition yet (a fresh database, or one from before editions) is no rules change: the round session
 * records this build's edition on it as it opens.
 *
 * <p>What moves is everything that names the rounds given up: the player profile journals, the full checkpoints, the round
 * world manifests and dimensions, and vanilla's player data, whose {@code ror_generation} tags and positions belong to
 * them; and for a discard the database and its sidecars too. Lobbies, workshop drafts, the vanilla worlds, advancements
 * and statistics stay where they are.
 *
 * <p>Two passes, around the full checkpoint restore: {@link Pass#BEFORE_RESTORE}, so the restore never works on data this
 * build cannot carry on, and {@link Pass#AFTER_RESTORE}, so an interrupted restore can still repair a database it was
 * replacing before that database is judged unreadable; the migration backup is taken then, right before the session
 * migrates the file. A live reset waits for the second pass while a restore is still under way
 * ({@link FullCheckpoint#restoreInterrupted}): it moves the full checkpoints the restore is reading.
 *
 * <p>Discards and live resets are resumable: the target holds a marker naming the action until it has finished, written
 * durably before anything moves, and a start that finds the marker finishes that action before anything else. A discard
 * moves the database last, so an interrupted one is also found again by its probe if the marker is lost. A live reset
 * names itself with an id in its marker that the database records in the transaction that resets it, so a resumed one
 * asks the database whether it committed and then never moves or resets what the competition made since. A start whose
 * action failed does not open the competition (the caller's to enforce) but may still recreate some of these paths; a
 * resumed move puts such a path beside the one already moved, never over it, so the next start does not fail on it again.
 */
public final class CompetitionDataTriage {
    static final String DISCARDED = "rush_or_rot/discarded";
    static final String MARKER = ".discarding";
    private static final String LIVE_RESET = "LIVE_RESET";
    private static final List<String> STATE = List.of("rush_or_rot/profiles", FullCheckpoint.DIRECTORY, "rush_or_rot/round-worlds");
    private static final String ROUND_DIMENSIONS = "dimensions/rush_or_rot";
    private static final String PLAYER_DATA = "players/data";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final String RESET = "战绩和历史已清空，所有玩家的背包、末影箱、经验和位置已重置，比赛从第 1 轮重新开始。";
    private static final String PLAYERS_RESET = "所有玩家的背包、末影箱、经验和位置已重置";

    private CompetitionDataTriage() {}

    /** The build starting: what a rules change is judged against and what a new season records. */
    public record Build(String modVersion, String rulesVersion) {
        public Build {
            Objects.requireNonNull(modVersion); Objects.requireNonNull(rulesVersion);
        }
    }

    /** Which side of the full checkpoint restore a triage runs on. */
    public enum Pass {
        /** Discards and live resets only; a database that cannot be read is left for the restore to repair. */
        BEFORE_RESTORE,
        /** Everything, a database that cannot be read and the backup before a migration included. */
        AFTER_RESTORE
    }

    /** What a triage did. */
    public sealed interface Outcome permits Discarded, LiveReset, Migrated {
        /** What an operator in game reads at the next join, if anything; where the files went is in the log. */
        Optional<String> notice();

        /** For the console: why, the versions involved and where the old files are. */
        String logLine();

        /** Whether the round the database held is gone, so a full checkpoint restored before cannot be resumed. */
        boolean roundGivenUp();
    }

    /** Why a start could not keep the competition records. */
    public enum Cause {
        /** The records are of a version this build neither reads nor migrates ({@link SqliteRoundStore#RECORDS_VERSION}). */
        STORE_VERSION("store"),
        /** The records are of a version this build migrates, but hold histories in a format it no longer reads. */
        UNMIGRATABLE("unmigratable"),
        /** The database cannot be read at all, or what it holds does not hold together. */
        UNREADABLE("unreadable");

        private final String tag;
        Cause(String tag) { this.tag = tag; }
    }

    /**
     * @param stored    the version the data was written at; 0 for {@link Cause#UNREADABLE}
     * @param supported the version this build uses; 0 for {@link Cause#UNREADABLE}
     */
    public record Reason(Cause cause, int stored, int supported) {
        static final Reason UNREADABLE = new Reason(Cause.UNREADABLE, 0, 0);

        /** A newer build wrote it: the mod was probably swapped back to an older one. */
        public boolean newer() { return cause != Cause.UNREADABLE && stored > supported; }

        String label() { return cause == Cause.UNREADABLE ? cause.tag : cause.tag + stored; }

        String marker() { return cause.name() + "\n" + stored + "\n" + supported + "\n"; }

        static Reason parse(List<String> marker) {
            try { return new Reason(Cause.valueOf(marker.get(0).trim()), Integer.parseInt(marker.get(1).trim()), Integer.parseInt(marker.get(2).trim())); }
            // The move still finishes; only its explanation is lost.
            catch (RuntimeException unknown) { return UNREADABLE; }
        }
    }

    /**
     * Everything moved aside, the database included; the competition starts again from round 1.
     *
     * @param directory where the old files are now, relative to the world root
     */
    public record Discarded(Reason reason, String directory) implements Outcome {
        public boolean newer() { return reason.newer(); }

        @Override public boolean roundGivenUp() { return true; }

        @Override public Optional<String> notice() {
            String why = switch (reason.cause()) {
                case UNREADABLE -> "上次的比赛数据读不出来（文件可能已损坏）";
                case STORE_VERSION, UNMIGRATABLE -> newer()
                        ? "上次的比赛数据来自更新的模组版本（模组可能被换回了旧版本）"
                        : "模组更新后，上次的比赛数据和新版本不兼容";
            };
            return Optional.of(why + "，已自动备份到一边：" + RESET
                    + (newer() ? "换回新版本后，备份可以按服务器日志里的说明搬回。" : "备份位置见服务器日志。"));
        }

        @Override public String logLine() {
            String why = switch (reason.cause()) {
                case UNREADABLE -> "比赛数据库无法读取，原因见紧挨着的上一条日志";
                case STORE_VERSION -> "数据库存储格式 schema " + reason.stored() + "，当前版本使用 schema " + reason.supported();
                case UNMIGRATABLE -> "数据库存储格式 schema " + reason.stored() + " 里有当前版本已经读不了的旧格式战绩，无法升级到 schema "
                        + reason.supported();
            };
            String after = newer()
                    ? "换回新版本后，先移走新比赛在原位置生成的同名文件，再把它们按原位置搬回；确认不需要可以删掉。"
                    : "确认不需要可以删掉。";
            return "已丢弃无法使用的比赛数据（" + why + "）：" + RESET + "旧文件已移到世界目录下的 " + directory + "，" + after;
        }
    }

    /** Why a live reset gave up the round in play. */
    public enum ResetCause {
        /** The round in play is another build's (its live tables or latest snapshot); the rules did not change. */
        LIVE("live"),
        /** This build's rules version differs from the current season's. */
        RULES("rules");

        private final String tag;
        ResetCause(String tag) { this.tag = tag; }
    }

    /**
     * The round in play given up and the players' state moved aside; the records stay.
     *
     * @param previousRules the current season's rules version before, for {@link ResetCause#RULES}
     * @param result        what the database made of a rules change; {@link SeasonUpgrade.Outcome#UNCHANGED} without one
     * @param directory     where the backup and the old files are, relative to the world root
     */
    public record LiveReset(ResetCause cause, Build build, Optional<String> previousRules, SeasonUpgrade.Result result,
                            String directory) implements Outcome {
        @Override public boolean roundGivenUp() { return true; }

        /** Whether a season opened with this start. */
        public boolean newSeason() { return result.outcome() == SeasonUpgrade.Outcome.NEW_SEASON; }

        @Override public Optional<String> notice() {
            if (cause == ResetCause.LIVE) {
                return Optional.of("模组更新后，正在进行的一轮和新版本不兼容，已作废：战绩和赛季都保留，" + PLAYERS_RESET + "。旧数据的备份位置见服务器日志。");
            }
            String rules = "模组规则已更新到 " + build.rulesVersion();
            return Optional.of(switch (result.outcome()) {
                case NEW_SEASON -> rules + "，已自动开启第 " + result.season() + " 赛季：正在进行的一轮已作废，" + PLAYERS_RESET
                        + "，往届战绩保留在档案区。旧数据的备份位置见服务器日志。";
                case RELABELLED -> rules + "，本赛季还没有结算过的轮次，直接按新规则进行：正在进行的一轮已作废，" + PLAYERS_RESET + "。";
                // Only when the season already ran on these rules (the database moved on before the marker was written).
                case UNCHANGED -> rules + "：正在进行的一轮已作废，" + PLAYERS_RESET + "。旧数据的备份位置见服务器日志。";
            });
        }

        @Override public String logLine() {
            String why = cause == ResetCause.LIVE
                    ? "正在进行的一轮由别的模组版本写下（进行中数据或轮次快照格式不兼容），当前模组 " + build.modVersion()
                    : "规则版本 " + previousRules.orElse("未知") + " → " + build.rulesVersion() + "（模组 " + build.modVersion() + "）";
            String season = switch (result.outcome()) {
                case NEW_SEASON -> "已自动开启第 " + result.season() + " 赛季，";
                case RELABELLED -> "第 " + result.season() + " 赛季还没有结算过的轮次，直接改按新规则，";
                case UNCHANGED -> cause == ResetCause.LIVE ? "赛季不变，" : "数据库此前已按新规则处理，";
            };
            return "已作废正在进行的一轮（" + why + "）：" + season + "战绩和往届赛季保留，玩家档案、完整保存点、每轮世界和原版玩家数据已移到世界目录下的 "
                    + directory + "，重置前的完整数据库备份在 " + directory + "/" + RoundStoragePaths.DATABASE + "；确认不需要可以删掉。";
        }
    }

    /**
     * Records of an older version, backed up whole before the session migrates them as it opens the database.
     *
     * @param directory where the backup is, relative to the world root
     */
    public record Migrated(int from, String directory) implements Outcome {
        @Override public boolean roundGivenUp() { return false; }

        @Override public Optional<String> notice() { return Optional.empty(); }

        @Override public String logLine() {
            return "比赛战绩数据库为 schema " + from + "，当前版本使用 schema " + SqliteRoundStore.RECORDS_VERSION
                    + "，打开时自动升级；升级前的完整备份在世界目录下的 " + directory + "/" + RoundStoragePaths.DATABASE + "，确认升级无误后可以删掉。";
        }
    }

    /**
     * The backup before a migration could not be made. Unlike any other failure here it does not keep the competition from
     * opening: the migration checks everything before it writes and rolls back whole (docs/plan/赛季与版本升级.md, section 8).
     */
    public static final class MigrationBackupException extends IOException {
        MigrationBackupException(IOException cause) { super("迁移前备份比赛数据库失败：" + cause.getMessage(), cause); }
    }

    /**
     * What operators read on the panel when a triage failed and the competition stays closed for this start: plain words,
     * the details in the log.
     */
    public static String blockedSummary(Throwable failure) {
        return "开服时整理旧比赛数据失败：" + StorageFailure.plain(failure) + "详情见服务器日志。";
    }

    /** The move or reset into {@link #directory} started and did not finish; the next start finishes it. */
    public static final class IncompleteDiscardException extends IOException {
        private final String directory;

        IncompleteDiscardException(String directory, IOException cause) {
            super("处理无法继续使用的比赛数据没有完成，已移走的部分在世界目录下的 " + directory + "，下次启动会接着完成：" + cause.getMessage(), cause);
            this.directory = directory;
        }

        public String directory() { return directory; }
    }

    /**
     * Finishes an action an earlier start left half done, or judges the database as {@code pass} allows: see the class
     * comment. {@code unreadable} hears why a database could not be read before it moves; the move itself only says that it
     * could not. Empty when nothing had to change, or a live reset waits for the restore. Throws
     * {@link MigrationBackupException} when only the backup before a migration failed, any other exception when an action
     * failed and the competition must not open.
     */
    public static Optional<Outcome> triage(Path worldRoot, Clock clock, Pass pass, Build build, Consumer<Exception> unreadable)
            throws IOException {
        Path root = worldRoot.toAbsolutePath().normalize();
        // The restore replaces the database and reads the full checkpoints, which a live reset moves: it goes first.
        boolean restoring = pass == Pass.BEFORE_RESTORE && FullCheckpoint.restoreInterrupted(root);
        var interrupted = interrupted(root);
        if (interrupted.isPresent()) {
            if (restoring && liveReset(interrupted.get())) return Optional.empty();
            return Optional.of(finish(root, interrupted.get(), build));
        }
        Path database = root.resolve(RoundStoragePaths.DATABASE);
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        StoreProbe probe;
        Optional<String> rules;
        try {
            probe = SqliteRoundStore.probe(database);
            // The same tests a round session makes when it opens the store: what passes here, it opens.
            if (probe.opens()) SqliteRoundStore.inspectLatest(database);
            rules = probe.keepsRecords() ? SqliteRoundStore.currentEdition(database).map(edition -> edition.rulesVersion()) : Optional.empty();
        } catch (Exception failure) {
            if (pass == Pass.BEFORE_RESTORE) return Optional.empty();
            unreadable.accept(failure);
            return Optional.of(discard(root, clock, Reason.UNREADABLE));
        }
        if (probe.discardsRecords()) {
            var cause = probe.records() == StoreProbe.Records.UNMIGRATABLE ? Cause.UNMIGRATABLE : Cause.STORE_VERSION;
            return Optional.of(discard(root, clock, new Reason(cause, probe.storedVersion(), SqliteRoundStore.RECORDS_VERSION)));
        }
        boolean rulesChanged = rules.isPresent() && !rules.get().equals(build.rulesVersion());
        if (rulesChanged || probe.needsLiveReset()) {
            if (restoring) return Optional.empty();
            var upgrade = rulesChanged
                    ? Optional.of(new SeasonUpgrade(build.modVersion(), build.rulesVersion(), clock.millis())) : Optional.<SeasonUpgrade>empty();
            return Optional.of(resetLive(root, clock, rulesChanged ? ResetCause.RULES : ResetCause.LIVE, rules, upgrade, build));
        }
        if (pass == Pass.AFTER_RESTORE && probe.records() == StoreProbe.Records.MIGRATABLE) {
            try {
                Path target = target(root, clock, "records" + probe.storedVersion());
                backup(database, target.resolve(RoundStoragePaths.DATABASE));
                return Optional.of(new Migrated(probe.storedVersion(), relative(root, target)));
            } catch (IOException failure) { throw new MigrationBackupException(failure); }
        }
        return Optional.empty();
    }

    private static Discarded discard(Path root, Clock clock, Reason reason) throws IOException {
        Path target = target(root, clock, reason.label());
        write(target.resolve(MARKER), reason.marker());
        FullCheckpoint.forceDirectory(target.getParent());
        return (Discarded) finish(root, target, null);
    }

    private static LiveReset resetLive(Path root, Clock clock, ResetCause cause, Optional<String> previousRules,
            Optional<SeasonUpgrade> upgrade, Build build) throws IOException {
        Path target = target(root, clock, cause.tag);
        var marker = new StringBuilder(LIVE_RESET + "\n" + cause.name() + "\n" + previousRules.orElse("") + "\n"
                + build.modVersion() + "\n" + build.rulesVersion() + "\n" + UUID.randomUUID() + "\n");
        upgrade.ifPresent(value -> marker.append(value.occurredAtEpochMillis()).append('\n'));
        write(target.resolve(MARKER), marker.toString());
        FullCheckpoint.forceDirectory(target.getParent());
        return (LiveReset) finish(root, target, build);
    }

    /** A new directory under {@link #DISCARDED} for this start, never one an earlier start used. */
    private static Path target(Path root, Clock clock, String label) throws IOException {
        String name = LocalDateTime.now(clock).format(STAMP) + "-" + label;
        Path target = root.resolve(DISCARDED).resolve(name);
        for (int suffix = 2; Files.exists(target, LinkOption.NOFOLLOW_LINKS); suffix++) {
            target = root.resolve(DISCARDED).resolve(name + "-" + suffix);
        }
        Files.createDirectories(target);
        return target;
    }

    /** Whether the action {@code target}'s marker names is a live reset. */
    private static boolean liveReset(Path target) throws IOException {
        var marker = Files.readAllLines(target.resolve(MARKER), StandardCharsets.UTF_8);
        return !marker.isEmpty() && marker.getFirst().trim().equals(LIVE_RESET);
    }

    private static Optional<Path> interrupted(Path root) throws IOException {
        Path discarded = root.resolve(DISCARDED);
        if (!Files.isDirectory(discarded, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(discarded)) {
            for (Path entry : entries) {
                if (Files.isRegularFile(entry.resolve(MARKER), LinkOption.NOFOLLOW_LINKS)) return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /** Finishes the action {@code target}'s marker names; {@code build} only stands in for a live reset marker that lost it. */
    private static Outcome finish(Path root, Path target, Build build) throws IOException {
        String directory = relative(root, target);
        try {
            var marker = Files.readAllLines(target.resolve(MARKER), StandardCharsets.UTF_8);
            Outcome outcome = !marker.isEmpty() && marker.getFirst().trim().equals(LIVE_RESET)
                    ? finishReset(root, target, directory, marker, build) : finishDiscard(root, target, directory, marker);
            Files.delete(target.resolve(MARKER));
            FullCheckpoint.forceDirectory(target);
            return outcome;
        } catch (IOException failure) {
            throw new IncompleteDiscardException(directory, failure);
        }
    }

    private static Discarded finishDiscard(Path root, Path target, String directory, List<String> marker) throws IOException {
        var reason = Reason.parse(marker);
        // The database moves last: once it is in the target every path has moved, and whatever stands at the old
        // places now belongs to the competition that started over after a failed finish, which must stay.
        if (!Files.exists(target.resolve(RoundStoragePaths.DATABASE), LinkOption.NOFOLLOW_LINKS)) {
            var paths = statePaths(root);
            for (String sidecar : new String[] {"-journal", "-shm", "-wal"}) paths.add(RoundStoragePaths.DATABASE + sidecar);
            paths.add(RoundStoragePaths.DATABASE);
            for (String path : paths) move(root, target, path);
        }
        // vanilla saves players into this directory without creating it again
        Files.createDirectories(root.resolve(PLAYER_DATA));
        return new Discarded(reason, directory);
    }

    /**
     * Marker lines: {@link #LIVE_RESET}, the cause, the previous rules version (blank when unknown), the build's mod and
     * rules versions, the reset's id, then for a rules change the upgrade time. Whether the database was reset is the
     * database's to say ({@link SqliteRoundStore#liveResetResult}): once it was, nothing moves again and the outcome is
     * read back from it.
     */
    private static LiveReset finishReset(Path root, Path target, String directory, List<String> marker, Build fallback)
            throws IOException {
        ResetCause cause;
        Build build;
        Optional<String> previous;
        UUID resetId;
        Optional<SeasonUpgrade> upgrade;
        try {
            cause = ResetCause.valueOf(marker.get(1).trim());
            previous = Optional.of(marker.get(2).trim()).filter(value -> !value.isEmpty());
            build = new Build(marker.get(3).trim(), marker.get(4).trim());
            resetId = UUID.fromString(marker.get(5).trim());
            upgrade = cause == ResetCause.RULES
                    ? Optional.of(new SeasonUpgrade(build.modVersion(), build.rulesVersion(), Long.parseLong(marker.get(6).trim())))
                    : Optional.empty();
        } catch (RuntimeException unreadable) {
            // The marker is ours and written whole (a temporary file forced and renamed); this is damage. Give the round
            // up all the same, under an id of its own.
            if (fallback == null) throw new IOException("Live reset marker is unreadable", unreadable);
            cause = ResetCause.LIVE; build = fallback; previous = Optional.empty(); upgrade = Optional.empty(); resetId = UUID.randomUUID();
        }
        Path database = root.resolve(RoundStoragePaths.DATABASE);
        Optional<SeasonUpgrade.Result> done;
        try { done = Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS) ? SqliteRoundStore.liveResetResult(database, resetId, upgrade) : Optional.empty(); }
        catch (java.sql.SQLException failure) { throw new IOException("读取进行中数据的重置结果失败：" + failure.getMessage(), failure); }
        if (done.isPresent()) return new LiveReset(cause, build, previous, done.orElseThrow(), directory);
        // The backup first: until it exists, nothing else has changed.
        Path backup = target.resolve(RoundStoragePaths.DATABASE);
        if (!Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) backup(database, backup);
        for (String path : statePaths(root)) move(root, target, path);
        Files.createDirectories(root.resolve(PLAYER_DATA));
        SeasonUpgrade.Result result;
        try { result = SqliteRoundStore.resetLive(database, upgrade, resetId); }
        catch (java.sql.SQLException failure) { throw new IOException("重置进行中的比赛数据失败：" + failure.getMessage(), failure); }
        return new LiveReset(cause, build, previous, result, directory);
    }

    /**
     * A whole copy of {@code database} at {@code destination}, made through SQLite (never the raw files, so whatever is
     * still in the WAL is in it) under a temporary name and renamed once complete: a copy that exists is whole.
     */
    private static void backup(Path database, Path destination) throws IOException {
        Path partial = destination.resolveSibling(destination.getFileName() + ".partial");
        Files.createDirectories(destination.getParent());
        Files.deleteIfExists(partial);
        try { SqliteRoundStore.backup(database, partial); }
        catch (java.sql.SQLException failure) { throw new IOException("备份比赛数据库失败：" + failure.getMessage(), failure); }
        Files.move(partial, destination, StandardCopyOption.ATOMIC_MOVE);
        FullCheckpoint.forceDirectory(destination.getParent());
    }

    /** Every path naming the rounds, relative to the world root, but the database. */
    private static List<String> statePaths(Path root) throws IOException {
        var paths = new ArrayList<>(STATE);
        Path dimensions = root.resolve(ROUND_DIMENSIONS);
        if (Files.isDirectory(dimensions, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(dimensions, "round_*")) {
                for (Path entry : entries) paths.add(ROUND_DIMENSIONS + "/" + entry.getFileName());
            }
        }
        paths.add(PLAYER_DATA);
        return paths;
    }

    private static void move(Path root, Path target, String path) throws IOException {
        Path source = root.resolve(path);
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
        Path destination = target.resolve(path);
        // Already moved by an earlier, failed start that then recreated the path: keep both, overwrite neither.
        for (int copy = 2; Files.exists(destination, LinkOption.NOFOLLOW_LINKS); copy++) {
            destination = target.resolve(path + "~" + copy);
        }
        Files.createDirectories(destination.getParent());
        // a rename within the world directory: instant, and never a half-copied file
        Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
        // each rename durable before the next, so a power cut leaves a prefix of the order, the database last
        FullCheckpoint.forceDirectory(source.getParent());
        FullCheckpoint.forceDirectory(destination.getParent());
    }

    private static String relative(Path root, Path target) {
        return root.relativize(target).toString().replace('\\', '/');
    }

    /** {@code text} as {@code file}, whole and durable: forced to disk under a temporary name, renamed, and the rename forced. */
    private static void write(Path file, String text) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try (var channel = FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            var buffer = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        FullCheckpoint.forceDirectory(file.getParent());
    }
}
