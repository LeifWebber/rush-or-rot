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
 * where its point faces: every courtyard model, and a person stand that only turns its head ({@link #glance}).
 * {@link StatueTurn} turns a statue's body after its head.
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

    /**
     * A head that turns but never drags its body (design 自定义假人 2.2, 只转头): toward {@code eye} like
     * {@link #toward}, but only while it is within {@code maxYaw} of the point's facing; further round the head turns
     * back to the facing, as a person who would have to turn round to follow looks ahead instead. Within the arc the
     * head stops one packed step short of {@code maxYaw}: both the head and the rotation reach a client rounded down to
     * 256ths of a turn, and a head even a little more than {@link StatueTurn#HEAD_LEAD} from the rotation drags the
     * body after it.
     */
    static Gaze glance(Point point, double eyeHeight, Vec3 eye, double range, float maxYaw, float maxPitch) {
        var toward = toward(point, eyeHeight, eye, range, 180, maxPitch);
        if (!toward.watching() || Math.abs(Mth.wrapDegrees(toward.yaw() - point.yaw())) > maxYaw) return new Gaze(point.yaw(), 0, false);
        float limit = maxYaw - PACKED_STEP;
        return new Gaze(point.yaw() + Mth.clamp(Mth.wrapDegrees(toward.yaw() - point.yaw()), -limit, limit), toward.pitch(), true);
    }

    /** One step of a rotation as a packet carries it. */
    static final float PACKED_STEP = 360f / 256;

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
