package dev.rushorrot.lobby;

/**
 * How one kind of goods the wallet counts by the piece shows as native items in the camp backpack and the locker, and
 * how many pieces a move of items between the two stands for (docs/plan/流浪商人与绿宝石.md 第 5 节). Free of Minecraft,
 * so the arithmetic is tested on its own.
 *
 * <p>A piece is {@code unit} items (a bundle of tipped arrows is several, an egg or a key one), shown in one stack of at
 * most {@code maxStack}. While all the pieces fit, the stack's count tells them and any whole number of pieces moves;
 * once they do not (a bottle of which the stack holds one), the stack stands for them all and moves only whole, its
 * description telling how many there are.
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
     * How many of the {@code pieces} shown in one place {@code items} items taken from there stand for.
     *
     * @return the pieces moved, or a refusal when the items are no whole number of pieces
     */
    Moved moved(int pieces, int items) {
        if (items <= 0 || items > items(pieces)) throw new IllegalArgumentException("Moved " + items + " of " + items(pieces));
        if (whole(pieces)) return items == items(pieces) ? Moved.of(pieces) : Moved.refused(WHOLE);
        return items % unit == 0 ? Moved.of(items / unit) : Moved.refused(BUNDLES);
    }

    /** The pieces a move stands for, or why it stands for none. */
    record Moved(int pieces, String refusal) {
        static Moved of(int pieces) { return new Moved(pieces, null); }
        static Moved refused(String why) { return new Moved(0, why); }
        boolean refused() { return refusal != null; }
    }
}
