package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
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
import android.widget.AlertDialog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;

/**
 * Small event-driven buffer controls for X's existing Media3 player.
 *
 * - The buffer button is attached once beside X's native speed control.
 * - A seek bar is attached to inline PlayerViews in the home feed.
 * - Buffer thresholds are changed only on native playback-speed events.
 * - Seek-bar state is refreshed only from native Player.Listener events.
 * - No timer, polling loop, Activity-wide scan, network request, or extra player is used.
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
    private static final Map<View, TextView> PLAYER_BUTTONS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, SeekBar> PLAYER_INLINE_SEEKBARS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> PLAYER_SEEKING =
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
        activePlayerView = new WeakReference<>(playerView);

        Object player = invoke(playerView, "getPlayer");
        if (player != null) {
            PLAYER_VIEWS.put(player, new WeakReference<>(playerView));
            attachPlayerListener(player);
        }

        // One post after X binds the player lets its native controls finish layout.
        // This is a one-shot view-local lookup, not a recurring scan or monitor.
        playerView.post(() -> {
            if (playerView.isAttachedToWindow()) attachInlineControls(activity, playerView);
        });
    }

    private static void attachInlineControls(Activity activity, View playerView) {
        View anchor = findBufferAnchor(activity, playerView);
        if (anchor != null) attachBufferButton(activity, playerView, anchor);
        attachInlineSeekBar(activity, playerView);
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

    private static View findBufferAnchor(Activity activity, View playerView) {
        View speed = findSpeedControl(activity, playerView);
        if (speed != null) return speed;

        String[] fallbackIds = {
                "av_player_button_audio",
                "av_player_button_volume",
                "av_player_button_mute",
                "exo_audio_track",
                "exo_settings",
                "av_player_button_cast",
                "av_player_button_pip",
                "exo_minimal_fullscreen"
        };
        for (String name : fallbackIds) {
            int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
            if (id == 0) continue;
            View candidate = playerView.findViewById(id);
            if (candidate != null && candidate.isShown()) return candidate;
        }
        return null;
    }

    private static View findSpeedControl(Activity activity, View playerView) {
        String[] knownIds = {
                "exo_playback_speed",
                "exo_styled_controls_speed",
                "exo_controls_playback_speed",
                "immersive_video_playback_speed_control",
                "av_player_button_speed",
                "av_player_button_playback_speed",
                "playback_speed"
        };
        for (String name : knownIds) {
            int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
            if (id == 0) continue;
            View candidate = playerView.findViewById(id);
            if (candidate != null && candidate.isShown()) return candidate;
        }

        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(playerView);
        while (!pending.isEmpty()) {
            View candidate = pending.removeFirst();
            if (candidate != playerView && candidate.getVisibility() != View.GONE
                    && isSpeedControl(activity, candidate)) return candidate;
            if (candidate instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) candidate;
                for (int i = 0; i < group.getChildCount(); i++) {
                    pending.addLast(group.getChildAt(i));
                }
            }
        }
        return null;
    }

    private static boolean isSpeedControl(Activity activity, View view) {
        try {
            if (view.getId() != View.NO_ID) {
                String name = activity.getResources().getResourceEntryName(view.getId())
                        .toLowerCase(java.util.Locale.ROOT);
                if (name.contains("speed") || name.contains("playback_rate")) return true;
            }
        } catch (Throwable ignored) { }

        CharSequence description = view.getContentDescription();
        if (description != null) {
            String value = description.toString().toLowerCase(java.util.Locale.ROOT);
            if (value.contains("speed") || value.contains("سرعة")) return true;
        }

        if (view instanceof TextView) {
            String value = ((TextView) view).getText().toString().trim()
                    .toLowerCase(java.util.Locale.ROOT);
            return value.matches("([0-9٠-٩۰-۹]+([.,٫][0-9٠-٩۰-۹]+)?\\s*[x×])|(speed)|(سرعة)");
        }
        return false;
    }

    private static void attachBufferButton(Activity activity, View playerView, View anchor) {
        try {
            if (!anchor.isShown()) return;
            ViewGroup parent = anchor.getParent() instanceof ViewGroup
                    ? (ViewGroup) anchor.getParent() : null;
            if (parent == null) return;

            TextView button = PLAYER_BUTTONS.get(playerView);
            if (button == null) {
                button = createPlayerButton(activity, playerView);
                PLAYER_BUTTONS.put(playerView, button);
            }

            if (parent instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) parent;
                boolean isSpeed = isSpeedControl(activity, anchor);
                int desiredIndex = row.indexOfChild(anchor) + (isSpeed ? 1 : 0);

                if (button.getParent() == row) {
                    int currentIndex = row.indexOfChild(button);
                    if (currentIndex == desiredIndex) {
                        button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
                        updateButton(button, playerView);
                        return;
                    }
                    row.removeView(button);
                } else if (button.getParent() instanceof ViewGroup) {
                    ((ViewGroup) button.getParent()).removeView(button);
                }

                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        dp(activity, 40), dp(activity, 40));
                params.gravity = Gravity.CENTER_VERTICAL;
                params.leftMargin = dp(activity, 1);
                params.rightMargin = dp(activity, 1);
                row.addView(button, Math.max(0, Math.min(desiredIndex, row.getChildCount())), params);
            } else {
                FrameLayout host = findFrameLayoutParent(anchor);
                if (host == null && playerView instanceof FrameLayout) {
                    host = (FrameLayout) playerView;
                }
                if (host == null) return;

                if (button.getParent() instanceof ViewGroup) {
                    ((ViewGroup) button.getParent()).removeView(button);
                }

                int[] anchorLocation = new int[2];
                int[] hostLocation = new int[2];
                anchor.getLocationOnScreen(anchorLocation);
                host.getLocationOnScreen(hostLocation);
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        dp(activity, 40), dp(activity, 40), Gravity.TOP | Gravity.START);
                boolean isSpeed = isSpeedControl(activity, anchor);
                params.leftMargin = Math.max(0, isSpeed
                        ? anchorLocation[0] - hostLocation[0] + anchor.getWidth() + dp(activity, 1)
                        : anchorLocation[0] - hostLocation[0] - dp(activity, 41));
                params.topMargin = Math.max(0, anchorLocation[1] - hostLocation[1]
                        + Math.max(0, (anchor.getHeight() - dp(activity, 40)) / 2));
                host.addView(button, params);
                button.bringToFront();
            }

            button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
            updateButton(button, playerView);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the buffer button beside X's player speed control", error);
        }
    }

    private static FrameLayout findFrameLayoutParent(View view) {
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (parent instanceof FrameLayout) return (FrameLayout) parent;
            parent = ((View) parent).getParent();
        }
        return null;
    }

    private static TextView createPlayerButton(Activity activity, View playerView) {
        TextView button = new TextView(activity);
        button.setGravity(Gravity.CENTER);
        button.setText("◷");
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        button.setTypeface(android.graphics.Typeface.create("sans-serif",
                android.graphics.Typeface.NORMAL));
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setMinWidth(dp(activity, 40));
        button.setMinHeight(dp(activity, 40));
        button.setPadding(0, 0, 0, 0);
        button.setElevation(0f);
        button.setClickable(true);
        button.setFocusable(true);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setContentDescription("إعدادات البفر للفيديو الحالي");
        button.setOnClickListener(view -> {
            Activity host = findActivity(playerView.getContext());
            if (host != null && !host.isFinishing() && !host.isDestroyed()) {
                showControls(host);
            }
        });
        return button;
    }

    private static void attachInlineSeekBar(Activity activity, View playerView) {
        if (activity == null || playerView == null) return;
        Object player = invoke(playerView, "getPlayer");
        FrameLayout host = playerView instanceof FrameLayout
                ? (FrameLayout) playerView
                : (invoke(playerView, "getOverlayFrameLayout") instanceof FrameLayout
                    ? (FrameLayout) invoke(playerView, "getOverlayFrameLayout") : null);
        if (host == null || !isInlinePlayerView(activity, playerView)) return;

        SeekBar bar = PLAYER_INLINE_SEEKBARS.get(playerView);
        if (bar == null) {
            bar = new SeekBar(activity);
            bar.setMax(1000);
            bar.setPadding(dp(activity, 8), 0, dp(activity, 8), 0);
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setProgressTintList(ColorStateList.valueOf(0xFF1D9BF0));
            bar.setSecondaryProgressTintList(ColorStateList.valueOf(0x887E8A98));
            bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
            bar.setContentDescription("تقديم الفيديو من الصفحة الرئيسية");
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar seekBar) {
                    PLAYER_SEEKING.put(playerView, true);
                }

                @Override public void onStopTrackingTouch(SeekBar seekBar) {
                    PLAYER_SEEKING.remove(playerView);
                    Object currentPlayer = invoke(playerView, "getPlayer");
                    long duration = readPlayerTime(currentPlayer, "getDuration");
                    if (currentPlayer != null && duration > 0L) {
                        long target = duration * seekBar.getProgress() / 1000L;
                        invokeSeekTo(currentPlayer, target);
                    }
                }

                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) { }
            });
            PLAYER_INLINE_SEEKBARS.put(playerView, bar);
        }

        if (bar.getParent() instanceof ViewGroup && bar.getParent() != host) {
            ((ViewGroup) bar.getParent()).removeView(bar);
        }
        if (bar.getParent() != host) {
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 22), Gravity.BOTTOM);
            params.leftMargin = dp(activity, 12);
            params.rightMargin = dp(activity, 12);
            params.bottomMargin = dp(activity, 3);
            host.addView(bar, params);
        }

        bar.setVisibility(View.VISIBLE);
        bar.bringToFront();
        updateInlineSeekBar(bar, playerView, player);
    }

    private static boolean isInlinePlayerView(Activity activity, View playerView) {
        if (playerView.getWidth() <= 0 || playerView.getHeight() <= 0) return false;
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager manager = activity.getWindowManager();
        if (manager == null) return false;
        manager.getDefaultDisplay().getMetrics(metrics);
        return playerView.getHeight() < metrics.heightPixels * 0.88f;
    }

    private static void updateInlineSeekBar(SeekBar bar, View playerView, Object player) {
        if (bar == null || playerView == null || bar.getVisibility() != View.VISIBLE) return;
        if (player == null) {
            bar.setVisibility(View.GONE);
            return;
        }
        long duration = readPlayerTime(player, "getDuration");
        if (duration <= 0L) {
            bar.setVisibility(View.GONE);
            return;
        }
        if (Boolean.TRUE.equals(PLAYER_SEEKING.get(playerView))) return;

        long current = Math.max(0L, Math.min(duration, readPlayerTime(player, "getCurrentPosition")));
        long buffered = Math.max(current, Math.min(duration, readPlayerTime(player, "getBufferedPosition")));
        bar.setProgress((int) (current * 1000L / duration));
        bar.setSecondaryProgress((int) (buffered * 1000L / duration));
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

    private static void attachPlayerListener(Object player) {
        if (player == null || PLAYER_LISTENERS.containsKey(player)) return;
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
            PLAYER_VIEWS.put(player, new WeakReference<>(
                    activePlayerView == null ? null : activePlayerView.get()));
            applyCurrentPlayerSettings(player, readSpeed(player));
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach to X's native Media3 player events", error);
        }
    }

    private static void refreshPlayerUi(Object player) {
        WeakReference<View> reference = PLAYER_VIEWS.get(player);
        View playerView = reference == null ? null : reference.get();
        if (playerView == null || !playerView.isAttachedToWindow()) return;

        TextView button = PLAYER_BUTTONS.get(playerView);
        if (button != null) updateButton(button, playerView);

        SeekBar bar = PLAYER_INLINE_SEEKBARS.get(playerView);
        if (bar != null) updateInlineSeekBar(bar, playerView, player);
    }

    private static void updateButton(TextView button, View playerView) {
        Object player = invoke(playerView, "getPlayer");
        long bufferedMs = readBufferedAheadMs(player);
        button.setText("◷");
        button.setContentDescription("إعدادات البفر. المحمّل حاليًا "
                + formatSeconds(bufferedMs) + " ثانية");
        button.setVisibility(playerView.isShown() ? View.VISIBLE : View.INVISIBLE);
    }

    private static long readBufferedAheadMs(Object player) {
        if (player == null) return 0L;
        try {
            long current = ((Number) invoke(player, "getCurrentPosition")).longValue();
            long buffered = ((Number) invoke(player, "getBufferedPosition")).longValue();
            return Math.max(0L, buffered - current);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /** Called by the Media3 DefaultLoadControl.shouldStartPlayback hook. */
    public static void beforeShouldStartPlayback(Object loadControl, Object playbackInfo) {
        if (loadControl == null || playbackInfo == null) return;
        try {
            float speed = findField(playbackInfo.getClass(), "e").getFloat(playbackInfo);
            applyThresholds(loadControl, speed);
        } catch (Throwable error) {
            Log.w(TAG, "Could not apply the current buffer profile", error);
        }
    }

    /** Called by DefaultLoadControl.shouldContinueLoading; true stops extra loading. */
    public static boolean shouldThrottle(Object loadingParameters) {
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

    private static void applyCurrentPlayerSettings(Object player, float speed) {
        try {
            Object internalPlayer = findField(player.getClass(), "l").get(player);
            if (internalPlayer == null) return;
            Object loadControl = findField(internalPlayer.getClass(), "f").get(internalPlayer);
            Object playbackHandler = findField(internalPlayer.getClass(), "g").get(internalPlayer);
            if (loadControl == null || playbackHandler == null) return;

            Method post = findMethod(playbackHandler.getClass(), "f", Runnable.class);
            post.invoke(playbackHandler, (Runnable) () -> applyThresholds(loadControl, speed));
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

    private static void showControls(Activity activity) {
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
