package dev.rushorrot.admin;

import dev.rushorrot.permission.RushOrRotPermissions;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.rushorrot.core.admin.*;
import dev.rushorrot.core.book.SafeBookText;
import dev.rushorrot.core.hunt.LateShelter;
import dev.rushorrot.core.record.*;
import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.round.RoundSession;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

/**
 * Operator commands (docs/plan/管理员命令与面板.md). Each submits directly with permission, state and transactional
 * audit checks; the reason is always optional. The panel ({@link AdminPanel}) calls the same operations, so a button
 * is never more powerful than its command. Every operation takes an {@code after} callback that runs on the main
 * thread once the outcome has been told to the source, for the panel to refresh.
 */
public final class AdminCommands {
    /** Audit reason when the operator gives none. */
    public static final String DEFAULT_REASON = "管理员操作";
    /** How many times a batch step waits for the previous step's commit before giving up. */
    private static final int BATCH_RETRIES = 200;

    public enum Item {
        TOTEM("totem", "复生图腾", " 个复生图腾"), COINS("coins", "怪物币", " 枚怪物币"), EMERALDS("emeralds", "绿宝石", " 颗绿宝石");

        /** The command's literal, the noun and the counted phrase its replies use. */
        final String literal, noun, counted;

        Item(String literal, String noun, String counted) { this.literal = literal; this.noun = noun; this.counted = counted; }
    }

    private final Function<MinecraftServer, RoundSession> sessions;
    private final Function<MinecraftServer, Optional<String>> worldFailure;
    private final BiConsumer<MinecraftServer, String> retryWorld;

    public AdminCommands(Function<MinecraftServer, RoundSession> sessions,
            Function<MinecraftServer, Optional<String>> worldFailure, BiConsumer<MinecraftServer, String> retryWorld) {
        this.sessions = sessions; this.worldFailure = worldFailure; this.retryWorld = retryWorld;
    }

    @FunctionalInterface
    private interface Reasoned { int run(CommandContext<CommandSourceStack> context, String reason) throws CommandSyntaxException; }

    public LiteralArgumentBuilder<CommandSourceStack> attach(LiteralArgumentBuilder<CommandSourceStack> root) {
        return root.then(Commands.literal("admin").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_GAMEMASTER))
            .executes(c -> panelOrStatus(c.getSource()))
            .then(Commands.literal("status").executes(c -> inspect(c.getSource(), false)))
            .then(Commands.literal("rules").executes(c -> inspect(c.getSource(), true)))
            .then(reasoned(Commands.literal("start").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)), (c, r) -> current(c.getSource(), AdminAction.START, r)))
            // Ending a round cannot be undone: unlike every other operation, abort keeps its reason mandatory.
            .then(Commands.literal("abort").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(Commands.argument("reason", StringArgumentType.greedyString())
                    .executes(c -> current(c.getSource(), AdminAction.ABORT, StringArgumentType.getString(c, "reason")))))
            .then(reasoned(Commands.literal("retry-world").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)), (c, r) -> current(c.getSource(), AdminAction.RETRY, r)))
            .then(reasoned(Commands.literal("recheck-storage").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)),
                (c, r) -> current(c.getSource(), AdminAction.RECHECK_STORAGE, r)))
            .then(reasoned(Commands.literal("skip").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)), (c, r) -> skip(c.getSource(), r, null)))
            .then(Commands.literal("timer").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(reasoned(Commands.argument("seconds", IntegerArgumentType.integer(0, 3600)),
                    (c, r) -> timer(c.getSource(), IntegerArgumentType.getInteger(c, "seconds"), r, null))))
            .then(reasoned(Commands.literal("pause").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)), (c, r) -> pause(c.getSource(), true, r, null)))
            .then(reasoned(Commands.literal("resume").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)), (c, r) -> pause(c.getSource(), false, r, null)))
            .then(adjustment("give", 1)).then(adjustment("take", -1))
            .then(Commands.literal("cooldown").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(Commands.argument("target", StringArgumentType.word()).suggests(targets(p -> p.role().isMonster()))
                    .then(reasoned(Commands.literal("clear"),
                        (c, r) -> cooldown(c.getSource(), StringArgumentType.getString(c, "target"), 0, r, null)))
                    .then(reasoned(Commands.argument("seconds", IntegerArgumentType.integer(0, 3600)),
                        (c, r) -> cooldown(c.getSource(), StringArgumentType.getString(c, "target"),
                            IntegerArgumentType.getInteger(c, "seconds"), r, null)))))
            .then(Commands.literal("unlock").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(Commands.argument("target", StringArgumentType.word()).suggests(targets(p -> p.role().isMonster()))
                    .then(reasoned(Commands.literal("all"),
                        (c, r) -> unlock(c.getSource(), StringArgumentType.getString(c, "target"), null, r, null)))
                    .then(reasoned(Commands.argument("human", StringArgumentType.word()).suggests(players(p -> p.role().isActiveHuman())),
                        (c, r) -> unlock(c.getSource(), StringArgumentType.getString(c, "target"),
                            StringArgumentType.getString(c, "human"), r, null)))))
            .then(Commands.literal("shelter").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(Commands.argument("target", StringArgumentType.word()).suggests(targets(p -> p.role().isActiveHuman()))
                    .then(reasoned(Commands.literal("end"),
                        (c, r) -> shelter(c.getSource(), StringArgumentType.getString(c, "target"), r, null)))))
            .then(Commands.literal("bounty").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(Commands.argument("target", StringArgumentType.word()).suggests(targets(p -> p.role().isActiveHuman()))
                    .then(reasoned(Commands.literal("unlock"),
                        (c, r) -> bounty(c.getSource(), StringArgumentType.getString(c, "target"), HumanThreat.UNLOCKED, r, null)))
                    .then(reasoned(Commands.argument("stars", IntegerArgumentType.integer(1, Bounty.MAX_STARS)),
                        (c, r) -> bounty(c.getSource(), StringArgumentType.getString(c, "target"),
                            IntegerArgumentType.getInteger(c, "stars"), r, null)))))
            .then(Commands.literal("pull").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                .then(Commands.argument("player", StringArgumentType.word())
                    .suggests((c, b) -> {
                        c.getSource().getServer().getPlayerList().getPlayers().stream().map(p -> p.getScoreboardName())
                                .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(b.getRemainingLowerCase())).forEach(b::suggest);
                        return b.buildFuture();
                    })
                    .executes(c -> pull(c.getSource(), StringArgumentType.getString(c, "player")))))
            .then(Commands.literal("recovery").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .executes(c -> dev.rushorrot.storage.RecoveryRuntime.request(c.getSource()))
                .then(Commands.literal("yes").then(Commands.argument("token", StringArgumentType.word())
                    .executes(c -> dev.rushorrot.storage.RecoveryRuntime.decide(c.getSource(), "yes", StringArgumentType.getString(c, "token")))))
                .then(Commands.literal("no").then(Commands.argument("token", StringArgumentType.word())
                    .executes(c -> dev.rushorrot.storage.RecoveryRuntime.decide(c.getSource(), "no", StringArgumentType.getString(c, "token"))))))
            .then(Commands.literal("close-recovery").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .executes(c -> current(c.getSource(), AdminAction.CLOSE_RECOVERY, "管理员放弃故障轮并开始新轮"))
                .then(Commands.argument("reason", StringArgumentType.greedyString())
                    .executes(c -> current(c.getSource(), AdminAction.CLOSE_RECOVERY, StringArgumentType.getString(c, "reason")))))
            .then(Commands.literal("correct").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .then(Commands.argument("round", StringArgumentType.word())
                    .then(Commands.argument("millis", LongArgumentType.longArg(0, Long.MAX_VALUE / 1_000_000))
                        .then(Commands.argument("winner", StringArgumentType.word())
                            .then(Commands.argument("reason", StringArgumentType.greedyString())
                                .executes(c -> revise(c.getSource(), StringArgumentType.getString(c, "round"),
                                    LongArgumentType.getLong(c, "millis"), StringArgumentType.getString(c, "winner"),
                                    StringArgumentType.getString(c, "reason"), false, null)))))))
            .then(Commands.literal("void").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .then(reasoned(Commands.argument("round", StringArgumentType.word()),
                    (c, r) -> setVoided(c.getSource(), StringArgumentType.getString(c, "round"), true, r, null))))
            .then(Commands.literal("unvoid").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .then(reasoned(Commands.argument("round", StringArgumentType.word()),
                    (c, r) -> setVoided(c.getSource(), StringArgumentType.getString(c, "round"), false, r, null))))
            .then(Commands.literal("season").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .then(Commands.literal("new").then(Commands.argument("reason", StringArgumentType.greedyString())
                    .executes(c -> newSeason(c.getSource(), StringArgumentType.getString(c, "reason"), null)))))
            .then(Commands.literal("validate").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_OWNER))
                .then(reasoned(Commands.argument("round", StringArgumentType.word()),
                    (c, r) -> revise(c.getSource(), StringArgumentType.getString(c, "round"), 0, "none", r, true, null))))
            .then(Commands.literal("audit")
                .then(Commands.argument("round", StringArgumentType.word())
                    .executes(c -> audit(c.getSource(), StringArgumentType.getString(c, "round"), 1))
                    .then(Commands.argument("page", IntegerArgumentType.integer(1, 10_000))
                        .executes(c -> audit(c.getSource(), StringArgumentType.getString(c, "round"),
                            IntegerArgumentType.getInteger(c, "page")))))));
    }

    /**
     * {@code give|take <target> totem|coins|emeralds <n> [reason]}, plus {@code take <target> totem|coins|emeralds all
     * [reason]}.
     */
    private LiteralArgumentBuilder<CommandSourceStack> adjustment(String name, int sign) {
        var target = Commands.argument("target", StringArgumentType.word())
                .suggests(targets(p -> p.role().isMonster() || p.role().isActiveHuman()));
        for (var item : Item.values()) {
            var kind = Commands.literal(item.literal)
                .then(reasoned(Commands.argument("count", IntegerArgumentType.integer(1, 1_000_000)),
                    (c, r) -> adjust(c.getSource(), StringArgumentType.getString(c, "target"), item,
                        sign * IntegerArgumentType.getInteger(c, "count"), r, null)));
            if (sign < 0) kind.then(reasoned(Commands.literal("all"),
                    (c, r) -> takeAll(c.getSource(), StringArgumentType.getString(c, "target"), item, r, null)));
            target.then(kind);
        }
        return Commands.literal(name).requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN)).then(target);
    }

    /** Runs with {@link #DEFAULT_REASON}, or with a trailing free-text reason. */
    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T reasoned(T builder, Reasoned command) {
        return builder.executes(c -> command.run(c, DEFAULT_REASON))
                .then(Commands.argument("reason", StringArgumentType.greedyString())
                        .executes(c -> command.run(c, StringArgumentType.getString(c, "reason"))));
    }

    /** This round's participants matching {@code filter}, plus the group keywords. */
    private SuggestionProvider<CommandSourceStack> targets(Predicate<Participant> filter) {
        return (c, b) -> {
            for (var group : List.of("all-humans", "all-monsters", "all-players")) if (group.startsWith(b.getRemaining())) b.suggest(group);
            return players(filter).getSuggestions(c, b);
        };
    }

    private SuggestionProvider<CommandSourceStack> players(Predicate<Participant> filter) {
        return (c, b) -> {
            var session = sessions.apply(c.getSource().getServer());
            if (session != null) session.snapshot().ifPresent(r -> r.participants().values().stream().filter(filter)
                    .map(Participant::name).filter(n -> n.toLowerCase(Locale.ROOT).startsWith(b.getRemainingLowerCase()))
                    .forEach(b::suggest));
            return b.buildFuture();
        };
    }

    // ---- Panel ---------------------------------------------------------------------------------------------------

    /** Why this round's worlds could not be prepared, if they could not. */
    public Optional<String> worldFailure(MinecraftServer server) { return worldFailure.apply(server); }

    /** What needs an operator right now, if anything (docs/plan/管理面板二期.md 2). */
    public Optional<AdminFaults.Fault> fault(MinecraftServer server) {
        var session = sessions.apply(server);
        if (session == null) return Optional.empty();
        return AdminFaults.of(session, worldFailure.apply(server), dev.rushorrot.storage.RecoveryRuntime.busy(server));
    }

    int panelOrStatus(CommandSourceStack source) {
        var player = source.getPlayer();
        if (player != null && AdminPanel.open(player)) return 1;
        return inspect(source, false);
    }

    // ---- Round flow ----------------------------------------------------------------------------------------------

    /**
     * A player reads the competition's state in plain words; the console, where the files and the log are, reads the
     * diagnostic status with its ids, versions and raw causes.
     */
    private int inspect(CommandSourceStack source, boolean rules) {
        var session = session(source);
        if (session == null) return 0;
        boolean console = source.getPlayer() == null;
        say(source, console ? session.status() : plainStatus(source.getServer()));
        if (rules) {
            session.snapshot().ifPresent(r -> say(source, "当轮规则（难度随本轮保存，其余数值由当前模组版本决定）：\n" + r.rules().displayText()));
        } else if (console) worldFailure.apply(source.getServer()).ifPresent(f -> say(source, "世界准备故障：" + safe(f)));
        return 1;
    }

    /**
     * The competition's state in a line anyone in game understands: the round, its stage and time, or what is wrong in
     * the operator panel's own words. Never ids, versions, internal names or exception text.
     */
    public String plainStatus(MinecraftServer server) {
        var session = sessions.apply(server);
        if (session == null) return "这台服务器没有开启比赛。";
        var fault = fault(server);
        if (fault.isPresent()) return fault.get().headline();
        return switch (session.state()) {
            case OPENING -> "比赛正在准备，请稍候。";
            case CLOSED -> "比赛已经停止。";
            // FAILED and RECHECKING are always faults, answered above.
            case OPEN, FAILED, RECHECKING -> session.view().map(round -> {
                boolean live = round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE;
                return "第 " + round.sequence() + " 轮 · " + AdminPages.phase(round.phase())
                        + (live ? " · 用时 " + Notices.clock(round.challengeMillis()) + (round.adminPaused() ? "（已暂停）" : "") : "");
            }).orElse("比赛正在准备，请稍候。");
        };
    }

    public int current(CommandSourceStack source, AdminAction action, String reason) {
        return current(source, action, reason, null);
    }

    public int current(CommandSourceStack source, AdminAction action, String reason, Runnable after) {
        if (!permitted(source, action)) return failure(source, "当前权限不足，管理操作未受理。", after);
        try { AdminText.reason(reason); }
        catch (IllegalArgumentException error) { return failure(source, error.getMessage(), after); }
        var session = session(source);
        if (session == null || session.snapshot().isEmpty()) return done(after, 0);
        String actor = actor(source).identity();
        switch (action) {
            case START -> session.admin().adminStart(actor, reason, r -> reply(source, r, after));
            case ABORT -> session.admin().adminAbort(actor, reason, r -> reply(source, r, after));
            case RECHECK_STORAGE -> session.recheckStorage(actor, reason, r -> reply(source, r, after));
            case CLOSE_RECOVERY -> { return done(after, dev.rushorrot.storage.RecoveryRuntime.closeRecovery(source, session, reason)); }
            case RETRY -> {
                String failure = worldFailure.apply(source.getServer()).orElse("");
                if (failure.isEmpty()) return failure(source, "当前没有世界准备失败。日常配置不能清除状态故障。", after);
                var round = session.snapshot().orElseThrow();
                var audit = new AdminAudit(UUID.randomUUID(), round.roundId(), actor, "RETRY_WORLD", reason,
                        failure, "retry-requested;round=" + round.roundId() + ";seed-preserved", System.currentTimeMillis());
                session.admin().auditWorldRetry(audit, () -> retryWorld.accept(source.getServer(), failure), r -> reply(source, r, after));
            }
            default -> throw new IllegalArgumentException("Unsupported current-round action");
        }
        return 1;
    }

    /** Skips whatever the round is waiting for, if anything can be skipped. */
    public int skip(CommandSourceStack source, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null) return 0;
        return switch (round.phase()) {
            case COUNTDOWN -> current(source, AdminAction.START, reason, after);
            case SETTLING, CELEBRATING -> timer(source, 0, reason, after);
            case WAITING -> failure(source, "还没有人准备，没有可以跳过的倒计时；可以用 /ror admin pull <玩家> 把人送进集结区。", after);
            case RUNNING, RESCUE -> failure(source, "挑战进行中，没有可以跳过的等待；要中止本轮请用 /ror admin abort。", after);
            case PREPARING, ROTATING -> failure(source, "正在准备世界，这段时间不能跳过。", after);
            case RECOVERY_REQUIRED -> failure(source, "恢复隔离中，请用 /ror admin recovery 处理。", after);
        };
    }

    public int timer(CommandSourceStack source, int seconds, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        boolean rescue = round.phase() == RoundPhase.RESCUE;
        session(source).admin().adminPhaseTimer(round.roundId(), seconds * 1_000_000_000L, actor(source).identity(), reason, r -> {
            reply(source, r, null);
            if (r.success() && rescue) announce(source.getServer(), null,
                    "管理员把救场剩余时间调整为 " + Notices.key(seconds) + " 秒");
            done(after, 0);
        });
        return 1;
    }

    public int pause(CommandSourceStack source, boolean paused, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        session(source).admin().adminPause(round.roundId(), paused, actor(source).identity(), reason, r -> {
            reply(source, r, null);
            if (r.success()) {
                var server = source.getServer();
                Notices.broadcast(server, paused ? "**比赛已暂停** · 管理员暂停了比赛，计时已冻结" : "**比赛继续** · 计时恢复");
                for (var player : server.getPlayerList().getPlayers()) {
                    Notices.title(player, paused ? "比赛已暂停" : "比赛继续", paused ? "计时已冻结" : "计时恢复");
                }
            }
            done(after, 0);
        });
        return 1;
    }

    public int pull(CommandSourceStack source, String name) {
        if (!RushOrRotPermissions.hasReal(source, RushOrRotPermissions.OP_ADMIN)) return failure(source, "当前权限不足，管理操作未受理。", null);
        var player = source.getServer().getPlayerList().getPlayerByName(name);
        if (player == null) return failure(source, "玩家不在线。", null);
        var refusal = dev.rushorrot.lobby.HumanEntry.pull(player);
        if (refusal.isPresent()) return failure(source, refusal.get(), null);
        say(source, player.getScoreboardName() + " 已送进集结区；之后按正常流程准备或中途加入。");
        Notices.operators(source.getServer(), actor(source).displayName() + " 把 " + player.getScoreboardName() + " 送进了集结区");
        return 1;
    }

    // ---- Per-participant adjustments -----------------------------------------------------------------------------

    /** Gives ({@code delta > 0}) or takes back revival totems, monster coins or a monster's camp emeralds. */
    public int adjust(CommandSourceStack source, String input, Item item, int delta, String reason, Runnable after) {
        return adjust(source, input, item, delta, false, reason, after);
    }

    /**
     * Takes back every revival totem, monster coin or emerald each target holds, read at its own commit so a balance that moved
     * since the command was typed is still emptied exactly. A group skips whoever holds none by then.
     */
    public int takeAll(CommandSourceStack source, String input, Item item, String reason, Runnable after) {
        return adjust(source, input, item, 0, true, reason, after);
    }

    /** {@code all} ignores {@code delta} and takes each target's whole balance. */
    private int adjust(CommandSourceStack source, String input, Item item, int delta, boolean all, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        boolean totem = item == Item.TOTEM;
        Predicate<Participant> eligible = totem
                ? p -> (p.role().isMonster() || p.role().isActiveHuman()) && p.lifeSequence() > 0 && p.joinedAtChallengeNanos() >= 0
                : p -> p.role().isMonster();
        var targets = resolve(source, round, input, eligible,
                totem ? "只能调整本轮已参赛的人类或怪物的复生图腾。" : "只有怪物持有" + item.noun + "。", after);
        if (targets == null) return 0;
        String noun = item.noun;
        ToIntFunction<Participant> held = switch (item) {
            case TOTEM -> Participant::revivalCharges;
            case COINS -> p -> p.wallet().coins();
            case EMERALDS -> p -> p.wallet().emeralds();
        };
        boolean group = groupName(input) != null;
        // Only refuses up front; each member's balance is read again at its own step.
        if (all && targets.stream().noneMatch(p -> held.applyAsInt(p) > 0)) return failure(source, group
                ? "分组里没有人持有" + noun + "。" : targets.getFirst().name() + " 身上没有" + noun + "。", after);
        var session = session(source);
        String actor = actor(source).identity();
        String what = item.counted;
        var taken = new HashMap<UUID, Integer>();
        batch(source, input, targets, (p, done) -> {
            var now = session.snapshot().map(r -> r.participants().get(p.id())).orElse(p);
            int balance = held.applyAsInt(now);
            int change = all ? -balance : delta;
            if (change == 0 && group) { say(source, p.name() + "：身上已经没有" + noun + "，已跳过。"); done.accept(null); return; }
            if (change == 0) { done.accept(new RoundSession.Reply(false, "身上已经没有" + noun + "。")); return; }
            taken.put(p.id(), -change);
            switch (item) {
                case TOTEM -> session.admin().adminRevival(round.roundId(), p.id(), now.lifeSequence(), balance, change, actor, reason, done);
                case COINS -> session.admin().adminCoins(round.roundId(), p.id(), now.lifeSequence(), balance, change, actor, reason, done);
                case EMERALDS -> session.admin().adminEmeralds(round.roundId(), p.id(), now.lifeSequence(), balance, change, actor, reason, done);
            }
        }, p -> {
            int n = taken.getOrDefault(p.id(), 0);
            var left = session.snapshot().map(r -> r.participants().get(p.id())).orElse(p);
            // A grant of coins or totems is announced by the camp itself; nothing else announces emeralds given.
            if (n > 0) tell(source.getServer(), p, switch (item) {
                case TOTEM -> "管理员收回了 " + Notices.key(n) + " 个复生图腾 · 还剩 " + Notices.key(left.revivalCharges()) + " 个";
                case COINS -> Notices.key("-" + n) + " " + Notices.COINS + "（管理员收回） · 共 " + Notices.key(left.wallet().coins());
                case EMERALDS -> Notices.key("-" + n) + " " + Notices.EMERALDS + "（管理员收回） · 共 " + Notices.key(left.wallet().emeralds());
            });
            else if (n < 0 && item == Item.EMERALDS) tell(source.getServer(), p,
                    Notices.key("+" + -n) + " " + Notices.EMERALDS + "（管理员发放） · 共 " + Notices.key(left.wallet().emeralds()));
        }, who -> all ? "管理员收回了 " + who + " 的全部" + noun
                : "管理员" + (delta > 0 ? "给 " : "收回了 ") + who + (delta > 0 ? " 发放了 " : " 的 ") + Notices.key(Math.abs(delta)) + what,
                after);
        return 1;
    }

    public int cooldown(CommandSourceStack source, String input, int seconds, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        var targets = resolve(source, round, input, p -> p.role().isMonster(), "只有怪物有出击冷却。", after);
        if (targets == null) return 0;
        var session = session(source);
        String actor = actor(source).identity();
        batch(source, input, targets, (p, done) -> session.admin().adminDeployCooldown(round.roundId(), p.id(),
                p.lifeSequence(), seconds * 1_000_000_000L, actor, reason, done), p ->
            tell(source.getServer(), p, seconds == 0 ? "管理员清除了你的出击冷却" : "管理员把你的出击冷却设为 " + Notices.key(seconds) + " 秒"),
            who -> "管理员" + (seconds == 0 ? "清除了 " + who + " 的出击冷却"
                    : "把 " + who + " 的出击冷却设为 " + Notices.key(seconds) + " 秒"), after);
        return 1;
    }

    /** {@code humanInput} null lifts every lock; otherwise only that human's. */
    public int unlock(CommandSourceStack source, String input, String humanInput, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        UUID human = null;
        if (humanInput != null) {
            var humans = round.participants().values().stream().filter(p -> matches(p, humanInput)).toList();
            if (humans.size() != 1) return failure(source, "人类玩家不存在或名称不唯一，请填写本轮玩家名称或 UUID。", after);
            human = humans.getFirst().id();
        }
        UUID only = human;
        var targets = resolve(source, round, input,
                p -> p.role().isMonster() && (only == null ? !p.huntLocks().isEmpty() : p.huntLockNanos(only) > 0),
                "这名怪物没有对应的击败锁定。", after);
        if (targets == null) return 0;
        var session = session(source);
        String actor = actor(source).identity();
        batch(source, input, targets, (p, done) -> session.admin().adminHuntUnlock(round.roundId(), p.id(), only, actor, reason, done),
            p -> tell(source.getServer(), p, "管理员清除了你的击败锁定"), who -> "管理员清除了 " + who + " 的击败锁定", after);
        return 1;
    }

    /** Ends 初入荒野 and the altar's blessing; at least one of them must be there to end. */
    public int shelter(CommandSourceStack source, String input, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        var server = source.getServer();
        var view = session(source).view().orElse(round);
        Predicate<Participant> sheltered = p -> {
            if (!p.role().isActiveHuman()) return false;
            var player = server.getPlayerList().getPlayer(p.id());
            var live = view.participants().getOrDefault(p.id(), p);
            return LateShelter.sheltered(round.rules(), live) || player != null && dev.rushorrot.lobby.RevivalAltar.blessed(player);
        };
        var targets = resolve(source, round, input, sheltered, "这名玩家现在没有初入荒野或图腾之力庇护。", after);
        if (targets == null) return 0;
        var session = session(source);
        String actor = actor(source).identity();
        batch(source, input, targets, (p, done) -> session.admin().adminEndShelter(round.roundId(), p.id(), p.lifeSequence(), actor, reason, done), p -> {
            var player = server.getPlayerList().getPlayer(p.id());
            if (player != null) dev.rushorrot.lobby.RevivalAltar.liftBlessing(player);
            tell(server, p, "管理员结束了你的庇护，现在可以被追猎");
        }, who -> "管理员结束了 " + who + " 的庇护", after);
        return 1;
    }

    /**
     * Locks each target's bounty at {@code stars} for its current life, or lifts the lock with {@link HumanThreat#UNLOCKED};
     * unlocking a group skips whoever holds no lock.
     */
    public int bounty(CommandSourceStack source, String input, int stars, String reason, Runnable after) {
        var round = liveSession(source, after);
        if (round == null || !checked(source, reason, after)) return 0;
        boolean unlock = stars == HumanThreat.UNLOCKED;
        var targets = resolve(source, round, input,
                p -> p.role().isActiveHuman() && (!unlock || p.threat().forLife(p.lifeSequence()).locked()),
                unlock ? "这名玩家的悬赏没有锁定。" : "只有挑战中的人类有悬赏星级。", after);
        if (targets == null) return 0;
        var session = session(source);
        String actor = actor(source).identity();
        batch(source, input, targets, (p, done) -> session.admin().adminBountyLock(round.roundId(), p.id(), p.lifeSequence(), stars,
                actor, reason, done), p -> {
            if (!unlock) { tell(source.getServer(), p, "管理员把你的悬赏锁定为 " + Notices.key(Bounty.starText(stars))); return; }
            var now = session.snapshot().orElse(round);
            tell(source.getServer(), p, "管理员解除了你的悬赏锁定 · 现在是 "
                    + Notices.key(Bounty.starText(Bounty.standing(now.rules(), now.participants(), p.id()).stars())));
        }, who -> unlock ? "管理员解除了 " + who + " 的悬赏锁定"
                : "管理员把 " + who + " 的悬赏锁定为 " + Notices.key(Bounty.starText(stars)), after);
        return 1;
    }

    // ---- Records ----------------------------------------------------------------------------------

    /**
     * {@code verify} re-checks a trusted first-dragon winner; otherwise the owner corrects time and winner, which must be
     * one of the round's participants (the store refuses anyone else).
     */
    public int revise(CommandSourceStack source, String input, long millis, String winnerInput, String reason, boolean verify,
            Runnable after) {
        var action = verify ? AdminAction.VERIFY_RECORD : AdminAction.CORRECT_RECORD;
        if (!permitted(source, action)) return failure(source, "当前权限不足，管理操作未受理。", after);
        var session = session(source);
        if (session == null) return done(after, 0);
        UUID winner;
        try { winner = winnerInput.equals("none") ? null : UUID.fromString(winnerInput); AdminText.reason(reason); }
        catch (IllegalArgumentException e) { return failure(source, "胜者必须为UUID或none；原因必须为安全的非空文本。", after); }
        resolve(session, input).whenComplete((found, error) -> {
            if (error != null || found.isEmpty()) { failure(source, "目标历史轮次不存在或查询失败。", after); return; }
            if (!permitted(source, action)) { failure(source, "当前权限不足，管理操作未受理。", after); return; }
            var before = found.orElseThrow();
            if (!verify && before.result().kind() != RoundResult.Kind.COMPLETED) {
                failure(source, "失败／中止记录保留原结果，不能修成通关成绩。", after); return;
            }
            RoundResult result = verify ? before.result() : new RoundResult(before.result().kind(), winner, reason);
            long nanos = verify ? before.challengeNanos() : Math.multiplyExact(millis, 1_000_000);
            var operation = UUID.randomUUID();
            // An owner's correction states the time and the winner outright: both count as established (a named winner
            // goes on the board and takes the title), so neither is left uncertain.
            var revision = new HistoryRevision(operation, before.roundId(), before.edition(), result, nanos,
                    false, verify ? HistoryRevision.Action.VERIFY : HistoryRevision.Action.CORRECT);
            var audit = new AdminAudit(operation, before.roundId(), actor(source).identity(),
                    verify ? "VERIFY_RECORD" : "CORRECT_RECORD", reason, historyValue(before),
                    "edition=" + (before.edition() + 1) + ",result=" + result + ",challengeNanos=" + nanos + ",uncertain=false",
                    System.currentTimeMillis());
            // A correction is announced with the winner's name, read before it is committed.
            CompletableFuture<String> named = verify ? CompletableFuture.completedFuture("")
                    : winner == null ? CompletableFuture.completedFuture("无") : winnerName(session, before, winner);
            named.whenComplete((name, ignored) -> session.admin().reviseHistory(revision, audit, r -> {
                if (r.success() && !verify) announceRevision(source.getServer(), session, before, "成绩已修正",
                        "冠军 " + name + " · 用时 " + RaceTime.format(millis), reason);
                reply(source, r, after);
            }));
        });
        return 0;
    }

    /**
     * Voids a completed round's result, or restores the one a void set aside (docs/plan/管理面板二期.md 4.1): the round
     * then counts as nobody's clear, or counts again. The reason is optional; the store refuses a round that is not a
     * clear, or one already in the state asked for.
     */
    public int setVoided(CommandSourceStack source, String input, boolean voiding, String reason, Runnable after) {
        if (!owner(source)) return failure(source, "当前权限不足，管理操作未受理。", after);
        if (!checked(source, reason, after)) return 0;
        var session = session(source);
        if (session == null) return done(after, 0);
        resolve(session, input).whenComplete((found, error) -> {
            if (error != null || found.isEmpty()) { failure(source, "目标历史轮次不存在或查询失败。", after); return; }
            if (!owner(source)) { failure(source, "当前权限不足，管理操作未受理。", after); return; }
            var before = found.orElseThrow();
            if (voiding && before.result().kind() != RoundResult.Kind.COMPLETED) {
                failure(source, "只有通关的轮次可以作废：失败或中止的轮次本来就没有成绩。", after); return;
            }
            if (voiding == before.voided()) {
                failure(source, voiding ? "这一轮的成绩已经作废。" : "这一轮的成绩没有作废，无需恢复。", after); return;
            }
            var operation = UUID.randomUUID();
            var revision = new HistoryRevision(operation, before.roundId(), before.edition(), before.result(),
                    before.challengeNanos(), before.timingUncertain(),
                    voiding ? HistoryRevision.Action.VOID : HistoryRevision.Action.UNVOID);
            var audit = new AdminAudit(operation, before.roundId(), actor(source).identity(),
                    voiding ? "VOID_RECORD" : "UNVOID_RECORD", reason, historyValue(before),
                    "edition=" + (before.edition() + 1) + ",voided=" + voiding, System.currentTimeMillis());
            session.admin().reviseHistory(revision, audit, r -> {
                if (r.success()) announceRevision(source.getServer(), session, before, voiding ? "成绩已作废" : "成绩已恢复",
                        voiding ? "不再计入最快榜和冠军" : "重新计入最快榜和冠军", reason);
                reply(source, r, after);
            });
        });
        return 0;
    }

    /**
     * Starts the next season (docs/plan/管理面板二期.md 5): with the current round when it has not begun yet, otherwise
     * with the next one. No undo: the old seasons' records all stay, only the boards and titles start again.
     */
    public int newSeason(CommandSourceStack source, String reason, Runnable after) {
        if (!owner(source)) return failure(source, "当前权限不足，管理操作未受理。", after);
        if (reason.isBlank() || reason.equals(DEFAULT_REASON)) return failure(source, "开新赛季必须填写原因。", after);
        if (!checked(source, reason, after)) return 0;
        var session = session(source);
        if (session == null || session.snapshot().isEmpty()) return done(after, 0);
        var round = session.snapshot().orElseThrow();
        long first = Season.firstRoundStartedDuring(round);
        var operation = UUID.randomUUID();
        var audit = new AdminAudit(operation, round.roundId(), actor(source).identity(), "NEW_SEASON", reason,
                "", "firstSequence=" + first, System.currentTimeMillis());
        session.admin().startSeason(first, audit, r -> {
            if (r.success()) {
                var server = source.getServer();
                session.records().seasons().whenComplete((seasons, error) -> {
                    if (error != null) return;
                    var season = seasons.getLast();
                    boolean now = first == round.sequence();
                    Notices.broadcast(server, "**" + season.title() + "开始** · " + (now ? "从本轮起" : "从下一轮起")
                            + "重新计算最快榜和冠军，往届成绩都还在 · 原因：" + Notices.plain(reason));
                    for (var player : server.getPlayerList().getPlayers()) {
                        Notices.title(player, season.title() + "开始", now ? "从本轮起重新计算最快榜和冠军" : "从下一轮起重新计算最快榜和冠军");
                    }
                });
            }
            reply(source, r, after);
        });
        return 0;
    }

    /** One line to everyone online: what an administrator did to a round's result, and why when they said. */
    private static void announceRevision(MinecraftServer server, RoundSession session, RoundHistory round, String what,
            String detail, String reason) {
        session.records().seasons().whenComplete((seasons, error) -> {
            String label = error == null ? Season.roundLabel(seasons, round.sequence()) : "第 " + round.sequence() + " 轮";
            Notices.broadcast(server, "**" + label + what + "** · " + detail
                    + (reason.equals(DEFAULT_REASON) ? "" : " · 原因：" + Notices.plain(reason)));
        });
    }

    /** A correction's winner as players know them: the name they played the round under; never fails. */
    private static CompletableFuture<String> winnerName(RoundSession session, RoundHistory round, UUID winner) {
        String fallback = winner.toString().substring(0, 8);
        return session.records().roster(round.roundId(), 1000, 0)
                .thenApply(roster -> roster.flatMap(r -> r.participants().stream().filter(p -> p.playerId().equals(winner)).findFirst())
                        .map(p -> Notices.name(p.playerName())).orElse(fallback))
                .exceptionally(error -> fallback);
    }

    private int audit(CommandSourceStack source, String input, int page) {
        var session = session(source);
        if (session == null) return 0;
        CompletableFuture<Optional<UUID>> target = input.equals("all") ? CompletableFuture.completedFuture(Optional.empty())
                : input.equals("current") ? CompletableFuture.completedFuture(session.snapshot().map(RoundSnapshot::roundId))
                : resolve(session, input).thenApply(found -> found.map(RoundHistory::roundId));
        target.thenCompose(id -> {
            if (id.isEmpty() && !input.equals("all")) return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown round"));
            return session.records().audits(id.orElse(null), 20, (page - 1) * 20);
        }).whenComplete((rows, error) -> {
            if (error != null) { failure(source, "审计查询失败，请核对轮次。可用 all 或 current。", null); return; }
            say(source, "管理审计 · 第 " + page + " 页（最多20项）");
            for (var row : rows) {
                say(source, row.operationId() + " · " + row.action() + " · 操作者 " + safe(row.actor())
                        + " · 轮次 " + row.roundId() + " · UTC " + java.time.Instant.ofEpochMilli(row.occurredAtEpochMillis())
                        + " · 原因 " + safe(row.reason()));
                say(source, "前：" + safe(row.beforeValue()) + "\n后：" + safe(row.afterValue()));
            }
            if (rows.isEmpty()) say(source, "暂无管理审计。");
        });
        return 0;
    }

    // ---- Shared plumbing -----------------------------------------------------------------------------------------

    /** The committed round, once the operator may act on it at all; reports and returns null otherwise. */
    private RoundSnapshot liveSession(CommandSourceStack source, Runnable after) {
        if (!RushOrRotPermissions.hasReal(source, RushOrRotPermissions.OP_ADMIN)) { failure(source, "当前权限不足，管理操作未受理。", after); return null; }
        var session = session(source);
        if (session == null || session.snapshot().isEmpty()) { done(after, 0); return null; }
        return session.snapshot().orElseThrow();
    }

    private static boolean checked(CommandSourceStack source, String reason, Runnable after) {
        try { AdminText.reason(reason); return true; }
        catch (IllegalArgumentException error) { failure(source, error.getMessage(), after); return false; }
    }

    private static boolean matches(Participant p, String input) {
        return p.id().toString().equalsIgnoreCase(input) || p.name().equalsIgnoreCase(input);
    }

    /**
     * One named participant (name or UUID) or a group keyword, narrowed to those {@code eligible}. A named player who
     * is not eligible, or a group with nobody eligible, is refused as a whole.
     */
    private static List<Participant> resolve(CommandSourceStack source, RoundSnapshot round, String input,
            Predicate<Participant> eligible, String ineligible, Runnable after) {
        Predicate<Participant> group = switch (input.toLowerCase(Locale.ROOT)) {
            case "all-humans" -> p -> p.role().isActiveHuman();
            case "all-monsters" -> p -> p.role().isMonster();
            case "all-players" -> p -> p.role().isActiveHuman() || p.role().isMonster();
            default -> null;
        };
        if (group != null) {
            var found = round.participants().values().stream().filter(group.and(eligible)).toList();
            if (found.isEmpty()) { failure(source, "分组里没有符合条件的玩家：" + ineligible, after); return null; }
            return found;
        }
        var named = round.participants().values().stream().filter(p -> matches(p, input)).toList();
        if (named.size() != 1) { failure(source, "玩家不存在或名称不唯一，请填写本轮玩家名称或 UUID。", after); return null; }
        if (!eligible.test(named.getFirst())) { failure(source, ineligible, after); return null; }
        return named;
    }

    /**
     * Submits one step per participant, each after the previous one committed (a later step waits on the commit queue
     * for up to {@link #BATCH_RETRIES} ticks). Every outcome is reported with the participant's name; {@code succeeded}
     * tells each participant concerned. The other racers hear {@code line} once: per participant for a named target,
     * or a single line naming the group once the whole group is done, so a group never floods the action bar. A step
     * that answers {@code null} skips its participant after saying why itself; the group's count leaves it out.
     */
    private void batch(CommandSourceStack source, String input, List<Participant> targets,
            BiConsumer<Participant, Consumer<RoundSession.Reply>> step, Consumer<Participant> succeeded,
            Function<String, String> line, Runnable after) {
        String group = groupName(input);
        var done = new ArrayList<Participant>();
        Runnable finished = () -> {
            if (group != null && !done.isEmpty()) announce(source.getServer(), null, line.apply(Notices.key(group)) + "（"
                    + Notices.key(done.size()) + " 人）");
            done(after, 0);
        };
        Consumer<Participant> each = p -> {
            done.add(p);
            succeeded.accept(p);
            if (group == null) announce(source.getServer(), p.id(), line.apply(Notices.name(p.name())));
        };
        batch(source, new ArrayList<>(targets), 0, step, each, finished);
    }

    private static String groupName(String input) {
        return switch (input.toLowerCase(Locale.ROOT)) {
            case "all-humans" -> "全体人类";
            case "all-monsters" -> "全体怪物";
            case "all-players" -> "全体参赛者";
            default -> null;
        };
    }

    private static void batch(CommandSourceStack source, List<Participant> left, int attempt,
            BiConsumer<Participant, Consumer<RoundSession.Reply>> step, Consumer<Participant> succeeded, Runnable finished) {
        if (left.isEmpty()) { finished.run(); return; }
        var p = left.getFirst();
        // Only a later step waits; the first answers at once, like any single command.
        boolean later = attempt > 0;
        step.accept(p, reply -> {
            if (reply != null && !reply.success() && reply.refusal() == Refusal.BUSY && attempt < BATCH_RETRIES && later) {
                NextTick.schedule(source.getServer(), () -> batch(source, left, attempt + 1, step, succeeded, finished));
                return;
            }
            // A null reply is a skip the step has already explained.
            if (reply != null && reply.success()) { say(source, p.name() + "：" + reply.message()); succeeded.accept(p); }
            else if (reply != null) failure(source, p.name() + "：" + reply.message(), null);
            left.removeFirst();
            if (left.isEmpty()) { finished.run(); return; }
            // The next step waits for this commit's queued events, so it starts on the next tick.
            NextTick.schedule(source.getServer(), () -> batch(source, left, 1, step, succeeded, finished));
        });
    }

    /** T1 to the participant concerned, if online. */
    private static void tell(MinecraftServer server, Participant p, String markup) {
        var player = server.getPlayerList().getPlayer(p.id());
        if (player != null) Notices.hint(player, markup);
    }

    /** T1 to everyone else racing in this round, so no adjustment is ever made in secret. */
    private void announce(MinecraftServer server, UUID except, String markup) {
        var session = sessions.apply(server);
        var round = session == null ? null : session.snapshot().orElse(null);
        if (round == null) return;
        for (var p : round.participants().values()) {
            if (p.id().equals(except) || !(p.role().isActiveHuman() || p.role().isMonster())) continue;
            var player = server.getPlayerList().getPlayer(p.id());
            if (player != null) Notices.hint(player, markup);
        }
    }

    private static boolean permitted(CommandSourceStack source, AdminAction action) {
        return RushOrRotPermissions.hasReal(source, action == AdminAction.VERIFY_RECORD || action == AdminAction.CORRECT_RECORD
                || action == AdminAction.CLOSE_RECOVERY ? RushOrRotPermissions.OP_OWNER : RushOrRotPermissions.OP_ADMIN);
    }
    private static boolean owner(CommandSourceStack source) { return RushOrRotPermissions.hasReal(source, RushOrRotPermissions.OP_OWNER); }
    private RoundSession session(CommandSourceStack source) {
        var session = sessions.apply(source.getServer());
        if (session == null) failure(source, "比赛模式尚未启用。", null);
        return session;
    }
    static AdminActor actor(CommandSourceStack source) {
        return new AdminActor(source.getEntity() == null ? "console:" + source.getTextName()
                : "entity:" + source.getEntity().getUUID(), SafeBookText.literal(source.getTextName(), 64));
    }
    private static String historyValue(RoundHistory r) { return "edition=" + r.edition() + ",result=" + r.result() + ",challengeNanos=" + r.challengeNanos() + ",uncertain=" + r.timingUncertain() + ",trusted=" + r.trustedWinner(); }
    private static CompletableFuture<Optional<RoundHistory>> resolve(RoundSession session, String input) {
        try { return input.matches("[1-9][0-9]{0,18}") ? session.records().historyBySequence(Long.parseLong(input)) : session.records().history(UUID.fromString(input)); }
        catch (IllegalArgumentException error) { return CompletableFuture.failedFuture(error); }
    }
    private static String safe(String text) { return SafeBookText.literal(text, 2048); }
    private static int done(Runnable after, int result) { if (after != null) after.run(); return result; }
    private static void say(CommandSourceStack source, String text) { source.sendSuccess(() -> Component.literal(text), false); }
    private static int failure(CommandSourceStack source, String text, Runnable after) {
        source.sendFailure(Component.literal(safe(text)));
        return done(after, 0);
    }
    private static void reply(CommandSourceStack source, RoundSession.Reply reply, Runnable after) {
        if (reply.success()) say(source, reply.message()); else source.sendFailure(Component.literal(safe(reply.message())));
        done(after, 0);
    }
}
