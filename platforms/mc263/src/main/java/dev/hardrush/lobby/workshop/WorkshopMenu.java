package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.plan.PackLook;
import dev.hardrush.core.lobby.plan.PackManifest;
import dev.hardrush.core.lobby.workshop.WorkshopRoster;
import dev.hardrush.lobby.AnvilPrompt;
import dev.hardrush.lobby.ButtonMenu;
import dev.hardrush.lobby.ButtonMenu.Button;
import dev.hardrush.lobby.pack.LobbyAdmin;
import dev.hardrush.lobby.pack.PackIcons;
import dev.hardrush.notice.Notices;
import dev.hardrush.permission.HardRushPermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

/**
 * The workshop chest (design 12), opened by the camp's {@link WorkshopTable} or {@code /hardrush lobby}: the draft
 * list, a draft's page (enter, rename, publish, delete), its publish page and the new-draft page. Renaming happens in
 * an {@link AnvilPrompt}, which comes back to the draft's page. Buttons a player may not
 * use are greyed out with the reason in their lore.
 * The pack library, install and roll-back live in {@link LobbyAdminMenu}; the builder and administrator lists in
 * {@link RosterMenu}. Builders open it; what only workshop administrators may do is checked again on every click.
 */
final class WorkshopMenu {
    private enum Page { LIST, DRAFT, CONFIRM_DELETE, NEW, PUBLISH }

    /** Per opened menu: which page it shows. */
    private static final class View {
        Page page = Page.LIST;
        String selected;
    }

    private WorkshopMenu() {}

    static boolean open(Workshop workshop, ServerPlayer player) { return open(workshop, player, new View()); }

    /** Opens straight on a draft's page. */
    private static boolean openDraft(Workshop workshop, ServerPlayer player, String id) {
        var view = new View();
        view.page = Page.DRAFT;
        view.selected = id;
        return open(workshop, player, view);
    }

    private static boolean open(Workshop workshop, ServerPlayer player, View view) {
        return ButtonMenu.open(player, Component.literal("大厅工坊"), workshop.throttle, new ButtonMenu.Spec() {
            @Override public boolean valid(ServerPlayer owner) {
                return Workshop.get(owner.level().getServer()).orElse(null) == workshop && HardRushPermissions.isWorkshopBuilder(owner);
            }
            @Override public List<Button> buttons(ServerPlayer owner) { return WorkshopMenu.buttons(workshop, owner, view); }
            @Override public void act(ServerPlayer owner, Button button) { WorkshopMenu.act(workshop, owner, view, button); }
            @Override public boolean pick(ServerPlayer owner, net.minecraft.world.item.ItemStack item) {
                // On a draft's page, clicking an item in one's own inventory makes its type the draft's icon.
                if (view.page != Page.DRAFT || view.selected == null) return false;
                workshop.setIcon(owner, view.selected, item).ifPresent(reason -> Notices.refuse(owner, reason));
                return true;
            }
        });
    }

    private static List<Button> buttons(Workshop workshop, ServerPlayer player, View view) {
        if (!workshop.loaded())
            return List.of(new Button(Items.CLOCK, workshop.failure().orElse("工坊正在读取…"), "info", ""));
        var selected = view.selected == null ? null : workshop.draft(view.selected).orElse(null);
        if (selected == null && view.page != Page.LIST && view.page != Page.NEW) view.page = Page.LIST;
        // A page only administrators reach falls back when the role is gone.
        if ((view.page == Page.PUBLISH || view.page == Page.CONFIRM_DELETE) && !HardRushPermissions.isWorkshopAdmin(player)) view.page = Page.DRAFT;
        var out = new ArrayList<Button>();
        switch (view.page) {
            case LIST -> {
                for (var draft : workshop.drafts()) out.add(new Button(draft.state() == Draft.State.READY ? Items.FILLED_MAP : Items.MAP,
                        draft.name(), "draft", draft.id(), summary(workshop, draft)));
                out.add(workshop.drafts().size() >= Workshop.MAX_DRAFTS
                        ? Button.disabled("新建草稿", "草稿已满 " + Workshop.MAX_DRAFTS + " 个，先删除一个")
                        : new Button(Items.WRITABLE_BOOK, "新建草稿", "new", ""));
                boolean admin = HardRushPermissions.isWorkshopAdmin(player);
                out.add(admin ? new Button(Items.BOOKSHELF, "大厅包库与安装", "admin", "")
                        : Button.disabled("大厅包库与安装", Workshop.NEEDS_ADMIN));
                if (admin) {
                    out.add(new Button(Items.PLAYER_HEAD, "建设者名单", "roster", "builder",
                            List.of("授予或撤销建设者：进入草稿、搭建、贴入建筑", "点开后点玩家头颅切换")));
                    out.add(new Button(Items.WITHER_SKELETON_SKULL, "管理员名单", "roster", "admin",
                            List.of("授予或撤销工坊管理员：另可发布、删除、", "安装大厅包和管理名单")));
                }
                if (workshop.buildingIn(player).isPresent()) out.add(new Button(Items.OAK_DOOR, "离开工坊，回到营地", "leave", ""));
            }
            case DRAFT -> {
                out.add(new Button(Items.PAPER, selected.name(), "info", "", summary(workshop, selected)));
                var refusal = enterRefusal(workshop, player, selected);
                out.add(refusal == null ? new Button(Items.ENDER_PEARL, "进入工坊", "enter", selected.id())
                        : Button.disabled("进入工坊", refusal));
                out.add(new Button(Items.NAME_TAG, "重命名", "rename", selected.id(),
                        List.of("在铁砧界面输入新名字，不耗经验", "发布时它就是大厅包的名字")));
                lookButtons(selected, out);
                var job = workshop.publishJob(selected.id()).orElse(null);
                boolean admin = HardRushPermissions.isWorkshopAdmin(player);
                if (!admin) out.add(Button.disabled("发布", Workshop.NEEDS_ADMIN));
                else if (job != null) out.add(new Button(Items.WRITTEN_BOOK, "发布：" + job.progress(), "publish-page", selected.id()));
                else if (selected.state() != Draft.State.READY) out.add(Button.disabled("发布", "草稿还在导入"));
                else out.add(new Button(Items.WRITTEN_BOOK, "发布", "publish", selected.id(),
                        List.of(selected.packId() == null ? "检查整个范围、打包成新的大厅包"
                                        : "检查整个范围、打包成 " + selected.packId() + "-v" + (selected.publishedVersion() + 1) + PackManifest.EXTENSION,
                                "写入前会让你确认作者")));
                out.add(admin ? new Button(Items.LAVA_BUCKET, "删除草稿", "delete", selected.id())
                        : Button.disabled("删除草稿", Workshop.NEEDS_ADMIN));
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case PUBLISH -> publishPage(workshop, player, selected, out);
            case CONFIRM_DELETE -> {
                out.add(new Button(Items.PAPER, "删除「" + selected.name() + "」？", "info", "",
                        List.of("草稿里的建筑会永久删除，不能恢复", "正在里面建造的人会回到营地")));
                out.add(new Button(Items.TNT, "确认删除", "delete-confirm", selected.id()));
                out.add(new Button(Items.ARROW, "取消", "back", ""));
            }
            case NEW -> {
                out.add(new Button(Items.CAMPFIRE, "从当前大厅", "create", "current", List.of("复制现在正式大厅的建筑和标记")));
                out.add(new Button(Items.STONE, "空白", "create", "blank", List.of("只有中央一块 5×5 石台")));
                libraryButtons(player, out);
                boolean admin = HardRushPermissions.isWorkshopAdmin(player);
                for (var entry : workshop.importEntries()) {
                    var label = (entry.kind() == ImportFolder.Kind.SAVE ? "存档：" : "建筑文件：") + entry.name();
                    var lore = entry.kind() == ImportFolder.Kind.SAVE
                            ? List.of("复制这个存档主世界的区块，坐标不变", "不清洗；发布后安装时才清洗")
                            : entry.hasManifest() ? List.of("水平居中放在 (0, 64, 0)，底面在 Y 64", "只导入方块和方块实体", "带建筑清单")
                            : List.of("水平居中放在 (0, 64, 0)，底面在 Y 64", "只导入方块和方块实体");
                    out.add(admin ? new Button(entry.kind() == ImportFolder.Kind.SAVE ? Items.GRASS_BLOCK : Items.STRUCTURE_BLOCK,
                            label, "create-import", entry.name(), lore) : Button.disabled(label, Workshop.NEEDS_ADMIN));
                }
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
        }
        return out;
    }

    private static void publishPage(Workshop workshop, ServerPlayer player, Draft draft, List<Button> out) {
        var job = workshop.publishJob(draft.id()).orElse(null);
        if (job == null) {
            out.add(new Button(Items.PAPER, "没有进行中的发布", "info", ""));
            out.add(new Button(Items.ARROW, "返回", "back", ""));
            return;
        }
        out.add(new Button(Items.CLOCK, "发布「" + draft.name() + "」：" + job.progress(), "info", ""));
        switch (job.stage()) {
            case CONFIRM -> {
                for (var p : draft.participants()) {
                    boolean in = !job.excluded.contains(p.id());
                    out.add(new Button(in ? Items.PLAYER_HEAD : Items.SKELETON_SKULL, (in ? "作者：" : "不署名：") + p.name(), "author",
                            p.id().toString(), List.of(in ? "点击从作者里去掉" : "点击加回作者")));
                }
                out.add(packButton(job, draft));
                var look = draft.look();
                var lore = new ArrayList<>(PackShelf.description(look));
                if (lore.isEmpty()) lore.add("没有简介");
                lore.add("放弃发布后可以在草稿页修改");
                out.add(new Button(PackIcons.item(look), "将以这个图标和简介发布", "info", "", lore).glowing(look.glint()));
                if (!job.warnings().isEmpty()) out.add(new Button(Items.GLOWSTONE_DUST,
                        "提醒 " + job.warnings().size() + " 条（不影响发布）", "info", "", wrap(PublishJob.shown(job.warnings()))));
                out.add(new Button(Items.WRITABLE_BOOK, "确认发布", "publish-confirm", draft.id()));
                out.add(new Button(Items.BARRIER, "放弃", "publish-dismiss", draft.id()));
            }
            case FAILED -> {
                out.add(new Button(Items.BARRIER, "没能发布，问题 " + job.errors().size() + " 条", "info", "", wrap(PublishJob.shown(job.errors()))));
                out.add(new Button(Items.ARROW, "知道了", "publish-dismiss", draft.id()));
            }
            case DONE -> {
                var file = job.written();
                out.add(new Button(Items.EMERALD, "已发布为 " + file.getFileName(), "info", "", List.of("在 hardrush/lobby/packs 里")));
                out.add(new Button(Items.BEACON, "现在安装", "install", draft.id(), List.of("换成这个大厅；本轮回到准备阶段时切换")));
                out.add(new Button(Items.ARROW, "完成", "publish-dismiss", draft.id()));
            }
            default -> out.add(new Button(Items.ARROW, "返回", "back", ""));
        }
    }

    /** What the confirmed publish will write; for a draft that continues a pack, also the switch to a new lobby. */
    private static Button packButton(PublishJob job, Draft draft) {
        var file = job.expectedFileName();
        if (!job.continuesPack()) return new Button(Items.NAME_TAG, "将发布为 " + file, "info", "", List.of("首次发布，按草稿名生成包 id"));
        return job.asNew()
                ? new Button(Items.NAME_TAG, "作为新大厅发布：" + file, "publish-as-new", draft.id(),
                        List.of("新的包 id，从 v1 开始", "点击改回沿用 " + draft.packId()))
                : new Button(Items.FILLED_MAP, "沿用：发布为 " + file, "publish-as-new", draft.id(),
                        List.of("接着 " + draft.packId() + " 的版本往下发布", "点击改为作为新大厅发布（新 id，从 v1 开始）"));
    }

    /** The draft's icon, its shimmer and its description: what the pack shows in the menus once published. */
    private static void lookButtons(Draft draft, List<Button> out) {
        var look = draft.look();
        out.add(new Button(PackIcons.item(look), "图标", "info", "", List.of(
                "点一下你背包里的任意物品，把它设为图标",
                "物品留在你背包里；只记物品种类，",
                "药水种类、旗帜图案、头颅皮肤不会保留",
                look.icon() == null ? "现在：默认的收纳袋" : "现在：" + look.icon())).glowing(look.glint()));
        out.add(new Button(Items.EXPERIENCE_BOTTLE, look.glint() ? "图标光效：开" : "图标光效：关", "glint", draft.id(),
                List.of("点击切换", "开启后图标带附魔光泽")).glowing(look.glint()));
        var lore = new ArrayList<>(PackShelf.description(look));
        lore.add("在铁砧界面输入，最多 " + PackLook.MAX_DESCRIPTION + " 字，不耗经验");
        if (look.description() != null) lore.add("潜行点击：删除简介");
        var describe = new Button(Items.OAK_SIGN, look.description() == null ? "简介：未填写" : "简介", "describe", draft.id(), lore);
        out.add(look.description() == null ? describe : describe.onShift("describe-clear"));
    }

    /** The pack library as starting points: each pack with its own icon, older versions after their newest. */
    private static void libraryButtons(ServerPlayer player, List<Button> out) {
        var library = LobbyAdmin.library(player.level().getServer());
        if (library.packs().isEmpty() && library.loading()) {
            out.add(new Button(Items.CLOCK, "包库读取中…", "info", ""));
            return;
        }
        for (var entry : PackShelf.order(library.packs())) {
            var pack = entry.pack();
            if (!pack.installable()) {
                out.add(Button.disabled(PackShelf.label(entry), pack.problems().isEmpty() ? "读不了这个大厅包" : pack.problems().getFirst()));
                continue;
            }
            var m = pack.manifest().orElseThrow();
            var lore = new ArrayList<>(PackShelf.description(m.look()));
            lore.add("作者：" + PackShelf.authors(m.authors()));
            lore.add("文件：" + pack.fileName());
            lore.add("复制这个大厅包的建筑和标记");
            out.add(PackShelf.button(entry, "create-pack", lore));
        }
    }

    private static List<String> wrap(List<String> lines) {
        var out = new ArrayList<String>();
        for (var line : lines) for (int i = 0; i < line.length(); i += 28) out.add((i == 0 ? "· " : "  ") + line.substring(i, Math.min(line.length(), i + 28)));
        return out;
    }

    private static List<String> summary(Workshop workshop, Draft draft) {
        var lines = new ArrayList<String>();
        lines.add("来源：" + draft.source());
        lines.add(draft.state() == Draft.State.READY ? "状态：可以进入"
                : "状态：导入中 · " + workshop.importProgress(draft.id()).orElse("…"));
        lines.add("在线建设者：" + workshop.builders(draft.id()).size() + " 人");
        lines.add(draft.packId() == null ? "尚未发布 · 首次发布时生成包 id"
                : "包 id：" + draft.packId() + " · 已发布到 v" + draft.publishedVersion());
        return lines;
    }

    /** Why the button is greyed; null when the player may enter now. */
    private static String enterRefusal(Workshop workshop, ServerPlayer player, Draft draft) {
        if (draft.state() != Draft.State.READY) return "草稿还在导入，稍等片刻";
        if (workshop.buildingIn(player).isPresent()) return "你已经在工坊里了，先离开当前草稿";
        return dev.hardrush.round.RoundRuntime.enteringWorkshopRefusal(player).orElse(null);
    }

    private static void describe(Workshop workshop, ServerPlayer player, String id) {
        var draft = workshop.draft(id).orElse(null);
        if (draft == null) return;
        var current = draft.look().description();
        AnvilPrompt.open(player, Component.literal("大厅包简介"), current == null ? "" : current, "点击确认简介", new AnvilPrompt.Spec() {
            @Override public boolean valid(ServerPlayer owner) {
                return Workshop.get(owner.level().getServer()).orElse(null) == workshop && HardRushPermissions.isWorkshopBuilder(owner)
                        && workshop.draft(id).isPresent();
            }
            @Override public void submit(ServerPlayer owner, String text) {
                workshop.describe(owner, id, text).ifPresent(reason -> Notices.refuse(owner, reason));
                openDraft(workshop, owner, id);
            }
        });
    }

    private static void rename(Workshop workshop, ServerPlayer player, String id) {
        var draft = workshop.draft(id).orElse(null);
        if (draft == null) return;
        AnvilPrompt.open(player, Component.literal("重命名草稿"), draft.name(), "点击确认改名", new AnvilPrompt.Spec() {
            @Override public boolean valid(ServerPlayer owner) {
                return Workshop.get(owner.level().getServer()).orElse(null) == workshop && HardRushPermissions.isWorkshopBuilder(owner)
                        && workshop.draft(id).isPresent();
            }
            @Override public void submit(ServerPlayer owner, String text) {
                workshop.rename(owner, id, text).ifPresent(reason -> Notices.refuse(owner, reason));
                openDraft(workshop, owner, id);
            }
        });
    }

    private static void act(Workshop workshop, ServerPlayer player, View view, Button button) {
        switch (button.action()) {
            case "draft" -> { view.selected = button.value(); view.page = Page.DRAFT; }
            case "new" -> view.page = Page.NEW;
            case "back" -> view.page = view.page == Page.CONFIRM_DELETE || view.page == Page.PUBLISH ? Page.DRAFT : Page.LIST;
            case "admin" -> { if (HardRushPermissions.isWorkshopAdmin(player)) LobbyAdminMenu.open(workshop, player); }
            case "roster" -> {
                if (HardRushPermissions.isWorkshopAdmin(player))
                    RosterMenu.open(workshop, player, button.value().equals("admin") ? WorkshopRoster.Role.ADMIN : WorkshopRoster.Role.BUILDER);
            }
            case "leave" -> { player.closeContainer(); workshop.leave(player, null); }
            case "enter" -> {
                var refusal = workshop.enter(player, button.value());
                if (refusal.isPresent()) Notices.refuse(player, refusal.get());
                else player.closeContainer();
            }
            case "rename" -> rename(workshop, player, button.value());
            case "describe" -> describe(workshop, player, button.value());
            case "describe-clear" -> workshop.describe(player, button.value(), "").ifPresent(reason -> Notices.refuse(player, reason));
            case "glint" -> workshop.toggleGlint(player, button.value()).ifPresent(reason -> Notices.refuse(player, reason));
            case "delete" -> view.page = Page.CONFIRM_DELETE;
            case "delete-confirm" -> {
                workshop.delete(player, button.value()).ifPresent(reason -> Notices.refuse(player, reason));
                view.page = Page.LIST;
            }
            case "publish" -> {
                var refusal = workshop.publish(player, button.value());
                if (refusal.isPresent()) Notices.refuse(player, refusal.get()); else view.page = Page.PUBLISH;
            }
            case "publish-page" -> view.page = Page.PUBLISH;
            case "author" -> workshop.toggleAuthor(player, view.selected, UUID.fromString(button.value()));
            case "publish-as-new" -> workshop.togglePublishAsNew(player, button.value());
            case "publish-confirm" -> workshop.confirmPublish(player, button.value()).ifPresent(reason -> Notices.refuse(player, reason));
            case "publish-dismiss" -> { workshop.dismissPublish(button.value()); view.page = Page.DRAFT; }
            case "install" -> {
                var job = workshop.publishJob(button.value()).orElse(null);
                if (job == null || job.written() == null || !HardRushPermissions.isWorkshopAdmin(player)) return;
                var result = LobbyAdmin.install(player.level().getServer(), job.written(), player);
                if (result.accepted()) Notices.hint(player, result.message()); else Notices.refuse(player, result.message());
            }
            case "create", "create-pack", "create-import" -> {
                var seed = switch (button.action()) {
                    case "create-pack" -> new Workshop.Seed.Pack(button.value());
                    case "create-import" -> new Workshop.Seed.Import(button.value());
                    default -> button.value().equals("blank") ? new Workshop.Seed.Blank() : new Workshop.Seed.CurrentLobby();
                };
                workshop.create(player, seed).ifPresent(reason -> Notices.refuse(player, reason));
                view.page = Page.LIST;
            }
            default -> { }
        }
    }
}
