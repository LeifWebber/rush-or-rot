package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.workshop.FunctionGuide;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.ButtonMenu.Button;
import dev.rushorrot.lobby.pack.EntityBindings;
import dev.rushorrot.lobby.pack.MarkerScan;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

/** The chests the binding wand and box zone markers open (design 4.4 items 3 and 4). */
final class WandMenus {
    private WandMenus() {}

    private abstract static class Spec implements ButtonMenu.Spec {
        final Workshop workshop;
        Spec(Workshop workshop) { this.workshop = workshop; }
        @Override public boolean valid(ServerPlayer owner) {
            return Workshop.get(owner.level().getServer()).orElse(null) == workshop && PlayerProfiles.building(owner) && stillThere(owner);
        }
        abstract boolean stillThere(ServerPlayer owner);
    }

    // ---- Wand on a block -----------------------------------------------------------------------------------------

    static void block(ServerPlayer player, BlockPos pos) {
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        if (workshop == null) return;
        var level = (net.minecraft.server.level.ServerLevel) player.level();
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return;
        var target = pos.immutable();
        var title = "绑定 " + Toolkit.shortId(MarkerScan.blockId(state)) + "（" + target.getX() + " " + target.getY() + " " + target.getZ() + "）";
        var view = new int[] {0, -1}; // page: 0 functions, 1 sizes, 2 click functions; chosen size
        ButtonMenu.open(player, Component.literal(title), workshop.throttle, new Spec(workshop) {
            @Override boolean stillThere(ServerPlayer owner) {
                return owner.level() == level && level.getBlockState(target) == state && Toolkit.reachable(owner, net.minecraft.world.phys.Vec3.atCenterOf(target));
            }
            @Override public List<Button> buttons(ServerPlayer owner) {
                var out = new ArrayList<Button>();
                switch (view[0]) {
                    case 0 -> {
                        // A bound block (either half of a bound bed) offers its unbinding, as a bound entity does.
                        var bound = Toolkit.blockMarkers(level, target);
                        if (!bound.isEmpty()) {
                            for (var stand : bound) if (MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok)
                                out.add(new Button(Items.BARRIER, "移除绑定 " + MarkerStands.name(ok.spec()) + MarkerTags.bindingName(ok.spec().binding()),
                                        "unbind", stand.getUUID().toString(), List.of("移走绑定这个方块的标记")));
                            return out;
                        }
                        for (var offer : Toolkit.blockOffers(level, target))
                            out.add(new Button(MarkerStands.icon(offer.spec()), offer.label(), "bind", offer.key(),
                                    withPurpose(offer.spec().function(), offer.form().lore())));
                        if (dev.rushorrot.protection.LobbyInteractive.bed(state))
                            for (var f : LobbyFunction.values()) if (f.bindings().contains(Binding.SEAT))
                                out.add(new Button(Items.BED.red(), "批量：附近 " + Toolkit.BATCH_RADIUS + " 格内没绑定的床都绑定为【" + f.displayName() + "】席位",
                                        "batch", f.id(), List.of("睡眠类席位，一张床一个", "已经绑定了功能的床不动")));
                        out.add(new Button(Items.LEAD, "在这里创建点击范围", "sizes", "", List.of("在方块上方放一个看不见的点击范围", "再给它选一个点击功能")));
                    }
                    case 1 -> {
                        for (int i = 0; i < Toolkit.INTERACTION_SIZES.length; i++) {
                            var s = Toolkit.INTERACTION_SIZES[i];
                            out.add(new Button(Items.SCAFFOLDING, "宽 " + s[0] + " × 高 " + s[1], "size", Integer.toString(i)));
                        }
                        out.add(new Button(Items.ARROW, "返回", "back", ""));
                    }
                    default -> {
                        for (var f : LobbyFunction.values()) if (f.bindings().contains(Binding.CLICK))
                            out.add(new Button(MarkerStands.icon(f), "点击范围绑定为【" + f.displayName() + "】", "click", f.id(), List.of(FunctionGuide.purpose(f))));
                        out.add(new Button(Items.ARROW, "返回", "back", ""));
                    }
                }
                return out;
            }
            @Override public void act(ServerPlayer owner, Button button) {
                switch (button.action()) {
                    case "bind" -> {
                        var offer = Toolkit.blockOffers(level, target).stream().filter(o -> o.key().equals(button.value())).findFirst().orElse(null);
                        if (offer == null) return;
                        offer.form().place().at(owner, target, offer.spec());
                        Notices.hint(owner, "已绑定为 " + Notices.key(offer.bound()));
                        owner.closeContainer();
                    }
                    case "unbind" -> {
                        for (var stand : Toolkit.blockMarkers(level, target))
                            if (stand.getUUID().toString().equals(button.value())) stand.discard();
                        Notices.hint(owner, "已移除绑定");
                        owner.closeContainer();
                    }
                    case "batch" -> {
                        var f = LobbyFunction.byId(button.value()).filter(fn -> fn.bindings().contains(Binding.SEAT)).orElse(null);
                        if (f == null) return;
                        int n = Toolkit.bindBeds(owner, target, f);
                        Notices.hint(owner, "已把附近 " + Notices.key(n) + " 张床绑定为 " + Notices.key("【" + f.displayName() + "】") + "席位");
                        owner.closeContainer();
                    }
                    case "sizes" -> view[0] = 1;
                    case "size" -> { view[1] = Integer.parseInt(button.value()); view[0] = 2; }
                    case "back" -> view[0] = view[0] == 2 ? 1 : 0;
                    case "click" -> {
                        var f = LobbyFunction.byId(button.value()).orElse(null);
                        if (f == null || view[1] < 0) return;
                        var s = Toolkit.INTERACTION_SIZES[view[1]];
                        Toolkit.clickBox(owner, target, s[0], s[1], f);
                        Notices.hint(owner, "已创建点击范围 " + Notices.key("【" + f.displayName() + "】"));
                        owner.closeContainer();
                    }
                    default -> { }
                }
            }
        });
    }

    /** A binding choice's description: what the function is for, then how this form binds it. */
    private static List<String> withPurpose(LobbyFunction function, List<String> how) {
        var lines = new ArrayList<String>();
        lines.add(FunctionGuide.purpose(function));
        lines.addAll(how);
        return lines;
    }

    // ---- Wand on an entity ---------------------------------------------------------------------------------------

    static void entity(ServerPlayer player, Entity entity) {
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        if (workshop == null) return;
        var name = entity.getType().getDescription().getString();
        var title = EntityBindings.bindable(entity) ? "绑定实体 " + name : name + "：" + Toolkit.unbindOnly(entity);
        ButtonMenu.open(player, Component.literal(title), workshop.throttle, new Spec(workshop) {
            @Override boolean stillThere(ServerPlayer owner) {
                return !entity.isRemoved() && entity.level() == owner.level() && Toolkit.reachable(owner, entity.position());
            }
            @Override public List<Button> buttons(ServerPlayer owner) {
                var out = new ArrayList<Button>();
                var bound = entity.entityTags().stream().filter(t -> t.startsWith(MarkerTags.PREFIX)).sorted().toList();
                if (!bound.isEmpty()) {
                    var function = bound.stream().filter(t -> t.startsWith(MarkerTags.FUNCTION)).findFirst()
                            .flatMap(t -> LobbyFunction.byId(t.substring(MarkerTags.FUNCTION.length()))).map(f -> "【" + f.displayName() + "】").orElse(String.join(" ", bound));
                    // An entity that cannot carry a function gets here only with old tags (issue #168): unbinding is all it can do.
                    out.add(new Button(Items.BARRIER, "移除绑定 " + function, "unbind", "",
                            EntityBindings.bindable(entity) ? List.of() : List.of(Toolkit.unbindOnly(entity),
                                    EntityBindings.mob(entity) ? "发布时会报错" : "发布时会报“安装时会被移除”")));
                    return out;
                }
                for (var offer : EntityBindings.offers(entity)) {
                    var f = offer.function();
                    var binding = offer.binding();
                    out.add(new Button(MarkerStands.icon(MarkerSpec.simple(f, binding)), "绑定为【" + f.displayName() + "】" + (binding == Binding.SEAT ? "席位" : ""), "bind", f.id(),
                            withPurpose(f, List.of(switch (binding) {
                                case SEAT -> "骑乘类席位：坐上它就算在【" + f.displayName() + "】";
                                case CLICK -> "右键这个实体触发";
                                default -> "模组会把文字写进这个展示实体";
                            }))));
                }
                if (EntityBindings.takes(entity, Binding.SEAT))
                    for (var f : LobbyFunction.values()) if (f.bindings().contains(Binding.SEAT))
                        out.add(new Button(Items.OAK_BOAT, "批量：附近 " + Toolkit.BATCH_RADIUS + " 格内没绑定的坐垫、船和矿车都绑定为【" + f.displayName() + "】席位",
                                "batch", f.id(), List.of("骑乘类席位，连同这一个", "已经绑定了功能的不动")));
                return out;
            }
            @Override public void act(ServerPlayer owner, Button button) {
                switch (button.action()) {
                    case "unbind" -> {
                        for (var tag : Set.copyOf(entity.entityTags())) if (tag.startsWith(MarkerTags.PREFIX)) entity.removeTag(tag);
                        Notices.hint(owner, "已移除绑定");
                        owner.closeContainer();
                    }
                    case "bind" -> {
                        var f = LobbyFunction.byId(button.value()).orElse(null);
                        var binding = f == null ? null : EntityBindings.binding(entity, f).orElse(null);
                        if (binding == null) return;
                        entity.addTag(MarkerTags.FUNCTION + f.id());
                        Notices.hint(owner, "已绑定为 " + Notices.key("【" + f.displayName() + "】" + (binding == Binding.SEAT ? "席位" : "")));
                        owner.closeContainer();
                    }
                    case "batch" -> {
                        var f = LobbyFunction.byId(button.value()).filter(fn -> fn.bindings().contains(Binding.SEAT)).orElse(null);
                        if (f == null || !EntityBindings.takes(entity, Binding.SEAT)) return;
                        int n = Toolkit.bindRides(entity, f);
                        Notices.hint(owner, "已把附近 " + Notices.key(n) + " 个坐垫、船和矿车绑定为 " + Notices.key("【" + f.displayName() + "】") + "席位");
                        owner.closeContainer();
                    }
                    default -> { }
                }
            }
        });
    }

    // ---- Box zone size -------------------------------------------------------------------------------------------

    static void box(ServerPlayer player, ArmorStand stand) {
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        if (workshop == null) return;
        ButtonMenu.open(player, Component.literal("调整方框区域"), workshop.throttle, new Spec(workshop) {
            @Override boolean stillThere(ServerPlayer owner) {
                return !stand.isRemoved() && stand.level() == owner.level() && current() != null;
            }
            MarkerSpec current() {
                return MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok
                        && ok.spec().shape() == dev.rushorrot.core.lobby.plan.ZoneShape.BOX ? ok.spec() : null;
            }
            @Override public List<Button> buttons(ServerPlayer owner) {
                var spec = current();
                var out = new ArrayList<Button>();
                out.add(new Button(MarkerStands.icon(spec), MarkerStands.title(spec) + " 宽 " + (spec.boxX() * 2 + 1) + " 高 " + (spec.boxY() + 1)
                        + " 深 " + (spec.boxZ() * 2 + 1), "info", "", List.of("宽、深向两边各延伸，高从标记脚下往上", "每项 0–" + MarkerTags.MAX_BOX)));
                for (var axis : List.of("x", "y", "z")) {
                    var name = switch (axis) { case "x" -> "宽"; case "y" -> "高"; default -> "深"; };
                    for (int delta : new int[] {-5, -1, 1, 5})
                        out.add(new Button(delta < 0 ? Items.REDSTONE : Items.EMERALD, name + (delta > 0 ? " +" : " ") + delta, "resize", axis + delta));
                }
                return out;
            }
            @Override public void act(ServerPlayer owner, Button button) {
                if (!button.action().equals("resize")) return;
                var spec = current();
                int delta = Integer.parseInt(button.value().substring(1));
                int x = spec.boxX(), y = spec.boxY(), z = spec.boxZ();
                switch (button.value().charAt(0)) {
                    case 'x' -> x = clamp(x + delta);
                    case 'y' -> y = clamp(y + delta);
                    default -> z = clamp(z + delta);
                }
                Toolkit.resizeBox(stand, x, y, z);
            }
            int clamp(int v) { return Math.max(0, Math.min(MarkerTags.MAX_BOX, v)); }
        });
    }
}
