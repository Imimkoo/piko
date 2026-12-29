package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.LocaleManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.LocaleList;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.morphe.extension.shared.Utils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Ibrahim X's player-integrated buffer control.
 *
 * The UI is attached to the overlay frame of each active Media3 PlayerView, so pooled
 * PlayerViews are handled as they move between inline, timeline and immersive playback.
 * The load-control hook updates the four real DefaultLoadControl thresholds before
 * shouldStartPlayback evaluates them.
 */
public final class IbrahimBufferControl {
    private static final String TAG = "IbrahimBuffer";
    private static final String PREFS = "ibrahim_x_buffer_control";
    private static final String FORWARD_MS = "forward_ms";
    private static final String RESUME_MS = "resume_ms";
    private static final int DEFAULT_FORWARD_MS = 1000;
    private static final int DEFAULT_RESUME_MS = 2000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<View, TextView> PLAYER_BUTTONS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, View> PLAYER_SPEED_ANCHORS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> PLAYER_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> PLAYER_SPEED_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, String> PLAYER_CODECS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Activity resumedActivity;
    private static volatile boolean installed;
    private static volatile String lastThresholdStatus = "بانتظار تطبيق القيم على مشغل الفيديو";
    private static volatile long lastForwardThresholdUs = -1L;
    private static volatile long lastResumeThresholdUs = -1L;
    private static volatile long lastTreeScan;
    private static final Runnable SCAN = new Runnable() {
        @Override public void run() {
            Activity activity = resumedActivity;
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            try {
                long now = android.os.SystemClock.uptimeMillis();
                View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
                if (decor != null && now - lastTreeScan >= 500L) {
                    scanTree(activity, decor);
                    lastTreeScan = now;
                }
                synchronized (PLAYER_BUTTONS) {
                    for (Map.Entry<View, TextView> entry : PLAYER_BUTTONS.entrySet()) {
                        View playerView = entry.getKey();
                        TextView button = entry.getValue();
                        if (playerView == null || button == null || !playerView.isAttachedToWindow()) continue;
                        Object player = invoke(playerView, "getPlayer");
                        if (player != null) {
                            attachCodecListener(player);
                            attachSpeedListener(player);
                        }
                        updateButton(button, playerView, player);
                    }
                }
            } catch (Throwable error) {
                Log.w(TAG, "Player scan failed", error);
            }
            MAIN.postDelayed(this, 250L);
        }
    };

    private IbrahimBufferControl() {
    }

    public static synchronized void install() {
        if (installed) return;
        Context context = Utils.getContext();
        if (context == null) return;
        Context appContext = context.getApplicationContext();
        if (!(appContext instanceof Application)) return;

        Application application = (Application) appContext;
        setArabicAsDefault(application);
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityResumed(Activity activity) {
                resumedActivity = activity;
                MAIN.removeCallbacks(SCAN);
                lastTreeScan = 0L;
                MAIN.post(SCAN);
            }
            @Override public void onActivityPaused(Activity activity) {
                if (resumedActivity == activity) {
                    resumedActivity = null;
                    MAIN.removeCallbacks(SCAN);
                }
            }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) {
                if (resumedActivity == activity) resumedActivity = null;
            }
        });
        installed = true;
    }

    private static void setArabicAsDefault(Application application) {
        try {
            Locale arabic = Locale.forLanguageTag("ar");
            Locale.setDefault(arabic);
            if (Build.VERSION.SDK_INT >= 33) {
                LocaleManager manager = application.getSystemService(LocaleManager.class);
                if (manager != null) {
                    LocaleList current = manager.getApplicationLocales();
                    if (current.isEmpty() || !"ar".equals(current.get(0).getLanguage())) {
                        manager.setApplicationLocales(LocaleList.forLanguageTags("ar"));
                    }
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not force Arabic app locale", error);
        }
    }

    private static void scanTree(Activity activity, View view) {
        if (view == null) return;
        if (isPlayerView(view)) {
            attachPlayerButton(activity, view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                scanTree(activity, group.getChildAt(index));
            }
        }
    }

    private static boolean isPlayerView(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if ("androidx.media3.ui.PlayerView".equals(type.getName())) return true;
        }
        // X may wrap Media3 PlayerView in a subclass or a player container.
        return view instanceof ViewGroup && invoke(view, "getPlayer") != null;
    }

    private static void attachPlayerButton(Activity activity, View playerView) {
        try {
            Object overlayObject = invoke(playerView, "getOverlayFrameLayout");
            FrameLayout host = overlayObject instanceof FrameLayout
                    ? (FrameLayout) overlayObject
                    : (playerView instanceof FrameLayout ? (FrameLayout) playerView : null);
            if (host == null) {
                Log.w(TAG, "Player surface has no FrameLayout overlay: " + playerView.getClass().getName());
                return;
            }

            TextView button = PLAYER_BUTTONS.get(playerView);
            if (button == null) {
                button = createPlayerButton(activity, playerView);
                PLAYER_BUTTONS.put(playerView, button);
            }

            boolean besideSpeed = attachBesideNativeControl(activity, playerView, host, button);
            if (!besideSpeed && button.getParent() != host) {
                if (button.getParent() instanceof ViewGroup) {
                    ((ViewGroup) button.getParent()).removeView(button);
                }
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        dp(activity, 42), dp(activity, 28), Gravity.BOTTOM | Gravity.END);
                params.bottomMargin = dp(activity, 44);
                params.rightMargin = dp(activity, 12);
                host.addView(button, params);
                button.bringToFront();
                Log.w(TAG, "Speed control was not found; using the player overlay fallback");
            }

            Object player = invoke(playerView, "getPlayer");
            if (player != null) {
                attachCodecListener(player);
                attachSpeedListener(player);
            }
            updateButton(button, playerView, player);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the player control", error);
        }
    }

    private static boolean attachBesideNativeControl(
            Activity activity, View playerView, FrameLayout host, TextView button) {
        View anchor = findSpeedControl(activity, playerView);
        if (anchor == null) {
            PLAYER_SPEED_ANCHORS.remove(playerView);
            return false;
        }
        PLAYER_SPEED_ANCHORS.put(playerView, anchor);

        if (anchor.getParent() instanceof LinearLayout) {
            LinearLayout parent = (LinearLayout) anchor.getParent();
            if (button.getParent() == parent) {
                button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
                return true;
            }
            if (button.getParent() instanceof ViewGroup) {
                ((ViewGroup) button.getParent()).removeView(button);
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    anchor.getLayoutParams().width, anchor.getLayoutParams().height);
            params.gravity = Gravity.CENTER_VERTICAL;
            params.weight = 0f;
            params.leftMargin = dp(activity, 3);
            params.rightMargin = dp(activity, 3);
            button.setMinWidth(anchor.getMinimumWidth());
            button.setMinHeight(anchor.getMinimumHeight());
            int index = parent.indexOfChild(anchor) + 1;
            parent.addView(button, index, params);
            button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
            button.bringToFront();
            return true;
        }

        // Custom X controllers are sometimes FrameLayouts, not Media3 LinearLayouts.
        // Anchor the button to the actual speed control coordinates inside PlayerView.
        if (button.getParent() instanceof ViewGroup) {
            ((ViewGroup) button.getParent()).removeView(button);
        }
        int[] anchorLocation = new int[2];
        int[] hostLocation = new int[2];
        anchor.getLocationOnScreen(anchorLocation);
        host.getLocationOnScreen(hostLocation);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                Math.max(dp(activity, 36), anchor.getWidth()),
                Math.max(dp(activity, 26), anchor.getHeight()),
                Gravity.TOP | Gravity.START);
        params.leftMargin = Math.max(0,
                anchorLocation[0] - hostLocation[0] + anchor.getWidth() + dp(activity, 3));
        params.topMargin = Math.max(0,
                anchorLocation[1] - hostLocation[1] + Math.max(0, (anchor.getHeight() - dp(activity, 26)) / 2));
        host.addView(button, params);
        button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
        button.bringToFront();
        return true;
    }

    private static View findSpeedControl(Activity activity, View playerView) {
        String[] knownIds = {
                "exo_playback_speed",
                "exo_styled_controls_speed",
                "exo_controls_playback_speed",
                "immersive_video_playback_speed_control",
                "av_player_button_speed",
                "av_player_button_playback_speed",
                "playback_speed"
        };
        for (String idName : knownIds) {
            int id = activity.getResources().getIdentifier(idName, "id", activity.getPackageName());
            if (id == 0) continue;
            View candidate = playerView.findViewById(id);
            if (candidate != null && candidate.getVisibility() != View.GONE) return candidate;
        }

        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(playerView);
        while (!pending.isEmpty()) {
            View candidate = pending.removeFirst();
            if (candidate != playerView && candidate.getVisibility() != View.GONE
                    && isSpeedControl(activity, candidate)) return candidate;
            if (candidate instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) candidate;
                for (int i = 0; i < group.getChildCount(); i++) pending.addLast(group.getChildAt(i));
            }
        }
        return null;
    }

    private static boolean isSpeedControl(Activity activity, View view) {
        try {
            int id = view.getId();
            if (id != View.NO_ID) {
                String entry = activity.getResources().getResourceEntryName(id).toLowerCase(Locale.ROOT);
                if (entry.contains("speed") || entry.contains("playback_rate")) return true;
            }
        } catch (Throwable ignored) { }
        CharSequence description = view.getContentDescription();
        if (description != null) {
            String value = description.toString().toLowerCase(Locale.ROOT);
            if (value.contains("playback speed") || value.contains("speed control")
                    || value.contains("سرعة التشغيل") || value.contains("سرعة الفيديو")) return true;
        }
        if (view instanceof TextView) {
            String value = ((TextView) view).getText().toString().trim().toLowerCase(Locale.ROOT);
            if (value.matches("([0-9]+([.,][0-9]+)?\\s*[x×])|(speed)|(سرعة)")) return true;
        }
        return false;
    }

    private static TextView createPlayerButton(Activity activity, View playerView) {
        TextView button = new TextView(activity);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setPadding(dp(activity, 2), 0, dp(activity, 2), 0);
        button.setElevation(dp(activity, 5));
        button.setContentDescription("مقدار البفر الفعلي");
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(activity, 7));
        background.setColor(0xD9000000);
        background.setStroke(dp(activity, 1), 0x66FFFFFF);
        button.setBackground(background);
        button.setOnClickListener(view -> showControls(activity, playerView));
        return button;
    }

    private static void updateButton(TextView button, View playerView, Object player) {
        long bufferedMs = readBufferedAheadMs(player);
        button.setText(formatSeconds(bufferedMs) + " ث");
        button.setContentDescription("البفر الفعلي: " + formatSeconds(bufferedMs) + " ثانية");
        View anchor = PLAYER_SPEED_ANCHORS.get(playerView);
        if (anchor != null) {
            button.setVisibility(anchor.isShown() ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private static long readBufferedAheadMs(Object player) {
        if (player == null) return 0L;
        try {
            long current = ((Number) invoke(player, "getCurrentPosition")).longValue();
            long buffered = ((Number) invoke(player, "getBufferedPosition")).longValue();
            return Math.max(0L, buffered - current);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static void attachCodecListener(Object player) {
        if (PLAYER_LISTENERS.containsKey(player)) return;
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerClass = Class.forName(
                    "androidx.media3.exoplayer.analytics.AnalyticsListener", false, loader);
            Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onVideoDecoderInitialized".equals(method.getName())
                                && args != null && args.length >= 2 && args[1] != null) {
                            PLAYER_CODECS.put(player, String.valueOf(args[1]));
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        if (method.getReturnType() == float.class) return 0f;
                        if (method.getReturnType() == double.class) return 0d;
                        return null;
                    });
            Method add = player.getClass().getMethod("addAnalyticsListener", listenerClass);
            add.invoke(player, listener);
            PLAYER_LISTENERS.put(player, listener);
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the codec listener", error);
        }
    }

    private static void attachSpeedListener(Object player) {
        if (player == null || PLAYER_SPEED_LISTENERS.containsKey(player)) return;
        try {
            ClassLoader loader = player.getClass().getClassLoader();
            Class<?> listenerClass = Class.forName(
                    "androidx.media3.common.Player$Listener", false, loader);
            Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onPlaybackParametersChanged".equals(method.getName())
                                && args != null && args.length >= 1 && args[0] != null) {
                            float speed = readSpeedFromParameters(args[0]);
                            applyCurrentPlayerSettings(player, speed);
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        if (method.getReturnType() == float.class) return 0f;
                        if (method.getReturnType() == double.class) return 0d;
                        return null;
                    });
            Method add = player.getClass().getMethod("addListener", listenerClass);
            add.invoke(player, listener);
            PLAYER_SPEED_LISTENERS.put(player, listener);
            applyCurrentPlayerSettings(player, readSpeed(player));
        } catch (Throwable error) {
            Log.w(TAG, "Could not attach the playback-speed listener", error);
        }
    }

    private static float readSpeedFromParameters(Object parameters) {
        try {
            return findField(parameters.getClass(), "speed").getFloat(parameters);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    /**
     * ExoPlayerImpl (j0) owns ExoPlayerImplInternal (u0) in field l.
     * The internal player owns the actual LoadControl in field f and its playback-thread
     * HandlerWrapper in field g. Queue the write there so speed changes are applied on
     * the same thread that evaluates shouldStartPlayback.
     */
    private static void applyCurrentPlayerSettings(Object player, float speed) {
        try {
            Object internalPlayer = findField(player.getClass(), "l").get(player);
            if (internalPlayer == null) throw new IllegalStateException("Missing ExoPlayer internal instance");
            Object loadControl = findField(internalPlayer.getClass(), "f").get(internalPlayer);
            Object playbackHandler = findField(internalPlayer.getClass(), "g").get(internalPlayer);
            if (loadControl == null || playbackHandler == null) {
                throw new IllegalStateException("Missing LoadControl or playback handler");
            }
            Method post = findMethod(playbackHandler.getClass(), "f", Runnable.class);
            post.invoke(playbackHandler, (Runnable) () -> applyThresholds(loadControl, speed));
        } catch (Throwable error) {
            lastThresholdStatus = "تعذر جدولة تطبيق البفر: " + error.getClass().getSimpleName();
            Log.w(TAG, "Could not queue buffer thresholds on the playback thread", error);
        }
    }

    private static String readCodec(Object player) {
        if (player == null) return "غير متاح";
        String codec = PLAYER_CODECS.get(player);
        return codec == null || codec.isEmpty() ? "جارٍ التعرف على الترميز" : codec;
    }

    private static float readSpeed(Object player) {
        if (player == null) return 1.0f;
        try {
            Object parameters = invoke(player, "getPlaybackParameters");
            Field speed = findField(parameters.getClass(), "speed");
            return speed.getFloat(parameters);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    private static void showControls(Activity activity, View playerView) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Object player = invoke(playerView, "getPlayer");
        SharedPreferences prefs = preferences();
        if (prefs == null) return;

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 18);
        panel.setPadding(pad, dp(activity, 4), pad, 0);

        TextView live = new TextView(activity);
        live.setText("البفر الفعلي الآن: " + formatSeconds(readBufferedAheadMs(player)) + " ثانية");
        live.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        panel.addView(live, new LinearLayout.LayoutParams(-1, -2));

        TextView codec = new TextView(activity);
        codec.setText("الترميز المستخدم: " + readCodec(player));
        codec.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(-1, -2);
        metaParams.topMargin = dp(activity, 6);
        panel.addView(codec, metaParams);

        TextView speed = new TextView(activity);
        speed.setText("سرعة الفيديو الحالية: " + formatSpeed(readSpeed(player)));
        speed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        panel.addView(speed, new LinearLayout.LayoutParams(-1, -2));

        TextView applyStatus = new TextView(activity);
        applyStatus.setText(lastThresholdStatus);
        applyStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        applyStatus.setTextColor(lastThresholdStatus.startsWith("تم") ? 0xFF248A42 : 0xFFB36A00);
        panel.addView(applyStatus, new LinearLayout.LayoutParams(-1, -2));

        TextView appliedValues = new TextView(activity);
        appliedValues.setText(lastForwardThresholdUs >= 0 && lastResumeThresholdUs >= 0
                ? "المطبق فعليًا: أمامي " + formatSeconds(lastForwardThresholdUs / 1000L)
                    + " ث · استئناف " + formatSeconds(lastResumeThresholdUs / 1000L) + " ث"
                : "لم تُقرأ العتبات الفعلية بعد");
        appliedValues.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        panel.addView(appliedValues, new LinearLayout.LayoutParams(-1, -2));

        TextView forwardLabel = new TextView(activity);
        forwardLabel.setText("البفر الأمامي — بالثواني");
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(activity, 14);
        panel.addView(forwardLabel, labelParams);

        EditText forward = secondsInput(activity, prefs.getInt(FORWARD_MS, 1000));
        panel.addView(forward, new LinearLayout.LayoutParams(-1, -2));

        TextView resumeLabel = new TextView(activity);
        resumeLabel.setText("بفر الاستئناف — بالثواني");
        LinearLayout.LayoutParams resumeLabelParams = new LinearLayout.LayoutParams(-1, -2);
        resumeLabelParams.topMargin = dp(activity, 10);
        panel.addView(resumeLabel, resumeLabelParams);

        EditText resume = secondsInput(activity, prefs.getInt(RESUME_MS, 2000));
        panel.addView(resume, new LinearLayout.LayoutParams(-1, -2));

        TextView note = new TextView(activity);
        note.setText("تضاف 0.5 ثانية عند 1.5×، وثانية عند 2×. وتُعاد القيم الأصلية عند 1×.");
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        note.setTextColor(0xFF777777);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(-1, -2);
        noteParams.topMargin = dp(activity, 8);
        panel.addView(note, noteParams);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("إعدادات بفر إبراهيم X")
                .setView(panel)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    Integer forwardMs = parseSeconds(forward);
                    Integer resumeMs = parseSeconds(resume);
                    if (forwardMs == null) {
                        forward.setError("أدخل قيمة من 0 إلى 60 ثانية");
                        return;
                    }
                    if (resumeMs == null) {
                        resume.setError("أدخل قيمة من 0 إلى 60 ثانية");
                        return;
                    }
                    prefs.edit().putInt(FORWARD_MS, forwardMs)
                            .putInt(RESUME_MS, resumeMs).apply();
                    applyCurrentPlayerSettings(player, readSpeed(player));
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private static EditText secondsInput(Context context, int milliseconds) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(formatSeconds(milliseconds));
        input.setHint("بالثواني");
        return input;
    }

    private static Integer parseSeconds(EditText input) {
        String value = input.getText() == null ? "" : input.getText().toString().trim();
        if (value.isEmpty()) return null;
        StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= '٠' && ch <= '٩') ch = (char) ('0' + ch - '٠');
            else if (ch >= '۰' && ch <= '۹') ch = (char) ('0' + ch - '۰');
            if (ch == '٫' || ch == '،') ch = '.';
            normalized.append(ch);
        }
        try {
            BigDecimal seconds = new BigDecimal(normalized.toString());
            if (seconds.compareTo(BigDecimal.ZERO) < 0
                    || seconds.compareTo(BigDecimal.valueOf(60)) > 0) return null;
            return seconds.multiply(BigDecimal.valueOf(1000))
                    .setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Called at the start of Media3 DefaultLoadControl.shouldStartPlayback.
     * The original X class stores thresholds as microseconds in fields h/i/j/k.
     * The base values are captured once per LoadControl instance, so speed changes never
     * accumulate on top of values written by a previous invocation.
     */
    public static void beforeShouldStartPlayback(Object loadControl, Object playbackInfo) {
        if (loadControl == null || playbackInfo == null) return;
        try {
            float speed = findField(playbackInfo.getClass(), "e").getFloat(playbackInfo);
            applyThresholds(loadControl, speed);
        } catch (Throwable error) {
            lastThresholdStatus = "تعذر قراءة سرعة التشغيل: " + error.getClass().getSimpleName();
            Log.e(TAG, "Failed to read Media3 playback speed", error);
        }
    }

    private static void applyThresholds(Object loadControl, float speed) {
        try {
            long extraUs = Math.round(Math.max(0.0f, speed - 1.0f) * 1_000_000.0f);

            Field forwardRemote = findField(loadControl.getClass(), "h");
            Field forwardLocal = findField(loadControl.getClass(), "i");
            Field resumeRemote = findField(loadControl.getClass(), "j");
            Field resumeLocal = findField(loadControl.getClass(), "k");

            SharedPreferences prefs = preferences();
            // The values shown in the panel are also the values used from the first
            // playback attempt; opening the panel is not required to activate defaults.
            int forwardMs = prefs == null
                    ? DEFAULT_FORWARD_MS : prefs.getInt(FORWARD_MS, DEFAULT_FORWARD_MS);
            int resumeMs = prefs == null
                    ? DEFAULT_RESUME_MS : prefs.getInt(RESUME_MS, DEFAULT_RESUME_MS);

            // Recompute from saved base values on every call. Speed changes therefore
            // never accumulate previous increments.
            long forwardRemoteUs = forwardMs * 1000L + extraUs;
            long forwardLocalUs = forwardMs * 1000L + extraUs;
            long resumeRemoteUs = resumeMs * 1000L + extraUs;
            long resumeLocalUs = resumeMs * 1000L + extraUs;

            forwardRemote.setLong(loadControl, forwardRemoteUs);
            forwardLocal.setLong(loadControl, forwardLocalUs);
            resumeRemote.setLong(loadControl, resumeRemoteUs);
            resumeLocal.setLong(loadControl, resumeLocalUs);

            if (forwardRemote.getLong(loadControl) != forwardRemoteUs ||
                    forwardLocal.getLong(loadControl) != forwardLocalUs ||
                    resumeRemote.getLong(loadControl) != resumeRemoteUs ||
                    resumeLocal.getLong(loadControl) != resumeLocalUs) {
                throw new IllegalStateException("Media3 rejected the new buffer thresholds");
            }
            lastForwardThresholdUs = forwardRemoteUs;
            lastResumeThresholdUs = resumeRemoteUs;
            lastThresholdStatus = "تم تطبيق العتبات على المشغل عند سرعة " + formatSpeed(speed);
        } catch (Throwable error) {
            lastThresholdStatus = "تعذر تطبيق عتبات البفر: " + error.getClass().getSimpleName();
            Log.e(TAG, "Failed to update Media3 playback thresholds", error);
        }
    }

    private static SharedPreferences preferences() {
        Context context = Utils.getContext();
        if (context == null) return null;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Object invoke(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method method = findMethod(target.getClass(), methodName);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameters)
            throws NoSuchMethodException {
        Class<?> current = type;
        while (current != null) {
            try {
                Method method = current.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static String formatSeconds(long milliseconds) {
        BigDecimal value = BigDecimal.valueOf(Math.max(0L, milliseconds))
                .divide(BigDecimal.valueOf(1000), 1, RoundingMode.HALF_UP)
                .stripTrailingZeros();
        return toArabicDigits(value.toPlainString());
    }

    private static String formatSpeed(float speed) {
        return toArabicDigits(BigDecimal.valueOf((double) speed).stripTrailingZeros().toPlainString()) + "×";
    }

    private static String toArabicDigits(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= '0' && ch <= '9') ch = (char) ('٠' + ch - '0');
            else if (ch == '.') ch = '٫';
            result.append(ch);
        }
        return result.toString();
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
