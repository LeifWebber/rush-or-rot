package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A monster's coins and purchases for this round. Purchased goods are durable orders, never
 * items: the camp only projects them, and a sortie receives exactly what deployment froze.
 *
 * @param bought       how many of each offer the monster still holds unused: waiting in {@code order}, in the locker
 *                     ({@code stored}), or out with the current sortie window ({@code active}, and what a parked body
 *                     holds), until the sortie ends. Drives the doubling price ladder and the purchase limits, so hoarding
 *                     never gets round them: opening a vault uses a key up, and a sortie's end voids what it carried
 *                     ({@link #endSortie}). Permanent upgrades stay here for the whole monster life and are never queued
 *                     in {@code order}; revival supplies count what waits for the life to come
 * @param order        paid goods waiting in the camp backpack, including unopened vault keys and goods only another
 *                     role carries: nothing bought is ever refunded, a sortie takes what its role can use
 * @param active       consumables frozen by the current deployment
 * @param gear         vault results waiting in the camp, each {@linkplain GearState worn, carried or stored}: a sortie
 *                     takes the worn and carried pieces its role can use and leaves the rest (see {@link #deploy})
 * @param activeGear   vault results carried by the current deployment, still worn or carried as they left the camp
 * @param sortieDamage per-human damage credit of the current or most recently ended deployment
 * @param parked       the platform's encoded body of a sortie paused by a deliberate return, empty when
 *                     none; a resumed deployment keeps it until the sortie parks again or ends
 * @param parkedGear   how many vault pieces the parked body set out with, counted toward {@link #MAX_CARRIED_GEAR}: each
 *                     deliberate return adds what its deployment carried (a resumed body still holds the earlier ones),
 *                     and only the sortie's true end clears it. Pieces broken or lost on the way are not taken back off,
 *                     on purpose: core never reads the body, so it stays a conservative upper bound. Always 0 without a
 *                     parked body
 * @param creeperTicket one paid creeper sortie and its grade; spent when the sortie truly ends and kept, grade and
 *                      all, on a deliberate return, a cancelled deployment, a disconnect or a change of role
 * @param sortieInvestment milli-coins actually paid for what the current or most recently ended deployment carries
 *                     (issue #106), so a round-long upgrade's tenth is exact; like {@code sortieDamage} it is reset
 *                     only by the next fresh deployment, so a slain body's worth can still read it
 * @param emeralds     the camp emeralds this player holds (docs/plan/复生补给解锁与商人对话.md 4): claimed from the
 *                     wandering trader after a human's death ({@link Claim#DEATH_EMERALDS}), from the witch as a rebate
 *                     ({@link Claim#REBATE}), or exchanged for coins at her ({@link #exchange}); spent only at the wandering
 *                     trader, on revival supplies. Never given away; a monster's death keeps them and a revival empties
 *                     them with the rest of the wallet. Saturates at {@link Integer#MAX_VALUE}
 * @param sortieGather per-human hits the skeleton's gathering skill ({@link BowSkill#GATHER}) counted in the current or
 *                     most recently ended deployment, under {@link MonsterCoins#GATHER_CAP}. Kept apart from
 *                     {@code sortieDamage} and reset with it, but never part of the monster's worth
 * @param stored       {@linkplain ShopOffer#storable carried goods and keys} put in the camp locker: they stay behind on
 *                     sorties and through a monster's death, and leave only by being taken out ({@link #moveGoods}). A
 *                     revival empties them with the rest of the wallet
 * @param dues         what the camp's merchants owe this monster life ({@link Dues}); a revival voids it with the rest of
 *                     the wallet
 */
public record MonsterWallet(int coins, boolean roleChosen,
                            Map<ShopOffer, Integer> bought, Map<ShopOffer, Integer> order,
                            Map<ShopOffer, Integer> active, List<GearPiece> gear, List<GearPiece> activeGear,
                            int nextGearSerial, Map<UUID, DamageCredit> sortieDamage, String parked, int parkedGear,
                            CreeperTicket creeperTicket, long sortieInvestment, int emeralds,
                            Map<UUID, DamageCredit> sortieGather, Map<ShopOffer, Integer> stored, Dues dues) {
    /**
     * The camp locker's capacity: a native large chest. Each stored vault piece takes a slot, and each kind of stored
     * goods one slot however many of it there are ({@link #lockerUsed}).
     */
    public static final int LOCKER_SLOTS = 54;
    /**
     * How many vault pieces a camp monster keeps outside the locker, worn or carried, those its parked body set out with
     * included: what a sortie's backpack has room for. Only opening a vault and taking a piece out are refused beyond it.
     */
    public static final int MAX_CARRIED_GEAR = 16;
    /**
     * Only a defensive bound for decoding and validation, never a rule of play: the backpack and the locker are what
     * limit how much gear a monster keeps.
     */
    public static final int MAX_GEAR_RECORDS = 1024;
    public static final int MAX_GEAR_TEXT = 8192;
    public static final int MAX_DAMAGE_VICTIMS = 256;
    public static final int MAX_PARKED_TEXT = 65_536;
    public static final MonsterWallet EMPTY = new MonsterWallet(0, false, Map.of(), Map.of(), Map.of(),
            List.of(), List.of(), 0, Map.of());

    public enum GearSlot {
        HEAD, CHEST, LEGS, FEET, MAINHAND;

        public boolean armor() { return this != MAINHAND; }
    }

    /**
     * Where a vault piece waits. In the camp a worn piece is on the body, a carried one in the backpack and a stored one
     * in the locker; a sortie wears the worn pieces its role can use, carries the carried ones as spares and leaves the
     * stored ones behind. A piece is opened carried, and a weapon is never worn: a sortie holds the newest one its role
     * can use.
     */
    public enum GearState { WORN, CARRIED, STORED }

    /** A camp monster's change of one vault piece's {@link GearState}. */
    public enum GearMove {
        /** Put on, from the backpack or the locker; the piece that slot wore goes to the backpack. */
        WEAR("GEAR_WORN"),
        /** Taken off into the backpack; the next sortie wears no vault armour in that slot. */
        UNWEAR("GEAR_TAKEN_OFF"),
        /** Put in the locker, from the body or the backpack. */
        STORE("GEAR_STORED"),
        /** Taken out of the locker into the backpack. */
        RETRIEVE("GEAR_RETRIEVED");

        private final String event;

        GearMove(String event) { this.event = event; }

        /** The round event type recording this move. */
        public String event() { return event; }
    }

    /** A camp monster's move of some of one kind of {@linkplain ShopOffer#storable storable goods} into or out of the locker. */
    public enum GoodsMove {
        /** From the camp backpack ({@code order}) into the locker ({@code stored}). */
        STORE("GOODS_STORED"),
        /** From the locker back into the camp backpack. */
        RETRIEVE("GOODS_RETRIEVED");

        private final String event;

        GoodsMove(String event) { this.event = event; }

        /** The round event type recording this move. */
        public String event() { return event; }
    }

    /**
     * {@code item} is the platform's encoded native stack; core never interprets it. {@code paid} is the whole coins
     * the key that opened it cost, counted as investment by the sortie that carries it. {@code serial} is unique within
     * the wallet and orders the pieces by when they were opened. A weapon is never {@link GearState#WORN}.
     */
    public record GearPiece(int serial, GearSlot slot, Set<MonsterRole> roles, String item, int paid, GearState state) {
        public GearPiece {
            Objects.requireNonNull(slot); Objects.requireNonNull(item); Objects.requireNonNull(state);
            roles = Set.copyOf(roles);
            if (serial < 0 || roles.isEmpty() || item.isEmpty() || item.length() > MAX_GEAR_TEXT || paid < 0
                    || state == GearState.WORN && !slot.armor()) {
                throw new IllegalArgumentException("Invalid vault gear");
            }
        }

        /** A piece just opened: it waits in the backpack. */
        public GearPiece(int serial, GearSlot slot, Set<MonsterRole> roles, String item, int paid) {
            this(serial, slot, roles, item, paid, GearState.CARRIED);
        }

        public boolean wearableBy(MonsterRole role) { return roles.contains(role); }
        public boolean worn() { return state == GearState.WORN; }
        public boolean stored() { return state == GearState.STORED; }

        public GearPiece withState(GearState newState) {
            return newState == state ? this : new GearPiece(serial, slot, roles, item, paid, newState);
        }
    }

    /** Milli-health counted toward the per-human cap, its bounty-weighted value, and whole coins paid. */
    public record DamageCredit(long countedMilli, long weightedMilli, int paid) {
        public DamageCredit {
            if (countedMilli < 0 || weightedMilli < 0 || paid < 0) throw new IllegalArgumentException("Invalid damage credit");
        }
    }

    /**
     * What the camp's merchants owe one monster life (docs/plan/复生补给解锁与商人对话.md 4). Nothing a death grants enters
     * the wallet by itself: it waits here until the player claims it from the merchant face to face.
     *
     * @param stars           the bounty stars the human died with, which the merchants name when they hand the money over;
     *                        0 only when nothing was ever granted by a death
     * @param starterCoins    the coin fund ({@link MonsterCoins#starter}) waiting at the witch; never granted to a human that
     *                        died holding a revival totem, and never left waiting beside one ({@link Participant})
     * @param starterEmeralds the emeralds of the human life just lost ({@link Emeralds#starter}), waiting at the trader
     * @param spent           monster coins this life spent at the witch and the creeper booth: what her rebate is reckoned
     *                        on. Her totem trade and the coin exchange are not spending. Saturates at
     *                        {@link Integer#MAX_VALUE}
     * @param rebated         rebate emeralds this life already claimed, never above what {@code spent} earns
     */
    public record Dues(int stars, int starterCoins, int starterEmeralds, int spent, int rebated) {
        public static final Dues NONE = new Dues(0, 0, 0, 0, 0);

        public Dues {
            if (stars < 0 || stars > Bounty.MAX_STARS || starterCoins < 0 || starterEmeralds < 0 || spent < 0 || rebated < 0
                    || rebated > spent / Emeralds.COINS_PER_EMERALD || stars == 0 && (starterCoins > 0 || starterEmeralds > 0)) {
                throw new IllegalArgumentException("Invalid merchant dues");
            }
        }

        /** The rebate the witch still owes: one emerald per {@link Emeralds#COINS_PER_EMERALD} coins spent, odd ones dropped. */
        public int rebate() { return spent / Emeralds.COINS_PER_EMERALD - rebated; }

        /** How much of {@code claim} waits. */
        public int owed(Claim claim) {
            return switch (Objects.requireNonNull(claim)) {
                case STARTER_FUND -> starterCoins;
                case DEATH_EMERALDS -> starterEmeralds;
                case REBATE -> rebate();
            };
        }

        Dues paid(Claim claim) {
            return switch (claim) {
                case STARTER_FUND -> new Dues(stars, 0, starterEmeralds, spent, rebated);
                case DEATH_EMERALDS -> new Dues(stars, starterCoins, 0, spent, rebated);
                case REBATE -> new Dues(stars, starterCoins, starterEmeralds, spent, rebated + rebate());
            };
        }

        Dues spending(int coins) {
            return new Dues(stars, starterCoins, starterEmeralds, (int) Math.min(Integer.MAX_VALUE, (long) spent + coins), rebated);
        }
    }

    public MonsterWallet {
        Objects.requireNonNull(dues);
        bought = counts(bought); order = counts(order); active = counts(active); stored = counts(stored);
        gear = List.copyOf(gear); activeGear = List.copyOf(activeGear);
        sortieDamage = Map.copyOf(sortieDamage);
        sortieGather = Map.copyOf(sortieGather);
        Objects.requireNonNull(parked); Objects.requireNonNull(creeperTicket);
        if (coins < 0 || nextGearSerial < 0 || gear.size() + activeGear.size() > MAX_GEAR_RECORDS
                || sortieDamage.size() > MAX_DAMAGE_VICTIMS || sortieGather.size() > MAX_DAMAGE_VICTIMS || parked.length() > MAX_PARKED_TEXT || sortieInvestment < 0
                || emeralds < 0 || parkedGear < 0 || parkedGear > 0 && parked.isEmpty()) {
            throw new IllegalArgumentException("Invalid monster wallet");
        }
        // The revival turns these into the merchant record's supplies, which holds no more of one (MerchantRecord).
        if (order.entrySet().stream().anyMatch(paid -> paid.getKey().revival()
                && paid.getValue() > dev.rushorrot.core.config.RulesConfig.MAX_OFFER_LIMIT)) {
            throw new IllegalArgumentException("More of a revival supply than any rules sell");
        }
        if (active.keySet().stream().anyMatch(ShopOffer::key)) {
            throw new IllegalArgumentException("Vault keys are never carried into a sortie");
        }
        if (!stored.keySet().stream().allMatch(ShopOffer::storable)) {
            throw new IllegalArgumentException("The locker takes only carried goods and keys");
        }
        if (gear.stream().filter(GearPiece::stored).count() + stored.size() > LOCKER_SLOTS) {
            throw new IllegalArgumentException("Locker overfull");
        }
        if (activeGear.stream().anyMatch(GearPiece::stored)) throw new IllegalArgumentException("Stored gear never rides a sortie");
        requireOneWornPerSlot(gear); requireOneWornPerSlot(activeGear);
    }

    /** Armour is shared by the roles that wear it, so a slot holds one worn piece whichever role is chosen. */
    private static void requireOneWornPerSlot(List<GearPiece> pieces) {
        var worn = java.util.EnumSet.noneOf(GearSlot.class);
        for (var piece : pieces) {
            if (piece.worn() && !worn.add(piece.slot())) throw new IllegalArgumentException("Two worn pieces in one slot");
        }
    }

    /** A wallet the merchants owe nothing. */
    public MonsterWallet(int coins, boolean roleChosen, Map<ShopOffer, Integer> bought, Map<ShopOffer, Integer> order,
                         Map<ShopOffer, Integer> active, List<GearPiece> gear, List<GearPiece> activeGear,
                         int nextGearSerial, Map<UUID, DamageCredit> sortieDamage, String parked, int parkedGear,
                         CreeperTicket creeperTicket, long sortieInvestment, int emeralds,
                         Map<UUID, DamageCredit> sortieGather, Map<ShopOffer, Integer> stored) {
        this(coins, roleChosen, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage, parked, parkedGear,
                creeperTicket, sortieInvestment, emeralds, sortieGather, stored, Dues.NONE);
    }

    /** A wallet with nothing but vault gear in the locker, as kept before the locker took goods. */
    public MonsterWallet(int coins, boolean roleChosen, Map<ShopOffer, Integer> bought, Map<ShopOffer, Integer> order,
                         Map<ShopOffer, Integer> active, List<GearPiece> gear, List<GearPiece> activeGear,
                         int nextGearSerial, Map<UUID, DamageCredit> sortieDamage, String parked, int parkedGear,
                         CreeperTicket creeperTicket, long sortieInvestment, int emeralds,
                         Map<UUID, DamageCredit> sortieGather) {
        this(coins, roleChosen, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage, parked, parkedGear,
                creeperTicket, sortieInvestment, emeralds, sortieGather, Map.of());
    }

    /** A wallet without gathered hits, as stored before the skeleton's bow upgrades. */
    public MonsterWallet(int coins, boolean roleChosen, Map<ShopOffer, Integer> bought, Map<ShopOffer, Integer> order,
                         Map<ShopOffer, Integer> active, List<GearPiece> gear, List<GearPiece> activeGear,
                         int nextGearSerial, Map<UUID, DamageCredit> sortieDamage, String parked, int parkedGear,
                         CreeperTicket creeperTicket, long sortieInvestment, int emeralds) {
        this(coins, roleChosen, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage, parked, parkedGear,
                creeperTicket, sortieInvestment, emeralds, Map.of());
    }

    /** A wallet with no paused sortie, as stored before deliberate returns could pause one. */
    public MonsterWallet(int coins, boolean roleChosen, Map<ShopOffer, Integer> bought, Map<ShopOffer, Integer> order,
                         Map<ShopOffer, Integer> active, List<GearPiece> gear, List<GearPiece> activeGear,
                         int nextGearSerial, Map<UUID, DamageCredit> sortieDamage) {
        this(coins, roleChosen, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage, "", 0, CreeperTicket.NONE, 0, 0);
    }

    /** A wallet without a paid creeper ticket whose parked body, if any, set out with no vault gear. */
    public MonsterWallet(int coins, boolean roleChosen, Map<ShopOffer, Integer> bought, Map<ShopOffer, Integer> order,
                         Map<ShopOffer, Integer> active, List<GearPiece> gear, List<GearPiece> activeGear,
                         int nextGearSerial, Map<UUID, DamageCredit> sortieDamage, String parked) {
        this(coins, roleChosen, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage, parked, 0, CreeperTicket.NONE, 0, 0);
    }

    private static Map<ShopOffer, Integer> counts(Map<ShopOffer, Integer> source) {
        var copy = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
        source.forEach((offer, count) -> {
            Objects.requireNonNull(offer);
            if (count == null || count < 0) throw new IllegalArgumentException("Invalid offer count");
            if (count > 0) copy.put(offer, count);
        });
        return Map.copyOf(copy);
    }

    public int bought(ShopOffer offer) { return bought.getOrDefault(offer, 0); }
    public int ordered(ShopOffer offer) { return order.getOrDefault(offer, 0); }
    public int carried(ShopOffer offer) { return active.getOrDefault(offer, 0); }
    /** How many of {@code offer} wait in the locker. */
    public int stored(ShopOffer offer) { return stored.getOrDefault(offer, 0); }
    public boolean hasParkedBody() { return !parked.isEmpty(); }

    /** The locker slots taken, of {@link #LOCKER_SLOTS}: one per stored vault piece, one per kind of stored goods. */
    public int lockerUsed() {
        return Math.toIntExact(gear.stream().filter(GearPiece::stored).count() + stored.size());
    }

    /** Whether any revival supply waits for the human life the altar starts next. */
    public boolean revivalSupplied() { return order.keySet().stream().anyMatch(ShopOffer::revival); }

    /** The balance {@code currency} is paid from: coins at the witch, emeralds at the wandering trader. */
    public int balance(ShopOffer.Currency currency) {
        return switch (currency) {
            case COINS -> coins;
            case EMERALDS -> emeralds;
        };
    }

    private MonsterWallet with(int newCoins, boolean chosen, Map<ShopOffer, Integer> newBought,
                               Map<ShopOffer, Integer> newOrder, Map<ShopOffer, Integer> newActive,
                               List<GearPiece> newGear, List<GearPiece> newActiveGear, int serial,
                               Map<UUID, DamageCredit> damage) {
        return new MonsterWallet(newCoins, chosen, newBought, newOrder, newActive, newGear, newActiveGear,
                serial, damage, parked, parkedGear, creeperTicket, sortieInvestment, emeralds, sortieGather, stored, dues);
    }

    private MonsterWallet withEmeralds(int total) {
        return new MonsterWallet(coins, roleChosen, bought, order, active, gear, activeGear,
                nextGearSerial, sortieDamage, parked, parkedGear, creeperTicket, sortieInvestment, total, sortieGather, stored, dues);
    }

    /** {@code amount} more emeralds, saturating at {@link Integer#MAX_VALUE}. */
    public MonsterWallet creditEmeralds(int amount) {
        if (amount < 0) throw new IllegalArgumentException("Negative emerald credit");
        if (amount == 0) return this;
        return withEmeralds((int) Math.min(Integer.MAX_VALUE, (long) emeralds + amount));
    }

    /** Takes only emeralds, as an administrator does; nothing else in the wallet changes. */
    public MonsterWallet spendEmeralds(int amount) {
        if (amount <= 0 || amount > emeralds) throw new IllegalArgumentException("绿宝石数量不足或无效。");
        return withEmeralds(emeralds - amount);
    }

    private MonsterWallet withDues(Dues value) {
        return new MonsterWallet(coins, roleChosen, bought, order, active, gear, activeGear,
                nextGearSerial, sortieDamage, parked, parkedGear, creeperTicket, sortieInvestment, emeralds, sortieGather, stored, value);
    }

    /** {@code coins} spent at the witch or the creeper booth: what her rebate and her totem trade are reckoned on. */
    private MonsterWallet spent(int coinsSpent) {
        return coinsSpent == 0 ? this : withDues(dues.spending(coinsSpent));
    }

    /**
     * Takes what {@code claim} owes into the wallet: the coin fund into the coins, the death's emeralds and the rebate into
     * the emeralds. Refused with {@link Refusal#NOTHING_TO_CLAIM} when nothing waits. Who may claim it where is the
     * engine's ({@link RoundEngine#proposeMerchantClaim}).
     */
    public MonsterWallet claim(Claim claim) {
        int amount = dues.owed(claim);
        if (amount == 0) throw new Refusal.Exception(Refusal.NOTHING_TO_CLAIM, "没有可领取的" + claim.title() + "。");
        var paid = withDues(dues.paid(claim));
        return claim == Claim.STARTER_FUND ? paid.credit(amount) : paid.creditEmeralds(amount);
    }

    /**
     * The witch's exchange (docs/plan/复生补给解锁与商人对话.md 3.7): {@code emeralds} emeralds for
     * {@link Emeralds#COINS_PER_EMERALD} coins each. Not spending: it earns no rebate and counts nothing toward her totem.
     */
    public MonsterWallet exchange(int emeraldCount) {
        if (emeraldCount <= 0) throw new IllegalArgumentException("Invalid exchange count");
        long price = (long) emeraldCount * Emeralds.COINS_PER_EMERALD;
        if (coins < price) {
            throw new Refusal.Exception(Refusal.NOT_ENOUGH_COINS, "怪物币不足：需要 " + price + "，现有 " + coins + "。");
        }
        return spendCoins((int) price).creditEmeralds(emeraldCount);
    }

    private MonsterWallet withInvestment(long investment) {
        return new MonsterWallet(coins, roleChosen, bought, order, active, gear, activeGear,
                nextGearSerial, sortieDamage, parked, parkedGear, creeperTicket, investment, emeralds, sortieGather, stored, dues);
    }

    private MonsterWallet withGather(Map<UUID, DamageCredit> gather) {
        return new MonsterWallet(coins, roleChosen, bought, order, active, gear, activeGear,
                nextGearSerial, sortieDamage, parked, parkedGear, creeperTicket, sortieInvestment, emeralds, gather, stored, dues);
    }

    private MonsterWallet withTicket(int newCoins, CreeperTicket ticket, long investment) {
        return new MonsterWallet(newCoins, roleChosen, bought, order, active, gear, activeGear,
                nextGearSerial, sortieDamage, parked, parkedGear, ticket, investment, emeralds, sortieGather, stored, dues);
    }

    public MonsterWallet credit(int amount) {
        if (amount < 0) throw new IllegalArgumentException("Negative coin credit");
        if (amount == 0) return this;
        return with((int) Math.min(Integer.MAX_VALUE, (long) coins + amount), roleChosen, bought,
                order, active, gear, activeGear, nextGearSerial, sortieDamage);
    }

    /** Transfer only the coins; purchase limits, queued goods and damage accounting stay intact. */
    public MonsterWallet spendCoins(int amount) {
        if (amount <= 0 || amount > coins) throw new IllegalArgumentException("怪物币数量不足或无效。");
        return with(coins - amount, roleChosen, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage);
    }

    /**
     * Every new monster life is owed the coin fund and the emeralds of the human life just lost, by the {@code stars} it
     * died with; neither enters the wallet until claimed ({@link #claim}). Revival already emptied the previous wallet.
     */
    public MonsterWallet becameMonster(int stars, int starter, int starterEmeralds) {
        var wallet = useCreeperTicket().withDues(new Dues(stars, starter, starterEmeralds, 0, 0));
        return wallet.with(wallet.coins, false, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage);
    }

    /**
     * Whether a sortie as {@code role} may set out: always, unless the role is a {@linkplain MonsterRole#paidSortie paid}
     * one whose ticket has not been bought.
     */
    public boolean sortieUnlocked(MonsterRole role) { return !role.paidSortie() || ticket(role).unlocked(); }

    /** Buys {@code role}'s paid sortie ticket at {@code price}; only a {@linkplain MonsterRole#paidSortie paid} role has one. */
    public MonsterWallet unlockSortie(MonsterRole role, int price) {
        ticket(role);
        return unlockCreeper(price);
    }

    /** A sortie as {@code role} truly ended: a paid role's ticket goes with it, its grade too. */
    public MonsterWallet spendSortie(MonsterRole role) {
        if (!role.paidSortie()) return this;
        ticket(role);
        return useCreeperTicket();
    }

    /**
     * The paid sortie ticket {@code role} holds: the seam where the generic unlock rule meets the one ticket kept.
     */
    // TODO: [Refactor] The wallet keeps a single paid sortie ticket, and it is the creeper's ({@link CreeperTicket#ROLE},
    //  with the creeper-only charge grade), because the creeper is the only role that needs unlocking. A second such role
    //  needs tickets kept per role (and a price key of its own beside coin.creeperUnlock): change the wallet's ticket into
    //  a per-role map and raise RoundSnapshotCodec.SCHEMA for the new encoding, instead of sharing this one.
    private CreeperTicket ticket(MonsterRole role) {
        if (!role.paidSortie()) throw new IllegalArgumentException(role + " needs no sortie ticket");
        if (role != CreeperTicket.ROLE) throw new IllegalStateException("Only the creeper's sortie ticket is kept, not " + role + "'s");
        return creeperTicket;
    }

    public MonsterWallet unlockCreeper(int price) {
        if (creeperTicket.unlocked()) throw new IllegalStateException("已经持有苦力怕出击资格。");
        if (price < 0) throw new IllegalArgumentException("苦力怕解锁价格不能为负数。");
        if (coins < price) throw new Refusal.Exception(Refusal.NOT_ENOUGH_COINS, "怪物币不足：需要 " + price + "，现有 " + coins + "。");
        return withTicket(coins - price, CreeperTicket.PLAIN, sortieInvestment).spent(price);
    }

    /**
     * Pays to charge an unlocked creeper ticket. Bought while a creeper sortie is paused, the charge rides the parked
     * body's resumption, which counts no {@linkplain #onceInvestment once-per-sortie investment}: it is counted now.
     */
    public MonsterWallet chargeCreeper(int price) {
        if (!creeperTicket.unlocked()) throw new IllegalStateException("请先解锁苦力怕。");
        if (creeperTicket.charged()) throw new IllegalStateException("苦力怕已经带电。");
        if (price < 0) throw new IllegalArgumentException("苦力怕带电价格不能为负数。");
        if (coins < price) throw new Refusal.Exception(Refusal.NOT_ENOUGH_COINS, "怪物币不足：需要 " + price + "，现有 " + coins + "。");
        long investment = hasParkedBody()
                ? Math.addExact(sortieInvestment, Math.multiplyExact(price, 1000L)) : sortieInvestment;
        return withTicket(coins - price, CreeperTicket.CHARGED, investment).spent(price);
    }

    /** Lightning charges an unlocked creeper for free, as it powers a native one; any other ticket is unchanged. */
    public MonsterWallet struckByLightning() {
        return creeperTicket == CreeperTicket.PLAIN ? withTicket(coins, CreeperTicket.CHARGED, sortieInvestment) : this;
    }

    public MonsterWallet useCreeperTicket() {
        if (creeperTicket == CreeperTicket.NONE) return this;
        return withTicket(coins, CreeperTicket.NONE, sortieInvestment);
    }

    public int nextPrice(RulesConfig rules, ShopOffer offer) {
        return MonsterCoins.price(rules, offer, ladderBought(offer));
    }

    /**
     * Purchases so far on {@code offer}'s {@linkplain ShopOffer#ladder price ladder}, of all its members: what prices the
     * next purchase of any of them. For an offer on a ladder of its own, {@link #bought(ShopOffer)}.
     */
    public int ladderBought(ShopOffer offer) {
        int total = 0;
        for (var member : offer.ladder()) total = Math.addExact(total, bought(member));
        return total;
    }

    public boolean soldOut(RulesConfig rules, ShopOffer offer) {
        return bought(offer) >= MonsterCoins.limit(rules, offer);
    }

    public MonsterWallet buy(RulesConfig rules, MonsterRole role, ShopOffer offer, int expectedPrice) {
        Objects.requireNonNull(role); Objects.requireNonNull(offer);
        // Revival supplies serve the human life to come, whichever monster bought them.
        if (!offer.revival() && !roleChosen) throw new IllegalStateException("请先在展位选择本次要化身的怪物。");
        if (!offer.revival() && !offer.sellableTo(role)) throw new IllegalStateException("女巫不向当前角色出售" + offer.title() + "。");
        if (soldOut(rules, offer)) throw new IllegalStateException(offer.title() + (offer.permanent() ? "已升到顶。" : offer.revival() ? "已经买满。" : "持有的已到上限。"));
        int price = nextPrice(rules, offer);
        if (price != expectedPrice) throw new IllegalStateException("价格已变化，请重新选择交易。");
        var newBought = add(bought, offer, 1);
        var newOrder = offer.permanent() ? order : add(order, offer, 1);
        // Revival supplies are the wandering trader's, paid in emeralds; everything else is the witch's, paid in coins and
        // counted as spending toward her rebate.
        if (offer.currency() == ShopOffer.Currency.EMERALDS) {
            if (emeralds < price) {
                throw new Refusal.Exception(Refusal.NOT_ENOUGH_EMERALDS, "绿宝石不足：需要 " + price + "，现有 " + emeralds + "。");
            }
            return new MonsterWallet(coins, roleChosen, newBought, newOrder, active, gear, activeGear, nextGearSerial,
                    sortieDamage, parked, parkedGear, creeperTicket, sortieInvestment, emeralds - price, sortieGather, stored, dues);
        }
        if (coins < price) throw new Refusal.Exception(Refusal.NOT_ENOUGH_COINS, "怪物币不足：需要 " + price + "，现有 " + coins + "。");
        return new MonsterWallet(coins - price, roleChosen, newBought, newOrder, active, gear, activeGear, nextGearSerial,
                sortieDamage, parked, parkedGear, creeperTicket, sortieInvestment, emeralds, sortieGather, stored, dues).spent(price);
    }

    /**
     * Pays the witch {@link TotemTrade#PRICE} coin for a revival totem from her stock. Not spending: it earns no rebate.
     * Whether the trade is open to this monster at all is the engine's ({@link TotemTrade#availability}).
     */
    public MonsterWallet tradeTotem() {
        if (coins < TotemTrade.PRICE) {
            throw new Refusal.Exception(Refusal.NOT_ENOUGH_COINS, "怪物币不足：需要 " + TotemTrade.PRICE + "，现有 " + coins + "。");
        }
        return spendCoins(TotemTrade.PRICE);
    }

    /**
     * The skeleton's bow upgrades this monster life bought (docs/plan/骷髅专武.md): each direction's level and the skills
     * earned. Bought in the camp only, so they hold still for a whole sortie.
     */
    public BowArms bowArms() {
        return new BowArms(BowArm.level(bought(ShopOffer.ARMS_ASSAULT)), BowArm.level(bought(ShopOffer.ARMS_STEADY)),
                BowArm.level(bought(ShopOffer.ARMS_HEAVY)));
    }

    /** Steps of a round-long upgrade bought so far. */
    public int owned(ShopOffer offer) {
        if (!offer.permanent()) throw new IllegalArgumentException("Not a permanent offer");
        return bought(offer);
    }

    /**
     * A committed role choice. Nothing is refunded: goods the new role cannot use stay in {@code order}, where only a
     * sortie as a role that carries them takes them ({@link #deploy}), so choosing that role again brings them back.
     */
    public MonsterWallet chooseRole() {
        return with(coins, true, bought, order, active, gear, activeGear, nextGearSerial, sortieDamage);
    }

    /**
     * A fresh piece always waits in the backpack: the monster decides what to put on. Only a key in the camp backpack
     * opens a vault, and it is used up: it no longer counts toward the key's purchase limit.
     */
    public MonsterWallet openVault(RulesConfig rules, ShopOffer key, GearSlot slot, Set<MonsterRole> roles, String item) {
        if (!key.key()) throw new IllegalArgumentException("Not a vault key");
        if (ordered(key) <= 0) {
            if (stored(key) > 0) throw new Refusal.Exception(Refusal.KEYS_STORED, "钥匙在寄存柜里，先取出来。");
            throw new IllegalStateException("没有可用的" + key.title() + "。");
        }
        if (carriedGear() >= MAX_CARRIED_GEAR)
            throw new IllegalStateException("随身的宝库装备已满 " + MAX_CARRIED_GEAR + " 件，请先存进寄存柜。");
        var newGear = new ArrayList<>(gear);
        // Keys are always flat-priced (ShopOffer#flatPrice), so the piece's price does not depend on which key opened it.
        newGear.add(new GearPiece(nextGearSerial, slot, roles, item, MonsterCoins.price(rules, key, 0), GearState.CARRIED));
        // A wallet decoded or built without the matching purchase still opens its key; the count only never goes negative.
        var newBought = bought(key) > 0 ? add(bought, key, -1) : bought;
        return with(coins, roleChosen, newBought, add(order, key, -1), active, newGear, activeGear,
                Math.addExact(nextGearSerial, 1), sortieDamage);
    }

    /** Applies one camp {@link GoodsMove} to {@code count} of {@code offer}. */
    public MonsterWallet moveGoods(ShopOffer offer, int count, GoodsMove move) {
        Objects.requireNonNull(offer); Objects.requireNonNull(move);
        if (!offer.storable()) throw new IllegalStateException("寄存柜只收宝库装备、出击物资和钥匙。");
        if (count <= 0) throw new IllegalArgumentException("Invalid goods count");
        return switch (move) {
            case STORE -> {
                if (ordered(offer) < count) throw new IllegalStateException("营地背包里没有这么多" + offer.title() + "。");
                if (stored(offer) == 0 && lockerUsed() >= LOCKER_SLOTS) throw new IllegalStateException("寄存柜满了。");
                yield withGoods(add(order, offer, -count), add(stored, offer, count));
            }
            case RETRIEVE -> {
                if (stored(offer) < count) throw new IllegalStateException("寄存柜里没有这么多" + offer.title() + "。");
                yield withGoods(add(order, offer, count), add(stored, offer, -count));
            }
        };
    }

    private MonsterWallet withGoods(Map<ShopOffer, Integer> newOrder, Map<ShopOffer, Integer> newStored) {
        return new MonsterWallet(coins, roleChosen, bought, newOrder, active, gear, activeGear, nextGearSerial,
                sortieDamage, parked, parkedGear, creeperTicket, sortieInvestment, emeralds, sortieGather, newStored, dues);
    }

    /** Applies one camp {@link GearMove} to the piece {@code serial}. */
    public MonsterWallet moveGear(int serial, GearMove move) {
        return switch (Objects.requireNonNull(move)) {
            case WEAR -> wearGear(serial);
            case UNWEAR -> unwearGear(serial);
            case STORE -> storeGear(serial);
            case RETRIEVE -> retrieveGear(serial);
        };
    }

    /**
     * The camp monster put {@code serial} on, from the backpack or the locker: what it wears in the camp is what its
     * next sortie wears, and the piece that slot wore goes to the backpack.
     */
    public MonsterWallet wearGear(int serial) {
        var chosen = campPiece(serial);
        if (!chosen.slot().armor()) throw new IllegalArgumentException("Only armour is worn");
        if (chosen.worn()) return this;
        return withGear(gear.stream().map(piece -> piece.serial() == serial ? piece.withState(GearState.WORN)
                : piece.worn() && piece.slot() == chosen.slot() ? piece.withState(GearState.CARRIED) : piece).toList());
    }

    /** The camp monster took {@code serial} off into the backpack; that slot stays bare of vault armour. */
    public MonsterWallet unwearGear(int serial) {
        if (!campPiece(serial).worn()) throw new IllegalStateException("这件装备没有穿在身上。");
        return withGearState(serial, GearState.CARRIED);
    }

    /** The camp monster put {@code serial} in the locker, from the body or the backpack; it stays behind on sorties. */
    public MonsterWallet storeGear(int serial) {
        if (campPiece(serial).stored()) throw new IllegalStateException("这件装备已经在寄存柜里。");
        if (lockerUsed() >= LOCKER_SLOTS) throw new IllegalStateException("寄存柜满了。");
        return withGearState(serial, GearState.STORED);
    }

    /** The camp monster took {@code serial} out of the locker into the backpack. */
    public MonsterWallet retrieveGear(int serial) {
        if (!campPiece(serial).stored()) throw new IllegalStateException("这件装备不在寄存柜里。");
        if (carriedGear() >= MAX_CARRIED_GEAR) throw new IllegalStateException("随身的宝库装备已满 " + MAX_CARRIED_GEAR + " 件。");
        return withGearState(serial, GearState.CARRIED);
    }

    /**
     * The vault pieces counted toward {@link #MAX_CARRIED_GEAR}: the camp's outside the locker, worn or carried, and
     * those the parked body set out with ({@link #parkedGear}), which a resumed sortie brings back.
     */
    public int carriedGear() { return campCarriedGear() + parkedGear; }

    /** The camp's vault pieces outside the locker, worn or carried: of {@link #carriedGear}, the ones the locker can take. */
    public int campCarriedGear() { return (int) gear.stream().filter(piece -> !piece.stored()).count(); }

    /** Only the camp's pieces move: those a sortie carries, or a parked body holds, are out of reach. */
    private GearPiece campPiece(int serial) {
        return gear.stream().filter(piece -> piece.serial() == serial).findFirst()
                .orElseThrow(() -> new IllegalStateException("营地里没有这件装备。"));
    }

    private MonsterWallet withGearState(int serial, GearState state) {
        return withGear(gear.stream().map(piece -> piece.serial() == serial ? piece.withState(state) : piece).toList());
    }

    private MonsterWallet withGear(List<GearPiece> newGear) {
        return with(coins, roleChosen, bought, order, active, newGear, activeGear, nextGearSerial, sortieDamage);
    }

    /**
     * The role's goods and the gear it can use, worn or carried, are frozen for this sortie, each piece keeping its
     * state. Unopened keys, goods only another role carries, everything in the locker and gear the role cannot use
     * stay in the camp.
     * Resuming a paused sortie freezes only what was bought since it paused, since the parked body
     * already holds the rest, and keeps the sortie's damage credit and investment.
     *
     * <p>Investment (issue #106) counts what was actually paid for what this deployment freezes, and on a fresh
     * deployment also the creeper's unlock and a {@link MonsterWorth#PERMANENT_PERMILLE share} of the role's round-long
     * upgrades. Revival supplies never ride a sortie and gifted eggs or armour never pass through the wallet, so neither
     * counts.
     */
    public MonsterWallet deploy(RulesConfig rules, MonsterRole role) {
        java.util.function.Predicate<GearPiece> taken = piece -> !piece.stored() && piece.wearableBy(role);
        var carriedGear = gear.stream().filter(taken).toList();
        var keptGear = gear.stream().filter(taken.negate()).toList();
        var carried = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
        var kept = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
        // Keys are sold to the roles that open vaults, but never ride a sortie: they wait in the camp for the next vault.
        order.forEach((offer, count) -> (offer.sellableTo(role) && !offer.key() ? carried : kept).put(offer, count));
        boolean fresh = !hasParkedBody();
        var deployed = with(coins, roleChosen, bought, kept, carried, keptGear, carriedGear,
                nextGearSerial, fresh ? Map.of() : sortieDamage).withGather(fresh ? Map.of() : sortieGather);
        long investment = Math.addExact(fresh ? 0 : sortieInvestment, deployed.frozenInvestment(rules));
        if (fresh) investment = Math.addExact(investment, deployed.onceInvestment(rules, role));
        return deployed.withInvestment(investment);
    }

    /**
     * Milli-coins counted for the goods and gear this deployment froze. Goods are counted by how many of each ride, never
     * by the ladder step each was bought at: {@code c} of an offer count as its steps {@code start} to {@code start + c - 1}
     * ({@link MonsterCoins#paid}), where {@code start} is how many of it this sortie window already has out, those a
     * parked body holds. A fresh sortie starts each ladder from its base price whatever waits in the camp or the locker,
     * and a resumption counts what was bought during the pause above what the parked body carried, as its price was.
     * Measured on the deployed wallet, so {@link #cancelDeploy} takes back exactly what was counted.
     */
    private long frozenInvestment(RulesConfig rules) {
        long milli = 0;
        for (var entry : active.entrySet()) {
            var offer = entry.getKey();
            int count = entry.getValue();
            int start = Math.max(0, bought(offer) - ordered(offer) - count - stored(offer));
            int paid = MonsterCoins.paid(rules, offer, Math.addExact(start, count), count);
            milli = Math.addExact(milli, Math.multiplyExact(paid, 1000L));
        }
        for (var piece : activeGear) milli = Math.addExact(milli, Math.multiplyExact(piece.paid(), 1000L));
        return milli;
    }

    /**
     * Milli-coins counted once per fresh sortie: the creeper's unlock and charge, and a share of the role's round-long
     * upgrades.
     */
    private long onceInvestment(RulesConfig rules, MonsterRole role) {
        long milli = 0;
        if (role.paidSortie() && sortieUnlocked(role)) {
            milli = Math.multiplyExact(MonsterCoins.creeperUnlockPrice(rules), 1000L);
            // A charge from lightning counts at the booth's price too, on purpose: worth reflects the threat a charged
            // creeper is, not what its owner happened to pay for the charge.
            if (creeperTicket.charged()) {
                milli = Math.addExact(milli, Math.multiplyExact(MonsterCoins.creeperChargePrice(rules), 1000L));
            }
        }
        int permille = rules.intValue(MonsterWorth.PERMANENT_PERMILLE);
        for (var offer : ShopOffer.values()) {
            // A shared ladder is counted once, by its first member: N purchases on it cost its first N steps.
            if (!offer.permanent() || !offer.sellableTo(role) || offer != offer.ladder().getFirst()) continue;
            int steps = ladderBought(offer);
            int paid = MonsterCoins.paid(rules, offer, steps, steps);
            milli = Math.addExact(milli, Math.multiplyExact((long) paid, permille));
        }
        return milli;
    }

    /**
     * Compensation for an outing that never opened: everything frozen returns to the camp. A cancelled fresh
     * deployment counts no investment; a cancelled resumption takes back only what it froze, measured before the
     * goods return to {@code order}, and its parked body still holds the gear it set out with ({@link #parkedGear}).
     */
    public MonsterWallet cancelDeploy(RulesConfig rules) {
        // What the resumption froze is recomputed from the current rules, never recorded: it must not take back more
        // than the recorded investment, so clamp to 0.
        long investment = !hasParkedBody() ? 0
                : Math.max(0, sortieInvestment - frozenInvestment(rules));
        var restored = new EnumMap<ShopOffer, Integer>(ShopOffer.class); restored.putAll(order);
        active.forEach((offer, count) -> restored.merge(offer, count, Integer::sum));
        var restoredGear = new ArrayList<>(gear); restoredGear.addAll(activeGear);
        restoredGear.sort(Comparator.comparingInt(GearPiece::serial));
        return with(coins, roleChosen, bought, restored, Map.of(), restoredGear, List.of(),
                nextGearSerial, hasParkedBody() ? sortieDamage : Map.of()).withGather(hasParkedBody() ? sortieGather : Map.of())
                .withInvestment(investment);
    }

    /**
     * A deliberate return pauses the sortie: {@code body} now holds everything carried, while the
     * price ladder and per-human damage credit continue until the sortie truly ends. The vault gear this deployment
     * carried joins {@link #parkedGear}: a resumed body already held what an earlier return parked.
     */
    public MonsterWallet park(String body) {
        if (Objects.requireNonNull(body).isEmpty()) throw new IllegalArgumentException("Empty parked body");
        return new MonsterWallet(coins, roleChosen, bought, order, Map.of(), gear, List.of(),
                nextGearSerial, sortieDamage, body, Math.addExact(parkedGear, activeGear.size()), creeperTicket,
                sortieInvestment, emeralds, sortieGather, stored, dues);
    }

    /**
     * Death, disconnect, recall or an abandoned pause: the carried goods are spent, any parked body
     * is discarded with the gear it set out with and the price ladder restarts from what still waits: an offer's
     * count becomes how many of it are left in {@code order} (unopened keys, goods only another role carries) and in
     * the locker, so goods used up or voided no longer count toward its price or limit. Round-long upgrades stay owned. The
     * sortie's damage credit stays until the next deployment, so late buffered damage keeps its cap.
     */
    public MonsterWallet endSortie() {
        var waiting = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
        bought.forEach((offer, count) -> { if (offer.permanent()) waiting.put(offer, count); });
        order.forEach((offer, count) -> { if (!offer.permanent()) waiting.put(offer, count); });
        stored.forEach((offer, count) -> waiting.merge(offer, count, Integer::sum));
        return new MonsterWallet(coins, roleChosen, waiting, order, Map.of(), gear, List.of(), nextGearSerial, sortieDamage,
                "", 0, creeperTicket, sortieInvestment, emeralds, sortieGather, stored, dues);
    }

    /**
     * Counts at most {@code capMilli} of actual damage per human and sortie; the bounty multiplies
     * what was counted. Whole coins are paid as the weighted total crosses each integer.
     */
    public MonsterWallet creditDamage(UUID victim, long damageMilli, int bountyPermille, long capMilli) {
        Objects.requireNonNull(victim);
        if (damageMilli <= 0 || bountyPermille <= 0 || capMilli <= 0) return this;
        var credit = sortieDamage.getOrDefault(victim, new DamageCredit(0, 0, 0));
        if (!sortieDamage.containsKey(victim) && sortieDamage.size() >= MAX_DAMAGE_VICTIMS) return this;
        long counted = Math.min(damageMilli, Math.max(0, capMilli - credit.countedMilli()));
        if (counted == 0) return this;
        long weighted = Math.addExact(credit.weightedMilli(), Math.multiplyExact(counted, bountyPermille) / 1000);
        int paid = (int) Math.min(Integer.MAX_VALUE, weighted / 1000);
        var damage = new LinkedHashMap<>(sortieDamage);
        damage.put(victim, new DamageCredit(credit.countedMilli() + counted, weighted, paid));
        return with((int) Math.min(Integer.MAX_VALUE, (long) coins + paid - credit.paid()), roleChosen,
                bought, order, active, gear, activeGear, nextGearSerial, damage);
    }

    /**
     * The skeleton's gathering skill ({@link BowSkill#GATHER}, docs/plan/骷髅专武.md 第 5.2 节): {@code hits} more hits on
     * {@code victim}, each one point of damage credit, counted only with the skill and at most {@code capMilli} per human
     * and sortie, kept apart from {@link #creditDamage}'s cap. The bounty multiplies what was counted, and whole coins are
     * paid as the weighted total crosses each integer, as for damage. Gathered credit never adds to the monster's worth.
     */
    public MonsterWallet creditGather(UUID victim, int hits, int bountyPermille, long capMilli) {
        Objects.requireNonNull(victim);
        if (hits <= 0 || bountyPermille <= 0 || capMilli <= 0 || !bowArms().has(BowSkill.GATHER)) return this;
        var credit = sortieGather.getOrDefault(victim, new DamageCredit(0, 0, 0));
        if (!sortieGather.containsKey(victim) && sortieGather.size() >= MAX_DAMAGE_VICTIMS) return this;
        long counted = Math.min(Math.multiplyExact((long) hits, 1000L), Math.max(0, capMilli - credit.countedMilli()));
        if (counted == 0) return this;
        long weighted = Math.addExact(credit.weightedMilli(), Math.multiplyExact(counted, bountyPermille) / 1000);
        int paid = (int) Math.min(Integer.MAX_VALUE, weighted / 1000);
        var gather = new LinkedHashMap<>(sortieGather);
        gather.put(victim, new DamageCredit(credit.countedMilli() + counted, weighted, paid));
        return with((int) Math.min(Integer.MAX_VALUE, (long) coins + paid - credit.paid()), roleChosen,
                bought, order, active, gear, activeGear, nextGearSerial, sortieDamage).withGather(gather);
    }

    private static Map<ShopOffer, Integer> add(Map<ShopOffer, Integer> counts, ShopOffer offer, int delta) {
        var copy = new EnumMap<ShopOffer, Integer>(ShopOffer.class); copy.putAll(counts);
        int value = Math.addExact(copy.getOrDefault(offer, 0), delta);
        if (value < 0) throw new IllegalStateException("Offer count underflow");
        copy.put(offer, value);
        return copy;
    }
}
