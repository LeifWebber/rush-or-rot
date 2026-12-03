package dev.hardrush.core.record;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What the camp's podium (颁奖台) shows: the reigning champion, dressed as they were at the blow that won it.
 *
 * @param look how the first dragon's killer looked at that blow, as recorded for the champion's round; an
 *             administrator's correction can name a champion who did not land it, and then the look is not theirs
 */
public record ChampionStand(Champion champion, Optional<FinisherLook> look) {
    /** Index of the main hand in {@link #wear()}. */
    public static final int MAIN_HAND = 4;

    public ChampionStand {
        Objects.requireNonNull(champion); Objects.requireNonNull(look);
    }

    /** Whether the recorded look is the champion's own, so the model may wear it. */
    public boolean dressed() { return dressed(champion.playerId(), look); }

    private static boolean dressed(UUID wearer, Optional<FinisherLook> look) {
        return look.map(value -> value.playerId().equals(wearer)).orElse(false);
    }

    /**
     * The item texts the model wears, in {@link FinisherLook}'s slot order (head, chest, legs, feet, main hand, off
     * hand); an empty slot is {@code null}. The main hand holds the item the winning blow came from, when known. All
     * empty unless {@link #dressed()}: someone else's gear on the champion would be a lie.
     */
    public List<String> wear() { return wear(champion.playerId(), look); }

    /**
     * What {@code wearer} wears as the winner of a round whose blow looked like {@code look}: {@link #wear()} for anyone
     * shown as a round's winner, champion or not (the camp's archive dresses every round's winner this way).
     */
    public static List<String> wear(UUID wearer, Optional<FinisherLook> look) {
        Objects.requireNonNull(wearer); Objects.requireNonNull(look);
        var slots = new ArrayList<String>(Collections.nCopies(FinisherLook.SLOTS, null));
        if (!dressed(wearer, look)) return Collections.unmodifiableList(slots);
        var value = look.orElseThrow();
        for (int i = 0; i < FinisherLook.SLOTS; i++) slots.set(i, value.equipment().get(i));
        if (value.killItem() != null) slots.set(MAIN_HAND, value.killItem());
        return Collections.unmodifiableList(slots);
    }

    /**
     * The line under the model's name: round and time, then whether the time is in doubt and how many rounds the
     * title has held since, e.g. {@code 第 42 轮 · 0:37:12.084 · 已守擂 2 轮}.
     */
    public String subtitle() {
        var round = champion.round();
        return "第 " + round.sequence() + " 轮 · " + RaceTime.format(round.challengeMillis())
                + (round.timingUncertain() ? "（计时存疑）" : "")
                + (champion.defenses() > 0 ? " · 已守擂 " + champion.defenses() + " 轮" : "");
    }

    /** What aiming at the model says a right click does. */
    public String cardHint() {
        return "右键查看第 " + champion.round().sequence() + " 轮成绩卡";
    }
}
