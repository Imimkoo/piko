package app.morphe.extension.newx.settings;

import android.app.Activity;

import app.morphe.extension.crimera.settings.SettingsActionHandler;
import app.morphe.extension.newx.misc.IbrahimBufferControl;

/** Opens Ibrahim's persisted video-buffer profiles from Piko Settings. */
public final class IbrahimBufferSettingsAction implements SettingsActionHandler {
    @Override
    public void run(Activity activity) {
        IbrahimBufferControl.showBufferSettings(activity);
    }
}
