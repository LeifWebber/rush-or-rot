package dev.rushorrot.core.lobby;

import dev.rushorrot.core.round.ParticipantRole;
import java.util.Objects;
import java.util.Optional;

/**
 * Where a player in camp should head next, at most one place at a time (docs/plan/营地去处引导.md 1–2). The camp points
 * the way there until the player arrives; the tips near each facility take over from then on.
 */
public enum CampErrand {
    /** To prepare before the start, or to join mid-round. */
    ASSEMBLY("集结区"),
    /** A camp monster to the courtyard's wall of quarries. */
    HUNT("怪物庭院"),
    /** A totem holder of a round with monster coins, which may only set out again through the altar. */
    ALTAR("复生祭坛");

    /** What the assembly offers the player right now, as the assembly itself judges. */
    public enum Assembly {
        /** Neither preparing nor joining: closed for this player now, or already prepared. */
        CLOSED,
        /** Before the start, not prepared yet. */
        PREPARE,
        /** A mid-round join is open to this player. */
        JOIN
    }

    /**
     * What decides a player's errand.
     *
     * @param role      the player's role in the round, or null for someone who is no participant
     * @param totem     the player holds a revival totem
     * @param coins     the round has monster coins
     * @param departing a sortie this camp monster started is looking for its landing or being committed
     * @param assembly  what the assembly offers the player
     * @param countdown the start countdown is running
     * @param found     the player has come near this camp's assembly since the server started
     */
    public record Situation(ParticipantRole role, boolean totem, boolean coins, boolean departing, Assembly assembly,
                            boolean countdown, boolean found) {
        public Situation { Objects.requireNonNull(assembly); }
    }

    private final String place;

    CampErrand(String place) { this.place = place; }

    /** The place's name as players read it on signs and in the rules. */
    public String place() { return place; }

    /**
     * The errand of a player whose camp body is verified and whose match is not suspended; the platform rules out
     * everyone else (another world, a workshop draft, observing) before asking.
     */
    public static Optional<CampErrand> of(Situation s) {
        if (s.role() == ParticipantRole.MONSTER_LOBBY) {
            if (s.departing()) return Optional.empty();
            return Optional.of(s.totem() && s.coins() ? ALTAR : HUNT);
        }
        return switch (s.assembly()) {
            case CLOSED -> Optional.empty();
            // A countdown is everybody's call; otherwise only whoever has not found the assembly yet is shown it.
            case PREPARE -> s.countdown() || !s.found() ? Optional.of(ASSEMBLY) : Optional.empty();
            case JOIN -> s.found() ? Optional.empty() : Optional.of(ASSEMBLY);
        };
    }

    /**
     * The action bar line while the player is on the way; {@code assembly} words the assembly's, {@code locator} adds
     * where the marker is.
     */
    public String line(Assembly assembly, boolean locator) {
        String what = switch (this) {
            case ASSEMBLY -> assembly == Assembly.JOIN ? " 中途加入" : " 准备";
            case HUNT -> " 追猎";
            case ALTAR -> " 复生";
        };
        return "前往 **" + place + "**" + what + (locator ? " · 看定位栏标记" : "");
    }
}
