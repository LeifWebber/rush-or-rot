package dev.hardrush.record;

import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.record.CareerRecord;
import dev.hardrush.core.record.ChampionRecord;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantProfile;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RoundHighlight;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundResult;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.ObjectContents;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * Every page of the history desk crosses the native dialog codec intact, faces with and without a saved skin included,
 * and the rules button carries a real open-link action. Opening the desk from the camp is covered by the full flow
 * ({@code FullFlowGameTest}); how the pages look on a real client is a manual check.
 */
public final class HistoryDialogGameTest {
    private static final UUID ALEX = UUID.randomUUID();
    private static final UUID STEVE = UUID.randomUUID();

    @GameTest(maxTicks = 20)
    public void everyPageSurvivesTheNativeDialogCodec(GameTestHelper test) {
        var skins = Map.of(ALEX, new ParticipantProfile(UUID.randomUUID(), ALEX, "ZXhhbXBsZQ==", "c2lnbmF0dXJl"),
                STEVE, new ParticipantProfile(UUID.randomUUID(), STEVE, "ZXhhbXBsZQ==", null));
        var won = history(new RoundResult(RoundResult.Kind.COMPLETED, ALEX, "FIRST_DRAGON_HUMAN_FINAL_HIT"), true);
        var pending = history(new RoundResult(RoundResult.Kind.COMPLETED, null, "ADMIN"), false);
        var failed = history(new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), false);
        var highlights = List.of(new RoundHighlight(RoundHighlight.Title.END_PIONEER, ALEX, "Alex", 1e9),
                new RoundHighlight(RoundHighlight.Title.DRAGON_SLAYER, STEVE, "Steve", 120.5),
                new RoundHighlight(RoundHighlight.Title.TOP_HUNTER, UUID.randomUUID(), "A name far longer than sixteen", 2),
                new RoundHighlight(RoundHighlight.Title.NINE_LIVES, UUID.randomUUID(), "空 格", 1));
        var roster = List.of(participant(ALEX, "Alex"), participant(STEVE, "Steve"));
        var pages = List.of(
                HistoryPages.home(Optional.of(new ChampionRecord(ALEX, "Alex", won.roundId(), 7, 1, false, 3)), leaders()),
                HistoryPages.home(Optional.empty(), List.of()),
                HistoryPages.board(leaders(), 1, 2),
                HistoryPages.rounds(1, List.of(won, pending, failed), true, Map.of(won.roundId(), participant(ALEX, "Alex"))),
                HistoryPages.card(won, Optional.of(participant(ALEX, "Alex")), highlights, 41, 1),
                HistoryPages.card(pending, Optional.empty(), List.of(), 1, 1),
                HistoryPages.card(failed, Optional.empty(), highlights.subList(2, 4), 3, 2),
                HistoryPages.roster(won, roster, 1, 1, 1),
                HistoryPages.volumes(won, 25, 2, 1),
                HistoryPages.career(ALEX, "Alex", Optional.of(new CareerRecord(ALEX, "Alex", 4, 1,
                        Optional.of(new CareerRecord.PersonalBest(won.roundId(), 7, 1)), OptionalInt.of(1), 2, 5))),
                HistoryPages.career(STEVE, "Steve", Optional.empty()),
                HistoryPages.failure("rounds/1"));
        int faces = 0;
        for (var page : pages) {
            var sent = HistoryDialog.dialog(page, skins);
            test.assertValueEqual(decoded(test, sent), sent, page.title() + " decodes as sent");
            for (var body : sent.common().body()) if (body instanceof PlainMessage message) faces += objects(message.contents());
        }
        test.assertTrue(faces > 20, "Faces travel as player sprites, saved skin or not: " + faces);
        test.succeed();
    }

    @GameTest(maxTicks = 20)
    public void homeNamesTheChampionAndTheFirstFive(GameTestHelper test) {
        var page = HistoryPages.home(Optional.of(new ChampionRecord(ALEX, "Alex", UUID.randomUUID(), 7, 1, false, 3)), leaders());
        var sent = decoded(test, HistoryDialog.dialog(page, Map.of()));
        String body = body(sent);
        test.assertTrue(body.contains("现任冠军") && body.contains("Alex") && body.contains("已守擂 3 轮"), "Champion on the first page: " + body);
        for (int i = 1; i <= 5; i++) test.assertTrue(body.contains("Runner" + i), "Place " + i + " on the first page");
        test.assertFalse(body.contains("Runner6"), "Only the first five places");
        test.assertValueEqual(sent.actions().stream().map(a -> a.button().label().getString()).toList(),
                List.of("完整榜单", "历届轮次", "我的生涯"), "First page buttons");
        test.succeed();
    }

    @GameTest(maxTicks = 20)
    public void rulesButtonOpensTheRulesPage(GameTestHelper test) {
        var won = history(new RoundResult(RoundResult.Kind.COMPLETED, ALEX, "FIRST_DRAGON_HUMAN_FINAL_HIT"), true);
        var sent = decoded(test, HistoryDialog.dialog(HistoryPages.card(won, Optional.of(participant(ALEX, "Alex")), List.of(), 1, 1), Map.of()));
        var rules = sent.actions().stream().filter(a -> a.button().label().getString().equals("规则与数值说明")).findFirst().orElseThrow();
        var click = rules.action().filter(StaticAction.class::isInstance).map(a -> ((StaticAction) a).value()).orElseThrow();
        test.assertTrue(click instanceof ClickEvent.OpenUrl open && open.uri().toString().equals(HistoryPages.RULES_URL),
                "The rules button opens the published rules: " + click);
        test.assertTrue(body(sent).contains(HistoryPages.RULES_URL_TEXT), "The address is written out beside it");
        var book = sent.actions().stream().filter(a -> a.button().label().getString().equals("领取这一轮的战绩书")).findFirst().orElseThrow();
        test.assertTrue(book.action().map(a -> ((StaticAction) a).value()).filter(c -> c instanceof ClickEvent.Custom custom
                && custom.id().getPath().equals("history/book/" + won.roundId() + "/1")).isPresent(), "The book button asks the server");
        test.succeed();
    }

    private static MultiActionDialog decoded(GameTestHelper test, MultiActionDialog sent) {
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
        try {
            ClientboundShowDialogPacket.STREAM_CODEC.encode(bytes, new ClientboundShowDialogPacket(Holder.direct(sent)));
            return (MultiActionDialog) ClientboundShowDialogPacket.STREAM_CODEC.decode(bytes).dialog().value();
        } finally { bytes.release(); }
    }

    static String body(MultiActionDialog dialog) {
        var out = new StringBuilder(dialog.common().title().getString());
        for (var body : dialog.common().body()) if (body instanceof PlainMessage message) out.append('\n').append(message.contents().getString());
        return out.toString();
    }

    private static int objects(Component text) {
        int n = text.getContents() instanceof ObjectContents ? 1 : 0;
        for (var part : text.getSiblings()) n += objects(part);
        return n;
    }

    private static List<LeaderboardEntry> leaders() {
        var out = new ArrayList<LeaderboardEntry>();
        for (int i = 1; i <= 6; i++) out.add(new LeaderboardEntry(i, i == 1 ? ALEX : UUID.randomUUID(), "Runner" + i, i * 1_000_000_007L, UUID.randomUUID(), i));
        return out;
    }

    private static RoundHistory history(RoundResult result, boolean trusted) {
        return new RoundHistory(UUID.randomUUID(), 7, 42, RulesConfig.defaults(), result, 1_200_123_000_000L, false, trusted, 1, Set.of(), "test");
    }

    private static ParticipantRecord participant(UUID id, String name) {
        return new ParticipantRecord(id, name, 0, 1, 0, 0, 0, 5L, ParticipantRole.MONSTER_LOBBY, Set.of());
    }
}
