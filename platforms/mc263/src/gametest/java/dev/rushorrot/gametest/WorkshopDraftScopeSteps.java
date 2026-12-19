package dev.rushorrot.gametest;

import static dev.rushorrot.gametest.WorkshopGameTest.enter;
import static dev.rushorrot.gametest.WorkshopGameTest.packet;
import static dev.rushorrot.gametest.WorkshopGameTest.tables;
import static dev.rushorrot.gametest.WorkshopGameTest.workshop;

import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.workshop.Toolkit;
import dev.rushorrot.permission.DraftCommandScope;
import dev.rushorrot.permission.RushOrRotPermissions;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyEnvironment;
import dev.rushorrot.core.lobby.plan.PackEnvironment;
import dev.rushorrot.world.DraftLevel;
import dev.rushorrot.world.LobbyDimension;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Vec3i;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundSetStructureBlockPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.block.state.properties.StructureMode;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/**
 * The 2 levels a builder holds in their draft and how far they reach (issue 145): B, a builder who is no operator,
 * builds in draft2 with game-master commands that touch nothing outside it, nor do the command blocks B places; A, a
 * real 2-level operator, is not bound by any of it. The draft's weather, time, difficulty and allowed game rules are
 * its own, by command and from the toolbox, and still there once the draft has been unloaded and opened again. Both
 * are builders in camp when these steps start and end.
 */
final class WorkshopDraftScopeSteps {
    private WorkshopDraftScopeSteps() {}

    private static final String PROBE_TAG = "ror_scope_probe";
    private static final String TEAM = "ror_scope_team";
    private static final String PORTAL_TAG = "ror_scope_portal";
    private static final Identifier TEMPLATE = Identifier.fromNamespaceAndPath("rush_or_rot", "draft_scope_probe");
    private static final Vec3i TEMPLATE_SIZE = new Vec3i(2, 2, 2);
    private static final Identifier VANILLA_TEMPLATE = Identifier.withDefaultNamespace("igloo/top");

    private static final class State {
        ServerLevel lobby, draft;
        BlockPos at;
        Vec3 aInCamp;
        int bPackets, aPackets, events;
        double border;
        /** The server's (vanilla overworld's and camp's) weather, difficulty and day before B changes the draft's. */
        boolean raining, thundering;
        Difficulty serverDifficulty, lobbyDifficulty;
        net.minecraft.world.scores.PlayerTeam team;
        long overworldClock, lobbyClock;
    }

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        sequence.thenWaitUntil(() -> f.await(tables(f.b.player) == 1 && !PlayerProfiles.building(f.a.player) && !PlayerProfiles.building(f.b.player),
                        "Both builders are in camp"))
                .thenExecute(() -> {
                    s.lobby = LobbyWorld.open(f.server).holdingLevel();
                    // Lobbies refuse every block write; a marker the probe commands summon shows whether a command got there.
                    s.lobby.setChunkForced(0, 0, true);
                    test.assertValueEqual(probes(s.lobby), 0, "No probe in camp yet");
                    test.assertFalse(RushOrRotPermissions.isRealOp(f.b.player, RushOrRotPermissions.OP_GAMEMASTER), "B is no operator");
                    test.assertFalse(f.b.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER), "B has no game-master level in camp");
                    s.events = f.b.client.packets().size();
                    var refusal = workshop(f).enter(f.b.player, "draft2");
                    test.assertTrue(refusal.isEmpty(), "B enters draft2: " + refusal.orElse(""));
                    f.b.acknowledge();
                    s.draft = (ServerLevel) f.b.player.level();
                    test.assertTrue(PlayerProfiles.building(f.b.player) && LobbyDimension.isWorkshop(s.draft), "B builds in draft2");
                    // A new draft's environment: noon, clear, peaceful, day and weather standing still.
                    var draft = (DraftLevel) s.draft;
                    test.assertValueEqual(LobbyEnvironment.timeOfDay(draft), 6000, "A new draft starts at noon");
                    test.assertValueEqual(LobbyEnvironment.weather(draft), PackEnvironment.Weather.CLEAR, "…clear");
                    test.assertValueEqual(draft.getDifficulty(), Difficulty.PEACEFUL, "…peaceful");
                    test.assertFalse(draft.getGameRules().get(GameRules.ADVANCE_TIME) || draft.getGameRules().get(GameRules.ADVANCE_WEATHER),
                            "…with day and weather standing still");
                    test.assertFalse(draft.getGameRules().get(GameRules.SPAWN_MOBS) || draft.getGameRules().get(GameRules.ALLOW_ENTERING_NETHER_USING_PORTALS),
                            "…and the lobby's other rules");
                    test.assertFalse(draft.getGameRules().get(GameRules.GLOBAL_SOUND_EVENTS), "…and no sound of the draft reaches the whole server");
                    // Vanilla sees 2 levels, the mod's own checks never do.
                    test.assertTrue(f.b.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER), "B holds 2 levels in the draft");
                    test.assertFalse(RushOrRotPermissions.hasReal(f.b.player.createCommandSourceStack(), RushOrRotPermissions.OP_GAMEMASTER),
                            "…which no Rush or Rot check counts");
                    test.assertTrue(Commands.getParseException(f.server.getCommands().getDispatcher().parse("ror admin status",
                            f.b.player.createCommandSourceStack())) != null, "/ror admin stays closed to B");
                    test.assertValueEqual(permissionLevelEvent(f.b, s.events), 26, "The client is told 2 levels once B stands in the draft");
                    test.assertTrue(f.b.player.canUseGameMasterBlocks(), "Creative B may use command blocks in the draft");
                    // A console line typed while the server starts is read with a source built before any level existed;
                    // vanilla runs it with no level, and the draft gate must not take the server down over it.
                    var early = new CommandSourceStack(f.server, Vec3.ZERO, Vec2.ZERO, null, LevelBasedPermissionSet.OWNER,
                            Component.literal("Server"), f.server);
                    test.assertFalse(DraftCommandScope.restricted(early), "A source with no level is in no draft");
                    f.server.getCommands().performPrefixedCommand(early, "list");
                })
                // Entities summoned before the chunks around B have their entities loaded would neither tick nor be found.
                .thenWaitUntil(() -> f.await(entitiesLoaded(s.draft, f.b.player.blockPosition()), "draft2's entities around B are loaded"))
                .thenExecute(() -> {
                    s.at = f.b.player.blockPosition().above(3);
                    s.aInCamp = f.a.player.position();
                    s.border = s.draft.getWorldBorder().getSize();
                    s.raining = f.server.getWeatherData().isRaining();
                    s.thundering = f.server.getWeatherData().isThundering();
                    s.serverDifficulty = f.server.getWorldData().getDifficulty();
                    s.lobbyDifficulty = s.lobby.getDifficulty();
                    s.overworldClock = clock(f.server.overworld());
                    s.lobbyClock = clock(s.lobby);
                    s.bPackets = f.b.client.packets().size();
                    s.aPackets = f.a.client.packets().size();
                    // Selectors and names find nobody outside the draft: A stays in camp.
                    packet(f.b.player, "tp @a @s");
                    packet(f.b.player, "tp " + f.a.profile.name() + " " + coords(s.at));
                    packet(f.b.player, "gamemode spectator");
                    packet(f.b.player, "fill " + coords(s.at) + " " + coords(s.at.above()) + " minecraft:gold_block");
                    // An ender pearl owned by A lands in the draft: A is not pulled in, though A is a real operator who may
                    // walk in from anywhere; a pearl from a draft never carries its owner across levels.
                    var owner = net.minecraft.core.UUIDUtil.uuidToIntArray(f.a.player.getUUID());
                    packet(f.b.player, "summon minecraft:ender_pearl " + center(s.at.above(3)) + " {Motion:[0.0,-1.0,0.0],Owner:[I;"
                            + owner[0] + "," + owner[1] + "," + owner[2] + "," + owner[3] + "]}");
                    // An entity loaded in the draft joins no team of the server's.
                    s.team = f.server.getScoreboard().addPlayerTeam(TEAM);
                    packet(f.b.player, "summon minecraft:armor_stand " + center(s.at.offset(-2, 0, 0)) + " {NoGravity:1b,Team:\"" + TEAM
                            + "\",Tags:[\"" + TEAM + "\"]}");
                    // Nothing in a draft starts a portal's teleport, which would build a platform in the real End.
                    var portal = s.at.offset(2, 0, 0);
                    packet(f.b.player, "setblock " + coords(portal) + " minecraft:gold_block");
                    packet(f.b.player, "setblock " + coords(portal.above()) + " minecraft:end_portal");
                    packet(f.b.player, "summon minecraft:item " + center(portal.above()) + " {Item:{id:\"minecraft:stone\",count:1},PickupDelay:32767,Tags:[\""
                            + PORTAL_TAG + "\"]}");
                    // Other dimensions, server-wide state and the mod's own administration stay out of reach.
                    packet(f.b.player, "execute in " + s.lobby.dimension().identifier() + " run " + probe(s.lobby));
                    packet(f.b.player, "scoreboard objectives add ror_scope dummy");
                    packet(f.b.player, "ror admin status");
                    packet(f.b.player, "worldborder set 10");
                    // The draft's own environment; game rules only from the allow list.
                    packet(f.b.player, "weather rain");
                    packet(f.b.player, "time set night");
                    packet(f.b.player, "difficulty easy");
                    packet(f.b.player, "gamerule advance_time true");
                    packet(f.b.player, "gamerule reduced_debug_info true");
                    packet(f.b.player, "gamerule send_command_feedback false");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.isLobby((ServerLevel) f.a.player.level()) && f.a.player.position().distanceToSqr(s.aInCamp) < 1e-6,
                            "/tp @a, /tp <name> and an ender pearl owned by A do not reach A in camp: A is in "
                            + f.a.player.level().dimension().identifier() + " at " + f.a.player.position() + ", was at " + s.aInCamp
                            + "; B's chat " + chat(f.b, s.bPackets));
                    test.assertTrue(s.draft.getEntities(EntityTypes.ENDER_PEARL, e -> true).isEmpty(), "…though the pearl landed");
                    var stands = s.draft.getEntities(EntityTypes.ARMOR_STAND, e -> e.entityTags().contains(TEAM));
                    test.assertValueEqual(stands.size(), 1, "B summoned an armor stand naming a team: stands near it "
                            + s.draft.getEntities(EntityTypes.ARMOR_STAND, e -> e.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(s.at)) < 100)
                                    .stream().map(e -> e.position() + " " + e.entityTags() + " removed=" + e.getRemovalReason()).toList());
                    test.assertFalse(s.team.getPlayers().contains(stands.getFirst().getStringUUID()), "…which the server's team did not take in");
                    test.assertTrue(stands.getFirst().getTeam() == null, "…so it belongs to no team");
                    var items = s.draft.getEntities(EntityTypes.ITEM, e -> e.entityTags().contains(PORTAL_TAG));
                    test.assertValueEqual(items.size(), 1, "An item lies in the draft's end portal");
                    test.assertTrue(s.draft.getBlockState(s.at.offset(2, 1, 0)).is(Blocks.END_PORTAL)
                            && items.getFirst().getBoundingBox().intersects(new net.minecraft.world.phys.AABB(s.at.offset(2, 1, 0))), "…inside the portal block");
                    test.assertTrue(items.getFirst().portalProcess == null, "…and never starts the portal's teleport");
                    f.a.acknowledge();
                    stands.forEach(net.minecraft.world.entity.Entity::discard);
                    items.forEach(net.minecraft.world.entity.Entity::discard);
                    f.server.getScoreboard().removePlayerTeam(s.team);
                    for (int dy = 0; dy <= 1; dy++) s.draft.setBlockAndUpdate(s.at.offset(2, dy, 0), Blocks.AIR.defaultBlockState());
                    test.assertValueEqual(f.b.player.gameMode.getGameModeForPlayer(), GameType.SPECTATOR, "B switches to spectator by command");
                    test.assertTrue(s.draft.getBlockState(s.at).is(Blocks.GOLD_BLOCK) && s.draft.getBlockState(s.at.above()).is(Blocks.GOLD_BLOCK),
                            "B fills in the draft");
                    test.assertValueEqual(probes(s.lobby), 0, "execute in another dimension reaches nothing there");
                    test.assertTrue(f.server.getScoreboard().getObjective("ror_scope") == null, "/scoreboard is refused");
                    test.assertValueEqual(s.draft.getWorldBorder().getSize(), s.border, "/worldborder is refused");
                    var draft = (DraftLevel) s.draft;
                    test.assertValueEqual(LobbyEnvironment.weather(draft), PackEnvironment.Weather.RAIN, "/weather rain rains in the draft");
                    int time = LobbyEnvironment.timeOfDay(draft);
                    test.assertTrue(time >= 13000 && time < 13100, "/time set night is the draft's: " + time);
                    test.assertValueEqual(draft.getDifficulty(), Difficulty.EASY, "/difficulty easy is the draft's");
                    test.assertTrue(LobbyEnvironment.dayCycleRunning(draft), "/gamerule advance_time turns the draft's day");
                    test.assertFalse(draft.getGameRules().get(GameRules.REDUCED_DEBUG_INFO), "/gamerule reduced_debug_info is refused");
                    test.assertTrue(draft.getGameRules().get(GameRules.SEND_COMMAND_FEEDBACK), "/gamerule send_command_feedback is refused");
                    test.assertFalse(f.server.getGameRules().get(GameRules.REDUCED_DEBUG_INFO) || !f.server.getGameRules().get(GameRules.SEND_COMMAND_FEEDBACK),
                            "…on the server too");
                    test.assertValueEqual(lastDifficulty(f.b, s.bPackets), Difficulty.EASY, "B's client is told the draft's difficulty");
                    serverUnchanged(test, f, s);
                    test.assertTrue(lastDifficulty(f.a, s.aPackets) == null, "A in camp is told no difficulty change");
                    var chat = chat(f.b, s.bPackets);
                    test.assertTrue(chat.stream().filter(DraftCommandScope.REFUSAL::equals).count() >= 4,
                            "Refused commands say why: " + chat);
                    test.assertTrue(chat.stream().anyMatch(line -> line.contains("本草稿")), "…and so does the other dimension: " + chat);

                    packet(f.b.player, "gamemode creative");
                    // A joins the same draft: other builders there are in reach.
                    enter(test, f, "draft2");
                    f.a.player.teleportTo(s.draft, f.b.player.getX() + 3, f.b.player.getY(), f.b.player.getZ() + 3, java.util.Set.of(), 0, 0, true);
                    f.a.acknowledge();
                    test.assertTrue(f.a.player.position().distanceToSqr(f.b.player.position()) > 1, "A stands apart from B");
                    packet(f.b.player, "tp @a @s");
                    // Command blocks B places run with 2 levels of their own and are bound to the draft all the same.
                    var block = s.at.above(3);
                    packet(f.b.player, "setblock " + coords(block) + " minecraft:command_block{Command:'execute in "
                            + s.lobby.dimension().identifier() + " run " + probe(s.lobby) + "'}");
                    packet(f.b.player, "setblock " + coords(block.above()) + " minecraft:command_block{Command:'setblock "
                            + coords(block.above(3)) + " minecraft:gold_block'}");
                    packet(f.b.player, "setblock " + coords(block.above(5)) + " minecraft:structure_block[mode=save]");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertTrue(f.a.player.level() == s.draft && f.a.player.position().distanceToSqr(f.b.player.position()) < 1e-3,
                            "/tp @a @s brings the other builder in the same draft");
                    var block = s.at.above(3);
                    var escape = (CommandBlockEntity) s.draft.getBlockEntity(block);
                    var local = (CommandBlockEntity) s.draft.getBlockEntity(block.above());
                    test.assertTrue(escape != null && escape.getCommandBlock().getCommand().startsWith("execute in"), "B placed the escaping command block");
                    test.assertTrue(local != null, "B placed the local command block");
                    int aChat = f.a.client.packets().size();
                    escape.getCommandBlock().performCommand(s.draft);
                    local.getCommandBlock().performCommand(s.draft);
                    test.assertTrue(s.draft.getBlockState(block.above(3)).is(Blocks.GOLD_BLOCK), "A command block works in the draft");
                    test.assertValueEqual(probes(s.lobby), 0, "…but cannot reach another dimension");
                    test.assertTrue(chat(f.a, aChat).stream().anyMatch(line -> line.startsWith("[@: ")),
                            "An operator in the same draft reads what its command blocks report: " + chat(f.a, aChat));
                    // A builder's structure block saves into the draft's own templates, never the server's.
                    var structure = block.above(5);
                    test.assertTrue(s.draft.getBlockEntity(structure) instanceof StructureBlockEntity, "B placed a structure block");
                    f.b.player.connection.handleSetStructureBlock(new ServerboundSetStructureBlockPacket(structure, StructureBlockEntity.UpdateType.SAVE_AREA,
                            StructureMode.SAVE, TEMPLATE.toString(), new BlockPos(0, -5, 0), TEMPLATE_SIZE, Mirror.NONE, Rotation.NONE, "",
                            false, false, false, true, 1f, 0L));
                    var saved = s.draft.getStructureTemplateManager().get(TEMPLATE);
                    test.assertTrue(saved.isPresent() && saved.get().getSize().equals(TEMPLATE_SIZE), "B's structure block saves a template in the draft");
                    test.assertTrue(java.nio.file.Files.isRegularFile(draftTemplateFile(f, TEMPLATE)), "…written to the draft's own folder");
                    test.assertTrue(f.server.getStructureTemplateManager().get(TEMPLATE).isEmpty(), "…not among the server's templates");
                    test.assertFalse(java.nio.file.Files.exists(f.server.getWorldPath(LevelResource.GENERATED_DIR)
                            .resolve(TEMPLATE.getNamespace()).resolve("structure").resolve(TEMPLATE.getPath() + ".nbt")), "…nor in the world's folder");
                    workshop(f).level("draft1").ifPresent(other ->
                            test.assertTrue(other.getStructureTemplateManager().get(TEMPLATE).isEmpty(), "Another draft does not see it"));
                    // Even under a vanilla name what a draft saves stays in it; here kept in memory, as a powered structure block does.
                    var vanilla = f.server.getStructureTemplateManager().get(VANILLA_TEMPLATE).orElseThrow().getSize();
                    test.assertFalse(vanilla.equals(TEMPLATE_SIZE), "The vanilla template differs from the draft's copy");
                    test.assertTrue(StructureBlockEntity.saveStructure(s.draft, VANILLA_TEMPLATE, block, TEMPLATE_SIZE, true, "", false, List.of()),
                            "A draft saves under a vanilla name");
                    test.assertValueEqual(s.draft.getStructureTemplateManager().get(VANILLA_TEMPLATE).orElseThrow().getSize(), TEMPLATE_SIZE,
                            "…which the draft then loads");
                    test.assertValueEqual(f.server.getStructureTemplateManager().get(VANILLA_TEMPLATE).orElseThrow().getSize(), vanilla,
                            "…while every other world keeps vanilla's");
                    // A real 2-level operator in the same draft is not bound by any of it.
                    packet(f.a.player, "execute in " + s.lobby.dimension().identifier() + " run " + probe(s.lobby));
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    test.assertValueEqual(probes(s.lobby), 1, "A real operator's command reaches the lobby from a draft");
                    for (var marker : s.lobby.getEntities(EntityTypes.MARKER, e -> e.entityTags().contains(PROBE_TAG))) marker.discard();
                    s.lobby.setChunkForced(0, 0, false);
                    for (int dy = 0; dy <= 8; dy++) s.draft.setBlockAndUpdate(s.at.above(dy), Blocks.AIR.defaultBlockState());
                    // The toolbox's environment page works the same calls.
                    f.b.player.getInventory().setSelectedSlot(Toolkit.TOOLBOX_SLOT);
                    // Maps (issue 148): a map id means the draft's own map or none, so a round's map cannot be read or
                    // marked from a draft, nor framed into the camp by a pack; ids stay the server's, never shared.
                    var overworld = f.server.overworld();
                    var draft = s.draft;
                    var roundMap = net.minecraft.world.item.MapItem.create(overworld, 0, 0, (byte) 0, true, false);
                    var roundId = roundMap.get(DataComponents.MAP_ID);
                    test.assertTrue(overworld.getMapData(roundId) != null, "A map drawn outside the lobby dimensions is the server's");
                    test.assertTrue(draft.getMapData(roundId) == null, "A draft does not see the server's maps");
                    test.assertTrue(s.lobby.getMapData(roundId) == null, "…nor does the camp");
                    test.assertTrue(net.minecraft.world.item.MapItem.getSavedData(roundMap, draft) == null, "A filled_map with that id is blank in a draft");
                    var draftMap = net.minecraft.world.item.MapItem.create(draft, 0, 0, (byte) 0, true, false);
                    var draftId = draftMap.get(DataComponents.MAP_ID);
                    test.assertTrue(draftId.id() > roundId.id(), "A draft's map takes a server id of its own: " + draftId.id());
                    test.assertTrue(draft.getMapData(draftId) != null, "The draft keeps its map");
                    test.assertTrue(overworld.getMapData(draftId) == null, "…out of the server's storage");
                    test.assertTrue(java.nio.file.Files.notExists(f.server.getWorldPath(LevelResource.ROOT).resolve("data/minecraft/maps/" + draftId.id() + ".dat")),
                            "…and out of the server's data folder");
                    f.b.player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertTrue(ButtonMenu.isMenu(f.b.player), "B opens the toolbox");
                    click(test, f.b.player, "环境：时间与天气", ContainerInput.PICKUP);
                    var draft = (DraftLevel) s.draft;
                    test.assertTrue(LobbyEnvironment.dayCycleRunning(draft) && LobbyEnvironment.timeOfDay(draft) < 18000, "Still the night's first hours");
                    // Night (dusk) → midnight; a sneak click stops the day there; then a thunderstorm.
                    click(test, f.b.player, "时间：黄昏", ContainerInput.PICKUP);
                    test.assertValueEqual(LobbyEnvironment.timeOfDay(draft), 18000, "The clock moves the draft on to midnight");
                    click(test, f.b.player, "时间：午夜", ContainerInput.QUICK_MOVE);
                    test.assertFalse(LobbyEnvironment.dayCycleRunning(draft), "A sneak click on the clock stops the draft's day");
                    test.assertFalse(draft.getGameRules().get(GameRules.ADVANCE_TIME), "…by its own advance_time");
                    click(test, f.b.player, "雷暴", ContainerInput.PICKUP);
                    test.assertValueEqual(LobbyEnvironment.weather(draft), PackEnvironment.Weather.THUNDER, "The weather buttons set the draft's");
                    int slot = WorkshopGameTest.labels(f.b.player).indexOf("雷暴");
                    var icon = f.b.player.containerMenu.getSlot(slot).getItem();
                    test.assertTrue(Boolean.TRUE.equals(icon.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)), "…and the current one shimmers");
                    var clock = WorkshopGameTest.labels(f.b.player).stream().filter(l -> l.startsWith("时间：")).findFirst().orElse("");
                    test.assertTrue(clock.startsWith("时间：午夜"), "The clock tells the time: " + clock);
                    serverUnchanged(test, f, s);
                    f.b.player.closeContainer();
                });
        sleepSkipsOnlyTheDraftsNight(test, f, s, sequence);
        sequence.thenExecute(() -> {
                    // Leaving takes the 2 levels away, on the server and on the client.
                    s.events = f.b.client.packets().size();
                    workshop(f).leave(f.b.player, null);
                    test.assertFalse(PlayerProfiles.building(f.b.player), "B left the draft");
                    test.assertFalse(f.b.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER), "B holds no game-master level in camp again");
                    test.assertValueEqual(permissionLevelEvent(f.b, s.events), 24, "The client is told B's own level again");
                    test.assertValueEqual(lastDifficulty(f.b, s.events), s.lobbyDifficulty, "…and the camp's difficulty");
                    workshop(f).leave(f.a.player, null);
                })
                .thenWaitUntil(() -> f.await(tables(f.a.player) == 1 && tables(f.b.player) == 1, "Both builders are back in camp"))
                // The environment is saved with the draft: unloaded and opened again, it is as B left it.
                .thenWaitUntil(() -> f.await(workshop(f).level("draft2").isEmpty() && f.server.getLevel(LobbyDimension.workshopKey("draft2")) == null,
                        "draft2 unloads once empty"))
                .thenExecute(() -> {
                    // Each environment file stands on its own: without the rules file the draft's safe rules come back,
                    // while the difficulty and the clocks stay as saved.
                    deleteDraftFile(test, f, "lobby_game_rules.dat");
                    s.events = f.b.client.packets().size();
                    var refusal = workshop(f).enter(f.b.player, "draft2");
                    test.assertTrue(refusal.isEmpty(), "B enters draft2 again: " + refusal.orElse(""));
                    f.b.acknowledge();
                    var draft = (DraftLevel) f.b.player.level();
                    test.assertTrue(draft != s.draft, "draft2 was opened again");
                    test.assertValueEqual(LobbyEnvironment.weather(draft), PackEnvironment.Weather.THUNDER, "The draft's weather is kept");
                    test.assertValueEqual(LobbyEnvironment.timeOfDay(draft), 18000, "…its time");
                    test.assertFalse(LobbyEnvironment.dayCycleRunning(draft), "…its stopped day");
                    test.assertValueEqual(draft.getDifficulty(), Difficulty.EASY, "…its difficulty");
                    test.assertValueEqual(lastDifficulty(f.b, s.events), Difficulty.EASY, "…which B's client is told on the way in");
                    test.assertFalse(draft.getGameRules().get(GameRules.SPAWN_MOBS) || draft.getGameRules().get(GameRules.ALLOW_ENTERING_NETHER_USING_PORTALS)
                            || draft.getGameRules().get(GameRules.GLOBAL_SOUND_EVENTS), "A lost rules file brings back the draft's own rules, not vanilla's");
                    test.assertTrue(draft.getGameRules().get(GameRules.MOB_GRIEFING), "…mob griefing on as vanilla has it");
                    packet(f.b.player, "gamerule mob_griefing false");
                    // A command block B puts down says at once that publishing will not keep it. What it reports reaches
                    // no operator outside the draft (A, back in camp) and no server log; the block keeps its last output.
                    var block = f.b.player.blockPosition().above(4);
                    draft.setBlockAndUpdate(block, Blocks.COMMAND_BLOCK.defaultBlockState());
                    Blocks.COMMAND_BLOCK.setPlacedBy(draft, block, draft.getBlockState(block), f.b.player,
                            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COMMAND_BLOCK));
                    var commandBlock = ((CommandBlockEntity) draft.getBlockEntity(block)).getCommandBlock();
                    commandBlock.setCommand("setblock " + coords(block.above(2)) + " minecraft:gold_block");
                    test.assertTrue(DraftCommandScope.unattended(commandBlock.createCommandSourceStack(draft, net.minecraft.commands.CommandSource.NULL)), "A draft's command block reports to the draft only");
                    test.assertFalse(DraftCommandScope.unattended(f.b.player.createCommandSourceStack()), "…while what B types keeps the audit trail");
                    int aChat = f.a.client.packets().size();
                    commandBlock.performCommand(draft);
                    test.assertTrue(draft.getBlockState(block.above(2)).is(Blocks.GOLD_BLOCK), "B's new command block ran");
                    test.assertTrue(chat(f.a, aChat).stream().noneMatch(line -> line.startsWith("[@: ")),
                            "An operator in camp is not told what a draft's command block reports: " + chat(f.a, aChat));
                    test.assertTrue(commandBlock.getLastOutput().getString().contains("Changed the block"),
                            "…which the block keeps as its last output: " + commandBlock.getLastOutput().getString());
                    draft.setBlockAndUpdate(block, Blocks.AIR.defaultBlockState());
                    draft.setBlockAndUpdate(block.above(2), Blocks.AIR.defaultBlockState());
                    // The template B saved is read back from the draft's folder; the one only kept in memory is gone.
                    test.assertTrue(draft.getStructureTemplateManager().get(TEMPLATE).isPresent(), "The draft's saved template is kept");
                    test.assertValueEqual(draft.getStructureTemplateManager().get(VANILLA_TEMPLATE).orElseThrow().getSize(),
                            f.server.getStructureTemplateManager().get(VANILLA_TEMPLATE).orElseThrow().getSize(), "…the unsaved one is not");
                    packet(f.b.player, "place template " + TEMPLATE + " ~ ~10 ~");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    // The hint waits a tick for the action bar, like every one-shot line.
                    var hint = dev.rushorrot.lobby.LobbyInteractions.get(f.server).orElseThrow().hints(f.b.player)
                            .offered("notice", System.nanoTime() / 1_000_000);
                    test.assertValueEqual(hint.orElse(""), DraftCommandScope.COMMAND_BLOCK_STAYS, "Placing a command block in a draft tells B it stays there");
                    var draft = (DraftLevel) f.b.player.level();
                    var placed = f.b.player.blockPosition().above(10);
                    test.assertTrue(draft.getBlockState(placed).is(Blocks.COMMAND_BLOCK), "/place template puts down the draft's own template");
                    for (var pos : BlockPos.betweenClosed(placed, placed.offset(TEMPLATE_SIZE).offset(-1, -1, -1)))
                        draft.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    test.assertFalse(draft.getGameRules().get(GameRules.MOB_GRIEFING), "B turns mob griefing off");
                    workshop(f).leave(f.b.player, null);
                })
                .thenWaitUntil(() -> f.await(tables(f.b.player) == 1 && workshop(f).level("draft2").isEmpty()
                        && f.server.getLevel(LobbyDimension.workshopKey("draft2")) == null, "draft2 unloads again"))
                .thenExecute(() -> {
                    // Without the difficulty file only the difficulty starts over: the rules and the clocks are kept.
                    deleteDraftFile(test, f, "lobby_environment.dat");
                    var refusal = workshop(f).enter(f.b.player, "draft2");
                    test.assertTrue(refusal.isEmpty(), "B enters draft2 a third time: " + refusal.orElse(""));
                    f.b.acknowledge();
                    var draft = (DraftLevel) f.b.player.level();
                    test.assertValueEqual(draft.getDifficulty(), Difficulty.PEACEFUL, "A lost difficulty file starts peaceful");
                    test.assertFalse(draft.getGameRules().get(GameRules.MOB_GRIEFING), "…but keeps the saved rules");
                    test.assertValueEqual(LobbyEnvironment.timeOfDay(draft), 18000, "…and the saved time, not noon");
                    workshop(f).leave(f.b.player, null);
                })
                .thenWaitUntil(() -> f.await(tables(f.b.player) == 1, "B is back in camp"));
    }

    /** What the sleeping steps change and put back: a builder's place, slot, held item and respawn point. */
    private record Sleeper(HumanEntryGameTest.Fixture.Peer peer, Vec3 position, float yRot, float xRot, int slot, int bedSlot,
                           net.minecraft.world.item.ItemStack held, ServerPlayer.RespawnConfig respawn) {
        static Sleeper of(HumanEntryGameTest.Fixture.Peer peer) {
            var player = peer.player;
            var inventory = player.getInventory();
            // A hotbar slot holding no workshop tool: a tool in the main hand would take the click on the bed.
            int bedSlot = 0;
            while (bedSlot < 8 && Toolkit.kind(inventory.getItem(bedSlot)).isPresent()) bedSlot++;
            return new Sleeper(peer, player.position(), player.getYRot(), player.getXRot(), inventory.getSelectedSlot(), bedSlot,
                    inventory.getItem(bedSlot).copy(), player.getRespawnConfig());
        }
        void restore(ServerLevel level) {
            var player = peer.player;
            player.getInventory().setItem(bedSlot, held);
            player.getInventory().setSelectedSlot(slot);
            player.setRespawnPosition(respawn, false);
            player.teleportTo(level, position.x, position.y, position.z, java.util.Set.of(), yRot, xRot, true);
            peer.acknowledge();
        }
    }

    /**
     * Everyone in a draft lies down at night: vanilla's sleep skips the draft's night only (LobbyLevel.clockManager),
     * while the overworld's day, the camp's and any round world's run on as they would have. Both builders stand in
     * draft2, whose day is stopped at midnight; the steps start its day, lay both in a bed of their own, wait for
     * vanilla's wake-up and put the draft, the blocks and the builders back as they were.
     */
    private static void sleepSkipsOnlyTheDraftsNight(GameTestHelper test, HumanEntryGameTest.Fixture f, State s, GameTestSequence sequence) {
        var sleepers = new ArrayList<Sleeper>();
        var blocks = new java.util.HashMap<BlockPos, net.minecraft.world.level.block.state.BlockState>();
        var clocks = new java.util.HashMap<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, Long>();
        // Saved draft clock, its day running, the bed pair's foot cells, and the server tick the sleep began at.
        long[] saved = new long[2];
        boolean[] running = new boolean[1];
        BlockPos[] beds = new BlockPos[2];
        sequence.thenExecute(() -> {
                    // Read when the step runs: the sequence is built before anyone has entered draft2.
                    var draft = (DraftLevel) s.draft;
                    test.assertTrue(f.a.player.level() == draft && f.b.player.level() == draft && draft.players().size() == 2,
                            "Both builders, and nobody else, are in draft2: " + draft.players());
                    sleepers.add(Sleeper.of(f.a));
                    sleepers.add(Sleeper.of(f.b));
                    saved[0] = draft.dayClock().map(c -> draft.clockManager().getInstance(c).totalTicks()).orElseThrow();
                    running[0] = LobbyEnvironment.dayCycleRunning(draft);
                    // A floor with two beds beside B, the blocks there kept to put back.
                    var origin = f.b.player.blockPosition().offset(6, 0, 6);
                    for (int x = -2; x <= 2; x++) for (int y = -1; y <= 2; y++) for (int z = -2; z <= 2; z++) {
                        var pos = origin.offset(x, y, z);
                        blocks.put(pos, draft.getBlockState(pos));
                        draft.setBlockAndUpdate(pos, (y == -1 ? Blocks.STONE : Blocks.AIR).defaultBlockState());
                    }
                    beds[0] = origin.offset(-1, 0, 1);
                    beds[1] = origin.offset(1, 0, 1);
                    for (var foot : beds) ProtectionGameTest.placeBed(draft, foot, net.minecraft.core.Direction.NORTH);
                    // Vanilla's skip moves the clock only while the level's advance_time is on; night, so beds take sleepers.
                    LobbyEnvironment.setDayCycle(draft, true);
                    LobbyEnvironment.setTime(draft, dev.rushorrot.core.lobby.workshop.DraftDayCycle.Marker.MIDNIGHT);
                    for (var sleeper : sleepers) {
                        var player = sleeper.peer().player;
                        player.getInventory().setItem(sleeper.bedSlot(), net.minecraft.world.item.ItemStack.EMPTY);
                        player.getInventory().setSelectedSlot(sleeper.bedSlot());
                        player.teleportTo(draft, origin.getX() + .5, origin.getY(), origin.getZ() + 2.5, java.util.Set.of(), 180, 30, true);
                        sleeper.peer().acknowledge();
                    }
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    // Read when the step runs: the sequence is built before anyone has entered draft2.
                    var draft = (DraftLevel) s.draft;
                    test.assertTrue(LobbyEnvironment.timeOfDay(draft) >= 13000, "The draft is at night: " + LobbyEnvironment.timeOfDay(draft));
                    for (int i = 0; i < 2; i++) {
                        var player = sleepers.get(i).peer().player;
                        player.connection.handleUseItemOn(new net.minecraft.network.protocol.game.ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                                new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(beds[i]), net.minecraft.core.Direction.UP, beds[i], false), 0));
                        test.assertTrue(player.isSleeping(), player.getScoreboardName() + " lies down in the draft's bed");
                    }
                    for (var level : f.server.getAllLevels())
                        if (level != draft) clocks.put(level.dimension(), clock(level));
                    saved[1] = f.server.getTickCount();
                })
                // Vanilla wakes everyone once all have slept long enough (ServerLevel.tick, SleepStatus).
                .thenWaitUntil(() -> f.await(sleepers.stream().noneMatch(sleeper -> sleeper.peer().player.isSleeping()), "Vanilla wakes both builders"))
                .thenExecute(() -> {
                    // Read when the step runs: the sequence is built before anyone has entered draft2.
                    var draft = (DraftLevel) s.draft;
                    int time = LobbyEnvironment.timeOfDay(draft);
                    test.assertTrue(time < 1000, "The draft's night was skipped to the morning: " + time);
                    long elapsed = f.server.getTickCount() - saved[1];
                    for (var level : f.server.getAllLevels()) {
                        var before = clocks.get(level.dimension());
                        if (level == draft || before == null) continue;
                        long moved = clock(level) - before;
                        test.assertTrue(moved >= 0 && moved <= elapsed + 1, level.dimension().identifier() + "'s day runs on without the draft's skip: "
                                + before + " → " + clock(level) + " over " + elapsed + " ticks");
                    }
                    // Put it all back: the draft's clock and stopped day, the blocks, the builders.
                    draft.dayClock().ifPresent(c -> draft.clockManager().setTotalTicks(c, saved[0]));
                    LobbyEnvironment.setDayCycle(draft, running[0]);
                    blocks.forEach((pos, state) -> draft.setBlock(pos, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS));
                    for (var sleeper : sleepers) sleeper.restore(draft);
                    test.assertValueEqual(LobbyEnvironment.timeOfDay(draft), 18000, "The draft is back at midnight");
                    test.assertValueEqual(LobbyEnvironment.dayCycleRunning(draft), running[0], "…its day as it was");
                });
    }

    /** Deletes one of draft2's saved environment files while it is unloaded, as if it had been lost. */
    /** Where draft2 keeps a template it saved: its dimension's own {@code generated/}, laid out like the world's. */
    private static java.nio.file.Path draftTemplateFile(HumanEntryGameTest.Fixture f, Identifier id) {
        return LobbyDimension.folder(f.server.getWorldPath(LevelResource.ROOT), LobbyDimension.workshopKey("draft2"))
                .resolve("generated").resolve(id.getNamespace()).resolve("structure").resolve(id.getPath() + ".nbt");
    }

    private static void deleteDraftFile(GameTestHelper test, HumanEntryGameTest.Fixture f, String name) {
        try (var files = java.nio.file.Files.walk(f.server.getWorldPath(LevelResource.ROOT))) {
            var found = files.filter(path -> path.getFileName().toString().equals(name)
                    && path.toString().replace('\\', '/').contains("/workshop_draft2/")).toList();
            test.assertValueEqual(found.size(), 1, "draft2's " + name + " is on disk: " + found);
            java.nio.file.Files.delete(found.getFirst());
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }

    /** The vanilla overworld and the camp keep their weather, difficulty and day whatever the draft does. */
    private static void serverUnchanged(GameTestHelper test, HumanEntryGameTest.Fixture f, State s) {
        test.assertTrue(f.server.getWeatherData().isRaining() == s.raining && f.server.getWeatherData().isThundering() == s.thundering,
                "The server's weather is untouched");
        test.assertValueEqual(f.server.getWorldData().getDifficulty(), s.serverDifficulty, "…its difficulty");
        test.assertValueEqual(s.lobby.getDifficulty(), s.lobbyDifficulty, "…the camp's difficulty");
        long overworld = clock(f.server.overworld());
        test.assertTrue(overworld >= s.overworldClock && overworld - s.overworldClock < 200, "…the overworld's day: " + s.overworldClock + " → " + overworld);
        test.assertValueEqual(clock(s.lobby), s.lobbyClock, "…the camp's day");
    }

    /** The day clock's total ticks in {@code level}. */
    private static long clock(ServerLevel level) {
        return level.dimensionType().defaultClock().map(c -> level.clockManager().getInstance(c).totalTicks()).orElse(-1L);
    }

    /** The difficulty the peer's client was last told since packet {@code from}, or null. */
    private static Difficulty lastDifficulty(HumanEntryGameTest.Fixture.Peer peer, int from) {
        Difficulty last = null;
        var packets = peer.client.packets();
        for (var packet : packets.subList(Math.min(from, packets.size()), packets.size()))
            if (packet instanceof ClientboundChangeDifficultyPacket change) last = change.difficulty();
        return last;
    }

    /** Clicks the first button whose label starts with {@code label} in the peer's open button menu. */
    private static void click(GameTestHelper test, ServerPlayer player, String label, ContainerInput input) {
        var labels = WorkshopGameTest.labels(player);
        int slot = -1;
        for (int i = 0; i < Math.min(labels.size(), ButtonMenu.PAGE_SIZE); i++) if (labels.get(i).startsWith(label)) { slot = i; break; }
        test.assertTrue(slot >= 0, "Button " + label + " in " + labels);
        player.containerMenu.clicked(slot, 0, input, player);
    }

    private static String coords(BlockPos pos) { return pos.getX() + " " + pos.getY() + " " + pos.getZ(); }
    private static boolean entitiesLoaded(ServerLevel level, BlockPos around) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (!level.areEntitiesLoaded(new net.minecraft.world.level.ChunkPos((around.getX() >> 4) + dx, (around.getZ() >> 4) + dz).pack())) return false;
        return true;
    }
    private static String center(BlockPos pos) { return (pos.getX() + .5) + " " + pos.getY() + " " + (pos.getZ() + .5); }
    /** Summons a tagged marker above the lobby's centre: lobbies refuse block writes, so an entity shows what got there. */
    private static String probe(ServerLevel lobby) {
        return "summon minecraft:marker 0.5 " + (lobby.getMinY() + lobby.getMaxY()) / 2 + " 0.5 {Tags:[\"" + PROBE_TAG + "\"]}";
    }
    private static int probes(ServerLevel lobby) {
        return lobby.getEntities(EntityTypes.MARKER, e -> e.entityTags().contains(PROBE_TAG)).size();
    }

    /** The last operator level (entity events 24–28) the peer's client was told since packet {@code from}, or -1. */
    private static int permissionLevelEvent(HumanEntryGameTest.Fixture.Peer peer, int from) {
        int level = -1;
        var packets = peer.client.packets();
        for (var packet : packets.subList(Math.min(from, packets.size()), packets.size()))
            if (packet instanceof ClientboundEntityEventPacket event && event.getEventId() >= 24 && event.getEventId() <= 28
                    && event.getEntity(peer.player.level()) == peer.player) level = event.getEventId();
        return level;
    }

    private static List<String> chat(HumanEntryGameTest.Fixture.Peer peer, int from) {
        var packets = peer.client.packets();
        return packets.subList(Math.min(from, packets.size()), packets.size()).stream()
                .filter(ClientboundSystemChatPacket.class::isInstance).map(p -> ((ClientboundSystemChatPacket) p).content().getString()).toList();
    }
}
