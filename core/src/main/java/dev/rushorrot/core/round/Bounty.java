package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Bounty stars: each human life's threat read against fixed thresholds that follow the speedrun's stages, so a
 * human is only five stars when actually far along, however the others fare. Stars set the damage weight monsters
 * earn coins at, and how hard the human is pressed ({@code HuntPressure}). Only the top bounty is relative.
 * An administrator may lock a life's stars ({@link HumanThreat#lockedStars()}); every reader of stars goes through
 * {@link #stars(RulesConfig, Participant)} or the standings, so a lock reaches all of them. A human's threat is what its
 * life earned plus a bonus for the fate totems it holds ({@link #totemThreat}), read from its totem balance: the bonus is
 * never scored into the life, so it follows the balance up and down.
 * See docs/plan/悬赏分档与追猎强度.md.
 */
public final class Bounty {
    public static final String KILL_POINTS = "bounty.killPoints";
    public static final String STAR2_THREAT = "bounty.star2Threat";
    public static final String STAR3_THREAT = "bounty.star3Threat";
    public static final String STAR4_THREAT = "bounty.star4Threat";
    public static final String STAR5_THREAT = "bounty.star5Threat";
    public static final String STAR2_MULTIPLIER = "bounty.star2Multiplier";
    public static final String STAR3_MULTIPLIER = "bounty.star3Multiplier";
    public static final String STAR4_MULTIPLIER = "bounty.star4Multiplier";
    public static final String STAR5_MULTIPLIER = "bounty.star5Multiplier";
    /** The whole bonus a human holding one, two, or three and more fate totems carries (docs/plan/命运图腾与下界要塞.md 2). */
    public static final String TOTEM_THREAT1 = "bounty.totemThreat1";
    public static final String TOTEM_THREAT2 = "bounty.totemThreat2";
    public static final String TOTEM_THREAT3 = "bounty.totemThreat3";
    public static final int MAX_STARS = 5;
    /** The top bounty needs at least this many stars: a leader of humans still in the stone age is no prize. */
    public static final int LEADER_MIN_STARS = 3;

    /**
     * Native advancements that mark real speedrun progress, weighted by how far along the run they put a
     * human. Every other advancement scores nothing.
     */
    public static final Map<String, Integer> MILESTONES = Map.ofEntries(
            Map.entry("minecraft:story/mine_stone", 1),
            Map.entry("minecraft:story/upgrade_tools", 1),
            Map.entry("minecraft:story/deflect_arrow", 1),
            Map.entry("minecraft:story/smelt_iron", 2),
            Map.entry("minecraft:story/obtain_armor", 2),
            Map.entry("minecraft:story/iron_tools", 2),
            Map.entry("minecraft:story/lava_bucket", 2),
            Map.entry("minecraft:story/form_obsidian", 2),
            Map.entry("minecraft:story/enchant_item", 3),
            Map.entry("minecraft:nether/brew_potion", 3),
            Map.entry("minecraft:story/mine_diamond", 4),
            Map.entry("minecraft:nether/find_fortress", 4),
            Map.entry("minecraft:story/enter_the_nether", 5),
            Map.entry("minecraft:story/shiny_gear", 6),
            Map.entry("minecraft:nether/obtain_blaze_rod", 6),
            Map.entry("minecraft:story/follow_ender_eye", 8),
            Map.entry("minecraft:story/enter_the_end", 10));

    /** A human's place on the bounty board: stars, and whether it is (one of) the top bounty. */
    public record Standing(int threat, int stars, boolean leader) {
        public static final Standing NONE = new Standing(0, 1, false);
    }

    private Bounty() {}

    /**
     * The current life's threat: what it earned plus its totem bonus ({@link #totemThreat}); zero for anyone who is not
     * an active human.
     */
    public static int threat(RulesConfig rules, Participant player) {
        if (player.role() != ParticipantRole.HUMAN_ACTIVE) return 0;
        return (int) Math.min(Integer.MAX_VALUE, (long) earnedThreat(rules, player) + totemThreat(rules, player.revivalCharges()));
    }

    /** What the current life scored by its kills and milestones, without the totem bonus; zero for anyone but an active human. */
    public static int earnedThreat(RulesConfig rules, Participant player) {
        if (player.role() != ParticipantRole.HUMAN_ACTIVE) return 0;
        var life = player.threat().forLife(player.lifeSequence());
        long points = (long) life.monsterKills() * rules.intValue(KILL_POINTS) + life.humanKillPoints();
        for (String milestone : life.milestones()) points += MILESTONES.get(milestone);
        return (int) Math.min(Integer.MAX_VALUE, points);
    }

    /**
     * The threat a human holding {@code charges} fate totems carries on top of what it earned: nothing without one, then
     * the configured whole bonus for one, two, or three and more.
     */
    public static int totemThreat(RulesConfig rules, int charges) {
        if (charges < 0) throw new IllegalArgumentException("Invalid totem count");
        return switch (charges) {
            case 0 -> 0;
            case 1 -> rules.intValue(TOTEM_THREAT1);
            case 2 -> rules.intValue(TOTEM_THREAT2);
            default -> rules.intValue(TOTEM_THREAT3);
        };
    }

    /**
     * Every active human's standing. Stars are absolute, or locked by an administrator; the top bounty is the
     * highest (stars, threat) among online humans, ties included, once it reaches {@link #LEADER_MIN_STARS}. Without
     * locks that is simply the highest threat, stars rising with threat; a lock ranks by the stars it shows. An absent
     * human can be neither hunted nor shown, so it never takes the top.
     */
    public static Map<UUID, Standing> standings(RulesConfig rules, Map<UUID, Participant> participants) {
        var standings = new LinkedHashMap<UUID, Standing>();
        for (var p : participants.values()) {
            if (p.role() != ParticipantRole.HUMAN_ACTIVE) continue;
            int threat = threat(rules, p);
            standings.put(p.id(), new Standing(threat, stars(rules, p), false));
        }
        var top = standings.entrySet().stream().filter(e -> participants.get(e.getKey()).online())
                .map(Map.Entry::getValue).max(RANK).orElse(null);
        if (top == null || top.stars() < LEADER_MIN_STARS) return standings;
        standings.replaceAll((id, s) -> participants.get(id).online() && RANK.compare(s, top) == 0
                ? new Standing(s.threat(), s.stars(), true) : s);
        return standings;
    }

    private static final Comparator<Standing> RANK =
            Comparator.comparingInt(Standing::stars).thenComparingInt(Standing::threat);

    public static Standing standing(RulesConfig rules, Map<UUID, Participant> participants, UUID player) {
        return standings(rules, participants).getOrDefault(player, Standing.NONE);
    }

    /** A participant's stars: its life's lock, or what its threat reaches. One star for anyone not an active human. */
    public static int stars(RulesConfig rules, Participant player) {
        return starsHolding(rules, player, player.revivalCharges());
    }

    /**
     * The stars {@code player} would show holding {@code charges} fate totems instead of its balance: a lock still wins.
     * Read against the count last seen, it tells a change of stars the totems alone made from one the life scored.
     */
    public static int starsHolding(RulesConfig rules, Participant player, int charges) {
        if (player.role() != ParticipantRole.HUMAN_ACTIVE) return 1;
        var life = player.threat().forLife(player.lifeSequence());
        return life.locked() ? life.lockedStars()
                : stars(rules, (long) earnedThreat(rules, player) + totemThreat(rules, charges));
    }

    /** Stars for a threat value. */
    public static int stars(RulesConfig rules, long threat) {
        if (threat >= rules.intValue(STAR5_THREAT)) return 5;
        if (threat >= rules.intValue(STAR4_THREAT)) return 4;
        if (threat >= rules.intValue(STAR3_THREAT)) return 3;
        if (threat >= rules.intValue(STAR2_THREAT)) return 2;
        return 1;
    }

    /** Damage weight in permille for a star count; one star pays the plain rate. */
    public static int permille(RulesConfig rules, int stars) {
        if (stars < 1 || stars > MAX_STARS) throw new IllegalArgumentException("Invalid bounty stars");
        if (stars == 1) return 1000;
        String key = switch (stars) {
            case 2 -> STAR2_MULTIPLIER; case 3 -> STAR3_MULTIPLIER; case 4 -> STAR4_MULTIPLIER; default -> STAR5_MULTIPLIER;
        };
        return (int) Math.round(rules.value(key) * 1000);
    }

    /** The highest weight any hit may carry in this round. */
    public static int maxPermille(RulesConfig rules) { return permille(rules, MAX_STARS); }

    /** Player-facing stars such as ★★★☆☆. */
    public static String starText(int stars) {
        if (stars < 1 || stars > MAX_STARS) throw new IllegalArgumentException("Invalid bounty stars");
        return "★".repeat(stars) + "☆".repeat(MAX_STARS - stars);
    }
}
