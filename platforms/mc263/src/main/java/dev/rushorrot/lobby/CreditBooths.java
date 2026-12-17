package dev.rushorrot.lobby;

import dev.rushorrot.ModVersion;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.lobby.pack.LobbyInstallation;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.PlayerSkins;
import dev.rushorrot.world.LobbyWorld;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.phys.Vec3;

/**
 * The camp's credit stands (design 作者展位 3): the pack's authors on its {@link LobbyFunction#AUTHOR_SLOT} stands and
 * its co-authors on its {@link LobbyFunction#COAUTHOR_SLOT} stands, in {@link CreditStands}' order, an empty stand
 * showing nothing; and the mod's author ({@link CreditStands#MOD_AUTHOR}) on every
 * {@link LobbyFunction#MOD_AUTHOR_SLOT} stand. Each is a packet-only statue ({@link CampMannequins}) with a
 * {@link BoothPlaque}, sent to every verified camp body, like the archive: an author holds a written book titled with
 * the lobby's name, a co-author a shimmering book and quill, the mod's author a written book titled with the mod's.
 * Its plaque says when the credited player is online.
 *
 * <p>The statue turns, head first and then its whole body ({@link StatueTurn}), to the viewer close by, and back to
 * its stand's facing when nobody is. Enchanting runes swirl into its book from three points circling it.
 *
 * <p>When the credited player is in camp and comes close (design 3.5), every viewer's statue turns to them: once a
 * minute at most it greets them, with the enchanting table's sound, a gust of runes and a wave of the book; while they
 * stay, a stream of runes runs from the book to them, and the statue crouches while they sneak and waves its book when
 * they swing.
 *
 * <p>Skins: the one the credited player was last seen with online, else the latest looked up when the server started
 * or the lobby was installed, else the one the pack recorded at publish, else the default; any of them only when a
 * client can be sent it ({@link PlayerSkins#sendable}). A pack's credits are looked up by the UUID the publish found
 * ({@link ProfileLookup#byId}); the mod's author, who has none stored, by account ({@link ProfileLookup#byNames}),
 * and until that answers is recognised online by account too.
 *
 * <p>Right-clicking a statue opens the lobby's introduction, or the mod's for the mod's author; a left click is
 * swallowed.
 */
public final class CreditBooths extends PacketBooth<CreditBooths.CreditStand, PacketBooth.Viewer<CreditBooths.CreditStand>> {
    /** Every credit plaque keeps room for its role and the 当前在线 line, so the name never moves. */
    static final int DETAIL_LINES = 2;
    /** A mannequin's eyes are a player's. */
    static final double EYE = 1.62;
    static final double WATCH_RANGE = 8;
    /** The statue turns all the way round; its head nods this far up or down. */
    static final float WATCH_YAW = 180, WATCH_PITCH = 40;
    /** The credited player this close to their own statue is looked at and sent the runes, by everyone's statue. */
    static final double SELF_RANGE = 6;
    /** Runes and the greeting's sound go to viewers whose eyes are this close to the statue. */
    static final double RUNE_RANGE = 24;
    /** Runes a tick on average: swirling into an author's book, into a co-author's, and running to the credited player. */
    static final float AUTHOR_RUNES = 1.5f, COAUTHOR_RUNES = .5f, BRIDGE_RUNES = 1.5f;
    /** The runes of a greeting, all in its first tick. */
    static final int GREETING_RUNES = 25;
    /** Ticks before a statue greets its credited player again, and from a greeting to its wave. */
    static final int GREETING_COOLDOWN = 60 * 20, GREETING_WAVE = 6;
    /** Ticks a wave of the book lasts on a client, and a little more: meanwhile the body turns on its own. */
    static final int SWING_TICKS = SwingAnimation.DEFAULT.duration() + 2;
    /** The swirl: points circling the statue that runes rise from, once round in this many ticks, this far out. */
    static final int SWIRL_SOURCES = 3, SWIRL_PERIOD = 100;
    static final double SWIRL_NEAR = 1.5, SWIRL_FAR = 2.5;
    /**
     * An enchanting rune ({@code FlyTowardsPositionParticle}) dips this far below the point it is aimed at by the end
     * of its flight, so it is aimed this far above where it should end.
     */
    private static final double RUNE_DIP = 1.2;
    /** Where a statue's main hand holds its book, from its feet: to its right, forward and up. */
    private static final double HAND_RIGHT = .35, HAND_FORWARD = .2, HAND_UP = .65;
    /** A written book's author line: vanilla has no hard cap, a player name's length reads well. */
    static final int BOOK_AUTHOR = 16;

    /** The mod's name on the mod author's book and introduction. */
    static final String MOD_NAME = "怪猎速通";

    /** Who stands where, for tests and status: whether the credited player is online now. */
    public record Occupant(LobbyFunction function, Point point, Credit credit, boolean online) {}

    /** One filled stand, shared by every viewer. */
    private static final class Booth {
        final LobbyFunction function;
        final Point point;
        final int lineWidth;
        final Credit credit;
        /** The credited player: the credit's, else the one its account was found to be; null while unknown. */
        UUID id;
        /** The profile's UUID: the credited player's, else one derived from the name so the default skin is stable. */
        final UUID shown;
        final List<ItemStack> gear;
        /** The swirl's turn this booth starts from, so neighbouring statues do not swirl in step. */
        final double phase;
        PlayerSkin skin;
        ResolvableProfile profile;
        /** Bumped whenever the profile changes, so each viewer's statue is rebuilt once. */
        long version;
        /** Whether the credited player is online, anywhere: the plaque says so. */
        boolean online;
        /** The credited player while they are in camp; null otherwise. */
        ServerPlayer self;
        /** Whether {@link #self}'s eyes are within {@link #SELF_RANGE} of the statue's: the runes run to them. */
        boolean selfNear;
        /** Where this statue looks for everyone this tick: at {@link #self} close by; null to look at each viewer. */
        HeadTurns.Gaze selfGaze;
        /** Whether the statue crouches: {@link #self} is close by and sneaking. */
        boolean crouching;
        /** {@link #self}'s swing as last seen, so a new one is waved back once. */
        LivingEntity.SwingDescription seenSwing;
        /** The tick of the last greeting, of the wave it asks for (-1 for none pending) and of the last wave of the book. */
        int greetedAt = Integer.MIN_VALUE / 2, waveAt = -1, wavedAt = Integer.MIN_VALUE / 2;
        BoothPlaque.Text plaque;

        Booth(LobbyFunction function, Point point, int lineWidth, Credit credit, String lobby, double phase) {
            this.function = function; this.point = point; this.lineWidth = lineWidth; this.credit = credit; this.phase = phase;
            id = credit.id();
            shown = credit.id() != null ? credit.id() : UUID.nameUUIDFromBytes(("ror-credit:" + credit.name()).getBytes(StandardCharsets.UTF_8));
            var slots = new ArrayList<ItemStack>(Collections.nCopies(CampMannequins.SLOTS.size(), ItemStack.EMPTY));
            slots.set(CampMannequins.SLOTS.indexOf(EquipmentSlot.MAINHAND), switch (function) {
                case AUTHOR_SLOT -> book(lobby, credit.name());
                case MOD_AUTHOR_SLOT -> book(MOD_NAME, credit.name());
                default -> quill();
            });
            gear = List.copyOf(slots);
        }

        /** Whether the statue holds a written book, and the runes swirl into it as thick as an author's. */
        boolean author() { return function != LobbyFunction.COAUTHOR_SLOT; }

        /** Whether the credited player is found by account rather than a stored UUID: the mod's author. */
        boolean byAccount() { return function == LobbyFunction.MOD_AUTHOR_SLOT; }
    }

    /** One booth as one viewer sees it; rebuilt whenever the booth's {@link Booth#version} moves on. */
    static final class CreditStand extends PacketBooth.Stand {
        final Booth booth;
        /** How this viewer's statue is turned; a new one with every build. */
        StatueTurn turn;
        /** Whether this viewer's statue was last sent crouching. */
        boolean crouched;
        CreditStand(Booth booth) { super(booth.point, booth.lineWidth); this.booth = booth; }
    }

    private final RandomSource random = RandomSource.create();
    /** The lobby generation the booths were made for; -1 before the first. */
    private int generation = -1;
    private LobbyInstallation.Pack pack;
    private List<Booth> booths = List.of();
    /**
     * The skin each credited player was last seen with while online, and the player body it was read from: read again
     * only for a new body (a login), never every tick. Always worn before a looked-up one.
     */
    private final Map<UUID, PlayerSkin> seen = new HashMap<>();
    private final Map<UUID, ServerPlayer> seenOn = new HashMap<>();
    /** The latest skin looked up for each credited player since the lobby was installed. */
    private final Map<UUID, PlayerSkin> fetched = new HashMap<>();
    /** Bumped by every refresh, so a lookup answering for an older lobby is ignored. */
    private long lookups;

    CreditBooths(LobbyInteractions router) { super(router); }

    /** Who stands on each filled stand, authors first; empty without any. */
    public List<Occupant> occupants() {
        router.requireThread();
        return booths.stream().map(b -> new Occupant(b.function, b.point, b.credit, b.online)).toList();
    }

    /** Every statue entity this exact connection currently shows, in {@link #occupants}' order. */
    public List<Integer> view(ServerPlayer observer) { return statues(observer); }

    /** Whether this exact connection shows every filled stand as it is now: built with the latest skin. */
    public boolean caughtUp(ServerPlayer observer) {
        router.requireThread();
        var viewer = current(observer);
        return viewer != null && viewer.stands.stream().allMatch(s -> s.model != null && s.version == s.booth.version);
    }

    // ---- The shared booths ---------------------------------------------------------------------------------------

    @Override
    void tick(MinecraftServer server) {
        router.requireThread();
        var lobby = LobbyWorld.open(server);
        if (!lobby.ready()) {
            if (hasViewers()) clear();
            return;
        }
        if (generation != lobby.planGeneration()) install(server, lobby);
        if (booths.isEmpty()) return;
        int now = server.getTickCount();
        refresh(server, now);
        prune();
        admit(server, (observer, round) -> new Viewer<>(observer, round, booths.stream().map(CreditStand::new).toList()));
        var effects = effects(now);
        for (var viewer : viewers()) {
            rebuild(viewer, stand -> stand.booth.version, (index, stand, spawn, after) -> {
                var booth = stand.booth;
                var level = viewer.owner.level();
                stand.show(CampMannequins.statue(level, booth.point, 0, booth.profile, booth.gear),
                        BoothPlaque.over(level, booth.point, booth.lineWidth, booth.plaque, DETAIL_LINES, viewer.owner.getEyePosition()), spawn);
                stand.turn = new StatueTurn(booth.point.yaw());
                stand.crouched = false;
            });
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            var eye = viewer.owner.getEyePosition();
            for (int i = 0; i < viewer.stands.size(); i++) {
                var stand = viewer.stands.get(i);
                if (stand.model == null) continue;
                var booth = stand.booth;
                // A new plaque text is only ever a new object: only a change of presence is said again.
                if (stand.plaque.text() != booth.plaque) stand.plaque.say(booth.plaque, DETAIL_LINES, packets::add);
                stand.plaque.approach(eye, packets::add);
                if (stand.crouched != booth.crouching) {
                    stand.crouched = booth.crouching;
                    stand.model.setPose(booth.crouching ? Pose.CROUCHING : Pose.STANDING);
                    var values = stand.model.getEntityData().packDirty();
                    if (values != null) packets.add(new ClientboundSetEntityDataPacket(stand.model.getId(), values));
                }
                if (booth.wavedAt == now) packets.add(new ClientboundSwingAnimationPacket(stand.model, InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT));
                var gaze = booth.selfGaze != null ? booth.selfGaze : HeadTurns.toward(booth.point, EYE, eye, WATCH_RANGE, WATCH_YAW, WATCH_PITCH);
                stand.turn.turn(stand.model, gaze.yaw(), gaze.pitch(), now - booth.wavedAt < SWING_TICKS, packets::add);
                var near = effects.get(i);
                if (!near.isEmpty() && eye.distanceToSqr(LobbyWorld.position(booth.point).add(0, 1, 0)) <= RUNE_RANGE * RUNE_RANGE) packets.addAll(near);
            }
            viewer.bundle(packets);
        }
    }

    /** A new lobby, or the server's first: who stands where, and a fresh lookup of everybody's latest skin. */
    private void install(MinecraftServer server, LobbyWorld lobby) {
        clear();
        generation = lobby.planGeneration();
        pack = lobby.installation().map(LobbyInstallation::pack).orElse(null);
        seen.clear(); seenOn.clear(); fetched.clear();
        lookups++;
        var next = new ArrayList<Booth>();
        var plan = lobby.plan();
        var credits = pack != null ? pack.credits() : PackCredits.EMPTY;
        for (var function : CreditStands.FUNCTIONS) {
            var points = plan.points(function);
            if (points.isEmpty()) continue;
            // Every stand of a function keeps the room beside it, filled or not.
            var widths = BoothPlaque.lineWidths(points);
            var group = CreditStands.group(function, credits, points.size());
            var filled = CreditStands.filled(function, points, credits);
            for (int i = 0; i < filled.size(); i++) {
                var point = filled.get(i);
                next.add(new Booth(function, point, widths[points.indexOf(point)], group.get(i), pack != null ? pack.name() : "", next.size() * 2.4));
            }
        }
        booths = List.copyOf(next);
        lookUp(server);
    }

    /**
     * Asks for the latest skin of everyone on a stand, one after another on the profile lookups' own thread, each given
     * {@link ProfileLookup#EACH_SECONDS}: by UUID for whoever has one ({@link ProfileLookup#byId}), by account for the
     * mod's author ({@link ProfileLookup#byNames}), who is then known by the UUID found. A skin found is put on at the
     * next tick, behind one the player has been seen online with ({@link #refresh}). A failure keeps the one the pack
     * recorded, or the default.
     */
    private void lookUp(MinecraftServer server) {
        var lookup = ProfileLookup.of(server);
        long asked = lookups;
        var accounts = booths.stream().filter(Booth::byAccount).map(b -> b.credit.account()).distinct().toList();
        if (!accounts.isEmpty()) {
            lookup.byNames(accounts).thenAccept(found -> server.execute(() -> {
                if (closed || asked != lookups) return;
                for (var booth : booths) {
                    var who = booth.byAccount() ? found.get(booth.credit.account().toLowerCase(Locale.ROOT)) : null;
                    if (who == null) continue;
                    booth.id = who.id();
                    if (who.skin() != null) fetched.put(who.id(), who.skin());
                }
            }));
        }
        var ids = booths.stream().map(b -> b.credit.id()).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || !lookup.asksById()) return;
        for (var id : ids) {
            lookup.byId(id).thenAccept(found -> found.map(ProfileLookup.Found::skin).ifPresent(skin ->
                    server.execute(() -> { if (!closed && asked == lookups) fetched.put(id, skin); })));
        }
    }

    /**
     * Each booth as it is now: its skin (a change rebuilds the statue), whether the credited player is online (a change
     * re-says the plaque), and, while they are in camp, how close they are, whether they sneak or swing, and whether it
     * is time to greet them.
     */
    private void refresh(MinecraftServer server, int now) {
        for (var booth : booths) {
            var players = server.getPlayerList();
            var online = booth.id != null ? players.getPlayer(booth.id)
                    : booth.byAccount() ? players.getPlayerByName(booth.credit.account()) : null;
            if (online != null) booth.id = online.getUUID();
            var id = booth.id;
            if (online != null && seenOn.get(id) != online) {
                seenOn.put(id, online);
                var own = PlayerSkins.sendable(PlayerSkins.of(online));
                if (own != null) seen.put(id, own);
            }
            var skin = PlayerSkins.sendable(id == null ? booth.credit.skin()
                    : seen.getOrDefault(id, fetched.getOrDefault(id, booth.credit.skin())));
            if (booth.profile == null || !Objects.equals(skin, booth.skin)) {
                booth.skin = skin;
                booth.profile = PlayerSkins.profile(booth.shown, booth.credit.account() != null ? booth.credit.account() : booth.credit.name(), skin);
                booth.version++;
            }
            if (booth.plaque == null || (online != null) != booth.online) booth.plaque = plaque(booth.function, booth.credit, online != null);
            booth.online = online != null;
            var self = online != null && inCamp(online) ? online : null;
            boolean wasNear = booth.selfNear;
            booth.self = self;
            // The runes go by the distance alone; the head's dead zone right over the statue only keeps the head still.
            booth.selfNear = self != null && self.getEyePosition().distanceToSqr(LobbyWorld.position(booth.point).add(0, EYE, 0)) <= SELF_RANGE * SELF_RANGE;
            HeadTurns.Gaze gaze = null;
            if (booth.selfNear) {
                var toward = HeadTurns.toward(booth.point, EYE, self.getEyePosition(), SELF_RANGE, WATCH_YAW, WATCH_PITCH);
                if (toward.watching()) gaze = toward;
            }
            booth.selfGaze = gaze;
            booth.crouching = booth.selfNear && self.isShiftKeyDown();
            if (booth.selfNear && !wasNear && now - booth.greetedAt >= GREETING_COOLDOWN) {
                booth.greetedAt = now;
                booth.waveAt = now + GREETING_WAVE;
            }
            // A swing is a new description each time it starts, so one never counts twice.
            var swing = self == null ? null : self.getCurrentSwing();
            boolean swung = swing != null && swing != booth.seenSwing && booth.selfNear;
            booth.seenSwing = swing;
            if (booth.waveAt == now) { booth.waveAt = -1; swung = true; }
            if (swung) booth.wavedAt = now;
        }
    }

    /**
     * The credited player counts as in camp (design 3.5) while a verified camp body, not observing a round and not an
     * administrator spectating: never while in the round or in the workshop. Only then does the statue answer them.
     */
    private static boolean inCamp(ServerPlayer player) {
        return PlayerProfiles.verifiedLobbyBody(player) && !PlayerProfiles.observing(player) && !PlayerProfiles.isAdministrativeSpectator(player);
    }

    /** The plaque over a credited statue: the name in its role's colour, the role under it, and whether they are online. */
    static BoothPlaque.Text plaque(LobbyFunction function, Credit credit, boolean online) {
        var name = Component.literal(credit.name()).withStyle(switch (function) {
            case AUTHOR_SLOT -> ChatFormatting.LIGHT_PURPLE;
            case MOD_AUTHOR_SLOT -> ChatFormatting.GOLD;
            default -> ChatFormatting.AQUA;
        });
        var role = Component.literal((function == LobbyFunction.MOD_AUTHOR_SLOT ? MOD_NAME : "本地图") + CreditStands.role(function));
        return online ? BoothPlaque.Text.of(name, role, Component.literal("当前在线").withStyle(ChatFormatting.GREEN))
                : BoothPlaque.Text.of(name, role);
    }

    /** A written book titled with the lobby's name and signed with the author's, cut to what vanilla holds; no pages. */
    static ItemStack book(String lobby, String author) {
        var stack = new ItemStack(Items.WRITTEN_BOOK);
        stack.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(cut(lobby, WrittenBookContent.TITLE_MAX_LENGTH)),
                firstCodePoints(author, BOOK_AUTHOR), 0, List.of(), true));
        return stack;
    }

    /** A book and quill shimmering like the author's written book, which vanilla gives the shimmer of its own. */
    static ItemStack quill() {
        var stack = new ItemStack(Items.WRITABLE_BOOK);
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /** At most {@code max} UTF-16 units of {@code text}, never splitting a code point. */
    static String cut(String text, int max) {
        if (text.length() <= max) return text;
        int end = max;
        if (Character.isLowSurrogate(text.charAt(end)) && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    /** At most {@code max} code points of {@code text}. */
    static String firstCodePoints(String text, int max) {
        int count = text.codePointCount(0, text.length());
        return count <= max ? text : text.substring(0, text.offsetByCodePoints(0, max));
    }

    // ---- Runes ---------------------------------------------------------------------------------------------------

    /**
     * This tick's runes and sounds of each booth, in the booths' order, the same for every viewer near enough:
     * <ul>
     *     <li>nobody to answer: {@link #AUTHOR_RUNES} or {@link #COAUTHOR_RUNES} a tick on average, each rising from
     *     beside one of {@link #SWIRL_SOURCES} points circling the statue {@link #SWIRL_NEAR} to {@link #SWIRL_FAR}
     *     blocks out, into the book in its hand;</li>
     *     <li>the credited player close by: {@link #BRIDGE_RUNES} a tick from the book to their chest;</li>
     *     <li>greeting them: {@link #GREETING_RUNES} at once from all round the statue to their chest, and the
     *     enchanting table's sound.</li>
     * </ul>
     *
     * <p>{@code ParticleTypes.ENCHANT} is vanilla's {@code FlyTowardsPositionParticle}: sent with a count of 0, the
     * client multiplies the offsets by the speed (here 1) into the particle's motion {@code d}
     * ({@code ClientPacketListener.handleParticleEvent}); the particle starts at {@code pos + d} and moves in a straight
     * line to {@code pos} over its life, dipping {@link #RUNE_DIP} blocks lower towards the end (its {@code tick}), as
     * the enchanting table's runes, aimed two blocks over the table, settle on its book. So {@code pos} is
     * {@link #RUNE_DIP} over the end and the offsets are the start less {@code pos}.
     */
    private List<List<Packet<? super ClientGamePacketListener>>> effects(int tick) {
        var out = new ArrayList<List<Packet<? super ClientGamePacketListener>>>(booths.size());
        for (var booth : booths) {
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            var feet = LobbyWorld.position(booth.point);
            if (booth.selfNear) {
                var chest = booth.self.position().add(0, booth.self.getBbHeight() * .7, 0);
                if (booth.greetedAt == tick) {
                    packets.add(new ClientboundSoundPacket(Holder.direct(SoundEvents.ENCHANTMENT_TABLE_USE), SoundSource.BLOCKS,
                            feet.x, feet.y + 1, feet.z, 1f, 1f, random.nextLong()));
                    for (int i = 0; i < GREETING_RUNES; i++) {
                        double angle = random.nextDouble() * Math.PI * 2;
                        packets.add(rune(round(feet, angle, SWIRL_NEAR + random.nextDouble() * (SWIRL_FAR - SWIRL_NEAR)), chest));
                    }
                }
                var hand = hand(booth);
                for (int i = count(BRIDGE_RUNES); i > 0; i--)
                    packets.add(rune(hand.add(jitter(), jitter(), jitter()), chest));
            } else {
                double turn = booth.phase + Math.PI * 2 * (tick % SWIRL_PERIOD) / SWIRL_PERIOD;
                var hand = hand(booth);
                for (int i = count(booth.author() ? AUTHOR_RUNES : COAUTHOR_RUNES); i > 0; i--) {
                    double angle = turn + Math.PI * 2 * random.nextInt(SWIRL_SOURCES) / SWIRL_SOURCES + (random.nextDouble() - .5) * .5;
                    packets.add(rune(round(feet, angle, SWIRL_NEAR + random.nextDouble() * (SWIRL_FAR - SWIRL_NEAR)), hand));
                }
            }
            out.add(packets);
        }
        return out;
    }

    /** {@code rate} on average: its whole part, and one more as often as its fraction. */
    private int count(float rate) { return (int) rate + (random.nextFloat() < rate - (int) rate ? 1 : 0); }

    private double jitter() { return (random.nextDouble() - .5) * .3; }

    /** A spot {@code reach} blocks out from {@code feet} at {@code angle}, somewhere between knee and head height. */
    private Vec3 round(Vec3 feet, double angle, double reach) {
        return feet.add(Math.cos(angle) * reach, .4 + random.nextDouble() * 1.6, Math.sin(angle) * reach);
    }

    /** Where the statue's main hand holds its book, from its stand's facing. */
    private static Vec3 hand(Booth booth) {
        var feet = LobbyWorld.position(booth.point);
        double yaw = Math.toRadians(booth.point.yaw());
        // Facing yaw, forward is (-sin, cos) and the right hand is (-cos, -sin).
        return feet.add(-Math.cos(yaw) * HAND_RIGHT - Math.sin(yaw) * HAND_FORWARD, HAND_UP, -Math.sin(yaw) * HAND_RIGHT + Math.cos(yaw) * HAND_FORWARD);
    }

    private static ClientboundLevelParticlesPacket rune(Vec3 start, Vec3 end) {
        var aim = end.add(0, RUNE_DIP, 0);
        return new ClientboundLevelParticlesPacket(ParticleTypes.ENCHANT, false, false, aim.x, aim.y, aim.z,
                (float) (start.x - aim.x), (float) (start.y - aim.y), (float) (start.z - aim.z), 1, 0);
    }

    // ---- Clicks --------------------------------------------------------------------------------------------------

    /** Right-clicking a statue opens the lobby's introduction, or the mod's for the mod's author. */
    @Override
    void open(ServerPlayer observer, Viewer<CreditStand> viewer, CreditStand stand) {
        var dialog = stand.booth.byAccount() ? modIntroduction(ModVersion.current()) : pack != null ? introduction(pack) : null;
        if (dialog != null) observer.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
    }

    /** The mod's introduction, a notice like the lobby's: the mod's name as its title, then its version and author. */
    static NoticeDialog modIntroduction(String version) {
        var body = Component.empty().append(Component.literal("版本 v" + version).withStyle(ChatFormatting.GRAY))
                .append("\n").append(Component.literal("模组作者：" + CreditStands.MOD_AUTHOR.name()));
        return notice(Component.literal(MOD_NAME), body);
    }

    /**
     * The lobby's introduction (design 3.6), a notice closed by its button or Esc: the name as its title, then the
     * version, the authors, the co-authors when there are any and the description when there is one.
     */
    static NoticeDialog introduction(LobbyInstallation.Pack pack) {
        var title = Component.literal(pack.name());
        var body = Component.empty().append(Component.literal("版本 v" + pack.version()).withStyle(ChatFormatting.GRAY));
        var credits = pack.credits();
        if (!credits.authors().isEmpty()) body.append("\n").append(Component.literal("作者：" + names(credits.authors())));
        if (!credits.coauthors().isEmpty()) body.append("\n").append(Component.literal("共同作者：" + names(credits.coauthors())));
        var description = pack.look().description();
        if (description != null) body.append("\n\n").append(Component.literal(description));
        return notice(title, body);
    }

    /** A notice titled {@code title} saying {@code body}, closed by its button or Esc. */
    private static NoticeDialog notice(Component title, Component body) {
        var common = new CommonDialogData(title, Optional.of(title), true, false, DialogAction.CLOSE,
                List.of(new PlainMessage(body, 250)), List.of());
        return new NoticeDialog(common, new ActionButton(new CommonButtonData(Component.literal("关闭"), 150), Optional.empty()));
    }

    private static String names(List<Credit> credits) { return String.join("、", credits.stream().map(Credit::name).toList()); }
}
