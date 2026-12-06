package dev.hardrush.lobby.pack.imports;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.lobby.plan.Cell;
import dev.hardrush.lobby.pack.PackException;
import dev.hardrush.lobby.pack.TileKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.nbt.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StructureImportsTest {
    static final ImportLimits LIMITS = new ImportLimits(256, 4000);

    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
    }

    /** Every non-air block of the tiles, at world position = origin + tile origin + local pos. */
    static Map<Cell, String> states(Map<TileKey, CompoundTag> tiles, Cell origin) {
        var out = new TreeMap<Cell, String>(Comparator.comparingInt(Cell::y).thenComparingInt(Cell::z).thenComparingInt(Cell::x));
        forEachBlock(tiles, origin, (cell, tile, block) -> {
            var palette = tile.getListOrEmpty("palette");
            out.put(cell, StateEntry.fromTag(palette.getCompoundOrEmpty(block.getIntOr("state", -1))).key);
        });
        return out;
    }

    static Map<Cell, CompoundTag> blockEntities(Map<TileKey, CompoundTag> tiles, Cell origin) {
        var out = new HashMap<Cell, CompoundTag>();
        forEachBlock(tiles, origin, (cell, tile, block) -> block.getCompound("nbt").ifPresent(nbt -> out.put(cell, nbt)));
        return out;
    }

    interface BlockVisitor { void visit(Cell cell, CompoundTag tile, CompoundTag block); }

    static void forEachBlock(Map<TileKey, CompoundTag> tiles, Cell origin, BlockVisitor visitor) {
        tiles.forEach((key, tile) -> {
            assertEquals(48, tile.getListOrEmpty("size").getIntOr(0, 0));
            for (var tag : tile.getListOrEmpty("blocks")) {
                var block = (CompoundTag) tag;
                var pos = block.getListOrEmpty("pos");
                for (int i = 0; i < 3; i++) assertTrue(pos.getIntOr(i, -1) >= 0 && pos.getIntOr(i, 99) < 48);
                visitor.visit(new Cell(origin.x() + key.originX() + pos.getIntOr(0, 0), origin.y() + key.originY() + pos.getIntOr(1, 0),
                        origin.z() + key.originZ() + pos.getIntOr(2, 0)), tile, block);
            }
        });
    }

    private ImportedStructure convert(String name, SampleFiles.Sample sample) throws Exception {
        return StructureImports.read(SampleFiles.write(dir, name, sample.tag()), LIMITS);
    }

    private static void assertConverted(SampleFiles.Sample sample, ImportedStructure result) {
        var expected = sample.expected();
        assertEquals(SampleFiles.DATA_VERSION, result.dataVersion());
        assertEquals(List.of(expected.sx(), expected.sy(), expected.sz()), List.of(result.sizeX(), result.sizeY(), result.sizeZ()));
        assertEquals(sorted(expected.states()), states(result.tiles(), new Cell(0, 0, 0)));
        assertEquals(expected.blockEntities(), blockEntities(result.tiles(), new Cell(0, 0, 0)));
        for (var tile : result.tiles().values()) assertEquals(SampleFiles.DATA_VERSION, tile.getIntOr("DataVersion", 0));
    }

    private static Map<Cell, String> sorted(Map<Cell, String> in) {
        var out = new TreeMap<Cell, String>(Comparator.comparingInt(Cell::y).thenComparingInt(Cell::z).thenComparingInt(Cell::x));
        out.putAll(in);
        return out;
    }

    @Test
    void structureTemplate() throws Exception {
        var sample = SampleFiles.nbt();
        var result = convert("house.nbt", sample);
        assertConverted(sample, result);
        // The sample's one entity has neither a position nor data.
        assertEquals(List.of(DROPPED_ONE), result.notes());
        assertTrue(entities(result.tiles()).isEmpty());
    }

    @Test
    void structureTemplateTakesFirstOfSeveralPalettes() throws Exception {
        var sample = SampleFiles.nbt();
        var palettes = new ListTag();
        palettes.add(sample.tag().getListOrEmpty("palette"));
        var other = new ListTag();
        other.add(StateEntry.of("minecraft:dirt", Map.of()).tag);
        palettes.add(other);
        sample.tag().remove("palette");
        sample.tag().put("palettes", palettes);
        assertConverted(sample, convert("multi.nbt", sample));
    }

    @Test
    void spongeV2() throws Exception {
        var sample = SampleFiles.schemV2();
        var result = convert("v2.schem", sample);
        assertConverted(sample, result);
        assertTrue(result.notes().isEmpty());
    }

    @Test
    void spongeV3() throws Exception {
        var sample = SampleFiles.schemV3();
        assertConverted(sample, convert("v3.schem", sample));
    }

    @Test
    void spongeDimensionsAreUnsigned() throws Exception {
        var sample = SampleFiles.schemV2();
        sample.tag().putShort("Width", (short) 0xFFFF);
        assertRejected("wide.schem", sample.tag(), "水平尺寸 65535");
    }

    @Test
    void litematicWithTwoRegionsAndNegativeSize() throws Exception {
        var sample = SampleFiles.litematic();
        var result = convert("two.litematic", sample);
        assertConverted(sample, result);
        assertEquals(List.of(DROPPED_ONE), result.notes());
    }

    // ---- entities (issue 166) ----

    static final String DROPPED_ONE = "建筑范围外或数据不全的 1 个实体已丢弃";

    /** One imported entity in the frame the tiles are read in: its position, template cell and data. */
    record Placed(List<Double> pos, Cell cell, CompoundTag nbt) {}

    /**
     * Every entity of the tiles keyed by its {@code id} and first plain tag (each sample names them apart), at world
     * position = tile origin + entry. Checks the entry is as {@code PackCapture} writes one: inside its tile, its data's
     * {@code Pos} (riders' too) and {@code block_pos} the entry's, no {@code UUID}. The returned data has its leash cells
     * made world ones and its {@code Pos} removed. Read as the sanitizer gets them ({@link FileEntities#settle}), short
     * of the DataFixer, which leaves current data as it is.
     */
    static Map<String, Placed> entities(Map<TileKey, CompoundTag> tiles) {
        var out = new TreeMap<String, Placed>();
        tiles.forEach((key, original) -> {
            var tile = original.copy();
            FileEntities.settle(tile);
            for (var tag : tile.getListOrEmpty("entities")) {
                var entry = (CompoundTag) tag;
                var pos = entry.getListOrEmpty("pos");
                var cell = entry.getListOrEmpty("blockPos");
                for (int i = 0; i < 3; i++) assertTrue(cell.getIntOr(i, -1) >= 0 && cell.getIntOr(i, 99) < 48, entry.toString());
                var nbt = entry.getCompoundOrEmpty("nbt").copy();
                assertOwnPos(nbt, pos);
                nbt.getIntArray("block_pos").ifPresent(at -> assertArrayEquals(new int[] {cell.getIntOr(0, 0), cell.getIntOr(1, 0), cell.getIntOr(2, 0)}, at));
                nbt.remove("block_pos");
                TileAssembler.shiftLeash(nbt, key.originX(), key.originY(), key.originZ());
                var name = nbt.getStringOr("id", "") + "/" + nbt.getListOrEmpty("Tags").stream()
                        .map(t -> t.asString().orElse("")).filter(t -> !t.startsWith("hardrush.")).findFirst().orElse("");
                assertNull(out.put(name, new Placed(List.of(key.originX() + pos.getDoubleOr(0, 0), key.originY() + pos.getDoubleOr(1, 0), key.originZ() + pos.getDoubleOr(2, 0)),
                        new Cell(key.originX() + cell.getIntOr(0, 0), key.originY() + cell.getIntOr(1, 0), key.originZ() + cell.getIntOr(2, 0)), nbt)), name);
            }
        });
        return out;
    }

    private static void assertOwnPos(CompoundTag nbt, ListTag pos) {
        assertEquals(pos, nbt.getListOrEmpty("Pos"));
        assertFalse(nbt.contains("UUID"));
        nbt.remove("Pos");
        for (var rider : nbt.getListOrEmpty("Passengers")) assertOwnPos((CompoundTag) rider, pos);
    }

    private static ListTag doubles(double... values) {
        var list = new ListTag();
        for (double v : values) list.add(DoubleTag.valueOf(v));
        return list;
    }

    private static ListTag strings(String... values) {
        var list = new ListTag();
        for (var v : values) list.add(StringTag.valueOf(v));
        return list;
    }

    /** Entity data as the game saves it: {@code Pos} in {@code frame}'s coordinates, a UUID, tags. */
    private static CompoundTag entity(String id, double x, double y, double z, String... tags) {
        var nbt = new CompoundTag();
        nbt.putString("id", id);
        nbt.put("Pos", doubles(x, y, z));
        nbt.putIntArray("UUID", new int[] {1, 2, 3, 4});
        nbt.put("Tags", strings(tags));
        return nbt;
    }

    private static void assertPlaced(Map<String, Placed> entities, String name, double x, double y, double z, Cell cell) {
        var placed = entities.get(name);
        assertNotNull(placed, name + " in " + entities.keySet());
        assertEquals(List.of(x, y, z), placed.pos(), name);
        assertEquals(cell, placed.cell(), name);
    }

    private static List<String> tags(Placed placed) {
        return placed.nbt().getListOrEmpty("Tags").stream().map(t -> t.asString().orElse("")).toList();
    }

    /**
     * A vanilla template saved with its corner at world (100, 64, 200): positions relative to the corner in the entry,
     * the world in the data. A cushion carrying a binding, a painting hanging from (0, 1, 1), a boat tied to a fence at
     * (2, 2, 2) with a marker armor stand riding it, and one entity past the template's edge.
     */
    @Test
    void structureTemplateEntities() throws Exception {
        var sample = SampleFiles.nbt();
        var list = new ListTag();
        var cushion = entity("minecraft:cushion", 101.5, 65, 201.5, "hardrush.fn.assembly", "cushion", "hardrush.marker");
        cushion.putIntArray("block_pos", new int[] {101, 65, 201});
        list.add(templateEntity(1.5, 1, 1.5, 1, 1, 1, cushion));
        var painting = entity("painting", 100.5, 65.5, 201.0625, "painting");
        painting.putIntArray("block_pos", new int[] {100, 66, 201});
        // As StructureTemplate.fillEntityList writes it: the entry's blockPos is the block it hangs from.
        list.add(templateEntity(.5, 1.5, 1.0625, 0, 2, 1, painting));
        var boat = entity("minecraft:oak_boat", 100.5, 65, 202.5, "boat");
        boat.putIntArray("leash", new int[] {102, 66, 202});
        var rider = entity("minecraft:armor_stand", 100.5, 65.6, 202.5, "hardrush.marker", "hardrush.fn.rules", "rider");
        var riders = new ListTag();
        riders.add(rider);
        boat.put("Passengers", riders);
        list.add(templateEntity(.5, 1, 2.5, 0, 1, 2, boat));
        list.add(templateEntity(3.5, 0, 0.5, 3, 0, 0, entity("minecraft:armor_stand", 103.5, 64, 200.5, "outside")));
        sample.tag().put("entities", list);

        var result = convert("entities.nbt", sample);
        assertConverted(sample, result);
        assertEquals(List.of(DROPPED_ONE), result.notes());
        var entities = entities(result.tiles());
        assertEquals(Set.of("minecraft:cushion/cushion", "minecraft:painting/painting", "minecraft:oak_boat/boat"), entities.keySet());
        var placedCushion = entities.get("minecraft:cushion/cushion");
        assertPlaced(entities, "minecraft:cushion/cushion", 1.5, 1, 1.5, new Cell(1, 1, 1));
        assertEquals(List.of("cushion"), tags(placedCushion), "Bindings go, other tags stay");
        // Its cell is its block_pos, made relative like the entry.
        assertTrue(result.tiles().get(new TileKey(0, 0, 0)).getListOrEmpty("entities").stream()
                .anyMatch(e -> Arrays.equals(((CompoundTag) e).getCompoundOrEmpty("nbt").getIntArray("block_pos").orElse(null), new int[] {1, 1, 1})));
        // The painting's template cell is the block it hangs from, not the cell it stands in.
        assertPlaced(entities, "minecraft:painting/painting", .5, 1.5, 1.0625, new Cell(0, 2, 1));
        assertPlaced(entities, "minecraft:oak_boat/boat", .5, 1, 2.5, new Cell(0, 1, 2));
        var placedBoat = entities.get("minecraft:oak_boat/boat").nbt();
        assertArrayEquals(new int[] {2, 2, 2}, placedBoat.getIntArray("leash").orElseThrow());
        var placedRider = placedBoat.getListOrEmpty("Passengers").getCompoundOrEmpty(0);
        assertEquals("minecraft:armor_stand", placedRider.getStringOr("id", ""));
        assertEquals(List.of("rider"), placedRider.getListOrEmpty("Tags").stream().map(t -> t.asString().orElse("")).toList(), "A rider's bindings go too");
    }

    private static CompoundTag templateEntity(double x, double y, double z, int bx, int by, int bz, CompoundTag nbt) {
        var entry = new CompoundTag();
        entry.put("pos", doubles(x, y, z));
        entry.put("blockPos", intList(bx, by, bz));
        entry.put("nbt", nbt);
        return entry;
    }

    /**
     * A v2 schematic as WorldEdit writes one: {@code WEOffsetX/Y/Z} in its {@code Metadata}, Offset (−5, 7, 9) its
     * minimum corner in the world, every entity position the world's. Read as such, the whole file at once.
     */
    @Test
    void spongeV2WorldEditEntities() throws Exception {
        var sample = SampleFiles.schemV2();
        worldEdit(sample.tag());
        var list = new ListTag();
        var cushion = spongeV2Entity(entity("minecraft:cushion", -3.5, 8, 9.5, "hardrush.fn.assembly", "cushion"));
        cushion.putIntArray("block_pos", new int[] {-4, 8, 9});
        list.add(cushion);
        var painting = spongeV2Entity(entity("minecraft:painting", -1.5, 8.5, 11.0625, "painting"));
        painting.putIntArray("block_pos", new int[] {-2, 8, 11});
        list.add(painting);
        var boat = spongeV2Entity(entity("minecraft:oak_boat", -4.5, 7, 10.5, "boat"));
        boat.putIntArray("leash", new int[] {-2, 7, 11});
        list.add(boat);
        // Would read as inside the schematic as it stands, too: a per-entity guess could take it either way.
        list.add(spongeV2Entity(entity("minecraft:armor_stand", -2.5, 7, 10.5, "stand")));
        list.add(spongeV2Entity(entity("minecraft:armor_stand", 50, 0, 0, "outside")));
        sample.tag().put("Entities", list);

        var result = convert("entities-we.schem", sample);
        assertConverted(sample, result);
        assertEquals(List.of(DROPPED_ONE), result.notes());
        var entities = entities(result.tiles());
        assertEquals(4, entities.size(), entities.keySet().toString());
        assertPlaced(entities, "minecraft:cushion/cushion", 1.5, 1, .5, new Cell(1, 1, 0));
        assertEquals(List.of("cushion"), tags(entities.get("minecraft:cushion/cushion")));
        assertPlaced(entities, "minecraft:painting/painting", 3.5, 1.5, 2.0625, new Cell(3, 1, 2));
        assertPlaced(entities, "minecraft:oak_boat/boat", .5, 0, 1.5, new Cell(0, 0, 1));
        assertArrayEquals(new int[] {3, 0, 2}, entities.get("minecraft:oak_boat/boat").nbt().getIntArray("leash").orElseThrow());
        assertPlaced(entities, "minecraft:armor_stand/stand", 2.5, 0, 1.5, new Cell(2, 0, 1));
    }

    /**
     * A v2 schematic as the specification has it (no WorldEdit metadata): every entity {@code Pos} relative to the
     * schematic, the offset not applied, even where subtracting it would land inside too.
     */
    @Test
    void spongeV2SpecificationEntities() throws Exception {
        var sample = SampleFiles.schemV2();
        sample.tag().putIntArray("Offset", new int[] {-1, 0, 0});
        var list = new ListTag();
        list.add(spongeV2Entity(entity("minecraft:armor_stand", .5, 0, .5, "first")));
        list.add(spongeV2Entity(entity("minecraft:armor_stand", 2.5, 1, 1.5, "second")));
        var boat = spongeV2Entity(entity("minecraft:oak_boat", 1.5, 0, 2.5, "boat"));
        boat.putIntArray("leash", new int[] {3, 0, 2});
        list.add(boat);
        sample.tag().put("Entities", list);

        var result = convert("entities-spec.schem", sample);
        assertConverted(sample, result);
        var entities = entities(result.tiles());
        assertEquals(3, entities.size(), entities.keySet().toString());
        assertPlaced(entities, "minecraft:armor_stand/first", .5, 0, .5, new Cell(0, 0, 0));
        assertPlaced(entities, "minecraft:armor_stand/second", 2.5, 1, 1.5, new Cell(2, 1, 1));
        assertPlaced(entities, "minecraft:oak_boat/boat", 1.5, 0, 2.5, new Cell(1, 0, 2));
        assertArrayEquals(new int[] {3, 0, 2}, entities.get("minecraft:oak_boat/boat").nbt().getIntArray("leash").orElseThrow());
    }

    /** What {@code SpongeSchematicV2Writer} adds: the clipboard origin's offset from the minimum, in {@code Metadata}. */
    private static void worldEdit(CompoundTag root) {
        var metadata = new CompoundTag();
        metadata.putInt("WEOffsetX", 0);
        metadata.putInt("WEOffsetY", -1);
        metadata.putInt("WEOffsetZ", 2);
        root.put("Metadata", metadata);
    }

    /** v2 flattens the data beside {@code Id} and {@code Pos}. */
    private static CompoundTag spongeV2Entity(CompoundTag nbt) {
        var entity = nbt.copy();
        entity.putString("Id", entity.getStringOr("id", ""));
        entity.remove("id");
        return entity;
    }

    /** v3: {@code Pos} relative to the schematic, the data (WorldEdit keeps the world's {@code Pos} in it) under {@code Data}. */
    private static CompoundTag spongeV3Entity(double x, double y, double z, CompoundTag nbt) {
        var data = nbt.copy();
        data.remove("id");
        var entity = new CompoundTag();
        entity.putString("Id", nbt.getStringOr("id", ""));
        entity.put("Pos", doubles(x, y, z));
        entity.put("Data", data);
        return entity;
    }

    @Test
    void spongeV3Entities() throws Exception {
        var sample = SampleFiles.schemV3();
        var list = new ListTag();
        // Copied from the world with the schematic's minimum corner at (1000, 64, 2000).
        var painting = entity("minecraft:painting", 1003.5, 65.5, 2002.0625, "painting", "hardrush.as.seat");
        painting.putIntArray("block_pos", new int[] {1003, 65, 2002});
        list.add(spongeV3Entity(3.5, 1.5, 2.0625, painting));
        var boat = entity("minecraft:oak_boat", 1000.5, 64, 2001.5, "boat");
        boat.putIntArray("leash", new int[] {1003, 64, 2002});
        list.add(spongeV3Entity(.5, 0, 1.5, boat));
        // Data without its own Pos: nothing tells which frame its cells are in.
        var lost = entity("minecraft:painting", 0, 0, 0, "lost");
        lost.remove("Pos");
        lost.putIntArray("block_pos", new int[] {1001, 65, 2000});
        list.add(spongeV3Entity(1.5, 1.5, .0625, lost));
        var untied = entity("minecraft:oak_boat", 0, 0, 0, "untied");
        untied.remove("Pos");
        untied.putIntArray("leash", new int[] {1003, 64, 2002});
        list.add(spongeV3Entity(2.5, 0, .5, untied));
        sample.tag().getCompoundOrEmpty("Schematic").put("Entities", list);

        var result = convert("entities-v3.schem", sample);
        assertConverted(sample, result);
        assertTrue(result.notes().isEmpty(), result.notes().toString());
        var entities = entities(result.tiles());
        assertPlaced(entities, "minecraft:painting/painting", 3.5, 1.5, 2.0625, new Cell(3, 1, 2));
        assertEquals(List.of("painting"), tags(entities.get("minecraft:painting/painting")));
        assertPlaced(entities, "minecraft:oak_boat/boat", .5, 0, 1.5, new Cell(0, 0, 1));
        assertArrayEquals(new int[] {3, 0, 2}, entities.get("minecraft:oak_boat/boat").nbt().getIntArray("leash").orElseThrow());
        assertPlaced(entities, "minecraft:painting/lost", 1.5, 1.5, .0625, new Cell(1, 1, 0));
        assertFalse(entities.get("minecraft:oak_boat/untied").nbt().contains("leash"));
    }

    /**
     * Region B's Position is (15, 6, 1) and its size (−2, 1, −3): entity positions are relative to that corner, which is
     * the region's maximum in x and z, so (15, 6, 1) is (5, 1, 4) in the building.
     */
    @Test
    void litematicEntitiesInNegativeRegion() throws Exception {
        var sample = SampleFiles.litematic();
        var list = new ListTag();
        var cushion = entity("minecraft:cushion", -.5, 0, -1.5, "hardrush.fn.assembly", "cushion");
        cushion.putIntArray("block_pos", new int[] {-1, 0, -2});
        list.add(cushion);
        var painting = entity("minecraft:painting", -.5, .5, -.0625, "painting");
        painting.putIntArray("block_pos", new int[] {-1, 0, 0});
        list.add(painting);
        var boat = entity("minecraft:oak_boat", -.5, 0, -2.5, "boat");
        boat.putIntArray("leash", new int[] {0, 0, -2});
        list.add(boat);
        list.add(entity("minecraft:armor_stand", 1.5, 0, .5, "outside"));
        list.add(new CompoundTag());
        sample.tag().getCompoundOrEmpty("Regions").getCompoundOrEmpty("Region B").put("Entities", list);

        var result = convert("entities.litematic", sample);
        assertConverted(sample, result);
        assertEquals(List.of("建筑范围外或数据不全的 2 个实体已丢弃"), result.notes());
        var entities = entities(result.tiles());
        assertEquals(3, entities.size(), entities.keySet().toString());
        assertPlaced(entities, "minecraft:cushion/cushion", 4.5, 1, 2.5, new Cell(4, 1, 2));
        assertEquals(List.of("cushion"), tags(entities.get("minecraft:cushion/cushion")));
        assertPlaced(entities, "minecraft:painting/painting", 4.5, 1.5, 3.9375, new Cell(4, 1, 4));
        assertPlaced(entities, "minecraft:oak_boat/boat", 4.5, 1, 1.5, new Cell(4, 1, 1));
        assertArrayEquals(new int[] {5, 1, 2}, entities.get("minecraft:oak_boat/boat").nbt().getIntArray("leash").orElseThrow());
    }

    @Test
    void placedAtMovesEntitiesAcrossTiles() throws Exception {
        var sample = SampleFiles.schemV2();
        worldEdit(sample.tag());
        var list = new ListTag();
        var painting = spongeV2Entity(entity("minecraft:painting", -1.5, 8.5, 11.0625, "painting"));
        painting.putIntArray("block_pos", new int[] {-2, 8, 11});
        list.add(painting);
        var boat = spongeV2Entity(entity("minecraft:oak_boat", -4.5, 7, 10.5, "boat"));
        boat.putIntArray("leash", new int[] {-2, 7, 11});
        var riders = new ListTag();
        riders.add(entity("minecraft:armor_stand", -4.5, 7.5, 10.5, "rider"));
        boat.put("Passengers", riders);
        list.add(boat);
        sample.tag().put("Entities", list);
        var result = convert("move.schem", sample);
        var before = entities(result.tiles());
        var origin = new Cell(-50, 60, -1);
        var after = entities(result.placedAt(origin.x(), origin.y(), origin.z()));
        assertEquals(before.keySet(), after.keySet());
        before.forEach((name, was) -> {
            var now = after.get(name);
            assertEquals(List.of(was.pos().get(0) + origin.x(), was.pos().get(1) + origin.y(), was.pos().get(2) + origin.z()), now.pos(), name);
            assertEquals(was.cell().offset(origin.x(), origin.y(), origin.z()), now.cell(), name);
        });
        // Boat at x −49.5 lies in tile −2, the fence it is tied to at x −47 in tile −1: the leash is relative to the boat's tile.
        assertArrayEquals(new int[] {3 + origin.x(), origin.y(), 2 + origin.z()}, after.get("minecraft:oak_boat/boat").nbt().getIntArray("leash").orElseThrow());
        assertEquals(1, after.get("minecraft:oak_boat/boat").nbt().getListOrEmpty("Passengers").size());
    }

    @Test
    void entityRemarksCountWhatTheSanitizerDropped() {
        var before = Map.of("minecraft:cushion", 2, "minecraft:villager", 1, "minecraft:zombie", 3);
        var after = Map.of("minecraft:cushion", 2);
        assertEquals(List.of("保留了 2 个实体", "大厅包不收的实体已丢弃：minecraft:zombie ×3、minecraft:villager ×1"), FileEntities.remarks(before, after));
        assertEquals(List.of("保留了 1 个实体"), FileEntities.remarks(Map.of("minecraft:oak_boat", 1), Map.of("minecraft:oak_boat", 1)));
        assertEquals(List.of(), FileEntities.remarks(Map.of(), Map.of()));
    }

    /** A bare vanilla template: 3×3×3, one stone, {@code entities} as given, at {@code dataVersion}. */
    private static CompoundTag template(int dataVersion, ListTag entities) {
        var palette = new ListTag();
        var stone = new CompoundTag();
        stone.putString("Name", "minecraft:stone");
        palette.add(stone);
        var block = new CompoundTag();
        block.put("pos", intList(0, 0, 0));
        block.putInt("state", 0);
        var blocks = new ListTag();
        blocks.add(block);
        var root = new CompoundTag();
        root.put("size", intList(3, 3, 3));
        root.put("palette", palette);
        root.put("blocks", blocks);
        root.put("entities", entities);
        root.putInt("DataVersion", dataVersion);
        return root;
    }

    private ImportedStructure convertTemplate(String name, int dataVersion, ListTag entities) throws Exception {
        return StructureImports.read(SampleFiles.write(dir, name, template(dataVersion, entities)), LIMITS);
    }

    private static int entityCount(Map<TileKey, CompoundTag> tiles) {
        return FileEntities.census(tiles.values()).values().stream().mapToInt(Integer::intValue).sum();
    }

    /** A chain of {@code riders} armor stands riding {@code root}, each on the one before. */
    private static CompoundTag withRiders(CompoundTag root, int riders) {
        var vehicle = root;
        for (int i = 0; i < riders; i++) {
            var rider = new CompoundTag();
            rider.putString("id", "minecraft:armor_stand");
            var list = new ListTag();
            list.add(rider);
            vehicle.put("Passengers", list);
            vehicle = rider;
        }
        return root;
    }

    /**
     * The conversion copies at most {@link FileEntities#MAX_NODES} entities, riders counted, and stops before the rest,
     * a rider tree cut where the budget ends; what it left is noted.
     */
    @Test
    void entitiesPastTheBudgetAreNotCopied() throws Exception {
        var list = new ListTag();
        for (int i = 0; i < FileEntities.MAX_NODES - 2; i++) list.add(templateEntity(.5, 0, .5, 0, 0, 0, entity("minecraft:armor_stand", .5, 0, .5)));
        // Root and first rider fit; the second rider goes, with the two riding it.
        list.add(templateEntity(.5, 0, .5, 0, 0, 0, withRiders(entity("minecraft:oak_boat", .5, 0, .5), 4)));
        for (int i = 0; i < 5; i++) list.add(templateEntity(.5, 0, .5, 0, 0, 0, entity("minecraft:armor_stand", .5, 0, .5)));
        var result = convertTemplate("crowd.nbt", SampleFiles.DATA_VERSION, list);
        assertEquals(FileEntities.MAX_NODES, entityCount(result.tiles()));
        assertEquals(List.of("实体超出数量上限（" + FileEntities.MAX_NODES + " 个），已丢弃 8 个"), result.notes());
    }

    /** Riders stacked higher than the sanitizer keeps are not copied either; the count includes what rode them. */
    @Test
    void ridersStackedTooHighAreNotCopied() throws Exception {
        var list = new ListTag();
        list.add(templateEntity(.5, 0, .5, 0, 0, 0, withRiders(entity("minecraft:oak_boat", .5, 0, .5), FileEntities.MAX_DEPTH + 2)));
        var result = convertTemplate("tower.nbt", SampleFiles.DATA_VERSION, list);
        assertEquals(FileEntities.MAX_DEPTH + 1, entityCount(result.tiles()));
        assertEquals(List.of("叠得超过 " + FileEntities.MAX_DEPTH + " 层的乘客已丢弃 2 个"), result.notes());
    }

    /**
     * A two-high painting saved from the world with the template's corner at (100, 64, 200): it hangs from (1, 1, 1), its
     * centre is a block higher. The entry's {@code blockPos} says where it hangs, so it does even when its data has no
     * {@code Pos} to work the cell out from.
     */
    @Test
    void aTallPaintingHangsWhereTheTemplateSays() throws Exception {
        var list = new ListTag();
        var tall = entity("minecraft:painting", 101.5, 66, 201.03125, "tall");
        tall.putIntArray("block_pos", new int[] {101, 65, 201});
        list.add(templateEntity(1.5, 2, 1.03125, 1, 1, 1, tall));
        var bare = entity("minecraft:painting", 0, 0, 0, "bare");
        bare.remove("Pos");
        bare.putIntArray("block_pos", new int[] {101, 65, 201});
        list.add(templateEntity(1.5, 2, 1.03125, 1, 1, 1, bare));
        // A blockPos outside the template is no help: the cell comes from the data as before.
        var stray = entity("minecraft:painting", 101.5, 66, 200.03125, "stray");
        stray.putIntArray("block_pos", new int[] {101, 65, 200});
        list.add(templateEntity(1.5, 2, .03125, 1, 9, 0, stray));
        var entities = entities(convertTemplate("paintings.nbt", SampleFiles.DATA_VERSION, list).tiles());
        assertPlaced(entities, "minecraft:painting/tall", 1.5, 2, 1.03125, new Cell(1, 1, 1));
        assertPlaced(entities, "minecraft:painting/bare", 1.5, 2, 1.03125, new Cell(1, 1, 1));
        assertPlaced(entities, "minecraft:painting/stray", 1.5, 2, .03125, new Cell(1, 1, 0));
    }

    /**
     * A leash whose shift leaves the int range goes rather than wrapping around onto a cell of the building; a {@code Pos}
     * that is no number gives no shift, so the leash goes too while the entity stays at its entry.
     */
    @Test
    void leashesShiftedPastTheIntRangeGo() throws Exception {
        var list = new ListTag();
        // x: Integer.MIN_VALUE shifted by 2 − 2³¹ would wrap to 2, inside the template.
        var wrapped = entity("minecraft:oak_boat", 1.5 + (Integer.MAX_VALUE - 1), 1, 1.5, "wrapped");
        wrapped.putIntArray("leash", new int[] {Integer.MIN_VALUE, 1, 1});
        list.add(templateEntity(1.5, 1, 1.5, 1, 1, 1, wrapped));
        var nan = entity("minecraft:oak_boat", Double.NaN, 1, 1.5, "nan");
        nan.putIntArray("leash", new int[] {2, 1, 1});
        list.add(templateEntity(.5, 1, .5, 0, 1, 0, nan));
        var far = entity("minecraft:oak_boat", 1.5, 1, 1.5, "far");
        far.putIntArray("leash", new int[] {Integer.MAX_VALUE, 1, 1});
        list.add(templateEntity(1.5, 1, 1.5, 1, 1, 1, far));
        var entities = entities(convertTemplate("leashes.nbt", SampleFiles.DATA_VERSION, list).tiles());
        assertEquals(3, entities.size(), entities.keySet().toString());
        for (var name : List.of("minecraft:oak_boat/wrapped", "minecraft:oak_boat/nan", "minecraft:oak_boat/far"))
            assertFalse(entities.get(name).nbt().contains("leash"), name);
        assertPlaced(entities, "minecraft:oak_boat/nan", .5, 1, .5, new Cell(0, 1, 0));
    }

    /**
     * An entity of a template from before 1.11 (data version 510): its id is {@code ArmorStand}, which the DataFixer
     * maps only spelled that way. Upgraded, it and its rider come out under their current ids, and the bindings come off
     * both while other tags stay.
     */
    @Test
    void oldEntityIdsUpgradeBeforeTheyAreNamespaced() throws Exception {
        var stand = entity("ArmorStand", 100.5, 64, 200.5, "hardrush.fn.rules", "stand");
        var rider = entity("ArmorStand", 100.5, 64, 200.5, "hardrush.marker", "rider");
        var riders = new ListTag();
        riders.add(rider);
        stand.put("Passengers", riders);
        var list = new ListTag();
        list.add(templateEntity(.5, 0, .5, 0, 0, 0, stand));
        var tiles = convertTemplate("old.nbt", 510, list).upgradedAt(0, 0, 0);
        var nbt = onlyEntity(tiles);
        assertEquals("minecraft:armor_stand", nbt.getStringOr("id", ""));
        assertEquals(List.of("stand"), tagList(nbt));
        var upgradedRider = nbt.getListOrEmpty("Passengers").getCompoundOrEmpty(0);
        assertEquals("minecraft:armor_stand", upgradedRider.getStringOr("id", ""));
        assertEquals(List.of("rider"), tagList(upgradedRider));
    }

    /**
     * Before 1.9 (data version 135) an entity named its vehicle in {@code Riding}; the DataFixer turns that around into a
     * vehicle with riders. Bindings come off the tree as it comes out, the former vehicle's included.
     */
    @Test
    void oldRidingBecomesRidersWithoutBindings() throws Exception {
        var top = entity("ArmorStand", 100.5, 64, 200.5, "hardrush.fn.status", "top");
        var bottom = entity("Pig", 100.5, 64, 200.5, "hardrush.fn.assembly", "bottom");
        top.put("Riding", bottom);
        var list = new ListTag();
        list.add(templateEntity(.5, 0, .5, 0, 0, 0, top));
        var tiles = convertTemplate("riding.nbt", 100, list).upgradedAt(0, 0, 0);
        var vehicle = onlyEntity(tiles);
        assertEquals("minecraft:pig", vehicle.getStringOr("id", ""));
        assertEquals(List.of("bottom"), tagList(vehicle));
        assertFalse(vehicle.contains("Riding"));
        var passenger = vehicle.getListOrEmpty("Passengers").getCompoundOrEmpty(0);
        assertEquals("minecraft:armor_stand", passenger.getStringOr("id", ""));
        assertEquals(List.of("top"), tagList(passenger));
        assertFalse(passenger.contains("Riding"));
    }

    private static CompoundTag onlyEntity(List<Map.Entry<TileKey, CompoundTag>> tiles) {
        var all = new ArrayList<CompoundTag>();
        for (var tile : tiles) for (var e : tile.getValue().getListOrEmpty("entities")) all.add(((CompoundTag) e).getCompoundOrEmpty("nbt"));
        assertEquals(1, all.size(), all.toString());
        return all.getFirst();
    }

    private static List<String> tagList(CompoundTag nbt) {
        return nbt.getListOrEmpty("Tags").stream().map(t -> t.asString().orElse("")).toList();
    }

    /** The notice names at most a few kinds, most dropped first, printable and cut short; the rest are summed up. */
    @Test
    void entityRemarksStayShortWhateverTheFileNames() {
        var before = new TreeMap<String, Integer>();
        for (int i = 0; i < 10; i++) before.put("mod:kind" + i, i + 1);
        var longId = "evil:\u0007" + "x".repeat(100) + "\n";
        before.put(longId, 20);
        var lines = FileEntities.remarks(before, Map.of());
        assertEquals(2, lines.size(), lines.toString());
        var line = lines.get(1);
        assertTrue(line.startsWith("大厅包不收的实体已丢弃：evil:" + "x".repeat(FileEntities.SHOWN_ID_LENGTH - 5) + "… ×20、mod:kind9 ×10、"), line);
        assertFalse(line.contains("\u0007") || line.contains("\n"), line);
        // Eight named (the long one and kinds 9 to 3), kinds 2, 1 and 0 summed up: 3 + 2 + 1.
        assertTrue(line.endsWith("mod:kind3 ×4，另有 3 种共 6 个"), line);
    }

    @Test
    void litematicOverlapLaterRegionWins() throws Exception {
        var sample = SampleFiles.litematic();
        // Move B onto A's first row: Position (13,5,-2), Size (-2,1,-1) covers x 12..13, y 5, z -2.
        var regions = sample.tag().getCompoundOrEmpty("Regions");
        var b = regions.getCompoundOrEmpty("Region B");
        b.put("Position", pos(13, 5, -2));
        b.put("Size", pos(-2, 1, -1));
        var overlapped = new int[]{2, 2};
        b.putLongArray("BlockStates", SampleFiles.pack(overlapped, 2));
        var result = StructureImports.read(SampleFiles.write(dir, "overlap.litematic", sample.tag()), LIMITS);
        // A cells (2,0,1) and (3,0,1) lie at x 12..13 of z -2: both became stairs, replacing A's values there.
        var states = states(result.tiles(), new Cell(0, 0, 0));
        assertEquals(SampleFiles.STAIRS, states.get(new Cell(2, 0, 1)));
        assertEquals(SampleFiles.STAIRS, states.get(new Cell(3, 0, 1)));
        assertTrue(result.notes().stream().anyMatch(n -> n.startsWith("区域有重叠")), result.notes().toString());
    }

    private static CompoundTag pos(int x, int y, int z) {
        var tag = new CompoundTag();
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        return tag;
    }

    @Test
    void litematicValuesStraddleLongBoundaries() {
        // Entry 21 of region A sits at bits 63..65 and its value is 4 = 0b100: only the second long holds a set bit.
        assertEquals(4, SampleFiles.aValue(21));
        var longs = SampleFiles.pack(java.util.stream.IntStream.range(0, 24).map(SampleFiles::aValue).toArray(), 3);
        assertEquals(2, longs.length);
        assertEquals(0L, longs[0] >>> 63);
        assertEquals(2L, longs[1] & 3);
    }

    @Test
    void placedAtNegativeCoordinatesRecutsTiles() throws Exception {
        var sample = SampleFiles.schemV2();
        var result = convert("place.schem", sample);
        var origin = new Cell(-50, 60, -1);
        var placed = result.placedAt(origin.x(), origin.y(), origin.z());

        var shifted = new HashMap<Cell, String>();
        sample.expected().states().forEach((c, s) -> shifted.put(new Cell(c.x() + origin.x(), c.y() + origin.y(), c.z() + origin.z()), s));
        assertEquals(sorted(shifted), states(placed, new Cell(0, 0, 0)));
        var entities = new HashMap<Cell, CompoundTag>();
        sample.expected().blockEntities().forEach((c, n) -> entities.put(new Cell(c.x() + origin.x(), c.y() + origin.y(), c.z() + origin.z()), n));
        assertEquals(entities, blockEntities(placed, new Cell(0, 0, 0)));

        // x -50..-47 straddles tiles -2 (up to -49) and -1; z -1..1 straddles -1 and 0; y 60..61 is tile 1.
        assertEquals(Set.of(new TileKey(-2, 1, -1), new TileKey(-2, 1, 0), new TileKey(-1, 1, -1), new TileKey(-1, 1, 0)), placed.keySet());
        for (var tile : placed.values()) assertEquals(SampleFiles.DATA_VERSION, tile.getIntOr("DataVersion", 0));
        // An unused palette entry never reaches a tile: each tile palette holds only states used in it.
        for (var tile : placed.values()) assertTrue(tile.getListOrEmpty("palette").size() <= 4);
    }

    @Test
    void airAndVoidAreNotWritten() throws Exception {
        var sample = SampleFiles.nbt();
        var result = convert("air.nbt", sample);
        var tile = result.tiles().get(new TileKey(0, 0, 0));
        assertEquals(3, tile.getListOrEmpty("blocks").size());
    }

    // ---- rejections ----

    private void assertRejected(String name, CompoundTag tag, String messagePart) throws Exception {
        var file = SampleFiles.write(dir, name, tag);
        var e = assertThrows(PackException.class, () -> StructureImports.read(file, LIMITS));
        assertTrue(e.getMessage().contains(messagePart), e.getMessage());
    }

    @Test
    void truncatedGzipIsRejected() throws Exception {
        var file = SampleFiles.write(dir, "cut.schem", SampleFiles.schemV2().tag());
        var bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, bytes.length / 2));
        assertThrows(PackException.class, () -> StructureImports.read(file, LIMITS));
    }

    @Test
    void notGzipIsRejected() throws Exception {
        var file = dir.resolve("plain.nbt");
        Files.writeString(file, "this is not nbt");
        assertThrows(PackException.class, () -> StructureImports.read(file, LIMITS));
    }

    @Test
    void truncatedVarintIsRejected() throws Exception {
        var sample = SampleFiles.schemV2();
        var data = SampleFiles.varints(new int[]{0, 1, 129});
        sample.tag().putByteArray("BlockData", Arrays.copyOf(data, data.length - 1));
        assertRejected("varint.schem", sample.tag(), "截断");
    }

    @Test
    void sizeAndDataMismatchIsRejected() throws Exception {
        var sample = SampleFiles.schemV2();
        sample.tag().putByteArray("BlockData", SampleFiles.varints(new int[]{0, 1, 2}));
        assertRejected("short.schem", sample.tag(), "比尺寸少");
        var more = SampleFiles.schemV2();
        more.tag().putByteArray("BlockData", SampleFiles.varints(new int[25]));
        assertRejected("long.schem", more.tag(), "比尺寸多");
    }

    @Test
    void paletteIndexOutOfRangeIsRejected() throws Exception {
        var sample = SampleFiles.schemV2();
        var ids = new int[24];
        ids[5] = 130;
        sample.tag().putByteArray("BlockData", SampleFiles.varints(ids));
        assertRejected("palette.schem", sample.tag(), "不存在的调色板编号：130");

        var nbt = SampleFiles.nbt();
        nbt.tag().getListOrEmpty("blocks").getCompoundOrEmpty(0).putInt("state", 9);
        assertRejected("palette.nbt", nbt.tag(), "调色板项");

        var lite = SampleFiles.litematic();
        // Region B has a 3-entry palette stored in 2 bits; value 3 is representable but missing.
        lite.tag().getCompoundOrEmpty("Regions").getCompoundOrEmpty("Region B")
                .putLongArray("BlockStates", SampleFiles.pack(new int[]{3, 0, 0, 0, 0, 0}, 2));
        assertRejected("palette.litematic", lite.tag(), "调色板项：3");
    }

    @Test
    void shortLitematicArrayIsRejected() throws Exception {
        var lite = SampleFiles.litematic();
        lite.tag().getCompoundOrEmpty("Regions").getCompoundOrEmpty("Region A").putLongArray("BlockStates", new long[1]);
        assertRejected("array.litematic", lite.tag(), "方块数据太短");
    }

    @Test
    void blockOutsideSizeIsRejected() throws Exception {
        var nbt = SampleFiles.nbt();
        nbt.tag().getListOrEmpty("blocks").getCompoundOrEmpty(0).put("pos", intList(3, 0, 0));
        assertRejected("outside.nbt", nbt.tag(), "超出尺寸");
    }

    private static ListTag intList(int... values) {
        var list = new ListTag();
        for (int v : values) list.add(IntTag.valueOf(v));
        return list;
    }

    @Test
    void oversizedBuildingIsRejected() throws Exception {
        var file = SampleFiles.write(dir, "big.schem", SampleFiles.schemV2().tag());
        var e = assertThrows(PackException.class, () -> StructureImports.read(file, new ImportLimits(3, 4000)));
        assertTrue(e.getMessage().contains("水平尺寸 4×3 超过上限 3"), e.getMessage());

        var tall = SampleFiles.schemV2();
        tall.tag().putShort("Height", (short) 385);
        assertRejected("tall.schem", tall.tag(), "高度 385");
    }

    @Test
    void newerDataVersionIsRejected() throws Exception {
        var sample = SampleFiles.schemV2();
        sample.tag().putInt("DataVersion", 4001);
        assertRejected("new.schem", sample.tag(), "更新的游戏版本");
        var lite = SampleFiles.litematic();
        lite.tag().putInt("MinecraftDataVersion", 9999);
        assertRejected("new.litematic", lite.tag(), "更新的游戏版本");
    }

    @Test
    void oldAndUnknownFormatsAreRejected() throws Exception {
        var v1 = SampleFiles.schemV2();
        v1.tag().putInt("Version", 1);
        assertRejected("v1.schem", v1.tag(), "版本 1");
        var legacy = SampleFiles.write(dir, "old.schematic", new CompoundTag());
        var e = assertThrows(PackException.class, () -> StructureImports.read(legacy, LIMITS));
        assertTrue(e.getMessage().contains("WorldEdit"));
        var other = SampleFiles.write(dir, "thing.zip", new CompoundTag());
        assertThrows(PackException.class, () -> StructureImports.read(other, LIMITS));
    }

    @Test
    void badBlockStateStringIsRejected() throws Exception {
        var sample = SampleFiles.schemV2();
        var palette = sample.tag().getCompoundOrEmpty("Palette");
        palette.putInt("minecraft:oak_stairs[facing=north", 4);
        assertRejected("state.schem", sample.tag(), "方块状态");
    }
}
