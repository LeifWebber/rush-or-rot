package dev.rushorrot.lobby;

import static dev.rushorrot.notice.ItemText.number;

import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.BowArm;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

/**
 * The camp witch's native trading screen. Coins in the payment slots are projections; taking the
 * result commits the purchase durably instead of handing out an item, and the wallet carries the
 * goods into the next sortie.
 *
 * <p>The sortie shelf wears the native villager level: its experience is the buyer's net spending at the witch
 * ({@link dev.rushorrot.core.round.Participant#totemSpending}, across its monster lives since it last bought a totem,
 * as a villager remembers its trades), and at the last level her revival totem trade opens
 * ({@link TotemTrade}). A bought totem reaches the inventory through the revival projection like any other charge.
 */
public final class MonsterShop {
    private static final Map<MinecraftServer, CampAccess> INSTANCES = new IdentityHashMap<>();
    private static final double REACH = 8;

    private MonsterShop() {}

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, access); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    public static boolean isShop(ServerPlayer player) { return player.containerMenu instanceof ShopMenu; }

    /**
     * What the witch sells, also used for the camp projection of paid goods. {@code role} picks between the undead's
     * potion of harming and the creeper's potion of healing.
     */
    public static ItemStack goods(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role) {
        return goods(offer, rules, role, 0, dev.rushorrot.core.round.MonsterWallet.EMPTY);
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
     * {@code owned} names the next soulcatcher step or bow upgrade level; other goods ignore it. The bow upgrades read
     * from {@code wallet} which sneaking skill the buyer already has.
     */
    private static ItemStack goods(ShopOffer offer, dev.rushorrot.core.config.RulesConfig rules, MonsterRole role, int owned,
                                   dev.rushorrot.core.round.MonsterWallet wallet) {
        int arrows = MonsterCoins.amount(rules, MonsterCoins.ARROWS_PER_BUNDLE);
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
            case SOULCATCHER_CAPACITY -> new ItemStack(Items.BUNDLE);
            case ARMS_ASSAULT, ARMS_STEADY, ARMS_HEAVY -> armsIcon(owned + 2);
            case BONUS_CHEST -> new ItemStack(Items.CHEST);
            case LONGER_BLESSING -> new ItemStack(Items.ENCHANTED_GOLDEN_APPLE);
            case IRON_BUCKET, OAK_LOGS, COAL, IRON_PICKAXE, SHIELD, ARROWS, FLINT_AND_STEEL, BELL, BREAD -> dev.rushorrot.revival.RevivalSupplies.bundle(offer);
            default -> throw new IllegalArgumentException("A witch potion is brewed by MonsterPotions: " + offer);
        };
        stack.set(DataComponents.CUSTOM_NAME, name(offer, role));
        var lore = new ArrayList<Component>(dev.rushorrot.notice.ItemText.lines(
                BowArm.of(offer).map(arm -> armsDescription(arm, owned + 2, rules, wallet)).orElseGet(() -> description(offer, owned))));
        for (var note : dev.rushorrot.monster.MonsterPotions.notes(offer))
            lore.add(Component.literal(note).withStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GRAY)));
        boolean arms = BowArm.of(offer).isPresent();
        if (offer.permanent()) lore.add(footnote("本轮以" + (arms ? "骷髅" : "僵尸") + "出击时一直有效 · ").append(
                Component.literal("复生后清空").withStyle(dev.rushorrot.notice.Notices.KEY)));
        if (arms) {
            lore.add(footnote("三个专武共用一条价格阶梯"));
            lore.add(footnote("追 ★5 时完全发挥，星级越低提升越少"));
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
     * A bow upgrade's icon: a bow counting the level the purchase reaches. A bow takes damage, and vanilla refuses a
     * stack that both takes damage and stacks (ItemStack.validateComponents), so this one is made unbreakable in the
     * sense of having no durability at all; it is only ever shown on the shelf.
     */
    private static ItemStack armsIcon(int level) {
        var bow = new ItemStack(Items.BOW);
        bow.remove(DataComponents.MAX_DAMAGE);
        bow.remove(DataComponents.DAMAGE);
        bow.set(DataComponents.MAX_STACK_SIZE, BowArm.MAX_LEVEL);
        bow.setCount(Math.min(level, BowArm.MAX_LEVEL));
        return bow;
    }

    /**
     * What a bow upgrade to {@code level} brings, at its full gain against five stars, read from core's tables
     * ({@link BowArms}), then the skill the direction's top level grants, or why it will grant none. Every level says
     * so, not only the last: a buyer reads what the direction leads to, and that a bow keeps only the first of its two
     * sneaking skills, before paying for the levels on the way (docs/plan/骷髅专武.md 第 5 节). The longest charge reads
     * as the experience bar counts it, the full draw included ({@link BowProfile#chargeMillis}).
     */
    private static List<String> armsDescription(BowArm arm, int level, dev.rushorrot.core.config.RulesConfig rules,
                                                dev.rushorrot.core.round.MonsterWallet wallet) {
        level = Math.min(level, BowArm.MAX_LEVEL);
        var lines = new ArrayList<String>();
        lines.add("升到 **" + level + "** 级");
        lines.add(switch (arm) {
            case ASSAULT -> {
                int draw = new BowArms(level, 1, 1, Set.of()).profile(ruleDrawTicks(rules), 0, 3, dev.rushorrot.core.round.Bounty.MAX_STARS)
                        .fullDrawTicks();
                yield "拉满 **" + number(draw / 20.0) + "** 秒 · 射后间隔 **−" + percent(BowArms.assaultRestCut(level))
                        + "** · 散布 **+" + number(BowArms.assaultSpread(level)) + "**";
            }
            case STEADY -> "箭速 **" + number(BowProfile.BASE_VELOCITY + BowArms.steadyVelocity(level))
                    + "** · 难度散布 **−" + percent(BowArms.steadySpreadCut(level)) + "** · 拉满和射后间隔 **−"
                    + number(BowArms.steadyTicks(level)) + "** tick · 伤害 **×" + number(1 + BowArms.steadyDamage(level)) + "**";
            case HEAVY -> "拉满后继续按住可**超蓄**，最长蓄力 **" + number(1 + BowArms.heavyOverdraw(level)) + "** 秒";
        });
        var skill = arm.skill();
        var earlier = wallet.sneakSkill().filter(had -> skill.sneak() && had != skill);
        if (earlier.isPresent()) {
            lines.add("已有" + skillName(earlier.get()) + "，升满不会获得" + skillName(skill));
            return lines;
        }
        lines.add("升满获得**" + skillName(skill) + "**：" + switch (skill) {
            case QUIVER -> "潜行拉满松手后 " + BowProfile.QUIVER_TICKS / 20 + " 秒内，右键连射，共 " + BowProfile.QUIVER_ARROWS + " 支";
            case GATHER -> "射中人类额外获得怪物币";
            case BREATH -> "潜行时蓄力加倍";
        });
        if (skill.sneak() && wallet.sneakSkill().isEmpty()) lines.add("备箭和屏息只能有一个，先升满的方向才有");
        return lines;
    }

    private static String skillName(BowSkill skill) {
        return switch (skill) { case QUIVER -> "备箭"; case GATHER -> "采集"; case BREATH -> "屏息"; };
    }

    /** The rules' full draw of a skeleton's bow; 20 ticks, a native bow's, where the round predates it. */
    private static int ruleDrawTicks(dev.rushorrot.core.config.RulesConfig rules) {
        return (int) Math.round(rules.combatValues().getOrDefault("skeleton.bowChargeTicks", 20.0));
    }

    private static String percent(double share) { return Math.round(share * 100) + "%"; }

    /** The goods' description in {@link dev.rushorrot.notice.Notices} markup, one line per element. */
    private static List<String> description(ShopOffer offer, int owned) {
        if (offer.potion()) return List.of("**下次出击**时带上，自己喝");
        return switch (offer) {
            case ADULT_EGG -> List.of("下次出击多带 **1 枚成年僵尸刷怪蛋**");
            case BABY_EGG -> List.of("下次出击多带 **1 枚幼年僵尸刷怪蛋**");
            case MONSTER_BOX -> List.of("下次出击多带 **1 个怪物盲盒**", dev.rushorrot.monster.MonsterBox.TAGLINE);
            case SLOWNESS_ARROWS, POISON_ARROWS -> List.of("**下次出击**时带上，射一箭消耗**一支**");
            case TRIAL_KEY -> List.of("在庭院的**试炼宝库**开出一件装备");
            case OMINOUS_KEY -> List.of("在庭院的**不祥宝库**开出一件装备，**奖池更好**");
            case SOULCATCHER_TIER -> List.of(SOULCATCHER_STEPS[Math.min(owned, SOULCATCHER_STEPS.length - 1)]);
            case SOULCATCHER_CAPACITY -> List.of("拘魂袋**多装 1 只**生物");
            case BONUS_CHEST -> List.of("**落地时**在身旁放一个原版奖励箱：工具、食物和木头");
            case LONGER_BLESSING -> List.of("图腾之力庇护 " + clock(dev.rushorrot.core.round.WitchRecord.BLESSING_MILLIS
                    + dev.rushorrot.core.round.WitchRecord.BLESSING_STEP_MILLIS * owned) + " → " + dev.rushorrot.notice.Notices.key(clock(Math.min(
                    dev.rushorrot.core.round.WitchRecord.MAX_BLESSING_MILLIS, dev.rushorrot.core.round.WitchRecord.BLESSING_MILLIS
                    + dev.rushorrot.core.round.WitchRecord.BLESSING_STEP_MILLIS * (owned + 1)))));
            case IRON_BUCKET, OAK_LOGS, COAL, IRON_PICKAXE, ARROWS, FLINT_AND_STEEL, BREAD -> List.of("复生时放进背包");
            case BELL -> List.of("复生时放进背包", "敲响后，**附近的怪物玩家发光**");
            case SHIELD -> List.of("复生时放进**副手**");
            default -> throw new IllegalArgumentException("A witch potion is described above: " + offer);
        };
    }

    /** "1:30", "5:00". */
    static String clock(long millis) {
        long seconds = millis / 1000;
        return seconds / 60 + ":" + String.format("%02d", seconds % 60);
    }

    /** A right click on the witch: her guide the first time this round, her shop afterwards. */
    public static void open(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        var r = access == null ? null : access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (!trading(player, access, r, p)) return;
        if (WitchGuide.pending(access, r, p)) { sound(player, SoundEvents.WITCH_AMBIENT); WitchGuide.show(player, access, r, p); return; }
        openShop(player);
    }

    /**
     * The shop itself, also opened by the guide's last page. A monster holding a revival totem can only go back to the
     * race, so it is offered the revival supplies and nothing else.
     */
    static void openShop(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        var r = access == null ? null : access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (!trading(player, access, r, p)) return;
        // The guide's button can be sent from anywhere; only a player standing at the witch is served.
        if (!nearMerchant(player)) return;
        boolean revival = p.revivalEntitled();
        if (!revival && !p.wallet().roleChosen()) {
            dev.rushorrot.notice.Notices.hint(player, "女巫：先去展位选个角色，再来找我"); sound(player, SoundEvents.WITCH_AMBIENT); return;
        }
        var trader = new Trader(player, p.monsterRole(), revival);
        trader.rebuild(r, p);
        var id = player.openMenu(new SimpleMenuProvider((containerId, inventory, ignored) ->
                new ShopMenu(containerId, inventory, trader), Component.literal(revival ? "女巫商人 · 复生补给" : "女巫商人")));
        if (id.isPresent() && player.containerMenu instanceof ShopMenu menu) menu.send();
    }

    /**
     * After every commit: an open shop follows what it shows. The witch's stock (another monster's trade, a totem back
     * from the world), the viewer's own spending, and its totem: a monster that now holds one is shown the revival
     * shelf instead, as a fresh screen, and one that no longer does is shown the sortie shelf.
     */
    public static void onCommitted(MinecraftServer server, RoundSnapshot before, RoundSnapshot after) {
        if (!before.roundId().equals(after.roundId())) return;
        boolean stock = before.witchTotemStock() != after.witchTotemStock();
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!(player.containerMenu instanceof ShopMenu menu)) continue;
            var was = before.participants().get(player.getUUID());
            var now = after.participants().get(player.getUUID());
            if (now == null) continue;
            if (stock || was == null || was.revivalEntitled() != now.revivalEntitled()
                    || was.totemSpending() != now.totemSpending()) menu.refresh();
        }
    }

    /** Near any merchant: a model, or a clicked block or entity bound as one. */
    private static boolean nearMerchant(ServerPlayer player) {
        return nearestMerchant(player).filter(m -> player.position().distanceToSqr(m) <= REACH * REACH).isPresent();
    }

    /** Where the camp merchant nearest to a player in camp stands: a model, or a block or entity bound as one. */
    static Optional<net.minecraft.world.phys.Vec3> nearestMerchant(ServerPlayer player) {
        var lobby = LobbyWorld.open(player.level().getServer());
        if (!lobby.ready() || !LobbyWorld.isLobby(player.level())) return Optional.empty();
        var plan = lobby.plan();
        var merchants = new java.util.ArrayList<dev.rushorrot.core.lobby.plan.Point>();
        plan.models(LobbyFunction.MERCHANT).forEach(m -> merchants.add(m.point()));
        plan.triggers(LobbyFunction.MERCHANT).forEach(t -> merchants.add(t.anchor()));
        return merchants.stream().map(LobbyWorld::position).min(java.util.Comparator.comparingDouble(player.position()::distanceToSqr));
    }

    private static boolean trading(ServerPlayer player, CampAccess access, dev.rushorrot.core.round.RoundSnapshot r, Participant p) {
        if (mayTrade(player, access, r, p)) return true;
        dev.rushorrot.notice.Notices.hint(player, "女巫：我只和庭院里待命的怪物做生意"); sound(player, SoundEvents.WITCH_AMBIENT);
        return false;
    }

    /** Whether the witch deals with {@code player} at all: a camp monster of a coin round ({@link #trading}, silently). */
    private static boolean mayTrade(ServerPlayer player, CampAccess access, dev.rushorrot.core.round.RoundSnapshot r, Participant p) {
        return p != null && MonsterCoins.enabled(r.rules()) && access.eligible(player);
    }

    /** One durable trade request on behalf of the screen's buyer. */
    private interface Request {
        void send(RoundSession session, RoundSnapshot round, Participant buyer, java.util.function.Consumer<RoundSession.Reply> reply);
    }

    private static void purchase(ServerPlayer player, ShopMenu menu, ShopOffer offer, int price) {
        trade(player, menu, (session, r, p, reply) -> session.requestShopPurchase(r.roundId(), p.id(), p.lifeSequence(),
                p.monsterDeploymentSequence(), offer, price, reply));
    }

    /** The totem trade goes to its own engine rule, never through the goods' catalogue. */
    private static void buyTotem(ServerPlayer player, ShopMenu menu) {
        trade(player, menu, (session, r, p, reply) -> session.requestTotemTrade(r.roundId(), p.id(), p.lifeSequence(),
                p.monsterDeploymentSequence(), reply));
    }

    private static void trade(ServerPlayer player, ShopMenu menu, Request request) {
        var access = INSTANCES.get(player.level().getServer());
        var r = access == null ? null : access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null || !access.eligible(player) || access.busy(p.id())) { menu.resync(); return; }
        menu.buying = true;
        request.send(access.session(), r, p, reply -> {
                    menu.buying = false;
                    if (player.level().getServer().getPlayerList().getPlayer(player.getUUID()) != player) return;
                    // The answer is told even to a player who already closed the screen; only the screen itself
                    // needs updating while it is still open. The reason waits for the trading screen to close.
                    boolean open = player.containerMenu == menu;
                    if (!reply.success()) {
                        var reason = dev.rushorrot.notice.Replies.text(reply, "女巫：这笔交易现在做不了");
                        dev.rushorrot.notice.Notices.hint(player, reason);
                        sound(player, SoundEvents.VILLAGER_NO);
                        if (open) { menu.refusal = reason; menu.resync(); }
                        return;
                    }
                    // A refusal still waiting under this screen is out of date once a retry goes through.
                    if (open && menu.refusal != null) { dev.rushorrot.notice.Notices.withdraw(player, menu.refusal); menu.refusal = null; }
                    sound(player, SoundEvents.WITCH_CELEBRATE);
                    // The witch's cheer, the coin count and the goods' description tell the rest. A bought totem
                    // already moved the buyer to the revival shelf on commit (onCommitted), so this screen is gone.
                    if (open) menu.afterPurchase();
                });
    }


    private static void sound(ServerPlayer player, SoundEvent sound) {
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), sound, SoundSource.NEUTRAL, 1, 1);
    }

    /** A server-only merchant; there is no entity, so trading never changes a villager or the world. */
    static final class Trader implements Merchant {
        private final ServerPlayer player;
        private final MonsterRole role;
        /** The revival shelf: what a monster holding a totem is offered instead of sortie goods. */
        private final boolean revival;
        private MerchantOffers offers = new MerchantOffers();
        private final Map<MerchantOffer, ShopOffer> mapping = new IdentityHashMap<>();
        /** The totem trade on the sortie shelf; null on the revival shelf. */
        private MerchantOffer totem;
        /** The buyer's net spending: the native experience bar of the sortie shelf. */
        private int xp;

        Trader(ServerPlayer player, MonsterRole role, boolean revival) { this.player = player; this.role = role; this.revival = revival; }

        /** The native villager level the screen shows: the sortie shelf's follows the spending, the revival shelf has none. */
        int level() { return revival ? 1 : TotemTrade.villagerLevel(xp); }

        void rebuild(RoundSnapshot round, Participant buyer) {
            var rules = round.rules();
            var built = new MerchantOffers();
            mapping.clear();
            totem = null;
            xp = revival ? 0 : buyer.totemSpending();
            var stocked = revival ? MonsterCoins.revivalShelf(rules) : java.util.Arrays.stream(ShopOffer.values())
                    .filter(offer -> !offer.revival() && offer.sellableTo(role) && MonsterCoins.offered(rules, offer)).toList();
            for (var offer : stocked) {
                int bought = buyer.wallet().bought(offer), limit = MonsterCoins.limit(rules, offer);
                int base = MonsterCoins.price(rules, offer, 0);
                // A sold-out offer shows the price it last sold at; a shared ladder prices by all of its members' purchases.
                int ladder = buyer.wallet().ladderBought(offer);
                int price = MonsterCoins.price(rules, offer, bought >= limit ? Math.max(0, ladder - 1) : ladder);
                var goods = goods(offer, rules, role, Math.min(bought, limit - 1), buyer.wallet());
                MerchantOffer trade;
                // The sortie shelf previews on the experience bar what the trade adds to the spending.
                int gain = revival ? 0 : price;
                if (price <= MonsterCoins.STACK_PRICE) {
                    trade = new MerchantOffer(coins(base), Optional.empty(), goods, Math.min(bought, limit), limit, gain, 0);
                    // The native screen strikes through the base price once the doubling ladder has started.
                    trade.setSpecialPriceDiff(price - base);
                } else {
                    // One native stack per payment slot: the remainder asks for the second slot.
                    trade = new MerchantOffer(coins(MonsterCoins.STACK_PRICE), Optional.of(coins(price - MonsterCoins.STACK_PRICE)),
                            goods, Math.min(bought, limit), limit, gain, 0);
                }
                built.add(trade);
                mapping.put(trade, offer);
            }
            if (!revival) {
                // Always on the shelf, last: struck out with the reason until the buyer may take it.
                var shelf = TotemShelf.of(TotemTrade.availability(round, buyer.id()), round.witchTotemStock(),
                        LobbyWorld.stay(player.level().getServer(), LobbyFunction.ALTAR_PAD));
                totem = new MerchantOffer(coins(TotemTrade.PRICE), Optional.empty(), dev.rushorrot.revival.RevivalTotems.offered(shelf.lore()),
                        shelf.soldOut() ? 1 : 0, 1, TotemTrade.PRICE, 0);
                built.add(totem);
            }
            offers = built;
        }

        private static ItemCost coins(int count) {
            return new ItemCost(Items.EMERALD, count).withComponents(builder -> builder
                    .expect(DataComponents.CUSTOM_DATA, CampKit.coin(1).get(DataComponents.CUSTOM_DATA))
                    .expect(DataComponents.CUSTOM_NAME, CampKit.coinName()));
        }

        @Override public void setTradingPlayer(Player player) {}
        @Override public Player getTradingPlayer() { return player; }
        @Override public MerchantOffers getOffers() { return offers; }
        @Override public void overrideOffers(MerchantOffers offers) {}
        @Override public void notifyTrade(MerchantOffer offer) {}
        @Override public void notifyTradeUpdated(ItemStack stack) {}
        @Override public int getVillagerXp() { return xp; }
        @Override public void overrideXp(int xp) {}
        @Override public boolean showProgressBar() { return !revival; }
        /** Never the native restock tooltip under a struck-out trade: the witch does not restock, her reasons are in it. */
        @Override public boolean canRestock() { return false; }
        @Override public SoundEvent getNotifyTradeSound() { return SoundEvents.WITCH_CELEBRATE; }
        @Override public boolean isClientSide() { return false; }
        @Override public boolean stillValid(Player player) { return true; }
    }

    /** Only native offer selection and a click on the result slot reach the trade. */
    public static final class ShopMenu extends MerchantMenu implements GuardedMenu {
        private final Trader trader;
        private boolean buying;
        /** The last refusal told under this screen, withdrawn if a retry succeeds before the player sees it. */
        private String refusal;

        ShopMenu(int containerId, Inventory inventory, Trader trader) {
            super(containerId, inventory, trader);
            this.trader = trader;
        }

        /** Sends the shelf, its level and experience; the server side of the menu holds the same values the client shows. */
        void send() {
            setMerchantLevel(trader.level());
            setShowProgressBar(trader.showProgressBar());
            setCanRestock(false);
            ((ServerPlayer) trader.player).sendMerchantOffers(containerId, trader.offers, trader.level(), trader.getVillagerXp(),
                    trader.showProgressBar(), false);
        }

        @Override public void clicked(int slot, int button, ContainerInput input, Player player) {
            if (slot == 2 && !buying && (input == ContainerInput.PICKUP || input == ContainerInput.QUICK_MOVE)
                    && player instanceof ServerPlayer server
                    && slots.get(2).container instanceof MerchantContainer container && container.getActiveOffer() != null
                    && !slots.get(2).getItem().isEmpty()) {
                var active = container.getActiveOffer();
                if (active == trader.totem) { buyTotem(server, this); resync(); return; }
                var offer = trader.mapping.get(active);
                if (offer != null) {
                    purchase(server, this, offer, active.getCostA().getCount() + active.getCostB().getCount()); resync(); return;
                }
            }
            resync();
        }

        @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }

        @Override public boolean stillValid(Player player) {
            if (!(player instanceof ServerPlayer server)) return false;
            var access = INSTANCES.get(server.level().getServer());
            var r = access == null ? null : access.committed().orElse(null);
            var p = r == null ? null : r.participants().get(server.getUUID());
            if (p == null || !access.eligible(server) || p.revivalEntitled() != trader.revival) return false;
            if (!trader.revival && (p.monsterRole() != trader.role || !p.wallet().roleChosen())) return false;
            return nearMerchant(server);
        }

        /** Projected coins never return through the native payment hand-back. */
        @Override public void removed(Player player) {
            slots.get(0).set(ItemStack.EMPTY); slots.get(1).set(ItemStack.EMPTY);
            super.removed(player);
            if (player instanceof ServerPlayer server) CampKit.refresh(server);
        }

        void afterPurchase() {
            var server = (ServerPlayer) trader.player;
            slots.get(0).set(ItemStack.EMPTY); slots.get(1).set(ItemStack.EMPTY);
            CampKit.refresh(server);
            refresh();
        }

        /**
         * Rebuilds the shelf from the committed round and sends it again, keeping the selected trade; a buyer whose totem
         * changed which shelf it may see gets the other one as a fresh screen, since the native screen cannot retitle. A
         * buyer the witch no longer deals with (the round ended, which also takes its totem) is closed out without a word:
         * nobody asked her anything.
         */
        void refresh() {
            var server = (ServerPlayer) trader.player;
            if (server.containerMenu != this) return;
            var access = INSTANCES.get(server.level().getServer());
            var r = access == null ? null : access.committed().orElse(null);
            var p = r == null ? null : r.participants().get(server.getUUID());
            // A buyer who left the round or the camp is closed out by stillValid.
            if (p == null) return;
            if (p.revivalEntitled() != trader.revival) {
                if (mayTrade(server, access, r, p)) openShop(server); else server.closeContainer();
                return;
            }
            trader.rebuild(r, p);
            send();
            // The active trade was the old shelf's: find it again in the new one, struck out or not.
            updateSellItem();
            resync();
        }

        void resync() { sendAllDataToRemote(); }
    }
}
