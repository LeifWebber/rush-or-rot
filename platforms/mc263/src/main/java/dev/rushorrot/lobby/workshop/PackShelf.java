package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.PackLook;
import dev.rushorrot.lobby.ButtonMenu.Button;
import dev.rushorrot.lobby.pack.LobbyAdmin.PackSummary;
import dev.rushorrot.lobby.pack.PackIcons;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import net.minecraft.world.item.Items;

/**
 * How the menus list the pack library: the new-draft page and the administrators' library show it the same way. Each
 * pack is a button with its own icon and name; a pack whose library also holds a newer version of the same id comes
 * right after that one, its label grey and marked old, its shimmer off. Packs that could not be read come last.
 */
final class PackShelf {
    /** The description on a pack's own page: lines of so many characters, at most so many. */
    static final int DESCRIPTION_WIDTH = 24, DESCRIPTION_LINES = 8;
    /** The description in a list: its first line, cut to so many characters. */
    static final int SUMMARY_WIDTH = 20;

    /** One library pack in shelf order; {@code newest} is the newest version of its id when this is an older one, else 0. */
    record Entry(PackSummary pack, int newest) {
        boolean older() { return newest > 0; }
    }

    private PackShelf() {}

    /** Newest version of each id first, its older versions after it in descending order; unreadable packs last. */
    static List<Entry> order(List<PackSummary> packs) {
        var newest = new HashMap<String, Integer>();
        for (var pack : packs) pack.manifest().ifPresent(m -> newest.merge(m.id(), m.version(), Math::max));
        var sorted = new ArrayList<>(packs);
        sorted.sort(Comparator.<PackSummary, Boolean>comparing(p -> p.manifest().isEmpty())
                .thenComparing(p -> p.manifest().map(m -> m.id()).orElse(p.fileName()))
                .thenComparing(p -> -p.manifest().map(m -> m.version()).orElse(0))
                .thenComparing(PackSummary::fileName));
        var out = new ArrayList<Entry>();
        for (var pack : sorted) {
            int latest = pack.manifest().map(m -> newest.get(m.id())).orElse(0);
            out.add(new Entry(pack, pack.manifest().filter(m -> m.version() < latest).isPresent() ? latest : 0));
        }
        return out;
    }

    /** {@code entry} as a button: its icon, title and shimmer; {@code lore} under it. A pack that cannot be read shows a barrier. */
    static Button button(Entry entry, String action, List<String> lore) {
        var pack = entry.pack();
        var look = pack.manifest().map(m -> m.look()).orElse(PackLook.NONE);
        var item = pack.installable() ? PackIcons.item(look) : Items.BARRIER;
        return new Button(item, label(entry), action, pack.fileName(), lore)
                .glowing(pack.installable() && look.glint() && !entry.older()).dimmed(entry.older());
    }

    /** "名称 v版本", marked when a newer version is in the library; the file name for a pack that could not be read. */
    static String label(Entry entry) {
        var title = title(entry.pack());
        return entry.older() ? title + "（旧版本，最新 v" + entry.newest() + "）" : title;
    }

    static String title(PackSummary pack) {
        return pack.manifest().map(m -> m.name() + " v" + m.version()).orElse(pack.fileName());
    }

    /** The first line of the description for a list's lore, at most {@link #SUMMARY_WIDTH} characters; empty when there is none. */
    static List<String> summary(PackLook look) {
        var text = look.description();
        if (text == null) return List.of();
        var first = text.lines().filter(line -> !line.isBlank()).findFirst().orElse("").strip();
        return first.isEmpty() ? List.of() : List.of(cut(first, SUMMARY_WIDTH));
    }

    /**
     * The whole description for a pack's own page: its own line breaks kept, lines wrapped at {@link #DESCRIPTION_WIDTH}
     * characters, at most {@link #DESCRIPTION_LINES} lines, the last ending in "…" when cut; empty when there is none.
     */
    static List<String> description(PackLook look) {
        var text = look.description();
        if (text == null) return List.of();
        var lines = new ArrayList<String>();
        for (var paragraph : text.split("\n", -1)) {
            int[] points = paragraph.codePoints().toArray();
            if (points.length == 0) lines.add("");
            for (int i = 0; i < points.length; i += DESCRIPTION_WIDTH)
                lines.add(new String(points, i, Math.min(DESCRIPTION_WIDTH, points.length - i)));
        }
        if (lines.size() <= DESCRIPTION_LINES) return lines;
        var out = new ArrayList<>(lines.subList(0, DESCRIPTION_LINES));
        out.set(DESCRIPTION_LINES - 1, out.get(DESCRIPTION_LINES - 1) + "…");
        return out;
    }

    /** {@code text} cut to {@code max} characters, with "…" when cut. */
    private static String cut(String text, int max) {
        return text.codePointCount(0, text.length()) <= max ? text : text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    /** Who a pack credits, by the names they are shown as, authors before co-authors; "佚名" for nobody. */
    static String authors(dev.rushorrot.core.lobby.plan.PackCredits credits) {
        return credits.isEmpty() ? "佚名" : String.join("、", credits.names());
    }
}
