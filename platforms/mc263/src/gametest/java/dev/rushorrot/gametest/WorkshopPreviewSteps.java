package dev.rushorrot.gametest;

import static dev.rushorrot.gametest.WorkshopGameTest.enter;
import static dev.rushorrot.gametest.WorkshopGameTest.op;
import static dev.rushorrot.gametest.WorkshopGameTest.workshop;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.core.lobby.workshop.CreditsEdit;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.pack.StandData;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.ProfileLookup;
import dev.rushorrot.record.ItemLooks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The person stand previews in a draft (design 自定义假人 6), appended to {@link WorkshopGameTest}'s sequence after
 * {@link WorkshopFigureSteps}: A, building in draft1, comes close to a custom figure's marker and is sent the statue it
 * will become, dressed and posed as the marker says, with the marker's icon hidden; a change to the marker rebuilds it;
 * a right click on it is one on the marker, an old preview's ID does nothing, and a left click breaks the marker and the
 * preview goes. Credit stands show whoever the credits put on them and nothing where they stay empty, following an
 * edit of the credits; the mod author's always shows. Walking off and leaving the draft take the previews down.
 */
final class WorkshopPreviewSteps {
    /** WorkshopFigureSteps' floor in draft1. */
    private static final BlockPos SITE = new BlockPos(-30, 100, 30);
    private static final String FRIEND = "PreviewFriend";
    private static final String ADDED = "预览新作者";

    private static final class State {
        ArmorStand figure, modAuthor;
        final List<ArmorStand> authors = new ArrayList<>();
        int from, figureId, oldFigureId, authorsCredited;
        List<Integer> shown = List.of();
    }

    private WorkshopPreviewSteps() {}

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        TestTeardown.atEnd(test, () -> ProfileLookup.override(null));
        sequence.thenExecute(() -> {
                    // A Mojang that knows nobody: saving a figure's settings asks nobody real.
                    ProfileLookup.override(new ProfileLookup.Resolver(name -> Optional.empty(), id -> Optional.empty()));
                    op(f, f.a, PermissionLevel.OWNERS);
                    f.place(f.a, Landing.CENTRAL);
                })
                .thenWaitUntil(() -> f.await(!f.ready(f.a) && f.idle(), "A stands in camp, not prepared"))
                .thenExecute(() -> {
                    enter(test, f, "draft1");
                    var level = draft(f);
                    for (int cx = -3; cx <= 3; cx++) for (int cz = -3; cz <= 3; cz++) level.setChunkForced(cx, cz, true);
                    teleport(f, SITE.getX() + 40.5, SITE.getY(), SITE.getZ() + .5);
                })
                .thenWaitUntil(() -> f.await(loaded(draft(f), SITE) && loaded(draft(f), SITE.offset(40, 0, 0)), "The preview site is loaded"))
                .thenExecute(() -> {
                    var level = draft(f);
                    // What the figure steps left behind would be previewed as well.
                    for (var old : level.getEntitiesOfClass(ArmorStand.class, new AABB(SITE).inflate(48), MarkerStands::is)) old.discard();
                    var registries = level.registryAccess();
                    s.figure = MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.FIGURE_SLOT, Binding.POINT), SITE.getX() + .5, SITE.getY(), SITE.getZ() + .5, 0);
                    var style = StandStyle.DEFAULT.withPose(StandPose.CROUCHING).withSlot(StandStyle.HEAD, ItemLooks.encode(new ItemStack(Items.DIAMOND_HELMET), registries));
                    StandData.NONE.withWho(new Credit("小叶", FRIEND, null, null)).withStyle(style).writeTo(s.figure);
                    check(test, previews(f).isEmpty(), "Nothing is previewed from 40 blocks away: " + previews(f));
                    s.from = f.a.client.packets().size();
                    teleport(f, SITE.getX() + .5, SITE.getY(), SITE.getZ() + 3.5);
                })
                .thenWaitUntil(() -> f.await(previews(f).size() == 1, "Close by, the figure is previewed: " + previews(f)))
                .thenExecute(() -> {
                    s.figureId = previews(f).getFirst();
                    var spawn = spawn(f, s.from, s.figureId);
                    check(test, spawn.getType() == EntityTypes.MANNEQUIN, "The preview is a mannequin: " + spawn.getType());
                    check(test, Math.abs(spawn.getX() - s.figure.getX()) < .01 && Math.abs(spawn.getY() - s.figure.getY()) < .01
                            && Math.abs(spawn.getZ() - s.figure.getZ()) < .01, "…standing on its marker");
                    check(test, draft(f).getEntity(s.figureId) == null, "…never in the draft's world");
                    check(test, data(f, s.from, s.figureId).contains(Pose.CROUCHING), "…crouching as its style says");
                    var profile = data(f, s.from, s.figureId).stream().filter(v -> v instanceof ResolvableProfile).map(ResolvableProfile.class::cast).findFirst();
                    check(test, profile.filter(p -> p instanceof ResolvableProfile.Dynamic).flatMap(ResolvableProfile::name).equals(Optional.of(FRIEND)),
                            "…its player's name for the client to resolve, nothing else known of them: " + profile);
                    var worn = worn(f, s.from, s.figureId);
                    check(test, worn.getOrDefault(EquipmentSlot.HEAD, ItemStack.EMPTY).is(Items.DIAMOND_HELMET), "…wearing the marker's helmet: " + worn);
                    check(test, hidden(f, s.from, s.figure), "The marker's icon is hidden from the builder: " + trace(f, s.from, s.figure.getId()));
                    check(test, s.figure.getItemBySlot(EquipmentSlot.HEAD).is(Items.CARVED_PUMPKIN), "…on their client only");
                    // A change of style: rebuilt standing, with a chestplate.
                    var data = StandData.of(s.figure);
                    var registries = draft(f).registryAccess();
                    data.withStyle(data.style().withPose(StandPose.STANDING).withSlot(StandStyle.CHEST, ItemLooks.encode(new ItemStack(Items.IRON_CHESTPLATE), registries)))
                            .writeTo(s.figure);
                    s.from = f.a.client.packets().size();
                })
                .thenWaitUntil(() -> f.await(previews(f).size() == 1 && previews(f).getFirst() != s.figureId, "The changed figure is rebuilt: " + previews(f)))
                .thenExecute(() -> {
                    s.oldFigureId = s.figureId;
                    s.figureId = previews(f).getFirst();
                    check(test, removed(f, s.from).contains(s.oldFigureId), "The old preview is removed");
                    spawn(f, s.from, s.figureId);
                    check(test, !data(f, s.from, s.figureId).contains(Pose.CROUCHING), "The new one stands");
                    var worn = worn(f, s.from, s.figureId);
                    check(test, worn.getOrDefault(EquipmentSlot.HEAD, ItemStack.EMPTY).is(Items.DIAMOND_HELMET)
                            && worn.getOrDefault(EquipmentSlot.CHEST, ItemStack.EMPTY).is(Items.IRON_CHESTPLATE), "…in the helmet and the chestplate: " + worn);
                    check(test, hidden(f, s.from, s.figure), "…and the icon is hidden again");
                    // The old preview's ID is nobody's now: a click on it does nothing.
                    int dialogs = f.a.client.packets(ClientboundShowDialogPacket.class).size(), chat = chat(f).size();
                    f.a.player.setShiftKeyDown(true);
                    interact(f, s.oldFigureId);
                    f.a.player.setShiftKeyDown(false);
                    interact(f, s.oldFigureId);
                    check(test, f.a.client.packets(ClientboundShowDialogPacket.class).size() == dialogs && chat(f).size() == chat,
                            "A click on a preview that is gone does nothing");
                    // A right click on the preview is one on its marker: a plain one describes it, a sneaking one opens its settings.
                    interact(f, s.figureId);
                    check(test, chat(f).subList(chat, chat(f).size()).stream().anyMatch(line -> line.contains("站谁：小叶（@" + FRIEND + "）")),
                            "A plain click describes the figure: " + chat(f).subList(chat, chat(f).size()));
                    f.a.player.setShiftKeyDown(true);
                    interact(f, s.figureId);
                    f.a.player.setShiftKeyDown(false);
                    check(test, InfoDialogs.page(f.a).startsWith("自定义假人设置"), "A sneaking click opens the figure's settings: " + InfoDialogs.page(f.a));
                    InfoDialogs.press(test, f.a, "保存", Map.of());
                    check(test, InfoDialogs.showing(f.a).isEmpty(), "Saved and closed");
                    // Credit stands: one more author stand than the credits have authors, and the mod author's.
                    var credits = workshop(f).draft("draft1").orElseThrow().credited();
                    s.authorsCredited = credits.authors().size();
                    check(test, s.authorsCredited >= 1, "Draft1 credits an author: " + credits);
                    var level = draft(f);
                    for (int i = 0; i <= s.authorsCredited; i++)
                        s.authors.add(MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.AUTHOR_SLOT, Binding.POINT), SITE.getX() - 2.5 + i, SITE.getY(), SITE.getZ() - 1.5, 0));
                    s.modAuthor = MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.MOD_AUTHOR_SLOT, Binding.POINT), SITE.getX() + 2.5, SITE.getY(), SITE.getZ() + .5, 0);
                    s.from = f.a.client.packets().size();
                })
                .thenWaitUntil(() -> f.await(previews(f).size() == 2 + s.authorsCredited, "The figure, every credited author and the mod author are previewed: " + previews(f)))
                .thenIdle(25)
                .thenExecute(() -> {
                    check(test, previews(f).size() == 2 + s.authorsCredited, "The author stand the credits leave empty shows nobody: " + previews(f));
                    check(test, s.authors.stream().filter(m -> hidden(f, s.from, m)).count() == s.authorsCredited, "Only the filled author stands lose their icon");
                    var name = workshop(f).draft("draft1").orElseThrow().name();
                    var books = previews(f).stream().map(id -> worn(f, s.from, id).getOrDefault(EquipmentSlot.MAINHAND, ItemStack.EMPTY))
                            .filter(stack -> stack.is(Items.WRITTEN_BOOK)).map(stack -> stack.get(DataComponents.WRITTEN_BOOK_CONTENT).title().raw()).toList();
                    check(test, books.stream().filter(name::equals).count() == s.authorsCredited, "Each author holds a book titled " + name + ": " + books);
                    check(test, books.contains("怪猎速通"), "…and the mod author the mod's: " + books);
                    // One more author: the empty stand fills.
                    test.assertTrue(workshop(f).editCredits(f.a.player, "draft1", c -> CreditsEdit.add(c, ADDED, "", true)).isEmpty(), "An author is added");
                })
                .thenWaitUntil(() -> f.await(previews(f).size() == 3 + s.authorsCredited, "The empty author stand fills: " + previews(f)))
                .thenExecute(() -> {
                    check(test, s.authors.stream().allMatch(m -> hidden(f, s.from, m)), "Every author stand is previewed now");
                    // A left click on the figure's preview breaks its marker, as one on the marker would.
                    f.a.player.getInventory().setSelectedSlot(1);
                    f.a.player.connection.handleAttack(new ServerboundAttackPacket(s.figureId));
                    check(test, s.figure.isRemoved(), "Hitting the preview breaks the figure's marker");
                    s.from = f.a.client.packets().size();
                })
                .thenWaitUntil(() -> f.await(!previews(f).contains(s.figureId), "The broken marker's preview goes: " + previews(f)))
                .thenExecute(() -> {
                    check(test, removed(f, s.from).contains(s.figureId), "…from the client too");
                    s.shown = previews(f);
                    check(test, s.shown.size() == 2 + s.authorsCredited, "The others stay: " + previews(f));
                    s.from = f.a.client.packets().size();
                    teleport(f, SITE.getX() + 40.5, SITE.getY(), SITE.getZ() + .5);
                })
                .thenWaitUntil(() -> f.await(previews(f).isEmpty(), "Walking off takes every preview down: " + previews(f)))
                .thenExecute(() -> {
                    check(test, removed(f, s.from).containsAll(s.shown), "…from the client: " + removed(f, s.from));
                    check(test, restored(f, s.from, s.modAuthor, Items.ENCHANTED_BOOK), "The markers get their icons back");
                    teleport(f, SITE.getX() + .5, SITE.getY(), SITE.getZ() + 3.5);
                })
                .thenWaitUntil(() -> f.await(previews(f).size() == s.shown.size(), "Back close by, the previews are back: " + previews(f)))
                .thenExecute(() -> {
                    workshop(f).leave(f.a.player, null);
                    check(test, !PlayerProfiles.building(f.a.player), "A leaves the draft");
                })
                .thenWaitUntil(() -> f.await(previews(f).isEmpty(), "Leaving the draft takes every preview down"))
                .thenExecute(() -> {
                    var credits = workshop(f).draft("draft1").orElseThrow().credited();
                    var added = credits.authors().stream().filter(c -> c.name().equals(ADDED)).findFirst().orElseThrow();
                    test.assertTrue(workshop(f).editCredits(f.a.player, "draft1", c -> CreditsEdit.remove(c, added)).isEmpty(), "The added author goes again");
                    for (var marker : s.authors) marker.discard();
                    s.modAuthor.discard();
                    for (int cx = -3; cx <= 3; cx++) for (int cz = -3; cz <= 3; cz++) draft(f).setChunkForced(cx, cz, false);
                    ProfileLookup.override(null);
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                });
    }

    private static List<Integer> previews(HumanEntryGameTest.Fixture f) { return workshop(f).standPreviews(f.a.player); }

    private static List<Packet<?>> since(HumanEntryGameTest.Fixture f, int from) {
        var packets = f.a.client.packets();
        return packets.subList(Math.min(from, packets.size()), packets.size());
    }

    private static ClientboundAddEntityPacket spawn(HumanEntryGameTest.Fixture f, int from, int id) {
        return since(f, from).stream().filter(p -> p instanceof ClientboundAddEntityPacket add && add.getId() == id).map(ClientboundAddEntityPacket.class::cast)
                .reduce((x, y) -> y).orElseThrow(() -> new AssertionError("No spawn packet for preview " + id));
    }

    private static List<Object> data(HumanEntryGameTest.Fixture f, int from, int id) {
        return since(f, from).stream().filter(p -> p instanceof ClientboundSetEntityDataPacket d && d.id() == id)
                .flatMap(p -> ((ClientboundSetEntityDataPacket) p).packedItems().stream()).<Object>map(SynchedEntityData.DataValue::value).toList();
    }

    /** What entity {@code id} was last sent to wear in each slot since packet {@code from}. */
    private static Map<EquipmentSlot, ItemStack> worn(HumanEntryGameTest.Fixture f, int from, int id) {
        var worn = new HashMap<EquipmentSlot, ItemStack>();
        since(f, from).stream().filter(p -> p instanceof ClientboundSetEquipmentPacket e && e.getEntity() == id)
                .forEach(p -> ((ClientboundSetEquipmentPacket) p).getSlots().forEach(pair -> worn.put(pair.getFirst(), pair.getSecond())));
        return worn;
    }

    /** Whether the client was told since packet {@code from} that {@code marker} wears nothing on its head. */
    private static boolean hidden(HumanEntryGameTest.Fixture f, int from, ArmorStand marker) {
        var head = worn(f, from, marker.getId()).get(EquipmentSlot.HEAD);
        return head != null && head.isEmpty();
    }

    /** Whether the client was given {@code marker}'s icon {@code icon} back since packet {@code from}. */
    private static boolean restored(HumanEntryGameTest.Fixture f, int from, ArmorStand marker, net.minecraft.world.item.Item icon) {
        var head = worn(f, from, marker.getId()).get(EquipmentSlot.HEAD);
        return head != null && head.is(icon);
    }

    /** Every equipment packet for entity {@code id} since packet {@code from}, and where it came in the stream. */
    private static List<String> trace(HumanEntryGameTest.Fixture f, int from, int id) {
        var out = new ArrayList<String>();
        var packets = since(f, from);
        for (int i = 0; i < packets.size(); i++)
            if (packets.get(i) instanceof ClientboundSetEquipmentPacket e && e.getEntity() == id) out.add(i + ":" + e.getSlots());
            else if (packets.get(i) instanceof ClientboundAddEntityPacket add && add.getId() == id) out.add(i + ":added");
        return out;
    }

    private static List<Integer> removed(HumanEntryGameTest.Fixture f, int from) {
        return since(f, from).stream().filter(p -> p instanceof ClientboundRemoveEntitiesPacket).flatMap(p -> ((ClientboundRemoveEntitiesPacket) p).entityIds().stream()).map(Integer.class::cast).toList();
    }

    private static List<String> chat(HumanEntryGameTest.Fixture f) {
        return f.a.client.packets(ClientboundSystemChatPacket.class).stream().map(p -> p.content().getString()).toList();
    }

    private static ServerLevel draft(HumanEntryGameTest.Fixture f) { return workshop(f).level("draft1").orElseThrow(); }

    private static boolean loaded(ServerLevel level, BlockPos at) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            var chunk = new net.minecraft.world.level.ChunkPos((at.getX() >> 4) + dx, (at.getZ() >> 4) + dz);
            if (!level.areEntitiesLoaded(chunk.pack())) return false;
        }
        return true;
    }

    private static void teleport(HumanEntryGameTest.Fixture f, double x, double y, double z) {
        f.a.player.teleportTo((ServerLevel) f.a.player.level(), x, y, z, Set.of(), 180, 30, true);
        f.a.acknowledge();
    }

    private static void interact(HumanEntryGameTest.Fixture f, int entityId) {
        f.a.player.connection.handleInteract(new ServerboundInteractPacket(entityId, InteractionHand.MAIN_HAND, Vec3.ZERO, false));
    }

    private static void check(GameTestHelper test, boolean condition, String message) {
        if (!condition) System.out.println("Workshop preview step failed: " + message);
        test.assertTrue(condition, message);
    }
}
