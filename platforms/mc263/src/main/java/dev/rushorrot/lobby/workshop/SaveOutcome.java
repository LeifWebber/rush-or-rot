package dev.rushorrot.lobby.workshop;

/**
 * How saving a page goes, judged against what the page showed when it was opened (its base) and what is saved now
 * (design 自定义假人 6.2). Two builders may have the same page open: what one saves must never be undone silently by
 * the other's save of an older view, Esc included.
 */
enum SaveOutcome {
    /** Nothing typed differs from the base: nothing is written. */
    UNCHANGED,
    /** What was typed is written. */
    SAVED,
    /** What was typed breaks a rule: the page comes back as typed with the reason, its base kept. */
    REFUSED,
    /** Somebody else saved over what this page changed: the page comes back with what is saved now, its new base. */
    STALE;

    static final String STALE_TEXT = "别人刚改过这里，已为你载入最新内容";
}
