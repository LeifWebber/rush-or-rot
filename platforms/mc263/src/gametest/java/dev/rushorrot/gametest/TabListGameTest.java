package dev.rushorrot.gametest;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.record.TabListRuntime;
import java.util.LinkedHashMap;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.server.level.ServerPlayer;

/** Headless packet capture: TAB presentation never replaces native online-player entries. */
public final class TabListGameTest {
    @GameTest(maxTicks = 100)
    public void nativeHeaderFooterShowsRaceChangesAndNewConnectionGetsItsFirstPacket(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var first = TestClient.mockPlayer(test);
        var second = TestClient.mockPlayer(test);
        var runtime = new TabListRuntime();
        var id = UUID.randomUUID();
        try (var a = capture(first); var b = capture(second)) {
            var running = round(id, first, second, RoundPhase.RUNNING, PauseReason.NONE, 0, null);
            runtime.refresh(server, running, 7, null, java.util.OptionalLong.empty(), true);
            var packet = latest(test, a);
            test.assertTrue(packet.header().getString().contains("第 42 轮")
                    && packet.header().getString().contains("1:02:03"), "Native TAB header contains round and second-granularity challenge time");
            test.assertTrue(packet.footer().getString().contains("进入过末地 7 人") && packet.footer().getString().contains("人类 2"),
                    "Native TAB footer contains UUID-deduplicated End entrants and online human count");
            test.assertValueEqual(latest(test, b).header().getString(), packet.header().getString(), "Both native connections receive the same race header");
            runtime.refresh(server, running, 7, null, java.util.OptionalLong.empty(), false);
            runtime.refresh(server, running, 7, null, java.util.OptionalLong.empty(), true);
            test.assertValueEqual(a.packets().size(), 1, "Unchanged header/footer does not resend to an existing connection");
            test.assertValueEqual(b.packets().size(), 1, "Periodic and forced refresh both deduplicate unchanged text");

            var paused = round(id, first, second, RoundPhase.RUNNING, PauseReason.NO_ONLINE_HUMANS, 0, null);
            runtime.refresh(server, paused, 8, null, java.util.OptionalLong.empty(), true);
            packet = latest(test, a);
            test.assertTrue(packet.header().getString().contains("计时暂停 · 等待人类上线") && packet.footer().getString().contains("进入过末地 8 人"),
                    "A state-event refresh immediately publishes pause status and new End entrant count");
            var countdown = round(id, first, second, RoundPhase.COUNTDOWN, PauseReason.NOT_RUNNING, 2_001_000_000L, null);
            runtime.refresh(server, countdown, 8, null, java.util.OptionalLong.empty(), true);
            test.assertTrue(latest(test, a).header().getString().contains("开局倒计时 · 剩余 3 秒"), "Nonzero partial seconds round up in countdown text");
            var celebration = round(id, first, second, RoundPhase.CELEBRATING, PauseReason.SETTLED, 600_000_000_000L,
                    new RoundResult(RoundResult.Kind.COMPLETED, first.getUUID(), "trusted-first-dragon"));
            runtime.refresh(server, celebration, 8, null, java.util.OptionalLong.empty(), true);
            packet = latest(test, a);
            test.assertTrue(packet.footer().getString().contains("胜者 " + first.getScoreboardName())
                    && packet.header().getString().contains("剩余 600 秒"), "Terminal TAB displays the committed winner and celebration countdown");
            int unchangedSecond = b.packets().size();
            try (var reconnected = capture(first)) {
                runtime.refresh(server, celebration, 8, null, java.util.OptionalLong.empty(), true);
                test.assertValueEqual(reconnected.packets().size(), 1, "A replacement native connection receives its first packet despite unchanged round text");
                test.assertValueEqual(latest(test, reconnected).footer().getString(), packet.footer().getString(), "Reconnect begins with the complete current footer");
                test.assertValueEqual(b.packets().size(), unchangedSecond, "One reconnect does not resend to unchanged peer connections");
                onlyTabPackets(test, reconnected);
            }
            onlyTabPackets(test, a);
            onlyTabPackets(test, b);
        } finally {
            server.getPlayerList().remove(first);
            server.getPlayerList().remove(second);
        }
        test.succeed();
    }

    /** Issue #131: the server's fastest clear races beside the clock while the challenge is on, and only then. */
    @GameTest(maxTicks = 100)
    public void serverRecordStandsBesideTheClockOnlyWhileRacing(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var first = TestClient.mockPlayer(test);
        var second = TestClient.mockPlayer(test);
        var runtime = new TabListRuntime();
        var id = UUID.randomUUID();
        try (var a = capture(first)) {
            var record = java.util.OptionalLong.of(2_232_084);
            runtime.refresh(server, round(id, first, second, RoundPhase.RUNNING, PauseReason.NONE, 0, null), 7, null, record, true);
            test.assertTrue(latest(test, a).header().getString().contains("用时 1:02:03 · 纪录 0:37:12.084"),
                    "The record to the millisecond beside the clock: " + latest(test, a).header().getString());
            runtime.refresh(server, round(id, first, second, RoundPhase.RUNNING, PauseReason.NONE, 0, null), 7, null,
                    java.util.OptionalLong.empty(), true);
            test.assertFalse(latest(test, a).header().getString().contains("纪录"), "No record on the board, none shown");
            runtime.refresh(server, round(id, first, second, RoundPhase.CELEBRATING, PauseReason.SETTLED, 600_000_000_000L,
                    new RoundResult(RoundResult.Kind.COMPLETED, first.getUUID(), "trusted-first-dragon")), 7, null, record, true);
            test.assertFalse(latest(test, a).header().getString().contains("纪录"), "Once the race is over the record steps aside");
            onlyTabPackets(test, a);
        } finally {
            server.getPlayerList().remove(first);
            server.getPlayerList().remove(second);
        }
        test.succeed();
    }

    private static RoundSnapshot round(UUID id, ServerPlayer first, ServerPlayer second, RoundPhase phase,
            PauseReason pause, long remaining, RoundResult result) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var player : new ServerPlayer[]{first, second}) {
            players.put(player.getUUID(), Participant.of(player.getUUID(), player.getScoreboardName(), d -> {
                d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            }));
        }
        return new RoundSnapshot(id, 42, 12345, 1, RulesConfig.defaults(), phase, pause,
                3_723_999_000_000L, remaining, players, false, false, result);
    }
    private static ClientboundTabListPacket latest(GameTestHelper test, TestClient capture) {
        var packet = capture.packets(ClientboundTabListPacket.class).getLast();
        test.assertTrue(packet.header().getContents() instanceof PlainTextContents && packet.footer().getContents() instanceof PlainTextContents,
                "TAB uses literal plain-text Components, never interpreted names or translated command content");
        // Personal footer lines (a running round's bounty, an audience) are appended as literal siblings.
        test.assertTrue(plain(packet.header()) && plain(packet.footer()), "The TAB text has no embedded interactive Components");
        return packet;
    }
    /** Literal text all the way down, with nothing to click, hover or insert. */
    private static boolean plain(net.minecraft.network.chat.Component component) {
        var style = component.getStyle();
        return component.getContents() instanceof PlainTextContents && style.getClickEvent() == null && style.getHoverEvent() == null
                && style.getInsertion() == null && component.getSiblings().stream().allMatch(TabListGameTest::plain);
    }
    private static void onlyTabPackets(GameTestHelper test, TestClient capture) {
        test.assertTrue(capture.packets().stream().noneMatch(packet -> packet instanceof ClientboundPlayerInfoUpdatePacket
                        || packet instanceof ClientboundPlayerInfoRemovePacket), "TAB never removes or replaces native online-player list entries");
        test.assertTrue(capture.packets().stream().allMatch(ClientboundTabListPacket.class::isInstance), "The TAB adapter sends only native header/footer packets");
    }
    private static TestClient capture(ServerPlayer player) {
        var client = new TestClient(player.level().getServer(), player.getGameProfile());
        client.attach(player);
        return client;
    }
}
