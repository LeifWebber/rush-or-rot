package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LobbyHintsTest {
    @Test void aBearingYieldsToEverySayingLineAndComesBackAfter() {
        var hints = new LobbyHints();
        hints.offer("ready", LobbyHints.Priority.READY, "准备", 10_000);
        hints.offer("bearing", LobbyHints.Priority.BEARING, "下界要塞", 10_000);
        assertEquals(Optional.of("下界要塞"), hints.current(0), "Above the camp's ready line");
        for (var above : java.util.List.of(LobbyHints.Priority.ITEM, LobbyHints.Priority.PROGRESS, LobbyHints.Priority.NOTICE)) {
            hints.flash("line", above, "说点什么", 100);
            assertEquals(Optional.of("说点什么"), hints.current(50), "Below " + above);
            assertEquals(Optional.of("下界要塞"), hints.current(100), "Back once " + above + " has faded");
        }
        assertTrue(LobbyHints.Priority.READY.compareTo(LobbyHints.Priority.BEARING) < 0
                && LobbyHints.Priority.BEARING.compareTo(LobbyHints.Priority.ITEM) < 0, "Between READY and ITEM");
    }

    @Test void ongoingLinesGoOutAtOnceThenOnlyOnRefreshTicks() {
        var hints = new LobbyHints();
        hints.offer("facility", LobbyHints.Priority.FACILITY, "讲台", 1_000);
        assertEquals(Optional.of("讲台"), hints.render(0, false), "A new source is not held back to the refresh cadence");
        assertEquals(Optional.empty(), hints.render(1, false));
        assertEquals(Optional.of("讲台"), hints.render(2, true), "Refresh keeps the client's 3-second line lit");
        hints.offer("facility", LobbyHints.Priority.FACILITY, "讲台 2", 1_000);
        assertEquals(Optional.empty(), hints.render(3, false), "A countdown's changing text keeps the refresh cadence");
        assertEquals(Optional.of("讲台 2"), hints.render(4, true));
    }

    @Test void aCoveredLineWaitsWithoutAgeingThenShowsForItsFullLease() {
        var hints = new LobbyHints();
        var covered = new java.util.concurrent.atomic.AtomicBoolean(true);
        hints.offer("facility", LobbyHints.Priority.FACILITY, "讲台", 100_000);
        hints.render(0, true);
        hints.offerWhenUncovered("notice", LobbyHints.Priority.NOTICE, "背包满了", 3_000, covered::get);
        assertEquals(Optional.empty(), hints.render(1, true).filter("背包满了"::equals), "Nothing goes out while the bar is covered");
        assertEquals(Optional.empty(), hints.render(10_000, true).filter("背包满了"::equals), "Waiting does not spend the lease");
        covered.set(false);
        assertEquals(Optional.of("背包满了"), hints.render(10_001, false), "Uncovered, the line goes out at once");
        assertEquals(Optional.of("背包满了"), hints.render(13_000, true), "It is kept lit for the whole lease from then");
        assertEquals(Optional.of("讲台"), hints.render(13_001, false));
    }

    @Test void aNewerLineFromTheSameSourceReplacesACoveredOne() {
        var hints = new LobbyHints();
        hints.offerWhenUncovered("notice", LobbyHints.Priority.NOTICE, "背包满了", 3_000, () -> false);
        hints.offer("notice", LobbyHints.Priority.NOTICE, "领得太快了", 3_000);
        assertEquals(Optional.of("领得太快了"), hints.render(0, false));
        assertEquals(Optional.empty(), hints.render(1, true).filter("背包满了"::equals), "The stale answer never resurfaces");
        hints.offerWhenUncovered("notice", LobbyHints.Priority.NOTICE, "背包满了", 3_000, () -> true);
        hints.clear("notice");
        assertEquals(Optional.empty(), hints.render(2, true).filter("背包满了"::equals), "Clearing the source drops a waiting line");
    }

    @Test void aSupersededAnswerIsWithdrawnOnlyWhileItStillSaysTheSame() {
        var hints = new LobbyHints();
        hints.offerWhenUncovered("notice", LobbyHints.Priority.NOTICE, "背包满了", 3_000, () -> false);
        hints.withdraw("notice", "服务器正忙");
        assertEquals(Optional.of("背包满了"), hints.render(0, false), "A newer line from the same source is kept");
        hints.withdraw("notice", "背包满了");
        assertEquals(Optional.empty(), hints.render(1, true), "A shown line is withdrawn too");
        var waiting = new LobbyHints();
        var covered = new java.util.concurrent.atomic.AtomicBoolean(true);
        waiting.offerWhenUncovered("notice", LobbyHints.Priority.NOTICE, "服务器正忙", 3_000, covered::get);
        waiting.withdraw("notice", "服务器正忙");
        covered.set(false);
        assertEquals(Optional.empty(), waiting.render(0, true), "A waiting line never surfaces once withdrawn, even uncovered");
    }

    @Test void itemFlashOutranksAmbientGuidanceButNotProgressAndIsSentOnce() {
        var hints = new LobbyHints();
        hints.offer("facility", LobbyHints.Priority.FACILITY, "讲台", 10_000);
        hints.render(0, true);
        hints.flash("item", LobbyHints.Priority.ITEM, "按住右键引爆", 2_000);
        assertEquals(Optional.of("按住右键引爆"), hints.render(1, false));
        assertEquals(Optional.empty(), hints.render(2, true), "A flash is never refreshed; the client fades it");
        assertEquals(Optional.of("讲台"), hints.render(2_000, false), "Ambient guidance returns when the lease ends");

        hints.offer("return", LobbyHints.Priority.PROGRESS, "正在返回营地", 10_000);
        hints.flash("item", LobbyHints.Priority.ITEM, "按住右键引爆", 4_000);
        assertEquals(Optional.of("正在返回营地"), hints.render(2_001, true), "Progress keeps the bar");
        hints.clear("return");
        assertEquals(Optional.of("按住右键引爆"), hints.render(2_002, false), "The flash still within its lease takes over");
    }

    @Test void changedFlashTextIsSentAtOnce() {
        var hints = new LobbyHints();
        hints.flash("item", LobbyHints.Priority.ITEM, "备箭冷却中", 2_000);
        assertEquals(Optional.of("备箭冷却中"), hints.render(0, false));
        hints.flash("item", LobbyHints.Priority.ITEM, "备箭：潜行时拉满弓松手，5 秒内右键连射，共 5 支", 3_000);
        assertEquals(Optional.of("备箭：潜行时拉满弓松手，5 秒内右键连射，共 5 支"), hints.render(1, false));
    }

    @Test void withdrawingAShownFlashBlanksTheBarOnce() {
        var hints = new LobbyHints();
        hints.flash("item", LobbyHints.Priority.ITEM, "按住右键引爆", 2_000);
        hints.render(0, false);
        hints.clear("item");
        assertEquals(Optional.of(""), hints.render(1, false), "Switching to a plain item clears the old usage at once");
        assertEquals(Optional.empty(), hints.render(2, true));

        hints.flash("item", LobbyHints.Priority.ITEM, "按住右键引爆", 2_000);
        hints.render(3, false);
        assertEquals(Optional.empty(), hints.render(2_000, true), "A flash that ran its lease just fades on the client");
        hints.clear("item");
        assertEquals(Optional.empty(), hints.render(2_001, true));
    }

    @Test void withdrawingAFlashHandsTheBarToTheNextLineAndNeverBlanksSomeoneElsesLine() {
        var hints = new LobbyHints();
        hints.offer("facility", LobbyHints.Priority.FACILITY, "讲台", 10_000);
        hints.flash("item", LobbyHints.Priority.ITEM, "按住右键引爆", 2_000);
        hints.render(0, false);
        hints.clear("item");
        assertEquals(Optional.of("讲台"), hints.render(1, false));

        hints.flash("item", LobbyHints.Priority.ITEM, "按住右键引爆", 2_000);
        hints.offer("notice", LobbyHints.Priority.NOTICE, "现在不能返回营地", 3_000);
        assertEquals(Optional.of("现在不能返回营地"), hints.render(2, false));
        hints.clear("item");
        assertEquals(Optional.empty(), hints.render(3, false), "The notice on screen stays");
    }
}
