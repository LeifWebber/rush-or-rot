package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.List;

/** Who a lobby pack credits (design 作者展位 2): its authors and its co-authors, either may be empty. */
public record PackCredits(List<Credit> authors, List<Credit> coauthors) {
    public static final PackCredits EMPTY = new PackCredits(List.of(), List.of());

    public PackCredits {
        authors = authors == null ? List.of() : List.copyOf(authors);
        coauthors = coauthors == null ? List.of() : List.copyOf(coauthors);
    }

    /** Everyone known by one name only, all authors: {@link Credit#named}. */
    public static PackCredits authors(List<String> names) {
        return new PackCredits(names.stream().map(Credit::named).toList(), List.of());
    }

    /** The authors, then the co-authors. */
    public List<Credit> all() {
        var all = new ArrayList<Credit>(authors.size() + coauthors.size());
        all.addAll(authors);
        all.addAll(coauthors);
        return List.copyOf(all);
    }

    /** What every screen shows: each name, authors first. */
    public List<String> names() { return all().stream().map(Credit::name).toList(); }

    public int size() { return authors.size() + coauthors.size(); }

    public boolean isEmpty() { return authors.isEmpty() && coauthors.isEmpty(); }
}
