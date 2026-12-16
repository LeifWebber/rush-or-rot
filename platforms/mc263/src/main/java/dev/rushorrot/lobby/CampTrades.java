package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.Replies;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.phys.Vec3;

/**
 * The native trading screen both camp merchants share (docs/plan/流浪商人与绿宝石.md): the witch's revival totem and
 * sortie goods for monster coins and her exchange ({@link MonsterShop}), and the wandering trader's revival supplies
 * for emeralds ({@link TraderShop}). Each merchant is a {@link Shelf}: what it stocks, what it is paid with and how it speaks; the
 * menu, the request on taking a result, the answer and the refresh after a commit are this class's, once for both.
 *
 * <p>The payment slots take only projections. Taking a result commits the trade durably instead of handing out an
 * item, and the camp projection then shows what was bought. Like the native wandering trader, neither merchant shows a
 * level or an experience bar.
 */
public final class CampTrades {
    private static final Map<MinecraftServer, CampAccess> INSTANCES = new IdentityHashMap<>();
    /** How close a buyer stands to a merchant to open its shop and keep it open. */
    static final double REACH = 8;

    private CampTrades() {}

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, access); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** A camp monster's committed round and record, as both merchants read them. */
    record Buyer(CampAccess access, RoundSnapshot round, Participant participant) {}

    /** The buyer {@code player} is now; empty outside a round or without a record in it. */
    static Optional<Buyer> buyer(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        var r = access == null ? null : access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null ? Optional.empty() : Optional.of(new Buyer(access, r, p));
    }

    /** Whether the merchants deal with {@code player} at all: a camp monster of the current round. */
    static boolean serves(ServerPlayer player) {
        return buyer(player).filter(b -> b.access().eligible(player)).isPresent();
    }

    /** Where the merchant of {@code function} nearest to a player in camp stands: a model, or a block or entity bound as one. */
    static Optional<Vec3> nearest(ServerPlayer player, LobbyFunction function) {
        var lobby = LobbyWorld.open(player.level().getServer());
        if (!lobby.ready() || !LobbyWorld.isLobby(player.level())) return Optional.empty();
        var plan = lobby.plan();
        var points = new java.util.ArrayList<dev.rushorrot.core.lobby.plan.Point>();
        plan.models(function).forEach(m -> points.add(m.point()));
        plan.triggers(function).forEach(t -> points.add(t.anchor()));
        return points.stream().map(LobbyWorld::position).min(java.util.Comparator.comparingDouble(player.position()::distanceToSqr));
    }

    /** Within {@link #REACH} of a merchant of {@code function}. */
    static boolean near(ServerPlayer player, LobbyFunction function) {
        return nearest(player, function).filter(at -> player.position().distanceToSqr(at) <= REACH * REACH).isPresent();
    }

    /** {@code sound} as a merchant makes it beside {@code player}, heard by everyone near, as a native trade is. */
    static void sound(ServerPlayer player, SoundEvent sound) {
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), sound, SoundSource.NEUTRAL, 1, 1);
    }

    /**
     * {@code sound} as the merchant of {@code function} calls across the camp, for {@code player} alone: from the nearest
     * one, loud enough to reach the player, or where the player stands when the camp has none. A trade's own sounds are
     * heard by everyone near instead ({@link #sound}).
     */
    static void call(ServerPlayer player, LobbyFunction function, SoundEvent sound) {
        var from = nearest(player, function).orElse(player.position().add(0, -1.6, 0));
        // A positioned sound carries max(volume, 1) × 16 blocks; at half that range the merchant is still clearly heard.
        float volume = (float) Math.max(1, Math.sqrt(player.position().distanceToSqr(from)) / 8);
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                net.minecraft.core.Holder.direct(sound), SoundSource.NEUTRAL,
                from.x, from.y + 1.6, from.z, volume, 1f, player.getRandom().nextLong()));
    }

    /** Whether {@code player} has either merchant's screen open. */
    public static boolean isOpen(ServerPlayer player) { return player.containerMenu instanceof Menu; }

    /** Whether {@code player} has a merchant's screen open whose shelf is a {@code type}. */
    static boolean isOpen(ServerPlayer player, Class<? extends Shelf> type) {
        return player.containerMenu instanceof Menu menu && type.isInstance(menu.shelf);
    }

    /** Opens {@code shelf} for its player, stocked for the committed {@code buyer}. */
    static void open(Shelf shelf, Buyer buyer) {
        shelf.rebuild(buyer.round(), buyer.participant());
        var player = shelf.player;
        var id = player.openMenu(new SimpleMenuProvider((containerId, inventory, ignored) ->
                new Menu(containerId, inventory, shelf), Component.literal(shelf.title())));
        if (id.isPresent() && player.containerMenu instanceof Menu menu) menu.send();
    }

    /** After every commit: an open shop follows what it shows, as its shelf decides ({@link Shelf#changed}). */
    public static void onCommitted(MinecraftServer server, RoundSnapshot before, RoundSnapshot after) {
        if (!before.roundId().equals(after.roundId())) return;
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!(player.containerMenu instanceof Menu menu)) continue;
            var was = before.participants().get(player.getUUID());
            var now = after.participants().get(player.getUUID());
            if (now == null) continue;
            if (was == null || menu.shelf.changed(before, after, was, now)) menu.refresh();
        }
    }

    /** One trade a shelf lists: the durable request taking its result sends, and what is said once it went through. */
    interface Deal {
        void send(RoundSession session, RoundSnapshot round, Participant buyer, Consumer<RoundSession.Reply> reply);

        /** The action bar line once the trade went through, in {@link Notices} markup; empty to say nothing. */
        default Optional<String> done() { return Optional.empty(); }
    }

    /**
     * One merchant's side of the screen: a server-only {@link Merchant} with no entity, so trading never changes a
     * villager or the world. Prices are whole projected items of the shelf's own {@link #payment currency}.
     */
    abstract static class Shelf implements Merchant {
        final ServerPlayer player;
        private MerchantOffers offers = new MerchantOffers();
        private final Map<MerchantOffer, Deal> deals = new IdentityHashMap<>();
        /** What a shift-click on a trade's result asks instead of its {@link #deals deal}, for the trades that say so. */
        private final Map<MerchantOffer, Deal> shiftDeals = new IdentityHashMap<>();

        Shelf(ServerPlayer player) { this.player = player; }

        /** The screen's title. */
        abstract String title();

        /** Lists what {@code buyer} is shown, in order, through {@link #add}. */
        abstract void stock(RoundSnapshot round, Participant buyer);

        /** {@code count} of the projected item this merchant is paid in, matched by the projection's own marks only. */
        abstract ItemCost payment(int count);

        /** Whether the shelf still serves {@code buyer} as committed, beyond it being a camp monster. */
        abstract boolean serves(Participant buyer);

        /** Whether {@code player} stands at one of this merchant's places. */
        abstract boolean near(ServerPlayer player);

        /** Whether the commit from {@code before} to {@code after} changed what this shelf shows its buyer. */
        abstract boolean changed(RoundSnapshot before, RoundSnapshot after, Participant was, Participant now);

        /** The sound of a trade that went through, and of one refused. */
        abstract SoundEvent yes();
        abstract SoundEvent no();

        /** The merchant's words when a refusal has no reason of its own to tell. */
        abstract String refused();

        final void rebuild(RoundSnapshot round, Participant buyer) {
            offers = new MerchantOffers();
            deals.clear();
            shiftDeals.clear();
            stock(round, buyer);
        }

        /** Lists {@code trade}; {@code deal} is what taking its result asks, or null for one that is only shown. */
        final void add(MerchantOffer trade, Deal deal) {
            offers.add(trade);
            if (deal != null) deals.put(trade, deal);
        }

        /**
         * Lists {@code trade} with a click taking its result asking {@code deal}, and a shift-click {@code shiftDeal}: as
         * the native shift-click trades as often as the payment allows, a shelf may let it ask for more than one.
         */
        final void add(MerchantOffer trade, Deal deal, Deal shiftDeal) {
            add(trade, deal);
            shiftDeals.put(trade, shiftDeal);
        }

        /** What taking {@code trade}'s result asks, by how it was clicked; null for a trade that is only shown. */
        final Deal deal(MerchantOffer trade, ContainerInput input) {
            var shift = input == ContainerInput.QUICK_MOVE ? shiftDeals.get(trade) : null;
            return shift != null ? shift : deals.get(trade);
        }

        /**
         * A priced trade of {@code goods}, {@code uses} of {@code maxUses} sold. Up to one native stack the price stands
         * in the first payment slot, struck through from {@code base} once a doubling ladder has started; above it the
         * remainder asks for the second slot.
         */
        final MerchantOffer priced(int base, int price, ItemStack goods, int uses, int maxUses) {
            if (price <= MonsterCoins.STACK_PRICE) {
                var trade = new MerchantOffer(payment(base), Optional.empty(), goods, uses, maxUses, 0, 0);
                trade.setSpecialPriceDiff(price - base);
                return trade;
            }
            return new MerchantOffer(payment(MonsterCoins.STACK_PRICE), Optional.of(payment(price - MonsterCoins.STACK_PRICE)),
                    goods, uses, maxUses, 0, 0);
        }

        @Override public void setTradingPlayer(Player player) {}
        @Override public Player getTradingPlayer() { return player; }
        @Override public MerchantOffers getOffers() { return offers; }
        @Override public void overrideOffers(MerchantOffers offers) {}
        @Override public void notifyTrade(MerchantOffer offer) {}
        @Override public void notifyTradeUpdated(ItemStack stack) {}
        @Override public int getVillagerXp() { return 0; }
        @Override public void overrideXp(int xp) {}
        /** No level and no experience bar, as the native wandering trader shows. */
        @Override public boolean showProgressBar() { return false; }
        /** Never the native restock tooltip under a struck-out trade: the merchants do not restock, the reasons are in it. */
        @Override public boolean canRestock() { return false; }
        @Override public SoundEvent getNotifyTradeSound() { return yes(); }
        @Override public boolean isClientSide() { return false; }
        @Override public boolean stillValid(Player player) { return true; }
    }

    /** Sends {@code deal} on behalf of the screen's buyer and tells the answer. */
    private static void trade(ServerPlayer player, Menu menu, Deal deal) {
        var buyer = buyer(player).orElse(null);
        if (buyer == null || !buyer.access().eligible(player) || buyer.access().busy(buyer.participant().id())) {
            menu.resync(); return;
        }
        var shelf = menu.shelf;
        menu.buying = true;
        deal.send(buyer.access().session(), buyer.round(), buyer.participant(), reply -> {
            menu.buying = false;
            if (player.level().getServer().getPlayerList().getPlayer(player.getUUID()) != player) return;
            // The answer is told even to a player who already closed the screen; only the screen itself needs
            // updating while it is still open. The reason waits for the trading screen to close.
            boolean open = player.containerMenu == menu;
            if (!reply.success()) {
                var reason = Replies.text(reply, shelf.refused());
                Notices.hint(player, reason);
                sound(player, shelf.no());
                if (open) { menu.refusal = reason; menu.resync(); }
                return;
            }
            // A refusal still waiting under this screen is out of date once a retry goes through.
            if (open && menu.refusal != null) { Notices.withdraw(player, menu.refusal); menu.refusal = null; }
            sound(player, shelf.yes());
            deal.done().ifPresent(line -> Notices.hint(player, line));
            if (open) menu.afterTrade();
        });
    }

    /** Only native offer selection and a click on the result slot reach the trade. */
    static final class Menu extends MerchantMenu implements GuardedMenu {
        private final Shelf shelf;
        private boolean buying;
        /** The last refusal told under this screen, withdrawn if a retry succeeds before the player sees it. */
        private String refusal;
        /** The row the buyer last picked, which the native menu keeps without telling; -1 before any. */
        private int selected = -1;

        private Menu(int containerId, Inventory inventory, Shelf shelf) {
            super(containerId, inventory, shelf);
            this.shelf = shelf;
        }

        /** Sends the shelf; the server side of the menu holds the same level and bar the client shows: none. */
        void send() {
            setMerchantLevel(1);
            setShowProgressBar(false);
            setCanRestock(false);
            shelf.player.sendMerchantOffers(containerId, shelf.getOffers(), 1, 0, false, false);
        }

        @Override public void setSelectionHint(int hint) {
            selected = hint;
            super.setSelectionHint(hint);
        }

        @Override public void clicked(int slot, int button, ContainerInput input, Player player) {
            if (slot == 2 && !buying && (input == ContainerInput.PICKUP || input == ContainerInput.QUICK_MOVE)
                    && player instanceof ServerPlayer server
                    && slots.get(2).container instanceof MerchantContainer container && container.getActiveOffer() != null
                    && !slots.get(2).getItem().isEmpty()) {
                var deal = shelf.deal(container.getActiveOffer(), input);
                if (deal != null) { trade(server, this, deal); resync(); return; }
            }
            resync();
        }

        /**
         * Never the native shift-click trade, which would also cast this entity-less merchant to an entity for its sound; a
         * shift-click on the result is a trade of its own instead ({@link Shelf#add(MerchantOffer, Deal, Deal)}).
         */
        @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }

        @Override public boolean stillValid(Player player) {
            if (!(player instanceof ServerPlayer server)) return false;
            var buyer = buyer(server).orElse(null);
            return buyer != null && buyer.access().eligible(server) && shelf.serves(buyer.participant()) && shelf.near(server);
        }

        /** Projected payments never return through the native payment hand-back. */
        @Override public void removed(Player player) {
            slots.get(0).set(ItemStack.EMPTY); slots.get(1).set(ItemStack.EMPTY);
            super.removed(player);
            if (player instanceof ServerPlayer server) CampKit.refresh(server);
        }

        /**
         * The paid projections leave the payment slots and the backpack shows what is left; then, as the native screen
         * keeps the rest of the payment in place, the picked trade is paid for again from it, so its result can be taken
         * once more without picking the trade again.
         */
        private void afterTrade() {
            slots.get(0).set(ItemStack.EMPTY); slots.get(1).set(ItemStack.EMPTY);
            CampKit.refresh(shelf.player);
            refresh();
            if (shelf.player.containerMenu != this || selected < 0) return;
            tryMoveItems(selected);
            resync();
        }

        /**
         * Rebuilds the shelf from the committed round and sends it again, keeping the selected trade. A buyer the shelf no
         * longer serves (the round ended, or the witch's buyer now holds a totem) is closed out without a word: nobody
         * asked anything.
         */
        void refresh() {
            var server = shelf.player;
            if (server.containerMenu != this) return;
            var buyer = buyer(server).orElse(null);
            // A buyer who left the round or the camp is closed out by stillValid.
            if (buyer == null) return;
            if (!shelf.serves(buyer.participant())) { server.closeContainer(); return; }
            // The backpack is not projected while the screen is open. With nothing laid out to pay with, it may catch up
            // now, so a balance that changed under the screen (an administrator's grant) can pay for what it just opened.
            if (slots.get(0).getItem().isEmpty() && slots.get(1).getItem().isEmpty()) CampKit.refresh(server);
            shelf.rebuild(buyer.round(), buyer.participant());
            send();
            // The active trade was the old shelf's: find it again in the new one, struck out or not.
            updateSellItem();
            resync();
        }

        void resync() { sendAllDataToRemote(); }
    }
}
