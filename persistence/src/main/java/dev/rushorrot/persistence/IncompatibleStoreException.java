package dev.rushorrot.persistence;

import java.sql.SQLException;

/**
 * The round database's records were written at a version this build does not open: one older than any it migrates
 * ({@link SqliteRoundStore#OLDEST_MIGRATABLE_VERSION}), or a newer one. It is a version mismatch, not damage; the store
 * refuses before changing the database's content. What the owner should do about it is the platform's to say.
 */
public final class IncompatibleStoreException extends SQLException {
    private final int storedVersion;
    private final int supportedVersion;

    public IncompatibleStoreException(int storedVersion, int supportedVersion) {
        super("轮次数据库的存储格式为 schema " + storedVersion + "，当前版本只能打开 schema " + supportedVersion);
        if (storedVersion == supportedVersion) throw new IllegalArgumentException("A matching schema is not incompatible");
        this.storedVersion = storedVersion;
        this.supportedVersion = supportedVersion;
    }

    public int storedVersion() { return storedVersion; }

    public int supportedVersion() { return supportedVersion; }

    /** Whether a newer build wrote the database: the fix is that build, not a reset. */
    public boolean newer() { return storedVersion > supportedVersion; }
}
