package dev.rushorrot.lobby;

import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.Trophies;
import dev.rushorrot.core.round.Trophy;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.Replies;
import dev.rushorrot.revival.TrophyHead;
import dev.rushorrot.round.RoundSession;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Monster coins and victims' heads are the camp items that may be thrown: a gift leaves the durable record before its
 * native floor stack appears, and enters it again before that stack is taken away. What a floor stack is worth stays
 * here, never in the item. Revival totems stay with their owner ({@code revival.TotemKeeping}); the floor totems a
 * human's death leaves are {@code revival.TotemDrops}.
 */
public final class CampTransfers {
    /** What one throw moves. */
    private sealed interface Payload {}
    /** @param bagged thrown as bags, and lying on the ground as bags while the amount still fills them */
    private record Coins(int count, boolean bagged) implements Payload {}
    private record Head(Trophy trophy) implements Payload {}

    private static final class Loose {
        final UUID round, owner;
        final Payload payload;
        final ItemEntity entity;
        boolean claimed;
        Loose(UUID round, UUID owner, Payload payload, ItemEntity entity) {
            this.round = round; this.owner = owner; this.payload = payload; this.entity = entity;
        }
    }
    /** A head whose drop committed but that could not be set down anywhere: it goes back to its owner's record. */
    private record Stranded(UUID round, UUID owner, int life, Trophy trophy) {}

    private static final Logger LOGGER = LoggerFactory.getLogger("ror-trophy");
    private static final String TOKEN = "ror_camp_transfer";
    private static final String NOT_NOW = "现在不能丢出，物品已放回背包";
    private static final int PICKUP_DELAY = 40;
    private static final Map<MinecraftServer, CampTransfers> INSTANCES = new IdentityHashMap<>();
    private final CampAccess access;
    private final Map<UUID, List<Payload>> pendingDrops = new HashMap<>();
    private final Map<UUID, Loose> loose = new HashMap<>();
    private final List<Stranded> stranded = new ArrayList<>();
    /** Stranded heads whose pickup is requested and not answered yet: asked for once at a time. */
    private final java.util.Set<Stranded> returning = new java.util.HashSet<>();
    private UUID round;

    private CampTransfers(CampAccess access) { this.access = access; }
    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, new CampTransfers(access)); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    public static boolean is(ItemStack stack) { return CampKit.coinValue(stack) > 0 || CampKit.isTrophy(stack); }

    /** Coins thrown whose debit is not committed yet. */
    static int pending(ServerPlayer player) {
        return pendingDrops(player).stream().mapToInt(payload -> payload instanceof Coins coins ? coins.count() : 0).sum();
    }

    /** Heads thrown whose removal is not committed yet. */
    static Set<UUID> pendingTrophies(ServerPlayer player) {
        var ids = new HashSet<UUID>();
        for (var payload : pendingDrops(player)) if (payload instanceof Head head) ids.add(head.trophy().id());
        return ids;
    }

    /** Coins or a head have left this body's projection and are not on the ground yet. */
    static boolean settingDown(ServerPlayer player) { return !pendingDrops(player).isEmpty(); }

    private static List<Payload> pendingDrops(ServerPlayer player) {
        var transfers = INSTANCES.get(player.level().getServer());
        return transfers == null ? List.of() : transfers.pendingDrops.getOrDefault(player.getUUID(), List.of());
    }

    /**
     * Native Q / Ctrl+Q over a coin, coin bag or head slot escapes the isolated camp inventory lock; the only other way
     * through is arranging one's own inventory ({@link CampKit#arranges}), which never throws.
     */
    public static boolean throwsFromInventory(ServerPlayer player, ServerboundContainerClickPacket packet) {
        var menu = player.inventoryMenu;
        return player.containerMenu == menu && packet.containerInput() == ContainerInput.THROW
                && packet.slotNum() >= 0 && packet.slotNum() < menu.slots.size()
                && is(menu.getSlot(packet.slotNum()).getItem());
    }

    /** Vanilla has removed this stack. On refusal its authoritative projection must repair prediction. */
    public static void thrown(ServerPlayer player, ItemStack stack) {
        var transfers = INSTANCES.get(player.level().getServer());
        if (transfers != null) transfers.drop(player, stack);
        else player.inventoryMenu.sendAllDataToRemote();
    }

    private void refresh(ServerPlayer player) {
        CampKit.refresh(player);
        // A rejected action may leave the server stack unchanged; diff-only broadcasts cannot undo prediction.
        player.inventoryMenu.sendAllDataToRemote();
    }

    private void refuse(ServerPlayer player, String markup) {
        refresh(player);
        Notices.refuse(player, markup);
    }

    private void drop(ServerPlayer player, ItemStack stack) {
        var r = access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null || !access.eligible(player) || access.busy(p.id()) || access.session().mutationPending()) {
            refuse(player, NOT_NOW); return;
        }
        if (CampKit.isTrophy(stack)) dropHead(player, r, p, stack);
        else dropCoins(player, r, p, CampKit.coinValue(stack), CampKit.isCoinBag(stack));
    }

    private void dropCoins(ServerPlayer player, RoundSnapshot r, Participant p, int count, boolean bagged) {
        int n = Math.min(count, p.wallet().coins() - pending(player));
        if (n <= 0) { refresh(player); return; }
        var coins = new Coins(n, bagged);
        submit(player, r, p, coins, done -> access.session().requestMonsterCoinDrop(r.roundId(), p.id(), p.lifeSequence(),
                p.monsterDeploymentSequence(), n, done));
    }

    /** The stack only names a head; the head itself is the one in the committed record, or there is none. */
    private void dropHead(ServerPlayer player, RoundSnapshot r, Participant p, ItemStack stack) {
        var id = CampKit.trophyId(stack).orElse(null);
        var trophy = p.trophies().held().stream().filter(held -> held.id().equals(id)).findFirst().orElse(null);
        if (trophy == null || pendingTrophies(player).contains(id)) { refuse(player, NOT_NOW); return; }
        if (loose.values().stream().filter(entry -> entry.payload instanceof Head).count() >= Trophies.MAX_IN_ROUND) {
            refuse(player, "地上的头颅太多了，先捡走一些再丢"); return;
        }
        submit(player, r, p, new Head(trophy), done -> access.session().requestTrophyDrop(r.roundId(), p.id(), p.lifeSequence(),
                p.monsterDeploymentSequence(), id, done));
    }

    /** The payload leaves the projection at once, the record next, and lies on the ground last. */
    private void submit(ServerPlayer player, RoundSnapshot r, Participant p, Payload payload, Consumer<Consumer<RoundSession.Reply>> request) {
        var level = player.level();
        var hand = new Vec3(player.getX(), player.getEyeY() - .3, player.getZ());
        pendingDrops.computeIfAbsent(p.id(), id -> new ArrayList<>()).add(payload);
        request.accept(reply -> {
            pendingDrops.computeIfPresent(p.id(), (id, pending) -> { pending.remove(payload); return pending.isEmpty() ? null : pending; });
            refresh(player);
            if (!reply.success()) { Replies.refuse(player, reply, NOT_NOW); return; }
            var token = UUID.randomUUID();
            var entity = switch (payload) {
                case Coins coins -> {
                    var item = player.createItemStackToDrop(thrownCoins(token, coins, player.getScoreboardName()), false, true);
                    if (item != null) player.level().addFreshEntity(item);
                    yield item;
                }
                case Head head -> setDown(player, level, hand, thrownHead(token, head.trophy(), level.registryAccess()));
            };
            if (entity != null) loose.put(token, new Loose(r.roundId(), p.id(), payload, entity));
            else if (payload instanceof Head head) strand(new Stranded(r.roundId(), p.id(), p.lifeSequence(), head.trophy()));
        });
        refresh(player);
    }

    /**
     * The head, thrown by a body still standing where it threw it from, otherwise (it left, or was sent elsewhere while
     * the drop committed) falling from there. Null where nothing can lie there any more.
     */
    private static ItemEntity setDown(ServerPlayer player, ServerLevel level, Vec3 hand, ItemStack stack) {
        var server = level.getServer();
        boolean there = server.getLevel(level.dimension()) == level && level.isPositionEntityTicking(BlockPos.containing(hand));
        if (!there) return null;
        if (server.getPlayerList().getPlayer(player.getUUID()) == player && player.level() == level && player.isAlive()) {
            var entity = player.createItemStackToDrop(stack.copy(), false, true);
            if (entity != null && level.addFreshEntity(entity)) return entity;
        }
        var entity = new ItemEntity(level, hand.x, hand.y, hand.z, stack);
        entity.setPickUpDelay(PICKUP_DELAY);
        return level.addFreshEntity(entity) ? entity : null;
    }

    private void strand(Stranded head) {
        LOGGER.warn("The head {} thrown by {} cannot lie in the camp; it goes back to its owner", head.trophy().id(), head.owner());
        stranded.add(head);
        returnStranded();
    }

    /**
     * Asks for each stranded head to enter its owner's record again, as a pickup. A request still unanswered, an owner away from the
     * camp or offline, or a full round only postpones it. Nothing can be done for an owner whose life, place in the
     * round or round itself is over, nor after a server stop: such a head is lost, like one lying on the ground.
     */
    private void returnStranded() {
        for (var head : List.copyOf(stranded)) {
            var r = access.committed().orElse(null);
            var p = r == null ? null : r.participants().get(head.owner());
            if (!open(r) || !r.roundId().equals(head.round()) || p == null || p.lifeSequence() != head.life()
                    || p.role() != ParticipantRole.MONSTER_LOBBY && p.role() != ParticipantRole.MONSTER_DEPLOYED) {
                LOGGER.warn("The head {} of {} is lost: its owner cannot hold it any more", head.trophy().id(), head.owner());
                stranded.remove(head);
                continue;
            }
            if (p.role() != ParticipantRole.MONSTER_LOBBY || !p.online() || access.busy(p.id()) || !returning.add(head)) continue;
            access.session().requestTrophyPickup(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), head.trophy(),
                    reply -> { returning.remove(head); if (reply.success()) stranded.remove(head); });
        }
    }

    private static boolean open(RoundSnapshot r) {
        return r != null && (r.phase() == RoundPhase.RUNNING || r.phase() == RoundPhase.RESCUE);
    }

    /** A bag thrown whose balance no longer filled it lies there as the loose coins it was still worth. */
    private static ItemStack thrownCoins(UUID token, Coins coins, String owner) {
        int count = coins.count();
        var stack = coins.bagged() && count % MonsterCoins.COINS_PER_BAG == 0
                ? CampKit.coinBag(count / MonsterCoins.COINS_PER_BAG) : CampKit.coin(count);
        ItemText.lore(stack, "来自 " + Notices.key(owner) + " 的 " + Notices.key(count) + " 枚怪物币",
                "营地里的怪物捡起即可获得", "落地 5 分钟无人拾取即作废");
        var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        data.putString(TOKEN, token.toString());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        return stack;
    }

    private static ItemStack thrownHead(UUID token, Trophy trophy, HolderLookup.Provider registries) {
        var data = CampKit.trophyData(token);
        data.putString(TOKEN, token.toString());
        return TrophyHead.floor(trophy, registries, data);
    }

    private static Optional<UUID> token(ItemStack stack) {
        var value = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getStringOr(TOKEN, "");
        try { return value.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(value)); }
        catch (IllegalArgumentException invalid) { return Optional.empty(); }
    }

    public static void touch(ServerPlayer player, ItemEntity item) {
        var transfers = INSTANCES.get(player.level().getServer());
        if (transfers == null) { item.discard(); return; }
        transfers.pickup(player, item);
    }

    private void pickup(ServerPlayer player, ItemEntity item) {
        var r = access.committed().orElse(null);
        var token = token(item.getItem()).orElse(null);
        var entry = token == null ? null : loose.get(token);
        if (r == null || entry == null || entry.entity != item || !entry.round.equals(r.roundId())) {
            item.discard(); return;
        }
        var p = r.participants().get(player.getUUID());
        if (entry.claimed || item.isRemoved() || item.hasPickUpDelay() || p == null || !access.eligible(player)
                || access.busy(p.id()) || access.session().mutationPending()) return;
        entry.claimed = true;
        Consumer<RoundSession.Reply> done = reply -> {
            if (!reply.success()) { entry.claimed = false; return; }
            loose.remove(token);
            if (!item.isRemoved()) { player.take(item, item.getItem().getCount()); item.discard(); }
            refresh(player);
            // The picker sees the native pickup; only the thrower, possibly far away, is told.
            var owner = player.level().getServer().getPlayerList().getPlayer(entry.owner);
            if (owner != null && owner != player) Notices.hint(owner, Notices.key(player.getScoreboardName()) + " 捡走了你丢出的 "
                    + switch (entry.payload) {
                        case Coins coins -> Notices.key(coins.count()) + " 枚怪物币";
                        case Head head -> Notices.key(head.trophy().victimName()) + " 的头颅";
                    });
        };
        int life = p.lifeSequence(), sortie = p.monsterDeploymentSequence();
        switch (entry.payload) {
            case Coins coins -> access.session().requestMonsterCoinPickup(r.roundId(), p.id(), life, sortie, coins.count(), done);
            case Head head -> access.session().requestTrophyPickup(r.roundId(), p.id(), life, sortie, head.trophy(), done);
        }
    }

    public static void tick(MinecraftServer server) {
        var transfers = INSTANCES.get(server);
        if (transfers != null) transfers.sweep(server);
    }

    private void sweep(MinecraftServer server) {
        var r = access.committed().orElse(null);
        UUID current = r == null ? null : r.roundId();
        if (!Objects.equals(current, round)) { round = current; loose.clear(); }
        if (server.getTickCount() % 20 != 0) return;
        loose.values().removeIf(entry -> entry.entity.isRemoved() && !entry.claimed);
        if (!open(r)) loose.values().removeIf(entry -> !entry.claimed);
        returnStranded();
        // Floor revival totems are TotemDrops' business; only coins and heads are swept here.
        for (var level : server.getAllLevels()) {
            for (var item : level.getEntities(EntityTypeTest.forClass(ItemEntity.class), item -> is(item.getItem()))) {
                var entry = token(item.getItem()).map(loose::get).orElse(null);
                if (entry == null || entry.entity != item) item.discard();
            }
        }
    }
}
