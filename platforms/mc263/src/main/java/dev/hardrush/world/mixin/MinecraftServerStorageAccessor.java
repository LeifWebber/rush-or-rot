package dev.hardrush.world.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The world's storage, which a draft's template layer hands its superclass; see {@code DraftTemplates}. */
@Mixin(MinecraftServer.class)
public interface MinecraftServerStorageAccessor {
    @Accessor("storageSource") LevelStorageSource.LevelStorageAccess hardrush$storage();
}
