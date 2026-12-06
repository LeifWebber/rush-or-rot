package dev.hardrush.gametest;

import static dev.hardrush.gametest.WorkshopGameTest.enter;
import static dev.hardrush.gametest.WorkshopGameTest.op;
import static dev.hardrush.gametest.WorkshopGameTest.ready;
import static dev.hardrush.gametest.WorkshopGameTest.workshop;

import dev.hardrush.core.lobby.plan.Binding;
import dev.hardrush.core.lobby.plan.Box;
import dev.hardrush.core.lobby.plan.Cell;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.MarkerSpec;
import dev.hardrush.core.lobby.plan.MarkerTags;
import dev.hardrush.core.lobby.plan.PackEnvironment;
import dev.hardrush.lobby.pack.MarkerScan;
import dev.hardrush.lobby.pack.MarkerStands;
import dev.hardrush.lobby.pack.PackPlacer;
import dev.hardrush.lobby.pack.imports.SampleFiles;
import dev.hardrush.lobby.workshop.Workshop;
import dev.hardrush.world.LobbyEnvironment;
import dev.hardrush.world.LobbyLevel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;

/**
 * Building manifests (design “建筑清单与大厅包构建” 1.7), appended to {@link WorkshopGameTest}'s sequence after
 * {@link WorkshopToolSteps}: a broken manifest discards its draft with the reason, a good one brings every binding form,
 * connected fences, sign text and its environment into a new draft, a paste (which leaves the environment out) with {@code update_shapes} off leaves the fences loose, and a
 * paste with it on over blocks already in the draft updates only what it placed. A building carrying entities brings its
 * cushion and boat but not its end crystal, and its manifest binds the cushion as a seat (issue 166). Operator A starts and ends at level 2,
 * outside any draft.
 */
final class WorkshopManifestSteps {
    /** {@link dev.hardrush.lobby.workshop.DraftImport#centredOnOrigin} for the sample building. */
    private static final Cell PLACED = new Cell(-SampleFiles.MANIFEST_W / 2, 64, -SampleFiles.MANIFEST_L / 2);
    /** Where A stands to paste: the pasted building's minimum corner is then {@link #PASTED}. */
    private static final BlockPos PASTE_AT = new BlockPos(40, 64, 0);
    private static final Cell PASTED = new Cell(PASTE_AT.getX() - SampleFiles.MANIFEST_W / 2, PASTE_AT.getY(), PASTE_AT.getZ() - SampleFiles.MANIFEST_L / 2);
    /** The second paste, over blocks that were there first: its minimum corner is {@link #JOINED}. */
    private static final BlockPos JOIN_AT = new BlockPos(-40, 64, 0);
    private static final Cell JOINED = new Cell(JOIN_AT.getX() - SampleFiles.MANIFEST_W / 2, JOIN_AT.getY(), JOIN_AT.getZ() - SampleFiles.MANIFEST_L / 2);
    /**
     * Already in the draft where the building has air: a fence a builder left in a state the shape update would “fix”
     * (north, with nothing there, and not joined to the pasted fence beside it), and a torch floating over air.
     */
    private static final BlockState OLD_FENCE = Blocks.OAK_FENCE.defaultBlockState().setValue(FenceBlock.NORTH, true);
    private static final Cell OLD_FENCE_AT = new Cell(1, 1, 4), OLD_TORCH_AT = new Cell(1, 2, 2);

    private static final String PASTE_MANIFEST = """
            {"format": 1, "update_shapes": false,
             "environment": {"time": "noon", "weather": "clear", "biome": "minecraft:desert"},
             "markers": [{"function": "page_next", "as": "click", "at": [3, 1, 1]}],
             "signs": [{"at": [5, 1, 1], "front": ["贴入"]}]}
            """;
    private static final String JOINED_MANIFEST = """
            {"format": 1, "update_shapes": true}
            """;
    private static final String BROKEN_MANIFEST = """
            {"format": 1, "markers": [{"function": "lectern", "as": "click", "at": [0, 0, 0]}]}
            """;

    /** What {@link SampleFiles#MANIFEST} declares. */
    private static final PackEnvironment CAMP_ENVIRONMENT = new PackEnvironment(18000, false, PackEnvironment.Weather.THUNDER, false);

    /** The biome at a cell whose chunk is loaded; an unloaded chunk answers with the generator's plains. */
    private static String biome(ServerLevel level, Cell at) {
        return level.getBiome(new BlockPos(at.x(), at.y(), at.z())).unwrapKey().orElseThrow().identifier().toString();
    }

    private static final class State {
        Set<String> before;
        String broken, camp, seated;
    }

    private WorkshopManifestSteps() {}

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        sequence.thenExecute(() -> {
                    var folder = f.server.getWorldPath(LevelResource.ROOT).resolve("hardrush/workshop/import");
                    var building = SampleFiles.manifestBuilding().tag();
                    try {
                        SampleFiles.write(folder, "camp.schem", building);
                        Files.writeString(folder.resolve("camp.hardrush.json"), SampleFiles.MANIFEST);
                        SampleFiles.write(folder, "loose.schem", building);
                        Files.writeString(folder.resolve("loose.hardrush.json"), PASTE_MANIFEST);
                        SampleFiles.write(folder, "joined.schem", building);
                        Files.writeString(folder.resolve("joined.hardrush.json"), JOINED_MANIFEST);
                        SampleFiles.write(folder, "broken.schem", building);
                        Files.writeString(folder.resolve("broken.hardrush.json"), BROKEN_MANIFEST);
                        SampleFiles.write(folder, "seated.schem", seatedBuilding());
                        Files.writeString(folder.resolve("seated.hardrush.json"), SEATED_MANIFEST);
                    } catch (IOException e) { throw new UncheckedIOException(e); }
                    op(f, f.a, PermissionLevel.OWNERS);
                    s.before = ids(f);
                    f.a.client.clearPackets();
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Import("broken.schem")).isEmpty(), "Importing the broken manifest starts");
                    s.broken = added(f, s.before);
                })
                .thenWaitUntil(() -> f.await(workshop(f).draft(s.broken).isEmpty(), "A manifest mistake discards the draft"))
                .thenWaitUntil(() -> f.await(chat(f).stream().anyMatch(l -> l.contains("没能建好")), "The importer hears why"))
                .thenExecute(() -> {
                    var reason = chat(f).stream().filter(l -> l.contains("没能建好")).findFirst().orElseThrow();
                    check(test, reason.contains("broken.hardrush.json") && reason.contains("第 1 条标记") && reason.contains("未知功能 lectern"),
                            "The reason names the file, the entry and the problem: " + reason);
                    s.before = ids(f);
                    f.a.client.clearPackets();
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Import("camp.schem")).isEmpty(), "Importing the building with its manifest starts");
                    s.camp = added(f, s.before);
                })
                .thenWaitUntil(() -> f.await(ready(f, s.camp), "The building with its manifest is a draft"))
                .thenExecute(() -> {
                    var done = chat(f).stream().filter(l -> l.contains("已建好")).findFirst().orElse("");
                    check(test, done.contains("已按清单放置 7 个标记、写了 1 块告示牌"), "The notice counts markers and signs: " + done);
                    check(test, done.contains("形状更新移除了 1 个失去支撑的方块"), "…the floating torch the shape update removed: " + done);
                    check(test, done.contains("第 2 条告示牌") && done.contains("不是告示牌"), "…and the sign entry that names no sign: " + done);
                    // Issue 152: a new draft takes the manifest's environment, the biome over the building's chunks.
                    check(test, done.contains("已按清单设置环境：时间 0 点（不流转）、雷暴（不变化）、群系 minecraft:snowy_plains"), "…and the environment it set: " + done);
                    var imported = (LobbyLevel) draft(f, s.camp);
                    test.assertValueEqual(LobbyEnvironment.capture(imported), CAMP_ENVIRONMENT, "The new draft has the manifest's time and weather");
                    var entry = workshop(f).draft(s.camp).orElseThrow().entry();
                    check(test, entry != null && entry.x() == PLACED.x() + 3.5 && entry.y() == PLACED.y() + 1 && entry.z() == PLACED.z() + 2.5,
                            "The first central landing is the entry: " + entry);
                    enter(test, f, s.camp);
                    force(f, s.camp, PLACED, true);
                })
                .thenWaitUntil(() -> f.await(settled(f, s.camp, PLACED), "The imported building is loaded with its entities"))
                .thenExecute(() -> {
                    var level = draft(f, s.camp);
                    test.assertValueEqual(biome(level, PLACED), "minecraft:snowy_plains", "The new draft has the manifest's biome under the building");
                    // Design 1.2: where each binding form's marker stands, in local building cells.
                    var expected = List.of(
                            new Expected(MarkerSpec.flood(LobbyFunction.ASSEMBLY, Set.of()), 0.5, 1, 0.5, 0),
                            new Expected(MarkerSpec.box(LobbyFunction.COURTYARD, 1, 1, 1), 5.5, 1, 3.5, 0),
                            new Expected(MarkerSpec.simple(LobbyFunction.LANDING_CENTRAL, Binding.POINT), 3.5, 1, 2.5, 180),
                            new Expected(MarkerSpec.simple(LobbyFunction.ROLE_ZOMBIE, Binding.MODEL), 1.5, 1, 3.5, 90),
                            // Air above the gold block: the marker stands on it.
                            new Expected(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK), 3.5, 2, 1.5, 0),
                            // Stone above the tinted glass: the marker stands inside it.
                            new Expected(MarkerSpec.simple(LobbyFunction.ALTAR_LIGHT, Binding.BLOCK), 6.5, 1, 3.5, 0),
                            new Expected(MarkerSpec.simple(LobbyFunction.STATUS, Binding.TEXT), 5.5, 2, 1.5, 0));
                    var stands = markers(level, PLACED);
                    test.assertValueEqual(stands.size(), expected.size(), "One marker per manifest entry: " + stands);
                    for (var e : expected) {
                        var stand = stands.stream().filter(m -> m.entityTags().contains(MarkerTags.FUNCTION + e.spec.function().id())).findFirst().orElse(null);
                        check(test, stand != null, "A marker for " + e.spec.function().id());
                        check(test, MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok && ok.spec().equals(e.spec),
                                e.spec.function().id() + " parses back to the manifest's spec: " + stand.entityTags());
                        double x = PLACED.x() + e.x, y = PLACED.y() + e.y, z = PLACED.z() + e.z;
                        check(test, stand.getX() == x && stand.getY() == y && stand.getZ() == z,
                                e.spec.function().id() + " stands at " + x + " " + y + " " + z + ": " + stand.position());
                        check(test, Mth.degreesDifferenceAbs(stand.getYRot(), e.yaw) < 1e-3, e.spec.function().id() + " faces " + e.yaw + ": " + stand.getYRot());
                    }
                    // The flood zone resolves to the lime wool patch: its start block's material, four cells.
                    var floor = MarkerScan.previewFloor(level, area(PLACED), new Cell(PLACED.x(), PLACED.y() + 1, PLACED.z()), MarkerSpec.flood(LobbyFunction.ASSEMBLY, Set.of())).cells();
                    test.assertValueEqual(floor, Set.of(local(PLACED, 0, 0, 0), local(PLACED, 1, 0, 0), local(PLACED, 0, 0, 1), local(PLACED, 1, 0, 1)),
                            "The flood floor is the lime wool patch");
                    // update_shapes: the fences join up, the floating torch is gone.
                    checkFences(test, level, PLACED, true);
                    check(test, level.getBlockState(pos(local(PLACED, 6, 2, 0))).isAir(), "The unsupported torch was removed");
                    var sign = (SignBlockEntity) level.getBlockEntity(pos(local(PLACED, 5, 1, 1)));
                    test.assertValueEqual(lines(sign, SignTextSlot.FRONT), List.of("清单写的字", "第二行", "", ""), "The sign's front reads the manifest");
                    test.assertValueEqual(lines(sign, SignTextSlot.BACK), List.of("", "", "", ""), "An empty back clears it");
                    check(test, !sign.isWaxed(), "The sign is not waxed");
                    check(test, level.getBlockState(pos(local(PLACED, 3, 1, 1))).is(Blocks.GOLD_BLOCK), "The non-sign entry left the gold block alone");
                    checkSeats(test, level);
                    // Pasting into the draft goes through the same manifest, here without shape updates.
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                    force(f, s.camp, PASTED, true);
                    f.a.player.teleportTo(level, PASTE_AT.getX() + .5, PASTE_AT.getY(), PASTE_AT.getZ() + .5, Set.of(), 0, 0, true);
                    f.a.acknowledge();
                    f.a.client.clearPackets();
                    var pasting = workshop(f).paste(f.a.player, "loose.schem");
                    check(test, pasting.isEmpty(), "Pasting the building starts: " + pasting);
                })
                .thenWaitUntil(() -> f.await(chat(f).stream().anyMatch(l -> l.contains("建筑已贴入") || l.contains("贴入建筑失败")), "The paste finishes"))
                .thenWaitUntil(() -> f.await(settled(f, s.camp, PASTED), "The pasted building is loaded with its entities"))
                .thenExecute(() -> {
                    var done = chat(f).stream().filter(l -> l.contains("建筑已贴入") || l.contains("贴入建筑失败")).findFirst().orElse("");
                    check(test, done.contains("已按清单放置 1 个标记、写了 1 块告示牌") && !done.contains("形状更新"), "The paste follows its manifest: " + done);
                    var level = draft(f, s.camp);
                    // …except for its environment: the draft's time, weather and biomes are its builders'.
                    check(test, done.contains("贴入不改草稿的时间、天气和群系"), "The paste says its environment was left out: " + done);
                    test.assertValueEqual(LobbyEnvironment.capture((LobbyLevel) level), CAMP_ENVIRONMENT, "A paste leaves the draft's time and weather");
                    test.assertValueEqual(biome(level, PASTED), "minecraft:plains", "…and the biome where it lands, chunks from the first building");
                    checkFences(test, level, PASTED, false);
                    check(test, level.getBlockState(pos(local(PASTED, 6, 2, 0))).is(Blocks.TORCH), "Without update_shapes the torch keeps floating");
                    var stands = markers(level, PASTED);
                    check(test, stands.size() == 1 && stands.getFirst().entityTags().equals(MarkerTags.format(MarkerSpec.simple(LobbyFunction.PAGE_NEXT, Binding.CLICK)))
                            && stands.getFirst().getX() == PASTED.x() + 3.5 && stands.getFirst().getY() == PASTED.y() + 2 && stands.getFirst().getZ() == PASTED.z() + 1.5,
                            "The paste's marker stands on its gold block: " + stands);
                    var sign = (SignBlockEntity) level.getBlockEntity(pos(local(PASTED, 5, 1, 1)));
                    test.assertValueEqual(lines(sign, SignTextSlot.FRONT), List.of("贴入", "", "", ""), "The pasted sign reads its manifest");
                    test.assertValueEqual(lines(sign, SignTextSlot.BACK).getFirst(), "", "A side the manifest leaves out keeps what the file had");
                    // Design 1.4: with update_shapes, a paste updates the cells it placed and nothing that was there.
                    force(f, s.camp, JOINED, true);
                    level.setBlock(pos(local(JOINED, OLD_FENCE_AT.x(), OLD_FENCE_AT.y(), OLD_FENCE_AT.z())), OLD_FENCE, PackPlacer.FLAGS);
                    level.setBlock(pos(local(JOINED, OLD_TORCH_AT.x(), OLD_TORCH_AT.y(), OLD_TORCH_AT.z())), Blocks.TORCH.defaultBlockState(), PackPlacer.FLAGS);
                    f.a.player.teleportTo(level, JOIN_AT.getX() + .5, JOIN_AT.getY(), JOIN_AT.getZ() + .5, Set.of(), 0, 0, true);
                    f.a.acknowledge();
                    f.a.client.clearPackets();
                    var pasting = workshop(f).paste(f.a.player, "joined.schem");
                    check(test, pasting.isEmpty(), "Pasting over existing blocks starts: " + pasting);
                })
                .thenWaitUntil(() -> f.await(chat(f).stream().anyMatch(l -> l.contains("建筑已贴入") || l.contains("贴入建筑失败")), "The paste over existing blocks finishes"))
                .thenWaitUntil(() -> f.await(settled(f, s.camp, JOINED), "The building pasted over existing blocks is loaded"))
                .thenExecute(() -> {
                    var done = chat(f).stream().filter(l -> l.contains("建筑已贴入") || l.contains("贴入建筑失败")).findFirst().orElse("");
                    check(test, done.contains("形状更新移除了 1 个失去支撑的方块"), "Only the building's own floating torch is removed: " + done);
                    var level = draft(f, s.camp);
                    var fence = level.getBlockState(pos(local(JOINED, OLD_FENCE_AT.x(), OLD_FENCE_AT.y(), OLD_FENCE_AT.z())));
                    test.assertValueEqual(fence, OLD_FENCE, "The fence that was there keeps its odd state");
                    check(test, level.getBlockState(pos(local(JOINED, OLD_TORCH_AT.x(), OLD_TORCH_AT.y(), OLD_TORCH_AT.z()))).is(Blocks.TORCH),
                            "The floating torch that was there is not removed");
                    check(test, level.getBlockState(pos(local(JOINED, 6, 2, 0))).isAir(), "The building's own floating torch is removed");
                    // The pasted fences join each other, and the westmost joins the old fence beside it.
                    for (int x = 2; x <= 4; x++) {
                        var state = level.getBlockState(pos(local(JOINED, x, 1, 4)));
                        check(test, state.is(Blocks.OAK_FENCE) && state.getValue(FenceBlock.WEST) && state.getValue(FenceBlock.EAST) == (x < 4)
                                && !state.getValue(FenceBlock.NORTH) && !state.getValue(FenceBlock.SOUTH), "Pasted fence " + x + " connections: " + state);
                    }
                    force(f, s.camp, PLACED, false);
                    force(f, s.camp, PASTED, false);
                    force(f, s.camp, JOINED, false);
                    workshop(f).leave(f.a.player, null);
                    // Issue 166: a building's own seat entities come along, and its manifest binds them. A is not
                    // entered into this draft, so nothing of A's (slot, hand, place) changes; only the level goes back.
                    op(f, f.a, PermissionLevel.OWNERS);
                    s.before = ids(f);
                    f.a.client.clearPackets();
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Import("seated.schem")).isEmpty(), "Importing the building with entities starts");
                    s.seated = added(f, s.before);
                })
                .thenWaitUntil(() -> f.await(ready(f, s.seated), "The building with entities is a draft"))
                .thenExecute(() -> force(f, s.seated, PLACED, true))
                .thenWaitUntil(() -> f.await(settled(f, s.seated, PLACED), "The building with entities is loaded with them"))
                .thenExecute(() -> {
                    var done = chat(f).stream().filter(l -> l.contains("已建好")).findFirst().orElse("");
                    check(test, done.contains("保留了 2 个实体") && done.contains("大厅包不收的实体已丢弃：minecraft:end_crystal ×1"),
                            "The notice counts the entities kept and names the one dropped: " + done);
                    check(test, done.contains("已按清单放置 1 个标记"), "…and the cushion the manifest bound: " + done);
                    var level = draft(f, s.seated);
                    var box = area(PLACED);
                    var all = new AABB(box.min().x(), box.min().y(), box.min().z(), box.max().x() + 1, box.max().y() + 1, box.max().z() + 1);
                    var cushions = level.getEntities(net.minecraft.world.entity.EntityTypes.CUSHION, all, e -> true);
                    var cushionAt = local(PLACED, SEATED_CUSHION.x(), SEATED_CUSHION.y(), SEATED_CUSHION.z());
                    check(test, cushions.size() == 1 && cushions.getFirst().blockPosition().equals(pos(cushionAt)),
                            "The cushion stands where the file has it: " + cushions.stream().map(e -> e.position().toString()).toList());
                    test.assertValueEqual(cushions.getFirst().entityTags(), Set.of("hardrush.fn.assembly", "cushion"),
                            "The manifest bound it; its own binding went and its plain tag stayed");
                    var boats = level.getEntities(net.minecraft.world.entity.EntityTypes.OAK_BOAT, all, e -> true);
                    check(test, boats.size() == 1 && boats.getFirst().blockPosition().equals(pos(local(PLACED, 4, 1, 2))), "The boat came along: " + boats);
                    check(test, level.getEntities(net.minecraft.world.entity.EntityTypes.END_CRYSTAL, all, e -> true).isEmpty(), "The end crystal did not");
                    // Publishing finds the cushion as the assembly's seat.
                    var scan = MarkerScan.scan(level, box, java.util.OptionalInt.empty(), 512);
                    var seats = scan.plan() == null ? List.<dev.hardrush.core.lobby.plan.Seat>of() : scan.plan().seats(LobbyFunction.ASSEMBLY);
                    check(test, seats.size() == 1 && seats.getFirst() instanceof dev.hardrush.core.lobby.plan.Seat.Ride ride && ride.cell().equals(cushionAt),
                            "The scan reads the cushion as an assembly seat: " + seats);
                    force(f, s.seated, PLACED, false);
                    check(test, workshop(f).delete(f.a.player, s.seated).isEmpty(), "The draft with entities is deleted");
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                });
    }

    /** Where {@link #seatedBuilding} has its cushion, in local building cells. */
    private static final Cell SEATED_CUSHION = new Cell(1, 1, 3);
    private static final String SEATED_MANIFEST = """
            {"format": 1, "markers": [{"function": "assembly", "as": "seat", "at": [1, 1, 3]}]}
            """;

    /**
     * {@link SampleFiles#manifestBuilding} with entities, as WorldEdit writes them into a v2 schematic (no Offset, so
     * world and local positions agree): a cushion on the floor at {@link #SEATED_CUSHION} with a stale binding of its
     * own and a plain tag, an oak boat at (4, 1, 2) and an end crystal at (0, 1, 3), which lobby packs do not take.
     */
    private static net.minecraft.nbt.CompoundTag seatedBuilding() {
        var root = SampleFiles.manifestBuilding().tag();
        var entities = new net.minecraft.nbt.ListTag();
        var cushion = seatedEntity("minecraft:cushion", SEATED_CUSHION.x() + .5, SEATED_CUSHION.y(), SEATED_CUSHION.z() + .5);
        cushion.putIntArray("block_pos", new int[] {SEATED_CUSHION.x(), SEATED_CUSHION.y(), SEATED_CUSHION.z()});
        var tags = new net.minecraft.nbt.ListTag();
        tags.add(net.minecraft.nbt.StringTag.valueOf("hardrush.fn.courtyard"));
        tags.add(net.minecraft.nbt.StringTag.valueOf("cushion"));
        cushion.put("Tags", tags);
        entities.add(cushion);
        entities.add(seatedEntity("minecraft:oak_boat", 4.5, 1, 2.5));
        entities.add(seatedEntity("minecraft:end_crystal", .5, 1, 3.5));
        root.put("Entities", entities);
        return root;
    }

    private static net.minecraft.nbt.CompoundTag seatedEntity(String id, double x, double y, double z) {
        var entity = new net.minecraft.nbt.CompoundTag();
        entity.putString("Id", id);
        var pos = new net.minecraft.nbt.ListTag();
        for (double v : new double[] {x, y, z}) pos.add(net.minecraft.nbt.DoubleTag.valueOf(v));
        entity.put("Pos", pos);
        return entity;
    }

    private record Expected(MarkerSpec spec, double x, double y, double z, float yaw) {}

    /** The three fences in a row: the middle one joins both neighbours, the ends one each, when shapes were updated. */
    private static void checkFences(GameTestHelper test, ServerLevel level, Cell placed, boolean connected) {
        for (int x = 2; x <= 4; x++) {
            var state = level.getBlockState(pos(local(placed, x, 1, 4)));
            check(test, state.is(Blocks.OAK_FENCE), "A fence at " + x + ": " + state);
            boolean west = connected && x > 2, east = connected && x < 4;
            check(test, state.getValue(FenceBlock.WEST) == west && state.getValue(FenceBlock.EAST) == east
                    && !state.getValue(FenceBlock.NORTH) && !state.getValue(FenceBlock.SOUTH), "Fence " + x + " connections: " + state);
        }
    }

    private static Set<String> ids(HumanEntryGameTest.Fixture f) {
        var out = new HashSet<String>();
        for (var d : workshop(f).drafts()) out.add(d.id());
        return out;
    }
    private static String added(HumanEntryGameTest.Fixture f, Set<String> before) {
        var now = ids(f);
        now.removeAll(before);
        if (now.size() != 1) throw new IllegalStateException("Expected one new draft: " + now);
        return now.iterator().next();
    }

    /** A's system messages since the last {@code clearPackets}. */
    private static List<String> chat(HumanEntryGameTest.Fixture f) {
        return f.a.client.packets(ClientboundSystemChatPacket.class).stream().map(p -> p.content().getString()).toList();
    }

    private static List<String> lines(SignBlockEntity sign, SignTextSlot slot) {
        return sign.getText(slot).getMessages(false).stream().map(Component::getString).toList();
    }

    private static ServerLevel draft(HumanEntryGameTest.Fixture f, String id) { return workshop(f).level(id).orElseThrow(); }
    /**
     * Issue #160: {@code "as": "seat"} entries, applied beside the imported building (the cushion is placed first, as
     * a builder would in a draft; one that comes in the building file is the seated import's): the foot of a bed binds
     * the bed by its head, a cell with a cushion tags the cushion, and an empty cell is skipped with a notice.
     */
    private static void checkSeats(GameTestHelper test, ServerLevel level) {
        var base = local(PLACED, 0, 0, -8);
        for (int x = 0; x <= 6; x++) {
            level.setBlockAndUpdate(pos(local(base, x, -1, 0)), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(pos(local(base, x, -1, -1)), Blocks.STONE.defaultBlockState());
            for (int y = 0; y < 2; y++) for (int z = -1; z <= 0; z++) level.setBlockAndUpdate(pos(local(base, x, y, z)), Blocks.AIR.defaultBlockState());
        }
        ProtectionGameTest.placeBed(level, pos(base), net.minecraft.core.Direction.NORTH);
        var cushion = java.util.Objects.requireNonNull(net.minecraft.world.entity.EntityTypes.CUSHION.create(level,
                new net.minecraft.world.entity.EntitySpawnRequest(net.minecraft.world.entity.EntitySpawnReason.COMMAND, true)));
        var at = pos(local(base, 3, 0, 0));
        cushion.snapTo(at.getX() + .5, at.getY(), at.getZ() + .5, 0, 0);
        check(test, level.addFreshEntity(cushion), "The cushion stands beside the building");
        dev.hardrush.core.lobby.plan.BuildManifest manifest;
        try {
            manifest = dev.hardrush.lobby.pack.imports.BuildManifestJson.parse("""
                    {"format": 1, "markers": [
                      {"function": "assembly", "as": "seat", "at": [0, 0, 0]},
                      {"function": "assembly", "as": "seat", "at": [3, 0, 0]},
                      {"function": "assembly", "as": "seat", "at": [6, 0, 0]}]}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8), "seats.hardrush.json");
        } catch (dev.hardrush.lobby.pack.PackException e) { throw new AssertionError(e); }
        var applied = dev.hardrush.lobby.pack.imports.BuildManifestPlacer.apply(level, manifest, base);
        test.assertValueEqual(applied.markers(), 2, "The bed and the cushion are bound");
        check(test, applied.issues().size() == 1 && applied.issues().getFirst().kind() == dev.hardrush.lobby.pack.imports.ImportIssue.Kind.NOT_A_SEAT,
                "The empty cell is skipped as no seat: " + applied.issues());
        var head = pos(base).north();
        var stands = level.getEntitiesOfClass(ArmorStand.class, new AABB(head.above()), dev.hardrush.lobby.pack.MarkerStands::is);
        check(test, stands.size() == 1 && stands.getFirst().entityTags().containsAll(Set.of("hardrush.fn.assembly", "hardrush.as.seat")),
                "The bed's foot binds the bed by its head: " + stands.stream().map(ArmorStand::entityTags).toList());
        test.assertValueEqual(cushion.entityTags(), Set.of("hardrush.fn.assembly"), "The cushion in the cell is tagged");
        for (var stand : stands) stand.discard();
        cushion.discard();
    }
    private static Cell local(Cell placed, int x, int y, int z) { return placed.offset(x, y, z); }
    private static BlockPos pos(Cell c) { return new BlockPos(c.x(), c.y(), c.z()); }
    /** The building's cells with a margin above, where its markers stand. */
    private static Box area(Cell placed) {
        return new Box(placed, placed.offset(SampleFiles.MANIFEST_W - 1, SampleFiles.MANIFEST_H, SampleFiles.MANIFEST_L - 1));
    }
    private static List<ArmorStand> markers(ServerLevel level, Cell placed) {
        var box = area(placed);
        return level.getEntitiesOfClass(ArmorStand.class, new AABB(box.min().x(), box.min().y(), box.min().z(),
                box.max().x() + 1, box.max().y() + 1, box.max().z() + 1), MarkerStands::is);
    }

    /** Test logins load no chunks around themselves; force the building's as a client standing there would. */
    private static void force(HumanEntryGameTest.Fixture f, String id, Cell placed, boolean on) {
        var level = draft(f, id);
        var box = area(placed);
        for (int cx = box.min().x() >> 4; cx <= box.max().x() >> 4; cx++)
            for (int cz = box.min().z() >> 4; cz <= box.max().z() >> 4; cz++) level.setChunkForced(cx, cz, on);
    }
    private static boolean settled(HumanEntryGameTest.Fixture f, String id, Cell placed) {
        var level = draft(f, id);
        var box = area(placed);
        for (int cx = box.min().x() >> 4; cx <= box.max().x() >> 4; cx++)
            for (int cz = box.min().z() >> 4; cz <= box.max().z() >> 4; cz++)
                if (!level.areEntitiesLoaded(new ChunkPos(cx, cz).pack())) return false;
        return true;
    }

    private static void check(GameTestHelper test, boolean condition, String message) {
        if (!condition) System.out.println("Workshop manifest step failed: " + message);
        test.assertTrue(condition, message);
    }
}
