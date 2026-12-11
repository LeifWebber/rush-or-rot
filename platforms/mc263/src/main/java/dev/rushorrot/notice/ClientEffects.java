package dev.rushorrot.notice;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityEvent;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.DeathProtection;
import net.minecraft.world.phys.Vec3;

/** Native client effects one player alone is shown; the server's world and inventories never change for them. */
public final class ClientEffects {
    private ClientEffects() {}

    /**
     * The native totem pop, seen by this player alone, showing {@code shown} spinning across the screen: for entity
     * event 35 the client shows whichever held item protects from death. It is handed a copy in the off hand, which a
     * hotbar switch on its way cannot change, and gets its own back at once; the pop keeps the copy. The pop's own sound
     * is stopped, so the caller plays the one it means. False, and nothing is sent, while {@link #canTotemPop} is false.
     */
    public static boolean totemPop(ServerPlayer player, ItemStack shown) {
        if (!canTotemPop(player)) return false;
        var copy = shown.copy();
        copy.set(DataComponents.DEATH_PROTECTION, DeathProtection.TOTEM_OF_UNDYING);
        player.connection.send(new ClientboundSetPlayerInventoryPacket(Inventory.SLOT_OFFHAND, copy));
        player.connection.send(new ClientboundEntityEventPacket(player, EntityEvent.PROTECTED_FROM_DEATH));
        player.connection.send(new ClientboundSetPlayerInventoryPacket(Inventory.SLOT_OFFHAND, player.getOffhandItem().copy()));
        player.connection.send(new ClientboundStopSoundPacket(SoundEvents.TOTEM_USE.location(), null));
        return true;
    }

    /**
     * Whether {@link #totemPop} can show its item now: not while the main hand holds an item that protects from death
     * (a totem of undying), since the client asks the main hand first and would show that item instead.
     */
    public static boolean canTotemPop(ServerPlayer player) {
        return !player.getMainHandItem().has(DataComponents.DEATH_PROTECTION);
    }

    /** A sound only {@code player} hears, where they stand. */
    public static void sound(ServerPlayer player, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch) {
        player.connection.send(new ClientboundSoundPacket(sound, source, player.getX(), player.getY(), player.getZ(),
                volume, pitch, player.getRandom().nextLong()));
    }

    /**
     * A registered sound heard from {@code at}, by this player alone, however far: the client places and fades it as its
     * own (a volume above 1 only widens how far it carries), so the player hears which way it is.
     */
    public static void soundAt(ServerPlayer player, SoundEvent sound, SoundSource source, Vec3 at, float volume, float pitch) {
        player.connection.send(new ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source, at.x, at.y, at.z,
                volume, pitch, player.getRandom().nextLong()));
    }

    /** {@link #sound(ServerPlayer, Holder, SoundSource, float, float)} for a registered sound event. */
    public static void sound(ServerPlayer player, SoundEvent sound, SoundSource source, float volume, float pitch) {
        sound(player, BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source, volume, pitch);
    }

    /**
     * A lightning bolt only the receiver is sent, where {@code bolt} stands. The client draws it, plays its thunder and
     * discards it on its own ({@code LightningBolt.tick}); fire and damage are the server's side of a bolt, and this one
     * never exists there. The bolt is never added to a level: it only lends its fresh entity id.
     */
    public static Packet<? super ClientGamePacketListener> lightning(LightningBolt bolt) {
        return new ClientboundAddEntityPacket(bolt.getId(), bolt.getUUID(), bolt.getX(), bolt.getY(), bolt.getZ(),
                0, 0, bolt.getType(), 0, Vec3.ZERO, 0);
    }

    /** {@link #lightning(LightningBolt)} at {@code at}, sent to {@code observer} at once. */
    public static void lightning(ServerPlayer observer, Vec3 at) {
        var bolt = new LightningBolt(EntityTypes.LIGHTNING_BOLT, observer.level());
        bolt.setPos(at);
        observer.connection.send(lightning(bolt));
    }
}
