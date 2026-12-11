package dev.rushorrot.monster.mixin;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.revival.RevivalTotems;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ItemEntity.class)
public abstract class MonsterPickupMixin {
    @Inject(method="playerTouch", at=@At("HEAD"), cancellable=true)
    private void noPickup(Player player, CallbackInfo callback) {
        var stack = ((ItemEntity)(Object)this).getItem();
        // A floor revival totem is judged by TotemDrops alone (TotemPickupMixin): cancelling it here first, at the same
        // HEAD, would keep that judgement from running at all.
        if (RevivalTotems.is(stack)) return;
        if (player instanceof net.minecraft.server.level.ServerPlayer owner && MonsterRoles.isMonster(owner)
                && (!owner.isAlive() || !dev.rushorrot.monster.MonsterRoundRuntime.canAct(owner)
                || dev.rushorrot.monster.MonsterItems.bound(stack))) callback.cancel();
    }
    @Inject(method="playerTouch", at=@At("RETURN"))
    private void refreshEquipment(Player player, CallbackInfo callback) {
        if (player instanceof net.minecraft.server.level.ServerPlayer owner && MonsterRoles.isMonster(owner)) MonsterRoles.repairLoadout(owner);
    }
}
