package dev.rushorrot.core.record;


/**
 * What the camp shows about one player's standing: how often they won, and whether they hold the reigning title or a
 * fastest-clear record. The visible markers are all derived here, so every surface agrees on who gets what.
 *
 * @param championships rounds this player was established to have won; at least 1 for any title, but a value of 0 beside a
 *                      title is tolerated (damaged data) and counted as 1
 * @param champion      whether they are the reigning champion
 * @param recordHolder  whether they share the top of the fastest-clear board
 */
public record Honour(long championships, boolean champion, boolean recordHolder) {
    /** The glow a player's name or body carries, strongest title first. */
    public enum Glow { NONE, GOLD, AQUA }

    public Honour {
        if (championships < 0) throw new IllegalArgumentException("Negative championships");
    }

    /** Whether this player holds any standing at all: has won, reigns, or holds a record. */
    public boolean any() { return championships >= 1 || champion || recordHolder; }

    /** The reigning champion glows gold even when they also hold a record; a record alone glows aqua. */
    public Glow glow() { return champion ? Glow.GOLD : recordHolder ? Glow.AQUA : Glow.NONE; }

    /** Record holders spark, whether or not they reign. */
    public boolean sparks() { return recordHolder; }

    /** The reigning champion and record holders launch rockets. */
    public boolean rockets() { return champion || recordHolder; }

    /** Any standing earns the elytra. */
    public boolean elytra() { return any(); }

    /** The star before the name: {@code ★} for one win, {@code ★3} for three. Empty without any standing. */
    public String badge() {
        if (!any()) return "";
        long wins = Math.max(1, championships);
        return wins == 1 ? "★" : "★" + wins;
    }
}
