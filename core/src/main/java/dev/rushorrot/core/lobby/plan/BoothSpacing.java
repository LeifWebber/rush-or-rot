package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * How far apart the stands that carry a plaque over a figure are (追猎目标展位, 档案展位, 颁奖台, 作者展位, 共同作者展位, 模组作者展位, 自定义假人). The plaques are
 * wrapped to the room beside each stand, and the workshop warns of stands set so close that even wrapped plaques
 * meet. Only stands on one level are neighbours: feet a block or more apart in height hold their plaques at different
 * heights, so a staggered row never crowds.
 */
public final class BoothSpacing {
    /** The functions whose points carry a plaque over a figure. */
    public static final List<LobbyFunction> FUNCTIONS = List.of(LobbyFunction.DISPLAY_SLOT, LobbyFunction.ARCHIVE_SLOT, LobbyFunction.PODIUM,
            LobbyFunction.AUTHOR_SLOT, LobbyFunction.COAUTHOR_SLOT, LobbyFunction.MOD_AUTHOR_SLOT, LobbyFunction.FIGURE_SLOT);
    /** Stands whose feet differ by less than this in height hold their plaques side by side. */
    public static final double SAME_LEVEL = 1.0;
    /** Side by side and closer than this, the plaques of two stands get in each other's way. */
    public static final double CROWDED = 2.0;

    private BoothSpacing() {}

    /** Two stands of one function closer than {@link #CROWDED}, {@code distance} apart horizontally. */
    public record Pair(Point a, Point b, double distance) {}

    /**
     * The horizontal distance from each stand to its nearest neighbour on the same level, in {@code stands}' order;
     * {@link Double#POSITIVE_INFINITY} for a stand with none.
     */
    public static double[] nearest(List<Point> stands) {
        var out = new double[stands.size()];
        for (int i = 0; i < stands.size(); i++) {
            double best = Double.POSITIVE_INFINITY;
            for (int j = 0; j < stands.size(); j++)
                if (i != j && sameLevel(stands.get(i), stands.get(j))) best = Math.min(best, horizontal(stands.get(i), stands.get(j)));
            out[i] = best;
        }
        return out;
    }

    /** Every pair of stands on one level closer than {@link #CROWDED}, the closest first. */
    public static List<Pair> crowded(List<Point> stands) {
        var out = new ArrayList<Pair>();
        for (int i = 0; i < stands.size(); i++)
            for (int j = i + 1; j < stands.size(); j++) {
                var a = stands.get(i); var b = stands.get(j);
                double distance = horizontal(a, b);
                if (sameLevel(a, b) && distance < CROWDED) out.add(new Pair(a, b, distance));
            }
        out.sort(Comparator.comparingDouble(Pair::distance));
        return List.copyOf(out);
    }

    private static boolean sameLevel(Point a, Point b) { return Math.abs(a.y() - b.y()) < SAME_LEVEL; }

    private static double horizontal(Point a, Point b) { return Math.hypot(a.x() - b.x(), a.z() - b.z()); }
}
