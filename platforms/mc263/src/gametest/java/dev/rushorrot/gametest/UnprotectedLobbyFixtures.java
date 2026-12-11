package dev.rushorrot.gametest;

import dev.rushorrot.protection.ProtectionRuntime;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

/** Explicit test-artifact scope: legacy fixtures build/damage the lobby itself. */
public final class UnprotectedLobbyFixtures implements ModInitializer {
    @Override public void onInitialize() {
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            if (Boolean.getBoolean(TestProperties.PARTICIPATION_EXIT)) return;
            if (Boolean.getBoolean(TestProperties.ADMIN_SPECTATOR)) return;
            if (Boolean.getBoolean(TestProperties.PERSONAL_HUNT) || Boolean.getBoolean(TestProperties.LOBBY_FOUNDATION) || Boolean.getBoolean(TestProperties.IDENTITY_RUNTIME) || Boolean.getBoolean(TestProperties.LOBBY_RUNTIME)
                    || Boolean.getBoolean(TestProperties.WORKSHOP) || Boolean.getBoolean(TestProperties.CAMP_HONOUR)
                    || Boolean.getBoolean(TestProperties.CAMP_HONOUR_DISPLAY) || Boolean.getBoolean(TestProperties.CAMP_SEATS) || Boolean.getBoolean(TestProperties.ASSEMBLY_SEATS)
                    || Boolean.getBoolean(TestProperties.ALTAR_SEATS)) return;
            // A test holding its own protection binding across ticks keeps it.
            if (RuntimeFixtures.holdsProtection(server)) return;
            // The dedicated lobby runtime and camp honour tests retain the production binding. Native protection
            // fixtures install their own protected levels; unmanaged fixtures do not participate in the protected lobby lifecycle.
            ProtectionRuntime.configure(server, level -> false);
        });
    }
}
