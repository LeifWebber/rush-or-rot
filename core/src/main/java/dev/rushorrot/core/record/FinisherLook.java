package dev.rushorrot.core.record;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * How the player who killed the round's first dragon looked at that blow. Item texts are opaque to core and storage: the
 * platform encodes and decodes them.
 *
 * @param equipment exactly {@link #SLOTS} entries in the order head, chest, legs, feet, main hand, off hand; an empty
 *                  slot is {@code null}
 * @param killItem  the item that dealt the blow, {@code null} when unknown
 */
public record FinisherLook(UUID playerId, List<String> equipment, String killItem) {
    public static final int SLOTS = 6;
    /** The most UTF-8 bytes of one item text. */
    public static final int MAX_ITEM_BYTES = 65_536;

    public FinisherLook {
        Objects.requireNonNull(playerId); Objects.requireNonNull(equipment);
        if (equipment.size() != SLOTS) throw new IllegalArgumentException("A finisher look has exactly six slots");
        var slots = new ArrayList<String>(SLOTS);
        for (String item : equipment) slots.add(item == null || item.isEmpty() ? null : checked(item));
        equipment = Collections.unmodifiableList(slots);
        killItem = killItem == null || killItem.isEmpty() ? null : checked(killItem);
    }

    private static String checked(String item) {
        if (item.getBytes(StandardCharsets.UTF_8).length > MAX_ITEM_BYTES) throw new IllegalArgumentException("Finisher item text too long");
        return item;
    }
}
