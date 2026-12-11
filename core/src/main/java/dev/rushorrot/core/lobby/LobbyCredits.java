package dev.rushorrot.core.lobby;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import java.util.ArrayList;
import java.util.List;

/**
 * What the {@code credits} text slots say (design 作者展位 5): the installed pack's name, version, authors and co-authors,
 * each by their shown name. A sign has four lines of about 90 pixels; whatever does not fit is cut, and a list that is
 * cut ends with “等”. Authors and co-authors take a line each; a pack crediting only one of the two gives it both. A
 * text display has room for everything.
 */
public final class LobbyCredits {
    /** {@code SignBlockEntity.getMaxTextLineWidth()} in vanilla. */
    public static final int SIGN_LINE_WIDTH = 90;
    private static final String AUTHORS = "作者：", COAUTHORS = "共同作者：", SEPARATOR = "、", MORE = "等", CUT = "…";

    private LobbyCredits() {}

    /** Four sign lines: the name, the version and two lines of credits. */
    public static List<String> signLines(String name, int version, PackCredits credits) {
        var lines = new ArrayList<String>();
        lines.add(fit("大厅：" + name, CUT));
        lines.add("v" + version);
        var authors = names(credits.authors());
        var coauthors = names(credits.coauthors());
        if (!authors.isEmpty() && !coauthors.isEmpty()) {
            lines.add(rows(AUTHORS, authors, 1).getFirst());
            lines.add(rows(COAUTHORS, coauthors, 1).getFirst());
        } else if (!authors.isEmpty()) lines.addAll(rows(AUTHORS, authors, 2));
        else if (!coauthors.isEmpty()) lines.addAll(rows(COAUTHORS, coauthors, 2));
        else { lines.add(""); lines.add(""); }
        return List.copyOf(lines);
    }

    /**
     * {@code names} after {@code label} over {@code count} sign lines: the first line starts with the label, the next
     * ones go on without it; a name that does not fit moves to the next line, and when none is left the list is cut.
     */
    private static List<String> rows(String label, List<String> names, int count) {
        var rows = new String[count];
        java.util.Arrays.fill(rows, "");
        rows[0] = label;
        int line = 0;
        boolean cut = false;
        for (var author : names) {
            var first = rows[line].isEmpty() || rows[line].equals(label);
            var piece = first ? author : SEPARATOR + author;
            if (width(rows[line] + piece) <= SIGN_LINE_WIDTH) { rows[line] += piece; continue; }
            if (line + 1 < count && !first) {
                line++;
                if (width(author) <= SIGN_LINE_WIDTH) { rows[line] = author; continue; }
            }
            cut = true;
            // Room for part of a name only when nothing else is on the line yet.
            if (rows[line].isEmpty() || rows[line].equals(label)) rows[line] += author;
            break;
        }
        if (cut) rows[line] = fit(rows[line], MORE);
        return List.of(rows);
    }

    /** One text for a text display: the pack, then a line of authors and a line of co-authors, each left out when there is nobody. */
    public static String display(String name, int version, PackCredits credits) {
        var text = new StringBuilder("大厅：" + name + " v" + version);
        if (!credits.authors().isEmpty()) text.append("\n").append(AUTHORS).append(String.join(SEPARATOR, names(credits.authors())));
        if (!credits.coauthors().isEmpty()) text.append("\n").append(COAUTHORS).append(String.join(SEPARATOR, names(credits.coauthors())));
        return text.toString();
    }

    private static List<String> names(List<Credit> credits) { return credits.stream().map(Credit::name).toList(); }

    /**
     * {@code text} if it fits a sign line; otherwise as much as fits followed by {@code ending}. With {@link #MORE}
     * the ending is always added, since the caller cut a list.
     */
    static String fit(String text, String ending) {
        boolean always = ending.equals(MORE);
        if (!always && width(text) <= SIGN_LINE_WIDTH) return text;
        int budget = SIGN_LINE_WIDTH - width(ending);
        var out = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int w = width(cp);
            if (used + w > budget) break;
            out.appendCodePoint(cp);
            used += w;
            i += Character.charCount(cp);
        }
        var kept = out.toString();
        // A cut list should not end on its own separator.
        if (always && kept.endsWith(SEPARATOR)) kept = kept.substring(0, kept.length() - SEPARATOR.length());
        return kept + ending;
    }

    /** Estimated pixels in the default font: wide (CJK, full-width) glyphs 9, everything else 6. */
    static int width(String text) {
        return text.codePoints().map(LobbyCredits::width).sum();
    }
    private static int width(int cp) {
        boolean wide = cp >= 0x1100 && (cp <= 0x115F || cp >= 0x2E80 && cp <= 0xA4CF || cp >= 0xAC00 && cp <= 0xD7A3
                || cp >= 0xF900 && cp <= 0xFAFF || cp >= 0xFE30 && cp <= 0xFE4F || cp >= 0xFF00 && cp <= 0xFF60
                || cp >= 0xFFE0 && cp <= 0xFFE6 || cp >= 0x20000);
        return wide ? 9 : 6;
    }
}
