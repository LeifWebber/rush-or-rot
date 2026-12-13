package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterGacha;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.VaultBlock;
import net.minecraft.world.level.block.entity.vault.VaultSharedData;
import net.minecraft.world.level.block.entity.vault.VaultState;
import net.minecraft.world.phys.Vec3;

/**
 * The lobby's native vaults, any number of each kind. Their own server ticking is disabled in the lobby; each camp
 * monster instead receives its own display cycle and opening animation as packets, while the
 * drawn equipment is committed to the wallet before anything is shown.
 */
public final class MonsterVaults {
    private static final Map<MinecraftServer, MonsterVaults> INSTANCES = new IdentityHashMap<>();
    private static final double RANGE = 4.5;
    private static final int CYCLE_TICKS = 20, UNLOCK_TICKS = 14, EJECT_TICKS = 20, PICKUP_TICKS = 20;

    private final CampAccess access;
    private final RandomSource random = RandomSource.create();
    /** Per player, the vaults currently showing that player's active state. */
    private final Map<UUID, Map<BlockPos, Boolean>> shown = new HashMap<>();
    private final Map<UUID, Opening> openings = new HashMap<>();
    /** The lobby plan {@link #shown} describes; another lobby's vaults start inactive for everyone. */
    private int planGeneration;

    private static final class Opening {
        final ServerPlayer player; final ShopOffer key; final BlockPos pos; final ItemStack item; final int started;
        int entityId = -1; boolean committed;
        Opening(ServerPlayer player, ShopOffer key, BlockPos pos, ItemStack item, int started) {
            this.player = player; this.key = key; this.pos = pos; this.item = item; this.started = started;
        }
    }

    private MonsterVaults(CampAccess access) { this.access = access; }

    static void configure(MinecraftServer server, CampAccess access) { INSTANCES.put(server, new MonsterVaults(access)); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    private static final Map<ShopOffer, LobbyFunction> FUNCTIONS = Map.of(
            ShopOffer.TRIAL_KEY, LobbyFunction.VAULT, ShopOffer.OMINOUS_KEY, LobbyFunction.OMINOUS_VAULT);

    /** A main-hand right click on the vault at {@code pos}, already validated by the lobby router. */
    public static void use(ServerPlayer player, ShopOffer key, BlockPos pos) {
        var vaults = INSTANCES.get(player.level().getServer());
        if (vaults != null) vaults.open(player, key, pos.immutable());
    }

    private void open(ServerPlayer player, ShopOffer key, BlockPos pos) {
        var server = player.level().getServer();
        var r = access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null || !access.eligible(player)) {
            dev.rushorrot.notice.Notices.hint(player, "宝库只对营地里待命的怪物开放"); fail(player, pos); return;
        }
        if (LobbyRuntime.revivalFirst(player, r, p)) { fail(player, pos); return; }
        if (!p.monsterRole().handed() || !p.wallet().roleChosen()) {
            dev.rushorrot.notice.Notices.hint(player, dev.rushorrot.monster.MonsterForm.labels(MonsterRole::handed, "和") + "才能开启宝库");
            fail(player, pos); return;
        }
        // The projection shows no key the locker keeps, so a monster holding none is told where they are.
        if (p.wallet().ordered(key) == 0 && p.wallet().stored(key) > 0) {
            dev.rushorrot.notice.Notices.hint(player, dev.rushorrot.notice.Replies.KEYS_STORED); fail(player, pos); return;
        }
        if (!CampKit.holdsKey(player, key)) {
            dev.rushorrot.notice.Notices.hint(player, "需要手持 " + dev.rushorrot.notice.Notices.key(key.title()) + " · 可向女巫购买"); fail(player, pos); return;
        }
        if (p.wallet().carriedGear() >= dev.rushorrot.core.round.MonsterWallet.MAX_CARRIED_GEAR) {
            dev.rushorrot.notice.Notices.hint(player, carriedFull(p.wallet())); fail(player, pos); return;
        }
        // The piece waits in the backpack: there must be room for it once opened, the slot of a last key included.
        if (CampKit.backpackRoom(player) == 0 && player.getMainHandItem().getCount() > 1) {
            dev.rushorrot.notice.Notices.hint(player, "背包满了，先把装备存进" + dev.rushorrot.notice.Notices.key("寄存柜")); fail(player, pos); return;
        }
        if (openings.containsKey(p.id()) || access.busy(p.id()) || access.session().mutationPending()) {
            return; // The vault is already animating for this player.
        }
        var draw = MonsterGacha.draw(player.level(), random, p.monsterRole(), key);
        var opening = new Opening(player, key, pos, draw.stack().copy(), server.getTickCount());
        openings.put(p.id(), opening);
        CampKit.hold(player, true);
        access.session().requestVaultOpen(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), key,
                draw.slot(), draw.roles(), MonsterGacha.encode(player.level().registryAccess(), draw.stack()), reply -> {
                    if (!reply.success()) {
                        openings.remove(p.id()); CampKit.hold(player, false);
                        dev.rushorrot.notice.Notices.hint(player, dev.rushorrot.notice.Replies.text(reply, "宝库没能打开，钥匙还在")); fail(player, pos); return;
                    }
                    opening.committed = true;
                    sound(player, pos, SoundEvents.VAULT_INSERT_ITEM);
                    state(player, pos, key, VaultState.UNLOCKING, opening.item);
                });
    }

    public static void tick(MinecraftServer server) {
        var vaults = INSTANCES.get(server);
        if (vaults != null && LobbyWorld.open(server).ready()) vaults.update(server);
    }

    private void update(MinecraftServer server) {
        int now = server.getTickCount();
        if (planGeneration != LobbyWorld.planGeneration(server)) { shown.clear(); planGeneration = LobbyWorld.planGeneration(server); }
        for (var opening : List.copyOf(openings.values())) animate(server, opening, now);
        var r = access.committed().orElse(null);
        var plan = LobbyWorld.open(server).plan();
        for (var player : server.getPlayerList().getPlayers()) {
            if (openings.containsKey(player.getUUID())) continue;
            var p = r == null ? null : r.participants().get(player.getUUID());
            boolean eligible = p != null && LobbyWorld.isLobby(player.level())
                    && access.eligible(player) && p.wallet().roleChosen() && p.monsterRole().handed();
            var states = shown.computeIfAbsent(player.getUUID(), ignored -> new HashMap<>());
            for (var key : List.of(ShopOffer.TRIAL_KEY, ShopOffer.OMINOUS_KEY)) for (var trigger : plan.triggers(FUNCTIONS.get(key))) {
                if (trigger.block() == null) continue;
                var pos = LobbyWorld.pos(trigger.block());
                boolean active = eligible && player.position().distanceToSqr(Vec3.atCenterOf(pos)) <= RANGE * RANGE;
                boolean was = Boolean.TRUE.equals(states.get(pos));
                if (active && (!was || (now + key.ordinal() * 7) % CYCLE_TICKS == 0)) {
                    // The cycle previews this monster's own pool, the same way native vaults preview their loot.
                    var preview = MonsterGacha.preview(random, p.monsterRole(), key);
                    if (!was) player.connection.send(new ClientboundLevelEventPacket(3015, pos, key == ShopOffer.OMINOUS_KEY ? 1 : 0, false));
                    state(player, pos, key, VaultState.ACTIVE, preview);
                } else if (!active && was) {
                    state(player, pos, key, VaultState.INACTIVE, ItemStack.EMPTY);
                }
                states.put(pos, active);
            }
        }
        shown.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
    }

    private void animate(MinecraftServer server, Opening opening, int now) {
        var player = opening.player;
        var pos = opening.pos;
        if (server.getPlayerList().getPlayer(player.getUUID()) != player || !LobbyWorld.isLobby(player.level())) {
            openings.remove(player.getUUID()); CampKit.hold(player, false); return;
        }
        if (!opening.committed) return;
        int age = now - opening.started;
        if (age == UNLOCK_TICKS) {
            sound(player, pos, SoundEvents.VAULT_OPEN_SHUTTER);
            state(player, pos, opening.key, VaultState.EJECTING, opening.item);
        } else if (age == UNLOCK_TICKS + EJECT_TICKS) {
            var item = new ItemEntity(player.level(), pos.getX() + .5, pos.getY() + 1.1, pos.getZ() + .5, opening.item.copy());
            item.setDeltaMovement(0, .2, 0);
            opening.entityId = item.getId();
            player.connection.send(new ClientboundAddEntityPacket(item.getId(), item.getUUID(), item.getX(), item.getY(), item.getZ(),
                    0, 0, item.getType(), 0, item.getDeltaMovement(), 0));
            player.connection.send(new ClientboundSetEntityDataPacket(item.getId(), Objects.requireNonNull(item.getEntityData().getNonDefaultValues())));
            player.connection.send(new ClientboundLevelEventPacket(3017, pos, 0, false));
            sound(player, pos, SoundEvents.VAULT_EJECT_ITEM);
        } else if (age >= UNLOCK_TICKS + EJECT_TICKS + PICKUP_TICKS) {
            if (opening.entityId >= 0) {
                player.connection.send(new ClientboundTakeItemEntityPacket(opening.entityId, player.getId(), opening.item.getCount()));
                player.connection.send(new ClientboundRemoveEntitiesPacket(opening.entityId));
            }
            sound(player, pos, SoundEvents.VAULT_CLOSE_SHUTTER);
            state(player, pos, opening.key, VaultState.ACTIVE, ItemStack.EMPTY);
            openings.remove(player.getUUID());
            CampKit.hold(player, false);
            CampKit.refresh(player);
            suggestLocker(player);
        }
    }

    /** The new piece shares its slot with another that would ride along too: the locker beside the vault can keep one. */
    private void suggestLocker(ServerPlayer player) {
        var r = access.committed().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null) return;
        var gear = p.wallet().gear();
        var drawn = gear.stream().max(Comparator.comparingInt(dev.rushorrot.core.round.MonsterWallet.GearPiece::serial)).orElse(null);
        if (drawn != null && gear.stream().anyMatch(piece -> piece != drawn && piece.slot() == drawn.slot() && !piece.stored()))
            dev.rushorrot.notice.Notices.hint(player, "同一部位已有装备 · 不带的可以存进旁边的" + dev.rushorrot.notice.Notices.key("寄存柜"));
    }

    /** Only this observer's client sees the state; the shared block stays inactive for everyone else. */
    private static void state(ServerPlayer player, BlockPos pos, ShopOffer key, VaultState state, ItemStack display) {
        var level = player.level();
        var block = level.getBlockState(pos);
        if (!block.hasProperty(VaultBlock.STATE) || !(level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.vault.VaultBlockEntity entity)) return;
        player.connection.send(new ClientboundBlockUpdatePacket(pos, block.setValue(VaultBlock.STATE, state)));
        var shared = new VaultSharedData(display, state == VaultState.INACTIVE ? Set.of() : Set.of(player.getUUID()), RANGE);
        player.connection.send(ClientboundBlockEntityDataPacket.create(entity, (ignored, registries) -> {
            var tag = new CompoundTag();
            tag.store(VaultSharedData.TAG_NAME, VaultSharedData.CODEC, registries.createSerializationContext(NbtOps.INSTANCE), shared);
            return tag;
        }));
    }

    private static void fail(ServerPlayer player, BlockPos pos) { sound(player, pos, SoundEvents.VAULT_INSERT_ITEM_FAIL); }

    private static void sound(ServerPlayer player, BlockPos pos, SoundEvent sound) {
        player.level().playSound(null, pos, sound, SoundSource.BLOCKS, 1, 1);
    }


    /** This camp monster's vault is opening: its draw is being committed or its reward is on the way to the body. */
    static boolean opening(ServerPlayer player) {
        var vaults = INSTANCES.get(player.level().getServer());
        return vaults != null && vaults.openings.containsKey(player.getUUID());
    }

    public static void disconnected(ServerPlayer player) {
        var vaults = INSTANCES.get(player.level().getServer());
        if (vaults == null) return;
        vaults.shown.remove(player.getUUID());
        var opening = vaults.openings.get(player.getUUID());
        if (opening != null && opening.player == player) vaults.openings.remove(player.getUUID());
        CampKit.hold(player, false);
    }

    /**
     * Why no more vaults open: the carry limit counts the gear a parked body set out with too, which the locker cannot
     * take, so that share is told apart and, when it alone fills the limit, the locker is not offered.
     */
    private static String carriedFull(dev.rushorrot.core.round.MonsterWallet wallet) {
        String full = "随身装备满 " + dev.rushorrot.notice.Notices.key(dev.rushorrot.core.round.MonsterWallet.MAX_CARRIED_GEAR) + " 件了";
        if (wallet.parkedGear() == 0) return full + "，先存一些进" + dev.rushorrot.notice.Notices.key("寄存柜");
        if (wallet.campCarriedGear() == 0) return full + "，都带在暂存的出击身体里";
        return full + "（暂存的出击身体里带着 " + dev.rushorrot.notice.Notices.key(wallet.parkedGear()) + " 件），先存一些进"
                + dev.rushorrot.notice.Notices.key("寄存柜");
    }
}
