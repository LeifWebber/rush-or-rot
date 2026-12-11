package dev.rushorrot.core.lobby.workshop;

import java.util.Set;

/**
 * The game rules a restricted source may change or query with {@code /gamerule} inside a workshop draft (issue 145).
 * Each draft keeps its own rules, but vanilla still reports every change to the server
 * ({@code MinecraftServer.onGameRuleChanged}), and some rules are read where their effect leaves the draft. Only rules
 * whose effect stays inside the draft's level are listed; an allow list, so rules a later Minecraft version adds stay
 * closed until somebody checks them.
 * <p>
 * Left out on purpose: rules the server announces to every player when they change ({@code reduced_debug_info},
 * {@code immediate_respawn}, {@code limited_crafting}, {@code locator_bar}); the audit trail
 * ({@code log_admin_commands}, {@code send_command_feedback}, {@code command_block_output}); command limits
 * ({@code max_command_forks}, {@code max_command_sequence_length}, {@code max_block_modifications}); what the workshop
 * relies on ({@code allow_entering_nether_using_portals}, and the nether portal delays that only matter with it);
 * messages and sounds sent to the whole server ({@code show_death_messages}, {@code show_advancement_messages},
 * {@code global_sound_events}); death and respawn, which the workshop handles itself ({@code keep_inventory}); and the
 * movement checks against cheating clients ({@code player_movement_check}, {@code elytra_movement_check}).
 */
public final class DraftGameRules {
    private static final String NAMESPACE = "minecraft:";

    /** Rule ids (without namespace) whose readers all take the rule from the draft's own level. */
    public static final Set<String> ALLOWED = Set.of(
            // Day, weather and growth.
            "advance_time", "advance_weather", "random_tick_speed", "players_sleeping_percentage", "spread_vines",
            "max_snow_accumulation_height", "water_source_conversion", "lava_source_conversion",
            "fire_spread_radius_around_player",
            // Spawning.
            "spawn_mobs", "spawn_monsters", "spawn_patrols", "spawn_phantoms", "spawn_wandering_traders", "spawn_wardens",
            "spawner_blocks_work", "raids",
            // Mobs, explosions and drops.
            "mob_griefing", "universal_anger", "forgive_dead_players", "max_entity_cramming", "tnt_explodes",
            "projectiles_can_break_blocks", "block_explosion_drop_decay", "mob_explosion_drop_decay",
            "tnt_explosion_drop_decay", "block_drops", "entity_drops", "mob_drops",
            // Players in the draft.
            "natural_health_regeneration", "fall_damage", "fire_damage", "drowning_damage", "freeze_damage", "pvp",
            // Contraptions.
            "command_blocks_work", "max_minecart_speed", "spectators_generate_chunks");

    private DraftGameRules() {}

    /**
     * Whether the {@code /gamerule} literal {@code literal} names an allowed rule: vanilla registers every rule twice,
     * as {@code advance_time} and {@code minecraft:advance_time}.
     */
    public static boolean allows(String literal) {
        var id = literal.startsWith(NAMESPACE) ? literal.substring(NAMESPACE.length()) : literal;
        return ALLOWED.contains(id);
    }
}
