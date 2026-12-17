package dev.rushorrot.core.record;

import java.util.Objects;

/** How players read a mod version the records keep whole. */
public final class ModVersions {
    private ModVersions() {}

    /**
     * {@code version} without its semantic-versioning build metadata (everything from the first {@code +}):
     * {@code 0.1.0-alpha} of {@code 0.1.0-alpha+mc26.3}. The records keep the whole.
     */
    public static String release(String version) {
        Objects.requireNonNull(version, "version");
        int build = version.indexOf('+');
        return build < 0 ? version : version.substring(0, build);
    }
}
