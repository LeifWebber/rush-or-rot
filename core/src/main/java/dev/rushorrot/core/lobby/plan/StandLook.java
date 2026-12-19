package dev.rushorrot.core.lobby.plan;

import java.util.Arrays;
import java.util.Optional;

/** How a person stand turns toward the people watching it (design 自定义假人 2.2). */
public enum StandLook {
    /** Keeps the stand's own facing. */
    STILL("still", "不转"),
    /** Turns its head only, within the angle before a vanilla client drags the body along. */
    HEAD("head", "只转头"),
    /** Head first, the body following, all the way round ({@code StatueTurn}). */
    BODY("body", "头和身子都转");

    /** Stable: written into packs and marker data. */
    public final String id;
    /** What the workshop calls it. */
    public final String displayName;

    StandLook(String id, String displayName) { this.id = id; this.displayName = displayName; }

    public static Optional<StandLook> byId(String id) {
        return Arrays.stream(values()).filter(l -> l.id.equals(id)).findFirst();
    }
}
