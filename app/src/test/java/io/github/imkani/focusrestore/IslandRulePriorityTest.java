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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.github.imkani.focusrestore.IslandRuleManagerUi.Row;
import io.github.imkani.focusrestore.IslandRulePriority.Action;
import io.github.imkani.focusrestore.IslandRuleRepository.Entry;
import io.github.imkani.focusrestore.IslandRuleRepository.Pending;
import io.github.imkani.focusrestore.IslandRuleRepository.ReadView;

import static org.junit.Assert.*;

public class IslandRulePriorityTest {
    private static final String PKG = "com.test.tickets";
    private static final String TITLE = "/baseInfo/title";
    private static final String CONTENT = "/param_island/content";
    private static final IslandNotificationType TYPE = IslandNotificationType.create(
            "1", "train", "travel", Arrays.asList(TITLE, CONTENT));
    private static final IslandRuleImportValidator.Environment ENV =
            new IslandRuleImportValidator.Environment("test", 1L);

    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private Path path;
    private IslandRuleRepository repository;

    @Before public void create() throws IOException {
        path = folder.newFolder().toPath();
        repository = new IslandRuleRepository(path, ignored -> {});
    }

    private static byte[] rule(String pkg, IslandNotificationType type, String field) {
        return IslandCaptureEditor.candidate(pkg,
                Collections.singletonList(IslandRulePaths.find(field)), 0L, type).bytes();
    }

    private Entry add(String pkg, IslandNotificationType type, String field, int priority, boolean enabled)
            throws IOException {
        try (Pending pending = repository.prepare(new ByteArrayInputStream(rule(pkg, type, field)),
                null, enabled, priority, ENV)) {
            repository.commit(pending, false, ENV);
            return pending.entry;
        }
    }

    private Entry add(int priority) throws IOException {
        return add(PKG, TYPE, TITLE, priority, true);
    }

    private Pending prepare(Entry current, byte[] bytes, IslandRulePriority choice) throws IOException {
        return repository.prepareSave(repository.revision(), current == null ? null : current.id, bytes, null, choice, ENV);
    }

    private void save(Entry current, byte[] bytes, IslandRulePriority choice) throws IOException {
        try (Pending pending = prepare(current, bytes, choice)) { repository.commit(pending, false, ENV); }
    }

    private List<Entry> entries() throws IOException {
        try (ReadView view = repository.openRead()) { return new ArrayList<>(view.entries); }
    }

    private List<Row> rows() throws IOException {
        List<Row> rows = new ArrayList<>();
        try (ReadView view = repository.openRead()) {
            for (Entry item : view.entries) {
                byte[] bytes = view.read(item);
                IslandRule rule = new IslandRuleCodec().decode(bytes).rule;
                rows.add(new Row(item, "相同应用名", rule, IslandRuleProjection.captureRow(bytes, rule), 0));
            }
        }
        return rows;
    }

    @Test public void inputSupportsFullPersistedRangeWithoutClampingOrOverflow() {
        assertEquals(Integer.valueOf(Integer.MIN_VALUE), IslandRulePriority.parse("-2147483648"));
        assertEquals(Integer.valueOf(Integer.MAX_VALUE), IslandRulePriority.parse("2147483647"));
        assertEquals(Integer.valueOf(0), IslandRulePriority.parse(" 0 "));
        for (String invalid : Arrays.asList("", "-", "1.5", "2147483648", "-2147483649", "1 2")) {
            assertNull(IslandRulePriority.parse(invalid));
        }
    }

    @Test public void onlyExactActivePeersCompeteRegardlessOfSelectedDisplayFields() throws Exception {
        add(0);
        add(PKG, IslandNotificationType.create("1", "train", "travel", Arrays.asList(CONTENT, TITLE)),
                CONTENT, 10, true);
        add("com.test.other", TYPE, TITLE, 0, true);
        add(PKG, null, TITLE, 0, true);
        add(PKG, TYPE, TITLE, 0, false);
        for (IslandNotificationType type : Arrays.asList(
                IslandNotificationType.create("2", "train", "travel", TYPE.paths),
                IslandNotificationType.create("1", "bus", "travel", TYPE.paths),
                IslandNotificationType.create("1", "train", "return", TYPE.paths),
                IslandNotificationType.create("1", "train", "travel", Collections.singletonList(TITLE)))) {
            add(PKG, type, TITLE, 0, true);
        }
        List<Row> rows = rows();
        Collections.reverse(rows);
        Row self = rows.get(8);
        Row peer = rows.get(7);
        assertEquals(Arrays.asList(peer, self), IslandRuleManagerUi.competitors(rows, null, PKG, TYPE));
        assertEquals(Collections.singletonList(peer), IslandRuleManagerUi.competitors(rows, self, PKG, TYPE));
        assertTrue(IslandRuleManagerUi.competitors(rows, rows.get(4), PKG, TYPE).isEmpty());
        assertTrue(IslandRuleManagerUi.competitors(rows, null, PKG, null).isEmpty());
    }

    @Test public void createBeforeAndEditAfterMoveOnlySlotsOfSameTypeAndScore() throws Exception {
        Entry first = add(7);
        Entry other = add("com.test.other", TYPE, TITLE, 7, true);
        Entry second = add(7);
        Entry disabled = add(PKG, TYPE, TITLE, 7, false);
        Entry higher = add(12);
        Entry untyped = add(PKG, null, TITLE, 7, true);
        Entry inserted;
        try (Pending pending = prepare(null, rule(PKG, TYPE, CONTENT), new IslandRulePriority(Action.BEFORE, second))) {
            inserted = pending.entry;
            assertEquals(7, repository.commitCapture(pending, ENV, () -> assertEquals(6, repository.revision())));
        }
        List<Entry> after = entries();
        assertEquals(first.id, after.get(0).id);
        assertEquals(inserted.id, after.get(2).id);
        assertEquals(second.id, after.get(6).id);
        assertEquals(7, after.get(2).priority);
        save(first, null, new IslandRulePriority(Action.AFTER, after.get(6)));
        repository = new IslandRuleRepository(path, ignored -> {});
        after = entries();
        assertEquals(inserted.id, after.get(0).id);
        assertEquals(second.id, after.get(2).id);
        assertEquals(first.id, after.get(6).id);
        for (Entry original : Arrays.asList(other, disabled, higher, untyped)) {
            Entry unchanged = after.get((int) original.order);
            assertEquals(original.id, unchanged.id);
            assertEquals(original.priority, unchanged.priority);
            assertEquals(original.revision, unchanged.revision);
            assertEquals(original.enabled, unchanged.enabled);
            assertEquals(original.blob, unchanged.blob);
        }
    }

    @Test public void insertionIsAdjacentInEitherDirectionWithoutDisturbingOtherTies() throws Exception {
        for (int i = 0; i < 5; i++) add(Integer.MAX_VALUE);
        List<Entry> all = entries();
        for (Entry self : all) {
            List<Entry> others = new ArrayList<>(all);
            others.remove(self);
            for (Entry anchor : others) {
                for (Action action : Arrays.asList(Action.BEFORE, Action.AFTER)) {
                    List<Entry> expected = new ArrayList<>(others);
                    expected.add(others.indexOf(anchor) + (action == Action.AFTER ? 1 : 0), self);
                    List<IslandRulePriority.Position> order = new IslandRulePriority(action, anchor).plan(self, others);
                    for (int i = 0; i < all.size(); i++) {
                        assertSame(expected.get(i), order.get(i).entry);
                        assertEquals(i, order.get(i).order());
                        assertEquals(Integer.MAX_VALUE, order.get(i).priority);
                    }
                }
            }
        }
    }

    @Test public void numericSwapIsAtomicAndSameScoreSwapExchangesPositions() throws Exception {
        Entry a = add(Integer.MIN_VALUE);
        Entry between = add(5);
        Entry b = add(Integer.MAX_VALUE);
        try (ReadView pinned = repository.openRead()) {
            save(a, null, new IslandRulePriority(Action.SWAP, b));
            assertEquals(4L, repository.revision());
            List<Entry> swapped = entries();
            assertEquals(Integer.MAX_VALUE, swapped.get(0).priority);
            assertEquals(Integer.MIN_VALUE, swapped.get(2).priority);
            assertEquals(a.blob, swapped.get(0).blob);
            assertEquals(b.blob, swapped.get(2).blob);
            assertEquals(2L, swapped.get(2).revision);
            assertEquals(Integer.MIN_VALUE, pinned.entries.get(0).priority);
            assertEquals(Integer.MAX_VALUE, pinned.entries.get(2).priority);
            save(swapped.get(2), null, new IslandRulePriority(Integer.MAX_VALUE));
            save(swapped.get(0), null, new IslandRulePriority(Action.SWAP, entries().get(2)));
            List<Entry> tied = entries();
            assertEquals(b.id, tied.get(0).id);
            assertEquals(between.id, tied.get(1).id);
            assertEquals(a.id, tied.get(2).id);
        }
    }

    @Test public void candidateCannotReorderAnotherGroupOrUseAStaleSelection() throws Exception {
        Entry self = add(1);
        Entry peer = add(2);
        Entry other = add("com.test.other", TYPE, TITLE, 2, true);
        Entry legacy = add(PKG, null, TITLE, 2, true);
        Entry disabled = add(PKG, TYPE, TITLE, 2, false);
        Entry different = add(PKG, IslandNotificationType.create("1", "train", "travel",
                Collections.singletonList(TITLE)), TITLE, 2, true);
        long before = repository.revision();
        for (Entry rejected : Arrays.asList(other, legacy, disabled, different, self)) {
            for (Action action : Arrays.asList(Action.BEFORE, Action.AFTER, Action.SWAP)) {
                IslandRuleRepository.Failure error = assertThrows(IslandRuleRepository.Failure.class,
                        () -> save(self, null, new IslandRulePriority(action, rejected)));
                assertEquals(IslandRuleRepository.Code.VALIDATION, error.code);
            }
        }
        assertThrows(IslandRuleRepository.Failure.class,
                () -> save(null, rule(PKG, TYPE, TITLE), new IslandRulePriority(Action.SWAP, peer)));
        assertThrows(IslandRuleRepository.Failure.class,
                () -> save(disabled, null, new IslandRulePriority(Action.BEFORE, peer)));
        assertThrows(IslandRuleRepository.Failure.class,
                () -> save(legacy, rule(PKG, TYPE, CONTENT), new IslandRulePriority(Action.SWAP, peer)));
        assertEquals(before, repository.revision());
        try (Pending pending = prepare(self, null, new IslandRulePriority(Action.SWAP, peer))) {
            repository.delete(before, peer.id);
            IslandRuleRepository.Failure stale = assertThrows(IslandRuleRepository.Failure.class,
                    () -> repository.commit(pending, false, ENV));
            assertEquals(IslandRuleRepository.Code.BASELINE_CHANGED, stale.code);
            assertEquals(1, entries().get(0).priority);
        }
    }

    @Test public void revokedCaptureDoesNotPublishAnInsertionOrAnExchange() throws Exception {
        Entry a = add(1);
        Entry b = add(2);
        for (Action action : Arrays.asList(Action.BEFORE, Action.SWAP)) {
            try (Pending pending = prepare(a, rule(PKG, TYPE, CONTENT), new IslandRulePriority(action, b))) {
                assertThrows(IOException.class, () -> repository.commitCapture(pending, ENV,
                        () -> { throw new IOException("revoked"); }));
            }
            assertEquals(2, repository.revision());
            try (ReadView latest = repository.openRead()) {
                assertEquals(1, latest.entries.get(0).priority);
                assertEquals(2, latest.entries.get(1).priority);
                assertArrayEquals(rule(PKG, TYPE, TITLE), latest.readById(a.id));
            }
        }
    }

    @Test public void priorityOnlyPreservesSampleAndDisabledStateAndContentUpdateKeepsId() throws Exception {
        IslandRuleSample sample = IslandRuleSample.capture(Collections.singletonList(
                IslandCapturePreview.Field.create(IslandRulePaths.find(TITLE),
                        IslandCapturePreview.Type.STRING, "示例", null)));
        Entry original;
        try (Pending pending = repository.prepare(new ByteArrayInputStream(rule(PKG, TYPE, TITLE)),
                null, false, 8, ENV, sample)) {
            repository.commit(pending, false, ENV);
            original = pending.entry;
        }
        save(original, null, new IslandRulePriority(-27));
        try (ReadView latest = repository.openRead()) {
            Entry changed = latest.entries.get(0);
            assertFalse(changed.enabled);
            assertEquals(original.blob, changed.blob);
            assertEquals(-27, changed.priority);
            assertArrayEquals(sample.encode(true), latest.readSample(changed).encode(true));
        }
        byte[] content = rule(PKG, TYPE, CONTENT);
        save(original, content, new IslandRulePriority(11));
        try (ReadView latest = repository.openRead()) {
            assertEquals(1, latest.entries.size());
            Entry changed = latest.entries.get(0);
            assertEquals(original.id, changed.id);
            assertFalse(changed.enabled);
            assertEquals(11, changed.priority);
            assertArrayEquals(content, latest.readById(original.id));
            assertArrayEquals(sample.encode(true), latest.readSample(changed).encode(true));
        }
    }

    @Test public void previewFullBatchProjectionAndRestoredPackSelectSameBody() throws Exception {
        Entry a = add(70);
        Entry b = add(70);
        IslandRulePriority move = new IslandRulePriority(Action.BEFORE, a);
        List<IslandRulePriority.Position> preview = move.plan(null, Arrays.asList(a, b));
        assertNull(preview.get(0).entry);
        assertSame(a, preview.get(1).entry);
        assertSame(b, preview.get(2).entry);
        save(null, rule(PKG, TYPE, CONTENT), move);
        IslandRuleRepository restored = new IslandRuleRepository(folder.newFolder().toPath(), ignored -> {});
        try (IslandRuleRepository.PendingReplacement replacement = restored.prepareReplaceAll(
                new ByteArrayInputStream(repository.exportPack()), ENV)) {
            restored.commitReplaceAll(replacement, ENV, () -> {});
        }
        for (IslandRuleRepository store : Arrays.asList(repository, restored)) {
            try (ReadView view = store.openRead()) {
                assertEquals(3, view.entries.size());
                assertEquals(70, view.entries.get(0).priority);
                List<IslandRuleProjection.Row> projection = IslandRuleProjection.decode(
                        IslandRuleProjection.snapshot(view).payload());
                assertEquals(Collections.singletonList(CONTENT), projection.get(0).paths);
                ByteArrayOutputStream full = new ByteArrayOutputStream();
                IslandRuleBatch.write(full, view);
                IslandRuleBatch batch = IslandRuleBatch.read(new ByteArrayInputStream(full.toByteArray()), view.revision, ENV);
                IslandRuleSetLoader.Snapshot snapshot = new IslandRuleSetLoader().load(view.revision, batch.sources);
                assertTrue(snapshot.failures.isEmpty());
                IslandRuleExecutor.Result result = new IslandRuleExecutor(() -> 0).execute(snapshot.orderedActiveEntries,
                        new IslandRuleContext(PKG, "1", "train", "travel"),
                        "{\"protocol\":1,\"business\":\"train\",\"scene\":\"travel\","
                                + "\"baseInfo\":{\"title\":\"标题\"},\"param_island\":{\"content\":\"优先正文\"}}");
                assertEquals("优先正文", result.text);
            }
        }
    }
}
