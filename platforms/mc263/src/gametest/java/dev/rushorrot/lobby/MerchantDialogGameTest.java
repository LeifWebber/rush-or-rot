package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.MerchantTalk;
import dev.rushorrot.core.text.RichText;
import dev.rushorrot.core.lobby.TraderTalk;
import dev.rushorrot.core.lobby.WitchTalk;
import dev.rushorrot.core.round.CreeperTicket;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.disguise.MonsterSkin;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Holder;
import net.minecraft.data.AtlasIds;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.ObjectContents;
import net.minecraft.network.chat.contents.objects.AtlasSprite;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * Every page of every merchant talk (docs/plan/复生补给解锁与商人对话.md 3, 5) crosses the native dialog codec intact:
 * heads, the items drawn inline before the currencies and the totem, and the payout's item. How it looks on a real
 * client is a manual check.
 */
public final class MerchantDialogGameTest {
    @GameTest(maxTicks = 20)
    public void everyPageOfEveryTalkSurvivesTheNativeDialogCodec(GameTestHelper test) {
        var talks = talks();
        for (var talk : talks) {
            for (int i = 0; i < talk.pages().size(); i++) {
                var merchant = talk.title().startsWith("女巫") ? MerchantDialog.Merchant.WITCH : MerchantDialog.Merchant.TRADER;
                var sent = MerchantDialog.dialog(talk, i, Set.of(), merchant, test.getLevel().registryAccess());
                var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
                try {
                    ClientboundShowDialogPacket.STREAM_CODEC.encode(bytes, new ClientboundShowDialogPacket(Holder.direct(sent)));
                    var received = ClientboundShowDialogPacket.STREAM_CODEC.decode(bytes).dialog().value();
                    test.assertValueEqual(received, sent, talk.title() + " page " + (i + 1) + " decodes as sent");
                } finally { bytes.release(); }
                var page = talk.pages().get(i);
                var parts = parts(sent).toList();
                var spans = spans(page).toList();
                long items = spans.stream().filter(RichText.Item.class::isInstance).count();
                long sprites = parts.stream().filter(part -> part.getContents() instanceof ObjectContents object
                        && object.contents() instanceof AtlasSprite sprite && sprite.atlas().equals(AtlasIds.ITEMS)).count();
                test.assertValueEqual(sprites, items, talk.title() + " page " + (i + 1) + " draws every inline item from the item atlas");
                // Each face the page names is drawn, in order, as that monster's head.
                var drawn = parts.stream().filter(part -> part.getContents() instanceof ObjectContents object
                        && object.contents() instanceof PlayerSprite).map(part -> ((PlayerSprite) ((ObjectContents) part.getContents()).contents()).player()).toList();
                var named = spans.stream().filter(RichText.Face.class::isInstance)
                        .map(span -> MonsterSkin.head(((RichText.Face) span).head().name().toLowerCase(java.util.Locale.ROOT))).toList();
                test.assertValueEqual(drawn, named, talk.title() + " page " + (i + 1) + " draws every face as its monster's head");
                long payoutIcons = sent.common().body().stream().filter(body -> body instanceof ItemBody item
                        && item.description().map(text -> text.contents().getString().startsWith("x ")).orElse(false)).count();
                test.assertValueEqual(payoutIcons, page.payout().isPresent() ? 1L : 0L, "A payout shows its item and count once");
                var buttons = sent.actions().stream().map(button -> button.button().label().getString()).toList();
                test.assertValueEqual(buttons.getLast(), page.button().label(), "The page's own button comes last");
                test.assertValueEqual(buttons.contains("上一页"), i > 0, "Every page but the first goes back");
                // Vanilla's waiting screen ignores the clear that ends a talk, so no page may send the player there.
                test.assertValueEqual(sent.common().afterAction(), DialogAction.NONE,
                        talk.title() + " page " + (i + 1) + " stays until the server answers");
            }
        }
        // The guide's faces, page by page: the three booths' monsters, the piglin aside, the three again by the fund.
        var guide = talks.getFirst();
        test.assertValueEqual(guide.title(), WitchTalk.GUIDE_TITLE, "The first talk is her guide");
        var faces = guide.pages().stream().map(page -> spans(page).filter(RichText.Face.class::isInstance)
                .map(span -> ((RichText.Face) span).head()).toList()).toList();
        var booths = List.of(RichText.Head.ZOMBIE, RichText.Head.SKELETON, RichText.Head.CREEPER);
        int fund = 0;
        while (guide.pages().get(fund).payout().isEmpty()) fund++;
        test.assertTrue(faces.get(1).equals(booths) && faces.get(2).equals(List.of(RichText.Head.PIGLIN))
                        && faces.get(fund).equals(booths),
                "The guide shows the booths' monsters, then the piglin, then the booths again by the fund: " + faces);
        test.assertValueEqual(faces.stream().mapToInt(List::size).sum(), 7, "No other face in the guide: " + faces);
        test.succeed();
    }

    /** A claimed page is skipped going back: the page after it goes back past it. */
    @GameTest(maxTicks = 20)
    public void goingBackSkipsAClaimedPage(GameTestHelper test) {
        var talk = ((MerchantTalk.Visit.Dialog) WitchTalk.visit(monster(0, dues(2, 32, 60, 0), MerchantRecord.NONE))).talk();
        int payout = 0;
        while (talk.pages().get(payout).payout().isEmpty()) payout++;
        var after = MerchantDialog.dialog(talk, payout + 1, Set.of(payout), MerchantDialog.Merchant.WITCH,
                test.getLevel().registryAccess());
        var back = after.actions().getFirst().action().orElseThrow();
        test.assertTrue(back.toString().contains("page/" + (payout - 1)), "Back goes past the claimed page: " + back);
        test.succeed();
    }

    /** Every span the page's paragraphs say, in order. */
    private static Stream<RichText.Span> spans(MerchantTalk.Page page) {
        return page.blocks().stream().flatMap(block -> block instanceof RichText.Paragraph p ? p.lines().stream() : Stream.empty())
                .flatMap(line -> line.spans().stream());
    }

    private static Stream<Component> parts(MultiActionDialog dialog) {
        return dialog.common().body().stream().flatMap(body -> switch (body) {
            case PlainMessage message -> Stream.of(message.contents());
            case ItemBody item -> item.description().stream().map(PlainMessage::contents);
            default -> Stream.empty();
        }).flatMap(MerchantDialogGameTest::flatten);
    }

    private static Stream<Component> flatten(Component component) {
        return Stream.concat(Stream.of(component), component.getSiblings().stream().flatMap(MerchantDialogGameTest::flatten));
    }

    /** Every talk either merchant has, with something owed wherever a talk can hand it over. */
    private static List<MerchantTalk.Talk> talks() {
        var guideSeen = MerchantRecord.NONE.with(MerchantRecord.Memo.WITCH_GUIDE);
        var totemSeen = guideSeen.with(MerchantRecord.Memo.WITCH_TOTEM_TALK);
        var traderSeen = MerchantRecord.NONE.with(MerchantRecord.Memo.TRADER_GUIDE);
        return Stream.of(
                WitchTalk.visit(monster(0, dues(2, 32, 60, 0), MerchantRecord.NONE)),
                WitchTalk.visit(monster(0, dues(4, 68, 108, 0), guideSeen)),
                WitchTalk.visit(monster(1, dues(1, 0, 28, 40), guideSeen)),
                WitchTalk.visit(monster(1, dues(1, 0, 28, 0), guideSeen)),
                WitchTalk.afterTotemBought(monster(1, dues(1, 0, 28, 40), guideSeen)),
                WitchTalk.visit(monster(1, dues(1, 0, 28, 40), totemSeen)),
                TraderTalk.visit(monster(0, dues(4, 68, 108, 0), MerchantRecord.NONE)),
                TraderTalk.visit(monster(1, dues(2, 0, 60, 0), traderSeen)))
                .map(visit -> ((MerchantTalk.Visit.Dialog) visit).talk()).toList();
    }

    private static MonsterWallet.Dues dues(int stars, int coins, int emeralds, int spent) {
        return new MonsterWallet.Dues(stars, coins, emeralds, spent, 0);
    }

    private static Participant monster(int charges, MonsterWallet.Dues dues, MerchantRecord record) {
        var wallet = new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(), List.of(), List.of(), 0, Map.of(), "", 0,
                CreeperTicket.NONE, 0, 0, Map.of(), Map.of(), dues);
        return Participant.of(new UUID(4, 2), "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.lifeSequence = 1; d.joinedAtChallengeNanos = 0;
            d.revivalCharges = charges; d.wallet = wallet; d.merchant = record;
        });
    }
}
