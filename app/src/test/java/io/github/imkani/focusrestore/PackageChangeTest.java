/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;
import static org.junit.Assert.*;

public class PackageChangeTest {
    @Test public void onlyMissingXiaomiListGrantUsesRuntimePrompt() {
        assertTrue(AppListPermission.requiresGrant("com.lbe.security.miui", false));
        assertFalse(AppListPermission.requiresGrant("com.lbe.security.miui", true));
        assertFalse(AppListPermission.requiresGrant(null, false));
        assertFalse(AppListPermission.requiresGrant("android", false));
        assertFalse(AppListPermission.requiresGrant("other", false));
    }

    @Test public void sourceGuardPermissionChoiceStaysLocalAndWorkerChecksItsOwner() throws Exception {
        Path root = Paths.get("app/src/main/java/io/github/imkani/focusrestore");
        String permission = new String(Files.readAllBytes(root.resolve("AppListPermission.java")), StandardCharsets.UTF_8);
        String picker = new String(Files.readAllBytes(root.resolve("SettingsPackagePicker.java")), StandardCharsets.UTF_8);
        assertTrue(permission.contains("getSharedPreferences(\"local_permissions\""));
        assertTrue(permission.contains("if (local.getBoolean(DECIDED, false)) return;"));
        assertTrue(permission.contains("dialog.setOnCancelListener"));
        assertTrue(permission.contains("requestPermissions(new String[]{NAME}, REQUEST)"));
        assertTrue(picker.contains("if (owner == refreshWorker) finishRefresh(result, null);"));
        assertTrue(picker.contains("if (refreshWorker != null) refreshWorker.interrupt();"));
    }

    @Test public void onlyConfirmedRemovalAllowsNewHooks() {
        assertTrue(OldPackage.INSTALLED.blocksActivation());
        assertTrue(OldPackage.UNKNOWN.blocksActivation());
        assertFalse(OldPackage.ABSENT.blocksActivation());
    }

    @Test public void filteredHostCannotTreatHiddenOrUnverifiablePackageAsRemoved() {
        for (OldPackage result : OldPackage.values()) {
            assertEquals(result, OldPackage.confirm(OldPackage.ABSENT, false, () -> result));
            assertEquals(result, OldPackage.confirm(result, true, () -> {
                throw new AssertionError("unexpected provider call");
            }));
        }
        assertEquals(OldPackage.INSTALLED, OldPackage.confirm(OldPackage.INSTALLED, false, () -> OldPackage.ABSENT));
        assertEquals(OldPackage.UNKNOWN, OldPackage.confirm(OldPackage.UNKNOWN, false, () -> OldPackage.ABSENT));
    }

    @Test public void allProviderChannelsUseNewIdentity() {
        String prefix = BuildConfig.APPLICATION_ID;
        assertEquals(prefix + ".settings", SettingsProvider.AUTHORITY);
        assertEquals(prefix + ".islandrules", IslandRuleProvider.AUTHORITY);
        assertEquals(prefix + ".islandruleprojection", IslandRuleProjectionProvider.AUTHORITY);
        assertEquals(prefix + ".islandcapture", IslandCaptureProvider.AUTHORITY);
        assertEquals(prefix + ".capture.v1", IslandCaptureIpc.DESCRIPTOR);
        assertEquals(prefix + "_preferences", FocusRestoreSettings.PREFS_NAME);
    }

    @Test public void newApplicationAndImportTargetAreDistinctFromOldPackage() {
        assertEquals("com.hyperos3.focusrestore", OldPackage.NAME);
        assertEquals("io.github.imkani.focusrestore", BuildConfig.APPLICATION_ID);
        assertSame(SettingsSearchIndex.IMPORT_BACKUP, SettingsSearchIndex.search("旧版 迁移", false).get(0));
        assertEquals("import", SettingsSearchIndex.IMPORT_BACKUP.id);
        assertEquals(2, SettingsSearchIndex.IMPORT_BACKUP.page);
    }

    @Test public void sourceGuardStartupFeaturesAndSettingsWaitForSameDecision() throws Exception {
        Path root = Paths.get("app/src/main/java/io/github/imkani/focusrestore");
        String source = new String(Files.readAllBytes(root.resolve("HyperOS3FocusRestoreHook.java")),
                StandardCharsets.UTF_8);
        int entry = source.indexOf("public void onPackageLoaded(");
        int startup = source.indexOf("private void installStartupHooks()");
        assertTrue(entry >= 0 && startup > entry);
        String early = source.substring(entry, startup);
        assertTrue(early.contains("hookApplicationAttach();"));
        assertFalse(early.contains("installStartupHooks();"));
        assertFalse(early.contains("hookDynamicIslandSystemProperty();"));
        int check = source.indexOf("OldPackage.forSystemUi(context)");
        int deny = source.indexOf("if (state.blocksActivation())", check);
        int install = source.indexOf("installStartupHooks();");
        int marker = source.indexOf("param.setObjectExtra(\"startupAllowed\", true)");
        int gate = source.indexOf("param.getObjectExtra(\"startupAllowed\")");
        int settings = source.indexOf("settingsCoordinator.reloadSettings(true)", gate);
        assertTrue(check > 0 && check < deny && deny < install && install < marker
                && marker < gate && gate < settings);
        assertTrue(source.substring(deny, install).contains("return;"));
        assertFalse(Files.exists(root.resolve("LegacySettingsMigration.java")));
    }
}
