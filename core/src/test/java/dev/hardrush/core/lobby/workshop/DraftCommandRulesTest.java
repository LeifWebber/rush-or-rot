package dev.hardrush.core.lobby.workshop;

import static dev.hardrush.core.lobby.workshop.DraftCommandRules.allows;
import static dev.hardrush.core.lobby.workshop.DraftCommandRules.argument;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class DraftCommandRulesTest {
    private static List<String> words(String... words) { return List.of(words); }

    @Test
    void buildingCommandsAreOpen() {
        for (var root : List.of("fill", "setblock", "clone", "tp", "teleport", "gamemode", "summon", "give", "spawnpoint", "w", "execute"))
            assertTrue(allows(words(root), false), root);
        assertTrue(allows(words("tp", argument("targets"), argument("destination")), true));
    }

    @Test
    void serverWideCommandsAreClosed() {
        for (var root : List.of("scoreboard", "team", "bossbar", "function", "schedule", "datapack", "trigger", "stopwatch",
                "setworldspawn", "defaultgamemode", "test", "worldborder", "forceload", "reload", "advancement", "recipe",
                "weather", "time", "difficulty", "gamerule", "xp", "op", "some_future_command"))
            assertFalse(allows(words(root), true), root);
    }

    @Test
    void theModsOwnCommandsOnlyForThePlayerThemselves() {
        assertTrue(allows(words("hardrush", "lobby"), true));
        assertFalse(allows(words("hardrush", "lobby"), false), "a command block carries 2 levels of its own");
    }

    @Test
    void commandStorageIsClosed() {
        assertTrue(allows(words("data", "get", "entity", argument("target")), false));
        assertTrue(allows(words("data", "modify", "block", argument("targetPos"), argument("targetPath"), "set", "from", "entity"), false));
        assertFalse(allows(words("data", "get", "storage"), false));
        assertFalse(allows(words("data", "modify", "block", argument("targetPos"), argument("targetPath"), "set", "from", "storage"), false));
        assertFalse(allows(words("data", "remove", "storage", argument("target"), argument("path")), false), "longer paths stay refused");
        assertTrue(allows(words("data", "get", argument("storage")), false), "an argument never matches a literal");
    }

    @Test
    void randomSequencesAreClosed() {
        assertTrue(allows(words("random", "value", argument("range")), false));
        assertFalse(allows(words("random", "value", argument("range"), argument("sequence")), false));
        assertFalse(allows(words("random", "reset"), false));
    }

    @Test
    void executeKeepsToTheDraft() {
        assertTrue(allows(words("execute", "as", argument("targets"), "at", argument("targets"), "run"), false));
        assertTrue(allows(words("execute", "store", "result", "entity", argument("target")), false));
        assertTrue(allows(words("execute", "store", "result"), false), "a prefix the tree still needs");
        for (var kind : List.of("storage", "score", "bossbar")) {
            assertFalse(allows(words("execute", "store", "result", kind), false), kind);
            assertFalse(allows(words("execute", "as", argument("targets"), "store", "success", kind, argument("id")), false), kind);
        }
        assertFalse(allows(words("execute", "if", "function", argument("name")), false));
        assertFalse(allows(words("execute", "unless", "function"), false));
        assertTrue(allows(words("execute", "if", "score", argument("target")), false), "reading scores changes nothing");
        assertTrue(allows(words("execute", "if", "data", "storage", argument("source")), false), "nor does reading storage");
    }
}
