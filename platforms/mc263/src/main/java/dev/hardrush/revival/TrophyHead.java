package dev.hardrush.revival;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import dev.hardrush.core.round.Bounty;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.core.round.Trophy;
import dev.hardrush.world.RoundWorldBundle;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The platform's side of a {@link Trophy}: what a dead human's head remembers, encoded for the round's record. */
public final class TrophyHead {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-trophy");

    private TrophyHead() {}

    /**
     * The head of {@code victim}, a human body that just died in {@code round}; {@code epitaph} is its death message.
     * Texts too long for the record are shortened. Never throws: a death is never lost over a head, so whatever goes
     * wrong is logged and leaves none.
     */
    public static Optional<Trophy> of(ServerPlayer victim, RoundSnapshot round, Component epitaph) {
        try {
            var participant = round.participants().get(victim.getUUID());
            int stars = Bounty.enabled(round.rules())
                    ? Bounty.standing(round.rules(), round.participants(), victim.getUUID()).stars() : 0;
            return Optional.of(new Trophy(UUID.randomUUID(), victim.getUUID(), participant.name(), stars, dimension(victim),
                    round.challengeNanos(), epitaph(victim, participant.name(), epitaph), skin(victim)));
        } catch (RuntimeException error) {
            LOGGER.error("No head for {}", victim.getUUID(), error);
            return Optional.empty();
        }
    }

    /** The death message of a death whose own could not be built or kept. */
    public static Component plainEpitaph(String name) { return Component.literal(name + "阵亡"); }

    private static String dimension(ServerPlayer victim) {
        var dimension = RoundWorldBundle.semanticDimension(victim.level());
        return dimension.equals(Level.NETHER) ? "nether" : dimension.equals(Level.END) ? "end" : "overworld";
    }

    private static String epitaph(ServerPlayer victim, String name, Component message) {
        var ops = victim.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        try {
            var encoded = ComponentSerialization.CODEC.encodeStart(ops, message).result().map(JsonElement::toString).filter(TrophyHead::fits);
            if (encoded.isPresent()) return encoded.get();
        } catch (RuntimeException error) {
            LOGGER.warn("The death message of {} cannot be kept", victim.getUUID(), error);
        }
        return ComponentSerialization.CODEC.encodeStart(ops, plainEpitaph(name)).getOrThrow().toString();
    }

    /** The profile's {@code textures} property as {@code {"value", "signature"}}; empty without one (offline mode). */
    private static String skin(ServerPlayer victim) {
        for (var textures : victim.getGameProfile().properties().get("textures")) {
            var json = new JsonObject();
            json.addProperty("value", textures.value());
            if (textures.hasSignature()) json.addProperty("signature", textures.signature());
            return fits(json.toString()) ? json.toString() : "";
        }
        return "";
    }

    private static boolean fits(String text) { return text.getBytes(StandardCharsets.UTF_8).length <= Trophy.MAX_TEXT_BYTES; }
}
