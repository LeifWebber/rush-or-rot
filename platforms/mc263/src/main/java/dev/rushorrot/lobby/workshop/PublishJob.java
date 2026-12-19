package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.ExternalLinks;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackIds;
import dev.rushorrot.core.lobby.plan.PackLook;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.Problem;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.core.lobby.workshop.DraftCredits;
import dev.rushorrot.lobby.pack.MarkerScan;
import dev.rushorrot.lobby.pack.PackBuild;
import dev.rushorrot.player.ProfileLookup;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.BossEvent;

/**
 * Publishing a draft (design 11.5), spread over ticks: {@link PackBuild} loads, scans, checks and captures the draft's
 * build range; then {@code rush_or_rot/lobby/packs/<id>-v<version>.rorlobby} is written on the IO thread at once. What
 * the pack says is taken from the draft when the job starts: its name, {@link Draft#credited}, look (icon, glint and description) and the id
 * it continues ({@link Draft#continuedPackId}, at its next version), or for a draft without one, an id made up from
 * its name at version 1. Any failure, or the draft being deleted, ends the job and drops its chunk tickets. A finished
 * job keeps only its outcome (the problems as text and the file written), not the build and its captured blocks.
 *
 * <p>Credits and custom figures (design 作者展位 2.3, 自定义假人 3): once the scan has read the figures off their
 * markers, both are found among the draft's participants and whoever is left is looked up in one batch
 * ({@link PublishIdentities}, {@link ProfileLookup#find}) while the tiles are captured; the write waits for that, at
 * most {@link ProfileLookup#TOTAL_SECONDS}. Anybody still not found is published all the same, without a skin
 * ({@link #unfound}); a player credited under two lines keeps only the first, authors first ({@link DraftCredits#published}).
 */
final class PublishJob {
    enum Stage { LOADING, SCANNING, CAPTURING, WRITING, DONE, FAILED }
    static final long LOAD_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(5);
    /** Problems listed at most, then "还有 N 条". */
    static final int SHOWN_PROBLEMS = 10;

    /** What the write produced: the file, and the id and version in its manifest. */
    record Published(Path file, String packId, int version) {}

    final String draftId;
    final UUID publisher;
    final ServerBossEvent bar = new ServerBossEvent(UUID.randomUUID(), Component.literal("发布"), BossEvent.BossBarColor.BLUE,
            BossEvent.BossBarOverlay.PROGRESS);
    /** Null once the job has finished ({@link #finish}). */
    private PackBuild build;
    private Stage stage = Stage.LOADING;
    /** What {@link #warnings} and {@link #errors} say once the job has finished and dropped {@link #build}. */
    private List<String> finishedWarnings = List.of(), finishedErrors = List.of();
    /** The job's own failures: timeouts and the write. The build's are read from it. */
    private final List<String> failures = new ArrayList<>();
    private CompletableFuture<Published> writing;
    private Published written;
    /** What the manifest says, as the draft was when the job started. */
    private final String name, packId;
    private final PackLook look;
    /** The credits as the draft had them when the job started, then as published ({@link #write}). */
    private PackCredits credits;
    /** Who took part in the draft, found among the credits and the figures first. */
    private final List<DraftCredits.Contributor> participants;
    private final ProfileLookup lookup;
    /** The credits and figures as the participants identify them, once the scan read the figures; then as published. */
    private PublishIdentities identities;
    /** The figures as the scan read them off their markers; empty until it has. */
    private List<dev.rushorrot.core.lobby.plan.Figure> scannedFigures = List.of();
    /** The batch looking up whoever {@link #identities} could not identify; null until the scan is done. */
    private CompletableFuture<ProfileLookup.Answers> lookups;
    /** The version to try first; a version the library already holds is skipped. */
    private final int firstVersion;
    /** The pack library, where the ids and versions already taken are read from. */
    private final Path packs;
    private final Executor io;

    PublishJob(Draft draft, UUID publisher, ServerLevel level, int maxSize, Path packs, Executor io, ProfileLookup lookup) {
        this.packs = packs;
        this.io = io;
        this.draftId = draft.id();
        this.publisher = publisher;
        this.name = draft.name();
        this.credits = draft.credited();
        this.participants = draft.contributors();
        this.lookup = lookup;
        this.look = draft.look();
        var continued = draft.continuedPackId();
        this.packId = continued != null ? continued : freshId(draft.name(), packs);
        this.firstVersion = continued != null ? draft.publishedVersion() + 1 : 1;
        var range = draft.range(level.getMinY(), level.getMinY() + level.getHeight() - 1);
        var bottomY = draft.bottomY() == null ? OptionalInt.empty() : OptionalInt.of(draft.bottomY());
        this.build = new PackBuild(level, range, bottomY, maxSize);
    }

    Stage stage() { return stage; }
    boolean finished() { return stage == Stage.DONE || stage == Stage.FAILED; }
    List<String> warnings() {
        if (build == null) return finishedWarnings;
        return build.problems().stream().filter(p -> p.severity() == Severity.WARNING).map(Problem::message).toList();
    }
    List<String> errors() {
        if (build == null) return finishedErrors;
        var errors = new ArrayList<String>();
        build.errors().stream().map(PublishJob::describe).forEach(errors::add);
        if (build.limit() != null) errors.add(build.limit());
        errors.addAll(failures);
        return List.copyOf(errors);
    }
    /** The pack file once written, else null. */
    Path written() { return written == null ? null : written.file(); }
    Published published() { return written; }
    /** The credits the pack was written with, ids and skins found; final once the job is {@link Stage#WRITING}. */
    PackCredits credits() { return credits; }

    /** Who the written pack shows without a player found for them ({@link PublishIdentities#unfound}): they show the default skin. */
    List<String> unfound() { return identities == null ? List.of() : identities.unfound(); }

    /** The custom figures the pack was written with, the players found for them included; final once the job is {@link Stage#WRITING}. */
    List<dev.rushorrot.core.lobby.plan.Figure> figures() { return identities == null ? List.of() : identities.figures(); }

    /**
     * Those of {@link #figures} whose markers knew no player and the publish found one for
     * ({@link PublishIdentities#foundSince}); final once the job is {@link Stage#WRITING}.
     */
    List<dev.rushorrot.core.lobby.plan.Figure> figuresFound() { return PublishIdentities.foundSince(scannedFigures, figures()); }

    /** The web addresses the written pack's pages open ({@link ExternalLinks}); empty until it is written. */
    List<String> links() { return links; }
    private List<String> links = List.of();

    /**
     * The file the draft's next publish writes when it continues a pack: {@link Draft#continuedPackId} at the first
     * version after the draft's that the library does not hold yet (another draft of the same pack may have got there
     * first). Null when the next publish makes up a new id from the name. A file appearing in between moves the write
     * on once more.
     */
    static String nextFileName(Draft draft, Path packs) {
        var continued = draft.continuedPackId();
        return continued == null ? null : fileName(continued, firstFree(packs, continued, draft.publishedVersion() + 1));
    }

    /** The first version from {@code from} that the library does not hold; past {@link PackManifest#MAX_VERSION} when none is left. */
    private static int firstFree(Path packs, String packId, int from) {
        int version = from;
        while (version <= PackManifest.MAX_VERSION && Files.exists(packs.resolve(fileName(packId, version)))) version++;
        return version;
    }
    private static String fileName(String packId, int version) { return packId + "-v" + version + PackManifest.EXTENSION; }

    /**
     * A new id no pack in the library has in any version: a Chinese name spells as {@code lobby-xxxx}, few enough
     * that two lobbies of one server could meet, and the second would be written as the first one's next version.
     */
    private static String freshId(String name, Path packs) {
        var taken = new HashSet<String>();
        try (var files = Files.list(packs)) {
            files.map(file -> file.getFileName().toString()).filter(file -> file.endsWith(PackManifest.EXTENSION)).forEach(file -> {
                int version = file.lastIndexOf("-v");
                if (version > 0) taken.add(file.substring(0, version));
            });
        } catch (java.io.IOException | java.io.UncheckedIOException e) {
            // No library yet, or unreadable: the write reports what is wrong with it.
        }
        var random = java.util.concurrent.ThreadLocalRandom.current();
        for (int attempt = 0; ; attempt++) {
            var id = PackIds.fresh(name, random);
            if (!taken.contains(id) || attempt >= 64) return id;
        }
    }
    MarkerScan.ScanResult scan() { return build == null ? null : build.scan(); }

    /** Advances one step. */
    void tick() {
        switch (stage) {
            case LOADING, SCANNING, CAPTURING -> {
                if (build.stage() == PackBuild.Stage.LOADING && build.stageNanos() > LOAD_TIMEOUT_NANOS) {
                    fail("加载草稿区块超时（" + build.pendingChunks() + "）");
                    return;
                }
                build.tick();
                // Who the figures are is known once the scan is done; the lookup runs while the tiles are captured.
                if (lookups == null && build.scan() != null && build.stage() != PackBuild.Stage.FAILED) startLookups(build.scan().plan().figures());
                switch (build.stage()) {
                    case LOADING -> { }
                    case SCANNING -> stage = Stage.SCANNING;
                    case CAPTURING -> stage = Stage.CAPTURING;
                    // The lookup has its own time limit, so this waits at most that long.
                    case CAPTURED -> { if (lookups != null && lookups.isDone()) write(); }
                    case FAILED -> fail(null);
                }
            }
            case WRITING -> {
                if (!writing.isDone()) return;
                try {
                    written = writing.join();
                    finish(Stage.DONE);
                } catch (RuntimeException e) {
                    var cause = e.getCause() == null ? e : e.getCause();
                    fail("写入大厅包失败：" + cause.getMessage());
                }
            }
            case DONE, FAILED -> { }
        }
    }

    /** Finds the credits and {@code figures} among the participants and starts looking up the rest, all in one batch. */
    private void startLookups(List<dev.rushorrot.core.lobby.plan.Figure> figures) {
        scannedFigures = figures;
        identities = PublishIdentities.of(credits, figures, participants);
        lookups = lookup.find(identities.names(), identities.ids());
    }

    /** Writes the captured pack on the IO thread. */
    private void write() {
        identities = identities.identified(lookups.join());
        credits = identities.credits();
        var scanned = build.captured();
        var captured = new PackBuild.Captured(scanned.plan().withFigures(identities.figures()), scanned.bounds(), scanned.environment(),
                scanned.biomes(), scanned.maps(), scanned.tiles());
        links = ExternalLinks.of(credits, captured.plan());
        var created = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        next(Stage.WRITING);
        writing = CompletableFuture.supplyAsync(() -> {
            try {
                // The library may already hold this version (another draft of the same pack); never overwrite it.
                for (int version = firstFree(packs, packId, firstVersion); ; version = firstFree(packs, packId, version + 1)) {
                    if (version > PackManifest.MAX_VERSION)
                        throw new java.io.IOException("版本号已到上限 " + PackManifest.MAX_VERSION + "，请在草稿页改为作为新大厅发布");
                    var manifest = captured.manifest(packId, name, credits, version, created, look);
                    var file = packs.resolve(manifest.fileName());
                    if (Files.exists(file)) continue;
                    captured.write(file, manifest);
                    return new Published(file, packId, version);
                }
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }, io);
    }

    void cancel() {
        if (!finished()) finish(Stage.FAILED);
    }

    /** For the bar and the menu. */
    String progress() {
        return switch (stage) {
            case LOADING, SCANNING, CAPTURING -> build.stage() == PackBuild.Stage.CAPTURED ? "查找署名和假人的玩家" : build.progress();
            case WRITING -> "写入文件";
            case DONE -> "完成";
            case FAILED -> "失败";
        };
    }

    float fraction() {
        return switch (stage) {
            case LOADING, SCANNING, CAPTURING -> build.fraction();
            case WRITING -> .95f;
            case DONE, FAILED -> 1f;
        };
    }

    /** At most {@link #SHOWN_PROBLEMS} lines, then how many more. */
    static List<String> shown(List<String> lines) {
        if (lines.size() <= SHOWN_PROBLEMS) return lines;
        var out = new ArrayList<>(lines.subList(0, SHOWN_PROBLEMS));
        out.add("还有 " + (lines.size() - SHOWN_PROBLEMS) + " 条");
        return out;
    }

    private static String describe(Problem p) {
        return p.message() + (p.where() == null || p.message().contains(p.where().x() + " " + p.where().y() + " " + p.where().z())
                ? "" : "（" + p.where().x() + " " + p.where().y() + " " + p.where().z() + "）");
    }

    private void fail(String reason) {
        if (reason != null) failures.add(reason);
        finish(Stage.FAILED);
    }

    /**
     * Ends the job: its problems are kept as text, the build is closed (its chunk tickets dropped) and let go with
     * what it captured, and so is the write's future. A write still running on the IO thread after a cancel finishes
     * on its own.
     */
    private void finish(Stage stage) {
        if (build != null) {
            finishedWarnings = warnings();
            finishedErrors = errors();
            build.close();
            build = null;
        }
        writing = null;
        next(stage);
    }

    private void next(Stage stage) { this.stage = stage; }
}
