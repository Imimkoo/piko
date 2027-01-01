package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Utils;

/**
 * Device-only watch history. Recording, filtering, export and import never make network requests.
 * The actual X post is opened only when the user explicitly selects an item.
 */
public final class IbrahimWatchHistory {
    private static final String TAG = "IbrahimWatchHistory";
    private static final String PREFS = "ibrahim_x_watch_history";
    private static final String HISTORY_KEY = "items";
    private static final int MAX_ITEMS = 2000;
    private static final long UNKNOWN_DURATION_THRESHOLD_MS = 4_000L;
    private static final Map<Object, Tracker> TRACKERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private IbrahimWatchHistory() { }

    /** Called from Ibrahim's PlayerView scan; reflection avoids depending on X's Media3 package. */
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
            String key = mediaId + "|" + mediaUri;
            if (key.equals("|")) return;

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

    /** Opens a lightweight local history screen. */
    public static void show(Activity activity) {
        if (!valid(activity)) return;
        showEntries(activity, readEntries(), "السجل — كل المشاهدات");
    }

    private static void showEntries(Activity activity, List<Entry> entries, String heading) {
        if (!valid(activity)) return;
        if (entries.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle(heading)
                    .setMessage("لا توجد فيديوهات في هذه الفترة. تُسجّل المشاهدات محليًا بعد تشغيل الفيديو لعدة ثوانٍ.")
                    .setPositiveButton("إغلاق", null)
                    .setNeutralButton("النسخ الاحتياطي والاستعادة", (d, w) -> backupMenu(activity)).show();
            return;
        }
        Collections.sort(entries, (a, b) -> Long.compare(b.watchedAt, a.watchedAt));
        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            labels[i] = e.title + "\n" + formatDate(e.watchedAt);
        }
        new AlertDialog.Builder(activity).setTitle(heading + " (" + entries.size() + ")")
                .setItems(labels, (d, which) -> itemMenu(activity, entries.get(which)))
                .setNegativeButton("إغلاق", null)
                .setNeutralButton("الفلاتر والنسخ الاحتياطي", (d, w) -> filterMenu(activity))
                .setPositiveButton("بحث", (d, w) -> search(activity))
                .show();
    }

    private static void filterMenu(Activity activity) {
        String[] choices = {"اليوم", "أمس", "آخر 7 أيام", "آخر 30 يومًا", "اختيار يوم", "كل السجل", "النسخ الاحتياطي والاستعادة"};
        new AlertDialog.Builder(activity).setTitle("تصفية سجل المشاهدة")
                .setItems(choices, (d, which) -> {
                    if (which == 6) { backupMenu(activity); return; }
                    if (which == 5) { show(activity); return; }
                    if (which == 4) { chooseDate(activity); return; }
                    long now = System.currentTimeMillis();
                    Calendar start = Calendar.getInstance();
                    Calendar end = Calendar.getInstance();
                    start.set(Calendar.HOUR_OF_DAY, 0); start.set(Calendar.MINUTE, 0);
                    start.set(Calendar.SECOND, 0); start.set(Calendar.MILLISECOND, 0);
                    if (which == 1) start.add(Calendar.DAY_OF_YEAR, -1);
                    if (which == 2) start.add(Calendar.DAY_OF_YEAR, -6);
                    if (which == 3) start.add(Calendar.DAY_OF_YEAR, -29);
                    if (which == 0) end.setTimeInMillis(start.getTimeInMillis() + 86_399_999L);
                    else if (which == 1) end.setTimeInMillis(start.getTimeInMillis() + 86_399_999L);
                    List<Entry> filtered = between(readEntries(), start.getTimeInMillis(),
                            which == 0 || which == 1 ? end.getTimeInMillis() : now);
                    showEntries(activity, filtered, choices[which]);
                }).show();
    }

    private static void chooseDate(Activity activity) {
        Calendar c = Calendar.getInstance();
        new DatePickerDialog(activity, (view, year, month, day) -> {
            Calendar start = Calendar.getInstance();
            start.clear();
            start.set(year, month, day, 0, 0, 0);
            Calendar end = (Calendar) start.clone();
            end.add(Calendar.DAY_OF_YEAR, 1);
            showEntries(activity, between(readEntries(), start.getTimeInMillis(),
                    end.getTimeInMillis() - 1L), "مشاهدات " + day + "/" + (month + 1) + "/" + year);
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show();
    }

    private static void search(Activity activity) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setHint("ابحث بعنوان الفيديو");
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);
        new AlertDialog.Builder(activity).setTitle("بحث في سجل المشاهدة")
                .setView(input)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("بحث", (d, w) -> {
                    String q = clean(input.getText().toString()).toLowerCase(Locale.ROOT);
                    List<Entry> found = new ArrayList<>();
                    for (Entry e : readEntries())
                        if (e.title.toLowerCase(Locale.ROOT).contains(q)) found.add(e);
                    showEntries(activity, found, "نتائج البحث");
                }).show();
    }

    private static void itemMenu(Activity activity, Entry entry) {
        String[] choices = {"فتح الفيديو في X", "حذف من السجل"};
        new AlertDialog.Builder(activity).setTitle(entry.title).setItems(choices, (d, which) -> {
            if (which == 0) open(activity, entry);
            else {
                JSONArray source = readArray(preferences());
                JSONArray kept = new JSONArray();
                for (int i = 0; i < source.length(); i++) {
                    JSONObject o = source.optJSONObject(i);
                    if (o != null && o.optLong("watchedAt", 0L) != entry.watchedAt) kept.put(o);
                }
                writeArray(kept);
                Toast.makeText(activity, "تم حذف المشاهدة", Toast.LENGTH_SHORT).show();
            }
        }).show();
    }

    private static void backupMenu(Activity activity) {
        String[] choices = {"تصدير سجل المشاهدة إلى الحافظة", "استيراد سجل المشاهدة من JSON"};
        new AlertDialog.Builder(activity).setTitle("النسخ الاحتياطي والاستعادة")
                .setItems(choices, (d, which) -> {
                    if (which == 0) exportHistory(activity);
                    else importHistory(activity);
                }).show();
    }

    private static void exportHistory(Activity activity) {
        try {
            JSONObject backup = new JSONObject();
            backup.put("format", "ibrahim-x-watch-history");
            backup.put("version", 1);
            backup.put("exportedAt", System.currentTimeMillis());
            backup.put("items", readArray(preferences()));
            ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) throw new IllegalStateException("Clipboard unavailable");
            clipboard.setPrimaryClip(ClipData.newPlainText("Ibrahim X Watch History JSON", backup.toString()));
            Toast.makeText(activity, "تم تصدير سجل المشاهدة إلى الحافظة. احفظ JSON في مكان آمن.", Toast.LENGTH_LONG).show();
        } catch (Throwable error) {
            Log.w(TAG, "History export failed", error);
            Toast.makeText(activity, "تعذر تصدير سجل المشاهدة", Toast.LENGTH_SHORT).show();
        }
    }

    private static void importHistory(Activity activity) {
        EditText input = new EditText(activity);
        input.setHint("الصق JSON الذي صدرته سابقًا");
        input.setMinLines(5);
        input.setGravity(android.view.Gravity.TOP);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        new AlertDialog.Builder(activity).setTitle("استيراد سجل المشاهدة")
                .setMessage("سيتم دمج العناصر المستوردة مع السجل الحالي دون حذف الموجود.")
                .setView(input)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("استيراد", (d, w) -> {
                    try {
                        JSONObject backup = new JSONObject(input.getText().toString().trim());
                        if (!"ibrahim-x-watch-history".equals(backup.optString("format")))
                            throw new JSONException("Unknown backup format");
                        JSONArray incoming = backup.optJSONArray("items");
                        if (incoming == null) throw new JSONException("Missing items");
                        JSONArray merged = readArray(preferences());
                        int added = 0;
                        for (int i = 0; i < incoming.length() && merged.length() < MAX_ITEMS; i++) {
                            JSONObject item = incoming.optJSONObject(i);
                            if (item == null || item.optLong("watchedAt", 0L) <= 0L) continue;
                            if (containsEntry(merged, item)) continue;
                            merged.put(item);
                            added++;
                        }
                        writeArray(merged);
                        Toast.makeText(activity, "تم استيراد " + added + " مشاهدة", Toast.LENGTH_LONG).show();
                    } catch (Throwable error) {
                        Log.w(TAG, "History import failed", error);
                        Toast.makeText(activity, "ملف JSON غير صالح أو ليس نسخة سجل إبراهيم X", Toast.LENGTH_LONG).show();
                    }
                }).show();
    }

    private static boolean containsEntry(JSONArray items, JSONObject candidate) {
        long timestamp = candidate.optLong("watchedAt", 0L);
        String key = candidate.optString("key", "");
        for (int i = 0; i < items.length(); i++) {
            JSONObject old = items.optJSONObject(i);
            if (old != null && old.optLong("watchedAt", -1L) == timestamp
                    && old.optString("key", "").equals(key)) return true;
        }
        return false;
    }

    private static List<Entry> between(List<Entry> source, long start, long end) {
        List<Entry> result = new ArrayList<>();
        for (Entry e : source) if (e.watchedAt >= start && e.watchedAt <= end) result.add(e);
        return result;
    }

    private static boolean valid(Activity a) {
        return a != null && !a.isFinishing() && !a.isDestroyed();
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

    private static void persist(String key, String title, String openUrl, String mediaUri,
                                String artwork, long position, long duration) {
        JSONArray oldItems = readArray(preferences());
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
            for (int i = 0; i < oldItems.length() && updated.length() < MAX_ITEMS - 1; i++) {
                JSONObject old = oldItems.optJSONObject(i);
                if (old != null) updated.put(old);
            }
            writeArray(updated);
        } catch (JSONException error) {
            Log.w(TAG, "Could not persist watch history", error);
        }
    }

    private static List<Entry> readEntries() {
        JSONArray array = readArray(preferences());
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject value = array.optJSONObject(i);
            if (value == null) continue;
            entries.add(new Entry(value.optString("title", "فيديو شاهدته"),
                    value.optString("openUrl", ""), value.optString("mediaUri", ""),
                    value.optLong("watchedAt", 0L)));
        }
        return entries;
    }

    private static JSONArray readArray(SharedPreferences prefs) {
        if (prefs == null) return new JSONArray();
        try { return new JSONArray(prefs.getString(HISTORY_KEY, "[]")); }
        catch (JSONException error) {
            Log.w(TAG, "Stored watch history was invalid", error);
            return new JSONArray();
        }
    }

    private static void writeArray(JSONArray array) {
        SharedPreferences prefs = preferences();
        if (prefs != null) prefs.edit().putString(HISTORY_KEY, array.toString()).apply();
    }

    private static SharedPreferences preferences() {
        Context context = Utils.getContext();
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return (app == null ? context : app).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String statusUrl(String mediaId, String mediaUri) {
        if (isStatusId(mediaId)) return "https://x.com/i/status/" + mediaId;
        Matcher matcher = Pattern.compile("(?:ext_tw_video|amplify_video|tweet_video|/status/)/?(\\d{8,25})")
                .matcher(mediaUri == null ? "" : mediaUri);
        if (matcher.find()) return "https://x.com/i/status/" + matcher.group(1);
        if (mediaUri != null && (mediaUri.startsWith("https://") || mediaUri.startsWith("http://"))) return mediaUri;
        return "";
    }

    private static boolean isStatusId(String value) {
        return value != null && value.matches("\\d{8,25}");
    }

    private static Object property(Object target, String name) {
        if (target == null) return null;
        String getter = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        Object value = invoke(target, getter);
        if (value != null) return value;
        value = invoke(target, name);
        if (value != null) return value;
        try { return findField(target.getClass(), name).get(target); }
        catch (Throwable ignored) { return null; }
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try { return findMethod(target.getClass(), name).invoke(target); }
        catch (Throwable ignored) { return null; }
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

    private static String asString(Object value) { return value == null ? "" : String.valueOf(value); }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private static long number(Object value, long fallback) {
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }
    private static String formatDate(long timestamp) {
        return timestamp <= 0L ? "" : new SimpleDateFormat("dd/MM/yyyy  HH:mm", Locale.forLanguageTag("ar"))
                .format(new Date(timestamp));
    }

    private static final class Tracker {
        final String key;
        boolean saved;
        Tracker(String key) { this.key = key; }
    }

    private static final class Entry {
        final String title, openUrl, mediaUri;
        final long watchedAt;
        Entry(String title, String openUrl, String mediaUri, long watchedAt) {
            this.title = title; this.openUrl = openUrl; this.mediaUri = mediaUri; this.watchedAt = watchedAt;
        }
    }
}
