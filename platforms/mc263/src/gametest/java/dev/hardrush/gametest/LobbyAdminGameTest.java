package dev.hardrush.gametest;

import com.mojang.authlib.GameProfile;
import dev.hardrush.core.api.MonotonicClock;
import dev.hardrush.core.lobby.LobbyCredits;
import dev.hardrush.core.lobby.plan.*;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.lobby.ButtonMenu;
import dev.hardrush.lobby.LobbyInteractions;
import dev.hardrush.lobby.pack.*;
import dev.hardrush.lobby.workshop.Workshop;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.round.RoundSession;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.world.mixin.TextDisplayAccessor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import xyz.nucleoid.fantasy.Fantasy;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;

/**
 * Installing a pack into the running production lobby and rolling back (design 10.2, M4), through {@link LobbyAdmin}
 * as the menu will call it. A test pack is made on the spot from the built-in one: its history lectern is unbound (a
 * stand-in must appear), the rules get an extra {@code interaction} entity, credits get a sign and a text display, and
 * a podium point is added. The install starts during the countdown and switches only once the round is back to waiting.
 * In the new lobby the podium shows its egg, then (read from a stand-in champion source) the champion's model, which
 * takes a defence in place, changes body for a new champion and opens a score card. Rolling back to the built-in pack
 * moves the podium to the default camp's own point.
 */
public final class LobbyAdminGameTest {
    private static final String PACK_NAME = "测试营地";
    private static final dev.hardrush.core.lobby.plan.PackCredits AUTHORS = new dev.hardrush.core.lobby.plan.PackCredits(
            List.of(dev.hardrush.core.lobby.plan.Credit.named("甲")), List.of(dev.hardrush.core.lobby.plan.Credit.named("乙")));
    /** Round 7 won in 1:02:03.456, as the podium's model says under the champion's name. */
    /** The champion's record close by: round and time, to the second. */
    private static final String PODIUM_SUBTITLE = "第 7 轮 · 1:02:03";

    @GameTest(maxTicks = 60000)
    public void installWaitsForTheRoundSwitchesEveryoneAndRollsBack(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.LOBBY_ADMIN)) { test.succeed(); return; }
        var f = new Fixture(test);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent(), "Lobby ready"))
                .thenExecute(f::bind);
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Peers in the lobby"))
                .thenExecute(f::openScratch)
                .thenWaitUntil(() -> f.await(f.scratchChunks.tick(), "Scratch dimension loaded"))
                .thenExecute(f::writePack)
                .thenWaitUntil(() -> {
                    var library = LobbyAdmin.library(f.server);
                    f.await(!library.loading() && library.packs().stream().anyMatch(p -> p.file().equals(f.pack)), "Library lists the pack");
                })
                .thenWaitUntil(() -> f.await(Workshop.get(f.server).filter(Workshop::loaded).isPresent(), "Workshop listing read"))
                .thenExecute(() -> {
                    // A builder sees the entry greyed out and cannot use it.
                    dev.hardrush.permission.WorkshopRosters.set(f.server, dev.hardrush.core.lobby.workshop.WorkshopRoster.Role.BUILDER,
                            new NameAndId(f.a.profile), true, "gametest");
                    test.assertTrue(Workshop.get(f.server).orElseThrow().openMenu(f.a.player), "The workshop chest opens for a builder");
                    int slot = f.slot("大厅包库与安装");
                    test.assertTrue(slot >= 0 && !f.item(slot).is(Items.BOOKSHELF), "The library entry is greyed out for a builder");
                    f.click("大厅包库与安装");
                    test.assertTrue(f.slot("当前大厅：", true) < 0, "A greyed entry opens nothing");
                    f.a.player.closeContainer();
                    f.op(f.a, PermissionLevel.OWNERS);
                    test.assertTrue(Workshop.get(f.server).orElseThrow().openMenu(f.a.player), "The workshop chest opens for level 4, a workshop administrator");
                    test.assertTrue(f.item(f.slot("大厅包库与安装")).is(Items.BOOKSHELF), "Level 4 gets a working entry");
                    f.click("大厅包库与安装");
                })
                .thenIdle(6)
                .thenExecute(() -> {
                    test.assertTrue(f.slot("当前大厅：默认营地", true) >= 0, "The top page names the live lobby");
                    test.assertFalse(f.item(f.slot("回到上一个大厅")).is(Items.RECOVERY_COMPASS), "Roll back is greyed with no previous lobby");
                    test.assertTrue(f.lore(f.slot("回到上一个大厅")).contains("没有上一个大厅可以回去"), "...and says why");
                    test.assertTrue(f.slot("安装进行中：", true) < 0, "No progress button while idle");
                    f.a.player.closeContainer();
                })
                .thenExecute(() -> {
                    var summary = LobbyAdmin.library(f.server).packs().stream().filter(p -> p.file().equals(f.pack)).findFirst().orElseThrow();
                    test.assertTrue(summary.installable(), "The test pack can be installed: " + summary.problems());
                    // The locker too: the default pack the test pack is cut from predates it.
                    test.assertValueEqual(summary.fallbacks(), List.of(LobbyFunction.HISTORY, LobbyFunction.LOCKER), "The library says history gets a stand-in");
                    test.assertValueEqual(summary.manifest().orElseThrow().name(), PACK_NAME, "Name from pack.json");
                    // Ready in the circle: the countdown runs (on a frozen clock), so no switch is allowed.
                    f.place(f.a, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.COUNTDOWN && f.idle(), "Countdown"))
                .thenExecute(() -> {
                    f.before = LobbyWorld.open(f.server).installation().orElseThrow();
                    f.oldKey = LobbyWorld.open(f.server).key();
                    test.assertTrue(Workshop.get(f.server).orElseThrow().openMenu(f.a.player), "Open the workshop chest");
                    f.click("大厅包库与安装");
                })
                .thenIdle(6)
                .thenExecute(() -> f.click("大厅包库"))
                .thenIdle(6)
                .thenWaitUntil(() -> { f.refresh(); f.await(f.slot("测试营地 v2") >= 0, "Library page lists the test pack"); })
                .thenExecute(() -> {
                    test.assertTrue(f.lore(f.slot("测试营地 v2")).contains("会放临时设施：战绩"), "The library lore names the stand-in: " + f.lore(f.slot("测试营地 v2")));
                    f.click("测试营地 v2");
                })
                .thenIdle(6)
                .thenExecute(() -> {
                    test.assertTrue(f.item(f.slot("安装")).is(Items.ENDER_PEARL), "The detail page offers installing");
                    f.click("安装");
                })
                .thenIdle(6)
                .thenExecute(() -> {
                    test.assertTrue(LobbyAdmin.progress(f.server).isEmpty(), "Installing asks for confirmation first");
                    f.click("确认安装");
                    test.assertTrue(LobbyAdmin.progress(f.server).isPresent(), "Confirming starts the install");
                    test.assertTrue(f.slot("安装进行中：", true) >= 0, "The top page shows the install progress");
                    test.assertFalse(f.item(f.slot("回到上一个大厅")).is(Items.RECOVERY_COMPASS), "Roll back is greyed while installing");
                    test.assertFalse(LobbyAdmin.install(f.server, f.pack, null).accepted(), "Only one install at a time");
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).map(LobbyAdmin.Progress::waitingForSwitch).orElse(false), "Built, waiting for the round"))
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(LobbyAdmin.progress(f.server).orElseThrow().waitingForSwitch(), "Still waiting during the countdown");
                    test.assertValueEqual(LobbyWorld.open(f.server).key(), f.oldKey, "The live lobby is unchanged while waiting");
                    test.assertValueEqual(readCurrent(f).seq(), f.before.seq(), "current.json still names the old lobby");
                    f.place(f.a, Landing.CENTRAL);
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before.seq(), "Switched once back to waiting"))
                .thenExecute(() -> f.checkSwitched(PACK_NAME))
                .thenWaitUntil(() -> f.await(f.server.getLevel(f.oldKey) == null, "Old lobby dimension deleted"))
                .thenExecute(f::checkNewLobby)
                .thenWaitUntil(() -> f.await(dev.hardrush.record.DeskScreens.latest(f.a.client.packets()) != f.deskSeen
                        && dev.hardrush.record.DeskScreens.page(f.a.client.packets()).contains("现任冠军"), "The stand-in lectern opens the record desk"))
                .thenWaitUntil(() -> f.await(f.eggAt(f.a, f.podiumAt) && f.eggAt(f.b, f.podiumAt), "Both peers see the podium"))
                .thenExecute(() -> f.checkEmptyPodium(f.podiumAt))
                // The record under the champion's name shows only close by: both peers step in front of the podium.
                .thenExecute(() -> { for (var peer : List.of(f.a, f.b)) f.teleport(peer, LobbyWorld.position(f.podiumAt).add(0, 0, 2)); })
                .thenExecute(() -> f.crown(f.firstChampion(0)))
                .thenWaitUntil(() -> f.await(f.models(f.a).size() == 1 && f.models(f.b).size() == 1, "The champion stands on the podium"))
                .thenExecute(f::checkChampion)
                .thenExecute(() -> f.crown(f.firstChampion(1)))
                .thenWaitUntil(() -> f.await(f.texts(f.a, f.championId).equals(List.of("Lin", "已守擂 1 轮", PODIUM_SUBTITLE)),
                        "A defence shows under the name, whole on one line, the record still close by"))
                .thenExecute(f::checkDefence)
                .thenWaitUntil(() -> f.await(f.hint(f.a).contains("右键查看第 8 轮成绩卡"), "Aiming at the new champion says what a click does"))
                .thenExecute(f::clickChampion)
                .thenWaitUntil(() -> f.await(dev.hardrush.record.DeskScreens.answers(f.a.client.packets()) > f.deskAnswers
                        && dev.hardrush.record.DeskScreens.page(f.a.client.packets()).contains("这一轮还没有结束"),
                        "A right click asks the record desk for the champion's round card"))
                .thenExecute(f::leftClickChampion)
                .thenWaitUntil(() -> f.await(f.creditsWritten(), "Credits written"))
                .thenExecute(() -> {
                    LobbyInteractions.get(f.server).orElseThrow().podium().useSource(null);
                    f.before = LobbyWorld.open(f.server).installation().orElseThrow();
                    f.oldKey = LobbyWorld.open(f.server).key();
                    var rollback = LobbyAdmin.rollback(f.server, null);
                    test.assertTrue(rollback.accepted(), rollback.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before.seq(), "Rolled back"))
                .thenExecute(() -> {
                    f.checkSwitched("默认营地");
                    test.assertValueEqual(LobbyWorld.open(f.server).installation().orElseThrow().pack().id(), "default", "Back to the default pack");
                    test.assertTrue(LobbyWorld.open(f.server).plan().triggers(LobbyFunction.HISTORY).stream().allMatch(t -> t.block() != null
                            && t.block().equals(new Cell(-22, 65, 3))), "The default history lectern is bound again");
                    var podiums = LobbyWorld.open(f.server).plan().points(LobbyFunction.PODIUM);
                    test.assertTrue(podiums.size() == 1 && podiums.getFirst().cell().equals(new Cell(-19, 66, 3)), "The built-in pack's podium: " + podiums);
                    f.podiumAt = podiums.getFirst();
                })
                // The test pack's podium goes with its lobby; the default camp's shows the egg, as nobody has won here.
                .thenWaitUntil(() -> f.await(f.eggAt(f.a, f.podiumAt) && f.eggAt(f.b, f.podiumAt), "The default camp's podium replaces the test pack's"))
                .thenExecute(() -> f.checkEmptyPodium(f.podiumAt))
                .thenWaitUntil(() -> f.await(f.server.getLevel(f.oldKey) == null, "Test lobby dimension deleted"))
                .thenExecute(() -> {
                    f.a.disconnect(); f.b.disconnect();
                    try { Files.deleteIfExists(f.pack); } catch (IOException ignored) {}
                    System.out.println("LOBBY_ADMIN_PASS: install waits for the round, switch moves everyone, stand-in, entity trigger, credits, rollback");
                })
                .thenSucceed();
    }

    private static LobbyInstallation readCurrent(Fixture f) {
        try { return LobbyWorld.open(f.server).storage().readCurrent().orElseThrow(); }
        catch (IOException | PackException e) { throw new IllegalStateException(e); }
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final Peer a, b;
        RoundSession session;
        PlayerProfiles profiles;
        String lastStage;
        int stageStarted;
        xyz.nucleoid.fantasy.RuntimeLevelHandle scratch;
        ChunkWarmup scratchChunks;
        PackContents base;
        Path pack;
        LobbyInstallation before;
        ResourceKey<Level> oldKey;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("LobbyAdminA"); b = new Peer("LobbyAdminB");
        }

        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** The session's clock only moves when the test says so: the countdown never runs out. */
        void bind() {
            session = service("SESSIONS"); profiles = service("PROFILES");
            clock.set(System.nanoTime());
            try {
                var last = RoundSession.class.getDeclaredField("lastCheckpointNanos"); last.setAccessible(true); last.set(session, clock.get());
                var ef = RoundSession.class.getDeclaredField("engine"); ef.setAccessible(true); var engine = ef.get(session);
                var boundary = dev.hardrush.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Lobby admin stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 6000) throw new IllegalStateException("Lobby admin stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + LobbyAdmin.progress(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        void op(Peer peer, PermissionLevel level) {
            server.getPlayerList().op(new NameAndId(peer.profile), Optional.of(LevelBasedPermissionSet.forLevel(level)), Optional.empty());
        }
        net.minecraft.world.item.ItemStack item(int slot) { return a.player.containerMenu.getSlot(slot).getItem(); }
        /** The chest slot labelled {@code label} (or starting with it); -1 when there is none. */
        int slot(String label) { return slot(label, false); }
        int slot(String label, boolean prefix) {
            if (!ButtonMenu.isMenu(a.player)) return -1;
            for (int i = 0; i < 54; i++) {
                var name = item(i).getHoverName().getString();
                if (prefix ? name.startsWith(label) : name.equals(label)) return i;
            }
            return -1;
        }
        String lore(int slot) {
            var lore = item(slot).get(DataComponents.LORE);
            return lore == null ? "" : String.join(" | ", lore.lines().stream().map(Component::getString).toList());
        }
        void click(String label) {
            int slot = slot(label);
            test.assertTrue(slot >= 0, "Button " + label + " is on the page: " + (ButtonMenu.isMenu(a.player)
                    ? java.util.stream.IntStream.range(0, 54).mapToObj(i -> item(i).getHoverName().getString()).filter(n -> !n.isEmpty()).toList()
                    : "no menu open, container " + a.player.containerMenu));
            // Ticks run faster than real time here, and a menu drops repeated clicks within its cooldown.
            long until = System.nanoTime() + ButtonMenu.BUTTON_COOLDOWN_NANOS + 50_000_000L;
            while (System.nanoTime() < until) java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
            a.player.containerMenu.clicked(slot, 0, ContainerInput.PICKUP, a.player);
        }
        void refresh() { if (a.player.containerMenu instanceof ButtonMenu menu) menu.refresh(); }
        dev.hardrush.core.round.RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        void place(Peer peer, Landing landing) { profiles.placeInLobby(peer.player, landing); peer.client.acknowledge(); }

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
                return level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()
                        && level.getBlockState(pos.below()).isCollisionShapeFullBlock(level, pos.below());
            };
            // Away from the central landing, so the history stand-in has its own spot.
            var away = new Point(central.x() - 12, central.y(), central.z(), 0);
            var signCell = FallbackSites.find(plan, away, List.of(), ground).orElseThrow(() -> new AssertionError("No room for the credits sign"));
            var clickCell = FallbackSites.find(plan, away, List.of(signCell), ground).orElseThrow(() -> new AssertionError("No room for the interaction"));
            var podiumCell = FallbackSites.find(plan, away, List.of(signCell, clickCell), ground).orElseThrow(() -> new AssertionError("No room for the podium"));
            podiumAt = new Point(podiumCell.x() + .5, podiumCell.y(), podiumCell.z() + .5, 90);
            level.setBlock(new BlockPos(signCell.x(), signCell.y(), signCell.z()), Blocks.OAK_SIGN.defaultBlockState(), 3);
            var click = new Interaction(EntityTypes.INTERACTION, level);
            click.snapTo(clickCell.x() + .5, clickCell.y(), clickCell.z() + .5);
            click.addTag(MarkerTags.FUNCTION + LobbyFunction.RULES.id());
            level.addFreshEntity(click);
            var displayAt = new Point(central.x(), central.y() + 3, central.z(), 0);
            var display = new Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
            display.snapTo(displayAt.x(), displayAt.y(), displayAt.z());
            display.addTag(MarkerTags.FUNCTION + LobbyFunction.CREDITS.id());
            level.addFreshEntity(display);

            var triggers = new ArrayList<>(plan.triggers().stream().filter(t -> t.function() != LobbyFunction.HISTORY).toList());
            triggers.add(new Trigger(LobbyFunction.RULES, null, null, new Point(clickCell.x() + .5, clickCell.y(), clickCell.z() + .5, 0)));
            var texts = new ArrayList<>(plan.texts());
            texts.add(new TextSlot(LobbyFunction.CREDITS, signCell, new Point(signCell.x() + .5, signCell.y() + 1, signCell.z() + .5, 0)));
            texts.add(new TextSlot(LobbyFunction.CREDITS, null, displayAt));
            var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
            points.putAll(plan.points());
            points.put(LobbyFunction.PODIUM, List.of(podiumAt));
            var changed = new LobbyPlan(bounds, triggers, plan.models(), points, plan.zones(), plan.altarLights(), texts, plan.seats());
            var m = base.manifest();
            var manifest = new PackManifest(m.format(), "admin-test", PACK_NAME, AUTHORS, 2, m.created(), m.modVersion(), PackTiles.currentDataVersion(), bounds, m.look());
            pack = LobbyWorld.open(server).storage().packs().resolve(manifest.fileName());
            try {
                PackFile.write(pack, manifest, changed, PackCapture.captureAll(level, bounds, OptionalInt.empty()));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } finally {
                scratchChunks.close();
                scratch.delete();
            }
        }

        /** Both peers stand in the new lobby near its central landing, in lobby mode. */
        void checkSwitched(String name) {
            var lobby = LobbyWorld.open(server);
            test.assertValueEqual(lobby.installation().orElseThrow().pack().name(), name, "Switched to " + name);
            test.assertFalse(lobby.key().equals(oldKey), "A new dimension");
            test.assertValueEqual(readCurrent(this), lobby.installation().orElseThrow(), "current.json names the live lobby");
            for (var peer : List.of(a, b)) {
                test.assertTrue(peer.player.level() == lobby.holdingLevel(), peer.profile.name() + " was moved into the new lobby");
                test.assertTrue(LobbyPlanFixtures.atCentralLanding(lobby.plan(), peer.player.position()),
                        peer.profile.name() + " stands on a central landing: " + peer.player.position());
                test.assertTrue(PlayerProfiles.canMoveInLobby(peer.player), peer.profile.name() + " can still move");
            }
        }

        /** The newest dialog packet of A before it right-clicked the stand-in lectern. */
        Object deskSeen;

        void checkNewLobby() {
            var lobby = LobbyWorld.open(server);
            var plan = lobby.plan();
            var router = LobbyInteractions.get(server).orElseThrow();
            // The history stand-in: a lectern beside the central landing that opens the records.
            var history = plan.triggers(LobbyFunction.HISTORY);
            test.assertValueEqual(history.size(), 1, "One history binding, the stand-in");
            var lectern = LobbyWorld.pos(history.getFirst().block());
            test.assertTrue(lobby.holdingLevel().getBlockState(lectern).is(Blocks.LECTERN), "A lectern stands in for history");
            teleport(a, Vec3.atBottomCenterOf(lectern.south(2)));
            deskSeen = dev.hardrush.record.DeskScreens.latest(a.client.packets());
            a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(lectern), Direction.UP, lectern, false), 901));
            test.assertValueEqual(router.lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED, "The stand-in lectern takes the click for the records");
            // The pack's own history lectern is still there, but no longer bound.
            var old = new BlockPos(-22, 65, 3);
            test.assertTrue(lobby.holdingLevel().getBlockState(old).is(Blocks.LECTERN), "The unbound lectern was installed");
            teleport(a, Vec3.atBottomCenterOf(old.south(2)));
            a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(old), Direction.UP, old, false), 902));
            test.assertFalse(ButtonMenu.isMenu(a.player), "The unbound lectern does nothing");

            // The interaction entity tagged for the rules opens the rule book on a right click, not on a left click.
            var b = plan.bounds();
            var box = new AABB(b.min().x(), b.min().y(), b.min().z(), b.max().x() + 1, b.max().y() + 1, b.max().z() + 1);
            var click = lobby.holdingLevel().getEntities(EntityTypeTest.forClass(Interaction.class), box,
                    e -> e.entityTags().contains(MarkerTags.FUNCTION + LobbyFunction.RULES.id()));
            test.assertValueEqual(click.size(), 1, "The tagged interaction entity was installed");
            var entity = click.getFirst();
            teleport(a, entity.position().add(0, 0, 1.5));
            long books = a.books();
            a.player.connection.handleAttack(new ServerboundAttackPacket(entity.getId()));
            test.assertValueEqual(a.books(), books, "A left click does not open the rules");
            a.player.connection.handleInteract(new ServerboundInteractPacket(entity.getId(), InteractionHand.MAIN_HAND, new Vec3(0, .5, 0), false));
            test.assertValueEqual(router.lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED, "The tagged entity is a rules trigger");
            test.assertValueEqual(a.books(), books + 1, "A right click opens the rule book");
            a.player.connection.handleInteract(new ServerboundInteractPacket(entity.getId(), InteractionHand.OFF_HAND, new Vec3(0, .5, 0), false));
            test.assertValueEqual(a.books(), books + 1, "The off-hand repeat opens nothing more");
        }

        // ---- The podium ------------------------------------------------------------------------------------------

        Point podiumAt;
        final UUID championId = UUID.randomUUID(), challengerId = UUID.randomUUID();
        /** The champion's model shown to A, and how many dialogs A had seen before clicking it. */
        int championModel;
        UUID championUuid;
        long deskAnswers;

        List<Integer> podium(Peer peer) { return PodiumPackets.view(peer.player); }
        /** The podium's spawn packets of {@code type} that this peer still shows. */
        List<ClientboundAddEntityPacket> shown(Peer peer, net.minecraft.world.entity.EntityType<?> type) { return PodiumPackets.shown(peer.player, peer.client, type); }
        /** Every podium gold team this peer was ever sent. */
        List<String> podiumTeams(Peer peer) {
            return peer.client.packets(net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.class).stream()
                    .map(net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket::getName)
                    .filter(name -> name.startsWith(dev.hardrush.lobby.LobbyPodium.TEAM_PREFIX)).distinct().toList();
        }
        List<ClientboundAddEntityPacket> models(Peer peer) { return PodiumPackets.models(peer.player, peer.client); }
        List<Object> data(Peer peer, int id) { return PodiumPackets.data(peer.client, id); }
        List<String> texts(Peer peer, UUID player) { return PodiumPackets.texts(peer.player, peer.client, player); }
        Optional<UUID> profile(Peer peer, int id) { return PodiumPackets.profile(peer.client, id); }
        List<com.mojang.datafixers.util.Pair<net.minecraft.world.entity.EquipmentSlot, net.minecraft.world.item.ItemStack>> worn(Peer peer, int id) {
            return PodiumPackets.worn(peer.client, id);
        }
        String hint(Peer peer) {
            return LobbyInteractions.get(server).orElseThrow().hints(peer.player).current(System.nanoTime() / 1_000_000).orElse("");
        }

        /** Lin won round 7 in a diamond helmet, sword in hand, and finished the dragon with a bed. */
        dev.hardrush.core.record.ChampionStand firstChampion(long defenses) {
            var registries = server.registryAccess();
            var look = new dev.hardrush.core.record.FinisherLook(championId, Arrays.asList(
                    dev.hardrush.record.ItemLooks.encode(new net.minecraft.world.item.ItemStack(Items.DIAMOND_HELMET), registries),
                    null, null, null,
                    dev.hardrush.record.ItemLooks.encode(new net.minecraft.world.item.ItemStack(Items.DIAMOND_SWORD), registries), null),
                    dev.hardrush.record.ItemLooks.encode(new net.minecraft.world.item.ItemStack(Items.BED.red()), registries));
            return new dev.hardrush.core.record.ChampionStand(champion(championId, "Lin", 7, defenses), Optional.of(look));
        }
        /** Aki holds round 8 by an administrator's correction: the recorded finisher look is still Lin's. */
        dev.hardrush.core.record.ChampionStand challenger() {
            var look = new dev.hardrush.core.record.FinisherLook(championId, Arrays.asList(null, null, null, null, null, null),
                    dev.hardrush.record.ItemLooks.encode(new net.minecraft.world.item.ItemStack(Items.BED.red()), server.registryAccess()));
            return new dev.hardrush.core.record.ChampionStand(champion(challengerId, "Aki", 8, 0), Optional.of(look));
        }
        private dev.hardrush.core.record.Champion champion(UUID player, String name, long sequence, long defenses) {
            var round = new dev.hardrush.core.record.RoundHistory(UUID.randomUUID(), sequence, 42, dev.hardrush.core.config.RulesConfig.defaults(),
                    new dev.hardrush.core.round.RoundResult(dev.hardrush.core.round.RoundResult.Kind.COMPLETED, player, "FIRST_DRAGON_HUMAN_FINAL_HIT"),
                    3_723_456_000_000L, false, true, 1, Set.of());
            return new dev.hardrush.core.record.Champion(player, name, null, round, defenses);
        }
        /** The podium reads its champion from {@code stand} from now on, instead of the session's records. */
        void crown(dev.hardrush.core.record.ChampionStand stand) {
            LobbyInteractions.get(server).orElseThrow().podium()
                    .useSource(() -> java.util.concurrent.CompletableFuture.completedFuture(Optional.of(stand)));
        }

        /** Whether this peer is shown a dragon egg on {@code point}. */
        boolean eggAt(Peer peer, Point point) {
            var at = LobbyWorld.position(point);
            return shown(peer, EntityTypes.BLOCK_DISPLAY).stream().anyMatch(egg -> new Vec3(egg.getX(), egg.getY(), egg.getZ()).distanceToSqr(at) < 1e-6);
        }

        /** Nobody has won in this storage: a dragon egg under its label, sent to each peer and never in the world. */
        void checkEmptyPodium(Point point) {
            var at = LobbyWorld.position(point);
            for (var peer : List.of(a, b)) {
                var eggs = shown(peer, EntityTypes.BLOCK_DISPLAY);
                test.assertValueEqual(eggs.size(), 1, "One egg on the one podium for " + peer.profile.name());
                var egg = eggs.getFirst();
                test.assertTrue(new Vec3(egg.getX(), egg.getY(), egg.getZ()).distanceToSqr(at) < 1e-6, "The egg sits on the podium point");
                test.assertTrue(data(peer, egg.getId()).stream().anyMatch(v -> v instanceof net.minecraft.world.level.block.state.BlockState state
                        && state.is(Blocks.DRAGON_EGG)), "A block display of a dragon egg");
                var labels = shown(peer, EntityTypes.TEXT_DISPLAY);
                test.assertValueEqual(labels.size(), 1, "One label over the egg");
                test.assertTrue(data(peer, labels.getFirst().getId()).stream().anyMatch(v -> v instanceof Component text
                        && text.getString().startsWith("虚位以待")), "The label says the place is waiting");
                test.assertTrue(models(peer).isEmpty(), "No model without a champion");
                test.assertFalse(PodiumPackets.glowing(peer.client, eggs.getFirst().getId()), "The egg does not glow");
                // After a rollback the test pack's champion went with its lobby, and their gold team with them.
                test.assertTrue(podiumTeams(peer).stream().allMatch(team -> PodiumPackets.removed(peer.client, team)),
                        "No podium gold team is left standing: " + podiumTeams(peer));
                for (int id : podium(peer)) test.assertTrue(peer.player.level().getEntity(id) == null, "Podium entities are packets only");
            }
            test.assertTrue(podium(a).stream().noneMatch(podium(b)::contains), "Each connection owns its own podium IDs");
        }

        /** The champion in place of the egg: skin, name, subtitle, facing and the bed of the winning blow in hand. */
        void checkChampion() {
            var at = LobbyWorld.position(podiumAt);
            for (var peer : List.of(a, b)) {
                var model = models(peer).getFirst();
                test.assertTrue(new Vec3(model.getX(), model.getY(), model.getZ()).distanceToSqr(at) < 1e-6, "The model stands on the point");
                test.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(model.getYRot() - 90)) < 2, "It faces the point's way: " + model.getYRot());
                test.assertTrue(Math.abs(model.getXRot() - dev.hardrush.lobby.LobbyPodium.CHIN_UP) < 2, "Chin up: " + model.getXRot());
                test.assertTrue(PodiumPackets.glowing(peer.client, model.getId()), "The champion's model glows");
                test.assertValueEqual(PodiumPackets.teamColor(peer.client, model.getUUID()), Optional.of(net.minecraft.world.scores.TeamColor.GOLD),
                        "In the champion's gold");
                test.assertValueEqual(profile(peer, model.getId()), Optional.of(championId), "Wearing the champion's profile");
                var texts = texts(peer, championId);
                test.assertValueEqual(texts, List.of("Lin", PODIUM_SUBTITLE), "Name, then round and time under it");
                var worn = worn(peer, model.getId());
                test.assertTrue(worn.stream().anyMatch(p -> p.getFirst() == net.minecraft.world.entity.EquipmentSlot.MAINHAND && p.getSecond().is(Items.BED.red())),
                        "The kill item in the main hand, not the sword: " + worn);
                test.assertTrue(worn.stream().anyMatch(p -> p.getFirst() == net.minecraft.world.entity.EquipmentSlot.HEAD && p.getSecond().is(Items.DIAMOND_HELMET)),
                        "The helmet worn at the blow");
                test.assertTrue(shown(peer, EntityTypes.BLOCK_DISPLAY).isEmpty(), "The egg is gone");
                var plaque = LobbyInteractions.get(peer.player.level().getServer()).orElseThrow().podium().plaque(peer.player, model.getId()).orElseThrow();
                test.assertValueEqual(shown(peer, EntityTypes.TEXT_DISPLAY).stream().map(ClientboundAddEntityPacket::getId).toList(), List.of(plaque),
                        "The egg's plaque went with it; the only words are the champion's plaque");
                test.assertTrue(peer.player.level().getEntity(model.getId()) == null, "The model is packets only");
            }
            championModel = models(a).getFirst().getId();
            championUuid = models(a).getFirst().getUUID();
        }

        /**
         * A defence changed only the line under the name, on the same model. Then a new champion is crowned, and A
         * stands two blocks in front of the podium looking at it.
         */
        void checkDefence() {
            test.assertValueEqual(models(a).getFirst().getId(), championModel, "The same model, restyled rather than respawned");
            crown(challenger());
            var at = LobbyWorld.position(podiumAt);
            a.player.connection.teleport(at.x, at.y, at.z + 2, 180, 0);
            a.client.acknowledge();
        }

        /** The new champion replaced the old model; a right click on it goes to the record desk. */
        void clickChampion() {
            var model = models(a).getFirst();
            test.assertValueEqual(profile(a, model.getId()), Optional.of(challengerId), "The new champion replaced the old one");
            test.assertTrue(model.getId() != championModel, "A new body is a new model");
            test.assertTrue(worn(a, model.getId()).stream().allMatch(p -> p.getSecond().isEmpty()),
                    "A champion named by correction does not wear the recorded finisher's gear");
            test.assertTrue(texts(a, challengerId).contains("第 8 轮 · 1:02:03"), "The new record: " + texts(a, challengerId));
            // A has stood two blocks in front of the podium, looking at it, since the challenger was crowned.
            test.assertFalse(PodiumPackets.turned(a.client, model.getId()) || PodiumPackets.turned(a.client, championModel),
                    "The champion's head never turns toward a viewer");
            test.assertTrue(PodiumPackets.glowing(a.client, model.getId()), "The new champion glows");
            test.assertValueEqual(PodiumPackets.teamColor(a.client, model.getUUID()), Optional.of(net.minecraft.world.scores.TeamColor.GOLD),
                    "The new champion in gold");
            test.assertTrue(PodiumPackets.teams(a.client, championUuid).stream().allMatch(team -> PodiumPackets.removed(a.client, team)),
                    "The old model's gold team is taken back with it");
            championModel = model.getId();
            deskAnswers = dev.hardrush.record.DeskScreens.answers(a.client.packets());
            var router = LobbyInteractions.get(server).orElseThrow();
            a.player.connection.handleInteract(new ServerboundInteractPacket(championModel, InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false));
            test.assertValueEqual(router.lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED, "The podium takes the right click");
        }

        /** A left click is swallowed and opens nothing. */
        void leftClickChampion() {
            var router = LobbyInteractions.get(server).orElseThrow();
            long answers = dev.hardrush.record.DeskScreens.answers(a.client.packets());
            a.player.connection.handleAttack(new ServerboundAttackPacket(championModel));
            test.assertValueEqual(router.lastResult(a.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED, "The podium swallows the left click");
            test.assertValueEqual(dev.hardrush.record.DeskScreens.answers(a.client.packets()), answers, "A left click opens nothing");
        }

        boolean creditsWritten() {
            var lobby = LobbyWorld.open(server);
            var plan = lobby.plan();
            var want = LobbyCredits.signLines(PACK_NAME, 2, AUTHORS);
            for (var slot : plan.texts(LobbyFunction.CREDITS)) {
                if (slot.sign() == null) continue;
                if (!(lobby.holdingLevel().getBlockEntity(LobbyWorld.pos(slot.sign())) instanceof SignBlockEntity sign)) return false;
                var lines = sign.getText(SignTextSlot.FRONT).getMessages(false).stream().map(Component::getString).toList();
                if (!lines.equals(want)) return false;
            }
            var b = plan.bounds();
            var box = new AABB(b.min().x(), b.min().y(), b.min().z(), b.max().x() + 1, b.max().y() + 1, b.max().z() + 1);
            var displays = lobby.holdingLevel().getEntities(EntityTypeTest.forClass(Display.TextDisplay.class), box,
                    e -> e.entityTags().contains(MarkerTags.FUNCTION + LobbyFunction.CREDITS.id()));
            return displays.size() == 1 && ((TextDisplayAccessor) displays.getFirst()).hardrush$text().getString()
                    .equals(LobbyCredits.display(PACK_NAME, 2, AUTHORS));
        }

        void teleport(Peer peer, Vec3 pos) { peer.player.connection.teleport(pos.x, pos.y, pos.z, 0, 0); peer.client.acknowledge(); }

        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            Peer(String name) { profile = new GameProfile(UUID.randomUUID(), name); client = new TestClient(server, profile); }
            long books() { return client.packets(ClientboundOpenBookPacket.class).size(); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login data loaded"))
                        .thenExecute(() -> {
                            player = client.player(); client.acknowledge();
                        }).thenWaitUntil(() -> await(PlayerProfiles.canMoveInLobby(player), "Profile verification opens lobby movement"));
            }
            void disconnect() {
                client.disconnect(Component.literal("大厅安装回归结束")); player = client.player();
            }
        }
    }
}
