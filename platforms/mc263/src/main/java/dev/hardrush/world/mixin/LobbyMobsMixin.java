package dev.hardrush.world.mixin;

import dev.hardrush.world.LobbyLevel;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A mob in a lobby dimension (the camp, a workshop draft, a pack being installed) stays where it was put: peaceful does
 * not take a hostile one away, and none despawns for want of a player near. A pack carries the mobs its builders
 * placed (TileSanitizer.MOBS), and the camp is peaceful and empty while everyone plays the round. Peaceful still keeps
 * them from taking a player for a target (vanilla {@code LivingEntity.canAttack}); {@link LobbyEntityTypeMixin} lets a
 * builder place them there.
 */
// TODO: [Refactor] 26.3's Mob.checkDespawn holds both the peaceful removal and the distance despawn; only the wither and
// the ender dragon override it, and neither goes into a pack. After a Minecraft upgrade check that it is still the one
// place either happens.
@Mixin(Mob.class)
public abstract class LobbyMobsMixin {
    @Inject(method = "checkDespawn", at = @At("HEAD"), cancellable = true)
    private void hardrush$staysInLobby(CallbackInfo ci) {
        if (((Mob) (Object) this).level() instanceof LobbyLevel) ci.cancel();
    }
}
