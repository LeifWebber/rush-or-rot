package dev.rushorrot.pact;

import dev.rushorrot.core.combat.DuskPact;
import dev.rushorrot.core.combat.DuskPactLessons;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.combat.MonsterCombatRuntime;
import java.util.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.gamerules.GameRules;

/** Server-only grace policy and native UI. Protection is global to the round, independent of each viewer. */
public final class DuskPactRuntime {
    public interface Access {
        Optional<RoundSnapshot> snapshot();
        ServerLevel overworld();
        DuskPactData data();
        boolean formalLevel(ServerLevel level);
        default boolean locked() { return false; }
    }
    private static final class Binding {
        final Access access;
        final ServerBossEvent bar = new ServerBossEvent(UUID.randomUUID(), Component.empty(), BossEvent.BossBarColor.GREEN, BossEvent.BossBarOverlay.PROGRESS);
        final Map<ServerPlayer, Long> viewers = new IdentityHashMap<>();
        final Map<UUID, Long> blockedAt = new HashMap<>();
        final Set<UUID> introduced = new HashSet<>();
        /** Which of the teaching lines this round has told; see {@link DuskPactLessons}. */
        DuskPactLessons.Round lessons = new DuskPactLessons.Round();
        UUID roundId;
        String tab;
        boolean wasProtected;
        /** Real seconds until the contract lifts while it is shown; when the release title went out. */
        long secondsLeft = Long.MAX_VALUE;
        long releasedTick = Long.MIN_VALUE / 2;
        Binding(Access access) { this.access = access; }
    }
    private static final Map<MinecraftServer, Binding> BINDINGS = new IdentityHashMap<>();
    private DuskPactRuntime() {}

    public static void configure(MinecraftServer server, Access access) { BINDINGS.put(server, new Binding(access)); }
    public static void close(MinecraftServer server) {
        var binding = BINDINGS.remove(server);
        if (binding != null) dev.rushorrot.notice.StatusBars.hideEverywhere(server, binding.bar);
    }
    private static boolean challenge(RoundSnapshot round) {
        return round != null && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE);
    }
    private static boolean protectedNow(Binding binding) {
        var access = binding.access;
        var round = access.snapshot().orElse(null);
        var level = access.overworld();
        if (!challenge(round) || level == null) return false;
        var clock = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
        var data = access.data();
        if (!data.started()) {
            // World preparation/waiting must not spend the first day before anyone can play.
            level.clockManager().setTotalTicks(clock, 0);
            data.start();
        }
        return data.protectedAt(level.clockManager().getInstance(clock).totalTicks());
    }
    private static DuskPact.Display display(Binding binding, MinecraftServer server) {
        var level = binding.access.overworld();
        var clock = level.clockManager().getInstance(level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD));
        return DuskPact.display(clock.totalTicks(), clock.partialTick(), clock.rate(), server.tickRateManager().tickrate(),
                clock.isPaused() || !level.getGameRules().get(GameRules.ADVANCE_TIME) || server.tickRateManager().isFrozen());
    }
    /**
     * Whether the release title is about to show or still on screen. Another one-off title (a late entrant's shelter
     * ending) waits until this is false, so neither replaces the other unread.
     */
    public static boolean titleBusy(MinecraftServer server) {
        var binding = BINDINGS.get(server);
        return binding != null && (binding.secondsLeft <= 5 || (long) server.getTickCount() - binding.releasedTick < 90);
    }
    /** Countdown line for the native TAB footer while the contract is shown; the bossbar stays hidden until the warning. */
    public static Optional<String> tabLine(MinecraftServer server) {
        var binding = BINDINGS.get(server);
        return binding == null ? Optional.empty() : Optional.ofNullable(binding.tab);
    }
    private static UUID actor(Entity entity) { return actor(entity, 0); }
    private static UUID actor(Entity entity, int depth) {
        if (entity == null || depth > 8) return null;
        var captured = CombatRuntime.originOf(entity);
        if (captured.isPresent()) return captured.get().actor().playerId();
        var monster = MonsterCombatRuntime.source(entity);
        if (monster.isPresent()) return monster.get().ownerId();
        if (entity instanceof ServerPlayer player) return player.getUUID();
        if (entity instanceof Projectile projectile && projectile.getOwner() != entity) {
            UUID owner = actor(projectile.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof OwnableEntity owned && owned.getRootOwner() instanceof ServerPlayer player) return player.getUUID();
        var reference = entity instanceof PactOwnerReference source ? source.ror$pactOwner()
                : entity instanceof OwnableEntity owned ? owned.getOwnerReference() : null;
        if (reference != null && entity.level() instanceof ServerLevel level) {
            var binding = BINDINGS.get(level.getServer());
            if (binding != null && binding.access.snapshot().filter(r -> r.participants().containsKey(reference.getUUID())).isPresent())
                return reference.getUUID();
        }
        return null;
    }
    private static UUID victim(Entity target) {
        return target instanceof ServerPlayer player ? player.getUUID() : MonsterRoles.isNativeBody(target) ? actor(target) : null;
    }
    private static boolean reject(UUID attacker, Entity target) {
        if (!shields(attacker, target)) return false;
        var server = target.level().getServer();
        var player = server.getPlayerList().getPlayer(attacker);
        if (player != null) hint(BINDINGS.get(server), player);
        return true;
    }
    /** Whether the pact keeps {@code source}'s blow off {@code target} now; unlike {@link #reject}, it tells no one. */
    public static boolean shields(Entity source, Entity target) { return shields(actor(source), target); }
    private static boolean shields(UUID attacker, Entity target) {
        var victim = victim(target);
        if (attacker == null || victim == null || attacker.equals(victim) || !(target.level() instanceof ServerLevel level)) return false;
        var binding = BINDINGS.get(level.getServer());
        if (binding == null || !binding.access.formalLevel(level) || !protectedNow(binding)) return false;
        return binding.access.snapshot().orElseThrow().participants().containsKey(victim);
    }
    public static boolean reject(Entity source, Entity target) {
        UUID attacker = actor(source);
        if (attacker == null && source == null && target.level() instanceof ServerLevel level) {
            attacker = CombatRuntime.currentOrigin(level).map(origin -> origin.actor().playerId()).orElse(null);
        }
        return reject(attacker, target);
    }
    public static boolean rejectDamage(Entity target, DamageSource source) {
        if (!(target.level() instanceof ServerLevel level) || !BINDINGS.containsKey(level.getServer()) || victim(target) == null) return false;
        var origin = CombatRuntime.damageOrigin(level, source);
        UUID attacker = origin.map(value -> value.actor().playerId()).orElseGet(() -> {
            UUID direct = actor(source.getDirectEntity());
            return direct != null ? direct : actor(source.getEntity());
        });
        return reject(attacker, target);
    }
    private static void hint(Binding binding, ServerPlayer player) {
        long now = System.nanoTime() / 1_000_000;
        if (now - binding.blockedAt.getOrDefault(player.getUUID(), Long.MIN_VALUE / 2) < 1_500) return;
        binding.blockedAt.put(player.getUUID(), now);
        var server = player.level().getServer();
        String text = display(binding, server).blocked();
        var router = LobbyInteractions.get(server).orElse(null);
        if (router != null) router.hints(player).offer("dusk-pact", LobbyHints.Priority.TARGET, text, now + 1_500);
        else player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(text)));
    }
    private static void sound(ServerPlayer player, net.minecraft.sounds.SoundEvent sound, float pitch) {
        player.connection.send(new ClientboundSoundPacket(net.minecraft.core.Holder.direct(sound), SoundSource.MASTER,
                player.getX(), player.getY(), player.getZ(), .5F, pitch, player.getRandom().nextLong()));
    }
    /** One chime a line, rising: the second, third and fourth lines are a step, a third and a fifth above the first. */
    private static final float[] LESSON_PITCH = {1F, 1.122F, 1.26F, 1.498F};

    /**
     * Tells every player online one teaching line, with a light chime each. The first line rides on the 180-second
     * chime the viewers already hear, so {@code chimed} (who just heard it) are not chimed twice.
     */
    private static void teach(MinecraftServer server, int line, Set<UUID> chimed) {
        dev.rushorrot.notice.Notices.broadcast(server, DuskPactLessons.LINES.get(line));
        for (var player : server.getPlayerList().getPlayers()) {
            if (player.connection == null || !player.connection.isAcceptingMessages()) continue;
            if (line == 0 && chimed.contains(player.getUUID())) continue;
            sound(player, SoundEvents.NOTE_BLOCK_CHIME.value(), LESSON_PITCH[line]);
        }
    }
    private static void title(ServerPlayer player, int fadeIn, int stay, int fadeOut, String title, String subtitle) {
        player.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
        player.connection.send(new ClientboundSetSubtitleTextPacket(dev.rushorrot.notice.Notices.styled(subtitle, net.minecraft.network.chat.Style.EMPTY)));
        player.connection.send(new ClientboundSetTitleTextPacket(dev.rushorrot.notice.Notices.styled(title, net.minecraft.network.chat.Style.EMPTY)));
    }
    public static void tick(MinecraftServer server) {
        var binding = BINDINGS.get(server);
        if (binding == null) return;
        var access = binding.access;
        var round = access.snapshot().orElse(null);
        if (round == null) { binding.tab = null; return; }
        if (!round.roundId().equals(binding.roundId)) {
            dev.rushorrot.notice.StatusBars.hideEverywhere(server, binding.bar); binding.viewers.clear(); binding.blockedAt.clear(); binding.introduced.clear();
            binding.lessons = new DuskPactLessons.Round();
            binding.roundId = round.roundId(); binding.wasProtected = false;
        }
        boolean protectedNow = protectedNow(binding);
        var display = protectedNow && !access.locked() ? display(binding, server) : null;
        binding.tab = display == null ? null : display.tab();
        binding.secondsLeft = display == null ? Long.MAX_VALUE : display.seconds();
        boolean barShown = display != null && display.bar();
        var viewers = server.getPlayerList().getPlayers().stream().filter(player -> {
            var participant = round.participants().get(player.getUUID());
            return participant != null && (participant.role().isActiveHuman() || participant.role().isMonster())
                    && !player.isSpectator() && (access.formalLevel(player.level()) || participant.role().isMonster());
        }).toList();
        // Only the status bar arbiter attaches viewers, so a higher bar (observation, a rite) can cover the pact.
        for (var player : server.getPlayerList().getPlayers())
            if (!barShown || !viewers.contains(player)) dev.rushorrot.notice.StatusBars.hide(player, dev.rushorrot.notice.StatusBars.Slot.PACT);
        binding.viewers.keySet().removeIf(player -> server.getPlayerList().getPlayer(player.getUUID()) != player);
        if (display != null) {
            // Only a running countdown speaks: a pause or a lock stops the readings, a release stops the whole block.
            var lesson = display.advancing() ? binding.lessons.advance(display.seconds()) : OptionalInt.empty();
            var chimed = new HashSet<UUID>();
            if (barShown) {
                binding.bar.setName(dev.rushorrot.notice.Notices.styled(display.text(), net.minecraft.network.chat.Style.EMPTY));
                binding.bar.setColor(BossEvent.BossBarColor.valueOf(display.color().name()));
                binding.bar.setProgress(display.progress());
            }
            for (var player : viewers) {
                if (barShown) dev.rushorrot.notice.StatusBars.show(player, dev.rushorrot.notice.StatusBars.Slot.PACT, binding.bar);
                // Wait for the loading screen of the level the player is in (typically the lobby-to-world teleport);
                // play the entire introduction once per player and round.
                if (ClientLevelLoad.loaded(player) && binding.introduced.add(player.getUUID())) {
                    // Vanilla renders the ghost and plays its curse sound; this packet applies no mining fatigue.
                    player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.GUARDIAN_ELDER_EFFECT, 1F));
                    title(player, 10, 80, 20, DuskPact.TITLE, DuskPact.INTRO);
                }
                // A paused clock has no reading: keep the last one, so resuming is not mistaken for crossing the warning again.
                Long previous = display.advancing() ? binding.viewers.put(player, display.seconds()) : binding.viewers.get(player);
                if (previous != null && display.seconds() < previous && display.advancing()) {
                    if (previous > DuskPact.WARNING_SECONDS && display.seconds() <= DuskPact.WARNING_SECONDS) {
                        sound(player, SoundEvents.NOTE_BLOCK_CHIME.value(), LESSON_PITCH[0]);
                        chimed.add(player.getUUID());
                    }
                    if (display.seconds() >= 1 && display.seconds() <= DuskPact.FINAL_SECONDS)
                        sound(player, SoundEvents.NOTE_BLOCK_HAT.value(), display.seconds() <= 3 ? 1.5F : 1);
                }
            }
            if (lesson.isPresent()) teach(server, lesson.getAsInt(), chimed);
        } else if (binding.wasProtected && !protectedNow && challenge(round) && access.overworld() != null && access.data().released()) {
            binding.releasedTick = server.getTickCount();
            for (var player : viewers) {
                // Long enough to read the subtitle about the revival totem a human kill now drops.
                title(player, 5, 70, 10, DuskPact.RELEASED, DuskPact.RELEASED_SUBTITLE);
                sound(player, SoundEvents.BELL_BLOCK, 1);
            }
        }
        binding.wasProtected = protectedNow;
    }
}
