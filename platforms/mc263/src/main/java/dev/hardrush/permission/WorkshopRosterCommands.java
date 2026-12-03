package dev.hardrush.permission;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.hardrush.core.lobby.workshop.WorkshopRoster.Role;
import java.util.ArrayList;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.NameAndId;

/**
 * {@code /hardrush workshop builder|admin add|remove|list}: the console's way to manage the workshop roster when nobody
 * is online to use the roster pages of the workshop chest. Workshop administrators only; a console is one.
 */
public final class WorkshopRosterCommands {
    private WorkshopRosterCommands() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            var workshop = Commands.literal("workshop").requires(HardRushPermissions.requireWorkshopAdmin());
            for (var role : Role.values()) workshop.then(role(role));
            dispatcher.register(Commands.literal("hardrush").then(workshop));
        });
    }

    private static LiteralArgumentBuilder<CommandSourceStack> role(Role role) {
        ArgumentType<GameProfileArgument.Result> players = GameProfileArgument.gameProfile();
        return Commands.literal(role == Role.ADMIN ? "admin" : "builder")
                .then(Commands.literal("add").then(Commands.argument("players", players).executes(c -> set(c, role, true))))
                .then(Commands.literal("remove").then(Commands.argument("players", players).executes(c -> set(c, role, false))))
                .then(Commands.literal("list").executes(c -> list(c.getSource(), role)));
    }

    private static int set(CommandContext<CommandSourceStack> context, Role role, boolean granted) throws CommandSyntaxException {
        var source = context.getSource();
        int changed = 0;
        for (NameAndId target : GameProfileArgument.getGameProfiles(context, "players")) {
            var result = WorkshopRosters.set(source.getServer(), role, target, granted, source.getTextName());
            if (result.changed()) {
                changed++;
                source.sendSuccess(() -> Component.literal(result.message()), true);
            } else source.sendFailure(Component.literal(result.message()));
        }
        return changed;
    }

    private static int list(CommandSourceStack source, Role role) {
        var members = WorkshopRosters.roster(source.getServer()).members(role);
        var label = WorkshopRosters.label(role);
        if (members.isEmpty()) {
            source.sendSuccess(() -> Component.literal(label + "名单是空的"
                    + (role == Role.ADMIN ? "；4 级管理员和有 " + HardRushPermissions.WORKSHOP_ADMIN_NODE + " 节点的玩家也是工坊管理员" : "")), false);
            return 0;
        }
        var lines = new ArrayList<String>();
        for (var member : members.entrySet()) {
            var online = source.getServer().getPlayerList().getPlayer(member.getKey()) != null;
            lines.add(member.getValue() + (online ? "（在线）" : ""));
        }
        source.sendSuccess(() -> Component.literal(label + "名单（" + members.size() + " 人）：" + String.join("、", lines)), false);
        return members.size();
    }
}
