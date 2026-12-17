package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.ArchivePacing;
import dev.rushorrot.core.lobby.PlaqueLayout;
import dev.rushorrot.core.lobby.ArchivePages;
import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.core.record.ArchiveRound;
import dev.rushorrot.core.record.FinisherLook;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.record.RoundListing;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.lobby.LobbyArchive;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.pack.*;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.record.ArchiveIndexPages;
import dev.rushorrot.record.DeskScreens;
import dev.rushorrot.record.ItemLooks;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.world.LobbyWorld;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import xyz.nucleoid.fantasy.Fantasy;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;

/**
 * The camp's archive (档案区, issue #131) on the production lobby, through a pack installed on the spot: the built-in
 * camp with five archive stands (one raised above the others), the three archive buttons as bookshelves, and a title
 * sign. The records come from a stand-in source, so the rounds can be shaped freely: a won round of eight, a failed
 * round of three, and two more.
 *
 * <p>Checked, in order: the board's top five on the five stands with first place on the highest; {@code 上一轮} puts
 * the latest round on every peer's stands, winner first in the gear of the winning blow, only five of eight shown and
 * the title saying all eight; one more turn shows the failed round without any winner; thirty seconds later the board is
 * back, its first read failing and retried well before another thirty seconds; the round list jumps to round 3; a right click on a statue opens that player's career and a left click does
 * nothing. Rolling back to the built-in pack installs as usual and puts the archive back on the built-in camp's own five
 * stands. Then the same test pack without any archive binding: no statue for anyone and no read of the records. Rolling
 * back from there is the built-in camp again. The test pack leaves the built-in camp's archive blocks in place but
 * drops their bindings, so only its own stands and controls count.
 */
public final class LobbyArchiveGameTest {
    private static final String PACK_NAME = "档案测试营地";
    private static final long MINUTE = 60_000_000_000L;

    @GameTest(maxTicks = 60000)
    public void archiveShowsTheBoardTurnsTogetherAndRollsBack(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.LOBBY_ARCHIVE)) { test.succeed(); return; }
        var f = new Fixture(test);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent(), "Lobby ready"));
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenExecute(() -> {
                    test.assertTrue(f.archive().active(), "The built-in camp has an archive");
                    f.archive().useSource(f.records);
                })
                .thenExecute(f::openScratch)
                .thenWaitUntil(() -> f.await(f.scratchChunks.tick(), "Scratch dimension loaded"))
                .thenExecute(f::writePack)
                .thenWaitUntil(() -> {
                    var library = LobbyAdmin.library(f.server);
                    f.await(!library.loading() && library.packs().stream().anyMatch(p -> p.file().equals(f.pack)), "Library lists the pack");
                })
                .thenExecute(() -> {
                    f.before = LobbyWorld.open(f.server).installation().orElseThrow().seq();
                    f.oldKey = LobbyWorld.open(f.server).key();
                    var install = LobbyAdmin.install(f.server, f.pack, null);
                    test.assertTrue(install.accepted(), install.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before, "Switched to the archive pack"))
                .thenExecute(() -> { for (var peer : f.peers()) f.teleport(peer, f.front()); })
                // ---- The board ----
                .thenWaitUntil(() -> f.await(f.shows(f.board(5)), "Both peers see the board's top five"))
                .thenWaitUntil(() -> f.await(f.titleReads(List.of("全服最快通关榜", "前 5 名", "", "右键模型看生涯")), "The title names the board"))
                // The plaques learn on the camp's tick that the peers came close.
                .thenWaitUntil(() -> f.await(f.peers().stream().allMatch(peer -> f.texts(peer, f.statue(peer, 0).getId()).size() == 2),
                        "Close by, the plaques show what is under the names"))
                .thenExecute(f::checkBoard)
                // ---- 上一轮: the latest round ----
                .thenExecute(() -> f.press(LobbyFunction.ARCHIVE_PREV))
                .thenWaitUntil(() -> f.await(f.shows(f.ids("Victor", "Ann", "Abe", "Hal", "Hugo")), "The latest round, winner first, on every stand"))
                .thenWaitUntil(() -> f.await(f.titleReads(List.of("第 4 轮", "胜利", "用时 0:40:00", "共 8 人参赛")), "The title says round 4, won, eight took part"))
                .thenExecute(f::checkLatestRound)
                // ---- The plaques: the record close by, only the name from afar, the name never moving ----
                .thenExecute(f::checkPlaque)
                .thenExecute(() -> f.teleport(f.a, f.front().add(20, 0, 0)))
                .thenWaitUntil(() -> f.await(PlaquePackets.lines(f.a.client, f.plaque).equals(List.of("Victor"))
                        && Math.abs(PlaquePackets.lift(f.a.client, f.plaque) - PlaqueLayout.LINE) < 1e-6, "Far off, only the name, its room kept"))
                .thenExecute(() -> f.teleport(f.a, f.front()))
                .thenWaitUntil(() -> f.await(PlaquePackets.lines(f.a.client, f.plaque).equals(List.of("Victor", "胜者 · 0:40:00.000"))
                        && PlaquePackets.lift(f.a.client, f.plaque) == 0, "Back close, the record fills the room under the name"))
                .thenIdle(ArchivePacing.TURN_GAP + 2)
                // ---- 上一轮 again: a failed round ----
                .thenExecute(() -> f.press(LobbyFunction.ARCHIVE_PREV))
                .thenWaitUntil(() -> f.await(f.shows(f.ids("Fay", "Finn", "Flo")), "The failed round"))
                .thenWaitUntil(() -> f.await(f.titleReads(List.of("第 3 轮", "失败", "用时 0:30:00", "共 3 人参赛")), "The title says round 3 failed"))
                .thenExecute(f::checkFailedRound)
                // ---- Thirty seconds alone: the board again, its first read failing and retried soon ----
                .thenExecute(() -> f.records.failBoard = 1)
                .thenWaitUntil(() -> f.await(f.archive().page() instanceof ArchivePages.Fastest && f.shows(f.board(5)), "The board comes back by itself"))
                .thenExecute(() -> {
                    int idle = f.server.getTickCount() - f.lastTurn;
                    test.assertValueEqual(f.records.failBoard, 0, "The first return to the board failed");
                    test.assertTrue(idle >= ArchivePacing.IDLE_RETURN, "Not before thirty seconds: " + idle + " ticks");
                    test.assertTrue(idle < 2 * ArchivePacing.IDLE_RETURN, "A failed return is retried soon, not after another idle spell: " + idle + " ticks");
                })
                // ---- The round list: jump to round 3 ----
                .thenExecute(() -> f.press(LobbyFunction.ARCHIVE_INDEX))
                .thenWaitUntil(() -> f.await(DeskScreens.page(f.a.client.packets()).startsWith("档案目录"), "The round list opens"))
                .thenExecute(() -> {
                    var dialog = DeskScreens.showing(f.a.client.packets()).orElseThrow();
                    var text = DeskScreens.text(dialog);
                    test.assertTrue(text.contains("第 4 轮") && text.contains("第 1 轮"), "Every round is listed: " + text);
                    test.assertFalse(text.contains("完整名单"), "No roster on the board's page");
                    test.assertTrue(dialog.actions().stream().noneMatch(b -> b.button().label().getString().equals("往届赛季")),
                            "No way to past seasons before one has ended");
                    f.click(f.a, dialog, "第 3 轮");
                })
                .thenWaitUntil(() -> f.await(f.archive().page().equals(new ArchivePages.Round(3)) && f.shows(f.ids("Fay", "Finn", "Flo")),
                        "The picked round on everyone's stands"))
                .thenExecute(() -> test.assertTrue(DeskScreens.latest(f.a.client.packets()) instanceof ClientboundClearDialogPacket, "Picking closes the list"))
                .thenExecute(() -> f.press(LobbyFunction.ARCHIVE_INDEX))
                .thenWaitUntil(() -> f.await(DeskScreens.page(f.a.client.packets()).contains("第 3 轮完整名单"), "On a round, the list offers its roster"))
                .thenExecute(() -> {
                    f.deskAnswers = DeskScreens.answers(f.a.client.packets());
                    f.click(f.a, DeskScreens.showing(f.a.client.packets()).orElseThrow(), "第 3 轮完整名单");
                })
                // The stand-in round is not in the session's records: the desk answers that it has no card yet.
                .thenWaitUntil(() -> f.await(DeskScreens.answers(f.a.client.packets()) > f.deskAnswers
                        && DeskScreens.page(f.a.client.packets()).contains("这一轮还没有结束"), "The roster button asks the record desk"))
                // ---- Past seasons: read in the list, never on the stands ----
                .thenExecute(() -> {
                    f.records.past.add(dev.rushorrot.core.record.Season.FIRST);
                    f.records.editions.put(1, new dev.rushorrot.core.record.SeasonEdition(1, "0.1.0-alpha+mc26.3", "0.1.0-alpha", false));
                    f.records.pastBoard.add(f.records.board.getFirst());
                    f.press(LobbyFunction.ARCHIVE_INDEX);
                })
                .thenWaitUntil(() -> f.await(DeskScreens.page(f.a.client.packets()).startsWith("档案目录")
                        && DeskScreens.page(f.a.client.packets()).contains("往届赛季"), "The list offers the past seasons"))
                .thenExecute(() -> f.click(f.a, DeskScreens.showing(f.a.client.packets()).orElseThrow(), "往届赛季"))
                .thenWaitUntil(() -> f.await(DeskScreens.page(f.a.client.packets()).startsWith("往届赛季"), "The past seasons open"))
                .thenExecute(() -> {
                    var text = DeskScreens.page(f.a.client.packets());
                    test.assertTrue(text.contains("第 1 赛季 · 从第 1 轮起 · v0.1.0-alpha"), "A past season names its mod release: " + text);
                    f.click(f.a, DeskScreens.showing(f.a.client.packets()).orElseThrow(), "第 1 赛季");
                })
                .thenWaitUntil(() -> f.await(DeskScreens.page(f.a.client.packets()).startsWith("第 1 赛季"), "A past season opens"))
                .thenExecute(() -> {
                    var text = DeskScreens.page(f.a.client.packets());
                    test.assertTrue(text.contains("最终最快通关榜") && text.contains(f.records.board.getFirst().playerName()),
                            "A past season shows its final board: " + text);
                    test.assertTrue(f.archive().page().equals(new ArchivePages.Round(3)), "Reading a past season leaves the stands alone");
                    var rules = DeskScreens.showing(f.a.client.packets()).orElseThrow().actions().stream()
                            .filter(b -> b.button().label().getString().equals(ArchiveIndexPages.RULES)).findFirst();
                    test.assertTrue(rules.isPresent(), "A past season with an edition links to its rules: " + text);
                    test.assertValueEqual(rules.orElseThrow().action().map(action -> ((StaticAction) action).value()).orElseThrow(),
                            new ClickEvent.OpenUrl(dev.rushorrot.RulesVersion.url("0.1.0-alpha")), "The link opens the season's own rules section");
                    test.assertValueEqual(rules.orElseThrow().button().tooltip().map(Component::getString),
                            Optional.of("在浏览器打开：" + dev.rushorrot.RulesVersion.SHEET_TEXT + "（0.1.0-alpha 版）"),
                            "Mouse-over names the sheet and the season's rules version");
                    // A season from before editions were recorded names no release and offers no rules link.
                    var unknown = new dev.rushorrot.core.record.Season(2, 5, 1);
                    var listed = DeskScreens.text(ArchiveIndexPages.seasons(List.of(unknown), Map.of()));
                    test.assertTrue(listed.contains("第 2 赛季 · 从第 5 轮起\n"), "No release without an edition: " + listed);
                    var bare = ArchiveIndexPages.season(unknown, Optional.empty(), List.of(), List.of(), 1);
                    test.assertTrue(bare.actions().stream().noneMatch(b -> b.button().label().getString().equals(ArchiveIndexPages.RULES)),
                            "No rules button without an edition");
                })
                // ---- A statue opens a career ----
                .thenExecute(f::clickStatue)
                .thenWaitUntil(() -> f.await(DeskScreens.answers(f.a.client.packets()) > f.deskAnswers
                        && DeskScreens.page(f.a.client.packets()).contains("的生涯"), "A right click opens the player's career"))
                .thenExecute(f::leftClickStatue);
        // ---- Rolling back to the built-in camp and its own archive ----
        rollBack(test, f, sequence);
        // ---- A pack without any archive: nothing shown, nothing read ----
        sequence.thenExecute(() -> {
                    f.before = LobbyWorld.open(f.server).installation().orElseThrow().seq();
                    var install = LobbyAdmin.install(f.server, f.bare, null);
                    test.assertTrue(install.accepted(), install.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before, "Switched to the pack without an archive"))
                .thenExecute(() -> f.reads = f.records.reads)
                .thenIdle(40)
                .thenExecute(() -> {
                    test.assertFalse(f.archive().active(), "No stands, no archive");
                    for (var peer : f.peers()) test.assertTrue(f.archive().view(peer.player).isEmpty(), "No statues for " + peer.profile.name());
                    test.assertValueEqual(f.records.reads, f.reads, "A lobby without stands reads nothing");
                });
        // ---- And back: the roll-back from there is the built-in camp again ----
        rollBack(test, f, sequence);
        sequence.thenExecute(() -> f.archive().useSource(null))
                .thenWaitUntil(() -> f.await(f.server.getLevel(f.oldKey) == null, "Archive lobby dimension deleted"))
                .thenExecute(() -> {
                    f.a.disconnect(); f.b.disconnect();
                    try { Files.deleteIfExists(f.pack); Files.deleteIfExists(f.bare); } catch (IOException ignored) {}
                    System.out.println("LOBBY_ARCHIVE_PASS: board, shared turns, failed round, idle return, round list, career, rollback, no stands");
                })
                .thenSucceed();
    }

    /**
     * Rolls back to the previous lobby, which must be the built-in camp, and checks the archive moved to its own five
     * stands. Remembers the left dimension in {@code oldKey}.
     */
    private static void rollBack(GameTestHelper test, Fixture f, GameTestSequence sequence) {
        sequence.thenExecute(() -> {
                    f.before = LobbyWorld.open(f.server).installation().orElseThrow().seq();
                    f.oldKey = LobbyWorld.open(f.server).key();
                    var rollback = LobbyAdmin.rollback(f.server, null);
                    test.assertTrue(rollback.accepted(), rollback.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before, "Rolled back to the built-in camp"))
                .thenExecute(() -> test.assertValueEqual(LobbyWorld.open(f.server).installation().orElseThrow().pack().id(), "default", "Back to the default pack"))
                .thenIdle(40)
                .thenExecute(() -> {
                    var stands = LobbyWorld.open(f.server).plan().points(LobbyFunction.ARCHIVE_SLOT);
                    test.assertTrue(f.archive().active() && stands.size() == 5 && !stands.equals(f.slots),
                            "The archive moves to the built-in camp's own stands: " + stands);
                });
    }

    /** The records as the archive reads them, made up for the test; reads are counted. */
    static final class Records implements LobbyArchive.Source {
        final List<LeaderboardEntry> board = new ArrayList<>();
        /** Newest first. */
        final List<ArchiveRound> rounds = new ArrayList<>();
        int reads;
        /** Reads of the board still to fail. */
        int failBoard;

        @Override public CompletionStage<List<LeaderboardEntry>> fastest(int limit) {
            reads++;
            if (failBoard > 0) { failBoard--; return CompletableFuture.failedFuture(new IllegalStateException("archive test: board unavailable")); }
            return CompletableFuture.completedFuture(List.copyOf(board.subList(0, Math.min(limit, board.size()))));
        }
        @Override public CompletionStage<Optional<ArchiveRound>> round(ArchivePages.Seek seek) {
            reads++;
            var oldestFirst = rounds.reversed();
            Optional<ArchiveRound> found = switch (seek.kind()) {
                case LATEST -> rounds.stream().findFirst();
                case AT -> rounds.stream().filter(r -> r.round().sequence() == seek.sequence()).findFirst();
                case BEFORE -> rounds.stream().filter(r -> r.round().sequence() < seek.sequence()).findFirst();
                case AFTER -> oldestFirst.stream().filter(r -> r.round().sequence() > seek.sequence()).findFirst();
            };
            return CompletableFuture.completedFuture(found);
        }
        /** Seasons before the one in play, latest first; each has its own board and rounds here. */
        final List<dev.rushorrot.core.record.Season> past = new ArrayList<>();
        final List<LeaderboardEntry> pastBoard = new ArrayList<>();
        final Map<Integer, dev.rushorrot.core.record.SeasonEdition> editions = new HashMap<>();
        @Override public CompletionStage<List<dev.rushorrot.core.record.Season>> pastSeasons() {
            reads++; return CompletableFuture.completedFuture(List.copyOf(past));
        }
        @Override public CompletionStage<Map<Integer, dev.rushorrot.core.record.SeasonEdition>> seasonEditions() {
            reads++; return CompletableFuture.completedFuture(Map.copyOf(editions));
        }
        @Override public CompletionStage<List<LeaderboardEntry>> fastest(int season, int limit) {
            reads++; return CompletableFuture.completedFuture(List.copyOf(pastBoard.subList(0, Math.min(limit, pastBoard.size()))));
        }
        @Override public CompletionStage<List<RoundListing>> rounds(int season, int limit, int offset) {
            reads++; return CompletableFuture.completedFuture(List.of());
        }
        @Override public CompletionStage<List<RoundListing>> rounds(int limit, int offset) {
            reads++;
            return CompletableFuture.completedFuture(rounds.stream().skip(offset).limit(limit).map(r -> new RoundListing(r.round(),
                    r.participants().stream().filter(p -> r.round().effectiveWinner().map(p.playerId()::equals).orElse(false)).findFirst())).toList());
        }
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Peer a, b;
        final Records records = new Records();
        final Map<String, UUID> people = new HashMap<>();
        String lastStage;
        int stageStarted;
        xyz.nucleoid.fantasy.RuntimeLevelHandle scratch;
        ChunkWarmup scratchChunks;
        PackContents base;
        Path pack;
        /** The same pack without any archive binding: no stands, controls or title. */
        Path bare;
        int before;
        ResourceKey<Level> oldKey;
        /** The plan's stands, the raised one first; the buttons and the title sign. */
        final List<Point> slots = new ArrayList<>();
        final Map<LobbyFunction, BlockPos> buttons = new EnumMap<>(LobbyFunction.class);
        BlockPos titleSign;
        int lastTurn;
        long deskAnswers;
        int reads;

        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("ArchiveA"); b = new Peer("ArchiveB");
            makeRecords();
        }

        List<Peer> peers() { return List.of(a, b); }
        LobbyArchive archive() { return LobbyInteractions.get(server).orElseThrow().archive(); }

        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Lobby archive stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 6000) throw new IllegalStateException("Lobby archive stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + LobbyAdmin.progress(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }

        // ---- The made-up records ---------------------------------------------------------------------------------

        UUID person(String name) { return people.computeIfAbsent(name, n -> UUID.nameUUIDFromBytes(("archive-test:" + n).getBytes())); }

        List<Optional<UUID>> ids(String... names) { return Arrays.stream(names).map(n -> Optional.of(person(n))).toList(); }

        List<Optional<UUID>> board(int count) {
            return records.board.stream().limit(count).map(e -> Optional.of(e.playerId())).toList();
        }

        private RoundHistory history(long sequence, RoundResult.Kind kind, UUID winner, long nanos) {
            var result = switch (kind) {
                case COMPLETED -> new RoundResult(kind, winner, "FIRST_DRAGON_HUMAN_FINAL_HIT");
                case FAILED -> new RoundResult(kind, null, "ALL_HUMANS_DEAD");
                case ABORTED -> new RoundResult(kind, null, "archive test");
            };
            return new RoundHistory(UUID.randomUUID(), sequence, 42, RulesConfig.defaults(), result, nanos, false, winner != null, 1, Set.of());
        }

        private ParticipantRecord p(String name, long humanMinutes, Long endMinute, ParticipantRole role, int kills) {
            return new ParticipantRecord(person(name), name, 0, humanMinutes * MINUTE, 0, 0, 0, endMinute == null ? null : endMinute * MINUTE,
                    role, Set.of(), null, kills, kills == 0 ? null : 1L, null, 0, null);
        }

        /**
         * Seven on the board; round 4 won by Victor among eight (two reached the End, three more humans, two monsters),
         * round 3 failed among three, round 2 aborted, round 1 won.
         */
        private void makeRecords() {
            for (int i = 1; i <= 7; i++) {
                var name = "Fast" + i;
                records.board.add(new LeaderboardEntry(i, person(name), name, null, history(100 + i, RoundResult.Kind.COMPLETED, person(name), (20 + i) * MINUTE)));
            }
            var registries = server.registryAccess();
            var look = new FinisherLook(person("Victor"), Arrays.asList(ItemLooks.encode(new ItemStack(Items.DIAMOND_HELMET), registries),
                    null, null, null, ItemLooks.encode(new ItemStack(Items.IRON_SWORD), registries), null),
                    ItemLooks.encode(new ItemStack(Items.DIAMOND_SWORD), registries));
            records.rounds.add(new ArchiveRound(history(4, RoundResult.Kind.COMPLETED, person("Victor"), 40 * MINUTE), List.of(
                    p("Mona", 10, null, ParticipantRole.MONSTER_LOBBY, 2), p("Hal", 50, null, ParticipantRole.HUMAN_ACTIVE, 0),
                    p("Abe", 40, 30L, ParticipantRole.HUMAN_ACTIVE, 0), p("Victor", 40, 20L, ParticipantRole.HUMAN_ACTIVE, 0),
                    p("Hugo", 40, null, ParticipantRole.HUMAN_ACTIVE, 0), p("Ann", 40, 10L, ParticipantRole.HUMAN_ACTIVE, 0),
                    p("Mick", 5, null, ParticipantRole.MONSTER_DEPLOYED, 0), p("Hope", 30, null, ParticipantRole.WITHDRAWN, 0)),
                    Optional.of(look)));
            records.rounds.add(new ArchiveRound(history(3, RoundResult.Kind.FAILED, null, 30 * MINUTE), List.of(
                    p("Finn", 10, null, ParticipantRole.MONSTER_LOBBY, 1), p("Flo", 8, null, ParticipantRole.MONSTER_LOBBY, 0),
                    p("Fay", 20, null, ParticipantRole.WITHDRAWN, 0)), Optional.empty()));
            records.rounds.add(new ArchiveRound(history(2, RoundResult.Kind.ABORTED, null, 2 * MINUTE),
                    List.of(p("Gus", 2, null, ParticipantRole.HUMAN_ACTIVE, 0)), Optional.empty()));
            records.rounds.add(new ArchiveRound(history(1, RoundResult.Kind.COMPLETED, person("Yan"), 55 * MINUTE),
                    List.of(p("Yan", 55, 30L, ParticipantRole.HUMAN_ACTIVE, 0)), Optional.empty()));
        }

        // ---- The test pack ---------------------------------------------------------------------------------------

        /** A throwaway void dimension holding the built-in lobby, to change and capture into the test pack. */
        void openScratch() {
            try (var in = LobbyInstall.Source.builtIn().open()) { base = PackFile.read(in, PackLimits.forServer(256)); }
            catch (IOException | PackException e) { throw new IllegalStateException(e); }
            var config = new RuntimeLevelConfig().setGenerator(new xyz.nucleoid.fantasy.util.VoidChunkGenerator(server))
                    .setDimensionType(BuiltinDimensionTypes.OVERWORLD).setDifficulty(Difficulty.PEACEFUL)
                    .setMirrorOverworldGameRules(false).setShouldTickTime(false)
                    .setGameRule(GameRules.SPAWN_MOBS, false).setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
            scratch = Fantasy.get(server).openTemporaryLevel(config);
            scratch.setTickWhenEmpty(true);
            scratchChunks = new ChunkWarmup(scratch.asLevel(), base.manifest().bounds());
        }

        /**
         * The built-in camp plus an archive away from the central landing: five stands (the first on a stone block, so
         * it is the highest), bookshelves for the three buttons, and a sign for the title.
         */
        void writePack() {
            var level = scratch.asLevel();
            var bounds = base.manifest().bounds();
            for (var tile : base.tiles().entrySet()) {
                var copy = PackTiles.upgrade(tile.getValue().copy(), base.manifest().dataVersion());
                TileSanitizer.sanitize(copy, SanitizeMode.INSTALL);
                PackPlacer.place(level, tile.getKey(), copy, bounds);
            }
            var plan = base.plan();
            var central = LandingRules.candidates(plan, Landing.CENTRAL).getFirst();
            FallbackSites.Ground ground = c -> {
                var pos = new BlockPos(c.x(), c.y(), c.z());
                return level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir() && level.getBlockState(pos.above(2)).isAir()
                        && level.getBlockState(pos.below()).isCollisionShapeFullBlock(level, pos.below());
            };
            var away = new Point(central.x() - 12, central.y(), central.z(), 0);
            var taken = new ArrayList<Cell>();
            for (int i = 0; i < 9; i++) taken.add(FallbackSites.find(plan, away, taken, ground).orElseThrow(() -> new AssertionError("No room for the archive")));
            var raised = taken.getFirst();
            level.setBlock(new BlockPos(raised.x(), raised.y(), raised.z()), Blocks.STONE.defaultBlockState(), 3);
            slots.add(new Point(raised.x() + .5, raised.y() + 1, raised.z() + .5, 0));
            for (int i = 1; i < 5; i++) slots.add(new Point(taken.get(i).x() + .5, taken.get(i).y(), taken.get(i).z() + .5, 0));
            var functions = List.of(LobbyFunction.ARCHIVE_PREV, LobbyFunction.ARCHIVE_NEXT, LobbyFunction.ARCHIVE_INDEX);
            // The built-in camp's own archive stays as blocks only: this pack's stands and controls replace its bindings.
            var triggers = new ArrayList<>(plan.triggers().stream().filter(t -> !functions.contains(t.function())).toList());
            for (int i = 0; i < functions.size(); i++) {
                var cell = taken.get(5 + i);
                var pos = new BlockPos(cell.x(), cell.y(), cell.z());
                level.setBlock(pos, Blocks.BOOKSHELF.defaultBlockState(), 3);
                buttons.put(functions.get(i), pos);
                triggers.add(new Trigger(functions.get(i), cell, "minecraft:bookshelf", new Point(cell.x() + .5, cell.y() + 1, cell.z() + .5, 0)));
            }
            var signCell = taken.get(8);
            titleSign = new BlockPos(signCell.x(), signCell.y(), signCell.z());
            level.setBlock(titleSign, Blocks.OAK_SIGN.defaultBlockState(), 3);
            var texts = new ArrayList<>(plan.texts().stream().filter(t -> t.function() != LobbyFunction.ARCHIVE_TITLE).toList());
            texts.add(new TextSlot(LobbyFunction.ARCHIVE_TITLE, signCell, new Point(signCell.x() + .5, signCell.y() + 1, signCell.z() + .5, 0)));
            var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
            points.putAll(plan.points());
            points.put(LobbyFunction.ARCHIVE_SLOT, List.copyOf(slots));
            var changed = new LobbyPlan(bounds, triggers, plan.models(), points, plan.zones(), plan.altarLights(), texts, plan.seats());
            var m = base.manifest();
            var manifest = new PackManifest(m.format(), "archive-test", PACK_NAME, dev.rushorrot.core.lobby.plan.PackCredits.authors(List.of("档案")), 1, m.created(), m.modVersion(),
                    PackTiles.currentDataVersion(), bounds, m.look());
            pack = LobbyWorld.open(server).storage().packs().resolve(manifest.fileName());
            // The same world with every archive binding dropped: the blocks stay, nothing is a stand or a control.
            var archive = EnumSet.of(LobbyFunction.ARCHIVE_SLOT, LobbyFunction.ARCHIVE_PREV, LobbyFunction.ARCHIVE_NEXT,
                    LobbyFunction.ARCHIVE_INDEX, LobbyFunction.ARCHIVE_TITLE);
            var barePoints = new EnumMap<>(points);
            barePoints.remove(LobbyFunction.ARCHIVE_SLOT);
            var barePlan = new LobbyPlan(bounds, triggers.stream().filter(t -> !archive.contains(t.function())).toList(), plan.models(),
                    barePoints, plan.zones(), plan.altarLights(), texts.stream().filter(t -> !archive.contains(t.function())).toList(), plan.seats());
            var bareManifest = new PackManifest(m.format(), "archive-test-bare", PACK_NAME + "（无档案区）", dev.rushorrot.core.lobby.plan.PackCredits.authors(List.of("档案")), 1, m.created(),
                    m.modVersion(), PackTiles.currentDataVersion(), bounds, m.look());
            bare = LobbyWorld.open(server).storage().packs().resolve(bareManifest.fileName());
            try {
                var tiles = PackCapture.captureAll(level, bounds, OptionalInt.empty());
                PackFile.write(pack, manifest, changed, tiles);
                PackFile.write(bare, bareManifest, barePlan, tiles);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } finally {
                scratchChunks.close();
                scratch.delete();
            }
        }

        // ---- What the peers see ----------------------------------------------------------------------------------

        /** Two blocks in front of the stands' middle, close enough to everything. */
        Vec3 front() {
            double x = slots.stream().mapToDouble(Point::x).average().orElseThrow();
            double z = slots.stream().mapToDouble(Point::z).average().orElseThrow();
            return new Vec3(x, slots.get(1).y(), z);
        }

        /** Both peers' statues have caught up and stand in exactly this order. */
        boolean shows(List<Optional<UUID>> expected) {
            var want = new ArrayList<>(expected);
            while (want.size() < slots.size()) want.add(Optional.empty());
            return peers().stream().allMatch(peer -> archive().standing(peer.player).map(want::equals).orElse(false));
        }

        boolean titleReads(List<String> lines) {
            if (!(LobbyWorld.open(server).holdingLevel().getBlockEntity(titleSign) instanceof SignBlockEntity sign)) return false;
            return sign.getText(SignTextSlot.FRONT).getMessages(false).stream().map(Component::getString).toList().equals(lines);
        }

        /** The spawn packet of the statue on stand {@code index}, as this peer was sent it. */
        ClientboundAddEntityPacket statue(Peer peer, int index) {
            int id = archive().view(peer.player).get(index);
            return peer.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == id).reduce((x, y) -> y)
                    .orElseThrow(() -> new AssertionError("No spawn packet for statue " + index));
        }

        /** The lines of the plaque over statue {@code id}: its name and, close by, the line under it. */
        List<String> texts(Peer peer, int id) {
            var plaque = archive().plaque(peer.player, id);
            return plaque.isPresent() ? PlaquePackets.lines(peer.client, plaque.getAsInt()) : List.of();
        }

        Optional<UUID> profile(Peer peer, int id) {
            return peer.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                    .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value).filter(v -> v instanceof ResolvableProfile)
                    .map(v -> ((ResolvableProfile) v).partialProfile().id()).reduce((x, y) -> y);
        }

        List<com.mojang.datafixers.util.Pair<EquipmentSlot, ItemStack>> worn(Peer peer, int id) {
            return peer.client.packets(ClientboundSetEquipmentPacket.class).stream().filter(p -> p.getEntity() == id)
                    .flatMap(p -> p.getSlots().stream()).toList();
        }

        /** First place on the highest stand, in Fast1's skin, named, its rank and time below; packets only. */
        void checkBoard() {
            var ordered = archive().stands();
            test.assertValueEqual(ordered.size(), 5, "Five stands");
            test.assertValueEqual(ordered.getFirst(), slots.getFirst(), "The raised stand is filled first");
            for (var peer : peers()) {
                var first = statue(peer, 0);
                var at = LobbyWorld.position(slots.getFirst());
                test.assertTrue(new Vec3(first.getX(), first.getY(), first.getZ()).distanceToSqr(at) < 1e-6, "First place stands on the raised stand");
                test.assertValueEqual(profile(peer, first.getId()), Optional.of(person("Fast1")), "Wearing first place's profile");
                var words = texts(peer, first.getId());
                test.assertTrue(words.size() == 2 && words.get(0).equals("Fast1") && words.get(1).matches("第 1 名 · \\d:\\d\\d:\\d\\d\\.\\d{3}"),
                        "The raised stand has room: name, then rank and time on one line: " + words);
                // Second place stands two blocks from a neighbour: too narrow for both phrases, so they break between them.
                var second = texts(peer, statue(peer, 1).getId());
                test.assertTrue(second.size() == 3 && second.get(1).equals("第 2 名") && second.get(2).matches("\\d:\\d\\d:\\d\\d\\.\\d{3}"),
                        "A narrow plaque breaks between the rank and the time, never inside either: " + second);
                for (int id : archive().view(peer.player)) test.assertTrue(peer.player.level().getEntity(id) == null, "Statues are packets only");
            }
            test.assertTrue(archive().view(a.player).stream().noneMatch(archive().view(b.player)::contains), "Each connection owns its own statue IDs");
        }

        /** The winner in front in the gear of the blow, the kill item in hand; the smoke reached the other peer too. */
        void checkLatestRound() {
            for (var peer : peers()) {
                int id = archive().view(peer.player).getFirst();
                test.assertValueEqual(profile(peer, id), Optional.of(person("Victor")), "The winner on the first stand");
                test.assertTrue(texts(peer, id).contains("胜者 · 0:40:00.000"), "The winner's line: " + texts(peer, id));
                var worn = worn(peer, id);
                test.assertTrue(worn.stream().anyMatch(p -> p.getFirst() == EquipmentSlot.MAINHAND && p.getSecond().is(Items.DIAMOND_SWORD)),
                        "The kill item in the main hand: " + worn);
                test.assertTrue(worn.stream().anyMatch(p -> p.getFirst() == EquipmentSlot.HEAD && p.getSecond().is(Items.DIAMOND_HELMET)), "The helmet of the blow");
                test.assertTrue(texts(peer, archive().view(peer.player).get(1)).contains("末地先锋"), "Ann reached the End first");
            }
            test.assertTrue(b.client.packets(ClientboundLevelParticlesPacket.class).stream().anyMatch(p -> p.particle().getType() == ParticleTypes.POOF),
                    "A puff of smoke over the stands for the peer who did not click");
        }

        /** The plaque over the winner on the first stand, as A reads it close by. */
        int plaque;

        /**
         * The winner's words float on a plaque over the first stand, not on the statue's own name tag: a text display just
         * over its head, the record under the name for a viewer close by, wrapped to the room beside the stand.
         */
        void checkPlaque() {
            int model = archive().view(a.player).getFirst();
            plaque = archive().plaque(a.player, model).orElseThrow();
            var spawn = a.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == plaque).reduce((x, y) -> y).orElseThrow();
            test.assertValueEqual(spawn.getType(), EntityTypes.TEXT_DISPLAY, "A plaque is a text display");
            var foot = LobbyWorld.position(slots.getFirst()).add(0, PlaqueLayout.OVER_HEAD, 0);
            test.assertTrue(new Vec3(spawn.getX(), spawn.getY(), spawn.getZ()).distanceToSqr(foot) < 1e-6, "Just over the statue's head");
            test.assertValueEqual(PlaquePackets.lines(a.client, plaque), List.of("Victor", "胜者 · 0:40:00.000"), "Name, then the record close by");
            test.assertTrue(a.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == model)
                    .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value)
                    .noneMatch(v -> v instanceof Component || v instanceof Optional<?> o && o.orElse(null) instanceof Component),
                    "The statue itself carries no name tag and no line under it");
            test.assertTrue(archive().view(a.player).contains(model) && !archive().view(a.player).contains(plaque), "Only statues take clicks");
        }

        /** No winner in a failed round: nobody wears gear or a winner's line. */
        void checkFailedRound() {
            for (var peer : peers()) {
                for (int id : archive().view(peer.player)) {
                    test.assertTrue(texts(peer, id).stream().noneMatch(w -> w.startsWith("胜者")), "No winner's line: " + texts(peer, id));
                    test.assertTrue(worn(peer, id).isEmpty(), "Nobody is dressed");
                }
            }
        }

        /** A right click on Fast-something's statue: A stands right before the first stand. */
        void clickStatue() {
            var at = LobbyWorld.position(slots.getFirst());
            teleport(a, at.add(0, 0, 2));
            int id = archive().view(a.player).getFirst();
            deskAnswers = DeskScreens.answers(a.client.packets());
            a.player.connection.handleInteract(new ServerboundInteractPacket(id, InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "The archive takes the right click");
        }

        void leftClickStatue() {
            int id = archive().view(a.player).getFirst();
            long answers = DeskScreens.answers(a.client.packets());
            a.player.connection.handleAttack(new ServerboundAttackPacket(id));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "The archive swallows the left click");
            test.assertValueEqual(DeskScreens.answers(a.client.packets()), answers, "A left click opens nothing");
        }

        // ---- Acting ----------------------------------------------------------------------------------------------

        /** A right-clicks the button block of {@code function}, standing on top of it. */
        void press(LobbyFunction function) {
            var pos = buttons.get(function);
            teleport(a, Vec3.atBottomCenterOf(pos.above()));
            if (function != LobbyFunction.ARCHIVE_INDEX) lastTurn = server.getTickCount();
            a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false), 700 + server.getTickCount() % 1000));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "The " + function.id() + " button takes the click");
        }

        /** Presses the archive list's button labelled {@code label}, the way a vanilla client sends it. */
        void click(Peer peer, MultiActionDialog dialog, String label) {
            var button = dialog.actions().stream().filter(x -> x.button().label().getString().equals(label)).findFirst()
                    .orElseThrow(() -> new AssertionError("Expected button " + label + " in " + DeskScreens.text(dialog)));
            var click = (ClickEvent.Custom) ((StaticAction) button.action().orElseThrow()).value();
            test.assertTrue(click.id().getPath().startsWith(ArchiveIndexPages.ACTIONS + "/"), "An archive click: " + click.id());
            test.assertTrue(click.id().getNamespace().equals(DialogClicks.NAMESPACE), "In the mod's namespace");
            // Vanilla's waiting screen ignores the clear that answers 关闭, leaving a five-second back button.
            test.assertValueEqual(dialog.common().afterAction(), net.minecraft.server.dialog.DialogAction.NONE,
                    "The archive list stays until the server answers");
            peer.player.connection.handleCustomClickAction(new ServerboundCustomClickActionPacket(click.id(), click.payload()));
        }

        void teleport(Peer peer, Vec3 pos) { peer.player.connection.teleport(pos.x, pos.y, pos.z, 0, 0); peer.client.acknowledge(); }

        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            Peer(String name) { profile = new GameProfile(UUID.randomUUID(), name); client = new TestClient(server, profile); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login data loaded"))
                        .thenExecute(() -> { player = client.player(); client.acknowledge(); })
                        .thenWaitUntil(() -> await(PlayerProfiles.canMoveInLobby(player), "Profile verification opens lobby movement"));
            }
            void disconnect() { client.disconnect(Component.literal("档案区回归结束")); player = client.player(); }
        }
    }
}
