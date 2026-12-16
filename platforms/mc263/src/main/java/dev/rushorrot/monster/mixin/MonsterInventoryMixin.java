package dev.rushorrot.monster.mixin;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.monster.MonsterItems;
import dev.rushorrot.monster.MonsterMining;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MonsterInventoryMixin {
    @Shadow public ServerPlayer player;
    private void serverThread(Packet<ServerGamePacketListener> packet) {
        PacketUtils.ensureRunningOnSameThread(packet, (ServerGamePacketListenerImpl)(Object)this,
            player.level().getServer().packetProcessor());
    }
    private boolean lockInventory(CallbackInfo callback) {
        if (!MonsterRoles.isMonster(player)) return false;
        MonsterRoles.repairLoadout(player);
        player.containerMenu.sendAllDataToRemote();
        callback.cancel(); return true;
    }
    @Inject(method="handleContainerClick", at=@At("HEAD"), cancellable=true)
    private void lockClick(ServerboundContainerClickPacket packet, CallbackInfo callback) {
        serverThread(packet);
        // The menu itself validates item destinations, including internal moves.
        // Lobby menus retain their independent action routing.
    }
    @Inject(method="handleContainerButtonClick", at=@At("HEAD"), cancellable=true)
    private void lockButton(ServerboundContainerButtonClickPacket packet, CallbackInfo callback) { serverThread(packet); lockInventory(callback); }
    @Inject(method="handlePlaceRecipe", at=@At("HEAD"), cancellable=true)
    private void lockRecipe(ServerboundPlaceRecipePacket packet, CallbackInfo callback) { serverThread(packet); lockInventory(callback); }
    @Inject(method="handleSetCreativeModeSlot", at=@At("HEAD"), cancellable=true)
    private void lockCreative(ServerboundSetCreativeModeSlotPacket packet, CallbackInfo callback) { serverThread(packet); lockInventory(callback); }
    @Inject(method="handlePlayerAction", at=@At("HEAD"), cancellable=true)
    private void lockActions(ServerboundPlayerActionPacket packet, CallbackInfo callback) {
        serverThread(packet);
        if (!MonsterRoles.isMonster(player)) return;
        switch (packet.getAction()) {
            case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> dev.rushorrot.lobby.LobbyRuntime.interruptChannel(player, "挖掘");
            default -> {}
        }
        switch (packet.getAction()) {
            case DROP_ITEM, DROP_ALL_ITEMS -> {
                if (MonsterItems.bound(player.getMainHandItem())) lockInventory(callback);
            }
            // The reserve arrow never leaves the hotbar's last slot, not even for the offhand.
            case SWAP_ITEM_WITH_OFFHAND -> {
                if (dev.rushorrot.monster.MonsterReserveArrow.is(player, player.getMainHandItem())) lockInventory(callback);
            }
            // Mining reaches MonsterMiningGameModeMixin, then vanilla acknowledges its prediction sequence.
            default -> {}
        }
    }

    @Inject(method="handlePunch", at=@At("TAIL"))
    private void miningPunch(ServerboundPunchPacket packet, CallbackInfo callback) {
        MonsterMining.punch(player);
        // Every left click ends in a punch, on a creature, a block or the air: each readies a blow.
        dev.rushorrot.monster.MonsterMelee.click(player, null);
    }
}
