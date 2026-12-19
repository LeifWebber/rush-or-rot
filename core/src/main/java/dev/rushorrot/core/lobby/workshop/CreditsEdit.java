package dev.rushorrot.core.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.PersonPage;
import java.util.ArrayList;
import java.util.List;

/**
 * One change to a draft's credits, as the lobby info dialog makes them: a person added, changed, taken out or moved
 * one place forward. Each is checked against the credits as they are now and either gives the new credits or says, in
 * Chinese, why not; nothing is cut or dropped silently.
 *
 * <p>A person is typed as a nickname (what every screen shows) and a player name (who to look up for the skin), each
 * optional but not both. A changed person keeps the player found for them as long as the player name stays.
 */
public final class CreditsEdit {
    /** Told when the person an edit names is no longer in the credits: somebody else changed them meanwhile. */
    public static final String GONE = "名单刚被别人改过，请重新选择";

    private CreditsEdit() {}

    /**
     * The credits after the change, or why it was refused ({@code refusal} not null, {@code credits} as they were).
     * {@code person} is whom an add, a change or a new page put into the credits, as put there; null otherwise.
     */
    public record Outcome(PackCredits credits, String refusal, Credit person) {
        public Outcome(PackCredits credits, String refusal) { this(credits, refusal, null); }
        public boolean refused() { return refusal != null; }
    }

    public static Outcome add(PackCredits credits, String nickname, String account, boolean author) {
        if (credits.size() >= PackManifest.MAX_AUTHORS) return new Outcome(credits, "署名最多 " + PackManifest.MAX_AUTHORS + " 位");
        return put(credits, null, nickname, account, author);
    }

    /** {@code who} (one of {@code credits}) becomes what was typed, in place, or last of the other group when {@code author} moves them there. */
    public static Outcome change(PackCredits credits, Credit who, String nickname, String account, boolean author) {
        if (!credits.all().contains(who)) return new Outcome(credits, GONE);
        return put(credits, who, nickname, account, author);
    }

    public static Outcome remove(PackCredits credits, Credit who) {
        if (!credits.all().contains(who)) return new Outcome(credits, GONE);
        return new Outcome(new PackCredits(without(credits.authors(), who), without(credits.coauthors(), who)), null);
    }

    /** {@code who} one place earlier among the authors or the co-authors; the first of a group stays first. */
    public static Outcome forward(PackCredits credits, Credit who) {
        if (!credits.all().contains(who)) return new Outcome(credits, GONE);
        return new Outcome(new PackCredits(forward(credits.authors(), who), forward(credits.coauthors(), who)), null);
    }

    /**
     * {@code who} (one of {@code credits}) with {@code page} as what right-clicking their stand adds (design 自定义假人 4),
     * in place; refused, without cutting anything, when the page breaks a rule ({@link PersonPage#problems}).
     */
    public static Outcome page(PackCredits credits, Credit who, PersonPage page) {
        if (!credits.all().contains(who)) return new Outcome(credits, GONE);
        var problems = page.problems();
        if (!problems.isEmpty()) return new Outcome(credits, String.join("；", problems));
        var changed = who.withPage(page);
        java.util.function.Function<List<Credit>, List<Credit>> swap = list -> list.stream().map(c -> c.equals(who) ? changed : c).toList();
        return new Outcome(new PackCredits(swap.apply(credits.authors()), swap.apply(credits.coauthors())), null, changed);
    }

    /** Whether {@code who} is among the authors rather than the co-authors. */
    public static boolean author(PackCredits credits, Credit who) { return credits.authors().contains(who); }

    private static Outcome put(PackCredits credits, Credit was, String nickname, String account, boolean author) {
        var name = InfoText.line(nickname);
        var typed = InfoText.line(account);
        // Somebody used to the old "昵称 @玩家名" lines may still type the mark.
        if (typed.startsWith("@")) typed = typed.substring(1).strip();
        if (name.isEmpty() && typed.isEmpty()) return new Outcome(credits, "昵称和游戏 ID 至少填一个");
        if (!typed.isEmpty() && !Credit.isPlayerName(typed))
            return new Outcome(credits, "游戏 ID 最多 " + Credit.MAX_ACCOUNT_LENGTH + " 个字符，不能有空格和中文");
        if (name.isEmpty()) name = typed;
        if (InfoText.codePoints(name) > PackManifest.MAX_AUTHOR_LENGTH)
            return new Outcome(credits, "昵称最多 " + PackManifest.MAX_AUTHOR_LENGTH + " 个字");
        var playerName = typed.isEmpty() ? null : typed;
        boolean samePlayer = was != null && (playerName == null ? was.account() == null : playerName.equalsIgnoreCase(was.account()));
        // Their page goes with the person, whatever their names became.
        var page = was == null ? PersonPage.EMPTY : was.page();
        var credit = samePlayer ? new Credit(name, playerName, was.id(), was.skin(), page) : new Credit(name, playerName, null, null, page);
        for (var other : credits.all())
            if (!other.equals(was) && same(other, credit)) return new Outcome(credits, "「" + other.name() + "」已经在名单里了");
        var authors = new ArrayList<>(credits.authors());
        var coauthors = new ArrayList<>(credits.coauthors());
        var into = author ? authors : coauthors;
        int at = was == null ? -1 : into.indexOf(was);
        authors.remove(was);
        coauthors.remove(was);
        if (at >= 0) into.add(at, credit); else into.add(credit);
        return new Outcome(new PackCredits(authors, coauthors), null, credit);
    }

    /** Whether both credit one person: written alike, or naming the same player. */
    private static boolean same(Credit a, Credit b) {
        return a.sameLine(b) || a.account() != null && a.account().equalsIgnoreCase(b.account()) || a.id() != null && a.id().equals(b.id());
    }

    private static List<Credit> without(List<Credit> list, Credit who) { return list.stream().filter(c -> !c.equals(who)).toList(); }

    private static List<Credit> forward(List<Credit> list, Credit who) {
        int at = list.indexOf(who);
        if (at <= 0) return list;
        var moved = new ArrayList<>(list);
        moved.set(at, moved.get(at - 1));
        moved.set(at - 1, who);
        return moved;
    }
}
