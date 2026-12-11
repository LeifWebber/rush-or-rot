package dev.rushorrot.gametest;

import com.mojang.datafixers.util.Pair;
import com.mojang.authlib.GameProfile;
import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.disguise.MonsterSkin;
import dev.rushorrot.disguise.mixin.SharedFlagsAccessor;
import dev.rushorrot.view.ObserverView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The observer view ({@link ObserverView}) is shared by live sending and server-side replays, which apply it a second
 * time to packets that were sent already: it must be idempotent and record nothing about what it returned.
 */
public final class MonsterObserverViewGameTest {
    @GameTest(maxTicks = 200)
    public void aSecondObserverViewChangesNoDisguisedPacket(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var owner = TestClient.mockPlayer(test);
        var observer = TestClient.mockPlayer(test);
        try {
            owner.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
            owner.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            for (var kind : List.of("zombie", "skeleton", "creeper")) {
                MonsterDisguise.apply(owner, kind);
                MonsterDisguise.tick(server);
                var spawn = spawn(owner);
                var shown = ObserverView.rewrite(observer, spawn);
                test.assertTrue(shown instanceof ClientboundAddEntityPacket add && add.getType() != EntityTypes.PLAYER,
                        "The observer is shown the " + kind);
                for (var packet : packets(owner, observer)) {
                    for (var viewer : List.of(observer, owner)) {
                        var before = PacketBytes.of(server, packet);
                        var once = ObserverView.rewrite(viewer, packet);
                        var twice = ObserverView.rewrite(viewer, once);
                        test.assertValueEqual(PacketBytes.of(server, twice), PacketBytes.of(server, once),
                                "A second observer view keeps " + name(packet) + " of a " + kind + " for " + viewer.getScoreboardName());
                        test.assertValueEqual(PacketBytes.of(server, packet), before, "The shared " + name(packet) + " is never mutated");
                    }
                }
            }
        } finally {
            MonsterDisguise.clear(owner);
        }
        test.succeed();
    }

    /**
     * Rewriting a player-info packet that lists the owner's own entry for the owner, as a replay does, leaves the owner's
     * own skin alone; only sending it to the owner's client counts, and a clear then gives the authenticated skin back.
     */
    @GameTest(maxTicks = 200)
    public void onlySendingTheOwnersOwnEntryCountsAsDelivered(GameTestHelper test) {
        var owner = TestClient.mockPlayer(test);
        try (var owned = new TestClient(owner.level().getServer(), owner.getGameProfile())) {
            owned.attach(owner);
            // A rejoin of a disguised owner: its client holds the authenticated skin until the safe-point refresh.
            MonsterDisguise.apply(owner, "zombie");
            MonsterDisguise.onDisconnect(owner);
            MonsterDisguise.onJoin(owner);
            var ownEntry = ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(owner));
            var viewed = (ClientboundPlayerInfoUpdatePacket) ObserverView.rewrite(owner, ObserverView.rewrite(owner, ownEntry));
            test.assertFalse(Objects.equals(viewed.entries().getFirst().profile(), ownEntry.entries().getFirst().profile()),
                    "The owner's own entry is shown with the monster skin");
            owned.clearPackets();
            MonsterDisguise.clear(owner);
            test.assertTrue(owned.packets().stream().noneMatch(p -> p instanceof ClientboundRespawnPacket),
                    "A rewrite alone never makes clearing refresh the owner's own skin");

            MonsterDisguise.apply(owner, "zombie");
            MonsterDisguise.onDisconnect(owner);
            MonsterDisguise.onJoin(owner);
            owner.connection.send(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(owner)));
            owned.clearPackets();
            MonsterDisguise.clear(owner);
            test.assertValueEqual(owned.packets().stream().filter(p -> p instanceof ClientboundRespawnPacket respawn
                    && respawn.dataToKeep() == ClientboundRespawnPacket.KEEP_ALL_DATA).count(), 1L,
                    "The owner's client, sent its own entry with the monster skin, gets the authenticated skin back on clear");
        } finally {
            MonsterDisguise.clear(owner);
        }
        test.succeed();
    }

    /**
     * A rewrite for one observer (a replay's snapshot, a new tracker's pairing) brings the disguise's cached metadata up
     * to date; the end-of-tick broadcast must still tell every other tracker what changed.
     */
    @GameTest(maxTicks = 400)
    public void aRewriteForOneObserverKeepsTheUpdateFromTheOthers(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var owner = TestClient.mockPlayer(test);
        var other = TestClient.mockPlayer(test);
        var client = TestClient.named(server, "Watcher");
        var watcher = client.place(test);
        TestTeardown.atEnd(test, () -> MonsterDisguise.clear(owner));
        MonsterDisguise.apply(owner, "zombie");
        MonsterDisguise.tick(server);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(client.sawEntity(owner) && PlayerLookup.tracking(owner).contains(watcher),
                        "The watcher tracks the disguised owner"))
                .thenExecute(() -> {
                    // Within one step: vanilla's tracker gets no chance to send the sneak itself.
                    owner.setShiftKeyDown(true);
                    ObserverView.rewrite(other, new ClientboundSetEntityDataPacket(owner.getId(), owner.getEntityData().getNonDefaultValues()));
                    client.clearPackets();
                    MonsterDisguise.tick(server);
                    var flags = SharedFlagsAccessor.ror$sharedFlags().id();
                    test.assertTrue(client.packets(ClientboundSetEntityDataPacket.class).stream().anyMatch(data -> data.id() == owner.getId()
                            && data.packedItems().stream().anyMatch(value -> value.id() == flags && ((Byte) value.value() & 2) != 0)),
                            "The watcher is sent the disguised owner sneaking although another observer's rewrite came first");
                })
                // Settled: sneaking also changes the pose, which the player's own tick follows up on.
                .thenIdle(5)
                .thenExecute(() -> {
                    client.clearPackets();
                    // A change vanilla's tracker sends every tracker before the disguise's end-of-tick broadcast, as it
                    // does for what changes while the level ticks (damage, fire): each tracker is shown the disguised
                    // owner's metadata already, so the disguise never sends it again.
                    owner.setGlowingTag(true);
                    test.getLevel().getChunkSource().sendToTrackingPlayers(owner,
                            new ClientboundSetEntityDataPacket(owner.getId(), owner.getEntityData().packDirty()));
                    MonsterDisguise.tick(server);
                    owner.setGlowingTag(false);
                    test.assertValueEqual(client.packets(ClientboundSetEntityDataPacket.class).stream()
                            .filter(data -> data.id() == owner.getId()).count(), 1L,
                            "The watcher is sent vanilla's update of the disguised owner once, never repeated by the disguise");
                })
                .thenSucceed();
    }

    /**
     * The owner's own view (what a replay creates the filmed player in) is the skin its client was last given, not the
     * one it is due: a refresh waiting for a safe point leaves the earlier skin on, for a new form and for a clear alike.
     */
    @GameTest(maxTicks = 200)
    public void theOwnersOwnViewIsTheSkinItsClientWears(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var owner = TestClient.mockPlayer(test);
        var authenticated = textures(owner.getGameProfile());
        var chest = new SimpleMenuProvider((id, inventory, player) -> ChestMenu.threeRows(id, inventory), Component.literal("Chest"));
        try {
            MonsterDisguise.apply(owner, "creeper");
            MonsterDisguise.tick(server);
            assertOwnView(test, owner, skin("creeper"), "once the creeper skin is refreshed onto the owner's client");

            owner.openMenu(chest);
            MonsterDisguise.setCreeperState(owner, -1, true);
            MonsterDisguise.tick(server);
            test.assertTrue(MonsterDisguise.skinRefreshPending(owner), "An open container holds the charged skin's refresh back");
            assertOwnView(test, owner, skin("creeper"), "while the charged skin waits for a safe point");
            owner.closeContainer();
            MonsterDisguise.tick(server);
            test.assertFalse(MonsterDisguise.skinRefreshPending(owner), "The charged skin is refreshed once the container is closed");
            assertOwnView(test, owner, skin("creeper_charged"), "once the charged skin is refreshed");

            owner.openMenu(chest);
            MonsterDisguise.clear(owner);
            assertOwnView(test, owner, skin("creeper_charged"), "while giving the authenticated skin back waits for a safe point");
            owner.closeContainer();
            MonsterDisguise.tick(server);
            assertOwnView(test, owner, authenticated, "once the authenticated skin is given back");
        } finally {
            owner.closeContainer();
            MonsterDisguise.clear(owner);
        }
        test.succeed();
    }

    private static void assertOwnView(GameTestHelper test, ServerPlayer owner, String expected, String when) {
        var shown = textures(MonsterDisguise.selfViewProfile(owner));
        test.assertTrue(Objects.equals(shown, expected), "The owner's own view " + when + ": expected " + expected + ", got " + shown);
    }

    /** The texture value {@code profile} carries, or null when it has none. */
    private static String textures(GameProfile profile) {
        var textures = profile.properties().get("textures");
        return textures.isEmpty() ? null : textures.iterator().next().value();
    }

    private static String skin(String kind) { return textures(MonsterSkin.head(kind).partialProfile()); }

    /** Every kind of packet the disguise rewrites, alone and in one bundle, plus the TAB list's player info. */
    private static List<Packet<?>> packets(ServerPlayer owner, ServerPlayer observer) {
        var data = owner.getEntityData().getNonDefaultValues();
        var tracking = new ArrayList<Packet<? super ClientGamePacketListener>>();
        tracking.add(spawn(owner));
        tracking.add(new ClientboundSetEntityDataPacket(owner.getId(), data == null ? List.of() : data));
        tracking.add(new ClientboundUpdateAttributesPacket(owner.getId(), owner.getAttributes().getSyncableAttributes()));
        var equipment = new ArrayList<Pair<EquipmentSlot, ItemStack>>();
        for (var slot : EquipmentSlot.values()) equipment.add(Pair.of(slot, owner.getItemBySlot(slot)));
        tracking.add(new ClientboundSetEquipmentPacket(owner.getId(), equipment));
        tracking.add(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(owner, observer)));
        var all = new ArrayList<Packet<?>>(tracking);
        all.add(new ClientboundBundlePacket(tracking));
        return all;
    }

    private static ClientboundAddEntityPacket spawn(ServerPlayer player) {
        return new ClientboundAddEntityPacket(player.getId(), player.getUUID(), player.getX(), player.getY(), player.getZ(),
                player.getXRot(), player.getYRot(), EntityTypes.PLAYER, 0, player.getDeltaMovement(), player.getYHeadRot());
    }

    private static String name(Packet<?> packet) { return packet.getClass().getSimpleName(); }
}
