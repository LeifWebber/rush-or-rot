package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.disguise.mixin.SharedFlagsAccessor;
import dev.rushorrot.record.ItemLooks;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * How a person stand's statue is dressed and posed (design 自定义假人 2.3, 2.4): what its style has it wear, a book in
 * its hand where its source gives it one, and its pose.
 */
final class PersonBodies {
    private PersonBodies() {}

    /** A written book's author line: vanilla has no hard cap, a player name's length reads well. */
    static final int BOOK_AUTHOR = 16;
    /** The shared flag a vanilla client draws a gliding body by ({@code LivingEntity.isFallFlying}). */
    private static final int GLIDING_FLAG = 7;

    /**
     * One stack per {@link CampMannequins#SLOTS} slot: {@code style}'s gear read back as {@link ItemLooks} wrote it and
     * kept to its appearance ({@link ItemLooks#display}), an unreadable one an empty slot; {@code book}, when not null,
     * in the main hand whatever the style says (an author keeps their book, design 2.4).
     */
    static List<ItemStack> gear(StandStyle style, ItemStack book, HolderLookup.Provider registries) {
        var out = new ArrayList<ItemStack>(StandStyle.SLOTS);
        for (int i = 0; i < StandStyle.SLOTS; i++) {
            var worn = ItemLooks.decode(style.gear().get(i), registries);
            out.add(worn.isEmpty() ? ItemStack.EMPTY : ItemLooks.display(worn));
        }
        if (book != null) out.set(StandStyle.MAIN_HAND, book);
        return List.copyOf(out);
    }

    /** Vanilla's pose for {@code pose}, one of {@code Mannequin}'s valid ones; crouching for a standing one whose person sneaks. */
    static Pose pose(StandPose pose, boolean crouching) {
        return switch (pose) {
            case STANDING -> crouching ? Pose.CROUCHING : Pose.STANDING;
            case CROUCHING -> Pose.CROUCHING;
            case SWIMMING -> Pose.SWIMMING;
            case GLIDING -> Pose.FALL_FLYING;
            case SLEEPING -> Pose.SLEEPING;
        };
    }

    /**
     * Puts {@code model} in {@code pose}. A gliding one also gets the gliding flag: vanilla's client draws a body
     * gliding by that flag ({@code HumanoidMobRenderer.extractHumanoidRenderState}), and a mannequin with the pose alone
     * lies flat like a swimmer ({@code Mannequin.isVisuallySwimming}). Nothing on the client clears the flag of an
     * entity it does not move itself ({@code LivingEntity.updateFallFlying} only does so on the server).
     */
    static void pose(Mannequin model, Pose pose) {
        model.setPose(pose);
        var flags = SharedFlagsAccessor.ror$sharedFlags();
        byte now = model.getEntityData().get(flags);
        byte next = (byte) (pose == Pose.FALL_FLYING ? now | 1 << GLIDING_FLAG : now & ~(1 << GLIDING_FLAG));
        if (next != now) model.getEntityData().set(flags, next);
    }

    /** A written book titled with {@code title} and signed by {@code author}, cut to what vanilla holds; no pages. */
    static ItemStack book(String title, String author) {
        var stack = new ItemStack(Items.WRITTEN_BOOK);
        stack.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(cut(title, WrittenBookContent.TITLE_MAX_LENGTH)),
                firstCodePoints(author, BOOK_AUTHOR), 0, List.of(), true));
        return stack;
    }

    /** A book and quill shimmering like the author's written book, which vanilla gives the shimmer of its own. */
    static ItemStack quill() {
        var stack = new ItemStack(Items.WRITABLE_BOOK);
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /** At most {@code max} UTF-16 units of {@code text}, never splitting a code point. */
    static String cut(String text, int max) {
        if (text.length() <= max) return text;
        int end = max;
        if (Character.isLowSurrogate(text.charAt(end)) && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    /** At most {@code max} code points of {@code text}. */
    static String firstCodePoints(String text, int max) {
        int count = text.codePointCount(0, text.length());
        return count <= max ? text : text.substring(0, text.offsetByCodePoints(0, max));
    }
}
