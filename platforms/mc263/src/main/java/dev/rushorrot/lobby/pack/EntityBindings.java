package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.protection.LobbyInteractive;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;

/**
 * Which functions an entity can carry, and as what (issue #168): the one answer the binding wand
 * ({@code workshop.Toolkit}, {@code workshop.WandMenus}), publishing ({@link MarkerScan}) and installing
 * ({@link PlanWorldChecks#reconcile}) go by.
 * <ul>
 * <li>Only a decoration installing keeps ({@link TileSanitizer#DECORATIONS}) can be bound: any other entity would lose
 * its binding with itself, and a mob, which installing keeps too ({@link TileSanitizer#MOBS}), walks away from the spot
 * the plan records it at.</li>
 * <li>A function tag reads as {@link MarkerTags#parseTrigger} reads it: as a seat on the kinds of entity players sit
 * on ({@link LobbyInteractive#seatType}), else as a click, else as text. A cushion or boat bound to a click function
 * is a trigger, its right click no longer seating anyone.</li>
 * <li>Text goes into text displays only.</li>
 * </ul>
 */
public final class EntityBindings {
    private EntityBindings() {}

    /** A function {@code entity} can be bound to, and the binding its tag would read as. */
    public record Offer(LobbyFunction function, Binding binding) {}

    /** Whether {@code entity} may carry a function at all: whether installing a pack keeps it where it stands. */
    public static boolean bindable(Entity entity) {
        return TileSanitizer.DECORATIONS.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
    }

    /** A mob a pack carries: it stays, but carries no function. */
    public static boolean mob(Entity entity) {
        return TileSanitizer.MOBS.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
    }

    /** What {@code entity}'s {@code ror.*} tags say; empty when it carries none. Not yet whether it may carry it. */
    public static Optional<MarkerTags.Parsed> parse(Entity entity) {
        return MarkerTags.parseTrigger(entity.entityTags(), LobbyInteractive.seatType(entity));
    }

    /** Whether a bindable {@code entity} takes a function bound as {@code binding}. */
    public static boolean takes(Entity entity, Binding binding) {
        if (!bindable(entity)) return false;
        return switch (binding) {
            case SEAT -> LobbyInteractive.seatType(entity);
            case CLICK -> true;
            case TEXT -> entity instanceof Display.TextDisplay;
            default -> false;
        };
    }

    /** The binding {@code f} would have on {@code entity}; empty when {@code entity} cannot carry it. */
    public static Optional<Binding> binding(Entity entity, LobbyFunction f) {
        if (!bindable(entity)) return Optional.empty();
        return MarkerTags.trigger(Set.of(MarkerTags.FUNCTION + f.id()), LobbyInteractive.seatType(entity))
                .map(MarkerSpec::binding).filter(b -> takes(entity, b));
    }

    /** Every function {@code entity} can be bound to, seats first, then in {@link LobbyFunction} order. */
    public static List<Offer> offers(Entity entity) {
        var seats = new ArrayList<Offer>();
        var others = new ArrayList<Offer>();
        for (var f : LobbyFunction.values())
            binding(entity, f).ifPresent(b -> (b == Binding.SEAT ? seats : others).add(new Offer(f, b)));
        seats.addAll(others);
        return List.copyOf(seats);
    }

    /** The binding {@code entity} carries that installing honours: tags that parse, on an entity that takes them. */
    public static Optional<MarkerSpec> bound(Entity entity) {
        return parse(entity).orElse(null) instanceof MarkerTags.Ok ok && takes(entity, ok.spec().binding())
                ? Optional.of(ok.spec()) : Optional.empty();
    }
}
