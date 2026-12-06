package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.plan.PackLook;
import dev.hardrush.lobby.ButtonMenu.Button;
import dev.hardrush.lobby.pack.LobbyAdmin.PackSummary;
import dev.hardrush.lobby.pack.PackIcons;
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
    /** Characters per lore line before a description wraps. */
    static final int LORE_WIDTH = 28;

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

    /** The description wrapped for lore; empty when there is none. */
    static List<String> description(PackLook look) {
        var text = look.description();
        if (text == null) return List.of();
        var lines = new ArrayList<String>();
        int[] points = text.codePoints().toArray();
        for (int i = 0; i < points.length; i += LORE_WIDTH)
            lines.add(new String(points, i, Math.min(LORE_WIDTH, points.length - i)));
        return lines;
    }

    static String authors(List<String> authors) { return authors.isEmpty() ? "佚名" : String.join("、", authors); }
}
