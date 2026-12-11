package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.LobbyContext;
import dev.rushorrot.lobby.LobbyInteractions.Result;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.record.RecordDesk;
import dev.rushorrot.world.LobbyWorld;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;

/**
 * Career cards (生涯名片, issue #131): in camp, sneaking and right-clicking another player opens their career on the
 * record desk's dialog ({@link RecordDesk#openCareer}), human or monster alike, as long as both stand in camp as verified
 * camp bodies. A plain right click, or any click outside the camp, is left exactly as it was. There is no command.
 */
final class CampCareerCards {
    private CampCareerCards() {}

    /**
     * {@link Result#UNREGISTERED} unless {@code packet} is a sneaking click on another verified camp body. The native
     * client tries the main hand and then the off hand with the same click; the off hand's try is consumed without
     * opening anything, so one click opens one card.
     */
    static Result click(LobbyInteractions router, ServerPlayer viewer, ServerboundInteractPacket packet) {
        if (!packet.usingSecondaryAction() || !LobbyWorld.isLobby(viewer.level())) return Result.UNREGISTERED;
        if (!(viewer.level().getEntity(packet.entityId()) instanceof ServerPlayer subject) || subject == viewer
                || !campBody(subject) || !campBody(viewer)) return Result.UNREGISTERED;
        if (packet.hand() != InteractionHand.MAIN_HAND) return Result.INPUT;
        var box = subject.getBoundingBox();
        var eye = viewer.getEyePosition();
        var nearest = new Vec3(Math.clamp(eye.x, box.minX, box.maxX), Math.clamp(eye.y, box.minY, box.maxY), Math.clamp(eye.z, box.minZ, box.maxZ));
        var result = router.validate(viewer, router.round(), LobbyContext.HISTORY, nearest);
        var hit = packet.location();
        double reach = box.getSize() + 1;
        if (result == Result.ACCEPTED && hit != null && (!Double.isFinite(hit.lengthSqr()) || hit.lengthSqr() > reach * reach)) result = Result.INPUT;
        if (result == Result.ACCEPTED && !RecordDesk.openCareer(viewer, subject.getUUID())) result = Result.UNAVAILABLE;
        return result;
    }

    /**
     * A body verified to stand in camp: a camp human, a monster waiting in the courtyard, or anyone in camp during a
     * round; never a spectator or a camera observer.
     */
    private static boolean campBody(ServerPlayer player) {
        return PlayerProfiles.verifiedLobbyBody(player) && !player.isSpectator() && !PlayerProfiles.observing(player);
    }
}
