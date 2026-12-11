package dev.rushorrot.pact;

import net.minecraft.world.entity.EntityReference;

/** Vanilla persists this reference even while the shooter/lingering-potion owner is offline. */
public interface PactOwnerReference {
    EntityReference<?> ror$pactOwner();
}
