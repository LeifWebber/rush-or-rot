package dev.hardrush.lobby;

import dev.hardrush.celebration.CelebrationKit;
import dev.hardrush.core.record.HonourRoll;
import dev.hardrush.notice.ItemText;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.protection.mixin.FireworkRocketAccessor;
import dev.hardrush.world.LobbyWorld;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;

/**
 * The winners' honours in camp (issue #130): every past winner wears a real elytra in the chest slot and may glide;
 * the reigning champion and the fastest-clear record holders also hold a firework rocket that never runs out, one
 * colour after another. Both exist only on a {@link PlayerProfiles#campHonourBody camp honour body} (a camp human, a
 * camp monster in the courtyard, a builder in its workshop draft): they converge to the {@link CampHonourRoll} every
 * tick, and are taken back on every path out of that body ({@link #strip}), so they can never reach a round. Neither
 * is a real possession: no rule reads them, and nothing they do in camp can hurt.
 *
 * <p>On a camp monster the elytra takes the chest slot from the vault piece worn there, which waits in the backpack
 * and is still what the next deployment wears ({@link CampKit} reads the wallet, and lets the elytra stand in).
 *
 * <p>The celebration's elytra and rockets ({@link CelebrationKit}) that a winner brings back to camp are cleared there
 * too; the honours take their place.
 */
public final class CampHonours {
    private static final String KEY = "hardrush_honour";
    private static final String ELYTRA = "elytra", ROCKET = "rocket";
    static final String ELYTRA_USAGE = "赢过 HardRush 的人才有，只在营地里能飞";
    static final String ROCKET_USAGE = "用不完，只在营地里能放";
    private static final int CHEST = EquipmentSlot.CHEST.getIndex(Inventory.INVENTORY_SIZE);
    /** The colours a player's rockets take in turn, one per refill. */
    private static final List<DyeColor> PALETTE = List.of(DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.LIME,
            DyeColor.LIGHT_BLUE, DyeColor.BLUE, DyeColor.PURPLE, DyeColor.MAGENTA, DyeColor.PINK, DyeColor.WHITE);
    /** How often the worlds outside the camp are searched for a stray honour on the ground or in flight. */
    private static final int SWEEP_TICKS = 20;
    /** The palette index of each player's next rocket. */
    private static final Map<UUID, Integer> NEXT_COLOUR = new HashMap<>();
    /** Where each player's rocket last was: a refill goes back to that slot while it is free. */
    private static final Map<UUID, Integer> ROCKET_SLOT = new HashMap<>();
    /** The server tick of each player's last refill after a use: one per tick, so a flood of uses cannot flood the camp. */
    private static final Map<UUID, Integer> REFILLED = new HashMap<>();
    /** The block click each body's honour rocket last answered; both network guards see the same packet. */
    private static final Map<ServerPlayer, Object> CLICKS = new WeakHashMap<>();

    private CampHonours() {}

    // ---- Items ------------------------------------------------------------------------------------------------

    /** Unbreakable, so it never wears and the native client never refuses to glide on its last point. */
    public static ItemStack elytra() {
        var stack = new ItemStack(Items.ELYTRA);
        mark(stack, ELYTRA);
        stack.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        ItemText.name(stack, "胜者鞘翅");
        ItemText.lore(stack, ELYTRA_USAGE);
        return stack;
    }

    /** One rocket of the shortest flight with a burst of {@code colour}, as boosting a glider natively wants. */
    public static ItemStack rocket(DyeColor colour) {
        var stack = new ItemStack(Items.FIREWORK_ROCKET);
        mark(stack, ROCKET);
        stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of(new FireworkExplosion(
                FireworkExplosion.Shape.SMALL_BALL, IntList.of(colour.getFireworkColor()), IntList.of(), true, false))));
        ItemText.name(stack, "冠军烟花");
        ItemText.lore(stack, ROCKET_USAGE);
        return stack;
    }

    private static void mark(ItemStack stack, String kind) {
        var data = new CompoundTag(); data.putString(KEY, kind);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
    }

    private static String kind(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getStringOr(KEY, "");
    }

    /** Any honour: the winner's elytra or the champion's rocket. */
    public static boolean is(ItemStack stack) {
        return (stack.is(Items.ELYTRA) || stack.is(Items.FIREWORK_ROCKET)) && !kind(stack).isEmpty();
    }
    public static boolean isElytra(ItemStack stack) { return stack.is(Items.ELYTRA) && ELYTRA.equals(kind(stack)); }
    public static boolean isRocket(ItemStack stack) { return stack.is(Items.FIREWORK_ROCKET) && ROCKET.equals(kind(stack)); }

    /** The honour's usage, on the action bar while held; also the first line of its description. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        return isElytra(stack) ? Optional.of(ELYTRA_USAGE) : isRocket(stack) ? Optional.of(ROCKET_USAGE) : Optional.empty();
    }

    /** Where honours exist: the camp and the workshop drafts. */
    private static boolean honourLevel(ServerLevel level) {
        return LobbyWorld.isLobby(level) || dev.hardrush.world.LobbyDimension.isWorkshop(level);
    }

    /** A rocket fired from an honour, still flying in camp or in a workshop draft. */
    public static boolean campRocket(Entity entity) {
        return entity instanceof FireworkRocketEntity rocket && rocket.level() instanceof ServerLevel level
                && honourLevel(level) && isRocket(rocket.getItem());
    }

    /** Whether the rocket rides a glider (the native boost) rather than flying on its own. */
    public static boolean attached(FireworkRocketEntity rocket) {
        return rocket.getEntityData().get(FireworkRocketAccessor.hardrush$attachedTarget()).isPresent();
    }

    // ---- Convergence ------------------------------------------------------------------------------------------

    /** Every body to exactly what its standing gives it where it stands, then the strays. Server thread, every tick. */
    public static void tick(MinecraftServer server) {
        var roll = CampHonourRoll.of(server);
        for (var player : server.getPlayerList().getPlayers()) converge(player, roll);
        sweep(server);
    }

    /** What this body may carry right now: elytra, rocket, both or neither. */
    private record Wants(boolean elytra, boolean rocket) {
        static final Wants NONE = new Wants(false, false);
    }

    private static Wants wants(ServerPlayer player, HonourRoll roll) {
        if (!player.isAlive() || !PlayerProfiles.campHonourBody(player)) return Wants.NONE;
        return roll.honour(player.getUUID()).map(honour -> new Wants(honour.elytra(), honour.rockets())).orElse(Wants.NONE);
    }

    private static void converge(ServerPlayer player, HonourRoll roll) {
        var wants = wants(player, roll);
        boolean camp = LobbyWorld.isLobby(player.level());
        var inventory = player.getInventory();
        boolean changed = false, rocketKept = false;
        // One elytra on the chest and one rocket in the off hand or on the hotbar; every other honour goes, and in camp
        // so does every celebration item.
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (stack.isEmpty() || !stray(stack, camp) && !is(stack)) continue;
            if (isElytra(stack) && wants.elytra && slot == CHEST) continue;
            if (isRocket(stack) && wants.rocket && !rocketKept && (slot == Inventory.SLOT_OFFHAND || Inventory.isHotbarSlot(slot))) {
                rocketKept = true;
                ROCKET_SLOT.put(player.getUUID(), slot);
                if (stack.getCount() != 1) { stack.setCount(1); changed = true; }
                continue;
            }
            inventory.setItem(slot, ItemStack.EMPTY);
            changed = true;
        }
        changed |= clearOutside(player, camp);
        // A vault piece a camp monster has just put on stays until the wallet records the choice (CampKit).
        if (wants.elytra && !isElytra(player.getItemBySlot(EquipmentSlot.CHEST)) && !CampKit.choosing(player, EquipmentSlot.CHEST)) {
            // The player's own chest piece moves into the backpack; without room for it, no elytra this tick.
            var worn = player.getItemBySlot(EquipmentSlot.CHEST);
            int free = worn.isEmpty() ? -1 : inventory.getFreeSlot();
            if (worn.isEmpty() || free >= 0) {
                if (free >= 0) inventory.setItem(free, worn);
                player.setItemSlot(EquipmentSlot.CHEST, elytra());
                changed = true;
            }
        }
        if (wants.rocket && !rocketKept) {
            int slot = rocketSlot(player);
            if (slot >= 0) {
                inventory.setItem(slot, rocket(nextColour(player)));
                ROCKET_SLOT.put(player.getUUID(), slot);
                changed = true;
            }
        }
        if (changed) {
            player.inventoryMenu.broadcastChanges();
            if (player.containerMenu != player.inventoryMenu) player.containerMenu.broadcastChanges();
        }
    }

    /** A celebration item in camp: the honours stand in for it there. */
    private static boolean stray(ItemStack stack, boolean camp) { return camp && CelebrationKit.is(stack); }

    /**
     * Clears the cursor, the 2x2 crafting grid, the ender chest and any open container of honours (and, in camp, of
     * celebration items): no honour is ever kept there.
     */
    private static boolean clearOutside(ServerPlayer player, boolean camp) {
        boolean changed = false;
        for (var menu : List.of(player.inventoryMenu, player.containerMenu)) {
            var carried = menu.getCarried();
            if (is(carried) || stray(carried, camp)) { menu.setCarried(ItemStack.EMPTY); changed = true; }
        }
        changed |= clear(player.inventoryMenu.getCraftSlots(), camp);
        changed |= clear(player.getEnderChestInventory(), camp);
        var menu = player.containerMenu;
        if (menu != player.inventoryMenu) for (var slot : menu.slots) {
            if (slot.container == player.getInventory()) continue;
            var stack = slot.getItem();
            if (is(stack) || stray(stack, camp)) { slot.set(ItemStack.EMPTY); changed = true; }
        }
        return changed;
    }

    private static boolean clear(Container container, boolean camp) {
        boolean changed = false;
        for (int i = 0; i < container.getContainerSize(); i++) {
            var stack = container.getItem(i);
            if (is(stack) || stray(stack, camp)) { container.setItem(i, ItemStack.EMPTY); changed = true; }
        }
        return changed;
    }

    /** Where a new rocket goes: back where the last one was, else the off hand, else a free hotbar slot; -1 for none. */
    private static int rocketSlot(ServerPlayer player) {
        var inventory = player.getInventory();
        var last = ROCKET_SLOT.get(player.getUUID());
        if (last != null && inventory.getItem(last).isEmpty()) return last;
        if (inventory.getItem(Inventory.SLOT_OFFHAND).isEmpty()) return Inventory.SLOT_OFFHAND;
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            // The workshop table's own slot stays free for it.
            if (slot != dev.hardrush.lobby.workshop.WorkshopTable.SLOT && inventory.getItem(slot).isEmpty()) return slot;
        }
        return -1;
    }

    private static DyeColor nextColour(ServerPlayer player) {
        int index = NEXT_COLOUR.getOrDefault(player.getUUID(), 0);
        NEXT_COLOUR.put(player.getUUID(), (index + 1) % PALETTE.size());
        return PALETTE.get(index);
    }

    /**
     * The safety net: an honour on the ground anywhere, and a rocket flying outside camp and the workshops or for anyone
     * who is no longer a camp honour body, is removed. The camp every tick, the other worlds once a second.
     */
    private static void sweep(MinecraftServer server) {
        boolean wide = server.getTickCount() % SWEEP_TICKS == 0;
        for (var level : server.getAllLevels()) {
            boolean camp = LobbyWorld.isLobby(level);
            if (!camp && !wide) continue;
            for (var item : level.getEntities(EntityTypeTest.forClass(ItemEntity.class), item -> is(item.getItem()))) item.discard();
            for (var rocket : level.getEntities(EntityTypeTest.forClass(FireworkRocketEntity.class), rocket -> isRocket(rocket.getItem())
                    && !(honourLevel(level) && rocket.getOwner() instanceof ServerPlayer owner && owner.level() == level
                        && PlayerProfiles.campHonourBody(owner)))) rocket.discard();
        }
    }

    /**
     * Takes every honour off the body and out of its reach (backpack, armour, off hand, cursor, crafting grid, ender
     * chest, an open container), and removes the rockets it has flying in camp. Every way out of a camp honour body
     * calls this before the body goes; standing in camp again gives them back on the next tick.
     */
    public static void strip(ServerPlayer player) {
        var inventory = player.getInventory();
        boolean changed = false;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (is(inventory.getItem(slot))) { inventory.setItem(slot, ItemStack.EMPTY); changed = true; }
        }
        changed |= clearOutside(player, false);
        if (changed && player.connection != null) player.inventoryMenu.broadcastChanges();
        discardRockets(player);
    }

    /** Removes the honour rockets {@code player} launched or rides in camp; a rocket's burst must never follow it out. */
    public static void discardRockets(ServerPlayer player) {
        var server = player.level().getServer();
        for (var level : server.getAllLevels()) {
            if (!honourLevel(level)) continue;
            for (var rocket : level.getEntities(EntityTypeTest.forClass(FireworkRocketEntity.class), rocket -> isRocket(rocket.getItem())
                    && (rocket.getOwner() == player || rocket.getEntityData().get(FireworkRocketAccessor.hardrush$attachedTarget())
                        .orElse(-1) == player.getId()))) rocket.discard();
        }
    }

    // ---- Use (server thread, both network guards) ---------------------------------------------------------------

    private static boolean mayLaunch(ServerPlayer player) {
        return PlayerProfiles.canMoveInLobby(player) && wants(player, CampHonourRoll.of(player.level().getServer())).rocket;
    }

    /** This body's chest slot belongs to the honour elytra, whatever it holds this tick. */
    static boolean wearsElytra(ServerPlayer player) {
        return wants(player, CampHonourRoll.of(player.level().getServer())).elytra;
    }

    /** A sealed camp body wearing its honour elytra may start gliding; nothing else about the camp's sealing changes. */
    public static boolean mayGlide(ServerPlayer player) {
        return isElytra(player.getItemBySlot(EquipmentSlot.CHEST)) && PlayerProfiles.canMoveInLobby(player)
                && wants(player, CampHonourRoll.of(player.level().getServer())).elytra;
    }

    /** A right click in the air with the honour rocket while gliding: let through to the native boost. */
    public static boolean launches(ServerPlayer player, InteractionHand hand) {
        return isRocket(player.getItemInHand(hand)) && player.isFallFlying() && mayLaunch(player);
    }

    /**
     * After any item use: a rocket just spent is replaced in the same tick, so the hand is never seen empty. Only once
     * a tick: a client sending use after use finds the hand empty until the next tick's convergence, so it launches at
     * most a few rockets a tick however many packets it sends.
     */
    public static void used(ServerPlayer player) {
        if (!PlayerProfiles.campHonourBody(player)) return;
        int now = player.level().getServer().getTickCount();
        if (Integer.valueOf(now).equals(REFILLED.put(player.getUUID(), now))) return;
        converge(player, CampHonourRoll.of(player.level().getServer()));
    }

    /**
     * A right click on a block with the honour rocket in that hand. Gliding, the click does nothing here (the client
     * follows it with a use in the air, which boosts); standing, the rocket goes up from the clicked face as the native
     * {@code FireworkRocketItem.useOn} launches it, without the native placement rules adventure mode would refuse.
     * True when the click was the rocket's: it never reaches vanilla, and is answered once for both guards.
     */
    public static boolean useItemOn(ServerPlayer player, ServerboundUseItemOnPacket packet) {
        var hand = packet.hand();
        var stack = player.getItemInHand(hand);
        if (!isRocket(stack)) return false;
        // A builder is no sealed body: its click goes on to vanilla, which launches the rocket natively.
        if (PlayerProfiles.building(player)) return false;
        if (CLICKS.get(player) == packet) return true;
        CLICKS.put(player, packet);
        var hit = packet.hitResult();
        var pos = hit.getBlockPos();
        player.connection.ackBlockChangesUpTo(packet.sequence());
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), pos));
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), pos.relative(hit.getDirection())));
        if (player.isFallFlying() || !mayLaunch(player) || !LobbyWorld.isLobby(player.level())) return true;
        // The native reach and hit checks of handleUseItemOn.
        var at = hit.getLocation();
        var offset = at.subtract(Vec3.atCenterOf(pos));
        if (!player.isWithinBlockInteractionRange(pos, 1.0) || !Double.isFinite(at.lengthSqr())
                || Math.abs(offset.x) >= 1.0000001 || Math.abs(offset.y) >= 1.0000001 || Math.abs(offset.z) >= 1.0000001) return true;
        var face = hit.getDirection();
        var level = player.level();
        var swing = stack.getInteractAnimation();
        Projectile.spawnProjectile(new FireworkRocketEntity(level, player, at.x + face.getStepX() * 0.15,
                at.y + face.getStepY() * 0.15, at.z + face.getStepZ() * 0.15, stack), level, stack);
        player.setItemInHand(hand, ItemStack.EMPTY);
        player.swing(hand, swing, true);
        used(player);
        return true;
    }
}
