package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.bookmarks.BookmarkFolders;

/**
 * Ibrahim's native X playback wiring.
 *
 * Keeps X's own MediaSession, MiniPlayer/PiP activity, Media3 player and notification.
 * No replacement player, periodic polling, view-tree scan, codec override or network work.
 */
public final class Ibrahim {
    private static final String TAG = "Ibrahim";
    private static final int MEDIA3_TRACK_TYPE_VIDEO = 2;

    // A small cap for the native Android PiP stream. The original quality parameters
    // are restored as soon as X returns to the foreground.
    private static final int PIP_MAX_VIDEO_WIDTH = 256;
    private static final int PIP_MAX_VIDEO_HEIGHT = 256;
    private static final int PIP_MAX_VIDEO_BITRATE = 150_000;

    private static final Map<Object, Object> PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> PLAYER_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> ORIGINAL_TRACK_SELECTION =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Activity, Object> PIP_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context appContext;
    private static volatile Activity resumedActivity;
    private static volatile boolean installed;
    private static volatile boolean screenIsOff;
    private static volatile boolean appUiHidden;
    private static volatile boolean pipActive;

    private Ibrahim() { }

    /** Enables X's existing native background MediaSession qualification. */
    public static int nativeBackgroundMinimumDurationSeconds() {
        return 1;
    }

    /** Called once from X's Application.onCreate hook. */
    public static synchronized void install(Context context) {
        if (installed || context == null) return;
        Context applicationContext = context.getApplicationContext();
        if (!(applicationContext instanceof Application)) return;

        Application application = (Application) applicationContext;
        appContext = applicationContext;
        BookmarkFolders.init(context);

        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) {
                registerPiPListener(activity);
            }

            @Override public void onActivityStarted(Activity activity) {
                registerPiPListener(activity);
            }

            @Override public void onActivityResumed(Activity activity) {
                resumedActivity = activity;
                registerPiPListener(activity);
                pipActive = activity.isInPictureInPictureMode();
                appUiHidden = false;
                applyPlaybackPolicy();
            }

            @Override public void onActivityPaused(Activity activity) {
                pipActive = activity.isInPictureInPictureMode();
                if (pipActive) appUiHidden = false;
                if (resumedActivity == activity) resumedActivity = null;
                applyPlaybackPolicy();
            }

            @Override public void onActivityStopped(Activity activity) {
                pipActive = activity.isInPictureInPictureMode();
                appUiHidden = !pipActive;
                applyPlaybackPolicy();
            }

            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }

            @Override public void onActivityDestroyed(Activity activity) {
                if (resumedActivity == activity) resumedActivity = null;
                PIP_LISTENERS.remove(activity);
            }
        });

        application.registerComponentCallbacks(new ComponentCallbacks2() {
            @Override public void onTrimMemory(int level) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                    appUiHidden = true;
                    if (!pipActive) applyPlaybackPolicy();
                }
            }

            @Override public void onConfigurationChanged(Configuration configuration) { }
            @Override public void onLowMemory() { }
        });

        installed = true;
    }

    /** Called immediately after X binds its own Media3 PlayerView to the native player. */
    public static void attachPlayerView(Object playerView) {
        if (playerView == null) return;
        Object player = invoke(playerView, "getPlayer");
        if (player == null) return;
        attachPlayer(player);
    }

    private static void attachPlayer(Object player) {
        PLAYERS.put(player, Boolean.TRUE);
        if (!PLAYER_LISTENERS.containsKey(player)) addPlayerListener(player);
        applyPolicyToPlayer(player);
    }

    private static void addPlayerListener(Object player) {
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerType = Class.forName(
                    "androidx.media3.common.Player$Listener", false, loader);
            Object listener = Proxy.newProxyInstance(
                    loader,
                    new Class<?>[]{listenerType},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("onIsPlayingChanged".equals(name)
                                || "onPlayWhenReadyChanged".equals(name)
                                || "onPlaybackStateChanged".equals(name)
                                || "onMediaItemTransition".equals(name)) {
                            applyPlaybackPolicy();
                        }
                        if (method.getDeclaringClass() == Object.class) {
                            if ("toString".equals(name)) return "IbrahimNativePlayerListener";
                            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                            if ("equals".equals(name)) return proxy == (args == null ? null : args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    });
            Method add = player.getClass().getMethod("addListener", listenerType);
            add.invoke(player, listener);
            PLAYER_LISTENERS.put(player, listener);
        } catch (Throwable error) {
            Log.w(TAG, "Could not connect to X's native Media3 player events", error);
        }
    }

    private static void registerScreenReceiver(Application application) {
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                application.registerReceiver(SCREEN_RECEIVER, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                application.registerReceiver(SCREEN_RECEIVER, filter);
            }
            PowerManager power = application.getSystemService(PowerManager.class);
            screenIsOff = power != null && !power.isInteractive();
        } catch (Throwable error) {
            Log.w(TAG, "Could not connect to Android screen-state events", error);
        }
    }

    private static final BroadcastReceiver SCREEN_RECEIVER = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenIsOff = true;
            } else if (Intent.ACTION_SCREEN_ON.equals(action)
                    || Intent.ACTION_USER_PRESENT.equals(action)) {
                screenIsOff = false;
            }
            applyPlaybackPolicy();
        }
    };

    /** Uses the PiP callback type already exposed by X's ComponentActivity. */
    private static void registerPiPListener(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 26
                || PIP_LISTENERS.containsKey(activity)) return;
        try {
            Method add = null;
            for (Method candidate : activity.getClass().getMethods()) {
                if ("addOnPictureInPictureModeChangedListener".equals(candidate.getName())
                        && candidate.getParameterTypes().length == 1
                        && candidate.getParameterTypes()[0].isInterface()) {
                    add = candidate;
                    break;
                }
            }
            if (add == null) return;

            Class<?> callbackType = add.getParameterTypes()[0];
            Object listener = Proxy.newProxyInstance(
                    callbackType.getClassLoader(),
                    new Class<?>[]{callbackType},
                    (proxy, method, args) -> {
                        if ("accept".equals(method.getName()) && args != null && args.length > 0) {
                            pipActive = Boolean.TRUE.equals(invoke(args[0], "isInPictureInPictureMode"));
                            if (pipActive) appUiHidden = false;
                            applyPlaybackPolicy();
                            return null;
                        }
                        if (method.getDeclaringClass() == Object.class) {
                            if ("toString".equals(method.getName())) return "IbrahimPiPListener";
                            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                            if ("equals".equals(method.getName())) return proxy == (args == null ? null : args[0]);
                        }
                        return null;
                    });
            add.invoke(activity, listener);
            PIP_LISTENERS.put(activity, listener);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach to X's native PiP lifecycle", error);
        }
    }

    /**
     * The same X player moves between three native states:
     * foreground = restore original tracks;
     * X/Android PiP = keep video but constrain its stream;
     * hidden app or locked display = disable video and leave X's audio session active.
     */
    private static void applyPlaybackPolicy() {
        ArrayDeque<Object> players;
        synchronized (PLAYERS) {
            players = new ArrayDeque<>(PLAYERS.keySet());
        }
        for (Object player : players) applyPolicyToPlayer(player);
    }

    private static void applyPolicyToPlayer(Object player) {
        if (player == null) return;
        if (!isBackgroundPlaybackEnabled() || (!screenIsOff && !appUiHidden && !pipActive)) {
            restoreVideoTracks(player);
            return;
        }
        if (!playbackRequested(player)) return;
        // Keep video enabled even when X provides no separate audio-only stream.
        setVideoPolicy(player, false, true);
    }

    private static boolean isBackgroundPlaybackEnabled() {
        final String key = "ibrahim.background_playback.enabled";
        try {
            return !SettingsRegistry.isRegistered(key)
                    || SettingsRegistry.getBooleanOrDefault(key, true);
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    private static boolean playbackRequested(Object player) {
        return Boolean.TRUE.equals(invoke(player, "isPlaying"))
                || Boolean.TRUE.equals(invoke(player, "getPlayWhenReady"));
    }

    private static Object originalTrackSelection(Object player) {
        Object original = ORIGINAL_TRACK_SELECTION.get(player);
        if (original != null) return original;
        original = invoke(player, "getTrackSelectionParameters");
        if (original != null) ORIGINAL_TRACK_SELECTION.put(player, original);
        return original;
    }

    private static void setVideoPolicy(Object player, boolean audioOnly, boolean lowQuality) {
        try {
            Object original = originalTrackSelection(player);
            if (original == null) return;
            Object builder = invoke(original, "buildUpon");
            if (builder == null) return;

            // Do not disable the video track: several X videos have no separate audio stream.
            invokeArguments(builder, "setTrackTypeDisabled", MEDIA3_TRACK_TYPE_VIDEO, false);
            if (lowQuality) {
                try {
                    invokeArguments(builder, "setForceLowestBitrate", true);
                } catch (NoSuchMethodException unavailable) {
                    invokeArguments(builder, "setMaxVideoSize", 640, 640);
                    try {
                        invokeArguments(builder, "setMaxVideoBitrate", 600_000);
                    } catch (NoSuchMethodException ignored) {
                        // The resolution cap remains on older Media3 builds.
                    }
                }
            }
            Object updated = invoke(builder, "build");
            if (updated != null) invokeArguments(player, "setTrackSelectionParameters", updated);
        } catch (Throwable error) {
            Log.w(TAG, "Could not apply X native playback track policy", error);
        }
    }

    private static void restoreVideoTracks(Object player) {
        Object original = ORIGINAL_TRACK_SELECTION.remove(player);
        if (original == null) return;
        try {
            invokeArguments(player, "setTrackSelectionParameters", original);
        } catch (Throwable error) {
            Log.w(TAG, "Could not restore the original X video quality selection", error);
        }
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    Method method = type.getDeclaredMethod(name);
                    method.setAccessible(true);
                    return method.invoke(target);
                } catch (NoSuchMethodException ignored) { }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static Object invokeArguments(Object target, String name, Object... arguments) throws Exception {
        if (target == null) throw new NoSuchMethodException(name);
        for (Method method : target.getClass().getMethods()) {
            if (!name.equals(method.getName())
                    || method.getParameterTypes().length != arguments.length) continue;
            Class<?>[] types = method.getParameterTypes();
            boolean compatible = true;
            for (int i = 0; i < types.length; i++) {
                Object value = arguments[i];
                if (value == null) continue;
                Class<?> expected = wrap(types[i]);
                if (!expected.isInstance(value)) {
                    compatible = false;
                    break;
                }
            }
            if (compatible) return method.invoke(target, arguments);
        }
        throw new NoSuchMethodException(name);
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == boolean.class) return Boolean.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        return type;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
