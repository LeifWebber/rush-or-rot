package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.persistence.CommitResult;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import dev.rushorrot.revival.TrophyHead;
import dev.rushorrot.round.RoundSession;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;

/**
 * Victims' heads in the camp (猎杀成功与阵亡播报 3.4), and the monster coins thrown beside them, on real fixture bodies and a real {@link RoundSession} whose commits
 * this test lets through; only which body is a camp monster is scripted. One sequence, because the camp's services are
 * configured per server.
 */
public final class CampTrophyGameTest {
    /**
     * How far south of the arena the donor throws over a chunk that is gone by the commit: off the arena band, whose
     * arena and advance tickets would keep that chunk loaded.
     */
    private static final int FAR = 4000;

    @GameTest(maxTicks = 2400)
    public void headsAndCoinsAreProjectedThrownAndTaken(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        var refs = new Object() { ItemEntity floor; UUID head; };
        test.startSequence().thenWaitUntil(() -> {
            f.pump();
            test.assertTrue(f.session.state() == RoundSession.State.OPEN && f.arena.entitiesTicking(), "The session and the arena are ready");
        }).thenExecute(() -> {
            projections(f);
            f.session.adaptersReady(f.id);
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            for (var c : f.clients) f.session.onOnline(c.id(), c.name(), true);
        }).thenWaitUntil(() -> {
            f.settled();
            test.assertTrue(f.clients.stream().allMatch(c -> f.p(c).online()), "Everyone is online");
        }).thenExecute(() -> {
            f.start();
            f.eligible.add(f.donor.id()); f.eligible.add(f.taker.id());
            f.tick();
            test.assertValueEqual(f.shown(f.donor), f.held(f.donor), "Every head is shown");
            // Nothing an item says makes a head: an unknown id, an unreadable one, a copy of another player's.
            var known = f.held(f.donor).getFirst();
            for (var forged : List.of(f.projection(CampKit.trophyData(UUID.randomUUID())), f.projection(unreadable()),
                    f.projection(CampKit.trophyData(known)))) {
                f.drop(f.taker, forged);
                test.assertFalse(f.session.mutationPending(), "A forged head asks for nothing");
                test.assertTrue(f.floor().isEmpty() && f.held(f.taker).isEmpty(), "No head comes of it");
            }
            f.taker.player().getInventory().setItem(3, f.projection(CampKit.trophyData(known)));
            f.donor.player().getInventory().setItem(30, f.projection(CampKit.trophyData(known)));
            f.tick();
            test.assertTrue(f.shown(f.taker).isEmpty(), "A copy of another's head is cleared");
            test.assertValueEqual(f.shown(f.donor), f.held(f.donor), "A second copy of an own head is cleared");

            // Q: gone from the projection at once and while the commit is pending, on the ground only after it.
            refs.head = f.throwHead(f.donor);
            test.assertTrue(f.session.mutationPending(), "The floor head waits for its commit");
            for (int i = 0; i < 5; i++) {
                f.tick();
                test.assertFalse(f.shown(f.donor).contains(refs.head), "It never flickers back meanwhile");
            }
            test.assertTrue(f.floor().isEmpty() && f.held(f.donor).contains(refs.head), "Nothing lies there before the commit");
            f.throwHead(f.donor);
            test.assertValueEqual(f.shown(f.donor).size(), f.held(f.donor).size() - 1, "A second throw meanwhile bounces");
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertTrue(!f.held(f.donor).contains(refs.head) && f.held(f.donor).size() == 2, "The record gave it up");
            refs.floor = f.onlyFloor();
            test.assertTrue(refs.floor.getItem().getHoverName().getString().equals("Victim0 的头颅")
                    && !CampKit.trophyId(refs.floor.getItem()).equals(Optional.of(refs.head)), "It names its victim, and no head's id");
            f.sweep();
            test.assertFalse(refs.floor.isRemoved(), "A registered head stays");
            refs.floor.playerTouch(f.taker.player());
            test.assertFalse(f.session.mutationPending(), "The native pickup delay holds");
            refs.floor.setPickUpDelay(0);
            refs.floor.playerTouch(f.human.player());
            test.assertTrue(!f.session.mutationPending() && !refs.floor.isRemoved(), "A human in the lobby cannot take it");
            f.taker.clearPackets();
            refs.floor.playerTouch(f.taker.player());
            refs.floor.playerTouch(f.donor.player());
            test.assertFalse(refs.floor.isRemoved(), "It lies there until the commit");
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertTrue(refs.floor.isRemoved() && f.held(f.taker).equals(List.of(refs.head)) && f.held(f.donor).size() == 2,
                    "Taken once, by the first to touch it");
            test.assertValueEqual(f.shown(f.taker), List.of(refs.head), "And shown at once");
            test.assertTrue(f.taker.packets(ClientboundTakeItemEntityPacket.class).stream().anyMatch(p -> p.getItemId() == refs.floor.getId()),
                    "With the native pickup animation");
            test.assertTrue(f.told(f.donor, f.taker.name() + " 捡走了你丢出的 Victim0 的头颅"), "The thrower is told");

            refs.head = f.throwHead(f.taker);
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            refs.floor = f.onlyFloor();
            refs.floor.setPickUpDelay(0);
            refs.floor.playerTouch(f.taker.player());
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertTrue(refs.floor.isRemoved() && f.held(f.taker).equals(List.of(refs.head)), "Its owner may take it back");
            var donor = f.p(f.donor);
            f.session.adminCoins(f.id, donor.id(), donor.lifeSequence(), donor.wallet().coins(), 335 - donor.wallet().coins(), "gametest",
                    "怪物币袋", reply -> test.assertTrue(reply.success(), "The grant is accepted: " + reply.message()));
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            // Above the highest price, every full ten is bagged; the loose rest still pays any one trade.
            f.tick();
            test.assertValueEqual(f.coinsShown(f.donor), List.of(135, 20), "335 coins: 135 loose and 20 bags");
            var bag = f.coinStack(f.donor, CampKit::isCoinBag);
            test.assertValueEqual(bag.get(DataComponents.ITEM_MODEL), Identifier.withDefaultNamespace("green_bundle"), "Drawn as the native green bundle");
            test.assertTrue(bag.getMaxStackSize() == 64 && !CampKit.isCoin(bag) && bag.getHoverName().getString().equals("一袋怪物币"),
                    "A stackable bag, never taken for loose coins");
            test.assertTrue(lore(bag).contains("每袋 10 枚 · 共 335 枚") && lore(f.coinStack(f.donor, CampKit::isCoin)).contains("共 335 枚"),
                    "Both name the true balance: " + lore(bag));
            f.select(f.donor, CampKit::isCoinBag);
            test.assertValueEqual(HeldItemHints.of(f.donor.player()), Optional.of("在庭院右键女巫，购买出击增强"), "A bag is for the witch too");
            steady(f, "Coins and bags");

            // Q throws one bag: ten coins.
            f.select(f.donor, CampKit::isCoinBag);
            f.throwOne(f.donor);
            test.assertTrue(f.session.mutationPending(), "The drop commits first");
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertValueEqual(f.p(f.donor).wallet().coins(), 325, "One bag left the record");
            f.tick();
            test.assertValueEqual(f.coinsShown(f.donor), List.of(135, 19), "The rest is bagged again");
            refs.floor = f.onlyCoins();
            test.assertTrue(CampKit.isCoinBag(refs.floor.getItem()) && refs.floor.getItem().getCount() == 1, "A bag lies there");
            refs.floor.setPickUpDelay(0);
            refs.floor.playerTouch(f.taker.player());
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertTrue(refs.floor.isRemoved() && f.p(f.taker).wallet().coins() == 10, "Taken: ten coins for the taker");
            test.assertValueEqual(f.coinsShown(f.taker), List.of(10, 0), "Shown loose");
            test.assertTrue(f.told(f.donor, f.taker.name() + " 捡走了你丢出的 10 枚怪物币"), "The thrower is told");

            // Ctrl+Q throws the whole stack of bags.
            f.select(f.donor, CampKit::isCoinBag);
            f.key(f.donor);
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertValueEqual(f.p(f.donor).wallet().coins(), 135, "Nineteen bags left the record");
            f.tick();
            test.assertValueEqual(f.coinsShown(f.donor), List.of(135, 0), "No bag is left");
            refs.floor = f.onlyCoins();
            test.assertTrue(CampKit.isCoinBag(refs.floor.getItem()) && refs.floor.getItem().getCount() == 19, "Nineteen bags lie there");
            refs.floor.setPickUpDelay(0);
            refs.floor.playerTouch(f.donor.player());
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertValueEqual(f.p(f.donor).wallet().coins(), 325, "Its thrower may take them back");
            f.tick();
            test.assertValueEqual(f.coinsShown(f.donor), List.of(135, 19), "Bagged again");

            // Unregistered on the ground, as after a restart: touching one gives nothing, and the sweep takes it.
            var stray = f.ground(refs.head);
            var touched = f.ground(refs.head);
            touched.playerTouch(f.donor.player());
            test.assertTrue(touched.isRemoved() && !f.session.mutationPending(), "An unregistered head is worth nothing");
            f.sweep();
            test.assertTrue(stray.isRemoved(), "An unregistered head is swept");

            // The thrower leaves while the drop commits.
            refs.head = f.throwHead(f.taker);
            f.taker.close();
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            refs.floor = f.onlyFloor();
            test.assertTrue(f.held(f.taker).isEmpty() && refs.floor.position().distanceTo(f.spot(1)) < 4 && refs.floor.hasPickUpDelay(),
                    "A thrower who left leaves the head where it stood: " + refs.floor.position());
            f.fillFloor();
            f.throwHead(f.donor);
            test.assertTrue(!f.session.mutationPending() && f.shown(f.donor).size() == 2, "Only as many lie there as a round may hold");
            test.assertTrue(f.told(f.donor, "地上的头颅太多了，先捡走一些再丢"), "And the thrower is told");
            f.sweep();
            refs.floor.setPickUpDelay(0);
            refs.floor.playerTouch(f.donor.player());
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            test.assertTrue(f.held(f.donor).size() == 3 && f.held(f.donor).contains(refs.head), "Anyone else may take it");
            // Thrown over a chunk that is gone by the time the drop commits.
            f.hold = true;
            f.move(f.donor, FAR);
            refs.head = f.throwHead(f.donor);
            f.move(f.donor, 0);
        }).thenWaitUntil(() -> test.assertFalse(f.level.isPositionEntityTicking(f.base.offset(0, 0, FAR)), "The far chunk stops ticking"))
        .thenExecute(() -> {
            test.assertTrue(f.held(f.donor).contains(refs.head), "Not committed yet");
            f.hold = false;
        }).thenWaitUntil(() -> {
            f.settled();
            test.assertTrue(!f.held(f.donor).contains(refs.head) || f.returned, "The drop commits");
        }).thenWaitUntil(() -> {
            f.settled();
            f.sweep();
            test.assertTrue(f.held(f.donor).contains(refs.head), "A head that can lie nowhere returns to its owner");
        }).thenExecute(() -> {
            test.assertTrue(f.returned, "It left the record and came back");
            test.assertTrue(f.floor().isEmpty(), "And lies nowhere");
            f.tick();
            test.assertValueEqual(new HashSet<>(f.shown(f.donor)), new HashSet<>(f.held(f.donor)), "The projection follows the record again");
            refs.head = f.throwHead(f.donor);
        }).thenWaitUntil(f::settled).thenExecute(() -> {
            refs.floor = f.onlyFloor();
            f.committed = f.scripted(RulesConfig.defaults(), MonsterWallet.EMPTY, List.of());
            f.sweep();
            test.assertTrue(refs.floor.isRemoved(), "A head of another round is swept");
        }).thenSucceed();
    }

    /** Projections alone, from scripted snapshots. */
    private static void projections(Fixture f) {
        var test = f.test;
        var player = f.donor.player();
        var inventory = player.getInventory();
        f.eligible.add(f.donor.id());
        f.start();

        // A round without monster coins shows heads, and only heads.
        var defaults = RulesConfig.defaults();
        var values = new HashMap<>(defaults.combatValues());
        values.keySet().removeIf(key -> key.startsWith(MonsterCoins.STARTER));
        var plain = new RulesConfig(defaults.schemaVersion(), defaults.mode(), defaults.minecraftVersion(), defaults.difficulty(),
                defaults.generationRule(), values, defaults.startCountdownMillis(), defaults.successCelebrationMillis(), defaults.failureDisplayMillis());
        test.assertFalse(MonsterCoins.enabled(plain), "A round without coins");
        var heads = trophies(50);
        var wallet = wallet(10, Map.of());
        f.committed = f.scripted(plain, wallet, heads.subList(0, 2));
        f.tick();
        test.assertValueEqual(f.shown(f.donor), ids(heads.subList(0, 2)), "Heads are shown without coins");
        test.assertFalse(inventory.contains(CampKit::isCoin), "And nothing of the shop");
        inventory.setSelectedSlot(0);
        test.assertTrue(inventory.getItem(0).getMaxStackSize() == 1, "Never stacked");
        test.assertValueEqual(HeldItemHints.of(player), Optional.of("复生时自动带走"), "Its usage on the action bar");
        test.assertFalse(CampTransfers.is(TrophyHead.item(heads.getFirst(), f.server.registryAccess())), "A plain head is none of the camp's");

        f.eligible.clear();
        f.tick();
        test.assertTrue(inventory.isEmpty(), "Nothing on a body that is no camp monster");
        f.eligible.add(f.donor.id());

        // A backpack too small: as many as fit beside the reserved slots, the same slots from tick to tick.
        for (int slot = 0; slot < 4; slot++) inventory.setItem(slot * 5, new ItemStack(Items.STONE, slot + 1));
        f.committed = f.scripted(defaults, wallet, heads);
        f.tick();
        int fitting = 36 - 4 - 1 - CampKit.RESERVED_SLOTS;
        test.assertValueEqual(f.shown(f.donor).size(), fitting, "All but four slots, the coins and the reserve");
        steady(f, "A full backpack");

        // Something moves in: one head gives way and nothing else moves. It moves out again: the head is back.
        var before = contents(player);
        int free = inventory.getFreeSlot();
        inventory.setItem(free, new ItemStack(Items.DIRT));
        f.tick();
        test.assertValueEqual(f.shown(f.donor).size(), fitting - 1, "One head gives way");
        for (int slot = 0; slot < 36; slot++) if (slot != free && !CampKit.isTrophy(before.get(slot)))
            test.assertTrue(ItemStack.matches(before.get(slot), inventory.getItem(slot)), "Nothing else moves: slot " + slot);
        steady(f, "After giving way");
        inventory.setItem(free, ItemStack.EMPTY);
        f.tick();
        test.assertValueEqual(f.shown(f.donor).size(), fitting, "The freed slot is filled again");
        steady(f, "After filling again");

        // A stack on the cursor keeps the slot it came from.
        player.containerMenu.setCarried(inventory.removeItemNoUpdate(5));
        f.tick();
        test.assertTrue(inventory.getItem(5).isEmpty() && f.shown(f.donor).size() == fitting, "No head jumps into the slot being sorted");
        inventory.setItem(5, player.containerMenu.getCarried());
        player.containerMenu.setCarried(ItemStack.EMPTY);

        // A kit that needs more than the reserve, in a backpack without a free slot: heads make the room.
        for (int slot = 0; slot < 36; slot++) if (inventory.getItem(slot).isEmpty()) inventory.setItem(slot, new ItemStack(Items.DIRT));
        f.committed = f.scripted(defaults, wallet(192, Map.of(ShopOffer.TRIAL_KEY, 1)), heads);
        f.tick();
        int coins = 0, keys = 0, others = 0;
        for (var stack : contents(player)) {
            if (CampKit.coinValue(stack) > 0) coins += CampKit.coinValue(stack);
            else if (CampKit.is(stack) && !CampKit.isTrophy(stack)) keys += stack.getCount();
            else if (stack.is(Items.STONE) || stack.is(Items.DIRT)) others++;
        }
        test.assertTrue(coins == 192 && keys == 1 && others == 4 + CampKit.RESERVED_SLOTS, "All have room: " + coins + "/" + keys + "/" + others);
        test.assertValueEqual(f.coinsShown(f.donor), List.of(132, 6), "Coins above the highest price come bagged");
        test.assertFalse(f.shown(f.donor).isEmpty(), "With as many heads as still fit");
        steady(f, "The rebuilt kit");

        inventory.clearContent();
        f.committed = f.scripted(plain, wallet, heads.subList(0, 1));
        player.setItemSlot(EquipmentSlot.HEAD, f.projection(CampKit.trophyData(heads.getFirst().id())));
        f.tick();
        test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && f.shown(f.donor).equals(ids(heads.subList(0, 1))), "Never left worn");

        // A watched vault animation holds the projection still.
        CampKit.hold(player, true);
        f.committed = f.scripted(plain, wallet, heads.subList(0, 3));
        f.tick();
        test.assertValueEqual(f.shown(f.donor).size(), 1, "Held");
        CampKit.hold(player, false);
        f.tick();
        test.assertValueEqual(f.shown(f.donor).size(), 3, "Released");

        f.committed = null;
        inventory.clearContent();
        f.eligible.clear();
        f.stop();
    }

    private static void steady(Fixture f, String what) {
        var player = f.donor.player();
        var before = contents(player);
        var identities = new ArrayList<ItemStack>();
        for (int slot = 0; slot < 36; slot++) identities.add(player.getInventory().getItem(slot));
        for (int i = 0; i < 10; i++) f.tick();
        for (int slot = 0; slot < before.size(); slot++)
            f.test.assertTrue(ItemStack.matches(before.get(slot), player.getInventory().getItem(slot)), what + " stays as it is: slot " + slot);
        for (int slot = 0; slot < 36; slot++)
            f.test.assertTrue(identities.get(slot) == player.getInventory().getItem(slot), what + " is not rebuilt: slot " + slot);
    }

    private static List<ItemStack> contents(ServerPlayer player) {
        var stacks = new ArrayList<ItemStack>();
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) stacks.add(player.getInventory().getItem(slot).copy());
        return stacks;
    }
    private static String lore(ItemStack stack) {
        return stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream().map(Component::getString).toList().toString();
    }
    private static List<UUID> ids(List<Trophy> trophies) { return trophies.stream().map(Trophy::id).toList(); }
    private static MonsterWallet wallet(int coins, Map<ShopOffer, Integer> order) {
        return new MonsterWallet(coins, false, Map.of(), order, Map.of(), List.of(), List.of(), 0, Map.of());
    }
    private static List<Trophy> trophies(int count) {
        var heads = new ArrayList<Trophy>();
        for (int i = 0; i < count; i++) heads.add(new Trophy(UUID.randomUUID(), UUID.randomUUID(), "Victim" + i, 1, "overworld", 100, "\"epitaph\"", ""));
        return heads;
    }
    private static Participant participant(TestClient c, ParticipantRole role, MonsterWallet wallet, List<Trophy> heads) {
        return new Participant(c.id(), c.name(), role, true, false, 0, 0, 1, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(),
                wallet, 0, false, HumanThreat.NONE, Map.of(), WitchRecord.NONE, Sortie.NONE, false, new Trophies(heads, 0, List.of()));
    }
    private static CompoundTag unreadable() {
        var data = CampKit.trophyData(UUID.randomUUID());
        for (var key : List.copyOf(data.keySet())) data.putString(key, data.getStringOr(key, "") + "?");
        return data;
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final ServerLevel level;
        final TestArenas.Arena arena;
        final BlockPos base;
        final UUID id = UUID.randomUUID();
        final List<TestClient> clients = new ArrayList<>();
        final TestClient donor, taker, human;
        final Set<UUID> eligible = new HashSet<>();
        final ConcurrentLinkedQueue<Runnable> callbacks = new ConcurrentLinkedQueue<>();
        final RoundSession session;
        final CampAccess access;
        /** A scripted record in place of the session's. */
        RoundSnapshot committed;
        /** Finished commits wait instead of being applied. */
        boolean hold;
        /** The donor has taken a head into its record since {@link #hold} was last set. */
        boolean returned;

        Fixture(GameTestHelper test) {
            this.test = test;
            level = test.getLevel(); server = level.getServer();
            // Players stand 6 blocks apart on a stone floor at y = 149; thrown heads land a few blocks off them, well
            // within the default clearance.
            arena = TestArenas.claim(test, TestArenas.Arena.Spec.box(-8, 8, -4, 4).floor(TestArenas.Arena.Spec.DEFAULT_FLOOR_Y, Blocks.STONE.defaultBlockState()));
            base = arena.origin();
            donor = client("D"); taker = client("T"); human = client("H");
            for (int i = 0; i < clients.size(); i++) {
                var player = clients.get(i).player();
                player.teleportTo(level, spot(i).x, spot(i).y, spot(i).z, Set.of(), 0, 0, true);
                player.getInventory().clearContent();
                player.setGameMode(GameType.ADVENTURE);
            }
            try {
                var path = Files.createTempDirectory("ror-camp-trophy").toRealPath().resolve("round.sqlite");
                var players = new LinkedHashMap<UUID, Participant>();
                players.put(donor.id(), participant(donor, ParticipantRole.MONSTER_LOBBY, MonsterWallet.EMPTY, trophies(3)));
                players.put(taker.id(), participant(taker, ParticipantRole.MONSTER_LOBBY, MonsterWallet.EMPTY, List.of()));
                players.put(human.id(), participant(human, ParticipantRole.HUMAN_ACTIVE, MonsterWallet.EMPTY, List.of()));
                var snapshot = new RoundSnapshot(id, 1, 9, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                        100, 0, players, true, false, null);
                try (var store = new SqliteRoundStore(path, "test")) {
                    if (store.commit(new SnapshotWrite(id, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE")) != CommitResult.APPLIED)
                        throw new IllegalStateException("Fixture round not stored");
                }
                session = RuntimeFixtures.session(path, () -> 0, callbacks::add);
            } catch (Exception error) { throw new IllegalStateException(error); }
            session.onCommitted((before, after) -> {
                if (session.committedEventType().equals("TROPHY_PICKUP")
                        && after.participants().get(donor.id()).trophies().held().size() > before.participants().get(donor.id()).trophies().held().size()
                        && floor().isEmpty()) returned = true;
            });
            access = new CampAccess() {
                @Override public Optional<RoundSnapshot> committed() { return committed != null ? Optional.of(committed) : session.snapshot(); }
                @Override public boolean eligible(ServerPlayer player) { return eligible.contains(player.getUUID()) && player.isAlive(); }
                @Override public boolean busy(UUID player) { return false; }
                @Override public RoundSession session() { return session; }
            };
        }

        private TestClient client(String tag) {
            var client = new TestClient(server, new GameProfile(UUID.randomUUID(), "HRTroph" + tag + arena.id())).viewDistance(3);
            client.place(level);
            clients.add(client);
            return client;
        }
        Vec3 spot(int client) { return new Vec3(base.getX() + .5 + (client - 1) * 6, base.getY(), base.getZ() + .5); }
        void move(TestClient c, int far) {
            c.player().teleportTo(level, base.getX() + .5, base.getY(), base.getZ() + .5 + far, Set.of(), 0, 0, true);
        }

        void start() { CampTransfers.configure(server, access); CampKit.configure(server, access); }
        void stop() { CampTransfers.unconfigure(server); CampKit.unconfigure(server); }
        void pump() { if (!hold) for (Runnable task; (task = callbacks.poll()) != null; ) task.run(); }
        void tick() { CampTransfers.tick(server); CampKit.tick(server); }
        /** The sweep runs once a second of the server's clock; this one does not wait for it. */
        void sweep() {
            try {
                var clock = MinecraftServer.class.getDeclaredField("tickCount");
                clock.setAccessible(true);
                int now = clock.getInt(server);
                clock.setInt(server, 0);
                try { CampTransfers.tick(server); } finally { clock.setInt(server, now); }
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void settled() {
            pump();
            test.assertTrue(!session.mutationPending() && callbacks.isEmpty(), "Every commit is through: " + session.status());
        }
        Participant p(TestClient c) { return session.snapshot().orElseThrow().participants().get(c.id()); }
        List<UUID> held(TestClient c) { return ids(p(c).trophies().held()); }
        List<UUID> shown(TestClient c) {
            return contents(c.player()).stream().filter(CampKit::isTrophy).map(stack -> CampKit.trophyId(stack).orElseThrow()).toList();
        }
        List<ItemEntity> floor() {
            return new ArrayList<>(level.getEntities(EntityTypeTest.forClass(ItemEntity.class), item -> CampKit.isTrophy(item.getItem())));
        }
        ItemEntity onlyFloor() {
            test.assertValueEqual(floor().size(), 1, "One head on the ground");
            return floor().getFirst();
        }
        ItemEntity ground(UUID head) {
            var item = new ItemEntity(level, base.getX() + .5, base.getY(), base.getZ() + 2.5, projection(CampKit.trophyData(head)));
            level.addFreshEntity(item);
            return item;
        }
        /** As if the one registered floor head lay there as often as a round may hold heads; the next sweep does not mind. */
        @SuppressWarnings("unchecked") void fillFloor() {
            try {
                var instances = CampTransfers.class.getDeclaredField("INSTANCES"); instances.setAccessible(true);
                var loose = CampTransfers.class.getDeclaredField("loose"); loose.setAccessible(true);
                var map = (Map<UUID, Object>) loose.get(((Map<MinecraftServer, ?>) instances.get(null)).get(server));
                var entry = map.values().iterator().next();
                while (map.size() < Trophies.MAX_IN_ROUND) map.put(UUID.randomUUID(), entry);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** Throws the first head shown with the native key; returns its id. */
        UUID throwHead(TestClient c) {
            var inventory = c.player().getInventory();
            for (int slot = 0; slot < 9; slot++) if (CampKit.isTrophy(inventory.getItem(slot))) {
                var head = CampKit.trophyId(inventory.getItem(slot)).orElseThrow();
                inventory.setSelectedSlot(slot);
                key(c);
                return head;
            }
            throw new IllegalStateException("No head on the hotbar");
        }
        /** Loose coins and bags shown, the coins the loose ones and the bags each count. */
        List<Integer> coinsShown(TestClient c) {
            int loose = 0, bags = 0;
            for (var stack : contents(c.player())) {
                if (CampKit.isCoin(stack)) loose += stack.getCount();
                if (CampKit.isCoinBag(stack)) bags += stack.getCount();
            }
            return List.of(loose, bags);
        }
        ItemStack coinStack(TestClient c, java.util.function.Predicate<ItemStack> which) {
            return contents(c.player()).stream().filter(which).findFirst().orElseThrow();
        }
        void select(TestClient c, java.util.function.Predicate<ItemStack> which) {
            var inventory = c.player().getInventory();
            for (int slot = 0; slot < 9; slot++) if (which.test(inventory.getItem(slot))) { inventory.setSelectedSlot(slot); return; }
            throw new IllegalStateException("Not on the hotbar");
        }
        ItemEntity onlyCoins() {
            var coins = level.getEntities(EntityTypeTest.forClass(ItemEntity.class), item -> CampKit.coinValue(item.getItem()) > 0);
            test.assertValueEqual(coins.size(), 1, "One coin stack on the ground");
            return coins.getFirst();
        }
        void throwOne(TestClient c) {
            c.player().connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.DROP_ITEM,
                    BlockPos.ZERO, Direction.DOWN));
        }
        void drop(TestClient c, ItemStack stack) {
            c.player().getInventory().setSelectedSlot(8);
            c.player().getInventory().setItem(8, stack);
            key(c);
        }
        void key(TestClient c) {
            c.player().connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS,
                    BlockPos.ZERO, Direction.DOWN));
        }
        ItemStack projection(CompoundTag data) { return TrophyHead.camp(trophies(1).getFirst(), server.registryAccess(), data); }
        boolean told(TestClient c, String line) {
            var router = LobbyInteractions.get(server);
            if (router.isPresent()) return router.get().hints(c.player()).current(System.nanoTime() / 1_000_000)
                    .filter(markup -> dev.rushorrot.notice.Notices.format(markup).getString().equals(line)).isPresent();
            return c.packets(ClientboundSetActionBarTextPacket.class).stream().anyMatch(packet -> packet.text().getString().equals(line));
        }
        RoundSnapshot scripted(RulesConfig rules, MonsterWallet wallet, List<Trophy> heads) {
            return new RoundSnapshot(UUID.randomUUID(), 1, 9, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 100, 0,
                    Map.of(donor.id(), participant(donor, ParticipantRole.MONSTER_LOBBY, wallet, heads)), false, false, null);
        }
        void close() {
            stop();
            floor().forEach(ItemEntity::discard);
            clients.forEach(TestClient::close);
            try { session.close(); } catch (Exception error) { throw new IllegalStateException(error); }
        }
    }
}
