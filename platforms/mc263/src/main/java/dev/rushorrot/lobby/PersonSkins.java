package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.record.PlayerSkins;
import java.util.UUID;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * Which skin a person stand wears (design 自定义假人 2.1), the first there is of: the one the person logged in with
 * since the server started, the latest the server looked up, the one the pack recorded when it was published; else,
 * for a name a Mojang account could have, only the name, which a vanilla client resolves itself
 * ({@code ClientMannequin}, through its {@code PlayerSkinRenderCache}); else the default skin. A skin counts only when a
 * client can be sent it ({@link PlayerSkins#sendable}).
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

    static Shown choose(PlayerSkin seen, PlayerSkin fetched, PlayerSkin recorded, String account, boolean settled) {
        for (var skin : new PlayerSkin[] {seen, fetched, recorded}) {
            var sendable = PlayerSkins.sendable(skin);
            if (sendable != null) return new Shown.Skin(sendable);
        }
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
     * Who the server asks about for a person's skin (design 2.1): on an online server one with a Mojang UUID by it;
     * otherwise by player name, as written; null for nobody to ask. Only a version 4 UUID is Mojang's: a pack published
     * on an offline server carries the version 3 UUIDs vanilla derives from names there, which no session service knows.
     */
    record Key(UUID id, String account) {
        /** The version of the random UUIDs Mojang gives accounts. */
        static final int MOJANG_VERSION = 4;

        static Key of(Credit who, boolean onlineMode) {
            if (onlineMode && who.id() != null && who.id().version() == MOJANG_VERSION) return new Key(who.id(), null);
            return Credit.isPlayerName(who.account()) ? new Key(null, who.account()) : null;
        }
    }
}
