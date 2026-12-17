package dev.rushorrot.core.lobby;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** One arbiter per viewer; callers refresh leases, then render once per tick. Monotonic milliseconds. */
public final class LobbyHints {
    /**
     * Lowest first. {@code BEARING} is a held item's standing line about where something lies (命运图腾's nether fortress
     * coordinates, docs/plan/命运图腾与下界要塞.md 3): it stays for as long as the item is held, so it is the lowest of
     * all and yields to every other line, one-shot ones of the ambient tiers included (being watched, a refused attack's
     * reason), and comes back once they have faded. {@code ITEM} is the usage line of the special item just
     * taken into the hand; it briefly outranks ambient guidance but never an ongoing countdown. {@code NOTICE} is a
     * one-shot reaction to the player's own action.
     */
    public enum Priority { BEARING, GUIDANCE, FACILITY, TARGET, READY, ITEM, PROGRESS, NOTICE, RECOVERY }
    /** {@code flash} lines are sent once, never refreshed, and blank the bar when withdrawn while shown. */
    private record Hint(Priority priority, String text, long expires, boolean flash) {}
    /** A line waiting for the bar to come into view; its lease only starts once {@code covered} stops holding. */
    private record Held(Priority priority, String text, long leaseMillis, BooleanSupplier covered) {}
    private final Map<String, Hint> hints = new HashMap<>();
    private final Map<String, Held> held = new HashMap<>();
    private String shownSource, shownText;
    private boolean blank;

    /** An ongoing line, resent on refresh ticks while its lease lasts. */
    public void offer(String source, Priority priority, String text, long expires) { put(source, priority, text, expires, false); }

    /**
     * A one-shot line the client lets fade on its own: sent the moment it tops the arbiter and never resent, so a
     * single send shows it for the vanilla action bar's 3 seconds. The lease only decides how long it outranks others.
     */
    public void flash(String source, Priority priority, String text, long expires) { put(source, priority, text, expires, true); }

    /**
     * An ongoing line for an answer the player could not see yet: while {@code covered} holds (a screen over the
     * action bar, say) it waits without ageing, then shows for {@code leaseMillis} like {@link #offer}.
     */
    public void offerWhenUncovered(String source, Priority priority, String text, long leaseMillis, BooleanSupplier covered) {
        hints.remove(source);
        held.put(source, new Held(Objects.requireNonNull(priority), Objects.requireNonNull(text), leaseMillis, Objects.requireNonNull(covered)));
    }

    private void put(String source, Priority priority, String text, long expires, boolean flash) {
        held.remove(source);
        hints.put(source, new Hint(Objects.requireNonNull(priority), Objects.requireNonNull(text), expires, flash));
    }

    public void clear(String source) {
        held.remove(source);
        var removed = hints.remove(source);
        // A withdrawn flash must not linger over whatever replaced it in the player's hand.
        if (removed != null && removed.flash && source.equals(shownSource) && removed.text.equals(shownText)) blank = true;
    }

    /** Withdraws {@code source}'s line only while it still says {@code text}, waiting or shown; a newer line stays. */
    public void withdraw(String source, String text) {
        var waiting = held.get(source);
        var shown = hints.get(source);
        if (waiting != null && waiting.text.equals(text)) held.remove(source);
        if (shown != null && shown.text.equals(text)) clear(source);
    }

    public void clear() { hints.clear(); held.clear(); shownSource = null; shownText = null; blank = false; }

    public Optional<String> current(long now) { return top(now).map(e -> e.getValue().text); }

    /**
     * The line {@code source} holds now, whether or not it tops the arbiter: what a facility is saying, apart from
     * whichever one-shot notice happens to outrank it this second.
     */
    public Optional<String> offered(String source, long now) {
        var hint = hints.get(source);
        return hint == null || hint.expires <= now ? Optional.empty() : Optional.of(hint.text);
    }

    /**
     * What the action bar should receive now. A line from a new source goes out at once; an ongoing line is resent
     * on {@code refresh} ticks so the client keeps it lit; a flash goes out once per text. An empty string blanks the bar.
     */
    public Optional<String> render(long now, boolean refresh) {
        var top = top(now).orElse(null);
        if (top == null) {
            boolean clearing = blank;
            blank = false; shownSource = null; shownText = null;
            return clearing ? Optional.of("") : Optional.empty();
        }
        blank = false;
        var hint = top.getValue();
        boolean sameSource = top.getKey().equals(shownSource), sameText = sameSource && hint.text.equals(shownText);
        shownSource = top.getKey(); shownText = hint.text;
        if (!sameSource || hint.flash && !sameText) return Optional.of(hint.text);
        return refresh && !hint.flash ? Optional.of(hint.text) : Optional.empty();
    }

    private Optional<Map.Entry<String, Hint>> top(long now) {
        held.entrySet().removeIf(entry -> {
            var line = entry.getValue();
            if (line.covered.getAsBoolean()) return false;
            hints.put(entry.getKey(), new Hint(line.priority, line.text, now + line.leaseMillis, false));
            return true;
        });
        hints.values().removeIf(h -> h.expires <= now);
        return hints.entrySet().stream().sorted(java.util.Comparator
                .<Map.Entry<String, Hint>, Priority>comparing(e -> e.getValue().priority).reversed()
                .thenComparing(Map.Entry::getKey)).findFirst();
    }
}
