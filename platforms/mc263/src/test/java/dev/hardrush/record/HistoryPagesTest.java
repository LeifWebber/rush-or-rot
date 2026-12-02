package dev.hardrush.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.record.CareerRecord;
import dev.hardrush.core.record.ChampionRecord;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RoundHighlight;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundResult;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class HistoryPagesTest {
    private static final UUID ALEX = UUID.randomUUID();

    @Test void homeShowsTheChampionAndTheFirstFivePlaces() {
        var champion = new ChampionRecord(ALEX, "Alex", UUID.randomUUID(), 12, 5_025_678_000_000L, false, 2);
        var leaders = new ArrayList<LeaderboardEntry>();
        for (int i = 1; i <= 5; i++) leaders.add(new LeaderboardEntry(i, UUID.randomUUID(), "Runner" + i, i * 1_000_000_001L, UUID.randomUUID(), i));
        var page = HistoryPages.home(Optional.of(champion), leaders);
        String text = text(page);
        assertTrue(text.contains("现任冠军"));
        assertTrue(text.contains("Alex"));
        assertTrue(text.contains("第 12 轮夺冠 · 用时 1:23:45.678"));
        assertTrue(text.contains("已守擂 2 轮"));
        assertFalse(text.contains("计时存疑"));
        for (int i = 1; i <= 5; i++) assertTrue(text.contains("#" + i + " Runner" + i), "place " + i);
        assertTrue(text.contains("0:00:01.000"));
        assertEquals(List.of("完整榜单", "历届轮次", "我的生涯"), page.buttons().stream().map(HistoryPages.Button::label).toList());
        assertEquals(new HistoryPages.Go("career/self"), page.button("我的生涯").orElseThrow().action());
        assertEquals(6, faces(page), "the champion and five places each show a face");
    }

    @Test void homeWithoutAChampionKeepsTheSeatOpen() {
        var page = HistoryPages.home(Optional.empty(), List.of());
        assertTrue(text(page).contains("虚位以待"));
        assertTrue(text(page).contains("还没有有效的通关成绩"));
        var uncertain = HistoryPages.home(Optional.of(new ChampionRecord(ALEX, "Alex", UUID.randomUUID(), 3, 1, true, 0)), List.of());
        assertTrue(text(uncertain).contains("计时存疑"));
        assertTrue(text(uncertain).contains("新科冠军"));
    }

    @Test void aSuccessfulCardHighlightsItsWinnerAndLinksTheRules() {
        var round = history(new RoundResult(RoundResult.Kind.COMPLETED, ALEX, "FIRST_DRAGON_HUMAN_FINAL_HIT"), true, false);
        var highlights = List.of(new RoundHighlight(RoundHighlight.Title.NINE_LIVES, UUID.randomUUID(), "Lucky", 2),
                new RoundHighlight(RoundHighlight.Title.END_PIONEER, ALEX, "Alex", 60_000_000_000d));
        var page = HistoryPages.card(round, Optional.of(participant(ALEX, "Alex")), highlights, 41, 3);
        String text = text(page);
        assertEquals("第 7 轮成绩卡", page.title());
        assertTrue(text.contains("挑战成功"));
        assertTrue(text.contains("胜者 Alex"));
        assertTrue(text.contains("用时 0:20:00.123"));
        assertTrue(text.contains("成绩有效，计入最快通关榜"));
        assertTrue(text.indexOf("末地先锋") < text.indexOf("九死一生"), "titles keep their fixed order");
        assertFalse(text.contains("屠龙功臣"), "a title nobody earned is left out");
        assertTrue(text.contains("参赛 41 人"));
        assertTrue(text.contains("模组版本 1.2.3 · 难度 困难 · 种子 42"));
        assertTrue(text.contains(HistoryPages.RULES_URL_TEXT), "the address is written out for clients with web links off");
        assertEquals(new HistoryPages.Open(HistoryPages.RULES_URL), page.button("规则与数值说明").orElseThrow().action());
        assertEquals(new HistoryPages.Go("book/" + round.roundId() + "/1"), page.button("领取这一轮的战绩书").orElseThrow().action());
        assertEquals(new HistoryPages.Go("roster/" + round.roundId() + "/1/3"), page.button("全员名单").orElseThrow().action());
        assertTrue(page.button("名单分卷（共 2 卷）").isPresent(), "41 entrants fill two volumes");
        assertEquals(new HistoryPages.Go("rounds/3"), page.button("返回").orElseThrow().action());
    }

    @Test void aCardSaysWhatAwaitsReview() {
        var unknown = HistoryPages.card(history(new RoundResult(RoundResult.Kind.COMPLETED, null, "ADMIN"), false, false),
                Optional.empty(), List.of(), 2, 1);
        assertTrue(text(unknown).contains("胜者待核实"));
        assertTrue(text(unknown).contains("成绩有待管理员核实"));
        assertTrue(unknown.button("名单分卷（共 1 卷）").isEmpty());
        var untrusted = HistoryPages.card(history(new RoundResult(RoundResult.Kind.COMPLETED, ALEX, "FIRST_DRAGON_HUMAN_FINAL_HIT"), false, true),
                Optional.of(participant(ALEX, "Alex")), List.of(), 2, 1);
        assertTrue(text(untrusted).contains("胜者 Alex（待核实）"));
        assertTrue(text(untrusted).contains("（计时存疑）"));
    }

    @Test void aFailedCardHasNoWinnerButKeepsItsHighlights() {
        var page = HistoryPages.card(history(new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), false, false), Optional.empty(),
                List.of(new RoundHighlight(RoundHighlight.Title.TOP_HUNTER, ALEX, "Alex", 3)), 5, 1);
        String text = text(page);
        assertTrue(text.contains("挑战失败"));
        assertFalse(text.contains("胜者"));
        assertTrue(text.contains("所有人类都已阵亡"));
        assertTrue(text.contains("头号猎手 Alex · 以怪物身份击杀人类 3 次"));
        assertTrue(page.button("领取这一轮的战绩书").isPresent());
    }

    @Test void roundListPagesAndLinksEachCard() {
        var won = history(new RoundResult(RoundResult.Kind.COMPLETED, ALEX, "FIRST_DRAGON_HUMAN_FINAL_HIT"), true, false);
        var aborted = new RoundHistory(UUID.randomUUID(), 6, 1, RulesConfig.defaults(), new RoundResult(RoundResult.Kind.ABORTED, null, "x"),
                0, false, false, 1, Set.of(), "1.2.3");
        var page = HistoryPages.rounds(2, List.of(won, aborted), true, Map.of(won.roundId(), participant(ALEX, "Alex")));
        String text = text(page);
        assertTrue(text.contains("第 7 轮 · 成功 · Alex · 0:20:00.123"));
        assertTrue(text.contains("第 6 轮 · 中止"));
        assertEquals(new HistoryPages.Go("round/" + won.roundId() + "/2"), page.button("第 7 轮成绩卡").orElseThrow().action());
        assertEquals(new HistoryPages.Go("rounds/1"), page.button("上一页").orElseThrow().action());
        assertEquals(new HistoryPages.Go("rounds/3"), page.button("下一页").orElseThrow().action());
    }

    @Test void careerShowsAPersonalBestOnlyOnceOnTheBoard() {
        var winner = new CareerRecord(ALEX, "Alex", 9, 3, Optional.of(new CareerRecord.PersonalBest(UUID.randomUUID(), 4, 61_000_000_000L)),
                OptionalInt.of(2), 5, 11);
        String text = text(HistoryPages.career(ALEX, "fallback", Optional.of(winner)));
        assertTrue(text.contains("Alex 的生涯"));
        assertTrue(text.contains("参赛场数 9") && text.contains("夺冠次数 3") && text.contains("个人最快 0:01:01.000（第 4 轮）"));
        assertTrue(text.contains("当前榜上名次 第 2 名") && text.contains("进入过末地 5 轮") && text.contains("以怪物身份击杀人类 11 次"));
        var never = new CareerRecord(ALEX, "Alex", 1, 0, Optional.empty(), OptionalInt.empty(), 0, 0);
        assertFalse(text(HistoryPages.career(ALEX, "fallback", Optional.of(never))).contains("个人最快"));
        assertTrue(text(HistoryPages.career(ALEX, "Steve", Optional.empty())).contains("还没有参赛记录"));
    }

    @Test void rulesAddressDecodesToTheWrittenOne() {
        assertEquals(HistoryPages.RULES_URL_TEXT, URLDecoder.decode(HistoryPages.RULES_URL, StandardCharsets.UTF_8));
        assertTrue(HistoryPages.RULES_URL.chars().allMatch(c -> c < 127), "the link itself is plain ASCII");
    }

    /** A face draws no text; the space beside it is kept, so two spaces read as one here. */
    private static String text(HistoryPages.Page page) { return page.plain().replace("  ", " "); }

    private static int faces(HistoryPages.Page page) {
        int n = 0;
        for (var block : page.blocks()) for (var line : block.lines()) for (var span : line.spans()) if (span instanceof HistoryPages.Face) n++;
        return n;
    }

    private static RoundHistory history(RoundResult result, boolean trusted, boolean uncertain) {
        var rules = RulesConfig.defaults().withDifficulty(dev.hardrush.core.config.Difficulty.HARD);
        return new RoundHistory(UUID.randomUUID(), 7, 42, rules, result, 1_200_123_000_000L, uncertain, trusted, 1, Set.of(), "1.2.3");
    }

    private static ParticipantRecord participant(UUID id, String name) {
        return new ParticipantRecord(id, name, 0, 1, 0, 0, 0, null, ParticipantRole.HUMAN_ACTIVE, Set.of());
    }
}
