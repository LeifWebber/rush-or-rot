package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.lobby.pack.StandData;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.nbt.CompoundTag;

/**
 * A person stand marker's settings dialog as typed (design 自定义假人 6.2): a custom figure's player name, nickname
 * and detail line, and every styled stand's look, hit and pose. Kept as typed for a refused save to show again; only
 * {@link #apply} decides what is kept, and it refuses rather than cuts. Pure, so a test can read the clicks a client
 * sends. Also how a marker describes itself in chat ({@link #describe}).
 */
record StandForm(String account, String nickname, String detail, StandLook look, boolean hittable, StandPose pose) {
    /** The inputs' keys in the compound a click carries. */
    static final String ACCOUNT = "account", NICKNAME = "nickname", DETAIL = "detail", LOOK = "look", HITTABLE = "hittable", POSE = "pose";

    StandForm {
        account = account == null ? "" : account;
        nickname = nickname == null ? "" : nickname;
        detail = detail == null ? "" : detail;
        Objects.requireNonNull(look);
        Objects.requireNonNull(pose);
    }

    /** The boxes showing what {@code data} holds. */
    static StandForm of(StandData data) {
        var style = data.style();
        return new StandForm(data.who().account() == null ? "" : data.who().account(), data.who().name(), data.detail(),
                style.look(), style.hittable(), style.pose());
    }

    /** What a click typed, a box it did not carry, or an option no box offers, read as {@code shown} showed it. */
    static StandForm read(CompoundTag values, StandForm shown) {
        var look = values.getString(LOOK).flatMap(StandLook::byId).orElse(shown.look());
        var pose = values.getString(POSE).flatMap(StandPose::byId).orElse(shown.pose());
        return new StandForm(values.getStringOr(ACCOUNT, shown.account()), values.getStringOr(NICKNAME, shown.nickname()),
                values.getStringOr(DETAIL, shown.detail()), look, values.getBooleanOr(HITTABLE, shown.hittable()), pose);
    }

    /**
     * What saving keeps, or why nothing is ({@code data} null, {@code refusal} the reasons). {@code newAccount}: the
     * player name changed to one that is not empty, so whoever it names must be looked for again.
     */
    record Saved(StandData data, String refusal, boolean newAccount) {}

    /**
     * {@code before} with what was typed: only the boxes changed from what the page showed ({@code shown}), so two
     * builders with the page open do not undo each other; the person part only on a custom figure ({@code figure}).
     * A player name may be typed with a leading {@code @}; a changed one forgets the player found for the old one, so
     * a new name never stands with an old UUID. The gear and the page are kept as they are.
     */
    Saved apply(StandData before, StandForm shown, boolean figure) {
        var style = before.style();
        if (look != shown.look()) style = style.withLook(look);
        if (hittable != shown.hittable()) style = style.withHittable(hittable);
        if (pose != shown.pose()) style = style.withPose(pose);
        if (!figure) return new Saved(before.withStyle(style), null, false);
        var who = before.who();
        var typedAccount = account.strip();
        if (typedAccount.startsWith(Credit.ACCOUNT_MARK)) typedAccount = typedAccount.substring(1).strip();
        var kept = account.equals(shown.account()) ? who.account() : typedAccount.isEmpty() ? null : typedAccount;
        var name = nickname.equals(shown.nickname()) ? who.name() : nickname.strip();
        var line = detail.equals(shown.detail()) ? before.detail() : detail.strip();
        boolean changed = !Objects.equals(kept, who.account());
        var person = new Credit(name, kept, changed ? null : who.id(), null, who.page());
        var problems = Figure.problems(person, line);
        if (!problems.isEmpty()) return new Saved(null, String.join("；", problems), false);
        return new Saved(before.withStyle(style).withWho(person).withDetail(line), null, changed && kept != null);
    }

    /**
     * The chat lines a plain right-click on a styled marker adds (design 6.2): who a custom figure shows and whether
     * that player was found ({@code identifies}: the server can tell; else the camp goes by the name), then the style
     * and, on a figure, its page.
     */
    static List<String> describe(StandData data, LobbyFunction function, boolean identifies) {
        var lines = new ArrayList<String>();
        if (function == LobbyFunction.FIGURE_SLOT) {
            var who = data.who();
            if (Figure.title(who).isEmpty()) lines.add("站谁：还没填 · 潜行右键标记设置");
            else {
                var shown = who.name().isEmpty() || who.account() == null || who.name().equals(who.account())
                        ? Figure.title(who) : who.name() + "（@" + who.account() + "）";
                String found = who.account() == null ? "没填游戏 ID，显示默认皮肤"
                        : who.id() != null ? "已找到这个玩家"
                        : identifies ? "还没找到这个玩家，发布时会再找" : "离线服按这个名字取正版皮肤";
                lines.add("站谁：" + shown + " · " + found);
            }
            if (!data.detail().isEmpty()) lines.add("说明行：" + data.detail());
        }
        lines.add("样式：" + style(data.style(), function));
        if (function == LobbyFunction.FIGURE_SLOT) lines.add("说明页面：" + StandPages.pageLine(data.who().page()));
        return lines;
    }

    /** {@code 只转头 · 可以击打 · 站立 · 2 件装备}; a pose that does not turn says the look does not apply. */
    static String style(StandStyle style, LobbyFunction function) {
        var look = style.pose().upright() ? style.look().displayName : "不转（" + style.pose().displayName + "时不看人）";
        int worn = worn(style, function);
        return look + " · " + (style.hittable() ? "可以击打" : "不能击打") + " · " + style.pose().displayName + " · "
                + (worn == 0 ? "没有装备" : worn + " 件装备");
    }

    /** How many slots the stand wears something in; an author's main hand holds their book whatever the style says. */
    static int worn(StandStyle style, LobbyFunction function) {
        int worn = 0;
        for (int i = 0; i < StandStyle.SLOTS; i++)
            if (style.gear().get(i) != null && (function == LobbyFunction.FIGURE_SLOT || i != StandStyle.MAIN_HAND)) worn++;
        return worn;
    }
}
