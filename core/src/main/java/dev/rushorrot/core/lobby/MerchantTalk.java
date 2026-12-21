package dev.rushorrot.core.lobby;

import dev.rushorrot.core.round.Claim;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.text.RichText.Block;
import dev.rushorrot.core.text.RichText.Icon;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The camp merchants' multi-page dialogs, shared by the witch ({@link WitchTalk}) and the wandering trader
 * ({@link TraderTalk}) (docs/plan/复生补给解锁与商人对话.md 3, 5): what a right click on one of them brings up, and the
 * pages, payouts and buttons of a talk. Core only decides and words them; the platform draws them as native dialogs and
 * wires the buttons to the engine.
 *
 * <p>A page is a column of {@link dev.rushorrot.core.text.RichText} blocks the platform lays out as separate dialog body elements, so the gap between two blocks
 * stands where the original text had a blank line. Every page but the first also has a 「上一页」 button the platform adds;
 * paging back past a payout already claimed skips its page.
 */
public final class MerchantTalk {
    /** Refused at the witch, the wandering trader or a role booth to someone who is not playing this round. */
    public static final String NOT_JOINED = "仅在加入游戏后开放";
    /** The label of a payout's button. */
    public static final String CLAIM = "领取";

    private MerchantTalk() {}

    /** A sound the merchant makes when a page opens. */
    public enum Cue { GIGGLE }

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

    // The builders the pages are written with; the text itself is written with RichText's.
    static Page page(List<Block> blocks, Button button) { return new Page(blocks, Optional.empty(), Optional.empty(), button); }
    static Page payout(List<Block> blocks, Claim claim, int amount, Then then) {
        return new Page(blocks, Optional.empty(), Optional.of(new Payout(claim, amount)), new Button(CLAIM, then));
    }
}
