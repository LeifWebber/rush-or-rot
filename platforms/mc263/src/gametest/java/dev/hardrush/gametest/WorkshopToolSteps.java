package dev.hardrush.gametest;

import static dev.hardrush.gametest.WorkshopGameTest.enter;
import static dev.hardrush.gametest.WorkshopGameTest.labels;
import static dev.hardrush.gametest.WorkshopGameTest.op;
import static dev.hardrush.gametest.WorkshopGameTest.ready;
import static dev.hardrush.gametest.WorkshopGameTest.workshop;

import dev.hardrush.HardRushProperties;
import dev.hardrush.core.lobby.plan.Binding;
import dev.hardrush.core.lobby.plan.Box;
import dev.hardrush.core.lobby.plan.Cell;
import dev.hardrush.core.lobby.plan.FallbackSites;
import dev.hardrush.core.lobby.plan.LobbyPlanValidator;
import dev.hardrush.core.lobby.plan.LobbyPlan;
import dev.hardrush.core.lobby.plan.Model;
import dev.hardrush.core.lobby.plan.PackBiomes;
import dev.hardrush.core.lobby.plan.PackEnvironment;
import dev.hardrush.core.lobby.plan.PackManifest;
import dev.hardrush.core.lobby.plan.PackMaps;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.lobby.plan.TextSlot;
import dev.hardrush.core.lobby.plan.Trigger;
import dev.hardrush.core.lobby.plan.Zone;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.MarkerSpec;
import dev.hardrush.core.lobby.plan.MarkerTags;
import dev.hardrush.core.lobby.plan.ProblemKind;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.lobby.ButtonMenu;
import dev.hardrush.lobby.pack.LobbyInstall;
import dev.hardrush.lobby.pack.LobbyStorage;
import dev.hardrush.lobby.pack.MarkerScan;
import dev.hardrush.lobby.pack.MarkerStands;
import dev.hardrush.lobby.pack.PackContents;
import dev.hardrush.lobby.pack.PackFile;
import dev.hardrush.lobby.pack.PackLimits;
import dev.hardrush.lobby.pack.imports.SampleFiles;
import dev.hardrush.lobby.workshop.Toolkit;
import dev.hardrush.lobby.workshop.Workshop;
import dev.hardrush.world.LobbyDimension;
import dev.hardrush.world.LobbyEnvironment;
import dev.hardrush.world.LobbyLevel;
import dev.hardrush.world.LobbyWorld;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The workshop's tools, publishing and imports (design 4.4, 9, 11.5, 19), appended to {@link WorkshopGameTest}'s
 * sequence so they share its production lifecycle and logins. Operator A builds in the draft made from the current
 * lobby ({@code draft1}); the blank draft is {@code draft2}.
 */
final class WorkshopToolSteps {
    /** A work site far from the camp, outside the range publishing will use. */
    private static final BlockPos SITE = new BlockPos(100, 100, 100);
    /** Where the new rules lectern goes: inside the shrunk range, clear of the camp. */
    private static final BlockPos NEW_LECTERN = new BlockPos(45, 64, 45);
    private static final int CENTER = 8, DIAMETER = 96, BOTTOM = 60;
    /** Issue #160: the foot of the first assembly bed, on a floor in the air inside the shrunk range, far above the camp's own seats. */
    private static final BlockPos SEATS = new BlockPos(30, 90, -30);

    private static final class State {
        PackBiomes farBiomes;
        /** The seats-only camp's pack: draft1's first publish, under a new id at v1. */
        Path seatsOnly;
        WorkshopGameTest.Body before;
        BlockPos oldLectern;
        final List<Object[]> assembly = new ArrayList<>();
        Interaction box;
        Display.BlockDisplay statue;
        ArmorStand flood, volume;
        Entity cushion, boat, cow;
        /** Issue #168: a boat tied to a fence, and the knot holding it. */
        net.minecraft.world.entity.vehicle.boat.AbstractBoat tied;
        net.minecraft.world.entity.decoration.LeashFenceKnotEntity knot;
        Path pack;
        LobbyPlan far;
        /** The library before the failing publish; the published camp. */
        Set<String> library;
        Path first;
        /** Issue 151: the four pictures hung in the far draft; every map id seen so far; the two installs of its pack. */
        final List<byte[]> pictures = new ArrayList<>();
        final Set<Integer> mapIds = new java.util.HashSet<>();
        final List<LobbyInstall> installs = new ArrayList<>();
        final List<LobbyInstall.Outcome> installed = new ArrayList<>();
        final List<Path> scratch = new ArrayList<>();
        String fromMaps;
    }

    private WorkshopToolSteps() {}

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        var farLocker = new java.util.concurrent.atomic.AtomicReference<BlockPos>();
        sequence.thenExecute(() -> {
                    s.before = WorkshopGameTest.Body.of(f.a.player);
                    s.oldLectern = LobbyPlanFixtures.block(f.server, LobbyFunction.RULES);
                    enter(test, f, "draft1");
                    teleport(f, SITE.getX() + .5, SITE.getY() + 1, SITE.getZ() + 3.5);
                    // Test logins load no chunks around themselves; force the work site as a real client's view would.
                    for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
                        draft(f, "draft1").setChunkForced((SITE.getX() >> 4) + dx, (SITE.getZ() >> 4) + dz, true);
                })
                // Entities only join a chunk whose entity section is loaded, as around a player who has been there a moment.
                .thenWaitUntil(() -> f.await(settled(f, "draft1", SITE), "The work site is loaded around the builder"))
                .thenExecute(() -> {
                    var level = draft(f, "draft1");
                    for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) level.setBlockAndUpdate(SITE.offset(x, 0, z), Blocks.GOLD_BLOCK.defaultBlockState());
                    // Design 4.4 item 3: the wand on a block lists what it can be bound as.
                    f.a.player.getInventory().setSelectedSlot(Toolkit.WAND_SLOT);
                    useOn(f, SITE);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    check(test, ButtonMenu.isMenu(f.a.player), "The wand on a block opens its menu");
                    var labels = labels(f.a.player);
                    check(test, labels.contains("把这个方块绑定为【规则】") && labels.contains("在这里创建点击范围"), "Click functions are offered for any block: " + labels);
                    checkNot(test, labels.stream().anyMatch(l -> l.contains("试炼宝库") || l.contains("状态牌")), "Vaults and signs only on their own blocks: " + labels);
                    click(test, f, "把这个方块绑定为【规则】");
                    var marker = markers(draft(f, "draft1"), new AABB(SITE.above())).stream().findFirst().orElse(null);
                    check(test, marker != null && marker.entityTags().containsAll(Set.of(MarkerTags.MARKER, "hardrush.fn.rules", "hardrush.as.click")),
                            "A click marker stands on the block: " + (marker == null ? null : marker.entityTags()));
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "Choosing closes the menu");
                    useOn(f, SITE.offset(2, 0, 2));
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> click(test, f, "在这里创建点击范围"))
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> click(test, f, "宽 2 × 高 2"))
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    click(test, f, "点击范围绑定为【上一页】");
                    var boxes = draft(f, "draft1").getEntitiesOfClass(Interaction.class, new AABB(SITE.offset(2, 1, 2)).inflate(.5));
                    test.assertValueEqual(boxes.size(), 1, "An interaction box stands on the block");
                    s.box = boxes.getFirst();
                    check(test, s.box.entityTags().equals(Set.of("hardrush.fn.page_prev")), "…tagged as the click function: " + s.box.entityTags());
                    test.assertValueEqual((double) s.box.getBbWidth(), 2.0, "…2 wide");
                    test.assertValueEqual((double) s.box.getBbHeight(), 2.0, "…2 high");
                    // The wand on an entity: bind, then unbind.
                    var level = draft(f, "draft1");
                    s.statue = new Display.BlockDisplay(EntityTypes.BLOCK_DISPLAY, level);
                    s.statue.snapTo(SITE.getX() - 1.5, SITE.getY() + 1, SITE.getZ() + .5, 0, 0);
                    level.addFreshEntity(s.statue);
                    interact(f, s.statue);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    var labels = labels(f.a.player);
                    check(test, labels.contains("绑定为【战绩】") && labels.stream().noneMatch(l -> l.contains("状态牌")),
                            "Click functions for any entity, text ones only for text displays: " + labels);
                    click(test, f, "绑定为【战绩】");
                    check(test, s.statue.entityTags().equals(Set.of("hardrush.fn.history")), "The statue is a history trigger: " + s.statue.entityTags());
                    interact(f, s.statue);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    click(test, f, "移除绑定 【战绩】");
                    check(test, s.statue.entityTags().isEmpty(), "Unbound again: " + s.statue.entityTags());
                    // Issue #168: an entity that cannot carry a function gets no binding menu, and is told why at once. A
                    // cow goes into the pack but walks away from any anchor.
                    var cow = java.util.Objects.requireNonNull(EntityTypes.COW.create(draft(f, "draft1"), net.minecraft.world.entity.EntitySpawnReason.COMMAND));
                    cow.setNoAi(true);
                    cow.snapTo(SITE.getX() + 1.5, SITE.getY() + 1, SITE.getZ() + 1.5, 0, 0);
                    draft(f, "draft1").addFreshEntity(cow);
                    interact(f, cow);
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "The wand on a cow opens no menu: " + labels(f.a.player));
                    var told = dev.hardrush.lobby.LobbyInteractions.get(f.server).orElseThrow().hints(f.a.player).current(System.nanoTime() / 1_000_000).orElse("");
                    check(test, told.contains("生物会走动"), "…and says why: " + told);
                    check(test, cow.entityTags().stream().noneMatch(t -> t.startsWith(MarkerTags.PREFIX)), "The cow carries no binding: " + cow.entityTags());
                    // Old tags on such an entity (an older draft, a command): the wand offers their removal and nothing else.
                    cow.addTag(MarkerTags.FUNCTION + LobbyFunction.RULES.id());
                    s.cow = cow;
                    interact(f, cow);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    check(test, ButtonMenu.isMenu(f.a.player), "The wand on a tagged cow opens its menu");
                    var labels = labels(f.a.player);
                    check(test, labels.contains("移除绑定 【规则】") && labels.stream().noneMatch(l -> l.startsWith("绑定为") || l.startsWith("批量")),
                            "…offering only the unbinding: " + labels);
                    click(test, f, "移除绑定 【规则】");
                    check(test, s.cow.entityTags().stream().noneMatch(t -> t.startsWith(MarkerTags.PREFIX)), "The cow's binding is gone: " + s.cow.entityTags());
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "Unbinding closes the menu");
                    s.cow.discard();
                    s.cow = null;
                    interact(f, s.box);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    click(test, f, "移除绑定 【上一页】");
                    check(test, s.box.entityTags().isEmpty(), "The interaction box is unbound: " + s.box.entityTags());
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "Unbinding closes the menu");
                    // Design 4.4 item 4: a block in hand toggles a flood marker's materials.
                    var level = draft(f, "draft1");
                    s.flood = MarkerStands.spawn(level, MarkerSpec.flood(LobbyFunction.ASSEMBLY, Set.of()), SITE.getX() - .5, SITE.getY() + 1, SITE.getZ() - .5, 0);
                    s.volume = MarkerStands.spawn(level, MarkerSpec.box(LobbyFunction.COURTYARD, 2, 2, 2), SITE.getX() + 1.5, SITE.getY() + 1, SITE.getZ() - .5, 0);
                    f.a.player.getInventory().setSelectedSlot(0);
                    f.a.player.getInventory().setItem(0, new ItemStack(Items.STONE));
                    interact(f, s.flood);
                    check(test, s.flood.entityTags().contains("hardrush.mat.minecraft+stone"), "Stone is now a floor material: " + s.flood.entityTags());
                    check(test, f.a.player.getInventory().getItem(0).is(Items.STONE) && s.flood.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND).isEmpty(),
                            "Nothing was handed to the armor stand");
                    interact(f, s.flood);
                    checkNot(test, s.flood.entityTags().contains("hardrush.mat.minecraft+stone"), "…and removed again: " + s.flood.entityTags());
                    f.a.player.getInventory().setItem(0, ItemStack.EMPTY);
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "No menu before the box marker: " + labels(f.a.player));
                    interact(f, s.volume);
                    check(test, labels(f.a.player).contains("宽 +5"), "The size menu opens at once: " + labels(f.a.player));
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    check(test, ButtonMenu.isMenu(f.a.player), "An empty hand on a box marker opens the size menu");
                    click(test, f, "宽 +5");
                    check(test, s.volume.entityTags().contains("hardrush.box.7.2.2") && s.volume.entityTags().stream().filter(t -> t.startsWith(MarkerTags.BOX)).count() == 1,
                            "The width grows by 5: " + s.volume.entityTags());
                    f.a.player.closeContainer();
                    // Design 4.4 item 5: breaking a bound block takes its marker along.
                    check(test, f.a.player.gameMode.destroyBlock(SITE), "The builder breaks the bound block");
                    check(test, markers(draft(f, "draft1"), new AABB(SITE.above())).isEmpty(), "The marker on it went too");
                    // Design 4.4 item 1: a dropped toolbox comes back.
                    f.a.player.getInventory().setItem(Toolkit.TOOLBOX_SLOT, ItemStack.EMPTY);
                })
                .thenWaitUntil(() -> f.await(Toolkit.kind(f.a.player.getInventory().getItem(Toolkit.TOOLBOX_SLOT)).isPresent(), "The toolbox returns"))
                .thenExecute(() -> {
                    // The hotbar checklist opens the toolbox's checklist page, as the bottom row's button does.
                    var inventory = f.a.player.getInventory();
                    inventory.setSelectedSlot(Toolkit.CHECKLIST_SLOT);
                    f.a.player.connection.handleUseItem(new net.minecraft.network.protocol.game.ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                    check(test, ButtonMenu.isMenu(f.a.player), "The checklist opens a chest menu");
                    var labels = labels(f.a.player);
                    check(test, labels.stream().anyMatch(l -> l.startsWith("问题【")) && labels.contains("返回") && labels.get(51).startsWith("验收清单"),
                            "…on the checklist page: " + labels);
                    f.a.player.closeContainer();
                })
                .thenExecute(() -> {
                    // Every other tool may be thrown away for good.
                    for (int slot : new int[] {Toolkit.MANUAL_SLOT, Toolkit.WAND_SLOT, Toolkit.CHECKLIST_SLOT, Toolkit.PUBLISH_SLOT})
                        f.a.player.getInventory().setItem(slot, ItemStack.EMPTY);
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    var inventory = f.a.player.getInventory();
                    for (int slot : new int[] {Toolkit.MANUAL_SLOT, Toolkit.WAND_SLOT, Toolkit.CHECKLIST_SLOT, Toolkit.PUBLISH_SLOT})
                        check(test, inventory.getItem(slot).isEmpty(), "A thrown-away tool stays away: slot " + slot + " " + inventory.getItem(slot));
                    inventory.setSelectedSlot(Toolkit.TOOLBOX_SLOT);
                    f.a.player.connection.handleUseItem(new net.minecraft.network.protocol.game.ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                    var labels = labels(f.a.player);
                    check(test, labels.get(0).startsWith("标记：") && labels.get(6).equals("领取绑定杖") && labels.get(9).startsWith("把范围中心")
                            && labels.get(18).startsWith("环境") && labels.get(20).equals("贴入建筑文件") && labels.get(21).equals("大厅信息") && labels.get(27).startsWith("步行预览"),
                            "The toolbox goes row by row: " + labels);
                    check(test, labels.get(50).equals("工坊手册") && labels.get(51).startsWith("验收清单") && labels.get(52).startsWith("发布书")
                            && labels.get(53).equals("离开工坊"), "Its bottom row: " + labels.subList(45, 54));
                    click(test, f, "领取绑定杖");
                    check(test, Toolkit.kind(inventory.getItem(Toolkit.WAND_SLOT)).filter("wand"::equals).isPresent(), "The wand is back in its slot");
                    f.a.player.containerMenu.clicked(52, 0, ContainerInput.PICKUP, f.a.player);
                    check(test, Toolkit.kind(inventory.getItem(Toolkit.PUBLISH_SLOT)).filter("publish"::equals).isPresent(), "The publish book is back in its slot");
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "…and the toolbox closed for it to be opened");
                })
                .thenExecute(() -> {
                    // Issue #162: a block in hand gives a box marker materials the way it does a flood marker.
                    f.a.player.getInventory().setSelectedSlot(0);
                    f.a.player.getInventory().setItem(0, new ItemStack(Items.GOLD_BLOCK));
                    interact(f, s.volume);
                    check(test, s.volume.entityTags().contains("hardrush.mat.minecraft+gold_block"), "Gold is now the box's only floor: " + s.volume.entityTags());
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "A block in hand opens no size menu");
                    var picked = ((MarkerTags.Ok) MarkerTags.parseMarker(s.volume.entityTags())).spec();
                    var floor = MarkerScan.previewFloor(draft(f, "draft1"), new Box(cell(SITE.offset(-16, -16, -16)), cell(SITE.offset(16, 16, 16))),
                            cell(s.volume.blockPosition()), picked);
                    check(test, !floor.cells().isEmpty() && floor.cells().stream().allMatch(c -> c.y() == SITE.getY()),
                            "The box picks the gold under it: " + floor.cells());
                    interact(f, s.volume);
                    checkNot(test, s.volume.entityTags().stream().anyMatch(t -> t.startsWith(MarkerTags.MATERIAL)), "…and drops it again: " + s.volume.entityTags());
                    emptyBoxIsReportedAtItsMarker(test, f);
                    f.a.player.getInventory().setItem(0, ItemStack.EMPTY);
                    // Design 4.6: sneaking turns an archive stand's rank, skipping the ranks the draft's other stands hold.
                    var archive = new ArrayList<ArmorStand>();
                    for (int dx : new int[] {-2, 0, 2})
                        archive.add(MarkerStands.spawn(draft(f, "draft1"), MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT),
                                SITE.getX() + dx + .5, SITE.getY() + 1, SITE.getZ() + 1.5, 180));
                    var west = archive.get(0);
                    var middle = archive.get(1);
                    f.a.player.setShiftKeyDown(true);
                    interact(f, west);
                    check(test, west.entityTags().contains("hardrush.rank.1"), "The first sneak-click gives the first place: " + west.entityTags());
                    check(test, "【档案展位】第 1 名".equals(west.getCustomName().getString()) && west.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).is(Items.GOLD_BLOCK),
                            "…which its name and gold head show: " + west.getCustomName().getString());
                    interact(f, middle);
                    check(test, middle.entityTags().contains("hardrush.rank.2"), "The first place is taken, so the next stand gets the second: " + middle.entityTags());
                    interact(f, west);
                    check(test, west.entityTags().contains("hardrush.rank.3") && west.entityTags().stream().filter(t -> t.startsWith(MarkerTags.RANK)).count() == 1,
                            "Turning on skips the taken second place: " + west.entityTags());
                    f.a.player.setShiftKeyDown(false);
                    interact(f, west);
                    check(test, west.entityTags().contains("hardrush.rank.3"), "A plain click only describes the stand");
                    var plan = MarkerScan.preview(draft(f, "draft1"), new Box(cell(SITE.offset(-8, -8, -8)), cell(SITE.offset(8, 8, 8))), 256).plan();
                    test.assertValueEqual(plan.archiveRanks().size(), 2, "The scan reads both ranks");
                    var order = plan.archiveStands().stream().map(p -> p.x()).toList();
                    test.assertValueEqual(order, List.of(SITE.getX() + 2.5, SITE.getX() + .5, SITE.getX() - 1.5),
                            "The unranked stand fills the free first place, the ranked ones keep theirs");
                    archive.forEach(Entity::discard);
                    // Issue #162: the wand binds a block as a flood zone of any function that takes zones.
                    f.a.player.getInventory().setSelectedSlot(Toolkit.WAND_SLOT);
                    useOn(f, SITE.offset(-2, 0, -2));
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    var labels = labels(f.a.player);
                    for (var zone : List.of(LobbyFunction.ASSEMBLY, LobbyFunction.COURTYARD, LobbyFunction.ALTAR_PAD))
                        check(test, labels.contains("以这个方块为起点绑定为【" + zone.displayName() + "】连片区域"), "Every zone function is offered: " + labels);
                    click(test, f, "以这个方块为起点绑定为【集结区】连片区域");
                    checkNot(test, ButtonMenu.isMenu(f.a.player), "Choosing closes the menu");
                    var target = SITE.offset(-2, 0, -2);
                    var placed = markers(draft(f, "draft1"), new AABB(target.above()));
                    test.assertValueEqual(placed.size(), 1, "One marker stands on the block");
                    var marker = placed.getFirst();
                    var spec = MarkerSpec.flood(LobbyFunction.ASSEMBLY, Set.of());
                    // Just what the toolbox's flood marker placed on this block makes (see aMarkerItemPlacesTheSameMarkerAsSpawningOne).
                    test.assertValueEqual(marker.entityTags(), MarkerTags.format(spec), "The toolbox flood marker's tags");
                    test.assertValueEqual(marker.position(), Vec3.atBottomCenterOf(target.above()), "Standing on the block's top centre");
                    test.assertValueEqual(marker.getCustomName().getString(), "【集结区】连片区域", "Named like the toolbox marker");
                    check(test, Math.abs(marker.getYRot() % 45) < 1e-3, "Facing the builder in 45° steps: " + marker.getYRot());
                    var floor = MarkerScan.previewFloor(draft(f, "draft1"), new Box(cell(SITE.offset(-16, -16, -16)), cell(SITE.offset(16, 16, 16))),
                            cell(marker.blockPosition()), spec);
                    test.assertValueEqual(floor.cells().size(), 24, "It floods the gold square but the broken middle");
                    marker.discard();
                    // Back to slot 0, where the later steps hand the builder marker items to place.
                    f.a.player.getInventory().setSelectedSlot(0);
                    // Issue #168: clearing mobs keeps a boat tied to a fence tied. A pack holds no leash knot, but the
                    // draft's live one is what holds the boat. A cow shows the clearing ran.
                    var level = draft(f, "draft1");
                    for (int x = 5; x <= 7; x++) for (int z = -1; z <= 3; z++) level.setBlockAndUpdate(SITE.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(SITE.offset(6, 0, 0), Blocks.OAK_FENCE.defaultBlockState());
                    s.knot = net.minecraft.world.entity.decoration.LeashFenceKnotEntity.getOrCreateKnot(level, SITE.offset(6, 0, 0));
                    s.tied = (net.minecraft.world.entity.vehicle.boat.AbstractBoat) seatEntity(level, EntityTypes.OAK_BOAT, SITE.offset(6, 0, 2));
                    s.tied.setLeashedTo(s.knot, true);
                    s.cow = seatEntity(level, EntityTypes.COW, SITE.offset(5, 0, 3));
                    check(test, s.tied.getLeashHolder() == s.knot, "The boat is tied to the fence");
                    var cleared = new int[] {-1};
                    check(test, workshop(f).clearMobs(f.a.player, n -> cleared[0] = n).isEmpty(), "Clearing mobs runs");
                    check(test, cleared[0] >= 1 && s.cow.isRemoved(), "The cow went: " + cleared[0]);
                    check(test, !s.knot.isRemoved(), "The leash knot stays");
                })
                // The boat checks its leash on its own tick.
                .thenIdle(3)
                .thenExecute(() -> {
                    check(test, s.tied.getLeashHolder() == s.knot && !s.knot.isRemoved(), "The boat is still tied: " + s.tied.getLeashHolder());
                    var level = draft(f, "draft1");
                    var leads = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(SITE.offset(6, 0, 1)).inflate(8),
                            item -> item.getItem().is(Items.LEAD));
                    check(test, leads.isEmpty(), "No lead dropped: " + leads);
                    s.tied.discard();
                    s.knot.discard();
                    level.setBlockAndUpdate(SITE.offset(6, 0, 0), Blocks.AIR.defaultBlockState());
                    for (int x = 5; x <= 7; x++) for (int z = -1; z <= 3; z++) level.setBlockAndUpdate(SITE.offset(x, -1, z), Blocks.AIR.defaultBlockState());
                })
                .thenExecute(() -> {
                    // The build range around the camp (design 11.1, 19.1).
                    teleport(f, CENTER + .5, 80, CENTER + .5);
                    force(f, "draft1", true);
                    check(test, workshop(f).setCenter(f.a.player).isEmpty(), "Centre set");
                    check(test, workshop(f).resize(f.a.player, -160).isEmpty(), "Range shrunk");
                    var draft = workshop(f).draft("draft1").orElseThrow();
                    check(test, draft.borderCenterX() == CENTER && draft.borderCenterZ() == CENTER && draft.borderDiameter() == DIAMETER, "Range recorded: " + draft);
                    test.assertValueEqual(draft(f, "draft1").getWorldBorder().getSize(), (double) DIAMETER, "The world border follows");
                })
                // The default pack's own locker stands between its vaults (design 寄存柜 6). Taken away, with its marker,
                // the draft lacks one; bound again beside the vaults, the camp can publish.
                .thenWaitUntil(() -> f.await(settled(f, "draft1", LobbyPlanFixtures.block(f.server, LobbyFunction.VAULT)), "The vaults are loaded"))
                .thenExecute(() -> {
                    var level = draft(f, "draft1");
                    var own = LobbyPlanFixtures.block(f.server, LobbyFunction.LOCKER);
                    check(test, level.getBlockState(own).is(Blocks.ENDER_CHEST), "The draft has the default pack's locker at " + own);
                    var bound = markers(level, new AABB(own).inflate(1)).stream().filter(m -> m.entityTags().contains("hardrush.fn.locker")).toList();
                    check(test, bound.size() == 1, "…bound by one marker: " + bound);
                    bound.forEach(Entity::discard);
                    level.setBlockAndUpdate(own, Blocks.AIR.defaultBlockState());
                })
                // A locker bound too far from a vault is only a reminder (design 寄存柜 6): it never blocks publishing.
                .thenExecute(() -> farLocker.set(placeLocker(test, f, draft(f, "draft1"), false)))
                .thenWaitUntil(() -> f.await(workshop(f).checkNow("draft1").orElseThrow().stream().anyMatch(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER),
                        "The far locker is reported: " + workshop(f).checkNow("draft1").orElseThrow()))
                .thenExecute(() -> {
                    var problems = workshop(f).checkNow("draft1").orElseThrow();
                    check(test, problems.stream().anyMatch(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER && p.severity() == Severity.WARNING),
                            "A far locker is a warning: " + problems);
                    checkNot(test, problems.stream().anyMatch(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER && p.severity() == Severity.ERROR),
                            "A far locker does not block publishing: " + problems);
                    var level = draft(f, "draft1");
                    var spot = farLocker.get();
                    markers(level, new AABB(spot).inflate(1)).stream().filter(m -> m.entityTags().contains("hardrush.fn.locker")).forEach(net.minecraft.world.entity.Entity::discard);
                    level.setBlockAndUpdate(spot, Blocks.AIR.defaultBlockState());
                })
                .thenExecute(() -> placeLocker(test, f, draft(f, "draft1"), true))
                // The light check sees the whole camp once its chunks and entities are loaded around the builder.
                .thenWaitUntil(() -> f.await(workshop(f).checkNow("draft1").orElseThrow().stream().noneMatch(p -> p.severity() == Severity.ERROR),
                        "The camp passes the light check: " + workshop(f).checkNow("draft1").orElseThrow()))
                .thenExecute(() -> {
                    check(test, workshop(f).draft("draft1").orElseThrow().entry() != null, "The central landing becomes the entry");
                    checkNot(test, workshop(f).checkNow("draft1").orElseThrow().stream().anyMatch(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER),
                            "The locker beside the vaults is near enough to both");
                    // Publishing without any assembly zone fails and writes nothing (design 9).
                    for (var marker : markers(draft(f, "draft1"), new AABB(-64, -64, -64, 80, 320, 80))) {
                        if (!marker.entityTags().contains("hardrush.fn.assembly")) continue;
                        s.assembly.add(new Object[] {Set.copyOf(marker.entityTags()), marker.position(), marker.getYRot()});
                        marker.discard();
                    }
                    checkNot(test, s.assembly.isEmpty(), "The camp has assembly markers");
                    check(test, workshop(f).publish(f.a.player, "draft1").isPresent(), "Builders who are no workshop administrators cannot publish");
                    op(f, f.a, PermissionLevel.OWNERS);
                    s.library = library(f);
                    // The draft was made from the current lobby, the camp the mod ships: its id stays the mod's, so
                    // the draft starts a lobby of its own rather than every server's default-v<n+1> (#147).
                    var lobby = LobbyWorld.open(f.server).installation().orElseThrow().pack();
                    check(test, dev.hardrush.lobby.pack.BundledPacks.ships(lobby.id()), "The installed camp is the mod's: " + lobby.id());
                    check(test, workshop(f).draft("draft1").orElseThrow().packId() == null, "A draft from the mod's camp continues no pack");
                    check(test, workshop(f).nextPublishFile("draft1").isEmpty(), "…so its first publish makes up a new id");
                    check(test, workshop(f).setNewLobby(f.a.player, "draft1", true).isPresent(), "…and there is nothing to switch to a new lobby");
                    check(test, workshop(f).publish(f.a.player, "draft1").isEmpty(), "Publishing starts");
                })
                .thenWaitUntil(() -> f.await(state(f, "draft1").startsWith("FAILED"), "Publishing without an assembly zone fails"))
                .thenExecute(() -> {
                    check(test, state(f, "draft1").contains("集结区"), "The missing assembly is named: " + state(f, "draft1"));
                    test.assertValueEqual(library(f), s.library, "Nothing was written");
                    // Issue #160: seats alone make an assembly. Two beds, a cushion and a boat on a floor of their own.
                    var level = draft(f, "draft1");
                    for (int x = -1; x <= 7; x++) for (int z = -2; z <= 2; z++) {
                        level.setBlockAndUpdate(SEATS.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                        for (int y = 0; y < 3; y++) level.setBlockAndUpdate(SEATS.offset(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                    ProtectionGameTest.placeBed(level, SEATS, Direction.NORTH);
                    ProtectionGameTest.placeBed(level, SEATS.east(2), Direction.NORTH);
                    s.cushion = seatEntity(level, EntityTypes.CUSHION, SEATS.east(4));
                    s.boat = seatEntity(level, EntityTypes.OAK_BOAT, SEATS.east(6));
                    teleport(f, SEATS.getX() + 3.5, SEATS.getY(), SEATS.getZ() + 2.5);
                    f.a.player.getInventory().setSelectedSlot(Toolkit.WAND_SLOT);
                    useOn(f, SEATS);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    var labels = labels(f.a.player);
                    check(test, labels.contains("把这张床绑定为【集结区】席位"), "A bed binds as an assembly seat: " + labels);
                    click(test, f, "批量：附近 16 格内没绑定的床都绑定为【集结区】席位");
                    var level = draft(f, "draft1");
                    for (var head : List.of(SEATS.north(), SEATS.east(2).north())) {
                        var placed = markers(level, new AABB(head.above()));
                        check(test, placed.size() == 1 && placed.getFirst().entityTags().containsAll(Set.of("hardrush.fn.assembly", "hardrush.as.seat")),
                                "One batch binds both beds, by their heads: " + placed.stream().map(Entity::entityTags).toList());
                    }
                    // The foot half of a bound bed offers to unbind it.
                    useOn(f, SEATS.east(2));
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    var labels = labels(f.a.player);
                    check(test, labels.contains("移除绑定 【集结区】席位") && labels.stream().noneMatch(l -> l.startsWith("把这张床") || l.startsWith("批量")),
                            "A bound bed only offers its unbinding: " + labels);
                    f.a.player.closeContainer();
                    interact(f, s.cushion);
                })
                .thenWaitUntil(() -> f.await(cooled(), "Button cooldown"))
                .thenExecute(() -> {
                    var labels = labels(f.a.player);
                    check(test, labels.getFirst().equals("绑定为【集结区】席位"), "A cushion offers its seat functions first: " + labels);
                    click(test, f, "批量：附近 16 格内没绑定的坐垫、船和矿车都绑定为【集结区】席位");
                    for (var seat : List.of(s.cushion, s.boat))
                        check(test, seat.entityTags().equals(Set.of("hardrush.fn.assembly")), "One batch tags the cushion and the boat: " + seat.entityTags());
                    var problems = workshop(f).checkNow("draft1").orElseThrow();
                    checkNot(test, problems.stream().anyMatch(p -> p.severity() == Severity.ERROR), "Seats alone are an assembly: " + problems);
                    check(test, problems.stream().anyMatch(p -> p.severity() == Severity.WARNING && p.message().matches("【集结区】只有 \\d+ 个席位，最多 \\d+ 人能准备，建议至少 8 个")),
                            "…that tells how many it seats: " + problems);
                    check(test, workshop(f).publish(f.a.player, "draft1").isEmpty(), "Publishing the seats-only camp starts");
                })
                .thenWaitUntil(() -> f.await(state(f, "draft1").startsWith("DONE") || state(f, "draft1").startsWith("FAILED"), "The seats-only camp is published"))
                .thenExecute(() -> {
                    check(test, state(f, "draft1").startsWith("DONE"), "A camp whose assembly is seats alone is publishable: " + state(f, "draft1"));
                    // Publishing writes at once: no confirmation in between.
                    s.seatsOnly = workshop(f).publishedFile("draft1").orElseThrow();
                    var lobby = LobbyWorld.open(f.server).installation().orElseThrow().pack();
                    var name = s.seatsOnly.getFileName().toString();
                    check(test, name.matches("[a-z0-9-]+-[0-9a-f]{4}-v1\\.hrlobby") && !name.startsWith(lobby.id() + "-v"), "A new id from version 1: " + name);
                    var published = workshop(f).draft("draft1").orElseThrow();
                    test.assertValueEqual(published.packId() + "-v" + published.publishedVersion() + ".hrlobby", name, "draft.json records the pack and its version");
                    test.assertValueEqual(workshop(f).nextPublishFile("draft1").orElse(""), published.packId() + "-v2.hrlobby", "The next publish continues it");
                    f.a.player.getInventory().setSelectedSlot(0);
                    var level = draft(f, "draft1");
                    for (var a : s.assembly) {
                        @SuppressWarnings("unchecked") var tags = (Set<String>) a[0];
                        var at = (Vec3) a[1];
                        var spec = ((MarkerTags.Ok) MarkerTags.parseMarker(tags)).spec();
                        MarkerStands.spawn(level, spec, at.x, at.y, at.z, (float) a[2]);
                    }
                    // A new lectern with a rules marker placed the vanilla way, the old marker knocked off.
                    level.setBlockAndUpdate(NEW_LECTERN, Blocks.LECTERN.defaultBlockState());
                    teleport(f, NEW_LECTERN.getX() + .5, NEW_LECTERN.getY() + 2, NEW_LECTERN.getZ() + 3.5);
                    f.a.player.getInventory().setItem(0, MarkerStands.item(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK)));
                    // Design 工坊标记说明: the marker says what it is for, in hand and in its description alike.
                    var purpose = dev.hardrush.core.lobby.workshop.FunctionGuide.purpose(LobbyFunction.RULES);
                    test.assertValueEqual(dev.hardrush.lobby.HeldItemHints.of(f.a.player), java.util.Optional.of(purpose), "A marker in hand says what it is for");
                    test.assertValueEqual(f.a.player.getMainHandItem().get(net.minecraft.core.component.DataComponents.LORE).lines().getFirst().getString(),
                            purpose, "…as the first line of its description");
                    // An empty lectern takes the click itself; like a player, sneak to place on it.
                    f.a.player.setShiftKeyDown(true);
                    useOn(f, NEW_LECTERN);
                    f.a.player.setShiftKeyDown(false);
                    test.assertValueEqual(markers(level, new AABB(NEW_LECTERN.above())).size(), 1, "The marker item places a marker on the lectern");
                    var old = markers(level, new AABB(s.oldLectern).expandTowards(0, 1, 0)).stream()
                            .filter(m -> m.entityTags().contains("hardrush.fn.rules")).toList();
                    checkNot(test, old.isEmpty(), "The old lectern has its rules marker");
                    for (var marker : old) f.a.player.attack(marker);
                    check(test, old.stream().allMatch(Entity::isRemoved), "A creative hit removes the marker");
                    lookThroughMenu(test, f);
                    check(test, workshop(f).publish(f.a.player, "draft1").isEmpty(), "Publishing starts again");
                })
                .thenWaitUntil(() -> f.await(state(f, "draft1").startsWith("DONE") || state(f, "draft1").startsWith("FAILED"), "Published"))
                .thenExecute(() -> {
                    check(test, state(f, "draft1").startsWith("DONE"), "The camp is published again: " + state(f, "draft1"));
                    s.first = workshop(f).publishedFile("draft1").orElseThrow();
                    var added = new java.util.HashSet<>(library(f));
                    added.removeAll(s.library);
                    test.assertValueEqual(added, Set.of(s.seatsOnly.getFileName().toString(), s.first.getFileName().toString()), "One pack written each time");
                    var seatsId = s.seatsOnly.getFileName().toString().substring(0, s.seatsOnly.getFileName().toString().lastIndexOf("-v"));
                    test.assertValueEqual(s.first.getFileName().toString(), seatsId + "-v2.hrlobby", "The second publish is the new lobby's next version");
                    var contents = read(s.first);
                    var rules = contents.plan().triggers(LobbyFunction.RULES).stream().map(t -> t.block()).toList();
                    check(test, rules.contains(new Cell(NEW_LECTERN.getX(), NEW_LECTERN.getY(), NEW_LECTERN.getZ())), "The new lectern is a rules trigger: " + rules);
                    checkNot(test, rules.contains(new Cell(s.oldLectern.getX(), s.oldLectern.getY(), s.oldLectern.getZ())), "The old one is not: " + rules);
                    var seats = contents.plan().seats(LobbyFunction.ASSEMBLY);
                    for (var head : List.of(SEATS.north(), SEATS.east(2).north()))
                        check(test, seats.contains(new dev.hardrush.core.lobby.plan.Seat.Bed(cell(head))), "The bound beds are assembly seats: " + seats);
                    for (var seat : List.of(s.cushion, s.boat))
                        check(test, seats.stream().anyMatch(r -> r instanceof dev.hardrush.core.lobby.plan.Seat.Ride ride
                                && ride.anchor().cell().equals(cell(seat.blockPosition())) && ride.capacity() == (seat == s.boat ? 2 : 1)),
                                "The cushion seats one and the boat two: " + seats);
                    check(test, contents.plan().zones(LobbyFunction.ASSEMBLY).size() > 0, "…beside the assembly's zones");
                    check(test, contents.manifest().credits().names().contains(f.a.player.getScoreboardName()), "The builder is an author");
                    test.assertValueEqual(contents.manifest().look(), LOOK, "The pack carries the icon, shimmer and description set on the draft's page");
                    var published = workshop(f).draft("draft1").orElseThrow();
                    test.assertValueEqual(published.packId() + "-v" + published.publishedVersion() + ".hrlobby", s.first.getFileName().toString(),
                            "draft.json records the pack and its version");
                    // Content a save brings along: deep ground below the bottom height and a far building outside the range.
                    var level = draft(f, "draft1");
                    level.setBlockAndUpdate(new BlockPos(0, 40, 0), Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(100, 64, 100), Blocks.STONE.defaultBlockState());
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                    force(f, "draft1", false);
                    workshop(f).leave(f.a.player, null);
                    s.before.assertSame(test, f.a.player, "body after tools and publishing");
                })
                .thenWaitUntil(() -> f.await(f.server.getLevel(LobbyDimension.workshopKey("draft1")) == null, "The idle draft is saved and unloaded"))
                .thenExecute(() -> {
                    // Design 19.1: the draft's region files become a "save" in the import folder.
                    var root = f.server.getWorldPath(LevelResource.ROOT);
                    var from = LobbyDimension.folder(root, LobbyDimension.workshopKey("draft1"));
                    var save = root.resolve("hardrush/workshop/import/camp-save");
                    copy(from, save);
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Import("camp-save")).isPresent(), "Saves are 4-level only");
                    op(f, f.a, PermissionLevel.OWNERS);
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Import("camp-save")).isEmpty(), "Importing the save starts");
                })
                .thenWaitUntil(() -> f.await(ready(f, "draft3"), "The save is a draft"))
                .thenExecute(() -> {
                    var level = draft(f, "draft3");
                    check(test, level.getBlockState(NEW_LECTERN).is(Blocks.LECTERN), "The save's blocks keep their coordinates");
                    check(test, level.getBlockState(new BlockPos(0, 40, 0)).is(Blocks.STONE), "…deep ground included");
                    check(test, level.getBlockState(new BlockPos(100, 64, 100)).is(Blocks.STONE), "…and the far building");
                    enter(test, f, "draft3");
                    // Standing on a floor at BOTTOM keeps that floor and leaves the layer below it out.
                    level.setBlockAndUpdate(new BlockPos(CENTER, BOTTOM, CENTER), Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(CENTER, BOTTOM - 1, CENTER), Blocks.STONE.defaultBlockState());
                    teleport(f, CENTER + .5, BOTTOM + 1, CENTER + .5);
                    check(test, workshop(f).setCenter(f.a.player).isEmpty() && workshop(f).resize(f.a.player, -160).isEmpty()
                            && workshop(f).setBottom(f.a.player, Workshop.bottomUnderfoot(f.a.player)).isEmpty(), "Range and bottom height set");
                    test.assertValueEqual(workshop(f).draft("draft3").orElseThrow().bottomY(), BOTTOM, "Bottom height recorded");
                    check(test, workshop(f).publish(f.a.player, "draft3").isEmpty(), "Publishing the save starts");
                    // The scan and the tile captures span ticks: the mod's own bulk edits wait for the publish.
                    try {
                        SampleFiles.write(f.server.getWorldPath(LevelResource.ROOT).resolve("hardrush/workshop/import"), "sample.schem",
                                SampleFiles.schemV2().tag());
                    } catch (IOException e) { throw new UncheckedIOException(e); }
                    var pasting = workshop(f).paste(f.a.player, "sample.schem");
                    check(test, pasting.filter(r -> r.contains("正在发布")).isPresent(), "Pasting waits for the publish: " + pasting);
                    var clearing = workshop(f).clearMobs(f.a.player, n -> {});
                    check(test, clearing.filter(r -> r.contains("正在发布")).isPresent(), "Clearing mobs waits for the publish: " + clearing);
                })
                .thenWaitUntil(() -> f.await(state(f, "draft3").startsWith("DONE") || state(f, "draft3").startsWith("FAILED"), "The save is published"))
                .thenExecute(() -> {
                    check(test, state(f, "draft3").startsWith("DONE"), "The imported camp is publishable: " + state(f, "draft3"));
                    // A save brings no pack id: the first publish makes one up from the draft's name (#147).
                    var file = workshop(f).publishedFile("draft3").orElseThrow();
                    check(test, file.getFileName().toString().matches("camp-save-[0-9a-f]{4}-v1\\.hrlobby"), "A new id from the name: " + file.getFileName());
                    var saved = workshop(f).draft("draft3").orElseThrow();
                    test.assertValueEqual(saved.packId() + "-v" + saved.publishedVersion() + ".hrlobby", file.getFileName().toString(),
                            "The draft keeps the id it was published as");
                    var contents = read(file);
                    int maxX = CENTER - DIAMETER / 2 + DIAMETER - 1;
                    boolean lectern = false, floor = false;
                    for (var entry : contents.tiles().entrySet()) {
                        var key = entry.getKey();
                        for (var b : entry.getValue().getListOrEmpty("blocks")) {
                            var block = (net.minecraft.nbt.CompoundTag) b;
                            var pos = block.getListOrEmpty("pos");
                            int x = key.originX() + pos.getIntOr(0, 0), y = key.originY() + pos.getIntOr(1, 0), z = key.originZ() + pos.getIntOr(2, 0);
                            check(test, y >= BOTTOM, "Nothing below the bottom height: " + x + " " + y + " " + z);
                            check(test, x <= maxX && z <= maxX, "Nothing outside the range: " + x + " " + y + " " + z);
                            if (x == CENTER && y == BOTTOM && z == CENTER) floor = true;
                            if (x == NEW_LECTERN.getX() && y == NEW_LECTERN.getY() && z == NEW_LECTERN.getZ())
                                lectern = block.getCompoundOrEmpty("nbt").getStringOr("id", "").equals("minecraft:lectern");
                        }
                    }
                    check(test, lectern, "The camp inside the range is in the pack");
                    check(test, floor, "The floor the bottom height was set on is in the pack");
                    workshop(f).leave(f.a.player, null);
                    // Design 19.2: a building file becomes a draft centred on the origin at Y 64.
                    var sample = SampleFiles.schemV2();
                    try {
                        SampleFiles.write(f.server.getWorldPath(LevelResource.ROOT).resolve("hardrush/workshop/import"), "sample.schem", sample.tag());
                    } catch (IOException e) { throw new UncheckedIOException(e); }
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Import("sample.schem")).isEmpty(), "Importing the building file starts");
                })
                .thenWaitUntil(() -> f.await(ready(f, "draft4"), "The building file is a draft"))
                .thenExecute(() -> {
                    var level = draft(f, "draft4");
                    var expected = SampleFiles.schemV2().expected();
                    int ox = -expected.sx() / 2, oz = -expected.sz() / 2;
                    for (var entry : expected.states().entrySet()) {
                        var c = entry.getKey();
                        var pos = new BlockPos(ox + c.x(), 64 + c.y(), oz + c.z());
                        var id = entry.getValue().contains("[") ? entry.getValue().substring(0, entry.getValue().indexOf('[')) : entry.getValue();
                        test.assertValueEqual(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString(), id,
                                "Building block at " + pos);
                    }
                    // A lobby far from the origin, made by moving the first pack 104 tiles east: tile contents are
                    // relative to their tile, so only the keys, the bounds and the plan move.
                    var first = read(s.first);
                    var m = first.manifest();
                    var bounds = shift(m.bounds());
                    s.far = shift(first.plan(), bounds);
                    var tiles = new java.util.HashMap<dev.hardrush.lobby.pack.TileKey, net.minecraft.nbt.CompoundTag>();
                    first.tiles().forEach((k, t) -> tiles.put(new dev.hardrush.lobby.pack.TileKey(k.x() + FAR_TILES, k.y(), k.z()), t));
                    // Its author built nothing here; it keeps the camp's icon and says what it is.
                    var manifest = new PackManifest(m.format(), "far", "远处的营地", dev.hardrush.core.lobby.plan.PackCredits.authors(FAR_AUTHORS), 1, m.created(), m.modVersion(), m.dataVersion(), bounds, FAR_LOOK);
                    // …at midnight on the moon's second day, in a thunderstorm, snowy plains but for one cell of cherry
                    // grove at the bottom corner (issue 146).
                    int cellX = (bounds.min().x() >> 4) * 4, cellZ = (bounds.min().z() >> 4) * 4;
                    int cellsX = ((bounds.max().x() >> 4) - (bounds.min().x() >> 4) + 1) * 4, cellsZ = ((bounds.max().z() >> 4) - (bounds.min().z() >> 4) + 1) * 4;
                    var ids = new String[cellsX * 96 * cellsZ];
                    java.util.Arrays.fill(ids, "minecraft:snowy_plains");
                    ids[0] = "minecraft:cherry_grove";
                    s.farBiomes = PackBiomes.of(cellX, -16, cellZ, cellsX, 96, cellsZ, ids);
                    try {
                        PackFile.write(LobbyWorld.open(f.server).storage().packs().resolve(manifest.fileName()), manifest, s.far, FAR_ENVIRONMENT, s.farBiomes, null, tiles);
                    } catch (IOException e) { throw new UncheckedIOException(e); }
                })
                // As on the new-draft page: the library has read the pack the button stands for.
                .thenWaitUntil(() -> f.await(listed(f, "far-v1.hrlobby"), "The library lists the far pack"))
                .thenExecute(() -> {
                    op(f, f.a, PermissionLevel.OWNERS);
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Pack("far-v1.hrlobby", false)).isEmpty(), "A revision of the far pack starts");
                    test.assertValueEqual(workshop(f).draft("draft5").orElseThrow().name(), "远处的营地", "The draft is named after the pack, not its file");
                })
                .thenWaitUntil(() -> f.await(ready(f, "draft5"), "The far pack is a draft"))
                .thenExecute(() -> {
                    var draft = workshop(f).draft("draft5").orElseThrow();
                    test.assertValueEqual(draft.packId() + " v" + draft.publishedVersion(), "far v1", "A revision of a library pack continues it");
                    test.assertValueEqual(draft.name(), "远处的营地", "…still named as the pack once read");
                    check(test, !draft.newLobby(), "…as its next version");
                    test.assertValueEqual(draft.credits().credits().names(), FAR_AUTHORS, "…crediting the pack's authors first");
                    test.assertValueEqual(draft.look(), FAR_LOOK, "…with its icon, shimmer and description");
                    var bounds = s.far.bounds();
                    var range = draft.range(bounds.min().y(), bounds.max().y());
                    check(test, range.contains(bounds.min()) && range.contains(bounds.max()),
                            "The draft's range follows the far lobby: " + range + " holds " + bounds);
                    // The draft looks as the pack's lobby does.
                    var level = (LobbyLevel) draft(f, "draft5");
                    test.assertValueEqual(LobbyEnvironment.capture(level), FAR_ENVIRONMENT, "A draft from a pack has the pack's time and weather");
                    test.assertTrue(level.isThundering(), "…at once, not fading in");
                    var corner = level.getChunk(bounds.min().x() >> 4, bounds.min().z() >> 4);
                    test.assertValueEqual(biome(corner, s.farBiomes.originX(), -16, s.farBiomes.originZ()), "minecraft:cherry_grove", "…and its biomes, cell by cell");
                    test.assertValueEqual(biome(corner, s.farBiomes.originX() + 1, 16, s.farBiomes.originZ() + 2), "minecraft:snowy_plains", "The rest is snowy plains");
                    forceWall(level, s.far.bounds(), true);
                })
                .thenWaitUntil(() -> f.await(settled(f, "draft5", wall(s.far.bounds(), 0)), "The far draft's wall is loaded"))
                .thenExecute(() -> {
                    // Issue 151: a wall of framed maps in the draft goes into the pack as pictures.
                    hangMaps(test, f, s, (LobbyLevel) draft(f, "draft5"));
                    check(test, workshop(f).publish(f.a.player, "draft5").isEmpty(), "Publishing the far draft starts");
                })
                .thenWaitUntil(() -> f.await(state(f, "draft5").startsWith("DONE") || state(f, "draft5").startsWith("FAILED"), "The far draft is published"))
                .thenExecute(() -> {
                    check(test, state(f, "draft5").startsWith("DONE"), "The far draft is publishable: " + state(f, "draft5"));
                    var file = workshop(f).publishedFile("draft5").orElseThrow();
                    test.assertValueEqual(file.getFileName().toString(), "far-v2.hrlobby", "The library pack's next version");
                    // The authors are the draft's credits, a name that never built in it included; the description goes along.
                    var draft = workshop(f).draft("draft5").orElseThrow();
                    test.assertValueEqual(read(file).manifest().credits().names(), draft.credited().names(), "The pack credits the draft's authors");
                    check(test, read(file).manifest().credits().names().containsAll(FAR_AUTHORS), "…the original author first among them: " + read(file).manifest().credits().names());
                    test.assertValueEqual(read(file).manifest().look(), FAR_LOOK, "The pack carries the draft's icon, shimmer and description");
                    test.assertValueEqual(read(file).plan(), s.far, "Republishing keeps the far lobby's plan");
                    test.assertValueEqual(read(file).environment(), FAR_ENVIRONMENT, "…its time and weather");
                    test.assertValueEqual(read(file).biomes(), s.farBiomes, "…and its biomes");
                    var maps = read(file).maps();
                    check(test, maps != null && maps.sheets().size() == 4, "The pack has the four pictures once each, not the round's map: " + maps);
                    for (int i = 0; i < 4; i++) {
                        var picture = s.pictures.get(i);
                        check(test, maps.sheets().stream().anyMatch(sheet -> java.util.Arrays.equals(sheet.colors(), picture)), "Picture " + i + " is in the pack");
                    }
                    var framed = new ArrayList<Integer>();
                    read(file).tiles().values().forEach(tile -> tile.getListOrEmpty("entities").forEach(e -> ((net.minecraft.nbt.CompoundTag) e)
                            .getCompoundOrEmpty("nbt").getCompoundOrEmpty("Item").getCompoundOrEmpty("components").getInt("minecraft:map_id").ifPresent(framed::add)));
                    framed.sort(null);
                    test.assertValueEqual(framed, List.of(0, 0, 1, 2, 3), "The pack's frames name pictures by index, never by this server's map ids");
                    s.pack = file;
                })
                .thenWaitUntil(() -> f.await(listed(f, "far-v2.hrlobby"), "The library lists the far pack's second version"))
                .thenExecute(() -> {
                    libraryOnNewDraftPage(test, f);
                    test.assertValueEqual(workshop(f).nextPublishFile("draft5").orElse(""), "far-v3.hrlobby", "Continuing is the default");
                    // The draft page's switch: the next publish starts a new lobby with a new id from v1.
                    check(test, workshop(f).setNewLobby(f.b.player, "draft5", true).filter(r -> r.contains("管理员")).isPresent(),
                            "Only workshop administrators switch to a new lobby");
                    check(test, !workshop(f).draft("draft5").orElseThrow().newLobby(), "…a refusal changes nothing");
                    check(test, workshop(f).setNewLobby(f.a.player, "draft5", true).isEmpty(), "Switched to a new lobby");
                    check(test, workshop(f).nextPublishFile("draft5").isEmpty(), "A new lobby's file is made up when it is written");
                    check(test, workshop(f).setNewLobby(f.a.player, "draft5", false).isEmpty(), "Switched back");
                    test.assertValueEqual(workshop(f).nextPublishFile("draft5").orElse(""), "far-v3.hrlobby", "Switching back continues the pack");
                    check(test, workshop(f).setNewLobby(f.a.player, "draft5", true).isEmpty(), "Switched to a new lobby again");
                    check(test, workshop(f).publish(f.a.player, "draft5").isEmpty(), "Publishing the far draft as a new lobby starts");
                    check(test, workshop(f).setNewLobby(f.a.player, "draft5", false).filter(r -> r.contains("正在发布")).isPresent(),
                            "The switch waits while publishing");
                })
                .thenWaitUntil(() -> f.await(state(f, "draft5").startsWith("DONE") || state(f, "draft5").startsWith("FAILED"), "The far draft is published as a new lobby"))
                .thenExecute(() -> {
                    check(test, state(f, "draft5").startsWith("DONE"), "The far draft is publishable again: " + state(f, "draft5"));
                    var newFile = workshop(f).publishedFile("draft5").orElseThrow().getFileName().toString();
                    // The id is made up from the name, 远处的营地, which spells as nothing but the fallback.
                    check(test, newFile.matches("lobby-[0-9a-f]{4}-v1\\.hrlobby"), "A new lobby gets a new id from v1: " + newFile);
                    var draft = workshop(f).draft("draft5").orElseThrow();
                    test.assertValueEqual(draft.packId() + "-v" + draft.publishedVersion() + ".hrlobby", newFile, "The draft continues the new lobby");
                    check(test, !draft.newLobby(), "…as its next version from now on");
                    // Issue 151: the pack with the pictures, installed twice side by side and made into a draft.
                    for (int i = 0; i < 2; i++) {
                        Path directory;
                        try { directory = Files.createDirectories(f.server.getWorldPath(LevelResource.ROOT).resolve("hardrush-test/maps-" + java.util.UUID.randomUUID())).toAbsolutePath().normalize(); }
                        catch (IOException e) { throw new UncheckedIOException(e); }
                        s.scratch.add(directory);
                        var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                                net.minecraft.resources.Identifier.fromNamespaceAndPath("hardrush_test", "maps_" + java.util.UUID.randomUUID().toString().replace("-", "")));
                        s.installs.add(new LobbyInstall(f.server, new LobbyStorage(directory), LobbyInstall.Source.file(s.pack), 1, key,
                                HardRushProperties.lobbyMaxSize(), java.util.OptionalInt.empty()));
                        s.installed.add(null);
                    }
                    var before = new java.util.HashSet<String>();
                    for (var d : workshop(f).drafts()) before.add(d.id());
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Pack(s.pack.getFileName().toString(), true)).isEmpty(),
                            "A new lobby built on the pack with pictures starts");
                    for (var d : workshop(f).drafts()) if (!before.contains(d.id())) s.fromMaps = d.id();
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                })
                .thenWaitUntil(() -> {
                    for (int i = 0; i < 2; i++) {
                        int at = i;
                        if (s.installed.get(i) == null) s.installs.get(i).tick(true).ifPresent(outcome -> s.installed.set(at, outcome));
                    }
                    f.await(s.installed.get(0) != null && s.installed.get(1) != null && ready(f, s.fromMaps), "The pack with pictures is installed twice and a draft");
                })
                .thenExecute(() -> {
                    // Built on a pack, not a revision of it: it may still switch to continuing, but credits only its builders.
                    var blueprint = workshop(f).draft(s.fromMaps).orElseThrow();
                    test.assertValueEqual(blueprint.packId() + " v" + blueprint.publishedVersion(), "far v2", "A new lobby built on a pack knows the pack");
                    test.assertValueEqual(blueprint.name(), "远处的营地", "…and is named as the pack");
                    check(test, blueprint.newLobby() && blueprint.continuedPackId() == null, "…and starts a new id with its first publish");
                    check(test, blueprint.credits().credits() == null && blueprint.credited().names().isEmpty(), "…crediting nobody but its builders: " + blueprint.credited().names());
                    test.assertValueEqual(blueprint.look(), FAR_LOOK, "…and keeps the pack's icon, shimmer and description");
                    for (var outcome : s.installed) {
                        if (!(outcome instanceof LobbyInstall.Outcome.Installed done)) throw new AssertionError("The pack with pictures installs: " + outcome);
                        var level = done.handle().asLevel();
                        checkPictures(test, f, s, level, "install " + level.dimension().identifier().getPath());
                        // Issue #160: the installed beds and seat entities still stand where the plan's seats say.
                        test.assertValueEqual(done.installation().plan().seats(), s.far.seats(), "An installed lobby keeps its assembly seats");
                        for (var seat : s.far.seats(LobbyFunction.ASSEMBLY)) {
                            var pos = LobbyWorld.pos(seat.cell());
                            check(test, switch (seat) {
                                case dev.hardrush.core.lobby.plan.Seat.Bed bed -> dev.hardrush.protection.LobbyInteractive.bed(level.getBlockState(pos));
                                case dev.hardrush.core.lobby.plan.Seat.Ride ride -> !level.getEntitiesOfClass(Entity.class, new AABB(pos).inflate(1),
                                        e -> dev.hardrush.protection.LobbyInteractive.seatType(e) && e.entityTags().contains("hardrush.fn.assembly")).isEmpty();
                            }, "Installed seat in place: " + seat);
                        }
                        // Saved with the dimension, so a restart keeps them and deleting the dimension takes them along.
                        var folder = LobbyDimension.folder(f.server.getWorldPath(LevelResource.ROOT), level.dimension()).resolve("data/minecraft/maps");
                        try (var files = Files.list(folder)) {
                            test.assertValueEqual(files.count(), 4L, "The installed lobby's four maps are on disk under its own data folder");
                        } catch (IOException e) { throw new UncheckedIOException(e); }
                    }
                    forceWall(draft(f, s.fromMaps), s.far.bounds(), true);
                })
                .thenWaitUntil(() -> f.await(settled(f, s.fromMaps, wall(s.far.bounds(), 0)), "The new draft's wall is loaded"))
                .thenExecute(() -> {
                    checkPictures(test, f, s, draft(f, s.fromMaps), "a draft from the pack");
                    forceWall(draft(f, s.fromMaps), s.far.bounds(), false);
                    forceWall(draft(f, "draft5"), s.far.bounds(), false);
                    for (var outcome : s.installed) {
                        var done = (LobbyInstall.Outcome.Installed) outcome;
                        done.chunks().close();
                        done.handle().delete();
                    }
                    op(f, f.a, PermissionLevel.OWNERS);
                    check(test, workshop(f).delete(f.a.player, s.fromMaps).isEmpty(), "The draft from the pack with pictures is deleted");
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                })
                // Fantasy deletes the dimensions on a later tick.
                .thenWaitUntil(() -> f.await(s.installs.stream().allMatch(install -> f.server.getLevel(install.key()) == null), "The two installs are deleted"))
                .thenExecute(() -> {
                    for (var install : s.installs)
                        check(test, Files.notExists(LobbyDimension.folder(f.server.getWorldPath(LevelResource.ROOT), install.key()).resolve("data")),
                                "A deleted lobby's maps go with it");
                    for (var directory : s.scratch) {
                        try (var walk = Files.walk(directory)) {
                            for (var path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                        } catch (IOException ignored) { }
                    }
                });
    }

    /** The wall of framed maps (issue 151): 3 wide, 2 high, at the far lobby's top corner; frames hang on its west face. */
    private static BlockPos wall(Box bounds, int slot) {
        return new BlockPos(bounds.max().x(), bounds.max().y() - slot / 3, bounds.max().z() - slot % 3);
    }
    private static void forceWall(ServerLevel level, Box bounds, boolean on) {
        var at = wall(bounds, 0);
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) level.setChunkForced((at.getX() >> 4) + dx, (at.getZ() >> 4) + dz, on);
    }

    /**
     * Six frames: four maps drawn in the draft (2×2 pictures), the first of them once more, and a map of the round's
     * world, which is blank in a draft. The first map carries a frame marker, as a framed map does once a client looks.
     */
    private static void hangMaps(GameTestHelper test, HumanEntryGameTest.Fixture f, State s, LobbyLevel level) {
        var corner = wall(s.far.bounds(), 0);
        var shown = new ArrayList<MapId>();
        for (int i = 0; i < 4; i++) {
            var id = MapItem.create(level, corner.getX(), corner.getZ(), (byte) 0, true, false).get(DataComponents.MAP_ID);
            var data = level.getMapData(id);
            for (int p = 0; p < data.colors.length; p++) data.colors[p] = (byte) (4 * (1 + (p / 7 + i * 13) % 60) + (p + i) % 4);
            data.setDirty();
            s.pictures.add(data.colors.clone());
            s.mapIds.add(id.id());
            shown.add(id);
        }
        shown.add(shown.getFirst());
        var round = MapItem.create(f.server.overworld(), 0, 0, (byte) 0, true, false).get(DataComponents.MAP_ID);
        s.mapIds.add(round.id());
        shown.add(round);
        for (int slot = 0; slot < 6; slot++) {
            var block = wall(s.far.bounds(), slot);
            check(test, level.getBlockState(block).isAir() && level.getBlockState(block.west()).isAir(), "The wall's place is free at " + block);
            level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            var frame = new ItemFrame(level, block.west(), Direction.WEST);
            var stack = new ItemStack(Items.FILLED_MAP);
            stack.set(DataComponents.MAP_ID, shown.get(slot));
            frame.setItem(stack, false);
            check(test, level.addFreshEntity(frame), "Frame " + slot + " hangs");
            if (slot == 0) {
                var data = level.getMapData(shown.getFirst());
                data.tickCarriedBy(f.a.player, stack, frame);
                check(test, data.getDecorations().iterator().hasNext(), "A framed map in the draft carries its frame's marker");
            }
        }
    }

    /**
     * The wall as a pack restores it: the same pictures on locked maps without markers, under ids no world used
     * before and kept in {@code level}'s own storage; the round's map has no id left.
     */
    private static void checkPictures(GameTestHelper test, HumanEntryGameTest.Fixture f, State s, ServerLevel level, String where) {
        var ids = new ArrayList<MapId>();
        for (int slot = 0; slot < 6; slot++) {
            var frames = level.getEntitiesOfClass(ItemFrame.class, new AABB(wall(s.far.bounds(), slot).west()));
            check(test, frames.size() == 1 && frames.getFirst().getItem().is(Items.FILLED_MAP), where + ": frame " + slot + " holds a map: " + frames);
            ids.add(frames.getFirst().getItem().get(DataComponents.MAP_ID));
        }
        check(test, ids.get(5) == null, where + ": the round's map names no map: " + ids.get(5));
        check(test, ids.get(0) != null && ids.get(0).equals(ids.get(4)), where + ": two frames of one map still share it: " + ids);
        for (int slot = 0; slot < 4; slot++) {
            var id = ids.get(slot);
            check(test, id != null && s.mapIds.add(id.id()), where + ": map " + slot + " has an id of its own: " + id + " among " + s.mapIds);
            var data = level.getMapData(id);
            check(test, data != null && java.util.Arrays.equals(data.colors, s.pictures.get(slot)), where + ": map " + slot + " shows its picture");
            check(test, data.locked && !data.getDecorations().iterator().hasNext(), where + ": map " + slot + " is locked and bare");
            check(test, data.dimension.equals(level.dimension()), where + ": map " + slot + " belongs to the world it hangs in");
            check(test, f.server.overworld().getMapData(id) == null, where + ": map " + slot + " is not in the server's storage");
        }
    }

    /** 104 tiles: 4992 blocks, far outside a build range centred on the origin. */
    private static final int FAR_TILES = 104, FAR = FAR_TILES * dev.hardrush.lobby.pack.TileKey.SIZE;
    private static Cell shift(Cell c) { return c == null ? null : new Cell(c.x() + FAR, c.y(), c.z()); }
    private static Box shift(Box b) { return new Box(shift(b.min()), shift(b.max())); }
    private static Point shift(Point p) { return new Point(p.x() + FAR, p.y(), p.z(), p.yaw()); }
    private static LobbyPlan shift(LobbyPlan plan, Box bounds) {
        var points = new java.util.EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
        plan.points().forEach((fn, list) -> points.put(fn, list.stream().map(WorkshopToolSteps::shift).toList()));
        var zones = new java.util.EnumMap<LobbyFunction, List<Zone>>(LobbyFunction.class);
        plan.zones().forEach((fn, list) -> zones.put(fn, list.stream().map(z -> switch (z) {
            case Zone.Floor floor -> (Zone) new Zone.Floor(floor.floor().stream().map(WorkshopToolSteps::shift).collect(java.util.stream.Collectors.toSet()));
            case Zone.Volume volume -> new Zone.Volume(shift(volume.box()));
        }).toList()));
        var seats = new java.util.EnumMap<LobbyFunction, List<dev.hardrush.core.lobby.plan.Seat>>(LobbyFunction.class);
        plan.seats().forEach((fn, list) -> seats.put(fn, list.stream().map(seat -> switch (seat) {
            case dev.hardrush.core.lobby.plan.Seat.Ride ride -> (dev.hardrush.core.lobby.plan.Seat) new dev.hardrush.core.lobby.plan.Seat.Ride(shift(ride.anchor()), ride.capacity());
            case dev.hardrush.core.lobby.plan.Seat.Bed bed -> new dev.hardrush.core.lobby.plan.Seat.Bed(shift(bed.head()));
        }).toList()));
        return new LobbyPlan(bounds,
                plan.triggers().stream().map(t -> new Trigger(t.function(), shift(t.block()), t.blockId(), shift(t.anchor()))).toList(),
                plan.models().stream().map(m -> new Model(m.function(), shift(m.point()))).toList(), points, zones,
                plan.altarLights().stream().map(WorkshopToolSteps::shift).toList(),
                plan.texts().stream().map(t -> new TextSlot(t.function(), shift(t.sign()), shift(t.anchor()))).toList(),
                seats);
    }

    private static final List<String> FAR_AUTHORS = List.of("远方的作者");
    private static final String FAR_DESCRIPTION = "远处的营地\n第二行简介";
    private static final PackEnvironment FAR_ENVIRONMENT = new PackEnvironment(24000 + 18000, false, PackEnvironment.Weather.THUNDER, false);
    /** The biome id of a biome cell (4×4×4 blocks), by absolute cell coordinates. */
    private static String biome(net.minecraft.world.level.chunk.ChunkAccess chunk, int cellX, int cellY, int cellZ) {
        return chunk.getNoiseBiome(cellX, cellY, cellZ).unwrapKey().orElseThrow().identifier().toString();
    }
    private static ServerLevel draft(HumanEntryGameTest.Fixture f, String id) { return workshop(f).level(id).orElseThrow(); }

    /**
     * Issue #165: a box whose material is nowhere in it is reported by the light check at its marker, which is what
     * colours the marker red ({@code WorkshopChecks.Result.flagged} holds every problem's place), and not a second
     * time without a place. A box reaching into chunks that are not loaded is not called empty. Touches no player state.
     */
    private static void emptyBoxIsReportedAtItsMarker(GameTestHelper test, HumanEntryGameTest.Fixture f) {
        var level = draft(f, "draft1");
        var x = SITE.getX() + .5; var y = SITE.getY() + 1; var z = SITE.getZ() - 5.5;
        var marker = MarkerStands.spawn(level, MarkerSpec.box(LobbyFunction.COURTYARD, 2, 1, 2, Set.of("minecraft:emerald_block")), x, y, z, 0);
        var at = cell(marker.blockPosition());
        var problems = workshop(f).checkNow("draft1").orElseThrow();
        var here = problems.stream().filter(p -> at.equals(p.where())).toList();
        check(test, here.size() == 1 && here.getFirst().kind() == ProblemKind.ZONE && here.getFirst().severity() == Severity.ERROR
                && here.getFirst().message().contains("方框区域是空的") && here.getFirst().message().contains("minecraft:emerald_block")
                && here.getFirst().message().contains(at.x() + " " + at.y() + " " + at.z()), "The empty box is reported at its marker: " + here);
        checkNot(test, problems.stream().anyMatch(p -> p.kind() == ProblemKind.ZONE && p.where() == null), "…and not again without a place: " + problems);
        marker.discard();

        var wide = MarkerStands.spawn(level, MarkerSpec.box(LobbyFunction.COURTYARD, 60, 1, 60, Set.of("minecraft:emerald_block")), x, y, z, 0);
        boolean unloaded = false;
        for (int cx = (at.x() - 60) >> 4; cx <= (at.x() + 60) >> 4; cx++)
            for (int cz = (at.z() - 60) >> 4; cz <= (at.z() + 60) >> 4; cz++)
                unloaded |= level.getChunkSource().getChunkNow(cx, cz) == null;
        // Test logins load no chunks of their own, so only the forced work site is loaded; were all loaded, there is nothing to see.
        if (unloaded) {
            var partly = workshop(f).checkNow("draft1").orElseThrow();
            checkNot(test, partly.stream().anyMatch(p -> p.kind() == ProblemKind.ZONE && (at.equals(p.where()) || p.where() == null)),
                    "A box partly in unloaded chunks is not called empty: " + partly);
        }
        wide.discard();
    }
    /** Forces (or releases) the camp's chunks and the work site's, as a client standing there would keep them. */
    private static void force(HumanEntryGameTest.Fixture f, String id, boolean on) {
        var level = draft(f, id);
        for (int cx = -3; cx <= 3; cx++) for (int cz = -3; cz <= 3; cz++) level.setChunkForced(cx, cz, on);
        if (!on) for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            level.setChunkForced((SITE.getX() >> 4) + dx, (SITE.getZ() >> 4) + dz, false);
    }

    /** The chunks around {@code at} are loaded with their entities. */
    /**
     * A draft made from the default pack whose own locker was taken away cannot publish until one is bound again
     * (design 寄存柜 6): an ender chest on the vaults' layer, on free floor within {@link LobbyPlanValidator#LOCKER_REACH} of both vaults and
     * clear of every facility, with its block marker placed as the wand places it; or, not {@code near}, more than that
     * from the first vault, for the distance reminder. The draft keeps the live camp's
     * coordinates, so the live plan says where the vaults are.
     */
    private static BlockPos placeLocker(GameTestHelper test, HumanEntryGameTest.Fixture f, ServerLevel level, boolean near) {
        var plan = LobbyPlanFixtures.plan(f.server);
        var vaults = List.of(LobbyFunction.VAULT, LobbyFunction.OMINOUS_VAULT).stream().map(v -> plan.triggers(v).getFirst().block()).toList();
        var taken = new java.util.HashSet<>(FallbackSites.occupied(plan));
        int reach = (int) LobbyPlanValidator.LOCKER_REACH;
        // Far: beyond reach of the first vault, yet close enough to stand on the camp's floor.
        int search = near ? reach : reach + 4;
        var first = vaults.getFirst();
        BlockPos spot = null;
        int best = Integer.MAX_VALUE;
        for (int dx = -search; dx <= search; dx++)
            for (int dz = -search; dz <= search; dz++) {
                var c = first.offset(dx, 0, dz);
                if (taken.contains(c) || taken.contains(c.offset(0, -1, 0))) continue;
                if (near && vaults.stream().anyMatch(v -> sqr(v.x() - c.x()) + sqr(v.y() - c.y()) + sqr(v.z() - c.z()) > reach * reach)) continue;
                if (!near && sqr(first.x() - c.x()) + sqr(first.y() - c.y()) + sqr(first.z() - c.z()) <= (reach + 1) * (reach + 1)) continue;
                var pos = new BlockPos(c.x(), c.y(), c.z());
                if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.above()).isAir()
                        || !level.getBlockState(pos.below()).isCollisionShapeFullBlock(level, pos.below())) continue;
                int d = dx * dx + dz * dz;
                if (d < best) { best = d; spot = pos; }
            }
        check(test, spot != null, "Room for a locker " + (near ? "beside" : "away from") + " the vaults " + vaults);
        level.setBlockAndUpdate(spot, Blocks.ENDER_CHEST.defaultBlockState());
        MarkerStands.spawnOn(level, MarkerSpec.simple(LobbyFunction.LOCKER, Binding.BLOCK), spot, 0);
        return spot;
    }
    private static int sqr(int v) { return v * v; }
    private static boolean settled(HumanEntryGameTest.Fixture f, String id, BlockPos at) {
        var level = draft(f, id);
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            var chunk = new net.minecraft.world.level.ChunkPos((at.getX() >> 4) + dx, (at.getZ() >> 4) + dz);
            if (!level.areEntitiesLoaded(chunk.pack())) return false;
        }
        return true;
    }
    private static String state(HumanEntryGameTest.Fixture f, String id) { return workshop(f).publishState(id).orElse(""); }

    private static void teleport(HumanEntryGameTest.Fixture f, double x, double y, double z) {
        f.a.player.teleportTo((ServerLevel) f.a.player.level(), x, y, z, Set.of(), 180, 30, true);
        f.a.acknowledge();
    }

    private static void useOn(HumanEntryGameTest.Fixture f, BlockPos target) {
        f.a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(target).add(0, .5, 0), Direction.UP, target, false), 7));
    }

    private static void interact(HumanEntryGameTest.Fixture f, Entity entity) {
        f.a.player.connection.handleInteract(new ServerboundInteractPacket(entity.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, false));
    }

    /** What draft1 is given on its page, and every pack made from it carries. */
    private static final dev.hardrush.core.lobby.plan.PackLook LOOK =
            new dev.hardrush.core.lobby.plan.PackLook("minecraft:cherry_sapling", true, "云海之上的营地");
    /** The far pack's look: draft1's icon and shimmer, its own description. */
    private static final dev.hardrush.core.lobby.plan.PackLook FAR_LOOK = LOOK.withDescription(FAR_DESCRIPTION);

    private static boolean listed(HumanEntryGameTest.Fixture f, String fileName) {
        return dev.hardrush.lobby.pack.LobbyAdmin.library(f.server).packs().stream()
                .anyMatch(p -> p.fileName().equals(fileName) && p.installable());
    }

    /**
     * Draft1's look set the way a builder does, in the lobby info dialog the toolbox opens: the shimmer is a checkbox
     * and the description a box, both saved on leaving the page; the icon is picked in a chest, where a click on an
     * item in the own inventory makes it the icon (and the item stays), and the dialog comes back. A must be building
     * in draft1 as a workshop administrator.
     */
    private static void lookThroughMenu(GameTestHelper test, HumanEntryGameTest.Fixture f) {
        var player = f.a.player;
        InfoDialogs.use(player, Toolkit.TOOLBOX_SLOT);
        click(test, f, "大厅信息");
        checkNot(test, ButtonMenu.isMenu(player), "The dialog replaces the toolbox");
        check(test, InfoDialogs.page(f.a).startsWith("大厅信息"), "The toolbox opens the lobby info dialog: " + InfoDialogs.page(f.a));
        InfoDialogs.press(test, f.a, "换图标", java.util.Map.of("glint", true, "description", LOOK.description()));
        var saved = workshop(f).draft("draft1").orElseThrow().look();
        check(test, saved.glint() && LOOK.description().equals(saved.description()), "Leaving the page for the icon saves shimmer and description: " + saved);
        check(test, ButtonMenu.isMenu(player) && labels(player).contains("图标"), "The icon is picked in a chest: " + labels(player));
        check(test, InfoDialogs.showing(f.a).isEmpty(), "…which replaces the dialog");
        var inventory = player.getInventory();
        int free = -1;
        for (int i = 9; i < 36 && free < 0; i++) if (inventory.getItem(i).isEmpty()) free = i;
        check(test, free >= 0, "A free inventory slot for the sapling");
        inventory.setItem(free, new ItemStack(Items.CHERRY_SAPLING, 3));
        var chest = player.containerMenu;
        // The chest's 54 slots, then the main inventory (inventory 9–35), then the hotbar.
        chest.clicked(54 + free - 9, 0, ContainerInput.PICKUP, player);
        test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().look().icon(), "minecraft:cherry_sapling", "Clicking an inventory item makes it the icon");
        test.assertValueEqual(inventory.getItem(free).getCount(), 3, "…and the item stays where it was");
        check(test, chest.getCarried().isEmpty(), "…not on the cursor");
        inventory.setItem(free, ItemStack.EMPTY);
        check(test, !ButtonMenu.isMenu(player) && InfoDialogs.icon(f.a).is(Items.CHERRY_SAPLING), "The dialog comes back showing the new icon: " + InfoDialogs.page(f.a));
        check(test, InfoDialogs.icon(f.a).hasFoil(), "…with its shimmer");
        InfoDialogs.press(test, f.a, "保存并关闭", java.util.Map.of());
        check(test, InfoDialogs.showing(f.a).isEmpty(), "Saving closes the dialog");
        test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().look(), LOOK, "The draft carries icon, shimmer and description");
    }

    /** The new-draft page lists each pack under its own name and icon, an older version after its newest, greyed. */
    private static void libraryOnNewDraftPage(GameTestHelper test, HumanEntryGameTest.Fixture f) {
        var player = f.a.player;
        workshop(f).openMenu(player);
        click(test, f, "新建草稿");
        var labels = labels(player);
        int v2 = labels.indexOf("远处的营地 v2"), v1 = labels.indexOf("远处的营地 v1（旧版本，最新 v2）");
        check(test, v2 >= 0 && v1 == v2 + 1, "The newest version first, the older one right after it, marked: " + labels);
        if (v2 >= 0 && v1 >= 0) {
            var newest = player.containerMenu.getSlot(v2).getItem();
            var older = player.containerMenu.getSlot(v1).getItem();
            check(test, newest.is(Items.CHERRY_SAPLING) && older.is(Items.CHERRY_SAPLING), "Both show the pack's icon");
            check(test, newest.hasFoil() && !older.hasFoil(), "Only the newest shimmers");
            check(test, older.getHoverName().getStyle().getColor() != null, "The older one's name is grey");
            var lore = newest.get(DataComponents.LORE);
            // Only the description's first line, as a list shows it.
            check(test, lore != null && lore.lines().getFirst().getString().equals("远处的营地"), "The description's first line leads the lore: " + lore);
        }
        check(test, labels.stream().noneMatch(l -> l.endsWith(".hrlobby")), "No pack is listed by its file name: " + labels);
        player.closeContainer();
    }

    /** Clicks the button labelled {@code label} in the open button menu. */
    private static void click(GameTestHelper test, HumanEntryGameTest.Fixture f, String label) {
        int slot = labels(f.a.player).indexOf(label);
        check(test, slot >= 0 && slot < ButtonMenu.PAGE_SIZE, "Button " + label + " in " + labels(f.a.player)
                + " (menu " + f.a.player.containerMenu.getClass().getSimpleName() + " #" + f.a.player.containerMenu.containerId + ")");
        f.a.player.containerMenu.clicked(slot, 0, ContainerInput.PICKUP, f.a.player);
        lastClick = System.nanoTime();
    }

    /**
     * Button menus drop a repeated click within {@link ButtonMenu#BUTTON_COOLDOWN_NANOS} of wall time, and game tests
     * tick far faster than a player clicks; steps that click wait this out.
     */
    private static long lastClick;

    /**
     * A failed assertion inside {@code thenExecute} is recorded, but the steps queued for the same tick still run and
     * may fail differently; the test then reports the last failure. Print the first one where it happened.
     */
    private static void check(GameTestHelper test, boolean condition, String message) {
        if (!condition) System.out.println("Workshop tools step failed: " + message);
        test.assertTrue(condition, message);
    }
    private static void checkNot(GameTestHelper test, boolean condition, String message) { check(test, !condition, message); }
    private static boolean cooled() { return System.nanoTime() - lastClick > ButtonMenu.BUTTON_COOLDOWN_NANOS + 50_000_000L; }

    /** A seat entity spawned on {@code cell}'s floor, as a builder places one. */
    private static Entity seatEntity(ServerLevel level, net.minecraft.world.entity.EntityType<?> type, BlockPos cell) {
        var entity = java.util.Objects.requireNonNull(type.create(level, new net.minecraft.world.entity.EntitySpawnRequest(
                net.minecraft.world.entity.EntitySpawnReason.COMMAND, true)));
        entity.snapTo(cell.getX() + .5, cell.getY(), cell.getZ() + .5, 0, 0);
        if (!level.addFreshEntity(entity)) throw new IllegalStateException("Could not add " + entity);
        return entity;
    }
    private static Cell cell(BlockPos pos) { return new Cell(pos.getX(), pos.getY(), pos.getZ()); }
    private static List<ArmorStand> markers(ServerLevel level, AABB box) {
        return level.getEntitiesOfClass(ArmorStand.class, box, MarkerStands::is);
    }

    /** The library's file names. */
    private static Set<String> library(HumanEntryGameTest.Fixture f) {
        var packs = LobbyWorld.open(f.server).storage().packs();
        if (!Files.isDirectory(packs)) return Set.of();
        try (var list = Files.list(packs)) {
            return list.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static PackContents read(Path pack) {
        try { return PackFile.read(pack, PackLimits.forServer(HardRushProperties.lobbyMaxSize())); }
        catch (dev.hardrush.lobby.pack.PackException e) { throw new IllegalStateException(e); }
    }

    private static void copy(Path from, Path to) {
        try (var walk = Files.walk(from)) {
            for (var p : walk.toList()) {
                var rel = from.relativize(p).toString();
                if (!(rel.startsWith("region") || rel.startsWith("entities") || rel.startsWith("poi"))) continue;
                var dest = to.resolve(rel);
                if (Files.isDirectory(p)) Files.createDirectories(dest);
                else { Files.createDirectories(dest.getParent()); Files.copy(p, dest); }
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
