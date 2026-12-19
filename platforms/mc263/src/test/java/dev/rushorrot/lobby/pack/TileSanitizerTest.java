package dev.rushorrot.lobby.pack;

import static dev.rushorrot.lobby.pack.PackFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

final class TileSanitizerTest {
    @Test void bannedBlocksAreRemovedFromEveryPaletteForm() {
        for (var key : List.of("palette", "palettes")) {
            var tile = tile();
            var palette = new ListTag();
            palette.add(state("minecraft:stone"));
            palette.add(state("minecraft:command_block"));
            palette.add(state("barrier"));
            tile.remove("palette");
            if (key.equals("palette")) tile.put("palette", palette);
            else { var all = new ListTag(); all.add(palette); tile.put("palettes", all); }
            var blocks = new ListTag();
            blocks.add(block(0, 0, 0, 0, null));
            var commands = new CompoundTag(); commands.putString("id", "minecraft:command_block"); commands.putString("Command", "op @a");
            blocks.add(block(1, 0, 0, 1, commands));
            blocks.add(block(2, 0, 0, 2, null));
            blocks.add(block(3, 0, 0, 7, null));
            tile.put("blocks", blocks);
            var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
            assertEquals(3, report.removedBlocks(), key);
            assertEquals(Set.of("minecraft:command_block", "minecraft:barrier"), report.removedIds(), key);
            assertEquals(1, tile.getListOrEmpty("blocks").size(), key);
            assertEquals(0, tile.getListOrEmpty("blocks").getCompoundOrEmpty(0).getIntOr("state", -1), key);
        }
    }

    /** A tile that spells its palette the pre-26.3 way must not slip a banned block past the list. */
    @Test void bannedBlocksAreFoundInTheOldPaletteSpellingToo() {
        for (boolean canonicalised : new boolean[] {false, true}) {
            var tile = tile();
            var palette = new ListTag();
            var stone = new CompoundTag(); stone.putString("Name", "minecraft:stone");
            var spawner = new CompoundTag(); spawner.putString("Name", "minecraft:spawner");
            var facing = new CompoundTag(); facing.putString("facing", "north");
            var command = new CompoundTag(); command.putString("Name", "minecraft:command_block"); command.put("Properties", facing);
            palette.add(stone); palette.add(spawner); palette.add(command);
            tile.put("palette", palette);
            var blocks = new ListTag();
            blocks.add(block(0, 0, 0, 0, null));
            blocks.add(block(1, 0, 0, 1, null));
            blocks.add(block(2, 0, 0, 2, null));
            tile.put("blocks", blocks);
            if (canonicalised) {
                PackTiles.canonicalPalettes(tile);
                assertEquals("minecraft:command_block", palette.getCompoundOrEmpty(2).getStringOr("id", ""));
                assertEquals("north", palette.getCompoundOrEmpty(2).getCompoundOrEmpty("properties").getStringOr("facing", ""));
                assertFalse(palette.getCompoundOrEmpty(2).contains("Name") || palette.getCompoundOrEmpty(2).contains("Properties"));
            }
            var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
            assertEquals(Set.of("minecraft:command_block", "minecraft:spawner"), report.removedIds());
            assertEquals(1, tile.getListOrEmpty("blocks").size());
        }
    }

    @Test void signsLoseClickEventsSelectorsAndTheOpFlag() {
        var tile = tile();
        tile.getListOrEmpty("palette").add(state("minecraft:oak_sign"));
        var front = new CompoundTag();
        var messages = new ListTag();
        var click = new CompoundTag();
        click.putString("text", "点我");
        var event = new CompoundTag(); event.putString("action", "run_command"); event.putString("command", "/op Mallory");
        click.put("click_event", event);
        click.put("hover_event", new CompoundTag());
        click.putString("insertion", "x");
        click.putString("color", "red");
        messages.add(click);
        var selector = new CompoundTag(); selector.putString("selector", "@a");
        messages.add(selector);
        var nested = new CompoundTag(); nested.putString("text", "a");
        var extra = new ListTag();
        var score = new CompoundTag(); score.putString("type", "score"); score.put("score", new CompoundTag());
        extra.add(score);
        var legacy = new CompoundTag(); legacy.putString("text", "b"); legacy.put("clickEvent", new CompoundTag());
        extra.add(legacy);
        nested.put("extra", extra);
        messages.add(nested);
        messages.add(StringTag.valueOf("plain"));
        front.put("messages", messages);
        front.put("filtered_messages", copyList(messages));
        var sign = new CompoundTag();
        sign.putString("id", "minecraft:sign");
        sign.put("front_text", front);
        sign.put("back_text", front.copy());
        sign.putBoolean("allow_op_features", true);
        tile.getListOrEmpty("blocks").add(block(0, 1, 0, 1, sign));

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        var nbt = tile.getListOrEmpty("blocks").getCompoundOrEmpty(1).getCompoundOrEmpty("nbt");
        assertFalse(nbt.contains("allow_op_features"));
        for (var side : List.of("front_text", "back_text")) for (var key : List.of("messages", "filtered_messages")) {
            var lines = nbt.getCompoundOrEmpty(side).getListOrEmpty(key);
            var first = lines.getCompoundOrEmpty(0);
            assertEquals("点我", first.getStringOr("text", ""));
            assertEquals("red", first.getStringOr("color", ""));
            assertFalse(first.contains("click_event") || first.contains("hover_event") || first.contains("insertion"));
            assertEquals(StringTag.valueOf(""), lines.get(1));
            var extras = lines.getCompoundOrEmpty(2).getListOrEmpty("extra");
            assertEquals(StringTag.valueOf(""), extras.get(0));
            assertFalse(extras.getCompoundOrEmpty(1).contains("clickEvent"));
            assertEquals(StringTag.valueOf("plain"), lines.get(3));
        }
        assertEquals(12, report.strippedTexts());
        assertEquals(0, report.removedBlocks());
    }

    @Test void textSanitizerHandlesEveryShape() {
        assertEquals(StringTag.valueOf("{\"clickEvent\":1}"), TextSanitizer.sanitize(StringTag.valueOf("{\"clickEvent\":1}")),
                "strings are literal text since 1.21.5, never parsed");
        assertEquals(StringTag.valueOf(""), TextSanitizer.sanitize(IntTag.valueOf(3)));
        assertEquals(StringTag.valueOf(""), TextSanitizer.sanitize(new ListTag()));
        var translate = new CompoundTag();
        translate.putString("translate", "chat.type.text");
        var with = new ListTag();
        with.add(IntTag.valueOf(5));
        var nbt = new CompoundTag(); nbt.putString("nbt", "Inventory"); nbt.putString("entity", "@p");
        with.add(nbt);
        translate.put("with", with);
        var clean = (CompoundTag) TextSanitizer.sanitize(translate);
        assertEquals(IntTag.valueOf(5), clean.getListOrEmpty("with").get(0));
        assertEquals(StringTag.valueOf(""), clean.getListOrEmpty("with").get(1));
        assertTrue(translate.getListOrEmpty("with").getCompoundOrEmpty(1).contains("nbt"), "input is not modified");
    }

    @Test void containersVaultsAndHivesAreEmptied() {
        var tile = tile();
        var palette = tile.getListOrEmpty("palette");
        palette.add(state("minecraft:chest"));
        palette.add(state("minecraft:vault"));
        palette.add(state("minecraft:beehive"));
        var chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        chest.put("Items", new ListTag());
        chest.putString("LootTable", "minecraft:chests/end_city_treasure");
        var name = new CompoundTag(); name.putString("text", "箱子"); name.put("hover_event", new CompoundTag());
        chest.put("CustomName", name);
        var components = new CompoundTag();
        components.put("minecraft:container", new ListTag());
        components.put("minecraft:custom_name", StringTag.valueOf("好箱子"));
        chest.put("components", components);
        var vault = new CompoundTag();
        vault.putString("id", "minecraft:vault");
        vault.put("config", new CompoundTag()); vault.put("server_data", new CompoundTag()); vault.put("shared_data", new CompoundTag());
        var hive = new CompoundTag();
        hive.putString("id", "minecraft:beehive");
        hive.put("bees", new ListTag()); hive.put("flower_pos", new ListTag());
        var blocks = tile.getListOrEmpty("blocks");
        blocks.add(block(0, 1, 0, 1, chest));
        blocks.add(block(1, 1, 0, 2, vault));
        blocks.add(block(2, 1, 0, 3, hive));

        var report = TileSanitizer.sanitize(tile, SanitizeMode.DRAFT);
        // The chest only (its loot table): a vault losing its state is not an emptied container.
        assertEquals(1, report.clearedContainers());
        var c = blocks.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt");
        assertFalse(c.contains("Items") || c.contains("LootTable"));
        assertFalse(c.getCompoundOrEmpty("CustomName").contains("hover_event"));
        assertEquals(Set.of("minecraft:custom_name"), c.getCompoundOrEmpty("components").keySet());
        var v = blocks.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt");
        assertEquals(Set.of("id"), v.keySet());
        var h = blocks.getCompoundOrEmpty(3).getCompoundOrEmpty("nbt");
        assertEquals(Set.of("id"), h.keySet());
    }

    /** An empty barrel always stores an (empty) item list; stripping it is not worth a warning. */
    @Test void emptyItemListsAreNotCountedAsEmptiedContainers() {
        var tile = tile();
        tile.getListOrEmpty("palette").add(state("minecraft:barrel"));
        tile.getListOrEmpty("palette").add(state("minecraft:campfire"));
        var blocks = tile.getListOrEmpty("blocks");
        blocks.add(block(0, 1, 0, 1, blockEntity("minecraft:barrel", "Items", new ListTag())));
        blocks.add(block(1, 1, 0, 2, blockEntity("minecraft:campfire", "Items", new ListTag())));

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(0, report.clearedContainers());
        assertEquals(Set.of(), report.clearedIds());
        assertFalse(blocks.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").contains("Items"));
        assertEquals(new ListTag(), blocks.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt").get("Items"), "a campfire keeps its (empty) list");
    }

    /** Issue 158: decorative blocks keep their items, trimmed to the look; the block decides, not the nbt's id. */
    @Test void decorativeBlocksKeepTheirItemsTrimmed() {
        var tile = tile();
        var palette = tile.getListOrEmpty("palette");
        var blocks = tile.getListOrEmpty("blocks");
        // Each: block, key, then what the block entity holds there.
        var shelfItems = new ListTag();
        var sword = slotted(stack("minecraft:diamond_sword", "minecraft:enchantments", new CompoundTag()), 0);
        var named = new CompoundTag(); named.putString("text", "剑"); named.put("click_event", new CompoundTag());
        sword.getCompoundOrEmpty("components").put("minecraft:custom_name", named);
        shelfItems.add(sword);
        var bread = slotted(stack("minecraft:bread", "minecraft:food", new CompoundTag()), 2);
        bread.putInt("count", 64);
        shelfItems.add(bread);
        var bookshelfItems = new ListTag();
        var book = slotted(stack("minecraft:enchanted_book", "minecraft:stored_enchantments", new CompoundTag()), 5);
        book.putInt("count", 16);
        bookshelfItems.add(book);
        var campfireItems = new ListTag();
        var beef = slotted(stack("minecraft:beef", "minecraft:food", new CompoundTag()), 1);
        beef.putInt("count", 64);
        campfireItems.add(beef);
        var written = stack("minecraft:written_book", "minecraft:written_book_content", new CompoundTag());
        record Kept(String block, String key, Tag held) {}
        var cases = List.of(
                new Kept("minecraft:oak_shelf", "Items", shelfItems),
                new Kept("minecraft:poplar_shelf", "Items", shelfItems.copy()),
                new Kept("minecraft:chiseled_bookshelf", "Items", bookshelfItems),
                new Kept("minecraft:decorated_pot", "item", stack("minecraft:emerald", "minecraft:custom_data", new CompoundTag())),
                new Kept("minecraft:campfire", "Items", campfireItems),
                new Kept("minecraft:soul_campfire", "Items", campfireItems.copy()),
                new Kept("minecraft:lectern", "Book", written),
                new Kept("minecraft:jukebox", "RecordItem", stack("minecraft:music_disc_cat", "minecraft:jukebox_playable", new CompoundTag())),
                new Kept("minecraft:suspicious_sand", "item", stack("minecraft:sniffer_egg", "minecraft:entity_data", new CompoundTag())),
                new Kept("minecraft:suspicious_gravel", "item", stack("minecraft:diamond", "minecraft:lore", new ListTag())));
        for (var c : cases) {
            palette.add(state(c.block()));
            var nbt = blockEntity(c.block(), c.key(), c.held());
            // Loot goes even where items stay; the vanilla keys beside the items stay too.
            nbt.putString("LootTable", "minecraft:archaeology/desert_pyramid");
            nbt.putLong("LootTableSeed", 7);
            nbt.putInt("Page", 3);
            blocks.add(block(blocks.size(), 1, 0, palette.size() - 1, nbt));
        }

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(cases.size(), report.clearedContainers(), "every loot table counts as emptied");
        assertEquals(Set.of(), report.removedIds());
        for (int i = 0; i < cases.size(); i++) {
            var c = cases.get(i);
            var nbt = blocks.getCompoundOrEmpty(i + 1).getCompoundOrEmpty("nbt");
            assertFalse(nbt.contains("LootTable") || nbt.contains("LootTableSeed"), c.block());
            assertEquals(3, nbt.getIntOr("Page", -1), c.block() + " keeps its own keys");
            var held = nbt.get(c.key());
            assertNotNull(held, c.block());
            var stacks = held instanceof ListTag list ? list.compoundStream().toList() : List.of((CompoundTag) held);
            assertFalse(stacks.isEmpty(), c.block());
            for (var s : stacks) {
                var components = s.getCompoundOrEmpty("components");
                assertTrue(Set.of("minecraft:custom_name", "minecraft:written_book_content").containsAll(components.keySet()), c.block() + ": " + s);
                assertFalse(components.getCompoundOrEmpty("minecraft:custom_name").contains("click_event"), c.block());
            }
        }
        var shelf = blocks.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").getListOrEmpty("Items");
        assertEquals(List.of(0, 2), shelf.compoundStream().map(s -> (int) s.getByteOr("Slot", (byte) -1)).toList(), "slots stay");
        assertEquals(64, shelf.getCompoundOrEmpty(1).getIntOr("count", 0), "a shelf holds stacks");
        assertEquals(1, blocks.getCompoundOrEmpty(3).getCompoundOrEmpty("nbt").getListOrEmpty("Items").getCompoundOrEmpty(0).getIntOr("count", 0),
                "a chiseled bookshelf holds one book a slot");
        assertEquals(1, blocks.getCompoundOrEmpty(5).getCompoundOrEmpty("nbt").getListOrEmpty("Items").getCompoundOrEmpty(0).getIntOr("count", 0),
                "a campfire cooks one at a time");
        var lectern = blocks.getCompoundOrEmpty(7).getCompoundOrEmpty("nbt").getCompoundOrEmpty("Book");
        assertEquals("minecraft:written_book", lectern.getStringOr("id", ""));
        assertEquals(Set.of("minecraft:written_book_content"), lectern.getCompoundOrEmpty("components").keySet(), "a book keeps its (cleaned) pages");
    }

    /** Issue 158: books keep their pages, cleaned like a sign's text and cut to vanilla's limits. */
    @Test void booksKeepTheirPagesCleaned() {
        var written = new CompoundTag();
        written.putString("title", "一本很长很长很长很长很长很长很长很长很长很长很长很长很长的书名，超过三十二个字");
        written.putString("author", "AnAuthorWithAVeryLongName");
        written.putInt("generation", 9);
        written.putBoolean("resolved", false);
        written.putString("unknown", "x");
        var pages = new ListTag();
        var command = new CompoundTag(); command.putString("text", "点我");
        var event = new CompoundTag(); event.putString("action", "run_command"); event.putString("command", "/op Mallory");
        command.put("click_event", event);
        pages.add(command);
        pages.add(StringTag.valueOf("第二页"));
        var filtered = new CompoundTag();
        var selector = new CompoundTag(); selector.putString("selector", "@a");
        filtered.put("raw", selector);
        filtered.put("filtered", StringTag.valueOf("干净"));
        pages.add(filtered);
        pages.add(IntTag.valueOf(5));
        pages.add(StringTag.valueOf("x".repeat(TileSanitizer.WRITTEN_PAGE_SNBT + 1)));
        for (int i = 0; i < TileSanitizer.BOOK_PAGES; i++) pages.add(StringTag.valueOf("页" + i));
        written.put("pages", pages);
        var writable = new CompoundTag();
        var drafts = new ListTag();
        drafts.add(StringTag.valueOf("草稿"));
        drafts.add(StringTag.valueOf("y".repeat(2000)));
        var draftFiltered = new CompoundTag(); draftFiltered.putString("raw", "原文"); draftFiltered.putString("filtered", "过滤");
        drafts.add(draftFiltered);
        drafts.add(new CompoundTag());
        writable.put("pages", drafts);

        var tile = tile();
        var entities = new ListTag();
        var frame = entityNbt("minecraft:item_frame");
        frame.put("Item", stack("minecraft:written_book", "minecraft:written_book_content", written));
        entities.add(entity(frame));
        var stand = entityNbt("minecraft:armor_stand");
        var equipment = new CompoundTag();
        equipment.put("mainhand", stack("minecraft:writable_book", "minecraft:writable_book_content", writable));
        stand.put("equipment", equipment);
        entities.add(entity(stand));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        var book = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt").getCompoundOrEmpty("Item").getCompoundOrEmpty("components")
                .getCompoundOrEmpty("minecraft:written_book_content");
        assertEquals(Set.of("title", "author", "generation", "pages", "resolved"), book.keySet());
        assertEquals(32, book.getStringOr("title", "").length());
        assertEquals("AnAuthorWithAVer", book.getStringOr("author", ""));
        assertEquals(3, book.getIntOr("generation", -1));
        assertTrue(book.getBooleanOr("resolved", false), "never resolved again");
        var kept = book.getListOrEmpty("pages");
        assertEquals(TileSanitizer.BOOK_PAGES, kept.size(), "the int page and the oversized page go; the rest are cut at 100");
        assertEquals("点我", kept.getCompoundOrEmpty(0).getStringOr("text", ""));
        assertFalse(kept.getCompoundOrEmpty(0).contains("click_event"));
        assertEquals(StringTag.valueOf("第二页"), kept.get(1), "a plain page stays as it is");
        assertEquals(StringTag.valueOf(""), kept.getCompoundOrEmpty(2).get("raw"), "raw and filtered are both cleaned");
        assertEquals(StringTag.valueOf("干净"), kept.getCompoundOrEmpty(2).get("filtered"));
        assertEquals(StringTag.valueOf("页0"), kept.get(3));
        assertEquals(2, report.strippedTexts(), "the click event and the selector");

        var quill = entities.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").getCompoundOrEmpty("equipment").getCompoundOrEmpty("mainhand")
                .getCompoundOrEmpty("components").getCompoundOrEmpty("minecraft:writable_book_content").getListOrEmpty("pages");
        assertEquals(3, quill.size(), "the page that is no text goes");
        assertEquals(StringTag.valueOf("草稿"), quill.get(0));
        assertEquals(TileSanitizer.WRITABLE_PAGE, quill.getString(1).orElse("").length());
        assertEquals(draftFiltered, quill.get(2));
    }

    @Test void installedCampfiresStopCooking() {
        for (var mode : SanitizeMode.values()) {
            var tile = tile();
            tile.getListOrEmpty("palette").add(state("minecraft:campfire"));
            var blocks = tile.getListOrEmpty("blocks");
            var food = new ListTag();
            food.add(slotted(stack("minecraft:beef", "minecraft:lore", new ListTag()), 0));
            var lit = blockEntity("minecraft:campfire", "Items", food);
            lit.putIntArray("CookingTimes", new int[] {500, 0, 0, 0});
            lit.putIntArray("CookingTotalTimes", new int[] {600, 0, 0, 0});
            blocks.add(block(0, 1, 0, 1, lit));
            blocks.add(block(1, 1, 0, 1, blockEntity("minecraft:campfire", "Items", new ListTag())));
            TileSanitizer.sanitize(tile, mode);
            var nbt = blocks.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt");
            if (mode == SanitizeMode.INSTALL) {
                assertArrayEquals(new int[4], nbt.getIntArray("CookingTimes").orElseThrow());
                int max = Integer.MAX_VALUE;
                assertArrayEquals(new int[] {max, max, max, max}, nbt.getIntArray("CookingTotalTimes").orElseThrow());
            } else {
                assertArrayEquals(new int[] {500, 0, 0, 0}, nbt.getIntArray("CookingTimes").orElseThrow(), "drafts cook as vanilla does");
            }
            assertFalse(blocks.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt").contains("CookingTotalTimes"), mode + ": nothing on it, nothing to stop");
        }
    }

    /** Issue 158: a boat or a mob stays tied only to a fence of its own tile, every palette agreeing. */
    @Test void boatsStayTiedToFencesOfTheirTile() {
        var tile = tile();
        tile.remove("palette");
        var first = new ListTag(); first.add(state("minecraft:stone")); first.add(state("minecraft:oak_fence"));
        first.add(state("minecraft:nether_brick_fence")); first.add(state("minecraft:oak_fence"));
        var second = new ListTag(); second.add(state("minecraft:stone")); second.add(state("minecraft:oak_fence"));
        second.add(state("minecraft:nether_brick_fence")); second.add(state("minecraft:stone"));
        var all = new ListTag(); all.add(first); all.add(second);
        tile.put("palettes", all);
        var blocks = tile.getListOrEmpty("blocks");
        blocks.add(block(5, 1, 5, 1, null));
        blocks.add(block(6, 1, 5, 2, null));
        blocks.add(block(7, 1, 5, 3, null));
        record Tie(String id, Tag leash, boolean kept) {}
        var uuid = new CompoundTag(); uuid.put("UUID", new net.minecraft.nbt.IntArrayTag(new int[] {1, 2, 3, 4}));
        var ties = List.of(
                new Tie("minecraft:oak_boat", new net.minecraft.nbt.IntArrayTag(new int[] {5, 1, 5}), true),
                new Tie("minecraft:bamboo_chest_raft", new net.minecraft.nbt.IntArrayTag(new int[] {6, 1, 5}), true),
                new Tie("minecraft:oak_boat", new net.minecraft.nbt.IntArrayTag(new int[] {7, 1, 5}), false),
                new Tie("minecraft:oak_boat", new net.minecraft.nbt.IntArrayTag(new int[] {1, 2, 3}), false),
                new Tie("minecraft:oak_boat", new net.minecraft.nbt.IntArrayTag(new int[] {53, 1, 5}), false),
                new Tie("minecraft:oak_boat", ints(5, 1, 5), false),
                new Tie("minecraft:oak_boat", uuid, false),
                new Tie("minecraft:mannequin", new net.minecraft.nbt.IntArrayTag(new int[] {5, 1, 5}), false),
                // A mob is Leashable too: a horse tied to the fence stays so, one tied to stone does not.
                new Tie("minecraft:horse", new net.minecraft.nbt.IntArrayTag(new int[] {5, 1, 5}), true),
                new Tie("minecraft:horse", new net.minecraft.nbt.IntArrayTag(new int[] {7, 1, 5}), false));
        var entities = new ListTag();
        for (var t : ties) {
            var nbt = entityNbt(t.id());
            nbt.put("leash", t.leash());
            entities.add(entity(nbt));
        }
        // A rider follows the same rule.
        var rider = entityNbt("minecraft:spruce_boat");
        rider.put("leash", new net.minecraft.nbt.IntArrayTag(new int[] {5, 1, 5}));
        var carrier = entityNbt("minecraft:minecart");
        carrier.put("Passengers", list(rider));
        entities.add(entity(carrier));
        tile.put("entities", entities);

        TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        for (int i = 0; i < ties.size(); i++)
            assertEquals(ties.get(i).kept(), entities.getCompoundOrEmpty(i).getCompoundOrEmpty("nbt").contains("leash"), "tie " + i + ": " + ties.get(i));
        assertTrue(entities.getCompoundOrEmpty(ties.size()).getCompoundOrEmpty("nbt").getListOrEmpty("Passengers").getCompoundOrEmpty(0).contains("leash"));
    }

    /** A chest whose nbt claims to be a shelf is still a chest when placed. */
    @Test void realContainersAreEmptiedWhateverTheirNbtSays() {
        var tile = tile();
        var palette = tile.getListOrEmpty("palette");
        var blocks = tile.getListOrEmpty("blocks");
        var containers = List.of("minecraft:chest", "minecraft:trapped_chest", "minecraft:barrel", "minecraft:red_shulker_box",
                "minecraft:hopper", "minecraft:furnace", "minecraft:blast_furnace", "minecraft:smoker", "minecraft:dispenser",
                "minecraft:dropper", "minecraft:brewing_stand", "minecraft:crafter", "examplemod:strange_box");
        for (var name : containers) {
            palette.add(state(name));
            var items = new ListTag();
            items.add(slotted(stack("minecraft:diamond", "minecraft:lore", new ListTag()), 0));
            blocks.add(block(blocks.size(), 1, 0, palette.size() - 1, blockEntity("minecraft:shelf", "Items", items)));
        }
        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(containers.size(), report.clearedContainers());
        assertEquals(Set.copyOf(containers), report.clearedIds());
        for (int i = 1; i < blocks.size(); i++) assertFalse(blocks.getCompoundOrEmpty(i).getCompoundOrEmpty("nbt").contains("Items"), containers.get(i - 1));
    }

    /** Placing picks one of several palettes at random: a shelf in one must not let a chest in another keep its items. */
    @Test void palettesThatDisagreeKeepNoItems() {
        var tile = tile();
        tile.remove("palette");
        var shelves = new ListTag(); shelves.add(state("minecraft:stone")); shelves.add(state("minecraft:oak_shelf")); shelves.add(state("minecraft:oak_shelf"));
        var chests = new ListTag(); chests.add(state("minecraft:stone")); chests.add(state("minecraft:chest")); chests.add(state("minecraft:oak_shelf"));
        var all = new ListTag(); all.add(shelves); all.add(chests);
        tile.put("palettes", all);
        var blocks = tile.getListOrEmpty("blocks");
        for (int state : new int[] {1, 2}) {
            var items = new ListTag();
            items.add(slotted(stack("minecraft:diamond", "minecraft:lore", new ListTag()), 0));
            blocks.add(block(state, 1, 0, state, blockEntity("minecraft:shelf", "Items", items)));
        }
        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertFalse(blocks.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").contains("Items"), "shelf or chest: emptied");
        assertEquals(1, blocks.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt").getListOrEmpty("Items").size(), "a shelf in every palette keeps its items");
        assertEquals(1, report.clearedContainers());
    }

    @Test void publishingNamesWhatInstallingEmpties() {
        var tile = tile();
        var palette = tile.getListOrEmpty("palette");
        palette.add(state("minecraft:chest"));
        palette.add(state("minecraft:barrel"));
        palette.add(state("minecraft:oak_shelf"));
        var full = new ListTag();
        full.add(slotted(stack("minecraft:diamond", "minecraft:lore", new ListTag()), 0));
        var blocks = tile.getListOrEmpty("blocks");
        blocks.add(block(0, 1, 0, 1, blockEntity("minecraft:chest", "Items", full)));
        blocks.add(block(1, 1, 0, 1, blockEntity("minecraft:chest", "Items", full.copy())));
        blocks.add(block(2, 1, 0, 2, blockEntity("minecraft:barrel", "Items", new ListTag())));
        blocks.add(block(3, 1, 0, 3, blockEntity("minecraft:shelf", "Items", full.copy())));
        var entities = new ListTag();
        var boat = entityNbt("minecraft:oak_chest_boat");
        boat.put("Items", full.copy());
        entities.add(entity(boat));
        entities.add(entity(entityNbt("minecraft:chest_minecart")));
        entities.add(entity(entityNbt("minecraft:tnt_minecart")));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(List.of("安装时将被移除：minecraft:tnt_minecart", "安装时将清空 3 个容器的物品：minecraft:chest、minecraft:oak_chest_boat"),
                report.installWarnings(), "the empty barrel, the empty minecart and the shelf are not named");
        assertEquals(List.of(), SanitizeReport.EMPTY.installWarnings());
    }

    @Test void onlyPackableEntitiesSurviveWithTrimmedItems() {
        var tile = tile();
        var entities = new ListTag();
        entities.add(entity(entityNbt("minecraft:wither")));
        entities.add(entity(entityNbt("minecraft:command_block_minecart")));
        var stand = entityNbt("minecraft:armor_stand");
        var passengers = new ListTag(); passengers.add(entityNbt("minecraft:warden"));
        stand.put("Passengers", passengers);
        var equipment = new CompoundTag();
        equipment.put("head", stack("minecraft:player_head", "minecraft:profile", StringTag.valueOf("Notch")));
        var sword = stack("minecraft:diamond_sword", "minecraft:enchantments", new CompoundTag());
        var named = new CompoundTag(); named.putString("text", "剑"); named.put("click_event", new CompoundTag());
        sword.getCompoundOrEmpty("components").put("minecraft:custom_name", named);
        sword.putString("Slot", "x");
        equipment.put("mainhand", sword);
        stand.put("equipment", equipment);
        entities.add(entity(stand));
        var frame = entityNbt("minecraft:item_frame");
        frame.put("Item", stack("minecraft:shulker_box", "minecraft:container", new ListTag()));
        entities.add(entity(frame));
        var display = entityNbt("text_display");
        var text = new CompoundTag(); text.putString("selector", "@e");
        display.put("text", text);
        entities.add(entity(display));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(3, report.removedEntities(), "the wither, the minecart and the warden riding the stand");
        assertEquals(Set.of("minecraft:wither", "minecraft:command_block_minecart", "minecraft:warden"), report.removedIds());
        assertEquals(3, entities.size());
        var s = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt");
        assertFalse(s.contains("Passengers"), "no rider left, no empty list");
        var head = s.getCompoundOrEmpty("equipment").getCompoundOrEmpty("head");
        assertEquals(Set.of("id", "count", "components"), head.keySet());
        assertTrue(head.getCompoundOrEmpty("components").contains("minecraft:profile"));
        var hand = s.getCompoundOrEmpty("equipment").getCompoundOrEmpty("mainhand");
        assertEquals(Set.of("id", "count", "components"), hand.keySet());
        assertEquals(Set.of("minecraft:custom_name"), hand.getCompoundOrEmpty("components").keySet());
        assertFalse(hand.getCompoundOrEmpty("components").getCompoundOrEmpty("minecraft:custom_name").contains("click_event"));
        var item = entities.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").getCompoundOrEmpty("Item");
        assertEquals(Set.of("id", "count"), item.keySet());
        assertEquals(StringTag.valueOf(""), entities.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt").get("text"));
    }

    @Test void onlyFramedMapsKeepAnIndexIntoThePacksPictures() {
        var tile = tile();
        var entities = new ListTag();
        // Sheets 0 and 2 of three; then an index past them, a negative one, something that is no number.
        for (Tag id : List.of(IntTag.valueOf(0), IntTag.valueOf(2), IntTag.valueOf(3), IntTag.valueOf(-1), StringTag.valueOf("0"))) {
            var frame = entityNbt(entities.size() % 2 == 0 ? "minecraft:item_frame" : "glow_item_frame");
            var map = stack("minecraft:filled_map", "minecraft:map_id", id);
            map.getCompoundOrEmpty("components").put("minecraft:map_decorations", new CompoundTag());
            frame.put("Item", map);
            entities.add(entity(frame));
        }
        // An index under the short spelling, another item claiming a map id, and maps where no picture is drawn.
        var shortName = entityNbt("minecraft:item_frame");
        shortName.put("Item", stack("filled_map", "map_id", IntTag.valueOf(1)));
        entities.add(entity(shortName));
        var paper = entityNbt("minecraft:item_frame");
        paper.put("Item", stack("minecraft:paper", "minecraft:map_id", IntTag.valueOf(0)));
        entities.add(entity(paper));
        var stand = entityNbt("minecraft:armor_stand");
        var equipment = new CompoundTag();
        equipment.put("mainhand", stack("minecraft:filled_map", "minecraft:map_id", IntTag.valueOf(0)));
        stand.put("equipment", equipment);
        entities.add(entity(stand));
        var display = entityNbt("minecraft:item_display");
        display.put("item", stack("minecraft:filled_map", "minecraft:map_id", IntTag.valueOf(0)));
        entities.add(entity(display));
        tile.put("entities", entities);
        var building = tile.copy();

        TileSanitizer.sanitize(tile, SanitizeMode.INSTALL, 3);
        var kept = new ArrayList<String>();
        for (int i = 0; i < 7; i++)
            kept.add(String.valueOf(entities.getCompoundOrEmpty(i).getCompoundOrEmpty("nbt").getCompoundOrEmpty("Item").getCompoundOrEmpty("components")));
        assertEquals(List.of("{\"minecraft:map_id\":0}", "{\"minecraft:map_id\":2}", "{}", "{}", "{}", "{\"minecraft:map_id\":1}", "{}"), kept);
        assertFalse(entities.getCompoundOrEmpty(7).getCompoundOrEmpty("nbt").getCompoundOrEmpty("equipment").getCompoundOrEmpty("mainhand").contains("components"));
        assertFalse(entities.getCompoundOrEmpty(8).getCompoundOrEmpty("nbt").getCompoundOrEmpty("item").contains("components"));

        // Content without pictures (a building file, an older pack): a map id there is some map of this server.
        for (var mode : SanitizeMode.values()) {
            var plain = building.copy();
            TileSanitizer.sanitize(plain, mode);
            assertFalse(plain.toString().contains("map_id"), mode + ": " + plain);
        }
    }

    @Test void markersGoOnInstallAndStayInDrafts() {
        for (var mode : SanitizeMode.values()) {
            var tile = tile();
            var entities = new ListTag();
            var marker = entityNbt("minecraft:armor_stand");
            marker.put("Tags", strings("ror.marker", "ror.fn.assembly"));
            entities.add(entity(marker));
            var trigger = entityNbt("minecraft:interaction");
            trigger.put("Tags", strings("ror.fn.rules"));
            entities.add(entity(trigger));
            tile.put("entities", entities);
            var report = TileSanitizer.sanitize(tile, mode);
            assertEquals(mode == SanitizeMode.INSTALL ? 1 : 2, entities.size(), mode.name());
            assertEquals(mode == SanitizeMode.INSTALL ? 1 : 0, report.removedEntities(), mode.name());
            assertEquals(Set.of(), report.removedIds(), "markers are not reported as unsafe");
        }
    }

    /** Issue 167: our match-world bookkeeping tags never come in with a pack; lobby bindings and foreign tags stay. */
    @Test void onlyLobbyBindingTagsOfOursStay() {
        for (var mode : SanitizeMode.values()) {
            var tile = tile();
            var cushion = entityNbt("minecraft:cushion");
            cushion.put("Tags", strings("ror.fn.assembly", "ror.native-body", "decor"));
            var stand = entityNbt("minecraft:armor_stand");
            stand.put("Tags", strings("ror.summon-owner=0-0-0-0-1", "ror.foo", "ror.fn.rules", "team_red"));
            var marker = entityNbt("minecraft:armor_stand");
            marker.put("Tags", strings("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box",
                    "ror.mat.minecraft+stone", "ror.box.1.1.1", "ror.legacy-kind=x"));
            var boat = entityNbt("minecraft:oak_boat");
            boat.put("Tags", strings("ror.mount-of=abc"));
            boat.put("Passengers", list(stand));
            var entities = new ListTag();
            entities.add(entity(cushion));
            entities.add(entity(boat));
            entities.add(entity(marker));
            tile.put("entities", entities);

            var report = TileSanitizer.sanitize(tile, mode);
            assertEquals(strings("ror.fn.assembly", "decor"), entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt").get("Tags"), mode.name());
            var b = entities.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt");
            assertEquals(new ListTag(), b.getListOrEmpty("Tags"), mode.name());
            assertEquals(strings("ror.fn.rules", "team_red"), b.getListOrEmpty("Passengers").getCompoundOrEmpty(0).get("Tags"), "passengers too: " + mode);
            if (mode == SanitizeMode.DRAFT)
                assertEquals(strings("ror.marker", "ror.fn.assembly", "ror.as.zone", "ror.shape.box", "ror.mat.minecraft+stone",
                        "ror.box.1.1.1"), entities.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt").get("Tags"));
            else assertEquals(2, entities.size(), "markers still go on install");
            assertEquals(mode == SanitizeMode.INSTALL ? 1 : 0, report.removedEntities(), mode.name());
        }
    }

    /** Issue 158: decorations and vehicles that only look the part stay; minecarts that act and end crystals go. */
    @Test void decorativeEntitiesAndQuietVehiclesStay() {
        var kept = new ArrayList<>(List.of("minecraft:cushion", "minecraft:mannequin", "minecraft:minecart",
                "minecraft:chest_minecart", "minecraft:bamboo_raft", "minecraft:bamboo_chest_raft"));
        for (var wood : List.of("acacia", "birch", "cherry", "dark_oak", "jungle", "mangrove", "oak", "pale_oak", "poplar", "spruce")) {
            kept.add("minecraft:" + wood + "_boat");
            kept.add("minecraft:" + wood + "_chest_boat");
        }
        // A leash knot is never saved by vanilla (noSave): one in a pack was crafted by hand.
        var refused = List.of("minecraft:tnt_minecart", "minecraft:hopper_minecart", "minecraft:furnace_minecart",
                "minecraft:spawner_minecart", "minecraft:command_block_minecart", "minecraft:end_crystal", "minecraft:leash_knot");
        var tile = tile();
        var entities = new ListTag();
        for (var id : kept) entities.add(entity(entityNbt(id)));
        for (var id : refused) entities.add(entity(entityNbt(id)));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(kept, entities.compoundStream().map(e -> e.getCompoundOrEmpty("nbt").getStringOr("id", "")).toList());
        assertEquals(Set.copyOf(refused), report.removedIds());
        assertEquals(refused.size(), report.removedEntities());
    }

    @Test void chestVehiclesAreEmptiedAndLeashesUntied() {
        var tile = tile();
        var entities = new ListTag();
        for (var id : List.of("minecraft:oak_chest_boat", "minecraft:bamboo_chest_raft", "minecraft:chest_minecart")) {
            var vehicle = entityNbt(id);
            var items = new ListTag();
            items.add(slotted(stack("minecraft:diamond_block", "minecraft:lore", new ListTag()), 3));
            vehicle.put("Items", items);
            vehicle.putString("LootTable", "minecraft:chests/buried_treasure");
            vehicle.putLong("LootTableSeed", 9);
            vehicle.put("leash", ints(5, 64, 5));
            entities.add(entity(vehicle));
        }
        var loot = entityNbt("minecraft:spruce_chest_boat");
        loot.putString("LootTable", "minecraft:chests/buried_treasure");
        entities.add(entity(loot));
        var empty = entityNbt("minecraft:birch_chest_boat");
        empty.put("Items", new ListTag());
        entities.add(entity(empty));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(5, entities.size(), "emptied, not removed");
        for (int i = 0; i < 5; i++) assertEquals(Set.of("id"), entities.getCompoundOrEmpty(i).getCompoundOrEmpty("nbt").keySet());
        assertEquals(4, report.clearedContainers(), "the empty boat is not counted");
        assertEquals(Set.of("minecraft:oak_chest_boat", "minecraft:bamboo_chest_raft", "minecraft:chest_minecart", "minecraft:spruce_chest_boat"),
                report.clearedIds());
        assertEquals(Set.of(), report.removedIds());
    }

    /** A mannequin keeps its skin and pose; its label and gear are cleaned like a sign's text and an armor stand's gear. */
    @Test void mannequinsKeepTheirLookAndLoseTheRest() {
        var tile = tile();
        var mannequin = entityNbt("minecraft:mannequin");
        var profile = new CompoundTag(); profile.putString("name", "Notch");
        mannequin.put("profile", profile);
        mannequin.putString("pose", "crouching");
        mannequin.putString("main_hand", "left");
        mannequin.putBoolean("immovable", true);
        var description = new CompoundTag(); description.putString("text", "门卫"); description.put("click_event", new CompoundTag());
        mannequin.put("description", description);
        var equipment = new CompoundTag();
        equipment.put("chest", stack("minecraft:leather_chestplate", "minecraft:dyed_color", IntTag.valueOf(0xff0000)));
        equipment.put("mainhand", stack("minecraft:bow", "minecraft:enchantments", new CompoundTag()));
        mannequin.put("equipment", equipment);
        var entities = new ListTag();
        entities.add(entity(mannequin));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        var m = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt");
        assertEquals(profile, m.get("profile"));
        assertEquals("crouching", m.getStringOr("pose", ""));
        assertTrue(m.getBooleanOr("immovable", false));
        assertEquals("门卫", m.getCompoundOrEmpty("description").getStringOr("text", ""));
        assertFalse(m.getCompoundOrEmpty("description").contains("click_event"));
        assertEquals(1, report.strippedTexts());
        var gear = m.getCompoundOrEmpty("equipment");
        assertEquals(Set.of("minecraft:dyed_color"), gear.getCompoundOrEmpty("chest").getCompoundOrEmpty("components").keySet());
        assertFalse(gear.getCompoundOrEmpty("mainhand").contains("components"));
    }

    /**
     * A trim is kept only when both its material and its pattern name the registry's: an inline one carries its own
     * description, a text component that could hide a click event, so the whole trim goes.
     */
    @Test void aTrimKeepsOnlyRegistryIds() {
        var named = new CompoundTag();
        named.putString("material", "minecraft:gold");
        named.putString("pattern", "minecraft:coast");
        named.putString("extra", "x");
        var inline = new CompoundTag();
        var material = new CompoundTag();
        material.putString("asset_name", "gold");
        var description = new CompoundTag(); description.putString("text", "金"); description.put("click_event", new CompoundTag());
        material.put("description", description);
        inline.put("material", material);
        inline.putString("pattern", "minecraft:coast");
        var tile = tile();
        var equipment = new CompoundTag();
        equipment.put("chest", stack("minecraft:iron_chestplate", "minecraft:trim", named));
        equipment.put("legs", stack("minecraft:iron_leggings", "minecraft:trim", inline));
        equipment.put("feet", stack("minecraft:iron_boots", "minecraft:trim", StringTag.valueOf("minecraft:gold")));
        var mannequin = entityNbt("minecraft:mannequin");
        mannequin.put("equipment", equipment);
        var entities = new ListTag();
        entities.add(entity(mannequin));
        tile.put("entities", entities);

        TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        var gear = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt").getCompoundOrEmpty("equipment");
        var kept = gear.getCompoundOrEmpty("chest").getCompoundOrEmpty("components").getCompoundOrEmpty("minecraft:trim");
        assertEquals(Set.of("material", "pattern"), kept.keySet(), "a trim by registry ids stays, unknown keys go");
        assertEquals("minecraft:gold", kept.getStringOr("material", ""));
        assertFalse(gear.getCompoundOrEmpty("legs").contains("components"), "an inline material takes the whole trim along");
        assertFalse(gear.getCompoundOrEmpty("feet").contains("components"), "a trim that is no compound goes");
    }

    /** Issue 158: riders stay when both sides are allowed; a rider that goes takes its own riders along. */
    @Test void ridersStayWhenAllowed() {
        for (var mode : SanitizeMode.values()) {
            var tile = tile();
            var entities = new ListTag();
            // A mannequin on a cushion, a text display on its head; the cushion's UUID is the template's to drop.
            var cushion = entityNbt("minecraft:cushion");
            cushion.put("UUID", ints(1, 2, 3, 4));
            var mannequin = entityNbt("minecraft:mannequin");
            mannequin.put("UUID", ints(5, 6, 7, 8));
            var label = entityNbt("minecraft:text_display");
            var text = new CompoundTag(); text.putString("selector", "@a");
            label.put("text", text);
            mannequin.put("Passengers", list(label));
            cushion.put("Passengers", list(mannequin));
            entities.add(entity(cushion));
            // A boat carrying a warden that carries an armor stand, a painting, a marker and a second stand.
            var boat = entityNbt("minecraft:oak_boat");
            var zombie = entityNbt("minecraft:warden");
            zombie.put("Passengers", list(entityNbt("minecraft:armor_stand")));
            var marker = entityNbt("minecraft:armor_stand");
            marker.put("Tags", strings("ror.marker", "ror.fn.assembly"));
            var noId = new CompoundTag(); noId.putString("CustomName", "?");
            boat.put("Passengers", list(zombie, entityNbt("minecraft:painting"), marker, entityNbt("minecraft:armor_stand"), noId));
            entities.add(entity(boat));
            tile.put("entities", entities);
            assertDoesNotThrow(() -> TileSanitizer.checkTotals(List.of(tile)));

            var report = TileSanitizer.sanitize(tile, mode);
            var c = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt");
            assertTrue(c.contains("UUID"), mode.name());
            var m = c.getListOrEmpty("Passengers").getCompoundOrEmpty(0);
            assertEquals("minecraft:mannequin", m.getStringOr("id", ""), mode.name());
            assertFalse(m.contains("UUID"), "a rider's UUID goes: nothing else would drop it");
            var l = m.getListOrEmpty("Passengers").getCompoundOrEmpty(0);
            assertEquals(StringTag.valueOf(""), l.get("text"), "riders are cleaned too");

            var riders = entities.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").getListOrEmpty("Passengers");
            var ids = riders.compoundStream().map(r -> r.getStringOr("id", "")).toList();
            var stand = List.of("minecraft:armor_stand");
            assertEquals(mode == SanitizeMode.INSTALL ? stand : List.of("minecraft:armor_stand", "minecraft:armor_stand"), ids, mode.name());
            assertEquals(Set.of("minecraft:warden", "minecraft:painting"), report.removedIds(), mode.name());
            // Warden and its stand, the painting, the rider with no id, and on install the marker.
            assertEquals(mode == SanitizeMode.INSTALL ? 5 : 4, report.removedEntities(), mode.name());
        }
    }

    /**
     * A pack can write any key a living entity reads: a mannequin or stand that dies on placing, carries effects
     * (oozing spawns slimes when it dies), is scaled up, joins a scoreboard team or burns. None of that is decoration.
     */
    @Test void livingStateIsNeverKept() {
        var hostile = List.of("Health", "AbsorptionAmount", "active_effects", "attributes", "Team", "DeathTime", "HurtTime",
                "Fire", "HasVisualFire", "TicksFrozen", "Air", "Motion", "Brain", "sleeping_pos", "locator_bar_icon", "FallFlying",
                "last_hurt_by_player", "data", "PortalCooldown", "fall_distance", "OnGround", "drop_chances");
        var tile = tile();
        var entities = new ListTag();
        var cushion = entityNbt("minecraft:cushion");
        var rider = entityNbt("minecraft:mannequin");
        cushion.put("Passengers", list(rider));
        var stand = entityNbt("minecraft:armor_stand");
        for (var nbt : List.of(cushion, rider, stand)) {
            nbt.putFloat("Health", 0);
            var effect = new CompoundTag(); effect.putString("id", "minecraft:oozing"); effect.putInt("duration", 1000000);
            nbt.put("active_effects", list(effect));
            var scale = new CompoundTag(); scale.putString("id", "minecraft:scale"); scale.putDouble("base", 16);
            nbt.put("attributes", list(scale));
            nbt.putString("Team", "admins");
            nbt.putShort("DeathTime", (short) 19);
            for (var key : hostile) if (!nbt.contains(key)) nbt.putInt(key, 1);
            nbt.put("Tags", strings("ror.fn.assembly"));
            nbt.putBoolean("Invulnerable", true);
        }
        stand.putBoolean("ShowArms", true);
        rider.putString("pose", "sleeping");
        entities.add(entity(cushion));
        entities.add(entity(stand));
        tile.put("entities", entities);

        TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        var c = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt");
        var m = c.getListOrEmpty("Passengers").getCompoundOrEmpty(0);
        var s = entities.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt");
        for (var nbt : List.of(c, m, s)) {
            for (var key : hostile) assertFalse(nbt.contains(key), nbt.getStringOr("id", "") + " keeps " + key);
            assertEquals(strings("ror.fn.assembly"), nbt.get("Tags"), "bindings stay");
            assertTrue(nbt.getBooleanOr("Invulnerable", false));
        }
        assertTrue(s.getBooleanOr("ShowArms", false));
        assertEquals("sleeping", m.getStringOr("pose", ""));
    }

    /** Every kept entity keeps every key of its look, and nothing else. */
    @Test void everyKeptEntityKeepsItsLook() {
        var tile = tile();
        var entities = new ListTag();
        var ids = TileSanitizer.PACKABLE_ENTITIES.stream().sorted().toList();
        for (var id : ids) {
            var nbt = new CompoundTag();
            for (var key : TileSanitizer.keptKeys(id)) nbt.putInt(key, 1);
            nbt.putString("id", id);
            // Riders and a leash have rules of their own (a list of entities, a fence of this tile).
            nbt.remove("Passengers");
            nbt.remove("leash");
            nbt.putInt("NotAKey", 1);
            entities.add(entity(nbt));
        }
        tile.put("entities", entities);
        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(0, report.removedEntities());
        for (int i = 0; i < ids.size(); i++) {
            var id = ids.get(i);
            var want = new java.util.HashSet<>(TileSanitizer.keptKeys(id));
            want.removeAll(Set.of("Passengers", "leash"));
            assertEquals(want, entities.getCompoundOrEmpty(i).getCompoundOrEmpty("nbt").keySet(), id);
        }
        // The look the bundled lobbies and the workshop's markers rely on.
        assertTrue(TileSanitizer.keptKeys("minecraft:armor_stand").containsAll(Set.of("Pose", "ShowArms", "Small", "NoBasePlate", "Marker",
                "Invisible", "DisabledSlots", "equipment", "CustomName", "CustomNameVisible", "NoGravity", "Tags")));
        assertTrue(TileSanitizer.keptKeys("minecraft:text_display").containsAll(Set.of("transformation", "billboard", "brightness",
                "view_range", "shadow_radius", "shadow_strength", "width", "height", "glow_color_override", "text", "line_width",
                "background", "text_opacity", "shadow", "see_through", "default_background", "alignment")));
        assertTrue(TileSanitizer.keptKeys("minecraft:block_display").contains("block_state"));
        assertTrue(TileSanitizer.keptKeys("minecraft:item_display").containsAll(Set.of("item", "item_display")));
        assertTrue(TileSanitizer.keptKeys("minecraft:glow_item_frame").containsAll(Set.of("Facing", "ItemRotation", "Fixed", "Invisible", "Item", "block_pos")));
        assertTrue(TileSanitizer.keptKeys("minecraft:painting").containsAll(Set.of("variant", "facing", "block_pos")));
        assertTrue(TileSanitizer.keptKeys("minecraft:interaction").containsAll(Set.of("width", "height", "response")));
        assertTrue(TileSanitizer.keptKeys("minecraft:mannequin").containsAll(Set.of("profile", "pose", "hidden_layers", "main_hand", "immovable", "description")));
        assertTrue(TileSanitizer.keptKeys("minecraft:cushion").contains("color"));
        assertTrue(TileSanitizer.keptKeys("minecraft:oak_boat").contains("leash"));
    }

    /** Riders stack at most {@link TileSanitizer#MAX_RIDER_DEPTH} high; a deeper one goes with whatever rides it. */
    @Test void riderStacksAreCapped() {
        var tile = tile();
        var top = entityNbt("minecraft:oak_boat");
        var below = top;
        int riders = TileSanitizer.MAX_RIDER_DEPTH + 2;
        for (int i = 0; i < riders; i++) {
            var rider = entityNbt("minecraft:armor_stand");
            below.put("Passengers", list(rider));
            below = rider;
        }
        var entities = new ListTag();
        entities.add(entity(top));
        tile.put("entities", entities);
        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(2, report.removedEntities(), "the fifth rider and the one on it");
        assertEquals(TileSanitizer.MAX_RIDER_DEPTH + 1, TileSanitizer.withPassengers(entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt")));
    }

    @Test void ridersCountTowardsTheEntityCap() {
        var tile = tile();
        var entities = new ListTag();
        for (int i = 0; i < TileSanitizer.MAX_ENTITIES / 2; i++) {
            var boat = entityNbt("minecraft:oak_boat");
            boat.put("Passengers", list(entityNbt("minecraft:armor_stand")));
            entities.add(entity(boat));
        }
        tile.put("entities", entities);
        assertDoesNotThrow(() -> TileSanitizer.checkTotals(List.of(tile)));
        entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt").getListOrEmpty("Passengers").getCompoundOrEmpty(0)
                .put("Passengers", list(entityNbt("minecraft:item_display")));
        assertTrue(assertThrows(PackException.class, () -> TileSanitizer.checkTotals(List.of(tile))).getMessage().contains("实体太多"));
    }

    /** An entity with no id cannot be spawned: a passenger an older build captured apart from its vehicle. */
    @Test void entitiesWithoutAnIdGoQuietly() {
        var tile = tile();
        var entities = new ListTag();
        entities.add(entity(new CompoundTag()));
        tile.put("entities", entities);
        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(0, entities.size());
        assertEquals(1, report.removedEntities());
        assertEquals(Set.of(), report.removedIds());
    }

    @Test void contentOutsideTheTileIsDropped() {
        var tile = tile();
        tile.put("size", ints(4096, -3, 48));
        var blocks = tile.getListOrEmpty("blocks");
        blocks.add(block(48, 0, 0, 0, null));
        blocks.add(block(0, -1, 0, 0, null));
        var entities = new ListTag();
        entities.add(entity(entityNbt("minecraft:painting")));
        var far = entity(entityNbt("minecraft:painting"));
        far.put("blockPos", ints(-5, 0, 0));
        entities.add(far);
        var drifting = entity(entityNbt("minecraft:painting"));
        var pos = new ListTag();
        for (double d : new double[] {1.5, 2, 9000}) pos.add(net.minecraft.nbt.DoubleTag.valueOf(d));
        drifting.put("pos", pos);
        entities.add(drifting);
        tile.put("entities", entities);
        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(ints(48, 0, 48), tile.get("size"));
        assertEquals(1, blocks.size());
        assertEquals(1, entities.size());
        assertEquals(2, report.removedBlocks());
        assertEquals(2, report.removedEntities());
        assertEquals(Set.of(), report.removedIds());
    }

    @Test void totalsAreCapped() throws PackException {
        var tile = tile();
        var blocks = tile.getListOrEmpty("blocks");
        for (int i = 0; i < TileSanitizer.MAX_BLOCK_ENTITIES; i++) blocks.add(block(i % 48, 0, i / 48 % 48, 0, new CompoundTag()));
        TileSanitizer.checkTotals(List.of(tile));
        var more = tile();
        more.getListOrEmpty("blocks").add(block(0, 0, 0, 0, new CompoundTag()));
        assertTrue(assertThrows(PackException.class, () -> TileSanitizer.checkTotals(List.of(tile, more))).getMessage().contains("方块实体"));

        var crowd = tile();
        var entities = new ListTag();
        for (int i = 0; i <= TileSanitizer.MAX_ENTITIES; i++) entities.add(entity(entityNbt("minecraft:painting")));
        crowd.put("entities", entities);
        assertTrue(assertThrows(PackException.class, () -> TileSanitizer.checkTotals(List.of(crowd))).getMessage().contains("实体太多"));

        // Mobs have a cap of their own, riders counted: a chicken jockey is two.
        var herd = tile();
        var mobs = new ListTag();
        for (int i = 0; i < TileSanitizer.MAX_MOBS / 2; i++) {
            var zombie = entityNbt("minecraft:zombie");
            zombie.put("Passengers", list(entityNbt("minecraft:chicken")));
            mobs.add(entity(zombie));
        }
        herd.put("entities", mobs);
        TileSanitizer.checkTotals(List.of(herd));
        var one = tile();
        one.put("entities", list(entity(entityNbt("minecraft:cow"))));
        assertTrue(assertThrows(PackException.class, () -> TileSanitizer.checkTotals(List.of(herd, one))).getMessage().contains("生物太多"));
    }

    /**
     * A mob keeps how it looks (a villager's profession, a baby's age, a slime's size, a charged creeper) and loses what
     * it does: trades, inventory, gossip, a fuse, a skeleton trap, its home and loot. It stays; it picks nothing up.
     */
    @Test void mobsKeepTheirLookAndLoseWhatTheyDo() {
        var tile = tile();
        var villager = entityNbt("minecraft:villager");
        var data = new CompoundTag(); data.putString("profession", "minecraft:librarian"); data.putInt("level", 3);
        villager.put("VillagerData", data);
        villager.putInt("Age", -24000);
        villager.putInt("Xp", 70);
        villager.put("Offers", new CompoundTag());
        villager.put("Inventory", list(stack("minecraft:diamond", "minecraft:lore", new ListTag())));
        villager.put("Gossips", new ListTag());
        villager.putBoolean("CanPickUpLoot", true);
        villager.put("home_pos", ints(1, 2, 3));
        villager.putInt("home_radius", 5);
        villager.putString("DeathLootTable", "minecraft:chests/end_city_treasure");
        var slime = entityNbt("minecraft:slime");
        slime.putInt("Size", 126);
        var creeper = entityNbt("minecraft:creeper");
        creeper.putBoolean("powered", true);
        creeper.putBoolean("ignited", true);
        creeper.putShort("Fuse", (short) 1);
        creeper.putByte("ExplosionRadius", (byte) 100);
        var horse = entityNbt("minecraft:skeleton_horse");
        horse.putBoolean("SkeletonTrap", true);
        var zombie = entityNbt("minecraft:zombie");
        zombie.putBoolean("IsBaby", true);
        zombie.putBoolean("CanBreakDoors", true);
        var equipment = new CompoundTag();
        equipment.put("head", stack("minecraft:carved_pumpkin", "minecraft:enchantments", new CompoundTag()));
        zombie.put("equipment", equipment);
        var entities = new ListTag();
        for (var nbt : List.of(villager, slime, creeper, horse, zombie)) entities.add(entity(nbt));
        for (var id : List.of("minecraft:ender_dragon", "minecraft:wither", "minecraft:warden", "minecraft:creaking", "minecraft:copper_golem"))
            entities.add(entity(entityNbt(id)));
        tile.put("entities", entities);

        var report = TileSanitizer.sanitize(tile, SanitizeMode.INSTALL);
        assertEquals(Set.of("minecraft:ender_dragon", "minecraft:wither", "minecraft:warden", "minecraft:creaking", "minecraft:copper_golem"),
                report.removedIds(), "bosses, the warden, the creaking and the copper golem stay out");
        assertEquals(5, entities.size());
        var v = entities.getCompoundOrEmpty(0).getCompoundOrEmpty("nbt");
        assertEquals(Set.of("id", "VillagerData", "Age", "Xp", "PersistenceRequired"), v.keySet());
        assertTrue(v.getBooleanOr("PersistenceRequired", false), "a pack's mob is there to stay");
        assertEquals(3, entities.getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").getIntOr("Size", -1), "no slime bigger than a spawn egg's");
        assertEquals(Set.of("id", "powered", "PersistenceRequired"), entities.getCompoundOrEmpty(2).getCompoundOrEmpty("nbt").keySet());
        assertFalse(entities.getCompoundOrEmpty(3).getCompoundOrEmpty("nbt").contains("SkeletonTrap"), "no trap springs in the camp");
        var z = entities.getCompoundOrEmpty(4).getCompoundOrEmpty("nbt");
        assertEquals(Set.of("id", "IsBaby", "equipment", "PersistenceRequired"), z.keySet());
        assertEquals(Set.of("id", "count"), z.getCompoundOrEmpty("equipment").getCompoundOrEmpty("head").keySet(), "equipment is cleaned like a stand's");
    }

    private static CompoundTag entityNbt(String id) {
        var nbt = new CompoundTag();
        nbt.putString("id", id);
        return nbt;
    }
    private static CompoundTag entity(CompoundTag nbt) {
        var e = new CompoundTag();
        var pos = new ListTag();
        for (double d : new double[] {1.5, 2, 3.5}) pos.add(net.minecraft.nbt.DoubleTag.valueOf(d));
        e.put("pos", pos);
        e.put("blockPos", ints(1, 2, 3));
        e.put("nbt", nbt);
        return e;
    }
    private static CompoundTag stack(String id, String component, Tag value) {
        var stack = new CompoundTag();
        stack.putString("id", id);
        stack.putInt("count", 1);
        var components = new CompoundTag();
        components.put(component, value);
        components.put("minecraft:lore", new ListTag());
        stack.put("components", components);
        return stack;
    }
    private static CompoundTag slotted(CompoundTag stack, int slot) {
        stack.putByte("Slot", (byte) slot);
        return stack;
    }
    private static CompoundTag blockEntity(String id, String key, Tag held) {
        var nbt = new CompoundTag();
        nbt.putString("id", id);
        nbt.put(key, held);
        return nbt;
    }
    private static ListTag list(CompoundTag... elements) {
        var list = new ListTag();
        list.addAll(List.of(elements));
        return list;
    }
    private static ListTag copyList(ListTag list) {
        var out = new ArrayList<Tag>();
        for (var t : list) out.add(t.copy());
        var copy = new ListTag();
        copy.addAll(out);
        return copy;
    }
}
