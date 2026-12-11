package dev.rushorrot.lobby;

import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.MonsterWallet.GearMove;
import dev.rushorrot.core.round.MonsterWallet.GearPiece;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.Replies;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * The camp's locker (design 寄存柜): an ender chest that opens a native six-row chest of the clicking monster's own
 * stored vault gear. Neither side of the screen holds anything real: the chest shows the wallet's stored pieces and the
 * backpack its other ones ({@link CampKit}), both converging to the record. A piece the player drags or shift-clicks
 * across is committed as a store or a retrieval one at a time ({@link #holds}), and only then do both sides converge
 * again; a refused move is undone. The player's real ender chest inventory is never opened, read or written.
 */
public final class MonsterLocker {
    private static final Map<MinecraftServer, MonsterLocker> INSTANCES = new IdentityHashMap<>();
    /** How far from the locker its screen stays open: the native container reach, measured from the block's centre. */
    private static final double REACH = 8;
    private static final int SLOTS = MonsterWallet.LOCKER_SLOTS;
    static final String ONLY_MONSTERS = "寄存柜只对营地里待命的怪物开放";
    static final String ONLY_GEAR = "寄存柜只收宝库开出的装备";
    static final String FULL = "寄存柜满了";
    static final String BACKPACK_FULL = "背包满了";
    static final String CARRIED_FULL = "随身的宝库装备已满 " + MonsterWallet.MAX_CARRIED_GEAR + " 件";

    private final CampAccess access;
    /** Players whose move between the locker and the body is being committed. */
    private final Set<UUID> committing = new HashSet<>();
    /**
     * The moves a player made in a locker closed before they were committed, retrievals first: still committed one at
     * a time, so closing the screen never quietly undoes a store. Dropped when the player leaves the camp's projection.
     */
    private final Map<UUID, ArrayDeque<Queued>> queued = new HashMap<>();

    private record Queued(int serial, GearMove move) {}
    /** How many players each locker shows open, as its lid was last told. */
    private final Map<Lid, Integer> lids = new HashMap<>();

    private record Lid(ServerLevel level, BlockPos pos) {}

    private MonsterLocker(CampAccess access) { this.access = access; }

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, new MonsterLocker(access)); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Who may use the locker: a camp monster of a coin round that has chosen a role, any of the three. */
    private static boolean may(CampAccess access, ServerPlayer player, RoundSnapshot r, Participant p) {
        return p != null && MonsterCoins.enabled(r.rules()) && access.eligible(player) && p.wallet().roleChosen();
    }

    /** A main-hand right click on the locker at {@code pos}, already validated by the lobby router. */
    public static void use(ServerPlayer player, BlockPos pos) {
        var self = INSTANCES.get(player.level().getServer());
        if (self == null) return;
        var r = self.access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (!may(self.access, player, r, p)) { Notices.hint(player, ONLY_MONSTERS); return; }
        if (LobbyRuntime.revivalFirst(player, r, p)) return;
        // The vault's reward is still on its way to the backpack; or the moves made in the locker just closed are still
        // being committed, which the next ticks finish: a screen opened now would show the locker as it was.
        if (MonsterVaults.opening(player) || self.queued.containsKey(player.getUUID())) return;
        var level = player.level();
        var at = pos.immutable();
        player.openMenu(new SimpleMenuProvider((id, inventory, ignored) -> new Menu(id, inventory, level, at), Component.literal("寄存柜")));
        if (!(player.containerMenu instanceof Menu menu)) return;
        menu.converge(CampKit.stored(player, p));
        self.lid(level, at);
    }

    /** Keeps each open locker's lid open while somebody uses it, the native way. */
    public static void tick(MinecraftServer server) {
        var self = INSTANCES.get(server);
        if (self == null) return;
        var seen = new HashSet<>(self.lids.keySet());
        for (var player : server.getPlayerList().getPlayers())
            if (player.containerMenu instanceof Menu menu && !menu.closed) seen.add(new Lid(menu.level, menu.pos));
        for (var lid : seen) self.lid(lid.level, lid.pos);
        self.queued.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
    }

    /** The player left the camp's projection (a sortie, the round's end, a disconnect): what it queued is dropped. */
    static void forget(ServerPlayer player) {
        var self = INSTANCES.get(player.level().getServer());
        if (self != null) self.queued.remove(player.getUUID());
    }

    /**
     * The native ender chest's own lid and sounds (EnderChestBlockEntity's openers counter): the open sound when the
     * first viewer comes, the close sound when the last one leaves, and block event 1 with the viewer count, which every
     * client near it animates. The counter itself is not used: it rechecks its viewers against their real ender chest.
     */
    private void lid(ServerLevel level, BlockPos pos) {
        var key = new Lid(level, pos);
        int viewers = 0;
        for (var player : level.getServer().getPlayerList().getPlayers())
            if (player.containerMenu instanceof Menu menu && !menu.closed && menu.level == level && menu.pos.equals(pos)) viewers++;
        int was = lids.getOrDefault(key, 0);
        if (viewers == was) return;
        if (viewers == 0) lids.remove(key); else lids.put(key, viewers);
        if (!level.getBlockState(pos).is(Blocks.ENDER_CHEST)) return;
        if (was == 0 || viewers == 0) level.playSound(null, pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5,
                was == 0 ? SoundEvents.ENDER_CHEST_OPEN : SoundEvents.ENDER_CHEST_CLOSE, SoundSource.BLOCKS, .5f,
                level.getRandom().nextFloat() * .1f + .9f);
        level.blockEvent(pos, Blocks.ENDER_CHEST, 1, viewers);
    }

    /** The next move the open locker asks for; null when the locker and the body agree with the record. */
    private record Move(GearPiece piece, GearMove move, boolean roomless) {}

    private static Move plan(ServerPlayer player, Participant p, Menu menu) {
        var moves = moves(player, p, menu);
        return moves.isEmpty() ? null : moves.getFirst();
    }

    /** Every move the open locker asks for, retrievals first, each by the order of the pieces' serials. */
    private static List<Move> moves(ServerPlayer player, Participant p, Menu menu) {
        var inLocker = new HashSet<String>();
        for (int i = 0; i < SLOTS; i++) inLocker.add(CampKit.gearKey(menu.locker.getItem(i)));
        var held = new HashSet<String>();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) held.add(CampKit.gearKey(inventory.getItem(i)));
        String carried = CampKit.gearKey(menu.getCarried());
        held.add(carried);
        var retrievals = new ArrayList<Move>();
        var stores = new ArrayList<Move>();
        var gear = new ArrayList<>(p.wallet().gear());
        gear.sort(Comparator.comparingInt(GearPiece::serial));
        for (var piece : gear) {
            String key = CampKit.gearKey(piece.serial());
            boolean locked = inLocker.contains(key), mine = held.contains(key);
            // In neither place (or, impossibly, both): nothing the player chose, so the record shows it again.
            if (locked == mine) continue;
            if (mine && piece.stored()) {
                boolean onCursorOnly = key.equals(carried);
                for (int i = 0; i < inventory.getContainerSize() && onCursorOnly; i++) if (key.equals(CampKit.gearKey(inventory.getItem(i)))) onCursorOnly = false;
                retrievals.add(new Move(piece, GearMove.RETRIEVE, onCursorOnly && CampKit.backpackRoom(player) == 0));
            }
            if (locked && !piece.stored()) stores.add(new Move(piece, GearMove.STORE, false));
        }
        // Retrievals first, so swapping a piece into a full locker frees its slot before the other one takes it.
        retrievals.addAll(stores);
        return retrievals;
    }

    /**
     * Whether a move between the locker and the body is committing or still waits to: the record has not caught up with
     * where the player put a piece, so neither side may converge. Asks the session for the next move when it is free.
     * A stored piece taken onto the cursor with no room left in the backpack waits there, unrecorded: put back, it is
     * no move; still on the cursor when the screen closes, it returns to the locker.
     */
    static boolean holds(ServerPlayer player, RoundSnapshot r, Participant p) {
        var self = INSTANCES.get(player.level().getServer());
        if (self == null) return false;
        if (self.committing.contains(player.getUUID())) return true;
        if (self.drainQueue(player, r, p)) return true;
        if (!(player.containerMenu instanceof Menu menu) || !menu.stillValid(player)) return false;
        var move = plan(player, p, menu);
        if (move == null) { menu.toldFull = null; return false; }
        if (move.roomless) {
            String key = CampKit.gearKey(move.piece.serial());
            if (!key.equals(menu.toldFull)) { menu.toldFull = key; Notices.refuse(player, BACKPACK_FULL); }
            return true;
        }
        if (self.access.busy(p.id()) || self.access.session().mutationPending()) return true;
        self.committing.add(player.getUUID());
        self.access.session().requestGearMove(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                move.piece.serial(), move.move, reply -> {
                    self.committing.remove(player.getUUID());
                    // Another write got in first: the arrangement stays and the next tick asks again.
                    if (!reply.success() && reply.refusal() == Refusal.BUSY) return;
                    if (reply.success()) return;
                    // The screen may have closed meanwhile and queued this same move: it is refused with the rest.
                    self.queued.remove(player.getUUID());
                    Notices.refuse(player, self.refusal(player, reply, move.move));
                    CampKit.resync(player);
                });
        return true;
    }

    /**
     * Commits the next queued move of a closed locker; true while any is left. A refusal other than a busy session
     * tells why now that the screen is closed, drops the rest and shows everything as recorded.
     */
    private boolean drainQueue(ServerPlayer player, RoundSnapshot r, Participant p) {
        var queue = queued.get(player.getUUID());
        if (queue == null) return false;
        // Whatever the record already agrees with, or no longer has, is done.
        while (!queue.isEmpty()) {
            var head = queue.peekFirst();
            var piece = p.wallet().gear().stream().filter(g -> g.serial() == head.serial()).findFirst().orElse(null);
            if (piece != null && piece.stored() != (head.move() == GearMove.STORE)) break;
            queue.pollFirst();
        }
        if (queue.isEmpty()) { queued.remove(player.getUUID()); return false; }
        if (access.busy(p.id()) || access.session().mutationPending()) return true;
        var head = queue.peekFirst();
        committing.add(player.getUUID());
        access.session().requestGearMove(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                head.serial(), head.move(), reply -> {
                    committing.remove(player.getUUID());
                    // Success: the record now agrees and the head is dropped next tick. Busy: asked again next tick.
                    if (reply.success() || reply.refusal() == Refusal.BUSY) return;
                    queued.remove(player.getUUID());
                    Notices.refuse(player, refusal(player, reply, head.move()));
                    CampKit.resync(player);
                });
        return true;
    }

    /**
     * Why a locker move was refused. The wallet's own limits are told as what they are, judged from the record itself
     * rather than from the engine's wording, which is never shown.
     */
    private String refusal(ServerPlayer player, dev.rushorrot.round.RoundSession.Reply reply, GearMove move) {
        var p = access.committed().map(r -> r.participants().get(player.getUUID())).orElse(null);
        if (reply.refusal() == Refusal.REJECTED && p != null) {
            if (move == GearMove.RETRIEVE && p.wallet().carriedGear() >= MonsterWallet.MAX_CARRIED_GEAR) return carriedFull(p.wallet());
            if (move == GearMove.STORE && p.wallet().gear().stream().filter(GearPiece::stored).count() >= SLOTS) return FULL;
        }
        return Replies.text(reply, move == GearMove.STORE ? "没能存进寄存柜" : "没能从寄存柜取出");
    }

    /** {@link #CARRIED_FULL}, telling apart the share a parked body set out with, which the locker cannot take. */
    static String carriedFull(MonsterWallet wallet) {
        return wallet.parkedGear() == 0 ? CARRIED_FULL : CARRIED_FULL + "（暂存的出击身体里带着 " + wallet.parkedGear() + " 件）";
    }


    /** {@link #holds} without asking anything: whether a re-projection now would undo the player's arrangement. */
    static boolean pending(ServerPlayer player, Participant p) {
        var self = INSTANCES.get(player.level().getServer());
        if (self == null) return false;
        if (self.committing.contains(player.getUUID()) || self.queued.containsKey(player.getUUID())) return true;
        return player.containerMenu instanceof Menu menu && menu.stillValid(player) && plan(player, p, menu) != null;
    }

    /**
     * The open locker shows the stored pieces again, after the body has converged; the backpack below it is sent too,
     * since the body's own inventory screen is not the one open.
     */
    static void converge(ServerPlayer player, Participant p) {
        if (!(player.containerMenu instanceof Menu menu) || menu.closed) return;
        menu.converge(CampKit.stored(player, p));
        menu.broadcastChanges();
    }

    /**
     * The native six-row chest of the locker: its 54 slots take only projected vault pieces; the player's backpack and
     * hotbar below behave natively for the camp's projections and revival totems, while anything real there (a history
     * book, an honour rocket) stays put, so only those ever reach the cursor. Nothing is thrown from it, and nothing on
     * its cursor ever falls to the ground.
     */
    public static final class Menu extends AbstractContainerMenu implements GuardedMenu {
        private final SimpleContainer locker = new SimpleContainer(SLOTS);
        private final ServerLevel level;
        private final BlockPos pos;
        private boolean closed;
        /** The stored piece last told that the backpack has no room for it, so it is told once. */
        private String toldFull;

        Menu(int containerId, Inventory inventory, ServerLevel level, BlockPos pos) {
            super(MenuType.GENERIC_9x6, containerId);
            this.level = level; this.pos = pos;
            for (int row = 0; row < 6; row++) for (int column = 0; column < 9; column++) {
                addSlot(new Slot(locker, column + row * 9, 8 + column * 18, 18 + row * 18) {
                    @Override public boolean mayPlace(ItemStack stack) { return CampKit.isGear(stack); }
                });
            }
            // AbstractContainerMenu#addStandardInventorySlots' layout: the backpack rows, then the hotbar.
            int top = 18 + 6 * 18 + 13;
            for (int row = 0; row < 3; row++) for (int column = 0; column < 9; column++)
                addSlot(new Backpack(inventory, column + (row + 1) * 9, 8 + column * 18, top + row * 18));
            for (int column = 0; column < 9; column++) addSlot(new Backpack(inventory, column, 8 + column * 18, top + 58));
        }

        /**
         * A backpack or hotbar slot under the locker. A real stack there never comes onto the cursor: closing the screen
         * would otherwise hand it to the native drop of a full backpack, onto the camp's floor. Every click that takes a
         * stack from a slot (a click, a shift click, a number key onto a filled slot, a double click gathering stacks)
         * asks {@link #mayPickup} first; a number key may still swap two backpack slots, which never touches the cursor.
         */
        private static final class Backpack extends Slot {
            Backpack(Inventory inventory, int index, int x, int y) { super(inventory, index, x, y); }

            @Override public boolean mayPickup(Player player) {
                var stack = getItem();
                return stack.isEmpty() || CampKit.is(stack) || dev.rushorrot.revival.RevivalTotems.is(stack);
            }
        }

        /** The piece in locker slot {@code slot}, for tests and the projection. */
        public ItemStack lockerItem(int slot) { return locker.getItem(slot); }

        /** Keeps each wanted piece where the player put it, removes any other, and adds the missing ones in order. */
        void converge(Map<String, ItemStack> wanted) {
            var seen = new HashSet<String>();
            boolean changed = false;
            for (int i = 0; i < SLOTS; i++) {
                var stack = locker.getItem(i);
                if (stack.isEmpty()) continue;
                String key = CampKit.gearKey(stack);
                var want = wanted.get(key);
                if (want == null || !seen.add(key)) { locker.setItem(i, ItemStack.EMPTY); changed = true; }
                // The same piece, described for the current role.
                else if (!ItemStack.isSameItemSameComponents(stack, want)) { locker.setItem(i, want.copy()); changed = true; }
            }
            for (var entry : wanted.entrySet()) {
                if (seen.contains(entry.getKey())) continue;
                int free = -1;
                for (int i = 0; i < SLOTS && free < 0; i++) if (locker.getItem(i).isEmpty()) free = i;
                if (free < 0) break;
                locker.setItem(free, entry.getValue().copy());
                changed = true;
            }
            if (changed) broadcastChanges();
        }

        @Override public boolean stillValid(Player player) {
            if (closed || !(player instanceof ServerPlayer server)) return false;
            var self = INSTANCES.get(server.level().getServer());
            var r = self == null ? null : self.access.committed().orElse(null);
            var p = r == null ? null : r.participants().get(server.getUUID());
            return r != null && may(self.access, server, r, p) && server.level() == level && LobbyWorld.isLobby(level)
                    && level.getBlockState(pos).is(Blocks.ENDER_CHEST)
                    && server.position().distanceToSqr(Vec3.atCenterOf(pos)) <= REACH * REACH;
        }

        @Override public void clicked(int slot, int button, ContainerInput input, Player player) {
            if (!(player instanceof ServerPlayer server) || !stillValid(server)
                    // Nothing leaves the screen for the ground, and nothing is conjured.
                    || input == ContainerInput.THROW || input == ContainerInput.CLONE
                    || slot == SLOT_CLICKED_OUTSIDE && input != ContainerInput.QUICK_CRAFT) {
                sendAllDataToRemote();
                return;
            }
            explain(server, slot, button, input);
            super.clicked(slot, button, input, player);
        }

        /** Tells why a click the locker turns down does nothing, before vanilla quietly ignores it. */
        private void explain(ServerPlayer player, int slot, int button, ContainerInput input) {
            if (slot < 0 || slot >= slots.size()) return;
            boolean inLocker = slot < SLOTS;
            var carried = getCarried();
            var clicked = slots.get(slot).getItem();
            String reason = switch (input) {
                case PICKUP, QUICK_CRAFT -> inLocker && !carried.isEmpty() && !CampKit.isGear(carried) ? ONLY_GEAR : null;
                case SWAP -> {
                    var source = button == 40 ? player.getInventory().getItem(Inventory.SLOT_OFFHAND)
                            : button >= 0 && button < 9 ? player.getInventory().getItem(button) : ItemStack.EMPTY;
                    yield inLocker && !source.isEmpty() && !CampKit.isGear(source) ? ONLY_GEAR : null;
                }
                case QUICK_MOVE -> {
                    if (clicked.isEmpty()) yield null;
                    if (!inLocker) yield !CampKit.isGear(clicked) ? ONLY_GEAR : free(0, SLOTS) ? null : FULL;
                    yield free(SLOTS, slots.size()) ? null : BACKPACK_FULL;
                }
                default -> null;
            };
            if (reason != null) Notices.refuse(player, reason);
        }

        /**
         * Whatever the player moved here that is not committed yet is queued before the screen's contents go, so it is
         * still recorded; a stored piece left on the cursor with no room for it is no move and stays stored. A body that
         * is leaving (a disconnect) queues nothing: the record stands.
         */
        private void queue(ServerPlayer player) {
            var self = INSTANCES.get(player.level().getServer());
            if (self == null || player.hasDisconnected() || player.isRemoved()) return;
            var r = self.access.committed().orElse(null);
            var p = r == null ? null : r.participants().get(player.getUUID());
            if (!may(self.access, player, r, p)) return;
            var moves = new ArrayDeque<Queued>();
            for (var move : moves(player, p, this)) if (!move.roomless()) moves.add(new Queued(move.piece().serial(), move.move()));
            if (!moves.isEmpty()) self.queued.put(player.getUUID(), moves);
        }

        private boolean free(int from, int to) {
            for (int i = from; i < to; i++) if (!slots.get(i).hasItem()) return true;
            return false;
        }

        /** {@code ChestMenu}'s own shift click: the locker's slots only ever take what {@link Slot#mayPlace} lets in. */
        @Override public ItemStack quickMoveStack(Player player, int index) {
            var slot = slots.get(index);
            if (!slot.hasItem()) return ItemStack.EMPTY;
            var stack = slot.getItem();
            var moved = stack.copy();
            if (index < SLOTS ? !moveItemStackTo(stack, SLOTS, slots.size(), true) : !moveItemStackTo(stack, 0, SLOTS, false))
                return ItemStack.EMPTY;
            if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY); else slot.setChanged();
            return moved;
        }

        /**
         * A projection (a revival totem among them) on the cursor goes back into the backpack, or, without room or without a body to hold it, is
         * simply dropped from view: the record shows it again wherever it belongs. Nothing falls to the ground.
         */
        @Override public void removed(Player player) {
            closed = true;
            var carried = getCarried();
            // Everything a camp body holds is a projection, a revival totem included; none is ever dropped.
            if ((CampKit.is(carried) || dev.rushorrot.revival.RevivalTotems.is(carried)) && player instanceof ServerPlayer server) {
                setCarried(ItemStack.EMPTY);
                if (!server.hasDisconnected() && !server.isRemoved()) server.getInventory().add(carried);
            }
            if (player instanceof ServerPlayer server) queue(server);
            super.removed(player);
            locker.clearContent();
            var self = player instanceof ServerPlayer server ? INSTANCES.get(server.level().getServer()) : null;
            if (self != null) self.lid(level, pos);
        }
    }
}
