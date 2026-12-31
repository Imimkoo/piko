package app.morphe.extension.newx.misc;

import kotlin.jvm.functions.Function0;

/** Opens the buffer panel from the same native X video-options sheet. */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class IbrahimBufferSettingsMenuAction implements Function0 {
    @Override
    public Object invoke() {
        IbrahimBufferControl.showBufferSettingsFromVideoMenu();
        return null;
    }
}
