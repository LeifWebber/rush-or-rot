package dev.rushorrot.notice;

import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.TotemText;
import dev.rushorrot.lobby.LobbyInteractions;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/**
 * The single outlet for player-facing messages, one method per channel of docs/plan/玩家消息分级.md:
 * {@link #hint} (T1 action bar), {@link #title} (T2), {@link #personal} (T4 chat) and {@link #broadcast} (T5 chat), with
 * {@link #herald} the T5 line of a fate totem changing hands.
 * T0 is a sound or a visible change and never goes through here; T3 status bars go through {@link StatusBars}.
 *
 * <p>Text is written in a small markup so the core rule layer can produce hints without Minecraft types:
 * {@code **key**} is white, {@code [[name]]} is a bold white player name, {@code ·} is dark gray and everything else
 * is gray, and {@code {{…}}} wears the coin item's light purple (see {@link #COINS}). Two exact tokens wear a colour of
 * their own: {@link #END_PORTAL} the End's purple, in the two lines that tell of a revealed End portal on the locator
 * bar, and {@link #EMERALDS} the emerald's green; any other {@code <<} or {@code >>} is plain text. A line that starts with {@link #WARNING}
 * is a warning ({@link #warn}): all of it bold gold but its {@code ·} separators, other markers dropped. The other colour the rules allow needs
 * no markup: every {@link #TOTEM} in player-facing text wears the totem item's gold wherever it is said, applied here at
 * the outlets ({@link #format}, {@link #bar}, {@link #title}, and {@link #styled} for text that never passes them).
 * Wherever it is drawn with a mouse (chat, books, dialogs) the gold name also shows what the totem does on mouse-over
 * ({@link TotemText#TIPS}); the action bar, titles, boss bars and item descriptions ignore the event.
 * Wrap dynamic values with {@link #key} or {@link #name} so they cannot inject markup.
 */
public final class Notices {
    /** How long a one-shot action-bar notice outranks ongoing progress hints. */
    private static final long HINT_MILLIS = 3_000;
    /** The markup's three tones, for player-facing text whose parts are built as components (death messages). */
    public static final Style BODY = Style.EMPTY.withColor(ChatFormatting.GRAY).withItalic(false);
    public static final Style KEY = Style.EMPTY.withColor(ChatFormatting.WHITE).withItalic(false);
    public static final Style NAME = KEY.withBold(true);
    private static final Style SEPARATOR = Style.EMPTY.withColor(ChatFormatting.DARK_GRAY).withItalic(false);
    private static final Style COIN = Style.EMPTY.withColor(ChatFormatting.LIGHT_PURPLE).withItalic(false);
    /** The End's purple of the revealed End portals' bowtie ({@link dev.rushorrot.locator.MarkerColors#END_PURPLE}). */
    private static final Style END = Style.EMPTY.withColor(TextColor.fromRgb(dev.rushorrot.locator.MarkerColors.END_PURPLE))
            .withItalic(false);
    private static final Style WARN = Style.EMPTY.withColor(ChatFormatting.GOLD).withBold(true).withItalic(false);
    /** A fate totem changing hands, told in chat ({@link #herald}); it looks like a warning, which is the action bar's. */
    private static final Style HERALD = WARN;
    /** Opens a whole-line warning; see {@link #warn}. */
    public static final String WARNING = "!!";
    /** The coin currency's name in the colour of its item. */
    public static final String COINS = "{{怪物币}}";
    /**
     * The revival totem's name. Each outlet draws it in the gold of the totem item's own name, keeping the rest of the
     * text's style, so new wording follows the convention without marking it (docs/plan/玩家消息分级.md, 颜色).
     */
    public static final String TOTEM = TotemText.NAME;
    /**
     * "末地传送门" in the End's purple, the colour of the revealed End portals' bowtie. Marked explicitly, unlike
     * {@link #TOTEM}: only the two action-bar lines about that bowtie use it (docs/plan/玩家消息分级.md, 颜色), so the
     * words stay plain anywhere else.
     */
    public static final String END_PORTAL = "<<末地传送门>>";
    /** The words {@link #END_PORTAL} stands for. */
    private static final String END_PORTAL_TEXT = "末地传送门";
    /**
     * "绿宝石", the camp's emeralds, in the green of the native emerald's name and of {@link #COINS}' counterpart
     * (docs/plan/流浪商人与绿宝石.md). Marked explicitly, like {@link #END_PORTAL}: new wording about the camp's emeralds
     * uses it, and the word stays plain anywhere else.
     */
    public static final String EMERALDS = "<<绿宝石>>";
    private static final String EMERALDS_TEXT = "绿宝石";
    private static final Style EMERALD = Style.EMPTY.withColor(ChatFormatting.GREEN).withItalic(false);
    /** The looks {@link #COINS} and {@link #EMERALDS} wear, for text built as components (the merchants' talks). */
    public static final Style COIN_STYLE = COIN, EMERALD_STYLE = EMERALD;
    /** Every exact token, the words it stands for and how {@link #format} draws them. */
    private static final java.util.List<Term> TERMS = java.util.List.of(
            new Term(END_PORTAL, END_PORTAL_TEXT, END), new Term(EMERALDS, EMERALDS_TEXT, EMERALD));

    private record Term(String token, String text, Style style) {}

    /** {@code markup} with every exact token spelled out in plain words. */
    private static String untokened(String markup) {
        for (var term : TERMS) markup = markup.replace(term.token(), term.text());
        return markup;
    }
    /** Server → player → tip → round in which it was last taught. Memory only, so every round teaches again. */
    private static final java.util.Map<MinecraftServer, java.util.Map<java.util.UUID, java.util.Map<String, java.util.UUID>>> TAUGHT =
            new java.util.WeakHashMap<>();

    private Notices() {}

    public static String key(Object value) { return "**" + plain(value) + "**"; }
    public static String name(Object value) { return "[[" + plain(value) + "]]"; }

    /** Dynamic text (player and mob names, item titles) never carries markup characters. */
    public static String plain(Object value) {
        var text = String.valueOf(value).replace("*", "").replace("[[", "").replace("]]", "")
                .replace("{{", "").replace("}}", "").replace("·", "");
        // Last, and until none is left: dropping a token can join "<<" and ">>" around the words into another.
        for (String once = untokened(text); !once.equals(text); once = untokened(text)) text = once;
        return text;
    }

    /**
     * Operation tips are taught once per player and round (docs/plan/玩家消息分级.md, 判定顺序 2); afterwards signs,
     * item lore and the rule book carry them. Returns whether this is the first time, and records it.
     */
    public static boolean firstInRound(ServerPlayer player, java.util.UUID roundId, String tip) {
        var server = player.level().getServer();
        synchronized (TAUGHT) {
            var tips = TAUGHT.computeIfAbsent(server, ignored -> new java.util.HashMap<>())
                    .computeIfAbsent(player.getUUID(), ignored -> new java.util.HashMap<>());
            return !roundId.equals(tips.put(tip, roundId));
        }
    }

    /**
     * Whether {@link #firstInRound} already recorded {@code tip} for this player in this round, recording nothing.
     * For a tip that repeats until the player has acted on it, rather than one shown only the first time.
     */
    public static boolean taughtInRound(ServerPlayer player, java.util.UUID roundId, String tip) {
        var server = player.level().getServer();
        synchronized (TAUGHT) {
            var players = TAUGHT.get(server);
            var tips = players == null ? null : players.get(player.getUUID());
            return tips != null && roundId.equals(tips.get(tip));
        }
    }

    /**
     * T3 status bar text: plain white like a vanilla boss bar name, since the bar itself already stands out.
     * Highlight markers in shared wording are dropped rather than coloured; only {@link #TOTEM} keeps its gold.
     */
    public static Component bar(String markup) {
        return styled(untokened(unwarned(markup)).replace("**", "").replace("[[", "").replace("]]", "")
                .replace("{{", "").replace("}}", ""), KEY);
    }

    /**
     * {@code text} in {@code style}, with every {@link #TOTEM} in it gold and otherwise in the same style. Without one
     * it is exactly {@code Component.literal(text).setStyle(style)}. For player-facing text built outside
     * {@link #format}: death messages, boss bar and title names, dialog and book pages.
     */
    public static MutableComponent styled(String text, Style style) {
        var parts = parts(text, style);
        if (parts.size() == 1) return parts.getFirst();
        MutableComponent out = Component.empty();
        parts.forEach(out::append);
        return out;
    }

    /** The runs {@link #styled} joins: one literal without the term, else the term's gold runs between the rest. */
    private static java.util.List<MutableComponent> parts(String text, Style style) {
        var parts = new java.util.ArrayList<MutableComponent>(1);
        int from = 0;
        for (int at; (at = text.indexOf(TOTEM, from)) >= 0; from = at + TOTEM.length()) {
            if (at > from) parts.add(Component.literal(text.substring(from, at)).setStyle(style));
            parts.add(Component.literal(TOTEM).setStyle(style.withColor(ChatFormatting.GOLD)
                    .withHoverEvent(new HoverEvent.ShowText(totemHover()))));
        }
        if (from < text.length() || parts.isEmpty()) parts.add(Component.literal(text.substring(from)).setStyle(style));
        return parts;
    }

    /**
     * The totem's mouse-over text, built once from {@link TotemText#TIPS}. Its lines never contain the term, so
     * building it does not come back here for another hover; a holder class keeps it clear of this class's own
     * initialization order.
     */
    private static final class TotemHover {
        static final Component TEXT = build();

        private static Component build() {
            MutableComponent out = Component.empty();
            for (int i = 0; i < TotemText.TIPS.size(); i++) {
                if (i > 0) out.append(Component.literal("\n"));
                out.append(format(TotemText.TIPS.get(i)));
            }
            return out;
        }
    }

    /** What the gold {@link #TOTEM} shows on mouse-over, for text built as components that bypass these outlets. */
    public static Component totemHover() { return TotemHover.TEXT; }

    public static Component format(String markup) {
        if (markup.startsWith(WARNING)) return warning(markup.substring(WARNING.length()));
        MutableComponent out = Component.empty();
        var text = new StringBuilder();
        Style style = BODY;
        for (int i = 0; i < markup.length(); i++) {
            char c = markup.charAt(i);
            String pair = i + 1 < markup.length() ? markup.substring(i, i + 2) : "";
            if (pair.equals("**") && style != NAME) {
                flush(out, text, style); style = style == KEY ? BODY : KEY; i++;
            } else if (pair.equals("[[") && style == BODY) {
                flush(out, text, style); style = NAME; i++;
            } else if (pair.equals("]]") && style == NAME) {
                flush(out, text, style); style = BODY; i++;
            } else if (pair.equals("{{") && style == BODY) {
                flush(out, text, style); style = COIN; i++;
            } else if (pair.equals("}}") && style == COIN) {
                flush(out, text, style); style = BODY; i++;
            } else if (style == BODY && term(markup, i) != null) {
                var term = term(markup, i);
                flush(out, text, style);
                out.append(Component.literal(term.text()).setStyle(term.style()));
                i += term.token().length() - 1;
            } else if (c == '·' && style == BODY) {
                flush(out, text, style); out.append(Component.literal("·").setStyle(SEPARATOR));
            } else text.append(c);
        }
        flush(out, text, style);
        return out;
    }

    /** The exact token at {@code index} of {@code markup}, or null. */
    private static Term term(String markup, int index) {
        for (var term : TERMS) if (markup.startsWith(term.token(), index)) return term;
        return null;
    }

    /** A warning line: bold gold throughout, the separators still dark gray; highlights would not show on it. */
    private static Component warning(String markup) {
        MutableComponent out = Component.empty();
        var runs = markup.replace("**", "").replace("[[", "").replace("]]", "").replace("{{", "").replace("}}", "")
                .transform(Notices::untokened).split("·", -1);
        for (int i = 0; i < runs.length; i++) {
            if (i > 0) out.append(Component.literal("·").setStyle(SEPARATOR.withBold(true)));
            // Already gold, so the term needs no colour of its own here.
            if (!runs[i].isEmpty()) out.append(Component.literal(runs[i]).setStyle(WARN));
        }
        return out;
    }

    /** {@code markup} without the warning opener, for the outlets that have no warning style. */
    private static String unwarned(String markup) {
        return markup.startsWith(WARNING) ? markup.substring(WARNING.length()) : markup;
    }

    private static void flush(MutableComponent out, StringBuilder text, Style style) {
        if (text.isEmpty()) return;
        // A player name is never the term, even if it happens to spell it.
        if (style == NAME) out.append(Component.literal(text.toString()).setStyle(style));
        else parts(text.toString(), style).forEach(out::append);
        text.setLength(0);
    }

    /**
     * T1: a short, personal, immediately useful line. Shares the action bar with the lobby hint arbiter. A screen the
     * server opened (a chest menu, the witch's trades) covers the bar, so the line waits there without ageing and
     * shows its full seconds once the player is back in the world; nothing is moved to chat.
     */
    /**
     * Whether a {@link #hint}, {@link #hintNext} or {@link #hintLast} line is on {@code hints} now: a one-shot line of
     * another source and the same tier waits for them to fade rather than share their three seconds unseen.
     */
    public static boolean speaking(LobbyHints hints, long nowMillis) {
        return hints.offered("notice", nowMillis).isPresent() || hints.offered("notice~next", nowMillis).isPresent()
                || hints.offered("notice~~", nowMillis).isPresent();
    }

    public static void hint(ServerPlayer player, String markup) {
        if (!online(player)) return;
        var router = LobbyInteractions.get(player.level().getServer()).orElse(null);
        if (router != null) {
            router.hints(player).offerWhenUncovered("notice", LobbyHints.Priority.NOTICE, markup, HINT_MILLIS,
                    () -> player.containerMenu != player.inventoryMenu);
        } else player.connection.send(new ClientboundSetActionBarTextPacket(format(markup)));
    }

    /**
     * T1 shown right after the {@link #hint} just given: it waits behind that line (the same priority, a source that
     * sorts after it) and takes the bar for its own three seconds once that one has faded.
     */
    public static void hintNext(ServerPlayer player, String markup) {
        if (!online(player)) return;
        var router = LobbyInteractions.get(player.level().getServer()).orElse(null);
        if (router != null) {
            router.hints(player).offerWhenUncovered("notice~next", LobbyHints.Priority.NOTICE, markup, 2 * HINT_MILLIS,
                    () -> player.containerMenu != player.inventoryMenu);
        } else player.connection.send(new ClientboundSetActionBarTextPacket(format(markup)));
    }

    /**
     * T1 shown after both {@link #hint} and {@link #hintNext} just given (a source that sorts after both), taking the bar
     * for its own three seconds once they have faded.
     */
    public static void hintLast(ServerPlayer player, String markup) {
        if (!online(player)) return;
        var router = LobbyInteractions.get(player.level().getServer()).orElse(null);
        if (router != null) {
            router.hints(player).offerWhenUncovered("notice~~", LobbyHints.Priority.NOTICE, markup, 3 * HINT_MILLIS,
                    () -> player.containerMenu != player.inventoryMenu);
        } else player.connection.send(new ClientboundSetActionBarTextPacket(format(markup)));
    }

    /**
     * Takes back a T1 line the player has not seen through yet because a later answer superseded it (a refusal
     * followed by a successful retry under the same screen). A different line since then is left alone.
     */
    public static void withdraw(ServerPlayer player, String markup) {
        if (!online(player)) return;
        LobbyInteractions.get(player.level().getServer()).ifPresent(router -> router.hints(player).withdraw("notice", markup));
    }

    /** T1 with the shared rejection sound: the request was understood but cannot be done now. The sound never waits. */
    public static void refuse(ServerPlayer player, String markup) {
        hint(player, markup);
        if (online(player)) rejectionSound(player);
    }

    /**
     * T1 warning: something the player must act on now (items dropped at their feet that will vanish). It shares
     * {@link #hint}'s place and priority, but the whole line is bold gold and a chime sounds at once, unlike the
     * refusal's low note. A {@link #hintNext} given in the same breath waits behind it.
     */
    public static void warn(ServerPlayer player, String markup) {
        hint(player, WARNING + unwarned(markup));
        if (online(player)) player.connection.send(new ClientboundSoundPacket(SoundEvents.NOTE_BLOCK_BELL,
                SoundSource.PLAYERS, player.getX(), player.getY(), player.getZ(), .7f, 1f, 0));
    }

    private static void rejectionSound(ServerPlayer player) {
        player.connection.send(new ClientboundSoundPacket(SoundEvents.NOTE_BLOCK_BASS,
                SoundSource.PLAYERS, player.getX(), player.getY(), player.getZ(), .5f, .8f, 0));
    }

    /** T2: rare turning points only (see the whitelist in the design document). */
    public static void title(ServerPlayer player, String title, String subtitleMarkup) {
        if (!online(player)) return;
        player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 60, 20));
        player.connection.send(new ClientboundSetSubtitleTextPacket(format(subtitleMarkup)));
        player.connection.send(new ClientboundSetTitleTextPacket(styled(plain(title), KEY)));
    }

    /** T4: something the player may need to scroll back to, visible nowhere else. */
    public static void personal(ServerPlayer player, String markup) {
        if (online(player)) player.sendSystemMessage(format(markup));
    }

    /** T5: a whitelisted event of the match, told once to everybody. */
    public static void broadcast(MinecraftServer server, String markup) {
        server.getPlayerList().broadcastSystemMessage(format(markup), false);
    }

    /**
     * T5 for a fate totem changing hands (docs/plan/命运图腾与下界要塞.md 4「夺得与拾取」), told once to everybody: the
     * whole line bold gold, its {@link #TOTEM} still showing what the totem does on mouse-over. Chat only and nothing
     * else wears it there; the bold gold of the action bar stays the warning's ({@link #warn}). {@code text} is plain,
     * never markup: names in it need no {@link #name}.
     */
    public static void herald(MinecraftServer server, String text) {
        server.getPlayerList().broadcastSystemMessage(heraldLine(text), false);
    }

    /** The line {@link #herald} sends. */
    public static Component heraldLine(String text) { return styled(text, HERALD); }

    /** Diagnostic detail for online real 2-level operators; players only ever get the generic wording. */
    public static void operators(MinecraftServer server, String text) {
        diagnostic(server, text, player -> dev.rushorrot.permission.RushOrRotPermissions.isRealOp(player,
                dev.rushorrot.permission.RushOrRotPermissions.OP_GAMEMASTER));
    }

    /** Workshop and lobby-pack news (installs, failures, unsaved drafts) for online workshop administrators. */
    public static void workshopAdmins(MinecraftServer server, String text) {
        diagnostic(server, text, dev.rushorrot.permission.RushOrRotPermissions::isWorkshopAdmin);
    }

    private static void diagnostic(MinecraftServer server, String text, java.util.function.Predicate<ServerPlayer> to) {
        var message = Component.literal("[怪猎速通] " + text).withStyle(ChatFormatting.GRAY);
        for (var player : server.getPlayerList().getPlayers()) if (online(player) && to.test(player)) player.sendSystemMessage(message);
    }

    /** Elapsed time for players: {@code m:ss} under an hour, otherwise {@code h:mm:ss}. */
    public static String clock(long millis) {
        if (millis < 0) throw new IllegalArgumentException("Negative duration");
        long seconds = millis / 1000;
        long h = seconds / 3600, m = seconds / 60 % 60, s = seconds % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }

    /** Whole seconds left, rounded up so a running countdown never shows 0 early. */
    public static long secondsCeil(long nanos) { return (Math.max(0, nanos) + 999_999_999L) / 1_000_000_000L; }

    private static boolean online(ServerPlayer player) {
        return player.connection != null && player.connection.isAcceptingMessages();
    }
}
