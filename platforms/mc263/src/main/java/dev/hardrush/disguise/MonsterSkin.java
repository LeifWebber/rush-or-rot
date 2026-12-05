package dev.hardrush.disguise;

import com.google.common.collect.ImmutableMultimap;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.hardrush.disguise.mixin.PlayerInfoPacketAccessor;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PositionMoveRotation;

/**
 * Skin themed after each monster form, carried only by outgoing player-info packets; never
 * modifies the authenticated identity or properties. The owner sees it on their own player
 * model, and every player sees it as the owner's TAB head.
 */
public final class MonsterSkin {
    private static final Map<String, Property> SKINS = loadSkins();
    private static final Map<UUID, Boolean> RESTORE_PENDING = new ConcurrentHashMap<>();
    private static final java.util.Set<UUID> OVERRIDDEN = ConcurrentHashMap.newKeySet();
    /**
     * The skin each player's own client shows its own player in, by the kind {@link #refresh} last rebuilt it with or the
     * kind its own entry was delivered with ({@link #noteDelivered}); absent while that is the authenticated one. Not
     * {@link #OVERRIDDEN}: that also holds a player whose own client has not been given the skin yet, so that clearing
     * gives the authenticated one back regardless ({@link #showToOthers}). A real respawn or dimension change rebuilds the
     * client's player from the entry it holds, so it keeps the skin recorded here.
     */
    private static final Map<UUID, String> SELF_SHOWN = new ConcurrentHashMap<>();
    private static final ThreadLocal<Batch> BATCH = new ThreadLocal<>();

    private MonsterSkin() {}

    static boolean canRefresh(ServerPlayer player) {
        return player.isAlive() && player.getCamera() == player && !player.isUsingItem()
            && !player.isPassenger() && !player.isSleeping()
            && player.containerMenu == player.inventoryMenu;
    }

    /** Shows the owner a skin themed after the monster form, on the native player model. */
    static void apply(ServerPlayer player, String kind) {
        RESTORE_PENDING.remove(player.getUUID());
        refresh(player, kind);
        OVERRIDDEN.add(player.getUUID());
    }

    static void restore(ServerPlayer player) {
        if (!OVERRIDDEN.contains(player.getUUID())) return;
        if (canRefresh(player)) {
            refresh(player, null);
            OVERRIDDEN.remove(player.getUUID());
        }
        else RESTORE_PENDING.put(player.getUUID(), true);
    }

    static void cancelRestore(ServerPlayer player) { RESTORE_PENDING.remove(player.getUUID()); }
    static void onDisconnect(ServerPlayer player) {
        RESTORE_PENDING.remove(player.getUUID());
        OVERRIDDEN.remove(player.getUUID());
        SELF_SHOWN.remove(player.getUUID());
    }
    static void onJoin(ServerPlayer player) { RESTORE_PENDING.remove(player.getUUID()); }
    static void stop() { RESTORE_PENDING.clear(); OVERRIDDEN.clear(); SELF_SHOWN.clear(); }

    /** {@code player}'s profile as its own client shows its own player: in the skin recorded in {@link #SELF_SHOWN}. */
    static GameProfile selfView(ServerPlayer player) {
        String kind = SELF_SHOWN.get(player.getUUID());
        return kind == null ? player.getGameProfile() : withSkin(player.getGameProfile(), kind);
    }
    static void tick(MinecraftServer server) {
        for (UUID uuid : RESTORE_PENDING.keySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player != null && canRefresh(player)) {
                refresh(player, null);
                RESTORE_PENDING.remove(uuid);
                OVERRIDDEN.remove(uuid);
            }
        }
    }

    /**
     * Gives every disguised player's entry in an ADD_PLAYER packet the skin of their form.
     * {@code kindOf} maps a profile id to its monster form, or null when it is not disguised.
     * Pure: what a client has actually received is noted by {@link #noteDelivered}.
     */
    static Packet<?> rewrite(Packet<?> packet, Function<UUID, String> kindOf) {
        if (!(packet instanceof ClientboundPlayerInfoUpdatePacket info)
                || !info.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)) return packet;
        boolean changed = false;
        var entries = new java.util.ArrayList<ClientboundPlayerInfoUpdatePacket.Entry>(info.entries().size());
        for (var entry : info.entries()) {
            String kind = kindOf.apply(entry.profileId());
            if (kind == null) { entries.add(entry); continue; }
            entries.add(withSkin(entry, kind));
            changed = true;
        }
        if (!changed) return packet;
        var replacement = new ClientboundPlayerInfoUpdatePacket(info.actions().clone(), List.of());
        ((PlayerInfoPacketAccessor) replacement).hardrush$entries(List.copyOf(entries));
        return replacement;
    }

    /**
     * {@code recipient}'s client is being sent {@code packet}, rewritten by {@link #rewrite}: when it lists the recipient's
     * own entry while the recipient is disguised, that client now shows the monster skin on its own player (as on a
     * reconnect, where the client builds its own player from that entry), which {@link #restore} must undo.
     */
    static void noteDelivered(ServerPlayer recipient, Packet<?> packet, Function<UUID, String> kindOf) {
        if (packet instanceof ClientboundBundlePacket bundle) {
            for (var child : bundle.subPackets()) noteDelivered(recipient, child, kindOf);
            return;
        }
        if (!(packet instanceof ClientboundPlayerInfoUpdatePacket info)
                || !info.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)) return;
        for (var entry : info.entries()) {
            String kind = entry.profileId().equals(recipient.getUUID()) ? kindOf.apply(entry.profileId()) : null;
            if (kind != null) {
                OVERRIDDEN.add(recipient.getUUID());
                SELF_SHOWN.put(recipient.getUUID(), kind);
                return;
            }
        }
    }

    /**
     * Re-adds {@code player}'s TAB entry on every other client with the skin of {@code kind}, or
     * the authenticated one when null. Vanilla only adds an entry that is absent, so it is removed
     * first; both go in one bundle, so the list never shows the player missing. Clients cache the
     * entry on a player entity, so this must precede re-spawning {@code player} as a player.
     */
    static void showToOthers(ServerPlayer player, String kind) {
        Packet<?> info = ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(player));
        if (kind != null) {
            info = rewrite(info, id -> id.equals(player.getUUID()) ? kind : null);
            // Kept from when the rewrite itself marked its recipient's own entry and was called here with the player as
            // recipient: the player's own skin counts as overridden from now on, although only the others receive this
            // packet, so a clear before the owner's own refresh still restores the owner's skin.
            OVERRIDDEN.add(player.getUUID());
        }
        @SuppressWarnings("unchecked")
        var refresh = new ClientboundBundlePacket(List.of(
            new ClientboundPlayerInfoRemovePacket(List.of(player.getUUID())),
            (Packet<? super ClientGamePacketListener>) info));
        for (ServerPlayer other : player.level().getServer().getPlayerList().getPlayers()) {
            if (other != player) MonsterDisguise.sendRaw(other, refresh);
        }
    }

    private static ClientboundPlayerInfoUpdatePacket.Entry withSkin(ClientboundPlayerInfoUpdatePacket.Entry entry, String kind) {
        return new ClientboundPlayerInfoUpdatePacket.Entry(entry.profileId(), withSkin(entry.profile(), kind), entry.listed(),
            entry.latency(), entry.gameMode(), entry.displayName(), entry.showHat(), entry.listOrder(), entry.chatSession());
    }

    /** A copy of {@code profile} wearing the skin of {@code kind}; every other property is kept as it is. */
    static GameProfile withSkin(GameProfile profile, String kind) {
        var properties = ImmutableMultimap.<String, Property>builder();
        profile.properties().entries().stream().filter(property -> !property.getKey().equals("textures"))
            .forEach(property -> properties.put(property.getKey(), property.getValue()));
        properties.put("textures", skin(kind));
        return new GameProfile(profile.id(), profile.name(), new PropertyMap(properties.build()));
    }

    /**
     * Rebuilds the owner's own player on their client wearing the skin of {@code kind}, or the authenticated one when
     * null, without a real respawn; then tells {@link MonsterDisguise#onSelfSkinRefreshed} listeners.
     */
    private static void refresh(ServerPlayer player, String kind) {
        if (BATCH.get() != null) throw new IllegalStateException("Nested cosmetic refresh");
        Batch batch = new Batch(player, new java.util.ArrayList<>());
        BATCH.set(batch);
        try {
        var info = ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(player));
        if (kind != null) info = (ClientboundPlayerInfoUpdatePacket) rewrite(info,
            id -> id.equals(player.getUUID()) ? kind : null);
        MonsterDisguise.sendRaw(player, new ClientboundPlayerInfoRemovePacket(List.of(player.getUUID())));
        MonsterDisguise.sendRaw(player, info);
        // LocalPlayer caches PlayerInfo in 26.3. This replaces only the client's
        // player object: no server death, inventory reset or dimension change.
        MonsterDisguise.sendRaw(player, new ClientboundRespawnPacket(
            player.createCommonSpawnInfo(player.level()), ClientboundRespawnPacket.KEEP_ALL_DATA));
        player.connection.teleport(PositionMoveRotation.of(player), java.util.Set.of());
        // Includes vanilla LEVEL_CHUNKS_LOAD_START. Without it the refreshed
        // LocalPlayer has the right skin but remains on Downloading Terrain.
        player.level().getServer().getPlayerList().sendLevelInfo(player, player.level());
        MonsterDisguise.sendRaw(player, new ClientboundPlayerAbilitiesPacket(player.getAbilities()));
        MonsterDisguise.sendRaw(player, new ClientboundSetHealthPacket(player.getHealth(),
            player.getFoodData().getFoodLevel(), player.getFoodData().getSaturationLevel()));
        MonsterDisguise.sendRaw(player, new ClientboundSetExperiencePacket(
            player.experienceProgress, player.totalExperience, player.experienceLevel));
        for (var effect : player.getActiveEffects()) {
            MonsterDisguise.sendRaw(player, new ClientboundUpdateMobEffectPacket(player.getId(), effect, false));
        }
        player.level().getServer().getPlayerList().sendAllPlayerInfo(player);
        } finally { BATCH.remove(); }
        // Respawn constructs an empty LocalPlayer inventory. Deliver its full
        // inventory and selected slot in the same native client bundle, so a
        // render tick cannot send slot zero before the authoritative slot arrives.
        MonsterDisguise.sendRaw(player, new ClientboundBundlePacket(batch.packets));
        dev.hardrush.monster.MonsterMining.refreshInput(player);
        if (kind == null) SELF_SHOWN.remove(player.getUUID());
        else SELF_SHOWN.put(player.getUUID(), kind);
        MonsterDisguise.selfSkinRefreshed(player);
    }

    @SuppressWarnings("unchecked")
    public static boolean capture(ServerPlayer player, Packet<?> packet) {
        Batch batch = BATCH.get();
        if (batch == null || batch.player != player) return false;
        batch.packets.add((Packet<? super ClientGamePacketListener>) packet);
        return true;
    }

    private record Batch(ServerPlayer player, java.util.List<Packet<? super ClientGamePacketListener>> packets) {}

    /**
     * A profile wearing the pinned skin of {@code kind}, for drawing its head in text (the witch's guide). It names no real
     * account. Text heads would accept an unsigned texture; the player list needs the pinned signature.
     */
    public static net.minecraft.world.item.component.ResolvableProfile head(String kind) {
        var properties = ImmutableMultimap.<String, Property>of("textures", skin(kind));
        var id = UUID.nameUUIDFromBytes(("hardrush:head:" + kind).getBytes(StandardCharsets.UTF_8));
        return net.minecraft.world.item.component.ResolvableProfile.createResolved(new GameProfile(id, kind, new PropertyMap(properties)));
    }

    /**
     * The key of the pinned skin {@code kind} wears. A rider without one of its own wears its body's, as it is that
     * body (docs/plan/骑兵形态.md §2): a husk horseman a husk's, a drowned rider a drowned's. A form still without one
     * wears its role's base form's, as one whose skin waits for a signed upload (see monster-skins.json) does until then
     * rather than failing.
     */
    static String key(String kind) {
        if (SKINS.containsKey(kind)) return kind;
        var form = dev.hardrush.monster.MonsterForm.byId(kind);
        if (form == null) return kind;
        if (SKINS.containsKey(form.body().id())) return form.body().id();
        return SKINS.containsKey(form.baseForm().id()) ? form.baseForm().id() : kind;
    }

    private static Property skin(String kind) {
        Property skin = SKINS.get(key(kind));
        if (skin == null) throw new IllegalArgumentException("No skin for monster form " + kind);
        return skin;
    }

    private static Map<String, Property> loadSkins() {
        try (var input = MonsterSkin.class.getResourceAsStream("/hardrush/monster-skins.json")) {
            if (input == null) throw new IllegalStateException("Missing pinned monster skin texture properties");
            var skins = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("skins");
            var loaded = new java.util.HashMap<String, Property>();
            // Vanilla renders another player's skin only when Mojang signed it
            // (PlayerInfo.createSkinLookup requires a secure skin for anyone but
            // the local player), so TAB heads need the pinned signature. It signs
            // the texture payload only; the authenticated profile is unchanged.
            for (var entry : skins.entrySet()) {
                var skin = entry.getValue().getAsJsonObject();
                loaded.put(entry.getKey(), new Property("textures",
                    skin.get("value").getAsString(), skin.get("signature").getAsString()));
            }
            return Map.copyOf(loaded);
        } catch (java.io.IOException failure) { throw new IllegalStateException("Cannot read monster skin texture properties", failure); }
    }
}
