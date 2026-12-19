package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;

/**
 * The page editor's boxes (design 自定义假人 6.2): one text box and {@link #ROWS} button rows of a name, an action and
 * what it opens or copies. What a builder typed is kept as typed, so a refused save shows it again unchanged; only
 * {@link #page} decides what is kept, and refuses rather than cuts. A row with neither a name nor a value is no button.
 * Pure, so a test can read the clicks a client sends.
 */
record PageForm(String text, List<Row> rows) {
    static final int ROWS = PersonPage.MAX_BUTTONS;
    /** The inputs' keys in the compound a click carries. */
    static final String TEXT = "page_text";
    static String label(int row) { return "label" + row; }
    static String kind(int row) { return "kind" + row; }
    static String value(int row) { return "value" + row; }

    /** One button row as typed. */
    record Row(String label, PageButton.Kind kind, String value) {
        static final Row EMPTY = new Row("", PageButton.Kind.URL, "");
        Row {
            label = label == null ? "" : label;
            kind = kind == null ? PageButton.Kind.URL : kind;
            value = value == null ? "" : value;
        }
        boolean blank() { return label.isBlank() && value.isBlank(); }
    }

    PageForm {
        text = text == null ? "" : text;
        var padded = new ArrayList<Row>(rows == null ? List.of() : rows);
        while (padded.size() < ROWS) padded.add(Row.EMPTY);
        rows = List.copyOf(padded.subList(0, ROWS));
    }

    /** The boxes showing {@code page}: its buttons in the first rows, the rest empty. */
    static PageForm of(PersonPage page) {
        return new PageForm(page.text(), page.buttons().stream().map(b -> new Row(b.label(), b.kind(), b.value())).toList());
    }

    /** What a click typed, a box it did not carry read as {@code shown} showed it; an unknown action as {@link PageButton.Kind#URL}. */
    static PageForm read(CompoundTag values, PageForm shown) {
        var rows = new ArrayList<Row>(ROWS);
        for (int i = 0; i < ROWS; i++) {
            var was = shown.rows().get(i);
            var kind = values.getString(kind(i)).map(PageForm::kindOf).orElse(was.kind());
            rows.add(new Row(values.getStringOr(label(i), was.label()), kind, values.getStringOr(value(i), was.value())));
        }
        return new PageForm(values.getStringOr(TEXT, shown.text()), rows);
    }

    private static PageButton.Kind kindOf(String id) {
        for (var kind : PageButton.Kind.values()) if (kind.id.equals(id)) return kind;
        return PageButton.Kind.URL;
    }

    /**
     * What saving these boxes keeps ({@code page}, when {@link SaveOutcome#SAVED}), or why nothing is ({@code refusal},
     * when {@link SaveOutcome#REFUSED} or {@link SaveOutcome#STALE}).
     */
    record Read(SaveOutcome outcome, PersonPage page, String refusal) {
        static final Read UNCHANGED = new Read(SaveOutcome.UNCHANGED, null, null);
        static final Read STALE = new Read(SaveOutcome.STALE, null, SaveOutcome.STALE_TEXT);
    }

    /**
     * Saving these boxes over {@code base}, what the editor showed when it was opened, onto a page that is {@code now}:
     * nothing when nothing was changed from the base (Esc included) or the page they make is the one saved; refused as
     * {@link Read#STALE} when somebody else saved another page meanwhile, the whole page being one thing to change
     * (no merging row by row); else what {@link #page} makes of them.
     */
    Read save(PageForm base, PersonPage now) {
        if (equals(base)) return Read.UNCHANGED;
        if (!of(now).equals(base)) return Read.STALE;
        var read = page();
        return read.outcome() == SaveOutcome.SAVED && read.page().equals(now) ? Read.UNCHANGED : read;
    }

    /**
     * The page these boxes make: the text without the blank ends, line breaks kept; every row with a name or a value a
     * button, its name and value stripped. Anything a page may not hold ({@link PersonPage#problems},
     * {@link PageButton#problems}) refuses the whole page, each reason naming its row as the builder sees it.
     */
    Read page() {
        var reasons = new ArrayList<String>();
        var body = text.replace("\r\n", "\n").replace('\r', '\n').strip();
        reasons.addAll(new PersonPage(body, List.of()).problems());
        var buttons = new ArrayList<PageButton>();
        for (int i = 0; i < ROWS; i++) {
            var row = rows.get(i);
            if (row.blank()) continue;
            var button = new PageButton(row.label().strip(), row.kind(), row.value().strip());
            for (var problem : button.problems()) reasons.add("第 " + (i + 1) + " 行按钮：" + problem);
            buttons.add(button);
        }
        return reasons.isEmpty() ? new Read(SaveOutcome.SAVED, new PersonPage(body, buttons), null)
                : new Read(SaveOutcome.REFUSED, null, String.join("；", reasons));
    }
}
