package dev.rushorrot.record;

import com.google.common.collect.ImmutableMultimap;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringUtil;
import net.minecraft.world.item.component.ResolvableProfile;
import org.apache.commons.lang3.StringUtils;

/**
 * A player's skin as the round keeps it: read from the profile the server authenticated, and drawn again as a vanilla
 * profile (a player head, a dialog's head) that every client renders without a lookup.
 */
public final class PlayerSkins {
    /** The profile property that carries the skin. */
    private static final String TEXTURES = "textures";
    /** The longest name a profile component can carry to the client. */
    private static final int MAX_PROFILE_NAME = 16;

    private PlayerSkins() {}

    /** The longest signature a profile property carries to a client ({@code ByteBufCodecs.GAME_PROFILE_PROPERTIES}). */
    public static final int MAX_SIGNATURE = 1024;

    /**
     * {@code skin} when the network can carry it to a client, otherwise none (the default skin): a profile property's
     * signature travels as at most {@link #MAX_SIGNATURE} UTF-16 units ({@code ByteBufCodecs.GAME_PROFILE_PROPERTIES}),
     * and a longer one fails the whole packet holding the profile. The value's own limit (32767) is above what
     * {@link PlayerSkin} accepts.
     */
    public static PlayerSkin sendable(PlayerSkin skin) {
        return skin == null || skin.signature() != null && skin.signature().length() > MAX_SIGNATURE ? null : skin;
    }

    /** {@code player}'s skin as the server sees it now; {@code null} without one (an offline server) or with an unusable one. */
    public static PlayerSkin of(ServerPlayer player) { return of(player.getGameProfile()); }

    /** The first {@code textures} property of {@code profile}; {@code null} without a usable one. */
    public static PlayerSkin of(GameProfile profile) {
        for (var textures : profile.properties().get(TEXTURES)) {
            try {
                return new PlayerSkin(textures.value(), textures.hasSignature() ? textures.signature() : null);
            } catch (RuntimeException unusable) {
                return null;
            }
        }
        return null;
    }

    /**
     * A resolved profile showing {@code skin}: the client draws it as is and never asks Mojang. Without a skin it shows
     * the default skin vanilla derives from {@code id}. {@code name} is cut to what the component carries; a name the
     * profile codec would refuse (an offline server's spaces or non-ASCII letters) is left out, since the head never
     * shows it and a refused name would fail the whole packet.
     */
    public static ResolvableProfile profile(UUID id, String name, PlayerSkin skin) {
        var properties = skin == null ? ImmutableMultimap.<String, Property>of()
                : ImmutableMultimap.of(TEXTURES, new Property(TEXTURES, skin.value(), skin.signature()));
        var shown = StringUtils.left(name, MAX_PROFILE_NAME);
        if (!StringUtil.isValidPlayerName(shown)) shown = "";
        return ResolvableProfile.createResolved(new GameProfile(id, shown, new PropertyMap(properties)));
    }

    /** {@code skin} as {@code {"value", "signature"}}, the form a trophy head keeps. */
    public static String json(PlayerSkin skin) {
        var json = new JsonObject();
        json.addProperty("value", skin.value());
        if (skin.signature() != null) json.addProperty("signature", skin.signature());
        return json.toString();
    }

    /** What {@link #json} wrote; {@code null} for anything else, never an exception. */
    public static PlayerSkin fromJson(String text) {
        if (text == null || text.isEmpty()) return null;
        try {
            var json = JsonParser.parseString(text).getAsJsonObject();
            return new PlayerSkin(json.get("value").getAsString(), json.has("signature") ? json.get("signature").getAsString() : null);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }
}
