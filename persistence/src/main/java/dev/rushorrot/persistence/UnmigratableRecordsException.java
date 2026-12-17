package dev.rushorrot.persistence;

import java.sql.SQLException;

/**
 * The records of an older schema this build would migrate hold something it cannot convert: a history written in a round
 * snapshot format this build no longer reads. The database is whole, but its records cannot be carried forward, so the
 * whole file has to be set aside. The migration rolled back and left the file as it was.
 */
public final class UnmigratableRecordsException extends SQLException {
    private final int storedVersion;

    public UnmigratableRecordsException(int storedVersion, String detail, Throwable cause) {
        super("比赛战绩无法从 schema " + storedVersion + " 迁移：" + detail, cause);
        this.storedVersion = storedVersion;
    }

    public int storedVersion() { return storedVersion; }
}
