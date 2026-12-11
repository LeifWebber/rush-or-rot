package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Objects;

/** Stable persisted skill IDs; cooldown values come from this round's immutable rules. */
public enum MonsterSkill {
    // Historical snapshots retain this stable ID and any already recorded deadline.
    ZOMBIE_SUMMON("zombie.summon", MonsterRole.ZOMBIE, "zombie.summonCooldownMillis"),
    // The quiver keeps the stable ID and the rule key of the triple volley it replaced (docs/plan/骷髅专武.md §5.1).
    SKELETON_QUIVER("skeleton.burst", MonsterRole.SKELETON, "skeleton.burstCooldownMillis");

    /** How long a quiver window lasts at most, in milliseconds. */
    public static final long QUIVER_WINDOW_MILLIS = BowProfile.QUIVER_TICKS * 1000L / BowProfile.TICKS_PER_SECOND;

    private final String id;
    private final MonsterRole role;
    private final String cooldownKey;

    MonsterSkill(String id, MonsterRole role, String cooldownKey) {
        this.id = id; this.role = role; this.cooldownKey = cooldownKey;
    }

    public String id() { return id; }
    public MonsterRole role() { return role; }
    public boolean retired() { return this == ZOMBIE_SUMMON; }

    /**
     * The cooldown one use reserves, counted from the use. A skeleton's quiver rests by its sortie's tier
     * (docs/plan/悬赏分档与追猎强度.md §5.3) once its window is over (docs/plan/骷髅专武.md §5.1): the window and the
     * rest are reserved together when the quiver opens, so the window's end needs no event of its own and a restart
     * reads the same deadline; a window emptied early does not start the rest early. Rounds saved with a single
     * configured cooldown, and outings with no tier, keep that value.
     */
    public long cooldownMillis(RulesConfig rules, int sortieTier) {
        Double value = Objects.requireNonNull(rules).combatValues().get(cooldownKey);
        if (this == SKELETON_QUIVER && (sortieTier > 0 || value == null))
            return HuntPressure.quiverCooldownMillis(sortieTier) + QUIVER_WINDOW_MILLIS;
        if (value == null) throw new IllegalStateException("本轮规则缺少技能冷却参数：" + cooldownKey);
        return value.longValue();
    }

    public static MonsterSkill fromId(String id) {
        for (var skill : values()) if (skill.id.equals(id)) return skill;
        throw new IllegalArgumentException("Unknown monster skill ID: " + id);
    }
}
