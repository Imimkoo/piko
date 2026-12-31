package app.morphe.extension.newx.misc;

import kotlin.jvm.functions.Function0;

/**
 * Compose Function0 bridge for X's immersive video options sheet.
 * The callback return value is ignored by X; returning null avoids linking against
 * a Kotlin Unit singleton name that differs across the Kotlin runtime embedded by X.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class IbrahimBackgroundAudioAction implements Function0 {
    @Override
    public Object invoke() {
        IbrahimBufferControl.activateBackgroundAudio();
        return null;
    }
}
