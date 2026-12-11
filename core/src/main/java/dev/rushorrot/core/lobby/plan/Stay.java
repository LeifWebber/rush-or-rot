package dev.rushorrot.core.lobby.plan;

import java.util.Objects;

/**
 * How a player is at a function that takes both zones and seats (the revival altar, the assembly): the verb the camp's
 * texts use for it. It follows the plan's shape, so a text never tells someone to stand on an altar that is a bed.
 * Every such wording lives here; texts take a {@code Stay} and never switch on it themselves.
 */
public enum Stay {
    /** Zones only: players stand in them. */
    STAND,
    /** Beds only. */
    LIE,
    /** Rideable seats only: cushions, boats, minecarts. */
    SIT,
    /** A mix of shapes, or no plan to read: neither "stand" nor "lie" is right, only that one stays put. */
    ANY;

    /**
     * What {@code function} is made of in {@code plan}. An empty floor counts for nothing, as in {@link LobbyPlan#anchors};
     * a function bound to nothing at all reads as {@link #ANY}.
     */
    public static Stay of(LobbyPlan plan, LobbyFunction function) {
        Objects.requireNonNull(plan);
        boolean zones = plan.zones(function).stream().anyMatch(zone -> !(zone instanceof Zone.Floor floor && floor.isEmpty()));
        boolean beds = plan.seats(function).stream().anyMatch(seat -> seat.kind() == Seat.Kind.BED);
        boolean rides = plan.seats(function).stream().anyMatch(seat -> seat.kind() == Seat.Kind.RIDE);
        if (zones && !beds && !rides) return STAND;
        if (!zones && beds && !rides) return LIE;
        if (!zones && !beds && rides) return SIT;
        return ANY;
    }

    /** Getting to {@code place} and staying a while, without a length of time: "站上祭坛", "躺上祭坛的床". */
    public String onto(String place) {
        return switch (this) {
            case STAND -> "站上" + place;
            case LIE -> "躺上" + place + "的床";
            case SIT -> "坐上" + place + "的席位";
            case ANY -> "到" + place + "待够时间";
        };
    }

    /** Staying {@code duration} at {@code place}: "站上祭坛 4 秒", "在祭坛待满 4 秒". */
    public String onto(String place, String duration) {
        return switch (this) {
            case ANY -> "在" + place + "待满 " + duration;
            default -> onto(place) + " " + duration;
        };
    }

    /** The same inside a sentence that already names the place's surroundings: "在集结区站 4 秒", "躺上集结区的床 4 秒". */
    public String within(String place, String duration) {
        return this == STAND ? "在" + place + "站 " + duration : onto(place, duration);
    }
}
