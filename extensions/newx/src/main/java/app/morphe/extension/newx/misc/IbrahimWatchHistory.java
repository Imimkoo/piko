package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.newx.bookmarks.BookmarkFolders;
import app.morphe.extension.shared.Utils;

/**
 * Event-driven watch history using X's own Media3 player events and Piko's existing
 * local bookmark-folder store. No timer, view-tree scan, polling, or network request.
 */
public final class IbrahimWatchHistory {
    private static final String TAG = "IbrahimWatchHistory";
    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Ibrahim-Watch-History");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<Object, PlayerTrack> PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final Pattern STATUS_PATH = Pattern.compile(
            "(?:ext_tw_video|amplify_video|tweet_video|/status/)/?(\\d{8,25})",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern NAMED_STATUS_ID = Pattern.compile(
            "(?:status|tweet|media|video)[^0-9]{0,12}(\\d{8,25})",
            Pattern.CASE_INSENSITIVE
    );

    private static volatile Context appContext;

    private IbrahimWatchHistory() { }

    /** Called once from Piko's existing application initialization hook. */
    public static void install() {
        Context context = Utils.getContext();
        if (context == null) return;
        Context application = context.getApplicationContext();
        appContext = application != null ? application : context;
    }

    /** Called directly after X binds a Media3 PlayerView to its player. */
    public static void attachPlayerView(Object rawView) {
        if (!(rawView instanceof View)) return;
        View view = (View) rawView;
        Object player = invoke(view, "getPlayer");
        if (player == null) return;

        PlayerTrack track = PLAYERS.get(player);
        if (track == null) {
            track = new PlayerTrack();
            PLAYERS.put(player, track);
        }
        track.view = new WeakReference<>(view);

        if (track.listener == null) {
            attachPlayerEvents(player, track);
        }

        // A player can already be active when X attaches the view.
        recordCurrentPlayback(player, track);
    }

    private static void attachPlayerEvents(Object player, PlayerTrack track) {
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerClass = Class.forName(
                    "androidx.media3.common.Player$Listener", false, loader);
            WeakReference<Object> playerReference = new WeakReference<>(player);

            Object listener = Proxy.newProxyInstance(
                    loader,
                    new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("onIsPlayingChanged".equals(name)) {
                            if (args != null && args.length > 0 && Boolean.TRUE.equals(args[0])) {
                                Object current = playerReference.get();
                                if (current != null) recordCurrentPlayback(current, track);
                            }
                        } else if ("onMediaItemTransition".equals(name)
                                || "onPlaybackStateChanged".equals(name)
                                || "onEvents".equals(name)) {
                            Object current = playerReference.get();
                            if (current != null) recordCurrentPlayback(current, track);
                        }

                        if (method.getDeclaringClass() == Object.class) {
                            if ("toString".equals(name)) return "IbrahimWatchHistoryListener";
                            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                            if ("equals".equals(name)) return proxy == (args == null ? null : args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    });

            Method addListener = player.getClass().getMethod("addListener", listenerClass);
            addListener.invoke(player, listener);
            track.listener = listener;
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the native Media3 playback listener", error);
        }
    }

    private static void recordCurrentPlayback(Object player, PlayerTrack track) {
        try {
            if (!Boolean.TRUE.equals(invoke(player, "isPlaying"))) return;
            if (Boolean.TRUE.equals(invoke(player, "isPlayingAd"))) return;

            Object mediaItem = invoke(player, "getCurrentMediaItem");
            if (mediaItem == null) return;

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
            if (postId.isEmpty()) return;

            synchronized (track) {
                if (!postId.equals(track.currentPostId)) {
                    track.currentPostId = postId;
                    track.savedThisPlayback = false;
                    track.pendingPostId = "";
                }
                if (track.savedThisPlayback || postId.equals(track.pendingPostId)) return;
                track.pendingPostId = postId;
            }

            Context context = appContext != null ? appContext : Utils.getContext();
            if (context == null) {
                synchronized (track) { track.pendingPostId = ""; }
                return;
            }
            Context savedContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;

            String title = firstNonEmpty(
                    asString(property(metadata, "title")),
                    asString(property(metadata, "displayTitle")),
                    asString(property(metadata, "description")),
                    asString(property(metadata, "subtitle")),
                    "فيديو شاهدته"
            );
            String artwork = clean(asString(property(metadata, "artworkUri")));
            if (!isHttpUrl(artwork)) artwork = "";

            final String savedId = postId;
            final String savedTitle = title;
            final String savedArtwork = artwork;
            STORAGE.execute(() -> {
                boolean stored = false;
                try {
                    // Piko writes only to its private JSON folder store; it does not
                    // download the video, thumbnail, or any additional media.
                    stored = BookmarkFolders.recordWatchedVideo(
                            savedContext, savedId, savedTitle, savedArtwork);
                } catch (Throwable error) {
                    Log.w(TAG, "Could not save the video to Piko watch history", error);
                }
                synchronized (track) {
                    if (savedId.equals(track.pendingPostId)) {
                        track.pendingPostId = "";
                        if (stored && savedId.equals(track.currentPostId)) {
                            track.savedThisPlayback = true;
                        }
                    }
                }
            });
        } catch (Throwable error) {
            Log.w(TAG, "Could not read the active X media item", error);
        }
    }

    /** Opens the existing Piko-generated 'السجل' folder. */
    public static void show(Activity activity) {
        BookmarkFolders.openWatchHistory(activity);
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

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static final class PlayerTrack {
        WeakReference<View> view = new WeakReference<>(null);
        Object listener;
        String currentPostId = "";
        String pendingPostId = "";
        boolean savedThisPlayback;
    }
}
