package dev.hardrush.core.lobby.workshop;

import dev.hardrush.core.lobby.plan.PackManifest;
import java.util.*;

/**
 * The pages of the book a workshop administrator signs to publish a draft: page 2 holds the credits, one author a line,
 * and pages 3 onwards the pack's description. Each page starts with a header line that reading drops again.
 */
public final class PublishBookText {
    public static final String AUTHORS_HEADER = "【署名】一行一位，删掉就不署名";
    public static final String DESCRIPTION_HEADER = "【简介】写给装这个大厅的人看";
    private static final String HEADER_MARK = "【";
    /** Vanilla's limit on a signed book's title ({@code WrittenBookContent.TITLE_LENGTH}), in characters. */
    public static final int SIGN_TITLE_LENGTH = 16;

    private PublishBookText() {}

    /** The authors as page 2 of the book. */
    public static String authorsPage(List<String> authors) {
        var page = new StringBuilder(AUTHORS_HEADER);
        for (var author : authors) page.append('\n').append(author);
        return page.toString();
    }

    /** The description, null as none, as the start of page 3. */
    public static String descriptionPage(String description) {
        return DESCRIPTION_HEADER + "\n" + (description == null ? "" : description);
    }

    /** What the credits page says; {@code notes} are Chinese sentences telling the player what was changed. */
    public record ParsedAuthors(List<String> authors, List<String> notes) {
        public ParsedAuthors { authors = List.copyOf(authors); notes = List.copyOf(notes); }
    }

    /** What the description pages say; {@code description} null when they say nothing. */
    public record ParsedDescription(String description, List<String> notes) {
        public ParsedDescription { notes = List.copyOf(notes); }
    }

    /** Reads the credits page: one author a line, blank lines and the header dropped, each name cut to length, no repeats. */
    public static ParsedAuthors parseAuthors(String page) {
        var notes = new ArrayList<String>();
        var lines = new ArrayList<String>();
        for (var line : filter(page == null ? "" : page).split("\n", -1)) {
            line = line.strip();
            if (!line.isEmpty()) lines.add(line);
        }
        if (!lines.isEmpty() && lines.getFirst().startsWith(HEADER_MARK)) lines.removeFirst();
        var authors = new LinkedHashSet<String>();
        for (var line : lines) {
            if (codePoints(line) > PackManifest.MAX_AUTHOR_LENGTH) {
                var cut = truncate(line, PackManifest.MAX_AUTHOR_LENGTH).strip();
                notes.add("署名“" + cut + "…”太长，只保留前 " + PackManifest.MAX_AUTHOR_LENGTH + " 个字");
                line = cut;
            }
            authors.add(line);
        }
        var result = new ArrayList<>(authors);
        if (result.size() > PackManifest.MAX_AUTHORS) {
            notes.add("署名最多 " + PackManifest.MAX_AUTHORS + " 位，只保留前 " + PackManifest.MAX_AUTHORS + " 位，去掉了 "
                    + (result.size() - PackManifest.MAX_AUTHORS) + " 位");
            result = new ArrayList<>(result.subList(0, PackManifest.MAX_AUTHORS));
        }
        return new ParsedAuthors(result, notes);
    }

    /** Reads pages 3 onwards as one description: the header and blank lines around it dropped, cut to length. */
    public static ParsedDescription parseDescription(List<String> pages) {
        var notes = new ArrayList<String>();
        var lines = new ArrayList<String>();
        for (var line : filter(String.join("\n", pages)).split("\n", -1)) lines.add(line.stripTrailing());
        int first = 0;
        while (first < lines.size() && lines.get(first).isBlank()) first++;
        if (first < lines.size() && lines.get(first).strip().startsWith(HEADER_MARK)) first++;
        while (first < lines.size() && lines.get(first).isBlank()) first++;
        int end = lines.size();
        while (end > first && lines.get(end - 1).isBlank()) end--;
        var description = String.join("\n", lines.subList(first, end));
        if (codePoints(description) > PackManifest.MAX_DESCRIPTION) {
            description = truncate(description, PackManifest.MAX_DESCRIPTION).stripTrailing();
            notes.add("简介太长，只保留前 " + PackManifest.MAX_DESCRIPTION + " 个字");
        }
        return new ParsedDescription(description.isEmpty() ? null : description, notes);
    }

    /**
     * The lobby name a signature gives a draft now called {@code currentName}: the title as typed, cut to
     * {@link PackManifest#MAX_NAME}. A blank title, or one that starts a name too long for the title field
     * ({@link #SIGN_TITLE_LENGTH}), keeps the current name: signing as offered means "as it is".
     */
    public static String signedName(String title, String currentName) {
        var typed = filter(title == null ? "" : title).replace('\n', ' ').strip();
        if (codePoints(typed) > PackManifest.MAX_NAME) typed = truncate(typed, PackManifest.MAX_NAME).strip();
        if (typed.isEmpty() || typed.equals(currentName)) return currentName;
        if (codePoints(currentName) > SIGN_TITLE_LENGTH && currentName.startsWith(typed)) return currentName;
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
