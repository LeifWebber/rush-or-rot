package dev.rushorrot.core.lobby;

import dev.rushorrot.core.lobby.MerchantTalk.*;
import dev.rushorrot.core.text.RichText.*;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Camp monsters as the merchants see them, and a talk's text read back. */
final class MerchantTalkFixtures {
    private MerchantTalkFixtures() {}

    static MonsterWallet wallet(int coins, int emeralds, MonsterWallet.Dues dues) {
        return new MonsterWallet(coins, true, java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), List.of(), List.of(),
                0, java.util.Map.of(), "", 0, dev.rushorrot.core.round.CreeperTicket.NONE, 0, emeralds, java.util.Map.of(),
                java.util.Map.of(), dues);
    }

    /** A camp monster with {@code charges} totems, {@code dues} and {@code record}. */
    static Participant monster(int charges, MonsterWallet wallet, MerchantRecord record) {
        return monster(d -> { d.revivalCharges = charges; d.wallet = wallet; d.merchant = record; });
    }

    static Participant monster(Consumer<Participant.Draft> fields) {
        return Participant.of(new UUID(4, 2), "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.lifeSequence = 1; d.joinedAtChallengeNanos = 0;
            fields.accept(d);
        });
    }

    static MerchantRecord seen(MerchantRecord.Memo... memos) {
        var record = MerchantRecord.NONE;
        for (var memo : memos) record = record.with(memo);
        return record;
    }

    static Talk talk(Visit visit) { return ((Visit.Dialog) visit).talk(); }

    /** Each paragraph of {@code page} as its lines' plain words, a divider as "---". */
    static List<String> text(Page page) {
        return page.blocks().stream().flatMap(block -> switch (block) {
            case Divider ignored -> Stream.of("---");
            case Paragraph paragraph -> paragraph.lines().stream().map(Line::text);
        }).toList();
    }

    static Stream<Span> spans(Page page) {
        return page.blocks().stream().flatMap(block -> block instanceof Paragraph p ? p.lines().stream() : Stream.empty())
                .flatMap(line -> line.spans().stream());
    }
}
