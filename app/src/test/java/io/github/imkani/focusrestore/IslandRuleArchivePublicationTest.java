/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IslandRuleArchivePublicationTest {
    private static final IslandRuleImportValidator.Environment ENVIRONMENT =
            new IslandRuleImportValidator.Environment("17.03.260226.r", 42L);
    private static final String STRICT_HEAD = "strict-head";
    private static final String PROJECTION = "projection";
    private static final IslandRuleArchivePublication.FailureReporter UNEXPECTED_FAILURE =
            (channel, revision, failure) -> { throw new AssertionError(channel + " revision=" + revision, failure); };

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void oneSwitchNotifiesOncePerChannelOnWorkerEvenAfterPageIsLost() throws Exception {
        int[] switches = {0};
        boolean[] pageAttached = {true};
        IslandRuleRepository repository = new IslandRuleRepository(root(), ignored -> { }, (staged, destination) -> {
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            switches[0]++;
            // 页面失效发生于换名前的授权检查之后，已提交结果仍要通知读取方。
            pageAttached[0] = false;
        });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            executor.submit(() -> {
                Thread worker = Thread.currentThread();
                List<String> observed = new ArrayList<>();
                try (IslandRuleRepository.PendingReplacement pending = prepare(repository, packWithRule())) {
                    IslandRuleRepository.ReplacementResult result = IslandRuleArchivePublication.commit(repository,
                            pending, ENVIRONMENT, () -> assertTrue(pageAttached[0]),
                            () -> observePublished(repository, worker, pageAttached[0], observed, STRICT_HEAD),
                            () -> observePublished(repository, worker, pageAttached[0], observed, PROJECTION),
                            UNEXPECTED_FAILURE);
                    assertResult(result, 1L, true, null, 1L);
                }
                assertEquals(1, switches[0]);
                assertEquals(Arrays.asList(STRICT_HEAD + "=1", PROJECTION + "=1"), observed);
                return null;
            }).get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test public void emptyPackClearsExistingRulesAndOnlyThatSwitchNotifies() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(root(), ignored -> { });
        byte[] empty = IslandRulePack.encode(Collections.emptyList(), true);
        List<String> notifications = new ArrayList<>();
        assertResult(commit(repository, empty, notifications), 0L, false, null, 0L);
        assertTrue(notifications.isEmpty());
        seed(repository);
        assertResult(commit(repository, empty, notifications), 2L, true, null, 2L);
        assertNotifiedBoth(notifications);
        try (IslandRuleRepository.ReadView view = repository.openRead()) {
            assertEquals(2L, view.revision);
            assertTrue(view.entries.isEmpty());
        }
        notifications.clear();
        assertResult(commit(repository, empty, notifications), 2L, false, null, 0L);
        assertTrue(notifications.isEmpty());
    }

    @Test public void rejectedCommitAtAuthorizationGateLeavesOldRevisionAndEmitsNothing() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(root(), ignored -> { });
        seed(repository);
        List<String> notifications = new ArrayList<>();
        IOException denied = new IOException("approval withdrawn");
        try (IslandRuleRepository.PendingReplacement pending = prepare(repository, packWithRule())) {
            assertSame(denied, assertThrows(IOException.class, () -> IslandRuleArchivePublication.commit(
                    repository, pending, ENVIRONMENT, () -> { throw denied; },
                    () -> notifications.add(STRICT_HEAD), () -> notifications.add(PROJECTION), UNEXPECTED_FAILURE)));
        }
        assertEquals(1L, repository.revision());
        assertTrue(notifications.isEmpty());
    }

    @Test public void postSwitchSyncWarningStillNotifiesBothChannels() throws Exception {
        Path root = root();
        boolean[] fail = {false};
        IslandRuleRepository repository = new IslandRuleRepository(root, directory -> {
            if (fail[0] && !Files.exists(root.resolve("manifest.next"))) throw new IOException("post-switch sync");
        });
        seed(repository);
        List<String> notifications = new ArrayList<>();
        fail[0] = true;
        assertResult(commit(repository, packWithRule(), notifications), 2L, true,
                IslandRuleRepository.Code.DURABILITY_UNCERTAIN, 0L);
        assertNotifiedBoth(notifications);
        fail[0] = false;
        assertEquals(2L, repository.revision());
    }

    @Test public void cleanupWarningStillNotifiesBothChannels() throws Exception {
        Path root = root();
        boolean[] fail = {false};
        IslandRuleRepository repository = new IslandRuleRepository(root, directory -> {
            if (fail[0] && !Files.exists(root.resolve("manifest.next"))) {
                Path blocker = Files.createDirectory(root.resolve("rule-block.blob"));
                Files.write(blocker.resolve("keep"), new byte[] {1});
                fail[0] = false;
            }
        });
        seed(repository);
        List<String> notifications = new ArrayList<>();
        fail[0] = true;
        assertResult(commit(repository, packWithRule(), notifications), 2L, true,
                IslandRuleRepository.Code.COMMITTED_CLEANUP_FAILED, 2L);
        assertNotifiedBoth(notifications);
        assertEquals(2L, repository.revision());
    }

    @Test public void notificationAndReporterFailuresAreIndependentOfEachOtherAndOfCommit() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(root(), ignored -> { });
        RuntimeException strictFailure = new SecurityException("head");
        RuntimeException projectionFailure = new IllegalStateException("projection");
        List<IslandRuleArchivePublication.Channel> reportedChannels = new ArrayList<>();
        List<RuntimeException> reportedFailures = new ArrayList<>();
        try (IslandRuleRepository.PendingReplacement pending = prepare(repository, packWithRule())) {
            IslandRuleRepository.ReplacementResult result = IslandRuleArchivePublication.commit(repository,
                    pending, ENVIRONMENT, null, () -> { throw strictFailure; }, () -> { throw projectionFailure; },
                    (channel, revision, failure) -> {
                        assertEquals(1L, revision);
                        reportedChannels.add(channel);
                        reportedFailures.add(failure);
                        throw new IllegalStateException("reporter");
                    });
            assertResult(result, 1L, true, null, 1L);
        }
        assertEquals(Arrays.asList(IslandRuleArchivePublication.Channel.STRICT_HEAD,
                IslandRuleArchivePublication.Channel.SHARED_UID_PROJECTION), reportedChannels);
        assertEquals(Arrays.asList(strictFailure, projectionFailure), reportedFailures);
        assertEquals(1L, repository.revision());
    }

    private static void observePublished(IslandRuleRepository repository, Thread worker, boolean pageAttached,
            List<String> observed, String channel) {
        assertSame(worker, Thread.currentThread());
        assertFalse(pageAttached);
        assertFalse(Thread.holdsLock(repository));
        try (IslandRuleRepository.ReadView view = repository.openRead()) {
            assertEquals(1, view.entries.size());
            observed.add(channel + "=" + view.revision);
        } catch (IOException failure) {
            throw new AssertionError(channel, failure);
        }
    }

    private Path root() throws IOException {
        return temporary.newFolder().toPath().resolve("rules");
    }

    private static byte[] packWithRule() throws IOException {
        IslandCaptureEditor.Candidate rule = IslandCaptureEditor.candidate("com.test.archive",
                Collections.singletonList(IslandRulePaths.find("/baseInfo/title")), 0L);
        assertNotNull(rule);
        return IslandRulePack.encode(Collections.singletonList(IslandRulePackTest.entry(0, true, 0, rule.bytes())));
    }

    private static IslandRuleRepository.PendingReplacement prepare(IslandRuleRepository repository, byte[] pack)
            throws IOException {
        return repository.prepareReplaceAll(new ByteArrayInputStream(pack), ENVIRONMENT);
    }

    private static void seed(IslandRuleRepository repository) throws IOException {
        try (IslandRuleRepository.PendingReplacement pending = prepare(repository, packWithRule())) {
            assertResult(repository.commitReplaceAll(pending, ENVIRONMENT), 1L, true, null, 1L);
        }
    }

    private static IslandRuleRepository.ReplacementResult commit(IslandRuleRepository repository, byte[] pack,
            List<String> notifications) throws IOException {
        try (IslandRuleRepository.PendingReplacement pending = prepare(repository, pack)) {
            return IslandRuleArchivePublication.commit(repository, pending, ENVIRONMENT, null,
                    () -> notifications.add(STRICT_HEAD), () -> notifications.add(PROJECTION), UNEXPECTED_FAILURE);
        }
    }

    private static void assertNotifiedBoth(List<String> notifications) {
        assertEquals(Arrays.asList(STRICT_HEAD, PROJECTION), notifications);
    }

    private static void assertResult(IslandRuleRepository.ReplacementResult result, long revision, boolean changed,
            IslandRuleRepository.Code warning, long confirmable) {
        assertEquals(revision, result.revision);
        assertEquals(changed, result.changed);
        assertEquals(warning, result.warning);
        assertEquals(confirmable, result.confirmableRevision());
    }
}
