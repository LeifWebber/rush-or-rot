package dev.rushorrot.permission.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.rushorrot.permission.DraftCommandScope;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * What a draft's command blocks report to operators ({@code [@: …]}) reaches only the operators in that draft and stays
 * out of the server log ({@link DraftCommandScope#unattended}).
 */
// TODO: [Refactor] Depends on broadcastToAdmins walking PlayerList.getPlayers() for the chat and calling
// MinecraftServer.sendSystemMessage for the log. Check both after a Minecraft upgrade.
@Mixin(CommandSourceStack.class)
public abstract class DraftAdminBroadcastMixin {
    @ModifyExpressionValue(method = "broadcastToAdmins",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;getPlayers()Ljava/util/List;"))
    private List<ServerPlayer> ror$operatorsInDraft(List<ServerPlayer> players) {
        var self = (CommandSourceStack) (Object) this;
        return DraftCommandScope.unattended(self) ? DraftCommandScope.inSameLevel(self, players) : players;
    }

    @WrapWithCondition(method = "broadcastToAdmins",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;sendSystemMessage(Lnet/minecraft/network/chat/Component;)V"))
    private boolean ror$logWhatPeopleSent(MinecraftServer server, Component message) {
        return !DraftCommandScope.unattended((CommandSourceStack) (Object) this);
    }
}
