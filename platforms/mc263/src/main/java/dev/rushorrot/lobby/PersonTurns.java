package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandLook;
import java.util.function.Consumer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * How a person stand looks at people (design 自定义假人 2.2), by its {@link StandLook}: not at all; with its head only,
 * {@link #HEAD_YAW} either side at most and back to its facing for anyone further round ({@link HeadTurns#glance}); or
 * head first and then its whole body ({@link StatueTurn}). One per viewer's statue, made with it.
 */
final class PersonTurns {
    /** A mannequin's eyes are a player's. */
    static final double EYE = 1.62;
    /** A head turning alone goes at most this far from the facing: further, a vanilla client drags the body after it. */
    static final float HEAD_YAW = StatueTurn.HEAD_LEAD;
    /** A head nods at most this far up or down. */
    static final float PITCH = 40;

    private final StandLook look;
    private final StatueTurn body;

    /** A statue on {@code point} looking at people {@code look}'s way, built facing the point's yaw. */
    PersonTurns(StandLook look, Point point) {
        this.look = look;
        body = look == StandLook.BODY ? new StatueTurn(point.yaw()) : null;
    }

    /**
     * Where a statue on {@code point} looking {@code look}'s way looks to follow someone whose eyes are at {@code eye}
     * within {@code range}; not {@link HeadTurns.Gaze#watching} when it does not follow them.
     */
    static HeadTurns.Gaze follow(StandLook look, Point point, Vec3 eye, double range) {
        return switch (look) {
            case STILL -> new HeadTurns.Gaze(point.yaw(), 0, false);
            case HEAD -> HeadTurns.glance(point, EYE, eye, range, HEAD_YAW, PITCH);
            case BODY -> HeadTurns.toward(point, EYE, eye, range, 180, PITCH);
        };
    }

    /**
     * Where it looks at whoever just hit it, whose eyes are at {@code eye}: turned all the way, or with its head as far
     * towards them as it goes without dragging the body.
     */
    static HeadTurns.Gaze struck(StandLook look, Point point, Vec3 eye, double range) {
        if (look != StandLook.HEAD) return follow(look, point, eye, range);
        return HeadTurns.toward(point, EYE, eye, range, HEAD_YAW - HeadTurns.PACKED_STEP, PITCH);
    }

    /** One tick towards {@code gaze}, sending {@code model}'s viewer only what moved; {@code swinging} while it waves. */
    void turn(Entity model, HeadTurns.Gaze gaze, boolean swinging, Consumer<Packet<? super ClientGamePacketListener>> send) {
        switch (look) {
            case STILL -> {}
            case HEAD -> HeadTurns.turn(model, gaze.yaw(), gaze.pitch(), send);
            case BODY -> body.turn(model, gaze.yaw(), gaze.pitch(), swinging, send);
        }
    }
}
