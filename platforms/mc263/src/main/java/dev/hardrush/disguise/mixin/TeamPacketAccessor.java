package dev.hardrush.disguise.mixin;

import java.util.Collection;
import java.util.Optional;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Copies a vanilla team packet with a different member list, leaving the shared original untouched. */
@Mixin(ClientboundSetPlayerTeamPacket.class)
public interface TeamPacketAccessor {
    @Accessor("method")
    int hardrush$method();

    @Invoker("<init>")
    static ClientboundSetPlayerTeamPacket hardrush$create(String name, int method,
            Optional<ClientboundSetPlayerTeamPacket.Parameters> parameters, Collection<String> players) {
        throw new AssertionError();
    }
}
