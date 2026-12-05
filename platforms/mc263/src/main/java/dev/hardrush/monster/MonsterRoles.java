package dev.hardrush.monster;

import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.round.MonsterSkill;
import dev.hardrush.core.round.RoundEngine;
import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.monster.mixin.MonsterEntityAccessor;
import dev.hardrush.monster.mixin.MonsterLivingAccessor;
import dev.hardrush.monster.mixin.MonsterSkeletonAccessor;
import dev.hardrush.combat.MonsterCombatRuntime;
import dev.hardrush.protection.ProtectionRuntime;
import dev.hardrush.hunt.HuntRetracks;
import dev.hardrush.notice.ItemText;
import dev.hardrush.notice.Notices;
import dev.hardrush.player.NativeArmorSwap;
import java.util.*;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.player.*;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.*;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.*;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.*;
import net.minecraft.world.phys.Vec3;

/** Server-owned role identity; the vanilla player inventory remains the only item store. */
public final class MonsterRoles {
    private static final RulesConfig DEFAULT_RULES = RulesConfig.defaults();
    private static final Map<UUID, Role> ROLES = new HashMap<>();
    private static final Map<UUID, Long> BURST_READY = new HashMap<>();
    private static final String SHOT_OWNER = "hardrush.shot-owner=";
    private static final String SHOT_BINDING = "hardrush.shot-binding=";
    /** The form that loosed an arrow, so a hit landing after the sortie still names the stray or skeleton it came from. */
    private static final String SHOT_FORM = "hardrush.shot-form=";
    private static final String NATIVE_BODY = "hardrush.native-body";
    // Player forms take about five seconds; ordinary mobs and companions keep vanilla timing.
    private static final int ENVIRONMENT_EXPOSURE_TICKS = 50;
    private static final int ENVIRONMENT_CONVERSION_TICKS = 50;
    private static final List<Holder<Attribute>> CONTROLLED = List.of(Attributes.MAX_HEALTH, Attributes.MOVEMENT_SPEED,
        Attributes.ARMOR, Attributes.ARMOR_TOUGHNESS, Attributes.ATTACK_DAMAGE, Attributes.ATTACK_SPEED,
        Attributes.KNOCKBACK_RESISTANCE, Attributes.STEP_HEIGHT);
    private MonsterRoles() {}

    public static void initialize() {
        MonsterCompanions.initialize();
        // First: a monster's horse answers no right-click but its rider's (MonsterMounts.interact).
        MonsterMounts.initialize();
        MonsterPiglinAnger.initialize();
        AttackEntityCallback.EVENT.register((p, level, hand, target, hit) -> {
            if (!(p instanceof ServerPlayer owner) || !isMonster(owner)) return InteractionResult.PASS;
            attack(owner, target); return InteractionResult.FAIL;
        });
        AttackBlockCallback.EVENT.register((p, l, h, pos, face) -> {
            if (!isMonster(p)) return InteractionResult.PASS;
            if (p instanceof ServerPlayer owner && MonsterMining.acceptsAttack(owner, pos)) return InteractionResult.PASS;
            if (p instanceof ServerPlayer owner) MonsterMining.clear(owner);
            return InteractionResult.FAIL;
        });
        // Every right-click callback first drops the rest of a click a control already answered; see MonsterClicks.
        UseBlockCallback.EVENT.register((p, l, hand, hit) -> {
            if (!(p instanceof ServerPlayer owner) || !isMonster(owner)) return InteractionResult.PASS;
            MonsterMining.useBlock(owner, hit.getBlockPos(), hit.getDirection());
            var step = MonsterClicks.Step.of(hand, false);
            if (MonsterClicks.answered(owner, step)) return InteractionResult.FAIL;
            if (MonsterSoulcatcher.holds(owner, hand)) {
                MonsterClicks.answer(owner, step); MonsterSoulcatcher.releaseOn(owner, hand, hit); return InteractionResult.CONSUME;
            }
            if (isEgg(owner, owner.getItemInHand(hand))) {
                MonsterCompanions.useOn(owner, hand, hit); return InteractionResult.CONSUME;
            }
            if (MonsterBox.isBox(owner, owner.getItemInHand(hand))) {
                MonsterBox.useOn(owner, hand, hit); return InteractionResult.CONSUME;
            }
            if (channelControl(owner, hand)) MonsterClicks.answer(owner, step);
            if (useControl(owner, hand)) return InteractionResult.CONSUME;
            // Beyond its own controls, a native monster opens no container and operates no block.
            return InteractionResult.FAIL;
        });
        // A human's native creeper igniter lights a creeper player as it would a native creeper (Creeper.mobInteract).
        UseEntityCallback.EVENT.register((p, l, hand, target, hit) -> {
            if (!(p instanceof ServerPlayer human) || isMonster(human) || !(target instanceof ServerPlayer creeper)
                    || currentForm(creeper) != MonsterForm.CREEPER) return InteractionResult.PASS;
            var stack = human.getItemInHand(hand);
            if (!stack.is(net.minecraft.tags.ItemTags.CREEPER_IGNITERS) || !mayIgnite(human, creeper)
                    || !MonsterCreeper.forceIgnite(creeper, human)) return InteractionResult.PASS;
            creeper.level().playSound(human, creeper.getX(), creeper.getY(), creeper.getZ(),
                    stack.is(Items.FIRE_CHARGE) ? net.minecraft.sounds.SoundEvents.FIRECHARGE_USE : net.minecraft.sounds.SoundEvents.FLINTANDSTEEL_USE,
                    net.minecraft.sounds.SoundSource.HOSTILE, 1f, creeper.getRandom().nextFloat() * .4f + .8f);
            if (!stack.isDamageableItem()) stack.shrink(1); else stack.hurtAndBreak(1, human, hand.asEquipmentSlot());
            dev.hardrush.notice.Notices.hint(creeper, "你被 " + dev.hardrush.notice.Notices.key(human.getScoreboardName()) + " 点燃了！");
            return InteractionResult.SUCCESS;
        });
        UseEntityCallback.EVENT.register((p, l, hand, target, hit) -> {
            if (!(p instanceof ServerPlayer owner) || !isMonster(owner)) return InteractionResult.PASS;
            MonsterMining.clear(owner);
            var step = MonsterClicks.Step.of(hand, false);
            if (MonsterClicks.answered(owner, step)) return InteractionResult.FAIL;
            if (MonsterSoulcatcher.holds(owner, hand)) {
                MonsterClicks.answer(owner, step); MonsterSoulcatcher.capture(owner, hand, target); return InteractionResult.CONSUME;
            }
            // The creeper player's igniter lights a native creeper instead of its own fuse.
            if (target instanceof net.minecraft.world.entity.monster.Creeper nativeCreeper
                    && MonsterItems.matches(owner, owner.getItemInHand(hand), MonsterCreeper.IGNITER)) {
                MonsterClicks.answer(owner, step);
                return MonsterCreeper.igniteNative(owner, hand, nativeCreeper) ? InteractionResult.SUCCESS : InteractionResult.FAIL;
            }
            if (channelControl(owner, hand)) MonsterClicks.answer(owner, step);
            if (useControl(owner, hand)) return InteractionResult.CONSUME;
            return InteractionResult.FAIL;
        });
        UseItemCallback.EVENT.register((p, l, hand) -> {
            if (!(p instanceof ServerPlayer owner) || !isMonster(owner)) return InteractionResult.PASS;
            MonsterMining.clear(owner);
            var step = MonsterClicks.Step.of(hand, true);
            if (MonsterClicks.answered(owner, step)) return InteractionResult.FAIL;
            if (MonsterSoulcatcher.holds(owner, hand)) {
                MonsterClicks.answer(owner, step); MonsterSoulcatcher.releaseInLiquid(owner, hand); return InteractionResult.CONSUME;
            }
            // Armour goes on with a right click as it would for anyone; a creeper wears none.
            if (NativeArmorSwap.predicted(owner.getItemInHand(hand))) {
                if (currentForm(owner) != MonsterForm.CREEPER && MonsterRoundRuntime.canAct(owner) && NativeArmorSwap.swap(owner, hand))
                    repairLoadout(owner);
                else NativeArmorSwap.refuse(owner, hand);
                return InteractionResult.CONSUME;
            }
            if (channelControl(owner, hand)) MonsterClicks.answer(owner, step);
            useControl(owner, hand); return InteractionResult.CONSUME;
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register(MonsterRoles::allowDamage);
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player && isMonster(player)) {
                // What its potions leave behind happens where it fell, before the body is spent.
                MonsterLegacy.died(player);
                dropRoleEquipment(player, true);
                stopActions(player);
                MonsterCompanions.clearOwner(player);
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((old, player, alive) -> {
            Role role = ROLES.get(player.getUUID());
            if (role != null) ensureBound(player, role);
        });
        // Damage admission requires the model in its target's level: a strike in the tick of arrival must not miss.
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
            Role role = ROLES.get(player.getUUID());
            if (role != null && player.isAlive()) ensureBound(player, role);
        });
    }

    public static String select(ServerPlayer player, String requested) { return select(player, requested, null).message(); }

    /**
     * Selects the formal role for a sortie just put down at the player's position. The body binds once, already as
     * the form the landing site gives ({@link MonsterHabitat}), never first as its base form and then again: each bind
     * swaps the disguise and sends the skin and player info anew.
     * @param submerged the landing is under water ({@code SafeDeployment.Result.submerged()})
     * @param travel how the quarry gets away ({@code SafeDeployment.travel}), {@code AFOOT} unless the landing has room
     *        for a mount ({@code SafeDeployment.Result.mounted()}): on a mount, the body lands as a rider that keeps up
     * @return whether the body landed as a variant rather than its role's base form: a parked variant landing as the
     *         base form again is told nothing of it
     */
    public static boolean deploy(ServerPlayer player, String requested, boolean submerged, MonsterHabitat.Travel travel) {
        var site = player.level() instanceof ServerLevel level ? MonsterHabitat.at(level, player.blockPosition(), submerged, travel) : null;
        var selected = select(player, requested, site);
        if (selected.bound()) {
            // A sortie's body is bound here once, already in the form the landing gave it.
            var form = currentForm(player);
            if (form != null) dev.hardrush.round.RoundMoments.publish(player.level().getServer(),
                    new dev.hardrush.round.RoundMoments.MonsterDeployed(actor(player), form, Optional.of(dev.hardrush.round.RoundMoments.Spot.of(player))));
            return selected.turned();
        }
        // Already in the role (nothing was selected): the landing still decides its body.
        settle(player, submerged, travel);
        var form = currentForm(player);
        return form != null && !form.base;
    }
    /** What {@link #select(ServerPlayer, String, MonsterHabitat.Site)} did: {@code bound} unless it refused. */
    private record Selected(String message, boolean bound, boolean turned) {
        static Selected refused(String message) { return new Selected(message, false, false); }
    }

    /** {@code landing}: the site the sortie was just put down at, or null outside a sortie's landing. */
    private static Selected select(ServerPlayer player, String requested, MonsterHabitat.Site landing) {
        requireThread(player);
        MonsterForm form;
        try { form = MonsterForm.valueOf(requested.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException error) { return Selected.refused("拒绝：角色只能为 zombie、skeleton、creeper。"); }
        if (!form.base) return Selected.refused("该形态需要通过环境转化。");
        if (!MonsterRoundRuntime.canSelect(player, requested)) return Selected.refused("拒绝：角色必须与正式出场身份一致。");
        if (!player.isAlive() || player.isSpectator()) return Selected.refused("拒绝：请在存活、非旁观时进入怪物角色。");
        Role role = ROLES.get(player.getUUID());
        if (role != null && role.form.role == form.role && MonsterRoundRuntime.rules(player).isPresent()) return Selected.refused("已是正式出场角色。");
        if (isIgniting(player)) return Selected.refused("膨胀期间不能切换角色。");
        if (role == null) {
            // Native close may spill cursor/crafting stacks when inventory is full; escrow only what remains.
            player.closeContainer();
            role = new Role(player);
            ROLES.put(player.getUUID(), role);
            MonsterRest.recount(player);
        } else {
            stopActions(player); MonsterCompanions.clearOwner(player); settleInventory(player, role, false);
            player.closeContainer();
        }
        clearInventory(player);
        player.getInventory().setSelectedSlot(0);
        role.form = form; role.binding = MonsterRoundRuntime.identity(player) + ":" + UUID.randomUUID();
        role.settled = false; role.exposure = 0; role.conversion = -1;
        var parked = MonsterParking.decode(player, MonsterRoundRuntime.parkedBody(player), form.role).orElse(null);
        // The landing alone decides the body, a parked one's too: the variant it parked as stays behind in the camp.
        if (landing != null) role.form = MonsterHabitat.sortie(form, landing);
        boolean turned = role.form != form;
        bind(player, role, true);
        var kit = MonsterRoundRuntime.sortieKit(player);
        if (parked != null) {
            resume(player, parked, kit, landing != null);
            if (landing != null) mountUp(player, role);
            return new Selected("已继续上次暂存的出场。" + status(player), true, turned);
        }
        var gear = MonsterVaultGear.arrange(player.level().registryAccess(), kit.activeGear(), form.role);
        var taken = new java.util.HashSet<EquipmentSlot>();
        for (var piece : gear) if (piece.worn()) taken.add(piece.slot());
        List<ItemStack> spares = List.of();
        // The quarry's stars decide what this sortie brings of its own (docs/plan/悬赏分档与追猎强度.md §5).
        int tier = MonsterRoundRuntime.sortieTier(player);
        if (form != MonsterForm.CREEPER) {
            wearSpawnEquipment(player, role, form, tier, taken);
            spares = MonsterVaultGear.wear(player, gear, false);
        }
        if (form.zombie()) {
            // Baby eggs only come from the witch; adult eggs by tier, bought ones on top.
            int baby = kit.carried(dev.hardrush.core.round.ShopOffer.BABY_EGG);
            int adult = dev.hardrush.core.round.HuntPressure.starterAdultEggs(tier) + kit.carried(dev.hardrush.core.round.ShopOffer.ADULT_EGG);
            if (baby > 0) player.getInventory().setItem(1, MonsterCompanions.egg(player, true, role.form).copyWithCount(baby));
            if (adult > 0) player.getInventory().setItem(2, MonsterCompanions.egg(player, false, role.form).copyWithCount(adult));
            if (MonsterSoulcatcher.enabled(player)) player.getInventory().setItem(3, MonsterSoulcatcher.bag(player));
        } else if (form == MonsterForm.CREEPER) player.getInventory().setItem(0, MonsterCreeper.createIgniter(player));
        // A skeleton's volley lives on its own sortie bow; MonsterBowDisplay explains it on that bow itself.
        player.getInventory().setItem(7, returnShard(player, role));
        player.getInventory().setItem(6, trackingCompass(player, role));
        player.getInventory().setSelectedSlot(0);
        applyPurchases(player, kit, form, spares);
        // A body that lands as a form with gear of its own holds or wears it at once.
        formGear(player, role.form, true);
        if (landing != null) mountUp(player, role);
        repairLoadout(player);
        return new Selected("已进入怪物角色；可整理背包与装备，出生物资仅限本次出场本人使用。" + status(player), true, turned);
    }

    /**
     * A paused sortie resumes in the parked body: the same bound items in the same slots, rebound to
     * this deployment, its form, charge and the camp body's health. Goods bought during the pause
     * join it: vault armour the camp showed on the body is worn, what it replaces waits in the backpack, and so does a new weapon.
     * {@code landed}: the sortie was just put down, so a form weapon it lacks goes straight into its hand.
     */
    static void resume(ServerPlayer player, MonsterParking.Body body, dev.hardrush.core.round.MonsterWallet kit, boolean landed) {
        var role = ROLES.get(player.getUUID());
        var inventory = player.getInventory();
        int tier = MonsterRoundRuntime.sortieTier(player);
        // Resumed onto a weaker human: what the sortie brought of its own beyond this tier goes back (§5.1).
        boolean lowered = body.tier() > tier;
        int surplusEggs = lowered ? surplusStarterEggs(body, kit, tier) : 0;
        var leftovers = new ArrayList<ItemStack>();
        for (var entry : body.items().entrySet()) {
            var purpose = MonsterItems.purpose(entry.getValue());
            boolean egg = purpose.equals(MonsterCompanions.BABY_EGG) || purpose.equals(MonsterCompanions.ADULT_EGG);
            // Eggs follow the form the landing gave: a parked drowned resuming ashore takes zombie eggs back.
            // The fixed controls are issued afresh, so their item and description follow the current rules.
            if (lowered && purpose.equals(SPAWN_GEAR)) continue;
            int count = entry.getValue().getCount();
            if (surplusEggs > 0 && purpose.equals(MonsterCompanions.ADULT_EGG)) {
                int taken = Math.min(count, surplusEggs);
                surplusEggs -= taken; count -= taken;
                if (count == 0) continue;
            }
            var stack = egg ? MonsterCompanions.egg(player, purpose.equals(MonsterCompanions.BABY_EGG), role.form)
                    .copyWithCount(count)
                    : purpose.equals(RETURN_SHARD) ? returnShard(player, role)
                    : purpose.equals(HuntRetracks.PURPOSE) ? trackingCompass(player, role)
                    : purpose.equals(MonsterCreeper.IGNITER) ? MonsterCreeper.createIgniter(player)
                    : MonsterItems.bind(player, entry.getValue(), purpose);
            int slot = entry.getKey();
            if (slot >= 0 && slot < inventory.getContainerSize() && inventory.getItem(slot).isEmpty()) inventory.setItem(slot, stack);
            else leftovers.add(stack);
        }
        for (var stack : leftovers) inventory.add(stack);
        // Before the lowered tier rolls its own armour, which only fills what is left bare. What it replaces is stowed
        // last, with the purchases, so it never takes the hand a form weapon is due.
        var spares = role.form == MonsterForm.CREEPER ? new ArrayList<ItemStack>() : new ArrayList<>(MonsterVaultGear.wear(player,
                MonsterVaultGear.arrange(player.level().registryAccess(), kit.activeGear(), role.form.role), true));
        // Worn form gear the vault armour pushes off (a skeleton horseman's helmet) is no spare: it is the form's own,
        // never stowed, and so never dropped as a world item by a full backpack either. Another form's is foreign
        // gear, which goes below; this form's is put on again only where its slot is bare (formGear).
        spares.removeIf(stack -> MonsterForm.outfitting(player, stack) != null);
        if (lowered && role.form != MonsterForm.CREEPER) {
            var worn = new java.util.HashSet<EquipmentSlot>();
            for (var slot : EquipmentSlot.VALUES) if (!player.getItemBySlot(slot).isEmpty()) worn.add(slot);
            wearSpawnEquipment(player, role, role.form, tier, worn);
        }
        if (role.form.zombie()) { refreshSoulcatcher(player); MonsterBox.refresh(player); }
        if (body.selected() >= 0 && body.selected() < 9) inventory.setSelectedSlot(body.selected());
        // The landing decides the form afresh: a parked drowned resuming ashore keeps no trident, nor a parked
        // zombified piglin outside the nether its sword.
        dropForeignGear(player, role.form);
        // A drowned resuming under water that parked without its trident (a full inventory at the conversion, or a trident
        // worn out in melee)
        // takes it now: world items are never parked, so the resumed body nearly always has room.
        formGear(player, role.form, landed);
        if (body.charged()) MonsterCreeper.charge(player);
        for (var effect : body.effects()) player.addEffect(effect);
        // A resumed absorption effect would natively refill its hearts; only what was left of them comes back.
        player.setAbsorptionAmount(Math.min(player.getAbsorptionAmount(), body.absorption()));
        player.setHealth(Math.max(1, Math.min(role.health, player.getMaxHealth())));
        if (role.form.zombie()) {
            addEggs(player, role, true, kit.carried(dev.hardrush.core.round.ShopOffer.BABY_EGG));
            addEggs(player, role, false, kit.carried(dev.hardrush.core.round.ShopOffer.ADULT_EGG));
        }
        applyPurchases(player, kit, role.form, spares);
        repairLoadout(player);
    }

    /** Spawn equipment rolled for {@code tier}, worn where nothing in {@code taken} already is. */
    private static void wearSpawnEquipment(ServerPlayer player, Role role, MonsterForm form, int tier, java.util.Set<EquipmentSlot> taken) {
        for (var entry : MonsterSpawnEquipment.generate(player, role.model, form.skeleton(), tier).entrySet())
            if (!entry.getValue().isEmpty() && !taken.contains(entry.getKey()))
                player.setItemSlot(entry.getKey(), MonsterItems.bind(player, entry.getValue(), SPAWN_GEAR));
    }

    /**
     * Adult eggs the paused body still holds of its own beyond {@code tier}'s allowance. Eggs are alike, so the ones
     * bought before the pause are taken to be spent last, in the monster's favour.
     */
    private static int surplusStarterEggs(MonsterParking.Body body, dev.hardrush.core.round.MonsterWallet kit, int tier) {
        int held = body.items().values().stream().filter(stack -> MonsterItems.purpose(stack).equals(MonsterCompanions.ADULT_EGG))
                .mapToInt(ItemStack::getCount).sum();
        // This deployment's purchases join the body after this.
        return Math.max(0, ownAdultEggs(held, kit, false) - dev.hardrush.core.round.HuntPressure.starterAdultEggs(tier));
    }

    /**
     * Of {@code held} adult eggs, those the sortie brought of its own rather than bought from the witch: what a lowered
     * tier takes back (§5.1) and what a zombie horseman turns into horseman eggs (docs/plan/骑兵形态.md §6). Bought and
     * own eggs share one stack and are alike, so the bought ones are taken to be spent last, in the monster's favour.
     * @param carriedHeld this deployment's purchases ({@code kit.carried}) are among the held, as they are once the body
     *        has landed; a parked body does not hold them yet
     */
    static int ownAdultEggs(int held, dev.hardrush.core.round.MonsterWallet kit, boolean carriedHeld) {
        int bought = kit.bought(dev.hardrush.core.round.ShopOffer.ADULT_EGG)
                - (carriedHeld ? 0 : kit.carried(dev.hardrush.core.round.ShopOffer.ADULT_EGG));
        return Math.max(0, held - Math.max(0, bought));
    }

    /**
     * A body that just landed as a rider (bound already): its mount comes out under it (with its pillion rider, if it
     * has one), and a zombie-line rider's own adult eggs turn into its squad's eggs (docs/plan/骑兵形态.md §4, §6).
     * Gear is the form's own business ({@link #formGear}).
     */
    private static void mountUp(ServerPlayer player, Role role) {
        if (role.form.mount() == null) return;
        MonsterMounts.summon(player, role.form);
        if (role.form.squad() != null) enlistHorsemen(player, role.form, MonsterRoundRuntime.sortieKit(player));
    }

    /**
     * Half the body's own adult eggs, rounded up, turn into {@code rider}'s squad eggs (horseman eggs); the other half
     * are gone. Bought adult eggs and every baby egg stay as they are ({@link #ownAdultEggs}). A body with no place for
     * the new stack keeps its eggs.
     */
    static void enlistHorsemen(ServerPlayer player, MonsterForm rider, dev.hardrush.core.round.MonsterWallet kit) {
        var places = stash(player);
        int held = 0;
        for (var place : places) if (MonsterItems.matches(player, place.get(), MonsterCompanions.ADULT_EGG)) held += place.get().getCount();
        int own = ownAdultEggs(held, kit, true);
        if (own == 0) return;
        // The first stack the exchange empties takes the horseman eggs, else the first free slot.
        Stash emptied = null;
        int left = own;
        for (var place : places) {
            var stack = place.get();
            if (left == 0) break;
            if (!MonsterItems.matches(player, stack, MonsterCompanions.ADULT_EGG)) continue;
            if (emptied == null && stack.getCount() <= left) emptied = place;
            left -= Math.min(left, stack.getCount());
        }
        int free = player.getInventory().getFreeSlot();
        if (emptied == null && free < 0) return;
        left = own;
        for (var place : places) {
            var stack = place.get();
            if (left == 0) break;
            if (!MonsterItems.matches(player, stack, MonsterCompanions.ADULT_EGG)) continue;
            int taken = Math.min(left, stack.getCount());
            left -= taken;
            if (taken == stack.getCount()) place.set(ItemStack.EMPTY); else stack.shrink(taken);
        }
        var horsemen = MonsterCompanions.horsemanEgg(player, rider).copyWithCount((own + 1) / 2);
        if (emptied != null) emptied.set(horsemen); else player.getInventory().setItem(free, horsemen);
    }

    /** A place the body keeps sortie items in. */
    private record Stash(java.util.function.Supplier<ItemStack> reader, java.util.function.Consumer<ItemStack> writer) {
        ItemStack get() { return reader.get(); }
        void set(ItemStack stack) { writer.accept(stack); }
    }
    /** Every place the body keeps sortie items in: the inventory (worn and held slots too), the cursor, the crafting grid. */
    private static List<Stash> stash(ServerPlayer player) {
        var places = new ArrayList<Stash>();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            int slot = i;
            places.add(new Stash(() -> inventory.getItem(slot), stack -> inventory.setItem(slot, stack)));
        }
        var menu = player.containerMenu;
        places.add(new Stash(menu::getCarried, menu::setCarried));
        for (int i = 1; i <= 4; i++) {
            var slot = player.inventoryMenu.slots.get(i);
            places.add(new Stash(slot::getItem, slot::set));
        }
        return places;
    }

    /** The parked bag takes this deployment's tier and capacity; a body parked before the soulcatcher receives one. */
    private static void refreshSoulcatcher(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (MonsterItems.matches(player, inventory.getItem(i), MonsterSoulcatcher.PURPOSE)) {
                inventory.setItem(i, MonsterSoulcatcher.refresh(player, inventory.getItem(i))); return;
            }
        }
        if (MonsterSoulcatcher.enabled(player)) inventory.add(MonsterSoulcatcher.bag(player));
    }

    /** A zombie hatched from the role's own egg folds back into that egg; it never takes a soulcatcher place. */
    static boolean returnEgg(ServerPlayer player, boolean baby) {
        var role = ROLES.get(player.getUUID());
        if (role == null) return false;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (MonsterItems.matches(player, stack, baby ? MonsterCompanions.BABY_EGG : MonsterCompanions.ADULT_EGG) && stack.getCount() < stack.getMaxStackSize()) {
                stack.grow(1); return true;
            }
        }
        return inventory.add(MonsterCompanions.egg(player, baby, role.form));
    }

    private static long returnChannelSeconds(Role role) { return Math.max(1, (RoundEngine.returnChannelMillis(role.rules) + 999) / 1000); }
    private static long retrackChannelSeconds(Role role) { return Math.max(1, (RoundEngine.retrackChannelMillis(role.rules) + 999) / 1000); }
    private static long retrackCooldownSeconds(Role role) { return Math.max(1, (role.millis("monster.retrackCooldownMillis") + 999) / 1000); }

    private static ItemStack returnShard(ServerPlayer player, Role role) {
        return MonsterItems.bind(player, ItemText.lore(ItemText.name(new ItemStack(Items.ECHO_SHARD), "返回营地"),
                returnUsage(role), "受伤或动手会打断，走路不打断",
                "本次的物资、增益和身价会暂存，下次以同一角色出击时带上 · 溺尸、尸壳等化身形态不保留，出击时按落点重新决定"), RETURN_SHARD);
    }
    /** A plain compass: {@link HuntRetracks} points its needle at the quarry the way vanilla points one at the world spawn. */
    private static ItemStack trackingCompass(ServerPlayer player, Role role) {
        return MonsterItems.bind(player, ItemText.lore(ItemText.name(new ItemStack(Items.COMPASS), "追迹罗盘"),
                retrackUsage(role), RETRACK_NEEDLE,
                "受伤或动手会打断 · 可跨维度 · 落地后冷却 " + Notices.key(retrackCooldownSeconds(role)) + " 秒"), HuntRetracks.PURPOSE);
    }

    private static void addEggs(ServerPlayer player, Role role, boolean baby, int count) {
        if (count <= 0) return;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (MonsterItems.matches(player, stack, baby ? MonsterCompanions.BABY_EGG : MonsterCompanions.ADULT_EGG)) { stack.grow(count); return; }
        }
        inventory.add(MonsterCompanions.egg(player, baby, role.form).copyWithCount(count));
    }

    /** Witch goods paid in the camp; everything left over is cleared with the rest of the sortie kit. */
    private static void applyPurchases(ServerPlayer player, dev.hardrush.core.round.MonsterWallet kit, MonsterForm form,
                                       List<ItemStack> spares) {
        for (var spare : spares) MonsterVaultGear.stow(player, spare);
        var rules = MonsterRoundRuntime.rules(player).orElse(DEFAULT_RULES);
        if (!dev.hardrush.core.round.MonsterCoins.enabled(rules)) return;
        int arrows = dev.hardrush.core.round.MonsterCoins.amount(rules, dev.hardrush.core.round.MonsterCoins.ARROWS_PER_BUNDLE);
        for (var entry : java.util.Map.of(dev.hardrush.core.round.ShopOffer.SLOWNESS_ARROWS, net.minecraft.world.item.alchemy.Potions.SLOWNESS,
                dev.hardrush.core.round.ShopOffer.POISON_ARROWS, net.minecraft.world.item.alchemy.Potions.POISON).entrySet()) {
            int count = kit.carried(entry.getKey()) * arrows;
            if (count > 0) player.getInventory().add(MonsterItems.bind(player, net.minecraft.world.item.alchemy.PotionContents
                    .createItemStack(Items.TIPPED_ARROW, entry.getValue()).copyWithCount(count), SHOP_ARROW));
        }
        // Witch potions are drunk by the monster itself (docs/plan/女巫药水与药水盲盒.md).
        MonsterPotions.give(player, kit, rules, form.role);
        // The charge is the ticket's grade, so a fresh or resumed creeper sortie reads it from the wallet.
        if (form == MonsterForm.CREEPER && kit.creeperTicket().charged()) MonsterCreeper.charge(player);
        if (form.zombie()) addBoxes(player, kit.carried(dev.hardrush.core.round.ShopOffer.MONSTER_BOX));
    }

    /** Monster boxes join a stack the sortie already carries, as bought eggs do. */
    private static void addBoxes(ServerPlayer player, int count) {
        if (count <= 0) return;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (MonsterBox.isBox(player, stack)) { stack.grow(count); return; }
        }
        inventory.add(MonsterBox.stack(player, count));
    }

    public static void clear(ServerPlayer player) {
        requireThread(player);
        Role role = ROLES.get(player.getUUID());
        if (role == null) return;
        boolean dead = player.isDeadOrDying();
        stopActions(player); MonsterCompanions.clearOwner(player);
        player.closeContainer();
        if (role.disconnectedInventory != null) restoreBodyInventory(player, role);
        settleInventory(player, role, dead);
        ROLES.remove(player.getUUID());
        MonsterRest.recount(player);
        restoreOriginal(player, role);
        dropEndlessEffects(player);
        if (dead) player.setHealth(0);
        MonsterDisguise.clear(player); MonsterBowDisplay.clear(player);
        player.level().getServer().getPlayerList().sendAllPlayerInfo(player);
        MonsterAiIdentity.changed(player);
    }

    /** Leave the monster form without settling items: the body is carried into the lobby or replaced natively. */
    public static void suspend(ServerPlayer player) {
        Role role = ROLES.get(player.getUUID());
        if (role == null) return;
        boolean dead = player.isDeadOrDying();
        stopActions(player); MonsterCompanions.clearOwner(player);
        ROLES.remove(player.getUUID());
        MonsterRest.recount(player);
        restoreOriginal(player, role);
        dropEndlessEffects(player);
        if (dead) player.setHealth(0);
        MonsterDisguise.clear(player); MonsterBowDisplay.clear(player);
        player.level().getServer().getPlayerList().sendAllPlayerInfo(player);
        MonsterAiIdentity.changed(player);
    }

    /**
     * One of the body's {@linkplain MonsterForm#ownEffects own effects}: native monsters hunt by sight line, not light
     * (docs/plan/怪物夜视.md). Infinite so it never flickers, without particles so it never tells a player from a native
     * mob, with an icon so the monster itself knows.
     */
    static MobEffectInstance ownEffect(Holder<net.minecraft.world.effect.MobEffect> effect) {
        return new MobEffectInstance(effect, MobEffectInstance.INFINITE_DURATION, 0, false, false, true);
    }
    /**
     * Whether {@code effect} is one the body carries of its own rather than something it drank or was hit with. Only
     * the body keeps it: a creeper's lingering cloud must not copy it, a return never parks it, and leaving the body,
     * or the form that carries it, removes only this one.
     */
    public static boolean intrinsic(MobEffectInstance effect) {
        return effect.isInfiniteDuration() && !effect.isVisible() && MonsterForm.anyCarries(effect.getEffect());
    }
    /**
     * An effect arriving on a body that already carries the same one of its own adds nothing, and the native merge
     * would still copy its visibility onto the body's own, which then no longer reads as {@linkplain #intrinsic
     * intrinsic}: a cloud would hand it out and leaving the body would keep it. So the body refuses it: a witch's
     * night vision on any body.
     */
    public static boolean refusesForeignEffect(ServerPlayer player, MobEffectInstance effect) {
        if (!isMonster(player)) return false;
        var own = player.getEffect(effect.getEffect());
        return own != null && intrinsic(own);
    }
    /** The body takes the own effects of {@code form} and gives up those of the form it was before. */
    private static void wearOwnEffects(ServerPlayer player, MonsterForm form) {
        for (var effect : List.copyOf(player.getActiveEffects()))
            if (intrinsic(effect) && !form.carries(effect.getEffect())) player.removeEffect(effect.getEffect());
        for (var effect : form.ownEffects()) player.addEffect(ownEffect(effect));
    }

    /**
     * Leaving the monster body for good never carries an endless effect along (docs/plan/怪物夜视.md §3): a parting gift
     * lasts until death, and a return parks it before this runs. {@link #onDisconnect} drops nothing itself: in a round
     * the disconnect ends the sortie first, through the lobby's {@code clear}, so the gift is dropped there.
     */
    private static void dropEndlessEffects(ServerPlayer player) {
        for (var effect : List.copyOf(player.getActiveEffects()))
            if (effect.isInfiniteDuration()) player.removeEffect(effect.getEffect());
    }

    private static void restoreOriginal(ServerPlayer player, Role role) {
        player.stopUsingItem();
        for (var entry : role.originalAttributes.entrySet()) player.getAttribute(entry.getKey()).setBaseValue(entry.getValue());
        MonsterGait.clear(player);
        for (int slot = 0; slot < role.inventory.size(); slot++) player.getInventory().setItem(slot, role.inventory.get(slot).copy());
        player.getInventory().setSelectedSlot(role.selectedSlot);
        for (int slot = 1; slot <= 4; slot++) player.inventoryMenu.slots.get(slot).set(role.crafting.get(slot - 1).copy());
        player.inventoryMenu.setCarried(role.carried.copy());
        ((MonsterLivingAccessor) player).hardrush$detectEquipmentUpdates();
        for (var effect : List.copyOf(player.getActiveEffects())) if (intrinsic(effect)) player.removeEffect(effect.getEffect());
        player.setGameMode(role.gameMode); player.getFoodData().setFoodLevel(role.food);
        player.getFoodData().setSaturation(role.saturation); player.setHealth(Math.min(role.health, player.getMaxHealth()));
    }

    public static boolean isMonster(Entity entity) { return entity instanceof Player && ROLES.containsKey(entity.getUUID()); }
    /** The form of {@code playerId}'s deployed body, bound or waiting for a reconnect; null without a role. */
    private static dev.hardrush.round.RoundMoments.Actor actor(ServerPlayer player) {
        return new dev.hardrush.round.RoundMoments.Actor(player.getUUID(), player.getGameProfile().name());
    }
    public static MonsterForm form(UUID playerId) { var role = ROLES.get(playerId); return role == null ? null : role.form; }
    public static MonsterForm currentForm(ServerPlayer player) { var role = ROLES.get(player.getUUID()); return role == null ? null : role.form; }
    public static String binding(ServerPlayer player) { var role = ROLES.get(player.getUUID()); return role == null ? "" : role.binding; }
    /** Whether the body is natively fire immune, as its form's species is ({@link MonsterForm#fireImmune}); a hot path. */
    public static boolean fireImmune(ServerPlayer player) { var form = currentForm(player); return form != null && form.fireImmune; }
    public static boolean isUndead(ServerPlayer player) { var form = currentForm(player); return form != null && form != MonsterForm.CREEPER; }
    public static Mob nativeModel(ServerPlayer player) { var role = ROLES.get(player.getUUID()); return role == null ? null : role.model; }
    public static boolean isNativeBody(Entity entity) { return entity != null && entity.entityTags().contains(NATIVE_BODY); }
    /** Only the exact current template may redirect an enchantment's damage to its player body. */
    public static ServerPlayer playerForNativeBody(Entity model) {
        if (!isNativeBody(model)) return null;
        var role = ROLES.get(model.getUUID());
        var player = role == null ? null : role.player;
        return player != null && role.model == model && model.level() == player.level()
                && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player ? player : null;
    }
    public static ItemStack actualEquipment(ServerPlayer player, EquipmentSlot slot) {
        return currentForm(player) == MonsterForm.CREEPER ? ItemStack.EMPTY : player.getItemBySlot(slot).copy();
    }
    public static boolean pickUpEquipment(ServerPlayer player, ItemEntity item) {
        if (!player.isAlive() || !MonsterRoundRuntime.canAct(player) || item.isRemoved() || item.hasPickUpDelay() || MonsterItems.bound(item.getItem())) return false;
        int before = item.getItem().getCount();
        player.getInventory().add(item.getItem());
        int accepted = before - item.getItem().getCount();
        if (accepted > 0) { player.take(item, accepted); if (item.getItem().isEmpty()) item.discard(); repairLoadout(player); }
        return accepted > 0;
    }
    public static void dropRoleEquipment(ServerPlayer player, boolean death) {
        var role = ROLES.get(player.getUUID());
        if (role != null) settleInventory(player, role, death);
    }
    /** A slain monster first rolls its worn sortie equipment like a native mob, then settles world items. */
    public static void dropRoleEquipment(ServerPlayer player, net.minecraft.world.damagesource.DamageSource source) {
        var role = ROLES.get(player.getUUID());
        if (role == null) return;
        if (!role.settled) dropWornEquipment(player, source, player.getRandom());
        settleInventory(player, role, true);
    }
    /** Native getLastHurtByPlayer() memory, except a monster that last hurt itself was not slain by a player. */
    public static boolean recentlyHurtByOtherPlayer(ServerPlayer player) {
        var attacker = player.getLastHurtByPlayer();
        return attacker != null && !attacker.getUUID().equals(player.getUUID());
    }
    /** Mob.dropCustomDeathLoot for spawned equipment: 8.5% per worn slot, looting adds, only for a player kill. */
    static void dropWornEquipment(ServerPlayer player, net.minecraft.world.damagesource.DamageSource source,
                                  net.minecraft.util.RandomSource random) {
        if (!recentlyHurtByOtherPlayer(player)) return;
        for (var slot : EquipmentSlot.VALUES) {
            if (slot.getType() != EquipmentSlot.Type.HUMANOID_ARMOR && slot.getType() != EquipmentSlot.Type.HAND) continue;
            var stack = player.getItemBySlot(slot);
            // Form gear drops like the native mob's spawned equipment (a drowned's trident, a skeleton horseman's helmet).
            boolean formWeapon = MonsterForm.outfitting(player, stack) != null;
            if (stack.isEmpty() || !MonsterItems.matches(player, stack, "gear") && !MonsterItems.matches(player, stack, SPAWN_GEAR)
                    && !formWeapon
                    || EnchantmentHelper.has(stack, EnchantmentEffectComponents.PREVENT_EQUIPMENT_DROP)) continue;
            float chance = SPAWNED_EQUIPMENT_DROP_CHANCE;
            if (source.getEntity() instanceof net.minecraft.world.entity.LivingEntity attacker)
                chance = EnchantmentHelper.processEquipmentDropChance(player.level(), attacker, source, chance);
            if (random.nextFloat() >= chance) continue;
            var dropped = MonsterItems.unbind(stack.copy());
            // Dropped, it is the native item again: its sortie usage and unbreakability stay with the body.
            if (formWeapon) { dropped.remove(DataComponents.UNBREAKABLE); dropped.remove(DataComponents.LORE); }
            if (dropped.isDamageableItem()) dropped.setDamageValue(dropped.getMaxDamage()
                    - random.nextInt(1 + random.nextInt(Math.max(dropped.getMaxDamage() - 3, 1))));
            player.spawnAtLocation(player.level(), dropped);
            player.setItemSlot(slot, ItemStack.EMPTY);
        }
    }
    /** Mob's default drop chance for equipment it spawned with. */
    static final float SPAWNED_EQUIPMENT_DROP_CHANCE = 0.085F;
    private static void settleInventory(ServerPlayer player, Role role, boolean death) {
        if (role.settled) return;
        role.settled = true;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            dropWorldItem(player, player.getInventory().getItem(i), death); player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        dropWorldItem(player, player.containerMenu.getCarried(), death); player.containerMenu.setCarried(ItemStack.EMPTY);
        if (player.containerMenu != player.inventoryMenu) {
            dropWorldItem(player, player.inventoryMenu.getCarried(), death); player.inventoryMenu.setCarried(ItemStack.EMPTY);
        }
        for (int i = 1; i <= 4; i++) {
            dropWorldItem(player, player.inventoryMenu.slots.get(i).getItem(), death); player.inventoryMenu.slots.get(i).set(ItemStack.EMPTY);
        }
    }
    private static void dropWorldItem(ServerPlayer player, ItemStack item, boolean death) {
        if (!item.isEmpty() && !MonsterItems.bound(item)
                && (!death || !EnchantmentHelper.has(item, EnchantmentEffectComponents.PREVENT_EQUIPMENT_DROP)))
            player.spawnAtLocation(player.level(), item.copy());
    }
    private static void clearInventory(ServerPlayer player) {
        player.getInventory().clearContent(); player.inventoryMenu.setCarried(ItemStack.EMPTY);
        for (int i = 1; i <= 4; i++) player.inventoryMenu.slots.get(i).set(ItemStack.EMPTY);
    }

    public static Entity enchantmentTarget(Entity target) {
        if (target instanceof ServerPlayer player && nativeModel(player) != null) { syncNativeContext(player); return nativeModel(player); }
        return target;
    }
    public static void syncNativeContext(ServerPlayer player) {
        var role = ROLES.get(player.getUUID()); if (role != null && role.model != null) syncNativeContext(player, role);
    }
    private static void syncNativeContext(ServerPlayer player, Role role) {
        role.model.snapTo(player.position()); role.model.setYRot(player.getYRot()); role.model.setXRot(player.getXRot());
        // A spear's scans run along the head (ProjectileUtil.getHitEntitiesAlong: getHeadLookAngle), not the body's yaw.
        role.model.setYHeadRot(player.getYHeadRot()); role.model.setYBodyRot(player.yBodyRot);
        role.model.setHealth(Math.min(player.getHealth(), role.model.getMaxHealth()));
        role.model.setRemainingFireTicks(player.getRemainingFireTicks());
        ((MonsterEntityAccessor) role.model).hardrush$updateFluidInteraction();
        role.model.setIsInPowderSnow(player.isInPowderSnow);
        ((MonsterEntityAccessor) role.model).hardrush$setWasInPowderSnow(((MonsterEntityAccessor) player).hardrush$wasInPowderSnow());
        role.model.removeAllEffects();
        for (var effect : player.getActiveEffects()) role.model.addEffect(new MobEffectInstance(effect));
        role.gear.mirror(player, role.model, role.form == MonsterForm.CREEPER);
    }
    public static void afterNativeAttack(ServerPlayer player) {
        var role = ROLES.get(player.getUUID()); if (role == null || role.model == null) return;
        role.gear.finish(player, role.model, role.form == MonsterForm.CREEPER);
        repairLoadout(player);
        MonsterDisguise.refreshEquipment(player);
    }

    public static SoundEvent hurtSound(ServerPlayer player) { var form = currentForm(player); return form == null ? null : form.hurtSound; }
    public static SoundEvent deathSound(ServerPlayer player) { var form = currentForm(player); return form == null ? null : form.deathSound; }
    public static void updateEnvironment(ServerPlayer player) {
        var role = ROLES.get(player.getUUID());
        if (role == null || role.model == null || !player.isAlive()) return;
        syncNativeContext(player, role);
        // Daylight immunity is an intentional role rule; real fire and lava remain harmful unless the species is fire immune.
        var conversion = role.form.conversion();
        boolean exposed = conversion != null && conversion.exposed().test(player);
        // Keep 26.3 ConversionTracker boundaries, with shorter player-only phase durations.
        if (!exposed) { role.exposure = -1; role.conversion = -1; return; }
        if (role.exposure < 0) teachConversion(player, role.form);
        if (role.conversion >= 0) {
            if (--role.conversion < 0) convert(player, conversion.into());
        } else if (++role.exposure >= ENVIRONMENT_EXPOSURE_TICKS) role.conversion = ENVIRONMENT_CONVERSION_TICKS;
    }
    /** The first soak of a round tells what the water or snow will do; the conversion itself needs no words. */
    private static void teachConversion(ServerPlayer player, MonsterForm form) {
        var server = player.level().getServer();
        dev.hardrush.round.RoundRuntime.snapshot(server).ifPresent(round -> {
            if (dev.hardrush.notice.Notices.firstInRound(player, round.roundId(), "convert:" + form))
                dev.hardrush.notice.Notices.hint(player, form.conversion().hint());
        });
    }
    /** Purpose of the bound trident every drowned holds; it parks and resumes with the drowned it belongs to. */
    public static final String SEA_TRIDENT = "sea_trident";
    /** Purpose of the bound golden sword every zombified piglin holds; it parks and resumes like the drowned's trident. */
    public static final String PIGLIN_SWORD = "piglin_sword";
    /** Purpose of the bound iron spear every zombie-line horseman holds, a zombie or a husk horseman (docs/plan/骑兵形态.md §2, §7). */
    public static final String HORSEMAN_SPEAR = "horseman_spear";
    /** Purpose of the bound iron helmet a skeleton horseman wears where its head was bare (docs/plan/骑兵形态.md §3). */
    public static final String HORSEMAN_HELMET = "horseman_helmet";
    /** Armour and weapons a sortie spawned with by its tier, unlike vault gear, which coins bought. */
    public static final String SPAWN_GEAR = "spawn_gear";
    /** Purpose of the echo shard that channels the return to camp. */
    public static final String RETURN_SHARD = "return";
    private static final String RETRACK_NEEDLE = "指针指向你的追猎目标 · 目标在其他维度时乱转";
    static final String TRIDENT_USAGE = "投出的是副本，可以一直投 · 每 "
            + Notices.key(MonsterNativeWeapons.TRIDENT_INTERVAL_TICKS / 20) + " 秒一次";

    /**
     * The body just put down at its current position lands as the form the site gives ({@link MonsterHabitat}),
     * without the conversion: it never was the other species here. It has just arrived holding nothing it is
     * using, so a form weapon goes straight into its hand. A body that already is the right form keeps it, and
     * one that parked without its gear takes it now; a horseman's live mount comes along.
     * @param submerged the landing is under water ({@code SafeDeployment.Result.submerged()})
     * @param travel how the quarry gets away ({@code SafeDeployment.travel}), {@code AFOOT} unless the landing has room
     *        for a mount ({@code SafeDeployment.Result.mounted()}): only then does a body turn into a rider
     * @return whether the body changed form
     */
    public static boolean settle(ServerPlayer player, boolean submerged, MonsterHabitat.Travel travel) {
        return settle(player, submerged, travel, false);
    }
    /**
     * {@link #settle(ServerPlayer, boolean, MonsterHabitat.Travel)} for a sortie's landing ({@link MonsterHabitat#sortie})
     * or, with {@code retrack}, a retrack's ({@link MonsterHabitat#retrack}). The landing has room for a mount.
     */
    public static boolean settle(ServerPlayer player, boolean submerged, MonsterHabitat.Travel travel, boolean retrack) {
        return settle(player, submerged, travel, retrack, true);
    }
    /**
     * {@link #settle(ServerPlayer, boolean, MonsterHabitat.Travel, boolean)}; {@code stable}: the landing was chosen with
     * room for the hunter's mount ({@code SafeDeployment.Result.mounted()}). Without it a rider landing there leaves its
     * live mount where it was, still its own, and stays a rider on foot (docs/plan/骑兵形态.md §4); the next landing
     * with room brings the mount along again.
     */
    public static boolean settle(ServerPlayer player, boolean submerged, MonsterHabitat.Travel travel, boolean retrack, boolean stable) {
        var role = ROLES.get(player.getUUID());
        if (role == null || !(player.level() instanceof ServerLevel level)) return false;
        var site = MonsterHabitat.at(level, player.blockPosition(), submerged, travel);
        var form = landing(role.form, site, retrack);
        if (form != role.form) { convert(player, form, true); return true; }
        if (form.gear != null) { formGear(player, form, true); repairLoadout(player); }
        // A teleport throws the rider off; a live mount is brought along, a dead one stays dead (docs/plan/骑兵形态.md §1).
        if (form.mount() != null && stable) MonsterMounts.follow(player);
        return false;
    }
    /** The form a body that is {@code current} lands as at {@code site}: a retrack's landing or a sortie's. */
    private static MonsterForm landing(MonsterForm current, MonsterHabitat.Site site, boolean retrack) {
        return retrack ? MonsterHabitat.retrack(current, site) : MonsterHabitat.sortie(current, site);
    }
    /**
     * The rider form {@code player} would land as at {@code site} with its {@linkplain MonsterForm#mount mount} (and
     * the {@linkplain MonsterForm#pillion rider behind it}) under it, exactly as {@link #deploy} and {@link #settle} will
     * decide it there; null when it would land on foot. A sortie lands as whatever the site makes of the role's base
     * form; a retrack keeps the form it is, and an existing rider only brings its mount along while that still lives
     * ({@link MonsterMounts#follow}).
     */
    public static MonsterForm landingHorseman(ServerPlayer player, dev.hardrush.core.round.MonsterRole kind,
                                              MonsterHabitat.Site site, boolean retrack) {
        var current = retrack ? currentForm(player) : MonsterForm.base(kind);
        if (current == null || current.role != kind) return null;
        var form = landing(current, site, retrack);
        if (form.mount() == null) return null;
        if (form == current && MonsterMounts.mount(player) == null) return null;
        return form;
    }
    /** The environment turns the body: water makes a zombie a drowned, powder snow a skeleton a stray. */
    public static void convert(ServerPlayer player, MonsterForm form) { convert(player, form, false); }
    private static void convert(ServerPlayer player, MonsterForm form, boolean risen) {
        var role = ROLES.get(player.getUUID());
        if (role == null || role.form.role != form.role || role.form == form) return;
        var turning = role.form.conversion();
        boolean rider = role.form.mount() != null;
        var from = role.form;
        stopActions(player); role.form = form; role.exposure = 0; role.conversion = -1;
        // Out of the saddle for good: the mount leaves with the form (docs/plan/骑兵形态.md §4).
        if (rider) MonsterMounts.dismiss(player);
        dropForeignGear(player, form);
        float health = player.getHealth();
        bind(player, role, false); player.setHealth(Math.min(health, player.getMaxHealth()));
        // Every change of form during a sortie passes here: the environment's, a landing's and a retrack's.
        dev.hardrush.round.RoundMoments.publish(player.level().getServer(),
                new dev.hardrush.round.RoundMoments.MonsterTransformed(actor(player), from, form, Optional.of(dev.hardrush.round.RoundMoments.Spot.of(player))));
        if (form.egg != null) {
            // The eggs follow the species: a drowned hatches drowned. A rider's squad eggs are adult eggs again, one for
            // one, whatever the body turns into: a new rider form enlists its own afresh (mountUp).
            for (var place : stash(player)) {
                var old = place.get();
                boolean baby = MonsterItems.matches(player, old, MonsterCompanions.BABY_EGG);
                boolean enlisted = MonsterItems.matches(player, old, MonsterCompanions.HORSEMAN_EGG);
                if (baby || enlisted || MonsterItems.matches(player, old, MonsterCompanions.ADULT_EGG))
                    place.set(MonsterCompanions.egg(player, baby, form).copyWithCount(old.getCount()));
            }
        }
        formGear(player, form, risen);
        // Only a landing makes a rider: the mount comes out under the body just bound.
        if (risen) mountUp(player, role);
        if (!risen && turning != null && turning.into() == form) {
            player.level().playSound(null, player.blockPosition(), turning.sound(), SoundSource.HOSTILE, 1, 1);
            // The native conversion sound and the changed eggs and model say it; no chat line.
        }
        repairLoadout(player);
    }
    /**
     * The old species' gear goes with it: a zombified piglin turned drowned trades its sword for a trident, one back in
     * a zombie's body keeps no sword, and a skeleton horseman off its horse no helmet. Removes every form's gear but
     * {@code form}'s own.
     */
    private static void dropForeignGear(ServerPlayer player, MonsterForm form) {
        for (var other : MonsterForm.values())
            if (other.gear != null && (form.gear == null || !form.gear.purpose().equals(other.gear.purpose())))
                dropFormGear(player, other.gear);
    }
    /** Removes every bound copy of {@code gear}: inventory, worn and held slots, cursor and crafting grid. */
    private static void dropFormGear(ServerPlayer player, MonsterForm.Gear gear) {
        for (var place : stash(player)) if (MonsterItems.matches(player, place.get(), gear.purpose())) place.set(ItemStack.EMPTY);
    }
    /** Whether {@code player} carries a bound copy of {@code gear} anywhere {@link #dropFormGear} looks. */
    private static boolean carriesFormGear(ServerPlayer player, MonsterForm.Gear gear) {
        for (var place : stash(player)) if (MonsterItems.matches(player, place.get(), gear.purpose())) return true;
        return false;
    }
    /**
     * A form with its own {@link MonsterForm.Gear} has one bound copy of it, however it became that form: every
     * drowned holds one bound trident. Vanilla gives a converted drowned none and a spawned one only sometimes; here
     * the form is the weapon, so a player never has to tell the two ways apart.
     * Worn gear goes on where that slot is bare, and only there, as the skeleton trap's helmet does
     * ({@code SkeletonTrapGoal.createSkeleton}); a body already wearing something there goes without.
     * A weapon, with {@code intoHand}: a sortie that just rose from the sea takes it into its hand, moving what it held
     * aside; one converted mid-sortie keeps what it is using and finds the weapon in the first free slot, hotbar first.
     * A full inventory gets none this time; it is never dropped, and the next resume of the parked body tops it up.
     */
    private static void formGear(ServerPlayer player, MonsterForm form, boolean intoHand) {
        var gear = form.gear;
        if (gear == null) return;
        if (carriesFormGear(player, gear)) return;
        var item = MonsterItems.bind(player, gear.item().get(), gear.purpose());
        if (gear.worn()) {
            if (player.getItemBySlot(gear.slot()).isEmpty()) player.setItemSlot(gear.slot(), item);
            return;
        }
        var inventory = player.getInventory();
        int slot = inventory.getSelectedSlot();
        var held = inventory.getItem(slot);
        if (held.isEmpty()) { inventory.setItem(slot, item); return; }
        int free = inventory.getFreeSlot();
        if (free < 0) return;
        if (intoHand) { inventory.setItem(slot, item); inventory.setItem(free, held); }
        else inventory.setItem(free, item);
    }
    public static String status(ServerPlayer player) {
        var role = ROLES.get(player.getUUID());
        if (role == null) return "monster=off";
        return "monster=" + role.form.id() + "; nativeMaxHealth=" + role.model.getMaxHealth()
            + "; nativeMovementAttribute=" + role.model.getAttributeValue(Attributes.MOVEMENT_SPEED)
            + "; playerMovementEquivalent=" + player.getAttributeValue(Attributes.MOVEMENT_SPEED)
            + "; nativeAttackDamage=" + role.model.getAttributeValue(Attributes.ATTACK_DAMAGE)
            + "; intrinsicArmor=" + player.getAttribute(Attributes.ARMOR).getBaseValue()
            + "; equipment=inventory; ordinaryItems=false; burstRemaining=" + role.burstRemaining + "; arrowsFired=" + role.arrowsFired;
    }
    public static void tick(MinecraftServer server) {
        // Ahead of MonsterDisguise.tick: a rider boards in the tick after its skin refresh, never in the same one.
        MonsterMounts.tick(server);
        for (var entry : List.copyOf(ROLES.entrySet())) {
            Role role = entry.getValue(); ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null || !player.isAlive()) continue;
            MonsterWorthRewards.showWorth(player);
            if (role.form.skeleton()) MonsterBowDisplay.update(player, role.form, burstCooldownRemaining(player),
                    volleyCooldownMillis(player, role));
            else MonsterBowDisplay.clear(player);
            boolean aiming = volleying(player);
            if (aiming != role.volleyPose) { role.volleyPose = aiming; MonsterDisguise.refreshMetadata(player); }
            if (!MonsterRoundRuntime.canAct(player)) {
                role.burstRemaining = 0; role.chargeTick = -1; MonsterNativeWeapons.clear(player);
                MonsterMining.clear(player);
                MonsterCreeper.cancelInput(player); player.stopUsingItem(); continue;
            }
            ensureBound(player, role);
            MonsterGait.update(player, role.model.getAttribute(Attributes.MOVEMENT_SPEED).getBaseValue());
            // A body never sprints on foot nor on a horse; a camel's rider sprints and dashes natively (MonsterMounts.sprints).
            if (!MonsterMounts.sprints(player)) player.setSprinting(false);
            if (player.gameMode.getGameModeForPlayer() != GameType.ADVENTURE) {
                MonsterMining.clear(player);
                player.setGameMode(GameType.ADVENTURE);
            }
            player.getFoodData().setFoodLevel(6); player.getFoodData().setSaturation(0);
            repairLoadout(player);
            // Rebinding can be requested again during one server tick; timers advance only once.
            if (role.lastBodyTick != server.getTickCount()) {
                role.lastBodyTick = server.getTickCount();
                updateEnvironment(player); MonsterNativeWeapons.tick(player);
                MonsterMining.tick(player);
                if (role.form == MonsterForm.CREEPER) MonsterCreeper.tick(player);
            }
            if (role.chargeTick >= 0 && (!player.isUsingItem() || !player.getItemInHand(role.bowHand).is(Items.BOW))) role.chargeTick = -1;
            if (role.chargeTick >= 0 && !role.volleyCued && player.isShiftKeyDown()
                    && volleyBow(player, player.getItemInHand(role.bowHand)) && burstCooldownRemaining(player) <= 0
                    && server.getTickCount() - role.chargeTick >= role.value("skeleton.bowChargeTicks")) {
                role.volleyCued = true; MonsterBowDisplay.fullDrawCue(player);
            }
            if (server.getTickCount() >= role.nextAmbientTick) {
                role.model.playAmbientSound(); role.nextAmbientTick = server.getTickCount() + role.model.getAmbientSoundInterval() + player.getRandom().nextInt(80);
            }
            if (role.burstRemaining > 0 && System.nanoTime() >= role.nextBurstAt) {
                // The volley is loosed from the bow in hand; switching it away cancels the unfired arrows.
                var bow = player.getItemInHand(role.bowHand);
                if (volleyBow(player, bow)) { shoot(player, role, bow); role.burstRemaining--; }
                else role.burstRemaining = 0;
                role.nextBurstAt = System.nanoTime() + role.millis("skeleton.burstIntervalMillis") * 1_000_000L;
            }
        }
    }
    public static void onDisconnect(ServerPlayer player) {
        var role = ROLES.get(player.getUUID()); if (role == null) return;
        stopActions(player); MonsterMining.forget(player); MonsterCompanions.clearOwner(player);
        role.disconnectedHealth = player.getHealth(); role.disconnectedSource = player;
        role.disconnectedSlot = player.getInventory().getSelectedSlot();
        player.closeContainer(); role.disconnectedInventory = copyInventory(player);
        restoreOriginal(player, role); role.player = null; role.model = null;
        MonsterAiIdentity.changed(player);
    }
    public static void onJoin(ServerPlayer player) {
        var role = ROLES.get(player.getUUID());
        if (role != null && player.isAlive()) { restoreBodyInventory(player, role); bind(player, role, false); }
    }
    private static void restoreBodyInventory(ServerPlayer player, Role role) {
        if (role.disconnectedInventory == null) return;
        for (int i = 0; i < role.disconnectedInventory.size(); i++) player.getInventory().setItem(i, role.disconnectedInventory.get(i).copy());
        player.getInventory().setSelectedSlot(role.disconnectedSlot);
        role.disconnectedInventory = null;
    }
    public static void stop(MinecraftServer server) {
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) clear(player);
        for (var role : List.copyOf(ROLES.values())) if (role.disconnectedSource != null) clear(role.disconnectedSource);
        ROLES.clear(); BURST_READY.clear(); MonsterBowDisplay.clearAll();
    }
    private static void stopActions(ServerPlayer player) {
        var role = ROLES.get(player.getUUID()); if (role != null) { role.burstRemaining = 0; role.chargeTick = -1; }
        MonsterMining.clear(player);
        MonsterNativeWeapons.clear(player); MonsterCreeper.clear(player); player.stopUsingItem();
    }

    public static boolean attack(ServerPlayer player, Entity target) {
        MonsterMining.clear(player);
        dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, "攻击");
        var role = ROLES.get(player.getUUID());
        if (role == null || !MonsterRoundRuntime.canAct(player) || !player.isAlive() || role.form == MonsterForm.CREEPER
                || role.form.skeleton() && player.getMainHandItem().is(Items.BOW)
                || player.getMainHandItem().is(ItemTags.SPEARS) || !(target instanceof LivingEntity living)
                || !legalTarget(player.getUUID(), player.level(), target)
                || dev.hardrush.pact.DuskPactRuntime.reject(player, target)) return false;
        syncNativeContext(player, role);
        if (!role.model.isWithinMeleeAttackRange(living) || !player.hasLineOfSight(target)
                || player.level().getServer().getTickCount() < role.nextMeleeTick) return false;
        role.nextMeleeTick = player.level().getServer().getTickCount() + (int) role.value("zombie.meleeIntervalTicks");
        boolean hit = role.model.doHurtTarget(player.level(), target);
        afterNativeAttack(player);
        return hit;
    }
    public static boolean useControl(ServerPlayer player, InteractionHand hand) {
        var role = ROLES.get(player.getUUID());
        if (role == null || !player.isAlive()) return false;
        MonsterMining.clear(player);
        var item = player.getItemInHand(hand);
        if (MonsterItems.matches(player, item, RETURN_SHARD)) return dev.hardrush.lobby.LobbyRuntime.useReturn(player);
        if (MonsterItems.matches(player, item, HuntRetracks.PURPOSE)) return dev.hardrush.lobby.LobbyRuntime.useRetrack(player, item);
        if (!MonsterRoundRuntime.canAct(player)) return false;
        dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, channelBreak(player, hand, "使用物品"));
        if (MonsterPotions.holds(player, hand)) return MonsterPotions.drink(player, hand);
        if (isEgg(player, item)) return MonsterCompanions.use(player, hand);
        if (MonsterBox.isBox(player, item)) return MonsterBox.use(player, hand);
        if (role.form == MonsterForm.CREEPER) return MonsterCreeper.use(player, hand);
        if (role.form.skeleton() && item.is(Items.BOW)) {
            if (MonsterRoundRuntime.casting(player) || role.burstRemaining > 0 || role.chargeTick >= 0
                    || player.level().getServer().getTickCount() < role.nextBowTick) return false;
            role.chargeTick = player.level().getServer().getTickCount(); role.bowHand = hand; role.volleyCued = false;
            player.startUsingItem(hand); return true;
        }
        return MonsterNativeWeapons.startUse(player, hand);
    }
    private static boolean isEgg(ServerPlayer player, ItemStack item) { return MonsterCompanions.ownEgg(player, item); }
    public static boolean performingSkill(ServerPlayer player) {
        var role = ROLES.get(player.getUUID());
        return role != null && (role.burstRemaining > 0 || role.chargeTick >= 0 || MonsterRoundRuntime.casting(player)
                || MonsterNativeWeapons.using(player));
    }
    /** The return shard or the retrack compass: using it starts, or repeats, a channel instead of breaking one. */
    private static boolean channelControl(ServerPlayer player, InteractionHand hand) {
        var item = player.getItemInHand(hand);
        return MonsterItems.matches(player, item, RETURN_SHARD) || MonsterItems.matches(player, item, HuntRetracks.PURPOSE);
    }
    /**
     * A use packet that leaves a running channel alone: the control itself, or the rest of a click a control answered.
     * @param item the plain item use (UseItem), as opposed to a creature or block under the crosshair
     */
    public static boolean keepsChannel(ServerPlayer player, InteractionHand hand, boolean item) {
        return isMonster(player) && (channelControl(player, hand) || MonsterClicks.answered(player, MonsterClicks.Step.of(hand, item)));
    }
    public static void releaseUsingItem(ServerPlayer player) {
        var form = currentForm(player); if (form == null) return;
        if (form == MonsterForm.CREEPER) MonsterCreeper.release(player);
        else if (form.skeleton()) releaseBow(player);
        else MonsterNativeWeapons.release(player);
    }
    public static void releaseBow(ServerPlayer player) {
        var role = ROLES.get(player.getUUID()); if (role == null) return;
        int started = role.chargeTick; role.chargeTick = -1;
        boolean holding = player.getItemInHand(role.bowHand).is(Items.BOW);
        player.stopUsingItem();
        if (!MonsterRoundRuntime.canAct(player) || !role.form.skeleton() || !holding || started < 0 || role.burstRemaining > 0
                || player.level().getServer().getTickCount() - started < role.value("skeleton.bowChargeTicks")) return;
        // Sneak is read at release: crouching mid-draw still looses the volley; a cooling volley or a
        // picked-up world bow falls back to one arrow.
        if (player.isShiftKeyDown()) {
            if (!volleyBow(player, player.getItemInHand(role.bowHand))) {
                volleyHint(player, "只有" + MonsterBowDisplay.bowName(role.form) + "能三连射");
            } else {
                if (burst(player, role.bowHand)) return;
                long remaining = burstCooldownRemaining(player);
                if (remaining > 0) volleyHint(player, "三连射冷却中 · " + dev.hardrush.notice.Notices.key((remaining + 999) / 1000) + " 秒");
            }
        }
        shoot(player, role, player.getItemInHand(role.bowHand));
    }
    /** Remaining volley cooldown from the round record, the celebration memory or standalone tooling. */
    static long burstCooldownRemaining(ServerPlayer player) {
        var formal = MonsterRoundRuntime.skillRemaining(player, MonsterSkill.SKELETON_BURST);
        if (formal.isPresent()) return formal.getAsLong();
        Long ready = BURST_READY.get(player.getUUID());
        return ready == null ? 0 : Math.max(0, (ready - System.nanoTime() + 999_999) / 1_000_000);
    }
    /** The native body keeps its bow raised from release until the volley's last arrow. */
    public static boolean volleying(ServerPlayer player) {
        var role = ROLES.get(player.getUUID());
        return role != null && role.form.skeleton() && (role.burstRemaining > 0 || MonsterRoundRuntime.casting(player));
    }
    private static void volleyHint(ServerPlayer player, String text) {
        dev.hardrush.lobby.LobbyInteractions.get(player.level().getServer()).ifPresent(router -> router.hints(player)
                .offer("volley", dev.hardrush.core.lobby.LobbyHints.Priority.PROGRESS, text, System.nanoTime() / 1_000_000 + 1500));
    }
    /**
     * The volley belongs to the sortie's own bow (born or bought). A bow picked up in the world shoots
     * single arrows, as it would for a native skeleton, and keeps its own name.
     */
    public static boolean volleyBow(ServerPlayer player, ItemStack stack) {
        return stack.is(Items.BOW) && MonsterItems.owned(player, stack);
    }
    /** Looses the volley from whichever hand holds the sortie bow, main hand first. */
    public static boolean burst(ServerPlayer player) {
        if (volleyBow(player, player.getMainHandItem())) return burst(player, InteractionHand.MAIN_HAND);
        return volleyBow(player, player.getOffhandItem()) && burst(player, InteractionHand.OFF_HAND);
    }
    private static boolean burst(ServerPlayer player, InteractionHand hand) {
        var role = ROLES.get(player.getUUID());
        if (role == null || !MonsterRoundRuntime.canAct(player) || !player.isAlive() || !role.form.skeleton()
                || !volleyBow(player, player.getItemInHand(hand)) || role.burstRemaining > 0) return false;
        dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, "施放技能");
        var formal = MonsterRoundRuntime.cast(player, MonsterSkill.SKELETON_BURST, () -> {
            if (ROLES.get(player.getUUID()) != role || !volleyBow(player, player.getItemInHand(hand))) return false;
            startBurst(player, role, hand); return true;
        });
        if (formal.isPresent()) return formal.orElseThrow();
        long now = System.nanoTime();
        if (now < BURST_READY.getOrDefault(player.getUUID(), 0L)) return false;
        BURST_READY.put(player.getUUID(), now + volleyCooldownMillis(player, role) * 1_000_000L);
        startBurst(player, role, hand); return true;
    }
    /** The volley's rest for this sortie's tier (docs/plan/悬赏分档与追猎强度.md §5.3). */
    static long volleyCooldownMillis(ServerPlayer player, Role role) {
        // The same tier the engine reserves the cooldown with, so the bow's display never disagrees with the round.
        return MonsterSkill.SKELETON_BURST.cooldownMillis(role.rules, MonsterRoundRuntime.committedTier(player));
    }
    private static void startBurst(ServerPlayer player, Role role, InteractionHand hand) {
        player.stopUsingItem(); role.chargeTick = -1; role.bowHand = hand;
        shoot(player, role, player.getItemInHand(hand));
        role.burstRemaining = (int) role.value("skeleton.burstCount") - 1;
        role.nextBurstAt = System.nanoTime() + role.millis("skeleton.burstIntervalMillis") * 1_000_000L;
    }
    public static ItemStack selectedArrow(ServerPlayer player) {
        if (shootable(player, player.getOffhandItem())) return player.getOffhandItem();
        for (int i = 0; i < 36; i++) if (shootable(player, player.getInventory().getItem(i))) return player.getInventory().getItem(i);
        return new ItemStack(Items.ARROW);
    }
    /**
     * Arrows the body would loose: a bought tipped arrow whose potion the form's own arrows already carry adds
     * nothing, so a stray keeps its slowness arrows and a bogged its poison arrows in the backpack, unspent.
     */
    private static boolean shootable(ServerPlayer player, ItemStack stack) {
        if (!stack.is(ItemTags.ARROWS)) return false;
        var form = currentForm(player);
        var own = form == null ? null : form.arrowEffect();
        if (own == null || !MonsterItems.matches(player, stack, SHOP_ARROW)) return true;
        var potion = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY).potion();
        return potion.isEmpty() || potion.get().value().getEffects().stream().noneMatch(effect -> effect.is(own.effect()));
    }
    /**
     * Caps the form's own effect on {@code arrow} (§3): a player's stray or parched would otherwise slow or weaken
     * for vanilla's thirty seconds. The potion of a bought tipped arrow is its own and is left as it is.
     */
    private static void capOwnEffect(AbstractArrow arrow, MonsterForm.ArrowEffect own) {
        var stack = arrow.getPickupItemStackOrigin();
        var contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) return;
        var effects = contents.customEffects().stream().map(effect -> effect.is(own.effect()) && effect.getDuration() > own.maxTicks()
                ? new MobEffectInstance(own.effect(), own.maxTicks(), effect.getAmplifier(), effect.isAmbient(), effect.isVisible(), effect.showIcon())
                : effect).toList();
        stack.set(DataComponents.POTION_CONTENTS, new PotionContents(contents.potion(), contents.customColor(), effects, contents.customName()));
    }
    /** Purpose of the tipped arrows bought from the witch: real ammunition, unlike the endless plain arrow. */
    static final String SHOP_ARROW = "shop_arrow";
    private static void shoot(ServerPlayer player, Role role, ItemStack weapon) {
        if (weapon.isEmpty()) return;
        syncNativeContext(player, role);
        var ammunition = selectedArrow(player);
        var skeleton = (MonsterSkeletonAccessor) role.model;
        AbstractArrow arrow = skeleton.hardrush$getArrow(ammunition, 1, weapon);
        if (role.form.arrowEffect() != null) capOwnEffect(arrow, role.form.arrowEffect());
        // Bought tipped arrows are real ammunition; any other arrow stays an unlimited native template.
        if (MonsterItems.matches(player, ammunition, SHOP_ARROW)) ammunition.shrink(1);
        arrow.setOwner(player); MonsterCombatRuntime.stampSource(arrow, player);
        arrow.entityTags().add(SHOT_OWNER + player.getUUID()); arrow.entityTags().add(SHOT_BINDING + role.binding);
        arrow.entityTags().add(SHOT_FORM + role.form.id());
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED; arrow.setCritArrow(false);
        Vec3 aim = player.getLookAngle();
        Projectile.spawnProjectileUsingShoot(arrow, player.level(), weapon, aim.x, aim.y, aim.z, 1.6f, 14 - player.level().getDifficulty().getId() * 4);
        // The native model's own rest between shots (AbstractSkeleton.reassessWeaponGoal): bogged and parched are slower.
        role.nextBowTick = player.level().getServer().getTickCount() + (player.level().getDifficulty() == net.minecraft.world.Difficulty.HARD
                ? skeleton.hardrush$getHardAttackInterval() : skeleton.hardrush$getAttackInterval());
        role.arrowsFired++;
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.SKELETON_SHOOT, SoundSource.HOSTILE, 1, 1);
    }
    /** Retained as a rejected historical prototype entry point, never a second egg supply. */
    @Deprecated public static boolean summon(ServerPlayer player) { return false; }
    public static boolean ignite(ServerPlayer player) { return MonsterCreeper.use(player, InteractionHand.MAIN_HAND); }
    /** Igniting on purpose or burning a lit fuse; the passive swell a landing adds is not igniting. */
    public static boolean isIgniting(ServerPlayer player) { return MonsterCreeper.isIgniting(player); }
    /** Whether {@code human} may light {@code creeper} now: the same round, the pact and protection rules as a hit. */
    private static boolean mayIgnite(ServerPlayer human, ServerPlayer creeper) {
        return creeper.level() == human.level() && creeper.level() instanceof net.minecraft.server.level.ServerLevel level
                && !dev.hardrush.protection.ProtectionRuntime.protectedEntity(human)
                && !dev.hardrush.pact.DuskPactRuntime.reject(human, creeper)
                && dev.hardrush.lobby.LobbyRuntime.targetAllowed(human.getUUID(), level, creeper);
    }
    /**
     * The word a monster sees when one of its clicks breaks a return or retrack channel: lighting its igniter or
     * hatching an egg is a skill; anything else is {@code fallback}.
     */
    public static String channelBreak(ServerPlayer player, InteractionHand hand, String fallback) {
        var stack = player.getItemInHand(hand);
        return MonsterItems.matches(player, stack, MonsterCreeper.IGNITER) || isEgg(player, stack) ? "施放技能" : fallback;
    }
    static void nativeCreeperBlast(Creeper creeper, UUID owner, Vec3 position, float strength) {
        var level = (ServerLevel) creeper.level();
        var calculator = new ExplosionDamageCalculator() {
            @Override public boolean shouldDamageEntity(Explosion explosion, Entity target) { return legalTarget(owner, level, target); }
            @Override public float getKnockbackMultiplier(Entity target) { return legalTarget(owner, level, target) ? super.getKnockbackMultiplier(target) : 0; }
        };
        level.explode(creeper, null, calculator, position, strength, false, Level.ExplosionInteraction.MOB);
    }
    public static UUID summonOwner(Entity entity) { return MonsterCompanions.owner(entity); }
    public static UUID summonEvent(Entity entity) { return MonsterCompanions.event(entity); }
    public static void configureSummon(Zombie child) { MonsterCompanions.configure(child); }
    public static Entity nativeArrowShooter(AbstractArrow arrow, Entity vanilla) {
        UUID owner = taggedOwner(arrow, SHOT_OWNER);
        if (owner == null || !(arrow.level() instanceof ServerLevel level)) return vanilla;
        var role = ROLES.get(owner);
        if (role != null && role.form.skeleton() && role.model != null && role.model.level() == level
                && arrow.entityTags().contains(SHOT_BINDING + role.binding)
                && MonsterCombatRuntime.source(arrow).equals(MonsterCombatRuntime.source(role.model))) return role.model;
        Mob source = shotForm(arrow).type.create(level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
        source.entityTags().add(NATIVE_BODY); source.setUUID(owner);
        if (vanilla != null) source.setId(vanilla.getId());
        return source;
    }
    /** The skeleton-line form that loosed {@code arrow}; arrows from before the tag existed read as a skeleton. */
    private static MonsterForm shotForm(AbstractArrow arrow) {
        for (String tag : arrow.entityTags()) if (tag.startsWith(SHOT_FORM)) {
            var form = MonsterForm.byId(tag.substring(SHOT_FORM.length()));
            if (form != null) return form;
        }
        return MonsterForm.SKELETON;
    }
    private static UUID taggedOwner(Entity entity, String prefix) {
        if (entity == null) return null;
        for (String tag : entity.entityTags()) if (tag.startsWith(prefix)) {
            try { return UUID.fromString(tag.substring(prefix.length())); } catch (IllegalArgumentException ignored) { return null; }
        }
        return null;
    }
    public static boolean legalHumanTarget(UUID owner, ServerLevel level, Entity target) {
        return target instanceof ServerPlayer player && !isMonster(player) && legalTarget(owner, level, target);
    }
    public static boolean legalTarget(UUID owner, ServerLevel level, Entity target) {
        if (target == null || owner.equals(target.getUUID()) || target.level() != level || !target.isAlive() || target.isRemoved()
                || target.isInvulnerable() || ProtectionRuntime.protectedEntity(target) || isNativeBody(target)) return false;
        if (target instanceof ServerPlayer player)
            return !player.isSpectator() && !player.getAbilities().invulnerable
                && dev.hardrush.lobby.LobbyRuntime.targetAllowed(owner, level, target);
        return target instanceof Mob && !(target instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon);
    }
    private static boolean allowDamage(LivingEntity target, DamageSource source, float amount) {
        if (target instanceof ServerPlayer player && currentForm(player) == MonsterForm.CREEPER) {
            MonsterInventory.repairArmor(player);
            ((MonsterLivingAccessor) player).hardrush$detectEquipmentUpdates();
        }
        Entity direct = source.getDirectEntity(), causing = source.getEntity();
        if (MonsterCombatRuntime.source(direct).isPresent()) return !MonsterCombatRuntime.reject(direct, target);
        if (direct instanceof net.minecraft.world.entity.AreaEffectCloud && causing != null && isMonster(causing))
            return legalTarget(causing.getUUID(), (ServerLevel) target.level(), target);
        if (direct instanceof Projectile && MonsterCombatRuntime.source(direct).isEmpty()
                && dev.hardrush.combat.CombatRuntime.originOf(direct).filter(o -> o.actor().identity().isActiveHuman()).isPresent()) return true;
        if (summonOwner(causing) != null) return MonsterCompanions.allowedTarget(causing, target);
        UUID owner = taggedOwner(direct, SHOT_OWNER);
        if (owner == null && causing != null && !(causing instanceof Player) && ROLES.containsKey(causing.getUUID())) owner = causing.getUUID();
        if (owner != null) return legalTarget(owner, (ServerLevel) target.level(), target);
        return !(causing instanceof ServerPlayer player && isMonster(player));
    }

    /** The native model lives in its body's level, bound to this very body; rebinding happens once per change. */
    private static void ensureBound(ServerPlayer player, Role role) {
        if (role.player != player || role.model == null || role.model.level() != player.level()) bind(player, role, false);
    }
    private static void bind(ServerPlayer player, Role role, boolean heal) {
        MonsterMining.clear(player);
        float resumedHealth = role.player == null ? role.disconnectedHealth : Float.NaN;
        role.player = player; role.disconnectedSource = null;
        // Unregistered template: peaceful difficulty must not veto a body that never spawns.
        role.model = role.form.type.create(player.level(), new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
        if (role.model == null) throw new IllegalStateException("Native monster template unavailable");
        role.model.setUUID(player.getUUID()); role.model.setId(player.getId()); role.model.entityTags().add(NATIVE_BODY);
        String species = role.form.role.name().toLowerCase(Locale.ROOT);
        role.model.getAttribute(Attributes.MAX_HEALTH).setBaseValue(role.value(species + ".maxHealth") * role.form.maxHealthScale);
        role.model.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(role.value(species + ".movementAttribute"));
        role.model.getAttribute(Attributes.ARMOR).setBaseValue(role.value(species + ".armor"));
        if (role.form.zombie()) role.model.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(role.value("zombie.baseMeleeDamage"));
        MonsterCombatRuntime.stampSource(role.model, player);
        role.gear.bind(player, role.model, role.form == MonsterForm.CREEPER);
        role.nextAmbientTick = player.level().getServer().getTickCount() + 80;
        player.stopUsingItem(); player.stopRiding(); player.setSprinting(false); player.setGameMode(GameType.ADVENTURE);
        for (var attribute : CONTROLLED) {
            var instance = player.getAttribute(attribute);
            if (attribute.equals(Attributes.MOVEMENT_SPEED)) {
                // A native mob moves by attribute²: MoveControl feeds its speed in as forward input too. A player's input
                // is 1.0, so the body walks as the native monster on attribute² (docs/plan/怪物移速换算.md); MonsterGait
                // squares the modifiers on top.
                double speed = role.model.getAttribute(attribute).getBaseValue(); instance.setBaseValue(speed * speed);
            } else if (attribute.equals(Attributes.ATTACK_SPEED)) instance.setBaseValue(1);
            else if (role.model.getAttributes().hasAttribute(attribute)) instance.setBaseValue(role.model.getAttribute(attribute).getBaseValue());
        }
        if (heal) player.setHealth(player.getMaxHealth());
        else if (!Float.isNaN(resumedHealth)) player.setHealth(Math.min(resumedHealth, player.getMaxHealth()));
        role.disconnectedHealth = Float.NaN;
        player.getFoodData().setFoodLevel(6); player.getFoodData().setSaturation(0);
        wearOwnEffects(player, role.form);
        MonsterDisguise.apply(player, role.form.id());
        if (role.model instanceof Creeper creeper) MonsterCreeper.bindModel(player, creeper);
        player.level().getServer().getPlayerList().sendAllPlayerInfo(player); MonsterAiIdentity.changed(player);
    }
    public static void repairLoadout(ServerPlayer player) {
        var role = ROLES.get(player.getUUID()); if (role == null || role.model == null) return;
        MonsterInventory.repairArmor(player);
        boolean changed = role.gear.mirror(player, role.model, role.form == MonsterForm.CREEPER);
        ((MonsterLivingAccessor) player).hardrush$detectEquipmentUpdates();
        var speed = player.getAttribute(Attributes.ATTACK_SPEED);
        double offset = player.getMainHandItem().getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS,
            net.minecraft.world.item.component.ItemAttributeModifiers.EMPTY).compute(Attributes.ATTACK_SPEED, 0, EquipmentSlot.MAINHAND);
        speed.setBaseValue(MonsterNativeWeapons.attackSpeed(player) - offset);
        if (changed) MonsterDisguise.refreshEquipment(player);
        player.inventoryMenu.broadcastChanges();
    }
    /**
     * The fixed sortie controls' action-bar usage while held; the echo shard's and the trident's are also the first line
     * of their descriptions. A lit compass gives its usage too; a dark one says why: tracking, quarry lost, resting, or out of reach.
     */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        var role = ROLES.get(player.getUUID());
        if (role == null) return Optional.empty();
        if (stack.is(Items.ECHO_SHARD) && MonsterItems.matches(player, stack, RETURN_SHARD)) return Optional.of(returnUsage(role));
        if (stack.is(Items.COMPASS) && MonsterItems.matches(player, stack, HuntRetracks.PURPOSE))
            return Optional.of(Boolean.TRUE.equals(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)) ? retrackUsage(role)
                    : dev.hardrush.lobby.LobbyRuntime.channeling(player) ? "正在循迹"
                    : HuntRetracks.quarry(player).isEmpty() ? "目标已离线或阵亡，罗盘失去了指向"
                    : HuntRetracks.resting(player) ? "罗盘冷却中" : "目标暂时无法循迹");
        var outfitting = MonsterForm.outfitting(player, stack);
        return outfitting == null ? Optional.empty() : Optional.ofNullable(outfitting.gear.hint());
    }
    private static String retrackUsage(Role role) {
        return "发光时右键，引导 " + Notices.key(retrackChannelSeconds(role)) + " 秒循迹到目标附近，可以边走边引导";
    }
    private static String returnUsage(Role role) { return "右键后引导 " + Notices.key(returnChannelSeconds(role)) + " 秒回到庭院，可以边走边引导"; }
    private static List<ItemStack> copyInventory(ServerPlayer player) {
        var result = new ArrayList<ItemStack>();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) result.add(player.getInventory().getItem(i).copy());
        return result;
    }
    private static void requireThread(ServerPlayer player) {
        if (!player.level().getServer().isSameThread()) throw new IllegalStateException("Monster roles require server thread");
    }
    private static final class Role {
        final MonsterEquipment gear = new MonsterEquipment();
        MonsterForm form;
        String binding = "";
        ServerPlayer player, disconnectedSource;
        Mob model;
        final List<ItemStack> inventory, crafting = new ArrayList<>();
        List<ItemStack> disconnectedInventory;
        final ItemStack carried;
        final Map<Holder<Attribute>, Double> originalAttributes = new HashMap<>();
        final GameType gameMode;
        final int selectedSlot, food;
        final float health, saturation;
        float disconnectedHealth = Float.NaN;
        final RulesConfig rules;
        long nextBurstAt, lastBodyTick = Long.MIN_VALUE;
        int nextMeleeTick, nextBowTick, chargeTick = -1, burstRemaining, arrowsFired, nextAmbientTick, exposure, conversion = -1, disconnectedSlot;
        InteractionHand bowHand = InteractionHand.MAIN_HAND;
        boolean settled, volleyCued, volleyPose;
        Role(ServerPlayer player) {
            rules = MonsterRoundRuntime.rules(player).orElse(DEFAULT_RULES);
            inventory = copyInventory(player);
            for (var attribute : CONTROLLED) originalAttributes.put(attribute, player.getAttribute(attribute).getBaseValue());
            for (int i = 1; i <= 4; i++) crafting.add(player.inventoryMenu.slots.get(i).getItem().copy());
            carried = player.containerMenu.getCarried().copy(); gameMode = player.gameMode.getGameModeForPlayer();
            selectedSlot = player.getInventory().getSelectedSlot(); food = player.getFoodData().getFoodLevel();
            health = player.getHealth(); saturation = player.getFoodData().getSaturationLevel();
        }
        double value(String key) { return rules.combatValues().getOrDefault(key, DEFAULT_RULES.combatValues().get(key)); }
        long millis(String key) { return (long) value(key); }
    }
}
