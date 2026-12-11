package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackLook;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.workshop.DraftCredits;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.world.LobbyDimension;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A workshop draft's metadata, {@code rush_or_rot/workshop/<id>/draft.json} (design 11.1). Its blocks live in the
 * dimension {@code rush_or_rot:workshop_<id>}. The build range is the dimension's vanilla world border: a square of
 * {@code borderDiameter} around {@code (borderCenterX, borderCenterZ)}.
 *
 * @param name            shown in the workshop and written as the pack name on publish: not blank, at most
 *                        {@link PackManifest#MAX_NAME} characters
 * @param source          where the draft came from, for people ("当前大厅 默认大厅 v1", "空白")
 * @param participants    builders who entered at least once, in order of first entry, with their skin as they last entered
 * @param publishedVersion the last version of {@code packId} published or inherited, 0 when there is none yet
 * @param packId          the pack id the next publish continues: inherited from the pack a draft was made from,
 *                        else null until the first publish makes one up (design 11.5)
 * @param bottomY         blocks below it are left out when publishing (imported saves); null when unset
 * @param entry           where builders arrive: the first central landing marker the light check saw, else the
 *                        import's guess; null for {@link Workshop#DEFAULT_ENTRY}
 * @param credits         who the next publish credits ({@link #credited})
 * @param newLobby        whether the next publish starts a new lobby (a fresh id at v1) instead of continuing {@code packId}
 * @param look            the icon and description the next publish gives the pack: inherited from the pack a draft
 *                        was made from; the icon and glint are set on the draft's page, the description in the publish
 *                        book; never null
 */
public record Draft(String id, String name, String source, List<Participant> participants, int publishedVersion,
                    String packId, int borderCenterX, int borderCenterZ, int borderDiameter, Integer bottomY, Point entry,
                    DraftCredits credits, boolean newLobby, State state, PackLook look) {
    /** {@code IMPORTING} until the draft's world is complete; such a draft cannot be entered. */
    public enum State { IMPORTING, READY }
    /** {@code skin} null when unknown: an offline server, or a draft from before skins were kept. */
    public record Participant(UUID id, String name, PlayerSkin skin) {
        public Participant { Objects.requireNonNull(id); Objects.requireNonNull(name); }
        DraftCredits.Contributor contributor() { return new DraftCredits.Contributor(id, name, skin); }
    }

    public Draft {
        if (!LobbyDimension.DRAFT_ID.matcher(id).matches()) throw new IllegalArgumentException("草稿 id 不合法：" + id);
        Objects.requireNonNull(name); Objects.requireNonNull(source); Objects.requireNonNull(credits); Objects.requireNonNull(state);
        // The name is the pack name of the next publish, so it obeys the pack's rules.
        if (name.isBlank()) throw new IllegalArgumentException("草稿名不能为空");
        if (name.codePointCount(0, name.length()) > PackManifest.MAX_NAME) throw new IllegalArgumentException("草稿名最多 " + PackManifest.MAX_NAME + " 个字");
        participants = List.copyOf(participants);
        if (publishedVersion < 0) throw new IllegalArgumentException("发布版本不能为负");
        if (packId != null && !PackManifest.ID.matcher(packId).matches()) throw new IllegalArgumentException("包 id 不合法：" + packId);
        if (borderDiameter < 1) throw new IllegalArgumentException("建造范围直径至少为 1");
        Objects.requireNonNull(look);
        // Like the name, the look is the next publish's, so it obeys the pack's rules.
        var wrong = look.problems();
        if (!wrong.isEmpty()) throw new IllegalArgumentException(wrong.getFirst());
    }

    public static Draft create(String id, String name, String source, int diameter) {
        return new Draft(id, name, source, List.of(), 0, null, 0, 0, diameter, null, null, DraftCredits.FOLLOW, false, State.IMPORTING, PackLook.NONE);
    }

    /** {@code name} becomes the pack name on the next publish. */
    public Draft withName(String name) {
        return new Draft(id, name, source, participants, publishedVersion, packId, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry,
                credits, newLobby, state, look);
    }
    /** {@code look} goes into the pack on the next publish. */
    public Draft withLook(PackLook look) {
        return new Draft(id, name, source, participants, publishedVersion, packId, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry,
                credits, newLobby, state, look);
    }
    /**
     * The pack this draft continues and its last version: what it was made from, or what it was just published as.
     * The next publish defaults to {@code packId-v(version + 1)}, so this also clears {@link #newLobby}.
     */
    public Draft withPack(String packId, int version) {
        return new Draft(id, name, source, participants, version, packId, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry,
                credits, false, state, look);
    }
    public Draft withCredits(DraftCredits credits) {
        return new Draft(id, name, source, participants, publishedVersion, packId, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry,
                credits, newLobby, state, look);
    }
    public Draft withNewLobby(boolean newLobby) {
        return new Draft(id, name, source, participants, publishedVersion, packId, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry,
                credits, newLobby, state, look);
    }

    /** Who the next publish credits: {@link #credits} applied to the participants ({@link DraftCredits#resolve}). */
    public PackCredits credited() { return credits.resolve(contributors()); }

    /** The participants as the credits see them. */
    public List<DraftCredits.Contributor> contributors() { return participants.stream().map(Participant::contributor).toList(); }

    /** The pack id the next publish continues, null when it makes up a new one (no pack yet, or {@link #newLobby}). */
    public String continuedPackId() { return newLobby ? null : packId; }
    public Draft ready() { return with(participants, publishedVersion, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry, State.READY); }
    public Draft withBorder(int centerX, int centerZ, int diameter) {
        return with(participants, publishedVersion, centerX, centerZ, diameter, bottomY, entry, state);
    }
    public Draft withBottomY(Integer y) { return with(participants, publishedVersion, borderCenterX, borderCenterZ, borderDiameter, y, entry, state); }
    public Draft withEntry(Point at) { return with(participants, publishedVersion, borderCenterX, borderCenterZ, borderDiameter, bottomY, at, state); }

    /**
     * Records a builder's first entry; a later entry under another name or skin updates them. A {@code skin} of null
     * (none this time) keeps the one known.
     */
    public Draft withParticipant(UUID player, String playerName, PlayerSkin skin) {
        var list = new ArrayList<Participant>();
        boolean seen = false;
        for (var p : participants) {
            if (p.id().equals(player)) { list.add(new Participant(player, playerName, skin != null ? skin : p.skin())); seen = true; }
            else list.add(p);
        }
        if (!seen) list.add(new Participant(player, playerName, skin));
        var updated = with(list, publishedVersion, borderCenterX, borderCenterZ, borderDiameter, bottomY, entry, state);
        return updated.equals(this) ? this : updated;
    }

    /**
     * The build range between {@code minY} and {@code maxY}: the blocks the world border lets builders reach, which
     * is what publishing scans. An odd diameter leaves the extra block on the positive side.
     */
    public Box range(int minY, int maxY) {
        int minX = borderCenterX - borderDiameter / 2, minZ = borderCenterZ - borderDiameter / 2;
        return new Box(new Cell(minX, minY, minZ), new Cell(minX + borderDiameter - 1, maxY, minZ + borderDiameter - 1));
    }

    private Draft with(List<Participant> participants, int publishedVersion, int centerX, int centerZ, int diameter,
                       Integer bottomY, Point entry, State state) {
        return new Draft(id, name, source, participants, publishedVersion, packId, centerX, centerZ, diameter, bottomY, entry,
                credits, newLobby, state, look);
    }
}
