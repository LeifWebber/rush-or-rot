package dev.rushorrot.admin;

import dev.rushorrot.core.admin.AdminText;
import dev.rushorrot.core.book.SafeBookText;
import dev.rushorrot.core.hunt.LateShelter;
import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.DialogStamps;
import dev.rushorrot.notice.Notices;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.NumberRangeInput;
import net.minecraft.server.dialog.input.TextInput;

/**
 * The operator panel's pages (docs/plan/管理员命令与面板.md 3, docs/plan/管理面板二期.md 2): pure functions of the state
 * they show, so a test encodes each page as a client receives it. {@link AdminPanel} reads the state, routes the
 * clicks and decides which page answers; the click paths a page writes are the ones it routes.
 */
public final class AdminPages {
    static final String ACTIONS = "admin";
    static final int WIDTH = 300;
    static final int BUTTON = 148;
    static final int MAX_PLAYERS = 60;
    public static final int AUDIT_PAGE = 8;
    private static final int MAX_DETAIL = 400;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY_CLOCK = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private AdminPages() {}

    /**
     * What the main page shows.
     *
     * @param round       the committed round; null only beside a fault, when this start could not load one
     * @param view        the round as the engine sees it now (timers advanced), {@code round} when unknown
     * @param fault       what needs an operator, if anything
     * @param note        a note on how this round came to be (a resume from a checkpoint), empty when none
     * @param recovery    the state of a checkpoint recovery an operator started, if one is under way
     * @param owner       the viewer is a level-4 operator
     */
    public record Main(RoundSnapshot round, RoundSnapshot view, Optional<AdminFaults.Fault> fault, String note,
                       Recovery recovery, boolean owner) {}

    /** Where a checkpoint recovery stands, as far as the main page tells it. */
    public enum Recovery { NONE, SEARCHING, OFFERED }

    // ---- Main --------------------------------------------------------------------------------------------------

    public static MultiActionDialog main(Main state) {
        var round = state.round();
        var lines = new ArrayList<String>();
        if (round != null) lines.add("第 " + round.sequence() + " 轮 · " + phase(round.phase()));
        if (state.fault().isPresent()) return faultMain(state, lines);
        var view = state.view();
        if (timed(round.phase())) lines.add("阶段剩余 " + Notices.secondsCeil(view.remainingPhaseNanos()) + " 秒");
        boolean live = round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE;
        if (live) lines.add("用时 " + Notices.clock(view.challengeMillis()) + (round.adminPaused() ? " · 已暂停（计时冻结）" : ""));
        lines.add("成绩：" + (round.timingUncertain() ? "有待管理员核实" : "有效"));
        if (!state.note().isBlank()) lines.add("说明：" + detail(state.note()));
        lines.add("操作结果会发到聊天栏。");
        var buttons = new ArrayList<ActionButton>();
        if (round.phase() == RoundPhase.WAITING || round.phase() == RoundPhase.COUNTDOWN) buttons.add(button("立即开局", "start"));
        if (round.phase() == RoundPhase.COUNTDOWN || round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING) {
            buttons.add(button("跳过等待", "skip"));
        }
        if (live) buttons.add(round.adminPaused() ? button("继续比赛", "resume") : button("暂停比赛", "pause"));
        if (timed(round.phase())) buttons.add(button("设定剩余时间…", "timer"));
        if (!round.participants().isEmpty()) buttons.add(button("玩家…", "players"));
        if (state.owner() && reviewable(round)) buttons.add(button("复核本轮成绩…", "review"));
        if (live) buttons.add(button("中止本轮…", "abort"));
        if (state.owner()) buttons.add(button("战绩管理…", "records"));
        buttons.add(button("管理审计…", "audit/current/1"));
        buttons.add(button("刷新", "main"));
        return dialog("怪猎速通管理面板", lines, List.of(reasonInput()), buttons);
    }

    private static MultiActionDialog faultMain(Main state, List<String> lines) {
        var fault = state.fault().orElseThrow();
        lines.add(fault.headline());
        if (!fault.detail().isBlank()) lines.add("原因：" + detail(fault.detail()));
        var buttons = new ArrayList<ActionButton>();
        if (fault.recoverable()) {
            if (!state.owner()) lines.add("恢复存档或放弃本轮需要 4 级管理员处理。");
            else if (state.recovery() == Recovery.SEARCHING) lines.add("正在检查存档，找到后会在这里请你确认。");
            else if (state.recovery() == Recovery.OFFERED) buttons.add(button("查看待确认的存档…", "recover-offer"));
            else buttons.add(button("恢复到存档继续本轮…", "recover"));
            if (state.owner()) buttons.add(button("放弃本轮，开始新一轮…", "giveup"));
        }
        if (fault.recheckable()) buttons.add(button("重新核验存储", "recheck"));
        if (fault.retryableWorld()) buttons.add(button("重试世界准备", "retry-world"));
        // The audit is the current round's; with none loaded there is nothing to show.
        if (fault.kind().needsOperator() && state.round() != null) buttons.add(button("管理审计…", "audit/current/1"));
        buttons.add(button("刷新", "main"));
        boolean reasons = fault.recheckable() || fault.retryableWorld();
        return dialog("怪猎速通管理面板 · 需要处理", lines, reasons ? List.of(reasonInput()) : List.of(), buttons);
    }

    /** A settled clear whose timing an owner can confirm right away. */
    public static boolean reviewable(RoundSnapshot round) {
        return (round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING) && round.timingUncertain()
                && round.result() != null && round.result().kind() == RoundResult.Kind.COMPLETED && round.result().winner() != null;
    }

    // ---- Recovery ----------------------------------------------------------------------------------------------

    public static MultiActionDialog recoverSearching() {
        return dialog("恢复到存档", List.of("正在从新到旧检查本轮的存档…", "找到可用的存档后，这里会请你确认。"), List.of(),
                List.of(button("刷新", "recover-status"), button("返回", "main")));
    }

    public static MultiActionDialog recoverOffer(long savedAtEpochMillis, long sequence, String token, long nowEpochMillis) {
        long seconds = Math.max(0, (nowEpochMillis - savedAtEpochMillis) / 1000);
        return dialog("恢复到存档", List.of(
                        "可以把第 " + sequence + " 轮恢复到 " + CLOCK.format(Instant.ofEpochMilli(savedAtEpochMillis))
                                + " 的存档（约 " + ago(seconds) + "前）。",
                        "这之后的进度会回退，所有人自动回到对局；本轮成绩需要管理员复核。",
                        "请在 2 分钟内确认。"), List.of(),
                List.of(button("确认恢复", "recover-yes/" + token), button("取消", "recover-no/" + token)));
    }

    public static MultiActionDialog recoverUnavailable(String reason, boolean owner) {
        var buttons = new ArrayList<ActionButton>();
        if (owner) buttons.add(button("放弃本轮，开始新一轮…", "giveup"));
        buttons.add(button("返回", "main"));
        return dialog("恢复到存档", List.of("没有可以恢复的存档。", "原因：" + detail(reason),
                "可以修复存储后再试，或者放弃本轮、开始新一轮。"), List.of(), buttons);
    }

    public static MultiActionDialog recoverRestoring() {
        return dialog("恢复到存档", List.of("正在恢复存档：先把所有人留在营地，再替换本轮的世界和数据。",
                "完成后所有人会自动回到对局，请稍候。"), List.of(), List.of(button("刷新", "recover-status")));
    }

    public static MultiActionDialog recoverRestored(long savedAtEpochMillis) {
        return dialog("恢复到存档", List.of("已恢复到 " + CLOCK.format(Instant.ofEpochMilli(savedAtEpochMillis)) + " 的存档，比赛继续。",
                "本轮成绩已标记为有待管理员核实。"), List.of(), List.of(button("返回主面板", "main")));
    }

    public static MultiActionDialog recoverFailed(String reason, boolean tryingOlder, boolean owner) {
        var lines = new ArrayList<String>();
        lines.add("这份存档没能恢复。");
        lines.add("原因：" + detail(reason));
        if (tryingOlder) lines.add("正在检查更早的存档，找到后会在这里请你确认。");
        var buttons = new ArrayList<ActionButton>();
        if (tryingOlder) buttons.add(button("刷新", "recover-status"));
        else if (owner) buttons.add(button("放弃本轮，开始新一轮…", "giveup"));
        buttons.add(button("返回", "main"));
        return dialog("恢复到存档", lines, List.of(), buttons);
    }

    public static MultiActionDialog giveUp(RoundSnapshot round) {
        return dialog("放弃本轮", List.of("确定放弃第 " + round.sequence() + " 轮吗？",
                        "这一轮按中止记录，不计成绩，然后开始新一轮。已经结算的成绩和参赛记录不受影响。",
                        "这个操作不能撤销。"),
                List.of(reasonInput()), List.of(button("确定放弃本轮", "giveup-yes"), button("返回", "main")));
    }

    // ---- Abort and review --------------------------------------------------------------------------------------

    public static MultiActionDialog abort(RoundSnapshot round) {
        return dialog("中止本轮", List.of("确定中止第 " + round.sequence() + " 轮吗？",
                        "本轮立即结束，不计成绩，所有人回到营地。这个操作不能撤销，所以必须填写原因。"),
                List.of(reasonInput("原因（必填）")), List.of(button("确定中止", "abort-yes"), button("返回", "main")));
    }

    /** Confirming a settled clear's timing, after reading what the operators did during the round. */
    public static MultiActionDialog review(RoundSnapshot round, List<AdminAudit> audits, Function<String, String> actorName) {
        var winner = round.participants().get(round.result().winner());
        var lines = new ArrayList<String>();
        lines.add("第 " + round.sequence() + " 轮 · 冠军 " + (winner == null ? "未知" : safe(winner.name()))
                + " · 用时 " + Notices.clock(round.challengeMillis()));
        lines.add("确认后成绩进入最快通关榜。确认前请看本轮的管理操作：");
        if (audits.isEmpty()) lines.add("（本轮没有管理操作）");
        else audits.stream().limit(AUDIT_PAGE).forEach(a -> lines.add(auditLine(a, actorName, round)));
        if (audits.size() > AUDIT_PAGE) lines.add("……更多操作请看“管理审计”。");
        return dialog("复核本轮成绩", lines, List.of(reasonInput()),
                List.of(button("确认成绩有效", "review-yes/" + round.roundId()), button("返回", "main")));
    }

    // ---- Audit -------------------------------------------------------------------------------------------------

    /**
     * One page of audits; {@code rows} may hold one more than a page, which only says there is a next page.
     *
     * @param scope {@code current} for this round, or a round id; it is written back into the paging buttons
     * @param back  the path of the page this one returns to
     */
    public static MultiActionDialog audit(String title, String scope, List<AdminAudit> rows, int page, String back,
            Function<String, String> actorName, RoundSnapshot names) {
        var lines = new ArrayList<String>();
        if (rows.isEmpty()) lines.add(page == 1 ? "还没有管理操作。" : "没有更多记录了。");
        rows.stream().limit(AUDIT_PAGE).forEach(a -> lines.add(auditLine(a, actorName, names)));
        var buttons = new ArrayList<ActionButton>();
        if (page > 1) buttons.add(button("上一页", "audit/" + scope + "/" + (page - 1)));
        if (rows.size() > AUDIT_PAGE) buttons.add(button("下一页", "audit/" + scope + "/" + (page + 1)));
        buttons.add(button("返回", back));
        return dialog(title + " · 第 " + page + " 页", lines, List.of(), buttons);
    }

    /** {@code MM-dd HH:mm 操作者 · 动作（详情） · 原因}. */
    static String auditLine(AdminAudit audit, Function<String, String> actorName, RoundSnapshot names) {
        String what = action(audit.action());
        String detail = auditDetail(audit, names);
        return DAY_CLOCK.format(Instant.ofEpochMilli(audit.occurredAtEpochMillis())) + " " + safe(actorName.apply(audit.actor()))
                + " · " + what + (detail.isEmpty() ? "" : "（" + detail + "）")
                + (audit.reason().equals(AdminCommands.DEFAULT_REASON) ? "" : " · " + safe(audit.reason()));
    }

    private static String auditDetail(AdminAudit audit, RoundSnapshot names) {
        var before = values(audit.beforeValue());
        var after = values(audit.afterValue());
        String who = Optional.ofNullable(after.getOrDefault("player", before.get("player"))).flatMap(AdminPages::uuid)
                .map(id -> names == null ? null : names.participants().get(id)).map(p -> safe(p.name())).orElse("");
        String change = switch (audit.action()) {
            case "REVIVAL_ADJUST" -> arrow("图腾", before.get("revivalCharges"), after.get("revivalCharges"));
            case "COINS_ADJUST" -> arrow("怪物币", before.get("coins"), after.get("coins"));
            case "EMERALDS_ADJUST" -> arrow("绿宝石", before.get("emeralds"), after.get("emeralds"));
            case "BOUNTY_LOCK" -> arrow("悬赏", stars(before.get("bountyStars")), stars(after.get("bountyStars")))
                    + ("0".equals(after.get("bountyLock")) ? " 解除锁定" : "");
            default -> "";
        };
        return String.join(" ", List.of(who, change).stream().filter(s -> !s.isEmpty()).toList());
    }

    /** An audited star count as ★★★☆☆, or null when the audit holds none (or something else). */
    private static String stars(String value) {
        try { return Bounty.starText(Integer.parseInt(value)); }
        catch (IllegalArgumentException unreadable) { return null; }
    }

    private static String arrow(String noun, String before, String after) {
        return before == null || after == null ? "" : noun + " " + before + "→" + after;
    }

    /** The {@code key=value} pairs of an audit value, split on commas and semicolons. */
    private static Map<String, String> values(String text) {
        var result = new HashMap<String, String>();
        for (var part : text.split("[,;]")) {
            int eq = part.indexOf('=');
            if (eq > 0) result.putIfAbsent(part.substring(0, eq).strip(), part.substring(eq + 1).strip());
        }
        return result;
    }

    static String action(String code) {
        return switch (code) {
            case "START" -> "立即开局";
            case "ABORT" -> "中止本轮";
            case "RETRY_WORLD" -> "重试世界准备";
            case "RECHECK_STORAGE" -> "重新核验存储";
            case "CLOSE_RECOVERY" -> "放弃故障轮";
            case "AUTO_VOID_RECOVERY" -> "自动作废故障轮";
            case "RECOVER_CHECKPOINT" -> "恢复到存档";
            case "REVIVAL_ADJUST" -> "调整命运图腾";
            case "COINS_ADJUST" -> "调整怪物币";
            case "EMERALDS_ADJUST" -> "调整绿宝石";
            case "BOUNTY_LOCK" -> "锁定悬赏";
            case "DEPLOY_COOLDOWN" -> "调整出击冷却";
            case "HUNT_UNLOCK" -> "清除击败锁定";
            case "SHELTER_END" -> "结束庇护";
            case "PHASE_TIMER" -> "设定剩余时间";
            case "PAUSE" -> "暂停比赛";
            case "RESUME" -> "继续比赛";
            case "DISQUALIFY" -> "取消资格";
            case "WITHDRAW" -> "退出本轮";
            case "VERIFY_RECORD" -> "复核成绩";
            case "CORRECT_RECORD" -> "修正成绩";
            case "VOID_RECORD" -> "作废成绩";
            case "UNVOID_RECORD" -> "恢复成绩";
            case "NEW_SEASON" -> "开新赛季";
            default -> code;
        };
    }

    // ---- Timer and players (一期) -------------------------------------------------------------------------------

    public static MultiActionDialog timer(RoundSnapshot round) {
        var seconds = new Input("seconds", new NumberRangeInput(WIDTH, Component.literal("剩余秒数"), "options.generic_value",
                new NumberRangeInput.RangeInfo(0, 600, Optional.of(10f), Optional.of(1f))));
        return dialog("设定剩余时间", List.of("当前阶段：" + phase(round.phase()),
                        "设为 0 秒：倒计时立即开局，展示立即结束，救场立即失败。",
                        round.phase() == RoundPhase.RESCUE ? "调整救场时间会把本轮成绩标记为有待核实。" : "不影响本轮成绩。"),
                List.of(seconds, reasonInput()), List.of(button("确定", "timer-set"), button("返回", "main")));
    }

    public static MultiActionDialog players(RoundSnapshot round, Predicate<Participant> online) {
        var buttons = new ArrayList<ActionButton>();
        round.participants().values().stream().limit(MAX_PLAYERS).forEach(p -> buttons.add(
                button(p.name() + " · " + role(p) + (online.test(p) ? "" : "（离线）"), "player/" + p.id())));
        buttons.add(button("返回", "main"));
        return dialog("本轮玩家", List.of("共 " + round.participants().size() + " 人" + (round.participants().size() > MAX_PLAYERS
                ? "，只列出前 " + MAX_PLAYERS + " 人；其余请用命令" : "")), List.of(), buttons);
    }

    public static MultiActionDialog player(RoundSnapshot round, RoundSnapshot view, Participant p, boolean online, boolean blessed) {
        UUID id = p.id();
        var live = view.participants().getOrDefault(id, p);
        boolean racing = round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE;
        var lines = new ArrayList<String>();
        lines.add(p.name() + " · " + role(p) + (online ? "" : " · 离线") + (p.lifeSequence() > 0 ? " · 第 " + p.lifeSequence() + " 条命" : ""));
        lines.add("命运图腾 " + live.revivalCharges() + " 个");
        if (p.role().isMonster()) {
            lines.add("怪物币 " + live.wallet().coins() + " 枚 · 绿宝石 " + live.wallet().emeralds() + " 颗");
            lines.add("出击冷却 " + Notices.secondsCeil(live.monsterCooldownNanos()) + " 秒 · 击败锁定 " + live.huntLocks().size() + " 个");
        }
        var bounty = bounty(view, id);
        bounty.ifPresent(b -> lines.add("悬赏 " + Bounty.starText(b.stars()) + " · 威胁 " + b.threat()
                + (live.threat().forLife(live.lifeSequence()).locked() ? " · 已锁定" : "") + (b.leader() ? " · 头号悬赏" : "")));
        long shelter = LateShelter.remainingNanos(round.rules(), live);
        if (shelter > 0) lines.add("初入荒野还剩 " + LateShelter.clock(shelter));
        if (blessed) lines.add("身上有祭坛的图腾之力");
        String at = "/" + id;
        var buttons = new ArrayList<ActionButton>();
        boolean adjustable = (p.role().isMonster() || p.role().isActiveHuman()) && p.lifeSequence() > 0 && p.joinedAtChallengeNanos() >= 0;
        if (racing && adjustable) {
            buttons.add(button("发图腾", "do/totem-give" + at));
            if (live.revivalCharges() > 0) {
                buttons.add(button("扣图腾", "do/totem-take" + at));
                buttons.add(button("清空图腾", "do/totem-clear" + at));
            }
        }
        if (racing && p.role().isMonster()) {
            buttons.add(button("发怪物币", "do/coins-give" + at));
            if (live.wallet().coins() > 0) {
                buttons.add(button("扣怪物币", "do/coins-take" + at));
                buttons.add(button("清空怪物币", "do/coins-clear" + at));
            }
            buttons.add(button("发绿宝石", "do/emeralds-give" + at));
            if (live.wallet().emeralds() > 0) {
                buttons.add(button("扣绿宝石", "do/emeralds-take" + at));
                buttons.add(button("清空绿宝石", "do/emeralds-clear" + at));
            }
        }
        if (racing && p.role().isMonster() && live.monsterCooldownNanos() > 0) buttons.add(button("清出击冷却", "do/cooldown" + at));
        if (racing && p.role().isMonster() && !live.huntLocks().isEmpty()) buttons.add(button("清击败锁定", "do/unlock" + at));
        if (racing && bounty.isPresent()) buttons.add(button("悬赏星级…", "bounty" + at));
        if (racing && p.role().isActiveHuman() && (shelter > 0 || blessed)) buttons.add(button("结束庇护", "do/shelter" + at));
        if (online && p.role() == ParticipantRole.LOBBY) buttons.add(button("送进集结区", "do/pull" + at));
        if (!p.role().isExcluded() && round.result() == null && round.phase() != RoundPhase.PREPARING
                && round.phase() != RoundPhase.RECOVERY_REQUIRED) buttons.add(button("取消资格…", "dq" + at));
        buttons.add(button("刷新", "player" + at));
        buttons.add(button("返回", "players"));
        var count = new Input("count", new NumberRangeInput(WIDTH, Component.literal("数量"), "options.generic_value",
                new NumberRangeInput.RangeInfo(1, 64, Optional.of(1f), Optional.of(1f))));
        return dialog(p.name(), lines, List.of(count, reasonInput()), buttons);
    }

    /**
     * Locking an active human's bounty: a star slider starting at the stars it shows now, and lifting a lock it holds.
     * Only for a human with a standing ({@link #bounty}).
     */
    public static MultiActionDialog bounty(RoundSnapshot view, Participant p) {
        var standing = bounty(view, p.id()).orElseThrow();
        var live = view.participants().getOrDefault(p.id(), p);
        boolean locked = live.threat().forLife(live.lifeSequence()).locked();
        var stars = new Input("stars", new NumberRangeInput(WIDTH, Component.literal("悬赏星级"), "options.generic_value",
                new NumberRangeInput.RangeInfo(1, Bounty.MAX_STARS, Optional.of((float) standing.stars()), Optional.of(1f))));
        var buttons = new ArrayList<ActionButton>();
        buttons.add(button("锁定为所选星级", "do/bounty-lock/" + p.id()));
        if (locked) buttons.add(button("解除锁定", "do/bounty-unlock/" + p.id()));
        buttons.add(button("返回", "player/" + p.id()));
        return dialog("悬赏星级 · " + p.name(), List.of(
                        "现在 " + Bounty.starText(standing.stars()) + (locked ? "（已锁定）" : "（按威胁 " + standing.threat() + " 计算）"),
                        "锁定后击杀和进度照常累计，但星级保持不变，直到解除锁定或这条命结束。",
                        "星级决定怪物伤害赚币的倍率和追猎强度，头号悬赏也按星级排。调整会把本轮成绩标记为有待核实。"),
                List.of(stars, reasonInput()), buttons);
    }

    /** An active human's standing in a round with bounties; empty for anyone else. */
    static Optional<Bounty.Standing> bounty(RoundSnapshot view, UUID id) {
        return Optional.ofNullable(Bounty.standings(view.rules(), view.participants()).get(id));
    }

    public static MultiActionDialog disqualify(Participant p) {
        return dialog("取消资格", List.of("确定取消 " + p.name() + " 本轮的参赛资格吗？", "下轮自动恢复。本轮成绩会标记为有待核实。"),
                List.of(reasonInput()), List.of(button("确定取消资格", "dq-yes/" + p.id()), button("返回", "player/" + p.id())));
    }

    // ---- Shared ------------------------------------------------------------------------------------------------

    static MultiActionDialog dialog(String title, List<String> lines, List<Input> inputs, List<ActionButton> buttons) {
        var body = Component.literal(String.join("\n", lines));
        // Not WAIT_FOR_RESPONSE: vanilla's waiting screen ignores the clear that answers 关闭, leaving a back button
        // that unlocks only after five seconds. The panel stays until the server replaces or clears it instead.
        var common = new CommonDialogData(Component.literal(title), Optional.of(Component.literal("怪猎速通管理")), true, false,
                DialogAction.NONE, List.of(new PlainMessage(body, WIDTH)), inputs);
        return new MultiActionDialog(common, buttons, Optional.of(button("关闭", DialogStamps.CLOSE)), 2);
    }

    /** Every button sends the dialog's inputs along; the handler reads only the ones it needs. */
    static ActionButton button(String label, String action) {
        return new ActionButton(new CommonButtonData(Component.literal(label), BUTTON),
                Optional.of(new CustomAll(DialogClicks.id(ACTIONS, action), Optional.empty())));
    }

    static Input reasonInput() { return reasonInput("原因（可选）"); }

    static Input reasonInput(String label) { return reasonInput(label, ""); }

    /** A reason box already holding {@code initial}: a reason carried to the next step, or kept when a page is refused. */
    static Input reasonInput(String label, String initial) {
        return new Input("reason", new TextInput(WIDTH, Component.literal(label), true, initial, AdminText.MAX_REASON_CODE_POINTS,
                Optional.empty()));
    }

    static boolean timed(RoundPhase phase) {
        return phase == RoundPhase.COUNTDOWN || phase == RoundPhase.SETTLING || phase == RoundPhase.CELEBRATING
                || phase == RoundPhase.RESCUE;
    }

    static String phase(RoundPhase phase) {
        return switch (phase) {
            case PREPARING -> "世界准备中";
            case WAITING -> "等待准备";
            case COUNTDOWN -> "开局倒计时";
            case RUNNING -> "挑战中";
            case RESCUE -> "救场中";
            case SETTLING -> "结算展示";
            case CELEBRATING -> "通关庆祝";
            case ROTATING -> "轮换世界";
            case RECOVERY_REQUIRED -> "恢复隔离";
        };
    }

    static String role(Participant p) {
        return switch (p.role()) {
            case LOBBY -> p.ready() ? "已准备" : "营地";
            case HUMAN_ACTIVE -> "人类";
            case MONSTER_LOBBY -> "怪物·营地";
            case MONSTER_DEPLOYED -> "怪物·出击中";
            case WITHDRAWN -> "已退出";
            case DISQUALIFIED -> "已取消资格";
            default -> p.role().name();
        };
    }

    /** Raw failure text, kept short and free of formatting codes. */
    static String detail(String text) { return SafeBookText.literal(text.replace("§", ""), MAX_DETAIL); }

    static String safe(String text) { return SafeBookText.literal(text.replace("§", ""), 64); }

    private static String ago(long seconds) {
        return seconds < 60 ? seconds + " 秒" : seconds < 3600 ? seconds / 60 + " 分钟" : seconds / 3600 + " 小时 " + seconds / 60 % 60 + " 分钟";
    }

    private static Optional<UUID> uuid(String text) {
        try { return Optional.of(UUID.fromString(text)); } catch (IllegalArgumentException invalid) { return Optional.empty(); }
    }
}
