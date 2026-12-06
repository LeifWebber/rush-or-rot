package dev.hardrush.world.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.hardrush.world.LobbyLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * In a lobby dimension every mob may be made in peaceful: a builder's spawn egg or summon in a peaceful draft, and
 * installing the hostile mobs a pack carries into the new, peaceful camp ({@code PackPlacer}). Natural spawning stays
 * off there (peaceful spawns no monsters; {@code spawn_mobs} is off), and so do a spawner's monsters, whose own rules
 * ask for more than peaceful. {@link LobbyMobsMixin} keeps them there.
 */
// TODO: [Refactor] 26.3's EntityType.canSpawn is the peaceful check of EntityType.create, which spawn eggs, /summon and
// loading an entity from a structure go through. After a Minecraft upgrade check that it still is.
@Mixin(EntityType.class)
public abstract class LobbyEntityTypeMixin {
    @ModifyExpressionValue(method = "canSpawn", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityType;isAllowedInPeaceful()Z"))
    private boolean hardrush$peacefulLobby(boolean allowed, @Local(argsOnly = true) Level level) {
        return allowed || level instanceof LobbyLevel;
    }
}
