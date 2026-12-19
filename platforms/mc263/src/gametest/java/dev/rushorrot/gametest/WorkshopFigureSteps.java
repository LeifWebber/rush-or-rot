package dev.rushorrot.gametest;

import static dev.rushorrot.gametest.WorkshopGameTest.enter;
import static dev.rushorrot.gametest.WorkshopGameTest.op;
import static dev.rushorrot.gametest.WorkshopGameTest.workshop;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.ProblemKind;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.lobby.pack.LobbyAdmin;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.pack.PackFile;
import dev.rushorrot.lobby.pack.PackLimits;
import dev.rushorrot.lobby.pack.StandData;
import dev.rushorrot.lobby.workshop.Workshop;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.ItemLooks;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Custom figures and person stand settings in the workshop (design 自定义假人 6), appended to {@link WorkshopGameTest}'s
 * sequence: A places a figure marker, which shows A; sets it up through the dialog as a vanilla client drives it (a
 * plain web address refused with what was typed kept); names a player Mojang knows, found when saved; copies its own
 * gear onto it; then publishes draft1, reads the figure and its style back from the pack, and builds a draft from the
 * pack, whose markers carry the settings again, a ranked archive stand's rank too. A figure whose player is found only
 * when published follows that player afterwards: its marker in draft1 and in the draft from the pack both learn the UUID.
 */
final class WorkshopFigureSteps {
    /** A floor in the air inside draft1's range, clear of the camp. */
    private static final BlockPos SITE = new BlockPos(-30, 100, 30);
    private static final String FRIEND = "FigureFriend";
    private static final UUID FRIEND_ID = new UUID(0x4000L, 0x8000000000000042L);
    private static final PlayerSkin FRIEND_SKIN = new PlayerSkin("ZnJpZW5k", "c2ln");
    /** A player Mojang does not know yet when the figure naming them is set up, but does when it is published. */
    private static final String LATE = "LateFriend";
    private static final UUID LATE_ID = new UUID(0x4000L, 0x8000000000000043L);
    private static final PlayerSkin LATE_SKIN = new PlayerSkin("bGF0ZQ", "c2ln");
    private static final PersonPage PAGE = new PersonPage("欢迎来营地玩\n第二行",
            List.of(PageButton.url("B 站", "https://space.bilibili.com/1"), PageButton.copy("群号", "123456")));

    private static final class State {
        ArmorStand figure, ghost, archive, late;
        int rank;
        Point at;
        ItemStack helmet, sword, shield;
        String file, fromPack;
        int chat;
    }

    private WorkshopFigureSteps() {}

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        TestTeardown.atEnd(test, () -> ProfileLookup.override(null));
        sequence.thenExecute(() -> {
                    // A Mojang that knows one friend, by name and by UUID.
                    ProfileLookup.override(new ProfileLookup.Resolver(
                            name -> name.equalsIgnoreCase(FRIEND) ? Optional.of(new ProfileLookup.Found(FRIEND_ID, FRIEND_SKIN)) : Optional.empty(),
                            id -> id.equals(FRIEND_ID) ? Optional.of(new ProfileLookup.Found(FRIEND_ID, FRIEND_SKIN)) : Optional.empty()));
                    op(f, f.a, PermissionLevel.OWNERS);
                    f.place(f.a, Landing.CENTRAL);
                })
                .thenWaitUntil(() -> f.await(!f.ready(f.a) && f.idle(), "A stands in camp, not prepared"))
                .thenExecute(() -> {
                    enter(test, f, "draft1");
                    var level = draft(f, "draft1");
                    for (int cx = -3; cx <= 3; cx++) for (int cz = -3; cz <= 3; cz++) level.setChunkForced(cx, cz, true);
                    teleport(f, SITE.getX() + .5, SITE.getY() + 1, SITE.getZ() + 3.5);
                })
                .thenWaitUntil(() -> f.await(settled(draft(f, "draft1"), SITE), "The figure's site is loaded"))
                .thenExecute(() -> {
                    var level = draft(f, "draft1");
                    for (int x = -3; x <= 3; x++) for (int z = -2; z <= 2; z++) {
                        level.setBlockAndUpdate(SITE.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                        for (int y = 0; y < 3; y++) level.setBlockAndUpdate(SITE.offset(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                    // Design 6.1: the marker placed with the toolbox's item shows whoever placed it.
                    var item = MarkerStands.item(MarkerSpec.simple(LobbyFunction.FIGURE_SLOT, Binding.POINT));
                    check(test, item.is(Items.ARMOR_STAND) && new ItemStack(Items.CARVED_PUMPKIN).get(DataComponents.ITEM_MODEL).equals(item.get(DataComponents.ITEM_MODEL)),
                            "The figure's marker item looks like a carved pumpkin, not the display slot's armor stand");
                    f.a.player.getInventory().setSelectedSlot(0);
                    f.a.player.getInventory().setItem(0, item);
                    var below = SITE.below();
                    f.a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(below).add(0, .5, 0), Direction.UP, below, false), 11));
                    var placed = figures(level);
                    check(test, placed.size() == 1, "One figure marker placed: " + placed);
                    s.figure = placed.getFirst();
                    var data = StandData.of(s.figure);
                    test.assertValueEqual(data.who(), new Credit("", f.a.profile.name(), f.a.profile.id(), null), "It shows its placer, found as who they are");
                    test.assertValueEqual(s.figure.getCustomName().getString(), "【自定义假人】" + f.a.profile.name(), "…and is named after them");
                    // An archive stand given a rank, whose rank must survive a pack (the fix of 4c1fa0f8).
                    s.archive = MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT), SITE.getX() + 2.5, SITE.getY(), SITE.getZ() + .5, 0);
                    f.a.player.setShiftKeyDown(true);
                    interact(f, s.archive);
                    var ranked = ((MarkerTags.Ok) MarkerTags.parseMarker(s.archive.entityTags())).spec();
                    s.rank = ranked.rank();
                    check(test, s.rank > 0, "The archive stand took a rank: " + s.archive.entityTags());
                    // Design 6.2: sneaking opens the figure's settings.
                    interact(f, s.figure);
                    f.a.player.setShiftKeyDown(false);
                    var page = InfoDialogs.page(f.a);
                    check(test, page.startsWith("自定义假人设置") && page.contains("说明页面…") && page.contains("照抄我身上的装备"), "The figure's settings: " + page);
                    test.assertValueEqual(InfoDialogs.box(f.a, "account"), f.a.profile.name(), "…its player name box shows the placer");
                    InfoDialogs.press(test, f.a, "保存", Map.of("nickname", "小叶", "detail", "服主", "look", "head", "hittable", false, "pose", "sleeping"));
                    check(test, InfoDialogs.showing(f.a).isEmpty(), "Saving closes the settings");
                    data = StandData.of(s.figure);
                    test.assertValueEqual(data.who().name(), "小叶", "The nickname is kept");
                    test.assertValueEqual(data.detail(), "服主", "…the detail line");
                    test.assertValueEqual(data.style(), StandStyle.DEFAULT.withLook(StandLook.HEAD).withHittable(false).withPose(StandPose.SLEEPING), "…and the style");
                    test.assertValueEqual(s.figure.getCustomName().getString(), "【自定义假人】小叶", "The marker is named after the nickname");
                    // The page editor: a plain web address is refused, what was typed comes back.
                    f.a.player.setShiftKeyDown(true);
                    interact(f, s.figure);
                    f.a.player.setShiftKeyDown(false);
                    check(test, InfoDialogs.page(f.a).contains("躺下时不看人"), "A lying figure says its look does not apply: " + InfoDialogs.page(f.a));
                    InfoDialogs.press(test, f.a, "说明页面…", Map.of());
                    check(test, InfoDialogs.page(f.a).startsWith("说明页面"), "The page editor opens: " + InfoDialogs.page(f.a));
                    InfoDialogs.press(test, f.a, "保存", Map.of("page_text", PAGE.text(), "label0", "B 站", "value0", "http://space.bilibili.com/1",
                            "label1", "群号", "kind1", "copy", "value1", "123456"));
                    check(test, InfoDialogs.page(f.a).contains("第 1 行按钮：网址必须以 https:// 开头"), "A plain web address is refused in red: " + InfoDialogs.page(f.a));
                    test.assertValueEqual(InfoDialogs.box(f.a, "value0"), "http://space.bilibili.com/1", "…with what was typed still in the box");
                    test.assertValueEqual(StandData.of(s.figure).who().page(), PersonPage.EMPTY, "…and nothing saved");
                    InfoDialogs.press(test, f.a, "保存", Map.of("value0", "https://space.bilibili.com/1"));
                    check(test, InfoDialogs.page(f.a).contains("说明页面已保存"), "Saving the page goes back to the settings: " + InfoDialogs.page(f.a));
                    test.assertValueEqual(StandData.of(s.figure).who().page(), PAGE, "The page is on the marker");
                    // A player Mojang knows: looked for as the name is saved.
                    // The answer may already be in (a lookup done before it was waited for runs on this thread): a new
                    // name never keeps the old player's UUID either way.
                    InfoDialogs.press(test, f.a, "保存", Map.of("account", FRIEND));
                    check(test, !f.a.profile.id().equals(StandData.of(s.figure).who().id()), "A new player name never keeps the old player's UUID");
                })
                .thenWaitUntil(() -> f.await(FRIEND_ID.equals(StandData.of(s.figure).who().id()), "The friend is found and kept on the marker"))
                .thenExecute(() -> {
                    check(test, chat(f).stream().anyMatch(line -> line.contains("找到了玩家 " + FRIEND)), "The builder is told: " + chat(f));
                    test.assertValueEqual(StandData.of(s.figure).who(), new Credit("小叶", FRIEND, FRIEND_ID, null, PAGE), "Who the figure shows");
                    // Copying the builder's gear: what it looks like, nothing more.
                    s.helmet = new ItemStack(Items.DIAMOND_HELMET);
                    s.helmet.set(DataComponents.CUSTOM_NAME, Component.literal("我的头盔"));
                    s.sword = new ItemStack(Items.IRON_SWORD);
                    s.shield = new ItemStack(Items.SHIELD);
                    f.a.player.setItemSlot(EquipmentSlot.HEAD, s.helmet.copy());
                    f.a.player.setItemSlot(EquipmentSlot.OFFHAND, s.shield.copy());
                    f.a.player.getInventory().setItem(0, s.sword.copy());
                    f.a.player.setShiftKeyDown(true);
                    interact(f, s.figure);
                    f.a.player.setShiftKeyDown(false);
                    InfoDialogs.press(test, f.a, "照抄我身上的装备", Map.of());
                    check(test, InfoDialogs.page(f.a).contains("已照抄 3 件装备"), "Copying says what it did: " + InfoDialogs.page(f.a));
                    var gear = StandData.of(s.figure).style().gear();
                    checkGear(test, gear, s, "On the marker");
                    InfoDialogs.press(test, f.a, "保存", Map.of());
                    check(test, InfoDialogs.showing(f.a).isEmpty(), "Saved and closed");
                    f.a.player.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
                    f.a.player.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                    f.a.player.getInventory().setItem(0, ItemStack.EMPTY);
                    // A plain click describes the figure.
                    interact(f, s.figure);
                    var described = chat(f).getLast();
                    check(test, described.contains("站谁：小叶（@" + FRIEND + "） · 已找到这个玩家") && described.contains("说明页面：文字和 2 个按钮"),
                            "A plain click tells who stands there and how: " + described);
                    // The light check's reminders (design 6.3): a figure nobody was given to, and a player name nobody could have.
                    var level = draft(f, "draft1");
                    var anonymous = MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.FIGURE_SLOT, Binding.POINT), SITE.getX() - 2.5, SITE.getY(), SITE.getZ() + .5, 0);
                    var problems = workshop(f).checkNow("draft1").orElseThrow();
                    check(test, problems.stream().anyMatch(p -> p.kind() == ProblemKind.FIGURE && p.severity() == Severity.WARNING && p.message().contains("没填游戏 ID")),
                            "A figure nobody was given to is a reminder: " + problems);
                    anonymous.discard();
                    // A figure whose player nobody finds: published all the same, and named in the reminder.
                    s.ghost = MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.FIGURE_SLOT, Binding.POINT), SITE.getX() - 2.5, SITE.getY(), SITE.getZ() + .5, 0);
                    StandData.NONE.withWho(new Credit("幽灵", "GhostFigure", null, null)).writeTo(s.ghost);
                    // A figure set up while Mojang did not know its player, as a building manifest brings one in.
                    s.late = MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.FIGURE_SLOT, Binding.POINT), SITE.getX() + .5, SITE.getY(), SITE.getZ() - 1.5, 0);
                    StandData.NONE.withWho(new Credit("", LATE, null, null)).writeTo(s.late);
                    // By the time draft1 is published, Mojang knows them.
                    ProfileLookup.override(new ProfileLookup.Resolver(
                            name -> name.equalsIgnoreCase(FRIEND) ? Optional.of(new ProfileLookup.Found(FRIEND_ID, FRIEND_SKIN))
                                    : name.equalsIgnoreCase(LATE) ? Optional.of(new ProfileLookup.Found(LATE_ID, LATE_SKIN)) : Optional.empty(),
                            id -> id.equals(FRIEND_ID) ? Optional.of(new ProfileLookup.Found(FRIEND_ID, FRIEND_SKIN)) : Optional.empty()));
                    s.chat = f.a.client.packets(ClientboundSystemChatPacket.class).size();
                })
                .thenWaitUntil(() -> f.await(workshop(f).checkNow("draft1").orElseThrow().stream().noneMatch(p -> p.severity() == Severity.ERROR),
                        "Draft1 passes the light check: " + workshop(f).checkNow("draft1").orElseThrow()))
                .thenExecute(() -> check(test, workshop(f).publish(f.a.player, "draft1").isEmpty(), "Publishing draft1 starts"))
                .thenWaitUntil(() -> f.await(state(f).startsWith("DONE") || state(f).startsWith("FAILED"), "Draft1 is published"))
                .thenWaitUntil(() -> f.await(state(f).startsWith("FAILED") || chat(f).subList(Math.min(s.chat, chat(f).size()), chat(f).size()).stream().anyMatch(l -> l.contains("已发布为")),
                        "The publisher is told"))
                .thenExecute(() -> {
                    check(test, state(f).startsWith("DONE"), "Draft1 with its figure publishes: " + state(f));
                    // Found only at publish, kept on draft1's marker all the same (design 自定义假人 3).
                    test.assertValueEqual(StandData.of(s.late).who(), new Credit("", LATE, LATE_ID, null), "The late figure's marker learns its player");
                    var file = workshop(f).publishedFile("draft1").orElseThrow();
                    s.file = file.getFileName().toString();
                    LobbyPlan plan;
                    try { plan = PackFile.read(file, PackLimits.forServer(RushOrRotProperties.lobbyMaxSize())).plan(); }
                    catch (dev.rushorrot.lobby.pack.PackException e) { throw new IllegalStateException(e); }
                    s.at = plan.points(LobbyFunction.FIGURE_SLOT).stream().filter(p -> near(p, s.figure.position())).findFirst().orElse(null);
                    check(test, s.at != null, "The figure's point is in the pack: " + plan.points(LobbyFunction.FIGURE_SLOT));
                    var figure = plan.figure(s.at).orElseThrow();
                    test.assertValueEqual(figure.who(), new Credit("小叶", FRIEND, FRIEND_ID, FRIEND_SKIN, PAGE), "The pack's figure, with the skin found when published");
                    test.assertValueEqual(figure.detail(), "服主", "…its detail line");
                    var style = plan.style(s.at);
                    test.assertValueEqual(style.withGear(StandStyle.NO_GEAR), StandStyle.DEFAULT.withLook(StandLook.HEAD).withHittable(false).withPose(StandPose.SLEEPING),
                            "The pack's stand style");
                    checkGear(test, style.gear(), s, "In the pack");
                    var ghost = plan.points(LobbyFunction.FIGURE_SLOT).stream().filter(p -> near(p, s.ghost.position())).findFirst().flatMap(plan::figure).orElseThrow();
                    test.assertValueEqual(ghost.who(), new Credit("幽灵", "GhostFigure", null, null), "A figure nobody found goes along without a skin");
                    var told = chat(f).subList(Math.min(s.chat, chat(f).size()), chat(f).size()).stream().filter(l -> l.contains("已发布为")).findFirst().orElse("");
                    check(test, told.contains("假人 幽灵（@GhostFigure）") && told.contains("带 1 个外部链接"),
                            "The publish names the figure nobody found and counts the links: " + told);
                    var late = plan.points(LobbyFunction.FIGURE_SLOT).stream().filter(p -> near(p, s.late.position())).findFirst().flatMap(plan::figure).orElseThrow();
                    test.assertValueEqual(late.who(), new Credit("", LATE, LATE_ID, LATE_SKIN), "The pack's late figure, found at publish");
                    s.ghost.discard();
                    for (int cx = -3; cx <= 3; cx++) for (int cz = -3; cz <= 3; cz++) draft(f, "draft1").setChunkForced(cx, cz, false);
                    workshop(f).leave(f.a.player, null);
                })
                .thenWaitUntil(() -> f.await(LobbyAdmin.library(f.server).packs().stream().anyMatch(p -> p.fileName().equals(s.file) && p.installable()),
                        "The library lists the pack with the figure"))
                .thenExecute(() -> {
                    var before = new HashSet<String>();
                    for (var d : workshop(f).drafts()) before.add(d.id());
                    check(test, workshop(f).create(f.a.player, new Workshop.Seed.Pack(s.file, true)).isEmpty(), "A draft from the pack starts");
                    for (var d : workshop(f).drafts()) if (!before.contains(d.id())) s.fromPack = d.id();
                })
                .thenWaitUntil(() -> f.await(WorkshopGameTest.ready(f, s.fromPack), "The pack is a draft"))
                .thenExecute(() -> {
                    var level = draft(f, s.fromPack);
                    for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) level.setChunkForced((SITE.getX() >> 4) + dx, (SITE.getZ() >> 4) + dz, true);
                })
                .thenWaitUntil(() -> f.await(settled(draft(f, s.fromPack), SITE) && !figures(draft(f, s.fromPack)).isEmpty(), "The draft's figure marker is back"))
                .thenExecute(() -> {
                    var level = draft(f, s.fromPack);
                    var back = figures(level).stream().filter(m -> near(s.at, m.position())).findFirst().orElse(null);
                    check(test, back != null, "The figure's marker stands where it did: " + figures(level));
                    var data = StandData.of(back);
                    test.assertValueEqual(data.who(), new Credit("小叶", FRIEND, FRIEND_ID, null, PAGE), "Its marker remembers who, the player found and the page");
                    test.assertValueEqual(data.detail(), "服主", "…the detail line");
                    test.assertValueEqual(data.style().withGear(StandStyle.NO_GEAR), StandStyle.DEFAULT.withLook(StandLook.HEAD).withHittable(false).withPose(StandPose.SLEEPING),
                            "…and the style");
                    checkGear(test, data.style().gear(), s, "Back on the marker");
                    // The pack's tiles hold the late figure's marker as it was captured, before its player was found;
                    // the draft takes the player from the pack's figures.
                    var lateBack = figures(level).stream().filter(m -> near(new Point(s.late.getX(), s.late.getY(), s.late.getZ(), 0), m.position())).findFirst().orElse(null);
                    check(test, lateBack != null, "The late figure's marker is back: " + figures(level));
                    test.assertValueEqual(StandData.of(lateBack).who(), new Credit("", LATE, LATE_ID, null), "…knowing the player found at publish");
                    test.assertValueEqual(back.getCustomName().getString(), "【自定义假人】小叶", "…named after the figure");
                    var archive = level.getEntitiesOfClass(ArmorStand.class, new AABB(SITE).inflate(4), m -> MarkerStands.is(m)
                            && m.entityTags().contains(MarkerTags.FUNCTION + LobbyFunction.ARCHIVE_SLOT.id()));
                    check(test, archive.size() == 1 && archive.getFirst().entityTags().contains(MarkerTags.RANK + s.rank),
                            "The ranked archive stand keeps its rank " + s.rank + ": " + archive.stream().map(Entity::entityTags).toList());
                    for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) level.setChunkForced((SITE.getX() >> 4) + dx, (SITE.getZ() >> 4) + dz, false);
                    check(test, workshop(f).delete(f.a.player, s.fromPack).isEmpty(), "The draft from the pack is deleted");
                    ProfileLookup.override(null);
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                });
    }

    /** The helmet (its look, not its name), the sword and the shield, in their slots, and nothing else. */
    private static void checkGear(GameTestHelper test, List<String> gear, State s, String where) {
        var registries = test.getLevel().registryAccess();
        var expected = new ArrayList<ItemStack>(java.util.Collections.nCopies(StandStyle.SLOTS, ItemStack.EMPTY));
        expected.set(StandStyle.HEAD, ItemLooks.display(s.helmet));
        expected.set(StandStyle.MAIN_HAND, ItemLooks.display(s.sword));
        expected.set(StandStyle.OFF_HAND, ItemLooks.display(s.shield));
        for (int i = 0; i < StandStyle.SLOTS; i++) {
            var worn = ItemLooks.decode(gear.get(i), registries);
            check(test, ItemStack.isSameItemSameComponents(worn, expected.get(i)), where + ": slot " + i + " holds " + worn + ", not " + expected.get(i));
        }
        check(test, ItemLooks.decode(gear.get(StandStyle.HEAD), registries).get(DataComponents.CUSTOM_NAME) == null, where + ": the helmet's name stays with its owner");
    }

    private static List<ArmorStand> figures(ServerLevel level) {
        return level.getEntitiesOfClass(ArmorStand.class, new AABB(SITE).inflate(6), m -> MarkerStands.is(m)
                && m.entityTags().contains(MarkerTags.FUNCTION + LobbyFunction.FIGURE_SLOT.id()));
    }

    private static boolean near(Point p, Vec3 at) { return Math.abs(p.x() - at.x) < .01 && Math.abs(p.y() - at.y) < .01 && Math.abs(p.z() - at.z) < .01; }

    private static List<String> chat(HumanEntryGameTest.Fixture f) {
        return f.a.client.packets(ClientboundSystemChatPacket.class).stream().map(p -> p.content().getString()).toList();
    }

    private static String state(HumanEntryGameTest.Fixture f) { return workshop(f).publishState("draft1").orElse(""); }
    private static ServerLevel draft(HumanEntryGameTest.Fixture f, String id) { return workshop(f).level(id).orElseThrow(); }

    private static boolean settled(ServerLevel level, BlockPos at) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            var chunk = new net.minecraft.world.level.ChunkPos((at.getX() >> 4) + dx, (at.getZ() >> 4) + dz);
            if (!level.areEntitiesLoaded(chunk.pack())) return false;
        }
        return true;
    }

    private static void teleport(HumanEntryGameTest.Fixture f, double x, double y, double z) {
        f.a.player.teleportTo((ServerLevel) f.a.player.level(), x, y, z, Set.of(), 180, 30, true);
        f.a.acknowledge();
    }

    private static void interact(HumanEntryGameTest.Fixture f, Entity entity) {
        f.a.player.connection.handleInteract(new ServerboundInteractPacket(entity.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, false));
    }

    private static void check(GameTestHelper test, boolean condition, String message) {
        if (!condition) System.out.println("Workshop figure step failed: " + message);
        test.assertTrue(condition, message);
    }
}
