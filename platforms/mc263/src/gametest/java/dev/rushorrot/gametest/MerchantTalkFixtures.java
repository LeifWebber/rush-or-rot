package dev.rushorrot.gametest;

import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.lobby.MerchantDialog;
import java.util.Optional;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.level.ServerPlayer;

/**
 * The camp merchants' talks (docs/plan/复生补给解锁与商人对话.md 3, 5) as a player answers them: every button is the
 * native custom click action its dialog carries, sent over the player's own connection.
 */
final class MerchantTalkFixtures {
    private MerchantTalkFixtures() {}

    /** Presses {@code action} ("page/1", "do/0", "claim/4") on the talk {@code player} has open. */
    static void click(ServerPlayer player, String action) {
        var id = DialogClicks.id(MerchantDialog.ACTIONS, action);
        player.connection.handleCustomClickAction(new ServerboundCustomClickActionPacket(id, Optional.empty()));
    }

    /** The talk {@code player} has open; fails when none is. */
    static MerchantDialog.View open(LobbyRuntimeGameTest.Fixture f, ServerPlayer player, String what) {
        var view = MerchantDialog.view(player).orElse(null);
        f.test.assertTrue(view != null, what + ": a merchant's talk is open");
        return view;
    }

    /** The title of the last dialog {@code peer}'s client was sent. */
    static String lastTitle(LobbyRuntimeGameTest.Fixture.Peer peer) {
        var sent = peer.client.packets(ClientboundShowDialogPacket.class);
        return sent.isEmpty() ? "" : sent.getLast().dialog().value().common().title().getString();
    }

    /**
     * Answers {@code peer}'s open talk page by page, one button a tick: a payout's 「领取」 and, once the engine took it,
     * whatever the page's button does, until the talk ends in a screen or closes.
     */
    static void talkThrough(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                            String what) {
        sequence.thenWaitUntil(() -> {
            var player = peer.current();
            var view = MerchantDialog.view(player).orElse(null);
            if (view != null && !view.claiming() && CampTransferFixtures.actionsReady(f.session)) {
                var page = view.talk().pages().get(view.page());
                boolean claim = page.payout().isPresent() && !view.claimed().contains(view.page());
                click(player, (claim ? "claim/" : "do/") + view.page());
            }
            f.await(MerchantDialog.view(player).isEmpty() && CampTransferFixtures.actionsReady(f.session), what + " is talked through");
        });
    }
}
