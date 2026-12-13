package dev.rushorrot.record;

import dev.rushorrot.core.book.SafeBookText;
import dev.rushorrot.core.record.*;
import dev.rushorrot.round.RoundSession;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Shared bounded queries and literal presentation for the administrator history commands. */
public final class HistoryQueries {
    public static final int PAGE_SIZE = 20;
    private final RoundSession session;
    public HistoryQueries(RoundSession session) { this.session = Objects.requireNonNull(session); }
    public CompletableFuture<List<RoundHistory>> recent(int page) { return session.records().history(PAGE_SIZE + 1, offset(page)); }
    public CompletableFuture<Optional<RoundHistory>> resolve(String input) {
        try {
            return input.matches("[1-9][0-9]{0,18}") ? session.records().historyBySequence(Long.parseLong(input)) : session.records().history(UUID.fromString(input));
        } catch (IllegalArgumentException error) { return CompletableFuture.failedFuture(error); }
    }
    public CompletableFuture<List<ParticipantRecord>> participants(UUID round, int page) { return session.records().participants(round, PAGE_SIZE + 1, offset(page)); }
    /** The head of the server's single fastest-clear board. */
    public CompletableFuture<List<LeaderboardEntry>> leaders() { return session.records().leaderboard(10, 0); }
    private static int offset(int page) {
        if (page < 1 || page > 10000) throw new IllegalArgumentException("历史页码超出范围");
        return (page - 1) * PAGE_SIZE;
    }
    public static String line(RoundHistory row) {
        return "第 " + row.sequence() + " 轮 · " + switch(row.result().kind()) { case COMPLETED -> "通关"; case FAILED -> "失败"; case ABORTED -> "中止"; }
                + " · " + RoundTab.duration(row.challengeMillis()) + "（" + row.challengeMillis() + " ms）· "
                + (row.leaderboardEligible() ? "计入最快榜" : "保留／待核验");
    }
    /** One round's full record, with the mod version that settled it: rule values are built in, so the version is what tells them. */
    public static List<String> details(RoundCard card) {
        var row = card.round();
        return List.of(line(row), "种子 " + row.seed(),
                "难度 " + row.rules().difficulty() + " · 怪猎速通 " + safe(card.rushOrRotVersion()),
                "胜者UUID " + (row.result().winner() == null ? "无／待核验" : row.result().winner()),
                "原因 " + safe(row.result().reason()) + " · 计时待核验 " + row.timingUncertain() + " · 胜者已确立 " + row.trustedWinner(),
                "进度集合 " + (row.advancementSetFingerprints().isEmpty() ? "未采集" : String.join(",", row.advancementSetFingerprints().stream().sorted().toList())),
                "书版 " + row.edition() + " · 已发书册保留原快照");
    }
    public static String participant(ParticipantRecord p) {
        return safe(p.playerName()) + " · 人类 " + RoundTab.duration(p.humanMillis()) + " · 死亡 " + p.deathCount() + "／复生 "
                + p.revivalCount() + " · 进度 " + p.advancementCount() + " · 末地 "
                + (p.firstEndNanos() == null ? "未进入" : RoundTab.duration(p.firstEndNanos()/1_000_000)) + " · " + p.finalRole();
    }
    public static String leader(LeaderboardEntry row) { return "第 " + row.rank() + " 名 · " + safe(row.playerName()) + " · "
            + RaceTime.format(row.challengeMillis()) + "（" + row.challengeMillis() + " ms）· 第 " + row.round().sequence() + " 轮"; }
    private static String safe(String text) { return SafeBookText.literal(text, 1024); }
}
