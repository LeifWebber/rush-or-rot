package dev.rushorrot.gametest;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.MinecraftServer;

/**
 * What a client-bound game packet says on the wire, for comparing packets that have no {@code equals} of their own: two
 * packets a client cannot tell apart encode to the same bytes.
 */
public final class PacketBytes {
    private PacketBytes() {}

    /** The encoding of {@code packet}, one hexadecimal string per packet, a bundle's packets in order. */
    public static List<String> of(MinecraftServer server, Packet<?> packet) {
        var protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess()));
        var encoded = new ArrayList<String>();
        if (packet instanceof ClientboundBundlePacket bundle) {
            for (var child : bundle.subPackets()) encoded.addAll(of(server, child));
            return encoded;
        }
        var buffer = Unpooled.buffer();
        try {
            @SuppressWarnings("unchecked") var game = (Packet<? super ClientGamePacketListener>) packet;
            protocol.codec().encode(buffer, game);
            var bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            encoded.add(HexFormat.of().formatHex(bytes));
        } finally { buffer.release(); }
        return encoded;
    }
}
