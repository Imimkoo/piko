package app.morphe.extension.newx.misc;

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.Utils;
import kotlin.jvm.functions.Function0;

/**
 * Localizes the native X immersive-video menu rows to Arabic and appends Ibrahim's
 * buffer-settings action to that exact sheet. Rows are recreated through their own
 * constructor so the original action callbacks and icons remain intact.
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
        List<?> localized = localizeNativeRows(original);
        Context context = Utils.getContext();
        if (context == null) return localized;

        try {
            ArrayList<Object> updated = new ArrayList<>(localized.size() + 2);
            updated.addAll(localized);

            if (SettingsRegistry.getBooleanOrDefault(MENU_SETTING_ID, true)
                    && IbrahimBufferControl.hasActivePlayer()) {
                Object bufferRow = createRow(
                        context,
                        BUFFER_LABEL_NAME,
                        BUFFER_ICON_NAME,
                        new IbrahimBufferSettingsMenuAction());
                if (bufferRow != null) updated.add(bufferRow);
            }

            // Always expose the user's viewing history in the video player menu.
            Object historyRow = createRow(
                    context,
                    "piko_newx_ibrahim_watch_history_title",
                    BUFFER_ICON_NAME,
                    new IbrahimWatchHistoryMenuAction());
            if (historyRow != null) updated.add(historyRow);
            return updated;
        } catch (Throwable error) {
            Log.w(TAG, "Could not add Ibrahim actions to X's immersive video menu", error);
            return localized;
        }
    }

    private static List<?> localizeNativeRows(List<?> original) {
        if (original.isEmpty()) return original;
        ArrayList<Object> updated = new ArrayList<>(original.size());
        boolean changed = false;
        for (Object row : original) {
            Object localized = localizeNativeRow(row);
            updated.add(localized);
            changed |= localized != row;
        }
        return changed ? updated : original;
    }

    private static Object localizeNativeRow(Object row) {
        if (row == null) return null;
        try {
            Class<?> iconClass = Class.forName(ICON_CLASS_NAME);
            Object icon = readFieldValue(row, iconClass);
            Object titleValue = readFieldValue(row, String.class);
            Object actionValue = readFieldValue(row, Function0.class);
            if (icon == null || !(titleValue instanceof String) || !(actionValue instanceof Function0)) {
                return row;
            }

            String localizedTitle = arabicLabel((String) titleValue);
            if (localizedTitle == null || localizedTitle.equals(titleValue)) return row;

            for (Constructor<?> constructor : row.getClass().getDeclaredConstructors()) {
                Class<?>[] parameters = constructor.getParameterTypes();
                if (parameters.length != 3
                        || parameters[1] != String.class
                        || !Function0.class.isAssignableFrom(parameters[2])
                        || !parameters[0].isInstance(icon)) {
                    continue;
                }
                constructor.setAccessible(true);
                return constructor.newInstance(icon, localizedTitle, actionValue);
            }
            Log.w(TAG, "Could not rebuild Arabic X video menu row: " + titleValue);
        } catch (Throwable error) {
            Log.w(TAG, "Could not localize one native X video menu row", error);
        }
        return row;
    }

    private static Object readFieldValue(Object instance, Class<?> wantedType) throws Exception {
        for (Class<?> type = instance.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())
                        || !wantedType.isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(instance);
                    if (value != null && wantedType.isInstance(value)) return value;
                } catch (Throwable ignored) {
                    // Try the next field; obfuscated row classes can have synthetic fields.
                }
            }
        }
        return null;
    }

    private static String arabicLabel(String source) {
        String label = source == null ? "" : source.trim();
        String normalized = label.toLowerCase(Locale.ROOT);
        if ("auto-advance".equals(normalized) || "auto advance".equals(normalized)) {
            return "تشغيل الفيديو التالي تلقائيًا";
        }
        if ("quality".equals(normalized) || "video quality".equals(normalized)) {
            return "الجودة";
        }
        if ("go to tweet".equals(normalized) || "go to post".equals(normalized)) {
            return "الانتقال إلى المنشور";
        }
        if ("download video".equals(normalized) || "save video".equals(normalized)) {
            return "تنزيل الفيديو";
        }
        if ("add to offline".equals(normalized) || "add to offline videos".equals(normalized)) {
            return "إضافة إلى المشاهدة دون اتصال";
        }
        if ("not interested in this".equals(normalized)
                || "not interested".equals(normalized)) {
            return "لست مهتمًا بهذا";
        }
        if ("report".equals(normalized) || "report post".equals(normalized)
                || "report tweet".equals(normalized)) {
            return "الإبلاغ عن تغريدة";
        }
        return null;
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
            if (parameters.length != 3
                    || parameters[1] != String.class
                    || !Function0.class.isAssignableFrom(parameters[2])
                    || !parameters[0].isInstance(icon)) {
                continue;
            }
            constructor.setAccessible(true);
            return constructor.newInstance(icon, label, action);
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
