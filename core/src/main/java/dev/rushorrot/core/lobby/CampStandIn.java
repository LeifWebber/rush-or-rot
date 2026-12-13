package dev.rushorrot.core.lobby;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * What a camp monster leaves behind in the courtyard while its body is away (docs/plan/营地替身.md): whether there is a
 * stand-in and how it looks, which tethers to draw, its plaque and the action bar line when someone clicks it. Pure
 * rules; the platform supplies the facts and draws the result.
 */
public final class CampStandIn {
    private CampStandIn() {}

    /** Beyond this straight-line distance a sortie's tether flows at the normal speed. */
    public static final double FAST_RANGE = 16;

    private static final double NORMAL_SPEED = 0.5;
    private static final double FAST_SPEED = 1.0;
    private static final int MIN_TRAVEL_TICKS = 4;
    private static final int MAX_TRAVEL_TICKS = 200;

    /** The three states of a tether, which decide its colour and how often it is emitted. */
    public enum Tether {
        /** Queued in camp for a target; the body is still there. */
        WAIT(0xA0A0A0, 20),
        /** Hunting out in the challenge world. */
        SORTIE(0xFF4040, 10),
        /** Observing a target. */
        WATCH(0xFFFFFF, 10);

        private final int color;
        private final int period;

        Tether(int color, int period) {
            this.color = color;
            this.period = period;
        }

        /** The colour as 0xRRGGBB. */
        public int color() { return color; }

        /** Ticks between two emissions. */
        public int period() { return period; }
    }

    /** How the stand-in looks. */
    public enum Pose { SORTIE, WATCH }

    /** Where a tether starts: the player's own body (still in camp while waiting) or the stand-in. */
    public enum Origin { BODY, STAND_IN }

    /** The colour band of the body's health. */
    public enum Tier { GOOD, WARN, LOW }

    /** A booth figure a camp monster is pointed at. */
    public record Target(UUID id, String name) {
        public Target { Objects.requireNonNull(id); Objects.requireNonNull(name); }
    }

    /**
     * A body out on a sortie.
     *
     * @param form          the form's name as players see it (for example 尸壳, 带电苦力怕, 僵尸骑兵), given by the platform
     * @param worthLevel    the worth level, empty in a round that keeps no worth (then the plaque and the click leave it out)
     * @param elapsedMillis time since landing
     * @param distance      straight-line distance to the target, empty when they are not in the same world
     */
    public record Sortie(Target target, String form, OptionalInt worthLevel, float health, float maxHealth,
                         long elapsedMillis, OptionalDouble distance) {
        public Sortie {
            Objects.requireNonNull(target);
            Objects.requireNonNull(form);
            Objects.requireNonNull(worthLevel);
            Objects.requireNonNull(distance);
        }
    }

    /** Where one camp monster is headed right now. A sortie, when present, overrides the other two. */
    public record Status(Optional<Target> waiting, Optional<Target> watching, Optional<Sortie> sortie) {
        public Status {
            Objects.requireNonNull(waiting);
            Objects.requireNonNull(watching);
            Objects.requireNonNull(sortie);
        }
    }

    /** One tether to draw. */
    public record Link(Origin origin, UUID target, Tether tether, boolean fast) {
        public Link {
            Objects.requireNonNull(origin);
            Objects.requireNonNull(target);
            Objects.requireNonNull(tether);
        }
    }

    /** The body's health as shown: rounded up, with the colour band of the raw ratio. */
    public record Health(int current, int max, Tier tier) {
        public Health { Objects.requireNonNull(tier); }
    }

    /**
     * A plaque: the headline is always two lines (name and status); the details are phrases of one line that the
     * platform joins with " · ", possibly none.
     */
    public record Plaque(String name, String status, Optional<Health> health, List<String> details) {
        public Plaque {
            Objects.requireNonNull(name);
            Objects.requireNonNull(status);
            Objects.requireNonNull(health);
            details = List.copyOf(details);
        }
    }

    /** The stand-in's look, or empty when there is none (nothing going on, or only waiting with the body in camp). */
    public static Optional<Pose> standIn(Status s) {
        if (s.sortie().isPresent()) return Optional.of(Pose.SORTIE);
        if (s.watching().isPresent()) return Optional.of(Pose.WATCH);
        return Optional.empty();
    }

    /** The tethers to draw for this status; empty when there are none. */
    public static List<Link> links(Status s) {
        if (s.sortie().isPresent()) {
            Sortie sortie = s.sortie().get();
            boolean fast = sortie.distance().isPresent() && sortie.distance().getAsDouble() <= FAST_RANGE;
            return List.of(new Link(Origin.STAND_IN, sortie.target().id(), Tether.SORTIE, fast));
        }
        if (s.watching().isPresent()) {
            Target watching = s.watching().get();
            List<Link> links = new ArrayList<>(2);
            links.add(new Link(Origin.STAND_IN, watching.id(), Tether.WATCH, false));
            if (differentWaiting(s).isPresent())
                links.add(new Link(Origin.STAND_IN, s.waiting().get().id(), Tether.WAIT, false));
            return List.copyOf(links);
        }
        return s.waiting()
                .map(w -> List.of(new Link(Origin.BODY, w.id(), Tether.WAIT, false)))
                .orElse(List.of());
    }

    /**
     * The health to show. Both numbers round up, the maximum is at least 1 and the current value at least 0; a
     * non-positive or non-finite maximum counts as an empty bar.
     */
    public static Health health(float health, float maxHealth) {
        if (!(maxHealth > 0) || Float.isInfinite(maxHealth) || Float.isNaN(health))
            return new Health(0, Math.max(1, finiteCeil(maxHealth)), Tier.LOW);
        int max = Math.max(1, finiteCeil(maxHealth));
        int current = Math.max(0, finiteCeil(health));
        double ratio = (double) health / maxHealth;
        Tier tier = ratio >= 0.5 ? Tier.GOOD : ratio >= 0.25 ? Tier.WARN : Tier.LOW;
        return new Health(current, max, tier);
    }

    private static int finiteCeil(float v) {
        return Float.isFinite(v) ? (int) Math.ceil(v) : 0;
    }

    /** The plaque of the stand-in, or empty when there is no stand-in. */
    public static Optional<Plaque> plaque(String name, Status s) {
        Objects.requireNonNull(name);
        if (s.sortie().isPresent()) {
            Sortie sortie = s.sortie().get();
            Health health = health(sortie.health(), sortie.maxHealth());
            return Optional.of(new Plaque(name, "❤ " + health.current() + "/" + health.max(), Optional.of(health),
                    worth(sortie).map(w -> List.of("追猎 " + sortie.target().name(), sortie.form(), w))
                            .orElseGet(() -> List.of("追猎 " + sortie.target().name(), sortie.form()))));
        }
        if (s.watching().isPresent()) {
            List<String> details = differentWaiting(s).map(w -> List.of("伺机追猎 " + w.name())).orElse(List.of());
            return Optional.of(new Plaque(name, "观察 " + s.watching().get().name(), Optional.empty(), details));
        }
        return Optional.empty();
    }

    /** The action bar line when someone clicks the stand-in, or empty when there is no stand-in. */
    public static Optional<String> describe(String name, Status s) {
        Objects.requireNonNull(name);
        if (s.sortie().isPresent()) {
            Sortie sortie = s.sortie().get();
            return Optional.of(name + " 化身" + sortie.form() + "追猎 " + sortie.target().name()
                    + worth(sortie).map(w -> " · " + w).orElse("") + " · 已出击 " + duration(sortie.elapsedMillis()));
        }
        if (s.watching().isPresent()) {
            String line = name + " 正在观察 " + s.watching().get().name();
            return Optional.of(differentWaiting(s).map(w -> line + " · 伺机追猎 " + w.name()).orElse(line));
        }
        return Optional.empty();
    }

    /**
     * Ticks a trail particle takes to flow from start to end: the speed is constant (doubled when {@code fast}), the
     * result is clamped to 4..200. A negative or NaN distance counts as 0.
     */
    public static int travelTicks(double distance, boolean fast) {
        double d = Double.isNaN(distance) || distance < 0 ? 0 : distance;
        double ticks = Math.ceil(d / (fast ? FAST_SPEED : NORMAL_SPEED));
        return (int) Math.max(MIN_TRAVEL_TICKS, Math.min(MAX_TRAVEL_TICKS, ticks));
    }

    /** The worth phrase, {@code 身价 18 级}; empty in a round that keeps no worth. */
    private static Optional<String> worth(Sortie sortie) {
        var level = sortie.worthLevel();
        return level.isPresent() ? Optional.of("身价 " + level.getAsInt() + " 级") : Optional.empty();
    }

    /** The waiting target while watching someone else, which is the only time it is worth a second mention. */
    private static Optional<Target> differentWaiting(Status s) {
        Optional<Target> watching = s.watching();
        return s.waiting().filter(w -> watching.isPresent() && !w.id().equals(watching.get().id()));
    }

    private static String duration(long millis) {
        long total = Math.max(0, millis) / 1000;
        long h = total / 3600, m = total / 60 % 60, sec = total % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, sec) : String.format("%d:%02d", m, sec);
    }
}
