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

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;

/**
 * Ibrahim's two-threshold video buffer control for both X Timeline and Failover players.
 *
 * The compact in-player chip reports only live buffered-ahead seconds. Codec and effective
 * speed-adjusted thresholds remain available in the expanded control panel.
 */
public final class IbrahimBufferControl {
    private static final String TAG = "IbrahimBufferControl";
    private static final String PREFS = "ibrahim_x_buffer_control";
    private static final String TARGET = "target_seconds";
    private static final String RESUME = "resume_seconds";

    private static final Object STATE_LOCK = new Object();
    private static final Map<Object, BufferState> POLICIES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ViewGroup, PlayerViewState> PLAYER_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context appContext;
    private static volatile long lastBufferedMs = -1L;
    private static volatile String lastCodec = "—";
    private static volatile boolean lastThrottled;
    private static volatile float lastPlaybackSpeed = 1.0f;

    private IbrahimBufferControl() {
    }

    /**
     * Hooked at the entry of X's Timeline and Failover LoadControl adapters.
     * The original native LoadControl continues unchanged until the target is reached.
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
            SharedPreferences preferences = preferences(context);
            int baseTarget = preferences.getInt(TARGET, 3);
            int baseResume = preferences.getInt(RESUME, 2);
            double target = IbrahimBufferPolicy.effectiveSeconds(baseTarget, lastPlaybackSpeed);
            double resume = IbrahimBufferPolicy.effectiveSeconds(baseResume, lastPlaybackSpeed);

            final boolean throttled;
            synchronized (STATE_LOCK) {
                BufferState state = POLICIES.get(playerIdentity);
                if (state == null) {
                    state = new BufferState(periodIdentity);
                    POLICIES.put(playerIdentity, state);
                } else if (!samePeriod(state.periodIdentity, periodIdentity)) {
                    // A pooled ExoPlayer can move to a different media period. Start that item
                    // with a clean hysteresis state rather than inheriting the previous video.
                    state.periodIdentity = periodIdentity;
                    state.policy.reset();
                }
                throttled = state.policy.shouldThrottle(bufferedUs, target, resume);
            }
            lastBufferedMs = Math.max(0L, bufferedUs / 1_000L);
            lastThrottled = throttled;
            return throttled;
        } catch (Throwable error) {
            // Fail open: an extension/settings problem must never break X's native playback.
            Log.w(TAG, "Could not evaluate Ibrahim buffer policy; using native LoadControl", error);
            return false;
        }
    }

    /**
     * X's vertical swipe path creates a stock DefaultLoadControl instead of its Timeline
     * adapter. Replace that one Failover LoadControl with the same native X adapter used by
     * Timeline. If construction fails, preserve and return X's original instance.
     */
    public static Object wrapFailoverLoadControl(Object mediaConfig, Object originalLoadControl) {
        if (mediaConfig == null || originalLoadControl == null) return originalLoadControl;
        try {
            Class<?> adapterClass = Class.forName("com.x.media.playback.exoplayerpool.g");
            Class<?> configClass = Class.forName("com.x.media.playback.fs.a");
            Constructor<?> constructor = adapterClass.getConstructor(configClass);
            return constructor.newInstance(mediaConfig);
        } catch (Throwable error) {
            Log.w(TAG, "Could not wrap X Failover LoadControl; keeping the native instance", error);
            return originalLoadControl;
        }
    }

    /**
     * Called after X binds an ExoPlayer to its pooled Media3 PlayerView.
     * The pill is a child of that PlayerView, not a window overlay.
     */
    public static void attachPlayerView(Object candidate) {
        if (!(candidate instanceof ViewGroup)) return;
        ViewGroup playerView = (ViewGroup) candidate;
        Context context = playerView.getContext();
        if (context == null) return;

        Context applicationContext = context.getApplicationContext();
        appContext = applicationContext != null ? applicationContext : context;

        PlayerViewState state;
        synchronized (PLAYER_VIEWS) {
            state = PLAYER_VIEWS.get(playerView);
            if (state == null) {
                try {
                    state = createPlayerViewState(playerView, context);
                    PLAYER_VIEWS.put(playerView, state);
                } catch (Throwable error) {
                    Log.w(TAG, "Could not attach Ibrahim's in-player status control", error);
                    return;
                }
            }
        }
        state.refreshNow();
        state.start();
    }

    private static PlayerViewState createPlayerViewState(ViewGroup playerView, Context context) {
        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(context, 5), dp(context, 2), dp(context, 5), dp(context, 2));
        pill.setMinimumWidth(dp(context, 36));
        pill.setMinimumHeight(dp(context, 26));
        pill.setElevation(dp(context, 6));
        pill.setContentDescription("إبراهيم — البفر الفعلي");

        GradientDrawable background = new GradientDrawable();
        background.setColor(0xE6121D2B);
        background.setCornerRadius(dp(context, 14));
        background.setStroke(dp(context, 1), 0x8849DDF5);
        pill.setBackground(background);

        TextView status = new TextView(context);
        status.setText("0.0s");
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        status.setTextColor(Color.WHITE);
        status.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        status.setSingleLine(true);
        status.setGravity(Gravity.CENTER);
        status.setIncludeFontPadding(false);
        pill.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pill.setOnClickListener(view -> showPanel(context));

        if (playerView instanceof FrameLayout) {
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(context, 26),
                    Gravity.TOP | Gravity.END);
            params.topMargin = dp(context, 8);
            params.setMarginEnd(dp(context, 8));
            ((FrameLayout) playerView).addView(pill, params);
        } else {
            playerView.addView(pill, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 26)));
        }
        pill.bringToFront();

        PlayerViewState state = new PlayerViewState(playerView, status, pill);
        playerView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                state.start();
            }

            @Override public void onViewDetachedFromWindow(View view) {
                state.stop();
            }
        });
        return state;
    }

    private static final class PlayerViewState implements Runnable {
        final ViewGroup playerView;
        final TextView status;
        final View button;
        Object player;
        boolean scheduled;

        PlayerViewState(ViewGroup playerView, TextView status, View button) {
            this.playerView = playerView;
            this.status = status;
            this.button = button;
        }

        void start() {
            if (scheduled || !playerView.isAttachedToWindow()) return;
            scheduled = true;
            playerView.post(this);
        }

        void stop() {
            scheduled = false;
            playerView.removeCallbacks(this);
        }

        void refreshNow() {
            update();
        }

        @Override public void run() {
            if (!scheduled || !playerView.isAttachedToWindow()) {
                scheduled = false;
                return;
            }
            update();
            playerView.postDelayed(this, 350L);
        }

        private void update() {
            try {
                Object boundPlayer = invokeNoArgs(playerView, "getPlayer");
                if (boundPlayer != player) player = boundPlayer;
                if (player == null) {
                    status.setText("0.0s");
                    lastPlaybackSpeed = 1.0f;
                    lastCodec = "—";
                    button.setContentDescription("لا يوجد فيديو نشط");
                    return;
                }

                float speed = playbackSpeed(player);
                lastPlaybackSpeed = speed;

                long currentMs = invokeLong(player, "getCurrentPosition", 0L);
                long bufferedMs = invokeLong(player, "getBufferedPosition", currentMs);
                long aheadMs = Math.max(0L, bufferedMs - currentMs);
                String codec = videoCodec(player);

                status.setText(String.format(
                        java.util.Locale.US, "%.1fs", aheadMs / 1_000.0));
                button.setContentDescription(
                        "البفر الفعلي " +
                        String.format(java.util.Locale.US, "%.1f", aheadMs / 1_000.0) +
                        " ثانية · الترميز " + codec + " · سرعة التشغيل " +
                        String.format(java.util.Locale.US, "%.2f", speed) +
                        "×. اضغط للتحكم في البفر.");
                lastBufferedMs = aheadMs;
                lastCodec = codec;
            } catch (Throwable error) {
                Log.d(TAG, "Could not refresh live player status", error);
                status.setText("—");
            }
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
                    "تتحكم هذه القيم في فيديوهات المنشورات والتقليب العمودي.",
                    13, 0xFFB8C1CE, false);
            content.addView(description);

            int targetValue = Math.max(1, Math.min(60, preferences.getInt(TARGET, 3)));
            int resumeValue = Math.max(0, Math.min(targetValue - 1,
                    preferences.getInt(RESUME, 2)));

            TextView targetLabel = label(context, "", 14, Color.WHITE, true);
            SeekBar targetSeek = new SeekBar(context);
            targetSeek.setMax(60);
            targetSeek.setProgress(targetValue);
            content.addView(targetLabel);
            content.addView(targetSeek);

            TextView resumeLabel = label(context, "", 14, Color.WHITE, false);
            SeekBar resumeSeek = new SeekBar(context);
            resumeSeek.setMax(Math.max(0, targetValue - 1));
            resumeSeek.setProgress(resumeValue);
            LinearLayout.LayoutParams resumeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            resumeParams.topMargin = dp(context, 12);
            content.addView(resumeLabel, resumeParams);
            content.addView(resumeSeek);

            TextView status = label(context, currentStatusText(), 12, 0xFFB8C1CE, false);
            LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            statusParams.topMargin = dp(context, 12);
            content.addView(status, statusParams);

            Runnable updateLabels = () -> {
                int target = Math.max(1, targetSeek.getProgress());
                int resume = Math.min(resumeSeek.getProgress(), target - 1);
                targetLabel.setText("البفر الأمامي الأساسي عند 1×: " + target + " ثانية");
                resumeLabel.setText("بفر الاستئناف الأساسي عند 1×: " + resume + " ثانية");
            };
            targetSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progressValue, boolean fromUser) {
                    int target = Math.max(1, progressValue);
                    resumeSeek.setMax(Math.max(0, target - 1));
                    if (resumeSeek.getProgress() >= target) {
                        resumeSeek.setProgress(Math.max(0, target - 1));
                    }
                    updateLabels.run();
                }
            });
            resumeSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progressValue, boolean fromUser) {
                    updateLabels.run();
                }
            });
            updateLabels.run();

            AlertDialog dialog = new AlertDialog.Builder(context)
                    .setTitle("إبراهيم — التحكم في البفر")
                    .setView(content)
                    .setNegativeButton("إغلاق", null)
                    .setPositiveButton("حفظ", (which, buttonIndex) -> {
                        int target = Math.max(1, targetSeek.getProgress());
                        int resume = Math.min(resumeSeek.getProgress(), target - 1);
                        preferences.edit()
                                .putInt(TARGET, target)
                                .putInt(RESUME, resume)
                                .apply();
                        synchronized (STATE_LOCK) {
                            for (BufferState state : POLICIES.values()) {
                                if (state != null) state.policy.reset();
                            }
                        }
                        synchronized (PLAYER_VIEWS) {
                            for (PlayerViewState state : PLAYER_VIEWS.values()) {
                                if (state != null) state.refreshNow();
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

    private static String currentStatusText() {
        Context context = getContext();
        SharedPreferences preferences = context == null ? null : preferences(context);
        int baseTarget = preferences == null ? 3 : preferences.getInt(TARGET, 3);
        int baseResume = preferences == null ? 2 : preferences.getInt(RESUME, 2);
        float speed = lastPlaybackSpeed;
        double effectiveTarget = IbrahimBufferPolicy.effectiveSeconds(baseTarget, speed);
        double effectiveResume = IbrahimBufferPolicy.effectiveSeconds(baseResume, speed);

        String details =
                "السرعة الحالية: " +
                String.format(java.util.Locale.US, "%.2f", speed) +
                "× · حد البفر الأمامي: " +
                String.format(java.util.Locale.US, "%.1f", effectiveTarget) +
                " ثانية · حد الاستئناف: " +
                String.format(java.util.Locale.US, "%.1f", effectiveResume) +
                " ثانية";

        if (lastBufferedMs < 0L) {
            return details + " · لا توجد قراءة من مشغل الفيديو حتى الآن";
        }
        return details + " · البفر الفعلي: " +
                String.format(java.util.Locale.US, "%.1f", lastBufferedMs / 1_000.0) +
                " ثانية · الترميز: " + lastCodec +
                (lastThrottled ? " · التحميل متوقف عند الحد" : " · التحميل متاح");
    }

    private static float playbackSpeed(Object player) {
        try {
            Object parameters = invokeNoArgs(player, "getPlaybackParameters");
            Object value = readField(parameters, "speed");
            if (!(value instanceof Number)) {
                value = invokeNoArgs(parameters, "getSpeed");
            }
            if (value instanceof Number) {
                float speed = ((Number) value).floatValue();
                if (Float.isFinite(speed) && speed > 0.0f) {
                    return Math.max(0.25f, Math.min(4.0f, speed));
                }
            }
        } catch (Throwable error) {
            Log.d(TAG, "Could not read active playback speed; using 1x", error);
        }
        return 1.0f;
    }

    private static String videoCodec(Object player) {
        try {
            Object tracks = invokeNoArgs(player, "getCurrentTracks");
            Object groups = invokeNoArgs(tracks, "getGroups");
            if (!(groups instanceof Iterable)) return "—";
            for (Object group : (Iterable<?>) groups) {
                Object type = invokeNoArgs(group, "getType");
                if (!(type instanceof Number) || ((Number) type).intValue() != 2) continue;
                Object lengthValue = invokeNoArgs(group, "length");
                if (!(lengthValue instanceof Number)) {
                    lengthValue = invokeNoArgs(group, "getLength");
                }
                int length = lengthValue instanceof Number ? ((Number) lengthValue).intValue() : 0;
                for (int i = 0; i < length; i++) {
                    Object selected = invoke(group, "isTrackSelected", new Class<?>[]{int.class}, i);
                    if (!(selected instanceof Boolean) || !((Boolean) selected)) continue;
                    Object format = invoke(group, "getTrackFormat", new Class<?>[]{int.class}, i);
                    String codecs = stringField(format, "codecs");
                    String mime = stringField(format, "sampleMimeType");
                    String identifier = (codecs + " " + mime).toLowerCase(java.util.Locale.ROOT);
                    if (identifier.contains("av01") || identifier.contains("video/av01")) return "AV1";
                    if (identifier.contains("avc") || identifier.contains("video/avc")) return "H.264";
                    if (identifier.contains("hev") || identifier.contains("hvc") || identifier.contains("video/hevc")) return "HEVC";
                    if (identifier.contains("vp09") || identifier.contains("vp9")) return "VP9";
                    if (identifier.contains("dolby")) return "Dolby";
                    if (!codecs.isEmpty()) return codecs.toUpperCase(java.util.Locale.ROOT);
                    if (!mime.isEmpty()) return mime.replace("video/", "").toUpperCase(java.util.Locale.ROOT);
                }
            }
        } catch (Throwable ignored) {
            // Fall through to the format's native MIME identifier when possible.
        }
        return "—";
    }

    private static String stringField(Object target, String name) {
        try {
            Object value = readField(target, name);
            return value == null ? "" : String.valueOf(value);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Object invokeNoArgs(Object target, String name) throws Exception {
        return invoke(target, name, new Class<?>[0]);
    }

    private static Object invoke(Object target, String name, Class<?>[] parameterTypes, Object... args)
            throws Exception {
        if (target == null) return null;
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Method method = type.getDeclaredMethod(name, parameterTypes);
                method.setAccessible(true);
                return method.invoke(target, args);
            } catch (NoSuchMethodException ignored) {
                type = type.getSuperclass();
            }
        }
        Method method = target.getClass().getMethod(name, parameterTypes);
        return method.invoke(target, args);
    }

    private static long invokeLong(Object target, String name, long fallback) {
        try {
            Object value = invokeNoArgs(target, name);
            return value instanceof Number ? ((Number) value).longValue() : fallback;
        } catch (Throwable ignored) {
            return fallback;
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
