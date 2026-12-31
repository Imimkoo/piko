package app.morphe.extension.newx.misc;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import app.morphe.extension.crimera.settings.SettingsRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Inline playback controls for X's Media3 PlayerView.
 *
 * This class deliberately uses reflection against the host player's public Player API and the
 * known Media3 LoadControl object graph. The extension is compiled against a relocated Media3
 * copy, while X owns the live PlayerView/player instance.
 */
public final class NewXInlinePlayerControls {
    private static final String SEEK_SETTING = "newx.video.inline_seek_bar";
    private static final String BUFFER_SETTING = "newx.video.buffering_enabled";
    private static final String BUFFER_1X = "newx.video.buffering_1x";
    private static final String BUFFER_15X = "newx.video.buffering_1_5x";
    private static final String BUFFER_2X = "newx.video.buffering_2x";
    private static final int OVERLAY_TAG = 0x7f0bef21;
    private static final long REFRESH_MS = 350L;
    private static final long TIME_UNSET = -9223372036854775807L;
    private static final Map<Object, String> APPLIED_PROFILES = new WeakHashMap<>();
    private static final Map<Object, BufferState> ORIGINAL_BUFFER_PROFILES = new WeakHashMap<>();

    private NewXInlinePlayerControls() {
    }

    /** Called from X's shared PlayerView update method for feed and post-detail players. */
    public static void attach(Object value) {
        if (!(value instanceof View)) return;
        View playerView = (View) value;
        if (!(playerView instanceof ViewGroup)) return;

        try {
            ViewGroup parent = (ViewGroup) playerView;
            View existing = parent.findViewWithTag(OVERLAY_TAG);
            TimelineOverlay overlay;
            if (existing instanceof TimelineOverlay) {
                overlay = (TimelineOverlay) existing;
                overlay.setPlayerView(playerView);
            } else {
                overlay = new TimelineOverlay(playerView.getContext(), playerView);
                overlay.setTag(OVERLAY_TAG);
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(playerView.getContext(), 46),
                        Gravity.BOTTOM
                );
                parent.addView(overlay, params);
            }
            overlay.setVisibility(isSeekEnabled() ? View.VISIBLE : View.INVISIBLE);
            overlay.refreshSchedule();
        } catch (RuntimeException ignored) {
            // A custom/non-FrameLayout host remains on its native controls.
        }
    }

    private static boolean isSeekEnabled() {
        return SettingsRegistry.getBooleanOrDefault(SEEK_SETTING, true);
    }

    private static boolean isBufferEnabled() {
        return SettingsRegistry.getBooleanOrDefault(BUFFER_SETTING, true);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            Method method = target.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static long readLong(Object target, String name) {
        Object value = invoke(target, name);
        if (!(value instanceof Number) && "getBufferedPosition".equals(name)) {
            // R8-renamed Media3 Player.getBufferedPosition() in X 12.54.3.
            value = invoke(target, "m");
        }
        return value instanceof Number ? ((Number) value).longValue() : TIME_UNSET;
    }

    private static float readSpeed(Object player) {
        // R8-renamed Media3 Player API: Player.i() is getPlaybackParameters() in this X build.
        Object parameters = invoke(player, "getPlaybackParameters");
        if (parameters == null) parameters = invoke(player, "i");
        if (parameters == null) return 1f;
        Object speed = invoke(parameters, "getSpeed");
        if (speed instanceof Number) return ((Number) speed).floatValue();
        try {
            Field field = findField(parameters.getClass(), "a");
            if (field == null) field = findField(parameters.getClass(), "speed");
            if (field != null) {
                field.setAccessible(true);
                Object value = field.get(parameters);
                if (value instanceof Number) return ((Number) value).floatValue();
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return 1f;
    }

    private static String selectedBufferProfile(float speed) {
        String key;
        String fallback;
        if (speed < 1.25f) {
            key = BUFFER_1X;
            fallback = "balanced";
        } else if (speed < 1.75f) {
            key = BUFFER_15X;
            fallback = "high";
        } else {
            key = BUFFER_2X;
            fallback = "maximum";
        }
        String profile = SettingsRegistry.getStringOrDefault(key, fallback);
        if (!"balanced".equals(profile) && !"high".equals(profile) && !"maximum".equals(profile)) {
            return fallback;
        }
        return profile;
    }

    /**
     * Mutates the live DefaultLoadControl instance owned by the active ExoPlayer. X's Media3
     * Player is j0 -> internal playback u0 -> LoadControl f. The duration fields in DefaultLoadControl
     * are already stored in microseconds, after Media3's ms-to-us conversion.
     */
    private static void applyBufferProfile(Object player) {
        if (player == null) return;
        synchronized (APPLIED_PROFILES) {
            try {
                Field internalField = findField(player.getClass(), "l");
                if (internalField == null) return;
                internalField.setAccessible(true);
                Object internal = internalField.get(player);
                if (internal == null) return;

                Field loadControlField = findField(internal.getClass(), "f");
                if (loadControlField == null) return;
                loadControlField.setAccessible(true);
                Object loadControl = loadControlField.get(internal);
                if (loadControl == null || !"androidx.media3.exoplayer.i".equals(loadControl.getClass().getName())) {
                    return;
                }

                BufferState original = ORIGINAL_BUFFER_PROFILES.get(player);
                if (original == null || original.loadControl != loadControl) {
                    original = BufferState.capture(loadControl);
                    if (original != null) ORIGINAL_BUFFER_PROFILES.put(player, original);
                }

                if (!isBufferEnabled()) {
                    if (original != null && original.loadControl == loadControl && original.modified) {
                        original.restore();
                        original.modified = false;
                        APPLIED_PROFILES.remove(player);
                    }
                    return;
                }

                float speed = readSpeed(player);
                if (!Float.isFinite(speed) || speed <= 0f) speed = 1f;
                String profile = selectedBufferProfile(speed);
                if (profile.equals(APPLIED_PROFILES.get(player))) return;

                int min;
                int max;
                int start;
                int rebuffer;
                if ("maximum".equals(profile)) {
                    min = 25000; max = 90000; start = 1500; rebuffer = 4000;
                } else if ("high".equals(profile)) {
                    min = 18000; max = 60000; start = 1000; rebuffer = 3000;
                } else {
                    min = 12000; max = 45000; start = 1000; rebuffer = 2500;
                }
                long minUs = min * 1000L;
                long maxUs = max * 1000L;
                long startUs = start * 1000L;
                long rebufferUs = rebuffer * 1000L;

                // d/f are remote min/max; h/i are remote start/rebuffer thresholds.
                // Keep e/g/j/k untouched: Media3 reserves those for local playback.
                setLongField(loadControl, "d", minUs);
                setLongField(loadControl, "f", maxUs);
                setLongField(loadControl, "h", startUs);
                setLongField(loadControl, "i", rebufferUs);
                if (original != null) original.modified = true;
                APPLIED_PROFILES.put(player, profile);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Never interrupt playback if a future X/Media3 build changes its internals.
            }
        }
    }

    private static final class BufferState {
        final Object loadControl;
        final long[] values;
        boolean modified;

        private BufferState(Object loadControl, long[] values) {
            this.loadControl = loadControl;
            this.values = values;
        }

        static BufferState capture(Object loadControl) throws ReflectiveOperationException {
            String[] names = {"d", "f", "h", "i"};
            long[] values = new long[names.length];
            for (int i = 0; i < names.length; i++) {
                Field field = findField(loadControl.getClass(), names[i]);
                if (field == null || field.getType() != long.class) return null;
                field.setAccessible(true);
                values[i] = field.getLong(loadControl);
            }
            return new BufferState(loadControl, values);
        }

        void restore() {
            String[] names = {"d", "f", "h", "i"};
            try {
                for (int i = 0; i < names.length; i++) {
                    setLongField(loadControl, names[i], values[i]);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
    }

    private static void setLongField(Object target, String name, long value)
            throws ReflectiveOperationException {
        Field field = findField(target.getClass(), name);
        if (field == null || field.getType() != long.class) return;
        field.setAccessible(true);
        field.setLong(target, value);
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static final class TimelineOverlay extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private View playerView;
        private Object player;
        private boolean dragging;
        private long previewPosition;
        private float downX;
        private float downY;
        private final int touchSlop;
        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!isAttachedToWindow()) return;
                Object current = invoke(playerView, "getPlayer");
                if (current != null) player = current;
                applyBufferProfile(player);
                invalidate();
                postDelayed(this, REFRESH_MS);
            }
        };

        TimelineOverlay(Context context, View playerView) {
            super(context);
            this.playerView = playerView;
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
        }

        void setPlayerView(View view) {
            if (playerView != view) {
                playerView = view;
                player = null;
            }
        }

        void refreshSchedule() {
            removeCallbacks(ticker);
            post(ticker);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            refreshSchedule();
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(ticker);
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!isSeekEnabled()) return;
            if (player == null) player = invoke(playerView, "getPlayer");
            if (player == null) return;

            long duration = readLong(player, "getDuration");
            if (duration <= 0L || duration == TIME_UNSET || duration == Long.MAX_VALUE) return;
            long current = dragging ? previewPosition : Math.max(0L, readLong(player, "getCurrentPosition"));
            long buffered = Math.max(current, readLong(player, "getBufferedPosition"));
            current = Math.min(current, duration);
            buffered = Math.min(buffered, duration);

            float density = getResources().getDisplayMetrics().density;
            float left = dp(getContext(), 14);
            float right = Math.max(left + 1f, getWidth() - dp(getContext(), 14));
            float trackY = getHeight() - dp(getContext(), 12);
            float trackWidth = right - left;
            float progressX = left + trackWidth * (current / (float) duration);
            float bufferedX = left + trackWidth * (buffered / (float) duration);

            paint.setColor(Color.argb(170, 0, 0, 0));
            canvas.drawRoundRect(new RectF(0, 0, getWidth(), getHeight()), dp(getContext(), 6), dp(getContext(), 6), paint);

            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.max(2f, 2f * density));
            paint.setColor(Color.argb(110, 255, 255, 255));
            canvas.drawLine(left, trackY, right, trackY, paint);
            paint.setColor(Color.argb(185, 220, 225, 235));
            canvas.drawLine(left, trackY, bufferedX, trackY, paint);
            paint.setColor(Color.rgb(29, 155, 240));
            canvas.drawLine(left, trackY, progressX, trackY, paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(progressX, trackY, dp(getContext(), dragging ? 5 : 4), paint);

            paint.setTextSize(dp(getContext(), 10));
            paint.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            paint.setColor(Color.WHITE);
            canvas.drawText(formatTime(current), left, dp(getContext(), 12), paint);
            String end = formatTime(duration);
            float endWidth = paint.measureText(end);
            canvas.drawText(end, right - endWidth, dp(getContext(), 12), paint);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isSeekEnabled() || player == null) return false;
            float left = dp(getContext(), 14);
            float right = getWidth() - dp(getContext(), 14);
            float trackY = getHeight() - dp(getContext(), 12);
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                if (Math.abs(event.getY() - trackY) > dp(getContext(), 15)) return false;
                downX = event.getX();
                downY = event.getY();
                dragging = true;
                previewPosition = positionForX(event.getX(), left, right);
                invalidate();
                return true;
            }
            if (!dragging) return false;
            if (event.getAction() == MotionEvent.ACTION_MOVE) {
                previewPosition = positionForX(event.getX(), left, right);
                invalidate();
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP) {
                previewPosition = positionForX(event.getX(), left, right);
                try {
                    Method seek = player.getClass().getMethod("seekTo", long.class);
                    seek.invoke(player, previewPosition);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
                dragging = false;
                invalidate();
                performClick();
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                invalidate();
                return true;
            }
            return true;
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }

        private long positionForX(float x, float left, float right) {
            long duration = readLong(player, "getDuration");
            float fraction = Math.max(0f, Math.min(1f, (x - left) / Math.max(1f, right - left)));
            return (long) (duration * fraction);
        }

        private static String formatTime(long millis) {
            if (millis < 0L) millis = 0L;
            long totalSeconds = millis / 1000L;
            long hours = totalSeconds / 3600L;
            long minutes = (totalSeconds / 60L) % 60L;
            long seconds = totalSeconds % 60L;
            if (hours > 0L) return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
            return String.format(Locale.US, "%d:%02d", totalSeconds / 60L, seconds);
        }
    }
}
