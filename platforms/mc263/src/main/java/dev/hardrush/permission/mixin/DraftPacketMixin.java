package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.hardrush.notice.Notices;
import dev.hardrush.permission.DraftCommandScope;
import dev.hardrush.permission.HardRushPermissions;
import dev.hardrush.permission.WorkshopGrant;
import net.minecraft.network.protocol.game.ServerboundTestInstanceBlockActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Packets vanilla opens to 2 levels whose effect is not the draft's: the server's difficulty and its lock (the draft's
 * own difficulty is {@code /difficulty}'s), the game rule screen (it sets any rule, where {@code /gamerule} keeps to
 * DraftGameRules), saving structure templates, and running or exporting a test instance. A builder's grant does not
 * open them.
 */
// TODO: [Refactor] Mirrors which ServerGamePacketListenerImpl handlers check permissions() or canUseGameMasterBlocks()
// in 26.3. After a Minecraft upgrade go through that list again. The HEAD checks run twice like PlayerIsolationNetworkMixin's
// (network thread, then the server thread after ensureRunningOnSameThread re-queues) and act only on the server thread.
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class DraftPacketMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = {"handleChangeDifficulty", "handleLockDifficulty", "handleSetGameRule"}, at = @At("HEAD"), cancellable = true)
    private void hardrush$serverWideSettings(CallbackInfo ci) {
        if (!player.level().getServer().isSameThread() || !WorkshopGrant.active(player)) return;
        Notices.refuse(player, "工坊里不能改全服的难度或游戏规则");
        ci.cancel();
    }

    @Inject(method = "handleTestInstanceBlockAction", at = @At("HEAD"), cancellable = true)
    private void hardrush$noTestRuns(ServerboundTestInstanceBlockActionPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread() || !WorkshopGrant.active(player)) return;
        var action = packet.action();
        if (action == ServerboundTestInstanceBlockActionPacket.Action.RUN || action == ServerboundTestInstanceBlockActionPacket.Action.SAVE
                || action == ServerboundTestInstanceBlockActionPacket.Action.EXPORT) ci.cancel();
    }

    @WrapOperation(method = "handleSetStructureBlock",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/entity/StructureBlockEntity;saveStructure()Z"))
    private boolean hardrush$operatorSavesOnly(StructureBlockEntity structure, Operation<Boolean> original) {
        if (!HardRushPermissions.isRealOp(player, HardRushPermissions.OP_GAMEMASTER)) {
            Notices.refuse(player, "工坊里不能用结构方块保存结构");
            return false;
        }
        return DraftCommandScope.saveAsOperator(() -> original.call(structure));
    }
}
