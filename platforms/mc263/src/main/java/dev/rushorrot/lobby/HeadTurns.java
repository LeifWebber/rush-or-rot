package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Point;
import java.util.function.Consumer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * A packet-only camp model following a nearby viewer with its head, as far as it can without turning its body from
 * where its point faces: the courtyard's chained creepers. {@link StatueTurn} turns a statue's body after its head.
 */
final class HeadTurns {
    /** Where the head should point; {@code watching} is whether the viewer is close enough to be followed. */
    record Gaze(float yaw, float pitch, boolean watching) {}

    private HeadTurns() {}

    /**
     * The head turned toward {@code eye} when it is within {@code range} of the model's eyes ({@code eyeHeight} above
     * the point), clamped to {@code maxYaw} either side of the point's facing and {@code maxPitch} up or down; the
     * point's own facing otherwise.
     */
    static Gaze toward(Point point, double eyeHeight, Vec3 eye, double range, float maxYaw, float maxPitch) {
        double dx = eye.x - point.x(), dy = eye.y - point.y() - eyeHeight, dz = eye.z - point.z();
        double flat = Math.sqrt(dx * dx + dz * dz);
        boolean watching = flat > .3 && flat * flat + dy * dy <= range * range;
        float yaw = point.yaw(), pitch = 0;
        if (watching) {
            float toward = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
            yaw += Mth.clamp(Mth.wrapDegrees(toward - yaw), -maxYaw, maxYaw);
            pitch = Mth.clamp((float) -Math.toDegrees(Math.atan2(dy, flat)), -maxPitch, maxPitch);
        }
        return new Gaze(yaw, pitch, watching);
    }

    /** Sends only what moved at the client's resolution: a head turn, a nod, both or nothing. */
    static void turn(Entity model, float yaw, float pitch, Consumer<Packet<? super ClientGamePacketListener>> send) {
        byte head = Mth.packDegrees(yaw), nod = Mth.packDegrees(pitch);
        if (head != Mth.packDegrees(model.getYHeadRot())) {
            model.setYHeadRot(yaw);
            send.accept(new ClientboundRotateHeadPacket(model, head));
        }
        if (nod != Mth.packDegrees(model.getXRot())) {
            model.setXRot(pitch);
            send.accept(new ClientboundMoveEntityPacket.Rot(model.getId(), Mth.packDegrees(model.getYRot()), nod, true));
        }
    }
}
