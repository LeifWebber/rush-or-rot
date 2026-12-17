package dev.rushorrot.persistence;

import java.sql.SQLException;

/**
 * The live round tables (snapshots, events, operations, evidence and terminals) were written at another live version
 * than this build's {@link SqliteRoundStore#LIVE_VERSION}, while the records are this build's. Only the round in play is
 * lost to this: {@link SqliteRoundStore#resetLive} rebuilds the live tables and keeps every record.
 */
public final class IncompatibleLiveDataException extends SQLException {
    private final int storedVersion;
    private final int supportedVersion;

    public IncompatibleLiveDataException(int storedVersion, int supportedVersion) {
        super("轮次数据库的进行中数据为第 " + storedVersion + " 版，当前版本只能打开第 " + supportedVersion + " 版");
        if (storedVersion == supportedVersion) throw new IllegalArgumentException("A matching live version is not incompatible");
        this.storedVersion = storedVersion;
        this.supportedVersion = supportedVersion;
    }

    public int storedVersion() { return storedVersion; }

    public int supportedVersion() { return supportedVersion; }
}
