package dev.rushorrot.combat;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.ProtectionRuntime;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;

/** One admission policy shared by damage, native pre-impact side effects and explosion impulses. */
public final class MonsterCombatRuntime {
    public interface Access {
        Optional<RoundSnapshot> snapshot();
        boolean competitionLocked();
        boolean formalLevel(ServerLevel level);
    }
    public interface Scope extends AutoCloseable { @Override void close(); }
    /** A bound round as one query sees it: the access that answers for it and the snapshot read from it. */
    private record Bound(Access access, RoundSnapshot round) {}
    /** The server's own round, as {@link #configure} binds it. */
    private static final Map<MinecraftServer, Access> BINDINGS = new IdentityHashMap<>();
    /** Further rounds {@link #bind}s hold beside the server's own, newest first. */
    private static final Map<MinecraftServer, Deque<Access>> BESIDE = new IdentityHashMap<>();
    private static final ThreadLocal<Deque<Entity>> SOURCES = ThreadLocal.withInitial(ArrayDeque::new);
    private MonsterCombatRuntime() {}

    public static void configure(MinecraftServer server, Access access) { BINDINGS.put(server, Objects.requireNonNull(access)); }
    public static void unconfigure(MinecraftServer server) { BINDINGS.remove(server); }
    /**
     * Binds a further round beside the server's own until the scope closes. Every query is asked of the round it
     * concerns (the one listing the acting player, or the one a frozen source was stamped in), never of "the" round,
     * so isolated rounds held side by side, such as GameTests running together on one server, cannot see or replace
     * each other. A server's own round is always bound with {@link #configure}; this is for isolated fixtures.
     */
    public static Scope bind(MinecraftServer server, Access access) {
        Objects.requireNonNull(access);
        BESIDE.computeIfAbsent(server, ignored -> new ArrayDeque<>()).push(access);
        return () -> {
            var beside = BESIDE.get(server);
            if (beside == null || !beside.removeFirstOccurrence(access)) return;
            if (beside.isEmpty()) BESIDE.remove(server);
        };
    }
    /** Bound rounds, the ones held beside the server's own first. */
    private static List<Bound> rounds(MinecraftServer server) {
        var bound = new ArrayList<Bound>();
        var beside = BESIDE.get(server);
        if (beside != null) for (var access : beside) access.snapshot().ifPresent(round -> bound.add(new Bound(access, round)));
        var own = BINDINGS.get(server);
        if (own != null) own.snapshot().ifPresent(round -> bound.add(new Bound(own, round)));
        return bound;
    }
    /** The bound round {@code roundId}. */
    private static Optional<Bound> round(MinecraftServer server, UUID roundId) {
        return rounds(server).stream().filter(bound -> bound.round().roundId().equals(roundId)).findFirst();
    }
    /** The bound round that lists {@code playerId}. */
    private static Optional<Bound> roundOf(MinecraftServer server, UUID playerId) {
        return rounds(server).stream().filter(bound -> bound.round().participants().containsKey(playerId)).findFirst();
    }

    public static Optional<FrozenMonsterSource> source(Entity entity) {
        var stamped = entity instanceof MonsterSourceHolder holder ? holder.ror$monsterSource()
                : Optional.<FrozenMonsterSource>empty();
        if (stamped.isPresent()) return stamped;
        // Existing combat entity provenance remains authoritative after upgrades. A historical hostile
        // arrow must not regain permission merely because the monster-specific field did not yet exist.
        return CombatRuntime.originOf(entity)
                .filter(origin -> origin.actor().identity() == ParticipantRole.MONSTER_DEPLOYED)
                .map(origin -> new FrozenMonsterSource(origin.roundId(), origin.actor().playerId(),
                        (int)Math.min(Integer.MAX_VALUE, origin.actor().lifeSequence()),
                        (int)Math.min(Integer.MAX_VALUE, origin.actor().deploymentSequence()), true));
    }
    /** {@code playerId} as the bound round records it now, if that round is still {@code roundId}. */
    public static Optional<dev.rushorrot.core.round.Participant> participant(net.minecraft.server.MinecraftServer server, UUID roundId, UUID playerId) {
        return round(server, roundId).map(bound -> bound.round().participants().get(playerId));
    }
    /** Called on the native model, each child and each arrow before it enters the world. */
    public static void stampSource(Entity entity, ServerPlayer owner) {
        if (!(entity instanceof MonsterSourceHolder holder)) return;
        var round = roundOf(owner.level().getServer(), owner.getUUID()).map(Bound::round).orElse(null);
        var actor = round == null ? null : round.participants().get(owner.getUUID());
        if (actor == null || !actor.role().isMonster()) return; // Isolated development fixtures retain their own scope.
        // A celebration body may still fight, but never seals a combat origin: nothing it does is attributed.
        boolean celebrating = actor.role() == ParticipantRole.MONSTER_DEPLOYED && owner.isAlive()
                && dev.rushorrot.celebration.CelebrationRuntime.arena(owner);
        var origin = formalOrigin(entity, owner, entity instanceof AbstractArrow ? AttackKind.ARROW
                : entity instanceof net.minecraft.world.entity.monster.Creeper ? AttackKind.CREEPER
                : dev.rushorrot.monster.MonsterRoles.summonOwner(entity) != null ? AttackKind.SUMMON : AttackKind.MELEE);
        holder.ror$stampMonsterSource(new FrozenMonsterSource(round.roundId(), owner.getUUID(),
                actor.lifeSequence(), actor.monsterDeploymentSequence(), origin.isPresent() || celebrating));
        if (origin.isPresent() && entity instanceof CombatOriginHolder combat && !combat.ror$combatOriginSealed()) {
            combat.ror$sealCombatOrigin(origin);
        }
    }

    /**
     * The owner's formal identity right now, as the origin of {@code entity}: present only while the owner is a
     * deployed, online, living monster of a live round (running or rescuing, the phases its body acts in:
     * {@code MonsterRoundRuntime.canAct}) on a formal level, outside protection. It is stamped on whatever the body brings
     * into the world and never judged again, so a companion hatched or a model rebound in a rescue must not be stamped
     * out of the race for good: whether a hit lands is judged again at the hit ({@link #rejectMonster}).
     */
    public static Optional<CombatOrigin> formalOrigin(Entity entity, ServerPlayer owner, AttackKind kind) {
        var bound = roundOf(owner.level().getServer(), owner.getUUID()).orElse(null);
        if (bound == null) return Optional.empty();
        var access = bound.access(); var round = bound.round();
        var actor = round.participants().get(owner.getUUID());
        if (actor == null || actor.role() != ParticipantRole.MONSTER_DEPLOYED || actor.monsterDeploymentSequence() <= 0
                || !actor.online() || !owner.isAlive()
                || !live(round) || access.competitionLocked() || !access.formalLevel(owner.level())
                || PlayerProfiles.isLocked(owner) || ProtectionRuntime.protectedEntity(owner)) return Optional.empty();
        return Optional.of(new CombatOrigin(round.roundId(), UUID.randomUUID(),
                new CombatActor(owner.getUUID(), actor.role(), actor.lifeSequence(), actor.monsterDeploymentSequence()),
                kind, Optional.of(entity.getUUID()), List.of()));
    }
    /** The phases a deployed monster fights in; an expired rescue is excluded by {@code competitionLocked}. */
    private static boolean live(RoundSnapshot round) {
        return round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE;
    }
    public static Scope action(Entity entity) {
        SOURCES.get().push(entity);
        return () -> { var stack = SOURCES.get(); if (stack.pop() != entity) throw new IllegalStateException("Monster scopes closed out of order");
            if (stack.isEmpty()) SOURCES.remove(); };
    }
    private static Entity current() { return SOURCES.get().peek(); }
    /** The entity whose native action is running right now (a cloud handing out its effects), or null. */
    public static Entity acting() { return current(); }
    private static boolean capturedHuman(Entity entity) {
        return CombatRuntime.originOf(entity).filter(origin -> origin.actor().identity().isActiveHuman()).isPresent();
    }
    public static boolean rejectCurrent(Entity target) { return reject(current(), target); }
    public static boolean rejectDamage(Entity target, DamageSource source) {
        if (target.level() instanceof ServerLevel level && CombatRuntime.participationRevoked(level, CombatRuntime.damageOrigin(level, source))) return true;
        if (dev.rushorrot.pact.DuskPactRuntime.rejectDamage(target, source)) return true;
        boolean area = source.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION) || splash(source.getDirectEntity());
        // A launched arrow's frozen identity wins over a mutable native owner reference.
        if (source(source.getDirectEntity()).isPresent()) return reject(source.getDirectEntity(), target, area);
        if (capturedHuman(source.getDirectEntity())) return false;
        if (source.getEntity() != null) return reject(source.getEntity(), target, area);
        return rejectCurrent(target);
    }
    private static boolean splash(Entity direct) {
        return direct instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion
                || direct instanceof net.minecraft.world.entity.AreaEffectCloud;
    }
    /** A native explosion's knockback and damage share this gate; a companion's blast reaches its own side natively. */
    public static boolean rejectExplosion(Entity source, Entity target) { return reject(source, target, true); }
    public static boolean rejectEffect(Entity source, Entity target, net.minecraft.world.effect.MobEffectInstance effect) {
        var action = current();
        if (!effect.getEffect().value().isBeneficial()
                && dev.rushorrot.pact.DuskPactRuntime.reject(action != null ? action : source, target)) return true;
        if ((action instanceof AbstractArrow || action instanceof net.minecraft.world.entity.AreaEffectCloud)
                && (source(action).isPresent() || capturedHuman(action))) {
            return rejectMonster(action, target, false);
        }
        // A companion's effects arrive by splash or cloud, which natively touch everyone around.
        var actor = source != null ? source : action;
        return rejectMonster(actor, target, dev.rushorrot.monster.MonsterRoles.summonOwner(actor) != null);
    }
    /** Ordinary native Player.attack must never bypass the monster model's range, cooldown and attributes. */
    public static boolean formalMonsterPlayer(Entity entity) {
        if (!(entity instanceof ServerPlayer player)) return false;
        return roundOf(player.level().getServer(), player.getUUID()).map(bound -> bound.round().participants().get(player.getUUID()))
                .filter(p -> p.role().isMonster()).isPresent();
    }
    public static boolean reject(Entity entity, Entity target) { return reject(entity, target, false); }
    /**
     * {@code area}: an explosion, splash or cloud. A companion never aims at its owner or allies, but
     * like any native blast it still hurts its owner and the owner's other companions.
     */
    private static boolean reject(Entity entity, Entity target, boolean area) {
        return dev.rushorrot.pact.DuskPactRuntime.reject(entity, target) || rejectMonster(entity, target, area);
    }
    private static boolean ownSide(Entity companion, Entity target) {
        var owner = dev.rushorrot.monster.MonsterRoles.summonOwner(companion);
        return owner != null && target != null && (owner.equals(target.getUUID()) || owner.equals(dev.rushorrot.monster.MonsterRoles.summonOwner(target)));
    }
    private static boolean rejectMonster(Entity entity, Entity target, boolean area) {
        if (target.level() instanceof ServerLevel arena && dev.rushorrot.celebration.CelebrationRuntime.arena(arena)) {
            return rejectCelebrationMonster(entity, target, arena);
        }
        if (target.level() instanceof ServerLevel level && (CombatRuntime.participationRevoked(level, CombatRuntime.originOf(entity))
                || entity instanceof ServerPlayer player && dev.rushorrot.participation.ParticipationControl.disabled(level.getServer(), player.getUUID()))) return true;
        if (area && ownSide(entity, target)) return false;
        var frozen = source(entity).orElse(null);
        if (frozen != null && target.level() instanceof ServerLevel level
                && dev.rushorrot.participation.ParticipationControl.disabled(level.getServer(), frozen.ownerId())) return true;
        if (dev.rushorrot.monster.MonsterRoles.summonOwner(entity) != null
                && !dev.rushorrot.monster.MonsterCompanions.allowedTarget(entity, target)) return true;
        if (frozen == null) return formalMonsterPlayer(entity); // Only the stamped native model may attack.
        if (!(target.level() instanceof ServerLevel level) || entity.level() != level) return true;
        var bound = round(level.getServer(), frozen.roundId()).orElse(null);
        if (!frozen.admitted() || bound == null) return true;
        var access = bound.access(); var round = bound.round();
        if (!live(round) || access.competitionLocked() || !access.formalLevel(level)) return true;
        if (target instanceof net.minecraft.world.entity.Mob mob) {
            return mob instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon
                    || dev.rushorrot.monster.MonsterRoles.isNativeBody(mob)
                    || frozen.ownerId().equals(mob.getUUID()) || !mob.isAlive() || mob.isRemoved() || mob.isInvulnerable()
                    || ProtectionRuntime.protectedEntity(mob) || ProtectionRuntime.protectedEntity(entity);
        }
        if (!(target instanceof ServerPlayer player) || !player.isAlive() || player.isRemoved() || player.isSpectator()
                || level.getServer().getPlayerList().getPlayer(player.getUUID()) != player
                || player.getAbilities().invulnerable || PlayerProfiles.isLocked(player)
                || frozen.ownerId().equals(player.getUUID()) || ProtectionRuntime.protectedEntity(target)
                || ProtectionRuntime.protectedEntity(entity)) return true;
        return Optional.ofNullable(round.participants().get(player.getUUID()))
                .filter(p -> p.online() && (p.role() == ParticipantRole.HUMAN_ACTIVE || p.role() == ParticipantRole.MONSTER_DEPLOYED)).isEmpty();
    }
    /** Celebration End: identity and phase filters are lifted; only the native-model and self-harm boundaries remain. */
    private static boolean rejectCelebrationMonster(Entity entity, Entity target, ServerLevel level) {
        if (dev.rushorrot.monster.MonsterRoles.summonOwner(entity) != null
                && !dev.rushorrot.monster.MonsterCompanions.allowedTarget(entity, target)) return true;
        var frozen = source(entity).orElse(null);
        if (frozen == null) return formalMonsterPlayer(entity);
        if (entity.level() != level || !frozen.admitted()) return true;
        if (target instanceof net.minecraft.world.entity.Mob mob) {
            return mob instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon
                    || dev.rushorrot.monster.MonsterRoles.isNativeBody(mob)
                    || frozen.ownerId().equals(mob.getUUID()) || !mob.isAlive() || mob.isRemoved() || mob.isInvulnerable();
        }
        return !(target instanceof ServerPlayer player) || !player.isAlive() || player.isRemoved() || player.isSpectator()
                || player.getAbilities().invulnerable || frozen.ownerId().equals(player.getUUID());
    }
}
