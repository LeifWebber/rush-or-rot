package dev.rushorrot.fortress;

import java.util.Objects;

/**
 * What 命运图腾's search answers for one searcher (docs/plan/命运图腾与下界要塞.md §3 定位栏与动作栏, §5 搜索): the nearest
 * fortress of the searcher's 7 × 7 candidate regions that still has a blaze spawner, none among them, or not known yet.
 * {@link FortressSpawners#search} gives it.
 */
public sealed interface FortressSearch {
    /** Some candidate in range is still being read, and could hold a nearer fortress than any found so far. */
    FortressSearch SEARCHING = new Searching();
    /** Every candidate in range is read, and none is a fortress with a blaze spawner left. */
    FortressSearch NONE = new None();

    /** See {@link #SEARCHING}. */
    record Searching() implements FortressSearch {}

    /** See {@link #NONE}. */
    record None() implements FortressSearch {}

    /**
     * The fortress in range nearest the searcher, by the straight-line distance from the searcher to its anchor, that
     * still has a blaze spawner; no candidate still being read could be nearer.
     */
    record Found(FortressSite site) implements FortressSearch {
        public Found { Objects.requireNonNull(site); }
    }
}
