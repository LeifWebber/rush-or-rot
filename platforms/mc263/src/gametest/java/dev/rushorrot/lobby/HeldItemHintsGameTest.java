package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.monster.MonsterBow;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.notice.Notices;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/**
 * The usage line above the vanilla selected-item name, driven exactly as {@code PlayerFeedback} drives it: one update
 * and one render per tick against the viewer's own arbiter. Whether it sits right above the name on a real client is
 * a manual check.
 */
public final class HeldItemHintsGameTest {
    private static final String IGNITER = "按住右键引爆 · 中途松开取消";

    @GameTest(maxTicks = 100)
    public void usageFlashesWhenAnItemComesIntoTheHandAndClearsWhenItLeaves(GameTestHelper test) {
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        test.startSequence().thenExecute(() -> {
            MonsterRoles.select(f.player, "creeper");
            var igniter = f.player.getMainHandItem();
            test.assertValueEqual(igniter.getHoverName().getString(), "引爆器", "The igniter starts in the hand");
            test.assertFalse(igniter.has(DataComponents.CUSTOM_NAME), "Named like a native item, never an italic rename");
            test.assertValueEqual(lore(igniter, 0), IGNITER, "The description opens with the same usage");
            test.assertValueEqual(f.tick(), Optional.of(IGNITER), "Being handed the item counts like scrolling to it");
            test.assertValueEqual(f.tick(), Optional.empty(), "Sent once; the client fades it with the vanilla name");

            f.select(7);
            var shard = f.player.getMainHandItem();
            var usage = f.tick().orElseThrow();
            test.assertTrue(usage.contains("回到庭院"), "The echo shard states how to return: " + usage);
            test.assertValueEqual(Notices.format(usage).getString(), lore(shard, 0), "Held hint and description say the same thing");
            test.assertValueEqual(shard.getHoverName().getString(), "返回营地", "The usage moved out of the name");

            f.player.getInventory().setItem(4, new ItemStack(Items.STICK));
            f.select(4);
            test.assertValueEqual(f.tick(), Optional.of(""), "A plain item blanks the old usage at once");
            test.assertValueEqual(f.tick(), Optional.<String>empty(), "Nothing new to send");
            f.select(5);
            test.assertValueEqual(f.tick(), Optional.empty(), "An empty hand has nothing to clear twice");

            f.select(0);
            test.assertValueEqual(f.tick(), Optional.of(IGNITER), "Coming back to the item shows it again");
        }).thenIdle(1).thenSucceed();
    }

    @GameTest(maxTicks = 100)
    public void stateItemsChangeTheirLineWhenWhatTheyCanDoChanges(GameTestHelper test) {
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        test.startSequence().thenExecute(() -> MonsterRoles.select(f.player, "skeleton"))
                .thenIdle(2).thenExecute(() -> {
                    test.assertValueEqual(f.tick(), Optional.of("潜行时拉满弓松手，触发三连射"), "A ready bow tells how to loose the volley");
                    test.assertTrue(MonsterBow.burst(f.player), "The volley starts");
                }).thenIdle(2).thenExecute(() -> {
                    test.assertValueEqual(f.tick(), Optional.of("三连射冷却中"), "The changed state shows again while held");

                    f.select(6);
                    var compass = f.player.getMainHandItem();
                    var dark = f.tick().orElseThrow();
                    test.assertTrue(dark.contains("失去了指向"), "Without a quarry the dark compass says it is lost: " + dark);
                    compass.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
                    var lit = f.tick().orElseThrow();
                    test.assertTrue(lit.contains("循迹到目标附近") && lit.contains("边走"), "A lit compass says how to retrack: " + lit);
                    test.assertValueEqual(Notices.format(lit).getString(), lore(compass, 0), "The same usage the description gives");
                    test.assertValueEqual(f.tick(), Optional.<String>empty(), "Nothing new to send");
                }).thenIdle(1).thenSucceed();
    }

    private static String lore(ItemStack stack, int line) { return stack.get(DataComponents.LORE).lines().get(line).getString(); }

    private static final class Fixture {
        final ServerLevel level;
        final ServerPlayer player;
        final TestClient client;
        final Vec3 center;
        /** The viewer's own arbiter, apart from the one the runtime keeps for real connections. */
        final LobbyHints hints = new LobbyHints();
        long now;

        Fixture(GameTestHelper test) {
            level = test.getLevel();
            // A 5 × 5 floor for one player. The skeleton volley's arrows, loosed level at full power from the eye, sink
            // below the floor's height within about 21 blocks; 24 blocks of clearance keep any other arena's players
            // out of their path.
            var arena = TestArenas.claim(test, TestArenas.Arena.Spec.square(2).clearance(24));
            center = arena.center();
            var profile = new GameProfile(UUID.randomUUID(), "HRHeld" + arena.id());
            client = new TestClient(level.getServer(), profile);
            player = client.place(level);
            player.teleportTo(center.x, center.y, center.z);
            player.setGameMode(GameType.SURVIVAL); client.acknowledge();
        }

        /** The hotbar packet a vanilla client sends when the selection changes. */
        void select(int slot) { player.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(slot)); }

        /** One feedback tick, never a refresh tick, so only new lines go out. */
        Optional<String> tick() {
            now += 50;
            HeldItemHints.update(player, hints, now);
            return hints.render(now, false);
        }

        void close() {
            MonsterRoles.clear(player);
            client.close();
        }
    }

}
