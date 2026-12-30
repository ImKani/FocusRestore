/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.DebugText.preview;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.VERBOSE_LOG;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** 持有规则快照、请求代次和正文缓存，向两版焦点提交已复核结果。 */
final class IslandRuleTextCoordinator {
    private final HookSettingsCoordinator settings;
    private final Supplier<Handler> handler;
    private final Supplier<HyperOS4FocusController> os4;
    private final FocusHookDiagnostics diagnostics;
    private final NotificationEntryIndex entryIndex;
    private final FocusExpiryCoordinator expiry;
    private final Predicate<Object> entryAllowed;
    private final Predicate<String> activeMedia;
    private final Predicate<FocusData> conversionAllowed;
    private final Function<Object, FocusData> promptDataReader;
    private final Runnable onSnapshotChanged;
    private final Runnable refreshOs3Text;

    IslandRuleTextCoordinator(HookSettingsCoordinator settings, Supplier<Handler> handler,
            Supplier<HyperOS4FocusController> os4, FocusHookDiagnostics diagnostics,
            NotificationEntryIndex entryIndex, FocusExpiryCoordinator expiry, Predicate<Object> entryAllowed,
            Predicate<String> activeMedia, Predicate<FocusData> conversionAllowed,
            Function<Object, FocusData> promptDataReader, Runnable onSnapshotChanged, Runnable refreshOs3Text) {
        this.settings = settings;
        this.handler = handler;
        this.os4 = os4;
        this.diagnostics = diagnostics;
        this.entryIndex = entryIndex;
        this.expiry = expiry;
        this.entryAllowed = entryAllowed;
        this.activeMedia = activeMedia;
        this.conversionAllowed = conversionAllowed;
        this.promptDataReader = promptDataReader;
        this.onSnapshotChanged = onSnapshotChanged;
        this.refreshOs3Text = refreshOs3Text;
    }

    IslandRuleSetLoader.Snapshot currentSnapshot() {
        return islandRuleSnapshots == null ? null : islandRuleSnapshots.current();
    }

    private IslandRuleSystemUi islandRuleSnapshots;

    // https://developer.android.com/reference/android/os/SystemClock#currentThreadTimeMillis()
    // Android 工作线程的 CPU 时间不计入调度等待，整条通知的截止时间仍由引擎控制。
    private final IslandRuleTextEngine islandRuleTextEngine = new IslandRuleTextEngine(
            () -> SystemClock.currentThreadTimeMillis() * 1_000_000L);

    private final Map<String, RuleTextCacheEntry> islandRuleTextCache =
            Collections.synchronizedMap(new HashMap<String, RuleTextCacheEntry>());

    private final Map<String, RuleRequestState> islandRuleRequests =
            Collections.synchronizedMap(new HashMap<String, RuleRequestState>());

    private final java.util.concurrent.atomic.AtomicLong ruleRequestGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    private IslandRuleSetLoader.Snapshot activeRuleSnapshot;

    void ensureIslandRuleSnapshots(Context context, Handler mainHandler) {
        if (islandRuleSnapshots != null) return;
        islandRuleSnapshots = new IslandRuleSystemUi(context, mainHandler);
        islandRuleSnapshots.setSnapshotListener(this::onIslandRuleSnapshot);
    }

    private void onIslandRuleSnapshot(IslandRuleSetLoader.Snapshot snapshot) {
        if (snapshot == activeRuleSnapshot) return;
        activeRuleSnapshot = snapshot;
        islandRuleSnapshots.samples.reset();
        clearIslandRuleOverrides();
        onSnapshotChanged.run();
        debug("rule snapshot state=" + (snapshot != null && snapshot.loaded ? "loaded" : "unavailable")
                + " generation=" + (snapshot == null ? -1L : snapshot.generation)
                + " activeRules=" + (snapshot == null ? 0 : snapshot.orderedActiveEntries.size()));
        if (BuildConfig.DEBUG && snapshot != null && snapshot.loaded) {
            debug("rule snapshot detail generation=" + snapshot.generation
                    + " revision=" + snapshot.ruleSet.revision + " entries=" + snapshot.ruleSet.entries.size()
                    + " rejected=" + snapshot.failures.size());
            for (IslandRuleSetLoader.Failure failure : snapshot.failures) {
                debug("rule snapshot rejected index=" + failure.declarationIndex
                        + " rule=" + safeRuleId(failure.ruleId) + " code=" + failure.code
                        + " decode=" + (failure.decodeError == null ? "none"
                        : failure.decodeError.code + " path=" + failure.decodeError.path));
            }
        }
    }

    // OS4 同一条通知可能连续收到 Bind 和 Updated。只弱持有最近一次纯文本解析，
    // 不缓存候选、优先级、规则结果或显示资格，回收后直接走原解析路径。
    private volatile WeakReference<DisplayParse> lastDisplayParse;

    static final class DisplayParse {
        private final Object notification;
        private final String payload;
        private final String general;
        private final String side;
        private final int mode;
        final IslandPayloadParser.ParsedText parsed;

        DisplayParse(Object notification, String payload, HookSettings settings) {
            this.notification = notification;
            this.payload = payload;
            general = settings.generalSeparator;
            side = settings.sideSeparator;
            mode = settings.islandTextMode;
            parsed = IslandPayloadParser.parseForDisplay(payload, general, side,
                    mode == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT);
        }

        boolean matches(Object sbn, String raw, HookSettings settings) {
            return sbn != null && sbn == notification && payload.equals(raw)
                    && mode == settings.islandTextMode && general.equals(settings.generalSeparator)
                    && side.equals(settings.sideSeparator);
        }
    }

    private IslandPayloadParser.ParsedText parseForDisplay(FocusData data, HookSettings current) {
        if (os4.get() == null || data.sbn == null) {
            return IslandPayloadParser.parseForDisplay(data.islandParam, current.generalSeparator,
                    current.sideSeparator, current.islandTextMode == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT);
        }
        WeakReference<DisplayParse> last = lastDisplayParse;
        DisplayParse previous = last == null ? null : last.get();
        if (previous != null && previous.matches(data.sbn, data.islandParam, current)) return previous.parsed;
        DisplayParse next = new DisplayParse(data.sbn, data.islandParam, current);
        lastDisplayParse = next.parsed == null ? null : new WeakReference<>(next);
        return next.parsed;
    }

    IslandText extractIslandContent(FocusData data) {
        if (data == null || TextUtils.isEmpty(data.islandParam)) return null;
        HookSettings current = settings.current();
        IslandPayloadParser.ParsedText parsed = parseForDisplay(data, current);
        if (parsed == null) {
            if (!VERBOSE_LOG) return null;
            debug("island parse failed package=" + data.packageName + " mode="
                    + (current.islandTextMode == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT
                    ? "compact-then-full" : "full")
                    + " " + IslandPayloadParser.describeStructure(data.islandParam));
            debug("island payload package=" + data.packageName + " "
                    + boundedPayload(data.islandParam));
            return null;
        }
        if (VERBOSE_LOG) debug("island parse ok package=" + data.packageName + " source=" + parsed.source
                + " textLength=" + parsed.text.length() + " text=" + preview(parsed.text));
        if (VERBOSE_LOG && diagnostics.firstDiagnosis("payload:" + data.packageName)) {
            debug("island payload package=" + data.packageName + " "
                    + boundedPayload(data.islandParam));
        }
        return new IslandText(parsed.text, parsed.source);
    }

    void clearIslandRuleOverrides() {
        lastDisplayParse = null;
        synchronized (islandRuleRequests) {
            for (RuleRequestState request : islandRuleRequests.values()) cancelIslandRuleRequest(request);
            islandRuleRequests.clear();
        }
        synchronized (islandRuleTextCache) { islandRuleTextCache.clear(); }
        if (os4.get() != null) os4.get().clearRuleTextSnapshot(-1L);
    }

    private void cancelIslandRuleRequest(RuleRequestState state) {
        IslandRuleTextEngine engine = islandRuleTextEngine;
        if (engine != null && state != null) {
            engine.cancel(state.key, state.identityToken, state.notificationGeneration,
                    state.snapshot, state.snapshotGeneration);
        }
    }

    void removeIslandRuleRequest(String key, Object owner, StatusBarNotification removedSbn) {
        if (TextUtils.isEmpty(key)) return;
        StatusBarNotification cacheIdentity = removedSbn;
        synchronized (islandRuleRequests) {
            RuleRequestState state = islandRuleRequests.get(key);
            if (state != null && ((owner != null && state.owner == owner)
                    || (removedSbn != null && state.sbn == removedSbn))) {
                islandRuleRequests.remove(key);
                cancelIslandRuleRequest(state);
                if (cacheIdentity == null) cacheIdentity = state.sbn;
            }
        }
        synchronized (islandRuleTextCache) {
            RuleTextCacheEntry cached = islandRuleTextCache.get(key);
            if (cached != null && cacheIdentity != null && cached.identityToken == cacheIdentity) {
                islandRuleTextCache.remove(key);
            }
        }
    }

    boolean fullIslandRulesEnabled() {
        HookSettings settings = this.settings.current();
        return FocusPriorityPolicy.allowsRuleBody(settings.islandCompat, settings.islandTextMode);
    }

    IslandText displayIslandContent(FocusData data) {
        IslandText custom = cachedIslandRuleText(data);
        return custom != null ? custom : extractIslandContent(data);
    }

    IslandText cachedIslandRuleText(FocusData data) {
        if (!fullIslandRulesEnabled() || data == null || data.sbn == null || TextUtils.isEmpty(data.islandParam)
                || islandRuleSnapshots == null) return null;
        RuleTextCacheEntry cached;
        synchronized (islandRuleTextCache) { cached = islandRuleTextCache.get(data.key); }
        if (cached == null) return null;
        Object entry = entryIndex.find(data.key);
        if (cached.matches(data.sbn, FocusReflection.notificationEntrySbn(entry), islandRuleSnapshots.current(),
                islandPayloadDigest(data.islandParam)) && !expiry.isFocusDisplayExpired(data)
                && !(settings.current().mediaFocusEnabled && activeMedia.test(data.key))
                && entryAllowed.test(entry)) {
            return new IslandText(cached.text, "islandRule");
        }
        return null;
    }

    static String islandPayloadDigest(String raw) {
        return raw == null ? "" : IslandRuleRepository.digest(raw.getBytes(StandardCharsets.UTF_8));
    }

    void scheduleOS3BeanRule(Object bean, FocusData data) {
        if (!fullIslandRulesEnabled() || islandRuleSnapshots == null) return;
        if (data.sbn == null) {
            IslandRuleSetLoader.Snapshot snapshot = islandRuleSnapshots.current();
            if (snapshot != null && snapshot.loaded) debugOS3RuleSkip(data.key, snapshot.generation, "no-active-sbn");
            return;
        }
        scheduleIslandRuleText(bean, data, null);
    }

    private void debugOS3RuleSkip(String key, long generation, String reason) {
        if (VERBOSE_LOG && diagnostics.firstDiagnosis("os3-rule|" + key + "|" + generation + "|" + reason)) {
            debug("rule body skipped mode=OS3 key=" + key + " snapshot=" + generation + " reason=" + reason);
        }
    }

    static boolean hasActiveRules(IslandRuleSetLoader.Snapshot snapshot) {
        return snapshot != null && snapshot.loaded && !snapshot.orderedActiveEntries.isEmpty();
    }

    void scheduleIslandRuleText(final Object owner, final FocusData data,
            final HyperOS4FocusController.DisplayItem candidate) {
        final boolean os4 = candidate != null;
        if (!fullIslandRulesEnabled() || owner == null || data == null || data.sbn == null || TextUtils.isEmpty(data.key)
                || TextUtils.isEmpty(data.packageName) || TextUtils.isEmpty(data.islandParam)
                || islandRuleSnapshots == null || islandRuleTextEngine == null) return;
        final IslandRuleSetLoader.Snapshot snapshot = islandRuleSnapshots.current();
        // 新快照发布时会清理上代请求并重查当前通知。空规则集无需为每条通知启动任务和超时监视。
        if (!hasActiveRules(snapshot)) return;
        if (os4) {
            HyperOS4FocusController controller = this.os4.get();
            if (controller == null || !controller.canStartRule(candidate, snapshot.generation)) return;
        }
        final String digest = os4 ? candidate.rulePayloadDigest : islandPayloadDigest(data.islandParam);
        if (!os4) {
            RuleTextCacheEntry cached = islandRuleTextCache.get(data.key);
            if (cached != null && cached.matches(data.sbn, FocusReflection.notificationEntrySbn(entryIndex.find(data.key)), snapshot, digest)) return;
        }
        final Object notificationToken = os4 ? owner : data.sbn;
        final long notificationGeneration = os4 ? candidate.updateSequence
                : nextRuleGeneration(data.key, notificationToken, digest, snapshot);
        final RuleRequestState state = new RuleRequestState(data.key, owner, notificationToken,
                notificationGeneration, data.sbn, data.packageName, digest, snapshot, os4);
        RuleRequestState prior;
        synchronized (islandRuleRequests) {
            prior = islandRuleRequests.get(data.key);
            if (prior != null && prior.sameAs(state)) return;
            islandRuleRequests.put(data.key, state);
            if (islandRuleRequests.size() > 128) {
                Iterator<Map.Entry<String, RuleRequestState>> it = islandRuleRequests.entrySet().iterator();
                while (islandRuleRequests.size() > 128 && it.hasNext()) {
                    Map.Entry<String, RuleRequestState> eldest = it.next();
                    if (eldest.getValue() == state) continue;
                    it.remove();
                    cancelIslandRuleRequest(eldest.getValue());
                }
            }
        }
        cancelIslandRuleRequest(prior);
        final String raw = data.islandParam;
        final long saved = settings.generation();
        final int sampleMode = settings.current().ruleSampleMode;
        IslandRuleTextEngine.Submission submitted = islandRuleTextEngine.submit(
                new IslandRuleTextEngine.Request(data.key, notificationToken, notificationGeneration,
                        snapshot, snapshot, snapshot.generation, data.packageName, raw,
                        () -> isIslandRuleRequestCurrent(state), command -> handler.get().post(command),
                        result -> finishIslandRuleText(state, owner, result, raw, saved, sampleMode)));
        if (submitted != IslandRuleTextEngine.Submission.ACCEPTED
                && submitted != IslandRuleTextEngine.Submission.DEDUPLICATED) {
            // 入队被拒时没有完成回调。只撤回自己的占位，允许下一次真实绑定重新提交。
            islandRuleRequests.remove(state.key, state);
            debug("rule body request=" + submitted + " mode=" + (os4 ? "OS4" : "OS3")
                    + " key=" + data.key + " snapshot=" + snapshot.generation);
        }
    }

    private long nextRuleGeneration(String key, Object token, String digest,
            IslandRuleSetLoader.Snapshot snapshot) {
        synchronized (islandRuleRequests) {
            RuleRequestState prior = islandRuleRequests.get(key);
            if (prior != null && prior.identityToken == token && prior.payloadDigest.equals(digest)
                    && prior.snapshot == snapshot && !prior.os4) return prior.notificationGeneration;
            return ruleRequestGeneration.incrementAndGet();
        }
    }

    private boolean isIslandRuleRequestCurrent(RuleRequestState state) {
        synchronized (islandRuleRequests) {
            if (islandRuleRequests.get(state.key) != state) return false;
        }
        // OS3 的 owner 是 FocusedNotifBean，ROM 的隐私过滤器只接受活动 NotificationEntry。
        Object entry = state.os4 ? state.owner : entryIndex.find(state.key);
        if (!fullIslandRulesEnabled() || islandRuleSnapshots == null || islandRuleSnapshots.current() != state.snapshot) return false;
        // 身份检查和诊断共用同一次 Entry 读取，避免重绑定后记录错因。
        boolean notificationChanged = FocusReflection.notificationEntrySbn(entry) != state.sbn;
        if (notificationChanged || !entryAllowed.test(entry)) {
            if (!state.os4) debugOS3RuleSkip(state.key, state.snapshotGeneration,
                    entry == null ? "entry-missing" : notificationChanged ? "sbn-changed" : "entry-blocked");
            return false;
        }
        if (!state.os4 && (state.beanSource == null || fieldOrNull(state.owner, "sbn") != state.beanSource)) {
            debugOS3RuleSkip(state.key, state.snapshotGeneration, "bean-source-changed");
            return false;
        }
        if (state.os4) {
            return os4.get() != null && os4.get().ruleCandidateSequence(
                    state.key, state.owner, state.payloadDigest) == state.notificationGeneration;
        }
        return true;
    }

    private void finishIslandRuleText(RuleRequestState state, Object owner, IslandRuleTextEngine.Result result,
            String raw, long saved, int sampleMode) {
        if (result == null) return;
        if (result.reason == IslandRuleTextEngine.Reason.DEADLINE
                || result.reason == IslandRuleTextEngine.Reason.ENGINE_FAILURE) {
            islandRuleRequests.remove(state.key, state);
        }
        if (result.outcome != IslandRuleTextEngine.Outcome.SUCCESS || TextUtils.isEmpty(result.customText)) {
            debugRuleResult(state, result, result.reason.name());
            return;
        }
        if (!isIslandRuleRequestCurrent(state)) return;
        if (state.os4) {
            long expectedSequence = state.notificationGeneration;
            String currentDigest = state.payloadDigest;
            boolean applied = os4.get() != null && os4.get().applyRuleText(state.key, owner,
                    expectedSequence, currentDigest, state.snapshotGeneration, result.customText);
            if (applied) reportSample(state, result, raw, saved, sampleMode);
            debugRuleResult(state, result, applied ? "MATCHED" : "OS4_APPLY_REJECTED");
            return;
        }
        FocusData current = promptDataReader.apply(owner);
        if (current == null || current.sbn != state.sbn || !state.key.equals(current.key)
                || !state.packageName.equals(current.packageName)
                || !state.payloadDigest.equals(islandPayloadDigest(current.islandParam))
                || !conversionAllowed.test(current)) {
            debugOS3RuleSkip(state.key, state.snapshotGeneration, "notification-changed");
            return;
        }
        // ROM 的 setData 会浅拷贝 Bean，也可在异步回调前重写 content。
        // 结果属于已核验的通知代次；仅发布给对应的焦点消费者，回调不改旧 Bean。
        // 当前提示视图在读取时再次核对其 mData 对应的活动通知和显示门禁。
        synchronized (islandRuleTextCache) {
            islandRuleTextCache.put(state.key, new RuleTextCacheEntry(state.sbn, state.payloadDigest,
                    state.snapshot, result.customText));
            while (islandRuleTextCache.size() > 128) {
                Iterator<String> it = islandRuleTextCache.keySet().iterator();
                if (!it.hasNext()) break;
                String oldest = it.next();
                if (!state.key.equals(oldest)) it.remove();
                else if (it.hasNext()) { it.next(); it.remove(); }
                else break;
            }
        }
        refreshOs3Text.run();
        reportSample(state, result, raw, saved, sampleMode);
        debugRuleResult(state, result, "MATCHED");
    }

    private void reportSample(RuleRequestState state, IslandRuleTextEngine.Result result,
            String raw, long saved, int mode) {
        // OS4 拒绝应用、OS3 通知代次变化、内置回退和仅匹配到条件的候选都不会进入此处。
        if (mode == FocusRestoreSettings.SAMPLE_OFF || settings.generation() != saved) return;
        islandRuleSnapshots.samples.offer(state.snapshot, state.sbn, state.packageName, result.winningRuleId,
                raw, state.payloadDigest, mode, saved,
                () -> settings.generation() == saved && settings.current().ruleSampleMode == mode);
    }

    private void debugRuleResult(RuleRequestState state, IslandRuleTextEngine.Result result, String outcome) {
        if (!BuildConfig.DEBUG || !diagnostics.firstDiagnosis("rule-result|" + state.key + "|"
                + state.sbn.getPostTime() + "|" + state.payloadDigest + "|" + state.snapshotGeneration
                + "|" + outcome)) return;
        debug("rule body outcome=" + outcome + " mode=" + (state.os4 ? "OS4" : "OS3")
                + " key=" + state.key + " snapshot=" + state.snapshotGeneration
                + " revision=" + state.snapshot.ruleSet.revision
                + " notificationGeneration=" + state.notificationGeneration
                + " winner=" + safeRuleId(result.winningRuleId)
                + " events=" + result.ruleEvents.size() + " inputFindings=" + result.inputFindings.size()
                + " droppedEvents=" + result.droppedRuleEvents);
        for (IslandRuleSelection.Event event : result.ruleEvents) {
            debug("rule body event key=" + state.key + " rule=" + safeRuleId(event.ruleId)
                    + " index=" + event.entryIndex + " phase=" + event.phase
                    + " code=" + event.code + " path=" + DebugText.escapeNonAscii(event.path));
        }
        for (IslandRuleContextAdapter.Finding finding : result.inputFindings) {
            debug("rule body input key=" + state.key + " code=" + finding.code + " path=" + finding.path);
        }
    }

    private static String safeRuleId(String id) {
        return id == null ? "none" : id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * The raw payload for verbose diagnostics, bounded so one line stays readable. Needed because a
     * wrong join cannot be corrected from the extracted text alone: the observed duplication
     * ({@code D8396·检票口·检票口 检票口}) depends on which fields of which island node held which value.
     */
    private static String boundedPayload(String payload) {
        if (payload == null) return "payload=null";
        String flat = payload.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= 2000 ? flat : flat.substring(0, 2000) + "...<truncated "
                + flat.length() + " chars>";
    }

    static final class RuleTextCacheEntry {
        final Object identityToken;
        final String payloadDigest;
        final IslandRuleSetLoader.Snapshot snapshot;
        final String text;

        RuleTextCacheEntry(Object identityToken, String payloadDigest,
                IslandRuleSetLoader.Snapshot snapshot, String text) {
            this.identityToken = identityToken;
            this.payloadDigest = payloadDigest;
            this.snapshot = snapshot;
            this.text = text;
        }

        boolean matches(Object boundSbn, Object liveSbn, IslandRuleSetLoader.Snapshot current, String digest) {
            return boundSbn == identityToken && liveSbn == identityToken && snapshot == current
                    && payloadDigest.equals(digest);
        }
    }

    private static final class RuleRequestState {
        final String key;
        final Object owner;
        final Object identityToken;
        final long notificationGeneration;
        final StatusBarNotification sbn;
        final Object beanSource;
        final String packageName;
        final String payloadDigest;
        final IslandRuleSetLoader.Snapshot snapshot;
        final long snapshotGeneration;
        final boolean os4;

        RuleRequestState(String key, Object owner, Object identityToken, long notificationGeneration,
                StatusBarNotification sbn, String packageName, String payloadDigest,
                IslandRuleSetLoader.Snapshot snapshot, boolean os4) {
            this.key = key;
            this.owner = owner;
            this.identityToken = identityToken;
            this.notificationGeneration = notificationGeneration;
            this.beanSource = os4 ? null : fieldOrNull(owner, "sbn");
            this.sbn = sbn;
            this.packageName = packageName;
            this.payloadDigest = payloadDigest;
            this.snapshot = snapshot;
            this.snapshotGeneration = snapshot.generation;
            this.os4 = os4;
        }

        boolean sameAs(RuleRequestState other) {
            return other != null && owner == other.owner && beanSource == other.beanSource && sbn == other.sbn
                    && identityToken == other.identityToken
                    && notificationGeneration == other.notificationGeneration && os4 == other.os4
                    && snapshot == other.snapshot && key.equals(other.key)
                    && payloadDigest.equals(other.payloadDigest);
        }
    }

    static final class IslandText {
        final String text;
        final String source;

        IslandText(String text, String source) {
            this.text = text;
            this.source = source;
        }
    }
}
