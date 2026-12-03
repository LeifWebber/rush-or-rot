package dev.hardrush.permission;

import dev.hardrush.core.lobby.workshop.WorkshopAccess.Grant;
import dev.hardrush.core.lobby.workshop.WorkshopRoster;
import dev.hardrush.core.lobby.workshop.WorkshopRoster.Role;
import dev.hardrush.notice.Notices;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The workshop roster of a running server (issue 145): loaded from {@link WorkshopRosterFile} when the competition
 * starts, saved on every change. Granting and revoking go through {@link #set}, shared by the roster pages of the
 * workshop chest and the {@code /hardrush workshop} commands; callers check that the actor is a workshop administrator.
 * The file is tiny and changes only on a click or a command, so it is read and written on the server thread.
 */
public final class WorkshopRosters {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-workshop");
    private static final Map<MinecraftServer, WorkshopRosters> SERVICES = new IdentityHashMap<>();
    private static boolean initialized;

    private final Path file;
    private WorkshopRoster roster;
    /** The file on disk could not be read: it is kept aside before the first write replaces it. */
    private boolean damaged;

    private WorkshopRosters(Path file) { this.file = file; }

    /** Registers the name refresh on login; once per process. */
    public static void initialize() {
        if (initialized) return;
        initialized = true;
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            var service = SERVICES.get(server);
            if (service == null) return;
            var player = handler.player;
            var renamed = service.roster.renamed(player.getUUID(), player.getScoreboardName());
            // A failed save keeps the old name; the next login tries again.
            if (renamed != service.roster) service.commit(renamed);
        });
    }

    /** Reads the roster; a missing or unreadable file is an empty roster, never a failed start. Server thread. */
    public static void configure(MinecraftServer server) {
        var service = new WorkshopRosters(WorkshopRosterFile.of(server.getWorldPath(LevelResource.ROOT)));
        try {
            service.roster = WorkshopRosterFile.read(service.file);
        } catch (IOException | WorkshopRosterFile.Malformed error) {
            LOGGER.error("工坊名单 {} 读取失败，按空名单处理；下次改动名单前会把原文件另存为 .broken：{}", service.file, error.getMessage());
            service.roster = WorkshopRoster.EMPTY;
            service.damaged = true;
        }
        SERVICES.put(server, service);
    }

    public static void stop(MinecraftServer server) { SERVICES.remove(server); }

    /** The current roster; empty while no competition runs. */
    public static WorkshopRoster roster(MinecraftServer server) {
        var service = SERVICES.get(server);
        return service == null ? WorkshopRoster.EMPTY : service.roster;
    }

    /** What {@link #set} did, in words for whoever asked. */
    public record Result(boolean changed, String message) {}

    /**
     * Puts {@code target} on {@code role}'s list or takes them off, saves, and tells them when they are online. The
     * message says when another source keeps the role anyway. {@code actor} names who did it in the log.
     */
    public static Result set(MinecraftServer server, Role role, NameAndId target, boolean granted, String actor) {
        var service = SERVICES.get(server);
        if (service == null) return new Result(false, "工坊只在比赛模式下开放。");
        var label = label(role);
        var name = target.name();
        if (granted == service.roster.has(role, target.id()))
            return new Result(false, name + (granted ? " 已经在" : " 不在") + label + "名单里");
        var saveError = service.commit(granted ? service.roster.grant(role, target.id(), name) : service.roster.revoke(role, target.id()));
        // Nothing changed unless the file says so: a retry then really tries again, and a restart agrees with what was shown.
        if (saveError != null) return new Result(false, "名单没能保存，" + name + (granted ? " 没有加入" : " 没有移出") + label + "名单：" + saveError);
        LOGGER.info("{} 把 {}（{}）{}{}名单", actor, name, target.id(), granted ? "加入" : "移出", label);
        var player = server.getPlayerList().getPlayer(target.id());
        if (player != null) {
            // Commands only a builder sees (/hardrush lobby) come and go with the role.
            server.getCommands().sendCommands(player);
            tell(player, role, granted);
        }
        var still = granted ? Grant.NONE : HardRushPermissions.workshopGrant(server, target, role);
        var message = (granted ? "已把 " + name + " 加入" : "已把 " + name + " 移出") + label + "名单"
                + (still.granted() ? "（" + name + " 仍" + reason(still) + "拥有" + label + "权限）"
                        : !granted && role == Role.ADMIN ? "，仍保留建设者身份" : "");
        return new Result(true, message);
    }

    /** "建设者" or "管理员", as the roster pages and the commands say it. */
    public static String label(Role role) { return role == Role.ADMIN ? "工坊管理员" : "建设者"; }

    /** Why a role cannot be taken back from the roster, for lore and command feedback. */
    public static String reason(Grant grant) {
        return switch (grant) {
            case OPERATOR -> "因 4 级管理员身份";
            case PLUGIN -> "由权限插件授予而";
            case ADMIN_ROSTER -> "因工坊管理员身份";
            case ROSTER, NONE -> "";
        };
    }

    private static void tell(ServerPlayer player, Role role, boolean granted) {
        if (granted) Notices.personal(player, role == Role.ADMIN
                ? "你已成为" + Notices.key("工坊管理员") + " · 可以发布、删除草稿，安装大厅包，管理工坊名单；在营地时快捷栏会出现「大厅工坊」制图台"
                : "你已成为" + Notices.key("建设者") + " · 在营地时快捷栏会出现「大厅工坊」制图台，右键它进入大厅工坊");
        else Notices.personal(player, "你已被移出" + label(role) + "名单"
                + (HardRushPermissions.workshopGrant(player, role).granted() ? "（你仍从别处拥有这个权限）"
                        : role == Role.ADMIN ? " · 你仍是建设者" : ""));
    }

    /**
     * Saves {@code changed} and only then makes it the roster; returns why saving failed (the roster in memory and on
     * disk both stay as they were), or null. An unreadable file is first kept aside as {@code .broken}, once.
     */
    String commit(WorkshopRoster changed) {
        try {
            if (damaged && Files.exists(file)) {
                Files.copy(file, file.resolveSibling(file.getFileName() + ".broken"), StandardCopyOption.REPLACE_EXISTING);
                LOGGER.warn("无法读取的工坊名单已另存为 {}.broken", file.getFileName());
            }
            WorkshopRosterFile.write(file, changed);
        } catch (IOException error) {
            LOGGER.error("保存工坊名单 {} 失败", file, error);
            return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        }
        damaged = false;
        roster = changed;
        return null;
    }

    /** A roster service on {@code file} holding {@code roster}, without a server; for tests. */
    static WorkshopRosters detached(Path file, WorkshopRoster roster, boolean damaged) {
        var service = new WorkshopRosters(file);
        service.roster = roster;
        service.damaged = damaged;
        return service;
    }

    WorkshopRoster current() { return roster; }
}
