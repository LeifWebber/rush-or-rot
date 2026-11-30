package dev.hardrush.revival;

import com.google.common.collect.ImmutableMultimap;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import com.mojang.serialization.JsonOps;
import dev.hardrush.core.round.Bounty;
import dev.hardrush.core.round.Participant;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.core.round.Trophy;
import dev.hardrush.notice.ItemText;
import dev.hardrush.notice.Notices;
import dev.hardrush.world.RoundWorldBundle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The platform's side of a {@link Trophy}: what a dead human's head remembers, encoded for the round's record, and the
 * items built from that record.
 */
public final class TrophyHead {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-trophy");

    /** What a head in the camp is for, on the action bar while held; the camp item's last line says more. */
    public static final String CAMP_USAGE = "复生时自动带走";
    private static final List<String> CAMP_LINES = List.of(CAMP_USAGE + " · 丢出可送给其他怪物");
    private static final List<String> FLOOR_LINES = List.of("营地里的怪物捡起即可获得", "落地 5 分钟无人拾取即作废");

    /** The longest name a profile component can carry to the client; the record allows longer ones. */
    private static final int MAX_PROFILE_NAME = 16;

    private TrophyHead() {}

    /**
     * The head of {@code victim}, a human body that just died in {@code round}; {@code epitaph} is its death message.
     * Texts too long for the record are shortened. Never throws: a death is never lost over a head, so whatever goes
     * wrong is logged and leaves none.
     */
    public static Optional<Trophy> of(ServerPlayer victim, RoundSnapshot round, Component epitaph) {
        try {
            var participant = round.participants().get(victim.getUUID());
            int stars = Bounty.enabled(round.rules())
                    ? Bounty.standing(round.rules(), round.participants(), victim.getUUID()).stars() : 0;
            return Optional.of(new Trophy(UUID.randomUUID(), victim.getUUID(), participant.name(), stars, dimension(victim),
                    round.challengeNanos(), epitaph(victim, participant.name(), epitaph), skin(victim)));
        } catch (RuntimeException error) {
            LOGGER.error("No head for {}", victim.getUUID(), error);
            return Optional.empty();
        }
    }

    /** The death message of a death whose own could not be built or kept. */
    public static Component plainEpitaph(String name) { return Component.literal(name + "阵亡"); }

    private static String dimension(ServerPlayer victim) {
        var dimension = RoundWorldBundle.semanticDimension(victim.level());
        return dimension.equals(Level.NETHER) ? "nether" : dimension.equals(Level.END) ? "end" : "overworld";
    }

    private static String epitaph(ServerPlayer victim, String name, Component message) {
        var ops = victim.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        try {
            var encoded = ComponentSerialization.CODEC.encodeStart(ops, message).result().map(JsonElement::toString).filter(TrophyHead::fits);
            if (encoded.isPresent()) return encoded.get();
        } catch (RuntimeException error) {
            LOGGER.warn("The death message of {} cannot be kept", victim.getUUID(), error);
        }
        return ComponentSerialization.CODEC.encodeStart(ops, plainEpitaph(name)).getOrThrow().toString();
    }

    /** The profile's {@code textures} property as {@code {"value", "signature"}}; empty without one (offline mode). */
    private static String skin(ServerPlayer victim) {
        for (var textures : victim.getGameProfile().properties().get("textures")) {
            var json = new JsonObject();
            json.addProperty("value", textures.value());
            if (textures.hasSignature()) json.addProperty("signature", textures.signature());
            return fits(json.toString()) ? json.toString() : "";
        }
        return "";
    }

    private static boolean fits(String text) { return text.getBytes(StandardCharsets.UTF_8).length <= Trophy.MAX_TEXT_BYTES; }

    /**
     * Gives the body built for {@code life} the heads it revived with, as plain vanilla heads; called once, before its
     * first resume snapshot. What finds no room joins {@code leftovers}, as the revival supplies' overflow does.
     */
    public static void give(ServerPlayer player, Participant life, List<ItemStack> leftovers) {
        for (var trophy : life.trophies().carriedBy(life.lifeSequence())) {
            var head = item(trophy, player.registryAccess());
            player.getInventory().add(head);
            if (!head.isEmpty()) leftovers.add(head);
        }
    }

    /**
     * The head as a possession of the round: a vanilla player head with a name, a description and a skin, and nothing
     * of HardRush's. Its native attribute modifiers stay, so wearing it hides the wearer from the locator bar.
     */
    public static ItemStack item(Trophy trophy, HolderLookup.Provider registries) { return stack(trophy, registries, List.of()); }

    /** The head projected into a camp body's backpack. {@code data} tells the camp which head it stands for. */
    public static ItemStack camp(Trophy trophy, HolderLookup.Provider registries, CompoundTag data) {
        return bound(stack(trophy, registries, CAMP_LINES), data);
    }

    /** The head thrown to the camp's ground. {@code data} tells the camp which transfer it belongs to. */
    public static ItemStack floor(Trophy trophy, HolderLookup.Provider registries, CompoundTag data) {
        return bound(stack(trophy, registries, FLOOR_LINES), data);
    }

    private static ItemStack bound(ItemStack stack, CompoundTag data) {
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        // Without it no armour slot takes the head.
        stack.remove(DataComponents.EQUIPPABLE);
        return stack;
    }

    private static ItemStack stack(Trophy trophy, HolderLookup.Provider registries, List<String> more) {
        var stack = new ItemStack(Items.PLAYER_HEAD);
        stack.set(DataComponents.PROFILE, ResolvableProfile.createResolved(
                new GameProfile(trophy.victim(), StringUtils.left(trophy.victimName(), MAX_PROFILE_NAME), textures(trophy))));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(Notices.plain(trophy.victimName()) + " 的头颅")
                .withStyle(Style.EMPTY.withItalic(false)));
        var lines = new ArrayList<Component>();
        lines.add(inscription(trophy, registries));
        lines.addAll(ItemText.lines(List.of(circumstances(trophy))));
        lines.addAll(ItemText.lines(more));
        stack.set(DataComponents.LORE, new ItemLore(lines));
        return stack;
    }

    private static String circumstances(Trophy trophy) {
        String dimension = switch (trophy.dimension()) {
            case "nether" -> "下界";
            case "end" -> "末地";
            default -> "主世界";
        };
        return (trophy.stars() > 0 ? "★".repeat(trophy.stars()) + " · " : "") + dimension
                + " · 挑战第 " + Notices.clock(trophy.challengeNanos() / 1_000_000);
    }

    /** The death message in the description's plain gray; an unreadable one never costs anyone the head. */
    private static Component inscription(Trophy trophy, HolderLookup.Provider registries) {
        Component message = null;
        try {
            message = ComponentSerialization.CODEC.parse(registries.createSerializationContext(JsonOps.INSTANCE),
                    JsonParser.parseString(trophy.epitaph())).result().<Component>map(TrophyHead::bare).orElse(null);
        } catch (RuntimeException error) {
            LOGGER.warn("The death message of head {} cannot be read", trophy.id(), error);
        }
        return (message == null ? plainEpitaph(trophy.victimName()) : message).copy()
                .withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GRAY));
    }

    /** The text alone, still translated by each client: no part keeps a style, so no click, hover or insertion either. */
    private static MutableComponent bare(Component text) {
        var contents = text.getContents();
        if (contents instanceof TranslatableContents translated) {
            var args = translated.getArgs().clone();
            for (int i = 0; i < args.length; i++) if (args[i] instanceof Component part) args[i] = argument(bare(part));
            contents = new TranslatableContents(translated.getKey(), translated.getFallback(), args);
        }
        var out = MutableComponent.create(contents);
        for (var sibling : text.getSiblings()) out.append(bare(sibling));
        return out;
    }

    /** A plain text argument as saving would leave it, so that a head read back still equals a fresh one. */
    private static Object argument(MutableComponent text) {
        var literal = text.tryCollapseToString();
        return literal != null ? literal : text;
    }

    private static PropertyMap textures(Trophy trophy) {
        if (!trophy.skin().isEmpty()) try {
            var json = JsonParser.parseString(trophy.skin()).getAsJsonObject();
            return new PropertyMap(ImmutableMultimap.of("textures", new Property("textures", json.get("value").getAsString(),
                    json.has("signature") ? json.get("signature").getAsString() : null)));
        } catch (RuntimeException error) {
            LOGGER.warn("The skin of head {} cannot be read", trophy.id(), error);
        }
        return new PropertyMap(ImmutableMultimap.of());
    }
}
