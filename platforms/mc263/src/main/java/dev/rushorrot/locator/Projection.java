package dev.rushorrot.locator;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * The near point a bowtie marker is sent at instead of its real place (issue #115 §1), so the vanilla client always
 * draws the bowtie. A client picks a waypoint's sprite by its own distance to the block it was sent (from the camera
 * entity's feet to that block's centre, {@code TrackedWaypoint.Vec3iWaypoint.distanceSquared}); the bowtie style is a
 * bowtie only within 64 blocks and a shrinking dot beyond. Its direction on the bar is from the camera (the eyes) to that
 * block's centre. So for each viewer the server sends a point on the line from the viewer's eyes to the marker's
 * reference: the reference itself when it is near and may be told ({@code exact}), a point {@link #FAR} blocks along
 * that line otherwise. The bar shows the same left, right, up and down as the real place would; only the distance is a
 * lie, and every point kept is within {@link #MAX} of the viewer's feet, so the client never sees one 64 blocks away.
 *
 * <p>A point is sent again only when it no longer serves ({@link #resend}): its direction drifted more than
 * {@link #MAX_DEGREES} from the reference's, it came nearer than {@link #MIN} or as far as {@link #MAX}, or the reference
 * came near. A block rounds the point by up to half a block's diagonal, more than a degree at {@link #FAR} blocks, so a
 * point whose fresh projection is the very same block is kept whatever the drift: nothing better could be sent.
 *
 * <p>Pure geometry: who sees what, and the reference itself, are the callers' ({@link TotemWaypoints},
 * {@link PlayerMarkers}). A reference that stands for a place vanilla would send (a block, a chunk's centre, a public
 * totem) is {@code exact}; one that stands only for a direction (vanilla's azimuth, beyond 332 blocks) is not, and is
 * always sent {@link #FAR} along its line, even when it lies nearer: a holder high above or deep below can be beyond
 * 332 blocks while a few blocks off horizontally, and its point must not give its column away.
 *
 * <p>The client draws a positional waypoint's direction from the rendering camera, which in third person stands a few
 * blocks behind the eyes; a point {@link #FAR} blocks out then sways a few degrees more than the real place would. That
 * is the price of a bowtie at any distance: the point has to stay within the bowtie's 64 blocks.
 */
public final class Projection {
    /** A reference nearer than this to the viewer's feet is sent as it is. */
    static final double NEAR = 48;
    /** How far along the line from the eyes a far reference's point is sent. */
    static final double FAR = 32;
    /** A kept point stays at least this far from the viewer's feet... */
    static final double MIN = 16;
    /**
     * ...and nearer than this. The bowtie style's near distance is 64; the margin covers a client running ahead of the
     * server on a fast elytra flight until the next point arrives.
     */
    static final double MAX = 52;
    /** A kept point's direction stays within this many degrees of the reference's (a degree is 1.5 pixels of the bar). */
    static final double MAX_DEGREES = 1;
    private static final double MAX_COSINE = Math.cos(Math.toRadians(MAX_DEGREES));

    private Projection() {}

    /**
     * The block to send for {@code reference} seen by a viewer whose eyes are at {@code eyes} and whose feet (the client's
     * camera entity's position) are at {@code feet}; the reference itself only when it is near and {@code exact}.
     */
    public static BlockPos target(Vec3 eyes, Vec3 feet, Vec3 reference, boolean exact) {
        if (exact && feet.distanceTo(reference) < NEAR) return BlockPos.containing(reference);
        var line = reference.subtract(eyes);
        // A direction with no length (a holder straight above or below, beyond 332 blocks) has no side: any will do.
        var direction = line.lengthSqr() < 1e-12 ? new Vec3(0, 0, 1) : line.normalize();
        return BlockPos.containing(eyes.add(direction.scale(FAR)));
    }

    /** The block to send in place of {@code sent} now, or empty while {@code sent} still serves; see the class comment. */
    public static Optional<BlockPos> resend(Vec3 eyes, Vec3 feet, Vec3 reference, boolean exact, BlockPos sent) {
        var target = target(eyes, feet, reference, exact);
        if (target.equals(sent)) return Optional.empty();
        if (exact && feet.distanceTo(reference) < NEAR) return Optional.of(target);
        var centre = Vec3.atCenterOf(sent);
        double distance = feet.distanceTo(centre);
        if (distance < MIN || distance >= MAX) return Optional.of(target);
        return drifted(eyes, centre, reference) ? Optional.of(target) : Optional.empty();
    }

    /** Whether {@code sent} and {@code reference} are more than {@link #MAX_DEGREES} apart, seen from {@code eyes}. */
    static boolean drifted(Vec3 eyes, Vec3 sent, Vec3 reference) {
        var a = sent.subtract(eyes);
        var b = reference.subtract(eyes);
        double lengths = a.length() * b.length();
        return lengths == 0 || a.dot(b) / lengths < MAX_COSINE;
    }
}
