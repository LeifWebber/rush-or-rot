package dev.rushorrot.revival.mixin;

import dev.rushorrot.revival.DeedTracking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 和猪灵交易过 (docs/plan/复生补给解锁与商人对话.md 1.1): an adult piglin takes a player's gold ingot, its bartering
 * currency ({@code PiglinAi.BARTERING_ITEM}), either way 26.3 lets it. {@code mobInteract} answers SUCCESS only when
 * {@code canAdmire} held (adult, not admiring already, the held stack the currency) and it took one from the hand;
 * {@code pickUpItem} is the piglin picking up a dropped stack, which it always admires when it is gold.
 *
 *
 * <p>TODO: [Refactor] Dropped stacks merge whoever threw them (26.3 {@code ItemEntity.tryToMerge} compares only the
 * pickup target and the stacks), and the merged entity keeps the thrower of the larger stack. Gold two players threw
 * onto one spot is therefore recorded for one of them only, and gold thrown onto a larger ownerless stack for nobody.
 * Nobody is ever recorded without having thrown gold a piglin took, and the player left out is recorded the next time
 * a piglin takes gold of its own, so this is left as it is. Recording everyone would take remembering each merged
 * stack's throwers on the item entity (a mixin on {@code ItemEntity.merge}) and crediting them all here.
 */
@Mixin(PiglinAi.class)
public abstract class DeedPiglinMixin {
    @Inject(method = "mobInteract", at = @At("RETURN"))
    private static void ror$handed(ServerLevel level, Piglin body, Player player, InteractionHand hand,
                                   CallbackInfoReturnable<InteractionResult> ci) {
        if (ci.getReturnValue() == InteractionResult.SUCCESS && player instanceof ServerPlayer giver) DeedTracking.bartered(giver);
    }

    /** At HEAD, before the stack is split or discarded: the thrower is still on the item entity. */
    @Inject(method = "pickUpItem", at = @At("HEAD"))
    private static void ror$picked(ServerLevel level, Piglin body, ItemEntity item, CallbackInfo ci) {
        if (body.isAdult() && item.getItem().is(PiglinAi.BARTERING_ITEM) && item.getOwner() instanceof ServerPlayer giver)
            DeedTracking.bartered(giver);
    }
}
