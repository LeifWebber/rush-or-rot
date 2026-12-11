package dev.rushorrot.monster.mixin;

import dev.rushorrot.monster.MonsterMounts;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.nautilus.AbstractNautilus;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A monster's horse or nautilus opens no inventory screen (docs/plan/骑兵形态.md §4): its saddle stays on. Both ways in
 * end here, the rider's inventory key ({@code ServerGamePacketListenerImpl.handlePlayerCommand}, {@code OPEN_INVENTORY})
 * and a sneaking right-click ({@code AbstractHorse/AbstractNautilus.mobInteract}), so neither the rider nor anyone else
 * can take the saddle off. A camel (and so a husk horseman's camel husk) opens its own screen
 * ({@code Camel.openCustomInventoryScreen} overrides the horse's without calling it), so it is guarded the same way.
 */
@Mixin({AbstractHorse.class, Camel.class, AbstractNautilus.class})
public abstract class MonsterMountInventoryMixin {
    @Inject(method = "openCustomInventoryScreen", at = @At("HEAD"), cancellable = true)
    private void guarded(Player player, CallbackInfo callback) {
        if (MonsterMounts.guarded((Entity) (Object) this)) callback.cancel();
    }
}
