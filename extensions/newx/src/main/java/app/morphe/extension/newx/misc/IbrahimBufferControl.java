package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.LocaleManager;
import android.content.BroadcastReceiver;
import android.content.Context;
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
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.morphe.extension.shared.Utils;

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
 * Long-pressing X's native playback-speed control opens per-speed buffer profiles.
 * The native tap-to-cycle behavior remains intact. Profile changes are persisted and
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
    private static final Map<View, TextView> PLAYER_GROK_BUTTONS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, View> PLAYER_SPEED_ANCHORS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> SPEED_MENU_ATTACHED =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, View> SPEED_CONTROL_OWNERS =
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
    private static final Map<Object, Boolean> SCREEN_OFF_PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile BroadcastReceiver screenStateReceiver;
    private static volatile boolean screenIsOff;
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
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityResumed(Activity activity) {
                resumedActivity = activity;
                MAIN.removeCallbacks(SCAN);
                lastTreeScan = 0L;
                MAIN.post(SCAN);
            }
            @Override public void onActivityPaused(Activity activity) {
                if (resumedActivity == activity) {
                    resumedActivity = null;
                    MAIN.removeCallbacks(SCAN);
                }
            }
            @Override public void onActivityStopped(Activity activity) { }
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
                    enterAudioOnlyMode();
                } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    leaveAudioOnlyMode();
                }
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
    private static void enterAudioOnlyMode() {
        screenIsOff = true;
        synchronized (PLAYER_SPEED_LISTENERS) {
            for (Object player : PLAYER_SPEED_LISTENERS.keySet()) {
                if (player == null) continue;
                boolean active = Boolean.TRUE.equals(PLAYER_IS_PLAYING.get(player));
                Object ready = invoke(player, "getPlayWhenReady");
                active = active || Boolean.TRUE.equals(ready);
                if (!active) continue;
                SCREEN_OFF_PLAYERS.put(player, true);
                setVideoTrackDisabled(player, true);
            }
        }
    }

    private static void leaveAudioOnlyMode() {
        screenIsOff = false;
        synchronized (SCREEN_OFF_PLAYERS) {
            for (Object player : new ArrayDeque<>(SCREEN_OFF_PLAYERS.keySet())) {
                if (player != null) setVideoTrackDisabled(player, false);
            }
            SCREEN_OFF_PLAYERS.clear();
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
                Object player = invoke(playerView, "getPlayer");
                if (player != null) {
                    attachCodecListener(player);
                    attachSpeedListener(player);
                }
                attachGrokPlayerButton(activity, playerView);
                View speedControl = findSpeedControl(activity, playerView);
                if (speedControl != null) {
                    attachSpeedControlMenu(activity, speedControl);
                    attachAtNativeSpeedControl(activity, speedControl);
                } else {
                    attachPlayerButton(activity, playerView);
                }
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
        if (view instanceof WebView) {
            app.morphe.extension.newx.translation.IbrahimArticleTranslator.attach((WebView) view);
        }
        if (isPlayerView(view)) {
            activePlayerView = new WeakReference<>(view);
            Object player = invoke(view, "getPlayer");
            if (player != null) {
                attachCodecListener(player);
                attachSpeedListener(player);
            }
            // Inline timeline previews and full-screen players get the native X/Grok shortcut.
            attachGrokPlayerButton(activity, view);
            // Inline timeline previews and full-screen players both get the same buffer chip.
            View speedControl = findSpeedControl(activity, view);
            if (speedControl != null) {
                attachSpeedControlMenu(activity, speedControl);
                attachAtNativeSpeedControl(activity, speedControl);
            } else {
                attachPlayerButton(activity, view);
            }
        }
        // X sometimes places its immersive speed row outside PlayerView.
        if (isSpeedControl(activity, view)) {
            attachSpeedControlMenu(activity, view);
            View owner = findOwningPlayerView(view);
            if (owner == null) {
                WeakReference<View> active = activePlayerView;
                owner = active == null ? null : active.get();
            }
            if (owner != null) attachAtNativeSpeedControl(activity, view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                scanTree(activity, group.getChildAt(index));
            }
        }
    }

    private static void attachSpeedControlMenu(Activity activity, View speedControl) {
        if (speedControl == null) return;
        View owner = findOwningPlayerView(speedControl);
        if (owner == null) {
            WeakReference<View> active = activePlayerView;
            owner = active == null ? null : active.get();
        }
        if (owner != null) SPEED_CONTROL_OWNERS.put(speedControl, owner);
        if (SPEED_MENU_ATTACHED.containsKey(speedControl)) return;
        try {
            speedControl.setLongClickable(true);
            speedControl.setOnLongClickListener(view -> {
                View currentOwner = findOwningPlayerView(view);
                if (currentOwner == null) currentOwner = SPEED_CONTROL_OWNERS.get(view);
                if (currentOwner == null) {
                    WeakReference<View> active = activePlayerView;
                    currentOwner = active == null ? null : active.get();
                }
                Activity host = resolveActivity(currentOwner);
                if (host == null && activity != null &&
                        !activity.isFinishing() && !activity.isDestroyed()) host = activity;
                if (host == null) return false;
                showControls(host, currentOwner);
                return true;
            });
            SPEED_MENU_ATTACHED.put(speedControl, true);
        } catch (Throwable error) {
            Log.w(TAG, "Could not bind the long-press menu to X's speed control", error);
        }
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
            PLAYER_SPEED_ANCHORS.put(key, anchor);

            if (parent instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) parent;
                if (button.getParent() == row) {
                    button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
                    updateButton(button, key, playerView == null ? null : invoke(playerView, "getPlayer"));
                    return;
                }
                if (button.getParent() instanceof ViewGroup) {
                    ((ViewGroup) button.getParent()).removeView(button);
                }
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        anchor.getLayoutParams().width, anchor.getLayoutParams().height);
                params.gravity = Gravity.CENTER_VERTICAL;
                params.weight = 0f;
                params.leftMargin = dp(activity, 3);
                params.rightMargin = dp(activity, 3);
                button.setMinWidth(Math.max(dp(activity, 36), anchor.getMinimumWidth()));
                button.setMinHeight(Math.max(dp(activity, 26), anchor.getMinimumHeight()));
                row.addView(button, row.indexOfChild(anchor) + 1, params);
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
                        Math.max(dp(activity, 36), anchor.getWidth()),
                        Math.max(dp(activity, 26), anchor.getHeight()),
                        Gravity.TOP | Gravity.START);
                params.leftMargin = Math.max(0,
                        anchorLocation[0] - hostLocation[0] + anchor.getWidth() + dp(activity, 3));
                params.topMargin = Math.max(0,
                        anchorLocation[1] - hostLocation[1] +
                        Math.max(0, (anchor.getHeight() - dp(activity, 26)) / 2));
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

    private static boolean isPlayerView(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if ("androidx.media3.ui.PlayerView".equals(type.getName())) return true;
        }
        // X may wrap Media3 PlayerView in a subclass or a player container.
        return view instanceof ViewGroup && invoke(view, "getPlayer") != null;
    }

    private static void attachPlayerButton(Activity activity, View playerView) {
        try {
            Object overlayObject = invoke(playerView, "getOverlayFrameLayout");
            // PlayerView is a FrameLayout in Media3. Adding the chip directly to that
            // root makes it sit above X's changing controller hierarchy instead of
            // disappearing when X swaps or hides its native speed-control row.
            FrameLayout host = playerView instanceof FrameLayout
                    ? (FrameLayout) playerView
                    : (overlayObject instanceof FrameLayout ? (FrameLayout) overlayObject : null);
            if (host == null) {
                Log.w(TAG, "Player surface has no usable FrameLayout overlay: " +
                        playerView.getClass().getName());
                return;
            }

            TextView button = PLAYER_BUTTONS.get(playerView);
            if (button == null) {
                button = createPlayerButton(activity, playerView);
                PLAYER_BUTTONS.put(playerView, button);
            }

            if (button.getParent() instanceof ViewGroup && button.getParent() != host) {
                ((ViewGroup) button.getParent()).removeView(button);
            }
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    dp(activity, 48), dp(activity, 28), Gravity.BOTTOM | Gravity.END);
            params.bottomMargin = dp(activity, 52);
            params.rightMargin = dp(activity, 12);
            if (button.getParent() != host) {
                host.addView(button, params);
            } else {
                button.setLayoutParams(params);
            }
            button.setVisibility(playerView.isShown() ? View.VISIBLE : View.INVISIBLE);
            button.bringToFront();

            Object player = invoke(playerView, "getPlayer");
            if (player != null) {
                attachCodecListener(player);
                attachSpeedListener(player);
            }
            updateButton(button, playerView, player);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the Ibrahim chip to the video surface", error);
        }
    }

    private static boolean attachBesideNativeControl(
            Activity activity, View playerView, FrameLayout host, TextView button) {
        View anchor = findSpeedControl(activity, playerView);
        if (anchor == null) {
            // The immersive X controller may live outside PlayerView. Preserve the
            // globally discovered speed anchor instead of moving the chip back into
            // the overlay on every tree scan.
            View externalAnchor = PLAYER_SPEED_ANCHORS.get(playerView);
            if (externalAnchor != null && externalAnchor.isShown() &&
                    externalAnchor.getParent() instanceof ViewGroup &&
                    button.getParent() == externalAnchor.getParent()) {
                button.setVisibility(View.VISIBLE);
                return true;
            }
            PLAYER_SPEED_ANCHORS.remove(playerView);
            return false;
        }
        PLAYER_SPEED_ANCHORS.put(playerView, anchor);

        if (anchor.getParent() instanceof LinearLayout) {
            LinearLayout parent = (LinearLayout) anchor.getParent();
            if (button.getParent() == parent) {
                button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
                return true;
            }
            if (button.getParent() instanceof ViewGroup) {
                ((ViewGroup) button.getParent()).removeView(button);
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    anchor.getLayoutParams().width, anchor.getLayoutParams().height);
            params.gravity = Gravity.CENTER_VERTICAL;
            params.weight = 0f;
            params.leftMargin = dp(activity, 3);
            params.rightMargin = dp(activity, 3);
            button.setMinWidth(anchor.getMinimumWidth());
            button.setMinHeight(anchor.getMinimumHeight());
            int index = parent.indexOfChild(anchor) + 1;
            parent.addView(button, index, params);
            button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
            button.bringToFront();
            return true;
        }

        // Custom X controllers are sometimes FrameLayouts, not Media3 LinearLayouts.
        // Anchor the button to the actual speed control coordinates inside PlayerView.
        if (button.getParent() instanceof ViewGroup) {
            ((ViewGroup) button.getParent()).removeView(button);
        }
        int[] anchorLocation = new int[2];
        int[] hostLocation = new int[2];
        anchor.getLocationOnScreen(anchorLocation);
        host.getLocationOnScreen(hostLocation);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                Math.max(dp(activity, 36), anchor.getWidth()),
                Math.max(dp(activity, 26), anchor.getHeight()),
                Gravity.TOP | Gravity.START);
        params.leftMargin = Math.max(0,
                anchorLocation[0] - hostLocation[0] + anchor.getWidth() + dp(activity, 3));
        params.topMargin = Math.max(0,
                anchorLocation[1] - hostLocation[1] + Math.max(0, (anchor.getHeight() - dp(activity, 26)) / 2));
        host.addView(button, params);
        button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
        button.bringToFront();
        return true;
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
            if (value.matches("([0-9]+([.,][0-9]+)?\\s*[x×])|(speed)|(سرعة)")) return true;
        }
        return false;
    }

    private static void attachGrokPlayerButton(Activity activity, View playerView) {
        if (activity == null || playerView == null) return;
        try {
            FrameLayout host = playerView instanceof FrameLayout
                    ? (FrameLayout) playerView
                    : (invoke(playerView, "getOverlayFrameLayout") instanceof FrameLayout
                        ? (FrameLayout) invoke(playerView, "getOverlayFrameLayout") : null);
            if (host == null) return;

            TextView button = PLAYER_GROK_BUTTONS.get(playerView);
            if (button == null) {
                button = new TextView(activity);
                button.setGravity(Gravity.CENTER);
                button.setText("Grok");
                button.setTextColor(Color.WHITE);
                button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                button.setTypeface(android.graphics.Typeface.create(
                        "sans-serif-medium", android.graphics.Typeface.NORMAL));
                button.setSingleLine(true);
                button.setIncludeFontPadding(false);
                button.setMinWidth(dp(activity, 52));
                button.setMinHeight(dp(activity, 30));
                button.setPadding(dp(activity, 8), 0, dp(activity, 8), 0);
                button.setElevation(dp(activity, 14));
                button.setClickable(true);
                button.setFocusable(true);
                button.setContentDescription("اسأل Grok عن المنشور أو الفيديو الحالي");
                GradientDrawable background = new GradientDrawable();
                background.setShape(GradientDrawable.RECTANGLE);
                background.setCornerRadius(dp(activity, 10));
                background.setColor(0xE619202B);
                background.setStroke(dp(activity, 1), 0xAA8D8DFF);
                button.setBackground(background);
                PLAYER_GROK_BUTTONS.put(playerView, button);
            }

            View player = playerView;
            TextView grokButton = button;
            grokButton.setOnClickListener(ignored ->
                    invokeNativeGrokAction(resolveActivity(player), player, grokButton));
            if (grokButton.getParent() instanceof ViewGroup && grokButton.getParent() != host) {
                ((ViewGroup) grokButton.getParent()).removeView(grokButton);
            }
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    dp(activity, 54), dp(activity, 30), Gravity.BOTTOM | Gravity.START);
            params.bottomMargin = dp(activity, 52);
            params.leftMargin = dp(activity, 12);
            if (grokButton.getParent() != host) host.addView(grokButton, params);
            else grokButton.setLayoutParams(params);
            grokButton.setVisibility(playerView.isShown() ? View.VISIBLE : View.INVISIBLE);
            grokButton.bringToFront();
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the native Grok shortcut to PlayerView", error);
        }
    }

    /**
     * The underlying X post model now exposes its native Ask Grok action. Locate that
     * accessible action in the player/post's nearest view containers and dispatch its
     * original click listener instead of manufacturing a separate Grok request.
     */
    private static void invokeNativeGrokAction(
            Activity activity, View playerView, View ownButton) {
        if (activity == null || playerView == null ||
                activity.isFinishing() || activity.isDestroyed()) return;

        View scope = playerView;
        for (int depth = 0; depth < 8 && scope != null; depth++) {
            View candidate = findNativeGrokAction(scope, ownButton, activity);
            View clickable = findClickableAncestor(candidate, scope);
            if (clickable != null && clickable.performClick()) return;
            android.view.ViewParent parent = scope.getParent();
            scope = parent instanceof View ? (View) parent : null;
        }
        Toast.makeText(activity,
                "زر Grok الأصلي غير متاح لهذا الفيديو حالياً",
                Toast.LENGTH_SHORT).show();
    }

    private static View findNativeGrokAction(View root, View ownButton, Activity activity) {
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            View candidate = pending.removeFirst();
            if (candidate != ownButton && candidate.isShown() &&
                    hasNativeGrokLabel(candidate, activity)) {
                return candidate;
            }
            if (candidate instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) candidate;
                for (int index = 0; index < group.getChildCount(); index++) {
                    pending.addLast(group.getChildAt(index));
                }
            }
        }
        return null;
    }

    private static boolean hasNativeGrokLabel(View view, Activity activity) {
        try {
            int id = view.getId();
            if (id != View.NO_ID) {
                String entry = activity.getResources().getResourceEntryName(id).toLowerCase(Locale.ROOT);
                if (entry.contains("ask_grok") || entry.contains("post_option_ask_grok")) return true;
            }
        } catch (Throwable ignored) { }

        CharSequence description = view.getContentDescription();
        if (description != null && isAskGrokLabel(description.toString())) return true;
        if (view instanceof TextView && isAskGrokLabel(((TextView) view).getText().toString())) return true;
        return false;
    }

    private static boolean isAskGrokLabel(String raw) {
        if (raw == null) return false;
        String value = raw.toLowerCase(Locale.ROOT);
        return value.contains("ask grok") ||
                value.contains("explain this post") ||
                value.contains("explain with grok") ||
                value.contains("post_option_ask_grok") ||
                value.contains("اسأل grok") ||
                value.contains("اشرح") && value.contains("grok");
    }

    private static View findClickableAncestor(View view, View boundary) {
        View current = view;
        for (int depth = 0; depth < 4 && current != null; depth++) {
            if (current.isClickable() && current.isEnabled()) return current;
            if (current == boundary) break;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private static TextView createPlayerButton(Activity activity, View playerView) {
        TextView button = new TextView(activity);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        button.setTypeface(android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL));
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setMinWidth(dp(activity, 48));
        button.setMinHeight(dp(activity, 28));
        button.setPadding(dp(activity, 5), 0, dp(activity, 5), 0);
        button.setElevation(dp(activity, 12));
        button.setClickable(true);
        button.setFocusable(true);
        button.setContentDescription("ضبط البفر للفيديو الحالي");
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(activity, 9));
        background.setColor(0xE619202B);
        background.setStroke(dp(activity, 1), 0xAA67D5C4);
        button.setBackground(background);
        button.setOnClickListener(view -> {
            Activity currentActivity = resolveActivity(playerView);
            if (currentActivity != null) showControls(currentActivity, playerView);
        });

        final boolean[] longPressTriggered = {false};
        Runnable longPress = () -> {
            if (!button.isPressed() || !button.isAttachedToWindow()) return;
            longPressTriggered[0] = true;
            button.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            Activity currentActivity = resolveActivity(playerView);
            if (currentActivity != null) showControls(currentActivity, playerView);
        };
        button.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    longPressTriggered[0] = false;
                    view.setPressed(true);
                    MAIN.removeCallbacks(longPress);
                    MAIN.postDelayed(longPress, 1000L);
                    return true;
                case MotionEvent.ACTION_UP:
                    MAIN.removeCallbacks(longPress);
                    view.setPressed(false);
                    if (!longPressTriggered[0]) view.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    MAIN.removeCallbacks(longPress);
                    view.setPressed(false);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (event.getX() < 0 || event.getY() < 0 ||
                            event.getX() > view.getWidth() || event.getY() > view.getHeight()) {
                        MAIN.removeCallbacks(longPress);
                    }
                    return true;
                default:
                    return true;
            }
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
        SharedPreferences prefs = preferences();
        if (player == null) {
            boolean boosted = prefs != null && prefs.getBoolean(BOOSTED, false);
            int forwardSeconds = prefs == null ? 3 :
                    effectiveSeconds(prefs, FORWARD_MS, DEFAULT_FORWARD_MS, boosted);
            button.setText(toArabicDigits(String.valueOf(forwardSeconds)) + " ث");
            button.setContentDescription("حد البفر الأمامي: " +
                    toArabicDigits(String.valueOf(forwardSeconds)) + " ثانية");
        } else {
            long bufferedMs = readBufferedAheadMs(player);
            button.setText("بفر " + formatSeconds(bufferedMs) + " ث");
            button.setContentDescription("البفر المحمّل حاليًا: " + formatSeconds(bufferedMs) + " ثانية");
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
