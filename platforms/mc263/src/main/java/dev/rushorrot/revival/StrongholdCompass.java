package dev.rushorrot.revival;

import dev.rushorrot.core.round.Deed;
import dev.rushorrot.core.round.Deeds;
import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.StructurePlace;
import dev.rushorrot.fortress.FortressDiscoveries;
import dev.rushorrot.fortress.FortressSite;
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
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;

/**
 * 要塞指针 (docs/plan/复生补给解锁与商人对话.md 2): a human who walks into one of the round overworld's strongholds or
 * one of its nether's fortresses has it recorded among the round's deeds ({@link Deeds#stronghold},
 * {@link Deeds#fortress}, durable and kept across lives). Either one unlocks the compass on the wandering trader's
 * shelf; a bought compass comes with the revival's supplies, holding both targets ({@link WaypointCompass#strongholdCompass}).
 * Walking into a fortress is also the round's discovery of it (下界要塞的发现与公布, {@link #fortressEntered}).
 */
public final class StrongholdCompass {
    /** Ticks between checks; vanilla's own location advancements (隔墙有眼) look this often too. */
    static final int INTERVAL = 20;
    static final String FOUND = "已记下这座要塞的位置";
    private record Reported(UUID round, int life, Deeds.Note note) {}
    /** Server → player and structure kind → the find last reported, so one waiting to commit is not announced again. */
    private static final Map<MinecraftServer, Map<String, Reported>> REPORTED = new WeakHashMap<>();

    private StrongholdCompass() {}

    /**
     * Server thread, every tick: records the stronghold or nether fortress each active human stands in, and keeps the
     * needle of every carried 要塞指针 on its holder's level.
     */
    public static void tick(MinecraftServer server, RoundSnapshot round, RoundSession session) {
        var reported = REPORTED.computeIfAbsent(server, s -> new HashMap<>());
        if (round == null) { reported.clear(); return; }
        if (server.getTickCount() % INTERVAL != 0) return;
        reported.values().removeIf(last -> !last.round.equals(round.roundId()));
        if (round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE) return;
        check(server, round, session);
    }

    /** One check of every player, {@link #INTERVAL} ticks apart while the round runs. */
    static void check(MinecraftServer server, RoundSnapshot round, RoundSession session) {
        checkWith(server, round, session == null ? null : reports(session));
    }

    /** {@link #check} reporting to {@code reports}; a test scripts the round's side. */
    static void checkWith(MinecraftServer server, RoundSnapshot round, Reports reports) {
        var reported = REPORTED.computeIfAbsent(server, s -> new HashMap<>());
        for (var player : server.getPlayerList().getPlayers()) {
            // A compass that came into these hands since their last level change (out of a shulker box or an ender
            // chest, off the ground, from another player) may still point at the level it was last carried in.
            WaypointCompass.retarget(player);
            var life = round.participants().get(player.getUUID());
            if (life == null || life.role() != ParticipantRole.HUMAN_ACTIVE || !PlayerProfiles.verifiedRoundBody(player)) continue;
            var stronghold = within(player.level(), player.blockPosition());
            if (stronghold.isPresent()) {
                var note = Deeds.Note.reached(Deed.STRONGHOLD, stronghold.get());
                if (life.deeds().with(note) == life.deeds()) continue;
                // Reported on every check until the round holds it: the session queues a find once, and one whose queued
                // event was dropped (a recovery, a refusal) is simply queued again. Only the line to the player is once.
                if (!reports.deed(round.roundId(), player.getUUID(), life.lifeSequence(), note)) continue;
                var found = new Reported(round.roundId(), life.lifeSequence(), note);
                if (!found.equals(reported.put(player.getUUID() + "/" + note.deed().id(), found))) Notices.hint(player, FOUND);
                continue;
            }
            var fortress = fortressStartAt(player.level(), player.blockPosition()).orElse(null);
            if (fortress != null) fortressEntered(server, round, reports, player, life, fortress);
        }
    }

    /**
     * {@code life}'s {@code player} stands in a piece of {@code fortress}: reports the round's discovery of it
     * (下界要塞的发现与公布), then the 要塞指针's record among the deeds, in that order and each until it is taken, so the
     * deed never commits before the discovery. Neither line is said here: {@link FortressDiscoveries} tells the
     * discoverer or the recorded once the reports commit.
     */
    public static void fortressEntered(MinecraftServer server, RoundSnapshot round, Reports reports, ServerPlayer player,
                                Participant life, StructureStart fortress) {
        var site = FortressSite.of(fortress);
        var note = Deeds.Note.reached(Deed.NETHER_FORTRESS, fortressCentre(fortress));
        boolean recording = life.deeds().with(note) != life.deeds();
        // Before either report: a commit may follow at once, and must find which fortress the deed is in.
        if (recording) FortressDiscoveries.reported(server, round.roundId(), player.getUUID(), site.start(), note.place());
        if (!reports.fortressDiscovered(round.roundId(), player.getUUID(), life.lifeSequence(), site.start(), site.anchor())) return;
        if (recording) reports.deed(round.roundId(), player.getUUID(), life.lifeSequence(), note);
    }

    /** Where a check reports what it found: the round session ({@link #reports}), or a test's script. */
    public interface Reports {
        /** {@link RoundSession#deed}. */
        boolean deed(UUID roundId, UUID playerId, int lifeSequence, Deeds.Note note);
        /** {@link RoundSession#fortressDiscovered}. */
        boolean fortressDiscovered(UUID roundId, UUID playerId, int lifeSequence, NetherFortresses.Start start, StructurePlace anchor);
    }

    private static Reports reports(RoundSession session) {
        return new Reports() {
            @Override public boolean deed(UUID roundId, UUID playerId, int lifeSequence, Deeds.Note note) {
                return session.deed(roundId, playerId, lifeSequence, note);
            }
            @Override public boolean fortressDiscovered(UUID roundId, UUID playerId, int lifeSequence,
                                                        NetherFortresses.Start start, StructurePlace anchor) {
                return session.fortressDiscovered(roundId, playerId, lifeSequence, start, anchor);
            }
        };
    }

    /**
     * The stronghold {@code pos} lies in a piece of, if {@code level} is a round's overworld: its portal room's centre,
     * or the whole stronghold's centre lacking one, so every visitor of the same stronghold gets the same point.
     */
    public static Optional<StructurePlace> within(ServerLevel level, BlockPos pos) {
        return startAt(level, pos, Level.OVERWORLD, BuiltinStructures.STRONGHOLD).map(StrongholdCompass::centre);
    }

    /**
     * The nether fortress {@code pos} lies in a piece of, if {@code level} is a round's nether: the centre of its blaze
     * spawner platform, or the whole fortress's centre lacking one; fixed for each fortress like a stronghold's point.
     */
    public static Optional<StructurePlace> fortressWithin(ServerLevel level, BlockPos pos) {
        return fortressStartAt(level, pos).map(StrongholdCompass::fortressCentre);
    }

    /**
     * The start of the nether fortress {@code pos} lies in a piece of, if {@code level} is a round's nether and the chunk
     * is loaded: the entry vanilla's location advancements judge, and the one 下界要塞的发现与公布 counts.
     */
    public static Optional<StructureStart> fortressStartAt(ServerLevel level, BlockPos pos) {
        return startAt(level, pos, Level.NETHER, BuiltinStructures.FORTRESS);
    }

    private static Optional<StructureStart> startAt(ServerLevel level, BlockPos pos, ResourceKey<Level> dimension,
                                                    ResourceKey<Structure> structure) {
        if (!RoundWorldBundle.owns(level) || !RoundWorldBundle.semanticDimension(level).equals(dimension)) return Optional.empty();
        // The check vanilla's location predicate makes for a structure (LocationPredicate.matches), loaded chunk first.
        if (!level.isLoaded(pos)) return Optional.empty();
        var start = level.structureManager().getStructureWithPieceAt(pos, holder -> holder.is(structure));
        return start.isValid() ? Optional.of(start) : Optional.empty();
    }

    /** The portal room's centre (one per stronghold), else the whole stronghold's; fixed for each stronghold. */
    static StructurePlace centre(StructureStart start) {
        return centreOf(start, StrongholdPieces.PortalRoom.class);
    }

    /** The first blaze spawner platform's centre, else the whole fortress's; fixed for each fortress. */
    static StructurePlace fortressCentre(StructureStart start) {
        return centreOf(start, NetherFortressPieces.MonsterThrone.class);
    }

    private static StructurePlace centreOf(StructureStart start, Class<? extends StructurePiece> piece) {
        var box = start.getPieces().stream().filter(piece::isInstance).findFirst()
                .map(StructurePiece::getBoundingBox).orElseGet(start::getBoundingBox);
        var centre = box.getCenter();
        return new StructurePlace(centre.getX(), centre.getY(), centre.getZ());
    }

    /**
     * Server thread, while an altar revival builds {@code life}'s body for {@code landing}, a level of the round: puts
     * the 要塞指针 this life bought from the wandering trader into the hotbar ({@link WaypointCompass#toHotbar}), with
     * the stronghold and the nether fortress this participant reached, its needle on the landing level's. Whatever the
     * compass displaces and finds no room joins {@code leftovers}.
     */
    public static void give(ServerPlayer player, Participant life, ServerLevel landing, List<ItemStack> leftovers) {
        if (RevivalSupplies.count(life, ShopOffer.STRONGHOLD_COMPASS) == 0) return;
        WaypointCompass.toHotbar(player, compass(player.getName().getString(), life.deeds(), landing), leftovers);
    }

    /** {@code owner}'s compass to the structures of {@code deeds}, in the round {@code landing} belongs to. */
    public static ItemStack compass(String owner, Deeds deeds, ServerLevel landing) {
        var targets = new WaypointCompass.Targets(at(landing, Level.OVERWORLD, deeds.strongholdReached()),
                at(landing, Level.NETHER, deeds.fortressReached()));
        return WaypointCompass.strongholdCompass(owner, targets, landing.dimension());
    }

    private static Optional<GlobalPos> at(ServerLevel landing, ResourceKey<Level> dimension, Optional<StructurePlace> place) {
        var level = RoundWorldBundle.portalDestination(landing, dimension);
        if (place.isEmpty() || level == null || !RoundWorldBundle.owns(level)) return Optional.empty();
        var p = place.get();
        return Optional.of(GlobalPos.of(level.dimension(), new BlockPos(p.x(), p.y(), p.z())));
    }
}
