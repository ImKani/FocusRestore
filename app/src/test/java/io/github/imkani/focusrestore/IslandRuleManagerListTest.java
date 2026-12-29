/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import static io.github.imkani.focusrestore.IslandRuleManagerUi.DisplayOrder.*;
import static io.github.imkani.focusrestore.IslandRuleManagerUi.StatusFilter.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IslandRuleManagerListTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void searchesLabelsAndPackagesWithoutDroppingHiddenSelection() throws Exception {
        List<IslandRuleManagerUi.Row> rows = rows();
        assertEquals(Arrays.asList(rows.get(2), rows.get(0)), IslandRuleManagerUi.visibleRows(rows, "  ZULU ", ALL, SAVED));
        assertEquals(Collections.singletonList(rows.get(1)), IslandRuleManagerUi.visibleRows(rows, "COM.TEST.ALPHA", ALL, SAVED));
        List<IslandRuleManagerUi.Row> disabled = IslandRuleManagerUi.visibleRows(rows, "test", DISABLED, SAVED);
        assertEquals(Collections.singletonList(rows.get(0)), disabled);
        // 搜索和筛选只影响列表展示。已选条目即使被筛掉仍保留，批量操作会提示当前结果外的数量。
        Set<String> selected = new HashSet<>(Arrays.asList(rows.get(0).entry.id, rows.get(1).entry.id));
        assertTrue(IslandRuleManagerUi.visibleRows(rows, "different", ALL, APP).isEmpty());
        assertEquals(2, selected.size());
        assertTrue(selected.contains(rows.get(0).entry.id));
        assertTrue(selected.contains(rows.get(1).entry.id));
    }

    @Test public void combinesAppPackageAndVisibleNotificationTypeWithoutSearchingPayloads() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(folder.newFolder().toPath(), ignored -> {});
        IslandRuleManagerUi.Row train = captured(repository, "train", 7, true);
        IslandRuleManagerUi.Row flight = captured(repository, "flight", 7, false);
        List<IslandRuleManagerUi.Row> rows = Arrays.asList(train, flight);
        assertEquals(Collections.singletonList(train), IslandRuleManagerUi.visibleRows(
                rows, "  出行　COM.TEST  ＴＲＡＩＮ\tTravel 协议 1 ", ALL, SAVED));
        assertEquals(Collections.singletonList(flight),
                IslandRuleManagerUi.visibleRows(rows, "travel 出行", DISABLED, APP));
        assertTrue(IslandRuleManagerUi.visibleRows(rows, "train flight", ALL, SAVED).isEmpty());
        assertTrue(IslandRuleManagerUi.visibleRows(rows, "flight", ENABLED, SAVED).isEmpty());
        assertTrue(IslandRuleManagerUi.visibleRows(rows, "baseInfo", ALL, SAVED).isEmpty());
        assertEquals(rows, IslandRuleManagerUi.visibleRows(rows, "　 ", ALL, SAVED));
    }

    @Test public void distinguishesApplicationRulesFromCustomMatchesWithoutIndexingHiddenConditions() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(folder.newFolder().toPath(), ignored -> {});
        IslandRuleManagerUi.Row app = captured(repository, null, 0, true);
        IslandRuleManagerUi.Row custom = rows().get(0);
        List<IslandRuleManagerUi.Row> rows = Arrays.asList(app, custom);
        assertEquals(Collections.singletonList(app), IslandRuleManagerUi.visibleRows(rows, "按应用匹配", ALL, APP));
        assertEquals(Collections.singletonList(custom), IslandRuleManagerUi.visibleRows(rows, "自定义匹配", ALL, APP));
        // 复杂规则中的 train 只在条件和说明中出现，列表显示的是「自定义匹配」。
        assertTrue(IslandRuleManagerUi.visibleRows(rows, "train", ALL, APP).isEmpty());
    }

    @Test public void appliesDisplaySortingWithoutChangingDeclarationOrder() throws Exception {
        List<IslandRuleManagerUi.Row> rows = rows();
        IslandRuleManagerUi.Row a = rows.get(0), b = rows.get(1), c = rows.get(2);
        assertEquals(Arrays.asList(b, c, a), IslandRuleManagerUi.visibleRows(rows, "", ALL, SAVED));
        assertEquals(Arrays.asList(b, a, c), IslandRuleManagerUi.visibleRows(rows, "", ALL, APP));
        assertEquals(Arrays.asList(c, a, b), IslandRuleManagerUi.visibleRows(rows, "", ALL, APP, true));
        assertEquals(Arrays.asList(b, c, a), IslandRuleManagerUi.visibleRows(rows, "", ALL, STATE));
        assertEquals(Arrays.asList(a, b, c), rows);
        assertEquals(0, a.entry.order);
        assertEquals(9, a.entry.priority);
    }

    @Test public void prioritySortKeepsDeclarationOrderForTiesInBothDirections() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(folder.newFolder().toPath(), ignored -> {});
        IslandRuleManagerUi.Row low = captured(repository, "first", Integer.MIN_VALUE, true);
        IslandRuleManagerUi.Row high = captured(repository, "second", Integer.MAX_VALUE, false);
        IslandRuleManagerUi.Row tied = captured(repository, "third", Integer.MAX_VALUE, true);
        List<IslandRuleManagerUi.Row> rows = Arrays.asList(tied, low, high);
        assertEquals(Arrays.asList(high, tied, low), IslandRuleManagerUi.visibleRows(rows, "", ALL, PRIORITY));
        assertEquals(Arrays.asList(low, high, tied), IslandRuleManagerUi.visibleRows(rows, "", ALL, PRIORITY, false));
        assertEquals(Arrays.asList(tied, low), IslandRuleManagerUi.visibleRows(rows, "travel", ENABLED, PRIORITY));
        assertEquals(Arrays.asList(tied, low, high), rows);
        assertEquals(1, high.entry.order);
        assertEquals(Integer.MIN_VALUE, low.entry.priority);
    }

    @Test public void scrollAnchorFollowsRuleIdAndClampsWhenFilteredOut() throws Exception {
        List<IslandRuleManagerUi.Row> rows = rows();
        String firstId = rows.get(0).entry.id;
        assertEquals(2, IslandRuleManagerUi.scrollAnchor(
                IslandRuleManagerUi.visibleRows(rows, "", ALL, SAVED), firstId, 0));
        assertEquals(1, IslandRuleManagerUi.scrollAnchor(
                IslandRuleManagerUi.visibleRows(rows, "", ENABLED, SAVED), firstId, 4));
        assertEquals(0, IslandRuleManagerUi.scrollAnchor(Collections.emptyList(), firstId, 4));
    }

    private IslandRuleManagerUi.Row captured(IslandRuleRepository repository, String scene, int priority,
            boolean enabled) throws Exception {
        IslandNotificationType type = scene == null ? null : IslandNotificationType.create(
                "1", "travel", scene, Collections.singletonList("/baseInfo/title"));
        byte[] bytes = IslandCaptureEditor.candidate("com.test.tickets",
                Collections.singletonList(IslandRulePaths.find("/baseInfo/title")), 0L, type).bytes();
        try (IslandRuleRepository.Pending pending = repository.prepare(new ByteArrayInputStream(bytes), null,
                enabled, priority, null)) {
            repository.commit(pending, false, null);
            IslandRule rule = new IslandRuleCodec().decode(bytes).rule;
            return new IslandRuleManagerUi.Row(pending.entry, "出行", rule, IslandRuleProjection.captureRow(bytes, rule), 0);
        }
    }

    private List<IslandRuleManagerUi.Row> rows() throws Exception {
        IslandRuleRepository repository = new IslandRuleRepository(folder.newFolder().toPath(), ignored -> {});
        String fixture = new String(Files.readAllBytes(Paths.get("app/src/test/resources/island-rules", "rule-travel.valid.json")),
                StandardCharsets.UTF_8);
        List<IslandRuleManagerUi.Row> rows = new ArrayList<>();
        add(rows, repository, fixture, "Zulu", "com.test.beta", 3, 9, false);
        add(rows, repository, fixture, "Alpha", "com.test.alpha", 5, 2, true);
        add(rows, repository, fixture, "Zulu", "com.test.zeta", 5, 1, true);
        return rows;
    }

    private void add(List<IslandRuleManagerUi.Row> rows, IslandRuleRepository repository, String fixture,
            String name, String pkg, long timestamp, int priority, boolean enabled) throws Exception {
        byte[] bytes = fixture.replace("com.miui.personalassistant", pkg).getBytes(StandardCharsets.UTF_8);
        try (IslandRuleRepository.Pending pending = repository.prepare(new ByteArrayInputStream(bytes), null,
                enabled, priority, null)) {
            repository.commit(pending, false, null);
            rows.add(new IslandRuleManagerUi.Row(pending.entry, name, new IslandRuleCodec().decode(bytes).rule,
                    null, timestamp));
        }
    }
}
