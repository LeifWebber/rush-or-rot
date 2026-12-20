package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.lobby.StandPreviews;
import dev.rushorrot.lobby.pack.StandData;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyDimension;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * What a person stand will look like in camp, in the draft (design 自定义假人 6): a builder within {@link MarkerView#RANGE}
 * of a person stand's marker sees the statue it will become standing on it ({@link StandPreviews}), for every kind of
 * person stand. A custom figure shows who its marker gives it, or nobody's default skin; an author's or co-author's
 * stand whoever the draft's credits put on it as they are now, and nothing where it will stand empty; the mod author's
 * stand always its author. The style is the marker's, the mod author's fixed. The statues turn and take their person's
 * skin every tick; what the markers say is read again every {@link #PERIOD} ticks (reading one copies its data), and
 * who the credits put where, which is worked out across the whole draft, every {@link #CREDITS_PERIOD}.
 */
final class StandPreview {
    /** Ticks between reading again which markers stand near each builder and what they say. */
    static final int PERIOD = 5;
    /** Ticks between working out again who each draft's credits put on its credit stands. */
    static final int CREDITS_PERIOD = MarkerView.PERIOD;
    private static final Set<LobbyFunction> FUNCTIONS = Set.of(LobbyFunction.FIGURE_SLOT, LobbyFunction.AUTHOR_SLOT,
            LobbyFunction.COAUTHOR_SLOT, LobbyFunction.MOD_AUTHOR_SLOT);

    private final StandPreviews previews = new StandPreviews();
    /** Who each draft's credits put on its credit markers, by draft id; worked out when first needed in a period. */
    private final Map<String, Map<Entity, Credit>> credited = new HashMap<>();
    /** What each builder was last found to be due, read again every {@link #PERIOD} ticks. */
    private Map<ServerPlayer, List<StandPreviews.Spec>> read = Map.of();

    void tick(Workshop workshop, long tick) {
        if (tick % CREDITS_PERIOD == 0) credited.clear();
        boolean reading = tick % PERIOD == 0;
        var wanted = new LinkedHashMap<ServerPlayer, List<StandPreviews.Spec>>();
        for (var player : workshop.server().getPlayerList().getPlayers()) {
            var draft = workshop.buildingIn(player).orElse(null);
            if (draft == null || !PlayerProfiles.building(player)) continue;
            var level = player.level();
            // Only inside the draft's own world: a builder elsewhere sees no marker of it.
            if (!level.dimension().equals(LobbyDimension.workshopKey(draft.id()))) continue;
            // Between readings a builder keeps what they were due: a marker gone meanwhile is dropped by the previews
            // themselves, and one who just came is read at once.
            var known = reading ? null : read.get(player);
            wanted.put(player, known != null ? known : specs(player, level, draft));
        }
        read = wanted;
        previews.update(wanted, (int) tick);
    }

    /** The previews {@code player} should see now: of the person stand markers of {@code draft} close to them. */
    private List<StandPreviews.Spec> specs(ServerPlayer player, ServerLevel level, Draft draft) {
        var range = Toolkit.inRange(level, draft);
        var out = new ArrayList<StandPreviews.Spec>();
        for (var marker : Toolkit.markers(level, player.getBoundingBox().inflate(MarkerView.RANGE), FUNCTIONS::contains)) {
            var stand = marker.stand();
            // Outside the build range nothing is published.
            if (!range.contains(stand.position())) continue;
            var function = marker.spec().function();
            var at = marker.at();
            switch (function) {
                case MOD_AUTHOR_SLOT -> out.add(StandPreviews.Spec.modAuthor(stand, at));
                case FIGURE_SLOT -> {
                    var data = StandData.of(stand);
                    out.add(StandPreviews.Spec.figure(stand, at, data.who(), data.style()));
                }
                default -> {
                    var who = credits(level, draft).get(stand);
                    // A stand the credits leave empty stays empty in camp: nothing to show.
                    if (who != null) out.add(StandPreviews.Spec.credited(stand, function, at, who, StandData.of(stand).style(), draft.name()));
                }
            }
        }
        return out;
    }

    /** Who {@code draft}'s credits put on each of its credit markers, worked out once a period for everyone in it. */
    private Map<Entity, Credit> credits(ServerLevel level, Draft draft) {
        return credited.computeIfAbsent(draft.id(), id -> {
            var out = new HashMap<Entity, Credit>();
            for (var function : CreditStands.FUNCTIONS)
                if (function != LobbyFunction.MOD_AUTHOR_SLOT) out.putAll(Toolkit.credited(level, draft, function));
            return out;
        });
    }

    /** The marker {@code player}'s client shows a preview of as {@code entityId}; empty for anything else. */
    Optional<Entity> marker(ServerPlayer player, int entityId) { return previews.marker(player, entityId); }

    /** Every preview entity {@code player}'s client shows. */
    List<Integer> view(ServerPlayer player) { return previews.view(player); }

    /** The workshop is closing: every preview goes. */
    void close() {
        previews.close();
        credited.clear();
        read = Map.of();
    }
}
