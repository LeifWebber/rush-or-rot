package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What right-clicking a person stand opens (design 自定义假人 2.6): plain text, line breaks allowed, and up to
 * {@link #MAX_BUTTONS} buttons; vanilla's dialog adds its own "close". A figure's is on the figure, an author's on
 * their {@link Credit}.
 *
 * <p>Two ways in. The constructor only turns nulls into empties, so a dialog can carry what a builder typed back to
 * them; {@link #problems} is what a dialog refuses to save, and what anything writing a pack checks first. Pages read
 * from somebody else's pack go through {@link #sanitized} instead, which keeps what is fine and drops the rest.
 */
public record PersonPage(String text, List<PageButton> buttons) {
    /** Code points of the text. */
    public static final int MAX_TEXT = 500;
    public static final int MAX_BUTTONS = 4;
    public static final PersonPage EMPTY = new PersonPage("", List.of());

    public PersonPage {
        text = text == null ? "" : text;
        buttons = buttons == null ? List.of() : buttons.stream().filter(Objects::nonNull).toList();
    }

    /** Neither text nor buttons: a figure with such a page does nothing when right-clicked. */
    public boolean isEmpty() { return text.isBlank() && buttons.isEmpty(); }

    /** Why this page cannot be saved, in Chinese; empty when it can. A button's reasons say which button. */
    public List<String> problems() {
        var out = new ArrayList<String>();
        int length = codePoints(text);
        if (length > MAX_TEXT) out.add("说明文字最多 " + MAX_TEXT + " 个字，现在 " + length + " 个");
        if (!plain(text, true)) out.add("说明文字里不能有控制字符或 §");
        if (buttons.size() > MAX_BUTTONS) out.add("按钮最多 " + MAX_BUTTONS + " 个，现在 " + buttons.size() + " 个");
        for (int i = 0; i < buttons.size(); i++)
            for (var problem : buttons.get(i).problems()) out.add("第 " + (i + 1) + " 个按钮：" + problem);
        return List.copyOf(out);
    }

    /**
     * A page that passes {@link #problems}, for a page from an untrusted pack: control characters and {@code §} leave
     * the text (line breaks stay), which is then cut to {@link #MAX_TEXT} code points without splitting one; buttons
     * that break a rule go, and of the rest only the first {@link #MAX_BUTTONS} stay.
     */
    public PersonPage sanitized() {
        var clean = new StringBuilder(text.length());
        int[] kept = {0};
        text.codePoints().forEach(c -> {
            if (kept[0] >= MAX_TEXT || !plainCodePoint(c, true)) return;
            clean.appendCodePoint(c);
            kept[0]++;
        });
        var fine = buttons.stream().filter(PageButton::valid).limit(MAX_BUTTONS).toList();
        return new PersonPage(clean.toString(), fine);
    }

    /** The buttons that open a web address. */
    public List<PageButton> links() { return buttons.stream().filter(b -> b.kind() == PageButton.Kind.URL).toList(); }

    public PersonPage withText(String text) { return new PersonPage(text, buttons); }
    public PersonPage withButtons(List<PageButton> buttons) { return new PersonPage(text, buttons); }

    static int codePoints(String s) { return s.codePointCount(0, s.length()); }

    /** Whether {@code s} holds no control characters and no {@code §} (vanilla's formatting mark); line breaks only when {@code lineBreaks}. */
    static boolean plain(String s, boolean lineBreaks) { return s.codePoints().allMatch(c -> plainCodePoint(c, lineBreaks)); }

    private static boolean plainCodePoint(int c, boolean lineBreaks) {
        if (c == '\n') return lineBreaks;
        return c != '§' && !Character.isISOControl(c);
    }
}
