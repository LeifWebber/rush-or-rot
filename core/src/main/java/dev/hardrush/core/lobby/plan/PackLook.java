package dev.hardrush.core.lobby.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * How a lobby pack presents itself in the menus: an item as its icon, whether that icon shimmers, and a
 * description. All optional; {@link #NONE} is what a pack without them shows.
 *
 * @param icon        a namespaced item id ({@code minecraft:cherry_sapling}); null for the default icon. An id the
 *                    server does not know (another mod's, a newer version's) also shows the default icon
 * @param glint       whether the icon carries the enchantment shimmer
 * @param description at most {@link #MAX_DESCRIPTION} characters; null when there is none, never blank
 */
public record PackLook(String icon, boolean glint, String description) {
    public static final PackLook NONE = new PackLook(null, false, null);
    /** In code points. Written in the publish book, at most 1000 characters. */
    public static final int MAX_DESCRIPTION = 1000;
    public static final Pattern ICON = Pattern.compile("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,128}");

    public PackLook {
        if (description != null) {
            description = description.strip();
            if (description.isEmpty()) description = null;
        }
    }

    public PackLook withIcon(String icon) { return new PackLook(icon, glint, description); }
    public PackLook withGlint(boolean glint) { return new PackLook(icon, glint, description); }
    public PackLook withDescription(String description) { return new PackLook(icon, glint, description); }

    /** Reasons to refuse a pack carrying this look, in Chinese; empty when acceptable. */
    public List<String> problems() {
        var problems = new ArrayList<String>();
        if (icon != null && !ICON.matcher(icon).matches()) problems.add("大厅包图标不是物品 id：" + icon);
        if (description != null && description.codePointCount(0, description.length()) > MAX_DESCRIPTION)
            problems.add("大厅包简介太长，最多 " + MAX_DESCRIPTION + " 个字");
        return List.copyOf(problems);
    }
}
