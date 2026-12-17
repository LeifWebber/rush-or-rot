package dev.rushorrot.persistence;

import java.util.Objects;

/**
 * What {@link SqliteRoundStore#probe} found of an existing round database, read without changing it.
 *
 * @param records        what this build makes of the records (settled rounds, seasons, audits and the rest)
 * @param storedVersion  the records version the database was written at ({@code PRAGMA user_version}); 0 for a blank one
 * @param liveCompatible whether this build reads the round in play: its live tables are at {@link SqliteRoundStore#LIVE_VERSION}
 *                       and the latest round snapshot decodes. Always false when the records are to be discarded, as the
 *                       live tables go with them.
 */
public record StoreProbe(Records records, int storedVersion, boolean liveCompatible) {
    /** The records' standing in this build. */
    public enum Records {
        /** This build's version, or a blank database it creates its schema in. */
        CURRENT,
        /** An older version this build migrates when it opens the database for writing. */
        MIGRATABLE,
        /** A newer build's: this build cannot read it and the whole file has to be set aside (or that build run). */
        NEWER,
        /** A version older than any this build migrates: the whole file has to be set aside. */
        OBSOLETE,
        /** A version this build migrates, holding histories it cannot convert ({@link UnmigratableRecordsException}). */
        UNMIGRATABLE
    }

    public StoreProbe {
        Objects.requireNonNull(records);
        if (records != Records.CURRENT && records != Records.MIGRATABLE && liveCompatible) throw new IllegalArgumentException("Discarded records take the live tables with them");
    }

    /** The records stay: as they are, or migrated as the store opens. */
    public boolean keepsRecords() { return records == Records.CURRENT || records == Records.MIGRATABLE; }

    /** The whole file has to be set aside: this build cannot keep its records. */
    public boolean discardsRecords() { return !keepsRecords(); }

    /** The store opens the database and resumes its round in play. */
    public boolean opens() { return keepsRecords() && liveCompatible; }

    /** The records stay, but the round in play is lost: {@link SqliteRoundStore#resetLive} before opening. */
    public boolean needsLiveReset() { return keepsRecords() && !liveCompatible; }
}
