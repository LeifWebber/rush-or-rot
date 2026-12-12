package dev.rushorrot.endportal;

import dev.rushorrot.core.round.EndPortalPlace;
import dev.rushorrot.core.round.EndPortalReveal;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.locator.EndPortalWaypoints;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.RoundAudience;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.player.PlayerProfiles;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;

/**
 * Humans entering the round's End through an End portal of its overworld (docs/plan/末地传送门公布.md 2): recognises the
 * entry, reports it to the round, tells the round about it once committed, and reports once a second who stands in the
 * End ({@link #inEnd}).
 *
 * <p><b>Recognising an entry.</b> Only vanilla's End portal teleport counts: {@code EndPortalBlock.getPortalDestination}
 * answering a player in the round's overworld with a way into the round's End notes the portal block touched
 * ({@link #portalDestination}); the dimension change that teleport makes, from that very level into the round's End
 * within the same tick, takes the note ({@link #dimensionChanged}). A teleport that did not happen leaves its note to
 * be forgotten at the end of the tick; every other way into the End (a command, a respawn, a sortie, the celebration,
 * a reconnect) never asks a portal and so is never an entry. The portal is named by its centre ({@link #place}).
 *
 * <p><b>Reporting.</b> An entry is offered to the round every tick until it takes it ({@link Access#report}): a full
 * checkpoint save or another moment the round accepts no event only delays it. Until then the entrant is left out of
 * {@link #inEnd}, so the round does not count an End occupied by an entry it has yet to hear of; an entrant who leaves
 * the End meanwhile is forgotten.
 *
 * <p><b>Telling.</b> Once an entry commits ({@link #committed}), the result {@link EndPortalReveal#enter} gives on the
 * transition's {@code before} decides what is said: an entry that starts a countdown is told in chat to the round's
 * humans outside the End (with when the portal is revealed) and to its monsters; the entrant learns on the action bar
 * when the portal it used is exposed, once its client has loaded the End.
 */
public final class EndPortalEntries {
    /** At most this many portal blocks are walked to find a portal's extent; vanilla's portal has nine. */
    static final int MAX_BLOCKS = 16;

    /** What entries read from, and report to, the round runtime. */
    public interface Access extends EndPortalWaypoints.Access {
        /**
         * Offers {@code player}'s entry through the portal at {@code place} to the round. True once nothing is left to
         * offer: the round queued it, or it means nothing (no longer an active human, a round no longer live). False
         * while the round takes no event; it is offered again next tick.
         */
        boolean report(ServerPlayer player, EndPortalPlace place);
    }

    /** A portal teleport asked this tick: from where, and the portal block touched. */
    private record Note(ServerLevel source, BlockPos entry, int tick) {}
    /** An entry the round has yet to take, made into {@code end}. */
    private record Unreported(EndPortalPlace place, ServerLevel end) {}
    /**
     * An action-bar line owed to an entrant once its client has loaded {@code level}: how long until the portal at
     * {@code place} of round {@code roundId} is exposed, worded as {@code kind} (ANNOUNCED or PENDING), with the time
     * left when it is said.
     */
    private record Owed(ServerLevel level, UUID roundId, EndPortalPlace place, EndPortalReveal.Kind kind) {}

    private static final Map<MinecraftServer, EndPortalEntries> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    private final Map<UUID, Note> notes = new HashMap<>();
    /** In the order the entries were confirmed, which is the order they are offered to the round in. */
    private final Map<UUID, Unreported> unreported = new java.util.LinkedHashMap<>();
    private final Map<UUID, Owed> owed = new HashMap<>();

    private EndPortalEntries(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new EndPortalEntries(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /**
     * {@code EndPortalBlock.getPortalDestination} answered {@code entity} touching {@code entry} in {@code source}: noted
     * for {@code entity} if it is a player, and for every player riding it, however deep. A vehicle crossing to another
     * dimension takes its passengers along within the same teleport ({@code Entity.teleportCrossDimension}), each
     * through its own {@code teleport} and so its own dimension change.
     */
    public static void portalDestination(ServerLevel source, Entity entity, BlockPos entry, TeleportTransition destination) {
        if (destination == null) return;
        var entries = INSTANCES.get(source.getServer());
        if (entries == null || !entries.access.overworld(source) || !entries.access.end(destination.newLevel())) return;
        var note = new Note(source, entry.immutable(), source.getServer().getTickCount());
        if (entity instanceof ServerPlayer player) entries.notes.put(player.getUUID(), note);
        for (var passenger : entity.getIndirectPassengers()) {
            if (passenger instanceof ServerPlayer player) entries.notes.put(player.getUUID(), note);
        }
    }

    /** {@code ServerPlayer.triggerDimensionChangeTriggers}: {@code player} has just come from {@code previous}. */
    public static void dimensionChanged(ServerPlayer player, ServerLevel previous) {
        var entries = INSTANCES.get(player.level().getServer());
        if (entries == null) return;
        var note = entries.notes.remove(player.getUUID());
        if (note == null || note.source != previous || note.tick != previous.getServer().getTickCount()
                || !entries.access.overworld(previous) || !entries.access.end(player.level())) return;
        // A later entry is offered after every earlier one still waiting, even by the same player.
        entries.unreported.remove(player.getUUID());
        entries.unreported.put(player.getUUID(), new Unreported(place(previous, note.entry), player.level()));
    }

    /**
     * The portal {@code entry} belongs to, by its centre: the middle of the box around the End portal blocks joined to
     * {@code entry} on its layer (vanilla's 3 × 3 portal: its middle block, where the last eye of ender plays the
     * portal's opening sound). Whichever block of a portal a player touched, every entrant names the same point.
     */
    public static EndPortalPlace place(ServerLevel level, BlockPos entry) {
        if (!level.getBlockState(entry).is(Blocks.END_PORTAL)) return new EndPortalPlace(entry.getX(), entry.getY(), entry.getZ());
        // TODO: [Refactor] A creative build could join more than MAX_BLOCKS portal blocks; the walk then stops early and
        //  its centre depends on the block touched. Survival cannot build such a portal, so the bound only keeps a
        //  pathological build from costing a long walk; name such a portal by a stable corner if one ever matters.
        var seen = new HashSet<BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        seen.add(entry);
        queue.add(entry);
        int minX = entry.getX(), maxX = minX, minZ = entry.getZ(), maxZ = minZ;
        while (!queue.isEmpty()) {
            var at = queue.poll();
            minX = Math.min(minX, at.getX()); maxX = Math.max(maxX, at.getX());
            minZ = Math.min(minZ, at.getZ()); maxZ = Math.max(maxZ, at.getZ());
            for (var direction : Direction.Plane.HORIZONTAL) {
                var next = at.relative(direction);
                if (seen.size() >= MAX_BLOCKS || seen.contains(next) || !level.getBlockState(next).is(Blocks.END_PORTAL)) continue;
                seen.add(next);
                queue.add(next);
            }
        }
        return new EndPortalPlace(Math.floorDiv(minX + maxX, 2), entry.getY(), Math.floorDiv(minZ + maxZ, 2));
    }

    /**
     * The participants of {@code round} whose bodies stand in its End now, for the round's once-a-second tick: online
     * on this server, not an administrative spectator, and not entrants whose entry the round has yet to take. Who among
     * them counts (an online active human) is the round's own rule ({@link EndPortalReveal#validHuman}).
     */
    public static Set<UUID> inEnd(MinecraftServer server, RoundSnapshot round) {
        var entries = INSTANCES.get(server);
        if (entries == null) return Set.of();
        var present = new HashSet<UUID>();
        for (var player : server.getPlayerList().getPlayers()) {
            if (round.participants().containsKey(player.getUUID()) && entries.access.end(player.level())
                    && !entries.unreported.containsKey(player.getUUID()) && !PlayerProfiles.isAdministrativeSpectator(player))
                present.add(player.getUUID());
        }
        return present;
    }

    /**
     * Server thread, every tick: forgets this tick's unused portal notes, offers each entry not yet taken to the round,
     * and gives each entrant its owed line once its client has loaded the End. An entrant who left the End before
     * either is forgotten.
     */
    public static void tick(MinecraftServer server) {
        var entries = INSTANCES.get(server);
        if (entries != null) entries.update(server);
    }

    private void update(MinecraftServer server) {
        notes.clear();
        for (var it = unreported.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            var player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null || player.level() != entry.getValue().end || access.report(player, entry.getValue().place)) it.remove();
        }
        for (var it = owed.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            var player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null || player.level() != entry.getValue().level) { it.remove(); continue; }
            if (PlayerProfiles.isLocked(player) || !ClientLevelLoad.loaded(player)) continue;
            it.remove();
            var line = line(access.view().orElse(null), entry.getValue());
            if (line != null) Notices.hint(player, line);
        }
    }

    /**
     * The line owed, with the time left now on the live {@code round}; null once there is nothing to wait for (the
     * portal shows or is unknown again, the End emptied, another round).
     */
    private static String line(RoundSnapshot round, Owed owed) {
        if (round == null || !round.roundId().equals(owed.roundId)) return null;
        var remaining = EndPortalReveal.remainingNanos(round, owed.place);
        if (remaining.isEmpty()) return null;
        long seconds = Math.max(1, Notices.secondsCeil(remaining.getAsLong()));
        return owed.kind == EndPortalReveal.Kind.ANNOUNCED
                ? "你使用的传送门位置将在 " + Notices.key(seconds) + " 秒后暴露"
                : "这扇传送门的位置将在 " + Notices.key(seconds) + " 秒后暴露";
    }

    /**
     * After the commit of {@code playerId}'s entry through the portal at {@code place} ({@code RoundEngine.END_PORTAL_ENTRY}):
     * what it meant, {@link EndPortalReveal#enter} on {@code before} as the round judged it, is told. A countdown started
     * ({@link EndPortalReveal.Kind#ANNOUNCED}) is told in chat to the round's humans outside the End, with the delay, and
     * to its monsters (a fallen player yet to choose included), without; the humans in the End and the entrant hear
     * nothing. The entrant is told on the action bar, once loaded in the End, how long until its portal is exposed: the
     * whole delay for a countdown started, what remains of one under way ({@link EndPortalReveal.Kind#PENDING}). A
     * portal already showing, or an entry that meant nothing, says nothing.
     */
    public static void committed(MinecraftServer server, UUID playerId, EndPortalPlace place, RoundSnapshot before, RoundSnapshot after) {
        var entries = INSTANCES.get(server);
        if (entries == null) return;
        var result = EndPortalReveal.enter(before, playerId, place);
        if (result.kind() != EndPortalReveal.Kind.ANNOUNCED && result.kind() != EndPortalReveal.Kind.PENDING) return;
        long seconds = Math.max(1, Notices.secondsCeil(result.remainingNanos()));
        var entrant = server.getPlayerList().getPlayer(playerId);
        if (result.kind() == EndPortalReveal.Kind.ANNOUNCED) {
            var name = Notices.name(before.participants().get(playerId).name());
            for (var human : RoundAudience.humans(server, after)) {
                if (human.getUUID().equals(playerId) || entries.access.end(human.level())) continue;
                Notices.personal(human, name + " 已进入末地，其使用的传送门位置将在 " + Notices.key(seconds) + " 秒后公布");
            }
            for (var monster : RoundAudience.monsters(server, after)) Notices.personal(monster, name + " 已进入末地");
        }
        if (entrant == null || !entries.access.end(entrant.level())) return;
        entries.owed.put(playerId, new Owed(entrant.level(), after.roundId(), place, result.kind()));
    }
}
