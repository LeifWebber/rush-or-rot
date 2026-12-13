package dev.rushorrot.lobby;

import com.mojang.datafixers.util.Pair;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The head of its chosen role on every camp monster, as seen by everyone else in the camp world (docs/plan/营地替身.md
 * §1, §8): a zombie head, a skeleton skull or a creeper head. Only the outbound equipment is rewritten: the real helmet
 * slot keeps whatever the monster wears (a vault helmet it takes into its next sortie), and the monster itself sees its
 * real helmet everywhere. Workshops and drafts show nothing.
 */
public final class CampHeads {
    /** One camp monster and the head it is shown wearing. */
    private record Worn(ServerPlayer subject, ItemStack head) {}

    /** Entity id to the head its camp monster is shown wearing. Replaced whole once a tick, never mutated. */
    private static volatile Map<Integer, Worn> worn = Map.of();

    private CampHeads() {}

    /** The head a camp monster of {@code role} wears. */
    static Item head(MonsterRole role) {
        return switch (role) {
            case ZOMBIE -> Items.ZOMBIE_HEAD;
            case SKELETON -> Items.SKELETON_SKULL;
            case CREEPER -> Items.CREEPER_HEAD;
        };
    }

    /** Finds every camp monster in the camp world and tells trackers of any whose head changed. Server thread. */
    static void tick(MinecraftServer server) {
        var participants = RoundRuntime.snapshot(server).map(snapshot -> snapshot.participants()).orElse(Map.of());
        var before = worn;
        var next = new HashMap<Integer, Worn>();
        if (!participants.isEmpty()) for (var player : server.getPlayerList().getPlayers()) {
            if (player.isSpectator() || !(player.level() instanceof ServerLevel level) || !LobbyWorld.isLobby(level)) continue;
            var participant = participants.get(player.getUUID());
            if (participant == null || participant.role() != ParticipantRole.MONSTER_LOBBY) continue;
            var item = head(participant.monsterRole());
            var kept = before.get(player.getId());
            next.put(player.getId(), kept != null && kept.subject() == player && kept.head().is(item)
                    ? kept : new Worn(player, new ItemStack(item)));
        }
        update(next);
    }

    /** Clears every head; trackers are shown the real helmets again. Server thread. */
    static void close() {
        update(Map.of());
    }

    /**
     * Swaps in {@code next} and sends every head that came, changed or went to the subject's trackers: the packet holds
     * the real helmet slot ({@link ItemStack#EMPTY} when bare) and passes through {@link #rewrite} like any other, so a
     * camp viewer sees the head and anyone else, the subject among them, the real helmet.
     */
    private static void update(Map<Integer, Worn> next) {
        var before = worn;
        if (before.equals(next)) return;
        worn = Map.copyOf(next);
        var changed = new LinkedHashSet<ServerPlayer>();
        for (var entry : before.entrySet()) if (!entry.getValue().equals(next.get(entry.getKey()))) changed.add(entry.getValue().subject());
        for (var entry : next.entrySet()) if (!entry.getValue().equals(before.get(entry.getKey()))) changed.add(entry.getValue().subject());
        for (var subject : changed) {
            if (subject.isRemoved()) continue;
            var packet = new ClientboundSetEquipmentPacket(subject.getId(),
                    List.of(Pair.of(EquipmentSlot.HEAD, subject.getItemBySlot(EquipmentSlot.HEAD).copy())));
            for (var tracker : PlayerLookup.tracking(subject)) tracker.connection.send(packet);
        }
    }

    /**
     * The outbound part, for every packet a game connection sends: a camp monster's equipment shown to anyone else in
     * the camp world wears its head, added when the packet has no helmet; a pairing bundle that brings no equipment for
     * it at all (vanilla pairs only the filled slots) gets a helmet-only packet after it. Never mutates the shared packet
     * and returns it as it is when nothing changes. Any thread.
     */
    public static Packet<?> rewrite(ServerPlayer observer, Packet<?> packet) {
        if (packet instanceof ClientboundBundlePacket bundle) return bundle(observer, bundle);
        if (packet instanceof ClientboundSetEquipmentPacket equipment) {
            var shown = shownTo(observer, equipment.getEntity());
            if (shown != null) return wear(equipment, shown.head());
        }
        return packet;
    }

    /** The head {@code observer} is shown on entity {@code id}, if any: never on itself, only beside it in the camp world. */
    private static Worn shownTo(ServerPlayer observer, int id) {
        var shown = worn.get(id);
        if (shown == null || shown.subject() == observer) return null;
        var level = observer.level();
        return shown.subject().level() == level && level instanceof ServerLevel world && LobbyWorld.isLobby(world) ? shown : null;
    }

    private static Packet<?> bundle(ServerPlayer observer, ClientboundBundlePacket bundle) {
        // Every connection's every bundle passes here: leave it untouched unless a camp monster is shown somewhere.
        if (worn.isEmpty()) return bundle;
        var paired = new LinkedHashSet<Integer>();
        var children = new ArrayList<Packet<? super ClientGamePacketListener>>();
        boolean changed = false;
        for (var child : bundle.subPackets()) {
            if (child instanceof ClientboundAddEntityPacket spawn && shownTo(observer, spawn.getId()) != null) paired.add(spawn.getId());
            if (child instanceof ClientboundSetEquipmentPacket equipment) paired.remove(equipment.getEntity());
            var replacement = rewrite(observer, child);
            changed |= replacement != child;
            children.add(game(replacement));
        }
        for (int id : paired) {
            var shown = shownTo(observer, id);
            if (shown == null) continue;
            children.add(new ClientboundSetEquipmentPacket(id, List.of(Pair.of(EquipmentSlot.HEAD, shown.head().copy()))));
            changed = true;
        }
        return changed ? new ClientboundBundlePacket(children) : bundle;
    }

    /** The equipment with its helmet replaced by {@code head}, or added when it has none. */
    private static ClientboundSetEquipmentPacket wear(ClientboundSetEquipmentPacket equipment, ItemStack head) {
        var slots = new ArrayList<Pair<EquipmentSlot, ItemStack>>(equipment.getSlots().size() + 1);
        boolean found = false;
        for (var slot : equipment.getSlots()) {
            if (slot.getFirst() == EquipmentSlot.HEAD) {
                slots.add(Pair.of(EquipmentSlot.HEAD, head.copy()));
                found = true;
            } else slots.add(slot);
        }
        if (!found) slots.add(Pair.of(EquipmentSlot.HEAD, head.copy()));
        return new ClientboundSetEquipmentPacket(equipment.getEntity(), slots);
    }

    @SuppressWarnings("unchecked")
    private static Packet<? super ClientGamePacketListener> game(Packet<?> packet) {
        return (Packet<? super ClientGamePacketListener>) packet;
    }
}
