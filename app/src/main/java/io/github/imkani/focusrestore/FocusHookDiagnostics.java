/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.os.Bundle;
import android.util.Log;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Set;

/** SystemUI 进程内的日志入口与有界去重。 */
final class FocusHookDiagnostics {
    static final String TAG = "HyperOS3FocusRestore";

    /** Verbose diagnostics are debug-build only; see {@link #debug(String)}. */
    static final boolean VERBOSE_LOG = BuildConfig.DEBUG;

    /** Cap on remembered notification keys for one-shot extras diagnosis. */
    private static final int MAX_DIAGNOSED_KEYS = 64;

    /** Insertion-ordered so eviction drops the oldest diagnosed key first. */
    private final Set<String> diagnosedExtrasKeys =
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>());

    /**
     * True only the first time a notification key is diagnosed. {@code inspectExpanded} runs on
     * every layout pass, so an unguarded inventory line would flood the log and hide the signal.
     */
    boolean firstDiagnosis(String key) {
        if (key == null) return false;
        synchronized (diagnosedExtrasKeys) {
            if (!diagnosedExtrasKeys.add(key)) return false;
            while (diagnosedExtrasKeys.size() > MAX_DIAGNOSED_KEYS) {
                Iterator<String> oldest = diagnosedExtrasKeys.iterator();
                oldest.next();
                oldest.remove();
            }
            return true;
        }
    }

    static void log(String value) {
        Log.i(TAG, value);
        FocusHookBridge.log(TAG + ": " + value);
    }

    /**
     * Verbose diagnostics for debug builds only, so release logging keeps its previous volume.
     * The {@code DIAG} marker keeps these greppable in a captured logcat or LSPosed log.
     */
    static void debug(String value) {
        if (!VERBOSE_LOG) return;
        Log.i(TAG, "DIAG " + value);
        FocusHookBridge.log(TAG + ": DIAG " + value);
    }

    static void error(String stage, Throwable t) {
        Log.e(TAG, stage, t);
        FocusHookBridge.log(TAG + " ERROR " + stage + ": " + Log.getStackTraceString(t));
    }

    /**
     * Every {@code miui.focus.*} extras key with its value kind, so a missing or mistyped key is
     * visible directly instead of being inferred from a later failure.
     */
    static String focusExtrasInventory(Bundle extras) {
        if (extras == null) return "focusExtras=none";
        StringBuilder text = new StringBuilder("focusExtras=[");
        int count = 0;
        for (String name : extras.keySet()) {
            if (name == null || !name.startsWith("miui.focus.")) continue;
            if (count > 0) text.append(',');
            if (++count > 24) { text.append(",..."); break; }
            Object value = extras.get(name);
            text.append(name).append(':');
            if (value == null) text.append("null");
            else if (value instanceof String) text.append(((String) value).trim().length());
            else if (value instanceof Bundle) text.append("Bundle(").append(((Bundle) value).keySet().size()).append(')');
            else text.append(value.getClass().getSimpleName());
        }
        return text.append(']').toString();
    }
}
