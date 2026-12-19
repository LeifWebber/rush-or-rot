package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One custom figure (自定义假人, design 自定义假人 3): who stands on the {@link LobbyFunction#FIGURE_SLOT} point
 * {@code point} and what its plaque and page say.
 *
 * @param who    {@code name} is the nickname, empty when none was given; {@code account} the player name typed for it,
 *               null when none; {@code id} the player found for it and {@code skin} their skin when published, both null
 *               until found; {@code page} what right-clicking it opens
 * @param detail the plaque's gray line under the title, empty when none
 */
public record Figure(Point point, Credit who, String detail) {
    /** Code points of a nickname, as a credit's ({@link PackManifest#MAX_AUTHOR_LENGTH}). */
    public static final int MAX_NAME = PackManifest.MAX_AUTHOR_LENGTH;
    /** Code points of the detail line. */
    public static final int MAX_DETAIL = 32;
    /** A figure nobody was given to: no nickname, no player name. */
    public static final Credit NOBODY = new Credit("", null, null, null);

    public Figure {
        Objects.requireNonNull(point, "point");
        if (who == null) who = NOBODY;
        if (detail == null) detail = "";
    }

    /** What its plaque is titled: the nickname, else the player name, else nothing (an empty string). */
    public String title() { return title(who); }

    /** {@link #title} of a figure showing {@code who}. */
    public static String title(Credit who) {
        if (!who.name().isEmpty()) return who.name();
        return who.account() == null ? "" : who.account();
    }

    /** Neither a nickname nor a player name: it shows the default skin without a title, and acceptance reminds of it. */
    public boolean anonymous() { return who.name().isEmpty() && who.account() == null; }

    public Figure withWho(Credit who) { return new Figure(point, who, detail); }
    public Figure withDetail(String detail) { return new Figure(point, who, detail); }

    /**
     * Why a figure showing {@code who} with {@code detail} cannot be saved, in Chinese; empty when it can. Its page is
     * {@link PersonPage#problems}'s to judge. A player name no name service could know is fine here and only reminded
     * of ({@link LobbyPlanValidator}).
     */
    public static List<String> problems(Credit who, String detail) {
        var out = new ArrayList<String>();
        if (who.account() != null && !Credit.isAccount(who.account()))
            out.add("游戏 ID 最多 " + Credit.MAX_ACCOUNT_LENGTH + " 个字符，不能有空白");
        int name = PersonPage.codePoints(who.name());
        if (name > MAX_NAME) out.add("昵称最多 " + MAX_NAME + " 个字，现在 " + name + " 个");
        else if (!PersonPage.plain(who.name(), false)) out.add("昵称里不能有换行、控制字符或 §");
        var line = detail == null ? "" : detail;
        int length = PersonPage.codePoints(line);
        if (length > MAX_DETAIL) out.add("说明行最多 " + MAX_DETAIL + " 个字，现在 " + length + " 个");
        else if (!PersonPage.plain(line, false)) out.add("说明行里不能有换行、控制字符或 §");
        return List.copyOf(out);
    }

    /** {@link #problems(Credit, String)} of this figure. */
    public List<String> problems() { return problems(who, detail); }

    /**
     * {@code who} made safe to show, for one read from an untrusted pack or marker: a player name that is no
     * {@link Credit#isAccount} goes, and without a player name the UUID and skin go too (they were found for a name,
     * and would otherwise put somebody on the stand whom nothing on it names, where the checks say it shows the default
     * skin), the nickname loses control characters and {@code §} and is cut to {@link #MAX_NAME} code points, and the
     * page is {@link PersonPage#sanitized}. Otherwise id and skin are the reader's to check.
     */
    public static Credit sanitized(Credit who) {
        var name = line(who.name(), MAX_NAME);
        var page = who.page().sanitized();
        if (!Credit.isAccount(who.account())) return new Credit(name, null, null, null, page);
        return new Credit(name, who.account(), who.id(), who.skin(), page);
    }

    /** {@code detail} made safe as {@link #sanitized(Credit)} makes a nickname, cut to {@link #MAX_DETAIL}. */
    public static String sanitizedDetail(String detail) { return line(detail == null ? "" : detail, MAX_DETAIL); }

    /** This figure with {@link #sanitized(Credit)} and {@link #sanitizedDetail}. */
    public Figure sanitized() { return new Figure(point, sanitized(who), sanitizedDetail(detail)); }

    private static String line(String s, int max) {
        var out = new StringBuilder(s.length());
        int[] kept = {0};
        s.codePoints().forEach(c -> {
            if (kept[0] >= max || !PersonPage.plain(Character.toString(c), false)) return;
            out.appendCodePoint(c);
            kept[0]++;
        });
        return out.toString();
    }
}
