package dev.rushorrot.core.text;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The formatted text the camp's native dialogs show: the merchants' talks ({@code MerchantTalk}) and the rule book
 * ({@code RuleBookText}). Core words it as styled runs, inline items and heads, paragraphs and rules; the platform draws
 * it. A paragraph with an icon has the icon's item drawn beside it.
 */
public final class RichText {
    private RichText() {}

    /**
     * How the platform renders a run of words. {@code GILDED} is bold gold, the look a bold {@code 命运图腾} takes on since
     * the totem's name is always gold; {@code KEY} is the emphasis colour; {@code COIN} is the monster coin's light purple
     * and {@code EMERALD} the emerald's green, each worn by its currency's name.
     */
    public enum Look { PLAIN, BOLD, GILDED, KEY, ASIDE, COIN, EMERALD }

    /**
     * An item drawn beside a paragraph, or ({@link #inline}) inline before a word. Only an item the client draws from a flat
     * texture can stand inline; a banner or a head is a model and only stands beside. The totem, the coin and the emerald
     * show the camp's own item when hovered; any other icon is decoration only.
     */
    public enum Icon {
        TOTEM(true), MONSTER_COIN(true), EMERALD(true),
        ENDER_EYE(true), ZOMBIE_HEAD(false), CLOCK(true), BONE(true), BUNDLE(true), GOLDEN_APPLE(true),
        ROTTEN_FLESH(true), IRON_SWORD(true), SAND(false), EXPERIENCE_BOTTLE(true), SHIELD(false),
        NETHER_STAR(true), ZOMBIE_SPAWN_EGG(true), OMINOUS_BANNER(false),
        ECHO_SHARD(true), GOAT_HORN(true), COMPASS(false), LEAD(true);

        private final boolean inline;
        Icon(boolean inline) { this.inline = inline; }

        /** Whether it can be drawn inside a line of text. */
        public boolean inline() { return inline; }

        /** Whether hovering it shows the camp's own item of that name. */
        public boolean currency() { return this == TOTEM || this == MONSTER_COIN || this == EMERALD; }
    }

    /** A creature whose head is drawn inline; the lower-case name is its pinned skin's key. */
    public enum Head { ZOMBIE, SKELETON, CREEPER, PIGLIN }

    public sealed interface Span {}
    public record Words(String text, Look look) implements Span {
        public Words { Objects.requireNonNull(text); Objects.requireNonNull(look); }
    }
    public record Face(Head head) implements Span {
        public Face { Objects.requireNonNull(head); }
    }
    /** An item drawn inline, before the word that names it. */
    public record Item(Icon icon) implements Span {
        public Item {
            Objects.requireNonNull(icon);
            if (!icon.inline()) throw new IllegalArgumentException(icon + " cannot be drawn inline");
        }
    }

    public record Line(List<Span> spans) {
        public Line { spans = List.copyOf(spans); }
        public static Line of(Span... spans) { return new Line(List.of(spans)); }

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
    /** A faint rule between sections. */
    public record Divider() implements Block {}

    // The builders the texts are written with.
    public static Words plain(String text) { return new Words(text, Look.PLAIN); }
    public static Words bold(String text) { return new Words(text, Look.BOLD); }
    public static Words gilded(String text) { return new Words(text, Look.GILDED); }
    public static Words key(String text) { return new Words(text, Look.KEY); }
    public static Words aside(String text) { return new Words(text, Look.ASIDE); }
    public static Words coinLook(String text) { return new Words(text, Look.COIN); }
    public static Face face(Head head) { return new Face(head); }
    public static Line line(Span... spans) { return Line.of(spans); }
    public static Paragraph says(Line... lines) { return new Paragraph(Optional.empty(), List.of(lines)); }
    public static Paragraph says(String... lines) {
        return new Paragraph(Optional.empty(), Arrays.stream(lines).map(text -> Line.of(plain(text))).toList());
    }
    public static Paragraph beside(Icon icon, Line... lines) { return new Paragraph(Optional.of(icon), List.of(lines)); }
    public static final Divider RULE = new Divider();

    /** 「怪物币」 with its item before it, in its light purple. */
    public static Span[] coins() { return new Span[] {new Item(Icon.MONSTER_COIN), new Words("怪物币", Look.COIN)}; }
    /** 「绿宝石」 with its item before it, in its green. */
    public static Span[] emeralds() { return new Span[] {new Item(Icon.EMERALD), new Words("绿宝石", Look.EMERALD)}; }
    /** 「命运图腾」 with its item before it, in gold. */
    public static Span[] totem() { return new Span[] {new Item(Icon.TOTEM), new Words("命运图腾", Look.GILDED)}; }

    /** A line of {@code parts}, each a {@link Span}, a {@code Span[]} keyword, or a plain {@link String}. */
    public static Line words(Object... parts) {
        var spans = new ArrayList<Span>();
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
}
