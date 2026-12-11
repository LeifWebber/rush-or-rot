package dev.rushorrot.lobby;

import java.util.function.Consumer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * A packet-only statue turning to face someone the way a player does: the head first, at most {@link #HEAD_LEAD}
 * degrees ahead of the body, and the body after it until it faces them squarely.
 *
 * <p>No packet sets a body's rotation. A vanilla client works it out every tick ({@code LivingEntity.tickHeadTurn}):
 * standing still, the body only moves when the entity's own rotation ({@code yRot}) is more than
 * {@link #HEAD_LEAD} degrees from it, and then just far enough to be {@link #HEAD_LEAD} behind; during a swing it eases
 * towards {@code yRot}. So the body is steered through {@code yRot}: while the body moves, and for {@link #SETTLE_TICKS}
 * after, so the client's interpolation of {@code yRot} catches up, {@code yRot} is sent {@link #HEAD_LEAD} past where the
 * body should be, dragging it exactly there; then {@code yRot} is sent where the body is, which leaves it still. During
 * a swing the body eases to {@code yRot} by itself, so {@code yRot} is sent where the body should be, and the drag
 * resumes once the swing is over.
 *
 * <p>The head ({@code yHeadRot}) and the nod ({@code xRot}) are sent as they are. A model the client spawned has its
 * body where its head is ({@code LivingEntity.recreateFromPacket}), so a turn starts from {@link #StatueTurn(float)}'s
 * facing.
 */
final class StatueTurn {
    /** Vanilla's {@code LivingEntity.getMaxHeadRotationRelativeToBody}: how far a body trails its rotation. */
    static final float HEAD_LEAD = 50;
    /** The share of what is left that the body turns each tick, at least {@link #MIN_STEP} and at most {@link #MAX_STEP} degrees. */
    static final float EASE = .15f, MIN_STEP = 1, MAX_STEP = 12;
    /** Ticks {@code yRot} keeps dragging after the body last moved: the client interpolates a rotation over three. */
    static final int SETTLE_TICKS = 5;

    private float body, head, pitch;
    /** Which way the body last moved: the side {@code yRot} is sent past it while it settles. */
    private float side = 1;
    private int settling;

    StatueTurn(float facing) { body = head = facing; }

    float body() { return body; }
    float head() { return head; }
    float pitch() { return pitch; }

    /**
     * One tick towards facing {@code yaw} and nodding to {@code pitch}: the body moves a step, the head goes to
     * {@code yaw} as far as {@link #HEAD_LEAD} from the body allows. Returns the {@code yRot} to send this tick;
     * {@code swinging} while the client plays a swing on the model.
     */
    float step(float yaw, float pitch, boolean swinging) {
        float left = Mth.wrapDegrees(yaw - body);
        if (left != 0) {
            float step = Math.abs(left) <= MIN_STEP ? Math.abs(left) : Mth.clamp(Math.abs(left) * EASE, MIN_STEP, MAX_STEP);
            side = Math.signum(left);
            body = Mth.wrapDegrees(body + side * step);
            settling = SETTLE_TICKS;
        } else if (settling > 0 && !swinging) settling--; // A swing may end before the body is there: drag it after.
        head = body + Mth.clamp(Mth.wrapDegrees(yaw - body), -HEAD_LEAD, HEAD_LEAD);
        this.pitch = pitch;
        return settling > 0 && !swinging ? body + side * HEAD_LEAD : body;
    }

    /** One tick of {@link #step}, sending only what moved at the client's resolution. */
    void turn(Entity model, float yaw, float pitch, boolean swinging, Consumer<Packet<? super ClientGamePacketListener>> send) {
        float rotation = step(yaw, pitch, swinging);
        byte packedHead = Mth.packDegrees(head), packedRotation = Mth.packDegrees(rotation), nod = Mth.packDegrees(pitch);
        if (packedHead != Mth.packDegrees(model.getYHeadRot())) {
            model.setYHeadRot(head);
            send.accept(new ClientboundRotateHeadPacket(model, packedHead));
        }
        if (packedRotation != Mth.packDegrees(model.getYRot()) || nod != Mth.packDegrees(model.getXRot())) {
            model.setYRot(rotation); model.setXRot(pitch);
            send.accept(new ClientboundMoveEntityPacket.Rot(model.getId(), packedRotation, nod, true));
        }
    }
}
