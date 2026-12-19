package dev.rushorrot.core.lobby.plan;

import java.util.Arrays;
import java.util.Optional;

/**
 * How a person stand holds itself (design 自定义假人 2.3): vanilla's {@code Mannequin.VALID_POSES}. Only the
 * {@link #upright} ones turn to look at anybody.
 */
public enum StandPose {
    STANDING("standing", "站立", true),
    CROUCHING("crouching", "潜行", true),
    SWIMMING("swimming", "趴下", false),
    /** Vanilla's {@code FALL_FLYING}. */
    GLIDING("gliding", "滑翔", false),
    SLEEPING("sleeping", "躺下", false);

    /** Stable: written into packs and marker data. */
    public final String id;
    /** What the workshop calls it. */
    public final String displayName;
    private final boolean upright;

    StandPose(String id, String displayName, boolean upright) {
        this.id = id; this.displayName = displayName; this.upright = upright;
    }

    /** Whether a stand in this pose can turn to look at people; lying, swimming and gliding ones keep their facing. */
    public boolean upright() { return upright; }

    public static Optional<StandPose> byId(String id) {
        return Arrays.stream(values()).filter(p -> p.id.equals(id)).findFirst();
    }
}
