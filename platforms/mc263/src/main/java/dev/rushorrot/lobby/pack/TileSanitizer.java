package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.MarkerTags;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * The single gate between a pack (from anyone) and a world. Works on structure template NBT that the DataFixer has
 * already brought to this game's version, before {@code StructureTemplate.load}; edits the tag in place.
 * <p>
 * Template layout ({@code StructureTemplate.save}): {@code palette} (one list of {@code {id, properties}}, already
 * renamed from the pre-26.3 {@code {Name, Properties}} by {@link PackTiles#upgrade}) or
 * {@code palettes} (several lists sharing indices); {@code blocks} of {@code {pos, state, nbt?}} where {@code state}
 * indexes the palette and {@code nbt} is the block entity; {@code entities} of {@code {pos, blockPos, nbt}}, an
 * entity's riders nested in its {@code nbt.Passengers}.
 */
public final class TileSanitizer {
    /** Whole pack, checked after every tile is sanitized; passengers count as entities. */
    public static final int MAX_BLOCK_ENTITIES = 4096, MAX_ENTITIES = 1024;

    /** Removed from the template, which leaves air when placed in a fresh dimension. */
    static final Set<String> BANNED_BLOCKS = Set.of(
            "minecraft:command_block", "minecraft:chain_command_block", "minecraft:repeating_command_block",
            "minecraft:structure_block", "minecraft:jigsaw", "minecraft:test_block", "minecraft:test_instance_block",
            "minecraft:spawner", "minecraft:trial_spawner", "minecraft:end_portal", "minecraft:end_gateway",
            "minecraft:sculk_shrieker", "minecraft:moving_piston", "minecraft:nether_portal", "minecraft:barrier");
    /**
     * Keys every kept entity keeps, from 26.3's {@code Entity.saveWithoutId}: where it stands and faces, its name, how
     * it shows, its tags ({@code ror.*} bindings live there; {@code Run.tags} drops our other ones) and its riders.
     * Everything else of {@code Entity} goes: motion, fire, air, frozen ticks, portal cooldown, custom {@code data}, a
     * scoreboard {@code Team}. Only a marker armor stand keeps {@code data}, and of it only its person stand settings
     * ({@link StandData}, cleaned in {@code Run.entity}).
     */
    private static final Set<String> COMMON_KEYS = Set.of("id", "Pos", "Rotation", "UUID", "CustomName", "CustomNameVisible",
            "Silent", "NoGravity", "Glowing", "Invulnerable", "Tags", "Passengers");
    /**
     * Per kept entity, the keys it keeps beyond {@link #COMMON_KEYS}: only what makes it look the way it was built
     * (issue 158). A {@code LivingEntity}'s state (health, effects, attributes, death and hurt times, brain, sleeping
     * position, locator icon) is never kept; nor anything a save holds that is no decoration. The keys come from each
     * class's {@code addAdditionalSaveData} in 26.3; one not listed is dropped, whatever a pack writes.
     */
    private static final Map<String, Set<String>> DECORATION_KEYS = decorationKeys();
    /**
     * What every kept mob keeps beyond {@link #COMMON_KEYS}, from 26.3's {@code LivingEntity} and {@code Mob}: what it
     * wears ({@code equipment}, cleaned like an armor stand's), its hand, whether it stands still or is to stay, and a
     * leash to a fence. Not its health, effects, attributes, brain, loot table, drop chances, whether it picks things up
     * or where its home is (a world position; installing gives each mob its own, {@code CampMobs}).
     */
    private static final Set<String> MOB_COMMON_KEYS = Set.of("equipment", "LeftHanded", "NoAI", "PersistenceRequired", "leash");
    /**
     * Per kept mob, its keys beyond {@link #MOB_COMMON_KEYS}: how it looks (variant, colour, size, age, pose), from
     * each class's {@code addAdditionalSaveData} in 26.3. What it does is never kept: trades, inventories, owners,
     * anger, a fuse, a trap, a raid, a conversion under way, a hive or a home, all world positions or behaviour.
     */
    private static final Map<String, Set<String>> MOB_KEYS = mobKeys();
    /**
     * The entity types that only look the part: decorations, and vehicles (their chests are emptied, see
     * {@link #CONTAINER}). They can carry a function ({@link EntityBindings}), and clearing a draft's mobs keeps them.
     */
    public static final Set<String> DECORATIONS = DECORATION_KEYS.keySet();
    /**
     * The mobs a pack may carry: every one but those that cannot be a quiet part of a camp. Not the ender dragon or the
     * wither (bosses: a boss bar for everyone near, a wither breaks blocks), the warden (it digs itself away after a
     * minute alone), the creaking (it lives and dies with its creaking heart) or the copper golem (it turns into a
     * statue block and carries items between chests). They never carry a function: a mob walks away from its anchor.
     */
    public static final Set<String> MOBS = MOB_KEYS.keySet();
    /** The entity types a pack may carry, and nothing more. */
    public static final Set<String> PACKABLE_ENTITIES = union(DECORATIONS, MOBS);
    /** Whole pack, riders included; mobs think and move, decorations do not. */
    public static final int MAX_MOBS = 64;
    /** Every kept type's own keys. */
    private static final Map<String, Set<String>> ENTITY_KEYS = merged(DECORATION_KEYS, MOB_KEYS);
    /**
     * How many riders may stack on a kept entity: a cushion with a mannequin on it is one. Deeper ones go, with
     * whatever rides them.
     */
    public static final int MAX_RIDER_DEPTH = 4;
    /**
     * Allowed entities that hang on a block ({@code BlockAttachedEntity}): their place is their {@code block_pos}, so
     * they never ride anything. One found among passengers is removed.
     */
    private static final Set<String> ATTACHED_ENTITIES = Set.of(
            "minecraft:painting", "minecraft:item_frame", "minecraft:glow_item_frame", "minecraft:cushion");
    /** Block entity keys holding items or loot; what {@link #BLOCKS_KEEPING_ITEMS} does not keep goes. */
    private static final List<String> CONTENTS = List.of("Items", "Item", "item", "RecordItem", "Book", "LootTable", "LootTableSeed");
    /** An entity's own container (ContainerEntity: chest boats and rafts, the chest minecart). Always emptied. */
    private static final List<String> CONTAINER = List.of("Items", "LootTable", "LootTableSeed");
    /** Other block entity keys that drag state along: bee occupants and their flower. */
    private static final List<String> LIVING_STATE = List.of("bees", "flower_pos");
    /** Vault rewards come from {@code MonsterVaults}; a pack's loot table and reward history must not. */
    private static final List<String> VAULT_STATE = List.of("config", "server_data", "shared_data");
    private static final String WRITTEN_BOOK = "minecraft:written_book_content", WRITABLE_BOOK = "minecraft:writable_book_content",
            TRIM = "minecraft:trim";
    /**
     * Item components that only change looks, and a book's pages (issue 158), cleaned in {@code Run.writtenBook} and
     * {@code Run.writableBook}. A framed map's {@code map_id} is handled apart, in {@code Run.item}.
     */
    private static final Set<String> ITEM_COMPONENTS = Set.of(
            "minecraft:profile", "minecraft:custom_model_data", "minecraft:dyed_color", "minecraft:enchantment_glint_override",
            TRIM, "minecraft:banner_patterns", "minecraft:base_color", "minecraft:item_model",
            "minecraft:custom_name", "minecraft:item_name", WRITTEN_BOOK, WRITABLE_BOOK);
    private static final Set<String> TEXT_COMPONENTS = Set.of("minecraft:custom_name", "minecraft:item_name");
    /**
     * Book limits from 26.3's codecs: {@code WrittenBookContent} title {@code Codec.string(0, 32)}, generation 0–3;
     * {@code WritableBookContent} pages {@code Codec.string(0, 1024)}, at most 100. A written book's pages have no
     * count limit in its codec; signing a book and quill makes them, so the same 100 applies. Its author has none
     * either; it is a player's name, at most 16. A written page's limit (a component encoding to at most 32767 JSON
     * characters, {@code flatRestrictedCodec}) cannot be measured without the game; half of it in SNBT is far above
     * any page a book and quill can sign and still safely below what would fail the whole item.
     */
    static final int BOOK_TITLE = 32, BOOK_AUTHOR = 16, BOOK_GENERATION = 3, BOOK_PAGES = 100, WRITABLE_PAGE = 1024,
            WRITTEN_PAGE_SNBT = 32767 / 2;
    /** 26.3's {@code #minecraft:fences}: {@code #wooden_fences} and the nether brick fence. */
    private static final Set<String> FENCES = fences();
    /** Allowed entities that are {@code Leashable}: boats and rafts ({@code AbstractBoat}), and every mob ({@code Mob}). */
    private static final Set<String> LEASHABLE_ENTITIES = leashable();
    /**
     * The largest saved {@code Size} a slime, magma cube or sulfur cube keeps (one less than its size, so a size-4 one,
     * the largest a spawn egg or nature makes), and a phantom's {@code size} (0 for every phantom nature makes).
     */
    static final int MAX_CUBE_SIZE = 3, MAX_PHANTOM_SIZE = 3;
    /** A campfire's slots ({@code CampfireBlockEntity}: {@code new int[4]}). */
    private static final int CAMPFIRE_SLOTS = 4;

    /**
     * Which of its {@link #CONTENTS} keys a block keeps, and at most how many of each item ({@code 0}: as stored).
     * The items kept go through the same component whitelist as an armor stand's. {@code frozen}: a campfire, whose
     * cooking an install stops ({@code Run.freezeCooking}).
     */
    record KeptItems(Set<String> keys, int maxCount, boolean frozen) {}

    /**
     * Blocks whose items are decoration (issue 158): players cannot take them out in the protected camp. Keyed by the
     * block, not by the block entity's {@code id}: placing a template loads the nbt into whatever block entity the
     * block has. Every block entity not listed loses all its items, the safe default for chests, barrels, shulker
     * boxes, hoppers, furnaces, dispensers, droppers, brewing stands, crafters and whatever a later version adds.
     * Counts are capped where vanilla never holds more than one, so a crafted pack cannot pour a stack out of a
     * campfire.
     */
    static final Map<String, KeptItems> BLOCKS_KEEPING_ITEMS = blocksKeepingItems();

    private TileSanitizer() {}

    /** 26.3's {@code BlockEntityTypes}; each block's keys from its block entity's {@code saveAdditional}. */
    private static Map<String, KeptItems> blocksKeepingItems() {
        var table = new HashMap<String, KeptItems>();
        // ShelfBlockEntity: Items, align_items_to_bottom.
        for (var wood : List.of("acacia", "bamboo", "birch", "cherry", "crimson", "dark_oak", "jungle", "mangrove", "oak",
                "pale_oak", "poplar", "spruce", "warped"))
            table.put("minecraft:" + wood + "_shelf", new KeptItems(Set.of("Items"), 0, false));
        // ChiseledBookShelfBlockEntity: Items, one book a slot; last_interacted_slot.
        table.put("minecraft:chiseled_bookshelf", new KeptItems(Set.of("Items"), 1, false));
        // DecoratedPotBlockEntity: item, or a LootTable instead, which goes; sherds.
        table.put("minecraft:decorated_pot", new KeptItems(Set.of("item"), 0, false));
        // CampfireBlockEntity: Items, CookingTimes, CookingTotalTimes. A lit one would cook its food and drop it.
        table.put("minecraft:campfire", new KeptItems(Set.of("Items"), 1, true));
        table.put("minecraft:soul_campfire", new KeptItems(Set.of("Items"), 1, true));
        // LecternBlockEntity: Book, Page.
        table.put("minecraft:lectern", new KeptItems(Set.of("Book"), 1, false));
        // JukeboxBlockEntity: RecordItem, ticks_since_song_started.
        table.put("minecraft:jukebox", new KeptItems(Set.of("RecordItem"), 1, false));
        // BrushableBlockEntity: item, or a LootTable instead, which goes; hit_direction.
        table.put("minecraft:suspicious_sand", new KeptItems(Set.of("item"), 0, false));
        table.put("minecraft:suspicious_gravel", new KeptItems(Set.of("item"), 0, false));
        return Map.copyOf(table);
    }

    /** 26.3's {@code EntityTypeIds}, each with its own save keys. */
    private static Map<String, Set<String>> decorationKeys() {
        var table = new HashMap<String, Set<String>>();
        // ArmorStand (LivingEntity's equipment, cleaned in Run.entity).
        table.put("minecraft:armor_stand", Set.of("equipment", "Invisible", "Small", "ShowArms", "DisabledSlots", "NoBasePlate", "Marker", "Pose"));
        // Mannequin (Avatar adds nothing): the skin and how it stands, and its label.
        table.put("minecraft:mannequin", Set.of("equipment", "profile", "hidden_layers", "main_hand", "pose", "immovable",
                "description", "hide_description"));
        // BlockAttachedEntity's block_pos; ItemFrame without its ItemDropChance; Painting's lower-case facing and variant.
        var frame = Set.of("block_pos", "Item", "ItemRotation", "Facing", "Invisible", "Fixed");
        table.put("minecraft:item_frame", frame);
        table.put("minecraft:glow_item_frame", frame);
        table.put("minecraft:painting", Set.of("block_pos", "facing", "variant"));
        table.put("minecraft:cushion", Set.of("block_pos", "color"));
        // Display, then each kind's own.
        var display = Set.of("transformation", "billboard", "interpolation_duration", "teleport_duration", "view_range",
                "shadow_radius", "shadow_strength", "width", "height", "glow_color_override", "brightness");
        table.put("minecraft:block_display", union(display, Set.of("block_state")));
        table.put("minecraft:item_display", union(display, Set.of("item", "item_display")));
        table.put("minecraft:text_display", union(display, Set.of("text", "line_width", "background", "text_opacity",
                "shadow", "see_through", "default_background", "alignment")));
        // Interaction without the attack and interaction it last recorded (a player and a time).
        table.put("minecraft:interaction", Set.of("width", "height", "response"));
        // No leash_knot: vanilla never saves one (EntityTypes.LEASH_KNOT is noSave), so a captured pack holds
        // none. A boat tied to a fence ties a new knot from its own "leash" (Run.leash).
        // Not the TNT, hopper, furnace, spawner or command block minecarts, nor the end crystal: they act.
        // AbstractMinecart: the block it shows and where; not HasTicked. A chest's contents go anyway (CONTAINER).
        var minecart = Set.of("DisplayState", "DisplayOffset", "FlippedRotation");
        table.put("minecraft:minecart", minecart);
        table.put("minecraft:chest_minecart", minecart);
        // AbstractBoat saves only its leash (VehicleEntity nothing).
        var boat = Set.of("leash");
        table.put("minecraft:bamboo_raft", boat);
        table.put("minecraft:bamboo_chest_raft", boat);
        for (var wood : List.of("acacia", "birch", "cherry", "dark_oak", "jungle", "mangrove", "oak", "pale_oak", "poplar", "spruce")) {
            table.put("minecraft:" + wood + "_boat", boat);
            table.put("minecraft:" + wood + "_chest_boat", boat);
        }
        return Map.copyOf(table);
    }

    /**
     * 26.3's mobs ({@code EntityTypes}: every {@code Mob} but the five {@link #MOBS} leaves out), each with its look's
     * keys. Keys a class reads that are not its own (an {@code Age} on a mob that never was a baby) are ignored by
     * loading, so families share one set.
     */
    private static Map<String, Set<String>> mobKeys() {
        // AgeableMob: a baby stays one while its age is negative; AgeLocked (a golden dandelion) stops it growing up.
        var age = Set.of("Age", "AgeLocked");
        // Zombies, piglins and the zoglin keep their own baby flag.
        var baby = Set.of("IsBaby");
        // VariantUtils.writeVariant's registry variant, and the sound variant beside it.
        var variant = Set.of("variant", "sound_variant");
        // Piglins and hoglins turn into zombified ones in the overworld unless immune; a builder may have made them so.
        var immune = Set.of("IsImmuneToZombification");
        var table = new HashMap<String, Set<String>>();
        java.util.function.BiConsumer<String, Set<String>> put = (id, keys) -> table.put("minecraft:" + id, keys);
        // Animals and other creatures.
        put.accept("allay", Set.of());
        put.accept("armadillo", keys(age, Set.of("state")));
        put.accept("axolotl", keys(age, Set.of("Variant")));
        put.accept("bat", Set.of("BatFlags"));
        put.accept("bee", keys(age, Set.of("HasNectar")));
        for (var id : List.of("camel", "camel_husk", "dolphin", "glow_squid", "squid", "happy_ghast", "nautilus", "ocelot",
                "polar_bear", "skeleton_horse", "zombie_horse", "sniffer", "strider", "turtle", "wandering_trader"))
            put.accept(id, age);
        // Cat and wolf: TamableAnimal's Sitting (not its owner), a collar.
        put.accept("cat", keys(age, variant, Set.of("CollarColor", "Sitting")));
        put.accept("wolf", keys(age, variant, Set.of("CollarColor", "Sitting")));
        for (var id : List.of("chicken", "cow", "pig", "frog")) put.accept(id, keys(age, variant));
        put.accept("zombie_nautilus", variant);
        // AbstractChestedHorse: the chest it shows (its Items go, see CONTAINER).
        for (var id : List.of("donkey", "mule")) put.accept(id, keys(age, Set.of("ChestedHorse")));
        for (var id : List.of("llama", "trader_llama")) put.accept(id, keys(age, Set.of("Variant", "ChestedHorse")));
        put.accept("horse", keys(age, Set.of("Variant")));
        put.accept("fox", keys(age, Set.of("Type", "Sitting", "Sleeping", "Crouching")));
        put.accept("goat", keys(age, Set.of("IsScreamingGoat", "HasLeftHorn", "HasRightHorn")));
        put.accept("hoglin", keys(age, immune));
        // Not its stew_effects: a suspicious stew is an item.
        put.accept("mooshroom", keys(age, Set.of("Type")));
        put.accept("panda", keys(age, Set.of("MainGene", "HiddenGene")));
        put.accept("parrot", keys(age, Set.of("Variant", "Sitting")));
        put.accept("rabbit", keys(age, Set.of("RabbitType")));
        put.accept("sheep", keys(age, Set.of("Color", "Sheared")));
        put.accept("tadpole", age);
        put.accept("cod", Set.of());
        put.accept("pufferfish", Set.of("PuffState"));
        put.accept("salmon", Set.of("type"));
        put.accept("tropical_fish", Set.of("Variant"));
        // A villager's type, profession and level, and its experience, without which an unemployed one forgets its
        // profession. Not its trades, gossip or food.
        put.accept("villager", keys(age, Set.of("VillagerData", "Xp")));
        put.accept("iron_golem", Set.of("PlayerCreated"));
        put.accept("snow_golem", Set.of("Pumpkin"));
        // Monsters.
        for (var id : List.of("blaze", "breeze", "cave_spider", "elder_guardian", "enderman", "endermite", "evoker", "ghast",
                "giant", "guardian", "illusioner", "parched", "pillager", "ravager", "silverfish", "skeleton", "spider", "stray",
                "vex", "vindicator", "witch", "wither_skeleton"))
            put.accept(id, Set.of());
        put.accept("bogged", Set.of("sheared"));
        put.accept("creeper", Set.of("powered"));
        for (var id : List.of("zombie", "husk", "drowned", "zombified_piglin", "zoglin")) put.accept(id, baby);
        put.accept("zombie_villager", keys(baby, Set.of("VillagerData")));
        put.accept("piglin", keys(baby, immune));
        put.accept("piglin_brute", immune);
        // AbstractCubeMob's size, capped in Run.entity: a crafted pack could ask for a slime as big as the camp.
        for (var id : List.of("slime", "magma_cube", "sulfur_cube")) put.accept(id, Set.of("Size"));
        put.accept("phantom", Set.of("size"));
        put.accept("shulker", Set.of("AttachFace", "Peek", "Color"));
        var withCommon = new HashMap<String, Set<String>>();
        table.forEach((id, keys) -> withCommon.put(id, union(MOB_COMMON_KEYS, keys)));
        return Map.copyOf(withCommon);
    }

    @SafeVarargs
    private static Set<String> keys(Set<String>... sets) {
        var all = new HashSet<String>();
        for (var set : sets) all.addAll(set);
        return Set.copyOf(all);
    }

    private static Map<String, Set<String>> merged(Map<String, Set<String>> a, Map<String, Set<String>> b) {
        var all = new HashMap<>(a);
        all.putAll(b);
        return Map.copyOf(all);
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        var all = new HashSet<>(a);
        all.addAll(b);
        return Set.copyOf(all);
    }

    /** Every key {@code id} keeps; for the report on what a pack may carry. */
    static Set<String> keptKeys(String id) {
        var own = ENTITY_KEYS.get(id);
        return own == null ? Set.of() : union(COMMON_KEYS, own);
    }

    /** Whether installing keeps an entity of this type. */
    public static boolean packable(net.minecraft.world.entity.EntityType<?> type) {
        return PACKABLE_ENTITIES.contains(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
    }

    private static Set<String> fences() {
        var ids = new HashSet<String>();
        for (var wood : List.of("oak", "acacia", "dark_oak", "pale_oak", "spruce", "birch", "jungle", "crimson", "warped",
                "mangrove", "bamboo", "cherry", "poplar"))
            ids.add("minecraft:" + wood + "_fence");
        ids.add("minecraft:nether_brick_fence");
        return Set.copyOf(ids);
    }

    private static Set<String> leashable() {
        var ids = new HashSet<String>();
        for (var id : DECORATIONS) if (id.endsWith("_boat") || id.endsWith("_raft")) ids.add(id);
        ids.addAll(MOBS);
        return Set.copyOf(ids);
    }

    /** For content that carries no map pictures (building files): every map id goes. */
    public static SanitizeReport sanitize(CompoundTag tile, SanitizeMode mode) { return sanitize(tile, mode, 0); }

    /**
     * {@code sheets}: how many map pictures the tile's pack carries (issue 151). A {@code filled_map} in an item frame
     * keeps its {@code map_id} only when that is the index of one of them; any other map id would name one of this
     * server's own maps, so it goes with the rest of the components.
     */
    public static SanitizeReport sanitize(CompoundTag tile, SanitizeMode mode, int sheets) {
        var run = new Run(mode, sheets);
        clampSize(tile);
        run.blocks(tile);
        run.entities(tile);
        return new SanitizeReport(run.removedBlocks, run.clearedContainers, run.strippedTexts, run.removedEntities, run.removedIds, run.clearedIds);
    }

    public static void checkTotals(Collection<CompoundTag> tiles) throws PackException {
        long blockEntities = 0, entities = 0, mobs = 0;
        for (var tile : tiles) {
            for (var block : tile.getListOrEmpty("blocks")) {
                if (block instanceof CompoundTag b && b.contains("nbt")) blockEntities++;
            }
            for (var entity : tile.getListOrEmpty("entities")) {
                entities += entity instanceof CompoundTag e ? withPassengers(e.getCompoundOrEmpty("nbt")) : 1;
                if (entity instanceof CompoundTag e) mobs += mobs(e.getCompoundOrEmpty("nbt"));
            }
        }
        if (blockEntities > MAX_BLOCK_ENTITIES)
            throw new PackException("大厅包里的方块实体太多：" + blockEntities + " 个，最多 " + MAX_BLOCK_ENTITIES + " 个");
        if (entities > MAX_ENTITIES)
            throw new PackException("大厅包里的实体太多：" + entities + " 个，最多 " + MAX_ENTITIES + " 个");
        if (mobs > MAX_MOBS)
            throw new PackException("大厅包里的生物太多：" + mobs + " 只，最多 " + MAX_MOBS + " 只");
    }

    /** The mobs among the entity and everything riding it. */
    static int mobs(CompoundTag nbt) {
        int n = MOBS.contains(entityId(nbt)) ? 1 : 0;
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) n += mobs(r);
        return n;
    }

    /** The entity and everything riding it, however deep. */
    static int withPassengers(CompoundTag nbt) {
        int n = 1;
        for (var rider : nbt.getListOrEmpty("Passengers")) n += rider instanceof CompoundTag r ? withPassengers(r) : 1;
        return n;
    }

    /**
     * Template positions are relative to the tile origin; anything outside the tile would land outside the pack's
     * bounds, possibly far away. Size is clamped for the same reason.
     */
    private static void clampSize(CompoundTag tile) {
        var size = tile.getListOrEmpty("size");
        var clamped = new ListTag();
        for (int i = 0; i < 3; i++) clamped.add(IntTag.valueOf(Math.clamp(size.getIntOr(i, 0), 0, TileKey.SIZE)));
        tile.put("size", clamped);
    }
    static boolean insideTile(ListTag pos) {
        if (pos.size() != 3) return false;
        for (int i = 0; i < 3; i++) {
            int v = pos.getIntOr(i, -1);
            if (v < 0 || v >= TileKey.SIZE) return false;
        }
        return true;
    }

    /** An entity's exact position may sit a little off its block (paintings, wall-hung frames), but not far. */
    static boolean nearTile(ListTag pos) {
        if (pos.size() != 3) return false;
        for (int i = 0; i < 3; i++) {
            double v = pos.getDoubleOr(i, Double.NaN);
            if (!(v >= -1 && v <= TileKey.SIZE + 1)) return false;
        }
        return true;
    }

    static String namespaced(String id) { return id.indexOf(':') < 0 ? "minecraft:" + id : id; }

    /** The entity's namespaced id, or empty when it has none. */
    private static String entityId(CompoundTag nbt) {
        var id = nbt.getStringOr("id", "");
        return id.isEmpty() ? "" : namespaced(id);
    }

    private static final class Run {
        final SanitizeMode mode;
        final int sheets;
        int removedBlocks, clearedContainers, strippedTexts, removedEntities;
        final Set<String> removedIds = new TreeSet<>(), clearedIds = new TreeSet<>();
        /** Tile-relative cells holding a fence in every palette, after {@link #blocks}. */
        final Set<List<Integer>> fences = new HashSet<>();

        Run(SanitizeMode mode, int sheets) { this.mode = mode; this.sheets = sheets; }

        private static List<Integer> cell(ListTag pos) { return List.of(pos.getIntOr(0, 0), pos.getIntOr(1, 0), pos.getIntOr(2, 0)); }

        void blocks(CompoundTag tile) {
            var palettes = new ArrayList<ListTag>();
            tile.getList("palette").ifPresent(palettes::add);
            tile.getList("palettes").ifPresent(all -> { for (var p : all) if (p instanceof ListTag list) palettes.add(list); });
            // Indices share meaning across palettes; an index is banned if any palette bans it.
            int size = palettes.stream().mapToInt(ListTag::size).min().orElse(0);
            var banned = new HashMap<Integer, String>();
            var names = new HashMap<Integer, String>();
            // Placing picks one palette at random, so an index whose palettes name different blocks keeps no items:
            // a shelf in one palette must not let a chest in another keep its contents.
            var mixed = new HashSet<Integer>();
            // A fence in every palette, so a leash tied to it finds one whichever palette is placed.
            var fence = new HashSet<Integer>();
            for (int i = 0; i < size; i++) fence.add(i);
            for (var palette : palettes) {
                for (int i = 0; i < size; i++) {
                    var name = namespaced(PackTiles.blockName(palette.getCompoundOrEmpty(i)));
                    var first = names.putIfAbsent(i, name);
                    if (first != null && !first.equals(name)) mixed.add(i);
                    if (BANNED_BLOCKS.contains(name)) banned.putIfAbsent(i, name);
                    if (!FENCES.contains(name)) fence.remove(i);
                }
            }
            var blocks = tile.getListOrEmpty("blocks");
            for (var it = blocks.iterator(); it.hasNext(); ) {
                var block = it.next() instanceof CompoundTag c ? c : null;
                int state = block == null ? -1 : block.getIntOr("state", -1);
                if (state < 0 || state >= size || !insideTile(block.getListOrEmpty("pos"))) {
                    // Malformed entries would fail or misbehave in StructureTemplate.load.
                    it.remove(); removedBlocks++;
                    continue;
                }
                var ban = banned.get(state);
                if (ban != null) { it.remove(); removedBlocks++; removedIds.add(ban); continue; }
                if (fence.contains(state)) fences.add(cell(block.getListOrEmpty("pos")));
                block.getCompound("nbt").ifPresent(nbt -> blockEntity(nbt, names.get(state), mixed.contains(state)));
            }
        }

        private static boolean holdsSomething(Tag removed) {
            return switch (removed) {
                case null -> false;
                case ListTag list -> !list.isEmpty();
                case CompoundTag compound -> !compound.isEmpty();
                case net.minecraft.nbt.StringTag(String value) -> !value.isEmpty();
                default -> true;
            };
        }

        /**
         * {@code blockName} decides, through {@link #BLOCKS_KEEPING_ITEMS}, which items stay. {@code mixed}: the
         * palettes name different blocks at this index (the first one's name is {@code blockName}, for the report);
         * then nothing is kept and vault state goes as if it were a vault.
         */
        void blockEntity(CompoundTag nbt, String blockName, boolean mixed) {
            var kept = mixed ? null : BLOCKS_KEEPING_ITEMS.get(blockName);
            boolean cleared = false;
            for (var key : CONTENTS) {
                if (kept != null && kept.keys().contains(key)) keepItems(nbt, key, kept.maxCount());
                // Only real contents count: an empty chest always carries an empty item list.
                else cleared |= holdsSomething(nbt.remove(key));
            }
            if (kept != null && kept.frozen() && mode == SanitizeMode.INSTALL && !nbt.getListOrEmpty("Items").isEmpty()) freezeCooking(nbt);
            for (var key : LIVING_STATE) nbt.remove(key);
            var id = namespaced(nbt.getStringOr("id", ""));
            if (mixed || id.equals("minecraft:vault") || "minecraft:vault".equals(blockName)) {
                // Not counted as an emptied container: every lobby has vaults, and builders put nothing in them.
                for (var key : VAULT_STATE) nbt.remove(key);
            }
            if (cleared) { clearedContainers++; clearedIds.add(blockName); }
            // 26.3 signs carry an op flag that lets click events run commands and resolve selectors.
            nbt.remove("allow_op_features");
            for (var side : List.of("front_text", "back_text")) {
                nbt.getCompound(side).ifPresent(text -> {
                    lines(text, "messages");
                    lines(text, "filtered_messages");
                });
            }
            text(nbt, "CustomName");
            // Components a block entity was placed with; they come back when the block is picked or broken.
            nbt.getCompound("components").ifPresent(this::components);
        }

        /** A single stack ({@code item}, {@code Book}, {@code RecordItem}) or a slotted list ({@code Items}), cleaned. */
        void keepItems(CompoundTag nbt, String key, int maxCount) {
            switch (nbt.get(key)) {
                case null -> { }
                case CompoundTag stack -> nbt.put(key, capped(item(stack, false), maxCount));
                case ListTag list -> {
                    var clean = new ListTag();
                    for (var element : list) {
                        if (!(element instanceof CompoundTag stack)) continue;
                        var out = capped(item(stack, false), maxCount);
                        // ContainerHelper's slot index; the loader skips one out of range.
                        if (stack.get("Slot") instanceof NumericTag slot) out.putByte("Slot", slot.byteValue());
                        clean.add(out);
                    }
                    nbt.put(key, clean);
                }
                default -> nbt.remove(key);
            }
        }

        /**
         * Food on an installed campfire is decoration and stays (issue 158). {@code CampfireBlockEntity.cookTick}
         * drops a slot's food once its progress reaches its total; with the total at {@code Integer.MAX_VALUE} that
         * takes 2³¹ ticks (over three years of uptime) and never overflows first. Only {@code placeFood} sets them
         * again, for food a player puts on; lighting or dousing leaves them as they are. Drafts keep vanilla cooking.
         */
        private static void freezeCooking(CompoundTag nbt) {
            var progress = new int[CAMPFIRE_SLOTS];
            var total = new int[CAMPFIRE_SLOTS];
            Arrays.fill(total, Integer.MAX_VALUE);
            nbt.putIntArray("CookingTimes", progress);
            nbt.putIntArray("CookingTotalTimes", total);
        }

        private static CompoundTag capped(CompoundTag stack, int maxCount) {
            if (maxCount > 0 && stack.get("count") instanceof NumericTag count && count.intValue() > maxCount) stack.putInt("count", maxCount);
            return stack;
        }

        void entities(CompoundTag tile) {
            var entities = tile.getListOrEmpty("entities");
            for (var it = entities.iterator(); it.hasNext(); ) {
                var entry = it.next() instanceof CompoundTag c ? c : null;
                var nbt = entry == null ? null : entry.getCompound("nbt").orElse(null);
                var id = nbt == null ? "" : entityId(nbt);
                if (id.isEmpty() || !insideTile(entry.getListOrEmpty("blockPos")) || !nearTile(entry.getListOrEmpty("pos"))) {
                    // Outside the tile, or nothing vanilla could spawn (a passenger captured apart from its vehicle by
                    // an older build): dropped as malformed, not reported as unsafe content.
                    it.remove(); removedEntities += nbt == null ? 1 : withPassengers(nbt);
                    continue;
                }
                if (!keep(nbt, id, 0)) it.remove();
            }
        }

        /**
         * Whether the entity stays; if it does, it and its passengers are cleaned. A removed one is counted.
         * {@code depth}: how many vehicles it rides, 0 for one standing on its own.
         */
        boolean keep(CompoundTag nbt, String id, int depth) {
            if (!PACKABLE_ENTITIES.contains(id)) {
                removedEntities += withPassengers(nbt); removedIds.add(id);
                return false;
            }
            if (mode == SanitizeMode.INSTALL && hasTag(nbt, MarkerTags.MARKER)) {
                removedEntities += withPassengers(nbt);
                return false;
            }
            entity(nbt, id, depth);
            return true;
        }

        /**
         * Only the keys {@link #ENTITY_KEYS} lists for {@code id} stay, and those that carry text or items are cleaned.
         * UUIDs of entities in the template stay: {@code PackPlacer} drops them, as {@code StructureTemplate} does.
         * A passenger loses its own here, since nothing else would.
         */
        void entity(CompoundTag nbt, String id, int depth) {
            // A chest's contents are reported before the whitelist would drop them unseen.
            boolean cleared = false;
            for (var key : CONTAINER) cleared |= holdsSomething(nbt.remove(key));
            if (cleared) { clearedContainers++; clearedIds.add(id); }
            var own = ENTITY_KEYS.get(id);
            var stand = standData(nbt, id);
            for (var key : List.copyOf(nbt.keySet()))
                if (!COMMON_KEYS.contains(key) && !own.contains(key)) nbt.remove(key);
            if (stand != null) {
                var data = new CompoundTag();
                data.put(StandData.KEY, stand);
                nbt.put("data", data);
            }
            tags(nbt);
            passengers(nbt, depth);
            text(nbt, "CustomName");
            if (id.equals("minecraft:text_display")) text(nbt, "text");
            // A mannequin's label under its feet; its profile (the skin) is display data, like a player head's.
            if (id.equals("minecraft:mannequin")) text(nbt, "description");
            leash(nbt, id);
            // A pack's mobs are there to stay: an endermite would otherwise wear itself out in two minutes.
            if (MOBS.contains(id)) nbt.putBoolean("PersistenceRequired", true);
            // Vanilla clamps a cube mob to 127 (a slime 66 blocks wide); keep it to what spawn eggs and nature make.
            capSize(nbt, "Size", MAX_CUBE_SIZE);
            capSize(nbt, "size", MAX_PHANTOM_SIZE);
            // Armor stands, mannequins and mobs keep equipment as {slot: stack}; frames use "Item", item displays "item".
            nbt.getCompound("equipment").ifPresent(equipment -> {
                for (var slot : List.copyOf(equipment.keySet())) {
                    var stack = equipment.getCompound(slot);
                    if (stack.isPresent()) equipment.put(slot, item(stack.get(), false));
                    else equipment.remove(slot);
                }
            });
            boolean frame = PackMapIO.FRAMES.contains(id);
            for (var key : List.of("Item", "item"))
                nbt.getCompound(key).ifPresent(stack -> nbt.put(key, item(stack, frame && key.equals("Item"))));
        }

        /**
         * A marker armor stand's person stand settings (design 自定义假人 7), only the fields {@link StandData} defines,
         * read leniently and written again, the gear's items cleaned like an armor stand's equipment; null for any other
         * entity, or a marker without settings. Installing drops markers before this ({@link #keep}).
         */
        private CompoundTag standData(CompoundTag nbt, String id) {
            if (!id.equals("minecraft:armor_stand") || !hasTag(nbt, MarkerTags.MARKER)) return null;
            var tag = nbt.getCompoundOrEmpty("data").getCompound(StandData.KEY).orElse(null);
            if (tag == null) return null;
            var clean = StandData.sanitize(tag, stack -> item(stack, false));
            return clean.isEmpty() ? null : clean;
        }

        private static void capSize(CompoundTag nbt, String key, int max) {
            if (nbt.get(key) instanceof NumericTag size) nbt.putInt(key, Math.clamp(size.intValue(), 0, max));
        }

        /**
         * Of our {@code ror.*} tags, only lobby bindings ({@link MarkerTags#lobbyBinding}) stay, in every mode: a
         * draft rebuilds its plan from them, and installing checks them against the pack's plan
         * ({@code PlanWorldChecks.reconcile}). The rest is the mod's own bookkeeping in a match world (a monster form's
         * mount, a summon's owner), which a captured entity may still carry and the mod would act on. Other tags stay.
         * Not counted in the report: the tags are invisible and their entity stays as it looks.
         */
        void tags(CompoundTag nbt) {
            var tags = nbt.getListOrEmpty("Tags");
            tags.removeIf(t -> t.asString().filter(tag -> MarkerTags.ours(tag) && !MarkerTags.lobbyBinding(tag)).isPresent());
        }

        /**
         * A boat or a mob tied to a fence stays tied (issue 158). {@code Leashable.LeashData.CODEC} stores either
         * {@code {UUID}} (an entity holder) or a block position, an int array; {@code restoreLeashFromSave} ties the
         * second to {@code LeashFenceKnotEntity.getOrCreateKnot} on the entity's first tick, without looking for a
         * fence, and drops a lead after 100 ticks when the first finds nobody. So only a block position is kept, made
         * tile-relative by {@code PackCapture} and world again by {@code PackPlacer}, and only one at a cell of this
         * tile that is a fence in every palette: placing puts a tile's blocks before its entities, so the fence is
         * there, and a knot whose fence is gone would fall and drop the lead.
         */
        void leash(CompoundTag nbt, String id) {
            var leash = nbt.remove("leash");
            if (!LEASHABLE_ENTITIES.contains(id) || !(leash instanceof IntArrayTag pos) || pos.size() != 3) return;
            var at = pos.getAsIntArray();
            if (fences.contains(List.of(at[0], at[1], at[2]))) nbt.put("leash", pos);
        }

        /**
         * Riders stay when they are allowed themselves, do not hang on a block (issue 158) and stack no higher than
         * {@link #MAX_RIDER_DEPTH}; one that goes takes its own riders along.
         */
        void passengers(CompoundTag nbt, int depth) {
            var riders = nbt.remove("Passengers");
            if (!(riders instanceof ListTag list)) return;
            var kept = new ListTag();
            for (var element : list) {
                var rider = element instanceof CompoundTag c ? c : null;
                var id = rider == null ? "" : entityId(rider);
                if (id.isEmpty() || depth >= MAX_RIDER_DEPTH) { removedEntities += rider == null ? 1 : withPassengers(rider); continue; }
                if (ATTACHED_ENTITIES.contains(id)) { removedEntities += withPassengers(rider); removedIds.add(id); continue; }
                if (!keep(rider, id, depth + 1)) continue;
                rider.remove("UUID");
                kept.add(rider);
            }
            if (!kept.isEmpty()) nbt.put("Passengers", kept);
        }

        /** {@code framed}: the stack an item frame shows, where a map's picture is seen. */
        CompoundTag item(CompoundTag stack, boolean framed) {
            var out = new CompoundTag();
            var itemId = stack.get("id");
            if (itemId != null) out.put("id", itemId.copy());
            var count = stack.get("count");
            if (count != null) out.put("count", count.copy());
            stack.getCompound("components").ifPresent(components -> {
                var kept = components.copy();
                components(kept);
                if (framed && PackMapIO.FILLED_MAP.equals(namespaced(stack.getStringOr("id", "")))) {
                    // Written under the one spelling PackMapIO reads.
                    int sheet = components.getInt(PackMapIO.MAP_ID).or(() -> components.getInt("map_id")).orElse(-1);
                    if (sheet >= 0 && sheet < sheets) kept.putInt(PackMapIO.MAP_ID, sheet);
                }
                if (!kept.isEmpty()) out.put("components", kept);
            });
            return out;
        }

        void components(CompoundTag components) {
            for (var key : List.copyOf(components.keySet())) {
                var name = namespaced(key.startsWith("!") ? key.substring(1) : key);
                if (!ITEM_COMPONENTS.contains(name)) components.remove(key);
                else if (key.startsWith("!")) continue;
                else if (TEXT_COMPONENTS.contains(name)) text(components, key);
                else if (name.equals(WRITTEN_BOOK)) book(components, key, this::writtenBook);
                else if (name.equals(WRITABLE_BOOK)) book(components, key, this::writableBook);
                else if (name.equals(TRIM)) trim(components, key);
            }
        }

        /**
         * {@code ArmorTrim}: a material and a pattern, each kept only as a registry id. The codec also takes either
         * inline ({@code RegistryCodecs.holder}), and an inline one carries its own description, a full text component
         * a click event could hide in; such a trim goes whole. Unknown keys go.
         */
        private static void trim(CompoundTag components, String key) {
            if (components.get(key) instanceof CompoundTag trim && trim.get("material") instanceof StringTag material
                    && trim.get("pattern") instanceof StringTag pattern) {
                var kept = new CompoundTag();
                kept.put("material", material.copy());
                kept.put("pattern", pattern.copy());
                components.put(key, kept);
            } else components.remove(key);
        }

        private static void book(CompoundTag components, String key, java.util.function.Function<CompoundTag, CompoundTag> clean) {
            if (components.get(key) instanceof CompoundTag content) components.put(key, clean.apply(content));
            else components.remove(key);
        }

        /**
         * {@code WrittenBookContent}: title (a filterable string), author, generation, pages (filterable text
         * components), resolved. Pages go through the sign's text cleaning, raw and filtered alike; {@code resolved}
         * is forced so a lectern never resolves them ({@code LecternBlockEntity.resolveBook}, an op-only block).
         * Unknown keys go; a page of the wrong shape or too large goes alone rather than failing the whole item.
         */
        CompoundTag writtenBook(CompoundTag content) {
            var out = new CompoundTag();
            out.put("title", filterable(content.get("title"), t -> plain(t, BOOK_TITLE)).orElse(StringTag.valueOf("")));
            out.putString("author", plain(content.get("author"), BOOK_AUTHOR).map(StringTag::value).orElse(""));
            if (content.get("generation") instanceof NumericTag generation)
                out.putInt("generation", Math.clamp(generation.intValue(), 0, BOOK_GENERATION));
            // A component is a string, a compound or a list (ComponentSerialization.CODEC); anything else is no page.
            out.put("pages", pages(content.get("pages"), page -> !(page instanceof StringTag || page instanceof CompoundTag || page instanceof ListTag)
                    || page.toString().length() > WRITTEN_PAGE_SNBT ? Optional.empty() : Optional.of(clean(page))));
            out.putBoolean("resolved", true);
            return out;
        }

        /** {@code WritableBookContent}: pages of plain strings, at most 1024 characters each, cut to that. */
        CompoundTag writableBook(CompoundTag content) {
            var out = new CompoundTag();
            out.put("pages", pages(content.get("pages"), page -> plain(page, WRITABLE_PAGE).map(Tag.class::cast)));
            return out;
        }

        /** At most {@link #BOOK_PAGES}, each as {@link Filterable}; pages that do not fit are skipped. */
        private static ListTag pages(Tag pages, java.util.function.Function<Tag, Optional<Tag>> value) {
            var out = new ListTag();
            if (!(pages instanceof ListTag list)) return out;
            for (var page : list) {
                if (out.size() >= BOOK_PAGES) break;
                filterable(page, value).ifPresent(out::add);
            }
            return out;
        }

        /**
         * {@code Filterable.codec}: {@code {raw, filtered?}}, or the bare value standing for {@code raw}. A text
         * component can be a compound too, so a compound with {@code raw} is the full form.
         */
        private static Optional<Tag> filterable(Tag tag, java.util.function.Function<Tag, ? extends Optional<? extends Tag>> value) {
            if (tag == null) return Optional.empty();
            if (!(tag instanceof CompoundTag full) || !full.contains("raw")) return value.apply(tag).map(Tag.class::cast);
            var raw = value.apply(full.get("raw"));
            if (raw.isEmpty()) return Optional.empty();
            var out = new CompoundTag();
            out.put("raw", raw.get());
            if (full.contains("filtered")) {
                var filtered = value.apply(full.get("filtered"));
                if (filtered.isEmpty()) return Optional.empty();
                out.put("filtered", filtered.get());
            }
            return Optional.of(out);
        }

        /** A string, cut to {@code max} characters; anything else is no plain text. */
        private static Optional<StringTag> plain(Tag tag, int max) {
            if (!(tag instanceof StringTag(String value))) return Optional.empty();
            return Optional.of(StringTag.valueOf(value.length() > max ? value.substring(0, max) : value));
        }

        void lines(CompoundTag side, String key) {
            side.getList(key).ifPresent(lines -> {
                var clean = new ListTag();
                for (var line : lines) clean.add(clean(line));
                side.put(key, clean);
            });
        }

        void text(CompoundTag owner, String key) {
            var value = owner.get(key);
            if (value != null) owner.put(key, clean(value));
        }

        Tag clean(Tag text) {
            var safe = TextSanitizer.sanitize(text);
            if (!safe.equals(text)) strippedTexts++;
            return safe;
        }

        static boolean hasTag(CompoundTag nbt, String tag) {
            for (var t : nbt.getListOrEmpty("Tags")) if (t.asString().filter(tag::equals).isPresent()) return true;
            return false;
        }
    }
}
