package app.morphe.extension.newx.misc;

import kotlin.jvm.functions.Function0;

/** Opens Ibrahim's watch-history screen from X's native immersive-video options sheet. */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class IbrahimWatchHistoryMenuAction implements Function0 {
    @Override
    public Object invoke() {
        IbrahimBufferControl.showWatchHistoryFromVideoMenu();
        return null;
    }
}
