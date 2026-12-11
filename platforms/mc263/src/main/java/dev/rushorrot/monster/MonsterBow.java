package dev.rushorrot.monster;

import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.MonsterSkill;
import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.monster.mixin.MonsterArrowAccessor;
import dev.rushorrot.monster.mixin.MonsterLivingAccessor;
import dev.rushorrot.monster.mixin.MonsterSkeletonAccessor;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.Vec3;

/**
 * A skeleton player's bow: drawing, releasing, the heavy bow's overdraw, the sneak-release volley and the native shot
 * itself, with a player's bow feel (docs/plan/骷髅专武.md §2, §3, §4.4): a weak release looses a weak arrow, the rest
 * after a shot is the vanilla item cooldown, and the arrow leaves from the player's own eyes carrying its motion. The body it
 * shoots from is the {@link MonsterRoles} role ({@link Body}); this class keeps no per-player state of its own
 * besides the volley's cooldown memory outside a formal round.
 */
public final class MonsterBow {
    /** Volley cooldowns when no formal round records them: celebrations and standalone tooling. */
    private static final Map<UUID, Long> BURST_READY = new HashMap<>();
    /** Purpose of the tipped arrows bought from the witch: real ammunition, unlike the endless plain arrow. */
    static final String SHOP_ARROW = "shop_arrow";
    /**
     * Purpose of the one plain arrow every skeleton-line body carries and never spends ({@link #endlessArrow}): the
     * vanilla client draws a bow at once only with an arrow on it ({@code BowItem.use}), instead of waiting a round trip.
     */
    public static final String ENDLESS_ARROW = "endless_arrow";
    /** Where a sortie puts the endless arrow: the backpack's last slot, behind every arrow it buys. */
    public static final int ENDLESS_ARROW_SLOT = 35;
    private MonsterBow() {}

    /** What the bow needs of a monster role; implemented by the role itself. */
    interface Body {
        MonsterForm form();
        /** The native model the shot is made by. */
        Mob model();
        RulesConfig rules();
        /** A combat rule of this role's round, falling back to the default rules. */
        double value(String key);
        String binding();
        State bow();
    }

    /** The bow's state for one role. */
    static final class State {
        private long nextBurstAt;
        /**
         * The server tick the draw began at, or -1 while the bow is not drawn; the last tick its charge accrued; and the
         * charge sneaking with the held breath added beyond one per tick ({@link BowProfile#charge}).
         */
        private int chargeTick = -1, chargedTo;
        private double sneakCharge;
        private int burstRemaining, arrowsFired;
        /** The overdraw thresholds this draw has chimed for, one bit per {@link MonsterBowDisplay.OverdrawCue}. */
        private int overdrawCues;
        private InteractionHand bowHand = InteractionHand.MAIN_HAND;
        /** overdrawing: this draw borrows the experience bar ({@link MonsterBowGauge}). */
        private boolean volleyCued, volleyPose, overdrawing;
    }

    /** Ours alone: an overdrawn arrow trails crit particles for show, without the native crit's extra damage. */
    static final String OVERDRAWN = "ror.shot-overdrawn";
    /** Ours alone: an arrow overdrawn long enough to disable the shield that blocks it. */
    static final String SHIELD_BREAKER = "ror.shot-shield-breaker";
    /** How far from the owner's eyes, forward and down, the overdraw's particles gather: about where the bow is. */
    private static final double PARTICLE_FORWARD = 0.6, PARTICLE_DOWN = 0.3;

    /** Dresses the sortie bow and raises the native body's bow while the volley lasts; runs whether or not the body may act. */
    static void show(ServerPlayer player, Body body) {
        // A draw that ended without a release (cancelled, dropped, or the body may not act) gives the bar back here.
        if (body.bow().chargeTick < 0) endOverdraw(player, body.bow());
        if (body.form().skeleton()) {
            var arms = arms(player);
            int tier = MonsterRoundRuntime.sortieTier(player);
            var lines = body.model() == null ? List.<String>of() : MonsterBowDisplay.armsLines(arms, profile(player, body, arms, tier), tier);
            MonsterBowDisplay.update(player, body.form(), burstCooldownRemaining(player), volleyCooldownMillis(player, body), lines);
        } else MonsterBowDisplay.clear(player);
        var bow = body.bow();
        boolean aiming = volleying(player);
        if (aiming != bow.volleyPose) { bow.volleyPose = aiming; MonsterDisguise.refreshMetadata(player); }
    }
    /**
     * A tick in which the body may act: drops a draw that ended, charges the draw, cues a full draw, shows the overdraw
     * and looses the volley's next arrow.
     */
    static void tick(ServerPlayer player, Body body, MinecraftServer server) {
        var bow = body.bow();
        if (bow.chargeTick >= 0 && (!player.isUsingItem() || !player.getItemInHand(bow.bowHand).is(Items.BOW))) bow.chargeTick = -1;
        if (bow.chargeTick >= 0) {
            var profile = profile(player, body);
            int now = server.getTickCount();
            // Each tick drawn adds the charge rate; only the held breath, while sneaking, adds more than the tick itself.
            if (now > bow.chargedTo) {
                if (profile.charging(charge(bow, profile, now))) bow.sneakCharge += profile.chargeRate(player.isShiftKeyDown()) - 1;
                bow.chargedTo = now;
            }
            double charge = charge(bow, profile, now);
            if (!bow.volleyCued && player.isShiftKeyDown() && volleyBow(player, player.getItemInHand(bow.bowHand))
                    && burstCooldownRemaining(player) <= 0 && profile.fullyDrawn(charge)) {
                bow.volleyCued = true; MonsterBowDisplay.fullDrawCue(player);
            }
            overdraw(player, bow, profile, charge, now - bow.chargeTick);
        }
        if (bow.burstRemaining > 0 && System.nanoTime() >= bow.nextBurstAt) {
            // The volley is loosed from the bow in hand; switching it away cancels the unfired arrows.
            var stack = player.getItemInHand(bow.bowHand);
            if (volleyBow(player, stack)) { shootFullDraw(player, body, stack); bow.burstRemaining--; }
            else bow.burstRemaining = 0;
            bow.nextBurstAt = System.nanoTime() + (long) body.value("skeleton.burstIntervalMillis") * 1_000_000L;
        }
    }
    /** Drops the draw in progress and the volley's unfired arrows. */
    static void cancel(Body body) { body.bow().burstRemaining = 0; body.bow().chargeTick = -1; }
    /** Whether the bow is being drawn or the volley is still loosing arrows. */
    static boolean busy(Body body) { return body.bow().burstRemaining > 0 || body.bow().chargeTick >= 0; }
    /** The bow's part of {@link MonsterRoles#status}. */
    static String status(Body body) { return "burstRemaining=" + body.bow().burstRemaining + "; arrowsFired=" + body.bow().arrowsFired; }
    /** Forgets every volley cooldown, bow dressing and borrowed experience bar when the server stops. */
    static void reset() { BURST_READY.clear(); MonsterBowDisplay.clearAll(); MonsterBowGauge.clearAll(); }
    /**
     * The body is left: its bow's dressing and any borrowed experience bar go, and so does the rest after its last
     * shot, which the vanilla cooldown keeps by item kind and would otherwise follow the player back to a human's bow.
     */
    static void leave(ServerPlayer player) {
        // The role and its bow state are already gone; only the owner's presentation is left to take back.
        MonsterBowDisplay.clear(player); MonsterBowGauge.clear(player);
        player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(new ItemStack(Items.BOW)));
    }

    /** The draw's charge at {@code now}: the ticks held plus what the held breath added, as far as the bow goes. */
    private static double charge(State bow, BowProfile profile, int now) { return profile.charge(now - bow.chargeTick, bow.sneakCharge); }

    /**
     * The overdraw of a draw at {@code charge}, {@code heldTicks} into it (docs/plan/骷髅专武.md §4.4): from the full draw
     * on, a bow that may overdraw borrows the experience bar for the charge in milliseconds, so the reading starts at
     * 1000 and never flickers on and off at the threshold; the owner hears each threshold once; and once past the
     * full draw, others see the bow gather particles.
     */
    private static void overdraw(ServerPlayer player, State bow, BowProfile profile, double charge, int heldTicks) {
        if (profile.overdrawSeconds() <= 0 || !profile.fullyDrawn(charge)) return;
        bow.overdrawing = true;
        MonsterBowGauge.show(player, profile.chargeMillis(charge), (float) profile.overdrawProgress(charge));
        var shot = profile.shot(charge);
        MonsterBowDisplay.OverdrawCue loudest = null;
        for (var cue : MonsterBowDisplay.OverdrawCue.values()) {
            boolean reached = switch (cue) {
                case PUNCH_ONE -> shot.punch() >= 1;
                case PUNCH_TWO -> shot.punch() >= 2 || shot.breaksShield();
                case FULL -> !profile.charging(charge);
            };
            int bit = 1 << cue.ordinal();
            if (reached && (bow.overdrawCues & bit) == 0) { bow.overdrawCues |= bit; loudest = cue; }
        }
        // Thresholds crossed in one tick chime once, at the highest pitch.
        if (loudest != null) MonsterBowDisplay.overdrawCue(player, loudest);
        double seconds = profile.overdraw(charge);
        if (seconds > 0 && heldTicks % 2 == 0) overdrawParticles(player, seconds);
    }

    /**
     * The overdraw's particles where the bow is, more of them the longer it is held, for every other player within the
     * native particle range ({@code ServerLevel.sendParticles} for one player: 32 blocks). Never for the owner: in the
     * first person they would cloud the crosshair, and the experience bar tells the owner the same.
     */
    private static void overdrawParticles(ServerPlayer player, double seconds) {
        var level = player.level();
        var look = player.getLookAngle();
        double x = player.getX() + look.x * PARTICLE_FORWARD;
        double y = player.getEyeY() - PARTICLE_DOWN + look.y * PARTICLE_FORWARD;
        double z = player.getZ() + look.z * PARTICLE_FORWARD;
        int count = seconds >= BowProfile.PUNCH_TWO_SECONDS ? 4 : seconds >= BowProfile.PUNCH_ONE_SECONDS ? 2 : 1;
        for (var other : level.players())
            if (other != player) level.sendParticles(other, ParticleTypes.ENCHANTED_HIT, false, false, x, y, z, count, 0.15, 0.15, 0.15, 0);
    }

    /** The draw no longer borrows the experience bar; a later reading of its own (the quiver) is left alone. */
    private static void endOverdraw(ServerPlayer player, State bow) {
        if (!bow.overdrawing) return;
        bow.overdrawing = false;
        MonsterBowGauge.clear(player);
    }

    /**
     * Starts drawing the bow in {@code hand}; refused while casting, drawing, volleying or resting after a shot. A
     * refusal stops the draw the owner's client already began ({@link #refuse}).
     */
    static boolean draw(ServerPlayer player, Body body, InteractionHand hand) {
        var bow = body.bow();
        if (MonsterRoundRuntime.casting(player) || bow.burstRemaining > 0 || bow.chargeTick >= 0
                || player.getCooldowns().isOnCooldown(player.getItemInHand(hand))) {
            refuse(player); return false;
        }
        bow.chargeTick = player.level().getServer().getTickCount(); bow.chargedTo = bow.chargeTick; bow.sneakCharge = 0;
        bow.overdrawCues = 0; bow.bowHand = hand; bow.volleyCued = false;
        player.startUsingItem(hand); return true;
    }
    /**
     * Tells the owner's client whether the server is using an item. Holding an arrow, the vanilla client draws its bow
     * before the server answers ({@code BowItem.use}); a refused draw changes nothing the server syncs, so without this
     * the client would hold its bow drawn until the button is let go. {@code LocalPlayer.onSyncedDataUpdated} stops a
     * use the server does not share. Sent to the owner alone, whose own entity data the disguise never rewrites.
     */
    static void refuse(ServerPlayer player) {
        var flags = MonsterLivingAccessor.ror$livingFlags();
        player.connection.send(new ClientboundSetEntityDataPacket(player.getId(),
                List.of(SynchedEntityData.DataValue.create(flags, player.getEntityData().get(flags)))));
    }
    public static void release(ServerPlayer player) {
        var body = MonsterRoles.bowBody(player); if (body == null) return;
        var bow = body.bow();
        int started = bow.chargeTick; bow.chargeTick = -1;
        endOverdraw(player, bow);
        boolean holding = player.getItemInHand(bow.bowHand).is(Items.BOW);
        player.stopUsingItem();
        if (!MonsterRoundRuntime.canAct(player) || !body.form().skeleton() || !holding || started < 0 || bow.burstRemaining > 0) return;
        var profile = profile(player, body);
        double held = profile.charge(player.level().getServer().getTickCount() - started, bow.sneakCharge);
        // Too weak a release looses nothing and rests nothing, as a player's bow (BowItem.releaseUsing).
        if (!profile.looses(held)) return;
        // Sneak is read at release: crouching mid-draw still looses the volley from a full draw; a cooling volley or a
        // picked-up world bow falls back to one arrow, and a weaker sneaking draw is simply a weak arrow.
        if (profile.fullyDrawn(held) && player.isShiftKeyDown()) {
            if (!volleyBow(player, player.getItemInHand(bow.bowHand))) {
                volleyHint(player, "只有" + MonsterBowDisplay.bowName(body.form()) + "能三连射");
            } else {
                if (burst(player, bow.bowHand)) return;
                long remaining = burstCooldownRemaining(player);
                if (remaining > 0) volleyHint(player, "三连射冷却中 · " + Notices.key((remaining + 999) / 1000) + " 秒");
            }
        }
        shoot(player, body, profile, player.getItemInHand(bow.bowHand), held);
    }
    /** Remaining volley cooldown from the round record, the celebration memory or standalone tooling. */
    static long burstCooldownRemaining(ServerPlayer player) {
        var formal = MonsterRoundRuntime.skillRemaining(player, MonsterSkill.SKELETON_BURST);
        if (formal.isPresent()) return formal.getAsLong();
        Long ready = BURST_READY.get(player.getUUID());
        return ready == null ? 0 : Math.max(0, (ready - System.nanoTime() + 999_999) / 1_000_000);
    }
    /** The native body keeps its bow raised from release until the volley's last arrow. */
    public static boolean volleying(ServerPlayer player) {
        var body = MonsterRoles.bowBody(player);
        return body != null && body.form().skeleton() && (body.bow().burstRemaining > 0 || MonsterRoundRuntime.casting(player));
    }
    private static void volleyHint(ServerPlayer player, String text) {
        LobbyInteractions.get(player.level().getServer()).ifPresent(router -> router.hints(player)
                .offer("volley", LobbyHints.Priority.PROGRESS, text, System.nanoTime() / 1_000_000 + 1500));
    }
    /**
     * The volley belongs to the sortie's own bow (born or bought). A bow picked up in the world shoots
     * single arrows, as it would for a native skeleton, and keeps its own name.
     */
    public static boolean volleyBow(ServerPlayer player, ItemStack stack) {
        return stack.is(Items.BOW) && MonsterItems.owned(player, stack);
    }
    /** Looses the volley from whichever hand holds the sortie bow, main hand first. */
    public static boolean burst(ServerPlayer player) {
        if (volleyBow(player, player.getMainHandItem())) return burst(player, InteractionHand.MAIN_HAND);
        return volleyBow(player, player.getOffhandItem()) && burst(player, InteractionHand.OFF_HAND);
    }
    private static boolean burst(ServerPlayer player, InteractionHand hand) {
        var body = MonsterRoles.bowBody(player);
        if (body == null || !MonsterRoundRuntime.canAct(player) || !player.isAlive() || !body.form().skeleton()
                || !volleyBow(player, player.getItemInHand(hand)) || body.bow().burstRemaining > 0) return false;
        LobbyRuntime.interruptChannel(player, "施放技能");
        var formal = MonsterRoundRuntime.cast(player, MonsterSkill.SKELETON_BURST, () -> {
            if (MonsterRoles.bowBody(player) != body || !volleyBow(player, player.getItemInHand(hand))) return false;
            startBurst(player, body, hand); return true;
        });
        if (formal.isPresent()) return formal.orElseThrow();
        long now = System.nanoTime();
        if (now < BURST_READY.getOrDefault(player.getUUID(), 0L)) return false;
        BURST_READY.put(player.getUUID(), now + volleyCooldownMillis(player, body) * 1_000_000L);
        startBurst(player, body, hand); return true;
    }
    /** The volley's rest for this sortie's tier (docs/plan/悬赏分档与追猎强度.md §5.3). */
    private static long volleyCooldownMillis(ServerPlayer player, Body body) {
        // The same tier the engine reserves the cooldown with, so the bow's display never disagrees with the round.
        return MonsterSkill.SKELETON_BURST.cooldownMillis(body.rules(), MonsterRoundRuntime.committedTier(player));
    }
    private static void startBurst(ServerPlayer player, Body body, InteractionHand hand) {
        var bow = body.bow();
        player.stopUsingItem(); bow.chargeTick = -1; endOverdraw(player, bow); bow.bowHand = hand;
        shootFullDraw(player, body, player.getItemInHand(hand));
        bow.burstRemaining = (int) body.value("skeleton.burstCount") - 1;
        bow.nextBurstAt = System.nanoTime() + (long) body.value("skeleton.burstIntervalMillis") * 1_000_000L;
    }
    public static ItemStack selectedArrow(ServerPlayer player) {
        if (shootable(player, player.getOffhandItem())) return player.getOffhandItem();
        for (int i = 0; i < 36; i++) if (shootable(player, player.getInventory().getItem(i))) return player.getInventory().getItem(i);
        return new ItemStack(Items.ARROW);
    }
    /**
     * Arrows the body would loose: a bought tipped arrow whose potion the form's own arrows already carry adds
     * nothing, so a stray keeps its slowness arrows and a bogged its poison arrows in the backpack, unspent.
     */
    private static boolean shootable(ServerPlayer player, ItemStack stack) {
        if (!stack.is(ItemTags.ARROWS)) return false;
        var form = MonsterRoles.currentForm(player);
        var own = form == null ? null : form.arrowEffect();
        if (own == null || !MonsterItems.matches(player, stack, SHOP_ARROW)) return true;
        var potion = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY).potion();
        return potion.isEmpty() || potion.get().value().getEffects().stream().noneMatch(effect -> effect.is(own.effect()));
    }
    /**
     * Caps the form's own effect on {@code arrow} (§3): a player's stray or parched would otherwise slow or weaken
     * for vanilla's thirty seconds. The potion of a bought tipped arrow is its own and is left as it is.
     */
    private static void capOwnEffect(AbstractArrow arrow, MonsterForm.ArrowEffect own) {
        var stack = arrow.getPickupItemStackOrigin();
        var contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) return;
        var effects = contents.customEffects().stream().map(effect -> effect.is(own.effect()) && effect.getDuration() > own.maxTicks()
                ? new MobEffectInstance(own.effect(), own.maxTicks(), effect.getAmplifier(), effect.isAmbient(), effect.isVisible(), effect.showIcon())
                : effect).toList();
        stack.set(DataComponents.POTION_CONTENTS, new PotionContents(contents.potion(), contents.customColor(), effects, contents.customName()));
    }
    /** The bow upgrades this sortie bought from the witch; none outside a formal sortie. */
    private static BowArms arms(ServerPlayer player) { return MonsterRoundRuntime.sortieKit(player).bowArms(); }
    /** This sortie's bow: its upgrades at the sortie's tier ({@link #profile(ServerPlayer, Body, BowArms, int)}). */
    private static BowProfile profile(ServerPlayer player, Body body) {
        return profile(player, body, arms(player), MonsterRoundRuntime.sortieTier(player));
    }
    /**
     * The bow {@code arms} make at {@code tier}, from the round's draw time and the native model's own rest between
     * shots (AbstractSkeleton.reassessWeaponGoal: bogged and parched are slower).
     */
    private static BowProfile profile(ServerPlayer player, Body body, BowArms arms, int tier) {
        var skeleton = (MonsterSkeletonAccessor) body.model();
        var difficulty = player.level().getDifficulty();
        return arms.profile((int) body.value("skeleton.bowChargeTicks"),
                difficulty == Difficulty.HARD ? skeleton.ror$getHardAttackInterval() : skeleton.ror$getAttackInterval(),
                difficulty.getId(), tier);
    }
    /** A volley arrow: always a full draw, never overdrawn. */
    private static void shootFullDraw(ServerPlayer player, Body body, ItemStack weapon) {
        var profile = profile(player, body);
        shoot(player, body, profile, weapon, profile.fullDrawTicks());
    }
    /**
     * Looses one arrow drawn for {@code charge} ticks from {@code weapon}, as {@link BowProfile#shot} sets it: the
     * native model makes it, so its damage scales with power as a native skeleton's does
     * ({@code AbstractArrow.setBaseDamageFromMob}), and its speed scales with power as a player's bow does; the base
     * damage is then rescaled so the upgrades' extra speed adds no damage of its own ({@link BowProfile#baseDamageScale}).
     * It leaves from the player's own eyes and carries the player's motion, as an arrow from a player's bow does
     * ({@code Projectile.shootFromRotation}), and the bow rests ({@link BowProfile#restTicks}) as a vanilla item cooldown.
     * An overdrawn arrow also knocks back by its {@link BowProfile.Shot#punch}, may disable a shield
     * ({@link #breaksShield}) and trails crit particles that add no damage ({@link #overdrawn}).
     */
    private static void shoot(ServerPlayer player, Body body, BowProfile profile, ItemStack weapon, double charge) {
        if (weapon.isEmpty()) return;
        MonsterRoles.syncNativeContext(player);
        var shot = profile.shot(charge);
        var ammunition = selectedArrow(player);
        // The endless arrow is the native plain arrow; the projectile carries none of its sortie markings.
        var template = MonsterItems.matches(player, ammunition, ENDLESS_ARROW) ? new ItemStack(Items.ARROW) : ammunition;
        // The arrow keeps a copy of the weapon it was fired from, and its knockback reads Punch off that copy
        // (AbstractArrow.doKnockback): an overdrawn arrow is fired from a punching copy, the held bow stays as it is.
        var firedFrom = shot.punch() > 0 ? punching(player, weapon, shot.punch()) : weapon;
        AbstractArrow arrow = ((MonsterSkeletonAccessor) body.model()).ror$getArrow(template, (float) profile.power(charge), firedFrom);
        arrow.setBaseDamage(((MonsterArrowAccessor) arrow).ror$getBaseDamage() * profile.baseDamageScale(charge));
        if (body.form().arrowEffect() != null) capOwnEffect(arrow, body.form().arrowEffect());
        // Bought tipped arrows are real ammunition; any other arrow stays an unlimited native template.
        if (MonsterItems.matches(player, ammunition, SHOP_ARROW)) ammunition.shrink(1);
        arrow.setOwner(player); MonsterCombatRuntime.stampSource(arrow, player);
        MonsterRoles.tagShot(arrow, player, body);
        // An overdrawn arrow trails the native crit particles; MonsterArrowMixin leaves out the crit's extra damage.
        boolean overdrawn = profile.overdraw(charge) > 0;
        if (overdrawn) arrow.entityTags().add(OVERDRAWN);
        if (shot.breaksShield()) arrow.entityTags().add(SHIELD_BREAKER);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED; arrow.setCritArrow(overdrawn);
        // The native model made it at the model's eyes; a player's arrow leaves from the player's (AbstractArrow's owner constructor).
        arrow.setPos(player.getX(), player.getEyeY() - 0.1F, player.getZ());
        Vec3 aim = player.getLookAngle();
        Vec3 motion = player.getKnownMovement();
        Projectile.spawnProjectile(arrow, player.level(), weapon, projectile -> {
            projectile.shoot(aim.x, aim.y, aim.z, (float) shot.velocity(), (float) shot.spread());
            projectile.setDeltaMovement(projectile.getDeltaMovement().add(motion.x, player.onGround() ? 0 : motion.y, motion.z));
        });
        if (profile.restTicks() > 0) player.getCooldowns().addCooldown(weapon, profile.restTicks());
        body.bow().arrowsFired++;
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.SKELETON_SHOOT, SoundSource.HOSTILE, 1, 1);
    }

    /** A copy of {@code weapon} with Punch at {@code level} at least, to fire an overdrawn arrow from. */
    private static ItemStack punching(ServerPlayer player, ItemStack weapon, int level) {
        var copy = weapon.copy();
        copy.enchant(player.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.PUNCH), level);
        return copy;
    }

    /** Whether {@code entity} is an overdrawn arrow, whose crit is only for show ({@link #OVERDRAWN}). */
    public static boolean overdrawn(Entity entity) { return entity instanceof AbstractArrow && entity.entityTags().contains(OVERDRAWN); }

    /** Whether {@code entity} is an arrow that disables the shield blocking it ({@link #SHIELD_BREAKER}). */
    public static boolean breaksShield(Entity entity) { return entity instanceof AbstractArrow && entity.entityTags().contains(SHIELD_BREAKER); }

    /**
     * The damage a hit on a player may deal, after the difficulty's scaling and before the shield, the invulnerability
     * window and armour: a monster's bow arrow deals at most {@link BowProfile#MAX_ARROW_DAMAGE}, so no single arrow
     * kills a human at full health (§6). The arrow's own potion is another damage path and is not capped here.
     */
    public static float capArrowDamage(DamageSource source, float damage) {
        return damage > BowProfile.MAX_ARROW_DAMAGE && MonsterRoles.bowShot(source.getDirectEntity())
                ? (float) BowProfile.MAX_ARROW_DAMAGE : damage;
    }
    /**
     * {@code stack}, a copy of what {@code player} holds, as other players see it on the native body: the sortie's own
     * bow glints once any of its directions is upgraded, as a native skeleton's enchanted bow would (§8). The owner's
     * own glint means the volley is ready and comes from {@link MonsterBowDisplay} instead; a picked-up bow is as it is.
     */
    static ItemStack observed(ServerPlayer player, ItemStack stack) {
        if (volleyBow(player, stack) && arms(player).upgraded()) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /** The endless arrow a skeleton-line body carries ({@link #ENDLESS_ARROW}). */
    static ItemStack endlessArrow(ServerPlayer player) {
        return MonsterItems.bind(player, ItemText.lore(ItemText.name(new ItemStack(Items.ARROW), "无尽之箭"),
                "射不完", "弓先用排在前面的箭：副手、快捷栏、背包"), ENDLESS_ARROW);
    }
}
