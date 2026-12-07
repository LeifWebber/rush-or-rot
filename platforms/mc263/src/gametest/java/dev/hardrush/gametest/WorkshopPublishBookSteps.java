package dev.hardrush.gametest;

import static dev.hardrush.gametest.WorkshopGameTest.deop;
import static dev.hardrush.gametest.WorkshopGameTest.enter;
import static dev.hardrush.gametest.WorkshopGameTest.op;
import static dev.hardrush.gametest.WorkshopGameTest.workshop;

import dev.hardrush.HardRushProperties;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.core.lobby.workshop.DraftCredits;
import dev.hardrush.core.lobby.workshop.PublishBookText;
import dev.hardrush.lobby.pack.PackContents;
import dev.hardrush.lobby.pack.PackFile;
import dev.hardrush.lobby.pack.PackLimits;
import dev.hardrush.lobby.workshop.Toolkit;
import dev.hardrush.player.PlayerProfiles;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.game.ServerboundEditBookPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.Filterable;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;

/**
 * The publish book's server side (signing is publishing): what {@link dev.hardrush.lobby.workshop.Workshop#editPublishBook}
 * keeps of the credits and description pages, and what {@link dev.hardrush.lobby.workshop.Workshop#signPublishBook}
 * refuses, renames and publishes, first with the pages handed in as a client sends them; then the book item in
 * hotbar slot 7 as administrators and builders see it, and vanilla's book packets reaching it: closing and signing it
 * save and publish, it never turns into a plain written book, and other books stay vanilla.
 * Runs after {@link WorkshopToolSteps}: A is a 2-level operator and builder, B a builder, both in camp; draft1 is the
 * published camp, draft2 the blank draft A has entered before and B has not.
 */
final class WorkshopPublishBookSteps {
    private static final int CENTER = 8;

    private static final class State {
        String name;
        Path signed;
        String signedAuthors;
    }

    private WorkshopPublishBookSteps() {}

    static void run(GameTestHelper test, HumanEntryGameTest.Fixture f, GameTestSequence sequence) {
        var s = new State();
        sequence.thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.a.player) && !PlayerProfiles.building(f.b.player), "Both builders are in camp"))
                .thenExecute(() -> {
                    enter(test, f, "draft2");
                    var before = workshop(f).draft("draft2").orElseThrow();
                    workshop(f).checkNow("draft2");
                    // A builder who is no administrator: the book changes nothing and signing is refused.
                    workshop(f).editPublishBook(f.a.player, pages("甲"));
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow(), before, "A builder's book edit changes nothing");
                    test.assertValueEqual(workshop(f).signPublishBook(f.a.player, "别的名字", pages("甲")).orElse(""), "需要工坊管理员权限",
                            "A builder cannot sign to publish");
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow(), before, "…and changes nothing");
                    op(f, f.a, PermissionLevel.OWNERS);
                    var participants = before.participants().stream().map(p -> p.name()).toList();
                    test.assertValueEqual(participants, List.of(f.a.profile.name()), "A built in draft2 before");
                    test.assertValueEqual(before.credited().names(), participants, "Credits follow the participants until edited");
                    // A opens the book; B first enters while it is open; A closes it as it was: B is credited all the
                    // same and the credits still follow the participants.
                    workshop(f).openedPublishBook(f.a.player);
                    var refusal = workshop(f).enter(f.b.player, "draft2");
                    test.assertTrue(refusal.isEmpty(), "B enters draft2: " + refusal.orElse(""));
                    f.b.acknowledge();
                    workshop(f).editPublishBook(f.a.player, pages(f.a.profile.name()));
                    var unchanged = workshop(f).draft("draft2").orElseThrow();
                    test.assertValueEqual(unchanged.credits(), DraftCredits.FOLLOW, "A book closed as opened leaves the credits following");
                    test.assertValueEqual(unchanged.credited().names(), List.of(f.a.profile.name(), f.b.profile.name()), "…so B, who joined meanwhile, is credited");
                    // Closing the book with A's and B's lines replaced strikes both from the credits.
                    workshop(f).openedPublishBook(f.a.player);
                    workshop(f).editPublishBook(f.a.player, pages("甲"));
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow().credited().names(), List.of("甲"), "A struck both out for 甲");
                    // Closing it unchanged changes nothing.
                    var edited = workshop(f).draft("draft2").orElseThrow();
                    workshop(f).openedPublishBook(f.a.player);
                    workshop(f).editPublishBook(f.a.player, pages("甲"));
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow(), edited, "An unchanged book changes nothing");
                    // Two administrators open the book at once; each saves only what they changed.
                    op(f, f.b, PermissionLevel.OWNERS);
                    workshop(f).openedPublishBook(f.a.player);
                    workshop(f).openedPublishBook(f.b.player);
                    workshop(f).editPublishBook(f.a.player, pages("甲\n乙"));
                    workshop(f).editPublishBook(f.b.player, pages("甲", PublishBookText.DESCRIPTION_HEADER + "\nB 写的简介"));
                    var both = workshop(f).draft("draft2").orElseThrow();
                    test.assertValueEqual(both.credited().names(), List.of("甲", "乙"), "B changed only the description: A's credits stay");
                    test.assertValueEqual(both.look().description(), "B 写的简介", "…and B's description is saved");
                    workshop(f).editPublishBook(f.a.player, pages("甲\n乙"));
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow().look().description(), "B 写的简介",
                            "A closing their book again, its description untouched, keeps B's");
                    deop(f, f.b);
                    workshop(f).leave(f.a.player, null);
                    workshop(f).leave(f.b.player, null);
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.b.player) && PlayerProfiles.canMoveInLobby(f.b.player)
                        && PlayerProfiles.canMoveInLobby(f.a.player), "A and B are back in camp"))
                .thenExecute(() -> {
                    enter(test, f, "draft2");
                    var problems = workshop(f).checkNow("draft2").orElseThrow();
                    test.assertTrue(problems.stream().anyMatch(p -> p.severity() == Severity.ERROR), "The blank draft cannot be published: " + problems);
                    var name = workshop(f).draft("draft2").orElseThrow().name();
                    // Signing with problems left is refused, but what the book says is kept.
                    var refusal = workshop(f).signPublishBook(f.a.player, "别的名字", pages("甲\n乙", "【简介】写给装这个大厅的人看\n空白的简介"));
                    test.assertTrue(refusal.filter(r -> r.contains("挡着发布")).isPresent(), "Signing with blocking problems is refused: " + refusal);
                    var draft = workshop(f).draft("draft2").orElseThrow();
                    test.assertValueEqual(draft.credited().names(), List.of("甲", "乙"), "…the credits are saved");
                    test.assertValueEqual(draft.look().description(), "空白的简介", "…and so is the description");
                    test.assertValueEqual(draft.name(), name, "…but the title renames nothing");
                    test.assertTrue(workshop(f).publishState("draft2").isEmpty(), "…and nothing is published");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    // With problems left the checklist names them, and not even an administrator's publish book opens.
                    var checklist = f.a.player.getInventory().getItem(Toolkit.CHECKLIST_SLOT);
                    test.assertTrue(checklist.is(Items.WRITTEN_BOOK) && checklist.getHoverName().getString().contains("挡着发布"),
                            "The checklist lists the problems while they block publishing: " + checklist.getHoverName().getString());
                    var book = book(f.a);
                    test.assertTrue(book.is(Items.WRITTEN_BOOK) && book.getHoverName().getString().contains("验收还没通过"),
                            "An administrator's publish book waits for the checklist: " + book.getHoverName().getString());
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
                    var draft = workshop(f).draft("draft1").orElseThrow();
                    // Nothing blocks publishing: an administrator holds the book and quill that signs it.
                    var book = book(f.a);
                    test.assertTrue(book.is(Items.WRITABLE_BOOK), "An administrator holds a book and quill once nothing blocks publishing: " + book);
                    var pages = pages(book);
                    test.assertTrue(pages.size() >= 3 && pages.getFirst().contains(s.name), "Page 1 explains, naming the lobby: " + pages);
                    test.assertTrue(PublishBookText.fits(pages.getFirst()), "…on one page the client shows whole: " + pages.getFirst());
                    test.assertValueEqual(pages.subList(1, pages.size()), PublishBookText.pages("", draft.credited(), draft.look().description()).subList(1, pages.size()),
                            "Then the credits and the description");
                    var read = PublishBookText.parse(pages);
                    test.assertValueEqual(read.credits().names(), draft.credited().names(), "…reading back as the draft's credits");
                    // Either may be null (no description yet), which assertValueEqual cannot compare.
                    test.assertTrue(java.util.Objects.equals(read.description(), draft.look().description()),
                            "…and description: " + read.description() + " / " + draft.look().description());
                    // A builder who is no administrator is asked to find one.
                    var refusal = workshop(f).enter(f.b.player, "draft1");
                    test.assertTrue(refusal.isEmpty(), "B enters draft1: " + refusal.orElse(""));
                    f.b.acknowledge();
                    // Closing the book sends vanilla's packet: page 2 and 3 are saved, page 1 is not read.
                    s.signedAuthors = f.a.profile.name() + "\n外援";
                    f.a.player.connection.handleEditBook(new ServerboundEditBookPacket(Toolkit.PUBLISH_SLOT,
                            List.of("改掉的说明页", PublishBookText.AUTHORS_HEADER + "\n" + s.signedAuthors, PublishBookText.DESCRIPTION_HEADER + "\n书里写的简介"),
                            Optional.empty()));
                })
                .thenWaitUntil(() -> f.await("书里写的简介".equals(workshop(f).draft("draft1").orElseThrow().look().description()), "The closed book is saved"))
                .thenIdle(2)
                .thenExecute(() -> {
                    var draft = workshop(f).draft("draft1").orElseThrow();
                    test.assertValueEqual(draft.credited().names(), List.of(f.a.profile.name(), "外援"), "The closed book's credits are saved");
                    var book = book(f.a);
                    test.assertTrue(book.is(Items.WRITABLE_BOOK) && Toolkit.kind(book).filter("publish"::equals).isPresent(), "…and the slot keeps the tool: " + book);
                    test.assertValueEqual(PublishBookText.parse(pages(book)).credits().names(), draft.credited().names(), "…rewritten from the draft");
                    test.assertFalse(pages(book).getFirst().contains("改掉的说明页"), "…its explanation page the server's own");
                    var other = book(f.b);
                    test.assertTrue(other.is(Items.WRITTEN_BOOK) && other.getHoverName().getString().equals("发布书：可以发布"),
                            "A builder who is no administrator holds a written book saying it can be published: " + other.getHoverName().getString());
                    test.assertTrue(lore(other).contains("请工坊管理员签名发布"), "…asking an administrator to sign: " + lore(other));
                    workshop(f).leave(f.b.player, null);
                    // Signing sends the title with the pages: publishing starts under the name as it is.
                    f.a.player.connection.handleEditBook(new ServerboundEditBookPacket(Toolkit.PUBLISH_SLOT,
                            List.of("说明页", PublishBookText.AUTHORS_HEADER + "\n" + s.signedAuthors, "签名发布的简介"), Optional.of(s.name)));
                })
                .thenWaitUntil(() -> f.await("签名发布的简介".equals(workshop(f).draft("draft1").orElseThrow().look().description()), "The signature reaches the workshop"))
                .thenIdle(1)
                .thenExecute(() -> {
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), s.name, "Signing the same name keeps it");
                    test.assertTrue(workshop(f).publishState("draft1").filter(state -> !state.startsWith("DONE") && !state.startsWith("FAILED")).isPresent(),
                            "The signature publishes: " + workshop(f).publishState("draft1"));
                    var book = book(f.a);
                    test.assertTrue(Toolkit.kind(book).filter("publish"::equals).isPresent() && book.is(Items.WRITTEN_BOOK)
                                    && book.getHoverName().getString().startsWith("发布中") && book.get(DataComponents.WRITTEN_BOOK_CONTENT) == null,
                            "The signed book is no plain written book but the tool showing the progress: " + book.getHoverName().getString());
                    test.assertTrue(workshop(f).signPublishBook(f.a.player, s.name, pages("外援")).filter(r -> r.contains("正在发布")).isPresent(),
                            "Signing again while it runs is refused");
                    test.assertTrue(workshop(f).signPublishBook(f.a.player, "不该用的名字", pages("外援")).filter(r -> r.contains("正在发布")).isPresent(),
                            "Signing another title while it runs is refused");
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), s.name, "…and renames nothing");
                    // The book's edits while it runs are kept for the next publish, not this one.
                    workshop(f).editPublishBook(f.a.player, pages(f.a.profile.name() + "\n外援", "下次的简介"));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().look().description(), "下次的简介", "Edits are saved while publishing");
                })
                .thenWaitUntil(() -> f.await(done(f), "The signed draft is published"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).publishState("draft1").orElse("").startsWith("DONE"), "Published: " + workshop(f).publishState("draft1"));
                    var contents = read(workshop(f).publishedFile("draft1").orElseThrow());
                    test.assertValueEqual(contents.manifest().name(), s.name, "The pack is named as signed");
                    test.assertValueEqual(contents.manifest().credits().names(), List.of(f.a.profile.name(), "外援"), "The pack credits the book's names");
                    test.assertValueEqual(contents.manifest().look().description(), "签名发布的简介", "…and carries the description it was signed with");
                    test.assertValueEqual(contents.manifest().look().icon(), "minecraft:cherry_sapling", "…beside the icon set on the draft's page");
                    s.signed = workshop(f).publishedFile("draft1").orElseThrow();
                    // Signing another title renames the draft and the pack.
                    var refusal = workshop(f).signPublishBook(f.a.player, "签名营地", pages(f.a.profile.name(), "下次的简介"));
                    test.assertTrue(refusal.isEmpty(), "Signing another title publishes: " + refusal.orElse(""));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), "签名营地", "The title renames the draft");
                })
                .thenWaitUntil(() -> f.await(done(f), "The renamed draft is published"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).publishState("draft1").orElse("").startsWith("DONE"), "Published: " + workshop(f).publishState("draft1"));
                    var file = workshop(f).publishedFile("draft1").orElseThrow();
                    test.assertTrue(!file.equals(s.signed), "A new version is written");
                    var contents = read(file);
                    test.assertValueEqual(contents.manifest().name(), "签名营地", "The pack carries the signed name");
                    test.assertValueEqual(contents.manifest().look().description(), "下次的简介", "…and the description edited meanwhile");
                    // Any other book and quill stays vanilla: signing it makes a written book.
                    var plain = new ItemStack(Items.WRITABLE_BOOK);
                    plain.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(List.of(Filterable.passThrough("普通的一页"))));
                    f.a.player.getInventory().setItem(0, plain);
                    f.a.player.connection.handleEditBook(new ServerboundEditBookPacket(0, List.of("普通的一页"), Optional.of("普通书")));
                })
                .thenWaitUntil(() -> f.await(f.a.player.getInventory().getItem(0).is(Items.WRITTEN_BOOK), "A plain book and quill is signed"))
                .thenExecute(() -> {
                    var content = f.a.player.getInventory().getItem(0).get(DataComponents.WRITTEN_BOOK_CONTENT);
                    test.assertTrue(content != null && content.title().raw().equals("普通书") && Toolkit.kind(f.a.player.getInventory().getItem(0)).isEmpty(),
                            "Vanilla signs a plain book as before: " + content);
                    f.a.player.getInventory().setItem(0, ItemStack.EMPTY);
                    force(f, false);
                    workshop(f).leave(f.a.player, null);
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.building(f.b.player) && PlayerProfiles.canMoveInLobby(f.b.player), "B is back in camp"));
    }

    /** What {@code peer} carries in the publish book's slot. */
    private static ItemStack book(HumanEntryGameTest.Fixture.Peer peer) { return peer.player.getInventory().getItem(Toolkit.PUBLISH_SLOT); }

    private static List<String> pages(ItemStack book) {
        var content = book.get(DataComponents.WRITABLE_BOOK_CONTENT);
        return content == null ? List.of() : content.getPages(false).toList();
    }

    private static List<String> lore(ItemStack stack) {
        return stack.getOrDefault(DataComponents.LORE, net.minecraft.world.item.component.ItemLore.EMPTY).lines().stream().map(c -> c.getString()).toList();
    }

    /** The pages as the book carries them: page 1 the server's explanation, page 2 the credits, then the description. */
    private static List<String> pages(String authors, String... description) {
        var pages = new java.util.ArrayList<String>();
        pages.add("说明页");
        // As the server writes it: the example stays, the co-authors' header is gone, so every line is an author.
        pages.add(PublishBookText.AUTHORS_HEADER + "\n" + PublishBookText.AUTHORS_EXAMPLE + "\n" + authors);
        pages.addAll(List.of(description));
        return pages;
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
        try { return PackFile.read(pack, PackLimits.forServer(HardRushProperties.lobbyMaxSize())); }
        catch (dev.hardrush.lobby.pack.PackException e) { throw new IllegalStateException(e); }
    }
}
