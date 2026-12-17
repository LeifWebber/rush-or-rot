package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestEnvironments;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.monster.MonsterGacha;
import dev.rushorrot.persistence.CommitResult;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import dev.rushorrot.round.RoundSession;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

/**
 * Goods that one stack shows fewer of than it stands for (a bottle bought several times, issue #190) in the camp locker,
 * on a real fixture body, a real ender chest and a real {@link RoundSession} whose commits this test lets through when
 * it chooses; only which body is a camp monster, and where the camp stands, are scripted. The locker is full: vault
 * pieces and four kinds of potions, one bottle each, and one more bottle of each kind (two of the last) waits in the
 * backpack. One kind keeps to one slot on each side: a shift click or a click joins a bottle to its kind in the full
 * locker, and a shift click joins one to its kind in a full backpack. A bottle moved while the move before it still
 * commits, the screen closed at once, is still recorded. One sequence, because the camp's services are configured per
 * server.
 */
public final class MonsterLockerGoodsGameTest {
    private static final ShopOffer SHIFTED = ShopOffer.INSTANT_HEALTH, CLICKED = ShopOffer.FIRE_RESISTANCE,
            RETRIEVED = ShopOffer.SWIFTNESS, LATE = ShopOffer.TURTLE_MASTER;
    private static final List<ShopOffer> KINDS = List.of(SHIFTED, CLICKED, RETRIEVED, LATE);
    private static final int SLOTS = MonsterWallet.LOCKER_SLOTS;
    /** Vault pieces stored beside the four kinds of goods: the locker is full. */
    private static final int GEAR = SLOTS - KINDS.size();

    @GameTest(maxTicks = 1200, environment = TestEnvironments.CAMP_SERVICES)
    public void oneKindOfGoodsKeepsToOneSlotAndEveryMoveIsRecorded(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        var refs = new Object() { int lateSlot; };
        test.startSequence().thenWaitUntil(() -> {
            f.pump();
            test.assertTrue(f.session.state() == RoundSession.State.OPEN && f.arena.entitiesTicking(), "The session and the arena are ready");
        }).thenExecute(() -> f.session.adaptersReady(f.id))
        .thenWaitUntil(f::settled)
        .thenExecute(() -> f.session.onOnline(f.client.id(), f.client.name(), true))
        .thenWaitUntil(() -> {
            f.settled();
            test.assertTrue(f.p().online(), "The monster is online");
        }).thenExecute(() -> {
            f.start();
            f.tick();
            for (var kind : KINDS) test.assertValueEqual(f.backpack(kind).size(), 1, "One stack of each kind in the backpack: " + kind);
            MonsterLocker.use(f.player(), f.chest);
            var menu = f.menu();
            for (int i = 0; i < SLOTS; i++) test.assertFalse(menu.lockerItem(i).isEmpty(), "The locker is full: slot " + i);
            f.client.clearPackets();

            // A shift click joins the bottle to its kind in the full locker, as one slot showing both.
            f.click(f.backpackSlot(f.backpack(SHIFTED).getFirst()), 0, ContainerInput.QUICK_MOVE);
            test.assertTrue(f.backpack(SHIFTED).isEmpty(), "The bottle left the backpack");
            f.assertLocker(SHIFTED, 2, "A shift click joins the bottle to its kind");
            test.assertFalse(f.told(MonsterLocker.FULL), "The full locker is not full for a kind it shows");
            f.tick();
            test.assertTrue(f.session.mutationPending(), "The join is asked for as a store");
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            f.assertRecord(SHIFTED, 2, 0, "The shift click's bottle is stored");
            f.tick();
            f.assertLocker(SHIFTED, 2, "The record shows the joined slot as it is");

            // A click with the bottle onto its kind joins it too, instead of swapping the two.
            f.click(f.backpackSlot(f.backpack(CLICKED).getFirst()), 0, ContainerInput.PICKUP);
            test.assertFalse(f.menu().getCarried().isEmpty(), "The bottle is on the cursor");
            f.click(f.lockerSlot(CLICKED), 0, ContainerInput.PICKUP);
            test.assertTrue(f.menu().getCarried().isEmpty() && f.backpack(CLICKED).isEmpty(), "Nothing is left on the cursor or in the backpack");
            f.assertLocker(CLICKED, 2, "A click joins the bottle to its kind");
            f.tick();
            test.assertTrue(f.session.mutationPending(), "The join is asked for as a store");
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            f.assertRecord(CLICKED, 2, 0, "The clicked bottle is stored");
            f.tick();

            // With the backpack full, a shift click from the locker joins the bottle to its kind there.
            var inventory = f.player().getInventory();
            for (int i = 0; i < 36; i++) if (inventory.getItem(i).isEmpty()) { inventory.setItem(i, new ItemStack(Items.COBBLESTONE)); f.filled.add(i); }
            f.click(f.lockerSlot(RETRIEVED), 0, ContainerInput.QUICK_MOVE);
            test.assertTrue(f.lockerSlots(RETRIEVED).isEmpty(), "The bottle left the locker");
            test.assertValueEqual(f.backpack(RETRIEVED).size(), 1, "One stack of its kind in the backpack");
            test.assertValueEqual(f.pieces(inventory.getItem(f.backpack(RETRIEVED).getFirst())), 2, "Showing both bottles");
            test.assertFalse(f.told(MonsterLocker.BACKPACK_FULL), "The full backpack is not full for a kind it shows");
            f.tick();
            test.assertTrue(f.session.mutationPending(), "The join is asked for as a retrieval");
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            f.assertRecord(RETRIEVED, 0, 2, "The bottle is taken out");
            for (int i : f.filled) f.player().getInventory().setItem(i, ItemStack.EMPTY);
            f.filled.clear();
            f.tick();
            test.assertValueEqual(f.backpack(RETRIEVED).size(), 1, "The backpack shows its kind once");

            // The bottle stored is taken out by clicks into a slot of its own, beside the two of its kind ...
            refs.lateSlot = f.player().getInventory().getFreeSlot();
            f.click(f.lockerSlot(LATE), 0, ContainerInput.PICKUP);
            f.click(f.backpackSlot(refs.lateSlot), 0, ContainerInput.PICKUP);
            test.assertValueEqual(f.backpack(LATE).size(), 2, "Two stacks of the kind in the backpack, one showing two");
            f.tick();
            test.assertTrue(f.session.mutationPending(), "The retrieval commits");
            // ... and before that lands, the stack showing two goes in and the screen closes.
            int two = f.backpack(LATE).stream().filter(slot -> slot != refs.lateSlot).findFirst().orElseThrow();
            f.click(f.backpackSlot(two), 0, ContainerInput.QUICK_MOVE);
            f.assertLocker(LATE, 2, "The stack showing two is in the locker");
            f.player().connection.handleContainerClose(new ServerboundContainerClosePacket(f.menu().containerId));
            test.assertTrue(f.player().containerMenu == f.player().inventoryMenu, "The locker closes");
        }).thenWaitUntil(() -> {
            f.pump();
            f.tick();
            test.assertTrue(!f.session.mutationPending() && f.callbacks.isEmpty() && !MonsterLocker.pending(f.player(), f.p()),
                    "Every move is through: " + f.session.status());
        }).thenExecute(() -> {
            f.assertRecord(LATE, 2, 1, "Both moves are recorded: one bottle out, the two closed in at once stored");
            f.tick();
            test.assertValueEqual(f.backpack(LATE).size(), 1, "The backpack shows the bottle taken out once");
            test.assertValueEqual(f.pieces(f.player().getInventory().getItem(f.backpack(LATE).getFirst())), 1, "One bottle");
            MonsterLocker.use(f.player(), f.chest);
            f.assertLocker(LATE, 2, "Reopened, the locker shows the two stored");
            // Nothing lost, nothing copied, the vault pieces untouched.
            var wallet = f.p().wallet();
            for (var kind : KINDS) test.assertValueEqual(wallet.stored(kind) + wallet.ordered(kind), kind == LATE ? 3 : 2, "Every bottle is kept: " + kind);
            test.assertValueEqual(wallet.gear().stream().filter(MonsterWallet.GearPiece::stored).count(), (long) GEAR, "The vault pieces stay stored");
            for (var kind : KINDS) test.assertTrue(f.lockerSlots(kind).size() <= 1 && f.backpack(kind).size() <= 1, "One slot per kind on each side: " + kind);
            f.player().connection.handleContainerClose(new ServerboundContainerClosePacket(f.menu().containerId));
        }).thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final ServerLevel level;
        final TestArenas.Arena arena;
        final UUID id = UUID.randomUUID();
        final TestClient client;
        final BlockPos chest;
        final ConcurrentLinkedQueue<Runnable> callbacks = new ConcurrentLinkedQueue<>();
        final RoundSession session;
        final CampAccess access;
        /** Backpack slots filled with cobblestone for a while. */
        final List<Integer> filled = new ArrayList<>();
        boolean started;

        Fixture(GameTestHelper test) {
            this.test = test;
            level = test.getLevel(); server = level.getServer();
            arena = TestArenas.claim(test, TestArenas.Arena.Spec.box(-4, 4, -4, 4).floor(TestArenas.Arena.Spec.DEFAULT_FLOOR_Y, Blocks.STONE.defaultBlockState()));
            var base = arena.origin();
            chest = base.offset(0, 0, 2);
            level.setBlockAndUpdate(chest, Blocks.ENDER_CHEST.defaultBlockState());
            client = new TestClient(server, new GameProfile(UUID.randomUUID(), "HRLockG" + arena.id())).viewDistance(3);
            client.place(level);
            var player = client.player();
            player.teleportTo(level, base.getX() + .5, base.getY(), base.getZ() + .5, Set.of(), 0, 0, true);
            player.getInventory().clearContent();
            player.setGameMode(GameType.ADVENTURE);
            try {
                var path = Files.createTempDirectory("ror-locker-goods").toRealPath().resolve("round.sqlite");
                var players = new LinkedHashMap<UUID, Participant>();
                players.put(client.id(), Participant.of(client.id(), client.name(), d -> {
                    d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                    d.monsterRole = MonsterRole.ZOMBIE; d.wallet = wallet();
                }));
                var snapshot = new RoundSnapshot(id, 1, 9, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                        100, 0, players, true, false, null);
                try (var store = new SqliteRoundStore(path, "test", "test")) {
                    if (store.commit(new SnapshotWrite(id, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE")) != CommitResult.APPLIED)
                        throw new IllegalStateException("Fixture round not stored");
                }
                session = RuntimeFixtures.session(path, () -> 0, callbacks::add);
            } catch (Exception error) { throw new IllegalStateException(error); }
            access = new CampAccess() {
                @Override public Optional<RoundSnapshot> committed() { return session.snapshot(); }
                @Override public boolean eligible(ServerPlayer player) { return player.getUUID().equals(client.id()) && player.isAlive(); }
                @Override public boolean busy(UUID player) { return false; }
                @Override public RoundSession session() { return session; }
                @Override public boolean camp(ServerLevel at) { return at == level; }
            };
        }

        /** The locker full of vault pieces and one bottle of each kind; one more of each, two of the last, in the backpack. */
        private MonsterWallet wallet() {
            var gear = new ArrayList<MonsterWallet.GearPiece>();
            String boots = MonsterGacha.encode(server.registryAccess(), new ItemStack(Items.LEATHER_BOOTS));
            for (int serial = 0; serial < GEAR; serial++) gear.add(new MonsterWallet.GearPiece(serial, MonsterWallet.GearSlot.FEET,
                    Set.of(MonsterRole.ZOMBIE), boots, 0, MonsterWallet.GearState.STORED));
            var stored = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
            var order = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
            var bought = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
            for (var kind : KINDS) {
                stored.put(kind, 1);
                order.put(kind, kind == LATE ? 2 : 1);
                bought.put(kind, kind == LATE ? 3 : 2);
            }
            return new MonsterWallet(0, true, bought, order, Map.of(), gear, List.of(), GEAR, Map.of(), "", 0,
                    CreeperTicket.NONE, 0, 0, Map.of(), stored);
        }

        void start() {
            CampKit.configure(server, access); MonsterLocker.configure(server, access);
            started = true;
        }

        void stop() {
            if (!started) return;
            CampKit.unconfigure(server); MonsterLocker.unconfigure(server);
            started = false;
        }

        void pump() { for (Runnable task; (task = callbacks.poll()) != null; ) task.run(); }
        void tick() { CampKit.tick(server); }
        void settled() {
            pump();
            test.assertTrue(!session.mutationPending() && callbacks.isEmpty(), "Every commit is through: " + session.status());
        }

        ServerPlayer player() { return client.player(); }
        Participant p() { return session.snapshot().orElseThrow().participants().get(client.id()); }

        MonsterLocker.Menu menu() {
            if (!(player().containerMenu instanceof MonsterLocker.Menu menu)) throw new AssertionError("The locker is not open: " + player().containerMenu);
            return menu;
        }

        /** A native click on the open locker. */
        void click(int slot, int button, ContainerInput input) {
            var menu = player().containerMenu;
            player().connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot,
                    (byte) button, input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
        }

        /** The locker screen's slot showing backpack index {@code index}: the backpack rows, then the hotbar. */
        int backpackSlot(int index) { return index < 9 ? SLOTS + 27 + index : SLOTS + index - 9; }

        /** The backpack and hotbar slots showing {@code kind}. */
        List<Integer> backpack(ShopOffer kind) {
            var found = new ArrayList<Integer>();
            for (int i = 0; i < 36; i++) if (CampKit.lockerGoods(player().getInventory().getItem(i)).filter(kind::equals).isPresent()) found.add(i);
            return found;
        }

        /** The locker slots showing {@code kind}. */
        List<Integer> lockerSlots(ShopOffer kind) {
            var found = new ArrayList<Integer>();
            for (int i = 0; i < SLOTS; i++) if (CampKit.lockerGoods(menu().lockerItem(i)).filter(kind::equals).isPresent()) found.add(i);
            return found;
        }

        int lockerSlot(ShopOffer kind) {
            var found = lockerSlots(kind);
            test.assertValueEqual(found.size(), 1, "One locker slot shows " + kind);
            return found.getFirst();
        }

        /** The pieces a projected goods stack stands for; -1 for part of one. */
        int pieces(ItemStack stack) {
            var kind = CampKit.lockerGoods(stack).orElseThrow();
            var counted = CampKit.pieces(stack, kind, RulesConfig.defaults(), MonsterRole.ZOMBIE);
            return counted.refused() ? -1 : counted.pieces();
        }

        /** One locker slot shows {@code pieces} of {@code kind}, exactly as the record would show them. */
        void assertLocker(ShopOffer kind, int pieces, String what) {
            var stack = menu().lockerItem(lockerSlot(kind));
            test.assertValueEqual(pieces(stack), pieces, what);
            test.assertTrue(ItemStack.matches(stack, CampKit.goods(kind, pieces, RulesConfig.defaults(), MonsterRole.ZOMBIE)),
                    what + ": shown as the record shows " + pieces);
        }

        void assertRecord(ShopOffer kind, int stored, int ordered, String what) {
            var wallet = p().wallet();
            test.assertTrue(wallet.stored(kind) == stored && wallet.ordered(kind) == ordered,
                    what + ": stored " + wallet.stored(kind) + ", in the backpack " + wallet.ordered(kind));
        }

        boolean told(String line) {
            var router = LobbyInteractions.get(server);
            if (router.isPresent()) return router.get().hints(player()).current(System.nanoTime() / 1_000_000)
                    .filter(markup -> dev.rushorrot.notice.Notices.format(markup).getString().equals(line)).isPresent();
            return client.packets(ClientboundSetActionBarTextPacket.class).stream().anyMatch(packet -> packet.text().getString().equals(line));
        }

        void close() {
            stop();
            level.setBlockAndUpdate(chest, Blocks.AIR.defaultBlockState());
            client.close();
            try { session.close(); } catch (Exception error) { throw new IllegalStateException(error); }
        }
    }
}
