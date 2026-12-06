package dev.hardrush.player.mixin;

import dev.hardrush.lobby.workshop.Toolkit;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The workshop's publish book (signing is publishing): vanilla's book edit packet is read on the network thread and,
 * once its text is filtered, applied on the server thread by {@code updateBookContents} (closed) or {@code signBook}
 * (signed). Where the slot holds the publish book, {@link Toolkit} takes the pages instead and vanilla never touches
 * it; every other book stays vanilla. Applied after {@code PlayerIsolationNetworkMixin}, whose hold on sealed and
 * frozen players cancels first.
 */
@Mixin(value = ServerGamePacketListenerImpl.class, priority = 1100)
public abstract class PublishBookMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "updateBookContents", at = @At("HEAD"), cancellable = true)
    private void hardrush$editPublishBook(List<FilteredText> contents, int slot, CallbackInfo ci) {
        if (Toolkit.editBook(player, slot, raw(contents))) ci.cancel();
    }

    @Inject(method = "signBook", at = @At("HEAD"), cancellable = true)
    private void hardrush$signPublishBook(FilteredText title, List<FilteredText> contents, int slot, CallbackInfo ci) {
        if (Toolkit.signBook(player, slot, title.raw(), raw(contents))) ci.cancel();
    }

    private static List<String> raw(List<FilteredText> contents) {
        return contents.stream().map(FilteredText::raw).toList();
    }
}
