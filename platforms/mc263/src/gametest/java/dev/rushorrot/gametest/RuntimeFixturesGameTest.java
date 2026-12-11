package dev.rushorrot.gametest;

import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.record.ProgressRuntime;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * The rules of {@link RuntimeFixtures}' dimension-wide bindings. Every case closes what it opens before its callback
 * returns, whatever it asserts, since a binding left open ends the whole run at the next tick.
 */
public final class RuntimeFixturesGameTest {
    @GameTest
    public void closingAnOuterFixtureFirstThrowsAndKeepsBothInPlace(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var protections = map(ProtectionRuntime.class, "BINDINGS");
        var prior = protections.get(server);
        ProtectionRuntime.Access outerAccess = level -> false;
        ProtectionRuntime.Access innerAccess = level -> false;
        var outer = RuntimeFixtures.protection(server, outerAccess);
        try {
            var inner = RuntimeFixtures.protection(server, innerAccess);
            try {
                var thrown = thrown(outer::close);
                test.assertTrue(thrown instanceof IllegalStateException, "Closing the outer fixture first throws: " + thrown);
                test.assertTrue(thrown.getCause() == ((RuntimeFixtures.Binding) outer).opened
                        && thrown.getSuppressed().length == 1 && thrown.getSuppressed()[0] == ((RuntimeFixtures.Binding) inner).opened,
                        "The failure carries where each of the two was opened");
                test.assertTrue(protections.get(server) == innerAccess, "The inner binding is still the one in force");
                var leaked = thrown(() -> RuntimeFixtures.verify(server));
                test.assertTrue(leaked instanceof IllegalStateException, "Fixtures still open at a tick's start are reported: " + leaked);
            } finally { inner.close(); }
            test.assertTrue(protections.get(server) == outerAccess, "Closing the inner one puts the outer one back");
        } finally { outer.close(); }
        test.assertTrue(protections.get(server) == prior, "Closing the outer one puts back what was there before");
        test.succeed();
    }

    @GameTest
    public void closingAFixtureAgainDoesNothing(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var protections = map(ProtectionRuntime.class, "BINDINGS");
        var prior = protections.get(server);
        ProtectionRuntime.Access laterAccess = level -> false;
        var first = RuntimeFixtures.protection(server, level -> false);
        first.close();
        test.assertTrue(protections.get(server) == prior, "Closed once, the binding is restored");
        var later = RuntimeFixtures.protection(server, laterAccess);
        try {
            var thrown = thrown(first::close);
            test.assertTrue(thrown == null, "Closing it again neither throws, though another is open now: " + thrown);
            test.assertTrue(protections.get(server) == laterAccess, "nor touches the binding opened since");
        } finally { later.close(); }
        later.close();
        test.assertTrue(protections.get(server) == prior, "A second close of the later one changes nothing either");
        test.succeed();
    }

    @GameTest
    public void aNestedCombatFixtureLeavesTheOuterKillCreditsAndSequence(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var bindings = map(CombatRuntime.class, "BINDINGS");
        var credits = map(CombatRuntime.class, "CREDITS");
        var sequences = map(CombatRuntime.class, "SEQUENCES");
        var priorBinding = bindings.get(server);
        var hadCredits = credits.containsKey(server); var priorCredits = credits.get(server);
        var hadSequence = sequences.containsKey(server); var priorSequence = sequences.get(server);
        try (var outer = RuntimeFixtures.combat(server, access(), event -> {})) {
            var outerBinding = bindings.get(server);
            var outerCredits = credits.get(server);
            test.assertTrue(outerCredits != null && outerCredits != priorCredits, "The outer fixture starts kill credits of its own");
            sequences.put(server, 41L);
            try (var inner = RuntimeFixtures.combatBlows(server, access(), (event, blow) -> {})) {
                test.assertTrue(credits.get(server) != outerCredits, "The inner fixture starts its own kill credits");
                // As if the inner fixture's blows had numbered events of their own.
                sequences.put(server, 99L);
            }
            test.assertTrue(bindings.get(server) == outerBinding, "The outer binding is back");
            test.assertTrue(credits.get(server) == outerCredits, "The outer kill credits are back, the very same memory");
            test.assertValueEqual(sequences.get(server), 41L, "The outer event sequence is back");
        }
        test.assertTrue(bindings.get(server) == priorBinding, "Closing the outer one restores the binding before it");
        test.assertTrue(credits.containsKey(server) == hadCredits && credits.get(server) == priorCredits, "and the kill credits");
        test.assertTrue(sequences.containsKey(server) == hadSequence && sequences.get(server) == priorSequence, "and the sequence");
        test.succeed();
    }

    @GameTest
    public void twoTestsHoldingOneRuntimeAreReportedAndTheSecondIsClosed(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var bindings = map(ProgressRuntime.class, "BINDINGS");
        var prior = bindings.get(server);
        var ends = new ArrayDeque<Runnable>();
        var first = new RuntimeFixtures.Holder(new Object(), "first test");
        // Progress, which no real test holds: a runtime one does (combat) would make this case depend on batch timing.
        try {
            RuntimeFixtures.hold(first, RuntimeFixtures.progress(server, player -> Optional.empty(), write -> {}), ends::push);
            var held = bindings.get(server);
            test.assertTrue(RuntimeFixtures.holds(server, ProgressRuntime.class), "The first test holds progress");
            var second = RuntimeFixtures.progress(server, player -> Optional.empty(), write -> {});
            var thrown = thrown(() -> RuntimeFixtures.hold(new RuntimeFixtures.Holder(new Object(), "second test"), second, ends::push));
            test.assertTrue(thrown instanceof IllegalStateException && thrown.getMessage().contains("first test")
                    && thrown.getMessage().contains("second test"), "A second test holding the same runtime fails, naming both: " + thrown);
            test.assertTrue(((RuntimeFixtures.Binding) second).closed && bindings.get(server) == held,
                    "Its fixture is closed at once, leaving the first test's in force");
            // The same test may hold another on top of its own.
            RuntimeFixtures.hold(first, RuntimeFixtures.progress(server, player -> Optional.empty(), write -> {}), ends::push);
            test.assertValueEqual(ends.size(), 2, "Each held fixture closes when its test ends");
        } finally { while (!ends.isEmpty()) ends.pop().run(); }
        test.assertFalse(RuntimeFixtures.holds(server, ProgressRuntime.class), "Nothing is held once the test has ended");
        test.assertTrue(bindings.get(server) == prior, "and the binding before them is back");
        test.succeed();
    }

    @GameTest
    public void aHeldFixtureThatCannotCloseAtItsEndIsReported(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var protections = map(ProtectionRuntime.class, "BINDINGS");
        var prior = protections.get(server);
        var ends = new ArrayDeque<Runnable>();
        var held = RuntimeFixtures.protection(server, level -> false);
        try {
            RuntimeFixtures.hold(new RuntimeFixtures.Holder(new Object(), "holding test"), held, ends::push);
            test.assertTrue(RuntimeFixtures.holdsProtection(server), "The protection is held, so the lobby fixtures leave it alone");
            test.assertTrue(thrown(() -> RuntimeFixtures.verify(server)) == null, "A held fixture may stay open into the next tick");
            try (var above = RuntimeFixtures.protection(server, level -> false)) {
                var thrown = thrown(ends.pop());
                test.assertTrue(thrown instanceof IllegalStateException, "Its end finds a fixture still open above it: " + thrown);
                var stranded = thrown(() -> RuntimeFixtures.verify(server));
                test.assertTrue(stranded instanceof IllegalStateException && stranded.getMessage().contains("holding test"),
                        "The held fixture left open is reported: " + stranded);
            }
        } finally { held.close(); }
        test.assertFalse(RuntimeFixtures.holdsProtection(server), "Closed in order, it is no longer held");
        test.assertTrue(protections.get(server) == prior, "and the binding before it is back");
        test.succeed();
    }

    private static CombatRuntime.RoundAccess access() {
        return new CombatRuntime.RoundAccess() {
            public Optional<UUID> roundOf(ServerLevel level) { return Optional.empty(); }
            public Optional<CombatActor> actor(UUID roundId, UUID playerId) { return Optional.empty(); }
        };
    }

    private static Throwable thrown(Runnable action) {
        try { action.run(); } catch (Throwable failure) { return failure; }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<MinecraftServer, Object> map(Class<?> runtime, String field) {
        try {
            var declared = runtime.getDeclaredField(field);
            declared.setAccessible(true);
            return (Map<MinecraftServer, Object>) declared.get(null);
        } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
}
