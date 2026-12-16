package dev.rushorrot.core.round;

import dev.rushorrot.core.admin.AdminText;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Single-thread rule arbiter. The adapter must durably commit a proposal before accept().
 * While a write is in flight conflicting mutations are rejected, not queued against old state.
 *
 * <p>A participant is never removed from a round, and once it has entered play it never returns to
 * {@link ParticipantRole#LOBBY}: {@link RoundSnapshot#joinOrder} relies on both, and every snapshot built here passes
 * the previous one's join order on. A rule that sent someone back to the lobby would have to decide what becomes of
 * that order first.
 */
public final class RoundEngine {
    /** Wait before hunting after a disconnect, a recall or a first monster life; also how long a defeat locks a human. */
    public static long deployCooldownNanos(RulesConfig rules) {
        return Math.multiplyExact(rules.longValue("monster.deployCooldownMillis"), 1_000_000L);
    }

    /** Wait after a deliberate return. */
    public static long returnCooldownNanos(RulesConfig rules) {
        return Math.multiplyExact(rules.longValue("monster.returnCooldownMillis"), 1_000_000L);
    }

    /** The tracking compass's rest after a landing. */
    public static long retrackCooldownMillis(RulesConfig rules) {
        return rules.longValue("monster.retrackCooldownMillis");
    }

    /** The deliberate return's channel; walking does not break it. */
    public static long returnChannelMillis(RulesConfig rules) {
        return rules.longValue("monster.returnChannelMillis");
    }

    /** The tracking compass's channel. */
    public static long retrackChannelMillis(RulesConfig rules) {
        return rules.longValue("monster.retrackChannelMillis");
    }

    /** The longest a monster takes to dig natural ground. */
    public static long digMillis(RulesConfig rules) {
        return rules.longValue("monster.digMillis");
    }

    /** Bare-handed work slower than this cannot be dug. */
    public static long digMaxMillis(RulesConfig rules) {
        return rules.longValue("monster.digMaxMillis");
    }

    private final MonotonicClock clock;
    private RoundSnapshot committed;
    private RoundTransition pending;
    private long boundary;
    // Native effects cannot survive a process restart. Only this process's actual reservations
    // can be compensated; preserve their last deadline to distinguish same-millisecond retries.

    private RoundEngine(RoundSnapshot snapshot, MonotonicClock clock) {
        this.committed = snapshot;
        this.clock = Objects.requireNonNull(clock);
        this.boundary = clock.nanoTime();
    }

    public static RoundEngine create(UUID id, long sequence, long seed, RulesConfig rules, MonotonicClock clock) {
        return new RoundEngine(new RoundSnapshot(id, sequence, seed, 0, rules, RoundPhase.PREPARING,
                PauseReason.NOT_RUNNING, 0, 0, Map.of(), false, false, null), clock);
    }

    public static RoundEngine restore(RoundSnapshot stored, MonotonicClock clock) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        stored.participants().forEach((id, p) -> players.put(id, p.withSession(p.name(), false)));
        boolean uncertain = stored.timingUncertain() || !stored.cleanShutdown();
        // A dirty shutdown is never silently presented as a complete timing interval.
        RoundPhase phase = stored.cleanShutdown()
                ? stored.phase() : RoundPhase.RECOVERY_REQUIRED;
        long remaining = stored.remainingPhaseNanos();
        // The winner's celebration lives only in the running process; a restart rotates instead of resuming it.
        if (phase != RoundPhase.RECOVERY_REQUIRED && stored.result() != null && stored.result().kind() == RoundResult.Kind.COMPLETED
                && (phase == RoundPhase.SETTLING || phase == RoundPhase.CELEBRATING)) {
            phase = RoundPhase.ROTATING;
            remaining = 0;
        }
        // Nobody could reconnect while the server was down: an open wait for absent humans restarts in full
        // once the first participant is back (see live()). A wait that had already expired stays expired for
        // the next tick to settle, and a rescue with no human left keeps its deadline.
        if (phase == RoundPhase.RESCUE && remaining > 0 && hasHuman(players)) {
            phase = RoundPhase.RUNNING;
            remaining = 0;
        }
        // An administrator's pause outlives a clean restart, but not a recovery or the end of the race.
        boolean paused = stored.adminPaused() && (phase == RoundPhase.RUNNING || phase == RoundPhase.RESCUE);
        RoundSnapshot restored = new RoundSnapshot(stored.roundId(), stored.sequence(), stored.seed(), stored.version(),
                stored.rules(), phase, paused ? PauseReason.ADMIN : pause(phase, players), stored.challengeNanos(), remaining,
                players, stored.cleanShutdown(), uncertain, stored.result(), awaitingReturn(stored.commons()), paused, stored.joinOrder());
        return new RoundEngine(restored, clock);
    }

    /**
     * The commons of a round restored after a restart, which leaves every participant offline: whoever counted in the
     * End or for a portal's countdown is awaited back before an absence cancels or empties anything (末地传送门公布).
     */
    private static RoundCommons awaitingReturn(RoundCommons commons) {
        return commons.withEndPortals(commons.endPortals().awaitingReturn());
    }

    /** A repaired database proves durable facts, never that native world/profile effects completed. */
    public static RoundEngine restoreForRecovery(RoundSnapshot stored, MonotonicClock clock) {
        return restore(new RoundSnapshot(stored.roundId(), stored.sequence(), stored.seed(), stored.version(), stored.rules(),
                stored.phase(), stored.pauseReason(), stored.challengeNanos(), stored.remainingPhaseNanos(),
                stored.participants(), false, true, stored.result(), stored.commons(), false, stored.joinOrder()), clock);
    }

    /** Only a complete, verified world + profile + database checkpoint permits crash continuation. */
    public static RoundEngine restoreVerifiedCheckpoint(RoundSnapshot stored, MonotonicClock clock) {
        if (stored.phase() != RoundPhase.RUNNING || stored.result() != null) {
            throw new IllegalArgumentException("Only a current active round can resume from a full checkpoint");
        }
        var players = new LinkedHashMap<UUID, Participant>();
        stored.participants().forEach((id, p) -> players.put(id, p.withSession(p.name(), false)));
        return new RoundEngine(new RoundSnapshot(stored.roundId(), stored.sequence(), stored.seed(), stored.version(),
                stored.rules(), RoundPhase.RUNNING, PauseReason.NO_ONLINE_HUMANS, stored.challengeNanos(),
                stored.remainingPhaseNanos(), players, false, true, null, awaitingReturn(stored.commons()), stored.adminPaused(),
                stored.joinOrder()), clock);
    }

    /** A full checkpoint pauses native simulation; its disk-copy interval is not challenge time. */
    public void resumeAfterCheckpoint() {
        if (pending != null) throw new IllegalStateException("Cannot resume a pending checkpoint");
        boundary = clock.nanoTime();
    }

    public void excludeFailedCheckpointPause(long pausedNanos) {
        if (pending != null || pausedNanos < 0) throw new IllegalStateException("Invalid checkpoint pause");
        boundary = Math.addExact(boundary, pausedNanos);
    }

    public RoundSnapshot committed() { return committed; }
    public boolean pending() { return pending != null; }
    public RoundSnapshot view() { return pending == null ? project(committed, boundary, clock.nanoTime()) : pending.before(); }

    /**
     * Admission guard independent of view()'s frozen pending snapshot. Ordinary writes cannot
     * extend rescue; a valid pending revival/join has already reserved the return to RUNNING.
     * The adapter still permits an already captured terminal damage batch to finish.
     */
    public boolean rescueExpiredAt(long now) {
        RoundSnapshot base = committed;
        long start = boundary;
        if (pending != null) {
            if (pending.before().phase() == RoundPhase.RESCUE && pending.after().phase() == RoundPhase.RUNNING) {
                return false;
            }
            if (pending.after().phase() == RoundPhase.RESCUE) {
                base = pending.after();
            } else {
                base = pending.before();
            }
            start = pending.capturedNanos();
        }
        if (base.phase() != RoundPhase.RESCUE) return false;
        long elapsed = now - start;
        if (elapsed < 0) return false;
        return base.remainingPhaseNanos() == 0
                || !base.cleanShutdown() && elapsed >= base.remainingPhaseNanos();
    }

    /** Only a verified world/profile adapter may supply this event; no administrative bypass in the competition lobby. */
    public RoundTransition proposeWorldReady(UUID eventId) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.PREPARING);
        return proposal(eventId, "WORLD_READY", before, RoundPhase.WAITING, 0, before.participants(), before.result(), false);
    }

    /**
     * A mid-round entry: the new human life is durable before play opens, and online timing begins only when the platform
     * confirms the player has safely landed ({@link #proposeOnline}). {@code skin} is the player's skin as it entered,
     * {@code null} when unknown (an offline server). Lobby entry is {@link #proposeAssembly}.
     */
    public RoundTransition proposeAdmissionJoin(UUID eventId, UUID playerId, String name, PlayerSkin skin) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        requireOpenRescue(before);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        Participant existing = players.get(playerId);
        if (existing != null && existing.role() != ParticipantRole.LOBBY) {
            throw new IllegalStateException("UUID already participating; reconnect cannot restore a dead human");
        }
        Participant player = (existing == null
                ? Participant.joining(playerId, name)
                : existing.withSession(name, true)).withSkinSeen(skin);
        players.put(playerId, player.start(before.challengeNanos()).awaitingAdmission());
        return proposal(eventId, "JOIN", before, RoundPhase.RUNNING, 0, players, before.result(), false);
    }

    /**
     * One spatial intention: registration and readiness share a single durable transition. {@code skin} is the player's
     * skin as it registered, {@code null} when unknown or when it is not seen anew (a cancellation keeps the recorded one).
     */
    public RoundTransition proposeAssembly(UUID eventId, UUID roundId, UUID playerId, String name, PlayerSkin skin,
            boolean ready) {
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale assembly round");
        requirePhase(before, RoundPhase.WAITING, RoundPhase.COUNTDOWN);
        var players = new LinkedHashMap<>(before.participants());
        var player = players.get(playerId);
        if (player != null && player.role() != ParticipantRole.LOBBY) throw new IllegalStateException("Dead or participating UUID cannot assemble");
        if (player == null) player = Participant.joining(playerId, name);
        players.put(playerId, (ready ? player.withSession(name, true) : player).withReady(ready).withSkinSeen(skin));
        var phase = before.phase(); long remaining = before.remainingPhaseNanos();
        if (readyOnline(players) == 0) { phase = RoundPhase.WAITING; remaining = 0; }
        else if (phase == RoundPhase.WAITING) { phase = RoundPhase.COUNTDOWN; remaining = millisToNanos(before.rules().startCountdownMillis()); }
        return proposal(eventId, ready ? "ASSEMBLE" : "LEAVE_ASSEMBLY", before, phase, remaining, players, before.result(), false);
    }

    /** Cancel or prove one restored readiness without discarding other absent original UUIDs. */
    public RoundTransition proposeRestoredReady(UUID eventId, UUID roundId, UUID id, String name, boolean safe) {
        var before = capture(); requirePhase(before, RoundPhase.COUNTDOWN);
        var p = requirePlayer(before, id);
        if (!before.roundId().equals(roundId) || !p.ready() || p.role() != ParticipantRole.LOBBY)
            throw new IllegalStateException("Stale restored readiness");
        var players = new LinkedHashMap<>(before.participants());
        players.put(id, p.withSession(name, safe).withReady(safe));
        boolean any = players.values().stream().anyMatch(v -> v.ready() && v.role() == ParticipantRole.LOBBY);
        return proposal(eventId, "RESTORE_ASSEMBLY", before, any ? RoundPhase.COUNTDOWN : RoundPhase.WAITING,
                any ? before.remainingPhaseNanos() : 0, players, before.result(), false);
    }

    public RoundTransition proposeOnline(UUID eventId, UUID playerId, String name, boolean online) {
        RoundSnapshot before = capture();
        if (before.phase() == RoundPhase.RECOVERY_REQUIRED) throw new IllegalStateException("Recovery required");
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        Participant player = requirePlayer(before, playerId);
        Participant connected = player.withSession(name, online);
        if (!online && player.role() == ParticipantRole.LOBBY) connected = connected.withReady(false);
        if (player.role() == ParticipantRole.MONSTER_DEPLOYED && player.online() != online) {
            // A disconnect keeps a paid creeper's ticket: a deliberate return keeps it too, so dropping the connection
            // gains nothing a return would not. One racing a landing it never reached cancels the sortie instead.
            connected = endSortie(before.rules(), connected, deployCooldownNanos(before.rules()), false);
        }
        players.put(playerId, connected);
        RoundPhase phase = before.phase();
        long remaining = before.remainingPhaseNanos();
        if (phase == RoundPhase.COUNTDOWN && readyOnline(players) == 0) {
            phase = RoundPhase.WAITING;
            remaining = 0;
            players.replaceAll((id, p) -> p.withReady(false));
        }
        return proposal(eventId, online ? "ONLINE" : "OFFLINE", before, phase, remaining, players, before.result(), false);
    }

    /**
     * Atomically commits all actual deaths, their revival rewards and the resulting phase.
     * completion is supplied only by the adapter's verified first-dragon arbiter for this batch.
     */
    public RoundTransition proposeDeathBatch(UUID eventId, UUID roundId, List<RoundDeath> deaths,
            RoundResult completion) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        requireOpenRescue(before);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale death round");
        deaths = List.copyOf(deaths);
        if (deaths.isEmpty() && completion == null) throw new IllegalArgumentException("Empty death batch");
        if (completion != null && completion.kind() != RoundResult.Kind.COMPLETED) {
            throw new IllegalArgumentException("Only verified completion may override death settlement");
        }
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        var victims = new java.util.HashSet<UUID>();
        var defeats = new java.util.ArrayList<RoundDeath>();
        UUID damageBatch = null;
        for (RoundDeath death : deaths) {
            if (!victims.add(death.playerId())) throw new IllegalArgumentException("Duplicate batch victim");
            Participant player = requirePlayer(before, death.playerId());
            // An earlier commit (a kill's recall, a disconnect) already ended this exact sortie after
            // the death was captured: that outing is settled, so this body's death changes nothing more.
            if (player.role() == ParticipantRole.MONSTER_LOBBY && death.lifeSequence() == player.lifeSequence()
                    && death.deploymentSequence() != 0 && death.deploymentSequence() == player.monsterDeploymentSequence()) continue;
            if (player.lifeSequence() != death.lifeSequence()
                    || player.monsterDeploymentSequence() != death.deploymentSequence()
                    || player.role() != ParticipantRole.HUMAN_ACTIVE && player.role() != ParticipantRole.MONSTER_DEPLOYED) {
                throw new IllegalStateException("Stale death identity");
            }
            if (death.cause().isPresent()) {
                CombatEvent cause = death.cause().get();
                if (!cause.roundId().equals(roundId)) throw new IllegalStateException("Stale lethal event");
                if (damageBatch != null && !damageBatch.equals(cause.batchId())) {
                    throw new IllegalArgumentException("Deaths must belong to one native damage batch");
                }
                damageBatch = cause.batchId();
            }
            if (player.role().isActiveHuman()) {
                players.put(player.id(), player.fallToMonster(deployCooldownNanos(before.rules()),
                        becameMonster(before.rules(), player, Bounty.standing(before.rules(),
                                before.participants(), player.id()).stars(), belongingsKept(before, death))));
            } else {
                // A defeat no longer benches the monster: only the humans it locks get their respite (applied below).
                players.put(player.id(), endSortie(before.rules(), player, 0));
                defeats.add(death);
            }
        }
        // Judge against identity at lethal collection, before applying this batch's human deaths. The credit is
        // the vanilla kill credit, so a fall or burn shortly after a player's hit still counts. Every ended human
        // life releases one totem: a qualifying monster gains it, anything else drops it where the human fell (a
        // human's kill, or unclaimed). A settling batch keeps no registration.
        var looseTotems = new LinkedHashMap<>(before.looseTotems());
        var releases = new LinkedHashMap<UUID, TotemDrop.Release>();
        for (RoundDeath death : deaths) {
            TotemDrop.release(before, death).ifPresent(release -> {
                releases.put(death.playerId(), release);
                release(before, players, looseTotems, release, death.playerId(), death.lifeSequence(),
                        death.drop(), death.trophy());
                // The kill the head goes with is the one the records count (a 头号猎手 of the round).
                if (release instanceof TotemDrop.Release.ToMonster monster) players.computeIfPresent(monster.owner(),
                        (id, owner) -> owner.creditMonsterKill(before.challengeNanos()));
            });
        }
        // Use vanilla's player-damage memory captured at death, including subsequent environmental damage.
        for (RoundDeath death : deaths) {
            if (before.participants().get(death.playerId()).role() != ParticipantRole.MONSTER_DEPLOYED
                    || !death.recentlyHurtByPlayer()) continue;
            // A stronger human's kill pays more; a kill nobody is credited with pays the plainest.
            int killerStars = humanKiller(before, players, victims, death)
                    .map(killer -> Bounty.standing(before.rules(), before.participants(), killer.id()).stars()).orElse(1);
            players.put(death.playerId(), creditCoins(before.rules(), players.get(death.playerId()),
                    MonsterCoins.killedByHuman(before.rules(), killerStars)));
        }
        var standings = Bounty.standings(before.rules(), before.participants());
        for (RoundDeath death : defeats) {
            lockedBy(before, players, victims, death).ifPresent(human -> players.put(death.playerId(),
                    players.get(death.playerId()).withHuntLock(human, HuntPressure.lockNanos(lockStars(before, standings, human, death)))));
        }
        for (RoundDeath death : deaths) {
            humanKiller(before, players, victims, death).ifPresent(killer -> players.put(killer.id(),
                    killer.withThreat(killer.threat().killedMonster(killer.lifeSequence()))));
            // A human felled by another scores the victim's stars before this batch ended its life.
            humanSlayer(before, players, victims, death).ifPresent(killer -> players.put(killer.id(),
                    killer.withThreat(killer.threat().killedHuman(killer.lifeSequence(),
                            standings.getOrDefault(death.playerId(), Bounty.Standing.NONE).stars()))));
        }
        if (completion != null) {
            return withReleases(proposal(eventId, "DEATH_BATCH", before, RoundPhase.SETTLING,
                    millisToNanos(before.rules().successCelebrationMillis()), withoutEntitlements(players), completion, false),
                    releases);
        }
        if (!hasHuman(players)) {
            return withReleases(lastHumanGone(eventId, "DEATH_BATCH", before, players, "ALL_HUMANS_DEAD", false, looseTotems),
                    releases);
        }
        // With humans left the phase follows from who is still connected; see live().
        return withReleases(proposal(eventId, "DEATH_BATCH", before, RoundPhase.RUNNING, 0, players, null, false,
                before.timingUncertain(), withLooseTotems(before, looseTotems)), releases);
    }

    /**
     * {@code transition}, now the pending one, carrying where each struck life's totem went
     * ({@link RoundTransition#totemReleases}), so the platform reads the engine's own judgement rather than guessing it.
     */
    private RoundTransition withReleases(RoundTransition transition, Map<UUID, TotemDrop.Release> releases) {
        if (releases.isEmpty()) return transition;
        pending = new RoundTransition(transition.eventId(), transition.eventType(), transition.before(), transition.after(),
                transition.capturedNanos(), releases);
        return pending;
    }

    /**
     * Applies one released totem (docs/plan/复生图腾守恒.md 1.1): a monster's is paid as a kill; a dropped one registers
     * the adapter's {@code drop}, the totem it prepared at the death or the save whatever it judged then, with its place,
     * and the adapter makes it lie there. Without one nothing lies there to take.
     * A prepared {@code trophy} only ever goes to the monster, and silently to nobody when the round cannot take it: a
     * death batch never fails over a head.
     */
    private static void release(RoundSnapshot before, Map<UUID, Participant> players, Map<UUID, LooseTotem> looseTotems,
            TotemDrop.Release release, UUID victim, int life, Optional<TotemDropSpot> drop, Optional<Trophy> trophy) {
        switch (release) {
            case TotemDrop.Release.ToMonster monster -> {
                // The totem itself is the reward for a human's head (docs/plan/流浪商人与绿宝石.md 1.1): no bounty.
                trophy.filter(head -> !Trophies.full(players) && !Trophies.owned(players, head.id()))
                        .ifPresent(head -> players.computeIfPresent(monster.owner(),
                                (id, owner) -> owner.withTrophies(owner.trophies().plusHeld(head))));
                rewardMonsterKill(before.rules(), players, monster.owner());
            }
            case TotemDrop.Release.Dropped dropped -> drop.ifPresent(spot -> looseTotems.putIfAbsent(spot.token(),
                    new LooseTotem(victim, life, dropped.source(), dropped.killer(), before.challengeNanos(), spot.place())));
        }
    }

    /**
     * A player of this round takes a registered loose totem (docs/plan/复生图腾守恒.md 1.4): an online active human of
     * this life, or an online monster out on this sortie, but never the very human life that released it. The token
     * leaves the registry; a human gains one charge, a monster is paid exactly as for a kill (one charge, and in a coin
     * round the sortie ends so it revives first). A balance already at {@link Integer#MAX_VALUE} stays there.
     */
    public RoundTransition proposeLooseTotemPickup(UUID eventId, UUID roundId, UUID token, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        Objects.requireNonNull(token);
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        requireOpenRescue(before);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("轮次已改变，请重新拾取。");
        Participant player = requirePlayer(before, playerId);
        boolean monster = player.role() == ParticipantRole.MONSTER_DEPLOYED;
        requireLife(player, monster ? ParticipantRole.MONSTER_DEPLOYED : ParticipantRole.HUMAN_ACTIVE, expectedLifeSequence);
        if (monster && player.monsterDeploymentSequence() != expectedDeploymentSequence) {
            throw new IllegalStateException("这次出击已经结束。");
        }
        if (!player.online()) throw new IllegalStateException("离线玩家不能拾取命运图腾。");
        LooseTotem totem = before.looseTotem(token).orElseThrow(() -> new IllegalStateException("这个命运图腾已被拾取或已消失。"));
        if (totem.ownedBy(player)) throw new IllegalStateException("用掉命运图腾的这条命不能把它捡回来。");
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        if (monster) rewardMonsterKill(before.rules(), players, playerId);
        else if (player.revivalCharges() < Integer.MAX_VALUE) players.put(playerId, player.addRevivalCharges(1));
        var looseTotems = new LinkedHashMap<>(before.looseTotems());
        looseTotems.remove(token);
        return proposal(eventId, "TOTEM_PICKUP", before, before.phase(), before.remainingPhaseNanos(), players,
                before.result(), false, before.timingUncertain(), withLooseTotems(before, looseTotems));
    }

    /** The event type of {@link #proposeLooseTotemMoved}. */
    public static final String TOTEM_MOVED = "TOTEM_MOVED";

    /**
     * The registered loose totem {@code token} now lies at {@code place} (the void returned it, water or a fall carried
     * it): its registration follows, so who is near it and where the locator bar points read the new place. Nothing else of the
     * totem changes, and the round's {@link TotemLedger#total} neither. Refused for another round, a round no longer
     * running or rescuing, or a token that is not registered (taken, returned, or never committed): the platform checks
     * these against the committed round, which the queued event applies to, and settles anything stale as a checkpoint
     * instead. Like {@link #proposeThreatMilestone}, and unlike an action, an expired rescue does not refuse it: the
     * platform cannot see the deadline pass between its check and the event's time, and a stale place harms nothing.
     */
    public RoundTransition proposeLooseTotemMoved(UUID eventId, UUID roundId, UUID token, TotemPlace place) {
        Objects.requireNonNull(eventId); Objects.requireNonNull(roundId);
        Objects.requireNonNull(token); Objects.requireNonNull(place);
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale round for a moved totem");
        LooseTotem totem = before.looseTotem(token).orElseThrow(() -> new IllegalStateException("Unregistered loose totem"));
        var looseTotems = new LinkedHashMap<>(before.looseTotems());
        looseTotems.put(token, totem.movedTo(place));
        return proposal(eventId, TOTEM_MOVED, before, before.phase(), before.remainingPhaseNanos(), before.participants(),
                before.result(), false, before.timingUncertain(), withLooseTotems(before, looseTotems));
    }

    /**
     * A revival totem already saved this human in the world; the ledger follows. Total by design: the event
     * sits in the adapter's critical queue, so any stale or unqualified state (another round or phase, a
     * changed life, no charge left) commits {@code TOTEM_SAVE_VOID}, which changes no participant, instead of
     * failing. A valid save spends one charge without ending the life and releases one totem as the same hit's death
     * would ({@link TotemDrop#release}): a monster it credits is paid exactly as for killing this human; otherwise
     * {@code drop}, the totem the adapter prepared at the save and where, is registered for others to take, whether a human
     * forced it out or the environment did. Nothing is registered by a void save, so it leaves no takeable drop.
     */
    public RoundTransition proposeTotemSave(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence,
            Optional<CombatOrigin> killCredit, Optional<TotemDropSpot> drop) {
        Objects.requireNonNull(eventId); Objects.requireNonNull(roundId);
        Objects.requireNonNull(playerId); Objects.requireNonNull(killCredit); Objects.requireNonNull(drop);
        RoundSnapshot before = capture();
        Participant player = before.participants().get(playerId);
        boolean open = before.phase() == RoundPhase.RUNNING
                || before.phase() == RoundPhase.RESCUE && before.remainingPhaseNanos() > 0;
        if (!before.roundId().equals(roundId) || !open
                || player == null || player.role() != ParticipantRole.HUMAN_ACTIVE
                || player.lifeSequence() != expectedLifeSequence || player.revivalCharges() == 0) {
            return proposal(eventId, "TOTEM_SAVE_VOID", before, before.phase(), before.remainingPhaseNanos(),
                    before.participants(), before.result(), false);
        }
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.spendRevivalCharge());
        var looseTotems = new LinkedHashMap<>(before.looseTotems());
        var releases = new LinkedHashMap<UUID, TotemDrop.Release>();
        TotemDrop.release(before, playerId, killCredit).ifPresent(release -> {
            releases.put(playerId, release);
            release(before, players, looseTotems, release, playerId, expectedLifeSequence, drop, Optional.empty());
        });
        return withReleases(proposal(eventId, "TOTEM_SAVE", before, before.phase(), before.remainingPhaseNanos(), players,
                before.result(), false, before.timingUncertain(), withLooseTotems(before, looseTotems)), releases);
    }

    /**
     * A monster in the camp spends its revival entitlement and starts a new human life. Like an entry, the revived human
     * stays entering until the platform has safely installed the empty human profile and confirms it landed
     * ({@link #proposeOnline}), so the time spent finding a spot and teleporting does not count.
     */
    public RoundTransition proposeRevival(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        if (!player.revivalEntitled()) throw new IllegalStateException("No revival entitlement");
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.revive());
        return proposal(eventId, "REVIVAL", before, RoundPhase.RUNNING, 0, players, null, false);
    }

    public RoundTransition proposeMonsterRole(UUID eventId, UUID roundId, UUID playerId,
            int life, int sortie, MonsterRole role) {
        RoundSnapshot before = capture();
        var player = requireMonster(before, roundId, playerId, life, sortie, ParticipantRole.MONSTER_LOBBY);
        requireNoRevival(player);
        Objects.requireNonNull(role);
        player = unlockSortie(before, player, role);
        return monsterProposal(eventId, "MONSTER_SELECTION", before,
                chooseRole(abandonPause(player, role).selectMonsterRole(role)));
    }

    /**
     * Pays the creeper booth to charge this monster's unlocked creeper ticket. Bought during a paused sortie, the
     * parked body resumes charged.
     */
    public RoundTransition proposeCreeperCharge(UUID eventId, UUID roundId, UUID playerId, int life, int sortie,
            int expectedPrice) {
        RoundSnapshot before = capture();
        var player = requireMonster(before, roundId, playerId, life, sortie, ParticipantRole.MONSTER_LOBBY);
        requireNoRevival(player);
        if (player.monsterRole() != CreeperTicket.ROLE) throw new IllegalStateException("请先选择苦力怕。");
        int price = MonsterCoins.creeperChargePrice(before.rules());
        if (price != expectedPrice) throw new IllegalStateException("价格已变化，请重新右键苦力怕展位。");
        return monsterProposal(eventId, "CREEPER_CHARGE", before,
                player.withWallet(player.wallet().chargeCreeper(price)));
    }

    /** Lightning struck a deployed paid creeper: its ticket is charged for free, as a native creeper's would be. */
    public RoundTransition proposeCreeperStruck(UUID eventId, UUID roundId, UUID playerId, int life, int sortie) {
        RoundSnapshot before = capture();
        var player = requireMonster(before, roundId, playerId, life, sortie, ParticipantRole.MONSTER_DEPLOYED);
        if (player.monsterRole() != CreeperTicket.ROLE
                || player.wallet().creeperTicket() != CreeperTicket.PLAIN)
            throw new IllegalStateException("只有出击中、尚未带电的付费苦力怕会被雷劈带电。");
        return monsterProposal(eventId, "CREEPER_STRUCK", before, player.withWallet(player.wallet().struckByLightning()));
    }

    public RoundTransition proposePersonalHunt(UUID eventId, dev.rushorrot.core.hunt.PersonalHuntRequest request, int sortie) {
        RoundSnapshot before = capture();
        if (!request.hunterMatches(before, ParticipantRole.MONSTER_LOBBY, sortie)
                || !request.targetMatches(before) || sortie < request.initialSortie())
            throw new IllegalStateException("追猎目标、生命或发起身份已改变。");
        Participant hunter = before.participants().get(request.hunter());
        int stars = Bounty.standing(before.rules(), before.participants(), request.target()).stars();
        requireSortieTicket(hunter);
        if (!hunter.monsterRole().hunts(stars))
            throw new Refusal.Exception(Refusal.CREEPER_LOW_STARS, "苦力怕只追三星以上的人类。");
        if (hunter.huntLockNanos(request.target()) > 0)
            throw new Refusal.Exception(Refusal.HUNT_LOCKED, "这只怪物在追猎这名人类时阵亡，锁定尚未结束。");
        if (huntersOn(before, request.target()) >= HuntPressure.concurrentHunters(stars))
            throw new Refusal.Exception(Refusal.HUNT_FULL, "追猎这名人类的怪物已满。");
        var deployed = deployMonster(before, request.round(), request.hunter(), request.hunterLife(), sortie,
                Sortie.onto(request.target()));
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(deployed.id(), deployed);
        return proposal(eventId, "MONSTER_DEPLOY", before, before.phase(), before.remainingPhaseNanos(), players, before.result(), false);
    }

    /** Monsters already out on {@code human}, sent there from the camp. */
    public static int huntersOn(RoundSnapshot snapshot, UUID human) {
        Objects.requireNonNull(human);
        return (int) snapshot.participants().values().stream()
                .filter(p -> p.role() == ParticipantRole.MONSTER_DEPLOYED && p.quarry().filter(human::equals).isPresent()).count();
    }

    private static Participant deployMonster(RoundSnapshot before, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, Sortie onto) {
        requireOpenRescue(before);
        if (before.adminPaused()) throw new Refusal.Exception(Refusal.PAUSED, "比赛已暂停，暂时不能出击。");
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence,
                ParticipantRole.MONSTER_LOBBY);
        requireNoRevival(player);
        if (player.monsterCooldownNanos() != 0) throw new IllegalStateException("Monster deployment cooldown has not elapsed");
        return player.deployMonster(onto).withWallet(player.wallet().deploy(before.rules(), player.monsterRole()));
    }

    /**
     * A human life reached a native advancement. Only scored milestones change anything; one already counted
     * for this life, or an earlier life's late report, leaves the round untouched.
     */
    public RoundTransition proposeThreatMilestone(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence,
            String advancement) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale milestone round");
        Participant player = requirePlayer(before, playerId);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        if (player.role() == ParticipantRole.HUMAN_ACTIVE
                && player.lifeSequence() == expectedLifeSequence) {
            players.put(playerId, player.withThreat(player.threat().reached(expectedLifeSequence, advancement)));
        }
        return proposal(eventId, "THREAT_MILESTONE", before, before.phase(), before.remainingPhaseNanos(), players, before.result(), false);
    }

    /** Event type of {@link #proposeDeed}. */
    public static final String DEED = "DEED";

    /**
     * {@code playerId}'s life {@code expectedLifeSequence} did {@code note} (本轮事迹, docs/plan/复生补给解锁与商人对话.md
     * 1.1): a deed joins the round's deeds, a structure reached replaces the one of its kind recorded before. Like
     * {@link #proposeThreatMilestone}, a stale report (another life, not an active human) or a deed already recorded
     * leaves the participants untouched instead of failing, so repeating it is harmless; the platform asks
     * {@link #deedChanges} first and only proposes one that changes the round. Only a stale round id is refused.
     */
    public RoundTransition proposeDeed(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence, Deeds.Note note) {
        Objects.requireNonNull(note);
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale deed round");
        Participant player = requirePlayer(before, playerId);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        if (deedChanges(before, playerId, expectedLifeSequence, note)) players.put(playerId, player.withDeeds(player.deeds().with(note)));
        return proposal(eventId, DEED, before, before.phase(), before.remainingPhaseNanos(), players, before.result(), false);
    }

    /**
     * Whether {@code note} would change {@code round}: a live round, {@code playerId} the active human living
     * {@code lifeSequence}, and not recorded yet. A monster out on a sortie, a body in the camp or another life never
     * records a deed.
     */
    public static boolean deedChanges(RoundSnapshot round, UUID playerId, int lifeSequence, Deeds.Note note) {
        var player = round.participants().get(playerId);
        return (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE) && round.result() == null
                && player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && player.lifeSequence() == lifeSequence
                && player.deeds().with(note) != player.deeds();
    }

    /** Event type of {@link #proposeEndPortalEntry}. */
    public static final String END_PORTAL_ENTRY = "END_PORTAL_ENTRY";

    /**
     * {@code playerId} entered the round's End from its overworld through the End portal centred on {@code place}
     * (末地传送门公布). The change and what the platform says about it are {@link EndPortalReveal#enter} on this
     * transition's {@code before}: the platform recomputes that {@link EndPortalReveal.Entry} from the committed
     * transition. Like {@link #proposeDeed}, an entry that means nothing (not a valid human, a round no
     * longer live) leaves the round untouched instead of failing; only a stale round id is refused.
     */
    public RoundTransition proposeEndPortalEntry(UUID eventId, UUID roundId, UUID playerId, EndPortalPlace place) {
        Objects.requireNonNull(playerId); Objects.requireNonNull(place);
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale End portal round");
        var entry = EndPortalReveal.enter(before, playerId, place);
        return proposal(eventId, END_PORTAL_ENTRY, before, before.phase(), before.remainingPhaseNanos(), before.participants(),
                before.result(), false, before.timingUncertain(), before.commons().withEndPortals(entry.next()));
    }

    /** Event type of {@link #proposeFortressDiscovery}. */
    public static final String FORTRESS_DISCOVERY = "FORTRESS_DISCOVERY";

    /**
     * {@code playerId}'s life {@code expectedLifeSequence} walked into the nether fortress started in {@code start}, whose
     * markers aim at {@code anchor} (下界要塞的发现与公布, docs/plan/命运图腾与下界要塞.md §3). The change and what the
     * platform says about it are {@link FortressReveal#discover} on this transition's {@code before}: the platform
     * recomputes that {@link FortressReveal.Discovery} from the committed transition to tell whether the reporter became
     * its discoverer. Like {@link #proposeEndPortalEntry}, a report that means nothing (not that life of an active human,
     * a round no longer live, a fortress discovered already) leaves the round untouched instead of failing; only a stale
     * round id is refused. A fortress among the reporter's deeds is {@link #proposeDeed}'s, apart from this.
     */
    public RoundTransition proposeFortressDiscovery(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence,
            NetherFortresses.Start start, StructurePlace anchor) {
        Objects.requireNonNull(playerId); Objects.requireNonNull(start); Objects.requireNonNull(anchor);
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale fortress round");
        var discovery = FortressReveal.discover(before, playerId, expectedLifeSequence, start, anchor);
        return proposal(eventId, FORTRESS_DISCOVERY, before, before.phase(), before.remainingPhaseNanos(), before.participants(),
                before.result(), false, before.timingUncertain(), before.commons().withNetherFortresses(discovery.next()));
    }

    /** Event type of {@link #proposeSpawnerBroken}. */
    public static final String SPAWNER_BROKEN = "SPAWNER_BROKEN";

    /**
     * A spawner was removed at {@code place} in the round's nether, by anyone or anything ({@link FortressReveal#recordBrokenSpawner}
     * on this transition's {@code before}). A repeat, or a report once the round's world no longer stands, leaves the
     * round untouched instead of failing; only a stale round id is refused.
     */
    public RoundTransition proposeSpawnerBroken(UUID eventId, UUID roundId, StructurePlace place) {
        Objects.requireNonNull(place);
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale spawner round");
        var next = FortressReveal.recordBrokenSpawner(before, place);
        return proposal(eventId, SPAWNER_BROKEN, before, before.phase(), before.remainingPhaseNanos(), before.participants(),
                before.result(), false, before.timingUncertain(), before.commons().withNetherFortresses(next));
    }

    /** Event type of {@link #proposeArrowSpent}. */
    public static final String ARROW_SPENT = "ARROW_SPENT";
    /** Event type of {@link #proposeArrowRestar}. */
    public static final String ARROW_RESTAR = "ARROW_RESTAR";

    /**
     * A skeleton loosed one reserve arrow (备箭, docs/plan/骷髅专武.md §5.1) at {@code nowEpochMillis}. Only a landed
     * skeleton whose sortie bow has the skill stocks them ({@link #proposeMonsterLanded}); the stock is settled on its
     * quarry's current stars first, so a change of stars not yet recorded is counted from now. Refused without an arrow
     * to hand.
     */
    public RoundTransition proposeArrowSpent(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, long nowEpochMillis) {
        if (nowEpochMillis < 0) throw new IllegalArgumentException("Invalid epoch millis");
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_DEPLOYED);
        requireOpenRescue(before);
        var spent = stockedReserve(player).spend(HuntPressure.quarryStars(before, player.id()), nowEpochMillis)
                .orElseThrow(() -> new Refusal.Exception(Refusal.NO_ARROWS, "备箭已经用完。"));
        return monsterProposal(eventId, ARROW_SPENT, before, player.withSortie(player.sortie().withReserve(spent)));
    }

    /**
     * The skeleton's quarry changed stars: its reserve arrows move onto the new stars' table at {@code nowEpochMillis},
     * keeping what has already come ({@link Sortie.Reserve#restar}). Refused when the stock already is on that table.
     *
     * <p>A spend moves the stock by itself ({@link Sortie.Reserve#spend(int, long)}), but only at the spend's own moment:
     * this records the moment the platform saw the stars change, so the new table runs from then on rather than from
     * the next spend (a stock full under the old cap would otherwise never start filling toward a higher one). The
     * platform passes that moment and counts the move in its reading while it is queued, as it does a queued spend.
     */
    public RoundTransition proposeArrowRestar(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, long nowEpochMillis) {
        if (nowEpochMillis < 0) throw new IllegalArgumentException("Invalid epoch millis");
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_DEPLOYED);
        var recorded = stockedReserve(player);
        var reserve = recorded.restar(HuntPressure.quarryStars(before, player.id()), nowEpochMillis);
        if (reserve.equals(recorded)) throw new IllegalStateException("备箭已按目标当前星级计算。");
        return monsterProposal(eventId, ARROW_RESTAR, before, player.withSortie(player.sortie().withReserve(reserve)));
    }

    /** {@code player}'s reserve arrows as recorded; refused when it stocks none. */
    private static Sortie.Reserve stockedReserve(Participant player) {
        if (player.monsterRole() != MonsterRole.SKELETON || !player.wallet().bowArms().has(BowSkill.QUIVER))
            throw new IllegalStateException("这把弓没有备箭，把" + ShopOffer.ARMS_ASSAULT.title() + "升满才有。");
        return player.arrowReserve().orElseThrow(() -> new IllegalStateException("出击还没有落地，没有备箭。"));
    }

    public RoundTransition proposeMonsterReturn(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        return proposeMonsterReturn(eventId, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence, "");
    }

    /**
     * A deliberate return. With the platform's encoded {@code parkedBody} the sortie only pauses:
     * the body, worth, damage caps and price ladder continue at the next deployment. Without one the
     * sortie's gear and pricing reset with the return cooldown. Either way a creeper keeps its ticket.
     */
    public RoundTransition proposeMonsterReturn(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, String parkedBody) {
        Objects.requireNonNull(parkedBody);
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence,
                ParticipantRole.MONSTER_DEPLOYED);
        long cooldown = returnCooldownNanos(before.rules());
        var lobby = player.monsterLobby(cooldown);
        var returned = parkedBody.isEmpty() ? lobby.withWallet(player.wallet().endSortie())
                : lobby.withWallet(player.wallet().park(parkedBody));
        return monsterProposal(eventId, "MONSTER_RETURN", before, returned);
    }

    /** Adapter-only compensation after durable admission but before an outing actually opens. */
    public RoundTransition proposeMonsterDeployCancelled(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence,
                ParticipantRole.MONSTER_DEPLOYED);
        // A hunt the platform already put down has been used; only its ordinary ends settle it.
        if (!player.sortie().landing()) throw new IllegalStateException("出击已经落地，不能取消。");
        return monsterProposal(eventId, "MONSTER_DEPLOY_CANCELLED", before, neverLanded(before.rules(), player));
    }

    /**
     * The platform put the body down at its drop point, at {@code nowEpochMillis}. From here on the sortie counts as
     * used: a disconnect, death or recall ends it with what it carried spent, where before landing it would only have
     * been cancelled. A skeleton whose sortie bow has the reserve arrows lands with a full stock of them, a resumed
     * sortie's as much as a new one's (docs/plan/骷髅专武.md §5.1).
     */
    public RoundTransition proposeMonsterLanded(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, long nowEpochMillis) {
        if (nowEpochMillis < 0) throw new IllegalArgumentException("Invalid epoch millis");
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence,
                ParticipantRole.MONSTER_DEPLOYED);
        if (!player.sortie().landing()) throw new IllegalStateException("出击已经落地。");
        var reserve = player.monsterRole() == MonsterRole.SKELETON && player.wallet().bowArms().has(BowSkill.QUIVER)
                ? Optional.of(Sortie.Reserve.full(HuntPressure.quarryStars(before, playerId), nowEpochMillis))
                : Optional.<Sortie.Reserve>empty();
        return monsterProposal(eventId, "MONSTER_LANDED", before, player.withSortie(player.sortie().landed(reserve)));
    }

    public RoundTransition proposeMonsterDeath(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        return monsterReturn(eventId, "MONSTER_DEATH", roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
    }

    private RoundTransition monsterReturn(UUID eventId, String type, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence,
                ParticipantRole.MONSTER_DEPLOYED);
        return monsterProposal(eventId, type, before, endSortie(before.rules(), player, deployCooldownNanos(before.rules())));
    }

    private RoundTransition monsterProposal(UUID eventId, String type, RoundSnapshot before, Participant player) {
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(player.id(), player);
        return proposal(eventId, type, before, before.phase(), before.remainingPhaseNanos(), players, before.result(), false);
    }

    /**
     * Buffered damage credit from the adapter. Entries whose monster has since left that sortie,
     * or whose victim is no longer a living human of this round, are skipped rather than failing
     * the queued event.
     */
    public RoundTransition proposeMonsterDamageCoins(UUID eventId, UUID roundId, List<DamageCoins> entries) {
        RoundSnapshot before = capture();
        return proposal(eventId, "MONSTER_DAMAGE_COINS", before, before.phase(), before.remainingPhaseNanos(),
                creditDamageCoins(before, roundId, entries), before.result(), false);
    }

    /**
     * The participants after crediting {@code entries} onto {@code before}. The adapter also uses
     * this to project damage it has not committed yet, so a monster's worth never lags its hits.
     */
    public static Map<UUID, Participant> creditDamageCoins(RoundSnapshot before, UUID roundId, List<DamageCoins> entries) {
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        boolean open = before.roundId().equals(roundId) && (before.phase() == RoundPhase.RUNNING || before.phase() == RoundPhase.RESCUE);
        if (!open) return players;
        long cap = Math.multiplyExact((long) before.rules().intValue(MonsterCoins.DAMAGE_CAP), 1000L);
        long gatherCapMilli = Math.multiplyExact((long) before.rules().intValue(MonsterCoins.GATHER_CAP), 1000L);
        for (DamageCoins entry : List.copyOf(entries)) {
            Participant owner = players.get(entry.owner());
            Participant victim = before.participants().get(entry.victim());
            // A sortie ended by return, disconnect or recall still owns the damage it dealt before
            // ending; the next deployment advances the sequence and clears that sortie's credit.
            if (owner == null || victim == null || owner.id().equals(victim.id())
                    || owner.role() != ParticipantRole.MONSTER_DEPLOYED && owner.role() != ParticipantRole.MONSTER_LOBBY
                    || owner.lifeSequence() != entry.ownerLife() || owner.monsterDeploymentSequence() != entry.sortie()
                    || !victim.role().isActiveHuman() && victim.role() != ParticipantRole.MONSTER_LOBBY) continue;
            // The weight was fixed where the hit landed: a killing blow keeps the stars its victim died with.
            int bounty = Math.min(entry.bountyPermille(), Bounty.maxPermille(before.rules()));
            players.put(owner.id(), owner.withWallet(owner.wallet().creditDamage(entry.victim(), entry.damageMilli(), bounty, cap)
                    .creditGather(entry.victim(), entry.gatherHits(), bounty, gatherCapMilli)));
        }
        return players;
    }

    /**
     * Read-only replay of credit the adapter has not committed yet, on the formal path's clock: the
     * pending transition counts as accepted, each queued batch is credited at its own event time as
     * drainEvent's capture() would, and still-buffered entries at {@code now}. Engine state is untouched.
     */
    public RoundSnapshot projectDamageCoins(List<QueuedDamageCoins> queued, UUID roundId, List<DamageCoins> buffered, long now) {
        RoundSnapshot base = pending == null ? committed : pending.after();
        long start = pending == null ? boundary : pending.capturedNanos();
        for (QueuedDamageCoins batch : List.copyOf(queued)) {
            long time = Math.max(start, batch.time());
            base = credited(project(base, start, time), batch.roundId(), batch.entries());
            start = time;
        }
        return credited(project(base, start, Math.max(start, now)), roundId, buffered);
    }

    private static RoundSnapshot credited(RoundSnapshot base, UUID roundId, List<DamageCoins> entries) {
        if (entries.isEmpty()) return base;
        return new RoundSnapshot(base.roundId(), base.sequence(), base.seed(), base.version(), base.rules(), base.phase(),
                base.pauseReason(), base.challengeNanos(), base.remainingPhaseNanos(),
                creditDamageCoins(base, roundId, entries), base.cleanShutdown(), base.timingUncertain(), base.result(),
                base.commons(), base.adminPaused(), base.joinOrder());
    }

    /** A flushed damage batch waiting in the adapter's event queue, credited at its own event time. */
    public record QueuedDamageCoins(long time, UUID roundId, List<DamageCoins> entries) {
        public QueuedDamageCoins {
            Objects.requireNonNull(roundId);
            entries = List.copyOf(entries);
        }
    }

    /**
     * One buffered damage observation: actual milli-health a sortie took from one human, weighted by the
     * victim's bounty at the moment of the hit, and how many of its arrow hits that did damage the skeleton's
     * gathering skill may count ({@link MonsterWallet#creditGather}; the wallet ignores them without the skill).
     */
    public record DamageCoins(UUID owner, int ownerLife, int sortie, UUID victim, int bountyPermille, long damageMilli,
                              int gatherHits) {
        public DamageCoins {
            Objects.requireNonNull(owner); Objects.requireNonNull(victim);
            if (damageMilli < 0 || gatherHits < 0 || damageMilli == 0 && gatherHits == 0)
                throw new IllegalArgumentException("Damage credit must be positive");
            if (bountyPermille < 1000) throw new IllegalArgumentException("Bounty weight below the plain rate");
        }

        /** Damage alone, with no hit for gathering. */
        public DamageCoins(UUID owner, int ownerLife, int sortie, UUID victim, int bountyPermille, long damageMilli) {
            this(owner, ownerLife, sortie, victim, bountyPermille, damageMilli, 0);
        }
    }

    public RoundTransition proposeShopPurchase(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, ShopOffer offer, int expectedPrice) {
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        // A totem in hand leaves only the way back to the race: the wandering trader's revival supplies, and only them.
        if (player.revivalEntitled() != offer.revival()) {
            if (player.revivalEntitled()) throw new Refusal.Exception(Refusal.REVIVAL_FIRST, REVIVAL_FIRST);
            throw new IllegalStateException("复生补给只卖给持有命运图腾的怪物。");
        }
        // A locked supply is laid out but never sold: its unlock is something this participant did as a human this round.
        if (!offer.unlocked(player.deeds())) throw new IllegalStateException(offer.title() + "还没有解锁。");
        return monsterProposal(eventId, "SHOP_PURCHASE_" + offer.name(), before, player.withWallet(
                player.wallet().buy(before.rules(), player.monsterRole(), offer, expectedPrice)));
    }

    /**
     * The witch's totem trade (docs/plan/复生补给解锁与商人对话.md 6): a camp monster whose totem spending reached
     * {@link TotemTrade#spendThreshold} pays {@link TotemTrade#PRICE} coin for one revival totem from her stock, which
     * starts that spending over, and then revives as any holder does. Refused with {@link Refusal#REVIVAL_FIRST} while it
     * already holds one, {@link Refusal#TOTEM_SPEND_SHORT} below the threshold (even with nothing in stock),
     * {@link Refusal#TOTEM_OUT_OF_STOCK} and {@link Refusal#NOT_ENOUGH_COINS}. The totem moves from the stock to the buyer,
     * so {@link TotemLedger#total} is unchanged.
     */
    public RoundTransition proposeTotemTrade(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        var availability = TotemTrade.availability(before, playerId);
        var obstacles = availability.obstacles();
        if (obstacles.contains(TotemTrade.Obstacle.HOLDS_TOTEM)) throw new Refusal.Exception(Refusal.REVIVAL_FIRST, REVIVAL_FIRST);
        if (obstacles.contains(TotemTrade.Obstacle.SPEND_SHORT)) {
            throw new Refusal.Exception(Refusal.TOTEM_SPEND_SHORT, "消费额度还差 " + availability.spendShort() + " 枚怪物币。");
        }
        if (obstacles.contains(TotemTrade.Obstacle.OUT_OF_STOCK)) throw new Refusal.Exception(Refusal.TOTEM_OUT_OF_STOCK, "女巫手上没有命运图腾。");
        if (obstacles.contains(TotemTrade.Obstacle.NOT_ENOUGH_COINS)) {
            throw new Refusal.Exception(Refusal.NOT_ENOUGH_COINS, "怪物币不足：需要 " + TotemTrade.PRICE + " 枚。");
        }
        if (!obstacles.isEmpty()) throw new IllegalStateException("图腾交易现在不可用：" + obstacles);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.tradeTotem());
        return proposal(eventId, "TOTEM_TRADE", before, before.phase(), before.remainingPhaseNanos(), players,
                before.result(), false, before.timingUncertain(),
                before.commons().withWitchTotemStock(before.witchTotemStock() - 1));
    }

    /**
     * A merchant's once-a-round talk ({@code memo}) opened for this player: it is given once per round, across lives, and
     * counts as given the moment it opens, closing it unread included.
     */
    public RoundTransition proposeMerchantMemo(UUID eventId, UUID roundId, UUID playerId, MerchantRecord.Memo memo) {
        Objects.requireNonNull(memo);
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale merchant memo round");
        Participant player = requirePlayer(before, playerId);
        if (player.merchant().seen(memo)) throw new IllegalStateException("这段对话本轮已经看过：" + memo);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.withMerchant(player.merchant().with(memo)));
        return proposal(eventId, "MERCHANT_MEMO_" + memo.name(), before, before.phase(), before.remainingPhaseNanos(), players,
                before.result(), false);
    }

    /**
     * A camp monster takes what a merchant owes it ({@link Claim}, docs/plan/复生补给解锁与商人对话.md 4): the coin fund at
     * the witch, the death's emeralds at the wandering trader, and the witch's rebate only while holding a revival totem.
     * Refused with {@link Refusal#NOTHING_TO_CLAIM} when nothing of it waits.
     */
    public RoundTransition proposeMerchantClaim(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, Claim claim) {
        Objects.requireNonNull(claim);
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        if (claim == Claim.REBATE && !player.revivalEntitled()) throw new IllegalStateException("返利要拿到命运图腾后才能领取。");
        return monsterProposal(eventId, "MERCHANT_CLAIM_" + claim.name(), before, player.withWallet(player.wallet().claim(claim)));
    }

    /**
     * The witch's exchange for a camp monster holding a revival totem (docs/plan/复生补给解锁与商人对话.md 3.7):
     * {@code emeralds} emeralds for {@link Emeralds#COINS_PER_EMERALD} coins each. Not spending: no rebate, and nothing
     * toward her totem trade.
     */
    public RoundTransition proposeEmeraldExchange(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, int emeralds) {
        RoundSnapshot before = capture();
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        if (!player.revivalEntitled()) throw new IllegalStateException("女巫只和持有命运图腾的怪物兑换绿宝石。");
        return monsterProposal(eventId, "EMERALD_EXCHANGE", before, player.withWallet(player.wallet().exchange(emeralds)));
    }

    /** The revived life {@code life} has received its landing supplies: the bonus chest and any longer blessing. */
    public RoundTransition proposeRevivalSupplyLanded(UUID eventId, UUID roundId, UUID playerId, int life) {
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale revival supply round");
        Participant player = requirePlayer(before, playerId);
        if (player.lifeSequence() != life || player.role() != ParticipantRole.HUMAN_ACTIVE || !player.merchant().landingPending(life))
            throw new IllegalStateException("复生补给已交付或已不属于当前生命。");
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.withMerchant(player.merchant().withLanded()));
        return proposal(eventId, "REVIVAL_SUPPLY_LANDED", before, before.phase(), before.remainingPhaseNanos(), players, before.result(), false);
    }

    public RoundTransition proposeMonsterCoinDrop(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, int count) {
        RoundSnapshot before = capture();
        Participant player = requireCoinHolder(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        return monsterProposal(eventId, "MONSTER_COIN_DROP", before, player.withWallet(player.wallet().spendCoins(count)));
    }

    public RoundTransition proposeMonsterCoinPickup(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, int count) {
        RoundSnapshot before = capture();
        Participant player = requireCoinHolder(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        if (count <= 0 || (long) player.wallet().coins() + count > Integer.MAX_VALUE)
            throw new IllegalArgumentException("怪物币数量无效或超出余额上限。");
        return monsterProposal(eventId, "MONSTER_COIN_PICKUP", before, player.withWallet(player.wallet().credit(count)));
    }

    private static Participant requireCoinHolder(RoundSnapshot before, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        // A gift is not a purchase: a monster holding a revival may still hand its coins on before the altar.
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        return player;
    }

    /** A camp monster throws one of its heads to the ground, for whichever camp monster takes it ({@link #proposeTrophyPickup}). */
    public RoundTransition proposeTrophyDrop(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, UUID trophyId) {
        Objects.requireNonNull(trophyId);
        RoundSnapshot before = capture();
        Participant player = requireTrophyHolder(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        if (player.trophies().held().stream().noneMatch(trophy -> trophy.id().equals(trophyId)))
            throw new IllegalStateException("你没有这个头颅。");
        return monsterProposal(eventId, "TROPHY_DROP", before, player.withTrophies(player.trophies().minusHeld(trophyId)));
    }

    /** A camp monster takes a head lying in the camp; the adapter knows the heads on the ground, the snapshot does not. */
    public RoundTransition proposeTrophyPickup(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, Trophy trophy) {
        Objects.requireNonNull(trophy);
        RoundSnapshot before = capture();
        Participant player = requireTrophyHolder(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        if (Trophies.owned(before.participants(), trophy.id())) throw new IllegalStateException("这个头颅已有人持有。");
        if (Trophies.full(before.participants())) throw new IllegalStateException("本轮的头颅数量已达上限。");
        return monsterProposal(eventId, "TROPHY_PICKUP", before, player.withTrophies(player.trophies().plusHeld(trophy)));
    }

    /** Rounds without monster coins have heads too, and a monster holding a revival may still hand its own on. */
    private static Participant requireTrophyHolder(RoundSnapshot before, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        return player;
    }

    /** The adapter rolls the native item first; this commit spends the key and keeps the result. */
    public RoundTransition proposeVaultOpen(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence,
            int expectedDeploymentSequence, ShopOffer key, MonsterWallet.GearSlot slot,
            java.util.Set<MonsterRole> roles, String item) {
        RoundSnapshot before = capture();
        Participant player = requireCampMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        if (!key.sellableTo(player.monsterRole())) throw new IllegalStateException("当前角色不能使用宝库。");
        return monsterProposal(eventId, "VAULT_OPEN_" + key.name(), before,
                player.withWallet(player.wallet().openVault(before.rules(), key, slot, roles, item)));
    }

    /**
     * A camp monster put a piece of its vault gear on, took it off, stored it in the locker or took it out (see
     * {@link MonsterWallet.GearMove}); as it is in the camp, so it is on the next sortie. Only putting on depends on the
     * role: any chosen monster may sort its gear.
     */
    public RoundTransition proposeGearMove(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence,
            int expectedDeploymentSequence, int serial, MonsterWallet.GearMove move) {
        Objects.requireNonNull(move);
        RoundSnapshot before = capture();
        Participant player = requireCampMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        if (move == MonsterWallet.GearMove.WEAR) {
            boolean wearable = player.wallet().gear().stream()
                    .anyMatch(piece -> piece.serial() == serial && piece.wearableBy(player.monsterRole()));
            if (!wearable) throw new IllegalStateException("当前角色穿不上这件装备。");
        }
        return monsterProposal(eventId, move.event(), before, player.withWallet(player.wallet().moveGear(serial, move)));
    }

    /**
     * A camp monster put {@code count} of {@code offer} in the locker or took them out (see
     * {@link MonsterWallet.GoodsMove}): what waits in the locker stays behind on sorties. As with gear, any chosen
     * monster may sort its goods, whichever role carries them.
     */
    public RoundTransition proposeGoodsMove(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence,
            int expectedDeploymentSequence, ShopOffer offer, int count, MonsterWallet.GoodsMove move) {
        Objects.requireNonNull(offer); Objects.requireNonNull(move);
        RoundSnapshot before = capture();
        Participant player = requireCampMonster(before, roundId, playerId, expectedLifeSequence, expectedDeploymentSequence);
        return monsterProposal(eventId, move.event(), before,
                player.withWallet(player.wallet().moveGoods(offer, count, move)));
    }

    private static Participant requireCampMonster(RoundSnapshot before, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence) {
        Participant player = requireMonster(before, roundId, playerId, expectedLifeSequence,
                expectedDeploymentSequence, ParticipantRole.MONSTER_LOBBY);
        requireOpenRescue(before);
        requireNoRevival(player);
        return player;
    }

    /** Diagnostic text of {@link Refusal#REVIVAL_FIRST}; player wording lives in the platform layer. */
    public static final String REVIVAL_FIRST = "你持有复生次数，请先到营地的复生祭坛待满 4 秒复生。";

    /** A monster holding a revival returns to the race instead of hunting on. */
    private static void requireNoRevival(Participant player) {
        if (player.revivalEntitled()) throw new Refusal.Exception(Refusal.REVIVAL_FIRST, REVIVAL_FIRST);
    }

    private static Participant revivalFirst(RulesConfig rules, Participant player) {
        return player.revivalEntitled() && player.role() == ParticipantRole.MONSTER_DEPLOYED
                ? endSortie(rules, player, deployCooldownNanos(rules)) : player;
    }

    /**
     * {@code stars}: what the human died with, read before its death is applied; the coin fund and the emeralds go by the
     * same stars, and both wait for the player to claim them (docs/plan/复生补给解锁与商人对话.md 4.1, 4.2). A human that
     * died holding a revival totem is owed no coin fund, as it may not hunt before reviving; when its belongings were not
     * kept either, the trader owes it {@link Emeralds#refit} more instead (docs/plan/持图腾阵亡的绿宝石补偿.md).
     */
    private static MonsterWallet becameMonster(RulesConfig rules, Participant human, int stars, boolean belongingsKept) {
        boolean entitled = human.revivalEntitled();
        int fund = entitled ? 0 : MonsterCoins.starter(rules, stars);
        int emeralds = Emeralds.starter(rules, stars) + (entitled && !belongingsKept ? Emeralds.refit(rules, stars) : 0);
        return human.wallet().becameMonster(stars, fund, emeralds);
    }

    /**
     * Whether this human death keeps the body's belongings for its next life: exactly when its totem goes to a monster
     * player, the judgement the adapter sealed the inventory by at death (RoundRuntime.keepBelongingsAtDeath), here taken
     * as it stands on commit like the totem itself.
     */
    private static boolean belongingsKept(RoundSnapshot before, RoundDeath death) {
        return TotemDrop.release(before, death).orElse(null) instanceof TotemDrop.Release.ToMonster;
    }

    /** Choosing another role gives up a paused sortie: its parked body could not become the new one. */
    private static Participant abandonPause(Participant player, MonsterRole role) {
        return player.wallet().hasParkedBody() && role != player.monsterRole()
                ? player.withWallet(player.wallet().endSortie()) : player;
    }

    private static Participant endSortie(RulesConfig rules, Participant player, long cooldown) {
        return endSortie(rules, player, cooldown, true);
    }

    /**
     * {@code spendTicket}: whether a paid creeper's ticket goes with the sortie (docs/plan/苦力怕付费解锁.md §1). A
     * sortie that never {@linkplain Sortie#landing landed} is cancelled instead, whatever ended it.
     */
    private static Participant endSortie(RulesConfig rules, Participant player, long cooldown, boolean spendTicket) {
        if (player.role() == ParticipantRole.MONSTER_DEPLOYED && player.sortie().landing()) return neverLanded(rules, player);
        var lobby = player.monsterLobby(cooldown);
        if (player.role() != ParticipantRole.MONSTER_DEPLOYED) return lobby;
        // A sortie not used up (a disconnect) keeps the paid creeper ticket, its charge included.
        var wallet = player.wallet().endSortie();
        if (spendTicket) wallet = wallet.spendSortie(player.monsterRole());
        return lobby.withWallet(wallet);
    }

    /** An outing that never opened: everything it froze, the creeper's ticket included, returns with no wait. */
    private static Participant neverLanded(RulesConfig rules, Participant player) {
        return player.monsterLobby(0).withWallet(player.wallet().cancelDeploy(rules));
    }

    /**
     * Picking a {@linkplain MonsterRole#paidSortie paid} role without a ticket buys one, while some online human is worth
     * hunting for it.
     */
    private static Participant unlockSortie(RoundSnapshot before, Participant player, MonsterRole role) {
        var rules = before.rules();
        if (player.wallet().sortieUnlocked(role)) return player;
        boolean hasQuarry = Bounty.standings(rules, before.participants()).entrySet().stream().anyMatch(entry ->
                role.hunts(entry.getValue().stars()) && before.participants().get(entry.getKey()).online());
        if (!hasQuarry) throw new Refusal.Exception(Refusal.CREEPER_NO_QUARRY, "场上还没有三星以上的人类，苦力怕暂时无人可追。");
        return player.withWallet(player.wallet().unlockSortie(role, MonsterCoins.creeperUnlockPrice(rules)));
    }

    private static void requireSortieTicket(Participant hunter) {
        if (!hunter.wallet().sortieUnlocked(hunter.monsterRole()))
            throw new Refusal.Exception(Refusal.CREEPER_LOCKED, "请先在展位解锁苦力怕出击资格。");
    }

    private static Participant chooseRole(Participant player) {
        return player.withWallet(player.wallet().chooseRole());
    }

    private static Participant creditCoins(RulesConfig rules, Participant player, int coins) {
        return coins > 0 ? player.withWallet(player.wallet().credit(coins)) : player;
    }

    /**
     * The human credited with killing a deployed monster player in this batch: the vanilla kill credit names a
     * human of this round who is still that same living life after the batch.
     */
    private static Optional<Participant> humanKiller(RoundSnapshot before, Map<UUID, Participant> after,
            java.util.Set<UUID> victims, RoundDeath death) {
        if (before.participants().get(death.playerId()).role() != ParticipantRole.MONSTER_DEPLOYED) return Optional.empty();
        return death.killCredit().flatMap(origin -> survivingHuman(before, after, victims, origin));
    }

    /**
     * The human credited with killing another human in this batch: exactly the kills that drop the victim's totem
     * ({@link TotemDrop#qualifies}), so a rising bounty and a dropped totem always go together, and only while the
     * killer is still that same living life after the batch (a dead killer's threat is gone anyway).
     */
    private static Optional<Participant> humanSlayer(RoundSnapshot before, Map<UUID, Participant> after,
            java.util.Set<UUID> victims, RoundDeath death) {
        if (!TotemDrop.qualifies(before, death.playerId(), death.killCredit())) return Optional.empty();
        return survivingHuman(before, after, victims, death.killCredit().get());
    }

    /** The human of this round behind {@code origin}, if still that same living life after the batch. */
    private static Optional<Participant> survivingHuman(RoundSnapshot before, Map<UUID, Participant> after,
            java.util.Set<UUID> victims, CombatOrigin origin) {
        if (!origin.roundId().equals(before.roundId()) || !origin.actor().identity().isActiveHuman()
                || victims.contains(origin.actor().playerId())) return Optional.empty();
        Participant killer = after.get(origin.actor().playerId());
        if (killer == null || killer.role() != ParticipantRole.HUMAN_ACTIVE
                || killer.lifeSequence() != origin.actor().lifeSequence()) return Optional.empty();
        return Optional.of(killer);
    }

    /**
     * The human a deployed monster's fall locks: whatever killed it, only the human it was sent onto from the camp. A
     * human who joined the fight, landed the kill or lit a creeper's fuse is not wary of it. A deliberate return never
     * comes here. The quarry is locked only if still living after the batch.
     */
    static Optional<UUID> lockedBy(RoundSnapshot before, Map<UUID, Participant> after,
            java.util.Set<UUID> victims, RoundDeath death) {
        return before.participants().get(death.playerId()).quarry()
                .filter(human -> !human.equals(death.playerId()) && !victims.contains(human) && after.get(human) != null
                        && after.get(human).role() == ParticipantRole.HUMAN_ACTIVE);
    }

    /**
     * The stars a fall's lock runs by: the starriest of its quarry and every human of this round who took part in the
     * death, by the kill credit or a recent hit (a lit fuse included). Humans who gang up on a monster thus spare it the
     * longer respite their weakest member would give; who is wary of it does not change ({@link #lockedBy}).
     */
    static int lockStars(RoundSnapshot before, Map<UUID, Bounty.Standing> standings, UUID quarry, RoundDeath death) {
        var involved = new java.util.LinkedHashSet<UUID>();
        involved.add(quarry);
        java.util.stream.Stream.concat(death.killCredit().stream(), death.assailants().stream())
                .filter(origin -> origin.roundId().equals(before.roundId()) && origin.actor().identity().isActiveHuman())
                .filter(origin -> {
                    Participant human = before.participants().get(origin.actor().playerId());
                    return human != null && human.role() == ParticipantRole.HUMAN_ACTIVE
                            && human.lifeSequence() == origin.actor().lifeSequence();
                })
                .forEach(origin -> involved.add(origin.actor().playerId()));
        return involved.stream().mapToInt(human -> standings.getOrDefault(human, Bounty.Standing.NONE).stars()).max().orElse(1);
    }

    /** A kill pays a revival, never coins; an owner still out hunting is sent back to the altar. */
    private static void rewardMonsterKill(RulesConfig rules, Map<UUID, Participant> players, UUID owner) {
        Participant rewarded = players.get(owner);
        if (rewarded.revivalCharges() < Integer.MAX_VALUE) rewarded = rewarded.addRevivalCharges(1);
        players.put(owner, revivalFirst(rules, rewarded));
    }

    private static Participant requireMonster(RoundSnapshot before, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedDeploymentSequence, ParticipantRole role) {
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("Stale monster round");
        Participant player = requirePlayer(before, playerId);
        requireLife(player, role, expectedLifeSequence);
        if (!player.online() || player.monsterDeploymentSequence() != expectedDeploymentSequence) {
            throw new IllegalStateException("Stale or offline monster deployment");
        }
        return player;
    }

    /** Terminal batch hook, deliberately not exposed as a command or a dragon attribution substitute. */
    public RoundTransition proposeFinish(UUID eventId, RoundResult result) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        if (before.result() != null) throw new IllegalStateException("Round already settled");
        if (result.winner() != null && !before.participants().containsKey(result.winner())) {
            throw new IllegalArgumentException("Winner must be a participant");
        }
        if (result.winner() != null) {
            Participant winner = before.participants().get(result.winner());
            if (winner.lifeSequence() == 0 || winner.joinedAtChallengeNanos() < 0) {
                throw new IllegalArgumentException("A lobby-only participant cannot win a race");
            }
        }
        long duration = switch (result.kind()) {
            case COMPLETED -> before.rules().successCelebrationMillis();
            case FAILED -> before.rules().failureDisplayMillis();
            case ABORTED -> 0;
        };
        return proposal(eventId, "FINISH", before, RoundPhase.SETTLING, millisToNanos(duration),
                withoutEntitlements(before.participants()), result, false);
    }

    /** The world adapter has verified every currently connected player is durably back in the lobby. */
    public RoundTransition proposeCelebrationComplete(UUID eventId) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.SETTLING, RoundPhase.CELEBRATING);
        if (before.result() == null || before.result().kind() != RoundResult.Kind.COMPLETED) {
            throw new IllegalStateException("Only a successful celebration can finish early");
        }
        return proposal(eventId, "CELEBRATION_COMPLETE", before, RoundPhase.ROTATING, 0,
                before.participants(), before.result(), false);
    }

    /**
     * Starts the already verified waiting round without its remaining countdown. Admission,
     * integration, and mode gates remain the session adapter's responsibility, as for normal ticks.
     * An administrator cannot turn an unready or offline lobby participant into a racing human. Like a countdown that
     * runs out, the start leaves its entrants entering until the platform confirms each landed ({@link #proposeOnline}).
     */
    public RoundTransition proposeAdminStart(UUID eventId) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.WAITING, RoundPhase.COUNTDOWN);
        if (readyOnline(before.participants()) == 0) {
            throw new IllegalStateException("At least one online ready lobby participant is required");
        }
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        startReady(players);
        // Skipping the wait before anyone races changes no race time, so the record stays as trusted as before.
        return proposal(eventId, "ADMIN_START", before, RoundPhase.RUNNING, 0,
                players, null, false);
    }

    /** Admin credits are additive, like ordinary kill rewards. */
    public RoundTransition proposeAdminGrantRevival(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedCharges, int count) {
        if (count <= 0) throw new IllegalArgumentException("发放次数必须为正整数。");
        return proposeAdminRevival(eventId, roundId, playerId, expectedLifeSequence, expectedCharges, count);
    }

    /**
     * An administrator gives ({@code delta > 0}) or takes back ({@code delta < 0}) revival charges. Taking the last
     * charge a rescue was waiting for settles the round exactly as running out of revivals would.
     */
    public RoundTransition proposeAdminRevival(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedCharges, int delta) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        if (delta == 0) throw new IllegalArgumentException("数量必须为正整数。");
        Participant player = requirePlayer(before, playerId);
        if ((!player.role().isMonster() && !player.role().isActiveHuman())
                || player.lifeSequence() == 0 || player.joinedAtChallengeNanos() < 0) {
            throw new IllegalStateException("只能调整本轮已参赛的人类或怪物的命运图腾。");
        }
        if (player.lifeSequence() != expectedLifeSequence || player.revivalCharges() != expectedCharges) {
            throw new IllegalStateException("玩家生命或剩余次数已改变，请重新申请。");
        }
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        if (delta > 0) players.put(playerId, revivalFirst(before.rules(), player.addRevivalCharges(delta)));
        else players.put(playerId, player.removeRevivalCharges(-delta));
        if (before.phase() == RoundPhase.RESCUE && !hasHuman(players)) {
            return lastHumanGone(eventId, "ADMIN_TAKE_REVIVAL", before, players, "RESCUE_EXPIRED", true);
        }
        return proposal(eventId, delta > 0 ? "ADMIN_GRANT_REVIVAL" : "ADMIN_TAKE_REVIVAL", before, before.phase(),
                before.remainingPhaseNanos(), players, before.result(), false, true);
    }

    /**
     * An administrator gives ({@code delta > 0}) or takes back monster coins; a balance never goes below zero.
     */
    public RoundTransition proposeAdminCoins(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedCoins, int delta) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        if (delta == 0) throw new IllegalArgumentException("数量必须为正整数。");
        Participant player = requirePlayer(before, playerId);
        if (!player.role().isMonster()) throw new IllegalStateException("只有怪物持有怪物币。");
        if (player.lifeSequence() != expectedLifeSequence || player.wallet().coins() != expectedCoins) {
            throw new IllegalStateException("玩家生命或怪物币已改变，请重新申请。");
        }
        if (delta < 0 && -delta > player.wallet().coins()) {
            throw new IllegalArgumentException("收回数量不能超过现有的 " + player.wallet().coins() + " 枚。");
        }
        var wallet = delta > 0 ? player.wallet().credit(delta) : player.wallet().spendCoins(-delta);
        return adminWallet(eventId, "ADMIN_COINS", before, player, wallet);
    }

    /**
     * An administrator gives ({@code delta > 0}) or takes back camp emeralds; a balance never goes below zero.
     */
    public RoundTransition proposeAdminEmeralds(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, int expectedEmeralds, int delta) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        if (delta == 0) throw new IllegalArgumentException("数量必须为正整数。");
        Participant player = requirePlayer(before, playerId);
        if (!player.role().isMonster()) throw new IllegalStateException("只有怪物持有绿宝石。");
        if (player.lifeSequence() != expectedLifeSequence || player.wallet().emeralds() != expectedEmeralds) {
            throw new IllegalStateException("玩家生命或绿宝石已改变，请重新申请。");
        }
        if (delta < 0 && -delta > player.wallet().emeralds()) {
            throw new IllegalArgumentException("收回数量不能超过现有的 " + player.wallet().emeralds() + " 颗。");
        }
        var wallet = delta > 0 ? player.wallet().creditEmeralds(delta) : player.wallet().spendEmeralds(-delta);
        return adminWallet(eventId, "ADMIN_EMERALDS", before, player, wallet);
    }

    private RoundTransition adminWallet(UUID eventId, String type, RoundSnapshot before, Participant player,
            MonsterWallet wallet) {
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(player.id(), player.withWallet(wallet));
        if (before.phase() == RoundPhase.RESCUE && !hasHuman(players)) {
            return lastHumanGone(eventId, type, before, players, "RESCUE_EXPIRED", true);
        }
        return proposal(eventId, type, before, before.phase(), before.remainingPhaseNanos(),
                players, before.result(), false, true);
    }

    /** An administrator sets a monster's remaining deployment cooldown, zero to let it go at once. */
    public RoundTransition proposeAdminDeployCooldown(UUID eventId, UUID roundId, UUID playerId,
            int expectedLifeSequence, long cooldownNanos) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        if (cooldownNanos < 0) throw new IllegalArgumentException("冷却时间不能为负数。");
        Participant player = requirePlayer(before, playerId);
        if (!player.role().isMonster()) throw new IllegalStateException("只有怪物有出击冷却。");
        if (player.lifeSequence() != expectedLifeSequence) throw new IllegalStateException("玩家生命已改变，请重新申请。");
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.withMonsterCooldown(cooldownNanos));
        return proposal(eventId, "ADMIN_DEPLOY_COOLDOWN", before, before.phase(), before.remainingPhaseNanos(),
                players, before.result(), false, true);
    }

    /** An administrator lifts a monster's defeat locks: one human's, or every one when {@code human} is null. */
    public RoundTransition proposeAdminHuntUnlock(UUID eventId, UUID roundId, UUID playerId, UUID human) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        Participant player = requirePlayer(before, playerId);
        if (!player.role().isMonster()) throw new IllegalStateException("只有怪物有击败锁定。");
        if (player.huntLocks().isEmpty() || human != null && player.huntLockNanos(human) == 0) {
            throw new IllegalStateException("这名怪物没有对应的击败锁定。");
        }
        var locks = new LinkedHashMap<UUID, Long>(player.huntLocks());
        if (human == null) locks.clear(); else locks.remove(human);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.withHuntLocks(locks));
        return proposal(eventId, "ADMIN_HUNT_UNLOCK", before, before.phase(), before.remainingPhaseNanos(),
                players, before.result(), false, true);
    }

    /**
     * An administrator ends a human life's shelter: the 初入荒野 of a mid-round entrant, so monsters may choose it at
     * once. The platform also lifts the altar's native blessing, which this engine does not track; either way the
     * record is marked, since both protect a human from monsters.
     */
    public RoundTransition proposeAdminEndShelter(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        Participant player = requirePlayer(before, playerId);
        requireLife(player, ParticipantRole.HUMAN_ACTIVE, expectedLifeSequence);
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.waiveShelter());
        return proposal(eventId, "ADMIN_END_SHELTER", before, before.phase(), before.remainingPhaseNanos(),
                players, before.result(), false, true);
    }

    /**
     * An administrator locks an active human's bounty at {@code stars} for this life, or lifts the lock with
     * {@link HumanThreat#UNLOCKED}. The life keeps scoring underneath; the lock ends with the life.
     */
    public RoundTransition proposeAdminBountyLock(UUID eventId, UUID roundId, UUID playerId, int expectedLifeSequence, int stars) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        if (stars != HumanThreat.UNLOCKED && (stars < 1 || stars > Bounty.MAX_STARS)) {
            throw new IllegalArgumentException("悬赏星级只能是 1 到 " + Bounty.MAX_STARS + " 星。");
        }
        Participant player = requirePlayer(before, playerId);
        if (player.role() != ParticipantRole.HUMAN_ACTIVE) throw new IllegalStateException("只有挑战中的人类有悬赏星级。");
        if (player.lifeSequence() != expectedLifeSequence) throw new IllegalStateException("玩家生命已改变，请重新申请。");
        var life = player.threat().forLife(expectedLifeSequence);
        if (stars == HumanThreat.UNLOCKED && !life.locked()) throw new IllegalStateException("这名玩家的悬赏没有锁定。");
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.withThreat(life.lockedAt(expectedLifeSequence, stars)));
        return proposal(eventId, "ADMIN_BOUNTY_LOCK", before, before.phase(), before.remainingPhaseNanos(),
                players, before.result(), false, true);
    }

    /**
     * An administrator sets what is left of the current timed phase: the start countdown, the result display or a
     * rescue. Zero lets the next tick move on as if the time had run out. Only a rescue's deadline can change a
     * race's outcome, so only that marks the record for review.
     */
    public RoundTransition proposeAdminPhaseTimer(UUID eventId, UUID roundId, long remainingNanos) {
        RoundSnapshot before = capture();
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("轮次已改变，请重新申请。");
        if (remainingNanos < 0) throw new IllegalArgumentException("剩余时间不能为负数。");
        switch (before.phase()) {
            case COUNTDOWN -> {
                if (readyOnline(before.participants()) == 0) throw new IllegalStateException("倒计时没有已就绪的玩家。");
            }
            case SETTLING, CELEBRATING -> { }
            case RESCUE -> requireOpenRescue(before);
            default -> throw new IllegalStateException("当前阶段没有可以调整的倒计时：" + before.phase());
        }
        boolean rescue = before.phase() == RoundPhase.RESCUE;
        return proposal(eventId, "ADMIN_PHASE_TIMER", before, before.phase(), remainingNanos,
                before.participants(), before.result(), false, rescue || before.timingUncertain());
    }

    /** An administrator pauses or resumes every race timer this engine owns; the native world keeps running. */
    public RoundTransition proposeAdminPause(UUID eventId, UUID roundId, boolean paused) {
        RoundSnapshot before = capture();
        requireAdminLive(before, roundId);
        if (before.adminPaused() == paused) throw new IllegalStateException(paused ? "比赛已经处于暂停状态。" : "比赛没有暂停。");
        return proposal(eventId, paused ? "ADMIN_PAUSE" : "ADMIN_RESUME", before, before.phase(), before.remainingPhaseNanos(),
                before.participants(), before.result(), false, true, before.commons(), paused);
    }

    private static void requireAdminLive(RoundSnapshot before, UUID roundId) {
        requirePhase(before, RoundPhase.RUNNING, RoundPhase.RESCUE);
        requireOpenRescue(before);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("轮次已改变，请重新申请。");
    }

    /** A shared, non-lethal exit for voluntary withdrawal and trusted administrative/automatic sanctions. */
    public RoundTransition proposeParticipationExit(UUID eventId, UUID roundId, UUID playerId,
            ParticipantRole expectedRole, int expectedLife, int expectedDeployment, ParticipantRole destination) {
        var before = capture();
        requirePhase(before, RoundPhase.WAITING, RoundPhase.COUNTDOWN, RoundPhase.RUNNING, RoundPhase.RESCUE);
        requireOpenRescue(before);
        if (!before.roundId().equals(roundId)) throw new IllegalStateException("轮次已改变，请重新操作。");
        if (!destination.isExcluded()) throw new IllegalArgumentException("未知的参赛退出类型。");
        var player = requirePlayer(before, playerId);
        if (player.role() != expectedRole || player.lifeSequence() != expectedLife
                || player.monsterDeploymentSequence() != expectedDeployment)
            throw new IllegalStateException("玩家身份或生命已改变，请重新操作。");
        if (player.role() == ParticipantRole.DISQUALIFIED || player.role() == destination)
            throw new IllegalStateException("玩家本轮已经退出或被取消资格。");
        var players = new LinkedHashMap<>(before.participants());
        players.put(playerId, player.exitCompetition(destination));
        var phase = before.phase();
        long remaining = before.remainingPhaseNanos();
        boolean disqualified = destination == ParticipantRole.DISQUALIFIED;
        String type = disqualified ? "DISQUALIFY" : "WITHDRAW";
        if (phase == RoundPhase.COUNTDOWN && readyOnline(players) == 0) {
            phase = RoundPhase.WAITING; remaining = 0;
        } else if ((phase == RoundPhase.RUNNING || phase == RoundPhase.RESCUE) && !hasHuman(players)) {
            return lastHumanGone(eventId, type, before, players, "NO_ELIGIBLE_PARTICIPANTS", disqualified);
        }
        return proposal(eventId, type, before, phase, remaining, players, null, false, disqualified);
    }

    /** Captures the stop boundary and skips display time; rotation still owns safe world release. */
    public RoundTransition proposeAbort(UUID eventId, String reason) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.PREPARING, RoundPhase.WAITING, RoundPhase.COUNTDOWN,
                RoundPhase.RUNNING, RoundPhase.RESCUE);
        if (before.result() != null) throw new IllegalStateException("Round already settled");
        RoundResult result = new RoundResult(RoundResult.Kind.ABORTED, null, AdminText.reason(reason));
        return proposal(eventId, "ADMIN_ABORT", before, RoundPhase.ROTATING, 0,
                withoutEntitlements(before.participants()), result, false, true);
    }

    /** Retire an uncertain round without replaying any life, entitlement or native effect. */
    public RoundTransition proposeCloseRecovery(UUID eventId, String reason) {
        return closeRecovery(eventId, AdminText.reason(reason));
    }

    /**
     * {@link #proposeCloseRecovery} by the server itself, the moment a faulted round turns out unresumable: an unsettled
     * round ends as {@link RoundResult#UNRESUMABLE}, a settled one keeps its result. Either way the history stays open
     * to the usual void and correction afterwards.
     */
    public RoundTransition proposeVoidUnresumable(UUID eventId) {
        return closeRecovery(eventId, RoundResult.UNRESUMABLE);
    }

    private RoundTransition closeRecovery(UUID eventId, String reason) {
        RoundSnapshot before = capture();
        requirePhase(before, RoundPhase.RECOVERY_REQUIRED);
        RoundResult result = before.result() == null
                ? new RoundResult(RoundResult.Kind.ABORTED, null, reason) : before.result();
        return proposal(eventId, "RECOVERY_CLOSE", before, RoundPhase.ROTATING, 0,
                withoutTrophies(before.participants()), result, false, true);
    }

    /**
     * Event type of a tick on which at least one loose totem returned to the witch; the returned tokens are those
     * registered before and not after, and the stock grew by as many.
     */
    public static final String TOTEM_RETURN = "TOTEM_RETURN";

    /**
     * The platform's once-a-second tick in full. {@code eligible}, when the server guards the assembly circle, holds the
     * participants verified inside it; {@code null} without such a guard. {@code attendedTotems} holds the drop tokens of
     * loose totems the platform found someone near ({@link TotemExpiry#attendRadius}); unregistered tokens are ignored.
     * A countdown that runs out here leaves its entrants entering until the platform confirms each landed
     * ({@link #proposeOnline}), so the time spent finding a spot and teleporting does not count.
     * <p>
     * {@code inEnd} holds the participants whose bodies stand in the round's End now ({@link EndPortalReveal#tick}:
     * cancelled and revealed End portals, the End's occupancy). The portals a tick revealed are
     * {@link EndPortalReveal#newlyRevealed}; the nether fortresses it revealed ({@link FortressReveal#tick}) are
     * {@link FortressReveal#newlyRevealed}.
     */
    public RoundTransition proposeTick(UUID eventId, java.util.Set<UUID> eligible, java.util.Set<UUID> attendedTotems,
            java.util.Set<UUID> inEnd) {
        Objects.requireNonNull(attendedTotems); Objects.requireNonNull(inEnd);
        RoundSnapshot before = capture();
        RoundPhase phase = before.phase();
        long remaining = before.remainingPhaseNanos();
        Map<UUID, Participant> players = new LinkedHashMap<>(before.participants());
        var looseTotems = new LinkedHashMap<>(before.looseTotems());
        int returned = phase == RoundPhase.RUNNING
                ? expireLooseTotems(before, looseTotems, attendedTotems) : 0;
        if (phase == RoundPhase.COUNTDOWN) {
            if (eligible != null) players.replaceAll((id, p) -> p.ready() && p.online() && !eligible.contains(id) ? p.withReady(false) : p);
            if (readyOnline(players) == 0) {
                phase = RoundPhase.WAITING;
                remaining = 0;
                players.replaceAll((id, p) -> p.withReady(false));
            } else if (remaining == 0) {
                phase = RoundPhase.RUNNING;
                startReady(players);
            }
        } else if (phase == RoundPhase.RESCUE && remaining == 0) {
            return failureProposal(eventId, "TICK", before, players, hasHuman(players) ? "HUMANS_OFFLINE" : "RESCUE_EXPIRED");
        } else if (phase == RoundPhase.SETTLING || phase == RoundPhase.CELEBRATING) {
            // A completed round moves on to its celebration; a failed or aborted one displays its result while settling.
            phase = remaining == 0 ? RoundPhase.ROTATING
                    : before.result().kind() == RoundResult.Kind.COMPLETED ? RoundPhase.CELEBRATING : RoundPhase.SETTLING;
        }
        var commons = withLooseTotems(before, looseTotems).withWitchTotemStock(Math.addExact(before.witchTotemStock(), returned))
                .withEndPortals(EndPortalReveal.tick(before, inEnd)).withNetherFortresses(FortressReveal.tick(before));
        return proposal(eventId, returned > 0 ? TOTEM_RETURN : "TICK", before, phase, remaining, players, before.result(), false,
                before.timingUncertain(), commons);
    }

    /**
     * {@link #proposeTick(UUID, java.util.Set, java.util.Set, java.util.Set)} with nobody in the End: for tests that do
     * not exercise it. The server always reports who stands in its End.
     */
    public RoundTransition proposeTick(UUID eventId, java.util.Set<UUID> eligible, java.util.Set<UUID> attendedTotems) {
        return proposeTick(eventId, eligible, attendedTotems, java.util.Set.of());
    }

    /**
     * Applies {@link TotemExpiry#judge} to every registered totem of a running round: an attended expired one
     * remembers this challenge time, a returning one leaves {@code looseTotems}. Returns how many returned.
     */
    private static int expireLooseTotems(RoundSnapshot before, Map<UUID, LooseTotem> looseTotems,
            java.util.Set<UUID> attendedTotems) {
        int returned = 0;
        for (var entry : before.looseTotems().entrySet()) {
            var verdict = TotemExpiry.judge(before.rules(), entry.getValue(), before.challengeNanos(),
                    attendedTotems.contains(entry.getKey()));
            switch (verdict) {
                case KEEP -> {}
                case ATTENDED -> looseTotems.put(entry.getKey(), entry.getValue().attendedAt(before.challengeNanos()));
                case RETURN -> { looseTotems.remove(entry.getKey()); returned++; }
            }
        }
        return returned;
    }

    public RoundTransition proposeCheckpoint(UUID eventId, boolean cleanShutdown) {
        RoundSnapshot before = capture();
        return proposal(eventId, cleanShutdown ? "STOP" : "CHECKPOINT", before, before.phase(),
                before.remainingPhaseNanos(), before.participants(), before.result(), cleanShutdown);
    }

    public boolean accept(RoundTransition transition) {
        if (!matches(transition)) return false;
        committed = transition.after();
        boundary = transition.capturedNanos();
        pending = null;
        return true;
    }

    public boolean reject(RoundTransition transition, String reason) {
        Objects.requireNonNull(reason);
        if (!matches(transition)) return false;
        RoundSnapshot before = transition.before();
        committed = new RoundSnapshot(before.roundId(), before.sequence(), before.seed(), before.version(), before.rules(),
                RoundPhase.RECOVERY_REQUIRED, PauseReason.RECOVERY_REQUIRED, before.challengeNanos(),
                before.remainingPhaseNanos(), before.participants(), false, true, before.result(), before.commons(),
                false, before.joinOrder());
        boundary = transition.capturedNanos();
        pending = null;
        return true;
    }

    private boolean matches(RoundTransition transition) {
        return pending == transition && committed.roundId().equals(transition.before().roundId())
                && committed.version() == transition.before().version();
    }

    private RoundSnapshot capture() {
        if (pending != null) throw new IllegalStateException("A durable transition is pending");
        capturedTime = clock.nanoTime();
        return project(committed, boundary, capturedTime);
    }

    private RoundTransition proposal(UUID id, String type, RoundSnapshot before, RoundPhase phase, long remaining,
                                     Map<UUID, Participant> players, RoundResult result, boolean clean) {
        return proposal(id, type, before, phase, remaining, players, result, clean, before.timingUncertain());
    }

    private RoundTransition proposal(UUID id, String type, RoundSnapshot before, RoundPhase phase, long remaining,
                                     Map<UUID, Participant> players, RoundResult result, boolean clean, boolean uncertain) {
        return proposal(id, type, before, phase, remaining, players, result, clean, uncertain, before.commons());
    }

    private RoundTransition proposal(UUID id, String type, RoundSnapshot before, RoundPhase phase, long remaining,
                                     Map<UUID, Participant> players, RoundResult result, boolean clean, boolean uncertain,
                                     RoundCommons commons) {
        return proposal(id, type, before, phase, remaining, players, result, clean, uncertain, commons, before.adminPaused());
    }

    private RoundTransition proposal(UUID id, String type, RoundSnapshot before, RoundPhase phase, long remaining,
                                     Map<UUID, Participant> players, RoundResult result, boolean clean, boolean uncertain,
                                     RoundCommons commons, boolean adminPaused) {
        // capture() and proposal() share one event timestamp, even if the clock advances between calls.
        long captured = capturedTime;
        // Every transition passes here, so every way a human stops being one (a death, a withdrawal, a
        // disqualification, a settlement) keeps its stars for the sorties out on it.
        players = keepFallenQuarryStars(before, players);
        // Every transition of a live round passes here, so no path can leave it running without a
        // connected human and without a deadline. A clean stop only marks the boundary.
        if (!clean && result == null && (phase == RoundPhase.RUNNING || phase == RoundPhase.RESCUE)) {
            var live = live(before, phase, remaining, players);
            phase = live.phase();
            remaining = live.remaining();
        }
        // Leaving the race (settling, an abort, a recovery) always lifts an administrator's pause.
        boolean paused = adminPaused && result == null && (phase == RoundPhase.RUNNING || phase == RoundPhase.RESCUE);
        RoundSnapshot after = new RoundSnapshot(before.roundId(), before.sequence(), before.seed(),
                Math.addExact(before.version(), 1), before.rules(), phase,
                clean ? PauseReason.SERVER_STOPPED : paused ? PauseReason.ADMIN : pause(phase, players),
                before.challengeNanos(), remaining, players, clean, before.timingUncertain() || uncertain, result,
                settled(phase, result) ? RoundCommons.EMPTY : commons, paused, before.joinOrder());
        pending = new RoundTransition(id, type, before, after, captured);
        return pending;
    }

    /**
     * {@code players} with every sortie out on a human that stops being an active human in this transition, that
     * life ending included, holding the stars that human had in {@code before} ({@link Sortie#quarryFell}): the sortie
     * reads them until it ends ({@link HuntPressure#quarryStars}).
     */
    private static Map<UUID, Participant> keepFallenQuarryStars(RoundSnapshot before, Map<UUID, Participant> players) {
        var fallen = new java.util.HashMap<UUID, Integer>();
        for (Participant human : before.participants().values()) {
            if (human.role() != ParticipantRole.HUMAN_ACTIVE) continue;
            Participant after = players.get(human.id());
            if (after == null || after.role() != ParticipantRole.HUMAN_ACTIVE || after.lifeSequence() != human.lifeSequence())
                fallen.put(human.id(), Bounty.stars(before.rules(), human));
        }
        if (fallen.isEmpty()) return players;
        Map<UUID, Participant> kept = new LinkedHashMap<>(players);
        kept.replaceAll((id, p) -> p.role() != ParticipantRole.MONSTER_DEPLOYED ? p
                : p.quarry().map(fallen::get).map(stars -> p.withSortie(p.sortie().quarryFellAt(stars))).orElse(p));
        return kept;
    }

    /**
     * {@code before}'s commons with {@code looseTotems} as the registry, applied to every transition that changes it:
     * every entry stays (only the tick returns expired ones to the witch), and beyond {@link LooseTotem#MAX_REGISTERED}
     * the earliest drops (then the lowest tokens) give way. It never fails. A settled round keeps none (see
     * {@link #settled}).
     */
    private static RoundCommons withLooseTotems(RoundSnapshot before, Map<UUID, LooseTotem> looseTotems) {
        var retained = new LinkedHashMap<UUID, LooseTotem>(looseTotems);
        if (retained.size() > LooseTotem.MAX_REGISTERED) {
            retained.entrySet().stream()
                    .sorted(Comparator.comparingLong((Map.Entry<UUID, LooseTotem> e) -> e.getValue().droppedAtChallengeNanos())
                            .thenComparing(Map.Entry::getKey))
                    .limit(retained.size() - LooseTotem.MAX_REGISTERED)
                    .map(Map.Entry::getKey).toList()
                    .forEach(retained::remove);
        }
        return before.commons().withLooseTotems(retained);
    }

    /** A settled round keeps nothing of its {@link RoundCommons}: no loose totem, no witch's stock, no End portal outlives the race. */
    private static boolean settled(RoundPhase phase, RoundResult result) {
        return phase == RoundPhase.SETTLING || phase == RoundPhase.CELEBRATING || phase == RoundPhase.ROTATING || result != null;
    }

    private long capturedTime;
    private RoundSnapshot project(RoundSnapshot base, long start, long now) {
        if (now - start < 0) throw new IllegalStateException("Monotonic clock moved backwards");
        // An administrator's pause freezes every race timer this engine owns.
        long elapsed = base.adminPaused() ? 0 : now - start;
        long challenge = base.challengeNanos();
        Map<UUID, Participant> players = new LinkedHashMap<>(base.participants());
        if (!base.cleanShutdown() && base.phase() == RoundPhase.RUNNING && base.onlineHumans() > 0) {
            challenge = Math.addExact(challenge, elapsed);
            players.replaceAll((id, p) -> p.online() && p.role().isActiveHuman() ? p.accrue(elapsed) : p);
        }
        // Cooldown is live server time for the connected monster, independent of human race timing.
        // A clean shutdown marker freezes the captured remainder throughout server downtime.
        if (!base.cleanShutdown() && (base.phase() == RoundPhase.RUNNING || base.phase() == RoundPhase.RESCUE)) {
            players.replaceAll((id, p) -> p.online() && p.role() == ParticipantRole.MONSTER_LOBBY
                    ? p.elapseMonsterCooldown(elapsed) : p);
            // A defeat's lock runs while the monster is connected, whether it waits in the camp or hunts others.
            players.replaceAll((id, p) -> p.online() && p.role().isMonster() ? p.elapseHuntLocks(elapsed) : p);
        }
        long remaining = base.remainingPhaseNanos();
        if (!base.cleanShutdown() && (base.phase() == RoundPhase.COUNTDOWN && readyOnline(players) > 0
                || base.phase() == RoundPhase.SETTLING || base.phase() == RoundPhase.CELEBRATING || base.phase() == RoundPhase.RESCUE)) {
            remaining = Math.max(0, remaining - Math.min(elapsed, remaining));
        }
        return new RoundSnapshot(base.roundId(), base.sequence(), base.seed(), base.version(), base.rules(), base.phase(),
                base.cleanShutdown() ? PauseReason.SERVER_STOPPED : base.adminPaused() ? PauseReason.ADMIN : pause(base.phase(), players),
                challenge, remaining, players, base.cleanShutdown(), base.timingUncertain(), base.result(), base.commons(),
                base.adminPaused(), base.joinOrder());
    }

    private static PauseReason pause(RoundPhase phase, Map<UUID, Participant> players) {
        return switch (phase) {
            case RUNNING -> players.values().stream().anyMatch(p -> p.online() && p.role().isActiveHuman())
                    ? PauseReason.NONE : PauseReason.NO_ONLINE_HUMANS;
            case RESCUE -> PauseReason.RESCUE;
            case SETTLING, CELEBRATING, ROTATING -> PauseReason.SETTLED;
            case RECOVERY_REQUIRED -> PauseReason.RECOVERY_REQUIRED;
            default -> PauseReason.NOT_RUNNING;
        };
    }

    private static long readyOnline(Map<UUID, Participant> players) {
        return players.values().stream().filter(p -> p.online() && p.ready() && p.role() == ParticipantRole.LOBBY).count();
    }

    private RoundTransition failureProposal(UUID eventId, String type, RoundSnapshot before,
            Map<UUID, Participant> players, String reason) {
        return failureProposal(eventId, type, before, players, reason, false);
    }

    private RoundTransition failureProposal(UUID eventId, String type, RoundSnapshot before,
            Map<UUID, Participant> players, String reason, boolean uncertain) {
        return proposal(eventId, type, before, RoundPhase.SETTLING,
                millisToNanos(before.rules().failureDisplayMillis()), withoutEntitlements(players),
                new RoundResult(RoundResult.Kind.FAILED, null, reason), false, uncertain);
    }

    /**
     * No human is left in the race. A monster holding a revival opens (or keeps) the rescue, and so does a totem in the
     * witch's stock that a monster could buy now ({@link TotemTrade#rescueInStock}), or one on the ground that a monster
     * already out there could walk to ({@link LooseTotem#rescueInReach}); with nobody able to return the round fails for
     * {@code reason}. No caller changes the stock, so {@code before}'s is the one that stands.
     */
    private RoundTransition lastHumanGone(UUID eventId, String type, RoundSnapshot before,
            Map<UUID, Participant> players, String reason, boolean uncertain) {
        return lastHumanGone(eventId, type, before, players, reason, uncertain, before.looseTotems());
    }

    private RoundTransition lastHumanGone(UUID eventId, String type, RoundSnapshot before,
            Map<UUID, Participant> players, String reason, boolean uncertain, Map<UUID, LooseTotem> looseTotems) {
        if (players.values().stream().noneMatch(p -> p.role().isMonster() && p.revivalEntitled())
                && !TotemTrade.rescueInStock(before.rules(), before.witchTotemStock(), players.values())
                && !LooseTotem.rescueInReach(looseTotems, players.values())) {
            return failureProposal(eventId, type, before, players, reason, uncertain);
        }
        long remaining = rescueNanos(before.rules());
        if (before.phase() == RoundPhase.RESCUE) {
            // A wait for absent humans may have longer left than a rescue is allowed; never extend either.
            remaining = before.awaitingReconnect() ? Math.min(before.remainingPhaseNanos(), remaining) : before.remainingPhaseNanos();
        }
        return proposal(eventId, type, before, RoundPhase.RESCUE, remaining, players, null, false, uncertain,
                withLooseTotems(before, looseTotems));
    }

    private static Map<UUID, Participant> withoutEntitlements(Map<UUID, Participant> players) {
        Map<UUID, Participant> result = withoutTrophies(players);
        result.replaceAll((id, p) -> p.revivalEntitled() ? p.withRevivalEntitlement(false) : p);
        return result;
    }

    /** Heads nobody took into a new life end with the round. */
    private static Map<UUID, Participant> withoutTrophies(Map<UUID, Participant> players) {
        Map<UUID, Participant> result = new LinkedHashMap<>(players);
        result.replaceAll((id, p) -> p.trophies().equals(Trophies.NONE) ? p : p.withTrophies(Trophies.NONE));
        return result;
    }

    private static boolean hasHuman(Map<UUID, Participant> players) {
        return players.values().stream().anyMatch(RoundEngine::human);
    }

    /** A human present on the server: playing or entering. */
    private static boolean hasConnectedHuman(Map<UUID, Participant> players) {
        return players.values().stream().anyMatch(p -> p.connected() && human(p));
    }

    /** A player still competing in this round is present; spectators and lobby-only entries do not count. */
    private static boolean competitorConnected(Map<UUID, Participant> players) {
        return players.values().stream().anyMatch(p -> p.connected() && (human(p) || p.role().isMonster()));
    }

    private static boolean human(Participant p) {
        return p.role().isActiveHuman();
    }

    /** How long a rescue waits for a revival or a mid-round join after the last human died. */
    public static long rescueMillis(RulesConfig rules) {
        return rules.longValue("round.rescueMillis");
    }

    /** How long a round waits for its absent humans. */
    public static long reconnectMillis(RulesConfig rules) {
        return rules.longValue("round.reconnectMillis");
    }

    private static long rescueNanos(RulesConfig rules) { return millisToNanos(rescueMillis(rules)); }

    private record LivePhase(RoundPhase phase, long remaining) {}

    /**
     * The one rule for a live round that still has humans: it runs while one of them is connected and
     * otherwise waits, on a deadline, for a reconnect, a revival or a mid-round join. It is a rule about
     * the resulting state, not about the event that produced it, so a restart, a life that leaves while
     * entering and any later path are covered alike. Two limits: an expired wait is closed only by the
     * tick, and the wait starts only when a competitor (human or monster of this round) is, or just was,
     * on the server, so a restored round stays paused until its first competitor returns.
     * <p>
     * With no human left the caller's phase stands: {@link #lastHumanGone} decides between rescue and failure.
     */
    private static LivePhase live(RoundSnapshot before, RoundPhase phase, long remaining, Map<UUID, Participant> players) {
        boolean waiting = before.phase() == RoundPhase.RESCUE;
        if (waiting && before.remainingPhaseNanos() == 0) return new LivePhase(RoundPhase.RESCUE, 0);
        if (!hasHuman(players)) return new LivePhase(phase, remaining);
        if (hasConnectedHuman(players)) return new LivePhase(RoundPhase.RUNNING, 0);
        if (waiting) return new LivePhase(RoundPhase.RESCUE, before.remainingPhaseNanos());
        if (competitorConnected(players) || competitorConnected(before.participants())) {
            return new LivePhase(RoundPhase.RESCUE, millisToNanos(reconnectMillis(before.rules())));
        }
        return new LivePhase(RoundPhase.RUNNING, 0);
    }

    private static void requireOpenRescue(RoundSnapshot snapshot) {
        if (snapshot.phase() == RoundPhase.RESCUE && snapshot.remainingPhaseNanos() == 0) {
            throw new IllegalStateException("Rescue deadline has passed");
        }
    }

    private static void startReady(Map<UUID, Participant> players) {
        players.replaceAll((id, p) -> p.ready() && p.online() && p.role() == ParticipantRole.LOBBY
                ? p.start(0).awaitingAdmission()
                : p.withReady(false));
    }

    private static Participant requirePlayer(RoundSnapshot snapshot, UUID id) {
        Participant player = snapshot.participants().get(id);
        if (player == null) throw new IllegalStateException("Player must join first");
        return player;
    }

    private static void requireLife(Participant player, ParticipantRole role, int expectedLifeSequence) {
        if (player.role() != role || player.lifeSequence() != expectedLifeSequence) throw new IllegalStateException("Stale life event");
    }

    private static void requirePhase(RoundSnapshot snapshot, RoundPhase... phases) {
        for (RoundPhase phase : phases) if (snapshot.phase() == phase) return;
        throw new IllegalStateException("Round phase does not allow this action: " + snapshot.phase());
    }

    private static long millisToNanos(long millis) { return Math.multiplyExact(millis, 1_000_000); }
}
