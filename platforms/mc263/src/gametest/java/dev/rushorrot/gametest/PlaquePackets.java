package dev.rushorrot.gametest;

import java.util.Arrays;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import org.joml.Vector3f;

/** A booth plaque as one fixture client reads it: only packets, as plaques never exist in the world. */
final class PlaquePackets {
    private PlaquePackets() {}

    /** Every text plaque {@code id} was sent, oldest first. */
    static List<String> texts(TestClient client, int id) {
        return client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value)
                .filter(v -> v instanceof Component).map(v -> ((Component) v).getString()).toList();
    }

    /** The lines plaque {@code id} reads on this client now; empty before it was sent any. */
    static List<String> lines(TestClient client, int id) {
        var texts = texts(client, id);
        return texts.isEmpty() ? List.of() : Arrays.asList(texts.getLast().split("\n", -1));
    }

    /**
     * How far plaque {@code id} is lifted over its foot now: the translation of its last transformation. Its scale is
     * never sent (it stays at the default), so every vector sent is the translation.
     */
    static float lift(TestClient client, int id) {
        return client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value)
                .filter(v -> v instanceof Vector3f).map(v -> ((Vector3f) v).y()).reduce((x, y) -> y).orElse(0f);
    }
}
