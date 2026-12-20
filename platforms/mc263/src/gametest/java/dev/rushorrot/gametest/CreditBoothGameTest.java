package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.lobby.PlaqueLayout;
import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.lobby.PersonBooths;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.pack.*;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.ItemLooks;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.view.ObserverView;
import dev.rushorrot.world.LobbyWorld;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import xyz.nucleoid.fantasy.Fantasy;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;

/**
 * The camp's person stands (design 作者展位 3, 自定义假人) on the production lobby, through a pack installed on the
 * spot: the built-in camp with two author stands (one raised, so it is filled first) and three co-author stands,
 * crediting three authors and two co-authors, a mod author stand and two custom figure stands. The GameTest server is
 * offline, so everybody is looked up and recognised by player name. The first author is peer A, who is in camp, and
 * wears a chestplate by their stand's style; the stand-in lookup knows a skin for the first co-author's name, newer than
 * the one the pack recorded, and for the mod's author; the first figure is FriendX, whom it learns a skin for only
 * later, turning its head alone, in a helmet and holding a stick, with a page of two buttons; the second figure is
 * nobody, lying down and not turning.
 *
 * <p>Checked, in order: the authors and co-authors on their stands in order, the third author left off and the third
 * co-author stand empty; the plaques (the name in its role's colour, the role, and 当前在线 under A's name); what
 * they hold; the looked-up skin and the default one; the mod's author on their stand with the skin their account was
 * looked up to have, their plaque, book and the mod's introduction; the introduction a right click opens, and a left
 * click swallowed; the figures: their plaques, what they wear, how they turn, the pose, the page and the hits that end
 * in a totem; the mod author, who cannot be hit, and their page; the half-hourly lookup, shortened, putting a new skin
 * on;
 * A coming close: the greeting (the enchanting table's sound, a gust of runes, a wave of the book), every statue of A
 * turning head and body to A rather than B, the runes running to A, the statue crouching while A sneaks and waving
 * when A swings; A walking off: the statue turns to B, no longer copies A, and runes swirl into the books, more for an
 * author than a co-author; the replay restatement; A coming back within a minute is not greeted again; A leaving takes
 * 当前在线 off. Rolling back to the built-in camp leaves no stand.
 */
public final class CreditBoothGameTest {
    /** Longer than a book's title: the book in the author's hand is cut, the introduction is not. */
    private static final String PACK_NAME = "作者展位测试营地·" + "长".repeat(30);
    private static final String DESCRIPTION = "一座只为测试作者展位而建的营地。";
    private static final PlayerSkin RECORDED = new PlayerSkin("recorded-skin", null);
    private static final PlayerSkin FRESH = new PlayerSkin("fresh-skin", "fresh-signature");
    private static final PlayerSkin MOD_AUTHOR_SKIN = new PlayerSkin("mod-author-skin", "mod-author-signature");
    private static final PlayerSkin FRIEND_SKIN = new PlayerSkin("friend-skin", "friend-signature");
    private static final UUID MOD_AUTHOR_ID = UUID.nameUUIDFromBytes("credit-test:3Leaves".getBytes(StandardCharsets.UTF_8));
    /** The statues: authors, co-authors, the mod's author, then the figures in their points' order. */
    private static final int MOD_AUTHOR = 4, FRIEND = 5, NOBODY = 6, STATUES = 7;
    /** Skins are looked up again this often here, instead of every half hour. */
    private static final int REFRESH = 200;
    /** Ticks between blows: past the ten a hit keeps a stand from the next, short of the five seconds it heals in. */
    private static final int BLOW_APART = 12;
    private static final String FRIEND_PAGE = "粉丝群见\n第二行";

    @GameTest(maxTicks = 40000)
    public void creditStandsShowThePacksAuthors(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CREDIT_BOOTHS)) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, () -> { ProfileLookup.override(null); PersonBooths.refreshEvery(0); });
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent(), "Lobby ready"));
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenExecute(() -> {
                    test.assertValueEqual(f.booths().occupants().stream().map(PersonBooths.Occupant::function).toList(), List.of(LobbyFunction.MOD_AUTHOR_SLOT),
                            "The built-in camp has only the mod author's stand");
                    // Never Mojang: only the first co-author's and the mod's author's names have skins, FriendX's only later.
                    ProfileLookup.override(new ProfileLookup.Resolver(f::lookUp, id -> Optional.empty()));
                    PersonBooths.refreshEvery(REFRESH);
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
                    var install = LobbyAdmin.install(f.server, f.pack, null);
                    test.assertTrue(install.accepted(), install.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before, "Switched to the credits pack"))
                .thenExecute(() -> { f.teleport(f.a, f.away()); f.teleport(f.b, f.front()); })
                .thenWaitUntil(() -> f.await(f.booths().occupants().size() == STATUES && f.caughtUp(), "Both peers see the seven filled stands"))
                .thenWaitUntil(() -> f.await(f.skin(f.b, 2).map(FRESH.value()::equals).orElse(false), "The looked-up skin replaces the recorded one"))
                .thenWaitUntil(() -> f.await(f.lines(f.b, 0).size() == 3, "Close by, the plaques show the role and that A is online"))
                .thenWaitUntil(() -> f.await(f.caughtUp() && f.byName(f.b, 1).equals(Optional.of("Ghost"))
                                && f.byName(f.b, FRIEND).equals(Optional.of("FriendX")),
                        "Every lookup has answered: nobody found for Ghost or FriendX, whose clients resolve the names"))
                .thenExecute(f::checkStands)
                .thenExecute(f::checkPlaques)
                .thenExecute(f::checkHeld)
                .thenExecute(f::checkSkins)
                // ---- The mod's author ----
                .thenWaitUntil(() -> f.await(f.skin(f.b, MOD_AUTHOR).map(MOD_AUTHOR_SKIN.value()::equals).orElse(false),
                        "The mod's author wears the skin their account was looked up to have"))
                .thenExecute(() -> f.teleport(f.b, f.statueFeet(MOD_AUTHOR).add(0, 0, 2)))
                .thenWaitUntil(() -> f.await(f.lines(f.b, MOD_AUTHOR).size() == 2, "Close by, the mod author's plaque shows the role"))
                .thenExecute(f::checkModAuthor)
                .thenExecute(f::modAuthorCannotBeHit)
                // ---- The figures ----
                .thenExecute(() -> f.teleport(f.b, f.statueFeet(FRIEND).add(0, 0, 2)))
                // B's packets were cleared at the mod author's, who may stand close enough that the friend's details already show:
                // read what B's client holds rather than what came since.
                .thenWaitUntil(() -> f.await(f.restatedLines(f.b, FRIEND).size() == 2, "Close by, the friend's plaque shows its detail line"))
                .thenExecute(f::checkFigures)
                .thenExecute(() -> f.teleport(f.b, f.around(FRIEND, 30)))
                .thenWaitUntil(() -> f.await(Math.abs(f.headYaw(f.b, FRIEND) - 30) < 2, "B at 30 degrees: the friend turns its head to B"))
                .thenExecute(() -> {
                    test.assertTrue(Math.abs(f.bodyYaw(f.b, FRIEND)) < 1e-3, "Its body stays where its stand faces");
                    f.teleport(f.b, f.around(FRIEND, 90));
                })
                .thenWaitUntil(() -> f.await(Math.abs(f.headYaw(f.b, FRIEND)) < 1, "B at 90 degrees: the head turns back to the front"))
                .thenExecute(() -> f.teleport(f.b, f.around(NOBODY, 30)))
                .thenIdle(10)
                .thenExecute(() -> test.assertTrue(Math.abs(f.headYaw(f.b, NOBODY)) < 1e-3 && Math.abs(f.bodyYaw(f.b, NOBODY)) < 1e-3,
                        "A figure that does not turn stays as it stands"))
                .thenExecute(f::clickFigures);
        f.strikeUntilTotem(sequence);
        sequence
                // ---- The half-hourly lookup, shortened: FriendX's skin turns up ----
                .thenExecute(() -> f.friendFound = true)
                .thenWaitUntil(() -> f.await(f.skin(f.b, FRIEND).map(FRIEND_SKIN.value()::equals).orElse(false),
                        "A later lookup puts FriendX's new skin on"))
                // ---- The introduction ----
                .thenExecute(f::clickStatue)
                .thenExecute(f::leftClickStatue)
                // ---- A close by: greeted, then everyone's statue turns to A and the runes run to A ----
                .thenExecute(f::standBeside)
                .thenIdle(20)
                .thenExecute(f::checkGreeting)
                .thenWaitUntil(() -> f.await(f.headYaw(f.b, 0) < -20 && Math.abs(f.bodyYaw(f.b, 0) - f.headYaw(f.b, 0)) < 2,
                        "A is close: B's statue of A turns head and body to A, not to B"))
                .thenExecute(() -> test.assertTrue(f.runeTo(f.b, f.chest(f.a.player)), "B sees runes run to A's chest"))
                // ---- A sneaks and swings: the statue copies A ----
                .thenExecute(() -> { f.b.client.clearPackets(); f.a.player.setShiftKeyDown(true); })
                .thenWaitUntil(() -> f.await(f.pose(f.b, 0).equals(Optional.of(Pose.CROUCHING)), "A sneaks: the statue crouches"))
                .thenExecute(() -> f.a.player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false))
                .thenWaitUntil(() -> f.await(f.waves(f.b, 0) == 1, "A swings: the statue waves its book"))
                .thenExecute(() -> f.a.player.setShiftKeyDown(false))
                .thenWaitUntil(() -> f.await(f.pose(f.b, 0).equals(Optional.of(Pose.STANDING)), "A stands up: so does the statue"))
                // ---- A walks off: the statue turns to B and copies A no more; the runes swirl into the books ----
                .thenExecute(() -> f.teleport(f.a, f.away()))
                .thenIdle(5)
                .thenExecute(() -> { f.b.client.clearPackets(); f.a.player.setShiftKeyDown(true); f.a.player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false); })
                .thenIdle(20)
                .thenWaitUntil(() -> f.await(f.headYaw(f.b, 0) > 20 && Math.abs(f.bodyYaw(f.b, 0) - f.headYaw(f.b, 0)) < 2,
                        "A walked off: B's statue turns head and body to B"))
                .thenExecute(() -> {
                    test.assertTrue(f.pose(f.b, 0).isEmpty() && f.waves(f.b, 0) == 0, "Further off, A's sneaking and swinging are not copied");
                    f.a.player.setShiftKeyDown(false);
                    int author = f.runesTo(f.b, f.book(0)), coauthor = f.runesTo(f.b, f.book(2));
                    test.assertTrue(author >= 15, "Runes swirl into the author's book, more than one a tick: " + author);
                    test.assertTrue(coauthor > 0 && coauthor < author, "Fewer into a co-author's: " + coauthor + " against " + author);
                    test.assertTrue(f.runesStartRound(f.b), "Every rune starts one and a half to two and a half blocks round its statue");
                    // B's packets were cleared to watch the runes, and the plaque was not sent again: read what its client holds.
                    test.assertValueEqual(f.restatedLines(f.b, 0), List.of("小叶", "本地图作者", "当前在线"), "Further off but still online");
                })
                // ---- The replay ----
                .thenExecute(f::checkRestatement)
                // ---- A comes back within a minute: no second greeting ----
                .thenExecute(f::standBeside)
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(f.runeTo(f.b, f.chest(f.a.player)), "Runes run to A again");
                    test.assertTrue(f.greetingSounds(f.b) == 0, "Greeted once a minute at most");
                })
                // ---- A leaves: 当前在线 goes ----
                .thenExecute(() -> f.a.disconnect())
                .thenWaitUntil(() -> f.await(f.lines(f.b, 0).equals(List.of("小叶", "本地图作者")), "A left: the plaque no longer says A is online"))
                .thenExecute(() -> test.assertTrue(Math.abs(PlaquePackets.lift(f.b.client, f.plaqueOf(f.b, 0)) - PlaqueLayout.lift(2, 1, true)) < 1e-6,
                        "Two lines kept for details: the name stays where it was"))
                // ---- Rolling back to the built-in camp ----
                .thenExecute(() -> {
                    f.before = LobbyWorld.open(f.server).installation().orElseThrow().seq();
                    var rollback = LobbyAdmin.rollback(f.server, null);
                    test.assertTrue(rollback.accepted(), rollback.message());
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.progress(f.server).isEmpty()
                        && LobbyWorld.open(f.server).installation().orElseThrow().seq() != f.before, "Rolled back to the built-in camp"))
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertValueEqual(f.booths().occupants().stream().map(PersonBooths.Occupant::function).toList(), List.of(LobbyFunction.MOD_AUTHOR_SLOT),
                            "The built-in camp has only the mod author's stand");
                    test.assertValueEqual(f.booths().view(f.b.player).size(), 1, "B is shown only the mod author's statue");
                    f.b.disconnect();
                    try { Files.deleteIfExists(f.pack); } catch (IOException ignored) {}
                    System.out.println("CREDIT_BOOTHS_PASS: order, plaques, held books, skins, mod author, figures, head turning, poses, pages, hits, totem, refresh, introduction, greeting, turning, mirroring, runes, replay, presence, rollback");
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Peer a, b;
        final UUID coauthorId = UUID.nameUUIDFromBytes("credit-test:阿明".getBytes(StandardCharsets.UTF_8));
        final UUID friendId = UUID.nameUUIDFromBytes("credit-test:FriendX".getBytes(StandardCharsets.UTF_8));
        /** Whether the stand-in lookup has learnt FriendX's skin yet; read on the lookups' thread. */
        volatile boolean friendFound;
        String lastStage;
        int stageStarted;
        xyz.nucleoid.fantasy.RuntimeLevelHandle scratch;
        ChunkWarmup scratchChunks;
        PackContents base;
        Path pack;
        int before;
        /** The author stands, the raised one first, the co-author stands as placed, and the one mod author stand. */
        final List<Point> authorStands = new ArrayList<>(), coauthorStands = new ArrayList<>(), modAuthorStands = new ArrayList<>(),
                figureStands = new ArrayList<>();

        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("CreditA"); b = new Peer("CreditB");
        }

        PersonBooths booths() { return LobbyInteractions.get(server).orElseThrow().persons(); }

        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Credit booth stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 6000) throw new IllegalStateException("Credit booth stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + LobbyAdmin.progress(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }

        /** The stand-in lookup by name, the only way an offline server asks: never Mojang. */
        Optional<ProfileLookup.Found> lookUp(String account) {
            return switch (account) {
                case "3Leaves" -> Optional.of(new ProfileLookup.Found(MOD_AUTHOR_ID, MOD_AUTHOR_SKIN));
                case "AMing2024" -> Optional.of(new ProfileLookup.Found(coauthorId, FRESH));
                case "FriendX" -> friendFound ? Optional.of(new ProfileLookup.Found(friendId, FRIEND_SKIN)) : Optional.empty();
                default -> Optional.empty();
            };
        }

        PackCredits credits() {
            return new PackCredits(List.of(new Credit("小叶", a.profile.name(), a.profile.id(), null), Credit.named("Ghost"), Credit.named("Third")),
                    List.of(new Credit("阿明", "AMing2024", coauthorId, RECORDED), Credit.named("Bob")));
        }

        // ---- The test pack ---------------------------------------------------------------------------------------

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
         * The built-in camp plus two author stands (the first raised on a stone block, its author in an iron chestplate
         * and, ignored, a stick), three co-author stands, a mod author stand and two figure stands, all facing south:
         * FriendX turning its head alone, in a diamond helmet holding a stick, with a page; and nobody, lying down in
         * what a stranger's pack might dress it in: a chestplate trimmed with an inline material whose description hides a
         * click event, leggings trimmed from the registry, and a helmet whose {@code custom_model_data} string is longer
         * than the network's 32767 characters (the item codec stores it; writing it to a client fails).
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
            var away = new Point(central.x() + 12, central.y(), central.z(), 0);
            var taken = new ArrayList<Cell>();
            for (int i = 0; i < 8; i++) taken.add(FallbackSites.find(plan, away, taken, ground).orElseThrow(() -> new AssertionError("No room for the stands")));
            var raised = taken.getFirst();
            level.setBlock(new BlockPos(raised.x(), raised.y(), raised.z()), Blocks.STONE.defaultBlockState(), 3);
            authorStands.add(new Point(raised.x() + .5, raised.y() + 1, raised.z() + .5, 0));
            authorStands.add(new Point(taken.get(1).x() + .5, taken.get(1).y(), taken.get(1).z() + .5, 0));
            for (int i = 2; i < 5; i++) coauthorStands.add(new Point(taken.get(i).x() + .5, taken.get(i).y(), taken.get(i).z() + .5, 0));
            modAuthorStands.add(new Point(taken.get(5).x() + .5, taken.get(5).y(), taken.get(5).z() + .5, 0));
            for (int i = 6; i < 8; i++) figureStands.add(new Point(taken.get(i).x() + .5, taken.get(i).y(), taken.get(i).z() + .5, 0));
            var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
            points.putAll(plan.points());
            points.put(LobbyFunction.AUTHOR_SLOT, List.copyOf(authorStands));
            points.put(LobbyFunction.COAUTHOR_SLOT, List.copyOf(coauthorStands));
            points.put(LobbyFunction.MOD_AUTHOR_SLOT, List.copyOf(modAuthorStands));
            points.put(LobbyFunction.FIGURE_SLOT, List.copyOf(figureStands));
            var registries = server.registryAccess();
            String helmet = ItemLooks.encode(new ItemStack(Items.DIAMOND_HELMET), registries), stick = ItemLooks.encode(new ItemStack(Items.STICK), registries),
                    chestplate = ItemLooks.encode(new ItemStack(Items.IRON_CHESTPLATE), registries);
            var coast = registries.lookupOrThrow(net.minecraft.core.registries.Registries.TRIM_PATTERN)
                    .getOrThrow(net.minecraft.world.item.equipment.trim.TrimPatterns.COAST);
            var inline = new ItemStack(Items.IRON_CHESTPLATE);
            inline.set(DataComponents.TRIM, new net.minecraft.world.item.equipment.trim.ArmorTrim(net.minecraft.core.Holder.direct(
                    new net.minecraft.world.item.equipment.trim.TrimMaterial(net.minecraft.resources.Identifier.withDefaultNamespace("iron"),
                            Component.literal("铁").withStyle(style -> style.withClickEvent(new ClickEvent.RunCommand("say smuggled"))))), coast));
            var trimmed = new ItemStack(Items.IRON_LEGGINGS);
            trimmed.set(DataComponents.TRIM, new net.minecraft.world.item.equipment.trim.ArmorTrim(registries.lookupOrThrow(
                    net.minecraft.core.registries.Registries.TRIM_MATERIAL).getOrThrow(net.minecraft.world.item.equipment.trim.TrimMaterials.IRON), coast));
            var unsendable = new ItemStack(Items.IRON_HELMET);
            unsendable.set(DataComponents.CUSTOM_MODEL_DATA, new net.minecraft.world.item.component.CustomModelData(List.of(), List.of(),
                    List.of("x".repeat(32768)), List.of()));
            var styles = Map.of(
                    authorStands.getFirst(), StandStyle.DEFAULT.withSlot(StandStyle.CHEST, chestplate).withSlot(StandStyle.MAIN_HAND, stick),
                    figureStands.get(0), StandStyle.DEFAULT.withLook(StandLook.HEAD).withSlot(StandStyle.HEAD, helmet).withSlot(StandStyle.MAIN_HAND, stick),
                    figureStands.get(1), StandStyle.DEFAULT.withLook(StandLook.STILL).withPose(StandPose.SLEEPING)
                            .withSlot(StandStyle.CHEST, ItemLooks.encode(inline, registries)).withSlot(StandStyle.LEGS, ItemLooks.encode(trimmed, registries))
                            .withSlot(StandStyle.HEAD, ItemLooks.encode(unsendable, registries)));
            var friend = new Figure(figureStands.get(0), new Credit("小叶的朋友", "FriendX", null, null, new PersonPage(FRIEND_PAGE,
                    List.of(PageButton.url("B 站", "https://space.bilibili.com/1"), PageButton.copy("复制群号", "123456")))), "服主");
            var changed = new LobbyPlan(bounds, plan.triggers(), plan.models(), points, plan.zones(), plan.altarLights(), plan.texts(), plan.seats(),
                    plan.archiveRanks(), styles, List.of(friend));
            var m = base.manifest();
            var manifest = new PackManifest(m.format(), "credit-test", PACK_NAME, credits(), 1, m.created(), m.modVersion(),
                    PackTiles.currentDataVersion(), bounds, m.look().withDescription(DESCRIPTION));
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

        // ---- What the peers see ----------------------------------------------------------------------------------

        /** Where every stand is close, for the plaques' details. */
        Vec3 front() {
            var all = new ArrayList<>(authorStands); all.addAll(coauthorStands);
            return new Vec3(all.stream().mapToDouble(Point::x).average().orElseThrow(), coauthorStands.getFirst().y(),
                    all.stream().mapToDouble(Point::z).average().orElseThrow() + 2);
        }

        /** Twelve blocks north of A's statue: in camp, but out of its reach. */
        Vec3 away() { return statueFeet(0).add(0, 0, -12); }

        /** The filled stands in the booths' order: the authors' first, then the co-authors', the mod author's and the figures'. */
        List<Point> filled() {
            var out = new ArrayList<>(CreditStands.filled(LobbyFunction.AUTHOR_SLOT, authorStands, credits()));
            out.addAll(CreditStands.filled(LobbyFunction.COAUTHOR_SLOT, coauthorStands, credits()));
            out.addAll(modAuthorStands);
            out.addAll(figureStands);
            return out;
        }

        Vec3 statueFeet(int index) { return LobbyWorld.position(filled().get(index)); }

        boolean caughtUp() { return booths().caughtUp(a.player) && booths().caughtUp(b.player); }

        int statue(Peer peer, int index) { return booths().view(peer.player).get(index); }

        int plaqueOf(Peer peer, int index) { return booths().plaque(peer.player, statue(peer, index)).orElseThrow(); }

        List<String> lines(Peer peer, int index) {
            var ids = booths().view(peer.player);
            if (ids.size() <= index) return List.of();
            var plaque = booths().plaque(peer.player, ids.get(index));
            return plaque.isPresent() ? PlaquePackets.lines(peer.client, plaque.getAsInt()) : List.of();
        }

        /** The lines of plaque {@code index} as this peer's client holds them, read from what a replay would restate. */
        List<String> restatedLines(Peer peer, int index) {
            int id = plaqueOf(peer, index);
            return booths().restatement(peer.player).stream().filter(p -> p instanceof ClientboundSetEntityDataPacket d && d.id() == id)
                    .flatMap(p -> ((ClientboundSetEntityDataPacket) p).packedItems().stream()).map(SynchedEntityData.DataValue::value)
                    .filter(v -> v instanceof Component).map(v -> List.of(((Component) v).getString().split("\n", -1))).findFirst().orElse(List.of());
        }

        /** The text plaque {@code index} shows on this peer's client, read from what a replay would restate. */
        Component restatedPlaqueText(Peer peer, int index) {
            int id = plaqueOf(peer, index);
            return booths().restatement(peer.player).stream().filter(p -> p instanceof ClientboundSetEntityDataPacket d && d.id() == id)
                    .flatMap(p -> ((ClientboundSetEntityDataPacket) p).packedItems().stream()).map(SynchedEntityData.DataValue::value)
                    .filter(v -> v instanceof Component).map(Component.class::cast).findFirst().orElseThrow();
        }

        /** The last text plaque {@code index} was sent, one sibling a line with the line breaks between. */
        Component plaqueText(Peer peer, int index) {
            int id = plaqueOf(peer, index);
            return peer.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                    .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value)
                    .filter(v -> v instanceof Component).map(Component.class::cast).reduce((x, y) -> y).orElseThrow();
        }

        Optional<TextColor> colour(Component text, String line) {
            return text.getSiblings().stream().filter(s -> s.getString().equals(line)).findFirst().map(s -> s.getStyle().getColor());
        }

        ClientboundAddEntityPacket spawn(Peer peer, int index) {
            int id = statue(peer, index);
            return peer.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == id).reduce((x, y) -> y)
                    .orElseThrow(() -> new AssertionError("No spawn packet for statue " + index));
        }

        /** The values statue {@code index} holds on this peer's client, read from what a replay would restate. */
        List<Object> restatedData(Peer peer, int index) {
            int id = statue(peer, index);
            return booths().restatement(peer.player).stream().filter(p -> p instanceof ClientboundSetEntityDataPacket d && d.id() == id)
                    .flatMap(p -> ((ClientboundSetEntityDataPacket) p).packedItems().stream()).<Object>map(SynchedEntityData.DataValue::value).toList();
        }

        Optional<ResolvableProfile> profile(Peer peer, int index) {
            return restatedData(peer, index).stream().filter(v -> v instanceof ResolvableProfile).map(ResolvableProfile.class::cast).findFirst();
        }

        /** The name statue {@code index}'s client resolves for itself; empty when it was sent a resolved profile. */
        Optional<String> byName(Peer peer, int index) {
            if (booths().view(peer.player).size() <= index) return Optional.empty();
            return profile(peer, index).filter(p -> p instanceof ResolvableProfile.Dynamic).flatMap(ResolvableProfile::name);
        }

        /** The pose statue {@code index} holds on this peer's client; empty for standing, which is never sent. */
        Optional<Pose> restatedPose(Peer peer, int index) {
            return restatedData(peer, index).stream().filter(v -> v instanceof Pose).map(Pose.class::cast).findFirst();
        }

        /** Three blocks out from statue {@code index}, {@code degrees} round from straight ahead (every stand faces south). */
        Vec3 around(int index, float degrees) {
            double r = Math.toRadians(degrees);
            return statueFeet(index).add(-Math.sin(r) * 3, 0, Math.cos(r) * 3);
        }

        /** The skin statue {@code index} wears on this peer's client; empty without one or before it was sent. */
        Optional<String> skin(Peer peer, int index) {
            if (booths().view(peer.player).size() <= index) return Optional.empty();
            return profile(peer, index).flatMap(p -> p.partialProfile().properties().get("textures").stream().findFirst()).map(t -> t.value());
        }

        /** What statue {@code index} wears on this peer's client, read from what a replay would restate. */
        Map<EquipmentSlot, ItemStack> worn(Peer peer, int index) {
            int id = statue(peer, index);
            var worn = new HashMap<EquipmentSlot, ItemStack>();
            booths().restatement(peer.player).stream().filter(p -> p instanceof ClientboundSetEquipmentPacket e && e.getEntity() == id)
                    .forEach(p -> ((ClientboundSetEquipmentPacket) p).getSlots().forEach(pair -> worn.put(pair.getFirst(), pair.getSecond())));
            return worn;
        }

        void checkStands() {
            var occupants = booths().occupants();
            test.assertValueEqual(occupants.stream().map(o -> o.credit().name()).toList(), List.of("小叶", "Ghost", "阿明", "Bob", "3Leaves", "小叶的朋友", ""),
                    "Authors, co-authors in order, the mod's author, then the figures; the third author has no stand");
            test.assertValueEqual(occupants.getFirst().point(), authorStands.getFirst(), "The raised author stand is filled first");
            test.assertValueEqual(occupants.stream().map(PersonBooths.Occupant::point).toList(), filled(), "Each on its stand in fill order");
            var empty = coauthorStands.stream().filter(p -> !filled().contains(p)).toList();
            test.assertValueEqual(empty.size(), 1, "One co-author stand is left over");
            test.assertTrue(occupants.getFirst().online() && occupants.stream().skip(1).noneMatch(PersonBooths.Occupant::online), "Only A is online");
            for (var peer : List.of(a, b)) {
                test.assertValueEqual(booths().view(peer.player).size(), STATUES, "Seven statues for " + peer.profile.name());
                for (int i = 0; i < STATUES; i++) {
                    var spawn = spawn(peer, i);
                    test.assertValueEqual(spawn.getType(), EntityTypes.MANNEQUIN, "A statue is a mannequin");
                    test.assertTrue(new Vec3(spawn.getX(), spawn.getY(), spawn.getZ()).distanceToSqr(statueFeet(i)) < 1e-6, "Statue " + i + " on its stand");
                    test.assertTrue(peer.player.level().getEntity(spawn.getId()) == null, "Statues are packets only");
                }
                var spare = LobbyWorld.position(empty.getFirst());
                test.assertTrue(peer.client.packets(ClientboundAddEntityPacket.class).stream()
                        .noneMatch(p -> new Vec3(p.getX(), p.getY(), p.getZ()).distanceToSqr(spare) < 1e-6), "Nothing on the empty stand");
            }
            test.assertTrue(booths().view(a.player).stream().noneMatch(booths().view(b.player)::contains), "Each connection owns its own statue IDs");
        }

        void checkPlaques() {
            test.assertValueEqual(lines(b, 0), List.of("小叶", "本地图作者", "当前在线"), "A's plaque says A is online");
            test.assertValueEqual(lines(b, 1), List.of("Ghost", "本地图作者"), "An author not in camp");
            test.assertValueEqual(lines(b, 2), List.of("阿明", "本地图共同作者"), "A co-author");
            var author = plaqueText(b, 0);
            test.assertValueEqual(colour(author, "小叶"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.LIGHT_PURPLE)), "An author's name is light purple");
            test.assertValueEqual(colour(author, "当前在线"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.GREEN)), "当前在线 is green");
            test.assertValueEqual(colour(plaqueText(b, 2), "阿明"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.AQUA)), "A co-author's name is aqua");
            var spawn = b.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == plaqueOf(b, 1)).reduce((x, y) -> y).orElseThrow();
            test.assertValueEqual(spawn.getType(), EntityTypes.TEXT_DISPLAY, "A plaque is a text display");
            test.assertTrue(Math.abs(PlaquePackets.lift(b.client, plaqueOf(b, 1)) - PlaqueLayout.lift(2, 1, true)) < 1e-6,
                    "Two lines kept for details on every plaque");
        }

        void checkHeld() {
            for (var peer : List.of(a, b)) {
                var author = worn(peer, 0);
                test.assertValueEqual(author.keySet(), Set.of(EquipmentSlot.MAINHAND, EquipmentSlot.CHEST),
                        "An author holds their book and wears what their style gives them, the style's main hand left out: " + author);
                test.assertTrue(author.get(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE), "The style's chestplate");
                var book = author.get(EquipmentSlot.MAINHAND);
                test.assertTrue(book.is(Items.WRITTEN_BOOK), "An author holds a written book");
                var content = book.get(DataComponents.WRITTEN_BOOK_CONTENT);
                test.assertValueEqual(content.title().raw(), PACK_NAME.substring(0, 32), "Titled with the lobby's name, cut to vanilla's 32");
                test.assertValueEqual(content.author(), "小叶", "Signed with the author's name");
                test.assertTrue(content.pages().isEmpty(), "No pages");
                var coauthor = worn(peer, 2);
                test.assertValueEqual(coauthor.keySet(), Set.of(EquipmentSlot.MAINHAND), "A co-author holds one thing");
                test.assertTrue(coauthor.get(EquipmentSlot.MAINHAND).is(Items.WRITABLE_BOOK), "A co-author holds a book and quill");
                test.assertValueEqual(coauthor.get(EquipmentSlot.MAINHAND).get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE), Boolean.TRUE,
                        "The book and quill shimmers like the written book");
            }
        }

        /**
         * Nobody on an offline server logs in with a skin, so A and Ghost, whom the lookup did not find, are left to their
         * clients by name; the co-author wears the skin found, under their own UUID.
         */
        void checkSkins() {
            test.assertValueEqual(byName(b, 1), Optional.of("Ghost"), "Nobody found: the client resolves the name");
            test.assertValueEqual(byName(b, 0), Optional.of(a.profile.name()), "A logged in without a skin: the client resolves A's name");
            test.assertValueEqual(profile(b, 2).orElseThrow().partialProfile().id(), coauthorId, "The co-author's own UUID");
        }

        /**
         * The mod's author, looked at by B from just in front: the plaque in gold, a written book titled with the mod's
         * name, known by the UUID the lookup found though not online; a right click opens the mod's introduction.
         */
        void checkModAuthor() {
            test.assertValueEqual(lines(b, MOD_AUTHOR), List.of("3Leaves", "怪猎速通模组作者"), "The mod author's plaque");
            test.assertValueEqual(colour(plaqueText(b, MOD_AUTHOR), "3Leaves"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.GOLD)),
                    "The mod author's name is gold");
            var held = worn(b, MOD_AUTHOR);
            test.assertValueEqual(held.keySet(), Set.of(EquipmentSlot.MAINHAND), "The mod's author holds one thing");
            var book = held.get(EquipmentSlot.MAINHAND);
            test.assertTrue(book.is(Items.WRITTEN_BOOK), "The mod's author holds a written book");
            var content = book.get(DataComponents.WRITTEN_BOOK_CONTENT);
            test.assertValueEqual(content.title().raw(), "怪猎速通", "Titled with the mod's name");
            test.assertValueEqual(content.author(), "3Leaves", "Signed by the mod's author");
            test.assertTrue(!booths().occupants().get(MOD_AUTHOR).online(), "Not online");
            int id = statue(b, MOD_AUTHOR);
            int shown = b.client.packets(ClientboundShowDialogPacket.class).size();
            b.player.connection.handleInteract(new ServerboundInteractPacket(id, InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false));
            var dialogs = b.client.packets(ClientboundShowDialogPacket.class);
            test.assertValueEqual(dialogs.size(), shown + 1, "One dialog opens");
            if (!(dialogs.getLast().dialog().value() instanceof MultiActionDialog page)) throw new AssertionError("A page with buttons: " + dialogs.getLast());
            test.assertValueEqual(page.common().title().getString(), "怪猎速通", "Titled with the mod's name");
            var text = body(page.common().body());
            for (var line : List.of("版本 v", "模组作者：3Leaves", "\n\n感谢游玩，喜欢的话可以关注一下作者 B 站，或者给 Github 项目点个 Star 嘞"))
                test.assertTrue(text.contains(line), "The mod's introduction says " + line + ": " + text);
            test.assertTrue(!text.contains(PACK_NAME), "Nothing of the lobby: " + text);
            test.assertValueEqual(page.actions().stream().map(this::describe).toList(), List.of(
                    "个人网站|oksanye.com|url:https://oksanye.com",
                    "B 站主页|space.bilibili.com|url:https://space.bilibili.com/515054976",
                    "GitHub|github.com|url:https://github.com/LeifWebber/rush-or-rot"), "The mod author's three links");
            test.assertValueEqual(page.exitAction().map(button -> button.button().label().getString()), Optional.of("关闭"), "Closed last");
        }

        String body(List<? extends net.minecraft.server.dialog.body.DialogBody> body) {
            return body.stream().filter(part -> part instanceof PlainMessage).map(part -> ((PlainMessage) part).contents().getString()).reduce("", String::concat);
        }

        /** A page button as its label, tooltip and what it does on the client. */
        String describe(ActionButton button) {
            var data = button.button();
            var click = button.action().filter(a -> a instanceof StaticAction).map(a -> ((StaticAction) a).value()).orElseThrow();
            var does = switch (click) {
                case ClickEvent.OpenUrl url -> "url:" + url.uri();
                case ClickEvent.CopyToClipboard copy -> "copy:" + copy.value();
                default -> "other:" + click;
            };
            return data.label().getString() + "|" + data.tooltip().map(Component::getString).orElse("") + "|" + does;
        }

        /** Readies {@code player} for a fully charged blow on the ground, neither falling nor sprinting. */
        void charge(ServerPlayer player) {
            try {
                var ticker = net.minecraft.world.entity.LivingEntity.class.getDeclaredField("attackStrengthTicker");
                ticker.setAccessible(true);
                ticker.setInt(player, 1000);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            player.setOnGround(true); player.resetFallDistance(); player.setSprinting(false);
        }

        int chargeTicker(ServerPlayer player) {
            try {
                var ticker = net.minecraft.world.entity.LivingEntity.class.getDeclaredField("attackStrengthTicker");
                ticker.setAccessible(true);
                return ticker.getInt(player);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        void strike(int index) {
            charge(b.player);
            b.player.connection.handleAttack(new ServerboundAttackPacket(statue(b, index)));
        }

        boolean actionBar(Peer peer, String text) {
            return peer.client.packets(net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket.class).stream()
                    .anyMatch(packet -> packet.text().getString().contains(text));
        }

        long damageEvents(Peer peer, int index) {
            int id = statue(peer, index);
            return peer.client.packets(ClientboundDamageEventPacket.class).stream().filter(p -> p.entityId() == id).count();
        }

        long sounds(Peer peer, net.minecraft.sounds.SoundEvent sound) {
            return peer.client.packets(ClientboundSoundPacket.class).stream().filter(p -> p.getSound().value() == sound).count();
        }

        long totems(Peer peer, int index) {
            int id = statue(peer, index);
            return peer.client.packets(ClientboundEntityEventPacket.class).stream().filter(p -> p.getEventId() == 35 && entityOf(p) == id).count();
        }

        static int entityOf(ClientboundEntityEventPacket packet) {
            try {
                var field = ClientboundEntityEventPacket.class.getDeclaredField("entityId");
                field.setAccessible(true);
                return field.getInt(packet);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        /** B, just in front of the mod author's statue, hits it: the click is swallowed and nothing happens. */
        void modAuthorCannotBeHit() {
            b.client.clearPackets();
            strike(MOD_AUTHOR);
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(b.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "The mod author's stand swallows the left click");
            test.assertValueEqual(damageEvents(b, MOD_AUTHOR), 0L, "The mod's author cannot be hit");
            test.assertValueEqual(sounds(b, SoundEvents.PLAYER_HURT), 0L, "Nothing is heard");
            test.assertValueEqual(chargeTicker(b.player), 1000, "Nor is the charge spent");
        }

        /**
         * Close by, the friend's plaque: the title white and the detail line gray; nobody has no plaque. What they wear,
         * the pose, and nobody's default skin.
         */
        void checkFigures() {
            test.assertValueEqual(restatedLines(b, FRIEND), List.of("小叶的朋友", "服主"), "The friend's plaque");
            var text = restatedPlaqueText(b, FRIEND);
            test.assertValueEqual(colour(text, "小叶的朋友"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.WHITE)), "The title is white");
            test.assertValueEqual(colour(text, "服主"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.GRAY)), "The detail line is gray");
            test.assertTrue(booths().plaque(b.player, statue(b, NOBODY)).isEmpty(), "Nobody has no plaque");
            test.assertValueEqual(booths().occupants().get(NOBODY).credit(), Figure.NOBODY, "Nobody stands for nobody");
            var friend = worn(b, FRIEND);
            test.assertValueEqual(friend.keySet(), Set.of(EquipmentSlot.HEAD, EquipmentSlot.MAINHAND), "The friend wears its style: " + friend);
            test.assertTrue(friend.get(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET) && friend.get(EquipmentSlot.MAINHAND).is(Items.STICK), "A helmet and a stick");
            checkStrangersGear();
            test.assertValueEqual(restatedPose(b, NOBODY), Optional.of(Pose.SLEEPING), "Nobody lies down");
            test.assertValueEqual(restatedPose(b, FRIEND), Optional.empty(), "The friend stands");
            var nobody = profile(b, NOBODY).orElseThrow();
            test.assertTrue(!(nobody instanceof ResolvableProfile.Dynamic) && nobody.partialProfile().properties().get("textures").isEmpty(),
                    "Nobody: the default skin");
        }

        /**
         * What nobody was dressed in, as it reaches B: the helmet no client could be sent is left off, the chestplate
         * loses its inline trim, the leggings keep theirs; the equipment packet writes with vanilla's own codec, and B
         * is still connected.
         */
        void checkStrangersGear() {
            var nobody = worn(b, NOBODY);
            test.assertValueEqual(nobody.keySet(), Set.of(EquipmentSlot.CHEST, EquipmentSlot.LEGS), "The unsendable helmet is left off: " + nobody);
            test.assertTrue(nobody.get(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE) && !nobody.get(EquipmentSlot.CHEST).has(DataComponents.TRIM),
                    "The chestplate is worn without its inline trim");
            var trim = nobody.get(EquipmentSlot.LEGS).get(DataComponents.TRIM);
            test.assertTrue(trim != null && trim.material().is(net.minecraft.world.item.equipment.trim.TrimMaterials.IRON),
                    "The leggings keep the registry's trim");
            int id = statue(b, NOBODY);
            var sent = booths().restatement(b.player).stream().filter(p -> p instanceof ClientboundSetEquipmentPacket e && e.getEntity() == id).toList();
            test.assertTrue(!sent.isEmpty(), "B was sent what nobody wears");
            for (var packet : sent) {
                var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), server.registryAccess());
                try {
                    ClientboundSetEquipmentPacket.STREAM_CODEC.encode(buffer, (ClientboundSetEquipmentPacket) packet);
                } catch (RuntimeException unsendable) {
                    throw new AssertionError("Nobody's equipment packet cannot be written to a client", unsendable);
                } finally {
                    buffer.release();
                }
            }
            test.assertTrue(!b.player.hasDisconnected() && server.getPlayerList().getPlayer(b.profile.id()) == b.player, "B is still connected");
        }

        /** Right-clicking nobody opens nothing; right-clicking the friend opens their page. */
        void clickFigures() {
            int shown = b.client.packets(ClientboundShowDialogPacket.class).size();
            b.player.connection.handleInteract(new ServerboundInteractPacket(statue(b, NOBODY), InteractionHand.MAIN_HAND, new Vec3(0, .3, 0), false));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(b.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "Nobody's stand takes the right click");
            test.assertValueEqual(b.client.packets(ClientboundShowDialogPacket.class).size(), shown, "Nobody has no page");
            teleport(b, statueFeet(FRIEND).add(0, 0, 2));
            b.player.connection.handleInteract(new ServerboundInteractPacket(statue(b, FRIEND), InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false));
            var dialogs = b.client.packets(ClientboundShowDialogPacket.class);
            test.assertValueEqual(dialogs.size(), shown + 1, "The friend's page opens");
            if (!(dialogs.getLast().dialog().value() instanceof MultiActionDialog page)) throw new AssertionError("A page with buttons: " + dialogs.getLast());
            test.assertValueEqual(page.common().title().getString(), "小叶的朋友", "Titled with the nickname");
            test.assertValueEqual(body(page.common().body()), FRIEND_PAGE, "Its text, nothing before it");
            test.assertValueEqual(page.actions().stream().map(this::describe).toList(),
                    List.of("B 站|space.bilibili.com|url:https://space.bilibili.com/1", "复制群号|复制：123456|copy:123456"), "Its buttons");
            test.assertValueEqual(page.exitAction().map(button -> button.button().label().getString()), Optional.of("关闭"), "Closed last");
        }

        /**
         * B hits the friend from just in front: everyone near sees the damage event and hears the hurt; a blow within ten
         * ticks does nothing; twenty fully charged empty-handed blows (one point each) play the totem on the twentieth.
         */
        void strikeUntilTotem(GameTestSequence sequence) {
            sequence.thenExecute(() -> {
                        teleport(b, statueFeet(FRIEND).add(0, 0, 2));
                        b.client.clearPackets();
                        strike(FRIEND);
                        test.assertValueEqual(chargeTicker(b.player), 0, "The blow spends the charge");
                        strike(FRIEND);
                    })
                    .thenWaitUntil(() -> await(damageEvents(b, FRIEND) >= 1, "The first blow reaches B"))
                    .thenExecute(() -> {
                        test.assertValueEqual(damageEvents(b, FRIEND), 1L, "A blow within ten ticks of the last does nothing");
                        var hurt = b.client.packets(ClientboundSoundPacket.class).stream().filter(p -> p.getSound().value() == SoundEvents.PLAYER_HURT).toList();
                        test.assertValueEqual(hurt.size(), 1, "The hurt is heard once");
                        test.assertTrue(new Vec3(hurt.getFirst().getX(), hurt.getFirst().getY(), hurt.getFirst().getZ()).distanceToSqr(statueFeet(FRIEND)) < 1e-6,
                                "At the statue");
                        test.assertValueEqual(sounds(b, SoundEvents.PLAYER_ATTACK_STRONG), 1L, "A full blow on the ground sounds strong");
                        test.assertValueEqual(totems(b, FRIEND), 0L, "No totem yet");
                    })
                    // An empty hand fully charged takes one point off.
                    .thenWaitUntil(() -> await(actionBar(b, "伤害 1"), "B reads what the blow took off"))
                    .thenExecute(() -> test.assertTrue(!actionBar(a, "伤害"), "Only the attacker is told"));
            for (int i = 1; i < 20; i++) sequence.thenIdle(BLOW_APART).thenExecute(() -> strike(FRIEND));
            sequence.thenWaitUntil(() -> await(totems(b, FRIEND) == 1, "The twentieth blow plays the totem"))
                    .thenExecute(() -> test.assertValueEqual(damageEvents(b, FRIEND), 20L, "Every blow but the one too soon was seen"));
        }


        /** B right-clicks A's statue from just in front of it: the introduction opens. */
        void clickStatue() {
            teleport(b, statueFeet(0).add(0, 0, 2));
            int id = statue(b, 0);
            int shown = b.client.packets(ClientboundShowDialogPacket.class).size();
            b.player.connection.handleInteract(new ServerboundInteractPacket(id, InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(b.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "The credit stand takes the right click");
            var dialogs = b.client.packets(ClientboundShowDialogPacket.class);
            test.assertValueEqual(dialogs.size(), shown + 1, "One dialog opens");
            if (!(dialogs.getLast().dialog().value() instanceof NoticeDialog notice)) throw new AssertionError("A notice: " + dialogs.getLast());
            test.assertValueEqual(notice.common().title().getString(), PACK_NAME, "Titled with the lobby's full name");
            var text = notice.common().body().stream().filter(body -> body instanceof PlainMessage).map(body -> ((PlainMessage) body).contents().getString())
                    .reduce("", String::concat);
            for (var line : List.of("版本 v1", "作者：小叶、Ghost、Third", "共同作者：阿明、Bob", DESCRIPTION))
                test.assertTrue(text.contains(line), "The introduction says " + line + ": " + text);
            test.assertValueEqual(notice.action().button().label().getString(), "关闭", "Only a close button");
            test.assertTrue(notice.action().action().isEmpty(), "Closing asks nothing of the server");
            // The off hand is not a click on the statue.
            b.player.connection.handleInteract(new ServerboundInteractPacket(id, InteractionHand.OFF_HAND, new Vec3(0, 1, 0), false));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(b.player).orElseThrow(), LobbyInteractions.Result.INPUT,
                    "Only the main hand counts");
            test.assertValueEqual(b.client.packets(ClientboundShowDialogPacket.class).size(), shown + 1, "No second dialog");
        }

        /** A left click on Ghost's statue, from where B stands: swallowed, and never a dialog. */
        void leftClickStatue() {
            int shown = b.client.packets(ClientboundShowDialogPacket.class).size();
            b.player.connection.handleAttack(new ServerboundAttackPacket(statue(b, 1)));
            test.assertValueEqual(LobbyInteractions.get(server).orElseThrow().lastResult(b.player).orElseThrow(), LobbyInteractions.Result.ACCEPTED,
                    "The credit stand swallows the left click");
            test.assertValueEqual(b.client.packets(ClientboundShowDialogPacket.class).size(), shown, "A left click opens nothing");
        }

        /** A stands front left of A's statue (it faces south), B front right: both within reach of its eyes. */
        void standBeside() {
            var feet = statueFeet(0);
            teleport(a, feet.add(2, 0, 3));
            teleport(b, feet.add(-2, 0, 3));
            b.client.clearPackets();
        }

        /** The head yaw of statue {@code index} on this peer's client, read from what a replay would restate. */
        float headYaw(Peer peer, int index) { return restatedSpawn(peer, index).getYHeadRot(); }

        /** The rotation of statue {@code index} on this peer's client: where its body faces once it has settled. */
        float bodyYaw(Peer peer, int index) { return restatedSpawn(peer, index).getYRot(); }

        ClientboundAddEntityPacket restatedSpawn(Peer peer, int index) {
            int id = statue(peer, index);
            return booths().restatement(peer.player).stream().filter(p -> p instanceof ClientboundAddEntityPacket s && s.getId() == id)
                    .map(ClientboundAddEntityPacket.class::cast).findFirst().orElseThrow();
        }

        /** The last pose statue {@code index} was sent since this peer's packets were last cleared. */
        Optional<Pose> pose(Peer peer, int index) {
            int id = statue(peer, index);
            return peer.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                    .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value)
                    .filter(v -> v instanceof Pose).map(Pose.class::cast).reduce((x, y) -> y);
        }

        /** The waves of the book statue {@code index} played since this peer's packets were last cleared. */
        long waves(Peer peer, int index) {
            int id = statue(peer, index);
            return peer.client.packets(ClientboundSwingAnimationPacket.class).stream().filter(p -> p.entityId() == id).count();
        }

        long greetingSounds(Peer peer) {
            return peer.client.packets(ClientboundSoundPacket.class).stream().filter(p -> p.getSound().value() == SoundEvents.ENCHANTMENT_TABLE_USE).count();
        }

        /** A coming close for the first time: one greeting, heard and seen by B. */
        void checkGreeting() {
            test.assertValueEqual(greetingSounds(b), 1L, "The enchanting table's sound, once");
            test.assertValueEqual(waves(b, 0), 1L, "The statue waves its book once");
            int gust = runesTo(b, chest(a.player));
            test.assertTrue(gust >= 25, "A gust of runes to A's chest: " + gust);
            test.assertValueEqual(waves(b, 1), 0L, "Another author's statue does not wave");
        }

        /** Where statue {@code index} holds its book: every stand faces south. */
        Vec3 book(int index) { return statueFeet(index).add(-.35, .65, .2); }

        Vec3 chest(ServerPlayer player) { return player.position().add(0, player.getBbHeight() * .7, 0); }

        List<ClientboundLevelParticlesPacket> runes(Peer peer) {
            return peer.client.packets(ClientboundLevelParticlesPacket.class).stream().filter(p -> p.particle().getType() == ParticleTypes.ENCHANT).toList();
        }

        /** Some rune B was sent ends at {@code end}: aimed 1.2 above it, as the rune dips that far by the end of its flight. */
        boolean runeTo(Peer peer, Vec3 end) { return runesTo(peer, end) > 0; }

        int runesTo(Peer peer, Vec3 end) {
            return (int) runes(peer).stream().filter(p -> p.count() == 0 && p.xMaxSpeed() == 1
                    && new Vec3(p.x(), p.y() - 1.2, p.z()).distanceToSqr(end) < 1e-4).count();
        }

        /** Every rune starts one and a half to two and a half blocks round some stand, horizontally. */
        boolean runesStartRound(Peer peer) {
            var runes = runes(peer);
            return !runes.isEmpty() && runes.stream().allMatch(p -> {
                var start = new Vec3(p.x() + p.xDist(), p.y() + p.yDist(), p.z() + p.zDist());
                return filled().stream().map(LobbyWorld::position).anyMatch(feet -> {
                    double flat = Math.hypot(start.x - feet.x, start.z - feet.z);
                    return flat >= 1.49 && flat <= 2.51;
                });
            });
        }

        /** What a replay snapshot adds for the credit stands: B's statues and plaques as B's client holds them. */
        void checkRestatement() {
            var packets = booths().restatement(b.player);
            var ids = new ArrayList<Integer>();
            for (int i = 0; i < STATUES; i++) {
                ids.add(statue(b, i));
                booths().plaque(b.player, statue(b, i)).ifPresent(ids::add);
            }
            for (int id : ids) {
                test.assertValueEqual(packets.stream().filter(p -> p instanceof ClientboundAddEntityPacket s && s.getId() == id).count(), 1L,
                        "Entity " + id + " is restated once");
                test.assertTrue(packets.stream().anyMatch(p -> p instanceof ClientboundSetEntityDataPacket d && d.id() == id), "Entity " + id + " has its data");
            }
            test.assertTrue(packets.stream().anyMatch(p -> p instanceof ClientboundSetEquipmentPacket e && e.getEntity() == statue(b, 0)), "The book is restated");
            test.assertTrue(packets.stream().noneMatch(p -> p instanceof ClientboundLevelParticlesPacket), "No runes in a snapshot");
            var part = ObserverView.restatements().stream().filter(r -> r.subject().equals("营地人物展位")).findFirst().orElseThrow();
            List<Packet<?>> viaView = part.packets().apply(b.player);
            test.assertValueEqual(viaView.size(), packets.size(), "The observer view restates the credit stands");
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
            void disconnect() { client.disconnect(Component.literal("作者展位回归结束")); player = client.player(); }
        }
    }
}
