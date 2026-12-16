package dev.rushorrot.revival;

import dev.rushorrot.core.lobby.ArrivalText;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Stay;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemText;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.revival.TotemProjection.Decision;
import dev.rushorrot.revival.TotemProjection.Holder;
import dev.rushorrot.revival.TotemProjection.Identity;
import dev.rushorrot.revival.TotemProjection.State;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.enchantment.Enchantments;

/**
 * Active humans and camp monsters carry their revival charges as one native stack of totems. The committed round
 * snapshot stays the only balance; held stacks are re-projected from it every tick ({@link TotemProjection} decides
 * between projecting, freezing and clearing). A totem never leaves its owner ({@link TotemKeeping}): a charge on the
 * floor or in a chest would belong to nobody.
 *
 * <p>The item is never a native death guard: it carries no {@code DEATH_PROTECTION}, so vanilla's totem logic ignores
 * it. Its description follows the holder: a human reads how to use it in the world, a camp monster how to use it at
 * the altar.
 */
public final class RevivalTotems {
    public static final int MAX_STACK = 99;
    private static final String KEY = "ror_revival_totem";

    /** What the projection reads from the round runtime. */
    public interface Access {
        Optional<RoundSnapshot> committed();
        /** {@code RoundSession.competitionLocked}: no committed balance may be shown as spendable. */
        boolean competitionLocked();
        /**
         * Whether {@code player} is, right now, the verified and unlocked body of {@code participant}'s committed identity:
         * a camp monster's verified lobby body, or an active human's admitted formal-world body of the same life (the
         * body whose death {@code AFTER_DEATH} would capture). Only called for those two roles.
         */
        boolean bodyReady(ServerPlayer player, Participant participant);
    }

    private record Slot(IntSupplier size, IntFunction<ItemStack> get, ObjIntConsumer<ItemStack> set) {}

    private static final Map<MinecraftServer, RevivalTotems> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    /**
     * In-place revivals already performed in the world whose charge is not yet committed, per player
     * ({@code TotemSaves.pending}, bound through {@link #pendingSaves(MinecraftServer, ToIntFunction)}): the
     * stack {@link TotemSave} shrank stays shrunk instead of flickering back until the commit lands.
     */
    private ToIntFunction<UUID> pendingSaves = player -> 0;

    private RevivalTotems(Access access) { this.access = access; }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new RevivalTotems(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Binds the count of in-flight in-place revivals per player; see the field of the same name. */
    public static void pendingSaves(MinecraftServer server, ToIntFunction<UUID> pending) {
        var totems = INSTANCES.get(server);
        if (totems != null) totems.pendingSaves = Objects.requireNonNull(pending);
    }

    public static boolean is(ItemStack stack) {
        return !stack.isEmpty() && stack.is(Items.TOTEM_OF_UNDYING)
                && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(KEY);
    }

    /**
     * The action bar shows one line of the description while the totem is held. For a camp monster that is the first,
     * as for every special item ({@code docs/plan/手持物品提示.md}); a human's description is ordered by where its
     * lines are needed (carrying, bounty, in hand, Nether, altar, {@link TotemText#TIPS}), so the first is not the one
     * about holding it: the hint takes {@link TotemText#HELD} from within.
     */
    private static final String HUMAN_HELD_HINT = TotemText.HELD;
    /** The human description's own lines after {@link TotemText#TIPS}. */
    private static final String HUMAN_KEEPING = "阵亡不掉落 · 不能丢弃或放进容器";

    /** How a camp monster is told to use it, worded for how the camp's altar is made. */
    private static String monsterUsage(Stay stay) { return ArrivalText.altar(stay, dev.rushorrot.lobby.RevivalAltar.DWELL_TICKS / 20); }

    private static Stay altarStay(MinecraftServer server) { return LobbyWorld.stay(server, LobbyFunction.ALTAR_PAD); }

    /** What the totem is for, on the action bar while held; also the first line of its description. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        if (!is(stack)) return Optional.empty();
        return Optional.of(holder(stack) == Holder.HUMAN ? HUMAN_HELD_HINT : monsterUsage(altarStay(player.level().getServer())));
    }

    /** Explains why a throw, transfer or placement of a revival totem bounced; nothing for any other stack. */
    public static void refuse(ServerPlayer player, ItemStack stack) {
        if (!is(stack)) return;
        Notices.refuse(player, holder(stack) == Holder.CAMP_MONSTER
                ? "命运图腾不能丢弃 · " + altarStay(player.level().getServer()).onto("祭坛") + "复生" : "命运图腾不能丢弃");
    }

    /**
     * The stack {@code identity} holds; its count is the balance capped at {@link #MAX_STACK}. A human's copy carries a
     * real Looting I, so the vanilla client draws the line itself; it stands for {@link TotemLuck} and
     * {@link TotemLooting} ({@link TotemText#CARRY} explains them), and is never read as a weapon's ({@link TotemLooting}). The projection compares whole
     * stacks, so the enchantment is part of what "already the expected copy" means. A camp monster's description follows
     * {@code stay}, so the projection replaces it when the camp's altar changes shape.
     */
    static ItemStack held(HolderLookup.Provider registries, Identity identity, int charges, int count, Stay stay) {
        boolean human = identity.holder() == Holder.HUMAN;
        var lore = new ArrayList<String>();
        if (human) { lore.addAll(TotemText.TIPS); lore.add(HUMAN_KEEPING); }
        else lore.addAll(List.of(monsterUsage(stay), "每个图腾复生一次，复生后空手出发，其余图腾随身带走", "不能丢弃或放进容器 · 本轮结束时清空"));
        // Beyond a full stack the item count no longer shows every charge; it follows the usage lines.
        if (charges > MAX_STACK) lore.add(human ? TotemText.TIPS.size() : 1, "共 " + Notices.key(charges) + " 个");
        var stack = look(identity, count, lore);
        if (identity.holder() == Holder.HUMAN)
            stack.enchant(registries.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.LOOTING), 1);
        return stack;
    }

    /**
     * Everything of {@link #held} but a human copy's enchantment: the shared look, with the description {@code lore}
     * the caller's copy wears (the holder's, or a floor or shelf copy's own).
     */
    private static ItemStack look(Identity identity, int count, List<String> lore) {
        var stack = new ItemStack(Items.TOTEM_OF_UNDYING, count);
        // Never a native death guard, even if it somehow reaches a body that can die.
        stack.remove(DataComponents.DEATH_PROTECTION);
        stack.set(DataComponents.MAX_STACK_SIZE, MAX_STACK);
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(TotemText.NAME)
                .withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        ItemText.lore(stack, lore);
        var data = new CompoundTag();
        data.putString("round", identity.round().toString());
        data.putString("role", identity.role().name());
        data.putInt("life", identity.life());
        data.putInt("sortie", identity.sortie());
        var tag = new CompoundTag();
        tag.put(KEY, data);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    /**
     * The floor stack a released totem leaves (掉落 2.3, 守恒 1.3): the held item's look, its own description, and the
     * drop token plus round instead of a holder identity, so it never passes for a projected copy. {@link #is} still
     * holds, so every keeping rule applies to it; were it ever to reach an inventory, the projection would replace it.
     * It also remembers where it was dropped, so the void returns it there instead of destroying it.
     */
    static ItemStack dropped(UUID token, UUID round, TotemDrops.Place place) {
        var stack = look(new Identity(round, ParticipantRole.HUMAN_ACTIVE, 0, 0), 1, DROP_USAGE);
        var data = new CompoundTag();
        data.putString(DROP, token.toString());
        data.putString("round", round.toString());
        data.putString(DROP_LEVEL, place.level().dimension().identifier().toString());
        data.putDouble(DROP_X, place.at().x); data.putDouble(DROP_Y, place.at().y); data.putDouble(DROP_Z, place.at().z);
        var tag = new CompoundTag();
        tag.put(KEY, data);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    /**
     * The witch's shelf copy of a totem (issue #110): the held look with the shelf's own description, and no holder
     * identity, so it never passes for a projected copy. Taking the trade commits it; the bought charge then reaches the
     * inventory through the projection like any other, never as this stack.
     */
    public static ItemStack offered(List<String> lore) {
        var stack = look(new Identity(new UUID(0, 0), ParticipantRole.MONSTER_LOBBY, 0, 0), 1, lore);
        var data = new CompoundTag();
        data.putBoolean(OFFERED, true);
        var tag = new CompoundTag();
        tag.put(KEY, data);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    private static final String OFFERED = "offered";

    /** What a dropped totem's description says; also the gametest's reference. */
    static final List<String> DROP_USAGE = List.of("人类捡起即得 · 拿在手上阵亡时原地复生", "出击中的怪物也能捡 · 放出它的那条命捡不回来");
    private static final String DROP = "drop";
    private static final String DROP_LEVEL = "level", DROP_X = "x", DROP_Y = "y", DROP_Z = "z";

    /** Where a floor totem was dropped; empty for anything else, or a drop from before places were stamped. */
    static Optional<TotemDrops.Place> dropPlace(MinecraftServer server, ItemStack stack) {
        if (dropToken(stack).isEmpty()) return Optional.empty();
        var data = stack.get(DataComponents.CUSTOM_DATA).copyTag().getCompoundOrEmpty(KEY);
        var id = net.minecraft.resources.Identifier.tryParse(data.getStringOr(DROP_LEVEL, ""));
        if (id == null || data.getDouble(DROP_Y).isEmpty()) return Optional.empty();
        var level = server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id));
        return level == null ? Optional.empty() : Optional.of(new TotemDrops.Place(level,
                new net.minecraft.world.phys.Vec3(data.getDoubleOr(DROP_X, 0), data.getDoubleOr(DROP_Y, 0), data.getDoubleOr(DROP_Z, 0))));
    }

    /** The drop token of a floor totem; empty for a projected copy (or anything else). */
    public static Optional<UUID> dropToken(ItemStack stack) {
        if (!is(stack)) return Optional.empty();
        var value = stack.get(DataComponents.CUSTOM_DATA).copyTag().getCompoundOrEmpty(KEY).getStringOr(DROP, "");
        try { return value.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(value)); }
        catch (IllegalArgumentException unreadable) { return Optional.empty(); }
    }

    private static final String RETURNED = "returned";

    /** Whether the void already returned this floor totem once ({@link TotemDrops#returnFromVoid}). */
    static boolean returnedFromVoid(ItemStack stack) {
        return dropToken(stack).isPresent()
                && stack.get(DataComponents.CUSTOM_DATA).copyTag().getCompoundOrEmpty(KEY).getBooleanOr(RETURNED, false);
    }

    static void markReturnedFromVoid(ItemStack stack) {
        if (dropToken(stack).isEmpty()) return;
        var tag = stack.get(DataComponents.CUSTOM_DATA).copyTag();
        var data = tag.getCompoundOrEmpty(KEY);
        data.putBoolean(RETURNED, true);
        tag.put(KEY, data);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /** The identity a copy was projected for; empty for a copy from before identities were stamped. */
    static Optional<Identity> identity(ItemStack stack) {
        if (!is(stack)) return Optional.empty();
        var data = stack.get(DataComponents.CUSTOM_DATA).copyTag().getCompoundOrEmpty(KEY);
        try {
            return Optional.of(new Identity(UUID.fromString(data.getStringOr("round", "")),
                    ParticipantRole.valueOf(data.getStringOr("role", "")), data.getIntOr("life", -1), data.getIntOr("sortie", -1)));
        } catch (IllegalArgumentException unreadable) { return Optional.empty(); }
    }

    /** Whose wording a copy speaks; a copy without a readable identity is treated as a human's. */
    private static Holder holder(ItemStack stack) { return identity(stack).map(Identity::holder).orElse(Holder.HUMAN); }

    public static void tick(MinecraftServer server) {
        var totems = INSTANCES.get(server);
        if (totems != null) totems.reconcile(server);
    }

    private void reconcile(MinecraftServer server) {
        var r = access.committed().orElse(null);
        for (var player : server.getPlayerList().getPlayers()) reproject(player, r);
    }

    /** Re-projects one player at once, e.g. after a refused transfer took the stack out of its slot. */
    public static void refresh(ServerPlayer player) {
        var totems = INSTANCES.get(player.level().getServer());
        if (totems != null) totems.reproject(player, totems.access.committed().orElse(null));
    }

    private void reproject(ServerPlayer player, RoundSnapshot r) {
        project(player, decision(player, r));
    }

    private Decision decision(ServerPlayer player, RoundSnapshot r) {
        var p = r == null ? null : r.participants().get(player.getUUID());
        boolean holds = p != null && (p.role() == ParticipantRole.HUMAN_ACTIVE || p.role() == ParticipantRole.MONSTER_LOBBY);
        return TotemProjection.decide(r, player.getUUID(), player.isSpectator(), access.competitionLocked(),
                holds && access.bodyReady(player, p), p == null ? 0 : pendingSaves.applyAsInt(p.id()));
    }

    /**
     * Whether the player's inventory shows an active human's committed balance right now ({@link State#PROJECT} for a
     * human): the one test of which human may take a dropped totem ({@link TotemDrops}), so pickup and holding agree.
     */
    public static boolean projectsHuman(ServerPlayer player) {
        var totems = INSTANCES.get(player.level().getServer());
        if (totems == null) return false;
        var decision = totems.decision(player, totems.access.committed().orElse(null));
        return decision.state() == State.PROJECT && decision.identity().holder() == Holder.HUMAN;
    }

    /**
     * The charges an active human carries into the world right now, for {@link TotemLuck} and {@link TotemLooting}: the
     * balance its inventory projects ({@link State#PROJECT} for a human), except that the competition lock does not
     * count, so a periodic checkpoint, which only freezes the copies in place, never blinks the luck off. 0 for a camp
     * monster, anyone outside the round and a body that is not this life's verified one.
     */
    public static int humanCharges(ServerPlayer player) {
        var totems = INSTANCES.get(player.level().getServer());
        if (totems == null) return 0;
        var r = totems.access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null || p.role() != ParticipantRole.HUMAN_ACTIVE) return 0;
        var decision = TotemProjection.decide(r, player.getUUID(), player.isSpectator(), false,
                totems.access.bodyReady(player, p), totems.pendingSaves.applyAsInt(p.id()));
        return decision.state() == State.PROJECT ? decision.charges() : 0;
    }

    /**
     * Converges every copy the player holds, including cursor and 2x2 grid, to the decision: exactly the balance as
     * the current identity's template; or, while frozen, the current identity's copies untouched and every other copy
     * gone; or nothing. A full inventory simply keeps fewer copies: the balance stays in the round snapshot.
     */
    static void project(ServerPlayer player, Decision decision) {
        var inventory = player.getInventory();
        var craft = player.inventoryMenu.getCraftSlots();
        var slots = List.of(
                new Slot(craft::getContainerSize, craft::getItem, (stack, i) -> craft.setItem(i, stack)),
                new Slot(() -> 1, i -> player.containerMenu.getCarried(), (stack, i) -> player.containerMenu.setCarried(stack)),
                new Slot(inventory::getContainerSize, i -> inventory.getItem(inventory.getContainerSize() - 1 - i),
                        (stack, i) -> inventory.setItem(inventory.getContainerSize() - 1 - i, stack)));
        boolean projecting = decision.state() == State.PROJECT;
        var template = projecting ? held(player.registryAccess(), decision.identity(), decision.charges(), 1,
                altarStay(player.level().getServer())) : ItemStack.EMPTY;
        int want = projecting ? Math.min(MAX_STACK, decision.charges()) : 0;
        int have = 0;
        for (var slot : slots) {
            for (int i = 0; i < slot.size().getAsInt(); i++) {
                var stack = slot.get().apply(i);
                if (!is(stack)) continue;
                if (decision.state() == State.FREEZE) {
                    if (!identity(stack).filter(decision.identity()::equals).isPresent()) slot.set().accept(ItemStack.EMPTY, i);
                    continue;
                }
                // Copies are kept first in the grid and cursor, then from the end of the inventory; surplus goes from its start.
                int keep = Math.min(stack.getCount(), want - have);
                if (keep <= 0) { slot.set().accept(ItemStack.EMPTY, i); continue; }
                // A holder change (human and camp monster) changes the template and so replaces every old copy.
                if (keep != stack.getCount() || !ItemStack.isSameItemSameComponents(stack, template)) {
                    slot.set().accept(template.copyWithCount(keep), i);
                }
                have += keep;
            }
        }
        if (have < want) inventory.add(template.copyWithCount(want - have));
        player.inventoryMenu.broadcastChanges();
    }
}
