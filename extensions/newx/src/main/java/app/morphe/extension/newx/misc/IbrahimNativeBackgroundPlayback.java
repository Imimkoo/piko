package app.morphe.extension.newx.misc;

import android.util.Log;

import java.lang.reflect.Method;

/**
 * Reuses the exact BackgroundPlaybackRequest and controller supplied by X's
 * immersive player. No synthetic request, second MediaSession or service is created.
 */
public final class IbrahimNativeBackgroundPlayback {
    private static final String TAG = "IbrahimNativePlayback";

    private static volatile Object nativeRequest;
    private static volatile Object nativeController;
    private static volatile Object nativePipStateFlow;
    private static volatile Object activePlayer;
    private static volatile Object disposable;

    private IbrahimNativeBackgroundPlayback() {
    }

    /** Called from X's own Compose host: request, controller and PiP state flow. */
    public static synchronized void capture(
            Object request,
            Object controller,
            Object pipStateFlow) {
        if (nativeRequest != request || nativeController != controller
                || nativePipStateFlow != pipStateFlow) {
            releaseCurrentSession();
        }
        nativeRequest = request;
        nativeController = controller;
        nativePipStateFlow = pipStateFlow;
        if (request == null) {
            Log.d(TAG, "X has no active background playback request");
        } else {
            Log.d(TAG, "Captured X native background request and controller");
        }
    }

    public static synchronized boolean start(Object player) {
        if (player == null) return false;
        if (nativeRequest == null || nativeController == null || nativePipStateFlow == null) {
            Log.w(TAG, "X native background request is not available");
            return false;
        }
        if (disposable != null && activePlayer == player) return true;

        releaseCurrentSession();
        try {
            Method register = findRegisterMethod(
                    nativeController.getClass(),
                    nativeRequest,
                    nativePipStateFlow);
            if (register == null) {
                throw new NoSuchMethodException(
                        "X BackgroundPlaybackController.register(request, pipStateFlow)");
            }
            register.setAccessible(true);
            Object handle = register.invoke(nativeController, nativeRequest, nativePipStateFlow);
            if (handle == null) {
                throw new IllegalStateException("X returned no native background session handle");
            }
            disposable = handle;
            activePlayer = player;
            Log.i(TAG, "Registered X's original video request with X MediaPlaybackService");
            return true;
        } catch (Throwable error) {
            disposable = null;
            activePlayer = null;
            Log.e(TAG, "Could not register X's native background playback request", error);
            return false;
        }
    }

    private static Method findRegisterMethod(
            Class<?> type,
            Object request,
            Object pipStateFlow) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (method.getName().equals("a")
                        && parameters.length == 2
                        && parameters[0].isInstance(request)
                        && parameters[1].isInstance(pipStateFlow)) {
                    return method;
                }
            }
        }
        return null;
    }

    public static Object getActivePlayer() {
        return activePlayer;
    }

    public static synchronized void stop() {
        releaseCurrentSession();
    }

    private static void releaseCurrentSession() {
        Object handle = disposable;
        disposable = null;
        activePlayer = null;
        if (handle == null) return;
        try {
            Method dispose = null;
            for (Class<?> current = handle.getClass();
                 current != null && current != Object.class;
                 current = current.getSuperclass()) {
                for (Method method : current.getDeclaredMethods()) {
                    if ((method.getName().equals("dispose") || method.getName().equals("a"))
                            && method.getParameterCount() == 0) {
                        dispose = method;
                        if (method.getName().equals("dispose")) break;
                    }
                }
                if (dispose != null) break;
            }
            if (dispose == null) {
                throw new NoSuchMethodException("X background session dispose()");
            }
            dispose.setAccessible(true);
            dispose.invoke(handle);
            Log.i(TAG, "Released X native background session");
        } catch (Throwable error) {
            Log.w(TAG, "Could not release X native background session", error);
        }
    }
}
