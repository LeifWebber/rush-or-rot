package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable accumulated values. No process-local clock origin or wall-clock race arithmetic.
 *
 * @param commons         the world state every participant shares ({@link RoundCommons}): the round's end empties it
 * @param joinOrder       the order participants entered play: each one's id, once, from the moment it first leaves
 *                        {@link ParticipantRole#LOBBY}. Nobody leaves the list, whatever happens to the participant
 *                        afterwards. The canonical constructor appends anyone missing, by id, so those who entered
 *                        together and a snapshot built without it (a convenience constructor, a test) still name everyone in
 *                        play, deterministically
 */
public record RoundSnapshot(UUID roundId, long sequence, long seed, long version, RulesConfig rules,
                            RoundPhase phase, PauseReason pauseReason, long challengeNanos,
                            long remainingPhaseNanos, Map<UUID, Participant> participants,
                            boolean cleanShutdown, boolean timingUncertain, RoundResult result,
                            RoundCommons commons, boolean adminPaused, List<UUID> joinOrder) {
    /** A snapshot whose join order is derived from its participants (see {@link #joinOrder}). */
    public RoundSnapshot(UUID roundId, long sequence, long seed, long version, RulesConfig rules,
                         RoundPhase phase, PauseReason pauseReason, long challengeNanos,
                         long remainingPhaseNanos, Map<UUID, Participant> participants,
                         boolean cleanShutdown, boolean timingUncertain, RoundResult result,
                         Map<UUID, LooseTotem> looseTotems, boolean adminPaused, int traderTotemStock) {
        this(roundId, sequence, seed, version, rules, phase, pauseReason, challengeNanos, remainingPhaseNanos,
                participants, cleanShutdown, timingUncertain, result, new RoundCommons(looseTotems, traderTotemStock),
                adminPaused, List.of());
    }

    /** A snapshot an administrator has not paused, whose wandering trader holds no revival totem. */
    public RoundSnapshot(UUID roundId, long sequence, long seed, long version, RulesConfig rules,
                         RoundPhase phase, PauseReason pauseReason, long challengeNanos,
                         long remainingPhaseNanos, Map<UUID, Participant> participants,
                         boolean cleanShutdown, boolean timingUncertain, RoundResult result,
                         Map<UUID, LooseTotem> looseTotems) {
        this(roundId, sequence, seed, version, rules, phase, pauseReason, challengeNanos, remainingPhaseNanos,
                participants, cleanShutdown, timingUncertain, result, looseTotems, false, 0);
    }

    /** A snapshot with no revival totem lying in the world. */
    public RoundSnapshot(UUID roundId, long sequence, long seed, long version, RulesConfig rules,
                         RoundPhase phase, PauseReason pauseReason, long challengeNanos,
                         long remainingPhaseNanos, Map<UUID, Participant> participants,
                         boolean cleanShutdown, boolean timingUncertain, RoundResult result) {
        this(roundId, sequence, seed, version, rules, phase, pauseReason, challengeNanos, remainingPhaseNanos,
                participants, cleanShutdown, timingUncertain, result, Map.of());
    }

    public RoundSnapshot {
        Objects.requireNonNull(roundId); Objects.requireNonNull(rules);
        Objects.requireNonNull(phase); Objects.requireNonNull(pauseReason); Objects.requireNonNull(participants);
        Objects.requireNonNull(commons);
        if (sequence < 1 || version < 0 || challengeNanos < 0 || remainingPhaseNanos < 0) {
            throw new IllegalArgumentException("Invalid round counters");
        }
        participants.forEach((id, player) -> {
            if (!id.equals(player.id())) throw new IllegalArgumentException("Participant key mismatch");
        });
        participants = Collections.unmodifiableMap(new LinkedHashMap<>(participants));
        joinOrder = joinOrder(joinOrder, participants);
        boolean terminal = phase == RoundPhase.SETTLING || phase == RoundPhase.CELEBRATING || phase == RoundPhase.ROTATING;
        if (terminal && result == null || !terminal && phase != RoundPhase.RECOVERY_REQUIRED && result != null) {
            throw new IllegalArgumentException("Round phase and result disagree");
        }
        // Only a completed round celebrates; a failed or aborted one displays its result while SETTLING.
        if (phase == RoundPhase.CELEBRATING && result.kind() != RoundResult.Kind.COMPLETED) {
            throw new IllegalArgumentException("Only a completed round celebrates");
        }
        if (adminPaused && phase != RoundPhase.RUNNING && phase != RoundPhase.RESCUE) {
            throw new IllegalArgumentException("Only a live round can be paused by an administrator");
        }
        if (result != null && result.winner() != null && !participants.containsKey(result.winner())) {
            throw new IllegalArgumentException("Winner must belong to this round");
        }
        if (result != null && result.winner() != null) {
            Participant winner = participants.get(result.winner());
            if (winner.lifeSequence() == 0 || winner.joinedAtChallengeNanos() < 0) {
                throw new IllegalArgumentException("Winner must have entered a human life in this round");
            }
        }
    }

    private static List<UUID> joinOrder(List<UUID> given, Map<UUID, Participant> participants) {
        var order = new ArrayList<UUID>(participants.size());
        var seen = new HashSet<UUID>();
        for (var id : Objects.requireNonNull(given)) {
            var player = participants.get(Objects.requireNonNull(id));
            if (player == null || player.role() == ParticipantRole.LOBBY || !seen.add(id)) {
                throw new IllegalArgumentException("Join order names an unknown, unentered or repeated participant");
            }
            order.add(id);
        }
        // Those who entered together (the start of the round) or before any order was kept: by id, so the order is a
        // function of the participants alone and never of a map's iteration order.
        participants.keySet().stream().sorted()
                .filter(id -> participants.get(id).role() != ParticipantRole.LOBBY && seen.add(id))
                .forEach(order::add);
        return List.copyOf(order);
    }

    /** The revival totems lying in the world, by token ({@link RoundCommons#looseTotems}). */
    public Map<UUID, LooseTotem> looseTotems() { return commons.looseTotems(); }

    /** The revival totems the wandering trader holds for his totem trade ({@link RoundCommons#traderTotemStock}). */
    public int traderTotemStock() { return commons.traderTotemStock(); }

    /** The registered loose totem behind {@code token}; an expired one returns to the wandering trader. */
    public java.util.Optional<LooseTotem> looseTotem(UUID token) {
        return java.util.Optional.ofNullable(looseTotems().get(token));
    }

    public long challengeMillis() { return challengeNanos / 1_000_000; }
    public long remainingPhaseMillis() { return remainingPhaseNanos / 1_000_000; }
    public long onlineHumans() { return participants.values().stream().filter(p -> p.online() && p.role().isActiveHuman()).count(); }
    /** A rescue that started because every remaining human went offline; their reconnect also ends it. */
    public boolean awaitingReconnect() {
        return phase == RoundPhase.RESCUE && participants.values().stream().anyMatch(p -> p.role().isActiveHuman());
    }
}
