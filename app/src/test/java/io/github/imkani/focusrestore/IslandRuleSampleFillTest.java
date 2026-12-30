/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.imkani.focusrestore.IslandRuleRepository.Entry;
import io.github.imkani.focusrestore.IslandRuleRepository.Pending;
import io.github.imkani.focusrestore.IslandRuleRepository.ReadView;

import static io.github.imkani.focusrestore.FocusRestoreSettings.*;
import static org.junit.Assert.*;

public class IslandRuleSampleFillTest {
    private static final String PKG = "com.test.tickets";
    private static final String TITLE = "/baseInfo/title";
    private static final String CONTENT = "/param_island/content";
    private static final IslandNotificationType TYPE = IslandNotificationType.create(
            "1", "train", "travel", Arrays.asList(TITLE, CONTENT));
    private static final IslandRuleImportValidator.Environment ENV =
            new IslandRuleImportValidator.Environment("test", 1L);

    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private Path root;
    private IslandRuleRepository store;
    private IslandRuleSample first;
    private IslandRuleSample second;

    private static String payload(String title, String body) {
        return "{\"protocol\":1,\"business\":\"train\",\"scene\":\"travel\",\"other\":\"忽略\","
                + "\"baseInfo\":{\"title\":\"" + title + "\"},\"param_island\":{\"content\":\"" + body + "\"}}";
    }

    @Before public void setup() throws Exception {
        root = folder.newFolder().toPath();
        store = new IslandRuleRepository(root, ignored -> {});
        first = IslandCapturePreview.matchedSample(payload("出发", "一号门"));
        second = IslandCapturePreview.matchedSample(payload("到达", "二号门"));
    }

    private Entry add(int priority, boolean enabled, IslandRuleSample sample) throws IOException {
        byte[] bytes = IslandCaptureEditor.candidate(PKG,
                Collections.singletonList(IslandRulePaths.find(TITLE)), 0, TYPE).bytes();
        try (Pending candidate = store.prepare(new ByteArrayInputStream(bytes), null, enabled, priority, ENV, sample)) {
            store.commit(candidate, false, ENV);
            return candidate.entry;
        }
    }

    private IslandRuleSample latest(String id) throws IOException {
        try (ReadView view = store.openRead()) { return view.readSampleById(id); }
    }

    private static String field(IslandRuleSample sample, String path) {
        for (IslandRuleSample.Field item : sample.fields) if (item.path.equals(path)) return item.value;
        throw new AssertionError(path);
    }

    private void importPack(byte[] bytes) throws Exception {
        try (IslandRuleRepository.PendingReplacement candidate =
                     store.prepareReplaceAll(new ByteArrayInputStream(bytes), ENV)) {
            store.commitReplaceAll(candidate, ENV, () -> {});
        }
    }

    @Test public void redactedImportFillsAllEditableFieldsOnceAndReExportStaysRedacted() throws Exception {
        add(7, true, first);
        importPack(store.exportPack());
        Entry restored;
        try (ReadView before = store.openRead()) {
            restored = before.entries.get(0);
            assertFalse(before.readSample(restored).hasValues());
            assertTrue(store.fillSample(before.revision, restored.id, PKG, SAMPLE_REDACTED, second, () -> true));
            assertFalse(before.readSample(restored).hasValues());
            assertEquals(before.revision, store.revision());
            assertTrue(store.fillSample(before.revision, restored.id, PKG, SAMPLE_REDACTED, first, () -> true));
        }
        store = new IslandRuleRepository(root, ignored -> {});
        IslandRuleSample retained = latest(restored.id);
        assertEquals(2, retained.fields.size());
        assertEquals("到达", field(retained, TITLE));
        assertEquals("二号门", field(retained, CONTENT));
        assertFalse(IslandRulePack.decode(new ByteArrayInputStream(store.exportPack())).entries.get(0).sample.hasValues());
        IslandRuleSample full = IslandRulePack.decode(new ByteArrayInputStream(
                store.exportPackSnapshot(true).bytes)).entries.get(0).sample;
        assertArrayEquals(second.encode(true), full.encode(true));
    }

    @Test public void independentPackImportCanUsePreviouslyUnselectedFieldsAfterMatching() throws Exception {
        add(7, true, first);
        byte[] pack = store.exportPack();
        IslandRuleRepository destination = new IslandRuleRepository(folder.newFolder().toPath(), ignored -> {});
        try (IslandRuleRepository.PendingBatch pending = destination.prepareBatch(
                new ByteArrayInputStream(pack), ENV)) {
            destination.commitBatch(pending, Collections.emptySet(), ENV);
        }
        try (ReadView imported = destination.openRead()) {
            Entry item = imported.entries.get(0);
            assertFalse(imported.readSample(item).hasValues());
            assertTrue(destination.fillSample(imported.revision, item.id, PKG, SAMPLE_REDACTED, second, () -> true));
            try (ReadView edited = destination.openRead()) {
                IslandRuleSample sample = edited.readSampleById(item.id);
                byte[] original = edited.readById(item.id);
                IslandRuleProjection.Row row = IslandRuleProjection.captureRow(original,
                        new IslandRuleCodec().decode(original).rule);
                assertEquals(Collections.singletonList(TITLE), row.paths);
                assertEquals("二号门", field(sample, CONTENT));
                byte[] rebuilt = new IslandSavedRuleFields(original, row).update(
                        Collections.singletonList(IslandRulePaths.find(CONTENT)));
                assertEquals(CONTENT, new IslandRuleCodec().decode(rebuilt).rule.extract.get(0).path);
            }
        }
    }

    @Test public void alwaysUpdatesOnlyTheWinnerAndKeepsRuntimeAndProjectionByteIdentical() throws Exception {
        Entry lower = add(2, true, first);
        Entry winner = add(7, true, first);
        byte[] before;
        byte[] projection;
        try (ReadView view = store.openRead()) {
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            IslandRuleBatch.write(stream, view);
            before = stream.toByteArray();
            projection = IslandRuleProjection.snapshot(view).payload();
            IslandRuleBatch batch = IslandRuleBatch.read(new ByteArrayInputStream(before), view.revision, ENV);
            IslandRuleSetLoader.Snapshot snapshot = new IslandRuleSetLoader().load(view.revision, batch.sources);
            String raw = payload("到达", "二号门");
            IslandRuleExecutor.Result result = new IslandRuleExecutor(() -> 0).execute(snapshot.orderedActiveEntries,
                    new IslandRuleContext(PKG, "1", "train", "travel"), raw);
            assertEquals(winner.id, result.winningEntry.id);
            assertEquals("到达", result.text);
            assertTrue(store.fillSample(view.revision, result.winningEntry.id, PKG, SAMPLE_ALWAYS,
                    IslandCapturePreview.matchedSample(raw), () -> true));
        }
        try (ReadView view = store.openRead()) {
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            IslandRuleBatch.write(stream, view);
            assertArrayEquals(before, stream.toByteArray());
            assertArrayEquals(projection, IslandRuleProjection.snapshot(view).payload());
            assertArrayEquals(first.encode(true), view.readSampleById(lower.id).encode(true));
            assertArrayEquals(second.encode(true), view.readSampleById(winner.id).encode(true));
            assertEquals(winner.revision, view.entries.get(1).revision);
            assertEquals(winner.priority, view.entries.get(1).priority);
            assertEquals(winner.blob, view.entries.get(1).blob);
            assertTrue(store.fillSample(view.revision, winner.id, PKG, SAMPLE_ALWAYS, first, () -> true));
            assertEquals("出发", field(latest(winner.id), TITLE));
        }
    }

    @Test public void disabledWrongPackageWrongFieldsAndInactiveSettingsNeverWrite() throws Exception {
        Entry active = add(2, true, first);
        Entry disabled = add(1, false, first);
        long rev = store.revision();
        assertFalse(store.fillSample(rev, active.id, PKG, SAMPLE_OFF, second, () -> true));
        assertFalse(store.fillSample(rev, active.id, PKG, 3, second, () -> true));
        assertFalse(store.fillSample(rev, disabled.id, PKG, SAMPLE_ALWAYS, second, () -> true));
        assertFalse(store.fillSample(rev, active.id, "com.test.other", SAMPLE_ALWAYS, second, () -> true));
        assertFalse(store.fillSample(rev, active.id, PKG, SAMPLE_ALWAYS, second, () -> false));
        IslandRuleSample wrong = IslandCapturePreview.matchedSample("{\"title\":\"旧字段\"}");
        assertNotNull(wrong);
        assertFalse(store.fillSample(rev, active.id, PKG, SAMPLE_ALWAYS, wrong, () -> true));
        assertFalse(store.fillSample(rev, active.id, PKG, SAMPLE_ALWAYS,
                IslandRuleSample.decode(second.encode(false)), () -> true));
        assertArrayEquals(first.encode(true), latest(active.id).encode(true));
        assertArrayEquals(first.encode(true), latest(disabled.id).encode(true));
        store.delete(rev, disabled.id);
        assertThrows(IslandRuleRepository.Failure.class,
                () -> store.fillSample(rev, active.id, PKG, SAMPLE_ALWAYS, second, () -> true));
    }

    @Test public void redactedModeDoesNotCreateMissingSampleOrOverwritePartialValues() throws Exception {
        Entry missing = add(0, true, null);
        IslandRuleSample one = IslandCapturePreview.matchedSample(payload("保留", " "));
        Entry partial = add(1, true, one);
        assertTrue(store.fillSample(2, missing.id, PKG, SAMPLE_REDACTED, first, () -> true));
        assertTrue(store.fillSample(2, partial.id, PKG, SAMPLE_REDACTED, first, () -> true));
        assertNull(latest(missing.id));
        assertEquals("保留", field(latest(partial.id), TITLE));
        assertTrue(store.fillSample(2, missing.id, PKG, SAMPLE_ALWAYS, first, () -> true));
        assertEquals("一号门", field(latest(missing.id), CONTENT));
    }

    @Test public void sharedUidUsesApprovedPriorityOrderAndRejectsStaleIdenticalProjection() throws Exception {
        Entry low = add(1, true, first);
        Entry high = add(3, true, first);
        Path file = root.resolve("permission");
        IslandRuleProjectionConsent consent = new IslandRuleProjectionConsent(file, ignored -> {});
        IslandRuleProjectionConsent.Preview preview = consent.preview(store);
        String token = preview.snapshot.sampleToken();
        assertFalse(consent.fillSample(store, token, "projection-0", PKG, SAMPLE_ALWAYS, second, () -> true));
        consent.approve(store, preview);
        byte[] approved = consent.read(store);
        assertFalse(consent.fillSample(store, token, "projection-2", PKG, SAMPLE_ALWAYS, second, () -> true));
        assertFalse(consent.fillSample(store, token, high.id, PKG, SAMPLE_ALWAYS, second, () -> true));
        assertTrue(consent.fillSample(store, token, "projection-0", PKG, SAMPLE_ALWAYS, second, () -> true));
        assertEquals("出发", field(latest(low.id), TITLE));
        assertEquals("到达", field(latest(high.id), TITLE));
        assertArrayEquals(approved, consent.read(store));
        importPack(store.exportPack());
        assertNull(consent.read(store));
        consent.approve(store, consent.preview(store));
        assertArrayEquals(approved, consent.read(store));
        String fresh = consent.preview(store).snapshot.sampleToken();
        assertNotEquals(token, fresh);
        assertFalse(consent.fillSample(store, token, "projection-0", PKG, SAMPLE_ALWAYS, first, () -> true));
        assertTrue(consent.fillSample(store, fresh, "projection-0", PKG, SAMPLE_ALWAYS, first, () -> true));
        consent.revoke();
        assertFalse(consent.fillSample(store, fresh, "projection-0", PKG, SAMPLE_ALWAYS, second, () -> true));
    }

    @Test public void editingPriorityWhileSampleArrivesKeepsTheNewExample() throws Exception {
        Entry a = add(4, true, first);
        try (Pending edit = store.prepareEdit(a.id, true, 19, ENV)) {
            assertTrue(store.fillSample(1, a.id, PKG, SAMPLE_ALWAYS, second, () -> true));
            store.commit(edit, false, ENV);
        }
        assertEquals("到达", field(latest(a.id), TITLE));
        try (ReadView view = store.openRead()) { assertEquals(19, view.entries.get(0).priority); }
    }

    @Test public void revocationBeforePublicationAndFailedRenameKeepThePreviousSample() throws Exception {
        Entry a = add(1, true, first);
        AtomicInteger grants = new AtomicInteger();
        assertThrows(IslandRuleRepository.Failure.class, () -> store.fillSample(1, a.id, PKG,
                SAMPLE_ALWAYS, second, () -> grants.incrementAndGet() == 1));
        assertEquals(2, grants.get());
        IslandRuleRepository failing = new IslandRuleRepository(root, ignored -> {},
                (staged, target) -> { throw new IOException("rename failed"); });
        assertTrue(failing.fillSample(1, a.id, PKG, SAMPLE_ALWAYS, first, () -> true));
        assertThrows(IOException.class, () -> failing.fillSample(1, a.id, PKG, SAMPLE_ALWAYS, second, () -> true));
        store = new IslandRuleRepository(root, ignored -> {});
        assertEquals(1, store.revision());
        assertEquals("出发", field(latest(a.id), TITLE));
    }

    @Test public void invalidOrBlankNotificationsDoNotProduceExamples() throws Exception {
        assertNull(IslandCapturePreview.matchedSample(null));
        assertNull(IslandCapturePreview.matchedSample("{"));
        assertNull(IslandCapturePreview.matchedSample("[]"));
        assertNull(IslandCapturePreview.matchedSample(payload("  ", "\u200b")));
        assertNull(IslandCapturePreview.matchedSample("{\"unknown\":\"不在可选范围\"}"));
        assertFalse(new IslandRulePublisher.Head("same", 1, "old")
                .sameAs(new IslandRulePublisher.Head("same", 1, "new")));
    }
}
