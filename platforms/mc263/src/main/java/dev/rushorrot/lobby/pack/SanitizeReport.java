package dev.rushorrot.lobby.pack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * What {@link TileSanitizer} took out. {@code removedIds} names the blocks and entities that were dropped for
 * being unsafe, for the "removed on install" warning; marker armor stands dropped on install are counted in
 * {@code removedEntities} but not named, since removing them is the point of installing. {@code clearedIds} names
 * the blocks and entities whose items were emptied ({@code clearedContainers} of them), only those that held some.
 */
public record SanitizeReport(int removedBlocks, int clearedContainers, int strippedTexts, int removedEntities, Set<String> removedIds,
                             Set<String> clearedIds) {
    public static final SanitizeReport EMPTY = new SanitizeReport(0, 0, 0, 0, Set.of(), Set.of());

    public SanitizeReport {
        removedIds = Collections.unmodifiableSortedSet(new TreeSet<>(removedIds));
        clearedIds = Collections.unmodifiableSortedSet(new TreeSet<>(clearedIds));
    }

    public SanitizeReport plus(SanitizeReport other) {
        var removed = new TreeSet<>(removedIds); removed.addAll(other.removedIds);
        var cleared = new TreeSet<>(clearedIds); cleared.addAll(other.clearedIds);
        return new SanitizeReport(removedBlocks + other.removedBlocks, clearedContainers + other.clearedContainers,
                strippedTexts + other.strippedTexts, removedEntities + other.removedEntities, removed, cleared);
    }

    /**
     * What publishing warns about, one line per kind (design 8): the unsafe content installing removes, the blocks
     * and entities whose items it empties (only those holding some), the texts it strips.
     */
    public List<String> installWarnings() { return lines("安装时将被", "安装时将"); }

    /** The same lines once an install did it, for the workshop's administrators: what it removed, emptied and stripped. */
    public List<String> installed() { return lines("安装时已", "安装时已"); }

    private List<String> lines(String removed, String when) {
        var lines = new ArrayList<String>();
        if (!removedIds.isEmpty()) lines.add(removed + "移除：" + listed(removedIds));
        if (clearedContainers > 0) lines.add(when + "清空 " + clearedContainers + " 个容器的物品：" + listed(clearedIds));
        if (strippedTexts > 0) lines.add(when + "去掉 " + strippedTexts + " 处文字里的点击命令或选择器");
        return List.copyOf(lines);
    }

    /** Ids a line names at most, then how many kinds there are in all. */
    static final int SHOWN_IDS = 8;
    /** Characters of one id a line shows at most: a stranger's pack may name anything, as long as it likes. */
    static final int SHOWN_ID_LENGTH = 64;
    /**
     * Characters a whole notice built from these lines keeps at most ({@link #capped}): far below what one chat message
     * can carry (a string of at most 65535 bytes once encoded), whatever the lines hold.
     */
    static final int MAX_NOTICE = 4000;

    /** {@code ids}, at most {@link #SHOWN_IDS} of them each cut to {@link #SHOWN_ID_LENGTH} characters, then {@code 等 N 种}. */
    static String listed(Set<String> ids) {
        var shown = ids.stream().limit(SHOWN_IDS).map(SanitizeReport::shown).toList();
        return String.join("、", shown) + (ids.size() > SHOWN_IDS ? " 等 " + ids.size() + " 种" : "");
    }

    private static String shown(String id) {
        var printable = id.codePoints().map(c -> Character.isISOControl(c) ? '?' : c)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return printable.codePointCount(0, printable.length()) <= SHOWN_ID_LENGTH ? printable
                : printable.substring(0, printable.offsetByCodePoints(0, SHOWN_ID_LENGTH)) + "…";
    }

    /** {@code notice} cut to {@link #MAX_NOTICE} characters, never inside a surrogate pair; a last guard for chat. */
    public static String capped(String notice) {
        if (notice.length() <= MAX_NOTICE) return notice;
        int end = Character.isHighSurrogate(notice.charAt(MAX_NOTICE - 1)) ? MAX_NOTICE - 1 : MAX_NOTICE;
        return notice.substring(0, end) + "…";
    }

    public boolean isEmpty() { return removedBlocks == 0 && clearedContainers == 0 && strippedTexts == 0 && removedEntities == 0; }
}
