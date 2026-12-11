package dev.rushorrot.lobby.workshop;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.lobby.workshop.WorkshopAccess.Grant;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster.Role;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.ButtonMenu.Button;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.permission.RushOrRotPermissions;
import dev.rushorrot.permission.WorkshopRosters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * The builder list and the administrator list of the workshop (issue 145), opened from the workshop chest by workshop
 * administrators. Online players are heads with their skin; members who are offline stay listed under their cached name
 * so they can be removed. A click grants or revokes; a role that comes from the operator list or a permission plugin is
 * greyed out, since taking the roster entry away would not end it. Taking away one's own administrator role asks first.
 */
final class RosterMenu {
    private enum Page { LIST, CONFIRM_SELF }

    private RosterMenu() {}

    static boolean open(Workshop workshop, ServerPlayer player, Role role) {
        var page = new Page[]{Page.LIST};
        return ButtonMenu.open(player, Component.literal(WorkshopRosters.label(role) + "名单"), workshop.throttle, new ButtonMenu.Spec() {
            @Override public boolean valid(ServerPlayer owner) {
                return Workshop.get(owner.level().getServer()).orElse(null) == workshop && RushOrRotPermissions.isWorkshopAdmin(owner);
            }
            @Override public List<Button> buttons(ServerPlayer owner) {
                if (page[0] == Page.CONFIRM_SELF && RushOrRotPermissions.workshopGrant(owner, role) != Grant.ROSTER) page[0] = Page.LIST;
                return page[0] == Page.CONFIRM_SELF ? confirmSelf() : RosterMenu.buttons(owner, role);
            }
            @Override public void act(ServerPlayer owner, Button button) {
                switch (button.action()) {
                    case "confirm-self" -> page[0] = Page.CONFIRM_SELF;
                    case "cancel" -> page[0] = Page.LIST;
                    case "workshop" -> workshop.openMenu(owner);
                    default -> {
                        page[0] = Page.LIST;
                        RosterMenu.act(owner, role, button);
                    }
                }
            }
        });
    }

    private static List<Button> buttons(ServerPlayer viewer, Role role) {
        var server = viewer.level().getServer();
        var label = WorkshopRosters.label(role);
        var out = new ArrayList<Button>();
        out.add(new Button(Items.PAPER, label + "名单", "info", "", role == Role.ADMIN
                ? List.of("工坊管理员能发布、删除草稿，安装大厅包，", "管理这两份名单；4 级管理员自动是工坊管理员",
                        "点玩家头颅授予或撤销")
                : List.of("建设者能进入草稿搭建、新建草稿、贴入建筑", "工坊管理员自动也是建设者", "点玩家头颅授予或撤销")));
        // Online players first, by name; then listed members who are away.
        var shown = new LinkedHashMap<UUID, NameAndId>();
        server.getPlayerList().getPlayers().stream().sorted(Comparator.comparing(p -> p.getScoreboardName().toLowerCase(java.util.Locale.ROOT)))
                .forEach(p -> shown.put(p.getUUID(), p.nameAndId()));
        WorkshopRosters.roster(server).members(role).forEach((id, name) -> shown.putIfAbsent(id, new NameAndId(id, name)));
        for (var target : shown.values()) {
            var online = server.getPlayerList().getPlayer(target.id());
            var grant = RushOrRotPermissions.workshopGrant(server, target, role);
            var name = target.name() + (online == null ? "（离线）" : "");
            if (grant.granted() && !grant.revocable()) {
                out.add(Button.disabled(name, "已是" + label + " · " + source(grant)));
                continue;
            }
            var profile = online != null ? ResolvableProfile.createResolved(online.getGameProfile())
                    : ResolvableProfile.createResolved(new GameProfile(target.id(), target.name()));
            if (grant == Grant.ROSTER) {
                boolean self = target.id().equals(viewer.getUUID()) && role == Role.ADMIN;
                out.add(Button.head(profile, name, self ? "confirm-self" : "revoke", target.id().toString(),
                        List.of("状态：已是" + label, self ? "点击撤销你自己的" + label + "身份" : "点击撤销")));
            } else {
                out.add(Button.head(profile, name, "grant", target.id().toString(), List.of("状态：不是" + label, "点击授予" + label)));
            }
        }
        out.add(new Button(Items.ARROW, "返回大厅工坊", "workshop", ""));
        return out;
    }

    private static List<Button> confirmSelf() {
        return List.of(
                new Button(Items.PAPER, "撤销你自己的工坊管理员身份？", "info", "",
                        List.of("撤销后你不能再发布、删除草稿、安装大厅包和管理名单", "你仍是建设者，可以继续搭建",
                                "要恢复只能请别的工坊管理员或控制台授予")),
                new Button(Items.TNT, "确认撤销", "revoke-self", ""),
                new Button(Items.ARROW, "取消", "cancel", ""));
    }

    /** Where a role the roster cannot take back comes from. */
    private static String source(Grant grant) {
        return switch (grant) {
            case OPERATOR -> "4 级管理员，不能在这里撤销";
            case PLUGIN -> "由权限插件授予，不能在这里撤销";
            case ADMIN_ROSTER -> "因工坊管理员身份，在管理员名单里撤销";
            case ROSTER, NONE -> "";
        };
    }

    private static void act(ServerPlayer actor, Role role, Button button) {
        var server = actor.level().getServer();
        boolean granted;
        UUID id;
        switch (button.action()) {
            case "grant" -> { granted = true; id = UUID.fromString(button.value()); }
            case "revoke" -> { granted = false; id = UUID.fromString(button.value()); }
            case "revoke-self" -> { granted = false; id = actor.getUUID(); }
            default -> { return; }
        }
        var online = server.getPlayerList().getPlayer(id);
        var name = online != null ? online.getScoreboardName() : WorkshopRosters.roster(server).name(id).orElse(null);
        if (name == null) return;
        var result = WorkshopRosters.set(server, role, new NameAndId(id, name), granted, actor.getScoreboardName());
        if (result.changed()) Notices.hint(actor, result.message()); else Notices.refuse(actor, result.message());
    }
}
