/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.animation.ValueAnimator;
import android.transition.ChangeBounds;
import android.transition.Fade;
import android.transition.Transition;
import android.transition.TransitionListenerAdapter;
import android.transition.TransitionManager;
import android.view.animation.AnimationUtils;
import android.view.animation.Interpolator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import java.io.Closeable;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ListView;
import android.widget.BaseAdapter;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import android.text.Editable;
import android.text.InputType;
import android.text.InputFilter;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;

import java.util.function.IntConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;


import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class SettingsActivity extends Activity {
    private static final String TAG = "HyperOS3FocusRestore";
    private static final long SECTION_ANIM_MS = 220L;
    private LinearLayout sectionTransitionRoot;
    private boolean sectionAnimating;
    // Deprecated aliases retained for the existing Hook source/API surface.
    static final String PREFS_NAME = FocusRestoreSettings.PREFS_NAME;
    static final String KEY_LIMIT_WIDTH = FocusRestoreSettings.KEY_LIMIT_WIDTH;
    static final String KEY_WIDTH_DP = FocusRestoreSettings.KEY_WIDTH_DP;
    static final String KEY_MARQUEE_DELAY_MS = FocusRestoreSettings.KEY_MARQUEE_DELAY_MS;
    static final String KEY_COMPAT_RETRY = FocusRestoreSettings.KEY_COMPAT_RETRY;
    static final String KEY_ISLAND_COMPAT = FocusRestoreSettings.KEY_ISLAND_COMPAT;
    static final String KEY_ISLAND_SEPARATOR = FocusRestoreSettings.KEY_ISLAND_SEPARATOR;
    static final String KEY_ALLOW_FOCUS_CLICK = FocusRestoreSettings.KEY_ALLOW_FOCUS_CLICK;
    static final String KEY_ISLAND_GENERAL_SEPARATOR = FocusRestoreSettings.KEY_ISLAND_GENERAL_SEPARATOR;
    static final String KEY_ISLAND_SIDE_SEPARATOR = FocusRestoreSettings.KEY_ISLAND_SIDE_SEPARATOR;
    static final String DEFAULT_ISLAND_SEPARATOR = FocusRestoreSettings.DEFAULT_ISLAND_SEPARATOR;
    static final int DEFAULT_WIDTH_DP = FocusRestoreSettings.DEFAULT_WIDTH_DP;
    static final int MIN_WIDTH_DP = FocusRestoreSettings.MIN_WIDTH_DP;
    static final int MAX_WIDTH_DP = FocusRestoreSettings.MAX_WIDTH_DP;
    static final int MAX_LANDSCAPE_WIDTH_DP = FocusRestoreSettings.MAX_LANDSCAPE_WIDTH_DP;
    static final int DEFAULT_MARQUEE_DELAY_MS = FocusRestoreSettings.DEFAULT_MARQUEE_DELAY_MS;

    private static final Object STORE_WRITE_LOCK = new Object();
    private FocusRestoreSettings legacyMigration;
    private Dialog legacyMigrationDialog;
    private static long lastAllocatedGeneration;

    private SharedPreferences preferences;
    private SharedPreferences hookPreferences;
    private FocusRestoreSettings settings;
    private final Object saveLock = new Object();
    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor(command -> {
        Thread thread = new Thread(command, TAG + "-save");
        thread.setDaemon(true);
        return thread;
    });
    private FocusRestoreSettings queuedSettings;
    private long queuedSettingsGeneration;
    private volatile long settingsGeneration;
    private boolean saveWorkerRunning;
    private Future<?> saveFuture;
    private volatile boolean destroyed;
    private IslandRuleImportUi ruleImportUi;
    private IslandRulePackUi rulePackUi;
    private IslandCaptureUi islandCaptureUi;
    private static final int REQUEST_IMPORT_SETTINGS = 4101;
    private static final int REQUEST_EXPORT_SETTINGS = 4102;
    private static final long BACKUP_IO_TIMEOUT_MS = 60_000L;
    private final ExecutorService backupExecutor = Executors.newSingleThreadExecutor(command -> {
        Thread thread = new Thread(command, TAG + "-backup");
        thread.setDaemon(true);
        return thread;
    });
    private final Handler backupHandler = new Handler(Looper.getMainLooper());
    private final Object backupStreamLock = new Object();
    private volatile long backupOperation;
    private Future<?> backupFuture;
    private CancellationSignal backupCancellation;
    private Closeable backupStream;
    private Runnable backupTimeout;
    private boolean backupBusy;
    private boolean backupImporting;
    private boolean archiveImporting;
    private boolean backupUiResumed;
    private boolean rebuildingPage;
    private int backupRequestCode;
    private long importSaveGeneration = -1L;
    private FocusRestoreSettings importCandidate;
    private IslandRuleRepository.PendingReplacement importRules;
    private final SettingsRestoreCoordinator restore = new SettingsRestoreCoordinator();
    private SettingsRestoreCoordinator.Token restoreToken;
    private Dialog importDialog;
    private Button importSettingsButton;
    private Button exportSettingsButton;
    private Button cancelBackupButton;
    private TextView backupStatus;
    private String backupStatusText = "ZIP 恢复会替换当前设置和规则。";
    private LinearLayout pageContainer;
    private LinearLayout bottomNav;
    private ImageButton[] navButtons;
    private int currentPage;

    int COLOR_PRIMARY = 0xFF3E5F7A;
    int COLOR_PRIMARY_LIGHT = 0xFFC7DCEB;
    int COLOR_BACKGROUND = 0xFFF2F5F8;
    int COLOR_TEXT_PRIMARY = 0xFF191C1E;
    int COLOR_TEXT_SECONDARY = 0xFF42474B;
    int COLOR_DIVIDER = 0xFFC2C7CB;
    int COLOR_SURFACE = 0xFFF7FAFC;
    int COLOR_SURFACE_HIGH = 0xFFE9EEF2;
    private int COLOR_NAV_SELECTED = 0xFFD6E4EE;
    private boolean nightMode;
    private Dialog activeDialog;
    private Toast feedbackToast;
    private ScrollView pageScroll;
    private PageFirstDraw pageFirstDraw;
    private final int[] scrollPositions = new int[3];
    private final Set<String> expandedSections = new HashSet<>();
    private final Map<String, View> searchTargets = new java.util.HashMap<>();
    private Dialog settingsSearchDialog;
    private String settingsSearchQuery = "";
    private View searchHighlightTarget;
    private Drawable searchHighlightOriginal;
    private Runnable clearSearchHighlight;
    /** 文本框输入合并保存；字段与 Handler 同生命周期，onDestroy 时清空回调。 */
    private static final long TEXT_SAVE_DEBOUNCE_MS = 400L;
    private final Handler textSaveHandler = new Handler(Looper.getMainLooper());
    private boolean textSavePending;
    private final Runnable textSaveRunnable = () -> {
        textSavePending = false;
        saveSettings();
    };
    private boolean appearanceResourceFailureLogged;
    private TextView loadedStatusText;
    private boolean loadedStatusPending, loadedStatusDirty;
    private LinearLayout osCompatibilityPanel;
    private TextView osCompatibilityText;
    private int detectedSystemVersion = -1;
    private int savedHookMode;
    private OsCompatibilityNotice osCompatibilityNotice;
    private boolean osCompatibilityDismissed;
    private boolean savingOsCompatibilityDismissal;
    private final android.database.ContentObserver loadedStatusObserver = new android.database.ContentObserver(textSaveHandler) {
        @Override public void onChange(boolean selfChange) { refreshLoadedStatus(); }
    };

    private void refreshLoadedStatus() {
        if (!backupUiResumed || destroyed || loadedStatusText == null) return;
        if (loadedStatusPending) { loadedStatusDirty = true; return; }
        loadedStatusPending = true;
        final TextView target = loadedStatusText;
        saveExecutor.execute(() -> {
            Bundle status = null;
            try { status = getContentResolver().call(SettingsProvider.URI, RuntimeStatus.GET, null, null); }
            catch (RuntimeException failure) { android.util.Log.w("FocusRestore", "Read loaded status failed", failure); }
            final Bundle result = status;
            final long saved = FocusRestoreSettings.generation(hookPreferences);
            final int mode = FocusRestoreSettings.fromPreferences(hookPreferences).hookMode;
            textSaveHandler.post(() -> {
                loadedStatusPending = false;
                if (!destroyed && backupUiResumed && loadedStatusText == target) {
                    boolean alive = result != null && result.containsKey("pid");
                    String description = LoadedState.describe(alive, alive ? result.getInt("version_code") : 0,
                            BuildConfig.VERSION_CODE, alive ? result.getInt("mode") : 0, mode,
                            alive && result.getBoolean("ready"), alive ? result.getLong("config_generation") : 0, saved,
                            alive && result.getBoolean("privacy_ready"), alive && result.getBoolean("chips_ready"));
                    target.setText(description);
                }
                if (loadedStatusDirty) { loadedStatusDirty = false; refreshLoadedStatus(); }
            });
        });
    }

    private void loadOsCompatibilityNotice() {
        // 首次初始化如果已探测过就复用结果。已有配置的属性读取与文件检查在后台执行。
        final int initialVersion = detectedSystemVersion;
        saveExecutor.execute(() -> {
            if (destroyed) return;
            int version = initialVersion < 0 ? InitialHookMode.detect() : initialVersion;
            OsCompatibilityNotice notice = OsCompatibilityNotice.forSystemVersion(version);
            boolean dismissed = false;
            if (notice != null) {
                try {
                    dismissed = notice.isDismissed(getNoBackupFilesDir());
                } catch (IOException | RuntimeException failure) {
                    android.util.Log.w(TAG, "read OS compatibility notice dismissal", failure);
                }
            }
            final boolean storedDismissal = dismissed;
            textSaveHandler.post(() -> {
                if (destroyed) return;
                osCompatibilityNotice = notice;
                osCompatibilityDismissed = storedDismissal;
                refreshOsCompatibilityNotice();
            });
        });
    }

    private void refreshOsCompatibilityNotice() {
        if (osCompatibilityPanel == null) return;
        OsCompatibilityNotice notice = osCompatibilityNotice;
        boolean show = notice != null && !savingOsCompatibilityDismissal
                && notice.shouldShow(savedHookMode, osCompatibilityDismissed);
        if (show) {
            osCompatibilityText.setText("检测到本机为 HyperOS " + notice.systemVersion
                    + "，当前保存的适配模式为 HyperOS " + notice.configuredMode
                    + "。调整模式后需重启系统界面或设备。");
        }
        osCompatibilityPanel.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void dismissOsCompatibilityNotice() {
        final OsCompatibilityNotice notice = osCompatibilityNotice;
        if (notice == null || savingOsCompatibilityDismissal
                || !notice.shouldShow(savedHookMode, osCompatibilityDismissed)) return;
        savingOsCompatibilityDismissal = true;
        refreshOsCompatibilityNotice();
        Future<?> write = saveExecutor.submit(() -> {
            boolean saved = false;
            try {
                notice.dismiss(getNoBackupFilesDir());
                saved = true;
            } catch (IOException | RuntimeException failure) {
                android.util.Log.e(TAG, "save OS compatibility notice dismissal", failure);
            }
            final boolean stored = saved;
            textSaveHandler.post(() -> {
                if (destroyed) return;
                osCompatibilityDismissed = stored;
                savingOsCompatibilityDismissal = false;
                refreshOsCompatibilityNotice();
                if (!stored && backupUiResumed) showFeedback("未能保存忽略记录，请重试。");
            });
        });
        synchronized (saveLock) {
            // 与设置保存共用队列，离开页面时沿用 onStop 的有限等待。
            saveFuture = write;
        }
    }

    private LinearLayout modeGroup;
    private TextView os3ModeButton;
    private TextView os4ModeButton;
    private Switch manualWidthSwitch;
    private SeekBar widthSeekBar;
    private SeekBar landscapeWidthSeekBar;
    private TextView widthValue;
    private View widthValueRow;
    private View landscapeWidthValueRow;
    private View widthRangeRow;
    private SeekBar delaySeekBar;
    private TextView delayValue;
    private Switch compatRetrySwitch;
    private Switch marqueeBounceSwitch;
    private Switch marqueeUpdateOptimizationSwitch;
    private boolean pendingMarqueeUpdateOptimization;
    private Switch islandCompatSwitch;
    private Switch islandRichTextSwitch;
    private ChoiceButton islandTextModeField;
    private EditText focusMaxDisplayInput;
    private TextView focusMaxDisplayValue;
    private Switch showExpiredFocusIconSwitch;
    private final List<Runnable> defaultActionRefreshers = new ArrayList<>();
    private Switch disableIslandPropertySwitch;
    private Switch disableIslandFeatureCacheSwitch;
    private Switch allowFocusClickSwitch;
    private Switch hideNotificationIconsSwitch;
    private Switch showFocusDividerSwitch;
    private SeekBar focusIconSizeSeekBar;
    private SeekBar focusIconTextGapSeekBar;
    private SeekBar focusDividerStartSeekBar;
    private SeekBar focusDividerEndSeekBar;
    private SeekBar focusDividerWidthSeekBar;
    private ChoiceButton focusDividerStyleField;
    private LinearLayout focusDividerOptionsPanel;
    private Switch tintIslandIconSwitch;
    private Switch autoFallbackSmallIconSwitch;
    private Switch skipUnadaptedColorSmallIconSwitch;
    private View adaptiveSmallIconThresholdsButton;
    private static final String[] ICON_TYPE_LABELS = {"应用图标", "焦点专用图标", "通知小图标", "超级岛解析图标"};
    private LinearLayout focusIconOrderContainer;
    private SettingsSortRows focusIconDragHandler;
    private Switch tintDeviceIconSwitch;
    private Switch notificationRowClickFallbackSwitch;
    private Switch independentFocusBannerSwitch;
    private Switch advancedMaterialSwitch;
    private Switch longPressNotificationRowClickSwitch;
    private Switch focusSwipeEnabledSwitch;
    private Switch adaptiveFocusWidthSwitch;
    private Switch customTouchWidthSwitch;
    private LinearLayout touchWidthOptionsPanel;
    private SeekBar touchWidthSeekBar;
    private SeekBar touchWidthLandscapeSeekBar;
    private TextView touchWidthValue;
    private TextView touchWidthLandscapeValue;
    private SeekBar longPressSecondsSeekBar;
    private TextView longPressSecondsValue;
    private TextView longPressSecondsLabel;
    private TextView contentModeSummary;
    private TextView mediaClickSummary;
    private TextView mediaBriefSummary;
    private TextView legacyClickSummary;
    private TextView dividerSummary;
    private EditText generalSeparatorInput;
    private EditText sideSeparatorInput;
    private Switch mediaFocusSwitch;
    private ChoiceButton mediaFocusClickField;
    private ChoiceButton mediaFocusCastPickerField;
    private ChoiceButton bannerBackgroundField;
    private LinearLayout ruleSectionPanel;
    private TextView ruleSectionSummary;
    private Switch hideTimeNormalSwitch;
    private Switch hideTimeMediaSwitch;
    private Switch hideTimeDeviceSwitch;
    private Switch mediaBriefDisplaySwitch;
    private Switch interceptElementAnimationSwitch;
    private Switch showDesktopIconSwitch;
    private Switch useLegacyLogoSwitch;
    private LinearLayout mediaBriefFieldsContainer;
    private final LinearLayout[] mediaBriefFieldRows = new LinearLayout[MediaBriefFields.FIELD_COUNT];
    private MediaFieldDragHandler mediaFieldDragHandler;
    private int pendingWidthLandscapeDp;
    private boolean pendingSpecialBannerNormalBackground;
    private boolean pendingAdvancedMaterialEnabled;
    private boolean pendingMediaFocusEnabled;
    private boolean pendingMediaFocusNativeBanner;
    private int pendingMediaFocusCastPicker = FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_PICKER;
    private boolean pendingMediaFocusCastDirect = FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_DIRECT;
    private boolean pendingHideTimeNormal;
    private boolean pendingHideTimeMedia;
    private boolean pendingHideTimeDevice;
    private boolean pendingMediaBriefDisplay;
    private java.util.List<Integer> pendingMediaBriefFields = MediaBriefFields.defaultOrder();
    private boolean pendingInterceptElementAnimation = FocusRestoreSettings.DEFAULT_INTERCEPT_ELEMENT_ANIMATION;
    private boolean pendingManual, pendingCompatRetry, pendingMarqueeBounce, pendingIslandCompat,
            pendingIslandRichText, pendingDisableIslandProperty, pendingDisableIslandFeatureCache, pendingAllowFocusClick,
            pendingHideNotificationIcons, pendingShowFocusDivider,
            pendingTintIslandIcon, pendingAutoFallbackSmallIcon, pendingSkipUnadaptedColorSmallIcon,
            pendingUseSmallIconFallback,
            pendingNotificationRowClickFallback, pendingIndependentFocusBanner,
            pendingLongPressNotificationRowClick, pendingFocusSwipeEnabled, pendingCustomTouchWidth,
            pendingShowDesktopIcon, pendingUseLegacyLogo;
    private int pendingFocusIconPriority;
    private boolean pendingAdaptiveFocusWidth;
    private int pendingFocusIconSizeDp;
    private int pendingAdaptiveSmallIconCoverage;
    private int pendingAdaptiveSmallIconRadius;
    private int pendingIconDominantColorPercent;
    private int pendingFocusIconTextGapDp;
    private int pendingFocusDividerStartDp;
    private int pendingFocusDividerEndDp;
    private int pendingFocusDividerWidthDp;
    private int pendingFocusDividerStyle;

    private boolean pendingTintDeviceIcon;
    private int pendingTouchWidthDp, pendingTouchWidthLandscapeDp;
    private float pendingLongPressSeconds;
    private int pendingHookMode, pendingWidthDp, pendingDelayMs, pendingIslandTextMode;
    private float pendingFocusMaxDisplaySeconds;
    private boolean pendingShowExpiredFocusIcon;
    private String pendingGeneralSeparator, pendingSideSeparator;
    private boolean focusMaxDisplaySyncing;
    private final List<Runnable> pageListenerCleanup = new ArrayList<>();
    private Set<String> pendingForcePackages = new HashSet<>();
    private Set<String> pendingTimeoutExemptPackages = new HashSet<>();
    private Button forcePackagesButton;
    private Button timeoutExemptButton;
    private List<ApplicationInfo> dialogAllApps = new ArrayList<>();
    private List<ApplicationInfo> dialogVisibleApps = new ArrayList<>();
    private Set<String> dialogSelectedPackages;
    private ListView dialogListView;
    private ForcePackageAdapter dialogAdapter;
    private EditText dialogSearchInput;
    private Button dialogFilterButton;
    private Button dialogSortButton;
    private int dialogAppFilter;
    private Button dialogSelectAllButton;
    private Button dialogInvertButton;
    private Button dialogSortDirectionButton;
    private ListPopupWindow dialogChoicePopup;
    private TextView dialogEmptyView;
    private boolean dialogAppsLoaded;
    private boolean dialogDirectionDescending = true;
    private int dialogAppSort;
    private long dialogListRefreshGeneration;
    private java.util.Map<String, Integer> dialogVisibleOrderSnapshot;
    private static final String APP_CACHE_SEPARATOR = "\u001e";
    private final Map<String, String> appLabels = new java.util.HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        boolean systemNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        setTheme(systemNight ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        ruleImportUi = new IslandRuleImportUi(this);
        rulePackUi = new IslandRulePackUi(this, revision -> ruleImportUi.afterCommit(revision, false));
        rulePackUi.restore(savedInstanceState);
        islandCaptureUi = new IslandCaptureUi(this, ruleImportUi);
        applySystemPalette();
        configureSystemBars(getWindow());
        preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        hookPreferences = FocusRestoreSettings.hookPreferences(this);
        if (!prepareLegacySettingsMigration()) reconcileSettingsStores();
        setContentView(createContent());
        loadSettings();
        if (savedInstanceState != null) {
            restorePendingState(savedInstanceState);
            backupRequestCode = savedInstanceState.getInt("backup.request", 0);
            backupBusy = backupRequestCode != 0;
            if (savedInstanceState.getBoolean("backup.interrupted", false)) {
                backupStatusText = savedInstanceState.getBoolean("backup.restoreInProgress", false)
                        ? "恢复期间页面已重建，请检查当前设置和规则后再试。"
                        : "配置操作已因页面重建中断，请重新操作；导出文件可能不完整。";
            }
        }
        showPage(currentPage);
        loadOsCompatibilityNotice();
        if (savedInstanceState != null && savedInstanceState.getBoolean("ui.settingsSearchOpen", false)) {
            settingsSearchQuery = savedInstanceState.getString("ui.settingsSearchQuery", "");
            showSettingsSearch();
        }
        if (savedInstanceState != null) resumeInterruptedSave(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        backupUiResumed = true;
        restore.setResumed(true);
        getContentResolver().registerContentObserver(RuntimeStatus.URI, false, loadedStatusObserver);
        refreshLoadedStatus();
        if (importCandidate != null) confirmSettingsImport();
        ruleImportUi.resume();
        rulePackUi.resume();
        islandCaptureUi.resume();
        maybeRequestArchiveAuthorization();
        confirmLegacySettingsMigration();
    }

    @Override
    protected void onPause() {
        if (legacyMigrationDialog != null) legacyMigrationDialog.dismiss();
        ruleImportUi.pause();
        rulePackUi.pause();
        islandCaptureUi.pause();
        getContentResolver().unregisterContentObserver(loadedStatusObserver);
        backupUiResumed = false;
        restore.setResumed(false);
        // 合并保存的文本框输入必须在离开页面前落盘，否则最后一次输入会丢。
        flushTextSave();
        if (sectionTransitionRoot != null) TransitionManager.endTransitions(sectionTransitionRoot);
        sectionAnimating = false;
        if (focusIconDragHandler != null) focusIconDragHandler.finish(false);
        if (mediaFieldDragHandler != null) mediaFieldDragHandler.finish(false);
        clearSettingsSearchHighlight();
        super.onPause();
    }

    @Override
    protected void onStop() {
        Future<?> pendingSave;
        synchronized (saveLock) {
            pendingSave = saveFuture;
        }
        if (pendingSave != null && !pendingSave.isDone()) {
            try {
                pendingSave.get(1500L, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                android.util.Log.w(TAG, "settings save still pending after onStop timeout", timeout);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                android.util.Log.w(TAG, "settings save wait interrupted", interrupted);
            } catch (Exception failure) {
                android.util.Log.e(TAG, "settings save wait failed", failure);
            }
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        restore.destroy();
        ruleImportUi.destroy();
        rulePackUi.destroy();
        islandCaptureUi.destroy();
        // 未冲刷的合并保存不可能再提交；清掉回调避免 Activity 销毁后触发。
        textSaveHandler.removeCallbacks(textSaveRunnable);
        textSavePending = false;
        if (archiveImporting) ++backupOperation;
        else cancelBackupIo();
        if (importDialog != null) importDialog.dismiss();
        importDialog = null;
        importCandidate = null;
        closeArchiveRules(importRules);
        importRules = null;
        // 已排队的提交和清理必须拿到候选才能释放；发布门会拒绝已销毁页面的提交。
        backupExecutor.shutdown();
        archiveImporting = false;
        if (activeDialog != null) activeDialog.dismiss();
        if (settingsSearchDialog != null) settingsSearchDialog.dismiss();
        clearPageControls();
        if (feedbackToast != null) feedbackToast.cancel();
        // 已确认的设置提交继续排空；文件 IO 的取消不撤销已经接受的设置保存。
        saveExecutor.shutdown();
        super.onDestroy();
    }

    private boolean prepareLegacySettingsMigration() {
        if (!userUnlocked()) return false;
        synchronized (STORE_WRITE_LOCK) {
            try {
                legacyMigration = LegacySettingsMigration.read(this);
                if (legacyMigration == null) return false;
                if (LegacySettingsMigration.conflicts(legacyMigration, preferences)
                        || LegacySettingsMigration.conflicts(legacyMigration, hookPreferences)) {
                    if (BuildConfig.DEBUG) android.util.Log.i(TAG, "DIAG settings migration result=confirmation-required");
                    return false;
                }
                if (!applyLegacySettingsLocked()) legacyMigration = null;
                return true;
            } catch (java.io.IOException | RuntimeException failure) {
                android.util.Log.w(TAG, "settings migration read failed", failure);
                return false;
            }
        }
    }

    private void confirmLegacySettingsMigration() {
        if (destroyed || isFinishing() || !backupUiResumed
                || legacyMigration == null || legacyMigrationDialog != null) return;
        final FocusRestoreSettings incoming = legacyMigration;
        final long expectedGeneration = settingsGeneration;
        final long expectedPersisted = persistedGeneration();
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(createLegacyMigrationDialogView(dialog, incoming, expectedGeneration, expectedPersisted));
        legacyMigrationDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (legacyMigrationDialog == dialog) legacyMigrationDialog = null;
        });
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (window != null) {
            window.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private View createLegacyMigrationDialogView(Dialog dialog, FocusRestoreSettings incoming,
            long expectedGeneration, long expectedPersisted) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        panel.setForceDarkAllowed(false);
        panel.setPadding(dp(20), dp(18), dp(16), dp(16));

        TextView title = text("迁移 FocusRestore 旧版设置", 18, COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        panel.addView(title, matchWrap(dp(8)));
        TextView message = text("恢复旧设置会替换当前设置，已保存的规则会保留。永久忽略会保留当前设置并丢弃这份旧版快照。",
                14, COLOR_TEXT_SECONDARY);
        message.setLineSpacing(0f, 1.15f);
        panel.addView(message, matchWrap(dp(12)));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button ignore = actionButton("永久忽略", Color.TRANSPARENT, IslandRuleEditorUi.dangerColor());
        ignore.setPaddingRelative(dp(4), 0, dp(4), 0);
        ignore.setOnClickListener(view -> {
            dialog.dismiss();
            synchronized (STORE_WRITE_LOCK) {
                if (legacyMigration == incoming) removeLegacySnapshot();
            }
        });
        actions.addView(ignore, new LinearLayout.LayoutParams(-2, -2));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
        Button later = actionButton("稍后处理", Color.TRANSPARENT, COLOR_TEXT_SECONDARY);
        later.setPaddingRelative(dp(4), 0, dp(4), 0);
        later.setOnClickListener(view -> dialog.dismiss());
        actions.addView(later, new LinearLayout.LayoutParams(-2, -2));
        Button restore = actionButton("恢复旧设置", COLOR_PRIMARY, Color.WHITE);
        restore.setPaddingRelative(dp(8), 0, dp(8), 0);
        restore.setOnClickListener(view -> {
            dialog.dismiss();
            boolean applied;
            synchronized (STORE_WRITE_LOCK) {
                // 对话框打开期间，已排队的 UI 保存或恢复也可能推进代次。
                if (legacyMigration != incoming || settingsGeneration != expectedGeneration
                        || persistedGeneration() != expectedPersisted) {
                    showFeedback("设置已有变化，请重新确认迁移");
                    getWindow().getDecorView().post(this::confirmLegacySettingsMigration);
                    return;
                }
                applied = applyLegacySettingsLocked();
            }
            if (applied) recreate();
            else showFeedback("旧设置保存未完成，下次打开时可重试");
        });
        LinearLayout.LayoutParams restoreParams = new LinearLayout.LayoutParams(-2, -2);
        restoreParams.setMarginStart(dp(8));
        actions.addView(restore, restoreParams);
        panel.addView(actions, matchWrap(0));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        return scroll;
    }

    private boolean applyLegacySettingsLocked() {
        long generation = nextSettingsGenerationLocked();
        boolean credentialSaved = saveSnapshotToStore(legacyMigration, preferences, generation, "credential");
        boolean deviceSaved = saveSnapshotToStore(legacyMigration, hookPreferences, generation, "deviceProtected");
        if (BuildConfig.DEBUG || !credentialSaved || !deviceSaved) {
            android.util.Log.i(TAG, "DIAG settings migration stage=save generation=" + generation
                    + " credential=" + credentialSaved + " deviceProtected=" + deviceSaved);
        }
        if (!credentialSaved || !deviceSaved) return false;
        settingsGeneration = generation;
        removeLegacySnapshot();
        return true;
    }

    private void removeLegacySnapshot() {
        try {
            LegacySettingsMigration.discard(this);
            legacyMigration = null;
        } catch (java.io.IOException | RuntimeException failure) {
            android.util.Log.w(TAG, "settings migration snapshot cleanup failed", failure);
            showFeedback("迁移文件清理失败，下次打开时可重试");
        }
    }

    private void reconcileSettingsStores() {
        synchronized (STORE_WRITE_LOCK) {
            long credentialGeneration = FocusRestoreSettings.generation(preferences);
            long hookGeneration = FocusRestoreSettings.generation(hookPreferences);
            settingsGeneration = Math.max(credentialGeneration, hookGeneration);
            if (!FocusRestoreSettings.hasHookSettings(hookPreferences)) {
                FocusRestoreSettings initial = FocusRestoreSettings.fromPreferences(preferences);
                // 只在两份存储都没有用户设置时探测；旧配置缺模式键也保留原 OS3 语义。
                // 但"两份都读成空"也可能是用户尚未解锁时的瞬时状态（凭据存储此时不可读），
                // 真机 0.37.1 日志已出现：同一进程先 provider ready=false，随后 settings initialized
                // 把默认值写进两份存储。未解锁时一律不初始化，避免默认值覆盖真实配置。
                if (!userUnlocked()) {
                    android.util.Log.i(TAG, "settings init deferred: user locked; keeping stored settings");
                    return;
                }
                if (preferences.getAll().isEmpty() && hookPreferences.getAll().isEmpty()) {
                    detectedSystemVersion = InitialHookMode.detect();
                    int initialMode = detectedSystemVersion == 0
                            ? FocusRestoreSettings.DEFAULT_HOOK_MODE : detectedSystemVersion;
                    initial = FocusRestoreSettings.edit(initial).hookMode(initialMode).build();
                    android.util.Log.i(TAG, "initial HyperOS version=" + detectedSystemVersion
                            + " configuredMode=OS" + initialMode);
                }
                settingsGeneration = nextSettingsGenerationLocked();
                boolean credentialSaved = initial.save(preferences, settingsGeneration);
                boolean hookSaved = initial.save(hookPreferences, settingsGeneration);
                android.util.Log.i(TAG, "settings initialized generation=" + settingsGeneration
                        + " credential=" + credentialSaved + " deviceProtected=" + hookSaved
                        + " " + initial.describe());
                return;
            }
            if (credentialGeneration == hookGeneration && credentialGeneration > 0L) return;
            FocusRestoreSettings newest = hookGeneration > credentialGeneration
                    ? FocusRestoreSettings.fromPreferences(hookPreferences)
                    : FocusRestoreSettings.fromPreferences(preferences);
            settingsGeneration = nextSettingsGenerationLocked();
            boolean credentialSaved = newest.save(preferences, settingsGeneration);
            boolean hookSaved = newest.save(hookPreferences, settingsGeneration);
            android.util.Log.i(TAG, "settings reconciled generation=" + settingsGeneration
                    + " source=" + (hookGeneration > credentialGeneration
                    ? "deviceProtected" : "credential")
                    + " credential=" + credentialSaved + " deviceProtected=" + hookSaved
                    + " " + newest.describe());
        }
    }

    /**
     * 用户是否已解锁。未解锁时凭据存储不可读，两份存储都可能读成空，
     * 此时任何"两库都空即视为首次安装"的判断都不成立。
     */
    private boolean userUnlocked() {
        try {
            android.os.UserManager users =
                    (android.os.UserManager) getSystemService(android.content.Context.USER_SERVICE);
            return users == null || users.isUserUnlocked();
        } catch (Throwable unsupported) {
            // 查询失败时按已解锁处理，保持原有行为，不因新增守卫改变旧 ROM 的初始化。
            return true;
        }
    }

    private long nextSettingsGenerationLocked() {
        long persisted = Math.max(FocusRestoreSettings.generation(preferences),
                FocusRestoreSettings.generation(hookPreferences));
        long floor = Math.max(Math.max(lastAllocatedGeneration, settingsGeneration),
                Math.max(persisted, System.currentTimeMillis()));
        lastAllocatedGeneration = floor == Long.MAX_VALUE ? Long.MAX_VALUE : floor + 1L;
        return lastAllocatedGeneration;
    }

    /**
     * 浅色使用字段默认值，深色覆盖为静态暗色配色。
     * 曾尝试用 Android 12 的框架色调板（{@code android.R.color.system_accent1_*}）让强调色跟随壁纸，
     * 但本机 ROM 未注入 Material You 调色板覆盖层，取回的是基线纯黑（{@code #FF000000}）导致强调色变黑，
     * 且平台色调板只有 13 档、无法表达面板层级，故不采用。
     */
    private void applySystemPalette() {
        nightMode = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (!nightMode) return;
        COLOR_PRIMARY = 0xFF52758C;
        COLOR_PRIMARY_LIGHT = 0xFF2D4657;
        COLOR_BACKGROUND = 0xFF101417;
        COLOR_TEXT_PRIMARY = 0xFFE5E9EC;
        COLOR_TEXT_SECONDARY = 0xFFB8C1C7;
        COLOR_DIVIDER = 0xFF495057;
        COLOR_SURFACE = 0xFF181D21;
        COLOR_SURFACE_HIGH = 0xFF20272C;
        COLOR_NAV_SELECTED = 0xFF304B5D;
    }

    private View createContent() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COLOR_BACKGROUND);
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        applyTopInsets(shell);
        shell.addView(createTopBar(), new LinearLayout.LayoutParams(-1, -2));
        pageContainer = new LinearLayout(this);
        pageContainer.setOrientation(LinearLayout.VERTICAL);
        shell.addView(pageContainer, new LinearLayout.LayoutParams(-1, 0, 1f));
        bottomNav = (LinearLayout) createBottomNavigation();
        applyBottomInsets(bottomNav);
        shell.addView(bottomNav, new LinearLayout.LayoutParams(-1, -2));
        return root;
    }

    private View createTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(64));
        bar.setPadding(dp(16), dp(8), dp(12), dp(8));
        bar.setBackgroundColor(COLOR_SURFACE);
        if (Build.VERSION.SDK_INT >= 21) bar.setElevation(dp(2));
        ImageView icon = new ImageView(this);
        Drawable appIcon = getApplicationInfo().loadIcon(getPackageManager());
        icon.setImageDrawable(appIcon);
        icon.setElevation(0);
        bar.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView brand = text("FocusRestore", 19, COLOR_TEXT_PRIMARY);
        brand.setTypeface(brand.getTypeface(), Typeface.BOLD);
        LinearLayout.LayoutParams brandParams = new LinearLayout.LayoutParams(0, -2, 1f);
        brandParams.leftMargin = dp(10);
        bar.addView(brand, brandParams);
        ImageButton search = new ImageButton(this);
        search.setImageDrawable(new SettingsSearchIconDrawable(COLOR_TEXT_PRIMARY,
                getResources().getDisplayMetrics().density));
        search.setScaleType(ImageView.ScaleType.CENTER);
        search.setPadding(0, 0, 0, 0);
        search.setContentDescription("搜索设置");
        search.setTooltipText("搜索设置");
        search.setBackground(new RippleDrawable(ColorStateList.valueOf(COLOR_NAV_SELECTED),
                null, roundedBg(Color.WHITE, 24)));
        search.setOnClickListener(view -> showSettingsSearch());
        bar.addView(search, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return bar;
    }

    private View createBottomNavigation() {
        LinearLayout nav = new LinearLayout(this);
        nav.setMinimumHeight(dp(72));
        nav.setGravity(Gravity.CENTER);
        nav.setBackgroundColor(COLOR_BACKGROUND);
        nav.setPadding(0, dp(8), 0, dp(8));
        String[] names = {"主页", "高级", "关于"};
        navButtons = new ImageButton[names.length];
        for (int i = 0; i < names.length; i++) {
            final int page = i;
            FrameLayout segment = new FrameLayout(this);
            ImageButton item = new ImageButton(this);
            item.setContentDescription(names[i]);
            item.setMinimumHeight(dp(44));
            item.setMinimumWidth(dp(68));
            item.setPadding(0, 0, 0, 0);
            item.setScaleType(ImageView.ScaleType.CENTER);
            item.setBackground(roundedBg(Color.TRANSPARENT, 22));
            item.setImageResource(navIcon(page, false));
            flattenButton(item);
            item.setOnClickListener(v -> showPage(page));
            navButtons[i] = item;
            segment.addView(item, new FrameLayout.LayoutParams(dp(68), dp(44), Gravity.CENTER));
            nav.addView(segment, new LinearLayout.LayoutParams(0, dp(56), 1f));
        }
        return nav;
    }

    private void showSettingsSearch() {
        if (destroyed || isFinishing() || settingsSearchDialog != null) return;
        if (importSaveGeneration >= 0L) {
            showFeedback("正在导入配置，请稍候。");
            return;
        }
        captureCurrentInputs();
        if (focusIconDragHandler != null) focusIconDragHandler.finish(false);
        if (mediaFieldDragHandler != null) mediaFieldDragHandler.finish(false);
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(12));
        root.setBackground(roundedBg(COLOR_SURFACE_HIGH, 16));
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        TextView title = text("搜索设置", 18, COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title, matchWrap(dp(12)));
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText query = input("搜索名称或关键词，如图标、间距、妙播");
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        query.setContentDescription("搜索设置名称或关键词");
        query.setBackground(roundedBg(COLOR_SURFACE, 10));
        query.setText(settingsSearchQuery);
        query.setSelection(query.length());
        searchRow.addView(query, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button clear = actionButton("清空", Color.TRANSPARENT, COLOR_TEXT_SECONDARY);
        clear.setContentDescription("清空设置搜索内容");
        clear.setPadding(dp(12), 0, dp(12), 0);
        clear.setEnabled(query.length() > 0);
        searchRow.addView(clear, new LinearLayout.LayoutParams(-2, dp(48)));
        root.addView(searchRow, matchWrap(dp(8)));
        TextView status = text("", 13, COLOR_TEXT_SECONDARY);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, matchWrap(dp(4)));
        FrameLayout results = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(COLOR_DIVIDER));
        list.setDividerHeight(1);
        list.setBackgroundColor(Color.TRANSPARENT);
        TextView empty = text("没有找到相关设置，试试“宽度”“长按”或“媒体”。", 14, COLOR_TEXT_SECONDARY);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(16), dp(24), dp(16), dp(24));
        results.addView(list, new FrameLayout.LayoutParams(-1, -1));
        results.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        SettingsSearchAdapter adapter = new SettingsSearchAdapter();
        list.setAdapter(adapter);
        root.addView(results, new LinearLayout.LayoutParams(-1, 0, 1f));
        Runnable filter = () -> {
            adapter.update(query.getText().toString());
            status.setText(query.length() == 0 ? "全部设置 · 点击结果定位"
                    : "找到 " + adapter.getCount() + " 项设置");
            clear.setEnabled(query.length() > 0);
        };
        TextWatcher watcher = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                settingsSearchQuery = s.toString();
                filter.run();
            }
            public void afterTextChanged(Editable value) { }
        };
        query.addTextChangedListener(watcher);
        clear.setOnClickListener(view -> { query.setText(""); query.requestFocus(); });
        Button close = actionButton("关闭", Color.TRANSPARENT, COLOR_PRIMARY);
        close.setOnClickListener(view -> dialog.dismiss());
        root.addView(close, new LinearLayout.LayoutParams(-1, dp(44)));
        list.setOnItemClickListener((parent, view, position, id) -> {
            SettingsSearchIndex.Entry entry = adapter.getItem(position);
            InputMethodManager keyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
            dialog.dismiss();
            navigateToSetting(entry);
        });
        dialog.setContentView(root);
        settingsSearchDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            query.removeTextChangedListener(watcher);
            clear.setOnClickListener(null);
            close.setOnClickListener(null);
            list.setOnItemClickListener(null);
            list.setAdapter(null);
            if (settingsSearchDialog == dialog) settingsSearchDialog = null;
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        filter.run();
        query.requestFocus();
        dialog.show();
        window = dialog.getWindow();
        if (window != null) {
            android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
            window.setLayout(Math.max(1, Math.min(dp(560), metrics.widthPixels - dp(24))),
                    Math.max(1, (int) (metrics.heightPixels * 0.78f)));
        }
    }

    private final class SettingsSearchAdapter extends BaseAdapter {
        private List<SettingsSearchIndex.Entry> entries = Collections.emptyList();

        void update(String query) {
            entries = SettingsSearchIndex.search(query, BuildConfig.DEBUG);
            notifyDataSetChanged();
        }

        @Override public int getCount() { return entries.size(); }
        @Override public SettingsSearchIndex.Entry getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout row;
            if (recycled instanceof LinearLayout) {
                row = (LinearLayout) recycled;
            } else {
                row = new LinearLayout(SettingsActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(10), dp(12), dp(10), dp(12));
                row.setMinimumHeight(dp(64));
                row.addView(text("", 15, COLOR_TEXT_PRIMARY), matchWrap(dp(4)));
                row.addView(text("", 12, COLOR_TEXT_SECONDARY), matchWrap(0));
            }
            SettingsSearchIndex.Entry entry = getItem(position);
            ((TextView) row.getChildAt(0)).setText(entry.title);
            ((TextView) row.getChildAt(1)).setText(entry.location());
            return row;
        }
    }

    private void navigateToSetting(SettingsSearchIndex.Entry entry) {
        // 先展开再重建，只定位，不自动修改模式、依赖开关或任何配置值。
        expandedSections.add(entry.section);
        showPage(entry.page, entry);
    }

    private View positionSearchTarget(ScrollView scroll, View target) {
        // 页面本身仍不可见，只检查目标到滚动容器之间的局部显隐。
        View visibleTarget = target;
        for (View node = target; node != scroll && node.getParent() instanceof View;
                node = (View) node.getParent()) {
            if (node.getVisibility() != View.VISIBLE) visibleTarget = (View) node.getParent();
        }
        android.graphics.Rect rect = new android.graphics.Rect();
        visibleTarget.getDrawingRect(rect);
        scroll.offsetDescendantRectToMyCoords(visibleTarget, rect);
        scroll.scrollTo(0, Math.max(0, rect.top - dp(64)));
        return visibleTarget;
    }

    private void highlightSettingsSearchTarget(View target) {
        clearSettingsSearchHighlight();
        searchHighlightTarget = target;
        searchHighlightOriginal = target.getForeground();
        GradientDrawable highlight = new GradientDrawable();
        highlight.setColor(Color.TRANSPARENT);
        highlight.setCornerRadius(dp(8));
        highlight.setStroke(dp(2), COLOR_PRIMARY);
        target.setForeground(highlight);
        clearSearchHighlight = this::clearSettingsSearchHighlight;
        target.postDelayed(clearSearchHighlight, 1800L);
        target.announceForAccessibility("已定位设置");
    }

    private void clearSettingsSearchHighlight() {
        if (searchHighlightTarget != null) {
            if (clearSearchHighlight != null) searchHighlightTarget.removeCallbacks(clearSearchHighlight);
            searchHighlightTarget.setForeground(searchHighlightOriginal);
        }
        searchHighlightTarget = null;
        searchHighlightOriginal = null;
        clearSearchHighlight = null;
    }

    private void bindSettingsSearchTargets() {
        searchTarget("mode", modeGroup);
        searchTarget("island", islandCompatSwitch);
        searchTarget("forcePackages", forcePackagesButton);
        searchTarget("limitWidth", manualWidthSwitch);
        searchTarget("width", widthValueRow);
        searchTarget("landscapeWidth", landscapeWidthValueRow);
        searchTarget("maxDisplay", focusMaxDisplayInput);
        searchTarget("showExpiredFocusIcon", showExpiredFocusIconSwitch);
        searchTarget("timeoutExempt", timeoutExemptButton);
        searchTarget("iconOrder", focusIconOrderContainer);
        searchTarget("iconTint", tintIslandIconSwitch);
        searchTarget("autoFallbackSmallIcon", autoFallbackSmallIconSwitch);
        searchTarget("skipUnadaptedColorSmallIcon", skipUnadaptedColorSmallIconSwitch);
        searchTarget("adaptiveSmallIconThresholds", adaptiveSmallIconThresholdsButton);
        searchTarget("deviceTint", tintDeviceIconSwitch);
        searchTarget("iconSize", focusIconSizeSeekBar);
        searchTarget("iconGap", focusIconTextGapSeekBar);
        searchTarget("divider", showFocusDividerSwitch);
        searchTarget("dividerStyle", focusDividerStyleField);
        searchTarget("dividerStart", focusDividerStartSeekBar);
        searchTarget("dividerEnd", focusDividerEndSeekBar);
        searchTarget("dividerWidth", focusDividerWidthSeekBar);
        searchTarget("contentMode", islandTextModeField);
        searchTarget("richText", islandRichTextSwitch);
        searchTarget("generalSeparator", generalSeparatorInput);
        searchTarget("sideSeparator", sideSeparatorInput);
        searchTarget("banner", independentFocusBannerSwitch);
        searchTarget("bannerBackground", bannerBackgroundField);
        searchTarget("advancedMaterial", advancedMaterialSwitch);
        searchTarget("longPress", longPressNotificationRowClickSwitch);
        searchTarget("longPressTime", longPressSecondsLabel);
        searchTarget("swipe", focusSwipeEnabledSwitch);
        searchTarget("adaptiveWidth", adaptiveFocusWidthSwitch);
        searchTarget("legacyClick", allowFocusClickSwitch);
        searchTarget("rowClick", notificationRowClickFallbackSwitch);
        searchTarget("media", mediaFocusSwitch);
        searchTarget("mediaBrief", mediaBriefDisplaySwitch);
        searchTarget("mediaFields", mediaBriefFieldsContainer);
        searchTarget("mediaClick", mediaFocusClickField);
        searchTarget("mediaCast", mediaFocusCastPickerField);
        searchTarget("hideIcons", hideNotificationIconsSwitch);
        searchTarget("hideTimeNormal", hideTimeNormalSwitch);
        searchTarget("hideTimeMedia", hideTimeMediaSwitch);
        searchTarget("hideTimeDevice", hideTimeDeviceSwitch);
        searchTarget("touch", customTouchWidthSwitch);
        searchTarget("touchWidth", touchWidthSeekBar);
        searchTarget("touchLandscape", touchWidthLandscapeSeekBar);
        searchTarget("bounce", marqueeBounceSwitch);
        searchTarget("marquee_update_optimization", marqueeUpdateOptimizationSwitch);
        searchTarget("delay", delaySeekBar);
        searchTarget("retry", compatRetrySwitch);
        searchTarget("elementAnimation", interceptElementAnimationSwitch);
        searchTarget("export", exportSettingsButton);
        searchTarget("import", importSettingsButton);
        searchTarget("debugProperty", disableIslandPropertySwitch);
        searchTarget("debugFeature", disableIslandFeatureCacheSwitch);
    }

    private void searchTarget(String id, View target) {
        if (target != null) searchTargets.put(id, target);
    }

    private void showPage(int page) {
        showPage(page, null);
    }

    private void showPage(int page, SettingsSearchIndex.Entry destination) {
        captureCurrentInputs();
        rememberPageScroll();
        clearPageControls();
        rebuildingPage = true;
        try {
            currentPage = page;
            pageContainer.removeAllViews();
            updateNavButtons(page);
            ScrollView scroll = new ScrollView(this);
            pageScroll = scroll;
            scroll.setFillViewport(true);
            scroll.setVisibility(View.INVISIBLE);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(16), dp(12), dp(16), dp(24));
            if (page == 0) buildSettingsPage(content);
            else if (page == 1) buildAdvancedPage(content);
            else buildAboutSections(content);
            bindSettingsSearchTargets();
            scroll.addView(content);
            pageContainer.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
            pageFirstDraw = new PageFirstDraw(scroll, page, destination);
            pageFirstDraw.start();
        } finally {
            rebuildingPage = false;
        }
    }

    private void rememberPageScroll() {
        // 快速切页时，尚未首绘的新视图仍在初始位置，不能覆盖此前记录。
        if (pageScroll != null && pageFirstDraw == null && pageScroll.isLaidOut()
                && pageScroll.getVisibility() == View.VISIBLE) {
            scrollPositions[currentPage] = pageScroll.getScrollY();
        }
    }

    private final class PageFirstDraw implements ViewTreeObserver.OnGlobalLayoutListener,
            ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private static final int MAX_FRAMES = 3;
        final ScrollView scroll;
        final int page;
        final SettingsSearchIndex.Entry destination;
        private ViewTreeObserver observer;
        private int frames;

        PageFirstDraw(ScrollView scroll, int page, SettingsSearchIndex.Entry destination) {
            this.scroll = scroll;
            this.page = page;
            this.destination = destination;
        }

        void start() {
            scroll.addOnAttachStateChangeListener(this);
            if (scroll.isAttachedToWindow()) onViewAttachedToWindow(scroll);
        }

        @Override public void onGlobalLayout() {
            revealWhenReady(false);
        }

        @Override public boolean onPreDraw() {
            // 全局布局不保证再次回调。取消这帧绘制由 ViewRoot 调度下一帧，保留上一屏直到恢复结束。
            return revealWhenReady(++frames >= MAX_FRAMES);
        }

        private boolean revealWhenReady(boolean deadline) {
            boolean current = pageFirstDraw == this && pageScroll == scroll && currentPage == page;
            if (!current || destroyed || !scroll.isAttachedToWindow()) {
                close();
                return true;
            }
            View target = destination == null ? null : searchTargets.get(destination.id);
            View child = scroll.getChildAt(0);
            if (!deadline && (child == null || !child.isLaidOut() || scroll.getHeight() <= 0)) return false;
            View located = null;
            if (target != null) {
                located = positionSearchTarget(scroll, target);
            } else {
                int viewport = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
                // 与 ScrollView 的滚动边界一致，内容不足时给尚在变化的高度留出后续布局帧。
                int maxY = child == null ? 0 : Math.max(0, child.getHeight() - viewport);
                int savedY = scrollPositions[page];
                if (!deadline && maxY < savedY) return false;
                scroll.scrollTo(0, Math.min(savedY, maxY));
            }
            scroll.setVisibility(View.VISIBLE);
            scrollPositions[page] = scroll.getScrollY();
            close();
            if (located != null) {
                if (located != target || !target.isEnabled()) showFeedback("已定位；此项需先开启所属功能。");
                highlightSettingsSearchTarget(located);
            } else if (destination != null) {
                android.util.Log.w(TAG, "settings search target missing id=" + destination.id);
                showFeedback("暂时无法定位这项设置，请在“" + destination.section + "”中查看。");
            }
            return true;
        }

        @Override public void onViewAttachedToWindow(View view) {
            observer = scroll.getViewTreeObserver();
            observer.addOnGlobalLayoutListener(this);
            observer.addOnPreDrawListener(this);
        }

        @Override public void onViewDetachedFromWindow(View view) { close(); }

        void close() {
            if (observer != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(this);
                observer.removeOnPreDrawListener(this);
            }
            observer = null;
            scroll.removeOnAttachStateChangeListener(this);
            if (pageFirstDraw == this) pageFirstDraw = null;
        }
    }

    private void clearPageControls() {
        if (pageFirstDraw != null) pageFirstDraw.close();
        defaultActionRefreshers.clear();
        ruleImportUi.unbind();
        rulePackUi.unbind();
        islandCaptureUi.unbind();
        clearSettingsSearchHighlight();
        searchTargets.clear();
        // 挂起过渡也可能尚未触发结束回调，切页/导入/销毁统一释放页面闸门。
        if (sectionTransitionRoot != null) TransitionManager.endTransitions(sectionTransitionRoot);
        sectionTransitionRoot = null;
        sectionAnimating = false;
        // 切页前捕获输入，随后解除旧监听和引用；导入时不能再次捕获旧 EditText。
        for (Runnable cleanup : pageListenerCleanup) cleanup.run();
        pageListenerCleanup.clear();
        if (pageContainer != null) detachPageListeners(pageContainer);
        if (modeGroup != null) TransitionManager.endTransitions(modeGroup);
        modeGroup = null;
        os3ModeButton = null;
        os4ModeButton = null;
        loadedStatusText = null;
        osCompatibilityPanel = null;
        osCompatibilityText = null;
        manualWidthSwitch = null;
        widthSeekBar = null;
        landscapeWidthSeekBar = null;
        widthValue = null;
        widthValueRow = null;
        landscapeWidthValueRow = null;
        widthRangeRow = null;
        delaySeekBar = null;
        delayValue = null;
        compatRetrySwitch = null;
        marqueeBounceSwitch = null;
        marqueeUpdateOptimizationSwitch = null;
        islandCompatSwitch = null;
        islandRichTextSwitch = null;
        islandTextModeField = null;
        focusMaxDisplayInput = null;
        focusMaxDisplayValue = null;
        showExpiredFocusIconSwitch = null;
        disableIslandPropertySwitch = null;
        disableIslandFeatureCacheSwitch = null;
        allowFocusClickSwitch = null;
        hideNotificationIconsSwitch = null;
        showFocusDividerSwitch = null;
        focusIconSizeSeekBar = null;
        focusIconTextGapSeekBar = null;
        focusDividerStartSeekBar = null;
        focusDividerEndSeekBar = null;
        focusDividerWidthSeekBar = null;
        focusDividerStyleField = null;
        focusDividerOptionsPanel = null;
        tintIslandIconSwitch = null;
        autoFallbackSmallIconSwitch = null;
        skipUnadaptedColorSmallIconSwitch = null;
        adaptiveSmallIconThresholdsButton = null;
        if (focusIconDragHandler != null) focusIconDragHandler.unbind();
        focusIconDragHandler = null;
        focusIconOrderContainer = null;
        tintDeviceIconSwitch = null;
        notificationRowClickFallbackSwitch = null;
        independentFocusBannerSwitch = null;
        advancedMaterialSwitch = null;
        longPressNotificationRowClickSwitch = null;
        focusSwipeEnabledSwitch = null;
        adaptiveFocusWidthSwitch = null;
        customTouchWidthSwitch = null;
        touchWidthOptionsPanel = null;
        touchWidthSeekBar = null;
        touchWidthLandscapeSeekBar = null;
        touchWidthValue = null;
        touchWidthLandscapeValue = null;
        longPressSecondsSeekBar = null;
        longPressSecondsValue = null;
        longPressSecondsLabel = null;
        contentModeSummary = null;
        mediaClickSummary = null;
        mediaBriefSummary = null;
        legacyClickSummary = null;
        dividerSummary = null;
        generalSeparatorInput = null;
        sideSeparatorInput = null;
        mediaFocusSwitch = null;
        mediaFocusClickField = null;
        mediaFocusCastPickerField = null;
        bannerBackgroundField = null;
        ruleSectionPanel = null;
        ruleSectionSummary = null;
        hideTimeNormalSwitch = null;
        hideTimeMediaSwitch = null;
        hideTimeDeviceSwitch = null;
        mediaBriefDisplaySwitch = null;
        interceptElementAnimationSwitch = null;
        showDesktopIconSwitch = null;
        useLegacyLogoSwitch = null;
        if (mediaFieldDragHandler != null) mediaFieldDragHandler.finish(false);
        mediaFieldDragHandler = null;
        if (mediaBriefFieldsContainer != null) mediaBriefFieldsContainer.setOnTouchListener(null);
        mediaBriefFieldsContainer = null;
        java.util.Arrays.fill(mediaBriefFieldRows, null);
        forcePackagesButton = null;
        timeoutExemptButton = null;
        importSettingsButton = null;
        exportSettingsButton = null;
        cancelBackupButton = null;
        backupStatus = null;
    }

    private void detachPageListeners(View view) {
        // AdapterView 禁止普通点击监听，即使传 null 也会抛异常。
        if (view instanceof AdapterView) {
            AdapterView<?> adapter = (AdapterView<?>) view;
            adapter.setOnItemSelectedListener(null);
        } else {
            view.setOnClickListener(null);
        }
        view.setOnFocusChangeListener(null);
        if (view instanceof Switch) ((Switch) view).setOnCheckedChangeListener(null);
        if (view instanceof SeekBar) ((SeekBar) view).setOnSeekBarChangeListener(null);
        if (view instanceof ChoiceButton) ((ChoiceButton) view).clearOptionListener();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) detachPageListeners(group.getChildAt(index));
        }
    }

    private LinearLayout panel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        panel.setBackground(roundedBg(COLOR_SURFACE, 12));
        panel.setElevation(0);
        return panel;
    }

    private TextView sectionHeader(String value) {
        TextView header = text(value, 14, COLOR_TEXT_SECONDARY);
        header.setTypeface(header.getTypeface(), Typeface.BOLD);
        header.setPadding(dp(4), dp(4), dp(4), dp(2));
        return header;
    }

    /** 细线只划分完整设置单元，标题、控件和说明不拆开；不参与触摸或读屏。 */
    private void addSettingDivider(LinearLayout panel) {
        View divider = new View(this);
        divider.setBackgroundColor(COLOR_DIVIDER);
        divider.setAlpha(0.5f);
        divider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, 1);
        params.setMargins(dp(4), dp(12), dp(4), dp(12));
        panel.addView(divider, params);
    }

    private void addSettingSubheading(LinearLayout panel, String title) {
        if (panel.getChildCount() > 0) addSettingDivider(panel);
        TextView heading = text(title, 14, COLOR_PRIMARY);
        heading.setTypeface(heading.getTypeface(), Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        panel.addView(heading, matchWrap(dp(8)));
    }

    private TextView addSettingSummary(LinearLayout panel, String value) {
        TextView summary = text(value, 13, COLOR_TEXT_SECONDARY);
        summary.setLineSpacing(dp(2), 1f);
        panel.addView(summary, matchWrap(dp(4)));
        return summary;
    }

    // Android framework（AOSP，Apache-2.0）公共接口，独立组合调用，未复制实现：
    // https://developer.android.com/reference/android/transition/TransitionManager
    // beginDelayedTransition/ChangeBounds 为 API 19，endTransitions 为 API 23；本项目最低 API 27。
    private void addCollapsibleSection(LinearLayout root, String title, LinearLayout content) {
        LinearLayout card = panel();
        card.setPadding(dp(16), dp(4), dp(16), dp(4));
        LinearLayout header = new LinearLayout(this);
        header.setMinimumHeight(dp(40));
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text(title, 15, COLOR_TEXT_PRIMARY),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView arrow = new ImageView(this);
        arrow.setScaleType(ImageView.ScaleType.CENTER);
        arrow.setImageResource(R.drawable.ic_section_chevron);
        arrow.setImageTintList(ColorStateList.valueOf(COLOR_TEXT_PRIMARY));
        header.addView(arrow, new LinearLayout.LayoutParams(dp(32), dp(40)));
        content.setBackground(null);
        content.setPadding(0, dp(8), 0, dp(12));
        // API 27 下限可直接使用 framework transition；初次构建仍直接同步状态。
        card.setClipChildren(true);
        Runnable refresh = () -> {
            boolean expanded = expandedSections.contains(title);
            content.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.setRotation(expanded ? 180f : 0f);
            header.setContentDescription(title + (expanded ? "，已展开，点击收起" : "，已收起，点击展开"));
        };
        header.setOnClickListener(view -> {
            if (sectionAnimating) return;
            if (focusIconDragHandler != null) focusIconDragHandler.finish(false);
            if (mediaFieldDragHandler != null) mediaFieldDragHandler.finish(false);
            boolean expanded = !expandedSections.remove(title);
            if (expanded) expandedSections.add(title);
            arrow.animate().cancel();
            if (!root.isLaidOut() || !root.isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
                refresh.run();
                return;
            }
            Interpolator interpolator = AnimationUtils.loadInterpolator(this,
                    android.R.interpolator.fast_out_slow_in);
            ChangeBounds bounds = new ChangeBounds();
            bounds.setDuration(SECTION_ANIM_MS);
            bounds.setInterpolator(interpolator);
            // 同级卡片一起移动；只捕获页面直接子项，避免扫描选择器等内部控件。
            for (int index = 0; index < root.getChildCount(); index++) {
                bounds.addTarget(root.getChildAt(index));
            }
            bounds.addListener(new TransitionListenerAdapter() {
                @Override
                public void onTransitionEnd(Transition transition) {
                    sectionAnimating = false;
                    transition.removeListener(this);
                }

                @Override
                public void onTransitionCancel(Transition transition) {
                    sectionAnimating = false;
                }
            });
            sectionTransitionRoot = root;
            // 下一帧捕获结束布局前也拦截连点，避免多个区块争用同一布局过渡。
            sectionAnimating = true;
            TransitionManager.beginDelayedTransition(root, bounds);
            content.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.animate().rotation(expanded ? 180f : 0f).setDuration(SECTION_ANIM_MS)
                    .setInterpolator(interpolator).start();
            header.setContentDescription(title + (expanded ? "，已展开，点击收起" : "，已收起，点击展开"));
        });
        pageListenerCleanup.add(() -> {
            arrow.animate().cancel();
            refresh.run();
        });
        card.addView(header, matchWrap(0));
        card.addView(content, matchWrap(0));
        refresh.run();
        root.addView(card, matchWrap(dp(8)));
    }

    private Switch createSwitch(String label) {
        Switch control = new Switch(this);
        control.setText(label);
        control.setTextSize(15);
        control.setMinHeight(dp(48));
        control.setPadding(0, 0, 0, 0);
        styleSwitch(control);
        return control;
    }

    private void buildSettingsPage(LinearLayout root) {
        root.addView(sectionHeader("系统界面版本"), matchWrap(dp(8)));
        LinearLayout modePanel = panel();
        modeGroup = new LinearLayout(this);
        modeGroup.setOrientation(LinearLayout.HORIZONTAL);
        modeGroup.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        modeGroup.setPadding(dp(4), dp(4), dp(4), dp(4));
        os3ModeButton = createModeButton("HyperOS 3", FocusRestoreSettings.HOOK_MODE_OS3);
        os4ModeButton = createModeButton("HyperOS 4", FocusRestoreSettings.HOOK_MODE_OS4);
        modeGroup.addView(os3ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
        modeGroup.addView(os4ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
        modePanel.addView(modeGroup, matchWrap(dp(8)));
        modePanel.addView(text("切换后重启系统界面或设备生效", 13, COLOR_TEXT_SECONDARY),
                matchWrap(0));
        loadedStatusText = text("正在读取当前加载状态…", 13, COLOR_TEXT_SECONDARY);
        modePanel.addView(loadedStatusText, matchWrap(dp(8)));
        root.addView(modePanel, matchWrap(dp(12)));
        refreshLoadedStatus();

        osCompatibilityPanel = panel();
        // 浅色警示底需要更深的红字，保证 14sp 正文对比度。
        int noticeColor = nightMode ? IslandRuleEditorUi.dangerColor() : 0xFF9C2924;
        int noticeBackground = nightMode ? IslandRuleEditorUi.dangerSurface(COLOR_SURFACE_HIGH) : 0xFFFFE9E6;
        osCompatibilityPanel.setBackground(roundedBg(noticeBackground, 12));
        osCompatibilityText = text("", 14, noticeColor);
        osCompatibilityPanel.addView(osCompatibilityText, matchWrap(dp(8)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        int dismissBackground = IslandRuleEditorUi.mixColor(noticeBackground, Color.WHITE, nightMode ? 0.10f : 0.40f);
        Button dismiss = actionButton("忽略", dismissBackground, COLOR_TEXT_PRIMARY);
        dismiss.setMinHeight(dp(36));
        dismiss.setOnClickListener(view -> dismissOsCompatibilityNotice());
        Button adjust = actionButton("调整", COLOR_PRIMARY, Color.WHITE);
        adjust.setMinHeight(dp(36));
        adjust.setOnClickListener(view -> {
            OsCompatibilityNotice notice = osCompatibilityNotice;
            if (notice == null || !notice.shouldShow(savedHookMode, osCompatibilityDismissed)) return;
            selectHookMode(notice.systemVersion);
        });
        actions.addView(dismiss, new LinearLayout.LayoutParams(-2, -2));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
        actions.addView(adjust, new LinearLayout.LayoutParams(-2, -2));
        osCompatibilityPanel.addView(actions, matchWrap(0));
        root.addView(osCompatibilityPanel, matchWrap(dp(12)));
        refreshOsCompatibilityNotice();
        updateModeButtons();

        root.addView(sectionHeader("设备信息"), matchWrap(dp(8)));
        LinearLayout devicePanel = panel();
        addOverviewValue(devicePanel, "Android 版本", android.os.Build.VERSION.RELEASE
                + "(API " + android.os.Build.VERSION.SDK_INT + ")");
        addOverviewValue(devicePanel, "系统界面版本", systemUiVersion());
        addOverviewValue(devicePanel, "设备型号", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        addSettingSummary(devicePanel, "系统界面版本来自已安装的 com.android.systemui；以上信息仅展示，不会自动切换适配模式。");
        root.addView(devicePanel, matchWrap(dp(12)));

        root.addView(sectionHeader("白名单概览"), matchWrap(dp(8)));
        LinearLayout whitelistPanel = panel();
        addOverviewValue(whitelistPanel, "强制转换白名单", pendingForcePackages.size() + " 个应用");
        addOverviewValue(whitelistPanel, "超时豁免白名单", pendingTimeoutExemptPackages.size() + " 个应用");
        addSettingSummary(whitelistPanel, "按当前配置中的应用数统计；在高级页管理，两份名单互相独立。");
        root.addView(whitelistPanel, matchWrap(dp(12)));
    }

    private String systemUiVersion() {
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo("com.android.systemui", 0);
            String name = info.versionName;
            if (name == null || name.isEmpty()) name = "未知版本";
            // API 31 下限支持长版本码，避免高位版本信息被截断。
            return name + "(" + info.getLongVersionCode() + ")";
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException failure) {
            android.util.Log.w(TAG, "read SystemUI package version failed", failure);
            return "读取失败";
        }
    }

    /** 长版本号可自然换行，不沿用参数滑块的单行数值布局。 */
    private void addOverviewValue(LinearLayout panel, String label, String value) {
        panel.addView(text(label, 13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        TextView detail = text(value == null || value.isEmpty() ? "未知" : value, 17, COLOR_TEXT_PRIMARY);
        detail.setTextIsSelectable(true);
        panel.addView(detail, matchWrap(dp(4)));
    }

    private void buildPrimarySettingsSections(LinearLayout root) {
        LinearLayout islandPanel = panel();
        islandCompatSwitch = createSwitch("转换超级岛内容为焦点通知");
        islandPanel.addView(islandCompatSwitch, matchWrap(dp(4)));
        addSettingSummary(islandPanel, "尝试转换符合条件的超级岛内容，原生焦点默认优先。解析方式和连接符见高级页“内容解析与拼接”。");
        addSettingDivider(islandPanel);

        forcePackagesButton = new Button(this);
        forcePackagesButton.setText(forcePackagesLabel());
        forcePackagesButton.setAllCaps(false);
        forcePackagesButton.setTextSize(14);
        flattenButton(forcePackagesButton);
        forcePackagesButton.setMinHeight(dp(52));
        forcePackagesButton.setOnClickListener(v -> showForcePackagesDialog(false));
        islandPanel.addView(forcePackagesButton, matchWrap(0));
        addSettingSummary(islandPanel, "需开启上方转换开关；名单内应用有可转换内容时优先转换，与超时豁免名单独立。");
        addCollapsibleSection(root, "超级岛转换", islandPanel);

        LinearLayout focusPanel = panel();
        manualWidthSwitch = createSwitch("限制焦点通知宽度");
        focusPanel.addView(manualWidthSwitch, matchWrap(dp(4)));
        addSettingSummary(focusPanel, "开启后按下方数值限制显示宽度；关闭后跟随系统。触控范围在高级页独立设置。");
        LinearLayout widthRow = valueRow("最大宽度", pendingWidthDp + " dp");
        widthValueRow = widthRow;
        widthValue = (TextView) widthRow.getChildAt(1);
        focusPanel.addView(widthRow, matchWrap(0));
        widthSeekBar = new SeekBar(this);
        styleSeekBar(widthSeekBar);
        widthSeekBar.setMax(MAX_WIDTH_DP - MIN_WIDTH_DP);
        // 与 appearanceSlider 一致，读屏需要可区分的用途标签。
        widthSeekBar.setContentDescription("最大宽度");
        focusPanel.addView(widthSeekBar, matchWrap(dp(2)));
        addDefaultRange(focusPanel, "80 dp", "400 dp", "最大宽度", () -> {
            pendingWidthDp = DEFAULT_WIDTH_DP;
            widthSeekBar.setProgress(DEFAULT_WIDTH_DP - MIN_WIDTH_DP);
            widthValue.setText(pendingWidthDp + " dp");
        }, () -> pendingWidthDp == DEFAULT_WIDTH_DP, () -> pendingManual);
        addSettingDivider(focusPanel);
        LinearLayout landscapeWidthRow = valueRow("横屏最大宽度", pendingWidthLandscapeDp + " dp");
        landscapeWidthValueRow = landscapeWidthRow;
        focusPanel.addView(landscapeWidthRow, matchWrap(dp(2)));
        landscapeWidthSeekBar = new SeekBar(this);
        styleSeekBar(landscapeWidthSeekBar);
        landscapeWidthSeekBar.setMax(MAX_LANDSCAPE_WIDTH_DP - MIN_WIDTH_DP);
        landscapeWidthSeekBar.setContentDescription("横屏最大宽度");
        landscapeWidthSeekBar.setProgress(pendingWidthLandscapeDp - MIN_WIDTH_DP);
        landscapeWidthSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                pendingWidthLandscapeDp = MIN_WIDTH_DP + value;
                refreshDefaultActions();
                ((TextView) landscapeWidthRow.getChildAt(1)).setText(pendingWidthLandscapeDp + " dp");
                if (fromUser) markPending();
            }
            public void onStartTrackingTouch(SeekBar bar) { }
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        focusPanel.addView(landscapeWidthSeekBar, matchWrap(dp(2)));
        addDefaultRange(focusPanel, "80 dp", "1600 dp", "横屏最大宽度", () -> {
            pendingWidthLandscapeDp = FocusRestoreSettings.DEFAULT_WIDTH_LANDSCAPE_DP;
            landscapeWidthSeekBar.setProgress(pendingWidthLandscapeDp - MIN_WIDTH_DP);
            ((TextView) landscapeWidthRow.getChildAt(1)).setText(pendingWidthLandscapeDp + " dp");
        }, () -> pendingWidthLandscapeDp == FocusRestoreSettings.DEFAULT_WIDTH_LANDSCAPE_DP, () -> pendingManual);
        addSettingSubheading(focusPanel, "显示时长");
        LinearLayout maxDisplayRow = valueRow("最大显示时间（秒）", maxDisplayValue());
        focusMaxDisplayValue = (TextView) maxDisplayRow.getChildAt(1);
        focusPanel.addView(maxDisplayRow, matchWrap(dp(4)));
        focusMaxDisplayInput = input("0 = 不限制，2 - 3600 秒");
        focusMaxDisplayInput.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        focusMaxDisplayInput.setText(FocusRestoreSettings.formatMaxDisplaySeconds(
                pendingFocusMaxDisplaySeconds));
        focusPanel.addView(focusMaxDisplayInput, matchWrap(dp(4)));
        addDefaultRange(focusPanel, "", "", "最大显示时间", () -> {
            pendingFocusMaxDisplaySeconds = FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
            syncFocusMaxDisplayInput();
        }, () -> pendingFocusMaxDisplaySeconds == FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS, () -> true);
        focusPanel.addView(text(
                "到期收起焦点并保留原通知。时长支持两位小数。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(6)));
        addSettingDivider(focusPanel);
        showExpiredFocusIconSwitch = createSwitch("超时后显示普通通知图标");
        showExpiredFocusIconSwitch.setChecked(pendingShowExpiredFocusIcon);
        focusPanel.addView(showExpiredFocusIconSwitch, matchWrap(dp(4)));
        addSettingSummary(focusPanel, "焦点收起后，交由系统按普通通知的优先级和数量上限显示小图标。");
        addSettingDivider(focusPanel);
        timeoutExemptButton = new Button(this);
        timeoutExemptButton.setText(timeoutExemptLabel());
        timeoutExemptButton.setAllCaps(false);
        timeoutExemptButton.setTextSize(14);
        flattenButton(timeoutExemptButton);
        timeoutExemptButton.setMinHeight(dp(52));
        timeoutExemptButton.setOnClickListener(v -> showForcePackagesDialog(true));
        focusPanel.addView(timeoutExemptButton, matchWrap(dp(4)));
        addSettingSummary(focusPanel, "名单内应用不受本模块的最大显示时间限制，仍按系统原有规则显示。");

        addCollapsibleSection(root, "显示宽度与时长", focusPanel);

        manualWidthSwitch.setChecked(pendingManual);
        widthSeekBar.setProgress(pendingWidthDp - MIN_WIDTH_DP);
        widthValue.setText(pendingWidthDp + " dp");
        islandCompatSwitch.setChecked(pendingIslandCompat);
        updateModeButtons();
        updateWidthControls();
        updateForcePackagesButton();
        updateTimeoutExemptButton();
        updateModeSpecificControls();
        updateFocusDividerControls();
    }

    private void buildMediaSection(LinearLayout root) {
        LinearLayout mediaPanel = panel();
        mediaFocusSwitch = createSwitch("启用媒体焦点通知（实验性）");
        mediaPanel.addView(mediaFocusSwitch, matchWrap(dp(4)));
        addSettingSummary(mediaPanel, "在状态栏显示当前媒体。关闭后保留下方配置；实际显示和横幅兼容性因 ROM 而异。");
        addSettingSubheading(mediaPanel, "显示内容");
        mediaBriefDisplaySwitch = createSwitch("媒体焦点简短显示");
        mediaPanel.addView(mediaBriefDisplaySwitch, matchWrap(dp(4)));
        mediaBriefSummary = addSettingSummary(mediaPanel, "");
        mediaBriefFieldsContainer = new LinearLayout(this);
        mediaBriefFieldsContainer.setOrientation(LinearLayout.VERTICAL);
        mediaBriefFieldsContainer.setPadding(0, dp(6), 0, dp(6));
        mediaPanel.addView(mediaBriefFieldsContainer, matchWrap(dp(8)));
        rebuildMediaBriefFieldRows();
        mediaFieldDragHandler = new MediaFieldDragHandler();
        mediaBriefFieldsContainer.setOnTouchListener(mediaFieldDragHandler);
        addSettingSubheading(mediaPanel, "点击与流转");
        mediaClickSummary = addSettingSummary(mediaPanel, "");

        mediaFocusClickField = choiceButton("点击媒体焦点通知",
                new String[]{"展开媒体横幅", "直接展开流转界面"},
                pendingMediaFocusCastDirect ? 1 : 0,
                position -> selectMediaFocusClick(position == 1));
        mediaPanel.addView(mediaFocusClickField, matchWrap(dp(4)));
        addSettingDivider(mediaPanel);

        mediaFocusCastPickerField = choiceButton("无缝流转入口",
                new String[]{"小米妙播", "安卓原生"},
                pendingMediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY ? 0 : 1,
                position -> selectMediaFocusCastPicker(position == 0
                        ? FocusRestoreSettings.CAST_PICKER_MIPLAY
                        : FocusRestoreSettings.CAST_PICKER_NATIVE));
        mediaPanel.addView(mediaFocusCastPickerField, matchWrap(dp(4)));
        addSettingSummary(mediaPanel, "适用于直接展开流转及媒体横幅内的流转入口；妙播不可用时回退安卓原生。");
        addCollapsibleSection(root, "媒体焦点（实验性）", mediaPanel);
    }

    private void buildFocusDividerControls(LinearLayout panel) {
        focusDividerStyleField = choiceButton("分隔线样式", new String[]{"竖线 │", "圆点 ·", "斜线 /", "短横线 −"},
                pendingFocusDividerStyle, position -> {
                    if (pendingFocusDividerStyle == position) return;
                    pendingFocusDividerStyle = position;
                    markPending();
                });
        panel.addView(focusDividerStyleField, matchWrap(dp(4)));
        float nativeStart = FocusSystemDimensions.dimensionDp(this,
                "status_bar_notification_padding_end", 4f, pendingHookMode);
        float nativeEnd = FocusSystemDimensions.dimensionDp(this,
                "focused_notif_view_padding_start", 6f, pendingHookMode);
        float nativeWidth = FocusSystemDimensions.dimensionDp(this,
                "line_width", 1.3799744f, pendingHookMode);
        addSettingDivider(panel);
        focusDividerStartSeekBar = appearanceSlider(panel, "分隔线前间距（时间侧）", -24, 24,
                pendingFocusDividerStartDp, value -> pendingFocusDividerStartDp = value,
                FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP,
                FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_START_DP, nativeStart);
        addSettingDivider(panel);
        focusDividerEndSeekBar = appearanceSlider(panel, "分隔线后间距（焦点侧）", -24, 24,
                pendingFocusDividerEndDp, value -> pendingFocusDividerEndDp = value,
                FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP,
                FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_END_DP, nativeEnd);
        addSettingDivider(panel);
        focusDividerWidthSeekBar = appearanceSlider(panel, "分隔线粗细", 1, 4,
                pendingFocusDividerWidthDp, value -> pendingFocusDividerWidthDp = value, 0, 0, nativeWidth);
        panel.addView(text("负间距允许重叠；点击下方文字恢复默认或跟随系统。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(4)));
    }

    private SeekBar appearanceSlider(LinearLayout panel, String label, int min, int max, int initial,
            IntConsumer update, int automatic, int defaultValue, float systemDp) {
        LinearLayout row = valueRow(label, "");
        TextView valueLabel = (TextView) row.getChildAt(1);
        panel.addView(row, matchWrap(dp(4)));
        SeekBar slider = new SeekBar(this);
        styleSeekBar(slider);
        slider.setMax(max - min);
        slider.setContentDescription(label);
        IntConsumer apply = value -> {
            update.accept(value);
            float displayed = value == automatic ? systemDp : value;
            // 自动是独立状态；滑块只显示实际数值，定位时绝不把自动值写回设置。
            slider.setProgress(Math.max(0, Math.min(max - min, Math.round(displayed) - min)));
            setAppearanceValue(valueLabel, value, automatic, systemDp);
        };
        final int[] current = {initial};
        apply.accept(initial);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int position, boolean fromUser) {
                if (!fromUser) return;
                int value = min + position;
                current[0] = value;
                update.accept(value);
                setAppearanceValue(valueLabel, value, automatic, systemDp);
                refreshDefaultActions();
                markPending();
            }
            public void onStartTrackingTouch(SeekBar bar) {
                // 点在当前自动位置也可改为明确数值，无需先挪动一格。
                int value = min + bar.getProgress();
                current[0] = value;
                update.accept(value);
                setAppearanceValue(valueLabel, value, automatic, systemDp);
                refreshDefaultActions();
            }
            public void onStopTrackingTouch(SeekBar bar) { markPending(); }
        });
        panel.addView(slider, matchWrap(dp(2)));
        LinearLayout endpoints = rangeRow(min + " dp", max + " dp");
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        if (defaultValue != automatic) {
            actions.addView(defaultAction("默认", label, () -> {
                current[0] = defaultValue;
                apply.accept(defaultValue);
            }, () -> current[0] == defaultValue, () -> slider.isEnabled()));
        }
        actions.addView(defaultAction(defaultValue == automatic ? "跟随系统（默认）" : "跟随系统",
                label, () -> { current[0] = automatic; apply.accept(automatic); },
                () -> current[0] == automatic, () -> slider.isEnabled()));
        endpoints.addView(actions, 1);
        panel.addView(endpoints, matchWrap(0));
        return slider;
    }

    private void setAppearanceValue(TextView label, int value, int automatic, float systemDp) {
        if (value != automatic) { label.setText(value + " dp"); return; }
        String number = String.format(Locale.US, "%.2f", systemDp).replaceAll("\\.?0+$", "");
        label.setText(number + " dp");
    }

    private float systemDimensionDp(String name, float fallback) {
        // 来源：作者授权的 OS3/OS4 SystemUI，已核实资源名见 FocusIconStyler / OS3FocusDivider。
        // 普通设置进程读取已安装 SystemUI 的资源；不可读时显示已核实参考 ROM 值并记录降级。
        try {
            android.content.res.Resources resources = getPackageManager().getResourcesForApplication("com.android.systemui");
            int id = resources.getIdentifier(name, "dimen", "com.android.systemui");
            if (id != 0) return resources.getDimension(id) / resources.getDisplayMetrics().density;
            throw new IllegalStateException("missing SystemUI dimension: " + name);
        } catch (Exception failure) {
            if (!appearanceResourceFailureLogged) {
                appearanceResourceFailureLogged = true;
                android.util.Log.w(TAG, "settings appearance dimension unavailable; showing reference ROM defaults", failure);
            }
            return fallback;
        }
    }

    private void buildAdvancedPage(LinearLayout root) {
        buildPrimarySettingsSections(root);
        buildIconAndDividerSection(root);
        buildContentSection(root);
        buildRuleSection(root);
        buildInteractionSection(root);
        buildMediaSection(root);
        buildStatusBarSection(root);
        buildTouchSection(root);
        buildScrollCompatibilitySection(root);
        buildDebugSection(root);
        syncAdvancedControls();
    }

    private void buildIconAndDividerSection(LinearLayout root) {
        LinearLayout iconPanel = panel();
        addSettingSubheading(iconPanel, "图标来源");
        iconPanel.addView(text("焦点图标优先级（按住拖动排序）", 15, COLOR_TEXT_PRIMARY), matchWrap(dp(4)));
        focusIconOrderContainer = new LinearLayout(this);
        // 首尾换位按手指到行中心判定，无需预留半行高的大留白。
        focusIconOrderContainer.setPadding(0, dp(6), 0, dp(6));
        focusIconOrderContainer.setOrientation(LinearLayout.VERTICAL);
        iconPanel.addView(focusIconOrderContainer, matchWrap(dp(8)));
        rebuildFocusIconOrderRows();
        focusIconDragHandler = new SettingsSortRows(this, focusIconOrderContainer, this::moveFocusIcon);
        iconPanel.addView(text("以下两个开关仅处理通知小图标（smallIcon）。如果显示为白块，可降低通知小图标的优先级，或开启对应的跳过选项。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        autoFallbackSmallIconSwitch = createSwitch("自动跳过呈白块的通知小图标");
        iconPanel.addView(autoFallbackSmallIconSwitch, matchWrap(dp(4)));
        addSettingSummary(iconPanel, "通知小图标原图为纯白实心块，或反色后只剩实心轮廓时，按上方顺序尝试下一个可用图标。识别出的彩色图案由下方开关处理。");
        skipUnadaptedColorSmallIconSwitch = createSwitch("跳过未适配的彩色通知小图标");
        iconPanel.addView(skipUnadaptedColorSmallIconSwitch, matchWrap(dp(4)));
        addSettingSummary(iconPanel, "如果反色会让通知小图标丢失彩色图案，关闭时保留原色，开启时按上方顺序尝试下一个可用图标。");
        Button thresholdButton = actionButton("图标识别阈值", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        thresholdButton.setOnClickListener(view -> showAdaptiveSmallIconThresholds());
        adaptiveSmallIconThresholdsButton = thresholdButton;
        iconPanel.addView(thresholdButton, matchWrap(dp(4)));
        tintIslandIconSwitch = createSwitch("超级岛解析图标与通知小图标跟随状态栏反色");
        addSettingDivider(iconPanel);
        addSettingSubheading(iconPanel, "图标颜色");
        iconPanel.addView(tintIslandIconSwitch, matchWrap(dp(4)));
        iconPanel.addView(text("应用图标保留原色；焦点专用图标沿用通知浅深版本。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        addSettingDivider(iconPanel);
        tintDeviceIconSwitch = createSwitch("设备通知图标跟随状态栏反色");
        iconPanel.addView(tintDeviceIconSwitch, matchWrap(dp(4)));
        addSettingSummary(iconPanel, "仅影响设备通知图标；关闭保留原色，不参与上方图标排序。");
        addSettingSubheading(iconPanel, "图标尺寸与间距");
        focusIconSizeSeekBar = appearanceSlider(iconPanel, "焦点图标尺寸", 1, 32,
                pendingFocusIconSizeDp, value -> pendingFocusIconSizeDp = value, 0,
                FocusRestoreSettings.DEFAULT_FOCUS_ICON_SIZE_DP,
                systemDimensionDp("focused_notif_icon_size", 16f));
        addSettingDivider(iconPanel);
        focusIconTextGapSeekBar = appearanceSlider(iconPanel, "图标与文字间距", 0, 24,
                pendingFocusIconTextGapDp, value -> pendingFocusIconTextGapDp = value,
                FocusRestoreSettings.DEFAULT_FOCUS_ICON_TEXT_GAP_DP,
                FocusRestoreSettings.DEFAULT_FOCUS_ICON_TEXT_GAP_DP,
                FocusSystemDimensions.iconTextGapDp(this, pendingHookMode));
        addSettingSubheading(iconPanel, "焦点分隔线");
        showFocusDividerSwitch = createSwitch("显示焦点分隔线");
        iconPanel.addView(showFocusDividerSwitch, matchWrap(dp(4)));
        dividerSummary = addSettingSummary(iconPanel, "");
        focusDividerOptionsPanel = new LinearLayout(this);
        focusDividerOptionsPanel.setOrientation(LinearLayout.VERTICAL);
        buildFocusDividerControls(focusDividerOptionsPanel);
        iconPanel.addView(focusDividerOptionsPanel, matchWrap(dp(8)));
        addCollapsibleSection(root, "图标与分隔线", iconPanel);
    }

    private void buildContentSection(LinearLayout root) {
        LinearLayout contentPanel = panel();
        islandTextModeField = choiceButton("焦点内容模式", new String[]{"展开全文本解析", "药丸左右拼接"},
                pendingIslandTextMode, this::selectIslandTextMode);
        contentPanel.addView(islandTextModeField, matchWrap(dp(4)));
        contentModeSummary = addSettingSummary(contentPanel, "");
        addSettingDivider(contentPanel);
        islandRichTextSwitch = createSwitch("渲染彩色字体（<font color>）");
        contentPanel.addView(islandRichTextSwitch, matchWrap(dp(4)));
        addSettingSummary(contentPanel, "按文本里的 <font color='#RRGGBB'> 标记显示对应颜色；关闭后保留原始标记文本。");
        addSettingDivider(contentPanel);
        contentPanel.addView(text("普通内容连接符", 15, COLOR_TEXT_PRIMARY), matchWrap(dp(4)));
        generalSeparatorInput = input("默认：·，允许留空");
        generalSeparatorInput.setText(pendingGeneralSeparator);
        contentPanel.addView(generalSeparatorInput, matchWrap(dp(4)));
        addSettingSummary(contentPanel, "用于模块拼接普通文字片段；允许留空，不改写通知自带的文本布局。");
        addSettingDivider(contentPanel);
        contentPanel.addView(text("左右区域连接符", 15, COLOR_TEXT_PRIMARY), matchWrap(dp(4)));
        sideSeparatorInput = input("默认：·，允许留空");
        sideSeparatorInput.setText(pendingSideSeparator);
        contentPanel.addView(sideSeparatorInput, matchWrap(dp(4)));
        addSettingSummary(contentPanel, "用于超级岛左、右区域文字之间的拼接，允许留空。");
        addCollapsibleSection(root, "内容解析与拼接", contentPanel);
    }

    private void buildRuleSection(LinearLayout root) {
        LinearLayout rulePanel = panel();
        ruleSectionSummary = text("以下入口仅在开启主页“转换超级岛内容为焦点通知”后可用。",
                14, COLOR_TEXT_SECONDARY);
        rulePanel.addView(ruleSectionSummary, matchWrap(dp(8)));
        Button manager = actionButton("查看和编辑已保存规则", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        TextView ruleStatus = text("", 13, COLOR_TEXT_SECONDARY);
        Button projection = actionButton("允许 SystemUI 读取应用范围和所选字段路径", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        rulePanel.addView(manager, matchWrap(dp(8)));
        rulePanel.addView(ruleStatus, matchWrap(dp(8)));
        rulePanel.addView(projection, matchWrap(dp(8)));
        Button startCapture = actionButton("开启最近记录", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        TextView captureStatus = text("", 13, COLOR_TEXT_SECONDARY);
        Button recentCapture = actionButton("从最近记录新增或更新规则", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        Button endCapture = actionButton("结束并清空最近记录", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        for (View control : new View[] {startCapture, captureStatus, recentCapture, endCapture}) {
            rulePanel.addView(control, matchWrap(dp(8)));
        }
        addSettingDivider(rulePanel);
        addSettingSubheading(rulePanel, "规则包迁移");
        rulePanel.addView(text("导入会先预览新增规则，同类型规则可逐条选择替换。导出默认清除示例文字。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        Button importPack = actionButton("导入规则", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        Button exportPack = actionButton("导出规则包", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        TextView packStatus = text("", 13, COLOR_TEXT_SECONDARY);
        Button cancelPack = actionButton("取消规则包操作", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        for (View control : new View[] {importPack, exportPack, packStatus, cancelPack}) {
            rulePanel.addView(control, matchWrap(dp(8)));
        }
        addCollapsibleSection(root, "自定义规则", rulePanel);
        rulePackUi.bind(importPack, exportPack, cancelPack, packStatus);
        ruleImportUi.bind(ruleStatus, projection, manager, () -> {
            if (!islandCaptureUi.openRecent()) showFeedback("请先开启最近记录并等待捕获通知。");
        });
        islandCaptureUi.bind(startCapture, endCapture, captureStatus, recentCapture);
        ruleSectionPanel = rulePanel;
        searchTargets.put("rules", manager);
        searchTargets.put("ruleCapture", startCapture);
        searchTargets.put("ruleImport", importPack);
        searchTargets.put("ruleExport", exportPack);
    }

    private void buildInteractionSection(LinearLayout root) {
        LinearLayout interactionPanel = panel();
        addSettingSubheading(interactionPanel, "短按");
        independentFocusBannerSwitch = createSwitch("点击焦点通知展开横幅（实验性）");
        interactionPanel.addView(independentFocusBannerSwitch, matchWrap(dp(4)));
        interactionPanel.addView(text(
                "点击外侧收起横幅。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        addSettingDivider(interactionPanel);

        bannerBackgroundField = choiceButton("通知横幅背景",
                new String[]{"统一使用纯色背景", "使用普通通知背景"},
                pendingSpecialBannerNormalBackground ? 0 : 1,
                position -> selectBannerBackground(position == 0));
        interactionPanel.addView(bannerBackgroundField, matchWrap(dp(4)));
        addSettingSummary(interactionPanel, "需开启上方“点击展开横幅”。媒体使用封面背景，点击方式见“媒体焦点”。");
        advancedMaterialSwitch = createSwitch("高级材质接入（实验性）");
        interactionPanel.addView(advancedMaterialSwitch, matchWrap(dp(4)));
        addSettingSummary(interactionPanel, "默认关闭。仅在选择“使用普通通知背景”后生效，尝试跟随系统模糊或玻璃材质；关闭或系统不支持时保留原背景。玻璃边缘效果仍待验证。");
        addSettingSubheading(interactionPanel, "长按");
        // 长按直接走通知列表点击，不能归入短按横幅子项或旧点击互斥链。
        longPressNotificationRowClickSwitch = createSwitch("长按焦点通知模拟通知列表点击（实验性）");
        interactionPanel.addView(longPressNotificationRowClickSwitch, matchWrap(dp(4)));
        interactionPanel.addView(text(
                "长按直接打开通知，独立于短按。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(4)));
        LinearLayout longPressRow = valueRow("长按时间", String.format(Locale.US,
                "%.1f 秒", pendingLongPressSeconds));
        longPressSecondsLabel = (TextView) longPressRow.getChildAt(0);
        longPressSecondsValue = (TextView) longPressRow.getChildAt(1);
        interactionPanel.addView(longPressRow, matchWrap(dp(4)));
        longPressSecondsSeekBar = new SeekBar(this);
        styleSeekBar(longPressSecondsSeekBar);
        // 与宽度限制共用控件样式；每格 0.1 秒，端点严格对应 0.2 和 10 秒。
        longPressSecondsSeekBar.setMax(98);
        longPressSecondsSeekBar.setProgress(Math.round(pendingLongPressSeconds * 10f) - 2);
        longPressSecondsSeekBar.setContentDescription("长按时间");
        interactionPanel.addView(longPressSecondsSeekBar, matchWrap(dp(2)));
        addDefaultRange(interactionPanel, "0.2 秒", "10 秒", "长按时间", () -> {
            pendingLongPressSeconds = FocusRestoreSettings.DEFAULT_LONG_PRESS_SECONDS;
            longPressSecondsSeekBar.setProgress(Math.round(pendingLongPressSeconds * 10f) - 2);
            longPressSecondsValue.setText(String.format(Locale.US, "%.1f 秒", pendingLongPressSeconds));
        }, () -> pendingLongPressSeconds == FocusRestoreSettings.DEFAULT_LONG_PRESS_SECONDS, () -> pendingLongPressNotificationRowClick);
        addSettingSubheading(interactionPanel, "左右滑动");
        focusSwipeEnabledSwitch = createSwitch("左右滑动切换和收起焦点通知（实验性）");
        interactionPanel.addView(focusSwipeEnabledSwitch, matchWrap(dp(4)));
        adaptiveFocusWidthSwitch = createSwitch("空间不足时仅显示焦点图标（OS4，实验性）");
        interactionPanel.addView(adaptiveFocusWidthSwitch, matchWrap(dp(4)));
        interactionPanel.addView(text(
                "左右滑动切换；空白位置收起，再滑可恢复。通知仍保留。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        addSettingSubheading(interactionPanel, "旧版点击兼容");
        legacyClickSummary = addSettingSummary(interactionPanel, "");
        allowFocusClickSwitch = createSwitch("旧版：打开通知内容（实验性）");
        notificationRowClickFallbackSwitch = createSwitch(
                "直接打开失败时模拟通知列表点击（实验性）");
        interactionPanel.addView(allowFocusClickSwitch, matchWrap(dp(4)));
        addSettingSummary(interactionPanel, "需先关闭“点击展开横幅”；不影响独立的长按功能。");
        addSettingDivider(interactionPanel);
        interactionPanel.addView(notificationRowClickFallbackSwitch, matchWrap(0));
        addSettingSummary(interactionPanel, "仅用于旧版直接打开的失败兜底，需同时开启上方“旧版：打开通知内容”。");
        addCollapsibleSection(root, "点击与手势", interactionPanel);
    }

    private void buildStatusBarSection(LinearLayout root) {
        LinearLayout timePanel = panel();
        hideNotificationIconsSwitch = createSwitch("隐藏其他通知图标（HyperOS 4）");
        timePanel.addView(hideNotificationIconsSwitch, matchWrap(dp(4)));
        addSettingSummary(timePanel, "仅在 HyperOS 4 焦点显示期间隐藏其他通知图标；焦点收起后恢复。");
        addSettingSubheading(timePanel, "隐藏状态栏时间");
        addSettingSummary(timePanel, "以下三项独立控制对应焦点显示期间的时钟；隐藏时同步隐藏时间旁的分隔线，焦点收起后恢复。");
        hideTimeNormalSwitch = createSwitch("普通焦点隐藏时间");
        hideTimeMediaSwitch = createSwitch("媒体焦点隐藏时间");
        hideTimeDeviceSwitch = createSwitch("设备通知隐藏时间");
        timePanel.addView(hideTimeNormalSwitch, matchWrap(dp(4)));
        addSettingDivider(timePanel);
        timePanel.addView(hideTimeMediaSwitch, matchWrap(dp(4)));
        addSettingDivider(timePanel);
        timePanel.addView(hideTimeDeviceSwitch, matchWrap(0));
        addCollapsibleSection(root, "状态栏显示", timePanel);
    }

    private void buildTouchSection(LinearLayout root) {
        LinearLayout touchPanel = panel();
        customTouchWidthSwitch = createSwitch("自定义焦点触控范围");
        touchPanel.addView(customTouchWidthSwitch, matchWrap(dp(4)));
        touchPanel.addView(text("关闭时使用实际显示区域；开启后扩展操作范围，不改变显示宽度。",
                13, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        touchWidthOptionsPanel = new LinearLayout(this);
        touchWidthOptionsPanel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout touchPortraitRow = valueRow("竖屏触控宽度", pendingTouchWidthDp + " dp");
        touchWidthValue = (TextView) touchPortraitRow.getChildAt(1);
        touchWidthOptionsPanel.addView(touchPortraitRow, matchWrap(0));
        touchWidthSeekBar = new SeekBar(this);
        styleSeekBar(touchWidthSeekBar);
        touchWidthSeekBar.setMax(MAX_WIDTH_DP - MIN_WIDTH_DP);
        touchWidthSeekBar.setProgress(pendingTouchWidthDp - MIN_WIDTH_DP);
        touchWidthSeekBar.setContentDescription("竖屏触控宽度");
        touchWidthOptionsPanel.addView(touchWidthSeekBar, matchWrap(dp(2)));
        addDefaultRange(touchWidthOptionsPanel, "80 dp", "400 dp", "竖屏触控宽度", () -> {
            pendingTouchWidthDp = FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_DP;
            touchWidthSeekBar.setProgress(pendingTouchWidthDp - MIN_WIDTH_DP);
            touchWidthValue.setText(pendingTouchWidthDp + " dp");
        }, () -> pendingTouchWidthDp == FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_DP, () -> pendingCustomTouchWidth);
        addSettingDivider(touchWidthOptionsPanel);
        LinearLayout touchLandscapeRow = valueRow("横屏触控宽度", pendingTouchWidthLandscapeDp + " dp");
        touchWidthLandscapeValue = (TextView) touchLandscapeRow.getChildAt(1);
        touchWidthOptionsPanel.addView(touchLandscapeRow, matchWrap(0));
        touchWidthLandscapeSeekBar = new SeekBar(this);
        styleSeekBar(touchWidthLandscapeSeekBar);
        touchWidthLandscapeSeekBar.setMax(MAX_LANDSCAPE_WIDTH_DP - MIN_WIDTH_DP);
        touchWidthLandscapeSeekBar.setProgress(pendingTouchWidthLandscapeDp - MIN_WIDTH_DP);
        touchWidthLandscapeSeekBar.setContentDescription("横屏触控宽度");
        touchWidthOptionsPanel.addView(touchWidthLandscapeSeekBar, matchWrap(dp(2)));
        addDefaultRange(touchWidthOptionsPanel, "80 dp", "1600 dp", "横屏触控宽度", () -> {
            pendingTouchWidthLandscapeDp = FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP;
            touchWidthLandscapeSeekBar.setProgress(pendingTouchWidthLandscapeDp - MIN_WIDTH_DP);
            touchWidthLandscapeValue.setText(pendingTouchWidthLandscapeDp + " dp");
        }, () -> pendingTouchWidthLandscapeDp == FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP, () -> pendingCustomTouchWidth);
        touchPanel.addView(touchWidthOptionsPanel, matchWrap(0));
        addCollapsibleSection(root, "触控范围", touchPanel);
        customTouchWidthSwitch.setChecked(pendingCustomTouchWidth);
        updateTouchWidthControls();
    }

    private void buildScrollCompatibilitySection(LinearLayout root) {
        LinearLayout delayPanel = panel();
        addSettingSubheading(delayPanel, "文字滚动");
        marqueeUpdateOptimizationSwitch = createSwitch("优化通知刷新时的滚动");
        delayPanel.addView(marqueeUpdateOptimizationSwitch, matchWrap(dp(4)));
        addSettingSummary(delayPanel, "默认开启。刷新同一条通知时尽量保持滚动。关闭后使用 0.67.0 的滚动刷新方式。");
        addSettingDivider(delayPanel);
        marqueeBounceSwitch = createSwitch("启用往返滚动");
        compatRetrySwitch = createSwitch("兼容重试模式（OS3）");
        delayPanel.addView(marqueeBounceSwitch, matchWrap(dp(4)));
        addSettingSummary(delayPanel, "开启后文字在两端之间往返滚动；启动延迟用于控制开始滚动前的等待时间。");
        addSettingDivider(delayPanel);
        LinearLayout delayRow = valueRow("滚动启动延迟", "0.2 秒");
        delayValue = (TextView) delayRow.getChildAt(1);
        delayPanel.addView(delayRow, matchWrap(0));
        delaySeekBar = new SeekBar(this);
        styleSeekBar(delaySeekBar);
        delaySeekBar.setMax(50);
        delaySeekBar.setContentDescription("滚动启动延迟");
        delayPanel.addView(delaySeekBar, matchWrap(dp(2)));
        addDefaultRange(delayPanel, "0 秒", "5 秒", "滚动启动延迟", () -> {
            pendingDelayMs = DEFAULT_MARQUEE_DELAY_MS;
            delaySeekBar.setProgress(pendingDelayMs / 100);
            delayValue.setText(String.format(Locale.US, "%.1f 秒", pendingDelayMs / 1000f));
        }, () -> pendingDelayMs == DEFAULT_MARQUEE_DELAY_MS, () -> true);
        addSettingSubheading(delayPanel, "兼容处理");
        delayPanel.addView(compatRetrySwitch, matchWrap(dp(4)));
        addSettingSummary(delayPanel, "仅适用于 OS3，默认关闭。文字滚动启动后立即停止时，可尝试开启一次额外重试。");
        addSettingDivider(delayPanel);
        interceptElementAnimationSwitch = createSwitch("拦截应用退出/点击时的元素动画（OS3）");
        delayPanel.addView(interceptElementAnimationSwitch, matchWrap(dp(4)));
        addSettingSummary(delayPanel, "仅适用于 OS3，默认开启。拦截应用与焦点图标之间的元素转场；关闭后恢复系统判断。仍可能出现图标残留。");
        addCollapsibleSection(root, "滚动与兼容", delayPanel);
    }

    private void syncAdvancedControls() {
        hideNotificationIconsSwitch.setChecked(pendingHideNotificationIcons);
        showFocusDividerSwitch.setChecked(pendingShowFocusDivider);
        mediaFocusSwitch.setChecked(pendingMediaFocusEnabled);
        islandRichTextSwitch.setChecked(pendingIslandRichText);
        syncIslandTextModeField();
        tintIslandIconSwitch.setChecked(pendingTintIslandIcon);
        autoFallbackSmallIconSwitch.setChecked(pendingAutoFallbackSmallIcon);
        skipUnadaptedColorSmallIconSwitch.setChecked(pendingSkipUnadaptedColorSmallIcon);
        tintDeviceIconSwitch.setChecked(pendingTintDeviceIcon);
        allowFocusClickSwitch.setChecked(pendingAllowFocusClick);
        notificationRowClickFallbackSwitch.setChecked(pendingNotificationRowClickFallback);
        independentFocusBannerSwitch.setChecked(pendingIndependentFocusBanner);
        advancedMaterialSwitch.setChecked(pendingAdvancedMaterialEnabled);
        longPressNotificationRowClickSwitch.setChecked(pendingLongPressNotificationRowClick);
        focusSwipeEnabledSwitch.setChecked(pendingFocusSwipeEnabled);
        adaptiveFocusWidthSwitch.setChecked(pendingAdaptiveFocusWidth);
        syncBannerBackgroundField();
        syncMediaFocusClickField();
        syncMediaFocusCastPickerField();
        hideTimeNormalSwitch.setChecked(pendingHideTimeNormal);
        hideTimeMediaSwitch.setChecked(pendingHideTimeMedia);
        hideTimeDeviceSwitch.setChecked(pendingHideTimeDevice);
        mediaBriefDisplaySwitch.setChecked(pendingMediaBriefDisplay);
        interceptElementAnimationSwitch.setChecked(pendingInterceptElementAnimation);
        updateMediaBriefControls();
        marqueeBounceSwitch.setChecked(pendingMarqueeBounce);
        marqueeUpdateOptimizationSwitch.setChecked(pendingMarqueeUpdateOptimization);
        compatRetrySwitch.setChecked(pendingCompatRetry);
        delaySeekBar.setProgress(pendingDelayMs / 100);
        delayValue.setText(String.format(Locale.US, "%.1f 秒", pendingDelayMs / 1000f));
        updateModeSpecificControls();
        updateFocusDividerControls();
        installSettingsListeners();
        refreshDefaultActions();
    }

    private void buildDebugSection(LinearLayout root) {
        if (BuildConfig.DEBUG) {
            LinearLayout debugPanel = panel();
            disableIslandPropertySwitch = createSwitch("覆盖 feature.island.debug");
            disableIslandFeatureCacheSwitch = createSwitch("禁用 FEATURE_DYNAMIC_ISLAND");
            debugPanel.addView(disableIslandPropertySwitch, matchWrap(dp(4)));
            addSettingDivider(debugPanel);
            debugPanel.addView(disableIslandFeatureCacheSwitch, matchWrap(0));
            addCollapsibleSection(root, "内部兼容开关", debugPanel);
            disableIslandPropertySwitch.setChecked(pendingDisableIslandProperty);
            disableIslandFeatureCacheSwitch.setChecked(pendingDisableIslandFeatureCache);
        }
    }

    /** The 关于 page: app information, links and licence, kept off the settings and advanced pages. */
    private void buildAboutSections(LinearLayout root) {
        root.addView(sectionHeader("关于"), matchWrap(dp(8)));
        LinearLayout aboutPanel = panel();
        TextView about = text("FocusRestore\n\n用于 HyperOS 3/4 的实验性 LSPosed 模块，尝试恢复 HyperOS 2 的焦点通知状态栏显示路径。\n\n本模块通过 LSPosed Hook 介入系统界面，存在 ROM 版本差异、系统崩溃、状态栏显示异常、功能失效、数据丢失或其他不可控风险。使用前请自行备份，并自行承担使用风险。\n\n作者：ImKani", 15, COLOR_TEXT_PRIMARY);
        aboutPanel.addView(about, matchWrap(dp(8)));
        aboutPanel.addView(text("当前版本：v" + BuildConfig.VERSION_NAME, 14, COLOR_TEXT_SECONDARY), matchWrap(0));
        root.addView(aboutPanel, matchWrap(dp(12)));

        root.addView(sectionHeader("桌面图标"), matchWrap(dp(8)));
        LinearLayout launcherPanel = panel();
        showDesktopIconSwitch = createSwitch("显示桌面图标");
        showDesktopIconSwitch.setChecked(pendingShowDesktopIcon);
        showDesktopIconSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingShowDesktopIcon = checked;
            markPending();
        });
        launcherPanel.addView(showDesktopIconSwitch, matchWrap(dp(4)));
        addSettingSummary(launcherPanel, "开启后可从桌面打开 FocusRestore 设置；关闭后仍可从 LSPosed 进入。");
        addSettingDivider(launcherPanel);
        useLegacyLogoSwitch = createSwitch("使用旧版 Logo");
        useLegacyLogoSwitch.setChecked(pendingUseLegacyLogo);
        useLegacyLogoSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingUseLegacyLogo = checked;
            markPending();
        });
        launcherPanel.addView(useLegacyLogoSwitch, matchWrap(dp(4)));
        addSettingSummary(launcherPanel, "仅影响桌面图标；关闭时使用当前 Logo。需先开启桌面图标。");
        root.addView(launcherPanel, matchWrap(dp(12)));

        root.addView(sectionHeader("配置文件"), matchWrap(dp(8)));
        LinearLayout backupPanel = panel();
        backupPanel.addView(text("导出用户设置和可移植规则为 ZIP（含规则示例文本）。导入 ZIP 会整库替换，规则无需逐条选择。",
                14, COLOR_TEXT_SECONDARY), matchWrap(dp(8)));
        exportSettingsButton = actionButton("导出配置压缩包", COLOR_PRIMARY, Color.WHITE);
        exportSettingsButton.setOnClickListener(v -> chooseBackupDocument(false));
        backupPanel.addView(exportSettingsButton, matchWrap(dp(8)));
        importSettingsButton = actionButton("导入配置压缩包", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        importSettingsButton.setOnClickListener(v -> chooseBackupDocument(true));
        backupPanel.addView(importSettingsButton, matchWrap(dp(8)));
        backupStatus = text(backupStatusText, 13, COLOR_TEXT_SECONDARY);
        backupPanel.addView(backupStatus, matchWrap(dp(8)));
        cancelBackupButton = actionButton("取消文件操作", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        cancelBackupButton.setOnClickListener(v -> {
            boolean importing = backupImporting;
            cancelBackupIo();
            finishBackup(importing ? "导入已取消，当前设置未修改。" : "导出已取消，文件可能不完整。", true);
        });
        backupPanel.addView(cancelBackupButton, matchWrap(0));
        root.addView(backupPanel, matchWrap(dp(12)));
        updateBackupControls();

        root.addView(sectionHeader("链接"), matchWrap(dp(8)));
        LinearLayout links = panel();
        Button github = actionButton("打开 GitHub", COLOR_PRIMARY, Color.WHITE);
        github.setOnClickListener(v -> openExternalLink("https://github.com/ImKani/FocusRestore"));
        links.addView(github, matchWrap(dp(8)));
        Button coolapk = actionButton("酷安主页", COLOR_SURFACE_HIGH, COLOR_PRIMARY);
        coolapk.setOnClickListener(v -> openExternalLink("https://www.coolapk.com/u/1205658"));
        links.addView(coolapk, matchWrap(0));
        root.addView(links, matchWrap(dp(12)));

        root.addView(sectionHeader("许可证"), matchWrap(dp(8)));
        LinearLayout license = panel();
        license.addView(text("GNU General Public License v3.0 only（GPL-3.0-only）", 15, COLOR_TEXT_SECONDARY), matchWrap(0));
        root.addView(license, matchWrap(dp(12)));
    }

    private void chooseBackupDocument(boolean importing) {
        if (backupBusy || destroyed) return;
        backupBusy = true;
        restoreToken = null;
        backupImporting = importing;
        backupRequestCode = importing ? REQUEST_IMPORT_SETTINGS : REQUEST_EXPORT_SETTINGS;
        backupStatusText = importing ? "请选择要导入的备份压缩包。" : "请选择备份压缩包保存位置。";
        updateBackupControls();
        Intent intent = new Intent(importing ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (importing) {
            // 文档提供方可能把 ZIP 标为压缩包或二进制；格式由完整校验决定，不依赖 MIME。
            intent.setType("*/*");
        } else {
            intent.setType("application/zip");
            intent.putExtra(Intent.EXTRA_TITLE, SettingsArchiveCodec.defaultFileName(System.currentTimeMillis()));
        }
        try {
            startActivityForResult(intent, backupRequestCode);
        } catch (RuntimeException failure) {
            android.util.Log.e(TAG, "backup document picker unavailable", failure);
            finishBackup("无法打开系统文件选择器，请检查可用的文档应用。", true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        if (requestCode == IslandRulePackUi.REQUEST_IMPORT || requestCode == IslandRulePackUi.REQUEST_EXPORT) {
            rulePackUi.onDocumentResult(requestCode, resultCode, result);
            return;
        }
        if (requestCode != REQUEST_IMPORT_SETTINGS && requestCode != REQUEST_EXPORT_SETTINGS) return;
        if (destroyed || requestCode != backupRequestCode) return;
        backupRequestCode = 0;
        if (resultCode != RESULT_OK) {
            finishBackup("已取消文件选择，当前设置未修改。", false);
            return;
        }
        Uri uri = result == null ? null : result.getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            finishBackup("文件选择器没有返回可用的文档。", true);
            return;
        }
        backupImporting = requestCode == REQUEST_IMPORT_SETTINGS;
        captureCurrentInputs();
        // 主线程只固定不可变快照；编码、打开文档和读写都交给独立 IO 队列。
        FocusRestoreSettings exported = backupImporting ? null : pendingSettings().build();
        startBackupIo(uri, exported);
    }

    private void startBackupIo(Uri uri, FocusRestoreSettings exported) {
        final long operation = ++backupOperation;
        final boolean importing = backupImporting;
        final CancellationSignal cancellation = new CancellationSignal();
        backupCancellation = cancellation;
        backupStatusText = importing ? "正在读取并校验备份压缩包…" : "正在导出备份压缩包…";
        updateBackupControls();
        backupTimeout = () -> {
            if (!backupIsCurrent(operation)) return;
            cancelBackupIo();
            finishBackup(importing ? "读取备份超时，当前设置和规则未修改。" : "导出备份超时，文件可能不完整。", true);
        };
        backupHandler.postDelayed(backupTimeout, BACKUP_IO_TIMEOUT_MS);
        ContentResolver resolver = getApplicationContext().getContentResolver();
        backupFuture = backupExecutor.submit(() -> {
            try {
                if (importing) {
                    SettingsArchiveCodec.Decoded decoded = readBackupDocument(resolver, uri, cancellation, operation);
                    final IslandRuleRepository.PendingReplacement replacement = decoded.rules == null ? null
                            : IslandRuleImportUi.repository(getApplicationContext()).prepareReplaceAll(
                                    new ByteArrayInputStream(decoded.rules), IslandRuleImportUi.environment(getApplicationContext()));
                    runOnUiThread(() -> {
                        if (!backupIsCurrent(operation)) {
                            closeArchiveRules(replacement);
                            return;
                        }
                        clearBackupTimeout();
                        importCandidate = decoded.settings;
                        importRules = replacement;
                        backupStatusText = replacement != null
                                ? "配置与规则校验通过，等待确认替换。"
                                : "配置校验通过，等待确认覆盖。";
                        updateBackupControls();
                        if (backupUiResumed) confirmSettingsImport();
                    });
                } else {
                    byte[] rules = exportRulePackForBackup();
                    byte[] encoded = SettingsArchiveCodec.encode(exported, rules);
                    writeBackupDocument(resolver, uri, cancellation, operation, encoded);
                    runOnUiThread(() -> {
                        if (backupIsCurrent(operation)) finishBackup("备份压缩包已导出。", true);
                    });
                }
            } catch (IOException | RuntimeException failure) {
                if (Thread.currentThread().isInterrupted() || cancellation.isCanceled()) return;
                android.util.Log.e(TAG, importing ? "backup import read/validate failed" : "backup export write failed", failure);
                String reason = failure instanceof SettingsBackupCodec.InvalidBackupException
                        ? failure.getMessage() : archiveFailure(failure, "无法访问文档或读写失败");
                runOnUiThread(() -> {
                    if (!backupIsCurrent(operation)) return;
                    finishBackup(importing ? "导入失败：" + reason + "。当前设置和规则未修改。"
                            : "导出失败：" + reason + "，文件可能不完整。", true);
                });
            }
        });
    }

    private SettingsArchiveCodec.Decoded readBackupDocument(ContentResolver resolver, Uri uri,
            CancellationSignal cancellation, long operation) throws IOException {
        ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r", cancellation);
        if (descriptor == null) throw new IOException("document provider returned no read descriptor");
        InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
        try (InputStream owned = input) {
            registerBackupStream(input, operation);
            return SettingsArchiveCodec.decode(input);
        } finally {
            releaseBackupStream(input);
        }
    }

    private void writeBackupDocument(ContentResolver resolver, Uri uri, CancellationSignal cancellation,
            long operation, byte[] encoded) throws IOException {
        ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "wt", cancellation);
        if (descriptor == null) throw new IOException("document provider returned no write descriptor");
        OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
        try (OutputStream owned = output) {
            registerBackupStream(output, operation);
            for (int offset = 0; offset < encoded.length; offset += 8192) {
                if (Thread.currentThread().isInterrupted() || !backupIsCurrent(operation)) {
                    throw new java.io.InterruptedIOException("backup export cancelled");
                }
                output.write(encoded, offset, Math.min(8192, encoded.length - offset));
            }
            output.flush();
        } finally {
            releaseBackupStream(output);
        }
    }

    private void registerBackupStream(Closeable stream, long operation) throws IOException {
        synchronized (backupStreamLock) {
            if (destroyed || operation != backupOperation || Thread.currentThread().isInterrupted()) {
                throw new java.io.InterruptedIOException("backup operation expired");
            }
            backupStream = stream;
        }
    }

    private void releaseBackupStream(Closeable stream) {
        synchronized (backupStreamLock) {
            if (backupStream == stream) backupStream = null;
        }
    }

    private boolean backupIsCurrent(long operation) {
        return !destroyed && operation == backupOperation;
    }

    private void clearBackupTimeout() {
        if (backupTimeout != null) backupHandler.removeCallbacks(backupTimeout);
        backupTimeout = null;
    }

    private void cancelBackupIo() {
        ++backupOperation;
        clearBackupTimeout();
        if (backupFuture != null) backupFuture.cancel(true);
        backupFuture = null;
        final CancellationSignal cancellation = backupCancellation;
        backupCancellation = null;
        final Closeable stream;
        synchronized (backupStreamLock) {
            stream = backupStream;
            backupStream = null;
        }
        if (cancellation != null || stream != null) {
            // 部分文档提供方的 close/cancel 也会阻塞，不能在主线程释放文件句柄。
            Thread closer = new Thread(() -> {
                if (cancellation != null) {
                    try { cancellation.cancel(); }
                    catch (RuntimeException failure) { android.util.Log.w(TAG, "backup provider cancellation failed", failure); }
                }
                if (stream != null) {
                    try { stream.close(); }
                    catch (IOException failure) { android.util.Log.w(TAG, "backup cancelled stream close failed", failure); }
                }
            }, TAG + "-backup-close");
            closer.setDaemon(true);
            closer.start();
        }
    }

    private void confirmSettingsImport() {
        if (destroyed || isFinishing() || !backupUiResumed || importCandidate == null || importDialog != null) return;
        if (activeDialog != null) activeDialog.dismiss();
        if (settingsSearchDialog != null) settingsSearchDialog.dismiss();
        captureCurrentInputs();
        final FocusRestoreSettings imported = importCandidate;
        final IslandRuleRepository.PendingReplacement rules = importRules;
        final SettingsRestoreCoordinator.Token token = restore.beginConfirmation(
                rules != null, settingsGeneration, persistedGeneration());
        if (token == null) return;
        restoreToken = token;
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(createImportConfirmDialogView(dialog, imported, rules, token));
        importDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (importDialog == dialog) importDialog = null;
            if (!destroyed && importCandidate == imported) {
                importCandidate = null;
                finishBackup("导入已取消，当前设置未修改。", false);
            }
        });
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private View createImportConfirmDialogView(final Dialog dialog,
            final FocusRestoreSettings imported, final IslandRuleRepository.PendingReplacement replacement,
            final SettingsRestoreCoordinator.Token token) {
        boolean includesRules = replacement != null;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        // 与应用名单按钮保持相同的右/下留白，避免文字按钮的透明内边距显得偏左。
        root.setPadding(dp(20), dp(18), dp(16), dp(16));

        TextView title = text(includesRules ? "替换全部设置和规则？" : "覆盖当前配置？", 18, COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title, matchWrap(dp(8)));
        TextView message = text(includesRules
                ? "此压缩包将替换全部当前设置和自定义规则，无法撤销；不做规则预览。导入后请重启系统界面生效。"
                : "此文件将替换全部当前用户设置，未包含的设置恢复默认值。导入后请重启系统界面生效。",
                14, COLOR_TEXT_SECONDARY);
        message.setLineSpacing(0f, 1.15f);
        root.addView(message, matchWrap(dp(12)));

        if (includesRules && replacement.hasNonPortableLocalRules) {
            root.addView(text("现有仓库包含无法导出到规则包的规则，替换时也会删除。",
                    14, COLOR_TEXT_SECONDARY), matchWrap(dp(12)));
        }
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancel = actionButton("取消", Color.TRANSPARENT, COLOR_TEXT_SECONDARY);
        cancel.setOnClickListener(v -> {
            importCandidate = null;
            dialog.dismiss();
            finishBackup("导入已取消，当前设置未修改。", false);
        });
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, dp(40)));
        Button confirm = actionButton(includesRules ? "确认替换" : "确认覆盖", COLOR_PRIMARY, Color.WHITE);
        confirm.setOnClickListener(v -> {
            if (destroyed || imported != importCandidate) return;
            SettingsRestoreCoordinator.Outcome outcome = restore.confirm(token, settingsGeneration, persistedGeneration());
            if (outcome == null) return;
            if (outcome.completion == SettingsRestoreCoordinator.Completion.SETTINGS_CHANGED_BEFORE_SAVE) {
                importCandidate = null;
                dialog.dismiss();
                finishBackup("确认期间设置已改变，请重新导入并确认覆盖。", true);
                return;
            }
            importCandidate = null;
            importRules = null;
            dialog.dismiss();
            if (replacement != null) {
                startArchiveImport(imported, replacement, token);
            } else {
                applyImportedSettings(imported, 2, token);
            }
        });
        LinearLayout.LayoutParams confirmParams = new LinearLayout.LayoutParams(-2, dp(40));
        confirmParams.leftMargin = dp(8);
        actions.addView(confirm, confirmParams);
        root.addView(actions, matchWrap(0));
        return root;
    }

    private void applyImportedSettings(FocusRestoreSettings imported, int page, SettingsRestoreCoordinator.Token token) {
        archiveImporting = false;
        // 不调用旧输入捕获；先解除页面监听，再赋导入快照和分配新的保存代次。
        clearPageControls();
        // 复用界面既有优先级；保存和待显示快照必须是同一份归一结果。
        FocusRestoreSettings normalizedImport = imported.independentFocusBanner
                ? FocusRestoreSettings.edit(imported).allowFocusClick(false)
                        .notificationRowClickFallback(false).build()
                : imported;
        applySettingsSnapshot(normalizedImport);
        importSaveGeneration = queueSettingsSave(normalizedImport);
        restore.settingsSaveQueued(token, importSaveGeneration);
        backupStatusText = "正在保存导入配置…";
        showPage(page);
        for (ImageButton button : navButtons) button.setEnabled(false);
        updateBackupControls();
    }

    private void startArchiveImport(FocusRestoreSettings imported, IslandRuleRepository.PendingReplacement replacement,
            SettingsRestoreCoordinator.Token token) {
        final long operation = ++backupOperation;
        archiveImporting = true;
        backupStatusText = "正在替换全部规则…";
        updateBackupControls();
        final android.content.Context app = getApplicationContext();
        backupFuture = backupExecutor.submit(() -> {
            try (IslandRuleRepository.PendingReplacement owned = replacement) {
                if (!backupIsCurrent(operation)) return;
                IslandRuleRepository.ReplacementResult result = IslandRuleArchivePublication.commit(
                        IslandRuleImportUi.repository(app), owned, IslandRuleImportUi.environment(app),
                        new IslandRuleRepository.CommitAuthorization() {
                            @Override public void consume() throws IOException {
                                if (!backupIsCurrent(operation)) {
                                    throw new java.io.InterruptedIOException("archive publication no longer current");
                                }
                            }

                            @Override public void publish(IslandRuleRepository.ManifestPublication publication) throws IOException {
                                if (!restore.tryStartRulePublication(token, settingsGeneration, persistedGeneration())) {
                                    throw new java.io.InterruptedIOException("archive publication no longer current");
                                }
                                publication.publish();
                            }
                        }, () -> app.getContentResolver().notifyChange(IslandRuleProvider.HEAD, null, 0),
                        () -> app.getContentResolver().notifyChange(IslandRuleProjectionProvider.URI, null, 0),
                        (channel, revision, failure) -> android.util.Log.w(TAG,
                                "archive rule notification failed channel=" + channel + " revision=" + revision, failure));
                runOnUiThread(() -> {
                    if (!backupIsCurrent(operation)) return;
                    SettingsRestoreCoordinator.Outcome outcome = restore.rulesFinished(token, archiveCommit(result),
                            settingsGeneration, persistedGeneration());
                    if (outcome == null) return;
                    if (outcome.phase == SettingsRestoreCoordinator.Phase.READY_TO_SAVE_SETTINGS) {
                        applyImportedSettings(imported, 1, token);
                    } else {
                        finishSettingsChanged(outcome);
                    }
                });
            } catch (IOException | RuntimeException failure) {
                android.util.Log.e(TAG, "archive rule replacement failed", failure);
                String reason = IslandRulePackSaf.failure(failure);
                runOnUiThread(() -> {
                    if (!backupIsCurrent(operation)) return;
                    SettingsRestoreCoordinator.Outcome outcome = restore.rulesFailed(token);
                    if (outcome != null) {
                        finishBackup("导入规则失败：" + reason + " 当前设置未修改。", true);
                    } else {
                        SettingsRestoreCoordinator.Outcome stopped = restore.outcome(token);
                        if (stopped != null && stopped.completion
                                == SettingsRestoreCoordinator.Completion.SETTINGS_CHANGED_BEFORE_SAVE) {
                            finishSettingsChanged(stopped);
                        }
                    }
                });
            }
        });
    }

    private static String archiveFailure(Throwable failure, String fallback) {
        if (failure instanceof IslandRuleRepository.UnsupportedPackExport) {
            return "本地规则包含当前规则包无法表示的配置，未导出备份";
        }
        if (failure instanceof IslandRuleRepository.ReplacementRowFailure) {
            IslandRuleRepository.ReplacementRowFailure row = (IslandRuleRepository.ReplacementRowFailure) failure;
            return "第 " + (row.declarationIndex + 1) + " 条规则未通过校验（" + row.failureCode + "）";
        }
        if (failure instanceof IslandRulePack.Failure || failure instanceof IslandRuleRepository.Failure) {
            return IslandRulePackSaf.failure(failure);
        }
        return fallback;
    }

    private static SettingsRestoreCoordinator.RuleCommit archiveCommit(IslandRuleRepository.ReplacementResult result) {
        SettingsRestoreCoordinator.RuleWarning warning = SettingsRestoreCoordinator.RuleWarning.NONE;
        if (result.warning == IslandRuleRepository.Code.DURABILITY_UNCERTAIN) {
            warning = SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN;
        } else if (result.warning == IslandRuleRepository.Code.COMMITTED_CLEANUP_FAILED) {
            warning = SettingsRestoreCoordinator.RuleWarning.COMMITTED_CLEANUP_FAILED;
        }
        return new SettingsRestoreCoordinator.RuleCommit(result.changed, result.revision,
                result.confirmableRevision(), warning);
    }

    private static String archiveWarning(SettingsRestoreCoordinator.RuleCommit rules) {
        if (rules == null) return "";
        if (rules.warning == SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN) {
            return " 规则已切换，持久性待确认。";
        }
        if (rules.warning == SettingsRestoreCoordinator.RuleWarning.COMMITTED_CLEANUP_FAILED) {
            return " 规则已保存，旧文件清理失败。";
        }
        return "";
    }

    private void finishSettingsChanged(SettingsRestoreCoordinator.Outcome outcome) {
        String message = outcome.rules != null && outcome.rules.changed
                ? "替换规则期间设置已改变，设置未应用。规则已替换。"
                : "导入期间设置已改变，设置未应用。";
        finishBackup(message + archiveWarning(outcome.rules), true);
    }

    private void maybeRequestArchiveAuthorization() {
        if (!backupUiResumed || backupBusy || currentPage != 1 || !pendingIslandCompat) return;
        long revision = restore.takeAuthorizationRevision(restoreToken, settingsGeneration, persistedGeneration(), true);
        if (revision > 0L) ruleImportUi.afterCommit(revision, false);
    }

    private void closeArchiveRules(IslandRuleRepository.PendingReplacement rules) {
        if (rules == null) return;
        if (!backupExecutor.isShutdown()) {
            backupExecutor.execute(rules::close);
            return;
        }
        // 销毁后到达的解码回调仍负责释放候选，避免在主线程等待仓库锁。
        Thread worker = new Thread(rules::close, TAG + "-backup-close");
        worker.setDaemon(true);
        worker.start();
    }

    private byte[] exportRulePackForBackup() throws IOException {
        IslandRuleRepository repository = IslandRuleImportUi.repository(getApplicationContext());
        try {
            return repository.exportPackSnapshot(true).bytes;
        } catch (IslandRuleRepository.Failure failure) {
            if (failure.code != IslandRuleRepository.Code.UNINITIALIZED) throw failure;
            // 没有规则时仍导出合法空包，备份才能完整表达“清空规则”。
            return IslandRulePack.encode(Collections.emptyList(), true);
        }
    }

    private void finishBackup(String message, boolean feedback) {
        ++backupOperation;
        clearBackupTimeout();
        backupBusy = false;
        backupRequestCode = 0;
        archiveImporting = false;
        backupCancellation = null;
        backupFuture = null;
        importCandidate = null;
        closeArchiveRules(importRules);
        importRules = null;
        restore.cancel(restoreToken);
        backupStatusText = message;
        if (navButtons != null) for (ImageButton button : navButtons) button.setEnabled(true);
        updateBackupControls();
        if (feedback && !destroyed && !isFinishing()) showFeedback(message);
    }

    private void updateBackupControls() {
        if (importSettingsButton != null) importSettingsButton.setEnabled(!backupBusy);
        if (exportSettingsButton != null) exportSettingsButton.setEnabled(!backupBusy);
        if (backupStatus != null) backupStatus.setText(backupStatusText);
        if (cancelBackupButton != null) cancelBackupButton.setVisibility(
                backupBusy && !archiveImporting && backupRequestCode == 0 && importCandidate == null
                        && importSaveGeneration < 0L ? View.VISIBLE : View.GONE);
    }

    Button actionButton(String label, int background, int foreground) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(button.getTypeface(), Typeface.BOLD);
        button.setTextColor(foreground);
        button.setBackground(roundedBg(background, 12));
        flattenButton(button);
        button.setMinHeight(dp(40));
        button.setPadding(dp(24), 0, dp(24), 0);
        return button;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        rulePackUi.save(outState);
        captureCurrentInputs();
        rememberPageScroll();
        outState.putInt("m3.page", currentPage);
        outState.putIntArray("ui.scrollPositions", scrollPositions.clone());
        outState.putBoolean("ui.settingsSearchOpen", settingsSearchDialog != null
                && settingsSearchDialog.isShowing());
        outState.putString("ui.settingsSearchQuery", settingsSearchQuery);
        outState.putStringArrayList("ui.expandedSections", new ArrayList<>(expandedSections));
        outState.putInt("m3.mode", pendingHookMode);
        outState.putBoolean("m3.manual", pendingManual);
        outState.putInt("m3.width", pendingWidthDp);
        outState.putInt("m3.widthLandscape", pendingWidthLandscapeDp);
        outState.putBoolean("m3.specialBackground", pendingSpecialBannerNormalBackground);
        outState.putBoolean("m3.advancedMaterialEnabled", pendingAdvancedMaterialEnabled);
        outState.putBoolean("m3.mediaFocus", pendingMediaFocusEnabled);
        outState.putBoolean("m3.mediaFocusNativeBanner", pendingMediaFocusNativeBanner);
        outState.putInt("m3.mediaFocusCastPicker", pendingMediaFocusCastPicker);
        outState.putBoolean("m3.mediaFocusCastDirect", pendingMediaFocusCastDirect);
        outState.putBoolean("m3.hideTimeNormal", pendingHideTimeNormal);
        outState.putBoolean("m3.hideTimeMedia", pendingHideTimeMedia);
        outState.putBoolean("m3.hideTimeDevice", pendingHideTimeDevice);
        outState.putBoolean("m3.mediaBriefDisplay", pendingMediaBriefDisplay);
        outState.putString("m3.mediaBriefFields", MediaBriefFields.encode(pendingMediaBriefFields));
        outState.putBoolean("m3.interceptElementAnimation", pendingInterceptElementAnimation);
        
        outState.putInt("m3.delay", pendingDelayMs);
        outState.putBoolean("m3.retry", pendingCompatRetry);
        outState.putBoolean("m3.bounce", pendingMarqueeBounce);
        outState.putBoolean("m3.marqueeUpdateOptimization", pendingMarqueeUpdateOptimization);
        outState.putBoolean("m3.island", pendingIslandCompat);
        outState.putBoolean("m3.islandRichText", pendingIslandRichText);
        outState.putInt("m3.islandTextMode", pendingIslandTextMode);
        outState.putFloat("m3.focusMaxSeconds", pendingFocusMaxDisplaySeconds);
        outState.putBoolean("m3.showExpiredFocusIcon", pendingShowExpiredFocusIcon);
        outState.putBoolean("m3.property", pendingDisableIslandProperty);
        outState.putBoolean("m3.cache", pendingDisableIslandFeatureCache);
        outState.putBoolean("m3.click", pendingAllowFocusClick);
        outState.putBoolean("m3.hide", pendingHideNotificationIcons);
        outState.putBoolean("m3.divider", pendingShowFocusDivider);
        outState.putInt("m3.focusIconSizeDp", pendingFocusIconSizeDp);
        outState.putInt("m3.adaptiveSmallIconCoverage", pendingAdaptiveSmallIconCoverage);
        outState.putInt("m3.adaptiveSmallIconRadius", pendingAdaptiveSmallIconRadius);
        outState.putInt("m3.iconDominantColorPercent", pendingIconDominantColorPercent);
        outState.putInt("m3.focusIconTextGapDp", pendingFocusIconTextGapDp);
        outState.putInt("m3.focusDividerStartOffsetDp", pendingFocusDividerStartDp);
        outState.putInt("m3.focusDividerEndOffsetDp", pendingFocusDividerEndDp);
        outState.putInt("m3.focusDividerWidthDp", pendingFocusDividerWidthDp);
        outState.putInt("m3.focusDividerStyle", pendingFocusDividerStyle);

        outState.putBoolean("m3.tintIslandIcon", pendingTintIslandIcon);
        outState.putBoolean("m3.autoFallbackSmallIcon", pendingAutoFallbackSmallIcon);
        outState.putBoolean("m3.skipUnadaptedColorSmallIcon", pendingSkipUnadaptedColorSmallIcon);
        outState.putBoolean("m3.showDesktopIcon", pendingShowDesktopIcon);
        outState.putBoolean("m3.useLegacyLogo", pendingUseLegacyLogo);
        outState.putBoolean("m3.useSmallIconFallback", pendingUseSmallIconFallback);
        outState.putInt("m3.focusIconPriority", pendingFocusIconPriority);
        outState.putBoolean("m3.tintDeviceIcon", pendingTintDeviceIcon);
        outState.putBoolean("m3.rowClickFallback", pendingNotificationRowClickFallback);
        outState.putBoolean("m3.independentFocusBanner", pendingIndependentFocusBanner);
        outState.putBoolean("m3.longPressNotificationRowClick", pendingLongPressNotificationRowClick);
        outState.putFloat("m3.longPressSeconds", pendingLongPressSeconds);
        outState.putBoolean("m3.focusSwipeEnabled", pendingFocusSwipeEnabled);
        outState.putBoolean("m3.adaptiveFocusWidth", pendingAdaptiveFocusWidth);
        outState.putBoolean("m3.customTouchWidth", pendingCustomTouchWidth);
        outState.putInt("m3.touchWidth", pendingTouchWidthDp);
        outState.putInt("m3.touchWidthLandscape", pendingTouchWidthLandscapeDp);
        outState.putString("m3.general", pendingGeneralSeparator);
        outState.putString("m3.side", pendingSideSeparator);
        outState.putStringArrayList("m3.packages", new ArrayList<>(pendingForcePackages));
        outState.putStringArrayList("m3.timeoutExempt",
                new ArrayList<>(pendingTimeoutExemptPackages));
        synchronized (saveLock) {
            outState.putBoolean("m3.savePending", saveWorkerRunning || queuedSettings != null);
        }
        // Lets a later restore detect that the store has moved on since this snapshot.
        outState.putLong("m3.generation", settingsGeneration);
        outState.putInt("backup.request", backupRequestCode);
        outState.putBoolean("backup.interrupted", backupBusy && backupRequestCode == 0);
        outState.putBoolean("backup.restoreInProgress", archiveImporting || importSaveGeneration >= 0L);
        super.onSaveInstanceState(outState);
    }

    private void restorePendingState(Bundle state) {
        currentPage = Math.max(0, Math.min(2, state.getInt("m3.page", 0)));
        int[] positions = state.getIntArray("ui.scrollPositions");
        if (positions != null && positions.length == scrollPositions.length) {
            for (int i = 0; i < positions.length; i++) scrollPositions[i] = Math.max(0, positions[i]);
        }
        ArrayList<String> expanded = state.getStringArrayList("ui.expandedSections");
        if (expanded != null) expandedSections.addAll(expanded);
        // 仅迁移本次界面的展开状态，不触碰持久设置或配置备份。
        migrateExpandedSection("显示宽度与时长", "焦点显示");
        migrateExpandedSection("图标与分隔线", "焦点图标", "焦点分隔线", "设备通知图标");
        migrateExpandedSection("点击与手势", "点击行为");
        migrateExpandedSection("媒体焦点（实验性）", "媒体焦点显示");
        migrateExpandedSection("状态栏显示", "隐藏状态栏时间");
        migrateExpandedSection("滚动与兼容", "状态栏动画");
        migrateExpandedSection("内容解析与拼接", "内容连接符");
        if (isSnapshottedAfterStore(state)) {
            // Keep the freshly loaded store: replaying this snapshot would resurrect values the
            // user already replaced and, via m3.savePending, write them back permanently.
            android.util.Log.i(TAG, "ignoring stale activity snapshot snapshotGeneration="
                    + state.getLong("m3.generation", -1L) + " persistedGeneration="
                    + persistedGeneration() + " loaded=" + settings.describe());
            return;
        }
        pendingHookMode = state.getInt("m3.mode", pendingHookMode);
        pendingManual = state.getBoolean("m3.manual", pendingManual);
        pendingWidthDp = state.getInt("m3.width", pendingWidthDp);
        pendingWidthLandscapeDp = state.getInt("m3.widthLandscape", pendingWidthLandscapeDp);
        pendingSpecialBannerNormalBackground = state.getBoolean("m3.specialBackground", pendingSpecialBannerNormalBackground);
        pendingAdvancedMaterialEnabled = state.getBoolean("m3.advancedMaterialEnabled", pendingAdvancedMaterialEnabled);
        pendingMediaFocusEnabled = state.getBoolean("m3.mediaFocus", pendingMediaFocusEnabled);
        pendingMediaFocusNativeBanner = state.getBoolean("m3.mediaFocusNativeBanner",
                pendingMediaFocusNativeBanner);
        pendingMediaFocusCastPicker = FocusRestoreSettings.normalizeCastPicker(
                state.getInt("m3.mediaFocusCastPicker", pendingMediaFocusCastPicker));
        pendingMediaFocusCastDirect = state.getBoolean("m3.mediaFocusCastDirect",
                pendingMediaFocusCastDirect);
        pendingHideTimeNormal = state.getBoolean("m3.hideTimeNormal", pendingHideTimeNormal);
        pendingHideTimeMedia = state.getBoolean("m3.hideTimeMedia", pendingHideTimeMedia);
        pendingHideTimeDevice = state.getBoolean("m3.hideTimeDevice", pendingHideTimeDevice);
        pendingMediaBriefDisplay = state.getBoolean("m3.mediaBriefDisplay", pendingMediaBriefDisplay);
        pendingMediaBriefFields = MediaBriefFields.parseOrKeepLoaded(
                state.getString("m3.mediaBriefFields"), pendingMediaBriefFields);
        pendingInterceptElementAnimation = state.getBoolean("m3.interceptElementAnimation",
                pendingInterceptElementAnimation);
        
        pendingDelayMs = state.getInt("m3.delay", pendingDelayMs);
        pendingCompatRetry = state.getBoolean("m3.retry", pendingCompatRetry);
        pendingMarqueeBounce = state.getBoolean("m3.bounce", pendingMarqueeBounce);
        pendingMarqueeUpdateOptimization = state.getBoolean("m3.marqueeUpdateOptimization", pendingMarqueeUpdateOptimization);
        pendingIslandCompat = state.getBoolean("m3.island", pendingIslandCompat);
        pendingIslandRichText = state.getBoolean("m3.islandRichText", pendingIslandRichText);
        pendingIslandTextMode = state.getInt("m3.islandTextMode", pendingIslandTextMode);
        pendingFocusMaxDisplaySeconds = state.getFloat("m3.focusMaxSeconds",
                pendingFocusMaxDisplaySeconds);
        pendingShowExpiredFocusIcon = state.getBoolean("m3.showExpiredFocusIcon", pendingShowExpiredFocusIcon);
        pendingDisableIslandProperty = state.getBoolean("m3.property", pendingDisableIslandProperty);
        pendingDisableIslandFeatureCache = state.getBoolean("m3.cache", pendingDisableIslandFeatureCache);
        pendingAllowFocusClick = state.getBoolean("m3.click", pendingAllowFocusClick);
        pendingHideNotificationIcons = state.getBoolean("m3.hide", pendingHideNotificationIcons);
        pendingShowFocusDivider = state.getBoolean("m3.divider", pendingShowFocusDivider);
        // 旧 Bundle 缺外观字段时保留已加载值；恢复数据也须遵守可保存范围。
        pendingFocusIconSizeDp = FocusRestoreSettings.normalizeFocusIconSizeDp(
                state.getInt("m3.focusIconSizeDp", pendingFocusIconSizeDp));
        pendingAdaptiveSmallIconCoverage = FocusRestoreSettings.normalizeAdaptiveSmallIconCoverage(
                state.getInt("m3.adaptiveSmallIconCoverage", pendingAdaptiveSmallIconCoverage));
        pendingAdaptiveSmallIconRadius = FocusRestoreSettings.normalizeAdaptiveSmallIconRadius(
                state.getInt("m3.adaptiveSmallIconRadius", pendingAdaptiveSmallIconRadius));
        pendingIconDominantColorPercent = FocusRestoreSettings.normalizeIconDominantColorPercent(
                state.getInt("m3.iconDominantColorPercent", pendingIconDominantColorPercent));
        pendingFocusIconTextGapDp = FocusRestoreSettings.normalizeFocusIconTextGapDp(
                state.getInt("m3.focusIconTextGapDp", pendingFocusIconTextGapDp));
        pendingFocusDividerStartDp = state.containsKey("m3.focusDividerStartOffsetDp")
                ? FocusRestoreSettings.normalizeFocusDividerSpacingDp(
                        state.getInt("m3.focusDividerStartOffsetDp", pendingFocusDividerStartDp))
                : state.containsKey("m3.focusDividerStartDp")
                        ? FocusRestoreSettings.migrateLegacyDividerSpacing(
                                state.getInt("m3.focusDividerStartDp", -1)) : pendingFocusDividerStartDp;
        pendingFocusDividerEndDp = state.containsKey("m3.focusDividerEndOffsetDp")
                ? FocusRestoreSettings.normalizeFocusDividerSpacingDp(
                        state.getInt("m3.focusDividerEndOffsetDp", pendingFocusDividerEndDp))
                : state.containsKey("m3.focusDividerEndDp")
                        ? FocusRestoreSettings.migrateLegacyDividerSpacing(
                                state.getInt("m3.focusDividerEndDp", -1)) : pendingFocusDividerEndDp;
        pendingFocusDividerWidthDp = FocusRestoreSettings.normalizeFocusDividerWidthDp(
                state.getInt("m3.focusDividerWidthDp", pendingFocusDividerWidthDp));
        pendingFocusDividerStyle = FocusRestoreSettings.normalizeFocusDividerStyle(
                state.getInt("m3.focusDividerStyle", pendingFocusDividerStyle));

        // 旧 Activity 状态的开关只用于一次性迁移首尾位置，不恢复或保存该开关。
        pendingFocusIconPriority = FocusIconPriority.migrate(
                state.getInt("m3.focusIconPriority", pendingFocusIconPriority),
                state.getBoolean("m3.showIslandIcon", false));
        pendingTintDeviceIcon = state.getBoolean("m3.tintDeviceIcon", pendingTintDeviceIcon);
        pendingTintIslandIcon = state.getBoolean("m3.tintIslandIcon", pendingTintIslandIcon);
        pendingAutoFallbackSmallIcon = state.getBoolean("m3.autoFallbackSmallIcon", pendingAutoFallbackSmallIcon);
        pendingSkipUnadaptedColorSmallIcon = state.getBoolean("m3.skipUnadaptedColorSmallIcon",
                pendingSkipUnadaptedColorSmallIcon);
        pendingShowDesktopIcon = state.getBoolean("m3.showDesktopIcon", pendingShowDesktopIcon);
        pendingUseLegacyLogo = state.getBoolean("m3.useLegacyLogo", pendingUseLegacyLogo);
        pendingUseSmallIconFallback = state.getBoolean("m3.useSmallIconFallback",
                pendingUseSmallIconFallback);
        pendingNotificationRowClickFallback = state.getBoolean("m3.rowClickFallback",
                pendingNotificationRowClickFallback);
        pendingIndependentFocusBanner = state.getBoolean("m3.independentFocusBanner",
                pendingIndependentFocusBanner);
        // 旧 Bundle 没有新字段时保留刚加载的配置，避免旋转后清除用户选择。
        pendingLongPressNotificationRowClick = state.getBoolean("m3.longPressNotificationRowClick",
                pendingLongPressNotificationRowClick);
        pendingLongPressSeconds = FocusRestoreSettings.normalizeLongPressSeconds(
                state.getFloat("m3.longPressSeconds", pendingLongPressSeconds));
        pendingFocusSwipeEnabled = state.getBoolean("m3.focusSwipeEnabled", pendingFocusSwipeEnabled);
        pendingAdaptiveFocusWidth = state.getBoolean("m3.adaptiveFocusWidth", pendingAdaptiveFocusWidth);
        pendingCustomTouchWidth = state.getBoolean("m3.customTouchWidth", pendingCustomTouchWidth);
        pendingTouchWidthDp = state.getInt("m3.touchWidth", pendingTouchWidthDp);
        pendingTouchWidthLandscapeDp = state.getInt("m3.touchWidthLandscape", pendingTouchWidthLandscapeDp);
        pendingGeneralSeparator = state.getString("m3.general", pendingGeneralSeparator);
        pendingSideSeparator = state.getString("m3.side", pendingSideSeparator);
        ArrayList<String> packages = state.getStringArrayList("m3.packages");
        if (packages != null) {
            pendingForcePackages = new HashSet<>(InputLimits.sanitizePackages(
                    new java.util.LinkedHashSet<>(packages)));
        }
        ArrayList<String> timeoutExempt = state.getStringArrayList("m3.timeoutExempt");
        if (timeoutExempt != null) {
            pendingTimeoutExemptPackages = new HashSet<>(InputLimits.sanitizePackages(
                    new java.util.LinkedHashSet<>(timeoutExempt)));
        }
    }

    private void migrateExpandedSection(String title, String... oldTitles) {
        for (String oldTitle : oldTitles) {
            if (expandedSections.remove(oldTitle)) expandedSections.add(title);
        }
    }

    private long persistedGeneration() {
        return Math.max(FocusRestoreSettings.generation(preferences),
                FocusRestoreSettings.generation(hookPreferences));
    }

    /**
     * True when the saved activity snapshot predates the last committed settings write, which means
     * the snapshot is history and must not be replayed over the store.
     */
    private boolean isSnapshottedAfterStore(Bundle state) {
        return FocusRestoreSettings.snapshotIsStale(
                state.getLong("m3.generation", -1L), persistedGeneration());
    }

    /**
     * Replays a save that the previous process never finished. A snapshot whose generation is
     * already committed has nothing to replay, so it is deliberately skipped.
     */
    private void resumeInterruptedSave(Bundle state) {
        if (!state.getBoolean("m3.savePending", false)) return;
        long snapshotGeneration = state.getLong("m3.generation", -1L);
        long persisted = persistedGeneration();
        if (!FocusRestoreSettings.snapshotNeedsReplay(snapshotGeneration, persisted)) {
            android.util.Log.i(TAG, "restored snapshot needs no save snapshotGeneration="
                    + snapshotGeneration + " persistedGeneration=" + persisted);
            return;
        }
        android.util.Log.i(TAG, "replaying interrupted save snapshotGeneration="
                + snapshotGeneration + " persistedGeneration=" + persisted);
        saveSettings();
    }

    private void installSettingsListeners() {
        if (customTouchWidthSwitch != null) {
            customTouchWidthSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingCustomTouchWidth = checked;
                updateTouchWidthControls();
                markPending();
            });
        }
        installTouchWidthListener(touchWidthSeekBar, false);
        installTouchWidthListener(touchWidthLandscapeSeekBar, true);
        if (manualWidthSwitch != null) manualWidthSwitch.setOnCheckedChangeListener((b, checked) -> {
            pendingManual = checked; updateWidthControls(); markPending();
        });
        if (widthSeekBar != null) widthSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                int w = MIN_WIDTH_DP + p;
                if (widthValue != null) widthValue.setText(w + " dp");
                if (user) pendingWidthDp = w;
                refreshDefaultActions();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { markPending(); }
        });
        if (delaySeekBar != null) delaySeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                int d = p * 100;
                if (delayValue != null) delayValue.setText(String.format(Locale.US, "%.1f 秒", d / 1000f));
                if (user) pendingDelayMs = d;
                refreshDefaultActions();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { markPending(); }
        });
        if (compatRetrySwitch != null) compatRetrySwitch.setOnCheckedChangeListener((b, c) -> { pendingCompatRetry = c; markPending(); });
        if (marqueeBounceSwitch != null) marqueeBounceSwitch.setOnCheckedChangeListener((b, c) -> { pendingMarqueeBounce = c; markPending(); });
        if (marqueeUpdateOptimizationSwitch != null) {
            marqueeUpdateOptimizationSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingMarqueeUpdateOptimization = checked;
                markPending();
            });
        }
        if (islandCompatSwitch != null) islandCompatSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingIslandCompat = c;
            updateForcePackagesButton();
            updateExperimentalControls();
            markPending();
        });
        if (islandRichTextSwitch != null) islandRichTextSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingIslandRichText = c;
            markPending();
        });
        if (generalSeparatorInput != null) {
            addPageTextWatcher(generalSeparatorInput, separatorWatcher(generalSeparatorInput, true));
        }
        if (sideSeparatorInput != null) {
            addPageTextWatcher(sideSeparatorInput, separatorWatcher(sideSeparatorInput, false));
        }
        if (focusMaxDisplayInput != null) {
            focusMaxDisplayInput.setOnFocusChangeListener((v, hasFocus) -> {
                if (!hasFocus) syncFocusMaxDisplayInput();
            });
            addPageTextWatcher(focusMaxDisplayInput, new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (focusMaxDisplaySyncing) return;
                    float parsed = FocusRestoreSettings.parseMaxDisplaySeconds(
                            s.toString(), pendingFocusMaxDisplaySeconds);
                    if (parsed == pendingFocusMaxDisplaySeconds) return;
                    pendingFocusMaxDisplaySeconds = parsed;
                    updateMaxDisplayValue();
                    if (focusMaxDisplayInput.hasFocus()) scheduleTextSave();
                }
                public void afterTextChanged(Editable s) { }
            });
        }
        if (disableIslandPropertySwitch != null) disableIslandPropertySwitch.setOnCheckedChangeListener((b, c) -> { pendingDisableIslandProperty = c; markPending(); });
        if (showExpiredFocusIconSwitch != null) {
            showExpiredFocusIconSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingShowExpiredFocusIcon = checked;
                markPending();
            });
        }
        if (disableIslandFeatureCacheSwitch != null) disableIslandFeatureCacheSwitch.setOnCheckedChangeListener((b, c) -> { pendingDisableIslandFeatureCache = c; markPending(); });
        if (tintIslandIconSwitch != null) tintIslandIconSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingTintIslandIcon = c;
            markPending();
        });
        if (autoFallbackSmallIconSwitch != null) autoFallbackSmallIconSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingAutoFallbackSmallIcon = checked;
            markPending();
        });
        if (skipUnadaptedColorSmallIconSwitch != null) {
            skipUnadaptedColorSmallIconSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingSkipUnadaptedColorSmallIcon = checked;
                markPending();
            });
        }
        if (tintDeviceIconSwitch != null) tintDeviceIconSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingTintDeviceIcon = c;
            markPending();
        });
        if (allowFocusClickSwitch != null) allowFocusClickSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingAllowFocusClick = c;
            if (c) {
                pendingIndependentFocusBanner = false;
                if (independentFocusBannerSwitch != null) independentFocusBannerSwitch.setChecked(false);
            }
            updateExperimentalControls();
            markPending();
        });
        if (notificationRowClickFallbackSwitch != null) {
            notificationRowClickFallbackSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingNotificationRowClickFallback = c;
                if (c) {
                    pendingIndependentFocusBanner = false;
                    if (independentFocusBannerSwitch != null) independentFocusBannerSwitch.setChecked(false);
                }
                updateExperimentalControls();
                markPending();
            });
        }
        if (focusSwipeEnabledSwitch != null) {
            focusSwipeEnabledSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingFocusSwipeEnabled = checked;
                markPending();
            });
        }
        if (adaptiveFocusWidthSwitch != null) {
            adaptiveFocusWidthSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingAdaptiveFocusWidth = checked;
                markPending();
            });
        }
        if (longPressNotificationRowClickSwitch != null) {
            longPressNotificationRowClickSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingLongPressNotificationRowClick = c;
                updateExperimentalControls();
                markPending();
            });
        }
        if (longPressSecondsSeekBar != null) {
            longPressSecondsSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    // 只在用户拖动时改值，避免旧配置在页面重建时被静默舍入。
                    if (!fromUser) return;
                    pendingLongPressSeconds = (progress + 2) / 10f;
                    longPressSecondsValue.setText(String.format(Locale.US,
                            "%.1f 秒", pendingLongPressSeconds));
                    markPending();
                }
                public void onStartTrackingTouch(SeekBar bar) { }
                public void onStopTrackingTouch(SeekBar bar) { markPending(); }
            });
        }
        if (independentFocusBannerSwitch != null) {
            independentFocusBannerSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingIndependentFocusBanner = c;
                if (c) {
                    pendingAllowFocusClick = false;
                    pendingNotificationRowClickFallback = false;
                    if (allowFocusClickSwitch != null) allowFocusClickSwitch.setChecked(false);
                    if (notificationRowClickFallbackSwitch != null) {
                        notificationRowClickFallbackSwitch.setChecked(false);
                    }
                }
                updateExperimentalControls();
                markPending();
            });
        }
        if (advancedMaterialSwitch != null) advancedMaterialSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingAdvancedMaterialEnabled = c;
            updateExperimentalControls();
            markPending();
        });
        if (hideNotificationIconsSwitch != null) hideNotificationIconsSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideNotificationIcons = c;
            updateModeSpecificControls();
            markPending();
        });
        if (mediaFocusSwitch != null) mediaFocusSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingMediaFocusEnabled = c;
            // 两个媒体子项额外依赖本开关，立即重算可用状态。
            updateExperimentalControls();
            markPending();
        });
        if (showFocusDividerSwitch != null) showFocusDividerSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingShowFocusDivider = c;
            updateFocusDividerControls();
            markPending();
        });
        if (hideTimeNormalSwitch != null) hideTimeNormalSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideTimeNormal = c;
            markPending();
        });
        if (hideTimeMediaSwitch != null) hideTimeMediaSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideTimeMedia = c;
            markPending();
        });
        if (hideTimeDeviceSwitch != null) hideTimeDeviceSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideTimeDevice = c;
            markPending();
        });
        if (mediaBriefDisplaySwitch != null) mediaBriefDisplaySwitch.setOnCheckedChangeListener((b, c) -> {
            pendingMediaBriefDisplay = c;
            updateMediaBriefControls();
            markPending();
        });
        if (interceptElementAnimationSwitch != null) {
            interceptElementAnimationSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingInterceptElementAnimation = c;
                markPending();
            });
        }
    }

    private String forcePackagesLabel() {
        return pendingForcePackages.isEmpty()
                ? "强制转换白名单（未选择）"
                : "强制转换白名单（已选 " + pendingForcePackages.size() + " 个应用）";
    }

    private void updateForcePackagesButton() {
        if (forcePackagesButton == null) return;
        boolean enabled = pendingIslandCompat;
        forcePackagesButton.setEnabled(enabled);
        forcePackagesButton.setAlpha(enabled ? 1f : 0.38f);
        forcePackagesButton.setText(forcePackagesLabel());
        forcePackagesButton.setTextColor(enabled ? COLOR_PRIMARY : COLOR_TEXT_SECONDARY);
        forcePackagesButton.setBackground(roundedBg(enabled ? COLOR_PRIMARY_LIGHT : COLOR_SURFACE_HIGH, 12));
    }

    private String timeoutExemptLabel() {
        return pendingTimeoutExemptPackages.isEmpty()
                ? "最大显示时间豁免应用（未选择）"
                : "最大显示时间豁免应用（已选 " + pendingTimeoutExemptPackages.size() + " 个应用）";
    }

    private void updateTimeoutExemptButton() {
        if (timeoutExemptButton == null) return;
        timeoutExemptButton.setText(timeoutExemptLabel());
        timeoutExemptButton.setTextColor(COLOR_TEXT_SECONDARY);
        timeoutExemptButton.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
    }

    private void rebuildFocusIconOrderRows() {
        if (focusIconOrderContainer == null) return;
        focusIconOrderContainer.removeAllViews();
        int[] order = FocusIconPriority.order(pendingFocusIconPriority);
        for (int slot = 0; slot < order.length; slot++) {
            String label = ICON_TYPE_LABELS[order[slot]];
            LinearLayout row = SettingsSortRows.card(this, text((slot + 1) + ". " + label, 15, COLOR_TEXT_PRIMARY));
            row.setContentDescription(label + "，第 " + (slot + 1) + " 位，按住可拖动排序");
            SettingsSortRows.accessibleMoves(row, slot, order.length, this::moveFocusIcon);
            focusIconOrderContainer.addView(row, matchWrap(dp(4)));
        }
    }

    private void moveFocusIcon(int from, int to) {
        int[] order = FocusIconPriority.order(pendingFocusIconPriority);
        int moved = order[from];
        if (from < to) System.arraycopy(order, from + 1, order, from, to - from);
        else if (from > to) System.arraycopy(order, to, order, to + 1, from - to);
        order[to] = moved;
        int priority = FocusIconPriority.indexOf(order);
        if (priority < 0 || priority == pendingFocusIconPriority) return;
        pendingFocusIconPriority = priority;
        pendingUseSmallIconFallback = FocusIconPriority.smallFirst(priority);
        rebuildFocusIconOrderRows();
        markPending();
    }

    private void rebuildMediaBriefFieldRows() {
        if (mediaBriefFieldsContainer == null) return;
        mediaBriefFieldsContainer.removeAllViews();
        java.util.List<Integer> order = orderedMediaFields();
        int index = 0;
        for (int field : order) {
            mediaBriefFieldRows[index++] = mediaBriefFieldRow(field);
            mediaBriefFieldsContainer.addView(mediaBriefFieldRows[index - 1], matchWrap(dp(2)));
        }
        for (int i = index; i < MediaBriefFields.FIELD_COUNT; i++) mediaBriefFieldRows[i] = null;
    }

    private java.util.List<Integer> orderedMediaFields() {
        java.util.List<Integer> order = new java.util.ArrayList<>(MediaBriefFields.FIELD_COUNT);
        for (int field : pendingMediaBriefFields) {
            if (field >= 0 && field < MediaBriefFields.FIELD_COUNT && !order.contains(field)) {
                order.add(field);
            }
        }
        for (int field = 0; field < MediaBriefFields.FIELD_COUNT; field++) {
            if (!order.contains(field)) order.add(field);
        }
        return order;
    }

    private LinearLayout mediaBriefFieldRow(int field) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setTag(field);
        Switch toggle = new Switch(this);
        toggle.setText(MediaBriefFields.label(field));
        toggle.setTextSize(15);
        styleSwitch(toggle);
        // 先置位再挂监听，重建行时不触发 markPending。
        toggle.setChecked(pendingMediaBriefFields.contains(field));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            refreshMediaBriefFields();
            markPending();
        });
        row.addView(toggle, new LinearLayout.LayoutParams(0, dp(48), 1f));
        TextView grip = text("≡", 17, COLOR_TEXT_SECONDARY);
        grip.setGravity(Gravity.CENTER);
        grip.setPadding(dp(10), 0, dp(10), 0);
        row.addView(grip, new LinearLayout.LayoutParams(dp(40), dp(48)));
        return row;
    }

    /** 按当前行顺序收集勾选字段，作为持久化的有序列表。 */
    private void refreshMediaBriefFields() {
        java.util.List<Integer> fields = new java.util.ArrayList<>(MediaBriefFields.FIELD_COUNT);
        for (LinearLayout row : mediaBriefFieldRows) {
            if (row == null) continue;
            Switch toggle = (Switch) row.getChildAt(0);
            if (toggle != null && toggle.isChecked()) {
                int field = (Integer) row.getTag();
                if (!fields.contains(field)) fields.add(field);
            }
        }
        pendingMediaBriefFields = fields;
    }

    private void updateMediaBriefControls() {
        if (mediaBriefFieldsContainer == null) return;
        boolean editable = pendingMediaFocusEnabled && pendingMediaBriefDisplay;
        setModeSpecificSwitchEnabled(mediaBriefDisplaySwitch, pendingMediaFocusEnabled);
        if (mediaBriefSummary != null) mediaBriefSummary.setText(!pendingMediaFocusEnabled
                ? "需先开启“启用媒体焦点通知”。关闭媒体时保留字段选择与顺序。"
                : !pendingMediaBriefDisplay
                        ? "开启后可勾选字段并按住行拖动排序，仅影响状态栏内容，不影响媒体横幅。"
                        : "按下方顺序显示勾选的字段；按住行拖动排序。仅影响状态栏内容，不影响媒体横幅。");
        mediaBriefFieldsContainer.setAlpha(editable ? 1f : 0.38f);
        for (LinearLayout row : mediaBriefFieldRows) {
            if (row == null) continue;
            Switch toggle = (Switch) row.getChildAt(0);
            if (toggle != null) toggle.setEnabled(editable);
        }
    }

    private final class MediaFieldDragHandler implements View.OnTouchListener {
        private final int touchSlop = ViewConfiguration.get(SettingsActivity.this).getScaledTouchSlop();
        private int pointerId = -1;
        private LinearLayout touchedRow;
        private boolean dragging;
        private float downY, pointerOffset;
        private final Runnable armDrag = () -> {
            if (destroyed || touchedRow == null || mediaFieldDragHandler != this
                    || !pendingMediaFocusEnabled || !pendingMediaBriefDisplay
                    || mediaBriefFieldsContainer == null
                    || !mediaBriefFieldsContainer.isAttachedToWindow()) return;
            dragging = true;
            mediaBriefFieldsContainer.getParent().requestDisallowInterceptTouchEvent(true);
            touchedRow.setElevation(dp(6));
            touchedRow.setAlpha(0.94f);
            touchedRow.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        };

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            if (!pendingMediaFocusEnabled || !pendingMediaBriefDisplay) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                finish(false);
                for (LinearLayout row : mediaBriefFieldRows) {
                    if (row != null && event.getY() >= row.getTop() && event.getY() < row.getBottom()) {
                        touchedRow = row;
                        break;
                    }
                }
                if (touchedRow == null) return false;
                pointerId = event.getPointerId(0);
                downY = event.getY();
                pointerOffset = downY - touchedRow.getTop();
                view.postDelayed(armDrag, ViewConfiguration.getLongPressTimeout());
                return true;
            }
            if (touchedRow == null) return false;
            if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1
                    || event.findPointerIndex(pointerId) < 0) {
                finish(false);
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (!dragging) {
                    if (Math.abs(event.getY() - downY) > touchSlop) finish(false);
                    return true;
                }
                moveRow(event.getY());
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                if (dragging) moveRow(event.getY());
                finish(dragging);
                return true;
            }
            return true;
        }

        private int draggingSlot() {
            for (int slot = 0; slot < mediaBriefFieldRows.length; slot++) {
                if (mediaBriefFieldRows[slot] == touchedRow) return slot;
            }
            return -1;
        }

        private float slotTop(int slot) {
            float top = mediaBriefFieldsContainer.getPaddingTop();
            for (int index = 0; index < slot; index++) {
                LinearLayout row = mediaBriefFieldRows[index];
                LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) row.getLayoutParams();
                top += params.topMargin + row.getHeight() + params.bottomMargin;
            }
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)
                    mediaBriefFieldRows[slot].getLayoutParams();
            return top + params.topMargin;
        }

        private void moveRow(float pointerY) {
            int slot = draggingSlot();
            if (slot < 0) return;
            float[] slotCenters = new float[MediaBriefFields.FIELD_COUNT];
            for (int index = 0; index < slotCenters.length; index++) {
                slotCenters[index] = slotTop(index) + mediaBriefFieldRows[index].getHeight() / 2f;
            }
            int target = FocusIconDragGeometry.targetSlot(pointerY, pointerOffset,
                    touchedRow.getHeight(), slot, slotCenters);
            while (slot > target) {
                mediaBriefFieldRows[slot] = mediaBriefFieldRows[slot - 1];
                mediaBriefFieldRows[--slot] = touchedRow;
            }
            while (slot < target) {
                mediaBriefFieldRows[slot] = mediaBriefFieldRows[slot + 1];
                mediaBriefFieldRows[++slot] = touchedRow;
            }
            float top = Math.max(0f, Math.min(pointerY - pointerOffset,
                    mediaBriefFieldsContainer.getHeight() - touchedRow.getHeight()));
            for (int index = 0; index < mediaBriefFieldRows.length; index++) {
                LinearLayout row = mediaBriefFieldRows[index];
                if (row == null) continue;
                row.setTranslationY((row == touchedRow ? top : slotTop(index)) - row.getTop());
            }
        }

        void finish(boolean commit) {
            if (mediaBriefFieldsContainer == null) return;
            mediaBriefFieldsContainer.removeCallbacks(armDrag);
            if (touchedRow == null) return;
            if (commit && dragging) refreshMediaBriefFields();
            for (LinearLayout row : mediaBriefFieldRows) {
                if (row == null) continue;
                row.setTranslationY(0f);
                row.setElevation(0f);
                row.setAlpha(1f);
            }
            touchedRow = null;
            pointerId = -1;
            if (dragging) {
                rebuildMediaBriefFieldRows();
                updateMediaBriefControls();
                mediaBriefFieldsContainer.getParent().requestDisallowInterceptTouchEvent(false);
                if (commit) markPending();
            }
            dragging = false;
        }
    }

    private void updateExperimentalControls() {
        boolean modeEnabled = pendingIslandCompat;
        setControlEnabled(islandTextModeField,
                modeEnabled);
        if (ruleSectionPanel != null) {
            ruleSectionPanel.setAlpha(modeEnabled ? 1f : 0.42f);
            ruleSectionPanel.setEnabled(modeEnabled);
            for (int index = 0; index < ruleSectionPanel.getChildCount(); index++) {
                View child = ruleSectionPanel.getChildAt(index);
                if (!islandCaptureUi.ownsControl(child)) setChildrenEnabled(child, modeEnabled);
            }
            if (ruleSectionSummary != null) ruleSectionSummary.setText(modeEnabled
                    ? "以下入口用于管理当前超级岛转换的自定义规则。"
                    : "需先开启主页“转换超级岛内容为焦点通知”才能使用规则与最近记录。");
        }
        islandCaptureUi.setConversionEnabled(modeEnabled);
        setModeSpecificSwitchEnabled(islandRichTextSwitch, modeEnabled);
        if (contentModeSummary != null) contentModeSummary.setText(modeEnabled
                ? "全文本优先显示规则选中的字段。没有有效结果时使用内置全文。左右拼接只取两侧并去重。"
                : "需先开启主页“转换超级岛内容为焦点通知”，才能调整此模式。");
        setModeSpecificSwitchEnabled(tintIslandIconSwitch,
                true);
        boolean nativeBannerEnabled = pendingIndependentFocusBanner;
        if (nativeBannerEnabled) {
            pendingAllowFocusClick = false;
            pendingNotificationRowClickFallback = false;
            if (allowFocusClickSwitch != null && allowFocusClickSwitch.isChecked()) {
                allowFocusClickSwitch.setChecked(false);
            }
            if (notificationRowClickFallbackSwitch != null
                    && notificationRowClickFallbackSwitch.isChecked()) {
                notificationRowClickFallbackSwitch.setChecked(false);
            }
        }
        // 子项都归属“点击焦点通知展开横幅”；两个媒体子项还要求“启用媒体焦点通知”同时开启。
        // 标题文字与控件一起压色，和“旧版：打开通知内容”的置灰表现一致。
        boolean bannerSubEnabled = nativeBannerEnabled;
        boolean mediaSubEnabled = nativeBannerEnabled && pendingMediaFocusEnabled;
        if (mediaClickSummary != null) mediaClickSummary.setText(mediaSubEnabled
                ? "以下两项用于媒体短按；由“点击与手势”中的“点击展开横幅”开关启用。"
                : !pendingMediaFocusEnabled && !nativeBannerEnabled
                        ? "需同时开启“启用媒体焦点通知”和“点击与手势 → 点击展开横幅”。"
                        : !pendingMediaFocusEnabled
                                ? "需先开启本组“启用媒体焦点通知”。"
                                : "需先开启“点击与手势 → 点击展开横幅”。");
        if (legacyClickSummary != null) legacyClickSummary.setText(nativeBannerEnabled
                ? "“点击展开横幅”已开启，以下两项已关闭并置灰；关闭横幅后可使用旧版点击。"
                : "旧版点击与“点击展开横幅”互斥；开启横幅会关闭以下两项，不影响长按。");
        setControlEnabled(bannerBackgroundField,
                bannerSubEnabled);
        // 只置灰，不因切换背景或关闭横幅清掉独立保存的材质选择。
        setModeSpecificSwitchEnabled(advancedMaterialSwitch,
                bannerSubEnabled && !pendingSpecialBannerNormalBackground);
        setControlEnabled(mediaFocusClickField,
                mediaSubEnabled);
        setControlEnabled(mediaFocusCastPickerField, mediaSubEnabled);
        // 长按开关始终可用，仅时长输入依赖它自身，不随短按开关清除或置灰。
        setModeSpecificSwitchEnabled(longPressNotificationRowClickSwitch, true);
        setModeSpecificSwitchEnabled(focusSwipeEnabledSwitch, true);
        setModeSpecificSwitchEnabled(adaptiveFocusWidthSwitch, pendingHookMode == FocusRestoreSettings.HOOK_MODE_OS4);
        setControlEnabled(longPressSecondsLabel, pendingLongPressNotificationRowClick);
        setControlEnabled(longPressSecondsSeekBar, pendingLongPressNotificationRowClick);
        setControlEnabled(longPressSecondsValue, pendingLongPressNotificationRowClick);
        setModeSpecificSwitchEnabled(independentFocusBannerSwitch, true);
        setModeSpecificSwitchEnabled(allowFocusClickSwitch, !nativeBannerEnabled);
        // 关闭旧版直接打开时，失败兜底不会执行；只置灰，不清掉用户已保存的选择。
        setModeSpecificSwitchEnabled(notificationRowClickFallbackSwitch,
                !nativeBannerEnabled && pendingAllowFocusClick);
        if ((!pendingMediaFocusEnabled || !pendingMediaBriefDisplay) && mediaFieldDragHandler != null) {
            mediaFieldDragHandler.finish(false);
        }
        updateMediaBriefControls();
    }

    private void selectIslandTextMode(int mode) {
        if (pendingIslandTextMode == mode) return;
        pendingIslandTextMode = mode;
        syncIslandTextModeField();
        markPending();
    }

    /** Rewrites the seconds field with the normalized value without re-entering its watcher. */
    private void syncFocusMaxDisplayInput() {
        if (focusMaxDisplayInput == null || focusMaxDisplaySyncing) return;
        pendingFocusMaxDisplaySeconds =
                FocusRestoreSettings.normalizeMaxDisplaySeconds(pendingFocusMaxDisplaySeconds);
        String text = FocusRestoreSettings.formatMaxDisplaySeconds(pendingFocusMaxDisplaySeconds);
        updateMaxDisplayValue();
        if (text.contentEquals(focusMaxDisplayInput.getText().toString())) return;
        focusMaxDisplaySyncing = true;
        try {
            focusMaxDisplayInput.setText(text);
            focusMaxDisplayInput.setSelection(text.length());
        } finally {
            focusMaxDisplaySyncing = false;
        }
    }

    private String maxDisplayValue() {
        return pendingFocusMaxDisplaySeconds <= 0f ? "不限制"
                : FocusRestoreSettings.formatMaxDisplaySeconds(pendingFocusMaxDisplaySeconds) + " 秒";
    }

    private void updateMaxDisplayValue() {
        refreshDefaultActions();
        if (focusMaxDisplayValue != null) focusMaxDisplayValue.setText(maxDisplayValue());
    }

    private void syncIslandTextModeField() {
        if (islandTextModeField == null) return;
        islandTextModeField.setSelectedPosition(
                pendingIslandTextMode == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT ? 1 : 0);
    }

    private void installTouchWidthListener(SeekBar bar, boolean landscape) {
        if (bar == null) return;
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int width = MIN_WIDTH_DP + progress;
                if (landscape) {
                    pendingTouchWidthLandscapeDp = width;
                    touchWidthLandscapeValue.setText(width + " dp");
                } else {
                    pendingTouchWidthDp = width;
                    touchWidthValue.setText(width + " dp");
                }
                refreshDefaultActions();
            }
            public void onStartTrackingTouch(SeekBar seekBar) { }
            public void onStopTrackingTouch(SeekBar seekBar) { markPending(); }
        });
    }

    private void updateTouchWidthControls() {
        setControlEnabled(touchWidthOptionsPanel, pendingCustomTouchWidth);
        if (touchWidthOptionsPanel != null) setChildrenEnabled(touchWidthOptionsPanel, pendingCustomTouchWidth);
        if (touchWidthSeekBar != null) touchWidthSeekBar.setEnabled(pendingCustomTouchWidth);
        if (touchWidthLandscapeSeekBar != null) touchWidthLandscapeSeekBar.setEnabled(pendingCustomTouchWidth);
    }

    private void updateWidthControls() {
        boolean enabled = pendingManual;
        // 横竖屏显示宽度共用限制开关，关闭时都禁用编辑并保留已保存值。
        if (widthSeekBar != null) { widthSeekBar.setEnabled(enabled); widthSeekBar.setAlpha(enabled ? 1f : 0.38f); }
        if (landscapeWidthSeekBar != null) { landscapeWidthSeekBar.setEnabled(enabled); landscapeWidthSeekBar.setAlpha(enabled ? 1f : 0.38f); }
        if (widthValueRow != null) { widthValueRow.setEnabled(enabled); widthValueRow.setAlpha(enabled ? 1f : 0.38f); }
        if (landscapeWidthValueRow != null) { landscapeWidthValueRow.setEnabled(enabled); landscapeWidthValueRow.setAlpha(enabled ? 1f : 0.38f); }
        if (widthValueRow != null) setChildrenEnabled(widthValueRow, enabled);
        if (landscapeWidthValueRow != null) setChildrenEnabled(landscapeWidthValueRow, enabled);
        if (widthRangeRow != null) { widthRangeRow.setEnabled(enabled); widthRangeRow.setAlpha(enabled ? 1f : 0.38f); }
        if (widthValue != null) { widthValue.setEnabled(enabled); widthValue.setAlpha(enabled ? 1f : 0.38f); }
    }

    private void showForcePackagesDialog(boolean exempt) {
        if (!exempt && !pendingIslandCompat) return;
        showPackagePicker(exempt ? "最大显示时间豁免应用" : "强制转换超级岛应用",
                exempt ? pendingTimeoutExemptPackages : pendingForcePackages, selected -> {
                    Set<String> sanitized = new HashSet<>(InputLimits.sanitizePackages(selected));
                    if (exempt) {
                        pendingTimeoutExemptPackages = sanitized;
                        updateTimeoutExemptButton();
                    } else {
                        pendingForcePackages = sanitized;
                        updateForcePackagesButton();
                    }
                    markPending();
                });
    }

    private Dialog showPackagePicker(String title, Set<String> selected,
                                     Consumer<Set<String>> onDone) {
        if (activeDialog != null) return null;
        dialogAllApps = readCachedApps();
        dialogSelectedPackages = new HashSet<>(selected);
        dialogAppsLoaded = !dialogAllApps.isEmpty();

        final Dialog dialog = new Dialog(this);
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) {
                activeDialog = null;
                clearDialogState();
            }
        });
        activeDialog = dialog;
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(createPackagePickerView(dialog, title, onDone));
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        filterDialogApps();
        window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.82f);
            window.setLayout(width, height);
        }
        return dialog;
    }

    private View createPackagePickerView(Dialog dialog, String caption,
                                         Consumer<Set<String>> onDone) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView title = text(caption, 18, COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title, matchWrap(dp(8)));

        FrameLayout searchBox = new FrameLayout(this);
        dialogSearchInput = input("搜索应用名称或包名");
        // 弹窗底色是 COLOR_SURFACE_HIGH，列表行是 COLOR_SURFACE，搜索框跟列表行取同一色才不会糊在一起。
        dialogSearchInput.setBackground(roundedBg(COLOR_SURFACE, 12));
        dialogSearchInput.setTextSize(16);
        dialogSearchInput.setContentDescription("搜索应用名称或包名");
        searchBox.addView(dialogSearchInput, new FrameLayout.LayoutParams(-1, dp(48)));
        Button clearSearch = new Button(this);
        clearSearch.setText("×");
        clearSearch.setTextSize(20);
        clearSearch.setAllCaps(false);
        clearSearch.setTextColor(COLOR_TEXT_SECONDARY);
        clearSearch.setBackgroundColor(Color.TRANSPARENT);
        flattenButton(clearSearch);
        clearSearch.setContentDescription("清除搜索内容");
        clearSearch.setVisibility(View.GONE);
        FrameLayout.LayoutParams clearParams = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL);
        searchBox.addView(clearSearch, clearParams);
        dialogSearchInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                clearSearch.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                filterDialogApps();
            }
            public void afterTextChanged(Editable s) { }
        });
        clearSearch.setOnClickListener(v -> { dialogSearchInput.setText(""); dialogSearchInput.requestFocus(); });
        root.addView(searchBox, matchWrap(dp(6)));

        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        dialogDirectionDescending = false;
        dialogAppSort = 0;
        dialogAppFilter = 0;
        dialogVisibleOrderSnapshot = null;
        LinearLayout filterControl = new LinearLayout(this);
        filterControl.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout filterIconBox = new FrameLayout(this);
        ImageView filterIcon = new ImageView(this);
        filterIcon.setImageResource(R.drawable.ic_rule_filter);
        filterIcon.setImageTintList(ColorStateList.valueOf(COLOR_TEXT_SECONDARY));
        filterIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        filterIconBox.addView(filterIcon,
                new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        filterControl.addView(filterIconBox, new LinearLayout.LayoutParams(dp(40), dp(40)));
        filterControl.setBackground(roundedBg(COLOR_SURFACE_HIGH, 10));
        dialogFilterButton = new Button(this);
        dialogFilterButton.setText("用户应用+已启用");
        dialogFilterButton.setAllCaps(false);
        dialogFilterButton.setTextSize(14);
        dialogFilterButton.setTextColor(COLOR_TEXT_PRIMARY);
        dialogFilterButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        dialogFilterButton.setBackgroundColor(Color.TRANSPARENT);
        dialogFilterButton.setPadding(dp(6), 0, dp(8), 0);
        dialogFilterButton.setOnClickListener(view -> showPackagePickerChoices(dialogFilterButton,
                new String[] {"用户应用+已启用", "用户应用", "系统应用", "全部应用"}, dialogAppFilter, position -> {
                    dialogAppFilter = position;
                    dialogFilterButton.setText(new String[] {"用户应用+已启用", "用户应用", "系统应用", "全部应用"}[position]);
                    filterDialogApps();
                }));
        filterControl.addView(dialogFilterButton,
                new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout criteria = new LinearLayout(this);
        criteria.setGravity(Gravity.CENTER_VERTICAL);
        criteria.addView(filterControl, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout sortControl = new LinearLayout(this);
        sortControl.setGravity(Gravity.CENTER_VERTICAL);
        sortControl.setBackground(roundedBg(COLOR_SURFACE_HIGH, 10));
        Button direction = iconOnlyButton(R.drawable.ic_rule_sort, "切换排序方向", () -> {
            dialogDirectionDescending = !dialogDirectionDescending;
            directionLabelUpdate();
            filterDialogApps();
        });
        dialogSortDirectionButton = direction;
        directionLabelUpdate();
        direction.setBackground(roundedBg(nightMode ? 0xFF20272C : 0xFFF7FAFC, 10));
        dialogSortButton = new Button(this);
        dialogSortButton.setText("应用名");
        dialogSortButton.setAllCaps(false);
        dialogSortButton.setTextSize(14);
        dialogSortButton.setTextColor(COLOR_TEXT_PRIMARY);
        dialogSortButton.setBackgroundColor(Color.TRANSPARENT);
        dialogSortButton.setPadding(dp(6), 0, dp(2), 0);
        dialogSortButton.setOnClickListener(view -> showPackagePickerChoices(dialogSortButton,
                new String[] {"应用名", "包名"}, dialogAppSort, position -> {
                    dialogAppSort = position;
                    dialogSortButton.setText(position == 0 ? "应用名" : "包名");
                    filterDialogApps();
                }));
        LinearLayout.LayoutParams sortLabelParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        sortControl.addView(dialogSortButton, sortLabelParams);
        sortControl.addView(direction, new LinearLayout.LayoutParams(dp(40), dp(44)));
        LinearLayout.LayoutParams sortControlParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        sortControlParams.leftMargin = dp(12);
        criteria.addView(sortControl, sortControlParams);
        options.addView(criteria, matchWrap(dp(4)));
        Button refresh = textIconButton(R.drawable.ic_rule_refresh, "刷新", this::loadDialogApps);
        dialogSelectAllButton = textIconButton(R.drawable.ic_rule_select_all, "全选", this::toggleVisibleDialogSelection);
        dialogInvertButton = textIconButton(R.drawable.ic_rule_invert, "反选", this::invertVisibleDialogApps);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(dialogInvertButton, new LinearLayout.LayoutParams(0, dp(40), 1f));
        actions.addView(dialogSelectAllButton, new LinearLayout.LayoutParams(0, dp(40), 1f));
        actions.addView(refresh, new LinearLayout.LayoutParams(0, dp(40), 1f));
        options.addView(actions, matchWrap(dp(4)));
        root.addView(options, matchWrap(dp(4)));

        dialogListView = new ListView(this);
        dialogListView.setDivider(new ColorDrawable(COLOR_SURFACE_HIGH));
        dialogListView.setDividerHeight(dp(6));
        dialogAdapter = new ForcePackageAdapter();
        dialogListView.setAdapter(dialogAdapter);
        dialogListView.setVisibility(View.GONE);
        dialogListView.setOnItemClickListener((parent, view, position, id) -> {
            ApplicationInfo app = dialogVisibleApps.get(position);
            preserveDialogVisibleOrder();
            if (dialogSelectedPackages.contains(app.packageName)) {
                dialogSelectedPackages.remove(app.packageName);
            } else if (dialogSelectedPackages.size() >= InputLimits.MAX_FORCE_PACKAGES) {
                showFeedback("最多选择 " + InputLimits.MAX_FORCE_PACKAGES + " 个应用");
            } else {
                dialogSelectedPackages.add(app.packageName);
            }
            filterDialogApps();
        });
        root.addView(dialogListView, new LinearLayout.LayoutParams(-1, 0, 1f));

        dialogEmptyView = text("尚未加载应用，请点击“刷新”", 14, COLOR_TEXT_SECONDARY);
        dialogEmptyView.setGravity(Gravity.CENTER);
        root.addView(dialogEmptyView, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancel = new Button(this);
        cancel.setText("取消"); cancel.setAllCaps(false); cancel.setTextColor(COLOR_TEXT_SECONDARY);
        cancel.setBackgroundColor(Color.TRANSPARENT); flattenButton(cancel); cancel.setOnClickListener(v -> dialog.dismiss());
        cancel.setMinHeight(dp(40));
        cancel.setPadding(dp(16), 0, dp(16), 0);
        buttons.addView(cancel, new LinearLayout.LayoutParams(-2, dp(40)));
        Button done = actionButton("完成", COLOR_PRIMARY, Color.WHITE);
        done.setOnClickListener(v -> {
            onDone.accept(new HashSet<>(dialogSelectedPackages));
            dialog.dismiss();
        });
        LinearLayout.LayoutParams doneParams = new LinearLayout.LayoutParams(-2, dp(40));
        doneParams.leftMargin = dp(8);
        buttons.addView(done, doneParams);
        root.addView(buttons, matchWrap(0));
        return root;
    }

    private void clearDialogState() {
        dialogAllApps = new ArrayList<>();
        dialogVisibleApps = new ArrayList<>();
        dialogSelectedPackages = null;
        dialogListView = null;
        dialogAdapter = null;
        dialogSearchInput = null;
        dialogFilterButton = null;
        dialogSortButton = null;
        dialogSelectAllButton = null;
        dialogInvertButton = null;
        dialogSortDirectionButton = null;
        if (dialogChoicePopup != null) dialogChoicePopup.dismiss();
        dialogChoicePopup = null;
        dialogEmptyView = null;
        dialogAppsLoaded = false;
        dialogListRefreshGeneration++;
        dialogVisibleOrderSnapshot = null;
    }

    private void loadDialogApps() {
        dialogVisibleOrderSnapshot = null;
        List<ApplicationInfo> refreshed = new ArrayList<>(getPackageManager().getInstalledApplications(0));
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString(FocusRestoreSettings.KEY_ISLAND_APP_CACHE, encodeAppCache(refreshed))
                .apply();
        dialogAllApps = refreshed;
        appLabels.clear();
        for (ApplicationInfo app : refreshed) {
            if (app != null && app.packageName != null) {
                appLabels.put(app.packageName, String.valueOf(app.loadLabel(getPackageManager())));
            }
        }
        dialogAppsLoaded = true;
        filterDialogApps(false);
    }

    private List<ApplicationInfo> readCachedApps() {
        appLabels.clear();
        String encoded = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(FocusRestoreSettings.KEY_ISLAND_APP_CACHE, "");
        List<ApplicationInfo> result = new ArrayList<>();
        if (encoded.length() == 0) return result;
        for (String record : encoded.split("\\n")) {
            String[] fields = record.split(java.util.regex.Pattern.quote(APP_CACHE_SEPARATOR), -1);
            if (fields.length < 3) continue;
            try {
                ApplicationInfo app = new ApplicationInfo();
                app.packageName = fields[0];
                app.name = fields[1];
                app.flags = Integer.parseInt(fields[2]);
                app.enabled = fields.length < 4 || Boolean.parseBoolean(fields[3]);
                appLabels.put(app.packageName, fields[1]);
                result.add(app);
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private String encodeAppCache(List<ApplicationInfo> apps) {
        StringBuilder result = new StringBuilder();
        for (ApplicationInfo app : apps) {
            if (app == null || app.packageName == null) continue;
            String label = String.valueOf(app.loadLabel(getPackageManager()))
                    .replace(APP_CACHE_SEPARATOR, " ").replace('\n', ' ').replace('\r', ' ');
            if (result.length() > 0) result.append('\n');
            result.append(app.packageName).append(APP_CACHE_SEPARATOR)
                    .append(label).append(APP_CACHE_SEPARATOR).append(app.flags)
                    .append(APP_CACHE_SEPARATOR).append(app.enabled);
        }
        return result.toString();
    }

    private void filterDialogApps() {
        filterDialogApps(true);
    }

    private void filterDialogApps(boolean preserveScroll) {
        if (!dialogAppsLoaded || dialogAdapter == null) return;
        final ListView list = dialogListView;
        final long refreshGeneration = ++dialogListRefreshGeneration;
        final int firstVisible = preserveScroll && list != null ? list.getFirstVisiblePosition() : 0;
        View firstChild = preserveScroll && list != null ? list.getChildAt(0) : null;
        final int firstChildTop = firstChild == null ? 0 : firstChild.getTop();
        String query = dialogSearchInput == null ? "" : dialogSearchInput.getText().toString().toLowerCase(Locale.ROOT).trim();
        dialogVisibleApps = new ArrayList<>();
        for (ApplicationInfo app : dialogAllApps) {
            boolean system = (app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            boolean allowedByType = dialogAppFilter == 0 ? (!system || dialogSelectedPackages.contains(app.packageName))
                    : dialogAppFilter == 1 ? !system
                    : dialogAppFilter == 2 ? system : true;
            if (!allowedByType) continue;
            String label = appLabels.get(app.packageName);
            if (label == null) {
                label = String.valueOf(app.loadLabel(getPackageManager()));
                appLabels.put(app.packageName, label);
            }
            if (query.length() > 0 && !label.toLowerCase(Locale.ROOT).contains(query)
                    && !app.packageName.toLowerCase(Locale.ROOT).contains(query)) continue;
            dialogVisibleApps.add(app);
        }
        Collections.sort(dialogVisibleApps, (a, b) -> {
            if (dialogVisibleOrderSnapshot != null) {
                Integer aPosition = dialogVisibleOrderSnapshot.get(a.packageName);
                Integer bPosition = dialogVisibleOrderSnapshot.get(b.packageName);
                if (aPosition != null && bPosition != null && !aPosition.equals(bPosition)) {
                    return aPosition.compareTo(bPosition);
                }
            } else {
                boolean aSelected = dialogSelectedPackages.contains(a.packageName);
                boolean bSelected = dialogSelectedPackages.contains(b.packageName);
                if (aSelected != bSelected) return aSelected ? -1 : 1;
            }
            String aLabel = appLabels.get(a.packageName);
            String bLabel = appLabels.get(b.packageName);
            if (aLabel == null) aLabel = String.valueOf(a.loadLabel(getPackageManager()));
            if (bLabel == null) bLabel = String.valueOf(b.loadLabel(getPackageManager()));
            String aSort = dialogAppSort == 0 ? aLabel : a.packageName;
            String bSort = dialogAppSort == 0 ? bLabel : b.packageName;
            int compared = aSort.compareToIgnoreCase(bSort);
            if (compared == 0) compared = a.packageName.compareToIgnoreCase(b.packageName);
            return dialogDirectionDescending ? -compared : compared;
        });
        dialogAdapter.notifyDataSetChanged();
        boolean empty = dialogVisibleApps.isEmpty();
        dialogListView.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (preserveScroll && !empty && list != null) {
            list.post(() -> {
                if (dialogListView == list && dialogListRefreshGeneration == refreshGeneration
                        && dialogAppsLoaded && !dialogVisibleApps.isEmpty()) {
                    list.setSelectionFromTop(Math.min(firstVisible, dialogVisibleApps.size() - 1), firstChildTop);
                }
            });
        }
        dialogEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) dialogEmptyView.setText(dialogAppsLoaded ? "没有找到匹配的应用" : "尚未加载应用，请点击“刷新”");
        if (dialogSelectAllButton != null) dialogSelectAllButton.setEnabled(!empty);
        if (dialogInvertButton != null) dialogInvertButton.setEnabled(!empty);
        if (dialogSelectAllButton != null) {
            boolean allVisibleSelected = !empty;
            for (ApplicationInfo app : dialogVisibleApps) {
                if (!dialogSelectedPackages.contains(app.packageName)) {
                    allVisibleSelected = false;
                    break;
                }
            }
            dialogSelectAllButton.setText(allVisibleSelected ? "清除" : "全选");
            setButtonIcon(dialogSelectAllButton, allVisibleSelected
                    ? R.drawable.ic_rule_clear_box : R.drawable.ic_rule_select_all);
            dialogSelectAllButton.setContentDescription(allVisibleSelected ? "清除当前结果选择" : "全选当前结果");
        }
    }

    private void directionLabelUpdate() {
        if (dialogSortDirectionButton == null) return;
        setButtonIcon(dialogSortDirectionButton, dialogDirectionDescending
                ? R.drawable.ic_rule_sort_reverse : R.drawable.ic_rule_sort);
        dialogSortDirectionButton.setContentDescription("切换" + (dialogAppSort == 0 ? "应用名" : "包名") + "排序方向 · "
                + (dialogDirectionDescending ? "倒序" : "顺序"));
    }

    private void showPackagePickerChoices(View anchor, String[] options, int selected, IntConsumer onSelected) {
        if (activeDialog == null || activeDialog.getWindow() == null || !anchor.isAttachedToWindow()) return;
        if (dialogChoicePopup != null) dialogChoicePopup.dismiss();
        ListPopupWindow popup = createChoicePopup(anchor, options, selected, onSelected);
        dialogChoicePopup = popup;
        popup.setOnDismissListener(() -> { if (dialogChoicePopup == popup) dialogChoicePopup = null; });
        try {
            popup.show();
            afterShowChoicePopup(popup);
        } catch (RuntimeException unavailable) {
            dialogChoicePopup = null;
            popup.dismiss();
        }
    }

    private void selectVisibleDialogApps() {
        if (dialogSelectedPackages == null) return;
        preserveDialogVisibleOrder();
        int added = 0;
        for (ApplicationInfo app : dialogVisibleApps) {
            if (dialogSelectedPackages.contains(app.packageName)) continue;
            if (dialogSelectedPackages.size() >= InputLimits.MAX_FORCE_PACKAGES) break;
            dialogSelectedPackages.add(app.packageName);
            added++;
        }
        if (added == 0 && !dialogVisibleApps.isEmpty()
                && dialogSelectedPackages.size() >= InputLimits.MAX_FORCE_PACKAGES) {
            showFeedback("最多选择 " + InputLimits.MAX_FORCE_PACKAGES + " 个应用");
        }
        filterDialogApps();
    }

    private void toggleVisibleDialogSelection() {
        if (dialogSelectedPackages == null || dialogVisibleApps.isEmpty()) return;
        boolean allVisibleSelected = true;
        for (ApplicationInfo app : dialogVisibleApps) {
            if (!dialogSelectedPackages.contains(app.packageName)) {
                allVisibleSelected = false;
                break;
            }
        }
        if (allVisibleSelected) clearVisibleDialogApps();
        else selectVisibleDialogApps();
    }

    private void preserveDialogVisibleOrder() {
        if (dialogVisibleOrderSnapshot != null) return;
        dialogVisibleOrderSnapshot = new java.util.HashMap<>();
        for (int index = 0; index < dialogVisibleApps.size(); index++) {
            dialogVisibleOrderSnapshot.put(dialogVisibleApps.get(index).packageName, index);
        }
    }

    private void invertVisibleDialogApps() {
        if (dialogSelectedPackages == null) return;
        preserveDialogVisibleOrder();
        boolean limitReached = false;
        for (ApplicationInfo app : dialogVisibleApps) {
            if (dialogSelectedPackages.contains(app.packageName)) dialogSelectedPackages.remove(app.packageName);
            else if (dialogSelectedPackages.size() < InputLimits.MAX_FORCE_PACKAGES) {
                dialogSelectedPackages.add(app.packageName);
            } else limitReached = true;
        }
        filterDialogApps();
        if (limitReached) {
            showFeedback("最多选择 " + InputLimits.MAX_FORCE_PACKAGES + " 个应用");
        }
    }

    private void clearVisibleDialogApps() {
        if (dialogSelectedPackages == null) return;
        preserveDialogVisibleOrder();
        for (ApplicationInfo app : dialogVisibleApps) dialogSelectedPackages.remove(app.packageName);
        filterDialogApps();
    }

    private Button iconOnlyButton(int icon, String label, Runnable action) {
        Button button = new Button(this);
        flattenButton(button);
        button.setBackgroundColor(Color.TRANSPARENT);
        setButtonIcon(button, icon);
        button.setOnClickListener(view -> action.run());
        button.setContentDescription(label);
        return button;
    }

    private Button textIconButton(int icon, String label, Runnable action) {
        Button button = iconOnlyButton(icon, label, action);
        button.setText(label);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setTextColor(COLOR_TEXT_PRIMARY);
        button.setCompoundDrawablePadding(dp(3));
        button.setPadding(dp(6), 0, dp(8), 0);
        button.setBackground(roundedBg(COLOR_SURFACE_HIGH, 10));
        button.setMinHeight(dp(IslandRuleEditorUi.ACTION_HEIGHT));
        button.setPadding(dp(12), 0, dp(12), 0);
        return button;
    }

    private void setButtonIcon(Button button, int resource) {
        android.graphics.drawable.Drawable icon = getDrawable(resource);
        if (icon == null) return;
        icon = icon.mutate();
        int size = dp(16);
        icon.setBounds(0, 0, size, size);
        icon.setTint(COLOR_TEXT_SECONDARY);
        button.setCompoundDrawables(icon, null, null, null);
        button.setCompoundDrawablePadding(0);
    }

    private final class ForcePackageAdapter extends BaseAdapter {
        public int getCount() { return dialogVisibleApps.size(); }
        public ApplicationInfo getItem(int position) { return dialogVisibleApps.get(position); }
        public long getItemId(int position) { return position; }
        public View getView(int position, View convertView, android.view.ViewGroup parent) {
            LinearLayout row;
            CheckBox choice;
            TextView name;
            TextView packageName;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() == 2
                    && ((LinearLayout) convertView).getChildAt(0) instanceof CheckBox) {
                row = (LinearLayout) convertView;
                choice = (CheckBox) row.getChildAt(0);
                LinearLayout textBox = (LinearLayout) row.getChildAt(1);
                name = (TextView) textBox.getChildAt(0);
                packageName = (TextView) textBox.getChildAt(1);
            } else {
                row = new LinearLayout(SettingsActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPaddingRelative(dp(4), 0, dp(4), 0);
                choice = new CheckBox(SettingsActivity.this);
                choice.setClickable(false);
                choice.setFocusable(false);
                choice.setGravity(Gravity.CENTER);
                choice.setPadding(0, 0, 0, 0);
                choice.setButtonTintList(new ColorStateList(new int[][] {
                        new int[] {android.R.attr.state_checked}, new int[0]},
                        new int[] {COLOR_PRIMARY, COLOR_TEXT_SECONDARY}));
                row.addView(choice, new LinearLayout.LayoutParams(dp(40), dp(48)));
                LinearLayout textBox = new LinearLayout(SettingsActivity.this);
                textBox.setOrientation(LinearLayout.VERTICAL);
                textBox.setPadding(dp(4), dp(8), dp(12), dp(8));
                name = text("", 15, COLOR_TEXT_PRIMARY);
                name.setTypeface(name.getTypeface(), Typeface.BOLD);
                packageName = text("", 12, COLOR_TEXT_SECONDARY);
                textBox.addView(name, matchWrap(1));
                textBox.addView(packageName, matchWrap(0));
                row.addView(textBox, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            ApplicationInfo app = getItem(position);
            String label = appLabels.get(app.packageName);
            if (label == null) {
                label = String.valueOf(app.loadLabel(getPackageManager()));
                appLabels.put(app.packageName, label);
            }
            name.setText(label);
            packageName.setText(app.packageName);
            boolean selected = dialogSelectedPackages.contains(app.packageName);
            choice.setChecked(selected);
            row.setBackground(roundedBg(selected ? COLOR_PRIMARY_LIGHT : COLOR_SURFACE, 12));
            row.setElevation(0);
            row.setContentDescription((selected ? "已选 " : "未选 ") + label + " · " + app.packageName);
            android.view.ViewGroup.LayoutParams params = row.getLayoutParams();
            if (params instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) params).setMargins(0, dp(3), 0, dp(3));
            }
            return row;
        }
    }

    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setHint(hint);
        e.setTextColor(COLOR_TEXT_PRIMARY);
        e.setHintTextColor(COLOR_TEXT_SECONDARY);
        e.setPadding(dp(12), 0, dp(12), 0);
        styleControlSurface(e);
        return e;
    }

    private void addPageTextWatcher(EditText field, TextWatcher watcher) {
        field.addTextChangedListener(watcher);
        pageListenerCleanup.add(() -> field.removeTextChangedListener(watcher));
    }

    /** Keeps a separator field's pending value in sync and saves after typing settles. */
    private TextWatcher separatorWatcher(EditText field, boolean general) {
        return new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (general) pendingGeneralSeparator = s.toString();
                else pendingSideSeparator = s.toString();
                if (field.hasFocus()) scheduleTextSave();
            }
            public void afterTextChanged(Editable s) { }
        };
    }

    /**
     * 文本输入合并保存。
     *
     * <p>真机 0.37.1 日志显示逐字符提交：7 秒窗口内最多 57 次 {@code settings save queued}（本次日志
     * 共 66 次），并逐字符把 {@code islandSideSeparator} 落盘成 {@code '的*@&@*…} 这类半截值。
     * 这里把文本框输入合并成停止输入后 400ms 提交一次；{@code onPause} 强制冲刷，保证离开页面前
     * 最后一次输入不会丢，{@code onDestroy} 丢弃已不可能再提交的回调。
     */
    private void scheduleTextSave() {
        textSavePending = true;
        textSaveHandler.removeCallbacks(textSaveRunnable);
        textSaveHandler.postDelayed(textSaveRunnable, TEXT_SAVE_DEBOUNCE_MS);
    }

    /** 立即提交尚未落盘的文本输入；无待提交内容时不做任何事。 */
    private void flushTextSave() {
        if (!textSavePending) return;
        textSaveHandler.removeCallbacks(textSaveRunnable);
        textSavePending = false;
        saveSettings();
    }

    private void loadSettings() {
        settings = FocusRestoreSettings.fromPreferences(preferences);
        savedHookMode = settings.hookMode;
        android.util.Log.i(TAG, "settings loaded " + settings.describe());
        applySettingsSnapshot(settings);
        DesktopIconController.sync(this, settings.showDesktopIcon, settings.useLegacyLogo);
    }

    private void applySettingsSnapshot(FocusRestoreSettings settings) {
        this.settings = settings;
        pendingHookMode = settings.hookMode;
        pendingManual = settings.limitWidth;
        pendingWidthDp = settings.widthDp;
        pendingWidthLandscapeDp = settings.widthLandscapeDp;
        pendingSpecialBannerNormalBackground = settings.specialBannerNormalBackground;
        pendingAdvancedMaterialEnabled = settings.advancedMaterialEnabled;
        pendingMediaFocusEnabled = settings.mediaFocusEnabled;
        pendingMediaFocusNativeBanner = settings.mediaFocusNativeBanner;
        pendingMediaFocusCastPicker = settings.mediaFocusCastPicker;
        pendingMediaFocusCastDirect = settings.mediaFocusCastDirect;
        pendingHideTimeNormal = settings.hideTimeNormal;
        pendingHideTimeMedia = settings.hideTimeMedia;
        pendingHideTimeDevice = settings.hideTimeDevice;
        pendingMediaBriefDisplay = settings.mediaBriefDisplay;
        pendingMediaBriefFields = new java.util.ArrayList<>(settings.mediaBriefFields);
        pendingInterceptElementAnimation = settings.interceptElementAnimation;
        pendingDelayMs = settings.marqueeDelayMs;
        pendingCompatRetry = settings.compatRetry;
        pendingMarqueeBounce = settings.marqueeBounce;
        pendingMarqueeUpdateOptimization = settings.marqueeUpdateOptimization;
        pendingIslandCompat = settings.islandCompat;
        pendingIslandRichText = settings.islandRichText;
        pendingIslandTextMode = settings.islandTextMode;
        pendingFocusMaxDisplaySeconds = settings.focusMaxDisplaySeconds;
        pendingShowExpiredFocusIcon = settings.showExpiredFocusIcon;
        pendingShowDesktopIcon = settings.showDesktopIcon;
        pendingUseLegacyLogo = settings.useLegacyLogo;
        if (showDesktopIconSwitch != null) {
            showDesktopIconSwitch.setChecked(pendingShowDesktopIcon);
        }
        if (useLegacyLogoSwitch != null) useLegacyLogoSwitch.setChecked(pendingUseLegacyLogo);
        pendingDisableIslandProperty = settings.disableIslandProperty;
        pendingDisableIslandFeatureCache = settings.disableIslandFeatureCache;
        pendingAllowFocusClick = settings.allowFocusClick;
        pendingHideNotificationIcons = settings.hideNotificationIcons;
        pendingShowFocusDivider = settings.showFocusDivider;
        pendingFocusIconSizeDp = settings.focusIconSizeDp;
        pendingAdaptiveSmallIconCoverage = settings.adaptiveSmallIconCoverage;
        pendingAdaptiveSmallIconRadius = settings.adaptiveSmallIconRadius;
        pendingIconDominantColorPercent = settings.iconDominantColorPercent;
        pendingFocusIconTextGapDp = settings.focusIconTextGapDp;
        pendingFocusDividerStartDp = settings.focusDividerStartDp;
        pendingFocusDividerEndDp = settings.focusDividerEndDp;
        pendingFocusDividerWidthDp = settings.focusDividerWidthDp;
        pendingFocusDividerStyle = settings.focusDividerStyle;

        pendingTintIslandIcon = settings.tintIslandIcon;
        pendingAutoFallbackSmallIcon = settings.autoFallbackSmallIcon;
        pendingSkipUnadaptedColorSmallIcon = settings.skipUnadaptedColorSmallIcon;
        pendingUseSmallIconFallback = settings.useSmallIconFallback;
        pendingFocusIconPriority = settings.focusIconPriority;
        pendingTintDeviceIcon = settings.tintDeviceIcon;
        pendingNotificationRowClickFallback = settings.notificationRowClickFallback;
        pendingIndependentFocusBanner = settings.independentFocusBanner;
        pendingLongPressNotificationRowClick = settings.longPressNotificationRowClick;
        pendingLongPressSeconds = settings.longPressSeconds;
        pendingFocusSwipeEnabled = settings.focusSwipeEnabled;
        pendingAdaptiveFocusWidth = settings.adaptiveFocusWidth;
        pendingCustomTouchWidth = settings.customTouchWidth;
        pendingTouchWidthDp = settings.touchWidthDp;
        pendingTouchWidthLandscapeDp = settings.touchWidthLandscapeDp;
        pendingGeneralSeparator = settings.islandGeneralSeparator;
        pendingSideSeparator = settings.islandSideSeparator;
        pendingForcePackages = new HashSet<>(settings.islandForcePackages);
        pendingTimeoutExemptPackages = new HashSet<>(settings.focusTimeoutExemptPackages);
    }

    private void captureCurrentInputs() {
        if (generalSeparatorInput != null) pendingGeneralSeparator = generalSeparatorInput.getText().toString();
        if (sideSeparatorInput != null) pendingSideSeparator = sideSeparatorInput.getText().toString();
        if (focusMaxDisplayInput != null) {
            pendingFocusMaxDisplaySeconds = FocusRestoreSettings.parseMaxDisplaySeconds(
                    focusMaxDisplayInput.getText().toString(), pendingFocusMaxDisplaySeconds);
        }
    }

    /** The whole screen state as a named snapshot; call {@link FocusRestoreSettings.Editor#build()}. */
    private FocusRestoreSettings.Editor pendingSettings() {
        return FocusRestoreSettings.edit()
                .hookMode(pendingHookMode)
                .limitWidth(pendingManual)
                .widthDp(pendingWidthDp)
                .widthLandscapeDp(pendingWidthLandscapeDp)
                .specialBannerNormalBackground(pendingSpecialBannerNormalBackground)
                .advancedMaterialEnabled(pendingAdvancedMaterialEnabled)
                .mediaFocusEnabled(pendingMediaFocusEnabled)
                .mediaFocusNativeBanner(pendingMediaFocusNativeBanner)
                .mediaFocusCastPicker(pendingMediaFocusCastPicker)
                .mediaFocusCastDirect(pendingMediaFocusCastDirect)
                .hideTimeNormal(pendingHideTimeNormal)
                .hideTimeMedia(pendingHideTimeMedia)
                .hideTimeDevice(pendingHideTimeDevice)
                .mediaBriefDisplay(pendingMediaBriefDisplay)
                .mediaBriefFields(pendingMediaBriefFields)
                .interceptElementAnimation(pendingInterceptElementAnimation)
                .marqueeDelayMs(pendingDelayMs)
                .compatRetry(pendingCompatRetry)
                .marqueeBounce(pendingMarqueeBounce)
                .marqueeUpdateOptimization(pendingMarqueeUpdateOptimization)
                .islandCompat(pendingIslandCompat)
                .islandRichText(pendingIslandRichText)
                .disableIslandProperty(pendingDisableIslandProperty)
                .disableIslandFeatureCache(pendingDisableIslandFeatureCache)
                .allowFocusClick(pendingAllowFocusClick)
                .hideNotificationIcons(pendingHideNotificationIcons)
                .showFocusDivider(pendingShowFocusDivider)
                .focusIconSizeDp(pendingFocusIconSizeDp)
                .adaptiveSmallIconCoverage(pendingAdaptiveSmallIconCoverage)
                .adaptiveSmallIconRadius(pendingAdaptiveSmallIconRadius)
                .iconDominantColorPercent(pendingIconDominantColorPercent)
                .focusIconTextGapDp(pendingFocusIconTextGapDp)
                .focusDividerStartDp(pendingFocusDividerStartDp)
                .focusDividerEndDp(pendingFocusDividerEndDp)
                .focusDividerWidthDp(pendingFocusDividerWidthDp)
                .focusDividerStyle(pendingFocusDividerStyle)
                .tintIslandIcon(pendingTintIslandIcon)
                .autoFallbackSmallIcon(pendingAutoFallbackSmallIcon)
                .skipUnadaptedColorSmallIcon(pendingSkipUnadaptedColorSmallIcon)
                .useSmallIconFallback(pendingUseSmallIconFallback)
                .focusIconPriority(pendingFocusIconPriority)
                .tintDeviceIcon(pendingTintDeviceIcon)
                .notificationRowClickFallback(pendingNotificationRowClickFallback)
                .independentFocusBanner(pendingIndependentFocusBanner)
                .longPressNotificationRowClick(pendingLongPressNotificationRowClick)
                .longPressSeconds(pendingLongPressSeconds)
                .focusSwipeEnabled(pendingFocusSwipeEnabled)
                .adaptiveFocusWidth(pendingAdaptiveFocusWidth)
                .customTouchWidth(pendingCustomTouchWidth)
                .touchWidthDp(pendingTouchWidthDp)
                .touchWidthLandscapeDp(pendingTouchWidthLandscapeDp)
                .islandTextMode(pendingIslandTextMode)
                .focusMaxDisplaySeconds(pendingFocusMaxDisplaySeconds)
                .showExpiredFocusIcon(pendingShowExpiredFocusIcon)
                .showDesktopIcon(pendingShowDesktopIcon)
                .useLegacyLogo(pendingUseLegacyLogo)
                .islandGeneralSeparator(pendingGeneralSeparator)
                .islandSideSeparator(pendingSideSeparator)
                .islandForcePackages(pendingForcePackages)
                .focusTimeoutExemptPackages(pendingTimeoutExemptPackages);
    }

    private void saveSettings() {
        if (destroyed || rebuildingPage || importSaveGeneration >= 0L) return;
        captureCurrentInputs();
        settings = pendingSettings().build();
        pendingForcePackages = new HashSet<>(settings.islandForcePackages);
        updateForcePackagesButton();
        pendingTimeoutExemptPackages = new HashSet<>(settings.focusTimeoutExemptPackages);
        updateTimeoutExemptButton();
        queueSettingsSave(settings);
    }

    private long queueSettingsSave(FocusRestoreSettings snapshot) {
        long generation;
        synchronized (STORE_WRITE_LOCK) {
            generation = settingsGeneration = nextSettingsGenerationLocked();
        }
        synchronized (saveLock) {
            queuedSettings = snapshot;
            queuedSettingsGeneration = generation;
            if (saveWorkerRunning) return generation;
            saveWorkerRunning = true;
        }
        android.util.Log.i(TAG, "settings save queued generation=" + generation + " "
                + snapshot.describe());
        Future<?> future = saveExecutor.submit(this::drainSettingsSaves);
        synchronized (saveLock) {
            saveFuture = future;
        }
        return generation;
    }

    private void drainSettingsSaves() {
        while (true) {
            FocusRestoreSettings snapshot;
            long generation;
            synchronized (saveLock) {
                snapshot = queuedSettings;
                generation = queuedSettingsGeneration;
                queuedSettings = null;
                if (snapshot == null) {
                    saveWorkerRunning = false;
                    return;
                }
            }
            boolean credentialSaved;
            boolean hookSaved;
            boolean stale;
            synchronized (STORE_WRITE_LOCK) {
                long persisted = Math.max(FocusRestoreSettings.generation(preferences),
                        FocusRestoreSettings.generation(hookPreferences));
                stale = persisted > generation;
                if (stale) {
                    credentialSaved = false;
                    hookSaved = false;
                } else {
                    credentialSaved = saveSnapshotToStore(snapshot, preferences, generation, "credential");
                    hookSaved = saveSnapshotToStore(snapshot, hookPreferences, generation, "deviceProtected");
                }
            }
            android.util.Log.i(TAG, "settings saved generation=" + generation
                    + " stale=" + stale + " credential=" + credentialSaved
                    + " deviceProtected=" + hookSaved + " " + snapshot.describe());
            final boolean success = credentialSaved && hookSaved;
            final boolean skipped = stale;
            runOnUiThread(() -> {
                if (destroyed) return;
                // 仅跟随双存储已保存的模式，恢复或手动切换失败时仍按原保存值提示。
                if (success && savedHookMode != snapshot.hookMode) {
                    savedHookMode = snapshot.hookMode;
                    refreshOsCompatibilityNotice();
                }
                // 排队到主线程后必须重查代次，旧保存结果不能盖掉导入结果。
                if (generation == importSaveGeneration) {
                    importSaveGeneration = -1L;
                    SettingsRestoreCoordinator.SettingsWrite actual = new SettingsRestoreCoordinator.SettingsWrite(
                            generation, credentialSaved, hookSaved, skipped);
                    SettingsRestoreCoordinator.Outcome outcome = restore.settingsSaveFinished(
                            restoreToken, actual, settingsGeneration, persistedGeneration());
                    if (outcome == null) return;
                    boolean launcherSynced = outcome.completion
                            != SettingsRestoreCoordinator.Completion.SETTINGS_SAVED
                            || DesktopIconController.sync(this, settings.showDesktopIcon,
                                    settings.useLegacyLogo);
                    String message;
                    switch (outcome.completion) {
                        case SETTINGS_SUPERSEDED:
                            message = "导入配置已被更新的设置替代，请检查当前配置。";
                            break;
                        case SETTINGS_SAVED:
                            message = launcherSynced
                                    ? "配置已导入并保存，请重启系统界面生效。"
                                    : "配置已保存，但桌面图标更新失败；请重新打开设置页重试。";
                            break;
                        default:
                            message = "配置保存失败，可能部分生效。请检查存储状态后重试。";
                            break;
                    }
                    if (outcome.completion != SettingsRestoreCoordinator.Completion.SETTINGS_SAVED
                            && outcome.rules != null && outcome.rules.changed && archiveWarning(outcome.rules).isEmpty()) {
                        message += " 规则已替换。";
                    }
                    finishBackup(message + archiveWarning(outcome.rules), true);
                    maybeRequestArchiveAuthorization();
                    return;
                }
                synchronized (saveLock) {
                    if (generation != settingsGeneration || queuedSettings != null) return;
                }
                if (!skipped) {
                    if (success) {
                        boolean launcherSynced = DesktopIconController.sync(this,
                                snapshot.showDesktopIcon, snapshot.useLegacyLogo);
                        showFeedback(launcherSynced ? "设置已保存，请重启系统界面生效"
                                : "设置已保存，但桌面图标更新失败；请重新打开设置页重试");
                    } else {
                        showFeedback("设置保存失败，请检查存储状态后重试");
                    }
                }
            });
        }
    }

    private boolean saveSnapshotToStore(FocusRestoreSettings snapshot, SharedPreferences store,
            long generation, String storage) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                if (snapshot.save(store, generation)) return true;
            } catch (RuntimeException failure) {
                android.util.Log.e(TAG, "settings commit failed storage=" + storage
                        + " generation=" + generation + " attempt=" + attempt, failure);
            }
        }
        return false;
    }

    private void markPending() {
        refreshDefaultActions();
        saveSettings();
    }

    private void showFeedback(String message) {
        if (feedbackToast != null) feedbackToast.cancel();
        feedbackToast = Toast.makeText(this, message, Toast.LENGTH_SHORT);
        feedbackToast.show();
    }

    private void showAdaptiveSmallIconThresholds() {
        if (destroyed || isFinishing() || activeDialog != null) return;
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        panel.setForceDarkAllowed(false);
        panel.setPadding(dp(20), dp(18), dp(16), dp(16));
        TextView title = text("图标识别阈值", 18, COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        panel.addView(title, matchWrap(dp(8)));
        addSettingSummary(panel, "自适应小图标的覆盖率和半径须同时满足。");
        SeekBar coverage = smallIconPercentSlider(panel, "最低不透明覆盖率",
                FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_COVERAGE, pendingAdaptiveSmallIconCoverage);
        SeekBar radius = smallIconPercentSlider(panel, "中心不透明区域半径",
                FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_RADIUS, pendingAdaptiveSmallIconRadius);
        SeekBar dominant = smallIconPercentSlider(panel, "单色主色占比",
                FocusRestoreSettings.MIN_ICON_DOMINANT_COLOR_PERCENT, pendingIconDominantColorPercent);
        addSettingSummary(panel, "数值越高，越容易识别为彩色。用于超级岛图标和满足实心判定的通知小图标。");

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button reset = actionButton("恢复默认", Color.TRANSPARENT, COLOR_PRIMARY);
        reset.setOnClickListener(view -> {
            coverage.setProgress(FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE
                    - FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_COVERAGE);
            radius.setProgress(FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS
                    - FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_RADIUS);
            dominant.setProgress(FocusRestoreSettings.DEFAULT_ICON_DOMINANT_COLOR_PERCENT
                    - FocusRestoreSettings.MIN_ICON_DOMINANT_COLOR_PERCENT);
        });
        actions.addView(reset, new LinearLayout.LayoutParams(-2, dp(40)));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
        Button cancel = actionButton("取消", Color.TRANSPARENT, COLOR_TEXT_SECONDARY);
        cancel.setOnClickListener(view -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, dp(40)));
        Button apply = actionButton("应用", COLOR_PRIMARY, Color.WHITE);
        // 底部有三个操作，缩小横向留白以适配窄屏和大字号。
        for (Button button : new Button[]{reset, cancel, apply}) {
            button.setPaddingRelative(dp(10), 0, dp(10), 0);
        }
        apply.setOnClickListener(view -> {
            pendingAdaptiveSmallIconCoverage = coverage.getProgress()
                    + FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_COVERAGE;
            pendingAdaptiveSmallIconRadius = radius.getProgress()
                    + FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_RADIUS;
            pendingIconDominantColorPercent = dominant.getProgress()
                    + FocusRestoreSettings.MIN_ICON_DOMINANT_COLOR_PERCENT;
            dialog.dismiss();
            markPending();
        });
        LinearLayout.LayoutParams applyParams = new LinearLayout.LayoutParams(-2, dp(40));
        applyParams.setMarginStart(dp(8));
        actions.addView(apply, applyParams);
        panel.addView(actions, matchWrap(dp(12)));

        activeDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (activeDialog == dialog) activeDialog = null;
        });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        dialog.setContentView(scroll);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (window != null) {
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.86f);
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private SeekBar smallIconPercentSlider(LinearLayout panel, String label, int min, int value) {
        LinearLayout row = valueRow(label, value + "%");
        TextView valueLabel = (TextView) row.getChildAt(1);
        panel.addView(row, matchWrap(dp(8)));
        SeekBar slider = new SeekBar(this);
        styleSeekBar(slider);
        slider.setContentDescription(label);
        slider.setMax(100 - min);
        slider.setProgress(value - min);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                valueLabel.setText((progress + min) + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        panel.addView(slider, matchWrap(dp(2)));
        panel.addView(rangeRow(min + "%", "100%"), matchWrap(dp(4)));
        return slider;
    }

    private LinearLayout valueRow(String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(label, 15, COLOR_TEXT_PRIMARY),
                new LinearLayout.LayoutParams(0, -2, 1f));
        TextView val = text(value, 13, COLOR_PRIMARY);
        val.setPadding(dp(4), 0, dp(4), 0);
        val.setSingleLine(true);
        val.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(val, new LinearLayout.LayoutParams(numericValueWidth(val), ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private int numericValueWidth(TextView valueView) {
        // 两页共用最长合法显示值的文字宽度，避免随数值变化跳动；按当前字号测量。
        String[] widestValues = {"跟随系统", "不限制", "1600 dp", "-24 dp",
                "10.0 秒", "3599.99 秒", "3600 秒"};
        float textWidth = 0f;
        for (String candidate : widestValues) {
            textWidth = Math.max(textWidth, valueView.getPaint().measureText(candidate));
        }
        return (int) Math.ceil(textWidth) + valueView.getPaddingStart() + valueView.getPaddingEnd();
    }

    /** 默认操作沿用对应设置的启用条件；颜色反映真实配置，滑动和恢复后同步更新。 */
    private TextView defaultAction(String caption, String label, Runnable reset,
            BooleanSupplier selected, BooleanSupplier enabled) {
        TextView action = text(caption, 12, COLOR_TEXT_PRIMARY);
        action.setGravity(Gravity.CENTER);
        action.setMinimumHeight(dp(32));
        action.setPadding(dp(8), 0, dp(8), 0);
        action.setContentDescription(label + "，设为" + caption);
        Runnable refresh = () -> {
            action.setTextColor(selected.getAsBoolean() ? COLOR_PRIMARY : COLOR_TEXT_PRIMARY);
            action.setSelected(selected.getAsBoolean());
            setControlEnabled(action, enabled.getAsBoolean());
        };
        defaultActionRefreshers.add(refresh);
        action.setOnClickListener(view -> {
            if (!enabled.getAsBoolean()) return;
            reset.run();
            markPending();
        });
        refresh.run();
        return action;
    }

    private void addDefaultRange(LinearLayout panel, String left, String right, String label,
            Runnable reset, BooleanSupplier selected, BooleanSupplier enabled) {
        LinearLayout row = rangeRow(left, right);
        row.addView(defaultAction("默认", label, reset, selected, enabled), 1);
        panel.addView(row, matchWrap(dp(4)));
    }

    private void refreshDefaultActions() {
        for (Runnable refresh : defaultActionRefreshers) refresh.run();
    }

    private LinearLayout rangeRow(String left, String right) {
        LinearLayout row = new LinearLayout(this);
        row.addView(text(left, 12, COLOR_TEXT_SECONDARY),
                new LinearLayout.LayoutParams(0, -2, 1f));
        TextView r = text(right, 12, COLOR_TEXT_SECONDARY);
        r.setGravity(Gravity.END);
        row.addView(r, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }
    Drawable roundedBg(int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp((int) radiusDp));
        return drawable;
    }

    private void flattenButton(View button) {
        if (button == null) return;
        button.setElevation(0);
        button.setTranslationZ(0f);
        if (Build.VERSION.SDK_INT >= 21) button.setStateListAnimator(null);
    }

    /** 单选设置项：普通按钮，外观沿用原单选项的整行样式，点击打开系统列表弹层。 */
    private final class ChoiceButton extends Button {
        private final String label;
        private final String[] options;
        private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint valuePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path indicatorPath = new Path();
        private int selectedPosition;
        private IntConsumer onSelected;
        private ListPopupWindow popup;

        ChoiceButton(String label, String[] options, int initialPosition, IntConsumer onSelected) {
            super(SettingsActivity.this);
            if (options == null || options.length == 0) throw new IllegalArgumentException("empty choice options");
            this.label = label;
            this.options = options.clone();
            this.onSelected = onSelected;
            labelPaint.setColor(COLOR_TEXT_PRIMARY);
            labelPaint.setTextSize(sp(15));
            valuePaint.setColor(COLOR_TEXT_SECONDARY);
            valuePaint.setTextSize(sp(14));
            indicatorPaint.setColor(COLOR_TEXT_SECONDARY);
            setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
            setPadding(dp(12), dp(8), dp(12), dp(8));
            float textHeight = Math.max(labelPaint.descent() - labelPaint.ascent(),
                    valuePaint.descent() - valuePaint.ascent());
            int minHeight = Math.max(dp(52), (int) Math.ceil(textHeight) + getPaddingTop() + getPaddingBottom());
            setMinHeight(minHeight);
            setMinimumHeight(minHeight);
            setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            setSaveEnabled(false);
            setFocusable(true);
            flattenButton(this);
            setSelectedPosition(initialPosition);
            setOnClickListener(view -> showOptions());
        }

        void setSelectedPosition(int position) {
            if (position < 0 || position >= options.length) position = 0;
            selectedPosition = position;
            setContentDescription(label + "，" + options[position]);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float centerY = getHeight() / 2f;
            float labelBaseline = centerY - (labelPaint.ascent() + labelPaint.descent()) / 2f;
            float valueBaseline = centerY - (valuePaint.ascent() + valuePaint.descent()) / 2f;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float indicatorWidth = dp(12);
            float gap = dp(6);
            float startX = getPaddingLeft();
            float endX = getWidth() - getPaddingRight();
            drawIndicator(canvas, rtl ? startX : endX - indicatorWidth, centerY, indicatorWidth);
            float textStart = rtl ? startX + indicatorWidth + gap : startX;
            float textEnd = rtl ? endX : endX - indicatorWidth - gap;
            float available = Math.max(0, textEnd - textStart);
            // 沿用原单选项的左右分栏：标签在起始侧，当前值靠近指示器；空间不足时各自省略。
            CharSequence value = TextUtils.ellipsize(options[selectedPosition], valuePaint,
                    available * 0.6f, TextUtils.TruncateAt.END);
            float valueWidth = valuePaint.measureText(value.toString());
            float labelMax = Math.max(0, available - valueWidth - gap);
            CharSequence title = TextUtils.ellipsize(label, labelPaint, labelMax, TextUtils.TruncateAt.END);
            float titleWidth = labelPaint.measureText(title.toString());
            canvas.drawText(title.toString(), rtl ? textEnd - titleWidth : textStart,
                    labelBaseline, labelPaint);
            canvas.drawText(value.toString(), rtl ? textStart : textEnd - valueWidth,
                    valueBaseline, valuePaint);
        }

        private void drawIndicator(Canvas canvas, float left, float centerY, float width) {
            float centerX = left + width / 2f;
            float half = dp(4);
            float gap = dp(2);
            float triangle = dp(4);
            indicatorPath.rewind();
            indicatorPath.moveTo(centerX, centerY - gap - triangle);
            indicatorPath.lineTo(centerX - half, centerY - gap);
            indicatorPath.lineTo(centerX + half, centerY - gap);
            indicatorPath.close();
            indicatorPath.moveTo(centerX - half, centerY + gap);
            indicatorPath.lineTo(centerX + half, centerY + gap);
            indicatorPath.lineTo(centerX, centerY + gap + triangle);
            indicatorPath.close();
            canvas.drawPath(indicatorPath, indicatorPaint);
        }

        private float sp(int value) {
            return value * getResources().getDisplayMetrics().scaledDensity;
        }

        private void showOptions() {
            if (!isEnabled() || onSelected == null || !isAttachedToWindow()) return;
            dismissPopup();
            ListPopupWindow menu = createChoicePopup(this, options, selectedPosition, position -> {
                if (popup == null || !isEnabled() || onSelected == null) return;
                boolean changed = position != selectedPosition;
                IntConsumer listener = onSelected;
                setSelectedPosition(position);
                dismissPopup();
                if (changed) listener.accept(position);
            });
            popup = menu;
            menu.setOnDismissListener(() -> { if (popup == menu) popup = null; });
            try {
                menu.show();
                afterShowChoicePopup(menu);
            } catch (RuntimeException unavailable) {
                popup = null;
                menu.dismiss();
            }
        }

        private void dismissPopup() {
            ListPopupWindow menu = popup;
            popup = null;
            if (menu != null) menu.dismiss();
        }

        void clearOptionListener() {
            setOnClickListener(null);
            onSelected = null;
            dismissPopup();
        }

        @Override public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (!enabled) dismissPopup();
        }

        @Override protected void onDetachedFromWindow() {
            dismissPopup();
            super.onDetachedFromWindow();
        }
    }

    ListPopupWindow createChoicePopup(View anchor, String[] options, int selected, IntConsumer onSelected) {
        ListPopupWindow menu = new ListPopupWindow(this);
        menu.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return options.length; }
            @Override public String getItem(int position) { return options[position]; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView item = recycled instanceof TextView ? (TextView) recycled : new TextView(SettingsActivity.this);
                item.setText(options[position]);
                item.setTextColor(position == selected ? COLOR_PRIMARY : COLOR_TEXT_PRIMARY);
                item.setGravity(Gravity.CENTER);
                item.setPadding(dp(16), dp(8), dp(16), dp(8));
                item.setMinHeight(dp(48));
                item.setTypeface(null, position == selected ? Typeface.BOLD : Typeface.NORMAL);
                return item;
            }
        });
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(14f * getResources().getDisplayMetrics().scaledDensity);
        paint.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
        float widest = 0;
        for (String option : options) widest = Math.max(widest, paint.measureText(option));
        int width = Math.min(Math.max(1, getResources().getDisplayMetrics().widthPixels - dp(32)),
                Math.max(dp(48), (int) Math.ceil(widest) + dp(32)));
        int height = Math.min(dp(48) * options.length + dp(8),
                getResources().getDisplayMetrics().heightPixels / 2);
        menu.setAnchorView(anchor);
        menu.setModal(true);
        menu.setDropDownGravity(Gravity.END);
        menu.setVerticalOffset(dp(4));
        menu.setWidth(width);
        menu.setHeight(height);
        menu.setBackgroundDrawable(roundedBg(COLOR_SURFACE_HIGH, 12));
        // 与 PopupMenu 类似的淡入和轻微缩放，替代默认的下拉展开位移。
        menu.setAnimationStyle(R.style.FocusRestorePopupAnimation);
        menu.setOnItemClickListener((parent, view, position, id) -> onSelected.accept(position));
        return menu;
    }

    void afterShowChoicePopup(ListPopupWindow menu) {
        ListView list = menu.getListView();
        if (list == null) return;
        list.setPadding(0, dp(4), 0, dp(4));
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
    }

    private ChoiceButton choiceButton(String label, String[] options, int selected, IntConsumer onSelected) {
        return new ChoiceButton(label, options, selected, onSelected);
    }
    private void selectBannerBackground(boolean solid) {
        if (pendingSpecialBannerNormalBackground == solid) return;
        pendingSpecialBannerNormalBackground = solid;
        updateExperimentalControls();
        markPending();
    }

    private void selectMediaFocusClick(boolean castDirect) {
        if (pendingMediaFocusCastDirect == castDirect) return;
        pendingMediaFocusCastDirect = castDirect;
        markPending();
    }

    private void syncMediaFocusClickField() {
        if (mediaFocusClickField == null) return;
        mediaFocusClickField.setSelectedPosition(pendingMediaFocusCastDirect ? 1 : 0);
    }

    private void selectMediaFocusCastPicker(int picker) {
        int normalized = FocusRestoreSettings.normalizeCastPicker(picker);
        if (pendingMediaFocusCastPicker == normalized) return;
        pendingMediaFocusCastPicker = normalized;
        markPending();
    }

    private void syncMediaFocusCastPickerField() {
        if (mediaFocusCastPickerField == null) return;
        mediaFocusCastPickerField.setSelectedPosition(
                pendingMediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY ? 0 : 1);
    }

    private void syncBannerBackgroundField() {
        if (bannerBackgroundField == null) return;
        bannerBackgroundField.setSelectedPosition(pendingSpecialBannerNormalBackground ? 0 : 1);
    }

    private TextView createModeButton(String label, int mode) {
        TextView button = text(label, 14, COLOR_TEXT_SECONDARY);
        button.setMinHeight(dp(40));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setFocusable(true);
        button.setOnClickListener(view -> selectHookMode(mode));
        return button;
    }

    private void selectHookMode(int mode) {
        if (pendingHookMode == mode) {
            // 保存失败时提示仍在，允许点击调整后重试写入。
            if (savedHookMode != mode) markPending();
            return;
        }
        if (modeGroup != null) {
            TransitionManager.endTransitions(modeGroup);
            Fade fade = new Fade();
            fade.setDuration(120L);
            TransitionManager.beginDelayedTransition(modeGroup, fade);
            // 换入展示选项，让 Fade 捕获过渡。
            os3ModeButton.setOnClickListener(null);
            os4ModeButton.setOnClickListener(null);
            modeGroup.removeAllViews();
            os3ModeButton = createModeButton("HyperOS 3", FocusRestoreSettings.HOOK_MODE_OS3);
            os4ModeButton = createModeButton("HyperOS 4", FocusRestoreSettings.HOOK_MODE_OS4);
            modeGroup.addView(os3ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
            modeGroup.addView(os4ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        pendingHookMode = mode;
        updateModeButtons();
        markPending();
    }

    private void updateModeButtons() {
        styleModeButton(os3ModeButton, pendingHookMode == FocusRestoreSettings.HOOK_MODE_OS3);
        styleModeButton(os4ModeButton, pendingHookMode == FocusRestoreSettings.HOOK_MODE_OS4);
        updateModeSpecificControls();
    }
    private void updateModeSpecificControls() {
        boolean os4 = pendingHookMode == FocusRestoreSettings.HOOK_MODE_OS4;
        setModeSpecificSwitchEnabled(hideNotificationIconsSwitch, os4);
        setModeSpecificSwitchEnabled(interceptElementAnimationSwitch, !os4);
        setModeSpecificSwitchEnabled(showFocusDividerSwitch, true);
        // 保留容器只对 OS4 的左侧图标容器有意义，并且必须依附于总隐藏开关。
        updateExperimentalControls();
    }

    private void setModeSpecificSwitchEnabled(Switch control, boolean enabled) {
        if (control == null) return;
        control.setEnabled(enabled);
        control.setAlpha(enabled ? 1f : 0.42f);
    }

    private void updateFocusDividerControls() {
        if (focusDividerOptionsPanel == null) return;
        if (dividerSummary != null) dividerSummary.setText(pendingShowFocusDivider
                ? "样式与尺寸仅影响时间和焦点之间的分隔线；启用隐藏时间时，该分隔线也会隐藏。"
                : "需先开启“显示焦点分隔线”，才能调整下方样式与尺寸；关闭后保留配置。");
        focusDividerOptionsPanel.setAlpha(pendingShowFocusDivider ? 1f : 0.42f);
        setChildrenEnabled(focusDividerOptionsPanel, pendingShowFocusDivider);
    }

    private void setChildrenEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                setChildrenEnabled(group.getChildAt(index), enabled);
            }
        }
    }

    private void setControlEnabled(View control, boolean enabled) {
        if (control == null) return;
        control.setEnabled(enabled);
        control.setAlpha(enabled ? 1f : 0.42f);
    }

    private void styleModeButton(TextView button, boolean selected) {
        if (button == null) return;
        button.setSelected(selected);
        button.setContentDescription(button.getText() + (selected ? "，已选择" : "，未选择"));
        button.setTextColor(selected ? COLOR_PRIMARY : COLOR_TEXT_SECONDARY);
        button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        button.setBackground(roundedBg(selected ? COLOR_PRIMARY_LIGHT : Color.TRANSPARENT, 8));
    }
    /**
     * 统一输入框的外观，与系统版本切换按钮同一套视觉：
     * {@code COLOR_SURFACE_HIGH} 底色、12dp 圆角、40dp 高。
     */
    private void styleControlSurface(View control) {
        if (control == null) return;
        control.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        control.setMinimumHeight(dp(40));
    }

    /** Icon for a navigation page; the mapping lives in one place now that there are three pages. */
    private static int navIcon(int page, boolean active) {
        if (page == 0) return active ? R.drawable.nav_home_on : R.drawable.nav_home_off;
        if (page == 1) return active ? R.drawable.nav_advanced_on : R.drawable.nav_advanced_off;
        return active ? R.drawable.nav_about_on : R.drawable.nav_about_off;
    }

    private static String navName(int page) {
        return page == 0 ? "主页" : page == 1 ? "高级" : "关于";
    }

    private void updateNavButtons(int selected) {
        if (navButtons == null) return;
        for (int i = 0; i < navButtons.length; i++) {
            ImageButton button = navButtons[i];
            boolean active = i == selected;
            button.setSelected(active);
            button.setBackground(roundedBg(active ? COLOR_NAV_SELECTED : Color.TRANSPARENT, 22));
            button.setImageResource(navIcon(i, active));
            button.setImageTintList(ColorStateList.valueOf(
                    active ? COLOR_TEXT_PRIMARY : COLOR_TEXT_SECONDARY));
            button.setContentDescription(navName(i) + (active ? "，已选择" : "，未选择"));
            flattenButton(button);
        }
    }

    private void applyRootInsets(View view) {
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 23) {
                int bottomInset = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 29) {
                    bottomInset = Math.max(bottomInset,
                            insets.getSystemGestureInsets().bottom);
                }
                v.setPadding(left, top + insets.getSystemWindowInsetTop(), right,
                        bottom + bottomInset);
            }
            return insets;
        });
        view.requestApplyInsets();
    }

    private void applyTopInsets(View view) {
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 23) {
                v.setPadding(left, top + insets.getSystemWindowInsetTop(), right, bottom);
            }
            return insets;
        });
        view.requestApplyInsets();
    }

    private void applyBottomInsets(View view) {
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 23) {
                v.setPadding(left, top, right, bottom + insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        view.requestApplyInsets();
    }

    private void styleSeekBar(SeekBar s) { if (Build.VERSION.SDK_INT >= 21) { s.setProgressTintList(ColorStateList.valueOf(COLOR_PRIMARY)); s.setThumbTintList(ColorStateList.valueOf(COLOR_PRIMARY)); } }
    private void styleSwitch(Switch s) { if (Build.VERSION.SDK_INT >= 21) { int[][] states = {new int[]{android.R.attr.state_checked}, new int[]{}}; int offThumb = nightMode ? 0xFF8A949A : Color.rgb(189,193,198); int offTrack = nightMode ? 0xFF3A4248 : Color.rgb(218,220,224); s.setThumbTintList(new ColorStateList(states, new int[]{Color.WHITE, offThumb})); s.setTrackTintList(new ColorStateList(states, new int[]{COLOR_PRIMARY, offTrack})); } }
    private void openExternalLink(String url) { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (ActivityNotFoundException e) { showFeedback("设备没有可用的浏览器，无法打开链接"); } }
    private void configureSystemBars(Window w) { w.setStatusBarColor(COLOR_BACKGROUND); w.setNavigationBarColor(COLOR_BACKGROUND); if (Build.VERSION.SDK_INT >= 23) { int f = 0; if (!nightMode) { f = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR; if (Build.VERSION.SDK_INT >= 26) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; } w.getDecorView().setSystemUiVisibility(f); } }
    TextView text(String value, int size, int color) { TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); return v; }
    private LinearLayout.LayoutParams matchWrap(int margin) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.bottomMargin = margin; return p; }
    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
