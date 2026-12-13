package dev.rushorrot.core.round;

import java.util.Objects;

/**
 * The round's total of entitlements (docs/plan/复生图腾守恒.md, 背景): living humans, plus every revival totem held by a
 * human or a monster, plus every totem registered on the ground, plus the wandering trader's stock (issue #110). Every rule that
 * moves a totem keeps it; only deaths and revivals, by design, convert between its terms.
 */
public final class TotemLedger {
    private TotemLedger() {}

    public static long total(RoundSnapshot round) {
        Objects.requireNonNull(round);
        long total = round.looseTotems().size() + (long) round.traderTotemStock();
        for (Participant p : round.participants().values()) {
            if (p.role().isActiveHuman()) total += 1;
            if (p.role().isActiveHuman() || p.role().isMonster()) total += p.revivalCharges();
        }
        return total;
    }
}
