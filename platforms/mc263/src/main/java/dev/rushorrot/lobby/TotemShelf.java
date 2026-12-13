package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Stay;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.notice.Notices;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The wandering trader's totem trade as his shelf shows it to one buyer (docs/plan/流浪商人与绿宝石.md 2.1, 2.2):
 * whether the native trade is struck out, and the description under the totem saying why. Vanilla cannot take a
 * struck-out trade, so a buyer short of emeralds, or who finds no totem in stock, reads the reason instead of trying.
 * The one emerald it costs is left to vanilla: anyone past the threshold holds it.
 *
 * @param soldOut whether the native trade is shown out of stock
 * @param lore    description lines, in {@link Notices} markup
 */
record TotemShelf(boolean soldOut, List<String> lore) {
    TotemShelf {
        lore = List.copyOf(lore);
    }

    /**
     * What the shelf shows for {@code availability} while the trader holds {@code stock} totems and the trade asks
     * {@code threshold} emeralds held; {@code stay} is how the camp's altar is reached, which the last line names.
     */
    static TotemShelf of(TotemTrade.Availability availability, int stock, int threshold, Stay stay) {
        Objects.requireNonNull(availability);
        var obstacles = availability.obstacles();
        var lore = new ArrayList<String>();
        // A totem in hand already: the altar is the only thing left to say.
        if (obstacles.contains(TotemTrade.Obstacle.HOLDS_TOTEM)) return new TotemShelf(true, List.of(HOLDS));
        if (obstacles.contains(TotemTrade.Obstacle.EMERALDS_SHORT)) lore.add(emeraldsShort(threshold, availability.emeraldsShort()));
        if (obstacles.contains(TotemTrade.Obstacle.OUT_OF_STOCK)) lore.add(NO_STOCK);
        if (lore.isEmpty()) lore.add(open(stock));
        lore.add(afterwards(stay));
        return new TotemShelf(!obstacles.isEmpty(), lore);
    }

    static String emeraldsShort(int threshold, int missing) {
        return "身上的绿宝石达到 " + Notices.key(threshold) + " 个才可以兑换这个哦 ~（还差 " + Notices.key(missing) + " 个）";
    }

    static final String NO_STOCK = "流浪商人手上还没有复生图腾";

    static final String HOLDS = "你已经有复生图腾了，去祭坛复生吧";

    static String open(int stock) { return "流浪商人手上有 " + Notices.key(stock) + " 个"; }

    static String afterwards(Stay stay) { return "换到后" + stay.onto("营地祭坛") + "复生"; }
}
