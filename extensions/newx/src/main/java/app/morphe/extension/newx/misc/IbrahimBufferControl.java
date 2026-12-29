package app.morphe.extension.newx.misc;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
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

    /**
     * Insert Ibrahim's live-buffer button beside X's native playback-speed control.
     * No overlay is added to the video surface: the button is a sibling of the speed
     * control inside the same native control row.
     */
    public static void attachPlayerView(Object candidate) {
        if (!(candidate instanceof ViewGroup)) return;
        ViewGroup playerView = (ViewGroup) candidate;
        Context context = playerView.getContext();
        if (context == null) return;

        Context applicationContext = context.getApplicationContext();
        appContext = applicationContext != null ? applicationContext : context;

        synchronized (ATTACHED_VIEWS) {
            if (ATTACHED_VIEWS.containsKey(playerView)) return;
            ATTACHED_VIEWS.put(playerView, Boolean.FALSE);
        }
        scheduleControlRowInstall(playerView, context, 0);
    }

    private static void scheduleControlRowInstall(ViewGroup playerView, Context context, int attempt) {
        if (!playerView.isAttachedToWindow() && attempt > 0) {
            if (attempt < 30) {
                playerView.postDelayed(() -> scheduleControlRowInstall(playerView, context, attempt + 1), 400L);
            } else {
                synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.remove(playerView); }
            }
            return;
        }

        View speedButton = findSpeedControlNearPlayerView(playerView);
        if (speedButton == null || !(speedButton.getParent() instanceof ViewGroup)) {
            if (attempt < 30) {
                playerView.postDelayed(() -> scheduleControlRowInstall(playerView, context, attempt + 1), 400L);
            } else {
                synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.remove(playerView); }
                Log.w(TAG, "X playback-speed control was not found; no floating fallback was added");
            }
            return;
        }

        ViewGroup controlRow = (ViewGroup) speedButton.getParent();
        try {
            TextView chip = createNativeStyleBufferButton(context, speedButton);
            chip.setText("—");
            chip.setContentDescription("البفر الفعلي — اضغط لفتح إعدادات إبراهيم");
            chip.setOnClickListener(view -> showPanel(context));

            ViewGroup.LayoutParams params = cloneLayoutParams(speedButton.getLayoutParams());
            if (params.width == ViewGroup.LayoutParams.MATCH_PARENT) {
                params.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            }
            if (params.height == ViewGroup.LayoutParams.MATCH_PARENT) {
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            }
            int index = controlRow.indexOfChild(speedButton);
            controlRow.addView(chip, Math.max(0, index + 1), params);
            chip.setVisibility(speedButton.getVisibility());

            synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.put(playerView, Boolean.TRUE); }

            Runnable updater = new Runnable() {
                @Override public void run() {
                    if (!chip.isAttachedToWindow()) return;
                    try {
                        Object player = invokeNoArgs(playerView, "getPlayer");
                        double bufferedSeconds = readForwardBufferSeconds(player);
                        String value = bufferedSeconds < 0 ? "—" : formatSeconds(bufferedSeconds);
                        if (!value.contentEquals(chip.getText())) chip.setText(value);
                        if (speedButton.getParent() == controlRow) {
                            chip.setVisibility(speedButton.getVisibility());
                            chip.setEnabled(speedButton.isEnabled());
                        }
                    } catch (Throwable error) {
                        chip.setText("—");
                        Log.d(TAG, "Live buffer telemetry is not available yet", error);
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
            chip.requestLayout();
            controlRow.requestLayout();
        } catch (Throwable error) {
            Log.w(TAG, "Could not insert Ibrahim's buffer button beside playback speed", error);
            synchronized (ATTACHED_VIEWS) { ATTACHED_VIEWS.remove(playerView); }
            if (attempt < 30) {
                playerView.postDelayed(() -> scheduleControlRowInstall(playerView, context, attempt + 1), 400L);
            }
        }
    }

    /**
     * X may host its playback-speed action in a sibling control overlay rather than
     * inside Media3 PlayerView. Search the PlayerView first, then its nearest ancestors.
     */
    private static View findSpeedControlNearPlayerView(ViewGroup playerView) {
        ViewGroup cursor = playerView;
        for (int level = 0; level < 5 && cursor != null; level++) {
            View found = findSpeedControl(cursor);
            if (found != null) return found;
            android.view.ViewParent parent = cursor.getParent();
            cursor = parent instanceof ViewGroup ? (ViewGroup) parent : null;
        }
        return null;
    }

    /** Find X's playback-speed button by its resource name, accessibility label, or 1x text. */
    private static View findSpeedControl(View root) {
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        View best = null;
        int bestScore = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            int score = speedControlScore(child);
            if (score > bestScore) {
                best = child;
                bestScore = score;
            }
            View nested = findSpeedControl(child);
            if (nested != null) {
                int nestedScore = speedControlScore(nested);
                if (nestedScore > bestScore) {
                    best = nested;
                    bestScore = nestedScore;
                }
            }
        }
        return best;
    }

    private static int speedControlScore(View view) {
        if (view == null || view.getContentDescription() != null &&
                String.valueOf(view.getContentDescription()).contains("البفر الفعلي")) return 0;
        String resource = resourceEntryName(view).toLowerCase(java.util.Locale.US);
        if (resource.contains("playback_speed") || resource.contains("playbackspeed") ||
                resource.equals("exo_playback_speed") || resource.endsWith("_speed")) return 120;
        String description = view.getContentDescription() == null ? "" :
                String.valueOf(view.getContentDescription()).toLowerCase(java.util.Locale.US);
        if (description.contains("playback speed") || description.contains("speed control") ||
                description.contains("سرعة التشغيل") || description.equals("السرعة")) return 110;
        String text = view instanceof TextView ? String.valueOf(((TextView) view).getText()).trim() : "";
        if (text.matches("(?i)\\d+(?:[.,]\\d+)?\\s*[x×]")) return 100;
        return 0;
    }

    private static String resourceEntryName(View view) {
        try {
            int id = view.getId();
            if (id == View.NO_ID) return "";
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static TextView createNativeStyleBufferButton(Context context, View reference) {
        TextView button = new TextView(context);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setMinWidth(dp(context, 42));
        button.setMinHeight(dp(context, 40));
        button.setPadding(dp(context, 7), 0, dp(context, 7), 0);
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        if (reference instanceof TextView) {
            TextView textReference = (TextView) reference;
            button.setTextColor(textReference.getTextColors());
            button.setTextSize(TypedValue.COMPLEX_UNIT_PX, textReference.getTextSize());
            button.setTypeface(textReference.getTypeface());
            button.setGravity(textReference.getGravity());
            button.setIncludeFontPadding(textReference.getIncludeFontPadding());
            button.setPadding(
                    textReference.getPaddingLeft(), textReference.getPaddingTop(),
                    textReference.getPaddingRight(), textReference.getPaddingBottom());
            button.setMinWidth(Math.max(dp(context, 38), textReference.getMinimumWidth()));
            button.setMinHeight(Math.max(dp(context, 36), textReference.getMinimumHeight()));
        } else {
            button.setPadding(
                    reference.getPaddingLeft(), reference.getPaddingTop(),
                    reference.getPaddingRight(), reference.getPaddingBottom());
            button.setMinWidth(Math.max(dp(context, 42), reference.getMinimumWidth()));
            button.setMinHeight(Math.max(dp(context, 40), reference.getMinimumHeight()));
        }

        if (reference.getBackground() != null) {
            android.graphics.drawable.Drawable.ConstantState state =
                    reference.getBackground().getConstantState();
            if (state != null) button.setBackground(state.newDrawable().mutate());
            else button.setBackground(reference.getBackground().mutate());
        }
        if (android.os.Build.VERSION.SDK_INT >= 23 && reference.getForeground() != null) {
            android.graphics.drawable.Drawable.ConstantState state =
                    reference.getForeground().getConstantState();
            if (state != null) button.setForeground(state.newDrawable().mutate());
        }
        button.setElevation(reference.getElevation());
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    private static ViewGroup.LayoutParams cloneLayoutParams(ViewGroup.LayoutParams source) {
        if (source == null) {
            return new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        try {
            Constructor<?> constructor = source.getClass().getConstructor(ViewGroup.LayoutParams.class);
            return (ViewGroup.LayoutParams) constructor.newInstance(source);
        } catch (Throwable ignored) {
            if (source instanceof ViewGroup.MarginLayoutParams) {
                return new ViewGroup.MarginLayoutParams((ViewGroup.MarginLayoutParams) source);
            }
            return new ViewGroup.LayoutParams(source.width, source.height);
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
