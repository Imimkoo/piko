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
import android.view.MotionEvent;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;

/**
 * Shared Ibrahim pre-buffer policy for every Media3 DefaultLoadControl instance used by X.
 * A compact chip is attached to each in-player PlayerView and reports only the player's
 * actual forward-buffer duration. A short tap adds one second to both thresholds; a one-second
 * press opens the two-slider control panel.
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

    /**
     * Restore Ibrahim's compact chip to the video surface. The hook is installed on every
     * Media3 PlayerView.setPlayer call so timeline, fullscreen and vertical-feed players are covered.
     */
    public static void attachPlayerView(Object candidate) {
        if (!(candidate instanceof FrameLayout)) return;
        FrameLayout playerView = (FrameLayout) candidate;
        Context context = playerView.getContext();
        if (context == null) return;

        Context applicationContext = context.getApplicationContext();
        appContext = applicationContext != null ? applicationContext : context;

        synchronized (ATTACHED_VIEWS) {
            if (Boolean.TRUE.equals(ATTACHED_VIEWS.get(playerView))) return;
            ATTACHED_VIEWS.put(playerView, Boolean.FALSE);
        }
        scheduleChipInstall(playerView, context, 0);
    }

    private static void scheduleChipInstall(FrameLayout playerView, Context context, int attempt) {
        if (!playerView.isAttachedToWindow()) {
            if (attempt < 40) {
                playerView.postDelayed(() -> scheduleChipInstall(playerView, context, attempt + 1), 250L);
            } else {
                synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.remove(playerView); }
            }
            return;
        }

        View existing = playerView.findViewWithTag("ibrahim-live-buffer-chip");
        if (existing != null) {
            synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.put(playerView, Boolean.TRUE); }
            return;
        }

        try {
            TextView chip = new TextView(context);
            chip.setTag("ibrahim-live-buffer-chip");
            chip.setText("—");
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            chip.setTextColor(Color.WHITE);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setIncludeFontPadding(false);
            chip.setMinWidth(dp(context, 42));
            chip.setMinHeight(dp(context, 26));
            chip.setMaxWidth(dp(context, 58));
            chip.setPadding(dp(context, 6), 0, dp(context, 6), 0);
            chip.setElevation(dp(context, 7));

            GradientDrawable background = new GradientDrawable();
            background.setColor(0xE619202B);
            background.setCornerRadius(dp(context, 14));
            background.setStroke(dp(context, 1), 0x8867D5C4);
            chip.setBackground(background);
            chip.setContentDescription(
                    "زر البفر: ضغطة واحدة تزيد البفر الأمامي والاستئناف ثانية، والضغط لمدة ثانية يفتح لوحة التحكم");

            chip.setOnClickListener(view -> incrementBufferSettings(context));

            Handler mainHandler = new Handler(Looper.getMainLooper());
            final boolean[] longPressTriggered = {false};
            Runnable longPress = () -> {
                if (!chip.isPressed() || !chip.isAttachedToWindow()) return;
                longPressTriggered[0] = true;
                chip.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                showPanel(context);
            };
            chip.setOnTouchListener((view, event) -> {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        longPressTriggered[0] = false;
                        view.setPressed(true);
                        mainHandler.removeCallbacks(longPress);
                        mainHandler.postDelayed(longPress, 1000L);
                        return true;
                    case MotionEvent.ACTION_UP:
                        mainHandler.removeCallbacks(longPress);
                        view.setPressed(false);
                        if (!longPressTriggered[0]) view.performClick();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        mainHandler.removeCallbacks(longPress);
                        view.setPressed(false);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (event.getX() < 0 || event.getY() < 0 ||
                                event.getX() > view.getWidth() || event.getY() > view.getHeight()) {
                            mainHandler.removeCallbacks(longPress);
                        }
                        return true;
                    default:
                        return true;
                }
            });

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 28),
                    Gravity.TOP | Gravity.END);
            params.topMargin = dp(context, 8);
            params.setMarginEnd(dp(context, 8));
            playerView.addView(chip, params);
            chip.bringToFront();

            synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.put(playerView, Boolean.TRUE); }

            Runnable updater = new Runnable() {
                @Override public void run() {
                    if (!chip.isAttachedToWindow()) return;
                    try {
                        Object player = invokeNoArgs(playerView, "getPlayer");
                        double bufferedSeconds = readForwardBufferSeconds(player);
                        String value = bufferedSeconds < 0 ? "—" : formatSeconds(bufferedSeconds);
                        if (!value.contentEquals(chip.getText())) chip.setText(value);
                    } catch (Throwable error) {
                        chip.setText("—");
                        Log.d(TAG, "Live buffer telemetry is not available yet", error);
                    }
                    chip.postDelayed(this, 400L);
                }
            };
            chip.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    view.removeCallbacks(updater);
                    view.post(updater);
                }
                @Override public void onViewDetachedFromWindow(View view) {
                    view.removeCallbacks(updater);
                    mainHandler.removeCallbacks(longPress);
                }
            });
            chip.requestLayout();
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach Ibrahim's compact video-surface chip", error);
            synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.remove(playerView); }
            if (attempt < 40) {
                playerView.postDelayed(() -> scheduleChipInstall(playerView, context, attempt + 1), 250L);
            }
        }
    }

    /** A short press increases both thresholds by one second and keeps their hysteresis gap. */
    private static void incrementBufferSettings(Context context) {
        try {
            SharedPreferences preferences = preferences(context);
            int currentTarget = preferences.getInt(TARGET, 3);
            int currentResume = preferences.getInt(RESUME, 2);

            // A zero target means native/unbounded loading; the first tap starts from
            // the standard 3s/2s preset and advances it to 4s/3s.
            int baseTarget = currentTarget <= 0 ? 3 : currentTarget;
            int nextTarget = Math.min(120, baseTarget + 1);
            int nextResume = Math.min(60, Math.max(0, currentResume) + 1);
            if (nextTarget > 0 && nextResume >= nextTarget) nextResume = nextTarget - 1;

            preferences.edit()
                    .putInt(TARGET, nextTarget)
                    .putInt(RESUME, nextResume)
                    .apply();

            synchronized (STATE_LOCK) {
                for (BufferState state : POLICIES.values()) {
                    if (state != null) state.policy.reset();
                }
            }

            String message = "البفر الأمامي " + nextTarget + " ث · الاستئناف " + nextResume + " ث";
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
        } catch (Throwable error) {
            Log.w(TAG, "Could not increase Ibrahim buffer thresholds", error);
            Toast.makeText(context, "تعذر تعديل البفر", Toast.LENGTH_SHORT).show();
        }
    }

    private static void showPanel(Context context) {
        try {
            SharedPreferences preferences = preferences(context);
            LinearLayout content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            int horizontal = dp(context, 20);
            content.setPadding(horizontal, dp(context, 10), horizontal, dp(context, 8));

            int savedTarget = Math.max(0, Math.min(120, preferences.getInt(TARGET, 3)));
            int savedResume = Math.max(0, Math.min(60, preferences.getInt(RESUME, 2)));
            TextView description = label(context,
                    "يظهر البفر الفعلي داخل زر المشغل، وتُطبّق القيم على أوضاع مشاهدة الفيديو المختلفة.",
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
