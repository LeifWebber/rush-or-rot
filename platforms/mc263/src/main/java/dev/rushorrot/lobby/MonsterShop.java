package dev.rushorrot.lobby;

import static dev.rushorrot.notice.ItemText.number;

import dev.rushorrot.core.lobby.WitchTalk;
import dev.rushorrot.core.lobby.WitchTotemText;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.core.round.BowArm;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.round.RoundSession;
import java.util.*;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;

/**
 * The camp witch (docs/plan/复生补给解锁与商人对话.md 3): her talks ({@link WitchTalk}, drawn by {@link MerchantDialog}),
 * her shop of the revival totem and sortie goods for monster coins, and, for a monster holding a totem, her exchange of
 * coins for emeralds; both on the native trading screen the camp merchants share ({@link CampTrades}). Also the
 * catalogue of goods both merchants and the camp projection show.
 */
public final class MonsterShop {
    private MonsterShop() {}

    /** Whether {@code player} has the witch's screen open. */
    public static boolean isShop(ServerPlayer player) { return CampTrades.isOpen(player, Witch.class); }

    /**
     * What the camp merchants sell, also used for the camp projection of paid goods. {@code role} picks between the
     * undead's potion of harming and the creeper's potion of healing.
     */
    public static ItemStack goods(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role) {
        return goods(offer, rules, role, 0, dev.rushorrot.core.round.Deeds.NONE);
    }

    /** A revival supply as {@code deeds}' owner sees it: the 要塞指针 says which of its targets that participant has. */
    public static ItemStack goods(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role,
                                  dev.rushorrot.core.round.Deeds deeds) {
        return goods(offer, rules, role, 0, deeds);
    }

    /** A witch potion as a sortie carries it: the shop's name, and the drinking line ahead of the witch's notes. */
    public static ItemStack sortiePotion(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role) {
        var stack = dev.rushorrot.monster.MonsterPotions.bottle(offer, rules, role);
        stack.set(DataComponents.CUSTOM_NAME, name(offer, role));
        var lines = new ArrayList<String>();
        lines.add("按住右键喝下");
        lines.addAll(dev.rushorrot.monster.MonsterPotions.notes(offer));
        return dev.rushorrot.notice.ItemText.lore(stack, lines);
    }

    private static Component name(ShopOffer offer, MonsterRole role) {
        var color = offer.potionBox().map(box -> switch (box) {
            case COMMON -> ChatFormatting.WHITE; case RARE -> ChatFormatting.AQUA; case EPIC -> ChatFormatting.LIGHT_PURPLE;
        }).orElse(offer.key() ? ChatFormatting.AQUA : offer.permanent() ? ChatFormatting.LIGHT_PURPLE
                : offer.revival() ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
        return Component.literal(offer.potion()
                ? dev.rushorrot.monster.MonsterPotions.title(offer, role) : offer.title())
                .withStyle(Style.EMPTY.withItalic(false).withColor(color));
    }

    /**
     * {@code owned} names the next soulcatcher step, bow upgrade level or longer blessing; other goods ignore it.
     * {@code deeds} are the buyer's, read only by the 要塞指针.
     */
    static ItemStack goods(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role, int owned,
                           dev.rushorrot.core.round.Deeds deeds) {
        int arrows = rules.intValue(MonsterCoins.ARROWS_PER_BUNDLE);
        var stack = offer.potion() ? dev.rushorrot.monster.MonsterPotions.bottle(offer, rules, role) : switch (offer) {
            case ADULT_EGG, BABY_EGG -> campEgg();
            case MONSTER_BOX -> {
                var box = campEgg();
                box.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
                yield box;
            }
            case SLOWNESS_ARROWS -> PotionContents.createItemStack(Items.TIPPED_ARROW, Potions.SLOWNESS).copyWithCount(arrows);
            case POISON_ARROWS -> PotionContents.createItemStack(Items.TIPPED_ARROW, Potions.POISON).copyWithCount(arrows);
            case TRIAL_KEY -> new ItemStack(Items.TRIAL_KEY);
            case OMINOUS_KEY -> new ItemStack(Items.OMINOUS_TRIAL_KEY);
            case SOULCATCHER_TIER -> new ItemStack(Items.DYED_BUNDLE.pick(SOULCATCHER_COLORS[Math.min(owned + 1, 3)]));
            case SOULCATCHER_CAPACITY -> counted(new ItemStack(Items.BUNDLE), MonsterCoins.soulcatcherCapacity(rules, owned + 1));
            case ARMS_ASSAULT, ARMS_STEADY, ARMS_HEAVY -> armsIcon(owned + 2);
            case BONUS_CHEST -> new ItemStack(Items.CHEST);
            case LONGER_BLESSING -> new ItemStack(Items.ENCHANTED_GOLDEN_APPLE);
            default -> {
                if (!offer.revival()) throw new IllegalArgumentException("A witch potion is brewed by MonsterPotions: " + offer);
                yield dev.rushorrot.revival.RevivalSupplies.bundle(offer);
            }
        };
        stack.set(DataComponents.CUSTOM_NAME, name(offer, role));
        var lore = new ArrayList<Component>(dev.rushorrot.notice.ItemText.lines(
                BowArm.of(offer).map(arm -> armsDescription(arm, owned + 2, rules)).orElseGet(() -> description(offer, owned, deeds))));
        for (var note : dev.rushorrot.monster.MonsterPotions.notes(offer))
            lore.add(Component.literal(note).withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GRAY)));
        boolean arms = BowArm.of(offer).isPresent();
        if (offer.permanent()) lore.add(footnote("本轮以" + (arms ? "骷髅" : "僵尸") + "出击时一直有效 · ").append(
                Component.literal("复生后清空").withStyle(dev.rushorrot.notice.Notices.KEY)));
        if (arms) {
            lore.add(footnote("三个专武共用一条价格阶梯"));
            lore.add(footnote("追的星级越低，伤害、拉弓和间隔的提升越少；弹道不变"));
        }
        if (offer.revival()) lore.add(footnote("复生后可用"));
        stack.set(DataComponents.LORE, new ItemLore(lore));
        return stack;
    }

    /** The goods' closing note, quieter than the description above it. */
    private static net.minecraft.network.chat.MutableComponent footnote(String text) {
        return Component.literal(text).withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.DARK_GRAY));
    }

    /**
     * A zombie spawn egg as the camp shows it. The camp is peaceful, where the native tooltip of a hostile mob's egg
     * adds "disabled in peaceful" from its entity data; the witch sells it for the sortie, so that line is hidden.
     */
    private static ItemStack campEgg() {
        var egg = new ItemStack(Items.ZOMBIE_SPAWN_EGG);
        egg.set(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT.withHidden(DataComponents.ENTITY_DATA, true));
        return egg;
    }

    private static final net.minecraft.world.item.DyeColor[] SOULCATCHER_COLORS = {net.minecraft.world.item.DyeColor.WHITE,
            net.minecraft.world.item.DyeColor.YELLOW, net.minecraft.world.item.DyeColor.CYAN, net.minecraft.world.item.DyeColor.PURPLE};
    private static final String[] SOULCATCHER_STEPS = {
            "升为**罕见拘魂袋**：可收编骷髅类、蜘蛛类、蠹虫、末影螨、史莱姆、岩浆怪、幻翼",
            "升为**稀有拘魂袋**：可收编苦力怕、女巫、掠夺者、卫道士、凋灵骷髅、烈焰人、猪灵、疣猪兽及中立与被动生物",
            "升为**史诗拘魂袋**：可收编唤魔者、劫掠兽、猪灵蛮兵、旋风人、恶魂、恼鬼、凋灵、监守者、远古守卫者"};

    /**
     * A bow upgrade's icon: a glinting bow counting the level the purchase reaches. It glints as the upgraded bow does
     * on the sortie ({@link dev.rushorrot.monster.MonsterBowDisplay}), apart from a plain bow. A bow takes damage, and
     * vanilla refuses a stack that both takes damage and stacks (ItemStack.validateComponents), so this one is made
     * unbreakable in the sense of having no durability at all; it is only ever shown on the shelf.
     */
    private static ItemStack armsIcon(int level) {
        var bow = new ItemStack(Items.BOW);
        bow.remove(DataComponents.MAX_DAMAGE);
        bow.remove(DataComponents.DAMAGE);
        bow.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return counted(bow, Math.min(level, BowArm.MAX_LEVEL));
    }

    /**
     * A shelf icon showing {@code count} in the native stack count, for goods that never stack (a bow, a bundle). Only
     * ever shown on the shelf; {@code count} stays within a native stack (1 to 99).
     */
    private static ItemStack counted(ItemStack icon, int count) {
        icon.set(DataComponents.MAX_STACK_SIZE, count);
        icon.setCount(count);
        return icon;
    }

    /**
     * What a bow upgrade to {@code level} brings, at its full gain against five stars, read from core's tables
     * ({@link BowArms}), then the skill the direction's top level grants. Every level says so, not only the last: a
     * buyer reads what the direction leads to before paying for the levels on the way (docs/plan/骷髅专武.md 第 5 节).
     * The longest charge reads as the experience bar counts it, the full draw included ({@link BowProfile#chargeMillis}).
     */
    private static List<String> armsDescription(BowArm arm, int level, dev.rushorrot.core.config.RulesConfig rules) {
        level = Math.min(level, BowArm.MAX_LEVEL);
        var lines = new ArrayList<String>();
        lines.add("升到 **" + level + "** 级");
        lines.add(switch (arm) {
            case ASSAULT -> {
                int draw = new BowArms(level, 1, 1).profile(ruleDrawTicks(rules), 0, 3, dev.rushorrot.core.round.Bounty.MAX_STARS)
                        .fullDrawTicks();
                yield "拉满 **" + number(draw / 20.0) + "** 秒 · 射后间隔 **−" + percent(BowArms.assaultRestCut(level))
                        + "** · 散布 **+" + number(BowArms.assaultSpread(level)) + "**";
            }
            case STEADY -> "箭速 **" + number(BowProfile.BASE_VELOCITY + BowArms.steadyVelocity(level))
                    + "** · 难度散布 **−" + percent(BowArms.steadySpreadCut(level)) + "** · 拉满和射后间隔 **−"
                    + number(BowArms.steadyTicks(level)) + "** tick · 伤害 **+" + percent(BowArms.steadyDamage(level)) + "**";
            case HEAVY -> {
                var bow = new BowArms(1, 1, level).profile(ruleDrawTicks(rules), 0, 3, dev.rushorrot.core.round.Bounty.MAX_STARS);
                yield "拉满后继续按住可**超蓄**，最长蓄力 **" + number(bow.chargeMillis(bow.maxCharge()) / 1000.0)
                        + "** 秒 · 蓄满伤害 **+" + percent(bow.shot(bow.maxCharge()).damageMultiplier() - 1) + "**";
            }
        });
        var skill = arm.skill();
        lines.add("升满获得**" + skillName(skill) + "**：" + switch (skill) {
            case QUIVER -> "随时间攒箭，潜行时单击右键射出满蓄的一箭";
            case GATHER -> "射中人类额外获得怪物币";
            case BREATH -> "潜行时蓄力加倍";
        });
        return lines;
    }

    private static String skillName(BowSkill skill) {
        return switch (skill) { case QUIVER -> "备箭"; case GATHER -> "采集"; case BREATH -> "屏息"; };
    }

    /** The rules' full draw of a skeleton's bow. */
    private static int ruleDrawTicks(dev.rushorrot.core.config.RulesConfig rules) {
        return rules.intValue("skeleton.bowChargeTicks");
    }

    private static String percent(double share) { return Math.round(share * 100) + "%"; }

    /** The goods' description in {@link dev.rushorrot.notice.Notices} markup, one line per element. */
    private static List<String> description(ShopOffer offer, int owned, dev.rushorrot.core.round.Deeds deeds) {
        if (offer.potion()) return List.of("**下次出击**时带上，自己喝");
        if (offer.revival()) {
            var lines = new ArrayList<>(dev.rushorrot.core.lobby.TraderShelfText.explanation(offer, deeds));
            // "1:30 → **2:40**": the blessing this purchase brings, from what the life already has.
            if (offer == ShopOffer.LONGER_BLESSING) lines.add(clock(dev.rushorrot.core.round.MerchantRecord.BLESSING_MILLIS
                    + dev.rushorrot.core.round.MerchantRecord.BLESSING_STEP_MILLIS * owned) + " → " + dev.rushorrot.notice.Notices.key(clock(Math.min(
                    dev.rushorrot.core.round.MerchantRecord.MAX_BLESSING_MILLIS, dev.rushorrot.core.round.MerchantRecord.BLESSING_MILLIS
                    + dev.rushorrot.core.round.MerchantRecord.BLESSING_STEP_MILLIS * (owned + 1)))));
            return lines;
        }
        return switch (offer) {
            case ADULT_EGG -> List.of("下次出击多带 **1 枚成年僵尸刷怪蛋**");
            case BABY_EGG -> List.of("下次出击多带 **1 枚幼年僵尸刷怪蛋**");
            case MONSTER_BOX -> List.of("下次出击多带 **1 个怪物盲盒**", dev.rushorrot.monster.MonsterBox.TAGLINE);
            case SLOWNESS_ARROWS, POISON_ARROWS -> List.of("**下次出击**时带上，射一箭消耗**一支**");
            case TRIAL_KEY -> List.of("在庭院的**试炼宝库**开出一件装备");
            case OMINOUS_KEY -> List.of("在庭院的**不祥宝库**开出一件装备，**奖池更好**");
            case SOULCATCHER_TIER -> List.of(SOULCATCHER_STEPS[Math.min(owned, SOULCATCHER_STEPS.length - 1)]);
            case SOULCATCHER_CAPACITY -> List.of("拘魂袋**多装 1 只**生物");
            default -> throw new IllegalArgumentException("A witch potion is described above: " + offer);
        };
    }

    /** "1:30", "5:00". */
    static String clock(long millis) {
        long seconds = millis / 1000;
        return seconds / 60 + ":" + String.format("%02d", seconds % 60);
    }

    /** A right click on the witch: whatever her talk decides for this monster (3.1), once it is one she deals with. */
    public static void open(ServerPlayer player) {
        var buyer = trading(player).orElse(null);
        if (buyer == null) return;
        // Eligible means waiting in the camp, the only role her talk is decided for.
        MerchantDialog.visit(player, buyer, MerchantDialog.Merchant.WITCH, WitchTalk.visit(buyer.participant()));
    }

    /** Her shop, also opened by a talk's last button: the totem, then sortie goods for the role chosen at the booths. */
    static void openShop(ServerPlayer player) {
        var buyer = trading(player).orElse(null);
        if (buyer == null) return;
        // A talk's button can be sent from anywhere; only a player standing at the witch is served.
        if (!CampTrades.near(player, LobbyFunction.MERCHANT)) return;
        var p = buyer.participant();
        if (p.revivalEntitled()) { openExchange(player); return; }
        if (!p.wallet().roleChosen()) {
            Notices.hint(player, "女巫：先去展位选个角色，再来找我"); sound(player, SoundEvents.WITCH_AMBIENT); return;
        }
        CampTrades.open(new Witch(player, p.monsterRole()), buyer);
    }

    /** Her exchange for a monster holding a totem (3.7): two monster coins for one emerald, as many as it likes. */
    static void openExchange(ServerPlayer player) {
        var buyer = trading(player).orElse(null);
        if (buyer == null || !CampTrades.near(player, LobbyFunction.MERCHANT)) return;
        if (!buyer.participant().revivalEntitled()) { openShop(player); return; }
        CampTrades.open(new Exchange(player), buyer);
    }

    /** Whether {@code player} has the witch's exchange open. */
    public static boolean isExchange(ServerPlayer player) { return CampTrades.isOpen(player, Exchange.class); }

    /**
     * The moment the totem was bought (3.1): her shop closes, and her talk for a monster that now holds one follows,
     * decided on the committed record the purchase left. The commit usually closed her shop already: it serves no
     * totem holder ({@link CampTrades#onCommitted}). A buyer that opened another screen while the purchase was being
     * committed keeps that screen; the same talk waits for its next right click on her.
     */
    private static void totemBought(ServerPlayer player) {
        if (isShop(player)) player.closeContainer();
        else if (player.containerMenu != player.inventoryMenu) return;
        var buyer = CampTrades.buyer(player).filter(b -> b.access().eligible(player)).orElse(null);
        if (buyer == null || !buyer.participant().revivalEntitled()) return;
        MerchantDialog.visit(player, buyer, MerchantDialog.Merchant.WITCH, WitchTalk.afterTotemBought(buyer.participant()));
    }

    /** What the witch is paid in: projected monster coins, matched by the projection's own marks only. */
    private static ItemCost coins(int count) {
        return new ItemCost(Items.AMETHYST_SHARD, count).withComponents(builder -> builder
                .expect(DataComponents.CUSTOM_DATA, CampKit.coin(1).get(DataComponents.CUSTOM_DATA))
                .expect(DataComponents.CUSTOM_NAME, CampKit.coinName()));
    }

    /** The buyer the witch deals with: a camp monster; anyone else is told so. */
    private static Optional<CampTrades.Buyer> trading(ServerPlayer player) {
        var buyer = CampTrades.buyer(player).filter(b -> b.access().eligible(player));
        if (buyer.isEmpty()) { Notices.hint(player, "女巫：我只和庭院里待命的怪物做生意"); sound(player, SoundEvents.WITCH_AMBIENT); }
        return buyer;
    }

    private static void sound(ServerPlayer player, SoundEvent sound) { CampTrades.sound(player, sound); }

    /** The witch's shelf: the revival totem first (docs/plan/复生补给解锁与商人对话.md 6), then the role's sortie goods. */
    private static final class Witch extends CampTrades.Shelf {
        private final MonsterRole role;

        Witch(ServerPlayer player, MonsterRole role) { super(player); this.role = role; }

        @Override String title() { return "女巫商人"; }

        @Override void stock(RoundSnapshot round, Participant buyer) {
            var rules = round.rules();
            // Always on the shelf, first: struck out with every reason that holds until the buyer may take it.
            var shelf = WitchTotemText.shelf(TotemTrade.availability(round, buyer.id()), round.witchTotemStock(),
                    TotemTrade.spendThreshold(rules));
            var totem = new MerchantOffer(payment(TotemTrade.PRICE), Optional.empty(),
                    dev.rushorrot.revival.RevivalTotems.offered(shelf.lore()), shelf.soldOut() ? 1 : 0, 1, 0, 0);
            add(totem, shelf.soldOut() ? null : (session, r, p, reply) ->
                    session.requestTotemTrade(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), answer -> {
                        reply.accept(answer);
                        if (answer.success()) totemBought(player);
                    }));
            for (var offer : ShopOffer.values()) {
                if (offer.currency() != ShopOffer.Currency.COINS || !offer.sellableTo(role)) continue;
                int bought = buyer.wallet().bought(offer), limit = MonsterCoins.limit(rules, offer);
                int base = MonsterCoins.price(rules, offer, 0);
                // A sold-out offer shows the price it last sold at; a shared ladder prices by all of its members' purchases.
                int ladder = buyer.wallet().ladderBought(offer);
                int price = MonsterCoins.price(rules, offer, bought >= limit ? Math.max(0, ladder - 1) : ladder);
                var trade = priced(base, price, goods(offer, rules, role, Math.min(bought, limit - 1), dev.rushorrot.core.round.Deeds.NONE),
                        Math.min(bought, limit), limit);
                add(trade, new CampTrades.Deal() {
                    @Override public void send(RoundSession session, RoundSnapshot r, Participant p,
                                               java.util.function.Consumer<RoundSession.Reply> reply) {
                        session.requestShopPurchase(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                                offer, price, reply);
                    }
                });
            }
        }

        @Override ItemCost payment(int count) { return coins(count); }

        /** The witch serves the role she stocked for, and nobody holding a totem: they get her exchange instead. */
        @Override boolean serves(Participant buyer) {
            return !buyer.revivalEntitled() && buyer.monsterRole() == role && buyer.wallet().roleChosen();
        }

        @Override boolean near(ServerPlayer player) { return CampTrades.near(player, LobbyFunction.MERCHANT); }

        /** Her totem stock and the buyer's spending and coins decide the totem's row; the goods follow what was bought. */
        @Override boolean changed(RoundSnapshot before, RoundSnapshot after, Participant was, Participant now) {
            return was.revivalEntitled() != now.revivalEntitled() || !was.wallet().bought().equals(now.wallet().bought())
                    || before.witchTotemStock() != after.witchTotemStock()
                    || was.merchant().totemSpend() != now.merchant().totemSpend() || was.wallet().coins() != now.wallet().coins();
        }

        @Override SoundEvent yes() { return SoundEvents.WITCH_CELEBRATE; }
        @Override SoundEvent no() { return SoundEvents.VILLAGER_NO; }
        @Override String refused() { return MerchantDialog.Merchant.WITCH.refused; }
    }

    /**
     * Her exchange (3.7): {@link Emeralds#COINS_PER_EMERALD} monster coins for a camp emerald, never sold out, first one
     * at a time, then as many as one trade takes ({@link Emeralds#exchangeBatch}). A shift-click on either exchanges every
     * coin that makes a whole emerald. It is no spending, so it neither grows the totem's spending nor any rebate.
     *
     * <p>Both trades are always listed: the native screen reads its selected row without a bounds check, so a row that
     * came and went with the balance could crash the buyer's client.
     */
    private static final class Exchange extends CampTrades.Shelf {
        private static final String SHIFT_ALL = "按住 " + Notices.key("Shift") + " 点击：把怪物币全部换成绿宝石";

        Exchange(ServerPlayer player) { super(player); }

        @Override String title() { return "女巫商人"; }

        @Override void stock(RoundSnapshot round, Participant buyer) {
            CampTrades.Deal all = (session, r, p, reply) -> exchange(session, r, p, Math.max(1, Emeralds.exchangeAll(held(p))), reply);
            add(new MerchantOffer(payment(Emeralds.COINS_PER_EMERALD), Optional.empty(),
                            dev.rushorrot.notice.ItemText.lore(CampKit.emerald(1), SHIFT_ALL), 0, Integer.MAX_VALUE, 0, 0),
                    (session, r, p, reply) -> exchange(session, r, p, 1, reply), all);
            int price = Emeralds.exchangeBatch(held(buyer)), emeralds = price / Emeralds.COINS_PER_EMERALD;
            var lore = price == MonsterCoins.MAX_PRICE
                    ? List.of("一次最多换 " + Notices.key(emeralds) + " 颗", SHIFT_ALL) : List.of(SHIFT_ALL);
            add(priced(price, price, dev.rushorrot.notice.ItemText.lore(CampKit.emerald(emeralds), lore), 0, Integer.MAX_VALUE),
                    (session, r, p, reply) -> exchange(session, r, p, emeralds, reply), all);
        }

        /** The coins {@code buyer} holds, less those on their way to the ground: what the backpack shows to pay with. */
        private int held(Participant buyer) {
            return Math.max(0, buyer.wallet().coins() - CampTransfers.pending(player));
        }

        private static void exchange(RoundSession session, RoundSnapshot round, Participant buyer, int emeralds,
                                     java.util.function.Consumer<RoundSession.Reply> reply) {
            session.requestEmeraldExchange(round.roundId(), buyer.id(), buyer.lifeSequence(), buyer.monsterDeploymentSequence(),
                    emeralds, reply);
        }

        @Override ItemCost payment(int count) { return coins(count); }

        /** Only a monster holding a totem. */
        @Override boolean serves(Participant buyer) { return buyer.revivalEntitled(); }

        @Override boolean near(ServerPlayer player) { return CampTrades.near(player, LobbyFunction.MERCHANT); }

        @Override boolean changed(RoundSnapshot before, RoundSnapshot after, Participant was, Participant now) {
            return was.revivalEntitled() != now.revivalEntitled() || was.wallet().coins() != now.wallet().coins()
                    || was.wallet().emeralds() != now.wallet().emeralds();
        }

        @Override SoundEvent yes() { return SoundEvents.WITCH_CELEBRATE; }
        @Override SoundEvent no() { return SoundEvents.VILLAGER_NO; }
        @Override String refused() { return MerchantDialog.Merchant.WITCH.refused; }
    }
}
