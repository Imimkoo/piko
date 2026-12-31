package app.morphe.extension.newx.videosize;

import java.lang.reflect.Field;

/** Runtime helpers for NewX inline-video layout. */
public final class NewXVideoDisplay {
    private NewXVideoDisplay() {
    }

    /**
     * Returns the source aspect ratio stored by X in its inline-player configuration.
     * Invalid/unavailable dimensions use X's native 1:1 fallback rather than passing
     * zero, NaN or infinity into Compose's aspectRatio modifier.
     */
    public static float originalAspectRatio(Object videoConfig) {
        if (videoConfig == null) return 1f;
        try {
            Field field = videoConfig.getClass().getDeclaredField("p");
            field.setAccessible(true);
            Object raw = field.get(videoConfig);
            if (!(raw instanceof Float)) return 1f;
            float ratio = (Float) raw;
            if (!Float.isFinite(ratio) || ratio < 0.01f || ratio > 100f) return 1f;
            return ratio;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 1f;
        }
    }
}
