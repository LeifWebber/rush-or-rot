package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The credit stands (design 作者展位 3.1, 4): the pack's authors ({@link LobbyFunction#AUTHOR_SLOT}) and co-authors
 * ({@link LobbyFunction#COAUTHOR_SLOT}), and the mod's own author ({@link LobbyFunction#MOD_AUTHOR_SLOT}): who stands
 * where, and what the workshop warns about when credits and stands do not match.
 */
public final class CreditStands {
    private CreditStands() {}

    /** The credit stand functions. */
    public static final List<LobbyFunction> FUNCTIONS = List.of(LobbyFunction.AUTHOR_SLOT, LobbyFunction.COAUTHOR_SLOT,
            LobbyFunction.MOD_AUTHOR_SLOT);

    /**
     * The person stands a builder styles one by one ({@link StandStyle}, {@link LobbyPlan#standStyles}); the mod
     * author's stand is styled in code and takes no settings.
     */
    public static final List<LobbyFunction> STYLED_FUNCTIONS = List.of(LobbyFunction.AUTHOR_SLOT, LobbyFunction.COAUTHOR_SLOT,
            LobbyFunction.FIGURE_SLOT);

    /**
     * The mod's author, on every {@link LobbyFunction#MOD_AUTHOR_SLOT} whatever the pack credits, fixed in code (design
     * 自定义假人 5): found by UUID like anyone a pack credits, never with a stored skin, so the camp always looks up the
     * one they have now. Their page's text follows the mod's introduction, and its buttons lead to them.
     */
    public static final Credit MOD_AUTHOR = new Credit("3Leaves", "3Leaves", UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49"), null,
            new PersonPage("感谢游玩，喜欢的话可以关注一下作者 B 站，或者给 Github 项目点个 Star 嘞", List.of(
                    PageButton.url("个人网站", "https://oksanye.com"),
                    PageButton.url("B 站主页", "https://space.bilibili.com/515054976"),
                    PageButton.url("GitHub", "https://github.com/LeifWebber/rush-or-rot"))));

    /**
     * {@code stands} of one function in the order the credits fill them: the archive's order without ranks
     * ({@link ArchiveStands#order}), higher first, then nearer the middle of all of them, then by position.
     */
    public static List<Point> order(List<Point> stands) { return ArchiveStands.order(stands, Map.of()); }

    /**
     * Who {@code function}'s stands credit, filled in order: the authors, the co-authors, or the mod's author once for
     * each of {@code stands} stands.
     */
    public static List<Credit> group(LobbyFunction function, PackCredits credits, int stands) {
        return switch (function) {
            case AUTHOR_SLOT -> credits.authors();
            case COAUTHOR_SLOT -> credits.coauthors();
            case MOD_AUTHOR_SLOT -> Collections.nCopies(stands, MOD_AUTHOR);
            default -> throw new IllegalArgumentException("不是署名展位：" + function);
        };
    }

    /** What the credits call the people of {@code function}'s stands. */
    public static String role(LobbyFunction function) {
        return switch (function) {
            case AUTHOR_SLOT -> "作者";
            case COAUTHOR_SLOT -> "共同作者";
            case MOD_AUTHOR_SLOT -> "模组作者";
            default -> throw new IllegalArgumentException("不是署名展位：" + function);
        };
    }

    /** Who stands on {@code stand}, one of {@code stands} of {@code function}; null when it stays empty or is not among them. */
    public static Credit at(LobbyFunction function, List<Point> stands, Point stand, PackCredits credits) {
        int place = order(stands).indexOf(stand);
        var group = group(function, credits, stands.size());
        return place >= 0 && place < group.size() ? group.get(place) : null;
    }

    /**
     * Who stands on each of {@code stands} of {@code function}, keyed by whatever tells the stands apart (their markers in
     * a draft): {@link #at} of every one, worked out at once, in {@code stands}' order; one left empty is left out.
     */
    public static <K> Map<K, Credit> placed(LobbyFunction function, Map<K, Point> stands, PackCredits credits) {
        var points = List.copyOf(stands.values());
        var ordered = order(points);
        var group = group(function, credits, points.size());
        var out = new LinkedHashMap<K, Credit>();
        stands.forEach((key, point) -> {
            int place = ordered.indexOf(point);
            if (place >= 0 && place < group.size()) out.put(key, group.get(place));
        });
        return out;
    }

    /**
     * The stands of {@code function} somebody stands on, in fill order: the first of {@link #order}, as many as
     * {@code function}'s group has people. The rest stay empty and show nothing.
     */
    public static List<Point> filled(LobbyFunction function, List<Point> stands, PackCredits credits) {
        var ordered = order(stands);
        return List.copyOf(ordered.subList(0, Math.min(ordered.size(), group(function, credits, stands.size()).size())));
    }

    /**
     * Warnings ({@link ProblemKind#CREDITS}) about {@code credits} against the stands a pack has of each function ({@code authorStands},
     * {@code coauthorStands}): more people than stands leaves the last ones off, stands without anybody stay empty,
     * and in a pack with any of the pack's credit stands, people of a group without stands of their own are on none. A
     * pack without any is not warned at all: it shows its credits on the credits sign only. The mod's author's stands
     * always have somebody on them, so they are never warned about.
     */
    public static List<Problem> warnings(PackCredits credits, int authorStands, int coauthorStands) {
        var out = new ArrayList<Problem>();
        if (authorStands + coauthorStands == 0) return List.of();
        warn(out, LobbyFunction.AUTHOR_SLOT, credits.authors().size(), authorStands);
        warn(out, LobbyFunction.COAUTHOR_SLOT, credits.coauthors().size(), coauthorStands);
        return List.copyOf(out);
    }

    private static void warn(List<Problem> out, LobbyFunction function, int people, int stands) {
        var role = role(function);
        if (stands == 0) {
            if (people > 0) out.add(Problem.warning(ProblemKind.CREDITS, function, null,
                    "有 " + people + " 位" + role + "，但没有放" + function.displayName() + "，他们不会上展位"));
            return;
        }
        if (people == 0) out.add(Problem.warning(ProblemKind.CREDITS, function, null, "放了" + function.displayName() + "，但署名里没有" + role + "，展位会空着"));
        else if (people > stands)
            out.add(Problem.warning(ProblemKind.CREDITS, function, null, "有 " + people + " 位" + role + "，只放了 " + stands + " 个" + function.displayName() + "，后 " + (people - stands) + " 位不会上展位"));
    }
}
