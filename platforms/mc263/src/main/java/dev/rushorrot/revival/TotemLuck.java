package dev.rushorrot.revival;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

/**
 * An active human in the round who carries revival totems is blessed with vanilla Luck, one level per totem up to
 * {@link #MAX_LEVEL} (issue #110 §3), endless, without particles, with its icon. Nothing records it: every tick each
 * online player's Luck is reconciled against {@link RevivalTotems#humanCharges}, so milk, {@code /effect clear}, a
 * profile swap or a new body heal within a tick, and losing the totems, dying into the camp, leaving the round or its
 * end take it away just as fast.
 *
 * <p>"Ours" is an endless Luck: nothing else in Rush or Rot grants one, and vanilla's own (the potion) always runs out.
 * A player who no longer qualifies loses an endless Luck whoever gave it.
 */
public final class TotemLuck {
    /** Luck and the totems' looting both stop growing here. */
    public static final int MAX_LEVEL = 3;

    private TotemLuck() {}

    /** The Luck level {@code charges} totems bless with; 0 for none. */
    public static int level(int charges) { return Math.clamp(charges, 0, MAX_LEVEL); }

    public static void tick(MinecraftServer server) {
        for (var player : server.getPlayerList().getPlayers()) reconcile(player, level(RevivalTotems.humanCharges(player)));
    }

    /** Converges the player's Luck to {@code level}: an endless one of exactly that level, or none of ours. */
    static void reconcile(ServerPlayer player, int level) {
        var current = player.getEffect(MobEffects.LUCK);
        boolean ours = current != null && current.isInfiniteDuration();
        if (level <= 0) {
            if (ours) player.removeEffect(MobEffects.LUCK);
            return;
        }
        int amplifier = level - 1;
        if (ours && current.getAmplifier() == amplifier) return;
        // A potion at least as strong already gives this luck; ours follows once it runs out, instead of fighting it every tick.
        if (!ours && current != null && current.getAmplifier() >= amplifier) return;
        // A lower level never replaces a higher one natively.
        if (ours) player.removeEffect(MobEffects.LUCK);
        player.addEffect(new MobEffectInstance(MobEffects.LUCK, MobEffectInstance.INFINITE_DURATION, amplifier, false, false, true));
    }
}
