package dev.rushorrot.record;

import static org.junit.jupiter.api.Assertions.*;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A skin is read from the authenticated profile and drawn again as a resolved profile, or is none. */
class PlayerSkinsTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static GameProfile profile(Property... textures) {
        var properties = ImmutableMultimap.<String, Property>builder();
        for (var property : textures) properties.put(property.name(), property);
        return new GameProfile(UUID.randomUUID(), "Alice", new PropertyMap(properties.build()));
    }

    @Test void readsTheTexturesProperty() {
        assertEquals(new PlayerSkin("c2tpbg==", "c2ln"), PlayerSkins.of(profile(new Property("textures", "c2tpbg==", "c2ln"))));
        assertEquals(new PlayerSkin("c2tpbg==", null), PlayerSkins.of(profile(new Property("textures", "c2tpbg=="))));
        assertNull(PlayerSkins.of(profile()), "An offline profile has none");
        assertNull(PlayerSkins.of(profile(new Property("textures", ""))), "An empty one is none");
        assertNull(PlayerSkins.of(profile(new Property("textures", "x".repeat(PlayerSkin.MAX_BYTES + 1)))), "Nor a runaway one");
    }

    @Test void drawsAResolvedProfile() {
        var id = UUID.randomUUID();
        var shown = PlayerSkins.profile(id, "AVeryLongPlayerName", new PlayerSkin("c2tpbg==", "c2ln")).partialProfile();
        assertEquals(id, shown.id());
        assertEquals("AVeryLongPlayerN", shown.name(), "Cut to what the component carries");
        var textures = shown.properties().get("textures").iterator().next();
        assertEquals("c2tpbg==", textures.value());
        assertEquals("c2ln", textures.signature());
        assertTrue(PlayerSkins.profile(id, "Bob", null).partialProfile().properties().get("textures").isEmpty(),
                "No skin leaves the default one of the UUID");
        assertEquals("", PlayerSkins.profile(id, "离线 玩家", null).partialProfile().name(),
                "A name the profile codec refuses is left out rather than failing the packet");
    }

    @Test void jsonRoundTripsAndRejectsTheRest() {
        for (var skin : new PlayerSkin[]{new PlayerSkin("c2tpbg==", "c2ln"), new PlayerSkin("c2tpbg==", null)}) {
            assertEquals(skin, PlayerSkins.fromJson(PlayerSkins.json(skin)));
        }
        assertEquals("{\"value\":\"c2tpbg==\",\"signature\":\"c2ln\"}", PlayerSkins.json(new PlayerSkin("c2tpbg==", "c2ln")),
                "The form trophy heads already keep");
        for (var broken : new String[]{null, "", "not json {", "{\"translate\":5}", "[]", "\"", "{\"value\":\"\"}"}) {
            assertNull(PlayerSkins.fromJson(broken), "Unreadable: " + broken);
        }
    }

    @Test void onlySkinsAClientCanBeSentAreKept() {
        var signed = new dev.rushorrot.core.round.PlayerSkin("dGV4", "s".repeat(PlayerSkins.MAX_SIGNATURE));
        assertSame(signed, PlayerSkins.sendable(signed), "a signature of 1024 units travels");
        assertNull(PlayerSkins.sendable(new dev.rushorrot.core.round.PlayerSkin("dGV4", "s".repeat(PlayerSkins.MAX_SIGNATURE + 1))),
                "a longer one would fail the whole packet: no skin");
        var unsigned = new dev.rushorrot.core.round.PlayerSkin("v".repeat(dev.rushorrot.core.round.PlayerSkin.MAX_BYTES), null);
        assertSame(unsigned, PlayerSkins.sendable(unsigned), "any value PlayerSkin takes is within the value's 32767");
        assertNull(PlayerSkins.sendable(null));
    }
}
