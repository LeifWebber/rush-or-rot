package dev.rushorrot.storage;

import dev.rushorrot.permission.RushOrRotPermissions;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.api.ReplayPort;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.round.MainThreadExecutor;
import dev.rushorrot.round.RoundRelease;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.world.RoundWorldPaths;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Owner-bound confirmation followed by an online, evacuated-world/database replacement barrier. The requester is told
 * every step in chat; a requester that came through the admin panel also gets each step as a {@link Progress}, so the
 * panel can replace itself with the matching page (docs/plan/管理面板二期.md 2).
 */
public final class RecoveryRuntime implements AutoCloseable {
    /** A step of one recovery attempt, reported on the server thread to whoever asked through the panel. */
    public sealed interface Progress {
        /** Checking this round's checkpoints, newest first. */
        record Searching() implements Progress {}
        /** A verified checkpoint awaits the requester's answer, given with {@code token} within two minutes. */
        record Offered(long savedAtEpochMillis, long sequence, String token) implements Progress {}
        /** No usable checkpoint, or the check itself failed. */
        record Unavailable(String reason) implements Progress {}
        /** The requester said no; the faulted round is kept. */
        record Declined() implements Progress {}
        /** Confirmed: players are held and the round's worlds and database are being replaced. */
        record Restoring() implements Progress {}
        /** The round is back from its checkpoint and play resumes. */
        record Restored(long savedAtEpochMillis) implements Progress {}
        /** This checkpoint could not be applied; {@code tryingOlder} when an earlier one is checked next. */
        record Failed(String reason, boolean tryingOlder) implements Progress {}
    }

    /** The checkpoint currently offered, for a panel reopened while the answer is still awaited. */
    public record Offer(long savedAtEpochMillis, long sequence, String token) {}

    private static final Map<MinecraftServer, RecoveryRuntime> SERVICES = new IdentityHashMap<>();
    private enum Stage { IDLE, SEARCH, OFFER, RELEASE, APPLY, VERIFY }
    private final MinecraftServer server;
    private final RoundSession session;
    private final PlayerProfiles profiles;
    private final Supplier<RoundWorldBundle> worlds;
    private final Consumer<RoundWorldBundle> replaceWorlds;
    private final Supplier<ReplayPort> recorder;
    private final Runnable resetCaches;
    private final Path root;
    private final FullCheckpoint checkpoints;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "ror-recovery"); thread.setDaemon(true); return thread;
    });
    private final Set<UUID> rejected = new HashSet<>();
    private Stage stage = Stage.IDLE;
    private CommandSourceStack requester;
    private Consumer<Progress> watcher = progress -> {};
    private RoundSnapshot original;
    private RoundSnapshot offeredAgainst;
    private FullCheckpoint.Candidate candidate;
    private UUID ticket;
    private long expires;
    private long verifyStarted;
    private CompletableFuture<FullCheckpoint.Search> search;
    private CompletableFuture<Void> work;
    private boolean closed;
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("ror-recovery");
    private static final long VOID_RETRY_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final long RECHECK_RETRY_NANOS = TimeUnit.SECONDS.toNanos(15);
    private boolean voiding;
    private long nextVoidAttempt = System.nanoTime();
    private String lastVoidFailure = "";

    public RecoveryRuntime(MinecraftServer server, RoundSession session, PlayerProfiles profiles,
            Supplier<RoundWorldBundle> worlds, Consumer<RoundWorldBundle> replaceWorlds,
            Supplier<ReplayPort> recorder, Runnable resetCaches) {
        this.server = server; this.session = session; this.profiles = profiles; this.worlds = worlds;
        this.replaceWorlds = replaceWorlds; this.recorder = recorder; this.resetCaches = resetCaches;
        root = server.getWorldPath(LevelResource.ROOT); checkpoints = new FullCheckpoint(root);
        SERVICES.put(server, this);
    }

    public static int request(CommandSourceStack source) {
        return request(source, progress -> {});
    }

    /** Like {@link #request(CommandSourceStack)}, also reporting every step of this attempt to {@code watcher}. */
    public static int request(CommandSourceStack source, Consumer<Progress> watcher) {
        var service = SERVICES.get(source.getServer());
        if (service == null) return failure(source, "恢复服务尚未启用。");
        return service.find(source, true, watcher);
    }

    /** The checkpoint awaiting an answer right now, if any. */
    public static Optional<Offer> offer(MinecraftServer server) {
        var service = SERVICES.get(server);
        if (service == null || service.stage != Stage.OFFER || service.ticket == null || System.nanoTime() - service.expires >= 0) {
            return Optional.empty();
        }
        return Optional.of(new Offer(service.candidate.savedAt(), service.original.sequence(), service.ticket.toString()));
    }

    /** Checkpoints are being checked for an offer. */
    public static boolean searching(MinecraftServer server) {
        var service = SERVICES.get(server);
        return service != null && service.stage == Stage.SEARCH;
    }

    public static int decide(CommandSourceStack source, String answer, String token) {
        var service = SERVICES.get(source.getServer());
        if (service == null) return failure(source, "恢复服务尚未启用。");
        return service.confirm(source, answer, token);
    }

    public static int closeRecovery(CommandSourceStack source, RoundSession target, String reason) {
        var service = SERVICES.get(source.getServer());
        if (service == null || service.session != target) {
            if (!RushOrRotPermissions.hasReal(source, RushOrRotPermissions.OP_OWNER)) return failure(source, "结束故障轮需要管理员权限等级 4。");
            target.closeRecovery(owner(source), reason, result -> {
                if (result.success()) say(source, result.message()); else failure(source, result.message());
            });
            return 1;
        }
        if (!authorized(source)) return failure(source, "结束故障轮需要管理员权限等级 4。");
        if (busy(source.getServer()) || service.stage == Stage.SEARCH) return failure(source, "请等待正在进行的恢复操作完成。");
        service.ticket = null; service.stage = Stage.IDLE;
        Consumer<RoundSession.Reply> reply = result -> {
            if (result.success()) say(source, result.message()); else failure(source, result.message());
        };
        Runnable close = () -> {
            if (!authorized(source)) { failure(source, "管理权限已变化，请重新执行命令。"); return; }
            service.retire(answer -> service.session.closeRecovery(owner(source), reason, answer), reply);
        };
        if (service.session.state() == RoundSession.State.FAILED) {
            service.session.recheckStorage(owner(source), reason, result -> { if (result.success()) close.run(); else reply.accept(result); });
        } else close.run();
        return 1;
    }

    public static boolean tick(MinecraftServer server) {
        var service = SERVICES.get(server);
        return service != null && service.tick();
    }

    /**
     * Ends the quarantined round for good, by whichever {@code decision} (an owner's close or the server's own void):
     * releases the held profiles first, then seals any interrupted restore once the decision is durable.
     */
    private void retire(Consumer<Consumer<RoundSession.Reply>> decision, Consumer<RoundSession.Reply> reply) {
        try { profiles.resumeAfterRecoveryFailure(session.snapshot().orElseThrow()); }
        catch (Exception error) { reply.accept(new RoundSession.Reply(false, "故障档案尚不能安全释放：" + error.getMessage())); return; }
        decision.accept(result -> {
            if (result.success()) {
                try { checkpoints.abandonRecoveryTransaction(); }
                catch (Exception error) {
                    session.onlineRecoveryFailed(error);
                    reply.accept(new RoundSession.Reply(false, "中止决策已保存，但恢复事务标记未安全封存：" + error.getMessage()));
                    return;
                }
            }
            reply.accept(result);
        });
    }

    /**
     * A faulted round never holds the server hostage: once no write is under way and nobody is restoring a checkpoint,
     * the server ends it itself and the next round follows; owners can still void or correct its history. A quarantined
     * round is voided at once. A failed session first has its storage rechecked, as an owner's close-recovery does;
     * while that recheck keeps failing (the disk is still broken) it is tried again every {@link #RECHECK_RETRY_NANOS}.
     */
    private void voidUnresumable() {
        if (stage != Stage.IDLE || voiding || !dev.rushorrot.RushOrRotProperties.recoveryAutoVoid()
                || FullCheckpointRuntime.publishing(server)) return;
        boolean failed = session.state() == RoundSession.State.FAILED && session.canRetryRecovery();
        if (!failed && !session.unresumableVoidable()) return;
        long now = System.nanoTime();
        if (now - nextVoidAttempt < 0) return;
        nextVoidAttempt = now + (failed ? RECHECK_RETRY_NANOS : VOID_RETRY_NANOS);
        voiding = true;
        Consumer<RoundSession.Reply> done = result -> {
            voiding = false;
            if (result.success()) LOGGER.info("Voided an unresumable round on its own: {}", result.message());
            else if (!result.message().equals(lastVoidFailure)) {
                LOGGER.warn("Automatic void of a faulted round was refused: {}", result.message());
            }
            lastVoidFailure = result.success() ? "" : result.message();
        };
        if (!failed) { retire(session::voidUnresumable, done); return; }
        session.recheckStorage(RoundSession.AUTOMATIC_ACTOR, "服务器自动核验存储，准备作废故障轮", result -> {
            if (result.success()) retire(session::voidUnresumable, done); else done.accept(result);
        });
    }

    /**
     * The server's own attempt to end a faulted round was refused last time and the session is still failed: its
     * storage did not pass the recheck, so play waits for the next attempt or an owner.
     */
    public static boolean autoVoidStalled(MinecraftServer server) {
        var service = SERVICES.get(server);
        return service != null && dev.rushorrot.RushOrRotProperties.recoveryAutoVoid() && !service.lastVoidFailure.isEmpty()
                && service.session.state() == RoundSession.State.FAILED;
    }

    public static boolean busy(MinecraftServer server) {
        var service = SERVICES.get(server);
        return service != null && (service.stage == Stage.RELEASE || service.stage == Stage.APPLY || service.stage == Stage.VERIFY);
    }

    public static void stop(MinecraftServer server) throws Exception {
        var service = SERVICES.remove(server);
        if (service != null) service.close();
    }

    private int find(CommandSourceStack source, boolean fresh, Consumer<Progress> watcher) {
        if (!authorized(source)) return failure(source, "在线恢复需要管理员权限等级 4。");
        if (closed || stage == Stage.SEARCH || busy(server)) return failure(source, "恢复检查或恢复操作正在进行，请稍候。");
        if (FullCheckpointRuntime.publishing(server)) return failure(source, "完整保存点正在后台写入，请几秒后重试。");
        if (!session.canRetryRecovery()) return failure(source, "仅可在故障隔离状态重试；请等待已受理的写入排空。");
        requester = source;
        this.watcher = watcher;
        if (fresh) { original = session.snapshot().orElseThrow(); rejected.clear(); }
        offeredAgainst = session.snapshot().orElseThrow();
        ticket = null; candidate = null; stage = Stage.SEARCH;
        say(source, "正在从新到旧检查本轮保存点；找到可用点后将请求确认。");
        report(new Progress.Searching());
        var omitted = Set.copyOf(rejected);
        var current = original;
        search = CompletableFuture.supplyAsync(() -> {
            try {
                var found = checkpoints.search(current, omitted);
                var usable = new ArrayList<FullCheckpoint.Candidate>();
                var failures = new ArrayList<>(found.failures());
                for (var point : found.candidates()) {
                    try {
                        Path data = root.resolve("rush_or_rot/full-checkpoints/" + point.id() + "/data");
                        RoundWorldBundle.verifyCheckpoint(data, point.round());
                        PlayerProfiles.verifyCheckpointProfiles(data, point.round());
                        usable.add(point);
                    } catch (Exception error) { failures.add(point.id() + ": " + error.getMessage()); }
                }
                return new FullCheckpoint.Search(usable, failures);
            } catch (Exception error) { throw new CompletionException(error); }
        }, io);
        return 1;
    }

    private int confirm(CommandSourceStack source, String answer, String token) {
        if (!authorized(source)) return failure(source, "在线恢复需要管理员权限等级 4。");
        if (stage != Stage.OFFER || ticket == null || !ticket.toString().equals(token)
                || !owner(source).equals(owner(requester)) || !currentRequester()
                || System.nanoTime() - expires >= 0 || !unchanged()) {
            return failure(source, "恢复确认已失效或不属于你，请重新执行 /ror admin recovery。");
        }
        if (!answer.equals("yes") && !answer.equals("no")) return failure(source, "请选择 yes 或 no。");
        ticket = null;
        if (answer.equals("no")) { stage = Stage.IDLE; say(source, "已取消恢复，继续保留故障轮。"); report(new Progress.Declined()); return 1; }
        stage = Stage.RELEASE;
        say(source, "已确认，正在隔离玩家并安全释放本轮世界；恢复期间请等待。");
        report(new Progress.Restoring());
        try {
            profiles.pauseForOnlineRecovery();
            session.suspendForOnlineRecovery();
            var bundle = worlds.get();
            var tag = new OperationTag(original.roundId(), UUID.randomUUID(), offeredAgainst.version());
            work = RoundRelease.release(Optional.ofNullable(recorder.get()), tag, MainThreadExecutor.forServer(server),
                    () -> !closed && stage == Stage.RELEASE && worlds.get() == bundle,
                    () -> {
                        if (bundle != null) return bundle.saveAndClose();
                        requireUnloaded();
                        return CompletableFuture.completedFuture(null);
                    }).toCompletableFuture();
        } catch (Exception error) { failed(error, false); }
        return 1;
    }

    private boolean tick() {
        if (closed) return false;
        voidUnresumable();
        try {
            if (stage == Stage.SEARCH && search.isDone()) {
                var found = search.join();
                if (!unchanged() || !currentRequester()) {
                    stage = Stage.IDLE;
                    report(new Progress.Unavailable("检查期间比赛状态或你的权限发生了变化，请重新检查。"));
                    return false;
                }
                if (found.candidates().isEmpty()) {
                    stage = Stage.IDLE;
                    String reason = found.failures().isEmpty() ? "" : found.failures().getFirst();
                    failure(requester, "没有找到可以恢复的本轮存档。",
                            "无法自动恢复：没有通过核验的本轮保存点。" + (reason.isEmpty() ? "" : " 原因：" + reason)
                            + "。可修复存储后重试，或执行 /ror admin close-recovery 放弃故障轮并开始新轮。");
                    report(new Progress.Unavailable("这一轮没有找到完好、能用的存档。"));
                } else {
                    candidate = found.candidates().getFirst();
                    ticket = UUID.randomUUID(); expires = System.nanoTime() + TimeUnit.MINUTES.toNanos(2); stage = Stage.OFFER;
                    long seconds = Math.max(0, (System.currentTimeMillis() - candidate.savedAt()) / 1000);
                    String prefix = "/ror admin recovery ";
                    var message = Component.literal("可恢复到 " + java.time.Instant.ofEpochMilli(candidate.savedAt())
                            + "（约 " + duration(seconds) + "前，第 " + original.sequence() + " 轮）。这之后的进度会回退，成绩待核验。是否恢复？ ")
                            .append(button("[yes]", prefix + "yes " + ticket, ChatFormatting.GREEN))
                            .append(Component.literal("  "))
                            .append(button("[no]", prefix + "no " + ticket, ChatFormatting.RED))
                            .append(Component.literal("（2分钟内有效）"));
                    requester.sendSuccess(() -> message, false);
                    if (requester.getEntity() == null) say(requester, "控制台确认：" + prefix + "yes " + ticket + "；取消：" + prefix + "no " + ticket);
                    report(new Progress.Offered(candidate.savedAt(), original.sequence(), ticket.toString()));
                }
            } else if (stage == Stage.RELEASE) {
                var bundle = worlds.get();
                if (bundle != null) bundle.tick();
                if (work.isDone()) {
                    work.join(); requireUnloaded(); replaceWorlds.accept(null);
                    stage = Stage.APPLY;
                    var point = candidate;
                    work = CompletableFuture.runAsync(() -> {
                        try { checkpoints.restoreCandidate(point, original); }
                        catch (Exception error) { throw new CompletionException(error); }
                    }, io);
                }
            } else if (stage == Stage.APPLY && work.isDone()) {
                work.join();
                session.reloadOnlineCheckpoint(candidate.round(), owner(requester), candidate.savedAt());
                profiles.reloadOnlineCheckpoint(candidate.round()); resetCaches.run();
                replaceWorlds.accept(RoundWorldBundle.open(server, session.snapshot().orElseThrow()));
                stage = Stage.VERIFY; verifyStarted = System.nanoTime();
            } else if (stage == Stage.VERIFY) {
                var bundle = worlds.get(); bundle.tick();
                if (bundle.failure().isPresent()) throw new IllegalStateException(bundle.failure().orElseThrow());
                var round = session.snapshot().orElseThrow();
                profiles.tick(round);
                for (var player : server.getPlayerList().getPlayers()) {
                    if (profiles.failure(player.getUUID()).isPresent()) throw new IllegalStateException(profiles.failure(player.getUUID()).orElseThrow());
                }
                if (System.nanoTime() - verifyStarted > TimeUnit.MINUTES.toNanos(3)) throw new IllegalStateException("保存点世界／玩家档案载入超时");
                if (bundle.ready() && profiles.readyForFullCheckpoint(round)) {
                    session.adaptersReady(round.roundId());
                    if (session.competitionLocked()) return true;
                    stage = Stage.IDLE;
                    String savedAt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                            .format(java.time.Instant.ofEpochMilli(candidate.savedAt()).atZone(java.time.ZoneId.systemDefault()));
                    dev.rushorrot.notice.Notices.broadcast(server, "管理员把本轮恢复到了 " + dev.rushorrot.notice.Notices.key(savedAt)
                            + " 的存档，所有人将自动回到对局中。本轮成绩需管理员复核");
                    say(requester, "续局恢复成功，服务器已返回正常状态。");
                    report(new Progress.Restored(candidate.savedAt()));
                }
            }
        } catch (Exception error) {
            if (stage == Stage.SEARCH) {
                stage = Stage.IDLE;
                while (error.getCause() instanceof Exception cause) error = cause;
                failure(requester, "检查存档时出错，没能恢复。", "无法自动恢复：保存点检查失败：" + error.getMessage(), error);
                report(new Progress.Unavailable("检查存档时出错。"));
            } else failed(error, stage == Stage.APPLY || stage == Stage.VERIFY);
        }
        return busy(server);
    }

    private void failed(Throwable error, boolean tryOlder) {
        while (error.getCause() != null) error = error.getCause();
        session.onlineRecoveryFailed(error);
        stage = Stage.IDLE; ticket = null;
        failure(requester, "这次没能恢复到存档。", "本次无法自动恢复：" + error.getMessage(), error);
        report(new Progress.Failed("恢复存档时出错。", tryOlder));
        if (tryOlder) {
            rejected.add(candidate.id());
            say(requester, "正在自动尝试其他较早保存点；如果可用，会再次展示回退时间供确认。");
            find(requester, false, watcher);
        }
    }

    /** Tells the panel; a panel fault never stops the recovery itself. */
    private void report(Progress progress) {
        try { watcher.accept(progress); }
        catch (RuntimeException error) { LOGGER.warn("Recovery panel update failed", error); }
    }

    private void requireUnloaded() {
        for (var level : server.getAllLevels()) for (String name : List.of("overworld", "nether", "end")) {
            if (level.dimension().identifier().toString().equals(RoundWorldPaths.identifier(original.roundId(), name))) {
                throw new IllegalStateException("故障轮原生世界尚未安全卸载，拒绝覆盖文件");
            }
        }
    }

    private boolean unchanged() { return session.canRetryRecovery() && session.snapshot().filter(offeredAgainst::equals).isPresent(); }
    private boolean currentRequester() {
        return authorized(requester) && (requester.getEntity() == null
                || server.getPlayerList().getPlayer(requester.getEntity().getUUID()) == requester.getEntity());
    }
    private static boolean authorized(CommandSourceStack source) {
        // A player is judged by their operator level now, not the one the request was made with.
        return source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                ? RushOrRotPermissions.isRealOp(player, RushOrRotPermissions.OP_OWNER) : RushOrRotPermissions.hasReal(source, RushOrRotPermissions.OP_OWNER);
    }
    private static String owner(CommandSourceStack source) { return source.getEntity() == null ? "console:" + source.getTextName() : "entity:" + source.getEntity().getUUID(); }
    private static Component button(String label, String command, ChatFormatting color) {
        return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true).withClickEvent(new ClickEvent.RunCommand(command)));
    }
    private static String duration(long seconds) { return seconds < 60 ? seconds + " 秒" : seconds < 3600 ? seconds / 60 + " 分 " + seconds % 60 + " 秒" : seconds / 3600 + " 小时 " + seconds / 60 % 60 + " 分"; }
    private static void say(CommandSourceStack source, String message) { source.sendSuccess(() -> Component.literal(message), false); }
    private static int failure(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal(dev.rushorrot.core.book.SafeBookText.literal(message, 2048))); return 0;
    }

    /**
     * A recovery that did not work, told to whoever asked: a player (from the panel or by command) reads {@code plain};
     * the console, which is where the files can be repaired, reads {@code technical}. The log always has both.
     */
    private static void failure(CommandSourceStack source, String plain, String technical, Throwable... error) {
        if (error.length > 0) LOGGER.warn("{}", technical, error[0]); else LOGGER.warn("{}", technical);
        if (source != null) failure(source, source.getPlayer() == null ? technical : plain);
    }

    @Override public void close() throws Exception {
        closed = true; ticket = null;
        io.shutdown();
        if (!io.awaitTermination(30, TimeUnit.SECONDS)) throw new IllegalStateException("在线恢复文件操作尚未排空，禁止保存旧内存状态");
        if (stage == Stage.APPLY && work.isDone()) {
            work.join();
            session.reloadOnlineCheckpoint(candidate.round(), owner(requester), candidate.savedAt());
            profiles.reloadOnlineCheckpoint(candidate.round());
        }
    }
}
