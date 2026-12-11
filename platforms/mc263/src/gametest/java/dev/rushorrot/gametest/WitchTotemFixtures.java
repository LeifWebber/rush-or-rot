package dev.rushorrot.gametest;

import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.lobby.MonsterShop;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.HashedStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundMerchantOffersPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.trading.MerchantOffer;

/**
 * The witch's totem trade on the production runtime (issue #110), appended at the end of the lobby lifecycle: the
 * fixture monster {@code M} is then a camp monster without a totem, the target {@code T} the round's only human, and
 * the opening death's unclaimed totem the only one ever registered.
 * <ol>
 *   <li>M's sortie shelf wears the native villager level and experience of its net spending; the totem trade, last on
 *       the shelf, is struck out and names the coins still to spend.</li>
 *   <li>M spends past {@link TotemTrade#SPENT_THRESHOLD}; the challenge clock then runs the registered totem back to
 *       the witch.</li>
 *   <li>T dies with nobody holding a totem: the witch's stock and M's spending keep the rescue open.</li>
 *   <li>T, now a camp monster, spends past the threshold and buys the totem through the native screen: one charge, one
 *       coin, one from the stock, and the screen turns into the revival shelf.</li>
 *   <li>M, qualified too, comes second: the engine refuses it, and its shelf shows the trade struck out for want of an
 *       idle totem.</li>
 * </ol>
 */
final class WitchTotemFixtures {
    /** Enough for the dearest path past the threshold (about 300) and the totem itself. */
    private static final int GRANT = 400;

    private WitchTotemFixtures() {}

    static void append(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var m = f.monster;
        var t = f.target;
        var stock = new AtomicInteger(-1);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING
                        && m.participant().role() == ParticipantRole.MONSTER_LOBBY && !m.participant().revivalEntitled()
                        && t.participant().role() == ParticipantRole.HUMAN_ACTIVE
                        && CampTransferFixtures.actionsReady(f.session), "Totem trade: M in camp without a totem, T the only human"));
        qualify(sequence, f, m, "M", true);
        // Past the expiry and its longest extension: whoever is near, the registered totem returns to the witch.
        sequence.thenExecute(() -> f.clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(
                        dev.rushorrot.core.round.TotemExpiry.DEFAULT_EXPIRE_MILLIS + dev.rushorrot.core.round.TotemExpiry.DEFAULT_EXTEND_MAX_MILLIS + 60_000)))
                .thenWaitUntil(() -> f.await(f.round().looseTotems().isEmpty() && f.round().witchTotemStock() > 0
                        && CampTransferFixtures.actionsReady(f.session),
                        "The opening death's unclaimed totem returns to the witch: stock=" + f.round().witchTotemStock()
                                + ", loose=" + f.round().looseTotems().size()))
                .thenExecute(() -> {
                    stock.set(f.round().witchTotemStock());
                    t.player = t.current();
                    t.player.removeAllEffects(); t.player.setAbsorptionAmount(0); t.player.setInvulnerableTime(0);
                    f.test.assertTrue(t.player.hurtServer(t.player.level(), t.player.damageSources().genericKill(), Float.MAX_VALUE),
                            "Native damage kills the last human");
                })
                .thenWaitUntil(() -> {
                    var dead = t.current();
                    f.await(f.round().phase() == RoundPhase.RESCUE && f.round().result() == null
                            && t.participant().role() == ParticipantRole.MONSTER_LOBBY
                            && dead != null && dead.isAlive() && dead.level() == LobbyWorld.open(f.server).holdingLevel()
                            && f.profiles.isReady(t.profile.id(), f.round()) && CampTransferFixtures.actionsReady(f.session),
                            "The witch's stock and a qualified buyer keep the rescue open: phase=" + f.round().phase()
                                    + ", result=" + f.round().result());
                })
                .thenExecute(() -> {
                    t.player = t.current();
                    f.test.assertTrue(f.round().participants().values().stream().noneMatch(p -> p.revivalEntitled()),
                            "Nobody holds a totem: the rescue stands on the witch's stock alone");
                });
        qualify(sequence, f, t, "T", false);
        // T has never met the witch: her guide comes first, once per round.
        sequence.thenExecute(() -> { if (!t.participant().witch().guideSeen()) f.clickWitch(t); })
                .thenWaitUntil(() -> f.await(t.participant().witch().guideSeen() && CampTransferFixtures.actionsReady(f.session),
                        "T has read the witch's guide"));
        var before = new AtomicReference<dev.rushorrot.core.round.Participant>();
        var shelf = new AtomicReference<MerchantMenu>();
        sequence.thenExecute(() -> {
                    t.player.closeContainer();
                    f.clickWitch(t);
                    f.test.assertTrue(MonsterShop.isShop(t.player), "T's second visit opens the witch's shop");
                    var menu = (MerchantMenu) t.player.containerMenu;
                    shelf.set(menu);
                    var p = t.participant();
                    before.set(p);
                    assertProgress(f, t, menu, p.wallet().netSpent());
                    var totem = totem(f, menu);
                    f.test.assertFalse(totem.isOutOfStock(), "A qualified buyer finds the totem trade open");
                    f.test.assertTrue(lore(totem).contains("女巫手上有 " + stock.get() + " 个"),
                            "The open trade says how many the witch holds: " + lore(totem));
                    int index = menu.getOffers().size() - 1;
                    t.player.connection.handleSelectTrade(new ServerboundSelectTradePacket(index));
                    f.test.assertTrue(dev.rushorrot.lobby.CampKit.isCoin(menu.getSlot(0).getItem()),
                            "Selecting the totem trade pays with a projected coin");
                    f.test.assertFalse(menu.getSlot(2).getItem().isEmpty(), "The native result slot shows the totem");
                    t.player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(),
                            (short) 2, (byte) 0, ContainerInput.PICKUP, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
                    f.test.assertTrue(menu.getCarried().isEmpty(), "Taking the result commits a trade instead of handing out the shelf copy");
                })
                .thenWaitUntil(() -> f.await(t.participant().revivalCharges() == 1 && CampTransferFixtures.actionsReady(f.session),
                        "T's totem trade commits"))
                .thenWaitUntil(() -> f.await(LobbyRuntimeGameTest.heldTotems(t.player) == 1,
                        "The bought charge reaches the inventory once, through the projection: " + LobbyRuntimeGameTest.heldTotems(t.player)))
                .thenExecute(() -> {
                    var p = t.participant();
                    f.test.assertValueEqual(f.round().witchTotemStock(), stock.get() - 1, "The totem came out of the witch's stock");
                    f.test.assertValueEqual(p.wallet().coins(), before.get().wallet().coins() - TotemTrade.PRICE, "The totem cost one coin");
                    f.test.assertValueEqual(p.wallet().netSpent(), before.get().wallet().netSpent() + TotemTrade.PRICE, "The coin counts as spending");
                    f.test.assertTrue(MonsterShop.isShop(t.player) && t.player.containerMenu != shelf.get(),
                            "The buyer is shown a fresh witch screen instead of a closed one");
                    var menu = (MerchantMenu) t.player.containerMenu;
                    var sold = menu.getOffers().stream().map(offer -> offer.getResult().getItem()).toList();
                    f.test.assertTrue(sold.contains(Items.BELL) && !sold.contains(Items.TOTEM_OF_UNDYING) && !sold.contains(Items.ZOMBIE_SPAWN_EGG),
                            "A totem holder is shown the revival shelf: " + sold);
                    f.test.assertFalse(menu.showProgressBar(), "The revival shelf shows no level");
                    t.player.closeContainer();
                });
        // Second come, second served: the engine refuses M, and M's shelf strikes the trade out for want of a totem.
        var reply = new AtomicReference<RoundSession.Reply>();
        sequence.thenExecute(() -> {
                    m.player = m.current();
                    var p = m.participant();
                    f.session.requestTotemTrade(f.round().roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), reply::set);
                })
                .thenWaitUntil(() -> f.await(reply.get() != null && CampTransferFixtures.actionsReady(f.session), "M's totem trade answered"))
                .thenExecute(() -> {
                    if (stock.get() > 1) {
                        // More than one totem ever returned: both get one; the race itself is the core's (TotemTradeTest).
                        f.test.assertTrue(reply.get().success(), "A second totem in stock serves the second buyer: " + reply.get().message());
                        System.out.println("Witch totem race skipped: " + stock.get() + " totems were in stock");
                        return;
                    }
                    f.test.assertTrue(!reply.get().success() && reply.get().refusal() == Refusal.TOTEM_OUT_OF_STOCK,
                            "The second buyer is refused for want of a totem: " + reply.get().refusal() + " " + reply.get().message());
                    f.test.assertValueEqual(m.participant().revivalCharges(), 0, "The second buyer gets nothing");
                    f.clickWitch(m);
                    f.test.assertTrue(MonsterShop.isShop(m.player), "M opens the shop");
                    var totem = totem(f, (MerchantMenu) m.player.containerMenu);
                    var lines = lore(totem);
                    f.test.assertTrue(totem.isOutOfStock() && lines.contains("女巫手上还没有复生图腾") && !lines.contains("还需要在商店消费"),
                            "A qualified buyer facing an empty stock sees the trade struck out and why: " + lines);
                    m.player.closeContainer();
                });
    }

    /**
     * Makes {@code peer}, a camp monster, a qualified buyer: the zombie chosen, {@link #GRANT} coins from an
     * administrator, and the dearest sortie goods bought until its net spending reaches the threshold. With {@code look},
     * the shelf is checked first, while the spending still falls short.
     */
    private static void qualify(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                                String who, boolean look) {
        sequence.thenExecute(() -> { peer.player = peer.current(); HuntInputFixtures.role(peer.player, "zombie"); })
                .thenWaitUntil(() -> f.await(peer.participant().wallet().roleChosen() && peer.participant().monsterRole() == MonsterRole.ZOMBIE
                        && CampTransferFixtures.actionsReady(f.session), who + " chooses the zombie for the witch's shelf"))
                .thenExecute(() -> {
                    var p = peer.participant();
                    f.session.adminCoins(f.round().roundId(), p.id(), p.lifeSequence(), p.wallet().coins(), GRANT, "gametest",
                            "女巫图腾交易测试", answer -> f.test.assertTrue(answer.success(), "The admin grant is accepted: " + answer.message()));
                })
                .thenWaitUntil(() -> f.await(peer.participant().wallet().coins() >= GRANT && CampTransferFixtures.actionsReady(f.session),
                        who + "'s coin grant commits"));
        if (look) sequence.thenExecute(() -> {
            f.clickWitch(peer);
            f.test.assertTrue(MonsterShop.isShop(peer.player), who + " opens the witch's shop");
            var menu = (MerchantMenu) peer.player.containerMenu;
            int spent = peer.participant().wallet().netSpent();
            assertProgress(f, peer, menu, spent);
            int shortfall = TotemTrade.availability(f.round(), peer.profile.id()).spentShort();
            f.test.assertTrue(shortfall > 0, who + " has not spent enough yet: " + spent);
            var totem = totem(f, menu);
            f.test.assertTrue(totem.isOutOfStock(), "The totem trade is struck out before the threshold");
            f.test.assertTrue(lore(totem).contains("还需要在商店消费 " + shortfall + " 币"),
                    "The struck-out trade names the coins still to spend: " + lore(totem));
            peer.player.closeContainer();
        });
        var refused = new HashSet<ShopOffer>();
        for (int i = 0; i < 30; i++) {
            var asked = new AtomicReference<ShopOffer>();
            var done = new AtomicReference<RoundSession.Reply>();
            sequence.thenWaitUntil(() -> f.await(CampTransferFixtures.actionsReady(f.session), "Settled before " + who + "'s next witch purchase"))
                    .thenExecute(() -> {
                        var p = peer.participant();
                        var rules = f.round().rules();
                        var wallet = p.wallet();
                        if (wallet.netSpent() >= TotemTrade.SPENT_THRESHOLD) return;
                        var offer = Arrays.stream(ShopOffer.values())
                                .filter(o -> o.sellableTo(p.monsterRole()) && MonsterCoins.offered(rules, o) && !wallet.soldOut(rules, o)
                                        && !refused.contains(o) && wallet.nextPrice(rules, o) <= wallet.coins())
                                .max(Comparator.comparingInt(o -> wallet.nextPrice(rules, o)))
                                .orElseThrow(() -> new IllegalStateException(who + " has nothing left to buy at " + wallet.netSpent() + " spent"));
                        asked.set(offer);
                        f.session.requestShopPurchase(f.round().roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                                offer, wallet.nextPrice(rules, offer), done::set);
                    })
                    .thenWaitUntil(() -> f.await(asked.get() == null || done.get() != null && !f.session.mutationPending(),
                            who + "'s witch purchase answered"))
                    .thenExecute(() -> {
                        if (done.get() != null && !done.get().success() && done.get().refusal() != Refusal.BUSY) refused.add(asked.get());
                    });
        }
        sequence.thenExecute(() -> f.test.assertTrue(peer.participant().wallet().netSpent() >= TotemTrade.SPENT_THRESHOLD
                && peer.participant().wallet().coins() >= TotemTrade.PRICE,
                who + " has spent past the threshold and kept a coin: " + peer.participant().wallet().netSpent()
                        + " spent, " + peer.participant().wallet().coins() + " left"));
    }

    /** The native level, experience bar and restock flag, on the server's menu and in the packet the client got. */
    private static void assertProgress(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer, MerchantMenu menu, int spent) {
        int level = TotemTrade.villagerLevel(spent);
        f.test.assertValueEqual(menu.getTraderXp(), spent, "The experience is the net spending");
        f.test.assertValueEqual(menu.getTraderLevel(), level, "The level follows the vanilla thresholds");
        f.test.assertTrue(menu.showProgressBar() && !menu.canRestock(), "The sortie shelf shows its bar and never the restock tooltip");
        var sent = peer.client.packets(ClientboundMerchantOffersPacket.class).stream()
                .filter(packet -> packet.getContainerId() == menu.containerId).reduce((first, second) -> second).orElse(null);
        f.test.assertTrue(sent != null && sent.getVillagerLevel() == level && sent.getVillagerXp() == spent
                        && sent.showProgress() && !sent.canRestock(),
                "The client is sent the same level and experience: " + (sent == null ? "nothing" : sent.getVillagerLevel()
                        + "/" + sent.getVillagerXp() + "/" + sent.showProgress() + "/" + sent.canRestock()));
    }

    /** The totem trade: always the last on the sortie shelf. */
    private static MerchantOffer totem(LobbyRuntimeGameTest.Fixture f, MerchantMenu menu) {
        var offers = menu.getOffers();
        f.test.assertFalse(offers.isEmpty(), "The shelf has trades");
        var last = offers.getLast();
        f.test.assertTrue(last.getResult().is(Items.TOTEM_OF_UNDYING) && RevivalTotems.is(last.getResult()),
                "The revival totem is the last trade on the sortie shelf");
        f.test.assertValueEqual(last.getCostA().getCount(), TotemTrade.PRICE, "The totem costs one coin");
        return last;
    }

    private static String lore(MerchantOffer offer) {
        return String.join("\n", offer.getResult().getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream()
                .map(Component::getString).toList());
    }
}
