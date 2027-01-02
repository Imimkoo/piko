package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.ScrollView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.Map;
import java.util.Locale;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.crimera.settings.SettingsRegistry;

/**
 * Small event-driven buffer controls for X's existing Media3 player.
 *
 * - The buffer button is attached once beside X's native speed control.
 * - A seek bar is attached to inline PlayerViews in the home feed.
 * - Buffer thresholds are changed only on native playback-speed events.
 * - Seek-bar state follows native Player.Listener events and a short view-local ticker only
 *   while an inline feed video is actively playing, so the visible clock moves.
 * - No background polling, Activity-wide scan, network request, or extra player is used.
 */
public final class IbrahimBufferControl {
    private static final String TAG = "IbrahimBuffer";

    private static final String PREFS = "ibrahim_x_buffer_control";
    private static final String FORWARD_1X = "forward_ms_100";
    private static final String RESUME_1X = "resume_ms_100";
    private static final String FORWARD_15X = "forward_ms_150";
    private static final String RESUME_15X = "resume_ms_150";
    private static final String FORWARD_2X = "forward_ms_200";
    private static final String RESUME_2X = "resume_ms_200";
    private static final String PROFILE_SCHEMA = "buffer_profile_schema";
    private static final String SETTING_BUFFER_ENABLED = "ibrahim.buffer.enabled";
    private static final String SETTING_HOME_SEEKBAR_ENABLED = "ibrahim.home_seekbar.enabled";

    private static final int DEFAULT_1X_FORWARD = 3;
    private static final int DEFAULT_1X_RESUME = 2;
    private static final int DEFAULT_15X_FORWARD = 3;
    private static final int DEFAULT_15X_RESUME = 2;
    private static final int DEFAULT_2X_FORWARD = 4;
    private static final int DEFAULT_2X_RESUME = 3;

    private static final Object THROTTLE_LOCK = new Object();
    private static final Map<Object, ThrottleState> THROTTLE_STATES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final Map<Object, Object> PLAYER_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<View>> PLAYER_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, WeakReference<Object>> PLAYER_VIEW_PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, SeekBar> PLAYER_INLINE_SEEKBARS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, LinearLayout> PLAYER_INLINE_CONTROLS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, TextView> PLAYER_INLINE_CURRENT_LABELS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, TextView> PLAYER_INLINE_DURATION_LABELS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Runnable> PLAYER_PROGRESS_TICKERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, long[]> ORIGINAL_LOAD_THRESHOLDS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Handler UI_HANDLER = new Handler(Looper.getMainLooper());
    private static final Map<View, Boolean> PLAYER_SEEKING =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> PLAYER_LAYOUT_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context appContext;
    private static volatile WeakReference<View> activePlayerView = new WeakReference<>(null);

    private IbrahimBufferControl() { }

    /** Called directly after X assigns its native Media3 player to a PlayerView. */
    public static void attachPlayerView(Object candidate) {
        if (!(candidate instanceof View)) return;
        View playerView = (View) candidate;
        Activity activity = findActivity(playerView.getContext());
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        Context application = activity.getApplicationContext();
        appContext = application != null ? application : activity;
        if (!isBufferControlEnabled() && !isHomeSeekBarEnabled()) {
            LinearLayout controls = PLAYER_INLINE_CONTROLS.get(playerView);
            if (controls != null) controls.setVisibility(View.GONE);
            stopProgressTicker(playerView);
            return;
        }

        Object player = invoke(playerView, "getPlayer");
        WeakReference<Object> previousReference = PLAYER_VIEW_PLAYERS.get(playerView);
        Object previousPlayer = previousReference == null ? null : previousReference.get();
        if (previousPlayer != null && previousPlayer != player) {
            WeakReference<View> oldViewReference = PLAYER_VIEWS.get(previousPlayer);
            if (oldViewReference != null && oldViewReference.get() == playerView) {
                PLAYER_VIEWS.remove(previousPlayer);
            }
        }

        if (player == null) {
            PLAYER_VIEW_PLAYERS.remove(playerView);
            WeakReference<View> activeReference = activePlayerView;
            if (activeReference == null || activeReference.get() == playerView) {
                activePlayerView = new WeakReference<>(null);
            }
            LinearLayout oldControls = PLAYER_INLINE_CONTROLS.get(playerView);
            if (oldControls != null) oldControls.setVisibility(View.GONE);
            stopProgressTicker(playerView);
            return;
        }

        // X recycles one native Media3 player across feed/fullscreen PlayerViews.
        // Hide the previous overlay before binding this same player elsewhere.
        WeakReference<View> previousPlayerViewReference = PLAYER_VIEWS.get(player);
        View previousPlayerView = previousPlayerViewReference == null
                ? null : previousPlayerViewReference.get();
        if (previousPlayerView != null && previousPlayerView != playerView) {
            LinearLayout previousControls = PLAYER_INLINE_CONTROLS.get(previousPlayerView);
            if (previousControls != null) previousControls.setVisibility(View.GONE);
            stopProgressTicker(previousPlayerView);
            PLAYER_VIEW_PLAYERS.remove(previousPlayerView);
        }

        PLAYER_VIEW_PLAYERS.put(playerView, new WeakReference<>(player));
        PLAYER_VIEWS.put(player, new WeakReference<>(playerView));
        activePlayerView = new WeakReference<>(playerView);
        attachPlayerListener(player, playerView);

        // One post after X binds the player lets its native controls finish layout.
        // This is a one-shot view-local lookup, not a recurring scan or monitor.
        playerView.post(() -> {
            if (playerView.isAttachedToWindow()) attachInlineControls(activity, playerView);
        });
    }

    private static void attachInlineControls(Activity activity, View playerView) {
        if (isHomeSeekBarEnabled()) {
            attachInlineSeekBar(activity, playerView);
        } else {
            LinearLayout controls = PLAYER_INLINE_CONTROLS.get(playerView);
            if (controls != null) controls.setVisibility(View.GONE);
            stopProgressTicker(playerView);
        }
    }

    private static Activity findActivity(Context context) {
        Context current = context;
        for (int depth = 0; depth < 16 && current != null; depth++) {
            if (current instanceof Activity) return (Activity) current;
            if (current instanceof ContextWrapper) {
                Context base = ((ContextWrapper) current).getBaseContext();
                if (base == current) break;
                current = base;
            } else {
                break;
            }
        }
        return null;
    }

    private static void attachInlineSeekBar(Activity activity, View playerView) {
        if (activity == null || playerView == null) return;
        if (!isHomeSeekBarEnabled()) {
            LinearLayout old = PLAYER_INLINE_CONTROLS.get(playerView);
            if (old != null) old.setVisibility(View.GONE);
            stopProgressTicker(playerView);
            return;
        }

        Object player = invoke(playerView, "getPlayer");
        FrameLayout host = playerView instanceof FrameLayout
                ? (FrameLayout) playerView
                : (invoke(playerView, "getOverlayFrameLayout") instanceof FrameLayout
                    ? (FrameLayout) invoke(playerView, "getOverlayFrameLayout") : null);
        if (host == null) return;
        installInlineLayoutListener(activity, playerView);

        LinearLayout controls = PLAYER_INLINE_CONTROLS.get(playerView);
        SeekBar bar = PLAYER_INLINE_SEEKBARS.get(playerView);
        if (controls == null || bar == null) {
            controls = new LinearLayout(activity);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            controls.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            controls.setPadding(dp(activity, 7), 0, dp(activity, 7), 0);
            android.graphics.drawable.GradientDrawable rail =
                    new android.graphics.drawable.GradientDrawable();
            rail.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            rail.setCornerRadius(dp(activity, 10));
            rail.setColor(0xB30A1018);
            rail.setStroke(dp(activity, 1), 0x447D91A5);
            controls.setBackground(rail);
            controls.setElevation(dp(activity, 3));

            TextView currentLabel = createTimeLabel(activity);
            TextView durationLabel = createTimeLabel(activity);
            bar = new SeekBar(activity);
            bar.setMax(1000);
            bar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            bar.setPadding(dp(activity, 4), 0, dp(activity, 4), 0);
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setProgressTintList(ColorStateList.valueOf(0xFF1D9BF0));
            bar.setSecondaryProgressTintList(ColorStateList.valueOf(0x887E8A98));
            bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
            bar.setContentDescription("تقديم الفيديو من الصفحة الرئيسية");

            controls.addView(currentLabel, new LinearLayout.LayoutParams(dp(activity, 43), -2));
            controls.addView(bar, new LinearLayout.LayoutParams(0, dp(activity, 30), 1f));
            controls.addView(durationLabel, new LinearLayout.LayoutParams(dp(activity, 43), -2));

            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar seekBar) {
                    PLAYER_SEEKING.put(playerView, true);
                }
                @Override public void onStopTrackingTouch(SeekBar seekBar) {
                    PLAYER_SEEKING.remove(playerView);
                    Object currentPlayer = invoke(playerView, "getPlayer");
                    long duration = readPlayerTime(currentPlayer, "getDuration");
                    if (currentPlayer != null && duration > 0L) {
                        invokeSeekTo(currentPlayer, duration * seekBar.getProgress() / 1000L);
                        updateInlineSeekBar(seekBar, playerView, currentPlayer);
                    }
                }
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) { }
            });

            PLAYER_INLINE_CONTROLS.put(playerView, controls);
            PLAYER_INLINE_SEEKBARS.put(playerView, bar);
            PLAYER_INLINE_CURRENT_LABELS.put(playerView, currentLabel);
            PLAYER_INLINE_DURATION_LABELS.put(playerView, durationLabel);
        }

        if (controls.getParent() instanceof ViewGroup && controls.getParent() != host) {
            ((ViewGroup) controls.getParent()).removeView(controls);
        }
        if (controls.getParent() != host) {
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 32), Gravity.BOTTOM);
            params.leftMargin = dp(activity, 8);
            params.rightMargin = dp(activity, 8);
            params.bottomMargin = dp(activity, 3);
            host.addView(controls, params);
        }

        boolean inline = isInlinePlayerView(activity, playerView);
        controls.setVisibility(inline ? View.VISIBLE : View.GONE);
        controls.bringToFront();
        updateInlineSeekBar(bar, playerView, player);
        updateProgressTicker(activity, playerView, player);
    }

    private static TextView createTimeLabel(Activity activity) {
        TextView label = new TextView(activity);
        label.setText("٠٠:٠٠");
        label.setTextColor(Color.WHITE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setIncludeFontPadding(false);
        label.setShadowLayer(2f, 0f, 1f, 0xCC000000);
        label.setTextDirection(View.TEXT_DIRECTION_LTR);
        return label;
    }

    private static void installInlineLayoutListener(Activity activity, View playerView) {
        if (PLAYER_LAYOUT_LISTENERS.containsKey(playerView)) return;
        View.OnLayoutChangeListener listener = (view, left, top, right, bottom,
                                                oldLeft, oldTop, oldRight, oldBottom) -> {
            LinearLayout controls = PLAYER_INLINE_CONTROLS.get(view);
            SeekBar bar = PLAYER_INLINE_SEEKBARS.get(view);
            if (controls == null || bar == null) return;
            if (!isHomeSeekBarEnabled() || !isInlinePlayerView(activity, view)) {
                controls.setVisibility(View.GONE);
                stopProgressTicker(view);
                return;
            }
            controls.setVisibility(View.VISIBLE);
            Object activePlayer = invoke(view, "getPlayer");
            updateInlineSeekBar(bar, view, activePlayer);
            updateProgressTicker(activity, view, activePlayer);
        };
        playerView.addOnLayoutChangeListener(listener);
        PLAYER_LAYOUT_LISTENERS.put(playerView, Boolean.TRUE);
    }

    private static boolean isInlinePlayerView(Activity activity, View playerView) {
        if (activity == null || playerView.getVisibility() != View.VISIBLE
                || playerView.getWidth() <= 0 || playerView.getHeight() <= 0) return false;
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager manager = activity.getWindowManager();
        if (manager == null) return false;
        manager.getDefaultDisplay().getMetrics(metrics);
        return playerView.getHeight() < metrics.heightPixels * 0.96f;
    }

    private static void updateInlineSeekBar(SeekBar bar, View playerView, Object player) {
        if (bar == null || playerView == null) return;
        LinearLayout controls = PLAYER_INLINE_CONTROLS.get(playerView);
        if (!isHomeSeekBarEnabled()) {
            if (controls != null) controls.setVisibility(View.GONE);
            stopProgressTicker(playerView);
            return;
        }
        if (player == null) {
            if (controls != null) controls.setVisibility(View.GONE);
            stopProgressTicker(playerView);
            return;
        }

        long duration = readPlayerTime(player, "getDuration");
        if (duration <= 0L) {
            if (controls != null) controls.setVisibility(View.GONE);
            stopProgressTicker(playerView);
            return;
        }

        Activity activity = findActivity(playerView.getContext());
        WeakReference<View> ownerReference = PLAYER_VIEWS.get(player);
        boolean ownsPlayer = ownerReference != null && ownerReference.get() == playerView;
        boolean visible = isHomeSeekBarEnabled()
                && ownsPlayer
                && playerView.isAttachedToWindow()
                && playerView.isShown()
                && isInlinePlayerView(activity, playerView);
        if (controls != null) controls.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            stopProgressTicker(playerView);
            return;
        }
        if (Boolean.TRUE.equals(PLAYER_SEEKING.get(playerView))) return;

        long current = Math.max(0L, Math.min(duration, readPlayerTime(player, "getCurrentPosition")));
        long buffered = Math.max(current, Math.min(duration, readPlayerTime(player, "getBufferedPosition")));
        bar.setProgress((int) (current * 1000L / duration));
        bar.setSecondaryProgress((int) (buffered * 1000L / duration));

        TextView currentLabel = PLAYER_INLINE_CURRENT_LABELS.get(playerView);
        TextView durationLabel = PLAYER_INLINE_DURATION_LABELS.get(playerView);
        if (currentLabel != null) currentLabel.setText(formatPlaybackTime(current));
        if (durationLabel != null) durationLabel.setText(formatPlaybackTime(duration));
    }

    private static String formatPlaybackTime(long milliseconds) {
        long seconds = Math.max(0L, milliseconds) / 1000L;
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long remainder = seconds % 60L;
        String value = hours > 0L
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, remainder)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, remainder);
        return toArabicDigits(value);
    }

    private static void updateProgressTicker(Activity activity, View playerView, Object player) {
        if (!isHomeSeekBarEnabled()
                || !playerView.isAttachedToWindow()
                || !playerView.isShown()
                || !isInlinePlayerView(activity, playerView)
                || !Boolean.TRUE.equals(invoke(player, "isPlaying"))) {
            stopProgressTicker(playerView);
            return;
        }
        if (PLAYER_PROGRESS_TICKERS.containsKey(playerView)) return;

        Runnable ticker = new Runnable() {
            @Override public void run() {
                Object activePlayer = invoke(playerView, "getPlayer");
                LinearLayout controls = PLAYER_INLINE_CONTROLS.get(playerView);
                SeekBar activeBar = PLAYER_INLINE_SEEKBARS.get(playerView);
                if (!isHomeSeekBarEnabled()
                        || !playerView.isAttachedToWindow()
                        || !playerView.isShown()
                        || controls == null || controls.getVisibility() != View.VISIBLE
                        || !Boolean.TRUE.equals(invoke(activePlayer, "isPlaying"))) {
                    stopProgressTicker(playerView);
                    return;
                }
                if (activeBar != null) updateInlineSeekBar(activeBar, playerView, activePlayer);
                if (controls.getVisibility() == View.VISIBLE) {
                    UI_HANDLER.postDelayed(this, 250L);
                } else {
                    stopProgressTicker(playerView);
                }
            }
        };
        PLAYER_PROGRESS_TICKERS.put(playerView, ticker);
        UI_HANDLER.postDelayed(ticker, 250L);
    }

    private static void stopProgressTicker(View playerView) {
        Runnable ticker = PLAYER_PROGRESS_TICKERS.remove(playerView);
        if (ticker != null) UI_HANDLER.removeCallbacks(ticker);
    }

    private static boolean isSettingEnabled(String key, boolean defaultValue) {
        try {
            return !SettingsRegistry.isRegistered(key)
                    || SettingsRegistry.getBooleanOrDefault(key, defaultValue);
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    private static boolean isBufferControlEnabled() {
        return isSettingEnabled(SETTING_BUFFER_ENABLED, true);
    }

    private static boolean isHomeSeekBarEnabled() {
        return isSettingEnabled(SETTING_HOME_SEEKBAR_ENABLED, true);
    }

    private static void invokeSeekTo(Object player, long positionMs) {
        if (player == null) return;
        try {
            findMethod(player.getClass(), "seekTo", long.class)
                    .invoke(player, Math.max(0L, positionMs));
        } catch (Throwable error) {
            Log.w(TAG, "Could not seek from the feed timeline bar", error);
        }
    }

    private static void attachPlayerListener(Object player, View playerView) {
        if (player == null || playerView == null) return;
        PLAYER_VIEWS.put(player, new WeakReference<>(playerView));
        if (PLAYER_LISTENERS.containsKey(player)) {
            applyCurrentPlayerSettings(player, readSpeed(player));
            return;
        }
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerClass = Class.forName(
                    "androidx.media3.common.Player$Listener", false, loader);
            WeakReference<Object> playerReference = new WeakReference<>(player);
            Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        String event = method.getName();
                        Object currentPlayer = playerReference.get();
                        if (currentPlayer != null) {
                            if ("onPlaybackParametersChanged".equals(event)
                                    && args != null && args.length > 0 && args[0] != null) {
                                applyCurrentPlayerSettings(currentPlayer, readSpeedFromParameters(args[0]));
                            }
                            if ("onEvents".equals(event)
                                    || "onPlaybackStateChanged".equals(event)
                                    || "onMediaItemTransition".equals(event)
                                    || "onPositionDiscontinuity".equals(event)
                                    || "onIsPlayingChanged".equals(event)
                                    || "onTimelineChanged".equals(event)) {
                                refreshPlayerUi(currentPlayer);
                            }
                        }

                        if (method.getDeclaringClass() == Object.class) {
                            if ("toString".equals(event)) return "IbrahimBufferPlayerListener";
                            if ("hashCode".equals(event)) return System.identityHashCode(proxy);
                            if ("equals".equals(event)) return proxy == (args == null ? null : args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    });
            player.getClass().getMethod("addListener", listenerClass).invoke(player, listener);
            PLAYER_LISTENERS.put(player, listener);
            applyCurrentPlayerSettings(player, readSpeed(player));
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach to X's native Media3 player events", error);
        }
    }

    private static void refreshPlayerUi(Object player) {
        WeakReference<View> reference = PLAYER_VIEWS.get(player);
        View playerView = reference == null ? null : reference.get();
        if (playerView == null || !playerView.isAttachedToWindow()) return;
        Activity activity = findActivity(playerView.getContext());
        if (activity != null && PLAYER_INLINE_SEEKBARS.get(playerView) == null) {
            attachInlineControls(activity, playerView);
        }
        SeekBar bar = PLAYER_INLINE_SEEKBARS.get(playerView);
        if (bar == null) return;
        updateInlineSeekBar(bar, playerView, player);
        if (activity != null) updateProgressTicker(activity, playerView, player);
    }

    /** Called by the Media3 DefaultLoadControl.shouldStartPlayback hook. */
    public static void beforeShouldStartPlayback(Object loadControl, Object playbackInfo) {
        if (loadControl == null || playbackInfo == null) return;
        if (!isBufferControlEnabled()) {
            restoreOriginalThresholds(loadControl);
            return;
        }
        try {
            float speed = findField(playbackInfo.getClass(), "e").getFloat(playbackInfo);
            applyThresholds(loadControl, speed);
        } catch (Throwable error) {
            Log.w(TAG, "Could not apply the current buffer profile", error);
        }
    }

    /** Called by DefaultLoadControl.shouldContinueLoading; true stops extra loading. */
    public static boolean shouldThrottle(Object loadingParameters) {
        if (!isBufferControlEnabled()) return false;
        try {
            if (loadingParameters == null) return false;
            Object playerKey = findField(loadingParameters.getClass(), "a").get(loadingParameters);
            Object bufferedValue = findField(loadingParameters.getClass(), "d").get(loadingParameters);
            if (playerKey == null || !(bufferedValue instanceof Number)) return false;

            long bufferedUs = ((Number) bufferedValue).longValue();
            float speed = 1.0f;
            try {
                speed = findField(loadingParameters.getClass(), "e").getFloat(loadingParameters);
            } catch (Throwable ignored) { }

            int[] profile = readProfile(preferences(), speed);
            synchronized (THROTTLE_LOCK) {
                ThrottleState state = THROTTLE_STATES.get(playerKey);
                if (state == null) {
                    state = new ThrottleState();
                    THROTTLE_STATES.put(playerKey, state);
                }
                return state.shouldThrottle(bufferedUs, profile[0], profile[1]);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not evaluate the forward-buffer limit; native loading is kept", error);
            return false;
        }
    }

    private static final class ThrottleState {
        private boolean throttling;

        boolean shouldThrottle(long bufferedUs, int forwardSeconds, int resumeSeconds) {
            long forwardUs = Math.max(1, forwardSeconds) * 1_000_000L;
            long resumeUs = Math.max(1, resumeSeconds) * 1_000_000L;
            if (throttling) {
                if (bufferedUs <= resumeUs) throttling = false;
            } else if (bufferedUs >= forwardUs) {
                throttling = true;
            }
            return throttling;
        }
    }

    private static void applyThresholds(Object loadControl, float speed) {
        try {
            Field forwardRemote = findField(loadControl.getClass(), "h");
            Field forwardLocal = findField(loadControl.getClass(), "i");
            Field resumeRemote = findField(loadControl.getClass(), "j");
            Field resumeLocal = findField(loadControl.getClass(), "k");

            synchronized (ORIGINAL_LOAD_THRESHOLDS) {
                if (!ORIGINAL_LOAD_THRESHOLDS.containsKey(loadControl)) {
                    ORIGINAL_LOAD_THRESHOLDS.put(loadControl, new long[]{
                            forwardRemote.getLong(loadControl),
                            forwardLocal.getLong(loadControl),
                            resumeRemote.getLong(loadControl),
                            resumeLocal.getLong(loadControl)
                    });
                }
            }

            int[] profile = readProfile(preferences(), speed);
            long forwardUs = Math.max(1L, profile[0]) * 1_000_000L;
            long resumeUs = Math.max(1L, profile[1]) * 1_000_000L;

            forwardRemote.setLong(loadControl, forwardUs);
            forwardLocal.setLong(loadControl, forwardUs);
            resumeRemote.setLong(loadControl, resumeUs);
            resumeLocal.setLong(loadControl, resumeUs);
        } catch (Throwable error) {
            Log.w(TAG, "Could not update Media3 buffer thresholds", error);
        }
    }

    private static void restoreOriginalThresholds(Object loadControl) {
        long[] original = ORIGINAL_LOAD_THRESHOLDS.get(loadControl);
        if (original == null || original.length != 4) return;
        try {
            findField(loadControl.getClass(), "h").setLong(loadControl, original[0]);
            findField(loadControl.getClass(), "i").setLong(loadControl, original[1]);
            findField(loadControl.getClass(), "j").setLong(loadControl, original[2]);
            findField(loadControl.getClass(), "k").setLong(loadControl, original[3]);
        } catch (Throwable error) {
            Log.w(TAG, "Could not restore X's native buffer thresholds", error);
        }
    }

    private static void applyCurrentPlayerSettings(Object player, float speed) {
        try {
            Object internalPlayer = findField(player.getClass(), "l").get(player);
            if (internalPlayer == null) return;
            Object loadControl = findField(internalPlayer.getClass(), "f").get(internalPlayer);
            Object playbackHandler = findField(internalPlayer.getClass(), "g").get(internalPlayer);
            if (loadControl == null || playbackHandler == null) return;

            Method post = findMethod(playbackHandler.getClass(), "f", Runnable.class);
            post.invoke(playbackHandler, (Runnable) () -> {
                if (isBufferControlEnabled()) applyThresholds(loadControl, speed);
                else restoreOriginalThresholds(loadControl);
            });
        } catch (Throwable error) {
            // Some Player implementations do not expose ExoPlayer's internal LoadControl.
            Log.d(TAG, "Player buffer thresholds are not externally writable", error);
        }
    }

    private static void applyAllPlayerSettings() {
        synchronized (PLAYER_LISTENERS) {
            for (Object player : PLAYER_LISTENERS.keySet()) {
                if (player != null) applyCurrentPlayerSettings(player, readSpeed(player));
            }
        }
        synchronized (THROTTLE_LOCK) {
            for (ThrottleState state : THROTTLE_STATES.values()) {
                if (state != null) state.throttling = false;
            }
        }
    }

    /** Opens the same buffer profile panel from X's native video settings sheet. */
    public static void showBufferSettingsFromVideoMenu() {
        if (!isBufferControlEnabled()) return;
        WeakReference<View> reference = activePlayerView;
        View playerView = reference == null ? null : reference.get();
        if (playerView == null) return;
        Activity activity = findActivity(playerView.getContext());
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        showControls(activity);
    }

    public static boolean hasActivePlayer() {
        if (!isBufferControlEnabled()) return false;
        WeakReference<View> reference = activePlayerView;
        View playerView = reference == null ? null : reference.get();
        return playerView != null && playerView.isShown() && invoke(playerView, "getPlayer") != null;
    }

    public static void showBufferSettings(Activity activity) {
        if (isBufferControlEnabled() && activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            showControls(activity);
        }
    }

    private static void showControls(Activity activity) {
        if (!isBufferControlEnabled()) return;
        SharedPreferences prefs = preferences();
        if (prefs == null || activity == null) return;
        ensureProfilePreferences(prefs);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 16);
        panel.setPadding(pad, dp(activity, 8), pad, dp(activity, 8));

        TextView help = new TextView(activity);
        help.setText("إعداد مستقل لكل سرعة. أوقف التحميل عند وصول البفر للحد الأعلى واستأنفه عند الحد الأقل.");
        help.setTextColor(0xFFB9C4D0);
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        help.setPadding(0, 0, 0, dp(activity, 10));
        panel.addView(help, new LinearLayout.LayoutParams(-1, -2));

        addProfileCard(activity, panel, prefs, 1.0f);
        addProfileCard(activity, panel, prefs, 1.5f);
        addProfileCard(activity, panel, prefs, 2.0f);

        scroll.addView(panel, new ScrollView.LayoutParams(-1, -2));
        new AlertDialog.Builder(activity)
                .setTitle("تحكم البفر")
                .setView(scroll)
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private static void addProfileCard(
            Activity activity, LinearLayout container, SharedPreferences prefs, float speed) {
        int[] values = readProfile(prefs, speed);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 12);
        card.setPadding(pad, dp(activity, 8), pad, dp(activity, 6));

        android.graphics.drawable.GradientDrawable background =
                new android.graphics.drawable.GradientDrawable();
        background.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(activity, 12));
        background.setColor(0xFF202833);
        background.setStroke(dp(activity, 1), 0x554D6377);
        card.setBackground(background);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
        cardParams.bottomMargin = dp(activity, 9);
        container.addView(card, cardParams);

        TextView title = new TextView(activity);
        title.setText(formatSpeed(speed));
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView forwardLabel = new TextView(activity);
        forwardLabel.setTextColor(0xFFE7EDF3);
        forwardLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        forwardLabel.setPadding(0, dp(activity, 8), 0, 0);
        card.addView(forwardLabel, new LinearLayout.LayoutParams(-1, -2));

        SeekBar forward = new SeekBar(activity);
        forward.setMax(9);
        forward.setProgress(values[0] - 1);
        card.addView(forward, new LinearLayout.LayoutParams(-1, -2));

        TextView resumeLabel = new TextView(activity);
        resumeLabel.setTextColor(0xFFE7EDF3);
        resumeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        resumeLabel.setPadding(0, dp(activity, 4), 0, 0);
        card.addView(resumeLabel, new LinearLayout.LayoutParams(-1, -2));

        SeekBar resume = new SeekBar(activity);
        resume.setMax(9);
        resume.setProgress(values[1] - 1);
        card.addView(resume, new LinearLayout.LayoutParams(-1, -2));

        Runnable refreshLabels = () -> {
            int forwardSeconds = forward.getProgress() + 1;
            int resumeSeconds = resume.getProgress() + 1;
            forwardLabel.setText("إيقاف التحميل عند: "
                    + toArabicDigits(String.valueOf(forwardSeconds)) + " ث");
            resumeLabel.setText("استئناف التحميل عند: "
                    + toArabicDigits(String.valueOf(resumeSeconds)) + " ث");
        };
        refreshLabels.run();

        Runnable persist = () -> {
            int forwardSeconds = forward.getProgress() + 1;
            int resumeSeconds = Math.min(resume.getProgress() + 1, forwardSeconds);
            saveProfile(prefs, speed, forwardSeconds, resumeSeconds);
            applyAllPlayerSettings();
            refreshLabels.run();
        };

        forward.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { persist.run(); }
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (resume.getProgress() > progress) resume.setProgress(progress);
                refreshLabels.run();
            }
        });

        resume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { persist.run(); }
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (progress > forward.getProgress()) forward.setProgress(progress);
                refreshLabels.run();
            }
        });
    }

    private static void ensureProfilePreferences(SharedPreferences prefs) {
        if (prefs.getInt(PROFILE_SCHEMA, 0) >= 1) return;
        prefs.edit()
                .putInt(FORWARD_1X, DEFAULT_1X_FORWARD * 1000)
                .putInt(RESUME_1X, DEFAULT_1X_RESUME * 1000)
                .putInt(FORWARD_15X, DEFAULT_15X_FORWARD * 1000)
                .putInt(RESUME_15X, DEFAULT_15X_RESUME * 1000)
                .putInt(FORWARD_2X, DEFAULT_2X_FORWARD * 1000)
                .putInt(RESUME_2X, DEFAULT_2X_RESUME * 1000)
                .putInt(PROFILE_SCHEMA, 1)
                .apply();
    }

    private static int[] readProfile(SharedPreferences prefs, float speed) {
        String forwardKey;
        String resumeKey;
        int defaultForward;
        int defaultResume;
        if (speed >= 1.75f) {
            forwardKey = FORWARD_2X;
            resumeKey = RESUME_2X;
            defaultForward = DEFAULT_2X_FORWARD;
            defaultResume = DEFAULT_2X_RESUME;
        } else if (speed >= 1.25f) {
            forwardKey = FORWARD_15X;
            resumeKey = RESUME_15X;
            defaultForward = DEFAULT_15X_FORWARD;
            defaultResume = DEFAULT_15X_RESUME;
        } else {
            forwardKey = FORWARD_1X;
            resumeKey = RESUME_1X;
            defaultForward = DEFAULT_1X_FORWARD;
            defaultResume = DEFAULT_1X_RESUME;
        }
        if (prefs == null) return new int[]{defaultForward, defaultResume};
        ensureProfilePreferences(prefs);
        int forward = clampSeconds(prefs.getInt(forwardKey, defaultForward * 1000) / 1000, defaultForward);
        int resume = clampSeconds(prefs.getInt(resumeKey, defaultResume * 1000) / 1000, defaultResume);
        resume = Math.min(resume, forward);
        return new int[]{forward, resume};
    }

    private static void saveProfile(
            SharedPreferences prefs, float speed, int forwardSeconds, int resumeSeconds) {
        String forwardKey;
        String resumeKey;
        if (speed >= 1.75f) {
            forwardKey = FORWARD_2X;
            resumeKey = RESUME_2X;
        } else if (speed >= 1.25f) {
            forwardKey = FORWARD_15X;
            resumeKey = RESUME_15X;
        } else {
            forwardKey = FORWARD_1X;
            resumeKey = RESUME_1X;
        }
        int forward = clampSeconds(forwardSeconds, 1);
        int resume = Math.min(clampSeconds(resumeSeconds, 1), forward);
        prefs.edit()
                .putInt(forwardKey, forward * 1000)
                .putInt(resumeKey, resume * 1000)
                .putInt(PROFILE_SCHEMA, 1)
                .apply();
    }

    private static int clampSeconds(int value, int minimum) {
        return Math.max(minimum, Math.min(10, value));
    }

    private static SharedPreferences preferences() {
        Context context = appContext;
        if (context == null) return null;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Object invoke(Object target, String methodName) {
        if (target == null) return null;
        try {
            return findMethod(target.getClass(), methodName).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameters)
            throws NoSuchMethodException {
        Class<?> current = type;
        while (current != null) {
            try {
                Method method = current.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static float readSpeed(Object player) {
        Object parameters = invoke(player, "getPlaybackParameters");
        if (parameters == null) return 1.0f;
        try {
            return findField(parameters.getClass(), "speed").getFloat(parameters);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    private static float readSpeedFromParameters(Object parameters) {
        try {
            return findField(parameters.getClass(), "speed").getFloat(parameters);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    private static long readPlayerTime(Object player, String method) {
        Object value = invoke(player, method);
        return value instanceof Number ? ((Number) value).longValue() : -1L;
    }

    private static Object invokeDefault(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static Object defaultValue(Class<?> type) {
        return invokeDefault(type);
    }

    private static String formatSeconds(long milliseconds) {
        BigDecimal value = BigDecimal.valueOf(Math.max(0L, milliseconds))
                .divide(BigDecimal.valueOf(1000), 1, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros();
        return toArabicDigits(value.toPlainString());
    }

    private static String formatSpeed(float speed) {
        return toArabicDigits(BigDecimal.valueOf((double) speed).stripTrailingZeros().toPlainString()) + "×";
    }

    private static String toArabicDigits(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= '0' && ch <= '9') ch = (char) ('٠' + ch - '0');
            else if (ch == '.') ch = '٫';
            result.append(ch);
        }
        return result.toString();
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
