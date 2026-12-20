package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;

/**
 * World → {@link LobbyPlan}: reads marker armor stands and entity triggers inside an area, resolves them by the
 * position rules of design 4.2 and 5, applies the acceptance rules that need the world ({@link PlanWorldChecks}), finds the content's
 * tight bounds and finally runs {@link LobbyPlanValidator}. The caller must have loaded every chunk of {@code area}
 * including its entity sections ({@link ChunkWarmup}) and keep them loaded until the scan ends. The block scan is the
 * expensive part, so {@link #begin} spreads it over ticks a chunk column at a time ({@link Scan}); {@link #scan} runs
 * it all in one call.
 */
public final class MarkerScan {
    /**
     * {@code plan} is null only when nothing was found (then {@code contentBounds} is null too and a BOUNDS error is
     * reported). A non-null plan may still have errors: check {@link #hasErrors}.
     */
    public record ScanResult(LobbyPlan plan, List<Problem> problems, Box contentBounds) {
        public ScanResult { problems = List.copyOf(problems); }
        public boolean hasErrors() { return problems.stream().anyMatch(p -> p.severity() == Severity.ERROR); }
    }

    private MarkerScan() {}

    /** {@link #begin} run to the end in one call. */
    public static ScanResult scan(ServerLevel level, Box area, OptionalInt bottomY, int maxHorizontalSize) {
        var scan = begin(level, area, bottomY, maxHorizontalSize);
        while (!scan.step(Long.MAX_VALUE)) { }
        return scan.result();
    }

    /** {@code bottomY}: blocks below it do not count toward the bounds (imported saves, design 19.1). */
    public static Scan begin(ServerLevel level, Box area, OptionalInt bottomY, int maxHorizontalSize) {
        return new Scan(new Run(level, area, bottomY, false), maxHorizontalSize);
    }

    /**
     * A publish scan advanced by {@link #step}: the non-air blocks a chunk column at a time; then the floors of the box
     * markers with materials, a row of a box at a time ({@link BoxFloor.Search}), since a box may hold a million cells;
     * then in one last step the markers, triggers and entities, the floods and the acceptance checks. That step reads the
     * markers as they are then, so markers moved meanwhile are seen where they ended up: a box marker found moved,
     * changed or new has its floor searched there and then. Box floors read the blocks as they were in the steps they
     * were searched in. The flood search is capped at {@link FloodFill#LIMIT} cells, so a flood stays bounded.
     */
    public static final class Scan {
        private final Run run;
        private final int maxHorizontalSize;
        private final int minCx, minCz, columnsZ, total;
        private int scanned;
        /** The box searches still to run, once the columns are scanned; null before. */
        private ArrayDeque<Run.Pending> floors;
        private ScanResult result;

        private Scan(Run run, int maxHorizontalSize) {
            this.run = run;
            this.maxHorizontalSize = maxHorizontalSize;
            minCx = run.area.min().x() >> 4;
            minCz = run.area.min().z() >> 4;
            columnsZ = (run.area.max().z() >> 4) - minCz + 1;
            total = ((run.area.max().x() >> 4) - minCx + 1) * columnsZ;
        }

        /**
         * Scans chunk columns until {@code budgetNanos} is spent (always at least one); once all are scanned, searches
         * box floors the same way (always at least a row); once those are done, resolves the markers in the same step.
         * True once {@link #result} is ready; further calls do nothing.
         */
        public boolean step(long budgetNanos) {
            if (result != null) return true;
            long started = System.nanoTime();
            if (scanned < total) {
                do {
                    run.column(minCx + scanned / columnsZ, minCz + scanned % columnsZ);
                    scanned++;
                } while (scanned < total && System.nanoTime() - started < budgetNanos);
                return false;
            }
            if (floors == null) floors = run.pendingFloors();
            while (!floors.isEmpty()) {
                var next = floors.peek();
                if (next.search().advance()) {
                    run.resolved(floors.poll());
                    continue;
                }
                if (System.nanoTime() - started >= budgetNanos) return false;
            }
            result = run.finish(maxHorizontalSize);
            return true;
        }

        /** Chunk columns scanned so far, out of {@link #total}. */
        public int scanned() { return scanned; }
        public int total() { return total; }

        public ScanResult result() {
            if (result == null) throw new IllegalStateException("scan not finished");
            return result;
        }
    }

    /**
     * The workshop's light check (design 9, last paragraph): only the markers and triggers whose chunks are loaded right
     * now, no block scan, and nothing is loaded on its behalf (a flood stops at unloaded chunks). Without the blocks
     * the content bounds are unknown, so bounds problems are left to the publish scan. The plan is never null.
     */
    public static ScanResult preview(ServerLevel level, Box area, int maxHorizontalSize) {
        return preview(level, area, maxHorizontalSize, null, 0);
    }

    /** {@link #preview}, taking floors from {@code floors} (null: none) as of {@code tick} and leaving the ones it resolves there. */
    public static ScanResult preview(ServerLevel level, Box area, int maxHorizontalSize, FloorCache floors, long tick) {
        return new Run(level, area, OptionalInt.empty(), true, floors, tick).finish(maxHorizontalSize);
    }

    /**
     * The floor of a flood marker or a box marker with materials at {@code marker}, as the light check sees it: loaded
     * chunks inside {@code area} only.
     */
    public static FloodFill.Result previewFloor(ServerLevel level, Box area, Cell marker, MarkerSpec spec) {
        return new Run(level, area, OptionalInt.empty(), true).floor(spec, marker).result();
    }

    /** {@link #previewFloor} of marker {@code id}, shared with the light check through {@code floors} as of {@code tick}. */
    public static FloorCache.Floor previewFloor(ServerLevel level, Box area, UUID id, Cell marker, MarkerSpec spec, FloorCache floors, long tick) {
        var run = new Run(level, area, OptionalInt.empty(), true);
        return floors.get(id, marker, spec, area, tick, () -> run.floor(spec, marker));
    }

    /** The registry id, such as {@code minecraft:stone}. */
    public static String blockId(BlockState state) { return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(); }

    public static Map<String, String> properties(BlockState state) {
        var out = new LinkedHashMap<String, String>();
        for (var property : state.getProperties()) out.put(property.getName(), valueName(state, property));
        return out;
    }
    private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    private static final Comparator<Entity> ORDER = Comparator.<Entity>comparingDouble(Entity::getY)
            .thenComparingDouble(Entity::getZ).thenComparingDouble(Entity::getX).thenComparing(Entity::getUUID);

    private static final class Run {
        final ServerLevel level;
        final Box area;
        final OptionalInt bottomY;
        final boolean preview;
        final List<Problem> problems = new ArrayList<>();
        final List<Trigger> triggers = new ArrayList<>();
        final List<Model> models = new ArrayList<>();
        final Map<LobbyFunction, List<Point>> points = new EnumMap<>(LobbyFunction.class);
        final Map<LobbyFunction, List<Zone>> zones = new EnumMap<>(LobbyFunction.class);
        final List<Cell> altarLights = new ArrayList<>();
        final List<TextSlot> texts = new ArrayList<>();
        final Map<LobbyFunction, List<Seat>> seats = new EnumMap<>(LobbyFunction.class);
        final Map<Point, Integer> archiveRanks = new HashMap<>();
        /** The person stands' settings from their markers ({@link StandData}): non-default styles, and who each figure shows. */
        final Map<Point, StandStyle> standStyles = new HashMap<>();
        final List<Figure> figures = new ArrayList<>();
        /** The person stands whose marker's settings were read, by function and point ({@link #stand}). */
        final Set<Map.Entry<LobbyFunction, Point>> stands = new HashSet<>();
        /** Which function each bed seat went to, by head: a bed is one seat, whichever half its marker names. */
        final Map<Cell, LobbyFunction> beds = new HashMap<>();
        Box bounds;
        /**
         * Floors already resolved, by marker: the light check's shared ones, or a publish scan's own, searched in the
         * steps before its last ({@link Scan}); null: resolve every floor where it is met.
         */
        final FloorCache floors;
        final long tick;
        /** The entity {@link #finish} is resolving, whose UUID keys its floor. */
        Entity current;

        /** A box floor a publish scan searches over several steps. */
        record Pending(UUID id, Cell marker, MarkerSpec spec, MaterialCubes cubes, BoxFloor.Search search) {}

        Run(ServerLevel level, Box area, OptionalInt bottomY, boolean preview) {
            this(level, area, bottomY, preview, preview ? null : new FloorCache(1), 0);
        }
        Run(ServerLevel level, Box area, OptionalInt bottomY, boolean preview, FloorCache floors, long tick) {
            this.level = level; this.area = area; this.bottomY = bottomY; this.preview = preview; this.floors = floors; this.tick = tick;
        }

        /**
         * A publish scan's box floors, to be searched before {@link #finish}: one per marker of a box zone with materials
         * standing now.
         */
        ArrayDeque<Pending> pendingFloors() {
            var out = new ArrayDeque<Pending>();
            for (var entity : entities()) {
                if (!entity.entityTags().contains(MarkerTags.MARKER)) continue;
                if (!(MarkerTags.parseMarker(entity.entityTags()) instanceof MarkerTags.Ok ok)) continue;
                var spec = ok.spec();
                if (spec.binding() != Binding.ZONE || spec.shape() != ZoneShape.BOX || spec.materials().isEmpty()) continue;
                var marker = point(entity).cell();
                var box = Zone.box(marker, spec.boxX(), spec.boxY(), spec.boxZ()).box();
                var cubes = cubes(spec, box);
                out.add(new Pending(entity.getUUID(), marker, spec, cubes, new BoxFloor.Search(box, area, cubes, FloodFill.LIMIT)));
            }
            return out;
        }
        /** Keeps a finished {@link Pending} search for {@link #zone}. */
        void resolved(Pending done) {
            var cubes = done.cubes();
            floors.put(done.id(), done.marker(), done.spec(), area, tick, new FloorCache.Floor(done.search().result(), cubes != null && cubes.partial()));
        }

        /** Everything after the block scan: the preview's whole run, a publish scan's last step. */
        ScanResult finish(int maxHorizontalSize) {
            for (var entity : entities()) {
                current = entity;
                entity(entity);
            }
            current = null;
            for (var f : BoothSpacing.FUNCTIONS) PlanWorldChecks.cramped(level, f, points.getOrDefault(f, List.of())).ifPresent(problems::add);
            // zone() reports empty floors where their markers stand; the validator need not repeat them unplaced.
            if (preview) {
                var plan = new LobbyPlan(bounds == null ? new Box(area.min(), area.min()) : bounds, triggers, models, points, zones, altarLights, texts, seats, archiveRanks, standStyles, figures);
                problems.addAll(LobbyPlanValidator.validate(plan, Integer.MAX_VALUE, true));
                problems.removeIf(p -> p.kind() == ProblemKind.BOUNDS);
                return new ScanResult(plan, problems, null);
            }
            if (bounds == null) {
                problems.add(Problem.error(ProblemKind.BOUNDS, null, null, "范围内什么都没有：没有方块，也没有标记"));
                return new ScanResult(null, problems, null);
            }
            var plan = new LobbyPlan(bounds, triggers, models, points, zones, altarLights, texts, seats, archiveRanks, standStyles, figures);
            problems.addAll(LobbyPlanValidator.validate(plan, maxHorizontalSize, true));
            return new ScanResult(plan, problems, bounds);
        }

        /**
         * The non-air blocks of one chunk column, a section at a time; all-air sections are skipped without reading a
         * block. Only their extent matters, so it is folded into the bounds once per column.
         */
        void column(int cx, int cz) {
            int minY = Math.max(area.min().y(), bottomY.orElse(Integer.MIN_VALUE));
            int maxY = area.max().y();
            if (minY > maxY) return;
            var chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) throw new IllegalStateException("区块未加载：" + cx + " " + cz);
            int x0 = Math.max(area.min().x(), cx << 4), x1 = Math.min(area.max().x(), (cx << 4) + 15);
            int z0 = Math.max(area.min().z(), cz << 4), z1 = Math.min(area.max().z(), (cz << 4) + 15);
            int fromSection = Math.max(level.getMinSectionY(), minY >> 4), toSection = Math.min(level.getMaxSectionY(), maxY >> 4);
            int loX = Integer.MAX_VALUE, loY = Integer.MAX_VALUE, loZ = Integer.MAX_VALUE;
            int hiX = Integer.MIN_VALUE, hiY = Integer.MIN_VALUE, hiZ = Integer.MIN_VALUE;
            for (int sy = fromSection; sy <= toSection; sy++) {
                var section = chunk.getSection(level.getSectionIndexFromSectionY(sy));
                if (section.hasOnlyAir()) continue;
                int y0 = Math.max(minY, sy << 4), y1 = Math.min(maxY, (sy << 4) + 15);
                for (int y = y0; y <= y1; y++)
                    for (int z = z0; z <= z1; z++)
                        for (int x = x0; x <= x1; x++)
                            if (!section.getBlockState(x & 15, y & 15, z & 15).isAir()) {
                                loX = Math.min(loX, x); hiX = Math.max(hiX, x);
                                loY = Math.min(loY, y); hiY = Math.max(hiY, y);
                                loZ = Math.min(loZ, z); hiZ = Math.max(hiZ, z);
                            }
            }
            if (loX != Integer.MAX_VALUE) include(new Box(new Cell(loX, loY, loZ), new Cell(hiX, hiY, hiZ)));
        }

        /** Non-player entities whose position is inside the area, in a stable order for stable problem lists. */
        List<Entity> entities() {
            var box = new AABB(area.min().x(), area.min().y(), area.min().z(), area.max().x() + 1, area.max().y() + 1, area.max().z() + 1);
            return level.getEntitiesOfClass(Entity.class, box, e -> !(e instanceof Player) && area.contains(e.getX(), e.getY(), e.getZ()))
                    .stream().sorted(ORDER).toList();
        }

        void entity(Entity entity) {
            var tags = entity.entityTags();
            var at = point(entity);
            if (tags.contains(MarkerTags.MARKER)) {
                include(at.cell());
                switch (MarkerTags.parseMarker(tags)) {
                    case MarkerTags.Failed failed -> markerError(null, at.cell(), failed.errors());
                    case MarkerTags.Ok ok -> marker(ok.spec(), at, entity);
                }
                return;
            }
            var parsed = EntityBindings.parse(entity);
            if (parsed.isEmpty()) {
                // What installing keeps belongs to the content even when it floats away from any block.
                if (TileSanitizer.packable(entity.getType())) include(at.cell());
                return;
            }
            include(at.cell());
            switch (parsed.get()) {
                case MarkerTags.Failed failed -> markerError(null, at.cell(), failed.errors());
                case MarkerTags.Ok ok -> {
                    var function = ok.spec().function();
                    var binding = ok.spec().binding();
                    // The wand binds no such entity, but tags from an older draft or a command still get here.
                    // Installing drops the entity, and the binding with it; say so now.
                    if (!EntityBindings.bindable(entity))
                        markerError(function, at.cell(), List.of("【" + function.displayName() + "】绑在了 "
                                + BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()) + " 上，"
                                + (EntityBindings.mob(entity) ? "生物会走动，不能绑定功能" : "安装时会被移除") + "；请改绑到盔甲架、展示实体或点击范围上"));
                    else if (!EntityBindings.takes(entity, binding))
                        markerError(function, at.cell(), List.of("【" + function.displayName() + "】是文字功能，只能绑定在告示牌或 text_display 实体上"));
                    else switch (binding) {
                        case SEAT -> seats.computeIfAbsent(function, k -> new ArrayList<>())
                                .add(new Seat.Ride(at, dev.rushorrot.protection.LobbyInteractive.seatCapacity(entity)));
                        case CLICK -> triggers.add(new Trigger(function, null, null, at));
                        default -> texts.add(new TextSlot(function, null, at));
                    }
                }
            }
        }

        void marker(MarkerSpec spec, Point at, Entity entity) {
            var f = spec.function();
            switch (spec.binding()) {
                case POINT -> {
                    PlanWorldChecks.standing(level, f, at, Severity.ERROR).ifPresent(problems::add);
                    points.computeIfAbsent(f, k -> new ArrayList<>()).add(at);
                    if (spec.rank() != 0) archiveRanks.put(at, spec.rank());
                    if (CreditStands.STYLED_FUNCTIONS.contains(f)) stand(f, at, StandData.of(entity));
                }
                case MODEL -> {
                    // Models are packet entities and show even when blocked, so a bad spot only looks wrong.
                    PlanWorldChecks.standing(level, f, at, Severity.WARNING).ifPresent(problems::add);
                    models.add(new Model(f, at));
                }
                case CLICK, BLOCK, TEXT, SEAT -> boundBlock(spec, at);
                case ZONE -> zone(spec, at);
            }
        }

        /**
         * A person stand's settings from its marker. The plan keeps one style and one figure per point, so of two markers
         * of one function on exactly the same point only the first's settings count, style and figure alike; the second's
         * are ignored whole rather than mixed in. The point itself is still listed twice, as for any other function.
         */
        void stand(LobbyFunction f, Point at, StandData data) {
            if (!stands.add(Map.entry(f, at))) return;
            if (!data.style().isDefault()) standStyles.putIfAbsent(at, data.style());
            if (f == LobbyFunction.FIGURE_SLOT && data.givesSomebody()) figures.add(data.figure(at));
        }

        void boundBlock(MarkerSpec spec, Point at) {
            var f = spec.function();
            var cell = at.cell();
            if (level.getBlockState(pos(cell)).isAir()) cell = cell.offset(0, -1, 0);
            var state = level.getBlockState(pos(cell));
            if (state.isAir() || !area.contains(cell)) {
                problems.add(Problem.error(ProblemKind.BLOCK, f, at.cell(), "【" + f.displayName() + "】标记所在的格子和下面一格都是空气，没有可绑定的方块"));
                return;
            }
            var id = blockId(state);
            var anchor = new Point(cell.x() + .5, cell.y() + 1, cell.z() + .5, at.yaw());
            switch (spec.binding()) {
                case CLICK -> triggers.add(new Trigger(f, cell, id, anchor));
                case BLOCK -> {
                    var wrong = PlanWorldChecks.requirement(f, cell, state);
                    if (wrong.isPresent()) {
                        problems.add(wrong.get());
                        return;
                    }
                    if (f == LobbyFunction.ALTAR_LIGHT) altarLights.add(cell);
                    else triggers.add(new Trigger(f, cell, id, anchor));
                }
                case TEXT -> {
                    var wrong = PlanWorldChecks.sign(f, cell, state);
                    if (wrong.isPresent()) {
                        problems.add(wrong.get());
                        return;
                    }
                    texts.add(new TextSlot(f, cell, anchor));
                }
                case SEAT -> bed(f, cell, state, at);
                default -> throw new IllegalStateException(spec.binding().name());
            }
        }

        /**
         * A seat marker binds a bed (seat entities carry their function tag instead): one seat per bed, by its head,
         * whichever half the marker names. The same bed marked again for the same function counts once; for another
         * function it is an error, since one sleeper cannot be at two places.
         */
        void bed(LobbyFunction f, Cell cell, BlockState state, Point at) {
            if (!dev.rushorrot.protection.LobbyInteractive.bed(state)) {
                problems.add(Problem.error(ProblemKind.BLOCK, f, cell, "【" + f.displayName() + "】的席位标记要放在床上，这里是 " + blockId(state)
                        + "；坐垫、船和矿车请用绑定杖直接点它们"));
                return;
            }
            var pos = dev.rushorrot.protection.LobbyInteractive.bedHead(state, pos(cell));
            var head = new Cell(pos.getX(), pos.getY(), pos.getZ());
            var before = beds.putIfAbsent(head, f);
            if (before == f) return;
            if (before != null) {
                problems.add(Problem.error(ProblemKind.MARKER, f, at.cell(), "这张床（" + head.x() + " " + head.y() + " " + head.z() + "）同时绑成了【"
                        + before.displayName() + "】和【" + f.displayName() + "】的席位，只能留一个"));
                return;
            }
            include(head);
            seats.computeIfAbsent(f, k -> new ArrayList<>()).add(new Seat.Bed(head));
        }

        void zone(MarkerSpec spec, Point at) {
            var f = spec.function();
            var cell = at.cell();
            if (spec.shape() == ZoneShape.BOX && spec.materials().isEmpty()) {
                var box = Zone.box(cell, spec.boxX(), spec.boxY(), spec.boxZ());
                // The box reaches into open air above its floor; that air belongs to the lobby too. Parts outside
                // the area stay outside the bounds, so the validator reports them.
                var inside = clip(box.box());
                if (inside != null) include(inside);
                zones.computeIfAbsent(f, k -> new ArrayList<>()).add(box);
                return;
            }
            var floor = current == null || floors == null ? floor(spec, cell)
                    : floors.get(current.getUUID(), cell, spec, area, tick, () -> floor(spec, cell));
            var result = floor.result();
            var flood = spec.shape() == ZoneShape.FLOOD;
            var where = "（" + cell.x() + " " + cell.y() + " " + cell.z() + "）";
            if (result.overflow()) {
                var what = flood ? "连片区域超过 " : "方框区域里所选材质的方块超过 ";
                problems.add(Problem.error(ProblemKind.ZONE, f, cell, "【" + f.displayName() + "】" + what + FloodFill.LIMIT
                        + " 格，可能连到了大片同材质的地面；换一种地板材质" + (flood ? "或改用方框区域" : "或缩小方框")));
            } else if (result.cells().isEmpty() && !floor.partial()) {
                // A light check that could not read all of a box says nothing: the floor may be in the part not loaded.
                problems.add(Problem.error(ProblemKind.ZONE, f, cell, flood
                        ? "【" + f.displayName() + "】的连片区域是空的" + where + "：标记脚下没有地板方块"
                        : "【" + f.displayName() + "】的方框区域是空的" + where + "：方框里和它底面下一层都没有所选材质（"
                                + String.join("、", new TreeSet<>(spec.materials())) + "）的方块"));
            }
            zones.computeIfAbsent(f, k -> new ArrayList<>()).add(new Zone.Floor(result.cells()));
        }

        /** A flood's floor, or the material blocks of a box with materials (the box marker's own cell is the bottom-face centre). */
        FloorCache.Floor floor(MarkerSpec spec, Cell marker) {
            return switch (spec.shape()) {
                case FLOOD -> new FloorCache.Floor(FloodFill.fill(this::lookup, marker.offset(0, -1, 0), spec.materials(), FloodFill.LIMIT), false);
                case BOX -> {
                    var box = Zone.box(marker, spec.boxX(), spec.boxY(), spec.boxZ()).box();
                    var cubes = cubes(spec, box);
                    yield new FloorCache.Floor(BoxFloor.select(box, area, cubes, FloodFill.LIMIT), cubes != null && cubes.partial());
                }
            };
        }

        /**
         * The world as a box with materials reads it, inside the area and, for the light check, its loaded chunks only;
         * null when the box lies outside the area. Blocks, not ids: a box may hold a million cells.
         */
        MaterialCubes cubes(MarkerSpec spec, Box box) {
            var searched = BoxFloor.searched(box, area);
            if (searched == null) return null;
            var blocks = new HashSet<net.minecraft.world.level.block.Block>();
            for (var id : spec.materials())
                BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.parse(id)).ifPresent(blocks::add);
            return new MaterialCubes(new MaterialCubes.Columns() {
                @Override public net.minecraft.world.level.chunk.LevelChunkSection[] sections(int cx, int cz) {
                    // A publish scan has every chunk of the area loaded (see the class comment).
                    var chunk = preview ? level.getChunkSource().getChunkNow(cx, cz) : level.getChunk(cx, cz);
                    return chunk == null ? null : chunk.getSections();
                }
                @Override public int minSectionY() { return level.getMinSectionY(); }
            }, searched, blocks);
        }

        /** Air outside the area, so a flood never leaves what the caller loaded. */
        String lookup(int x, int y, int z) {
            if (!loaded(x, y, z)) return BlockLookup.AIR;
            return blockId(level.getBlockState(new BlockPos(x, y, z)));
        }
        /** Inside the area and, for the light check, in a loaded chunk; anything else reads as air. */
        boolean loaded(int x, int y, int z) {
            if (x < area.min().x() || x > area.max().x() || y < area.min().y() || y > area.max().y() || z < area.min().z() || z > area.max().z()) return false;
            return !preview || level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
        }

        void markerError(LobbyFunction f, Cell where, List<String> errors) {
            problems.add(Problem.error(ProblemKind.MARKER, f, where, "标记有误（" + where.x() + " " + where.y() + " " + where.z() + "）："
                    + String.join("；", errors)));
        }

        void include(Cell c) { bounds = bounds == null ? new Box(c, c) : bounds.union(c); }
        void include(Box b) { bounds = bounds == null ? b : bounds.union(b); }

        Box clip(Box b) {
            var min = new Cell(Math.max(b.min().x(), area.min().x()), Math.max(b.min().y(), area.min().y()), Math.max(b.min().z(), area.min().z()));
            var max = new Cell(Math.min(b.max().x(), area.max().x()), Math.min(b.max().y(), area.max().y()), Math.min(b.max().z(), area.max().z()));
            return min.x() > max.x() || min.y() > max.y() || min.z() > max.z() ? null : new Box(min, max);
        }

        static Point point(Entity e) { return new Point(e.getX(), e.getY(), e.getZ(), e.getYRot()); }
        static BlockPos pos(Cell c) { return new BlockPos(c.x(), c.y(), c.z()); }
    }
}
