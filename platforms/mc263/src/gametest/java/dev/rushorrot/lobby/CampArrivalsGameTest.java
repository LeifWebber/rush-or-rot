package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.hunt.PersonalHuntRequest;
import dev.rushorrot.core.lobby.ArrivalText;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.ClientLevelLoad;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EntityEvent;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Arrivals (docs/plan/猎杀成功与阵亡播报.md 3.2) on real fixture connections: the commits are the round engine's own, the
 * body checks scripted. Each test drives its own instance tick by tick within one step. The wording's every cell is
 * covered by {@code ArrivalTextTest}.
 */
public final class CampArrivalsGameTest {
    private static final AtomicInteger FIXTURES = new AtomicInteger();

    @GameTest(maxTicks = 200)
    public void aHuntWaitsForTheClientThenShowsItsTitleThirtyTicksLater(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            int before = f.round().participants().get(f.monster.id()).wallet().coins();
            f.unload(f.monster);
            f.kill(f.alice, true, false);
            f.ticks(40);
            f.silent(f.monster, "Nothing is told to a client on its loading screen");
            f.load(f.monster);
            f.ticks(1);
            test.assertValueEqual(f.sounds(f.monster, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE), 1L, "The sound plays with the first tick");
            test.assertValueEqual(f.round().participants().get(f.monster.id()).wallet().coins(), before, "A kill pays no head bounty");
            test.assertFalse(f.bar(f.monster).contains("怪物币"), "No coin line for the hunt: " + f.bar(f.monster));
            test.assertValueEqual(f.sounds(f.monster, SoundEvents.EXPERIENCE_ORB_PICKUP), 0L, "No coin chime");
            f.ticks(29);
            test.assertTrue(f.titles(f.monster).isEmpty(), "The head has the screen for thirty ticks");
            f.ticks(1);
            f.titled(f.monster, "猎杀成功", "通过击杀 " + f.alice.name() + " 获得了命运图腾");
            f.ticks(89);
            test.assertFalse(f.bar(f.monster).contains("祭坛"), "The altar waits for the title to fade");
            f.ticks(1);
            test.assertValueEqual(f.bar(f.monster), f.altarLine(), "Then the altar is pointed to");
            f.ticks(200);
            test.assertValueEqual(f.titles(f.monster).size(), 1, "Told once");
        });
    }

    @GameTest(maxTicks = 200)
    public void theHeadPopsForItsHunterAloneFromAnOffHandThatNeverChanges(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            var shield = new ItemStack(Items.SHIELD);
            f.monster.player().setItemSlot(EquipmentSlot.OFFHAND, shield);
            f.kill(f.alice, true, false);
            f.carol.clearPackets();
            f.ticks(1);
            var offhand = f.monster.packets(ClientboundSetPlayerInventoryPacket.class).stream()
                    .filter(packet -> packet.slot() == Inventory.SLOT_OFFHAND).toList();
            test.assertValueEqual(offhand.size(), 2, "Handed the head, then its own item again");
            var shown = offhand.getFirst().contents();
            test.assertTrue(shown.is(Items.PLAYER_HEAD) && shown.has(DataComponents.DEATH_PROTECTION)
                    && shown.get(DataComponents.PROFILE).partialProfile().id().equals(f.alice.id()), "The victim's head is what pops: " + shown);
            test.assertTrue(offhand.getLast().contents().is(Items.SHIELD) && f.monster.player().getOffhandItem() == shield,
                    "The off hand itself is untouched");
            var order = f.monster.packets().stream().map(packet -> packet instanceof ClientboundSetPlayerInventoryPacket ? "hand"
                    : packet instanceof ClientboundEntityEventPacket event && event.getEventId() == EntityEvent.PROTECTED_FROM_DEATH ? "pop"
                    : packet instanceof ClientboundStopSoundPacket ? "hush"
                    : packet instanceof ClientboundSoundPacket sound && sound.getSound().value() == SoundEvents.UI_TOAST_CHALLENGE_COMPLETE ? "chime"
                    : "").filter(step -> !step.isEmpty()).toList();
            test.assertValueEqual(order, List.of("hand", "pop", "hand", "hush", "chime"), "The native pop, its sound replaced");
            test.assertTrue(f.carol.packets(ClientboundEntityEventPacket.class).stream()
                    .noneMatch(event -> event.getEventId() == EntityEvent.PROTECTED_FROM_DEATH), "To others it would look like a totem saving the monster");
        });
    }

    @GameTest(maxTicks = 200)
    public void aMainHandThatWouldPopInsteadSkipsTheHeadOnly(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            f.monster.player().setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            f.kill(f.alice, true, false);
            f.ticks(31);
            test.assertTrue(f.monster.packets(ClientboundEntityEventPacket.class).stream()
                    .noneMatch(event -> event.getEventId() == EntityEvent.PROTECTED_FROM_DEATH), "The held totem must not pop");
            f.titled(f.monster, "猎杀成功", "通过击杀 " + f.alice.name() + " 获得了命运图腾");
        });
    }

    @GameTest(maxTicks = 200)
    public void killsThatWaitTogetherAreToldTogetherAndARevengeNamesThem(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            f.unload(f.monster);
            f.kill(f.alice, true, false);
            f.kill(f.bob, true, true);
            f.load(f.monster);
            f.ticks(31);
            f.titled(f.monster, "大仇得报", "通过击杀 " + f.alice.name() + " 等 2 人获得了 2 个命运图腾");
            f.ticks(200);
            test.assertValueEqual(f.titles(f.monster).size(), 1, "One title for both");
        });
    }

    @GameTest(maxTicks = 200)
    public void aHuntWithoutAHeadNamesItsVictimFromTheReport(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            f.arrivals.take(f.report(f.alice, f.monsterHit(), false, false));
            f.commit(f.death(f.alice, f.monsterHit()));
            f.ticks(31);
            f.titled(f.monster, "猎杀成功", "通过击杀 " + f.alice.name() + " 获得了命运图腾");
        });
    }

    @GameTest(maxTicks = 200)
    public void aDefeatWithoutAKillHasNoTitle(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            f.commit(f.death(f.monster, null));
            f.ticks(200);
            test.assertTrue(f.titles(f.monster).isEmpty(), "A defeat alone shows no title");
            test.assertTrue(f.bar(f.monster).startsWith("你在出击中倒下"), "Only the action bar tells it: " + f.bar(f.monster));
        });
    }

    @GameTest(maxTicks = 200)
    public void aMutualKillIsToldAsAHunt(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            f.arrivals.take(f.report(f.alice, f.monsterHit(), true, false));
            f.commit(f.death(f.alice, f.monsterHit()).withTrophy(f.head(f.alice)), f.death(f.monster, null));
            f.ticks(31);
            f.titled(f.monster, "猎杀成功", "通过击杀 " + f.alice.name() + " 获得了命运图腾");
            test.assertFalse(f.bar(f.monster).contains("倒下"), "The kill replaces the defeat");
        });
    }

    @GameTest(maxTicks = 200)
    public void aForcedOutTotemIsTitledAtOnce(GameTestHelper test) {
        play(test, f -> {
            f.accept(f.engine.proposeAdminGrantRevival(UUID.randomUUID(), f.id, f.alice.id(), 1, 0, 1));
            f.deploy();
            f.accept(f.engine.proposeTotemSave(UUID.randomUUID(), f.id, f.alice.id(), 1, Optional.of(f.monsterHit()), Optional.empty()));
            f.ticks(1);
            f.titled(f.monster, "夺得图腾", "你夺得了 " + f.alice.name() + " 的命运图腾");
            test.assertValueEqual(f.sounds(f.monster, SoundEvents.PLAYER_LEVELUP), 1L, "A seized totem sounds like a level");
            test.assertFalse(f.bar(f.monster).contains("怪物币"), "A totem forced out pays no coins: " + f.bar(f.monster));
        });
    }

    @GameTest(maxTicks = 200)
    public void aHumanGrantedATotemIsToldItsBlessingAndTheRise(GameTestHelper test) {
        play(test, f -> {
            int before = dev.rushorrot.core.round.Bounty.stars(f.round().rules(), f.round().participants().get(f.alice.id()));
            f.accept(f.engine.proposeAdminGrantRevival(UUID.randomUUID(), f.id, f.alice.id(), 1, 0, 1));
            int after = dev.rushorrot.core.round.Bounty.stars(f.round().rules(), f.round().participants().get(f.alice.id()));
            test.assertTrue(after > before, "One totem raises Alice's bounty: " + before + " -> " + after);
            test.assertValueEqual(f.bar(f.alice), "命运图腾开始护佑你 · 悬赏升至 " + dev.rushorrot.core.round.Bounty.starText(after),
                    "An administrator's grant reads as a pickup does");
        });
    }

    @GameTest(maxTicks = 200)
    public void aHumanReadsWhoEndedItsLife(GameTestHelper test) {
        play(test, f -> {
            f.unload(f.alice);
            f.kill(f.alice, true, false);
            f.ticks(40);
            f.silent(f.alice, "A dead human reads nothing on the death or loading screen");
            f.load(f.alice);
            f.ticks(1);
            f.titled(f.alice, "你被猎杀了", "你的装备会在下一次复生保留");
            test.assertValueEqual(f.sounds(f.alice, SoundEvents.SOUL_ESCAPE.value()), 1L, "A soul escapes, heard by itself alone");
            test.assertValueEqual(f.sounds(f.carol, SoundEvents.SOUL_ESCAPE.value()), 0L, "Nobody else hears it");
            // Alice died a two-star human without a totem: the witch calls her over in chat, where the fund waits.
            test.assertValueEqual(f.funds(f.alice), List.of(ArrivalText.WITCH_BECKONS), "The witch calls her over");
            var dues = f.round().participants().get(f.alice.id()).wallet().dues();
            test.assertTrue(dues.starterCoins() == 32 && dues.starterEmeralds() == 60, "Both wait by the stars she died with: " + dues);
            test.assertValueEqual(f.round().participants().get(f.alice.id()).wallet().coins(), 0, "Nothing is paid on arrival");
            test.assertValueEqual(f.round().participants().get(f.alice.id()).wallet().emeralds(), 0, "Nor any emerald");
            test.assertValueEqual(f.sounds(f.alice, SoundEvents.EXPERIENCE_ORB_PICKUP), 0L, "No coins, no chime");
            test.assertFalse(f.bar(f.alice).contains("怪物币"), "No coin line: " + f.bar(f.alice));
            test.assertTrue(f.funds(f.carol).isEmpty(), "Nobody else reads it: " + f.chat(f.carol));

            f.arrivals.take(f.report(f.bob, f.hit(f.carol, ParticipantRole.HUMAN_ACTIVE, 0), false, false));
            f.commit(f.death(f.bob, f.hit(f.carol, ParticipantRole.HUMAN_ACTIVE, 0)));
            f.ticks(1);
            f.titled(f.bob, "你被击杀了", f.carol.name() + " 击败了你 · 化身怪物复仇吧！");
            test.assertValueEqual(f.funds(f.bob), List.of(ArrivalText.WITCH_BECKONS), "A one-star fund waits too");
            test.assertValueEqual(f.round().participants().get(f.bob.id()).wallet().dues().starterCoins(), 8, "A one-star fund");

            f.arrivals.take(f.report(f.dave, null, false, false));
            f.commit(f.death(f.dave, null));
            f.ticks(1);
            f.titled(f.dave, "你阵亡了", "化身怪物开始猎杀吧！");
            f.ticks(200);
            test.assertFalse(f.bar(f.alice).contains("祭坛"), "Without a totem nobody is sent to the altar");
        });
    }

    @GameTest(maxTicks = 200)
    public void aHuntedHumanWithATotemIsPointedToTheAltarAfterItsTitle(GameTestHelper test) {
        play(test, f -> {
            f.accept(f.engine.proposeAdminGrantRevival(UUID.randomUUID(), f.id, f.alice.id(), 1, 0, 1));
            f.kill(f.alice, true, false);
            f.ticks(1);
            f.titled(f.alice, "你被猎杀了", "你的装备会在下一次复生保留");
            test.assertTrue(f.funds(f.alice).isEmpty(), "Dying with a totem leaves no fund at the witch, so she says nothing");
            f.ticks(90);
            test.assertValueEqual(f.bar(f.alice), f.altarLine(), "The altar follows the title");
        });
    }

    /** A totem in hand before the fund was claimed settles it at once, told in chat and never as a reward of the commit. */
    @GameTest(maxTicks = 200)
    public void aTotemSettlesTheWaitingFundInChat(GameTestHelper test) {
        play(test, f -> {
            f.arrivals.take(f.report(f.bob, null, false, false));
            f.commit(f.death(f.bob, null));
            f.ticks(1);
            var monster = f.round().participants().get(f.bob.id());
            int fund = monster.wallet().dues().starterCoins();
            test.assertTrue(fund > 0 && monster.wallet().coins() == 0, "The fund waits at the witch: " + monster.wallet().dues());
            int chimes = (int) f.sounds(f.bob, SoundEvents.EXPERIENCE_ORB_PICKUP);
            f.accept(f.engine.proposeAdminGrantRevival(UUID.randomUUID(), f.id, f.bob.id(), monster.lifeSequence(), 0, 1));
            var after = f.round().participants().get(f.bob.id());
            test.assertTrue(after.wallet().coins() == fund && after.wallet().dues().starterCoins() == 0, "The totem settles the fund");
            test.assertTrue(f.chat(f.bob).contains(Notices.format(ArrivalText.starterFundSettled(fund)).getString()),
                    "Told in chat at once: " + f.chat(f.bob));
            f.ticks(60);
            test.assertFalse(f.bar(f.bob).contains("怪物币"), "Not told again as coins the commit paid: " + f.bar(f.bob));
            test.assertValueEqual(f.sounds(f.bob, SoundEvents.EXPERIENCE_ORB_PICKUP), (long) chimes, "No coin chime for it");
        });
    }

    @GameTest(maxTicks = 200)
    public void aRoundThatEndsTellsNobody(GameTestHelper test) {
        play(test, f -> {
            f.unload(f.alice);
            for (var human : List.of(f.alice, f.bob, f.carol, f.dave)) f.commit(f.death(human, null));
            test.assertTrue(f.round().result() != null, "The last human's death ends the round");
            f.load(f.alice);
            f.ticks(200);
            test.assertTrue(f.titles(f.alice).isEmpty(), "A death still waiting gives way to the round's own ending");
            test.assertTrue(f.titles(f.dave).isEmpty(), "So does the death that ended it");
        });
    }

    @GameTest(maxTicks = 200)
    public void aRescueStillTellsTheHunt(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            for (var human : List.of(f.bob, f.carol, f.dave)) f.commit(f.death(human, null));
            f.kill(f.alice, true, false);
            test.assertValueEqual(f.round().phase(), RoundPhase.RESCUE, "The kill leaves a rescue behind");
            f.ticks(31);
            f.titled(f.monster, "猎杀成功", "通过击杀 " + f.alice.name() + " 获得了命运图腾");
        });
    }

    /** The killer's own revival commits between the death and its batch: the engine gives it nothing, and nobody was hunted. */
    @GameTest(maxTicks = 200)
    public void aDeathIsWordedAsItsBatchCommitsNotAsItWasSeen(GameTestHelper test) {
        play(test, f -> {
            f.accept(f.engine.proposeAdminGrantRevival(UUID.randomUUID(), f.id, f.monster.id(), 1, 0, 1));
            // What its last sortie left behind kills Alice while the monster, back in camp, is still one.
            var hit = f.hit(f.monster, ParticipantRole.MONSTER_DEPLOYED, 3);
            test.assertTrue(TotemDrop.release(f.round(), f.alice.id(), Optional.of(hit)).orElseThrow() instanceof TotemDrop.Release.ToMonster,
                    "At the death it is a monster's kill");
            f.arrivals.take(f.report(f.alice, hit, false, false));
            f.accept(f.engine.proposeRevival(UUID.randomUUID(), f.id, f.monster.id(), 1, 3));
            f.commit(f.death(f.alice, hit).withTrophy(f.head(f.alice)));
            f.ticks(1);
            test.assertTrue(f.round().participants().get(f.monster.id()).trophies().held().isEmpty(), "A human takes no head");
            f.titled(f.alice, "你阵亡了", "化身怪物开始猎杀吧！");
        });
    }

    @GameTest(maxTicks = 200)
    public void leavingForgetsTheQueueAndANewLifeDropsIt(GameTestHelper test) {
        play(test, f -> {
            f.deploy();
            f.kill(f.alice, true, false);
            f.ticks(10);
            f.arrivals.disconnect(f.monster.player());
            f.ticks(200);
            test.assertTrue(f.titles(f.monster).isEmpty(), "A title still to come is not told after a reconnect");

            // A departure in mid-fight whose player is already back: the death was reported on another connection.
            f.arrivals.take(new CampArrivals.DeathReport(f.id, f.bob.id(), 1, Optional.of(f.monsterHit()), true, false,
                    f.carol.player().connection));
            f.commit(f.death(f.bob, f.monsterHit()).withTrophy(f.head(f.bob)));
            f.accept(f.engine.proposeRevival(UUID.randomUUID(), f.id, f.monster.id(), 1, 4));
            f.ticks(200);
            test.assertTrue(f.titles(f.bob).isEmpty(), "A departed victim reads no title");
            test.assertTrue(f.titles(f.monster).isEmpty(), "A revived hunter no longer reads its last life's kill");
        });
    }

    @GameTest(maxTicks = 200)
    public void aReportIsTakenOncePerLife(GameTestHelper test) {
        play(test, f -> {
            test.assertTrue(f.arrivals.take(f.report(f.alice, f.monsterHit(), true, false)), "The first report of a life is taken");
            test.assertFalse(f.arrivals.take(f.report(f.alice, null, false, false)), "A second capture of it never replaces the first");
        });
    }

    private static void play(GameTestHelper test, Consumer<Fixture> script) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(f.clients.stream().allMatch(c -> ClientLevelLoad.loaded(c.player())),
                "Every client has loaded")).thenExecute(() -> script.accept(f)).thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final UUID id = UUID.randomUUID();
        final List<TestClient> clients = new ArrayList<>();
        final TestClient monster, alice, bob, carol, dave;
        final RoundEngine engine;
        final CampArrivals arrivals;

        Fixture(GameTestHelper test) {
            this.test = test;
            monster = client("M"); alice = client("A"); bob = client("B"); carol = client("C"); dave = client("D");
            var players = new LinkedHashMap<UUID, Participant>();
            players.put(monster.id(), Participant.of(monster.id(), monster.name(), d -> {
                d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
                d.lifeSequence = 1; d.monsterDeploymentSequence = 3;
            }));
            for (var c : List.of(alice, bob, carol, dave))
                // Joined at the start: a human who came in mid-round would still be sheltered from hunts.
                players.put(c.id(), Participant.of(c.id(), c.name(), d -> {
                    d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
                    d.lifeSequence = 1;
                }));
            engine = RoundEngine.restore(new RoundSnapshot(id, 1, 9, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                    PauseReason.SERVER_STOPPED, 100, 0, players, true, false, null), () -> 0);
            for (var c : List.of(alice, bob, carol, dave, monster)) require(engine.accept(engine.proposeOnline(UUID.randomUUID(), c.id(), c.name(), true)));
            // Two stars: a one-star head is worth no coins.
            require(engine.accept(engine.proposeThreatMilestone(UUID.randomUUID(), id, alice.id(), 1, "minecraft:story/enter_the_end")));
            arrivals = new CampArrivals(test.getLevel().getServer(), new CampArrivals.Access() {
                @Override public Optional<RoundSnapshot> committed() { return Optional.of(engine.committed()); }
                @Override public boolean bodyReady(ServerPlayer player, Participant participant) { return true; }
            });
        }

        private TestClient client(String tag) {
            var client = new TestClient(test.getLevel().getServer(), new GameProfile(UUID.randomUUID(), "HRCamp" + tag + FIXTURES.getAndIncrement()));
            client.place(test.getLevel());
            clients.add(client);
            return client;
        }

        RoundSnapshot round() { return engine.committed(); }

        void accept(RoundTransition transition) {
            require(engine.accept(transition));
            arrivals.commit(transition.before(), transition.after(), transition.eventType());
        }
        void commit(RoundDeath... deaths) { accept(engine.proposeDeathBatch(UUID.randomUUID(), id, List.of(deaths), null)); }
        /** Sends the monster onto Alice, the human it then kills, and lands it, as a camp hunt does. */
        void deploy() {
            accept(engine.proposePersonalHunt(UUID.randomUUID(),
                    new PersonalHuntRequest(id, monster.id(), 1, 3, MonsterRole.ZOMBIE, alice.id(), 1), 3));
            accept(engine.proposeMonsterLanded(UUID.randomUUID(), id, monster.id(), 1, 4, 0));
        }

        /** The monster kills {@code victim}, head and report prepared as {@code RoundRuntime} does. */
        void kill(TestClient victim, boolean kept, boolean avenged) {
            require(arrivals.take(report(victim, monsterHit(), kept, avenged)));
            commit(death(victim, monsterHit()).withTrophy(head(victim)));
        }

        RoundDeath death(TestClient victim, CombatOrigin credit) {
            var p = round().participants().get(victim.id());
            return new RoundDeath(p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), Optional.empty(), Optional.ofNullable(credit), false);
        }
        CampArrivals.DeathReport report(TestClient victim, CombatOrigin credit, boolean kept, boolean avenged) {
            return new CampArrivals.DeathReport(id, victim.id(), 1, Optional.ofNullable(credit), kept, avenged,
                    victim.player().connection);
        }
        Trophy head(TestClient victim) {
            return new Trophy(UUID.randomUUID(), victim.id(), victim.name(), 1, "overworld", 100, "\"epitaph\"", "");
        }
        CombatOrigin monsterHit() { return hit(monster, ParticipantRole.MONSTER_DEPLOYED, round().participants().get(monster.id()).monsterDeploymentSequence()); }
        CombatOrigin hit(TestClient by, ParticipantRole role, int sortie) {
            return new CombatOrigin(id, UUID.randomUUID(), new CombatActor(by.id(), role, 1, sortie), AttackKind.MELEE, Optional.empty(), List.of());
        }

        void ticks(int count) { for (int i = 0; i < count; i++) arrivals.run(); }

        /** A level change is on its way: the client is on its loading screen until {@link #load}. */
        void unload(TestClient c) {
            ((ClientLevelLoad) c.player().connection).ror$levelChanged();
            c.clearPackets();
            test.assertFalse(ClientLevelLoad.loaded(c.player()), "On the loading screen");
        }
        void load(TestClient c) {
            int teleport = 1_000_000;
            ((ClientLevelLoad) c.player().connection).ror$teleportSent(teleport);
            c.acceptTeleport(teleport);
            c.reportLoaded();
            test.assertTrue(ClientLevelLoad.loaded(c.player()), "Through the loading screen");
        }

        List<String> titles(TestClient c) {
            return c.packets(ClientboundSetTitleTextPacket.class).stream().map(packet -> packet.text().getString()).toList();
        }
        void titled(TestClient c, String title, String subtitle) {
            test.assertTrue(!titles(c).isEmpty(), c.name() + " reads a title: " + title);
            test.assertValueEqual(titles(c).getLast(), title, "Title");
            test.assertValueEqual(c.packets(ClientboundSetSubtitleTextPacket.class).getLast().text().getString(), subtitle, "Subtitle");
        }
        /** Chat lines, the action bar's overlay lines aside. */
        List<String> chat(TestClient c) {
            return c.packets(ClientboundSystemChatPacket.class).stream().filter(packet -> !packet.overlay())
                    .map(packet -> packet.content().getString()).toList();
        }
        List<String> funds(TestClient c) { return chat(c).stream().filter(line -> line.startsWith("女巫：")).toList(); }
        long sounds(TestClient c, SoundEvent sound) {
            return c.packets(ClientboundSoundPacket.class).stream().filter(packet -> packet.getSound().value() == sound).count();
        }
        void silent(TestClient c, String message) {
            test.assertTrue(titles(c).isEmpty() && sounds(c, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE) == 0
                    && sounds(c, SoundEvents.SOUL_ESCAPE.value()) == 0 && sounds(c, SoundEvents.EXPERIENCE_ORB_PICKUP) == 0, message);
        }
        /** The action-bar line given last, whether or not another test's lobby router holds it. */
        /**
         * The line pointing a totem holder to the altar, worded for the altar the server has: none in this suite (the
         * neutral wording) unless another fixture's camp is up. Each wording is ArrivalTextTest's and StayTest's to check.
         */
        String altarLine() {
            return dev.rushorrot.core.lobby.ArrivalText.altar(dev.rushorrot.world.LobbyWorld.stay(alice.player().level().getServer(),
                    dev.rushorrot.core.lobby.plan.LobbyFunction.ALTAR_PAD), RevivalAltar.DWELL_TICKS / 20).replace("**", "");
        }
        String bar(TestClient c) {
            var router = LobbyInteractions.get(test.getLevel().getServer());
            if (router.isPresent()) return Notices.format(router.get().hints(c.player()).current(System.nanoTime() / 1_000_000).orElse("")).getString();
            var bars = c.packets(ClientboundSetActionBarTextPacket.class);
            return bars.isEmpty() ? "" : bars.getLast().text().getString();
        }
        void require(boolean condition) { test.assertTrue(condition, "Fixture step accepted"); }
        void close() { clients.forEach(TestClient::close); }
    }
}
