package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.TotemClaims.Claim;
import dev.rushorrot.core.round.TotemClaims.Kind;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Who a committed event handed a fate totem to (docs/plan/命运图腾与下界要塞.md 4「夺得与拾取」). */
class TotemClaimsTest {
    private final UUID round = UUID.randomUUID();
    private final UUID killer = UUID.randomUUID();
    private final UUID victim = UUID.randomUUID();
    private final UUID bystander = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID batch = UUID.randomUUID();
    private final Clock clock = new Clock();
    private static final TotemPlace PLACE = new TotemPlace("minecraft:overworld", 10, 64, -20);

    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
    }

    private static Participant human(UUID id, String name) {
        return Participant.of(id, name, d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
    }

    private static Participant monster(UUID id, String name) {
        return Participant.of(id, name, d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 3;
        });
    }

    private RoundEngine fixture(Participant... participants) { return fixture(Map.of(), participants); }

    private RoundEngine fixture(Map<UUID, LooseTotem> totems, Participant... participants) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        for (var p : participants) players.put(p.id(), p);
        var stored = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(),
                RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 100, 0, players, true, false, null, totems);
        var engine = RoundEngine.restore(stored, clock);
        for (var p : participants) commit(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    /** The standard cast: Alice and Bob and Charlie as humans, two camp monsters. */
    private RoundEngine cast() {
        return fixture(human(killer, "Alice"), human(victim, "Bob"), human(bystander, "Charlie"),
                monster(monster, "Mona"), monster(other, "Otto"));
    }

    /** Applies {@code transition} as the session commits it, and returns the claims its listener would read. */
    private static List<Claim> commit(RoundEngine engine, RoundTransition transition) {
        assertTrue(engine.accept(transition));
        return claims(transition);
    }

    private static List<Claim> claims(RoundTransition t) {
        return TotemClaims.of(t.eventType(), t.before(), t.after(), t.totemReleases());
    }

    private void hunt(RoundEngine engine, UUID hunter, UUID target) {
        TestHunts.deploy(engine, round, hunter, 1, 3, target, t -> commit(engine, t));
    }

    private CombatOrigin hit(UUID owner, ParticipantRole role, int sortie) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(owner, role, 1, sortie), AttackKind.MELEE,
                Optional.empty(), List.of());
    }

    private CombatOrigin humanHit(UUID owner) { return hit(owner, ParticipantRole.HUMAN_ACTIVE, 0); }

    private CombatOrigin monsterHit(UUID owner) { return hit(owner, ParticipantRole.MONSTER_DEPLOYED, 4); }

    private RoundDeath death(RoundEngine engine, UUID id, CombatOrigin credit, UUID token) {
        var p = engine.view().participants().get(id);
        var source = Optional.ofNullable(credit);
        var lethal = new CombatEvent(round, UUID.randomUUID(), batch, 1, id, source, CombatEvent.classify(round, source),
                "test:actual_lethal", Optional.empty(), Optional.empty(), 20, true, clock.now);
        return new RoundDeath(id, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal), source, false,
                Optional.ofNullable(token).map(t -> new TotemDropSpot(t, PLACE)));
    }

    private RoundTransition batch(RoundEngine engine, RoundDeath... deaths) {
        return engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(deaths), null);
    }

    private RoundTransition pickup(RoundEngine engine, UUID token, UUID player) {
        var p = engine.view().participants().get(player);
        return engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, player, p.lifeSequence(),
                p.monsterDeploymentSequence());
    }

    /** Alice kills Bob: Bob's totem lies registered under {@code token}, credited to Alice. */
    private RoundEngine aliceKillsBob(UUID token) {
        var engine = cast();
        assertEquals(List.of(), commit(engine, batch(engine, death(engine, victim, humanHit(killer), token))),
                "A drop on the ground names no holder yet");
        clock.now += 3_000_000_000L;
        return engine;
    }

    // ---- Pickups ----

    @Test void theKillerTakingTheDropSeizesIt() {
        var token = UUID.randomUUID();
        var engine = aliceKillsBob(token);
        assertEquals(List.of(new Claim(killer, false, victim, Kind.SEIZED)), commit(engine, pickup(engine, token, killer)));
    }

    @Test void aThirdHumanSnatchingItFindsIt() {
        var token = UUID.randomUUID();
        var engine = aliceKillsBob(token);
        assertEquals(List.of(new Claim(bystander, false, victim, Kind.FOUND)), commit(engine, pickup(engine, token, bystander)));
    }

    @Test void anUnclaimedDropIsFoundEvenByWhoeverWasNear() {
        var token = UUID.randomUUID();
        var engine = cast();
        assertEquals(List.of(), commit(engine, batch(engine, death(engine, victim, null, token))));
        assertEquals(List.of(new Claim(killer, false, victim, Kind.FOUND)), commit(engine, pickup(engine, token, killer)));
    }

    @Test void aMonsterOutHuntingThatTakesItFindsIt() {
        var token = UUID.randomUUID();
        var engine = aliceKillsBob(token);
        hunt(engine, monster, killer);
        assertEquals(List.of(new Claim(monster, true, victim, Kind.FOUND)), commit(engine, pickup(engine, token, monster)));
    }

    @Test void theOwnerTakingItBackAsAMonsterReclaimsIt() {
        // Bob's drop from his first life, credited to Alice, lies there; Bob is a monster now and goes out after Alice.
        var token = UUID.randomUUID();
        var engine = fixture(Map.of(token, bobsDrop(1)), human(killer, "Alice"), monster(victim, "Bob"));
        hunt(engine, victim, killer);
        assertEquals(List.of(new Claim(victim, true, victim, Kind.RECLAIMED)), commit(engine, pickup(engine, token, victim)));
    }

    @Test void theOwnerTakingItBackInANewHumanLifeReclaimsIt() {
        var token = UUID.randomUUID();
        var bob = Participant.of(victim, "Bob", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2;
        });
        var engine = fixture(Map.of(token, bobsDrop(1)), human(killer, "Alice"), bob);
        assertEquals(List.of(new Claim(victim, false, victim, Kind.RECLAIMED)), commit(engine, pickup(engine, token, victim)));
    }

    @Test void twoTakersOfOneTotemNameOnlyTheOneWhoGotIt() {
        var token = UUID.randomUUID();
        var engine = aliceKillsBob(token);
        var first = pickup(engine, token, bystander);
        assertEquals(List.of(new Claim(bystander, false, victim, Kind.FOUND)), commit(engine, first));
        assertThrows(IllegalStateException.class, () -> pickup(engine, token, killer), "The second toucher is refused");
    }

    // ---- Monsters paid directly ----

    @Test void aMonsterKillSeizesTheVictimsTotem() {
        var engine = cast();
        hunt(engine, monster, victim);
        assertEquals(List.of(new Claim(monster, true, victim, Kind.SEIZED)),
                commit(engine, batch(engine, death(engine, victim, monsterHit(monster), UUID.randomUUID()))));
    }

    @Test void aMonsterForcingOutATotemSeizesIt() {
        var engine = cast();
        var bob = engine.view().participants().get(victim);
        commit(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, victim, 1, bob.revivalCharges(), 2));
        hunt(engine, monster, victim);
        var save = engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1, Optional.of(monsterHit(monster)),
                Optional.of(new TotemDropSpot(UUID.randomUUID(), PLACE)));
        assertEquals("TOTEM_SAVE", save.eventType());
        assertEquals(List.of(new Claim(monster, true, victim, Kind.SEIZED)), commit(engine, save));
    }

    @Test void oneBatchNamesEachVictimsOwnTaker() {
        var engine = cast();
        hunt(engine, monster, victim);
        hunt(engine, other, killer);
        // Two monsters each fell a human in one native batch, and Charlie falls to Alice: each totem has its own taker.
        var transition = batch(engine, death(engine, victim, monsterHit(monster), UUID.randomUUID()),
                death(engine, killer, monsterHit(other), UUID.randomUUID()),
                death(engine, bystander, humanHit(killer), UUID.randomUUID()));
        assertEquals(List.of(new Claim(monster, true, victim, Kind.SEIZED), new Claim(other, true, killer, Kind.SEIZED)),
                claims(transition));
        // Crossed: the same balances, the other way round, still read from the engine's own judgement.
        var crossed = cast();
        hunt(crossed, monster, killer);
        hunt(crossed, other, victim);
        var swapped = batch(crossed, death(crossed, victim, monsterHit(other), UUID.randomUUID()),
                death(crossed, killer, monsterHit(monster), UUID.randomUUID()));
        assertEquals(List.of(new Claim(other, true, victim, Kind.SEIZED), new Claim(monster, true, killer, Kind.SEIZED)),
                claims(swapped));
    }

    // ---- Nothing handed over ----

    @Test void otherWaysToGainATotemNameNobody() {
        var engine = cast();
        var alice = engine.view().participants().get(killer);
        assertEquals(List.of(), commit(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, killer, 1,
                alice.revivalCharges(), 2)), "An administrator's grant");
        // Alice dies holding two to an unclaimed cause: she keeps one, one drops; nobody gains.
        assertEquals(List.of(), commit(engine, batch(engine, death(engine, killer, null, UUID.randomUUID()))), "Kept through a death");
        // A void save: Bob holds nothing.
        var void_ = engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1, Optional.of(monsterHit(monster)), Optional.empty());
        assertEquals("TOTEM_SAVE_VOID", void_.eventType());
        assertEquals(List.of(), commit(engine, void_));
    }

    @Test void onlyThePickupDeathAndSaveEventsCount() {
        var token = UUID.randomUUID();
        var engine = aliceKillsBob(token);
        var t = pickup(engine, token, killer);
        for (var type : List.of("TOTEM_TRADE", "ADMIN_GRANT_REVIVAL", "REVIVAL", "ONLINE", "CHECKPOINT", "FINISH",
                "TOTEM_SAVE_VOID", "TOTEM_RETURN"))
            assertEquals(List.of(), TotemClaims.of(type, t.before(), t.after(), Map.of()), type);
        var paid = Map.<UUID, TotemDrop.Release>of(victim, new TotemDrop.Release.ToMonster(monster));
        assertEquals(List.of(), TotemClaims.of("REVIVAL", t.before(), t.after(), paid), "Releases count only for deaths and saves");
        assertEquals(List.of(), TotemClaims.of("DEATH_BATCH", t.before(), t.after(),
                Map.of(victim, new TotemDrop.Release.Dropped(LooseTotem.Source.UNCLAIMED, Optional.empty()))),
                "A dropped totem has no holder yet");
    }

    @Test void aRepeatedCommitNamesNobody() {
        var token = UUID.randomUUID();
        var engine = aliceKillsBob(token);
        var t = pickup(engine, token, killer);
        assertEquals(List.of(), TotemClaims.of("TOTEM_PICKUP", t.after(), t.after(), Map.of()), "A duplicate commit");
        assertEquals(List.of(), TotemClaims.of("TOTEM_PICKUP", t.before(), t.before(), Map.of()));
        var paid = Map.<UUID, TotemDrop.Release>of(victim, new TotemDrop.Release.ToMonster(monster));
        assertEquals(List.of(), TotemClaims.of("DEATH_BATCH", t.after(), t.after(), paid));
    }

    @Test void theLastHumansTotemIsSeizedAndOpensTheRescue() {
        var last = fixture(human(victim, "Bob"), monster(monster, "Mona"));
        hunt(last, monster, victim);
        var claims = commit(last, batch(last, death(last, victim, monsterHit(monster), UUID.randomUUID())));
        assertEquals(RoundPhase.RESCUE, last.view().phase());
        assertEquals(List.of(new Claim(monster, true, victim, Kind.SEIZED)), claims);
    }

    // ---- Text ----

    @Test void linesNameTheGainerByItsIdentityAndTheOwner() {
        assertEquals("✦ 人类 Alice 夺得了 Bob 的命运图腾！",
                TotemClaims.line(new Claim(killer, false, victim, Kind.SEIZED), "Alice", "Bob"));
        assertEquals("✦ 怪物 Alice 夺得了 Bob 的命运图腾！",
                TotemClaims.line(new Claim(killer, true, victim, Kind.SEIZED), "Alice", "Bob"));
        assertEquals("✦ 人类 Charlie 捡到了 Bob 留下的命运图腾！",
                TotemClaims.line(new Claim(bystander, false, victim, Kind.FOUND), "Charlie", "Bob"));
        assertEquals("✦ 怪物 Charlie 捡到了 Bob 留下的命运图腾！",
                TotemClaims.line(new Claim(bystander, true, victim, Kind.FOUND), "Charlie", "Bob"));
        assertEquals("✦ 怪物 Bob 捡回了自己留下的命运图腾！",
                TotemClaims.line(new Claim(victim, true, victim, Kind.RECLAIMED), "Bob", "Bob"));
        assertEquals("✦ 人类 Bob 捡回了自己留下的命运图腾！",
                TotemClaims.line(new Claim(victim, false, victim, Kind.RECLAIMED), "Bob", "Bob"));
    }

    @Test void theGainHintTellsTheLevelsAndARise() {
        assertEquals("抢夺 **I** · 幸运 **I**", TotemClaims.gainHint(1, 3, 3));
        assertEquals("抢夺 **II** · 幸运 **II**", TotemClaims.gainHint(2, 4, 4));
        assertEquals("抢夺 **III** · 幸运 **III**", TotemClaims.gainHint(3, 4, 4));
        assertEquals("抢夺 **III** · 幸运 **III**", TotemClaims.gainHint(7, 5, 5), "Capped at three");
        assertEquals("抢夺 **I** · 幸运 **I** · 悬赏升至 **★★★☆☆**", TotemClaims.gainHint(1, 1, 3));
        assertThrows(IllegalArgumentException.class, () -> TotemClaims.gainHint(0, 1, 1));
    }

    @Test void theGainHintSaysTheTopBountyWhenTheSameGainMadeIt() {
        assertEquals("抢夺 **I** · 幸运 **I** · 成为**头号悬赏** **★★★☆☆**", TotemClaims.gainHint(1, 1, 3, true),
                "The rise and the top bounty in one line");
        assertEquals("抢夺 **II** · 幸运 **II** · 成为**头号悬赏** **★★★★☆**", TotemClaims.gainHint(2, 4, 4, true),
                "Top without a rise still names the stars");
        assertEquals(TotemClaims.gainHint(1, 1, 3), TotemClaims.gainHint(1, 1, 3, false), "Without it, the line as before");
        // The longest it gets stays within the action bar's thirty characters.
        assertTrue(TotemClaims.gainHint(3, 4, 5, true).replace("**", "").length() <= 30);
    }

    /** Bob's totem from his life {@code life}, dropped by Alice's kill. */
    private LooseTotem bobsDrop(int life) {
        return new LooseTotem(victim, life, LooseTotem.Source.HUMAN, Optional.of(killer), 0, PLACE);
    }
}
