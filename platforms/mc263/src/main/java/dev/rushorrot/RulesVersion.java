package dev.rushorrot;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * The rules version of this build (docs/plan/赛季与版本升级.md, section 2): the title of the newest section of the public
 * rules sheet, which the build reads into {@code rush_or_rot/rules-version.properties}. A season records the rules version
 * it started under; a start whose build carries another one opens a new season. Fixes that change no rule add no section,
 * so they keep the version and the season.
 */
public final class RulesVersion {
    static final String RESOURCE = "/rush_or_rot/rules-version.properties";
    /** The public rules sheet on the main branch, written out for players whose client ignores web links. */
    public static final String SHEET_TEXT = "https://github.com/LeifWebber/rush-or-rot/blob/main/docs/规则公示/规则与数值说明.md";
    /** {@link #SHEET_TEXT} with each path segment URL-encoded, as a link opens it. */
    public static final URI SHEET_URL = URI.create(Arrays.stream(SHEET_TEXT.split("/", -1))
            .map(segment -> segment.contains(":") ? segment : encode(segment)).collect(Collectors.joining("/")));

    private RulesVersion() {}

    /** This build's rules version, e.g. {@code 0.1.0-alpha}. */
    public static String version() { return Generated.PROPERTIES.getProperty("version"); }

    /** The GitHub anchor of this version's section of the sheet, e.g. {@code 010-alpha}, as the build generated it. */
    public static String anchor() { return Generated.PROPERTIES.getProperty("anchor"); }

    /** This version's section of the sheet. Older sections stay in the sheet, so an older season's link never breaks. */
    public static URI url() { return url(version()); }

    /**
     * The GitHub anchor of {@code version}'s section of the sheet, by the rule generateRulesVersion follows: lower case,
     * everything but letters, digits, spaces, hyphens and underscores dropped, then each space a hyphen.
     */
    public static String anchor(String version) {
        return version.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} _-]", "").replace(' ', '-');
    }

    /** {@code version}'s section of the sheet: where a season that recorded that rules version links to. */
    public static URI url(String version) { return URI.create(SHEET_URL + "#" + encode(anchor(version))); }

    /**
     * What a link to {@code version}'s section shows on mouse-over: the sheet spelled out, for players whose client ignores
     * web links, and which version's section it opens.
     */
    public static String linkHover(String version) { return "在浏览器打开：" + SHEET_TEXT + "（" + version + " 版）"; }

    /** Loaded on first use, so the sheet's address never depends on the generated resource. */
    private static final class Generated {
        static final Properties PROPERTIES = load();
    }

    private static Properties load() {
        var properties = new Properties();
        try (var stream = RulesVersion.class.getResourceAsStream(RESOURCE)) {
            if (stream == null) throw new IllegalStateException("构建缺少规则版本资源 " + RESOURCE + "（由 generateRulesVersion 生成）");
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
        for (String key : new String[] {"version", "anchor"}) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) throw new IllegalStateException("规则版本资源缺少 " + key);
        }
        return properties;
    }

    private static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
