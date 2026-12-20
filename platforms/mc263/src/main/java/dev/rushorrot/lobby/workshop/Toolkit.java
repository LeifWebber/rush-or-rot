package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.ArchiveStands;
import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.Problem;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.core.lobby.plan.ZoneShape;
import dev.rushorrot.core.lobby.workshop.FunctionGuide;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.ButtonMenu.Button;
import dev.rushorrot.lobby.pack.EntityBindings;
import dev.rushorrot.lobby.pack.MarkerScan;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.pack.StandData;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.LobbyInteractive;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.SignBlock;

/**
 * The builder's tools (design 4.4), all vanilla items marked with {@code minecraft:custom_data}. A builder arrives with
 * the workshop manual in hotbar slot 1, then the binding wand (a stick: right-click a block or entity to bind it), the
 * {@link Checklist} naming what blocks publishing, the {@link PublishBook} (for a workshop administrator, once nothing
 * blocks, the book that opens the publish dialog) and the toolbox (a chest that opens the workshop's tool chest
 * instead of being placed) in slots 6 to 9. Only the toolbox always comes back; the others may be thrown away and
 * opened or taken again from the toolbox. Marker items are armor stands vanilla places as markers; right-clicking a
 * marker armor stand edits it instead of dressing it. The network adapter ({@code WorkshopToolMixin}) routes
 * builders' clicks here; everything else stays vanilla.
 */
public final class Toolkit {
    static final String TOOL = "ror_tool";
    static final String TOOLBOX = "toolbox", WAND = "wand", CHECKLIST = "checklist", PUBLISH = "publish", MANUAL = "manual";
    public static final int MANUAL_SLOT = 0, WAND_SLOT = 5, CHECKLIST_SLOT = 6, PUBLISH_SLOT = 7, TOOLBOX_SLOT = 8;
    /** A kept tool missing from a builder, counted in ticks until it is given back. */
    record Missing(UUID player, String kind) {}
    /** Generous creative reach: the client already limits it, this only rejects nonsense. */
    private static final double REACH = 10;
    /** A toolbox missing this long is given back; shorter gaps are a creative inventory move in progress. */
    static final int RESTORE_TICKS = 10;
    static final int INTERACTION_SIZES[][] = {{1, 1}, {1, 2}, {2, 2}, {3, 3}};

    private Toolkit() {}

    // ---- Items ---------------------------------------------------------------------------------------------------

    public static ItemStack toolbox() {
        return tool(new ItemStack(Items.CHEST), TOOLBOX, "工坊工具箱",
                List.of("右键打开：标记、范围、环境、验收清单、发布书", "丢掉或放进箱子后会自动回到快捷栏"));
    }

    public static ItemStack wand() {
        return tool(new ItemStack(Items.STICK), WAND, "绑定杖",
                List.of("右键方块：把它绑定为某个功能", "右键实体：给它绑定或解除功能", "丢掉了可以在工具箱里再领"));
    }

    /** The workshop manual as a book to carry; right-clicking it opens it like any written book. */
    static ItemStack manual() {
        return tool(WorkshopManual.book(), MANUAL, WorkshopManual.TITLE, List.of("右键翻开：建营地的几个窍门", "丢掉了可以在工具箱里再翻开"));
    }

    static ItemStack tool(ItemStack stack, String kind, String name, List<String> lore) {
        var data = new CompoundTag();
        data.putString(TOOL, kind);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        stack.set(DataComponents.ITEM_NAME, Component.literal(name));
        ItemText.lore(stack, lore);
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /** Which tool a stack is, if any. */
    public static Optional<String> kind(ItemStack stack) {
        if (stack.isEmpty()) return Optional.empty();
        var tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        return tag.getString(TOOL);
    }
    static boolean is(ItemStack stack, String kind) { return kind(stack).filter(kind::equals).isPresent(); }

    /**
     * What a workshop item in hand is for, on the action bar over its name ({@code HeldItemHints}): a marker's purpose,
     * which is also its description's first line, or a tool's first description line.
     */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        var spec = MarkerStands.spec(stack);
        if (spec.isPresent()) return Optional.of(FunctionGuide.purpose(spec.get().function()));
        if (kind(stack).isEmpty()) return Optional.empty();
        var lore = stack.get(DataComponents.LORE);
        return lore == null || lore.lines().isEmpty() ? Optional.empty() : Optional.of(lore.lines().getFirst().getString());
    }

    /** Hands a builder who just arrived (with an empty inventory) the manual, the wand, both books and the toolbox. */
    static void give(ServerPlayer player, ItemStack checklist, ItemStack publishBook) {
        var inventory = player.getInventory();
        inventory.setItem(MANUAL_SLOT, manual());
        inventory.setItem(WAND_SLOT, wand());
        inventory.setItem(CHECKLIST_SLOT, checklist.copy());
        inventory.setItem(PUBLISH_SLOT, publishBook.copy());
        inventory.setItem(TOOLBOX_SLOT, toolbox());
        player.inventoryMenu.sendAllDataToRemote();
    }

    /**
     * Puts {@code tool} into hotbar slot {@code home}, replacing any copy the builder carries; what was there moves
     * elsewhere in the inventory. For the tools a builder may throw away and take again from the toolbox.
     */
    static void giveBack(ServerPlayer player, ItemStack tool, int home) {
        var kind = kind(tool).orElseThrow();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) if (is(inventory.getItem(i), kind)) inventory.setItem(i, ItemStack.EMPTY);
        var displaced = inventory.getItem(home);
        inventory.setItem(home, tool.copy());
        // A full creative inventory loses the displaced stack; creative items cost nothing.
        if (!displaced.isEmpty()) inventory.add(displaced);
        player.inventoryMenu.sendAllDataToRemote();
    }

    /**
     * Keeps every builder's tools in the builder's hands: any tool is taken back out of any other container they have
     * open (it must never be published into a lobby), dropped copies vanish, and only the toolbox, gone for
     * {@link #RESTORE_TICKS}, comes back in its slot. The books are rewritten in place when they no longer read like
     * {@code checklist} and {@code publishBook} (for this builder now, after any edit they saved), whatever item they
     * have become.
     */
    static void keep(ServerPlayer player, java.util.Map<Missing, Integer> missing, ItemStack checklist, ItemStack publishBook) {
        var menu = player.containerMenu;
        if (menu != player.inventoryMenu && !(menu instanceof ButtonMenu)) {
            for (var slot : menu.slots)
                if (slot.container != player.getInventory() && kind(slot.getItem()).isPresent()) slot.set(ItemStack.EMPTY);
        }
        var level = (ServerLevel) player.level();
        for (var item : level.getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(16), e -> kind(e.getItem()).isPresent()))
            item.discard();
        if (keepOne(player, TOOLBOX, null)) missing.remove(new Missing(player.getUUID(), TOOLBOX));
        else restore(player, missing, TOOLBOX, TOOLBOX_SLOT, Toolkit::toolbox);
        keepOne(player, CHECKLIST, checklist);
        keepOne(player, PUBLISH, publishBook);
    }

    /** One tool: duplicates go and a stale copy is refreshed to {@code current} (when given). Returns whether one is left. */
    private static boolean keepOne(ServerPlayer player, String kind, ItemStack current) {
        var inventory = player.getInventory();
        int found = is(player.containerMenu.getCarried(), kind) ? 1 : 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (!is(stack, kind)) continue;
            if (found++ > 0) inventory.setItem(i, ItemStack.EMPTY);
            else if (current != null && !ItemStack.isSameItemSameComponents(stack, current)) inventory.setItem(i, current.copy());
        }
        return found > 0;
    }

    /** A kept tool the builder has lost: back in its {@code home} slot once it has been gone {@link #RESTORE_TICKS}. */
    private static void restore(ServerPlayer player, java.util.Map<Missing, Integer> missing, String kind, int home,
                                java.util.function.Supplier<ItemStack> make) {
        var inventory = player.getInventory();
        var key = new Missing(player.getUUID(), kind);
        int ticks = missing.merge(key, 1, Integer::sum);
        if (ticks < RESTORE_TICKS) return;
        missing.remove(key);
        var displaced = inventory.getItem(home);
        inventory.setItem(home, make.get());
        // A full creative inventory loses the displaced copy; creative items cost nothing.
        if (!displaced.isEmpty()) inventory.add(displaced);
        player.inventoryMenu.sendAllDataToRemote();
    }

    // ---- Network entry points (server thread) -------------------------------------------------------------------

    /** A right-click in the air. Consumed when it was the toolbox, one of the books or the manual. */
    public static boolean useItem(ServerPlayer player, InteractionHand hand) {
        if (!PlayerProfiles.building(player)) return false;
        var held = player.getItemInHand(hand);
        var kind = kind(held).orElse(null);
        return kind != null && !kind.equals(WAND) && use(player, kind);
    }

    /** The toolbox, a book or the manual used; returns whether {@code kind} is one of them. */
    private static boolean use(ServerPlayer player, String kind) {
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        switch (kind) {
            case TOOLBOX -> openToolbox(player);
            case MANUAL -> WorkshopManual.open(player);
            case CHECKLIST -> { if (workshop != null) Checklist.use(workshop, player); }
            case PUBLISH -> { if (workshop != null) PublishBook.use(workshop, player); }
            default -> { return false; }
        }
        return true;
    }

    /** A right-click on a block. Consumed when a tool is in either hand. */
    public static boolean useItemOn(ServerPlayer player, ServerboundUseItemOnPacket packet) {
        if (!PlayerProfiles.building(player)) return false;
        var main = kind(player.getMainHandItem()).orElse(null);
        var held = kind(player.getItemInHand(packet.hand())).orElse(null);
        if (main == null && held == null) return false;
        // The client predicted placing the chest; tell it what is really there.
        var hit = packet.hitResult();
        player.connection.ackBlockChangesUpTo(packet.sequence());
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), hit.getBlockPos()));
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), hit.getBlockPos().relative(hit.getDirection())));
        // A tool in the main hand owns the click; the off-hand packet that follows must not place anything either.
        if (main != null && packet.hand() != InteractionHand.MAIN_HAND) return true;
        var kind = main != null ? main : held;
        var pos = hit.getBlockPos();
        if (kind.equals(WAND)) {
            if (reachable(player, net.minecraft.world.phys.Vec3.atCenterOf(pos))) WandMenus.block(player, pos);
        } else use(player, kind);
        return true;
    }

    /**
     * A right-click on an entity. Consumed for marker armor stands, and for any entity under the wand: one a pack can
     * carry opens the binding menu, any other is refused on the spot (issue #168) rather than at publishing, unless it
     * already carries {@code ror.*} tags (an older draft, a command): then the menu offers only their removal.
     */
    public static boolean interact(ServerPlayer player, ServerboundInteractPacket packet) {
        if (!PlayerProfiles.building(player)) return false;
        var entity = player.level().getEntity(packet.entityId());
        // A person stand's preview stands for its marker, which the client cannot aim at inside it.
        if (entity == null) entity = previewed(player, packet.entityId());
        if (entity == null || entity instanceof Player) return false;
        boolean marker = MarkerStands.is(entity);
        boolean wand = is(player.getMainHandItem(), WAND);
        if (!marker && !wand) return false;
        if (packet.hand() != InteractionHand.MAIN_HAND || !reachable(player, entity.position())) return true;
        if (marker) markerClick(player, (ArmorStand) entity);
        else if (!EntityBindings.bindable(entity) && entity.entityTags().stream().noneMatch(MarkerTags::ours)) Notices.refuse(player, unbindable(entity));
        else WandMenus.entity(player, entity);
        return true;
    }

    /**
     * A left click on a person stand's preview ({@link StandPreview}): an attack on its marker, which the client cannot
     * aim at inside it, checked as vanilla's {@code ServerGamePacketListenerImpl.handleAttack} checks one; consumed
     * whatever the checks say. Anything else is not consumed: an ID the world does not know does nothing in vanilla.
     */
    public static boolean attack(ServerPlayer player, ServerboundAttackPacket packet) {
        if (!PlayerProfiles.building(player)) return false;
        var marker = previewed(player, packet.entityId());
        if (marker == null) return false;
        if (!player.connection.hasClientLoaded() || player.isSpectator()) return true;
        var level = player.level();
        player.resetLastActionTime();
        if (marker.isRemoved() || !level.getWorldBorder().isWithinBounds(marker.blockPosition())) return true;
        var weapon = player.getMainHandItem();
        if (!player.isWithinAttackRange(weapon, marker.getBoundingBox(), 3.0) || weapon.has(DataComponents.PIERCING_WEAPON)) return true;
        if (weapon.isItemEnabled(level.enabledFeatures()) && !player.cannotAttackWithItem(weapon, 5)) player.attack(marker);
        return true;
    }

    /** The marker whose preview {@code player}'s client shows as {@code entityId}, in the level they are in; null for none. */
    private static Entity previewed(ServerPlayer player, int entityId) {
        return Workshop.get(player.level().getServer()).flatMap(w -> w.standPreview().marker(player, entityId))
                .filter(marker -> marker.level() == player.level()).orElse(null);
    }

    /**
     * The wand on an entity that cannot carry a function ({@link EntityBindings#bindable}): one installing would drop,
     * or a mob, which stays but walks away from its spot. One already bound can only be unbound.
     */
    static String unbindable(Entity entity) { return EntityBindings.mob(entity) ? "生物会走动，不能绑定功能" : "这种实体进不了大厅包，不能绑定"; }
    static String unbindOnly(Entity entity) { return EntityBindings.mob(entity) ? "生物会走动，只能解绑" : "这种实体进不了大厅包，只能解绑"; }

    static boolean reachable(ServerPlayer player, net.minecraft.world.phys.Vec3 at) {
        return player.getEyePosition().distanceToSqr(at) <= REACH * REACH;
    }

    // ---- Marker armor stands -------------------------------------------------------------------------------------

    /**
     * Design 4.4 item 4: a block in hand toggles a zone's materials, an empty hand sizes a box, sneaking turns an archive
     * stand's rank (4.6) or opens a person stand's settings (自定义假人 6.2), a description for the rest.
     */
    static void markerClick(ServerPlayer player, ArmorStand stand) {
        var parsed = MarkerTags.parseMarker(stand.entityTags());
        if (parsed instanceof MarkerTags.Ok ok && ArchiveStands.ranked(ok.spec().function()) && player.isShiftKeyDown()) {
            turnRank(player, stand, ok.spec());
            return;
        }
        if (parsed instanceof MarkerTags.Ok ok && player.isShiftKeyDown()) {
            var function = ok.spec().function();
            if (function == LobbyFunction.MOD_AUTHOR_SLOT) {
                Notices.refuse(player, "这里固定站着模组作者 " + CreditStands.MOD_AUTHOR.name() + "，不能设置");
                return;
            }
            var workshop = Workshop.get(player.level().getServer()).orElse(null);
            if (CreditStands.STYLED_FUNCTIONS.contains(function) && workshop != null) {
                StandDialog.open(workshop, player, stand, ok.spec());
                return;
            }
        }
        if (parsed instanceof MarkerTags.Ok ok && ok.spec().binding() == Binding.ZONE) {
            var spec = ok.spec();
            var held = player.getMainHandItem();
            if (held.getItem() instanceof BlockItem block) {
                toggleMaterial(player, stand, spec, BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString());
                return;
            }
            if (spec.shape() == ZoneShape.BOX && held.isEmpty()) {
                WandMenus.box(player, stand);
                return;
            }
        }
        describe(player, stand);
    }

    /**
     * Adds or removes one floor material of a zone marker: an extra one beside a flood's own block, or one of the only
     * materials a box keeps as floor (none left: the whole box again).
     */
    static void toggleMaterial(ServerPlayer player, ArmorStand stand, MarkerSpec spec, String blockId) {
        var tag = MarkerTags.materialTag(blockId);
        boolean removing = stand.entityTags().contains(tag);
        if (removing) stand.removeTag(tag); else stand.addTag(tag);
        var materials = new LinkedHashSet<>(spec.materials());
        if (removing) materials.remove(blockId); else materials.add(blockId);
        var now = new ArrayList<String>();
        if (spec.shape() == ZoneShape.FLOOD) {
            var base = MarkerScan.blockId(stand.level().getBlockState(stand.blockPosition().below()));
            if (!base.equals("minecraft:air")) now.add(shortId(base) + "（脚下）");
        }
        materials.forEach(m -> now.add(shortId(m)));
        Notices.hint(player, (removing ? "已移除材质 " : "已添加材质 ") + Notices.key(shortId(blockId)) + " · 当前："
                + (now.isEmpty() ? (spec.shape() == ZoneShape.BOX ? "不限材质，整个方框都算" : "无") : String.join("、", now)));
    }

    /**
     * Design 4.6: the archive stand's next rank, after none (placed by position) the first, after the last none again,
     * skipping the ranks other archive stands of the draft hold (those loaded now, as the light check sees them).
     */
    static void turnRank(ServerPlayer player, ArmorStand stand, MarkerSpec spec) {
        var taken = new java.util.HashSet<Integer>();
        for (var other : archiveMarkers(player))
            if (other.stand() != stand) taken.add(other.spec().rank());
        int rank = spec.rank();
        do rank = (rank + 1) % (ArchiveStands.MAX_RANK + 1); while (rank != 0 && taken.contains(rank));
        var turned = spec.withRank(rank);
        for (var tag : Set.copyOf(stand.entityTags())) if (tag.startsWith(MarkerTags.RANK)) stand.removeTag(tag);
        if (rank != 0) stand.addTag(MarkerTags.RANK + rank);
        MarkerStands.restyle(stand, turned);
        Notices.hint(player, Notices.key(LobbyFunction.ARCHIVE_SLOT.displayName()) + "：" + rankText(player, stand, turned));
    }

    /** How the archive stand {@code stand} is placed: its rank and what stands there, or where position puts it now. */
    static String rankText(ServerPlayer player, ArmorStand stand, MarkerSpec spec) {
        if (spec.rank() != 0)
            return "第 " + spec.rank() + " 名 · 最快榜第 " + spec.rank() + " 名和轮次页第 " + spec.rank() + " 位站这里";
        var markers = archiveMarkers(player);
        var ranks = new java.util.HashMap<Point, Integer>();
        var points = new ArrayList<Point>();
        Point self = null;
        for (var m : markers) {
            var at = m.at();
            points.add(at);
            if (m.spec().rank() != 0) ranks.put(at, m.spec().rank());
            if (m.stand() == stand) self = at;
        }
        int place = self == null ? -1 : ArchiveStands.order(points, ranks).indexOf(self);
        return "自动 · 按高度和位置排" + (place < 0 ? "" : "，目前排第 " + (place + 1) + " 位")
                + " · 潜行右键可指定第 1–" + ArchiveStands.MAX_RANK + " 名";
    }

    record StandMarker(ArmorStand stand, MarkerSpec spec) {
        /** Where the lobby will put the point this marker marks. */
        Point at() { return at(stand); }
        static Point at(ArmorStand stand) { return new Point(stand.getX(), stand.getY(), stand.getZ(), stand.getYRot()); }
    }

    /** The loaded archive stand markers of the draft {@code player} builds in, or of the area around them outside one. */
    private static List<StandMarker> archiveMarkers(ServerPlayer player) { return markers(player, ArchiveStands::ranked); }

    /** The loaded markers of the functions {@code which} accepts, in the draft {@code player} builds in or around them outside one. */
    private static List<StandMarker> markers(ServerPlayer player, java.util.function.Predicate<LobbyFunction> which) {
        var level = (ServerLevel) player.level();
        var draft = Workshop.get(level.getServer()).flatMap(w -> w.buildingIn(player)).orElse(null);
        return markers(level, draft != null ? inRange(level, draft) : player.getBoundingBox().inflate(64), which);
    }

    /** The whole build range of {@code draft}, from the bottom of {@code level} to its top. */
    static net.minecraft.world.phys.AABB inRange(ServerLevel level, Draft draft) {
        var range = draft.range(level.getMinY(), level.getMinY() + level.getHeight() - 1);
        return new net.minecraft.world.phys.AABB(range.min().x(), range.min().y(), range.min().z(),
                range.max().x() + 1, range.max().y() + 1, range.max().z() + 1);
    }

    /** The loaded markers in {@code box} of {@code level} of the functions {@code which} accepts. */
    static List<StandMarker> markers(ServerLevel level, net.minecraft.world.phys.AABB box, java.util.function.Predicate<LobbyFunction> which) {
        var out = new ArrayList<StandMarker>();
        for (var stand : level.getEntitiesOfClass(ArmorStand.class, box, MarkerStands::is))
            if (MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok && which.test(ok.spec().function()))
                out.add(new StandMarker(stand, ok.spec()));
        return out;
    }

    /**
     * Who stands on the credit stand {@code stand} by the draft's credits as they are now (design 作者展位 4), placed
     * among the loaded stands of its function as the lobby will place them ({@link CreditStands#order}); null
     * outside a draft. A mod author stand always has the mod's author on it.
     */
    static String creditText(ServerPlayer player, ArmorStand stand, LobbyFunction function) {
        if (function == LobbyFunction.MOD_AUTHOR_SLOT) return "这里站着模组作者 " + CreditStands.MOD_AUTHOR.name() + "，与署名无关";
        var draft = Workshop.get(player.level().getServer()).flatMap(w -> w.buildingIn(player)).orElse(null);
        if (draft == null) return null;
        var credit = credited((ServerLevel) player.level(), draft, function).get(stand);
        return credit == null ? "按当前署名，这里空着" : "按当前署名，这里会站：" + credit.name() + "（" + CreditStands.role(function) + "）";
    }

    /**
     * Who stands on each loaded marker of the credit stand {@code function} (authors or co-authors) of {@code draft}, in
     * {@code level}, by the draft's credits as they are now, placed among them as the lobby will place them
     * ({@link CreditStands#placed}); a marker left empty is left out.
     */
    static java.util.Map<ArmorStand, dev.rushorrot.core.lobby.plan.Credit> credited(ServerLevel level, Draft draft, LobbyFunction function) {
        var stands = new java.util.LinkedHashMap<ArmorStand, Point>();
        for (var m : markers(level, inRange(level, draft), f -> f == function)) stands.put(m.stand(), m.at());
        return CreditStands.placed(function, stands, draft.credited());
    }

    /**
     * A marker armor stand {@code placer} is placing with a toolbox item, called by {@code WorkshopMarkerPlacementMixin}
     * before it joins the world: a custom figure nobody was given to yet shows its placer (design 自定义假人 6.1),
     * with their UUID where the server can vouch for it ({@link ProfileLookup#identifies}).
     */
    public static void placing(Player placer, ArmorStand stand) {
        if (!(placer instanceof ServerPlayer player) || !MarkerStands.is(stand)) return;
        if (!(MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok) || ok.spec().function() != LobbyFunction.FIGURE_SLOT) return;
        var data = StandData.of(stand);
        if (!data.who().equals(dev.rushorrot.core.lobby.plan.Figure.NOBODY)) return;
        var id = ProfileLookup.of(player.level().getServer()).identifies() ? player.getUUID() : null;
        data.withWho(new dev.rushorrot.core.lobby.plan.Credit("", player.getScoreboardName(), id, null)).writeTo(stand);
        MarkerStands.restyle(stand, ok.spec());
    }

    /** Sets a box zone marker's size tag. */
    static void resizeBox(ArmorStand stand, int x, int y, int z) {
        for (var tag : Set.copyOf(stand.entityTags())) if (tag.startsWith(MarkerTags.BOX)) stand.removeTag(tag);
        stand.addTag(MarkerTags.BOX + x + "." + y + "." + z);
    }

    /** Chat: what the marker is and is for, how it binds, its block, and what the light check has against it. */
    static void describe(ServerPlayer player, ArmorStand stand) {
        var lines = new ArrayList<String>();
        var level = (ServerLevel) player.level();
        var at = stand.blockPosition();
        switch (MarkerTags.parseMarker(stand.entityTags())) {
            case MarkerTags.Failed failed -> {
                lines.add("这个标记的标签有误（" + at.getX() + " " + at.getY() + " " + at.getZ() + "）：");
                failed.errors().forEach(e -> lines.add("· " + e));
            }
            case MarkerTags.Ok ok -> {
                var spec = ok.spec();
                // A spot to stand may sit between blocks; its exact coordinates say which.
                var where = MarkerStands.standing(spec.binding())
                        ? coordinate(stand.getX()) + " " + coordinate(stand.getY()) + " " + coordinate(stand.getZ())
                        : at.getX() + " " + at.getY() + " " + at.getZ();
                lines.add(Notices.key(MarkerStands.name(spec)) + " 绑定形态：" + MarkerTags.bindingName(spec.binding()) + " · 位置 " + where);
                lines.add("用途：" + FunctionGuide.purpose(spec.function()));
                for (var tip : FunctionGuide.tips(spec.function())) lines.add("· " + tip);
                switch (spec.binding()) {
                    case CLICK, BLOCK, TEXT, SEAT -> {
                        var target = MarkerStands.target(level, at);
                        lines.add("目标方块：" + MarkerScan.blockId(level.getBlockState(target)) + "（" + target.getX() + " " + target.getY() + " " + target.getZ() + "）");
                    }
                    case ZONE -> lines.add(spec.shape() == ZoneShape.FLOOD
                            ? "连片区域：手持方块右键标记可添加或移除地板材质"
                            : "方框区域：宽 " + (spec.boxX() * 2 + 1) + "、高 " + (spec.boxY() + 1) + "、深 " + (spec.boxZ() * 2 + 1) + " · 空手右键调整"
                                + (spec.materials().isEmpty() ? " · 手持方块右键可只算某些材质"
                                        : " · 只算 " + String.join("、", spec.materials().stream().map(Toolkit::shortId).toList())));
                    default -> {
                        lines.add("站立点：玩家会站在这里，面朝盔甲架的朝向");
                        if (ArchiveStands.ranked(spec.function())) lines.add("名次：" + rankText(player, stand, spec));
                        if (CreditStands.FUNCTIONS.contains(spec.function())) {
                            var credit = creditText(player, stand, spec.function());
                            if (credit != null) lines.add(credit);
                        }
                        if (CreditStands.STYLED_FUNCTIONS.contains(spec.function())) {
                            lines.addAll(StandForm.describe(StandData.of(stand), spec.function(), ProfileLookup.of(level.getServer()).identifies()));
                            lines.add("潜行右键标记可以设置" + (spec.function() == LobbyFunction.FIGURE_SLOT ? "站谁、样式和说明页面" : "样式"));
                        }
                        if (spec.function() == LobbyFunction.MOD_AUTHOR_SLOT) lines.add("样式固定：头和身子都转 · 不能击打 · 站立");
                    }
                }
            }
        }
        var draft = Workshop.get(level.getServer()).flatMap(w -> w.buildingIn(player).flatMap(d -> w.checks().result(d.id()))).orElse(null);
        if (draft != null) {
            var here = new dev.rushorrot.core.lobby.plan.Cell(at.getX(), at.getY(), at.getZ());
            var below = here.offset(0, -1, 0);
            for (Problem p : draft.problems())
                if (here.equals(p.where()) || below.equals(p.where()))
                    lines.add((p.severity() == Severity.ERROR ? "问题：" : "提醒：") + p.message());
        }
        Notices.personal(player, String.join("\n", lines));
    }

    /** A coordinate to a tenth, without a trailing {@code .0}: {@code 10}, {@code 10.5}. */
    static String coordinate(double v) {
        double tenths = Math.round(v * 10) / 10.0;
        return tenths == Math.rint(tenths) ? Long.toString((long) tenths) : Double.toString(tenths);
    }

    /** The marker bindings that name a block: {@link MarkerStands#target} resolves them to the block they bind. */
    static final Set<Binding> BLOCK_BINDINGS = java.util.EnumSet.of(Binding.CLICK, Binding.BLOCK, Binding.TEXT, Binding.SEAT);

    /**
     * A block was broken in a draft: the click, block, text and seat markers that bound it go too (design 4.4 item 5). That
     * is a marker in the broken cell (now air, so it would rebind to the block below) or one standing on it.
     */
    static void blockBroken(ServerLevel level, BlockPos pos) {
        var box = new net.minecraft.world.phys.AABB(pos).expandTowards(0, 1, 0);
        for (var stand : level.getEntitiesOfClass(ArmorStand.class, box, MarkerStands::is)) {
            if (!(MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok)) continue;
            if (!BLOCK_BINDINGS.contains(ok.spec().binding())) continue;
            var at = stand.blockPosition();
            if (at.equals(pos) || at.equals(pos.above()) && level.getBlockState(at).isAir()) stand.discard();
        }
    }

    /**
     * The markers binding the block at {@code pos} (click, block, text and seat markers), and for a bed those binding
     * either half: a bed is one seat, whichever half its marker names.
     */
    static List<ArmorStand> blockMarkers(ServerLevel level, BlockPos pos) {
        var cells = new ArrayList<BlockPos>(List.of(pos.immutable()));
        var state = level.getBlockState(pos);
        if (LobbyInteractive.bed(state)) {
            var head = LobbyInteractive.bedHead(state, pos);
            cells.add(head.equals(pos) ? pos.relative(state.getValue(net.minecraft.world.level.block.AbstractBedBlock.FACING).getOpposite()) : head);
        }
        var out = new ArrayList<ArmorStand>();
        for (var cell : cells) {
            var box = new net.minecraft.world.phys.AABB(cell).expandTowards(0, 1, 0);
            for (var stand : level.getEntitiesOfClass(ArmorStand.class, box, MarkerStands::is)) {
                if (out.contains(stand) || !(MarkerTags.parseMarker(stand.entityTags()) instanceof MarkerTags.Ok ok)
                        || !BLOCK_BINDINGS.contains(ok.spec().binding())) continue;
                if (cells.contains(MarkerStands.target(level, stand.blockPosition()))) out.add(stand);
            }
        }
        return out;
    }

    /** Radius of the wand's batch seat binding (issue #160): every unbound seat of the same kind this near. */
    static final int BATCH_RADIUS = 16;

    /**
     * Binds every bed within {@link #BATCH_RADIUS} of {@code around} that nothing binds yet as a seat of {@code f}, one
     * marker per bed; returns how many.
     */
    static int bindBeds(ServerPlayer player, BlockPos around, LobbyFunction f) {
        var level = (ServerLevel) player.level();
        var heads = new java.util.HashSet<BlockPos>();
        int bound = 0;
        for (var pos : BlockPos.betweenClosed(around.offset(-BATCH_RADIUS, -BATCH_RADIUS, -BATCH_RADIUS), around.offset(BATCH_RADIUS, BATCH_RADIUS, BATCH_RADIUS))) {
            var state = level.getBlockState(pos);
            if (!LobbyInteractive.bed(state)) continue;
            var head = LobbyInteractive.bedHead(state, pos);
            if (!heads.add(head) || !blockMarkers(level, head).isEmpty()) continue;
            bindBed(player, head, MarkerSpec.simple(f, Binding.SEAT));
            bound++;
        }
        return bound;
    }

    /** Tags every seat entity within {@link #BATCH_RADIUS} of {@code around} that carries no binding yet as a seat of {@code f}; returns how many. */
    static int bindRides(Entity around, LobbyFunction f) {
        int bound = 0;
        for (var entity : around.level().getEntities((Entity) null, around.getBoundingBox().inflate(BATCH_RADIUS),
                e -> EntityBindings.takes(e, Binding.SEAT) && e.entityTags().stream().noneMatch(t -> t.startsWith(MarkerTags.PREFIX)))) {
            entity.addTag(MarkerTags.FUNCTION + f.id());
            bound++;
        }
        return bound;
    }

    // ---- Spawning ------------------------------------------------------------------------------------------------

    /** A marker for {@code spec} on {@code target}, facing the builder; {@link MarkerStands#spawnOn} picks the cell. */
    static ArmorStand bindBlock(ServerPlayer player, BlockPos target, MarkerSpec spec) {
        return MarkerStands.spawnOn((ServerLevel) player.level(), spec, target, facing(player));
    }

    /** A seat marker for the bed at {@code target}, on its head half. */
    static ArmorStand bindBed(ServerPlayer player, BlockPos target, MarkerSpec spec) {
        var level = (ServerLevel) player.level();
        return MarkerStands.spawnOn(level, spec, LobbyInteractive.bedHead(level.getBlockState(target), target), facing(player));
    }

    /** An interaction box standing on {@code target}, tagged as a click trigger for {@code function}. */
    static Interaction clickBox(ServerPlayer player, BlockPos target, int width, int height, LobbyFunction function) {
        var level = (ServerLevel) player.level();
        var box = new Interaction(EntityTypes.INTERACTION, level);
        box.snapTo(target.getX() + .5, target.getY() + 1, target.getZ() + .5, 0, 0);
        var data = new CompoundTag();
        data.put("width", FloatTag.valueOf(width));
        data.put("height", FloatTag.valueOf(height));
        data.put("response", ByteTag.ONE);
        var tags = new ListTag();
        tags.add(StringTag.valueOf(MarkerTags.FUNCTION + function.id()));
        data.put("Tags", tags);
        TypedEntityData.of(EntityTypes.INTERACTION, data).loadInto(box);
        level.addFreshEntity(box);
        return box;
    }

    /**
     * One way the wand binds a block (design 4.4 item 3; issue #162): a binding form, which functions accepting it
     * take the clicked block, the marker it places and how the menu words it ({@code verb} + 【function】 + {@code noun}). The wand lists, form by form, every
     * function whose {@link LobbyFunction#bindings()} contain the form's binding; a new form (seats, #160) is one more
     * entry in {@link #BLOCK_FORMS}.
     */
    record BlockForm(String id, Binding binding, Takes takes, java.util.function.Function<LobbyFunction, MarkerSpec> spec,
                     String verb, String noun, List<String> lore, Place place) {
        @FunctionalInterface interface Takes { boolean test(LobbyFunction function, ServerLevel level, BlockPos pos); }
        @FunctionalInterface interface Place { ArmorStand at(ServerPlayer player, BlockPos target, MarkerSpec spec); }
    }
    /** A choice on the wand's block menu; {@link #key} tells choices apart across forms. */
    record BlockOffer(BlockForm form, MarkerSpec spec) {
        String key() { return form.id() + ":" + spec.function().id(); }
        String label() { return form.verb() + bound(); }
        /** What the block is bound as, for the confirmation. */
        String bound() { return MarkerStands.name(spec) + form.noun(); }
    }

    static final List<BlockForm> BLOCK_FORMS = List.of(
            new BlockForm("block", Binding.BLOCK,
                    (f, level, pos) -> f.block().map(r -> { var state = level.getBlockState(pos); return r.matches(MarkerScan.blockId(state), MarkerScan.properties(state)); }).orElse(false),
                    f -> MarkerSpec.simple(f, Binding.BLOCK), "把这个方块绑定为", "",
                    List.of("绑定形态：" + MarkerTags.bindingName(Binding.BLOCK), "会在方块上方放一个标记"), Toolkit::bindBlock),
            new BlockForm("text", Binding.TEXT, (f, level, pos) -> level.getBlockState(pos).getBlock() instanceof SignBlock,
                    f -> MarkerSpec.simple(f, Binding.TEXT), "把这个方块绑定为", "",
                    List.of("绑定形态：" + MarkerTags.bindingName(Binding.TEXT), "会在方块上方放一个标记"), Toolkit::bindBlock),
            new BlockForm("click", Binding.CLICK, (f, level, pos) -> true,
                    f -> MarkerSpec.simple(f, Binding.CLICK), "把这个方块绑定为", "",
                    List.of("绑定形态：" + MarkerTags.bindingName(Binding.CLICK), "会在方块上方放一个标记"), Toolkit::bindBlock),
            // One marker per bed, on its head half whichever half was clicked (MarkerScan reads either the same way).
            new BlockForm("seat", Binding.SEAT, (f, level, pos) -> LobbyInteractive.bed(level.getBlockState(pos)),
                    f -> MarkerSpec.simple(f, Binding.SEAT), "把这张床绑定为", "席位",
                    List.of("绑定形态：" + MarkerTags.bindingName(Binding.SEAT), "躺上这张床就算在场，一张床一个席位", "会在床头上方放一个标记"), Toolkit::bindBed),
            // Where the toolbox's flood marker would stand: on top of the block, in a cell a player could stand in.
            new BlockForm("flood", Binding.ZONE, (f, level, pos) -> level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty(),
                    f -> FunctionGuide.newZone(f, ZoneShape.FLOOD), "以这个方块为起点绑定为", "连片区域",
                    FunctionGuide.placement(MarkerSpec.flood(LobbyFunction.ASSEMBLY, Set.of())), Toolkit::standOn));

    /** What the wand offers on the block at {@code pos}, form by form in {@link #BLOCK_FORMS} order, then by function. */
    static List<BlockOffer> blockOffers(ServerLevel level, BlockPos pos) {
        var out = new ArrayList<BlockOffer>();
        for (var form : BLOCK_FORMS)
            for (var f : LobbyFunction.values())
                if (f.bindings().contains(form.binding()) && form.takes().test(f, level, pos)) out.add(new BlockOffer(form, form.spec().apply(f)));
        return out;
    }

    /** A marker for {@code spec} standing on top of {@code target}, as the toolbox's marker item placed there would. */
    static ArmorStand standOn(ServerPlayer player, BlockPos target, MarkerSpec spec) {
        return MarkerStands.spawn((ServerLevel) player.level(), spec, target.getX() + .5, target.getY() + 1, target.getZ() + .5, facing(player));
    }

    /** Markers face the builder who placed them, like vanilla armor stands. */
    static float facing(ServerPlayer player) { return Math.round((player.getYRot() + 180) / 45f) * 45f % 360; }

    static String shortId(String id) { return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id; }

    // ---- The toolbox chest ---------------------------------------------------------------------------------------

    static void openToolbox(ServerPlayer player) {
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        if (workshop != null) ToolboxMenu.open(workshop, player);
    }

    /**
     * The marker items of one area of the lobby, in the area's order: each function in each of its forms
     * ({@link FunctionGuide#forms}). A button shows the item it hands out: its look, its name and its description.
     */
    static List<Button> markerButtons(FunctionGuide.Group group) {
        var out = new ArrayList<Button>();
        for (var f : group.functions)
            for (var spec : FunctionGuide.forms(f))
                out.add(new Button(MarkerStands.icon(spec), MarkerStands.title(spec), "marker", key(spec), FunctionGuide.lore(spec)));
        return out;
    }
    /** A {@code marker} button's value: the function and the form, as {@link #markerItem} reads it back. */
    private static String key(MarkerSpec spec) {
        return spec.function().id() + ":" + (spec.binding() == Binding.ZONE ? spec.shape().tagName() : spec.binding().tagName());
    }

    /** The marker item a {@code marker} button hands out: the form of the function its value names. */
    static Optional<ItemStack> markerItem(String value) {
        return LobbyFunction.byId(value.split(":", 2)[0])
                .flatMap(f -> FunctionGuide.forms(f).stream().filter(spec -> key(spec).equals(value)).findFirst())
                .map(MarkerStands::item);
    }
}
