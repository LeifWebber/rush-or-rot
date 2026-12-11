package dev.rushorrot.core.round;

import java.util.Comparator;

/**
 * A lit End portal in the round's overworld (末地传送门公布), as the block at the centre of its portal blocks: the platform
 * derives it from whichever portal block a player touched, so every entrant of one portal names the same point. Only
 * the round's overworld has End portals a human walks through, so it carries no dimension.
 */
public record EndPortalPlace(int x, int y, int z) implements Comparable<EndPortalPlace> {
    private static final Comparator<EndPortalPlace> ORDER = Comparator.comparingInt(EndPortalPlace::x)
            .thenComparingInt(EndPortalPlace::y).thenComparingInt(EndPortalPlace::z);

    /** By x, then y, then z: the order snapshots write portals in and {@link EndPortalReveal#visible} lists them. */
    @Override public int compareTo(EndPortalPlace other) { return ORDER.compare(this, other); }
}
