package dev.hardrush.player.mixin;

import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.lobby.LobbyInteractions;
import dev.hardrush.lobby.CampTransfers;
import dev.hardrush.lobby.CampHonours;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import dev.hardrush.combat.CombatRuntime;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.book.WrittenBookPort;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import dev.hardrush.celebration.CelebrationRuntime;
import dev.hardrush.observe.Observation;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class PlayerIsolationNetworkMixin {
    @Shadow public ServerPlayer player;

    // Off-thread invocations proceed to vanilla's PacketUtils scheduling. The replay on the server thread is cancelled here.
    @Inject(method = {"handlePunch", "handlePaddleBoat",
            "handlePlaceRecipe", "handleContainerButtonClick", "handleSetCreativeModeSlot",
            "handlePlayerAbilities",
            "handleSetBeaconPacket", "handleSignUpdate",
            "handlePickItemFromBlock", "handlePickItemFromEntity", "handleBundleItemSelectedPacket",
            "handleContainerSlotStateChanged", "handleSetCommandBlock", "handleSetCommandMinecart",
            "handleSetStructureBlock", "handleSetTestBlock", "handleTestInstanceBlockAction", "handleSetJigsawBlock",
            "handleJigsawGenerate", "handleSetGameRule", "handleChangeDifficulty", "handleChangeGameMode", "handleLockDifficulty"},
            at = @At("HEAD"), cancellable = true)
    private void hardrush$holdGameplay(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && PlayerProfiles.sealed(player)) ci.cancel();
    }

    // Book edits are read on the network thread and applied on the server thread, after their text is filtered, by
    // updateBookContents (closed) or signBook (signed): they are held there, on the same terms as the gates above
    // (sealed bodies; a frozen competition). The client already shows its own edit, so the inventory is sent again.
    @Inject(method = {"updateBookContents", "signBook"}, at = @At("HEAD"), cancellable = true)
    private void hardrush$holdBook(CallbackInfo ci) {
        if (PlayerProfiles.sealed(player) || CombatRuntime.competitionFrozen(player.level())) {
            player.inventoryMenu.sendAllDataToRemote();
            ci.cancel();
        }
    }

    // A sealed body steers nothing; a rider on a camp boat is put back where the boat stands (ProtectionRuntime.holdVehicle).
    @Inject(method = "handleMoveVehicle", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdVehicle(net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread() || !PlayerProfiles.sealed(player)) return;
        dev.hardrush.protection.ProtectionRuntime.holdVehicle(player, packet);
        ci.cancel();
    }

    // Anvil text is held like any other gameplay input, except in an anvil prompt (a guarded menu): an operator in
    // camp names a workshop draft there.
    @Inject(method = "handleRenameItem", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdRename(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && !dev.hardrush.lobby.GuardedMenu.isOpen(player)
                && (PlayerProfiles.sealed(player) || CombatRuntime.competitionFrozen(player.level()))) ci.cancel();
    }

    // A camp monster's isolated body may still pick an offer in the witch's guarded menu.
    @Inject(method = "handleSelectTrade", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdTrade(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && PlayerProfiles.sealed(player)
                && !dev.hardrush.lobby.MonsterShop.isShop(player)) ci.cancel();
    }

    // A camp/excluded observer only ever rides a camera; its clicks and menu heads choose the next camera.
    @Inject(method = "handleSpectatorAction", at = @At("HEAD"), cancellable = true)
    private void hardrush$authorizedSpectate(net.minecraft.network.protocol.game.ServerboundSpectatorActionPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        if (Observation.spectate(player, packet) || hardrush$unauthorizedObservation()) ci.cancel();
    }

    @Inject(method = "handleTeleportToEntityPacket", at = @At("HEAD"), cancellable = true)
    private void hardrush$authorizedTeleport(net.minecraft.network.protocol.game.ServerboundTeleportToEntityPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        if (Observation.teleport(player, packet) || hardrush$unauthorizedObservation()) ci.cancel();
    }

    private boolean hardrush$unauthorizedObservation() {
        // Destination admission remains owned by the player teleport/protection hooks.
        return PlayerProfiles.sealed(player) && (!PlayerProfiles.isAdministrativeSpectator(player) || PlayerProfiles.simulationFrozen(player));
    }

    // Left-clicking a courtyard model watches its player; every other locked attack stays sealed.
    @Inject(method = "handleAttack", at = @At("HEAD"), cancellable = true)
    private void hardrush$facilityAttack(net.minecraft.network.protocol.game.ServerboundAttackPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        if (LobbyInteractions.consumed(LobbyInteractions.attack(player, packet)) || PlayerProfiles.sealed(player)) ci.cancel();
    }

    @Inject(method = "handleTeleportToEntityPacket", at = @At("HEAD"), cancellable = true)
    private void hardrush$celebrationObservation(net.minecraft.network.protocol.game.ServerboundTeleportToEntityPacket packet, CallbackInfo ci) {
        // A fallen celebration spectator watches the dragon pool, never another world.
        if (player.level().getServer().isSameThread() && CelebrationRuntime.arena(player)
                && packet.getEntity(player.level()) == null) ci.cancel();
    }

    @Inject(method = "handleInteract", at = @At("HEAD"), cancellable = true)
    private void hardrush$facilityEntity(ServerboundInteractPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        // Facilities first, then seats: the same answer the protection guard gives (ProtectionRuntime.refuseEntityClick).
        if (dev.hardrush.protection.ProtectionRuntime.refuseEntityClick(player, packet, PlayerProfiles.sealed(player))
                || CombatRuntime.competitionFrozen(player.level())) ci.cancel();
    }

    @Inject(method = "handleMovePlayer", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdMovement(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && (PlayerProfiles.simulationFrozen(player) || Observation.holdMovement(player))) {
            // Reject the prediction too; otherwise a frozen client appears able to walk locally.
            player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            ci.cancel();
        }
    }

    // An observer's movement keys steer its camera; vanilla must never see its sneak and detach.
    @Inject(method = "handlePlayerInput", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdInput(net.minecraft.network.protocol.game.ServerboundPlayerInputPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        if (Observation.input(player, packet.input()) || PlayerProfiles.simulationFrozen(player)) ci.cancel();
    }

    // A sealed camp body may sprint, get out of a camp bed, and glide on a winner's honour elytra (CampHonours); nothing
    // else. An allowlist on purpose: OPEN_INVENTORY would open a chest boat the body sits in.
    @Inject(method = "handlePlayerCommand", at = @At("HEAD"), cancellable = true)
    private void hardrush$lobbySprint(ServerboundPlayerCommandPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread() || !PlayerProfiles.sealed(player)) return;
        if (packet.getAction() == ServerboundPlayerCommandPacket.Action.STOP_SLEEPING) return;
        if (packet.getAction() == ServerboundPlayerCommandPacket.Action.START_FALL_FLYING) {
            if (CampHonours.mayGlide(player)) return;
            // The client already glides on its own prediction: tell it the take-off was refused.
            player.stopFallFlying();
        }
        boolean sprint = packet.getAction() == ServerboundPlayerCommandPacket.Action.START_SPRINTING
                || packet.getAction() == ServerboundPlayerCommandPacket.Action.STOP_SPRINTING;
        if (!sprint || !PlayerProfiles.canMoveInLobby(player)) ci.cancel();
    }

    @Inject(method = "handlePlayerAction", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdBlockAction(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && PlayerProfiles.sealed(player)) {
            switch (packet.getAction()) {
                case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> {
                    player.connection.ackBlockChangesUpTo(packet.getSequence());
                    player.connection.send(new ClientboundBlockUpdatePacket(player.level(), packet.getPos()));
                }
                // Monster coins and victims' heads are committed before their floor stacks appear.
                case DROP_ITEM, DROP_ALL_ITEMS -> {
                    if (CampTransfers.is(player.getInventory().getSelectedItem())) return;
                    dev.hardrush.revival.RevivalTotems.refuse(player, player.getInventory().getSelectedItem());
                    player.inventoryMenu.sendAllDataToRemote();
                }
                default -> { }
            }
            ci.cancel();
        }
    }

    @Inject(method = "handleUseItemOn", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdBlockUse(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && LobbyInteractions.consumed(LobbyInteractions.block(player, packet))) { ci.cancel(); return; }
        // Decoration keeps its click; otherwise the honour rocket answers a click on a block itself, in both guards.
        if (player.level().getServer().isSameThread() && !dev.hardrush.protection.ProtectionRuntime.interactiveClick(player, packet)
                && CampHonours.useItemOn(player, packet)) { ci.cancel(); return; }
        // Lobby decoration (doors, buttons...) stays usable while waiting; the protection mixin vets the click itself.
        if (player.level().getServer().isSameThread() && PlayerProfiles.sealed(player)
                && !(!PlayerProfiles.simulationFrozen(player) && dev.hardrush.protection.ProtectionRuntime.interactiveClick(player, packet))) {
            player.connection.ackBlockChangesUpTo(packet.sequence());
            var hit = packet.hitResult();
            player.connection.send(new ClientboundBlockUpdatePacket(player.level(), hit.getBlockPos()));
            player.connection.send(new ClientboundBlockUpdatePacket(player.level(), hit.getBlockPos().relative(hit.getDirection())));
            ci.cancel();
        }
    }

    @Inject(method = "handleContainerClick", at = @At("HEAD"), cancellable = true)
    private void hardrush$lobbyMenuClick(net.minecraft.network.protocol.game.ServerboundContainerClickPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread()
                && (CampTransfers.throwsFromInventory(player, packet) || dev.hardrush.lobby.CampKit.arranges(player, packet))) return;
        if (player.level().getServer().isSameThread() && !dev.hardrush.lobby.GuardedMenu.isOpen(player)
                && (PlayerProfiles.sealed(player) || CombatRuntime.competitionFrozen(player.level()))) {
            // This handler runs before the protection mixin, so a refused totem throw is explained here.
            if (packet.containerInput() == net.minecraft.world.inventory.ContainerInput.THROW && packet.slotNum() >= 0
                    && packet.slotNum() < player.containerMenu.slots.size())
                dev.hardrush.revival.RevivalTotems.refuse(player, player.containerMenu.getSlot(packet.slotNum()).getItem());
            player.containerMenu.sendAllDataToRemote();
            ci.cancel();
        }
    }

    @Inject(method = "handleContainerClose", at = @At("HEAD"), cancellable = true)
    private void hardrush$lobbyMenuClose(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && PlayerProfiles.sealed(player)
                && !dev.hardrush.lobby.GuardedMenu.isOpen(player) && !dev.hardrush.lobby.CampKit.closesArranged(player)) ci.cancel();
    }

    // Only clicks and closes the server went on to handle: a camp monster arranging its own inventory.
    @Inject(method = "handleContainerClick", at = @At("RETURN"))
    private void hardrush$campKitClicked(CallbackInfo ci) {
        if (player.level().getServer().isSameThread()) dev.hardrush.lobby.CampKit.clicked(player);
    }

    @Inject(method = "handleContainerClose", at = @At("RETURN"))
    private void hardrush$campKitClosed(CallbackInfo ci) {
        if (player.level().getServer().isSameThread()) dev.hardrush.lobby.CampKit.closed(player);
    }

    @Inject(method = "handleSetCreativeModeSlot", at = @At("HEAD"), cancellable = true)
    private void hardrush$immutableMenu(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && dev.hardrush.lobby.ButtonMenu.isMenu(player)) ci.cancel();
    }

    @Inject(method = {"handleAttack", "handlePunch"}, at = @At("HEAD"))
    private void hardrush$cancelReturn(CallbackInfo ci) {
        if (player.level().getServer().isSameThread()) dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, "攻击");
    }
    // Right-clicking a mob or block with the return item or compass is the same use as clicking air, and the
    // off-hand packets the native client sends for that same click do not break it (see MonsterClicks).
    @Inject(method = "handleInteract", at = @At("HEAD"))
    private void hardrush$interactReturn(ServerboundInteractPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread()
                && !dev.hardrush.monster.MonsterRoles.keepsChannel(player, packet.hand(), false))
            dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, dev.hardrush.monster.MonsterRoles.channelBreak(player, packet.hand(), "互动"));
    }

    @Inject(method = "handleUseItem", at = @At("HEAD"))
    private void hardrush$returnItem(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread()
                && !dev.hardrush.monster.MonsterRoles.keepsChannel(player, packet.hand(), true))
            dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, dev.hardrush.monster.MonsterRoles.channelBreak(player, packet.hand(), "使用物品"));
    }
    @Inject(method = "handleUseItemOn", at = @At("HEAD"))
    private void hardrush$returnBlockItem(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread()
                && !dev.hardrush.monster.MonsterRoles.keepsChannel(player, packet.hand(), false))
            dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, dev.hardrush.monster.MonsterRoles.channelBreak(player, packet.hand(), "使用物品"));
    }

    // Celebration allows movement and closing a menu, while sealing all new competitive actions.
    @Inject(method = {"handleAttack", "handlePunch",
            "handlePlaceRecipe", "handleContainerButtonClick", "handleSetCreativeModeSlot",
            "handleSelectTrade", "handleSetBeaconPacket", "handleSignUpdate",
            "handlePickItemFromBlock", "handlePickItemFromEntity", "handleBundleItemSelectedPacket",
            "handleContainerSlotStateChanged", "handleSetCommandBlock", "handleSetCommandMinecart",
            "handleSetStructureBlock", "handleSetTestBlock", "handleTestInstanceBlockAction", "handleSetJigsawBlock",
            "handleJigsawGenerate", "handleSetGameRule", "handleChangeDifficulty", "handleChangeGameMode", "handleLockDifficulty"},
            at = @At("HEAD"), cancellable = true)
    private void hardrush$holdCompetition(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && CombatRuntime.competitionFrozen(player.level())) ci.cancel();
    }

    @Inject(method = "handlePlayerAction", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdFrozenAction(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread() || !CombatRuntime.competitionFrozen(player.level())) return;
        if (packet.getAction() == ServerboundPlayerActionPacket.Action.DROP_ITEM
                || packet.getAction() == ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS)
            player.inventoryMenu.sendAllDataToRemote();
        ci.cancel();
    }

    @Inject(method = "handleUseItemOn", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdFrozenBlockUse(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && LobbyInteractions.consumed(LobbyInteractions.block(player, packet))) { ci.cancel(); return; }
        if (player.level().getServer().isSameThread() && CombatRuntime.competitionFrozen(player.level())) ci.cancel();
    }

    @Inject(method = "handleSetCarriedItem", at = @At("HEAD"), cancellable = true)
    private void hardrush$bookSlotSelection(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && PlayerProfiles.sealed(player)
                && !RoundRuntime.lobbyBookReady(player)) {
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(player.getInventory().getSelectedSlot()));
            player.inventoryMenu.sendAllDataToRemote();
            ci.cancel();
        }
    }

    @Inject(method = "handleUseItem", at = @At("HEAD"), cancellable = true)
    private void hardrush$readHistoryBook(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        // A winner's honour rocket boosts a glider natively, sealed camp body or not.
        if (CampHonours.launches(player, packet.hand())) return;
        boolean locked = PlayerProfiles.sealed(player);
        if (!locked && !CombatRuntime.competitionFrozen(player.level())) return;
        // Only a generated written book can be used while other item/gameplay input stays sealed.
        if (!WrittenBookPort.isHistoryBook(player.getItemInHand(packet.hand()))
                || locked && !RoundRuntime.lobbyBookReady(player)) {
            dev.hardrush.lobby.CampKit.refusedUse(player, packet.hand());
            ci.cancel();
        }
    }

    // The honour rocket just spent is replaced before the tick ends (CampHonours).
    @Inject(method = "handleUseItem", at = @At("RETURN"))
    private void hardrush$refillHonourRocket(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (player.level().getServer().isSameThread()) CampHonours.used(player);
    }

    @Inject(method = "handleClientCommand", at = @At("HEAD"), cancellable = true)
    private void hardrush$allowOnlyCommittedRespawn(ServerboundClientCommandPacket packet, CallbackInfo ci) {
        if (!player.level().getServer().isSameThread()) return;
        // The celebration coordinator replaces dead bodies itself, as spectators beside the dragon pool.
        if (packet.getAction() == ServerboundClientCommandPacket.Action.PERFORM_RESPAWN && CelebrationRuntime.ownsRespawn(player)) {
            ci.cancel(); return;
        }
        if (!PlayerProfiles.sealed(player)) return;
        if (packet.getAction() != ServerboundClientCommandPacket.Action.PERFORM_RESPAWN
                || !PlayerProfiles.isRespawnAllowed(player)) ci.cancel();
    }

    // Both run on the server thread (vanilla's tryHandleChat schedules them). /tell, /me and the like stay usable.
    @Inject(method = "performUnsignedChatCommand", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdCommand(String command, CallbackInfo ci) {
        if (hardrush$refuseCommand(command)) ci.cancel();
    }

    @Inject(method = "performSignedChatCommand", at = @At("HEAD"), cancellable = true)
    private void hardrush$holdSignedCommand(ServerboundChatCommandSignedPacket packet, LastSeenMessages messages, CallbackInfo ci) {
        if (hardrush$refuseCommand(packet.command())) ci.cancel();
    }

    private boolean hardrush$refuseCommand(String command) {
        if (!PlayerProfiles.sealed(player)) return false;
        var refusal = dev.hardrush.player.SealedCommands.refusal(player, command);
        if (refusal.isEmpty()) return false;
        // A silently swallowed command reads as a broken server; say why it did nothing.
        dev.hardrush.notice.Notices.refuse(player, refusal.get());
        return true;
    }
}
