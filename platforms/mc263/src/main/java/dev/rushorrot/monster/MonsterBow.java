package dev.rushorrot.monster;

import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.MonsterSkill;
import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.monster.mixin.MonsterSkeletonAccessor;
import dev.rushorrot.notice.Notices;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.phys.Vec3;

/**
 * A skeleton player's bow: drawing, releasing, the sneak-release volley and the native shot itself. The body it
 * shoots from is the {@link MonsterRoles} role ({@link Body}); this class keeps no per-player state of its own
 * besides the volley's cooldown memory outside a formal round.
 */
public final class MonsterBow {
    /** Volley cooldowns when no formal round records them: celebrations and standalone tooling. */
    private static final Map<UUID, Long> BURST_READY = new HashMap<>();
    /** Purpose of the tipped arrows bought from the witch: real ammunition, unlike the endless plain arrow. */
    static final String SHOP_ARROW = "shop_arrow";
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
        private int nextBowTick, chargeTick = -1, burstRemaining, arrowsFired;
        private InteractionHand bowHand = InteractionHand.MAIN_HAND;
        private boolean volleyCued, volleyPose;
    }

    /** Dresses the sortie bow and raises the native body's bow while the volley lasts; runs whether or not the body may act. */
    static void show(ServerPlayer player, Body body) {
        if (body.form().skeleton()) MonsterBowDisplay.update(player, body.form(), burstCooldownRemaining(player),
                volleyCooldownMillis(player, body));
        else MonsterBowDisplay.clear(player);
        var bow = body.bow();
        boolean aiming = volleying(player);
        if (aiming != bow.volleyPose) { bow.volleyPose = aiming; MonsterDisguise.refreshMetadata(player); }
    }
    /** A tick in which the body may act: drops a draw that ended, cues a full draw and looses the volley's next arrow. */
    static void tick(ServerPlayer player, Body body, MinecraftServer server) {
        var bow = body.bow();
        if (bow.chargeTick >= 0 && (!player.isUsingItem() || !player.getItemInHand(bow.bowHand).is(Items.BOW))) bow.chargeTick = -1;
        if (bow.chargeTick >= 0 && !bow.volleyCued && player.isShiftKeyDown()
                && volleyBow(player, player.getItemInHand(bow.bowHand)) && burstCooldownRemaining(player) <= 0
                && profile(player, body).fullyDrawn(server.getTickCount() - bow.chargeTick)) {
            bow.volleyCued = true; MonsterBowDisplay.fullDrawCue(player);
        }
        if (bow.burstRemaining > 0 && System.nanoTime() >= bow.nextBurstAt) {
            // The volley is loosed from the bow in hand; switching it away cancels the unfired arrows.
            var stack = player.getItemInHand(bow.bowHand);
            if (volleyBow(player, stack)) { shoot(player, body, stack); bow.burstRemaining--; }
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
    /** Forgets every volley cooldown and bow dressing when the server stops. */
    static void reset() { BURST_READY.clear(); MonsterBowDisplay.clearAll(); }

    /** Starts drawing the bow in {@code hand}; refused while casting, drawing, volleying or resting after a shot. */
    static boolean draw(ServerPlayer player, Body body, InteractionHand hand) {
        var bow = body.bow();
        if (MonsterRoundRuntime.casting(player) || bow.burstRemaining > 0 || bow.chargeTick >= 0
                || player.level().getServer().getTickCount() < bow.nextBowTick) return false;
        bow.chargeTick = player.level().getServer().getTickCount(); bow.bowHand = hand; bow.volleyCued = false;
        player.startUsingItem(hand); return true;
    }
    public static void release(ServerPlayer player) {
        var body = MonsterRoles.bowBody(player); if (body == null) return;
        var bow = body.bow();
        int started = bow.chargeTick; bow.chargeTick = -1;
        boolean holding = player.getItemInHand(bow.bowHand).is(Items.BOW);
        player.stopUsingItem();
        if (!MonsterRoundRuntime.canAct(player) || !body.form().skeleton() || !holding || started < 0 || bow.burstRemaining > 0
                || !profile(player, body).fullyDrawn(player.level().getServer().getTickCount() - started)) return;
        // Sneak is read at release: crouching mid-draw still looses the volley; a cooling volley or a
        // picked-up world bow falls back to one arrow.
        if (player.isShiftKeyDown()) {
            if (!volleyBow(player, player.getItemInHand(bow.bowHand))) {
                volleyHint(player, "只有" + MonsterBowDisplay.bowName(body.form()) + "能三连射");
            } else {
                if (burst(player, bow.bowHand)) return;
                long remaining = burstCooldownRemaining(player);
                if (remaining > 0) volleyHint(player, "三连射冷却中 · " + Notices.key((remaining + 999) / 1000) + " 秒");
            }
        }
        shoot(player, body, player.getItemInHand(bow.bowHand));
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
        player.stopUsingItem(); bow.chargeTick = -1; bow.bowHand = hand;
        shoot(player, body, player.getItemInHand(hand));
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
    /**
     * This sortie's bow: the round's draw time, and the native model's own rest between shots
     * (AbstractSkeleton.reassessWeaponGoal: bogged and parched are slower).
     */
    private static BowProfile profile(ServerPlayer player, Body body) {
        var skeleton = (MonsterSkeletonAccessor) body.model();
        var difficulty = player.level().getDifficulty();
        return BowProfile.base((int) body.value("skeleton.bowChargeTicks"),
                difficulty == Difficulty.HARD ? skeleton.ror$getHardAttackInterval() : skeleton.ror$getAttackInterval(),
                difficulty.getId());
    }
    private static void shoot(ServerPlayer player, Body body, ItemStack weapon) {
        if (weapon.isEmpty()) return;
        MonsterRoles.syncNativeContext(player);
        var ammunition = selectedArrow(player);
        AbstractArrow arrow = ((MonsterSkeletonAccessor) body.model()).ror$getArrow(ammunition, 1, weapon);
        if (body.form().arrowEffect() != null) capOwnEffect(arrow, body.form().arrowEffect());
        // Bought tipped arrows are real ammunition; any other arrow stays an unlimited native template.
        if (MonsterItems.matches(player, ammunition, SHOP_ARROW)) ammunition.shrink(1);
        arrow.setOwner(player); MonsterCombatRuntime.stampSource(arrow, player);
        MonsterRoles.tagShot(arrow, player, body);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED; arrow.setCritArrow(false);
        var profile = profile(player, body);
        Vec3 aim = player.getLookAngle();
        Projectile.spawnProjectileUsingShoot(arrow, player.level(), weapon, aim.x, aim.y, aim.z,
                (float) profile.velocity(), (float) profile.spread());
        body.bow().nextBowTick = player.level().getServer().getTickCount() + profile.restTicks();
        body.bow().arrowsFired++;
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.SKELETON_SHOOT, SoundSource.HOSTILE, 1, 1);
    }
}
