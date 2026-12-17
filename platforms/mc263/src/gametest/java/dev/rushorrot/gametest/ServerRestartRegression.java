package dev.rushorrot.gametest;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.ProfileTagged;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.world.RoundWorldPaths;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** Test artifact only. A normal dedicated server, not a GameTestServer or graphical client. */
public final class ServerRestartRegression implements ModInitializer {
    private static final AtomicLong CLOCK = new AtomicLong();
    private static boolean installed;
    public static boolean clockInstalled() { return installed; }
    public static long observationTime() { return CLOCK.get(); }

    @Override public void onInitialize() {
        if (System.getProperty(TestProperties.RESTART_OPERATION) == null
                || System.getProperty(TestProperties.CRASH_SCENARIO) != null
                || System.getProperty(TestProperties.FULL_CHECKPOINT) != null
                || System.getProperty(TestProperties.PROFILE_CRASH_BOUNDARY) != null) return;
        // Register the production listeners before this observer, independent of mod iteration order.
        RoundRuntime.initialize();
        var current = new Fixture[1];
        ServerLifecycleEvents.SERVER_STARTED.register(server -> current[0] = new Fixture(server));
        ServerTickEvents.END_SERVER_TICK.register(server -> { if (current[0] != null) current[0].tick(); });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> { if (current[0] != null) current[0].stoppedNativeCallbacks(); });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { if (current[0] != null) current[0].stopped(); });
    }

    private record Step(String name, BooleanSupplier work) {}
    static class Fixture {
        final MinecraftServer server;
        final RoundPhase target = RoundPhase.valueOf(System.getProperty(TestProperties.RESTART_PHASE));
        final String operation = System.getProperty(TestProperties.RESTART_OPERATION);
        final Path directory = Path.of(System.getProperty(TestProperties.RESTART_DIRECTORY));
        final Path root;
        final ArrayDeque<Step> steps = new ArrayDeque<>();
        final Actor a, b, c, visitor;
        /**
         * The phases whose writer races past the start with a third human, C, who survives in the Nether while B
         * survives in the End: RUNNING, and the dragon's phases that follow it. Countdown and rescue keep two humans
         * (a rescue needs B to be the last human standing).
         */
        final boolean third;
        final JsonObject details = new JsonObject();
        final java.util.concurrent.atomic.AtomicBoolean escapedCallbacks = new java.util.concurrent.atomic.AtomicBoolean();
        final long started = System.nanoTime();
        long stepStarted = started;
        RoundSession session;
        PlayerProfiles profiles;
        RoundWorldBundle worlds;
        RoundSnapshot expected;
        UUID oldRound;
        UUID nativeDragonId;
        EnderDragonFight fight;
        CompletableFuture<?> query;
        Throwable failure;
        boolean stopping;
        BlockPos marker;
        /**
         * Round overworld clock the writer observed while its worlds were live. There is no default: the value
         * differs by phase (writeWorlds pins 17000, the dusk pact rewinds it to 0 once RUNNING begins).
         */
        Long expectedWorldClock;

        Fixture(MinecraftServer server) { this(server, true); }

        Fixture(MinecraftServer server, boolean normalScenario) {
            this.server = server;
            a = new Actor(server, "RestartA"); b = new Actor(server, "RestartB"); c = new Actor(server, "RestartC");
            visitor = new Actor(server, "RestartVisitor");
            third = target == RoundPhase.RUNNING || target == RoundPhase.SETTLING || target == RoundPhase.CELEBRATING
                    || target == RoundPhase.ROTATING;
            root = server.getWorldPath(LevelResource.ROOT);
            details.addProperty("operation", operation); details.addProperty("phase", target.name());
            details.addProperty("pid", ProcessHandle.current().pid());
            waitFor("runtime bootstrap", () -> RoundRuntime.sessionState(server).filter(s -> s == RoundSession.State.OPEN).isPresent());
            act("install synchronized test clock", () -> {
                session = service("SESSIONS", RoundSession.class);
                profiles = service("PROFILES", PlayerProfiles.class);
                @SuppressWarnings("unchecked")
                var original = (java.util.function.BiConsumer<RoundSnapshot, RoundSnapshot>) get(session, "committedListener");
                session.onCommitted((before, after) -> {
                    if (!server.isSameThread()) { escapedCallbacks.set(true); throw new IllegalStateException("Committed runtime effects escaped the server thread"); }
                    original.accept(before, after);
                });
                var profileCallbacks = (java.util.concurrent.Executor) get(profiles, "callbacks");
                set(profiles, "callbacks", (java.util.concurrent.Executor) work -> profileCallbacks.execute(() -> {
                    if (!server.isSameThread()) { escapedCallbacks.set(true); throw new IllegalStateException("Profile effects escaped the server thread"); }
                    work.run();
                }));
                CLOCK.set(System.nanoTime()); installed = true;
                set(session, "clock", (MonotonicClock) CLOCK::get);
                set(session, "lastCheckpointNanos", CLOCK.get());
                Object engine = get(session, "engine"); set(engine, "boundary", CLOCK.get());
                if (normalScenario && operation.startsWith("recover")) {
                    try {
                        var data = JsonParser.parseString(Files.readString(directory.resolve(operation.equals("recover-again") ? "recover-result.json" : "write-result.json"))).getAsJsonObject();
                        require(data.get("status").getAsString().equals("PASS"), "writer must pass");
                        require(data.get("pid").getAsLong() != ProcessHandle.current().pid(), "must use a distinct JVM");
                        expected = RoundSnapshotCodec.decode(Base64.getDecoder().decode(data.get("checkpoint").getAsString()));
                        marker = BlockPos.of(data.get("marker").getAsLong());
                        if (data.has("worldClock") && !data.get("worldClock").isJsonNull()) expectedWorldClock = data.get("worldClock").getAsLong();
                        sameIdentity(expected, round());
                        // A successful result is never resumed as a celebration; the restart rotates directly.
                        boolean rotates = expected.result() != null && expected.result().kind() == RoundResult.Kind.COMPLETED
                                && (expected.phase() == RoundPhase.SETTLING || expected.phase() == RoundPhase.CELEBRATING);
                        require(round().phase() == (rotates ? RoundPhase.ROTATING : expected.phase()), "saved phase restored before adapters");
                        require(round().challengeNanos() == expected.challengeNanos(), "downtime never added to challenge");
                        require(round().remainingPhaseNanos() == (rotates ? 0 : expected.remainingPhaseNanos()), "downtime never deducted from remaining phase");
                        require(round().participants().values().stream().noneMatch(Participant::online), "all restored identities initially offline");
                        require(expected.participants().keySet().equals(round().participants().keySet()), "no extra restored UUIDs");
                        expected.participants().forEach((id, participant) -> require(participant.withSession(participant.name(), false).equals(round().participants().get(id)), "durable identity/ready/life/personal time survives JVM exit"));
                        require(!round().timingUncertain(), "clean restore keeps trusted timing");
                        oldRound = expected.roundId();
                        if (data.has("nativeDragonId")) nativeDragonId = UUID.fromString(data.get("nativeDragonId").getAsString());
                        details.addProperty("recoveredRoundId", expected.roundId().toString());
                        details.addProperty("recoveredSequence", expected.sequence());
                    } catch (Exception error) { throw new IllegalStateException(error); }
                }
            });
            if (!normalScenario) return;
            if (operation.equals("write")) writeScenario();
            else if (operation.startsWith("recover")) recoverScenario();
            else throw new IllegalArgumentException("Only write/recover allowed");
        }

        void writeScenario() {
            if (target == RoundPhase.PREPARING) {
                waitFor("partial native preparation", () -> {
                    worlds = service("WORLDS", RoundWorldBundle.class);
                    return worlds != null && worlds.state() == RoundWorldBundle.State.OPENING_DIMENSIONS
                            && server.getLevel(key(round().roundId(), "overworld")) != null;
                });
                act("preserve partial-world block", () -> {
                    marker = new BlockPos(2, 130, 2);
                    server.getLevel(key(round().roundId(), "overworld")).getChunk(marker);
                    server.getLevel(key(round().roundId(), "overworld")).setBlockAndUpdate(marker, Blocks.EMERALD_BLOCK.defaultBlockState());
                    stop();
                });
                return;
            }
            readyWorlds();
            act("write native world sentinels", this::writeWorlds);
            login(a); login(b);
            if (third) login(c);
            if (target == RoundPhase.WAITING) {
                act("stop with verified outside visitors", this::stop); return;
            }
            assemble(a); assemble(b);
            if (third) assemble(c);
            if (target == RoundPhase.WAITING) { act("stop with joined lobby identities", this::stop); return; }
            act("every UUID is spatially prepared", () -> require(round().participants().get(a.profile.id()).ready() && round().participants().get(b.profile.id()).ready()
                    && (!third || round().participants().get(c.profile.id()).ready()), "original circle identities"));
            waitFor("countdown committed", () -> round().phase() == RoundPhase.COUNTDOWN && idle());
            act("elapsed countdown", () -> advance(7));
            if (target == RoundPhase.COUNTDOWN) { act("stop countdown", this::stop); return; }
            waitFor("elapsed countdown checkpoint committed", this::idle);
            act("later humans remain inside circle", () -> {
                require(LobbyWorld.open(server).presence(b.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "second human inside");
                if (third) require(LobbyWorld.open(server).presence(c.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "third human inside");
            });
            waitFor("every ready identity committed", () -> idle() && round().participants().get(b.profile.id()).ready()
                    && (!third || round().participants().get(c.profile.id()).ready()));
            act("finish default countdown", () -> advance(9));
            waitFor("native ordinary admission", () -> round().phase() == RoundPhase.RUNNING && idle()
                    && !PlayerProfiles.isLocked(a.player) && !PlayerProfiles.isLocked(b.player) && (!third || !PlayerProfiles.isLocked(c.player)));
            if (target == RoundPhase.RESCUE) { writeRescue(); return; }
            // A falls while B races on in the End and C in the Nether: A becomes a camp monster, and the round goes on.
            // B and C leave first, so nobody stands where A's revival totem drops.
            act("write actual player state", () -> {
                var progress = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
                progress.value().criteria().keySet().forEach(key -> a.player.getAdvancements().award(progress, key));
                state(b, 1); state(c, 0); advance(5);
            });
            waitFor("human progress persisted before the death", () -> idle() && (int) get(session, "progressPending") == 0);
            act("native death while another human races", () -> require(a.player.hurtServer(a.player.level(),
                    a.player.damageSources().genericKill(), Float.MAX_VALUE), "native death accepted"));
            waitFor("dead human becomes a camp monster", () -> {
                var current = server.getPlayerList().getPlayer(a.profile.id());
                if (current != null) a.player = current;
                return idle() && round().participants().get(a.profile.id()).role() == ParticipantRole.MONSTER_LOBBY
                        && a.player.isAlive() && LobbyWorld.isLobby(a.player.level()) && profiles.isReady(a.profile.id(), round());
            });
            act("the surviving human keeps the race running", () -> {
                require(round().phase() == RoundPhase.RUNNING, "a death that leaves a human racing ends nothing");
                require(round().participants().get(a.profile.id()).lifeSequence() == 1, "becoming a monster creates no human life");
                a.client.acknowledge(); a.client.clearPackets();
                advance(8);
            });
            waitFor("native progress persisted", () -> idle() && (int) get(session, "progressPending") == 0);
            if (target == RoundPhase.RUNNING) { act("stop two racing humans (Nether, End) and a camp monster", this::stop); return; }
            act("native first dragon fight", () -> {
                move(b, worlds.level(Level.END), new Vec3(.5, 128, .5));
                // Use the exact SavedData object installed by the native ServerLevel constructor.
                // setDragonFight alone changes only the ticking field, not the persisted TYPE entry.
                fight = worlds.level(Level.END).getDragonFight();
                fight.skipArenaLoadedCheck();
                worlds.level(Level.END).getChunkSource().addTicketWithRadius(net.minecraft.server.level.TicketType.PORTAL, new ChunkPos(0, 0), 3);
            });
            waitFor("actual first dragon spawned", () -> fight.dragonUUID() != null && worlds.level(Level.END).getEntity(fight.dragonUUID()) instanceof EnderDragon);
            act("ordinary player lethal attack", () -> {
                var dragon = (EnderDragon) worlds.level(Level.END).getEntity(fight.dragonUUID());
                dragon.snapTo(.5, 68, .5, 0, 0); dragon.setOldPosAndRot(); dragon.setNoAi(true);
                dragon.getPhaseManager().setPhase(EnderDragonPhase.SITTING_SCANNING); dragon.setHealth(.1f);
                b.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD)); b.player.attack(dragon.head);
                require(session.competitionLocked(), "actual native lethal capture locks competition");
                // Stop while the real accepted terminal is still pending, before another server tick.
                if (target == RoundPhase.SETTLING) stop();
            });
            if (target == RoundPhase.SETTLING) return;
            waitFor("unique terminal committed", () -> round().result() != null && idle());
            act("first celebration checkpoint interval", () -> advance(1));
            waitFor("celebration committed", () -> round().phase() == RoundPhase.CELEBRATING && idle());
            // The dusk pact left the paused clock at 0, which a recovery that wrongly zeroes it would also yield.
            // Pin a distinct sentinel, then record it now: rotation may start closing the old worlds before stop().
            act("pin and record round clock before rotation", () -> { pinWorldClock(6000); recordWorldClock(); });
            if (target == RoundPhase.CELEBRATING) {
                // The camp monster is gathered too, in a body of its own: follow the live entities.
                waitFor("everyone gathered around the winner", () -> {
                    for (var actor : List.of(a, b)) {
                        var current = server.getPlayerList().getPlayer(actor.profile.id());
                        if (current != null) actor.player = current;
                    }
                    return dev.rushorrot.celebration.CelebrationRuntime.arena(a.player)
                            && dev.rushorrot.celebration.CelebrationRuntime.arena(b.player);
                });
                act("winner kit and inert pool for others", () -> {
                    require(b.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA), "winner wears the native elytra");
                    require(!a.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA), "only the winner receives an elytra");
                    var portal = (net.minecraft.world.level.block.EndPortalBlock) Blocks.END_PORTAL;
                    require(portal.getPortalDestination(a.player.level(), a.player, BlockPos.containing(a.player.position())) == null,
                            "exit portal never moves a non-winner");
                });
                act("elapsed celebration", () -> advance(29)); act("stop celebration", this::stop); return;
            }
            act("expire celebration", () -> advance(601));
            waitFor("rotation committed before next native release tick", () -> round().phase() == RoundPhase.ROTATING && idle());
            act("stop rotating", this::stop);
        }

        void recoverScenario() {
            // Logins begin before native worlds are verified and must remain in the permanent lobby.
            // A successful result is never resumed as a celebration: a restart rotates directly.
            if (target == RoundPhase.ROTATING || target == RoundPhase.SETTLING || target == RoundPhase.CELEBRATING) { recoverRotation(); return; }
            if (target != RoundPhase.PREPARING && target != RoundPhase.COUNTDOWN) { login(a); login(b); }
            if (target == RoundPhase.RUNNING) login(c);
            readyWorlds();
            act("check recovered real world contents", () -> {
                if (target == RoundPhase.PREPARING) {
                    worlds.level(Level.OVERWORLD).getChunk(marker);
                    require(worlds.level(Level.OVERWORLD).getBlockState(marker).is(Blocks.EMERALD_BLOCK), "partial preparation block survived new process");
                } else checkWorlds();
            });
            if (target == RoundPhase.PREPARING) { act("stop recovered preparation", this::stop); return; }
            if (target == RoundPhase.COUNTDOWN) { recoverSpatialCountdown(); return; }
            if (target == RoundPhase.WAITING || target == RoundPhase.COUNTDOWN) {
                waitFor("lobby identity online commits", () -> idle() && round().participants().values().stream().allMatch(Participant::online));
                act("check lobby profiles", () -> {
                    require(round().phase() == target, "restored lobby/countdown phase preserved with returning ready UUID");
                    require(round().challengeNanos() == expected.challengeNanos(), "lobby does not add challenge time");
                    require(round().remainingPhaseNanos() == expected.remainingPhaseNanos(), "saved countdown remainder preserved");
                    require(PlayerProfiles.isLocked(a.player) && a.player.level() == LobbyWorld.open(server).holdingLevel(), "lobby participant stays isolated");
                    require(PlayerProfiles.canMoveInLobby(a.player)
                            && a.player.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.ADVENTURE,
                            "restarted verified lobby participant moves in adventure mode without competition admission");
                    stop();
                });
                return;
            }
            if (target == RoundPhase.RESCUE) { recoverRescue(); return; }
            recoverActive();
        }

        void assemble(Actor actor) {
            act("stand in real assembly circle " + actor.profile.name(), () -> {
                profiles.placeInLobby(actor.player, dev.rushorrot.core.lobby.plan.Landing.RESTORE_READY);
                actor.client.acknowledge(); actor.client.clearPackets();
            });
            waitFor("spatial preparation committed " + actor.profile.name(), () -> idle() && round().participants().containsKey(actor.profile.id())
                    && round().participants().get(actor.profile.id()).ready());
        }
        void recoverSpatialCountdown() {
            act("advance while all original UUIDs are absent", () -> advance(5));
            waitFor("held checkpoint", this::idle);
            act("prove held original remainder", () -> require(round().remainingPhaseNanos() == expected.remainingPhaseNanos() && session.recoveringCountdown(), "no original UUID cannot release countdown"));
            login(visitor);
            act("unrelated UUID online", () -> advance(3));
            waitFor("unrelated UUID checkpoint", this::idle);
            act("unrelated UUID cannot release", () -> {
                require(session.recoveringCountdown() && round().remainingPhaseNanos() == expected.remainingPhaseNanos(), "unrelated UUID never releases original timer");
                require(!round().participants().containsKey(visitor.profile.id()), "outside visitor not registered");
                details.addProperty("unrelatedUuidRejected", true);
            });
            if (operation.equals("recover-again")) {
                act("make original circle restoration unsafe", () -> {
                    require(round().participants().get(b.profile.id()).ready(), "second absent original readiness survives the second clean stop");
                    // Every restore landing must be blocked for the circle restoration to count as unsafe.
                    var lobby = LobbyWorld.open(server);
                    for (var point : dev.rushorrot.core.lobby.plan.LandingRules.candidates(lobby.plan(), dev.rushorrot.core.lobby.plan.Landing.RESTORE_READY)) {
                        var pos = BlockPos.containing(LobbyWorld.position(point));
                        lobby.holdingLevel().getChunkAt(pos).setBlockState(pos, Blocks.OBSIDIAN.defaultBlockState(), 2);
                    }
                    require(!lobby.safeLanding(dev.rushorrot.core.lobby.plan.Landing.RESTORE_READY), "every restore landing is blocked");
                });
                login(b);
                waitFor("unsafe original readiness cancelled", () -> idle() && !round().participants().get(b.profile.id()).ready());
                act("unsafe original waits outside and does not discard absent original", () -> {
                    require(LobbyPlanFixtures.atCentralLanding(LobbyWorld.open(server).plan(), b.player.position()),
                            "unsafe restore lands on a central landing: " + b.player.position());
                    require(round().participants().get(a.profile.id()).ready() && session.recoveringCountdown(), "other original remains recoverable");
                    var lobby = LobbyWorld.open(server);
                    for (var point : dev.rushorrot.core.lobby.plan.LandingRules.candidates(lobby.plan(), dev.rushorrot.core.lobby.plan.Landing.RESTORE_READY)) {
                        var pos = BlockPos.containing(LobbyWorld.position(point));
                        lobby.holdingLevel().getChunkAt(pos).setBlockState(pos, Blocks.AIR.defaultBlockState(), 2);
                    }
                    details.addProperty("unsafeRestoreOutside", true);
                });
            }
            login(a);
            waitFor("only one original resumes from safe circle", () -> idle() && !session.recoveringCountdown() && round().participants().get(a.profile.id()).online());
            act("verify restored original and stale proof", () -> {
                var lobby = LobbyWorld.open(server);
                require(lobby.presence(a.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent() && PlayerProfiles.canMoveInLobby(a.player), "actual verified original safely restored inside");
                require(!round().participants().get(b.profile.id()).online() || operation.equals("recover-again"), "does not wait for second original");
                require(round().remainingPhaseNanos() == expected.remainingPhaseNanos(), "original saved remainder exact");
                var stale = new java.util.concurrent.atomic.AtomicReference<RoundSession.Reply>();
                session.restoreReady(UUID.randomUUID(), a.profile.id(), a.profile.name(), true, stale::set);
                require(stale.get() != null && !stale.get().success(), "stale restoration result rejected");
                details.addProperty("onlyOneOriginalResumesInside", true); details.addProperty("staleRestoreRejected", true);
                advance(operation.equals("recover-again") ? expected.remainingPhaseNanos() / 1_000_000_000L : 4);
            });
            if (operation.equals("recover-again")) {
                waitFor("only valid original starts", () -> idle() && round().phase() == RoundPhase.RUNNING && !PlayerProfiles.isLocked(a.player));
                act("final entry roster", () -> {
                    require(round().participants().get(a.profile.id()).lifeSequence() == 1, "original enters one first human life");
                    require(round().participants().get(b.profile.id()).lifeSequence() == 0, "absent or unsafe original not admitted");
                    require(PlayerProfiles.isLocked(visitor.player) && PlayerProfiles.isLocked(b.player), "unrelated and unsafe peers stay in lobby");
                    stop();
                });
            } else {
                waitFor("resumed four seconds committed", () -> idle() && round().remainingPhaseNanos() == expected.remainingPhaseNanos() - TimeUnit.SECONDS.toNanos(4));
                login(b);
                waitFor("late second original safely restored without resetting timer", () -> idle() && round().participants().get(b.profile.id()).online()
                        && LobbyWorld.open(server).presence(b.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent());
                act("late original preserves the resumed four seconds", () -> {
                    require(round().remainingPhaseNanos() == expected.remainingPhaseNanos() - TimeUnit.SECONDS.toNanos(4), "late original never resets countdown");
                    details.addProperty("lateOriginalRestoresInsideWithoutReset", true);
                    stop();
                });
            }
        }

        void recoverRotation() {
            waitFor("inspect old native worlds before actual release", () -> {
                worlds = service("WORLDS", RoundWorldBundle.class);
                if (worlds == null || !worlds.ready()) return false;
                checkWorlds();
                return true;
            });
            // Production may begin closing immediately after adaptersReady; check old data before its next tick.
            waitFor("one next round", () -> round().sequence() == expected.sequence() + 1 && round().phase() == RoundPhase.WAITING && idle()
                    );
            login(a); login(b);
            act("verify actual old native release", () -> {
                require(worlds.state() == RoundWorldBundle.State.CLOSED, "old bundle completed native close");
                require(((Collection<?>) get(worlds, "closedNativeLevels")).size() == 3, "all three native IO closures completed");
                require(!round().roundId().equals(oldRound), "one fresh round UUID");
                for (String dimension : List.of("overworld", "nether", "end")) require(server.getLevel(key(oldRound, dimension)) == null, "old dimension unregistered");
                require(Files.exists(RoundWorldPaths.manifest(root, oldRound)), "old manifest retained");
                require(round().participants().isEmpty(), "new round roster isolated");
                require(b.player.getEnderChestInventory().isEmpty() && b.player.totalExperience == 0 && b.player.getActiveEffects().isEmpty(), "new profile clears combat state");
            });
            waitFor("latest real history book", () -> b.player.getInventory().contains(stack -> {
                if (!WrittenBookPort.isHistoryBook(stack)) return false;
                var tag = stack.get(DataComponents.CUSTOM_DATA).copyTag();
                return tag.getStringOr("ror_book_round", "").equals(oldRound.toString())
                        && tag.getIntOr("ror_book_edition", 0) == 1 && tag.getBooleanOr("ror_book_automatic", false);
            }));
            act("query durable book claim", () -> query = session.ensureBook(b.profile.id(), oldRound, 1).thenApply(java.util.Optional::orElseThrow));
            waitFor("inventory-save book ACK", () -> {
                if (!query.isDone()) return false;
                if (((dev.rushorrot.core.record.BookClaim) query.join()).delivered()) return true;
                query = session.ensureBook(b.profile.id(), oldRound, 1).thenApply(java.util.Optional::orElseThrow); return false;
            });
            act("check unique history", () -> query = session.records().history(10, 0).thenAccept(history -> require(history.size() == 1 && history.getFirst().roundId().equals(oldRound), "exactly one original terminal")));
            waitFor("history read", () -> query.isDone());
            act("finish actual restarted rotation", () -> { query.join(); stop(); });
        }

        void writeRescue() {
            act("private rescue arena", () -> {
                var level=worlds.level(Level.OVERWORLD);
                var center=worlds.spawn().offset(160,160-worlds.spawn().getY(),0);
                for(int x=-70;x<=70;x++)for(int z=-70;z<=70;z++){
                    var feet=center.offset(x,0,z);level.getChunk(feet);
                    level.setBlockAndUpdate(feet.below(),Blocks.SMOOTH_STONE.defaultBlockState());
                    for(int y=0;y<3;y++)level.setBlockAndUpdate(feet.above(y),Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(feet.above(3),Blocks.SMOOTH_STONE.defaultBlockState());
                }
                level.getChunkSource().addTicketWithRadius(net.minecraft.server.level.TicketType.PORTAL,new ChunkPos(center.getX()>>4,center.getZ()>>4),6);
                move(a,level,Vec3.atBottomCenterOf(center).add(10,0,0));move(b,level,Vec3.atBottomCenterOf(center));
                a.player.hurtServer(level,a.player.damageSources().genericKill(),Float.MAX_VALUE);
            });
            waitFor("hardcore native replacement", () -> {
                a.player=server.getPlayerList().getPlayer(a.profile.id());
                return idle()&&a.player.isAlive()&&round().participants().get(a.profile.id()).role()==ParticipantRole.MONSTER_LOBBY&&profiles.isReady(a.profile.id(),round());
            });
            sortie(a, b);
            waitFor("persisted deployed role", () -> idle()&&round().participants().get(a.profile.id()).role()==ParticipantRole.MONSTER_DEPLOYED&&!PlayerProfiles.isLocked(a.player));
            act("native last-human attack", () -> {
                move(a,b.player.level(),b.player.position().add(1,0,0));b.player.removeAllEffects();b.player.setAbsorptionAmount(0);b.player.setHealth(1);b.player.setInvulnerableTime(0);
                pastFirstDusk();
                MonsterRoleGameTest.emptyHanded(a.player);
                require(dev.rushorrot.monster.MonsterRoles.attack(a.player,b.player),"native monster attack accepted");
            });
            waitFor("rescue and award persist together", () -> idle()&&round().phase()==RoundPhase.RESCUE&&round().participants().get(a.profile.id()).revivalEntitled());
            act("preserve ten elapsed rescue seconds", () -> advance(10));
            waitFor("rescue checkpoint ten seconds in", () -> idle()&&session.view().orElseThrow().remainingPhaseMillis()==RoundEngine.rescueMillis(round().rules())-10_000);
            act("stop deployed entitled monster in rescue",this::stop);
        }
        void recoverRescue() {
            waitFor("returned monster profiles verified", () -> idle()&&profiles.isReady(a.profile.id(),round())&&profiles.isReady(b.profile.id(),round())
                    &&LobbyWorld.isLobby(a.player.level())&&round().participants().get(a.profile.id()).role()==ParticipantRole.MONSTER_LOBBY);
            act("saved rescue and qualification", () -> {
                require(round().phase()==RoundPhase.RESCUE&&session.view().orElseThrow().remainingPhaseMillis()==RoundEngine.rescueMillis(round().rules())-10_000,"downtime preserves the rescue time minus the ten seconds before the stop");
                require(round().participants().get(a.profile.id()).revivalEntitled()&&!round().participants().get(b.profile.id()).revivalEntitled(),"exactly original owner keeps qualification");
                // Stand on the rebuilt altar's gold pad; the rite submits once after the portal delay.
                var lobby=LobbyWorld.open(server);
                move(a,lobby.holdingLevel(),LobbyPlanFixtures.onAltar(server));
                require(lobby.presence(a.player,dev.rushorrot.core.lobby.plan.LobbyFunction.ALTAR_PAD,false).isPresent(),"recovered body stands on the altar pad");
            });
            waitFor("one recovered revival restores challenge", () -> idle()&&round().phase()==RoundPhase.RUNNING
                    &&round().participants().get(a.profile.id()).lifeSequence()==2&&!PlayerProfiles.isLocked(a.player));
            act("no repeated qualification consumption", () -> {
                var life=round().participants().get(a.profile.id());
                require(!life.revivalEntitled(),"the qualification is consumed once");
                // The revived body carries the head of the last human it hunted, and nothing else.
                var carried=life.trophies().carriedBy(life.lifeSequence());
                require(carried.size()==1&&carried.getFirst().victim().equals(b.profile.id()),"the new life carries exactly the hunted human's head: "+carried);
                var head=dev.rushorrot.revival.TrophyHead.item(carried.getFirst(),server.registryAccess());
                var inventory=a.player.getInventory();var held=new ArrayList<ItemStack>();
                for(int slot=0;slot<inventory.getContainerSize();slot++)if(!inventory.getItem(slot).isEmpty())held.add(inventory.getItem(slot));
                require(held.size()==1&&held.getFirst().getCount()==1&&ItemStack.isSameItemSameComponents(held.getFirst(),head),
                        "the new human life holds only the victim's head: "+held);
                details.addProperty("rescueRemainderPreserved",true);details.addProperty("singleRevivalAfterRestart",true);stop();
            });
        }

        void recoverActive() {
            waitFor("same-round profile admission", () -> {
                var current = server.getPlayerList().getPlayer(a.profile.id());
                if (current != null) a.player = current;
                return idle() && !PlayerProfiles.isLocked(b.player) && !PlayerProfiles.isLocked(c.player) && profiles.isReady(a.profile.id(), round())
                        && LobbyWorld.isLobby(a.player.level()) && PlayerProfiles.canMoveInLobby(a.player);
            });
            act("check original identities", () -> {
                checkState(b, 1); checkState(c, 0);
                var fallen = round().participants().get(a.profile.id());
                require(fallen.role() == ParticipantRole.MONSTER_LOBBY && fallen.lifeSequence() == 1, "the fallen human returns as the same camp monster, on its first life");
                require(PlayerProfiles.isLocked(a.player), "a camp monster is never admitted into the round worlds");
                require(round().challengeNanos() == expected.challengeNanos(), "no stop/drain/downtime counted");
                require(round().phase() == RoundPhase.RUNNING, "same live round resumes");
                advance(5);
            });
            act("stop fully restored round", this::stop);
        }

        void readyWorlds() {
            waitFor("real three native dimensions ready", () -> {
                worlds = service("WORLDS", RoundWorldBundle.class);
                return worlds != null && worlds.ready() && idle();
            });
        }
        void writeWorlds() {
            var lobby = LobbyWorld.open(server);
            require(lobby.ready(), "permanent flat lobby ready before normal stop");
            var lobbyMarker = LobbyPlanFixtures.sentinel(server);
            // Fixture-only marker bypasses the full lobby's player/world protection.
            lobby.holdingLevel().getChunkAt(lobbyMarker).setBlockState(lobbyMarker, Blocks.LAPIS_BLOCK.defaultBlockState(), 2);
            details.addProperty("lobbyDimension", lobby.holdingLevel().dimension().identifier().toString());
            marker = worlds.spawn().offset(3, 4, 3);
            int index = 0;
            for (var semantic : List.of(Level.OVERWORLD, Level.NETHER, Level.END)) {
                var level = worlds.level(semantic);
                level.getChunk(marker);
                level.setBlockAndUpdate(marker, Blocks.EMERALD_BLOCK.defaultBlockState());
                level.setBlockAndUpdate(marker.east(), Blocks.CHEST.defaultBlockState());
                ((ChestBlockEntity) level.getBlockEntity(marker.east())).setItem(0, new ItemStack(Items.AMETHYST_SHARD, ++index));
            }
            var overworld = worlds.level(Level.OVERWORLD);
            overworld.getGameRules().set(GameRules.ADVANCE_TIME, false, server);
            pinWorldClock(17000);
            overworld.getWeatherData().setRaining(true); overworld.getWeatherData().setRainTime(999999);
        }
        void checkWorlds() {
            var lobby = LobbyWorld.open(server);
            require(lobby.ready() && lobby.installation().orElseThrow().seq() == 1
                    && lobby.key().equals(dev.rushorrot.world.LobbyDimension.key(1)), "same installed lobby dimension reopened");
            require(lobby.placedTiles() == 0, "installed lobby reopens without placing its pack again");
            var lobbyMarker = LobbyPlanFixtures.sentinel(server);
            require(lobby.holdingLevel().getBlockState(lobbyMarker).is(Blocks.LAPIS_BLOCK), "actual lobby terrain survives a new JVM");
            int index = 0;
            for (var semantic : List.of(Level.OVERWORLD, Level.NETHER, Level.END)) {
                var level = worlds.level(semantic);
                level.getChunk(marker);
                require(level.getSeed() == expected.seed() && server.getLevel(level.dimension()) == level, "native seed and registration restored");
                require(level.getBlockState(marker).is(Blocks.EMERALD_BLOCK), "saved construction survived process exit");
                var chest = (ChestBlockEntity) level.getBlockEntity(marker.east());
                require(chest != null && chest.getItem(0).is(Items.AMETHYST_SHARD) && chest.getItem(0).getCount() == ++index, "actual native chest contents survived");
                require(level.clockManager() != server.overworld().clockManager(), "round clock independent of permanent lobby");
            }
            require(expectedWorldClock != null, "writer evidence lacks worldClock: phase=" + target + " (worlds were not live when it was recorded)");
            require(worlds.level(Level.OVERWORLD).getOverworldClockTime() == expectedWorldClock, "native SavedData clock restored: actual=" + worlds.level(Level.OVERWORLD).getOverworldClockTime() + " expected=" + expectedWorldClock + " phase=" + target);
            require(worlds.level(Level.OVERWORLD).getWeatherData().isRaining(), "native weather SavedData restored");
        }

        void login(Actor actor) {
            boolean[] quarantinedAtLogin = new boolean[1];
            act("begin native login " + actor.profile.name(), actor.client::beginLogin);
            waitFor("load native UUID " + actor.profile.name(), () -> {
                if (!actor.client.finishLogin()) return false;
                var player = actor.client.player();
                quarantinedAtLogin[0] = PlayerProfiles.isLocked(player) && player.level() == LobbyWorld.open(server).holdingLevel();
                return true;
            });
            act("register native player " + actor.profile.name(), () -> {
                actor.player = actor.client.player(); actor.client.acknowledge(); actor.client.clearPackets();
                require(quarantinedAtLogin[0], "native login quarantined before world/profile verification");
            });
            waitFor("durable native profile " + actor.profile.name(), () -> profiles.isReady(actor.profile.id(), round()));
        }
        void enterAssembly(Actor actor) {
            act("stand in the assembly circle", () -> SpatialInputFixtures.enterAssembly(actor.player));
            waitFor("join committed", () -> round().participants().containsKey(actor.profile.id()) && idle());
        }
        void state(Actor actor, int index) {
            actor.player.getInventory().setItem(4, new ItemStack(Items.DIAMOND, 7 + index));
            actor.player.getEnderChestInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 11 + index));
            actor.player.giveExperiencePoints(100 + index);
            actor.player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 120000));
            actor.player.setRespawnPosition(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(worlds.level(Level.OVERWORLD).dimension(), worlds.spawn(), 0, 0), true), false);
            var progress = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
            progress.value().criteria().keySet().forEach(key -> actor.player.getAdvancements().award(progress, key));
            move(actor, worlds.level(index == 0 ? Level.NETHER : Level.END), new Vec3(8.5 + index * 8, 160, 8.5));
            actor.player.setNoGravity(true);
        }
        void checkState(Actor actor, int index) {
            require(actor.player.getInventory().getItem(4).is(Items.DIAMOND) && actor.player.getInventory().getItem(4).getCount() == 7 + index, "native inventory preserved");
            require(actor.player.getEnderChestInventory().getItem(0).is(Items.GOLD_INGOT) && actor.player.getEnderChestInventory().getItem(0).getCount() == 11 + index, "native ender inventory preserved");
            require(actor.player.totalExperience == 100 + index && actor.player.hasEffect(MobEffects.NIGHT_VISION), "XP and effects preserved");
            require(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(worlds.level(Level.OVERWORLD).dimension(), worlds.spawn(), 0, 0), true).equals(actor.player.getRespawnConfig()), "exact native respawn binding preserved");
            var progress = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
            require(actor.player.getAdvancements().getOrStartProgress(progress).isDone(), "native advancements preserved");
            var level = worlds.level(index == 0 ? Level.NETHER : Level.END);
            var position = new Vec3(8.5 + index * 8, 160, 8.5);
            require(actor.player.level() == level && actor.player.position().distanceTo(position) < .1,
                    "saved native dimension and position restored for " + actor.profile.name() + ": " + actor.player.level().dimension() + " " + actor.player.position());
            require(((ProfileTagged) actor.player).ror$generation().orElseThrow().roundId().equals(expected.roundId()), "same profile generation retained");
        }

        void stop() {
            details.addProperty("observedPhase", round().phase().name());
            details.addProperty("marker", marker.asLong());
            // A rotating stop may find the old worlds already closing; the earlier recorded clock then stands.
            if (worlds != null && worlds.ready()) recordWorldClock();
            if (fight != null) details.addProperty("nativeDragonId", fight.dragonUUID().toString());
            stopping = true;
            // Same production halt path as the console stop command; do not pre-close any competition service.
            server.halt(false);
        }

        void pinWorldClock(long ticks) {
            var overworld = worlds.level(Level.OVERWORLD);
            var clock = overworld.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
            overworld.clockManager().setTotalTicks(clock, ticks);
            overworld.clockManager().setPaused(clock, true);
        }
        void recordWorldClock() {
            require(worlds != null && worlds.ready(), "round worlds live while recording their clock");
            details.addProperty("worldClock", worlds.level(Level.OVERWORLD).getOverworldClockTime());
        }
        void stoppedNativeCallbacks() {
            try {
                require(server.isStopped()&&server.isSameThread(),"stress actual stopped server on its owner");
                var count=new java.util.concurrent.atomic.AtomicInteger();
                try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)){
                    var start=new java.util.concurrent.CountDownLatch(1);var jobs=new ArrayList<java.util.concurrent.Future<?>>();
                    for(int n=0;n<8;n++)jobs.add(pool.submit(()->{start.await();for(int i=0;i<2000;i++)server.execute(count::incrementAndGet);return null;}));
                    start.countDown();
                    for(int i=0;i<2000;i++)server.execute(()->require(server.isSameThread(),"owner tasks remain on owner"));
                    for(var job:jobs)job.get(10,TimeUnit.SECONDS);
                }
                var field=net.minecraft.util.thread.ReentrantBlockableEventLoop.class.getDeclaredField("reentrantCount");field.setAccessible(true);
                int remaining=field.getInt(server);
                require(count.get()==16000,"all native stopped callbacks execute, none skipped");
                require(remaining==0,"vanilla owner reentrant count must return to zero: "+remaining);
                details.addProperty("stoppedNativeCallbacksExecuted",count.get());details.addProperty("shutdownReentrantCount",remaining);
            }catch(Throwable error){failure=error;throw new IllegalStateException(error);}
        }
        void stopped() {
            try {
                if (failure != null) throw new IllegalStateException(failure);
                require(stopping && steps.isEmpty(), "all scenario steps completed before normal shutdown");
                require(!escapedCallbacks.get(), "all committed/profile effects remain on the server thread through stop");
                try (var store = new SqliteRoundStore(root.resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE), "test", "test")) {
                    var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
                    require(saved.cleanShutdown() && !saved.timingUncertain(), "normal production stop must persist clean trusted checkpoint");
                    if (operation.equals("write")) {
                        require(saved.phase() == target, "writer stopped at requested durable phase: " + saved.phase());
                        if (target == RoundPhase.COUNTDOWN) require(saved.remainingPhaseNanos() == TimeUnit.SECONDS.toNanos(8), "writer saves 15 minus 7 countdown seconds");
                        if (target == RoundPhase.RESCUE) require(saved.remainingPhaseNanos() == TimeUnit.MILLISECONDS.toNanos(RoundEngine.rescueMillis(saved.rules()) - 10_000), "writer saves the rescue time minus ten seconds");
                        if (target == RoundPhase.CELEBRATING) require(saved.remainingPhaseNanos() == TimeUnit.SECONDS.toNanos(60), "writer saves 90 minus 30 celebration seconds");
                        if (target == RoundPhase.RUNNING || saved.result() != null) {
                            // 5 seconds until A's death, then 8 more with B and C racing on (writeScenario).
                            require(saved.challengeNanos() == TimeUnit.SECONDS.toNanos(13), "writer saves known thirteen active seconds");
                            require(saved.participants().get(a.profile.id()).humanNanos() == TimeUnit.SECONDS.toNanos(5)
                                    && saved.participants().get(b.profile.id()).humanNanos() == TimeUnit.SECONDS.toNanos(13)
                                    && saved.participants().get(c.profile.id()).humanNanos() == TimeUnit.SECONDS.toNanos(13),
                                    "human durations end at the death and run on for both survivors");
                        }
                    }
                    else if (target == RoundPhase.RUNNING) require(saved.challengeNanos() == expected.challengeNanos() + TimeUnit.SECONDS.toNanos(5), "resumed timer adds only five active test seconds");
                    if (target == RoundPhase.RUNNING || target == RoundPhase.SETTLING || target == RoundPhase.CELEBRATING || target == RoundPhase.ROTATING) {
                        UUID source = operation.equals("write") ? saved.roundId() : expected.roundId();
                        var records = store.participantRecords(source, 10, 0);
                        require(records.size() == 3, "exactly three actual admitted participant records");
                        for (var record : records) {
                            boolean first = record.playerId().equals(a.profile.id());
                            require(record.advancementCount() >= 1 && record.deathCount() == (first ? 1 : 0)
                                    && record.revivalCount() == 0, "native progress and the one death persist; becoming a monster is no revival");
                            if (record.playerId().equals(b.profile.id())) require(record.firstEndNanos() != null, "native first End entry persists");
                        }
                        if (target != RoundPhase.RUNNING) {
                            var terminal = store.terminal(source).orElseThrow();
                            var original = RoundSnapshotCodec.decode(terminal.snapshot().payload());
                            var history = store.roundHistory(source).orElseThrow();
                            require(original.result().winner().equals(b.profile.id()) && original.challengeNanos() == TimeUnit.SECONDS.toNanos(13), "one original native trusted terminal persists");
                            require(history.result().equals(original.result()) && history.trustedWinner() && store.history(10, 0).size() == 1, "history matches exactly one original terminal");
                        }
                    }
                    details.addProperty("checkpoint", Base64.getEncoder().encodeToString(RoundSnapshotCodec.encode(saved)));
                    details.addProperty("roundId", saved.roundId().toString()); details.addProperty("sequence", saved.sequence());
                    details.addProperty("challengeNanos", saved.challengeNanos()); details.addProperty("remainingPhaseNanos", saved.remainingPhaseNanos());
                }
                details.addProperty("status", "PASS");
            } catch (Throwable error) { details.addProperty("status", "FAIL"); details.addProperty("error", error.toString()); error.printStackTrace(); }
            try { Files.writeString(directory.resolve(operation + "-result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(details) + "\n"); }
            catch (Exception error) { throw new IllegalStateException(error); }
            LoggerFactory.getLogger("ror-round-server-restart").info("{} {} {} pid={}", details.get("status").getAsString(), operation, target, ProcessHandle.current().pid());
        }
        void tick() {
            if (stopping) return;
            try {
                require(System.nanoTime() - started < TimeUnit.MINUTES.toNanos(5)
                        && System.nanoTime() - stepStarted < TimeUnit.MINUTES.toNanos(2), "scenario timeout at " + (steps.isEmpty() ? "complete" : steps.getFirst().name()));
                if (!operation.equals("online")) require(RoundRuntime.sessionState(server).filter(s -> s == RoundSession.State.FAILED).isEmpty(), RoundRuntime.status(server));
                a.client.acknowledge(); a.client.clearPackets();
                b.client.acknowledge(); b.client.clearPackets();
                c.client.acknowledge(); c.client.clearPackets();
                var step = steps.peek();
                if (step != null && step.work().getAsBoolean()) { steps.remove(); stepStarted = System.nanoTime(); LoggerFactory.getLogger("ror-round-server-restart").info("Step passed: {}", step.name()); }
            } catch (Throwable error) { failure = error; error.printStackTrace(); stopping = true; server.halt(false); }
        }
        boolean idle() { return session != null && !session.mutationPending(); }
        RoundSnapshot round() { return RoundRuntime.snapshot(server).orElseThrow(); }
        void act(String name, Runnable work) { steps.add(new Step(name, () -> { work.run(); return true; })); }
        void waitFor(String name, BooleanSupplier work) { steps.add(new Step(name, work)); }
        void advance(long seconds) { CLOCK.addAndGet(TimeUnit.SECONDS.toNanos(seconds)); }
        void command(Actor actor, String text) { try { server.getCommands().getDispatcher().execute(text, actor.player.createCommandSourceStack()); } catch (Exception error) { throw new IllegalStateException(error); } }
        /** Player combat opens at the first dusk; advance the real round clock rather than bypass the production pact gate. */
        void pastFirstDusk() {
            dev.rushorrot.pact.DuskPactRuntime.tick(server);
            var overworld=worlds.level(Level.OVERWORLD);var daylight=overworld.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK).getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
            overworld.clockManager().setTotalTicks(daylight,dev.rushorrot.core.combat.DuskPact.DUSK_TICKS+5_000);
            dev.rushorrot.pact.DuskPactRuntime.tick(server);
        }
        void move(Actor actor, ServerLevel level, Vec3 pos) {
            actor.player.teleport(new TeleportTransition(level, pos, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            actor.client.acknowledge(); actor.client.clearPackets();
        }
        /**
         * A new monster's first sortie: its deployment cooldown elapses by the round's own rules, then it clicks the
         * target's model. A refused click fails at once, showing both identities, instead of as a timeout on a landing that
         * cannot come.
         */
        void sortie(Actor hunter, Actor target) {
            act("elapse deployment cooldown", () -> CLOCK.addAndGet(RoundEngine.deployCooldownNanos(round().rules())));
            waitFor("deployment cooldown over", () -> idle()
                    && session.view().orElseThrow().participants().get(hunter.profile.id()).monsterCooldownNanos() == 0);
            act("model-directed sortie", () -> {
                HuntInputFixtures.hunt(hunter.client, target.profile.id());
                var live = session.view().orElseThrow();
                require(LobbyRuntime.huntTarget(hunter.player).filter(target.profile.id()::equals).isPresent(),
                        "hunt click starts a sortie: click=" + LobbyInteractions.get(server).orElseThrow().lastResult(hunter.player)
                                + " hunter=" + live.participants().get(hunter.profile.id())
                                + " target=" + live.participants().get(target.profile.id()));
            });
        }
        <T> T service(String name, Class<T> type) { return type.cast(((Map<?, ?>) getStatic(RoundRuntime.class, name)).get(server)); }
    }

    private static void sameIdentity(RoundSnapshot before, RoundSnapshot after) { require(before.roundId().equals(after.roundId()) && before.sequence() == after.sequence() && before.seed() == after.seed() && before.rules().equals(after.rules()), "round UUID/sequence/seed/rules remain exact"); }
    private static ResourceKey<Level> key(UUID round, String name) { return ResourceKey.create(Registries.DIMENSION, Identifier.parse(RoundWorldPaths.identifier(round, name))); }
    static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    static Object getStatic(Class<?> type, String name) { try { var field = type.getDeclaredField(name); field.setAccessible(true); return field.get(null); } catch (Exception error) { throw new IllegalStateException(error); } }
    static Object get(Object owner, String name) { try { var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner); } catch (Exception error) { throw new IllegalStateException(error); } }
    static void set(Object owner, String name, Object value) { try { var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value); } catch (Exception error) { throw new IllegalStateException(error); } }
    static final class Actor {
        final GameProfile profile;
        final TestClient client;
        ServerPlayer player;
        Actor(MinecraftServer server, String name) {
            profile = new GameProfile(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8)), name);
            client = new TestClient(server, profile);
        }
    }
}
