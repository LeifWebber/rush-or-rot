package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.workshop.WorkshopRoster;
import dev.hardrush.lobby.AnvilPrompt;
import dev.hardrush.lobby.ButtonMenu;
import dev.hardrush.lobby.ButtonMenu.Button;
import dev.hardrush.lobby.pack.BundledPacks;
import dev.hardrush.lobby.pack.LobbyAdmin;
import dev.hardrush.lobby.pack.PackIcons;
import dev.hardrush.notice.Notices;
import dev.hardrush.permission.HardRushPermissions;
import dev.hardrush.world.LobbyWorld;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

/**
 * The workshop chest (design 12), opened by the camp's {@link WorkshopTable} or {@code /hardrush lobby}: the draft
 * list, a draft's page (enter, rename, the pack's icon and its shimmer, delete, how to publish, the last publish and
 * whether the next one continues the draft's pack or starts a new lobby), the new-draft page and, for a pack a new draft may continue, the choice
 * between revising it and building a new lobby on it. Publishing itself is signing the publish book inside the draft
 * ({@link Workshop#signPublishBook}), whose pages also hold the pack's credits and description. Renaming happens in an
 * {@link AnvilPrompt}, which comes back to the draft's page; on the draft's page, clicking an item in one's own
 * inventory makes it the icon.
 * Buttons a player may not use are greyed out with the reason in their lore.
 * The pack library, install and roll-back live in {@link LobbyAdminMenu}; the builder and administrator lists in
 * {@link RosterMenu}. Builders open it; what only workshop administrators may do is checked again on every click.
 */
final class WorkshopMenu {
    private enum Page { LIST, DRAFT, CONFIRM_DELETE, NEW, LINEAGE }

    /** Per opened menu: which page it shows. */
    private static final class View {
        Page page = Page.LIST;
        String selected;
        /** On {@link Page#LINEAGE}: the pack a new draft is made from, {@link #CURRENT} or a library file name. */
        String lineage;
    }
    private static final String CURRENT = "current";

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
        if (selected == null && view.page != Page.LIST && view.page != Page.NEW && view.page != Page.LINEAGE) view.page = Page.LIST;
        if (view.page == Page.LINEAGE && view.lineage == null) view.page = Page.NEW;
        // A page only administrators reach falls back when the role is gone.
        if (view.page == Page.CONFIRM_DELETE && !HardRushPermissions.isWorkshopAdmin(player)) view.page = Page.DRAFT;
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
                boolean admin = HardRushPermissions.isWorkshopAdmin(player);
                publishButtons(workshop, player, selected, refusal, admin, out);
                out.add(admin ? new Button(Items.LAVA_BUCKET, "删除草稿", "delete", selected.id())
                        : Button.disabled("删除草稿", Workshop.NEEDS_ADMIN));
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case CONFIRM_DELETE -> {
                out.add(new Button(Items.PAPER, "删除「" + selected.name() + "」？", "info", "",
                        List.of("草稿里的建筑会永久删除，不能恢复", "正在里面建造的人会回到营地")));
                out.add(new Button(Items.TNT, "确认删除", "delete-confirm", selected.id()));
                out.add(new Button(Items.ARROW, "取消", "back", ""));
            }
            case LINEAGE -> {
                var from = CURRENT.equals(view.lineage) ? "当前大厅" : "包库：" + view.lineage;
                out.add(new Button(Items.PAPER, "从" + from + "新建", "info", "", List.of("先选这份草稿发布成什么，草稿页还能改")));
                out.add(new Button(Items.WRITABLE_BOOK, "改版：发布成它的下一版", "create-lineage", "revise", List.of("沿用它的包 id，署名先带上原作者")));
                out.add(new Button(Items.MAP, "以它为蓝本做新大厅", "create-lineage", "new", List.of("新的包 id，从 v1 开始")));
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case NEW -> {
                out.add(new Button(Items.CAMPFIRE, "从当前大厅", "create", CURRENT, List.of("复制现在正式大厅的建筑和标记")));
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

    /**
     * The draft page's publishing part: how to publish (sign the book inside the draft), the last publish, and for
     * administrators of a draft with a pack, whether the next publish continues it or starts a new lobby.
     */
    private static void publishButtons(Workshop workshop, ServerPlayer player, Draft draft, String enterRefusal, boolean admin, List<Button> out) {
        if (!admin) out.add(Button.disabled("发布", Workshop.NEEDS_ADMIN));
        else {
            var label = "发布：进草稿在书上签名";
            var lore = new ArrayList<>(List.of("验收清单没有问题时，快捷栏第 8 格的发布书变成书与笔", "翻开可改署名和简介，签名即发布", "签名时填的书名就是大厅名"));
            var description = PackShelf.summary(draft.look());
            lore.add(description.isEmpty() ? "现在的简介：还没写" : "现在的简介：" + description.getFirst());
            out.add(enterRefusal == null ? new Button(Items.WRITABLE_BOOK, label, "enter", draft.id(), lore)
                    : Button.disabled(label, enterRefusal));
        }
        var job = workshop.publishJob(draft.id()).orElse(null);
        if (job != null) switch (job.stage()) {
            case DONE -> {
                out.add(new Button(Items.EMERALD, "上次发布：" + job.written().getFileName(), "info", "", List.of("在 hardrush/lobby/packs 里")));
                if (admin) out.add(new Button(Items.BEACON, "现在安装", "install", draft.id(), List.of("换成这个大厅；本轮回到准备阶段时切换")));
            }
            case FAILED -> out.add(new Button(Items.BARRIER, "上次发布失败", "info", "", wrap(PublishJob.shown(job.errors()))));
            default -> out.add(new Button(Items.CLOCK, "发布中：" + job.progress(), "info", ""));
        }
        if (admin && draft.packId() != null) {
            out.add(draft.newLobby()
                    ? new Button(Items.NAME_TAG, "作为新大厅：下次发布换新 id，从 v1 开始", "new-lobby-off", draft.id(),
                            List.of("点击改回沿用 " + draft.packId()))
                    : new Button(Items.FILLED_MAP, "沿用：下次发布为 " + workshop.nextPublishFile(draft.id()).orElse(draft.packId()), "new-lobby-on", draft.id(),
                            List.of("点击改为作为新大厅发布（新 id，从 v1 开始）")));
        }
    }

    /** The draft's icon and its shimmer: how the pack shows in the menus once published. Its description is written in the publish book. */
    private static void lookButtons(Draft draft, List<Button> out) {
        var look = draft.look();
        out.add(new Button(PackIcons.item(look), "图标", "info", "", List.of(
                "点一下你背包里的任意物品，把它设为图标",
                "物品留在你背包里；只记物品种类，",
                "药水种类、旗帜图案、头颅皮肤不会保留",
                look.icon() == null ? "现在：默认的收纳袋" : "现在：" + look.icon())).glowing(look.glint()));
        out.add(new Button(Items.EXPERIENCE_BOTTLE, look.glint() ? "图标光效：开" : "图标光效：关", "glint", draft.id(),
                List.of("点击切换", "开启后图标带附魔光泽")).glowing(look.glint()));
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
            var lore = new ArrayList<>(PackShelf.summary(m.look()));
            lore.add("作者：" + PackShelf.authors(m.credits()));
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

    private static void create(Workshop workshop, ServerPlayer player, View view, Workshop.Seed seed) {
        workshop.create(player, seed).ifPresent(reason -> Notices.refuse(player, reason));
        view.lineage = null;
        view.page = Page.LIST;
    }

    /**
     * Whether a draft from {@code source} ({@link #CURRENT} or a library file) may continue its pack: any pack but
     * those the mod ships (issue 147). A library file is judged by its name, {@code <id>-v<version>.hrlobby}.
     */
    private static boolean continuable(ServerPlayer player, String source) {
        if (CURRENT.equals(source))
            return LobbyWorld.open(player.level().getServer()).installation().map(i -> !BundledPacks.ships(i.pack().id())).orElse(false);
        int version = source.lastIndexOf("-v");
        return version <= 0 || !BundledPacks.ships(source.substring(0, version));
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
            case "back" -> view.page = switch (view.page) {
                case CONFIRM_DELETE -> Page.DRAFT;
                case LINEAGE -> Page.NEW;
                default -> Page.LIST;
            };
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
            case "glint" -> workshop.toggleGlint(player, button.value()).ifPresent(reason -> Notices.refuse(player, reason));
            case "delete" -> view.page = Page.CONFIRM_DELETE;
            case "delete-confirm" -> {
                workshop.delete(player, button.value()).ifPresent(reason -> Notices.refuse(player, reason));
                view.page = Page.LIST;
            }
            case "new-lobby-on", "new-lobby-off" ->
                    workshop.setNewLobby(player, button.value(), button.action().equals("new-lobby-on")).ifPresent(reason -> Notices.refuse(player, reason));
            case "install" -> {
                var job = workshop.publishJob(button.value()).orElse(null);
                if (job == null || job.written() == null || !HardRushPermissions.isWorkshopAdmin(player)) return;
                var result = LobbyAdmin.install(player.level().getServer(), job.written(), player);
                if (result.accepted()) Notices.hint(player, result.message()); else Notices.refuse(player, result.message());
            }
            case "create", "create-pack", "create-import" -> {
                // A pack the draft may continue asks first whether it is a revision or a new lobby built on it.
                var lineage = switch (button.action()) {
                    case "create-pack" -> button.value();
                    case "create" -> CURRENT.equals(button.value()) ? CURRENT : null;
                    default -> null;
                };
                if (lineage != null && continuable(player, lineage)) {
                    view.lineage = lineage;
                    view.page = Page.LINEAGE;
                    return;
                }
                var seed = switch (button.action()) {
                    case "create-pack" -> new Workshop.Seed.Pack(button.value(), true);
                    case "create-import" -> new Workshop.Seed.Import(button.value());
                    default -> button.value().equals("blank") ? new Workshop.Seed.Blank() : new Workshop.Seed.CurrentLobby(true);
                };
                create(workshop, player, view, seed);
            }
            case "create-lineage" -> {
                if (view.lineage == null) { view.page = Page.NEW; return; }
                boolean newLobby = button.value().equals("new");
                create(workshop, player, view, CURRENT.equals(view.lineage) ? new Workshop.Seed.CurrentLobby(newLobby)
                        : new Workshop.Seed.Pack(view.lineage, newLobby));
            }
            default -> { }
        }
    }
}
