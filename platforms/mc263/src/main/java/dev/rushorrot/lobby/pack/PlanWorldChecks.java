package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.PlaqueLayout;
import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.world.PlaqueRoom;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.world.SeatEntities;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The acceptance rules that need the world (design 9): bound blocks have the right type, points can be stood on, and
 * the stands that carry a plaque have the room for it overhead.
 * {@link MarkerScan} applies them while resolving markers; installing applies them to a pack's recorded plan after
 * placing it, since the markers are gone by then. Chunks must be loaded.
 */
public final class PlanWorldChecks {
    private PlanWorldChecks() {}

    /** Every block, sign, bed and standing rule of {@code plan} against {@code level}. */
    public static List<Problem> check(ServerLevel level, LobbyPlan plan) {
        var problems = new ArrayList<Problem>();
        for (var trigger : plan.triggers()) {
            if (trigger.block() == null) continue; // Entity triggers are found by tag at runtime.
            var f = trigger.function();
            var state = level.getBlockState(pos(trigger.block()));
            var id = MarkerScan.blockId(state);
            if (!id.equals(trigger.blockId())) {
                problems.add(Problem.error(ProblemKind.BLOCK, f, trigger.block(), "【" + f.displayName() + "】绑定的方块应当是 "
                        + trigger.blockId() + "，这里是 " + id));
                continue;
            }
            requirement(f, trigger.block(), state).ifPresent(problems::add);
        }
        for (var light : plan.altarLights()) requirement(LobbyFunction.ALTAR_LIGHT, light, level.getBlockState(pos(light))).ifPresent(problems::add);
        for (var text : plan.texts()) {
            if (text.sign() != null) sign(text.function(), text.sign(), level.getBlockState(pos(text.sign()))).ifPresent(problems::add);
        }
        plan.seats().forEach((f, seats) -> {
            for (var seat : seats) if (seat instanceof Seat.Bed bed) {
                var state = level.getBlockState(pos(bed.head()));
                if (!dev.rushorrot.protection.LobbyInteractive.bed(state) || !dev.rushorrot.protection.LobbyInteractive.bedHead(state, pos(bed.head())).equals(pos(bed.head())))
                    problems.add(Problem.error(ProblemKind.BLOCK, f, bed.head(), "【" + f.displayName() + "】的席位应当是一张床的床头，这里是 " + MarkerScan.blockId(state)));
            }
        });
        plan.points().forEach((f, points) -> {
            for (var p : points) standing(level, f, p, Severity.ERROR).ifPresent(problems::add);
        });
        for (var model : plan.models()) standing(level, model.function(), model.point(), Severity.WARNING).ifPresent(problems::add);
        for (var f : BoothSpacing.FUNCTIONS) cramped(level, f, plan.points(f)).ifPresent(problems::add);
        return List.copyOf(problems);
    }

    /**
     * {@link #reconcile}: the plan without bindings whose entity is missing, and a warning for each of those and for each
     * entity whose function tag the plan does not record.
     */
    public record Reconciled(LobbyPlan plan, List<Problem> warnings) {
        public Reconciled { warnings = List.copyOf(warnings); }
    }

    /**
     * Makes the plan the one word on what the placed entities do (issue 167), both ways. Entity triggers, text displays
     * and seat entities are recorded in the plan but found by tag at runtime:
     * <ol>
     * <li>plan to world: each binding keeps only if its entity is really there, at its recorded position, its tags
     * binding it to that function ({@link MarkerTags#trigger}), of a type the sanitizer keeps. One entity stands for one
     * binding at most: of two records at one spot, the second takes the second entity there, or with none left counts as
     * gone. The rest (bound to an entity installing removed, or a pack that does not match its tiles) are dropped, so
     * counting afterwards sees a missing function and gives it a stand-in.</li>
     * <li>world to plan: every other entity the install put into the dimension, riders included, loses all its
     * {@code ror.*} tags and stays as decoration, so nothing the plan does not name is clicked, written into or sat
     * on as a function in the live camp.</li>
     * </ol>
     * {@code placed} is what {@link PackPlacer#place} returned. It, not a box query, is what gets stripped: an entity
     * stands at its own {@code pos}, which may lie past the bounds (and past the chunks the install loaded) while the
     * cell it was cut by is inside. The dimension is the install's own, so its loaded entities are added for good measure.
     * <p>
     * The pairing runs at {@link SeatEntities#PLACED}, where a pack's own entity stands exactly on its anchor; an extra
     * entity can only outbid it from the same spot. Stripping after it leaves the live camp's looser pairing
     * ({@link SeatEntities#LIVE}) nothing but the plan's own entities to choose from: an unrecorded cushion beside a
     * recorded one can no longer take its seat once the boat has drifted.
     */
    public static Reconciled reconcile(ServerLevel level, LobbyPlan plan, Collection<Entity> placed) {
        var warnings = new ArrayList<Problem>();
        var planned = Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());
        boolean dropped = false;
        var triggers = new ArrayList<Trigger>();
        for (var t : plan.triggers()) {
            var entity = t.block() == null ? bound(level, t.function(), t.anchor(), Binding.CLICK, planned) : Optional.<Entity>empty();
            if (t.block() == null && entity.isEmpty()) { warnings.add(gone(t.function(), t.anchor())); dropped = true; }
            else { entity.ifPresent(planned::add); triggers.add(t); }
        }
        var texts = new ArrayList<TextSlot>();
        for (var t : plan.texts()) {
            var entity = t.sign() == null ? bound(level, t.function(), t.anchor(), Binding.TEXT, planned) : Optional.<Entity>empty();
            if (t.sign() == null && entity.isEmpty()) { warnings.add(gone(t.function(), t.anchor())); dropped = true; }
            else { entity.ifPresent(planned::add); texts.add(t); }
        }
        // SeatEntities pairs seats by its own one-to-one rule, the one the live camp uses too.
        var seats = new EnumMap<LobbyFunction, List<Seat>>(LobbyFunction.class);
        for (var e : plan.seats().entrySet()) {
            var f = e.getKey();
            var list = e.getValue();
            var kept = new ArrayList<Seat>();
            for (var seat : list) {
                var entity = seat instanceof Seat.Ride ride ? SeatEntities.entity(level, f, ride, list, SeatEntities.PLACED) : Optional.<Entity>empty();
                if (seat instanceof Seat.Ride ride && entity.isEmpty()) { warnings.add(gone(f, ride.anchor())); dropped = true; }
                else { entity.ifPresent(planned::add); kept.add(seat); }
            }
            seats.put(f, kept);
        }
        var seen = Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());
        var candidates = new ArrayList<Entity>();
        for (var entity : placed) for (var e : entity.getSelfAndPassengers().toList()) if (seen.add(e)) candidates.add(e);
        for (var e : level.getAllEntities()) if (seen.add(e)) candidates.add(e);
        for (var entity : candidates)
            if (!planned.contains(entity) && entity.entityTags().stream().anyMatch(MarkerTags::ours)) strip(entity).ifPresent(warnings::add);
        if (!dropped) return new Reconciled(plan, warnings);
        return new Reconciled(new LobbyPlan(plan.bounds(), triggers, plan.models(), plan.points(), plan.zones(), plan.altarLights(), texts, seats, plan.archiveRanks(),
                plan.standStyles(), plan.figures()), warnings);
    }
    /**
     * The nearest entity at {@code at} bound to {@code f} as {@code binding}, as {@link EntityBindings#bound} reads it, that
     * no earlier record took ({@code taken}). None when {@code f} cannot be bound so at all: a pack's plan may name a
     * block-only function (a vault) in a trigger without a block, which then counts as gone like any other.
     */
    private static Optional<Entity> bound(ServerLevel level, LobbyFunction f, Point at, Binding binding, Set<Entity> taken) {
        if (!f.bindings().contains(binding)) return Optional.empty();
        var box = new AABB(at.x(), at.y(), at.z(), at.x(), at.y(), at.z()).inflate(ANCHOR_TOLERANCE);
        return level.getEntities((Entity) null, box, e -> !taken.contains(e) && distanceSqr(e, at) <= ANCHOR_TOLERANCE * ANCHOR_TOLERANCE
                        && EntityBindings.bound(e).filter(spec -> spec.function() == f && spec.binding() == binding).isPresent()).stream()
                .min(Comparator.<Entity>comparingDouble(e -> distanceSqr(e, at)).thenComparingInt(Entity::getId));
    }
    private static double distanceSqr(Entity e, Point at) { return e.position().distanceToSqr(at.x(), at.y(), at.z()); }
    /** Placing keeps an entity's exact position; this only absorbs float rounding. Seats: {@link SeatEntities#PLACED}. */
    private static final double ANCHOR_TOLERANCE = SeatEntities.PLACED;
    private static Problem gone(LobbyFunction f, Point at) {
        var c = at.cell();
        return Problem.warning(ProblemKind.MARKER, f, c, "【" + f.displayName() + "】绑定的实体（" + c.x() + " " + c.y() + " " + c.z()
                + "）安装后不在了，已不计入；不在实体白名单里的实体安装时会被移除");
    }
    /**
     * Takes every {@code ror.*} tag off {@code entity}; a warning when one of them named a function, which a
     * builder meant it to have.
     */
    private static Optional<Problem> strip(Entity entity) {
        var ours = entity.entityTags().stream().filter(MarkerTags::ours).sorted().toList();
        ours.forEach(entity::removeTag);
        var functions = ours.stream().filter(t -> t.startsWith(MarkerTags.FUNCTION)).map(t -> t.substring(MarkerTags.FUNCTION.length())).toList();
        if (functions.isEmpty()) return Optional.empty();
        var known = functions.stream().map(LobbyFunction::byId).flatMap(Optional::stream).toList();
        var names = String.join("、", functions.stream().map(id -> LobbyFunction.byId(id).map(f -> "【" + f.displayName() + "】").orElse(MarkerTags.FUNCTION + id)).toList());
        var c = new Cell(entity.getBlockX(), entity.getBlockY(), entity.getBlockZ());
        return Optional.of(Problem.warning(ProblemKind.MARKER, known.size() == 1 ? known.getFirst() : null, c, "绑定为" + names + "的实体（"
                + c.x() + " " + c.y() + " " + c.z() + "）不在大厅包记录的功能里，已去掉它的功能标签，只作装饰保留"));
    }

    /** A function with a block requirement (vaults, the altar light) bound to the wrong block or block state. */
    static Optional<Problem> requirement(LobbyFunction f, Cell cell, BlockState state) {
        var requirement = f.block().orElse(null);
        if (requirement == null) return Optional.empty();
        var id = MarkerScan.blockId(state);
        if (requirement.matches(id, MarkerScan.properties(state))) return Optional.empty();
        return Optional.of(Problem.error(ProblemKind.BLOCK, f, cell, "【" + f.displayName() + "】要绑定在 " + describe(requirement)
                + " 上，这里是 " + id));
    }

    /** Text functions write into signs; any sign kind will do. */
    static Optional<Problem> sign(LobbyFunction f, Cell cell, BlockState state) {
        if (state.getBlock() instanceof SignBlock) return Optional.empty();
        return Optional.of(Problem.error(ProblemKind.BLOCK, f, cell, "【" + f.displayName() + "】要绑定在告示牌上，这里是 " + MarkerScan.blockId(state)));
    }

    /** Solid ground under the feet and two free blocks for the body. */
    static Optional<Problem> standing(ServerLevel level, LobbyFunction f, Point at, Severity severity) {
        if (RoundWorldBundle.safeStanding(level, at)) return Optional.empty();
        var c = at.cell();
        // Between blocks, every block the body overlaps counts: each needs its floor and its two free blocks.
        var message = "【" + f.displayName() + "】（" + c.x() + " " + c.y() + " " + c.z() + "）站不住人："
                + (at.footprint().size() > 1 ? "它站在几格中间，每一格脚下都要有实心方块、上面两格都要空着"
                        : "脚下要有实心方块，身体所在的两格要空着");
        return Optional.of(severity == Severity.ERROR ? Problem.error(ProblemKind.STANDING, f, c, message)
                : Problem.warning(ProblemKind.STANDING, f, c, message));
    }

    /**
     * Stands of {@code f} with a block so low over the figure's head that its plaque gives up room or moves to its
     * feet ({@link PlaqueLayout#place}): publishable, with one warning a function, placed at the lowest.
     */
    static Optional<Problem> cramped(ServerLevel level, LobbyFunction f, List<Point> stands) {
        Point lowest = null;
        double least = Double.POSITIVE_INFINITY;
        int count = 0;
        for (var stand : stands) {
            double room = PlaqueRoom.over(level, stand);
            // A hair under, as PlaqueLayout#place takes a ceiling exactly a line away.
            if (room >= PlaqueLayout.ROOMY - 1e-6) continue;
            count++;
            if (room < least) { lowest = stand; least = room; }
        }
        if (lowest == null) return Optional.empty();
        var c = lowest.cell();
        return Optional.of(Problem.warning(ProblemKind.LOW_CEILING, f, c, "【" + f.displayName() + "】有 " + count
                + " 个头顶不到 3 格高（最矮的在（" + c.x() + " " + c.y() + " " + c.z()
                + "）），铭牌在头顶放不下，会压低或挪到脚前；想让它留在头顶，就把上方空出 3 格"));
    }

    static String describe(BlockRequirement r) {
        if (r.properties().isEmpty()) return r.id();
        var joiner = new StringJoiner(",", r.id() + "[", "]");
        new TreeMap<>(r.properties()).forEach((k, v) -> joiner.add(k + "=" + v));
        return joiner.toString();
    }

    private static BlockPos pos(Cell c) { return new BlockPos(c.x(), c.y(), c.z()); }
}
