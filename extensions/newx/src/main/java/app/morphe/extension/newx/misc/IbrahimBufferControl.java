package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.app.AlertDialog;
import android.app.Application;
import android.app.PictureInPictureParams;
import android.app.LocaleManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.LocaleList;
import android.text.InputType;
import android.util.Log;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.crimera.settings.SettingsRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Ibrahim X's player-integrated buffer control.
 *
 * A compact buffer-settings icon is inserted beside X's native playback-speed control.
 * X's native speed tap and long-press behavior remain intact. Profile changes are persisted and
 * pushed to each active player's Media3 LoadControl immediately on its playback thread.
 */
public final class IbrahimBufferControl {
    private static final String TAG = "IbrahimBuffer";
    private static final String PREFS = "ibrahim_x_buffer_control";
    private static final String FORWARD_MS = "forward_ms";
    private static final String RESUME_MS = "resume_ms";
    private static final int DEFAULT_FORWARD_MS = 3000;
    private static final int DEFAULT_RESUME_MS = 2000;
    private static final String DEFAULT_MODE = "default_mode";
    private static final String BOOSTED = "boosted";
    private static final String PROFILE_SCHEMA = "buffer_profile_schema";
    private static final String FORWARD_1X = "forward_ms_100";
    private static final String RESUME_1X = "resume_ms_100";
    private static final String FORWARD_15X = "forward_ms_150";
    private static final String RESUME_15X = "resume_ms_150";
    private static final String FORWARD_2X = "forward_ms_200";
    private static final String RESUME_2X = "resume_ms_200";
    private static final String STOP_NEXT_PREFETCH = "stop_next_video_prefetch";
    private static final Object THROTTLE_LOCK = new Object();
    private static final Map<Object, ThrottleState> THROTTLE_STATES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<View, TextView> PLAYER_BUTTONS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, String> PLAYER_PIP_CONFIGS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, View> PLAYER_CONTROL_ANCHORS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, SeekBar> PLAYER_INLINE_SEEKBARS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> PLAYER_SEEKING =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile WeakReference<View> activePlayerView = new WeakReference<>(null);
    private static final Map<Object, Object> PLAYER_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> PLAYER_SPEED_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> PLAYER_IDS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Boolean> PLAYER_IS_PLAYING =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<View>> PLAYER_VIEW_BY_PLAYER =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, String> PLAYER_VIDEO_LAYOUTS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Boolean> SCREEN_OFF_PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile BroadcastReceiver screenStateReceiver;
    private static volatile AudioDeviceCallback audioDeviceCallback;
    private static volatile Object backgroundPolicyPausedPlayer;
    private static volatile boolean backgroundPolicyPausedPlayback;
    private static final String BACKGROUND_MODE_SETTING_ID =
            "newx.post_actions_media.ibrahim_buffer.background_mode";
    private static final String BACKGROUND_MODE_ALWAYS = "always";
    private static final String BACKGROUND_MODE_HEADPHONES = "headphones";
    private static final String BACKGROUND_MODE_OFF = "off";
    private static volatile boolean screenIsOff;
    private static volatile boolean appInBackground;
    private static volatile boolean inPictureInPicture;
    private static volatile int startedActivityCount;
    private static final Map<Object, String> PLAYER_CODECS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Activity resumedActivity;
    private static volatile Context appContext;
    private static volatile boolean installed;
    private static volatile String lastThresholdStatus = "بانتظار تطبيق القيم على مشغل الفيديو";
    private static volatile long lastForwardThresholdUs = -1L;
    private static volatile long lastResumeThresholdUs = -1L;
    private static volatile long lastTreeScan;
    private static final Runnable SCAN = new Runnable() {
        @Override public void run() {
            Activity activity = resumedActivity;
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            try {
                long now = android.os.SystemClock.uptimeMillis();
                View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
                if (decor != null && now - lastTreeScan >= 500L) {
                    scanTree(activity, decor);
                    lastTreeScan = now;
                }
                synchronized (PLAYER_BUTTONS) {
                    for (Map.Entry<View, TextView> entry : PLAYER_BUTTONS.entrySet()) {
                        View playerView = entry.getKey();
                        TextView button = entry.getValue();
                        if (playerView == null || button == null || !playerView.isAttachedToWindow()) continue;
                        Object player = invoke(playerView, "getPlayer");
                        if (player != null) {
                            attachCodecListener(player);
                            attachSpeedListener(player);
                        }
                        updateButton(button, playerView, player);
                    }
                }
                // Record active playback repeatedly; the first PlayerView bind often happens
                // before the viewer has watched long enough to qualify for history.
                synchronized (PLAYER_SPEED_LISTENERS) {
                    for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                        if (player != null) IbrahimWatchHistory.record(player);
                    }
                }
                synchronized (PLAYER_INLINE_SEEKBARS) {
                    for (Map.Entry<View, SeekBar> entry : PLAYER_INLINE_SEEKBARS.entrySet()) {
                        View playerView = entry.getKey();
                        if (playerView == null || !playerView.isAttachedToWindow()) continue;
                        updateInlineSeekBar(entry.getValue(), playerView, invoke(playerView, "getPlayer"));
                    }
                }
            } catch (Throwable error) {
                Log.w(TAG, "Player scan failed", error);
            }
            MAIN.postDelayed(this, 250L);
        }
    };

    private IbrahimBufferControl() {
    }

    public static void install() {
        installWithContext(Utils.getContext());
    }

    private static synchronized void installWithContext(Context context) {
        if (installed) {
            if (context instanceof Activity && resumedActivity != context) {
                resumedActivity = (Activity) context;
                MAIN.removeCallbacks(SCAN);
                lastTreeScan = 0L;
                MAIN.post(SCAN);
            }
            return;
        }
        if (context == null) return;
        Context applicationContext = context.getApplicationContext();
        if (applicationContext == null) return;
        appContext = applicationContext;
        if (!(applicationContext instanceof Application)) return;

        Application application = (Application) applicationContext;
        setArabicAsDefault(application);
        registerScreenStateReceiver(application);
        registerAudioDeviceCallback(application);
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) {
                startedActivityCount++;
                appInBackground = false;
                inPictureInPicture = activity.isInPictureInPictureMode();
                resumeAfterBackgroundPolicy(backgroundPolicyPausedPlayer);
                backgroundPolicyPausedPlayer = null;
                backgroundPolicyPausedPlayback = false;
                applyAudioOnlyMode();
            }
            @Override public void onActivityResumed(Activity activity) {
                resumedActivity = activity;
                appInBackground = false;
                inPictureInPicture = activity.isInPictureInPictureMode();
                backgroundPolicyPausedPlayer = null;
                backgroundPolicyPausedPlayback = false;
                applyAudioOnlyMode();
                MAIN.removeCallbacks(SCAN);
                lastTreeScan = 0L;
                MAIN.post(SCAN);
            }
            @Override public void onActivityPaused(Activity activity) {
                inPictureInPicture = activity.isInPictureInPictureMode();
                if (resumedActivity == activity) {
                    resumedActivity = null;
                    MAIN.removeCallbacks(SCAN);
                }
            }
            @Override public void onActivityStopped(Activity activity) {
                if (startedActivityCount > 0) startedActivityCount--;
                inPictureInPicture = activity.isInPictureInPictureMode();
                if (inPictureInPicture) {
                    appInBackground = false;
                } else if (startedActivityCount == 0) {
                    appInBackground = true;
                }
                applyAudioOnlyMode();
                scheduleBackgroundPolicyRefresh();
            }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) {
                if (resumedActivity == activity) resumedActivity = null;
            }
        });
        installed = true;
        if (context instanceof Activity) {
            resumedActivity = (Activity) context;
            MAIN.removeCallbacks(SCAN);
            lastTreeScan = 0L;
            MAIN.post(SCAN);
        }
    }

    private static synchronized void registerScreenStateReceiver(Application application) {
        if (screenStateReceiver != null) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    screenIsOff = true;
                    applyAudioOnlyMode();
                } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    screenIsOff = false;
                    // Keep audio-only playback when X remains in the background after unlock.
                    applyAudioOnlyMode();
                }
                scheduleBackgroundPolicyRefresh();
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                application.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                application.registerReceiver(receiver, filter);
            }
            screenStateReceiver = receiver;
        } catch (Throwable error) {
            Log.w(TAG, "Could not register screen-state receiver", error);
        }
    }

    /** Re-evaluate background policy whenever a wired, USB, Bluetooth or other route changes. */
    private static synchronized void registerAudioDeviceCallback(Application application) {
        if (audioDeviceCallback != null) return;
        AudioManager manager = application.getSystemService(AudioManager.class);
        if (manager == null) return;
        AudioDeviceCallback callback = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                MAIN.post(IbrahimBufferControl::applyAudioOnlyMode);
            }

            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                MAIN.post(IbrahimBufferControl::applyAudioOnlyMode);
            }
        };
        try {
            manager.registerAudioDeviceCallback(callback, MAIN);
            audioDeviceCallback = callback;
        } catch (Throwable error) {
            Log.w(TAG, "Could not monitor output-device changes", error);
        }
    }

    /** Matches YouTube's three background-playback choices. */
    private static boolean isBackgroundPlaybackAllowed() {
        String mode = SettingsRegistry.getStringOrDefault(
                BACKGROUND_MODE_SETTING_ID,
                BACKGROUND_MODE_ALWAYS);
        if (BACKGROUND_MODE_OFF.equals(mode)) return false;
        if (BACKGROUND_MODE_ALWAYS.equals(mode)) return true;
        if (!BACKGROUND_MODE_HEADPHONES.equals(mode)) return true;
        return hasExternalAudioOutput();
    }

    private static boolean hasExternalAudioOutput() {
        Context context = appContext;
        if (context == null) return false;
        try {
            AudioManager manager = context.getSystemService(AudioManager.class);
            if (manager == null) return false;
            AudioDeviceInfo[] outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo output : outputs) {
                if (output == null || !output.isSink()) continue;
                int type = output.getType();
                if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        || type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                        || type == AudioDeviceInfo.TYPE_UNKNOWN
                        || type == 18 /* TYPE_TELEPHONY (API 30) */) {
                    continue;
                }
                return true;
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not inspect active audio outputs", error);
        }
        return false;
    }

    private static void pauseForBackgroundPolicy(Object player) {
        if (player == null || backgroundPolicyPausedPlayback) return;
        Object ready = invoke(player, "getPlayWhenReady");
        Object playing = invoke(player, "isPlaying");
        if (!Boolean.TRUE.equals(ready) && !Boolean.TRUE.equals(playing)) return;
        try {
            Method pause = findMethod(player.getClass(), "pause");
            pause.invoke(player);
            backgroundPolicyPausedPlayer = player;
            backgroundPolicyPausedPlayback = true;
        } catch (Throwable error) {
            Log.w(TAG, "Could not pause playback while background policy is disabled", error);
        }
    }

    private static void resumeAfterBackgroundPolicy(Object player) {
        if (!backgroundPolicyPausedPlayback || player == null
                || backgroundPolicyPausedPlayer != player) return;
        try {
            Method play = findMethod(player.getClass(), "play");
            play.invoke(player);
            backgroundPolicyPausedPlayer = null;
            backgroundPolicyPausedPlayback = false;
        } catch (Throwable error) {
            Log.w(TAG, "Could not resume playback after output route became eligible", error);
        }
    }

    /**
     * X's own BackgroundAudio manager disables audio tracks for players that are not
     * registered as approved background-audio sources. Keep Ibrahim-managed X players
     * eligible; enterAudioOnlyMode() independently disables their video track on screen-off.
     */
    public static boolean shouldKeepBackgroundAudio(Object candidatePlayer) {
        if (candidatePlayer == null) return false;
        synchronized (PLAYER_SPEED_LISTENERS) {
            if (PLAYER_SPEED_LISTENERS.containsKey(candidatePlayer)) return true;
            for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                if (player == candidatePlayer) return true;
                if (player != null) {
                    try {
                        if (player.equals(candidatePlayer)) return true;
                    } catch (Throwable ignored) { }
                }
            }
        }
        return false;
    }

    /**
     * When the display turns off, disable the video track on active Media3 players.
     * Media3 then keeps requesting the audio adaptation only for streams that expose
     * separate audio/video tracks. The original track selection is restored on screen-on.
     */
    /**
     * Video-only tracks are disabled whenever the display is locked, the user selected
     * background audio, or X left the foreground without entering PiP. A PiP session
     * keeps video enabled until the user taps its music-note action.
     */
    /** X's native threshold is one second only when Ibrahim's selected mode allows background audio. */
    public static int getNativeBackgroundMinDurationSeconds() {
        return isBackgroundPlaybackAllowed() ? 1 : 0;
    }

    /** Returns the ExoPlayer currently attached to X's active PlayerView. */
    public static Object getActivePlayer() {
        View view = activePlayerView == null ? null : activePlayerView.get();
        return view == null ? null : invoke(view, "getPlayer");
    }

    /** Active X video container, used to recover the post URL for watch history. */
    public static View getActivePlayerView() {
        WeakReference<View> reference = activePlayerView;
        return reference == null ? null : reference.get();
    }

    /** Resumed X activity, if one exists. */
    public static Activity getResumedActivity() {
        Activity activity = resumedActivity;
        return activity == null || activity.isFinishing() || activity.isDestroyed() ? null : activity;
    }

    /** Opens watch history from the native immersive-video options sheet. */
    public static void showWatchHistoryFromVideoMenu() {
        Activity activity = getResumedActivity();
        if (activity == null) {
            View playerView = getActivePlayerView();
            activity = playerView == null ? null : findActivity(playerView.getContext());
        }
        if (activity != null) IbrahimWatchHistory.show(activity);
    }

    /**
     * Make the feed container follow the decoded video's actual aspect ratio.
     * The view remains full width; height is derived from the real video dimensions,
     * so portrait, square and landscape clips are not forced into one preset ratio.
     */
    private static long number(Object value, long fallback) {
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }

    private static void applyNaturalVideoLayout(View playerView, Object videoSize) {
        if (playerView == null || videoSize == null) return;
        int videoWidth = (int) number(invoke(videoSize, "getWidth"), 0L);
        int videoHeight = (int) number(invoke(videoSize, "getHeight"), 0L);
        Object ratioValue = invoke(videoSize, "getPixelWidthHeightRatio");
        float pixelRatio = ratioValue instanceof Number
                ? ((Number) ratioValue).floatValue() : 1.0f;
        if (videoWidth <= 0 || videoHeight <= 0 || pixelRatio <= 0f) return;

        float aspectRatio = (videoWidth * pixelRatio) / (float) videoHeight;
        if (aspectRatio < 0.12f || aspectRatio > 4.0f) return;

        try {
            // Media3 RESIZE_MODE_FIT: preserve the whole frame without cropping or stretching.
            Method resize = findMethod(playerView.getClass(), "setResizeMode", int.class);
            resize.invoke(playerView, 0);
        } catch (Throwable ignored) { }

        android.util.DisplayMetrics metrics = playerView.getResources().getDisplayMetrics();
        int screenWidth = Math.max(1, metrics.widthPixels);
        int availableWidth = playerView.getWidth();
        android.view.ViewParent parent = playerView.getParent();
        if (parent instanceof View && ((View) parent).getWidth() > availableWidth) {
            availableWidth = ((View) parent).getWidth();
        }
        // A recycled inline player can initially inherit a narrow placeholder width.
        // Prefer the full content width in that case, then let X's parent apply its margins.
        if (availableWidth < screenWidth * 0.55f) {
            availableWidth = screenWidth - dp(playerView.getContext(), 24);
        }
        if (availableWidth <= 0) return;

        int targetHeight = Math.max(1, Math.round(availableWidth / aspectRatio));
        String layoutKey = videoWidth + "x" + videoHeight + ":" + availableWidth + "x" + targetHeight;
        if (layoutKey.equals(PLAYER_VIDEO_LAYOUTS.get(playerView))) return;

        ViewGroup.LayoutParams params = playerView.getLayoutParams();
        if (params == null) return;
        params.width = ViewGroup.LayoutParams.MATCH_PARENT;
        params.height = targetHeight;
        if (params instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) params).gravity = Gravity.CENTER;
        } else if (params instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) params).gravity = Gravity.CENTER_HORIZONTAL;
        }
        playerView.setLayoutParams(params);
        playerView.requestLayout();
        PLAYER_VIDEO_LAYOUTS.put(playerView, layoutKey);

        // Resize only a simple one-child holder; never overwrite a complex post layout.
        if (parent instanceof ViewGroup) {
            ViewGroup holder = (ViewGroup) parent;
            if (holder.getChildCount() == 1
                    && holder.getWidth() >= availableWidth - dp(playerView.getContext(), 12)) {
                ViewGroup.LayoutParams holderParams = holder.getLayoutParams();
                if (holderParams != null && holderParams.height > 0
                        && holderParams.height < targetHeight) {
                    holderParams.height = targetHeight;
                    holder.setLayoutParams(holderParams);
                }
            }
        }
    }

    /** Opens the same Ibrahim buffer panel from X's native immersive-video options sheet. */
    public static void showBufferSettingsFromVideoMenu() {
        Activity activity = resumedActivity;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        View playerView = activePlayerView == null ? null : activePlayerView.get();
        showBufferSettings(activity);
    }

    private static void scheduleBackgroundPolicyRefresh() {
        // Let X's native service finish its own pause/resume transition first.
        // Re-apply twice to avoid losing the audio-only selection to that lifecycle race.
        MAIN.postDelayed(IbrahimBufferControl::applyAudioOnlyMode, 350L);
        MAIN.postDelayed(IbrahimBufferControl::applyAudioOnlyMode, 1000L);
    }

    private static void applyAudioOnlyMode() {
        final boolean backgroundRequested =
                screenIsOff || (appInBackground && !inPictureInPicture);
        final boolean audioOnly = backgroundRequested && isBackgroundPlaybackAllowed();
        if (backgroundRequested && !audioOnly) {
            Object currentPlayer = getActivePlayer();
            pauseForBackgroundPolicy(currentPlayer);
            final ArrayDeque<Object> restore;
            synchronized (SCREEN_OFF_PLAYERS) {
                restore = new ArrayDeque<>(SCREEN_OFF_PLAYERS.keySet());
                SCREEN_OFF_PLAYERS.clear();
            }
            for (Object player : restore) {
                if (player != null) setVideoTrackDisabled(player, false);
            }
            return;
        }
        if (audioOnly) {
            Object activePlayer = getActivePlayer();
            if (activePlayer == null) activePlayer = backgroundPolicyPausedPlayer;
            if (activePlayer == null) {
                Log.w(TAG, "X player is not available for audio-only background policy");
                return;
            }
            resumeAfterBackgroundPolicy(activePlayer);

            final ArrayDeque<Object> players = new ArrayDeque<>();
            synchronized (PLAYER_SPEED_LISTENERS) {
                for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                    if (player != null) players.add(player);
                }
            }
            for (Object player : players) {
                boolean active = Boolean.TRUE.equals(PLAYER_IS_PLAYING.get(player));
                Object ready = invoke(player, "getPlayWhenReady");
                active = active || Boolean.TRUE.equals(ready);
                if (!active) continue;
                synchronized (SCREEN_OFF_PLAYERS) {
                    SCREEN_OFF_PLAYERS.put(player, true);
                }
                setVideoTrackDisabled(player, true);
            }
            return;
        }
        final ArrayDeque<Object> restore;
        synchronized (SCREEN_OFF_PLAYERS) {
            restore = new ArrayDeque<>(SCREEN_OFF_PLAYERS.keySet());
            SCREEN_OFF_PLAYERS.clear();
        }
        for (Object player : restore) {
            if (player != null) setVideoTrackDisabled(player, false);
        }
    }

    private static void updatePictureInPictureParams(Activity activity, View playerView) {
        if (Build.VERSION.SDK_INT < 26 || activity == null || playerView == null) return;
        try {
            int width = Math.max(1, playerView.getWidth());
            int height = Math.max(1, playerView.getHeight());
            if (width <= 1 || height <= 1) {
                width = 16;
                height = 9;
            }
            double ratio = (double) width / (double) height;
            if (ratio < 0.5d || ratio > 2.39d) {
                width = 16;
                height = 9;
            }

            boolean autoEnter = true;
            String configKey = width + "x" + height + ":" + autoEnter;
            synchronized (PLAYER_PIP_CONFIGS) {
                if (configKey.equals(PLAYER_PIP_CONFIGS.get(playerView))) return;
            }

            PictureInPictureParams.Builder builder =
                    new PictureInPictureParams.Builder().setAspectRatio(new Rational(width, height));
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setAutoEnterEnabled(autoEnter);
            }

            activity.setPictureInPictureParams(builder.build());
            synchronized (PLAYER_PIP_CONFIGS) {
                PLAYER_PIP_CONFIGS.put(playerView, configKey);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not update X picture-in-picture actions", error);
        }
    }

    private static void setVideoTrackDisabled(Object player, boolean disabled) {
        try {
            Object parameters = invoke(player, "getTrackSelectionParameters");
            if (parameters == null) return;
            Object builder = invoke(parameters, "buildUpon");
            if (builder == null) return;
            Method setDisabled = findMethod(builder.getClass(), "setTrackTypeDisabled", int.class, boolean.class);
            setDisabled.invoke(builder, 2, disabled); // C.TRACK_TYPE_VIDEO
            Object updated = invoke(builder, "build");
            if (updated == null) return;
            Method setter = findCompatibleMethod(player.getClass(), "setTrackSelectionParameters", updated);
            if (setter == null) throw new NoSuchMethodException("setTrackSelectionParameters");
            setter.invoke(player, updated);
        } catch (Throwable error) {
            Log.w(TAG, "Could not switch the active video to audio-only mode", error);
        }
    }

    private static Method findCompatibleMethod(Class<?> type, String name, Object argument) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!name.equals(method.getName()) || method.getParameterCount() != 1) continue;
                if (argument == null || method.getParameterTypes()[0].isAssignableFrom(argument.getClass())) {
                    try {
                        method.setAccessible(true);
                        return method;
                    } catch (Throwable ignored) { }
                }
            }
        }
        return null;
    }

    /** Called immediately after X binds a Media3 PlayerView to its player. */
    public static void attachPlayerView(Object candidate) {
        if (!(candidate instanceof View)) return;
        View playerView = (View) candidate;
        Activity activity = findActivity(playerView.getContext());
        if (activity == null) return;
        installWithContext(activity);
        try {
            if (isPlayerView(playerView)) {
                activePlayerView = new WeakReference<>(playerView);
                updatePictureInPictureParams(activity, playerView);
                playerView.post(() -> updatePictureInPictureParams(activity, playerView));
                Object player = invoke(playerView, "getPlayer");
                if (player != null) {
                    PLAYER_VIEW_BY_PLAYER.put(player, new WeakReference<>(playerView));
                    attachCodecListener(player);
                    attachSpeedListener(player);
                    Object videoSize = invoke(player, "getVideoSize");
                    if (videoSize != null) {
                        playerView.post(() -> applyNaturalVideoLayout(playerView, videoSize));
                    }
                }
                // Buffer settings are opened from the video post menu, not from a fragile
                // button injected into X's native playback-control row.
                attachInlineSeekBar(activity, playerView);
            }
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (decor != null) scanTree(activity, decor);
        } catch (Throwable error) {
            Log.w(TAG, "Could not initialize Ibrahim's native speed menu", error);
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

    private static Activity resolveActivity(View playerView) {
        Activity activity = playerView == null ? null : findActivity(playerView.getContext());
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) return activity;
        activity = resumedActivity;
        return activity != null && !activity.isFinishing() && !activity.isDestroyed()
                ? activity : null;
    }

    private static void setArabicAsDefault(Application application) {
        try {
            Locale arabic = Locale.forLanguageTag("ar");
            Locale.setDefault(arabic);
            if (Build.VERSION.SDK_INT >= 33) {
                LocaleManager manager = application.getSystemService(LocaleManager.class);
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

    private static void scanTree(Activity activity, View view) {
        if (view == null) return;
        if (isPlayerView(view)) {
            activePlayerView = new WeakReference<>(view);
            updatePictureInPictureParams(activity, view);
            Object player = invoke(view, "getPlayer");
            if (player != null) {
                PLAYER_VIEW_BY_PLAYER.put(player, new WeakReference<>(view));
                attachCodecListener(player);
                attachSpeedListener(player);
                Object videoSize = invoke(player, "getVideoSize");
                if (videoSize != null) {
                    view.post(() -> applyNaturalVideoLayout(view, videoSize));
                }
                IbrahimWatchHistory.record(player);
            }
            // Keep the timeline seek bar, but do not inject a second control into
            // X's speed/audio row. Ibrahim Buffer is available from the video's menu.
            attachInlineSeekBar(activity, view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                scanTree(activity, group.getChildAt(index));
            }
        }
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
                "exo_fullscreen",
                "av_player_button_cast",
                "av_player_button_pip",
                "exo_minimal_fullscreen"
        };
        for (String idName : fallbackIds) {
            int id = activity.getResources().getIdentifier(idName, "id", activity.getPackageName());
            if (id == 0) continue;
            View candidate = playerView.findViewById(id);
            if (candidate != null && candidate.isShown()) return candidate;
        }

        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(playerView);
        View lastBottomControl = null;
        int playerHeight = Math.max(1, playerView.getHeight());
        int[] playerLocation = new int[2];
        playerView.getLocationOnScreen(playerLocation);
        while (!pending.isEmpty()) {
            View candidate = pending.removeFirst();
            if (candidate != playerView && candidate.isShown()) {
                String idName = "";
                try {
                    if (candidate.getId() != View.NO_ID) {
                        idName = activity.getResources().getResourceEntryName(candidate.getId())
                                .toLowerCase(Locale.ROOT);
                    }
                } catch (Throwable ignored) { }
                CharSequence description = candidate.getContentDescription();
                String desc = description == null ? "" : description.toString().toLowerCase(Locale.ROOT);
                if (containsAny(idName + " " + desc,
                        "audio", "volume", "mute", "speaker", "sound", "صوت", "مستوى الصوت")) {
                    return candidate;
                }
                if (candidate.isClickable() &&
                        containsAny(idName + " " + desc, "fullscreen", "full_screen", "pip", "cast", "settings")) {
                    int[] location = new int[2];
                    candidate.getLocationOnScreen(location);
                    if (location[1] - playerLocation[1] > playerHeight * 0.55f) {
                        lastBottomControl = candidate;
                    }
                }
            }
            if (candidate instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) candidate;
                for (int i = 0; i < group.getChildCount(); i++) pending.addLast(group.getChildAt(i));
            }
        }
        return lastBottomControl;
    }

    private static boolean containsAny(String value, String... terms) {
        if (value == null || value.isEmpty()) return false;
        for (String term : terms) if (value.contains(term)) return true;
        return false;
    }

    private static View findOwningPlayerView(View view) {
        View current = view;
        while (current != null) {
            if (isPlayerView(current)) return current;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private static FrameLayout findFrameLayoutParent(View view) {
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (parent instanceof FrameLayout) return (FrameLayout) parent;
            parent = ((View) parent).getParent();
        }
        return null;
    }

    private static void attachAtNativeSpeedControl(Activity activity, View anchor) {
        try {
            ViewGroup parent = anchor.getParent() instanceof ViewGroup
                    ? (ViewGroup) anchor.getParent() : null;
            if (parent == null || !anchor.isShown()) return;

            View playerView = findOwningPlayerView(anchor);
            if (playerView == null) {
                WeakReference<View> active = activePlayerView;
                playerView = active == null ? null : active.get();
            }
            View key = playerView != null ? playerView : anchor;
            TextView button = PLAYER_BUTTONS.get(key);
            if (button == null) {
                button = createPlayerButton(activity, key);
                PLAYER_BUTTONS.put(key, button);
            }
            PLAYER_CONTROL_ANCHORS.put(key, anchor);

            if (parent instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) parent;
                boolean nativeSpeed = isSpeedControl(activity, anchor);
                int desiredIndex = row.indexOfChild(anchor) + (nativeSpeed ? 1 : 0);
                if (button.getParent() == row) {
                    int currentIndex = row.indexOfChild(button);
                    if (currentIndex == desiredIndex) {
                        button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
                        updateButton(button, key, playerView == null ? null : invoke(playerView, "getPlayer"));
                        return;
                    }
                    row.removeView(button);
                } else if (button.getParent() instanceof ViewGroup) {
                    ((ViewGroup) button.getParent()).removeView(button);
                }
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        Math.max(dp(activity, 40), anchor.getLayoutParams().width),
                        Math.max(dp(activity, 40), anchor.getLayoutParams().height));
                params.gravity = Gravity.CENTER_VERTICAL;
                params.weight = 0f;
                params.leftMargin = dp(activity, 1);
                params.rightMargin = dp(activity, 1);
                button.setMinWidth(dp(activity, 40));
                button.setMinHeight(dp(activity, 40));
                int index = row.indexOfChild(anchor) + (nativeSpeed ? 1 : 0);
                row.addView(button, Math.max(0, Math.min(index, row.getChildCount())), params);
                button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
            } else {
                FrameLayout host = parent instanceof FrameLayout
                        ? (FrameLayout) parent : findFrameLayoutParent(anchor);
                if (host == null) return;
                if (button.getParent() instanceof ViewGroup) {
                    ((ViewGroup) button.getParent()).removeView(button);
                }
                int[] anchorLocation = new int[2];
                int[] hostLocation = new int[2];
                anchor.getLocationOnScreen(anchorLocation);
                host.getLocationOnScreen(hostLocation);
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        Math.max(dp(activity, 40), anchor.getWidth()),
                        Math.max(dp(activity, 40), anchor.getHeight()),
                        Gravity.TOP | Gravity.START);
                boolean nativeSpeed = isSpeedControl(activity, anchor);
                params.leftMargin = Math.max(0, nativeSpeed
                        ? anchorLocation[0] - hostLocation[0] + anchor.getWidth() + dp(activity, 1)
                        : anchorLocation[0] - hostLocation[0] - dp(activity, 41));
                params.topMargin = Math.max(0,
                        anchorLocation[1] - hostLocation[1] +
                        Math.max(0, (anchor.getHeight() - dp(activity, 40)) / 2));
                host.addView(button, params);
                button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
                button.bringToFront();
            }

            Object player = playerView == null ? null : invoke(playerView, "getPlayer");
            if (player != null) attachSpeedListener(player);
            updateButton(button, key, player);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach to X's speed control", error);
        }
    }

    private static void attachInlineSeekBar(Activity activity, View playerView) {
        if (activity == null || playerView == null) return;
        Object player = invoke(playerView, "getPlayer");
        FrameLayout host = playerView instanceof FrameLayout
                ? (FrameLayout) playerView
                : (invoke(playerView, "getOverlayFrameLayout") instanceof FrameLayout
                    ? (FrameLayout) invoke(playerView, "getOverlayFrameLayout") : null);
        if (host == null) return;

        SeekBar bar = PLAYER_INLINE_SEEKBARS.get(playerView);
        if (!isInlinePlayerView(activity, playerView)) {
            if (bar != null) bar.setVisibility(View.GONE);
            return;
        }
        if (bar == null) {
            bar = new SeekBar(activity);
            bar.setMax(1000);
            bar.setPadding(dp(activity, 8), 0, dp(activity, 8), 0);
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setProgressTintList(ColorStateList.valueOf(0xFF1D9BF0));
            bar.setSecondaryProgressTintList(ColorStateList.valueOf(0x887E8A98));
            bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
            bar.setContentDescription("تقديم الفيديو في الصفحة الرئيسية");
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
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getMetrics(metrics);
        return playerView.getHeight() < metrics.heightPixels * 0.88f;
    }

    private static void updateInlineSeekBar(SeekBar bar, View playerView, Object player) {
        if (bar == null || playerView == null) return;
        if (bar.getVisibility() != View.VISIBLE) return;
        if (player == null) {
            bar.setVisibility(View.GONE);
            return;
        }
        long duration = readPlayerTime(player, "getDuration");
        if (duration <= 0L) {
            bar.setVisibility(View.GONE);
            return;
        }
        bar.setVisibility(View.VISIBLE);
        if (Boolean.TRUE.equals(PLAYER_SEEKING.get(playerView))) return;
        long current = Math.max(0L, Math.min(duration, readPlayerTime(player, "getCurrentPosition")));
        long buffered = Math.max(current, Math.min(duration, readPlayerTime(player, "getBufferedPosition")));
        bar.setProgress((int) (current * 1000L / duration));
        bar.setSecondaryProgress((int) (buffered * 1000L / duration));
    }

    private static long readPlayerTime(Object player, String method) {
        Object value = invoke(player, method);
        return value instanceof Number ? ((Number) value).longValue() : -1L;
    }

    private static void invokeSeekTo(Object player, long positionMs) {
        if (player == null) return;
        try {
            Method seekTo = findMethod(player.getClass(), "seekTo", long.class);
            seekTo.invoke(player, Math.max(0L, positionMs));
        } catch (Throwable error) {
            Log.w(TAG, "Could not seek from the inline timeline bar", error);
        }
    }

    private static boolean isPlayerView(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if ("androidx.media3.ui.PlayerView".equals(type.getName())) return true;
        }
        // X may wrap Media3 PlayerView in a subclass or a player container.
        return view instanceof ViewGroup && invoke(view, "getPlayer") != null;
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
        for (String idName : knownIds) {
            int id = activity.getResources().getIdentifier(idName, "id", activity.getPackageName());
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
                for (int i = 0; i < group.getChildCount(); i++) pending.addLast(group.getChildAt(i));
            }
        }
        return null;
    }

    private static boolean isSpeedControl(Activity activity, View view) {
        try {
            int id = view.getId();
            if (id != View.NO_ID) {
                String entry = activity.getResources().getResourceEntryName(id).toLowerCase(Locale.ROOT);
                if (entry.contains("speed") || entry.contains("playback_rate")) return true;
            }
        } catch (Throwable ignored) { }
        CharSequence description = view.getContentDescription();
        if (description != null) {
            String value = description.toString().toLowerCase(Locale.ROOT);
            if (value.contains("speed") || value.contains("سرعة")) return true;
        }
        if (view instanceof TextView) {
            String value = ((TextView) view).getText().toString().trim().toLowerCase(Locale.ROOT);
            if (value.matches("([0-9٠-٩۰-۹]+([.,٫][0-9٠-٩۰-۹]+)?\\s*[x×])|(speed)|(سرعة)")) return true;
        }
        return false;
    }

    private static TextView createPlayerButton(Activity activity, View playerView) {
        TextView button = new TextView(activity);
        button.setGravity(Gravity.CENTER);
        button.setText("◷");
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        button.setTypeface(android.graphics.Typeface.create(
                "sans-serif", android.graphics.Typeface.NORMAL));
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
            Activity currentActivity = resolveActivity(playerView);
            if (currentActivity != null) showControls(currentActivity, playerView);
        });
        return button;
    }

    private static void toggleBoosted(Activity activity, View playerView) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return;
        boolean boosted = !prefs.getBoolean(BOOSTED, false);
        prefs.edit().putBoolean(BOOSTED, boosted).apply();
        resetThrottleStates();
        Object player = invoke(playerView, "getPlayer");
        if (player != null) applyCurrentPlayerSettings(player, readSpeed(player));
        int forward = effectiveSeconds(prefs, FORWARD_MS, DEFAULT_FORWARD_MS, boosted);
        int resume = effectiveSeconds(prefs, RESUME_MS, DEFAULT_RESUME_MS, boosted);
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            Toast.makeText(activity,
                    "البفر الأمامي " + toArabicDigits(String.valueOf(forward / 1000)) +
                    " ث · الاستئناف " + toArabicDigits(String.valueOf(resume / 1000)) + " ث",
                    Toast.LENGTH_SHORT).show();
        }
        TextView button = PLAYER_BUTTONS.get(playerView);
        if (button != null) updateButton(button, playerView, player);
    }

    private static int effectiveSeconds(SharedPreferences prefs, String key, int fallbackMs, boolean boosted) {
        boolean useDefault = prefs.getBoolean(DEFAULT_MODE, true);
        int baseMs = useDefault ? fallbackMs : prefs.getInt(key, fallbackMs);
        return Math.max(0, (baseMs + (boosted ? 1000 : 0)) / 1000);
    }

    private static void resetThrottleStates() {
        synchronized (THROTTLE_LOCK) {
            for (ThrottleState state : THROTTLE_STATES.values()) {
                if (state != null) state.policy.reset();
            }
        }
    }

    private static void updateButton(TextView button, View playerView, Object player) {
        button.setText("◷");
        if (player == null) {
            button.setContentDescription("فتح إعدادات البفر");
        } else {
            long bufferedMs = readBufferedAheadMs(player);
            button.setContentDescription("إعدادات البفر. المحمّل حاليًا " +
                    formatSeconds(bufferedMs) + " ثانية");
        }
        if (playerView != null) {
            button.setVisibility(playerView.isShown() ? View.VISIBLE : View.INVISIBLE);
        }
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

    private static void attachCodecListener(Object player) {
        if (PLAYER_LISTENERS.containsKey(player)) return;
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerClass = Class.forName(
                    "androidx.media3.exoplayer.analytics.AnalyticsListener", false, loader);
            Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onVideoDecoderInitialized".equals(method.getName())
                                && args != null && args.length >= 2 && args[1] != null) {
                            PLAYER_CODECS.put(player, String.valueOf(args[1]));
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        if (method.getReturnType() == float.class) return 0f;
                        if (method.getReturnType() == double.class) return 0d;
                        return null;
                    });
            Method add = player.getClass().getMethod("addAnalyticsListener", listenerClass);
            add.invoke(player, listener);
            PLAYER_LISTENERS.put(player, listener);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the codec listener", error);
        }
    }

    private static void attachSpeedListener(Object player) {
        if (player == null || PLAYER_SPEED_LISTENERS.containsKey(player)) return;
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerClass = Class.forName(
                    "androidx.media3.common.Player$Listener", false, loader);
            Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onPlaybackParametersChanged".equals(method.getName())
                                && args != null && args.length >= 1 && args[0] != null) {
                            float speed = readSpeedFromParameters(args[0]);
                            resetThrottleStates();
                            applyCurrentPlayerSettings(player, speed);
                        }
                        if ("onIsPlayingChanged".equals(method.getName())
                                && args != null && args.length >= 1 && args[0] instanceof Boolean) {
                            PLAYER_IS_PLAYING.put(player, (Boolean) args[0]);
                        }
                        if ("onVideoSizeChanged".equals(method.getName())
                                && args != null && args.length >= 1 && args[0] != null) {
                            WeakReference<View> reference = PLAYER_VIEW_BY_PLAYER.get(player);
                            View playerView = reference == null ? null : reference.get();
                            Object changedSize = args[0];
                            if (playerView != null) {
                                MAIN.post(() -> applyNaturalVideoLayout(playerView, changedSize));
                            }
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        if (method.getReturnType() == float.class) return 0f;
                        if (method.getReturnType() == double.class) return 0d;
                        return null;
                    });
            Method add = player.getClass().getMethod("addListener", listenerClass);
            add.invoke(player, listener);
            PLAYER_SPEED_LISTENERS.put(player, listener);
            Object playerId = invoke(player, "getPlayerId");
            if (playerId != null) PLAYER_IDS.put(player, playerId);
            Object isPlaying = invoke(player, "isPlaying");
            if (isPlaying instanceof Boolean) PLAYER_IS_PLAYING.put(player, (Boolean) isPlaying);
            applyCurrentPlayerSettings(player, readSpeed(player));
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the playback-speed listener", error);
        }
    }

    private static float readSpeedFromParameters(Object parameters) {
        try {
            return findField(parameters.getClass(), "speed").getFloat(parameters);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    /**
     * ExoPlayerImpl (j0) owns ExoPlayerImplInternal (u0) in field l.
     * The internal player owns the actual LoadControl in field f and its playback-thread
     * HandlerWrapper in field g. Queue the write there so speed changes are applied on
     * the same thread that evaluates shouldStartPlayback.
     */
    private static void applyCurrentPlayerSettings(Object player, float speed) {
        try {
            Object internalPlayer = findField(player.getClass(), "l").get(player);
            if (internalPlayer == null) throw new IllegalStateException("Missing ExoPlayer internal instance");
            Object loadControl = findField(internalPlayer.getClass(), "f").get(internalPlayer);
            Object playbackHandler = findField(internalPlayer.getClass(), "g").get(internalPlayer);
            if (loadControl == null || playbackHandler == null) {
                throw new IllegalStateException("Missing LoadControl or playback handler");
            }
            Method post = findMethod(playbackHandler.getClass(), "f", Runnable.class);
            post.invoke(playbackHandler, (Runnable) () -> applyThresholds(loadControl, speed));
        } catch (Throwable error) {
            lastThresholdStatus = "تعذر جدولة تطبيق البفر: " + error.getClass().getSimpleName();
            Log.w(TAG, "Could not queue buffer thresholds on the playback thread", error);
        }
    }

    private static String readCodec(Object player) {
        if (player == null) return "غير متاح";
        String codec = PLAYER_CODECS.get(player);
        return codec == null || codec.isEmpty() ? "جارٍ التعرف على الترميز" : codec;
    }

    private static float readSpeed(Object player) {
        if (player == null) return 1.0f;
        try {
            Object parameters = invoke(player, "getPlaybackParameters");
            Field speed = findField(parameters.getClass(), "speed");
            return speed.getFloat(parameters);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    /** True only while an X video player is currently attached and visible. */
    public static boolean hasActivePlayer() {
        WeakReference<View> reference = activePlayerView;
        View playerView = reference == null ? null : reference.get();
        if (playerView == null || !playerView.isShown()) return false;
        return invoke(playerView, "getPlayer") != null;
    }

    /** Opens Ibrahim's persisted buffer profiles from the Piko settings page or a video menu. */
    public static void showBufferSettings(Activity activity) {
        WeakReference<View> reference = activePlayerView;
        View playerView = reference == null ? null : reference.get();
        showControls(activity, playerView);
    }

    private static void showControls(Activity activity, View playerView) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        SharedPreferences prefs = preferences();
        if (prefs == null) return;
        ensureProfilePreferences(prefs);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 16);
        panel.setPadding(pad, dp(activity, 8), pad, dp(activity, 8));

        TextView help = new TextView(activity);
        help.setText("كل سرعة لها إعداد مستقل. حرّك المؤشر وسيُطبَّق التغيير فورًا على الفيديو الجاري، ويُحفظ تلقائيًا.");
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        help.setTextColor(0xFFB9C4D0);
        help.setPadding(0, 0, 0, dp(activity, 10));
        panel.addView(help, new LinearLayout.LayoutParams(-1, -2));

        TextView status = new TextView(activity);
        status.setText("التغييرات تُحفظ وتُطبّق تلقائيًا؛ لا يوجد زر حفظ.");
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setTextColor(0xFF67D5C4);
        status.setPadding(0, 0, 0, dp(activity, 8));
        panel.addView(status, new LinearLayout.LayoutParams(-1, -2));

        CheckBox stopNext = new CheckBox(activity);
        stopNext.setText("منع التحميل المسبق للفيديوهات الأخرى أثناء تشغيل فيديو");
        stopNext.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        stopNext.setTextColor(0xFFE7EDF3);
        stopNext.setChecked(prefs.getBoolean(STOP_NEXT_PREFETCH, false));
        stopNext.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean(STOP_NEXT_PREFETCH, checked).apply();
            resetThrottleStates();
            applyAllPlayerSettings();
            status.setText(checked
                    ? "تم تفعيل منع التحميل المسبق للمشغلات الأخرى فورًا."
                    : "تم إيقاف منع التحميل المسبق.");
        });
        panel.addView(stopNext, new LinearLayout.LayoutParams(-1, -2));

        addProfileCard(activity, panel, prefs, 1.0f, playerView, status);
        addProfileCard(activity, panel, prefs, 1.5f, playerView, status);
        addProfileCard(activity, panel, prefs, 2.0f, playerView, status);

        scroll.addView(panel, new ScrollView.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("تحكم البفر مع السرعة")
                .setView(scroll)
                .setNegativeButton("إغلاق", null)
                .create();
        dialog.show();
    }

    private static void addProfileCard(
            Activity activity,
            LinearLayout container,
            SharedPreferences prefs,
            float speed,
            View playerView,
            TextView status) {
        int[] values = readProfile(prefs, speed);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 12);
        card.setPadding(pad, dp(activity, 8), pad, dp(activity, 6));
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(activity, 12));
        background.setColor(0xFF202833);
        background.setStroke(dp(activity, 1), 0x554D6377);
        card.setBackground(background);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
        cardParams.bottomMargin = dp(activity, 9);
        container.addView(card, cardParams);

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText(formatSpeed(speed));
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView active = new TextView(activity);
        active.setText(isProfileActive(speed) ? "نشطة الآن" : "ملف مستقل");
        active.setTextColor(isProfileActive(speed) ? 0xFF67D5C4 : 0xFF9AA8B7);
        active.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        titleRow.addView(active, new LinearLayout.LayoutParams(-2, -2));
        card.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));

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
            forwardLabel.setText("إيقاف التحميل عند: " +
                    toArabicDigits(String.valueOf(forwardSeconds)) + " ث");
            resumeLabel.setText("استئناف التحميل عند: " +
                    toArabicDigits(String.valueOf(resumeSeconds)) + " ث");
            boolean isActive = isProfileActive(speed);
            active.setText(isActive ? "نشطة الآن" : "ملف مستقل");
            active.setTextColor(isActive ? 0xFF67D5C4 : 0xFF9AA8B7);
        };
        refreshLabels.run();

        Runnable persistAndApply = () -> {
            int forwardSeconds = forward.getProgress() + 1;
            int resumeSeconds = resume.getProgress() + 1;
            saveProfile(prefs, speed, forwardSeconds, resumeSeconds);
            resetThrottleStates();
            applyAllPlayerSettings();
            refreshLabels.run();
            status.setText(isProfileActive(speed)
                    ? "تم تطبيق إعداد " + formatSpeed(speed) + " فورًا على الفيديو النشط."
                    : "تم حفظ إعداد " + formatSpeed(speed) + " وسيُطبق عند اختيار هذه السرعة.");
        };
        forward.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                // Keep the resume point at or below the stop point, while preserving
                // the full 1..10 second range for both controls.
                if (resume.getProgress() > progress) resume.setProgress(progress);
                persistAndApply.run();
            }
        });
        resume.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                if (progress > forward.getProgress()) forward.setProgress(progress);
                persistAndApply.run();
            }
        });
    }

    private static boolean isProfileActive(float speed) {
        synchronized (PLAYER_SPEED_LISTENERS) {
            for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                if (player != null && sameSpeed(readSpeed(player), speed)) return true;
            }
        }
        return false;
    }

    private static boolean sameSpeed(float first, float second) {
        return Math.abs(first - second) < 0.08f;
    }

    private static void applyAllPlayerSettings() {
        synchronized (PLAYER_SPEED_LISTENERS) {
            for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                if (player != null) applyCurrentPlayerSettings(player, readSpeed(player));
            }
        }
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) { }
        @Override public void onStopTrackingTouch(SeekBar seekBar) { }
    }

    private static EditText secondsInput(Context context, int milliseconds) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(formatSeconds(milliseconds));
        input.setHint("بالثواني");
        return input;
    }

    private static Integer parseSeconds(EditText input) {
        String value = input.getText() == null ? "" : input.getText().toString().trim();
        if (value.isEmpty()) return null;
        StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= '٠' && ch <= '٩') ch = (char) ('0' + ch - '٠');
            else if (ch >= '۰' && ch <= '۹') ch = (char) ('0' + ch - '۰');
            if (ch == '٫' || ch == '،') ch = '.';
            normalized.append(ch);
        }
        try {
            BigDecimal seconds = new BigDecimal(normalized.toString());
            if (seconds.compareTo(BigDecimal.ZERO) < 0
                    || seconds.compareTo(BigDecimal.valueOf(60)) > 0) return null;
            return seconds.multiply(BigDecimal.valueOf(1000))
                    .setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Called at the start of Media3 DefaultLoadControl.shouldStartPlayback.
     * The original X class stores thresholds as microseconds in fields h/i/j/k.
     * The base values are captured once per LoadControl instance, so speed changes never
     * accumulate on top of values written by a previous invocation.
     */
    public static void beforeShouldStartPlayback(Object loadControl, Object playbackInfo) {
        if (loadControl == null || playbackInfo == null) return;
        try {
            float speed = findField(playbackInfo.getClass(), "e").getFloat(playbackInfo);
            applyThresholds(loadControl, speed);
        } catch (Throwable error) {
            lastThresholdStatus = "تعذر قراءة سرعة التشغيل: " + error.getClass().getSimpleName();
            Log.e(TAG, "Failed to read Media3 playback speed", error);
        }
    }

    private static void applyThresholds(Object loadControl, float speed) {
        try {
            Field forwardRemote = findField(loadControl.getClass(), "h");
            Field forwardLocal = findField(loadControl.getClass(), "i");
            Field resumeRemote = findField(loadControl.getClass(), "j");
            Field resumeLocal = findField(loadControl.getClass(), "k");

            SharedPreferences prefs = preferences();
            int[] profile = readProfile(prefs, speed);
            int forwardMs = profile[0] * 1000;
            int resumeMs = profile[1] * 1000;
            long forwardUs = Math.max(1L, forwardMs) * 1000L;
            long resumeUs = Math.max(1L, resumeMs) * 1000L;

            forwardRemote.setLong(loadControl, forwardUs);
            forwardLocal.setLong(loadControl, forwardUs);
            resumeRemote.setLong(loadControl, resumeUs);
            resumeLocal.setLong(loadControl, resumeUs);

            lastForwardThresholdUs = forwardUs;
            lastResumeThresholdUs = resumeUs;
            lastThresholdStatus = "تم تطبيق إعدادات البفر";
        } catch (Throwable error) {
            lastThresholdStatus = "تعذر تطبيق إعدادات البفر: " + error.getClass().getSimpleName();
            Log.e(TAG, "Failed to update Media3 buffer thresholds", error);
        }
    }

    /**
     * Called before Media3 DefaultLoadControl.shouldContinueLoading. Returning true tells
     * X to stop requesting more media data until the lower resume threshold is reached.
     * The reflected fields are version-specific and will be locked to the verified 12.54.3
     * Parameters layout by the patch fingerprint.
     */
    public static boolean shouldThrottle(Object loadingParameters) {
        try {
            if (loadingParameters == null) return false;
            Object playerKey = findField(loadingParameters.getClass(), "a").get(loadingParameters);
            Object bufferedValue = findField(loadingParameters.getClass(), "d").get(loadingParameters);
            if (playerKey == null || !(bufferedValue instanceof Number)) return false;
            if (shouldStopNextPrefetch(playerKey)) return true;
            long bufferedUs = ((Number) bufferedValue).longValue();

            float speed = 1.0f;
            try {
                speed = findField(loadingParameters.getClass(), "e").getFloat(loadingParameters);
            } catch (Throwable ignored) { }
            int[] profile = readProfile(preferences(), speed);
            int forwardSeconds = profile[0];
            int resumeSeconds = profile[1];

            synchronized (THROTTLE_LOCK) {
                ThrottleState state = THROTTLE_STATES.get(playerKey);
                if (state == null) {
                    state = new ThrottleState();
                    THROTTLE_STATES.put(playerKey, state);
                }
                return state.policy.shouldThrottle(bufferedUs, forwardSeconds, resumeSeconds);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not evaluate the forward-buffer limit; keeping native loading", error);
            return false;
        }
    }

    /**
     * Stops Media3 loading for a known non-playing player only while another tracked
     * player is actively playing. Unknown player IDs are left untouched for safety.
     */
    private static boolean shouldStopNextPrefetch(Object playerId) {
        SharedPreferences prefs = preferences();
        if (prefs == null || !prefs.getBoolean(STOP_NEXT_PREFETCH, false)) return false;
        boolean anotherPlayerIsPlaying = false;
        boolean matchedPlayerIsPlaying = false;
        boolean foundPlayer = false;
        synchronized (PLAYER_SPEED_LISTENERS) {
            for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                if (player == null) continue;
                Object knownId = PLAYER_IDS.get(player);
                boolean isPlaying = Boolean.TRUE.equals(PLAYER_IS_PLAYING.get(player));
                if (isPlaying) anotherPlayerIsPlaying = true;
                if (knownId != null && (knownId == playerId || knownId.equals(playerId))) {
                    foundPlayer = true;
                    matchedPlayerIsPlaying = isPlaying;
                }
            }
        }
        return anotherPlayerIsPlaying && foundPlayer && !matchedPlayerIsPlaying;
    }

    private static final class ThrottleState {
        final IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
    }

    private static void ensureProfilePreferences(SharedPreferences prefs) {
        if (prefs == null || prefs.getInt(PROFILE_SCHEMA, 0) >= 1) return;
        boolean useDefault = prefs.getBoolean(DEFAULT_MODE, true);
        boolean boosted = prefs.getBoolean(BOOSTED, false);
        int legacyForward = useDefault ? DEFAULT_FORWARD_MS :
                prefs.getInt(FORWARD_MS, DEFAULT_FORWARD_MS);
        int legacyResume = useDefault ? DEFAULT_RESUME_MS :
                prefs.getInt(RESUME_MS, DEFAULT_RESUME_MS);
        if (boosted) {
            legacyForward += 1000;
            legacyResume += 1000;
        }
        int forward1x = clampSeconds(legacyForward / 1000, 3, 10);
        int resume1x = Math.min(forward1x, clampSeconds(legacyResume / 1000, 2, 10));
        prefs.edit()
                .putInt(FORWARD_1X, forward1x * 1000)
                .putInt(RESUME_1X, resume1x * 1000)
                .putInt(FORWARD_15X, 3000)
                .putInt(RESUME_15X, 2000)
                .putInt(FORWARD_2X, 4000)
                .putInt(RESUME_2X, 3000)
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
            defaultForward = 4;
            defaultResume = 3;
        } else if (speed >= 1.25f) {
            forwardKey = FORWARD_15X;
            resumeKey = RESUME_15X;
            defaultForward = 3;
            defaultResume = 2;
        } else {
            forwardKey = FORWARD_1X;
            resumeKey = RESUME_1X;
            defaultForward = 3;
            defaultResume = 2;
        }
        if (prefs == null) return new int[]{defaultForward, defaultResume};
        ensureProfilePreferences(prefs);
        int forward = clampSeconds(prefs.getInt(forwardKey, defaultForward * 1000) / 1000,
                defaultForward, 10);
        int resume = clampSeconds(prefs.getInt(resumeKey, defaultResume * 1000) / 1000,
                defaultResume, 10);
        resume = Math.min(resume, forward);
        return new int[]{forward, resume};
    }

    private static void saveProfile(
            SharedPreferences prefs, float speed, int forwardSeconds, int resumeSeconds) {
        if (prefs == null) return;
        String forwardKey = speed >= 1.75f ? FORWARD_2X :
                (speed >= 1.25f ? FORWARD_15X : FORWARD_1X);
        String resumeKey = speed >= 1.75f ? RESUME_2X :
                (speed >= 1.25f ? RESUME_15X : RESUME_1X);
        int forward = clampSeconds(forwardSeconds, 1, 10);
        int resume = Math.min(clampSeconds(resumeSeconds, 1, 10), forward);
        prefs.edit()
                .putInt(forwardKey, forward * 1000)
                .putInt(resumeKey, resume * 1000)
                .putInt(PROFILE_SCHEMA, 1)
                .apply();
    }

    private static int clampSeconds(int value, int fallback, int maximum) {
        return Math.max(1, Math.min(maximum, value <= 0 ? fallback : value));
    }

    private static SharedPreferences preferences() {
        Context context = appContext;
        if (context == null) {
            context = Utils.getContext();
            if (context != null) appContext = context.getApplicationContext();
        }
        if (context == null) return null;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Object invoke(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method method = findMethod(target.getClass(), methodName);
            return method.invoke(target);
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

    private static String formatSeconds(long milliseconds) {
        BigDecimal value = BigDecimal.valueOf(Math.max(0L, milliseconds))
                .divide(BigDecimal.valueOf(1000), 1, RoundingMode.HALF_UP)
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
