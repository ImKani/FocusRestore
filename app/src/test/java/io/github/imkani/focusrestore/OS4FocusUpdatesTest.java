/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import io.github.imkani.focusrestore.HyperOS4FocusController.DisplayItem;
import io.github.imkani.focusrestore.HyperOS4FocusController.ShortPress;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class OS4FocusUpdatesTest {
    @Test public void savedMediaOptionsDoNotInterceptOtherKinds() {
        for (boolean enabled : new boolean[]{false, true}) {
            for (boolean direct : new boolean[]{false, true}) {
                FocusRestoreSettings.Editor editor = FocusRestoreSettings.edit()
                        .independentFocusBanner(false).mediaFocusEnabled(enabled)
                        .mediaFocusCastDirect(direct).mediaFocusNativeBanner(!direct);
                for (int kind : new int[]{FocusKind.NORMAL, FocusKind.DEVICE, FocusKind.MEDIA}) {
                    boolean media = kind == FocusKind.MEDIA && enabled;
                    assertEquals(media ? ShortPress.BANNER : ShortPress.NONE,
                            press(kind, editor.allowFocusClick(false)));
                    assertEquals(media ? ShortPress.BANNER : ShortPress.CONTENT,
                            press(kind, editor.allowFocusClick(true).notificationRowClickFallback(false)));
                    assertEquals(media ? ShortPress.BANNER : ShortPress.ROW,
                            press(kind, editor.notificationRowClickFallback(true)));
                }
            }
        }
    }

    @Test public void independentBannerKeepsPriorityEvenIfLegacyClicksAreOff() {
        for (int kind : new int[]{FocusKind.NORMAL, FocusKind.DEVICE, FocusKind.MEDIA}) {
            assertEquals(ShortPress.BANNER, press(kind, FocusRestoreSettings.edit()
                    .independentFocusBanner(true).mediaFocusEnabled(false).allowFocusClick(false)));
        }
    }

    private static ShortPress press(int kind, FocusRestoreSettings.Editor editor) {
        return ShortPress.resolve(kind, HookSettings.fromSettings(editor.build()));
    }

    @Test public void providerRefreshDistinguishesRebindingFromMediaContentChanges() {
        FocusRestoreSettings.Editor editor = FocusRestoreSettings.edit().mediaFocusEnabled(false)
                .independentFocusBanner(false).allowFocusClick(false).mediaBriefDisplay(false);
        HookSettings off = HookSettings.fromSettings(editor.build());
        HookSettings on = HookSettings.fromSettings(editor.mediaFocusEnabled(true).build());
        HookSettings brief = HookSettings.fromSettings(editor.mediaBriefDisplay(true).build());
        HookSettings allow = HookSettings.fromSettings(editor.allowFocusClick(true).build());
        assertTrue(new HookSettingsCoordinator.Change(off, on).mediaContentChanged);
        assertTrue(new HookSettingsCoordinator.Change(on, off).hostChanged);
        assertTrue(new HookSettingsCoordinator.Change(on, brief).mediaContentChanged);
        assertFalse(new HookSettingsCoordinator.Change(brief, allow).mediaContentChanged);
        assertTrue(new HookSettingsCoordinator.Change(brief, allow).hostChanged);
        assertFalse(new HookSettingsCoordinator.Change(allow, HookSettings.fromSettings(editor.build())).hostChanged);
    }

    @Test public void recomputingInInsertionOrderDoesNotStealTheMostRecentFocus() {
        Object a = new Object(), b = new Object();
        DisplayItem first = update(a, "A", null, 1, true);
        DisplayItem second = update(b, "B", null, 2, true);
        DisplayItem newest = update(a, "A", first, 3, true);
        DisplayItem recalculatedA = update(a, "A", newest, 4, false);
        DisplayItem recalculatedB = update(b, "B", second, 5, false);
        List<DisplayItem> queue = Arrays.asList(recalculatedB, recalculatedA);
        queue.sort(DisplayItem::compareForDisplay);
        assertSame(recalculatedA, queue.get(0));
        assertEquals(3, recalculatedA.prioritySequence);
        assertEquals(5, recalculatedB.updateSequence);
        assertTrue(recalculatedA.sharesActiveEntry(first));
        assertTrue(DisplayItem.compareForDisplay(update(b, "B", recalculatedB, 6, true), recalculatedA) < 0);
        assertEquals(7, update(new Object(), "B", recalculatedB, 7, false).prioritySequence);
        assertFalse(update(a, "A", null, 8, false).sharesActiveEntry(recalculatedA));
    }

    @Test public void displayParseCannotCrossNotificationContentOrFormattingBoundaries() {
        Object sbn = new Object();
        String raw = "{\"title\":\"出发\",\"desc1\":\"到达\"}";
        FocusRestoreSettings.Editor editor = FocusRestoreSettings.edit().islandGeneralSeparator("/")
                .islandSideSeparator("-").islandTextMode(FocusRestoreSettings.ISLAND_TEXT_MODE_FULL);
        HookSettings settings = HookSettings.fromSettings(editor.build());
        IslandRuleTextCoordinator.DisplayParse result = new IslandRuleTextCoordinator.DisplayParse(sbn, raw, settings);
        assertNotNull(result.parsed);
        assertTrue(result.matches(sbn, new String(raw), HookSettings.fromSettings(editor.build())));
        assertFalse(result.matches(new Object(), raw, settings));
        assertFalse(result.matches(null, raw, settings));
        assertFalse(result.matches(sbn, raw.replace("出发", "起点"), settings));
        assertFalse(result.matches(sbn, raw, HookSettings.fromSettings(editor.islandGeneralSeparator("+").build())));
        assertFalse(result.matches(sbn, raw, HookSettings.fromSettings(editor.islandGeneralSeparator("/")
                .islandSideSeparator("/").build())));
        assertFalse(result.matches(sbn, raw, HookSettings.fromSettings(editor.islandSideSeparator("-")
                .islandTextMode(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT).build())));
    }

    @Test public void delayedRequestsCannotBorrowReplacementSequenceOrSnapshot() {
        Object entry = new Object();
        DisplayItem old = update(entry, "A", null, 1, true);
        DisplayItem live = update(entry, "A", old, 2, true);
        List<Long> accepted = new ArrayList<>();
        ArrayDeque<Runnable> pending = new ArrayDeque<>();
        for (DisplayItem queued : Arrays.asList(old, live)) {
            pending.add(() -> {
                if (queued.canStartRule(live, live.ruleNotification, 7)) accepted.add(queued.updateSequence);
            });
        }
        while (!pending.isEmpty()) pending.remove().run();
        assertEquals(Arrays.asList(2L), accepted);
        assertFalse(live.canStartRule(null, live.ruleNotification, 7));
        assertFalse(live.canStartRule(live, old.ruleNotification, 7));
        assertFalse(live.canStartRule(live, live.ruleNotification, 8));
        assertFalse(live.canStartRule(update(entry, "A", live, 3, false), live.ruleNotification, 7));
    }

    private static DisplayItem update(Object entry, String key, DisplayItem prior, long sequence, boolean posted) {
        DisplayItem item = new DisplayItem(entry, key, "app", "正文", "island", null, null, null,
                null, null, false, false, false, false, 100, FocusKind.NORMAL, null);
        item.ruleNotification = new Object();
        item.rulePayloadDigest = "same-digest";
        item.requestedRuleGeneration = 7;
        item.recordCollectionUpdate(prior, sequence, posted);
        return item;
    }
}
