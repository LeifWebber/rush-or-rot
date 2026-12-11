package dev.rushorrot.core.lobby.workshop;

/**
 * How a player holds a workshop role (issue 145). Every source counts, whichever comes first: a 4-level operator is a
 * workshop administrator, a permission plugin can grant either role by node, and the {@link WorkshopRoster} lists the
 * rest. A workshop administrator is always a builder too. A 2-level operator gets nothing from that alone.
 */
public final class WorkshopAccess {
    private WorkshopAccess() {}

    /** Where a role comes from, strongest first; only {@link #ROSTER} can be taken back from the roster pages. */
    public enum Grant {
        /** A real 4-level operator. */
        OPERATOR,
        /** A permission plugin's node ({@code rush_or_rot.workshop.*}). */
        PLUGIN,
        /** A builder because the roster lists them as a workshop administrator. */
        ADMIN_ROSTER,
        /** Listed for this very role. */
        ROSTER,
        NONE;

        public boolean granted() { return this != NONE; }
        /** Removing the roster entry would end the role; anything stronger would bring it straight back. */
        public boolean revocable() { return this == ROSTER; }
    }

    /** What is known about one player. */
    public record Facts(boolean owner, boolean adminNode, boolean buildNode, boolean adminRoster, boolean builderRoster) {}

    public static Grant admin(Facts facts) {
        if (facts.owner()) return Grant.OPERATOR;
        if (facts.adminNode()) return Grant.PLUGIN;
        if (facts.adminRoster()) return Grant.ROSTER;
        return Grant.NONE;
    }

    public static Grant builder(Facts facts) {
        if (facts.owner()) return Grant.OPERATOR;
        if (facts.adminNode() || facts.buildNode()) return Grant.PLUGIN;
        if (facts.adminRoster()) return Grant.ADMIN_ROSTER;
        if (facts.builderRoster()) return Grant.ROSTER;
        return Grant.NONE;
    }

    public static Grant of(WorkshopRoster.Role role, Facts facts) {
        return role == WorkshopRoster.Role.ADMIN ? admin(facts) : builder(facts);
    }
}
