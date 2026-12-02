package dev.hardrush.record;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.item.component.ResolvableProfile;
import org.apache.commons.lang3.StringUtils;

/**
 * A player's skin as the profile's {@code textures} property carries it, kept as plain text so that it outlives the
 * player's session: taken from a live profile, and turned back into a profile a head or model can show.
 */
public final class PlayerSkins {
    /** The longest name a profile component can carry to the client; records may keep longer ones. */
    public static final int MAX_PROFILE_NAME = 16;

    private PlayerSkins() {}

    /** The {@code textures} property: {@code value} is never empty, {@code signature} is null when the skin is unsigned. */
    public record Skin(String value, String signature) {
        public Skin {
            if (value == null || value.isEmpty()) throw new IllegalArgumentException("A skin needs its textures value");
            if (signature != null && signature.isEmpty()) signature = null;
        }
    }

    /** The skin {@code profile} carries; empty without one (an offline-mode server has none). */
    public static Optional<Skin> of(GameProfile profile) {
        for (var textures : profile.properties().get("textures")) {
            if (textures.value() == null || textures.value().isEmpty()) continue;
            return Optional.of(new Skin(textures.value(), textures.hasSignature() ? textures.signature() : null));
        }
        return Optional.empty();
    }

    /** The properties holding a kept skin; none when {@code value} is null or empty. */
    public static PropertyMap textures(String value, String signature) {
        if (value == null || value.isEmpty()) return new PropertyMap(ImmutableMultimap.of());
        return new PropertyMap(ImmutableMultimap.of("textures",
                new Property("textures", value, signature == null || signature.isEmpty() ? null : signature)));
    }

    /**
     * A resolved profile showing the kept skin, for a player head's {@code PROFILE} component or a mannequin. Without a
     * {@code value} it names only {@code id} and {@code name}, which the client shows as the default skin. The name is
     * cut to what the client accepts.
     */
    public static ResolvableProfile profile(UUID id, String name, String value, String signature) {
        return ResolvableProfile.createResolved(new GameProfile(id, StringUtils.left(name, MAX_PROFILE_NAME), textures(value, signature)));
    }
}
