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
        if (!removedIds.isEmpty()) lines.add(removed + "移除：" + String.join("、", removedIds));
        if (clearedContainers > 0) lines.add(when + "清空 " + clearedContainers + " 个容器的物品：" + String.join("、", clearedIds));
        if (strippedTexts > 0) lines.add(when + "去掉 " + strippedTexts + " 处文字里的点击命令或选择器");
        return List.copyOf(lines);
    }

    public boolean isEmpty() { return removedBlocks == 0 && clearedContainers == 0 && strippedTexts == 0 && removedEntities == 0; }
}
