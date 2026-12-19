package dev.rushorrot.core.lobby.plan;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One button of a {@link PersonPage} (design 自定义假人 2.6): a name and what clicking it does, opening {@code value}
 * as a web address or copying it. The constructor takes anything (nulls become empty) so a dialog can hand back what
 * was typed; {@link #problems} says what is wrong with it.
 */
public record PageButton(String label, Kind kind, String value) {
    /** Code points of a label. */
    public static final int MAX_LABEL = 16;
    /** Characters of a web address. */
    public static final int MAX_URL = 256;
    /** Code points of the text a button copies. */
    public static final int MAX_COPY = 100;
    /** The only scheme a button opens: vanilla's link confirmation shows it, and plain http would be readable on the way. */
    public static final String SCHEME = "https://";

    /** What clicking the button does. */
    public enum Kind {
        /** Opens {@code value} through vanilla's link confirmation. */
        URL("url", "打开网址"),
        /** Copies {@code value} to the clipboard. */
        COPY("copy", "复制文字");

        /** Stable: the JSON and marker data key holding the value. */
        public final String id;
        /** What the workshop calls it. */
        public final String displayName;

        Kind(String id, String displayName) { this.id = id; this.displayName = displayName; }
    }

    public PageButton {
        label = label == null ? "" : label;
        Objects.requireNonNull(kind, "kind");
        value = value == null ? "" : value;
    }

    public static PageButton url(String label, String url) { return new PageButton(label, Kind.URL, url); }
    public static PageButton copy(String label, String text) { return new PageButton(label, Kind.COPY, text); }

    /** Why this button cannot be kept, in Chinese, each reason naming nothing but the problem; empty when it can. */
    public List<String> problems() {
        var out = new ArrayList<String>();
        int labelLength = PersonPage.codePoints(label);
        if (labelLength == 0 || label.isBlank()) out.add("按钮名称不能是空的");
        else if (labelLength > MAX_LABEL) out.add("按钮名称最多 " + MAX_LABEL + " 个字，现在 " + labelLength + " 个");
        else if (!PersonPage.plain(label, false)) out.add("按钮名称不能有换行、控制字符或 §");
        switch (kind) {
            case URL -> {
                if (value.isEmpty()) out.add("网址不能是空的");
                else if (!value.startsWith(SCHEME)) out.add("网址必须以 " + SCHEME + " 开头");
                else if (value.length() > MAX_URL) out.add("网址最多 " + MAX_URL + " 个字符，现在 " + value.length() + " 个");
                else if (value.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c) || Character.isSpaceChar(c)))
                    out.add("网址里不能有空格或控制字符");
                else if (host(value) == null) out.add("网址里找不到域名");
            }
            case COPY -> {
                int length = PersonPage.codePoints(value);
                if (length == 0 || value.isBlank()) out.add("要复制的内容不能是空的");
                else if (length > MAX_COPY) out.add("要复制的内容最多 " + MAX_COPY + " 个字，现在 " + length + " 个");
                else if (!PersonPage.plain(value, false)) out.add("要复制的内容不能有换行、控制字符或 §");
            }
        }
        return List.copyOf(out);
    }

    /** Whether {@link #problems} finds nothing. */
    public boolean valid() { return problems().isEmpty(); }

    /** The domain a web-address button opens, for its tooltip; null for a copy button or an address without one. */
    public String host() { return kind == Kind.URL ? host(value) : null; }

    private static String host(String url) {
        try {
            var host = new URI(url).getHost();
            return host == null || host.isEmpty() ? null : host;
        } catch (URISyntaxException broken) {
            return null;
        }
    }
}
