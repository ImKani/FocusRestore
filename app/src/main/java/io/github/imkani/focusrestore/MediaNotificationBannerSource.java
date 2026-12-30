/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

/**
 * Independently renders the media notification banner.
 *
 * <p>Source: Android platform {@code Notification} RemoteViews contract and static analysis of
 * HyperOS 3 SystemUI APK {@code os3系统界面_16.03.251211.r.apk}, source revision
 * {@code go/retraceme 517ab4bb9ddba253d1b43e57286e9c4432b2e131392282f9817862fc72ce5979}
 * (SystemUI media notification row/heads-up path; private protocol details are not confirmed).
 * No external implementation is copied: FocusRestore independently creates an unattached copy,
 * selects heads-up/big/normal fallbacks, and owns its lifecycle.
 *
 * <p>HyperOS media notifications such as {@code com.miui.player} carry
 * {@code miui.focus.param.media} and keep their {@code Notification} RemoteViews unset; the ROM
 * renders them from the media-session {@code MediaData} instead. For those notifications this
 * source falls back to a banner built from the captured SystemUI {@code MediaData}: artwork,
 * song, artist and the ROM's own transport action Runnables, so the controls behave exactly like
 * the native media notification controls.
 */
final class MediaNotificationBannerSource implements FocusBannerSource {
    private static final int MAX_ACTIONS = 5;
    private static final String NOTIFICATION_ACTION_CLASS =
            "com.android.systemui.media.controls.shared.model.MediaNotificationAction";
    private static final AtomicBoolean nativeActionBindingFailureLogged = new AtomicBoolean();

    /** 媒体数据和通知栏控制器都由 SystemUI 持有，模块只记录弱引用。 */
    private static final ConcurrentHashMap<String, MediaDataCapture> mediaDataByKey =
            new ConcurrentHashMap<>();

    private final View root;
    private final Context context;
    private final StatusBarNotification sbn;
    private Object mediaData;
    private final RemoteViews appliedViews;
    private final long appliedPostTime;
    private Icon boundArtwork;
    private Icon boundBadge;
    private final int widthPx;
    private final String source;
    private MediaSeekBar seekBar;
    private TextView currentTime;
    private TextView totalTime;
    private LinearLayout actionRow;
    private TextView titleView;
    private TextView artistView;
    private ImageView artView;
    private ImageView badgeView;
    private ImageView backdropView;
    private MediaCoverColors coverColors;
    private long currentSecond;
    private long totalSecond;
    private Handler handler;
    private Context systemContext;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (closed || seekBar == null || handler == null) {
                tickerRunning = false;
                return;
            }
            updateProgress();
            handler.postDelayed(this, PROGRESS_TICK_MS);
        }
    };
    private boolean tickerRunning;
    /** Pending seek target in ms; kept while the player has not reached it yet. */
    private long pendingSeekTargetMs = -1L;
    private long pendingSeekSince;
    private Drawable normalThumb;
    private LoadingThumbDrawable loadingThumb;
    private boolean closed;

    private static final long PROGRESS_TICK_MS = 500L;
    /** Button icon box for the standard transport actions (previous / play-pause / next). */
    private static final int ACTION_ICON_BOX_DP = 34;
    /**
     * Fraction of the icon box used by app-provided action icons. MIUI's own transport icons are
     * 40dp and carry their own padding, while app icons are compact full-bleed glyphs (24dp in the
     * observed ROMs), so the app glyphs are drawn into an inset rect to match the transport look.
     */
    private static final float CUSTOM_ICON_VISIBLE_RATIO = 0.58f;
    /** MIUI's own media action icons are 40dp; anything smaller comes from the app itself. */
    private static final int STANDARD_TRANSPORT_ICON_DP = 40;
    /** How close the real position must get to the seek target before clearing the loading state. */
    private static final long SEEK_SETTLE_MS = 1_500L;
    /** Safety bound so a stalled player cannot keep the loading thumb forever. */
    private static final long SEEK_LOADING_TIMEOUT_MS = 20_000L;

    private MediaNotificationBannerSource(View root, Context context, StatusBarNotification sbn,
                                          Object mediaData, int widthPx, String source) {
        this.root = root;
        this.context = context;
        this.sbn = sbn;
        this.appliedViews = notificationViews(sbn.getNotification());
        this.appliedPostTime = sbn.getPostTime();
        this.mediaData = mediaData;
        this.widthPx = widthPx;
        this.source = source;
    }

    /** Opens the SystemUI media output (cast) picker for a media notification. */
    interface SeamlessOpener {
        boolean open(String key, Object mediaData, View anchor);
    }

    private static volatile SeamlessOpener seamlessOpener;

    /** Installs the cast-picker opener owned by the hook. */
    static void setSeamlessOpener(SeamlessOpener opener) {
        seamlessOpener = opener;
    }

    /** The latest ROM MediaData captured for one key, or null when none is available. */
    static Object mediaDataFor(String key) {
        if (TextUtils.isEmpty(key)) return null;
        MediaDataCapture reference = mediaDataByKey.get(key);
        return reference == null ? null : reference.get();
    }

    /** 关联同一个通知栏监听器提供的数据和原生动作入口。 */
    static void attachMediaData(String key, Object mediaData, Object notificationController) {
        if (TextUtils.isEmpty(key) || mediaData == null) return;
        mediaDataByKey.put(key, new MediaDataCapture(mediaData, notificationController));
    }

    /** Drops the ROM MediaData object for one media notification key. */
    static void detachMediaData(String key) {
        if (TextUtils.isEmpty(key)) return;
        mediaDataByKey.remove(key);
    }

    /** The media session click intent for one key, used when the notification row cannot click. */
    static PendingIntent clickIntentFor(String key) {
        Object intent = field(mediaDataFor(key), "clickIntent");
        return intent instanceof PendingIntent ? (PendingIntent) intent : null;
    }

    static boolean isAvailable(StatusBarNotification sbn) {
        if (sbn == null) return false;
        return notificationViews(sbn.getNotification()) != null || mediaDataFor(sbn.getKey()) != null;
    }

    private static RemoteViews notificationViews(Notification notification) {
        if (notification == null) return null;
        if (notification.headsUpContentView != null) return notification.headsUpContentView;
        if (notification.bigContentView != null) return notification.bigContentView;
        return notification.contentView;
    }

    static FocusBannerSource create(Context systemUiContext, StatusBarNotification sbn)
            throws Exception {
        if (systemUiContext == null || sbn == null || sbn.getNotification() == null) {
            throw new IllegalStateException("no media notification to inflate");
        }
        Notification notification = sbn.getNotification();
        RemoteViews views = notificationViews(notification);
        if (views == null) return createFromMediaData(systemUiContext, sbn);
        String source = views == notification.headsUpContentView ? "notification.headsUpContentView"
                : views == notification.bigContentView ? "notification.bigContentView" : "notification.contentView";

        Context packageContext = packageContextFor(systemUiContext, sbn);
        View content = views.apply(packageContext, null);
        if (content == null || content.getParent() != null) {
            throw new IllegalStateException("media RemoteViews returned an attached or empty view");
        }
        FrameLayout host = new FrameLayout(packageContext);
        host.setClipChildren(false);
        host.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int width = NativeFocusAppearance.mediaWidth(systemUiContext);
        return new MediaNotificationBannerSource(host, packageContext, sbn, null, width, source);
    }

    /** 无 RemoteViews 时用 ROM MediaData 驱动模块横幅。背景和进度条由模块管理。 */
    private static FocusBannerSource createFromMediaData(Context systemUiContext,
                                                         StatusBarNotification sbn)
            throws Exception {
        MediaDataCapture capture = mediaDataByKey.get(sbn.getKey());
        Object mediaData = capture == null ? null : capture.get();
        if (mediaData == null) throw new IllegalStateException("media session data unavailable");

        Context packageContext = packageContextFor(systemUiContext, sbn);
        boolean night = (systemUiContext.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int margin = dp(packageContext, 16);

        Icon artworkIcon = (Icon) field(mediaData, "artwork");
        if (artworkIcon == null) artworkIcon = (Icon) field(mediaData, "appIcon");
        Drawable artwork = null;
        if (artworkIcon != null) {
            try {
                artwork = artworkIcon.loadDrawable(packageContext);
            } catch (Throwable ignored) {
                artwork = null;
            }
        }

        MediaBackdropFrame root = new MediaBackdropFrame(packageContext);
        root.setClipToOutline(true);
        root.setOutlineProvider(roundedOutline(packageContext, 28));
        Bitmap artworkBitmap = toBitmap(artwork, systemUiContext);
        MediaCoverColors colors = MediaCoverColors.forBackdrop(artworkBitmap != null, night);
        ImageView backdrop = null;
        if (artworkBitmap != null) {
            // Native media header background: the album artwork, blurred full-bleed.
            backdrop = new ImageView(packageContext);
            backdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
            backdrop.setImageBitmap(artworkBitmap);
            if (Build.VERSION.SDK_INT >= 31) {
                backdrop.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        60f, 60f, android.graphics.Shader.TileMode.CLAMP));
            }
            root.addView(backdrop, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View scrim = new View(packageContext);
            scrim.setBackgroundColor(colors.scrim);
            root.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            GradientDrawable background = new GradientDrawable();
            background.setColor(systemColor(systemUiContext, "media_notification_bg_color",
                    night ? 0xF21C1C1E : 0xF2FFFFFF));
            background.setCornerRadius(dp(packageContext, 28));
            root.setBackground(background);
        }

        LinearLayout column = new LinearLayout(packageContext);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(margin, margin, margin, margin);
        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.setContentChild(column);

        // Top row: artwork with app badge + (title/artist column) + seamless icon.
        LinearLayout topRow = new LinearLayout(packageContext);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int artworkSize = Math.round(52.5f * packageContext.getResources()
                .getDisplayMetrics().density);
        FrameLayout coverHost = new FrameLayout(packageContext);
        ImageView art = new ImageView(packageContext);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setImageDrawable(artwork);
        art.setClipToOutline(true);
        art.setOutlineProvider(roundedOutline(packageContext, 14));
        coverHost.addView(art, new FrameLayout.LayoutParams(artworkSize, artworkSize));
        Icon appIcon = (Icon) field(mediaData, "appIcon");
        Drawable appDrawable = null;
        if (appIcon != null) {
            try {
                appDrawable = appIcon.loadDrawable(packageContext);
            } catch (Throwable ignored) {
                appDrawable = null;
            }
        }
        // 首次 MediaData 可能只有 token，保留固定槽位以接收稍后补齐的图标和曲目信息。
        ImageView badge = new ImageView(packageContext);
        badge.setImageDrawable(appDrawable);
        int badgeSize = dp(packageContext, 16);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                badgeSize, badgeSize, Gravity.BOTTOM | Gravity.END);
        int badgeMargin = dp(packageContext, 2);
        badgeParams.setMargins(0, 0, badgeMargin, badgeMargin);
        coverHost.addView(badge, badgeParams);
        topRow.addView(coverHost, new LinearLayout.LayoutParams(artworkSize, artworkSize));

        int primary = colors != null ? colors.primary : systemColor(systemUiContext, "media_primary_text",
                night ? Color.WHITE : Color.BLACK);
        int secondary = colors != null ? colors.secondary : systemColor(systemUiContext, "media_secondary_text",
                night ? 0xB3FFFFFF : 0x80000000);
        LinearLayout textColumn = new LinearLayout(packageContext);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        textColumn.setGravity(Gravity.CENTER_VERTICAL);
        CharSequence song = (CharSequence) field(mediaData, "song");
        CharSequence artist = (CharSequence) field(mediaData, "artist");
        TextView songView = new TextView(packageContext);
        songView.setText(song);
        songView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        songView.setTextColor(primary);
        songView.setTypeface(miuiFont(packageContext, "mipro-demibold"), Typeface.BOLD);
        songView.setSingleLine(true);
        songView.setEllipsize(TextUtils.TruncateAt.END);
        textColumn.addView(songView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView artistView = new TextView(packageContext);
        artistView.setText(artist);
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        artistView.setTextColor(secondary);
        artistView.setTypeface(miuiFont(packageContext, "MiSans"), Typeface.BOLD);
        artistView.setSingleLine(true);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams artistParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        artistParams.topMargin = dp(packageContext, 4);
        textColumn.addView(artistView, artistParams);
        LinearLayout.LayoutParams columnParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        columnParams.leftMargin = dp(packageContext, 12);
        topRow.addView(textColumn, columnParams);

        Drawable seamless = systemDrawable(systemUiContext, "ic_media_seamless");
        final String bannerKey = sbn.getKey();
        if (seamless != null) {
            // 原生 listener 用按钮的 Application Context 读取 CTA；应用资源 Context 可没有 Application。
            // 接口来源：OS4 SystemUI 17.03.260226.r MiuiMediaTransferManagerImpl$2.onClick。
            ImageView seamlessIcon = new ImageView(systemUiContext);
            seamlessIcon.setImageDrawable(seamless);
            TypedValue tintValue = new TypedValue();
            int tint = night ? 0xFFFFFFFF : 0xFF000000;
            try {
                if (systemUiContext.getTheme().resolveAttribute(
                        android.R.attr.colorControlNormal, tintValue, true)) {
                    tint = tintValue.data;
                }
            } catch (Throwable ignored) {
                // keep fallback tint
            }
            seamlessIcon.setImageTintList(ColorStateList.valueOf(colors != null ? colors.primary : tint));
            int iconSize = dp(packageContext, 28);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                    iconSize, iconSize);
            iconParams.leftMargin = dp(packageContext, 6);
            seamlessIcon.setContentDescription("media output");
            seamlessIcon.setClickable(true);
            seamlessIcon.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    SeamlessOpener opener = seamlessOpener;
                    if (opener == null) return;
                    try {
                        Object latest = mediaDataFor(bannerKey);
                        if (latest != null) opener.open(bannerKey, latest, view);
                    } catch (Throwable ignored) {
                        // the cast picker is best-effort
                    }
                }
            });
            topRow.addView(seamlessIcon, iconParams);
        }

        Object semantic = field(mediaData, "semanticActions");
        List<?> actions = (List<?>) field(mediaData, "actions");
        List<?> compact = (List<?>) field(mediaData, "actionsToShowInCompact");
        LinearLayout actionRow = createActionRow(packageContext, primary);
        LinearLayout.LayoutParams actionRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(packageContext, 48));
        actionRowParams.topMargin = dp(packageContext, 12);
        column.addView(actionRow, actionRowParams);

        // Progress row: current time + seek bar + total time, like the native media header.
        int timeColor = colors != null ? colors.secondary : systemColor(systemUiContext,
                night ? "media_duration_time_font_dark_color" : "media_duration_time_font_color",
                night ? 0x99FFFFFF : 0x66000000);
        LinearLayout progressRow = new LinearLayout(packageContext);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams progressRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progressRowParams.topMargin = dp(packageContext, 6);
        column.addView(progressRow, progressRowParams);

        int timeWidth = dp(packageContext, 52);
        TextView current = new TextView(packageContext);
        current.setText(formatTime(0L));
        current.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        current.setTextColor(timeColor);
        current.setMinEms(3);
        current.setSingleLine(true);
        // The native media header centers both time labels inside their fixed-width boxes, which
        // keeps the gap to the seek bar symmetric on both sides.
        current.setGravity(Gravity.CENTER);
        progressRow.addView(current, new LinearLayout.LayoutParams(
                timeWidth, ViewGroup.LayoutParams.WRAP_CONTENT));

        MediaSeekBar seek = new MediaSeekBar(packageContext);
        seek.setPadding(0, dp(packageContext, 16), 0, dp(packageContext, 16));
        Drawable progressDrawable = systemDrawable(systemUiContext, "media_notification_progress");
        if (progressDrawable != null) seek.setProgressDrawable(progressDrawable);
        Drawable thumb = systemDrawable(systemUiContext, "media_notification_seek_thumb");
        if (thumb != null) seek.setThumb(thumb);
        if (colors != null) {
            ColorStateList active = ColorStateList.valueOf(colors.primary);
            seek.setProgressTintList(active);
            seek.setThumbTintList(active);
            seek.setProgressBackgroundTintList(ColorStateList.valueOf(colors.track));
        }
        LinearLayout.LayoutParams seekParams = new LinearLayout.LayoutParams(
                0, dp(packageContext, 38), 1f);
        seekParams.leftMargin = dp(packageContext, 8);
        seekParams.rightMargin = dp(packageContext, 8);
        progressRow.addView(seek, seekParams);

        TextView total = new TextView(packageContext);
        total.setText(formatTime(0L));
        total.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        total.setTextColor(timeColor);
        total.setMinEms(3);
        total.setSingleLine(true);
        total.setGravity(Gravity.CENTER);
        progressRow.addView(total, new LinearLayout.LayoutParams(
                timeWidth, ViewGroup.LayoutParams.WRAP_CONTENT));

        int width = NativeFocusAppearance.mediaWidth(systemUiContext);
        Object[] initialActions = actionSlots(mediaData, capture::bindNotificationActions);
        int actionCount = 0;
        for (Object action : initialActions) {
            if (field(action, "icon") instanceof Drawable) actionCount++;
        }
        String diagnostics = ";actions=" + (actions == null ? -1 : actions.size())
                + ";compact=" + (compact == null ? -1 : compact.size())
                + ";semantic=" + (semantic == null ? "none" : "present")
                + ";boundIcons=" + actionCount
                + ";token=" + (field(mediaData, "token") instanceof MediaSession.Token);
        try {
            android.util.Log.i(FocusHookDiagnostics.TAG,
                    "media banner data key=" + sbn.getKey() + diagnostics);
        } catch (Throwable ignored) {
            // logging is best-effort
        }
        final MediaNotificationBannerSource source = new MediaNotificationBannerSource(
                root, packageContext, sbn, mediaData, width, "media-session-data" + diagnostics);
        source.seekBar = seek;
        source.currentTime = current;
        source.totalTime = total;
        source.handler = new Handler(Looper.getMainLooper());
        source.actionRow = actionRow;
        source.coverColors = colors;
        source.bindActionRow(initialActions);
        source.titleView = songView;
        source.artistView = artistView;
        source.artView = art;
        source.badgeView = badge;
        source.backdropView = backdrop;
        source.systemContext = systemUiContext;
        source.boundArtwork = artwork != null ? artworkIcon : null;
        source.boundBadge = appDrawable != null ? appIcon : null;
        source.bindSession(mediaData);
        source.normalThumb = seek.getThumb();
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && source.currentTime != null) {
                    source.setCurrentTime(progress);
                }
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {
                seek.session.beginDrag();
                source.stopTicker();
                android.util.Log.i(FocusHookDiagnostics.TAG,
                        "media seek drag start progress=" + bar.getProgress());
            }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (source.closed) return;
                MediaController mediaController = seek.session.finishDrag();
                int progress = bar.getProgress();
                boolean sought = false;
                try {
                    if (mediaController != null) {
                        mediaController.getTransportControls().seekTo(progress);
                        sought = true;
                    }
                } catch (Throwable error) {
                    // 保留回弹行为，但 Debug 必须能区分未找到控制器与实际发送失败。
                    if (BuildConfig.DEBUG) android.util.Log.e(FocusHookDiagnostics.TAG,
                            "DIAG media seek request failed key=" + sbn.getKey()
                                    + " target=" + progress, error);
                }
                android.util.Log.i(FocusHookDiagnostics.TAG,
                        "media seek drag stop progress=" + progress + " controller="
                                + (mediaController != null) + " sought=" + sought);
                if (sought) {
                    // Hold the thumb here and show the loading state until the player's real
                    // position reaches the target (buffering video, slow decoder).
                    source.pendingSeekTargetMs = progress;
                    source.pendingSeekSince = SystemClock.uptimeMillis();
                }
                source.startTicker();
                source.updateProgress();
            }
        });
        return source;
    }

    private static final class MediaSeekBar extends SeekBar {
        final SeekSession<MediaSession.Token, MediaController> session = new SeekSession<>();

        MediaSeekBar(Context context) { super(context); }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            // SeekBar 在取消时也会回调 onStopTrackingTouch。先撤销跳转目标，仍由系统完整处理触摸。
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) session.cancelDrag();
            return super.dispatchTouchEvent(event);
        }
    }

    /** 进度与跳转共用相同控制器。即使 A→B→A，已取消的拖动也不能重新生效。 */
    static final class SeekSession<T, C> {
        private T token;
        private C controller;
        private C dragController;

        boolean bind(T next, java.util.function.Function<T, C> factory) {
            boolean changed = !Objects.equals(token, next);
            if (changed) {
                cancelDrag();
                token = next;
                controller = null;
            }
            // 首次绑定失败可在下次同会话刷新时重试，不能沿用旧控制器。
            if (token != null && controller == null) controller = factory.apply(token);
            return changed;
        }

        C controller() { return controller; }
        void beginDrag() { dragController = controller; }
        boolean dragging() { return dragController != null; }
        void cancelDrag() { dragController = null; }
        C finishDrag() {
            C target = dragController;
            cancelDrag();
            return target;
        }

        void clear() {
            cancelDrag();
            token = null;
            controller = null;
        }
    }

    private boolean bindSession(Object data) {
        Object token = field(data, "token");
        return seekBar.session.bind(token instanceof MediaSession.Token ? (MediaSession.Token) token : null,
                next -> MediaFocusContent.controller(systemContext, next));
    }

    private static Typeface miuiFont(Context context, String family) {
        try {
            Typeface face = Typeface.create(family, Typeface.NORMAL);
            if (face != null && !face.equals(Typeface.DEFAULT)) return face;
        } catch (Throwable ignored) {
            // font unavailable; fall back to the default typeface
        }
        return Typeface.DEFAULT;
    }

    /**
     * FrameLayout whose decorative backdrop children (blurred artwork, scrim) must not drive the
     * banner height. The content column is measured first against the incoming constraints and
     * determines the final height; backdrop children are then measured exactly to that height so
     * the banner stays compact instead of expanding to the full window.
     */
    private static final class MediaBackdropFrame extends FrameLayout {
        private View contentChild;

        MediaBackdropFrame(Context context) {
            super(context);
        }

        void setContentChild(View content) {
            contentChild = content;
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            View content = contentChild;
            int desiredHeight = 0;
            int desiredWidth = 0;
            if (content != null && content.getVisibility() != GONE) {
                measureChildWithMargins(content, widthMeasureSpec, 0, heightMeasureSpec, 0);
                desiredHeight = content.getMeasuredHeight();
                desiredWidth = content.getMeasuredWidth();
            }
            int heightMode = MeasureSpec.getMode(heightMeasureSpec);
            int heightSize = MeasureSpec.getSize(heightMeasureSpec);
            if (heightMode == MeasureSpec.EXACTLY) {
                desiredHeight = heightSize;
            } else if (heightMode == MeasureSpec.AT_MOST) {
                desiredHeight = Math.min(Math.max(desiredHeight, 0), heightSize);
            }
            int exactHeightSpec = MeasureSpec.makeMeasureSpec(
                    Math.max(0, desiredHeight), MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child == content || child.getVisibility() == GONE) continue;
                measureChildWithMargins(child, widthMeasureSpec, 0, exactHeightSpec, 0);
            }
            setMeasuredDimension(resolveSize(Math.max(desiredWidth, 0), widthMeasureSpec),
                    desiredHeight);
        }
    }

    private static LinearLayout createActionRow(Context context, int foreground) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        // 通知栏在左右两侧固定上一首和下一首，跟文字的排版方向无关。
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setGravity(Gravity.CENTER);
        int padding = dp(context, 4);
        for (int slot = 0; slot < MAX_ACTIONS; slot++) {
            ImageButton button = new ImageButton(context);
            // 横幅在窄屏上均分可用宽度，避免固定宽按钮越过面板边缘。
            RippleDrawable press = new RippleDrawable(
                    ColorStateList.valueOf((foreground & 0x00FFFFFF) | 0x26000000),
                    null, new ColorDrawable(Color.WHITE));
            press.setRadius(dp(context, 20));
            button.setBackground(press);
            button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            button.setPadding(padding, 0, padding, 0);
            button.setEnabled(false);
            button.setVisibility(View.INVISIBLE);
            button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(button, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        return row;
    }

    private void bindActionRow(Object[] actions) {
        if (actionRow == null) return; // 应用自带 RemoteViews 的动作由应用管理。
        int boxPx = dp(context, ACTION_ICON_BOX_DP);
        boolean hasIcon = false;
        for (int slot = 0; slot < actions.length; slot++) {
            ImageButton button = (ImageButton) actionRow.getChildAt(slot);
            Object action = actions[slot];
            // ROM 的 MediaAction 为不可变值，重复刷新同一对象时保留当前 Drawable 与触摸状态。
            if (button.getTag() != action) {
                Object iconValue = field(action, "icon");
                Drawable icon = iconValue instanceof Drawable ? (Drawable) iconValue : null;
                Object callback = field(action, "action");
                Runnable runnable = icon != null && callback instanceof Runnable
                        ? (Runnable) callback : null;
                Object description = field(action, "contentDescription");
                button.setTag(action);
                button.setImageDrawable(normalizeIcon(icon, boxPx,
                        isAppProvidedIcon(icon, context), coverColors));
                if (coverColors != null) button.setAlpha(runnable != null ? 1f : 0.59f);
                button.setContentDescription(icon != null && description instanceof CharSequence
                        ? (CharSequence) description : null);
                button.setOnClickListener(runnable == null ? null
                        : view -> runTransportAction(runnable));
                button.setClickable(runnable != null);
                button.setEnabled(runnable != null);
                button.setImportantForAccessibility(runnable != null
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                button.setVisibility(icon != null ? View.VISIBLE : View.INVISIBLE);
            }
            hasIcon |= button.getVisibility() == View.VISIBLE;
        }
        actionRow.setVisibility(hasIcon ? View.VISIBLE : View.GONE);
    }

    private void runTransportAction(Runnable action) {
        if (closed) return;
        try {
            action.run();
        } catch (Throwable error) {
            if (BuildConfig.DEBUG) android.util.Log.w(FocusHookDiagnostics.TAG,
                    "DIAG media transport action failed", error);
        }
    }

    /**
     * Wraps an action icon in a fixed-size box. ImageView derives drawable bounds from the
     * intrinsic size, so an app-provided action icon with a large intrinsic size fills the whole
     * button. Transport icons are drawn at the full box; app-provided compact glyphs are drawn into
     * an inset rect, leaving transparent margins so their visual weight matches.
     */
    private static Drawable normalizeIcon(Drawable icon, int sizePx, boolean appProvided,
                                          MediaCoverColors colors) {
        if (icon == null || sizePx <= 0) return icon;
        try {
            Drawable.ConstantState state = icon.getConstantState();
            Drawable copy = state == null ? icon : state.newDrawable().mutate();
            // 动作图标可能和系统媒体面板共用。只修改副本，无副本时在图标自身的小图层着色。
            android.graphics.Paint overlay = null;
            if (colors != null && icon.getOpacity() != android.graphics.PixelFormat.OPAQUE) {
                android.graphics.ColorFilter filter = new android.graphics.PorterDuffColorFilter(
                        colors.primary, android.graphics.PorterDuff.Mode.SRC_IN);
                if (copy != icon) copy.setColorFilter(filter);
                else {
                    overlay = new android.graphics.Paint();
                    overlay.setColorFilter(filter);
                }
            }
            return new FixedSizeDrawable(copy, sizePx,
                    appProvided ? CUSTOM_ICON_VISIBLE_RATIO : 1f, overlay);
        } catch (Throwable throwable) {
            android.util.Log.i(FocusHookDiagnostics.TAG,
                    "media action icon normalize failed: " + throwable);
            return icon;
        }
    }

    /** True when the icon is smaller than MIUI's own 40dp transport icons, i.e. app-provided. */
    private static boolean isAppProvidedIcon(Drawable icon, Context context) {
        if (icon == null || context == null) return false;
        int intrinsic = Math.max(icon.getIntrinsicWidth(), icon.getIntrinsicHeight());
        return intrinsic > 0 && intrinsic < dp(context, STANDARD_TRANSPORT_ICON_DP);
    }

    /**
     * Drawable that reports a fixed intrinsic size and draws its icon inside an inset rect, so the
     * visible glyph stays smaller than the reported size regardless of the source drawable.
     */
    private static final class FixedSizeDrawable extends Drawable {
        private final Drawable inner;
        private final int sizePx;
        private final float visibleRatio;
        private final android.graphics.Paint overlay;

        FixedSizeDrawable(Drawable inner, int sizePx, float visibleRatio, android.graphics.Paint overlay) {
            this.inner = inner;
            this.sizePx = sizePx;
            this.overlay = overlay;
            this.visibleRatio = visibleRatio <= 0f || visibleRatio > 1f ? 1f : visibleRatio;
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect bounds = getBounds();
            int insetX = Math.round(bounds.width() * (1f - visibleRatio) / 2f);
            int insetY = Math.round(bounds.height() * (1f - visibleRatio) / 2f);
            android.graphics.Rect original = inner.getBounds();
            int left = original.left, top = original.top, right = original.right, bottom = original.bottom;
            int layer = overlay == null ? -1 : canvas.saveLayer(
                    bounds.left, bounds.top, bounds.right, bounds.bottom, overlay);
            try {
                inner.setBounds(bounds.left + insetX, bounds.top + insetY,
                        bounds.right - insetX, bounds.bottom - insetY);
                inner.draw(canvas);
            } finally {
                if (layer >= 0) {
                    canvas.restoreToCount(layer);
                    inner.setBounds(left, top, right, bottom);
                }
            }
        }

        @Override public void setAlpha(int alpha) {
            if (overlay == null) inner.setAlpha(alpha);
            else overlay.setAlpha(alpha);
        }

        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            if (overlay == null) inner.setColorFilter(colorFilter);
        }

        @Override public int getOpacity() { return inner.getOpacity(); }

        @Override public int getIntrinsicWidth() { return sizePx; }

        @Override public int getIntrinsicHeight() { return sizePx; }
    }

    /**
     * 通知栏把五个动作绑定到固定槽位。缺项保留位置，媒体更新时不会把播放挪到别的按钮上。
     * 来源：Xiaomi HyperOS 3 16.03.251211.r、OS4 17.03.260226.r 的 SystemUI，
     * MiuiMediaActionButtonUtils.getActionById/setSemanticButton 与 miui_media_session_normal。
     */
    static Object[] actionSlots(Object mediaData, UnaryOperator<List<?>> bindNotificationActions) {
        Object semantic = field(mediaData, "semanticActions");
        if (semantic != null) {
            return new Object[]{field(semantic, "custom0"), field(semantic, "prevOrCustom"),
                    field(semantic, "playOrPause"), field(semantic, "nextOrCustom"),
                    field(semantic, "custom1")};
        }
        Object[] slots = new Object[MAX_ACTIONS];
        Object value = field(mediaData, "actions");
        if (value instanceof List<?>) {
            List<?> actions = (List<?>) value;
            if (!actions.isEmpty()) {
                actions = bindNotificationActions.apply(actions);
                for (int slot = 0; slot < slots.length && slot < actions.size(); slot++) {
                    slots[slot] = actions.get(slot);
                }
            }
        }
        // actionsToShowInCompact 是位置索引，展开横幅直接使用完整动作列表。
        return slots;
    }

    private static final class MediaDataCapture extends WeakReference<Object> {
        private final WeakReference<Object> notificationController;

        MediaDataCapture(Object mediaData, Object notificationController) {
            super(mediaData);
            this.notificationController = new WeakReference<>(notificationController);
        }

        List<?> bindNotificationActions(List<?> actions) {
            Object first = null;
            for (Object action : actions) {
                if (action != null) {
                    first = action;
                    break;
                }
            }
            if (first == null || !NOTIFICATION_ACTION_CLASS.equals(first.getClass().getName())) {
                return actions;
            }
            // 小米 OS3 16.03.251211.r／OS4 17.03.260226.r 的 bindMediaData 通过该方法
            // 包装通知动作。复用同一个 ActivityStarter，保留原生锁屏验证与启动判断。
            Object controller = field(notificationController.get(), "mediaViewController");
            Object starter = field(controller, "activityStarter");
            try {
                if (starter != null) {
                    Class<?> factory = FocusReflection.findClass(first.getClass().getClassLoader(),
                            "com.android.systemui.media.controls.domain.pipeline.MediaActionsKt");
                    Object result = FocusReflection.callStaticMethod(factory,
                            "getNotificationActions", actions, starter);
                    if (result instanceof List<?>) return (List<?>) result;
                }
                logNativeActionBindingFailure(starter == null ? "activity starter unavailable"
                        : "unexpected action list", null);
            } catch (Throwable error) {
                logNativeActionBindingFailure("conversion failed", error);
            }
            return Collections.emptyList();
        }
    }

    private static void logNativeActionBindingFailure(String detail, Throwable error) {
        if (BuildConfig.DEBUG && nativeActionBindingFailureLogged.compareAndSet(false, true)) {
            android.util.Log.w(FocusHookDiagnostics.TAG,
                    "DIAG media notification action " + detail + "; omit controls", error);
        }
    }

    /**
     * Refreshes the banner in place when the ROM's MediaData changes (play/pause, seek, metadata).
     * Replaces the previous rebuild-based flow so ongoing gestures are not cancelled.
     */
    void refreshContent() {
        if (closed || actionRow == null) return;
        MediaDataCapture capture = mediaDataByKey.get(sbn.getKey());
        Object latest = capture == null ? null : capture.get();
        if (latest == null) return;

        mediaData = latest;
        if (bindSession(latest)) {
            clearPendingSeek();
            seekBar.setProgress(0);
            seekBar.setMax(0);
            startTicker();
        }
        CharSequence song = (CharSequence) field(latest, "song");
        CharSequence artist = (CharSequence) field(latest, "artist");
        updateLabel(titleView, song);
        updateLabel(artistView, artist);

        Icon artworkIcon = (Icon) field(latest, "artwork");
        if (artworkIcon == null) artworkIcon = (Icon) field(latest, "appIcon");
        if (artworkIcon != boundArtwork) {
            Drawable artwork = loadMediaIcon(artworkIcon);
            artView.setImageDrawable(artwork);
            if (backdropView != null) backdropView.setImageBitmap(toBitmap(artwork, context));
            boundArtwork = artwork != null ? artworkIcon : null;
        }
        Icon appIcon = (Icon) field(latest, "appIcon");
        if (appIcon != boundBadge) {
            Drawable badge = loadMediaIcon(appIcon);
            badgeView.setImageDrawable(badge);
            boundBadge = badge != null ? appIcon : null;
        }

        bindActionRow(actionSlots(latest, capture::bindNotificationActions));
        updateProgress();
    }

    private Drawable loadMediaIcon(Icon icon) {
        if (icon == null) return null;
        try {
            return icon.loadDrawable(context);
        } catch (Throwable failure) {
            if (BuildConfig.DEBUG) android.util.Log.w(FocusHookDiagnostics.TAG,
                    "DIAG media icon unavailable key=" + sbn.getKey(), failure);
            return null;
        }
    }

    /** Renders a drawable into a bitmap for the blurred backdrop; null when unavailable. */
    private static Bitmap toBitmap(Drawable drawable, Context context) {
        if (drawable == null) return null;
        try {
            if (drawable instanceof android.graphics.drawable.BitmapDrawable) {
                Bitmap bitmap = ((android.graphics.drawable.BitmapDrawable) drawable).getBitmap();
                if (bitmap != null && !bitmap.isRecycled()) return bitmap;
            }
            int width = NativeFocusAppearance.mediaWidth(context);
            int height = Math.max(1, dp(context, 240));
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, width, height);
            drawable.draw(canvas);
            return bitmap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void startTicker() {
        if (tickerRunning || closed || handler == null) return;
        tickerRunning = true;
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    private void stopTicker() {
        tickerRunning = false;
        if (handler != null) handler.removeCallbacks(ticker);
    }

    private void updateProgress() {
        if (seekBar == null || closed || seekBar.session.dragging()) return;
        MediaController mediaController = seekBar.session.controller();
        long position = -1L;
        long duration = -1L;
        try {
            PlaybackState state = mediaController == null ? null : mediaController.getPlaybackState();
            if (state != null) position = state.getPosition();
        } catch (Throwable ignored) {
            position = -1L;
        }
        try {
            MediaMetadata metadata = mediaController == null ? null : mediaController.getMetadata();
            if (metadata != null) duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        } catch (Throwable ignored) {
            duration = -1L;
        }
        if (duration <= 0 && mediaData != null) {
            Object durationField = field(mediaData, "mediaDuration");
            if (durationField instanceof Long && (Long) durationField > 0) {
                duration = (Long) durationField;
            }
        }
        if (duration > 0 && seekBar.getMax() != duration) seekBar.setMax((int) duration);
        if (pendingSeekTargetMs >= 0) {
            boolean settled = position >= 0
                    && Math.abs(position - pendingSeekTargetMs) <= SEEK_SETTLE_MS;
            boolean timedOut = SystemClock.uptimeMillis() - pendingSeekSince
                    >= SEEK_LOADING_TIMEOUT_MS;
            if (!settled && !timedOut) {
                // Keep the thumb where the user dropped it and show the loading state until the
                // player's real position catches up (buffering video, slow seek).
                seekBar.setProgress((int) Math.min(pendingSeekTargetMs,
                        Math.max(0, seekBar.getMax())));
                setCurrentTime(pendingSeekTargetMs);
                setTotalTime(duration);
                showLoadingThumb();
                return;
            }
            // 只在加载态结束时打印一次；sought 只证明请求发出，不证明播放器已跳转。
            if (BuildConfig.DEBUG) android.util.Log.i(FocusHookDiagnostics.TAG,
                    "DIAG media seek complete key=" + sbn.getKey()
                            + " result=" + (settled ? "settled" : "timeout")
                            + " target=" + pendingSeekTargetMs + " position=" + position
                            + " elapsed=" + (SystemClock.uptimeMillis() - pendingSeekSince));
            clearPendingSeek();
        }
        int progress = position >= 0 ? (int) Math.min(position, seekBar.getMax()) : 0;
        seekBar.setProgress(progress);
        setCurrentTime(position);
        setTotalTime(duration);
    }

    private static void updateLabel(TextView label, CharSequence value) {
        // 带样式的同文文本仍可能改变颜色或跨度，只对普通字符串去重。
        if (label != null && (!(value instanceof String) || !value.equals(label.getText()))) {
            label.setText(value);
        }
    }

    private void setCurrentTime(long millis) {
        long seconds = Math.max(0L, millis / 1000L);
        if (seconds == currentSecond) return;
        currentSecond = seconds;
        currentTime.setText(formatTime(millis));
    }

    private void setTotalTime(long millis) {
        long seconds = Math.max(0L, millis / 1000L);
        if (seconds == totalSecond) return;
        totalSecond = seconds;
        totalTime.setText(formatTime(millis));
    }

    private void showLoadingThumb() {
        if (seekBar == null || closed) return;
        try {
            if (loadingThumb == null) {
                loadingThumb = new LoadingThumbDrawable(dp(context, 20), nightColor());
            }
            if (seekBar.getThumb() != loadingThumb) {
                if (normalThumb == null) normalThumb = seekBar.getThumb();
                seekBar.setThumb(loadingThumb);
            }
            loadingThumb.start();
        } catch (Throwable ignored) {
            // the loading indicator is best-effort
        }
    }

    private void clearPendingSeek() {
        pendingSeekTargetMs = -1L;
        try {
            if (loadingThumb != null) loadingThumb.stop();
            if (seekBar != null && seekBar.getThumb() == loadingThumb) {
                seekBar.setThumb(normalThumb);
            }
        } catch (Throwable ignored) {
            // restoring the thumb is best-effort
        }
    }

    private int nightColor() {
        boolean night = false;
        try {
            Context reference = systemContext != null ? systemContext : context;
            night = (reference.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            night = false;
        }
        return night ? 0xFFFFFFFF : 0xFF000000;
    }

    /** Small indeterminate rotating arc used as the seek thumb while the player catches up. */
    private static final class LoadingThumbDrawable extends Drawable implements Runnable {
        private final android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF arc = new android.graphics.RectF();
        private final int sizePx;
        private final Handler handler;
        private float angle;
        private boolean running;

        LoadingThumbDrawable(int sizePx, int color) {
            this.sizePx = Math.max(1, sizePx);
            this.handler = new Handler(Looper.getMainLooper());
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, sizePx / 8f));
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(color);
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect bounds = getBounds();
            float inset = paint.getStrokeWidth();
            arc.set(bounds.left + inset, bounds.top + inset,
                    bounds.right - inset, bounds.bottom - inset);
            canvas.drawArc(arc, angle, 100f, false, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }

        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }

        @Override public int getIntrinsicWidth() { return sizePx; }

        @Override public int getIntrinsicHeight() { return sizePx; }

        @Override public void run() {
            if (!running) return;
            angle = (angle + 30f) % 360f;
            invalidateSelf();
            handler.postDelayed(this, 60L);
        }

        void start() {
            if (running) return;
            running = true;
            handler.post(this);
        }

        void stop() {
            running = false;
            handler.removeCallbacks(this);
        }
    }

    static String formatTime(long millis) {
        long totalSeconds = Math.max(0L, millis / 1000L);
        long seconds = totalSeconds % 60;
        return (totalSeconds / 60) + (seconds < 10 ? ":0" : ":") + seconds;
    }

    /** Resolves a SystemUI drawable resource by name; returns null when the ROM lacks it. */
    private static Drawable systemDrawable(Context context, String name) {
        try {
            int id = context.getResources().getIdentifier(name, "drawable",
                    "com.android.systemui");
            if (id != 0) return context.getResources().getDrawable(id);
        } catch (Throwable ignored) {
            // resource lookup failure; fall back to the default seek bar look
        }
        return null;
    }

    /** Resolves a SystemUI media resource by name; falls back when the ROM lacks it. */
    private static int systemColor(Context context, String name, int fallback) {
        try {
            int id = context.getResources().getIdentifier(name, "color", "com.android.systemui");
            if (id != 0) {
                int resolved = context.getResources().getColor(id);
                if (resolved != 0) return resolved;
            }
        } catch (Throwable ignored) {
            // resource lookup failure; use the fallback color
        }
        return fallback;
    }

    private static ViewOutlineProvider roundedOutline(final Context context, final int radiusDp) {
        final int radius = dp(context, radiusDp);
        return new ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        };
    }

    private static Object field(Object target, String name) {
        if (target == null || name == null) return null;
        try {
            return target.getClass().getField(name).get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int dp(Context context, int value) {
        return Math.max(1, Math.round(value * context.getResources().getDisplayMetrics().density));
    }

    private static Context packageContextFor(Context systemUiContext, StatusBarNotification sbn)
            throws Exception {
        try {
            return systemUiContext.createPackageContext(sbn.getPackageName(),
                    Context.CONTEXT_RESTRICTED);
        } catch (Throwable ignored) {
            // Work-profile/package isolation can reject the user context; SystemUI context still
            // allows RemoteViews inflation for layouts whose resources are already resolved.
            return systemUiContext;
        }
    }

    @Override public View view() { return root; }
    @Override public int backdropColor() {
        // 原位切歌会替换 backdropView 的图片。收起时直接读最新图片，不让进度刷新触发采样。
        return backdropView != null && coverColors != null
                ? BannerBackdrop.media(backdropView, coverColors.scrim) : BannerBackdrop.read(root);
    }
    @Override public Context context() { return context; }
    @Override public int widthPx() { return widthPx; }
    @Override public int minHeightPx() { return 0; }
    @Override public String source() { return source; }
    @Override public String layoutSummary() { return "mediaRemoteViews=" + source; }
    @Override public void onAttached() {
        startTicker();
    }
    @Override public boolean isCurrent(StatusBarNotification actual) {
        if (closed || actual == null || actual.getNotification() == null) return false;
        if (!sbn.getKey().equals(actual.getKey())) return false;
        return sameSource(appliedViews, notificationViews(actual.getNotification()),
                sbn == actual, appliedPostTime == actual.getPostTime());
    }

    static boolean sameSource(Object appliedViews, Object nextViews, boolean sameNotification, boolean sameTime) {
        // 会话横幅允许同 key 重发。RemoteViews 已经 apply 到副本，同毫秒换通知也要重新加载。
        return appliedViews == null ? nextViews == null
                : appliedViews == nextViews && sameNotification && sameTime;
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        stopTicker();
        if (loadingThumb != null) loadingThumb.stop();
        handler = null;
        mediaData = null;
        boundArtwork = null;
        boundBadge = null;
        if (seekBar != null) {
            seekBar.session.clear();
            seekBar.setOnSeekBarChangeListener(null);
        }
        if (actionRow != null) {
            for (int slot = 0; slot < actionRow.getChildCount(); slot++) {
                View button = actionRow.getChildAt(slot);
                button.setOnClickListener(null);
                button.setTag(null);
            }
            actionRow = null;
        }
        if (root instanceof ViewGroup) ((ViewGroup) root).removeAllViews();
    }
}
