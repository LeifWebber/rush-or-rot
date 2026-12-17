package dev.rushorrot.record;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.Career;
import dev.rushorrot.core.record.Champion;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.RoundCard;
import dev.rushorrot.core.record.RoundHighlights;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.record.RoundListing;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.core.round.RoundResult;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.ObjectContents;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * Every record desk page crosses the native dialog codec a vanilla client decodes, in each state it can show, and says
 * what the records say. How it looks on a real client is a manual check; the desk in the camp is driven by the full-flow
 * test.
 */
public final class RecordDeskGameTest {
    private static final PlayerSkin SKIN = new PlayerSkin("c2tpbg==", "c2ln");

    @GameTest(maxTicks = 20)
    public void everyPageSurvivesTheNativeDialogCodec(GameTestHelper test) {
        var a = UUID.randomUUID(); var b = UUID.randomUUID(); var c = UUID.randomUUID(); var viewer = UUID.randomUUID();
        var won = completed(7, a, 3_723_456, false);
        var tie = completed(8, b, 3_723_456, false);
        var champion = new Champion(c, "离线 玩家", null, completed(9, c, 4_000_000, true), 2);
        var fastest = new ArrayList<LeaderboardEntry>(List.of(new LeaderboardEntry(1, a, "Alex", SKIN, won),
                new LeaderboardEntry(1, b, "Bea", null, tie)));
        for (int n = 3; n <= 11; n++) {
            var id = UUID.randomUUID();
            fastest.add(new LeaderboardEntry(n, id, "Runner" + n, n % 2 == 0 ? SKIN : null, completed(10 + n, id, 3_800_000L + n, false)));
        }
        var winner = record(a, "Alex", SKIN, 0, 0);
        var hunter = record(b, "Bea", null, 3, 0);
        var revived = record(c, "离线 玩家", SKIN, 0, 2);
        var highlights = new RoundHighlights(Optional.of(winner), Optional.of(hunter), Optional.of(hunter), Optional.of(revived));
        var card = new RoundCard(won, "0.9.0", 3, Optional.of(winner), highlights, Optional.empty());
        var failed = history(5, new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), false, false);
        var aborted = history(4, new RoundResult(RoundResult.Kind.ABORTED, null, "admin typed text"), false, false);
        var pending = history(6, new RoundResult(RoundResult.Kind.COMPLETED, a, "FIRST_DRAGON_HUMAN_FINAL_HIT"), false, false);
        var listings = List.of(new RoundListing(champion.round(), Optional.of(revived)), new RoundListing(won, Optional.of(winner)),
                new RoundListing(pending, Optional.empty()), new RoundListing(failed, Optional.empty()), new RoundListing(aborted, Optional.empty()));
        var roster = IntStream.range(0, RecordDeskPages.ROSTER_PAGE + 1)
                .mapToObj(n -> record(UUID.randomUUID(), "Entrant" + n, n % 2 == 0 ? SKIN : null, 0, n)).toList();
        var career = new Career(a, "Alex", SKIN, 12, 3, Optional.of(won), Optional.of(1), 5, 4);
        var newcomer = new Career(b, "Bea", null, 1, 0, Optional.empty(), Optional.empty(), 0, 0);

        var empty = RecordDeskPages.front(Optional.empty(), List.of(), viewer);
        var front = RecordDeskPages.front(Optional.of(champion), fastest.subList(0, RecordDeskPages.FRONT_FASTEST), viewer);
        var fullCard = RecordDeskPages.card(card, 2, Optional.empty());
        var pages = List.of(empty, front,
                RecordDeskPages.board(List.of(), 1), RecordDeskPages.board(fastest, 1), RecordDeskPages.board(fastest.subList(10, 11), 2),
                RecordDeskPages.rounds(List.of(), 1), RecordDeskPages.rounds(listings, 1), RecordDeskPages.rounds(listings, 3),
                fullCard, RecordDeskPages.card(card, 1, Optional.of("背包满了，空出一格再来领")),
                RecordDeskPages.card(new RoundCard(failed, "0.9.0", 0, Optional.empty(), RoundHighlights.NONE, Optional.empty()), 1, Optional.empty()),
                RecordDeskPages.card(new RoundCard(pending, "0.9.0", 41, Optional.empty(), RoundHighlights.NONE, Optional.empty()), 1, Optional.empty()),
                RecordDeskPages.card(new RoundCard(champion.round(), "0.9.0", 2, Optional.of(revived), RoundHighlights.NONE, Optional.empty()), 1, Optional.empty()),
                RecordDeskPages.card(new RoundCard(aborted, "0.9.0", 2, Optional.empty(), RoundHighlights.NONE, Optional.empty()), 1, Optional.empty()),
                RecordDeskPages.roster(won, roster, 1, 1), RecordDeskPages.roster(won, roster.subList(0, 1), 2, 1), RecordDeskPages.roster(won, List.of(), 3, 1),
                RecordDeskPages.career(a, Optional.of(career), null, true), RecordDeskPages.career(b, Optional.of(newcomer), "Bea", false),
                RecordDeskPages.career(c, Optional.empty(), null, false), RecordDeskPages.career(viewer, Optional.empty(), "Viewer", true),
                RecordDeskPages.missingRound(1), RecordDeskPages.unavailable());
        for (int i = 0; i < pages.size(); i++) {
            var sent = pages.get(i);
            var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
            try {
                ClientboundShowDialogPacket.STREAM_CODEC.encode(bytes, new ClientboundShowDialogPacket(Holder.direct(sent)));
                var received = ClientboundShowDialogPacket.STREAM_CODEC.decode(bytes).dialog().value();
                test.assertValueEqual(received, sent, "Page " + i + " decodes as sent");
            } finally { bytes.release(); }
            for (var button : buttons(sent)) {
                test.assertFalse(hasObject(button.button().label()), "Button labels carry words only: " + button.button().label().getString());
            }
            test.assertTrue(sent.exitAction().flatMap(ActionButton::action).isPresent(), "Closing is a request the server answers");
            // Vanilla's waiting screen ignores the clear that answers 关闭, leaving a five-second back button.
            test.assertValueEqual(sent.common().afterAction(), DialogAction.NONE, "Page " + i + " stays until the server answers");
            test.assertValueEqual(sent.common().pause(), false, "The desk never pauses");
        }

        var emptyText = DeskScreens.text(empty);
        test.assertTrue(emptyText.contains("虚位以待") && emptyText.contains("还没有通关成绩"), "No champion and no clears are said plainly");
        var frontText = DeskScreens.text(front);
        test.assertTrue(frontText.contains("离线 玩家") && frontText.contains("第 9 轮夺冠") && frontText.contains("1:06:40.000（计时存疑）")
                && frontText.contains("已守擂 2 轮"), "The champion's head line: name, round, time and defenses");
        test.assertTrue(frontText.contains("1.  Alex  1:02:03.456") && frontText.contains("1.  Bea  1:02:03.456")
                && frontText.contains("5.  Runner5"), "The first five, ties sharing rank one: " + frontText);
        test.assertFalse(frontText.contains("Runner6"), "Only five on the first screen");
        test.assertValueEqual(count(frontText, "纪录保持者"), 2, "Both holders of the record are marked");
        test.assertValueEqual(heads(front), 6, "A head for the champion and each of the five");
        test.assertValueEqual(labels(front), List.of("完整榜单", "历届轮次", "我的生涯"), "First screen buttons");
        test.assertValueEqual(DeskScreens.path(front, "我的生涯"), "career/" + viewer, "My career is the viewer's own");
        test.assertTrue(skinned(front, a) && !skinned(front, b), "Recorded skins drawn, the default head without one");

        test.assertTrue(labels(RecordDeskPages.board(fastest, 1)).equals(List.of("下一页", "返回首屏"))
                && labels(RecordDeskPages.board(fastest.subList(10, 11), 2)).equals(List.of("上一页", "返回首屏")), "Board paging stops at its edges");
        test.assertTrue(DeskScreens.text(RecordDeskPages.board(fastest, 1)).contains("· 第 7 轮") && !DeskScreens.text(RecordDeskPages.board(fastest, 1)).contains("Runner11"),
                "A board page shows ten, each with its round");
        var roundsPage = RecordDeskPages.rounds(listings, 1);
        test.assertTrue(DeskScreens.text(roundsPage).contains("第 6 轮 · 成功 · 胜者待核实") && DeskScreens.text(roundsPage).contains("第 5 轮 · 失败 · 历时 0:00:01")
                && DeskScreens.text(roundsPage).contains("第 4 轮 · 中止"), "Every result in the round list");
        test.assertValueEqual(DeskScreens.path(roundsPage, "第 7 轮"), "card/" + won.roundId() + "/1", "A round's button opens its card");

        var cardText = DeskScreens.text(fullCard);
        test.assertTrue(cardText.contains("胜者  Alex") && cardText.contains("用时 1:02:03.456"), "The winner and time stand out");
        for (var title : List.of("末地先锋", "屠龙功臣", "头号猎手  Bea · 击杀 3 人", "九死一生  离线 玩家 · 复生 2 次", "参赛 3 人",
                "怪猎速通 0.9.0 · 难度 ", "种子 42", dev.rushorrot.RulesVersion.SHEET_TEXT)) {
            test.assertTrue(cardText.contains(title), "Score card shows " + title + ": " + cardText);
        }
        test.assertValueEqual(fullCard.common().afterAction(), DialogAction.NONE, "The card stays behind the link prompt");
        var link = buttons(fullCard).stream().filter(button -> button.button().label().getString().equals("规则与数值说明")).findFirst().orElseThrow();
        test.assertValueEqual(link.action().map(action -> ((StaticAction) action).value()).orElseThrow(), new ClickEvent.OpenUrl(dev.rushorrot.RulesVersion.url()),
                "The rules button opens the current rules version's section of the published sheet");
        test.assertTrue(dev.rushorrot.RulesVersion.SHEET_URL.toString().endsWith("/docs/%E8%A7%84%E5%88%99%E5%85%AC%E7%A4%BA/"
                + "%E8%A7%84%E5%88%99%E4%B8%8E%E6%95%B0%E5%80%BC%E8%AF%B4%E6%98%8E.md"), "Chinese path segments are URL-encoded");
        test.assertValueEqual(DeskScreens.path(fullCard, "领取这一轮的战报"), "book/" + won.roundId() + "/2", "The report is claimed at once");
        var many = RecordDeskPages.card(new RoundCard(pending, "0.9.0", 41, Optional.empty(), RoundHighlights.NONE, Optional.empty()), 1, Optional.empty());
        test.assertValueEqual(DeskScreens.path(many, "领取这一轮的战报"), "book/" + pending.roundId() + "/1", "However many took part, one report");
        var limited = DeskScreens.text(RecordDeskPages.card(card, 1, Optional.of("领得太快了 · " + dev.rushorrot.notice.Notices.key(5) + " 秒后再试")));
        test.assertTrue(limited.contains("领得太快了 · 5 秒后再试") && !limited.contains("**"), "A refusal on the card reads like the action bar: " + limited);
        test.assertTrue(DeskScreens.text(many).contains("胜者有待管理员核实"), "An unverified winner is said so");
        test.assertTrue(DeskScreens.text(RecordDeskPages.career(a, Optional.of(career), null, true)).contains("个人最快 1:02:03.456（第 7 轮）"),
                "A winner's career shows their best");
        test.assertFalse(DeskScreens.text(RecordDeskPages.career(b, Optional.of(newcomer), "Bea", false)).contains("个人最快"), "No best without a clear");
        var seasonal = DeskScreens.text(RecordDeskPages.career(a, Optional.of(career), null, true, Optional.of("第 2 赛季")));
        test.assertTrue(seasonal.startsWith("第 2 赛季 · 我的生涯"), "A second season names itself on the career: " + seasonal);
        test.assertTrue(DeskScreens.text(RecordDeskPages.career(viewer, Optional.empty(), "Viewer", true, Optional.of("第 2 赛季")))
                .contains("本赛季还没有打完过一轮"), "A new season's empty career says so");
        test.succeed();
    }

    private static RoundHistory completed(long sequence, UUID winner, long millis, boolean uncertain) {
        return new RoundHistory(UUID.randomUUID(), sequence, 42, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.COMPLETED, winner, "FIRST_DRAGON_HUMAN_FINAL_HIT"), millis * 1_000_000, uncertain, true, 1, Set.of());
    }

    private static RoundHistory history(long sequence, RoundResult result, boolean uncertain, boolean trusted) {
        return new RoundHistory(UUID.randomUUID(), sequence, 42, RulesConfig.defaults(), result, 1_000_000_000L, uncertain, trusted, 1, Set.of());
    }

    private static ParticipantRecord record(UUID id, String name, PlayerSkin skin, int kills, int revivals) {
        return new ParticipantRecord(id, name, 0, 60_000_000_000L, revivals, revivals, 3, 1_000_000_000L, ParticipantRole.HUMAN_ACTIVE,
                Set.of(), skin, kills, kills == 0 ? null : 5L, revivals == 0 ? null : 7L, 10, 1L);
    }

    private static List<ActionButton> buttons(MultiActionDialog dialog) { return dialog.actions(); }

    private static List<String> labels(MultiActionDialog dialog) {
        return dialog.actions().stream().map(button -> button.button().label().getString()).toList();
    }

    private static int count(String text, String part) { return text.split(part, -1).length - 1; }

    private static int heads(MultiActionDialog dialog) {
        int heads = 0;
        for (var body : dialog.common().body()) if (body instanceof PlainMessage message) heads += objects(message.contents()).size();
        return heads;
    }

    private static boolean skinned(MultiActionDialog dialog, UUID player) {
        for (var body : dialog.common().body()) if (body instanceof PlainMessage message) {
            for (var sprite : objects(message.contents())) {
                var profile = sprite.player().partialProfile();
                if (profile.id().equals(player)) return !profile.properties().get("textures").isEmpty();
            }
        }
        throw new AssertionError("No head for " + player);
    }

    private static List<PlayerSprite> objects(Component component) {
        var found = new ArrayList<PlayerSprite>();
        if (component.getContents() instanceof ObjectContents object && object.contents() instanceof PlayerSprite sprite) found.add(sprite);
        for (var sibling : component.getSiblings()) found.addAll(objects(sibling));
        return found;
    }

    private static boolean hasObject(Component component) {
        return component.getContents() instanceof ObjectContents || component.getSiblings().stream().anyMatch(RecordDeskGameTest::hasObject);
    }
}
