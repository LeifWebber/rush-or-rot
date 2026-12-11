package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.util.Mth;
import org.junit.jupiter.api.Test;

/**
 * A statue's turn ({@link StatueTurn}) as a vanilla client plays it: the client below interpolates each rotation it is
 * sent over three ticks and moves the body as {@code LivingEntity.tick} and {@code tickHeadTurn} do for an entity
 * standing still, easing to its rotation during a swing.
 */
class StatueTurnTest {
    /** The body as a client works it out from the rotations it is sent. */
    private static final class Client {
        float rotation, body, target;
        int steps;
        Client(float facing) { rotation = body = target = facing; }

        void receive(float sent) { if (sent != target) { target = sent; steps = 3; } }

        void tick(boolean swinging) {
            if (steps > 0) { rotation += Mth.wrapDegrees(target - rotation) / steps; steps--; }
            if (swinging) body += Mth.wrapDegrees(rotation - body) * .3f;
            float lead = Mth.wrapDegrees(rotation - body);
            if (Math.abs(lead) > StatueTurn.HEAD_LEAD) body += lead - Math.signum(lead) * StatueTurn.HEAD_LEAD;
        }
    }

    private static float apart(float a, float b) { return Math.abs(Mth.wrapDegrees(a - b)); }

    /** Runs {@code ticks} towards {@code yaw}; the turn and the client end where they are. */
    private static void run(StatueTurn turn, Client client, float yaw, int ticks, int swingFrom, int swingTicks) {
        for (int t = 0; t < ticks; t++) {
            boolean swinging = t >= swingFrom && t < swingFrom + swingTicks;
            client.receive(turn.step(yaw, 0, swinging));
            client.tick(swinging);
        }
    }

    @Test void theHeadLeadsAndTheBodyFollowsUntilItFacesTheViewer() {
        var turn = new StatueTurn(0);
        var client = new Client(0);
        client.receive(turn.step(120, 10, false));
        client.tick(false);
        assertEquals(StatueTurn.HEAD_LEAD + turn.body(), turn.head(), 1e-3, "The head turns first, as far as it can ahead of the body");
        assertTrue(turn.body() <= StatueTurn.MAX_STEP, "The body only starts to turn");
        assertEquals(10, turn.pitch(), 1e-3);
        run(turn, client, 120, 60, Integer.MAX_VALUE, 0);
        assertEquals(120, turn.body(), 1e-3);
        assertEquals(120, turn.head(), 1e-3);
        assertTrue(apart(client.body, 120) < 1, "The client's body faces the viewer squarely: " + client.body);
        assertEquals(120, turn.step(120, 0, false), 1e-3, "Settled, the rotation is sent where the body is");
    }

    @Test void theBodyTurnsBackToItsFacingAcrossTheSeam() {
        var turn = new StatueTurn(170);
        var client = new Client(170);
        run(turn, client, -100, 60, Integer.MAX_VALUE, 0);
        assertTrue(apart(client.body, -100) < 1, "Turned the short way round past 180: " + client.body);
        run(turn, client, 170, 60, Integer.MAX_VALUE, 0);
        assertTrue(apart(client.body, 170) < 1, "Back to its facing: " + client.body);
    }

    @Test void aSwingMidTurnStillEndsFacingTheViewer() {
        var turn = new StatueTurn(0);
        var client = new Client(0);
        run(turn, client, -150, 60, 3, StatueTurn.SETTLE_TICKS + 3);
        assertTrue(apart(client.body, -150) < 1, "A swing eases the body to the rotation, which is where the body should be: " + client.body);
    }

    @Test void aSmallLookAsideOnlyNudgesTheBody() {
        var turn = new StatueTurn(0);
        var client = new Client(0);
        run(turn, client, 20, 60, Integer.MAX_VALUE, 0);
        assertTrue(apart(client.body, 20) < 1, "The body ends square to the viewer: " + client.body);
        assertEquals(20, turn.head(), 1e-3);
    }
}
