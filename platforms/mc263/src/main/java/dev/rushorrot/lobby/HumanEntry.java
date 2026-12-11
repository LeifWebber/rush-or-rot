package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.*;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Presence;
import dev.rushorrot.core.lobby.plan.Seat;
import dev.rushorrot.core.record.RoundResultText;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.SeatAccess;
import dev.rushorrot.record.PlayerSkins;
import dev.rushorrot.world.*;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Native spatial input and confirmation. No UI close event owns an accepted conversion. Being at the assembly is
 * {@link LobbyWorld#presence}: standing in one of its zones or occupying one of its seats (issue #160), the same for
 * preparing, the mid-round dwell, the hints and the start's final check.
 */
public final class HumanEntry {
    private static final Map<MinecraftServer, HumanEntry> SERVICES = new IdentityHashMap<>();
    /** Vanilla playersNetherPortalDefaultDelay default (NetherPortalBlock.getPortalTransitionTime). */
    static final int MIDROUND_DWELL_TICKS = 80;
    private final MinecraftServer server;
    private final RoundSession session;
    private final PlayerProfiles profiles;
    private final Supplier<RoundWorldBundle> worlds;
    private final Map<UUID, Intent> intents = new HashMap<>();
    private final Set<UUID> joining = new HashSet<>();
    private UUID registeredRound;
    /** The lobby plan generation the triggers and status signs were set up for. */
    private int registeredGeneration;
    private String lastLabel;
    /** Keeps the assembly's seats for those who may prepare ({@link #seatRefusal}). */
    private final SeatAccess.Registration seatRule;
    private final net.minecraft.server.level.ServerBossEvent countdownBar = new net.minecraft.server.level.ServerBossEvent(
            UUID.randomUUID(), Component.literal("集结区"), net.minecraft.world.BossEvent.BossBarColor.GREEN, net.minecraft.world.BossEvent.BossBarOverlay.PROGRESS);
    private static final class Intent {
        final ServerPlayer player;
        boolean inside, pending, cancelled, restoring, joinSpent;
        int dwell;
        net.minecraft.server.level.ServerBossEvent joinBar;
        Intent(ServerPlayer player) { this.player = player; }
    }
    private HumanEntry(MinecraftServer server, RoundSession session, PlayerProfiles profiles, Supplier<RoundWorldBundle> worlds) {
        this.server = server; this.session = session; this.profiles = profiles; this.worlds = worlds;
        session.assemblyGuard(this::validAssembly);
        seatRule = SeatAccess.register(server, this::seatRefusal);
    }
    public static void configure(MinecraftServer server, RoundSession session, PlayerProfiles profiles, Supplier<RoundWorldBundle> worlds) {
        SERVICES.put(server, new HumanEntry(server, session, profiles, worlds));
    }
    public static void close(MinecraftServer server) {
        var s = SERVICES.remove(server); if (s != null) { s.seatRule.close(); dev.rushorrot.notice.StatusBars.hideEverywhere(server, s.countdownBar); s.intents.values().forEach(HumanEntry::stopJoin); }
    }
    /**
     * An administrator's shortcut into the assembly circle (docs/plan/管理员命令与面板.md 2.1): the player takes a free
     * assembly seat, else lands on the circle's restore-ready spot, and the ordinary flow takes over — preparing before
     * the start, the four-second dwell of a mid-round join after it. With every seat taken and no zone to land in, the
     * player goes to the central landing, told why. Nothing is committed here, so nothing needs auditing.
     *
     * @return why the player cannot be placed there, or empty once placed
     */
    public static java.util.Optional<String> pull(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer());
        var round = s == null ? null : s.session.snapshot().orElse(null);
        if (round == null) return java.util.Optional.of("比赛模式尚未启用。");
        if (!s.verified(player)) return java.util.Optional.of("这名玩家不在营地，或档案仍在核验中。");
        boolean open = s.prepareOpen(player, round);
        if (!open && !s.midroundOpen(player, round)) {
            return java.util.Optional.of("集结区现在不对这名玩家开放：" + s.closedReason(player, round));
        }
        if (s.toAssembly(player)) return java.util.Optional.empty();
        if (LobbyWorld.open(s.server).plan().seats(LobbyFunction.ASSEMBLY).isEmpty()) return java.util.Optional.of("集结区落点暂不安全。");
        return java.util.Optional.of("集结区的席位都有人，也没有可站的区域；已把这名玩家送到中央落点。");
    }
    /**
     * Back to the assembly ({@link SeatPlacement#toAssembly}). False when there was no room: a player of a lobby with
     * assembly seats is then on the central landing (when it is safe), told that the seats are full; one without seats
     * is not moved.
     */
    private boolean toAssembly(ServerPlayer player) {
        if (SeatPlacement.toAssembly(profiles, player) != SeatPlacement.Outcome.FULL) return true;
        var lobby = LobbyWorld.open(server);
        if (lobby.plan().seats(LobbyFunction.ASSEMBLY).isEmpty()) return false;
        if (lobby.safeLanding(Landing.CENTRAL)) profiles.placeInLobby(player, Landing.CENTRAL);
        dev.rushorrot.notice.Notices.refuse(player, SeatPlacement.fullness(lobby, LobbyFunction.ASSEMBLY).orElse("集结区的席位暂时坐不上"));
        return false;
    }
    public static void disconnected(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer()); if (s != null) { var intent = s.intents.remove(player.getUUID()); if (intent != null) stopJoin(intent); s.joining.remove(player.getUUID()); }
    }
    private boolean verified(ServerPlayer player) {
        var round = session.snapshot().orElse(null);
        return round != null && session.state() == RoundSession.State.OPEN
                && server.getPlayerList().getPlayer(player.getUUID()) == player && player.connection != null && player.connection.isAcceptingMessages()
                && profiles.isReady(player.getUUID(), round) && PlayerProfiles.verifiedLobbyBody(player);
    }
    private boolean worldReady() {
        var bundle = worlds.get();
        return bundle != null && bundle.ready() && LobbyWorld.open(server).ready()
                && RoundWorldBundle.safeStanding(bundle.level(net.minecraft.world.level.Level.OVERWORLD), bundle.spawn());
    }
    public static void pause(MinecraftServer server) {
        var s = SERVICES.get(server); if (s != null) { s.countdownBar.setVisible(false); dev.rushorrot.notice.StatusBars.hideEverywhere(server, s.countdownBar); s.intents.values().forEach(HumanEntry::stopJoin); }
    }
    private boolean validAssembly(UUID id) {
        var i = intents.get(id);
        return i != null && !i.cancelled && verified(i.player) && worldReady() && present(LobbyWorld.open(server), i.player, i.inside);
    }
    private static boolean present(LobbyWorld lobby, ServerPlayer player, boolean staying) {
        return lobby.presence(player, LobbyFunction.ASSEMBLY, staying).isPresent();
    }
    /**
     * The assembly's say on seats ({@link SeatAccess}): an assembly seat is for whoever may prepare or join from it, so
     * those who may not (a monster, a withdrawn or disqualified player) stay standing and are told why, in the words the
     * circle would use. When every assembly seat is taken, a click on a full one says so instead of nothing.
     */
    private Optional<String> seatRefusal(ServerPlayer player, SeatAccess.Seat seat) {
        var lobby = LobbyWorld.open(server);
        if (!lobby.ready() || !(player.level() instanceof net.minecraft.server.level.ServerLevel level) || !LobbyWorld.isLobby(level)) return Optional.empty();
        var taken = switch (seat) {
            case SeatAccess.Ride ride -> lobby.seat(ride.vehicle(), LobbyFunction.ASSEMBLY);
            case SeatAccess.Bed bed -> lobby.seat(bed.head(), LobbyFunction.ASSEMBLY);
        };
        if (taken.isEmpty()) return Optional.empty();
        var round = session.snapshot().orElse(null);
        var ineligible = round == null ? null : ineligibleReason(player, round);
        if (ineligible != null) return Optional.of(ineligible);
        if (lobby.occupants(LobbyFunction.ASSEMBLY, taken.get()) < taken.get().capacity()) return Optional.empty();
        return SeatPlacement.fullness(lobby, LobbyFunction.ASSEMBLY);
    }
    private boolean eligible(ServerPlayer p, RoundSnapshot round) {
        var participant = round.participants().get(p.getUUID());
        return participant == null || participant.role() == ParticipantRole.LOBBY;
    }
    /** Read-only registration also runs during recovery, before competitive tick short-circuits. */
    public static void readOnlyTick(MinecraftServer server) {
        var s=SERVICES.get(server); var lobby=LobbyWorld.open(server);
        if(s==null||!lobby.ready()||s.session.snapshot().isEmpty())return;
        var router=LobbyInteractions.get(server).orElse(null); if(router==null)return;
        registerTriggers(router, lobby, true);
    }
    /**
     * Every block trigger in the plan goes to the one function dispatch. Read-only ones (rules, history) are
     * registered on every tick, also during recovery; the rest once per round.
     */
    private static void registerTriggers(LobbyInteractions router, LobbyWorld lobby, boolean readOnly) {
        for (var trigger : lobby.plan().triggers()) {
            if (trigger.block() == null) continue; // Entity triggers are found by tag when clicked (LobbyInteractions.entity).
            var context = LobbyRuntime.context(trigger.function());
            if (context.readOnly() != readOnly) continue;
            var pos = LobbyWorld.pos(trigger.block());
            var expected = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(net.minecraft.resources.Identifier.parse(trigger.blockId()));
            router.registerBlock(pos, expected, context, player -> LobbyRuntime.activate(player, trigger.function(), pos));
        }
    }
    public static void tick(MinecraftServer server) { var s = SERVICES.get(server); if (s != null) s.tick(); }
    private void tick() {
        var round = session.snapshot().orElse(null); if (round == null) return;
        var lobby = LobbyWorld.open(server);
        if (!Objects.equals(registeredRound, round.roundId())) { intents.values().forEach(HumanEntry::stopJoin); intents.clear(); joining.clear(); registeredRound = null; }
        // A newly installed lobby has new trigger blocks and blank status signs; join intents stay with the round.
        if (registeredGeneration != lobby.planGeneration()) { registeredRound = null; lastLabel = null; }
        if (lobby.ready() && registeredRound == null) {
            var router = LobbyInteractions.get(server).orElseThrow();
            registerTriggers(router, lobby, false);
            registeredRound = round.roundId();
            registeredGeneration = lobby.planGeneration();
        }
        String label = round.sequence() + " / " + round.phase() + " / " + session.recoveringCountdown();
        if (lobby.ready() && !label.equals(lastLabel)) {
            lobby.statusLabel(session.recoveringCountdown() ? "等待重启前的玩家" : switch(round.phase()) {
                case WAITING, COUNTDOWN -> approach(lobby) + "准备"; case RUNNING, RESCUE -> "挑战中 · 可中途加入";
                case PREPARING -> "世界准备中";
                case SETTLING -> RoundResultText.stageLabel(round.result(), "挑战成功");
                case CELEBRATING -> RoundResultText.stageLabel(round.result(), "通关庆祝中");
                case ROTATING -> "正在准备新一轮";
                case RECOVERY_REQUIRED -> "比赛已暂停";
            }, round.rules().mode() == dev.rushorrot.core.config.GameMode.NORMAL ? "普通模式" : "极限挑战"); lastLabel = label;
        }
        var view = session.view().orElse(round);
        boolean counting = round.phase() == RoundPhase.COUNTDOWN;
        countdownBar.setVisible(counting);
        long readyCount = round.participants().values().stream().filter(p -> p.online() && p.ready() && p.role() == ParticipantRole.LOBBY).count();
        countdownBar.setName(dev.rushorrot.notice.Notices.bar(session.recoveringCountdown() ? RESTART_WAIT : "已准备 "
                + dev.rushorrot.notice.Notices.key(readyCount) + " 人 · " + dev.rushorrot.notice.Notices.key((view.remainingPhaseMillis()+999)/1000) + " 秒后出发"));
        countdownBar.setProgress(Math.max(0, Math.min(1, (float)view.remainingPhaseMillis()/round.rules().startCountdownMillis())));
        for (var player : server.getPlayerList().getPlayers()) {
            if (counting && verified(player)) dev.rushorrot.notice.StatusBars.show(player, dev.rushorrot.notice.StatusBars.Slot.COUNTDOWN, countdownBar);
            else dev.rushorrot.notice.StatusBars.hide(player, dev.rushorrot.notice.StatusBars.Slot.COUNTDOWN);
        }
        intents.entrySet().removeIf(e -> {
            boolean stale = server.getPlayerList().getPlayer(e.getKey()) != e.getValue().player;
            if (stale) stopJoin(e.getValue());
            return stale;
        });
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!verified(player)) { var held = intents.get(player.getUUID()); if (held != null) stopJoin(held); continue; }
            var intent = intents.computeIfAbsent(player.getUUID(), ignored -> new Intent(player));
            var participant = round.participants().get(player.getUUID());
            if (session.originalReady(round.roundId(), player.getUUID())) {
                if (intent.restoring && !present(lobby, player, true)) intent.cancelled = true;
                if (worldReady() && !intent.pending) {
                    if (!intent.restoring) {
                        intent.restoring = true;
                        // A free seat, else the circle, else the central landing (toAssembly moves a player it cannot seat
                        // there when the lobby has seats; without seats the move is this one).
                        boolean placed = toAssembly(player);
                        if (!placed && lobby.plan().seats(LobbyFunction.ASSEMBLY).isEmpty()) profiles.placeInLobby(player, Landing.CENTRAL);
                        intent.inside = placed; intent.cancelled = !placed;
                    }
                    intent.pending = true;
                    // Ready again only where it is: on an assembly seat or in the circle.
                    boolean safe = !intent.cancelled && present(lobby, player, true);
                    session.restoreReady(round.roundId(), player.getUUID(), player.getScoreboardName(), safe, reply -> {
                        intent.pending = false;
                    });
                }
                hint(player, RESTART_WAIT);
                continue;
            }
            boolean open = prepareOpen(player, round);
            var presence = lobby.presence(player, LobbyFunction.ASSEMBLY, intent.inside);
            boolean inside = presence.isPresent();
            if (!open) {
                // Never relocate: a closed circle only explains itself. Whoever still stands inside (or sits on its
                // seat) when it opens again prepares automatically through the cancelled-intention path.
                intent.inside = inside; intent.cancelled = true;
                if (midroundOpen(player, round)) midround(player, intent, presence);
                else {
                    stopJoin(intent);
                    if (inside) hint(player, closedReason(player, round));
                }
            } else {
                stopJoin(intent);
                boolean ready = participant != null && participant.ready();
                if (intent.inside && !inside) { intent.cancelled = true; if (ready || intent.pending) cancelled(player); }
                intent.inside = inside;
                // Once an in-flight intention is cancelled, re-entry cannot resurrect it. First
                // durably clear the old ready bit, then accept a new intention on a later tick.
                boolean wanted = inside && !intent.cancelled;
                if (!intent.pending && intent.cancelled && !ready) { intent.cancelled = false; wanted = inside; }
                if (!intent.pending && (wanted != ready)) {
                    intent.pending = true;
                    boolean preparing = wanted;
                    session.requestAssembly(round.roundId(), player.getUUID(), player.getScoreboardName(),
                            PlayerSkins.of(player), wanted,
                            reply -> {
                                intent.pending = false;
                                if (!reply.success()) {
                                    if (preparing) dev.rushorrot.notice.Replies.refuse(player, reply, "现在不能准备");
                                } else if (preparing && validAssembly(player.getUUID())) {
                                    player.level().playSound(null, player.getX(), player.getY(), player.getZ(), net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP,
                                            net.minecraft.sounds.SoundSource.PLAYERS, .5f, 1.2f);
                                    player.level().sendParticles(net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER, player.getX(), player.getY()+.5, player.getZ(), 5, .3, .3, .3, 0);
                                }
                            });
                }
                // Being ready speaks through the entry sound and particles and the countdown bar; the sign says
                // that leaving cancels. Only the brief registration gets words, and a seat, whose way out is not
                // walking: how to get up, which cancels, in the same line.
                var seat = seat(presence);
                if (seat != null) hint(player, (intent.pending || !ready ? "正在准备……" : "已准备") + " · " + SeatPlacement.leave(seat) + "会取消准备");
                else if (inside && (intent.pending || !ready)) hint(player, "正在准备……");
                else if (inside) clearHint(player);
                else guide(player, round, "assembly", approach(lobby) + "准备开局");
            }
        }
    }
    /** Shared with the altar and the observation refusals: a request of the same player is still in flight. */
    public static final String STEP_PENDING = "上一步还没完成，稍等片刻";
    static final String RESTART_WAIT = "正在等待重启前已准备的玩家回来";
    /** How near the circle a passer-by must come to be taught it; coming this near is also having found it ({@link CampErrands}). */
    static final double GUIDE_RANGE_SQR = 144;
    private static final long GUIDE_MILLIS = 4000;
    private void hint(ServerPlayer player, String message) {
        long now = System.nanoTime() / 1_000_000;
        LobbyInteractions.get(server).ifPresent(router -> router.hints(player).offer("assembly", LobbyHints.Priority.READY, message, now + 150));
    }
    private void clearHint(ServerPlayer player) { LobbyInteractions.get(server).ifPresent(router -> router.hints(player).clear("assembly")); }
    /** An operation tip near the circle, taught once per player and round; the circle's sign repeats it afterwards. */
    private void guide(ServerPlayer player, RoundSnapshot round, String tip, String message) {
        var router = LobbyInteractions.get(server).orElse(null); if (router == null) return;
        var circle = circle(LobbyWorld.open(server), player.position()).orElse(null);
        if (circle == null || player.position().distanceToSqr(circle) > GUIDE_RANGE_SQR) return;
        if (dev.rushorrot.notice.Notices.firstInRound(player, round.roundId(), tip))
            router.hints(player).offer("assembly", LobbyHints.Priority.FACILITY, message, System.nanoTime() / 1_000_000 + GUIDE_MILLIS);
    }
    /**
     * Where the assembly is, for someone at {@code from}: its restore landing, near the middle of its zones; a circle of
     * seats alone is its seat nearest {@code from}. Taught near here, and pointed to from afar (docs/plan/营地去处引导.md 3).
     */
    static Optional<net.minecraft.world.phys.Vec3> circle(LobbyWorld lobby, net.minecraft.world.phys.Vec3 from) {
        return lobby.landing(Landing.RESTORE_READY).map(LobbyWorld::position).or(() -> lobby.plan().seats(LobbyFunction.ASSEMBLY).stream()
                .map(s -> LobbyWorld.position(s.anchor())).min(Comparator.comparingDouble(p -> p.distanceToSqr(from))));
    }
    /**
     * What the assembly offers {@code player} now, as its own tick judges it: preparing before the start to someone who
     * has not prepared yet, a mid-round join, else nothing (docs/plan/营地去处引导.md 1).
     */
    static CampErrand.Assembly offer(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer());
        var round = s == null ? null : s.session.snapshot().orElse(null);
        if (round == null || !s.verified(player)) return CampErrand.Assembly.CLOSED;
        var participant = round.participants().get(player.getUUID());
        boolean open = s.prepareOpen(player, round);
        if (open) return participant != null && participant.ready() ? CampErrand.Assembly.CLOSED : CampErrand.Assembly.PREPARE;
        return s.midroundOpen(player, round) ? CampErrand.Assembly.JOIN : CampErrand.Assembly.CLOSED;
    }
    /** Why standing in the circle does nothing right now; only shown to someone inside it. */
    private String closedReason(ServerPlayer player, RoundSnapshot round) {
        var ineligible = ineligibleReason(player, round);
        return ineligible != null ? ineligible : phaseReason(player, round);
    }
    /**
     * Why the player may not use the circle at all this round, whatever the phase; null when nothing about the player
     * stands in the way. Such a player may not take an assembly seat either ({@link #seatRefusal}).
     */
    private static String ineligibleReason(ServerPlayer player, RoundSnapshot round) {
        var participant = round.participants().get(player.getUUID());
        // A dead human has not necessarily picked a role yet: never call them a monster here.
        if (participant != null && participant.role().isMonster()) return "阵亡后不能从这里加入 · 去庭院或祭坛";
        if (participant != null && participant.role() == ParticipantRole.WITHDRAWN) return "你已退出本轮，下一轮再来";
        if (participant != null && participant.role() == ParticipantRole.DISQUALIFIED) return "你已被取消本轮资格，下一轮再来";
        return null;
    }
    /** Why the circle is closed right now for a player nothing else keeps out: only explained, its seats stay open. */
    private String phaseReason(ServerPlayer player, RoundSnapshot round) {
        if (session.state() != RoundSession.State.OPEN || round.phase() == RoundPhase.RECOVERY_REQUIRED) return "比赛已暂停，集结区关闭";
        if (session.recoveringCountdown()) return RESTART_WAIT;
        return switch (round.phase()) {
            case PREPARING, WAITING, COUNTDOWN -> "挑战世界还在准备中";
            case SETTLING, CELEBRATING -> "本轮即将结束，新一轮开始后开放";
            case ROTATING -> "正在准备新一轮，稍后开放";
            // Running with a temporary lock (checkpoint save, pending terminal result) or an in-flight identity change.
            default -> eligible(player, round) ? "服务器正忙，稍后再试" : STEP_PENDING;
        };
    }
    /** Whether {@code player} may prepare in the circle now: before the start, with the worlds ready and nobody awaited back. */
    private boolean prepareOpen(ServerPlayer player, RoundSnapshot round) {
        return worldReady() && !session.recoveringCountdown()
                && (round.phase() == RoundPhase.WAITING || round.phase() == RoundPhase.COUNTDOWN) && eligible(player, round);
    }
    private boolean midroundOpen(ServerPlayer player, RoundSnapshot round) {
        return (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE)
                && worldReady() && !session.competitionLocked() && eligible(player, round);
    }
    /** Mid-round admission: test seam for eligibility, independent of where the player stands. */
    public static boolean midroundAvailable(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer()); if (s == null) return false;
        var round = s.session.snapshot().orElse(null);
        return round != null && s.verified(player) && s.midroundOpen(player, round);
    }
    /** Like a Nether portal: stand (or sit) the vanilla default delay inside, leave to cancel. Submitted requests are final. */
    private void midround(ServerPlayer player, Intent intent, Optional<Presence> presence) {
        var seat = seat(presence);
        var leave = seat == null ? "走出集结区" : SeatPlacement.leave(seat);
        if (presence.isEmpty()) {
            stopJoin(intent); intent.joinSpent = false;
            var round = session.snapshot().orElse(null);
            if (round != null) guide(player, round, "midround", approach(LobbyWorld.open(server)) + " "
                    + dev.rushorrot.notice.Notices.key(MIDROUND_DWELL_TICKS / 20) + " 秒中途加入");
            return;
        }
        if (intent.joinSpent) {
            hint(player, joining.contains(player.getUUID()) ? "正在加入……" : seat == null ? "走出集结区再进来，重新开始加入" : leave + "再回来，重新开始加入");
            return;
        }
        if (intent.joinBar == null) {
            intent.joinBar = new net.minecraft.server.level.ServerBossEvent(UUID.randomUUID(), Component.empty(),
                    net.minecraft.world.BossEvent.BossBarColor.PURPLE, net.minecraft.world.BossEvent.BossBarOverlay.PROGRESS);
            dev.rushorrot.notice.StatusBars.show(player, dev.rushorrot.notice.StatusBars.Slot.PERSONAL, intent.joinBar);
            if (player.connection != null) player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                    net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvents.PORTAL_TRIGGER), net.minecraft.sounds.SoundSource.AMBIENT,
                    player.getX(), player.getY(), player.getZ(), .25f, .8f + player.getRandom().nextFloat() * .4f, 0));
        }
        intent.dwell++;
        var rules = session.snapshot().map(RoundSnapshot::rules).orElse(null);
        intent.joinBar.setName(dev.rushorrot.notice.Notices.bar("中途加入 · 世界已运转 " + dev.rushorrot.notice.Notices.key(worldDays())
                + (rules != null && dev.rushorrot.core.hunt.LateShelter.enabled(rules)
                ? " · 落地后 " + dev.rushorrot.notice.Notices.key(dev.rushorrot.core.hunt.LateShelter.duration(rules)) + "不被追猎" : "")));
        intent.joinBar.setProgress(Math.max(0, 1 - (float)intent.dwell / MIDROUND_DWELL_TICKS));
        if (intent.dwell % 4 == 0) player.level().sendParticles(net.minecraft.core.particles.ParticleTypes.PORTAL,
                player.getX(), player.getY() + .8, player.getZ(), 6, .4, .6, .4, .3);
        if (intent.dwell < MIDROUND_DWELL_TICKS) {
            hint(player, (seat == null ? "继续站着" : SeatPlacement.stay(seat)) + " · " + leave + "取消");
            return;
        }
        // Late lives land far from spawn; hold the portal open until a prepared landing is claimed.
        if (!dev.rushorrot.world.FarLandings.reserve(server, player.getUUID())) {
            intent.joinBar.setName(dev.rushorrot.notice.Notices.bar("正在寻找落点……"));
            hint(player, "正在寻找落点 · " + leave + "取消"); return;
        }
        stopJoin(intent); intent.joinSpent = true;
        if (!joining.add(player.getUUID())) return;
        session.requestJoin(player.getUUID(), player.getScoreboardName(), PlayerSkins.of(player), reply -> {
            joining.remove(player.getUUID());
            if (reply.success()) {
                dev.rushorrot.notice.Notices.broadcast(server, dev.rushorrot.notice.Notices.name(player.getScoreboardName()) + " 作为人类中途加入了挑战");
            } else if (server.getPlayerList().getPlayer(player.getUUID()) == player) {
                dev.rushorrot.notice.Notices.refuse(player, reply.refusal() == dev.rushorrot.core.round.Refusal.FROZEN
                        ? "本轮即将结束，暂时不能加入" : dev.rushorrot.notice.Replies.text(reply, "现在不能加入"));
            }
        });
    }
    /** Test seam: the player is currently counting down a mid-round admission. */
    public static boolean guiding(ServerPlayer player) {
        var s = SERVICES.get(player.level().getServer()); if (s == null) return false;
        var intent = s.intents.get(player.getUUID());
        return intent != null && intent.player == player && intent.dwell > 0;
    }
    /** The assembly seat a presence occupies, or null when it stands in a zone or is absent. */
    private static Seat seat(Optional<Presence> presence) {
        return presence.orElse(null) instanceof Presence.OnSeat on ? on.seat() : null;
    }
    /** What a player does to be at the assembly, by what it has: 走进集结区, 坐上集结区的席位, 走进集结区或躺上席位… */
    private static String approach(LobbyWorld lobby) {
        var plan = lobby.plan();
        var seats = plan.seats(LobbyFunction.ASSEMBLY);
        boolean rides = seats.stream().anyMatch(s -> s.kind() == Seat.Kind.RIDE), beds = seats.stream().anyMatch(s -> s.kind() == Seat.Kind.BED);
        var take = rides && beds ? "坐上或躺上" : rides ? "坐上" : beds ? "躺上" : null;
        if (take == null) return "走进集结区";
        return plan.zones(LobbyFunction.ASSEMBLY).isEmpty() ? take + "集结区的席位" : "走进集结区或" + take + "席位";
    }
    private static void stopJoin(Intent intent) {
        intent.dwell = 0;
        if (intent.joinBar != null) { dev.rushorrot.notice.StatusBars.hideEverywhere(intent.player.level().getServer(), intent.joinBar); intent.joinBar = null; }
    }
    /** In-game time of this round's overworld default clock, as F3 counts days (skipped nights included). */
    private String worldDays() {
        var level = worlds.get().level(net.minecraft.world.level.Level.OVERWORLD);
        long ticks = level.dimensionTypeRegistration().value().defaultClock()
                .map(clock -> level.clockManager().getInstance(clock).totalTicks()).orElse(level.getGameTime());
        return ticks / 24000 + " 天 " + ticks % 24000 / 1000 + " 小时";
    }
    /** Leaving the circle cancels readiness; a falling click tells it without chat. */
    private static void cancelled(ServerPlayer player) {
        if (player.connection == null) return;
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, net.minecraft.sounds.SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(), .4f, .6f, 0));
    }
}
