package dev.rushorrot.gametest;

import com.mojang.serialization.JsonOps;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.DuskPact;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.pact.DuskPactData;
import dev.rushorrot.pact.DuskPactRuntime;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.gametest.TestClient.Reply;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** Native server regressions; no graphical Minecraft client or computer use. */
public final class DuskPactGameTest {
    @GameTest(maxTicks=200)
    public void nativeSavedDataReusesOneStateAndReloadsFromDisk(GameTestHelper test) {
        var level = test.getLevel();
        var root = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("rush_or_rot/dusk-pact-storage-tests/" + UUID.randomUUID());
        try {
            java.nio.file.Files.createDirectories(root);
            try (var storage = new net.minecraft.world.level.storage.SavedDataStorage(root, net.minecraft.util.datafix.DataFixers.getDataFixer(), level.registryAccess())) {
                var data = DuskPactData.get(storage, false);
                data.start();
                test.assertTrue(data == DuskPactData.get(storage, true), "All admissions/damage/UI reads use the same native saved instance");
                test.assertTrue(data.protectedAt(12_999), "Final tick remains protected");
                test.assertFalse(data.protectedAt(13_000), "Dusk durably releases contract");
            }
            try (var storage = new net.minecraft.world.level.storage.SavedDataStorage(root, net.minecraft.util.datafix.DataFixers.getDataFixer(), level.registryAccess())) {
                var data = DuskPactData.get(storage, false);
                test.assertTrue(data.started() && data.released(), "New native storage session reads both flags from the owned disk file");
                test.assertFalse(data.protectedAt(0), "Reload and clock rewind cannot revive the contract");
            }
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
        test.succeed();
    }
    @GameTest(maxTicks=200)
    public void pvpArrowsFireEffectsAndSummonsAreBlockedUntilDusk(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            test.assertFalse(f.victim.hurtServer(f.level, f.level.damageSources().playerAttack(f.attacker), 4), "Direct PvP rejected");
            var arrow = new TestArrow(f.level, f.attacker);
            arrow.setDeltaMovement(1, 0, 0); arrow.setBaseDamage(4); arrow.setRemainingFireTicks(200);
            arrow.impact(f.victim);
            test.assertValueEqual(f.victim.getHealth(), 20F, "Burning tipped arrow cannot damage");
            test.assertFalse(f.victim.isOnFire(), "Arrow cannot ignite protected target");
            test.assertFalse(f.victim.hasEffect(MobEffects.POISON), "Arrow cannot leave delayed poison");
            test.assertFalse(f.victim.addEffect(new MobEffectInstance(MobEffects.POISON, 200), f.attacker), "Player harmful potion rejected");
            test.assertTrue(f.victim.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 200), f.attacker), "Beneficial potion preserved");
            f.victim.removeAllEffects();
            var body = EntityTypes.ZOMBIE.create(f.level, EntitySpawnReason.COMMAND);
            f.roles.put(f.attacker.getUUID(), ParticipantRole.MONSTER_DEPLOYED);
            test.assertTrue(DuskPactRuntime.reject(f.victim, f.attacker), "Human cannot harm a player in monster form either");
            MonsterCombatRuntime.stampSource(body, f.attacker);
            test.assertFalse(body.doHurtTarget(f.level, f.victim), "Player-owned monster native attack rejected");
            body.discard();
            f.roles.put(f.attacker.getUUID(), ParticipantRole.HUMAN_ACTIVE);
            test.assertTrue(f.victim.hurtServer(f.level, f.level.damageSources().fall(), 2), "Environment damage still applies");
            f.victim.damageCooldownTime = 0;
            var natural = EntityTypes.ZOMBIE.create(f.level, EntitySpawnReason.COMMAND);
            test.assertFalse(DuskPactRuntime.rejectDamage(f.victim, f.level.damageSources().mobAttack(natural)), "Natural mob is not attributed to a player");
            test.assertTrue(f.victim.hurtServer(f.level, f.level.damageSources().mobAttack(natural), 2), "Natural mobs still hurt");
            natural.discard(); f.victim.damageCooldownTime = 0;
            test.assertTrue(f.victim.hurtServer(f.level, f.level.damageSources().playerAttack(f.victim), 1), "Self harm not reclassified as another player");
            f.time(DuskPact.DUSK_TICKS); f.victim.damageCooldownTime = 0;
            test.assertTrue(f.victim.hurtServer(f.level, f.level.damageSources().playerAttack(f.attacker), 2), "PvP enabled at dusk without waiting for UI tick");
            f.time(0); f.victim.damageCooldownTime = 0;
            test.assertTrue(f.victim.hurtServer(f.level, f.level.damageSources().playerAttack(f.attacker), 2), "Time rewind cannot reactivate protection");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void capturedOfflineExplosionsAndCrossDimensionSourcesRespectPact(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            var tnt = new net.minecraft.world.entity.item.PrimedTnt(f.level, f.attacker.getX(), f.attacker.getY(), f.attacker.getZ(), f.attacker);
            CombatRuntime.tntCreated(tnt, f.attacker);
            var explosion = f.level.damageSources().explosion(tnt, f.attacker);
            test.assertFalse(f.victim.hurtServer(f.level, explosion, 10), "Player TNT blocked");
            f.level.getServer().getPlayerList().remove(f.attacker);
            test.assertFalse(f.victim.hurtServer(f.level, explosion, 10), "Frozen TNT attribution survives shooter going offline");
            var cloud = new net.minecraft.world.entity.AreaEffectCloud(f.level, f.victim.getX(), f.victim.getY(), f.victim.getZ());
            cloud.setOwner(f.attacker);
            test.assertTrue(DuskPactRuntime.reject(cloud, f.victim), "Lingering potion uses its vanilla persisted owner reference");
            test.assertFalse(f.victim.addEffect(new MobEffectInstance(MobEffects.POISON, 100), cloud), "Lingering poison blocked");
            cloud.discard();
            try (var action = CombatRuntime.explosion(f.level, tnt)) {
                test.assertTrue(DuskPactRuntime.reject(null, f.victim), "Chained explosions with no native owner retain captured player source");
            }
            tnt.discard();
            var other = f.level.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
            if (other != null) {
                var original = f.victim.level();
                f.victim.setServerLevel(other);
                test.assertTrue(DuskPactRuntime.reject(f.attacker, f.victim), "Nether shares overworld grace deadline");
                f.victim.setServerLevel(original);
            }
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void titlesLateBossbarSoundsAndDuskPackets(GameTestHelper test) {
        try (var f = new Fixture(test); var capture = new Capture(f.victim, false)) {
            var server = f.level.getServer();
            f.time(0); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.titles(DuskPact.TITLE), 0L, "Entry title waits for the loading screen to close");
            test.assertValueEqual(capture.elderGhosts().size(), 0, "Ghost and its sound wait for the loading screen to close");
            capture.loaded(); DuskPactRuntime.tick(server); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.titles(DuskPact.TITLE), 1L, "Entering round explains protection once as a title");
            test.assertValueEqual(capture.subtitles(DuskPact.INTRO), 1L, "Entry subtitle has the agreed wording");
            test.assertValueEqual(capture.elderGhosts().size(), 1, "Entering round shows the elder guardian ghost once");
            test.assertValueEqual(capture.elderGhosts().getFirst().getParam(), 1F, "Ghost enables the vanilla curse sound");
            test.assertFalse(f.victim.hasEffect(MobEffects.MINING_FATIGUE), "Contract introduction applies no mining fatigue");
            try (var reconnected = new Capture(f.victim, true)) {
                DuskPactRuntime.tick(server);
                test.assertValueEqual(reconnected.elderGhosts().size(), 0, "Replacing a loaded connection does not replay the ghost or sound");
                test.assertValueEqual(reconnected.titles(DuskPact.TITLE), 0L, "Replacing a loaded connection does not repeat the title");
            }
            test.assertFalse(capture.client.packets().stream().anyMatch(ClientboundBossEventPacket.class::isInstance), "Daylight shows no bossbar");
            test.assertValueEqual(DuskPactRuntime.tabLine(server).orElse(""), "黄昏契约 · 日落前暂息纷争 · 10:50", "TAB footer carries the countdown");
            DuskPactRuntime.reject(f.victim, f.attacker);
            String blocked = "黄昏契约生效中，不能攻击其他玩家 · 10:50";
            // The shared hint router owns the action bar when the lobby runtime is up; otherwise the pact sends it directly.
            test.assertTrue(dev.rushorrot.lobby.LobbyInteractions.get(server)
                    .map(router -> router.hints(f.victim).current(System.nanoTime() / 1_000_000).filter(blocked::equals).isPresent())
                    .orElseGet(() -> capture.actionBars(blocked) == 1), "Blocked hint names the remaining time");
            f.time(9_400); DuskPactRuntime.tick(server);
            test.assertTrue(capture.boss().active, "Bossbar appears at the 180-second warning");
            test.assertValueEqual(capture.boss().color, net.minecraft.world.BossEvent.BossBarColor.YELLOW, "180-second native bar is yellow");
            test.assertValueEqual(capture.boss().name, "夜幕将至，契约保护即将解除 · 03:00", "The warning says the protection is about to end");
            test.assertValueEqual(capture.boss().progress, 1F, "Late bar starts full");
            test.assertValueEqual(capture.sounds(), 1L, "180-real-second warning plays once");
            f.time(11_800); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.boss().color, net.minecraft.world.BossEvent.BossBarColor.RED, "Final minute is red");
            test.assertValueEqual(capture.boss().name, "准备作战", "Final minute has exactly the requested text");
            test.assertValueEqual(capture.sounds(), 1L, "Final 60-second combat text does not start second-by-second sounds early");
            for (int seconds = 10; seconds >= 1; seconds--) {
                f.time(DuskPact.DUSK_TICKS - seconds * 20L);
                DuskPactRuntime.tick(server); DuskPactRuntime.tick(server);
                test.assertValueEqual(capture.boss().name, "准备作战 · " + seconds, "Final seconds are counted on the bar");
            }
            test.assertValueEqual(capture.sounds(), 11L, "Last 10 seconds play exactly one cue each");
            f.time(DuskPact.DUSK_TICKS); DuskPactRuntime.tick(server); DuskPactRuntime.tick(server);
            test.assertFalse(capture.boss().active, "Dusk removes native bossbar");
            test.assertValueEqual(capture.sounds(), 12L, "Dusk sound occurs once");
            test.assertTrue(capture.lastSound() == net.minecraft.sounds.SoundEvents.BELL_BLOCK, "Dusk rings the vanilla bell");
            test.assertValueEqual(capture.titles(DuskPact.RELEASED), 1L, "Dusk title occurs once");
            test.assertValueEqual(capture.subtitles(DuskPact.RELEASED_SUBTITLE), 1L, "Subtitle announces the hunt");
            test.assertValueEqual(capture.titles(DuskPact.TITLE), 1L, "Entry title never repeats within the round");
            test.assertValueEqual(capture.elderGhosts().size(), 1, "Warnings and pact release do not replay the entry ghost or sound");
            // The only chat the pact wrote: the first teaching line, told as the clock reached 180 seconds. Jumps skipped the rest.
            test.assertValueEqual(capture.chat().stream().map(line -> line.getString()).toList(),
                    List.of("系统： 黄昏契约结束后，玩家的 PVP 将开始"), "Pact chat is the one teaching line the countdown reached");
            test.assertTrue(DuskPactRuntime.tabLine(server).isEmpty(), "TAB countdown ends with the pact");
            var encoded = DuskPactData.CODEC.encodeStart(JsonOps.INSTANCE, f.data).getOrThrow();
            f.data = DuskPactData.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
            f.time(0);
            test.assertFalse(DuskPactRuntime.reject(f.attacker, f.victim), "Serialized release remains final after reload and clock rewind");
        }
        test.succeed();
    }

    private static final List<String> LESSONS = List.of(
            "系统： 黄昏契约结束后，玩家的 PVP 将开始",
            "系统： 在本游戏中，击杀其他玩家，可以获得命运图腾",
            "系统： 持有命运图腾，你将获得一些对通关有关键帮助的能力，以及复生的机会",
            "系统： 同时，你也会成为怪物的首要猎杀目标");
    private static final float[] LESSON_PITCH = {1F, 1.122F, 1.26F, 1.498F};

    private static void tickAt(Fixture f, long secondsLeft) {
        f.time(DuskPact.DUSK_TICKS - secondsLeft * 20);
        DuskPactRuntime.tick(f.level.getServer());
    }

    @GameTest(maxTicks=200)
    public void teachingLinesFollowTheCountdownEachOnceWithOneChimeForEveryone(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            var bystander = f.player();
            bystander.setGameMode(GameType.SPECTATOR);
            try (var viewer = new Capture(f.victim, false); var other = new Capture(f.attacker, false);
                 var watcher = new Capture(bystander, false)) {
                var all = List.of(viewer, other, watcher);
                f.time(0); DuskPactRuntime.tick(f.level.getServer());
                for (long seconds = 190; seconds >= 168; seconds--) {
                    tickAt(f, seconds);
                    int due = seconds <= 171 ? 4 : seconds <= 174 ? 3 : seconds <= 177 ? 2 : seconds <= 180 ? 1 : 0;
                    for (var capture : all) test.assertValueEqual(capture.chat().size(), due, "Lines told by " + seconds + " seconds left");
                }
                for (var capture : all) {
                    test.assertValueEqual(capture.chat().stream().map(line -> line.getString()).toList(), LESSONS,
                            "Every player online, spectators included, reads the four lines in order, each once");
                    var chimes = capture.client.packets(ClientboundSoundPacket.class);
                    test.assertValueEqual(chimes.size(), 4, "One chime a line; the 180-second chime is the first line's, not a second one");
                    for (int i = 0; i < 4; i++) {
                        test.assertTrue(chimes.get(i).getSound().value() == net.minecraft.sounds.SoundEvents.NOTE_BLOCK_CHIME.value(), "A note block chime");
                        test.assertTrue(Math.abs(chimes.get(i).getPitch() - LESSON_PITCH[i]) < 1e-4, "Each chime a step higher than the last: " + i);
                    }
                }
                // The words are the requester's own, white emphasis and the totem's gold name with its mouse-over; nothing bold.
                var runs = new ArrayList<Map.Entry<String, net.minecraft.network.chat.Style>>();
                for (var line : viewer.chat()) line.visit((style, text) -> { runs.add(Map.entry(text, style)); return Optional.empty(); }, net.minecraft.network.chat.Style.EMPTY);
                test.assertTrue(runs.stream().noneMatch(run -> run.getValue().isBold()), "No bold in the teaching lines");
                var white = net.minecraft.network.chat.TextColor.fromLegacyFormat(net.minecraft.ChatFormatting.WHITE);
                var gray = net.minecraft.network.chat.TextColor.fromLegacyFormat(net.minecraft.ChatFormatting.GRAY);
                var gold = net.minecraft.network.chat.TextColor.fromLegacyFormat(net.minecraft.ChatFormatting.GOLD);
                test.assertTrue(runs.stream().anyMatch(run -> run.getKey().equals("系统：") && white.equals(run.getValue().getColor())), "The speaker is white");
                for (String key : List.of("PVP", "复生的机会", "首要猎杀目标"))
                    test.assertTrue(runs.stream().anyMatch(run -> run.getKey().equals(key) && white.equals(run.getValue().getColor())), key + " is white");
                test.assertTrue(runs.stream().anyMatch(run -> run.getKey().startsWith(" ") && gray.equals(run.getValue().getColor())), "The body is gray");
                var totems = runs.stream().filter(run -> run.getKey().equals("命运图腾")).toList();
                test.assertValueEqual(totems.size(), 2, "The totem is named in the second and third lines");
                for (var totem : totems) {
                    test.assertTrue(gold.equals(totem.getValue().getColor()), "The totem's name is gold");
                    test.assertTrue(totem.getValue().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowText(var shown)
                            && shown.getString().equals(String.join("\n", dev.rushorrot.core.round.TotemText.TIPS)),
                            "Hovering it shows the five lines of what it does");
                }
            }
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void teachingLinesWaitOutAPauseAndAreNeverMadeUp(GameTestHelper test) {
        try (var f = new Fixture(test); var viewer = new Capture(f.victim, false)) {
            var server = f.level.getServer();
            f.time(0); DuskPactRuntime.tick(server);
            tickAt(f, 182); tickAt(f, 181); tickAt(f, 180);
            test.assertValueEqual(viewer.chat().size(), 1, "The first line at 180 seconds");
            // Paused with the day moved past the second and third thresholds: nothing is said while it stands still.
            f.level.clockManager().setPaused(f.clockKey(), true);
            tickAt(f, 177); tickAt(f, 176); tickAt(f, 174); tickAt(f, 173);
            test.assertValueEqual(viewer.chat().size(), 1, "A paused clock tells nothing");
            test.assertValueEqual(viewer.client.packets(ClientboundSoundPacket.class).size(), 1, "And chimes nothing");
            // Resumed inside the third line's window: that line alone, the skipped second one is not made up.
            f.level.clockManager().setPaused(f.clockKey(), false);
            tickAt(f, 174); tickAt(f, 174);
            test.assertValueEqual(viewer.chat().stream().map(line -> line.getString()).toList(), List.of(LESSONS.get(0), LESSONS.get(2)),
                    "Resuming tells the line the countdown lands on, once, and does not make up the one it passed");
            test.assertValueEqual(viewer.client.packets(ClientboundSoundPacket.class).size(), 2,
                    "One chime for the 180-second line and one for the third; resuming does not replay the 180-second chime");
            tickAt(f, 171);
            test.assertValueEqual(viewer.chat().size(), 3, "The fourth line follows as the countdown reaches it");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void teachingLinesAreNotMadeUpAfterAJumpALateArrivalOrTheRelease(GameTestHelper test) {
        try (var f = new Fixture(test); var viewer = new Capture(f.victim, false)) {
            var server = f.level.getServer();
            f.time(0); DuskPactRuntime.tick(server);
            // The day is moved from before the warning to after the whole window.
            tickAt(f, 300); tickAt(f, 150); tickAt(f, 149); tickAt(f, 148);
            test.assertValueEqual(viewer.chat().size(), 0, "Jumping over the window tells nothing, now or afterwards");
            tickAt(f, 300);
            test.assertValueEqual(viewer.chat().size(), 0, "Moving the day back does not start the window either");
            // A second round of the same kind where the window runs normally; a player who arrives and one who reconnects mid-way.
            tickAt(f, 182); tickAt(f, 181); tickAt(f, 180); tickAt(f, 179); tickAt(f, 178); tickAt(f, 177);
            test.assertValueEqual(viewer.chat().size(), 2, "Two lines by 177 seconds");
            var late = f.player();
            try (var arrival = new Capture(late, true); var reconnected = new Capture(f.victim, true)) {
                tickAt(f, 176); tickAt(f, 175);
                tickAt(f, 174);
                test.assertValueEqual(arrival.chat().stream().map(line -> line.getString()).toList(), List.of(LESSONS.get(2)),
                        "A player who arrived mid-way reads only what is told from then on");
                test.assertValueEqual(reconnected.chat().stream().map(line -> line.getString()).toList(), List.of(LESSONS.get(2)),
                        "So does one who reconnected");
                test.assertValueEqual(arrival.client.packets(ClientboundSoundPacket.class).size(), 1, "One chime for the line they read");
                tickAt(f, 171); tickAt(f, 170);
                test.assertValueEqual(arrival.chat().size(), 2, "And the last line");
                // The release: no lines after the contract is lifted, however the clock moves.
                tickAt(f, 0); tickAt(f, 0);
                f.time(0); DuskPactRuntime.tick(server);
                test.assertValueEqual(arrival.chat().size(), 2, "Nothing after the release");
            }
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void introWaitsForTheWorldLoadingScreenAfterLobbyTeleport(GameTestHelper test) {
        // The client finished loading the lobby long ago; the round then teleports it into another level.
        try (var f = new Fixture(test); var capture = new Capture(f.victim, true)) {
            var server = f.level.getServer();
            f.time(0);
            // The packet order of vanilla's cross-level ServerPlayer.teleport: respawn (loading screen), then position.
            f.victim.connection.send(new ClientboundRespawnPacket(f.victim.createCommonSpawnInfo(f.level), ClientboundRespawnPacket.KEEP_ALL_DATA));
            f.victim.connection.teleport(net.minecraft.world.entity.PositionMoveRotation.of(f.victim), Set.of());
            test.assertTrue(f.victim.connection.hasClientLoaded(), "Vanilla still reports the login-time load after a dimension change");
            DuskPactRuntime.tick(server); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.elderGhosts().size(), 0, "Ghost and curse sound wait for the new level's loading screen");
            test.assertValueEqual(capture.titles(DuskPact.TITLE), 0L, "Entry title waits for the new level's loading screen");
            // A reconnecting player's camp acknowledgement may still be in flight when the round sends it onward.
            capture.loaded(); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.elderGhosts().size(), 0, "A load acknowledgement sent before the client reached the new level is ignored");
            capture.arrived(); capture.loaded(); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.elderGhosts().size(), 1, "Ghost plays once the client reports the new level loaded");
            test.assertValueEqual(capture.titles(DuskPact.TITLE), 1L, "Entry title shows together with the ghost");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void introWaitsForTheLoadingScreenOfABundledSkinRefresh(GameTestHelper test) {
        // A monster's owner-skin refresh cancels the single sends and delivers respawn and position in one bundle.
        try (var f = new Fixture(test); var capture = new Capture(f.victim, true)) {
            var server = f.level.getServer();
            f.time(0);
            int teleport = 4_242;
            f.victim.connection.send(new ClientboundBundlePacket(List.of(
                    new ClientboundRespawnPacket(f.victim.createCommonSpawnInfo(f.level), ClientboundRespawnPacket.KEEP_ALL_DATA),
                    ClientboundPlayerPositionPacket.of(teleport, net.minecraft.world.entity.PositionMoveRotation.of(f.victim), Set.of()))));
            DuskPactRuntime.tick(server); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.elderGhosts().size(), 0, "A bundled respawn also opens the client's loading screen");
            capture.arrived(teleport); capture.loaded(); DuskPactRuntime.tick(server);
            test.assertValueEqual(capture.elderGhosts().size(), 1, "Ghost plays once the refreshed client reports loaded");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void preparationDoesNotSpendFirstDayAndReloadDoesNotResetIt(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            f.data = new DuskPactData(false, false); f.phase = RoundPhase.WAITING; f.time(30_000);
            DuskPactRuntime.tick(f.level.getServer());
            test.assertFalse(f.data.started(), "Waiting never starts protection clock");
            f.phase = RoundPhase.RUNNING; DuskPactRuntime.tick(f.level.getServer());
            test.assertValueEqual(f.clock().totalTicks(), 0L, "First actual start begins at sunrise");
            f.time(12_000);
            var encoded = DuskPactData.CODEC.encodeStart(JsonOps.INSTANCE, f.data).getOrThrow();
            f.data = DuskPactData.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
            DuskPactRuntime.tick(f.level.getServer());
            test.assertValueEqual(f.clock().totalTicks(), 12_000L, "Reloaded running round retains original day progress");
            f.time(48_000); DuskPactRuntime.tick(f.level.getServer());
            test.assertTrue(f.data.released(), "Sleeping/time jump beyond dusk releases protection");
        }
        test.succeed();
    }

    private static final class TestArrow extends Arrow {
        TestArrow(ServerLevel level, ServerPlayer owner) { super(level, owner, PotionContents.createItemStack(Items.TIPPED_ARROW, Potions.POISON), new ItemStack(Items.BOW)); }
        void impact(Entity target) { hitTargetOrDeflectSelf(new EntityHitResult(target)); }
    }
    private static final class Fixture implements AutoCloseable {
        final GameTestHelper test;
        final ServerLevel level;
        final UUID round = UUID.randomUUID();
        final Map<UUID, ParticipantRole> roles = new LinkedHashMap<>();
        final ServerPlayer attacker, victim;
        final List<TestClient> clients = new ArrayList<>();
        final List<ServerPlayer> players = new ArrayList<>();
        final List<RuntimeFixtures.Scope> scopes = new ArrayList<>();
        final net.minecraft.world.clock.ClockState original;
        final net.minecraft.world.Difficulty difficulty;
        DuskPactData data = new DuskPactData(true, false);
        RoundPhase phase = RoundPhase.RUNNING;
        Fixture(GameTestHelper test) {
            this.test = test; level = test.getLevel(); original = clock().packState(); difficulty = level.getDifficulty();
            level.getServer().setDifficulty(net.minecraft.world.Difficulty.NORMAL, true);
            attacker = player(); victim = player(); time(0);
            var monster = RuntimeFixtures.monsterCombat(level.getServer(), new MonsterCombatRuntime.Access() {
                public Optional<RoundSnapshot> snapshot() { return Optional.of(Fixture.this.snapshot()); }
                public boolean competitionLocked() { return false; }
                public boolean formalLevel(ServerLevel candidate) { return true; }
            }); scopes.add(monster::close);
            var evidence = RuntimeFixtures.combat(level.getServer(), new CombatRuntime.RoundAccess() {
                public Optional<UUID> roundOf(ServerLevel candidate) { return Optional.of(round); }
                public Optional<CombatActor> actor(UUID roundId, UUID id) {
                    return Optional.ofNullable(roles.get(id)).map(role -> new CombatActor(id, role, 1, role.isMonster() ? 1 : 0));
                }
            }, event -> {}); scopes.add(evidence::close);
            scopes.add(RuntimeFixtures.duskPact(level.getServer(), new DuskPactRuntime.Access() {
                public Optional<RoundSnapshot> snapshot() { return Optional.of(Fixture.this.snapshot()); }
                public ServerLevel overworld() { return level; }
                public DuskPactData data() { return data; }
                public boolean formalLevel(ServerLevel candidate) { return true; }
            }));
        }
        ServerPlayer player() {
            var client = TestClient.named(level.getServer(), "Pact");
            clients.add(client);
            var player = client.place(test);
            player.setGameMode(GameType.SURVIVAL); player.getAbilities().invulnerable = false; player.setHealth(20);
            var position = test.absoluteVec(new Vec3(4, 4, 4));
            player.setPosRaw(position.x, position.y, position.z);
            roles.put(player.getUUID(), ParticipantRole.HUMAN_ACTIVE);
            players.add(player);
            return player;
        }
        RoundSnapshot snapshot() {
            var participants = new LinkedHashMap<UUID, Participant>();
            roles.forEach((id, role) -> participants.put(id, TestParticipants.inRole(role, r -> Participant.of(id, "Pact", d -> {
                d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                d.monsterDeploymentSequence = role.isMonster() ? 1 : 0;
            }))));
            return new RoundSnapshot(round, 1, 42, 0, RulesConfig.defaults(), phase, PauseReason.NONE, 0, 0, participants, false, false, null);
        }
        net.minecraft.core.Holder<net.minecraft.world.clock.WorldClock> clockKey() { return level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD); }
        net.minecraft.world.clock.ServerClockManager.ServerClockInstance clock() { return level.clockManager().getInstance(clockKey()); }
        void time(long ticks) { level.clockManager().setTotalTicks(clockKey(), ticks); }
        public void close() {
            Collections.reverse(scopes); scopes.forEach(RuntimeFixtures.Scope::close);
            clock().loadFrom(original);
            level.getServer().setDifficulty(difficulty, true);
            for (var player : players) level.getServer().getPlayerList().remove(player);
            clients.forEach(TestClient::close);
        }
    }
    private static final class Capture implements AutoCloseable {
        final TestClient client;
        Capture(ServerPlayer player, boolean loaded) {
            client = new TestClient(player.level().getServer(), player.getGameProfile())
                    .withhold(Reply.ACCEPT_TELEPORTS, Reply.REPORT_LOADED);
            client.attach(player);
            if (loaded) loaded();
        }
        void loaded() { client.reportLoaded(); }
        /** The native client acknowledges every position packet it received, the last one included. */
        void arrived() { client.acceptTeleport(); }
        void arrived(int teleport) { client.acceptTeleport(teleport); }
        List<ClientboundGameEventPacket> elderGhosts() {
            return client.packets(ClientboundGameEventPacket.class).stream()
                    .filter(packet -> packet.getEvent() == ClientboundGameEventPacket.GUARDIAN_ELDER_EFFECT).toList();
        }
        long sounds() { return client.packets(ClientboundSoundPacket.class).size(); }
        /** The chat lines the player was sent, in order; the action bar is not chat. */
        List<net.minecraft.network.chat.Component> chat() {
            return client.packets(ClientboundSystemChatPacket.class).stream().filter(packet -> !packet.overlay())
                    .map(ClientboundSystemChatPacket::content).toList();
        }
        Object lastSound() {
            return client.packets(ClientboundSoundPacket.class).getLast().getSound().value();
        }
        BossView boss() {
            var state = new BossView();
            client.packets(ClientboundBossEventPacket.class).forEach(packet -> packet.dispatch(state));
            return state;
        }
        long titles(String text) { return client.packets(ClientboundSetTitleTextPacket.class).stream()
                .filter(packet -> packet.text().getString().equals(text)).count(); }
        long subtitles(String text) { return client.packets(ClientboundSetSubtitleTextPacket.class).stream()
                .filter(packet -> packet.text().getString().equals(text)).count(); }
        long actionBars(String text) { return client.packets(ClientboundSetActionBarTextPacket.class).stream()
                .filter(packet -> packet.text().getString().equals(text)).count(); }
        public void close() { client.close(); }
    }
    private static final class BossView implements ClientboundBossEventPacket.Handler {
        String name = "";
        float progress;
        net.minecraft.world.BossEvent.BossBarColor color;
        boolean active;
        @Override public void add(UUID id, net.minecraft.network.chat.Component text, float progress, net.minecraft.world.BossEvent.BossBarColor color,
                net.minecraft.world.BossEvent.BossBarOverlay overlay, boolean darken, boolean music, boolean fog) {
            name = text.getString(); this.progress = progress; this.color = color; active = true;
        }
        @Override public void updateProgress(UUID id, float progress) { this.progress = progress; }
        @Override public void updateName(UUID id, net.minecraft.network.chat.Component text) { name = text.getString(); }
        @Override public void updateStyle(UUID id, net.minecraft.world.BossEvent.BossBarColor color, net.minecraft.world.BossEvent.BossBarOverlay overlay) { this.color = color; }
        @Override public void remove(UUID id) { active = false; }
    }
}
