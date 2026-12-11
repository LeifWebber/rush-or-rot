package dev.rushorrot.lobby;

import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Presence;
import dev.rushorrot.core.lobby.plan.Seat;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.SeatAccess;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.BossEvent;

/**
 * The camp's revival altar. A camp monster holding a revival totem climbs onto the gold pad and stands
 * there for the vanilla Nether-portal delay, like the assembly circle's mid-round join; the revival is
 * then submitted exactly as the old confirmation menu did, and a submitted request is final. Anyone else
 * on the pad only reads why in the action bar. Rites sound like a beacon; the arrival is a native totem pop.
 * <p>An altar may also be seats (issue #161), a bed of rebirth say: occupying one is being at the altar
 * ({@link LobbyWorld#presence}), getting up leaves it. Whoever cannot revive at all this round may not take one
 * ({@link #seatRefusal}).
 */
public final class RevivalAltar {
    public static final int DWELL_TICKS = HumanEntry.MIDROUND_DWELL_TICKS;
    private static final int STAGES = 4;
    /** Ticks a revived body may stand in the formal world unloaded before its totem pop is dropped. */
    private static final int ARRIVAL_TICKS = 600;
    private static final class Arrival {
        final UUID round; final int life; int waited;
        Arrival(UUID round, int life) { this.round = round; this.life = life; }
    }
    private static final Map<MinecraftServer, RevivalAltar> SERVICES = new IdentityHashMap<>();
    private static final class Rite {
        final ServerPlayer player;
        int dwell, stage;
        boolean spent;
        ServerBossEvent bar;
        Rite(ServerPlayer player) { this.player = player; }
    }
    private final MinecraftServer server;
    private final Map<UUID, Rite> rites = new HashMap<>();
    /**
     * Revived lives not yet blessed. Kept while the player is away so a reconnect still lands with its blessing; lost
     * on a restart, which is rare enough to accept (docs/plan/复生庇护与初入荒野.md 1.2), unless the body was not built
     * yet ({@link #expectArrival}).
     */
    private final Map<UUID, Arrival> arrivals = new HashMap<>();
    /** Revived lives (round, player, life) blessed in this server run; a restart forgets them, see {@link #deliver}. */
    private final Set<List<Object>> blessed = new HashSet<>();
    /** Game tick each player's current blessing runs out on, so an administrator lifts exactly the altar's instances. */
    private final Map<UUID, Long> blessingEnds = new HashMap<>();
    /** Lives whose landing supplies are being committed right now. */
    private final Set<List<Object>> delivering = new HashSet<>();
    /** Lives whose bonus chest was set down in this server run, committed or not. */
    private final Set<List<Object>> chested = new HashSet<>();

    /** Keeps the altar's seats for those who may revive ({@link #seatRefusal}). */
    private final SeatAccess.Registration seatRule;

    private RevivalAltar(MinecraftServer server) {
        this.server = server;
        seatRule = SeatAccess.register(server, this::seatRefusal);
    }

    /**
     * The altar's say on seats ({@link SeatAccess}): an altar seat is for whoever may revive from it this round, so
     * anyone else stays standing and is told why, in the words a pad would use ({@link LobbyRuntime#altarSeatRefusal}).
     * When every altar seat is taken, a click on a full one says so instead of nothing.
     */
    private Optional<String> seatRefusal(ServerPlayer player, SeatAccess.Seat seat) {
        var lobby = LobbyWorld.open(server);
        if (!lobby.ready() || !(player.level() instanceof net.minecraft.server.level.ServerLevel level) || !LobbyWorld.isLobby(level)) return Optional.empty();
        var taken = switch (seat) {
            case SeatAccess.Ride ride -> lobby.seat(ride.vehicle(), LobbyFunction.ALTAR_PAD);
            case SeatAccess.Bed bed -> lobby.seat(bed.head(), LobbyFunction.ALTAR_PAD);
        };
        if (taken.isEmpty()) return Optional.empty();
        var refusal = LobbyRuntime.altarSeatRefusal(player);
        if (refusal != null) return Optional.of(refusal);
        if (lobby.occupants(LobbyFunction.ALTAR_PAD, taken.get()) < taken.get().capacity()) return Optional.empty();
        return SeatPlacement.fullness(lobby, LobbyFunction.ALTAR_PAD);
    }

    /** Runs every tick, recovery included, so the beam also goes dark while the altar cannot answer. */
    public static void tick(MinecraftServer server, RoundSnapshot round, RoundSession session) {
        SERVICES.computeIfAbsent(server, RevivalAltar::new).run(round, session);
    }
    public static void close(MinecraftServer server) {
        var s = SERVICES.remove(server); if (s != null) { s.seatRule.close(); s.rites.values().forEach(RevivalAltar::stop); }
    }
    public static void disconnected(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer());
        if (s != null) { var rite = s.rites.remove(player.getUUID()); if (rite != null) stop(rite); }
    }
    /** Test seam: the player is counting down a rite that has not been submitted yet. */
    public static boolean channeling(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer()); if (s == null) return false;
        var rite = s.rites.get(player.getUUID());
        return rite != null && rite.player == player && !rite.spent && rite.dwell > 0;
    }

    /** Test seam: the player's rite was submitted and its revival has not answered yet ("正在复生……"). */
    public static boolean submitting(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer()); if (s == null) return false;
        var rite = s.rites.get(player.getUUID());
        return rite != null && rite.player == player && rite.spent && LobbyRuntime.reviveCommitting(player);
    }

    /** A revived life that has not been blessed yet; monsters cannot choose it before then. */
    public static boolean arriving(MinecraftServer server, UUID player) {
        var s = SERVICES.get(server);
        return s != null && s.arrivals.containsKey(player);
    }

    /** A committed revival: the altar flares in camp now, the totem pops once the body has loaded. */
    static void revived(MinecraftServer server, UUID player, UUID round, int life) {
        var s = SERVICES.get(server); if (s == null) return;
        s.arrivals.put(player, new Arrival(round, life));
        var lobby = LobbyWorld.open(server); if (!lobby.ready()) return;
        // The pad or seat the player was at; the first one if the body has already left it.
        var online = server.getPlayerList().getPlayer(player);
        var altar = (online == null ? Optional.<dev.rushorrot.core.lobby.plan.Presence>empty() : lobby.presence(online, LobbyFunction.ALTAR_PAD, false))
                .map(dev.rushorrot.core.lobby.plan.Presence::anchor)
                .or(() -> lobby.plan().anchors(LobbyFunction.ALTAR_PAD).stream().findFirst()).orElse(null);
        if (altar == null) return;
        // On the pad itself (a scattered pad's centre may be over a gap), or on the seat.
        var at = LobbyWorld.position(altar).add(0, .5, 0);
        var level = lobby.holdingLevel();
        level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, at.x, at.y, at.z, 60, .8, .8, .8, .5);
        level.playSound(null, at.x, at.y, at.z, SoundEvents.TOTEM_USE, SoundSource.BLOCKS, 1f, 1f);
    }

    /**
     * The body of a committed revival is being built: it lands with the totem pop and the blessing. Normally
     * {@link #revived} is already waiting for it; this restores that after a restart forgot it while the player was away
     * before the body was built (#72). A life that already landed is never blessed twice.
     */
    public static void expectArrival(MinecraftServer server, UUID player, UUID round, int life) {
        var s = SERVICES.get(server); if (s == null || s.blessed.contains(List.of(round, player, life))) return;
        var waiting = s.arrivals.get(player);
        if (waiting == null || !waiting.round.equals(round) || waiting.life != life) s.arrivals.put(player, new Arrival(round, life));
    }

    private void run(RoundSnapshot round, RoundSession session) {
        var lobby = LobbyWorld.open(server);
        lobby.altarLit(round.rules().mode() == GameMode.HARDCORE && session.state() == RoundSession.State.OPEN
                && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE));
        rites.entrySet().removeIf(e -> {
            boolean stale = server.getPlayerList().getPlayer(e.getKey()) != e.getValue().player;
            if (stale) stop(e.getValue());
            return stale;
        });
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            var rite = rites.get(player.getUUID());
            // At the altar: on one of its pads, or in one of its seats (issue #161), until getting off or up.
            var presence = PlayerProfiles.verifiedLobbyBody(player) ? lobby.presence(player, LobbyFunction.ALTAR_PAD, false) : Optional.<Presence>empty();
            if (presence.isEmpty()) {
                if (rite != null) { if (!rite.spent && rite.dwell > 0) fizzle(player); stop(rite); rites.remove(player.getUUID()); }
                continue;
            }
            var seat = presence.get() instanceof Presence.OnSeat on ? on.seat() : null;
            if (rite == null) rites.put(player.getUUID(), rite = new Rite(player));
            if (rite.spent) {
                if (LobbyRuntime.reviveCommitting(player)) hint(player, LobbyHints.Priority.PROGRESS, "正在复生……");
                else {
                    stop(rite);
                    hint(player, LobbyHints.Priority.READY, (seat == null ? "走下祭坛再站上来" : SeatPlacement.leave(seat) + "再" + SeatPlacement.getOn(seat) + "来")
                            + "，重新开始复生");
                }
                continue;
            }
            String refusal = LobbyRuntime.altarRefusal(player);
            if (refusal != null) {
                if (rite.dwell > 0) fizzle(player);
                stop(rite); hint(player, LobbyHints.Priority.READY, refusal); continue;
            }
            advance(rite, round, round.participants().get(player.getUUID()), seat);
        }
        arrivals.entrySet().removeIf(e -> {
            var arrival = e.getValue();
            var life = round.participants().get(e.getKey());
            if (!round.roundId().equals(arrival.round) || life == null || life.lifeSequence() != arrival.life
                    || life.role() != dev.rushorrot.core.round.ParticipantRole.HUMAN_ACTIVE) return true;
            var player = server.getPlayerList().getPlayer(e.getKey());
            if (player == null) return false; // Away: the wait resumes on reconnect.
            boolean landed = !LobbyWorld.isLobby(player.level()) && !PlayerProfiles.isLocked(player);
            // hasClientLoaded() does not restart on a dimension change; this does (see ClientLevelLoad).
            // Only time spent in the formal world counts: a slow transfer out of camp never skips the arrival.
            if (!landed) return false;
            if (dev.rushorrot.player.ClientLevelLoad.loaded(player)) { arrive(player, round, life); return true; }
            if (++arrival.waited < ARRIVAL_TICKS) return false;
            bless(player, round, life); // Too late for the animation to be seen; the blessing still belongs to this life.
            return true;
        });
        deliver(round, session);
    }

    /**
     * Landing supplies (bonus chest, longer blessing) of every landed revived life still owed them. Normally that is
     * the life just blessed; after a restart lost the arrival, it is whoever reconnects owing them, blessed afresh
     * only when a longer blessing was paid for. The chest is set down before the delivery is committed and remembered
     * here, so a refused commit is retried without a second chest, and a disconnect, death or stop during the commit
     * never loses a paid one.
     *
     * TODO: [Refactor] The world save and the round store are separate writes and cannot be made atomic. A crash after
     * the chest is set down but before the delivery is durable sets down a second one after the restart; that is
     * preferred to losing a chest the player paid for. A later round-owned "pending world edits" journal could make
     * this exactly-once.
     */
    private void deliver(RoundSnapshot round, RoundSession session) {
        if (session.state() != RoundSession.State.OPEN) return;
        for (var life : round.participants().values()) {
            if (life.role() != dev.rushorrot.core.round.ParticipantRole.HUMAN_ACTIVE || !life.witch().landingPending(life.lifeSequence())
                    || arrivals.containsKey(life.id())) continue;
            var player = server.getPlayerList().getPlayer(life.id());
            if (player == null || LobbyWorld.isLobby(player.level()) || PlayerProfiles.isLocked(player)
                    || !dev.rushorrot.player.ClientLevelLoad.loaded(player)) continue;
            var key = List.<Object>of(round.roundId(), life.id(), life.lifeSequence());
            if (!blessed.contains(key) && dev.rushorrot.revival.RevivalSupplies.count(life, dev.rushorrot.core.round.ShopOffer.LONGER_BLESSING) > 0)
                bless(player, round, life);
            if (!delivering.add(key)) continue;
            if (dev.rushorrot.revival.RevivalSupplies.count(life, dev.rushorrot.core.round.ShopOffer.BONUS_CHEST) > 0 && chested.add(key)) {
                // Next, not now: a warning about items spilled at the landing (which vanish) goes first.
                dev.rushorrot.notice.Notices.hintNext(player, dev.rushorrot.revival.RevivalSupplies.bonusChest(player)
                        ? "在女巫那买的奖励箱在你附近，别忘了领取哦~" : "奖励箱放不下，东西直接进了背包");
            }
            // A refusal (another commit in flight) retries next tick; the chest is already down.
            session.requestRevivalSupplyLanded(round.roundId(), life.id(), life.lifeSequence(), reply -> delivering.remove(key));
        }
    }

    /** "图腾之力庇护", with its length once a longer one was bought. */
    private static String blessingText(int bought) {
        return "图腾之力庇护" + (bought > 0 ? " " + MonsterShop.clock(Math.min(dev.rushorrot.core.round.WitchRecord.MAX_BLESSING_MILLIS,
                dev.rushorrot.core.round.WitchRecord.BLESSING_MILLIS + dev.rushorrot.core.round.WitchRecord.BLESSING_STEP_MILLIS * bought)) : "");
    }

    /** {@code seat}: the altar seat the player occupies, or null on a pad; it says how to cancel. */
    private void advance(Rite rite, RoundSnapshot round, dev.rushorrot.core.round.Participant monster, Seat seat) {
        var player = rite.player;
        var cancel = (seat == null ? "走下祭坛" : SeatPlacement.leave(seat)) + "取消";
        if (rite.dwell == 0) {
            // Until the revival commits, the supplies are still the monster's paid orders.
            var wallet = monster == null ? dev.rushorrot.core.round.MonsterWallet.EMPTY : monster.wallet();
            boolean supplied = wallet.revivalSupplied();
            String text = "复生仪式 · " + (supplied ? "带着女巫的补给" : "空手降落在远方荒野") + " · "
                    + blessingText(wallet.ordered(dev.rushorrot.core.round.ShopOffer.LONGER_BLESSING));
            rite.bar = new ServerBossEvent(UUID.randomUUID(), Component.literal(text),
                    BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
            dev.rushorrot.notice.StatusBars.show(player, dev.rushorrot.notice.StatusBars.Slot.PERSONAL, rite.bar);
            play(player, SoundEvents.BEACON_POWER_SELECT, .8f, 1f);
            if (dev.rushorrot.core.round.MonsterCoins.enabled(round.rules()) && !supplied && wallet.affordsRevivalSupply(round.rules()))
                witchCalls(player, wallet.coins(), seat);
        }
        rite.dwell++;
        rite.bar.setProgress(Math.max(0, 1 - (float) rite.dwell / DWELL_TICKS));
        // Three rising bells on the whole seconds; the fourth second ends in the submission itself.
        int stage = rite.dwell * STAGES / DWELL_TICKS;
        if (stage > rite.stage && stage < STAGES) play(player, SoundEvents.NOTE_BLOCK_BELL.value(), 1f, .7f + .25f * stage);
        rite.stage = stage;
        if (rite.dwell % 2 == 0) player.level().sendParticles(ParticleTypes.TOTEM_OF_UNDYING,
                player.getX(), player.getY() + .2, player.getZ(), 1 + rite.stage * 2, .35, .1, .35, .25);
        if (rite.dwell < DWELL_TICKS) { hint(player, LobbyHints.Priority.PROGRESS, "复生仪式进行中 · " + cancel); return; }
        // A revived life lands far from spawn; the rite holds until a prepared landing is claimed.
        if (!dev.rushorrot.world.FarLandings.reserve(server, player.getUUID())) {
            rite.bar.setName(Component.literal("正在寻找落点……"));
            hint(player, LobbyHints.Priority.PROGRESS, "正在寻找落点 · " + cancel); return;
        }
        rite.spent = true;
        rite.bar.setName(Component.literal("正在复生……"));
        LobbyRuntime.beginRevival(player);
    }

    /**
     * Every time a monster with coins to spare and no revival supply bought starts the rite, the witch calls it back
     * (docs/plan/复生补给与女巫说明.md 2.6). The rite runs on regardless: stepping off is how the player answers her.
     * Only this player hears her, from where she stands, so the sound points the way. {@code seat}: the altar seat the
     * player occupies, or null on a pad.
     */
    private static void witchCalls(ServerPlayer player, int coins, Seat seat) {
        var away = seat == null ? "走下祭坛" : seat instanceof Seat.Bed ? "下床" : "起身";
        // A notice outranks the rite's own line and replaces an older one, such as the coins just earned.
        dev.rushorrot.notice.Notices.hint(player,
                "女巫：剩下的 " + dev.rushorrot.notice.Notices.key(coins) + " 枚怪物币，复生后可就清空啦～ " + away + "来我这买点补给？");
        MonsterShop.nearestMerchant(player).ifPresent(witch -> {
            // A positioned sound carries max(volume, 1) × 16 blocks; at half that range she is still clearly heard.
            float volume = (float) Math.max(1, Math.sqrt(player.position().distanceToSqr(witch)) / 8);
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                    net.minecraft.core.Holder.direct(SoundEvents.WITCH_AMBIENT), SoundSource.NEUTRAL,
                    witch.x, witch.y + 1.6, witch.z, volume, 1f, player.getRandom().nextLong()));
        });
    }

    /** The revived body has loaded into the formal world: the client plays its own totem animation. */
    private void arrive(ServerPlayer player, RoundSnapshot round, dev.rushorrot.core.round.Participant life) {
        player.level().broadcastEntityEvent(player, (byte) 35);
        bless(player, round, life);
        var server = player.level().getServer();
        dev.rushorrot.notice.Notices.title(player, "重获新生", (dev.rushorrot.revival.RevivalSupplies.any(life) ? "带着女巫的补给" : "空装") + " · "
                + blessingText(dev.rushorrot.revival.RevivalSupplies.count(life, dev.rushorrot.core.round.ShopOffer.LONGER_BLESSING)));
        dev.rushorrot.notice.Notices.broadcast(server, dev.rushorrot.notice.Notices.name(player.getScoreboardName())
                + " 在祭坛重获新生，以人类身份重返挑战");
    }

    /**
     * The altar's stronger totem. Unlike vanilla's pop it never clears effects first: a fresh body has none, and a
     * late blessing must not wash off a tipped arrow that already landed. No resistance: that would also win human
     * fights during the window, which this is not for. 90 seconds, longer by what was bought from the witch
     * (docs/plan/复生补给与女巫说明.md 1, 2.2).
     */
    private void bless(ServerPlayer player, RoundSnapshot round, dev.rushorrot.core.round.Participant life) {
        blessed.add(List.of(round.roundId(), life.id(), life.lifeSequence()));
        int ticks = (int) (life.witch().blessingMillis(life.lifeSequence()) / 50);
        blessingEnds.put(player.getUUID(), player.level().getGameTime() + ticks);
        player.addEffect(new MobEffectInstance(MobEffects.REGENERATION, ticks, 1));
        player.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, ticks, 3));
        player.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, ticks, 0));
    }

    /** Whether the player still carries the altar's own blessing instances (not a golden apple's or a potion's). */
    public static boolean blessed(ServerPlayer player) {
        return !altarEffects(player).isEmpty();
    }

    /**
     * An administrator ends the blessing early (docs/plan/管理员命令与面板.md 2.1). Only the instances the altar applied
     * are lifted, recognised by level and by remaining time against the recorded end: a golden apple eaten since
     * (same levels, a fresh duration) or a potion drunk on its own stays.
     */
    public static boolean liftBlessing(ServerPlayer player) {
        var effects = altarEffects(player);
        effects.forEach(player::removeEffect);
        var s = SERVICES.get(player.level().getServer());
        if (s != null) s.blessingEnds.remove(player.getUUID());
        return !effects.isEmpty();
    }

    /** Ticks of slack between the recorded end and an effect's own countdown (they tick in different places). */
    private static final int BLESSING_SLACK_TICKS = 5;

    private static List<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>> altarEffects(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer());
        Long end = s == null ? null : s.blessingEnds.get(player.getUUID());
        if (end == null) return List.of();
        long left = end - player.level().getGameTime();
        if (left <= 0) return List.of();
        var found = new java.util.ArrayList<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>>();
        for (var entry : List.of(Map.entry(MobEffects.REGENERATION, 1), Map.entry(MobEffects.ABSORPTION, 3),
                Map.entry(MobEffects.FIRE_RESISTANCE, 0))) {
            var instance = player.getEffect(entry.getKey());
            if (instance != null && instance.getAmplifier() == entry.getValue()
                    && Math.abs(instance.getDuration() - left) <= BLESSING_SLACK_TICKS) found.add(entry.getKey());
        }
        return found;
    }

    private static void fizzle(ServerPlayer player) {
        play(player, SoundEvents.BEACON_DEACTIVATE, .7f, 1.4f);
        player.level().sendParticles(ParticleTypes.SMOKE, player.getX(), player.getY() + .9, player.getZ(), 8, .3, .5, .3, .02);
    }

    private static void stop(Rite rite) {
        rite.dwell = 0; rite.stage = 0;
        if (rite.bar != null) { dev.rushorrot.notice.StatusBars.hideEverywhere(rite.player.level().getServer(), rite.bar); rite.bar = null; }
    }

    private static void play(ServerPlayer player, SoundEvent sound, float volume, float pitch) {
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), sound, SoundSource.BLOCKS, volume, pitch);
    }

    private void hint(ServerPlayer player, LobbyHints.Priority priority, String text) {
        LobbyInteractions.get(server).ifPresent(router -> router.hints(player).offer("altar", priority, text, System.nanoTime() / 1_000_000 + 150));
    }
}
