package dev.hardrush.core.lobby.workshop;

import dev.hardrush.core.lobby.plan.Credit;
import dev.hardrush.core.lobby.plan.PackCredits;
import dev.hardrush.core.lobby.plan.PackLook;
import dev.hardrush.core.lobby.plan.PackManifest;
import java.util.*;

/**
 * The pages of the book a workshop administrator signs to publish a draft ({@link #pages}): page 1 is the server's
 * explanation, then one or more pages of credits (one person a line, {@link Credit#line}: the authors under
 * {@link #AUTHORS_HEADER} and its {@link #AUTHORS_EXAMPLE}, the co-authors under {@link #COAUTHORS_HEADER}), then one or
 * more pages of the pack's description (the first page headed {@link #DESCRIPTION_HEADER}). Reading
 * ({@link #parse}) drops the headers again. A page break in the credits stands for a line break, one in the
 * description for nothing at all: the text runs on from page to page, as a player typing past a full page goes on
 * on the next one, so a paragraph longer than a page reads back whole.
 *
 * <p>Vanilla's book screen refuses typing past 14 lines a page, so pages are cut by an estimate of how the client
 * wraps them ({@link #lines}), with a line to spare.
 */
public final class PublishBookText {
    public static final String AUTHORS_HEADER = "【作者】一行一位，删掉就不署名";
    /** Part of the authors' header: how to give a nickname. Dropped when read. */
    public static final String AUTHORS_EXAMPLE = "想显示昵称：小叶 @玩家名";
    public static final String COAUTHORS_HEADER = "【共同作者】一行一位";
    public static final String DESCRIPTION_HEADER = "【简介】写给装这个大厅的人看";
    private static final String HEADER_MARK = "【";
    /** What a credits line starts with to head the authors, and the co-authors. */
    private static final String AUTHORS_MARK = "【作者】", COAUTHORS_MARK = "【共同作者】";
    /** What a page must start with (its first non-blank line) to begin the description. */
    private static final String DESCRIPTION_MARK = "【简介】";
    /**
     * The longest title the vanilla 26.3 client lets a player sign: {@code BookSignScreen.init} sets
     * {@code titleBox.setMaxLength(15)}, counted in UTF-16 units ({@link String#length}).
     */
    public static final int SIGN_TITLE_LENGTH = 15;
    /** Vanilla's {@code BookEditScreen}: {@code page.setCharacterLimit(1024)}, in UTF-16 units. */
    public static final int PAGE_CHARACTERS = 1024;
    /** Vanilla's book page is 14 lines ({@code setLineLimit(126 / 9)}); one is kept spare against the width estimate. */
    public static final int PAGE_LINES = 13;
    /** Vanilla's {@code BookEditScreen.TEXT_WIDTH}: the page's text area, in GUI pixels. */
    public static final int LINE_WIDTH = 114;
    /** Vanilla's {@code WritableBookContent.MAX_PAGES}. */
    public static final int MAX_PAGES = 100;

    private PublishBookText() {}

    // ---- Rendering -----------------------------------------------------------------------------------------------

    /**
     * The whole book: {@code intro} on page 1 (cut to fit one page: reading takes page 2 on as credits), the credits,
     * then the description (null for none). At most {@link #MAX_PAGES}.
     */
    public static List<String> pages(String intro, PackCredits credits, String description) {
        var pages = new ArrayList<String>();
        pages.add(paginate(List.of(intro.split("\n", -1)), true).getFirst());
        var lines = new ArrayList<String>();
        lines.add(AUTHORS_HEADER);
        lines.add(AUTHORS_EXAMPLE);
        credits.authors().forEach(c -> lines.add(c.line()));
        lines.add(COAUTHORS_HEADER);
        credits.coauthors().forEach(c -> lines.add(c.line()));
        pages.addAll(paginate(lines, false));
        pages.addAll(flow(DESCRIPTION_HEADER + "\n" + (description == null ? "" : description)));
        return List.copyOf(pages.subList(0, Math.min(pages.size(), MAX_PAGES)));
    }

    /**
     * {@code lines} as pages that each fit ({@link #fits}), a page break taking the place of a line break: reading
     * joins pages with line breaks again. A line that does not fit a page alone is, when {@code cut}, cut where the
     * client wraps it (a space it wraps at gives way to the page break), its first piece filling what the page before
     * has left; otherwise it is left whole on a page of its own.
     */
    static List<String> paginate(List<String> lines, boolean cut) {
        var pages = new ArrayList<String>();
        String page = null;
        for (var line : lines) {
            if (page != null) {
                var joined = page + "\n" + line;
                if (fits(joined)) { page = joined; continue; }
                if (!cut || fits(line)) { pages.add(page); page = null; }
            }
            if (!cut || fits(line)) { page = line; continue; }
            var rows = wrap(line);
            int from = 0;
            while (true) {
                String before = page == null ? "" : page + "\n";
                int to = Math.min(rows.size(), from + PAGE_LINES - (page == null ? 0 : lines(page)));
                while (to > from && !fits(before + line.substring(rows.get(from)[0], rows.get(to - 1)[1]))) to--;
                if (to == from) {
                    // Not even a row fits after what the page holds: the line starts on the next page.
                    pages.add(page);
                    page = null;
                    continue;
                }
                page = before + line.substring(rows.get(from)[0], rows.get(to - 1)[1]);
                if (to == rows.size()) break;
                pages.add(page);
                page = null;
                from = to;
            }
        }
        pages.add(page == null ? "" : page);
        return pages;
    }

    /**
     * {@code text} run over as many pages as it needs, each filled as far as it fits ({@link #fits}): the pages put
     * together are the text again. A page ends after a line break or where the client wraps a line (after the space
     * it wraps at), so no word or character is cut unless a single one is wider than a line.
     */
    static List<String> flow(String text) {
        var cuts = new ArrayList<Integer>();
        int offset = 0;
        var lines = text.split("\n", -1);
        for (int l = 0; l < lines.length; l++) {
            var rows = wrap(lines[l]);
            for (int r = 0; r + 1 < rows.size(); r++) cuts.add(offset + rows.get(r + 1)[0]);
            offset += lines[l].length() + 1;
            if (l + 1 < lines.length) cuts.add(offset);
        }
        cuts.add(text.length());
        var pages = new ArrayList<String>();
        int from = 0;
        while (from < text.length() || pages.isEmpty()) {
            int to = -1;
            for (int cut : cuts) {
                if (cut <= from) continue;
                if (to != -1 && !fits(text.substring(from, cut))) break;
                to = cut;
            }
            if (to == -1) to = text.length();
            pages.add(text.substring(from, to));
            from = to;
        }
        return pages;
    }

    /** Whether vanilla's book screen shows {@code page} whole: at most {@link #PAGE_LINES} lines and {@link #PAGE_CHARACTERS}. */
    public static boolean fits(String page) { return page.length() <= PAGE_CHARACTERS && lines(page) <= PAGE_LINES; }

    /**
     * How many lines the client shows {@code page} on, estimated: each line break starts a line, and a line wider
     * than {@link #LINE_WIDTH} wraps at its last space or else before the character that does not fit, as vanilla's
     * {@code StringSplitter.splitLines} does. Widths come from {@link #width}, never less than the client's.
     */
    public static int lines(String page) {
        int lines = 0;
        for (var line : page.split("\n", -1)) lines += wrap(line).size();
        return lines;
    }

    /**
     * Where the client wraps one line (no line breaks in it): {@code [start, end)} of each row, at least one. A row
     * ending at a space wraps there and the space belongs to neither row; vanilla shows one more, empty, row when such
     * a space ends the line, which is counted too.
     */
    static List<int[]> wrap(String line) {
        var rows = new ArrayList<int[]>();
        int start = 0, n = line.length();
        do {
            int width = 0, lastSpace = -1, i = start, end = n, next = n;
            boolean any = false;
            while (i < n) {
                int c = line.codePointAt(i);
                if (c == ' ') lastSpace = i;
                width += width(c);
                if (any && width > LINE_WIDTH) {
                    end = lastSpace != -1 ? lastSpace : i;
                    next = lastSpace != -1 ? lastSpace + 1 : i;
                    break;
                }
                any = true;
                i += Character.charCount(c);
            }
            rows.add(new int[] {start, end});
            if (end == n) break;
            start = next;
            if (start == n) rows.add(new int[] {n, n});
        } while (start < n);
        return rows;
    }

    /**
     * A code point's width in GUI pixels, at least what the 26.3 client's default font gives it: the ASCII sheet
     * ({@code font/ascii.png}) is 6 for most characters, 7 for {@code @} and {@code ~}, the space provider 4; Chinese,
     * Japanese and Korean come from Unifont, at most 16 pixels drawn at half size plus 1 ({@code UnihexProvider}:
     * {@code width / 2 + 1}), so 9; the other bitmap sheets ({@code accented.png}, {@code nonlatin_european.png})
     * reach 10, so anything else counts 10.
     */
    static int width(int codePoint) {
        if (codePoint == ' ') return 4;
        if (codePoint == '@' || codePoint == '~') return 7;
        if (codePoint < 0x80) return 6;
        return wide(codePoint) ? 9 : 10;
    }

    /** Hangul Jamo, CJK radicals to CJK ideographs (punctuation, kana, Bopomofo included), Hangul, compatibility and fullwidth forms. */
    private static boolean wide(int c) {
        return c >= 0x1100 && c <= 0x11FF || c >= 0x2E80 && c <= 0x9FFF || c >= 0xA960 && c <= 0xA97F || c >= 0xAC00 && c <= 0xD7FF
                || c >= 0xF900 && c <= 0xFAFF || c >= 0xFE30 && c <= 0xFE4F || c >= 0xFF00 && c <= 0xFFEF || c >= 0x20000 && c <= 0x3FFFF;
    }

    /**
     * {@code text} if the client shows it on at most {@code maxLines} lines, else its longest start that is, with
     * "…" after it. For text shown on page 1, such as a long lobby name.
     */
    public static String clip(String text, int maxLines) {
        if (lines(text) <= maxLines) return text;
        int end = text.length();
        while (end > 0) {
            end = text.offsetByCodePoints(end, -1);
            var clipped = text.substring(0, end) + "…";
            if (lines(clipped) <= maxLines) return clipped;
        }
        return "…";
    }

    // ---- Reading -------------------------------------------------------------------------------------------------

    /**
     * What the book says: the credits as typed (no ids or skins, {@link DraftCredits#reconcile} finds them again);
     * {@code description} null when it says nothing, {@code notes} Chinese sentences on what was changed.
     */
    public record Parsed(PackCredits credits, String description, List<String> notes) {
        public Parsed { notes = List.copyOf(notes); }
    }

    /**
     * Reads the book as {@link #pages} wrote it, page 1 not at all. The description starts at the first page after
     * page 1 whose first non-blank line starts with {@link #DESCRIPTION_MARK}; the pages between are the credits.
     * Without such a page, page 2 is the credits and pages 3 onwards the description. Credits pages are joined by
     * line breaks, description pages run on into each other.
     */
    public static Parsed parse(List<String> pages) { return parse(pages, Map.of()); }

    /**
     * Reads the book as {@link #parse(List)} does, except that a credits line exactly as one of {@code shown} (what
     * {@link #shownLines} gave when the book was opened) is that credit again, whole: its name, account, UUID and skin,
     * in whichever group it now stands. Only a line typed anew is read ({@link Credit#parseLine}), so a credit whose
     * line reads back as someone else (a name {@code A@B} without an account) stays who it was.
     */
    public static Parsed parse(List<String> pages, Map<String, Credit> shown) {
        int description = -1;
        for (int i = 1; i < pages.size() && description < 0; i++)
            if (firstLine(pages.get(i)).startsWith(DESCRIPTION_MARK)) description = i;
        List<String> credits, text;
        if (description < 0) {
            credits = pages.subList(Math.min(1, pages.size()), Math.min(2, pages.size()));
            text = pages.subList(Math.min(2, pages.size()), pages.size());
        } else {
            credits = pages.subList(1, description);
            text = pages.subList(description, pages.size());
        }
        var read = parseCredits(String.join("\n", credits), shown);
        var parsed = parseDescription(text);
        var notes = new ArrayList<>(read.notes());
        notes.addAll(parsed.notes());
        return new Parsed(read.credits(), parsed.description(), notes);
    }

    private static String firstLine(String page) {
        for (var line : filter(page == null ? "" : page).split("\n", -1))
            if (!line.isBlank()) return line.strip();
        return "";
    }

    /** What the credits pages say. */
    public record ParsedCredits(PackCredits credits, List<String> notes) {
        public ParsedCredits { notes = List.copyOf(notes); }
    }

    /** What the description pages say; {@code description} null when it says nothing. */
    public record ParsedDescription(String description, List<String> notes) {
        public ParsedDescription { notes = List.copyOf(notes); }
    }

    /**
     * Reads the credits pages, joined: one person a line ({@link Credit#parseLine}), blank lines, the headers and the
     * example dropped, each name cut to length, no repeats, at most {@link PackManifest#MAX_AUTHORS} with authors
     * first. The lines after the line starting {@link #COAUTHORS_MARK} are the co-authors, every other line an author
     * (so a book without that header credits only authors). Without a line starting {@link #AUTHORS_MARK} the credits
     * are read as books before co-authors were (design 2.1): a first line starting with {@link #HEADER_MARK} is their
     * header, and every line is an author, a {@link #COAUTHORS_MARK} line itself dropped.
     */
    public static ParsedCredits parseCredits(String pages) { return parseCredits(pages, Map.of()); }

    /** The book's line of each of {@code credits} ({@link Credit#line}), to the credit it shows: for {@link #parse(List, Map)}. */
    public static Map<String, Credit> shownLines(PackCredits credits) {
        var lines = new HashMap<String, Credit>();
        for (var credit : credits.all()) lines.putIfAbsent(credit.line(), credit);
        return Map.copyOf(lines);
    }

    /** {@link #parseCredits(String)}, a line exactly as one of {@code shown} being that credit ({@link #parse(List, Map)}). */
    public static ParsedCredits parseCredits(String pages, Map<String, Credit> shown) {
        var notes = new ArrayList<String>();
        var lines = new ArrayList<String>();
        for (var line : filter(pages == null ? "" : pages).split("\n", -1)) {
            line = line.strip();
            if (!line.isEmpty()) lines.add(line);
        }
        boolean headed = lines.stream().anyMatch(l -> l.startsWith(AUTHORS_MARK));
        // A book without the authors' header reads as before co-authors: everything is an author, a first line
        // starting with HEADER_MARK is the old header, and a co-authors' header line is only dropped.
        if (!headed && !lines.isEmpty() && lines.getFirst().startsWith(HEADER_MARK)) lines.removeFirst();
        var authors = new ArrayList<Credit>();
        var coauthors = new ArrayList<Credit>();
        var into = authors;
        for (var line : lines) {
            if (line.startsWith(COAUTHORS_MARK)) { if (headed) into = coauthors; continue; }
            if (line.startsWith(AUTHORS_MARK) || line.equals(AUTHORS_EXAMPLE)) continue;
            var same = shown.get(line);
            if (same != null) { into.add(same); continue; }
            var credit = Credit.parseLine(line);
            if (codePoints(credit.name()) > PackManifest.MAX_AUTHOR_LENGTH) {
                var cut = truncate(credit.name(), PackManifest.MAX_AUTHOR_LENGTH).strip();
                notes.add("署名“" + cut + "…”太长，只保留前 " + PackManifest.MAX_AUTHOR_LENGTH + " 个字");
                credit = new Credit(cut, credit.account(), null, null);
            }
            into.add(credit);
        }
        var distinct = DraftCredits.distinct(new PackCredits(authors, coauthors), Integer.MAX_VALUE);
        int total = distinct.size();
        if (total > PackManifest.MAX_AUTHORS)
            notes.add("署名最多 " + PackManifest.MAX_AUTHORS + " 位，只保留前 " + PackManifest.MAX_AUTHORS + " 位，去掉了 "
                    + (total - PackManifest.MAX_AUTHORS) + " 位");
        return new ParsedCredits(DraftCredits.distinct(distinct), notes);
    }

    /**
     * Reads the description pages as one description, each page running on from the one before ({@link #flow}): the
     * header and blank lines around it dropped, trailing spaces of each line too, cut to length.
     */
    public static ParsedDescription parseDescription(List<String> pages) {
        var notes = new ArrayList<String>();
        var lines = new ArrayList<String>();
        for (var line : filter(String.join("", pages)).split("\n", -1)) lines.add(line.stripTrailing());
        int first = 0;
        while (first < lines.size() && lines.get(first).isBlank()) first++;
        if (first < lines.size() && lines.get(first).strip().startsWith(HEADER_MARK)) first++;
        while (first < lines.size() && lines.get(first).isBlank()) first++;
        int end = lines.size();
        while (end > first && lines.get(end - 1).isBlank()) end--;
        var description = String.join("\n", lines.subList(first, end));
        if (codePoints(description) > PackLook.MAX_DESCRIPTION) {
            description = truncate(description, PackLook.MAX_DESCRIPTION).stripTrailing();
            notes.add("简介太长，只保留前 " + PackLook.MAX_DESCRIPTION + " 个字");
        }
        return new ParsedDescription(description.isEmpty() ? null : description, notes);
    }

    /**
     * The lobby name a signature gives a draft now called {@code currentName}: the title as typed, cut to
     * {@link PackManifest#MAX_NAME}. A blank title, or one that starts a name too long for the title field
     * ({@link #SIGN_TITLE_LENGTH} UTF-16 units, as the client counts), keeps the current name: signing as offered
     * means "as it is".
     */
    public static String signedName(String title, String currentName) {
        var typed = filter(title == null ? "" : title).replace('\n', ' ').strip();
        if (codePoints(typed) > PackManifest.MAX_NAME) typed = truncate(typed, PackManifest.MAX_NAME).strip();
        if (typed.isEmpty() || typed.equals(currentName)) return currentName;
        if (currentName.length() > SIGN_TITLE_LENGTH && currentName.startsWith(typed)) return currentName;
        return typed;
    }

    /** Drops what vanilla's {@code StringUtil.filterText} drops (section signs and control characters) but keeps line breaks. */
    static String filter(String text) {
        var kept = new StringBuilder(text.length());
        text.codePoints().filter(c -> c == '\n' || (c != '§' && !Character.isISOControl(c))).forEach(kept::appendCodePoint);
        return kept.toString();
    }

    private static int codePoints(String s) { return s.codePointCount(0, s.length()); }

    private static String truncate(String s, int codePoints) { return s.substring(0, s.offsetByCodePoints(0, codePoints)); }
}
