package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.PlaqueLayout;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.world.PlaqueRoom;
import dev.rushorrot.world.mixin.DisplayAccessor;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.world.entity.Display;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;

/** A booth plaque against the blocks over its figure's head ({@link PlaqueLayout#place}), on real blocks. */
public final class BoothPlaqueGameTest {
    /**
     * With the third block up free a plaque stands over the head with its whole reserve. Under a slab there it gives the
     * reserve up; once its own lines no longer fit it is spawned anew in front of the feet, upright, and it comes back
     * when they fit again. Walking up never moves it. A barrier is no ceiling.
     */
    @GameTest
    public void aPlaqueGivesWayToBlocksOverItsFigure(GameTestHelper test) {
        var level = test.getLevel();
        var floor = test.absolutePos(new BlockPos(2, 0, 2));
        var third = floor.above(3);
        level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
        var stand = new Point(floor.getX() + .5, floor.getY() + 1, floor.getZ() + .5, 90);
        var head = new Vec3(stand.x(), stand.y() + PlaqueLayout.OVER_HEAD, stand.z());
        // A yaw of 90 faces west.
        var feet = new Vec3(stand.x() - PlaqueLayout.IN_FRONT, stand.y() + PlaqueLayout.AT_FEET, stand.z());
        var far = head.add(30, 0, 0);
        var name = BoothPlaque.Text.of(Component.literal("名字"));
        var full = BoothPlaque.Text.of(Component.literal("名字"), Component.literal("说明"), Component.literal("当前在线"));
        var sent = new ArrayList<Packet<? super ClientGamePacketListener>>();

        test.assertValueEqual(PlaqueRoom.over(level, stand), Double.POSITIVE_INFINITY, "Nothing overhead");
        var open = BoothPlaque.over(level, stand, PlaqueLayout.WIDEST, full, 2, far);
        test.assertTrue(!open.atFeet() && close(open.entity().position(), head), "Open sky: over the head");
        test.assertTrue(Math.abs(lift(open) - 2 * PlaqueLayout.LINE) < 1e-6, "…with both reserved lines kept free");

        level.setBlockAndUpdate(third, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
        test.assertValueEqual(PlaqueRoom.over(level, stand), 2.5, "A top slab in the third block");
        var low = BoothPlaque.over(level, stand, PlaqueLayout.WIDEST, name, 2, far);
        test.assertTrue(!low.atFeet() && close(low.entity().position(), head), "The name alone fits under the slab");
        test.assertValueEqual(lift(low), 0f, "…right over the head, the reserve given up");
        low.spawn(sent::add);
        sent.clear();

        low.say(full, 2, sent::add);
        test.assertTrue(low.atFeet() && close(low.entity().position(), feet), "Three lines do not: in front of the feet, the way the stand faces");
        test.assertValueEqual(sent.stream().<Class<?>>map(Object::getClass).toList(),
                List.<Class<?>>of(ClientboundRemoveEntitiesPacket.class, ClientboundAddEntityPacket.class, ClientboundSetEntityDataPacket.class),
                "A plaque that changes places is removed and spawned anew");
        var spawned = (ClientboundAddEntityPacket) sent.get(1);
        test.assertTrue(spawned.getId() == low.id() && close(new Vec3(spawned.getX(), spawned.getY(), spawned.getZ()), feet), "…under its ID, at the feet");
        test.assertTrue(bytes(sent).contains((byte) Display.BillboardConstraints.VERTICAL.ordinal()), "…upright");
        test.assertTrue(Math.abs(lift(low) - 2 * PlaqueLayout.LINE) < 1e-6, "From afar the name floats where it will stay");
        sent.clear();

        low.approach(head.add(3, 0, 0), sent::add);
        test.assertTrue(low.near() && low.atFeet(), "Walking up shows the details and moves nothing");
        test.assertValueEqual(sent.stream().<Class<?>>map(Object::getClass).toList(), List.<Class<?>>of(ClientboundSetEntityDataPacket.class), "…in one data packet");
        test.assertValueEqual(lift(low), 0f, "The details fill the room under the name");
        sent.clear();

        low.say(name, 2, sent::add);
        test.assertTrue(!low.atFeet() && close(low.entity().position(), head), "The name alone goes back over the head");
        test.assertTrue(sent.getFirst() instanceof ClientboundRemoveEntitiesPacket
                && bytes(sent).contains((byte) Display.BillboardConstraints.CENTER.ordinal()), "…spawned anew, facing its viewer again");

        level.setBlockAndUpdate(third, Blocks.STONE.defaultBlockState());
        test.assertValueEqual(PlaqueRoom.over(level, stand), 2.0, "A block right over the head");
        test.assertTrue(BoothPlaque.over(level, stand, PlaqueLayout.WIDEST, name, 2, far).atFeet(), "Not even a name fits");
        level.setBlockAndUpdate(third, Blocks.BARRIER.defaultBlockState());
        test.assertValueEqual(PlaqueRoom.over(level, stand), Double.POSITIVE_INFINITY, "A barrier draws nothing: no ceiling");
        level.setBlockAndUpdate(third, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(floor.above(4), Blocks.STONE.defaultBlockState());
        test.assertValueEqual(PlaqueRoom.over(level, stand), 3.0, "A ceiling three blocks up");
        test.assertTrue(!BoothPlaque.over(level, stand, PlaqueLayout.WIDEST, full, 2, far).atFeet(), "…leaves a person stand's plaque all its room");
        level.setBlockAndUpdate(floor.above(4), Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(floor, Blocks.AIR.defaultBlockState());
        test.succeed();
    }

    private static boolean close(Vec3 a, Vec3 b) { return a.distanceTo(b) < 1e-6; }

    private static float lift(BoothPlaque plaque) {
        return DisplayAccessor.ror$createTransformation(plaque.entity().getEntityData()).translation().y();
    }

    /** The byte values among the entity data sent: of what a plaque sets, only how it faces its viewer (the ordinal is the ID). */
    private static List<Byte> bytes(List<Packet<? super ClientGamePacketListener>> sent) {
        return sent.stream().filter(p -> p instanceof ClientboundSetEntityDataPacket).flatMap(p -> ((ClientboundSetEntityDataPacket) p).packedItems().stream())
                .filter(d -> d.value() instanceof Byte).map(d -> (Byte) d.value()).toList();
    }
}
