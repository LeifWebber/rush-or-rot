package dev.hardrush.lobby;

import com.mojang.datafixers.util.Pair;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.world.mixin.MannequinAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Packet-only player statues for the camp's booths ({@link PacketBooth}): a mannequin in a recorded skin, standing still on a plan
 * point, never added to the world. What it says floats over it on a {@link BoothPlaque}; the mannequin's own name tag
 * and the line under it stay off. Each viewer gets their own entity IDs.
 */
final class CampMannequins {
    /** The worn slots, in {@link dev.hardrush.core.record.FinisherLook}'s order. */
    static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND);
    // Uses vanilla's shared monotonic entity allocator, like the other packet-only camp models.
    private static int lastNativeId = -1;

    private CampMannequins() {}

    /**
     * A statue on {@code point}, facing its yaw with its head tilted by {@code pitch} (negative looks up, as for a
     * player); {@code gear} holds one stack per {@link #SLOTS} entry.
     */
    static Mannequin statue(Level level, Point point, float pitch, ResolvableProfile profile, List<ItemStack> gear) {
        var model = new Mannequin(EntityTypes.MANNEQUIN, level);
        claim(model);
        model.setPos(LobbyWorld.position(point));
        model.setYRot(point.yaw()); model.setYHeadRot(point.yaw()); model.setYBodyRot(point.yaw());
        model.setXRot(pitch);
        model.setNoGravity(true); model.setSilent(true);
        model.setComponent(DataComponents.PROFILE, profile);
        quiet(model);
        for (int i = 0; i < SLOTS.size(); i++) model.setItemSlot(SLOTS.get(i), gear.get(i).copy());
        return model;
    }

    /**
     * Turns off a model's own words: without a custom name a vanilla client draws no name tag, and without this it
     * still draws the default "Mannequin" line where a description would go.
     */
    static void quiet(Mannequin model) { ((MannequinAccessor) model).hardrush$setHideDescription(true); }

    /** Takes the next native entity ID for a packet-only entity just made. */
    static void claim(Entity entity) {
        if (entity.getId() <= lastNativeId) throw new IllegalStateException("Native entity IDs exhausted; restart required");
        lastNativeId = entity.getId();
    }

    /** Sends a client everything it needs to draw {@code entity} ({@link #pairing}); a later restyle sends only what it changes. */
    static void spawn(Entity entity, Consumer<Packet<? super ClientGamePacketListener>> send) {
        pairing(entity, send);
        entity.getEntityData().packDirty(); // Everything is sent.
    }

    /**
     * Everything a client needs to draw {@code entity} as it is now: the spawn, its non-default data and what a mannequin
     * wears. Only reads the entity.
     */
    static void pairing(Entity entity, Consumer<? super Packet<? super ClientGamePacketListener>> send) {
        // Not the (entity, data, BlockPos) form: that one sends the block's integer corner, meant for hanging entities.
        send.accept(new ClientboundAddEntityPacket(entity.getId(), entity.getUUID(), entity.getX(), entity.getY(), entity.getZ(),
                entity.getXRot(), entity.getYRot(), entity.getType(), 0, Vec3.ZERO, entity.getYHeadRot()));
        var values = entity.getEntityData().getNonDefaultValues();
        if (values != null) send.accept(new ClientboundSetEntityDataPacket(entity.getId(), values));
        if (entity instanceof Mannequin model) {
            var worn = new ArrayList<Pair<EquipmentSlot, ItemStack>>();
            for (var slot : SLOTS) if (!model.getItemBySlot(slot).isEmpty()) worn.add(Pair.of(slot, model.getItemBySlot(slot).copy()));
            if (!worn.isEmpty()) send.accept(new ClientboundSetEquipmentPacket(model.getId(), worn));
        }
    }
}
