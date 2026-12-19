package dev.rushorrot.core.lobby.plan;

import java.util.*;

/**
 * The runtime layout of an installed lobby, in absolute world coordinates. Immutable; every query is by
 * {@link LobbyFunction}. {@link LobbyFunction#ALTAR_LIGHT} lives only in {@code altarLights}; vault and locker
 * blocks are {@code triggers} whose {@code blockId} is their block ({@link LobbyFunction#block()}). {@code seats} are
 * kept by function like zones, and a bed is never a seat of two functions at once. {@code archiveRanks} holds the archive stands an author gave a rank
 * (design 4.6), each one of the {@link LobbyFunction#ARCHIVE_SLOT} points; two stands of one rank are the validator's
 * to refuse, not the constructor's, so a pack holding them still reads and is refused with a reason.
 * {@code standStyles} holds the person stands a builder styled (design 自定义假人 2), each one of the points of
 * {@link CreditStands#STYLED_FUNCTIONS}; a stand left out is {@link StandStyle#DEFAULT}, and one given the default is left out. {@code figures} holds who
 * stands on the {@link LobbyFunction#FIGURE_SLOT} points, at most one each; a point without one is a figure nobody was
 * given to. Neither is checked against {@link PersonPage#problems} or {@link Figure#problems} here: whatever writes a
 * pack checks them first, and whatever reads one sanitizes them.
 */
public record LobbyPlan(Box bounds, List<Trigger> triggers, List<Model> models,
                        Map<LobbyFunction, List<Point>> points, Map<LobbyFunction, List<Zone>> zones,
                        List<Cell> altarLights, List<TextSlot> texts, Map<LobbyFunction, List<Seat>> seats,
                        Map<Point, Integer> archiveRanks, Map<Point, StandStyle> standStyles, List<Figure> figures) {
    private static final Comparator<Point> DISPLAY_ORDER =
            Comparator.comparingDouble(Point::y).thenComparingDouble(Point::z).thenComparingDouble(Point::x);

    public LobbyPlan {
        Objects.requireNonNull(bounds);
        triggers = List.copyOf(triggers); models = List.copyOf(models);
        altarLights = List.copyOf(altarLights); texts = List.copyOf(texts);
        points = byFunction(points, Binding.POINT, "points");
        zones = byFunction(zones, Binding.ZONE, "zones");
        seats = byFunction(seats, Binding.SEAT, "seats");
        var beds = new HashSet<Cell>();
        for (var list : seats.values())
            for (var seat : list)
                if (seat instanceof Seat.Bed bed && !beds.add(bed.head())) throw new IllegalArgumentException("bed bound twice: " + bed.head());
        var slots = points.get(LobbyFunction.DISPLAY_SLOT);
        if (slots != null) {
            var sorted = new EnumMap<>(points);
            sorted.put(LobbyFunction.DISPLAY_SLOT, slots.stream().sorted(DISPLAY_ORDER).toList());
            points = Collections.unmodifiableMap(sorted);
        }
        for (var t : triggers) {
            requireBinding(t.function(), "trigger", Binding.CLICK, Binding.BLOCK);
            if (t.function() == LobbyFunction.ALTAR_LIGHT) throw new IllegalArgumentException("altar lights belong in altarLights");
        }
        for (var m : models) requireBinding(m.function(), "model", Binding.MODEL);
        for (var t : texts) requireBinding(t.function(), "text", Binding.TEXT);
        archiveRanks = Map.copyOf(archiveRanks);
        var stands = new HashSet<>(points.getOrDefault(LobbyFunction.ARCHIVE_SLOT, List.of()));
        archiveRanks.forEach((stand, rank) -> {
            if (!stands.contains(stand)) throw new IllegalArgumentException("rank for a point that is no archive stand: " + stand);
            if (rank < 1 || rank > ArchiveStands.MAX_RANK) throw new IllegalArgumentException("archive rank out of range: " + rank);
        });
        var styled = new HashSet<Point>();
        for (var f : CreditStands.STYLED_FUNCTIONS) styled.addAll(points.getOrDefault(f, List.of()));
        // A default style is the same as none, so it is not kept: equal plans stay equal, and packs stay as small.
        var nonDefault = new HashMap<Point, StandStyle>();
        standStyles.forEach((stand, style) -> {
            if (!styled.contains(stand)) throw new IllegalArgumentException("style for a point that is no styled stand: " + stand);
            if (!style.isDefault()) nonDefault.put(stand, style);
        });
        standStyles = Map.copyOf(nonDefault);
        figures = List.copyOf(figures);
        var figurePoints = new HashSet<>(points.getOrDefault(LobbyFunction.FIGURE_SLOT, List.of()));
        var given = new HashSet<Point>();
        for (var figure : figures) {
            if (!figurePoints.contains(figure.point())) throw new IllegalArgumentException("figure for a point that is no figure stand: " + figure.point());
            if (!given.add(figure.point())) throw new IllegalArgumentException("two figures on one point: " + figure.point());
        }
    }

    /** A plan without styled stands or figures. */
    public LobbyPlan(Box bounds, List<Trigger> triggers, List<Model> models, Map<LobbyFunction, List<Point>> points,
                     Map<LobbyFunction, List<Zone>> zones, List<Cell> altarLights, List<TextSlot> texts, Map<LobbyFunction, List<Seat>> seats,
                     Map<Point, Integer> archiveRanks) {
        this(bounds, triggers, models, points, zones, altarLights, texts, seats, archiveRanks, Map.of(), List.of());
    }

    /** A plan without ranked archive stands. */
    public LobbyPlan(Box bounds, List<Trigger> triggers, List<Model> models, Map<LobbyFunction, List<Point>> points,
                     Map<LobbyFunction, List<Zone>> zones, List<Cell> altarLights, List<TextSlot> texts, Map<LobbyFunction, List<Seat>> seats) {
        this(bounds, triggers, models, points, zones, altarLights, texts, seats, Map.of(), Map.of(), List.of());
    }

    public List<Point> points(LobbyFunction f) { return points.getOrDefault(f, List.of()); }
    public List<Zone> zones(LobbyFunction f) { return zones.getOrDefault(f, List.of()); }
    public List<Trigger> triggers(LobbyFunction f) { return triggers.stream().filter(t -> t.function() == f).toList(); }
    public List<Model> models(LobbyFunction f) { return models.stream().filter(m -> m.function() == f).toList(); }
    public List<TextSlot> texts(LobbyFunction f) { return texts.stream().filter(t -> t.function() == f).toList(); }
    public List<Seat> seats(LobbyFunction f) { return seats.getOrDefault(f, List.of()); }
    /** How many players {@code f}'s seats hold at once (a plain boat holds two). */
    public int seatCapacity(LobbyFunction f) { return seats(f).stream().mapToInt(Seat::capacity).sum(); }
    /**
     * Where each of {@code f}'s zones and seats stands, zones first: a zone's {@link Zone#anchor}, a seat's
     * {@link Seat#anchor}. An empty floor stands nowhere.
     */
    public List<Point> anchors(LobbyFunction f) {
        var out = new ArrayList<Point>();
        for (var zone : zones(f)) if (!(zone instanceof Zone.Floor floor && floor.isEmpty())) out.add(zone.anchor());
        for (var seat : seats(f)) out.add(seat.anchor());
        return List.copyOf(out);
    }
    /** Every seat of every function. */
    public List<Seat> allSeats() { return seats.values().stream().flatMap(List::stream).toList(); }

    public boolean inZone(LobbyFunction f, double x, double y, double z, boolean staying) {
        return zoneAt(f, x, y, z, staying).isPresent();
    }
    public Optional<Zone> zoneAt(LobbyFunction f, double x, double y, double z, boolean staying) {
        for (var zone : zones(f)) if (zone.contains(x, y, z, staying)) return Optional.of(zone);
        return Optional.empty();
    }
    /** All bindings of {@code f}, whatever their form. */
    public int count(LobbyFunction f) {
        return triggers(f).size() + models(f).size() + points(f).size() + zones(f).size() + texts(f).size() + seats(f).size()
                + (f == LobbyFunction.ALTAR_LIGHT ? altarLights.size() : 0);
    }
    public int displayCapacity() { return points(LobbyFunction.DISPLAY_SLOT).size(); }
    /** How the person stand on {@code stand} is styled: {@link StandStyle#DEFAULT} unless a builder styled it. */
    public StandStyle style(Point stand) { return standStyles.getOrDefault(stand, StandStyle.DEFAULT); }
    /** Who the custom figure on {@code stand} shows; empty for a figure nobody was given to, or no figure stand. */
    public Optional<Figure> figure(Point stand) {
        for (var figure : figures) if (figure.point().equals(stand)) return Optional.of(figure);
        return Optional.empty();
    }
    /** The archive stands in the order they are filled ({@link ArchiveStands#order}). */
    public List<Point> archiveStands() { return ArchiveStands.order(points(LobbyFunction.ARCHIVE_SLOT), archiveRanks); }
    /** This plan plus stand-in facilities. */
    public LobbyPlan withAdditions(List<Trigger> moreTriggers, List<Model> moreModels) {
        var t = new ArrayList<>(triggers); t.addAll(moreTriggers);
        var m = new ArrayList<>(models); m.addAll(moreModels);
        return new LobbyPlan(bounds, t, m, points, zones, altarLights, texts, seats, archiveRanks, standStyles, figures);
    }
    /** This plan with its custom figures replaced, as a publish identifies them. */
    public LobbyPlan withFigures(List<Figure> replaced) {
        return new LobbyPlan(bounds, triggers, models, points, zones, altarLights, texts, seats, archiveRanks, standStyles, replaced);
    }
    /** This plan with {@code f}'s seats replaced. */
    public LobbyPlan withSeats(LobbyFunction f, List<Seat> replaced) {
        var s = new EnumMap<LobbyFunction, List<Seat>>(LobbyFunction.class);
        s.putAll(seats);
        s.put(f, replaced);
        return new LobbyPlan(bounds, triggers, models, points, zones, altarLights, texts, s, archiveRanks, standStyles, figures);
    }

    private static <T> Map<LobbyFunction, List<T>> byFunction(Map<LobbyFunction, List<T>> source, Binding binding, String what) {
        var copy = new EnumMap<LobbyFunction, List<T>>(LobbyFunction.class);
        source.forEach((f, list) -> {
            requireBinding(f, what, binding);
            if (!list.isEmpty()) copy.put(f, List.copyOf(list));
        });
        return Collections.unmodifiableMap(copy);
    }
    private static void requireBinding(LobbyFunction f, String what, Binding... allowed) {
        for (var b : allowed) if (f.bindings().contains(b)) return;
        throw new IllegalArgumentException(f.id() + " cannot appear in " + what);
    }
}
