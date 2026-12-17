package dev.rushorrot.gametest;

import dev.rushorrot.RushOrRotProperties;
import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.round.*;
import dev.rushorrot.monster.MonsterBow;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.revival.WaypointCompass;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.locator.PlayerLocator;
import dev.rushorrot.monster.MonsterRoundRuntime;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.HashedStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Opt-in production runtime chain with two embedded native connections and real SQLite/profile IO. */
public final class LobbyRuntimeGameTest {
    private static final int ARENA_TICKET_RADIUS = 7;
    private static final java.util.Set<UUID> FROZEN_SUMMON_OWNERS = new java.util.HashSet<>();
    private static final TicketType LOOT_FIXTURE = new TicketType(TicketType.NO_TIMEOUT,
            TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
    static {
        // Freeze only this lifecycle fixture's owned native children at world insertion, before their first AI tick.
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof Zombie child && FROZEN_SUMMON_OWNERS.contains(MonsterRoles.summonOwner(child))) child.setNoAi(true);
        });
    }

    @GameTest(maxTicks = 60000)
    public void formalLobbyOutingsReturnDefeatAndOutsideReconnectKeepDurableIdentity(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.LOBBY_RUNTIME)) { test.succeed(); return; }
        test.assertTrue(RushOrRotProperties.competitionEnabled(), "The dedicated run requires the production runtime");
        var f = new Fixture(test);
        TestTeardown.atEnd(test, () -> {
            if (f.committing != null) f.releaseCommits();
            f.monster.client.close();
            f.target.client.close();
            f.bystander.client.close();
            FROZEN_SUMMON_OWNERS.remove(f.monster.profile.id());
            f.releaseArena();
        });
        test.onEachTick(() -> {
            if (f.clock != null) f.clock.accumulateAndGet(System.nanoTime(), Math::max);
            f.monster.acknowledge(); f.target.acknowledge();
            test.assertFalse(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.FAILED).isPresent(),
                    "Production runtime failed: " + RoundRuntime.status(f.server));
        });
        var sequence = test.startSequence()
                .thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.OPEN).isPresent(), "Runtime bootstrap"))
                .thenExecute(f::installClock);
        f.monster.login(sequence);
        f.target.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && !f.session.mutationPending(), "World/profile barriers"))
                .thenExecute(() -> CampGearFixtures.refuseLocker(f, f.monster.player, "a waiting human"))
                .thenExecute(() -> SpatialInputFixtures.enterAssembly(f.monster.player))
                .thenWaitUntil(() -> f.await(f.monster.participant() != null && !f.session.mutationPending(), "First formal join"))
                .thenExecute(() -> SpatialInputFixtures.enterAssembly(f.target.player))
                .thenWaitUntil(() -> f.await(f.target.participant() != null && !f.session.mutationPending(), "Second formal join"))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.COUNTDOWN && !f.session.mutationPending(), "Ready countdown"))
                .thenWaitUntil(() -> f.await(f.target.participant().ready() && !f.session.mutationPending(), "Second ready"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.humansReady(), "Both native human lives admitted"))
                .thenExecute(f::prepareArena)
                .thenWaitUntil(() -> f.await(f.arenaTicking(), "The entire private arena reaches native entity simulation before lifecycle checks"))
                .thenExecute(() -> f.target.move(f.anchor))
                .thenExecute(() -> f.monster.move(f.anchor.add(10, 0, 0)))
                .thenWaitUntil(() -> f.await(f.level.isPositionEntityTicking(f.monster.player.blockPosition()),
                        "Native loot chunk reaches entity ticking before the immediate human death query"))
                .thenExecute(() -> {
                    f.test.assertFalse(ProtectionRuntime.protectedEntity(f.target.player), "A real active human is outside protection");
                    f.monster.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
                    f.monster.player.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 6));
                    f.humanDrops = new AABB(BlockPos.containing(f.monster.player.position())).inflate(5);
                    f.killMonsterPeer(false);
                })
                .thenWaitUntil(() -> f.await(f.monsterReady(true), "Native hardcore death enters the monster lobby"))
                .thenExecute(() -> {
                    f.monster.player = f.monster.current();
                    f.assertLobby(true);
                    f.assertAltarBeam();
                    f.test.assertTrue(f.monster.participant().monsterCooldownNanos() > 0, "First monster life has a deployment wait");
                    CampGearFixtures.refuseLocker(f, f.monster.player, "a monster without a role");
                    HuntInputFixtures.role(f.monster.player, "zombie");
                })
                .thenWaitUntil(() -> f.await(f.monster.participant().monsterRole() == MonsterRole.ZOMBIE && !f.session.mutationPending(), "Role choice durably saved"))
                .thenExecute(f::meetWitch)
                .thenWaitUntil(() -> f.await(f.monster.participant().merchant().seen(MerchantRecord.Memo.WITCH_GUIDE)
                        && !f.session.mutationPending(), "The witch's guide is recorded as seen once shown"))
                .thenExecute(f::claimFundInGuide)
                .thenWaitUntil(() -> f.await(f.monster.participant().wallet().coins() == f.fund
                        && f.monster.participant().wallet().dues().starterCoins() == 0 && !f.session.mutationPending()
                        && dev.rushorrot.lobby.MerchantDialog.view(f.monster.player).map(view -> view.claimed().size() == 1).orElse(false),
                        "The fund claimed in the guide is paid"))
                .thenExecute(f::shopAfterGuide)
                .thenExecute(f::buyAdultEggFromWitch)
                .thenWaitUntil(() -> f.await(f.monster.participant().wallet().ordered(dev.rushorrot.core.round.ShopOffer.ADULT_EGG) == 1
                        && !f.session.mutationPending(), "The witch purchase commits durably"))
                .thenExecute(f::assertWitchPurchase)
                .thenExecute(f::meetTrader);
        MerchantTalkFixtures.talkThrough(sequence, f, f.monster, "The trader's guide");
        sequence.thenExecute(f::assertTraderGift);
        CampGearFixtures.wearOlderHelmetInCamp(sequence, f, f.monster);
        CampGearFixtures.lockerInCamp(sequence, f, f.monster);
        CampGearFixtures.realItemsStayPutInLocker(sequence, f, f.monster);
        CampGearFixtures.lockerGoodsInCamp(sequence, f, f.monster);
        sequence.thenExecute(() -> {
                    f.monster.hunt(f.target.profile.id());
                    f.test.assertValueEqual(f.monster.participant().role(), ParticipantRole.MONSTER_LOBBY, "Early deploy cannot bypass the first deploy wait");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(45));
                    f.monster.hunt(f.target.profile.id());
                })
                .thenWaitUntil(() -> f.await(f.deployed(1), "First formal safe deployment"))
                .thenExecute(() -> {
                    f.assertDeployment(1);
                    CampGearFixtures.assertSortieWearsChoice(f, f.monster);
                    CampGearFixtures.assertSortieLeavesStored(f, f.monster);
                    f.landedStarterEggs = dev.rushorrot.core.round.HuntPressure.starterAdultEggs(
                            dev.rushorrot.monster.MonsterRoundRuntime.quarryStars(f.monster.player));
                    f.test.assertValueEqual(f.monster.player.getInventory().getItem(2).getCount(), f.landedStarterEggs + 1,
                            "The bought adult egg joins the eggs the quarry's stars bring");
                    f.assertFixedControlsStayOnDropPacket();
                    f.equipWorldSword();
                    // No baby egg comes with a sortie any more (docs/plan/悬赏分档与追猎强度.md §5.2); only a bought one would sit in
                    // slot 1. Ask the item itself: when native spawn gear fills an earlier slot, the world sword lands in slot 1.
                    boolean baby = dev.rushorrot.monster.MonsterItems.matches(f.monster.player, f.monster.player.getInventory().getItem(1), "baby_egg");
                    if (baby) f.spawnEgg(1, 2);
                    f.spawnEgg(2, -2);
                    f.test.assertValueEqual(f.summons(), baby ? 2 : 1, "The formal outing owns one companion per egg it hatched");
                    // Turned by the water mid-sortie with a full inventory of world loot: no trident this time. Its drowned
                    // eggs park with the body, but the drowned form stays behind: the resume lands as its site gives.
                    for (int i = 0; i < 36; i++) if (f.monster.player.getInventory().getItem(i).isEmpty())
                        f.monster.player.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE));
                    MonsterRoles.convert(f.monster.player, dev.rushorrot.monster.MonsterForm.DROWNED);
                    for (int i = 0; i < f.monster.player.getInventory().getContainerSize(); i++)
                        f.test.assertFalse(dev.rushorrot.monster.MonsterItems.matches(f.monster.player, f.monster.player.getInventory().getItem(i), MonsterRoles.SEA_TRIDENT),
                                "A full inventory gets no trident at the conversion");
                    f.monster.useReturn();
                    f.test.assertTrue(LobbyRuntime.channeling(f.monster.player), "Using the echo shard begins a return channel");
                    f.monster.move(f.monster.player.position().add(.2, 0, 0));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    f.test.assertTrue(LobbyRuntime.channeling(f.monster.player), "Being moved without movement keys keeps the channel");
                    f.monster.keys(true);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    f.test.assertTrue(LobbyRuntime.channeling(f.monster.player), "Walking keeps the return channel");
                    LobbyRuntime.interruptChannel(f.monster.player, "受到伤害");
                    f.test.assertFalse(LobbyRuntime.channeling(f.monster.player), "Being hurt still breaks it");
                    f.monster.useReturn();
                    f.test.assertTrue(LobbyRuntime.channeling(f.monster.player), "A return starts while movement keys are held");
                    f.monster.keys(false);
                    f.voluntaryReturnBody = f.monster.player;
                    f.monster.player.setHealth(2);
                    // A parting gift lasts until death (docs/plan/女巫药水与药水盲盒.md 9.3) and parks with the body.
                    f.monster.player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.OOZING,
                            net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION, 0));
                    f.monster.useReturn();
                    f.ageReturnChannel();
                    // The session's own once-a-second admission write is the real SQLite transaction the channel waits
                    // behind (a repeated online report no longer writes, #35). Its commit callback is held, so the
                    // write stays in flight however fast the IO finishes.
                    f.holdCommits();
                    boolean held = false;
                    try {
                        f.clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
                        f.session.tick();
                        f.test.assertTrue(f.session.mutationPending(), "The mature return channel competes with a real SQLite write");
                        LobbyRuntime.tick(f.server);
                        f.test.assertTrue(LobbyRuntime.channeling(f.monster.player), "A mature return channel waits while the write is in flight");
                        held = true;
                    } finally { if (!held) f.releaseCommits(); }
                })
                // Only the admission write is let through: once the channel ends, the return's own commit stays held.
                .thenWaitUntil(() -> {
                    if (LobbyRuntime.channeling(f.monster.player)) f.passHeldCommits();
                    f.await(!LobbyRuntime.channeling(f.monster.player) && f.session.mutationPending(), "The finished return channel commits its return");
                })
                .thenExecute(() -> {
                    try {
                        f.test.assertValueEqual(f.monster.participant().role(), ParticipantRole.MONSTER_DEPLOYED, "The return has not committed yet");
                        f.monster.useReturn();
                        f.test.assertFalse(LobbyRuntime.channeling(f.monster.player),
                                "Pressing the shard again while the return commits starts no second channel");
                    } finally { f.releaseCommits(); }
                })
                .thenWaitUntil(() -> f.await(f.monsterReady(false), "Completed return channel durably enters lobby"))
                .thenExecute(() -> {
                    f.assertLobby(false);
                    f.test.assertFalse(f.monster.player.hasEffect(net.minecraft.world.effect.MobEffects.OOZING), "The camp body does not carry the parked parting gift");
                    f.test.assertTrue(f.monster.player == f.voluntaryReturnBody,
                            "Successful voluntary return preserves the same native player body instead of accepting an incidental defeat");
                    f.test.assertValueEqual(f.worldSwords(), 1, "The picked-up world sword returns exactly once on leaving the body");
                    f.test.assertValueEqual(f.summons(), 0, "Returning to the lobby dismisses the entire owned lineage");
                    f.assertNoArrowReserve();
                    f.test.assertValueEqual(f.monster.participant().monsterCooldownNanos(), 0L, "A deliberate return pauses the sortie without a deploy wait");
                    f.test.assertTrue(f.monster.participant().wallet().hasParkedBody(), "The paused sortie parks its body in the round record");
                    f.test.assertTrue(f.monster.player.getHealth() < f.monster.player.getMaxHealth(), "The camp body keeps the wounds it returned with");
                    // The resumed body lands 8-24 blocks from the human, often right beside this loot, and would natively
                    // pick it up again while the deployment settles. Pinned, it stays on the floor until the cycles clear it.
                    f.pinWorldGear();
                });
        CampGearFixtures.drawArmorDuringPause(sequence, f, f.monster);
        sequence.thenExecute(() -> f.monster.hunt(f.target.profile.id()))
                .thenWaitUntil(() -> f.await(f.deployed(2), "The paused sortie resumes at once"))
                .thenExecute(() -> {
                    CampGearFixtures.assertResumeWearsChoice(f, f.monster);
                    var inventory = f.monster.player.getInventory();
                    // The drowned form stayed behind in the camp: a landing ashore gives whatever its site gives.
                    var resumed = MonsterRoles.currentForm(f.monster.player);
                    f.test.assertTrue(resumed != dev.rushorrot.monster.MonsterForm.DROWNED && resumed.zombie(),
                            "A parked drowned resuming ashore lands as its site gives, not as a drowned: " + resumed);
                    f.test.assertValueEqual(resumed, dev.rushorrot.monster.MonsterHabitat.sortie(resumed,
                            dev.rushorrot.monster.MonsterHabitat.at((net.minecraft.server.level.ServerLevel) f.monster.player.level(),
                                    f.monster.player.blockPosition(), false, dev.rushorrot.monster.MonsterHabitat.Travel.AFOOT)), "The landing site alone decides the resumed form");
                    f.test.assertTrue(MonsterRoles.nativeModel(f.monster.player).getType() == resumed.type, "Its native model follows");
                    f.test.assertFalse(dev.rushorrot.monster.MonsterItems.matches(f.monster.player, inventory.getItem(1), "baby_egg"),
                            "The spent baby egg is not handed out again");
                    int tridents = 0, adultEggs = 0;
                    for (int i = 0; i < inventory.getContainerSize(); i++) {
                        var stack = inventory.getItem(i);
                        if (dev.rushorrot.monster.MonsterItems.matches(f.monster.player, stack, MonsterRoles.SEA_TRIDENT)) tridents++;
                        f.test.assertFalse(stack.is(Items.DROWNED_SPAWN_EGG), "The parked drowned eggs hatch the resumed form now");
                        if (dev.rushorrot.monster.MonsterItems.matches(f.monster.player, stack, "adult_egg")) {
                            adultEggs += stack.getCount();
                            f.test.assertTrue(stack.is(resumed.egg), "An adult egg hatches the resumed form: " + stack);
                        }
                    }
                    f.test.assertValueEqual(tridents, 0, "No drowned, no trident");
                    // The resumed sortie's own eggs are issued afresh by the quarry's stars now (docs/plan/悬赏分档与追猎强度.md
                    // §5.1); of the parked ones only the bought egg stays, the one hatched before the return counted as an
                    // own egg (bought eggs are spent last). The parked own eggs never stack with the new ones.
                    int parked = f.landedStarterEggs; // Its own eggs and the bought one, less the one hatched.
                    f.test.assertValueEqual(adultEggs, Math.min(parked, 1) + dev.rushorrot.core.round.HuntPressure.starterAdultEggs(
                                    dev.rushorrot.monster.MonsterRoundRuntime.quarryStars(f.monster.player)),
                            "The bought egg comes back beside the eggs the quarry's stars bring now");
                    f.test.assertTrue(inventory.getItem(7).is(Items.ECHO_SHARD) && dev.rushorrot.monster.MonsterItems.owned(f.monster.player, inventory.getItem(7)),
                            "Parked bound items are rebound to the resumed deployment");
                    boolean carried = java.util.stream.IntStream.range(0, inventory.getContainerSize()).anyMatch(i -> inventory.getItem(i).is(Items.DIAMOND_SWORD));
                    f.test.assertFalse(carried, "The world sword is not parked with the body");
                    f.test.assertValueEqual(f.worldSwords(), 1, "The world sword stayed where the monster returned");
                    f.test.assertTrue(f.monster.player.getHealth() < f.monster.player.getMaxHealth(), "The resumed body keeps the camp body's health");
                    var gift = f.monster.player.getEffect(net.minecraft.world.effect.MobEffects.OOZING);
                    f.test.assertTrue(gift != null && gift.isInfiniteDuration(), "The parked parting gift is back, still lasting until death");
                    // Spent here so a later death in this test does not ooze slimes into its counts.
                    f.monster.player.removeEffect(net.minecraft.world.effect.MobEffects.OOZING);
                    f.monster.useReturn();
                    f.ageReturnChannel();
                })
                .thenWaitUntil(() -> f.await(f.monsterReady(false) && f.monster.participant().wallet().hasParkedBody(), "The resumed sortie pauses again"))
                .thenExecute(() -> {
                    f.monster.player = f.monster.current();
                    HuntInputFixtures.role(f.monster.player, "skeleton");
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    f.test.assertTrue(f.monster.participant().monsterRole() == MonsterRole.ZOMBIE && !f.session.mutationPending(),
                            "One click on another role only warns that it gives up the paused sortie");
                    HuntInputFixtures.role(f.monster.player, "skeleton");
                })
                .thenWaitUntil(() -> f.await(f.monster.participant().monsterRole() == MonsterRole.SKELETON && !f.session.mutationPending(), "Skeleton selection keeps summon cooldown"))
                .thenExecute(() -> {
                    f.test.assertFalse(f.monster.participant().wallet().hasParkedBody(), "The confirmed role change gives up the paused sortie");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
                    f.monster.hunt(f.target.profile.id());
                })
                .thenWaitUntil(() -> f.await(f.deployed(3), "Second formal safe deployment"))
                .thenExecute(() -> {
                    f.assertDeployment(3);
                    f.test.assertTrue(MonsterRoles.useControl(f.monster.player, net.minecraft.world.InteractionHand.MAIN_HAND),
                            "The skeleton draws its bow");
                })
                .thenIdle(25)
                .thenExecute(() -> {
                    // A sortie without bow upgrades has no reserve arrows: a sneaking full draw is one ordinary arrow.
                    f.monster.player.setShiftKeyDown(true);
                    MonsterBow.release(f.monster.player);
                    f.monster.player.setShiftKeyDown(false);
                    var status = MonsterRoles.status(f.monster.player);
                    f.test.assertTrue(status.contains("arrowsFired=1") && status.contains("reserveArrowsFired=0"),
                            "A sneaking full draw without the reserve arrows looses one ordinary arrow: " + status);
                    f.assertNoArrowReserve();
                })
                // The arena is already past dusk, so the arrow's hit on the human earns real damage credit: it is
                // buffered on hit, flushed once the session clock has moved a second past the previous flush, committed
                // through SQLite, and the experience bar follows on the next monster tick. The fixture clock only follows
                // wall time once wall time catches up with its 30-second jumps, so this step moves it explicitly too.
                // Baselines for the defeat payout are read only once all of that has settled.
                .thenWaitUntil(() -> f.await(f.monsterArrowsSettled(), "The arrow has landed"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(1)))
                .thenWaitUntil(() -> f.await(!f.session.damageCredit().pending() && !f.session.mutationPending(),
                        "The arrow's damage credit is committed"))
                .thenIdle(1)
                .thenExecute(() -> f.killMonsterPeer(true))
                .thenWaitUntil(() -> f.await(f.monsterReady(true), "Monster defeat uses native replacement and returns to lobby"))
                .thenExecute(() -> {
                    f.monster.player = f.monster.current();
                    f.assertLobby(true);
                    f.test.assertValueEqual(f.monster.participant().wallet().coins(),
                            f.coinsBeforeDefeat + dev.rushorrot.core.round.MonsterCoins.killedByHuman(f.round().rules(), 1),
                            "A native fall death after recent player damage pays the monster exactly the one-star killed-by-human coins");
                    f.assertWorthReward();
                    f.assertNoArrowReserve();
                    CampGearFixtures.assertLockerKeptAfterDefeat(f, f.monster);
                });
        preparePaidCreeper(sequence, () -> f.session, f.monster.profile.id(), f.target.profile.id(), f::await);
        sequence.thenExecute(() -> HuntInputFixtures.role(f.monster.player, "creeper"))
                .thenWaitUntil(() -> f.await(f.monster.participant().monsterRole() == MonsterRole.CREEPER
                        && f.monster.participant().wallet().creeperTicket().unlocked() && CampTransferFixtures.actionsReady(f.session),
                        "Paid creeper selection keeps both skill deadlines"))
                // The defeat locked the quarry for 120 seconds at one star. The later milestones do not shorten that lock.
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121)))
                .thenWaitUntil(() -> f.await(f.monster.participant().huntLockNanos(f.target.profile.id()) == 0
                        && f.monster.participant().monsterCooldownNanos() == 0 && CampTransferFixtures.actionsReady(f.session),
                        "The original one-star defeat lock has expired"))
                .thenExecute(() -> f.monster.hunt(f.target.profile.id()))
                .thenWaitUntil(() -> f.await(f.deployed(4), "Third formal safe deployment"))
                .thenExecute(() -> {
                    f.assertDeployment(4);
                    test.assertValueEqual(dev.rushorrot.monster.MonsterRoundRuntime.quarryStars(f.monster.player), 3, "The paid creeper lands on a three-star quarry");
                    f.monster.disconnect();
                })
                .thenWaitUntil(() -> f.await(!f.monster.participant().online()
                        && f.monster.participant().role() == ParticipantRole.MONSTER_LOBBY && !f.session.mutationPending(), "Outside disconnect commits lobby identity"));
        f.monster.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.monsterReady(false) && f.monster.participant().online(), "Same UUID native reconnect remains a lobby monster"))
                .thenExecute(() -> {
                    f.assertLobby(false);
                    f.test.assertValueEqual(f.monster.participant().monsterDeploymentSequence(), 4, "Reconnect preserves outing sequence");
                    f.test.assertTrue(f.monster.participant().monsterCooldownNanos() > 0, "Outside reconnect retains its deploy wait");
                    f.assertNoArrowReserve();
                    f.assertStored();
                    // The cycles below start on a clean floor: a hunter's body natively picks up loot it lands on, the
                    // defeat's signed book say, and drops it beside its prey when the kill recalls it.
                    f.clearArenaLoot();
                });
        // What each prey carried when a monster player killed it: its next human life gets exactly that back, with its
        // experience, and no new 遗落之地 compass, since nothing lies where it fell (docs/plan/悬赏分档与追猎强度.md §1);
        // a compass it already held is an ordinary belonging and comes back with the rest.
        final var kept = new java.util.HashMap<java.util.UUID, java.util.Map<net.minecraft.world.item.Item, Integer>>();
        final var keptCompasses = new java.util.HashMap<java.util.UUID, Integer>();
        final var keptLevels = new java.util.HashMap<java.util.UUID, Integer>();
        for (int cycle = 0; cycle < 20; cycle++) {
            final int iteration = cycle;
            final var hunter = cycle % 2 == 0 ? f.monster : f.target;
            final var prey = cycle % 2 == 0 ? f.target : f.monster;
            // The hunter's coin fund still waiting at the witch when it struck, and its coins then.
            final int[] waiting = new int[2];
            sequence.thenExecute(() -> {
                        hunter.player = hunter.current(); prey.player = prey.current();
                        prey.move(f.anchor);
                    })
                    .thenExecute(() -> {
                        HuntInputFixtures.role(hunter.player, "zombie");
                    })
                    .thenWaitUntil(() -> f.await(hunter.participant().monsterRole() == MonsterRole.ZOMBIE && !f.session.mutationPending(), "Cycle role selected " + iteration))
                    .thenExecute(() -> {
                        f.clock.addAndGet(TimeUnit.SECONDS.toNanos(45));
                        hunter.hunt(prey.profile.id());
                    })
                    .thenWaitUntil(() -> f.await(hunter.participant().role() == ParticipantRole.MONSTER_DEPLOYED
                            && MonsterRoles.isMonster(hunter.player) && !f.session.mutationPending(), "Cycle formal deployment " + iteration))
                    .thenExecute(() -> {
                        if (iteration == 0) f.allowCombat();
                        hunter.move(prey.player.position().add(1, 0, 0));
                        // A revived prey still carries the altar's blessing; this cycle tests the lethal path, not it.
                        prey.player.removeAllEffects(); prey.player.setAbsorptionAmount(0);
                        prey.player.setHealth(1);
                        prey.player.setInvulnerableTime(0);
                        prey.player.giveExperienceLevels(2 + iteration);
                        kept.put(prey.profile.id(), carried(prey.player.getInventory()));
                        keptLevels.put(prey.profile.id(), prey.player.experienceLevel);
                        keptCompasses.put(prey.profile.id(), compasses(prey.player.getInventory()));
                        MonsterRoleGameTest.emptyHanded(hunter.player);
                        waiting[0] = hunter.participant().wallet().dues().starterCoins();
                        waiting[1] = hunter.participant().wallet().coins();
                        boolean landed = MonsterRoles.attack(hunter.player, prey.player);
                        f.test.assertTrue(landed, "Native zombie melee accepts the legal human: cycle=" + iteration
                                + ", role=" + hunter.participant().role() + ", phase=" + f.round().phase()
                                + ", targetHp=" + prey.player.getHealth() + ", targetRole=" + prey.participant().role()
                                + ", canAct=" + MonsterRoundRuntime.canAct(hunter.player)
                                + ", legal=" + MonsterRoles.legalTarget(hunter.profile.id(), f.level, prey.player)
                                + ", locked=" + PlayerProfiles.isLocked(prey.player)
                                + ", protected=" + ProtectionRuntime.protectedEntity(prey.player)
                                + ", invulnerable=" + prey.player.getAbilities().invulnerable
                                + ", distance=" + hunter.player.distanceTo(prey.player)
                                + ", los=" + hunter.player.hasLineOfSight(prey.player)
                                + ", pact=" + dev.rushorrot.pact.DuskPactRuntime.reject(hunter.player, prey.player)
                                + ", sourceRejected=" + dev.rushorrot.combat.MonsterCombatRuntime.reject(MonsterRoles.nativeModel(hunter.player), prey.player)
                                + ", actor=" + MonsterRoles.status(hunter.player));
                        f.test.assertTrue(prey.player.isDeadOrDying(), "Actual native attack creates the lethal event");
                        var spilled = prey.player.level().getEntitiesOfClass(ItemEntity.class, prey.player.getBoundingBox().inflate(4));
                        f.test.assertTrue(spilled.isEmpty(), "A human a monster player killed spills nothing: "
                                + spilled.stream().map(item -> item.getItem().toString()).toList());
                    })
                    .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RESCUE && hunter.participant().revivalEntitled()
                            && prey.current() != null && prey.current().isAlive() && prey.current().level() == LobbyWorld.open(f.server).holdingLevel()
                            && f.profiles.isReady(prey.profile.id(), f.round()) && !f.session.mutationPending(), "Cycle all deaths and reward reach rescue atomically " + iteration))
                    // The kill's revival recalls the hunter in the same durable batch; it goes to the altar next.
                    .thenWaitUntil(() -> f.await(hunter.participant().role() == ParticipantRole.MONSTER_LOBBY
                            && f.profiles.isReady(hunter.profile.id(), f.round()) && !f.session.mutationPending(), "Cycle kill recalls the hunter during rescue " + iteration))
                    .thenExecute(() -> {
                        // The second cycle's hunter died a human in the first and never went to the witch: the totem
                        // settles its fund there and then, told in chat (docs/plan/复生补给解锁与商人对话.md 4.1).
                        if (iteration != 2) return;
                        var wallet = hunter.participant().wallet();
                        f.test.assertTrue(waiting[0] > 0 && wallet.dues().starterCoins() == 0 && wallet.coins() >= waiting[1] + waiting[0],
                                "The kill's totem settles the waiting fund: " + java.util.Arrays.toString(waiting) + " -> " + wallet.coins());
                        String told = dev.rushorrot.notice.Notices.format(dev.rushorrot.core.lobby.ArrivalText.starterFundSettled(waiting[0])).getString();
                        f.test.assertTrue(hunter.client.packets(net.minecraft.network.protocol.game.ClientboundSystemChatPacket.class).stream()
                                        .anyMatch(packet -> !packet.overlay() && packet.content().getString().equals(told)),
                                "The hunter reads it in chat, out on its sortie: " + told);
                    })
                    .thenWaitUntil(() -> f.await(iteration != 0 || heldTotems(hunter.player) == hunter.participant().revivalCharges()
                            && CampTransferFixtures.actionsReady(f.session),
                            "Camp inventory projects the revival balance as totems"))
                    .thenExecute(() -> {
                        if (iteration != 0) return;
                        var held = java.util.stream.IntStream.range(0, 9).mapToObj(hunter.player.getInventory()::getItem)
                                .filter(RevivalTotems::is).findFirst().orElseThrow();
                        f.test.assertValueEqual(held.getHoverName().getString(), "命运图腾", "The totem explains itself by name");
                        f.test.assertFalse(held.has(net.minecraft.core.component.DataComponents.DEATH_PROTECTION), "A revival totem never guards against death");
                        f.test.assertValueEqual(held.getMaxStackSize(), RevivalTotems.MAX_STACK, "Charges stack in one native slot");
                        throwTotem(hunter.player);
                        f.test.assertTrue(hunter.participant().revivalCharges() == 1 && heldTotems(hunter.player) == 1
                                && thrownTotem(hunter.player) == null && !f.session.mutationPending(),
                                "A revival totem cannot be thrown: the charge stays with its owner");
                    });
            if (iteration == 0) CampTransferFixtures.append(sequence, f, hunter, prey);
            // The trader's calls heard once he was answered; buying supplies silences him for every later rite.
            final var traderHeard = new java.util.concurrent.atomic.AtomicLong();
            if (iteration == 0) witchAndTotem(sequence, f, hunter);
            if (iteration == 0) {
                // A totem holder spends its emeralds on revival supplies from the wandering trader
                // (docs/plan/流浪商人与绿宝石.md); an administrator makes sure there are enough. Only the five open to every
                // buyer: the rest wait for deeds this fixture's hunter never did (WitchTotemFixtures checks those).
                var steps = new java.util.ArrayList<java.util.function.Consumer<java.util.function.Consumer<dev.rushorrot.round.RoundSession.Reply>>>();
                steps.add(reply -> f.session.admin().adminEmeralds(f.round().roundId(), hunter.profile.id(), hunter.participant().lifeSequence(),
                        hunter.participant().wallet().emeralds(), 200, "gametest", "复生补给测试", reply));
                for (var offer : java.util.List.of(dev.rushorrot.core.round.ShopOffer.BONUS_CHEST, dev.rushorrot.core.round.ShopOffer.LONGER_BLESSING,
                        dev.rushorrot.core.round.ShopOffer.OAK_LOGS, dev.rushorrot.core.round.ShopOffer.BREAD,
                        dev.rushorrot.core.round.ShopOffer.BELL))
                    steps.add(reply -> f.session.requestShopPurchase(f.round().roundId(), hunter.profile.id(), hunter.participant().lifeSequence(),
                            hunter.participant().monsterDeploymentSequence(), offer,
                            hunter.participant().wallet().nextPrice(f.round().rules(), offer), reply));
                for (var step : steps) {
                    var done = new java.util.concurrent.atomic.AtomicReference<dev.rushorrot.round.RoundSession.Reply>();
                    sequence.thenWaitUntil(() -> f.await(!f.session.mutationPending(), "Settled before the next supply step"))
                            .thenExecute(() -> step.accept(done::set))
                            .thenWaitUntil(() -> f.await(done.get() != null && !f.session.mutationPending(), "Supply step answered"))
                            .thenExecute(() -> f.test.assertTrue(done.get().success(), "Supply step succeeds: " + done.get().message()));
                    if (step != steps.getFirst()) continue;
                    // Emeralds to spare, nothing owed any more and nothing bought yet, so the wandering trader calls the
                    // monster back from the altar; the rite runs on, and stepping off is the answer.
                    final var calls = new java.util.concurrent.atomic.AtomicLong();
                    sequence.thenExecute(() -> { calls.set(traderCalls(hunter)); SpatialInputFixtures.standOnAltar(hunter.player); })
                            .thenWaitUntil(() -> f.await(dev.rushorrot.lobby.RevivalAltar.channeling(hunter.player), "The rite starts with emeralds to spare"))
                            .thenExecute(() -> {
                                var hint = dev.rushorrot.lobby.LobbyInteractions.get(f.server).orElseThrow().hints(hunter.player)
                                        .current(System.nanoTime() / 1_000_000).orElse("");
                                f.test.assertTrue(hint.startsWith("流浪商人：") && hint.contains(String.valueOf(hunter.participant().wallet().emeralds())),
                                        "The trader names the emeralds a revival would clear: " + hint);
                                f.test.assertTrue(traderCalls(hunter) == calls.get() + 1, "Only this monster hears his call once");
                                traderHeard.set(calls.get() + 1);
                                var off = LobbyPlanFixtures.offAltar(f.server);
                                hunter.player.teleportTo(LobbyWorld.open(f.server).holdingLevel(), off.x, off.y, off.z, java.util.Set.of(), 0, 0, true);
                                hunter.acknowledge();
                            })
                            .thenWaitUntil(() -> f.await(!dev.rushorrot.lobby.RevivalAltar.channeling(hunter.player)
                                    && hunter.participant().revivalEntitled(), "Stepping off to shop cancels the rite and keeps the totem"));
                }
                sequence.thenExecute(() -> {
                    // Nothing is refunded, so whatever the earlier sorties left unopened or uncarried still waits beside them.
                    var order = hunter.participant().wallet().order();
                    f.test.assertValueEqual(order.keySet().stream().filter(dev.rushorrot.core.round.ShopOffer::revival).count(), 5L,
                            "Five revival supplies wait for the revival: " + order);
                    var refused = new java.util.concurrent.atomic.AtomicReference<dev.rushorrot.round.RoundSession.Reply>();
                    f.session.requestShopPurchase(f.round().roundId(), hunter.profile.id(), hunter.participant().lifeSequence(),
                            hunter.participant().monsterDeploymentSequence(), dev.rushorrot.core.round.ShopOffer.SWIFTNESS, 10, refused::set);
                    f.test.assertTrue(refused.get() != null && !refused.get().success(), "A totem holder is sold nothing for a sortie");
                    // Her talk to a totem holder read and nothing owed: the witch opens her exchange at once.
                    f.test.assertTrue(hunter == f.monster, "The first cycle's hunter is the fixture monster");
                    f.clickWitch(hunter);
                    f.test.assertTrue(dev.rushorrot.lobby.MonsterShop.isExchange(hunter.player)
                                    && dev.rushorrot.lobby.MerchantDialog.view(hunter.player).isEmpty(),
                            "With nothing owed the witch opens her exchange straight away");
                    hunter.player.closeContainer();
                    // His guide read and nothing owed: the trader opens his shelf at once, every revival supply and no totem.
                    f.clickTrader(hunter);
                    f.test.assertTrue(dev.rushorrot.lobby.TraderShop.isShop(hunter.player), "The trader's shop opens for a totem holder");
                    var offers = ((net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu).getOffers();
                    var sold = offers.stream().map(offer -> offer.getResult().getItem()).toList();
                    int revivalOffers = (int) java.util.Arrays.stream(dev.rushorrot.core.round.ShopOffer.values())
                            .filter(dev.rushorrot.core.round.ShopOffer::revival).count();
                    f.test.assertValueEqual(sold.size(), revivalOffers, "Every revival supply on the shelf, and nothing else: " + sold);
                    f.test.assertTrue(!sold.contains(Items.TOTEM_OF_UNDYING) && offers.getFirst().getResult().is(Items.COMPASS),
                            "No totem at the trader: the 要塞指针 leads his shelf");
                    f.test.assertTrue(sold.contains(Items.BELL) && sold.contains(Items.COAL),
                            "The trader sells the bell and coal as revival supplies");
                    f.test.assertFalse(sold.contains(Items.ZOMBIE_SPAWN_EGG), "No sortie goods at the trader");
                    f.test.assertTrue(sold.contains(Items.CHEST) && sold.contains(Items.SHIELD), "The shelf holds the bonus chest and the shield");
                    hunter.player.closeContainer();
                });
            }
            sequence.thenExecute(() -> {
                        f.test.assertTrue(hunter.participant().monsterCooldownNanos() > 0, "Revival is tested during the deployment cooldown");
                        if (iteration == 0) {
                            var worlds = f.service("WORLDS", RoundWorldBundle.class);
                            var floor = worlds.spawn().below();
                            var original = f.level.getBlockState(floor);
                            try {
                                // Simulate a damaged natural spawn without changing any surrounding terrain.
                                f.level.getChunkAt(floor).setBlockState(floor, Blocks.AIR.defaultBlockState(), 2);
                                f.test.assertFalse(RoundWorldBundle.safeStanding(f.level, worlds.spawn()), "The fixture really removed the natural spawn floor");
                                var hints = dev.rushorrot.lobby.LobbyInteractions.get(f.server).orElseThrow().hints(hunter.player);
                                // The refused throw's one-shot notice outranks the altar for a few wall-clock seconds by
                                // design; how long the steps above took must not decide which line is read.
                                hints.clear("notice");
                                // Nor must which bought supply or head has just come into the hand.
                                hints.clear("item");
                                SpatialInputFixtures.standOnAltar(hunter.player);
                                dev.rushorrot.lobby.RevivalAltar.tick(f.server, f.round(), f.session);
                                var hint = hints.current(System.nanoTime() / 1_000_000).orElse("");
                                f.test.assertTrue(hunter.participant().revivalEntitled()
                                                && hunter.participant().role() == ParticipantRole.MONSTER_LOBBY
                                                && !dev.rushorrot.lobby.RevivalAltar.channeling(hunter.player) && hint.contains("暂时没有安全的引导位置"),
                                        "An unsafe spawn keeps the altar from starting a rite and keeps the entitlement: " + hint);
                            } finally { f.level.getChunkAt(floor).setBlockState(floor, original, 2); }
                        }
                        SpatialInputFixtures.standOnAltar(hunter.player);
                    });
            if (iteration == 0) {
                // #72: the player leaves at "正在复生……", so the revival commits while its body still stands in camp and
                // is never built. The reconnect must build the new life's body, supplies and blessing included, as the
                // revival it is; the checks below are the ones every revival passes.
                final var campLife = new java.util.concurrent.atomic.AtomicInteger();
                sequence.thenWaitUntil(() -> f.await(dev.rushorrot.lobby.RevivalAltar.channeling(hunter.player), "The rite starts on the altar"))
                        .thenExecute(() -> {
                            f.test.assertTrue(traderCalls(hunter) == traderHeard.get(), "Supplies bought: the trader lets the monster go");
                            campLife.set(hunter.participant().lifeSequence()); f.holdCommits();
                        })
                        .thenWaitUntil(() -> f.await(dev.rushorrot.lobby.RevivalAltar.submitting(hunter.player), "The rite submits its revival"))
                        .thenExecute(() -> { hunter.disconnect(); f.releaseCommits(); })
                        .thenWaitUntil(() -> f.await(hunter.participant().role() == ParticipantRole.HUMAN_ACTIVE
                                && hunter.participant().lifeSequence() == campLife.get() + 1 && !hunter.participant().connected()
                                && !f.session.mutationPending(), "The revival commits while its player is away"));
                hunter.login(sequence);
            }
            sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && hunter.participant().role() == ParticipantRole.HUMAN_ACTIVE
                            && hunter.participant().online() && !PlayerProfiles.isLocked(hunter.player)
                            && f.profiles.isReady(hunter.profile.id(), f.round()) && !f.session.mutationPending()
                            && !dev.rushorrot.lobby.RevivalAltar.arriving(f.server, hunter.profile.id()), "Cycle exactly one revival unlocks an empty human " + iteration))
                    .thenExecute(() -> {
                        // 图腾之力庇护: 90 s, the first cycle 70 s longer for the longer blessing it bought from the witch.
                        int blessing = iteration == 0 ? 3_200 : 1_800;
                        for (var expected : java.util.List.of(
                                java.util.Map.entry(net.minecraft.world.effect.MobEffects.REGENERATION, 1),
                                java.util.Map.entry(net.minecraft.world.effect.MobEffects.ABSORPTION, 3),
                                java.util.Map.entry(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE, 0))) {
                            var effect = hunter.player.getEffect(expected.getKey());
                            f.test.assertTrue(effect != null && effect.getAmplifier() == expected.getValue()
                                    && effect.getDuration() > blessing - 100 && effect.getDuration() <= blessing && effect.isVisible(),
                                    "An altar revival lands blessed: " + expected.getKey() + " -> " + effect);
                        }
                        f.test.assertValueEqual(hunter.player.getAbsorptionAmount(), 16f, "Absorption IV holds eight golden hearts");
                        f.test.assertTrue(hunter.player.getEffect(net.minecraft.world.effect.MobEffects.RESISTANCE) == null,
                                "No resistance: the blessing must not win human fights");
                        if (iteration == 0) {
                            // docs/plan/管理员命令与面板.md 2.1: an administrator lifts exactly the altar's instances.
                            f.test.assertTrue(dev.rushorrot.lobby.RevivalAltar.blessed(hunter.player), "The altar's blessing is recognised");
                            f.test.assertTrue(dev.rushorrot.lobby.RevivalAltar.liftBlessing(hunter.player), "The altar's blessing is lifted");
                            f.test.assertTrue(hunter.player.getEffect(net.minecraft.world.effect.MobEffects.REGENERATION) == null
                                    && hunter.player.getEffect(net.minecraft.world.effect.MobEffects.ABSORPTION) == null
                                    && hunter.player.getEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE) == null,
                                    "Lifting removes all three altar effects");
                            // An enchanted golden apple (26.3 Consumables): the same levels, its own durations.
                            hunter.player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.REGENERATION, 400, 1));
                            hunter.player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.ABSORPTION, 2400, 3));
                            hunter.player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE, 6000, 0));
                            f.test.assertFalse(dev.rushorrot.lobby.RevivalAltar.blessed(hunter.player), "A golden apple is not the altar's blessing");
                            f.test.assertFalse(dev.rushorrot.lobby.RevivalAltar.liftBlessing(hunter.player), "Nothing of the altar is left to lift");
                            f.test.assertTrue(hunter.player.getEffect(net.minecraft.world.effect.MobEffects.ABSORPTION) != null,
                                    "The apple's effects stay");
                            for (var type : java.util.List.of(net.minecraft.world.effect.MobEffects.REGENERATION,
                                    net.minecraft.world.effect.MobEffects.ABSORPTION, net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE))
                                hunter.player.removeEffect(type);
                        }
                        f.test.assertFalse(hunter.participant().revivalEntitled(), "Revival consumes the sole entitlement");
                        var inventory = hunter.player.getInventory();
                        // What the previous life kept, and in the first cycle what it bought from the witch; never role controls.
                        var expected = new java.util.HashMap<>(kept.getOrDefault(hunter.profile.id(), java.util.Map.of()));
                        if (iteration == 0) { expected.merge(Items.OAK_LOG, 5, Integer::sum); expected.merge(Items.BREAD, 8, Integer::sum); expected.merge(Items.BELL, 1, Integer::sum); }
                        // The cycle's one kill earned the totem this revival spent, and the killed human's head.
                        f.test.assertValueEqual(hunter.participant().trophies().carriedBy(hunter.participant().lifeSequence()).size(), 1,
                                "Each cycle's kill gives one head");
                        expected.merge(Items.PLAYER_HEAD, 1, Integer::sum);
                        f.test.assertValueEqual(carried(inventory), expected, "Revival brings back exactly the kept belongings, the bought supplies and the head");
                        if (iteration > 0) {
                            f.test.assertValueEqual(compasses(inventory), keptCompasses.get(hunter.profile.id()),
                                    "A life a monster player ended left nothing new to point back at; held compasses come back");
                            f.test.assertValueEqual(hunter.player.experienceLevel, keptLevels.get(hunter.profile.id()),
                                    "The kept experience comes back with the belongings");
                        }
                        f.test.assertValueEqual(hunter.player.getHealth(), 20f, "Human default health is restored");
                        f.test.assertValueEqual(hunter.player.getFoodData().getFoodLevel(), 20, "Human default food is restored");
                        f.test.assertFalse(ProtectionRuntime.protectedEntity(hunter.player), "Revival returns an unprotected human to the natural spawn");
                        f.test.assertValueEqual(hunter.player.getAttribute(Attributes.ARMOR).getBaseValue(), 0d, "Intrinsic monster armor is removed");
                        f.test.assertFalse(PlayerLocator.hideFrom(hunter.player, f.target.player),
                                "A committed human revival restores locator visibility");
                        if (hunter == f.monster) {
                            f.assertNoArrowReserve();
                            f.test.assertValueEqual(hunter.player.getEnderChestInventory().getItem(0).getCount(), 6,
                                    "Every new human life preserves the original same-round ender storage");
                        }
                    });
            if (iteration == 0) sequence.thenWaitUntil(() -> {
                var at = hunter.player.blockPosition();
                long chests = BlockPos.betweenClosedStream(at.offset(-3, -3, -3), at.offset(3, 3, 3))
                        .filter(pos -> hunter.player.level().getBlockState(pos).is(Blocks.CHEST)).count();
                f.test.assertTrue(chests <= 1, "Never a second bonus chest: " + chests);
                f.await(chests == 1 && !hunter.participant().merchant().landingPending(hunter.participant().lifeSequence()) && !f.session.mutationPending(),
                        "The bought bonus chest is set down beside the landed human once, and the delivery is recorded");
            });
        }
        sequence.thenExecute(() -> {
                    try (var store = new SqliteRoundStore(f.server.getWorldPath(LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE), "test", "test")) {
                        var first = store.participantRecord(f.round().roundId(), f.monster.profile.id()).orElseThrow();
                        var second = store.participantRecord(f.round().roundId(), f.target.profile.id()).orElseThrow();
                        f.test.assertValueEqual(first.revivalCount(), 10, "Real runtime records ten revivals for the first peer");
                        f.test.assertValueEqual(second.revivalCount(), 10, "Real runtime records ten revivals for the second peer");
                        f.test.assertValueEqual(first.deathCount(), 11, "Initial human death plus ten later native deaths count once");
                        f.test.assertValueEqual(second.deathCount(), 10, "The second peer has ten native human deaths");
                    } catch (Exception error) { throw new IllegalStateException(error); }
                });
        // Issue #110, after the records above: the witch's level, her totem trade, a rescue her stock holds and a race.
        WitchTotemFixtures.append(sequence, f);
        // Somebody who never joined this round finds the merchants and the booths closed to it, and is told why
        // (docs/plan/复生补给解锁与商人对话.md 8).
        f.bystander.login(sequence);
        sequence.thenExecute(() -> {
                    var player = f.bystander.current();
                    f.test.assertTrue(f.bystander.participant() == null && f.round().phase() == RoundPhase.RESCUE,
                            "A bystander outside the round, while the courtyard is open");
                    for (var function : java.util.List.of(dev.rushorrot.core.lobby.plan.LobbyFunction.MERCHANT,
                            dev.rushorrot.core.lobby.plan.LobbyFunction.TRADER, dev.rushorrot.core.lobby.plan.LobbyFunction.ROLE_ZOMBIE)) {
                        dev.rushorrot.lobby.LobbyRuntime.activate(player, function, null);
                        f.test.assertValueEqual(CampGearFixtures.notice(player), dev.rushorrot.core.lobby.MerchantTalk.NOT_JOINED,
                                function + " tells a bystander it opens to players only");
                        f.test.assertTrue(player.containerMenu == player.inventoryMenu && dev.rushorrot.lobby.MerchantDialog.view(player).isEmpty()
                                        && !f.session.mutationPending(), function + " opens nothing and asks nothing of the round");
                        CampGearFixtures.clearNotice(player);
                    }
                    f.bystander.player = player;
                    f.bystander.disconnect();
                });
        sequence.thenExecute(() -> {
                    f.monster.player = f.monster.current(); f.target.player = f.target.current();
                    f.monster.disconnect(); f.target.disconnect();
                }).thenSucceed();
    }

    /** Commit the paid booth's prerequisites, leaving the purchase itself to the native booth click. */
    static void preparePaidCreeper(GameTestSequence sequence, Supplier<RoundSession> session,
                                   UUID hunterId, UUID quarryId, BiConsumer<Boolean, String> await) {
        var credit = new AtomicReference<RoundSession.Reply>();
        sequence.thenWaitUntil(() -> await.accept(CampTransferFixtures.actionsReady(session.get()), "Session ready for creeper funding"))
                .thenExecute(() -> {
                    var current = session.get();
                    var round = current.snapshot().orElseThrow();
                    var hunter = round.participants().get(hunterId);
                    if (hunter.role() != ParticipantRole.MONSTER_LOBBY)
                        throw new IllegalStateException("Creeper funding requires a camp monster");
                    current.requestMonsterCoinPickup(round.roundId(), hunterId, hunter.lifeSequence(), hunter.monsterDeploymentSequence(),
                            MonsterCoins.creeperUnlockPrice(round.rules()), credit::set);
                })
                .thenWaitUntil(() -> await.accept(credit.get() != null && CampTransferFixtures.actionsReady(session.get()),
                        "Creeper funding committed"))
                .thenExecute(() -> {
                    if (!credit.get().success()) throw new IllegalStateException("Creeper funding refused: " + credit.get().message());
                    var current = session.get();
                    var round = current.snapshot().orElseThrow();
                    var quarry = round.participants().get(quarryId);
                    if (!quarry.online() || quarry.role() != ParticipantRole.HUMAN_ACTIVE)
                        throw new IllegalStateException("Creeper quarry must be an online active human");
                    var earned = quarry.threat().forLife(quarry.lifeSequence()).milestones();
                    int threat = Bounty.threat(round.rules(), quarry);
                    for (String advancement : List.of("minecraft:story/mine_diamond", "minecraft:story/enter_the_nether",
                            "minecraft:nether/find_fortress", "minecraft:nether/obtain_blaze_rod")) {
                        if (Bounty.stars(round.rules(), threat) >= dev.rushorrot.core.round.MonsterRole.CREEPER.minQuarryStars()) break;
                        if (earned.contains(advancement)) continue;
                        current.threatMilestone(round.roundId(), quarryId, quarry.lifeSequence(), advancement);
                        threat += Bounty.MILESTONES.get(advancement);
                    }
                })
                .thenWaitUntil(() -> {
                    var current = session.get();
                    var round = current.snapshot().orElseThrow();
                    int stars = Bounty.standing(round.rules(), round.participants(), quarryId).stars();
                    await.accept(CampTransferFixtures.actionsReady(current) && stars == 3, "Creeper quarry's three stars committed");
                });
    }

    /**
     * The first cycle's hunter holds its first totem of the round with a rebate owed for what this monster life spent
     * with the witch (docs/plan/复生补给解锁与商人对话.md 3.4, 4.3, 7): the rite first reminds it of her, in her voice from
     * where she stands; her talk to a first-time totem holder hands the rebate over and ends in her exchange, where two
     * coins buy an emerald and count as no spending.
     */
    private static void witchAndTotem(GameTestSequence sequence, Fixture f, Fixture.Peer hunter) {
        final var calls = new long[2];
        final var before = new AtomicReference<Participant>();
        sequence.thenExecute(() -> {
                    hunter.player = hunter.current();
                    var dues = hunter.participant().wallet().dues();
                    f.test.assertTrue(dues.rebate() > 0 && dues.starterCoins() == 0 && dues.starterEmeralds() == 0,
                            "Only the witch owes the hunter something: " + dues);
                    calls[0] = witchCalls(hunter); calls[1] = traderCalls(hunter);
                    SpatialInputFixtures.standOnAltar(hunter.player);
                })
                .thenWaitUntil(() -> f.await(dev.rushorrot.lobby.RevivalAltar.channeling(hunter.player), "The rite starts with a rebate owed"))
                .thenExecute(() -> {
                    var hint = dev.rushorrot.lobby.LobbyInteractions.get(f.server).orElseThrow().hints(hunter.player)
                            .current(System.nanoTime() / 1_000_000).orElse("");
                    f.test.assertValueEqual(hint, "系统：女巫那里似乎有东西要给你，去看看？", "The rite reminds it of what the witch owes");
                    f.test.assertTrue(witchCalls(hunter) == calls[0] + 1 && traderCalls(hunter) == calls[1],
                            "It hears the witch, once, and not the trader");
                    var off = LobbyPlanFixtures.offAltar(f.server);
                    hunter.player.teleportTo(LobbyWorld.open(f.server).holdingLevel(), off.x, off.y, off.z, java.util.Set.of(), 0, 0, true);
                    hunter.acknowledge();
                })
                .thenWaitUntil(() -> f.await(!dev.rushorrot.lobby.RevivalAltar.channeling(hunter.player)
                        && hunter.participant().revivalEntitled() && CampTransferFixtures.actionsReady(f.session),
                        "Stepping off cancels the rite and keeps the totem"));
        // More than one batch can take after two single exchanges, and an odd count, so every exchange can be tried and one
        // coin is left over.
        var granted = new AtomicReference<RoundSession.Reply>();
        sequence.thenExecute(() -> {
                    var p = hunter.participant();
                    int grant = MonsterCoins.MAX_PRICE + 13 + (p.wallet().coins() % 2 == 0 ? 0 : 1);
                    f.session.admin().adminCoins(f.round().roundId(), p.id(), p.lifeSequence(), p.wallet().coins(), grant, "gametest",
                            "女巫兑换测试", granted::set);
                })
                .thenWaitUntil(() -> f.await(granted.get() != null && CampTransferFixtures.actionsReady(f.session), "The coins for the exchange"))
                .thenExecute(() -> {
                    f.test.assertTrue(granted.get().success(), "The admin grant is accepted: " + granted.get().message());
                    dev.rushorrot.lobby.CampKit.tick(f.server);
                    before.set(hunter.participant());
                    f.clickWitch(hunter);
                    var view = MerchantTalkFixtures.open(f, hunter.player, "A totem holder's first visit");
                    var pages = view.talk().pages();
                    f.test.assertTrue(view.talk().title().equals(dev.rushorrot.core.lobby.WitchTalk.TITLE)
                                    && view.talk().memo().equals(java.util.Optional.of(MerchantRecord.Memo.WITCH_TOTEM_TALK))
                                    && pages.getFirst().payout().isEmpty()
                                    && pages.stream().anyMatch(page -> page.payout().filter(payout -> payout.claim() == Claim.REBATE
                                            && payout.amount() == before.get().wallet().dues().rebate()).isPresent()),
                            "Her talk to a first-time totem holder asks about the totem, then hands the rebate over");
                });
        MerchantTalkFixtures.talkThrough(sequence, f, hunter, "Her talk to a totem holder");
        sequence.thenExecute(() -> {
                    var p = hunter.participant();
                    var was = before.get().wallet();
                    f.test.assertTrue(p.wallet().emeralds() == was.emeralds() + was.dues().rebate() && p.wallet().dues().rebate() == 0
                                    && p.merchant().seen(MerchantRecord.Memo.WITCH_TOTEM_TALK),
                            "The rebate is paid in emeralds and her talk is read");
                    f.test.assertTrue(dev.rushorrot.lobby.MonsterShop.isExchange(hunter.player), "Her talk ends in her exchange");
                    var menu = (net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu;
                    var offers = menu.getOffers();
                    var single = offers.getFirst();
                    f.test.assertTrue(offers.size() == 2 && single.getCostA().is(Items.AMETHYST_SHARD)
                                    && single.getCostA().getCount() == Emeralds.COINS_PER_EMERALD && single.getCostB().isEmpty()
                                    && single.getResult().is(Items.EMERALD) && single.getResult().getCount() == 1,
                            "First, two monster coins for an emerald");
                    var batch = offers.get(1);
                    f.test.assertTrue(batch.getCostA().getCount() + batch.getCostB().getCount() == MonsterCoins.MAX_PRICE
                                    && batch.getResult().is(Items.EMERALD)
                                    && batch.getResult().getCount() == MonsterCoins.MAX_PRICE / Emeralds.COINS_PER_EMERALD,
                            "Then as many as one trade takes, with more coins held than that");
                    before.set(p);
                    takeExchange(hunter, menu, 0, ContainerInput.PICKUP);
                })
                .thenWaitUntil(() -> f.await(hunter.participant().wallet().emeralds() == before.get().wallet().emeralds() + 1
                        && CampTransferFixtures.actionsReady(f.session), "The exchange commits"))
                .thenExecute(() -> {
                    var p = hunter.participant();
                    var was = before.get();
                    f.test.assertTrue(p.wallet().coins() == was.wallet().coins() - Emeralds.COINS_PER_EMERALD
                                    && p.wallet().dues().spent() == was.wallet().dues().spent()
                                    && p.merchant().totemSpend() == was.merchant().totemSpend(),
                            "Two coins for one emerald, and no spending: no rebate, no totem spending");
                    var menu = (net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu;
                    // As natively, what is left stays laid out: the same trade is taken again without picking it again.
                    f.test.assertTrue(dev.rushorrot.lobby.CampKit.isCoin(menu.getSlot(0).getItem()) && !menu.getSlot(2).getItem().isEmpty(),
                            "The picked trade is paid for again once it went through");
                    before.set(p);
                    take(hunter, menu, ContainerInput.PICKUP);
                })
                .thenWaitUntil(() -> f.await(hunter.participant().wallet().emeralds() == before.get().wallet().emeralds() + 1
                        && CampTransferFixtures.actionsReady(f.session), "The same trade, taken again, commits"))
                .thenExecute(() -> {
                    f.test.assertValueEqual(hunter.participant().wallet().coins(), before.get().wallet().coins() - Emeralds.COINS_PER_EMERALD,
                            "Taken again, it costs its two coins again");
                    before.set(hunter.participant());
                    takeExchange(hunter, (net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu, 1, ContainerInput.PICKUP);
                })
                .thenWaitUntil(() -> f.await(hunter.participant().wallet().emeralds()
                                == before.get().wallet().emeralds() + MonsterCoins.MAX_PRICE / Emeralds.COINS_PER_EMERALD
                        && CampTransferFixtures.actionsReady(f.session), "The batch commits"))
                .thenExecute(() -> {
                    var p = hunter.participant();
                    f.test.assertValueEqual(p.wallet().coins(), before.get().wallet().coins() - MonsterCoins.MAX_PRICE,
                            "One batch takes one trade's worth of coins");
                    var batch = ((net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu).getOffers().get(1);
                    f.test.assertValueEqual(batch.getCostA().getCount() + batch.getCostB().getCount(),
                            Emeralds.exchangeBatch(p.wallet().coins()),
                            "The batch now asks every coin left that makes a whole emerald");
                    before.set(p);
                    // A shift-click on the single trade exchanges them all at once.
                    takeExchange(hunter, (net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu, 0, ContainerInput.QUICK_MOVE);
                })
                .thenWaitUntil(() -> f.await(hunter.participant().wallet().coins() == 1
                        && CampTransferFixtures.actionsReady(f.session), "Shift-click exchanges every coin but the odd one"))
                .thenExecute(() -> {
                    var p = hunter.participant();
                    var was = before.get();
                    f.test.assertTrue(p.wallet().emeralds() == was.wallet().emeralds() + was.wallet().coins() / Emeralds.COINS_PER_EMERALD
                                    && p.wallet().dues().spent() == was.wallet().dues().spent()
                                    && p.merchant().totemSpend() == was.merchant().totemSpend(),
                            "Every whole emerald at once, and still no spending");
                    f.test.assertValueEqual(((net.minecraft.world.inventory.MerchantMenu) hunter.player.containerMenu).getOffers().size(), 2,
                            "Both trades stay listed with too few coins for either, so the selected row never shifts");
                    hunter.player.closeContainer();
                });
    }

    /** Selects the witch's exchange {@code row} as the native screen does and takes its result with {@code input}. */
    private static void takeExchange(Fixture.Peer hunter, net.minecraft.world.inventory.MerchantMenu menu, int row,
                                     ContainerInput input) {
        hunter.player.connection.handleSelectTrade(new net.minecraft.network.protocol.game.ServerboundSelectTradePacket(row));
        if (menu.getSlot(2).getItem().isEmpty()) throw new AssertionError("The projected coins pay for exchange row " + row);
        take(hunter, menu, input);
    }

    /** Takes the result of the trade laid out in {@code menu} with {@code input}, as the native screen sends it. */
    private static void take(Fixture.Peer hunter, net.minecraft.world.inventory.MerchantMenu menu, ContainerInput input) {
        hunter.player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(),
                (short) 2, (byte) 0, input, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
    }

    /** The witch's call from where she stands, as heard by this monster's client. */
    private static long witchCalls(Fixture.Peer peer) {
        return peer.client.packets().stream().filter(packet -> packet instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket sound
                && sound.getSound().value() == net.minecraft.sounds.SoundEvents.WITCH_AMBIENT).count();
    }

    /** The wandering trader's call from where he stands, as heard by this monster's client. */
    private static long traderCalls(Fixture.Peer peer) {
        return peer.client.packets().stream().filter(packet -> packet instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket sound
                && sound.getSound().value() == net.minecraft.sounds.SoundEvents.WANDERING_TRADER_AMBIENT).count();
    }

    static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Peer monster, target;
        /** Logs in only at the end, never joining: what the courtyard tells somebody outside the round. */
        final Peer bystander;
        RoundSession session;
        PlayerProfiles profiles;
        AtomicLong clock;
        /** Guards {@link #holdingCommits} and {@link #heldCommits} together: SQLite completes on its own I/O thread. */
        final Object commitGate = new Object();
        final ArrayList<Runnable> heldCommits = new ArrayList<>();
        boolean holdingCommits;
        Executor committing;
        ServerLevel level;
        Vec3 anchor;
        ServerPlayer dead;
        int coinsBeforeDefeat;
        int worthBeforeDefeat;
        Vec3 defeatPosition;
        ServerPlayer voluntaryReturnBody;
        /** The adult eggs the first sortie brought of its own, by its quarry's stars at that landing. */
        int landedStarterEggs;
        /** The trial keys left in the camp locker before the first sortie (CampGearFixtures#lockerGoodsInCamp). */
        int storedKeys;
        AABB humanDrops;
        final ArrayList<ItemEntity> humanDropEntities = new ArrayList<>();
        int lootUnavailableSince = -1;
        AABB worldGearDrops;
        final Map<BlockPos, BlockState> summonRing = new java.util.LinkedHashMap<>();
        long summonReadyAt;
        ChunkPos lootChunk;
        String lastStage = "";
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            monster = new Peer("LobbyMonster"); target = new Peer("LobbyTarget"); bystander = new Peer("LobbyBystander");
            FROZEN_SUMMON_OWNERS.add(monster.profile.id());
        }

        void installClock() {
            session = service("SESSIONS", RoundSession.class);
            profiles = service("PROFILES", PlayerProfiles.class);
            test.assertValueEqual(round().sequence(), 1L, "Dedicated storage starts at its first round");
            clock = new AtomicLong(System.nanoTime());
            try {
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true);
                field.set(session, (MonotonicClock) clock::get);
                var callbacks = RoundSession.class.getDeclaredField("callbacks"); callbacks.setAccessible(true);
                var original = (Executor) callbacks.get(session);
                committing = original;
                callbacks.set(session, (Executor) task -> {
                    synchronized (commitGate) { if (holdingCommits) { heldCommits.add(task); return; } }
                    original.execute(task);
                });
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** Every SQLite commit that completes from now on waits, unapplied, until {@link #releaseCommits()}. */
        void holdCommits() { synchronized (commitGate) { holdingCommits = true; } }
        void releaseCommits() {
            List<Runnable> released;
            synchronized (commitGate) {
                holdingCommits = false;
                released = List.copyOf(heldCommits);
                heldCommits.clear();
            }
            released.forEach(committing::execute);
        }
        /** Applies the commits held so far; later ones are still held. */
        void passHeldCommits() {
            List<Runnable> passed;
            synchronized (commitGate) { passed = List.copyOf(heldCommits); heldCommits.clear(); }
            passed.forEach(committing::execute);
        }
        RoundSnapshot round() { return RoundRuntime.snapshot(server).orElseThrow(); }
        void await(boolean condition, String message) {
            if (!message.equals(lastStage)) {
                lastStage = message;
                System.out.println("Lobby runtime stage: " + message + "; tick=" + server.getTickCount());
            }
            if (!condition && message.equals("Completed return channel durably enters lobby")
                    && monster.participant().role() == ParticipantRole.MONSTER_DEPLOYED
                    && !LobbyRuntime.channeling(monster.player) && !session.mutationPending()) {
                throw new IllegalStateException("A mature return channel disappeared before a durable return: "
                        + RoundRuntime.status(server) + ", position=" + monster.player.position()
                        + ", velocity=" + monster.player.getDeltaMovement() + ", body=" + MonsterRoles.status(monster.player));
            }
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, message + ": " + RoundRuntime.status(server));
        }
        boolean humansReady() {
            return round().phase() == RoundPhase.RUNNING && !session.mutationPending()
                    && monster.participant().online() && target.participant().online()
                    && !PlayerProfiles.isLocked(monster.player) && !PlayerProfiles.isLocked(target.player);
        }
        void prepareArena() {
            var worlds = service("WORLDS", RoundWorldBundle.class);
            level = worlds.level(Level.OVERWORLD);
            // This suite measures identity/IO lifecycle; sunlight and autonomous summon combat have their own native tests.
            // The dark roof must not let an unrelated naturally spawned zombie replace the voluntary-return assertion with a defeat.
            level.getGameRules().set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, false, server);
            level.getGameRules().set(net.minecraft.world.level.gamerules.GameRules.ADVANCE_TIME, false, server);
            var daylight = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                    .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
            level.clockManager().setTotalTicks(daylight, 18000);
            level.clockManager().setPaused(daylight, true);
            BlockPos center = new BlockPos(worlds.spawn().getX() + 160, 220, worlds.spawn().getZ());
            anchor = Vec3.atBottomCenterOf(center);
            lootChunk = new ChunkPos(center.getX() >> 4, center.getZ() >> 4);
            // Full status radius seven leaves an entity-ticking radius five, covering the 135x135 arena.
            level.getChunkSource().addTicketWithRadius(LOOT_FIXTURE, lootChunk, ARENA_TICKET_RADIUS);
            // Fixture setup alone loads chunks and creates terrain. The production search cannot do either.
            for (int x = -67; x <= 67; x++) for (int z = -67; z <= 67; z++) {
                BlockPos feet = center.offset(x, 0, z);
                level.setBlock(feet.below(), Blocks.STONE.defaultBlockState(), 2);
                for (int y = 0; y < 3; y++) level.setBlock(feet.above(y), Blocks.AIR.defaultBlockState(), 2);
                level.setBlock(feet.above(3), Blocks.STONE.defaultBlockState(), 2);
            }
        }
        boolean arenaTicking() {
            var center = BlockPos.containing(anchor);
            for (int dx : new int[]{-67, 0, 67}) for (int dz : new int[]{-67, 0, 67}) {
                if (!level.isPositionEntityTicking(center.offset(dx, 0, dz))) return false;
            }
            return true;
        }
        void releaseArena() {
            if (lootChunk != null) level.getChunkSource().removeTicketWithRadius(LOOT_FIXTURE, lootChunk, ARENA_TICKET_RADIUS);
        }
        void allowCombat() {
            // Combat starts at the first dusk; do not bypass the production pact gate.
            dev.rushorrot.pact.DuskPactRuntime.tick(server);
            var daylight = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                    .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
            level.clockManager().setTotalTicks(daylight, dev.rushorrot.core.combat.DuskPact.DUSK_TICKS + 5_000);
            dev.rushorrot.pact.DuskPactRuntime.tick(server);
        }
        /** Every arrow the monster's body shot has been removed or is stuck (native in-ground arrows are motionless). */
        boolean monsterArrowsSettled() {
            var owner = monster.player;
            return level.getEntitiesOfClass(net.minecraft.world.entity.projectile.arrow.AbstractArrow.class,
                            owner.getBoundingBox().inflate(128), arrow -> arrow.getOwner() == owner).stream()
                    .allMatch(arrow -> arrow.isRemoved() || arrow.getDeltaMovement().equals(Vec3.ZERO));
        }
        void killMonsterPeer(boolean alreadyMonster) {
            dead = monster.player;
            if (!alreadyMonster) test.assertTrue(level.isPositionEntityTicking(dead.blockPosition()),
                    "Immediate death-drop assertion requires the native loot arena to remain entity ticking");
            if (alreadyMonster) {
                allowCombat();
                coinsBeforeDefeat = monster.participant().wallet().coins();
                worthBeforeDefeat = dev.rushorrot.monster.MonsterRoundRuntime.worth(dead).orElseThrow();
                test.assertTrue(worthBeforeDefeat >= 10_000, "A deployed body is worth at least the base level");
                test.assertValueEqual(dead.experienceLevel, dev.rushorrot.core.round.MonsterWorth.level(worthBeforeDefeat),
                        "The monster's experience bar shows its worth's level");
                test.assertValueEqual(dead.totalExperience, dev.rushorrot.core.round.MonsterSpoils.experience(round().rules(), worthBeforeDefeat),
                        "The bar's total is the experience the body would spray");
                dead.setInvulnerableTime(0);
                dead.damageCooldownTime = 0;
                test.assertTrue(dead.hurtServer(level, dead.damageSources().playerAttack(target.player), 1),
                        "The human lands a nonlethal native attack");
                test.assertTrue(dead.isAlive() && dead.getLastHurtByPlayer() == target.player,
                        "Vanilla remembers the player before the subsequent environmental death");
                dead.damageCooldownTime = 0;
            }
            var source = alreadyMonster ? dead.damageSources().fall() : dead.damageSources().genericKill();
            defeatPosition = dead.position();
            test.assertTrue(dead.hurtServer(level, source, Float.MAX_VALUE), "Native damage outside protection kills this body");
            test.assertTrue(dead.isDeadOrDying() && PlayerProfiles.isLocked(dead), "Production death hook immediately holds the dead body");
            if (!alreadyMonster) {
                humanDropEntities.addAll(level.getEntitiesOfClass(ItemEntity.class, humanDrops).stream()
                        .filter(item -> item.getItem().is(Items.DIAMOND)).toList());
                test.assertValueEqual(diamonds(), 3, "Native human death drops the original inventory exactly once");
                // Sorties land 8-24 blocks from the human, which can be right on this loot: a monster body would natively
                // pick it up. The checks below count it on the floor, so it stays there.
                level.getEntitiesOfClass(ItemEntity.class, humanDrops).forEach(ItemEntity::setNeverPickUp);
                // The floor revival totem this life released would pay a hunting monster that touches it a revival
                // charge, outside native pickup. This suite counts charges exactly; floor totems have their own tests.
                level.getEntitiesOfClass(ItemEntity.class, humanDrops, item -> dev.rushorrot.revival.RevivalTotems.is(item.getItem()))
                        .forEach(ItemEntity::discard);
            }
            dead.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            test.assertTrue(monster.current() == dead && dead.connection.player == dead && dead.isDeadOrDying(), "Early native respawn cannot bypass SQLite identity commit");
        }
        /** The fall death after a human's hit sprays the worth and its iron; only a worth of level 15 adds the signed book. */
        void assertWorthReward() {
            var around = new AABB(defeatPosition, defeatPosition).inflate(8);
            test.assertFalse(level.getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class, around).isEmpty(),
                    "The slain monster's worth starts spraying as experience orbs");
            long books = level.getEntitiesOfClass(ItemEntity.class, around).stream()
                    .filter(item -> item.getItem().is(Items.ENCHANTED_BOOK)
                            && item.getItem().getHoverName().getString().equals("从 LobbyMonster 身上找到的书")).count();
            boolean worthy = dev.rushorrot.core.round.MonsterSpoils.bookLevel(round().rules(), worthBeforeDefeat) > 0;
            test.assertValueEqual(books, worthy ? 1L : 0L, "Exactly one signed book drops, and only from a worthy body");
            // Iron does not depend on the random draws; one more may come from the zombie's native 2.5% rare drop.
            int iron = dev.rushorrot.core.round.MonsterSpoils.ironIngots(round().rules(), worthBeforeDefeat);
            int ingots = count(around, Items.IRON_INGOT);
            test.assertTrue(iron > 0 && ingots >= iron && ingots <= iron + 1,
                    "The body drops a worth's iron, plus at most the native rare ingot: " + ingots + " for " + iron);
            // The body leaves nothing for brewing, whatever its worth; the zombie's native loot never yields these either.
            test.assertValueEqual(count(around, Items.NETHER_WART) + count(around, Items.GLASS_BOTTLE), 0,
                    "A slain body leaves no brewing materials");
            // The body's spoils would otherwise lie where later cycles kill humans and expect nothing on the ground.
            // Only what a zombie body can leave: its native loot, the book and iron; the test's own world items (such as
            // the sword a return leaves behind) stay.
            var spoilKinds = java.util.Set.<Item>of(Items.ROTTEN_FLESH, Items.CARROT, Items.POTATO, Items.BAKED_POTATO,
                    Items.ENCHANTED_BOOK, Items.IRON_INGOT);
            level.getEntitiesOfClass(ItemEntity.class, around, item -> spoilKinds.contains(item.getItem().getItem())
                    && !humanDropEntities.contains(item)).forEach(ItemEntity::discard);
        }
        private int count(AABB area, Item kind) {
            return level.getEntitiesOfClass(ItemEntity.class, area).stream()
                    .filter(item -> item.getItem().is(kind)).mapToInt(item -> item.getItem().getCount()).sum();
        }
        boolean monsterReady(boolean replacementRequired) {
            var current = monster.current();
            return monster.participant().role() == ParticipantRole.MONSTER_LOBBY && current != null
                    && (!replacementRequired || current != dead) && current.isAlive() && current.level() == LobbyWorld.open(server).holdingLevel()
                    && profiles.isReady(monster.profile.id(), round()) && !session.mutationPending() && originalLootVisible();
        }
        boolean deployed(int sequence) {
            var p = monster.participant();
            return p.role() == ParticipantRole.MONSTER_DEPLOYED && p.monsterDeploymentSequence() == sequence
                    && monster.player.level() == level && !PlayerProfiles.isLocked(monster.player)
                    && MonsterRoles.isMonster(monster.player) && !session.mutationPending()
                    && arenaTicking() && level.isPositionEntityTicking(monster.player.blockPosition()) && originalLootVisible();
        }
        void assertDeployment(int sequence) {
            test.assertTrue(PlayerLocator.hideFrom(monster.player, target.player), "Formal deployed monster is hidden from a human locator");
            test.assertFalse(PlayerLocator.hideFrom(target.player, monster.player), "Formal monster still receives human locations");
            test.assertValueEqual(monster.player.gameMode.getGameModeForPlayer(), net.minecraft.world.level.GameType.ADVENTURE,
                    "A successful monster sortie restricts block editing through adventure mode");
            test.assertValueEqual(monster.participant().monsterDeploymentSequence(), sequence, "Exactly one persisted sortie is admitted");
            double distance = monster.player.position().distanceTo(target.player.position());
            test.assertTrue(distance >= 8 && distance <= 24, "Actual native monster lands within a short walk of its target: " + distance);
            var toward = target.player.position().subtract(monster.player.position()).multiply(1, 0, 1).normalize();
            test.assertTrue(monster.player.getLookAngle().multiply(1, 0, 1).normalize().dot(toward) > .9, "The landed monster faces its target");
            test.assertFalse(ProtectionRuntime.protectedEntity(monster.player), "Actual monster never enters spawn protection");
            var kind = monster.participant().monsterRole();
            // The landing site may turn the body into a variant of its role (docs/plan/怪物环境变种.md).
            var form = MonsterRoles.currentForm(monster.player);
            test.assertValueEqual(form.role, kind, "Persisted role choice drives the body's form");
            test.assertValueEqual(MonsterRoles.nativeModel(monster.player).getType(), form.type, "The form drives the real native body");
            String key = kind.name().toLowerCase(java.util.Locale.ROOT);
            var values = round().rules().combatValues();
            test.assertValueEqual((double)monster.player.getMaxHealth(), values.get(key + ".maxHealth") * form.maxHealthScale, "Formal health comes from the immutable round rules");
            double movement = values.get(key + ".movementAttribute");
            test.assertTrue(Math.abs(monster.player.getAttributeValue(Attributes.MOVEMENT_SPEED) - movement * movement) < .00001,
                    "Formal movement translates the saved native attribute to player input");
            test.assertValueEqual(monster.player.getAttribute(Attributes.ARMOR).getBaseValue(), values.get(key + ".armor"), "Formal intrinsic armor uses the round snapshot");
            test.assertValueEqual(monster.player.getFoodData().getFoodLevel(), 6, "The role body has no hunger or player sprint input");
            if (kind == MonsterRole.SKELETON) test.assertTrue(monster.player.getInventory().getItem(1).isEmpty()
                    && monster.player.getMainHandItem().is(Items.BOW), "The skeleton's bow needs no separate control item");
            else if (kind == MonsterRole.CREEPER) test.assertTrue(monster.player.getInventory().getItem(0).is(Items.FLINT_AND_STEEL),
                    "Only the selected role's fixed skill control is equipped");
            else {
                // Eggs by the quarry's stars, no baby egg of its own (docs/plan/悬赏分档与追猎强度.md §5.2).
                int stars = dev.rushorrot.monster.MonsterRoundRuntime.quarryStars(monster.player);
                var kit = monster.participant().wallet();
                var adult = monster.player.getInventory().getItem(2);
                // Ask the item itself: a spare vault piece may fill the slot when native spawn gear takes the first one.
                test.assertTrue(kit.carried(dev.rushorrot.core.round.ShopOffer.BABY_EGG) > 0
                        || !dev.rushorrot.monster.MonsterItems.matches(monster.player, monster.player.getInventory().getItem(1), "baby_egg"),
                        "A zombie sortie brings no baby egg of its own");
                int expected = dev.rushorrot.core.round.HuntPressure.starterAdultEggs(stars) + kit.carried(dev.rushorrot.core.round.ShopOffer.ADULT_EGG);
                test.assertTrue(expected == 0 ? adult.isEmpty() : adult.is(Items.ZOMBIE_SPAWN_EGG) && adult.getCount() == expected,
                        "A zombie onto " + stars + " stars brings their own and its bought adult eggs, " + expected + ": " + adult);
            }
            test.assertValueEqual(diamonds(), 3, "Outings do not duplicate or pick up the old human inventory");
        }
        void assertFixedControlsStayOnDropPacket() {
            int skillSlot = monster.participant().monsterRole() == MonsterRole.CREEPER ? 0 : 1;
            monster.player.getInventory().setSelectedSlot(skillSlot);
            Item control = monster.player.getInventory().getItem(skillSlot).getItem();
            var bounds = monster.player.getBoundingBox().inflate(5);
            int before = level.getEntitiesOfClass(ItemEntity.class, bounds).stream().map(ItemEntity::getItem)
                    .filter(stack -> stack.is(control)).mapToInt(ItemStack::getCount).sum();
            monster.player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.DROP_ITEM, monster.player.blockPosition().below(), Direction.UP, 0));
            int after = level.getEntitiesOfClass(ItemEntity.class, bounds).stream().map(ItemEntity::getItem)
                    .filter(stack -> stack.is(control)).mapToInt(ItemStack::getCount).sum();
            test.assertValueEqual(after, before, "Raw drop packets never release the fixed-role controls");
            test.assertTrue(monster.player.getInventory().getItem(skillSlot).is(control), "The fixed skill control remains equipped");
        }
        void clickWitch() { clickWitch(monster); }
        void clickWitch(Peer peer) {
            HuntInputFixtures.move(peer.player, LobbyPlanFixtures.model(server, dev.rushorrot.core.lobby.plan.LobbyFunction.MERCHANT).add(0, 0, 2));
            dev.rushorrot.lobby.LobbyInteractions.tick(server);
            var ids = dev.rushorrot.lobby.LobbyInteractions.get(server).orElseThrow().roleModels().view(peer.player);
            HuntInputFixtures.click(peer.player, ids.get(dev.rushorrot.core.lobby.plan.LobbyFunction.MERCHANT).getFirst(), net.minecraft.world.InteractionHand.MAIN_HAND);
        }
        /** Right-clicks the wandering trader's model from beside it. */
        void clickTrader(Peer peer) {
            HuntInputFixtures.move(peer.player, LobbyPlanFixtures.model(server, dev.rushorrot.core.lobby.plan.LobbyFunction.TRADER).add(0, 0, 2));
            dev.rushorrot.lobby.LobbyInteractions.tick(server);
            var ids = dev.rushorrot.lobby.LobbyInteractions.get(server).orElseThrow().roleModels().view(peer.player);
            HuntInputFixtures.click(peer.player, ids.get(dev.rushorrot.core.lobby.plan.LobbyFunction.TRADER).getFirst(), net.minecraft.world.InteractionHand.MAIN_HAND);
        }
        /** The first right click of the round tells the witch's guide in a native dialog instead of trading. */
        void meetWitch() {
            var p = monster.participant();
            test.assertFalse(p.merchant().seen(MerchantRecord.Memo.WITCH_GUIDE), "Nobody has read the guide before the round's first visit");
            test.assertTrue(p.wallet().coins() == 0 && p.wallet().dues().starterCoins() > 0,
                    "The first transformation leaves the starter coins waiting at the witch: " + p.wallet().dues());
            clickWitch();
            test.assertFalse(dev.rushorrot.lobby.MonsterShop.isShop(monster.player), "The first visit shows the guide, not the shop");
            var view = MerchantTalkFixtures.open(this, monster.player, "The first visit");
            test.assertValueEqual(view.talk().title(), dev.rushorrot.core.lobby.WitchTalk.GUIDE_TITLE, "Her guide");
            test.assertTrue(MerchantTalkFixtures.lastTitle(monster).contains("女巫的碎碎念（1/" + view.talk().pages().size() + "）"),
                    "Its first page is sent, numbered: " + MerchantTalkFixtures.lastTitle(monster));
        }
        /** The coin fund the guide hands over, claimed on its page: monster coins, by the stars the human died with. */
        int fund;
        void claimFundInGuide() {
            var view = MerchantTalkFixtures.open(this, monster.player, "The guide");
            var pages = view.talk().pages();
            int at = 0;
            while (at < pages.size() && pages.get(at).payout().isEmpty()) at++;
            test.assertTrue(at > 0 && at == pages.size() - 2, "The fund's page comes just before the last");
            var payout = pages.get(at).payout().orElseThrow();
            fund = payout.amount();
            test.assertTrue(payout.claim() == Claim.STARTER_FUND && fund == monster.participant().wallet().dues().starterCoins(),
                    "The page hands over the waiting fund: " + payout);
            // A button of a page that is not on screen (an older dialog, a client making one up) is not answered.
            MerchantTalkFixtures.click(monster.player, "do/" + (pages.size() - 1));
            MerchantTalkFixtures.click(monster.player, "claim/" + at);
            MerchantTalkFixtures.click(monster.player, "page/" + at);
            var still = MerchantTalkFixtures.open(this, monster.player, "After buttons of other pages");
            test.assertTrue(still.page() == 0 && !still.claiming() && !dev.rushorrot.lobby.MonsterShop.isShop(monster.player),
                    "Only the page on screen is answered: page " + still.page());
            for (int i = 0; i < at; i++) MerchantTalkFixtures.click(monster.player, "do/" + i);
            test.assertTrue(MerchantTalkFixtures.lastTitle(monster).contains("（" + (at + 1) + "/"), "Paged to the fund");
            MerchantTalkFixtures.click(monster.player, "claim/" + at);
        }
        /** Claimed, the guide turns to its last page, whose button opens her shop. */
        void shopAfterGuide() {
            var view = MerchantTalkFixtures.open(this, monster.player, "After the claim");
            int last = view.talk().pages().size() - 1;
            test.assertValueEqual(view.page(), last, "The claim turns to the last page");
            test.assertTrue(MerchantTalkFixtures.lastTitle(monster).contains("（" + (last + 1) + "/" + (last + 1) + "）"), "Its last page is sent");
            MerchantTalkFixtures.click(monster.player, "do/" + last);
            test.assertTrue(dev.rushorrot.lobby.MonsterShop.isShop(monster.player), "The last button opens her shop");
            test.assertTrue(dev.rushorrot.lobby.MerchantDialog.view(monster.player).isEmpty(), "The talk is over");
            monster.player.closeContainer();
        }
        void buyAdultEggFromWitch() {
            dev.rushorrot.lobby.CampKit.tick(server);
            test.assertValueEqual(fund, 8, "A one-star death's fund just covers an adult egg (docs/plan/怪物盲盒.md)");
            test.assertValueEqual(coins(), 8, "The camp projects the coin balance as native amethyst shards");
            clickWitch();
            test.assertTrue(dev.rushorrot.lobby.MonsterShop.isShop(monster.player), "Nothing left to claim: right-clicking her opens the shop at once");
            var menu = monster.player.containerMenu;
            var offers = ((net.minecraft.world.inventory.MerchantMenu) menu).getOffers();
            var names = offers.stream().map(offer -> offer.getResult().getHoverName().getString()).toList();
            var totem = offers.getFirst();
            String totemLore = String.join("\n", totem.getResult().getOrDefault(net.minecraft.core.component.DataComponents.LORE,
                    net.minecraft.world.item.component.ItemLore.EMPTY).lines().stream().map(Component::getString).toList());
            test.assertTrue(totem.getResult().is(Items.TOTEM_OF_UNDYING) && totem.isOutOfStock()
                            && totemLore.contains("怪物币才可以兑换这个哦") && totemLore.contains("女巫这还没有命运图腾")
                            && totemLore.contains("换到后可以在复生祭坛复生"),
                    "Her totem leads the shelf, struck out with every reason that holds: " + totemLore);
            test.assertTrue(totem.getCostA().is(Items.AMETHYST_SHARD) && totem.getCostA().getCount() == TotemTrade.PRICE,
                    "It costs one monster coin");
            test.assertTrue(names.subList(1, 4).equals(java.util.List.of("拘魂袋升阶", "拘魂袋扩容", "成年僵尸刷怪蛋")),
                    "The zombie's goods follow, its soulcatcher upgrades first: " + names);
            test.assertValueEqual(offers.get(2).getResult().getCount(),
                    dev.rushorrot.core.round.MonsterCoins.soulcatcherCapacity(round().rules(), 1),
                    "The enlargement's bundle counts the capacity it buys");
            // The isolated camp body may still select an offer; vanilla moves the projected coins into the payment slot.
            monster.player.connection.handleSelectTrade(new net.minecraft.network.protocol.game.ServerboundSelectTradePacket(
                    names.indexOf("成年僵尸刷怪蛋")));
            test.assertTrue(dev.rushorrot.lobby.CampKit.isCoin(menu.getSlot(0).getItem()) && menu.getSlot(0).getItem().getCount() == 8,
                    "Selecting the adult egg offer pays with the projected coins");
            test.assertFalse(menu.getSlot(2).getItem().isEmpty(), "The native result slot shows the paid offer");
            monster.player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(),
                    (short) 2, (byte) 0, ContainerInput.PICKUP, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
            test.assertTrue(menu.getCarried().isEmpty(), "Taking the result commits a purchase instead of handing out an item");
        }
        void assertWitchPurchase() {
            var wallet = monster.participant().wallet();
            test.assertValueEqual(wallet.coins(), 0, "The egg cost exactly its first ladder price");
            test.assertValueEqual(wallet.emeralds(), 0, "Nothing is given back on paying (docs/plan/复生补给解锁与商人对话.md 3.6)");
            test.assertTrue(wallet.dues().spent() == 8 && monster.participant().merchant().totemSpend() == 8,
                    "The coins count towards the rebate and the totem's spending alike");
            test.assertTrue(monster.player.containerMenu.getSlot(0).getItem().isEmpty(), "Paid coins leave the payment slot");
            // The trading screen covers the action bar: a T1 answer waits under it and shows once it closes.
            var hints = dev.rushorrot.lobby.LobbyInteractions.get(server).orElseThrow().hints(monster.player);
            String refusal = "女巫：这笔交易现在做不了";
            dev.rushorrot.notice.Notices.hint(monster.player, refusal);
            test.assertFalse(hints.current(System.nanoTime() / 1_000_000).filter(refusal::equals).isPresent(),
                    "A line sent under the trading screen waits instead of fading unseen");
            monster.player.closeContainer();
            test.assertValueEqual(hints.current(System.nanoTime() / 1_000_000), java.util.Optional.of(refusal),
                    "Once the screen closes the waiting line takes the action bar");
            hints.clear("notice");
            dev.rushorrot.lobby.CampKit.tick(server);
            test.assertValueEqual(coins(), 0, "Closing the shop never returns spent coins");
            boolean projected = false;
            for (int i = 0; i < monster.player.getInventory().getContainerSize(); i++)
                projected |= dev.rushorrot.lobby.CampKit.is(monster.player.getInventory().getItem(i))
                        && monster.player.getInventory().getItem(i).is(Items.ZOMBIE_SPAWN_EGG);
            test.assertTrue(projected, "The paid order is shown in the camp backpack");
        }
        /** The emeralds the trader owes for the first death, claimed in his guide. */
        int gift;
        /** The first right click on the wandering trader tells his guide, whose second page hands the emeralds over. */
        void meetTrader() {
            gift = monster.participant().wallet().dues().starterEmeralds();
            test.assertTrue(gift > 0 && monster.participant().wallet().emeralds() == 0, "The death's emeralds wait at the trader");
            clickTrader(monster);
            test.assertFalse(dev.rushorrot.lobby.TraderShop.isShop(monster.player), "The first visit shows his guide, not his shelf");
            var view = MerchantTalkFixtures.open(this, monster.player, "The trader's first visit");
            test.assertValueEqual(view.talk().title(), dev.rushorrot.core.lobby.TraderTalk.GUIDE_TITLE, "His guide");
            test.assertTrue(view.talk().pages().stream().anyMatch(page -> page.payout().filter(payout ->
                    payout.claim() == Claim.DEATH_EMERALDS && payout.amount() == gift).isPresent()), "It hands over the death's emeralds");
        }
        /** Claimed, his guide ends on his shelf: the 要塞指针 first, no totem any more. */
        void assertTraderGift() {
            var p = monster.participant();
            test.assertTrue(p.wallet().emeralds() == gift && p.wallet().dues().starterEmeralds() == 0
                    && p.merchant().seen(MerchantRecord.Memo.TRADER_GUIDE), "The gift is paid and his guide is read");
            test.assertTrue(dev.rushorrot.lobby.TraderShop.isShop(monster.player), "The guide's last button opens his shelf");
            var offers = ((net.minecraft.world.inventory.MerchantMenu) monster.player.containerMenu).getOffers();
            test.assertTrue(offers.stream().noneMatch(offer -> offer.getResult().is(Items.TOTEM_OF_UNDYING))
                    && offers.getFirst().getResult().is(Items.COMPASS), "His shelf has no totem and leads with the 要塞指针");
            monster.player.closeContainer();
        }
        int coins() {
            int count = 0;
            for (int i = 0; i < monster.player.getInventory().getContainerSize(); i++)
                if (dev.rushorrot.lobby.CampKit.isCoin(monster.player.getInventory().getItem(i))) count += monster.player.getInventory().getItem(i).getCount();
            return count;
        }
        void equipWorldSword() {
            worldGearDrops = new AABB(monster.player.blockPosition()).inflate(6);
            var sword = new ItemEntity(level, monster.player.getX(), monster.player.getY(), monster.player.getZ(), new ItemStack(Items.DIAMOND_SWORD));
            sword.setNoPickUpDelay(); level.addFreshEntity(sword); sword.playerTouch(monster.player);
            test.assertTrue(sword.isRemoved(), "A formal zombie automatically equips the world weapon through the native pickup hook");
            for (int i=0;i<36;i++) if(monster.player.getInventory().getItem(i).is(Items.DIAMOND_SWORD)) monster.player.getInventory().setSelectedSlot(i);
            MonsterRoles.repairLoadout(monster.player);
            test.assertTrue(MonsterRoles.actualEquipment(monster.player, EquipmentSlot.MAINHAND).is(Items.DIAMOND_SWORD), "Selecting the picked-up world weapon equips the native model");
            test.assertValueEqual(worldSwords(), 0, "Exactly one sword transfers from the world into the monster body");
        }
        void spawnEgg(int slot, int dx) {
            monster.player.getInventory().setSelectedSlot(slot);
            var floor = monster.player.blockPosition().offset(dx,-1,0);
            level.setBlockAndUpdate(floor,Blocks.SMOOTH_STONE.defaultBlockState());
            for(int y=1;y<=3;y++) level.setBlockAndUpdate(floor.above(y),Blocks.AIR.defaultBlockState());
            var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(floor).add(0,.5,0),Direction.UP,floor,false);
            int before = monster.player.getInventory().getItem(slot).getCount();
            test.assertTrue(dev.rushorrot.monster.MonsterCompanions.useOn(monster.player,net.minecraft.world.InteractionHand.MAIN_HAND,hit), "Bound egg spawns at a safe block");
            test.assertValueEqual(monster.player.getInventory().getItem(slot).getCount(), before - 1, "Successful egg use consumes exactly one charge");
        }
        /** Every loose item left in the arena: the cycles must not inherit what earlier steps dropped. */
        void clearArenaLoot() {
            level.getEntitiesOfClass(ItemEntity.class, new AABB(BlockPos.containing(anchor)).inflate(150)).forEach(ItemEntity::discard);
            humanDropEntities.clear();
        }
        /** World loot the monster left behind stays on the floor: no body picks it up again. */
        void pinWorldGear() {
            level.getEntitiesOfClass(ItemEntity.class, worldGearDrops).forEach(ItemEntity::setNeverPickUp);
        }
        int worldSwords() {
            return level.getEntitiesOfClass(ItemEntity.class, worldGearDrops).stream().map(ItemEntity::getItem)
                    .filter(stack -> stack.is(Items.DIAMOND_SWORD)).mapToInt(ItemStack::getCount).sum();
        }
        int summons() {
            return level.getEntitiesOfClass(Zombie.class, new AABB(BlockPos.containing(anchor)).inflate(150)).stream()
                    .filter(child -> child.isAlive() && monster.profile.id().equals(MonsterRoles.summonOwner(child))).mapToInt(child -> 1).sum();
        }
        /** A skeleton whose bow has no reserve arrows stocks none and carries no reserve arrow. */
        void assertNoArrowReserve() {
            test.assertTrue(monster.participant().arrowReserve().isEmpty(), "A skeleton without the skill stocks no reserve arrows");
            test.assertFalse(dev.rushorrot.monster.MonsterReserveArrow.is(monster.player,
                    monster.player.getInventory().getItem(dev.rushorrot.monster.MonsterReserveArrow.SLOT)), "Nor carries their item");
        }
        /** Runs under the production protection binding: the camp is sealed, yet the mod's own glass swap must land. */
        void assertAltarBeam() {
            var lobby = LobbyWorld.open(server);
            test.assertTrue(ProtectionRuntime.protectedLevel(lobby.holdingLevel()), "The camp is protected by the production binding");
            var glass = LobbyPlanFixtures.altarGlass(server);
            test.assertTrue(lobby.holdingLevel().getBlockState(glass).is(Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.YELLOW)),
                    "A running hardcore round lights the altar beam: " + lobby.holdingLevel().getBlockState(glass));
            test.assertFalse(lobby.holdingLevel().setBlock(glass, Blocks.STONE.defaultBlockState(), 3), "Foreign writes stay refused outside ownedWrite");
            lobby.altarLit(false);
            test.assertTrue(lobby.holdingLevel().getBlockState(glass).is(Blocks.TINTED_GLASS), "Darkening the altar restores tinted glass");
            dev.rushorrot.lobby.RevivalAltar.tick(server, round(), session);
            test.assertTrue(lobby.holdingLevel().getBlockState(glass).is(Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.YELLOW)), "The altar tick relights it");
            test.assertTrue(lobby.holdingLevel().destroyBlock(glass, false) == false && lobby.holdingLevel().getBlockState(glass).is(Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.YELLOW)),
                    "Owned writes never open destroyBlock");
        }
        void assertLobby(boolean replaced) {
            monster.player = monster.current();
            test.assertTrue(monster.player != null && monster.player.isAlive() && monster.player.level() == LobbyWorld.open(server).holdingLevel()
                    && PlayerProfiles.isLocked(monster.player), "The authoritative native body is isolated in the real lobby");
            test.assertTrue(PlayerProfiles.canMoveInLobby(monster.player), "Verified monster standby may move without competition admission");
            test.assertValueEqual(monster.player.gameMode.getGameModeForPlayer(), net.minecraft.world.level.GameType.ADVENTURE,
                    "Every returned monster body uses adventure mode");
            if (replaced) test.assertTrue(monster.player != dead, "Defeat must create a native replacement rather than heal the dead object");
            test.assertTrue(monster.player.connection.player == monster.player, "The native connection rebinds to the live lobby body");
            test.assertTrue(onlyCampProjections(monster.player), "No role controls or human death inventory enter the lobby");
            test.assertFalse(MonsterRoles.isMonster(monster.player), "Lobby has no active prototype role body");
            test.assertTrue(PlayerLocator.hideFrom(monster.player, target.player),
                    "Committed camp identity hides a monster even when the native body looks human");
            test.assertFalse(PlayerLocator.hideFrom(target.player, monster.player), "Camp monster retains permission to receive human locations");
            test.assertValueEqual(monster.player.getEnderChestInventory().getItem(0).getCount(), 6, "Same-round ender storage survives every sortie and native respawn");
            test.assertValueEqual(monster.participant().lifeSequence(), 1, "Monster outings never create a new human life");
            test.assertValueEqual(diamonds(), 3, "Exactly one human death drop set remains");
        }
        void ageReturnChannel() { ageReturnChannel(monster); }
        void ageReturnChannel(Peer peer) {
            try {
                Object binding = binding();
                var channelsField = binding.getClass().getDeclaredField("channels"); channelsField.setAccessible(true);
                @SuppressWarnings("unchecked") var channels = (Map<UUID, Object>) channelsField.get(binding);
                Object old = channels.get(peer.profile.id());
                test.assertTrue(old != null, "The production command created a channel before fixture clock adjustment");
                var constructor = old.getClass().getDeclaredConstructors()[0]; constructor.setAccessible(true);
                var p = peer.participant();
                channels.put(peer.profile.id(), constructor.newInstance(peer.player, peer.player.level(),
                        System.nanoTime() - TimeUnit.SECONDS.toNanos(6), p.lifeSequence(), p.monsterDeploymentSequence(), false));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        Object binding() throws ReflectiveOperationException {
            var field = LobbyRuntime.class.getDeclaredField("BINDINGS"); field.setAccessible(true);
            return ((Map<?, ?>) field.get(null)).get(server);
        }
        int diamonds() {
            // Native loot can drift beyond the original five-block death-query box.
            // Count the whole private arena; UUID visibility separately proves the original drops survive.
            int count = level.getEntitiesOfClass(ItemEntity.class, humanDrops.inflate(128)).stream().map(ItemEntity::getItem)
                    .filter(stack -> stack.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum();
            if (count != 3 && !humanDropEntities.isEmpty()) {
                System.out.println("Lobby loot conservation diagnostics: " + lootDiagnostic());
            }
            return count;
        }
        /** Entity section reload is asynchronous after a native player changes dimension. Counts are asserted separately. */
        boolean originalLootVisible() {
            if (humanDropEntities.isEmpty()) return true;
            boolean visible = level.isPositionEntityTicking(BlockPos.containing(humanDrops.getCenter()))
                    && humanDropEntities.stream().allMatch(original -> level.getEntity(original.getUUID()) instanceof ItemEntity);
            if (visible) { lootUnavailableSince = -1; return true; }
            if (lootUnavailableSince < 0) {
                lootUnavailableSince = server.getTickCount();
                System.out.println("Lobby waiting for original loot section visibility: " + lootDiagnostic());
            }
            if (server.getTickCount() - lootUnavailableSince >= 200) {
                throw new IllegalStateException("Original death loot UUIDs must become visible in an entity-ticking chunk within 200 ticks: "
                        + lootDiagnostic() + ", runtime=" + RoundRuntime.status(server));
            }
            return false;
        }
        String lootDiagnostic() {
            return "sortie=" + monster.participant().monsterDeploymentSequence()
                    + ", bounds=" + humanDrops + ", ticking=" + level.isPositionEntityTicking(BlockPos.containing(humanDrops.getCenter()))
                    + ", chunk=" + lootChunk + ", entities=" + humanDropEntities.stream().map(item ->
                        "id=" + item.getUUID() + ",position=" + item.position() + ",removed=" + item.getRemovalReason()
                                + ",stack=" + item.getItem() + ",lookup=" + level.getEntity(item.getUUID())).toList();
        }
        void assertStored() {
            try (var store = new SqliteRoundStore(server.getWorldPath(LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE), "test", "test")) {
                var saved = RoundSnapshotCodec.decode(store.load(round().roundId()).orElseThrow().payload()).participants().get(monster.profile.id());
                test.assertValueEqual(saved.role(), ParticipantRole.MONSTER_LOBBY, "Real SQLite stores the returned lobby identity");
                test.assertValueEqual(saved.monsterRole(), MonsterRole.CREEPER, "Real SQLite retains role choice across reconnect");
                test.assertValueEqual(saved.monsterDeploymentSequence(), 4, "Real SQLite retains sortie label across reconnect");
                test.assertValueEqual(saved.lifeSequence(), 1, "Real SQLite never revives the human through a monster respawn");
                test.assertTrue(saved.arrowReserve().isEmpty(), "Real SQLite keeps no reserve arrows for a body in the camp");
                var record = store.participantRecord(round().roundId(), monster.profile.id()).orElseThrow();
                test.assertValueEqual(record.revivalCount(), 0, "Neither defeat nor reconnect consumes/grants a human revival");
            } catch (Exception error) { throw new IllegalStateException(error); }
        }
        <T> T service(String name, Class<T> type) {
            try {
                var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(null)).get(server));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            Peer(String name) {
                profile = new GameProfile(UUID.randomUUID(), name);
                client = new TestClient(server, profile);
            }
            Participant participant() { return round().participants().get(profile.id()); }
            ServerPlayer current() { return server.getPlayerList().getPlayer(profile.id()); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native UUID player-data load: " + profile.name()))
                        .thenExecute(() -> {
                            player = client.player(); client.acknowledge();
                            test.assertTrue(player.level() == LobbyWorld.open(server).holdingLevel() && PlayerProfiles.isLocked(player), "Native login starts in real profile quarantine");
                        }).thenWaitUntil(() -> await(profiles.isReady(profile.id(), round()), "Real profile journal ready: " + profile.name()));
            }
            void useReturn() { dev.rushorrot.lobby.LobbyRuntime.useReturn(player); }
            /** The native movement keys a vanilla client reports; channels read only these. */
            void keys(boolean forward) {
                player.connection.handlePlayerInput(new net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(
                        new net.minecraft.world.entity.player.Input(forward, false, false, false, false, false, false)));
            }
            void move(Vec3 position) { player.teleport(new TeleportTransition(level, position, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING)); client.acknowledge(); }
            void hunt(UUID target) { HuntInputFixtures.hunt(client, target); }
            void acknowledge() { client.acknowledge(); }
            void disconnect() {
                client.disconnect(Component.literal("Lobby native reconnect"));
                test.assertTrue(current() == null && !profiles.manages(player), "Native disconnect releases both PlayerList and the profile binding");
                player = client.player();
            }
        }
    }

    static boolean onlyCampProjections(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            // Revival totems, coins and paid orders are camp projections of the committed wallet, never possessions.
            if (!stack.isEmpty() && !RevivalTotems.is(stack) && !dev.rushorrot.lobby.CampKit.is(stack)) return false;
        }
        return true;
    }
    private static int compasses(net.minecraft.world.entity.player.Inventory inventory) {
        return (int) java.util.stream.IntStream.range(0, inventory.getContainerSize()).filter(i -> WaypointCompass.is(WaypointCompass.Kind.FALLEN, inventory.getItem(i))).count();
    }

    /** Item counts a body holds, 遗落之地 compasses aside. */
    private static java.util.Map<net.minecraft.world.item.Item, Integer> carried(net.minecraft.world.entity.player.Inventory inventory) {
        var counts = new java.util.HashMap<net.minecraft.world.item.Item, Integer>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (!stack.isEmpty() && WaypointCompass.kind(stack).isEmpty()) counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
        }
        return counts;
    }

    static int heldTotems(ServerPlayer player) {
        var inventory = player.getInventory();
        int count = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (RevivalTotems.is(inventory.getItem(slot))) count += inventory.getItem(slot).getCount();
        }
        return count;
    }
    static ItemEntity thrownTotem(ServerPlayer near) {
        return near.level().getEntitiesOfClass(ItemEntity.class, near.getBoundingBox().inflate(8)).stream()
                .filter(item -> RevivalTotems.is(item.getItem())).findFirst().orElse(null);
    }
    /** The real Q-key packet, which the camp refuses for a revival totem. */
    static void throwTotem(ServerPlayer player) {
        for (int slot = 0; slot < 9; slot++) if (RevivalTotems.is(player.getInventory().getItem(slot))) {
            player.connection.handleSetCarriedItem(new net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket(slot));
            if (player.getInventory().getSelectedSlot() != slot) throw new IllegalStateException("Camp rejected native hotbar selection");
            player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.DROP_ITEM, BlockPos.ZERO, Direction.DOWN));
            return;
        }
        throw new IllegalStateException("No revival totem on the hotbar");
    }
}
