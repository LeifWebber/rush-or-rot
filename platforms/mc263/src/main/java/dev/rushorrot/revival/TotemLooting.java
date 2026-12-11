package dev.rushorrot.revival;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;

/**
 * An active human in the round who carries revival totems kills as if with Looting (issue #110 §3): each totem adds a
 * level to the weapon's, up to {@link TotemLuck#MAX_LEVEL} in total, read where vanilla's loot reads the attacker's
 * Looting (so a bow kill counts the archer's totems). A weapon already above that keeps its own level. The human copy's
 * own Looting I only shows the blessing: a totem in the main hand counts as no weapon at all, never twice.
 */
public final class TotemLooting {
    private TotemLooting() {}

    /**
     * The Looting level {@code vanilla} becomes for a holder of {@code charges} totems; {@code totemInHand}: the main
     * hand holds a revival totem, whose own Looting {@code vanilla} then is.
     */
    public static int level(int vanilla, boolean totemInHand, int charges) {
        if (charges <= 0) return vanilla;
        int weapon = totemInHand ? 0 : vanilla;
        return Math.max(vanilla, Math.min(TotemLuck.MAX_LEVEL, weapon + TotemLuck.level(charges)));
    }

    /** What {@code EnchantmentHelper.getEnchantmentLevel(enchantment, entity)} returns, given vanilla's {@code level}. */
    public static int level(Holder<Enchantment> enchantment, LivingEntity entity, int level) {
        if (!(entity instanceof ServerPlayer player) || !enchantment.is(Enchantments.LOOTING)) return level;
        int charges = RevivalTotems.humanCharges(player);
        return charges <= 0 ? level : level(level, RevivalTotems.is(player.getMainHandItem()), charges);
    }
}
