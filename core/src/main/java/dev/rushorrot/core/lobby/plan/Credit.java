package dev.rushorrot.core.lobby.plan;

import dev.rushorrot.core.round.PlayerSkin;
import java.util.Objects;
import java.util.UUID;

/**
 * One person a lobby pack credits (design 作者展位 2): {@code name} is what every screen shows, {@code account} the
 * player name the publish looks them up by, {@code id} the player it found and {@code skin} their skin when published.
 * Only {@code name} is required. Once {@code id} is known it is what finds the player; {@code account} is then only
 * shown where the credits are edited. {@code page} is what right-clicking their stand adds below the lobby's
 * introduction (design 自定义假人 4); it goes with the person, so editing their name or moving them keeps it. A
 * {@link Figure} is a credit too: there an empty {@code name} means no nickname was given.
 */
public record Credit(String name, String account, UUID id, PlayerSkin skin, PersonPage page) {
    /** Vanilla's longest player name. */
    public static final int MAX_ACCOUNT_LENGTH = 16;
    /** What separates a nickname from the player name where both are shown on one line: {@code 小叶 @LeifWebber}. */
    public static final String ACCOUNT_MARK = "@";

    public Credit {
        Objects.requireNonNull(name);
        if (account != null && account.isEmpty()) account = null;
        if (page == null) page = PersonPage.EMPTY;
    }

    /** Somebody without a page of their own. */
    public Credit(String name, String account, UUID id, PlayerSkin skin) { this(name, account, id, skin, PersonPage.EMPTY); }

    /** Someone known by one name only, as old packs and {@code lobby.json} credit people: the name is also the account when it can be one. */
    public static Credit named(String name) { return new Credit(name, accountOrNull(name), null, null); }

    /** This credit's name and account on one line: the name alone when the account is the same or absent. */
    public String line() {
        var shown = shownAccount();
        return shown == null ? name : name + " " + ACCOUNT_MARK + shown;
    }

    /** The account {@link #line} shows beside the name: none when it is the same as the name. */
    private String shownAccount() { return account == null || account.equals(name) ? null : account; }

    /**
     * Whether {@code other} is written as the same {@link #line}, whoever they turned out to be: the same name and
     * account, an account the same as the name counting as none. Their pages do not matter. Name and account are
     * compared each on its own, not the line they make: a nickname typed as {@code 小叶 @Leaf} reads like the nickname
     * 小叶 with the account Leaf, and is somebody else.
     */
    public boolean sameLine(Credit other) { return name.equals(other.name) && Objects.equals(shownAccount(), other.shownAccount()); }

    /** Line and page unchanged, found to be {@code id} with {@code skin}. */
    public Credit withIdentity(UUID id, PlayerSkin skin) { return new Credit(name, account, id, skin, page); }

    public Credit withPage(PersonPage page) { return new Credit(name, account, id, skin, page); }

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
