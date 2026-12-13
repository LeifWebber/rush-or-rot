package dev.rushorrot.storage;

import dev.rushorrot.persistence.SqliteRoundStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A round database of a schema this build does not open (an older one, which is never converted, or a newer one after a
 * downgrade) must not stop the competition (issue #185). Before anything opens it, the competition state that belongs to
 * it moves aside into {@code rush_or_rot/discarded/<time>-schema<N>/}, laid out as in the world so it can be moved back,
 * and the competition starts again from round 1.
 *
 * <p>What moves is everything that names the old rounds: the database and its sidecars, the player profile journals, the
 * full checkpoints, the round world manifests and dimensions, and vanilla's player data, whose {@code ror_generation}
 * tags would otherwise make every returning player's generation run backwards against a store that restarts at round 1.
 * Lobbies, workshop drafts, the vanilla worlds, advancements and statistics stay where they are.
 *
 * <p>The move is resumable and never blocks: the target holds a marker until every path has moved, and a start that finds
 * the marker finishes that move before anything else. The database moves last, so an interrupted discard is also found
 * again by its schema if the marker is lost. A start whose discard failed still goes on and may recreate some of these
 * paths (an empty profiles directory, say); the resumed move puts such a path beside the one already moved, never over
 * it, so the next start does not fail on it again.
 */
public final class IncompatibleCompetitionData {
    static final String DISCARDED = "rush_or_rot/discarded";
    static final String MARKER = ".discarding";
    private static final List<String> STATE = List.of("rush_or_rot/profiles", "rush_or_rot/full-checkpoints",
            "rush_or_rot/round-worlds");
    private static final String ROUND_DIMENSIONS = "dimensions/rush_or_rot";
    private static final String PLAYER_DATA = "players/data";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private IncompatibleCompetitionData() {}

    /**
     * @param schema    the discarded database's schema
     * @param supported the schema this build opens
     * @param directory where the old files are now, relative to the world root
     */
    public record Discarded(int schema, int supported, String directory) {
        public boolean newer() { return schema > supported; }

        /** One line for the console and for operators: what happened, what it cost and where the files are. */
        public String notice() {
            String version = newer()
                    ? "存储格式 schema " + schema + "，比当前版本的 schema " + supported + " 更新，可能是模组被换成了旧版本"
                    : "存储格式 schema " + schema + "，当前版本使用 schema " + supported;
            String after = newer()
                    ? "换回新版本后，先移走新比赛在原位置生成的同名文件，再把它们按原位置搬回；确认不需要可以删掉。"
                    : "确认不需要可以删掉。";
            return "已丢弃不兼容版本的比赛数据（" + version + "）：战绩和历史已清空，所有玩家的背包、末影箱、经验和位置已重置，"
                    + "比赛从第 1 轮重新开始。旧文件已移到世界目录下的 " + directory + "，" + after;
        }
    }

    /** The move into {@link #directory} started and did not finish; the next start finishes it. */
    public static final class IncompleteDiscardException extends IOException {
        private final String directory;

        IncompleteDiscardException(String directory, IOException cause) {
            super("丢弃不兼容版本的比赛数据没有完成，已移走的部分在世界目录下的 " + directory + "，下次启动会接着移完：" + cause.getMessage(), cause);
            this.directory = directory;
        }

        public String directory() { return directory; }
    }

    /**
     * Moves the competition state aside when its database is one this build refuses, or finishes a move an earlier start
     * left half done. A database that cannot be read at all is left in place and its error thrown: damage is the round
     * session's to report, never a reason to discard.
     */
    public static Optional<Discarded> discardIfIncompatible(Path worldRoot, Clock clock) throws IOException, SQLException {
        Path root = worldRoot.toAbsolutePath().normalize();
        var interrupted = interrupted(root);
        if (interrupted.isPresent()) return Optional.of(finish(root, interrupted.get()));
        Path database = root.resolve(RoundStoragePaths.DATABASE);
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        var schema = SqliteRoundStore.incompatibleSchema(database);
        if (schema.isEmpty()) return Optional.empty();
        String name = LocalDateTime.now(clock).format(STAMP) + "-schema" + schema.getAsInt();
        Path target = root.resolve(DISCARDED).resolve(name);
        for (int suffix = 2; Files.exists(target, LinkOption.NOFOLLOW_LINKS); suffix++) {
            target = root.resolve(DISCARDED).resolve(name + "-" + suffix);
        }
        Files.createDirectories(target);
        write(target.resolve(MARKER), schema.getAsInt() + "\n" + SqliteRoundStore.SCHEMA_VERSION + "\n");
        FullCheckpoint.forceDirectory(target.getParent());
        return Optional.of(finish(root, target));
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
            var marker = Files.readAllLines(target.resolve(MARKER), StandardCharsets.UTF_8);
            int schema, supported;
            try { schema = Integer.parseInt(marker.get(0).trim()); supported = Integer.parseInt(marker.get(1).trim()); }
            catch (RuntimeException invalid) { throw new IOException("丢弃标记无法读取：" + target.resolve(MARKER), invalid); }
            // The database moves last: once it is in the target every path has moved, and whatever stands at the old
            // places now belongs to the competition that started over after a failed finish, which must stay.
            if (!Files.exists(target.resolve(RoundStoragePaths.DATABASE), LinkOption.NOFOLLOW_LINKS)) {
                for (String path : paths(root)) move(root, target, path);
            }
            // vanilla saves players into this directory without creating it again
            Files.createDirectories(root.resolve(PLAYER_DATA));
            Files.delete(target.resolve(MARKER));
            FullCheckpoint.forceDirectory(target);
            return new Discarded(schema, supported, directory);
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
