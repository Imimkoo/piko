package app.morphe.extension.newx.misc;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;

/**
 * Ibrahim's Timeline-only pre-buffer control.
 *
 * <p>The bytecode hook is inserted into X's {@code com.x.media.playback.exoplayerpool.g.b(v0)}
 * method. That class is the app's Timeline LoadControl adapter; Failover players use a separate
 * DefaultLoadControl path and are not changed.</p>
 */
public final class IbrahimBufferControl {
    private static final String TAG = "IbrahimBufferControl";
    private static final String PREFS = "ibrahim_x_buffer_control";
    private static final String ENABLED = "enabled";
    private static final String TARGET = "target_seconds";
    private static final String RESUME = "resume_seconds";
    private static final String STABILITY = "stability_ms";

    private static final Object STATE_LOCK = new Object();
    private static final Map<Object, BufferState> POLICIES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ViewGroup, Boolean> ATTACHED_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context appContext;
    private static volatile long lastBufferedUs = -1L;
    private static volatile boolean lastThrottled;

    private IbrahimBufferControl() {
    }

    /**
     * Called at the start of the Timeline LoadControl's shouldContinueLoading method.
     * Returns true only when the policy requires X to pause additional media requests.
     */
    public static boolean shouldThrottle(Object loadingParameters) {
        try {
            if (loadingParameters == null) return false;
            Context context = getContext();
            if (context == null) return false;

            Object playerIdentity = readField(loadingParameters, "a");
            Object periodIdentity = readField(loadingParameters, "c");
            if (playerIdentity == null) return false;
            long bufferedUs = readLongField(loadingParameters, "d");
            lastBufferedUs = Math.max(0L, bufferedUs);

            SharedPreferences preferences = preferences(context);
            boolean enabled = preferences.getBoolean(ENABLED, true);
            int target = preferences.getInt(TARGET, 3);
            int resume = preferences.getInt(RESUME, 2);
            int stability = preferences.getInt(STABILITY, 500);

            final boolean throttled;
            synchronized (STATE_LOCK) {
                BufferState state = POLICIES.get(playerIdentity);
                if (state == null) {
                    state = new BufferState(periodIdentity);
                    POLICIES.put(playerIdentity, state);
                } else if (!samePeriod(state.periodIdentity, periodIdentity)) {
                    // ExoPlayer reuses the analytics identity for the next media item. Never
                    // carry a previous item's throttled state into a newly selected period.
                    state.periodIdentity = periodIdentity;
                    state.policy.reset();
                }
                throttled = state.policy.shouldThrottle(
                        bufferedUs,
                        enabled,
                        target,
                        resume,
                        stability,
                        SystemClock.elapsedRealtime());
            }
            lastThrottled = throttled;
            return throttled;
        } catch (Throwable error) {
            // A diagnostics/settings failure must never break X's native playback path.
            Log.w(TAG, "Could not evaluate the Timeline buffer policy; using native LoadControl", error);
            return false;
        }
    }

    /**
     * Called after X binds an ExoPlayer to its in-app PlayerView. The control is inserted into
     * the PlayerView itself, so it is recycled together with the player rather than floating
     * above the application window.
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
            ATTACHED_VIEWS.put(playerView, Boolean.TRUE);
        }

        try {
            TextView button = new TextView(context);
            button.setText("إبراهيم");
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            button.setTextColor(Color.WHITE);
            button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            button.setGravity(Gravity.CENTER);
            button.setSingleLine(true);
            button.setPadding(dp(context, 11), 0, dp(context, 11), 0);
            button.setMinHeight(dp(context, 32));
            button.setElevation(dp(context, 7));
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xE619202B);
            background.setCornerRadius(dp(context, 18));
            background.setStroke(dp(context, 1), 0x66FFFFFF);
            button.setBackground(background);
            button.setContentDescription("إعدادات التحكم في البفر من إبراهيم");
            button.setOnClickListener(view -> showPanel(context));

            if (playerView instanceof FrameLayout) {
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        dp(context, 34),
                        Gravity.TOP | Gravity.END);
                params.topMargin = dp(context, 10);
                params.setMarginEnd(dp(context, 10));
                ((FrameLayout) playerView).addView(button, params);
            } else {
                playerView.addView(button, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        dp(context, 34)));
            }
            button.bringToFront();
        } catch (Throwable error) {
            synchronized (ATTACHED_VIEWS) {
                ATTACHED_VIEWS.remove(playerView);
            }
            Log.w(TAG, "Could not attach Ibrahim's in-player control", error);
        }
    }

    private static void showPanel(Context context) {
        try {
            SharedPreferences preferences = preferences(context);
            LinearLayout content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            int horizontal = dp(context, 20);
            content.setPadding(horizontal, dp(context, 8), horizontal, dp(context, 8));

            TextView description = label(context,
                    "تحكم فعلي في التحميل المسبق لفيديوهات الخط الزمني. لا يغيّر الترميز أو الصوت.",
                    13, 0xFFB8C1CE, false);
            content.addView(description);

            CheckBox enabled = new CheckBox(context);
            enabled.setText("تفعيل التحكم في التحميل المسبق");
            enabled.setTextColor(Color.WHITE);
            enabled.setTextSize(14);
            enabled.setChecked(preferences.getBoolean(ENABLED, true));
            content.addView(enabled);

            int savedTarget = Math.max(0, Math.min(120, preferences.getInt(TARGET, 3)));
            int savedResume = Math.max(0, Math.min(60, preferences.getInt(RESUME, 2)));
            int savedStability = Math.max(0, Math.min(20, preferences.getInt(STABILITY, 500) / 250));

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
            resumeParams.topMargin = dp(context, 10);
            content.addView(resumeLabel, resumeParams);
            content.addView(resumeSeek);

            TextView stabilityLabel = label(context, "", 14, Color.WHITE, false);
            SeekBar stabilitySeek = new SeekBar(context);
            stabilitySeek.setMax(20);
            stabilitySeek.setProgress(savedStability);
            LinearLayout.LayoutParams stabilityParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stabilityParams.topMargin = dp(context, 10);
            content.addView(stabilityLabel, stabilityParams);
            content.addView(stabilitySeek);

            TextView currentStatus = label(context, currentStatusText(context), 12, 0xFFB8C1CE, false);
            LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            statusParams.topMargin = dp(context, 14);
            content.addView(currentStatus, statusParams);

            Runnable updateLabels = () -> {
                int target = targetSeek.getProgress();
                targetLabel.setText("الحد الأقصى للبفر: " +
                        (target == 0 ? "غير محدود" : target + " ثانية"));
                int resume = resumeSeek.getProgress();
                resumeLabel.setText("استئناف التحميل عند: " + resume + " ثانية");
                stabilityLabel.setText("فترة الثبات قبل الاستئناف: " +
                        String.format(java.util.Locale.US, "%.2f", stabilitySeek.getProgress() * 0.25f)
                        + " ثانية");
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
                    updateLabels.run();
                }
            });
            stabilitySeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    updateLabels.run();
                }
            });
            updateLabels.run();

            AlertDialog dialog = new AlertDialog.Builder(context)
                    .setTitle("إبراهيم — التحكم في البفر")
                    .setView(content)
                    .setNegativeButton("إغلاق", null)
                    .setPositiveButton("حفظ", (which, buttonIndex) -> {
                        int target = targetSeek.getProgress();
                        int resume = resumeSeek.getProgress();
                        if (target > 0) resume = Math.min(resume, target - 1);
                        preferences.edit()
                                .putBoolean(ENABLED, enabled.isChecked())
                                .putInt(TARGET, target)
                                .putInt(RESUME, resume)
                                .putInt(STABILITY, stabilitySeek.getProgress() * 250)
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

    private static boolean samePeriod(Object left, Object right) {
        return left == right || (left != null && left.equals(right));
    }

    private static final class BufferState {
        Object periodIdentity;
        final IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        BufferState(Object periodIdentity) {
            this.periodIdentity = periodIdentity;
        }
    }

    private static String currentStatusText(Context context) {
        if (lastBufferedUs < 0L) return "حالة البفر: لم تصل قراءة من المشغل بعد";
        return "آخر قراءة للبفر: " + String.format(java.util.Locale.US, "%.2f", lastBufferedUs / 1_000_000.0)
                + " ثانية | " + (lastThrottled ? "التحميل متوقف عند الحد" : "التحميل مسموح");
    }

    private static TextView label(Context context, String value, float size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private static Context getContext() {
        Context context = appContext;
        if (context != null) return context;
        try {
            return Utils.getContext();
        } catch (Throwable ignored) {
            return null;
        }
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

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }
}
