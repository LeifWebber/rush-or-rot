package dev.rushorrot.core.lobby;

import dev.rushorrot.core.round.Deed;
import dev.rushorrot.core.round.Deeds;
import dev.rushorrot.core.round.ShopOffer;
import java.util.List;
import java.util.Optional;

/**
 * The wandering trader's shelf wording (docs/plan/复生补给解锁与商人对话.md 1.4), in the platform's notice markup:
 * {@code **…**} is the emphasis {@code Notices.key} gives. Every sentence was confirmed line by line by the requirement
 * owner.
 */
public final class TraderShelfText {
    private TraderShelfText() {}

    // to ai: 修改这一块需要明确取得用户的同意
    public static final String COMPASS_NETHER = "在下界指向你到过的**下界要塞**";
    public static final String COMPASS_NETHER_UNKNOWN = "下界：还没到过下界要塞";
    public static final String COMPASS_OVERWORLD = "在主世界指向你到过的**要塞**";
    public static final String COMPASS_OVERWORLD_UNKNOWN = "主世界：还没到过要塞";
    public static final String BELL = "会有什么作用呢？";
    public static final String BLESSING = "复生后，获得更长时间的图腾之力庇护";
    public static final String BONUS_CHEST = "复生后身边会有一个原版奖励箱";
    /** Why a fully bought longer blessing is struck out. */
    public static final String BLESSING_FULL = "庇护之力已到达最长时间";
    /** Why every supply is struck out for a buyer without a revival totem. */
    public static final String NO_TOTEM = "拿到复生图腾后才能买";
    private static final String COMPASS_UNLOCK = "到过下界要塞或要塞后解锁";
    // Deliberately never lists which of the ways counts (docs/plan/复生补给解锁与商人对话.md 11).
    private static final String NETHER_UNLOCK = "更充分的探索下界后解锁";
    private static final String PIGLIN_UNLOCK = "和猪灵交易过后解锁";
    private static final String BLAZE_UNLOCK = "亲手击杀过烈焰人后解锁";

    private static String advancementUnlock(String title) { return "达成过进度「" + title + "」后解锁"; }

    private static String craftedUnlock(String item) { return "合成过" + item + "后解锁（和村民换到的也算）"; }

    /**
     * The explanation lines under a revival supply's name; only the compass, the bell, the longer blessing (whose
     * clock line the platform adds below this one) and the bonus chest have any. The compass says for each dimension
     * whether {@code deeds} hold a target there.
     */
    public static List<String> explanation(ShopOffer offer, Deeds deeds) {
        return switch (offer) {
            case STRONGHOLD_COMPASS -> List.of(deeds.has(Deed.NETHER_FORTRESS) ? COMPASS_NETHER : COMPASS_NETHER_UNKNOWN,
                    deeds.has(Deed.STRONGHOLD) ? COMPASS_OVERWORLD : COMPASS_OVERWORLD_UNKNOWN);
            case BELL -> List.of(BELL);
            case LONGER_BLESSING -> List.of(BLESSING);
            case BONUS_CHEST -> List.of(BONUS_CHEST);
            default -> List.of();
        };
    }

    /** The line naming what unlocks {@code offer}; empty for an unconditional one. */
    public static Optional<String> unlock(ShopOffer offer) {
        var by = offer.unlockedBy();
        if (by.isEmpty()) return Optional.empty();
        if (by.size() > 1) {
            if (by.equals(ShopOffer.STRONGHOLD_COMPASS.unlockedBy())) return Optional.of(COMPASS_UNLOCK);
            throw new IllegalArgumentException("No wording for " + offer + "'s unlock: " + by);
        }
        var deed = by.iterator().next();
        return Optional.of(switch (deed.kind()) {
            case ADVANCEMENT -> advancementUnlock(deed.title());
            case CRAFTED -> craftedUnlock(deed.title());
            case PLACE -> COMPASS_UNLOCK;
            case OTHER -> switch (deed) {
                case NETHER_EXPLORED -> NETHER_UNLOCK;
                case PIGLIN_BARTER -> PIGLIN_UNLOCK;
                case BLAZE_SLAIN -> BLAZE_UNLOCK;
                default -> throw new IllegalArgumentException("No wording for " + deed);
            };
        });
    }
}
