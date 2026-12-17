package dev.rushorrot.storage;

import dev.rushorrot.core.round.UnsupportedSnapshotSchemaException;
import dev.rushorrot.persistence.IncompatibleStoreException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;

/**
 * What a storage failure means, told twice: {@link #plain} for the people in game, who never see an exception, a
 * command or a file name, and {@link #advice} for the log beside the original exception, which it supplements and never
 * replaces.
 */
public final class StorageFailure {
    private StorageFailure() {}

    /** One short sentence an operator in game understands, without the exception, commands or file names. */
    public static String plain(Throwable failure) {
        if (find(failure, IncompatibleStoreException.class).isPresent() || find(failure, UnsupportedSnapshotSchemaException.class).isPresent()) {
            return "比赛数据来自不兼容的模组版本。";
        }
        if (find(failure, java.nio.file.AccessDeniedException.class).isPresent()) return "服务器没有权限写入比赛数据。";
        return switch (sqliteCode(failure)) {
            case 5, 6 -> "比赛数据文件正被别的程序占用。";
            case 8 -> "服务器没有权限写入比赛数据。";
            case 13 -> "服务器的磁盘空间不足。";
            case 10 -> "读写比赛数据时磁盘出错。";
            case 11, 26 -> "比赛数据文件已损坏。";
            default -> "服务器处理比赛数据时出了意外错误。";
        };
    }

    /** For the log: what to check and what not to delete, beside the original exception. */
    public static String advice(Throwable failure) {
        // Reached only when the start-up triage (CompetitionDataTriage) could not set the old data aside.
        if (find(failure, IncompatibleStoreException.class).isPresent() || find(failure, UnsupportedSnapshotSchemaException.class).isPresent()) {
            return "这是存储格式版本不兼容，不是数据损坏。服务器启动时会自动整理无法继续使用的比赛数据（备份在世界目录下的 rush_or_rot/discarded），"
                    + "这次没有整理成：请按日志里“开服时整理旧比赛数据失败”一条的原因处理（例如磁盘空间、世界目录的写权限），然后重启服务器。";
        }
        switch (sqliteCode(failure)) {
            case 5, 6: return "检查其他占用同一 SQLite 的进程并释放写锁；修复后由权限等级 3 的管理员申请 recheck-storage 或正常停服重启核验，比赛继续隔离。";
            case 8: return "检查数据库及 WAL/SHM 所在目录的写权限和只读挂载；修复后由权限等级 3 的管理员申请 recheck-storage 或正常停服重启核验，比赛继续隔离。";
            case 13: return "扩容或移走经确认可迁移的其他资料；不要删除数据库、WAL、世界或录像；修复后申请 recheck-storage 或正常停服重启核验。";
            case 10, 11, 26: return "保留数据库及 WAL/SHM 和世界清单，检查存储介质；在副本核验完整性，禁止删除原库重新开局。";
            default: break;
        }
        return "保留原始文件并检查完整错误；世界准备失败可申请 retry-world，FAILED 会话修复存储后可申请 recheck-storage，档案故障需单独修复。";
    }

    /** The primary SQLite result code of the first SQL failure in the cause chain that names one we explain, else 0. */
    private static int sqliteCode(Throwable failure) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            // SQLite extended result codes retain the primary result in the low byte.
            if (cause instanceof SQLException sql) switch (sql.getErrorCode() & 0xff) {
                case 5, 6, 8, 10, 11, 13, 26: return sql.getErrorCode() & 0xff;
                default: break;
            }
        }
        return 0;
    }

    /** The first {@code type} in {@code failure}'s cause chain. */
    private static <T extends Throwable> Optional<T> find(Throwable failure, Class<T> type) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (type.isInstance(cause)) return Optional.of(type.cast(cause));
        }
        return Optional.empty();
    }
}
