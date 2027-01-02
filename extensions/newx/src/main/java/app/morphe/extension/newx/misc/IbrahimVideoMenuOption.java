package app.morphe.extension.newx.misc;

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.shared.Utils;

/** Adds one Ibrahim buffer-settings row to X's own immersive-video options sheet. */
public final class IbrahimVideoMenuOption {
    private static final String TAG = "IbrahimVideoMenu";
    private static final String BUFFER_LABEL_NAME = "piko_newx_ibrahim_buffer_menu_action_title";
    private static final String BUFFER_ICON_NAME = "ic_vector_settings_stroke";
    private static final String ROW_CLASS_NAME = "com.x.ui.immersive.chrome.o2";
    private static final String ICON_CLASS_NAME = "com.x.icons.b";

    private IbrahimVideoMenuOption() { }

    public static List<?> appendIbrahimBufferOption(List<?> original) {
        if (original == null || !IbrahimBufferControl.hasActivePlayer()) return original;
        try {
            Context context = Utils.getContext();
            if (context == null) return original;
            Object row = createBufferRow(context);
            if (row == null) return original;

            ArrayList<Object> result = new ArrayList<>(original.size() + 1);
            result.addAll(original);
            result.add(row);
            return result;
        } catch (Throwable error) {
            Log.w(TAG, "Could not add buffer settings to X's native video menu", error);
            return original;
        }
    }

    private static Object createBufferRow(Context context) throws Exception {
        int labelId = context.getResources().getIdentifier(
                BUFFER_LABEL_NAME, "string", context.getPackageName());
        int iconId = context.getResources().getIdentifier(
                BUFFER_ICON_NAME, "drawable", context.getPackageName());
        if (labelId == 0 || iconId == 0) {
            throw new Resources.NotFoundException("Missing Ibrahim buffer menu label or native X icon");
        }

        String label = context.getString(labelId);
        Object icon = findIcon(iconId);
        if (icon == null) throw new NoSuchFieldException("Native X settings icon not found");

        Class<?> rowClass = Class.forName(ROW_CLASS_NAME);
        for (Constructor<?> constructor : rowClass.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length != 3
                    || parameters[1] != String.class
                    || !kotlin.jvm.functions.Function0.class.isAssignableFrom(parameters[2])
                    || !parameters[0].isInstance(icon)) {
                continue;
            }
            constructor.setAccessible(true);
            return constructor.newInstance(
                    icon,
                    label,
                    new IbrahimBufferSettingsMenuAction());
        }
        throw new NoSuchMethodException("X immersive video menu row constructor not found");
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
                // Continue searching X's native icon catalog.
            }
        }
        return null;
    }
}
