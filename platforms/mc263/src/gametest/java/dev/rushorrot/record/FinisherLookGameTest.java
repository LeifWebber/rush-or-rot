package dev.rushorrot.record;

import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.record.FinisherLook;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantments;

/** What a winner's record remembers of the final blow: the gear worn and the item the blow came from, by look alone. */
public final class FinisherLookGameTest {
    @GameTest
    public void aLookKeepsAppearanceAndNameOnly(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var sword = enchantedSword(registries, "屠龙刀");
        sword.setDamageValue(300);
        sword.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("secret"))));
        var text = ItemLooks.encode(ItemLooks.named(sword), registries);
        var read = ItemLooks.decode(text, registries);
        test.assertTrue(read.is(Items.DIAMOND_SWORD), "The item itself");
        test.assertValueEqual(read.getHoverName().getString(), "屠龙刀", "Its name");
        test.assertValueEqual(read.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE), Boolean.TRUE, "Enchantments become a glint");
        test.assertTrue(read.getEnchantments().isEmpty(), "Which enchantments stays with the owner");
        test.assertValueEqual(read.getDamageValue(), 0, "Wear is not kept");
        // Every item carries an empty LORE by default (DataComponents.COMMON_ITEM_COMPONENTS), so "kept" means lines.
        test.assertTrue(read.get(DataComponents.LORE).lines().isEmpty(), "Nor a description");
        test.assertTrue(ItemStack.isSameItemSameComponents(ItemLooks.named(sword), read), "The text reads back whole");
        test.assertFalse(ItemLooks.display(sword).has(DataComponents.CUSTOM_NAME), "The camp's display copy carries no name");

        var helmet = new ItemStack(Items.LEATHER_HELMET);
        helmet.set(DataComponents.DYED_COLOR, new DyedItemColor(0x3366CC));
        var dyed = ItemLooks.decode(ItemLooks.encode(ItemLooks.named(helmet), registries), registries);
        test.assertValueEqual(dyed.get(DataComponents.DYED_COLOR).rgb(), 0x3366CC, "Dye survives");
        test.assertFalse(dyed.has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE), "Nothing enchanted, no glint");

        test.assertTrue(ItemLooks.encode(ItemStack.EMPTY, registries) == null, "An empty slot is null");
        for (var broken : new String[]{null, "", "not json {", "[]", "{\"id\":\"minecraft:no_such_item\"}", "{\"id\":5}"}) {
            test.assertTrue(ItemLooks.decode(broken, registries).isEmpty(), "Unreadable text is nothing: " + broken);
        }
        test.succeed();
    }

    @GameTest
    public void theKillItemFollowsTheBlow(GameTestHelper test) {
        var level = test.getLevel(); var server = level.getServer(); var player = TestClient.mockPlayer(test);
        var registries = level.registryAccess();
        var round = UUID.randomUUID();
        var events = new ArrayList<CombatEvent>();
        var looks = new ArrayList<Optional<FinisherLook>>();
        var access = new CombatRuntime.RoundAccess() {
            @Override public Optional<UUID> roundOf(ServerLevel any) { return Optional.of(round); }
            @Override public Optional<CombatActor> actor(UUID id, UUID playerId) {
                return playerId.equals(player.getUUID()) ? Optional.of(new CombatActor(playerId, ParticipantRole.HUMAN_ACTIVE, 1, 0)) : Optional.empty();
            }
        };
        try (var fixture = RuntimeFixtures.combatBlows(server, access, (event, blow) -> {
            events.add(event);
            looks.add(Optional.ofNullable(FinisherLooks.capture(server, event, blow)));
        })) {
            var helmet = new ItemStack(Items.LEATHER_HELMET);
            helmet.set(DataComponents.DYED_COLOR, new DyedItemColor(0x3366CC));
            player.setItemSlot(EquipmentSlot.HEAD, helmet);
            player.setItemSlot(EquipmentSlot.MAINHAND, enchantedSword(registries, "屠龙刀"));
            hit(level, level.damageSources().playerAttack(player));
            var melee = looks.getLast().orElseThrow();
            test.assertValueEqual(melee.playerId(), player.getUUID(), "The look is the attacker's");
            var gear = melee.equipment().stream().map(item -> ItemLooks.decode(item, registries)).toList();
            test.assertTrue(gear.get(0).is(Items.LEATHER_HELMET) && gear.get(0).get(DataComponents.DYED_COLOR).rgb() == 0x3366CC, "The worn helmet, dyed");
            test.assertTrue(melee.equipment().get(1) == null && melee.equipment().get(2) == null && melee.equipment().get(3) == null
                    && melee.equipment().get(5) == null, "Empty slots are null");
            test.assertTrue(gear.get(4).is(Items.DIAMOND_SWORD) && gear.get(4).getHoverName().getString().equals("屠龙刀"), "The main hand, named");
            var meleeItem = ItemLooks.decode(melee.killItem(), registries);
            test.assertTrue(meleeItem.is(Items.DIAMOND_SWORD) && meleeItem.getHoverName().getString().equals("屠龙刀")
                    && Boolean.TRUE.equals(meleeItem.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)) && meleeItem.getEnchantments().isEmpty(),
                    "A melee blow is the main hand's, by look");

            var bow = new ItemStack(Items.BOW);
            bow.set(DataComponents.CUSTOM_NAME, Component.literal("长弓"));
            var arrow = new Arrow(level, player, new ItemStack(Items.ARROW), bow);
            hit(level, level.damageSources().arrow(arrow, player));
            var shot = ItemLooks.decode(looks.getLast().orElseThrow().killItem(), registries);
            test.assertTrue(shot.is(Items.BOW) && shot.getHoverName().getString().equals("长弓"), "An arrow is the bow's that fired it: " + shot);

            var trident = new ThrownTrident(level, player, new ItemStack(Items.TRIDENT));
            hit(level, level.damageSources().trident(trident, player));
            test.assertTrue(ItemLooks.decode(looks.getLast().orElseThrow().killItem(), registries).is(Items.TRIDENT), "A thrown trident is itself");

            var crystal = new EndCrystal(EntityTypes.END_CRYSTAL, level);
            CombatRuntime.crystalTriggered(level, crystal, level.damageSources().playerAttack(player));
            // What EnderDragon#onCrystalDestroyed deals when a healing crystal goes off, without the blast reaching the player.
            hit(level, level.damageSources().explosion(crystal, player));
            test.assertValueEqual(events.getLast().origin().orElseThrow().kind(), dev.rushorrot.core.api.DamagePort.AttackKind.END_CRYSTAL, "A crystal blow");
            test.assertTrue(ItemLooks.decode(looks.getLast().orElseThrow().killItem(), registries).is(Items.END_CRYSTAL),
                    "A crystal blast is the crystal's, not the sword's");

            hit(level, level.damageSources().explosion(null, null));
            test.assertTrue(looks.getLast().isEmpty(), "An unattributed blow has no finisher");

            var late = new Arrow(level, player, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
            server.getPlayerList().remove(player);
            player.remove(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            hit(level, level.damageSources().arrow(late, late.getOwner()));
            test.assertValueEqual(events.getLast().attribution(), CombatEvent.Attribution.HUMAN, "The archer's arrow is still a human blow");
            test.assertTrue(looks.getLast().isEmpty(), "An archer who has left is not there to be looked at");
        } finally { server.getPlayerList().remove(player); }
        test.succeed();
    }

    /**
     * Hits a fresh native dragon's head, so that no earlier hit's invulnerability swallows this one.
     */
    private static void hit(ServerLevel level, net.minecraft.world.damagesource.DamageSource source) {
        var dragon = new EnderDragon(EntityTypes.ENDER_DRAGON, level);
        dragon.getPhaseManager().setPhase(EnderDragonPhase.HOLDING_PATTERN);
        dragon.hurt(level, dragon.head, source, 4);
    }

    private static ItemStack enchantedSword(HolderLookup.Provider registries, String name) {
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(registries.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), 5);
        sword.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        return sword;
    }
}
