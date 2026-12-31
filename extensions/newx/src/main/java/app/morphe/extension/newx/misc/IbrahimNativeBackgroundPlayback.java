package app.morphe.extension.newx.misc;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import kotlin.jvm.functions.Function0;

/**
 * Adapter to X's native BackgroundPlaybackRequest / MediaPlaybackService pipeline.
 * No second foreground service or media session is created by Ibrahim.
 */
public final class IbrahimNativeBackgroundPlayback {
    private static final String TAG = "IbrahimNativePlayback";
    private static volatile Object controller;
    private static volatile Object pipStateFlow;
    private static volatile Object activePlayer;
    private static volatile Object disposable;

    private IbrahimNativeBackgroundPlayback() {
    }

    public static void capture(Object nativeController, Object nativePipStateFlow) {
        if (nativeController == null || nativePipStateFlow == null) return;
        controller = nativeController;
        pipStateFlow = nativePipStateFlow;
        Log.i(TAG, "Captured X native background controller and PiP state flow");
    }

    public static synchronized boolean start(Object player) {
        if (player == null) return false;
        if (disposable != null && activePlayer == player) return true;

        stop();
        Object nativeController = controller;
        Object nativePipStateFlow = pipStateFlow;
        if (nativeController == null || nativePipStateFlow == null) {
            Log.w(TAG, "X native background controller is not available yet");
            return false;
        }

        try {
            Object metadata = createMetadata(player);
            Function0 metadataProvider = new ValueProvider(metadata);
            Function0 optionalMediaModelProvider = new ValueProvider(null);
            Function0 playerProvider = new ValueProvider(player);

            Class<?> factoryClass =
                    Class.forName("com.google.android.gms.internal.mlkit_vision_face.t6");
            Method factory = null;
            for (Method method : factoryClass.getDeclaredMethods()) {
                Class<?>[] p = method.getParameterTypes();
                if (Modifier.isStatic(method.getModifiers())
                        && method.getName().equals("d")
                        && p.length == 5
                        && Function0.class.isAssignableFrom(p[0])
                        && Function0.class.isAssignableFrom(p[1])
                        && Function0.class.isAssignableFrom(p[2])
                        && p[3].isInstance(player)
                        && p[4].isInstance(metadata)) {
                    factory = method;
                    break;
                }
            }
            if (factory == null) {
                throw new NoSuchMethodException("X BackgroundPlaybackRequest factory t6.d");
            }
            factory.setAccessible(true);
            Object request = factory.invoke(
                    null,
                    metadataProvider,
                    optionalMediaModelProvider,
                    playerProvider,
                    player,
                    metadata);
            if (request == null) throw new IllegalStateException("X returned a null background playback request");

            Method register = null;
            for (Method method : nativeController.getClass().getMethods()) {
                Class<?>[] p = method.getParameterTypes();
                if (method.getName().equals("a")
                        && p.length == 2
                        && p[0].isInstance(request)
                        && p[1].isInstance(nativePipStateFlow)) {
                    register = method;
                    break;
                }
            }
            if (register == null) {
                for (Method method : nativeController.getClass().getDeclaredMethods()) {
                    Class<?>[] p = method.getParameterTypes();
                    if (method.getName().equals("a")
                            && p.length == 2
                            && p[0].isInstance(request)
                            && p[1].isInstance(nativePipStateFlow)) {
                        register = method;
                        break;
                    }
                }
            }
            if (register == null) throw new NoSuchMethodException("X native background controller registration");
            register.setAccessible(true);
            Object handle = register.invoke(nativeController, request, nativePipStateFlow);
            if (handle == null) throw new IllegalStateException("X did not return a background session handle");

            disposable = handle;
            activePlayer = player;
            Log.i(TAG, "Registered active ExoPlayer with X native MediaPlaybackService controller");
            return true;
        } catch (Throwable error) {
            disposable = null;
            activePlayer = null;
            Log.e(TAG, "Could not register X native background playback", error);
            return false;
        }
    }

    public static synchronized void stop() {
        Object handle = disposable;
        disposable = null;
        activePlayer = null;
        if (handle == null) return;
        try {
            Method dispose = null;
            for (Method method : handle.getClass().getMethods()) {
                if ((method.getName().equals("dispose") || method.getName().equals("a"))
                        && method.getParameterCount() == 0) {
                    dispose = method;
                    if (method.getName().equals("dispose")) break;
                }
            }
            if (dispose == null) throw new NoSuchMethodException("X background session dispose");
            dispose.setAccessible(true);
            dispose.invoke(handle);
            Log.i(TAG, "Released X native background playback session");
        } catch (Throwable error) {
            Log.w(TAG, "Could not release X native background playback session", error);
        }
    }

    private static Object createMetadata(Object player) throws Exception {
        Class<?> stateClass = Class.forName("com.x.broadcast.w3");
        Class<?> upgradeClass = Class.forName("com.x.broadcast.l3");
        @SuppressWarnings({"rawtypes", "unchecked"})
        Object state = Enum.valueOf((Class<? extends Enum>) stateClass, "NotStarted");
        @SuppressWarnings({"rawtypes", "unchecked"})
        Object upgrade = Enum.valueOf((Class<? extends Enum>) upgradeClass, "NotUpgraded");

        String playerKey = Integer.toHexString(System.identityHashCode(player));
        Class<?> metadataClass = Class.forName("com.x.broadcast.k3");
        for (Constructor<?> constructor : metadataClass.getDeclaredConstructors()) {
            Class<?>[] p = constructor.getParameterTypes();
            if (p.length != 14 || p[0] != String.class || p[1] != String.class
                    || p[2] != String.class || p[3] != boolean.class
                    || !p[4].isAssignableFrom(stateClass)
                    || !p[10].isAssignableFrom(upgradeClass)
                    || p[11] != boolean.class || p[13] != boolean.class) {
                continue;
            }
            constructor.setAccessible(true);
            return constructor.newInstance(
                    "ibrahim-video-" + playerKey,
                    "x.com",
                    "X video",
                    true,
                    state,
                    null,
                    null,
                    null,
                    "",
                    "",
                    upgrade,
                    false,
                    null,
                    true);
        }
        throw new NoSuchMethodException("X BackgroundPlaybackMetadata (k3) constructor");
    }

    private static final class ValueProvider implements Function0<Object> {
        private final Object value;

        ValueProvider(Object value) {
            this.value = value;
        }

        @Override
        public Object invoke() {
            return value;
        }
    }
}
