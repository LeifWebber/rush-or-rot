package dev.rushorrot.protection.mixin;

import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.CampTransfers;
import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ProtectionNetworkMixin {
    @Shadow public ServerPlayer player;
    private boolean mainThread() { return player.level().getServer().isSameThread(); }
    @Inject(method="handleMovePlayer", at=@At("HEAD"), cancellable=true)
    private void move(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (!mainThread()) return;
        // Channels read the movement keys instead: water and pushes also move the reported position.
        if (ProtectionRuntime.rejectMove(player, player.level())) {
            ProtectionRuntime.correct(player); ci.cancel();
        }
    }
    @Inject(method="handleMoveVehicle", at=@At("HEAD"), cancellable=true)
    private void vehicle(ServerboundMoveVehiclePacket packet, CallbackInfo ci) {
        if (!mainThread()) return;
        var vehicle = player.getRootVehicle();
        if (ProtectionRuntime.rejectMove(vehicle, player.level())) {
            ProtectionRuntime.correct(player); ci.cancel();
        } else if (ProtectionRuntime.protectedEntity(vehicle)) {
            // A camp boat stays put however its rider paddles.
            ProtectionRuntime.holdVehicle(player, packet); ci.cancel();
        }
    }
    @Inject(method="handlePlayerAction", at=@At("HEAD"), cancellable=true)
    private void action(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        if (!mainThread()) return;
        switch (packet.getAction()) {
            case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> {
                dev.rushorrot.lobby.LobbyRuntime.interruptChannel(player, "攻击");
                if (ProtectionRuntime.rejectInteraction(player, player.level())) {
                    player.connection.send(new ClientboundBlockUpdatePacket(player.level(), packet.getPos())); ci.cancel();
                }
            }
            case DROP_ITEM, DROP_ALL_ITEMS -> {
                // Monster coins and victims' heads are the only lobby items that may be thrown.
                if (ProtectionRuntime.protectedEntity(player)
                        && !CampTransfers.is(player.getInventory().getSelectedItem())) {
                    dev.rushorrot.revival.RevivalTotems.refuse(player, player.getInventory().getSelectedItem());
                    player.inventoryMenu.sendAllDataToRemote();
                    ci.cancel();
                }
            }
            default -> {}
        }
    }
    @Inject(method="handleUseItemOn", at=@At("HEAD"), cancellable=true)
    private void block(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (!mainThread()) return;
        if (LobbyInteractions.consumed(LobbyInteractions.block(player, packet))) { ci.cancel(); return; }
        // The same answer as the isolation guard gives: decoration first, then the honour rocket's own launch.
        if (!ProtectionRuntime.interactiveClick(player, packet) && dev.rushorrot.lobby.CampHonours.useItemOn(player, packet)) {
            ci.cancel(); return;
        }
        if (ProtectionRuntime.rejectInteraction(player, player.level())) {
            // Sneaking skips block interaction in vanilla and would fall through to the held item, so it stays refused.
            // A click the block does not consume (an iron door) may still reach the held item; ItemStack.useOn is sealed separately.
            if (ProtectionRuntime.interactiveClick(player, packet)) return;
            player.connection.send(new ClientboundBlockUpdatePacket(player.level(), packet.hitResult().getBlockPos())); ci.cancel();
        }
    }
    @Inject(method="handleUseItem", at=@At("HEAD"), cancellable=true)
    private void item(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (mainThread() && ProtectionRuntime.protectedEntity(player)
                && !WrittenBookPort.isHistoryBook(player.getItemInHand(packet.hand()))
                && !dev.rushorrot.lobby.CampHonours.launches(player, packet.hand())) {
            dev.rushorrot.lobby.CampKit.refusedUse(player, packet.hand());
            ci.cancel();
        }
    }
    @Inject(method="handleInteract", at=@At("HEAD"), cancellable=true)
    private void entity(ServerboundInteractPacket packet, CallbackInfo ci) {
        if (mainThread() && ProtectionRuntime.refuseEntityClick(player, packet, ProtectionRuntime.protectedEntity(player)
                || ProtectionRuntime.protectedEntity(player.level().getEntity(packet.entityId())))) ci.cancel();
    }
    @Inject(method="handleContainerClick", at=@At("HEAD"), cancellable=true)
    private void inventory(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        // Server-owned menus (buttons, the witch's shop, anvil prompts) validate their own clicks.
        if (mainThread() && dev.rushorrot.lobby.GuardedMenu.isOpen(player)) return;
        if (!mainThread() || !ProtectionRuntime.protectedEntity(player)) return;
        if (CampTransfers.throwsFromInventory(player, packet)) return;
        // Personal inventory sorting is allowed. QUICK_CRAFT uses negative-slot control packets
        // to begin/end a normal drag; only PICKUP/outside and THROW actually discard items.
        if (player.containerMenu != player.inventoryMenu || packet.containerInput() == ContainerInput.THROW
                || packet.slotNum() < 0 && packet.containerInput() != ContainerInput.QUICK_CRAFT) {
            if (packet.containerInput() == ContainerInput.THROW && packet.slotNum() >= 0 && packet.slotNum() < player.containerMenu.slots.size())
                dev.rushorrot.revival.RevivalTotems.refuse(player, player.containerMenu.getSlot(packet.slotNum()).getItem());
            player.containerMenu.sendAllDataToRemote(); ci.cancel();
        }
    }
    @Inject(method={"handlePunch", "handleContainerButtonClick", "handlePlaceRecipe"},
            at=@At("HEAD"), cancellable=true)
    private void protectedInput(CallbackInfo ci) {
        if (mainThread() && ProtectionRuntime.protectedEntity(player)) ci.cancel();
    }
    // Left-clicking a courtyard model watches its player through the same router as the isolation guard.
    @Inject(method="handleAttack", at=@At("HEAD"), cancellable=true)
    private void protectedAttack(net.minecraft.network.protocol.game.ServerboundAttackPacket packet, CallbackInfo ci) {
        if (mainThread() && LobbyInteractions.consumed(LobbyInteractions.attack(player, packet))) { ci.cancel(); return; }
        if (mainThread() && ProtectionRuntime.protectedEntity(player)) ci.cancel();
    }
}
