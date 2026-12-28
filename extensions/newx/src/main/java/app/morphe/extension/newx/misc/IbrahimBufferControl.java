package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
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
        try {
            // X 12.53.0 Media3 DefaultLoadControl: h/i are forward thresholds
            // (remote/local), j/k are resume-after-rebuffer thresholds (remote/local).
            Field forwardField = declaredField(loadControl.getClass(), "h");
            Field localForwardField = declaredField(loadControl.getClass(), "i");
            Field resumeField = declaredField(loadControl.getClass(), "j");
            Field localResumeField = declaredField(loadControl.getClass(), "k");
            // Media3 LoadControl.Parameters: e = playback speed, f = rebuffering.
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
            // Read this boolean to verify the pinned parameters layout. Both resume thresholds
            // are adjusted continuously so the value is ready for whichever branch is selected.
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
            forwardField.setLong(loadControl, Math.max(0L,
                    (forwardMs >= 0 ? forwardMs * 1000L : base[0]) + extraUs));
            localForwardField.setLong(loadControl, Math.max(0L,
                    (forwardMs >= 0 ? forwardMs * 1000L : base[1]) + extraUs));
            resumeField.setLong(loadControl, Math.max(0L,
                    (resumeMs >= 0 ? resumeMs * 1000L : base[2]) + extraUs));
            localResumeField.setLong(loadControl, Math.max(0L,
                    (resumeMs >= 0 ? resumeMs * 1000L : base[3]) + extraUs));
        } catch (Throwable ignored) {
            // Reflection mismatch must never interrupt playback.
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
        STATES.put(activity, state);
        updateButtons(activity, state);
    }

    private static synchronized void detachFromActivity(Activity activity) {
        OverlayState state = STATES.remove(activity);
        if (state == null) return;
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
            button.setVisibility(View.VISIBLE);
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
        button.setText("B");
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(0xE6000000);
        background.setStroke(dp(activity, 1), 0x99FFFFFF);
        button.setBackground(background);
        button.setElevation(dp(activity, 5));
        button.setContentDescription("Ibrahim video buffer controls");
        button.setClickable(true);
        button.setFocusable(true);
        button.setOnClickListener(view -> showControls(activity));
        return button;
    }

    private static void showControls(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Context context = activity;
        SharedPreferences preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 22);
        form.setPadding(side, dp(activity, 4), side, 0);

        TextView forwardLabel = new TextView(context);
        forwardLabel.setText("Forward Buffer (ms)");
        form.addView(forwardLabel, new LinearLayout.LayoutParams(-1, -2));

        EditText forwardInput = numberInput(context, preferences.getInt(FORWARD_MS, UNSET));
        LinearLayout.LayoutParams forwardParams = new LinearLayout.LayoutParams(-1, -2);
        forwardParams.topMargin = dp(activity, 6);
        form.addView(forwardInput, forwardParams);

        TextView resumeLabel = new TextView(context);
        resumeLabel.setText("Resume Buffer (ms)");
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(activity, 16);
        form.addView(resumeLabel, labelParams);

        EditText resumeInput = numberInput(context, preferences.getInt(RESUME_MS, UNSET));
        LinearLayout.LayoutParams resumeParams = new LinearLayout.LayoutParams(-1, -2);
        resumeParams.topMargin = dp(activity, 6);
        form.addView(resumeInput, resumeParams);

        TextView hint = new TextView(context);
        hint.setText("Blank keeps X's default value. At 2x, one extra second is added to the selected threshold.");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(0xFF777777);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(-1, -2);
        hintParams.topMargin = dp(activity, 12);
        form.addView(hint, hintParams);

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle("Video Buffer")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            Integer forward = parseMillis(forwardInput);
            Integer resume = parseMillis(resumeInput);
            if (forward == null || resume == null) {
                forwardInput.setError("Enter 0–60000 ms or leave blank");
                resumeInput.setError("Enter 0–60000 ms or leave blank");
                return;
            }
            SharedPreferences.Editor editor = preferences.edit();
            if (forward == UNSET) editor.remove(FORWARD_MS); else editor.putInt(FORWARD_MS, forward);
            if (resume == UNSET) editor.remove(RESUME_MS); else editor.putInt(RESUME_MS, resume);
            editor.apply();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static EditText numberInput(Context context, int value) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("Default");
        if (value != UNSET) input.setText(String.valueOf(value));
        return input;
    }

    /** Returns UNSET for blank, null for invalid, or a value in the inclusive 0..60000ms range. */
    private static Integer parseMillis(EditText input) {
        String text = input.getText() == null ? "" : input.getText().toString().trim();
        if (text.isEmpty()) return UNSET;
        try {
            int value = Integer.parseInt(text);
            return value >= 0 && value <= 60000 ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class OverlayState {
        final ViewGroup root;
        final FrameLayout overlay;
        final Map<View, TextView> buttons = new IdentityHashMap<>();
        ViewTreeObserver.OnGlobalLayoutListener globalLayoutListener;
        ViewTreeObserver.OnScrollChangedListener scrollListener;

        OverlayState(ViewGroup root, FrameLayout overlay) {
            this.root = root;
            this.overlay = overlay;
        }
    }
}
