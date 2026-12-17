package dev.rushorrot.revival;

import dev.rushorrot.bounty.BountyRuntime;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestParticipants;
import dev.rushorrot.gametest.TestProperties;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.round.RoundSession;
import java.util.*;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.ChatFormatting;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/**
 * The whole-server line and tune of a fate totem changing hands, and a human taker's own hint
 * (docs/plan/命运图腾与下界要塞.md 4「夺得与拾取」「物品说明和个人提示」, 5「播报」「声音」), on fixture players: floor totems
 * taken through {@link TotemDrops} as players touch them, and the commits of a scripted round handed to
 * {@link TotemHerald#onCommitted} as {@code RoundRuntime.applyPlayers} does, with the engine's record of where each
 * struck life's totem went; last, a gain that makes the taker the top bounty, with the bounty board running. Its own JVM ({@code -ProrTotemHerald=true}): the line goes to every player of the server, so
 * other fixtures' chat would hear it.
 */
public final class TotemHeraldGameTest {
    private static final TextColor GOLD = TextColor.fromLegacyFormat(ChatFormatting.GOLD);

    @GameTest(maxTicks = 400)
    public void totemsChangingHandsAreToldToEveryoneWithATuneAndTheHumanTakerHearsWhatTheyGive(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.TOTEM_HERALD)) { test.succeed(); return; }
        var level = test.getLevel();
        var server = level.getServer();
        var s = new Script(server);
        var alice = client(test, "Alice"); var bob = client(test, "Bob"); var charlie = client(test, "Charlie");
        var mona = client(test, "Mona"); var outsider = client(test, "Nobody"); var dana = client(test, "Dana");
        var victor = client(test, "Victor"); var erin = client(test, "Erin"); var finn = client(test, "Finn");
        var gina = client(test, "Gina");
        var all = List.of(alice, bob, charlie, mona, outsider);
        for (var c : List.of(alice, bob, charlie)) s.put(c.id(), c.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0);
        s.put(mona.id(), mona.name(), ParticipantRole.MONSTER_DEPLOYED, 1, 0, 1);
        TotemDrops.configure(server, s);
        TestTeardown.atEnd(test, () -> { TotemDrops.unconfigure(server); BountyRuntime.close(server); });
        var at = test.absoluteVec(new Vec3(2, 2, 2));
        var told = new ArrayList<String>();

        test.startSequence().thenExecute(() -> {
            for (var c : all) c.clearPackets();

            // Bob falls to Alice: his totem lies on the ground. Nobody is named yet.
            var first = UUID.randomUUID();
            s.commit("DEATH_BATCH", Map.of(bob.id(), new TotemDrop.Release.Dropped(LooseTotem.Source.HUMAN, Optional.of(alice.id()))),
                    () -> { s.put(bob.id(), bob.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0);
                            s.register(first, bob.id(), 1, Optional.of(alice.id())); });
            for (var c : all) test.assertValueEqual(chat(c).size(), 0, "A totem only dropped names no holder: " + c.name());

            // Alice and Charlie reach it together: only the one who got it is told.
            var item = s.spawn(level, at, first);
            s.defer = true;
            item.playerTouch(alice.player());
            item.playerTouch(charlie.player());
            test.assertValueEqual(s.requests, 1, "The second toucher waits for the first one's answer");
            s.answer();
            s.defer = false;
            item.playerTouch(charlie.player());
            test.assertValueEqual(s.requests, 1, "A taken totem is gone for the other");
            String seized = "✦ 人类 " + alice.name() + " 夺得了 " + bob.name() + " 的命运图腾！";
            told.add(seized);
            for (var c : all) test.assertValueEqual(lines(c), told, "Everyone online hears Alice seized Bob's: " + c.name());
            // Her first totem lifts a fresh life from one star to three.
            int rose = Bounty.stars(s.rules, s.players.get(alice.id()));
            test.assertValueEqual(rose, 3, "One totem lifts a fresh life to three stars");
            test.assertValueEqual(lastBar(alice), "命运图腾开始护佑你 · 悬赏升至 " + Bounty.starText(3), "Alice hears the totem blesses her, and the rise");
            test.assertTrue(lastBar(charlie).isEmpty(), "Charlie, who missed it, hears nothing of his own");

            // Alice takes an unclaimed drop of Bob's as well: found, and the second level without a rise.
            var second = UUID.randomUUID();
            s.register(second, bob.id(), 1, Optional.empty());
            s.spawn(level, at, second).playerTouch(alice.player());
            told.add("✦ 人类 " + alice.name() + " 捡到了 " + bob.name() + " 留下的命运图腾！");
            test.assertValueEqual(lines(charlie), told, "A totem found is told too");
            test.assertValueEqual(lastBar(alice), "命运图腾开始护佑你", "Two totems, no rise: nothing of the bounty");

            // Mona, out hunting, takes Charlie's drop that Alice's kill made: found, not seized.
            var third = UUID.randomUUID();
            s.register(third, charlie.id(), 1, Optional.of(alice.id()));
            s.spawn(level, at, third).playerTouch(mona.player());
            told.add("✦ 怪物 " + mona.name() + " 捡到了 " + charlie.name() + " 留下的命运图腾！");
            test.assertValueEqual(lines(outsider), told, "A monster's find is told by its identity");
            test.assertTrue(lastBar(mona).isEmpty(), "A monster's gain keeps its own return guidance instead");

            // Bob, a monster out hunting now, takes back the one his life released.
            s.put(bob.id(), bob.name(), ParticipantRole.MONSTER_DEPLOYED, 1, 0, 1);
            var fourth = UUID.randomUUID();
            s.register(fourth, bob.id(), 1, Optional.empty());
            s.spawn(level, at, fourth).playerTouch(bob.player());
            told.add("✦ 怪物 " + bob.name() + " 捡回了自己留下的命运图腾！");
            test.assertValueEqual(lines(alice), told, "Taken back by its owner");

            // Mona kills Charlie in a batch, and forces a totem out of Alice's hand: both paid to her directly.
            s.commit("DEATH_BATCH", Map.of(charlie.id(), new TotemDrop.Release.ToMonster(mona.id())), () -> {
                s.put(charlie.id(), charlie.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0);
                s.charge(mona.id(), 1);
            });
            told.add("✦ 怪物 " + mona.name() + " 夺得了 " + charlie.name() + " 的命运图腾！");
            s.commit("TOTEM_SAVE", Map.of(alice.id(), new TotemDrop.Release.ToMonster(mona.id())), () -> {
                s.charge(alice.id(), -1);
                s.charge(mona.id(), 1);
            });
            told.add("✦ 怪物 " + mona.name() + " 夺得了 " + alice.name() + " 的命运图腾！");
            for (var c : all) test.assertValueEqual(lines(c), told, "Each totem paid to a monster is told: " + c.name());

            // Every line is bold gold throughout, and its totem name still shows what the totem does.
            for (var line : chat(bob)) {
                var runs = new ArrayList<Map.Entry<String, Style>>();
                line.visit((style, text) -> { runs.add(Map.entry(text, style)); return Optional.empty(); }, Style.EMPTY);
                for (var run : runs) if (!run.getKey().isEmpty())
                    test.assertTrue(run.getValue().isBold() && GOLD.equals(run.getValue().getColor()), "Bold gold: " + run.getKey());
                var totem = runs.stream().filter(run -> run.getKey().equals(TotemText.NAME)).toList();
                test.assertValueEqual(totem.size(), 1, "The totem is named once");
                test.assertTrue(totem.getFirst().getValue().getHoverEvent() instanceof HoverEvent.ShowText(var shown)
                        && shown.getString().equals(Notices.totemHover().getString()), "Its mouse-over is kept");
            }

            // Other ways to gain or keep one name nobody: the witch, an administrator, a death that keeps the balance,
            // the altar, a void save, a reconnect.
            s.commit("TOTEM_TRADE", Map.of(), () -> s.charge(charlie.id(), 1));
            s.commit("ADMIN_GRANT_REVIVAL", Map.of(), () -> s.charge(alice.id(), 2));
            var kept = UUID.randomUUID();
            s.commit("DEATH_BATCH", Map.of(alice.id(), new TotemDrop.Release.Dropped(LooseTotem.Source.UNCLAIMED, Optional.empty())), () -> {
                var p = s.players.get(alice.id());
                s.put(alice.id(), alice.name(), ParticipantRole.MONSTER_LOBBY, 1, p.revivalCharges(), 0);
                s.register(kept, alice.id(), 1, Optional.empty());
            });
            s.commit("REVIVAL", Map.of(), () -> {
                var p = s.players.get(charlie.id());
                s.put(charlie.id(), charlie.name(), ParticipantRole.HUMAN_ACTIVE, 2, p.revivalCharges() - 1, 0);
            });
            s.commit("TOTEM_SAVE_VOID", Map.of(), () -> {});
            s.online(charlie.id(), false);
            s.commit("OFFLINE", Map.of(), () -> {});
            s.online(charlie.id(), true);
            s.commit("ONLINE", Map.of(), () -> s.charge(charlie.id(), 0));
            for (var c : all) test.assertValueEqual(lines(c), told, "Nothing more is told: " + c.name());
        }).thenIdle(12).thenExecute(() -> {
            // One tune a line for everyone: three rising notes of the iron xylophone, nothing else of it.
            for (var c : all) {
                var notes = c.packets(ClientboundSoundPacket.class).stream()
                        .filter(p -> p.getSound().value() == SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE.value()).toList();
                test.assertValueEqual(notes.size(), 3 * told.size(), "Exactly one tune per line: " + c.name());
                // The tunes of one tick's lines play side by side: each of the three notes once a line.
                for (var note : TotemHerald.TUNE) test.assertValueEqual(notes.stream()
                        .filter(p -> Math.abs(p.getPitch() - note.pitch()) < 1e-4).count(), (long) told.size(), "Each note once a line: " + note);
            }
        }).thenExecute(() -> {
            // Dana's first totem makes her the top bounty in the same moment: one line tells both, and the bounty board,
            // which would have pushed it off the bar with its own line, stays quiet but for its sound.
            s.put(dana.id(), dana.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0);
            BountyRuntime.configure(server, new BountyRuntime.Board() {
                @Override public Optional<RoundSnapshot> view() { return Optional.of(s.snapshot()); }
                @Override public void threatMilestone(UUID roundId, UUID playerId, int lifeSequence, String advancement) {}
            });
            BountyRuntime.tick(server, s.snapshot());
            test.assertFalse(Bounty.standing(s.rules, s.players, dana.id()).leader(), "Nobody is the top bounty yet");
            dana.clearPackets();
            var token = UUID.randomUUID();
            s.register(token, bob.id(), 1, Optional.of(dana.id()));
            s.spawn(level, at, token).playerTouch(dana.player());
            test.assertTrue(Bounty.standing(s.rules, s.players, dana.id()).leader(), "Her totem makes her the top bounty");
            BountyRuntime.tick(server, s.snapshot());
            BountyRuntime.tick(server, s.snapshot());
            test.assertValueEqual(dana.packets(ClientboundSetActionBarTextPacket.class).stream().map(p -> p.text().getString()).toList(),
                    List.of("命运图腾开始护佑你 · 成为头号悬赏 " + Bounty.starText(3)), "One line with both, and no other");
            test.assertValueEqual(dana.packets(ClientboundSoundPacket.class).stream()
                    .filter(p -> p.getSound().value() == SoundEvents.APPLY_EFFECT_BAD_OMEN).count(), 1L, "The top bounty's sound once");
        }).thenExecute(() -> {
            // A rise the totems alone made is the herald's to tell; a rise the score made is still the board's. Victor,
            // far ahead, holds the top bounty throughout, so none of these rises is the top bounty's notice.
            s.put(victor.id(), victor.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0);
            s.score(victor.id(), 60);
            s.put(erin.id(), erin.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0);
            s.put(finn.id(), finn.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0);
            s.put(gina.id(), gina.name(), ParticipantRole.HUMAN_ACTIVE, 1, 1, 0);
            BountyRuntime.tick(server, s.snapshot());
            test.assertTrue(Bounty.standing(s.rules, s.players, victor.id()).leader(), "Victor holds the top bounty");
            test.assertValueEqual(Bounty.stars(s.rules, s.players.get(gina.id())), 3, "Gina's one totem alone makes three stars");
            for (var c : List.of(erin, finn, gina)) c.clearPackets();

            // Erin, scoreless, takes her first totem: 0 + 17 lifts her from one star to three, the totems alone.
            var token = UUID.randomUUID();
            s.register(token, bob.id(), 1, Optional.of(erin.id()));
            s.spawn(level, at, token).playerTouch(erin.player());
            test.assertValueEqual(Bounty.stars(s.rules, s.players.get(erin.id())), 3, "Her totem lifts her to three stars");
            // Finn scores 17 (three stars by itself) and gains a totem in the same moment: 17 + 17 = 34, four stars.
            s.score(finn.id(), 17);
            s.charge(finn.id(), 1);
            // Gina, already holding one, scores 13: 13 + 17 = 30, four stars, the score's doing.
            s.score(gina.id(), 13);
            BountyRuntime.tick(server, s.snapshot());
            BountyRuntime.tick(server, s.snapshot());
            test.assertValueEqual(bars(erin), List.of("命运图腾开始护佑你 · 悬赏升至 " + Bounty.starText(3)),
                    "Only the herald's line tells a rise the totem alone made");
            test.assertValueEqual(bars(finn), List.of("击杀了人类 · 悬赏升至 " + Bounty.starText(4)),
                    "A rise the score made alongside a totem is told by the board");
            test.assertValueEqual(bars(gina), List.of("击杀了人类 · 悬赏升至 " + Bounty.starText(4)),
                    "A rise the score made while holding a totem is told by the board");
        }).thenSucceed();
    }

    private static TestClient client(GameTestHelper test, String name) {
        var client = TestClient.named(test.getLevel().getServer(), name);
        var player = client.place(test);
        player.setGameMode(GameType.SURVIVAL);
        var at = test.absoluteVec(new Vec3(4, 2, 4));
        player.teleportTo(at.x, at.y, at.z);
        return client;
    }

    private static List<Component> chat(TestClient c) {
        return c.packets(ClientboundSystemChatPacket.class).stream().filter(p -> !p.overlay()).map(ClientboundSystemChatPacket::content).toList();
    }

    private static List<String> lines(TestClient c) { return chat(c).stream().map(Component::getString).toList(); }

    private static List<String> bars(TestClient c) {
        return c.packets(ClientboundSetActionBarTextPacket.class).stream().map(p -> p.text().getString()).toList();
    }

    private static String lastBar(TestClient c) {
        var bars = c.packets(ClientboundSetActionBarTextPacket.class);
        return bars.isEmpty() ? "" : bars.getLast().text().getString();
    }

    /** The round runtime as the floor totems and the herald see it: a scripted committed round and its commits. */
    private static final class Script implements TotemDrops.Access {
        final MinecraftServer server;
        final UUID roundId = UUID.randomUUID();
        final RulesConfig rules = RulesConfig.defaults();
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        final Map<UUID, LooseTotem> registry = new LinkedHashMap<>();
        /** The human kill points each scored life has, kept across {@link #put}; absent is an empty record. */
        final Map<UUID, Integer> points = new HashMap<>();
        final long challenge = 10L * 60 * 1_000_000_000L;
        long version;
        boolean defer;
        int requests;
        private Runnable deferred;

        Script(MinecraftServer server) { this.server = server; }

        void put(UUID id, String name, ParticipantRole role, int life, int charges, int sortie) {
            var old = players.get(id);
            boolean online = old == null || old.online();
            players.put(id, TestParticipants.inRole(role, r -> Participant.of(id, name, d -> {
                d.role = r; d.online = online; d.joinedAtChallengeNanos = 0; d.lifeSequence = life; d.revivalCharges = charges;
                d.monsterDeploymentSequence = sortie;
                if (points.containsKey(id)) d.threat = new HumanThreat(life, 0, points.get(id), Set.of());
            })));
        }

        /** {@code id}'s life scored {@code killPoints} in human kill points, every other field kept. */
        void score(UUID id, int killPoints) {
            points.put(id, killPoints);
            var p = players.get(id);
            put(id, p.name(), p.role(), p.lifeSequence(), p.revivalCharges(), p.monsterDeploymentSequence());
        }

        void charge(UUID id, int delta) {
            var p = players.get(id);
            put(id, p.name(), p.role(), p.lifeSequence(), p.revivalCharges() + delta, p.monsterDeploymentSequence());
        }

        void online(UUID id, boolean online) {
            var p = players.get(id);
            players.put(id, TestParticipants.inRole(p.role(), r -> Participant.of(id, p.name(), d -> {
                d.role = r; d.online = online; d.joinedAtChallengeNanos = 0; d.lifeSequence = p.lifeSequence();
                d.revivalCharges = p.revivalCharges(); d.monsterDeploymentSequence = p.monsterDeploymentSequence();
                d.threat = p.threat();
            })));
        }

        /** A drop of {@code victim}'s life registered long enough ago to be taken at once. */
        void register(UUID token, UUID victim, int life, Optional<UUID> killer) {
            registry.put(token, new LooseTotem(victim, life, killer.isPresent() ? LooseTotem.Source.HUMAN : LooseTotem.Source.UNCLAIMED,
                    killer, challenge - 3_000_000_000L, new TotemPlace("minecraft:overworld", 0, 64, 0)));
        }

        ItemEntity spawn(ServerLevel level, Vec3 at, UUID token) {
            var item = TotemDrops.spawn(new TotemDrops.Place(level, at), token, roundId);
            item.setDeltaMovement(Vec3.ZERO);
            return item;
        }

        RoundSnapshot snapshot() {
            return new RoundSnapshot(roundId, 1, 1, version, rules, RoundPhase.RUNNING, PauseReason.NONE, challenge, 0,
                    new LinkedHashMap<>(players), false, false, null, new LinkedHashMap<>(registry), false, 0);
        }

        /** A committed transition, then the herald as {@code RoundRuntime.applyPlayers} calls it. */
        void commit(String type, Map<UUID, TotemDrop.Release> releases, Runnable change) {
            var before = snapshot();
            change.run();
            version++;
            TotemHerald.onCommitted(server, type, before, snapshot(), releases);
        }

        void answer() { deferred.run(); }

        @Override public Optional<RoundSnapshot> view() { return Optional.of(snapshot()); }
        @Override public boolean open() { return true; }
        @Override public boolean collects(ServerPlayer player) {
            var p = players.get(player.getUUID());
            return p != null && p.role() == ParticipantRole.HUMAN_ACTIVE;
        }
        @Override public boolean hunts(ServerPlayer player) {
            var p = players.get(player.getUUID());
            return p != null && p.role() == ParticipantRole.MONSTER_DEPLOYED;
        }
        @Override public void refresh(ServerPlayer player) {}
        @Override public boolean saveInFlight(UUID token) { return false; }
        @Override public void relocate(UUID round, UUID token, TotemPlace place) {}
        /** As the engine's {@code proposeLooseTotemPickup}: the one who asked first while it is registered takes it. */
        @Override public void requestPickup(UUID round, UUID token, UUID player, int life, int sortie, Consumer<RoundSession.Reply> reply) {
            requests++;
            Runnable apply = () -> {
                if (!registry.containsKey(token)) { reply.accept(new RoundSession.Reply(false, "refused")); return; }
                commit("TOTEM_PICKUP", Map.of(), () -> { registry.remove(token); charge(player, 1); });
                reply.accept(new RoundSession.Reply(true, "ok"));
            };
            if (defer) deferred = apply;
            else apply.run();
        }
    }
}
