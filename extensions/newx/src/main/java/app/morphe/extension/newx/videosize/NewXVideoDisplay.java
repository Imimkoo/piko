package app.morphe.extension.newx.videosize;

import android.content.res.Resources;
import android.util.DisplayMetrics;

/** Runtime dimensions used by the NewX inline-video sizing patch. */
public final class NewXVideoDisplay {
    private NewXVideoDisplay() {
    }

    /** Returns the current display width in Compose dp units. */
    public static float screenWidthDp() {
        try {
            DisplayMetrics metrics = Resources.getSystem().getDisplayMetrics();
            if (metrics == null || metrics.density <= 0f || metrics.widthPixels <= 0) {
                return 0f;
            }
            return metrics.widthPixels / metrics.density;
        } catch (RuntimeException ignored) {
            return 0f;
        }
    }
}
