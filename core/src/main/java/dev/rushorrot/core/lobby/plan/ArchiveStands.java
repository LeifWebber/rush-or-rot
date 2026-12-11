package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * The order the archive's stands ({@link LobbyFunction#ARCHIVE_SLOT}) are filled in (design 4.6): the board's first
 * place and a round's winner stand on the first, and so on. An author may give up to {@link #MAX_RANK} stands a rank;
 * a stand of rank N is the Nth. The other stands fill the places left free by position: higher first; at the same
 * height, nearer the middle of all the stands (their mean {@code x} and {@code z}) first; then by position, so the order
 * never depends on the pack's listing. A rank beyond the number of stands, or one another stand already holds, puts its
 * stand after all others (acceptance warns about the first and refuses the second).
 */
public final class ArchiveStands {
    /** The highest rank an author can give: enough for a podium and its runners-up. */
    public static final int MAX_RANK = 5;

    private ArchiveStands() {}

    /** Only archive stands take a rank. */
    public static boolean ranked(LobbyFunction function) { return function == LobbyFunction.ARCHIVE_SLOT; }

    /** {@code stands} in fill order; {@code ranks} holds the ranked ones, every other stand is placed by position. */
    public static List<Point> order(List<Point> stands, Map<Point, Integer> ranks) {
        if (stands.isEmpty()) return List.of();
        var byPosition = byPosition(stands);
        var placed = new Point[stands.size()];
        var autos = new ArrayList<Point>();
        var late = new ArrayList<Point>();
        var ranked = stands.stream().filter(ranks::containsKey)
                .sorted(Comparator.<Point>comparingInt(ranks::get).thenComparing(byPosition)).toList();
        for (var stand : ranked) {
            int at = ranks.get(stand) - 1;
            if (at >= 0 && at < placed.length && placed[at] == null) placed[at] = stand;
            else late.add(stand);
        }
        stands.stream().filter(p -> !ranks.containsKey(p)).sorted(byPosition).forEach(autos::add);
        var rest = new ArrayList<>(autos);
        rest.addAll(late);
        int next = 0;
        for (int i = 0; i < placed.length; i++) if (placed[i] == null) placed[i] = rest.get(next++);
        return List.of(placed);
    }

    /** The unranked order: higher, then nearer the middle, then by position. */
    private static Comparator<Point> byPosition(List<Point> stands) {
        double cx = stands.stream().mapToDouble(Point::x).average().orElseThrow();
        double cz = stands.stream().mapToDouble(Point::z).average().orElseThrow();
        return Comparator.comparingDouble(Point::y).reversed()
                .thenComparingDouble(p -> (p.x() - cx) * (p.x() - cx) + (p.z() - cz) * (p.z() - cz))
                .thenComparingDouble(Point::x).thenComparingDouble(Point::z).thenComparingDouble(Point::yaw);
    }
}
