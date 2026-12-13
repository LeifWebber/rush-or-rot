package dev.rushorrot.lobby;

/**
 * How one kind of goods the wallet counts by the piece shows as native items in the camp backpack and the locker, and
 * how many pieces a stack of them stands for (docs/plan/流浪商人与绿宝石.md 第 5 节). Free of Minecraft, so the
 * arithmetic is tested on its own.
 *
 * <p>A piece is {@code unit} items (a bundle of tipped arrows is several, an egg or a key one), shown in one stack of at
 * most {@code maxStack}. While all the pieces fit, the stack's count tells them and any whole number of pieces moves;
 * once they do not (a bottle of which the stack holds one), the stack stands for them all and moves only whole: it
 * carries how many it stands for in itself ({@link #mark}), its description telling the player.
 *
 * @param unit     items per piece, at least 1
 * @param maxStack the native stack size, at least 1
 */
record LockerStacks(int unit, int maxStack) {
    /** Told when a bundle of tipped arrows, the only goods of several items per piece, is split. */
    static final String BUNDLES = "药箭按捆存取";
    /** Told when part of a stack that stands for more pieces than it shows is moved. */
    static final String WHOLE = "这件物资只能整份存取";

    LockerStacks {
        if (unit < 1 || maxStack < 1) throw new IllegalArgumentException("Invalid goods stack");
    }

    /** The items shown for {@code pieces}. */
    int items(int pieces) {
        if (pieces < 0) throw new IllegalArgumentException("Negative pieces");
        return (int) Math.min(maxStack, (long) unit * pieces);
    }

    /** Whether the stack showing {@code pieces} stands for more than it shows, so it moves only whole. */
    boolean whole(int pieces) { return (long) unit * pieces > maxStack; }

    /**
     * The pieces the stack showing {@code pieces} carries in itself: all of them for a {@linkplain #whole whole} stack,
     * none (0) for any other, which its count tells. Only a whole stack is marked, so stacks the count tells still
     * split and merge natively, and a whole one never merges with anything.
     */
    int mark(int pieces) { return whole(pieces) ? pieces : 0; }

    /**
     * How many pieces one stack of {@code items} stands for, {@code marked} being the pieces it carries in itself
     * ({@link #mark}, 0 for none). A stack the count tells is a whole number of pieces, or part of a bundle; a marked one
     * shows exactly what its mark does, or it is part of a whole stack split.
     *
     * @return the pieces, or a refusal when the stack is no whole number of pieces
     */
    Counted count(int items, int marked) {
        if (items <= 0 || marked < 0) throw new IllegalArgumentException("Counted " + items + " marked " + marked);
        if (marked > 0) return whole(marked) && items == items(marked) ? Counted.of(marked) : Counted.refused(WHOLE);
        return items % unit == 0 ? Counted.of(items / unit) : Counted.refused(BUNDLES);
    }

    /** The pieces a stack stands for, or why it stands for none. */
    record Counted(int pieces, String refusal) {
        static Counted of(int pieces) { return new Counted(pieces, null); }
        static Counted refused(String why) { return new Counted(0, why); }
        boolean refused() { return refusal != null; }
    }
}
