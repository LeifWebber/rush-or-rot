package dev.rushorrot.gametest;

import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterBow;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.monster.MonsterRoundRuntime;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;

/**
 * A skeleton sortie with bow upgrades bought from the witch, on the production runtime of a dedicated hardcore round
 * (docs/plan/骷髅专武.md): the only way a formal wallet reaches the bow, since {@code MonsterRoundRuntime.sortieKit} reads
 * the live round and the body acts only on the round's own worlds and profiles. Built on {@link LobbyRuntimeGameTest.Fixture}
 * with its two peers: the monster {@code M} and the round's one human {@code T}.
 *
 * <p>{@link #fixture} opens the fixture with its teardown, then {@link #armedSkeleton} appends every step from the
 * bootstrap to a landed sortie, and the tests go on from the returned sequence. Later bow tests (overdraw, the reserve arrows,
 * gathering) reuse it.
 */
final class SkeletonArmsFixtures {
    /** The shared bow ladder's default prices (docs/plan/骷髅专武.md §4.1): 16, 32, then 64 every time. */
    static final int[] LADDER = {16, 32, 64};

    private SkeletonArmsFixtures() {}

    /** The fixture, torn down when the test ends; every tick keeps the runtime clock live and both clients acknowledged. */
    static LobbyRuntimeGameTest.Fixture fixture(GameTestHelper test) {
        var f = new LobbyRuntimeGameTest.Fixture(test);
        TestTeardown.atEnd(test, () -> {
            if (f.committing != null) f.releaseCommits();
            f.monster.client.close();
            f.target.client.close();
            f.releaseArena();
        });
        test.onEachTick(() -> {
            if (f.clock != null) f.clock.accumulateAndGet(System.nanoTime(), Math::max);
            f.monster.acknowledge(); f.target.acknowledge();
            test.assertFalse(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.FAILED).isPresent(),
                    "Production runtime failed: " + RoundRuntime.status(f.server));
        });
        return f;
    }

    /** The price of the {@code n}th bow upgrade bought, counting from 0 across all three directions. */
    static int ladderPrice(int n) { return LADDER[Math.min(n, LADDER.length - 1)]; }

    /**
     * From the bootstrap to {@code M} landed as a skeleton onto {@code T} at {@code stars}: both join and land as humans,
     * M dies into the monster camp and picks the skeleton, is granted the coins the purchases cost, buys each
     * offer of {@code purchases} that many times through the engine (each at the shared ladder's next price, which the
     * wallet must agree with), T's stars are locked, and M hunts T. The sequence ends with sortie 1 landed.
     */
    static GameTestSequence armedSkeleton(GameTestHelper test, LobbyRuntimeGameTest.Fixture f, Map<ShopOffer, Integer> purchases, int stars) {
        var sequence = test.startSequence()
                .thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.OPEN).isPresent(), "Runtime bootstrap"))
                .thenExecute(f::installClock);
        f.monster.login(sequence);
        f.target.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && !f.session.mutationPending(), "Camp ready"));
        for (var peer : List.of(f.monster, f.target))
            sequence.thenExecute(() -> SpatialInputFixtures.enterAssembly(peer.player))
                    .thenWaitUntil(() -> f.await(peer.participant() != null && !f.session.mutationPending(), "Joined " + peer.profile.name()));
        for (var peer : List.of(f.monster, f.target))
            sequence.thenWaitUntil(() -> f.await(peer.participant().ready() && !f.session.mutationPending(), "Ready " + peer.profile.name()));
        sequence.thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(31)))
                .thenWaitUntil(() -> f.await(f.humansReady(), "Both humans land"))
                .thenExecute(f::prepareArena)
                .thenWaitUntil(() -> f.await(f.arenaTicking(), "Arena loaded for the native search"))
                .thenExecute(() -> {
                    f.target.move(f.anchor);
                    f.monster.move(f.anchor.add(16, 0, 0));
                    f.dead = f.monster.player;
                    test.assertTrue(f.dead.hurtServer(f.level, f.dead.damageSources().genericKill(), Float.MAX_VALUE),
                            "The first native death starts a monster life");
                })
                .thenWaitUntil(() -> f.await(f.monsterReady(true), "The first death enters the monster camp"))
                .thenExecute(() -> {
                    f.monster.player = f.monster.current();
                    HuntInputFixtures.role(f.monster.player, "skeleton");
                })
                .thenWaitUntil(() -> f.await(f.monster.participant().monsterRole() == MonsterRole.SKELETON && !f.session.mutationPending(),
                        "The skeleton role is saved"));
        buy(test, sequence, f, purchases, 0);
        lockStars(sequence, f, stars);
        return sequence.thenExecute(() -> {
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(45));
                })
                .thenWaitUntil(() -> f.await(CampTransferFixtures.actionsReady(f.session) && f.monster.participant().monsterCooldownNanos() == 0,
                        "The first deployment wait is over"))
                .thenExecute(() -> f.monster.hunt(f.target.profile.id()))
                .thenWaitUntil(() -> f.await(f.deployed(1), "The armed skeleton lands"))
                // The landed body dresses its bow on its next tick.
                .thenIdle(5)
                .thenExecute(() -> {
                    var p = f.monster.participant();
                    test.assertValueEqual(p.monsterRole(), MonsterRole.SKELETON, "A skeleton sortie");
                    test.assertValueEqual(MonsterRoundRuntime.quarryStars(f.monster.player), stars, "The sortie reads its quarry's locked stars");
                    test.assertTrue(MonsterRoles.currentForm(f.monster.player).skeleton(), "The body is of the skeleton line");
                });
    }

    /**
     * M returns to the camp of its own accord, T's stars are locked at {@code stars}, and the paused sortie resumes onto
     * T as sortie {@code sortie}, reading T's stars as they are now.
     */
    static void returnAndResume(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, int stars, int sortie) {
        sequence.thenExecute(() -> {
                    test.assertTrue(dev.rushorrot.lobby.LobbyRuntime.useReturn(f.monster.player), "The skeleton channels a voluntary return");
                    f.ageReturnChannel();
                })
                .thenWaitUntil(() -> f.await(f.monsterReady(false), "The voluntary return enters the camp"))
                .thenExecute(() -> f.monster.player = f.monster.current());
        lockStars(sequence, f, stars);
        sequence.thenExecute(() -> f.monster.hunt(f.target.profile.id()))
                .thenWaitUntil(() -> f.await(f.deployed(sortie), "The paused sortie resumes"))
                .thenIdle(5)
                .thenExecute(() -> test.assertValueEqual(MonsterRoundRuntime.quarryStars(f.monster.player), stars, "The resumed sortie reads its quarry's stars now"));
    }

    /**
     * M, in the camp, is granted the coins and buys each offer of {@code purchases} that many times on top of
     * {@code alreadyBought} bow upgrades, each at the shared ladder's next price (which the wallet must agree with).
     */
    private static void buy(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f,
                            Map<ShopOffer, Integer> purchases, int alreadyBought) {
        int total = purchases.values().stream().mapToInt(Integer::intValue).sum();
        int cost = 0;
        for (int n = alreadyBought; n < alreadyBought + total; n++) cost += ladderPrice(n);
        int grant = cost;
        var owned = new java.util.EnumMap<ShopOffer, Integer>(ShopOffer.class);
        step(sequence, f, "Grant " + grant + " coins for the bow upgrades", reply -> {
            var m = f.monster.participant();
            for (var offer : purchases.keySet()) owned.put(offer, m.wallet().bought(offer));
            f.session.admin().adminCoins(f.round().roundId(), m.id(), m.lifeSequence(), m.wallet().coins(), grant, "gametest", "专武", reply);
        });
        int n = alreadyBought;
        for (var entry : purchases.entrySet()) for (int i = 0; i < entry.getValue(); i++) {
            var offer = entry.getKey();
            int price = ladderPrice(n++);
            int[] before = new int[1];
            step(sequence, f, "Buy " + offer + " at " + price, reply -> {
                var m = f.monster.participant();
                test.assertValueEqual(m.wallet().nextPrice(f.round().rules(), offer), price, "The shared ladder's next price for " + offer);
                before[0] = m.wallet().coins();
                f.session.requestShopPurchase(f.round().roundId(), m.id(), m.lifeSequence(), m.monsterDeploymentSequence(), offer, price, reply);
            });
            sequence.thenExecute(() -> test.assertValueEqual(f.monster.participant().wallet().coins(), before[0] - price,
                    "The engine took exactly the ladder price for " + offer));
        }
        sequence.thenExecute(() -> {
            var wallet = f.monster.participant().wallet();
            for (var entry : purchases.entrySet())
                test.assertValueEqual(wallet.bought(entry.getKey()), owned.get(entry.getKey()) + entry.getValue(), "Bought " + entry.getKey());
        });
    }

    /**
     * M returns to the camp of its own accord, buys {@code purchases} on top of {@code alreadyBought} bow upgrades while
     * its sortie is paused, and resumes onto T locked at {@code stars} as sortie {@code sortie}. The upgrades are the
     * wallet's, so the resumed body shoots with them at once.
     */
    static void rearm(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f,
                      Map<ShopOffer, Integer> purchases, int alreadyBought, int stars, int sortie) {
        sequence.thenExecute(() -> {
                    test.assertTrue(dev.rushorrot.lobby.LobbyRuntime.useReturn(f.monster.player), "The skeleton channels a voluntary return");
                    f.ageReturnChannel();
                })
                .thenWaitUntil(() -> f.await(f.monsterReady(false), "The voluntary return enters the camp"))
                .thenExecute(() -> f.monster.player = f.monster.current());
        buy(test, sequence, f, purchases, alreadyBought);
        lockStars(sequence, f, stars);
        sequence.thenExecute(() -> f.monster.hunt(f.target.profile.id()))
                .thenWaitUntil(() -> f.await(f.deployed(sortie), "The rearmed skeleton resumes its sortie"))
                .thenIdle(5)
                .thenExecute(() -> test.assertValueEqual(MonsterRoundRuntime.quarryStars(f.monster.player), stars,
                        "The resumed sortie reads its quarry's stars"));
    }

    /** Locks T's stars through the administrator's bounty lock, the one way to reach any star count at once. */
    static void lockStars(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, int stars) {
        step(sequence, f, "Lock the human at " + stars + " stars", reply -> {
            var t = f.target.participant();
            f.session.admin().adminBountyLock(f.round().roundId(), t.id(), t.lifeSequence(), stars, "gametest", "专武", reply);
        });
        sequence.thenExecute(() -> f.test.assertValueEqual(Bounty.standing(f.round().rules(), f.round().participants(), f.target.profile.id()).stars(),
                stars, "The human's stars are locked"));
    }

    /** One arrow as it left the bow, and whether the bow rests after it. */
    record Shot(AbstractArrow arrow, double speed, boolean resting) {}

    /**
     * M, standing still and not sneaking, draws the bow in its main hand for {@code drawTicks} and releases it facing
     * +x; {@code check} receives the arrow's speed off the bow, without the shooter's own motion it carries.
     */
    static void fullDrawShot(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, int drawTicks, Consumer<Shot> check) {
        startDraw(test, sequence, f, -90, 0);
        sequence.thenIdle(drawTicks);
        release(test, sequence, f, true, check);
    }

    /**
     * M, standing still where it is and not sneaking, faces {@code yRot}/{@code xRot} and starts drawing the bow in its
     * main hand; any arrow it shot before is cleared first. {@link #release} looses it.
     */
    static void startDraw(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, float yRot, float xRot) {
        sequence.thenExecute(() -> {
                    var player = f.monster.player;
                    stand(f, f.monster, player.position(), yRot, xRot);
                    player.setDeltaMovement(Vec3.ZERO);
                    player.setShiftKeyDown(false);
                    clearArrows(f);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var player = f.monster.player;
                    test.assertTrue(player.getMainHandItem().is(Items.BOW) && MonsterBow.sortieBow(player, player.getMainHandItem()),
                            "The sortie's own bow is in hand");
                    test.assertFalse(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "The bow is not resting before the draw");
                    player.setYRot(yRot); player.setXRot(xRot); player.setYHeadRot(yRot);
                    test.assertTrue(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "The skeleton draws its bow");
                });
    }

    /**
     * M, not sneaking, releases the bow {@link #startDraw} drew; {@code check} receives the arrow's speed off the bow,
     * without the shooter's own motion it carries. A {@code discard}ed arrow is removed after the check; otherwise it
     * flies on.
     */
    static void release(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, boolean discard, Consumer<Shot> check) {
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            player.setShiftKeyDown(false);
            var known = player.getKnownMovement();
            var motion = new Vec3(known.x, player.onGround() ? 0 : known.y, known.z);
            MonsterBow.release(player);
            var arrows = f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4),
                    arrow -> arrow.getOwner() == player && !arrow.isRemoved());
            test.assertValueEqual(arrows.size(), 1, "One release looses one arrow");
            var arrow = arrows.getFirst();
            check.accept(new Shot(arrow, arrow.getDeltaMovement().subtract(motion).length(),
                    player.getCooldowns().isOnCooldown(player.getMainHandItem())));
            if (discard) arrow.discard();
        });
    }

    /**
     * Teleports {@code peer} to {@code position} facing {@code yRot}/{@code xRot}, and its client applies the turn too,
     * so the client's later moves keep it; the head turns with it (shield blocking reads the head's yaw).
     */
    static void stand(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer, Vec3 position, float yRot, float xRot) {
        peer.player.teleport(new TeleportTransition(f.level, position, Vec3.ZERO, yRot, xRot, TeleportTransition.DO_NOTHING));
        peer.acknowledge();
        peer.player.setYHeadRot(yRot);
    }

    /**
     * The bow M's sortie shoots with now, as {@code MonsterBow} builds it: the wallet's upgrades at its quarry's current stars,
     * from the rules' draw time. The rest between shots is left at 0: these tests read the rest off the bow's cooldown.
     */
    static BowProfile profile(LobbyRuntimeGameTest.Fixture f) {
        int draw = f.round().rules().intValue("skeleton.bowChargeTicks");
        return f.monster.participant().wallet().bowArms().profile(draw, 0, f.level.getDifficulty().getId(),
                MonsterRoundRuntime.quarryStars(f.monster.player));
    }

    /** Arrows {@code M}'s body has loosed so far, as its status reports them. */
    static int arrowsFired(LobbyRuntimeGameTest.Fixture f) { return statusValue(f, "arrowsFired="); }

    /** Reserve arrows {@code M}'s body has loosed so far, as its status reports them. */
    static int reserveArrowsFired(LobbyRuntimeGameTest.Fixture f) { return statusValue(f, "reserveArrowsFired="); }

    /**
     * {@code M}'s reserve arrows to hand now, as the bow reads them: the committed stock at the quarry's stars, less
     * the arrows already loosed whose spending the round has not committed yet.
     */
    static int reserveLeft(LobbyRuntimeGameTest.Fixture f) {
        return dev.rushorrot.monster.MonsterRoundRuntime.arrowReserve(f.monster.player).orElseThrow()
                .at(System.currentTimeMillis()).arrows();
    }

    /** The stack in {@code M}'s hotbar's last slot, where its reserve arrow is kept. */
    static ItemStack ninthSlot(LobbyRuntimeGameTest.Fixture f) {
        return f.monster.player.getInventory().getItem(dev.rushorrot.monster.MonsterReserveArrow.SLOT);
    }

    /** Slows the tick down while waiting on wall time, so a wait for the stock spends few of the test's ticks. */
    static void parkTick() { java.util.concurrent.locks.LockSupport.parkNanos(50_000_000L); }

    private static int statusValue(LobbyRuntimeGameTest.Fixture f, String key) {
        var status = MonsterRoles.status(f.monster.player);
        int start = status.indexOf(key);
        if (start < 0) throw new IllegalStateException("No " + key + " in the body's status: " + status);
        start += key.length();
        int end = status.indexOf(';', start);
        return Integer.parseInt(status.substring(start, end < 0 ? status.length() : end).trim());
    }

    private static void clearArrows(LobbyRuntimeGameTest.Fixture f) {
        var player = f.monster.player;
        f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(128), arrow -> arrow.getOwner() == player)
                .forEach(AbstractArrow::discard);
    }

    /**
     * The description of the owner's bow in {@code slot} as its own client is sent it, plain text: the bow's dressing
     * applied to a fresh inventory packet. That the dressing reaches every packet the owner receives is the baseline's
     * to prove (MonsterSkillsGameTest); a formal round's login and landing resend the inventory in several packet kinds.
     */
    static List<String> shownLore(GameTestHelper test, LobbyRuntimeGameTest.Fixture f, int slot) {
        return shownBow(test, f, slot).getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream().map(Component::getString).toList();
    }

    /** The owner's bow in {@code slot} as its own client is sent it, as {@link #shownLore} reads it. */
    static ItemStack shownBow(GameTestHelper test, LobbyRuntimeGameTest.Fixture f, int slot) {
        var player = f.monster.player;
        var real = player.getInventory().getItem(slot);
        test.assertTrue(real.is(Items.BOW), "The owner holds a bow at slot " + slot);
        var shown = (ClientboundSetPlayerInventoryPacket) dev.rushorrot.monster.MonsterBowDisplay.rewrite(player,
                new ClientboundSetPlayerInventoryPacket(slot, real.copy()));
        return shown.contents();
    }

    /** Whether {@code stack} carries the glint override, and it is on. */
    static boolean glints(ItemStack stack) { return Boolean.TRUE.equals(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)); }

    private static void step(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, String what, Consumer<Consumer<RoundSession.Reply>> request) {
        var done = new AtomicReference<RoundSession.Reply>();
        sequence.thenWaitUntil(() -> f.await(CampTransferFixtures.actionsReady(f.session), "Settled before: " + what))
                .thenExecute(() -> { done.set(null); request.accept(done::set); })
                .thenWaitUntil(() -> f.await(done.get() != null && !f.session.mutationPending(), "Answered: " + what))
                .thenExecute(() -> f.test.assertTrue(done.get().success(), what + ": " + done.get().message()));
    }
}
