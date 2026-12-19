package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The web addresses a lobby pack's pages open (design 自定义假人 6.3, 7): what installing lists to the workshop's
 * admins, and what publishing counts, so nobody carries a stranger's links into their camp unawares.
 */
public final class ExternalLinks {
    /** Addresses an install notice lists at most, then how many there are in all. */
    public static final int SHOWN = 10;

    private ExternalLinks() {}

    /**
     * What installing tells the workshop's administrators about {@code links} (design 7): how many, and the addresses,
     * at most {@link #SHOWN}; null when there are none, as then there is nothing to tell.
     */
    public static String notice(List<String> links) {
        if (links.isEmpty()) return null;
        var shown = String.join("、", links.subList(0, Math.min(SHOWN, links.size())));
        return "这个大厅带 " + links.size() + " 个外部链接：" + shown + (links.size() > SHOWN ? " 等 " + links.size() + " 个" : "");
    }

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
