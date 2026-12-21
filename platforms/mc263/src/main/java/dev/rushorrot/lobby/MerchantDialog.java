package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.MerchantTalk;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.RichDialogText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.Replies;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/**
 * The camp merchants' talks (docs/plan/复生补给解锁与商人对话.md 3, 5): core's {@link MerchantTalk} drawn as native
 * multi-page dialogs, the same for the witch ({@link MonsterShop}) and the wandering trader ({@link TraderShop}).
 * Paging and claiming are answered by the server, so the player never types a command.
 *
 * <p>The talk a right click decided is kept per player and paged as it was; a talk's memo is recorded the moment it
 * opens. A payout's 「领取」 claims it through the engine and only then does what the page's button says; a claimed page
 * is skipped when paging back. Closing the dialog with ESC changes nothing: whatever was owed is still owed.
 */
public final class MerchantDialog {
    public static final String ACTIONS = "merchant_talk";
    private static final int WIDTH = 300;
    private static final FontDescription RUNES = new FontDescription.Resource(Identifier.withDefaultNamespace("illageralt"));

    /** Who speaks: where they stand, how they sound, and what they say to a refusal without a reason. */
    enum Merchant {
        WITCH(LobbyFunction.MERCHANT, SoundEvents.WITCH_AMBIENT, SoundEvents.WITCH_CELEBRATE, "女巫：这笔交易现在做不了"),
        TRADER(LobbyFunction.TRADER, SoundEvents.WANDERING_TRADER_AMBIENT, SoundEvents.WANDERING_TRADER_YES, "流浪商人：这笔交易现在做不了");

        final LobbyFunction function;
        final SoundEvent voice, giggle;
        final String refused;

        Merchant(LobbyFunction function, SoundEvent voice, SoundEvent giggle, String refused) {
            this.function = function; this.voice = voice; this.giggle = giggle; this.refused = refused;
        }
    }

    /**
     * One player's open talk: the round and life it was decided for, the pages it claimed, and whether a claim is on its
     * way. The server never hears of a dialog closed with ESC, so one stays here until the next talk replaces it or the
     * player leaves; {@link #clicked} answers only the page last sent, and {@link #claim} only for the life it was shown to.
     */
    private static final class Reading {
        final UUID roundId;
        final int life;
        final Merchant merchant;
        final MerchantTalk.Talk talk;
        final Set<Integer> claimed = new HashSet<>();
        /** The page last sent. */
        int page;
        boolean claiming;

        Reading(UUID roundId, int life, Merchant merchant, MerchantTalk.Talk talk) {
            this.roundId = roundId; this.life = life; this.merchant = merchant; this.talk = talk;
        }
    }

    private static final Map<UUID, Reading> READING = new ConcurrentHashMap<>();

    private MerchantDialog() {}

    // Clicks only ever answer a talk this class has shown, so registering on first use is early enough.
    static {
        DialogClicks.register(ACTIONS, MerchantDialog::clicked);
        dev.rushorrot.player.PlayerDisconnects.register((player, server, cause) -> READING.remove(player.getUUID()));
    }

    /** What a right click on {@code merchant} decided for {@code buyer}: a talk, or a screen straight away. */
    static void visit(ServerPlayer player, CampTrades.Buyer buyer, Merchant merchant, MerchantTalk.Visit visit) {
        switch (visit) {
            case MerchantTalk.Visit.Opens opens -> open(player, opens.screen());
            case MerchantTalk.Visit.Dialog dialog -> {
                CampTrades.sound(player, merchant.voice);
                show(player, buyer, merchant, dialog.talk());
            }
        }
    }

    /** Shows {@code talk}'s first page and records its memo, if any: a talk opened counts as read. */
    static void show(ServerPlayer player, CampTrades.Buyer buyer, Merchant merchant, MerchantTalk.Talk talk) {
        var round = buyer.round();
        READING.put(player.getUUID(), new Reading(round.roundId(), buyer.participant().lifeSequence(), merchant, talk));
        talk.memo().ifPresent(memo -> buyer.access().session().requestMerchantMemo(round.roundId(), buyer.participant().id(),
                memo, reply -> {}));
        page(player, 0);
    }

    /** What {@code player} is reading: the talk, the page last sent, the pages claimed, and whether a claim is on its way. */
    public record View(MerchantTalk.Talk talk, int page, Set<Integer> claimed, boolean claiming) {}

    /** The talk {@code player} has open, as this server last showed it; empty once it ended or was never opened. */
    public static Optional<View> view(ServerPlayer player) {
        return Optional.ofNullable(READING.get(player.getUUID()))
                .map(reading -> new View(reading.talk, reading.page, Set.copyOf(reading.claimed), reading.claiming));
    }

    private static void clicked(ServerPlayer player, String action) {
        var reading = READING.get(player.getUUID());
        if (reading == null) return;
        int slash = action.indexOf('/');
        if (slash < 0) return;
        int index;
        try { index = Integer.parseInt(action.substring(slash + 1)); } catch (NumberFormatException ignored) { return; }
        if (index < 0 || index >= reading.talk.pages().size()) return;
        // Only what the page last sent offers: its own button, and the way back to an earlier page still to be read. A
        // click from any other page (an older dialog, a client making one up) changes nothing.
        switch (action.substring(0, slash)) {
            case "page" -> { if (index < reading.page && !reading.claimed.contains(index)) page(player, index); }
            case "do" -> {
                if (index != reading.page || reading.talk.pages().get(index).payout().isPresent()) return;
                then(player, reading, index);
            }
            case "claim" -> { if (index == reading.page) claim(player, reading, index); }
            default -> {}
        }
    }

    /** Asks the engine for the page's payout; only an accepted claim moves the talk on. */
    private static void claim(ServerPlayer player, Reading reading, int index) {
        var payout = reading.talk.pages().get(index).payout().orElse(null);
        if (payout == null || reading.claiming || reading.claimed.contains(index)) return;
        var buyer = CampTrades.buyer(player).filter(b -> b.access().eligible(player)
                && b.round().roundId().equals(reading.roundId) && CampTrades.near(player, reading.merchant.function)).orElse(null);
        // A page shown to an earlier life names that life's payout; this life's is told by its own talk.
        if (buyer == null || buyer.participant().lifeSequence() != reading.life || buyer.access().busy(buyer.participant().id())) {
            end(player, reading.merchant.refused); return;
        }
        var p = buyer.participant();
        reading.claiming = true;
        buyer.access().session().requestMerchantClaim(reading.roundId, p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                payout.claim(), reply -> {
                    reading.claiming = false;
                    if (player.level().getServer().getPlayerList().getPlayer(player.getUUID()) != player
                            || READING.get(player.getUUID()) != reading) return;
                    if (!reply.success()) { end(player, Replies.text(reply, reading.merchant.refused)); return; }
                    reading.claimed.add(index);
                    sound(player, reading.merchant.giggle);
                    CampKit.refresh(player);
                    then(player, reading, index);
                });
    }

    /** What page {@code index}'s button does, once its payout (if any) is taken. */
    private static void then(ServerPlayer player, Reading reading, int index) {
        switch (reading.talk.pages().get(index).button().then()) {
            case MerchantTalk.Then.Next ignored -> page(player, index + 1);
            case MerchantTalk.Then.Close ignored -> { READING.remove(player.getUUID()); player.connection.send(ClientboundClearDialogPacket.INSTANCE); }
            case MerchantTalk.Then.Open open -> {
                READING.remove(player.getUUID());
                player.connection.send(ClientboundClearDialogPacket.INSTANCE);
                MerchantDialog.open(player, open.screen());
            }
        }
    }

    /** Closes the dialog and tells why, as a refused trade is told. */
    private static void end(ServerPlayer player, String reason) {
        READING.remove(player.getUUID());
        player.connection.send(ClientboundClearDialogPacket.INSTANCE);
        Notices.hint(player, reason);
    }

    /** The screen a talk ends in, or a right click opens at once. */
    static void open(ServerPlayer player, MerchantTalk.Screen screen) {
        switch (screen) {
            case WITCH_SHOP -> MonsterShop.openShop(player);
            case WITCH_EXCHANGE -> MonsterShop.openExchange(player);
            case TRADER_SHELF -> TraderShop.openShelf(player);
        }
    }

    private static void page(ServerPlayer player, int index) {
        var reading = READING.get(player.getUUID());
        if (reading == null) return;
        reading.page = index;
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog(reading.talk, index, reading.claimed, reading.merchant,
                player.registryAccess()))));
        reading.talk.pages().get(index).cue().ifPresent(cue -> sound(player, switch (cue) { case GIGGLE -> reading.merchant.giggle; }));
    }

    /** Page {@code index} of {@code talk}, its 「上一页」 skipping the {@code claimed} pages. */
    static MultiActionDialog dialog(MerchantTalk.Talk talk, int index, Set<Integer> claimed, Merchant merchant,
            HolderLookup.Provider registries) {
        var pages = talk.pages();
        var page = pages.get(index);
        var buttons = new ArrayList<ActionButton>();
        int previous = index - 1;
        while (previous >= 0 && claimed.contains(previous)) previous--;
        if (previous >= 0) buttons.add(button("上一页", "page/" + previous));
        boolean payout = page.payout().isPresent();
        buttons.add(button(page.button().label(), (payout ? "claim/" : "do/") + index));
        var title = Component.empty();
        String text = talk.title() + (pages.size() > 1 ? "（" + (index + 1) + "/" + pages.size() + "）" : "");
        if (merchant == Merchant.WITCH) title.append(runes("hex ")).append(text).append(runes(" hex"));
        else title.append(text);
        var body = new ArrayList<DialogBody>(page.blocks().stream().map(block -> RichDialogText.element(block, WIDTH, registries)).toList());
        page.payout().ifPresent(given -> {
            body.add(RichDialogText.rule(WIDTH));
            body.add(RichDialogText.beside(given.icon(), Component.literal(given.count()), WIDTH, registries));
            body.add(RichDialogText.rule(WIDTH));
        });
        // Every button is answered by the server (the next page, a clear, or a shop), so the page stays until then. Not
        // WAIT_FOR_RESPONSE: vanilla's waiting screen ignores a clear, so a claim that closes the talk (or is refused)
        // would leave the player there until its back button shows, five seconds on.
        var common = new CommonDialogData(title, Optional.of(Component.literal(talk.title())), true, false,
                DialogAction.NONE, body, List.of());
        return new MultiActionDialog(common, buttons, Optional.empty(), buttons.size());
    }

    private static ActionButton button(String label, String action) {
        return new ActionButton(new CommonButtonData(Component.literal(label), 100),
                Optional.of(new StaticAction(DialogClicks.click(ACTIONS, action))));
    }

    /** Letters drawn in the vanilla illager rune font, framing the witch's title like a spell. */
    private static MutableComponent runes(String letters) {
        return Component.literal(letters).withStyle(style -> style.withFont(RUNES).withColor(ChatFormatting.DARK_PURPLE));
    }

    /** {@code sound} from where the player stands, for this player alone. */
    static void sound(ServerPlayer player, SoundEvent sound) {
        player.connection.send(new ClientboundSoundPacket(Holder.direct(sound), SoundSource.NEUTRAL,
                player.getX(), player.getY(), player.getZ(), 1.0f, 1.0f, player.getRandom().nextLong()));
    }
}
