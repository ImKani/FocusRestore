/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.util.Objects;

/** 一次设置导入的状态。Activity 持有输入与资源，协调器只接收生命周期、代次和提交结果。 */
final class SettingsRestoreCoordinator {
    enum Phase {
        CONFIRMING, AWAITING_RULE_PUBLICATION, RULE_PUBLICATION_STARTED,
        READY_TO_SAVE_SETTINGS, SAVING_SETTINGS, FINISHED
    }

    enum Completion {
        CANCELLED, SETTINGS_CHANGED_BEFORE_SAVE, RULES_FAILED,
        SETTINGS_SUPERSEDED, SETTINGS_SAVED, SETTINGS_SAVE_INCOMPLETE
    }

    enum RuleWarning { NONE, DURABILITY_UNCERTAIN, COMMITTED_CLEANUP_FAILED }

    /** 身份由这一轮导入独占，Activity 重建后旧 token 不会匹配。 */
    static final class Token {
        private Token() { }
    }

    static final class RuleCommit {
        final boolean changed;
        final long revision;
        final long confirmableRevision;
        final RuleWarning warning;

        RuleCommit(boolean changed, long revision, long confirmableRevision, RuleWarning warning) {
            this.warning = Objects.requireNonNull(warning);
            long expectedConfirmable = changed && warning != RuleWarning.DURABILITY_UNCERTAIN ? revision : 0L;
            if (revision < 0L || (changed && revision == 0L) || (!changed && warning != RuleWarning.NONE)
                    || confirmableRevision != expectedConfirmable) {
                throw new IllegalArgumentException("inconsistent rule commit result");
            }
            this.changed = changed;
            this.revision = revision;
            this.confirmableRevision = confirmableRevision;
        }
    }

    static final class SettingsWrite {
        final long generation;
        final boolean credentialSaved;
        final boolean deviceProtectedSaved;
        final boolean skipped;

        SettingsWrite(long generation, boolean credentialSaved, boolean deviceProtectedSaved, boolean skipped) {
            if (generation <= 0L || (skipped && (credentialSaved || deviceProtectedSaved))) {
                throw new IllegalArgumentException("inconsistent settings save result");
            }
            this.generation = generation;
            this.credentialSaved = credentialSaved;
            this.deviceProtectedSaved = deviceProtectedSaved;
            this.skipped = skipped;
        }
    }

    static final class Outcome {
        final Phase phase;
        final Completion completion;
        final RuleCommit rules;
        final SettingsWrite settings;

        private Outcome(Phase phase, Completion completion, RuleCommit rules, SettingsWrite settings) {
            this.phase = phase;
            this.completion = completion;
            this.rules = rules;
            this.settings = settings;
        }
    }

    private static final class Operation {
        final Token token = new Token();
        final boolean includesRules;
        final long confirmedGeneration;
        final long confirmedPersistedGeneration;
        Outcome outcome = new Outcome(Phase.CONFIRMING, null, null, null);
        long saveGeneration;
        boolean authorizationTaken;

        Operation(boolean includesRules, long confirmedGeneration, long confirmedPersistedGeneration) {
            this.includesRules = includesRules;
            this.confirmedGeneration = confirmedGeneration;
            this.confirmedPersistedGeneration = confirmedPersistedGeneration;
        }

        boolean settingsUnchanged(long generation, long persistedGeneration) {
            return generation == confirmedGeneration && persistedGeneration == confirmedPersistedGeneration;
        }
    }

    private Operation current;
    private boolean resumed;
    private boolean destroyed;

    synchronized Token beginConfirmation(boolean includesRules, long generation, long persistedGeneration) {
        if (destroyed || (current != null && current.outcome.phase != Phase.FINISHED)) return null;
        current = new Operation(includesRules, generation, persistedGeneration);
        return current.token;
    }

    synchronized Outcome outcome(Token token) {
        return owns(token) ? current.outcome : null;
    }

    synchronized Outcome confirm(Token token, long generation, long persistedGeneration) {
        if (!inPhase(token, Phase.CONFIRMING)) return null;
        if (!current.settingsUnchanged(generation, persistedGeneration)) {
            return finish(Completion.SETTINGS_CHANGED_BEFORE_SAVE, null);
        }
        return transition(current.includesRules ? Phase.AWAITING_RULE_PUBLICATION : Phase.READY_TO_SAVE_SETTINGS,
                null, null, null);
    }

    synchronized Outcome cancel(Token token) {
        if (!inPhase(token, Phase.CONFIRMING) && !inPhase(token, Phase.AWAITING_RULE_PUBLICATION)) return null;
        return finish(Completion.CANCELLED, null);
    }

    /** 工作线程在仓库换名前调用。取消和越过提交门使用同一把锁。 */
    synchronized boolean tryStartRulePublication(Token token, long generation, long persistedGeneration) {
        if (!inPhase(token, Phase.AWAITING_RULE_PUBLICATION)) return false;
        if (!current.settingsUnchanged(generation, persistedGeneration)) {
            finish(Completion.SETTINGS_CHANGED_BEFORE_SAVE, null);
            return false;
        }
        transition(Phase.RULE_PUBLICATION_STARTED, null, null, null);
        return true;
    }

    synchronized Outcome rulesFinished(Token token, RuleCommit result, long generation, long persistedGeneration) {
        if (!owns(token)) return null;
        Objects.requireNonNull(result);
        // 空库恢复空包可以在不进入换名门的情况下返回无变更结果。
        if (!inPhase(token, Phase.RULE_PUBLICATION_STARTED)
                && !(inPhase(token, Phase.AWAITING_RULE_PUBLICATION) && !result.changed)) return null;
        if (!current.settingsUnchanged(generation, persistedGeneration)) {
            return transition(Phase.FINISHED, Completion.SETTINGS_CHANGED_BEFORE_SAVE, result, null);
        }
        return transition(Phase.READY_TO_SAVE_SETTINGS, null, result, null);
    }

    /** 仓库确认没有切换时才使用，已换名的异常应由 rulesFinished 保留真实结果。 */
    synchronized Outcome rulesFailed(Token token) {
        if (!inPhase(token, Phase.AWAITING_RULE_PUBLICATION) && !inPhase(token, Phase.RULE_PUBLICATION_STARTED)) {
            return null;
        }
        return finish(Completion.RULES_FAILED, null);
    }

    synchronized Outcome settingsSaveQueued(Token token, long saveGeneration) {
        if (!inPhase(token, Phase.READY_TO_SAVE_SETTINGS)) return null;
        if (saveGeneration <= Math.max(current.confirmedGeneration, current.confirmedPersistedGeneration)) {
            throw new IllegalArgumentException("settings save must use a newer generation");
        }
        current.saveGeneration = saveGeneration;
        return transition(Phase.SAVING_SETTINGS, null, current.outcome.rules, null);
    }

    synchronized Outcome settingsSaveFinished(Token token, SettingsWrite result,
            long generation, long persistedGeneration) {
        if (!inPhase(token, Phase.SAVING_SETTINGS)) return null;
        if (result.generation != current.saveGeneration) return null;
        // 即使较新的写入已取代本次，也保留两份存储各自的实际结果。
        if (result.skipped || generation != result.generation || persistedGeneration > result.generation) {
            return finish(Completion.SETTINGS_SUPERSEDED, result);
        }
        Completion completion = result.credentialSaved && result.deviceProtectedSaved
                ? Completion.SETTINGS_SAVED : Completion.SETTINGS_SAVE_INCOMPLETE;
        return finish(completion, result);
    }

    synchronized void setResumed(boolean resumed) {
        if (!destroyed) this.resumed = resumed;
    }

    /** 返回是否已有 worker 越过发布门，供 Activity 选择是否中断该任务。 */
    synchronized boolean destroy() {
        boolean publicationStarted = current != null && current.outcome.phase == Phase.RULE_PUBLICATION_STARTED;
        destroyed = true;
        current = null;
        resumed = false;
        return publicationStarted;
    }

    /** 只交接一次，实际授权仍由原入口按当前页面、仓库修订和投影复核。 */
    synchronized long takeAuthorizationRevision(Token token, long generation, long persistedGeneration,
            boolean conversionEnabled) {
        if (!inPhase(token, Phase.FINISHED) || !resumed || !conversionEnabled || current.authorizationTaken
                || current.outcome.completion != Completion.SETTINGS_SAVED
                || current.saveGeneration != generation || current.saveGeneration != persistedGeneration) return 0L;
        RuleCommit rules = current.outcome.rules;
        if (rules == null || !rules.changed || rules.confirmableRevision <= 0L) return 0L;
        current.authorizationTaken = true;
        return rules.confirmableRevision;
    }

    private boolean owns(Token token) {
        return current != null && current.token == token;
    }

    private boolean inPhase(Token token, Phase phase) {
        return owns(token) && current.outcome.phase == phase;
    }

    private Outcome finish(Completion completion, SettingsWrite settings) {
        return transition(Phase.FINISHED, completion, current.outcome.rules, settings);
    }

    private Outcome transition(Phase phase, Completion completion, RuleCommit rules, SettingsWrite settings) {
        current.outcome = new Outcome(phase, completion, rules, settings);
        return current.outcome;
    }
}
