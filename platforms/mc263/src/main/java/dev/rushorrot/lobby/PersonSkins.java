package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.PlayerSkins;
import java.util.UUID;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * Which skin a person stand wears (design 自定义假人 2.1), the first there is of:
 * <ol>
 *     <li>while the person is online, the skin they logged in with;</li>
 *     <li>otherwise the newer of the skin they last logged in with and the one the server last looked up, each dated by
 *     the server tick it was had, so a skin changed while they were away shows once a lookup finds it, and one changed
 *     and shown off at a login since the last lookup is not taken back by an older answer;</li>
 *     <li>the one the pack recorded when it was published;</li>
 *     <li>for a name a Mojang account could have, only the name, which a vanilla client resolves itself
 *     ({@code ClientMannequin}, through its {@code PlayerSkinRenderCache});</li>
 *     <li>the default skin.</li>
 * </ol>
 * A skin counts only when a client can be sent it ({@link PlayerSkins#sendable}).
 *
 * <p>The client is handed the name only once the server's own lookup of that person has answered at least once
 * ({@code settled}): while it is on its way the statue shows the default skin, so a skin found is put on with one
 * rebuild rather than the client resolving the name and the statue then being rebuilt with the skin found.
 */
final class PersonSkins {
    private PersonSkins() {}

    /** What a statue shows: a skin, a name for the client to resolve, or the default skin. */
    sealed interface Shown {
        record Skin(PlayerSkin skin) implements Shown {}
        record ByName(String account) implements Shown {}
        record Default() implements Shown {}
    }

    static final Shown DEFAULT = new Shown.Default();

    /** A skin and the server tick it was had at. */
    record Dated(PlayerSkin skin, int at) {}

    /**
     * What a statue shows: {@code login} is the skin its person last logged in with ({@code onlineNow} while they still
     * are), {@code fetched} the one last looked up, {@code recorded} the pack's; any may be null.
     */
    static Shown choose(Dated login, boolean onlineNow, Dated fetched, PlayerSkin recorded, String account, boolean settled) {
        var own = login == null ? null : PlayerSkins.sendable(login.skin());
        if (onlineNow && own != null) return new Shown.Skin(own);
        var found = fetched == null ? null : PlayerSkins.sendable(fetched.skin());
        // Ties go to the login: the server saw that skin itself.
        boolean foundNewer = found != null && (own == null || fetched.at() > login.at());
        for (var skin : new PlayerSkin[] {foundNewer ? found : own, foundNewer ? own : found, PlayerSkins.sendable(recorded)})
            if (skin != null) return new Shown.Skin(skin);
        return settled && Credit.isPlayerName(account) ? new Shown.ByName(account) : DEFAULT;
    }

    /**
     * The profile a statue is sent for {@code shown}: resolved with the skin, or without one for the default skin
     * vanilla derives from {@code id}; unresolved by name for the client to look up.
     */
    static ResolvableProfile profile(Shown shown, UUID id, String name) {
        return switch (shown) {
            case Shown.Skin skin -> PlayerSkins.profile(id, name, skin.skin());
            case Shown.ByName byName -> ResolvableProfile.createUnresolved(byName.account());
            case Shown.Default ignored -> PlayerSkins.profile(id, name, null);
        };
    }

    /**
     * The UUID of the profile a statue of {@code who} on {@code point} is sent: theirs when stored, else one derived from
     * the name, so the default skin vanilla derives from it stays the same. Only ever a profile's id beside the skin
     * sent with it, never asked about, so any UUID will do.
     */
    static UUID shownId(Credit who, dev.rushorrot.core.lobby.plan.Point point) {
        if (who.id() != null) return who.id();
        var named = !who.name().isEmpty() ? who.name() : who.account() != null ? who.account() : "figure@" + point;
        return UUID.nameUUIDFromBytes(("ror-credit:" + named).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** The name of the profile a statue of {@code who} is sent: the player name, else the nickname. */
    static String profileName(Credit who) { return who.account() != null ? who.account() : who.name(); }

    /**
     * Who the server asks about for a person's skin (design 2.1): on an online server one with a Mojang UUID by it
     * ({@link ProfileLookup#isMojangId}); otherwise by player name, as written; null for nobody to ask.
     */
    record Key(UUID id, String account) {
        static Key of(Credit who, boolean onlineMode) {
            if (onlineMode && ProfileLookup.isMojangId(who.id())) return new Key(who.id(), null);
            return Credit.isPlayerName(who.account()) ? new Key(null, who.account()) : null;
        }
    }

    /**
     * Who a person stand's person is, and who the lookups ask about for them. On an online server the person is a
     * Mojang UUID once one is known: the pack's, one a lookup by name found, or the one they logged in with. Only a
     * {@link ProfileLookup#isMojangId Mojang UUID} counts, so a pack published on an offline server, whose UUIDs no
     * session service knows and no player here logs in with, still goes by the name. Once a UUID is known the lookups
     * ask by it too: a name can pass to another account, a UUID cannot. On an offline server the person is always their
     * player name, whatever UUID a lookup found for the skin.
     */
    static final class Identity {
        private final boolean onlineMode;
        /** Who the lookups ask about; null for nobody. */
        private Key key;
        /** The person on an online server once known; never on an offline one. */
        private UUID id;

        Identity(Credit who, boolean onlineMode) {
            this.onlineMode = onlineMode;
            key = Key.of(who, onlineMode);
            id = onlineMode && ProfileLookup.isMojangId(who.id()) ? who.id() : null;
        }

        Key key() { return key; }
        UUID id() { return id; }

        /**
         * The person turned out to be {@code found}, by a lookup or a login. On an online server a Mojang UUID becomes
         * who they are, and a lookup by name moves on to asking by it, carrying over what {@code lookups} had so the
         * statue keeps its skin meanwhile.
         */
        void learn(UUID found, PersonLookups lookups) {
            if (!onlineMode || !ProfileLookup.isMojangId(found)) return;
            id = found;
            if (key == null || found.equals(key.id())) return;
            var byId = new Key(found, null);
            lookups.adopt(key, byId);
            key = byId;
        }
    }
}
