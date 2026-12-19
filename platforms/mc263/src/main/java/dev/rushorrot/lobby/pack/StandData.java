package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.record.ItemLooks;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * What a person stand's marker remembers about it (design 自定义假人 6.1): its {@link StandStyle} and, on a custom
 * figure's marker, who it shows ({@code who}: nickname, player name, the player found for it and its page; never a
 * skin, which publishing finds) and its {@code detail} line. Kept in the marker armor stand's own custom data, vanilla's
 * {@code data} field ({@link DataComponents#CUSTOM_DATA}; 26.3 {@code Entity.saveWithoutId} stores it under
 * {@code "data"}), under {@link #KEY}, so copying a marker with a structure block or {@code /clone} copies its settings
 * and {@code /data} shows them:
 *
 * <pre>{@code
 * ror_stand: {look: "head", hittable: 0b, pose: "standing", gear: [{id: ...}, {}, {}, {}, {}, {}],
 *             account: "LeifWebber", uuid: "…", name: "小叶", detail: "服主",
 *             page: {text: "…", buttons: [{label: "B 站", url: "https://…"}, {label: "群号", copy: "123"}]}}
 * }</pre>
 *
 * The gear is six vanilla item compounds (an empty one for an empty slot), as an armor stand's own equipment, so the
 * pack's item cleaning applies to it as it is ({@link #sanitize}); it becomes the text {@link StandStyle#gear} holds
 * through {@link ItemLooks}. Reading is lenient, as marker data may come from anywhere: unknown keys are ignored, a
 * value that does not fit falls back to its default, the names and the page are {@link Figure#sanitized}. Read it,
 * change what the builder changed ({@link #withStyle}, {@link #withWho}, {@link #withDetail}), {@link #writeTo} the
 * marker again.
 */
public record StandData(StandStyle style, Credit who, String detail) {
    /** The key in the marker's custom data. */
    public static final String KEY = "ror_stand";
    /** No settings at all: the default style, nobody given. */
    public static final StandData NONE = new StandData(StandStyle.DEFAULT, Figure.NOBODY, "");

    public StandData {
        if (style == null) style = StandStyle.DEFAULT;
        if (who == null) who = Figure.NOBODY;
        if (detail == null) detail = "";
    }

    /** Whether there is nothing to keep: a marker without the key reads as this. */
    public boolean isEmpty() { return equals(NONE); }

    /** Whether the person part says anything: a nickname, a player name, a player, a detail or a page. */
    public boolean givesSomebody() { return !who.equals(Figure.NOBODY) || !detail.isEmpty(); }

    /** The figure this marker's data puts on {@code point}. */
    public Figure figure(Point point) { return new Figure(point, who, detail); }

    public StandData withStyle(StandStyle style) { return new StandData(style, who, detail); }
    public StandData withWho(Credit who) { return new StandData(style, who, detail); }
    public StandData withDetail(String detail) { return new StandData(style, who, detail); }

    // ---- entities ----

    /** What {@code marker} remembers; {@link #NONE} when nothing. */
    public static StandData of(Entity marker) {
        var data = marker.get(DataComponents.CUSTOM_DATA);
        if (data == null || data.isEmpty()) return NONE;
        return fromCustomData(data.copyTag(), marker.registryAccess());
    }

    /**
     * Stores this on {@code marker}, replacing what it remembered; other keys of its custom data stay. Nothing to keep
     * removes the key.
     */
    public void writeTo(Entity marker) {
        var data = marker.get(DataComponents.CUSTOM_DATA);
        var tag = data == null ? new CompoundTag() : data.copyTag();
        if (isEmpty()) tag.remove(KEY);
        else tag.put(KEY, toTag(marker.registryAccess()));
        marker.setComponent(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /** What a saved entity ({@code entity}, as {@code Entity.saveWithoutId} writes one) remembers; {@link #NONE} when nothing. */
    public static StandData fromEntityNbt(CompoundTag entity, RegistryAccess registries) {
        return fromCustomData(entity.getCompoundOrEmpty("data"), registries);
    }

    /** What an entity's custom data ({@code data}) holds under {@link #KEY}. */
    public static StandData fromCustomData(CompoundTag data, RegistryAccess registries) {
        return data.getCompound(KEY).map(tag -> fromTag(tag, registries)).orElse(NONE);
    }

    // ---- the tag ----

    /** Reads {@link #KEY}'s compound leniently (see the class). */
    public static StandData fromTag(CompoundTag tag, RegistryAccess registries) {
        var raw = Raw.read(tag);
        var gear = new ArrayList<String>(StandStyle.SLOTS);
        for (var item : raw.gear) gear.add(text(item, registries));
        return new StandData(raw.style.withGear(gear), raw.who, raw.detail);
    }

    /** {@link #KEY}'s compound for this data. */
    public CompoundTag toTag(RegistryAccess registries) {
        var gear = new ArrayList<CompoundTag>(StandStyle.SLOTS);
        for (var item : style.gear()) gear.add(compound(item, registries));
        return new Raw(style, gear, who, detail).write();
    }

    /**
     * {@link #KEY}'s compound as a pack may carry it: only the fields defined here, read leniently and written again, each
     * item of the gear through {@code item}, the pack's item cleaning. No registries are needed: the gear stays NBT.
     */
    public static CompoundTag sanitize(CompoundTag tag, UnaryOperator<CompoundTag> item) {
        var raw = Raw.read(tag);
        var gear = new ArrayList<CompoundTag>(StandStyle.SLOTS);
        for (var stack : raw.gear) gear.add(stack.isEmpty() ? stack : item.apply(stack));
        return new Raw(raw.style, gear, raw.who, raw.detail).write();
    }

    /** An item compound as {@link StandStyle#gear}'s text; null when empty or unreadable. */
    private static String text(CompoundTag item, RegistryAccess registries) {
        if (item.isEmpty()) return null;
        try {
            var stack = ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), item).result().orElse(ItemStack.EMPTY);
            // What the camp shows, so only what it can send (the person stands go through the same gate).
            var text = ItemLooks.encode(ItemLooks.sendable(stack, registries), registries);
            return StandStyle.fits(text) ? text : null;
        } catch (RuntimeException | StackOverflowError unreadable) {
            return null;
        }
    }

    /** {@link StandStyle#gear}'s text as an item compound; empty for an empty slot or an unreadable text. */
    private static CompoundTag compound(String text, RegistryAccess registries) {
        var stack = ItemLooks.decode(text, registries);
        if (stack.isEmpty()) return new CompoundTag();
        try {
            var encoded = ItemStack.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), stack).result().orElse(null);
            return encoded instanceof CompoundTag c ? c : new CompoundTag();
        } catch (RuntimeException unwritable) {
            return new CompoundTag();
        }
    }

    /** The compound's fields, the gear still NBT. */
    private record Raw(StandStyle style, List<CompoundTag> gear, Credit who, String detail) {
        static Raw read(CompoundTag tag) {
            var style = StandStyle.DEFAULT;
            var look = tag.getString("look").flatMap(StandLook::byId);
            if (look.isPresent()) style = style.withLook(look.get());
            if (tag.get("hittable") instanceof NumericTag hittable) style = style.withHittable(hittable.intValue() != 0);
            var pose = tag.getString("pose").flatMap(StandPose::byId);
            if (pose.isPresent()) style = style.withPose(pose.get());
            var gear = new ArrayList<CompoundTag>(StandStyle.SLOTS);
            var list = tag.getListOrEmpty("gear");
            for (int i = 0; i < StandStyle.SLOTS; i++)
                gear.add(i < list.size() && list.get(i) instanceof CompoundTag item ? item.copy() : new CompoundTag());
            var who = new Credit(tag.getStringOr("name", ""), tag.getString("account").orElse(null), uuid(tag.getStringOr("uuid", "")), null,
                    page(tag.getCompoundOrEmpty("page")));
            return new Raw(style, gear, Figure.sanitized(who), Figure.sanitizedDetail(tag.getStringOr("detail", "")));
        }

        CompoundTag write() {
            var tag = new CompoundTag();
            if (!style.withGear(StandStyle.NO_GEAR).isDefault()) {
                tag.putString("look", style.look().id);
                tag.putBoolean("hittable", style.hittable());
                tag.putString("pose", style.pose().id);
            }
            if (gear.stream().anyMatch(item -> !item.isEmpty())) {
                var list = new ListTag();
                for (var item : gear) list.add(item.copy());
                tag.put("gear", list);
            }
            if (!who.name().isEmpty()) tag.putString("name", who.name());
            if (who.account() != null) tag.putString("account", who.account());
            if (who.id() != null) tag.putString("uuid", who.id().toString());
            if (!detail.isEmpty()) tag.putString("detail", detail);
            if (!who.page().isEmpty()) tag.put("page", page(who.page()));
            return tag;
        }
    }

    /** A page compound; what is missing or of the wrong type is left out, and {@link Figure#sanitized} checks the rest. */
    private static PersonPage page(CompoundTag tag) {
        var buttons = new ArrayList<PageButton>();
        for (var element : tag.getListOrEmpty("buttons")) {
            if (!(element instanceof CompoundTag button)) continue;
            var label = button.getStringOr("label", "");
            var url = button.getString(PageButton.Kind.URL.id);
            var copy = button.getString(PageButton.Kind.COPY.id);
            if (url.isPresent()) buttons.add(PageButton.url(label, url.get()));
            else copy.ifPresent(text -> buttons.add(PageButton.copy(label, text)));
        }
        return new PersonPage(tag.getStringOr("text", ""), buttons);
    }

    private static CompoundTag page(PersonPage page) {
        var tag = new CompoundTag();
        if (!page.text().isEmpty()) tag.putString("text", page.text());
        var buttons = new ListTag();
        for (var button : page.buttons()) {
            var b = new CompoundTag();
            b.putString("label", button.label());
            b.putString(button.kind().id, button.value());
            buttons.add(b);
        }
        if (!buttons.isEmpty()) tag.put("buttons", buttons);
        return tag;
    }

    private static UUID uuid(String text) { return LobbyPlanJson.uuid(text); }
}
