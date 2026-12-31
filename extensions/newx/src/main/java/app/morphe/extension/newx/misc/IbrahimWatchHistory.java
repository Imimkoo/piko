package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Utils;

/** Local, device-only history for videos watched in X. */
public final class IbrahimWatchHistory {
    private static final String TAG = "IbrahimWatchHistory";
    private static final String PREFS = "ibrahim_x_watch_history";
    private static final String HISTORY_KEY = "items";
    private static final int MAX_ITEMS = 200;
    private static final long UNKNOWN_DURATION_THRESHOLD_MS = 4_000L;
    private static final Map<Object, Tracker> TRACKERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private IbrahimWatchHistory() { }

    /** Called from Ibrahim's PlayerView scan; reflection keeps this compatible with X's Media3 package. */
    public static void record(Object player) {
        if (player == null) return;
        try {
            if (!Boolean.TRUE.equals(invoke(player, "isPlaying"))) return;
            if (Boolean.TRUE.equals(invoke(player, "isPlayingAd"))) return;

            Object mediaItem = invoke(player, "getCurrentMediaItem");
            if (mediaItem == null) return;
            Object metadata = property(mediaItem, "mediaMetadata");
            Object localConfiguration = property(mediaItem, "localConfiguration");
            Object uriObject = property(localConfiguration, "uri");
            String mediaUri = clean(uriObject == null ? null : uriObject.toString());
            String mediaId = clean(asString(property(mediaItem, "mediaId")));
            String key = mediaId + "\u0000" + mediaUri;
            if (key.equals("\u0000")) return;

            String title = clean(asString(property(metadata, "title")));
            if (title.isEmpty()) title = clean(asString(property(metadata, "displayTitle")));
            if (title.isEmpty()) title = "فيديو شاهدته";
            String artwork = clean(asString(property(metadata, "artworkUri")));
            long position = number(invoke(player, "getCurrentPosition"), 0L);
            long duration = number(invoke(player, "getDuration"), -1L);

            Tracker tracker = TRACKERS.get(player);
            if (tracker == null || !key.equals(tracker.key)) {
                tracker = new Tracker(key);
                TRACKERS.put(player, tracker);
            }
            if (tracker.saved) return;

            long threshold = duration > 0L
                    ? Math.min(5_000L, Math.max(1_500L, duration / 2L))
                    : UNKNOWN_DURATION_THRESHOLD_MS;
            if (position < threshold) return;

            persist(key, title, statusUrl(mediaId, mediaUri), mediaUri, artwork, position, duration);
            tracker.saved = true;
        } catch (Throwable error) {
            Log.w(TAG, "Could not add a video to watch history", error);
        }
    }

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        List<Entry> entries = readEntries();
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("السجل");
        if (entries.isEmpty()) {
            builder.setMessage("الفيديوهات التي تشاهدها ستظهر هنا بعد مشاهدتها لعدة ثوانٍ.")
                    .setPositiveButton("إغلاق", null)
                    .show();
            return;
        }

        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            labels[i] = entry.title + "\n" + formatDate(entry.watchedAt);
        }

        builder.setItems(labels, (dialog, which) -> open(activity, entries.get(which)))
                .setNegativeButton("إغلاق", null)
                .setNeutralButton("مسح السجل", (dialog, which) -> {
                    SharedPreferences prefs = preferences();
                    if (prefs != null) prefs.edit().remove(HISTORY_KEY).apply();
                    Toast.makeText(activity, "تم مسح سجل المشاهدة", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private static void open(Activity activity, Entry entry) {
        String url = !entry.openUrl.isEmpty() ? entry.openUrl : entry.mediaUri;
        if (url.isEmpty()) {
            Toast.makeText(activity, "رابط الفيديو غير متاح", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable error) {
            Log.w(TAG, "Could not open a history item", error);
            Toast.makeText(activity, "تعذر فتح الفيديو من السجل", Toast.LENGTH_SHORT).show();
        }
    }

    private static void persist(
            String key, String title, String openUrl, String mediaUri, String artwork,
            long position, long duration
    ) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return;
        JSONArray oldItems = readArray(prefs);
        JSONArray updated = new JSONArray();
        try {
            JSONObject item = new JSONObject();
            item.put("key", key);
            item.put("title", title);
            item.put("openUrl", openUrl);
            item.put("mediaUri", mediaUri);
            item.put("artwork", artwork);
            item.put("position", position);
            item.put("duration", duration);
            item.put("watchedAt", System.currentTimeMillis());
            updated.put(item);
            for (int i = 0; i < oldItems.length() && updated.length() < MAX_ITEMS; i++) {
                JSONObject old = oldItems.optJSONObject(i);
                if (old == null || key.equals(old.optString("key", ""))) continue;
                updated.put(old);
            }
            prefs.edit().putString(HISTORY_KEY, updated.toString()).apply();
        } catch (JSONException error) {
            Log.w(TAG, "Could not persist watch history", error);
        }
    }

    private static List<Entry> readEntries() {
        SharedPreferences prefs = preferences();
        if (prefs == null) return Collections.emptyList();
        JSONArray array = readArray(prefs);
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject value = array.optJSONObject(i);
            if (value == null) continue;
            entries.add(new Entry(
                    value.optString("title", "فيديو شاهدته"),
                    value.optString("openUrl", ""),
                    value.optString("mediaUri", ""),
                    value.optLong("watchedAt", 0L)
            ));
        }
        return entries;
    }

    private static JSONArray readArray(SharedPreferences prefs) {
        try {
            return new JSONArray(prefs.getString(HISTORY_KEY, "[]"));
        } catch (JSONException error) {
            Log.w(TAG, "Stored watch history was invalid; starting a clean list", error);
            return new JSONArray();
        }
    }

    private static SharedPreferences preferences() {
        Context context = Utils.getContext();
        if (context == null) return null;
        Context application = context.getApplicationContext();
        return (application == null ? context : application)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String statusUrl(String mediaId, String mediaUri) {
        if (isStatusId(mediaId)) return "https://x.com/i/status/" + mediaId;
        Matcher matcher = Pattern.compile("(?:ext_tw_video|amplify_video|tweet_video|/status/)/?(\\d{8,25})")
                .matcher(mediaUri == null ? "" : mediaUri);
        if (matcher.find()) return "https://x.com/i/status/" + matcher.group(1);
        if (mediaUri != null && (mediaUri.startsWith("https://") || mediaUri.startsWith("http://"))) {
            return mediaUri;
        }
        return "";
    }

    private static boolean isStatusId(String value) {
        return value != null && value.matches("\\d{8,25}");
    }

    private static Object property(Object target, String name) {
        if (target == null || name == null || name.isEmpty()) return null;
        String getter = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        Object value = invoke(target, getter);
        if (value != null) return value;
        value = invoke(target, name);
        if (value != null) return value;
        try {
            return findField(target.getClass(), name).get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            return findMethod(target.getClass(), name).invoke(target);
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

    private static String formatDate(long timestamp) {
        if (timestamp <= 0L) return "";
        return new SimpleDateFormat("dd/MM/yyyy  HH:mm", Locale.forLanguageTag("ar"))
                .format(new Date(timestamp));
    }

    private static final class Tracker {
        final String key;
        boolean saved;
        Tracker(String key) { this.key = key; }
    }

    private static final class Entry {
        final String title;
        final String openUrl;
        final String mediaUri;
        final long watchedAt;
        Entry(String title, String openUrl, String mediaUri, long watchedAt) {
            this.title = title;
            this.openUrl = openUrl;
            this.mediaUri = mediaUri;
            this.watchedAt = watchedAt;
        }
    }
}
