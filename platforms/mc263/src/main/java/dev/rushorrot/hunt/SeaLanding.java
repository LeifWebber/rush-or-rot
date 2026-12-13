package dev.rushorrot.hunt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * A landing under water near a quarry out at sea, where a zombie rises as a drowned: anywhere around a drifting quarry,
 * or on the course of a cruising one, far enough ahead that the boat is still coming when the drowned rises. Only a
 * zombie: everyone else waits until it lands, and then the land rules put the monster on the shore. A hunter that would
 * rise on a mount ({@link Sweep#horseman}: a drowned rider after a quarry under sail) needs the water to hold the mount
 * and itself on top.
 */
final class SeaLanding implements LandingStrategy {
    private final ServerLevel level;
    private final ServerPlayer player;
    private final ArrayDeque<Candidate> queue = new ArrayDeque<>();
    private Candidate best;

    SeaLanding(ServerLevel level, ServerPlayer player) { this.level = level; this.player = player; }

    @Override
    public void begin(Sweep sweep) {
        best = null;
        var seen = new HashSet<BlockPos>();
        var list = new ArrayList<Candidate>();
        // Only a role with a water form rises from under water; any other waits for the quarry to come ashore.
        boolean seaborne = dev.rushorrot.monster.MonsterForm.seaborne(sweep.kind) != null;
        if (seaborne && !sweep.quarry.drifting()) ahead(sweep, list, seen);
        else if (seaborne) {
            double phase = sweep.random.nextDouble() * Math.PI * 2;
            for (int i = 0; i < SafeDeployment.SEA_COLUMNS; i++)
                water(sweep, list, seen, phase + i * Math.PI * (3 - Math.sqrt(5)),
                        SafeDeployment.MIN_HUMAN_DISTANCE + .5
                                + sweep.random.nextDouble() * (SafeDeployment.SEA_RADIUS - SafeDeployment.MIN_HUMAN_DISTANCE - 1));
        }
        queue.clear(); queue.addAll(list);
    }

    @Override
    public boolean step(Sweep sweep, long tickStartedNanos) {
        return sweep.drain(queue, candidate -> judge(sweep, candidate), tickStartedNanos);
    }

    @Override
    public Candidate best() { return best; }

    @Override
    public boolean revalidate(Candidate candidate, Vec3 target, List<Vec3> humans, dev.rushorrot.monster.MonsterForm horseman) {
        int radius = candidate.ahead ? SafeDeployment.AHEAD_RADIUS : SafeDeployment.SEA_RADIUS;
        return SafeDeployment.allowed(level, candidate.point, target, humans, radius + 4,
                SafeDeployment.MIN_HUMAN_DISTANCE)
                && SafeDeployment.canSubmergeAt(level, player, candidate.point, horseman);
    }

    /** The {@linkplain AheadColumns columns ahead} of the quarry's cruise. */
    private void ahead(Sweep sweep, List<Candidate> list, Set<BlockPos> seen) {
        AheadColumns.each(sweep.quarry.cruise(), (angle, radius) -> {
            int before = list.size();
            water(sweep, list, seen, angle, radius, SafeDeployment.AHEAD_RADIUS);
            if (list.size() > before) list.getLast().ahead = true;
        });
    }

    /** The shallowest spot in this column where a whole body (on its mount), and two more blocks above it, sit in water. */
    private void water(Sweep sweep, List<Candidate> list, Set<BlockPos> seen, double angle, double radius) {
        water(sweep, list, seen, angle, radius, SafeDeployment.SEA_RADIUS);
    }

    private void water(Sweep sweep, List<Candidate> list, Set<BlockPos> seen, double angle, double radius, int limit) {
        var quarry = sweep.quarry;
        int x = Mth.floor(quarry.position().x + Math.cos(angle) * radius);
        int z = Mth.floor(quarry.position().z + Math.sin(angle) * radius);
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return;
        int qy = Mth.floor(quarry.position().y);
        // Blocks the body takes: two for a player standing, three for a rider on a nautilus. The rider the column makes
        // is asked once, at the quarry's depth: out at sea it hangs on the quarry, not the spot, and the spot found is
        // judged again with its own (Sweep#submerges).
        var rider = sweep.horseman(Vec3.atBottomCenterOf(new BlockPos(x, qy, z)));
        int body = rider == null ? 2 : Mth.ceil(SafeDeployment.mounted(player, rider, Vec3.ZERO).maxY);
        var cursor = new BlockPos.MutableBlockPos();
        for (int y = Math.min(qy, level.getMaxY() - SafeDeployment.SEA_COVER - body - 1); y >= Math.max(qy - 24, level.getMinY() + 1); y--) {
            boolean covered = true;
            for (int dy = 0; dy < body + SafeDeployment.SEA_COVER && covered; dy++) {
                cursor.set(x, y + dy, z);
                covered = level.getFluidState(cursor).is(FluidTags.WATER) && (dy >= body || sweep.empty(cursor));
            }
            if (covered) { sweep.offer(list, seen, Vec3.atBottomCenterOf(new BlockPos(x, y, z)), false, limit); return; }
        }
    }

    private void judge(Sweep sweep, Candidate candidate) {
        // Open water between them: a drowned swims straight, so the line of sight stands in for a path.
        var eye = candidate.point.add(0, player.getEyeHeight(), 0);
        if (!sweep.submerges(candidate.point)) return;
        sweep.judged();
        if (!sweep.clear(eye, sweep.quarry.eye())) return;
        candidate.landing = SafeDeployment.Landing.SEA;
        candidate.score = WalkLanding.ambush(sweep, candidate, eye.distanceTo(sweep.quarry.eye()));
        // Straight down the course first.
        if (candidate.ahead) candidate.score += AheadColumns.bonus(sweep.quarry.position(), candidate.point, sweep.quarry.cruise());
        if (best == null || candidate.score > best.score) best = candidate;
    }
}
