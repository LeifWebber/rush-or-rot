package dev.hardrush.lobby;

import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.record.PlayerSkins;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Where the camp's credit stands ({@link CreditBooths}) look up the latest skin of a credited player by UUID (design
 * 作者展位 3.2). Blocking, so only ever called off the server thread. The server's is {@link #vanilla}; a test puts its
 * own in {@link #override} so it never reaches Mojang.
 */
@FunctionalInterface
public interface CreditSkinLookup {
    /** {@code id}'s skin now, if the profile has one. May block and may throw: the caller treats a failure as none. */
    Optional<PlayerSkin> find(UUID id);

    /** Finds nothing, as on an offline server. */
    CreditSkinLookup NONE = id -> Optional.empty();

    /**
     * Vanilla's own lookup on an online-mode server: {@code ProfileResolver.fetchById}, which asks the session service
     * for the profile with its signed {@code textures}. An offline server has nobody to ask: {@link #NONE}.
     */
    static CreditSkinLookup vanilla(MinecraftServer server) {
        if (!server.usesAuthentication()) return NONE;
        var resolver = server.services().profileResolver();
        return id -> resolver.fetchById(id).map(PlayerSkins::of);
    }

    /** What the credit stands use; null for {@link #vanilla}. Tests only. */
    final class Holder {
        private static volatile CreditSkinLookup lookup;
        private Holder() {}
    }

    /** Replaces the lookup of every refresh started from now on; null restores {@link #vanilla}. Tests only. */
    static void override(CreditSkinLookup lookup) { Holder.lookup = lookup; }

    /** The lookup the credit stands on {@code server} use. */
    static CreditSkinLookup of(MinecraftServer server) {
        var overridden = Holder.lookup;
        return overridden != null ? overridden : vanilla(server);
    }
}
