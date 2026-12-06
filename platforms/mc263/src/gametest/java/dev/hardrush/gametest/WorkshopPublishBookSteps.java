package dev.hardrush.gametest;

import static dev.hardrush.gametest.WorkshopGameTest.enter;
import static dev.hardrush.gametest.WorkshopGameTest.op;
import static dev.hardrush.gametest.WorkshopGameTest.workshop;

import dev.hardrush.HardRushProperties;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.core.lobby.workshop.PublishBookText;
import dev.hardrush.lobby.pack.PackContents;
import dev.hardrush.lobby.pack.PackFile;
import dev.hardrush.lobby.pack.PackLimits;
import dev.hardrush.player.PlayerProfiles;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionLevel;

/**
 * The publish book's server side (signing is publishing): what {@link dev.hardrush.lobby.workshop.Workshop#editPublishBook}
 * keeps of the credits and description pages, and what {@link dev.hardrush.lobby.workshop.Workshop#signPublishBook}
 * refuses, renames and publishes. The book item itself is not involved; the pages are handed in as a client sends them.
 * Runs after {@link WorkshopToolSteps}: A is a 2-level operator and builder, B a builder, both in camp; draft1 is the
 * published camp, draft2 the blank draft A has entered before.
 */
final class WorkshopPublishBookSteps {
    private static final int CENTER = 8;

    private static final class State {
        String name;
        Path signed;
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
                    test.assertValueEqual(before.authors(), participants, "Credits follow the participants until edited");
                    // Closing the book with A's line deleted strikes A from the credits.
                    workshop(f).editPublishBook(f.a.player, pages("甲"));
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow().authors(), List.of("甲"), "A struck themselves out for 甲");
                    // Closing it unchanged changes nothing.
                    var edited = workshop(f).draft("draft2").orElseThrow();
                    workshop(f).editPublishBook(f.a.player, pages("甲"));
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow(), edited, "An unchanged book changes nothing");
                    workshop(f).leave(f.a.player, null);
                    // Somebody who first joins after the edit is credited all the same.
                    var refusal = workshop(f).enter(f.b.player, "draft2");
                    test.assertTrue(refusal.isEmpty(), "B enters draft2: " + refusal.orElse(""));
                    f.b.acknowledge();
                    test.assertValueEqual(workshop(f).draft("draft2").orElseThrow().authors(), List.of("甲", f.b.profile.name()),
                            "A later builder joins the credits; the struck one stays out");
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
                    test.assertValueEqual(draft.authors(), List.of("甲", "乙"), "…the credits are saved");
                    test.assertValueEqual(draft.description(), "空白的简介", "…and so is the description");
                    test.assertValueEqual(draft.name(), name, "…but the title renames nothing");
                    test.assertTrue(workshop(f).publishState("draft2").isEmpty(), "…and nothing is published");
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
                .thenExecute(() -> {
                    s.name = workshop(f).draft("draft1").orElseThrow().name();
                    // Signing the name as it is publishes under it.
                    var refusal = workshop(f).signPublishBook(f.a.player, s.name, pages(f.a.profile.name() + "\n外援", "签名发布的简介"));
                    test.assertTrue(refusal.isEmpty(), "Signing publishes: " + refusal.orElse(""));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().name(), s.name, "Signing the same name keeps it");
                    test.assertTrue(workshop(f).publishState("draft1").filter(state -> !state.startsWith("DONE") && !state.startsWith("FAILED")).isPresent(),
                            "The publish runs: " + workshop(f).publishState("draft1"));
                    test.assertTrue(workshop(f).signPublishBook(f.a.player, s.name, pages("外援")).filter(r -> r.contains("正在发布")).isPresent(),
                            "Signing again while it runs is refused");
                    // The book's edits while it runs are kept for the next publish, not this one.
                    workshop(f).editPublishBook(f.a.player, pages(f.a.profile.name() + "\n外援", "下次的简介"));
                    test.assertValueEqual(workshop(f).draft("draft1").orElseThrow().description(), "下次的简介", "Edits are saved while publishing");
                })
                .thenWaitUntil(() -> f.await(done(f), "The signed draft is published"))
                .thenExecute(() -> {
                    test.assertTrue(workshop(f).publishState("draft1").orElse("").startsWith("DONE"), "Published: " + workshop(f).publishState("draft1"));
                    var contents = read(workshop(f).publishedFile("draft1").orElseThrow());
                    test.assertValueEqual(contents.manifest().name(), s.name, "The pack is named as signed");
                    test.assertValueEqual(contents.manifest().authors(), List.of(f.a.profile.name(), "外援"), "The pack credits the book's names");
                    test.assertValueEqual(contents.manifest().description(), "签名发布的简介", "…and carries the description it was signed with");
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
                    test.assertValueEqual(contents.manifest().description(), "下次的简介", "…and the description edited meanwhile");
                    force(f, false);
                    workshop(f).leave(f.a.player, null);
                    op(f, f.a, PermissionLevel.GAMEMASTERS);
                });
    }

    /** The pages as the book carries them: page 1 the server's explanation, page 2 the credits, then the description. */
    private static List<String> pages(String authors, String... description) {
        var pages = new java.util.ArrayList<String>();
        pages.add("说明页");
        pages.add(PublishBookText.AUTHORS_HEADER + "\n" + authors);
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
