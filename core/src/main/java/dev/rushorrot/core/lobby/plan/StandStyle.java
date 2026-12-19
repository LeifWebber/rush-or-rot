package dev.rushorrot.core.lobby.plan;

import dev.rushorrot.core.record.FinisherLook;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * How one person stand shows its person (design 自定义假人 2): how it looks at people, whether it can be hit, its pose
 * and what it wears. Kept per stand of {@link CreditStands#STYLED_FUNCTIONS}, on its marker in a draft and in
 * {@link LobbyPlan#standStyles} in a pack; a stand without one is {@link #DEFAULT}.
 *
 * @param gear exactly {@link #SLOTS} item texts in {@link FinisherLook#equipment}'s order and encoding (head, chest,
 *             legs, feet, main hand, off hand), opaque to core; an empty slot is {@code null}. Each at most
 *             {@link FinisherLook#MAX_ITEM_BYTES} UTF-8 bytes, else the constructor refuses it: readers of untrusted
 *             data empty such a slot first ({@link #fits}).
 */
public record StandStyle(StandLook look, boolean hittable, StandPose pose, List<String> gear) {
    public static final int SLOTS = FinisherLook.SLOTS;
    /** Indices into {@link #gear}. */
    public static final int HEAD = 0, CHEST = 1, LEGS = 2, FEET = 3, MAIN_HAND = 4, OFF_HAND = 5;
    /** Nothing worn. */
    public static final List<String> NO_GEAR = Collections.nCopies(SLOTS, null);
    /** What a stand without settings does: turns head and body, can be hit, stands, wears nothing extra. */
    public static final StandStyle DEFAULT = new StandStyle(StandLook.BODY, true, StandPose.STANDING, NO_GEAR);

    public StandStyle {
        Objects.requireNonNull(look, "look");
        Objects.requireNonNull(pose, "pose");
        if (gear == null) gear = NO_GEAR;
        if (gear.size() != SLOTS) throw new IllegalArgumentException("A stand's gear has exactly six slots");
        var slots = new ArrayList<String>(SLOTS);
        for (var item : gear) {
            if (item != null && !item.isEmpty() && !fits(item)) throw new IllegalArgumentException("Stand item text too long");
            slots.add(item == null || item.isEmpty() ? null : item);
        }
        gear = Collections.unmodifiableList(slots);
    }

    /** Whether {@code item} is short enough to keep as one slot of {@link #gear}. */
    public static boolean fits(String item) {
        return item != null && item.getBytes(StandardCharsets.UTF_8).length <= FinisherLook.MAX_ITEM_BYTES;
    }

    /** How the stand really looks at people: {@link StandLook#STILL} whenever its pose is not {@link StandPose#upright}. */
    public StandLook effectiveLook() { return pose.upright() ? look : StandLook.STILL; }

    /** Whether nothing differs from {@link #DEFAULT}: such a style need not be kept. */
    public boolean isDefault() { return equals(DEFAULT); }

    /** Whether any slot holds an item. */
    public boolean wearsAnything() { return gear.stream().anyMatch(Objects::nonNull); }

    public StandStyle withLook(StandLook look) { return new StandStyle(look, hittable, pose, gear); }
    public StandStyle withHittable(boolean hittable) { return new StandStyle(look, hittable, pose, gear); }
    public StandStyle withPose(StandPose pose) { return new StandStyle(look, hittable, pose, gear); }
    public StandStyle withGear(List<String> gear) { return new StandStyle(look, hittable, pose, gear); }

    /** {@code slot} (one of {@link #HEAD}..{@link #OFF_HAND}) holding {@code item}, null to empty it. */
    public StandStyle withSlot(int slot, String item) {
        var changed = new ArrayList<>(gear);
        changed.set(slot, item);
        return withGear(changed);
    }

    /**
     * {@code worn} (six slots as in {@link #gear}) put on, except the main hand, which keeps what it holds: the
     * authors' stands hold their book there (design 2.4).
     */
    public StandStyle withGearBesidesMainHand(List<String> worn) {
        if (worn.size() != SLOTS) throw new IllegalArgumentException("A stand's gear has exactly six slots");
        var changed = new ArrayList<>(worn);
        changed.set(MAIN_HAND, gear.get(MAIN_HAND));
        return withGear(changed);
    }
}
