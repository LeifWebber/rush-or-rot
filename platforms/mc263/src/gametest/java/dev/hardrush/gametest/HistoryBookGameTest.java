package dev.hardrush.gametest;

import dev.hardrush.core.api.BookPort;
import dev.hardrush.core.api.OperationResult;
import dev.hardrush.core.api.OperationTag;
import dev.hardrush.core.book.BookPage;
import dev.hardrush.core.book.HistoryBookComposer;
import dev.hardrush.core.book.ReportFacts;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.core.round.RoundResult;
import dev.hardrush.book.BookInventorySaver;
import dev.hardrush.book.WrittenBookPort;
import dev.hardrush.book.BookReader;
import dev.hardrush.player.ProfileJournal;
import dev.hardrush.player.ProfileTagged;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.storage.TagValueOutput;

/** Real server/items/save files. No real client or screenshot is involved. */
public final class HistoryBookGameTest {
    private static final String HOSTILE = "{\"text\":\"x\",\"clickEvent\":{\"action\":\"run_command\",\"command\":\"/op @s\"}}§c";
    /** A player name (at most 64 characters) that would run a command if a book parsed it as a component. */
    private static final String HOSTILE_NAME = "{\"clickEvent\":{\"action\":\"run_command\",\"command\":\"/op @s\"}}§c";

    @GameTest
    public void inventoryBookCanBeReadWithoutOverwritingTheHeldItem(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        var server = test.getLevel().getServer();
        try {
            player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 64));
            player.getInventory().setItem(30, item(test, simpleBook("第 1 轮战报", "战绩"), BookPort.Copy.MANUAL));
            test.assertTrue(!BookReader.open(player, 1), "Empty/unmarked slots cannot invoke book GUI");
            test.assertTrue(BookReader.open(player, 30), "Book outside hotbar opens via native GUI");
            test.assertTrue(WrittenBookPort.isHistoryBook(player.getInventory().getSelectedItem()), "Book is now in the synchronized native hand");
            test.assertValueEqual(player.getInventory().getItem(30).getCount(), 64, "Held stack is swapped, never discarded or overwritten");
            test.assertTrue(player.getInventory().getItem(30).is(Items.EMERALD), "Original item identity preserved");
            test.assertValueEqual(countBooks(player), 1, "Reading neither duplicates nor consumes a book");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    /**
     * A composed report as the vanilla item: names stay literal components with no click and no injected style, links
     * turn pages, every page is within vanilla's size limit and the item survives the item codec unchanged.
     */
    @GameTest
    public void reportPagesKeepNamesLiteralTurnPagesAndRoundTrip(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        for (boolean heads : List.of(true, false)) {
            var book = HistoryBookComposer.compose(hostileReport(30), heads);
            var item = WrittenBookPort.createItem(new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1), book, BookPort.Copy.AUTOMATIC, registries);
            test.assertTrue(item.is(Items.WRITTEN_BOOK) && item.getCount() == 1, "Actual vanilla written-book item");
            test.assertTrue(WrittenBookPort.isHistoryBook(item) && WrittenBookPort.isAutomaticReport(item), "An automatic report is marked as such");
            var content = item.get(DataComponents.WRITTEN_BOOK_CONTENT);
            test.assertTrue(content != null && content.resolved(), "Book is resolved, never resolves player selectors");
            test.assertValueEqual(content.title().raw(), book.title(), "Bounded native title");
            test.assertTrue(book.title().length() <= WrittenBookContent.TITLE_MAX_LENGTH, "Title within the native limit");
            var pages = content.getPages(false);
            test.assertTrue(pages.size() == book.pages().size() && pages.size() <= BookPort.MAX_PAGES, "At most four pages");
            int names = 0, links = 0;
            for (var page : pages) {
                test.assertFalse(WrittenBookPort.tooLong(page, registries), "Every page's flat JSON is within 32767");
                test.assertTrue(page.getStyle().isEmpty(), "The page root carries no style");
                for (var part : page.getSiblings()) {
                    test.assertTrue(part.getSiblings().isEmpty(), "Every part is a leaf");
                    if (!(part.getContents() instanceof PlainTextContents.LiteralContents literal)) continue;
                    var style = part.getStyle();
                    test.assertTrue(style.getInsertion() == null && style.getFont().equals(net.minecraft.network.chat.FontDescription.DEFAULT),
                            "No insertion or font comes with a part");
                    if (style.getClickEvent() != null) {
                        links++;
                        test.assertTrue(style.getClickEvent() instanceof ClickEvent.ChangePage turn && turn.page() >= 1 && turn.page() <= pages.size(),
                                "A link only turns to a page the book has: " + style.getClickEvent());
                    }
                    if (literal.text().contains("{\"clickEvent\"") || literal.text().contains("c lRed")) {
                        names++;
                        test.assertTrue(style.getClickEvent() == null, "A name never clicks");
                        test.assertFalse(literal.text().contains("§"), "A name never carries a formatting code");
                        if (style.getHoverEvent() != null) {
                            var hover = ((HoverEvent.ShowText) style.getHoverEvent()).value();
                            test.assertTrue(hover.getContents() instanceof PlainTextContents.LiteralContents && hover.getSiblings().isEmpty()
                                    && hover.getStyle().isEmpty(), "A tooltip is one plain literal");
                        }
                    }
                }
            }
            test.assertTrue(names > 0, "The hostile names were found as literal text");
            test.assertTrue(links >= 2, "The first page links to the other pages");
            // The stored form: vanilla's own item codec, which restricts every page to its flat JSON limit.
            var ops = registries.createSerializationContext(NbtOps.INSTANCE);
            var encoded = ItemStack.CODEC.encodeStart(ops, item).getOrThrow();
            var decoded = ItemStack.CODEC.parse(ops, encoded).getOrThrow();
            test.assertTrue(ItemStack.isSameItemSameComponents(item, decoded), "The book survives the item codec unchanged");
            // The wire form a client receives: an oversized skin signature must not fail the packet.
            var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
            ItemStack.STREAM_CODEC.encode(buffer, item);
            test.assertTrue(ItemStack.isSameItemSameComponents(item, ItemStack.STREAM_CODEC.decode(buffer)), "The book survives the network codec unchanged");
        }
        var manual = item(test, simpleBook("第 1 轮战报", "战绩"), BookPort.Copy.MANUAL);
        test.assertTrue(WrittenBookPort.isHistoryBook(manual) && !WrittenBookPort.isAutomaticReport(manual), "A desk copy is no automatic report");
        test.assertTrue(!WrittenBookPort.isHistoryBook(new ItemStack(Items.WRITTEN_BOOK)), "Vanilla unmarked book grants no exemption");
        test.succeed();
    }

    @GameTest
    public void fullOfflineStaleAndFailedSaveRetainItemsAndRetryWithoutDuplicates(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        var server = test.getLevel().getServer();
        try {
            var saved = new boolean[]{false};
            var port = new WrittenBookPort(server, (scope, id) -> true, (p, slot, stack, superseded) -> CompletableFuture.completedFuture(saved[0]));
            var scope = new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1);
            var book = simpleBook("第 1 轮战报", "战绩");
            for (int slot = 0; slot < 36; slot++) player.getInventory().setItem(slot, new ItemStack(Items.EMERALD, 64));
            test.assertValueEqual(value(port.deliver(scope, player.getUUID(), book, BookPort.Copy.AUTOMATIC)), BookPort.Delivery.INVENTORY_FULL,
                    "Full inventory retains pending delivery");
            test.assertValueEqual(player.getInventory().getItem(0).getCount(), 64, "Existing stack unchanged");
            test.assertValueEqual(countBooks(player), 0, "Full inventory neither overwrites nor drops book");
            player.getInventory().setItem(5, ItemStack.EMPTY);
            var failed = port.deliver(scope, player.getUUID(), book, BookPort.Copy.AUTOMATIC).toCompletableFuture().join();
            test.assertValueEqual(failed.outcome(), OperationResult.Outcome.RETRYABLE_FAILURE, "Unverified save cannot acknowledge claim");
            test.assertValueEqual(countBooks(player), 1, "Failed save retains one inserted item for retry");
            saved[0] = true;
            test.assertValueEqual(value(port.deliver(scope, player.getUUID(), book, BookPort.Copy.AUTOMATIC)), BookPort.Delivery.DELIVERED,
                    "Identical operation retries save even with inventory now full");
            test.assertValueEqual(countBooks(player), 1, "Retry cannot insert duplicate automatic book");
            var manual = new OperationTag(scope.roundId(), UUID.randomUUID(), 1);
            test.assertValueEqual(value(port.deliver(manual, player.getUUID(), book, BookPort.Copy.MANUAL)), BookPort.Delivery.INVENTORY_FULL,
                    "Fresh manual operation requires another free slot");
            test.assertValueEqual(value(port.deliver(scope, UUID.randomUUID(), book, BookPort.Copy.AUTOMATIC)), BookPort.Delivery.OFFLINE,
                    "Offline target receives nothing");
            var stale = new WrittenBookPort(server, (tag, id) -> false, (p, slot, stack, superseded) -> { throw new AssertionError("Stale must not save"); });
            test.assertValueEqual(stale.deliver(scope, player.getUUID(), book, BookPort.Copy.AUTOMATIC).toCompletableFuture().join().outcome(),
                    OperationResult.Outcome.REJECTED, "Changed scope checked at physical delivery");
            test.assertValueEqual(countBooks(player), 1, "Rejected old callback does not mutate inventory");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    /**
     * Issue 16: three automatic reports in a row leave one, the newest, wherever the older ones were (offhand included),
     * even in a full inventory; desk copies stay; a failed save neither loses the new report nor brings an old one back.
     */
    @GameTest
    public void anAutomaticReportReplacesOlderOnesAndLeavesDeskCopies(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        var server = test.getLevel().getServer();
        try {
            var saved = new boolean[]{true};
            var cleared = new ArrayList<Predicate<ItemStack>>();
            var port = new WrittenBookPort(server, (scope, id) -> true, (p, slot, stack, superseded) -> {
                cleared.add(superseded);
                return CompletableFuture.completedFuture(saved[0]);
            });
            var inventory = player.getInventory();
            var desk = item(test, simpleBook(UUID.randomUUID(), 1, 1, "第 1 轮战报", "战绩"), BookPort.Copy.MANUAL);
            inventory.setItem(3, desk);
            inventory.setItem(Inventory.SLOT_OFFHAND, item(test, simpleBook(UUID.randomUUID(), 1, 1, "第 1 轮战报", "旧"), BookPort.Copy.AUTOMATIC));
            for (int round = 2; round <= 4; round++) {
                var report = simpleBook(UUID.randomUUID(), round, 1, "第 " + round + " 轮战报", "战报");
                test.assertValueEqual(value(port.deliver(new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1), player.getUUID(), report,
                        BookPort.Copy.AUTOMATIC)), BookPort.Delivery.DELIVERED, "Round " + round + " report delivered");
                test.assertValueEqual(countAutomatic(player), 1, "Only one automatic report after round " + round);
                test.assertValueEqual(newestSequence(player), (long) round, "And it is round " + round + "'s");
                test.assertTrue(ItemStack.matches(inventory.getItem(3), desk), "The desk copy stays");
            }
            test.assertTrue(inventory.getItem(Inventory.SLOT_OFFHAND).isEmpty(), "The old report in the offhand went too");
            test.assertTrue(cleared.getLast().test(inventory.getItem(3)) == false, "The saver is told to clear automatic reports only");
            // A desk copy never replaces anything.
            test.assertValueEqual(value(port.deliver(new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1), player.getUUID(),
                    simpleBook(UUID.randomUUID(), 4, 1, "第 4 轮战报", "战绩"), BookPort.Copy.MANUAL)), BookPort.Delivery.DELIVERED, "Desk copy delivered");
            test.assertValueEqual(countAutomatic(player), 1, "A desk copy leaves the automatic report");
            test.assertValueEqual(countBooks(player), 3, "Two desk copies and one report");
            // A full inventory with an old report in it still takes the new one, in that very slot.
            int old = -1;
            for (int slot = 0; slot < 36; slot++) {
                if (WrittenBookPort.isAutomaticReport(inventory.getItem(slot))) old = slot;
                else if (!WrittenBookPort.isHistoryBook(inventory.getItem(slot))) inventory.setItem(slot, new ItemStack(Items.EMERALD, 64));
            }
            test.assertTrue(old >= 0 && inventory.getFreeSlot() < 0, "Full but for books");
            saved[0] = false;
            var retry = new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1);
            var fifth = simpleBook(UUID.randomUUID(), 5, 1, "第 5 轮战报", "战报");
            test.assertValueEqual(port.deliver(retry, player.getUUID(), fifth, BookPort.Copy.AUTOMATIC).toCompletableFuture().join().outcome(),
                    OperationResult.Outcome.RETRYABLE_FAILURE, "An unsaved replacement stays pending");
            test.assertValueEqual(countAutomatic(player), 1, "Neither lost nor doubled while pending");
            test.assertValueEqual(newestSequence(player), 5L, "The new report already holds the slot");
            test.assertTrue(WrittenBookPort.isAutomaticReport(inventory.getItem(old)), "In the old report's slot");
            saved[0] = true;
            test.assertValueEqual(value(port.deliver(retry, player.getUUID(), fifth, BookPort.Copy.AUTOMATIC)), BookPort.Delivery.DELIVERED,
                    "The same operation saves on retry");
            test.assertValueEqual(countAutomatic(player), 1, "Still one after the retry");
            test.assertValueEqual(countBooks(player), 3, "Desk copies untouched throughout");
            // Without an old report to replace, a full inventory refuses.
            inventory.setItem(old, new ItemStack(Items.EMERALD, 64));
            test.assertValueEqual(value(port.deliver(new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1), player.getUUID(),
                    simpleBook(UUID.randomUUID(), 6, 1, "第 6 轮战报", "战报"), BookPort.Copy.AUTOMATIC)), BookPort.Delivery.INVENTORY_FULL,
                    "No old report, no room");
            test.assertValueEqual(countBooks(player), 2, "Nothing was taken away for a refused delivery");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    /**
     * A desk copy whose save failed stays where it was put, like an automatic one; claiming that round again retries
     * it under the same operation, so the player never ends up with a second copy.
     */
    @GameTest
    public void aDeskCopyWhoseSaveFailedIsRetriedInPlace(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        var server = test.getLevel().getServer();
        try {
            var save = new CompletableFuture[]{CompletableFuture.completedFuture(false)};
            @SuppressWarnings("unchecked")
            var port = new WrittenBookPort(server, (scope, id) -> true, (p, slot, stack, superseded) -> (CompletableFuture<Boolean>) save[0]);
            var book = simpleBook("第 1 轮战报", "战绩");
            // HistoryBookService claims the same round again under the failed copy's operation: the port finds that copy
            // wherever the player moved it and saves it again, never adding a second.
            var operation = new OperationTag(UUID.randomUUID(), UUID.randomUUID(), 1);
            for (int attempt = 0; attempt < 2; attempt++) {
                var failed = port.deliver(operation, player.getUUID(), book, BookPort.Copy.MANUAL).toCompletableFuture().join();
                test.assertValueEqual(failed.outcome(), OperationResult.Outcome.RETRYABLE_FAILURE, "An unsaved desk copy is refused");
                test.assertValueEqual(countBooks(player), 1, "And stays where it is for the retry");
            }
            var inventory = player.getInventory();
            int slot = -1;
            for (int index = 0; index < inventory.getContainerSize(); index++) if (WrittenBookPort.isHistoryBook(inventory.getItem(index))) slot = index;
            var moved = inventory.getItem(slot).copy();
            inventory.setItem(slot, new ItemStack(Items.DIAMOND));
            inventory.setItem(slot + 1, moved);
            save[0] = CompletableFuture.completedFuture(true);
            var saved = port.deliver(operation, player.getUUID(), book, BookPort.Copy.MANUAL).toCompletableFuture().join();
            test.assertValueEqual(saved.value().orElseThrow(), BookPort.Delivery.DELIVERED, "The retry saves the copy it finds");
            test.assertTrue(inventory.getItem(slot).is(Items.DIAMOND), "What took the slot stays");
            test.assertValueEqual(countBooks(player), 1, "Still one copy, moved or not");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    /**
     * A schema-6 book that reached the inventory but was never acknowledged has the operation the migrated claim derives
     * again, yet no automatic marker or round sequence: the retry finds it instead of adding another, and it becomes the
     * report, which an older automatic report then gives way to.
     */
    @GameTest
    public void anUnacknowledgedSchemaSixBookIsFoundAgainByItsOperation(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        var server = test.getLevel().getServer();
        try {
            var port = new WrittenBookPort(server, (scope, id) -> true, (p, slot, stack, superseded) -> CompletableFuture.completedFuture(true));
            var inventory = player.getInventory();
            var book = simpleBook(UUID.randomUUID(), 3, 1, "第 3 轮战报", "战报");
            var claim = new dev.hardrush.core.record.BookClaim(player.getUUID(), book.roundId(), 1, false);
            var scope = new OperationTag(UUID.randomUUID(), dev.hardrush.core.book.HistoryBookService.automaticOperationId(claim), 1);
            var legacy = WrittenBookPort.createItem(scope, book, BookPort.Copy.MANUAL, test.getLevel().registryAccess());
            var data = legacy.get(DataComponents.CUSTOM_DATA).copyTag();
            data.remove("hardrush_book_sequence");
            data.putInt("hardrush_book_volume", 1);
            legacy.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(data));
            inventory.setItem(7, legacy);
            inventory.setItem(2, item(test, simpleBook(UUID.randomUUID(), 2, 1, "第 2 轮战报", "旧"), BookPort.Copy.AUTOMATIC));
            test.assertValueEqual(value(port.deliver(scope, player.getUUID(), book, BookPort.Copy.AUTOMATIC)), BookPort.Delivery.DELIVERED,
                    "The retry acknowledges the book already there");
            test.assertValueEqual(countBooks(player), 1, "No second copy was added and the older report gave way");
            test.assertTrue(WrittenBookPort.isAutomaticReport(inventory.getItem(7)), "The schema-6 book became the report, in its slot");
            test.assertValueEqual(newestSequence(player), 3L, "Round 3's");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    @GameTest
    public void nativePlayerSaveIsReadBackAndMismatchCannotAcknowledge(GameTestHelper test) throws Exception {
        var player = test.makeMockServerPlayerInLevel();
        var server = test.getLevel().getServer();
        var temporary = Files.createTempDirectory("hardrush-book-readback-");
        try {
            ((ProfileTagged) player).hardrush$generation(new ProfileJournal.Generation(UUID.randomUUID(), 123));
            player.getInventory().setItem(0, item(test, simpleBook("第 1 轮战报", "战绩"), BookPort.Copy.AUTOMATIC));
            var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.saveWithoutId(output);
            var expected = output.buildResult();
            var file = temporary.resolve("inventory.dat");
            test.assertTrue(!BookInventorySaver.matchesSavedInventory(file, expected), "Missing save rejected");
            NbtIo.writeCompressed(expected, file);
            test.assertTrue(BookInventorySaver.matchesSavedInventory(file, expected), "Exact inventory/generation readback verified");
            var changed = expected.copy(); changed.putString("hardrush_round_id", UUID.randomUUID().toString());
            test.assertTrue(!BookInventorySaver.matchesSavedInventory(file, changed), "Another generation cannot acknowledge delivery");
            player.getInventory().setItem(1, new ItemStack(Items.DIAMOND));
            var second = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.saveWithoutId(second);
            test.assertTrue(!BookInventorySaver.matchesSavedInventory(file, second.buildResult()), "Old inventory cannot acknowledge changed item state");
            player.getInventory().setItem(1, ItemStack.EMPTY);
            player.getInventory().setItem(Inventory.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
            var third = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.saveWithoutId(third);
            test.assertTrue(!BookInventorySaver.matchesSavedInventory(file, third.buildResult()), "The offhand is part of what must be saved");
            player.getInventory().setItem(Inventory.SLOT_OFFHAND, ItemStack.EMPTY);
            test.assertTrue(new BookInventorySaver(server).save(player, 0, player.getInventory().getItem(0), WrittenBookPort::isAutomaticReport)
                            .toCompletableFuture().join(), "Actual native PlayerList save and bounded on-disk inventory readback");
        } finally {
            server.getPlayerList().remove(player);
            Files.deleteIfExists(temporary.resolve("inventory.dat")); Files.deleteIfExists(temporary);
        }
        test.succeed();
    }

    /** A one-line book for tests that only need a marked written book. */
    public static BookPort.Book simpleBook(String title, String text) { return simpleBook(UUID.randomUUID(), 1, 1, title, text); }

    public static BookPort.Book simpleBook(UUID round, long sequence, int edition, String title, String text) {
        return new BookPort.Book(round, sequence, edition, title, "HardRush",
                List.of(new BookPage(new BookPage.Line(new BookPage.Text(text, BookPage.Tone.PLAIN)))));
    }

    private static ItemStack item(GameTestHelper test, BookPort.Book book, BookPort.Copy copy) {
        return WrittenBookPort.createItem(new OperationTag(book.roundId(), UUID.randomUUID(), 1), book, copy, test.getLevel().registryAccess());
    }

    /** A completed round with hostile names and the largest skins a record keeps, from {@code size} participants. */
    private static ReportFacts hostileReport(int size) {
        var skin = new PlayerSkin("A".repeat(PlayerSkin.MAX_BYTES - 1) + "=", "B".repeat(PlayerSkin.MAX_BYTES));
        var names = List.of(HOSTILE_NAME, "§c§lRed", "很长很长很长很长很长很长很长很长的中文名字", "ＦＵＬＬＷＩＤＴＨ", "Steve");
        var winner = UUID.randomUUID();
        var roster = new ArrayList<ParticipantRecord>();
        for (int i = 0; i < size; i++) {
            UUID id = i == 0 ? winner : UUID.randomUUID();
            roster.add(new ParticipantRecord(id, names.get(i % names.size()), 0, 600_000_000_000L + i, i % 3, i % 3, 7,
                    i % 4 == 0 ? 900_000_000_000L + i : null, ParticipantRole.HUMAN_ACTIVE, Set.of(), skin,
                    i % 5, i % 5 == 0 ? null : 10L, i % 3 == 0 ? null : 20L, 0, null));
        }
        var round = new RoundHistory(UUID.randomUUID(), 42, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.COMPLETED, winner, "FIRST_DRAGON_HUMAN_FINAL_HIT"), 2_232_084_000_000L, false, true, 2, Set.of());
        return new ReportFacts(round, roster, List.of(new LeaderboardEntry(1, winner, HOSTILE_NAME, skin, round)), true, winner, Optional.empty());
    }

    private static BookPort.Delivery value(java.util.concurrent.CompletionStage<OperationResult<BookPort.Delivery>> result) {
        return result.toCompletableFuture().join().value().orElseThrow();
    }

    private static int countBooks(ServerPlayer player) {
        int count = 0;
        for (int index = 0; index < player.getInventory().getContainerSize(); index++) {
            if (WrittenBookPort.isHistoryBook(player.getInventory().getItem(index))) count++;
        }
        return count;
    }

    private static int countAutomatic(ServerPlayer player) {
        int count = 0;
        for (int index = 0; index < player.getInventory().getContainerSize(); index++) {
            if (WrittenBookPort.isAutomaticReport(player.getInventory().getItem(index))) count++;
        }
        return count;
    }

    private static long newestSequence(ServerPlayer player) {
        var stacks = new ArrayList<ItemStack>();
        for (int index = 0; index < player.getInventory().getContainerSize(); index++) stacks.add(player.getInventory().getItem(index));
        return WrittenBookPort.newestAutomaticReport(stacks)
                .map(stack -> stack.get(DataComponents.CUSTOM_DATA).copyTag().getLongOr("hardrush_book_sequence", 0)).orElse(0L);
    }
}
