package dev.rushorrot.admin;

import static dev.rushorrot.admin.AdminPages.button;
import static dev.rushorrot.admin.AdminPages.dialog;
import static dev.rushorrot.admin.AdminPages.reasonInput;
import static dev.rushorrot.admin.AdminPages.safe;

import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.RaceTime;
import dev.rushorrot.core.record.RecordText;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.record.RoundListing;
import dev.rushorrot.core.record.Season;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.input.TextInput;

/**
 * The owner's records management (战绩管理, docs/plan/管理面板二期.md 4): pure builders of its pages, routed by
 * {@link AdminRecords}. Every button only asks; the operation re-checks permission and state.
 *
 * <p>Click paths (under the panel's {@code rush_or_rot:admin/}): {@code records/<season>/<all|pending>/<page>},
 * {@code record/<round>}, {@code rec-seasons}, {@code rec-verify/<round>}, {@code rec-void[-yes]/<round>},
 * {@code rec-unvoid[-yes]/<round>}, {@code rec-correct/<round>}, {@code rec-correct-yes/<round>/<player|none>},
 * {@code season} and {@code season-next}, {@code season-yes}.
 */
public final class RecordPages {
    /** Rounds per page of the list. */
    public static final int PAGE = 10;
    /** Rounds of one season the list reads at most; filtering and paging happen over them. */
    public static final int SCAN = 1000;
    /** Winners a correction can name, one button each. */
    static final int MAX_WINNERS = AdminPages.MAX_PLAYERS;

    private RecordPages() {}

    /** Where the owner is in the list: the season, whether only rounds needing attention show, and the page. */
    public record ListState(int season, boolean pendingOnly, int page) {
        public ListState {
            if (season < 1 || page < 1) throw new IllegalArgumentException("Invalid records list state");
        }
        String path() { return "records/" + season + "/" + (pendingOnly ? "pending" : "all") + "/" + page; }
        ListState at(int other) { return new ListState(season, pendingOnly, other); }
    }

    /** How a round's result stands, as the list and the detail say it. */
    public enum Status {
        VALID("有效"), PENDING("待核实"), VOIDED("已作废"), CORRECTED("已修正"), NONE("无成绩");
        final String label;
        Status(String label) { this.label = label; }

        public static Status of(RoundHistory round) {
            if (round.voided()) return VOIDED;
            if (round.result().kind() != RoundResult.Kind.COMPLETED) return NONE;
            if (!round.leaderboardEligible()) return PENDING;
            return round.corrected() ? CORRECTED : VALID;
        }
    }

    // ---- The list -------------------------------------------------------------------------------------------------

    /**
     * A page of {@code state.season()}'s rounds, newest first: {@code rows} are every round of the season read (at most
     * {@link #SCAN}), filtered and paged here.
     */
    public static MultiActionDialog list(ListState state, List<Season> seasons, List<RoundListing> rows) {
        var season = seasons.stream().filter(s -> s.number() == state.season()).findFirst().orElse(Season.FIRST);
        var shown = rows.stream().filter(r -> !state.pendingOnly() || Status.of(r.round()) == Status.PENDING).toList();
        int pages = Math.max(1, (shown.size() + PAGE - 1) / PAGE);
        int page = Math.min(state.page(), pages);
        var lines = new ArrayList<String>();
        if (shown.isEmpty()) lines.add(state.pendingOnly() ? "这个赛季没有待核实的成绩。" : "这个赛季还没有结束的轮次。");
        var buttons = new ArrayList<ActionButton>();
        for (var row : shown.subList((page - 1) * PAGE, Math.min(shown.size(), page * PAGE))) {
            lines.add(line(row));
            buttons.add(button("第 " + row.round().sequence() + " 轮", "record/" + row.round().roundId()));
        }
        if (rows.size() >= SCAN) lines.add("（只列出这个赛季最近的 " + SCAN + " 轮）");
        var at = new ListState(state.season(), state.pendingOnly(), page);
        if (page > 1) buttons.add(button("上一页", at.at(page - 1).path()));
        if (page < pages) buttons.add(button("下一页", at.at(page + 1).path()));
        buttons.add(button(state.pendingOnly() ? "查看全部" : "只看待核实",
                new ListState(state.season(), !state.pendingOnly(), 1).path()));
        if (seasons.size() > 1) buttons.add(button("切换赛季…", "rec-seasons"));
        buttons.add(button("开新赛季…", "season"));
        buttons.add(button("返回", "main"));
        return dialog("战绩管理 · " + season.title() + " · 第 " + page + "/" + pages + " 页", lines, List.of(), buttons);
    }

    /** {@code 第 N 轮 · 结果 · 冠军 · 用时 · 状态}. */
    static String line(RoundListing row) {
        var round = row.round();
        var status = Status.of(round);
        var parts = new ArrayList<String>();
        parts.add("第 " + round.sequence() + " 轮");
        parts.add(RecordText.outcome(round.result()));
        if (round.result().kind() == RoundResult.Kind.COMPLETED) {
            parts.add(row.winner().map(w -> "冠军 " + safe(w.playerName())).orElse(round.voided() ? "冠军不计" : "冠军待核实"));
            parts.add("用时 " + RaceTime.format(round.challengeMillis()) + (round.timingUncertain() ? "（存疑）" : ""));
        }
        if (status != Status.NONE) parts.add(status.label);
        return String.join(" · ", parts);
    }

    /** The seasons to switch the list to. */
    public static MultiActionDialog seasons(List<Season> seasons, int current) {
        var buttons = new ArrayList<ActionButton>();
        for (var season : seasons.reversed()) {
            buttons.add(button(season.title() + (season.number() == current ? "（正在看）" : ""), new ListState(season.number(), false, 1).path()));
        }
        buttons.add(button("返回", new ListState(current, false, 1).path()));
        return dialog("切换赛季", List.of("往届赛季的轮次也可以复核、作废或恢复。"), List.of(), buttons);
    }

    // ---- One round ------------------------------------------------------------------------------------------------

    /**
     * One round: its result, champion, time and status, what administrators did to it, and the repairs that apply.
     *
     * @param back the list page this one returns to
     */
    public static MultiActionDialog detail(List<Season> seasons, RoundHistory round, List<ParticipantRecord> roster,
            List<AdminAudit> audits, Function<String, String> actorName, ListState back) {
        var status = Status.of(round);
        var lines = new ArrayList<String>();
        lines.add(Season.roundLabel(seasons, round.sequence()) + " · " + RecordText.mode(round.rules().mode()) + " · " + status.label);
        lines.add("结果：" + RecordText.outcome(round.result()));
        if (round.result().kind() == RoundResult.Kind.COMPLETED) {
            String winner = Optional.ofNullable(round.result().winner()).map(id -> name(roster, id)).orElse("无");
            lines.add("冠军：" + winner + (round.trustedWinner() || round.result().winner() == null ? "" : "（未经核实）"));
            lines.add("用时：" + RaceTime.format(round.challengeMillis()) + (round.timingUncertain() ? "（计时存疑）" : ""));
        } else lines.add("历时：" + RaceTime.format(round.challengeMillis()));
        if (round.voided()) lines.add("成绩已作废：不计入最快榜和冠军，参赛记录照常保留。");
        else if (status == Status.PENDING) lines.add("成绩有待核实，暂不计入最快榜和冠军。");
        lines.add("参赛 " + roster.size() + " 人 · 第 " + round.edition() + " 版" + (round.corrected() ? " · 修正过" : ""));
        lines.add("");
        lines.add(audits.isEmpty() ? "这一轮没有管理操作。" : "管理操作：");
        audits.stream().limit(AdminPages.AUDIT_PAGE).forEach(a -> lines.add(AdminPages.auditLine(a, actorName, null)));
        var buttons = new ArrayList<ActionButton>();
        var id = round.roundId();
        boolean clear = round.result().kind() == RoundResult.Kind.COMPLETED;
        boolean verifiable = clear && !round.voided() && status == Status.PENDING && round.result().winner() != null;
        if (verifiable) buttons.add(button("复核通过", "rec-verify/" + id));
        if (clear && !round.voided()) buttons.add(button("作废成绩…", "rec-void/" + id));
        if (round.voided()) buttons.add(button("恢复成绩…", "rec-unvoid/" + id));
        if (clear && !round.voided()) buttons.add(button("修正冠军和用时…", "rec-correct/" + id));
        if (audits.size() > AdminPages.AUDIT_PAGE) buttons.add(button("全部管理操作", "audit/" + id + "/1"));
        buttons.add(button("返回列表", back.path()));
        // The box is for 复核通过 only: voiding, restoring and correcting ask for their reason on their own page.
        return dialog("第 " + round.sequence() + " 轮成绩", lines, verifiable ? List.of(reasonInput()) : List.of(), buttons);
    }

    public static MultiActionDialog voiding(RoundHistory round, List<Season> seasons) {
        return dialog("作废成绩", List.of("作废 " + Season.roundLabel(seasons, round.sequence()) + " 的成绩？",
                        "作废后这一轮当作没人通关：不上最快榜，不算冠军次数，颁奖台退回上一位冠军。",
                        "轮次本身、参赛场次、进末地和击杀照常保留。之后可以“恢复成绩”。全服会收到一行公告。"),
                List.of(reasonInput()), List.of(button("确定作废", "rec-void-yes/" + round.roundId()), button("返回", "record/" + round.roundId())));
    }

    public static MultiActionDialog unvoiding(RoundHistory round, List<Season> seasons) {
        return dialog("恢复成绩", List.of("恢复 " + Season.roundLabel(seasons, round.sequence()) + " 的成绩？",
                        "恢复后回到作废前的成绩，重新计入最快榜和冠军。全服会收到一行公告。"),
                List.of(reasonInput()), List.of(button("确定恢复", "rec-unvoid-yes/" + round.roundId()), button("返回", "record/" + round.roundId())));
    }

    /**
     * Correcting the champion and the time: the time typed as {@code h:mm:ss} or {@code h:mm:ss.SSS}, the champion picked
     * from the round's participants (the button sends the typed time along).
     */
    public static MultiActionDialog correcting(RoundHistory round, List<Season> seasons, List<ParticipantRecord> roster) {
        return correcting(round, seasons, roster, RaceTime.format(round.challengeMillis()), "");
    }

    /** The correction page again after a refusal, keeping what was typed. */
    public static MultiActionDialog correcting(RoundHistory round, List<Season> seasons, List<ParticipantRecord> roster,
            String typedTime, String typedReason) {
        var lines = new ArrayList<String>();
        lines.add("修正 " + Season.roundLabel(seasons, round.sequence()) + " 的冠军和用时。");
        lines.add("现在：冠军 " + Optional.ofNullable(round.result().winner()).map(id -> name(roster, id)).orElse("无")
                + " · 用时 " + RaceTime.format(round.challengeMillis()));
        lines.add("填好用时和原因，再点冠军。修正后的冠军和用时都算已核实，全服会收到一行公告。");
        if (roster.size() > MAX_WINNERS) lines.add("参赛者太多，只列出前 " + MAX_WINNERS + " 位；其他人请用 /ror admin correct。");
        var time = new Input("time", new TextInput(AdminPages.WIDTH, Component.literal("用时（h:mm:ss 或 h:mm:ss.SSS）"), true,
                typedTime, 16, Optional.empty()));
        var buttons = new ArrayList<ActionButton>();
        for (var p : roster.stream().limit(MAX_WINNERS).toList()) {
            buttons.add(button("冠军：" + safe(p.playerName()), "rec-correct-yes/" + round.roundId() + "/" + p.playerId()));
        }
        buttons.add(button("不设冠军", "rec-correct-yes/" + round.roundId() + "/none"));
        buttons.add(button("返回", "record/" + round.roundId()));
        return dialog("修正冠军和用时", lines, List.of(time, reasonInput("原因（必填）", typedReason)), buttons);
    }

    // ---- A new season ---------------------------------------------------------------------------------------------

    /** First of two confirmations: what a new season does, from which round, and why (required). */
    public static MultiActionDialog newSeason(List<Season> seasons, RoundSnapshot round) {
        return dialog("开新赛季", seasonLines(seasons, round), List.of(reasonInput("原因（必填）")),
                List.of(button("下一步", "season-next"), button("返回", "records")));
    }

    /** Second confirmation, with the reason given carried along. */
    public static MultiActionDialog confirmSeason(List<Season> seasons, RoundSnapshot round, String reason) {
        var lines = new ArrayList<>(seasonLines(seasons, round));
        lines.add("");
        lines.add("再确认一次：开新赛季不能撤销。");
        var carried = reasonInput("原因（必填）", Objects.requireNonNull(reason));
        String next = "第 " + (seasons.getLast().number() + 1) + " 赛季";
        return dialog("确认开新赛季", lines, List.of(carried), List.of(button("确定开始" + next, "season-yes"), button("返回", "records")));
    }

    private static List<String> seasonLines(List<Season> seasons, RoundSnapshot round) {
        long first = Season.firstRoundStartedDuring(round);
        int next = seasons.getLast().number() + 1;
        return List.of("开始第 " + next + " 赛季：最快通关榜、冠军（颁奖台）、历届冠军荣誉和生涯名片都重新计算。",
                first == round.sequence() ? "本轮还没开局，从本轮（第 " + first + " 轮）起算新赛季。"
                        : "本轮已经开局，本轮留在旧赛季，从下一轮（第 " + first + " 轮）起算新赛季。",
                "往届的成绩都还在：轮次目录里可以查看往届赛季，战绩管理里也能切换过去。",
                "全服会收到公告并看到“第 " + next + " 赛季开始”的标题。");
    }

    private static String name(List<ParticipantRecord> roster, UUID id) {
        return roster.stream().filter(p -> p.playerId().equals(id)).findFirst().map(p -> safe(p.playerName()))
                .orElse(id.toString().substring(0, 8));
    }
}
