package dev.hardrush.core.lobby.plan;

import dev.hardrush.core.round.PlayerSkin;
import java.util.Objects;
import java.util.UUID;

/**
 * One person a lobby pack credits (design 作者展位 2): {@code name} is what every screen shows, {@code account} the
 * player name the publish looks them up by, {@code id} the player it found and {@code skin} their skin when published.
 * Only {@code name} is required. Once {@code id} is known it is what finds the player; {@code account} is then only
 * shown in the publish book.
 */
public record Credit(String name, String account, UUID id, PlayerSkin skin) {
    /** Vanilla's longest player name. */
    public static final int MAX_ACCOUNT_LENGTH = 16;
    /** What separates a nickname from the player name in a credits line: {@code 小叶 @LeifWebber}. */
    public static final String ACCOUNT_MARK = "@";

    public Credit {
        Objects.requireNonNull(name);
        if (account != null && account.isEmpty()) account = null;
    }

    /** Someone known by one name only, as old packs and {@code lobby.json} credit people: the name is also the account when it can be one. */
    public static Credit named(String name) { return new Credit(name, accountOrNull(name), null, null); }

    /**
     * One line of the publish book's credits: {@code 昵称 @玩家名}, split at the last {@link #ACCOUNT_MARK}, whose
     * stripped rest counts as the player name when it is one ({@link #isAccount}); otherwise the whole line is both
     * the name and (when it can be one) the account. {@code line} should be stripped and not empty.
     */
    public static Credit parseLine(String line) {
        int at = line.lastIndexOf(ACCOUNT_MARK);
        if (at >= 0) {
            var account = line.substring(at + ACCOUNT_MARK.length()).strip();
            var name = line.substring(0, at).strip();
            if (isAccount(account)) return new Credit(name.isEmpty() ? account : name, account, null, null);
        }
        return named(line);
    }

    /** The line {@link #parseLine} reads back as this credit's name and account: the name alone when the account is the same or absent. */
    public String line() {
        return account == null || account.equals(name) ? name : name + " " + ACCOUNT_MARK + account;
    }

    /**
     * Whether {@code other} is written as the same {@link #line}, whoever they turned out to be: the same name and
     * account, an account the same as the name counting as none.
     */
    public boolean sameLine(Credit other) { return line().equals(other.line()); }

    public Credit withIdentity(UUID id, PlayerSkin skin) { return new Credit(name, account, id, skin); }

    /** What {@link PackManifest#problems} accepts as an account: not blank, no whitespace, at most {@link #MAX_ACCOUNT_LENGTH} characters. */
    public static boolean isAccount(String account) {
        return account != null && !account.isEmpty() && account.length() <= MAX_ACCOUNT_LENGTH && account.codePoints().noneMatch(Character::isWhitespace);
    }

    /**
     * Whether a name service could know {@code account}: vanilla's {@code StringUtil.isValidPlayerName}, at most 16
     * characters, each printable ASCII other than space.
     */
    public static boolean isPlayerName(String account) {
        return account != null && !account.isEmpty() && account.length() <= MAX_ACCOUNT_LENGTH && account.chars().allMatch(c -> c > 32 && c < 127);
    }

    private static String accountOrNull(String name) { return isAccount(name) ? name : null; }
}
