package dev.rushorrot.monster;

import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.MonsterSkill;
import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.monster.mixin.MonsterArrowAccessor;
import dev.rushorrot.monster.mixin.MonsterLivingAccessor;
import dev.rushorrot.monster.mixin.MonsterSkeletonAccessor;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import java.util.List;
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
 * A skeleton player's bow: drawing, releasing, the heavy bow's overdraw, the assault upgrade's quiver and the native
 * shot itself, with a player's bow feel (docs/plan/骷髅专武.md §2, §3, §4.4, §5): a weak release looses a weak arrow,
 * the rest after a shot is the vanilla item cooldown, and the arrow leaves from the player's own eyes carrying its
 * motion. Only the sortie's own bow carries the upgrades and their skills; any other bow shoots as one never upgraded.
 * The body it shoots from is the {@link MonsterRoles} role ({@link Body}); this class keeps no per-player state of its
 * own.
 */
public final class MonsterBow {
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
        /**
         * The server tick the draw began at, or -1 while the bow is not drawn; the last tick its charge accrued; and the
         * charge sneaking with the held breath added beyond one per tick ({@link BowProfile#charge}).
         */
        private int chargeTick = -1, chargedTo;
        private double sneakCharge;
        /**
         * How the bow drawn now shoots, fixed when the draw began (docs/plan/骷髅专武.md §7): the quarry changing stars
         * mid-draw changes the next draw, never this arrow. Null while the bow is not drawn.
         */
        private BowProfile drawProfile;
        private int arrowsFired;
        /** The overdraw thresholds this draw has chimed for, one bit per {@link MonsterBowDisplay.OverdrawCue}. */
        private int overdrawCues;
        private InteractionHand bowHand = InteractionHand.MAIN_HAND;
        /**
         * fullDrawCued: this draw has chimed that releasing now opens the quiver; raisedPose: the native body was last
         * shown with its bow raised; overdrawing: this draw borrows the experience bar ({@link MonsterBowGauge}).
         */
        private boolean fullDrawCued, raisedPose, overdrawing;
        /**
         * The quiver window (docs/plan/骷髅专武.md §5.1), while open: the hand its bow is in, the arrows still to loose,
         * the server tick it closes at, the tick it last loosed an arrow (one per tick at most), and the rest after a
         * shot the bow takes once it closes.
         */
        private boolean quiverOpen;
        private InteractionHand quiverHand = InteractionHand.MAIN_HAND;
        private int quiverLeft, quiverUntil, quiverShotTick, quiverRest;
    }

    /** Ours alone: an overdrawn arrow trails crit particles for show, without the native crit's extra damage. */
    static final String OVERDRAWN = "ror.shot-overdrawn";
    /** Ours alone: an arrow overdrawn long enough to disable the shield that blocks it. */
    static final String SHIELD_BREAKER = "ror.shot-shield-breaker";
    /** How far from the owner's eyes, forward and down, the overdraw's particles gather: about where the bow is. */
    private static final double PARTICLE_FORWARD = 0.6, PARTICLE_DOWN = 0.3;

    /** Dresses the sortie bow and raises the native body's bow while the quiver is open; runs whether or not the body may act. */
    static void show(ServerPlayer player, Body body) {
        // A draw that ended without a release (cancelled, dropped, or the body may not act) gives the bar back here.
        if (body.bow().chargeTick < 0) endOverdraw(player, body.bow());
        if (body.form().skeleton()) {
            var arms = arms(player);
            int stars = MonsterRoundRuntime.quarryStars(player);
            MonsterBowDisplay.update(player, body.form(), arms, body.model() == null ? null : profile(player, body, arms, stars), stars,
                    armsForSale(player), quiverCooldownRemaining(player), quiverCooldownMillis(player, body));
        } else MonsterBowDisplay.clear(player);
        var bow = body.bow();
        boolean raised = raised(player);
        if (raised != bow.raisedPose) { bow.raisedPose = raised; MonsterDisguise.refreshMetadata(player); }
    }
    /**
     * A tick in which the body may act: drops a draw that ended, charges the draw, cues a full draw that would open the
     * quiver, shows the overdraw, and closes the quiver once its time is up or its bow left the hand, or else shows
     * what is left of it.
     */
    static void tick(ServerPlayer player, Body body, MinecraftServer server) {
        var bow = body.bow();
        int now = server.getTickCount();
        if (bow.chargeTick >= 0 && (!player.isUsingItem() || !player.getItemInHand(bow.bowHand).is(Items.BOW))) bow.chargeTick = -1;
        if (bow.chargeTick >= 0) {
            var profile = bow.drawProfile;
            // Each tick drawn adds the charge rate; only the held breath, while sneaking, adds more than the tick itself.
            if (now > bow.chargedTo) {
                if (profile.charging(charge(bow, profile, now))) bow.sneakCharge += profile.chargeRate(player.isShiftKeyDown()) - 1;
                bow.chargedTo = now;
            }
            double charge = charge(bow, profile, now);
            if (!bow.fullDrawCued && player.isShiftKeyDown() && profile.has(BowSkill.QUIVER)
                    && quiverCooldownRemaining(player) <= 0 && profile.fullyDrawn(charge)) {
                bow.fullDrawCued = true; MonsterBowDisplay.fullDrawCue(player);
            }
            overdraw(player, bow, profile, charge, now - bow.chargeTick);
        }
        if (bow.quiverOpen) {
            // The quiver is loosed from the bow that opened it; switching it away closes the window.
            if (now >= bow.quiverUntil || !sortieBow(player, player.getItemInHand(bow.quiverHand))) closeQuiver(player, bow);
            else showQuiver(player, bow, now);
        }
    }
    /**
     * Drops the draw in progress and closes the quiver: the body may not act, died or is leaving. Gives the experience
     * bar back at once rather than on the next {@link #show}, which a dead or departed owner does not reach.
     */
    static void cancel(ServerPlayer player, Body body) {
        body.bow().chargeTick = -1;
        endOverdraw(player, body.bow());
        closeQuiver(player, body.bow());
    }
    /** Whether the bow is being drawn or the quiver is open. */
    static boolean busy(Body body) { return body.bow().quiverOpen || body.bow().chargeTick >= 0; }
    /** The bow's part of {@link MonsterRoles#status}. */
    static String status(Body body) {
        return "quiverLeft=" + (body.bow().quiverOpen ? body.bow().quiverLeft : 0) + "; arrowsFired=" + body.bow().arrowsFired;
    }
    /** Forgets every bow dressing and borrowed experience bar when the server stops. */
    static void reset() { MonsterBowDisplay.clearAll(); MonsterBowGauge.clearAll(); }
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

    /** The draw no longer borrows the experience bar; the quiver's reading, which never overlaps a draw, is its own. */
    private static void endOverdraw(ServerPlayer player, State bow) {
        if (!bow.overdrawing) return;
        bow.overdrawing = false;
        MonsterBowGauge.clear(player);
    }

    /**
     * Starts drawing the bow in {@code hand}; refused while casting, drawing or resting after a shot. A refusal stops the
     * draw the owner's client already began ({@link #refuse}). While the quiver is open, a use looses its next arrow
     * instead ({@link #looseQuiver}): the window's item cooldown keeps the client from drawing, and the vanilla client
     * still sends every use (MultiPlayerGameMode.useItem), which reaches here ahead of the server's own cooldown check
     * (Fabric's UseItemCallback runs at the head of ServerPlayerGameMode.useItem).
     */
    static boolean draw(ServerPlayer player, Body body, InteractionHand hand) {
        var bow = body.bow();
        if (bow.quiverOpen) return looseQuiver(player, body, hand);
        if (MonsterRoundRuntime.casting(player) || bow.chargeTick >= 0 || player.getCooldowns().isOnCooldown(player.getItemInHand(hand))) {
            refuse(player); return false;
        }
        bow.chargeTick = player.level().getServer().getTickCount(); bow.chargedTo = bow.chargeTick; bow.sneakCharge = 0;
        bow.drawProfile = profile(player, body, player.getItemInHand(hand));
        bow.overdrawCues = 0; bow.bowHand = hand; bow.fullDrawCued = false;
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
    /**
     * Looses the drawn bow. A full draw released while sneaking also opens the quiver of a bow that has it
     * (docs/plan/骷髅专武.md §5.1): the released arrow is its first, shot as drawn, overdraw and all.
     */
    public static void release(ServerPlayer player) {
        var body = MonsterRoles.bowBody(player); if (body == null) return;
        var bow = body.bow();
        int started = bow.chargeTick; bow.chargeTick = -1;
        var profile = bow.drawProfile;
        endOverdraw(player, bow);
        var weapon = player.getItemInHand(bow.bowHand);
        player.stopUsingItem();
        if (!MonsterRoundRuntime.canAct(player) || !body.form().skeleton() || !weapon.is(Items.BOW) || started < 0 || bow.quiverOpen
                || profile == null) return;
        double held = profile.charge(player.level().getServer().getTickCount() - started, bow.sneakCharge);
        // Too weak a release looses nothing and rests nothing, as a player's bow (BowItem.releaseUsing).
        if (!profile.looses(held)) return;
        shoot(player, body, profile.shot(held), weapon);
        if (profile.restTicks() > 0) player.getCooldowns().addCooldown(weapon, profile.restTicks());
        // Sneak is read at release: crouching mid-draw still opens the quiver from a full draw.
        if (!profile.fullyDrawn(held) || !player.isShiftKeyDown()) return;
        if (profile.has(BowSkill.QUIVER)) openQuiver(player, body, bow.bowHand, profile.restTicks());
        else if (!sortieBow(player, weapon) && arms(player).has(BowSkill.QUIVER))
            quiverHint(player, "只有" + MonsterBowDisplay.bowName(body.form()) + "能备箭");
    }
    /** Remaining quiver cooldown from the round's record or the celebration's; none outside both. */
    static long quiverCooldownRemaining(ServerPlayer player) {
        return MonsterRoundRuntime.skillRemaining(player, MonsterSkill.SKELETON_QUIVER).orElse(0);
    }
    /** The native body keeps its bow raised while the quiver opens and stays open. */
    public static boolean raised(ServerPlayer player) {
        var body = MonsterRoles.bowBody(player);
        return body != null && body.form().skeleton() && (body.bow().quiverOpen || MonsterRoundRuntime.casting(player));
    }
    private static void quiverHint(ServerPlayer player, String text) {
        LobbyInteractions.get(player.level().getServer()).ifPresent(router -> router.hints(player)
                .offer("quiver", LobbyHints.Priority.PROGRESS, text, System.nanoTime() / 1_000_000 + 1500));
    }
    /**
     * Whether {@code stack} is the sortie's own bow (born or bought): the one bow with the upgrades and their skills. A
     * bow picked up in the world shoots as one never upgraded, as it would for a native skeleton, and keeps its own name.
     */
    public static boolean sortieBow(ServerPlayer player, ItemStack stack) {
        return stack.is(Items.BOW) && MonsterItems.owned(player, stack);
    }
    /** The quiver's whole cooldown at the quarry's current stars, its window included ({@link MonsterSkill#cooldownMillis}). */
    private static long quiverCooldownMillis(ServerPlayer player, Body body) {
        // The same stars the engine reserves the cooldown with, so the bow's display never disagrees with the round.
        return MonsterSkill.SKELETON_QUIVER.cooldownMillis(MonsterRoundRuntime.quarryStars(player));
    }
    /**
     * Asks the round to open the quiver of the bow in {@code hand} once the cooldown is reserved; a cooling quiver only
     * says how long it has left. The window and the rest after it are reserved together, now
     * ({@link MonsterSkill#cooldownMillis}). Only a sortie's wallet carries upgrades, so no bow has the quiver without
     * one; a sortie gathered into the winner's celebration keeps its wallet, and with it the quiver
     * ({@link MonsterRoundRuntime#cast} then keeps the cooldown in memory).
     */
    private static void openQuiver(ServerPlayer player, Body body, InteractionHand hand, int restTicks) {
        long remaining = quiverCooldownRemaining(player);
        if (remaining > 0) { quiverHint(player, "备箭冷却中 · " + Notices.key((remaining + 999) / 1000) + " 秒"); return; }
        LobbyRuntime.interruptChannel(player, "施放技能");
        MonsterRoundRuntime.cast(player, MonsterSkill.SKELETON_QUIVER, () -> {
            if (MonsterRoles.bowBody(player) != body || body.bow().quiverOpen || !sortieBow(player, player.getItemInHand(hand))) return false;
            startQuiver(player, body.bow(), player.getItemInHand(hand), hand, restTicks); return true;
        });
    }
    /**
     * Opens the quiver window: {@link BowProfile#QUIVER_ARROWS} − 1 arrows left for the next {@link BowProfile#QUIVER_TICKS}.
     * The bow takes an item cooldown as long as the window, so the owner's client neither draws it nor slows down, yet
     * still sends every use; the owner's experience bar shows the arrows and the time left.
     */
    private static void startQuiver(ServerPlayer player, State bow, ItemStack weapon, InteractionHand hand, int restTicks) {
        int now = player.level().getServer().getTickCount();
        bow.quiverOpen = true; bow.quiverHand = hand; bow.quiverLeft = BowProfile.QUIVER_ARROWS - 1;
        bow.quiverUntil = now + BowProfile.QUIVER_TICKS; bow.quiverShotTick = now; bow.quiverRest = restTicks;
        player.getCooldowns().addCooldown(weapon, BowProfile.QUIVER_TICKS);
        showQuiver(player, bow, now);
    }
    /** The quiver's next arrow, if {@code hand} holds the bow that opened it and none was loosed this tick. */
    private static boolean looseQuiver(ServerPlayer player, Body body, InteractionHand hand) {
        var bow = body.bow();
        int now = player.level().getServer().getTickCount();
        var weapon = player.getItemInHand(hand);
        if (hand != bow.quiverHand || !sortieBow(player, weapon) || now == bow.quiverShotTick || now >= bow.quiverUntil) return false;
        bow.quiverShotTick = now;
        // A quiver arrow adds no rest of its own; the bow rests once the window closes.
        shoot(player, body, profile(player, body).quiverShot(), weapon);
        if (--bow.quiverLeft <= 0) closeQuiver(player, bow);
        else showQuiver(player, bow, now);
        return true;
    }
    /** The owner's experience bar during the quiver: the arrows left as the level, the time left as the fill. */
    private static void showQuiver(ServerPlayer player, State bow, int now) {
        MonsterBowGauge.show(player, bow.quiverLeft, (float) (bow.quiverUntil - now) / BowProfile.QUIVER_TICKS);
    }
    /**
     * Closes an open quiver, however it ended: the experience bar goes back to the real one, the window's cooldown comes
     * off the bow, and the bow takes its ordinary rest after a shot.
     */
    private static void closeQuiver(ServerPlayer player, State bow) {
        if (!bow.quiverOpen) return;
        bow.quiverOpen = false; bow.quiverLeft = 0;
        MonsterBowGauge.clear(player);
        var cooldowns = player.getCooldowns();
        var plain = new ItemStack(Items.BOW);
        cooldowns.removeCooldown(cooldowns.getCooldownGroup(plain));
        if (bow.quiverRest > 0) cooldowns.addCooldown(plain, bow.quiverRest);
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
    /**
     * The bow upgrades this sortie bought from the witch; none without a sortie's wallet. A sortie gathered into the
     * winner's celebration keeps them, as it keeps its form and skills ({@link MonsterRoundRuntime#canAct}).
     */
    private static BowArms arms(ServerPlayer player) { return MonsterRoundRuntime.sortieKit(player).bowArms(); }
    /** Whether a witch sells this body bow upgrades: in a formal round, not to a development fixture outside one. */
    private static boolean armsForSale(ServerPlayer player) { return MonsterRoundRuntime.rules(player).isPresent(); }
    /** This sortie's bow: its upgrades at its quarry's current stars ({@link #profile(ServerPlayer, Body, BowArms, int)}). */
    private static BowProfile profile(ServerPlayer player, Body body) {
        return profile(player, body, arms(player), MonsterRoundRuntime.quarryStars(player));
    }
    /** How {@code weapon} shoots: the sortie's own bow with its upgrades, any other bow as one never upgraded. */
    private static BowProfile profile(ServerPlayer player, Body body, ItemStack weapon) {
        return sortieBow(player, weapon) ? profile(player, body)
                : profile(player, body, BowArms.NONE, MonsterRoundRuntime.quarryStars(player));
    }
    /**
     * The bow {@code arms} make against a quarry of {@code stars}, from the round's draw time and the native model's own rest between
     * shots (AbstractSkeleton.reassessWeaponGoal: bogged and parched are slower).
     */
    private static BowProfile profile(ServerPlayer player, Body body, BowArms arms, int stars) {
        var skeleton = (MonsterSkeletonAccessor) body.model();
        var difficulty = player.level().getDifficulty();
        return arms.profile((int) body.value("skeleton.bowChargeTicks"),
                difficulty == Difficulty.HARD ? skeleton.ror$getHardAttackInterval() : skeleton.ror$getAttackInterval(),
                difficulty.getId(), stars);
    }
    /**
     * Looses {@code shot} from {@code weapon}: the native model makes the arrow, so its damage scales with power as a
     * native skeleton's does ({@code AbstractArrow.setBaseDamageFromMob}), and its speed scales with power as a player's
     * bow does; the base damage is then rescaled so the upgrades' extra speed adds no damage of its own
     * ({@link BowProfile.Shot#baseDamageScale}). It leaves from the player's own eyes and carries the player's motion,
     * as an arrow from a player's bow does ({@code Projectile.shootFromRotation}). An overdrawn arrow also knocks back by
     * its {@link BowProfile.Shot#punch}, may disable a shield ({@link #breaksShield}) and trails crit particles that add
     * no damage ({@link #overdrawn}). The rest after the shot is the caller's: a quiver arrow adds none.
     */
    private static void shoot(ServerPlayer player, Body body, BowProfile.Shot shot, ItemStack weapon) {
        if (weapon.isEmpty()) return;
        MonsterRoles.syncNativeContext(player);
        var ammunition = selectedArrow(player);
        // The endless arrow is the native plain arrow; the projectile carries none of its sortie markings.
        var template = MonsterItems.matches(player, ammunition, ENDLESS_ARROW) ? new ItemStack(Items.ARROW) : ammunition;
        // The arrow keeps a copy of the weapon it was fired from, and its knockback reads Punch off that copy
        // (AbstractArrow.doKnockback): an overdrawn arrow is fired from a punching copy, the held bow stays as it is.
        var firedFrom = shot.punch() > 0 ? punching(player, weapon, shot.punch()) : weapon;
        AbstractArrow arrow = ((MonsterSkeletonAccessor) body.model()).ror$getArrow(template, (float) shot.power(), firedFrom);
        arrow.setBaseDamage(((MonsterArrowAccessor) arrow).ror$getBaseDamage() * shot.baseDamageScale());
        if (body.form().arrowEffect() != null) capOwnEffect(arrow, body.form().arrowEffect());
        // Bought tipped arrows are real ammunition; any other arrow stays an unlimited native template.
        if (MonsterItems.matches(player, ammunition, SHOP_ARROW)) ammunition.shrink(1);
        arrow.setOwner(player); MonsterCombatRuntime.stampSource(arrow, player);
        MonsterRoles.tagShot(arrow, player, body);
        // An overdrawn arrow trails the native crit particles; MonsterArrowMixin leaves out the crit's extra damage.
        if (shot.overdrawn()) arrow.entityTags().add(OVERDRAWN);
        if (shot.breaksShield()) arrow.entityTags().add(SHIELD_BREAKER);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED; arrow.setCritArrow(shot.overdrawn());
        // The native model made it at the model's eyes; a player's arrow leaves from the player's (AbstractArrow's owner constructor).
        arrow.setPos(player.getX(), player.getEyeY() - 0.1F, player.getZ());
        Vec3 aim = player.getLookAngle();
        Vec3 motion = player.getKnownMovement();
        Projectile.spawnProjectile(arrow, player.level(), weapon, projectile -> {
            projectile.shoot(aim.x, aim.y, aim.z, (float) shot.velocity(), (float) shot.spread());
            projectile.setDeltaMovement(projectile.getDeltaMovement().add(motion.x, player.onGround() ? 0 : motion.y, motion.z));
        });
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

    /**
     * Whether {@code entity} is an arrow monster player {@code owner} loosed from its own bow, as opposed to one its
     * companions or summons shot: the hits the skeleton's gathering counts (docs/plan/骷髅专武.md §5.2).
     */
    public static boolean loosedBy(Entity entity, UUID owner) {
        return owner.equals(MonsterRoles.shotOwner(entity));
    }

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
     * own glint means the quiver is ready and comes from {@link MonsterBowDisplay} instead; a picked-up bow is as it is.
     */
    static ItemStack observed(ServerPlayer player, ItemStack stack) {
        if (sortieBow(player, stack) && arms(player).upgraded()) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /** The endless arrow a skeleton-line body carries ({@link #ENDLESS_ARROW}). */
    static ItemStack endlessArrow(ServerPlayer player) {
        return MonsterItems.bind(player, ItemText.lore(ItemText.name(new ItemStack(Items.ARROW), "无尽之箭"),
                "射不完", "弓先用排在前面的箭：副手、快捷栏、背包"), ENDLESS_ARROW);
    }
}
