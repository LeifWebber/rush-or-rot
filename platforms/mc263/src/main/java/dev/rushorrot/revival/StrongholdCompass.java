package dev.rushorrot.revival;

import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.StrongholdPlace;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;

/**
 * 要塞指针 (docs/plan/要塞指针.md): a human who walks into one of the round overworld's strongholds has it recorded on the
 * round (the participant's {@link Participant#strongholdFound()}, durable and kept across lives); every later altar
 * revival hands that human a {@link WaypointCompass.Kind#STRONGHOLD} compass pointing at it.
 */
public final class StrongholdCompass {
    /** Ticks between checks; vanilla's own location advancements (隔墙有眼) look this often too. */
    static final int INTERVAL = 20;
    static final String FOUND = "已记下这座要塞 · 复生后会得到指向它的指针";
    private record Reported(UUID round, int life, StrongholdPlace place) {}
    /** Server → player → the find last reported, so one waiting to commit is not announced again. */
    private static final Map<MinecraftServer, Map<UUID, Reported>> REPORTED = new WeakHashMap<>();

    private StrongholdCompass() {}

    /** Server thread, every tick: records the stronghold each active human stands in. */
    public static void tick(MinecraftServer server, RoundSnapshot round, RoundSession session) {
        var reported = REPORTED.computeIfAbsent(server, s -> new HashMap<>());
        if (round == null) { reported.clear(); return; }
        if (server.getTickCount() % INTERVAL != 0) return;
        reported.values().removeIf(last -> !last.round.equals(round.roundId()));
        if (round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE) return;
        for (var player : server.getPlayerList().getPlayers()) {
            var life = round.participants().get(player.getUUID());
            if (life == null || life.role() != ParticipantRole.HUMAN_ACTIVE || !PlayerProfiles.verifiedRoundBody(player)) continue;
            var place = within(player.level(), player.blockPosition()).orElse(null);
            if (place == null || place.equals(life.stronghold())) continue;
            // Reported on every check until the round holds it: the session queues a find once, and one whose queued
            // event was dropped (a recovery, a refusal) is simply queued again. Only the line to the player is once.
            if (!session.strongholdFound(round.roundId(), player.getUUID(), life.lifeSequence(), place)) continue;
            var found = new Reported(round.roundId(), life.lifeSequence(), place);
            if (!found.equals(reported.put(player.getUUID(), found))) Notices.hint(player, FOUND);
        }
    }

    /**
     * The stronghold {@code pos} lies in a piece of, if {@code level} is a round's overworld: its portal room's centre,
     * or the whole stronghold's centre lacking one, so every visitor of the same stronghold gets the same point.
     */
    public static Optional<StrongholdPlace> within(ServerLevel level, BlockPos pos) {
        if (!RoundWorldBundle.owns(level) || !RoundWorldBundle.semanticDimension(level).equals(Level.OVERWORLD)) return Optional.empty();
        // The check vanilla's location predicate makes for a structure (LocationPredicate.matches), loaded chunk first.
        if (!level.isLoaded(pos)) return Optional.empty();
        var start = level.structureManager().getStructureWithPieceAt(pos, holder -> holder.is(BuiltinStructures.STRONGHOLD));
        return start.isValid() ? Optional.of(centre(start)) : Optional.empty();
    }

    /** The portal room's centre (one per stronghold), else the whole stronghold's; fixed for each stronghold. */
    static StrongholdPlace centre(StructureStart start) {
        var box = start.getPieces().stream().filter(piece -> piece instanceof StrongholdPieces.PortalRoom).findFirst()
                .map(StructurePiece::getBoundingBox).orElseGet(start::getBoundingBox);
        var centre = box.getCenter();
        return new StrongholdPlace(centre.getX(), centre.getY(), centre.getZ());
    }

    /**
     * Server thread, while an altar revival builds {@code life}'s body for {@code landing}, a level of the round: puts a
     * compass to the stronghold this human found into the hotbar ({@link WaypointCompass#toHotbar}), unless the body
     * (with what its previous life kept) already holds one to that very point. Whatever the compass displaces and finds no
     * room joins {@code leftovers}.
     */
    public static void give(ServerPlayer player, Participant life, ServerLevel landing, List<ItemStack> leftovers) {
        var place = life.strongholdFound().orElse(null);
        if (place == null) return;
        var overworld = RoundWorldBundle.portalDestination(landing, Level.OVERWORLD);
        if (overworld == null || !RoundWorldBundle.owns(overworld)) return;
        var at = GlobalPos.of(overworld.dimension(), new BlockPos(place.x(), place.y(), place.z()));
        if (WaypointCompass.holds(player, WaypointCompass.Kind.STRONGHOLD, at)) return;
        WaypointCompass.toHotbar(player, WaypointCompass.stack(WaypointCompass.Kind.STRONGHOLD, player.getName().getString(), at), leftovers);
    }
}
