package dev.rushorrot.gametest;

import static dev.rushorrot.gametest.ServerRestartRegression.*;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import dev.rushorrot.core.round.*;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.sqlite.Function;

/** Test mod only: an external parent SIGKILLs this dedicated JVM at a real SQLite boundary. */
public final class ServerCrashRegression implements ModInitializer {
    @Override public void onInitialize() {
        if (System.getProperty(TestProperties.CRASH_SCENARIO) == null) return;
        RoundRuntime.initialize();
        var fixture = new CrashFixture[1];
        ServerLifecycleEvents.SERVER_STARTED.register(server -> fixture[0] = new CrashFixture(server));
        ServerTickEvents.END_SERVER_TICK.register(server -> { if (fixture[0] != null) fixture[0].tick(); });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { if (fixture[0] != null) fixture[0].stopped(); });
    }

    private static final class CrashFixture extends Fixture {
        final String scenario = System.getProperty(TestProperties.CRASH_SCENARIO);
        final String boundary = System.getProperty(TestProperties.CRASH_BOUNDARY);
        final Path database;
        final AtomicBoolean armed = new AtomicBoolean();
        volatile RoundSnapshot before;
        Vec3 arena;
        CompletableFuture<?> ioTask;
        int recoveryTicks;
        long baselineWalBytes;
        volatile Throwable barrierFailure;

        CrashFixture(MinecraftServer server) {
            super(server, false);
            database = root.resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE);
            require(Set.of("AWARD", "CONSUME", "TERMINAL").contains(scenario), "known crash scenario");
            require(Set.of("SNAPSHOT", "INDEX", "COMMIT").contains(boundary), "known crash boundary");
            details.addProperty("scenario", scenario); details.addProperty("boundary", boundary);
            if (operation.equals("write")) writeCrash(); else if (operation.equals("void")) voidCrash(); else recoverCrash();
        }

        @Override void tick() {
            var error = barrierFailure;
            if (error != null && !stopping) {
                failure = error; error.printStackTrace(); stopping = true; server.halt(false);
                return;
            }
            super.tick();
        }

        void writeCrash() {
            readyWorlds();
            act("native world sentinels", this::writeWorlds);
            login(a); login(b); enterAssembly(a); enterAssembly(b);
            waitFor("countdown", () -> round().phase() == RoundPhase.COUNTDOWN && idle());
            waitFor("both ready", () -> round().participants().get(b.profile.id()).ready() && idle());
            act("finish countdown", () -> advance(31));
            waitFor("both native humans admitted", () -> round().phase() == RoundPhase.RUNNING && idle()
                    && !PlayerProfiles.isLocked(a.player) && !PlayerProfiles.isLocked(b.player));
            if (scenario.equals("TERMINAL")) terminal(); else monsterCycle();
        }

        void monsterCycle() {
            act("private loaded native arena", () -> {
                var level = worlds.level(Level.OVERWORLD);
                level.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
                arena = Vec3.atBottomCenterOf(worlds.spawn().offset(160, 160 - worlds.spawn().getY(), 0));
                for (int x = -66; x <= 66; x++) for (int z = -66; z <= 66; z++) {
                    var feet = BlockPos.containing(arena).offset(x, 0, z);
                    level.setBlock(feet.below(), Blocks.STONE.defaultBlockState(), 2);
                    for (int y = 0; y < 3; y++) level.setBlock(feet.above(y), Blocks.AIR.defaultBlockState(), 2);
                    level.setBlock(feet.above(3), Blocks.STONE.defaultBlockState(), 2);
                }

            });
            act("place in private arena", () -> { move(a, worlds.level(Level.OVERWORLD), arena.add(10, 0, 0)); move(b, worlds.level(Level.OVERWORLD), arena); });
            act("native hardcore death", () -> require(a.player.hurtServer(a.player.level(), a.player.damageSources().genericKill(), Float.MAX_VALUE), "native death accepted"));
            waitFor("native monster lobby replacement", () -> {
                a.player = server.getPlayerList().getPlayer(a.profile.id());
                return idle() && round().participants().get(a.profile.id()).role() == ParticipantRole.MONSTER_LOBBY
                        && a.player.isAlive() && a.player.level() == LobbyWorld.open(server).holdingLevel() && profiles.isReady(a.profile.id(), round());
            });
            sortie(a, b);
            waitFor("formal deployed zombie", () -> idle() && round().participants().get(a.profile.id()).role() == ParticipantRole.MONSTER_DEPLOYED
                    && MonsterRoles.isMonster(a.player) && !PlayerProfiles.isLocked(a.player));
            if (scenario.equals("AWARD")) arm();
            act("native monster lethal attack", () -> {
                move(a, b.player.level(), b.player.position().add(1, 0, 0));
                b.player.removeAllEffects();b.player.setAbsorptionAmount(0);b.player.setHealth(1); b.player.setInvulnerableTime(0);
                pastFirstDusk();
                MonsterRoleGameTest.emptyHanded(a.player);
                require(MonsterRoles.attack(a.player, b.player) && b.player.isDeadOrDying(), "real monster attack produces lethal evidence");
            });
            if (scenario.equals("AWARD")) return;
            waitFor("award and victim profile settled", () -> {
                b.player = server.getPlayerList().getPlayer(b.profile.id());
                return idle() && round().participants().get(a.profile.id()).revivalEntitled()
                        && b.player.isAlive() && profiles.isReady(b.profile.id(), round());
            });
            act("native monster defeat returns entitled owner", () -> a.player.hurtServer(a.player.level(), a.player.damageSources().genericKill(), Float.MAX_VALUE));
            waitFor("entitled owner lobby", () -> {
                a.player = server.getPlayerList().getPlayer(a.profile.id());
                return idle() && round().participants().get(a.profile.id()).role() == ParticipantRole.MONSTER_LOBBY
                        && a.player.isAlive() && profiles.isReady(a.profile.id(), round());
            });
            arm();
            act("step onto the revival altar", () -> SpatialInputFixtures.standOnAltar(a.player));
        }

        void terminal() {
            act("native first dragon fight", () -> {
                move(a, worlds.level(Level.END), new Vec3(.5, 128, .5));
                fight = worlds.level(Level.END).getDragonFight(); fight.skipArenaLoadedCheck();
                worlds.level(Level.END).getChunkSource().addTicketWithRadius(net.minecraft.server.level.TicketType.PORTAL, new ChunkPos(0, 0), 3);
            });
            waitFor("first dragon spawned", () -> fight.dragonUUID() != null && worlds.level(Level.END).getEntity(fight.dragonUUID()) instanceof EnderDragon);
            arm();
            act("native dragon final hit", () -> {
                var dragon = (EnderDragon) worlds.level(Level.END).getEntity(fight.dragonUUID());
                dragon.snapTo(.5, 68, .5, 0, 0); dragon.setOldPosAndRot(); dragon.setNoAi(true);
                dragon.getPhaseManager().setPhase(EnderDragonPhase.SITTING_SCANNING); dragon.setHealth(.1f);
                a.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD)); a.player.attack(dragon.head);
                require(session.competitionLocked(), "native dragon final hit freezes competition");
            });
        }

        void arm() {
            waitFor("all earlier database work drained", () -> idle() && (int) get(session, "evidencePending") == 0
                    && (int) get(session, "progressPending") == 0 && (int) get(session, "queriesPending") == 0);
            act("durable native baseline and crash barrier", () -> {
                before = round();
                // Save a known baseline without cleanly stopping the running dedicated server.
                server.getPlayerList().saveAll(); server.saveAllChunks(false, true, true);
                details.addProperty("before", Base64.getEncoder().encodeToString(RoundSnapshotCodec.encode(before)));
                details.addProperty("marker", marker.asLong()); details.addProperty("roundId", before.roundId().toString());
                var executor = (ExecutorService) get(session, "io");
                ioTask = CompletableFuture.runAsync(() -> installBarrier(), executor);
            });
            waitFor("barrier installed on owning SQLite thread", () -> { if (ioTask.isCompletedExceptionally()) ioTask.join(); return ioTask.isDone(); });
        }

        void installBarrier() {
            try {
                var store = (SqliteRoundStore) get(session, "store");
                var connection = (Connection) get(store, "connection");
                if (boundary.equals("COMMIT")) {
                    var callbacks = (Executor) get(session, "callbacks");
                    set(session, "callbacks", (Executor) work -> {
                        try {
                            var latest = armed.get() ? RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()) : null;
                            if (latest != null && latest.version() > before.version()) {
                                // The lethal hit's damage coins commit just ahead of the kill; let such side commits
                                // apply normally and stop only at the transaction that carries the scenario effect.
                                if (!carriesScenarioEffect(latest)) before = latest;
                                else if (armed.compareAndSet(true, false)) reached(store);
                            }
                        } catch (Throwable error) {
                            // This runs inside the IO worker's whenComplete, which would swallow the error and leave
                            // the commit callback undelivered; hand it to the server thread so the writer fails loudly.
                            barrierFailure = error;
                            throw error instanceof RuntimeException runtime ? runtime : new CompletionException(error);
                        }
                        callbacks.execute(work);
                    });
                } else {
                    Function.create(connection, "server_crash", new Function() {
                        @Override protected void xFunc() { reached(store); }
                    });
                    String target = boundary.equals("SNAPSHOT") ? "AFTER UPDATE ON round_snapshots"
                            : scenario.equals("TERMINAL") ? "AFTER INSERT ON history_rounds"
                            : "AFTER UPDATE ON participant_records WHEN NEW.player_id='" + (scenario.equals("AWARD") ? b : a).profile.id() + "'";
                    try (var sql = connection.createStatement()) {
                        sql.execute("PRAGMA cache_size=1"); sql.execute("PRAGMA cache_spill=ON");
                        sql.execute("CREATE TABLE crash_spill(payload BLOB)");
                        sql.execute("CREATE TEMP TRIGGER fault_server_boundary " + target + " BEGIN INSERT INTO crash_spill VALUES(zeroblob(262144)); SELECT server_crash(); END");
                    }
                }
                baselineWalBytes = Files.size(database.resolveSibling(database.getFileName() + "-wal"));
                armed.set(true);
            } catch (Exception error) { throw new CompletionException(error); }
        }

        boolean carriesScenarioEffect(RoundSnapshot snapshot) {
            return switch (scenario) {
                case "AWARD" -> snapshot.participants().get(a.profile.id()).revivalEntitled();
                case "CONSUME" -> snapshot.participants().get(a.profile.id()).lifeSequence() != before.participants().get(a.profile.id()).lifeSequence();
                default -> snapshot.result() != null;
            };
        }

        void reached(SqliteRoundStore store) {
            try {
                details.addProperty("before", Base64.getEncoder().encodeToString(RoundSnapshotCodec.encode(before)));
                long walBytes = Files.size(database.resolveSibling(database.getFileName() + "-wal"));
                require(walBytes > baselineWalBytes, "real committed or uncommitted WAL frames reached disk");
                details.addProperty("walBytesBefore", baselineWalBytes); details.addProperty("walBytesAtKill", walBytes);
                // A separate read connection sees only committed data, including within a blocked trigger.
                try (var read = new SqliteRoundStore(database, "test", "test")) {
                    expected = RoundSnapshotCodec.decode(read.latest().orElseThrow().payload());
                }
                require(session.snapshot().orElseThrow().equals(before), "main-thread commit callback has not applied native effects");
                require(expected.version() == before.version() + (boundary.equals("COMMIT") ? 1 : 0), "exact requested transaction boundary");
                if (!boundary.equals("COMMIT")) require(expected.equals(before), "uncommitted transaction leaves the full snapshot unchanged");
                else if (scenario.equals("AWARD")) {
                    require(expected.participants().get(a.profile.id()).revivalEntitled(), "native kill commits one qualification");
                    require(expected.participants().get(b.profile.id()).role() == ParticipantRole.MONSTER_LOBBY, "victim identity commits with qualification");
                } else if (scenario.equals("CONSUME")) {
                    var player = expected.participants().get(a.profile.id());
                    require(!player.revivalEntitled() && player.role() == ParticipantRole.HUMAN_ACTIVE
                            && player.lifeSequence() == before.participants().get(a.profile.id()).lifeSequence() + 1, "consumption commits exactly one new human life");
                } else require(expected.result() != null && expected.result().winner().equals(a.profile.id()), "native first dragon terminal commits once");
                details.addProperty("checkpoint", Base64.getEncoder().encodeToString(RoundSnapshotCodec.encode(expected)));
                details.addProperty("status", "KILL_READY");
                Path pending = directory.resolve("kill-ready.pending");
                Files.writeString(pending, new GsonBuilder().setPrettyPrinting().create().toJson(details) + "\n");
                Files.move(pending, directory.resolve("kill-ready.json"), StandardCopyOption.ATOMIC_MOVE);
                for (;;) java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.SECONDS.toNanos(1));
            } catch (Exception error) { throw new CompletionException(error); }
        }

        void recoverCrash() {
            act("check exact killed writer WAL checkpoint", () -> {
                try {
                    var data = JsonParser.parseString(Files.readString(directory.resolve("kill-ready.json"))).getAsJsonObject();
                    require(data.get("pid").getAsLong() != ProcessHandle.current().pid(), "fresh dedicated JVM");
                    expected = RoundSnapshotCodec.decode(Base64.getDecoder().decode(data.get("checkpoint").getAsString()));
                    var restored = round();
                    require(restored.phase() == RoundPhase.RECOVERY_REQUIRED && restored.timingUncertain(), "dirty dedicated server enters quarantine");
                    require(restored.roundId().equals(expected.roundId()) && restored.seed() == expected.seed()
                            && restored.rules().equals(expected.rules()) && restored.version() == expected.version(), "round identity and durable version preserved");
                    require(restored.result() == null ? expected.result() == null : restored.result().equals(expected.result()), "terminal preserved");
                    expected.participants().forEach((id, p) -> require(p.withSession(p.name(), false).equals(restored.participants().get(id)), "identity/qualification/life never replayed"));
                    require(session.competitionLocked() && service("WORLDS", dev.rushorrot.world.RoundWorldBundle.class) == null, "old worlds not simulated");
                    details.addProperty("roundId", restored.roundId().toString());
                    details.addProperty("checkpoint", Base64.getEncoder().encodeToString(RoundSnapshotCodec.encode(expected)));
                } catch (Exception error) { throw new IllegalStateException(error); }
            });
            quarantinedLogin(a); quarantinedLogin(b);
            waitFor("repeated quarantine ticks", () -> ++recoveryTicks >= 20);
            act("reject repeated consumption and new participation", () -> {
                SpatialInputFixtures.standOnAltar(a.player); SpatialInputFixtures.closedAssembly(a.player);
                require(round().version() == expected.version() && round().challengeNanos() == expected.challengeNanos(), "recovery never consumes or advances time");
                for (var actor : List.of(a, b)) require(actor.player.level() == LobbyWorld.open(server).holdingLevel() && PlayerProfiles.isLocked(actor.player), "native reconnect remains in permanent lobby");
                stopping = true; server.halt(false);
            });
        }

        /**
         * The production default, after the quarantine runs above kept it (-Dror.recovery.autoVoid=false): the
         * killed writer's round cannot be resumed, so the server voids it on its own and opens the next round.
         */
        void voidCrash() {
            act("read the killed writer's checkpoint", () -> {
                try {
                    var data = JsonParser.parseString(Files.readString(directory.resolve("kill-ready.json"))).getAsJsonObject();
                    expected = RoundSnapshotCodec.decode(Base64.getDecoder().decode(data.get("checkpoint").getAsString()));
                    details.addProperty("roundId", expected.roundId().toString());
                } catch (Exception error) { throw new IllegalStateException(error); }
            });
            waitFor("unresumable round voided and the next one open", () -> idle() && round().sequence() == expected.sequence() + 1
                    && round().phase() == RoundPhase.WAITING);
            act("stop after the void", () -> { stopping = true; server.halt(false); });
        }

        void quarantinedLogin(Actor actor) {
            act("prepare quarantined UUID", actor.client::beginLogin);
            waitFor("load quarantined UUID", actor.client::finishLogin);
            act("connect quarantined UUID", () -> {
                actor.player = actor.client.player(); actor.client.acknowledge(); actor.client.clearPackets();
                require(actor.player.level() == LobbyWorld.open(server).holdingLevel() && PlayerProfiles.isLocked(actor.player), "login cannot restore uncertain native effects");
            });
        }

        @Override void stopped() {
            try {
                require(failure == null && stopping && steps.isEmpty() && !operation.equals("write"), "only completed recovery may stop normally");
                if (operation.equals("void")) {
                    try (var store = new SqliteRoundStore(database, "test", "test")) {
                        store.checkIntegrity();
                        var history = store.history(10, 0);
                        require(history.size() == 1 && history.getFirst().roundId().equals(expected.roundId()), "the voided round owns exactly one history");
                        var result = expected.result() != null ? expected.result()
                                : new dev.rushorrot.core.round.RoundResult(dev.rushorrot.core.round.RoundResult.Kind.ABORTED, null, dev.rushorrot.core.round.RoundResult.UNRESUMABLE);
                        // A terminal committed before the crash keeps its own history, timing included.
                        require(history.getFirst().result().equals(result) && (expected.result() != null || history.getFirst().timingUncertain()),
                                "an earlier terminal is kept, otherwise the void is recorded with uncertain timing");
                        require(store.audits(null, 10, 0).getFirst().action().equals("AUTO_VOID_RECOVERY")
                                && store.audits(null, 10, 0).getFirst().actor().equals(RoundSession.AUTOMATIC_ACTOR), "the server's own void is audited");
                        var latest = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
                        require(!latest.roundId().equals(expected.roundId()) && latest.sequence() == expected.sequence() + 1, "the next round replaced it");
                    }
                } else try (var store = new SqliteRoundStore(database, "test", "test")) {
                    store.checkIntegrity();
                    var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
                    require(Arrays.equals(RoundSnapshotCodec.encode(expected), store.latest().orElseThrow().payload()) && !saved.cleanShutdown(),
                            "normal stop preserves original dirty checkpoint; next process must quarantine again");
                    require(store.history(10, 0).size() == (expected.result() == null ? 0 : 1), "history neither duplicated nor invented");
                    details.addProperty("finalVersion", saved.version());
                }
                details.addProperty("status", "PASS");
            } catch (Throwable error) { details.addProperty("status", "FAIL"); details.addProperty("error", error.toString()); error.printStackTrace(); }
            // recover-result.json or void-result.json, the marker scripts/server-crash.py waits for.
            try { Files.writeString(directory.resolve(operation + "-result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(details) + "\n"); }
            catch (Exception error) { throw new IllegalStateException(error); }
        }
    }
}
