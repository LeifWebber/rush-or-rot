package dev.rushorrot.lobby;

import dev.rushorrot.ModVersion;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.lobby.pack.LobbyInstallation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.world.item.ItemStack;

/**
 * Why somebody stands on a person stand (design 自定义假人 8): the pack's authors and co-authors (design 作者展位
 * 3.1), the mod's author (design 自定义假人 5) and the custom figures (3). A source says only who stands on which of its
 * points with what style, what their plaque says, what right-clicking them opens, whether they hold a book, and how
 * thick the runes swirl into it; how a statue looks, turns, is hit and answers its person is {@link PersonBooths}'s, the
 * same for every source.
 */
abstract class PersonSource {
    /** Every source, in the order their stands are listed and ticked. */
    static final List<PersonSource> ALL = List.of(new Credited(LobbyFunction.AUTHOR_SLOT), new Credited(LobbyFunction.COAUTHOR_SLOT),
            new ModAuthor(), new Figures());

    /** A plaque keeps room for this many detail lines, so its headline never moves as they come and go. */
    static final int DETAIL_LINES = 2;
    /** Runes a tick on average swirling into an author's book and into a co-author's. */
    static final float AUTHOR_RUNES = 1.5f, COAUTHOR_RUNES = .5f;

    /** One of a source's points with somebody on it: {@code who}, styled {@code style}, its plaque {@code lineWidth} wide. */
    record Placed(PersonSource source, Point point, int lineWidth, Credit who, String detail, StandStyle style) {}

    /** The stand function this source fills. */
    abstract LobbyFunction function();

    /** Who stands on which of {@code plan}'s points of {@link #function}, in the order they fill; {@code pack} null for none. */
    abstract List<Placed> place(LobbyPlan plan, LobbyInstallation.Pack pack);

    /** The plaque over {@code placed}, saying whether its person is {@code online}; null for none. */
    abstract BoothPlaque.Text plaque(Placed placed, boolean online);

    /** What right-clicking {@code placed} opens; null for nothing. */
    abstract Dialog page(Placed placed, LobbyInstallation.Pack pack);

    /** The book its main hand holds in place of its style's; null for the style's own. */
    ItemStack book(Placed placed, LobbyInstallation.Pack pack) { return null; }

    /**
     * Runes a tick swirling into its book; 0 for none, and then neither the greeting nor the runes running to its
     * person when they come close (design 作者展位 3.5).
     */
    float runes() { return 0; }

    /**
     * The book a statue of {@code function} holds for {@code who} in its main hand, in a lobby named {@code lobby}; null
     * for none: an author holds a written book titled with the lobby's name, a co-author a shimmering book and quill, the
     * mod's author a written book titled with the mod's name, a custom figure nothing.
     */
    static ItemStack book(LobbyFunction function, String lobby, Credit who) {
        return switch (function) {
            case AUTHOR_SLOT -> PersonBodies.book(lobby, who.name());
            case COAUTHOR_SLOT -> PersonBodies.quill();
            case MOD_AUTHOR_SLOT -> PersonBodies.book(PersonPages.MOD_NAME, who.name());
            default -> null;
        };
    }

    /** The plaque of somebody credited: the name in its role's colour, the role, and 当前在线 while they are online. */
    static BoothPlaque.Text credited(Credit who, ChatFormatting colour, String role, boolean online) {
        var name = Component.literal(who.name()).withStyle(colour);
        return online ? BoothPlaque.Text.of(name, Component.literal(role), online())
                : BoothPlaque.Text.of(name, Component.literal(role));
    }

    static Component online() { return Component.literal("当前在线").withStyle(ChatFormatting.GREEN); }

    /**
     * Each point of {@code points}' line width: the room beside it among all of them, filled or not. Worked out once for
     * the group, which is what the room depends on.
     */
    static java.util.function.ToIntFunction<Point> widths(List<Point> points) {
        var widths = BoothPlaque.lineWidths(points);
        return point -> widths[points.indexOf(point)];
    }

    // ---- The sources ---------------------------------------------------------------------------------------------

    /** The pack's authors or co-authors, in {@link CreditStands}' order, an empty stand showing nothing. */
    static final class Credited extends PersonSource {
        private final LobbyFunction function;
        Credited(LobbyFunction function) { this.function = function; }

        @Override LobbyFunction function() { return function; }

        @Override List<Placed> place(LobbyPlan plan, LobbyInstallation.Pack pack) {
            var points = plan.points(function);
            var credits = pack != null ? pack.credits() : PackCredits.EMPTY;
            var group = CreditStands.group(function, credits, points.size());
            var filled = CreditStands.filled(function, points, credits);
            var widths = widths(points);
            var out = new ArrayList<Placed>();
            for (int i = 0; i < filled.size(); i++)
                out.add(new Placed(this, filled.get(i), widths.applyAsInt(filled.get(i)), group.get(i), "", plan.style(filled.get(i))));
            return out;
        }

        @Override BoothPlaque.Text plaque(Placed placed, boolean online) {
            boolean author = function == LobbyFunction.AUTHOR_SLOT;
            return credited(placed.who(), author ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.AQUA, "本地图" + CreditStands.role(function), online);
        }

        /** The lobby's introduction, this person's own page under it. */
        @Override Dialog page(Placed placed, LobbyInstallation.Pack pack) { return pack == null ? null : PersonPages.introduction(pack, placed.who()); }

        /** An author holds a written book titled with the lobby's name, a co-author a shimmering book and quill. */
        @Override ItemStack book(Placed placed, LobbyInstallation.Pack pack) { return book(function, pack != null ? pack.name() : "", placed.who()); }

        @Override float runes() { return function == LobbyFunction.AUTHOR_SLOT ? AUTHOR_RUNES : COAUTHOR_RUNES; }
    }

    /** The mod's author on every stand of theirs, styled in code (design 自定义假人 5). */
    static final class ModAuthor extends PersonSource {
        /** Turns head and body, cannot be hit, stands, wears no armour. */
        static final StandStyle STYLE = new StandStyle(StandLook.BODY, false, StandPose.STANDING, StandStyle.NO_GEAR);

        @Override LobbyFunction function() { return LobbyFunction.MOD_AUTHOR_SLOT; }

        @Override List<Placed> place(LobbyPlan plan, LobbyInstallation.Pack pack) {
            var points = plan.points(LobbyFunction.MOD_AUTHOR_SLOT);
            var widths = widths(points);
            return CreditStands.filled(LobbyFunction.MOD_AUTHOR_SLOT, points, PackCredits.EMPTY).stream()
                    .map(point -> new Placed(this, point, widths.applyAsInt(point), CreditStands.MOD_AUTHOR, "", STYLE)).toList();
        }

        @Override BoothPlaque.Text plaque(Placed placed, boolean online) {
            return credited(placed.who(), ChatFormatting.GOLD, PersonPages.MOD_NAME + CreditStands.role(LobbyFunction.MOD_AUTHOR_SLOT), online);
        }

        @Override Dialog page(Placed placed, LobbyInstallation.Pack pack) { return PersonPages.modIntroduction(ModVersion.current()); }

        @Override ItemStack book(Placed placed, LobbyInstallation.Pack pack) { return book(LobbyFunction.MOD_AUTHOR_SLOT, "", placed.who()); }

        @Override float runes() { return AUTHOR_RUNES; }
    }

    /**
     * A custom figure on every {@link LobbyFunction#FIGURE_SLOT} point (design 自定义假人 3): the person, plaque and page
     * its marker was given, or nobody (the default skin, no plaque, nothing to open). No book, no runes.
     */
    static final class Figures extends PersonSource {
        @Override LobbyFunction function() { return LobbyFunction.FIGURE_SLOT; }

        @Override List<Placed> place(LobbyPlan plan, LobbyInstallation.Pack pack) {
            // Two markers on exactly one point, facing the same way, are one figure: the plan keeps one figure a point.
            var points = plan.points(LobbyFunction.FIGURE_SLOT).stream().distinct().toList();
            var widths = widths(points);
            return points.stream().map(point -> {
                var figure = plan.figure(point).orElse(new Figure(point, Figure.NOBODY, ""));
                return new Placed(this, point, widths.applyAsInt(point), figure.who(), figure.detail(), plan.style(point));
            }).toList();
        }

        /** The title in white, the detail line in gray and 当前在线; no plaque without a title. */
        @Override BoothPlaque.Text plaque(Placed placed, boolean online) {
            var title = Figure.title(placed.who());
            if (title.isEmpty()) return null;
            var details = new ArrayList<Component>();
            if (!placed.detail().isEmpty()) details.add(Component.literal(placed.detail()).withStyle(ChatFormatting.GRAY));
            if (online) details.add(online());
            return BoothPlaque.Text.lines(List.of(Component.literal(title).withStyle(ChatFormatting.WHITE)), details);
        }

        @Override Dialog page(Placed placed, LobbyInstallation.Pack pack) {
            var title = Figure.title(placed.who());
            return PersonPages.page(Component.literal(title.isEmpty() ? LobbyFunction.FIGURE_SLOT.displayName() : title), null, placed.who().page());
        }
    }
}
