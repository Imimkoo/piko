package app.morphe.extension.newx.misc;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.morphe.extension.newx.translation.GoogleProvider;

/**
 * Shows an Arabic overlay for the captions X renders through Media3 SubtitleView.
 * The original captions stay visible until a translation is ready or if it fails.
 */
public final class IbrahimCaptionTranslator {
    private static final String TAG = "IbrahimCaptions";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2);
    private static final LruCache<String, String> CACHE = new LruCache<>(500);
    private static final Map<View, String> CURRENT = new WeakHashMap<>();
    private static final Map<View, WeakReference<TextView>> OVERLAYS = new WeakHashMap<>();

    private IbrahimCaptionTranslator() {
    }

    /** Injected at the start of SubtitleView's cue setter; runs on the main thread. */
    public static void onCues(Object subtitleView, List<?> cues) {
        try {
            if (!(subtitleView instanceof View)) return;
            final View view = (View) subtitleView;
            final String text = textOf(cues);
            CURRENT.put(view, text);
            if (text.isEmpty() || isArabic(text)) {
                showOriginal(view);
                return;
            }
            String cached = CACHE.get(text);
            if (cached != null) {
                showArabic(view, cached);
                return;
            }
            showOriginal(view);
            final WeakReference<View> target = new WeakReference<>(view);
            WORKERS.execute(() -> {
                try {
                    final String arabic = new GoogleProvider().translateText(text, null, "ar").text;
                    MAIN.post(() -> {
                        CACHE.put(text, arabic);
                        View live = target.get();
                        if (live != null && text.equals(CURRENT.get(live))) showArabic(live, arabic);
                    });
                } catch (Exception error) {
                    Log.w(TAG, "Caption translation failed", error);
                }
            });
        } catch (Exception error) {
            Log.w(TAG, "Could not handle captions", error);
        }
    }

    private static String textOf(List<?> cues) throws IllegalAccessException {
        if (cues == null) return "";
        StringBuilder result = new StringBuilder();
        for (Object cue : cues) {
            if (cue == null) continue;
            // Field names are obfuscated; Media3 Cue's first CharSequence field is its text.
            for (Field field : cue.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (!CharSequence.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                Object value = field.get(cue);
                if (value == null) continue;
                if (result.length() > 0) result.append('\n');
                result.append(value.toString().trim());
                break;
            }
        }
        return result.toString().trim();
    }

    private static boolean isArabic(String text) {
        int letters = 0;
        int arabic = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isLetter(c)) continue;
            letters++;
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.ARABIC) arabic++;
        }
        // Persian and Urdu share this script, so they are left untranslated.
        return letters > 0 && arabic * 10 >= letters * 7;
    }

    private static TextView overlayOf(View view) {
        WeakReference<TextView> reference = OVERLAYS.get(view);
        return reference == null ? null : reference.get();
    }

    private static void showOriginal(View view) {
        view.setAlpha(1f);
        TextView overlay = overlayOf(view);
        if (overlay != null) overlay.setVisibility(View.GONE);
    }

    private static void showArabic(View view, String arabic) {
        if (!(view.getParent() instanceof FrameLayout)) return;
        ViewGroup parent = (ViewGroup) view.getParent();
        TextView overlay = overlayOf(view);
        if (overlay == null || overlay.getParent() != parent) {
            overlay = new TextView(view.getContext());
            overlay.setTextColor(Color.WHITE);
            overlay.setBackgroundColor(0xB3000000);
            overlay.setGravity(Gravity.CENTER);
            overlay.setTextDirection(View.TEXT_DIRECTION_RTL);
            int pad = Math.round(6 * view.getResources().getDisplayMetrics().density);
            overlay.setPadding(pad, pad / 2, pad, pad / 2);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            params.bottomMargin = pad * 8;
            parent.addView(overlay, params);
            OVERLAYS.put(view, new WeakReference<>(overlay));
        }
        // Scale with the player so the timeline and landscape full screen both read well.
        float size = Math.max(14f, Math.min(22f,
                parent.getWidth() / view.getResources().getDisplayMetrics().density / 26f));
        overlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        overlay.setText(arabic);
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
        view.setAlpha(0f);
    }
}
