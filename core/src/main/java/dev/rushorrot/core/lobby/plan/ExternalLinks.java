package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The web addresses a lobby pack's pages open (design 自定义假人 6.3, 7): what installing lists to the workshop's
 * admins, and what publishing counts, so nobody carries a stranger's links into their camp unawares.
 */
public final class ExternalLinks {
    private ExternalLinks() {}

    /**
     * Every address a web-address button of the pack opens, each once, in the order met: the authors' pages, the
     * co-authors', then each figure's in {@code plan}'s order.
     */
    public static List<String> of(PackCredits credits, LobbyPlan plan) {
        var pages = new ArrayList<PersonPage>();
        for (var credit : credits.all()) pages.add(credit.page());
        for (var figure : plan.figures()) pages.add(figure.who().page());
        var out = new LinkedHashSet<String>();
        for (var page : pages)
            for (var button : page.links()) out.add(button.value());
        return List.copyOf(out);
    }
}
