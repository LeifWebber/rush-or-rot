package dev.rushorrot.hunt;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** One landing a {@link LandingStrategy} proposed during a sweep, with what it learnt while judging it. */
final class Candidate {
    /** The feet of the landing (for a burrow, the floor of its pocket). */
    final Vec3 point;
    /** Taken from the quarry's own footprints, which an ambush prefers when the quarry stands still. */
    final boolean trail;
    /** What kind of landing this is once judged; {@code null} until a strategy accepts it. */
    SafeDeployment.Landing landing;
    /** A breach's way in: the cell of the quarry's space beyond its wall or under its floor. */
    BlockPos exit;
    /**
     * A landing on a fast quarry's course ({@link AheadColumns}): a boat's at sea, a rider's on land. It may lie farther
     * off than any other of its kind, and the walk back from it may be longer.
     */
    boolean ahead;
    /** A breach through the exit's ceiling rather than a wall beside it. */
    boolean above;
    /** A breach into a passage one block high, where the quarry lies prone. */
    boolean crawlway;
    /**
     * The horseman the hunter lands as here ({@link Sweep#horseman}), whose mount and riders this landing was judged to
     * hold and is judged again with; null for a landing on foot. Set by the search when it takes the landing.
     */
    dev.rushorrot.monster.MonsterForm horseman;
    double score;
    /** How far a partial path stopped short of the quarry; only meaningful for the closest walk. */
    double gap;

    Candidate(Vec3 point, boolean trail) { this.point = point; this.trail = trail; }
}
