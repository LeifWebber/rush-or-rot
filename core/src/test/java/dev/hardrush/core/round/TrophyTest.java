package dev.hardrush.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.api.DamagePort.AttackKind;
import dev.hardrush.core.api.MonotonicClock;
import dev.hardrush.core.combat.CombatActor;
import dev.hardrush.core.combat.CombatEvent;
import dev.hardrush.core.combat.CombatOrigin;
import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.config.RulesConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/** The heads of hunted humans (docs/plan/猎杀成功与阵亡播报.md 2.2 and 2.4). */
class TrophyTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final RulesConfig COINLESS = RulesConfig.decode(RULES.encode().replaceAll("(?m)^combat\\.coin\\..*\n", ""));
    private static final UUID MONSTER = new UUID(1, 1), RIVAL = new UUID(1, 2);
    private static final UUID ALICE = new UUID(2, 1), BOB = new UUID(2, 2), CAROL = new UUID(2, 3);
    private final UUID round = UUID.randomUUID();
    private final UUID batch = UUID.randomUUID();
    private final Clock clock = new Clock();

    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
    }

    private static Trophy head(UUID id, UUID victim) {
        return new Trophy(id, victim, "Victim", 2, "nether", 1_000, "\"epitaph\"", "skin");
    }

    private static Trophy head(UUID victim) { return head(UUID.randomUUID(), victim); }

    private static List<Trophy> heads(int count) {
        var heads = new ArrayList<Trophy>();
        for (int i = 0; i < count; i++) heads.add(head(new UUID(9, i), ALICE));
        return heads;
    }

    private static Participant human(UUID id) {
        return new Participant(id, "Human", ParticipantRole.HUMAN_ACTIVE, true, false, 100, 50, 1, false);
    }

    private static Participant camp(UUID id, int charges) {
        return new Participant(id, "Monster", ParticipantRole.MONSTER_LOBBY, true, false,
                70, 20, 1, charges, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 3, Map.of());
    }

    private static Participant holding(Participant owner, Trophy... held) {
        return owner.withTrophies(new Trophies(List.of(held), 0, List.of()));
    }

    private RoundSnapshot snapshot(RulesConfig rules, Participant... participants) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        for (var p : participants) players.put(p.id(), p);
        return new RoundSnapshot(round, 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 100, 0,
                players, true, false, null);
    }

    private RoundEngine fixture(RulesConfig rules, Participant... participants) {
        var engine = RoundEngine.restore(snapshot(rules, participants), clock);
        for (var p : participants) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private RoundEngine fixture(Participant... participants) { return fixture(RULES, participants); }

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    private static Participant player(RoundEngine engine, UUID id) { return engine.view().participants().get(id); }

    private static List<Trophy> held(RoundEngine engine, UUID id) { return player(engine, id).trophies().held(); }

    private CombatOrigin origin(UUID owner, ParticipantRole role, int life, int sortie, AttackKind kind) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(owner, role, life, sortie), kind,
                kind == AttackKind.ARROW ? Optional.of(UUID.randomUUID()) : Optional.empty(), List.of());
    }

    private CombatOrigin monsterHit() { return origin(MONSTER, ParticipantRole.MONSTER_DEPLOYED, 1, 3, AttackKind.SUMMON); }

    private CombatOrigin humanHit(UUID id) { return origin(id, ParticipantRole.HUMAN_ACTIVE, 1, 0, AttackKind.MELEE); }

    private RoundDeath death(RoundEngine engine, UUID id, CombatOrigin credit) {
        var p = player(engine, id);
        var source = Optional.ofNullable(credit);
        var lethal = new CombatEvent(round, UUID.randomUUID(), batch, 1, id, source, CombatEvent.classify(round, source),
                "test:actual_lethal", Optional.empty(), Optional.empty(), 20, true, clock.now);
        return new RoundDeath(id, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal), source, false);
    }

    private void commit(RoundEngine engine, RoundDeath... deaths) {
        apply(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(deaths), null));
    }

    @Test void aMonsterKillByAnyDirectAttackGivesTheHeadWithTheTotemInOneCommit() {
        for (var kind : List.of(AttackKind.MELEE, AttackKind.ARROW, AttackKind.CREEPER, AttackKind.SUMMON)) {
            var engine = fixture(human(ALICE).withThreat(new HumanThreat(1, 9, java.util.Set.of())), human(BOB), camp(MONSTER, 0));
            int bounty = MonsterCoins.headBounty(RULES, Bounty.standing(RULES, engine.view().participants(), ALICE).stars());
            assertTrue(bounty > 0);
            var head = head(ALICE);
            var event = engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(
                    death(engine, ALICE, origin(MONSTER, ParticipantRole.MONSTER_DEPLOYED, 1, 3, kind)).withTrophy(head)), null);
            assertEquals(List.of(), engine.committed().participants().get(MONSTER).trophies().held());
            apply(engine, event);
            assertEquals(List.of(head), held(engine, MONSTER), kind.toString());
            assertEquals(1, player(engine, MONSTER).revivalCharges());
            assertEquals(bounty, player(engine, MONSTER).wallet().coins(), "The head's bounty is still paid");
        }
    }

    @Test void aHuntingMonsterIsSentHomeWithTheHeadAndAKillWithoutAPreparedHeadGivesOnlyTheTotem() {
        var engine = fixture(human(ALICE), human(BOB), human(CAROL), camp(MONSTER, 0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, MONSTER, 1, 3));
        var hit = origin(MONSTER, ParticipantRole.MONSTER_DEPLOYED, 1, 4, AttackKind.MELEE);
        var head = head(ALICE);
        commit(engine, death(engine, ALICE, hit).withTrophy(head));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, MONSTER).role());
        assertEquals(List.of(head), held(engine, MONSTER));
        commit(engine, death(engine, BOB, hit));
        assertEquals(List.of(head), held(engine, MONSTER));
        assertEquals(2, player(engine, MONSTER).revivalCharges());
    }

    @Test void theRecordsCountEachKillAMonsterTakesTheHeadForAndNoOther() {
        var engine = fixture(human(ALICE), human(BOB), human(CAROL), camp(MONSTER, 0));
        commit(engine, death(engine, ALICE, monsterHit()));
        var first = new MonsterKills(1, engine.committed().challengeNanos());
        assertEquals(first, player(engine, MONSTER).monsterKills());
        // A human's kill and an unclaimed death are nobody's monster kill.
        commit(engine, death(engine, BOB, humanHit(CAROL)));
        assertEquals(first, player(engine, MONSTER).monsterKills());
        assertEquals(MonsterKills.NONE, player(engine, CAROL).monsterKills());
        commit(engine, death(engine, CAROL, null));
        assertEquals(first, player(engine, MONSTER).monsterKills());
        // The tally is kept by the snapshot, and by a later identity of the same participant.
        assertEquals(engine.committed(), RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed())));
        assertEquals(first, player(engine, MONSTER).exitCompetition(ParticipantRole.WITHDRAWN).monsterKills());
        var normal = fixture(RULES.withMode(GameMode.NORMAL), human(ALICE), human(BOB), camp(MONSTER, 0));
        commit(normal, death(normal, ALICE, monsterHit()));
        assertEquals(MonsterKills.NONE, player(normal, MONSTER).monsterKills());
    }

    @Test void humanKillsAndNaturalDeathsGiveNoHead() {
        for (var credit : new CombatOrigin[] {humanHit(BOB), null}) {
            var engine = fixture(human(ALICE), human(BOB), camp(MONSTER, 0));
            commit(engine, death(engine, ALICE, credit).withTrophy(head(ALICE)));
            engine.view().participants().values().forEach(p -> assertEquals(Trophies.NONE, p.trophies()));
        }
        var normal = fixture(RULES.withMode(GameMode.NORMAL), human(ALICE), human(BOB), camp(MONSTER, 0));
        commit(normal, death(normal, ALICE, monsterHit()).withTrophy(head(ALICE)));
        assertEquals(Trophies.NONE, player(normal, MONSTER).trophies());
    }

    @Test void forcedOutPickedUpAndGrantedTotemsGiveNoHead() {
        var engine = fixture(human(ALICE).addRevivalCharges(1), human(BOB), camp(MONSTER, 0));
        apply(engine, engine.proposeTotemSave(UUID.randomUUID(), round, ALICE, 1, Optional.of(monsterHit()), Optional.empty()));
        assertEquals(1, player(engine, MONSTER).revivalCharges());
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, MONSTER, 1, 1, 1));
        assertEquals(2, player(engine, MONSTER).revivalCharges());
        assertEquals(Trophies.NONE, player(engine, MONSTER).trophies());

        var pickup = fixture(human(ALICE), human(BOB), camp(MONSTER, 0));
        apply(pickup, pickup.proposeMonsterDeploy(UUID.randomUUID(), round, MONSTER, 1, 3));
        var token = UUID.randomUUID();
        commit(pickup, death(pickup, ALICE, null).withDrop(new TotemDropSpot(token, LooseTotemTest.PLACE)).withTrophy(head(ALICE)));
        apply(pickup, pickup.proposeLooseTotemPickup(UUID.randomUUID(), round, token, MONSTER, 1, 4));
        assertEquals(1, player(pickup, MONSTER).revivalCharges());
        assertEquals(Trophies.NONE, player(pickup, MONSTER).trophies());
    }

    @Test void theEngineAloneDecidesWhoEarnedTheHead() {
        // The adapter prepared a head for a kill the monster no longer qualifies for when the batch commits.
        var engine = fixture(human(ALICE), human(BOB), camp(MONSTER, 0));
        var captured = death(engine, ALICE, monsterHit()).withTrophy(head(ALICE));
        assertEquals(Optional.of(new TotemDrop.Release.ToMonster(MONSTER)), TotemDrop.release(engine.view(), captured));
        apply(engine, engine.proposeParticipationExit(UUID.randomUUID(), round, MONSTER, ParticipantRole.MONSTER_LOBBY, 1, 3,
                ParticipantRole.WITHDRAWN));
        commit(engine, captured);
        engine.view().participants().values().forEach(p -> assertEquals(Trophies.NONE, p.trophies()));
        // Nor does a credit naming a later sortie than the current one count.
        var later = fixture(human(ALICE), human(BOB), camp(MONSTER, 0));
        commit(later, death(later, ALICE, origin(MONSTER, ParticipantRole.MONSTER_DEPLOYED, 1, 9, AttackKind.MELEE)).withTrophy(head(ALICE)));
        assertEquals(Trophies.NONE, player(later, MONSTER).trophies());
    }

    @Test void twoVictimsGiveTwoHeadsAndAKillerDyingInTheBatchStillGetsThem() {
        var engine = fixture(human(ALICE), human(BOB), human(CAROL), camp(MONSTER, 0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, MONSTER, 1, 3));
        var hit = origin(MONSTER, ParticipantRole.MONSTER_DEPLOYED, 1, 4, AttackKind.CREEPER);
        var first = head(ALICE);
        var second = head(BOB);
        commit(engine, death(engine, ALICE, hit).withTrophy(first), death(engine, MONSTER, hit),
                death(engine, BOB, hit).withTrophy(second));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, MONSTER).role());
        assertEquals(List.of(first, second), held(engine, MONSTER));
        assertEquals(2, player(engine, MONSTER).revivalCharges());
    }

    @Test void aRepeatedIdOrAFullRoundNeverFailsTheBatchAndStillPaysTheTotem() {
        var id = UUID.randomUUID();
        var engine = fixture(human(ALICE), human(BOB), human(CAROL), camp(MONSTER, 0));
        commit(engine, death(engine, ALICE, monsterHit()).withTrophy(head(id, ALICE)),
                death(engine, BOB, monsterHit()).withTrophy(head(id, BOB)));
        assertEquals(List.of(head(id, ALICE)), held(engine, MONSTER));
        assertEquals(2, player(engine, MONSTER).revivalCharges());

        // Another participant's head counts as well, carried or held.
        var owned = fixture(human(ALICE), human(BOB).withTrophies(new Trophies(List.of(), 1, List.of(head(id, CAROL)))), camp(MONSTER, 0));
        commit(owned, death(owned, ALICE, monsterHit()).withTrophy(head(id, ALICE)));
        assertEquals(List.of(), held(owned, MONSTER));
        assertEquals(1, player(owned, MONSTER).revivalCharges());

        var all = heads(Trophies.MAX_IN_ROUND - 1);
        var full = fixture(human(ALICE), human(BOB), human(CAROL).withTrophies(new Trophies(List.of(), 1, all.subList(0, 100))),
                camp(RIVAL, 0).withTrophies(new Trophies(all.subList(100, all.size()), 0, List.of())), camp(MONSTER, 0));
        var last = head(ALICE);
        commit(full, death(full, ALICE, monsterHit()).withTrophy(last), death(full, BOB, monsterHit()).withTrophy(head(BOB)));
        assertEquals(List.of(last), held(full, MONSTER), "Held and carried heads of everyone count towards the bound");
        assertEquals(2, player(full, MONSTER).revivalCharges());
        assertEquals(full.committed(), RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(full.committed())));
    }

    /** A head whose name, epitaph and skin all fill their bounds, sharing its skin with no other. */
    private static Trophy largest(int index, UUID victim) {
        String text = String.format("%04d", index) + "x".repeat(Trophy.MAX_TEXT_BYTES - 4);
        return new Trophy(new UUID(8, index), victim, "\uD83D\uDE00".repeat(32), 5, "overworld", 1_000, text, text);
    }

    @Test void headsHaveTheirOwnRoomInASnapshotAndTakeNoneFromTheRest() {
        // Parked bodies until one more would no longer be written: the rest of the snapshot is as large as it gets.
        var crowd = new ArrayList<>(List.of(human(ALICE), human(BOB), camp(MONSTER, 0), camp(RIVAL, 0)));
        while (true) {
            crowd.add(camp(new UUID(7, crowd.size()), 0).withWallet(MonsterWallet.EMPTY.park("x".repeat(MonsterWallet.MAX_PARKED_TEXT))));
            try { RoundSnapshotCodec.encode(snapshot(RULES, crowd.toArray(Participant[]::new))); }
            catch (IllegalArgumentException full) { crowd.removeLast(); break; }
        }
        int rest = RoundSnapshotCodec.encode(snapshot(RULES, crowd.toArray(Participant[]::new))).length;
        assertTrue(rest > 4 * 1024 * 1024 - 2 * MonsterWallet.MAX_PARKED_TEXT, String.valueOf(rest));

        // The round's last head, the largest there is, on top of as many like it: taken, written and read back.
        var owned = new ArrayList<Trophy>();
        for (int i = 0; i < Trophies.MAX_IN_ROUND - 1; i++) owned.add(largest(i, BOB));
        crowd.set(3, camp(RIVAL, 0).withTrophies(new Trophies(owned, 0, List.of())));
        var engine = fixture(crowd.toArray(Participant[]::new));
        var last = largest(1_000, ALICE);
        commit(engine, death(engine, ALICE, monsterHit()).withTrophy(last));
        assertEquals(List.of(last), held(engine, MONSTER));
        byte[] bytes = RoundSnapshotCodec.encode(engine.committed());
        assertTrue(bytes.length > 4 * 1024 * 1024, "Past what the rest alone may fill: " + bytes.length);
        assertTrue(bytes.length - rest <= RoundSnapshotCodec.MAX_TROPHY_BYTES, String.valueOf(bytes.length - rest));
        assertEquals(engine.committed(), RoundSnapshotCodec.decode(bytes));

        // What the rest may not hold is refused with heads exactly as without them.
        crowd.add(camp(new UUID(7, 999), 0).withWallet(MonsterWallet.EMPTY.park("x".repeat(MonsterWallet.MAX_PARKED_TEXT))));
        var withHeads = snapshot(RULES, crowd.toArray(Participant[]::new));
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.encode(withHeads));
        corrupt(RoundSnapshotCodec.encode(withHeads, Integer.MAX_VALUE));
        crowd.set(3, camp(RIVAL, 0));
        var over = snapshot(RULES, crowd.toArray(Participant[]::new));
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.encode(over));
        // Nor is it read: not as written now, and not as the schema before heads wrote it, without their empty tail.
        byte[] unread = RoundSnapshotCodec.encode(over, Integer.MAX_VALUE);
        assertTrue(unread.length <= 4 * 1024 * 1024 + RoundSnapshotCodec.MAX_TROPHY_BYTES);
        corrupt(unread);
        corrupt(schema20(RoundSnapshotCodecMigrationTest.asSchemaTwentyTwo(RoundSnapshotCodecMigrationTest.asSchemaTwentyThree(unread), over.joinOrder().size())));
        crowd.removeLast();
        var within = snapshot(RULES, crowd.toArray(Participant[]::new));
        assertEquals(within, RoundSnapshotCodec.decode(schema20(RoundSnapshotCodecMigrationTest.encodeV22(within))));
    }

    /**
     * A snapshot without heads as schema 20 wrote it: no heads' empty counts, and none of what schema 22 added (each
     * wallet's net spending, the witch's stock).
     */
    private static byte[] schema20(byte[] headless) { return RoundSnapshotCodecMigrationTest.asOlderSchema(headless, 20); }

    @Test void bothRevivalPathsCarryEverythingHeldIntoTheNewLifeOnce() {
        List<BiFunction<RoundEngine, Participant, RoundTransition>> paths = List.of(
                (engine, p) -> engine.proposeRevival(UUID.randomUUID(), round, p.id(), p.lifeSequence(), p.monsterDeploymentSequence()),
                (engine, p) -> engine.proposeAdmissionRevival(UUID.randomUUID(), round, p.id(), p.lifeSequence(), p.monsterDeploymentSequence()));
        for (var path : paths) {
            var first = head(ALICE);
            var second = head(BOB);
            var engine = fixture(human(CAROL), holding(camp(MONSTER, 1), first, second));
            apply(engine, path.apply(engine, player(engine, MONSTER)));
            var revived = player(engine, MONSTER).trophies();
            assertEquals(new Trophies(List.of(), 2, List.of(first, second)), revived);
            assertEquals(List.of(first, second), revived.carriedBy(2));
            assertEquals(List.of(), revived.carriedBy(1));
            assertEquals(List.of(), revived.carriedBy(3));

            // The body has them now: dying and reviving again brings nothing back.
            apply(engine, engine.proposeOnline(UUID.randomUUID(), MONSTER, "Monster", true));
            commit(engine, death(engine, MONSTER, null));
            assertEquals(Trophies.NONE, player(engine, MONSTER).trophies());
            apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, MONSTER, 2, 0, 1));
            apply(engine, path.apply(engine, player(engine, MONSTER)));
            assertEquals(Trophies.NONE, player(engine, MONSTER).trophies());
        }
    }

    @Test void revivingForgetsWhatAnEarlierLifeCarried() {
        var old = head(ALICE);
        var fresh = head(BOB);
        var carrier = camp(MONSTER, 1).withTrophies(new Trophies(List.of(), 1, List.of(old)));
        assertEquals(Trophies.NONE, carrier.revive(false).trophies());
        assertEquals(new Trophies(List.of(), 2, List.of(fresh)),
                carrier.withTrophies(new Trophies(List.of(fresh), 1, List.of(old))).revive(true).trophies());
        assertEquals(Trophies.NONE, camp(MONSTER, 1).revive(false).trophies());
    }

    @Test void aDeadHumanKeepsNoHeadsAndAMonsterKeepsItsOwnThroughSortiesAndDefeats() {
        var engine = fixture(human(ALICE).withTrophies(new Trophies(List.of(), 1, List.of(head(CAROL)))), human(BOB),
                holding(camp(MONSTER, 0), head(ALICE)));
        var mine = held(engine, MONSTER);
        commit(engine, death(engine, ALICE, null));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, ALICE).role());
        assertEquals(Trophies.NONE, player(engine, ALICE).trophies(), "They are real items in the world by now");
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, MONSTER, 1, 3));
        assertEquals(mine, held(engine, MONSTER));
        commit(engine, death(engine, MONSTER, humanHit(BOB)));
        assertEquals(mine, held(engine, MONSTER));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), MONSTER, "Monster", false));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), MONSTER, "Monster", true));
        assertEquals(mine, held(engine, MONSTER));
    }

    @Test void campMonstersHandHeadsOnEvenWithARevivalOrWithoutCoins() {
        for (var rules : List.of(RULES, COINLESS)) {
            assertEquals(rules == RULES, MonsterCoins.enabled(rules));
            var kept = head(ALICE);
            var given = head(BOB);
            var engine = fixture(rules, human(CAROL), holding(camp(MONSTER, 1), kept, given), camp(RIVAL, 1));
            var drop = engine.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, given.id());
            assertEquals("TROPHY_DROP", drop.eventType());
            apply(engine, drop);
            assertEquals(List.of(kept), held(engine, MONSTER));
            var pickup = engine.proposeTrophyPickup(UUID.randomUUID(), round, RIVAL, 1, 3, given);
            assertEquals("TROPHY_PICKUP", pickup.eventType());
            apply(engine, pickup);
            assertEquals(List.of(given), held(engine, RIVAL));
            assertEquals(1, player(engine, RIVAL).revivalCharges());
            // The thrower may take its own head back, and dropping the last one leaves nothing behind.
            apply(engine, engine.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, kept.id()));
            assertEquals(Trophies.NONE, player(engine, MONSTER).trophies());
            apply(engine, engine.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, kept));
            assertEquals(List.of(kept), held(engine, MONSTER));
        }
    }

    @Test void transfersRefuseForeignRepeatedAndStaleRequests() {
        var mine = head(ALICE);
        var theirs = head(BOB);
        var carried = head(BOB);
        var engine = fixture(human(ALICE).withTrophies(new Trophies(List.of(), 1, List.of(carried))), human(BOB),
                holding(camp(MONSTER, 0), mine), holding(camp(RIVAL, 0), theirs));
        refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, UUID.randomUUID()));
        refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, theirs.id()));
        for (var owned : List.of(mine, theirs, carried)) {
            refused(() -> engine.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, owned));
        }
        // Stale round, life and sortie; a human; a monster that is not there.
        for (var identity : List.of(new int[] {2, 3}, new int[] {1, 4})) {
            refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, identity[0], identity[1], mine.id()));
            refused(() -> engine.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, identity[0], identity[1], head(ALICE)));
        }
        refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), UUID.randomUUID(), MONSTER, 1, 3, mine.id()));
        refused(() -> engine.proposeTrophyPickup(UUID.randomUUID(), UUID.randomUUID(), MONSTER, 1, 3, head(ALICE)));
        refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), round, ALICE, 1, 0, carried.id()));
        refused(() -> engine.proposeTrophyPickup(UUID.randomUUID(), round, BOB, 1, 0, head(ALICE)));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), RIVAL, "Monster", false));
        refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), round, RIVAL, 1, 3, theirs.id()));
        // Out hunting.
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, MONSTER, 1, 3));
        refused(() -> engine.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 4, mine.id()));
        refused(() -> engine.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 4, head(ALICE)));
        assertFalse(engine.pending());
        assertEquals(List.of(mine), held(engine, MONSTER));

        var normal = fixture(RULES.withMode(GameMode.NORMAL), human(ALICE), holding(camp(MONSTER, 0), mine));
        refused(() -> normal.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, mine.id()));
        refused(() -> normal.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, head(ALICE)));
    }

    @Test void transfersEndWithTheRescueDeadlineAndPickupsAtTheRoundsBound() {
        var mine = head(ALICE);
        var rescue = fixture(human(ALICE), holding(camp(MONSTER, 1), mine));
        commit(rescue, death(rescue, ALICE, null));
        assertEquals(RoundPhase.RESCUE, rescue.view().phase());
        apply(rescue, rescue.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, mine.id()));
        apply(rescue, rescue.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, mine));
        clock.now += RoundEngine.rescueMillis(RULES) * 1_000_000;
        refused(() -> rescue.proposeTrophyDrop(UUID.randomUUID(), round, MONSTER, 1, 3, mine.id()));
        refused(() -> rescue.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, head(BOB)));

        var all = heads(Trophies.MAX_IN_ROUND);
        var full = fixture(human(ALICE), camp(MONSTER, 0), camp(RIVAL, 0).withTrophies(new Trophies(all, 0, List.of())));
        refused(() -> full.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, mine));
        apply(full, full.proposeTrophyDrop(UUID.randomUUID(), round, RIVAL, 1, 3, all.getFirst().id()));
        apply(full, full.proposeTrophyPickup(UUID.randomUUID(), round, MONSTER, 1, 3, mine));
        assertEquals(List.of(mine), held(full, MONSTER));
    }

    private static void refused(org.junit.jupiter.api.function.Executable request) {
        assertThrows(IllegalStateException.class, request);
    }

    /** Alice races with a head she carried; two camp monsters hold one each, neither with a revival. */
    private RoundEngine ending() {
        return fixture(human(ALICE).withTrophies(new Trophies(List.of(), 1, List.of(head(BOB)))), human(BOB),
                holding(camp(MONSTER, 0), head(ALICE)), holding(camp(RIVAL, 0), head(BOB)));
    }

    private static void assertNoHeads(RoundEngine engine) {
        assertNotNull(engine.view().result());
        engine.view().participants().values().forEach(p -> assertEquals(Trophies.NONE, p.trophies()));
    }

    @Test void everyWayARoundEndsClearsEveryonesHeads() {
        var completed = new RoundResult(RoundResult.Kind.COMPLETED, ALICE, "dragon");
        var batchWin = ending();
        apply(batchWin, batchWin.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(batchWin, BOB, monsterHit()).withTrophy(head(BOB))), completed));
        assertNoHeads(batchWin);

        var finished = ending();
        apply(finished, finished.proposeFinish(UUID.randomUUID(), completed));
        assertNoHeads(finished);

        var failed = ending();
        commit(failed, death(failed, ALICE, null), death(failed, BOB, null));
        assertEquals(RoundResult.Kind.FAILED, failed.view().result().kind());
        assertNoHeads(failed);

        var expired = ending();
        apply(expired, expired.proposeAdminGrantRevival(UUID.randomUUID(), round, RIVAL, 1, 0, 1));
        commit(expired, death(expired, ALICE, null), death(expired, BOB, null));
        assertEquals(RoundPhase.RESCUE, expired.view().phase());
        assertEquals(1, held(expired, MONSTER).size());
        clock.now += RoundEngine.rescueMillis(RULES) * 1_000_000;
        apply(expired, expired.proposeTick(UUID.randomUUID()));
        assertEquals("RESCUE_EXPIRED", expired.view().result().reason());
        assertNoHeads(expired);

        var aborted = ending();
        apply(aborted, aborted.proposeAbort(UUID.randomUUID(), "测试中止"));
        assertNoHeads(aborted);

        var recovery = RoundEngine.restoreForRecovery(ending().committed(), clock);
        assertEquals(1, held(recovery, MONSTER).size());
        apply(recovery, recovery.proposeCloseRecovery(UUID.randomUUID(), "测试关闭"));
        assertNoHeads(recovery);
    }

    @Test void leavingTheRaceOrJoiningANewRoundLeavesNoHeads() {
        for (var destination : List.of(ParticipantRole.WITHDRAWN, ParticipantRole.DISQUALIFIED)) {
            var engine = ending();
            apply(engine, engine.proposeParticipationExit(UUID.randomUUID(), round, MONSTER, ParticipantRole.MONSTER_LOBBY, 1, 3, destination));
            assertEquals(Trophies.NONE, player(engine, MONSTER).trophies());
            assertEquals(1, held(engine, RIVAL).size());
        }
        var next = RoundEngine.create(UUID.randomUUID(), 2, 5, RULES, clock);
        apply(next, next.proposeWorldReady(UUID.randomUUID()));
        apply(next, next.proposeJoin(UUID.randomUUID(), MONSTER, "Monster"));
        assertEquals(Trophies.NONE, player(next, MONSTER).trophies());
    }

    @Test void everyCopyOfADeathKeepsItsHeadWhichMustBeTheVictims() {
        var engine = fixture(human(ALICE), human(BOB));
        var head = head(ALICE);
        var spot = new TotemDropSpot(UUID.randomUUID(), LooseTotemTest.PLACE);
        var death = death(engine, ALICE, null);
        var full = death.withTrophy(head).withDrop(spot).withCause(death.cause().orElseThrow());
        assertEquals(Optional.of(head), full.trophy());
        assertEquals(Optional.of(spot), full.withTrophy(head).drop());
        assertEquals(death.cause(), full.cause());
        assertEquals(Optional.empty(), death.trophy());
        assertThrows(IllegalArgumentException.class, () -> death.withTrophy(head(BOB)));
    }

    @Test void trophiesValidateTheirFields() {
        var id = UUID.randomUUID();
        String longest = "汉".repeat(Trophy.MAX_TEXT_BYTES / 3) + "a";
        assertDoesNotThrow(() -> new Trophy(id, ALICE, "A", 0, "overworld", 0, longest, longest));
        assertDoesNotThrow(() -> new Trophy(id, ALICE, "A", 5, "end", 0, "e", ""));
        for (int stars : new int[] {-1, 6}) invalid(() -> new Trophy(id, ALICE, "A", stars, "end", 0, "e", ""));
        for (String dimension : List.of("", "minecraft:the_end", "the_nether")) {
            invalid(() -> new Trophy(id, ALICE, "A", 1, dimension, 0, "e", ""));
        }
        for (String name : List.of("", " ", "a\nb", "x".repeat(65))) invalid(() -> new Trophy(id, ALICE, name, 1, "end", 0, "e", ""));
        invalid(() -> new Trophy(id, ALICE, "A", 1, "end", -1, "e", ""));
        invalid(() -> new Trophy(id, ALICE, "A", 1, "end", 0, "", ""));
        invalid(() -> new Trophy(id, ALICE, "A", 1, "end", 0, longest + "a", ""));
        invalid(() -> new Trophy(id, ALICE, "A", 1, "end", 0, "e", longest + "a"));
        assertThrows(NullPointerException.class, () -> new Trophy(null, ALICE, "A", 1, "end", 0, "e", ""));

        var head = head(id, ALICE);
        invalid(() -> new Trophies(List.of(head, head(id, BOB)), 0, List.of()));
        invalid(() -> new Trophies(List.of(), 1, List.of(head, head)));
        invalid(() -> new Trophies(List.of(head), 1, List.of(head)));
        invalid(() -> new Trophies(List.of(), 0, List.of(head)));
        invalid(() -> new Trophies(List.of(), -1, List.of()));
    }

    private static void invalid(org.junit.jupiter.api.function.Executable construction) {
        assertThrows(IllegalArgumentException.class, construction);
    }

    private static void corrupt(byte[] bytes) {
        var failure = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
        assertInstanceOf(java.io.IOException.class, failure.getCause());
    }

    @Test void snapshotsRoundTripHeadsDeterministicallyAndStoreEachSkinOnce() {
        var skin = "s".repeat(1_000);
        var first = new Trophy(new UUID(5, 1), ALICE, "爱丽丝", 5, "overworld", 7, "墓志铭", skin);
        var second = new Trophy(new UUID(5, 2), ALICE, "爱丽丝", 0, "end", 8, "e", skin);
        var third = new Trophy(new UUID(5, 3), BOB, "Bob", 1, "nether", 9, "e", "");
        var monster = camp(MONSTER, 1).withTrophies(new Trophies(List.of(second, first), 1, List.of(third)));
        var human = human(CAROL).withTrophies(new Trophies(List.of(), 1, List.of(head(new UUID(5, 4), BOB))));
        var snapshot = snapshot(RULES, monster, human, human(ALICE));
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertArrayEquals(bytes, RoundSnapshotCodec.encode(snapshot(RULES, human(ALICE), human, monster)));
        var other = new Trophy(first.id(), ALICE, "爱丽丝", 5, "overworld", 7, "墓志铭", "t".repeat(1_000));
        int distinct = RoundSnapshotCodec.encode(snapshot(RULES,
                monster.withTrophies(new Trophies(List.of(second, other), 1, List.of(third))), human, human(ALICE))).length;
        assertEquals(bytes.length + 4 + 1_000, distinct);
    }

    @Test void theLargestRoundOfHeadsStaysBelowTheSnapshotBound() {
        var all = new ArrayList<Trophy>();
        for (int i = 0; i < Trophies.MAX_IN_ROUND; i++) {
            String unique = String.format("%04d", i);
            String text = unique + "汉".repeat((Trophy.MAX_TEXT_BYTES - 4) / 3);
            all.add(new Trophy(new UUID(9, i), ALICE, "汉".repeat(64), 5, "overworld", Long.MAX_VALUE, text, text));
            assertEquals(Trophy.MAX_TEXT_BYTES, text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        }
        var snapshot = snapshot(RULES, camp(MONSTER, 0).withTrophies(new Trophies(all.subList(0, 200), 0, List.of())),
                human(BOB).withTrophies(new Trophies(List.of(), 1, all.subList(200, all.size()))));
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertTrue(bytes.length < 4 * 1024 * 1024, String.valueOf(bytes.length));
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
    }

    @Test void corruptHeadsAreRejected() {
        var id = new UUID(5, 1);
        var head = new Trophy(id, ALICE, "A", 2, "end", 7, "e", "s");
        byte[] one = RoundSnapshotCodec.encode(snapshot(RULES, human(ALICE), holding(camp(MONSTER, 0), head)));
        // From the end: the carried count, the carried life, then the head's skin index and what precedes it.
        int indexAt = one.length - 4 - 4 - 4;
        int timeAt = indexAt - (4 + 1) - 8;
        int dimensionAt = timeAt - "end".length();
        int starsAt = dimensionAt - 4 - 4;
        int heldAt = starsAt - (4 + 1) - 16 - 16 - 4;
        int ownerAt = heldAt - 16;
        int ownersAt = ownerAt - 4;
        int skinsAt = ownersAt - (4 + 1) - 4;
        for (int value : new int[] {-1, 1}) corruptInt(one, indexAt, 0, value);
        for (int value : new int[] {-1, 6}) corruptInt(one, starsAt, 2, value);
        for (int value : new int[] {-1, 0, 2, Trophies.MAX_IN_ROUND + 1}) corruptInt(one, heldAt, 1, value);
        for (int value : new int[] {-1, 0, 2, 3}) corruptInt(one, ownersAt, 1, value);
        for (int value : new int[] {-1, 0, 2, Trophies.MAX_IN_ROUND + 1}) corruptInt(one, skinsAt, 1, value);
        for (int value : new int[] {-1, 1}) corruptInt(one, one.length - 4, 0, value);
        corruptInt(one, one.length - 8, 0, -1);
        corruptInt(one, skinsAt + 4, 1, Trophy.MAX_TEXT_BYTES + 1);
        byte[] time = one.clone();
        java.nio.ByteBuffer.wrap(time).putLong(timeAt, -1);
        corrupt(time);
        byte[] dimension = one.clone();
        dimension[dimensionAt] = 'x';
        corrupt(dimension);
        byte[] unknown = one.clone();
        java.nio.ByteBuffer.wrap(unknown).putLong(ownerAt, 99);
        corrupt(unknown);
        corrupt(java.util.Arrays.copyOf(one, one.length + 1));
        corrupt(java.util.Arrays.copyOf(one, one.length - 1));

        // Two owners of the same size: the second entry renamed to the first.
        byte[] two = RoundSnapshotCodec.encode(snapshot(RULES, holding(camp(MONSTER, 0), head),
                holding(camp(RIVAL, 0), new Trophy(new UUID(5, 2), ALICE, "A", 2, "end", 7, "e", "s"))));
        int secondAt = two.length - (one.length - ownerAt);
        assertEquals(RIVAL.getLeastSignificantBits(), java.nio.ByteBuffer.wrap(two).getLong(secondAt + 8));
        java.nio.ByteBuffer.wrap(two).putLong(secondAt + 8, MONSTER.getLeastSignificantBits());
        corrupt(two);

        // The same head twice in the round, and more heads than a round may hold.
        corrupt(RoundSnapshotCodec.encode(snapshot(RULES, holding(camp(MONSTER, 0), head),
                camp(RIVAL, 0).withTrophies(new Trophies(List.of(), 1, List.of(head))))));
        corrupt(RoundSnapshotCodec.encode(snapshot(RULES, holding(camp(MONSTER, 0), head),
                camp(RIVAL, 0).withTrophies(new Trophies(heads(Trophies.MAX_IN_ROUND), 0, List.of())))));
    }

    private static void corruptInt(byte[] valid, int at, int expected, int value) {
        byte[] bytes = valid.clone();
        var buffer = java.nio.ByteBuffer.wrap(bytes);
        assertEquals(expected, buffer.getInt(at));
        buffer.putInt(at, value);
        corrupt(bytes);
    }
}
