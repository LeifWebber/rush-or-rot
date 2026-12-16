package dev.rushorrot.fortress.mixin;

import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.SpawnData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a spawner will spawn next: vanilla's fortress spawner sets it to a blaze ({@code BaseSpawner.setEntityId}). */
@Mixin(BaseSpawner.class)
public interface BaseSpawnerAccessor {
    @Accessor("nextSpawnData") SpawnData ror$nextSpawnData();
}
