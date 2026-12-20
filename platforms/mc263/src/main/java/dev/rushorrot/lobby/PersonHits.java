package dev.rushorrot.lobby;

import dev.rushorrot.notice.Notices;
import java.util.function.Consumer;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

/**
 * A person stand being hit (design 自定义假人 2.5): the blow as vanilla's {@code Player.attack} would deal it, the
 * stand's pretend health, and what every viewer is sent. The statue exists only as packets, so nothing knocks it back
 * or kills it: the server only tells each client what a hit looks and sounds like.
 */
final class PersonHits {
    private PersonHits() {}

    /** A totem's flash and sound ({@code ClientPacketListener.handleEntityEvent}). */
    static final byte TOTEM_EVENT = 35;

    /**
     * One left click as vanilla's {@code Player.attack} judges it: {@code damage} the attack damage attribute scaled by
     * the charge ({@code baseDamageScaleFactor}), half again for a critical hit; whether it was a critical, a
     * sprinting knockback or a sword's sweep, and so which sounds the attacker makes ({@code attackVisualEffects}).
     * Enchantments and a weapon's own bonus (a mace's) are left out: they add nothing a statue could show.
     */
    record Blow(float damage, boolean full, boolean critical, boolean knockback, boolean sweep) {
        /** How {@code attacker} strikes now, read before its charge is spent. */
        static Blow of(ServerPlayer attacker) {
            float charge = attacker.getAttackStrengthScale(.5f);
            boolean full = charge > .9f;
            boolean knockback = attacker.isSprinting() && full;
            boolean critical = full && canCritical(attacker);
            boolean sweep = full && !critical && !knockback && attacker.onGround()
                    && attacker.getKnownMovement().horizontalDistanceSqr() < Mth.square(attacker.getSpeed() * 2.5)
                    && attacker.getItemInHand(InteractionHand.MAIN_HAND).is(ItemTags.SWORDS);
            return new Blow(PersonHits.damage(attacker.getAttributeValue(Attributes.ATTACK_DAMAGE), charge, critical), full, critical, knockback, sweep);
        }

        /** Vanilla's {@code Player.canCriticalAttack} against a living target: falling, and nothing that stops it. */
        private static boolean canCritical(ServerPlayer attacker) {
            return attacker.fallDistance > 0 && !attacker.onGround() && !attacker.onClimbable() && !attacker.isInWater()
                    && !attacker.isMobilityRestricted() && !attacker.isPassenger() && !attacker.isSprinting();
        }
    }

    /**
     * What a blow takes off: {@code attackDamage} scaled by {@code 0.2 + 0.8 * charge²}, as {@code Player.attack} does,
     * and half again for a critical hit. An empty hand fully charged deals 1, a diamond sword 7.
     */
    static float damage(double attackDamage, float charge, boolean critical) {
        float damage = (float) attackDamage * (.2f + charge * charge * .8f);
        return critical ? damage * 1.5f : damage;
    }

    /** How long a blow's line outranks the attacker's other action bar lines, in milliseconds. */
    static final long SAID_MILLIS = 1_500;

    /**
     * What the attacker's action bar says of {@code blow} (design 自定义假人 2.5): what it took off, in the points a
     * weapon's tooltip counts its attack damage in, a critical hit named. Only the attacker is told, on the bar that
     * already tells them things: nothing is added to the scene, and nobody else's view of the statue changes.
     */
    static String said(Blow blow) { return (blow.critical() ? "暴击 · " : "") + "伤害 " + Notices.key(points(blow.damage())); }

    /** {@code damage} to one decimal place, a whole number without it: 7, 10.5, 1.4. */
    static String points(float damage) {
        long tenths = Math.round(damage * 10.0);
        return tenths % 10 == 0 ? Long.toString(tenths / 10) : tenths / 10 + "." + tenths % 10;
    }

    /** What a blow did to a stand. */
    enum Outcome {
        /** Nothing: the stand is still recovering from the last hit or its totem. */
        IGNORED,
        HURT,
        /** It would have died: the totem plays and the health is full again. */
        TOTEM
    }

    /**
     * A stand's pretend health, never shown (design 2.5): {@link #MAX} points, each blow taking its damage off, full
     * again after {@link #REGEN_TICKS} without a hit. A blow taking the last point plays a totem and fills it again. For
     * {@link #HURT_IMMUNE_TICKS} after a hit, like vanilla's invulnerability, and {@link #TOTEM_IMMUNE_TICKS} after a
     * totem, further blows do nothing. Ticks are the server's; a new health is full and takes the first blow.
     */
    static final class Health {
        static final float MAX = 20;
        static final int HURT_IMMUNE_TICKS = 10, TOTEM_IMMUNE_TICKS = 20, REGEN_TICKS = 5 * 20;

        private float points = MAX;
        private int lastHit, immuneUntil;
        private boolean hit;

        /** A blow of {@code damage} at tick {@code now}. */
        Outcome strike(int now, float damage) {
            if (hit && now < immuneUntil) return Outcome.IGNORED;
            if (!hit || now - lastHit >= REGEN_TICKS) points = MAX;
            hit = true;
            lastHit = now;
            points -= damage;
            if (points <= 0) {
                points = MAX;
                immuneUntil = now + TOTEM_IMMUNE_TICKS;
                return Outcome.TOTEM;
            }
            immuneUntil = now + HURT_IMMUNE_TICKS;
            return Outcome.HURT;
        }

        /** The points left as a blow at tick {@code now} would find them. */
        float points(int now) { return !hit || now - lastHit >= REGEN_TICKS ? MAX : points; }
    }

    /**
     * What one viewer is sent of {@code blow} by {@code attacker} on their statue {@code model}, as vanilla tells every
     * client of a player hitting a player: the damage event (the client flashes it red and flings its limbs,
     * {@code LivingEntity.handleDamageEvent}), the player hurt sound at the statue (the statue is silent, so the client
     * would not play it), the attacker's sounds where they stand ({@code Player.attack}, {@code attackVisualEffects}),
     * a critical hit's sparks ({@code ServerPlayer.crit}) and a sweep's arc ({@code doSweepAttack}); and the totem when
     * it would have died. {@code seed} and {@code pitch} are the same for every viewer, so all hear one hit.
     */
    static void effects(ServerPlayer attacker, LivingEntity model, Blow blow, Outcome outcome, long seed, float pitch,
            Consumer<Packet<? super ClientGamePacketListener>> send) {
        send.accept(new ClientboundDamageEventPacket(model, attacker.damageSources().playerAttack(attacker)));
        send.accept(sound(SoundEvents.PLAYER_HURT, model.position(), pitch, seed));
        var at = attacker.position();
        if (blow.knockback()) send.accept(sound(SoundEvents.PLAYER_ATTACK_KNOCKBACK, at, 1, seed));
        if (blow.critical()) {
            send.accept(sound(SoundEvents.PLAYER_ATTACK_CRIT, at, 1, seed));
            send.accept(new ClientboundAnimatePacket(model, ClientboundAnimatePacket.CRITICAL_HIT));
        }
        if (blow.sweep()) {
            send.accept(sound(SoundEvents.PLAYER_ATTACK_SWEEP, at, 1, seed));
            double dx = -Mth.sin(attacker.getYRot() * Mth.DEG_TO_RAD), dz = Mth.cos(attacker.getYRot() * Mth.DEG_TO_RAD);
            send.accept(new ClientboundLevelParticlesPacket(ParticleTypes.SWEEP_ATTACK, false, false, at.x + dx, attacker.getY(.5), at.z + dz,
                    (float) dx, 0, (float) dz, 0, 0));
        }
        if (!blow.critical() && !blow.sweep())
            send.accept(sound(blow.full() ? SoundEvents.PLAYER_ATTACK_STRONG : SoundEvents.PLAYER_ATTACK_WEAK, at, 1, seed));
        if (outcome == Outcome.TOTEM) send.accept(new ClientboundEntityEventPacket(model, TOTEM_EVENT));
    }

    /** A player's sound at {@code at}, as {@code Player.playServerSideSound} and {@code LivingEntity.makeSound} play one. */
    private static ClientboundSoundPacket sound(SoundEvent sound, Vec3 at, float pitch, long seed) {
        return new ClientboundSoundPacket(Holder.direct(sound), net.minecraft.sounds.SoundSource.PLAYERS, at.x, at.y, at.z, 1, pitch, seed);
    }
}
