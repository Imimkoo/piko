package app.morphe.extension.newx.misc;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.crimera.settings.SettingsRegistry;

/**
 * Displays the already-resolved X translation over the active Media3 video surface.
 * It performs no network requests and does not intercept player gestures or controls.
 */
public final class IbrahimVideoTranslationOverlay {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, String> TRANSLATIONS = new LruCache<>(128);
    private static final String TRANSLATION_OVERLAY_SETTING_ID =
            "newx.post_actions_media.ibrahim_buffer.translation_overlay";
    private static final Map<View, WeakReference<TextView>> OVERLAYS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private IbrahimVideoTranslationOverlay() { }

    /** Called by X's native presenter hook when the translated model is available. */
    public static void cacheTranslation(Object rawPostId, String translatedText) {
        if (rawPostId == null || translatedText == null) return;
        String id = String.valueOf(rawPostId).trim();
        String value = translatedText.trim();
        if (!id.matches("\\d{8,25}") || value.isEmpty()) return;
        TRANSLATIONS.put(id, value);
    }

    private static String getCachedTranslation(String postId) {
        if (postId == null) return "";
        String id = postId.trim();
        if (!id.matches("\\d{8,25}")) return "";
        String value = TRANSLATIONS.get(id);
        return value == null ? "" : value;
    }

    public static void update(View playerView, String postId) {
        if (playerView == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> update(playerView, postId));
            return;
        }

        if (!SettingsRegistry.getBooleanOrDefault(TRANSLATION_OVERLAY_SETTING_ID, true)) {
            clear(playerView);
            return;
        }

        ViewGroup host = resolveHost(playerView);
        if (host == null) return;

        WeakReference<TextView> reference = OVERLAYS.get(playerView);
        TextView overlay = reference == null ? null : reference.get();
        if (overlay == null) {
            overlay = createTextView(playerView.getContext());
            OVERLAYS.put(playerView, new WeakReference<>(overlay));
        }
        if (overlay.getParent() instanceof ViewGroup && overlay.getParent() != host) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
        if (overlay.getParent() != host) {
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
            );
            int margin = dp(playerView.getContext(), 14);
            params.leftMargin = margin;
            params.rightMargin = margin;
            params.bottomMargin = dp(playerView.getContext(), 58);
            host.addView(overlay, params);
        }

        String translation = getCachedTranslation(postId);
        if (translation == null || translation.trim().isEmpty()) {
            overlay.setVisibility(View.GONE);
            overlay.setText("");
            return;
        }

        overlay.setText(translation.trim());
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
    }

    public static void clear(View playerView) {
        if (playerView == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> clear(playerView));
            return;
        }
        WeakReference<TextView> reference = OVERLAYS.get(playerView);
        TextView overlay = reference == null ? null : reference.get();
        if (overlay != null) {
            overlay.setVisibility(View.GONE);
            overlay.setText("");
        }
    }

    private static ViewGroup resolveHost(View playerView) {
        try {
            Method method = playerView.getClass().getMethod("getOverlayFrameLayout");
            Object value = method.invoke(playerView);
            if (value instanceof ViewGroup) return (ViewGroup) value;
        } catch (Throwable ignored) { }
        return playerView instanceof ViewGroup ? (ViewGroup) playerView : null;
    }

    private static TextView createTextView(Context context) {
        TextView text = new TextView(context);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setGravity(Gravity.CENTER);
        text.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        text.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        text.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        text.setMaxLines(4);
        text.setPadding(dp(context, 14), dp(context, 9), dp(context, 14), dp(context, 9));
        text.setShadowLayer(2f, 0f, 1f, Color.BLACK);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(205, 0, 0, 0));
        background.setCornerRadius(dp(context, 10));
        text.setBackground(background);
        text.setClickable(false);
        text.setFocusable(false);
        text.setLongClickable(false);
        text.setVisibility(View.GONE);
        text.setElevation(dp(context, 18));
        return text;
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
