package dev.rushorrot.gametest;

import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.lobby.CampKit;
import dev.rushorrot.lobby.TraderShop;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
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
 * The wandering trader's totem trade on the production runtime (issue #110, docs/plan/流浪商人与绿宝石.md), appended at
 * the end of the lobby lifecycle: the fixture monster {@code M} is then a camp monster without a totem, the target
 * {@code T} the round's only human, and the opening death's unclaimed totem the only one ever registered.
 * <ol>
 *   <li>M's trader shelf shows no level or experience; the totem trade, first on the shelf, is struck out and names the
 *       emeralds still missing.</li>
 *   <li>An administrator tops M up to {@link Emeralds#totemThreshold}; the challenge clock then runs the registered totem
 *       back to the trader.</li>
 *   <li>T dies with nobody holding a totem: the trader's stock and M's emeralds keep the rescue open.</li>
 *   <li>T, now a camp monster, is topped up too and buys the totem through the native screen: one charge, one emerald,
 *       one from the stock, and the same screen now strikes the totem out and opens the revival supplies.</li>
 *   <li>M, qualified too, comes second: the engine refuses it, and its shelf shows the trade struck out for want of an
 *       idle totem.</li>
 * </ol>
 */
final class TraderTotemFixtures {
    private TraderTotemFixtures() {}

    static void append(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var m = f.monster;
        var t = f.target;
        var stock = new AtomicInteger(-1);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING
                        && m.participant().role() == ParticipantRole.MONSTER_LOBBY && !m.participant().revivalEntitled()
                        && t.participant().role() == ParticipantRole.HUMAN_ACTIVE
                        && CampTransferFixtures.actionsReady(f.session), "Totem trade: M in camp without a totem, T the only human"));
        qualify(sequence, f, m, "M", true);
        // Past the expiry and its longest extension: whoever is near, the registered totem returns to the trader.
        sequence.thenExecute(() -> f.clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(
                        dev.rushorrot.core.round.TotemExpiry.DEFAULT_EXPIRE_MILLIS + dev.rushorrot.core.round.TotemExpiry.DEFAULT_EXTEND_MAX_MILLIS + 60_000)))
                .thenWaitUntil(() -> f.await(f.round().looseTotems().isEmpty() && f.round().traderTotemStock() > 0
                        && CampTransferFixtures.actionsReady(f.session),
                        "The opening death's unclaimed totem returns to the trader: stock=" + f.round().traderTotemStock()
                                + ", loose=" + f.round().looseTotems().size()))
                .thenExecute(() -> {
                    stock.set(f.round().traderTotemStock());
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
                            "The trader's stock and a qualified buyer keep the rescue open: phase=" + f.round().phase()
                                    + ", result=" + f.round().result());
                })
                .thenExecute(() -> {
                    t.player = t.current();
                    f.test.assertTrue(f.round().participants().values().stream().noneMatch(p -> p.revivalEntitled()),
                            "Nobody holds a totem: the rescue stands on the trader's stock alone");
                    f.test.assertTrue(t.participant().wallet().emeralds() > 0, "The slain human arrives with its starting emeralds");
                });
        qualify(sequence, f, t, "T", false);
        var before = new AtomicReference<dev.rushorrot.core.round.Participant>();
        var shelf = new AtomicReference<MerchantMenu>();
        sequence.thenExecute(() -> {
                    t.player.closeContainer();
                    f.clickTrader(t);
                    f.test.assertTrue(TraderShop.isShop(t.player), "Right-clicking the trader opens his shop at once");
                    var menu = (MerchantMenu) t.player.containerMenu;
                    shelf.set(menu);
                    before.set(t.participant());
                    assertNoProgress(f, t, menu);
                    var totem = totem(f, menu);
                    f.test.assertFalse(totem.isOutOfStock(), "A qualified buyer finds the totem trade open");
                    f.test.assertTrue(lore(totem).contains("流浪商人手上有 " + stock.get() + " 个"),
                            "The open trade says how many the trader holds: " + lore(totem));
                    t.player.connection.handleSelectTrade(new ServerboundSelectTradePacket(0));
                    f.test.assertTrue(CampKit.isEmerald(menu.getSlot(0).getItem()),
                            "Selecting the totem trade pays with a projected emerald");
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
                    f.test.assertValueEqual(f.round().traderTotemStock(), stock.get() - 1, "The totem came out of the trader's stock");
                    f.test.assertValueEqual(p.wallet().emeralds(), before.get().wallet().emeralds() - TotemTrade.PRICE,
                            "The totem cost one emerald, and only that one");
                    f.test.assertValueEqual(p.wallet().coins(), before.get().wallet().coins(), "The totem costs no monster coin");
                    f.test.assertTrue(TraderShop.isShop(t.player) && t.player.containerMenu == shelf.get(),
                            "The trader's screen stays open for the new totem holder");
                    var menu = (MerchantMenu) t.player.containerMenu;
                    f.test.assertTrue(totem(f, menu).isOutOfStock(), "A totem holder sees the totem trade struck out");
                    var supplies = menu.getOffers().stream().skip(1).toList();
                    f.test.assertTrue(supplies.stream().anyMatch(offer -> offer.getResult().is(Items.BELL) && !offer.isOutOfStock()),
                            "A totem holder may now buy the revival supplies: "
                                    + supplies.stream().map(offer -> offer.getResult().getItem()).toList());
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
                        System.out.println("Trader totem race skipped: " + stock.get() + " totems were in stock");
                        return;
                    }
                    f.test.assertTrue(!reply.get().success() && reply.get().refusal() == Refusal.TOTEM_OUT_OF_STOCK,
                            "The second buyer is refused for want of a totem: " + reply.get().refusal() + " " + reply.get().message());
                    f.test.assertValueEqual(m.participant().revivalCharges(), 0, "The second buyer gets nothing");
                    f.clickTrader(m);
                    f.test.assertTrue(TraderShop.isShop(m.player), "M opens the trader's shop");
                    var totem = totem(f, (MerchantMenu) m.player.containerMenu);
                    var lines = lore(totem);
                    f.test.assertTrue(totem.isOutOfStock() && lines.contains("流浪商人手上还没有复生图腾") && !lines.contains("才可以兑换"),
                            "A qualified buyer facing an empty stock sees the trade struck out and why: " + lines);
                    m.player.closeContainer();
                });
    }

    /**
     * Makes {@code peer}, a camp monster, a qualified buyer: an administrator tops its emeralds up to the threshold.
     * With {@code look}, the shelf is checked first, while the emeralds still fall short.
     */
    private static void qualify(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                                String who, boolean look) {
        sequence.thenExecute(() -> peer.player = peer.current());
        if (look) sequence.thenExecute(() -> {
            f.clickTrader(peer);
            f.test.assertTrue(TraderShop.isShop(peer.player), who + " opens the trader's shop");
            var menu = (MerchantMenu) peer.player.containerMenu;
            assertNoProgress(f, peer, menu);
            int shortfall = TotemTrade.availability(f.round(), peer.profile.id()).emeraldsShort();
            f.test.assertTrue(shortfall > 0, who + " has not enough emeralds yet: " + peer.participant().wallet().emeralds());
            var totem = totem(f, menu);
            f.test.assertTrue(totem.isOutOfStock(), "The totem trade is struck out below the threshold");
            f.test.assertTrue(lore(totem).contains("还差 " + shortfall + " 个"),
                    "The struck-out trade names the emeralds still missing: " + lore(totem));
            peer.player.closeContainer();
        });
        sequence.thenExecute(() -> {
                    var p = peer.participant();
                    int missing = Math.max(0, Emeralds.totemThreshold(f.round().rules()) - p.wallet().emeralds());
                    if (missing == 0) return;
                    f.session.admin().adminEmeralds(f.round().roundId(), p.id(), p.lifeSequence(), p.wallet().emeralds(), missing,
                            "gametest", "流浪商人图腾交易测试", answer -> f.test.assertTrue(answer.success(), "The admin grant is accepted: " + answer.message()));
                })
                .thenWaitUntil(() -> f.await(peer.participant().wallet().emeralds() >= Emeralds.totemThreshold(f.round().rules())
                        && CampTransferFixtures.actionsReady(f.session), who + "'s emeralds reach the totem threshold"));
    }

    /** The trader shows no level, experience bar or restock tooltip, on the server's menu and in the packet the client got. */
    private static void assertNoProgress(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer, MerchantMenu menu) {
        f.test.assertTrue(!menu.showProgressBar() && !menu.canRestock() && menu.getTraderXp() == 0,
                "The trader's shelf shows no bar and never the restock tooltip");
        var sent = peer.client.packets(ClientboundMerchantOffersPacket.class).stream()
                .filter(packet -> packet.getContainerId() == menu.containerId).reduce((first, second) -> second).orElse(null);
        f.test.assertTrue(sent != null && sent.getVillagerLevel() == 1 && sent.getVillagerXp() == 0
                        && !sent.showProgress() && !sent.canRestock(),
                "The client is sent level 1, no experience and no bar: " + (sent == null ? "nothing" : sent.getVillagerLevel()
                        + "/" + sent.getVillagerXp() + "/" + sent.showProgress() + "/" + sent.canRestock()));
    }

    /** The totem trade: always the first on the trader's shelf. */
    private static MerchantOffer totem(LobbyRuntimeGameTest.Fixture f, MerchantMenu menu) {
        var offers = menu.getOffers();
        f.test.assertFalse(offers.isEmpty(), "The shelf has trades");
        var first = offers.getFirst();
        f.test.assertTrue(first.getResult().is(Items.TOTEM_OF_UNDYING) && RevivalTotems.is(first.getResult()),
                "The revival totem is the first trade on the trader's shelf");
        f.test.assertValueEqual(first.getCostA().getCount(), TotemTrade.PRICE, "The totem costs one emerald");
        f.test.assertTrue(first.getCostA().is(Items.EMERALD), "The totem is paid in emeralds");
        return first;
    }

    private static String lore(MerchantOffer offer) {
        return String.join("\n", offer.getResult().getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream()
                .map(Component::getString).toList());
    }
}
