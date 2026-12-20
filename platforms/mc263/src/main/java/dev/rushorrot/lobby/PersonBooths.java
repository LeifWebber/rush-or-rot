package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.LobbyContext;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.lobby.pack.LobbyInstallation;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.record.PlayerSkins;
import dev.rushorrot.world.LobbyWorld;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.SwingAnimation;

/**
 * The camp's person stands (design 自定义假人 2, 作者展位 3): everyone a {@link PersonSource} puts on a point, as a
 * packet-only statue ({@link CampMannequins}) under a {@link BoothPlaque}, sent to every verified camp body. Who stands
 * where, what their plaque says, what a right click opens and whether they hold a book is their source's; everything
 * else is the same for every source:
 * <ul>
 *     <li>the skin ({@link PersonSkins}), looked up when the lobby is installed and again every half an hour
 *     ({@link PersonLookups});</li>
 *     <li>the style ({@link dev.rushorrot.core.lobby.plan.StandStyle}): how it looks at the viewer close by
 *     ({@link PersonTurns}), its pose and what it wears ({@link PersonBodies});</li>
 *     <li>being hit ({@link PersonHits}) where its style allows: every viewer sees it flinch and hears it, it turns to
 *     whoever hit it, and a pretend totem saves it when the blows add up;</li>
 *     <li>its person (design 作者展位 3.5): the plaque says when they are online; while they are in camp and come close,
 *     every viewer's statue turns to them, crouches while they sneak and waves when they swing, and one holding a book
 *     greets them once a minute at most with the enchanting table's sound, a gust of runes and a wave of its book, and
 *     sends a stream of runes from its book to them while they stay ({@link PersonRunes}).</li>
 * </ul>
 *
 * <p>Who the person is ({@link PersonSkins.Identity}): on an online server their Mojang UUID, once known (stored with
 * them, found by their player name, or seen at a login), else their player name; on an offline server always their
 * player name, whatever UUID a lookup found for the skin.
 */
public final class PersonBooths extends PacketBooth<PersonBooths.PersonStand, PacketBooth.Viewer<PersonBooths.PersonStand>> {
    /** The statue follows a viewer this close. */
    static final double WATCH_RANGE = 8;
    /** Its person this close to their own statue is looked at, mirrored and sent the runes, by everyone's statue. */
    static final double SELF_RANGE = 6;
    /** Runes, a greeting and a hit go to viewers whose eyes are this close to the statue. */
    static final double EFFECT_RANGE = 24;
    /** Ticks before a statue greets its person again, and from a greeting to its wave. */
    static final int GREETING_COOLDOWN = 60 * 20, GREETING_WAVE = 6;
    /** Ticks a wave lasts on a client, and a little more: meanwhile the body turns on its own. */
    static final int SWING_TICKS = SwingAnimation.DEFAULT.duration() + 2;
    /** Ticks a statue that was hit keeps looking at whoever hit it. */
    static final int STRUCK_TICKS = 3 * 20;
    /** The action bar line telling an attacker what their blow took off. */
    private static final String STRIKE_HINT = "strike";

    /** Who stands where, for tests and status: whether the person is online now. */
    public record Occupant(LobbyFunction function, Point point, Credit credit, boolean online) {}

    /** One filled stand, shared by every viewer. */
    private static final class Person {
        final PersonSource.Placed placed;
        /** Who the person is, and who the lookups ask about for the skin. */
        final PersonSkins.Identity identity;
        /**
         * The profile's UUID: the one stored with the person, else one derived from the name so the default skin is
         * stable. Only ever a profile's id beside the skin sent with it, never asked about, so any UUID will do.
         */
        final UUID shownId;
        final String profileName;
        final List<ItemStack> gear;
        /** The swirl's turn this stand starts from, so neighbouring statues do not swirl in step. */
        final double phase;
        final PersonHits.Health health = new PersonHits.Health();
        PersonSkins.Shown shown;
        ResolvableProfile profile;
        /** Bumped whenever the profile changes, so each viewer's statue is rebuilt once. */
        long version;
        /**
         * The skin the person was last seen online with, dated, and the connection it was read on: read once a login. A
         * respawn makes a new {@code ServerPlayer} with the same profile on the same connection ({@code
         * PlayerList.respawn}), so going by the player would date the login's skin anew at every death, and past a
         * newer one looked up since.
         */
        PersonSkins.Dated seenSkin;
        ServerGamePacketListenerImpl seenOn;
        /** Whether the person is online, anywhere: the plaque says so; null before the plaque was first written. */
        Boolean online;
        BoothPlaque.Text plaque;
        /** The person while they are in camp; null otherwise. */
        ServerPlayer self;
        /** Whether {@link #self}'s eyes are within {@link #SELF_RANGE} of the statue's. */
        boolean selfNear;
        /** Where this statue looks for everyone this tick, at whoever hit it or at {@link #self}; null to look at each viewer. */
        HeadTurns.Gaze gaze;
        /** Whether the statue crouches: {@link #self} is close by and sneaking. */
        boolean crouching;
        /** {@link #self}'s swing as last seen, so a new one is waved back once. */
        LivingEntity.SwingDescription seenSwing;
        /** The tick of the last greeting, of the wave it asks for (-1 for none pending) and of the last wave. */
        int greetedAt = Integer.MIN_VALUE / 2, waveAt = -1, wavedAt = Integer.MIN_VALUE / 2;
        /** Who last hit it, and when. */
        ServerPlayer striker;
        int struckAt = Integer.MIN_VALUE / 2;

        Person(PersonSource.Placed placed, boolean onlineMode, List<ItemStack> gear, double phase) {
            this.placed = placed; this.gear = gear; this.phase = phase;
            var who = placed.who();
            identity = new PersonSkins.Identity(who, onlineMode);
            var named = !who.name().isEmpty() ? who.name() : who.account() != null ? who.account() : "figure@" + placed.point();
            shownId = who.id() != null ? who.id() : UUID.nameUUIDFromBytes(("ror-credit:" + named).getBytes(StandardCharsets.UTF_8));
            profileName = who.account() != null ? who.account() : who.name();
        }

        PersonSource source() { return placed.source(); }
        Point point() { return placed.point(); }
        StandLook look() { return placed.style().effectiveLook(); }
    }

    /** One stand as one viewer sees it; rebuilt whenever its person's {@link Person#version} moves on. */
    static final class PersonStand extends PacketBooth.Stand {
        final Person person;
        /** How this viewer's statue turns; a new one with every build. */
        PersonTurns turns;
        /** The pose this viewer's statue was last sent. */
        Pose pose;
        PersonStand(Person person) { super(person.point(), person.placed.lineWidth()); this.person = person; }
    }

    private final RandomSource random = RandomSource.create();
    private final PersonRunes runes = new PersonRunes();
    private final PersonLookups lookups = new PersonLookups();
    /** The lobby generation the stands were made for; -1 before the first. */
    private int generation = -1;
    private LobbyInstallation.Pack pack;
    private boolean onlineMode;
    private List<Person> persons = List.of();

    PersonBooths(LobbyInteractions router) { super(router); }

    /**
     * Looks every person's skin up again every {@code ticks} server ticks from the next lobby on, instead of every half
     * hour; 0 or less restores that. Tests only.
     */
    public static void refreshEvery(int ticks) { PersonLookups.refreshEvery(ticks); }

    /** Who stands on each filled stand, in {@link PersonSource#ALL}'s order; empty without any. */
    public List<Occupant> occupants() {
        router.requireThread();
        return persons.stream().map(p -> new Occupant(p.source().function(), p.point(), p.placed.who(), Boolean.TRUE.equals(p.online))).toList();
    }

    /** Every statue entity this exact connection currently shows, in {@link #occupants}' order. */
    public List<Integer> view(ServerPlayer observer) { return statues(observer); }

    /** Whether this exact connection shows every filled stand as it is now: built with the latest skin. */
    public boolean caughtUp(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        return viewer != null && viewer.stands.stream().allMatch(s -> s.model != null && s.version == s.person.version);
    }

    // ---- The shared stands ---------------------------------------------------------------------------------------

    @Override
    void tick(MinecraftServer server) {
        router.requireThread();
        var lobby = LobbyWorld.open(server);
        if (!lobby.ready()) {
            if (hasViewers()) clear();
            return;
        }
        int now = server.getTickCount();
        if (generation != lobby.planGeneration()) install(server, lobby, now);
        if (persons.isEmpty()) return;
        lookups.tick(server, now, persons.stream().map(p -> p.identity.key()).filter(Objects::nonNull).distinct().toList(), () -> closed);
        refresh(server, now);
        prune();
        admit(server, (observer, round) -> new Viewer<>(observer, round, persons.stream().map(PersonStand::new).toList()));
        var effects = new ArrayList<List<Packet<? super ClientGamePacketListener>>>(persons.size());
        for (var person : persons) {
            float rate = person.source().runes();
            effects.add(rate <= 0 ? List.of() : runes.tick(now, person.point(), person.phase, rate,
                    person.selfNear ? person.self.position().add(0, person.self.getBbHeight() * .7, 0) : null, person.selfNear && person.greetedAt == now));
        }
        for (var viewer : viewers()) {
            rebuild(viewer, stand -> stand.person.version, (index, stand, spawn, after) -> build(viewer, stand, spawn));
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            var eye = viewer.owner.getEyePosition();
            for (int i = 0; i < viewer.stands.size(); i++) {
                var stand = viewer.stands.get(i);
                if (stand.model == null) continue;
                var person = stand.person;
                if (stand.plaque != null) {
                    // A new plaque text is only ever a new object: only a change of presence is said again.
                    if (person.plaque != null && stand.plaque.text() != person.plaque) stand.plaque.say(person.plaque, PersonSource.DETAIL_LINES, packets::add);
                    stand.plaque.approach(eye, packets::add);
                }
                var pose = PersonBodies.pose(person.placed.style().pose(), person.crouching);
                if (stand.pose != pose) {
                    stand.pose = pose;
                    PersonBodies.pose(stand.model, pose);
                    var values = stand.model.getEntityData().packDirty();
                    if (values != null) packets.add(new ClientboundSetEntityDataPacket(stand.model.getId(), values));
                }
                if (person.wavedAt == now) packets.add(new ClientboundSwingAnimationPacket(stand.model, InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT));
                var gaze = person.gaze != null ? person.gaze : PersonTurns.follow(person.look(), person.point(), eye, WATCH_RANGE);
                stand.turns.turn(stand.model, gaze, now - person.wavedAt < SWING_TICKS, packets::add);
                var near = effects.get(i);
                if (!near.isEmpty() && eye.distanceToSqr(LobbyWorld.position(person.point()).add(0, 1, 0)) <= EFFECT_RANGE * EFFECT_RANGE) packets.addAll(near);
            }
            viewer.bundle(packets);
        }
    }

    /** {@code stand}'s statue for {@code viewer}, in its person's skin, gear and pose, under its plaque if it has one. */
    private static void build(Viewer<PersonStand> viewer, PersonStand stand, java.util.function.Consumer<Packet<? super ClientGamePacketListener>> spawn) {
        var person = stand.person;
        var level = viewer.owner.level();
        var model = CampMannequins.statue(level, person.point(), 0, person.profile, person.gear);
        stand.pose = PersonBodies.pose(person.placed.style().pose(), false);
        PersonBodies.pose(model, stand.pose);
        var plaque = person.plaque == null ? null
                : BoothPlaque.over(level, person.point(), person.placed.lineWidth(), person.plaque, PersonSource.DETAIL_LINES, viewer.owner.getEyePosition());
        stand.show(model, plaque, spawn);
        stand.turns = new PersonTurns(person.look(), person.point());
    }

    /** A new lobby, or the server's first: who stands where, and a fresh lookup of everybody's latest skin. */
    private void install(MinecraftServer server, LobbyWorld lobby, int now) {
        clear();
        generation = lobby.planGeneration();
        pack = lobby.installation().map(LobbyInstallation::pack).orElse(null);
        onlineMode = server.usesAuthentication();
        var plan = lobby.plan();
        var next = new ArrayList<Person>();
        for (var source : PersonSource.ALL) {
            for (var placed : source.place(plan, pack)) {
                var gear = PersonBodies.gear(placed.style(), source.book(placed, pack), placed.point(), server.registryAccess());
                next.add(new Person(placed, onlineMode, gear, next.size() * 2.4));
            }
        }
        persons = List.copyOf(next);
        lookups.reset(now);
    }

    /**
     * Each stand as it is now: its skin (a change rebuilds the statue), whether its person is online (a change re-says
     * the plaque), whoever just hit it, and, while its person is in camp, how close they are, whether they sneak or
     * swing, and whether it is time to greet them.
     */
    private void refresh(MinecraftServer server, int now) {
        var players = server.getPlayerList();
        for (var person : persons) {
            var who = person.placed.who();
            var identity = person.identity;
            // A UUID found by name is who the person is on an online server; on an offline one it only lent the skin.
            var found = lookups.found(identity.key());
            if (found != null && identity.id() == null) identity.learn(found.id(), lookups);
            var online = recognise(players, person);
            if (online != null) identity.learn(online.getUUID(), lookups);
            if (online != null && person.seenOn != online.connection) {
                person.seenOn = online.connection;
                var own = PlayerSkins.sendable(PlayerSkins.of(online));
                if (own != null) person.seenSkin = new PersonSkins.Dated(own, now);
            }
            var shown = PersonSkins.choose(person.seenSkin, online != null, lookups.skin(identity.key()), who.skin(), who.account(),
                    lookups.answered(identity.key()));
            if (person.profile == null || !shown.equals(person.shown)) {
                person.shown = shown;
                person.profile = PersonSkins.profile(shown, person.shownId, person.profileName);
                person.version++;
            }
            if (person.online == null || person.online != (online != null)) {
                person.online = online != null;
                person.plaque = person.source().plaque(person.placed, person.online);
            }
            var self = online != null && inCamp(online) ? online : null;
            boolean wasNear = person.selfNear;
            person.self = self;
            // The runes go by the distance alone; the head's dead zone right over the statue only keeps the head still.
            person.selfNear = self != null && self.getEyePosition().distanceToSqr(LobbyWorld.position(person.point()).add(0, PersonTurns.EYE, 0)) <= SELF_RANGE * SELF_RANGE;
            person.gaze = gaze(person, now);
            person.crouching = person.selfNear && self.isShiftKeyDown();
            boolean greets = person.source().runes() > 0;
            if (greets && person.selfNear && !wasNear && now - person.greetedAt >= GREETING_COOLDOWN) {
                person.greetedAt = now;
                person.waveAt = now + GREETING_WAVE;
            }
            // A swing is a new description each time it starts, so one never counts twice.
            var swing = self == null ? null : self.getCurrentSwing();
            boolean swung = swing != null && swing != person.seenSwing && person.selfNear;
            person.seenSwing = swing;
            if (person.waveAt == now) { person.waveAt = -1; swung = true; }
            if (swung) person.wavedAt = now;
        }
    }

    /** The person on {@code players} now, by UUID once known on an online server, else by player name; null when offline. */
    private ServerPlayer recognise(PlayerList players, Person person) {
        var id = person.identity.id();
        if (id != null) return players.getPlayer(id);
        var account = person.placed.who().account();
        return account == null ? null : players.getPlayerByName(account);
    }

    /**
     * Where the statue looks for every viewer: at whoever hit it in the last {@link #STRUCK_TICKS}, else at its person
     * close by; null to look at each viewer.
     */
    private HeadTurns.Gaze gaze(Person person, int now) {
        var look = person.look();
        if (look == StandLook.STILL) return null;
        var striker = person.striker;
        if (striker != null && now - person.struckAt < STRUCK_TICKS && !striker.isRemoved() && LobbyWorld.isLobby(striker.level())) {
            var toward = PersonTurns.struck(look, person.point(), striker.getEyePosition(), EFFECT_RANGE);
            if (toward.watching()) return toward;
        }
        if (person.selfNear) {
            var toward = PersonTurns.follow(look, person.point(), person.self.getEyePosition(), SELF_RANGE);
            if (toward.watching()) return toward;
        }
        return null;
    }

    /**
     * A person counts as in camp (design 作者展位 3.5) while a verified camp body, not observing a round and not an
     * administrator spectating: never while in the round or in the workshop. Only then does the statue answer them.
     */
    private static boolean inCamp(ServerPlayer player) {
        return PlayerProfiles.verifiedLobbyBody(player) && !PlayerProfiles.observing(player) && !PlayerProfiles.isAdministrativeSpectator(player);
    }

    // ---- Clicks --------------------------------------------------------------------------------------------------

    /** Right-clicking a statue opens what its source says it opens, if anything. */
    @Override
    void open(ServerPlayer observer, Viewer<PersonStand> viewer, PersonStand stand) {
        var dialog = stand.person.source().page(stand.person.placed, pack);
        if (dialog != null) observer.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
    }

    /**
     * A left click on a statue its style lets be hit, checked like a right click (design 自定义假人 2.5): the attacker's
     * charge is spent as vanilla's attack spends it, and unless the statue is still recovering every viewer within
     * {@link #EFFECT_RANGE} sees and hears the same hit, and the attacker alone reads on their action bar what it took
     * off ({@link PersonHits#said}). A statue that cannot be hit only swallows the click.
     */
    @Override
    void strike(ServerPlayer attacker, Viewer<PersonStand> viewer, PersonStand stand) {
        var person = stand.person;
        if (!person.placed.style().hittable()) return;
        if (router.validate(attacker, viewer.round, LobbyContext.HISTORY, stand.model.position().add(0, 1, 0)) != LobbyInteractions.Result.ACCEPTED) return;
        var blow = PersonHits.Blow.of(attacker);
        // The attack packet never reaches vanilla, whose attack would spend the charge.
        attacker.resetOnlyAttackStrengthTicker();
        int now = attacker.level().getServer().getTickCount();
        var outcome = person.health.strike(now, blow.damage());
        if (outcome == PersonHits.Outcome.IGNORED) return;
        person.striker = attacker;
        person.struckAt = now;
        // An ongoing line, not a flash: the same number twice running would not be sent again, and fade under the blows.
        router.hints(attacker).offer(STRIKE_HINT, LobbyHints.Priority.NOTICE, PersonHits.said(blow), System.nanoTime() / 1_000_000 + PersonHits.SAID_MILLIS);
        long seed = random.nextLong();
        float pitch = (random.nextFloat() - random.nextFloat()) * .2f + 1;
        var feet = LobbyWorld.position(person.point());
        for (var other : viewers()) {
            var shown = other.stands.stream().filter(s -> s.person == person && s.model != null).findFirst().orElse(null);
            if (shown == null || other.owner.getEyePosition().distanceToSqr(feet.add(0, 1, 0)) > EFFECT_RANGE * EFFECT_RANGE) continue;
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            PersonHits.effects(attacker, shown.model, blow, outcome, seed, pitch, packets::add);
            other.bundle(packets);
        }
    }
}
