package dev.rushorrot.core.lobby.plan;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;
import static dev.rushorrot.core.lobby.plan.ProblemKind.*;

import java.util.*;

/**
 * The acceptance rules that need no world: counts, zone geometry and bounds. Block, standing and marker
 * checks need the world and live in the platform.
 */
public final class LobbyPlanValidator {
    /** Below this many display slots a full round's targets no longer fit on one page. */
    public static final int COMFORTABLE_DISPLAY_SLOTS = 6;
    /** An assembly of seats alone that holds fewer players than this gets a reminder; this many is plenty. */
    public static final int COMFORTABLE_ASSEMBLY_SEATS = 8;
    private static final List<LobbyFunction> LANDINGS = List.of(LANDING_CENTRAL, LANDING_MONSTER, LANDING_ALTAR, DISPLAY_SLOT);
    private static final List<LobbyFunction> KEEP_CLEAR = List.of(ASSEMBLY, ALTAR_PAD);

    public static List<Problem> validate(LobbyPlan plan, int maxHorizontalSize) {
        return validate(plan, maxHorizontalSize, false);
    }

    /**
     * {@code floorsReported}: the caller resolved every floor zone from the world and has already reported each empty
     * one where its marker stands, so the plan's empty floors are not reported a second time here without a place.
     * They still count toward their function, so a function bound only by an empty zone is not also reported missing.
     */
    public static List<Problem> validate(LobbyPlan plan, int maxHorizontalSize, boolean floorsReported) {
        var problems = new ArrayList<Problem>();
        counts(plan, problems);
        zones(plan, floorsReported, problems);
        courtyard(plan, problems);
        altar(plan, problems);
        lockers(plan, problems);
        traders(plan, problems);
        bounds(plan, maxHorizontalSize, problems);
        seatsOnly(plan, problems);
        seatsApart(plan, problems);
        archiveRanks(plan, problems);
        crowded(plan, problems);
        figures(plan, problems);
        int slots = plan.displayCapacity();
        if (slots > 0 && slots < COMFORTABLE_DISPLAY_SLOTS)
            problems.add(Problem.warning(CAPACITY, DISPLAY_SLOT, null,
                    "【" + DISPLAY_SLOT.displayName() + "】只有 " + slots + " 个，建议至少 " + COMFORTABLE_DISPLAY_SLOTS + " 个，人多时目标会分好几页"));
        return List.copyOf(problems);
    }

    /**
     * Design 4.6: two stands of one rank leave it unclear who stands where, so that is an error at each of them after
     * the first; a rank beyond the number of stands is never reached and only warned about.
     */
    private static void archiveRanks(LobbyPlan plan, List<Problem> problems) {
        var stands = plan.points(ARCHIVE_SLOT);
        var holders = new TreeMap<Integer, List<Point>>();
        for (var stand : stands) {
            var rank = plan.archiveRanks().get(stand);
            if (rank != null) holders.computeIfAbsent(rank, k -> new ArrayList<>()).add(stand);
        }
        var name = "【" + ARCHIVE_SLOT.displayName() + "】";
        holders.forEach((rank, list) -> {
            for (var stand : list.subList(1, list.size()))
                problems.add(Problem.error(RANK, ARCHIVE_SLOT, stand.cell(), name + "有 " + list.size() + " 个都是第 " + rank
                        + " 名，同一个名次只能给一个展位；潜行右键标记可以改名次"));
            if (rank > stands.size())
                problems.add(Problem.warning(RANK, ARCHIVE_SLOT, list.getFirst().cell(), name + "一共只有 " + stands.size()
                        + " 个，第 " + rank + " 名的展位会排到最后"));
        });
    }

    /**
     * Design 自定义假人 6.3, reminders only: a figure given neither a player name nor a nickname shows the default skin
     * without a title, and a player name no name service could know never finds a skin.
     */
    private static void figures(LobbyPlan plan, List<Problem> problems) {
        var name = "【" + FIGURE_SLOT.displayName() + "】";
        for (var stand : plan.points(FIGURE_SLOT)) {
            var figure = plan.figure(stand).orElse(null);
            if (figure == null || figure.anonymous())
                problems.add(Problem.warning(FIGURE, FIGURE_SLOT, stand.cell(), name + "没填游戏 ID 也没填昵称，会显示默认皮肤，没有名字；潜行右键标记可以设置"));
            else if (figure.who().account() != null && !Credit.isPlayerName(figure.who().account()))
                problems.add(Problem.warning(FIGURE, FIGURE_SLOT, stand.cell(), name + "“" + figure.title() + "”的游戏 ID "
                        + figure.who().account() + " 不是合法的玩家名，找不到皮肤，会显示默认皮肤"));
        }
    }

    /** Functions whose absence installing covers with a stand-in facility. */
    public static List<LobbyFunction> missingWithFallback(List<Problem> problems) {
        return problems.stream().filter(p -> p.kind() == MISSING && p.function() != null && p.function().fallback() != Fallback.NONE)
                .map(Problem::function).distinct().toList();
    }

    private static void counts(LobbyPlan plan, List<Problem> problems) {
        for (var f : LobbyFunction.values()) {
            int n = plan.count(f);
            if (n == 0 && f.required())
                problems.add(Problem.error(MISSING, f, null, "缺少【" + f.displayName() + "】：" + missing(f)));
            else if (n < f.min() || n > f.max())
                problems.add(Problem.error(COUNT, f, null, "【" + f.displayName() + "】数量不对：" + range(f) + "，现在 " + n + " 个"));
        }
    }
    /**
     * What to do about a missing function: how many it needs, or, for one taking several forms, each way to bind it
     * ("放一个集结区区域或绑定一个席位").
     */
    static String missing(LobbyFunction f) {
        if (f.bindings().size() == 1) return "至少需要 " + f.min() + " 个，现在 0 个";
        return String.join("或", f.bindings().stream().map(b -> howToBind(f, b)).toList());
    }
    private static String howToBind(LobbyFunction f, Binding b) {
        return switch (b) {
            case POINT, MODEL, ZONE -> "放一个" + f.displayName() + MarkerTags.bindingName(b);
            case CLICK -> "绑定一个点击方块或实体";
            case BLOCK -> "绑定一个方块";
            case TEXT -> "绑定一块告示牌";
            case SEAT -> "绑定一个席位";
        };
    }

    /**
     * An assembly of seats alone holds only as many players as they seat; not wrong, but worth knowing before
     * publishing when that is fewer than {@link #COMFORTABLE_ASSEMBLY_SEATS}. Not said of the altar, which revives one
     * player at a time on a pad too.
     */
    private static void seatsOnly(LobbyPlan plan, List<Problem> problems) {
        if (plan.seats(ASSEMBLY).isEmpty() || !plan.zones(ASSEMBLY).isEmpty()) return;
        int n = plan.seatCapacity(ASSEMBLY);
        if (n < COMFORTABLE_ASSEMBLY_SEATS)
            problems.add(Problem.warning(CAPACITY, ASSEMBLY, null, "【" + ASSEMBLY.displayName() + "】只有 " + n + " 个席位，最多 "
                    + n + " 人能准备，建议至少 " + COMFORTABLE_ASSEMBLY_SEATS + " 个"));
    }

    /**
     * Ride seats closer than this stand for the same entity: the platform pairs a seat with the entity at its anchor,
     * placed there to within a hundredth of a block. A bed is never bound twice ({@link LobbyPlan}).
     */
    static final double SAME_SPOT = 0.02;

    /**
     * Two ride seats on one spot, of one function or of two, would be one entity counted twice, or one rider at two
     * places; a scan meets this when two seat entities stand together, a hand-written pack.json anywhere.
     */
    private static void seatsApart(LobbyPlan plan, List<Problem> problems) {
        var rides = new ArrayList<Map.Entry<LobbyFunction, Seat.Ride>>();
        plan.seats().forEach((f, seats) -> {
            for (var seat : seats) if (seat instanceof Seat.Ride ride) rides.add(Map.entry(f, ride));
        });
        for (int i = 0; i < rides.size(); i++)
            for (int j = i + 1; j < rides.size(); j++) {
                var a = rides.get(i); var b = rides.get(j);
                var p = a.getValue().anchor(); var q = b.getValue().anchor();
                double dx = p.x() - q.x(), dy = p.y() - q.y(), dz = p.z() - q.z();
                if (dx * dx + dy * dy + dz * dz > SAME_SPOT * SAME_SPOT) continue;
                var c = q.cell();
                var whose = a.getKey() == b.getKey() ? "【" + a.getKey().displayName() + "】有两个席位"
                        : "【" + a.getKey().displayName() + "】和【" + b.getKey().displayName() + "】的席位";
                problems.add(Problem.error(MARKER, b.getKey(), c, whose + "重合在（" + c.x() + " " + c.y() + " " + c.z()
                        + "）：两个能坐的实体叠在了一起，只能留一个"));
            }
    }

    /**
     * Stands so close side by side that the plaques over their figures meet even wrapped: publishable, but the names
     * may be hard to read. One warning per function, placed at its closest pair.
     */
    private static void crowded(LobbyPlan plan, List<Problem> problems) {
        for (var f : BoothSpacing.FUNCTIONS) {
            var pairs = BoothSpacing.crowded(plan.points(f));
            if (pairs.isEmpty()) continue;
            var c = pairs.getFirst().b().cell();
            problems.add(Problem.warning(CROWDED, f, c, "【" + f.displayName() + "】有 " + pairs.size() + " 对相邻的挨得不到 "
                    + (int) BoothSpacing.CROWDED + " 格（最近的在（" + c.x() + " " + c.y() + " " + c.z()
                    + "）），头顶的文字会挤在一起，建议拉开或错开一格高度"));
        }
    }

    private static String range(LobbyFunction f) {
        if (f.max() == Integer.MAX_VALUE) return "至少需要 " + f.min() + " 个";
        return f.min() == 0 ? "最多 " + f.max() + " 个" : "需要 " + f.min() + "–" + f.max() + " 个";
    }

    private static void zones(LobbyPlan plan, boolean floorsReported, List<Problem> problems) {
        // The fallback for hand-written plans, which have no marker to point at.
        if (!floorsReported) for (var entry : plan.zones().entrySet())
            for (var zone : entry.getValue())
                if (zone instanceof Zone.Floor floor && floor.isEmpty())
                    problems.add(Problem.error(ZONE, entry.getKey(), null, "【" + entry.getKey().displayName() + "】有一块区域是空的：连片标记下面没有地板，或方框里没有所选材质的方块"));
        for (var other : List.of(ALTAR_PAD, COURTYARD))
            for (var a : nonEmpty(plan, ASSEMBLY))
                for (var b : nonEmpty(plan, other))
                    if (a.overlaps(b)) problems.add(Problem.error(ZONE, ASSEMBLY, a.anchor().cell(),
                            "【" + ASSEMBLY.displayName() + "】和【" + other.displayName() + "】重叠了，站在重叠处会同时触发两边"));
        // A seat of one inside a zone of the other: whoever sits or lies there is in that zone as well.
        for (var pair : List.of(List.of(ASSEMBLY, ALTAR_PAD), List.of(ALTAR_PAD, ASSEMBLY)))
            for (var seat : plan.seats(pair.get(0)))
                if (nonEmpty(plan, pair.get(1)).stream().anyMatch(z -> holds(z, seat)))
                    problems.add(Problem.error(ZONE, pair.get(0), seat.cell(), "【" + pair.get(0).displayName() + "】的席位在【"
                            + pair.get(1).displayName() + "】里，坐上或躺上去会同时触发两边"));
        for (var landing : LANDINGS)
            for (var p : plan.points(landing))
                for (var avoid : KEEP_CLEAR)
                    if (nonEmpty(plan, avoid).stream().anyMatch(z -> z.contains(p.x(), p.y(), p.z(), false)))
                        problems.add(Problem.error(ZONE, landing, p.cell(),
                                "【" + landing.displayName() + "】放在了【" + avoid.displayName() + "】里，玩家一落地就会误触发"));
    }
    /**
     * How far from the courtyard a monster can still click a display slot's figure: vanilla's entity interaction
     * range in survival and adventure is 3 blocks from the eye to the figure's box, so a spot whose centre is within 3
     * blocks of the slot always reaches it.
     */
    public static final int COURTYARD_REACH = 3;

    /**
     * Design 工坊标记说明 4: a monster hunts from inside the courtyard, and a search started outside it is cancelled at
     * once, so a display slot no courtyard spot reaches can never be hunted from (an error, once for all such slots).
     * A monster landing outside the courtyard works, but arrivals there do not spread and must walk to the courtyard
     * (a reminder each; the camp guidance points the way, so it never blocks publishing).
     */
    private static void courtyard(LobbyPlan plan, List<Problem> problems) {
        var courtyard = nonEmpty(plan, COURTYARD);
        if (courtyard.isEmpty()) return;
        var far = plan.points(DISPLAY_SLOT).stream().filter(p -> !reachesCourtyard(courtyard, p)).toList();
        if (!far.isEmpty()) {
            var c = far.getFirst().cell();
            problems.add(Problem.error(OUT_OF_COURTYARD, DISPLAY_SLOT, c, "有 " + far.size() + " 个【" + DISPLAY_SLOT.displayName()
                    + "】离【" + COURTYARD.displayName() + "】超过 " + COURTYARD_REACH + " 格（第一个在（" + c.x() + " " + c.y() + " " + c.z()
                    + "）），怪物站在庭院里点不到；在庭院外点了，追猎也会立刻取消"));
        }
        for (var p : plan.points(LANDING_MONSTER))
            if (courtyard.stream().noneMatch(z -> z.contains(p.x(), p.y(), p.z(), false)))
                problems.add(Problem.warning(OUT_OF_COURTYARD, LANDING_MONSTER, p.cell(), "【" + LANDING_MONSTER.displayName() + "】（"
                        + p.cell().x() + " " + p.cell().y() + " " + p.cell().z() + "）如果离【" + COURTYARD.displayName()
                        + "】太远，怪物回营地后，去怪物庭院的过程可能比较折腾"));
    }
    /**
     * How far, horizontally, an altar landing may stand from the nearest part of the altar: summoned monsters should
     * see the altar as they land and reach it in a few steps. The sample packs land 3 to 7 blocks from the pad's marker.
     */
    public static final int ALTAR_REACH = 8;
    /** How far up or down that part may be: a few steps up to a dais count, another storey does not. */
    public static final int ALTAR_RISE = 3;

    /**
     * An altar landing that no pad floor block, pad box or altar seat comes within {@link #ALTAR_REACH} (and
     * {@link #ALTAR_RISE} up or down) of works, but leaves the summoned monster a walk to find it: a reminder each. A
     * landing inside the pad is already an error ({@link #zones}); arrivals stand exactly on a landing ({@link LandingRules}).
     */
    private static void altar(LobbyPlan plan, List<Problem> problems) {
        var pads = nonEmpty(plan, ALTAR_PAD);
        var seats = plan.seats(ALTAR_PAD);
        if (pads.isEmpty() && seats.isEmpty()) return;
        for (var p : plan.points(LANDING_ALTAR)) {
            if (pads.stream().anyMatch(zone -> nearAltar(zone, p)) || seats.stream().anyMatch(seat -> near(seat.anchor(), p))) continue;
            var c = p.cell();
            problems.add(Problem.warning(FAR_FROM_ALTAR, LANDING_ALTAR, c, "【" + LANDING_ALTAR.displayName() + "】（" + c.x() + " "
                    + c.y() + " " + c.z() + "）离【" + ALTAR_PAD.displayName() + "】太远，怪物去祭坛可能比较折腾"));
        }
    }
    /**
     * How far, block centre to block centre, a vault may stand from the nearest locker: a monster that has just opened
     * gear should see where to store it and reach it in a few steps (design 寄存柜 6).
     */
    public static final double LOCKER_REACH = 5.0;
    private static final List<LobbyFunction> VAULTS = List.of(VAULT, OMINOUS_VAULT);

    /**
     * A vault no locker comes within {@link #LOCKER_REACH} of works, but leaves its gear a walk from storage: a reminder
     * at each such vault. A plan without lockers is already missing them, so it gets none.
     */
    private static void lockers(LobbyPlan plan, List<Problem> problems) {
        var lockers = blocks(plan, LOCKER);
        if (lockers.isEmpty()) return;
        for (var vault : VAULTS)
            for (var c : blocks(plan, vault)) {
                if (lockers.stream().anyMatch(l -> distanceSqr(l, c) <= LOCKER_REACH * LOCKER_REACH)) continue;
                problems.add(Problem.warning(FAR_FROM_LOCKER, vault, c, LOCKER.displayName() + "距离" + vault.displayName() + "（"
                        + c.x() + " " + c.y() + " " + c.z() + "）太远，玩家存东西可能不方便"));
            }
    }
    /**
     * How far, from where a model stands to where a player stands on the altar, the nearest trader may be: a monster
     * holding a totem walks altar, trader, altar, so the trader should be in sight of it (design 流浪商人与绿宝石 6).
     */
    public static final double TRADER_REACH = 16.0;

    /**
     * An altar (each pad zone and each altar seat) no trader comes within {@link #TRADER_REACH} of works, but leaves a
     * walk between buying supplies and reviving: a reminder at each such altar. Measured to the nearest spot a player
     * stands on the altar, like {@link #altar}. A plan without traders is already missing them, so it gets none.
     */
    private static void traders(LobbyPlan plan, List<Problem> problems) {
        // A trader bound by a click (a tagged entity or block) stands at its anchor.
        var traders = new ArrayList<Point>();
        plan.models(TRADER).forEach(m -> traders.add(m.point()));
        plan.triggers(TRADER).forEach(t -> traders.add(t.anchor()));
        if (traders.isEmpty()) return;
        for (var zone : nonEmpty(plan, ALTAR_PAD))
            if (traders.stream().noneMatch(t -> withinTraderReach(nearestStanding(zone, t), t))) farFromTrader(zone.anchor().cell(), problems);
        for (var seat : plan.seats(ALTAR_PAD))
            if (traders.stream().noneMatch(t -> withinTraderReach(seat.anchor(), t))) farFromTrader(seat.cell(), problems);
    }
    private static void farFromTrader(Cell altar, List<Problem> problems) {
        problems.add(Problem.warning(FAR_FROM_TRADER, TRADER, altar, TRADER.displayName() + "距离" + ALTAR_PAD.displayName() + "（"
                + altar.x() + " " + altar.y() + " " + altar.z() + "）太远，玩家复生前买补给可能不方便"));
    }
    private static boolean withinTraderReach(Point a, Point b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz <= TRADER_REACH * TRADER_REACH;
    }
    /** Where a player stands on {@code zone} nearest {@code to}: a floor block's top, or the nearest spot of a box. */
    private static Point nearestStanding(Zone zone, Point to) {
        return switch (zone) {
            case Zone.Floor floor -> floor.floor().stream().map(Zone.Floor::standing)
                    .min(Comparator.comparingDouble(p -> Math.pow(p.x() - to.x(), 2) + Math.pow(p.y() - to.y(), 2) + Math.pow(p.z() - to.z(), 2)))
                    .orElseThrow();
            case Zone.Volume volume -> {
                var box = volume.box();
                yield new Point(Math.clamp(to.x(), box.min().x() + .5, box.max().x() + .5), Math.clamp(to.y(), box.min().y(), box.max().y()),
                        Math.clamp(to.z(), box.min().z() + .5, box.max().z() + .5), 0);
            }
        };
    }
    /** The blocks {@code f} is bound to. */
    private static List<Cell> blocks(LobbyPlan plan, LobbyFunction f) {
        return plan.triggers(f).stream().map(Trigger::block).filter(Objects::nonNull).toList();
    }
    private static double distanceSqr(Cell a, Cell b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }
    /** Whether a part of {@code zone} where a player stands is near {@code landing}, by {@link #ALTAR_REACH} and {@link #ALTAR_RISE}. */
    private static boolean nearAltar(Zone zone, Point landing) {
        return switch (zone) {
            case Zone.Floor floor -> floor.floor().stream().anyMatch(c -> near(Zone.Floor.standing(c), landing));
            // Feet stand anywhere from the box's bottom to its top layer; the nearest column and height count.
            case Zone.Volume volume -> {
                var box = volume.box();
                double x = Math.clamp(landing.x(), box.min().x() + .5, box.max().x() + .5);
                double z = Math.clamp(landing.z(), box.min().z() + .5, box.max().z() + .5);
                double y = Math.clamp(landing.y(), box.min().y(), box.max().y());
                yield near(new Point(x, y, z, 0), landing);
            }
        };
    }
    private static boolean near(Point spot, Point landing) {
        return Math.hypot(spot.x() - landing.x(), spot.z() - landing.z()) <= ALTAR_REACH && Math.abs(spot.y() - landing.y()) <= ALTAR_RISE;
    }
    /** Whether a player standing in {@code courtyard} within {@link #COURTYARD_REACH} of {@code slot}, a block up or down, exists. */
    private static boolean reachesCourtyard(List<Zone> courtyard, Point slot) {
        int bx = (int) Math.floor(slot.x()), by = (int) Math.floor(slot.y()), bz = (int) Math.floor(slot.z());
        for (int dx = -COURTYARD_REACH - 1; dx <= COURTYARD_REACH + 1; dx++)
            for (int dz = -COURTYARD_REACH - 1; dz <= COURTYARD_REACH + 1; dz++) {
                double x = bx + dx + .5, z = bz + dz + .5;
                if (Math.hypot(x - slot.x(), z - slot.z()) > COURTYARD_REACH) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    double y = by + dy;
                    if (courtyard.stream().anyMatch(zone -> zone.contains(x, y, z, false))) return true;
                }
            }
        return false;
    }
    /** Whether a player occupying {@code seat} stands in {@code zone}: at its anchor, or in its block. */
    private static boolean holds(Zone zone, Seat seat) {
        var a = seat.anchor(); var c = seat.cell();
        return zone.contains(a.x(), a.y(), a.z(), false) || zone.containsPoint(c.x() + .5, c.y() + .5, c.z() + .5);
    }
    private static List<Zone> nonEmpty(LobbyPlan plan, LobbyFunction f) {
        return plan.zones(f).stream().filter(z -> !(z instanceof Zone.Floor floor && floor.isEmpty())).toList();
    }

    private static void bounds(LobbyPlan plan, int maxHorizontalSize, List<Problem> problems) {
        var bounds = plan.bounds();
        if (bounds.sizeX() > maxHorizontalSize || bounds.sizeZ() > maxHorizontalSize)
            problems.add(Problem.error(BOUNDS, null, null, "大厅范围 " + bounds.sizeX() + "×" + bounds.sizeZ()
                    + " 超过了水平上限 " + maxHorizontalSize + "×" + maxHorizontalSize));
        for (var entry : plan.points().entrySet())
            for (var p : entry.getValue()) if (!bounds.contains(p.x(), p.y(), p.z())) outside(problems, entry.getKey(), p.cell());
        for (var t : plan.triggers()) {
            var where = t.block() != null ? t.block() : t.anchor().cell();
            if (!bounds.contains(where)) outside(problems, t.function(), where);
        }
        for (var m : plan.models()) if (!bounds.contains(m.point().x(), m.point().y(), m.point().z())) outside(problems, m.function(), m.point().cell());
        for (var c : plan.altarLights()) if (!bounds.contains(c)) outside(problems, ALTAR_LIGHT, c);
        for (var t : plan.texts()) {
            var where = t.sign() != null ? t.sign() : t.anchor().cell();
            if (!bounds.contains(where)) outside(problems, t.function(), where);
        }
        for (var entry : plan.seats().entrySet())
            for (var seat : entry.getValue()) if (!bounds.contains(seat.cell())) outside(problems, entry.getKey(), seat.cell());
        for (var entry : plan.zones().entrySet())
            for (var zone : entry.getValue()) {
                var outside = switch (zone) {
                    case Zone.Floor f -> f.floor().stream().filter(c -> !bounds.contains(c)).findFirst();
                    case Zone.Volume v -> Optional.of(v.box().min()).filter(c -> !bounds.contains(c))
                            .or(() -> Optional.of(v.box().max()).filter(c -> !bounds.contains(c)));
                };
                outside.ifPresent(c -> outside(problems, entry.getKey(), c));
            }
    }
    private static void outside(List<Problem> problems, LobbyFunction f, Cell where) {
        problems.add(Problem.error(BOUNDS, f, where, "【" + f.displayName() + "】在大厅范围之外：" + where.x() + " " + where.y() + " " + where.z()));
    }
    private LobbyPlanValidator() {}
}
