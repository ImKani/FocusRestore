/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.github.imkani.focusrestore.SettingsRestoreCoordinator.Completion.*;
import static io.github.imkani.focusrestore.SettingsRestoreCoordinator.Phase.*;
import static org.junit.Assert.*;

public class SettingsRestoreCoordinatorTest {
    private static final long UI_GENERATION = 11L;
    private static final long PERSISTED_GENERATION = 9L;
    private static final long SAVE_GENERATION = 12L;
    private static final long RULE_REVISION = 7L;
    private static final SettingsRestoreCoordinator.RuleCommit COMMITTED =
            new SettingsRestoreCoordinator.RuleCommit(true, RULE_REVISION, RULE_REVISION,
                    SettingsRestoreCoordinator.RuleWarning.NONE);

    @Test public void archiveHandsOffAuthorizationOnceAfterBothStoresSave() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        coordinator.setResumed(true);
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        assertEquals(0L, takeAuthorization(coordinator, token));
        assertTrue(startPublication(coordinator, token));
        assertEquals(RULE_PUBLICATION_STARTED, coordinator.outcome(token).phase);
        assertNull(coordinator.outcome(token).rules);
        assertEquals(READY_TO_SAVE_SETTINGS,
                coordinator.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION).phase);
        assertEquals(SAVING_SETTINGS, coordinator.settingsSaveQueued(token, SAVE_GENERATION).phase);
        assertEquals(0L, takeAuthorization(coordinator, token));
        SettingsRestoreCoordinator.Outcome outcome = finishSave(coordinator, token, true, true);
        assertEquals(FINISHED, outcome.phase);
        assertEquals(SETTINGS_SAVED, outcome.completion);
        assertSame(COMMITTED, outcome.rules);
        assertTrue(PackageMigrationNotice.completeArchive(outcome));
        assertEquals(SAVE_GENERATION, outcome.settings.generation);
        assertEquals(0L, coordinator.takeAuthorizationRevision(token, SAVE_GENERATION, SAVE_GENERATION, false));
        assertEquals(RULE_REVISION, takeAuthorization(coordinator, token));
        assertEquals(0L, takeAuthorization(coordinator, token));
    }

    @Test public void legacyJsonSavesSettingsWithoutRuleWorkOrAuthorization() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        coordinator.setResumed(true);
        SettingsRestoreCoordinator.Token token = coordinator.beginConfirmation(false, UI_GENERATION, PERSISTED_GENERATION);
        assertEquals(READY_TO_SAVE_SETTINGS, coordinator.confirm(token, UI_GENERATION, PERSISTED_GENERATION).phase);
        assertFalse(startPublication(coordinator, token));
        assertNull(coordinator.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION));
        coordinator.settingsSaveQueued(token, SAVE_GENERATION);
        SettingsRestoreCoordinator.Outcome outcome = finishSave(coordinator, token, true, true);
        assertEquals(SETTINGS_SAVED, outcome.completion);
        assertNull(outcome.rules);
        assertFalse(PackageMigrationNotice.completeArchive(outcome));
        assertEquals(0L, takeAuthorization(coordinator, token));
    }

    @Test public void emptyArchiveNoOpCanFinishWithoutCrossingPublicationGate() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        coordinator.setResumed(true);
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        SettingsRestoreCoordinator.RuleCommit noChange = new SettingsRestoreCoordinator.RuleCommit(
                false, RULE_REVISION, 0L, SettingsRestoreCoordinator.RuleWarning.NONE);
        assertNull(coordinator.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION));
        assertEquals(READY_TO_SAVE_SETTINGS,
                coordinator.rulesFinished(token, noChange, UI_GENERATION, PERSISTED_GENERATION).phase);
        coordinator.settingsSaveQueued(token, SAVE_GENERATION);
        assertEquals(SETTINGS_SAVED, finishSave(coordinator, token, true, true).completion);
        assertEquals(0L, takeAuthorization(coordinator, token));
    }

    @Test public void pauseAllowsSettingsSaveAndResumeDeliversAuthorization() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        coordinator.setResumed(true);
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        coordinator.setResumed(false);
        assertTrue(startPublication(coordinator, token));
        coordinator.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION);
        coordinator.settingsSaveQueued(token, SAVE_GENERATION);
        assertEquals(SETTINGS_SAVED, finishSave(coordinator, token, true, true).completion);
        assertEquals(0L, takeAuthorization(coordinator, token));
        coordinator.setResumed(true);
        assertEquals(RULE_REVISION, takeAuthorization(coordinator, token));
        coordinator.setResumed(false);
        coordinator.setResumed(true);
        assertEquals(0L, takeAuthorization(coordinator, token));
    }

    @Test public void destroyBeforePublicationStopsOldWorkerAndRebuiltOwnerRejectsOldToken() {
        SettingsRestoreCoordinator old = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = confirmArchive(old);
        assertFalse(old.destroy());
        assertFalse(old.destroy());
        assertFalse(startPublication(old, token));
        assertNull(old.outcome(token));
        assertNull(old.beginConfirmation(true, UI_GENERATION, PERSISTED_GENERATION));

        SettingsRestoreCoordinator rebuilt = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token rebuiltToken = confirmArchive(rebuilt);
        assertFalse(startPublication(rebuilt, token));
        assertNull(rebuilt.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION));
        assertTrue(startPublication(rebuilt, rebuiltToken));
    }

    @Test public void destroyAfterGateDiscardsLateRuleCallbackWithoutRequestingSettings() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        assertTrue(startPublication(coordinator, token));
        assertTrue(coordinator.destroy());
        assertNull(coordinator.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION));
        assertNull(coordinator.settingsSaveQueued(token, SAVE_GENERATION));
    }

    @Test public void destroyDuringSettingsSaveDropsLateResultAndAuthorization() {
        SettingsRestoreCoordinator old = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token oldToken = stageSave(old, COMMITTED);
        old.destroy();
        assertNull(finishSave(old, oldToken, true, true));
        old.setResumed(true);
        assertEquals(0L, takeAuthorization(old, oldToken));

        SettingsRestoreCoordinator rebuilt = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token newToken = stageSave(rebuilt, COMMITTED);
        assertNull(finishSave(rebuilt, oldToken, true, true));
        assertEquals(SAVING_SETTINGS, rebuilt.outcome(newToken).phase);
    }

    @Test public void cancelBeforePublicationIsVisibleToWorker() throws Exception {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch atGate = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try {
            Future<Boolean> accepted = worker.submit(() -> {
                atGate.countDown();
                assertTrue(releaseWorker.await(5L, TimeUnit.SECONDS));
                return startPublication(coordinator, token);
            });
            assertTrue(atGate.await(5L, TimeUnit.SECONDS));
            assertEquals(CANCELLED, coordinator.cancel(token).completion);
            releaseWorker.countDown();
            assertFalse(accepted.get(5L, TimeUnit.SECONDS));
            assertNull(coordinator.rulesFailed(token));
            assertNull(coordinator.settingsSaveQueued(token, SAVE_GENERATION));
        } finally {
            releaseWorker.countDown();
            worker.shutdownNow();
        }
    }

    @Test public void workerTakingPublicationGateWinsAgainstLaterCancellation() throws Exception {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            assertTrue(worker.submit(() -> startPublication(coordinator, token)).get(5L, TimeUnit.SECONDS));
            assertNull(coordinator.cancel(token));
            assertEquals(RULE_PUBLICATION_STARTED, coordinator.outcome(token).phase);
            assertSame(COMMITTED, coordinator.rulesFinished(token, COMMITTED, UI_GENERATION, PERSISTED_GENERATION).rules);
            assertNull(coordinator.rulesFailed(token));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void dismissingConfirmationAndStartingAgainRejectsOldToken() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token first = coordinator.beginConfirmation(true, UI_GENERATION, PERSISTED_GENERATION);
        assertNull(coordinator.beginConfirmation(true, UI_GENERATION, PERSISTED_GENERATION));
        assertEquals(CANCELLED, coordinator.cancel(first).completion);
        SettingsRestoreCoordinator.Token second = confirmArchive(coordinator);
        assertNull(coordinator.confirm(first, UI_GENERATION, PERSISTED_GENERATION));
        assertFalse(startPublication(coordinator, first));
        assertTrue(startPublication(coordinator, second));
    }

    @Test public void eachGenerationCanInvalidateConfirmationOrPublicationGate() {
        long[][] changes = {{UI_GENERATION + 1L, PERSISTED_GENERATION}, {UI_GENERATION, PERSISTED_GENERATION + 1L}};
        for (long[] changed : changes) {
            SettingsRestoreCoordinator atConfirmation = new SettingsRestoreCoordinator();
            SettingsRestoreCoordinator.Token unconfirmed = atConfirmation.beginConfirmation(true, UI_GENERATION, PERSISTED_GENERATION);
            assertEquals(SETTINGS_CHANGED_BEFORE_SAVE,
                    atConfirmation.confirm(unconfirmed, changed[0], changed[1]).completion);

            SettingsRestoreCoordinator atPublication = new SettingsRestoreCoordinator();
            SettingsRestoreCoordinator.Token confirmed = confirmArchive(atPublication);
            assertFalse(atPublication.tryStartRulePublication(confirmed, changed[0], changed[1]));
            assertEquals(SETTINGS_CHANGED_BEFORE_SAVE, atPublication.outcome(confirmed).completion);
            assertNull(atPublication.outcome(confirmed).rules);
        }
    }

    @Test public void generationChangeAfterPublicationReportsRulesChangedAndSettingsUnapplied() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        assertTrue(startPublication(coordinator, token));
        SettingsRestoreCoordinator.Outcome outcome = coordinator.rulesFinished(token, COMMITTED,
                UI_GENERATION, PERSISTED_GENERATION + 1L);
        assertEquals(SETTINGS_CHANGED_BEFORE_SAVE, outcome.completion);
        assertTrue(outcome.rules.changed);
        assertEquals(RULE_REVISION, outcome.rules.revision);
        assertNull(outcome.settings);
        assertNull(coordinator.settingsSaveQueued(token, SAVE_GENERATION));
    }

    @Test public void ruleFailureAtPublicationGateDoesNotCountAsRuleChange() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        assertTrue(startPublication(coordinator, token));
        SettingsRestoreCoordinator.Outcome outcome = coordinator.rulesFailed(token);
        assertEquals(RULES_FAILED, outcome.completion);
        assertNull(outcome.rules);
        assertNull(outcome.settings);
    }

    @Test public void warningRetainsActualPublicationAndControlsAuthorization() {
        SettingsRestoreCoordinator.RuleWarning[] warnings = {
                SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN,
                SettingsRestoreCoordinator.RuleWarning.COMMITTED_CLEANUP_FAILED
        };
        for (SettingsRestoreCoordinator.RuleWarning warning : warnings) {
            long expected = warning == SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN ? 0L : RULE_REVISION;
            SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
            coordinator.setResumed(true);
            SettingsRestoreCoordinator.Token token = stageSave(coordinator,
                    new SettingsRestoreCoordinator.RuleCommit(true, RULE_REVISION, expected, warning));
            SettingsRestoreCoordinator.Outcome outcome = finishSave(coordinator, token, true, true);
            assertEquals(SETTINGS_SAVED, outcome.completion);
            assertEquals(expected != 0L, PackageMigrationNotice.completeArchive(outcome));
            assertTrue(outcome.rules.changed);
            assertEquals(RULE_REVISION, outcome.rules.revision);
            assertEquals(warning, outcome.rules.warning);
            assertEquals(expected, takeAuthorization(coordinator, token));
        }
    }

    @Test public void eitherStoreFailingKeepsActualResultsAndBlocksAuthorization() {
        for (boolean ceSaved : new boolean[]{true, false}) {
            SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
            coordinator.setResumed(true);
            SettingsRestoreCoordinator.Token token = stageSave(coordinator, COMMITTED);
            SettingsRestoreCoordinator.Outcome outcome = finishSave(coordinator, token, ceSaved, !ceSaved);
            assertEquals(SETTINGS_SAVE_INCOMPLETE, outcome.completion);
            assertFalse(PackageMigrationNotice.completeArchive(outcome));
            assertTrue(outcome.rules.changed);
            assertEquals(ceSaved, outcome.settings.credentialSaved);
            assertEquals(!ceSaved, outcome.settings.deviceProtectedSaved);
            assertEquals(0L, takeAuthorization(coordinator, token));
        }
    }

    @Test public void oldSaveCallbackIsIgnoredAndCurrentSaveCanBeSuperseded() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        coordinator.setResumed(true);
        SettingsRestoreCoordinator.Token token = stageSave(coordinator, COMMITTED);
        assertNull(coordinator.settingsSaveFinished(token,
                new SettingsRestoreCoordinator.SettingsWrite(PERSISTED_GENERATION, true, true, false),
                SAVE_GENERATION, PERSISTED_GENERATION));
        assertEquals(SAVING_SETTINGS, coordinator.outcome(token).phase);
        SettingsRestoreCoordinator.Outcome outcome = coordinator.settingsSaveFinished(token,
                new SettingsRestoreCoordinator.SettingsWrite(SAVE_GENERATION, true, false, false),
                SAVE_GENERATION + 1L, SAVE_GENERATION);
        assertEquals(SETTINGS_SUPERSEDED, outcome.completion);
        assertFalse(PackageMigrationNotice.completeArchive(outcome));
        assertTrue(outcome.settings.credentialSaved);
        assertFalse(outcome.settings.deviceProtectedSaved);
        assertEquals(0L, takeAuthorization(coordinator, token));
    }

    @Test public void newerSettingsWhilePausedPreventDeferredAuthorization() {
        SettingsRestoreCoordinator coordinator = new SettingsRestoreCoordinator();
        SettingsRestoreCoordinator.Token token = stageSave(coordinator, COMMITTED);
        finishSave(coordinator, token, true, true);
        coordinator.setResumed(true);
        assertEquals(0L, coordinator.takeAuthorizationRevision(token, SAVE_GENERATION + 1L, SAVE_GENERATION, true));
        assertEquals(0L, coordinator.takeAuthorizationRevision(token, SAVE_GENERATION, SAVE_GENERATION + 1L, true));
    }

    private static SettingsRestoreCoordinator.Token confirmArchive(SettingsRestoreCoordinator coordinator) {
        SettingsRestoreCoordinator.Token token = coordinator.beginConfirmation(true, UI_GENERATION, PERSISTED_GENERATION);
        assertNotNull(token);
        assertEquals(AWAITING_RULE_PUBLICATION, coordinator.confirm(token, UI_GENERATION, PERSISTED_GENERATION).phase);
        return token;
    }

    private static boolean startPublication(SettingsRestoreCoordinator coordinator, SettingsRestoreCoordinator.Token token) {
        return coordinator.tryStartRulePublication(token, UI_GENERATION, PERSISTED_GENERATION);
    }

    private static SettingsRestoreCoordinator.Token stageSave(SettingsRestoreCoordinator coordinator,
            SettingsRestoreCoordinator.RuleCommit rules) {
        SettingsRestoreCoordinator.Token token = confirmArchive(coordinator);
        assertTrue(startPublication(coordinator, token));
        assertEquals(READY_TO_SAVE_SETTINGS,
                coordinator.rulesFinished(token, rules, UI_GENERATION, PERSISTED_GENERATION).phase);
        assertEquals(SAVING_SETTINGS, coordinator.settingsSaveQueued(token, SAVE_GENERATION).phase);
        return token;
    }

    private static SettingsRestoreCoordinator.Outcome finishSave(SettingsRestoreCoordinator coordinator,
            SettingsRestoreCoordinator.Token token, boolean ceSaved, boolean deSaved) {
        return coordinator.settingsSaveFinished(token,
                new SettingsRestoreCoordinator.SettingsWrite(SAVE_GENERATION, ceSaved, deSaved, false),
                SAVE_GENERATION, SAVE_GENERATION);
    }

    private static long takeAuthorization(SettingsRestoreCoordinator coordinator, SettingsRestoreCoordinator.Token token) {
        return coordinator.takeAuthorizationRevision(token, SAVE_GENERATION, SAVE_GENERATION, true);
    }
}
