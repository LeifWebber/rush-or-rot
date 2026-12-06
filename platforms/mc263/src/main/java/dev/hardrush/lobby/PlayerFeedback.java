package dev.hardrush.lobby;

import dev.hardrush.core.lobby.*;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.LobbyPlan;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.record.RoundResultText;
import dev.hardrush.core.round.*;
import dev.hardrush.notice.Notices;
import dev.hardrush.notice.StatusBars;
import dev.hardrush.round.RoundSession;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.world.LobbyWorld;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Render after all intent producers, including early-return recovery/celebration ticks.
 * Item names are already shown by the vanilla selected-item HUD; do not repeat them in the action bar
 * ({@link HeldItemHints} adds only the usage line above the name).
 */
public final class PlayerFeedback {
    private static final java.util.Map<MinecraftServer, net.minecraft.server.level.ServerBossEvent> BARS = new java.util.IdentityHashMap<>();
    /** Profile checks normally finish within a tick or two; only a freeze that lasts is worth a hint. */
    private static final long FROZEN_HINT_DELAY_MILLIS = 2000;
    /** A facility tip is taught on the first approach of a round and stays this long; afterwards its sign speaks. */
    private static final long FACILITY_TIP_MILLIS = 4000;
    /** Height of the altar beam a totem holder sees, in blocks above the gold pad. */
    private static final int BEAM_HEIGHT = 14;
    private static final java.util.Map<ServerPlayer, Long> FROZEN_SINCE = new java.util.WeakHashMap<>();
    private PlayerFeedback() {}
    public static void close(MinecraftServer server) {
        PLACES.remove(server);
        var bar = BARS.remove(server);
        if (bar != null) StatusBars.hideEverywhere(server, bar);
    }

    /**
     * The stage bar tells the state; its fill is the remaining time. Only stages where players act on the exact
     * seconds (rescue) print them; the TAB list carries precise numbers for the rest.
     */
    private static void stage(MinecraftServer server, RoundSnapshot round) {
        var stageBar = BARS.computeIfAbsent(server, ignored -> new net.minecraft.server.level.ServerBossEvent(java.util.UUID.randomUUID(),
                net.minecraft.network.chat.Component.literal("HardRush"),
                net.minecraft.world.BossEvent.BossBarColor.YELLOW, net.minecraft.world.BossEvent.BossBarOverlay.PROGRESS));
        boolean rescue = round.phase() == RoundPhase.RESCUE;
        boolean displaying = round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING;
        boolean completed = displaying && round.result().kind() == RoundResult.Kind.COMPLETED;
        boolean celebrating = round.phase() == RoundPhase.CELEBRATING && completed;
        boolean recovery = round.phase() == RoundPhase.RECOVERY_REQUIRED || dev.hardrush.round.RoundRuntime.sessionState(server)
                .filter(state -> state != RoundSession.State.OPEN).isPresent();
        boolean paused = round.adminPaused();
        boolean visible = recovery || paused || rescue || displaying;
        String text;
        if (recovery) text = "比赛已暂停 · 等待管理员处理";
        else if (paused) text = "比赛已暂停 · 管理员暂停了比赛，计时已冻结";
        else if (rescue) text = (round.awaitingReconnect() ? "人类全部离线 · 等待重连或救场"
                : rescueText(round))
                + " · " + Notices.key((round.remainingPhaseMillis() + 999) / 1000) + " 秒";
        else if (displaying && round.result().kind() == RoundResult.Kind.FAILED) text = "挑战失败，等待下一局";
        else text = displaying ? RoundResultText.stageLabel(round.result(), celebrating ? "通关庆祝" : "挑战成功") : "";
        stageBar.setName(Notices.bar(text));
        long total = rescue ? round.awaitingReconnect() ? RoundEngine.reconnectMillis(round.rules()) : RoundEngine.rescueMillis(round.rules()) : completed
                ? RoundEngine.successCelebrationMillis(round.rules()) : round.rules().failureDisplayMillis();
        stageBar.setProgress(recovery || paused ? 0 : Math.max(0, Math.min(1, (float) round.remainingPhaseMillis() / Math.max(1, total))));
        stageBar.setVisible(visible);
        for (var player : server.getPlayerList().getPlayers()) {
            if (!visible) { StatusBars.hide(player, StatusBars.Slot.PAUSE); StatusBars.hide(player, StatusBars.Slot.STAGE); continue; }
            boolean pauseSlot = recovery || paused;
            var slot = pauseSlot ? StatusBars.Slot.PAUSE : StatusBars.Slot.STAGE;
            StatusBars.hide(player, pauseSlot ? StatusBars.Slot.STAGE : StatusBars.Slot.PAUSE);
            StatusBars.show(player, slot, stageBar);
        }
    }

    /**
     * What a rescue asks of its players, by what keeps it open (RoundEngine.lastHumanGone): a held totem first, then the
     * witch's stock, then a totem on the ground only a monster already out there can fetch.
     */
    private static String rescueText(RoundSnapshot round) {
        var players = round.participants().values();
        if (players.stream().anyMatch(p -> p.role().isMonster() && p.revivalEntitled())) return "救场 · 祭坛复生或集结区加入";
        if (dev.hardrush.core.round.TotemTrade.rescueInStock(round.rules(), round.witchTotemStock(), players)) {
            return "救场 · 找女巫换图腾到祭坛复生，或集结区加入";
        }
        return dev.hardrush.core.round.LooseTotem.rescueInReach(round.looseTotems(), players)
                ? "救场 · 出击中的怪物捡起地上的复生图腾复生，或集结区加入" : "救场 · 祭坛复生或集结区加入";
    }

    public static void tick(MinecraftServer server, RoundSnapshot r, RoundSession session) {
        var router = LobbyInteractions.get(server).orElse(null); if (router == null) return;
        if (server.getTickCount() % 5 == 0) stage(server, r);
        long now = System.nanoTime() / 1_000_000;
        boolean frozen = session.competitionLocked();
        var lobby = LobbyWorld.open(server);
        for (var player : server.getPlayerList().getPlayers()) {
            var hints = router.hints(player); var p = r.participants().get(player.getUUID());
            for (var source : java.util.List.of("profile", "celebration")) hints.clear(source);
            if (!LobbyWorld.isLobby(player.level())) { hints.clear("assembly"); hints.clear("facility"); }
            if (p == null || p.role() != ParticipantRole.MONSTER_LOBBY) { hints.clear("hunt"); hints.clear("hunt-target"); hints.clear("hunt-guide"); }
            if (!dev.hardrush.lobby.LobbyRuntime.channeling(player)) hints.clear("return");
            if (frozen) dev.hardrush.lobby.LobbyRuntime.interruptChannel(player, "比赛状态变化");
            // A suspended match says so on the stage bar; each facility explains its own refusal when used.
            boolean suspended = session.state() != RoundSession.State.OPEN || r.phase() == RoundPhase.RECOVERY_REQUIRED;
            if (!suspended && PlayerProfiles.simulationFrozen(player) && !dev.hardrush.celebration.CelebrationRuntime.arena(player)) {
                if (now - FROZEN_SINCE.computeIfAbsent(player, ignored -> now) >= FROZEN_HINT_DELAY_MILLIS)
                    hints.offer("profile", LobbyHints.Priority.RECOVERY, "正在整理行囊，稍等片刻……", now + 300);
            } else FROZEN_SINCE.remove(player);
            boolean holdsTotem = p != null && p.role() == ParticipantRole.MONSTER_LOBBY && p.revivalEntitled()
                    && dev.hardrush.core.round.MonsterCoins.enabled(r.rules());
            if (holdsTotem && !suspended && lobby.ready() && LobbyWorld.isLobby(player.level()) && server.getTickCount() % 10 == 0) altarBeam(player, lobby);
            dev.hardrush.world.FarLandings.arrived(player).ifPresent(text -> hints.offer("landing", LobbyHints.Priority.TARGET, text, now + 6000));
            // Absent humans are waited for as a rescue, which speaks through its stage bar; see RoundEngine.live.
            // Only the winner is told how to end the celebration; everyone else sees what is happening for themselves.
            if (dev.hardrush.celebration.CelebrationRuntime.winner(player))
                hints.offer("celebration", LobbyHints.Priority.FACILITY, "跳进末地传送门即可结束庆祝", now + 300);
            if (lobby.ready() && LobbyWorld.isLobby(player.level()) && PlayerProfiles.verifiedLobbyBody(player)) {
                nearestFacility(player, lobby).ifPresent(facility -> {
                    var function = facility.function();
                    boolean altarReady = function == LobbyFunction.ALTAR_PAD && holdsTotem;
                    String tip = function.id() + (altarReady ? ":totem" : "");
                    if (Notices.firstInRound(player, r.roundId(), "facility:" + tip))
                        hints.offer("facility", LobbyHints.Priority.FACILITY, facilityTip(function, altarReady, facility.seat()), now + FACILITY_TIP_MILLIS);
                });
            }
            HeldItemHints.update(player, hints, now);
            // New lines go out at once; ongoing ones are refreshed every 5 ticks, within the client's 3-second display.
            hints.render(now, server.getTickCount() % 5 == 0).ifPresent(text -> player.connection.send(new ClientboundSetActionBarTextPacket(Notices.format(text))));
        }
    }

    /** How near a facility a player must come to be taught it. */
    private static final double FACILITY_TIP_RANGE_SQR = 16;
    /** A facility near a player: its function, and the seat of it that is nearest (issue #161), or null for any other place. */
    private record Facility(LobbyFunction function, Point at, dev.hardrush.core.lobby.plan.Seat seat) {}
    /**
     * The nearest facility with a tip within range: trigger anchors, model points, podiums, archive stands, the credit
     * stands somebody stands on (an empty one shows nothing to explain) and altar pads and seats.
     */
    private static java.util.Optional<Facility> nearestFacility(ServerPlayer player, LobbyWorld lobby) {
        var cached = PLACES.get(player.level().getServer());
        if (cached == null || cached.generation() != lobby.planGeneration()) {
            cached = new Places(lobby.planGeneration(), places(lobby));
            PLACES.put(player.level().getServer(), cached);
        }
        Facility nearest = null; double best = FACILITY_TIP_RANGE_SQR;
        for (var place : cached.places()) {
            double distance = player.position().distanceToSqr(LobbyWorld.position(place.at()));
            if (distance <= best) { nearest = place; best = distance; }
        }
        return java.util.Optional.ofNullable(nearest);
    }

    /** Every place of a lobby with a facility tip, for {@link #nearestFacility}; fixed while its plan generation lasts. */
    private record Places(int generation, java.util.List<Facility> places) {}
    private static final java.util.Map<MinecraftServer, Places> PLACES = new java.util.IdentityHashMap<>();

    /** The places of {@code lobby} that have a tip; a new installation bumps the generation, its credits included. */
    private static java.util.List<Facility> places(LobbyWorld lobby) {
        var plan = lobby.plan();
        var credits = lobby.installation().map(i -> i.pack().credits()).orElse(dev.hardrush.core.lobby.plan.PackCredits.EMPTY);
        var places = new java.util.ArrayList<Facility>();
        plan.triggers().forEach(t -> places.add(new Facility(t.function(), t.anchor(), null)));
        plan.models().forEach(m -> places.add(new Facility(m.function(), m.point(), null)));
        plan.points(LobbyFunction.PODIUM).forEach(p -> places.add(new Facility(LobbyFunction.PODIUM, p, null)));
        plan.points(LobbyFunction.ARCHIVE_SLOT).forEach(p -> places.add(new Facility(LobbyFunction.ARCHIVE_SLOT, p, null)));
        for (var stand : dev.hardrush.core.lobby.plan.CreditStands.FUNCTIONS)
            dev.hardrush.core.lobby.plan.CreditStands.filled(stand, plan.points(stand), credits).forEach(p -> places.add(new Facility(stand, p, null)));
        plan.zones(LobbyFunction.ALTAR_PAD).forEach(z -> places.add(new Facility(LobbyFunction.ALTAR_PAD, z.anchor(), null)));
        plan.seats(LobbyFunction.ALTAR_PAD).forEach(s -> places.add(new Facility(LobbyFunction.ALTAR_PAD, s.anchor(), s)));
        return places.stream().filter(place -> facilityTip(place.function(), false, place.seat()) != null).toList();
    }

    /**
     * What a facility does, taught once per round; signs carry the short form afterwards. Null: no tip. {@code seat}: the
     * altar seat taught (a bed or something to sit on), or null for a pad.
     */
    static String facilityTip(LobbyFunction function, boolean altarReady, dev.hardrush.core.lobby.plan.Seat seat) {
        return switch (function) {
            case RULES -> "右键阅读规则";
            case HISTORY -> "右键查看历届战绩、领取战报";
            case ALTAR_PAD -> {
                var take = seat == null ? "站上祭坛" : seat instanceof dev.hardrush.core.lobby.plan.Seat.Bed ? "躺上这张床" : "坐上去";
                var seconds = Notices.key(RevivalAltar.DWELL_TICKS / 20);
                yield altarReady ? take + " " + seconds + " 秒，重返人间 · 消耗 " + Notices.key(1) + " 个复生图腾"
                        : "阵亡后有复生图腾，就能" + take + " " + seconds + " 秒复生";
            }
            case ROLE_ZOMBIE, ROLE_SKELETON, ROLE_CREEPER -> "右键展位选择角色，再右键目标模型追猎";
            case PAGE_PREV, PAGE_NEXT -> "右键翻页 · 只对你自己生效";
            case MERCHANT -> "选好角色后右键女巫，用怪物币买出击增强";
            case VAULT -> "手持 " + Notices.key("试炼钥匙") + " 右键，开出一件一次性装备";
            case OMINOUS_VAULT -> "手持 " + Notices.key("不祥试炼钥匙") + " 右键，开出一件一次性装备";
            // Taught the same way whether the champion or the egg stands there.
            case PODIUM -> Notices.key("颁奖台") + " · 现任冠军的位置，右键冠军查看他夺冠那一轮的成绩";
            case ARCHIVE_SLOT -> Notices.key("档案区") + " · 默认是最快通关榜，右键模型查看他的生涯";
            case AUTHOR_SLOT -> Notices.key("作者展位") + " · 本地图的作者，右键模型看大厅介绍";
            case COAUTHOR_SLOT -> Notices.key("共同作者展位") + " · 本地图的共同作者，右键模型看大厅介绍";
            case ARCHIVE_PREV, ARCHIVE_NEXT -> "右键翻到上一轮或下一轮 · 档案区大家一起看";
            case ARCHIVE_INDEX -> "右键打开历届轮次，选一轮让档案区换成那一轮";
            default -> null;
        };
    }

    /**
     * Where the altar beam rises for someone at {@code from}: the nearest pad or seat of the altar, by its anchor. A pad's
     * anchor stands on the pad itself, even when its centre is over a gap; a seat's is its entity's feet or above its
     * bed's head half (issue #161). Public as a test seam.
     */
    public static java.util.Optional<Point> altarBeamBase(LobbyPlan plan, net.minecraft.world.phys.Vec3 from) {
        return plan.anchors(LobbyFunction.ALTAR_PAD).stream().min(java.util.Comparator.comparingDouble(p -> from.distanceToSqr(LobbyWorld.position(p))));
    }

    /**
     * A beacon-like column over the altar, sent to the totem holder alone so the whole camp shows where to go.
     * {@code overrideLimiter} lifts vanilla's 32-block particle range to 512 (ServerLevel.sendParticles).
     */
    private static void altarBeam(ServerPlayer player, LobbyWorld lobby) {
        var level = (net.minecraft.server.level.ServerLevel) player.level();
        var pad = altarBeamBase(lobby.plan(), player.position()).orElse(null);
        if (pad == null) return;
        for (int y = 0; y < BEAM_HEIGHT; y++) {
            level.sendParticles(player, ParticleTypes.END_ROD, true, true, pad.x(), pad.y() + y, pad.z(), 1, .06, .4, .06, 0);
        }
    }
}
