package dev.rushorrot.core.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.*;

/**
 * Who a draft credits when it is published (design 作者展位 2.2). Until someone edits the credits or the draft
 * revises a pack, {@code credits} is null and the credits follow the participants: the first to enter is the author,
 * everyone after a co-author. Otherwise they are the edited (or inherited) credits, and of the participants only
 * those not in {@code known} and not credited yet are added, as co-authors; {@code known} holds who took part when the
 * credits were edited, so a participant the editor removed stays removed.
 */
public record DraftCredits(PackCredits credits, Set<UUID> known) {
    /** Never edited: everyone who took part. */
    public static final DraftCredits FOLLOW = new DraftCredits(null, Set.of());

    public DraftCredits {
        known = known == null ? Set.of() : Set.copyOf(known);
    }

    /**
     * Credits starting from {@code credits}, as when a draft revises someone else's pack: its authors and co-authors
     * keep their places, ids and skins; every participant not among them is added as a co-author.
     */
    public static DraftCredits seeded(PackCredits credits) { return new DraftCredits(credits, Set.of()); }

    /** The credits as just edited, with everyone who took part so far counted as seen by the editor. */
    public static DraftCredits edited(PackCredits credits, Collection<UUID> participantIds) {
        return new DraftCredits(credits, new HashSet<>(participantIds));
    }

    /** A participant as the credits see them: {@code skin} as they last entered the draft, null when unknown. */
    public record Contributor(UUID id, String name, PlayerSkin skin) {
        public Contributor { Objects.requireNonNull(id); Objects.requireNonNull(name); }
        Credit credit() { return new Credit(name, name, id, skin); }
    }

    /**
     * The credits to publish: following the participants, or the stored credits with each participant not yet seen
     * by an edit and not already credited added as a co-author; without repeats, at most {@link PackManifest#MAX_AUTHORS}.
     */
    public PackCredits resolve(List<Contributor> participants) {
        var authors = new ArrayList<Credit>();
        var coauthors = new ArrayList<Credit>();
        if (credits == null) {
            for (var participant : participants) (authors.isEmpty() ? authors : coauthors).add(participant.credit());
        } else {
            authors.addAll(credits.authors());
            coauthors.addAll(credits.coauthors());
            for (var participant : participants) {
                if (known.contains(participant.id())) continue;
                var credited = new PackCredits(authors, coauthors).all().stream().anyMatch(c -> is(c, participant));
                if (!credited) coauthors.add(participant.credit());
            }
        }
        return distinct(new PackCredits(authors, coauthors));
    }

    /** Whether {@code credit} names {@code participant}: by id once known, else by account regardless of case. */
    private static boolean is(Credit credit, Contributor participant) {
        if (credit.id() != null) return credit.id().equals(participant.id());
        return credit.account() != null && credit.account().equalsIgnoreCase(participant.name());
    }

    /**
     * {@code credits} without repeats (a second line of the same name and account, or of the same player), the first
     * kept, cut to {@link PackManifest#MAX_AUTHORS} with authors first.
     */
    public static PackCredits distinct(PackCredits credits) { return distinct(credits, PackManifest.MAX_AUTHORS); }

    /** {@code credits} without repeats, as {@link #distinct(PackCredits)}, at most {@code max}. */
    public static PackCredits distinct(PackCredits credits, int max) {
        var seen = new ArrayList<Credit>();
        var authors = new ArrayList<Credit>();
        var coauthors = new ArrayList<Credit>();
        for (int group = 0; group < 2; group++)
            for (var credit : group == 0 ? credits.authors() : credits.coauthors()) {
                if (seen.size() >= max) break;
                if (seen.stream().anyMatch(c -> c.sameLine(credit) || c.id() != null && c.id().equals(credit.id()))) continue;
                seen.add(credit);
                (group == 0 ? authors : coauthors).add(credit);
            }
        return new PackCredits(authors, coauthors);
    }

    /**
     * The credits a publish writes once everyone has been looked for (design 2.3): a credit nobody was found for keeps
     * no skin (it shows the default, as the publish warns), and the same player credited twice, which only finding
     * them can reveal, keeps the first place only, authors first ({@link #distinct}), so nobody takes two stands and the
     * same credits publish the same every time.
     */
    public static PackCredits published(PackCredits found) {
        java.util.function.Function<List<Credit>, List<Credit>> settle =
                list -> list.stream().map(c -> c.id() == null && c.skin() != null ? c.withIdentity(null, null) : c).toList();
        return distinct(new PackCredits(settle.apply(found.authors()), settle.apply(found.coauthors())));
    }

    /**
     * {@code read} with who each credit was {@code before}: a credit without an id takes the id and skin of the first
     * credit of {@code before} with the same name and account.
     */
    public static PackCredits reconcile(PackCredits read, PackCredits before) {
        return new PackCredits(reconcile(read.authors(), before), reconcile(read.coauthors(), before));
    }

    private static List<Credit> reconcile(List<Credit> read, PackCredits before) {
        var out = new ArrayList<Credit>(read.size());
        for (var credit : read) {
            var known = credit.id() != null ? null
                    : before.all().stream().filter(c -> c.sameLine(credit) && (c.id() != null || c.skin() != null)).findFirst().orElse(null);
            out.add(known == null ? credit : credit.withIdentity(known.id(), known.skin()));
        }
        return out;
    }

    /**
     * {@code credits} with the draft's participants found in them: a credit without an id whose account is a
     * participant's name (regardless of case) becomes that participant, with their skin; a credit that already is a
     * participant takes their latest skin. Found this way, an offline server credits its builders too.
     */
    public static PackCredits matchParticipants(PackCredits credits, List<Contributor> participants) {
        return new PackCredits(match(credits.authors(), participants), match(credits.coauthors(), participants));
    }

    private static List<Credit> match(List<Credit> credits, List<Contributor> participants) {
        var out = new ArrayList<Credit>(credits.size());
        for (var credit : credits) out.add(matchParticipant(credit, participants));
        return out;
    }

    /**
     * {@code credit} found among {@code participants} as {@link #matchParticipants} finds a credit, or as it was: also how
     * a published custom figure is found (design 自定义假人 3).
     */
    public static Credit matchParticipant(Credit credit, List<Contributor> participants) {
        var participant = participants.stream().filter(p -> is(credit, p)).findFirst().orElse(null);
        return participant == null ? credit : credit.withIdentity(participant.id(), participant.skin() != null ? participant.skin() : credit.skin());
    }

    /**
     * These credits with the ids and skins a publish found ({@code published}) filled in where a credit has none yet
     * ({@link #reconcile}): the next publish uses them instead of looking the same names up again. Following credits
     * already carry their participants' ids, so they stay as they are.
     */
    public DraftCredits withIdentities(PackCredits published) {
        return credits == null ? this : new DraftCredits(reconcile(credits, published), known);
    }
}
