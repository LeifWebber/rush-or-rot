package dev.rushorrot.world.mixin;

import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Vanilla's {@code save} promotes pending tickets first; {@link dev.rushorrot.world.CheckpointFlush#waiting} does the same. */
@Mixin(ServerChunkCache.class)
public interface ServerChunkCacheInvoker {
    @Invoker("runDistanceManagerUpdates") boolean ror$runDistanceManagerUpdates();
}
