package app.morphe.extension.newx.misc;

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.Utils;
import kotlin.jvm.functions.Function0;

/**
 * Adds one Ibrahim action to X's immersive video options list.
 * The row and icon are resolved from the active X release at runtime; the patcher
 * separately verifies the host Compose builder before this bridge is installed.
 */
public final class IbrahimVideoMenuOption {
    private static final String TAG = "IbrahimVideoMenu";
    private static final String MENU_SETTING_ID =
            "newx.post_actions_media.ibrahim_buffer.show_in_video_menu";
    private static final String LABEL_NAME = "piko_newx_ibrahim_background_audio_title";
    private static final String ICON_NAME = "ic_vector_audio";

    private IbrahimVideoMenuOption() {
    }

    public static List<?> appendBackgroundAudioOption(List<?> original) {
        if (original == null || original.isEmpty()
                || !SettingsRegistry.getBooleanOrDefault(MENU_SETTING_ID, true)
                || !IbrahimBufferControl.hasActivePlayer()) {
            return original;
        }

        try {
            Context context = Utils.getContext();
            if (context == null) return original;
            Object row = createRow(context);
            if (row == null) return original;

            ArrayList<Object> updated = new ArrayList<>(original.size() + 1);
            updated.addAll(original);
            updated.add(row);
            return updated;
        } catch (Throwable error) {
            Log.w(TAG, "Could not add Ibrahim audio action to X's immersive video menu", error);
            return original;
        }
    }

    private static Object createRow(Context context) throws Exception {
        int labelId = context.getResources().getIdentifier(
                LABEL_NAME, "string", context.getPackageName());
        int iconId = context.getResources().getIdentifier(
                ICON_NAME, "drawable", context.getPackageName());
        if (labelId == 0 || iconId == 0) {
            throw new Resources.NotFoundException("Missing Ibrahim video menu label or audio icon");
        }

        String label = context.getString(labelId);
        Object icon = findIcon(iconId);
        if (icon == null) throw new NoSuchFieldException("X audio icon was not found");

        Class<?> rowClass = Class.forName("com.x.ui.immersive.chrome.o2");
        for (Constructor<?> constructor : rowClass.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length != 3
                    || parameters[1] != String.class
                    || !Function0.class.isAssignableFrom(parameters[2])
                    || !parameters[0].isInstance(icon)) {
                continue;
            }
            constructor.setAccessible(true);
            return constructor.newInstance(icon, label, new IbrahimBackgroundAudioAction());
        }
        throw new NoSuchMethodException("X immersive video menu option constructor was not found");
    }

    private static Object findIcon(int resourceId) throws Exception {
        Class<?> iconClass = Class.forName("com.x.icons.b");
        Class<?> iconCatalog = Class.forName("com.x.icons.a");
        Field resourceField = iconClass.getField("a");

        for (Field field : iconCatalog.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())
                    || !iconClass.isAssignableFrom(field.getType())) {
                continue;
            }
            try {
                field.setAccessible(true);
                Object value = field.get(null);
                if (value != null && resourceField.getInt(value) == resourceId) return value;
            } catch (Throwable ignored) {
                // Continue scanning the release-specific icon catalog.
            }
        }
        return null;
    }
}
