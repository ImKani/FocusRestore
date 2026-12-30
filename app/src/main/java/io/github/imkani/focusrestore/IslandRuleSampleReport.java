/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** 复用捕获 Provider 的身份检查，仅接收受限示例，不接收通知原文 JSON、规则正文或文件名。 */
final class IslandRuleSampleReport {
    static final String METHOD = "fill_rule_sample_v1";
    private static final String TAG = "FocusRestoreRules";

    private IslandRuleSampleReport() { }

    static Bundle encode(IslandRulePublisher.Head head, String winner, String pkg, int mode,
            long generation, byte[] fields) {
        Bundle request = new Bundle();
        request.putString("target", head.sampleToken == null ? head.session : head.sampleToken);
        request.putLong("revision", head.revision);
        request.putString("winner", winner);
        request.putString("package", pkg);
        request.putInt("mode", mode);
        request.putLong("generation", generation);
        request.putByteArray("fields", fields);
        return request;
    }

    private static boolean authorized(Context app, int mode, long generation) {
        // 不能让旧 Hook 或仅单库保存成功的设置越过本机选择。
        return new FocusRestoreSettings.PreferenceReader(FocusRestoreSettings.hookPreferences(app))
                .permitsRuleSamples(mode, generation) && new FocusRestoreSettings.PreferenceReader(
                app.getSharedPreferences(FocusRestoreSettings.PREFS_NAME, Context.MODE_PRIVATE))
                .permitsRuleSamples(mode, generation);
    }

    static Bundle receive(Context app, Bundle request, boolean projection, BooleanSupplier trusted) {
        try {
            if (request == null || request.size() != 7 || app.isDeviceProtectedStorage()) return Bundle.EMPTY;
            int mode = request.getInt("mode");
            long generation = request.getLong("generation");
            if (!authorized(app, mode, generation)) return Bundle.EMPTY;
            String target = request.getString("target");
            String winner = request.getString("winner");
            String pkg = request.getString("package");
            long revision = request.getLong("revision");
            byte[] fields = request.getByteArray("fields");
            if (winner == null || winner.length() > 64 || pkg == null || pkg.length() > InputLimits.MAX_PACKAGE_NAME_CHARS
                    || target == null || target.length() > 64 || fields == null || fields.length > IslandRuleSample.MAX_BYTES
                    || (projection ? revision != 1 : !IslandRuleProvider.SESSION.equals(target))) return Bundle.EMPTY;
            IslandRuleSample sample = IslandRuleSample.decode(fields);
            IslandRuleRepository store = IslandRuleImportUi.repository(app);
            BooleanSupplier valid = () -> trusted.getAsBoolean() && authorized(app, mode, generation);
            boolean accepted = projection
                    ? IslandRuleProjectionProvider.consent(app).fillSample(store, target, winner, pkg, mode, sample, valid)
                    : store.fillSample(revision, winner, pkg, mode, sample, valid);
            if (!accepted) return Bundle.EMPTY;
            Bundle result = new Bundle();
            result.putBoolean("accepted", true);
            return result;
        } catch (IOException | RuntimeException failure) {
            String reason = failure instanceof IslandRuleRepository.Failure
                    ? ((IslandRuleRepository.Failure) failure).code.name() : failure.getClass().getSimpleName();
            Log.w(TAG, "sample save skipped: " + reason);
            return Bundle.EMPTY;
        }
    }
}
