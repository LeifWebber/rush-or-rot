package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackLook;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.workshop.CreditsEdit;
import dev.rushorrot.core.lobby.workshop.InfoText;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.DialogStamps;
import dev.rushorrot.lobby.ButtonMenu;
import dev.rushorrot.lobby.ButtonMenu.Button;
import dev.rushorrot.lobby.pack.PackIcons;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.permission.RushOrRotPermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The lobby info dialog: where builders name a draft, pick its icon and write its description, where workshop
 * administrators set its credits, and, opened from the publish book once nothing blocks publishing, where they
 * publish it. Opened from the draft's page of the workshop chest, from the toolbox and from the publish book; the
 * pages are {@link LobbyInfoPages}.
 *
 * <p>Leaving the info page by any button but "不保存，关闭" saves it first, Esc included, and saves only the boxes the
 * player changed from what the page showed, so two builders with the page open do not undo each other. A value that
 * cannot be kept brings the page back with what was typed and the reason in red; nothing is cut silently. The credits
 * change one person a click, each against the credits as they are then ({@link Workshop#editCredits}). A click is a
 * request, never a capability: the workshop checks every one again.
 */
final class LobbyInfoDialog {
    private static final DialogStamps STAMPS = new DialogStamps(LobbyInfoPages.ACTIONS);
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    static { DialogClicks.registerWithPayload(LobbyInfoPages.ACTIONS, LobbyInfoDialog::clicked); }

    /** One player's dialog: the draft, where it was opened from, and what the page they see was built from. */
    private static final class Session {
        final String draftId;
        /** Opened from the workshop chest's draft page, which closing the dialog returns to. */
        final boolean fromMenu;
        /** What the info page's boxes showed. */
        String name = "", description = "";
        boolean glint;
        /** The credits page's people, in its buttons' order. */
        List<Credit> listed = List.of();
        /** Whom the person page edits; null while it adds somebody. */
        Credit editing;
        /** What the page editor's boxes showed for {@link #editing}'s page. */
        PageForm pageShown;

        Session(String draftId, boolean fromMenu) { this.draftId = draftId; this.fromMenu = fromMenu; }
    }

    private LobbyInfoDialog() {}

    /** Opens the info page of {@code draftId}; {@code fromMenu}: closing it goes back to the workshop chest's draft page. */
    static void open(Workshop workshop, ServerPlayer player, String draftId, boolean fromMenu) {
        if (!RushOrRotPermissions.isWorkshopBuilder(player) || workshop.draft(draftId).isEmpty()) return;
        // The client shows one screen: a chest left open underneath would keep answering clicks nobody sees.
        if (ButtonMenu.isMenu(player)) player.closeContainer();
        var session = new Session(draftId, fromMenu);
        SESSIONS.put(player.getUUID(), session);
        info(workshop, player, session, null, null);
    }

    /** The player left the server: their dialog answers nothing any more. */
    static void forget(ServerPlayer player) {
        SESSIONS.remove(player.getUUID());
        STAMPS.forget(player);
    }

    /** Test seam: the page {@code player} was shown last is still theirs to answer. */
    static boolean showing(ServerPlayer player) { return SESSIONS.containsKey(player.getUUID()); }

    // ---- Pages ---------------------------------------------------------------------------------------------------

    /** What was typed into the info page, to show again when it is refused. */
    private record Typed(String name, boolean glint, String description) {}

    private static void info(Workshop workshop, ServerPlayer player, Session session, Typed typed, String error) {
        var draft = workshop.draft(session.draftId).orElse(null);
        if (draft == null) { end(workshop, player, session, false); return; }
        session.name = draft.name();
        session.glint = draft.look().glint();
        session.description = draft.look().description() == null ? "" : draft.look().description();
        boolean admin = RushOrRotPermissions.isWorkshopAdmin(player);
        var publishAs = publishAs(workshop, player, draft);
        var result = workshop.checks().result(draft.id()).orElse(null);
        var look = typed == null ? draft.look() : new PackLook(draft.look().icon(), typed.glint(), typed.description());
        show(player, LobbyInfoPages.info(new LobbyInfoPages.Info(typed == null ? draft.name() : typed.name(), look, draft.credited(), admin,
                publishAs.orElse(null), publishAs.isPresent() ? null : publishNote(workshop, player, draft, admin),
                publishAs.isPresent() && result != null ? result.warnings() : 0,
                workshop.publishJob(draft.id()).filter(job -> job.stage() == PublishJob.Stage.FAILED).isPresent(), error)));
    }

    /** The file a publish by {@code player} would write now, as told to people; empty when they cannot publish now. */
    private static Optional<String> publishAs(Workshop workshop, ServerPlayer player, Draft draft) {
        if (!RushOrRotPermissions.isWorkshopAdmin(player) || workshop.buildingIn(player).filter(d -> d.id().equals(draft.id())).isEmpty()
                || HotbarBooks.input(workshop, draft.id(), true, HotbarBooks.Book.PUBLISH).form() != HotbarBooks.Form.SIGNABLE) return Optional.empty();
        return Optional.of(workshop.nextPublishFile(draft.id()).orElse(draft.packId() == null ? "首次发布，生成新的包 id" : "作为新大厅，生成新的包 id"));
    }

    /** Why the info page has no publish button for {@code player}. */
    private static String publishNote(Workshop workshop, ServerPlayer player, Draft draft, boolean admin) {
        if (!admin) return "发布需要工坊管理员";
        if (workshop.buildingIn(player).filter(d -> d.id().equals(draft.id())).isEmpty()) return "要发布：进入这份草稿，验收清单没有问题后右键快捷栏第 8 格的发布书";
        return switch (HotbarBooks.input(workshop, draft.id(), true, HotbarBooks.Book.PUBLISH).form()) {
            case PUBLISHING -> "正在发布：现在保存的内容下次发布才用上";
            case CHECKING -> "正在检查，稍后再打开就能发布";
            default -> "验收清单还有问题挡着发布，处理完这里才有“发布”按钮";
        };
    }

    private static void credits(Workshop workshop, ServerPlayer player, Session session, String error) {
        var draft = workshop.draft(session.draftId).orElse(null);
        if (draft == null) { end(workshop, player, session, false); return; }
        if (!RushOrRotPermissions.isWorkshopAdmin(player)) { info(workshop, player, session, null, Workshop.NEEDS_ADMIN); return; }
        var credits = draft.credited();
        session.listed = credits.all();
        session.editing = null;
        show(player, LobbyInfoPages.credits(credits, error));
    }

    /** The person page for {@code session.editing}, or for a new person; {@code typed} is what a refused save typed. */
    private static void person(Workshop workshop, ServerPlayer player, Session session, LobbyInfoPages.Person typed) {
        if (typed != null) { show(player, typed); return; }
        var who = session.editing;
        if (who == null) { show(player, LobbyInfoPages.person(new LobbyInfoPages.Person(true, "", "", false, null, null))); return; }
        var credits = workshop.draft(session.draftId).map(Draft::credited).orElse(null);
        if (credits == null || !credits.all().contains(who)) { credits(workshop, player, session, CreditsEdit.GONE); return; }
        // A name that only repeats the player name was never typed as a nickname: its box stays empty.
        var nickname = who.name().equals(who.account()) ? "" : who.name();
        show(player, LobbyInfoPages.person(new LobbyInfoPages.Person(false, nickname, who.account() == null ? "" : who.account(),
                CreditsEdit.author(credits, who), who.page(), null)));
    }

    /** The page editor for {@code session.editing}'s page (design 自定义假人 4); {@code typed} is what a refused save typed. */
    private static void personPage(Workshop workshop, ServerPlayer player, Session session, PageForm typed, String error) {
        var who = session.editing;
        var credits = workshop.draft(session.draftId).map(Draft::credited).orElse(null);
        if (who == null || credits == null || !credits.all().contains(who)) { credits(workshop, player, session, CreditsEdit.GONE); return; }
        // A page brought back refused keeps what it was opened over, the base its save is judged against.
        if (typed == null) session.pageShown = PageForm.of(who.page());
        show(player, StandPages.pageEditor(LobbyInfoPages.ACTIONS, "大厅信息", "「" + who.name() + "」的展位",
                typed == null ? session.pageShown : typed, error, "person-page-save", "person-back"));
    }

    /** {@code person}, as the draft credits them now: identified as the credits do, found by their line. */
    private static Credit current(Workshop workshop, Session session, Credit person) {
        if (person == null) return null;
        return workshop.draft(session.draftId).flatMap(d -> d.credited().all().stream().filter(c -> c.sameLine(person)).findFirst()).orElse(null);
    }

    private static void show(ServerPlayer player, LobbyInfoPages.Person typed) { show(player, LobbyInfoPages.person(typed)); }

    private static void confirm(Workshop workshop, ServerPlayer player, Session session) {
        var draft = workshop.draft(session.draftId).orElse(null);
        var publishAs = draft == null ? Optional.<String>empty() : publishAs(workshop, player, draft);
        if (publishAs.isEmpty()) { info(workshop, player, session, null, draft == null ? null : "现在不能发布了"); return; }
        var result = workshop.checks().result(draft.id());
        long warnings = result.map(WorkshopChecks.Result::warnings).orElse(0L);
        int links = result.map(r -> r.links().size()).orElse(0);
        show(player, LobbyInfoPages.confirm(draft.name(), draft.look(), draft.credited(), publishAs.get(), warnings, links));
    }

    private static void show(ServerPlayer player, MultiActionDialog dialog) {
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(STAMPS.stamp(player, dialog))));
    }

    /** Closes the dialog; {@code back}: to the workshop chest's draft page when it was opened from there. */
    private static void end(Workshop workshop, ServerPlayer player, Session session, boolean back) {
        SESSIONS.remove(player.getUUID(), session);
        STAMPS.forget(player);
        player.connection.send(ClientboundClearDialogPacket.INSTANCE);
        if (back && session.fromMenu && workshop.draft(session.draftId).isPresent()) WorkshopMenu.openDraft(workshop, player, session.draftId);
    }

    // ---- Clicks --------------------------------------------------------------------------------------------------

    private static void clicked(ServerPlayer player, String path, Optional<Tag> payload) {
        // A second click on the same page, or one on a page already replaced, is dropped.
        var accepted = STAMPS.accept(player, path);
        if (accepted.isEmpty()) return;
        var session = SESSIONS.get(player.getUUID());
        var workshop = Workshop.get(player.level().getServer()).orElse(null);
        if (session == null || workshop == null || !RushOrRotPermissions.isWorkshopBuilder(player)) {
            forget(player);
            player.connection.send(ClientboundClearDialogPacket.INSTANCE);
            return;
        }
        var values = payload.filter(CompoundTag.class::isInstance).map(CompoundTag.class::cast).orElseGet(CompoundTag::new);
        String action = accepted.get();
        int slash = action.indexOf('/');
        String verb = slash < 0 ? action : action.substring(0, slash);
        String rest = slash < 0 ? "" : action.substring(slash + 1);
        switch (verb) {
            case DialogStamps.CLOSE -> end(workshop, player, session, true);
            case "save" -> { if (save(workshop, player, session, values)) end(workshop, player, session, true); }
            case "credits" -> { if (save(workshop, player, session, values)) credits(workshop, player, session, null); }
            case "icon" -> { if (save(workshop, player, session, values)) pickIcon(workshop, player, session); }
            case "publish" -> { if (save(workshop, player, session, values)) confirm(workshop, player, session); }
            case "publish-yes" -> publish(workshop, player, session);
            case "info" -> info(workshop, player, session, null, null);
            case "list" -> credits(workshop, player, session, null);
            case "person" -> {
                if (!RushOrRotPermissions.isWorkshopAdmin(player)) { info(workshop, player, session, null, Workshop.NEEDS_ADMIN); return; }
                if (rest.equals("new")) session.editing = null;
                else {
                    int index;
                    try { index = Integer.parseInt(rest); } catch (NumberFormatException forged) { index = -1; }
                    if (index < 0 || index >= session.listed.size()) { credits(workshop, player, session, null); return; }
                    session.editing = session.listed.get(index);
                }
                person(workshop, player, session, null);
            }
            case "person-save" -> { if (savePerson(workshop, player, session, values) != null) credits(workshop, player, session, null); }
            case "person-page" -> {
                // Leaving the person page saves it first, as every page but the lists does.
                if (session.editing == null) { credits(workshop, player, session, null); return; }
                var saved = savePerson(workshop, player, session, values);
                if (saved == null) return;
                session.editing = saved;
                personPage(workshop, player, session, null, null);
            }
            case "person-page-save" -> savePersonPage(workshop, player, session, values);
            case "person-back" -> person(workshop, player, session, null);
            case "person-forward", "person-remove" -> {
                var who = session.editing;
                if (who == null) { credits(workshop, player, session, null); return; }
                var refusal = workshop.editCredits(player, session.draftId,
                        credits -> verb.equals("person-remove") ? CreditsEdit.remove(credits, who) : CreditsEdit.forward(credits, who));
                credits(workshop, player, session, refusal.orElse(null));
            }
            default -> end(workshop, player, session, false);
        }
    }

    /**
     * Saves what the info page's boxes hold, those changed from what it showed; a box the click did not carry counts
     * as unchanged. Returns whether it was kept: when not, the page is back with what was typed and the reason.
     */
    private static boolean save(Workshop workshop, ServerPlayer player, Session session, CompoundTag values) {
        var name = InfoText.line(values.getStringOr(LobbyInfoPages.NAME, session.name));
        var description = InfoText.text(values.getStringOr(LobbyInfoPages.DESCRIPTION, session.description)).strip();
        boolean glint = values.getBooleanOr(LobbyInfoPages.GLINT, session.glint);
        // The draft's own rules refuse these too, in the pack's words; here they are told in the page's.
        String refusal = InfoText.codePoints(name) > PackManifest.MAX_NAME ? "大厅名最多 " + PackManifest.MAX_NAME + " 个字，现在 " + InfoText.codePoints(name) + " 个字"
                : InfoText.codePoints(description) > PackLook.MAX_DESCRIPTION ? "简介最多 " + PackLook.MAX_DESCRIPTION + " 个字，现在 " + InfoText.codePoints(description) + " 个字"
                : workshop.editInfo(player, session.draftId, new Workshop.InfoEdit(name.isEmpty() || name.equals(session.name) ? null : name,
                        glint == session.glint ? null : glint, description.equals(session.description) ? null : description)).orElse(null);
        if (refusal == null) return true;
        info(workshop, player, session, new Typed(name.isEmpty() ? session.name : name, glint, description), refusal);
        return false;
    }

    /**
     * Saves the person page. Returns whom it saved, as the draft credits them now; null when it did not, the page then
     * back with what was typed and the reason, or the list when there is nothing to show again.
     */
    private static Credit savePerson(Workshop workshop, ServerPlayer player, Session session, CompoundTag values) {
        var who = session.editing;
        var nickname = values.getStringOr(LobbyInfoPages.NICKNAME, "");
        var account = values.getStringOr(LobbyInfoPages.ACCOUNT, "");
        boolean author = values.getStringOr(LobbyInfoPages.ROLE, LobbyInfoPages.ROLE_COAUTHOR).equals(LobbyInfoPages.ROLE_AUTHOR);
        var put = new Credit[1];
        var refusal = workshop.editCredits(player, session.draftId, credits -> {
            var outcome = who == null ? CreditsEdit.add(credits, nickname, account, author) : CreditsEdit.change(credits, who, nickname, account, author);
            put[0] = outcome.person();
            return outcome;
        }).orElse(null);
        var saved = refusal == null ? current(workshop, session, put[0]) : null;
        if (saved != null) return saved;
        // Whoever the page edited is gone, or the viewer may not edit: nothing typed is worth showing again.
        if (refusal == null || refusal.equals(CreditsEdit.GONE) || refusal.equals(Workshop.NEEDS_ADMIN)) credits(workshop, player, session, refusal);
        else person(workshop, player, session, new LobbyInfoPages.Person(who == null, InfoText.line(nickname), InfoText.line(account), author,
                who == null ? null : who.page(), refusal));
        return null;
    }

    /**
     * Saves the page editor onto {@code session.editing}, as {@link PageForm#save} judges it against the page the editor
     * was opened over: their person page comes back, or the editor with the reason, or with the page somebody else
     * saved meanwhile.
     */
    private static void savePersonPage(Workshop workshop, ServerPlayer player, Session session, CompoundTag values) {
        var who = session.editing;
        var base = session.pageShown;
        if (who == null || base == null) { credits(workshop, player, session, null); return; }
        var typed = PageForm.read(values, base);
        var put = new Credit[1];
        var stale = new boolean[1];
        var refusal = workshop.editCredits(player, session.draftId, credits -> {
            // Found by their line: a player found for them meanwhile changes nothing typed here.
            var now = credits.all().stream().filter(c -> c.sameLine(who)).findFirst().orElse(null);
            if (now == null) return new CreditsEdit.Outcome(credits, CreditsEdit.GONE);
            put[0] = now;
            var read = typed.save(base, now.page());
            stale[0] = read.outcome() == SaveOutcome.STALE;
            if (read.outcome() == SaveOutcome.UNCHANGED) return new CreditsEdit.Outcome(credits, null, now);
            if (read.outcome() != SaveOutcome.SAVED) return new CreditsEdit.Outcome(credits, read.refusal());
            var outcome = CreditsEdit.page(credits, now, read.page());
            put[0] = outcome.person();
            return outcome;
        }).orElse(null);
        if (refusal != null) {
            if (refusal.equals(CreditsEdit.GONE) || refusal.equals(Workshop.NEEDS_ADMIN)) credits(workshop, player, session, refusal);
            else if (stale[0]) {
                session.editing = put[0];
                personPage(workshop, player, session, null, refusal);
            } else personPage(workshop, player, session, typed, refusal);
            return;
        }
        var saved = current(workshop, session, put[0]);
        if (saved == null) { credits(workshop, player, session, CreditsEdit.GONE); return; }
        session.editing = saved;
        person(workshop, player, session, null);
    }

    private static void publish(Workshop workshop, ServerPlayer player, Session session) {
        var draft = workshop.buildingIn(player).filter(d -> d.id().equals(session.draftId)).orElse(null);
        var refusal = draft == null ? Optional.of("只能在这份草稿里发布") : workshop.publishHere(player);
        if (refusal.isPresent()) { info(workshop, player, session, null, refusal.get()); return; }
        end(workshop, player, session, false);
        Notices.hint(player, "开始发布 " + Notices.key(draft.name()) + " · 完成后聊天栏会通知");
    }

    // ---- The icon ------------------------------------------------------------------------------------------------

    /**
     * A dialog cannot show the player's inventory, so the icon is picked in a chest: clicking any item of one's own
     * makes its type the icon, and the info page comes back.
     */
    private static void pickIcon(Workshop workshop, ServerPlayer player, Session session) {
        STAMPS.forget(player);
        player.connection.send(ClientboundClearDialogPacket.INSTANCE);
        ButtonMenu.open(player, Component.literal("选择图标"), workshop.throttle, new ButtonMenu.Spec() {
            @Override public boolean valid(ServerPlayer owner) {
                return Workshop.get(owner.level().getServer()).orElse(null) == workshop && RushOrRotPermissions.isWorkshopBuilder(owner)
                        && workshop.draft(session.draftId).isPresent() && SESSIONS.get(owner.getUUID()) == session;
            }
            @Override public List<Button> buttons(ServerPlayer owner) {
                var look = workshop.draft(session.draftId).map(Draft::look).orElse(PackLook.NONE);
                return List.of(new Button(PackIcons.item(look), "图标", "info", "", List.of(
                                "点一下你背包里的任意物品，把它设为图标",
                                "物品留在你背包里；只记物品种类，",
                                "药水种类、旗帜图案、头颅皮肤不会保留",
                                look.icon() == null ? "现在：默认的收纳袋" : "现在：" + look.icon())).glowing(look.glint()),
                        new Button(Items.ARROW, "返回", "back", ""));
            }
            @Override public void act(ServerPlayer owner, Button button) {
                if (button.action().equals("back")) back(owner);
            }
            @Override public boolean pick(ServerPlayer owner, ItemStack item) {
                var refusal = workshop.setIcon(owner, session.draftId, item);
                if (refusal.isPresent()) { Notices.refuse(owner, refusal.get()); return true; }
                back(owner);
                return true;
            }
            private void back(ServerPlayer owner) {
                owner.closeContainer();
                info(workshop, owner, session, null, null);
            }
        });
    }
}
