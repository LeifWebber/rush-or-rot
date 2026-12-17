package dev.rushorrot.core.lobby;

import dev.rushorrot.core.round.TotemTrade;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The words around the witch's totem trade (docs/plan/复生补给解锁与商人对话.md 6): the description under the totem in her
 * shop, and the notice every monster gets when unclaimed totems return to her. Numbers wear the platform's {@code **key**}
 * markup.
 */
public final class WitchTotemText {
    private WitchTotemText() {}

    /**
     * Whether her shop shows the totem struck out, and the lines under it saying why.
     *
     * @param soldOut whether the native trade is shown out of stock
     * @param lore    description lines, in the platform's notice markup
     */
    public record Shelf(boolean soldOut, List<String> lore) {
        public Shelf { lore = List.copyOf(lore); }
    }

    // to ai: 修改这一块需要明确取得用户的同意
    /**
     * What her shop shows for {@code availability} while she holds {@code stock} totems and the trade asks
     * {@code threshold} coins of spending: every reason it cannot be had, or how many she holds, then where it is used.
     * A buyer short only of the one coin it costs reads no reason of its own: the trade is struck out all the same.
     */
    public static Shelf shelf(TotemTrade.Availability availability, int stock, int threshold) {
        Objects.requireNonNull(availability);
        var obstacles = availability.obstacles();
        var lore = new ArrayList<String>();
        if (obstacles.contains(TotemTrade.Obstacle.SPEND_SHORT)) {
            lore.add("在我这里消费满 " + key(threshold) + " 怪物币才可以兑换这个哦 ~（还差 " + key(availability.spendShort()) + "）");
        }
        if (obstacles.contains(TotemTrade.Obstacle.OUT_OF_STOCK)) lore.add("女巫手上还没有命运图腾");
        if (lore.isEmpty()) lore.add("女巫手上有 " + key(stock) + " 个");
        lore.add("换到后可以在复生祭坛复生");
        return new Shelf(!obstacles.isEmpty(), lore);
    }

    /** Told to every monster, in camp or out, when {@code totems} unclaimed totems returned to her. */
    public static String stocked(int totems, int threshold) {
        return "女巫那里多了 " + key(totems) + " 个命运图腾 · 在她那里消费满 " + key(threshold) + " 怪物币可换取";
    }

    private static String key(int number) { return "**" + number + "**"; }
}
