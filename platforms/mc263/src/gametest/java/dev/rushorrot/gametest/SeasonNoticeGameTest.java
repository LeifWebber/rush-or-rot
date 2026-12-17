package dev.rushorrot.gametest;

import dev.rushorrot.notice.SeasonNotices;
import dev.rushorrot.persistence.SeasonUpgrade;
import dev.rushorrot.persistence.SqliteRoundStore;
import dev.rushorrot.round.RoundSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;

/**
 * The notice that the rules opened a new season (docs/plan/赛季与版本升级.md, section 4), on an isolated SQLite store and
 * a fixture client: told once per player on join, with the season's rules a click away; a season the rules did not open
 * is never told. Calls the join hook directly, so it needs no competition runtime and runs in the baseline.
 */
public final class SeasonNoticeGameTest {
    @GameTest(maxTicks = 200)
    public void aSeasonTheRulesOpenedIsToldOnceOnJoinWithItsRulesAClickAway(GameTestHelper test) throws Exception {
        Path database = Files.createTempDirectory("ror-season-notice-").toRealPath().resolve("rounds.sqlite");
        AdminCommandGameTest.seedHistoricalFixture(database);
        try (var store = new SqliteRoundStore(database, "test", "test")) { store.recordEdition("0.1.0+mc26.3", "0.1.0"); }
        var upgraded = SqliteRoundStore.resetLive(database, Optional.of(new SeasonUpgrade("0.2.0+mc26.3", "0.2.0", 1_000)));
        test.assertValueEqual(upgraded.outcome(), SeasonUpgrade.Outcome.NEW_SEASON, "The fixture's rules opened season 2");
        var client = TestClient.named(test.getLevel().getServer(), "Notice");
        var player = client.place(test);
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            client.clearPackets();
            test.assertTrue(await(test, callbacks, SeasonNotices.greet(session, player)), "The first join is told");
            var chat = chat(client);
            test.assertValueEqual(chat.stream().map(Component::getString).toList(),
                    List.of("系统：「怪猎速通」模组已经升级到 v0.2.0，自动开启第 2 赛季", "系统：该版本的模组规则可见这里"),
                    "Two lines: the release without its build metadata and the season, then the rules");
            var link = chat.get(1).visit((style, text) -> text.equals(SeasonNotices.LINK) ? Optional.of(style) : Optional.<Style>empty(),
                    Style.EMPTY).orElseThrow(() -> new AssertionError("No link in " + chat.get(1)));
            test.assertValueEqual(link.getClickEvent(), new ClickEvent.OpenUrl(dev.rushorrot.RulesVersion.url("0.2.0")),
                    "\"这里\" opens the season's own rules section");
            test.assertTrue(link.getHoverEvent() instanceof HoverEvent.ShowText shown
                    && shown.value().getString().equals("在浏览器打开：" + dev.rushorrot.RulesVersion.SHEET_TEXT + "（0.2.0 版）"),
                    "Mouse-over names the sheet and the version");
            test.assertTrue(link.isUnderlined(), "The link looks like one");

            client.clearPackets();
            test.assertFalse(await(test, callbacks, SeasonNotices.greet(session, player)), "The next join is not told again");
            test.assertValueEqual(chat(client).size(), 0, "Nothing is said on the next join");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void aSeasonTheRulesDidNotOpenIsNeverTold(GameTestHelper test) throws Exception {
        Path database = Files.createTempDirectory("ror-season-no-notice-").toRealPath().resolve("rounds.sqlite");
        var client = TestClient.named(test.getLevel().getServer(), "Quiet");
        var player = client.place(test);
        var callbacks = new LinkedBlockingQueue<Runnable>();
        // A fresh database: its first season is given this build's edition as the session opens, not automatically.
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            client.clearPackets();
            test.assertFalse(await(test, callbacks, SeasonNotices.greet(session, player)), "A season nobody upgraded into is not told");
            test.assertValueEqual(chat(client).size(), 0, "Nothing is said on join");
        }
        test.succeed();
    }

    /** The chat lines the client was sent, in order; the action bar is not chat. */
    private static List<Component> chat(TestClient client) {
        return client.packets(ClientboundSystemChatPacket.class).stream().filter(packet -> !packet.overlay())
                .map(ClientboundSystemChatPacket::content).toList();
    }

    private static <T> T await(GameTestHelper test, LinkedBlockingQueue<Runnable> callbacks, CompletableFuture<T> future) throws Exception {
        pumpUntil(test, callbacks, future::isDone);
        return future.get();
    }

    private static void pumpUntil(GameTestHelper test, LinkedBlockingQueue<Runnable> callbacks, BooleanSupplier complete) throws Exception {
        long started = System.nanoTime();
        while (!complete.getAsBoolean() && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5)) {
            Runnable callback = callbacks.poll(20, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        test.assertTrue(complete.getAsBoolean(), "Isolated SQLite callbacks complete within the headless test budget");
    }
}
