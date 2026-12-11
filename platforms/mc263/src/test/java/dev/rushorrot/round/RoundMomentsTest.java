package dev.rushorrot.round;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class RoundMomentsTest {
    /** A listener at an optional dependency's boundary may fail to link as well as throw; neither reaches the round. */
    @Test void aFailingListenerNeverReachesThePublisherAndTheOthersStillHear() {
        var heard = new ArrayList<RoundMoments.Moment>();
        var stops = List.of(
                RoundMoments.listen(moment -> { throw new IllegalStateException("listener failure"); }),
                RoundMoments.listen(moment -> { throw new NoClassDefFoundError("net/casual/arcade/Missing"); }),
                RoundMoments.listen(heard::add));
        try {
            var moment = new RoundMoments.RoundStarted(UUID.randomUUID());
            assertDoesNotThrow(() -> RoundMoments.tell(moment));
            assertEquals(List.of(moment), heard);
        } finally {
            stops.forEach(Runnable::run);
        }
        assertFalse(RoundMoments.heard());
    }
}
