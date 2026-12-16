package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeathBatchRevivalTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final UUID batch = UUID.randomUUID();
    private final Clock clock = new Clock();
    /** The default length of a rescue. */
    private static final long RESCUE_SECONDS = RoundEngine.rescueMillis(RulesConfig.defaults()) / 1_000;

    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void seconds(long value) { now += value * 1_000_000_000L; }
    }
    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }
    private Participant human(UUID id, boolean online) {
        return Participant.of(id, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = online; d.humanNanos = 100;
            d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
    }
    private Participant monster(boolean online, boolean entitled) {
        return Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = online; d.humanNanos = 70;
            d.joinedAtChallengeNanos = 20; d.lifeSequence = 1; d.revivalCharges = entitled ? 1 : 0;
            d.monsterDeploymentSequence = 3;
        });
    }
    /** Sends the camp monster out as sortie 4, hunting {@link #human}, and lands it. */
    private void deploy(RoundEngine engine) {
        TestHunts.deploy(engine, round, monster, 1, 3, human, t -> apply(engine, t));
    }
    private RoundEngine fixture(Participant... participants) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        for (var p : participants) players.put(p.id(), p);
        var stored = new RoundSnapshot(round, 1, 123, 0, RULES,
                RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 100, 0, players, true, false, null);
        var engine = RoundEngine.restore(stored, clock);
        for (var p : participants) if (p.online()) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }
    private CombatOrigin origin(UUID owner, ParticipantRole role, AttackKind kind) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(owner, role, 1, role.isMonster() ? 3 : 0),
                kind, switch (kind) {
                    case ARROW, TNT, END_CRYSTAL -> Optional.of(UUID.randomUUID());
                    default -> Optional.empty();
                }, List.of());
    }
    private CombatEvent lethal(UUID victim, CombatOrigin origin) {
        var source = Optional.ofNullable(origin);
        return new CombatEvent(round, UUID.randomUUID(), batch, 1, victim, source,
                CombatEvent.classify(round, source), "test:actual_lethal", Optional.empty(), Optional.empty(), 20, true, clock.now);
    }
    private RoundDeath death(RoundEngine engine, UUID victim, CombatOrigin origin) {
        var p = engine.view().participants().get(victim);
        return new RoundDeath(victim, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal(victim, origin)));
    }
    /** A death whose adapter dropped a revival totem named {@code token}. */
    private RoundDeath dropping(RoundEngine engine, UUID victim, CombatOrigin credit, UUID token) {
        var p = engine.view().participants().get(victim);
        return new RoundDeath(victim, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal(victim, credit)),
                Optional.ofNullable(credit), false, Optional.of(new TotemDropSpot(token, LooseTotemTest.PLACE)));
    }
    private RoundTransition batch(RoundEngine engine, RoundDeath... deaths) {
        return engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(deaths), null);
    }
    private RoundEngine rescue(boolean online) {
        var engine = fixture(human(human, true), monster(online, false));
        apply(engine, batch(engine, death(engine, human, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))));
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        return engine;
    }

    @Test void humanDirectKillsDropATotemAndNoLongerPayTheKillerForEverySupportedAttack() {
        for (var kind : List.of(AttackKind.MELEE, AttackKind.ARROW, AttackKind.BED,
                AttackKind.RESPAWN_ANCHOR, AttackKind.TNT, AttackKind.END_CRYSTAL)) {
            var engine = fixture(human(human, true).addRevivalCharges(2), human(other, true));
            var token = UUID.randomUUID();
            var victim = dropping(engine, other, origin(human, ParticipantRole.HUMAN_ACTIVE, kind), token);
            var transition = batch(engine, victim);
            assertTrue(engine.committed().looseTotems().isEmpty(), "Wait for durable commit");
            apply(engine, transition);
            assertEquals(2, engine.view().participants().get(human).revivalCharges(), kind.toString());
            assertEquals(new LooseTotem(other, 1, LooseTotem.Source.HUMAN, Optional.of(human), engine.view().challengeNanos(), LooseTotemTest.PLACE),
                    engine.view().looseTotems().get(token));
            assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(human).role());
            assertEquals(0, engine.view().participants().get(other).revivalCharges());
            assertFalse(engine.view().timingUncertain(), "Ordinary PvP drops are not administrator intervention");
            assertThrows(IllegalStateException.class, () -> batch(engine, victim));
            assertEquals(1, engine.view().looseTotems().size(), "No second drop on replay");
        }
    }

    @Test void humanExplosionMultikillDropsOnePerVictimAndAWipeLeavesNothing() {
        var survivor = UUID.randomUUID();
        var engine = fixture(human(human, true), human(other, true), human(monster, true), human(survivor, true));
        var explosion = origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.TNT);
        var self = UUID.randomUUID();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        apply(engine, batch(engine, dropping(engine, human, explosion, self), dropping(engine, other, explosion, first),
                dropping(engine, monster, explosion, second)));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertEquals(java.util.Set.of(self, first, second), engine.view().looseTotems().keySet(), "Every ended life releases one");
        assertEquals(LooseTotem.Source.UNCLAIMED, engine.view().looseTotems().get(self).source(), "The bomber's own death is a suicide");
        assertEquals(LooseTotem.Source.HUMAN, engine.view().looseTotems().get(first).source());
        assertEquals(0, engine.view().participants().get(human).revivalCharges(), "The bomber earns nothing either");
        // Without the survivor the same batch ends the round: nothing is registered and no charge exists.
        var wipe = fixture(human(human, true), human(other, true), human(monster, true));
        apply(wipe, batch(wipe, dropping(wipe, human, explosion, self), dropping(wipe, other, explosion, first),
                dropping(wipe, monster, explosion, second)));
        assertEquals(RoundPhase.SETTLING, wipe.view().phase());
        assertEquals("ALL_HUMANS_DEAD", wipe.view().result().reason());
        assertTrue(wipe.view().looseTotems().isEmpty());
        assertEquals(0, wipe.view().participants().get(human).revivalCharges());
    }

    @Test void humanKillsOfPlayerMonstersDoNotEarnCharges() {
        var engine = fixture(human(human, true), monster(true, false));
        deploy(engine);
        apply(engine, batch(engine, dropping(engine, monster, origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.MELEE),
                UUID.randomUUID())));
        assertEquals(0, engine.view().participants().get(human).revivalCharges());
        assertTrue(engine.view().looseTotems().isEmpty(), "A player monster's body drops no totem");
    }

    @Test void unknownEnvironmentStaleRoundAndMonsterOnlySourcesPayNoOneAndDropUnclaimed() {
        var oldRound = origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.ARROW);
        oldRound = new CombatOrigin(UUID.randomUUID(), oldRound.originId(), oldRound.actor(), oldRound.kind(),
                oldRound.directEntityId(), List.of());
        var sources = new java.util.ArrayList<CombatOrigin>();
        sources.add(null); // A fall or burn with no attributed hit in the kill-credit window.
        sources.add(oldRound);
        sources.add(origin(UUID.randomUUID(), ParticipantRole.HUMAN_ACTIVE, AttackKind.MELEE));
        sources.add(origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.SUMMON));
        sources.add(origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.CREEPER));
        sources.add(origin(human, ParticipantRole.MONSTER_DEPLOYED, AttackKind.ARROW));
        for (var source : sources) {
            var engine = fixture(human(human, true), human(other, true));
            var token = UUID.randomUUID();
            apply(engine, batch(engine, dropping(engine, other, source, token)));
            assertEquals(0, engine.view().participants().get(human).revivalCharges());
            assertEquals(LooseTotem.Source.UNCLAIMED, engine.view().looseTotems().get(token).source(), String.valueOf(source));
            assertEquals(Optional.empty(), engine.view().looseTotems().get(token).killer(), String.valueOf(source));
        }
    }

    /** The adapter's vanilla kill credit: an environmental death shortly after a player's hit. */
    private RoundDeath creditedDeath(RoundEngine engine, UUID victim, CombatOrigin lethal, CombatOrigin credit) {
        var p = engine.view().participants().get(victim);
        return new RoundDeath(victim, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal(victim, lethal)),
                Optional.ofNullable(credit), false);
    }

    /** docs/plan/持图腾阵亡的绿宝石补偿.md: the trader owes more to a totem holder whose belongings were not kept. */
    @Test void aTotemHolderWhoseBelongingsAreLostIsOwedMoreEmeralds() {
        var holder = Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100;
            d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; d.revivalCharges = 1;
        });
        // One totem lifts the one-star holder to three stars (docs/plan/命运图腾与下界要塞.md 2): it dies at three, owed
        // three stars' 88 emeralds, and 52 more for belongings lost; without the totem one star's 28.
        record Case(String name, boolean totem, boolean byMonster, CombatOrigin killer, int owed) {}
        var cases = List.of(
                new Case("natural death", true, false, null, 88 + 52),
                new Case("killed by a human", true, false, origin(other, ParticipantRole.HUMAN_ACTIVE, AttackKind.MELEE), 88 + 52),
                new Case("killed by a monster player", true, true, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.MELEE), 88),
                new Case("no totem", false, false, null, 28));
        for (var c : cases) {
            var engine = fixture(c.totem() ? holder : human(human, true), human(other, true), monster(true, false));
            if (c.byMonster()) deploy(engine);
            apply(engine, batch(engine, death(engine, human, c.killer())));
            var dead = engine.view().participants().get(human);
            assertEquals(c.totem(), dead.revivalEntitled(), c.name() + ": the holder keeps its totem");
            assertEquals(c.totem() ? 0 : 8, dead.wallet().dues().starterCoins(), c.name() + ": no fund for a holder");
            assertEquals(c.owed(), dead.wallet().dues().starterEmeralds(), c.name());
            assertEquals(c.totem() ? 3 : 1, dead.wallet().dues().stars(), c.name() + ": the stars it died with");
        }
    }

    @Test void fallsAndBurnsAfterAnAttributedHitCreditThatHumanOrMonster() {
        for (var attacker : List.of(origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.MELEE),
                origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.ARROW))) {
            var engine = fixture(human(human, true), human(other, true));
            var token = UUID.randomUUID();
            apply(engine, batch(engine, creditedDeath(engine, other, null, attacker).withDrop(new TotemDropSpot(token, LooseTotemTest.PLACE))));
            assertEquals(Optional.of(human), engine.view().looseTotems().get(token).killer(), attacker.kind().toString());
            assertEquals(0, engine.view().participants().get(human).revivalCharges(), attacker.kind().toString());
        }
        for (var kind : List.of(AttackKind.MELEE, AttackKind.SUMMON)) {
            var engine = fixture(human(human, true), human(other, true), monster(true, false));
            deploy(engine);
            apply(engine, batch(engine, creditedDeath(engine, other, null, origin(monster, ParticipantRole.MONSTER_DEPLOYED, kind))));
            assertEquals(1, engine.view().participants().get(monster).revivalCharges(), kind.toString());
            assertEquals(ParticipantRole.MONSTER_LOBBY, engine.view().participants().get(monster).role(), "The kill recalls the hunter");
        }
    }

    @Test void aCreatureLeftBehindStillPaysItsOwnerAfterTheOutingEnded() {
        // A soulcatcher creature keeps its owner's identity from the release; the owner has since died.
        var engine = fixture(human(human, true), human(other, true), monster(true, false));
        deploy(engine);
        // The release happens during this very outing: the identity is the deployed body's, not an older one.
        var deployed = engine.view().participants().get(monster);
        assertEquals(4, deployed.monsterDeploymentSequence(), "The fixture deploys a fresh sortie");
        var released = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(monster, ParticipantRole.MONSTER_DEPLOYED,
                deployed.lifeSequence(), deployed.monsterDeploymentSequence()), AttackKind.SUMMON, Optional.of(UUID.randomUUID()), List.of());
        apply(engine, batch(engine, death(engine, monster, origin(human, ParticipantRole.HUMAN_ACTIVE, AttackKind.MELEE))));
        var ended = engine.view().participants().get(monster);
        assertEquals(ParticipantRole.MONSTER_LOBBY, ended.role());
        assertEquals(deployed.monsterDeploymentSequence(), ended.monsterDeploymentSequence(), "The credited sortie is the one that just ended");
        apply(engine, batch(engine, creditedDeath(engine, other, null, released)));
        assertEquals(1, engine.view().participants().get(monster).revivalCharges());
    }

    @Test void theKillCreditNotTheLethalSourceDecidesTheReward() {
        // A lethal hit whose credit the adapter resolved to no one pays no one, whatever its own source.
        var engine = fixture(human(human, true), human(other, true), monster(true, false));
        deploy(engine);
        apply(engine, batch(engine, creditedDeath(engine, other, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON), null)));
        assertEquals(0, engine.view().participants().get(monster).revivalCharges());
        // An unattributed lethal hit after a human's blow within the window drops that human's spoils.
        var human = fixture(human(this.human, true), human(other, true));
        var token = UUID.randomUUID();
        apply(human, batch(human, creditedDeath(human, other, null, origin(this.human, ParticipantRole.HUMAN_ACTIVE, AttackKind.MELEE))
                .withDrop(new TotemDropSpot(token, LooseTotemTest.PLACE))));
        assertTrue(human.view().looseTotems().containsKey(token));
        // The victim's own earlier hit (vanilla: the last player was themself) earns nothing and drops unclaimed.
        var self = fixture(human(this.human, true), human(other, true));
        var own = UUID.randomUUID();
        apply(self, batch(self, creditedDeath(self, other, null, origin(other, ParticipantRole.HUMAN_ACTIVE, AttackKind.ARROW))
                .withDrop(new TotemDropSpot(own, LooseTotemTest.PLACE))));
        assertEquals(LooseTotem.Source.UNCLAIMED, self.view().looseTotems().get(own).source());
        assertEquals(0, self.view().participants().get(other).revivalCharges());
        assertEquals(0, self.view().participants().get(this.human).revivalCharges());
    }

    @Test void aHumanArrowDropsWhateverLifeItsOwnerIsOnNowAndPaysNoOne() {
        // Only the identity at the shot counts (plan 1.1): the owner's current life or sortie is irrelevant.
        var owner = human(human, true).addRevivalCharges(1).revive().withSession("Human", true);
        for (var actor : List.of(new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, 3, 0),
                new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, 2, 1))) {
            var source = new CombatOrigin(round, UUID.randomUUID(), actor, AttackKind.ARROW,
                    Optional.of(UUID.randomUUID()), List.of());
            var engine = fixture(owner, human(other, true));
            var token = UUID.randomUUID();
            apply(engine, batch(engine, dropping(engine, other, source, token)));
            assertTrue(engine.view().looseTotems().containsKey(token));
            assertEquals(0, engine.view().participants().get(human).revivalCharges());
        }
    }

    @Test void fullChargeBalanceDoesNotOverflowOrBlockAnActualDeath() {
        var engine = fixture(human(human, true), human(other, true),
                monster(true, false).addRevivalCharges(Integer.MAX_VALUE));
        apply(engine, batch(engine, death(engine, other, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))));
        assertEquals(Integer.MAX_VALUE, engine.view().participants().get(monster).revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, engine.view().participants().get(other).role());
    }

    @Test void adminCreditsStackConsumeOneAtATimeAndSurviveHumanDeathsAndCleanRestarts() {
        var engine = fixture(human(human, true), monster(true, true));
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 1, 2));
        assertEquals(3, engine.view().participants().get(monster).revivalCharges());
        assertTrue(engine.view().timingUncertain());
        for (int remaining = 2; remaining >= 0; remaining--) {
            var before = engine.view().participants().get(monster);
            apply(engine, engine.proposeRevival(UUID.randomUUID(), round, monster, before.lifeSequence(), 3));
            assertEquals(remaining, engine.view().participants().get(monster).revivalCharges());
            apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
            engine = RoundEngine.restore(RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed())), clock);
            apply(engine, engine.proposeOnline(UUID.randomUUID(), monster, "Monster", true));
            apply(engine, batch(engine, death(engine, monster, null)));
            assertEquals(remaining, engine.view().participants().get(monster).revivalCharges());
        }
        var exhausted = engine;
        int life = engine.view().participants().get(monster).lifeSequence();
        assertThrows(IllegalStateException.class, () -> exhausted.proposeRevival(UUID.randomUUID(), round, monster, life, 3));
    }

    @Test void adminCanPregrantOfflineHumanAndMonsterKillRewardAddsToExistingCredits() {
        var engine = fixture(human(human, false), human(other, true), monster(true, false));
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 3));
        apply(engine, batch(engine, new RoundDeath(human, 1, 0, Optional.empty())));
        assertEquals(3, engine.view().participants().get(human).revivalCharges());
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 0, 4));
        apply(engine, batch(engine, death(engine, other, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))));
        assertEquals(5, engine.view().participants().get(monster).revivalCharges());
        assertEquals(3, engine.view().participants().get(human).revivalCharges());
        apply(engine, engine.proposeAbort(UUID.randomUUID(), "end test"));
        assertTrue(engine.view().participants().values().stream().allMatch(p -> p.revivalCharges() == 0));
    }

    @Test void monsterKillsAddOneChargePerVictimAcrossBatches() {
        var third = UUID.randomUUID();
        var engine = fixture(human(human, true), human(other, true), human(third, true), monster(true, false));
        deploy(engine);
        for (var kind : List.of(AttackKind.MELEE, AttackKind.ARROW)) {
            var victim = kind == AttackKind.MELEE ? human : other;
            apply(engine, batch(engine, death(engine, victim, origin(monster, ParticipantRole.MONSTER_DEPLOYED, kind))));
            // The first kill already sends the hunter back; its arrow still in flight is credited too.
            assertEquals(ParticipantRole.MONSTER_LOBBY, engine.view().participants().get(monster).role());
        }
        assertEquals(2, engine.view().participants().get(monster).revivalCharges());
        apply(engine, batch(engine, death(engine, third, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))));
        assertEquals(3, engine.view().participants().get(monster).revivalCharges());
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
    }

    @Test void monsterHoldingARevivalMustUseTheAltarBeforeHuntingAgain() {
        var engine = fixture(human(human, true), monster(true, true));
        assertEquals(RoundEngine.REVIVAL_FIRST, assertThrows(IllegalStateException.class,
                () -> TestHunts.propose(engine, round, monster, 1, 3, human)).getMessage());
        assertFalse(engine.pending());
    }

    @Test void adminGrantRejectsStaleIdentityNonpositiveCountsAndOverflowWithoutPendingMutation() {
        var engine = fixture(human(human, true), monster(true, false));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 0, -1));
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), UUID.randomUUID(), monster, 1, 0, 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 2, 0, 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 1, 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, UUID.randomUUID(), 1, 0, 1));
        assertFalse(engine.pending());
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 0, Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, Integer.MAX_VALUE, 1));
        assertFalse(engine.pending());
    }

    @Test void adminGrantDoesNotExtendRescueAndCannotReopenExpiredOrCompletedRounds() {
        var engine = rescue(true);
        clock.seconds(21);
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 1, 3));
        assertEquals((RESCUE_SECONDS - 21) * 1_000, engine.view().remainingPhaseMillis());
        assertEquals(4, engine.view().participants().get(monster).revivalCharges());
        clock.seconds(RESCUE_SECONDS - 21);
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 4, 1));
        apply(engine, TestTicks.tick(engine));
        assertEquals(0, engine.view().participants().get(monster).revivalCharges());
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 0, 1));
    }

    @Test void selfExplosionMultikillAwardsOneChargePerVictimBeforeTestingLastHuman() {
        var engine = fixture(human(human, true), human(other, true), monster(true, false));
        deploy(engine);
        var explosion = origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.CREEPER);
        clock.seconds(2);
        var humanLethal = death(engine, human, explosion);
        var transition = batch(engine, humanLethal, death(engine, other, explosion), death(engine, monster, null));
        assertFalse(engine.view().participants().get(monster).revivalEntitled());
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        apply(engine, transition);
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        assertEquals(RESCUE_SECONDS * 1_000, engine.view().remainingPhaseMillis());
        var rewarded = engine.view().participants().get(monster);
        assertEquals(2, rewarded.revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, rewarded.role());
        assertEquals(0, rewarded.monsterCooldownNanos(), "Its own blast benches no one; the revival comes first anyway");
        assertTrue(engine.view().participants().get(human).role().isMonster());
        assertTrue(engine.view().participants().get(other).role().isMonster());
        assertThrows(IllegalStateException.class, () -> batch(engine, humanLethal));
    }

    @Test void offlineLobbySummonOwnerEarnsAndOfflineHumanTurnsTheLastDeathIntoAReconnectRescue() {
        var engine = fixture(human(human, true), human(other, false), monster(false, false));
        apply(engine, batch(engine, death(engine, human, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))));
        assertTrue(engine.view().participants().get(monster).revivalEntitled());
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        assertTrue(engine.view().awaitingReconnect());
        assertEquals(180_000, engine.view().remainingPhaseMillis());
        clock.seconds(180);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals("HUMANS_OFFLINE", engine.view().result().reason());
        assertFalse(engine.view().participants().get(monster).revivalEntitled());
    }

    @Test void noHumanAndNoEntitlementFails() {
        var engine = fixture(human(human, true));
        apply(engine, batch(engine, death(engine, human, null)));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals("ALL_HUMANS_DEAD", engine.view().result().reason());
        assertFailureDisplayUntilRotation(engine);
    }

    @Test void oldHumanArrowAndRevivedOwnerMonsterArrowCannotBankEntitlements() {
        var engine = fixture(human(human, true), monster(true, false));
        apply(engine, batch(engine, death(engine, human, origin(monster, ParticipantRole.HUMAN_ACTIVE, AttackKind.ARROW))));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertFalse(engine.view().participants().get(monster).revivalEntitled());
        var revivedOwner = fixture(human(human, true), human(monster, true));
        apply(revivedOwner, batch(revivedOwner, death(revivedOwner, human,
                origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.ARROW)), death(revivedOwner, monster, null)));
        assertEquals(RoundPhase.SETTLING, revivedOwner.view().phase());
        assertFalse(revivedOwner.view().participants().get(monster).revivalEntitled());
    }

    @Test void staleRoundOriginUnsupportedAttackAndUnadmittedOwnerNeverEarn() {
        var stale = origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.ARROW);
        stale = new CombatOrigin(UUID.randomUUID(), stale.originId(), stale.actor(), stale.kind(), stale.directEntityId(), List.of());
        for (var source : List.of(stale, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.BED),
                origin(UUID.randomUUID(), ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))) {
            var engine = fixture(human(human, true), monster(true, false));
            apply(engine, batch(engine, death(engine, human, source)));
            assertEquals(RoundPhase.SETTLING, engine.view().phase());
            assertFalse(engine.view().participants().get(monster).revivalEntitled());
        }
    }

    @Test void cooldownLobbyRevivalIsAtomicFreshProtectedLifeAndRetainsProgressAndSkillDeadlines() {
        var engine = rescue(true);
        var before = engine.view().participants().get(monster);
        // A monster holding a revival can only go to the altar (monsterHoldingARevivalMustUseTheAltarBeforeHuntingAgain);
        // here no living human is left to hunt anyway.
        assertThrows(IllegalStateException.class, () -> engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 4));
        var pending = engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3);
        assertEquals(ParticipantRole.MONSTER_LOBBY, engine.view().participants().get(monster).role());
        assertTrue(engine.view().participants().get(monster).revivalEntitled());
        assertThrows(IllegalStateException.class, () -> engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3));
        clock.seconds(75);
        assertThrows(IllegalStateException.class, () -> TestTicks.tick(engine));
        apply(engine, pending);
        var revived = engine.view().participants().get(monster);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, revived.role());
        assertEquals(2, revived.lifeSequence());
        assertFalse(revived.online());
        assertFalse(revived.revivalEntitled());
        assertEquals(before.humanNanos(), revived.humanNanos());
        assertEquals(before.joinedAtChallengeNanos(), revived.joinedAtChallengeNanos());
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertThrows(IllegalStateException.class, () -> engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3));
    }

    @Test void deadlineRejectsNewRequestsAndExpiryInvalidatesEvenOfflineEntitlement() {
        for (boolean online : List.of(true, false)) {
            var engine = rescue(online);
            clock.seconds(RESCUE_SECONDS);
            assertThrows(IllegalStateException.class, () -> TestJoins.admit(engine, other, "TooLate"));
            assertThrows(IllegalStateException.class, () -> engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3));
            apply(engine, TestTicks.tick(engine));
            assertEquals(RoundPhase.SETTLING, engine.view().phase());
            assertEquals("RESCUE_EXPIRED", engine.view().result().reason());
            assertFalse(engine.view().participants().get(monster).revivalEntitled());
            assertThrows(IllegalStateException.class, () -> engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3));
            assertFailureDisplayUntilRotation(engine);
        }
    }

    private void assertFailureDisplayUntilRotation(RoundEngine engine) {
        var result = engine.view().result();
        assertEquals(RoundResult.Kind.FAILED, result.kind());
        long challenge = engine.view().challengeNanos();
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        long display = engine.view().rules().failureDisplayMillis();
        assertEquals(display, engine.view().remainingPhaseMillis());
        clock.seconds(display / 1_000 - 1);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals(1_000, engine.view().remainingPhaseMillis());
        var tab = dev.rushorrot.core.record.RoundTab.from(engine.view(), 0, null);
        assertTrue(tab.header().contains("挑战失败"));
        assertFalse(tab.header().contains("庆祝"));
        clock.seconds(1);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.ROTATING, engine.view().phase());
        assertEquals(result, engine.view().result());
        assertEquals(challenge, engine.view().challengeNanos());
    }

    @Test void beforeDeadlineAcceptedRevivalWinsAndLaterTickCannotRaceThePendingWrite() {
        var engine = rescue(true);
        clock.seconds(RESCUE_SECONDS - 1);
        var revival = engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3);
        clock.seconds(5);
        assertThrows(IllegalStateException.class, () -> TestTicks.tick(engine));
        apply(engine, revival);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertNull(engine.view().result());
        assertEquals(PauseReason.NO_ONLINE_HUMANS, engine.view().pauseReason());
    }

    @Test void pendingCheckpointCannotFreezeTheLiveRescueAdmissionDeadline() {
        var engine = rescue(true);
        clock.seconds(RESCUE_SECONDS - 1);
        var checkpoint = engine.proposeCheckpoint(UUID.randomUUID(), false);
        assertFalse(engine.rescueExpiredAt(clock.now));
        assertFalse(engine.rescueExpiredAt(clock.now - 1));
        clock.seconds(1);
        assertEquals(1_000, engine.view().remainingPhaseMillis(), "The public pending view remains frozen");
        assertTrue(engine.rescueExpiredAt(clock.now), "Native admission independently closes exactly at the deadline");
        clock.seconds(2);
        assertTrue(engine.rescueExpiredAt(clock.now));
        apply(engine, checkpoint);
        assertTrue(engine.rescueExpiredAt(clock.now));
        var expiry = TestTicks.tick(engine);
        assertTrue(engine.rescueExpiredAt(clock.now), "The pending expiry write must keep late damage sealed");
        apply(engine, expiry);
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
    }

    @Test void acceptedRevivalCancelsLiveRescueDeadlineThroughoutItsPendingWrite() {
        var engine = rescue(true);
        clock.seconds(RESCUE_SECONDS - 1);
        var revival = engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3);
        clock.seconds(5);
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "The public pending view still shows the prior identity");
        assertFalse(engine.rescueExpiredAt(clock.now), "Already accepted revival takes priority over later expiry");
        apply(engine, revival);
        assertFalse(engine.rescueExpiredAt(clock.now));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
    }

    @Test void completionAcceptedBeforeRescueDeadlineWinsButAnUnacceptedLateDragonCannot() {
        var timely = rescue(true);
        clock.seconds(RESCUE_SECONDS - 1);
        var completed = new RoundResult(RoundResult.Kind.COMPLETED, human, "FIRST_DRAGON_HUMAN_FINAL_HIT");
        var terminal = timely.proposeDeathBatch(UUID.randomUUID(), round, List.of(), completed);
        clock.seconds(3);
        apply(timely, terminal);
        assertEquals(completed, timely.view().result());

        var late = rescue(true);
        clock.seconds(RESCUE_SECONDS);
        assertTrue(late.rescueExpiredAt(clock.now));
        assertThrows(IllegalStateException.class, () -> late.proposeDeathBatch(UUID.randomUUID(), round, List.of(), completed));
        assertFalse(late.pending());
        apply(late, TestTicks.tick(late));
        assertEquals(RoundResult.Kind.FAILED, late.view().result().kind());
        assertEquals("RESCUE_EXPIRED", late.view().result().reason());
    }

    @Test void newHumanCancelsRescueAndAnotherWipeStartsANewWindow() {
        var engine = rescue(true);
        clock.seconds(RESCUE_SECONDS - 1);
        apply(engine, TestJoins.admit(engine, other, "Rescuer"));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), other, "Rescuer", true));
        clock.seconds(4);
        apply(engine, batch(engine, death(engine, other, null)));
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        assertEquals(RESCUE_SECONDS * 1_000, engine.view().remainingPhaseMillis());
    }

    @Test void reconnectAndRefusedHuntingNeverExtendRescue() {
        var engine = rescue(true);
        clock.seconds(20);
        assertTrue(engine.view().participants().get(monster).revivalEntitled());
        assertEquals((RESCUE_SECONDS - 20) * 1_000, engine.view().remainingPhaseMillis());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), monster, "Offline", false));
        clock.seconds(10);
        apply(engine, engine.proposeOnline(UUID.randomUUID(), monster, "Online", true));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, 3,
                MonsterRole.SKELETON));
        assertThrows(IllegalStateException.class, () -> TestHunts.propose(engine, round, monster, 1, 3, human));
        assertFalse(engine.pending());
        assertEquals((RESCUE_SECONDS - 30) * 1_000, engine.view().remainingPhaseMillis());
    }

    @Test void rescueCleanRestartFreezesRemainingAndChallengeTimeWhilePreservingQualifications() {
        var engine = rescue(true);
        clock.seconds(21);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        var saved = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        clock.seconds(100_000);
        var reopened = RoundEngine.restore(saved, clock);
        assertEquals(RoundPhase.RESCUE, reopened.view().phase());
        assertEquals((RESCUE_SECONDS - 21) * 1_000, reopened.view().remainingPhaseMillis());
        assertTrue(reopened.view().participants().get(monster).revivalEntitled());
        apply(reopened, reopened.proposeOnline(UUID.randomUUID(), monster, "Restored", true));
        clock.seconds(3);
        assertEquals((RESCUE_SECONDS - 24) * 1_000, reopened.view().remainingPhaseMillis());
        assertEquals(engine.committed().challengeNanos(), reopened.view().challengeNanos());
    }

    @Test void dragonCompletionWinsTheSameBatchAsLastHumanDeathAndClearsRewards() {
        var engine = fixture(human(human, true), monster(true, false));
        var completion = new RoundResult(RoundResult.Kind.COMPLETED, human, "FIRST_DRAGON_HUMAN_FINAL_HIT");
        var transition = engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(engine, human, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.SUMMON))), completion);
        assertEquals("DEATH_BATCH", transition.eventType());
        apply(engine, transition);
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals(completion, engine.view().result());
        assertEquals(90_000, engine.view().remainingPhaseMillis());
        assertTrue(engine.view().participants().get(human).role().isMonster());
        assertFalse(engine.view().participants().get(monster).revivalEntitled());
    }

    @Test void malformedBatchAndStaleLifeNeverLockEngineOrGrantPartialRewards() {
        var engine = fixture(human(human, true), monster(true, false));
        var valid = death(engine, human, origin(monster, ParticipantRole.MONSTER_DEPLOYED, AttackKind.MELEE));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(valid, valid), null));
        assertThrows(IllegalStateException.class, () -> engine.proposeDeathBatch(UUID.randomUUID(), UUID.randomUUID(), List.of(valid), null));
        assertThrows(IllegalStateException.class, () -> batch(engine, new RoundDeath(human, 2, 0, valid.cause())));
        assertFalse(engine.pending());
        assertFalse(engine.view().participants().get(monster).revivalEntitled());
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(human).role());
    }

    @Test void failedRevivalWriteRetainsQualificationAndRequiresRecovery() {
        var engine = rescue(true);
        var revival = engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3);
        assertTrue(engine.reject(revival, "injected SQLite failure"));
        assertEquals(RoundPhase.RECOVERY_REQUIRED, engine.view().phase());
        assertTrue(engine.committed().participants().get(monster).revivalEntitled());
        assertEquals(ParticipantRole.MONSTER_LOBBY, engine.committed().participants().get(monster).role());
        assertEquals(1, engine.committed().participants().get(monster).lifeSequence());
        assertFalse(engine.accept(revival));
    }
}
