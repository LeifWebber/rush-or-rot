package dev.rushorrot.dialog;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import net.minecraft.data.AtlasIds;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.objects.AtlasSprite;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.component.ResolvableProfile;
import org.junit.jupiter.api.Test;

/** A dialog item's description stays next to the item: its box is sized to the words, not the dialog. */
class DialogTextTest {
    @Test
    void asciiTakesTheDefaultFontsAdvances() {
        // x 6, space 4, 6 and 8 each 6: what 「x 68」 beside a payout takes.
        assertEquals(22, DialogText.width(Component.literal("x 68")));
        assertEquals(2 + 3 + 4 + 5 + 7, DialogText.width(Component.literal("il[k@")));
    }

    @Test
    void otherCharactersAreCountedAtTheWidestUnifontGlyph() {
        assertEquals(5 * 9, DialogText.width(Component.literal("众所周知，")));
    }

    @Test
    void boldAddsOneAGlyph() {
        assertEquals(22 + 4, DialogText.width(Component.literal("x 68").withStyle(style -> style.withBold(true))));
    }

    @Test
    void inlineSpritesAreEightWide() {
        var coin = Component.object(new AtlasSprite(AtlasIds.ITEMS, Identifier.withDefaultNamespace("item/amethyst_shard")));
        var head = Component.object(new PlayerSprite(ResolvableProfile.createUnresolved(UUID.randomUUID()), true));
        assertEquals(8 + 4 + 8, DialogText.width(Component.empty().append(coin).append(" ").append(head)));
    }

    @Test
    void theWidestLineSetsTheWidth() {
        var text = Component.literal("ab\n").append(Component.literal("abcd")).append("\nabc");
        assertEquals(4 * 6, DialogText.width(text));
    }

    @Test
    void theBoxFitsTheWordsWithTheWidgetsPadding() {
        assertEquals(22 + 8, DialogText.beside(Component.literal("x 68"), 282).width());
        assertEquals(40, DialogText.beside(Component.literal("a".repeat(100)), 40).width());
    }
}
