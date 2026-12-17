package dev.rushorrot.monster;

import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.round.ParticipantRole;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import org.jspecify.annotations.Nullable;

/**
 * The monster side fights as on hard, whatever difficulty the round's world runs on. A server's difficulty decides how
 * harsh the wild is; it never decides how strong a monster player is, nor its companions, nor anything they loose.
 *
 * <p>Vanilla reads a level's difficulty in one place ({@code LevelAccessor.getDifficulty}, which
 * {@code ServerLevel.getCurrentDifficultyAt} asks too), and that answer passes through {@link #seen}. Whose reading it
 * is gets decided where an entity acts or is acted on, each time anew, so a companion's blow on a wild zombie leaves
 * that zombie's own reinforcements to the world's difficulty:
 * <ul>
 * <li>an entity's own tick: its goals, its shots, its conversions ({@link #as});</li>
 * <li>a zombie or a player being hurt: the zombie's reinforcements, and a player's damage scaled by difficulty when
 * the player is a monster or the hit comes from the monster side ({@link #hurting});</li>
 * <li>a blow landing on the monster side, for what vanilla leaves behind by difficulty after the damage: poison, hunger,
 * fire, withering ({@link #striking});</li>
 * <li>code of ours that spawns for the monster side ({@link #finalizeSpawn}) or makes a native model act, which never
 * ticks in the world ({@link #pin});</li>
 * <li>a skeleton working out its rest between shots, which it does off its tick whenever it is loaded or its
 * equipment changes, and keeps until the next time ({@code MonsterDifficultySkeletonMixin}, {@link #settle}).</li>
 * </ul>
 * What code of ours decides by itself never asks the difficulty at all: a zombie player knocks on a door and a skeleton
 * player rests between shots as their kind does on hard.
 */
public final class MonsterDifficulty {
    /** The difficulty every value of the monster side was balanced on. */
    public static final Difficulty PINNED = Difficulty.HARD;

    public interface Scope extends AutoCloseable { @Override void close(); }

    private static final Scope UNCHANGED = () -> {};
    /** On a projectile the monster side loosed; an entity tag, so it is saved with the projectile. */
    private static final String LOOSED = "ror.monster-side-shot";
    /** Per thread: world generation reads difficulties off the server thread and must never see a pin. */
    private static final ThreadLocal<Boolean> PINNING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private MonsterDifficulty() {}

    /**
     * A level's difficulty as whoever is acting right now reads it. Peaceful stays peaceful: the camp and the drafts
     * hold no fight, and a monster waiting there heals as vanilla heals on peaceful.
     */
    public static Difficulty seen(Difficulty actual) {
        return PINNING.get() && actual != Difficulty.PEACEFUL ? PINNED : actual;
    }

    /** Around code of ours acting for the monster side. */
    public static Scope pin() { return reading(true); }

    /** Around {@code entity} acting by itself: pinned for the monster side, the world's own difficulty for anyone else. */
    public static Scope as(Entity entity) { return reading(side(entity)); }

    /**
     * Around {@code victim} taking a hit. A monster-side victim reads its own side's difficulty; a human reads it too
     * when the hit is the monster side's, so the damage vanilla scales by difficulty is a monster's own strength.
     */
    public static Scope hurting(LivingEntity victim, ServerLevel level, DamageSource source) {
        return reading(side(victim) || victim instanceof Player && dealt(level, source));
    }

    /**
     * Around a blow landing on {@code target}. Whoever strikes reads for itself already; a monster-side target reads
     * its own side's difficulty for what the blow leaves on it, and anyone else leaves the reading as it is.
     */
    public static Scope striking(@Nullable Entity target) { return side(target) ? pin() : UNCHANGED; }

    /**
     * Whether {@code entity} belongs to the monster side: a monster player, its native model, a companion (hatched or
     * descended from one), a creature a soulcatcher let out, something a monster's sortie stamped or set off (an
     * arrow, lit TNT), or a projectile one of them loosed.
     */
    public static boolean side(@Nullable Entity entity) {
        return entity != null && (member(entity) || entity.entityTags().contains(LOOSED));
    }

    private static boolean member(@Nullable Entity entity) {
        return entity != null && (MonsterRoles.isMonster(entity) || MonsterRoles.isNativeBody(entity)
                || MonsterRoles.summonOwner(entity) != null || MonsterSoulcatcher.released(entity)
                || MonsterCombatRuntime.source(entity).isPresent());
    }

    /**
     * A projectile keeps the side of whoever loosed it. Its owner resolves only while that owner is in the world, and
     * a skull in flight must not change sides because its wither died or was caught again. Called on every native
     * owner change, so a deflected shot takes the deflector's side.
     */
    public static void loosed(Projectile projectile, @Nullable Entity owner) {
        if (side(owner)) projectile.entityTags().add(LOOSED);
        else projectile.entityTags().remove(LOOSED);
    }

    /**
     * Has {@code mob} work out again what its kind fixes from the difficulty off its tick, now that it joined or left
     * the monster side: a skeleton's rest between shots (AbstractSkeleton.reassessWeaponGoal).
     */
    public static void settle(Mob mob) {
        if (mob instanceof AbstractSkeleton skeleton) skeleton.reassessWeaponGoal();
    }

    /** Whether the monster side dealt {@code source}: by the entities it names, or by the origin the round resolves for it. */
    private static boolean dealt(ServerLevel level, DamageSource source) {
        return side(source.getEntity()) || side(source.getDirectEntity())
                || CombatRuntime.damageOrigin(level, source)
                        .filter(origin -> origin.actor().identity() == ParticipantRole.MONSTER_DEPLOYED).isPresent();
    }

    /**
     * Finalizes a creature of the monster side as a native spawn at its position would be on hard: its equipment, its
     * enchantments and its attributes are rolled against the local difficulty hard gives there, which is returned for
     * what the caller rolls on top.
     */
    public static DifficultyInstance finalizeSpawn(Mob mob, ServerLevel level, EntitySpawnReason reason, @Nullable SpawnGroupData data) {
        try (var ignored = pin()) {
            var difficulty = level.getCurrentDifficultyAt(mob.blockPosition());
            mob.finalizeSpawn(level, difficulty, reason, data);
            return difficulty;
        }
    }

    private static Scope reading(boolean pinned) {
        boolean before = PINNING.get();
        if (before == pinned) return UNCHANGED;
        PINNING.set(pinned);
        return () -> PINNING.set(before);
    }
}
