package dev.rushorrot.gametest;

import dev.rushorrot.core.lobby.WitchTalk;
import dev.rushorrot.core.round.Deed;
import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.lobby.CampKit;
import dev.rushorrot.lobby.MerchantDialog;
import dev.rushorrot.lobby.MonsterShop;
import dev.rushorrot.lobby.TraderShop;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
 * The witch's totem trade on the production runtime (docs/plan/复生补给解锁与商人对话.md 6), appended at the end of the
 * lobby lifecycle: the fixture monster {@code M} is then a camp monster without a totem, the target {@code T} the round's
 * only human, and the opening death's unclaimed totem the only one ever registered.
 * <ol>
 *   <li>M's witch shop shows no level or experience; the totem, first on the shelf, is struck out and names the coins
 *       still to spend.</li>
 *   <li>M spends its way to {@link TotemTrade#spendThreshold}; the challenge clock then runs the registered totem back to
 *       the witch.</li>
 *   <li>T, still human, earns 石器时代 and crafts an iron pickaxe through the native hooks: both are recorded among its
 *       round deeds (1.1).</li>
 *   <li>T dies with nobody holding a totem: the witch's stock and M's spending keep the rescue open.</li>
 *   <li>T, now a camp monster, spends its way there too and buys the totem through the native screen: one coin, one
 *       from the stock, its spending starts over; her shop closes and her talk to a first-time totem holder follows
 *       (3.1). The wandering trader's shelf then opens the revival supplies its deeds unlock, the 要塞指针 first, the rest
 *       struck out with what unlocks them.</li>
 *   <li>M, qualified too, comes second: the engine refuses it, and its shop shows the totem struck out for want of an
 *       idle one.</li>
 * </ol>
 */
final class WitchTotemFixtures {
    private WitchTotemFixtures() {}

    static void append(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var m = f.monster;
        var t = f.target;
        var stock = new AtomicInteger(-1);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING
                        && m.participant().role() == ParticipantRole.MONSTER_LOBBY && !m.participant().revivalEntitled()
                        && t.participant().role() == ParticipantRole.HUMAN_ACTIVE
                        && CampTransferFixtures.actionsReady(f.session), "Totem trade: M in camp without a totem, T the only human"));
        chooseRole(sequence, f, m, "M");
        toShop(sequence, f, m, "M");
        sequence.thenExecute(() -> {
            var menu = (MerchantMenu) m.player.containerMenu;
            assertNoProgress(f, m, menu);
            int shortfall = TotemTrade.availability(f.round(), m.profile.id()).spendShort();
            f.test.assertTrue(shortfall > 0, "M has not spent enough yet: " + m.participant().merchant().totemSpend());
            var totem = totem(f, menu);
            f.test.assertTrue(totem.isOutOfStock(), "The totem is struck out below the threshold");
            f.test.assertTrue(lore(totem).contains("还差 " + shortfall + "）"), "The struck-out totem names the coins still to spend: " + lore(totem));
            m.player.closeContainer();
        });
        qualify(sequence, f, m, "M");
        // T's deeds, by the native advancement award and the native crafting hook; never told to T.
        sequence.thenExecute(() -> {
                    t.player = t.current();
                    var stoneAge = f.server.getAdvancements().get(net.minecraft.resources.Identifier.parse("minecraft:story/mine_stone"));
                    stoneAge.value().criteria().keySet().forEach(key -> t.player.getAdvancements().award(stoneAge, key));
                    new net.minecraft.world.item.ItemStack(Items.IRON_PICKAXE).onCraftedBy(t.player, 1);
                })
                .thenWaitUntil(() -> f.await(t.participant().deeds().has(Deed.STONE_AGE)
                        && t.participant().deeds().has(Deed.CRAFTED_IRON_PICKAXE) && CampTransferFixtures.actionsReady(f.session),
                        "T's deeds are recorded: " + t.participant().deeds()))
                .thenExecute(() -> f.test.assertValueEqual(t.participant().deeds().done(),
                        java.util.Set.of(Deed.STONE_AGE, Deed.CRAFTED_IRON_PICKAXE), "Only what T did"));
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
                    f.test.assertTrue(t.participant().wallet().dues().starterEmeralds() > 0,
                            "The slain human's emeralds wait at the trader");
                });
        chooseRole(sequence, f, t, "T");
        qualify(sequence, f, t, "T");
        toShop(sequence, f, t, "T");
        var before = new AtomicReference<dev.rushorrot.core.round.Participant>();
        sequence.thenExecute(() -> {
                    var menu = (MerchantMenu) t.player.containerMenu;
                    before.set(t.participant());
                    var totem = totem(f, menu);
                    f.test.assertFalse(totem.isOutOfStock(), "A qualified buyer finds the totem open");
                    f.test.assertTrue(lore(totem).contains("女巫手上有 " + stock.get() + " 个"),
                            "The open totem says how many the witch holds: " + lore(totem));
                    t.player.connection.handleSelectTrade(new ServerboundSelectTradePacket(0));
                    f.test.assertTrue(CampKit.isCoin(menu.getSlot(0).getItem()), "Selecting the totem pays with a projected coin");
                    f.test.assertFalse(menu.getSlot(2).getItem().isEmpty(), "The native result slot shows the totem");
                    t.player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(),
                            (short) 2, (byte) 0, ContainerInput.PICKUP, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
                    f.test.assertTrue(menu.getCarried().isEmpty(), "Taking the result commits a trade instead of handing out the shelf copy");
                })
                .thenWaitUntil(() -> f.await(t.participant().revivalCharges() == 1 && CampTransferFixtures.actionsReady(f.session)
                        && MerchantDialog.view(t.player).isPresent(), "T's totem trade commits and her talk follows"))
                .thenWaitUntil(() -> f.await(LobbyRuntimeGameTest.heldTotems(t.player) == 1,
                        "The bought charge reaches the inventory once, through the projection: " + LobbyRuntimeGameTest.heldTotems(t.player)))
                .thenExecute(() -> {
                    var p = t.participant();
                    var was = before.get();
                    f.test.assertValueEqual(f.round().witchTotemStock(), stock.get() - 1, "The totem came out of the witch's stock");
                    f.test.assertValueEqual(p.wallet().coins(), was.wallet().coins() - TotemTrade.PRICE, "The totem cost one coin, and only that one");
                    f.test.assertValueEqual(p.merchant().totemSpend(), 0, "Buying the totem starts its spending over");
                    f.test.assertValueEqual(p.wallet().dues().spent(), was.wallet().dues().spent(), "The coin paid is no spending");
                    f.test.assertFalse(MonsterShop.isShop(t.player), "Her shop closes the moment the totem is bought");
                    var view = MerchantTalkFixtures.open(f, t.player, "After the totem");
                    f.test.assertTrue(view.talk().title().equals(WitchTalk.TITLE)
                                    && view.talk().memo().equals(java.util.Optional.of(MerchantRecord.Memo.WITCH_TOTEM_TALK)),
                            "Her talk to a first-time totem holder follows: " + view.talk().title());
                });
        MerchantTalkFixtures.talkThrough(sequence, f, t, "Her talk after the totem");
        sequence.thenExecute(() -> {
            var p = t.participant();
            f.test.assertTrue(p.merchant().seen(MerchantRecord.Memo.WITCH_TOTEM_TALK) && p.wallet().dues().rebate() == 0,
                    "Her talk is read and its rebate paid: " + p.wallet().dues());
            f.test.assertTrue(MonsterShop.isExchange(t.player), "Her talk ends in her exchange");
            t.player.closeContainer();
        });
        toTrader(sequence, f, t, "T");
        sequence.thenExecute(() -> {
            var menu = (MerchantMenu) t.player.containerMenu;
            assertNoProgress(f, t, menu);
            var supplies = menu.getOffers();
            f.test.assertTrue(supplies.stream().noneMatch(offer -> offer.getResult().is(Items.TOTEM_OF_UNDYING)), "No totem at the trader");
            f.test.assertTrue(supplies.stream().anyMatch(offer -> offer.getResult().is(Items.BELL) && !offer.isOutOfStock()),
                    "A totem holder may buy the revival supplies: " + supplies.stream().map(offer -> offer.getResult().getItem()).toList());
            f.test.assertValueEqual(supplies.size(), Emeralds.REVIVAL_SHELF.size(), "Every supply is laid out, locked or not");
            f.test.assertTrue(supplies.getFirst().getResult().is(Items.COMPASS) && supplies.getFirst().isOutOfStock()
                            && lore(supplies.getFirst()).contains("到过下界要塞或要塞后解锁")
                            && lore(supplies.getFirst()).contains("下界：还没到过下界要塞"),
                    "The 要塞指针 leads the shelf, struck out until a stronghold is reached: " + lore(supplies.getFirst()));
            var coal = supply(f, supplies, ShopOffer.COAL);
            f.test.assertTrue(!coal.isOutOfStock() && !lore(coal).contains("后解锁"), "石器时代 unlocked the coal: " + lore(coal));
            var pickaxe = supply(f, supplies, ShopOffer.IRON_PICKAXE);
            f.test.assertFalse(pickaxe.isOutOfStock(), "The crafted iron pickaxe unlocked its own");
            var helmet = supply(f, supplies, ShopOffer.IRON_HELMET);
            f.test.assertTrue(helmet.isOutOfStock() && lore(helmet).contains("合成过铁头盔后解锁（和村民换到的也算）")
                            && !lore(helmet).contains("拿到复生图腾后才能买"),
                    "A helmet never crafted stays struck out, with its unlock and no totem line: " + lore(helmet));
            var bucket = supply(f, supplies, ShopOffer.IRON_BUCKET);
            f.test.assertTrue(bucket.isOutOfStock() && lore(bucket).contains("达成过进度「来硬的」后解锁"), "来硬的 was never reached");
            t.player.closeContainer();
        });
        // Second come, second served: the engine refuses M, and M's shop strikes the totem out for want of one.
        var reply = new AtomicReference<RoundSession.Reply>();
        sequence.thenExecute(() -> {
                    m.player = m.current();
                    var p = m.participant();
                    f.session.requestTotemTrade(f.round().roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), reply::set);
                })
                .thenWaitUntil(() -> f.await(reply.get() != null && CampTransferFixtures.actionsReady(f.session), "M's totem trade answered"));
        var raced = new AtomicBoolean();
        sequence.thenExecute(() -> {
            if (stock.get() > 1) {
                // More than one totem ever returned: both get one; the race itself is the core's (TotemTradeTest).
                f.test.assertTrue(reply.get().success(), "A second totem in stock serves the second buyer: " + reply.get().message());
                System.out.println("Witch totem race skipped: " + stock.get() + " totems were in stock");
                return;
            }
            raced.set(true);
            f.test.assertTrue(!reply.get().success() && reply.get().refusal() == Refusal.TOTEM_OUT_OF_STOCK,
                    "The second buyer is refused for want of a totem: " + reply.get().refusal() + " " + reply.get().message());
            f.test.assertValueEqual(m.participant().revivalCharges(), 0, "The second buyer gets nothing");
        });
        toShop(sequence, f, m, "M again");
        sequence.thenExecute(() -> {
            if (!raced.get()) { m.player.closeContainer(); return; }
            var totem = totem(f, (MerchantMenu) m.player.containerMenu);
            var lines = lore(totem);
            f.test.assertTrue(totem.isOutOfStock() && lines.contains("女巫手上还没有复生图腾") && !lines.contains("才可以兑换"),
                    "A qualified buyer facing an empty stock sees the totem struck out and why: " + lines);
            m.player.closeContainer();
        });
    }

    /** {@code peer}, a camp monster, takes the zombie at the booths unless it chose a role this life already. */
    private static void chooseRole(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                                   String who) {
        var answer = new AtomicReference<RoundSession.Reply>();
        sequence.thenExecute(() -> {
                    peer.player = peer.current();
                    var p = peer.participant();
                    if (p.wallet().roleChosen()) { answer.set(new RoundSession.Reply(true, "chosen")); return; }
                    f.session.requestMonsterRole(f.round().roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                            MonsterRole.ZOMBIE, answer::set);
                })
                .thenWaitUntil(() -> f.await(answer.get() != null && CampTransferFixtures.actionsReady(f.session), who + " has a role"))
                .thenExecute(() -> f.test.assertTrue(peer.participant().wallet().roleChosen(), who + "'s role is chosen: " + answer.get().message()));
    }

    /**
     * Right-clicks the witch from beside her and answers whatever talk she has first (a fund still owed, say), ending in
     * her shop.
     */
    private static void toShop(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                               String who) {
        sequence.thenExecute(() -> { peer.player = peer.current(); peer.player.closeContainer(); f.clickWitch(peer); });
        MerchantTalkFixtures.talkThrough(sequence, f, peer, who + "'s talk with the witch");
        sequence.thenExecute(() -> {
            if (!MonsterShop.isShop(peer.player)) { peer.player.closeContainer(); f.clickWitch(peer); }
            f.test.assertTrue(MonsterShop.isShop(peer.player), who + " opens the witch's shop");
        });
    }

    /** The same at the wandering trader, ending in his shelf. */
    private static void toTrader(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                                 String who) {
        sequence.thenExecute(() -> { peer.player = peer.current(); peer.player.closeContainer(); f.clickTrader(peer); });
        MerchantTalkFixtures.talkThrough(sequence, f, peer, who + "'s talk with the trader");
        sequence.thenExecute(() -> {
            if (!TraderShop.isShop(peer.player)) { peer.player.closeContainer(); f.clickTrader(peer); }
            f.test.assertTrue(TraderShop.isShop(peer.player), who + " opens the trader's shelf");
        });
    }

    /**
     * Makes {@code peer}, a camp monster with a role, a qualified buyer: it buys the dearest sortie goods it may at the
     * witch, an administrator granting the coins, until its totem spending reaches the threshold with a coin to spare.
     */
    private static void qualify(GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer,
                                String who) {
        var inFlight = new AtomicBoolean();
        var refused = EnumSet.noneOf(ShopOffer.class);
        var last = new AtomicReference<String>("");
        sequence.thenExecute(() -> peer.player = peer.current()).thenWaitUntil(() -> {
            var p = peer.participant();
            var rules = f.round().rules();
            int threshold = TotemTrade.spendThreshold(rules);
            boolean done = p.merchant().totemSpend() >= threshold && p.wallet().coins() >= TotemTrade.PRICE;
            if (!done && !inFlight.get() && CampTransferFixtures.actionsReady(f.session)) {
                var wallet = p.wallet();
                int need = TotemTrade.PRICE;
                ShopOffer offer = null;
                if (p.merchant().totemSpend() < threshold) {
                    offer = java.util.Arrays.stream(ShopOffer.values())
                            .filter(o -> o.currency() == ShopOffer.Currency.COINS && o.sellableTo(p.monsterRole()) && !refused.contains(o)
                                    && wallet.bought(o) < MonsterCoins.limit(rules, o))
                            .max(java.util.Comparator.comparingInt(o -> wallet.nextPrice(rules, o))).orElse(null);
                    f.test.assertTrue(offer != null, who + " finds something left to buy: spent " + p.merchant().totemSpend() + ", refused " + refused);
                    need += wallet.nextPrice(rules, offer);
                }
                inFlight.set(true);
                if (wallet.coins() < need) {
                    f.session.admin().adminCoins(f.round().roundId(), p.id(), p.lifeSequence(), wallet.coins(), need - wallet.coins(),
                            "gametest", "女巫图腾交易测试", answer -> { last.set(answer.message()); inFlight.set(false); });
                } else {
                    var bought = offer;
                    f.session.requestShopPurchase(f.round().roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), bought,
                            wallet.nextPrice(rules, bought), answer -> {
                                if (!answer.success()) refused.add(bought);
                                last.set(bought + ": " + answer.message());
                                inFlight.set(false);
                            });
                }
            }
            f.await(done && !inFlight.get() && CampTransferFixtures.actionsReady(f.session),
                    who + " spends its way to the totem: " + p.merchant().totemSpend() + "/" + threshold + ", last " + last.get());
        });
    }

    /** A camp merchant shows no level, experience bar or restock tooltip, on the server's menu and in the packet the client got. */
    private static void assertNoProgress(LobbyRuntimeGameTest.Fixture f, LobbyRuntimeGameTest.Fixture.Peer peer, MerchantMenu menu) {
        f.test.assertTrue(!menu.showProgressBar() && !menu.canRestock() && menu.getTraderXp() == 0,
                "The shelf shows no bar and never the restock tooltip");
        var sent = peer.client.packets(ClientboundMerchantOffersPacket.class).stream()
                .filter(packet -> packet.getContainerId() == menu.containerId).reduce((first, second) -> second).orElse(null);
        f.test.assertTrue(sent != null && sent.getVillagerLevel() == 1 && sent.getVillagerXp() == 0
                        && !sent.showProgress() && !sent.canRestock(),
                "The client is sent level 1, no experience and no bar: " + (sent == null ? "nothing" : sent.getVillagerLevel()
                        + "/" + sent.getVillagerXp() + "/" + sent.showProgress() + "/" + sent.canRestock()));
    }

    /** The totem: always the first on the witch's shelf. */
    private static MerchantOffer totem(LobbyRuntimeGameTest.Fixture f, MerchantMenu menu) {
        var offers = menu.getOffers();
        f.test.assertFalse(offers.isEmpty(), "The shelf has trades");
        var first = offers.getFirst();
        f.test.assertTrue(first.getResult().is(Items.TOTEM_OF_UNDYING) && RevivalTotems.is(first.getResult()),
                "The revival totem is the first trade on the witch's shelf");
        f.test.assertValueEqual(first.getCostA().getCount(), TotemTrade.PRICE, "The totem costs one coin");
        f.test.assertTrue(first.getCostA().is(Items.AMETHYST_SHARD), "The totem is paid in monster coins");
        return first;
    }

    /** The trader's trade of {@code offer}, by its place in the shelf's fixed order. */
    private static MerchantOffer supply(LobbyRuntimeGameTest.Fixture f, java.util.List<MerchantOffer> supplies,
                                        dev.rushorrot.core.round.ShopOffer offer) {
        var trade = supplies.get(Emeralds.REVIVAL_SHELF.indexOf(offer));
        f.test.assertTrue(trade.getResult().is(dev.rushorrot.revival.RevivalSupplies.bundle(offer).getItem()), offer + " is in its place");
        return trade;
    }

    private static String lore(MerchantOffer offer) {
        return String.join("\n", offer.getResult().getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream()
                .map(Component::getString).toList());
    }
}
