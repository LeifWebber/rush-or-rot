package dev.hardrush.gametest;

import static dev.hardrush.gametest.WorkshopGameTest.click;
import static dev.hardrush.gametest.WorkshopGameTest.deop;
import static dev.hardrush.gametest.WorkshopGameTest.labels;
import static dev.hardrush.gametest.WorkshopGameTest.op;
import static dev.hardrush.gametest.WorkshopGameTest.packet;
import static dev.hardrush.gametest.WorkshopGameTest.tables;
import static dev.hardrush.gametest.WorkshopGameTest.workshop;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.hardrush.core.lobby.workshop.WorkshopRoster.Role;
import dev.hardrush.lobby.ButtonMenu;
import dev.hardrush.permission.HardRushPermissions;
import dev.hardrush.permission.WorkshopRosterFile;
import dev.hardrush.permission.WorkshopRosters;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.world.LobbyWorld;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Workshop roles apart from operator levels (issue 145): a builder who is no operator builds, a 2-level operator alone
 * does not, a 4-level operator is a workshop administrator, the roster pages grant and revoke, a revoked builder goes back
 * to camp on the next tick with the body they came with, and the roster survives a reload. A is a 2-level operator and a
 * listed builder when these steps start, B a listed builder without any operator level.
 */
final class WorkshopPermissionSteps {
    private WorkshopPermissionSteps() {}

    private static final class State {
        WorkshopGameTest.Body before;
    }

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        sequence.thenWaitUntil(() -> f.await(tables(f.b.player) == 1, "A builder who is no operator carries the workshop table"))
                .thenExecute(() -> {
                    test.assertFalse(HardRushPermissions.isRealOp(f.b.player, HardRushPermissions.OP_GAMEMASTER), "B holds no operator level");
                    test.assertTrue(HardRushPermissions.isWorkshopBuilder(f.b.player) && !HardRushPermissions.isWorkshopAdmin(f.b.player),
                            "B is a builder from the roster, not an administrator");
                    // The publish button of a builder is greyed and names the role it needs.
                    packet(f.b.player, "hardrush lobby");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(ButtonMenu.isMenu(f.b.player), "A builder who is no operator opens the workshop chest");
                    test.assertFalse(labels(f.b.player).contains("建设者名单"), "Builders do not see the roster pages");
                    click(f.b.player, labels(f.b.player).indexOf(workshop(f).draft("draft1").orElseThrow().name()));
                    int publish = labels(f.b.player).indexOf("发布");
                    test.assertTrue(publish >= 0, "The draft page has a publish button: " + labels(f.b.player));
                    var item = f.b.player.containerMenu.getSlot(publish).getItem();
                    test.assertFalse(item.is(Items.WRITTEN_BOOK), "…greyed out for a builder");
                    test.assertTrue(lore(f.b.player, publish).contains("需要工坊管理员"), "…saying it needs a workshop administrator: " + lore(f.b.player, publish));
                    test.assertValueEqual(workshop(f).publish(f.b.player, "draft1").orElse(""), "需要工坊管理员权限", "Builders cannot publish");
                    f.b.player.closeContainer();
                    // A builder who is no operator enters a draft (design 11.2).
                    s.before = WorkshopGameTest.Body.of(f.b.player);
                    var refusal = workshop(f).enter(f.b.player, "draft1");
                    test.assertTrue(refusal.isEmpty(), "A builder who is no operator enters: " + refusal.orElse(""));
                    f.b.acknowledge();
                    test.assertTrue(PlayerProfiles.building(f.b.player), "B builds");
                    // A 4-level operator is a workshop administrator without being listed.
                    op(f, f.a, PermissionLevel.OWNERS);
                    test.assertTrue(HardRushPermissions.isWorkshopAdmin(f.a.player), "A 4-level operator is a workshop administrator");
                    test.assertFalse(WorkshopRosters.roster(f.server).has(Role.ADMIN, f.a.profile.id()), "…without being on the roster");
                    packet(f.a.player, "hardrush lobby");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(ButtonMenu.isMenu(f.a.player), "The workshop chest opens for the administrator");
                    click(f.a.player, labels(f.a.player).indexOf("建设者名单"));
                    test.assertTrue(labels(f.a.player).contains(f.b.profile.name()), "The builder page lists B: " + labels(f.a.player));
                    // The menu revokes B while B builds.
                    click(f.a.player, labels(f.a.player).indexOf(f.b.profile.name()));
                    test.assertFalse(WorkshopRosters.roster(f.server).has(Role.BUILDER, f.b.profile.id()), "Clicking a listed builder revokes them");
                    test.assertFalse(HardRushPermissions.isWorkshopBuilder(f.b.player), "B is no builder any more");
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.b.player), "The revoked builder goes back on the next tick"))
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.isLobby((ServerLevel) f.b.player.level()), "Back in camp");
                    s.before.assertSame(test, f.b.player, "body of a revoked builder");
                    // A 2-level operator who is not listed gets nothing from the workshop.
                    op(f, f.b, PermissionLevel.GAMEMASTERS);
                    test.assertValueEqual(workshop(f).enter(f.b.player, "draft1").orElse(""), "需要建设者权限", "A 2-level operator alone cannot build");
                    packet(f.b.player, "hardrush lobby");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertFalse(ButtonMenu.isMenu(f.b.player), "…nor open the workshop");
                    test.assertValueEqual(tables(f.b.player), 0, "…nor carry the workshop table");
                    deop(f, f.b);
                    // The administrator page greys out the role a 4-level operator holds anyway.
                    click(f.a.player, labels(f.a.player).indexOf("返回大厅工坊"));
                    click(f.a.player, labels(f.a.player).indexOf("管理员名单"));
                    int self = labels(f.a.player).indexOf(f.a.profile.name());
                    test.assertTrue(self >= 0, "The administrator page lists A: " + labels(f.a.player));
                    test.assertFalse(f.a.player.containerMenu.getSlot(self).getItem().is(Items.PLAYER_HEAD), "A's entry is greyed out");
                    test.assertTrue(lore(f.a.player, self).contains("4 级管理员"), "…naming the operator level: " + lore(f.a.player, self));
                    click(f.a.player, self);
                    test.assertTrue(HardRushPermissions.isWorkshopAdmin(f.a.player), "Clicking it takes nothing away");
                    test.assertFalse(WorkshopRosters.roster(f.server).has(Role.ADMIN, f.a.profile.id()), "…and lists nobody");
                    f.a.player.closeContainer();
                    // The console manages the roster; a player who is no administrator cannot.
                    var console = f.server.createCommandSourceStack();
                    test.assertTrue(HardRushPermissions.isWorkshopAdmin(console), "The console is a workshop administrator");
                    test.assertValueEqual(execute(f, console, "hardrush workshop builder add " + f.b.profile.name()), 1, "The console adds a builder");
                    test.assertTrue(WorkshopRosters.roster(f.server).has(Role.BUILDER, f.b.profile.id()), "…to the roster");
                    test.assertValueEqual(execute(f, console, "hardrush workshop builder remove " + f.b.profile.name()), 1, "The console removes a builder");
                    test.assertFalse(WorkshopRosters.roster(f.server).has(Role.BUILDER, f.b.profile.id()), "…from the roster");
                    test.assertValueEqual(execute(f, f.b.player.createCommandSourceStack(), "hardrush workshop builder add " + f.b.profile.name()), -1,
                            "A player who is no administrator is refused");
                    test.assertFalse(WorkshopRosters.roster(f.server).has(Role.BUILDER, f.b.profile.id()), "…and changes nothing");
                    test.assertValueEqual(execute(f, console, "hardrush workshop builder add " + f.b.profile.name()), 1, "B is a builder again");
                    // What was written is read back as a restart would.
                    var file = WorkshopRosterFile.of(f.server.getWorldPath(LevelResource.ROOT));
                    try {
                        test.assertTrue(WorkshopRosterFile.read(file).has(Role.BUILDER, f.b.profile.id()), "The roster file lists B");
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    WorkshopRosters.configure(f.server);
                    test.assertTrue(WorkshopRosters.roster(f.server).has(Role.BUILDER, f.b.profile.id())
                            && WorkshopRosters.roster(f.server).has(Role.BUILDER, f.a.profile.id()), "The reloaded roster keeps its builders");
                    // A goes back to what the steps after these expect: a 2-level operator and a listed builder.
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                    test.assertFalse(HardRushPermissions.isWorkshopAdmin(f.a.player), "A 2-level operator is no workshop administrator");
                });
    }

    /** The command's result, or -1 when brigadier refused it. */
    private static int execute(HumanEntryGameTest.Fixture f, net.minecraft.commands.CommandSourceStack source, String command) {
        try { return f.server.getCommands().getDispatcher().execute(command, source); }
        catch (CommandSyntaxException refused) { return -1; }
    }

    private static String lore(ServerPlayer player, int slot) {
        var lore = player.containerMenu.getSlot(slot).getItem().getOrDefault(DataComponents.LORE, ItemLore.EMPTY);
        return String.join("\n", lore.lines().stream().map(line -> line.getString()).toList());
    }
}
