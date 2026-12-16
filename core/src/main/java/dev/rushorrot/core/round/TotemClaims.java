package dev.rushorrot.core.round;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Who a committed event handed a fate totem to, and whose it was (docs/plan/命运图腾与下界要塞.md 4「夺得与拾取」): the
 * facts behind the whole-server line in gold. Only three events hand one over. A {@code TOTEM_PICKUP} takes the one
 * registered totem that leaves the registry; a {@code DEATH_BATCH} or a {@code TOTEM_SAVE} pays a qualifying monster
 * directly, as the engine recorded per struck life ({@link RoundTransition#totemReleases}), never guessed from balances.
 * Nothing else does: the witch's trade, an administrator's grant, a balance kept through a death, the altar, a void save,
 * a settlement, a repeated commit. A commit that settles the round names nobody either: the totem goes with the round.
 */
public final class TotemClaims {
    /** The totems' looting and luck stop growing here (one level per totem). */
    public static final int MAX_LEVEL = 3;
    private static final String[] ROMAN = {"I", "II", "III"};

    private TotemClaims() {}

    /** How the totem came to its new holder; judged by identity alone. */
    public enum Kind {
        /** 夺得: the killer of the drop's record took it, or a monster was paid it for a kill or a forced-out totem. */
        SEIZED,
        /** 捡到: anyone else took it, from an unclaimed drop too. */
        FOUND,
        /** 捡回: its owner took it back, in a later life or as a monster. */
        RECLAIMED
    }

    /**
     * One totem handed over.
     *
     * @param gainer who holds it now
     * @param monster whether the gainer was a monster when it gained it, else a human
     * @param owner whose life released it: the drop's victim, or the struck human
     */
    public record Claim(UUID gainer, boolean monster, UUID owner, Kind kind) {
        public Claim {
            Objects.requireNonNull(gainer); Objects.requireNonNull(owner); Objects.requireNonNull(kind);
        }
    }

    /**
     * The claims of one committed {@code eventType} from {@code before} to {@code after}, in the order they happened;
     * {@code releases} is the transition's {@link RoundTransition#totemReleases}.
     */
    public static List<Claim> of(String eventType, RoundSnapshot before, RoundSnapshot after,
                                 Map<UUID, TotemDrop.Release> releases) {
        Objects.requireNonNull(eventType); Objects.requireNonNull(before); Objects.requireNonNull(after);
        Objects.requireNonNull(releases);
        if (!before.roundId().equals(after.roundId()) || before.equals(after) || after.result() != null) return List.of();
        return switch (eventType) {
            case "TOTEM_PICKUP" -> pickup(before, after);
            case "DEATH_BATCH", "TOTEM_SAVE" -> {
                var claims = new ArrayList<Claim>();
                releases.forEach((victim, release) -> {
                    if (release instanceof TotemDrop.Release.ToMonster(UUID monster))
                        claims.add(new Claim(monster, true, victim, Kind.SEIZED));
                });
                yield List.copyOf(claims);
            }
            default -> List.of();
        };
    }

    /** The one registered totem that left the registry, and the one participant whose balance rose for it. */
    private static List<Claim> pickup(RoundSnapshot before, RoundSnapshot after) {
        var taken = before.looseTotems().entrySet().stream()
                .filter(entry -> !after.looseTotems().containsKey(entry.getKey())).map(Map.Entry::getValue).toList();
        var takers = after.participants().values().stream().filter(p -> {
            var old = before.participants().get(p.id());
            return old != null && p.revivalCharges() > old.revivalCharges();
        }).toList();
        if (taken.size() != 1 || takers.size() != 1) return List.of();
        LooseTotem totem = taken.getFirst();
        Participant taker = before.participants().get(takers.getFirst().id());
        Kind kind = totem.killer().filter(taker.id()::equals).isPresent() ? Kind.SEIZED
                : taker.id().equals(totem.victim()) ? Kind.RECLAIMED : Kind.FOUND;
        return List.of(new Claim(taker.id(), taker.role().isMonster(), totem.victim(), kind));
    }

    /**
     * The whole-server line for {@code claim}, plain text: the outlet draws it bold gold. {@code gainer} and {@code
     * owner} are the players' names.
     */
    public static String line(Claim claim, String gainer, String owner) {
        String who = "✦ " + (claim.monster() ? "怪物 " : "人类 ") + gainer;
        return switch (claim.kind()) {
            case SEIZED -> who + " 夺得了 " + owner + " 的" + TotemText.NAME + "！";
            case FOUND -> who + " 捡到了 " + owner + " 留下的" + TotemText.NAME + "！";
            case RECLAIMED -> who + " 捡回了自己留下的" + TotemText.NAME + "！";
        };
    }

    /** The looting and luck level {@code charges} totems give: one per totem, up to {@link #MAX_LEVEL}. */
    public static int level(int charges) { return Math.clamp(charges, 0, MAX_LEVEL); }

    /**
     * What a human who just took a totem is told (docs/plan/命运图腾与下界要塞.md 4「物品说明和个人提示」): the looting and
     * luck its {@code charges} now give, and the bounty when the gain raised it from {@code starsBefore} to {@code
     * starsAfter}. The rise the totems made is told here alone. Markup; {@code charges} is at least one.
     */
    public static String gainHint(int charges, int starsBefore, int starsAfter) {
        return gainHint(charges, starsBefore, starsAfter, false);
    }

    /**
     * {@link #gainHint(int, int, int)}, told when the same gain also made the human the top bounty ({@code topBounty}):
     * the bounty's part then says so with the stars it has, risen or not, so the top bounty's own line need not follow
     * and push this one off the action bar.
     */
    public static String gainHint(int charges, int starsBefore, int starsAfter, boolean topBounty) {
        if (charges < 1) throw new IllegalArgumentException("A gain leaves at least one totem");
        String level = ROMAN[level(charges) - 1];
        String hint = "抢夺 **" + level + "** · 幸运 **" + level + "**";
        if (topBounty) return hint + " · 成为**头号悬赏** **" + Bounty.starText(starsAfter) + "**";
        return starsAfter > starsBefore ? hint + " · 悬赏升至 **" + Bounty.starText(starsAfter) + "**" : hint;
    }
}
