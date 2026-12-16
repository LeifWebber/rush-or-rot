package dev.rushorrot.death;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.monster.MonsterCreeper;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.gametest.TestParticipants;
import java.util.*;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * Death messages name who was behind a monster (docs/plan/死亡消息.md) on real fixture players killed through the
 * native death path: the vanilla sentence and key stay, the monster's name changes. Revenge debts are covered by
 * {@code RevengeLedgerTest}; the round-world gate around them needs a live round.
 */
public final class DeathNarrationGameTest {
    /** What each body's AFTER_DEATH found, read before the runtime's own listener takes it. */
    private static final Map<UUID, DeathNarration.Epitaph> EPITAPHS = new HashMap<>();
    static {
        var early = Identifier.fromNamespaceAndPath("rush_or_rot_gametest", "before_round");
        ServerLivingEntityEvents.AFTER_DEATH.addPhaseOrdering(early, Event.DEFAULT_PHASE);
        ServerLivingEntityEvents.AFTER_DEATH.register(early, (entity, source) -> {
            if (entity instanceof ServerPlayer player)
                DeathNarration.epitaph(player).ifPresent(epitaph -> EPITAPHS.put(player.getUUID(), epitaph));
        });
    }

    @GameTest(maxTicks = 200)
    public void monsterBodiesAndMonsterVictimsAreNamedInVanillaSentences(GameTestHelper test) {
        var f = new Fixture(test, MonsterRole.SKELETON, 5);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "skeleton");
                var model = MonsterRoles.nativeModel(f.owner);
                var skeleton = monster(EntityTypes.SKELETON, f.owner);
                var slain = f.players.get(1);
                slain.hurtServer(f.level, f.level.damageSources().mobAttack(model), 1000);
                var message = f.death(1);
                test.assertValueEqual(key(message), "death.attack.mob", "The vanilla mob sentence is kept");
                test.assertValueEqual(arg(message, 1).getString(), skeleton, "The killer is the player behind the skeleton");
                var hover = (HoverEvent.ShowEntity) arg(message, 1).getStyle().getHoverEvent();
                test.assertTrue(hover.entity().type == EntityTypes.SKELETON && hover.entity().uuid.equals(f.owner.getUUID()),
                        "Hovering shows the native entity tooltip of the form, with the player's own id");
                test.assertValueEqual(f.chat(0).getLast(), message.getString(), "Everybody reads the same sentence");

                var faller = f.players.get(2);
                faller.hurtServer(f.level, f.level.damageSources().mobAttack(model), 1);
                faller.fallDistance = 20;
                faller.hurtServer(f.level, f.level.damageSources().fall(), 1000);
                message = f.death(2);
                test.assertValueEqual(key(message), "death.fell.assist", "A fall after the hit keeps vanilla's assisted wording");
                test.assertValueEqual(arg(message, 1).getString(), skeleton, "The assist names the same player");

                var human = f.players.get(3);
                test.assertValueEqual(f.owner.getDisplayName().getString(), f.owner.getName().getString(),
                        "Outside a death message a monster keeps its plain name");
                DeathNarration.savedInPlace(human, f.level.damageSources().mobAttack(model), Optional.empty());
                test.assertValueEqual(f.chat(3).getLast(), human.getName().getString() + "险些被" + skeleton + "杀死，靠命运图腾挺了过来",
                        "A revival totem's save is told with its would-be killer");
                DeathNarration.savedInPlace(human, f.level.damageSources().lava(), Optional.empty());
                test.assertValueEqual(f.chat(3).getLast(), human.getName().getString() + "险些丧命，靠命运图腾挺了过来",
                        "A save from the world names nobody");
                DeathNarration.savedInPlace(human, f.level.damageSources().lava(), Optional.of(f.monsterHit()));
                test.assertValueEqual(f.chat(3).getLast(), human.getName().getString() + "险些被" + skeleton + "杀死，靠命运图腾挺了过来",
                        "A save from the world after a monster's hit names the credited monster");

                // Vanilla would prefer the earlier human hit (lastHurtByPlayer) over the later monster body.
                var burned = f.players.get(4);
                // Each hit outdoes the last, so invulnerability frames take none of them.
                burned.hurtServer(f.level, f.level.damageSources().playerAttack(human), 1);
                burned.hurtServer(f.level, f.level.damageSources().mobAttack(model), 2);
                burned.hurtServer(f.level, f.level.damageSources().lava(), 1000);
                message = f.death(4);
                test.assertValueEqual(key(message), "death.attack.lava.player", "Lava after a hit keeps vanilla's escaping wording");
                test.assertValueEqual(arg(message, 1).getString(), skeleton,
                        "The sentence names the round's credit, the monster that hit last, as the revival totem does");

                var zombie = EntityTypes.ZOMBIE.create(f.level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                zombie.entityTags().add("ror.summon-owner=" + f.owner.getUUID());
                DeathNarration.savedInPlace(human, f.level.damageSources().mobAttack(zombie), Optional.empty());
                var zombieName = EntityTypes.ZOMBIE.getDescription().getString();
                test.assertValueEqual(f.chat(3).getLast(), human.getName().getString() + "险些被" + f.owner.getName().getString()
                        + "召唤的" + zombieName + "杀死，靠命运图腾挺了过来", "A hatched companion is its owner's summon");
                zombie.entityTags().add("ror.soul-credit=" + dev.rushorrot.core.combat.CombatOriginCodec.encode(f.monsterHit()));
                DeathNarration.savedInPlace(human, f.level.damageSources().mobAttack(zombie), Optional.empty());
                test.assertValueEqual(f.chat(3).getLast(), human.getName().getString() + "险些被" + f.owner.getName().getString()
                        + "收编的" + zombieName + "杀死，靠命运图腾挺了过来", "A bag creature following its releaser was caught, not summoned");
                zombie.discard();

                var arrow = new net.minecraft.world.entity.projectile.arrow.Arrow(EntityTypes.ARROW, f.level);
                arrow.entityTags().add("ror.shot-owner=" + f.owner.getUUID());
                arrow.entityTags().add("ror.shot-form=stray");
                test.assertTrue(MonsterRoles.nativeArrowShooter(arrow, null).getType() == EntityTypes.STRAY,
                        "An arrow outliving its sortie is still credited to the stray that loosed it");
                arrow.discard();

                f.owner.hurtServer(f.level, f.level.damageSources().playerAttack(human), 1000);
                message = f.death(0);
                test.assertValueEqual(key(message), "death.attack.player", "A human's kill keeps the vanilla player sentence");
                test.assertValueEqual(arg(message, 0).getString(), skeleton, "The monster victim is named with its form");
                test.assertValueEqual(arg(message, 1).getString(), human.getName().getString(), "The human killer keeps its name");
            }
            test.succeed();
        });
    }

    /**
     * A human of the round dying in its world is told in the T5 tones (docs/plan/死亡消息.md): the sentence gray, players
     * bold white, forms and creatures white; vanilla's keys and the tooltip stay. A monster's own death stays vanilla's.
     */
    @GameTest(maxTicks = 200)
    public void aHumanOfTheRoundDiesInTheTonesOfTheMatch(GameTestHelper test) {
        var f = new Fixture(test, MonsterRole.SKELETON, 4);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            var server = f.level.getServer();
            try (var ignored = f.installCombat()) {
                DeathNarration.configure(server, new DeathNarration.Access() {
                    public Optional<RoundSnapshot> snapshot() { return Optional.of(f.snapshot()); }
                    public boolean formalLevel(ServerLevel level) { return level == f.level; }
                });
                MonsterRoles.select(f.owner, "skeleton");
                var model = MonsterRoles.nativeModel(f.owner);

                f.players.get(1).hurtServer(f.level, f.level.damageSources().mobAttack(model), 1000);
                var message = f.death(1);
                test.assertValueEqual(key(message), "death.attack.mob", "The vanilla sentence is kept");
                test.assertTrue(tone(message, ChatFormatting.GRAY, false), "The sentence is gray");
                test.assertTrue(tone(arg(message, 0), ChatFormatting.WHITE, true), "The victim is bold white");
                var killer = arg(message, 1);
                test.assertValueEqual(killer.getString(), monster(EntityTypes.SKELETON, f.owner), "The killer reads as before");
                test.assertTrue(killer.getStyle().getColor() == null, "化身 and 的 take the sentence's gray");
                test.assertTrue(tone(killer.getSiblings().get(0), ChatFormatting.WHITE, false), "The form is white");
                test.assertTrue(tone(killer.getSiblings().get(2), ChatFormatting.WHITE, true), "The player behind it is bold white");
                test.assertTrue(killer.getStyle().getHoverEvent() instanceof HoverEvent.ShowEntity, "The tooltip stays");

                var zombie = EntityTypes.ZOMBIE.create(f.level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                f.players.get(2).hurtServer(f.level, f.level.damageSources().mobAttack(zombie), 1000);
                message = f.death(2);
                test.assertTrue(tone(arg(message, 1), ChatFormatting.WHITE, false), "A wild creature is white, not bold");

                var human = f.players.get(3);
                zombie.entityTags().add("ror.summon-owner=" + f.owner.getUUID());
                DeathNarration.savedInPlace(human, f.level.damageSources().mobAttack(zombie), Optional.empty());
                var saved = f.chatComponents(3).getLast();
                test.assertTrue(tone(saved, ChatFormatting.GRAY, false), "A narrow escape is told in the same gray");
                test.assertTrue(tone(saved.getSiblings().get(0), ChatFormatting.WHITE, true), "with the saved human bold white");
                var summon = saved.getSiblings().get(2);
                test.assertTrue(tone(summon.getSiblings().get(0), ChatFormatting.WHITE, true), "the summoner bold white");
                test.assertTrue(tone(summon.getSiblings().get(2), ChatFormatting.WHITE, false), "and the summon white");
                test.assertTrue(saved.toFlatList().stream().anyMatch(part -> part.getString().equals(dev.rushorrot.notice.Notices.TOTEM)
                        && part.getStyle().getColor().equals(TextColor.fromLegacyFormat(ChatFormatting.GOLD))), "The totem keeps its gold");
                zombie.discard();

                f.owner.hurtServer(f.level, f.level.damageSources().playerAttack(human), 1000);
                message = f.death(0);
                test.assertTrue(message.getStyle().getColor() == null && !arg(message, 1).getStyle().isBold(),
                        "A monster's own death keeps vanilla's plain white");
            } finally { DeathNarration.unconfigure(server); }
            test.succeed();
        });
    }

    private static boolean tone(Component text, ChatFormatting colour, boolean bold) {
        return TextColor.fromLegacyFormat(colour).equals(text.getStyle().getColor()) && text.getStyle().isBold() == bold;
    }

    @GameTest(maxTicks = 200)
    public void aDetonatingCreeperBlowsUpInsteadOfBeingKilled(GameTestHelper test) {
        var f = new Fixture(test, MonsterRole.CREEPER, 2);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "creeper");
                var creeper = monster(EntityTypes.CREEPER, f.owner);
                var victim = f.players.get(1);
                victim.teleportTo(f.center.x, f.center.y, f.center.z + 2); victim.setHealth(1);
                MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND);
                for (int tick = 0; tick < 30 && f.owner.isAlive(); tick++) MonsterCreeper.tick(f.owner);
                test.assertFalse(f.owner.isAlive() || victim.isAlive(), "The blast ends the body and the nearby victim");
                var own = f.death(0);
                test.assertValueEqual(key(own), "death.attack.explosion", "The body blew up, as vanilla words a creeper");
                test.assertValueEqual(arg(own, 0).getString(), creeper, "The creeper is named with its player");
                var blasted = f.death(1);
                test.assertValueEqual(key(blasted), "death.attack.explosion.player", "The victim keeps vanilla's blast sentence");
                test.assertValueEqual(arg(blasted, 1).getString(), creeper, "The blast names the player behind the creeper");
            }
            test.succeed();
        });
    }

    /** The epitaph a head will bear is the very message everybody read, and stands even when the rule shows nobody one. */
    @GameTest(maxTicks = 200)
    public void theEpitaphIsTheBroadcastMessageAndOutlivesTheRuleThatHidesIt(GameTestHelper test) {
        var f = new Fixture(test, MonsterRole.SKELETON, 5);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            var rules = f.level.getGameRules();
            boolean shown = rules.get(GameRules.SHOW_DEATH_MESSAGES);
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "skeleton");
                var model = MonsterRoles.nativeModel(f.owner);
                rules.set(GameRules.SHOW_DEATH_MESSAGES, true, f.level.getServer());
                var told = f.players.get(1);
                told.hurtServer(f.level, f.level.damageSources().mobAttack(model), 1000);
                test.assertValueEqual(f.epitaph(1).message().getString(), f.chat(0).getLast(), "The epitaph is the broadcast");
                test.assertFalse(f.epitaph(1).avenged(), "No debt was settled");
                test.assertTrue(DeathNarration.epitaph(told).isEmpty(), "AFTER_DEATH took it: the next death never reads it");

                rules.set(GameRules.SHOW_DEATH_MESSAGES, false, f.level.getServer());
                int heard = f.chat(0).size();
                // A fall after the hit: the combat tracker, cleared at the end of the death, still remembers it.
                var hidden = f.players.get(2);
                hidden.hurtServer(f.level, f.level.damageSources().mobAttack(model), 1);
                hidden.fallDistance = 20;
                hidden.hurtServer(f.level, f.level.damageSources().fall(), 1000);
                test.assertValueEqual(f.chat(0).size(), heard, "The rule keeps the message from everybody");
                test.assertValueEqual(key(f.epitaph(2).message()), "death.fell.assist", "The epitaph still tells the whole death");
                test.assertValueEqual(arg(f.epitaph(2).message(), 1).getString(), monster(EntityTypes.SKELETON, f.owner), "and who was behind it");
                test.assertTrue(DeathNarration.epitaph(hidden).isEmpty(), "Taken as well");

                f.owner.hurtServer(f.level, f.level.damageSources().playerAttack(f.players.get(3)), 1000);
                test.assertValueEqual(key(f.epitaph(0).message()), "death.attack.player", "A monster's death is told the same way");
                test.assertTrue(DeathNarration.epitaph(f.owner).isEmpty(), "and taken, though no head comes of it");
            } finally { rules.set(GameRules.SHOW_DEATH_MESSAGES, shown, f.level.getServer()); }
            test.succeed();
        });
    }

    /** Reading the epitaph of a hidden message never asks the ledger again: a second asking would find the debt settled. */
    @GameTest(maxTicks = 200)
    public void aHiddenRevengeSpendsItsDebtOnce(GameTestHelper test) {
        if (dev.rushorrot.RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var f = new Fixture(test, MonsterRole.ZOMBIE, 2);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            var server = f.level.getServer();
            var rules = f.level.getGameRules();
            boolean shown = rules.get(GameRules.SHOW_DEATH_MESSAGES);
            try (var ignored = f.installCombat()) {
                DeathNarration.configure(server, new DeathNarration.Access() {
                    public Optional<RoundSnapshot> snapshot() { return Optional.of(f.snapshot()); }
                    public boolean formalLevel(ServerLevel level) { return level == f.level; }
                });
                var victim = f.players.get(1);
                // Books the debt alone, without a body dying: the owner's last human death was the victim's doing.
                var monster = f.participants.get(f.owner.getUUID());
                f.participants.put(monster.id(), Participant.of(monster.id(), monster.name(), d -> {
                    d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                    d.monsterDeploymentSequence = 1;
                }));
                DeathNarration.dying(f.owner, f.level.damageSources().playerAttack(victim));
                DeathNarration.died(f.owner);
                f.participants.put(monster.id(), monster);

                rules.set(GameRules.SHOW_DEATH_MESSAGES, false, server);
                MonsterRoles.select(f.owner, "zombie");
                var blow = f.level.damageSources().mobAttack(MonsterRoles.nativeModel(f.owner));
                victim.hurtServer(f.level, blow, 1000);
                test.assertTrue(f.epitaph(1).avenged(), "The death settles the debt");
                test.assertValueEqual(f.epitaph(1).message().getString(), monster(EntityTypes.ZOMBIE, f.owner) + "终于杀死了"
                        + victim.getName().getString() + "：“这次我要夺回失去的一切！”", "The epitaph tells the revenge");

                DeathNarration.dying(victim, blow);
                DeathNarration.narrated(victim, blow);
                DeathNarration.died(victim);
                test.assertFalse(DeathNarration.takeEpitaph(victim).orElseThrow().avenged(), "The debt is spent: the next death is no revenge");
            } finally {
                DeathNarration.unconfigure(server);
                rules.set(GameRules.SHOW_DEATH_MESSAGES, shown, server);
            }
            test.succeed();
        });
    }

    /** docs/plan/女巫药水与药水盲盒.md §5–6: what a monster's potions leave where it fell is its own doing, and named so. */
    @GameTest(maxTicks = 200)
    public void whatAMonstersPotionsLeaveBehindIsItsOwnDoing(GameTestHelper test) {
        var f = new Fixture(test, MonsterRole.ZOMBIE, 3);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            try (var ignored = f.installCombat()) {
                MonsterRoles.select(f.owner, "zombie");
                var zombie = monster(EntityTypes.ZOMBIE, f.owner);
                var thrown = f.players.get(1);
                thrown.teleportTo(f.center.x + 2, f.center.y, f.center.z);
                // Within the gust's reach but behind a wall: vanilla never throws it, so it is never the monster's.
                var sheltered = f.players.get(2);
                for (int dz = -8; dz <= 8; dz++) for (int y = 0; y < 5; y++)
                    f.level.setBlockAndUpdate(BlockPos.containing(f.center).offset(4, y, dz), Blocks.STONE.defaultBlockState());
                sheltered.teleportTo(f.center.x + 5.5, f.center.y, f.center.z);
                for (var effect : List.of(net.minecraft.world.effect.MobEffects.OOZING, net.minecraft.world.effect.MobEffects.WEAVING,
                        net.minecraft.world.effect.MobEffects.WIND_CHARGED))
                    // As a blind box gives them: lasting until death (docs/plan/女巫药水与药水盲盒.md 9.3).
                    f.owner.addEffect(new net.minecraft.world.effect.MobEffectInstance(effect,
                            net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION, 0));
                f.owner.hurtServer(f.level, f.level.damageSources().playerAttack(f.players.get(2)), 1000);
                test.assertFalse(f.owner.isAlive(), "The monster falls");
                var slimes = f.level.getEntitiesOfClass(net.minecraft.world.entity.monster.cubemob.Slime.class,
                        f.owner.getBoundingBox().inflate(4));
                test.assertValueEqual(slimes.size(), 2, "Oozing leaves its two native slimes");
                test.assertTrue(slimes.stream().allMatch(slime -> f.owner.getUUID().equals(dev.rushorrot.monster.MonsterLegacy.owner(slime))),
                        "The slimes act for the monster that left them");
                boolean webs = false;
                for (var pos : BlockPos.betweenClosed(BlockPos.containing(f.center).offset(-2, -1, -2), BlockPos.containing(f.center).offset(2, 2, 2)))
                    webs |= f.level.getBlockState(pos).is(Blocks.COBWEB);
                test.assertTrue(webs, "Weaving leaves its cobwebs where the monster fell");
                test.assertFalse(f.owner.hasEffect(net.minecraft.world.effect.MobEffects.OOZING), "Death effects happen once");

                test.assertTrue(CombatRuntime.peekKillCredit(f.level, sheltered, f.level.damageSources().fall()).isEmpty(),
                        "A human the gust never moved owes it nothing");
                test.assertTrue(CombatRuntime.peekKillCredit(f.level, thrown, f.level.damageSources().fall()).isPresent(),
                        "The human it threw would be its kill");
                thrown.fallDistance = 20;
                thrown.hurtServer(f.level, f.level.damageSources().fall(), 1000);
                var message = f.death(1);
                test.assertValueEqual(key(message), "death.fell.assist", "A fall after the gust keeps vanilla's assisted wording");
                test.assertValueEqual(arg(message, 1).getString(), zombie, "The gust is the monster's push");

                var slain = f.players.get(2);
                slain.hurtServer(f.level, f.level.damageSources().mobAttack(slimes.getFirst()), 1000);
                message = f.death(2);
                test.assertValueEqual(key(message), "death.attack.mob", "The vanilla mob sentence is kept");
                test.assertValueEqual(arg(message, 1).getString(), f.owner.getName().getString() + "留下的"
                        + EntityTypes.SLIME.getDescription().getString(), "A slime of oozing is named after its monster");

                // The owner deploys again: what its last body left no longer counts for it, nor bears its name.
                var slime = slimes.getLast();
                var origin = CombatRuntime.originOf(slime);
                test.assertTrue(dev.rushorrot.monster.MonsterLegacy.standing(f.level.getServer(), origin).isPresent(), "Still the owner's");
                var p = f.participants.get(f.owner.getUUID());
                f.participants.put(p.id(), TestParticipants.inRole(p.role(), r -> Participant.of(p.id(), p.name(), d -> {
                    d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                    d.monsterRole = p.monsterRole(); d.monsterDeploymentSequence = p.monsterDeploymentSequence() + 1;
                })));
                test.assertTrue(dev.rushorrot.monster.MonsterLegacy.standing(f.level.getServer(), origin).isEmpty(),
                        "A slime left by an earlier sortie lapses once its owner deploys again");
                test.assertTrue(dev.rushorrot.monster.MonsterLegacy.standingOwner(slime) == null, "It is a plain slime again");
            }
            test.succeed();
        });
    }

    /** A poisoned creeper's blast leaves the poison in its cloud; every later tick of it is the creeper's, and it is told. */
    @GameTest(maxTicks = 300)
    public void aCreepersPoisonCloudKeepsHurtingOnItsBehalf(GameTestHelper test) {
        var f = new Fixture(test, MonsterRole.CREEPER, 2);
        TestTeardown.atEnd(test, f::close);
        test.runAfterDelay(80, () -> {
            // The cloud keeps ticking until the second check, so the round's combat stays bound until the test ends.
            f.holdCombat(test);
            MonsterRoles.select(f.owner, "creeper");
            f.owner.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.POISON, 900));
            var victim = f.players.get(1);
            victim.teleportTo(f.center.x, f.center.y, f.center.z + 1.5);
            MonsterCreeper.use(f.owner, InteractionHand.MAIN_HAND);
            for (int tick = 0; tick < 30 && f.owner.isAlive(); tick++) MonsterCreeper.tick(f.owner);
            test.assertFalse(f.owner.isAlive(), "The creeper blew up");
        });
        test.runAfterDelay(160, () -> {
            var victim = f.players.get(1);
            test.assertTrue(victim.hasEffect(net.minecraft.world.effect.MobEffects.POISON), "The cloud hands the creeper's poison on");
            var told = f.clients.get(0).packets(net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket.class).stream()
                    .map(packet -> packet.text().getString()).toList();
            test.assertTrue(told.contains("你留下的药水云伤到了 " + victim.getName().getString()),
                    "A poison tick of the cloud is the creeper's hit, and the creeper is told: " + told);
            test.succeed();
        });
    }

    private static String monster(EntityType<?> type, ServerPlayer owner) {
        return "化身" + type.getDescription().getString() + "的" + owner.getName().getString();
    }
    private static String key(Component message) { return ((TranslatableContents) message.getContents()).getKey(); }
    private static Component arg(Component message, int index) {
        return (Component) ((TranslatableContents) message.getContents()).getArgs()[index];
    }

    private static final class Fixture {
        /** Room around the box for what the tests spawn or throw (clouds, drops, a zombie, a player knocked back). */
        static final int CLEARANCE = 24;
        final ServerLevel level;
        final Vec3 center;
        final List<ServerPlayer> players = new ArrayList<>();
        final List<TestClient> clients = new ArrayList<>();
        final TestArenas.Arena arena;
        final Map<UUID, Participant> participants = new HashMap<>();
        final ServerPlayer owner;
        final UUID round = UUID.randomUUID();

        Fixture(GameTestHelper test, MonsterRole role, int count) {
            // Players stand 24 blocks apart along +x on a smooth stone floor at y = 149. Other arenas' boxes stay
            // CLEARANCE away, and the arena's own sweep at the end of the test stops short of other live arenas' zones,
            // so one test ending never discards another's entities, such as a lingering cloud still handing out its poison.
            level = test.getLevel();
            arena = TestArenas.claim(test, TestArenas.Arena.Spec.box(-10, count * 24, -10, 10).clearance(CLEARANCE));
            center = arena.center();
            for (int index = 0; index < count; index++) {
                var profile = new GameProfile(UUID.randomUUID(), "HRDeath" + arena.id() + "_" + index);
                var client = new TestClient(level.getServer(), profile); clients.add(client);
                var player = client.place(level);
                player.teleportTo(center.x + index * 24, center.y, center.z);
                player.setGameMode(GameType.SURVIVAL); client.acknowledge();
                if (index > 0) { player.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100); player.setHealth(100); }
                players.add(player);
                participants.put(player.getUUID(), TestParticipants.inRole(index == 0 ? ParticipantRole.MONSTER_DEPLOYED : ParticipantRole.HUMAN_ACTIVE,
                        r -> Participant.of(player.getUUID(), profile.name(), d -> {
                            d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; d.monsterRole = role;
                            d.monsterDeploymentSequence = 1;
                        })));
            }
            owner = players.getFirst();
        }

        RoundSnapshot snapshot() {
            return new RoundSnapshot(round, 1, 42, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                    participants, false, false, null);
        }

        DeathNarration.Epitaph epitaph(int index) {
            var epitaph = EPITAPHS.get(players.get(index).getUUID());
            if (epitaph == null) throw new IllegalStateException("No epitaph for player " + index);
            return epitaph;
        }

        /** The round's combat, for the callback that opens it. */
        MonsterCombatRuntime.Scope installCombat() {
            var combat = formalRound();
            var evidence = evidence();
            return () -> { evidence.close(); combat.close(); };
        }

        /** {@link #installCombat}, kept across ticks until {@code test} ends. */
        void holdCombat(GameTestHelper test) {
            TestTeardown.atEnd(test, formalRound()::close);
            RuntimeFixtures.hold(test, evidence());
        }

        private MonsterCombatRuntime.Scope formalRound() {
            return RuntimeFixtures.monsterCombat(level.getServer(), new MonsterCombatRuntime.Access() {
                public Optional<RoundSnapshot> snapshot() { return Optional.of(Fixture.this.snapshot()); }
                public boolean competitionLocked() { return false; }
                public boolean formalLevel(ServerLevel candidate) { return candidate == level; }
            });
        }

        private CombatRuntime.Scope evidence() {
            return RuntimeFixtures.combat(level.getServer(), new CombatRuntime.RoundAccess() {
                public Optional<UUID> roundOf(ServerLevel candidate) { return candidate == level ? Optional.of(round) : Optional.empty(); }
                public Optional<CombatActor> actor(UUID roundId, UUID id) { return Optional.ofNullable(participants.get(id))
                        .map(p -> new CombatActor(p.id(), p.role(), p.lifeSequence(), p.monsterDeploymentSequence())); }
            }, event -> {});
        }

        /** A melee credit of the deployed owner in this round. */
        dev.rushorrot.core.combat.CombatOrigin monsterHit() {
            var p = participants.get(owner.getUUID());
            return new dev.rushorrot.core.combat.CombatOrigin(round, UUID.randomUUID(),
                    new CombatActor(p.id(), p.role(), p.lifeSequence(), p.monsterDeploymentSequence()),
                    dev.rushorrot.core.api.DamagePort.AttackKind.MELEE, Optional.empty(), List.of());
        }

        /** The death message the native death screen of {@code index} received last. */
        Component death(int index) {
            var deaths = clients.get(index).packets(ClientboundPlayerCombatKillPacket.class);
            if (deaths.isEmpty()) throw new IllegalStateException("No death message for player " + index);
            return deaths.getLast().message();
        }

        List<Component> chatComponents(int index) {
            return clients.get(index).packets(ClientboundSystemChatPacket.class).stream()
                    .filter(packet -> !packet.overlay()).map(ClientboundSystemChatPacket::content).toList();
        }

        List<String> chat(int index) {
            return clients.get(index).packets(ClientboundSystemChatPacket.class).stream()
                    .filter(packet -> !packet.overlay()).map(packet -> packet.content().getString()).toList();
        }

        void close() {
            for (var client : clients) { var player = client.player(); if (player != null) MonsterRoles.clear(player); client.close(); }
            // The arena sweeps what the test left (clouds, drops, the zombie) and releases its chunks when the test ends.
        }
    }
}
