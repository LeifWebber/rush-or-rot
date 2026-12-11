package dev.rushorrot.core.combat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Vanilla kill credit for players. {@code LivingEntity.getKillCredit} names whoever last hurt the
 * victim within 100 ticks ({@code lastHurtByPlayerMemoryTime}), even when a fall, fire, lava or an
 * unattributed mob finishes the job. Each credited hit replaces the previous one, as each new player
 * hit overwrites {@code lastHurtByPlayer}; unattributed damage never clears it.
 *
 * <p>Besides the credit, every attacker's own latest hit within the same window is kept, so a death can tell everyone
 * who took part in it ({@link #assailants}), not only the one vanilla credits.
 *
 * <p>Single-thread, per server. Ticks are the caller's monotonic server tick count.
 */
public final class KillCreditMemory {
    /** {@code LivingEntity.resolvePlayerResponsibleForDamage}: {@code setLastHurtByPlayer(player, 100)}. */
    public static final long WINDOW_TICKS = 100;
    private record Hit(CombatOrigin credit, long tick) {}
    private final Map<UUID, Hit> hits = new HashMap<>();
    /** Per victim, each attacker's latest hit, keyed by the attacker's player id, oldest attacker first. */
    private final Map<UUID, Map<UUID, Hit>> assailants = new HashMap<>();

    /** A hit the victim survived; the attacker stays credited for the next {@link #WINDOW_TICKS}. */
    public void hurt(UUID victim, CombatOrigin credit, long tick) {
        Objects.requireNonNull(victim); Objects.requireNonNull(credit);
        hits.values().removeIf(hit -> expired(hit, tick));
        assailants.values().forEach(byAttacker -> byAttacker.values().removeIf(hit -> expired(hit, tick)));
        assailants.values().removeIf(Map::isEmpty);
        hits.put(victim, new Hit(credit, tick));
        var byAttacker = assailants.computeIfAbsent(victim, ignored -> new LinkedHashMap<>());
        byAttacker.remove(credit.actor().playerId());
        byAttacker.put(credit.actor().playerId(), new Hit(credit, tick));
    }

    /**
     * Every attacker that hurt the victim within the window, each by its own latest hit, oldest first; forgets nothing.
     * Read it before {@link #died}, which forgets the victim.
     */
    public List<CombatOrigin> assailants(UUID victim, long tick) {
        var byAttacker = assailants.getOrDefault(Objects.requireNonNull(victim), Map.of());
        return byAttacker.values().stream().filter(hit -> !expired(hit, tick)).map(Hit::credit).toList();
    }

    /**
     * Resolves and forgets the victim's credit at death: the lethal hit's own credit when it has one,
     * otherwise the last credited hit that is still remembered.
     */
    public Optional<CombatOrigin> died(UUID victim, Optional<CombatOrigin> lethal, long tick) {
        var credit = peek(victim, lethal, tick);
        forget(victim);
        return credit;
    }

    /**
     * The credit {@link #died} would resolve right now, without forgetting anything: a body that a lethal hit did not
     * kill (a totem saved it) keeps its memory, as the vanilla entity keeps {@code lastHurtByPlayer}.
     */
    public Optional<CombatOrigin> peek(UUID victim, Optional<CombatOrigin> lethal, long tick) {
        Objects.requireNonNull(lethal);
        var hit = hits.get(Objects.requireNonNull(victim));
        if (lethal.isPresent()) return lethal;
        return hit == null || expired(hit, tick) ? Optional.empty() : Optional.of(hit.credit());
    }

    /** A new body (respawn, revival, round change) starts with no memory, as a new vanilla entity would. */
    public void forget(UUID victim) { hits.remove(victim); assailants.remove(victim); }

    public void clear() { hits.clear(); assailants.clear(); }

    private static boolean expired(Hit hit, long tick) { return tick - hit.tick() > WINDOW_TICKS; }
}
