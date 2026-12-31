package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Utils;

/** Local X Reels-style viewing history: a searchable, removable 30-day thumbnail grid. */
public final class IbrahimWatchHistory {
    private static final String TAG = "IbrahimWatchHistory";
    private static final String PREFS = "ibrahim_x_watch_history";
    private static final String HISTORY_KEY = "items";
    private static final int MAX_ITEMS = 500;
    private static final long RETENTION_MS = 30L * 24L * 60L * 60L * 1000L;
    private static final long UNKNOWN_DURATION_THRESHOLD_MS = 3000L;
    private static final Pattern STATUS_PATTERN = Pattern.compile(
            "(?:/status/|(?:ext_tw_video|amplify_video|tweet_video)[^0-9]{0,48})([0-9]{8,25})");
    private static final Map<Object, Tracker> TRACKERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ExecutorService IMAGE_EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "IbrahimHistoryImages");
        thread.setDaemon(true);
        return thread;
    });

    private IbrahimWatchHistory() { }

    /** Record playback, not prefetched items or ads. */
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
            String mediaUri = clean(uriObject == null ? "" : uriObject.toString());
            String mediaId = clean(asString(property(mediaItem, "mediaId")));
            if (mediaUri.isEmpty() && mediaId.isEmpty()) return;

            String postUrl = resolvePostUrl(mediaId, mediaUri);
            String keySource = !postUrl.isEmpty() ? postUrl : (!mediaId.isEmpty() ? mediaId : stripQuery(mediaUri));
            String key = keySource + "|" + stripQuery(mediaUri);

            String title = clean(asString(property(metadata, "title")));
            if (title.isEmpty()) title = clean(asString(property(metadata, "displayTitle")));
            if (title.isEmpty()) title = "فيديو شاهدته على X";
            String author = clean(asString(property(metadata, "artist")));
            if (author.isEmpty()) author = clean(asString(property(metadata, "subtitle")));
            if (author.isEmpty()) author = authorFromUrl(postUrl);

            String artwork = clean(asString(property(metadata, "artworkUri")));
            if (artwork.isEmpty()) {
                Object artworkData = property(metadata, "artworkData");
                if (artworkData instanceof byte[]) {
                    // A data URI keeps local thumbnails offline without an extra network request.
                    artwork = "data:image/jpeg;base64," +
                            android.util.Base64.encodeToString((byte[]) artworkData, android.util.Base64.NO_WRAP);
                }
            }

            long position = number(invoke(player, "getCurrentPosition"), 0L);
            long duration = number(invoke(player, "getDuration"), -1L);
            Tracker tracker = TRACKERS.get(player);
            if (tracker == null || !key.equals(tracker.key)) {
                tracker = new Tracker(key);
                TRACKERS.put(player, tracker);
            }
            if (tracker.saved) return;

            long threshold = duration > 0L
                    ? Math.min(4000L, Math.max(1200L, duration / 3L))
                    : UNKNOWN_DURATION_THRESHOLD_MS;
            if (position < threshold) return;

            if (postUrl.isEmpty()) postUrl = resolvePostUrlFromCurrentView();
            if (postUrl.isEmpty()) {
                Activity activity = IbrahimBufferControl.getResumedActivity();
                if (activity != null && activity.getIntent() != null
                        && activity.getIntent().getData() != null) {
                    postUrl = resolvePostUrlFromText(activity.getIntent().getData().toString());
                }
            }

            persist(key, title, author, postUrl, mediaUri, artwork, position, duration);
            tracker.saved = true;
        } catch (Throwable error) {
            Log.w(TAG, "Could not record the currently playing video", error);
        }
    }

    /** Full watch-history screen opened from the video options menu and app settings. */
    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 12);
        root.setPadding(side, dp(activity, 4), side, dp(activity, 4));

        TextView description = new TextView(activity);
        description.setText("الفيديوهات التي شاهدتها خلال آخر ٣٠ يومًا");
        description.setTextColor(0xFF8D99A6);
        description.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        description.setPadding(dp(activity, 2), dp(activity, 3), dp(activity, 2), dp(activity, 8));
        root.addView(description, new LinearLayout.LayoutParams(-1, -2));

        EditText search = new EditText(activity);
        search.setSingleLine(true);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        search.setHint("ابحث باسم الحساب أو الفيديو");
        search.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        root.addView(search, new LinearLayout.LayoutParams(-1, dp(activity, 44)));

        LinearLayout filters = new LinearLayout(activity);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        TextView sortButton = makeFilterButton(activity, "الأحدث أولًا");
        TextView rangeButton = makeFilterButton(activity, "آخر ٣٠ يومًا");
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(0, dp(activity, 38), 1f);
        first.topMargin = dp(activity, 5);
        first.bottomMargin = dp(activity, 7);
        filters.addView(sortButton, first);
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, dp(activity, 38), 1f);
        second.leftMargin = dp(activity, 6);
        second.topMargin = dp(activity, 5);
        second.bottomMargin = dp(activity, 7);
        filters.addView(rangeButton, second);
        root.addView(filters, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        GridLayout grid = new GridLayout(activity);
        grid.setColumnCount(3);
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        scroll.addView(grid, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        final boolean[] oldestFirst = {false};
        final int[] rangeDays = {30};
        Runnable refresh = () -> renderGrid(activity, grid, search.getText().toString(),
                rangeDays[0], oldestFirst[0]);

        sortButton.setOnClickListener(view -> {
            oldestFirst[0] = !oldestFirst[0];
            sortButton.setText(oldestFirst[0] ? "الأقدم أولًا" : "الأحدث أولًا");
            refresh.run();
        });
        rangeButton.setOnClickListener(view -> {
            rangeDays[0] = rangeDays[0] == 7 ? 30 : 7;
            rangeButton.setText(rangeDays[0] == 7 ? "آخر ٧ أيام" : "آخر ٣٠ يومًا");
            refresh.run();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refresh.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("سجل المشاهدة")
                .setNegativeButton("إغلاق", null)
                .setNeutralButton("مسح السجل", (d, which) -> confirmClear(activity))
                .create();
        dialog.setView(root);
        dialog.show();
        refresh.run();
        if (dialog.getWindow() != null) {
            int height = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.88f);
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height);
        }
    }

    private static TextView makeFilterButton(Activity activity, String label) {
        TextView button = new TextView(activity);
        button.setText(label);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xFF242A31);
        background.setCornerRadius(dp(activity, 9));
        button.setBackground(background);
        return button;
    }

    private static void renderGrid(Activity activity, GridLayout grid, String query,
                                   int rangeDays, boolean oldestFirst) {
        grid.removeAllViews();
        List<Entry> all = readEntries();
        long cutoff = System.currentTimeMillis() - rangeDays * 24L * 60L * 60L * 1000L;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Entry> filtered = new ArrayList<>();
        for (Entry entry : all) {
            if (entry.watchedAt < cutoff) continue;
            String searchable = (entry.title + " " + entry.author).toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !searchable.contains(q)) continue;
            filtered.add(entry);
        }
        Collections.sort(filtered, Comparator.comparingLong(entry -> entry.watchedAt));
        if (!oldestFirst) Collections.reverse(filtered);

        if (filtered.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(all.isEmpty()
                    ? "لم تسجل مشاهدة فيديو بعد. سيظهر الفيديو بعد مشاهدته لثوانٍ."
                    : "لا توجد فيديوهات تطابق البحث أو الفترة المحددة.");
            empty.setTextColor(0xFF9AA4AE);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(activity, 20), dp(activity, 36), dp(activity, 20), dp(activity, 36));
            GridLayout.LayoutParams emptyParams = new GridLayout.LayoutParams(
                    GridLayout.spec(0), GridLayout.spec(0, 3));
            emptyParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
            grid.addView(empty, emptyParams);
            return;
        }

        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int gap = dp(activity, 6);
        int cardWidth = Math.max(dp(activity, 82), (screenWidth - dp(activity, 48) - gap * 2) / 3);
        for (int i = 0; i < filtered.size(); i++) {
            Entry entry = filtered.get(i);
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 7));

            ImageView thumbnail = new ImageView(activity);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setBackground(placeholder(activity));
            thumbnail.setClipToOutline(true);
            card.addView(thumbnail, new LinearLayout.LayoutParams(-1, Math.round(cardWidth * 0.92f)));
            if (!entry.artwork.isEmpty()) loadArtwork(thumbnail, entry.artwork);

            TextView title = new TextView(activity);
            title.setText(entry.title);
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            title.setMaxLines(2);
            title.setPadding(dp(activity, 2), dp(activity, 4), dp(activity, 2), 0);
            card.addView(title, new LinearLayout.LayoutParams(-1, -2));

            TextView meta = new TextView(activity);
            meta.setText((entry.author.isEmpty() ? "" : entry.author + " · ") + formatDate(entry.watchedAt));
            meta.setTextColor(0xFF8D99A6);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            meta.setMaxLines(1);
            meta.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), 0);
            card.addView(meta, new LinearLayout.LayoutParams(-1, -2));

            card.setOnClickListener(view -> open(activity, entry));
            card.setOnLongClickListener(view -> {
                new AlertDialog.Builder(activity)
                        .setTitle("حذف الفيديو من السجل؟")
                        .setMessage(entry.title)
                        .setNegativeButton("إلغاء", null)
                        .setPositiveButton("حذف", (d, which) -> {
                            removeEntry(entry.key);
                            renderGrid(activity, grid, query, rangeDays, oldestFirst);
                        })
                        .show();
                return true;
            });

            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 3), GridLayout.spec(i % 3));
            params.width = cardWidth;
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            params.setMargins(gap / 2, dp(activity, 3), gap / 2, dp(activity, 5));
            grid.addView(card, params);
        }
    }

    private static GradientDrawable placeholder(Context context) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xFF20262D);
        shape.setCornerRadius(dp(context, 6));
        return shape;
    }

    private static void loadArtwork(ImageView image, String address) {
        if (address.startsWith("data:image/")) {
            try {
                String encoded = address.substring(address.indexOf(',') + 1);
                byte[] bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT);
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bitmap != null) image.setImageBitmap(bitmap);
            } catch (Throwable ignored) { }
            return;
        }
        if (!(address.startsWith("https://") || address.startsWith("http://"))) return;
        image.setTag(address);
        IMAGE_EXECUTOR.execute(() -> {
            HttpURLConnection connection = null;
            Bitmap bitmap = null;
            try {
                connection = (HttpURLConnection) new URL(address).openConnection();
                connection.setConnectTimeout(4500);
                connection.setReadTimeout(6000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                try (InputStream input = connection.getInputStream()) {
                    bitmap = BitmapFactory.decodeStream(input);
                }
            } catch (Throwable error) {
                Log.w(TAG, "Could not load a history thumbnail", error);
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (bitmap != null) {
                Bitmap result = bitmap;
                image.post(() -> {
                    if (address.equals(image.getTag())) image.setImageBitmap(result);
                });
            }
        });
    }

    private static void confirmClear(Activity activity) {
        new AlertDialog.Builder(activity)
                .setTitle("مسح سجل المشاهدة؟")
                .setMessage("سيتم حذف كل الفيديوهات المحفوظة في السجل.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("مسح", (dialog, which) -> {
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

    private static void persist(String key, String title, String author, String postUrl,
                                String mediaUri, String artwork, long position, long duration) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return;
        JSONArray previous = readArray(prefs);
        JSONArray updated = new JSONArray();
        try {
            JSONObject item = new JSONObject();
            item.put("key", key);
            item.put("title", title);
            item.put("author", author);
            item.put("openUrl", postUrl);
            item.put("mediaUri", mediaUri);
            item.put("artwork", artwork);
            item.put("position", position);
            item.put("duration", duration);
            item.put("watchedAt", System.currentTimeMillis());
            updated.put(item);

            long cutoff = System.currentTimeMillis() - RETENTION_MS;
            for (int i = 0; i < previous.length() && updated.length() < MAX_ITEMS; i++) {
                JSONObject old = previous.optJSONObject(i);
                if (old == null || key.equals(old.optString("key", ""))) continue;
                if (old.optLong("watchedAt", 0L) < cutoff) continue;
                updated.put(old);
            }
            prefs.edit().putString(HISTORY_KEY, updated.toString()).apply();
        } catch (JSONException error) {
            Log.w(TAG, "Could not store watch history", error);
        }
    }

    private static List<Entry> readEntries() {
        SharedPreferences prefs = preferences();
        if (prefs == null) return Collections.emptyList();
        JSONArray source = readArray(prefs);
        JSONArray retained = new JSONArray();
        List<Entry> entries = new ArrayList<>();
        long cutoff = System.currentTimeMillis() - RETENTION_MS;
        for (int i = 0; i < source.length(); i++) {
            JSONObject item = source.optJSONObject(i);
            if (item == null) continue;
            long watchedAt = item.optLong("watchedAt", 0L);
            if (watchedAt < cutoff) continue;
            retained.put(item);
            entries.add(new Entry(
                    item.optString("key", ""),
                    item.optString("title", "فيديو شاهدته على X"),
                    item.optString("author", ""),
                    item.optString("openUrl", ""),
                    item.optString("mediaUri", ""),
                    item.optString("artwork", ""),
                    watchedAt
            ));
        }
        if (retained.length() != source.length()) {
            prefs.edit().putString(HISTORY_KEY, retained.toString()).apply();
        }
        return entries;
    }

    private static JSONArray readArray(SharedPreferences prefs) {
        try {
            return new JSONArray(prefs.getString(HISTORY_KEY, "[]"));
        } catch (JSONException error) {
            Log.w(TAG, "Invalid history JSON; starting an empty list", error);
            return new JSONArray();
        }
    }

    private static void removeEntry(String key) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return;
        JSONArray source = readArray(prefs);
        JSONArray updated = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            JSONObject item = source.optJSONObject(i);
            if (item != null && !key.equals(item.optString("key", ""))) updated.put(item);
        }
        prefs.edit().putString(HISTORY_KEY, updated.toString()).apply();
    }

    private static SharedPreferences preferences() {
        Context context = Utils.getContext();
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return (app == null ? context : app).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String resolvePostUrl(String mediaId, String mediaUri) {
        if (mediaId != null && mediaId.matches("[0-9]{8,25}")) {
            return "https://x.com/i/status/" + mediaId;
        }
        String candidate = resolvePostUrlFromText(String.valueOf(mediaId) + " " + String.valueOf(mediaUri));
        if (!candidate.isEmpty()) return candidate;
        if (mediaUri != null && mediaUri.contains("/status/")) return mediaUri;
        return "";
    }

    private static String resolvePostUrlFromCurrentView() {
        View current = IbrahimBufferControl.getActivePlayerView();
        for (int depth = 0; depth < 8 && current != null; depth++) {
            String found = findStatusInTree(current, 0);
            if (!found.isEmpty()) return found;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return "";
    }

    private static String findStatusInTree(View view, int depth) {
        if (view == null || depth > 8) return "";
        CharSequence description = view.getContentDescription();
        String found = resolvePostUrlFromText(description == null ? "" : description.toString());
        if (!found.isEmpty()) return found;
        if (view instanceof TextView) {
            found = resolvePostUrlFromText(((TextView) view).getText().toString());
            if (!found.isEmpty()) return found;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = Math.min(group.getChildCount(), 120);
            for (int i = 0; i < count; i++) {
                found = findStatusInTree(group.getChildAt(i), depth + 1);
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private static String resolvePostUrlFromText(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher matcher = STATUS_PATTERN.matcher(text);
        if (matcher.find()) return "https://x.com/i/status/" + matcher.group(1);
        return "";
    }

    private static String authorFromUrl(String url) {
        if (url == null || url.isEmpty()) return "";
        Matcher matcher = Pattern.compile("https?://(?:www\\\\.)?(?:x|twitter)\\\\.com/([^/?#]+)/status/")
                .matcher(url);
        return matcher.find() ? "@" + matcher.group(1) : "";
    }

    private static String stripQuery(String value) {
        if (value == null) return "";
        int query = value.indexOf('?');
        return query < 0 ? value : value.substring(0, query);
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
        } catch (Throwable ignored) { return null; }
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            return findMethod(target.getClass(), name).invoke(target);
        } catch (Throwable ignored) { return null; }
    }

    private static java.lang.reflect.Field findField(Class<?> type, String name)
            throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                java.lang.reflect.Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    private static java.lang.reflect.Method findMethod(Class<?> type, String name)
            throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                java.lang.reflect.Method method = current.getDeclaredMethod(name);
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

    private static String formatDate(long time) {
        return time <= 0L ? "" : new SimpleDateFormat("dd/MM  HH:mm", Locale.forLanguageTag("ar"))
                .format(new Date(time));
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class Tracker {
        final String key;
        boolean saved;
        Tracker(String key) { this.key = key; }
    }

    private static final class Entry {
        final String key;
        final String title;
        final String author;
        final String openUrl;
        final String mediaUri;
        final String artwork;
        final long watchedAt;

        Entry(String key, String title, String author, String openUrl,
              String mediaUri, String artwork, long watchedAt) {
            this.key = key;
            this.title = title;
            this.author = author;
            this.openUrl = openUrl;
            this.mediaUri = mediaUri;
            this.artwork = artwork;
            this.watchedAt = watchedAt;
        }
    }
}
