package dev.rushorrot.dialog;

import dev.rushorrot.core.text.RichText;
import dev.rushorrot.disguise.MonsterSkin;
import dev.rushorrot.lobby.CampKit;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.revival.RevivalTotems;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.AtlasIds;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.objects.AtlasSprite;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;

/**
 * Core's {@link RichText} drawn in a native dialog: a paragraph as a text body, or an item body with the paragraph beside
 * its icon; a divider as a faint rule; words in their looks, inline items from the client's item atlas and heads as
 * player sprites. Shared by the merchants' talks and the rule book.
 */
public final class RichDialogText {
    private static final int RULE_SPACES = 40;
    private static final int RULE_COLOR = 0xA48BC8;
    /** What the item beside a paragraph and its gap take of the dialog's width. */
    private static final int BESIDE = 18;

    private RichDialogText() {}

    public static DialogBody element(RichText.Block block, int width, HolderLookup.Provider registries) {
        return switch (block) {
            case RichText.Divider ignored -> rule(width);
            case RichText.Paragraph paragraph -> paragraph.icon()
                    .<DialogBody>map(icon -> beside(icon, lines(paragraph.lines()), width, registries))
                    .orElseGet(() -> new PlainMessage(lines(paragraph.lines()), width));
        };
    }

    /** A plain horizontal rule, centred in {@code width}: strikethrough spaces in the default font. */
    public static PlainMessage rule(int width) {
        return new PlainMessage(Component.literal(" ".repeat(RULE_SPACES))
                .withStyle(style -> style.withStrikethrough(true).withColor(RULE_COLOR)), width);
    }

    /** {@code icon}'s item with {@code text} beside it, the text box just wide enough for its words. */
    public static ItemBody beside(RichText.Icon icon, Component text, int width, HolderLookup.Provider registries) {
        return new ItemBody(item(icon, registries), Optional.of(DialogText.beside(text, width - BESIDE)), false, icon.currency(), 16, 16);
    }

    /**
     * The item an icon shows. The totem, the coin and the emerald are the camp's own, so hovering one names it as the
     * backpack does; the rest are vanilla items drawn as decoration, their tooltips never shown.
     */
    public static ItemStackTemplate item(RichText.Icon icon, HolderLookup.Provider registries) {
        ItemStack stack = switch (icon) {
            case TOTEM -> RevivalTotems.pictured();
            case MONSTER_COIN -> CampKit.coin(1);
            case EMERALD -> CampKit.emerald(1);
            case ENDER_EYE -> new ItemStack(Items.ENDER_EYE);
            case ZOMBIE_HEAD -> new ItemStack(Items.ZOMBIE_HEAD);
            case CLOCK -> new ItemStack(Items.CLOCK);
            case BONE -> new ItemStack(Items.BONE);
            case BUNDLE -> new ItemStack(Items.BUNDLE);
            case GOLDEN_APPLE -> new ItemStack(Items.GOLDEN_APPLE);
            case ROTTEN_FLESH -> new ItemStack(Items.ROTTEN_FLESH);
            case IRON_SWORD -> new ItemStack(Items.IRON_SWORD);
            case SAND -> new ItemStack(Items.SAND);
            case EXPERIENCE_BOTTLE -> new ItemStack(Items.EXPERIENCE_BOTTLE);
            case SHIELD -> new ItemStack(Items.SHIELD);
            case NETHER_STAR -> new ItemStack(Items.NETHER_STAR);
            case ZOMBIE_SPAWN_EGG -> new ItemStack(Items.ZOMBIE_SPAWN_EGG);
            case OMINOUS_BANNER -> Raid.getOminousBannerInstance(registries.lookupOrThrow(Registries.BANNER_PATTERN));
            case ECHO_SHARD -> new ItemStack(Items.ECHO_SHARD);
            case GOAT_HORN -> new ItemStack(Items.GOAT_HORN);
            case COMPASS -> new ItemStack(Items.COMPASS);
            case LEAD -> new ItemStack(Items.LEAD);
        };
        return ItemStackTemplate.fromNonEmptyStack(stack);
    }

    /**
     * An item drawn inline as a glyph: its own texture from the client's item atlas, through the text component's object
     * contents (the same kind of contents that draws the heads). A monster coin is an amethyst shard. Only an
     * {@link RichText.Icon#inline} icon has one.
     */
    public static MutableComponent sprite(RichText.Icon icon) {
        String texture = switch (icon) {
            case TOTEM -> "totem_of_undying";
            case MONSTER_COIN -> "amethyst_shard";
            case EMERALD -> "emerald";
            case ENDER_EYE -> "ender_eye";
            case CLOCK -> "clock_00";
            case BONE -> "bone";
            case BUNDLE -> "bundle";
            case GOLDEN_APPLE -> "golden_apple";
            case ROTTEN_FLESH -> "rotten_flesh";
            case IRON_SWORD -> "iron_sword";
            case EXPERIENCE_BOTTLE -> "experience_bottle";
            case NETHER_STAR -> "nether_star";
            case ZOMBIE_SPAWN_EGG -> "zombie_spawn_egg";
            case ECHO_SHARD -> "echo_shard";
            case GOAT_HORN -> "goat_horn";
            case LEAD -> "lead";
            case ZOMBIE_HEAD, SAND, SHIELD, OMINOUS_BANNER, COMPASS -> throw new IllegalArgumentException(icon + " has no flat texture");
        };
        return Component.object(new AtlasSprite(AtlasIds.ITEMS, Identifier.withDefaultNamespace("item/" + texture)));
    }

    public static MutableComponent lines(List<RichText.Line> lines) {
        var out = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            for (var span : lines.get(i).spans()) out.append(span(span));
            if (i < lines.size() - 1) out.append(Component.literal("\n"));
        }
        return out;
    }

    private static MutableComponent span(RichText.Span span) {
        return switch (span) {
            case RichText.Item item -> sprite(item.icon());
            case RichText.Face face -> Component.object(new PlayerSprite(MonsterSkin.head(face.head().name().toLowerCase(Locale.ROOT)), true));
            // The totem's name keeps its gold in every look; a key line is gold already.
            case RichText.Words words -> Notices.styled(words.text(), switch (words.look()) {
                case PLAIN -> Style.EMPTY;
                case BOLD -> Style.EMPTY.applyFormat(ChatFormatting.BOLD);
                case GILDED -> Style.EMPTY.applyFormats(ChatFormatting.GOLD, ChatFormatting.BOLD);
                case KEY -> Style.EMPTY.applyFormats(ChatFormatting.GOLD, ChatFormatting.BOLD, ChatFormatting.UNDERLINE);
                case ASIDE -> Style.EMPTY.applyFormats(ChatFormatting.GRAY, ChatFormatting.ITALIC);
                case COIN -> Notices.COIN_STYLE;
                case EMERALD -> Notices.EMERALD_STYLE;
            });
        };
    }
}
