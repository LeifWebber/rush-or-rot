package dev.rushorrot.gametest;

import static dev.rushorrot.gametest.WorkshopGameTest.enter;
import static dev.rushorrot.gametest.WorkshopGameTest.op;
import static dev.rushorrot.gametest.WorkshopGameTest.workshop;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.core.lobby.workshop.DraftCredits;
import dev.rushorrot.core.lobby.workshop.CreditsEdit;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.pack.PackContents;
import dev.rushorrot.lobby.pack.PackFile;
import dev.rushorrot.lobby.pack.PackLimits;
import dev.rushorrot.lobby.workshop.Toolkit;
import dev.rushorrot.lobby.workshop.Workshop;
import dev.rushorrot.player.PlayerProfiles;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Publishing from the publish book: the lobby info dialog as a vanilla client drives it. First what the workshop keeps
 * and refuses of a draft's info and credits, and who may change which; then the book item in hotbar slot 7 as
 * administrators and builders see it, the dialog it opens (name, description, credits one person a page, the icon
 * picked in a chest), and the confirmation that publishes: under the name as saved, with the credits and description
 * of that moment, while edits made during a publish wait for the next.
 * Runs after {@link WorkshopToolSteps}: A is a 2-level operator and builder, B a builder, both in camp; draft1 is the
 * published camp, draft2 the blank draft A has entered before and B has not.
 */
final class WorkshopPublishBookSteps {
    private static final int CENTER = 8;

    private static final class State {
        String name;
        Path published;
    }

    private WorkshopPublishBookSteps() {}

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        long[] infoClicked = {0};
        var s = new State();
        sequence.thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.a.player) && !PlayerProfiles.building(f.b.player), "Both builders are in camp"))
                .thenExecute(() -> {
                    enter(test, f, "draft2");
                    var first = workshop(f).draft("draft2").orElseThrow();
                    workshop(f).checkNow("draft2");
                    // A builder who is no administrator: the credits and publishing are refused, the rest is theirs.
                    test.assertValueEqual(workshop(f).editCredits(f.a.player, "draft2", c -> CreditsEdit.add(c, "甲", "", true)).orElse(""), "需要工坊管理员权限",
                            "A builder cannot change the credits");
                    test.assertValueEqual(workshop(f).publishHere(f.a.player).orElse(""), "需要工坊管理员权限", "A builder cannot publish");
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow(), first, "…and neither changes anything");
                    InfoDialogs.use(f.a.player, Toolkit.TOOLBOX_SLOT);
                    f.a.player.containerMenu.clicked(WorkshopGameTest.labels(f.a.player).indexOf("大厅信息"), 0, net.minecraft.world.inventory.ContainerInput.PICKUP, f.a.player);
                    var page = InfoDialogs.page(f.a);
                    test.assertTrue(page.contains("发布需要工坊管理员") && page.contains("署名只有工坊管理员能改") && !page.contains("修改署名") && !page.contains("发布…"),
                            "A builder's info page offers neither credits nor publishing: " + page);
                    // Another builder saves a description while A's page is open: A saves only the box they changed.
                    test.assertTrue(workshop(f).editInfo(f.b.player, "draft2", new Workshop.InfoEdit(null, null, "B 写的简介")).isEmpty(), "B, a builder, writes the description");
                    InfoDialogs.press(test, f.a, "保存并关闭", Map.of("glint", true));
                    test.assertTrue(InfoDialogs.showing(f.a).isEmpty(), "Saving closes the dialog");
                    var both = workshop(f).draft("draft2").orElseThrow();
                    test.assertTrue(both.look().glint(), "A changed only the shimmer, which is saved");
                    test.assertValueEqual(both.look().description(), "B 写的简介", "…and B's description stays, though A's page showed none");
                    test.assertTrue(workshop(f).editInfo(f.a.player, "draft2", new Workshop.InfoEdit(null, false, null)).isEmpty(), "The shimmer is turned off again");
                    var before = workshop(f).draft("draft2").orElseThrow();
                    op(f, f.a, PermissionLevel.OWNERS);
                    var participants = before.participants().stream().map(p -> p.name()).toList();
                    test.assertValueEqual(participants, List.of(f.a.profile.name()), "A built in draft2 before");
                    test.assertValueEqual(before.credited().names(), participants, "Credits follow the participants until edited");
                    var refusal = workshop(f).enter(f.b.player, "draft2");
                    test.assertTrue(refusal.isEmpty(), "B enters draft2: " + refusal.orElse(""));
                    f.b.acknowledge();
                    var joined = workshop(f).draft("draft2").orElseThrow();
                    test.assertValueEqual(joined.credits(), DraftCredits.FOLLOW, "Nobody edited the credits: they still follow");
                    test.assertValueEqual(joined.credited().names(), List.of(f.a.profile.name(), f.b.profile.name()), "…so B, who joined, is credited");
                    // A refused change keeps them following; a real one makes them the editor's.
                    test.assertTrue(workshop(f).editCredits(f.a.player, "draft2", c -> CreditsEdit.add(c, "", "", true)).isPresent(), "Nobody typed is refused");
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow().credits(), DraftCredits.FOLLOW, "…and leaves the credits following");
                    var b = joined.credited().coauthors().getFirst();
                    test.assertTrue(workshop(f).editCredits(f.a.player, "draft2", c -> CreditsEdit.remove(c, b)).isEmpty(), "A strikes B out");
                    test.assertTrue(workshop(f).editCredits(f.a.player, "draft2", c -> CreditsEdit.add(c, "甲", "", true)).isEmpty(), "…and credits 甲");
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow().credited().names(), List.of(f.a.profile.name(), "甲"), "The credits are the editor's now");
                    test.assertValueEqual(workshop(f).editCredits(f.a.player, "draft2", c -> CreditsEdit.remove(c, b)).orElse(""), CreditsEdit.GONE,
                            "Somebody already struck out cannot be struck out again");
                    workshop(f).leave(f.a.player, null);
                    workshop(f).leave(f.b.player, null);
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.b.player) && PlayerProfiles.canMoveInLobby(f.b.player)
                        && PlayerProfiles.canMoveInLobby(f.a.player), "A and B are back in camp"))
                .thenExecute(() -> {
                    enter(test, f, "draft2");
                    var problems = workshop(f).checkNow("draft2").orElseThrow();
                    test.assertTrue(problems.stream().anyMatch(p -> p.severity() == Severity.ERROR), "The blank draft cannot be published: " + problems);
                    var refusal = workshop(f).publishHere(f.a.player);
                    test.assertTrue(refusal.filter(r -> r.contains("挡着发布")).isPresent(), "Publishing with blocking problems is refused: " + refusal);
                    test.assertTrue(workshop(f).publishState("draft2").isEmpty(), "…and nothing is published");
                    infoClicked[0] = System.nanoTime();
                })
                .thenIdle(10)
                // Button menus drop a second click on the same button within their cooldown of wall time, and game
                // tests tick far faster than that: wait it out before A opens the info page again.
                .thenWaitUntil(() -> test.assertTrue(System.nanoTime() - infoClicked[0] > ButtonMenu.BUTTON_COOLDOWN_NANOS + 50_000_000L, "Button cooldown"))
                .thenExecute(() -> {
                    // With problems left the checklist names them, and not even an administrator's publish book or info page publishes.
                    var checklist = f.a.player.getInventory().getItem(Toolkit.CHECKLIST_SLOT);
                    test.assertTrue(checklist.is(Items.WRITTEN_BOOK) && checklist.getHoverName().getString().contains("挡着发布"),
                            "The checklist lists the problems while they block publishing: " + checklist.getHoverName().getString());
                    var book = book(f.a);
                    test.assertTrue(book.is(Items.WRITTEN_BOOK) && book.getHoverName().getString().contains("验收还没通过"),
                            "An administrator's publish book waits for the checklist: " + book.getHoverName().getString());
                    InfoDialogs.use(f.a.player, Toolkit.PUBLISH_SLOT);
                    test.assertTrue(InfoDialogs.showing(f.a).isEmpty(), "…and opens no dialog");
                    InfoDialogs.use(f.a.player, Toolkit.TOOLBOX_SLOT);
                    f.a.player.containerMenu.clicked(WorkshopGameTest.labels(f.a.player).indexOf("大厅信息"), 0, net.minecraft.world.inventory.ContainerInput.PICKUP, f.a.player);
                    var page = InfoDialogs.page(f.a);
                    test.assertTrue(page.contains("验收清单还有问题挡着发布") && !page.contains("发布…") && page.contains("修改署名"),
                            "…though the credits are theirs to change: " + page);
                    InfoDialogs.press(test, f.a, "不保存，关闭", Map.of());
                    workshop(f).leave(f.a.player, null);
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.a.player) && PlayerProfiles.canMoveInLobby(f.a.player), "A is back in camp"))
                .thenExecute(() -> {
                    // draft1 passes the check once the camp around its centre is loaded.
                    enter(test, f, "draft1");
                    f.a.player.teleportTo((ServerLevel) f.a.player.level(), CENTER + .5, 80, CENTER + .5, Set.of(), 180, 30, true);
                    f.a.acknowledge();
                    force(f, true);
                })
                .thenWaitUntil(() -> f.await(workshop(f).checkNow("draft1").orElseThrow().stream().noneMatch(p -> p.severity() == Severity.ERROR),
                        "draft1 passes the light check: " + workshop(f).checkNow("draft1").orElseThrow()))
                .thenIdle(2)
                .thenExecute(() -> {
                    s.name = workshop(f).draft("draft1").orElseThrow().name();
                    // Nothing blocks publishing: an administrator holds the publish book, which only looks like a book and quill.
                    var book = book(f.a);
                    test.assertTrue(book.is(Items.WRITTEN_BOOK) && Toolkit.kind(book).filter("publish"::equals).isPresent()
                                    && book.getHoverName().getString().startsWith("发布书：" + s.name), "An administrator holds the publish book: " + book);
                    test.assertTrue(java.util.Objects.equals(book.get(DataComponents.ITEM_MODEL), Items.WRITABLE_BOOK.components().get(DataComponents.ITEM_MODEL)),
                            "…looking like a book and quill");
                    test.assertTrue(book.get(DataComponents.WRITABLE_BOOK_CONTENT) == null && book.get(DataComponents.WRITTEN_BOOK_CONTENT) == null,
                            "…with nothing the client would open as a book by itself");
                    // A builder who is no administrator is asked to find one.
                    var refusal = workshop(f).enter(f.b.player, "draft1");
                    test.assertTrue(refusal.isEmpty(), "B enters draft1: " + refusal.orElse(""));
                    f.b.acknowledge();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    var other = book(f.b);
                    test.assertTrue(other.is(Items.WRITTEN_BOOK) && other.getHoverName().getString().equals("发布书：可以发布"),
                            "A builder who is no administrator holds a written book saying it can be published: " + other.getHoverName().getString());
                    test.assertTrue(lore(other).contains("请工坊管理员发布"), "…asking an administrator to publish: " + lore(other));
                    InfoDialogs.use(f.b.player, Toolkit.PUBLISH_SLOT);
                    test.assertTrue(InfoDialogs.showing(f.b).isEmpty(), "…and their book opens no dialog");
                    workshop(f).leave(f.b.player, null);
                    // Right-clicking the publish book opens the info page with its publish button.
                    InfoDialogs.use(f.a.player, Toolkit.PUBLISH_SLOT);
                    var page = InfoDialogs.page(f.a);
                    test.assertTrue(page.startsWith("大厅信息") && page.contains("发布为 ") && page.contains("发布…") && page.contains(f.a.profile.name()),
                            "The publish book opens the info page, naming the file and the credits: " + page);
                    test.assertValueEqual(InfoDialogs.box(f.a, "name"), s.name, "…the name in its box");
                    // Leaving for the credits saves the page first.
                    InfoDialogs.press(test, f.a, "修改署名", Map.of("description", "  对话框里写的简介\n第二行  "));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().look().description(), "对话框里写的简介\n第二行", "The description is saved, stripped");
                    page = InfoDialogs.page(f.a);
                    test.assertTrue(page.startsWith("署名名单") && page.contains("作者 · " + f.a.profile.name()) && page.contains("＋ 添加一位"), "The credits, a button a person: " + page);
                    // A person is a nickname and a player name, typed apart.
                    InfoDialogs.press(test, f.a, "＋ 添加一位", Map.of());
                    test.assertTrue(InfoDialogs.page(f.a).startsWith("添加署名"), "The page for a new person: " + InfoDialogs.page(f.a));
                    InfoDialogs.press(test, f.a, "保存", Map.of("nickname", "坏名字", "account", "有 空格"));
                    page = InfoDialogs.page(f.a);
                    test.assertTrue(page.startsWith("添加署名") && page.contains("游戏 ID 最多 16 个字符"), "A player name that cannot be one is refused on the page: " + page);
                    test.assertValueEqual(InfoDialogs.box(f.a, "nickname"), "坏名字", "…which keeps what was typed");
                    InfoDialogs.press(test, f.a, "保存", Map.of("nickname", "外援", "account", ""));
                    page = InfoDialogs.page(f.a);
                    test.assertTrue(page.startsWith("署名名单") && page.contains("共同作者 · 外援"), "A new person is a co-author unless chosen otherwise: " + page);
                    InfoDialogs.press(test, f.a, "＋ 添加一位", Map.of());
                    InfoDialogs.press(test, f.a, "保存", Map.of("nickname", "三葉Leaves", "account", "3Leaves", "role", "author"));
                    var credits = workshop(f).draft("draft1").orElseThrow().credited();
                    test.assertValueEqual(credits.names(), List.of(f.a.profile.name(), "三葉Leaves", f.b.profile.name(), "外援"), "An author goes after the authors, before B who entered and the co-author added");
                    test.assertValueEqual(credits.authors().getLast().account(), "3Leaves", "…with the player name kept beside the nickname");
                    // The person's own page: changed, moved forward, struck out.
                    InfoDialogs.press(test, f.a, "作者 · 三葉Leaves @3Leaves", Map.of());
                    test.assertTrue(InfoDialogs.page(f.a).startsWith("修改署名"), "A person's button opens their page: " + InfoDialogs.page(f.a));
                    test.assertValueEqual(InfoDialogs.box(f.a, "account"), "3Leaves", "…with their player name in its box");
                    InfoDialogs.press(test, f.a, "往前挪一位", Map.of());
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().credited().names(), List.of("三葉Leaves", f.a.profile.name(), f.b.profile.name(), "外援"), "Moved one place forward");
                    InfoDialogs.press(test, f.a, "作者 · 三葉Leaves @3Leaves", Map.of());
                    InfoDialogs.press(test, f.a, "移除这位", Map.of());
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().credited().names(), List.of(f.a.profile.name(), f.b.profile.name(), "外援"), "Struck out");
                    InfoDialogs.press(test, f.a, "返回", Map.of());
                    page = InfoDialogs.page(f.a);
                    test.assertTrue(page.startsWith("大厅信息") && page.contains("外援"), "Back on the info page, with the credits as edited: " + page);
                    // Publishing asks once more, showing what the pack will say about itself.
                    InfoDialogs.press(test, f.a, "发布…", Map.of());
                    page = InfoDialogs.page(f.a);
                    test.assertTrue(page.startsWith("确认发布") && page.contains(s.name) && page.contains("外援") && page.contains("对话框里写的简介"), "The confirmation: " + page);
                    test.assertTrue(workshop(f).publishState("draft1").filter(state -> !state.startsWith("DONE") && !state.startsWith("FAILED")).isEmpty(),
                            "…before which nothing is published: " + workshop(f).publishState("draft1"));
                    InfoDialogs.press(test, f.a, "确认发布", Map.of());
                    test.assertTrue(InfoDialogs.showing(f.a).isEmpty(), "Confirming closes the dialog");
                    test.assertTrue(workshop(f).publishState("draft1").filter(state -> !state.startsWith("DONE") && !state.startsWith("FAILED")).isPresent(),
                            "…and publishes: " + workshop(f).publishState("draft1"));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    var book = book(f.a);
                    test.assertTrue(Toolkit.kind(book).filter("publish"::equals).isPresent() && book.is(Items.WRITTEN_BOOK)
                                    && book.getHoverName().getString().startsWith("发布中"), "While it publishes the book shows the progress: " + book.getHoverName().getString());
                    test.assertTrue(workshop(f).publishHere(f.a.player).filter(r -> r.contains("正在发布")).isPresent(), "Publishing again while it runs is refused");
                    // The info is saved while it runs, for the next publish, not this one.
                    test.assertTrue(workshop(f).editInfo(f.a.player, "draft1", new Workshop.InfoEdit(null, null, "下次的简介")).isEmpty(), "Edits are saved while publishing");
                })
                .thenWaitUntil(() -> f.await(done(f), "The draft is published"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).publishState("draft1").orElse("").startsWith("DONE"), "Published: " + workshop(f).publishState("draft1"));
                    var contents = read(workshop(f).publishedFile("draft1").orElseThrow());
                    test.assertValueEqual(contents.manifest().name(), s.name, "The pack is named as the draft");
                    test.assertValueEqual(contents.manifest().credits().names(), List.of(f.a.profile.name(), f.b.profile.name(), "外援"), "The pack credits who the dialog named");
                    test.assertValueEqual(contents.manifest().look().description(), "对话框里写的简介\n第二行", "…and carries the description it was published with");
                    test.assertValueEqual(contents.manifest().look().icon(), "minecraft:cherry_sapling", "…beside the icon picked earlier");
                    s.published = workshop(f).publishedFile("draft1").orElseThrow();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    // A name typed on the way to publishing renames the draft and the pack.
                    InfoDialogs.use(f.a.player, Toolkit.PUBLISH_SLOT);
                    test.assertValueEqual(InfoDialogs.box(f.a, "description"), "下次的简介", "The book opens the info page again, with the description saved meanwhile");
                    InfoDialogs.press(test, f.a, "发布…", Map.of("name", "对话框营地"));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), "对话框营地", "The name is saved on the way to the confirmation");
                    test.assertTrue(InfoDialogs.page(f.a).contains("对话框营地"), "…which shows it: " + InfoDialogs.page(f.a));
                    InfoDialogs.press(test, f.a, "确认发布", Map.of());
                })
                .thenWaitUntil(() -> f.await(done(f), "The renamed draft is published"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).publishState("draft1").orElse("").startsWith("DONE"), "Published: " + workshop(f).publishState("draft1"));
                    var file = workshop(f).publishedFile("draft1").orElseThrow();
                    test.assertTrue(!file.equals(s.published), "A new version is written");
                    var contents = read(file);
                    test.assertValueEqual(contents.manifest().name(), "对话框营地", "The pack carries the new name");
                    test.assertValueEqual(contents.manifest().look().description(), "下次的简介", "…and the description edited meanwhile");
                    force(f, false);
                    workshop(f).leave(f.a.player, null);
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.b.player) && PlayerProfiles.canMoveInLobby(f.b.player), "B is back in camp"));
    }

    /** What {@code peer} carries in the publish book's slot. */
    private static ItemStack book(HumanEntryGameTest.Fixture.Peer peer) { return peer.player.getInventory().getItem(Toolkit.PUBLISH_SLOT); }

    private static List<String> lore(ItemStack stack) {
        return stack.getOrDefault(DataComponents.LORE, net.minecraft.world.item.component.ItemLore.EMPTY).lines().stream().map(c -> c.getString()).toList();
    }

    private static boolean done(HumanEntryGameTest.Fixture f) {
        var state = workshop(f).publishState("draft1").orElse("");
        return state.startsWith("DONE") || state.startsWith("FAILED");
    }

    private static void force(HumanEntryGameTest.Fixture f, boolean on) {
        var level = workshop(f).level("draft1").orElseThrow();
        for (int cx = -3; cx <= 3; cx++) for (int cz = -3; cz <= 3; cz++) level.setChunkForced(cx, cz, on);
    }

    private static PackContents read(Path pack) {
        try { return PackFile.read(pack, PackLimits.forServer(RushOrRotProperties.lobbyMaxSize())); }
        catch (dev.rushorrot.lobby.pack.PackException e) { throw new IllegalStateException(e); }
    }
}
