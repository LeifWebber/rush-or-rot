package dev.hardrush.lobby;

import dev.hardrush.core.combat.CombatOrigin;
import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.lobby.ArrivalText;
import dev.hardrush.core.lobby.ArrivalText.Death;
import dev.hardrush.core.round.Bounty;
import dev.hardrush.core.round.MonsterCoins;
import dev.hardrush.core.round.Participant;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.core.round.TotemDrop;
import dev.hardrush.core.round.Trophy;
import dev.hardrush.notice.Notices;
import dev.hardrush.observe.Observation;
import dev.hardrush.player.ClientLevelLoad;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.revival.TrophyHead;
import java.util.*;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityEvent;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.component.DeathProtection;

/**
 * What a commit brought a player, told once its body stands in camp and the client shows it: kills, seized totems and
 * deaths (docs/plan/猎杀成功与阵亡播报.md 3.2). Anything sent earlier is lost to the death screen or to the loading screen,
 * which also stops every sound. Main thread, memory only: nothing is told after a reconnect or a restart.
 */
public final class CampArrivals {
    /**
     * A human's death as {@code AFTER_DEATH} saw it. Whom it went to is not in here: the engine judges {@code
     * killCredit} on the snapshot the batch commits from, and so does {@link #verdict}.
     */
    public record DeathReport(UUID roundId, UUID player, int life, Optional<CombatOrigin> killCredit, boolean kept,
                              boolean avenged, ServerGamePacketListenerImpl connection) {}
    /** How a death is worded, and the monster or human it went to. */
    private record Verdict(Death kind, Optional<UUID> killer) {
        static final Verdict OTHER = new Verdict(Death.OTHER, Optional.empty());
    }
    /** The round as arrivals see it. */
    interface Access {
        Optional<RoundSnapshot> committed();
        /** The player's body stands where its committed role belongs. */
        boolean bodyReady(ServerPlayer player, Participant participant);
    }

    private enum Kind { HUNT, SEIZED, DEATH, NOTE }
    /** {@link Notices#title}'s fade in, stay and fade out. */
    static final int TITLE_TICKS = 90;
    /** The full-screen head of a hunt plays 40 ticks; a title at once would lie over it. */
    static final int HUNT_TITLE_DELAY = 30;
    /** How long an entry without a title keeps the next one waiting: an action-bar line's three seconds. */
    static final int NOTE_TICKS = 60;

    private static final class Arrival {
        final Kind kind;
        final ServerGamePacketListenerImpl connection;
        final int life;
        final List<Trophy> trophies = new ArrayList<>();
        /** Highlighted names of the killed, hunts only. */
        final List<String> victims = new ArrayList<>();
        /** Server ticks this entry has played; 0 while it waits to start. */
        int tick;
        int totems, coins;
        String coinReason = "";
        /** A dead human's stars, when the witch hands it the starting fund herself; 0 for the plain coin line. */
        int fundStars;
        boolean avenged;
        /** The wording of everything but hunts, which merge until they play. */
        ArrivalText.Title fixed;
        String note;
        boolean chime;
        Arrival(Kind kind, ServerPlayer player, Participant participant) {
            this.kind = kind; connection = player.connection; life = participant.lifeSequence();
        }
        ArrivalText.Title title() { return kind == Kind.HUNT ? ArrivalText.hunt(victims, Math.max(1, totems), avenged) : fixed; }
        int titleAt() { return kind == Kind.HUNT ? HUNT_TITLE_DELAY : 0; }
        int end() { return kind == Kind.NOTE ? NOTE_TICKS : titleAt() + TITLE_TICKS; }
    }

    private static final Map<MinecraftServer, CampArrivals> INSTANCES = new IdentityHashMap<>();
    private final MinecraftServer server;
    private final Access access;
    private final Map<UUID, ArrayDeque<Arrival>> queues = new HashMap<>();
    /** One report per human, from just before its death is captured until the batch commits. */
    private final Map<UUID, DeathReport> reports = new HashMap<>();

    CampArrivals(MinecraftServer server, Access access) { this.server = server; this.access = access; }

    static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new CampArrivals(server, access)); }
    static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }
    static void clear(MinecraftServer server) { var arrivals = INSTANCES.get(server); if (arrivals != null) arrivals.clear(); }
    static void disconnected(ServerPlayer player) {
        var arrivals = INSTANCES.get(player.level().getServer());
        if (arrivals != null) arrivals.disconnect(player);
    }
    static void committed(MinecraftServer server, RoundSnapshot before, RoundSnapshot after, String event) {
        var arrivals = INSTANCES.get(server);
        if (arrivals != null) arrivals.commit(before, after, event);
    }
    static void tick(MinecraftServer server) { var arrivals = INSTANCES.get(server); if (arrivals != null) arrivals.run(); }

    /**
     * Before the death is captured, since its batch may commit inside that call. False when this life's death was
     * already reported; only a report that was taken may be {@linkplain #withdraw withdrawn}.
     */
    public static boolean report(MinecraftServer server, DeathReport report) {
        var arrivals = INSTANCES.get(server);
        return arrivals != null && arrivals.take(report);
    }
    /** The session refused the death {@code report} was about. */
    public static void withdraw(MinecraftServer server, DeathReport report) {
        var arrivals = INSTANCES.get(server);
        if (arrivals != null) arrivals.reports.remove(report.player(), report);
    }

    boolean take(DeathReport report) {
        var known = reports.get(report.player());
        if (known != null && known.roundId().equals(report.roundId()) && known.life() == report.life()) return false;
        reports.put(report.player(), report);
        return true;
    }

    private void clear() { queues.clear(); reports.clear(); }

    /** The reports stay: whoever killed the leaving player still reads them. */
    void disconnect(ServerPlayer player) { queues.remove(player.getUUID()); }

    /** Reads a commit before the bodies it moves are moved. */
    void commit(RoundSnapshot before, RoundSnapshot after, String event) {
        if (!before.roundId().equals(after.roundId())) { clear(); return; }
        boolean open = after.phase() == RoundPhase.RUNNING || after.phase() == RoundPhase.RESCUE;
        if (!open) queues.clear();
        boolean deaths = "DEATH_BATCH".equals(event);
        for (var p : after.participants().values()) {
            var old = before.participants().get(p.id());
            if (old == null) continue;
            // The humans a defeat locked are told at once, whatever the monster itself will read.
            boolean fell = deaths && old.role() == ParticipantRole.MONSTER_DEPLOYED && p.role() == ParticipantRole.MONSTER_LOBBY;
            var wary = fell ? tellLocked(after, old, p) : List.<String>of();
            var player = server.getPlayerList().getPlayer(p.id());
            if (player == null) continue;
            int coins = p.wallet().coins() - old.wallet().coins();
            int totems = p.revivalCharges() - old.revivalCharges();
            String reason = ArrivalText.coinReason(event, old.role().isActiveHuman(), totems > 0).orElse("");
            var arrival = open && after.rules().mode() == GameMode.HARDCORE
                    ? arrival(player, before, after, old, p, event, fell, wary) : null;
            if (arrival != null) {
                arrival.coins = Math.max(0, coins); arrival.coinReason = reason;
                // The fund follows the stars the human died with, read as the engine read them (docs/plan/阵亡启动资金.md).
                if (arrival.kind == Kind.DEATH && Bounty.enabled(before.rules()))
                    arrival.fundStars = Bounty.standing(before.rules(), before.participants(), p.id()).stars();
                enqueue(p.id(), arrival);
                continue;
            }
            if (coins > 0) tellCoins(player, coins, p.wallet().coins(), reason);
            // A human's pickup tells itself (TotemDrops); its other gains are used in the world.
            if (totems > 0 && p.role() == ParticipantRole.HUMAN_ACTIVE && !"TOTEM_PICKUP".equals(event)) {
                Notices.hint(player, "获得 " + Notices.key(totems) + " 个复生图腾 · 拿在手上阵亡时原地复生");
                LobbyRuntime.sound(player, true);
            }
        }
        // Only now: a kill and the death it caused are read from the same report.
        if (deaths) for (var p : after.participants().values()) if (p.role() != ParticipantRole.HUMAN_ACTIVE) reports.remove(p.id());
    }

    /** What this commit tells {@code p} once it is ready, null for nothing. A kill outranks the killer's own defeat. */
    private Arrival arrival(ServerPlayer player, RoundSnapshot before, RoundSnapshot after, Participant old, Participant p,
            String event, boolean fell, List<String> wary) {
        boolean deaths = "DEATH_BATCH".equals(event);
        int totems = p.revivalCharges() - old.revivalCharges();
        if (old.role().isMonster() && p.role().isMonster()) {
            var heads = new ArrayList<Trophy>();
            if (deaths) for (var head : p.trophies().held())
                if (old.trophies().held().stream().noneMatch(known -> known.id().equals(head.id()))) heads.add(head);
            if (!heads.isEmpty() || deaths && totems > 0) return hunt(player, before, after, p, heads, totems);
            if (totems > 0) return switch (event) {
                case "TOTEM_SAVE" -> seized(player, p, after.participants().values().stream()
                        .filter(other -> before.participants().containsKey(other.id())
                                && other.revivalCharges() < before.participants().get(other.id()).revivalCharges())
                        .findFirst().map(victim -> ArrivalText.forcedOut(Notices.key(victim.name()))).orElseGet(ArrivalText::pickedUp));
                case "TOTEM_PICKUP" -> seized(player, p, ArrivalText.pickedUp());
                default -> {
                    var granted = note(player, p, ArrivalText.granted(totems));
                    granted.chime = true;
                    yield granted;
                }
            };
            return fell ? note(player, p, ArrivalText.defeated(wary, LobbyRuntime.paidCreeper(after.rules(), old))) : null;
        }
        return deaths && old.role() == ParticipantRole.HUMAN_ACTIVE && p.role() == ParticipantRole.MONSTER_LOBBY
                ? death(player, before, after, old, p) : null;
    }

    private Arrival hunt(ServerPlayer player, RoundSnapshot before, RoundSnapshot after, Participant hunter, List<Trophy> heads, int totems) {
        var hunt = new Arrival(Kind.HUNT, player, hunter);
        hunt.trophies.addAll(heads);
        hunt.totems = totems;
        var killed = new LinkedHashMap<UUID, String>();
        for (var head : heads) killed.put(head.victim(), head.victimName());
        // Victims without a head: the round was full of them, or none could be prepared.
        for (var victim : after.participants().values()) {
            var old = before.participants().get(victim.id());
            if (old != null && old.role() == ParticipantRole.HUMAN_ACTIVE && victim.role() == ParticipantRole.MONSTER_LOBBY
                    && reportOf(after, old).map(report -> verdict(before, report)).filter(verdict ->
                            verdict.kind() == Death.MONSTER && verdict.killer().filter(hunter.id()::equals).isPresent()).isPresent())
                killed.putIfAbsent(victim.id(), victim.name());
        }
        killed.forEach((id, name) -> {
            hunt.victims.add(Notices.key(name));
            var old = before.participants().get(id);
            hunt.avenged |= old != null && reportOf(after, old).filter(DeathReport::avenged).isPresent();
        });
        return hunt;
    }

    private Arrival death(ServerPlayer player, RoundSnapshot before, RoundSnapshot after, Participant old, Participant p) {
        var report = reportOf(after, old).orElse(null);
        // It left in mid-fight and is already back on another connection: nothing is told after a reconnect.
        if (report != null && report.connection() != player.connection) return null;
        var death = new Arrival(Kind.DEATH, player, p);
        var verdict = report == null ? Verdict.OTHER : verdict(before, report);
        String killer = verdict.killer().map(after.participants()::get).map(k -> Notices.key(k.name())).orElse("");
        death.fixed = ArrivalText.death(verdict.kind(), report != null && report.kept(), killer,
                p.revivalEntitled(), MonsterCoins.enabled(after.rules()), altarSeconds());
        return death;
    }

    private static Arrival seized(ServerPlayer player, Participant p, ArrivalText.Title title) {
        var seized = new Arrival(Kind.SEIZED, player, p);
        seized.fixed = title;
        return seized;
    }

    private static Arrival note(ServerPlayer player, Participant p, String text) {
        var note = new Arrival(Kind.NOTE, player, p);
        note.note = text;
        return note;
    }

    /**
     * Whom the death of {@code report} went to in the batch that committed from {@code before}: the engine's own
     * judgement, which may differ from the one at the death (its killer revived at the altar in between).
     */
    private static Verdict verdict(RoundSnapshot before, DeathReport report) {
        return switch (TotemDrop.release(before, report.player(), report.killCredit()).orElse(null)) {
            case TotemDrop.Release.ToMonster monster -> new Verdict(Death.MONSTER, Optional.of(monster.owner()));
            case TotemDrop.Release.Dropped dropped when dropped.killer().isPresent() -> new Verdict(Death.HUMAN, dropped.killer());
            case null, default -> Verdict.OTHER;
        };
    }

    private Optional<DeathReport> reportOf(RoundSnapshot round, Participant human) {
        return Optional.ofNullable(reports.get(human.id()))
                .filter(report -> report.roundId().equals(round.roundId()) && report.life() == human.lifeSequence());
    }

    /** A hunt joins one still waiting to play; anything else waits its turn. */
    private void enqueue(UUID id, Arrival arrival) {
        var queue = queues.computeIfAbsent(id, ignored -> new ArrayDeque<>());
        if (arrival.kind == Kind.HUNT) for (var waiting : queue) {
            if (waiting.kind != Kind.HUNT || waiting.tick != 0 || stale(waiting, arrival.connection, arrival.life)) continue;
            waiting.trophies.addAll(arrival.trophies);
            waiting.victims.addAll(arrival.victims);
            waiting.totems += arrival.totems; waiting.coins += arrival.coins; waiting.avenged |= arrival.avenged;
            return;
        }
        queue.add(arrival);
    }

    /**
     * The humans a monster's defeat just locked (docs/plan/击败锁定与怪物平衡.md §1), each told at once that it will
     * leave them alone for a while; their names are returned for the monster's own line.
     */
    private List<String> tellLocked(RoundSnapshot after, Participant before, Participant monster) {
        var names = new ArrayList<String>();
        monster.huntLocks().forEach((human, remaining) -> {
            if (remaining <= before.huntLockNanos(human)) return;
            var quarry = after.participants().get(human);
            if (quarry == null) return;
            names.add(Notices.key(quarry.name()));
            var body = server.getPlayerList().getPlayer(human);
            if (body != null) Notices.hint(body, Notices.key(monster.name()) + " 倒下了 · 一段时间内它不会再来找你");
        });
        return names;
    }

    /** One tick of every player's queue: its first entry waits for the body, then plays by server ticks. */
    void run() {
        if (queues.isEmpty()) return;
        var round = access.committed().orElse(null);
        if (round == null || round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE) { queues.clear(); return; }
        queues.entrySet().removeIf(entry -> {
            var queue = entry.getValue();
            var player = server.getPlayerList().getPlayer(entry.getKey());
            var p = round.participants().get(entry.getKey());
            if (player == null || p == null || !p.role().isMonster()) return true;
            queue.removeIf(arrival -> stale(arrival, player.connection, p.lifeSequence()));
            var next = queue.peek();
            if (next == null) return true;
            // A player who looks elsewhere meanwhile (observing, a loading screen) holds the entry where it is.
            if (!ready(player, p)) return false;
            play(player, p, next);
            if (next.tick++ < next.end()) return false;
            queue.poll();
            pointToAltar(player, p, next, queue);
            return queue.isEmpty();
        });
    }

    private static boolean stale(Arrival arrival, ServerGamePacketListenerImpl connection, int life) {
        return arrival.connection != connection || arrival.life != life;
    }

    private boolean ready(ServerPlayer player, Participant p) {
        return player.isAlive() && ClientLevelLoad.loaded(player) && !Observation.observing(player)
                && !PlayerProfiles.isAdministrativeSpectator(player) && access.bodyReady(player, p);
    }

    private void play(ServerPlayer player, Participant p, Arrival arrival) {
        if (arrival.tick == 0) {
            if (arrival.coins > 0 && arrival.fundStars > 0) {
                Notices.personal(player, ArrivalText.startupFund(arrival.fundStars, arrival.coins));
                coinChime(player);
            } else if (arrival.coins > 0) tellCoins(player, arrival.coins, p.wallet().coins(), arrival.coinReason);
            switch (arrival.kind) {
                case HUNT -> {
                    if (!arrival.trophies.isEmpty()) reveal(player, arrival.trophies.getFirst());
                    sound(player, BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE), 1f);
                }
                case SEIZED -> sound(player, BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.PLAYER_LEVELUP), 1f);
                case DEATH -> sound(player, SoundEvents.SOUL_ESCAPE, .5f);
                case NOTE -> {
                    if (arrival.coins > 0) Notices.hintNext(player, arrival.note); else Notices.hint(player, arrival.note);
                    if (arrival.chime) LobbyRuntime.sound(player, true);
                }
            }
        }
        if (arrival.kind != Kind.NOTE && arrival.tick == arrival.titleAt())
            Notices.title(player, arrival.title().title(), arrival.title().subtitle());
    }

    /**
     * The native totem pop, seen by this player alone, showing the victim's head: for entity event 35 the client shows
     * whichever held item protects from death. It is handed one in the off hand, which a hotbar switch on its way cannot
     * change, and gets its own back at once; the pop keeps a copy. The server's inventory never changes.
     */
    private static void reveal(ServerPlayer player, Trophy trophy) {
        // The client asks the main hand first, and would show that item instead.
        if (player.getMainHandItem().has(DataComponents.DEATH_PROTECTION)) return;
        var shown = TrophyHead.item(trophy, player.registryAccess());
        shown.set(DataComponents.DEATH_PROTECTION, DeathProtection.TOTEM_OF_UNDYING);
        player.connection.send(new ClientboundSetPlayerInventoryPacket(Inventory.SLOT_OFFHAND, shown));
        player.connection.send(new ClientboundEntityEventPacket(player, EntityEvent.PROTECTED_FROM_DEATH));
        player.connection.send(new ClientboundSetPlayerInventoryPacket(Inventory.SLOT_OFFHAND, player.getOffhandItem().copy()));
        // The pop's own sound gives way to the challenge's.
        player.connection.send(new ClientboundStopSoundPacket(SoundEvents.TOTEM_USE.location(), null));
    }

    private static void pointToAltar(ServerPlayer player, Participant p, Arrival told, Queue<Arrival> waiting) {
        // Another title follows at once and points there itself.
        if (told.kind != Kind.NOTE && told.title().altarNext() && waiting.stream().allMatch(next -> next.kind == Kind.NOTE)
                && p.revivalEntitled() && p.role() == ParticipantRole.MONSTER_LOBBY)
            Notices.hint(player, ArrivalText.altar(altarSeconds()));
    }

    private static int altarSeconds() { return RevivalAltar.DWELL_TICKS / 20; }

    /** Only the earner hears the native experience chime. */
    private static void tellCoins(ServerPlayer player, int gained, int balance, String reason) {
        Notices.hint(player, Notices.key("+" + gained) + " " + Notices.COINS + (reason.isEmpty() ? "" : "（" + reason + "）")
                + " · 共 " + Notices.key(balance));
        coinChime(player);
    }

    private static void coinChime(ServerPlayer player) {
        player.connection.send(new ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.EXPERIENCE_ORB_PICKUP),
                SoundSource.PLAYERS, player.getX(), player.getY(), player.getZ(), 0.3f, 1.2f, player.getRandom().nextLong()));
    }

    private static void sound(ServerPlayer player, Holder<SoundEvent> sound, float volume) {
        player.connection.send(new ClientboundSoundPacket(sound, SoundSource.PLAYERS, player.getX(), player.getY(), player.getZ(),
                volume, 1f, player.getRandom().nextLong()));
    }
}
