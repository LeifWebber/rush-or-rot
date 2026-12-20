package dev.rushorrot.gametest;

import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster;
import dev.rushorrot.permission.WorkshopRosters;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.workshop.Draft;
import dev.rushorrot.lobby.workshop.Toolkit;
import dev.rushorrot.lobby.workshop.Workshop;
import dev.rushorrot.admin.AdminConsole;
import dev.rushorrot.lobby.workshop.WorkshopTable;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyDimension;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Workshop drafts and the builder identity (design 11) on the production lifecycle and protection binding: native
 * logins and command packets, no graphical client.
 */
public final class WorkshopGameTest {
    @GameTest(maxTicks = 400000)
    public void buildersBorrowTheirLobbyBodyAndGiveItBackUnchanged(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.WORKSHOP)) { test.succeed(); return; }
        var f = new HumanEntryGameTest.Fixture(test);
        var s = new State();
        test.onEachTick(f::drain);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent()
                && !((RoundSession) f.service("SESSIONS")).mutationPending(), "Workshop camp ready"))
                .thenExecute(() -> { f.bind(); f.callbacks(); });
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.idle() && workshop(f).loaded(), "Profiles and workshop listing ready"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).drafts().isEmpty(), "A fresh world has no drafts");
                    test.assertTrue(workshop(f).enter(f.b.player, "draft1").isPresent(), "Nothing to enter yet");
                    test.assertValueEqual(tables(f.a.player), 0, "No workshop table without the permission");
                    // A keeps 2 levels for vanilla commands in the draft; the workshop itself needs the builder role.
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertValueEqual(tables(f.a.player), 0, "A 2-level operator alone is no builder and carries no workshop table");
                    test.assertValueEqual(consoles(f.a.player), 0, "…nor the admin panel, which only a 3-level operator can use");
                    packet(f.a.player, "ror lobby");
                    op(f, f.b, PermissionLevel.ADMINS);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertValueEqual(consoles(f.b.player), 1, "A 3-level operator in camp is handed the admin panel");
                    test.assertTrue(AdminConsole.CONSOLE.is(f.b.player.getInventory().getItem(AdminConsole.CONSOLE.slot())), "…in its own hotbar slot");
                    test.assertValueEqual(tables(f.b.player), 0, "…and no workshop table: running the match is no builder role");
                    f.b.player.getInventory().setSelectedSlot(AdminConsole.CONSOLE.slot());
                    f.b.player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(InfoDialogs.page(f.b).contains("立即开局"), "Right-clicking the admin panel opens /ror admin: " + InfoDialogs.page(f.b));
                    test.assertValueEqual(consoles(f.b.player), 1, "…and the panel item stays");
                    InfoDialogs.press(test, f.b, "关闭", java.util.Map.of());
                    f.server.getPlayerList().deop(new NameAndId(f.b.profile));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(InfoDialogs.showing(f.b).isEmpty(), "Closing the panel closes it");
                    test.assertValueEqual(consoles(f.b.player), 0, "A deopped player loses the admin panel");
                    test.assertFalse(ButtonMenu.isMenu(f.a.player), "A 2-level operator alone cannot open the workshop");
                    test.assertTrue(workshop(f).drafts().isEmpty(), "…nor start the first draft");
                    grant(f, f.a, WorkshopRoster.Role.BUILDER);
                })
                .thenWaitUntil(() -> f.await(tables(f.a.player) == 1, "A builder in camp is handed the workshop table"))
                .thenExecute(() -> {
                    test.assertValueEqual(tables(f.b.player), 0, "Others carry no workshop table");
                    var inventory = f.a.player.getInventory();
                    int slot = -1;
                    for (int i = 0; i < 9; i++) if (WorkshopTable.TABLE.is(inventory.getItem(i))) slot = i;
                    test.assertTrue(slot >= 0, "The table is in the hotbar");
                    inventory.setSelectedSlot(slot);
                    f.a.player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(ButtonMenu.isMenu(f.a.player), "Right-clicking the workshop table opens the workshop chest for a builder in camp");
                    test.assertValueEqual(tables(f.a.player), 1, "…and the table stays");
                    test.assertValueEqual(workshop(f).drafts().size(), 1, "The first look at an empty workshop starts a draft from the current lobby");
                    f.a.player.closeContainer();
                    packet(f.b.player, "ror lobby");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertFalse(ButtonMenu.isMenu(f.b.player), "Players who are no builders cannot open the workshop");
                    test.assertValueEqual(workshop(f).enter(f.b.player, "draft1").orElse(""), "草稿还在导入，稍等片刻", "An importing draft cannot be entered");
                })
                .thenWaitUntil(() -> f.await(ready(f, "draft1"), "Draft from the current lobby imported"))
                .thenExecute(() -> {
                    // Renaming goes through the real packets of a sealed camp body: the dialog must pass the network gates.
                    test.assertTrue(PlayerProfiles.sealed(f.a.player), "A builder in camp is a sealed body");
                    s.name = workshop(f).draft("draft1").orElseThrow().name();
                    packet(f.a.player, "ror lobby");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    click(f.a.player, labels(f.a.player).indexOf(s.name));
                    click(f.a.player, labels(f.a.player).indexOf("大厅信息"));
                    s.clicked = System.nanoTime();
                    test.assertFalse(ButtonMenu.isMenu(f.a.player), "The draft page's lobby info button closes the chest");
                    test.assertValueEqual(InfoDialogs.box(f.a, "name"), s.name, "…for a dialog whose name box starts from the current name");
                    test.assertFalse(InfoDialogs.page(f.a).contains("发布…"), "Outside the draft it offers no publish button: " + InfoDialogs.page(f.a));
                    InfoDialogs.press(test, f.a, "保存并关闭", java.util.Map.of("name", "   "));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), s.name, "A blank name keeps the old one");
                    test.assertTrue(ButtonMenu.isMenu(f.a.player) && labels(f.a.player).contains("大厅信息"), "Saving comes back to the draft's page");
                })
                .thenWaitUntil(() -> test.assertTrue(System.nanoTime() - s.clicked > ButtonMenu.BUTTON_COOLDOWN_NANOS + 50_000_000L, "Button cooldown"))
                .thenExecute(() -> {
                    click(f.a.player, labels(f.a.player).indexOf("大厅信息"));
                    s.clicked = System.nanoTime();
                    InfoDialogs.press(test, f.a, "保存并关闭", java.util.Map.of("name", "名".repeat(65)));
                    test.assertTrue(InfoDialogs.page(f.a).contains("大厅名最多 64 个字"), "A name too long is refused in red: " + InfoDialogs.page(f.a));
                    test.assertValueEqual(InfoDialogs.box(f.a, "name"), "名".repeat(65), "…with what was typed still in the box");
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), s.name, "…and nothing saved");
                    InfoDialogs.press(test, f.a, "保存并关闭", java.util.Map.of("name", " 新营地 "));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), "新营地", "Saving renames the draft, stripped");
                    test.assertTrue(ButtonMenu.isMenu(f.a.player) && labels(f.a.player).contains("新营地") && labels(f.a.player).contains("大厅信息"),
                            "…and comes back to the draft's page under the new name");
                })
                .thenWaitUntil(() -> test.assertTrue(System.nanoTime() - s.clicked > ButtonMenu.BUTTON_COOLDOWN_NANOS + 50_000_000L, "Button cooldown"))
                .thenExecute(() -> {
                    click(f.a.player, labels(f.a.player).indexOf("大厅信息"));
                    InfoDialogs.press(test, f.a, "不保存，关闭", java.util.Map.of("name", "不要这个"));
                    test.assertTrue(InfoDialogs.showing(f.a).isEmpty(), "Closing without saving closes the dialog");
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), "新营地", "…and keeps the name");
                    test.assertTrue(ButtonMenu.isMenu(f.a.player), "…back on the draft's page");
                    f.a.player.closeContainer();
                })
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).create(f.a.player, new Workshop.Seed.Blank()).isEmpty(), "A blank draft starts");
                    // Design 11.1 / 17: Fantasy dimensions keep their own world border.
                    var draft = workshop(f).level("draft1").orElseThrow();
                    var overworld = f.server.overworld().getWorldBorder();
                    double overworldSize = overworld.getSize(), lobbySize = LobbyWorld.open(f.server).holdingLevel().getWorldBorder().getSize();
                    test.assertValueEqual(draft.getWorldBorder().getSize(), (double) dev.rushorrot.RushOrRotProperties.lobbyMaxSize(), "The draft's border is its build range");
                    draft.getWorldBorder().setSize(100);
                    draft.getWorldBorder().setCenter(40, -40);
                    test.assertValueEqual(overworld.getSize(), overworldSize, "The overworld border is independent of a draft's");
                    test.assertValueEqual(overworld.getCenterX(), 0.0, "The overworld border centre is independent");
                    test.assertValueEqual(LobbyWorld.open(f.server).holdingLevel().getWorldBorder().getSize(), lobbySize, "The lobby border is independent");
                    draft.getWorldBorder().setCenter(0, 0);
                    draft.getWorldBorder().setSize(dev.rushorrot.RushOrRotProperties.lobbyMaxSize());
                })
                .thenWaitUntil(() -> f.await(ready(f, "draft2"), "Blank draft built"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).level("draft2").orElseThrow().getBlockState(new BlockPos(0, 64, 0)).is(Blocks.STONE), "Blank drafts have a stone pad");
                    // Players who are no builders and prepared participants stay out (design 11.2).
                    test.assertValueEqual(workshop(f).enter(f.b.player, "draft1").orElse(""), "需要建设者权限", "Players who are no builders cannot build");
                    grant(f, f.b, WorkshopRoster.Role.BUILDER);
                    f.place(f.b, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.b) && f.idle(), "Builder B prepares"))
                .thenExecute(() -> {
                    test.assertValueEqual(workshop(f).enter(f.b.player, "draft1").orElse(""), "你已准备参赛，先走出集结区", "A prepared participant cannot build");
                    f.place(f.b, Landing.CENTRAL);
                })
                .thenWaitUntil(() -> f.await(!f.ready(f.b) && f.idle(), "Builder B steps out"))
                .thenExecute(() -> {
                    // A camp-acquired item and a wounded, hungry, experienced body: none of it is in the sealed suspension.
                    f.a.player.getInventory().setItem(3, new ItemStack(Items.PAPER, 5));
                    f.a.player.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 2));
                    f.a.player.setExperienceLevels(3);
                    f.a.player.setHealth(15);
                    f.a.player.getFoodData().setFoodLevel(12);
                    s.before = Body.of(f.a.player);
                    enter(test, f, "draft1");
                })
                .thenWaitUntil(() -> f.await(markers(workshop(f).level("draft1").orElseThrow()) > 0, "Draft keeps the marker armor stands"))
                .thenExecute(() -> {
                    var draft = workshop(f).level("draft1").orElseThrow();
                    var lectern = LobbyPlanFixtures.block(f.server, LobbyFunction.RULES);
                    draft.getChunk(lectern);
                    test.assertTrue(draft.getBlockState(lectern).equals(LobbyWorld.open(f.server).holdingLevel().getBlockState(lectern)),
                            "The default camp's blocks are copied to the same coordinates");
                    test.assertValueEqual(markers(LobbyWorld.open(f.server).holdingLevel()), 0, "Installed lobbies carry no markers");
                    test.assertTrue(f.profiles.readyForFullCheckpoint(f.round()), "A builder does not hold full checkpoints up");
                    packet(f.a.player, "give @s diamond_block 64");
                    packet(f.a.player, "xp add @s 30 levels");
                    packet(f.a.player, "effect give @s speed 600");
                    packet(f.a.player, "ror lobby");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertTrue(f.a.player.getInventory().countItem(Items.DIAMOND_BLOCK) == 64, "Builders run vanilla commands through the network gate");
                    test.assertTrue(ButtonMenu.isMenu(f.a.player) && labels(f.a.player).contains("离开工坊，回到营地"), "A builder's menu offers leaving");
                    f.a.player.closeContainer();
                    f.a.player.getEnderChestInventory().setItem(1, new ItemStack(Items.NETHERITE_INGOT, 64));
                    // Block placement through the real packet.
                    f.a.player.getInventory().setSelectedSlot(0);
                    f.a.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND_BLOCK, 64));
                    // High above the camp, where nothing is in the way.
                    f.a.player.teleportTo((ServerLevel) f.a.player.level(), 0.5, 120, 0.5, Set.of(), 0, 0, true);
                    f.a.acknowledge();
                    var target = new BlockPos(3, 118, 0);
                    s.placed = target.above();
                    f.a.player.level().setBlockAndUpdate(target, Blocks.STONE.defaultBlockState());
                    f.a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(target).add(0, .5, 0), Direction.UP, target, false), 4));
                    test.assertTrue(f.a.player.level().getBlockState(s.placed).is(Blocks.DIAMOND_BLOCK), "Builders place blocks in their draft");
                    // Nobody dies in a workshop.
                    test.assertFalse(f.a.player.hurtServer((ServerLevel) f.a.player.level(), f.a.player.damageSources().genericKill(), Float.MAX_VALUE), "Lethal damage is refused");
                    packet(f.a.player, "kill @s");
                    packet(f.a.player, "gamemode survival");
                    // Out of the draft: refused by command and by direct teleport.
                    packet(f.a.player, "execute in minecraft:overworld run tp @s 0 120 0");
                    test.assertFalse(f.a.player.teleportTo(LobbyWorld.open(f.server).holdingLevel(), 0, 70, 0, Set.of(), 0, 0, true), "A builder cannot teleport to the lobby");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertTrue(f.a.player.isAlive() && PlayerProfiles.building(f.a.player), "/kill does not kill a builder");
                    test.assertTrue(LobbyDimension.isWorkshop((ServerLevel) f.a.player.level()), "A builder cannot leave its draft by command");
                    test.assertValueEqual(f.a.player.gameMode.getGameModeForPlayer(), GameType.SURVIVAL, "/gamemode is vanilla's for builders");
                    var level = f.a.player.level();
                    f.a.player.teleportTo((ServerLevel) level, 0.5, level.getMinY() - 30, 0.5, Set.of(), 0, 0, true);
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertTrue(f.a.player.isAlive() && f.a.player.getY() > f.a.player.level().getMinY(), "A fall into the void ends back at the entry");
                    test.assertTrue(PlayerProfiles.building(f.a.player), "Still building after the void");
                    workshop(f).leave(f.a.player, null);
                    s.before.assertSame(test, f.a.player, "fresh body");
                    test.assertTrue(f.profiles.readyForFullCheckpoint(f.round()), "Nor once the builder left");
                    test.assertTrue(workshop(f).level("draft1").map(l -> l.getBlockState(s.placed).is(Blocks.DIAMOND_BLOCK)).orElse(true), "The draft keeps the build");
                    f.place(f.a, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.idle(), "The returned body prepares normally"))
                .thenExecute(() -> { f.place(f.a, Landing.CENTRAL); })
                .thenWaitUntil(() -> f.await(!f.ready(f.a) && f.idle(), "And steps out again"))
                .thenExecute(() -> {
                    test.assertValueEqual(tables(f.a.player), 1, "The body back from the workshop carries the table again");
                    test.assertTrue(workshop(f).enter(f.a.player, "draft2").isEmpty(), "Enter the blank draft");
                    f.a.acknowledge();
                    test.assertValueEqual(tables(f.a.player), 0, "No workshop table inside a draft");
                    // A hotbar stack the tools push aside, and the checklist in hand.
                    f.a.player.getInventory().setItem(Toolkit.MANUAL_SLOT + 1, new ItemStack(Items.DIAMOND_BLOCK, 64));
                    f.a.player.getInventory().setSelectedSlot(Toolkit.CHECKLIST_SLOT);
                    f.a.player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    var inventory = f.a.player.getInventory();
                    for (int i = Toolkit.MANUAL_SLOT + 1; i < Toolkit.WAND_SLOT; i++)
                        test.assertTrue(inventory.getItem(i).is(Items.ARMOR_STAND), "The checklist fills the hotbar between the manual and the wand with missing markers: slot " + i + " " + inventory.getItem(i));
                    test.assertTrue(inventory.getItem(Toolkit.MANUAL_SLOT + 2).getHoverName().getString().contains("集结区"),
                            "…free slots first, in problem order: " + inventory.getItem(Toolkit.MANUAL_SLOT + 2).getHoverName().getString());
                    test.assertTrue(toolsInPlace(inventory), "…leaving the manual and the wand where they are");
                    test.assertValueEqual(inventory.countItem(Items.DIAMOND_BLOCK), 64, "The pushed-aside stack moved to the backpack");
                    boolean ominous = false;
                    for (int i = 9; i < 36; i++) {
                        var state = inventory.getItem(i).get(net.minecraft.core.component.DataComponents.BLOCK_STATE);
                        ominous |= inventory.getItem(i).is(Items.VAULT) && state != null && "true".equals(state.properties().get("ominous"));
                    }
                    test.assertTrue(ominous, "Missing vaults come with the vault block in the state they need");
                    test.assertTrue(inventory.countItem(Items.ENDER_CHEST) >= 1, "The missing locker comes with an ender chest");
                    var checklist = inventory.getItem(Toolkit.CHECKLIST_SLOT).getHoverName().getString();
                    test.assertTrue(checklist.contains("挡着发布"), "The checklist's name counts the blocking problems: " + checklist);
                    var bar = dev.rushorrot.notice.StatusBars.shown(f.a.player).map(b -> b.getName().getString()).orElse("");
                    test.assertTrue(bar.contains("不能发布") && bar.contains("缺【集结区】"), "The status bar names what blocks publishing: " + bar);
                    workshop(f).leave(f.a.player, null);
                });
        WorkshopToolSteps.run(test, f, sequence);
        WorkshopPublishBookSteps.run(test, f, sequence);
        WorkshopManifestSteps.run(test, f, sequence);
        WorkshopDraftScopeSteps.run(test, f, sequence);
        WorkshopPermissionSteps.run(test, f, sequence);
        honoursInADraft(test, f, sequence);
        sequence.thenExecute(() -> f.a.disconnect());
        f.a.login(sequence);
        sequence.thenExecute(() -> {
                    // A restored profile (same generation, sealed suspension reloaded on login).
                    s.before = Body.of(f.a.player);
                    enter(test, f, "draft1");
                    packet(f.a.player, "give @s diamond_block 64");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    workshop(f).leave(f.a.player, null);
                    s.before.assertSame(test, f.a.player, "restored body");
                    enter(test, f, "draft1");
                    packet(f.a.player, "give @s diamond_block 64");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertValueEqual(f.a.player.getInventory().countItem(Items.DIAMOND_BLOCK), 64, "Creative items before disconnecting");
                    f.a.disconnect();
                });
        f.a.login(sequence);
        sequence.thenExecute(() -> {
                    test.assertTrue(LobbyWorld.isLobby((ServerLevel) f.a.player.level()), "A builder who disconnected comes back to camp");
                    test.assertValueEqual(f.a.player.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, "…in adventure mode");
                    test.assertValueEqual(f.a.player.getInventory().countItem(Items.DIAMOND_BLOCK), 0, "…without creative items");
                    test.assertFalse(PlayerProfiles.building(f.a.player), "…and not building");
                })
                .thenWaitUntil(() -> f.await(tables(f.a.player) == 1, "The camp body carries the workshop table again"))
                .thenExecute(() -> {
                    // The workshop is a world beside the round's: the challenge starting leaves its builders alone.
                    s.before = Body.of(f.a.player);
                    enter(test, f, "draft1");
                    packet(f.a.player, "give @s diamond_block 64");
                    f.place(f.b, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.b) && f.idle(), "B prepares while A builds"))
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.building(f.a.player), "Countdown keeps the workshop open");
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
                })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && !PlayerProfiles.isLocked(f.b.player)
                        && f.idle(), "The challenge starts"))
                .thenIdle(5)
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.building(f.a.player), "The challenge starting leaves the builder in the draft");
                    test.assertValueEqual(f.a.player.getInventory().countItem(Items.DIAMOND_BLOCK), 64, "…with what they hold there");
                    test.assertTrue(f.profiles.readyForFullCheckpoint(f.round()), "The running challenge may save full checkpoints while somebody builds");
                    test.assertValueEqual(tables(f.b.player), 0, "A builder entering the challenge leaves the workshop table in camp");
                    test.assertValueEqual(workshop(f).enter(f.b.player, "draft1").orElse(""), "你正在挑战中，回到营地后再进工坊",
                            "Whoever plays in the round's worlds cannot step into a draft");
                    workshop(f).leave(f.a.player, null);
                    test.assertTrue(LobbyWorld.isLobby((ServerLevel) f.a.player.level()), "The builder walks back to camp during the challenge");
                    s.before.assertSame(test, f.a.player, "body back in camp during the challenge");
                    test.assertTrue(workshop(f).enter(f.a.player, "draft1").isEmpty(), "…and into the draft again while the challenge runs");
                    test.assertTrue(PlayerProfiles.building(f.a.player), "Building during the challenge");
                    workshop(f).leave(f.a.player, null);
                    test.assertTrue(workshop(f).draft("draft1").isPresent(), "The draft stays");
                    // Deleting is for workshop administrators; the draft's directory goes.
                    test.assertValueEqual(workshop(f).delete(f.a.player, "draft2").orElse(""), "需要工坊管理员权限", "Builders cannot delete");
                    op(f, f.a, PermissionLevel.OWNERS);
                    test.assertTrue(workshop(f).delete(f.a.player, "draft2").isEmpty(), "4-level operators are workshop administrators and delete drafts");
                    test.assertTrue(workshop(f).draft("draft2").isEmpty(), "Deleted");
                })
                .thenWaitUntil(() -> f.await(!java.nio.file.Files.exists(f.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                        .resolve("rush_or_rot/workshop/draft2")), "Draft files deleted"))
                // Whoever left the round for good builds like anybody in camp: the exit is reconciled every tick and
                // must not walk them out of the draft again.
                .thenExecute(() -> f.server.getCommands().performPrefixedCommand(f.server.createCommandSourceStack(),
                        "ror admin withdraw " + f.b.profile.name() + " 改去建营地"))
                .thenWaitUntil(() -> f.await(f.round().participants().get(f.b.profile.id()).role() == dev.rushorrot.core.round.ParticipantRole.WITHDRAWN
                        && PlayerProfiles.canMoveInLobby(f.b.player) && f.idle(), "B withdraws and stands in camp"))
                .thenExecute(() -> test.assertValueEqual(workshop(f).enter(f.b.player, "draft1").orElse(""), "", "A withdrawn builder enters a draft"))
                .thenIdle(10)
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.building(f.b.player), "…and stays there");
                    workshop(f).leave(f.b.player, null);
                });
        WorkshopRotationSteps.run(test, f, sequence);
        WorkshopFigureSteps.run(test, f, sequence);
        WorkshopPreviewSteps.run(test, f, sequence);
        sequence.thenExecute(() -> { f.a.disconnect(); f.b.disconnect(); })
                .thenSucceed();
    }

    private static final class State {
        Body before;
        BlockPos placed;
        String name;
        long clicked;
    }

    /** What leaving a workshop must give back. */
    record Body(List<ItemStack> inventory, List<ItemStack> enderChest, int level, float progress, float health, int food,
                        List<String> advancements, String dimension, int effects) {
        static Body of(ServerPlayer p) {
            var inventory = new ArrayList<ItemStack>();
            // The camp's tools are projected for their holders, never a possession: a body that lost the role lacks them.
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                var stack = p.getInventory().getItem(i);
                inventory.add(dev.rushorrot.lobby.CampTool.any(stack) ? ItemStack.EMPTY : stack.copy());
            }
            var ender = new ArrayList<ItemStack>();
            for (int i = 0; i < p.getEnderChestInventory().getContainerSize(); i++) ender.add(p.getEnderChestInventory().getItem(i).copy());
            var done = new ArrayList<String>();
            for (var holder : p.level().getServer().getAdvancements().getAllAdvancements()) {
                var progress = p.getAdvancements().getOrStartProgress(holder);
                if (progress.hasProgress()) done.add(holder.id() + "=" + progress.getCompletedCriteria());
            }
            return new Body(inventory, ender, p.experienceLevel, p.experienceProgress, p.getHealth(), p.getFoodData().getFoodLevel(),
                    done, p.level().dimension().identifier().toString(), p.getActiveEffects().size());
        }
        void assertSame(GameTestHelper test, ServerPlayer p, String what) {
            var now = of(p);
            for (int i = 0; i < inventory.size(); i++)
                test.assertTrue(ItemStack.matches(inventory.get(i), now.inventory.get(i)), what + ": inventory slot " + i + " " + now.inventory.get(i));
            for (int i = 0; i < enderChest.size(); i++)
                test.assertTrue(ItemStack.matches(enderChest.get(i), now.enderChest.get(i)), what + ": ender chest slot " + i + " " + now.enderChest.get(i));
            test.assertValueEqual(now.level, level, what + ": experience level");
            test.assertValueEqual(now.progress, progress, what + ": experience progress");
            test.assertValueEqual(now.health, health, what + ": health");
            test.assertValueEqual(now.food, food, what + ": food");
            test.assertValueEqual(now.advancements, advancements, what + ": advancements");
            test.assertValueEqual(now.dimension, dimension, what + ": dimension");
            test.assertValueEqual(now.effects, effects, what + ": effects");
            test.assertValueEqual(p.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, what + ": adventure mode");
            test.assertFalse(p.getAbilities().mayfly || p.getAbilities().flying || p.getAbilities().instabuild, what + ": no creative abilities");
            test.assertTrue(PlayerProfiles.canMoveInLobby(p) && PlayerProfiles.isLocked(p), what + ": an ordinary camp body again");
        }
    }

    /**
     * A winner is still in camp while building: the champion keeps the elytra, the rocket, the gold name and the outline
     * inside its own draft, and sees the outline on itself. Only the honour roll is scripted.
     */
    private static void honoursInADraft(GameTestHelper test, HumanEntryGameTest.Fixture f, net.minecraft.gametest.framework.GameTestSequence sequence) {
        var honours = dev.rushorrot.lobby.LobbyInteractions.get(f.server).orElseThrow().honours();
        var from = new int[1];
        sequence.thenExecute(() -> {
                    if (PlayerProfiles.building(f.a.player)) workshop(f).leave(f.a.player, null);
                    var id = f.a.profile.id();
                    var roll = new dev.rushorrot.core.record.HonourRoll(java.util.Map.of(id, 1L),
                            Optional.of(new dev.rushorrot.core.record.HonourRoll.Crown(id, java.util.UUID.randomUUID())), Set.of());
                    honours.useSource(() -> java.util.concurrent.CompletableFuture.completedFuture(roll));
                })
                .thenWaitUntil(() -> f.await(dev.rushorrot.lobby.CampHonours.isElytra(f.a.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST)),
                        "The champion's honours in camp"))
                .thenExecute(() -> {
                    from[0] = f.a.client.packets().size();
                    enter(test, f, "draft1");
                })
                .thenWaitUntil(() -> f.await(dev.rushorrot.lobby.CampHonours.isElytra(f.a.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST))
                        && honourRockets(f.a.player) == 1 && ownGlow(f, from[0]), "A builder keeps the elytra, the rocket and its own outline in the draft: chest="
                        + f.a.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST) + ", rockets=" + honourRockets(f.a.player)
                        + ", glow=" + ownGlow(f, from[0]) + ", honourBody=" + PlayerProfiles.campHonourBody(f.a.player)))
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.building(f.a.player) && PlayerProfiles.campHonourBody(f.a.player), "A builder is still in camp");
                    var teams = f.a.client.packets(net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.class);
                    var own = teams.stream().filter(packet -> packet.getName().equals("ror_honour_" + f.a.profile.name())
                            && packet.getParameters().isPresent()).reduce((first, second) -> second).orElseThrow();
                    test.assertValueEqual(own.getParameters().orElseThrow().color(), Optional.of(net.minecraft.world.scores.TeamColor.GOLD),
                            "The builder still reads its own name in gold");
                    workshop(f).leave(f.a.player, null);
                    honours.useSource(null);
                })
                .thenWaitUntil(() -> f.await(honourRockets(f.a.player) == 0
                        && !dev.rushorrot.lobby.CampHonours.is(f.a.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST)),
                        "The scripted roll is gone, and its honours with it"));
    }

    private static int honourRockets(ServerPlayer player) {
        int found = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) if (dev.rushorrot.lobby.CampHonours.isRocket(player.getInventory().getItem(i))) found++;
        return found;
    }

    /** Whether the client was sent its own shared flags with the glow bit since packet {@code from}. */
    private static boolean ownGlow(HumanEntryGameTest.Fixture f, int from) {
        int flags = dev.rushorrot.disguise.mixin.SharedFlagsAccessor.ror$sharedFlags().id();
        var packets = f.a.client.packets();
        for (var packet : packets.subList(Math.min(from, packets.size()), packets.size())) {
            if (!(packet instanceof net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket data) || data.id() != f.a.player.getId()) continue;
            for (var value : data.packedItems()) if (value.id() == flags && value.value() instanceof Byte bits && (bits & 1 << 6) != 0) return true;
        }
        return false;
    }

    static Workshop workshop(HumanEntryGameTest.Fixture f) { return Workshop.get(f.server).orElseThrow(); }
    static boolean ready(HumanEntryGameTest.Fixture f, String id) {
        return workshop(f).draft(id).filter(d -> d.state() == Draft.State.READY).isPresent();
    }
    static void enter(GameTestHelper test, HumanEntryGameTest.Fixture f, String id) {
        var refusal = workshop(f).enter(f.a.player, id);
        test.assertTrue(refusal.isEmpty(), "Enter: " + refusal.orElse(""));
        f.a.acknowledge();
        test.assertTrue(PlayerProfiles.building(f.a.player) && !PlayerProfiles.sealed(f.a.player), "A builder passes the isolation gates");
        test.assertTrue(PlayerProfiles.isLocked(f.a.player), "…but is never a round body");
        test.assertValueEqual(f.a.player.gameMode.getGameModeForPlayer(), GameType.CREATIVE, "Builders fly in creative");
        test.assertTrue(f.a.player.getAbilities().flying, "…already flying");
        var inventory = f.a.player.getInventory();
        int items = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) if (!inventory.getItem(i).isEmpty()) items++;
        test.assertTrue(items == 5 && toolsInPlace(inventory), "…holding only the manual, the wand, the checklist, the publish book and the toolbox");
    }
    /** The manual in hotbar slot 1, then the wand, the checklist, the publish book and the toolbox in slots 6 to 9. */
    static boolean toolsInPlace(net.minecraft.world.entity.player.Inventory inventory) {
        return Toolkit.kind(inventory.getItem(Toolkit.MANUAL_SLOT)).orElse("").equals("manual")
                && Toolkit.kind(inventory.getItem(Toolkit.WAND_SLOT)).orElse("").equals("wand")
                && Toolkit.kind(inventory.getItem(Toolkit.CHECKLIST_SLOT)).orElse("").equals("checklist")
                && Toolkit.kind(inventory.getItem(Toolkit.PUBLISH_SLOT)).orElse("").equals("publish")
                && Toolkit.kind(inventory.getItem(Toolkit.TOOLBOX_SLOT)).orElse("").equals("toolbox");
    }
    /** Admin panels on the body, the cursor included. */
    static int consoles(ServerPlayer player) {
        int n = AdminConsole.CONSOLE.is(player.containerMenu.getCarried()) ? 1 : 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++)
            if (AdminConsole.CONSOLE.is(player.getInventory().getItem(i))) n += player.getInventory().getItem(i).getCount();
        return n;
    }
    /** Workshop tables on the body, the cursor included. */
    static int tables(ServerPlayer player) {
        int n = WorkshopTable.TABLE.is(player.containerMenu.getCarried()) ? 1 : 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++)
            if (WorkshopTable.TABLE.is(player.getInventory().getItem(i))) n += player.getInventory().getItem(i).getCount();
        return n;
    }
    static void op(HumanEntryGameTest.Fixture f, HumanEntryGameTest.Fixture.Peer peer, PermissionLevel level) {
        f.server.getPlayerList().op(new NameAndId(peer.profile), Optional.of(LevelBasedPermissionSet.forLevel(level)), Optional.empty());
    }
    static void deop(HumanEntryGameTest.Fixture f, HumanEntryGameTest.Fixture.Peer peer) {
        f.server.getPlayerList().deop(new NameAndId(peer.profile));
    }
    /** Puts {@code peer} on the workshop roster as an administrator would. */
    static void grant(HumanEntryGameTest.Fixture f, HumanEntryGameTest.Fixture.Peer peer, WorkshopRoster.Role role) {
        WorkshopRosters.set(f.server, role, new NameAndId(peer.profile), true, "gametest");
    }
    /** A left click on a slot of the open menu, as the native client sends it. */
    static void click(ServerPlayer player, int slot) {
        var menu = player.containerMenu;
        player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot, (byte) 0,
                ContainerInput.PICKUP, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
    }
    static void packet(ServerPlayer player, String command) {
        player.connection.handleChatCommand(new ServerboundChatCommandPacket(command));
    }
    private static int markers(ServerLevel level) {
        return level.getEntities(EntityTypes.ARMOR_STAND, stand -> stand.entityTags().stream().anyMatch(t -> t.startsWith(MarkerTags.PREFIX))).size();
    }
    static List<String> labels(ServerPlayer player) {
        var out = new ArrayList<String>();
        for (int i = 0; i < Math.min(54, player.containerMenu.slots.size()); i++) out.add(player.containerMenu.getSlot(i).getItem().getHoverName().getString());
        return out;
    }
}
