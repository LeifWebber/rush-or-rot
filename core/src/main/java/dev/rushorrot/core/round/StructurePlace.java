package dev.rushorrot.core.round;

/**
 * A structure a human reached this round, as one fixed block of it: a stronghold's portal room centre, a nether
 * fortress's blaze spawner platform centre, or, lacking those, the whole structure's centre. It carries no dimension:
 * which structure it is says where the platform reads it ({@link Deeds#stronghold} in the round's semantic overworld,
 * {@link Deeds#fortress} in its nether). Every visitor of the same structure records the same point.
 */
public record StructurePlace(int x, int y, int z) {
}
