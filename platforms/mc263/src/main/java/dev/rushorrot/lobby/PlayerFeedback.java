package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.*;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.record.RoundResultText;
import dev.rushorrot.core.round.*;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.notice.StatusBars;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Render after all intent producers, including early-return recovery/celebration ticks.
 * Item names are already shown by the vanilla selected-item HUD; do not repeat them in the action bar
 * ({@link HeldItemHints} adds only the usage line above the name).
 */
public final class PlayerFeedback {
    /** The stage bar during a rescue; its seconds follow. */
    static final String RESCUE = "救场 · 没有人类的话本轮将结束";
    private static final java.util.Map<MinecraftServer, net.minecraft.server.level.ServerBossEvent> BARS = new java.util.IdentityHashMap<>();
    /** Profile checks normally finish within a tick or two; only a freeze that lasts is worth a hint. */
    private static final long FROZEN_HINT_DELAY_MILLIS = 2000;
    /** A facility tip is taught on the first approach of a round and stays this long; afterwards its sign speaks. */
    private static final long FACILITY_TIP_MILLIS = 4000;
    private static final java.util.Map<ServerPlayer, Long> FROZEN_SINCE = new java.util.WeakHashMap<>();
    private PlayerFeedback() {}
    public static void close(MinecraftServer server) {
        PLACES.remove(server);
        CampErrands.close(server);
        var bar = BARS.remove(server);
        if (bar != null) StatusBars.hideEverywhere(server, bar);
    }

    /**
     * The stage bar tells the state; its fill is the remaining time. Only stages where players act on the exact
     * seconds (rescue) print them; the TAB list carries precise numbers for the rest.
     */
    private static void stage(MinecraftServer server, RoundSnapshot round) {
        var stageBar = BARS.computeIfAbsent(server, ignored -> new net.minecraft.server.level.ServerBossEvent(java.util.UUID.randomUUID(),
                net.minecraft.network.chat.Component.literal("怪猎速通"),
                net.minecraft.world.BossEvent.BossBarColor.YELLOW, net.minecraft.world.BossEvent.BossBarOverlay.PROGRESS));
        boolean rescue = round.phase() == RoundPhase.RESCUE;
        boolean displaying = round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING;
        boolean completed = displaying && round.result().kind() == RoundResult.Kind.COMPLETED;
        boolean celebrating = round.phase() == RoundPhase.CELEBRATING;
        boolean faulted = dev.rushorrot.round.RoundRuntime.sessionState(server).filter(state -> state != RoundSession.State.OPEN).isPresent();
        boolean recovery = faulted || round.phase() == RoundPhase.RECOVERY_REQUIRED;
        // The server ends a faulted round within seconds (RecoveryRuntime), unless an owner is restoring a checkpoint or
        // the storage keeps failing its recheck; only then does anybody actually wait for an owner.
        boolean voiding = recovery && dev.rushorrot.RushOrRotProperties.recoveryAutoVoid()
                && !dev.rushorrot.storage.RecoveryRuntime.busy(server) && !dev.rushorrot.storage.RecoveryRuntime.autoVoidStalled(server);
        boolean paused = round.adminPaused();
        boolean visible = recovery || paused || rescue || displaying;
        String text;
        if (voiding) text = "这一轮没法接着打 · 正在作废并准备下一轮";
        else if (recovery) text = "比赛已暂停 · 等待管理员处理";
        else if (paused) text = "比赛已暂停 · 管理员暂停了比赛，计时已冻结";
        else if (rescue) text = (round.awaitingReconnect() ? "人类全部离线 · 等待重连或救场"
                : RESCUE)
                + " · " + Notices.key((round.remainingPhaseMillis() + 999) / 1000) + " 秒";
        else if (displaying && round.result().kind() == RoundResult.Kind.FAILED) text = "挑战失败，等待下一局";
        else text = displaying ? RoundResultText.stageLabel(round.result(), celebrating ? "通关庆祝" : "挑战成功") : "";
        stageBar.setName(Notices.bar(text));
        long total = rescue ? round.awaitingReconnect() ? RoundEngine.reconnectMillis(round.rules()) : RoundEngine.rescueMillis(round.rules()) : completed
                ? round.rules().successCelebrationMillis() : round.rules().failureDisplayMillis();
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
            if (!dev.rushorrot.lobby.LobbyRuntime.channeling(player)) hints.clear("return");
            if (frozen) dev.rushorrot.lobby.LobbyRuntime.interruptChannel(player, "比赛状态变化");
            // A suspended match says so on the stage bar; each facility explains its own refusal when used.
            boolean suspended = session.state() != RoundSession.State.OPEN || r.phase() == RoundPhase.RECOVERY_REQUIRED;
            if (!suspended && PlayerProfiles.simulationFrozen(player) && !dev.rushorrot.celebration.CelebrationRuntime.arena(player)) {
                if (now - FROZEN_SINCE.computeIfAbsent(player, ignored -> now) >= FROZEN_HINT_DELAY_MILLIS)
                    hints.offer("profile", LobbyHints.Priority.RECOVERY, "正在整理行囊，稍等片刻……", now + 300);
            } else FROZEN_SINCE.remove(player);
            boolean holdsTotem = p != null && p.role() == ParticipantRole.MONSTER_LOBBY && p.revivalEntitled();
            CampErrands.update(player, p, suspended, hints, now);
            dev.rushorrot.world.FarLandings.arrived(player).ifPresent(text -> hints.offer("landing", LobbyHints.Priority.TARGET, text, now + 6000));
            // Absent humans are waited for as a rescue, which speaks through its stage bar; see RoundEngine.live.
            // Only the winner is told how to end the celebration; everyone else sees what is happening for themselves.
            if (dev.rushorrot.celebration.CelebrationRuntime.winner(player))
                hints.offer("celebration", LobbyHints.Priority.FACILITY, "跳进末地传送门即可结束庆祝", now + 300);
            if (lobby.ready() && LobbyWorld.isLobby(player.level()) && PlayerProfiles.verifiedLobbyBody(player)) {
                nearestFacility(player, lobby).ifPresent(facility -> {
                    var function = facility.function();
                    boolean altarReady = function == LobbyFunction.ALTAR_PAD && holdsTotem;
                    String tip = facility.tip() != null ? function.id() + "@" + facility.at()
                            : function.id() + (altarReady ? ":totem" : "");
                    if (Notices.firstInRound(player, r.roundId(), "facility:" + tip))
                        hints.offer("facility", LobbyHints.Priority.FACILITY,
                                facility.tip() != null ? facility.tip() : facilityTip(function, altarReady, facility.seat()), now + FACILITY_TIP_MILLIS);
                });
            }
            HeldItemHints.update(player, hints, now);
            // New lines go out at once; ongoing ones are refreshed every 5 ticks, within the client's 3-second display.
            hints.render(now, server.getTickCount() % 5 == 0).ifPresent(text -> player.connection.send(new ClientboundSetActionBarTextPacket(Notices.format(text))));
        }
        CampErrands.retain(server, server.getPlayerList().getPlayers().stream().map(ServerPlayer::getUUID).toList());
    }

    /** How near a facility a player must come to be taught it. */
    private static final double FACILITY_TIP_RANGE_SQR = 16;
    /**
     * A facility near a player: its function, and the seat of it that is nearest (issue #161), or null for any other
     * place; {@code tip} its own tip, taught once a round for that place alone (a custom figure's, which names it), or
     * null for its function's.
     */
    private record Facility(LobbyFunction function, Point at, dev.rushorrot.core.lobby.plan.Seat seat, String tip) {
        Facility(LobbyFunction function, Point at, dev.rushorrot.core.lobby.plan.Seat seat) { this(function, at, seat, null); }
    }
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
        var credits = lobby.installation().map(i -> i.pack().credits()).orElse(dev.rushorrot.core.lobby.plan.PackCredits.EMPTY);
        var places = new java.util.ArrayList<Facility>();
        plan.triggers().forEach(t -> places.add(new Facility(t.function(), t.anchor(), null)));
        plan.models().forEach(m -> places.add(new Facility(m.function(), m.point(), null)));
        plan.points(LobbyFunction.PODIUM).forEach(p -> places.add(new Facility(LobbyFunction.PODIUM, p, null)));
        plan.points(LobbyFunction.ARCHIVE_SLOT).forEach(p -> places.add(new Facility(LobbyFunction.ARCHIVE_SLOT, p, null)));
        for (var stand : dev.rushorrot.core.lobby.plan.CreditStands.FUNCTIONS)
            dev.rushorrot.core.lobby.plan.CreditStands.filled(stand, plan.points(stand), credits).forEach(p -> places.add(new Facility(stand, p, null)));
        plan.zones(LobbyFunction.ALTAR_PAD).forEach(z -> places.add(new Facility(LobbyFunction.ALTAR_PAD, z.anchor(), null)));
        plan.seats(LobbyFunction.ALTAR_PAD).forEach(s -> places.add(new Facility(LobbyFunction.ALTAR_PAD, s.anchor(), s)));
        // A custom figure is only worth a tip when right-clicking it opens something (design 自定义假人 2.6).
        plan.figures().stream().filter(f -> !f.who().page().isEmpty())
                .forEach(f -> places.add(new Facility(LobbyFunction.FIGURE_SLOT, f.point(), null, figureTip(f))));
        return places.stream().filter(place -> place.tip() != null || facilityTip(place.function(), false, place.seat()) != null).toList();
    }

    /** A custom figure's tip, in the author stands' words: its title, and that right-clicking it opens its page. */
    static String figureTip(dev.rushorrot.core.lobby.plan.Figure figure) {
        var title = figure.title();
        return Notices.key(title.isEmpty() ? LobbyFunction.FIGURE_SLOT.displayName() : title) + " · 右键模型看介绍";
    }

    /**
     * What a facility does, taught once per round; signs carry the short form afterwards. Null: no tip. {@code seat}: the
     * altar seat taught (a bed or something to sit on), or null for a pad.
     */
    static String facilityTip(LobbyFunction function, boolean altarReady, dev.rushorrot.core.lobby.plan.Seat seat) {
        return switch (function) {
            case RULES -> "右键阅读规则";
            case HISTORY -> "右键查看历届战绩、领取战报";
            case ALTAR_PAD -> {
                var take = seat == null ? "站上祭坛" : seat instanceof dev.rushorrot.core.lobby.plan.Seat.Bed ? "躺上这张床" : "坐上去";
                var seconds = Notices.key(RevivalAltar.DWELL_TICKS / 20);
                yield altarReady ? take + " " + seconds + " 秒，重返人间 · 消耗 " + Notices.key(1) + " 个命运图腾"
                        : "祭坛只会引导有命运图腾之人";
            }
            case ROLE_ZOMBIE, ROLE_SKELETON, ROLE_CREEPER -> "右键展位选择角色，再右键目标模型追猎";
            case PAGE_PREV, PAGE_NEXT -> "右键翻页 · 只对你自己生效";
            case MERCHANT -> "选好角色后右键女巫，用怪物币买出击增强";
            case TRADER -> "右键流浪商人，用绿宝石换复生补给";
            case VAULT -> "手持 " + Notices.key("试炼钥匙") + " 右键，开出一件一次性装备";
            case OMINOUS_VAULT -> "手持 " + Notices.key("不祥试炼钥匙") + " 右键，开出一件一次性装备";
            case LOCKER -> Notices.key("寄存柜") + " · 右键存取宝库装备、出击物资和钥匙，存着的不随出击带走，阵亡也不丢";
            // Taught the same way whether the champion or the egg stands there.
            case PODIUM -> Notices.key("颁奖台") + " · 现任冠军的位置，右键冠军查看他夺冠那一轮的成绩";
            case ARCHIVE_SLOT -> Notices.key("档案区") + " · 默认是最快通关榜，右键模型查看他的生涯";
            case AUTHOR_SLOT -> Notices.key("作者展位") + " · 本地图的作者，右键模型看大厅介绍";
            case COAUTHOR_SLOT -> Notices.key("共同作者展位") + " · 本地图的共同作者，右键模型看大厅介绍";
            case MOD_AUTHOR_SLOT -> Notices.key("模组作者展位") + " · 怪猎速通的作者，右键模型看模组介绍";
            // Each figure has a tip of its own, naming it, when its page has something to open ({@link #figureTip}).
            case FIGURE_SLOT -> null;
            case ARCHIVE_PREV, ARCHIVE_NEXT -> "右键翻到上一轮或下一轮 · 档案区大家一起看";
            case ARCHIVE_INDEX -> "右键打开历届轮次，选一轮让档案区换成那一轮";
            default -> null;
        };
    }
}
