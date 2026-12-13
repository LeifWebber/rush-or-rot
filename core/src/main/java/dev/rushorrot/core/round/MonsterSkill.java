package dev.rushorrot.core.round;

/** Stable persisted skill IDs. */
public enum MonsterSkill {
    // The quiver keeps the stable ID of the triple volley it replaced (docs/plan/骷髅专武.md §5.1).
    SKELETON_QUIVER("skeleton.burst", MonsterRole.SKELETON);

    /** How long a quiver window lasts at most, in milliseconds. */
    public static final long QUIVER_WINDOW_MILLIS = BowProfile.QUIVER_TICKS * 1000L / BowProfile.TICKS_PER_SECOND;

    private final String id;
    private final MonsterRole role;

    MonsterSkill(String id, MonsterRole role) {
        this.id = id; this.role = role;
    }

    public String id() { return id; }
    public MonsterRole role() { return role; }

    /**
     * The cooldown one use reserves, counted from the use. A skeleton's quiver rests by its sortie's tier
     * (docs/plan/悬赏分档与追猎强度.md §5.3) once its window is over (docs/plan/骷髅专武.md §5.1): the window and the
     * rest are reserved together when the quiver opens, so the window's end needs no event of its own and a restart
     * reads the same deadline; a window emptied early does not start the rest early. {@code sortieTier} is a sortie's
     * tier, 1–5: every deployed monster has a quarry and so a tier.
     */
    public long cooldownMillis(int sortieTier) {
        return HuntPressure.quiverCooldownMillis(sortieTier) + QUIVER_WINDOW_MILLIS;
    }

    public static MonsterSkill fromId(String id) {
        for (var skill : values()) if (skill.id.equals(id)) return skill;
        throw new IllegalArgumentException("Unknown monster skill ID: " + id);
    }
}
