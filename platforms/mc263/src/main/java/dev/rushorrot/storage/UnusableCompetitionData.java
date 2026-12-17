package dev.rushorrot.storage;

import dev.rushorrot.core.round.UnsupportedSnapshotSchemaException;
import dev.rushorrot.persistence.IncompatibleStoreException;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;

/**
 * Competition data a start cannot use must never stop the competition (issue #185): a round database of another store
 * schema, one whose snapshots are another build's format, or one that cannot be read at all. Before anything opens it,
 * the competition state that belongs to it moves aside into {@code rush_or_rot/discarded/<time>-<why>/}, laid out as in
 * the world so it can be moved back, and the competition starts again from round 1. A start that stopped on such data
 * instead would leave the players and the operators with nothing they could do in game.
 *
 * <p>What moves is everything that names the old rounds: the database and its sidecars, the player profile journals, the
 * full checkpoints, the round world manifests and dimensions, and vanilla's player data, whose {@code ror_generation}
 * tags would otherwise make every returning player's generation run backwards against a store that restarts at round 1.
 * Lobbies, workshop drafts, the vanilla worlds, advancements and statistics stay where they are.
 *
 * <p>Two passes, around the full checkpoint restore: {@link #discardIfIncompatible} before it, so the restore never
 * works on another build's data, and {@link #discardIfUnreadable} after it, so an interrupted restore can still repair a
 * database it was replacing before that database is judged unreadable.
 *
 * <p>The move is resumable and never blocks: the target holds a marker until every path has moved, and a start that finds
 * the marker finishes that move before anything else. The database moves last, so an interrupted discard is also found
 * again by its probe if the marker is lost. A start whose discard failed still goes on and may recreate some of these
 * paths (an empty profiles directory, say); the resumed move puts such a path beside the one already moved, never over
 * it, so the next start does not fail on it again.
 */
public final class UnusableCompetitionData {
    static final String DISCARDED = "rush_or_rot/discarded";
    static final String MARKER = ".discarding";
    private static final List<String> STATE = List.of("rush_or_rot/profiles", "rush_or_rot/full-checkpoints",
            "rush_or_rot/round-worlds");
    private static final String ROUND_DIMENSIONS = "dimensions/rush_or_rot";
    private static final String PLAYER_DATA = "players/data";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final String RESET = "战绩和历史已清空，所有玩家的背包、末影箱、经验和位置已重置，比赛从第 1 轮重新开始。";

    private UnusableCompetitionData() {}

    /** Why a start could not use the competition data. */
    public enum Cause {
        /** The database's tables are another build's ({@link SqliteRoundStore#RECORDS_VERSION}). */
        STORE_VERSION("store"),
        /** The database opens, but its snapshots are another build's format ({@code RoundSnapshotCodec.SCHEMA}). */
        SNAPSHOT_VERSION("snapshot"),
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
     * @param directory where the old files are now, relative to the world root
     */
    public record Discarded(Reason reason, String directory) {
        public boolean newer() { return reason.newer(); }

        /** What happened and what it cost, in the words an operator in game reads; where the files went is in the log. */
        public String notice() {
            String why = switch (reason.cause()) {
                case UNREADABLE -> "上次的比赛数据读不出来（文件可能已损坏）";
                case STORE_VERSION, SNAPSHOT_VERSION -> newer()
                        ? "上次的比赛数据来自更新的模组版本（模组可能被换回了旧版本）"
                        : "模组更新后，上次的比赛数据和新版本不兼容";
            };
            return why + "，已自动备份到一边：" + RESET + (newer() ? "换回新版本后，备份可以按服务器日志里的说明搬回。" : "备份位置见服务器日志。");
        }

        /** For the console: the versions involved, where the old files are and what can be done with them. */
        public String logLine() {
            String why = switch (reason.cause()) {
                case UNREADABLE -> "比赛数据库无法读取，原因见紧挨着的上一条日志";
                case STORE_VERSION -> "数据库存储格式 schema " + reason.stored() + "，当前版本使用 schema " + reason.supported();
                case SNAPSHOT_VERSION -> "轮次快照格式 schema " + reason.stored() + "，当前版本使用 schema " + reason.supported();
            };
            String after = newer()
                    ? "换回新版本后，先移走新比赛在原位置生成的同名文件，再把它们按原位置搬回；确认不需要可以删掉。"
                    : "确认不需要可以删掉。";
            return "已丢弃无法使用的比赛数据（" + why + "）：" + RESET + "旧文件已移到世界目录下的 " + directory + "，" + after;
        }
    }

    /** The move into {@link #directory} started and did not finish; the next start finishes it. */
    public static final class IncompleteDiscardException extends IOException {
        private final String directory;

        IncompleteDiscardException(String directory, IOException cause) {
            super("丢弃无法使用的比赛数据没有完成，已移走的部分在世界目录下的 " + directory + "，下次启动会接着移完：" + cause.getMessage(), cause);
            this.directory = directory;
        }

        public String directory() { return directory; }
    }

    /**
     * Before the full checkpoint restore: moves the competition state aside when its database is another build's, or
     * finishes a move an earlier start left half done. A database that cannot be read is left for {@link
     * #discardIfUnreadable}, once the restore has had its chance to repair it.
     */
    public static Optional<Discarded> discardIfIncompatible(Path worldRoot, Clock clock) throws IOException {
        return discard(worldRoot, clock, false, failure -> {});
    }

    /**
     * After the full checkpoint restore: moves the competition state aside when its database cannot be used for any
     * reason, so the round session that opens it next never fails on it. {@code unreadable} hears why a database could
     * not be read before it moves; the move itself only says that it could not.
     */
    public static Optional<Discarded> discardIfUnreadable(Path worldRoot, Clock clock, java.util.function.Consumer<Exception> unreadable)
            throws IOException {
        return discard(worldRoot, clock, true, unreadable);
    }

    private static Optional<Discarded> discard(Path worldRoot, Clock clock, boolean anyCause,
            java.util.function.Consumer<Exception> unreadable) throws IOException {
        Path root = worldRoot.toAbsolutePath().normalize();
        var interrupted = interrupted(root);
        if (interrupted.isPresent()) return Optional.of(finish(root, interrupted.get()));
        Path database = root.resolve(RoundStoragePaths.DATABASE);
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        var reason = probe(database, unreadable);
        if (reason.isEmpty() || !anyCause && reason.get().cause() == Cause.UNREADABLE) return Optional.empty();
        String name = LocalDateTime.now(clock).format(STAMP) + "-" + reason.get().label();
        Path target = root.resolve(DISCARDED).resolve(name);
        for (int suffix = 2; Files.exists(target, LinkOption.NOFOLLOW_LINKS); suffix++) {
            target = root.resolve(DISCARDED).resolve(name + "-" + suffix);
        }
        Files.createDirectories(target);
        write(target.resolve(MARKER), reason.get().marker());
        FullCheckpoint.forceDirectory(target.getParent());
        return Optional.of(finish(root, target));
    }

    /**
     * Why a round session could not use {@code database}, or empty when it can: the store must be of this build's
     * schema, pass its integrity check, and hold a latest snapshot this build decodes, under the labels it was stored with.
     */
    static Optional<Reason> probe(Path database, java.util.function.Consumer<Exception> unreadable) {
        try {
            var store = SqliteRoundStore.incompatibleSchema(database);
            if (store.isPresent()) return Optional.of(new Reason(Cause.STORE_VERSION, store.getAsInt(), SqliteRoundStore.RECORDS_VERSION));
            SqliteRoundStore.inspectLatest(database);
            return Optional.empty();
        } catch (Exception failure) {
            var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
            for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
                if (cause instanceof IncompatibleStoreException store) {
                    return Optional.of(new Reason(Cause.STORE_VERSION, store.storedVersion(), store.supportedVersion()));
                }
                if (cause instanceof UnsupportedSnapshotSchemaException snapshot) {
                    return Optional.of(new Reason(Cause.SNAPSHOT_VERSION, snapshot.stored(), snapshot.supported()));
                }
            }
            unreadable.accept(failure);
            return Optional.of(Reason.UNREADABLE);
        }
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

    private static Discarded finish(Path root, Path target) throws IOException {
        String directory = root.relativize(target).toString().replace('\\', '/');
        try {
            var reason = Reason.parse(Files.readAllLines(target.resolve(MARKER), StandardCharsets.UTF_8));
            // The database moves last: once it is in the target every path has moved, and whatever stands at the old
            // places now belongs to the competition that started over after a failed finish, which must stay.
            if (!Files.exists(target.resolve(RoundStoragePaths.DATABASE), LinkOption.NOFOLLOW_LINKS)) {
                for (String path : paths(root)) move(root, target, path);
            }
            // vanilla saves players into this directory without creating it again
            Files.createDirectories(root.resolve(PLAYER_DATA));
            Files.delete(target.resolve(MARKER));
            FullCheckpoint.forceDirectory(target);
            return new Discarded(reason, directory);
        } catch (IOException failure) {
            throw new IncompleteDiscardException(directory, failure);
        }
    }

    /** Every path to move, relative to the world root, the database's own files last and its main file after its sidecars. */
    private static List<String> paths(Path root) throws IOException {
        var paths = new ArrayList<>(STATE);
        Path dimensions = root.resolve(ROUND_DIMENSIONS);
        if (Files.isDirectory(dimensions, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(dimensions, "round_*")) {
                for (Path entry : entries) paths.add(ROUND_DIMENSIONS + "/" + entry.getFileName());
            }
        }
        paths.add(PLAYER_DATA);
        for (String sidecar : new String[] {"-journal", "-shm", "-wal"}) paths.add(RoundStoragePaths.DATABASE + sidecar);
        paths.add(RoundStoragePaths.DATABASE);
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
        Files.move(source, destination, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        // each rename durable before the next, so a power cut leaves a prefix of the order, the database last
        FullCheckpoint.forceDirectory(source.getParent());
        FullCheckpoint.forceDirectory(destination.getParent());
    }

    private static void write(Path file, String text) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, text, StandardCharsets.UTF_8);
        Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
}
