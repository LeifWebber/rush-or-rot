package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** {@link Projection}: the near point a bowtie is sent at, and when it is sent again (issue #115 §1). */
class ProjectionTest {
    private static final Vec3 FEET = new Vec3(0.5, 64, 0.5);
    private static final Vec3 EYES = FEET.add(0, 1.62, 0);

    /** The client's distance: from the camera entity's feet to the centre of the block sent. */
    private static double clientDistance(Vec3 feet, BlockPos sent) { return feet.distanceTo(Vec3.atCenterOf(sent)); }

    private static double degrees(Vec3 eyes, Vec3 a, Vec3 b) {
        var u = a.subtract(eyes).normalize();
        var v = b.subtract(eyes).normalize();
        return Math.toDegrees(Math.acos(Math.min(1, u.dot(v))));
    }

    @Test void aNearReferenceIsSentAsItIs() {
        var reference = new Vec3(30.5, 70.5, -20.5);
        assertEquals(BlockPos.containing(reference), Projection.target(EYES, FEET, reference, true));
    }

    @Test void aFarReferenceIsSentThirtyTwoBlocksAlongTheLineFromTheEyes() {
        var reference = new Vec3(300.5, 20.5, -400.5);
        var sent = Projection.target(EYES, FEET, reference, true);
        var centre = Vec3.atCenterOf(sent);
        assertEquals(Projection.FAR, EYES.distanceTo(centre), 1.0, "About thirty-two blocks out");
        assertTrue(degrees(EYES, centre, reference) < 2, "Along the line, within a block's rounding");
        assertTrue(centre.y < EYES.y, "Below, as the reference is: the bar's down arrow is kept");
    }

    @Test void aHorizontalReferenceStaysLevelWithTheEyes() {
        // Chunk and direction tiers: the reference is level with the viewer's eyes, so the point carries no height.
        var reference = new Vec3(-2000, EYES.y, 1000);
        var sent = Projection.target(EYES, FEET, reference, true);
        assertEquals(Math.floor(EYES.y), sent.getY());
    }

    @Test void everyPointSentOrKeptIsWithinTheBowtiesDistance() {
        var random = new Random(115);
        for (int i = 0; i < 20_000; i++) {
            var feet = new Vec3(random.nextDouble() * 200 - 100, random.nextDouble() * 300 - 60, random.nextDouble() * 200 - 100);
            var eyes = feet.add(0, 1.62, 0);
            var reference = feet.add(random.nextGaussian() * 400, random.nextGaussian() * 60, random.nextGaussian() * 400);
            var sent = Projection.target(eyes, feet, reference, true);
            assertTrue(clientDistance(feet, sent) < 64, "Sent: " + sent + " for " + reference);
            // The viewer wanders off; whatever is kept is still within the bowtie's distance.
            var moved = feet.add(random.nextGaussian() * 20, random.nextGaussian() * 4, random.nextGaussian() * 20);
            var kept = Projection.resend(moved.add(0, 1.62, 0), moved, reference, true, sent).orElse(sent);
            assertTrue(clientDistance(moved, kept) < Projection.MAX + 1e-9, "Kept: " + kept + " from " + moved);
        }
    }

    @Test void standingStillNothingIsSentAgain() {
        var reference = new Vec3(500.5, 64.5, 200.5);
        var sent = Projection.target(EYES, FEET, reference, true);
        assertEquals(Optional.empty(), Projection.resend(EYES, FEET, reference, true, sent));
    }

    @Test void driftBeyondADegreeSendsANewPointAndWithinOneKeepsIt() {
        var reference = new Vec3(1000.5, EYES.y, 0.5);
        var sent = Projection.target(EYES, FEET, reference, true);
        // Sidestep half a block: the sent point is now about a degree off the reference.
        var step = new Vec3(0, 0, 0.3);
        assertEquals(Optional.empty(), Projection.resend(EYES.add(step), FEET.add(step), reference, true, sent), "Under a degree");
        var stride = new Vec3(0, 0, 1.2);
        var resent = Projection.resend(EYES.add(stride), FEET.add(stride), reference, true, sent);
        assertTrue(resent.isPresent(), "Over a degree");
        assertTrue(degrees(EYES.add(stride), Vec3.atCenterOf(resent.get()), reference) < degrees(EYES.add(stride), Vec3.atCenterOf(sent), reference));
    }

    @Test void theSameBlockIsNeverSentAgainWhateverItsRoundingDrift() {
        // At thirty-two blocks a block's rounding alone can exceed a degree. A point whose fresh projection is the block
        // already held is kept: nothing better could be sent, and sending it every tick would be all there is to it.
        var random = new Random(1);
        int rounded = 0;
        for (int i = 0; i < 2_000; i++) {
            var reference = EYES.add(random.nextGaussian() * 500, random.nextGaussian() * 30, random.nextGaussian() * 500);
            if (FEET.distanceTo(reference) < Projection.NEAR) continue;
            var sent = Projection.target(EYES, FEET, reference, true);
            if (Projection.drifted(EYES, Vec3.atCenterOf(sent), reference)) rounded++;
            assertEquals(Optional.empty(), Projection.resend(EYES, FEET, reference, true, sent));
        }
        assertTrue(rounded > 0, "The rounding does exceed a degree somewhere");
    }

    @Test void walkingTowardsOrAwayFromThePointSendsANewOneAtTheEdgesOfItsRange() {
        var reference = new Vec3(1000.5, EYES.y, 0.5);
        var sent = Projection.target(EYES, FEET, reference, true);
        var toward = new Vec3(17, 0, 0);
        assertTrue(Projection.resend(EYES.add(toward), FEET.add(toward), reference, true, sent).isPresent(), "Nearer than sixteen");
        var away = new Vec3(-25, 0, 0);
        assertTrue(Projection.resend(EYES.add(away), FEET.add(away), reference, true, sent).isPresent(), "Fifty-six or further");
        var little = new Vec3(5, 0, 0);
        assertEquals(Optional.empty(), Projection.resend(EYES.add(little), FEET.add(little), reference, true, sent), "Within the range");
    }

    @Test void aReferenceComingNearIsSentAsItIs() {
        var reference = new Vec3(60.5, EYES.y, 0.5);
        var sent = Projection.target(EYES, FEET, reference, true);
        assertNotEquals(BlockPos.containing(reference), sent, "Sixty blocks: projected");
        var closer = new Vec3(20, 0, 0);
        assertEquals(Optional.of(BlockPos.containing(reference)), Projection.resend(EYES.add(closer), FEET.add(closer), reference, true, sent));
        // A near reference held as it is, the viewer backing off: kept while it serves, then projected.
        var held = BlockPos.containing(reference);
        var fifty = new Vec3(10, 0, 0);
        assertEquals(Optional.empty(), Projection.resend(EYES.add(fifty), FEET.add(fifty), reference, true, held), "Fifty blocks: still serves");
        var fiftySeven = new Vec3(3, 0, 0);
        assertTrue(Projection.resend(EYES.add(fiftySeven), FEET.add(fiftySeven), reference, true, held).isPresent(),
                "Fifty-seven blocks: past the bowtie's margin");
    }

    @Test void aDirectionIsNeverSentAsAPlaceHoweverNearItLies() {
        // Beyond 332 blocks straight up or down, a holder can be a few blocks off horizontally: vanilla sends only an angle.
        var reference = new Vec3(20.5, EYES.y, 7.5);
        var sent = Projection.target(EYES, FEET, reference, false);
        assertNotEquals(BlockPos.containing(reference), sent, "Not the holder's column");
        assertEquals(Projection.FAR, EYES.distanceTo(Vec3.atCenterOf(sent)), 1.0, "Thirty-two blocks along its direction");
        assertTrue(degrees(EYES, Vec3.atCenterOf(sent), reference) < 2);
        assertEquals(Optional.empty(), Projection.resend(EYES, FEET, reference, false, sent), "Kept while it serves");
        var straightAbove = new Vec3(EYES.x, EYES.y, EYES.z);
        assertTrue(clientDistance(FEET, Projection.target(EYES, FEET, straightAbove, false)) < 64, "No direction: still a bowtie");
    }
}
