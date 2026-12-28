package app.morphe.extension.newx.misc;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;

/**
 * Shared Ibrahim pre-buffer policy for every Media3 DefaultLoadControl instance used by X.
 * The video chip is attached to each in-player PlayerView and reports the selected video codec
 * and the player's actual forward-buffer duration.
 */
public final class IbrahimBufferControl {
    private static final String TAG = "IbrahimBufferControl";
    private static final String PREFS = "ibrahim_x_buffer_control";
    private static final String TARGET = "target_seconds";
    private static final String RESUME = "resume_seconds";
    private static final Object STATE_LOCK = new Object();

    private static final Map<Object, BufferState> POLICIES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ViewGroup, Boolean> ATTACHED_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context appContext;

    private IbrahimBufferControl() {
    }

    /** Called from Media3 DefaultLoadControl.shouldContinueLoading for all player paths. */
    public static boolean shouldThrottle(Object loadingParameters) {
        try {
            if (loadingParameters == null) return false;
            Context context = getContext();
            if (context == null) return false;

            Object playerIdentity = readField(loadingParameters, "a");
            Object periodIdentity = readField(loadingParameters, "c");
            long bufferedUs = readLongField(loadingParameters, "d");
            if (playerIdentity == null) return false;

            SharedPreferences preferences = preferences(context);
            int target = preferences.getInt(TARGET, 3);
            int resume = preferences.getInt(RESUME, 2);

            synchronized (STATE_LOCK) {
                BufferState state = POLICIES.get(playerIdentity);
                if (state == null) {
                    state = new BufferState(periodIdentity);
                    POLICIES.put(playerIdentity, state);
                } else if (!samePeriod(state.periodIdentity, periodIdentity)) {
                    state.periodIdentity = periodIdentity;
                    state.policy.reset();
                }
                float playbackSpeed = readPlaybackSpeed(loadingParameters);
                return state.policy.shouldThrottle(bufferedUs, target, resume, playbackSpeed);
            }
        } catch (Throwable error) {
            // Fail open: a reflection or preference problem leaves X's native loading behavior.
            Log.w(TAG, "Could not evaluate Ibrahim's buffer policy; using native LoadControl", error);
            return false;
        }
    }

    /** Attach the live codec/buffer chip to the PlayerView itself, not to a window overlay. */
    public static void attachPlayerView(Object candidate) {
        if (!(candidate instanceof ViewGroup)) return;
        ViewGroup playerView = (ViewGroup) candidate;
        Context context = playerView.getContext();
        if (context == null) return;

        Context applicationContext = context.getApplicationContext();
        appContext = applicationContext != null ? applicationContext : context;

        synchronized (ATTACHED_VIEWS) {
            if (ATTACHED_VIEWS.containsKey(playerView)) return;
            ATTACHED_VIEWS.put(playerView, Boolean.TRUE);
        }

        try {
            TextView chip = new TextView(context);
            chip.setText("—");
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            chip.setTextColor(Color.WHITE);
            chip.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(dp(context, 6), 0, dp(context, 6), 0);
            chip.setMinHeight(dp(context, 24));
            chip.setIncludeFontPadding(false);
            chip.setElevation(dp(context, 6));
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xE619202B);
            background.setCornerRadius(dp(context, 13));
            background.setStroke(dp(context, 1), 0x8867D5C4);
            chip.setBackground(background);
            chip.setContentDescription("إبراهيم: عرض البفر الفعلي وإعداداته والترميز");
            chip.setOnClickListener(view -> showPanel(context, playerView));

            if (!(playerView instanceof FrameLayout)) {
                throw new IllegalStateException("X PlayerView is not a FrameLayout");
            }
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 26),
                    Gravity.TOP | Gravity.END);
            params.topMargin = dp(context, 8);
            params.setMarginEnd(dp(context, 8));
            ((FrameLayout) playerView).addView(chip, params);
            chip.bringToFront();

            Runnable updater = new Runnable() {
                @Override public void run() {
                    if (!chip.isAttachedToWindow()) return;
                    try {
                        Object player = invokeNoArgs(playerView, "getPlayer");
                        double bufferedSeconds = readForwardBufferSeconds(player);
                        chip.setText(bufferedSeconds < 0 ? "—" : formatSeconds(bufferedSeconds));
                    } catch (Throwable error) {
                        chip.setText("—");
                        Log.d(TAG, "Live player telemetry is not available yet", error);
                    }
                    chip.postDelayed(this, 450L);
                }
            };
            chip.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    view.removeCallbacks(updater);
                    view.post(updater);
                }
                @Override public void onViewDetachedFromWindow(View view) {
                    view.removeCallbacks(updater);
                }
            });
        } catch (Throwable error) {
            synchronized (ATTACHED_VIEWS) {
                ATTACHED_VIEWS.remove(playerView);
            }
            Log.w(TAG, "Could not attach Ibrahim's in-player chip", error);
        }
    }

    private static void showPanel(Context context, ViewGroup playerView) {
        try {
            SharedPreferences preferences = preferences(context);
            LinearLayout content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            int horizontal = dp(context, 20);
            content.setPadding(horizontal, dp(context, 10), horizontal, dp(context, 8));

            int savedTarget = Math.max(0, Math.min(120, preferences.getInt(TARGET, 3)));
            int savedResume = Math.max(0, Math.min(60, preferences.getInt(RESUME, 2)));
            Object currentPlayer = invokeNoArgs(playerView, "getPlayer");
            String currentCodec = readVideoCodec(currentPlayer);
            float currentSpeed = readPlayerPlaybackSpeed(currentPlayer);
            double speedExtra = Math.max(0d, currentSpeed - 1d);
            String appliedTarget = savedTarget == 0 ? "بدون حد" :
                    formatSeconds(savedTarget + speedExtra);
            String appliedResume = formatSeconds(savedResume + speedExtra);
            TextView description = label(context,
                    "الترميز الحالي: " + currentCodec +
                    "\nسرعة التشغيل: " + formatSpeed(currentSpeed) +
                    "\nالبفر الأمامي المطبق الآن: " + appliedTarget +
                    "\nبفر الاستئناف المطبق الآن: " + appliedResume,
                    13, 0xFFB8C1CE, false);
            content.addView(description);

            TextView targetLabel = label(context, "", 14, Color.WHITE, true);
            SeekBar targetSeek = new SeekBar(context);
            targetSeek.setMax(120);
            targetSeek.setProgress(savedTarget);
            content.addView(targetLabel);
            content.addView(targetSeek);

            TextView resumeLabel = label(context, "", 14, Color.WHITE, false);
            SeekBar resumeSeek = new SeekBar(context);
            resumeSeek.setMax(60);
            resumeSeek.setProgress(savedResume);
            LinearLayout.LayoutParams resumeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            resumeParams.topMargin = dp(context, 16);
            content.addView(resumeLabel, resumeParams);
            content.addView(resumeSeek);

            Runnable updateLabels = () -> {
                int target = targetSeek.getProgress();
                targetLabel.setText("البفر الأمامي: " +
                        (target == 0 ? "بدون حد" : target + " ثانية"));
                int resume = resumeSeek.getProgress();
                resumeLabel.setText("بفر الاستئناف: " + resume + " ثانية");
            };
            targetSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (progress > 0 && resumeSeek.getProgress() >= progress) {
                        resumeSeek.setProgress(Math.max(0, progress - 1));
                    }
                    updateLabels.run();
                }
            });
            resumeSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (targetSeek.getProgress() > 0 && progress >= targetSeek.getProgress()) {
                        targetSeek.setProgress(Math.min(120, progress + 1));
                    }
                    updateLabels.run();
                }
            });
            updateLabels.run();

            AlertDialog dialog = new AlertDialog.Builder(context)
                    .setTitle("إبراهيم — إعدادات البفر")
                    .setView(content)
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("حفظ", (which, buttonIndex) -> {
                        int target = targetSeek.getProgress();
                        int resume = resumeSeek.getProgress();
                        if (target > 0) resume = Math.min(resume, target - 1);
                        preferences.edit()
                                .putInt(TARGET, target)
                                .putInt(RESUME, resume)
                                .remove("stability_ms")
                                .remove("enabled")
                                .apply();
                        synchronized (STATE_LOCK) {
                            for (BufferState state : POLICIES.values()) {
                                if (state != null) state.policy.reset();
                            }
                        }
                        Toast.makeText(context, "تم حفظ إعدادات البفر", Toast.LENGTH_SHORT).show();
                    })
                    .create();
            dialog.show();
        } catch (Throwable error) {
            Log.w(TAG, "Could not show Ibrahim buffer settings", error);
        }
    }

    private static String readVideoCodec(Object player) {
        if (player == null) return "—";
        try {
            Object tracks = invokeNoArgs(player, "getCurrentTracks");
            Object groups = invokeNoArgs(tracks, "getGroups");
            if (groups instanceof Iterable<?>) {
                for (Object group : (Iterable<?>) groups) {
                    Object type = invokeNoArgs(group, "getType");
                    if (!(type instanceof Number) || ((Number) type).intValue() != 2) continue;
                    Object length = null;
                    try { length = readField(group, "length"); } catch (Throwable ignoredLength) {
                        try { length = invokeNoArgs(group, "length"); } catch (Throwable ignoredMethod) {}
                    }
                    int count = length instanceof Number ? ((Number) length).intValue() : 0;
                    for (int i = 0; i < count; i++) {
                        Object selected = invoke(group, "isTrackSelected", new Class<?>[]{int.class}, i);
                        if (Boolean.TRUE.equals(selected)) {
                            Object format = invoke(group, "getTrackFormat", new Class<?>[]{int.class}, i);
                            String mime = stringValue(format, "sampleMimeType");
                            String codecs = stringValue(format, "codecs");
                            String result = codecName(mime, codecs);
                            if (!"—".equals(result)) return result;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Older Media3 revisions expose a slightly different Tracks surface.
        }
        try {
            Object format = invokeNoArgs(player, "getVideoFormat");
            return codecName(stringValue(format, "sampleMimeType"), stringValue(format, "codecs"));
        } catch (Throwable ignored) {
            return "—";
        }
    }

    private static String codecName(String mime, String codecs) {
        String value = ((mime == null ? "" : mime) + " " + (codecs == null ? "" : codecs))
                .toLowerCase(java.util.Locale.US);
        if (value.contains("av01") || value.contains("av1")) return "AV1";
        if (value.contains("vp09") || value.contains("vp9")) return "VP9";
        if (value.contains("avc") || value.contains("h264")) return "AVC";
        if (value.contains("hev") || value.contains("h265")) return "HEVC";
        if (value.contains("mp4v")) return "MP4V";
        if (value.contains("vp08") || value.contains("vp8")) return "VP8";
        return "—";
    }

    /** Read the playback speed carried by Media3 LoadControl.Parameters. */
    private static float readPlaybackSpeed(Object parameters) {
        if (parameters == null) return 1f;
        Class<?> cursor = parameters.getClass();
        Field fallback = null;
        while (cursor != null) {
            for (Field field : cursor.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                if ("playbackSpeed".equals(field.getName())) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(parameters);
                        if (value instanceof Number) {
                            float speed = ((Number) value).floatValue();
                            return validSpeed(speed) ? speed : 1f;
                        }
                    } catch (Throwable ignored) {}
                }
                if (field.getType() == float.class || field.getType() == Float.class) {
                    if (fallback == null) fallback = field;
                }
            }
            cursor = cursor.getSuperclass();
        }
        if (fallback != null) {
            try {
                fallback.setAccessible(true);
                float speed = ((Number) fallback.get(parameters)).floatValue();
                if (validSpeed(speed)) return speed;
            } catch (Throwable ignored) {}
        }
        return 1f;
    }

    /** Read the displayed speed for the details panel without relying on private player internals. */
    private static float readPlayerPlaybackSpeed(Object player) {
        if (player == null) return 1f;
        try {
            Object playbackParameters = invokeNoArgs(player, "getPlaybackParameters");
            Object value = readField(playbackParameters, "speed");
            if (value instanceof Number) {
                float speed = ((Number) value).floatValue();
                return validSpeed(speed) ? speed : 1f;
            }
        } catch (Throwable ignored) {
        }
        return 1f;
    }

    private static boolean validSpeed(float speed) {
        return speed > 0f && !Float.isNaN(speed) && !Float.isInfinite(speed);
    }

    private static String formatSeconds(double seconds) {
        if (Math.abs(seconds - Math.rint(seconds)) < 0.05d) {
            return String.format(java.util.Locale.US, "%.0fs", seconds);
        }
        return String.format(java.util.Locale.US, "%.1fs", seconds);
    }

    private static String formatSpeed(float speed) {
        return String.format(java.util.Locale.US, "%.2gx", speed)
                .replaceAll("\\.?0+x$", "x");
    }

    private static double readForwardBufferSeconds(Object player) {
        if (player == null) return -1d;
        try {
            Object current = invokeNoArgs(player, "getCurrentPosition");
            Object buffered = invokeNoArgs(player, "getBufferedPosition");
            if (!(current instanceof Number) || !(buffered instanceof Number)) return -1d;
            long currentMs = ((Number) current).longValue();
            long bufferedMs = ((Number) buffered).longValue();
            if (bufferedMs < currentMs || bufferedMs == Long.MAX_VALUE) return 0d;
            return Math.max(0d, (bufferedMs - currentMs) / 1000d);
        } catch (Throwable ignored) {
            return -1d;
        }
    }

    private static Object invokeNoArgs(Object target, String name) throws Exception {
        if (target == null) return null;
        Method method = findMethod(target.getClass(), name);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        if (target == null) return null;
        Method method = target.getClass().getMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static Method findMethod(Class<?> type, String name) throws NoSuchMethodException {
        Class<?> cursor = type;
        while (cursor != null) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == 0) return method;
            }
            cursor = cursor.getSuperclass();
        }
        throw new NoSuchMethodException(name);
    }

    private static String stringValue(Object target, String fieldName) {
        if (target == null) return null;
        try {
            Object value = readField(target, fieldName);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable ignored) {
            try {
                Object value = invokeNoArgs(target, "get" +
                        Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1));
                return value == null ? null : String.valueOf(value);
            } catch (Throwable ignoredAgain) {
                return null;
            }
        }
    }

    private static boolean samePeriod(Object left, Object right) {
        return left == right || (left != null && left.equals(right));
    }

    private static final class BufferState {
        Object periodIdentity;
        final IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        BufferState(Object periodIdentity) { this.periodIdentity = periodIdentity; }
    }

    private static Context getContext() {
        Context context = appContext;
        if (context != null) return context;
        try { return Utils.getContext(); } catch (Throwable ignored) { return null; }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Object readField(Object target, String name) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static long readLongField(Object target, String name) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.getLong(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static TextView label(Context context, String value, float size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }
}
