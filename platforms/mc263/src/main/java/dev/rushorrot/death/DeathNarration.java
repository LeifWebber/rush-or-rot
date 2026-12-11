package dev.rushorrot.death;

import dev.rushorrot.celebration.CelebrationRuntime;
import dev.rushorrot.combat.CombatDepartures;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.combat.RevengeLedger;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.monster.MonsterCompanions;
import dev.rushorrot.monster.MonsterCreeper;
import dev.rushorrot.monster.MonsterForm;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.monster.MonsterSoulcatcher;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Death messages that say who was behind a monster (docs/plan/死亡消息.md). Vanilla still chooses every sentence and
 * translation key; while it builds one, the names of monster bodies, their companions and bag creatures are rewritten
 * ({@link #displayName}), so "被骷髅射杀" reads "被化身骷髅的Bob射杀" and the assisted-fall and ".player" variants follow
 * the same credit the revival totems and records use. Three sentences are replaced whole: a creeper body's own
 * detonation, a departure mid-fight, and a revenge. A human of the round dying in its world is told in the tones of the
 * other match events ({@link #styled}): the sentence gray, players' names bold white, creatures and forms white.
 *
 * <p>Main thread only. Revenge debts live in memory and are lost on a restart: they are flavour, never fairness.</p>
 *
 * TODO: [Refactor] The debt is booked when the message is built, before the round session accepts the death; a death
 * the session then refuses (a locked competition, a sealed terminal batch) still moves the ledger. Booking it from the
 * committed death batch would need the narration to wait for the commit, which vanilla's synchronous die() cannot.
 */
public final class DeathNarration {
    private static final Logger LOGGER = LoggerFactory.getLogger("ror-death");

    /** The round as death messages see it. */
    public interface Access {
        Optional<RoundSnapshot> snapshot();
        /** Whether deaths in {@code level} are the round's. */
        default boolean formalLevel(ServerLevel level) { return RoundWorldBundle.owns(level); }
    }

    /**
     * A death message being built: names are rewritten, {@code victim}'s vanilla kill credit is {@code credited}, and
     * with {@code styled} every name wears its T5 tone.
     */
    private record Naming(MinecraftServer server, LivingEntity victim, LivingEntity credited, boolean styled) {}
    /** What a death settled before vanilla decided whether to show it. */
    private record Dying(Optional<CombatOrigin> credit, Optional<UUID> avenger) {}

    private static final Map<MinecraftServer, Access> INSTANCES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, RevengeLedger> LEDGERS = new IdentityHashMap<>();
    private static final ThreadLocal<Naming> NAMING = new ThreadLocal<>();
    // Main thread only; an entry lives from the head of ServerPlayer.die to its return.
    private static final Map<ServerPlayer, Dying> DYING = new IdentityHashMap<>();

    /** The message of a player's death; {@code avenged}: it settled a revenge, whatever the message says. */
    public record Epitaph(Component message, boolean avenged) {}
    // Main thread only; from the message being built until AFTER_DEATH takes it. Not part of DYING, which the return of
    // die clears in no reliable order with AFTER_DEATH: both are injected at that same return.
    private static final Map<ServerPlayer, Epitaph> EPITAPHS = new WeakHashMap<>();

    private DeathNarration() {}

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, Objects.requireNonNull(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); LEDGERS.remove(server); }

    /**
     * The head of {@code ServerPlayer.die}: resolves the kill credit and books the revenge ledger whether or not the
     * {@code showDeathMessages} rule lets vanilla build a message.
     */
    public static void dying(ServerPlayer victim, DamageSource source) {
        var credit = CombatRuntime.peekKillCredit(victim.level(), victim, source);
        EPITAPHS.remove(victim);
        DYING.put(victim, new Dying(credit, settle(victim, credit)));
    }

    /** The return of {@code ServerPlayer.die}. */
    public static void died(ServerPlayer victim) { DYING.remove(victim); }

    /**
     * Past the {@code showDeathMessages} branches of {@code ServerPlayer.die}, before the combat tracker forgets the
     * fight: a death whose message the rule kept vanilla from building has it built once here, shown to nobody.
     */
    public static void narrated(ServerPlayer victim, DamageSource source) {
        if (!DYING.containsKey(victim) || EPITAPHS.containsKey(victim)) return;
        try { deathMessage(victim, source, () -> victim.getCombatTracker().getDeathMessage()); }
        catch (RuntimeException error) { LOGGER.warn("The hidden death message of {} could not be built", victim.getUUID(), error); }
    }

    /** {@code AFTER_DEATH} of every player death, whatever the round: the next death of this body never reads it. */
    public static Optional<Epitaph> takeEpitaph(ServerPlayer victim) { return Optional.ofNullable(EPITAPHS.remove(victim)); }

    /** Test seam: what {@link #takeEpitaph} would take. */
    static Optional<Epitaph> epitaph(ServerPlayer victim) { return Optional.ofNullable(EPITAPHS.get(victim)); }

    /** {@code ServerPlayer.die}'s death message, built by {@code vanilla} under monster naming. */
    public static Component deathMessage(ServerPlayer victim, DamageSource source, Supplier<Component> vanilla) {
        var message = narrate(victim, source, vanilla);
        var dying = DYING.get(victim);
        if (dying != null) EPITAPHS.put(victim, new Epitaph(message, dying.avenger().isPresent()));
        return message;
    }

    private static Component narrate(ServerPlayer victim, DamageSource source, Supplier<Component> vanilla) {
        var server = victim.level().getServer();
        var dying = DYING.get(victim);
        var credit = dying == null ? CombatRuntime.peekKillCredit(victim.level(), victim, source) : dying.credit();
        boolean styled = humanOfRound(victim) != null;
        return styled(naming(server, victim, credit, styled, () -> {
            // The igniter's own blast is the creeper's end, as vanilla words a creeper that blew up.
            if (MonsterCreeper.detonating(victim)) return Component.translatable("death.attack.explosion", victim.getDisplayName());
            // Before a revenge: leaving is what the others need to hear about, and what explains the death.
            if (CombatDepartures.departing(victim)) return departed(server, victim, credit);
            if (dying != null && dying.avenger().isPresent()) return revenge(server, dying.avenger().get(), victim, source, styled);
            return vanilla.get();
        }), styled);
    }

    /**
     * {@code line} in the gray of a T5 broadcast when {@code styled}: vanilla's sentence and keys stay, its root takes
     * the colour, and the names in it already wear theirs ({@link #displayName}).
     */
    private static Component styled(Component line, boolean styled) {
        return styled ? line.copy().withStyle(dev.rushorrot.notice.Notices.BODY) : line;
    }

    /**
     * A revival totem has just saved {@code player} in place from {@code source}, credited to {@code credit}: everybody
     * hears how close it was. The would-be killer is named as the death message would have named it.
     */
    public static void savedInPlace(ServerPlayer player, DamageSource source, Optional<CombatOrigin> credit) {
        var server = player.level().getServer();
        boolean styled = humanOfRound(player) != null;
        var line = naming(server, player, credit, styled, () -> {
            Entity killer = source.getEntity() != null ? source.getEntity()
                    : source.getDirectEntity() != null ? source.getDirectEntity() : player.getKillCredit();
            if (killer == player) killer = null;
            return killer == null
                    ? Component.empty().append(player.getDisplayName())
                            .append(dev.rushorrot.notice.Notices.styled("险些丧命，靠" + dev.rushorrot.notice.Notices.TOTEM + "挺了过来", net.minecraft.network.chat.Style.EMPTY))
                    : Component.empty().append(player.getDisplayName()).append("险些被").append(killer.getDisplayName())
                            .append(dev.rushorrot.notice.Notices.styled("杀死，靠" + dev.rushorrot.notice.Notices.TOTEM + "挺了过来", net.minecraft.network.chat.Style.EMPTY));
        });
        server.getPlayerList().broadcastSystemMessage(styled(line, styled), false);
    }

    /**
     * {@code entity.getKillCredit()} while its death message is built, or null for vanilla's own. Vanilla prefers the
     * last human who hit it over a later monster body, which is no player to vanilla; the round's credit decides
     * instead, so the sentence names whoever the revival totems and records credit.
     */
    public static LivingEntity killCredit(LivingEntity entity) {
        var naming = NAMING.get();
        return naming != null && naming.victim == entity ? naming.credited : null;
    }

    /**
     * The name {@code entity} goes by in a death message being built right now, or null for vanilla's own: a monster
     * body is "化身{形态}的{玩家}", a bag creature "{主人}收编的{生物}", a companion "{主人}召唤的{生物}", and what a monster's
     * potions left behind "{主人}留下的史莱姆" or "{主人}身上钻出的蠹虫". In a {@link Naming#styled} message every
     * name answers: the others keep vanilla's name, a player's bold white and a creature's white.
     */
    public static Component displayName(Entity entity) {
        var naming = NAMING.get();
        if (naming == null || entity == null) return null;
        var name = rewritten(naming, entity);
        if (name != null || !naming.styled) return name;
        return vanillaName(naming, entity).copy()
                .withStyle(entity instanceof Player ? dev.rushorrot.notice.Notices.NAME : dev.rushorrot.notice.Notices.KEY);
    }

    private static Component rewritten(Naming naming, Entity entity) {
        var server = naming.server;
        boolean styled = naming.styled;
        if (entity instanceof ServerPlayer player) {
            var form = MonsterRoles.currentForm(player);
            return form == null ? null : monster(form, player.getUUID(), player.getName().getString(), styled);
        }
        if (MonsterRoles.isNativeBody(entity)) {
            var form = MonsterRoles.form(entity.getUUID());
            return form != null && form.type == entity.getType() ? monster(form, entity.getUUID(), name(server, entity.getUUID()), styled)
                    : monster(entity.getType().getDescription(), entity.getType(), entity.getUUID(), name(server, entity.getUUID()), styled);
        }
        // A bag creature that follows its releaser is a companion too; the bag is what it came from.
        var releaser = MonsterSoulcatcher.releaser(entity);
        if (releaser.isPresent()) return owned(server, releaser.get(), "收编的", entity, styled);
        // What a monster's potions left behind: the slimes of oozing, the silverfish of infested.
        // Once its owner has moved on it is a plain creature again, and vanilla names it.
        var left = dev.rushorrot.monster.MonsterLegacy.standingOwner(entity);
        var kind = dev.rushorrot.monster.MonsterLegacy.kind(entity);
        if (left != null && kind != null) return owned(server, left, kind.relation(), entity, styled);
        var summoner = MonsterCompanions.owner(entity);
        return summoner == null ? null : owned(server, summoner, "召唤的", entity, styled);
    }

    /** {@code entity}'s own vanilla display name (team, hover, insertion), asked outside the naming scope. */
    private static Component vanillaName(Naming naming, Entity entity) {
        NAMING.remove();
        try { return entity.getDisplayName(); }
        finally { NAMING.set(naming); }
    }

    private static <T> T naming(MinecraftServer server, LivingEntity victim, Optional<CombatOrigin> credit, boolean styled,
            Supplier<T> body) {
        // An offline credited player has no entity to name; vanilla's own credit stands in.
        var credited = credit.map(origin -> (LivingEntity) server.getPlayerList().getPlayer(origin.actor().playerId())).orElse(null);
        var outer = NAMING.get();
        NAMING.set(new Naming(server, victim, credited, styled));
        try { return body.get(); }
        finally { if (outer == null) NAMING.remove(); else NAMING.set(outer); }
    }

    /** "Alice在与化身骷髅的Bob交战时断线，按阵亡处理", in place of the {@code genericKill} sentence a departure would get. */
    private static Component departed(MinecraftServer server, ServerPlayer victim, Optional<CombatOrigin> credit) {
        LivingEntity killer = victim.getKillCredit();
        Component name = killer != null && killer != victim ? killer.getDisplayName()
                : credit.map(origin -> (Component) player(name(server, origin.actor().playerId()), styledNow())).orElse(null);
        var line = Component.empty().append(victim.getDisplayName());
        return name == null ? line.append("在交战中断线，按阵亡处理")
                : line.append("在与").append(name).append("交战时断线，按阵亡处理");
    }

    /** Whether the message being built is {@link Naming#styled}. */
    private static boolean styledNow() {
        var naming = NAMING.get();
        return naming != null && naming.styled;
    }

    /**
     * The round {@code player} is an active human of, dying in its world, celebration included; null otherwise. Their
     * deaths and narrow escapes are the round's events and told as such.
     */
    private static RoundSnapshot humanOfRound(ServerPlayer player) {
        var access = INSTANCES.get(player.level().getServer());
        var round = access == null ? null : access.snapshot().orElse(null);
        if (round == null || !access.formalLevel(player.level())) return null;
        var participant = round.participants().get(player.getUUID());
        return participant != null && participant.role() == ParticipantRole.HUMAN_ACTIVE ? round : null;
    }

    /** Books {@code victim}'s competitive human death in the {@link RevengeLedger}; the avenger, if this death settles a debt. */
    private static Optional<UUID> settle(ServerPlayer victim, Optional<CombatOrigin> credit) {
        var round = humanOfRound(victim);
        if (round == null || CelebrationRuntime.successful(round)) return Optional.empty();
        return LEDGERS.computeIfAbsent(victim.level().getServer(), ignored -> new RevengeLedger())
                .humanDied(round.roundId(), victim.getUUID(), credit);
    }

    /** "化身骷髅的Bob终于杀死了Alice：“这次我要夺回失去的一切！”", in place of this death's vanilla sentence. */
    private static Component revenge(MinecraftServer server, UUID avenger, ServerPlayer victim, DamageSource source, boolean styled) {
        Entity body = MonsterRoles.isNativeBody(source.getEntity()) && avenger.equals(source.getEntity().getUUID())
                ? source.getEntity() : null;
        Component name;
        if (body != null) name = body.getDisplayName();
        else {
            // A companion, a bag creature or a lingering cloud finished it: the avenger as it stands now.
            MonsterForm form = MonsterRoles.form(avenger);
            name = form == null ? player(name(server, avenger), styled)
                    : monster(form, avenger, name(server, avenger), styled);
        }
        return Component.empty().append(name).append("终于杀死了").append(victim.getDisplayName())
                .append("：“这次我要夺回失去的一切！”");
    }

    /** "化身僵尸的Bob": a species by its native name, a horseman by its own (docs/plan/骑兵形态.md §2), "化身僵尸骑兵的Bob". */
    private static MutableComponent monster(MonsterForm form, UUID playerId, String playerName, boolean styled) {
        return monster(form.body() == form ? form.type.getDescription() : Component.literal(form.label), form.type, playerId,
                playerName, styled);
    }

    /** Styled: "化身" and "的" in the sentence's gray, the form white, the player bold white. The tooltip stays plain. */
    private static MutableComponent monster(Component species, EntityType<?> type, UUID playerId, String playerName, boolean styled) {
        var shown = Component.literal(playerName);
        return Component.literal("化身").append(styled ? species.copy().withStyle(dev.rushorrot.notice.Notices.KEY) : species)
                .append("的").append(styled ? player(playerName, true) : shown)
                .withStyle(style -> style.withHoverEvent(new HoverEvent.ShowEntity(
                        new HoverEvent.EntityTooltipInfo(type, playerId, shown))).withInsertion(playerName));
    }

    /** Styled: the owner bold white, the relation gray, the creature white. */
    private static MutableComponent owned(MinecraftServer server, UUID owner, String relation, Entity entity, boolean styled) {
        if (styled) return Component.empty().append(player(name(server, owner), true)).append(relation)
                .append(entity.getName().copy().withStyle(dev.rushorrot.notice.Notices.KEY))
                .withStyle(style -> style.withHoverEvent(new HoverEvent.ShowEntity(
                        new HoverEvent.EntityTooltipInfo(entity.getType(), entity.getUUID(), entity.getName()))));
        return Component.literal(name(server, owner) + relation).append(entity.getName())
                .withStyle(style -> style.withHoverEvent(new HoverEvent.ShowEntity(
                        new HoverEvent.EntityTooltipInfo(entity.getType(), entity.getUUID(), entity.getName()))));
    }

    /** A player's name as plain text, or bold white in a styled message. */
    private static MutableComponent player(String name, boolean styled) {
        var text = Component.literal(name);
        return styled ? text.withStyle(dev.rushorrot.notice.Notices.NAME) : text;
    }

    /** A player's name, online or not: the round remembers every participant's. */
    private static String name(MinecraftServer server, UUID playerId) {
        var online = server.getPlayerList().getPlayer(playerId);
        if (online != null) return online.getName().getString();
        var access = INSTANCES.get(server);
        return Optional.ofNullable(access).flatMap(Access::snapshot)
                .map(round -> round.participants().get(playerId)).map(participant -> participant.name())
                .orElse("某位玩家");
    }
}
