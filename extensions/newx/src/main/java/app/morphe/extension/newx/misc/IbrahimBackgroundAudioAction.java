package app.morphe.extension.newx.misc;

import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/** Invoked by X's immersive video options sheet. */
public final class IbrahimBackgroundAudioAction implements Function0<Unit> {
    @Override
    public Unit invoke() {
        IbrahimBufferControl.activateBackgroundAudio();
        return Unit.INSTANCE;
    }
}
