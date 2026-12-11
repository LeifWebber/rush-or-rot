package dev.rushorrot.gametest;

import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.hunt.SafeDeployment;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Controlled native server terrain and a fake 20 TPS clock. No graphical client or terrain creation by the search. */
public final class SafeDeploymentGameTest {
    private static final long TICK = 50_000_000L;
    /** Half-widths of the terrain round the quarry's feet: the open floor; the sea's stone shore. */
    private static final int FLAT = 34, SEA = 40;
    /**
     * How far from its quarry a search's outcome depends on the blocks. Every landing it may take lies within 36 blocks
     * of the quarry (walk and near columns within {@link SafeDeployment#FALLBACK_RADIUS}, sea columns within
     * {@link SafeDeployment#AHEAD_RADIUS} plus 4, breaches within {@link SafeDeployment#BREACH_FAR}), and judging one
     * reads the body's cells round it: one block more. Its walks may wander farther, up to
     * {@link SafeDeployment#FALLBACK_PATH} from where they start, but only over ground joined to the fixture's own; an
     * arena's clearance is open air no walk crosses, so another arena's terrain only counts once it lies within this reach.
     */
    static final int SEARCH_REACH = 37;
    /**
     * Fixtures whose blocks are only checked spot by spot ({@code canDeployAt}, {@code canBreachAt}) read nothing beyond
     * their own terrain: a few blocks of clearance are margin enough.
     */
    static final int SPOT_CLEARANCE = 4;

    /**
     * A loaded-only arena for terrain {@code half} blocks round the quarry, its feet at the origin's column: no other
     * arena's box within {@code reach} of the quarry. Arenas lie along x, so only the x half-width counts; the clearance
     * is the reach beyond the box, never under {@link #SPOT_CLEARANCE}. Loaded only: the searches and checks read blocks,
     * and some tests rely on the chunks not ticking, as the old arenas did not.
     */
    static TestArenas.Arena.Spec arena(int half, int reach) {
        return TestArenas.Arena.Spec.box(-half, half, -half, half).clearance(Math.max(SPOT_CLEARANCE, reach - half)).loadedOnly();
    }

    @GameTest(maxTicks=200)
    public void openGroundLandsWithinAShortWalkFacingTheQuarry(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 220, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            var clock = new AtomicLong();
            var search = fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target), List.of(fixture.target), clock);
            var result = complete(search, clock);
            test.assertValueEqual(result.status(), SafeDeployment.Status.FOUND, "Open loaded ground finds a landing");
            test.assertFalse(result.fallback(), "A reachable landing is never a fallback");
            double distance = result.position().distanceTo(fixture.target);
            test.assertTrue(distance >= SafeDeployment.MIN_HUMAN_DISTANCE && distance <= SafeDeployment.MAX_PATH,
                    "Open ground lands 8-24 blocks away: " + distance);
            test.assertTrue(clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS, "A reachable landing needs no five-second wait");
            float yaw = search.yaw(fixture.target);
            double radians = Math.toRadians(yaw);
            var look = new Vec3(-Math.sin(radians), 0, Math.cos(radians));
            test.assertTrue(look.dot(fixture.target.subtract(result.position()).multiply(1, 0, 1).normalize()) > .99, "The landing faces the quarry");
            test.assertTrue(search.revalidate(), "Unchanged loaded terrain passes departure revalidation");
            var point = result.position();
            test.assertTrue(!search.revalidate(point.add(SafeDeployment.MAX_PATH + 4.01, 0, 0), List.of()), "A quarry that ran off revokes departure");
            test.assertTrue(search.revalidate(fixture.target, List.of(point.add(8, 0, 0))), "Another human 8 blocks away is permitted");
            test.assertTrue(!search.revalidate(fixture.target, List.of(point.add(7.99, 0, 0))), "Another human closer than 8 blocks revokes departure");
            fixture.level.setBlock(BlockPos.containing(point), Blocks.LAVA.defaultBlockState(), 3);
            test.assertTrue(!search.revalidate(), "A newly flooded point is rejected immediately before teleport");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void aStillQuarryIsApproachedAlongItsOwnFootprints(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 232, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            var trail = new java.util.ArrayList<Vec3>();
            for (int x = -2; x >= -22; x -= 2) trail.add(fixture.target.add(x, 0, 0));
            // Facing +X: the footprints lie straight behind it.
            var quarry = new SafeDeployment.Quarry(fixture.target, fixture.target.add(0, 1.62, 0), -90, Vec3.ZERO, trail);
            var clock = new AtomicLong();
            var result = complete(fixture.search(MonsterRole.ZOMBIE, quarry, List.of(fixture.target), clock), clock);
            test.assertValueEqual(result.status(), SafeDeployment.Status.FOUND, "Footprints yield a landing");
            test.assertTrue(trail.contains(result.position()), "A still quarry is approached from its own footprints: " + result.position());
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void aRunnerIsInterceptedAheadOfItsHeading(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 234, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            var quarry = new SafeDeployment.Quarry(fixture.target, fixture.target.add(0, 1.62, 0), -90, new Vec3(5.6, 0, 0), List.of());
            var clock = new AtomicLong();
            var result = complete(fixture.search(MonsterRole.ZOMBIE, quarry, List.of(fixture.target), clock), clock);
            test.assertValueEqual(result.status(), SafeDeployment.Status.FOUND, "A runner can be intercepted");
            var away = result.position().subtract(fixture.target).multiply(1, 0, 1).normalize();
            test.assertTrue(away.dot(new Vec3(1, 0, 0)) >= Math.cos(Math.PI / 4) - 1e-6, "The landing lies within 45 degrees ahead: " + away);
        }
        test.succeed();
    }

    /**
     * Riding east at ten blocks a second, the quarry is met two to three and a half seconds down its road (20 to 32
     * blocks), by every role; a runner at the same speed keeps the old walk-length ambush; a rider standing still is
     * landed on by the land rules.
     */
    @GameTest(maxTicks=400)
    public void aRiderIsMetAheadOfItsGallopAndARunnerAsBefore(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 246, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            var gallop = new Vec3(10, 0, 0);
            double near = 10 * 2.0, far = SafeDeployment.AHEAD_RADIUS;
            for (var kind : MonsterRole.values()) {
                var clock = new AtomicLong();
                var search = fixture.search(kind, SafeDeployment.Quarry.riding(fixture.target, gallop), List.of(fixture.target), clock);
                var result = complete(search, clock);
                test.assertValueEqual(result.status(), SafeDeployment.Status.FOUND, kind + " meets a rider");
                test.assertValueEqual(result.landing(), SafeDeployment.Landing.WALK, kind + " lands on a walk: " + result);
                var away = result.position().subtract(fixture.target).multiply(1, 0, 1);
                // A column's floor is its block's centre: up to half a block's diagonal off the exact bearing and distance.
                test.assertTrue(away.length() >= near - .75 && away.length() <= far + 1e-6,
                        kind + " lands two to three and a half seconds of the gallop ahead, 20-32 blocks: " + away.length());
                test.assertTrue(away.normalize().dot(new Vec3(1, 0, 0)) >= Math.cos(Math.PI / 4) - .03,
                        kind + " lands within 45 degrees of the road ahead: " + away);
                test.assertTrue(search.revalidate(), kind + "'s landing ahead passes departure revalidation, farther off than a walk's");
            }

            var runner = new SafeDeployment.Quarry(fixture.target, fixture.target.add(0, 1.62, 0), -90, gallop, List.of());
            var runClock = new AtomicLong();
            var run = complete(fixture.search(MonsterRole.ZOMBIE, runner, List.of(fixture.target), runClock), runClock);
            test.assertValueEqual(run.status(), SafeDeployment.Status.FOUND, "A runner as fast is still intercepted");
            double ran = run.position().subtract(fixture.target).multiply(1, 0, 1).length();
            test.assertTrue(ran <= 21 + .75, "A runner keeps the walk's own ambush distances (12-21 ahead), however fast: " + ran);

            var still = SafeDeployment.Quarry.riding(fixture.target, Vec3.ZERO);
            var stillClock = new AtomicLong();
            var stand = complete(fixture.search(MonsterRole.ZOMBIE, still, List.of(fixture.target), stillClock), stillClock);
            test.assertValueEqual(stand.status(), SafeDeployment.Status.FOUND, "A rider standing still is landed on");
            double distance = stand.position().distanceTo(fixture.target);
            test.assertTrue(!stand.fallback() && distance >= SafeDeployment.MIN_HUMAN_DISTANCE && distance <= SafeDeployment.MAX_PATH,
                    "by the land rules, 8-24 blocks away: " + distance);
        }
        test.succeed();
    }

    /**
     * A hunter that would land as a horseman needs room for the horse and its rider sitting up: a one-block-wide alley
     * or a two-block-high roof takes a player but no horse. A creeper, and a zombie in the nether, land on foot.
     */
    @GameTest(maxTicks=200)
    public void aHorsemanLandsOnlyWhereItsHorseFits(GameTestHelper test) {
        var fixture = Fixture.firstLanding(test, 248);
        var landing = fixture.samples().getFirst();
        var point = Vec3.atBottomCenterOf(landing);
        fixture.firstLanding((x, z) -> 0, 12);
        var horse = dev.rushorrot.monster.MonsterForm.ZOMBIE_HORSEMAN;
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point, horse), "Open ground takes a horse and its rider");
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point, dev.rushorrot.monster.MonsterForm.SKELETON_HORSEMAN),
                "and a skeleton horse");
        for (int z = -2; z <= 2; z++) for (int y = 0; y < 3; y++) {
            fixture.level.setBlock(landing.offset(1, y, z), Blocks.STONE.defaultBlockState(), 2);
            fixture.level.setBlock(landing.offset(-1, y, z), Blocks.STONE.defaultBlockState(), 2);
        }
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point), "A one-block alley takes a player");
        test.assertFalse(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point, horse), "but no horse");
        fixture.firstLanding((x, z) -> 0, 2);
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point), "A two-block roof takes a player");
        test.assertFalse(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point, horse),
                "but not a rider on a horse, its head some 2.5 blocks up");
        fixture.firstLanding((x, z) -> 0, 3);
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point, horse), "A three-block roof takes the rider too");

        // Who lands on a horse is the landing's own rule (MonsterHabitat via MonsterRoles.landingHorseman).
        var riding = new dev.rushorrot.monster.MonsterHabitat.Site(false, false, false, true, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING, java.util.Set.of());
        var nether = new dev.rushorrot.monster.MonsterHabitat.Site(false, true, false, true, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING, java.util.Set.of());
        var onFoot = new dev.rushorrot.monster.MonsterHabitat.Site(false, false, false, true, dev.rushorrot.monster.MonsterHabitat.Travel.AFOOT, java.util.Set.of());
        test.assertValueEqual(dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE, riding, false), horse,
                "A zombie set out after a rider lands on a zombie horse");
        test.assertValueEqual(dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.SKELETON, riding, false),
                dev.rushorrot.monster.MonsterForm.SKELETON_HORSEMAN, "A skeleton on a skeleton horse");
        test.assertTrue(dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.CREEPER, riding, false) == null,
                "A creeper lands on foot");
        test.assertTrue(dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE, nether, false) == null,
                "In the nether a zombie lands on foot");
        test.assertTrue(dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE, onFoot, false) == null,
                "After a quarry on foot nobody rides");
        test.assertTrue(dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE, riding, true) == null,
                "A retrack keeps the body it has: a hunter with none is no horseman");
        test.succeed();
    }

    /**
     * Searched for real: a rider standing in a walled one-block alley, the only ground about. A zombie that would land
     * as a horseman finds no room for its horse and lands on foot, as it would after a quarry on foot; with a wide yard
     * off the alley it lands there, on its horse.
     */
    @GameTest(maxTicks=400)
    public void aHorsemanWithNoRoomForItsHorseLandsOnFootAndOnItsHorseWhereThereIs(GameTestHelper test) {
        var rider = (java.util.function.Function<Fixture, SafeDeployment.Quarry>) f -> SafeDeployment.Quarry.riding(f.target, Vec3.ZERO);
        var narrow = new Fixture(test, test.getLevel(), 250, FLAT, SEARCH_REACH);
        try (var ignored = narrow.empty()) {
            narrow.alley();
            var clock = new AtomicLong();
            var search = narrow.search(MonsterRole.ZOMBIE, rider.apply(narrow), List.of(narrow.target), clock);
            var zombie = complete(search, clock);
            test.assertValueEqual(zombie.status(), SafeDeployment.Status.FOUND, "With no room for a horse the zombie still lands: " + zombie);
            test.assertFalse(zombie.mounted(), "on foot, so it lands as no horseman");
            test.assertTrue(clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS, "in the same sweep, without waiting for a fallback");
            test.assertFalse(SafeDeployment.canDeployAt(narrow.level, narrow.hunter, zombie.position(),
                    dev.rushorrot.monster.MonsterForm.ZOMBIE_HORSEMAN), "The alley really holds no horse");
            test.assertTrue(search.revalidate(), "A landing on foot is judged again on foot");
            var creeperClock = new AtomicLong();
            var creeper = complete(narrow.search(MonsterRole.CREEPER, rider.apply(narrow), List.of(narrow.target), creeperClock), creeperClock);
            test.assertTrue(creeper.status() == SafeDeployment.Status.FOUND && !creeper.mounted(), "A creeper lands in the alley on foot");
        }
        var yard = new Fixture(test, test.getLevel(), 254, FLAT, SEARCH_REACH);
        try (var ignored = yard.empty()) {
            yard.alley();
            // A wide yard opens off the alley's east half, where the first ring column of the search lies.
            for (int x = 4; x <= 14; x++) for (int z = -8; z <= 8; z++) {
                yard.level.setBlock(yard.feet.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 2);
                for (int y = 0; y < 3; y++) yard.level.setBlock(yard.feet.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
            }
            var clock = new AtomicLong();
            var search = yard.search(MonsterRole.ZOMBIE, rider.apply(yard), List.of(yard.target), clock);
            var zombie = complete(search, clock);
            test.assertValueEqual(zombie.status(), SafeDeployment.Status.FOUND, "A yard off the alley takes the horseman");
            test.assertTrue(zombie.mounted(), "on its horse: " + zombie);
            test.assertTrue(zombie.position().x >= yard.target.x + 3.5, "in the yard, never on foot in the alley: " + zombie.position());
            test.assertTrue(SafeDeployment.canDeployAt(yard.level, yard.hunter, zombie.position(),
                    dev.rushorrot.monster.MonsterForm.ZOMBIE_HORSEMAN), "where the horse fits");
            test.assertTrue(search.revalidate(), "A landing on a horse is judged again with the horse");
            yard.level.setBlock(BlockPos.containing(zombie.position()).above(2), Blocks.STONE.defaultBlockState(), 2);
            test.assertFalse(search.revalidate(), "A roof too low for the rider on its horse revokes it, low enough as it is for a player");
            test.assertTrue(SafeDeployment.canDeployAt(yard.level, yard.hunter, zombie.position()), "(a player would still fit)");
        }
        test.succeed();
    }

    /**
     * In the open desert a zombie after a rider lands as a husk horseman, so its landing needs room for a camel husk
     * with a parched in its back seat, not for a zombie horse. A one-block alley between iron bars, open to the sky,
     * holds a zombie horse (1.4 wide) but no camel husk with its pillion rider (reaching 1 block out on every side):
     * painted plains, the zombie lands there on its zombie horse; in the desert, it lands on foot (as a husk), never on a
     * zombie horse where the site makes it a husk horseman.
     */
    @GameTest(maxTicks=400)
    public void aHuskHorsemanLandsOnFootWhereOnlyAZombieHorseWouldFit(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 256, FLAT, SEARCH_REACH);
        var level = fixture.level;
        var from = fixture.feet.offset(-36, -4, -4); var to = fixture.feet.offset(36, 8, 4);
        var original = level.getBiome(fixture.feet);
        TestTeardown.atEnd(test, () -> net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, original));
        try (var ignored = fixture.empty()) {
            for (int x = -34; x <= 34; x++) {
                level.setBlock(fixture.feet.offset(x, -1, 0), Blocks.STONE.defaultBlockState(), 2);
                for (int y = -1; y < 6; y++) for (int z : new int[] {-1, 1})
                    level.setBlock(fixture.feet.offset(x, y, z), (y < 0 ? Blocks.STONE : Blocks.IRON_BARS).defaultBlockState(), 2);
            }
            // The GameTest world is all desert (WorldPresets.FLAT_ALL_DIMENSIONS): plains first, for the control.
            net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, level.registryAccess()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
            var rider = SafeDeployment.Quarry.riding(fixture.target, Vec3.ZERO);
            var clock = new AtomicLong();
            var plains = complete(fixture.search(MonsterRole.ZOMBIE, rider, List.of(fixture.target), clock), clock);
            test.assertTrue(plains.status() == SafeDeployment.Status.FOUND && plains.mounted(),
                    "Off the desert the alley takes a zombie horseman on its zombie horse: " + plains);
            test.assertTrue(SafeDeployment.canDeployAt(level, fixture.hunter, plains.position(), dev.rushorrot.monster.MonsterForm.ZOMBIE_HORSEMAN), "where it fits");

            net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, level.registryAccess()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT));
            var site = dev.rushorrot.monster.MonsterHabitat.at(level, BlockPos.containing(plains.position()), false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING);
            test.assertValueEqual(dev.rushorrot.monster.MonsterHabitat.sortie(dev.rushorrot.monster.MonsterForm.ZOMBIE, site),
                    dev.rushorrot.monster.MonsterForm.HUSK_HORSEMAN, "Painted, the alley is open desert, where a husk horseman lands");
            test.assertFalse(SafeDeployment.canDeployAt(level, fixture.hunter, plains.position(), dev.rushorrot.monster.MonsterForm.HUSK_HORSEMAN),
                    "but its camel husk and parched have no room");
            clock.set(0);
            var desert = complete(fixture.search(MonsterRole.ZOMBIE, rider, List.of(fixture.target), clock), clock);
            test.assertValueEqual(desert.status(), SafeDeployment.Status.FOUND, "The zombie still lands: " + desert);
            test.assertFalse(desert.mounted(), "on foot, never on a zombie horse the site would not give it");
            test.assertTrue(clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS, "in the same sweep, without waiting for a fallback");
        }
        test.succeed();
    }

    /**
     * One search, two horsemen: the open desert alley of {@link #aHuskHorsemanLandsOnFootWhereOnlyAZombieHorseWouldFit}
     * makes a husk horseman whose camel husk and parched it cannot hold, while a yard roofed over three blocks up off its
     * east half is no open sky, so a zombie lands there as a zombie horseman, whose zombie horse it holds. Each spot is
     * judged for the horseman its own site makes: the zombie rides into the yard on its zombie horse, never on foot in
     * the alley.
     */
    @GameTest(maxTicks=400)
    public void aZombieAfterARiderInTheDesertRidesIntoTheShadeWhereOnlyAZombieHorseFits(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 258, FLAT, SEARCH_REACH);
        var level = fixture.level;
        var from = fixture.feet.offset(-36, -4, -10); var to = fixture.feet.offset(36, 8, 10);
        var original = level.getBiome(fixture.feet);
        TestTeardown.atEnd(test, () -> net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, original));
        var zombieHorseman = dev.rushorrot.monster.MonsterForm.ZOMBIE_HORSEMAN;
        var huskHorseman = dev.rushorrot.monster.MonsterForm.HUSK_HORSEMAN;
        var alley = Vec3.atBottomCenterOf(fixture.feet.offset(-10, 0, 0));
        var shade = Vec3.atBottomCenterOf(fixture.feet.offset(9, 0, -5));
        test.startSequence().thenExecute(() -> {
            for (int x = -34; x <= 34; x++) {
                level.setBlock(fixture.feet.offset(x, -1, 0), Blocks.STONE.defaultBlockState(), 2);
                for (int y = -1; y < 6; y++) for (int z : new int[] {-1, 1})
                    level.setBlock(fixture.feet.offset(x, y, z), (y < 0 ? Blocks.STONE : Blocks.IRON_BARS).defaultBlockState(), 2);
            }
            // The roofed yard, where the first ring column of the search lies.
            for (int x = 4; x <= 14; x++) for (int z = -8; z <= 8; z++) {
                level.setBlock(fixture.feet.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 2);
                for (int y = 0; y < 6; y++)
                    level.setBlock(fixture.feet.offset(x, y, z), (y == 3 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
            }
            net.minecraft.server.commands.FillBiomeCommand.fill(level, from, to, level.registryAccess()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT));
        // Level.canSeeSky reads the sky light (BlockAndLightGetter.canSeeSky), which the light engine settles in its own time.
        }).thenWaitUntil(() -> test.assertFalse(level.canSeeSky(BlockPos.containing(shade)), "The yard's roof shades it"))
        .thenExecute(() -> {
            try (var ignored = fixture.empty()) {
                var inAlley = dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE,
                        dev.rushorrot.monster.MonsterHabitat.at(level, BlockPos.containing(alley), false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), false);
                test.assertTrue(inAlley == huskHorseman, "In the open alley a zombie after a rider would land as a husk horseman: " + inAlley);
                test.assertFalse(SafeDeployment.canDeployAt(level, fixture.hunter, alley, huskHorseman), "with no room for its camel husk and parched");
                test.assertTrue(SafeDeployment.canDeployAt(level, fixture.hunter, alley, zombieHorseman),
                        "where a zombie horse would fit, which the site does not give it");
                var inShade = dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE,
                        dev.rushorrot.monster.MonsterHabitat.at(level, BlockPos.containing(shade), false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), false);
                test.assertTrue(inShade == zombieHorseman, "In the shade it would land as a zombie horseman: " + inShade);
                test.assertTrue(SafeDeployment.canDeployAt(level, fixture.hunter, shade, zombieHorseman), "whose zombie horse the yard holds");

                var rider = SafeDeployment.Quarry.riding(fixture.target, Vec3.ZERO);
                var clock = new AtomicLong();
                var search = fixture.search(MonsterRole.ZOMBIE, rider, List.of(fixture.target), clock);
                var found = complete(search, clock);
                test.assertValueEqual(found.status(), SafeDeployment.Status.FOUND, "The zombie lands: " + found);
                test.assertTrue(found.horseman() == zombieHorseman, "as a zombie horseman, on its zombie horse: " + found);
                var spot = BlockPos.containing(found.position());
                test.assertTrue(found.position().x >= fixture.target.x + 3.5 && !level.canSeeSky(spot),
                        "in the shade of the yard, never in the open alley: " + found.position());
                var atSpot = dev.rushorrot.monster.MonsterRoles.landingHorseman(fixture.hunter, MonsterRole.ZOMBIE,
                        dev.rushorrot.monster.MonsterHabitat.at(level, spot, false, dev.rushorrot.monster.MonsterHabitat.Travel.RIDING), false);
                test.assertTrue(atSpot == zombieHorseman, "the very horseman that spot's own site makes: " + atSpot);
                test.assertTrue(SafeDeployment.canDeployAt(level, fixture.hunter, found.position(), zombieHorseman), "and holds");
                test.assertTrue(clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS, "in the first sweep, without waiting for a fallback");
                test.assertTrue(search.revalidate(), "Judged again with the zombie horse, the landing holds");
            }
        }).thenSucceed();
    }

    /**
     * A rider's own onGround stays as it was when it climbed on; its live horse's hooves say whether it is on the
     * ground, and leave its footprints where the horse stands. A boat leaves none.
     */
    @GameTest(maxTicks=200)
    public void aRiderOnAHorseOnTheGroundIsGroundedAndLeavesFootprints(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 252, 4, SPOT_CLEARANCE);
        var entities = new java.util.ArrayList<net.minecraft.world.entity.Entity>();
        TestTeardown.atEnd(test, () -> entities.forEach(net.minecraft.world.entity.Entity::discard));
        try (var ignored = fixture.empty()) {
            fixture.platform(4);
            var human = TestClient.named(test.getLevel().getServer(), "Rider").place(test);
            if (human.level() != fixture.level) throw new IllegalStateException("The rider stands in another level");
            var horse = net.minecraft.world.entity.EntityTypes.HORSE.create(fixture.level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            horse.snapTo(fixture.target.x, fixture.target.y, fixture.target.z, 0, 0);
            horse.setNoAi(true);
            fixture.level.addFreshEntity(horse); entities.add(horse);
            human.teleportTo(fixture.target.x, fixture.target.y, fixture.target.z);
            test.assertTrue(human.startRiding(horse, true, true), "The human climbs on");
            horse.setOnGround(true);
            human.setOnGround(false);
            test.assertTrue(SafeDeployment.riding(human), "It rides a live mount on land");
            test.assertTrue(SafeDeployment.grounded(human), "On a horse on the ground the rider is on the ground, whatever its own stale flag");
            test.assertTrue(SafeDeployment.footing(human).equals(horse.position()), "It stands where its horse does");
            var quarry = SafeDeployment.Quarry.of(human);
            test.assertTrue(quarry.mounted() && quarry.position().equals(horse.position()), "The search sees a rider at its horse's feet");
            dev.rushorrot.hunt.HuntTrails.record(human);
            var trail = dev.rushorrot.hunt.HuntTrails.trail(human);
            test.assertTrue(!trail.isEmpty() && trail.getFirst().equals(horse.position()), "A footprint is left where the horse stands: " + trail);
            horse.setOnGround(false);
            human.setOnGround(true);
            test.assertFalse(SafeDeployment.grounded(human), "A horse in the air carries its rider off the ground");
            dev.rushorrot.hunt.HuntTrails.record(human);
            test.assertValueEqual(dev.rushorrot.hunt.HuntTrails.trail(human).size(), trail.size(), "and leaves no footprint");

            human.stopRiding();
            var boat = net.minecraft.world.entity.EntityTypes.OAK_BOAT.create(fixture.level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            boat.snapTo(fixture.target.add(2, 0, 0));
            fixture.level.addFreshEntity(boat); entities.add(boat);
            test.assertTrue(human.startRiding(boat, true, true), "The human boards a boat on land");
            boat.setOnGround(true);
            human.setOnGround(true);
            test.assertFalse(SafeDeployment.riding(human), "A boat is no live mount");
            int before = dev.rushorrot.hunt.HuntTrails.trail(human).size();
            dev.rushorrot.hunt.HuntTrails.record(human);
            test.assertValueEqual(dev.rushorrot.hunt.HuntTrails.trail(human).size(), before, "A boat leaves no footprints, as before");
            test.assertTrue(SafeDeployment.Quarry.of(human).position().equals(human.position()), "and its passenger stands for itself");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void anUnreachableQuarryFallsBackToTheClosestWalkAfterFiveSeconds(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 236, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            // A pillar the quarry built: six blocks up, no way for a walker to climb.
            for (int y = 0; y < 6; y++) fixture.level.setBlock(fixture.feet.above(y), Blocks.STONE.defaultBlockState(), 2);
            var top = fixture.target.add(0, 6, 0);
            var clock = new AtomicLong();
            var zombie = fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(top), List.of(top), clock);
            for (int i = 0; i < 90 && clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS - TICK; i++) { zombie.tick(); clock.addAndGet(TICK); }
            test.assertValueEqual(zombie.result().status(), SafeDeployment.Status.PENDING, "Nothing is admitted before five seconds");
            var result = complete(zombie, clock);
            test.assertValueEqual(result.status(), SafeDeployment.Status.FOUND, "The closest walkable spot is admitted after five seconds");
            test.assertTrue(result.fallback(), "The landing is reported as a fallback");
            test.assertTrue(clock.get() <= SafeDeployment.FALLBACK_AFTER_NANOS + 3 * TICK, "The fallback answers at five seconds");
            test.assertTrue(result.position().distanceTo(top) <= SafeDeployment.FALLBACK_RADIUS, "A fallback stays within 32 blocks");

            var skeletonClock = new AtomicLong();
            var skeleton = complete(fixture.search(MonsterRole.SKELETON, SafeDeployment.Quarry.standing(top), List.of(top), skeletonClock), skeletonClock);
            test.assertValueEqual(skeleton.status(), SafeDeployment.Status.FOUND, "A skeleton may land within bow range of a pillar");
            test.assertFalse(skeleton.fallback(), "Sight within 15 blocks is a full landing for a skeleton");
            test.assertTrue(skeleton.position().add(0, 1.62, 0).distanceTo(top.add(0, 1.62, 0)) <= SafeDeployment.SKELETON_SIGHT + 1e-6,
                    "The skeleton stands within vanilla bow range");
        }
        test.succeed();
    }

    /** Up a ten-block pillar nothing reaches the quarry and every landing lies far below it: the search says it is up high. */
    @GameTest(maxTicks=300)
    public void aQuarryUpAPillarIsReportedElevated(GameTestHelper test) {
        // The second search stands 12 blocks east of the feet.
        var fixture = new Fixture(test, test.getLevel(), 226, FLAT, SEARCH_REACH + 12);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            for (int y = 0; y < 10; y++) fixture.level.setBlock(fixture.feet.above(y), Blocks.STONE.defaultBlockState(), 2);
            var top = fixture.target.add(0, 10, 0);
            var clock = new AtomicLong();
            var search = fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(top), List.of(top), clock);
            test.assertFalse(search.elevated(), "Nothing is known before a sweep completes");
            for (int i = 0; i < 38 && !search.elevated(); i++) { search.tick(); clock.addAndGet(TICK); }
            test.assertValueEqual(search.result().status(), SafeDeployment.Status.PENDING, "Still searching: the fallback is not due yet");
            test.assertTrue(search.elevated(), "One sweep tells the quarry is up high");
            var result = complete(search, clock);
            test.assertTrue(result.fallback(), "The far fallback still answers at five seconds: " + result);

            var groundClock = new AtomicLong();
            var ground = fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target.add(12, 0, 0)),
                    List.of(fixture.target.add(12, 0, 0)), groundClock);
            test.assertValueEqual(complete(ground, groundClock).status(), SafeDeployment.Status.FOUND, "On flat ground a walk is found");
            test.assertFalse(ground.elevated(), "A quarry on flat ground is not up high");
        }
        test.succeed();
    }

    @GameTest(maxTicks=400)
    public void theNetherRoofIsOnlyUsedWhenTheQuarryIsAlreadyUpThere(GameTestHelper test) {
        var nether = new Fixture(test, test.getLevel().getServer().getLevel(Level.NETHER), 120, FLAT, SEARCH_REACH);
        try (var ignored = nether.empty()) {
            // Solid rock below a bedrock roof at y=127; the quarry stands in a sealed pocket at y=120.
            for (int x = -34; x <= 34; x++) for (int z = -34; z <= 34; z++) {
                for (int y = 94; y <= 126; y++) nether.level.setBlock(nether.feet.offset(x, y - 120, z), Blocks.NETHERRACK.defaultBlockState(), 2);
                nether.level.setBlock(nether.feet.offset(x, 7, z), Blocks.BEDROCK.defaultBlockState(), 2);
                for (int y = 128; y <= 131; y++) nether.level.setBlock(nether.feet.offset(x, y - 120, z), Blocks.AIR.defaultBlockState(), 2);
            }
            for (int y = 0; y < 2; y++) nether.level.setBlock(nether.feet.above(y), Blocks.AIR.defaultBlockState(), 2);
            var clock = new AtomicLong();
            var below = complete(nether.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(nether.target), List.of(nether.target), clock), clock);
            // Sealed in netherrack, the only way in is a burrow beside or over it; never the roof above.
            test.assertValueEqual(below.status(), SafeDeployment.Status.FOUND, "A sealed quarry under the roof is reached by a burrow");
            test.assertTrue(below.burrowed() && below.position().y < 128, "A quarry under the roof never sends a monster onto it");
            var roof = nether.target.add(0, 8, 0);
            var roofClock = new AtomicLong();
            var above = complete(nether.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(roof), List.of(roof), roofClock), roofClock);
            test.assertValueEqual(above.status(), SafeDeployment.Status.FOUND, "A quarry on the roof may be hunted on the roof");
            test.assertTrue(above.position().y >= 128, "The roof landing stands on the bedrock roof");
        }
        test.succeed();
    }

    /** A floating nine-by-nine platform: nowhere eight blocks off, so the monster lands in a corner, five blocks or more away. */
    @GameTest(maxTicks=300)
    public void aSmallPlatformIsLandedOnInItsFarCorner(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 242, 4, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.platform(4);
            var other = fixture.target.add(-3, 0, -3);
            var humans = List.of(fixture.target, other);
            var clock = new AtomicLong();
            var search = fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target), humans, clock);
            var result = complete(search, clock);
            test.assertValueEqual(result.status(), SafeDeployment.Status.FOUND, "A small platform still yields a landing");
            test.assertValueEqual(result.landing(), SafeDeployment.Landing.NEAR, "The landing is a near one: " + result);
            test.assertTrue(!result.fallback() && !result.breached() && !result.burrowed(), "Neither a fallback nor a breach");
            // Never in the first sweep: the walk's random columns get a second draw before settling for five blocks.
            test.assertTrue(clock.get() >= SafeDeployment.SWEEP_INTERVAL_NANOS && clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS,
                    "Taken in the second sweep, before the fallback is due: " + clock.get());
            var spot = BlockPos.containing(result.position());
            test.assertTrue(spot.getY() == fixture.feet.getY() && (Math.abs(spot.getX() - fixture.feet.getX()) == 4
                    || Math.abs(spot.getZ() - fixture.feet.getZ()) == 4), "On the platform's rim: " + spot);
            for (var human : humans)
                test.assertTrue(result.position().distanceTo(human) >= SafeDeployment.NEAR_HUMAN_DISTANCE - 1e-6,
                        "No landing without a wall is closer than five blocks to a human: " + result.position().distanceTo(human));
            test.assertTrue(search.revalidate(fixture.target, humans), "Unchanged terrain passes departure revalidation");
            test.assertFalse(search.revalidate(fixture.target, List.of(fixture.target, result.position().add(4.9, 0, 0))),
                    "A human closer than five blocks revokes it");
        }
        test.succeed();
    }

    /** A floating seven-by-seven platform: even its corners are under five blocks away, so there is no near landing. */
    @GameTest(maxTicks=300)
    public void aTinyPlatformHasNoNearLanding(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 244, 3, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.platform(3);
            var clock = new AtomicLong();
            var search = fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target), List.of(fixture.target), clock);
            // Two full sweeps run in these five seconds, the second one with its near stage; neither finds anything.
            for (int i = 0; i < 100 && clock.get() < SafeDeployment.FALLBACK_AFTER_NANOS; i++) {
                search.tick(); clock.addAndGet(TICK);
                test.assertValueEqual(search.result().status(), SafeDeployment.Status.PENDING, "Nothing at all within five seconds");
            }
            // Floating in the void there is no ground for a fallback either: nothing but the full wait's end.
            var result = complete(search, clock);
            test.assertValueEqual(result.status(), SafeDeployment.Status.FAILED, "No landing ever, near or otherwise: " + result);
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void actualPlayerBoxAllowsPartialBlocksAndShortCeilingsButRejectsWalls(GameTestHelper test) {
        var fixture = Fixture.firstLanding(test, 224);
        var landing = fixture.samples().getFirst();
        var point = Vec3.atBottomCenterOf(landing);
        fixture.firstLanding((x, z) -> 0, 12);
        var side = Blocks.OAK_TRAPDOOR.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN, true)
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING,
                        net.minecraft.core.Direction.EAST);
        fixture.level.setBlock(landing, side, 2);
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point),
                "A partial block outside the actual body does not require a wholly empty block");
        fixture.level.setBlock(landing, Blocks.AIR.defaultBlockState(), 2);
        var ceiling = Blocks.OAK_TRAPDOOR.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HALF,
                        net.minecraft.world.level.block.state.properties.Half.TOP);
        fixture.level.setBlock(landing.above(), ceiling, 2);
        test.assertTrue(!fixture.level.noCollision(EntityTypes.ZOMBIE.getSpawnAABB(point)),
                "The control ceiling is too low for the native zombie spawn box");
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point),
                "A ceiling above the player's real head may be below the visual monster's head");
        fixture.level.setBlock(landing.above(), Blocks.STONE_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP), 2);
        fixture.hunter.setPose(net.minecraft.world.entity.Pose.CROUCHING);
        test.assertTrue(fixture.hunter.getBoundingBox().getYsize() < 1.6, "The control body is actually crouching");
        test.assertTrue(!SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point),
                "A crouching hunter still needs room to stand up at its landing");
        fixture.hunter.setPose(net.minecraft.world.entity.Pose.STANDING);
        fixture.level.setBlock(landing.above(), Blocks.AIR.defaultBlockState(), 2);
        for (var floor : List.of(Blocks.GLASS, Blocks.OAK_LEAVES, Blocks.STONE_SLAB)) {
            fixture.level.setBlock(landing.below(), floor.defaultBlockState(), 2);
            test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point),
                    "Physically supported non-spawnable floors are also allowed: " + floor);
        }
        fixture.level.setBlock(landing.below(), Blocks.STONE.defaultBlockState(), 2);
        fixture.level.setBlock(landing.east(), Blocks.STONE.defaultBlockState(), 2);
        var original = fixture.hunter.getBoundingBox();
        test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point), "Ordinary player body fits beside a wall");
        try {
            fixture.hunter.setBoundingBox(original.inflate(.5, 0, .5));
            test.assertTrue(!SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point),
                    "A changed actual player width is re-read rather than using a fixed or monster box");
        } finally { fixture.hunter.setBoundingBox(original); }
        fixture.level.setBlock(landing.above(), Blocks.STONE.defaultBlockState(), 2);
        test.assertTrue(!SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point), "A solid wall through the head is rejected");
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void vanillaLegalGroundAndBodyPlacementsAreNeverMadeStricter(GameTestHelper test) {
        var fixture = Fixture.firstLanding(test, 230);
        var landing = fixture.samples().getFirst();
        var point = Vec3.atBottomCenterOf(landing);
        fixture.firstLanding((x, z) -> 0, 12);
        int comparisons = 0;
        for (var floor : List.of(Blocks.STONE, Blocks.DIRT, Blocks.BEDROCK, Blocks.OBSIDIAN,
                Blocks.GLASS, Blocks.OAK_LEAVES, Blocks.STONE_SLAB, Blocks.MAGMA_BLOCK,
                Blocks.CACTUS, Blocks.CAMPFIRE, Blocks.SOUL_SAND, Blocks.MUD, Blocks.FARMLAND,
                Blocks.HONEY_BLOCK, Blocks.SLIME_BLOCK, Blocks.SNOW_BLOCK)) {
            fixture.level.setBlock(landing.below(), floor.defaultBlockState(), 2);
            for (var inside : List.of(Blocks.AIR, Blocks.TORCH, Blocks.STONE_BUTTON, Blocks.SHORT_GRASS, Blocks.FIRE)) {
                fixture.level.setBlock(landing, inside.defaultBlockState(), 2);
                for (var type : List.of(EntityTypes.ZOMBIE, EntityTypes.SKELETON, EntityTypes.CREEPER)) {
                    if (!SpawnPlacementTypes.ON_GROUND.isSpawnPositionOk(fixture.level, landing, type)
                            || !fixture.level.noCollision(type.getSpawnAABB(point))) continue;
                    comparisons++;
                    test.assertTrue(SafeDeployment.canDeployAt(fixture.level, fixture.hunter, point),
                            "Every vanilla-legal placement is admitted: " + type + "/" + floor + "/" + inside);
                }
            }
        }
        test.assertTrue(comparisons >= 30, "The differential test exercised a meaningful set of vanilla-legal placements");
        test.succeed();
    }

    @GameTest(maxTicks=400)
    public void atSeaOnlyAZombieRisesBesideADrifterOrAheadOfARower(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 240, SEA, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            // Water far enough east for a drowned to rise on a rowing quarry's course.
            fixture.sea(36, 12, 40);
            var drifting = SafeDeployment.Quarry.afloat(fixture.target, new Vec3(.5, 0, 0));
            var clock = new AtomicLong();
            var search = fixture.search(MonsterRole.ZOMBIE, drifting, List.of(fixture.target), clock);
            var risen = complete(search, clock);
            test.assertValueEqual(risen.status(), SafeDeployment.Status.FOUND, "A drifting quarry lets a zombie rise from the water");
            test.assertTrue(risen.submerged() && !risen.fallback(), "The landing is reported as submerged");
            double distance = risen.position().distanceTo(fixture.target);
            test.assertTrue(distance >= SafeDeployment.MIN_HUMAN_DISTANCE && distance <= SafeDeployment.SEA_RADIUS,
                    "The drowned rises 8-20 blocks away: " + distance);
            test.assertTrue(SafeDeployment.canSubmergeAt(fixture.level, fixture.hunter, risen.position()), "The whole body and two blocks above are water");
            test.assertTrue(search.revalidate(), "Unchanged water passes departure revalidation");
            fixture.level.setBlock(BlockPos.containing(risen.position()).above(3), Blocks.STONE.defaultBlockState(), 2);
            test.assertFalse(search.revalidate(), "Losing the water cover revokes departure");

            // Rowing east at eight blocks a second: the drowned rises two to three and a half seconds down its course.
            var rower = SafeDeployment.Quarry.afloat(fixture.target, new Vec3(8, 0, 0));
            var rowingClock = new AtomicLong();
            var rowingSearch = fixture.search(MonsterRole.ZOMBIE, rower, List.of(fixture.target), rowingClock);
            var rowing = complete(rowingSearch, rowingClock);
            test.assertValueEqual(rowing.status(), SafeDeployment.Status.FOUND, "A rowing quarry is met ahead by a drowned");
            test.assertTrue(rowing.submerged() && !rowing.fallback(), "The landing is under water: " + rowing);
            var ahead = rowing.position().subtract(fixture.target).multiply(1, 0, 1);
            test.assertTrue(ahead.length() >= 15 && ahead.length() <= 29, "Sixteen to twenty-eight blocks ahead: " + ahead.length());
            test.assertTrue(ahead.normalize().dot(new Vec3(1, 0, 0)) >= .65, "On its course east: " + ahead);
            test.assertTrue(SafeDeployment.canSubmergeAt(fixture.level, fixture.hunter, rowing.position()), "The whole body and two blocks above are water");
            test.assertTrue(rowingSearch.revalidate(), "Unchanged water passes departure revalidation farther off than beside a drifter");
            for (var kind : List.of(MonsterRole.SKELETON, MonsterRole.CREEPER)) for (var quarry : List.of(drifting, rower)) {
                var waitClock = new AtomicLong();
                var waiting = complete(fixture.search(kind, quarry, List.of(fixture.target), waitClock), waitClock);
                test.assertValueEqual(waiting.status(), SafeDeployment.Status.FAILED, kind + " waits for the quarry to land instead of the shore");
                test.assertValueEqual(waiting.candidates(), 0, kind + " inspects nothing at sea");
            }
        }
        test.succeed();
    }

    /**
     * docs/plan/溺尸骑兵.md §1: a zombie after a quarry under sail rises ahead of it with room for its nautilus and itself
     * on top, three blocks of body under two of water; shallower water lets it rise on foot instead, as a drowned.
     */
    @GameTest(maxTicks=400)
    public void underSailAZombieRisesAheadWithRoomForItsNautilusOrElseOnFoot(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 238, SEA, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.sea(36, 12, 40);
            var sailor = SafeDeployment.Quarry.afloat(fixture.target, new Vec3(8, 0, 0), true);
            var clock = new AtomicLong();
            var search = fixture.search(MonsterRole.ZOMBIE, sailor, List.of(fixture.target), clock);
            var rider = complete(search, clock);
            test.assertValueEqual(rider.status(), SafeDeployment.Status.FOUND, "A quarry under sail is met ahead");
            test.assertTrue(rider.submerged() && rider.horseman() == dev.rushorrot.monster.MonsterForm.DROWNED_RIDER,
                    "under water, with room for the nautilus: " + rider);
            var ahead = rider.position().subtract(fixture.target).multiply(1, 0, 1);
            test.assertTrue(ahead.length() >= 15 && ahead.length() <= 29 && ahead.normalize().dot(new Vec3(1, 0, 0)) >= .65,
                    "On its course, sixteen to twenty-eight blocks ahead: " + ahead);
            test.assertTrue(SafeDeployment.canSubmergeAt(fixture.level, fixture.hunter, rider.position(), dev.rushorrot.monster.MonsterForm.DROWNED_RIDER),
                    "The nautilus, its rider and two blocks above are water");
            test.assertTrue(search.revalidate(), "Unchanged water passes departure revalidation");
            for (var kind : List.of(MonsterRole.SKELETON, MonsterRole.CREEPER)) {
                var waitClock = new AtomicLong();
                test.assertValueEqual(complete(fixture.search(kind, sailor, List.of(fixture.target), waitClock), waitClock).status(),
                        SafeDeployment.Status.FAILED, kind + " still waits for the quarry to land");
            }

            // Four blocks of water hold a drowned under two of cover, but not a rider on its nautilus.
            fixture.sea(36, 4, 40);
            var shallowClock = new AtomicLong();
            var shallow = complete(fixture.search(MonsterRole.ZOMBIE, sailor, List.of(fixture.target), shallowClock), shallowClock);
            test.assertValueEqual(shallow.status(), SafeDeployment.Status.FOUND, "Shallow water still lets a zombie rise");
            test.assertTrue(shallow.submerged() && !shallow.mounted(), "on foot, as a drowned: " + shallow);
            test.assertTrue(SafeDeployment.canSubmergeAt(fixture.level, fixture.hunter, shallow.position()), "The body and its cover are water");
            test.assertFalse(SafeDeployment.canSubmergeAt(fixture.level, fixture.hunter, shallow.position(), dev.rushorrot.monster.MonsterForm.DROWNED_RIDER),
                    "where no nautilus fits");
        }
        test.succeed();
    }

    /**
     * Real boats and a real minecart, ticked by the server: a pool, a stone shore, a sheet of ice and a rail. Vanilla
     * clears a passenger's own {@code onGround} on every tick it rides, so what carries it decides.
     */
    @GameTest(maxTicks=300)
    public void aPassengerIsOnTheGroundOrAtSeaByWhatCarriesIt(GameTestHelper test) {
        var level = test.getLevel();
        var arena = TestArenas.claim(test, level, TestArenas.Arena.Spec.box(-6, 6, -3, 3).height(6).floor(244, Blocks.STONE.defaultBlockState())
                .clearance(SPOT_CLEARANCE));
        // The ground is the layer at dy = 0: stone, a pool one block deep in the west, ice in the east.
        arena.floor(0, Blocks.STONE.defaultBlockState());
        arena.fill(new BlockPos(-5, 0, -2), new BlockPos(-2, 0, 2), Blocks.WATER.defaultBlockState());
        arena.fill(new BlockPos(2, 0, -2), new BlockPos(5, 0, 2), Blocks.ICE.defaultBlockState());
        level.setBlock(arena.pos(0, 1, -2), Blocks.RAIL.defaultBlockState(), 3);
        var entities = new java.util.ArrayList<net.minecraft.world.entity.Entity>();
        TestTeardown.atEnd(test, () -> entities.forEach(net.minecraft.world.entity.Entity::discard));
        java.util.function.BiFunction<net.minecraft.world.entity.EntityType<?>, BlockPos, net.minecraft.world.entity.Entity> spawn = (type, at) -> {
            var entity = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            entity.snapTo(Vec3.atBottomCenterOf(at));
            level.addFreshEntity(entity); entities.add(entity);
            return entity;
        };
        var afloat = spawn.apply(EntityTypes.OAK_BOAT, arena.pos(-3, 1, 0));
        var beached = spawn.apply(EntityTypes.OAK_BOAT, arena.pos(0, 1, 2));
        var onIce = spawn.apply(EntityTypes.OAK_BOAT, arena.pos(4, 1, 0));
        var cart = (net.minecraft.world.entity.vehicle.minecart.AbstractMinecart) spawn.apply(EntityTypes.MINECART, arena.pos(0, 1, -2));
        var human = TestClient.named(level.getServer(), "Sailor").place(test);
        var shore = Vec3.atBottomCenterOf(arena.pos(0, 1, 0));
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(arena.entitiesTicking(), "The arena ticks its boats"))
                .thenIdle(40)
                .thenExecute(() -> {
                    test.assertTrue(!afloat.onGround() && afloat.isInWater(), "Vanilla: a boat afloat is not on the ground");
                    test.assertTrue(beached.onGround() && onIce.onGround(), "Vanilla: a boat on stone or on ice is on the ground");
                    test.assertTrue(cart.isOnRails() && !cart.onGround(), "Vanilla: a minecart on rails is not pressed onto the ground");
                    human.teleportTo(shore.x, shore.y, shore.z);
                    human.setOnGround(true);
                    test.assertTrue(SafeDeployment.grounded(human) && !SafeDeployment.atSea(human), "Standing on the shore is on land");
                    test.assertTrue(human.startRiding(afloat, true, true), "The human steps from the shore into the boat on the water");
                })
                // Long enough for anything the server does to a passenger each tick to have happened.
                .thenIdle(10)
                .thenExecute(() -> {
                    test.assertFalse(human.onGround(), "Vanilla: a passenger's own onGround is cleared while it rides, whatever it stood on before");
                    test.assertFalse(SafeDeployment.grounded(human), "Afloat, it is off the ground");
                    test.assertTrue(SafeDeployment.atSea(human) && SafeDeployment.Quarry.of(human).atSea(), "Boarding from the shore, it is at sea");
                    dev.rushorrot.hunt.HuntTrails.record(human);
                    test.assertTrue(dev.rushorrot.hunt.HuntTrails.trail(human).stream().noneMatch(print -> print.distanceTo(afloat.position()) < 1.5),
                            "A boat leaves no footprints");
                    for (var vehicle : List.of(beached, onIce, cart)) {
                        human.stopRiding();
                        test.assertTrue(human.startRiding(vehicle, true, true), "The human boards " + vehicle);
                        test.assertTrue(SafeDeployment.grounded(human) && !SafeDeployment.atSea(human),
                                "Beached, on ice or on rails it is on the ground, on land: " + vehicle);
                        int prints = dev.rushorrot.hunt.HuntTrails.trail(human).size();
                        dev.rushorrot.hunt.HuntTrails.record(human);
                        test.assertValueEqual(dev.rushorrot.hunt.HuntTrails.trail(human).size(), prints, "A grounded vehicle leaves no footprints either");
                    }
                })
                .thenSucceed();
    }

    @GameTest(maxTicks=400)
    public void protectionAndUnsupportedVoidCandidatesAreRejected(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 228, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) { fixture.flat(Blocks.STONE, 34); }
        try (var ignored = fixture.protectedZone()) {
            var clock = new AtomicLong();
            test.assertValueEqual(complete(fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target),
                    List.of(fixture.target), clock), clock).status(), SafeDeployment.Status.FAILED, "Lobby protection still guards gameplay admission");
        }
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.AIR, 34);
            var clock = new AtomicLong();
            test.assertValueEqual(complete(fixture.search(MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target),
                    List.of(fixture.target), clock), clock).status(), SafeDeployment.Status.FAILED, "No floor means no air or void deployment");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void unloadedSearchWaitsSixtySecondsAndNeverLoadsCandidateChunks(GameTestHelper test) {
        var level = test.getLevel();
        var target = new Vec3(26_000_000.5, 100, 26_000_000.5);
        int chunkX = ((int)target.x) >> 4, chunkZ = ((int)target.z) >> 4;
        test.assertTrue(level.getChunkSource().getChunkNow(chunkX, chunkZ) == null, "The test destination starts unloaded");
        var clock = new AtomicLong();
        var search = new SafeDeployment.Search(level, TestClient.mockPlayer(test), MonsterRole.ZOMBIE,
                SafeDeployment.Quarry.standing(target), List.of(target), fixedRandom(), clock::get);
        var result = complete(search, clock);
        test.assertValueEqual(result.status(), SafeDeployment.Status.FAILED, "Unloaded terrain fails closed");
        test.assertTrue(clock.get() >= SafeDeployment.DEPLOY_WAIT_NANOS, "The hunt keeps waiting for the full minute");
        test.assertValueEqual(result.candidates(), 0, "No unloaded standing point is inspected");
        for (int x=chunkX-5; x<=chunkX+5; x++) for (int z=chunkZ-5; z<=chunkZ+5; z++) {
            test.assertTrue(level.getChunkSource().getChunkNow(x, z) == null, "Search did not synchronously load or generate any chunk");
        }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void inheritedStartBoundsTheWaitAndEachTickBoundsThePathfinding(GameTestHelper test) {
        var fixture = new Fixture(test, test.getLevel(), 238, FLAT, SEARCH_REACH);
        try (var ignored = fixture.empty()) {
            fixture.flat(Blocks.STONE, 34);
            var clock = new AtomicLong(SafeDeployment.DEPLOY_WAIT_NANOS);
            var expired = new SafeDeployment.Search(fixture.level, fixture.hunter, MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target),
                    List.of(fixture.target), fixedRandom(), clock::get, 0, SafeDeployment.DEPLOY_WAIT_NANOS);
            test.assertValueEqual(expired.tick().status(), SafeDeployment.Status.FAILED, "A dimension change does not restart the minute");
            test.assertValueEqual(expired.result().candidates(), 0, "An inherited expired wait admits no new work");
            var retrack = new SafeDeployment.Search(fixture.level, fixture.hunter, MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target),
                    List.of(fixture.target), fixedRandom(), clock::get, clock.get() - SafeDeployment.RETRACK_WAIT_NANOS, SafeDeployment.RETRACK_WAIT_NANOS);
            test.assertValueEqual(retrack.tick().status(), SafeDeployment.Status.FAILED, "A retrack waits at most ten seconds");
            var unit = new AtomicLong();
            var sliced = new SafeDeployment.Search(fixture.level, fixture.hunter, MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target),
                    List.of(fixture.target), fixedRandom(), unit::get);
            var first = sliced.tick();
            test.assertTrue(first.candidates() <= SafeDeployment.PATHS_PER_TICK, "At most four paths are computed per tick");
            boolean rejected = false;
            try { new SafeDeployment.Search(fixture.level, fixture.hunter, MonsterRole.ZOMBIE, SafeDeployment.Quarry.standing(fixture.target),
                    List.of(), fixedRandom(), unit::get, 0, 0); }
            catch (IllegalArgumentException expected) { rejected = true; }
            test.assertTrue(rejected, "A non-positive wait is rejected");
        }
        test.succeed();
    }

    /** Ticks at a fake 20 TPS until the search answers; a little over a minute is the most any search may take. */
    private static SafeDeployment.Result complete(SafeDeployment.Search search, AtomicLong clock) {
        for (int i=0; i<1400 && search.result().status() == SafeDeployment.Status.PENDING; i++) { search.tick(); clock.addAndGet(TICK); }
        if (search.result().status() == SafeDeployment.Status.PENDING) throw new IllegalStateException("Search failed to yield a bounded result");
        return search.result();
    }
    private static Random fixedRandom() { return new Random(0) { @Override public double nextDouble() { return 0; } }; }
    private static final class Fixture {
        /** Terrain goes down to 26 blocks under the quarry's feet (the nether's rock) and up to 12 over them. */
        private static final int BELOW = 26;
        /** {@link #samples()} starts 25 blocks east of the feet. */
        private static final int FIRST_SAMPLE = 25;
        final ServerLevel level;
        final ServerPlayer hunter;
        final BlockPos feet;
        final Vec3 target;
        /**
         * Terrain of {@code half} blocks round the quarry's feet at height {@code y}, which the test lays itself, and no
         * other arena's terrain within {@code reach} of the quarry ({@link #arena}).
         */
        Fixture(GameTestHelper test, ServerLevel level, int y, int half, int reach) {
            this(test, level, y, arena(half, reach), 0);
        }
        /**
         * Only the first landing's column ({@link #firstLanding}), five by five round the first sample: the tests check
         * that one spot and run no search, so the arena is that column and the feet lie outside it.
         */
        static Fixture firstLanding(GameTestHelper test, int y) {
            var spec = TestArenas.Arena.Spec.box(-2, 2, -2, 2).clearance(SPOT_CLEARANCE).loadedOnly();
            return new Fixture(test, test.getLevel(), y, spec, -FIRST_SAMPLE);
        }
        private Fixture(GameTestHelper test, ServerLevel level, int y, TestArenas.Arena.Spec spec, int feetX) {
            this.level = java.util.Objects.requireNonNull(level);
            hunter = TestClient.mockPlayer(test);
            feet = TestArenas.claim(test, level, spec.height(BELOW + 13).floor(y - BELOW - 1, null)).pos(feetX, BELOW, 0);
            target = Vec3.atBottomCenterOf(feet);
        }
        /**
         * A square of floor with nothing under it for the 24 blocks a search looks down a column: an arena is air down to
         * the flat world's ground at y = 3, far below every floor here (y = 219 and up), so no lower floor exists.
         */
        void flat(Block floor, int radius) {
            for (int x=-radius; x<=radius; x++) for (int z=-radius; z<=radius; z++)
                level.setBlock(feet.offset(x, -1, z), floor.defaultBlockState(), 2);
        }
        /** Open water {@code depth} deep within {@code radius} of the quarry, whose surface is at its feet; a stone shore beyond. */
        void sea(int radius, int depth, int shore) {
            for (int x=-shore; x<=shore; x++) for (int z=-shore; z<=shore; z++) {
                var point = feet.offset(x, 0, z);
                boolean water = x * x + z * z <= radius * radius;
                for (int y=1; y<=depth; y++) level.setBlock(point.below(y), (water ? Blocks.WATER : Blocks.STONE).defaultBlockState(), 2);
                level.setBlock(point.below(depth + 1), Blocks.STONE.defaultBlockState(), 2);
            }
        }
        /**
         * A one-block alley along x through the quarry's feet, 34 blocks either way: a stone floor between stone walls two
         * blocks high, crowned with fences nothing stands on top of. Nothing else stands about.
         */
        void alley() {
            for (int x = -34; x <= 34; x++) {
                level.setBlock(feet.offset(x, -1, 0), Blocks.STONE.defaultBlockState(), 2);
                for (int y = -1; y < 3; y++) for (int z : new int[] {-1, 1})
                    level.setBlock(feet.offset(x, y, z), (y < 2 ? Blocks.STONE : Blocks.OAK_FENCE).defaultBlockState(), 2);
            }
        }
        /**
         * A stone platform {@code 2 * half + 1} wide under the quarry's feet, floating in air with nothing below for 25
         * blocks: a fresh arena is air all round it.
         */
        void platform(int half) {
            for (int x=-half; x<=half; x++) for (int z=-half; z<=half; z++)
                level.setBlock(feet.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 2);
        }
        void firstLanding(java.util.function.IntBinaryOperator height, int clearance) {
            var center = samples().getFirst();
            for (int x=-2; x<=2; x++) for (int z=-2; z<=2; z++) {
                int dy = height.applyAsInt(x, z);
                for (int y=-6; y<=12; y++) {
                    Block block = y < dy || y >= dy + clearance ? Blocks.STONE : Blocks.AIR;
                    if (y == 12) block = Blocks.MAGMA_BLOCK;
                    level.setBlock(center.offset(x, y, z), block.defaultBlockState(), 2);
                }
            }
        }
        List<BlockPos> samples() {
            var points = new java.util.ArrayList<BlockPos>();
            for (int i=0; i<64; i++) {
                double angle = i * Math.PI * (3 - Math.sqrt(5));
                points.add(new BlockPos((int)Math.floor(target.x + Math.cos(angle) * FIRST_SAMPLE), feet.getY(),
                        (int)Math.floor(target.z + Math.sin(angle) * FIRST_SAMPLE)));
            }
            return points;
        }
        SafeDeployment.Search search(MonsterRole kind, SafeDeployment.Quarry quarry, List<Vec3> humans, AtomicLong clock) {
            return new SafeDeployment.Search(level, hunter, kind, quarry, humans, fixedRandom(), clock::get);
        }
        dev.rushorrot.gametest.RuntimeFixtures.Scope empty() { return scope(false); }
        dev.rushorrot.gametest.RuntimeFixtures.Scope protectedZone() { return scope(true); }
        dev.rushorrot.gametest.RuntimeFixtures.Scope scope(boolean enabled) {
            return dev.rushorrot.gametest.RuntimeFixtures.protection(level.getServer(), value -> enabled && value == level);
        }
    }
}
