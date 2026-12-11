package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.FloodFill;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Resolved floors (floods, boxes with materials) by marker, so the workshop's light check and its marker view search a
 * marker's floor once per round between them rather than each on its own. A result holds for the marker as long as it
 * stays on the same cell with the same spec in the same area, and only until the round of {@code period} ticks it was
 * resolved in ends: a block changed under a floor shows within one round. Results of earlier rounds are dropped as the
 * next one begins, so markers removed meanwhile leave nothing behind.
 */
public final class FloorCache {
    /** {@code partial}: part of what the floor could reach was not loaded, so the floor may be missing cells. */
    public record Floor(FloodFill.Result result, boolean partial) {}

    private record Entry(Cell marker, MarkerSpec spec, Box area, Floor floor) {}

    private final int period;
    private final Map<UUID, Entry> entries = new HashMap<>();
    private long round = Long.MIN_VALUE;

    public FloorCache(int period) {
        if (period <= 0) throw new IllegalArgumentException("period must be positive: " + period);
        this.period = period;
    }

    /** The floor of marker {@code id}, resolved by {@code resolve} unless this round already has it. */
    public Floor get(UUID id, Cell marker, MarkerSpec spec, Box area, long tick, Supplier<Floor> resolve) {
        enter(tick);
        var entry = entries.get(id);
        if (entry != null && entry.marker.equals(marker) && entry.spec.equals(spec) && entry.area.equals(area)) return entry.floor;
        var floor = resolve.get();
        entries.put(id, new Entry(marker, spec, area, floor));
        return floor;
    }

    /** Records a floor resolved elsewhere (a publish scan spreading its searches over ticks). */
    public void put(UUID id, Cell marker, MarkerSpec spec, Box area, long tick, Floor floor) {
        enter(tick);
        entries.put(id, new Entry(marker, spec, area, floor));
    }

    /** Forgets every floor: the next {@link #get} of each resolves it again. */
    public void clear() { entries.clear(); }

    int size() { return entries.size(); }

    private void enter(long tick) {
        long now = Math.floorDiv(tick, period);
        if (now == round) return;
        round = now;
        entries.clear();
    }
}
