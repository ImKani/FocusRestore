/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.io.IOException;

/** 完整 ZIP 专用的规则发布交接，在调用方工作线程上执行。 */
final class IslandRuleArchivePublication {
    enum Channel { STRICT_HEAD, SHARED_UID_PROJECTION }

    interface FailureReporter {
        void report(Channel channel, long revision, RuntimeException failure);
    }

    static IslandRuleRepository.ReplacementResult commit(IslandRuleRepository repository,
            IslandRuleRepository.PendingReplacement pending, IslandRuleImportValidator.Environment environment,
            IslandRuleRepository.CommitAuthorization authorization, Runnable notifyStrictHead,
            Runnable notifyProjection, FailureReporter reporter) throws IOException {
        IslandRuleRepository.ReplacementResult result = repository.commitReplaceAll(pending, environment, authorization);
        // 已切换即须让两个读取端重查，目录同步告警和页面失效都不改变这一点。
        if (result.changed) {
            notify(Channel.STRICT_HEAD, result.revision, notifyStrictHead, reporter);
            notify(Channel.SHARED_UID_PROJECTION, result.revision, notifyProjection, reporter);
        }
        return result;
    }

    private static void notify(Channel channel, long revision, Runnable callback, FailureReporter reporter) {
        try {
            callback.run();
        } catch (RuntimeException failure) {
            try {
                reporter.report(channel, revision, failure);
            } catch (RuntimeException ignored) {
                // 通知和诊断各自尽力执行。失败时由读取端定期对账，不能回报提交失败。
            }
        }
    }

    private IslandRuleArchivePublication() { }
}
