package dev.rushorrot.revival;

import dev.rushorrot.bounty.BountyRuntime;
import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemClaims;
import dev.rushorrot.core.round.TotemDrop;
import dev.rushorrot.notice.ClientMelody;
import dev.rushorrot.notice.Notices;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.block.NoteBlock;

/**
 * Tells everybody who just gained a fate totem and whose it was (docs/plan/命运图腾与下界要塞.md 4「夺得与拾取」, 5「播报」
 * 「声音」): one bold gold chat line and one short tune per totem handed over ({@link TotemClaims}), read from the commit
 * alone. A human who took one is also told on the action bar that the totem now blesses them, and the bounty when the gain
 * raised it (4「物品说明和个人提示」), and the top bounty when the gain made it; a monster's gain keeps its own return and altar guidance (CampArrivals).
 */
public final class TotemHerald {
    /** Every tune of this class plays under this key, dropped when the round changes. */
    static final String TUNE_KEY = "totem_herald";
    /**
     * Three rising notes of the iron xylophone, F♯4, A♯4, C♯5 (a major triad, note-block notes 12, 16 and 19) three
     * ticks apart: 0.3 seconds and its ring. No other sound of the mod uses this instrument, and it is no totem pop.
     */
    static final List<ClientMelody.Note> TUNE = List.of(
            new ClientMelody.Note(0, SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE, 1f, NoteBlock.getPitchFromNote(12)),
            new ClientMelody.Note(3, SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE, 1f, NoteBlock.getPitchFromNote(16)),
            new ClientMelody.Note(6, SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE, 1f, NoteBlock.getPitchFromNote(19)));

    private TotemHerald() {}

    /** The commit listener ({@code RoundRuntime.applyPlayers}); {@code releases} is the transition's own record. */
    public static void onCommitted(MinecraftServer server, String eventType, RoundSnapshot before, RoundSnapshot after,
                                   Map<UUID, TotemDrop.Release> releases) {
        if (!before.roundId().equals(after.roundId())) {
            ClientMelody.cancel(server, TUNE_KEY);
            return;
        }
        for (var claim : TotemClaims.of(eventType, before, after, releases)) {
            Notices.herald(server, TotemClaims.line(claim, name(after, claim.gainer()), name(after, claim.owner())));
            for (var player : server.getPlayerList().getPlayers()) ClientMelody.play(player, TUNE_KEY, TUNE);
            if (!claim.monster()) tellGain(server, before, after, claim.gainer());
        }
    }

    /**
     * That the totem now blesses a human gainer, with the bounty when this gain raised it; also for a gain no claim
     * names (an administrator's grant, told from {@code CampArrivals}). When the same gain made the gainer
     * the top bounty, the one line says that too: the bounty board's own notice would come a moment later and push this
     * one off the action bar, so the board takes it as told ({@link BountyRuntime#takeLeaderNotice}).
     */
    public static void tellGain(MinecraftServer server, RoundSnapshot before, RoundSnapshot after, UUID gainer) {
        var player = server.getPlayerList().getPlayer(gainer);
        Participant old = before.participants().get(gainer), now = after.participants().get(gainer);
        if (player == null || old == null || now == null) return;
        boolean top = !Bounty.standing(before.rules(), before.participants(), gainer).leader()
                && Bounty.standing(after.rules(), after.participants(), gainer).leader()
                && BountyRuntime.takeLeaderNotice(player, now.lifeSequence());
        Notices.hint(player, TotemClaims.gainHint(Bounty.stars(before.rules(), old), Bounty.stars(after.rules(), now), top));
    }

    private static String name(RoundSnapshot round, UUID id) {
        var p = round.participants().get(id);
        return p == null ? "?" : p.name();
    }
}
