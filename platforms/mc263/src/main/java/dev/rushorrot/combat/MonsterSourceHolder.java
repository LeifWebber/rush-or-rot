package dev.rushorrot.combat;

import java.util.Optional;

/** The first formal monster identity is permanent; changing a projectile owner cannot replace it. */
public interface MonsterSourceHolder {
    Optional<FrozenMonsterSource> ror$monsterSource();
    void ror$stampMonsterSource(FrozenMonsterSource source);
}
