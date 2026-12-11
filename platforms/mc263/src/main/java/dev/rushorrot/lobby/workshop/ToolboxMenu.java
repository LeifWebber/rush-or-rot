package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Problem;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.core.lobby.workshop.DraftDayCycle;
import dev.rushorrot.core.lobby.workshop.FunctionGuide.Group;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.ButtonMenu.Button;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyEnvironment;
import dev.rushorrot.core.lobby.plan.PackEnvironment;
import dev.rushorrot.world.DraftLevel;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

/**
 * The toolbox chest (design 4.4 item 1, 11.4, 19.1, 19.2). Its main page goes row by row: marker items by area of the
 * lobby and the wand; the build range; the draft's time and weather (issue 145), clearing mobs, pasting a building
 * file and the lobby info dialog; walking preview. The manual, the light check's list, the publish book and leaving sit in the bottom row,
 * reachable from every page, so a builder who threw the manual or a book away opens or takes it again here.
 */
final class ToolboxMenu {
    /** The toolbox's marker pages are the lobby's areas ({@link Group}); each shows its marker at a glance. */
    static net.minecraft.world.item.Item icon(Group group) {
        return switch (group) {
            case ENTRY -> Items.WOOL.green();
            case COURTYARD -> Items.ROTTEN_FLESH;
            case ALTAR -> Items.CRYING_OBSIDIAN;
            case NOTICES -> Items.LECTERN;
            case HONOURS -> Items.DRAGON_EGG;
            case CREDITS -> Items.NAME_TAG;
        };
    }

    private enum Page { MAIN, GROUP, CHECKLIST, ENVIRONMENT, PASTE, PASTE_CONFIRM }

    /** Weather buttons: vanilla items that read as the weather. */
    private static net.minecraft.world.item.Item icon(PackEnvironment.Weather weather) {
        return switch (weather) { case CLEAR -> Items.SUNFLOWER; case RAIN -> Items.WATER_BUCKET; case THUNDER -> Items.TRIDENT; };
    }

    private static final class View {
        Page page = Page.MAIN;
        Group group;
        String file;
    }

    private ToolboxMenu() {}

    static void open(Workshop workshop, ServerPlayer player) { open(workshop, player, Page.MAIN); }

    /** Opens on the checklist page: what the hotbar checklist shows, the same as the bottom row's button. */
    static void openChecklist(Workshop workshop, ServerPlayer player) { open(workshop, player, Page.CHECKLIST); }

    private static void open(Workshop workshop, ServerPlayer player, Page page) {
        var view = new View();
        view.page = page;
        ButtonMenu.open(player, Component.literal("工坊工具箱"), workshop.throttle, new ButtonMenu.Spec() {
            @Override public boolean valid(ServerPlayer owner) {
                return Workshop.get(owner.level().getServer()).orElse(null) == workshop && PlayerProfiles.building(owner);
            }
            @Override public List<Button> buttons(ServerPlayer owner) { return ToolboxMenu.buttons(workshop, owner, view); }
            @Override public List<Button> footer(ServerPlayer owner) { return ToolboxMenu.footer(workshop, owner); }
            @Override public void act(ServerPlayer owner, Button button) { ToolboxMenu.act(workshop, owner, view, button); }
        });
    }

    private static List<Button> buttons(Workshop workshop, ServerPlayer player, View view) {
        var draft = workshop.buildingIn(player).orElse(null);
        if (draft == null) return List.of();
        var out = new ArrayList<Button>();
        switch (view.page) {
            case MAIN -> {
                var building = new ArrayList<Button>();
                for (var g : Group.values()) building.add(new Button(icon(g), "标记：" + g.label, "group", g.name(), List.of(g.summary, "点击查看并领取标记物品")));
                building.add(new Button(Items.STICK, "领取绑定杖", "wand", "", List.of("放回快捷栏第 6 格")));
                var range = new ArrayList<Button>();
                range.add(new Button(Items.RECOVERY_COMPASS, "把范围中心设到我这里", "center", "",
                        List.of("现在：中心 " + draft.borderCenterX() + " " + draft.borderCenterZ() + "，直径 " + draft.borderDiameter())));
                range.add(new Button(Items.REDSTONE, "缩小范围（直径 −16）", "resize", "-16", List.of("范围外的东西不会被发布")));
                range.add(new Button(Items.EMERALD, "放大范围（直径 +16）", "resize", "16",
                        List.of("最大 " + dev.rushorrot.RushOrRotProperties.lobbyMaxSize())));
                range.add(new Button(Items.DEEPSLATE, "底部高度设为脚下这层（Y " + Workshop.bottomUnderfoot(player) + "）", "bottom", "set",
                        List.of(draft.bottomY() == null ? "现在：未设置，所有高度都会发布" : "现在：低于 Y " + draft.bottomY() + " 的方块不发布",
                                "导入的存档常带着整片地下，用它排除")));
                if (draft.bottomY() != null) range.add(new Button(Items.BEDROCK, "取消底部高度", "bottom", "clear"));
                var scene = List.of(
                        new Button(Items.CLOCK, "环境：时间与天气", "environment", "", List.of("本草稿的时间、昼夜流转和天气", "只影响这份草稿")),
                        new Button(Items.IRON_SWORD, "清除生物", "clear-mobs", "", List.of("移除范围内已加载的生物、掉落物等", "生物也会移除，哪怕它能进大厅包", "装饰实体保留：盔甲架、展示框、坐垫、船等", "拴绳结也保留，拴着的船不会松开")),
                        new Button(Items.STRUCTURE_BLOCK, "贴入建筑文件", "paste-list", "", List.of("把 rush_or_rot/workshop/import 里的建筑文件贴到这里")),
                        new Button(Items.NAME_TAG, "大厅信息", "lobby-info", "", List.of("大厅名、图标、署名和简介", "发布后大厅包就这样介绍自己")));
                boolean walking = player.gameMode.getGameModeForPlayer() == GameType.ADVENTURE;
                var preview = new Button(walking ? Items.LEATHER_BOOTS : Items.FEATHER, walking ? "步行预览：开（点击回到创造）" : "步行预览：关（点击开始）",
                        "preview", "", List.of("冒险模式、不能飞，检查走位、跳跃和门", "设施不会响应；装进正式大厅后再试玩"));
                out.addAll(ButtonMenu.rows(List.of(building, range, scene, List.of(preview))));
            }
            case GROUP -> {
                out.addAll(Toolkit.markerButtons(view.group));
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case CHECKLIST -> {
                var result = workshop.checks().result(draft.id()).orElse(null);
                if (result == null) out.add(new Button(Items.CLOCK, "正在检查…", "info", ""));
                else if (result.problems().isEmpty()) out.add(new Button(Items.EMERALD, "附近没有发现问题", "info", "", List.of("工坊管理员：" + Checklist.PUBLISH_HINT)));
                else for (int i = 0; i < result.problems().size(); i++) out.add(problem(result.problems().get(i), i));
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case ENVIRONMENT -> {
                if (player.level() instanceof DraftLevel level) {
                    int time = LobbyEnvironment.timeOfDay(level);
                    boolean running = LobbyEnvironment.dayCycleRunning(level);
                    var next = DraftDayCycle.next(time);
                    out.add(new Button(Items.CLOCK, "时间：" + DraftDayCycle.current(time).label + "（" + DraftDayCycle.clockFace(time) + "）",
                            "time", next.name(), List.of("昼夜流转：" + (running ? "开" : "关"), "点击：切到" + next.label,
                                    "潜行点击：" + (running ? "暂停" : "恢复") + "昼夜流转")).onShift("day-cycle"));
                    var weather = LobbyEnvironment.weather(level);
                    for (var w : PackEnvironment.Weather.values())
                        out.add(new Button(icon(w), w.label, "weather", w.name(),
                                List.of(w == weather ? "当前天气" : "点击换成" + w.label)).glowing(w == weather));
                }
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case PASTE -> {
                var files = workshop.importEntries().stream().filter(e -> e.kind() == ImportFolder.Kind.STRUCTURE).toList();
                if (files.isEmpty()) out.add(new Button(Items.PAPER, "import 目录里没有建筑文件", "info", "",
                        List.of("把 .nbt、.schem、.litematic 放进", "世界目录/rush_or_rot/workshop/import/")));
                for (var e : files) out.add(new Button(Items.PAPER, e.name(), "paste-pick", e.name(),
                        e.hasManifest() ? List.of("贴到我这里：水平居中，底面在脚下", "带建筑清单") : List.of("贴到我这里：水平居中，底面在脚下")));
                out.add(new Button(Items.ARROW, "返回", "back", ""));
            }
            case PASTE_CONFIRM -> {
                out.add(new Button(Items.PAPER, "贴入「" + view.file + "」？", "info", "",
                        List.of("以你为水平中心、底面在 Y " + player.getBlockY(), "空气不会覆盖已有方块", "没有撤销")));
                var busy = workshop.pasteProgress(draft.id());
                out.add(busy.isPresent() ? ButtonMenu.Button.disabled("确认贴入", "正在贴入：" + busy.get())
                        : new Button(Items.STRUCTURE_BLOCK, "确认贴入", "paste", view.file));
                out.add(new Button(Items.ARROW, "取消", "back", ""));
            }
        }
        return out;
    }

    /** The bottom row, the same on every page. */
    private static List<Button> footer(Workshop workshop, ServerPlayer player) {
        var draft = workshop.buildingIn(player).orElse(null);
        if (draft == null) return List.of();
        var result = workshop.checks().result(draft.id()).orElse(null);
        // The publish book's icon is what it is in the hotbar: it looks like a book and quill only for an administrator who can publish.
        var book = workshop.checks().book(workshop, draft.id(), player, HotbarBooks.Book.PUBLISH);
        return List.of(
                new Button(Items.KNOWLEDGE_BOOK, "工坊手册", "manual", "", List.of("建营地的几个窍门")),
                new Button(Items.WRITTEN_BOOK,
                        result == null ? "验收清单（检查中…）" : result.errors() > 0 ? "验收清单：还缺 " + result.errors() + " 项" : "验收清单：可以发布",
                        "checklist", "", List.of("点击查看每个问题，点问题传送过去", Checklist.NEARBY, "正式发布时会检查整个范围")),
                new Button(book.getItem(), book.getHoverName().getString(), "publish-book", "",
                        List.of("放回快捷栏第 8 格", Toolkit.heldHint(player, book).orElse(""))),
                new Button(Items.OAK_DOOR, "离开工坊", "leave", "", List.of("回到营地")));
    }

    private static Button problem(Problem p, int index) {
        var lore = new ArrayList<String>();
        var text = p.message();
        for (int i = 0; i < text.length(); i += 24) lore.add(text.substring(i, Math.min(text.length(), i + 24)));
        if (p.where() != null) {
            lore.add("位置：" + p.where().x() + " " + p.where().y() + " " + p.where().z());
            lore.add("点击传送过去");
        }
        var icon = p.function() != null ? MarkerStands.icon(p.function()) : Items.BARRIER;
        var label = (p.severity() == Severity.ERROR ? "问题" : "提醒") + (p.function() == null ? "" : "【" + p.function().displayName() + "】");
        return new Button(icon, label, p.where() == null ? "info" : "goto", p.where() == null ? "" : p.where().x() + " " + p.where().y() + " " + p.where().z() + " " + index, lore);
    }

    private static void act(Workshop workshop, ServerPlayer player, View view, Button button) {
        switch (button.action()) {
            case "group" -> { view.group = Group.valueOf(button.value()); view.page = Page.GROUP; }
            case "manual" -> { player.closeContainer(); WorkshopManual.open(player); }
            case "checklist" -> view.page = Page.CHECKLIST;
            case "environment" -> view.page = Page.ENVIRONMENT;
            case "time" -> {
                if (!(player.level() instanceof DraftLevel level)) return;
                var marker = DraftDayCycle.Marker.valueOf(button.value());
                LobbyEnvironment.setTime(level, marker);
                Notices.hint(player, "本草稿的时间已切到" + marker.label);
            }
            case "day-cycle" -> {
                if (!(player.level() instanceof DraftLevel level)) return;
                boolean running = !LobbyEnvironment.dayCycleRunning(level);
                LobbyEnvironment.setDayCycle(level, running);
                Notices.hint(player, running ? "本草稿的昼夜开始流转" : "本草稿的昼夜已暂停");
            }
            case "weather" -> {
                if (!(player.level() instanceof DraftLevel level)) return;
                var weather = PackEnvironment.Weather.valueOf(button.value());
                LobbyEnvironment.setWeather(level, weather);
                Notices.hint(player, "本草稿的天气已换成" + weather.label);
            }
            case "back" -> view.page = view.page == Page.PASTE_CONFIRM ? Page.PASTE : Page.MAIN;
            case "marker" -> Toolkit.markerItem(button.value()).ifPresent(item -> {
                if (!player.getInventory().add(item)) Notices.refuse(player, "背包满了");
                else player.inventoryMenu.sendAllDataToRemote();
            });
            case "goto" -> {
                var parts = button.value().split(" ");
                player.closeContainer();
                player.teleportTo((ServerLevel) player.level(), Integer.parseInt(parts[0]) + .5, Integer.parseInt(parts[1]) + 2, Integer.parseInt(parts[2]) + .5,
                        Set.of(), player.getYRot(), 60, true);
            }
            case "preview" -> togglePreview(player);
            case "center" -> report(player, workshop.setCenter(player), "范围中心已设到 " + player.getBlockX() + " " + player.getBlockZ());
            case "resize" -> report(player, workshop.resize(player, Integer.parseInt(button.value())), "范围已调整");
            case "bottom" -> {
                int y = Workshop.bottomUnderfoot(player);
                boolean set = button.value().equals("set");
                report(player, workshop.setBottom(player, set ? y : null), set ? "低于 Y " + y + " 的方块不会发布" : "已取消底部高度");
            }
            case "clear-mobs" -> workshop.clearMobs(player, n -> Notices.hint(player, "已清除 " + n + " 个实体"))
                    .ifPresent(refusal -> Notices.refuse(player, refusal));
            case "paste-list" -> view.page = Page.PASTE;
            case "paste-pick" -> { view.file = button.value(); view.page = Page.PASTE_CONFIRM; }
            case "paste" -> {
                var refusal = workshop.paste(player, button.value());
                if (refusal.isPresent()) Notices.refuse(player, refusal.get());
                else { Notices.hint(player, "开始贴入 " + Notices.key(button.value())); player.closeContainer(); }
            }
            case "wand" -> {
                Toolkit.giveBack(player, Toolkit.wand(), Toolkit.WAND_SLOT);
                Notices.hint(player, "绑定杖在快捷栏第 6 格");
            }
            case "lobby-info" -> workshop.buildingIn(player).ifPresent(draft -> LobbyInfoDialog.open(workshop, player, draft.id(), false));
            case "publish-book" -> {
                var draft = workshop.buildingIn(player).orElse(null);
                if (draft == null) return;
                Toolkit.giveBack(player, workshop.checks().book(workshop, draft.id(), player, HotbarBooks.Book.PUBLISH), Toolkit.PUBLISH_SLOT);
                player.closeContainer();
                Notices.hint(player, "发布书在快捷栏第 8 格 · 拿在手里右键打开");
            }
            case "leave" -> { player.closeContainer(); workshop.leave(player, null); }
            default -> { }
        }
    }

    private static void report(ServerPlayer player, java.util.Optional<String> refusal, String done) {
        if (refusal.isPresent()) Notices.refuse(player, refusal.get()); else Notices.hint(player, done);
    }

    /** Design 11.4: adventure without flight to walk the build; again for creative. */
    static void togglePreview(ServerPlayer player) {
        if (player.gameMode.getGameModeForPlayer() == GameType.ADVENTURE) {
            player.setGameMode(GameType.CREATIVE);
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            Notices.hint(player, "步行预览结束 · 回到创造模式");
        } else {
            player.setGameMode(GameType.ADVENTURE);
            player.getAbilities().flying = false;
            player.getAbilities().mayfly = false;
            player.onUpdateAbilities();
            Notices.hint(player, "步行预览 · 冒险模式，不能飞 · 工具箱里再点一次回到创造");
        }
    }
}
