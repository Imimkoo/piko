package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.Application;
import android.app.LocaleManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.LocaleList;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.newx.bookmarks.BookmarkFolders;
import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.Utils;

/**
 * Automatic watch history backed by Piko's local bookmark-folder JSON store.
 * Each Media3 PlayerView is tracked independently of Ibrahim Buffer Control.
 * A visible, non-ad video is saved on its first observed playing sample.
 */
public final class IbrahimWatchHistory {
    private static final String TAG = "IbrahimWatchHistory";
    private static final long MIN_WATCHED_MS = 0L;
    private static final long SCAN_INTERVAL_MS = 300L;
    private static final String WATCH_HISTORY_SETTING_ID =
            "newx.post_actions_media.ibrahim_buffer.watch_history_enabled";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Ibrahim-Watch-History");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<Object, PlayerTrack> PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Application application;
    private static volatile Activity resumedActivity;
    private static volatile boolean installed;
    private static volatile boolean scanScheduled;

    private static final Pattern STATUS_PATH = Pattern.compile(
            "(?:ext_tw_video|amplify_video|tweet_video|/status/)/?(\\d{8,25})",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern NAMED_STATUS_ID = Pattern.compile(
            "(?:status|tweet|media|video)[^0-9]{0,12}(\\d{8,25})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Runnable SCAN = new Runnable() {
        @Override public void run() {
            scanScheduled = false;
            Activity activity = resumedActivity;
            if (!isUsable(activity)) return;

            List<Object> players;
            synchronized (PLAYERS) {
                players = new ArrayList<>(PLAYERS.keySet());
            }
            for (Object player : players) {
                if (player == null) continue;
                PlayerTrack track = PLAYERS.get(player);
                if (track == null) continue;
                View view = track.view.get();
                if (view == null || !view.isAttachedToWindow()) {
                    PLAYERS.remove(player);
                    continue;
                }
                long now = SystemClock.elapsedRealtime();
                if (!view.isShown() || invoke(view, "getPlayer") != player) {
                    track.lastSampleElapsedMs = now;
                    continue;
                }
                Rect visible = new Rect();
                if (!view.getGlobalVisibleRect(visible) || visible.isEmpty()) {
                    track.lastSampleElapsedMs = now;
                    continue;
                }
                recordIfQualified(player, track, now);
            }
            scheduleScan();
        }
    };

    private IbrahimWatchHistory() { }

    /** Called after X's Media3 PlayerView.setPlayer receives its player. */
    public static void attachPlayerView(Object rawView) {
        if (!installed) install();
        if (!(rawView instanceof View)) return;
        View view = (View) rawView;
        Object player = invoke(view, "getPlayer");
        if (player == null) return;

        PlayerTrack track = PLAYERS.get(player);
        if (track == null) {
            track = new PlayerTrack();
            PLAYERS.put(player, track);
        }
        track.view = new java.lang.ref.WeakReference<>(view);
        scheduleScan();
    }

    /** Initializes Arabic locale and a scanner independent of Ibrahim Buffer Control. */
    public static synchronized void install() {
        if (installed) return;
        Context context = Utils.getContext();
        if (context == null) return;
        Context appContext = context.getApplicationContext();
        if (!(appContext instanceof Application)) return;

        Application app = (Application) appContext;
        application = app;
        setArabicAsDefault(app);
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityResumed(Activity activity) {
                resumedActivity = activity;
                scheduleScan();
            }
            @Override public void onActivityPaused(Activity activity) {
                if (activity.isInPictureInPictureMode()) {
                    resumedActivity = activity;
                } else if (resumedActivity == activity) {
                    resumedActivity = null;
                }
            }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) {
                if (resumedActivity == activity) resumedActivity = null;
            }
        });
        installed = true;
        STORAGE.execute(() -> BookmarkFolders.ensureWatchHistoryFolder(app));
    }

    /** Opens the Piko folder screen directly at the automatically maintained history folder. */
    public static void show(Activity activity) {
        BookmarkFolders.openWatchHistory(activity);
    }

    private static void scheduleScan() {
        if (resumedActivity == null || scanScheduled) return;
        scanScheduled = true;
        MAIN.postDelayed(SCAN, SCAN_INTERVAL_MS);
    }

    private static void recordIfQualified(Object player, PlayerTrack track, long now) {
        try {
            Object mediaItem = invoke(player, "getCurrentMediaItem");
            if (mediaItem == null) {
                track.lastSampleElapsedMs = now;
                track.wasPlaying = false;
                track.savedThisPlayback = false;
                IbrahimVideoTranslationOverlay.clear(track.view.get());
                return;
            }

            Object metadata = property(mediaItem, "mediaMetadata");
            Object localConfiguration = property(mediaItem, "localConfiguration");
            String mediaId = clean(asString(property(mediaItem, "mediaId")));
            String mediaUri = clean(asString(property(localConfiguration, "uri")));
            String metadataText = firstNonEmpty(
                    asString(property(metadata, "description")),
                    asString(property(metadata, "title")),
                    asString(property(metadata, "displayTitle")),
                    asString(property(metadata, "subtitle"))
            );
            String postId = extractPostId(mediaId, mediaUri, metadataText);
            View playerView = track.view.get();
            if (postId.isEmpty()) {
                track.lastSampleElapsedMs = now;
                track.wasPlaying = false;
                track.savedThisPlayback = false;
                IbrahimVideoTranslationOverlay.clear(playerView);
                return;
            }

            IbrahimVideoTranslationOverlay.update(playerView, postId);

            if (Boolean.TRUE.equals(invoke(player, "isPlayingAd"))) {
                track.lastSampleElapsedMs = now;
                track.wasPlaying = false;
                track.savedThisPlayback = false;
                IbrahimVideoTranslationOverlay.clear(playerView);
                return;
            }
            if (!Boolean.TRUE.equals(invoke(player, "isPlaying"))) {
                track.lastSampleElapsedMs = now;
                track.wasPlaying = false;
                return;
            }

            if (!postId.equals(track.currentPostId)) {
                track.currentPostId = postId;
                track.watchedMs = 0L;
                track.savedThisPlayback = false;
                track.wasPlaying = false;
                track.lastSampleElapsedMs = now;
            }
            if (!track.wasPlaying) {
                track.wasPlaying = true;
                track.savedThisPlayback = false;
                track.watchedMs = 0L;
                track.lastSampleElapsedMs = now;
            } else {
                long previous = track.lastSampleElapsedMs;
                long elapsed = previous <= 0L ? 0L : now - previous;
                // The scanner normally ticks every 300 ms. Ignore long gaps rather than
                // counting time spent paused, hidden, or stalled as watched time.
                if (elapsed > 0L && elapsed <= SCAN_INTERVAL_MS * 2L) {
                    track.watchedMs += elapsed;
                }
                track.lastSampleElapsedMs = now;
            }

            if (track.watchedMs < MIN_WATCHED_MS) return;
            if (!SettingsRegistry.getBooleanOrDefault(WATCH_HISTORY_SETTING_ID, true)) return;
            if (track.savedThisPlayback || postId.equals(track.pendingPostId)) return;

            String title = firstNonEmpty(
                    asString(property(metadata, "title")),
                    asString(property(metadata, "displayTitle")),
                    asString(property(metadata, "description")),
                    asString(property(metadata, "subtitle")),
                    "فيديو شاهدته"
            );
            String artwork = clean(asString(property(metadata, "artworkUri")));
            if (!isHttpUrl(artwork)) artwork = "";

            Context context = application != null ? application : Utils.getContext();
            if (context == null) return;
            Context savedContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;

            track.pendingPostId = postId;
            final String savedId = postId;
            final String savedTitle = title;
            final String savedArtwork = artwork;
            STORAGE.execute(() -> {
                boolean saved = false;
                try {
                    saved = BookmarkFolders.recordWatchedVideo(
                            savedContext, savedId, savedTitle, savedArtwork
                    );
                } catch (Throwable error) {
                    Log.w(TAG, "Could not add video to Piko watch history", error);
                }
                final boolean stored = saved;
                MAIN.post(() -> {
                    PlayerTrack current = PLAYERS.get(player);
                    if (current == track && savedId.equals(current.pendingPostId)) {
                        current.pendingPostId = "";
                        if (stored) {
                            current.savedPostId = savedId;
                            current.savedThisPlayback = true;
                        }
                    }
                });
            });
        } catch (Throwable error) {
            Log.w(TAG, "Could not inspect the current X video", error);
        }
    }

    private static String extractPostId(String mediaId, String mediaUri, String metadataText) {
        if (isStatusId(mediaId)) return mediaId;
        String[] sources = {mediaUri, mediaId, metadataText};
        for (String source : sources) {
            if (isStatusId(source)) return source;
            Matcher matcher = STATUS_PATH.matcher(source == null ? "" : source);
            if (matcher.find()) return matcher.group(1);
            matcher = NAMED_STATUS_ID.matcher(source == null ? "" : source);
            if (matcher.find()) return matcher.group(1);
        }
        return "";
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            String candidate = clean(value);
            if (!candidate.isEmpty()) return candidate;
        }
        return "";
    }

    private static boolean isStatusId(String value) {
        return value != null && value.matches("\\d{8,25}");
    }

    private static boolean isHttpUrl(String value) {
        return value != null && (value.startsWith("https://") || value.startsWith("http://"));
    }

    private static void setArabicAsDefault(Application app) {
        try {
            Locale arabic = Locale.forLanguageTag("ar");
            Locale.setDefault(arabic);
            Configuration configuration = app.getResources().getConfiguration();
            if (!"ar".equals(configuration.getLocales().get(0).getLanguage())) {
                configuration.setLocales(new LocaleList(arabic));
                app.getResources().updateConfiguration(configuration, app.getResources().getDisplayMetrics());
            }
            if (Build.VERSION.SDK_INT >= 33) {
                LocaleManager manager = app.getSystemService(LocaleManager.class);
                if (manager != null) {
                    LocaleList current = manager.getApplicationLocales();
                    if (current.isEmpty() || !"ar".equals(current.get(0).getLanguage())) {
                        manager.setApplicationLocales(LocaleList.forLanguageTags("ar"));
                    }
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not force Arabic app locale", error);
        }
    }

    private static boolean isUsable(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static Object property(Object target, String name) {
        if (target == null) return null;
        String getter = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        Object value = invoke(target, getter);
        if (value != null) return value;
        try {
            Field field = findField(target.getClass(), name);
            return field.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            Method method = findMethod(target.getClass(), name);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    private static Method findMethod(Class<?> type, String name) throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException(name);
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }

    private static final class PlayerTrack {
        java.lang.ref.WeakReference<View> view = new java.lang.ref.WeakReference<>(null);
        String currentPostId = "";
        String savedPostId = "";
        String pendingPostId = "";
        boolean wasPlaying;
        boolean savedThisPlayback;
        long watchedMs;
        long lastSampleElapsedMs;
    }
}
