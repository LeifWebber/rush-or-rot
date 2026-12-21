package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.RuleBookText;
import dev.rushorrot.core.text.RichText;
import dev.rushorrot.revival.RevivalTotems;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.ObjectContents;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.world.item.Items;

/**
 * The rule lectern's journal (docs/plan/规则书改版.md) crosses the native dialog codec intact, page by page: every item
 * an entry stands beside, every inline icon, and buttons that lead to the pages they name. How it looks on a real client
 * is a manual check.
 */
public final class RuleBookGameTest {
    @GameTest(maxTicks = 20)
    public void everyPageSurvivesTheNativeDialogCodecAndLeadsWhereItSays(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var chapters = RuleBookText.CHAPTERS;
        var contents = RuleBook.contents();
        roundTrip(test, contents, "The contents");
        test.assertValueEqual(actions(contents), Stream.iterate(0, i -> i + 1).limit(chapters.size()).map(i -> "chapter/" + i).toList(),
                "The contents open every chapter in order");
        test.assertValueEqual(sprites(contents.actions().stream().map(button -> button.button().label())), (long) chapters.size(),
                "Each chapter's button has its icon");
        for (int i = 0; i < chapters.size(); i++) {
            var chapter = chapters.get(i);
            var page = RuleBook.chapter(i, registries);
            roundTrip(test, page, chapter.title());
            test.assertTrue(page.common().title().getString().endsWith(" " + chapter.title())
                    && sprites(Stream.of(page.common().title())) == 1, "The title is the chapter's, after its icon");
            var expected = new ArrayList<String>();
            if (i > 0) expected.add("chapter/" + (i - 1));
            expected.add("contents");
            if (i < chapters.size() - 1) expected.add("chapter/" + (i + 1));
            test.assertValueEqual(actions(page), expected, chapter.title() + " turns to its neighbours and the contents");
            test.assertValueEqual(page.common().afterAction(), DialogAction.NONE, chapter.title() + " stays until the server answers");
            var items = page.common().body().stream().filter(ItemBody.class::isInstance).map(ItemBody.class::cast).toList();
            test.assertValueEqual(items.size(), chapter.entries().size(), chapter.title() + " shows each entry beside its item");
            long inline = chapter.entries().stream().flatMap(entry -> entry.lines().stream()).flatMap(line -> line.spans().stream())
                    .filter(RichText.Item.class::isInstance).count();
            test.assertValueEqual(sprites(items.stream().map(item -> item.description().orElseThrow().contents())), inline,
                    chapter.title() + " draws every inline icon");
            for (var item : items) {
                // Only the camp's own totem, coin and emerald tell what they are; decoration never names a vanilla item.
                boolean totem = item.item().create().is(Items.TOTEM_OF_UNDYING);
                test.assertValueEqual(item.showTooltip(), totem, chapter.title() + ": only the totem's tooltip shows");
                if (totem) test.assertValueEqual(item.item().create().get(DataComponents.CUSTOM_NAME), RevivalTotems.pictured().get(DataComponents.CUSTOM_NAME),
                        "The totem is the camp's own");
            }
        }
        test.succeed();
    }

    private static void roundTrip(GameTestHelper test, MultiActionDialog sent, String what) {
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
        try {
            ClientboundShowDialogPacket.STREAM_CODEC.encode(bytes, new ClientboundShowDialogPacket(Holder.direct(sent)));
            test.assertValueEqual(ClientboundShowDialogPacket.STREAM_CODEC.decode(bytes).dialog().value(), sent, what + " decodes as sent");
        } finally { bytes.release(); }
    }

    /** What each button asks the server for, after the rule book's prefix. */
    private static List<String> actions(MultiActionDialog dialog) {
        return dialog.actions().stream().map(button -> {
            var click = (ClickEvent.Custom) ((StaticAction) button.action().orElseThrow()).value();
            return click.id().getPath().substring(RuleBook.ACTIONS.length() + 1);
        }).toList();
    }

    private static long sprites(Stream<Component> texts) {
        return texts.flatMap(RuleBookGameTest::flatten).filter(part -> part.getContents() instanceof ObjectContents).count();
    }

    private static Stream<Component> flatten(Component component) {
        return Stream.concat(Stream.of(component), component.getSiblings().stream().flatMap(RuleBookGameTest::flatten));
    }

}
