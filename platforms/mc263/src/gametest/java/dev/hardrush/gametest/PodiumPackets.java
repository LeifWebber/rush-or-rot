package dev.hardrush.gametest;

import dev.hardrush.lobby.LobbyInteractions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.scores.TeamColor;

/** The camp podium as one fixture client sees it: only packets, as the models never exist in the world. */
final class PodiumPackets {
    private PodiumPackets() {}

    /** Every podium entity this connection currently shows. */
    static List<Integer> view(ServerPlayer player) {
        return LobbyInteractions.get(player.level().getServer()).orElseThrow().podium().view(player);
    }

    /** The podium's spawn packets of {@code type} that this client still shows. */
    static List<ClientboundAddEntityPacket> shown(ServerPlayer player, TestClient client, EntityType<?> type) {
        var ids = view(player);
        return client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getType() == type && ids.contains(p.getId())).toList();
    }

    static List<ClientboundAddEntityPacket> models(ServerPlayer player, TestClient client) { return shown(player, client, EntityTypes.MANNEQUIN); }

    /** Every synced value this client was sent for entity {@code id}, oldest first. */
    static List<Object> data(TestClient client, int id) {
        return client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                .flatMap(p -> p.packedItems().stream()).<Object>map(SynchedEntityData.DataValue::value).toList();
    }

    /** The words among the synced values of the shown model of {@code champion}: its name and the line under it. */
    static List<String> texts(ServerPlayer player, TestClient client, UUID champion) {
        var model = models(player, client).stream().filter(p -> profile(client, p.getId()).map(champion::equals).orElse(false)).findFirst();
        if (model.isEmpty()) return List.of();
        var out = new ArrayList<String>();
        for (var value : data(client, model.get().getId())) {
            if (value instanceof Optional<?> optional && optional.orElse(null) instanceof Component text) out.add(text.getString());
            if (value instanceof Component text) out.add(text.getString());
        }
        return out;
    }

    /** The player whose skin model {@code id} was last sent with. */
    static Optional<UUID> profile(TestClient client, int id) {
        return data(client, id).stream().filter(v -> v instanceof ResolvableProfile)
                .map(v -> ((ResolvableProfile) v).partialProfile().id()).reduce((x, y) -> y);
    }

    /** Whether model {@code id}'s last shared flags sent to this client have the glow bit on. */
    static boolean glowing(TestClient client, int id) {
        return client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                .flatMap(p -> p.packedItems().stream()).filter(v -> v.id() == 0 && v.value() instanceof Byte)
                .map(v -> ((Byte) v.value() & 1 << 6) != 0).reduce((x, y) -> y).orElse(false);
    }

    /** The colour of the team {@code entity} was last put in on this client, if that team still stands. */
    static Optional<TeamColor> teamColor(TestClient client, UUID entity) {
        var entry = entity.toString();
        Optional<TeamColor> color = Optional.empty();
        String team = null;
        for (var p : client.packets(ClientboundSetPlayerTeamPacket.class)) {
            if (p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD && p.getPlayers().contains(entry)) {
                team = p.getName();
                color = p.getParameters().flatMap(ClientboundSetPlayerTeamPacket.Parameters::color);
            } else if (p.getName().equals(team) && p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE) {
                team = null; color = Optional.empty();
            }
        }
        return team == null ? Optional.empty() : color;
    }

    /** The name of every team ever added on this client that holds {@code entity}. */
    static List<String> teams(TestClient client, UUID entity) {
        return client.packets(ClientboundSetPlayerTeamPacket.class).stream()
                .filter(p -> p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD && p.getPlayers().contains(entity.toString()))
                .map(ClientboundSetPlayerTeamPacket::getName).toList();
    }

    /** Whether a team named {@code name} was taken back on this client. */
    static boolean removed(TestClient client, String name) {
        return client.packets(ClientboundSetPlayerTeamPacket.class).stream()
                .anyMatch(p -> p.getName().equals(name) && p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE);
    }

    /** Whether this client was ever told to turn model {@code id}'s head, or to tilt it. */
    static boolean turned(TestClient client, int id) {
        return client.packets(ClientboundRotateHeadPacket.class).stream().anyMatch(p -> field(ClientboundRotateHeadPacket.class, p) == id)
                || client.packets(ClientboundMoveEntityPacket.class).stream().anyMatch(p -> field(ClientboundMoveEntityPacket.class, p) == id);
    }

    /** The entity ID these packets keep private. */
    private static int field(Class<?> owner, Object packet) {
        try {
            var field = owner.getDeclaredField("entityId");
            field.setAccessible(true);
            return field.getInt(packet);
        } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }

    static List<com.mojang.datafixers.util.Pair<EquipmentSlot, ItemStack>> worn(TestClient client, int id) {
        return client.packets(ClientboundSetEquipmentPacket.class).stream().filter(p -> p.getEntity() == id)
                .flatMap(p -> p.getSlots().stream()).toList();
    }
}
