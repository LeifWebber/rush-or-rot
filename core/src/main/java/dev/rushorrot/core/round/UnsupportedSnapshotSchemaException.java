package dev.rushorrot.core.round;

/**
 * A snapshot written under another {@link RoundSnapshotCodec} schema: whole and readable by the build that wrote it, never
 * by this one. Kept apart from damage so that a start-up can tell an old save from a broken one.
 */
public final class UnsupportedSnapshotSchemaException extends IllegalArgumentException {
    private final int stored;
    private final int supported;

    UnsupportedSnapshotSchemaException(int stored, int supported) {
        super("Unsupported snapshot schema " + stored + "; this build reads only " + supported);
        this.stored = stored;
        this.supported = supported;
    }

    public int stored() { return stored; }

    public int supported() { return supported; }
}
