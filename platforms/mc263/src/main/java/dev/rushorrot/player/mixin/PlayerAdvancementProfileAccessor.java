package dev.rushorrot.player.mixin;

import java.util.Map;
import java.util.Set;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.server.PlayerAdvancements;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PlayerAdvancements.class)
public interface PlayerAdvancementProfileAccessor {
    @Accessor("progress") Map<AdvancementHolder, AdvancementProgress> ror$progress();
    @Accessor("visible") Set<AdvancementHolder> ror$visible();
    @Accessor("progressChanged") Set<AdvancementHolder> ror$progressChanged();
    @Accessor("rootsToUpdate") Set<AdvancementNode> ror$rootsToUpdate();
    @Accessor("isFirstPacket") void ror$firstPacket(boolean first);
    @Invoker("markForVisibilityUpdate") void ror$markVisibility(AdvancementHolder holder);
    @Invoker("registerListeners") void ror$registerListeners(AdvancementHolder holder);
}
