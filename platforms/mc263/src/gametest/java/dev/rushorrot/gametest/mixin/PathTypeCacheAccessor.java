package dev.rushorrot.gametest.mixin;

import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Test artifact only: {@link dev.rushorrot.gametest.TestArenas} empties the level's path type cache when a stretch is reused. */
@Mixin(PathTypeCache.class)
public interface PathTypeCacheAccessor {
    @Accessor("pathTypes") PathType[] ror$pathTypes();
}
