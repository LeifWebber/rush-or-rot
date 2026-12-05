package dev.hardrush.replay.mixin;

import dev.hardrush.replay.ReplayTimeline;
import java.util.HashMap;
import net.casual.arcade.replay.io.writer.flashback.FlashbackChunkedWriter;
import net.casual.arcade.replay.util.flashback.FlashbackMarker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Where a Flashback recording files a marker in its metadata, by tick: a second marker at a tick that has one already is
 * joined with it ({@link ReplayTimeline#merged}) instead of replacing it. The tick is the writer's own, read on its
 * writer thread when the marker is filed, so only here is it certain which markers share one. Applied only by
 * {@link dev.hardrush.replay.ReplayMixinPlugin}; runs on the recording's writer thread, as the method does.
 */
@Mixin(FlashbackChunkedWriter.class)
public abstract class FlashbackMarkerMergeMixin {
    @Shadow @Final private HashMap<String, FlashbackMarker> markers;

    // TODO: [Refactor] This hooks an internal method and field of Arcade Replay (ServerReplay's recorder library); it is
    // pinned to ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY, and every upgrade must check that markers are still kept in this
    // map keyed by the tick's string. Once upstream keeps every marker of a tick (GitHub issue #157), drop this.
    @Inject(method = "addMarker(ILjava/lang/String;ILnet/casual/arcade/replay/util/flashback/FlashbackMarker$Location;)V",
            at = @At("HEAD"), cancellable = true, require = 1)
    private void hardrush$joinMarkersOfOneTick(int ticks, String name, int color, FlashbackMarker.Location location, CallbackInfo ci) {
        var key = String.valueOf(ticks);
        var earlier = markers.get(key);
        if (earlier == null) return;
        markers.put(key, ReplayTimeline.merged(earlier, name, color, location));
        ci.cancel();
    }
}
