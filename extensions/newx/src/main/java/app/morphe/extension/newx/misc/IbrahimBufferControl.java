package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.LocaleManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.LocaleList;
import android.util.Log;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;

/**
 * Compact per-video buffer control overlay. The playback patch calls
 * {@link #adjustPlaybackThresholdUs(long, float, boolean)} at the two load-control threshold reads.
 */
public final class IbrahimBufferControl {
    private static final String PREFS_NAME = "ibrahim_video_buffer";
    private static final String FORWARD_MS = "forward_ms";
    private static final String RESUME_MS = "resume_ms";
    private static final int UNSET = -1;
    private static final String TAG = "IbrahimBuffer";
    private static volatile boolean loadControlHookReached;
    private static volatile String lastApplyStatus = "لم تصل بيانات المشغل بعد";
    private static volatile long lastForwardAppliedUs = -1L;
    private static volatile long lastResumeAppliedUs = -1L;

    private static final Map<Activity, OverlayState> STATES = new WeakHashMap<>();
    private static final Map<Object, long[]> BASE_THRESHOLDS = new WeakHashMap<>();
    private static boolean installed;

    private IbrahimBufferControl() {
    }

    /** Called once from the NewX application initialization hook. */
    public static synchronized void install() {
        if (installed) return;
        Context context = Utils.getContext();
        if (context == null) return;
        Context appContext = context.getApplicationContext();
        if (!(appContext instanceof Application application)) return;

        // X already ships Arabic resources. Set Arabic as the app's default only when the
        // user has not explicitly selected an app language.
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                LocaleManager localeManager = appContext.getSystemService(LocaleManager.class);
                if (localeManager != null && localeManager.getApplicationLocales().isEmpty()) {
                    localeManager.setApplicationLocales(LocaleList.forLanguageTags("ar"));
                }
            } catch (Throwable error) {
                Log.w(TAG, "Could not set the default app language to Arabic", error);
            }
        }

        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) { }

            @Override public void onActivityStarted(Activity activity) { }

            @Override public void onActivityResumed(Activity activity) {
                attachToActivity(activity);
            }

            @Override public void onActivityPaused(Activity activity) {
                detachFromActivity(activity);
            }

            @Override public void onActivityStopped(Activity activity) { }

            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }

            @Override public void onActivityDestroyed(Activity activity) {
                detachFromActivity(activity);
            }
        });
        installed = true;
    }

    /**
     * Overrides the two DefaultLoadControl startup thresholds while preserving the app's own
     * defaults when a value has not been entered. Values are stored in milliseconds; this method
     * receives and returns microseconds, matching ExoPlayer/Media3 load-control APIs.
     */
    public static long adjustPlaybackThresholdUs(
            long originalThresholdUs,
            float playbackSpeed,
            boolean rebuffering
    ) {
        try {
            Context context = Utils.getContext();
            if (context == null) return originalThresholdUs;
            SharedPreferences preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int configuredMs = preferences.getInt(rebuffering ? RESUME_MS : FORWARD_MS, UNSET);
            long resultUs = configuredMs >= 0 ? configuredMs * 1000L : originalThresholdUs;
            // The requested extra second applies only at 2.0x; returning to 1.0x never accumulates it.
            if (Math.abs(playbackSpeed - 2.0f) < 0.001f) resultUs += 1_000_000L;
            return Math.max(0L, resultUs);
        } catch (Throwable ignored) {
            return originalThresholdUs;
        }
    }

    /**
     * Updates the two X 12.53.0 Media3 DefaultLoadControl thresholds immediately before
     * shouldStartPlayback evaluates them. Field names are from the pinned target build.
     * Baselines are cached once per instance, so changing 1x/2x never accumulates seconds.
     */
    public static void applyLoadControlThresholds(Object loadControl, Object parameters) {
        if (loadControl == null || parameters == null) return;
        loadControlHookReached = true;
        try {
            // X 12.53.0 Media3 DefaultLoadControl: h/i = forward (remote/local),
            // j/k = resume-after-rebuffer (remote/local). The patch removes FINAL from
            // these instance fields before runtime so ART can observe their new values.
            Field forwardField = declaredField(loadControl.getClass(), "h");
            Field localForwardField = declaredField(loadControl.getClass(), "i");
            Field resumeField = declaredField(loadControl.getClass(), "j");
            Field localResumeField = declaredField(loadControl.getClass(), "k");
            // LoadControl.Parameters fields in this exact X build: e = speed, f = rebuffering.
            Field speedField = declaredField(parameters.getClass(), "e");
            Field rebufferField = declaredField(parameters.getClass(), "f");

            long[] base;
            synchronized (BASE_THRESHOLDS) {
                base = BASE_THRESHOLDS.get(loadControl);
                if (base == null) {
                    base = new long[]{
                            forwardField.getLong(loadControl),
                            localForwardField.getLong(loadControl),
                            resumeField.getLong(loadControl),
                            localResumeField.getLong(loadControl)
                    };
                    BASE_THRESHOLDS.put(loadControl, base);
                }
            }

            float speed = speedField.getFloat(parameters);
            rebufferField.getBoolean(parameters);
            Context context = Utils.getContext();
            int forwardMs = UNSET;
            int resumeMs = UNSET;
            if (context != null) {
                SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                forwardMs = prefs.getInt(FORWARD_MS, UNSET);
                resumeMs = prefs.getInt(RESUME_MS, UNSET);
            }

            long extraUs = Math.abs(speed - 2.0f) < 0.001f ? 1_000_000L : 0L;
            long forwardUs = Math.max(0L,
                    (forwardMs >= 0 ? forwardMs * 1000L : base[0]) + extraUs);
            long localForwardUs = Math.max(0L,
                    (forwardMs >= 0 ? forwardMs * 1000L : base[1]) + extraUs);
            long resumeUs = Math.max(0L,
                    (resumeMs >= 0 ? resumeMs * 1000L : base[2]) + extraUs);
            long localResumeUs = Math.max(0L,
                    (resumeMs >= 0 ? resumeMs * 1000L : base[3]) + extraUs);

            forwardField.setLong(loadControl, forwardUs);
            localForwardField.setLong(loadControl, localForwardUs);
            resumeField.setLong(loadControl, resumeUs);
            localResumeField.setLong(loadControl, localResumeUs);

            // Read back the fields. A successful UI save alone does not count as an applied value.
            if (forwardField.getLong(loadControl) != forwardUs ||
                    localForwardField.getLong(loadControl) != localForwardUs ||
                    resumeField.getLong(loadControl) != resumeUs ||
                    localResumeField.getLong(loadControl) != localResumeUs) {
                throw new IllegalStateException("Media3 did not retain the requested buffer thresholds");
            }
            lastForwardAppliedUs = forwardUs;
            lastResumeAppliedUs = resumeUs;
            lastApplyStatus = "تم تطبيق العتبات على المشغل";
        } catch (Throwable error) {
            lastApplyStatus = "تعذر تطبيق البفر: " + error.getClass().getSimpleName();
            Log.e(TAG, "Failed to apply X Media3 buffer thresholds", error);
        }
    }

    private static Field declaredField(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static synchronized void attachToActivity(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        detachFromActivity(activity);

        View content = activity.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup root)) return;

        FrameLayout overlay = new FrameLayout(activity);
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);
        overlay.setClickable(false);
        overlay.setFocusable(false);
        root.addView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        OverlayState state = new OverlayState(root, overlay);
        ViewTreeObserver observer = root.getViewTreeObserver();
        state.globalLayoutListener = () -> updateButtons(activity, state);
        state.scrollListener = () -> updateButtons(activity, state);
        observer.addOnGlobalLayoutListener(state.globalLayoutListener);
        observer.addOnScrollChangedListener(state.scrollListener);
        state.bufferRefresh = new Runnable() {
            @Override public void run() {
                if (STATES.get(activity) != state || !state.overlay.isAttachedToWindow()) return;
                updateButtons(activity, state);
                state.handler.postDelayed(this, 500L);
            }
        };
        STATES.put(activity, state);
        updateButtons(activity, state);
        state.handler.postDelayed(state.bufferRefresh, 250L);
    }

    private static synchronized void detachFromActivity(Activity activity) {
        OverlayState state = STATES.remove(activity);
        if (state == null) return;
        if (state.bufferRefresh != null) state.handler.removeCallbacks(state.bufferRefresh);
        ViewTreeObserver observer = state.root.getViewTreeObserver();
        if (observer.isAlive()) {
            if (state.globalLayoutListener != null) {
                observer.removeOnGlobalLayoutListener(state.globalLayoutListener);
            }
            if (state.scrollListener != null) observer.removeOnScrollChangedListener(state.scrollListener);
        }
        state.overlay.removeAllViews();
        if (state.overlay.getParent() instanceof ViewGroup parent) parent.removeView(state.overlay);
        state.buttons.clear();
    }

    private static void updateButtons(Activity activity, OverlayState state) {
        if (activity.isFinishing() || activity.isDestroyed() || !state.overlay.isAttachedToWindow()) return;

        List<View> candidates = findVideoViews(state.root, state.overlay);
        Set<View> active = Collections.newSetFromMap(new IdentityHashMap<>());
        int[] rootLocation = new int[2];
        state.root.getLocationOnScreen(rootLocation);

        for (View video : candidates) {
            Rect visible = new Rect();
            if (!video.isShown() || video.getWidth() < dp(activity, 80)
                    || video.getHeight() < dp(activity, 80)
                    || !video.getGlobalVisibleRect(visible)
                    || visible.width() < dp(activity, 80)
                    || visible.height() < dp(activity, 80)) {
                continue;
            }
            active.add(video);
            TextView button = state.buttons.get(video);
            if (button == null) {
                button = createButton(activity);
                state.buttons.put(video, button);
                state.overlay.addView(button);
            }

            int width = dp(activity, 36);
            int left = visible.right - rootLocation[0] - width - dp(activity, 8);
            int top = visible.top - rootLocation[1] + dp(activity, 10);
            left = Math.max(0, Math.min(left, Math.max(0, state.root.getWidth() - width)));
            top = Math.max(0, Math.min(top, Math.max(0, state.root.getHeight() - width)));

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, width, Gravity.TOP | Gravity.LEFT);
            params.leftMargin = left;
            params.topMargin = top;
            button.setLayoutParams(params);
            String bufferedSeconds = readBufferedAheadSeconds(video);
            button.setText(bufferedSeconds == null ? "بفر" : bufferedSeconds + "ث");
            button.setVisibility(View.VISIBLE);
            button.setOnClickListener(view -> showControls(activity, video));
            button.bringToFront();
        }

        List<View> stale = new ArrayList<>();
        for (Map.Entry<View, TextView> entry : state.buttons.entrySet()) {
            if (!active.contains(entry.getKey())) {
                state.overlay.removeView(entry.getValue());
                stale.add(entry.getKey());
            }
        }
        for (View view : stale) state.buttons.remove(view);
    }

    /**
     * Reads the real amount of media ahead of the playhead from X's active Media3 PlayerView.
     * Returns null when the view is a non-player surface or no player is attached yet.
     */
    private static String readBufferedAheadSeconds(View videoView) {
        try {
            if (videoView == null || !videoView.getClass().getName().contains("PlayerView")) return null;
            Method getPlayer = videoView.getClass().getMethod("getPlayer");
            Object player = getPlayer.invoke(videoView);
            if (player == null) return null;
            Method getCurrentPosition = player.getClass().getMethod("getCurrentPosition");
            Method getBufferedPosition = player.getClass().getMethod("getBufferedPosition");
            long currentMs = ((Number) getCurrentPosition.invoke(player)).longValue();
            long bufferedMs = ((Number) getBufferedPosition.invoke(player)).longValue();
            long aheadMs = Math.max(0L, bufferedMs - currentMs);
            return formatSeconds((int) Math.min(aheadMs, 60000L));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<View> findVideoViews(View root, View overlay) {
        List<View> playerViews = new ArrayList<>();
        List<View> surfaces = new ArrayList<>();
        collectVideoViews(root, overlay, playerViews, surfaces);
        playerViews.addAll(surfaces);
        return playerViews;
    }

    private static void collectVideoViews(
            View view,
            View overlay,
            List<View> playerViews,
            List<View> surfaces
    ) {
        if (view == overlay || view.getVisibility() != View.VISIBLE) return;
        String className = view.getClass().getName();
        if (className.contains("PlayerView") || className.contains("VideoPlayerView")) {
            playerViews.add(view);
            return;
        }
        if (view instanceof SurfaceView || view instanceof TextureView) {
            surfaces.add(view);
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                collectVideoViews(group.getChildAt(i), overlay, playerViews, surfaces);
            }
        }
    }

    private static TextView createButton(Activity activity) {
        TextView button = new TextView(activity);
        button.setText("بفر");
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(0xE6000000);
        background.setStroke(dp(activity, 1), 0x99FFFFFF);
        button.setBackground(background);
        button.setElevation(dp(activity, 5));
        button.setContentDescription("التحكم في البفر");
        button.setClickable(true);
        button.setFocusable(true);
        button.setOnClickListener(view -> { /* Bound to the specific player view by updateButtons(). */ });
        return button;
    }

    private static void showControls(Activity activity, View videoView) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Context context = activity;
        SharedPreferences preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 22);
        form.setPadding(side, dp(activity, 4), side, 0);

        TextView currentValues = new TextView(activity);
        String actualBufferedSeconds = readBufferedAheadSeconds(videoView);
        currentValues.setText("الإعدادات المحفوظة: الأمامي " +
                (preferences.getInt(FORWARD_MS, UNSET) == UNSET ? "افتراضي" :
                        formatSeconds(preferences.getInt(FORWARD_MS, UNSET))) +
                " ث · الاستئناف " +
                (preferences.getInt(RESUME_MS, UNSET) == UNSET ? "افتراضي" :
                        formatSeconds(preferences.getInt(RESUME_MS, UNSET))) +
                " ث\nالمخزن فعليًا الآن: " +
                (actualBufferedSeconds == null ? "غير متاح من هذا المشغل" : actualBufferedSeconds + " ثانية"));
        currentValues.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        form.addView(currentValues, new LinearLayout.LayoutParams(-1, -2));

        TextView liveStatus = new TextView(activity);
        liveStatus.setText(loadControlHookReached ? lastApplyStatus : "في انتظار وصول مشغل الفيديو إلى نقطة التحكم");
        liveStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        liveStatus.setTextColor(loadControlHookReached && lastForwardAppliedUs >= 0 ? 0xFF248A42 : 0xFFB36A00);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.topMargin = dp(activity, 8);
        form.addView(liveStatus, statusParams);

        TextView appliedValues = new TextView(activity);
        if (lastForwardAppliedUs >= 0 && lastResumeAppliedUs >= 0) {
            appliedValues.setText("المطبق فعليًا: الأمامي " + formatSeconds((int)(lastForwardAppliedUs / 1000L)) +
                    " ث · الاستئناف " + formatSeconds((int)(lastResumeAppliedUs / 1000L)) + " ث");
        } else {
            appliedValues.setText("لم يتم تأكيد قيم البفر الفعلية حتى الآن");
        }
        appliedValues.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        form.addView(appliedValues, new LinearLayout.LayoutParams(-1, -2));

        TextView forwardLabel = new TextView(activity);
        forwardLabel.setText("البفر الأمامي (ثانية)");
        LinearLayout.LayoutParams forwardLabelParams = new LinearLayout.LayoutParams(-1, -2);
        forwardLabelParams.topMargin = dp(activity, 14);
        form.addView(forwardLabel, forwardLabelParams);

        EditText forwardInput = secondsInput(activity, preferences.getInt(FORWARD_MS, UNSET));
        LinearLayout.LayoutParams forwardParams = new LinearLayout.LayoutParams(-1, -2);
        forwardParams.topMargin = dp(activity, 6);
        form.addView(forwardInput, forwardParams);

        TextView resumeLabel = new TextView(activity);
        resumeLabel.setText("بفر الاستئناف بعد التقطيع (ثانية)");
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(activity, 12);
        form.addView(resumeLabel, labelParams);

        EditText resumeInput = secondsInput(activity, preferences.getInt(RESUME_MS, UNSET));
        LinearLayout.LayoutParams resumeParams = new LinearLayout.LayoutParams(-1, -2);
        resumeParams.topMargin = dp(activity, 6);
        form.addView(resumeInput, resumeParams);

        TextView hint = new TextView(activity);
        hint.setText("اكتب الثواني مباشرة، مثل 3 أو 2.5. اترك الحقل فارغًا لاستخدام القيمة الافتراضية. عند سرعة 2× تضاف ثانية واحدة لكل قيمة.");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(0xFF777777);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(-1, -2);
        hintParams.topMargin = dp(activity, 12);
        form.addView(hint, hintParams);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("إعدادات بفر الفيديو")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ وتطبيق", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            Integer forward = parseSeconds(forwardInput);
            Integer resume = parseSeconds(resumeInput);
            if (forward == null) {
                forwardInput.setError("أدخل من 0 إلى 60 ثانية أو اتركه فارغًا");
                return;
            }
            if (resume == null) {
                resumeInput.setError("أدخل من 0 إلى 60 ثانية أو اتركه فارغًا");
                return;
            }
            SharedPreferences.Editor editor = preferences.edit();
            if (forward == UNSET) editor.remove(FORWARD_MS); else editor.putInt(FORWARD_MS, forward);
            if (resume == UNSET) editor.remove(RESUME_MS); else editor.putInt(RESUME_MS, resume);
            editor.apply();
            // The player reevaluates these on its next shouldStartPlayback call.
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static EditText secondsInput(Context context, int valueMs) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setHint("افتراضي");
        if (valueMs != UNSET) input.setText(formatSeconds(valueMs));
        return input;
    }

    /** Returns milliseconds, accepting seconds (including Arabic-Indic digits and decimals). */
    private static Integer parseSeconds(EditText input) {
        String value = input.getText() == null ? "" : input.getText().toString().trim();
        if (value.isEmpty()) return UNSET;
        StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= '٠' && ch <= '٩') ch = (char) ('0' + (ch - '٠'));
            else if (ch >= '۰' && ch <= '۹') ch = (char) ('0' + (ch - '۰'));
            if (ch == '٫' || ch == '،') ch = '.';
            normalized.append(ch);
        }
        try {
            BigDecimal seconds = new BigDecimal(normalized.toString());
            if (seconds.compareTo(BigDecimal.ZERO) < 0 || seconds.compareTo(BigDecimal.valueOf(60)) > 0) {
                return null;
            }
            return seconds.multiply(BigDecimal.valueOf(1000))
                    .setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String formatSeconds(int valueMs) {
        BigDecimal seconds = BigDecimal.valueOf(valueMs).divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP)
                .stripTrailingZeros();
        return seconds.toPlainString();
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class OverlayState {
        final ViewGroup root;
        final FrameLayout overlay;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Map<View, TextView> buttons = new IdentityHashMap<>();
        ViewTreeObserver.OnGlobalLayoutListener globalLayoutListener;
        ViewTreeObserver.OnScrollChangedListener scrollListener;
        Runnable bufferRefresh;

        OverlayState(ViewGroup root, FrameLayout overlay) {
            this.root = root;
            this.overlay = overlay;
        }
    }
}
