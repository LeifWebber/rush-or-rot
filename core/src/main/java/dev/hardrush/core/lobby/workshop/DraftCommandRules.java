package dev.hardrush.core.lobby.workshop;

import java.util.List;
import java.util.Set;

/**
 * Which vanilla commands a restricted source may run inside a workshop draft (issue 145): a builder holding the
 * draft's temporary 2 levels, a command block or minecart, or anything {@code execute as} made of them. An allow list,
 * so commands a later Minecraft version adds stay closed until somebody looks at them.
 * <p>
 * The input is one <em>invocation</em>: the names of the parsed command nodes from a root command up to the next
 * {@code run} (whose target is the root again), literals as their name and arguments as {@link #argument(String)}.
 * {@code execute as @a run setblock ~ ~ ~ stone} is two invocations, {@code [execute, as, <targets>, run]} and
 * {@code [setblock, <pos>, <block>]}. A path that is refused stays refused however it continues, so the same check
 * prunes the command tree a client is sent.
 */
public final class DraftCommandRules {
    /** The mod's own root; only the player themselves may use it in a draft, as every command checks real roles. */
    public static final String MOD_ROOT = "hardrush";

    /**
     * Roots whose effect stays in the draft once selectors and dimensions are bound to it. Left out on purpose:
     * {@code advancement} (announced server wide, rewarded recipes never come back off), {@code recipe} (leaving the
     * workshop does not take recipes back), the server-wide state of {@code scoreboard team bossbar function schedule
     * datapack trigger stopwatch setworldspawn defaultgamemode test reload}, the draft's own frame ({@code worldborder},
     * {@code forceload}). {@code weather time difficulty} change only the draft, which has an environment of its own;
     * {@code gamerule} only for the rules {@link DraftGameRules} allows.
     */
    public static final Set<String> ROOTS = Set.of(
            "fill", "clone", "setblock", "fillbiome", "place", "summon", "kill", "tp", "teleport", "gamemode", "give",
            "clear", "item", "loot", "effect", "enchant", "attribute", "data", "tag", "damage", "ride", "rotate",
            "spectate", "particle", "playsound", "stopsound", "title", "tellraw", "say", "msg", "tell", "w", "me",
            "locate", "help", "list", "random", "waypoint", "dialog", "spawnpoint", "execute",
            "weather", "time", "difficulty", "gamerule");

    /** {@code execute store <result|success> <kind>} kinds that write server-wide state. */
    private static final Set<String> SHARED_STORES = Set.of("storage", "score", "bossbar");

    private DraftCommandRules() {}

    /** How an argument node appears in an invocation, so it never matches a literal of the same name. */
    public static String argument(String name) { return "<" + name + ">"; }

    /**
     * Whether {@code invocation} (or any longer one starting with it) may run. {@code sentByPlayer} is whether the
     * player themselves sent the command, rather than a command block, a minecart or an entity.
     */
    public static boolean allows(List<String> invocation, boolean sentByPlayer) {
        if (invocation.isEmpty()) return true;
        var root = invocation.getFirst();
        if (root.equals(MOD_ROOT)) return sentByPlayer;
        if (!ROOTS.contains(root)) return false;
        return switch (root) {
            // Command storage is one per server.
            case "data" -> !invocation.contains("storage");
            // Random sequences are the server's: resetting or drawing from a named one changes everybody's loot.
            case "random" -> !(invocation.size() > 1 && invocation.get(1).equals("reset")) && !invocation.contains(argument("sequence"));
            case "execute" -> executeAllowed(invocation);
            // Each rule is a literal under gamerule, by its plain and its namespaced id.
            case "gamerule" -> invocation.size() < 2 || DraftGameRules.allows(invocation.get(1));
            default -> true;
        };
    }

    /**
     * {@code execute store} into storage, scores or boss bars writes server-wide state; {@code execute if|unless
     * function} runs a function, which never passes the command gate again. Reading scores or storage with
     * {@code if|unless score|data} changes nothing and stays open.
     */
    private static boolean executeAllowed(List<String> invocation) {
        for (int i = 1; i < invocation.size(); i++) {
            var word = invocation.get(i);
            if (word.equals("store") && i + 2 < invocation.size() && SHARED_STORES.contains(invocation.get(i + 2))) return false;
            if ((word.equals("if") || word.equals("unless")) && i + 1 < invocation.size() && invocation.get(i + 1).equals("function")) return false;
        }
        return true;
    }
}
