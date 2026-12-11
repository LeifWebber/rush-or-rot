package dev.rushorrot.combat;

import dev.rushorrot.core.combat.CombatOrigin;
import java.util.Optional;

/** Added to Entity by the combat mixin; the first creation decision is permanent. */
public interface CombatOriginHolder {
    Optional<CombatOrigin> ror$combatOrigin();
    boolean ror$combatOriginSealed();
    void ror$sealCombatOrigin(Optional<CombatOrigin> origin);
}
