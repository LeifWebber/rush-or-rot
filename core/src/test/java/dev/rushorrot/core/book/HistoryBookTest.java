package dev.rushorrot.core.book;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.BookPort;
import dev.rushorrot.core.api.OperationResult;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.book.BookPage.Face;
import dev.rushorrot.core.book.BookPage.Hover;
import dev.rushorrot.core.book.BookPage.Text;
import dev.rushorrot.core.book.BookPage.Tone;
import dev.rushorrot.core.book.BookPage.TurnTo;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.BookClaim;
import dev.rushorrot.core.record.Career;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.core.round.RoundResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class HistoryBookTest {
    private static final UUID WINNER = UUID.randomUUID();
    private static final UUID READER = UUID.randomUUID();

    // ---- Text safety and widths -------------------------------------------------------------------------------------

    @Test void literalSanitizesNamesWithoutInterpretingPlayerText() {
        String name = "§cAdmin\n/run_command\u202e\ud800";
        String value = SafeBookText.literal(name, 64);
        assertFalse(value.contains("§")); assertFalse(value.contains("\n"));
        assertFalse(value.contains("\u202e")); assertFalse(value.contains("\ud800"));
        assertTrue(value.contains("/run_command"));
        assertTrue(SafeBookText.isLiteral(value)); assertFalse(SafeBookText.isLiteral(name));
        assertEquals("未知", SafeBookText.literal("\u202e\n", 64));
        assertEquals("😀😀…", SafeBookText.literal("😀😀😀", 2));
    }

    @Test void widthsAreCalibratedToTheVanillaBookAndFitCutsWithAnEllipsis() {
        assertEquals(SafeBookText.LINE_WIDTH, SafeBookText.width("十二个汉字正好占满一整行", false));
        assertEquals(6 * 3 + 2 + 4, SafeBookText.width("abc. ", false));
        assertEquals(SafeBookText.width("ab", false) + 2, SafeBookText.width("ab", true));
        String cut = SafeBookText.fit("Steve_The_Longest_Name", 40, false);
        assertTrue(cut.endsWith("…")); assertTrue(SafeBookText.width(cut, false) <= 40);
        assertEquals("Alex", SafeBookText.fit("Alex", 40, false));
        // A surrogate pair is never split.
        String emoji = SafeBookText.fit("😀".repeat(20), 30, true);
        assertTrue(SafeBookText.isLiteral(emoji));
        assertThrows(IllegalArgumentException.class, () -> new Text("a\nb", Tone.PLAIN));
        assertThrows(IllegalArgumentException.class, () -> new Text("§cRed", Tone.PLAIN));
        assertThrows(IllegalArgumentException.class, () -> new Hover(List.of("ok", "\u202e")));
        assertThrows(IllegalArgumentException.class, () -> new TurnTo(5));
    }

    // ---- Page 1: who won --------------------------------------------------------------------------------------------

    @Test void successfulRoundLeadsWithTheWinnerTheirTimeAndANewRecord() {
        var roster = roster(6);
        var round = completed(42, true, false);
        var book = HistoryBookComposer.compose(facts(round, roster, true));
        assertEquals("第 42 轮战报", book.title()); assertTrue(book.title().length() <= 32);
        assertEquals(42, book.sequence()); assertEquals(1, book.edition());
        assertEquals(4, book.pages().size());
        var front = book.pages().getFirst();
        String text = text(front);
        assertTrue(text.contains("第 42 轮")); assertTrue(text.contains("挑 战 成 功"));
        assertTrue(text.contains("0:37:12.084"), text);
        assertTrue(text.contains("新的最快纪录"));
        assertTrue(text.contains("6 人参赛 · 3 人到过末地"), text);
        assertFalse(text.contains("上一轮"));
        var name = texts(front).filter(t -> t.text().contains("winner")).findFirst().orElseThrow();
        assertEquals(Tone.WINNER, name.tone()); assertTrue(name.bold());
        assertTrue(name.action().orElseThrow() instanceof Hover hover && hover.lines().contains("通关用时 0:37:12.084"));
        assertTrue(faces(front).anyMatch(face -> face.playerId().equals(WINNER)));
        assertEquals(Map.of("[高光]", 2, "[榜单]", 3, "[名单]", 4), links(front));
        assertTrue(text(book.pages().get(1)).contains("本轮高光"));
        assertTrue(text(book.pages().get(2)).contains("最快通关榜"));
        assertTrue(text(book.pages().get(3)).contains("参赛名单 · 6 人"));
    }

    @Test void revisionUncertainTimingAndPendingWinnerAreToldAsTheyAre() {
        var roster = roster(3);
        var revised = new RoundHistory(UUID.randomUUID(), 7, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "FIRST_DRAGON_HUMAN_FINAL_HIT"), 2_232_084_000_000L,
                true, true, 3, Set.of());
        var uncertain = text(HistoryBookComposer.compose(facts(revised, roster, false)).pages().getFirst());
        assertTrue(uncertain.contains("成绩经第 2 次修订")); assertTrue(uncertain.contains("计时存疑，不计入榜单"));
        assertFalse(uncertain.contains("新的最快纪录"));
        // The server's first clear with uncertain timing: the board is empty, yet someone did clear, so it says nobody
        // ranks rather than nobody cleared.
        var firstClear = HistoryBookComposer.compose(facts(revised, roster, false));
        String standings = firstClear.pages().stream().map(HistoryBookTest::text).filter(page -> page.contains("最快通关榜")).findFirst().orElseThrow();
        assertTrue(standings.contains("暂无上榜成绩") && standings.contains("你的最快 暂无上榜成绩"), standings);
        assertTrue(firstClear.pages().stream().map(HistoryBookTest::text).noneMatch(page -> page.contains("还没有人通关") || page.contains("尚无通关")));
        assertThrows(IllegalArgumentException.class, () -> facts(revised, roster, true), "Only an eligible clear sets a record");
        var pending = completed(8, false, false);
        var front = HistoryBookComposer.compose(facts(pending, roster, false)).pages().getFirst();
        assertTrue(text(front).contains("胜者有待管理员核实"));
        assertTrue(text(front).contains("挑 战 成 功"));
        assertTrue(texts(front).noneMatch(t -> t.tone() == Tone.WINNER));
    }

    @Test void aVoidedRoundSaysSoInsteadOfItsWinnerAndTime() {
        var roster = roster(3);
        var voided = new RoundHistory(UUID.randomUUID(), 11, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "FIRST_DRAGON_HUMAN_FINAL_HIT"), 2_232_084_000_000L,
                false, true, 2, Set.of(), true, false);
        var front = HistoryBookComposer.compose(facts(voided, roster, false)).pages().getFirst();
        String text = text(front);
        assertTrue(text.contains("成 绩 已 作 废"), text);
        assertFalse(text.contains("挑 战 成 功")); assertFalse(text.contains("胜者有待管理员核实"));
        assertTrue(texts(front).noneMatch(t -> t.tone() == Tone.WINNER));
    }

    @Test void failedAndAbortedRoundsSaySoWithTheirDuration() {
        var roster = roster(4);
        var failed = new RoundHistory(UUID.randomUUID(), 9, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), 3_000_000_000_000L, false, false, 1, Set.of());
        String text = text(HistoryBookComposer.compose(facts(failed, roster, false)).pages().getFirst());
        assertTrue(text.contains("未 能 屠 龙")); assertTrue(text.contains("历时 0:50:00.000")); assertTrue(text.contains("所有人类都已阵亡"));
        assertFalse(text.contains("挑 战 成 功"));
        var aborted = new RoundHistory(UUID.randomUUID(), 10, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.ABORTED, null, "admin typed <b>this</b>"), 1_000_000_000L, false, false, 1, Set.of());
        String abort = text(HistoryBookComposer.compose(facts(aborted, roster, false)).pages().getFirst());
        assertTrue(abort.contains("本 轮 中 止")); assertFalse(abort.contains("<b>"));
    }

    @Test void aRoundWithoutHighlightsSkipsThatPageAndItsLink() {
        var quiet = new ArrayList<ParticipantRecord>();
        for (int i = 0; i < 3; i++) quiet.add(record(UUID.randomUUID(), "quiet" + i, null, 0, 0, ParticipantRole.HUMAN_RESPAWNING, null));
        var failed = new RoundHistory(UUID.randomUUID(), 3, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), 1_000, false, false, 1, Set.of());
        var book = HistoryBookComposer.compose(facts(failed, quiet, false));
        assertEquals(3, book.pages().size());
        assertEquals(Map.of("[榜单]", 2, "[名单]", 3), links(book.pages().getFirst()));
        assertTrue(text(book.pages().get(1)).contains("最快通关榜"));
        assertFalse(book.pages().stream().anyMatch(page -> text(page).contains("本轮高光")));
    }

    // ---- Pages 2 to 4 -----------------------------------------------------------------------------------------------

    @Test void highlightsBoardAndReaderStandingArePersonalAndBounded() {
        var roster = roster(6);
        var round = completed(42, true, false);
        var board = new ArrayList<LeaderboardEntry>();
        board.add(new LeaderboardEntry(1, WINNER, "winner", null, round));
        for (int i = 0; i < 4; i++) {
            UUID id = i == 2 ? READER : UUID.randomUUID();
            var clear = new RoundHistory(UUID.randomUUID(), 10 + i, 1, RulesConfig.defaults(),
                    new RoundResult(RoundResult.Kind.COMPLETED, id, "FIRST_DRAGON_HUMAN_FINAL_HIT"), 2_300_000_000_000L + (i / 2) * 1_000_000,
                    false, true, 1, Set.of());
            board.add(new LeaderboardEntry(i < 2 ? 2 : 4, id, "rival" + i, null, clear));
        }
        var career = new Career(READER, "reader", null, 9, 2, Optional.of(board.get(3).round()), Optional.of(4), 3, 1);
        var facts = new ReportFacts(round, roster, board, true, READER, Optional.of(career));
        var book = HistoryBookComposer.compose(facts);
        String highlights = text(book.pages().get(1));
        assertTrue(highlights.contains("末地先锋 · 0:20:00"), highlights);
        assertTrue(highlights.contains("头号猎手 · 猎杀 3 人")); assertTrue(highlights.contains("九死一生 · 复生 2 次"));
        String standings = text(book.pages().get(2));
        assertTrue(standings.contains("2 ") && standings.contains("rival0") && standings.contains("rival1"), "Ties share a place");
        assertTrue(standings.contains("你的最快 0:38:20.001"), standings);
        assertTrue(standings.contains("第 4 名 · 夺冠 2 次"));
        var self = texts(book.pages().get(2)).filter(t -> t.text().contains("rival2")).findFirst().orElseThrow();
        assertTrue(self.bold(), "The reader's own place stands out");
        var stranger = HistoryBookComposer.compose(new ReportFacts(round, roster, List.of(), false, UUID.randomUUID(), Optional.empty()));
        String empty = text(stranger.pages().get(2));
        assertTrue(empty.contains("暂无上榜成绩")); assertTrue(empty.contains("你的最快 暂无上榜成绩")); assertTrue(empty.contains("夺冠 0 次"));
        assertThrows(IllegalArgumentException.class, () -> new ReportFacts(round, roster,
                Stream.concat(board.stream(), board.stream()).toList(), false, READER, Optional.empty()));
    }

    @Test void rosterPutsTheWinnerFirstTagsEachPlayerAndPointsAtTheDeskWhenFull() {
        var roster = roster(30);
        var round = completed(5, true, false);
        var book = HistoryBookComposer.compose(facts(round, roster, false));
        var page = book.pages().getLast();
        assertEquals(BookPage.MAX_LINES, page.lines().size());
        String text = text(page);
        assertTrue(text.contains("参赛名单 · 30 人")); assertTrue(text.contains("还有 19 人")); assertTrue(text.contains("完整名单见营地战绩台"));
        var order = HistoryBookComposer.rosterOrder(round, roster);
        assertEquals(WINNER, order.getFirst().playerId());
        assertTrue(order.get(1).reachedEnd() && order.get(2).reachedEnd());
        assertFalse(order.get(3).reachedEnd());
        assertTrue(order.get(3).humanNanos() >= order.get(4).humanNanos(), "Then the longest-lived humans");
        assertEquals("0:37:12", HistoryBookComposer.tag(round, order.getFirst()));
        assertEquals("到过末地", HistoryBookComposer.tag(round, order.get(1)));
        assertEquals("猎杀 3 人", HistoryBookComposer.tag(round, find(roster, "hunter")));
        assertEquals("复生 2 次", HistoryBookComposer.tag(round, find(roster, "phoenix")));
        assertEquals("已退出", HistoryBookComposer.tag(round, find(roster, "quitter")));
        assertEquals("化身怪物", HistoryBookComposer.tag(round, find(roster, "monster")));
        var winnerRow = page.lines().get(1);
        var hover = (Hover) winnerRow.spans().stream().filter(Text.class::isInstance).map(Text.class::cast)
                .filter(t -> t.action().isPresent()).findFirst().orElseThrow().action().orElseThrow();
        assertEquals("winner", hover.lines().getFirst());
        assertTrue(hover.lines().contains("首次进入末地 0:30:00"), hover.lines().toString());
        assertTrue(hover.lines().contains("阵亡 0 次 · 复生 0 次")); assertTrue(hover.lines().contains("完成进度 7 个"));
        var small = HistoryBookComposer.compose(facts(round, roster.subList(0, 13), false)).pages().getLast();
        assertEquals(14, small.lines().size()); assertFalse(text(small).contains("还有"));
    }

    // ---- Bounds -----------------------------------------------------------------------------------------------------

    @Test void hostileNamesAndHugeSkinsStayPlainTextWithinBothLayouts() {
        String huge = "A".repeat(PlayerSkin.MAX_BYTES - 1) + "=";
        var skin = new PlayerSkin(huge, huge);
        var names = List.of("§c§lRed\u0000Admin", "\u202eevil\n{\"text\":\"x\"}", "很长很长很长很长很长很长很长很长的中文名字",
                "ＦＵＬＬＷＩＤＴＨ＿ＮＡＭＥ", "\u0301".repeat(64), "W".repeat(64), "@@@@@@@@@@@@@@@@");
        var roster = new ArrayList<ParticipantRecord>();
        for (int i = 0; i < 40; i++) {
            UUID id = i == 0 ? WINNER : UUID.randomUUID();
            roster.add(new ParticipantRecord(id, names.get(i % names.size()), 0, Long.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
                    Integer.MAX_VALUE, i % 3 == 0 ? Long.MAX_VALUE : null, ParticipantRole.HUMAN_ACTIVE, Set.of(), skin,
                    Integer.MAX_VALUE, 1L, 1L, Double.MAX_VALUE, 1L));
        }
        var round = new RoundHistory(UUID.randomUUID(), Long.MAX_VALUE, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "FIRST_DRAGON_HUMAN_FINAL_HIT"), Long.MAX_VALUE, false, true, 1001, Set.of());
        var board = List.of(new LeaderboardEntry(1, WINNER, names.getFirst(), skin, round));
        var facts = new ReportFacts(round, roster, board, true, READER, Optional.empty());
        for (boolean heads : List.of(true, false)) {
            var book = HistoryBookComposer.compose(facts, heads);
            assertTrue(book.title().length() <= 32);
            assertEquals(4, book.pages().size());
            for (var page : book.pages()) {
                assertTrue(page.lines().size() <= BookPage.MAX_LINES);
                assertTrue(page.estimatedJsonLength() <= HistoryBookComposer.PAGE_JSON_BUDGET, "Within the page JSON budget");
                for (var line : page.lines()) assertTrue(line.width() <= SafeBookText.LINE_WIDTH, "Fits a row: " + line);
                texts(page).forEach(t -> {
                    assertTrue(SafeBookText.isLiteral(t.text()));
                    assertFalse(t.text().contains("§"));
                    t.action().filter(Hover.class::isInstance).map(Hover.class::cast)
                            .ifPresent(h -> h.lines().forEach(line -> assertTrue(SafeBookText.isLiteral(line))));
                });
            }
            if (!heads) assertTrue(book.pages().stream().allMatch(page -> faces(page).findAny().isEmpty()));
            else assertTrue(faces(book.pages().getLast()).anyMatch(face -> face.skin() == null), "Huge skins give way to default heads");
        }
    }

    // ---- Service ----------------------------------------------------------------------------------------------------

    @Test void automaticDeduplicatesTheNewestClaimAndDeliversAnAutomaticCopy() {
        var fake = new Fake();
        assertEquals(HistoryBookService.Status.DELIVERED, fake.auto().status());
        assertEquals(HistoryBookService.Status.ALREADY_DELIVERED, fake.auto().status());
        assertEquals(1, fake.deliveries); assertEquals(fake.latest.roundId(), fake.lastBook.roundId());
        assertEquals(BookPort.Copy.AUTOMATIC, fake.lastCopy);
        assertEquals(HistoryBookService.automaticOperationId(fake.claims.values().iterator().next()), fake.lastTag.operationId());
        assertEquals(fake.player, fake.lastReader, "The report is composed for its recipient");
    }

    @Test void automaticOperationIdIsTheOneTheVolumeBuildsGaveTheFirstVolume() {
        UUID player = UUID.randomUUID(), round = UUID.randomUUID();
        // Exactly what schema-6 builds derived for (player, round, edition 2, volume 1).
        var legacy = UUID.nameUUIDFromBytes(("ror-auto-book/" + player + "/" + round + "/2/1")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(legacy, HistoryBookService.automaticOperationId(new BookClaim(player, round, 2, false)));
    }

    @Test void fullAndOfflineLeaveAutomaticClaimPending() {
        var fake = new Fake();
        fake.delivery = BookPort.Delivery.INVENTORY_FULL;
        var full = fake.auto();
        assertEquals(HistoryBookService.Status.INVENTORY_FULL, full.status());
        assertEquals(fake.latest.sequence(), full.book().orElseThrow().sequence(), "The refusal can name the round");
        assertFalse(fake.claims.values().iterator().next().delivered());
        fake.delivery = BookPort.Delivery.OFFLINE;
        assertEquals(HistoryBookService.Status.OFFLINE, fake.auto().status());
        assertFalse(fake.claims.values().iterator().next().delivered());
        fake.delivery = BookPort.Delivery.DELIVERED;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.auto().status());
        assertTrue(fake.claims.values().iterator().next().delivered());
    }

    @Test void failedAckRetriesSameDeliveryOperationWithoutClaimConsumption() {
        var fake = new Fake(); fake.ack = false;
        assertEquals(HistoryBookService.Status.RETRYABLE_FAILURE, fake.auto().status());
        UUID operation = fake.lastTag.operationId();
        assertFalse(fake.claims.values().iterator().next().delivered());
        fake.ack = true;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.auto().status());
        assertEquals(operation, fake.lastTag.operationId());
    }

    @Test void aRevisionBetweenTheReadsRetriesInsteadOfDeliveringTheOldEdition() {
        var fake = new Fake();
        fake.reportEdition = 2;
        assertEquals(HistoryBookService.Status.RETRYABLE_FAILURE, fake.auto().status());
        assertEquals(0, fake.deliveries);
    }

    @Test void aRevisionBeforeTheClaimIsARetryNotAFailure() {
        var fake = new Fake();
        fake.staleClaims = true;
        assertEquals(HistoryBookService.Status.RETRYABLE_FAILURE, fake.auto().status());
        assertEquals(0, fake.deliveries);
        assertTrue(fake.claims.isEmpty());
    }

    @Test void manualCopiesAreRateLimitedFreshAndNeverTouchTheAutomaticLedger() {
        var fake = new Fake();
        assertEquals(HistoryBookService.Status.DELIVERED, fake.manual().status());
        UUID firstOperation = fake.lastTag.operationId();
        assertEquals(BookPort.Copy.MANUAL, fake.lastCopy);
        assertEquals(HistoryBookService.Status.RATE_LIMITED, fake.manual().status());
        fake.now += HistoryBookService.MANUAL_COOLDOWN_NANOS;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.manual().status());
        assertNotEquals(firstOperation, fake.lastTag.operationId());
        assertTrue(fake.claims.isEmpty(), "A manual copy neither creates nor consumes an automatic claim");
        fake.now += HistoryBookService.MANUAL_COOLDOWN_NANOS;
        fake.delivery = BookPort.Delivery.INVENTORY_FULL;
        assertEquals(HistoryBookService.Status.INVENTORY_FULL, fake.manual().status());
        assertTrue(fake.claims.isEmpty());
        // The automatic copy is still owed after any number of manual ones.
        fake.delivery = BookPort.Delivery.DELIVERED;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.auto().status());
        fake.now += HistoryBookService.MANUAL_COOLDOWN_NANOS;
        assertEquals(HistoryBookService.Status.NO_HISTORY,
                fake.service.manual(fake.player, UUID.randomUUID(), fake.scope).toCompletableFuture().join().status());
    }

    @Test void aDeskCopyWhoseSaveFailedIsClaimedAgainUnderItsOperation() {
        var fake = new Fake();
        fake.unsaved = true;
        assertEquals(HistoryBookService.Status.RETRYABLE_FAILURE, fake.manual().status());
        UUID failed = fake.lastTag.operationId();
        fake.now += HistoryBookService.MANUAL_COOLDOWN_NANOS;
        fake.unsaved = false;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.manual().status());
        assertEquals(failed, fake.lastTag.operationId(), "The retry finds the unsaved copy instead of adding one");
        fake.now += HistoryBookService.MANUAL_COOLDOWN_NANOS;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.manual().status());
        assertNotEquals(failed, fake.lastTag.operationId(), "Once saved, another claim is another copy");
    }

    @Test void staleAdapterCallbackCannotAcknowledgeClaim() {
        var fake = new Fake(); fake.wrongTag = true;
        assertEquals(HistoryBookService.Status.STALE_SCOPE, fake.auto().status());
        assertFalse(fake.claims.values().iterator().next().delivered());
        fake.wrongTag = false; fake.rejected = true;
        assertEquals(HistoryBookService.Status.STALE_SCOPE, fake.auto().status());
        assertFalse(fake.claims.values().iterator().next().delivered());
    }

    @Test void concurrentRequestWaitsAndIoFailureReleasesFlightWithoutInventingDelivery() {
        var fake = new Fake();
        fake.pendingLatest = new CompletableFuture<>();
        var first = fake.service.automatic(fake.player, 3, fake.scope);
        assertFalse(first.toCompletableFuture().isDone());
        assertEquals(HistoryBookService.Status.BUSY, fake.manual().status());
        fake.pendingLatest.completeExceptionally(new IllegalStateException("IO unavailable"));
        assertEquals(HistoryBookService.Status.RETRYABLE_FAILURE, first.toCompletableFuture().join().status());
        assertEquals(0, fake.deliveries);
        fake.pendingLatest = null;
        assertEquals(HistoryBookService.Status.DELIVERED, fake.auto().status());
    }

    @Test void noTerminalHistoryCreatesNoClaimAndOnlyEligibleClearsCanBeRanked() {
        var fake = new Fake();
        assertEquals(HistoryBookService.Status.NO_HISTORY,
                fake.service.automatic(fake.player, 1, fake.scope).toCompletableFuture().join().status());
        assertTrue(fake.claims.isEmpty());
        var uncertain = new RoundHistory(UUID.randomUUID(), 2, 1, RulesConfig.defaults(), fake.latest.result(), 1,
                true, true, 1, Set.of());
        assertThrows(IllegalArgumentException.class, () -> new LeaderboardEntry(1, fake.latest.result().winner(), "name", null, uncertain));
        assertThrows(IllegalArgumentException.class, () -> new LeaderboardEntry(1, UUID.randomUUID(), "name", null, fake.latest));
    }

    // ---- Fixtures ---------------------------------------------------------------------------------------------------

    /** The winner, two more who reached the End, a hunter, a revived player, a quitter, a monster, then plain humans. */
    private static List<ParticipantRecord> roster(int size) {
        var all = new ArrayList<ParticipantRecord>();
        all.add(record(WINNER, "winner", 1_800_000_000_000L, 0, 0, ParticipantRole.HUMAN_ACTIVE, null));
        all.add(record(UUID.randomUUID(), "pioneer", 1_200_000_000_000L, 0, 0, ParticipantRole.HUMAN_ACTIVE, null));
        all.add(record(UUID.randomUUID(), "follower", 1_900_000_000_000L, 0, 0, ParticipantRole.HUMAN_ACTIVE, null));
        all.add(record(UUID.randomUUID(), "hunter", null, 3, 0, ParticipantRole.MONSTER_DEPLOYED, null));
        all.add(record(UUID.randomUUID(), "phoenix", null, 0, 2, ParticipantRole.HUMAN_ACTIVE, null));
        all.add(record(UUID.randomUUID(), "quitter", null, 0, 0, ParticipantRole.WITHDRAWN, null));
        all.add(record(UUID.randomUUID(), "monster", null, 0, 0, ParticipantRole.MONSTER_LOBBY, null));
        for (int i = all.size(); i < size; i++) all.add(record(UUID.randomUUID(), "player" + i, null, 0, 0, ParticipantRole.HUMAN_RESPAWNING, null));
        return List.copyOf(all.subList(0, size));
    }

    private static ParticipantRecord record(UUID id, String name, Long firstEnd, int kills, int revivals, ParticipantRole role, PlayerSkin skin) {
        return new ParticipantRecord(id, name, 0, 600_000_000_000L + Math.abs(name.hashCode() % 1000) * 1_000_000_000L,
                revivals, revivals, 7, firstEnd, role, Set.of(), skin, kills, kills == 0 ? null : 10L,
                revivals == 0 ? null : 20L, 0, null);
    }

    private static RoundHistory completed(long sequence, boolean trusted, boolean uncertain) {
        return new RoundHistory(UUID.randomUUID(), sequence, 1, RulesConfig.defaults().withMode(GameMode.NORMAL),
                new RoundResult(RoundResult.Kind.COMPLETED, trusted ? WINNER : null, "FIRST_DRAGON_HUMAN_FINAL_HIT"),
                2_232_084_000_000L, uncertain, trusted, 1, Set.of());
    }

    private static ReportFacts facts(RoundHistory round, List<ParticipantRecord> roster, boolean newRecord) {
        return new ReportFacts(round, roster, List.of(), newRecord, READER, Optional.empty());
    }

    private static ParticipantRecord find(List<ParticipantRecord> roster, String name) {
        return roster.stream().filter(p -> p.playerName().equals(name)).findFirst().orElseThrow();
    }

    private static Stream<Text> texts(BookPage page) {
        return page.lines().stream().flatMap(line -> line.spans().stream()).filter(Text.class::isInstance).map(Text.class::cast);
    }

    private static Stream<Face> faces(BookPage page) {
        return page.lines().stream().flatMap(line -> line.spans().stream()).filter(Face.class::isInstance).map(Face.class::cast);
    }

    private static String text(BookPage page) {
        var out = new StringBuilder();
        for (var line : page.lines()) {
            line.spans().forEach(span -> { if (span instanceof Text t) out.append(t.text()); });
            out.append('\n');
        }
        return out.toString();
    }

    private static Map<String, Integer> links(BookPage page) {
        var out = new HashMap<String, Integer>();
        texts(page).forEach(t -> t.action().filter(TurnTo.class::isInstance).ifPresent(a -> out.put(t.text(), ((TurnTo) a).page())));
        return out;
    }

    private static class Fake implements HistoryBookService.HistorySource, HistoryBookService.Claims, BookPort {
        final UUID player = UUID.randomUUID();
        final OperationTag scope = new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 10);
        final RoundHistory latest = completed(2, true, false);
        final Map<String, BookClaim> claims = new HashMap<>();
        final HistoryBookService service;
        long now;
        int deliveries;
        long reportEdition = 1;
        boolean ack = true, wrongTag, rejected, staleClaims, unsaved;
        Delivery delivery = Delivery.DELIVERED;
        Book lastBook;
        Copy lastCopy;
        UUID lastReader;
        OperationTag lastTag;
        CompletableFuture<Optional<RoundHistory>> pendingLatest;

        Fake() { service = new HistoryBookService(this, this, this, () -> now); }
        HistoryBookService.Result auto() { return service.automatic(player, 3, scope).toCompletableFuture().join(); }
        HistoryBookService.Result manual() { return service.manual(player, latest.roundId(), scope).toCompletableFuture().join(); }
        @Override public CompletionStage<Optional<RoundHistory>> latestHistoryBefore(long sequence) {
            return pendingLatest != null ? pendingLatest : CompletableFuture.completedFuture(sequence > 2 ? Optional.of(latest) : Optional.empty());
        }
        @Override public CompletionStage<Optional<ReportFacts>> report(UUID roundId, UUID reader) {
            lastReader = reader;
            if (!roundId.equals(latest.roundId())) return done(Optional.empty());
            var round = new RoundHistory(latest.roundId(), latest.sequence(), latest.seed(), latest.rules(), latest.result(),
                    latest.challengeNanos(), false, true, reportEdition, Set.of());
            return done(Optional.of(new ReportFacts(round, roster(8), List.of(), false, reader, Optional.empty())));
        }
        @Override public CompletionStage<Optional<BookClaim>> ensureAutomaticBookClaim(UUID playerId, UUID roundId, int edition) {
            if (staleClaims) return done(Optional.empty());
            return done(Optional.of(claims.computeIfAbsent(playerId + "/" + roundId + "/" + edition,
                    key -> new BookClaim(playerId, roundId, edition, false))));
        }
        @Override public CompletionStage<Boolean> markBookDelivered(BookClaim claim) {
            if (ack) claims.replaceAll((key, value) -> new BookClaim(value.playerId(), value.roundId(), value.edition(), true));
            return done(ack);
        }
        @Override public CompletionStage<OperationResult<Delivery>> deliver(OperationTag tag, UUID playerId, Book book, Copy copy) {
            deliveries++; lastBook = book; lastTag = tag; lastCopy = copy;
            if (rejected) return done(OperationResult.failed(tag, OperationResult.Outcome.REJECTED, "scope changed"));
            if (unsaved) return done(OperationResult.failed(tag, OperationResult.Outcome.RETRYABLE_FAILURE, "not saved"));
            return done(OperationResult.verified(wrongTag ? scope : tag, delivery));
        }
        private static <T> CompletionStage<T> done(T value) { return CompletableFuture.completedFuture(value); }
    }
}
