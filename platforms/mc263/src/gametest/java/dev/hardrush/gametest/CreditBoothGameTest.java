package dev.hardrush.gametest;

import com.mojang.authlib.GameProfile;
import dev.hardrush.core.lobby.PlaqueLayout;
import dev.hardrush.core.lobby.plan.*;
import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.lobby.CreditBooths;
import dev.hardrush.lobby.LobbyInteractions;
import dev.hardrush.lobby.pack.*;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.player.ProfileLookup;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.view.ObserverView;
import dev.hardrush.world.LobbyWorld;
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
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import xyz.nucleoid.fantasy.Fantasy;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;

/**
 * The camp's credit stands (design 作者展位 3) on the production lobby, through a pack installed on the spot: the
 * built-in camp with two author stands (one raised, so it is filled first) and three co-author stands, crediting three
 * authors and two co-authors. The first author is peer A, who is in camp; the first co-author has a UUID whose latest
 * skin the stand-in lookup knows, newer than the one the pack recorded.
 *
 * <p>Checked, in order: the authors and co-authors on their stands in order, the third author left off and the third
 * co-author stand empty; the plaques (the name in its role's colour, the role, and 本人在营地 under A's name); what
 * they hold; the looked-up skin and the default one; the introduction a right click opens, and a left click swallowed;
 * the statue looking at A close by rather than at B, then at B once A walks off; the runes flying to A, then into the
 * book; the replay restatement; A leaving takes 本人在营地 off. Rolling back to the built-in camp leaves no stand.
 */
public final class CreditBoothGameTest {
    /** Longer than a book's title: the book in the author's hand is cut, the introduction is not. */
    private static final String PACK_NAME = "作者展位测试营地·" + "长".repeat(30);
    private static final String DESCRIPTION = "一座只为测试作者展位而建的营地。";
    private static final PlayerSkin RECORDED = new PlayerSkin("recorded-skin", null);
    private static final PlayerSkin FRESH = new PlayerSkin("fresh-skin", "fresh-signature");

    @GameTest(maxTicks = 40000)
    public void creditStandsShowThePacksAuthors(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CREDIT_BOOTHS)) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, () -> ProfileLookup.override(null));
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent(), "Lobby ready"));
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenExecute(() -> {
                    test.assertTrue(f.booths().occupants().isEmpty(), "The built-in camp has no credit stands");
                    // Never Mojang: only the first co-author's UUID has a newer skin.
                    ProfileLookup.override(new ProfileLookup.Resolver() {
                        @Override public Optional<ProfileLookup.Found> byId(UUID id) {
                            return id.equals(f.coauthorId) ? Optional.of(new ProfileLookup.Found(id, FRESH)) : Optional.empty();
                        }
                    });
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
                .thenExecute(() -> { f.teleport(f.a, f.front()); f.teleport(f.b, f.front()); })
                .thenWaitUntil(() -> f.await(f.booths().occupants().size() == 4 && f.caughtUp(), "Both peers see the four filled stands"))
                .thenWaitUntil(() -> f.await(f.skin(f.b, 2).map(FRESH.value()::equals).orElse(false), "The looked-up skin replaces the recorded one"))
                .thenWaitUntil(() -> f.await(f.lines(f.b, 0).size() == 3, "Close by, the plaques show the role and that A is in camp"))
                .thenExecute(f::checkStands)
                .thenExecute(f::checkPlaques)
                .thenExecute(f::checkHeld)
                .thenExecute(f::checkSkins)
                // ---- The introduction ----
                .thenExecute(f::clickStatue)
                .thenExecute(f::leftClickStatue)
                // ---- A close by: everyone's statue looks at A and the runes fly to A ----
                .thenExecute(f::standBeside)
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(f.headYaw(f.b, 0) < -20, "A is close: B's statue of A looks at A, not at B: " + f.headYaw(f.b, 0));
                    test.assertTrue(f.runeTo(f.b, f.chest(f.a.player)), "B sees runes fly to A's chest");
                    f.b.client.clearPackets();
                })
                .thenExecute(() -> f.teleport(f.a, f.statueFeet(0).add(0, 0, -12)))
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(f.headYaw(f.b, 0) > 20, "A walked off: B's statue looks at B: " + f.headYaw(f.b, 0));
                    test.assertTrue(f.runeTo(f.b, f.statueFeet(0).add(-.35, .65, .2)), "Runes fly into the book in the statue's right hand");
                    test.assertTrue(f.runesStartRound(f.b), "Every rune starts one to two blocks round its statue");
                    // B's packets were cleared to watch the runes, and the plaque was not sent again: read what its client holds.
                    test.assertValueEqual(f.restatedLines(f.b, 0), List.of("小叶", "本地图作者", "本人在营地"), "Further off but still in camp");
                })
                // ---- The replay ----
                .thenExecute(f::checkRestatement)
                // ---- A leaves: 本人在营地 goes ----
                .thenExecute(() -> f.a.disconnect())
                .thenWaitUntil(() -> f.await(f.lines(f.b, 0).equals(List.of("小叶", "本地图作者")), "A left: the plaque no longer says A is in camp"))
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
                    test.assertTrue(f.booths().occupants().isEmpty(), "The built-in camp has no credit stands");
                    test.assertTrue(f.booths().view(f.b.player).isEmpty(), "B is shown no credit statue");
                    f.b.disconnect();
                    try { Files.deleteIfExists(f.pack); } catch (IOException ignored) {}
                    System.out.println("CREDIT_BOOTHS_PASS: order, plaques, held books, skins, introduction, gaze, runes, replay, presence, rollback");
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Peer a, b;
        final UUID coauthorId = UUID.nameUUIDFromBytes("credit-test:阿明".getBytes(StandardCharsets.UTF_8));
        String lastStage;
        int stageStarted;
        xyz.nucleoid.fantasy.RuntimeLevelHandle scratch;
        ChunkWarmup scratchChunks;
        PackContents base;
        Path pack;
        int before;
        /** The author stands, the raised one first, and the co-author stands as placed. */
        final List<Point> authorStands = new ArrayList<>(), coauthorStands = new ArrayList<>();

        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("CreditA"); b = new Peer("CreditB");
        }

        CreditBooths booths() { return LobbyInteractions.get(server).orElseThrow().credits(); }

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

        /** The built-in camp plus two author stands (the first raised on a stone block) and three co-author stands, all facing south. */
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
            for (int i = 0; i < 5; i++) taken.add(FallbackSites.find(plan, away, taken, ground).orElseThrow(() -> new AssertionError("No room for the stands")));
            var raised = taken.getFirst();
            level.setBlock(new BlockPos(raised.x(), raised.y(), raised.z()), Blocks.STONE.defaultBlockState(), 3);
            authorStands.add(new Point(raised.x() + .5, raised.y() + 1, raised.z() + .5, 0));
            authorStands.add(new Point(taken.get(1).x() + .5, taken.get(1).y(), taken.get(1).z() + .5, 0));
            for (int i = 2; i < 5; i++) coauthorStands.add(new Point(taken.get(i).x() + .5, taken.get(i).y(), taken.get(i).z() + .5, 0));
            var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
            points.putAll(plan.points());
            points.put(LobbyFunction.AUTHOR_SLOT, List.copyOf(authorStands));
            points.put(LobbyFunction.COAUTHOR_SLOT, List.copyOf(coauthorStands));
            var changed = new LobbyPlan(bounds, plan.triggers(), plan.models(), points, plan.zones(), plan.altarLights(), plan.texts(), plan.seats());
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

        /** The filled stands in the booths' order: the authors' first, then the co-authors'. */
        List<Point> filled() {
            var out = new ArrayList<>(CreditStands.filled(LobbyFunction.AUTHOR_SLOT, authorStands, credits()));
            out.addAll(CreditStands.filled(LobbyFunction.COAUTHOR_SLOT, coauthorStands, credits()));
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

        Optional<ResolvableProfile> profile(Peer peer, int index) {
            int id = statue(peer, index);
            return peer.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                    .flatMap(p -> p.packedItems().stream()).map(SynchedEntityData.DataValue::value).filter(v -> v instanceof ResolvableProfile)
                    .map(ResolvableProfile.class::cast).reduce((x, y) -> y);
        }

        /** The skin statue {@code index} wears on this peer's client; empty without one or before it was sent. */
        Optional<String> skin(Peer peer, int index) {
            if (booths().view(peer.player).size() <= index) return Optional.empty();
            return profile(peer, index).flatMap(p -> p.partialProfile().properties().get("textures").stream().findFirst()).map(t -> t.value());
        }

        Map<EquipmentSlot, ItemStack> worn(Peer peer, int index) {
            int id = statue(peer, index);
            var worn = new HashMap<EquipmentSlot, ItemStack>();
            peer.client.packets(ClientboundSetEquipmentPacket.class).stream().filter(p -> p.getEntity() == id)
                    .forEach(p -> p.getSlots().forEach(pair -> worn.put(pair.getFirst(), pair.getSecond())));
            return worn;
        }

        void checkStands() {
            var occupants = booths().occupants();
            test.assertValueEqual(occupants.stream().map(o -> o.credit().name()).toList(), List.of("小叶", "Ghost", "阿明", "Bob"),
                    "Authors then co-authors in order; the third author has no stand");
            test.assertValueEqual(occupants.getFirst().point(), authorStands.getFirst(), "The raised author stand is filled first");
            test.assertValueEqual(occupants.stream().map(CreditBooths.Occupant::point).toList(), filled(), "Each on its stand in fill order");
            var empty = coauthorStands.stream().filter(p -> !filled().contains(p)).toList();
            test.assertValueEqual(empty.size(), 1, "One co-author stand is left over");
            test.assertTrue(occupants.getFirst().present() && occupants.stream().skip(1).noneMatch(CreditBooths.Occupant::present), "Only A is in camp");
            for (var peer : List.of(a, b)) {
                test.assertValueEqual(booths().view(peer.player).size(), 4, "Four statues for " + peer.profile.name());
                for (int i = 0; i < 4; i++) {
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
            test.assertValueEqual(lines(b, 0), List.of("小叶", "本地图作者", "本人在营地"), "A's plaque says A is in camp");
            test.assertValueEqual(lines(b, 1), List.of("Ghost", "本地图作者"), "An author not in camp");
            test.assertValueEqual(lines(b, 2), List.of("阿明", "本地图共同作者"), "A co-author");
            var author = plaqueText(b, 0);
            test.assertValueEqual(colour(author, "小叶"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.LIGHT_PURPLE)), "An author's name is light purple");
            test.assertValueEqual(colour(author, "本人在营地"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.GREEN)), "本人在营地 is green");
            test.assertValueEqual(colour(plaqueText(b, 2), "阿明"), Optional.of(TextColor.fromLegacyFormat(ChatFormatting.AQUA)), "A co-author's name is aqua");
            var spawn = b.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == plaqueOf(b, 1)).reduce((x, y) -> y).orElseThrow();
            test.assertValueEqual(spawn.getType(), EntityTypes.TEXT_DISPLAY, "A plaque is a text display");
            test.assertTrue(Math.abs(PlaquePackets.lift(b.client, plaqueOf(b, 1)) - PlaqueLayout.lift(2, 1, true)) < 1e-6,
                    "Two lines kept for details on every plaque");
        }

        void checkHeld() {
            for (var peer : List.of(a, b)) {
                var author = worn(peer, 0);
                test.assertValueEqual(author.keySet(), Set.of(EquipmentSlot.MAINHAND), "An author holds one thing: " + author);
                var book = author.get(EquipmentSlot.MAINHAND);
                test.assertTrue(book.is(Items.WRITTEN_BOOK), "An author holds a written book");
                var content = book.get(DataComponents.WRITTEN_BOOK_CONTENT);
                test.assertValueEqual(content.title().raw(), PACK_NAME.substring(0, 32), "Titled with the lobby's name, cut to vanilla's 32");
                test.assertValueEqual(content.author(), "小叶", "Signed with the author's name");
                test.assertTrue(content.pages().isEmpty(), "No pages");
                var coauthor = worn(peer, 2);
                test.assertValueEqual(coauthor.keySet(), Set.of(EquipmentSlot.MAINHAND), "A co-author holds one thing");
                test.assertTrue(coauthor.get(EquipmentSlot.MAINHAND).is(Items.WRITABLE_BOOK), "A co-author holds a book and quill");
            }
        }

        void checkSkins() {
            var ghost = profile(b, 1).orElseThrow();
            test.assertValueEqual(ghost.partialProfile().id(), UUID.nameUUIDFromBytes("hardrush-credit:Ghost".getBytes(StandardCharsets.UTF_8)),
                    "Nobody to find: a stable default skin");
            test.assertTrue(ghost.partialProfile().properties().get("textures").isEmpty(), "No skin of its own");
            test.assertValueEqual(profile(b, 2).orElseThrow().partialProfile().id(), coauthorId, "The co-author's own UUID");
            test.assertValueEqual(profile(b, 0).orElseThrow().partialProfile().id(), a.profile.id(), "A's own UUID");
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
        float headYaw(Peer peer, int index) {
            int id = statue(peer, index);
            return booths().restatement(peer.player).stream().filter(p -> p instanceof ClientboundAddEntityPacket s && s.getId() == id)
                    .map(p -> ((ClientboundAddEntityPacket) p).getYHeadRot()).findFirst().orElseThrow();
        }

        Vec3 chest(ServerPlayer player) { return player.position().add(0, player.getBbHeight() * .7, 0); }

        List<ClientboundLevelParticlesPacket> runes(Peer peer) {
            return peer.client.packets(ClientboundLevelParticlesPacket.class).stream().filter(p -> p.particle().getType() == ParticleTypes.ENCHANT).toList();
        }

        /** Some rune B was sent ends at {@code end}: aimed 1.2 above it, as the rune dips that far by the end of its flight. */
        boolean runeTo(Peer peer, Vec3 end) {
            return runes(peer).stream().anyMatch(p -> p.count() == 0 && p.xMaxSpeed() == 1
                    && new Vec3(p.x(), p.y() - 1.2, p.z()).distanceToSqr(end) < 1e-4);
        }

        /** Every rune starts one to two blocks round some stand, horizontally. */
        boolean runesStartRound(Peer peer) {
            var runes = runes(peer);
            return !runes.isEmpty() && runes.stream().allMatch(p -> {
                var start = new Vec3(p.x() + p.xDist(), p.y() + p.yDist(), p.z() + p.zDist());
                return filled().stream().map(LobbyWorld::position).anyMatch(feet -> {
                    double flat = Math.hypot(start.x - feet.x, start.z - feet.z);
                    return flat >= .99 && flat <= 2.01;
                });
            });
        }

        /** What a replay snapshot adds for the credit stands: B's statues and plaques as B's client holds them. */
        void checkRestatement() {
            var packets = booths().restatement(b.player);
            var ids = new ArrayList<Integer>();
            for (int i = 0; i < 4; i++) { ids.add(statue(b, i)); ids.add(plaqueOf(b, i)); }
            for (int id : ids) {
                test.assertValueEqual(packets.stream().filter(p -> p instanceof ClientboundAddEntityPacket s && s.getId() == id).count(), 1L,
                        "Entity " + id + " is restated once");
                test.assertTrue(packets.stream().anyMatch(p -> p instanceof ClientboundSetEntityDataPacket d && d.id() == id), "Entity " + id + " has its data");
            }
            test.assertTrue(packets.stream().anyMatch(p -> p instanceof ClientboundSetEquipmentPacket e && e.getEntity() == statue(b, 0)), "The book is restated");
            test.assertTrue(packets.stream().noneMatch(p -> p instanceof ClientboundLevelParticlesPacket), "No runes in a snapshot");
            var part = ObserverView.restatements().stream().filter(r -> r.subject().equals("营地作者展位")).findFirst().orElseThrow();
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
