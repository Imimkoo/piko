package app.morphe.extension.newx.misc;

import kotlin.jvm.functions.Function0;

/** Opens the Ibrahim buffer panel from X's native video-options sheet. */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class IbrahimBufferSettingsMenuAction implements Function0 {
    @Override
    public Object invoke() {
        IbrahimBufferControl.showBufferSettingsFromVideoMenu();
        return null;
    }
}
