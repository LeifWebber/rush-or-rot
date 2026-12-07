package dev.hardrush.replay.mixin;

import net.casual.arcade.replay.io.writer.flashback.FlashbackChunkedWriter;
import net.casual.arcade.replay.util.flashback.FlashbackMeta;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The Flashback metadata a recording keeps in memory and writes out as {@code metadata.json} at the end of every chunk.
 * Applied only by {@link dev.hardrush.replay.ReplayMixinPlugin}.
 */
@Mixin(FlashbackChunkedWriter.class)
public interface FlashbackChunkedWriterAccessor {
    // TODO: [Refactor] An internal field of Arcade Replay, pinned to ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY. Once
    // upstream lets a recorder name its Flashback replay (GitHub issue #157), use that instead.
    @Accessor("meta")
    void hardrush$setMeta(FlashbackMeta meta);
}
