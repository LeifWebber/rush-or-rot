package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.TraderTalk;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.round.RoundSession;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.phys.Vec3;

/**
 * The wandering trader (docs/plan/复生补给解锁与商人对话.md 5), right-clicked at a {@link LobbyFunction#TRADER} model
 * after {@link LobbyRuntime}'s courtyard checks: his talks ({@link TraderTalk}, drawn by {@link MerchantDialog}), then
 * his shelf. He takes camp emeralds only, and always lays out his whole shelf: the revival supplies in their fixed order
 * (1.2), the 要塞指针 leading. A monster without a totem sees the supplies struck out, so it knows what its emeralds are
 * for; one holding a totem sees them open, but for those its round deeds have not unlocked yet, struck out with what
 * unlocks them. He serves every camp monster, whether or not it chose a role.
 */
public final class TraderShop {
    private TraderShop() {}

    /** Whether {@code player} has the wandering trader's screen open. */
    public static boolean isShop(ServerPlayer player) { return CampTrades.isOpen(player, Trader.class); }

    /** A right click on the wandering trader: whatever his talk decides for this monster (5.1). */
    public static void open(ServerPlayer player) {
        var buyer = trading(player);
        if (buyer == null) return;
        // Eligible means waiting in the camp, the only role his talk is decided for.
        MerchantDialog.visit(player, buyer, MerchantDialog.Merchant.TRADER, TraderTalk.visit(buyer.participant()));
    }

    /** His shelf, also opened by a talk's last button. */
    static void openShelf(ServerPlayer player) {
        var buyer = trading(player);
        // A talk's button can be sent from anywhere; only a player standing at the trader is served.
        if (buyer == null || !CampTrades.near(player, LobbyFunction.TRADER)) return;
        CampTrades.open(new Trader(player), buyer);
    }

    /** The buyer he deals with: a camp monster; anyone else is told so. */
    private static CampTrades.Buyer trading(ServerPlayer player) {
        var buyer = CampTrades.buyer(player).filter(b -> b.access().eligible(player)).orElse(null);
        if (buyer == null) {
            Notices.hint(player, "流浪商人：我只和庭院里待命的怪物做生意");
            CampTrades.sound(player, SoundEvents.WANDERING_TRADER_AMBIENT);
        }
        return buyer;
    }

    /** The goods line that tells a buyer without a totem why a revival supply is struck out. */
    static final String SUPPLY_LOCKED = dev.rushorrot.core.lobby.TraderShelfText.NO_TOTEM;

    /** The wandering trader's shelf. */
    private static final class Trader extends CampTrades.Shelf {
        Trader(ServerPlayer player) { super(player); }

        @Override String title() { return "流浪商人"; }

        @Override void stock(RoundSnapshot round, Participant buyer) {
            var rules = round.rules();
            boolean holds = buyer.revivalEntitled();
            for (var offer : Emeralds.REVIVAL_SHELF) {
                int bought = buyer.wallet().bought(offer), limit = MonsterCoins.limit(rules, offer);
                int base = MonsterCoins.price(rules, offer, 0);
                int ladder = buyer.wallet().ladderBought(offer);
                int price = MonsterCoins.price(rules, offer, bought >= limit ? Math.max(0, ladder - 1) : ladder);
                var goods = MonsterShop.goods(offer, rules, buyer.monsterRole(), Math.min(bought, limit - 1), buyer.deeds());
                // Why it is struck out, each reason that holds on a line of its own.
                var reasons = new ArrayList<String>();
                boolean unlocked = offer.unlocked(buyer.deeds());
                if (!unlocked) dev.rushorrot.core.lobby.TraderShelfText.unlock(offer).ifPresent(reasons::add);
                if (!holds) reasons.add(SUPPLY_LOCKED);
                if (offer == ShopOffer.LONGER_BLESSING && bought >= limit) reasons.add(dev.rushorrot.core.lobby.TraderShelfText.BLESSING_FULL);
                if (!reasons.isEmpty()) {
                    var lore = new ArrayList<Component>(goods.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines());
                    lore.addAll(ItemText.lines(reasons));
                    goods.set(DataComponents.LORE, new ItemLore(lore));
                }
                if (!holds || !unlocked) {
                    // Shown, never sold: what the emeralds will buy once a totem is in hand and the deed is done.
                    add(priced(base, price, goods, limit, limit), null);
                    continue;
                }
                add(priced(base, price, goods, Math.min(bought, limit), limit), new CampTrades.Deal() {
                    @Override public void send(RoundSession session, RoundSnapshot r, Participant p, Consumer<RoundSession.Reply> reply) {
                        session.requestShopPurchase(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                                offer, price, reply);
                    }
                });
            }
        }

        /** Only the camp's own emeralds: marked projections, never a native emerald from anywhere else. */
        @Override ItemCost payment(int count) {
            return new ItemCost(Items.EMERALD, count).withComponents(builder -> builder
                    .expect(DataComponents.CUSTOM_DATA, CampKit.emerald(1).get(DataComponents.CUSTOM_DATA)));
        }

        /** Every camp monster, holding a totem or not. */
        @Override boolean serves(Participant buyer) { return true; }

        @Override boolean near(ServerPlayer player) { return CampTrades.near(player, LobbyFunction.TRADER); }

        /** The buyer's totem (which turns the shelf over) and its emeralds (which decide what it may take). */
        @Override boolean changed(RoundSnapshot before, RoundSnapshot after, Participant was, Participant now) {
            return was.revivalEntitled() != now.revivalEntitled()
                    || was.wallet().emeralds() != now.wallet().emeralds() || !was.wallet().bought().equals(now.wallet().bought());
        }

        @Override SoundEvent yes() { return SoundEvents.WANDERING_TRADER_YES; }
        @Override SoundEvent no() { return SoundEvents.WANDERING_TRADER_NO; }
        @Override String refused() { return MerchantDialog.Merchant.TRADER.refused; }
    }
}
