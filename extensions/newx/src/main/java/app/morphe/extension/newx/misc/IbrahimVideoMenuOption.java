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
 * Adds only Ibrahim's buffer settings action to X's original immersive-video menu.
 * Native X menu labels and callbacks are left untouched.
 */
public final class IbrahimVideoMenuOption {
    private static final String TAG = "IbrahimVideoMenu";
    private static final String MENU_SETTING_ID =
            "newx.post_actions_media.ibrahim_buffer.show_in_video_menu";
    private static final String BUFFER_LABEL_NAME = "piko_newx_ibrahim_buffer_menu_action_title";
    private static final String BUFFER_ICON_NAME = "ic_vector_settings_stroke";
    private static final String ROW_CLASS_NAME = "com.x.ui.immersive.chrome.o2";
    private static final String ICON_CLASS_NAME = "com.x.icons.b";

    private IbrahimVideoMenuOption() {
    }

    public static List<?> appendIbrahimBufferOption(List<?> original) {
        if (original == null) return null;
        try {
            Context context = Utils.getContext();
            if (context == null
                    || !SettingsRegistry.getBooleanOrDefault(MENU_SETTING_ID, true)
                    || !IbrahimBufferControl.hasActivePlayer()) {
                return original;
            }

            Object bufferRow = createRow(
                    context,
                    BUFFER_LABEL_NAME,
                    BUFFER_ICON_NAME,
                    new IbrahimBufferSettingsMenuAction());
            if (bufferRow == null) return original;

            ArrayList<Object> updated = new ArrayList<>(original.size() + 1);
            updated.addAll(original);
            updated.add(bufferRow);
            return updated;
        } catch (Throwable error) {
            Log.w(TAG, "Could not add Ibrahim's buffer action to X's immersive video menu", error);
            return original;
        }
    }

    private static Object createRow(
            Context context,
            String labelResourceName,
            String iconResourceName,
            Function0 action) throws Exception {
        int labelId = context.getResources().getIdentifier(
                labelResourceName, "string", context.getPackageName());
        int iconId = context.getResources().getIdentifier(
                iconResourceName, "drawable", context.getPackageName());
        if (labelId == 0 || iconId == 0) {
            throw new Resources.NotFoundException(
                    "Missing X video menu label or icon: " + labelResourceName);
        }

        String label = context.getString(labelId);
        Object icon = findIcon(iconId);
        if (icon == null) throw new NoSuchFieldException("X video menu icon was not found");

        Class<?> rowClass = Class.forName(ROW_CLASS_NAME);
        for (Constructor<?> constructor : rowClass.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length == 3
                    && parameters[1] == String.class
                    && Function0.class.isAssignableFrom(parameters[2])
                    && parameters[0].isInstance(icon)) {
                constructor.setAccessible(true);
                return constructor.newInstance(icon, label, action);
            }
        }
        throw new NoSuchMethodException("X immersive video menu option constructor was not found");
    }

    private static Object findIcon(int resourceId) throws Exception {
        Class<?> iconClass = Class.forName(ICON_CLASS_NAME);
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
