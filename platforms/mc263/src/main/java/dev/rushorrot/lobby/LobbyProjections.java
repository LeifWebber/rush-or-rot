package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.lobby.LobbyContext;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.world.LobbyWorld;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.Vec3;

/**
 * Per-connection, packet-only FULL mannequins. Never added to a world, player list or tracker.
 *
 * <p>Two layers: a {@link Target} is who stands in a slot and whether it can be hunted, and changing it rebuilds
 * the page; a {@link Look} is what the model shows (its plaque, glow, worn gear) and is updated in place, only
 * the parts that changed, so live gear and bounty never make the models flicker. What a model says floats over it on
 * a {@link BoothPlaque}; the mannequin's own name tag stays off.
 */
public final class LobbyProjections {
    /** {@code SHELTERED}: a late entrant's first minutes (初入荒野); it can be watched but not hunted yet. */
    public enum State { AVAILABLE, AWAY, DEAD, EMPTY, RESTORING, CLOSED, SHELTERED }
    /** Identity of a slot; clicks are judged on this layer only. */
    public record Target(GameProfile originalProfile, int life, State state) {
        public Target { Objects.requireNonNull(originalProfile); Objects.requireNonNull(state); if (life < 1) throw new IllegalArgumentException("life"); }
    }
    /** Presentation of a slot. {@code gear} holds display copies keyed by slot; a missing slot is shown empty. */
    public record Look(BoothPlaque.Text plaque, boolean glowing, Map<EquipmentSlot, ItemStack> gear) {
        public static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
                EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND);
        public Look { Objects.requireNonNull(plaque); gear = Map.copyOf(gear); }
        /** The bare look of a target nobody decorated: its name and, when it cannot be hunted, why, read from afar. */
        public static Look plain(Target target) {
            var name = Component.literal(target.originalProfile.name());
            return new Look(target.state == State.AVAILABLE ? BoothPlaque.Text.of(name)
                    : BoothPlaque.Text.lines(List.of(name, unavailable(stateText(target.state))), List.of()), false, Map.of());
        }
        ItemStack worn(EquipmentSlot slot) { return gear.getOrDefault(slot, ItemStack.EMPTY); }
    }
    /** Why a model cannot be hunted, under its name: grey, as nothing to act on. */
    public static Component unavailable(String why) { return Component.literal(why).withStyle(ChatFormatting.GRAY); }
    public static String stateText(State state) {
        return switch (state) {
            case AWAY -> "离线"; case DEAD -> "已阵亡";
            case RESTORING -> "正在复生"; case SHELTERED -> dev.rushorrot.core.hunt.LateShelter.NAME;
            case AVAILABLE, CLOSED, EMPTY -> "暂不可追猎";
        };
    }
    public record Selection(UUID round, UUID target, int life, long generation, int entityId) {}
    public record View(long generation, int page, int pages, List<Selection> entities) {}
    private static final class Model {
        final Mannequin entity; final Target target; final Selection selection; final BoothPlaque plaque;
        Look shown;
        Model(Mannequin entity, Target target, Selection selection, BoothPlaque plaque) {
            this.entity = entity; this.target = target; this.selection = selection; this.plaque = plaque;
        }
        Mannequin entity() { return entity; }
        Selection selection() { return selection; }
    }
    private static final class Page {
        final ServerPlayer owner; final ServerGamePacketListenerImpl connection; final UUID round;
        /** The client level the models were spawned into; see {@link ClientLevelLoad#ror$levelEpoch()}. */
        final int epoch;
        final long generation; final int page; final int pages; final List<Target> targets; final Map<Integer, Model> models;
        final BiConsumer<ServerPlayer, Selection> action, watch;
        Map<UUID, Look> looks;
        /** Detail lines every plaque on the page keeps free, so the names in a row stay level. */
        int reserve;
        Page(ServerPlayer owner, UUID round, long generation, int page, int pages,
             List<Target> targets, Map<Integer, Model> models, BiConsumer<ServerPlayer, Selection> action,
             BiConsumer<ServerPlayer, Selection> watch, Map<UUID, Look> looks, int reserve) {
            this.owner = owner; connection = owner.connection; epoch = ClientLevelLoad.epoch(owner);
            this.round = round; this.generation = generation; this.page = page;
            this.pages = pages; this.targets = targets; this.models = models; this.action = action; this.watch = watch; this.looks = looks;
            this.reserve = reserve;
        }
        IntStream ids() { return models.values().stream().flatMapToInt(m -> IntStream.of(m.entity.getId(), m.plaque.id())); }
    }
    /** Detail lines a plaque keeps free when its owner says nothing else: the target's whereabouts. */
    public static final int DETAIL_LINES = 1;
    private final LobbyInteractions router;
    private final Map<UUID, Page> pages = new HashMap<>();
    private long generation;
    // Uses vanilla's shared monotonic entity allocator. Fail closed before signed-int rollover;
    // NEVER setId/recycle a removed model, even for the same UUID or a replacement connection.
    private static int lastNativeId = -1;
    LobbyProjections(LobbyInteractions router) { this.router = router; }

    /** Supply stable UUID slots (including DEAD holes); ordering/state is the round service's responsibility. */
    public View show(ServerPlayer observer, UUID round, List<Target> targets, int page, BiConsumer<ServerPlayer, Selection> action) {
        return show(observer, round, targets, page, action, (actor, selected) -> { });
    }
    /** Right-click runs {@code action} (hunt); left-click runs {@code watch} (ride the target's camera). */
    public View show(ServerPlayer observer, UUID round, List<Target> targets, int page,
                     BiConsumer<ServerPlayer, Selection> action, BiConsumer<ServerPlayer, Selection> watch) {
        return show(observer, round, targets, Map.of(), DETAIL_LINES, page, action, watch);
    }
    /**
     * Builds the page with each model already wearing its look, every plaque keeping {@code reserve} detail lines free;
     * later looks go through {@link #decorate}.
     */
    public View show(ServerPlayer observer, UUID round, List<Target> targets, Map<UUID, Look> looks, int reserve, int page,
                     BiConsumer<ServerPlayer, Selection> action, BiConsumer<ServerPlayer, Selection> watch) {
        router.requireThread(); looks = Map.copyOf(looks); Objects.requireNonNull(action); Objects.requireNonNull(watch); targets = List.copyOf(targets);
        if (reserve < 0) throw new IllegalArgumentException("Negative reserve");
        if (router.validate(observer, round, LobbyContext.DISPLAY, observer.getEyePosition()) != LobbyInteractions.Result.ACCEPTED)
            throw new IllegalStateException("Display not available to this connection");
        if (targets.stream().map(t -> t.originalProfile.id()).distinct().count() != targets.size()) throw new IllegalArgumentException("Duplicate target UUID");
        // Slots are ordered by (y, z, x); a page holds one target per slot.
        var slots = LobbyWorld.open(observer.level().getServer()).plan().points(LobbyFunction.DISPLAY_SLOT);
        int capacity = slots.size();
        var widths = BoothPlaque.lineWidths(slots);
        var eye = observer.getEyePosition();
        int count = pages(targets.size(), capacity);
        if (page < 0 || page >= count) throw new IllegalArgumentException("Invalid page");
        var previous = pages.get(observer.getUUID());
        if (previous != null) remove(previous.owner); // invalidate even a replaced connection BEFORE any packet
        long next = generation = Math.incrementExact(generation);
        var models = new LinkedHashMap<Integer, Model>();
        for (int index = page * capacity; index < Math.min(targets.size(), (page + 1) * capacity); index++) {
            var target = targets.get(index);
            if (target.state == State.EMPTY) continue; // Preserve the stable hole without keeping a dead model forever.
            var model = new Mannequin(EntityTypes.MANNEQUIN, observer.level());
            int id = model.getId();
            if (id <= lastNativeId) throw new IllegalStateException("Native entity IDs exhausted; restart required");
            lastNativeId = id;
            var slot = slots.get(index % capacity);
            model.setPos(LobbyWorld.position(slot)); model.setYRot(slot.yaw()); model.setYHeadRot(slot.yaw());
            model.setNoGravity(true); model.setSilent(true);
            // Authenticated profile is never taken from MonsterSkin's rewritten player-info packets.
            model.setComponent(DataComponents.PROFILE, ResolvableProfile.createResolved(target.originalProfile));
            CampMannequins.quiet(model);
            var look = lookOf(looks, target);
            model.setGlowingTag(look.glowing());
            for (var equipment : Look.SLOTS) model.setItemSlot(equipment, look.worn(equipment).copy());
            var selection = new Selection(round, target.originalProfile.id(), target.life, next, id);
            var plaque = BoothPlaque.over(observer.level(), slot, widths[index % capacity], look.plaque(), reserve, eye);
            var built = new Model(model, target, selection, plaque);
            built.shown = look;
            models.put(id, built);
        }
        // Build the entire immutable mapping first. There is no target remap window.
        var display = new Page(observer, round, next, page, count, targets, Map.copyOf(models), action, watch, looks, reserve);
        for (var model : models.values()) {
            pairing(model, observer.connection::send);
            // Everything is sent; later looks send only what they change.
            model.entity.getEntityData().packDirty();
            model.plaque.entity().getEntityData().packDirty();
        }
        pages.put(observer.getUUID(), display);
        return view(observer).orElseThrow();
    }

    /**
     * Everything a client needs to draw {@code model} as it is shown now: the spawn, its non-default data (glow), the
     * gear of its look, then its plaque as its viewer reads it now. Only reads the model; {@link #decorate} keeps entity
     * and look in step.
     */
    private static void pairing(Model model, Consumer<? super Packet<? super ClientGamePacketListener>> send) {
        var entity = model.entity;
        // Not the (entity, data, BlockPos) form: that one sends the block's integer corner, meant for hanging entities.
        send.accept(new ClientboundAddEntityPacket(entity.getId(), entity.getUUID(), entity.getX(), entity.getY(),
                entity.getZ(), entity.getXRot(), entity.getYRot(), entity.getType(), 0, Vec3.ZERO, entity.getYHeadRot()));
        send.accept(new ClientboundSetEntityDataPacket(entity.getId(), Objects.requireNonNull(entity.getEntityData().getNonDefaultValues())));
        var worn = new ArrayList<com.mojang.datafixers.util.Pair<EquipmentSlot, ItemStack>>();
        for (var equipment : Look.SLOTS) if (!model.shown.worn(equipment).isEmpty())
            worn.add(com.mojang.datafixers.util.Pair.of(equipment, model.shown.worn(equipment).copy()));
        if (!worn.isEmpty()) send.accept(new ClientboundSetEquipmentPacket(entity.getId(), worn));
        model.plaque.pairing(send);
    }

    /**
     * The packets that bring a client that has only the server's own state to what {@code observer}'s client is shown
     * of the hunt display right now, none of which the world holds: every model of this exact connection's page and its
     * plaque, with the look it was last sent ({@link #pairing}, as {@link #show} sends it). Empty while this connection
     * shows no page. Server thread; it only reads, and sends nothing.
     */
    public List<Packet<?>> restatement(ServerPlayer observer) {
        router.requireThread();
        var page = current(observer);
        if (page == null) return List.of();
        var packets = new ArrayList<Packet<?>>();
        for (var model : page.models.values()) pairing(model, packets::add);
        return packets;
    }
    /** How many pages {@code targets} span at {@code capacity} slots per page; never fewer than one. */
    public static int pages(int targets, int capacity) { return Math.max(1, (targets + capacity - 1) / capacity); }
    /** Called by a registered NEXT/PREVIOUS facility; never changes another connection's page. */
    public Optional<View> turn(ServerPlayer observer, int delta) {
        router.requireThread();
        if (delta != -1 && delta != 1) throw new IllegalArgumentException("Page delta must be +/-1");
        var current = current(observer);
        if (current == null) return Optional.empty();
        int next = current.page + delta;
        if (next < 0 || next >= current.pages) return Optional.empty();
        return Optional.of(show(observer, current.round, current.targets, current.looks, current.reserve, next, current.action, current.watch));
    }

    /** {@link #decorate(ServerPlayer, Map, int)}, keeping the page's reserved detail lines. */
    public void decorate(ServerPlayer observer, Map<UUID, Look> looks) {
        router.requireThread();
        var page = current(observer);
        if (page != null) decorate(observer, looks, page.reserve);
    }

    /**
     * Updates the looks of this connection's current page in place: a changed plaque or reserve sends the plaque's
     * changed data, a changed glow the model's, changed gear only the slots that differ. Unchanged models send nothing.
     */
    public void decorate(ServerPlayer observer, Map<UUID, Look> looks, int reserve) {
        router.requireThread();
        if (reserve < 0) throw new IllegalArgumentException("Negative reserve");
        var page = current(observer);
        if (page == null) return;
        page.looks = Map.copyOf(looks);
        page.reserve = reserve;
        for (var model : page.models.values()) {
            var look = lookOf(page.looks, model.target);
            model.plaque.say(look.plaque(), reserve, observer.connection::send);
            if (look.glowing() == model.shown.glowing() && sameGear(look, model.shown)) { model.shown = look; continue; }
            var entity = model.entity;
            if (look.glowing() != model.shown.glowing()) entity.setGlowingTag(look.glowing());
            var data = entity.getEntityData().packDirty();
            if (data != null) observer.connection.send(new ClientboundSetEntityDataPacket(entity.getId(), data));
            var changed = new ArrayList<com.mojang.datafixers.util.Pair<EquipmentSlot, ItemStack>>();
            for (var equipment : Look.SLOTS) {
                if (ItemStack.matches(look.worn(equipment), model.shown.worn(equipment))) continue;
                entity.setItemSlot(equipment, look.worn(equipment).copy());
                changed.add(com.mojang.datafixers.util.Pair.of(equipment, look.worn(equipment).copy()));
            }
            if (!changed.isEmpty()) observer.connection.send(new ClientboundSetEquipmentPacket(entity.getId(), changed));
            model.shown = look;
        }
    }

    private static Look lookOf(Map<UUID, Look> looks, Target target) {
        var look = target.state == State.EMPTY ? null : looks.get(target.originalProfile.id());
        return look != null ? look : Look.plain(target);
    }

    /** ItemStack has no value equality; display copies are compared by item, count and components. */
    private static boolean sameGear(Look a, Look b) {
        for (var equipment : Look.SLOTS) if (!ItemStack.matches(a.worn(equipment), b.worn(equipment))) return false;
        return true;
    }

    /** The plaque over model {@code entityId} on this exact connection's current page. */
    public OptionalInt plaque(ServerPlayer observer, int entityId) {
        router.requireThread();
        var page = current(observer);
        var model = page == null ? null : page.models.get(entityId);
        return model == null ? OptionalInt.empty() : OptionalInt.of(model.plaque.id());
    }

    /** What the plaque over model {@code entityId} says on this exact connection, details included however far it stands. */
    public Optional<BoothPlaque.Text> said(ServerPlayer observer, int entityId) {
        router.requireThread();
        var page = current(observer);
        var model = page == null ? null : page.models.get(entityId);
        return model == null ? Optional.empty() : Optional.of(model.plaque.text());
    }

    public Optional<View> view(ServerPlayer observer) {
        router.requireThread();
        var page = current(observer);
        if (page == null) return Optional.empty();
        return Optional.of(new View(page.generation, page.page, page.pages,
                page.models.values().stream().map(Model::selection).sorted(Comparator.comparingInt(Selection::entityId)).toList()));
    }
    /**
     * Where the models on {@code observer}'s page stand that show somebody: not an empty or closed slot, nor a human who
     * just fell. The way to the wall of quarries leads to one of these (docs/plan/营地去处引导.md 3).
     */
    public List<Vec3> occupied(ServerPlayer observer) {
        router.requireThread();
        var page = current(observer);
        if (page == null) return List.of();
        return page.models.values().stream().filter(m -> switch (m.target.state) {
            case EMPTY, CLOSED, DEAD -> false;
            case AVAILABLE, AWAY, RESTORING, SHELTERED -> true;
        }).map(m -> m.entity.position()).toList();
    }
    /**
     * Where each target's model stands on {@code observer}'s current page, its feet, by the target's UUID; empty when
     * this connection shows no page. A target not on the page is not there (pages turn for their own viewer only).
     */
    public Map<UUID, Vec3> figures(ServerPlayer observer) {
        router.requireThread();
        var page = current(observer);
        if (page == null) return Map.of();
        var out = new HashMap<UUID, Vec3>(page.models.size() * 2);
        for (var model : page.models.values()) out.put(model.selection.target(), model.entity.position());
        return out;
    }
    /** Whether the selected model is a late entrant's sheltered first life. */
    public boolean sheltered(ServerPlayer observer, Selection selected) {
        var page = current(observer);
        var model = page == null ? null : page.models.get(selected.entityId());
        return model != null && model.target.state == State.SHELTERED;
    }
    public Optional<Selection> aimed(ServerPlayer observer) {
        router.requireThread();
        var page = current(observer);
        if (page == null) return Optional.empty();
        var eye = observer.getEyePosition(); var end = eye.add(observer.getViewVector(1).scale(5));
        return page.models.values().stream().filter(m -> huntable(m.target.state))
                .filter(m -> m.entity.getBoundingBox().inflate(.15).clip(eye, end).isPresent())
                .min(Comparator.comparingDouble(m -> m.entity.position().distanceToSqr(eye))).map(Model::selection);
    }
    LobbyInteractions.Result click(ServerPlayer observer, ServerboundInteractPacket packet) {
        var page = current(observer);
        if (page == null) return LobbyInteractions.Result.UNREGISTERED;
        var model = page.models.get(packet.entityId());
        if (model == null) return LobbyInteractions.Result.UNREGISTERED;
        var result = router.validate(observer, page.round, LobbyContext.DISPLAY, model.entity.position().add(0, 1, 0));
        var hit = packet.location();
        if (result == LobbyInteractions.Result.ACCEPTED && (packet.hand() != InteractionHand.MAIN_HAND
                || packet.usingSecondaryAction() || hit != null && (!Double.isFinite(hit.lengthSqr()) || hit.lengthSqr() > 9)))
            result = LobbyInteractions.Result.INPUT;
        // A sheltered model still reaches the hunt action, which refuses it and says why.
        if (result == LobbyInteractions.Result.ACCEPTED && !huntable(model.target.state)) result = LobbyInteractions.Result.UNAVAILABLE;
        if (result == LobbyInteractions.Result.ACCEPTED) page.action.accept(observer, model.selection);
        return result;
    }
    LobbyInteractions.Result attack(ServerPlayer observer, int entityId) {
        var page = current(observer);
        if (page == null) return LobbyInteractions.Result.UNREGISTERED;
        var model = page.models.get(entityId);
        if (model == null) return LobbyInteractions.Result.UNREGISTERED;
        var result = router.validate(observer, page.round, LobbyContext.DISPLAY, model.entity.position().add(0, 1, 0));
        // A sheltered model still reaches the hunt action, which refuses it and says why.
        if (result == LobbyInteractions.Result.ACCEPTED && !huntable(model.target.state)) result = LobbyInteractions.Result.UNAVAILABLE;
        if (result == LobbyInteractions.Result.ACCEPTED) page.watch.accept(observer, model.selection);
        return result;
    }
    /**
     * The page this exact connection still shows. A respawn packet since it was built means the client may have dropped
     * its models (a watch and its sneak can come and go inside one tick window, so no tick ever saw the body leave); the
     * page then reads as absent, and the round service rebuilds it with fresh IDs.
     */
    private Page current(ServerPlayer observer) {
        var page = pages.get(observer.getUUID());
        return page != null && page.owner == observer && page.connection == observer.connection
                && page.epoch == ClientLevelLoad.epoch(observer) ? page : null;
    }
    private static boolean huntable(State state) { return state == State.AVAILABLE || state == State.SHELTERED; }
    public void remove(ServerPlayer observer) {
        router.requireThread(); var page = pages.get(observer.getUUID());
        if (page == null || page.owner != observer) return;
        pages.remove(observer.getUUID());
        if (page.connection == observer.connection && page.connection.isAcceptingMessages())
            page.connection.send(new ClientboundRemoveEntitiesPacket(page.ids().toArray()));
    }
    /** Drops pages their viewers may no longer see, and shows or hides each plaque's details as its viewer walks. */
    void tick() {
        for (var page : List.copyOf(pages.values())) {
            if (router.validate(page.owner, page.round, LobbyContext.DISPLAY, page.owner.getEyePosition()) != LobbyInteractions.Result.ACCEPTED) {
                remove(page.owner);
                continue;
            }
            if (current(page.owner) != page) continue;
            var eye = page.owner.getEyePosition();
            for (var model : page.models.values()) model.plaque.approach(eye, page.connection::send);
        }
    }
    public void clear() { router.requireThread(); for (var page : List.copyOf(pages.values())) remove(page.owner); }
}
