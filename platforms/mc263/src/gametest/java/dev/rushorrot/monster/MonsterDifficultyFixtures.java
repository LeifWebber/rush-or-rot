package dev.rushorrot.monster;

import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestParticipants;
import dev.rushorrot.gametest.mixin.RangedBowAttackGoalAccessor;
import dev.rushorrot.gametest.mixin.SkeletonBowGoalAccessor;
import dev.rushorrot.monster.mixin.MonsterLivingAccessor;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * What the {@link MonsterDifficulty} tests share: switching the server's difficulty within one callback
 * ({@link #across}), reading what a blow asked its victim to take before armour ({@link #taken}), and readying the
 * bodies involved.
 *
 * <p>The difficulty is the server's, shared by every test of a batch. A test switches it only inside one callback and
 * puts it back before that callback returns, so no other test ever runs while it differs (TestEnvironments).
 */
final class MonsterDifficultyFixtures {
    static final List<Difficulty> EVERY = List.of(Difficulty.EASY, Difficulty.NORMAL, Difficulty.HARD);

    /**
     * Damage each watched victim was asked to take, after {@code Player.hurtServer} scaled it by difficulty and before
     * armour: Fabric's {@code ALLOW_DAMAGE} fires inside {@code LivingEntity.hurtServer}, and listeners registered after
     * the mod's only hear damage the mod let through.
     */
    static final Map<LivingEntity, Float> TAKEN = new IdentityHashMap<>();
    static {
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (TAKEN.containsKey(entity)) TAKEN.put(entity, amount);
            return true;
        });
    }

    /** Easy {@code min(d / 2 + 1, d)}, normal {@code d}, hard {@code d × 1.5} (Player.hurtServer). */
    static float scaled(double damage, Difficulty difficulty) {
        return switch (difficulty) {
            case PEACEFUL -> 0;
            case EASY -> (float) Math.min(damage / 2 + 1, damage);
            case NORMAL -> (float) damage;
            case HARD -> (float) (damage * 1.5);
        };
    }

    /**
     * Runs {@code body} on each of {@code modes} as the server's difficulty, all within the calling callback, and puts
     * the server's own back before returning, whatever {@code body} throws.
     */
    static void across(ServerLevel level, List<Difficulty> modes, Consumer<Difficulty> body) {
        var server = level.getServer();
        var before = server.getWorldData().getDifficulty();
        try {
            for (var mode : modes) {
                server.setDifficulty(mode, true);
                body.accept(mode);
            }
        } finally { server.setDifficulty(before, true); }
    }

    /** What {@code blow} asked {@code victim} to take before armour; NaN when nothing reached it. */
    static float taken(LivingEntity victim, Runnable blow) {
        TAKEN.put(victim, Float.NaN);
        try { blow.run(); return TAKEN.get(victim); } finally { TAKEN.remove(victim); }
    }

    /**
     * At full health, unarmoured, without absorption, effects, fire or a hurt window left. The hurt window is
     * {@code damageCooldownTime} (LivingEntity.hurtServer: within it a blow no harder than the last is refused), not
     * {@code Entity.invulnerableTime}.
     */
    static void ready(ServerPlayer victim) {
        victim.stopUsingItem(); victim.removeAllEffects(); victim.clearFire();
        victim.setHealth(victim.getMaxHealth()); victim.setAbsorptionAmount(0);
        victim.setInvulnerableTime(0); victim.damageCooldownTime = 0; victim.setDeltaMovement(Vec3.ZERO);
        if (!MonsterRoles.isMonster(victim)) {
            for (var slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET))
                victim.setItemSlot(slot, ItemStack.EMPTY);
            ((MonsterLivingAccessor) victim).ror$detectEquipmentUpdates();
        }
    }

    /** Facing +Z, level. */
    static void face(ServerPlayer monster) { monster.setYRot(0); monster.setYHeadRot(0); monster.setXRot(0); }

    static void place(ServerPlayer monster, Entity entity, double dx, double dz) {
        entity.teleportTo(monster.getX() + dx, monster.getY(), monster.getZ() + dz);
        entity.setDeltaMovement(Vec3.ZERO);
    }

    /** One adult zombie from {@code owner}'s own egg, two blocks east, with nothing in its hand. */
    static Zombie hatch(GameTestHelper test, ServerPlayer owner) {
        var floor = owner.blockPosition().east(2).below();
        owner.setItemInHand(InteractionHand.MAIN_HAND, MonsterCompanions.egg(owner, false, MonsterForm.ZOMBIE));
        test.assertTrue(MonsterCompanions.useOn(owner, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false)), "The egg hatches");
        var hatched = owner.level().getEntitiesOfClass(Zombie.class, owner.getBoundingBox().inflate(8),
                zombie -> owner.getUUID().equals(MonsterRoles.summonOwner(zombie))).stream().filter(zombie -> !zombie.isBaby()).toList();
        test.assertValueEqual(hatched.size(), 1, "One adult companion");
        var companion = hatched.getFirst();
        companion.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        return companion;
    }

    /**
     * Holds {@code player}'s bow in slot 0 and strips whatever enchantments its spawn gear rolled: a quarter of skeleton
     * sorties draw an enchanted bow ({@code MonsterSpawnEquipment}, as a native skeleton's on hard), and Power adds to
     * the hit ({@code EnchantmentHelper.modifyDamage} in {@code AbstractArrow.onHitEntity}) on top of
     * {@code ceil(speed × base damage)}, which the arrow tests reckon with.
     */
    static void plainBow(ServerPlayer player) {
        player.getInventory().setSelectedSlot(0);
        player.getMainHandItem().set(net.minecraft.core.component.DataComponents.ENCHANTMENTS,
                net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
    }

    static int interval(AbstractSkeleton skeleton) {
        return ((RangedBowAttackGoalAccessor) ((SkeletonBowGoalAccessor) skeleton).ror$bowGoal()).ror$attackIntervalMin();
    }

    /**
     * A formal round with {@code monster} deployed and {@code human} active, as MonsterSkillsGameTest installs one: what
     * a soulcatcher needs to mark a creature it lets out ({@code MonsterCombatRuntime.formalOrigin}).
     */
    static MonsterCombatRuntime.Scope formalRound(ServerLevel level, ServerPlayer monster, ServerPlayer human) {
        var round = UUID.randomUUID();
        var participants = new HashMap<UUID, Participant>();
        for (var player : List.of(monster, human)) {
            participants.put(player.getUUID(), TestParticipants.inRole(player == monster ? ParticipantRole.MONSTER_DEPLOYED : ParticipantRole.HUMAN_ACTIVE,
                    role -> Participant.of(player.getUUID(), player.getGameProfile().name(), d -> {
                        d.role = role; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                        d.monsterDeploymentSequence = 1;
                    })));
        }
        var combat = RuntimeFixtures.monsterCombat(level.getServer(), new MonsterCombatRuntime.Access() {
            public Optional<RoundSnapshot> snapshot() { return Optional.of(new RoundSnapshot(round, 1, 42, 0, RulesConfig.defaults(),
                    RoundPhase.RUNNING, PauseReason.NONE, 0, 0, participants, false, false, null)); }
            public boolean competitionLocked() { return false; }
            public boolean formalLevel(ServerLevel candidate) { return candidate == level; }
        });
        var evidence = RuntimeFixtures.combat(level.getServer(), new CombatRuntime.RoundAccess() {
            public Optional<UUID> roundOf(ServerLevel candidate) { return candidate == level ? Optional.of(round) : Optional.empty(); }
            public Optional<CombatActor> actor(UUID roundId, UUID id) { return Optional.ofNullable(participants.get(id))
                    .map(p -> new CombatActor(p.id(), p.role(), p.lifeSequence(), p.monsterDeploymentSequence())); }
        }, event -> {});
        return () -> { evidence.close(); combat.close(); };
    }

    private MonsterDifficultyFixtures() {}
}
