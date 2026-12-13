package dev.rushorrot.lobby;

import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.MonsterWallet.GearMove;
import dev.rushorrot.core.round.MonsterWallet.GearPiece;
import dev.rushorrot.core.round.MonsterWallet.GoodsMove;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.ShopOffer;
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
 * The camp's locker (design 寄存柜, 流浪商人与绿宝石 5): an ender chest that opens a native six-row chest of the clicking
 * monster's own stored vault gear, sortie goods and keys. Neither side of the screen holds anything real: the chest shows
 * the wallet's stored pieces and goods and the backpack the rest ({@link CampKit}), both converging to the record. What
 * the player drags or shift-clicks across is committed as a store or a retrieval one move at a time ({@link #holds}),
 * and only then do both sides converge again; a refused move is undone. A vault piece moves by its key; goods move by
 * how many items of a kind changed sides ({@link LockerStacks}). The player's real ender chest inventory is never
 * opened, read or written.
 */
public final class MonsterLocker {
    private static final Map<MinecraftServer, MonsterLocker> INSTANCES = new IdentityHashMap<>();
    /** How far from the locker its screen stays open: the native container reach, measured from the block's centre. */
    private static final double REACH = 8;
    private static final int SLOTS = MonsterWallet.LOCKER_SLOTS;
    static final String ONLY_MONSTERS = "寄存柜只对营地里待命的怪物开放";
    static final String ONLY_STORABLE = "寄存柜只收宝库装备、出击物资和钥匙";
    static final String FULL = "寄存柜满了";
    static final String BACKPACK_FULL = "背包满了";
    static final String CARRIED_FULL = "随身的宝库装备已满 " + MonsterWallet.MAX_CARRIED_GEAR + " 件";

    private final CampAccess access;
    /** Players whose move between the locker and the body is being committed. */
    /** The move each player has committing now: asked of the session, not yet in the record. */
    private final Map<UUID, Move> committing = new HashMap<>();
    /**
     * The moves a player made in a locker closed before they were committed, retrievals first: still committed one at
     * a time, so closing the screen never quietly undoes a store. Dropped when the player leaves the camp's projection.
     */
    private final Map<UUID, ArrayDeque<Move>> queued = new HashMap<>();

    /** How many players each locker shows open, as its lid was last told. */
    private final Map<Lid, Integer> lids = new HashMap<>();

    private record Lid(ServerLevel level, BlockPos pos) {}

    private MonsterLocker(CampAccess access) { this.access = access; }

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, new MonsterLocker(access)); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Who may use the locker: a camp monster that has chosen a role, any of the three. */
    private static boolean may(CampAccess access, ServerPlayer player, RoundSnapshot r, Participant p) {
        return p != null && access.eligible(player) && p.wallet().roleChosen();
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
        menu.converge(CampKit.stored(player, r.rules(), p));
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

    /**
     * One move the open locker asks for. {@code roomless}: taken out onto the cursor with no room left in the backpack,
     * so it waits there unrecorded.
     */
    private sealed interface Move {
        boolean store();
        boolean roomless();
    }

    private record GearShift(GearPiece piece, GearMove move, boolean roomless) implements Move {
        public boolean store() { return move == GearMove.STORE; }
    }

    /** {@code count} of {@code offer} moved; or, with a {@code refusal}, items that are no whole number of pieces. */
    private record GoodsShift(ShopOffer offer, int count, GoodsMove move, boolean roomless, String refusal) implements Move {
        public boolean store() { return move == GoodsMove.STORE; }
    }

    /** The next move the open locker asks for; null when the locker and the body agree with the record. */
    private static Move plan(ServerPlayer player, RoundSnapshot r, Participant p, Menu menu) {
        var moves = moves(player, r, p, p.wallet(), menu);
        return moves.isEmpty() ? null : moves.getFirst();
    }

    /**
     * Every move the open locker asks for beyond {@code wallet}, retrievals first: the vault pieces by the order of their
     * serials, then the goods by the order of the shelf. {@code wallet} is {@code p}'s record, or what it becomes once a
     * move still committing lands ({@link #landed}).
     */
    private static List<Move> moves(ServerPlayer player, RoundSnapshot r, Participant p, MonsterWallet wallet, Menu menu) {
        var inLocker = new HashSet<String>();
        for (int i = 0; i < SLOTS; i++) inLocker.add(CampKit.gearKey(menu.locker.getItem(i)));
        var held = new HashSet<String>();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) held.add(CampKit.gearKey(inventory.getItem(i)));
        String carried = CampKit.gearKey(menu.getCarried());
        held.add(carried);
        var retrievals = new ArrayList<Move>();
        var stores = new ArrayList<Move>();
        var gear = new ArrayList<>(wallet.gear());
        gear.sort(Comparator.comparingInt(GearPiece::serial));
        for (var piece : gear) {
            String key = CampKit.gearKey(piece.serial());
            boolean locked = inLocker.contains(key), mine = held.contains(key);
            // In neither place (or, impossibly, both): nothing the player chose, so the record shows it again.
            if (locked == mine) continue;
            if (mine && piece.stored()) {
                boolean onCursorOnly = key.equals(carried);
                for (int i = 0; i < inventory.getContainerSize() && onCursorOnly; i++) if (key.equals(CampKit.gearKey(inventory.getItem(i)))) onCursorOnly = false;
                retrievals.add(new GearShift(piece, GearMove.RETRIEVE, onCursorOnly && CampKit.backpackRoom(player) == 0));
            }
            if (locked && !piece.stored()) stores.add(new GearShift(piece, GearMove.STORE, false));
        }
        goodsMoves(player, r, p, wallet, menu, retrievals, stores);
        // Retrievals first, so swapping a piece into a full locker frees its slot before the other one takes it.
        retrievals.addAll(stores);
        return retrievals;
    }

    /**
     * The goods moves: for each kind, how many items the locker holds beyond or short of what the record shows there.
     * Counted only where the items add up to what the record shows in both places, so nothing that merely has not
     * converged yet (a bottle standing for more after a move) is taken for a move.
     */
    private static void goodsMoves(ServerPlayer player, RoundSnapshot r, Participant p, MonsterWallet wallet, Menu menu,
                                   List<Move> retrievals, List<Move> stores) {
        var inLocker = new HashMap<ShopOffer, Integer>();
        for (int i = 0; i < SLOTS; i++) countGoods(inLocker, menu.locker.getItem(i));
        var inBackpack = new HashMap<ShopOffer, Integer>();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) countGoods(inBackpack, inventory.getItem(i));
        var onCursor = new HashMap<ShopOffer, Integer>();
        countGoods(onCursor, menu.getCarried());
        for (var offer : ShopOffer.values()) {
            if (!offer.storable()) continue;
            int stored = wallet.stored(offer), ordered = wallet.ordered(offer);
            int locker = inLocker.getOrDefault(offer, 0), backpack = inBackpack.getOrDefault(offer, 0);
            int cursor = onCursor.getOrDefault(offer, 0);
            if (stored == 0 && ordered == 0 && locker + backpack + cursor == 0) continue;
            var shown = CampKit.stacks(offer, r.rules(), p.monsterRole());
            int lockerShown = shown.items(stored), backpackShown = shown.items(ordered);
            if (locker + backpack + cursor != lockerShown + backpackShown || locker == lockerShown) continue;
            if (locker > lockerShown) {
                var moved = shown.moved(ordered, locker - lockerShown);
                stores.add(new GoodsShift(offer, moved.pieces(), GoodsMove.STORE, false, moved.refusal()));
            } else {
                var moved = shown.moved(stored, lockerShown - locker);
                // None of it reached the backpack: it waits on the cursor, as a vault piece does.
                boolean roomless = backpack <= backpackShown && CampKit.backpackRoom(player) == 0;
                retrievals.add(new GoodsShift(offer, moved.pieces(), GoodsMove.RETRIEVE, roomless, moved.refusal()));
            }
        }
    }

    /**
     * {@code wallet} once {@code move} has landed in the record. A move the wallet would refuse leaves it as it is: its
     * refusal drops whatever was queued behind it and shows everything as recorded.
     */
    private static MonsterWallet landed(MonsterWallet wallet, Move move) {
        try {
            return switch (move) {
                case GearShift gear -> wallet.moveGear(gear.piece().serial(), gear.move());
                case GoodsShift goods -> wallet.moveGoods(goods.offer(), goods.count(), goods.move());
            };
        } catch (RuntimeException refused) {
            return wallet;
        }
    }

    private static void countGoods(Map<ShopOffer, Integer> counts, ItemStack stack) {
        CampKit.lockerGoods(stack).ifPresent(offer -> counts.merge(offer, stack.getCount(), Integer::sum));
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
        if (self.committing.containsKey(player.getUUID())) return true;
        if (self.drainQueue(player, r, p)) return true;
        if (!(player.containerMenu instanceof Menu menu) || !menu.stillValid(player)) return false;
        var move = plan(player, r, p, menu);
        if (move == null) { menu.toldFull = null; return false; }
        // Part of a bundle, or of a stack that moves only whole: undone at once.
        if (move instanceof GoodsShift goods && goods.refusal() != null) {
            Notices.refuse(player, goods.refusal());
            CampKit.resync(player);
            return true;
        }
        if (move.roomless()) {
            String key = switch (move) {
                case GearShift gear -> CampKit.gearKey(gear.piece().serial());
                case GoodsShift goods -> CampKit.goodsKey(goods.offer());
            };
            if (!key.equals(menu.toldFull)) { menu.toldFull = key; Notices.refuse(player, BACKPACK_FULL); }
            return true;
        }
        if (self.access.busy(p.id()) || self.access.session().mutationPending()) return true;
        self.committing.put(player.getUUID(), move);
        self.request(r, p, move, reply -> {
            self.committing.remove(player.getUUID());
            // Another write got in first: the arrangement stays and the next tick asks again. A screen closed meanwhile
            // queued only what the player asked beyond this move (Menu#queue), so the move itself goes first.
            if (!reply.success() && reply.refusal() == Refusal.BUSY) {
                if (player.containerMenu != menu) self.queued.computeIfAbsent(player.getUUID(), id -> new ArrayDeque<>()).addFirst(move);
                return;
            }
            if (reply.success()) return;
            // The screen may have closed meanwhile and queued this same move: it is refused with the rest.
            self.queued.remove(player.getUUID());
            Notices.refuse(player, self.refusal(player, reply, move));
            CampKit.resync(player);
        });
        return true;
    }

    private void request(RoundSnapshot r, Participant p, Move move,
                         java.util.function.Consumer<dev.rushorrot.round.RoundSession.Reply> reply) {
        switch (move) {
            case GearShift gear -> access.session().requestGearMove(r.roundId(), p.id(), p.lifeSequence(),
                    p.monsterDeploymentSequence(), gear.piece().serial(), gear.move(), reply);
            case GoodsShift goods -> access.session().requestGoodsMove(r.roundId(), p.id(), p.lifeSequence(),
                    p.monsterDeploymentSequence(), goods.offer(), goods.count(), goods.move(), reply);
        }
    }

    /**
     * Commits the next queued move of a closed locker; true while any is left. A refusal other than a busy session
     * tells why now that the screen is closed, drops the rest and shows everything as recorded.
     */
    private boolean drainQueue(ServerPlayer player, RoundSnapshot r, Participant p) {
        var queue = queued.get(player.getUUID());
        if (queue == null) return false;
        // A vault piece the record already agrees with, or no longer has, is done.
        while (!queue.isEmpty() && queue.peekFirst() instanceof GearShift head) {
            var piece = p.wallet().gear().stream().filter(g -> g.serial() == head.piece().serial()).findFirst().orElse(null);
            if (piece != null && piece.stored() != head.store()) break;
            queue.pollFirst();
        }
        if (queue.isEmpty()) { queued.remove(player.getUUID()); return false; }
        if (access.busy(p.id()) || access.session().mutationPending()) return true;
        var head = queue.peekFirst();
        committing.put(player.getUUID(), head);
        request(r, p, head, reply -> {
            committing.remove(player.getUUID());
            // Busy: asked again next tick. A vault piece's success is seen in the record next tick; goods, counted by
            // how many, are done as soon as they commit.
            if (!reply.success() && reply.refusal() == Refusal.BUSY) return;
            if (reply.success()) {
                if (head instanceof GoodsShift && queue.peekFirst() == head) queue.pollFirst();
                return;
            }
            queued.remove(player.getUUID());
            Notices.refuse(player, refusal(player, reply, head));
            CampKit.resync(player);
        });
        return true;
    }

    /**
     * Why a locker move was refused. The wallet's own limits are told as what they are, judged from the record itself
     * rather than from the engine's wording, which is never shown.
     */
    private String refusal(ServerPlayer player, dev.rushorrot.round.RoundSession.Reply reply, Move move) {
        var p = access.committed().map(r -> r.participants().get(player.getUUID())).orElse(null);
        if (reply.refusal() == Refusal.REJECTED && p != null) {
            if (move instanceof GearShift && !move.store() && p.wallet().carriedGear() >= MonsterWallet.MAX_CARRIED_GEAR) {
                return carriedFull(p.wallet());
            }
            if (move.store() && p.wallet().lockerUsed() >= SLOTS) return FULL;
        }
        return Replies.text(reply, move.store() ? "没能存进寄存柜" : "没能从寄存柜取出");
    }

    /** {@link #CARRIED_FULL}, telling apart the share a parked body set out with, which the locker cannot take. */
    static String carriedFull(MonsterWallet wallet) {
        return wallet.parkedGear() == 0 ? CARRIED_FULL : CARRIED_FULL + "（暂存的出击身体里带着 " + wallet.parkedGear() + " 件）";
    }


    /** {@link #holds} without asking anything: whether a re-projection now would undo the player's arrangement. */
    static boolean pending(ServerPlayer player, Participant p) {
        var self = INSTANCES.get(player.level().getServer());
        if (self == null) return false;
        if (self.committing.containsKey(player.getUUID()) || self.queued.containsKey(player.getUUID())) return true;
        if (!(player.containerMenu instanceof Menu menu) || !menu.stillValid(player)) return false;
        var r = self.access.committed().orElse(null);
        return r != null && plan(player, r, p, menu) != null;
    }

    /**
     * The open locker shows the stored pieces and goods again, after the body has converged; the backpack below it is
     * sent too, since the body's own inventory screen is not the one open.
     */
    static void converge(ServerPlayer player, dev.rushorrot.core.config.RulesConfig rules, Participant p) {
        if (!(player.containerMenu instanceof Menu menu) || menu.closed) return;
        menu.converge(CampKit.stored(player, rules, p));
        menu.broadcastChanges();
    }

    /**
     * The native six-row chest of the locker: its 54 slots take only projected vault pieces, sortie goods and keys
     * ({@link CampKit#lockerTakes}); the player's backpack and
     * hotbar below behave natively for the camp's projections and revival totems, while anything real there (a history
     * book, an honour rocket) stays put, so only those ever reach the cursor. Nothing is thrown from it, and nothing on
     * its cursor ever falls to the ground.
     */
    public static final class Menu extends AbstractContainerMenu implements GuardedMenu {
        private final SimpleContainer locker = new SimpleContainer(SLOTS);
        private final ServerLevel level;
        private final BlockPos pos;
        private boolean closed;
        /** The stored piece or goods last told that the backpack has no room for them, so it is told once. */
        private String toldFull;

        Menu(int containerId, Inventory inventory, ServerLevel level, BlockPos pos) {
            super(MenuType.GENERIC_9x6, containerId);
            this.level = level; this.pos = pos;
            for (int row = 0; row < 6; row++) for (int column = 0; column < 9; column++) {
                addSlot(new Slot(locker, column + row * 9, 8 + column * 18, 18 + row * 18) {
                    @Override public boolean mayPlace(ItemStack stack) { return CampKit.lockerTakes(stack); }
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

        /** The piece or goods in locker slot {@code slot}, for tests and the projection. */
        public ItemStack lockerItem(int slot) { return locker.getItem(slot); }

        /**
         * Keeps each wanted piece or kind of goods where the player put it, removes any other (a kind split over several
         * slots comes back together in the first), and adds the missing ones in order.
         */
        void converge(Map<String, ItemStack> wanted) {
            var seen = new HashSet<String>();
            boolean changed = false;
            for (int i = 0; i < SLOTS; i++) {
                var stack = locker.getItem(i);
                if (stack.isEmpty()) continue;
                String key = CampKit.lockerKey(stack);
                var want = wanted.get(key);
                if (want == null || !seen.add(key)) { locker.setItem(i, ItemStack.EMPTY); changed = true; }
                // The same piece or goods, described for the current role and counted as recorded.
                else if (!ItemStack.matches(stack, want)) { locker.setItem(i, want.copy()); changed = true; }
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
                case PICKUP, QUICK_CRAFT -> inLocker && !carried.isEmpty() && !CampKit.lockerTakes(carried) ? ONLY_STORABLE : null;
                case SWAP -> {
                    var source = button == 40 ? player.getInventory().getItem(Inventory.SLOT_OFFHAND)
                            : button >= 0 && button < 9 ? player.getInventory().getItem(button) : ItemStack.EMPTY;
                    yield inLocker && !source.isEmpty() && !CampKit.lockerTakes(source) ? ONLY_STORABLE : null;
                }
                case QUICK_MOVE -> {
                    if (clicked.isEmpty()) yield null;
                    if (!inLocker) yield !CampKit.lockerTakes(clicked) ? ONLY_STORABLE : fits(clicked, 0, SLOTS) ? null : FULL;
                    yield fits(clicked, SLOTS, slots.size()) ? null : BACKPACK_FULL;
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
            var moves = new ArrayDeque<Move>();
            // A move still committing is not in the record yet. Queued is only what the player asked beyond it, or closing
            // the screen in that moment would ask the session for the same goods twice.
            var flying = self.committing.get(player.getUUID());
            var wallet = flying == null ? p.wallet() : landed(p.wallet(), flying);
            // Part of a bundle was already undone while the screen was open; if not, the record stands.
            for (var move : moves(player, r, p, wallet, this))
                if (!move.roomless() && !(move instanceof GoodsShift goods && goods.refusal() != null)) moves.add(move);
            if (!moves.isEmpty()) self.queued.put(player.getUUID(), moves);
        }

        /** Whether slots {@code from} to {@code to} have room for some of {@code stack}: an empty one, or its kind not full. */
        private boolean fits(ItemStack stack, int from, int to) {
            for (int i = from; i < to; i++) {
                var there = slots.get(i).getItem();
                if (there.isEmpty() || ItemStack.isSameItemSameComponents(there, stack)
                        && there.getCount() < slots.get(i).getMaxStackSize(there)) return true;
            }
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
