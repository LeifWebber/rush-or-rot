package dev.hardrush.record;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.hardrush.combat.CombatRuntime;
import dev.hardrush.core.combat.CombatEvent;
import dev.hardrush.core.record.WinnerLook;
import dev.hardrush.lobby.DisplayItems;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.HolderLookup;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How the winner looked at the final blow on the first dragon: the six equipment slots and the item that struck it,
 * each a display copy ({@link DisplayItems#displayCopy}) that keeps only its looks. Encoded as the opaque payload of a
 * {@link WinnerLook}; the podium (#16) reads it back with {@link #decode}.
 *
 * @param slots the worn and held items by slot; a slot left out is empty
 * @param lethal what dealt the final blow, empty when unknown
 */
public record WinnerGear(Map<EquipmentSlot, ItemStack> slots, ItemStack lethal) {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-winner-gear");
    public static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND);
    private static final int FORMAT = 1;

    public WinnerGear {
        var kept = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
        slots.forEach((slot, item) -> { if (SLOTS.contains(slot) && !item.isEmpty()) kept.put(slot, item); });
        slots = java.util.Collections.unmodifiableMap(kept);
        lethal = lethal == null ? ItemStack.EMPTY : lethal;
    }

    /** What {@code slot} shows; empty when nothing is there. */
    public ItemStack worn(EquipmentSlot slot) { return slots.getOrDefault(slot, ItemStack.EMPTY); }

    /**
     * The look of the human behind {@code event}, a lethal hit on the first dragon, called from the combat event consumer
     * while {@link CombatRuntime#observedSource()} still holds its native damage. Empty unless the hit is a human's and
     * that player is online; never throws, since a round is never held up by how its winner looked.
     */
    public static Optional<WinnerLook> capture(MinecraftServer server, CombatEvent event) {
        try {
            if (event.attribution() != CombatEvent.Attribution.HUMAN || event.origin().isEmpty()) return Optional.empty();
            var origin = event.origin().orElseThrow();
            var player = server.getPlayerList().getPlayer(origin.actor().playerId());
            if (player == null) return Optional.empty();
            var slots = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
            for (var slot : SLOTS) {
                var worn = player.getItemBySlot(slot);
                if (!worn.isEmpty()) slots.put(slot, DisplayItems.displayCopy(worn));
            }
            var lethal = lethalItem(player, origin.kind(), CombatRuntime.observedSource().orElse(null));
            var gear = new WinnerGear(slots, lethal.isEmpty() ? ItemStack.EMPTY : DisplayItems.displayCopy(lethal));
            var payload = gear.encode(server.registryAccess());
            if (payload.getBytes(StandardCharsets.UTF_8).length > WinnerLook.MAX_PAYLOAD_BYTES) {
                LOGGER.warn("The look of winner {} is too large to keep ({} bytes)", player.getUUID(),
                        payload.getBytes(StandardCharsets.UTF_8).length);
                return Optional.empty();
            }
            return Optional.of(new WinnerLook(player.getUUID(), payload));
        } catch (RuntimeException error) {
            LOGGER.error("The look of the winner behind {} cannot be kept", event.eventId(), error);
            return Optional.empty();
        }
    }

    /**
     * The item that dealt the blow: the bed or anchor that blew up, the crystal or TNT; otherwise the weapon the damage
     * names (a melee hit's main hand, the bow, crossbow or trident behind a projectile), then the main hand.
     */
    static ItemStack lethalItem(ServerPlayer player, dev.hardrush.core.api.DamagePort.AttackKind kind, DamageSource source) {
        switch (kind) {
            case BED -> { var bed = CombatRuntime.usedBlock(); if (bed.isPresent()) return new ItemStack(bed.orElseThrow()); }
            case RESPAWN_ANCHOR -> { return new ItemStack(Items.RESPAWN_ANCHOR); }
            case END_CRYSTAL -> { return new ItemStack(Items.END_CRYSTAL); }
            case TNT -> { return new ItemStack(Items.TNT); }
            default -> {}
        }
        var weapon = source == null ? null : source.getWeaponItem();
        if (weapon != null && !weapon.isEmpty()) return weapon;
        return player.getMainHandItem();
    }

    /** The payload of a {@link WinnerLook}: JSON with each slot and the lethal item, empty ones as empty items. */
    public String encode(HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var json = new JsonObject();
        json.addProperty("format", FORMAT);
        var worn = new JsonObject();
        for (var slot : SLOTS) worn.add(slot.getSerializedName(), ItemStack.OPTIONAL_CODEC.encodeStart(ops, worn(slot)).getOrThrow());
        json.add("slots", worn);
        json.add("lethal", ItemStack.OPTIONAL_CODEC.encodeStart(ops, lethal).getOrThrow());
        return json.toString();
    }

    /**
     * The gear a {@link WinnerLook} payload holds; empty when it cannot be read at all. An item that no longer exists
     * (a removed registry entry) reads as empty, leaving the rest.
     */
    public static Optional<WinnerGear> decode(String payload, HolderLookup.Provider registries) {
        try {
            var json = JsonParser.parseString(payload).getAsJsonObject();
            if (!json.has("format") || json.get("format").getAsInt() != FORMAT) return Optional.empty();
            var ops = registries.createSerializationContext(JsonOps.INSTANCE);
            var worn = json.getAsJsonObject("slots");
            var slots = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
            for (var slot : SLOTS) {
                if (worn == null || !worn.has(slot.getSerializedName())) continue;
                slots.put(slot, ItemStack.OPTIONAL_CODEC.parse(ops, worn.get(slot.getSerializedName())).result().orElse(ItemStack.EMPTY));
            }
            var lethal = json.has("lethal")
                    ? ItemStack.OPTIONAL_CODEC.parse(ops, json.get("lethal")).result().orElse(ItemStack.EMPTY) : ItemStack.EMPTY;
            return Optional.of(new WinnerGear(slots, lethal));
        } catch (RuntimeException error) {
            LOGGER.warn("A winner's look cannot be read", error);
            return Optional.empty();
        }
    }
}
