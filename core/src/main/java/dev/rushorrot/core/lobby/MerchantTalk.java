package dev.rushorrot.core.lobby;

import dev.rushorrot.core.round.Claim;
import dev.rushorrot.core.round.MerchantRecord;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The camp merchants' multi-page dialogs, shared by the witch ({@link WitchTalk}) and the wandering trader
 * ({@link TraderTalk}) (docs/plan/复生补给解锁与商人对话.md 3, 5): what a right click on one of them brings up, and the
 * pages, payouts and buttons of a talk. Core only decides and words them; the platform draws them as native dialogs and
 * wires the buttons to the engine.
 *
 * <p>A page is a column of blocks the platform lays out as separate dialog body elements, so the gap between two blocks
 * stands where the original text had a blank line. Every page but the first also has a 「上一页」 button the platform adds;
 * paging back past a payout already claimed skips its page.
 */
public final class MerchantTalk {
    /** Refused at the witch, the wandering trader or a role booth to someone who is not playing this round. */
    public static final String NOT_JOINED = "仅在加入游戏后开放";
    /** The label of a payout's button. */
    public static final String CLAIM = "领取";

    private MerchantTalk() {}

    /**
     * How the platform renders a run of words. {@code GILDED} is bold gold, the look a bold {@code 命运图腾} takes on since
     * the totem's name is always gold; {@code KEY} is the emphasis colour; {@code COIN} is the monster coin's light purple
     * and {@code EMERALD} the emerald's green, each worn by its currency's name.
     */
    public enum Look { PLAIN, BOLD, GILDED, KEY, ASIDE, COIN, EMERALD }

    /** An item drawn beside a paragraph, or inline before its name. */
    public enum Icon { TOTEM, MONSTER_COIN, EMERALD }

    /** A creature whose head is drawn inline; the lower-case name is its pinned skin's key. */
    public enum Head { ZOMBIE, SKELETON, CREEPER, PIGLIN }

    /** A sound the merchant makes when a page opens. */
    public enum Cue { GIGGLE }

    public sealed interface Span {}
    public record Words(String text, Look look) implements Span {
        public Words { Objects.requireNonNull(text); Objects.requireNonNull(look); }
    }
    public record Face(Head head) implements Span {
        public Face { Objects.requireNonNull(head); }
    }
    /** An item drawn inline, before the word that names it. */
    public record Item(Icon icon) implements Span {
        public Item { Objects.requireNonNull(icon); }
    }

    public record Line(List<Span> spans) {
        public Line { spans = List.copyOf(spans); }
        static Line of(Span... spans) { return new Line(List.of(spans)); }

        /** The line's words without their looks, faces and items left out. */
        public String text() {
            var out = new StringBuilder();
            for (var span : spans) if (span instanceof Words words) out.append(words.text());
            return out.toString();
        }
    }

    public sealed interface Block {}
    public record Paragraph(Optional<Icon> icon, List<Line> lines) implements Block {
        public Paragraph { Objects.requireNonNull(icon); lines = List.copyOf(lines); }
    }
    /** A faint rule between the page's sections. */
    public record Divider() implements Block {}

    /**
     * What a page hands over: drawn below its blocks as a rule, the currency's item with 「x amount」, and another rule,
     * and taken by the page's button, labelled {@link #CLAIM}, through {@code RoundEngine#proposeMerchantClaim}.
     */
    public record Payout(Claim claim, int amount) {
        public Payout {
            Objects.requireNonNull(claim);
            if (amount <= 0) throw new IllegalArgumentException("A payout hands something over");
        }

        /** The item the payout shows. */
        public Icon icon() {
            return switch (claim.currency()) {
                case COINS -> Icon.MONSTER_COIN;
                case EMERALDS -> Icon.EMERALD;
            };
        }

        /** 「x 68」, as it stands beside the item. */
        public String count() { return "x " + amount; }
    }

    /** A screen a talk ends in, or a right click opens at once. */
    public enum Screen {
        /** The witch's shop of sortie upgrades and her totem (docs/plan/复生补给解锁与商人对话.md 3.6). */
        WITCH_SHOP,
        /** The witch's one trade for a totem holder: two monster coins for an emerald (3.7). */
        WITCH_EXCHANGE,
        /** The wandering trader's shelf of revival supplies (1.2). */
        TRADER_SHELF
    }

    /** What a page's button does once pressed (and, on a payout's page, once the payout is taken). */
    public sealed interface Then {
        /** Turns to the talk's next page. */
        record Next() implements Then {}
        /** Ends the talk and closes the dialog. */
        record Close() implements Then {}
        /** Ends the talk and opens {@code screen}. */
        record Open(Screen screen) implements Then {
            public Open { Objects.requireNonNull(screen); }
        }
    }

    public static final Then NEXT = new Then.Next();
    public static final Then CLOSE = new Then.Close();

    public static Then open(Screen screen) { return new Then.Open(screen); }

    /** The page's last button: its label and what it does. A payout's button is always labelled {@link #CLAIM}. */
    public record Button(String label, Then then) {
        public Button { Objects.requireNonNull(label); Objects.requireNonNull(then); }
    }

    public record Page(List<Block> blocks, Optional<Cue> cue, Optional<Payout> payout, Button button) {
        public Page {
            blocks = List.copyOf(blocks);
            Objects.requireNonNull(cue); Objects.requireNonNull(payout); Objects.requireNonNull(button);
            if (payout.isPresent() && !button.label().equals(CLAIM)) throw new IllegalArgumentException("A payout's button claims it");
        }
    }

    /**
     * One talk: its title (the platform adds page numbers to a talk of several pages), its pages in order, and the memo
     * it records the moment it opens ({@code RoundEngine#proposeMerchantMemo}), if any. Every page but the last turns to
     * the next one, and the last never does.
     */
    public record Talk(String title, List<Page> pages, Optional<MerchantRecord.Memo> memo) {
        public Talk {
            Objects.requireNonNull(title); Objects.requireNonNull(memo);
            pages = List.copyOf(pages);
            if (pages.isEmpty()) throw new IllegalArgumentException("A talk has a page");
            for (int i = 0; i < pages.size(); i++) {
                boolean next = pages.get(i).button().then() instanceof Then.Next;
                if (next != (i < pages.size() - 1)) throw new IllegalArgumentException("Only a page with another after it turns to it");
            }
        }
    }

    /** What a right click on a merchant brings up: a talk, or a screen straight away. */
    public sealed interface Visit {
        record Dialog(Talk talk) implements Visit {
            public Dialog { Objects.requireNonNull(talk); }
        }
        record Opens(Screen screen) implements Visit {
            public Opens { Objects.requireNonNull(screen); }
        }
    }

    // The builders the texts are written with.
    static Words plain(String text) { return new Words(text, Look.PLAIN); }
    static Words bold(String text) { return new Words(text, Look.BOLD); }
    static Words gilded(String text) { return new Words(text, Look.GILDED); }
    static Words key(String text) { return new Words(text, Look.KEY); }
    static Words aside(String text) { return new Words(text, Look.ASIDE); }
    static Words coinLook(String text) { return new Words(text, Look.COIN); }
    static Face face(Head head) { return new Face(head); }
    static Line line(Span... spans) { return Line.of(spans); }
    static Paragraph says(Line... lines) { return new Paragraph(Optional.empty(), List.of(lines)); }
    static Paragraph says(String... lines) {
        return new Paragraph(Optional.empty(), Arrays.stream(lines).map(text -> Line.of(plain(text))).toList());
    }
    static Paragraph beside(Icon icon, Line... lines) { return new Paragraph(Optional.of(icon), List.of(lines)); }
    static final Divider RULE = new Divider();

    /** 「怪物币」 with its item before it, in its light purple. */
    static Span[] coins() { return new Span[] {new Item(Icon.MONSTER_COIN), new Words("怪物币", Look.COIN)}; }
    /** 「绿宝石」 with its item before it, in its green. */
    static Span[] emeralds() { return new Span[] {new Item(Icon.EMERALD), new Words("绿宝石", Look.EMERALD)}; }
    /** 「命运图腾」 with its item before it, in gold. */
    static Span[] totem() { return new Span[] {new Item(Icon.TOTEM), new Words("命运图腾", Look.GILDED)}; }

    /** A line of {@code parts}, each a {@link Span}, a {@code Span[]} keyword, or a plain {@link String}. */
    static Line words(Object... parts) {
        var spans = new java.util.ArrayList<Span>();
        for (var part : parts) {
            switch (part) {
                case Span span -> spans.add(span);
                case Span[] keyword -> spans.addAll(List.of(keyword));
                case String text -> spans.add(plain(text));
                default -> throw new IllegalArgumentException("Not a span: " + part);
            }
        }
        return new Line(spans);
    }

    static Page page(List<Block> blocks, Button button) { return new Page(blocks, Optional.empty(), Optional.empty(), button); }
    static Page payout(List<Block> blocks, Claim claim, int amount, Then then) {
        return new Page(blocks, Optional.empty(), Optional.of(new Payout(claim, amount)), new Button(CLAIM, then));
    }
}
