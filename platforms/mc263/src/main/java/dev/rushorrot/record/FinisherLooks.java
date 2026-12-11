package dev.rushorrot.record;

import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.record.FinisherLook;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** How the human who dealt a blow looked at that moment: the gear they wore and the item the blow came from. */
public final class FinisherLooks {
    private static final Logger LOGGER = LoggerFactory.getLogger("ror-records");

    /** {@link FinisherLook#equipment}'s order. */
    public static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND);

    private FinisherLooks() {}

    /**
     * The look of whoever dealt {@code event}, read while {@code blow} is still happening; {@code null} unless the event is
     * a human's and that human is here, alive in a human body, to be looked at (an arrow can land after its archer left).
     * Every item keeps its appearance and its name only ({@link ItemLooks#named}). Never throws: a look is never worth
     * a round's result.
     */
    public static FinisherLook capture(MinecraftServer server, CombatEvent event, CombatRuntime.Blow blow) {
        if (event.attribution() != CombatEvent.Attribution.HUMAN) return null;
        var origin = event.origin().orElseThrow();
        var attacker = server.getPlayerList().getPlayer(origin.actor().playerId());
        if (attacker == null || !attacker.isAlive() || dev.rushorrot.monster.MonsterRoles.isMonster(attacker)) return null;
        try {
            var registries = server.registryAccess();
            var equipment = new ArrayList<String>(SLOTS.size());
            for (var slot : SLOTS) equipment.add(ItemLooks.encode(ItemLooks.named(attacker.getItemBySlot(slot)), registries));
            var killItem = ItemLooks.encode(ItemLooks.named(killItem(origin.kind(), blow, attacker)), registries);
            return new FinisherLook(attacker.getUUID(), equipment, killItem);
        } catch (RuntimeException error) {
            LOGGER.warn("The look of {} at the final blow cannot be kept", attacker.getUUID(), error);
            return null;
        }
    }

    /**
     * The item a blow of {@code kind} came from: the weapon vanilla names for it (the main hand of a melee hit, the bow or
     * crossbow an arrow was fired from, a thrown trident itself), the crystal or TNT that exploded, the bed or respawn
     * anchor that was used; {@code attacker}'s main hand when none is known, an empty stack when that is empty too.
     */
    public static ItemStack killItem(AttackKind kind, CombatRuntime.Blow blow, ServerPlayer attacker) {
        ItemStack item = switch (kind) {
            // DamageSource#getWeaponItem asks the direct entity: a player names its main hand (or a riptide trident), an
            // arrow the weapon it was fired from, a thrown trident itself.
            case MELEE, ARROW -> blow.source().getWeaponItem();
            case END_CRYSTAL -> new ItemStack(Items.END_CRYSTAL);
            case TNT -> new ItemStack(Items.TNT);
            case BED -> blow.used();
            case RESPAWN_ANCHOR -> blow.used() != null ? blow.used() : new ItemStack(Items.RESPAWN_ANCHOR);
            case CREEPER, SUMMON, ENVIRONMENT -> null;
        };
        return item != null && !item.isEmpty() ? item : attacker.getMainHandItem();
    }
}
