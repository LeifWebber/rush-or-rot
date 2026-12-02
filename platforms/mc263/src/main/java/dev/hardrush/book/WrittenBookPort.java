package dev.hardrush.book;

import com.mojang.serialization.JsonOps;
import dev.hardrush.core.api.BookPort;
import dev.hardrush.core.api.OperationResult;
import dev.hardrush.core.api.OperationTag;
import dev.hardrush.core.book.BookPage;
import dev.hardrush.core.book.SafeBookText;
import dev.hardrush.record.PlayerSkins;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * Vanilla written-book item. Delivery never overwrites or drops another inventory stack, except that an automatic
 * report takes the place of the automatic reports already in the same inventory: each player keeps only the newest.
 *
 * <p>Pages are built from {@link BookPage}: every text is a literal component, styled by the server only (colour,
 * bold, a page turn, a plain tooltip), so a player name can never become markup or a click.
 */
public final class WrittenBookPort implements BookPort {
    private static final String MARKER = "hardrush_history_book";
    private static final String SOURCE = "hardrush_book_round";
    private static final String SEQUENCE = "hardrush_book_sequence";
    private static final String EDITION = "hardrush_book_edition";
    private static final String OPERATION = "hardrush_book_operation";
    /** Present (true) on the automatic copy only; a desk copy lacks it and is never replaced. */
    private static final String AUTOMATIC = "hardrush_book_automatic";
    private final MinecraftServer server;
    private final BiPredicate<OperationTag, UUID> eligibility;
    private final InventorySaver inventorySaver;

    /** Persists that a player now holds a delivered book; only a durable save may answer true. */
    @FunctionalInterface public interface InventorySaver {
        /**
         * {@code delivered} is the book now in {@code slot} of the player's inventory, and no stack matching
         * {@code superseded} (other than it) is left there; a vanilla void save is insufficient.
         */
        CompletionStage<Boolean> save(ServerPlayer player, int slot, ItemStack delivered, Predicate<ItemStack> superseded);
    }

    public WrittenBookPort(MinecraftServer server, BiPredicate<OperationTag, UUID> eligibility, InventorySaver inventorySaver) {
        this.server = Objects.requireNonNull(server); this.eligibility = Objects.requireNonNull(eligibility);
        this.inventorySaver = Objects.requireNonNull(inventorySaver);
    }

    @Override public CompletionStage<OperationResult<Delivery>> deliver(OperationTag tag, UUID playerId, Book book, Copy copy) {
        Objects.requireNonNull(tag); Objects.requireNonNull(playerId); Objects.requireNonNull(book); Objects.requireNonNull(copy);
        var future = new CompletableFuture<OperationResult<Delivery>>();
        Runnable action = () -> {
            try {
                ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                if (player == null || player.isRemoved()) {
                    future.complete(OperationResult.verified(tag, Delivery.OFFLINE)); return;
                }
                if (!eligibility.test(tag, playerId)) {
                    future.complete(OperationResult.failed(tag, OperationResult.Outcome.REJECTED, "书册发放作用域已变化")); return;
                }
                var inventory = player.getInventory();
                // Check a retained item before free slots: SQLite ACK retry must not insert another copy.
                int slot = deliverySlot(player, tag.operationId(), book);
                // An automatic report gives way to the new one, and so does a schema-6 copy of this very delivery, which
                // has no automatic marker but the same operation: the sealed suspension must drop it too.
                Predicate<ItemStack> superseded = copy == Copy.AUTOMATIC
                        ? stack -> isAutomaticReport(stack) || hasOperation(stack, tag.operationId()) : stack -> false;
                var replaced = new ArrayList<Integer>();
                for (int index = 0; index < inventory.getContainerSize(); index++) {
                    if (index != slot && superseded.test(inventory.getItem(index))) replaced.add(index);
                }
                if (slot < 0) {
                    // An old automatic report's place is the new one's; the main inventory first, then any free slot.
                    slot = replaced.stream().filter(index -> index < Inventory.INVENTORY_SIZE).findFirst()
                            .orElseGet(() -> inventory.getFreeSlot() >= 0 ? inventory.getFreeSlot()
                                    : replaced.stream().findFirst().orElse(-1));
                    if (slot < 0) {
                        future.complete(OperationResult.verified(tag, Delivery.INVENTORY_FULL)); return;
                    }
                    var item = createItem(tag, book, copy, player.registryAccess());
                    for (int index : replaced) inventory.setItem(index, ItemStack.EMPTY);
                    inventory.setItem(slot, item);
                    player.inventoryMenu.sendAllDataToRemote();
                } else {
                    // A schema-6 book left unacknowledged under this operation lacks the automatic marker; it becomes
                    // the report in place, so the next automatic report can still replace it.
                    if (copy == Copy.AUTOMATIC && !isAutomaticReport(inventory.getItem(slot))) {
                        inventory.setItem(slot, createItem(tag, book, copy, player.registryAccess()));
                    }
                    for (int index : replaced) inventory.setItem(index, ItemStack.EMPTY);
                    player.inventoryMenu.sendAllDataToRemote();
                }
                // An unsaved copy stays where it is, automatic or not: the retry under the same operation finds it
                // (HistoryBookService reuses a desk copy's operation when that round is claimed again).
                inventorySaver.save(player, slot, inventory.getItem(slot).copy(), superseded).whenComplete((saved, failure) -> {
                    if (failure == null && Boolean.TRUE.equals(saved)) {
                        future.complete(OperationResult.verified(tag, Delivery.DELIVERED));
                    } else {
                        future.complete(OperationResult.failed(tag, OperationResult.Outcome.RETRYABLE_FAILURE, "书册库存尚未持久化，保留待领"));
                    }
                });
            } catch (RuntimeException failure) {
                future.complete(OperationResult.failed(tag, OperationResult.Outcome.RETRYABLE_FAILURE, "书册发放未完成，保留待领"));
            }
        };
        dev.hardrush.round.MainThreadExecutor.forServer(server).execute(action, () -> future.complete(
                OperationResult.failed(tag, OperationResult.Outcome.RETRYABLE_FAILURE, "服务器正在停止，书册保留待领")));
        return future;
    }

    /** The written book of {@code book}; {@code registries} measure each page against vanilla's size limit. */
    public static ItemStack createItem(OperationTag tag, Book book, Copy copy, HolderLookup.Provider registries) {
        Objects.requireNonNull(tag); Objects.requireNonNull(book); Objects.requireNonNull(copy); Objects.requireNonNull(registries);
        if (book.title().length() > WrittenBookContent.TITLE_MAX_LENGTH || book.author().length() > 64
                || !SafeBookText.isLiteral(book.title()) || !SafeBookText.isLiteral(book.author())) {
            throw new IllegalArgumentException("Book metadata exceeds platform bounds");
        }
        var pages = book.pages().stream().map(page -> Filterable.<Component>passThrough(fitted(page, registries))).toList();
        var stack = new ItemStack(Items.WRITTEN_BOOK);
        stack.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(book.title()),
                book.author(), 0, pages, true));
        var data = new CompoundTag();
        data.putBoolean(MARKER, true);
        data.putString(SOURCE, book.roundId().toString());
        data.putLong(SEQUENCE, book.sequence());
        data.putInt(EDITION, book.edition());
        data.putString(OPERATION, tag.operationId().toString());
        if (copy == Copy.AUTOMATIC) data.putBoolean(AUTOMATIC, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        return stack;
    }

    /** {@code page} as a component vanilla accepts: without heads if those make it too long, never longer than allowed. */
    private static Component fitted(BookPage page, HolderLookup.Provider registries) {
        var rendered = render(page, true);
        if (!tooLong(rendered, registries)) return rendered;
        rendered = render(page, false);
        if (tooLong(rendered, registries)) throw new IllegalArgumentException("Book page too large");
        return rendered;
    }

    /** Whether vanilla would refuse {@code page}: its flat JSON is longer than {@link WrittenBookContent#PAGE_LENGTH}. */
    public static boolean tooLong(Component page, HolderLookup.Provider registries) {
        var json = ComponentSerialization.CODEC.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), page);
        return json.isError() || GsonHelper.encodesLongerThan(json.getOrThrow(), WrittenBookContent.PAGE_LENGTH);
    }

    /** One page: its rows joined by line breaks. Every text is a literal; {@code heads} false leaves the heads out. */
    public static MutableComponent render(BookPage page, boolean heads) {
        var out = Component.empty();
        for (int row = 0; row < page.lines().size(); row++) {
            if (row > 0) out.append(Component.literal("\n"));
            for (var span : page.lines().get(row).spans()) {
                switch (span) {
                    case BookPage.Text text -> out.append(Component.literal(text.text()).withStyle(style(text)));
                    case BookPage.Face face -> {
                        if (heads) out.append(Component.object(new PlayerSprite(PlayerSkins.profile(face.playerId(), face.name(), sendable(face.skin())), true)));
                    }
                }
            }
        }
        return out;
    }

    /**
     * {@code skin} when the network can carry it to a client, otherwise none (the default head): a profile property's
     * signature travels as at most 1024 characters ({@code ByteBufCodecs.GAME_PROFILE_PROPERTIES}), and a longer one
     * would fail every packet holding the book.
     */
    private static dev.hardrush.core.round.PlayerSkin sendable(dev.hardrush.core.round.PlayerSkin skin) {
        return skin == null || skin.signature() != null && skin.signature().length() > 1024 ? null : skin;
    }

    private static Style style(BookPage.Text text) {
        // Dark colours: the page is parchment, and the default text is black.
        var style = switch (text.tone()) {
            case PLAIN -> Style.EMPTY;
            case ASIDE -> Style.EMPTY.withColor(ChatFormatting.DARK_GRAY);
            case HEADING -> Style.EMPTY.withColor(ChatFormatting.DARK_BLUE);
            case SUCCESS -> Style.EMPTY.withColor(ChatFormatting.DARK_GREEN);
            case FAILURE -> Style.EMPTY.withColor(ChatFormatting.DARK_RED);
            case WINNER -> Style.EMPTY.withColor(ChatFormatting.GOLD);
            case RECORD -> Style.EMPTY.withColor(ChatFormatting.DARK_PURPLE);
            case LINK -> Style.EMPTY.withColor(ChatFormatting.BLUE).withUnderlined(true);
        };
        if (text.bold()) style = style.withBold(true);
        if (text.action().isPresent()) {
            style = switch (text.action().get()) {
                case BookPage.TurnTo turn -> style.withClickEvent(new ClickEvent.ChangePage(turn.page()));
                case BookPage.Hover hover -> style.withHoverEvent(new HoverEvent.ShowText(Component.literal(String.join("\n", hover.lines()))));
            };
        }
        return style;
    }

    /** Read-only UI exemption only; this marker never grants a history query or claim entitlement. */
    public static boolean isHistoryBook(ItemStack stack) {
        if (stack == null || !stack.is(Items.WRITTEN_BOOK) || stack.get(DataComponents.WRITTEN_BOOK_CONTENT) == null) return false;
        var custom = stack.get(DataComponents.CUSTOM_DATA);
        return custom != null && custom.copyTag().getBooleanOr(MARKER, false);
    }

    /** A report handed out automatically, which the next automatic one replaces. */
    public static boolean isAutomaticReport(ItemStack stack) {
        return isHistoryBook(stack) && stack.get(DataComponents.CUSTOM_DATA).copyTag().getBooleanOr(AUTOMATIC, false);
    }

    /** The newest of the automatic reports among {@code stacks}: the latest round, then the latest edition of it. */
    public static Optional<ItemStack> newestAutomaticReport(Collection<ItemStack> stacks) {
        Comparator<ItemStack> order = Comparator.comparingLong((ItemStack stack) -> data(stack).getLongOr(SEQUENCE, 0))
                .thenComparingInt(stack -> data(stack).getIntOr(EDITION, 0));
        ItemStack newest = null;
        for (var stack : stacks) {
            if (isAutomaticReport(stack) && (newest == null || order.compare(stack, newest) > 0)) newest = stack;
        }
        return Optional.ofNullable(newest);
    }

    private static boolean hasOperation(ItemStack stack, UUID operationId) {
        return isHistoryBook(stack) && data(stack).getStringOr(OPERATION, "").equals(operationId.toString());
    }

    private static CompoundTag data(ItemStack stack) { return stack.get(DataComponents.CUSTOM_DATA).copyTag(); }

    /** The slot already holding this very delivery, or -1. */
    private static int deliverySlot(ServerPlayer player, UUID operationId, Book book) {
        var inventory = player.getInventory();
        for (int index = 0; index < inventory.getContainerSize(); index++) {
            ItemStack item = inventory.getItem(index);
            if (!isHistoryBook(item)) continue;
            var data = data(item);
            if (data.getStringOr(OPERATION, "").equals(operationId.toString())
                    && data.getStringOr(SOURCE, "").equals(book.roundId().toString())
                    && data.getIntOr(EDITION, 0) == book.edition()) return index;
        }
        return -1;
    }

    /** Every page of {@code stack}, for tests and diagnostics. */
    public static List<Component> pages(ItemStack stack) {
        var content = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
        return content == null ? List.of() : content.getPages(false);
    }
}
