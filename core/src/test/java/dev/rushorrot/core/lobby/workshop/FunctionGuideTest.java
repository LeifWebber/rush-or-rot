package dev.rushorrot.core.lobby.workshop;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.BookLayout;
import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FunctionGuideTest {
    /** Every marker the toolbox can hand out: each function in each of its forms, zones as both shapes. */
    private static List<MarkerSpec> markers() {
        var out = new ArrayList<MarkerSpec>();
        for (var f : LobbyFunction.values()) out.addAll(FunctionGuide.forms(f));
        return out;
    }

    @Test void everyFunctionIsInExactlyOneGroup() {
        var seen = EnumSet.noneOf(LobbyFunction.class);
        for (var g : FunctionGuide.Group.values())
            for (var f : g.functions) {
                assertTrue(seen.add(f), f.id() + " is in two groups");
                assertEquals(g, FunctionGuide.Group.of(f));
            }
        assertEquals(EnumSet.allOf(LobbyFunction.class), seen);
    }

    @Test void theCourtyardKeepsItsLandingAndBoothsTogether() {
        var courtyard = FunctionGuide.Group.COURTYARD.functions;
        assertTrue(courtyard.containsAll(List.of(COURTYARD, LANDING_MONSTER, DISPLAY_SLOT, PAGE_PREV, PAGE_NEXT)));
        assertEquals(List.of(VAULT, OMINOUS_VAULT, LOCKER), courtyard.subList(courtyard.indexOf(VAULT), courtyard.indexOf(LOCKER) + 1),
                "The locker sits right after the vaults it serves");
        assertTrue(FunctionGuide.tips(LOCKER).getFirst().contains("5 格"), FunctionGuide.tips(LOCKER).toString());
        assertEquals(FunctionGuide.Group.ALTAR, FunctionGuide.Group.of(LANDING_ALTAR));
        var altar = FunctionGuide.Group.ALTAR.functions;
        assertEquals(TRADER, altar.getLast(), "The trader waits beside the altar, not in the courtyard");
        assertEquals(List.of("放在复生祭坛旁，16 格以内"), FunctionGuide.tips(TRADER));
    }

    @Test void everyLineIsPlainAndNarrow() {
        for (var g : FunctionGuide.Group.values()) assertTrue(g.summary.length() <= FunctionGuide.LINE, g.summary);
        for (var spec : markers())
            for (var line : FunctionGuide.lore(spec)) {
                assertTrue(line.length() <= FunctionGuide.LINE, line.length() + " characters: " + line);
                assertFalse(line.contains("**") || line.contains("[[") || line.contains("{{"), "No markup: " + line);
            }
    }

    @Test void thePurposeComesFirstAndFitsTheActionBar() {
        for (var f : LobbyFunction.values()) {
            var purpose = FunctionGuide.purpose(f);
            assertFalse(purpose.isBlank(), f.id());
            assertTrue(purpose.length() <= 30, purpose);
            assertTrue(FunctionGuide.tips(f).size() <= 2, f.id());
        }
        var lore = FunctionGuide.lore(MarkerSpec.simple(LANDING_MONSTER, Binding.POINT));
        assertEquals(FunctionGuide.purpose(LANDING_MONSTER), lore.getFirst());
        assertTrue(lore.stream().anyMatch(l -> l.contains("【怪物庭院】")), "The landing points at the courtyard: " + lore);
    }

    @Test void countsFollowTheFunctionRules() {
        assertEquals("必需 · 3–16 个", FunctionGuide.count(LANDING_MONSTER));
        assertEquals("必需 · 至少 1 个", FunctionGuide.count(COURTYARD));
        assertEquals("必需 · 3–16 个", FunctionGuide.count(LANDING_ALTAR));
        assertEquals("必需 · 1–4 个", FunctionGuide.count(PODIUM));
        assertEquals("必需 · 3–60 个", FunctionGuide.count(ARCHIVE_SLOT));
        assertEquals("必需 · 至少 1 个", FunctionGuide.count(ARCHIVE_INDEX));
        assertEquals("必需 · 1–4 个", FunctionGuide.count(MOD_AUTHOR_SLOT));
        assertEquals("可选 · 最多 8 个", FunctionGuide.count(ARCHIVE_TITLE));
        assertEquals("可选 · 最多 8 个", FunctionGuide.count(AUTHOR_SLOT));
        assertEquals("必需 · 不放时安装会补一个临时讲台", FunctionGuide.count(RULES));
        assertEquals("必需 · 不放时安装会补一个临时宝库", FunctionGuide.count(OMINOUS_VAULT));
        assertEquals("必需 · 不放时安装会在宝库旁补一个临时寄存柜", FunctionGuide.count(LOCKER));
        assertEquals("必需 · 不放时安装会在祭坛旁补一个临时模型", FunctionGuide.count(TRADER));
    }

    @Test void zonesNameTheirShape() {
        assertEquals("连片区域", FunctionGuide.formName(MarkerSpec.flood(COURTYARD, Set.of())));
        assertEquals("方框区域", FunctionGuide.formName(MarkerSpec.box(COURTYARD, 1, 1, 1)));
        assertEquals("点", FunctionGuide.formName(MarkerSpec.simple(LANDING_MONSTER, Binding.POINT)));
        assertTrue(FunctionGuide.lore(MarkerSpec.box(COURTYARD, 2, 2, 2)).contains("空手右键标记调整大小"));
    }

    @Test void formsCoverEveryBindingInAStableOrder() {
        assertEquals(List.of(MarkerSpec.flood(ASSEMBLY, Set.of()), MarkerSpec.box(ASSEMBLY, 2, 2, 2), MarkerSpec.simple(ASSEMBLY, Binding.SEAT)),
                FunctionGuide.forms(ASSEMBLY));
        assertEquals(List.of(MarkerSpec.simple(ROLE_ZOMBIE, Binding.MODEL), MarkerSpec.simple(ROLE_ZOMBIE, Binding.CLICK)), FunctionGuide.forms(ROLE_ZOMBIE));
        for (var f : LobbyFunction.values()) {
            int expected = f.bindings().size() + (f.bindings().contains(Binding.ZONE) ? 1 : 0);
            assertEquals(expected, FunctionGuide.forms(f).size(), f.id());
        }
    }

    @Test void onlyFunctionsWithSeveralFormsNameTheForm() {
        assertEquals("席位", FunctionGuide.formLabel(MarkerSpec.simple(ASSEMBLY, Binding.SEAT)));
        assertEquals("连片区域", FunctionGuide.formLabel(MarkerSpec.flood(COURTYARD, Set.of())));
        assertEquals("模型", FunctionGuide.formLabel(MarkerSpec.simple(MERCHANT, Binding.MODEL)));
        assertEquals("", FunctionGuide.formLabel(MarkerSpec.simple(RULES, Binding.CLICK)));
        assertEquals("", FunctionGuide.formLabel(MarkerSpec.simple(LANDING_CENTRAL, Binding.POINT)));
    }

    @Test void manualPagesFitABookPage() {
        for (var page : WorkshopManualText.pages())
            assertTrue(BookLayout.wrappedLines(page.text()) <= BookLayout.PAGE_LINES, BookLayout.wrappedLines(page.text()) + " lines: " + page.text());
    }

    @Test void manualNamesOnlyRealFunctions() {
        var names = java.util.Arrays.stream(LobbyFunction.values()).map(LobbyFunction::displayName).collect(java.util.stream.Collectors.toSet());
        var bracketed = java.util.regex.Pattern.compile("【([^】]*)】");
        for (var page : WorkshopManualText.pages()) {
            var matcher = bracketed.matcher(page.text());
            while (matcher.find()) assertTrue(names.contains(matcher.group(1)), "【" + matcher.group(1) + "】 is no function's name");
        }
    }
}
