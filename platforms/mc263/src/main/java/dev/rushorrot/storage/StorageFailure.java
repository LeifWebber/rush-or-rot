package dev.rushorrot.storage;

import dev.rushorrot.persistence.IncompatibleStoreException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;

/** Concrete recovery instructions supplement, and never replace, the original exception. */
public final class StorageFailure {
    private StorageFailure() {}

    public static String advice(Throwable failure) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            // Reached only when the start-up discard (IncompatibleCompetitionData) could not move the old data aside.
            if (cause instanceof IncompatibleStoreException) {
                return "这是存储格式版本不兼容，不是数据损坏。服务器启动时会把不兼容的比赛数据自动移到世界目录下的 rush_or_rot/discarded，"
                        + "这次没有移成：请按控制台里“丢弃不兼容版本的比赛数据失败”一条的原因处理（例如世界目录没有写权限），然后重启服务器。";
            }
            if (cause instanceof SQLException sql) {
                // SQLite extended result codes retain the primary result in the low byte.
                switch (sql.getErrorCode() & 0xff) {
                    case 5, 6: return "检查其他占用同一 SQLite 的进程并释放写锁；修复后由权限等级 3 的管理员申请 recheck-storage 或正常停服重启核验，比赛继续隔离。";
                    case 8: return "检查数据库及 WAL/SHM 所在目录的写权限和只读挂载；修复后由权限等级 3 的管理员申请 recheck-storage 或正常停服重启核验，比赛继续隔离。";
                    case 13: return "扩容或移走经确认可迁移的其他资料；不要删除数据库、WAL、世界或录像；修复后申请 recheck-storage 或正常停服重启核验。";
                    case 10, 11, 26: return "保留数据库及 WAL/SHM 和世界清单，检查存储介质；在副本核验完整性，禁止删除原库重新开局。";
                    default: break;
                }
            }
        }
        return "保留原始文件并检查完整错误；世界准备失败可申请 retry-world，FAILED 会话修复存储后可申请 recheck-storage，档案故障需单独修复。";
    }
}
