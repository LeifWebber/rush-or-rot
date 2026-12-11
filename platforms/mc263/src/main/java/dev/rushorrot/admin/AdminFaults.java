package dev.rushorrot.admin;

import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.round.RoundSession;
import java.util.Optional;

/**
 * What is wrong with the competition right now, told the way the operator panel shows it (docs/plan/管理面板二期.md 2):
 * a plain headline, the raw cause for whoever has to repair it, and which repairs apply. A pure function of the
 * session's state, so a test can classify every case.
 */
public final class AdminFaults {
    private AdminFaults() {}

    public enum Kind {
        /** A checkpoint is being restored; players are held until it is back. */
        RESTORING(false),
        /** The database is being checked again; nothing to do but wait. */
        CHECKING(false),
        /** State changes stopped after a storage, world or profile failure; everyone is in camp. */
        FROZEN(true),
        /** The server stopped abnormally and the round could not resume by itself. */
        QUARANTINED(true),
        /** This round's worlds could not be prepared. */
        WORLD(true);

        private final boolean needsOperator;
        Kind(boolean needsOperator) { this.needsOperator = needsOperator; }
        /** An operator has to decide something; worth telling the operators online. */
        public boolean needsOperator() { return needsOperator; }
    }

    /** @param detail the raw cause, shown small; empty when there is nothing more to say */
    public record Fault(Kind kind, String headline, String detail) {
        /** A checkpoint can be offered and the round can be given up: the two answers to a stopped round. */
        public boolean recoverable() { return kind == Kind.FROZEN || kind == Kind.QUARANTINED; }
        /** The database can be checked again on its own, without deciding the round yet. */
        public boolean recheckable() { return kind == Kind.FROZEN; }
        /** The world preparation can be tried again. */
        public boolean retryableWorld() { return kind == Kind.WORLD; }
    }

    /**
     * @param round        the committed round, null before any is loaded
     * @param startupNote  the session's startup recovery note, empty when none
     * @param worldFailure why this round's worlds could not be prepared, if they could not
     * @param restoring    a checkpoint restore is under way
     */
    public static Optional<Fault> of(RoundSession.State state, String problem, RoundSnapshot round, String startupNote,
            Optional<String> worldFailure, boolean restoring) {
        if (restoring) return Optional.of(new Fault(Kind.RESTORING, "正在恢复存档，完成后所有人会自动回到对局，请稍候。", ""));
        if (state == RoundSession.State.RECHECKING) {
            return Optional.of(new Fault(Kind.CHECKING, "正在重新核验比赛数据，请稍候。", ""));
        }
        if (state == RoundSession.State.FAILED) {
            return Optional.of(new Fault(Kind.FROZEN, dev.rushorrot.RushOrRotProperties.recoveryAutoVoid()
                    ? "比赛已冻结：服务器在保存比赛数据或处理世界、玩家档案时出错，所有人已回到营地。服务器会自动核验存储并作废这一轮，核验不通过时每 15 秒重试。"
                    : "比赛已冻结：服务器在保存比赛数据或处理世界、玩家档案时出错，所有人已回到营地。", problem));
        }
        if (state == RoundSession.State.OPEN && round != null && round.phase() == RoundPhase.RECOVERY_REQUIRED) {
            return Optional.of(new Fault(Kind.QUARANTINED,
                    dev.rushorrot.RushOrRotProperties.recoveryAutoVoid()
                            ? "服务器上次没有正常关闭，这一轮没法自动接着打，正在自动作废并准备下一轮。"
                            : "比赛已暂停：服务器上次没有正常关闭，这一轮没法自动接着打，所有人留在营地。",
                    startupNote.isBlank() ? problem : startupNote));
        }
        if (worldFailure.isPresent()) {
            return Optional.of(new Fault(Kind.WORLD, "这一轮的世界没有准备好，玩家暂时无法开局。", worldFailure.get()));
        }
        return Optional.empty();
    }

    /** The fault of {@code session} now, read from the live server. */
    static Optional<Fault> of(RoundSession session, Optional<String> worldFailure, boolean restoring) {
        return of(session.state(), session.problem(), session.snapshot().orElse(null), session.startupRecoveryMessage(),
                worldFailure, restoring);
    }
}
