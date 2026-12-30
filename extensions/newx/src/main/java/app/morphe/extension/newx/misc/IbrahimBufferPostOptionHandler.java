package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;

import java.util.List;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.newx.utils.NewXUtils;

/** Adds Ibrahim Buffer to the three-dot menu while a video player is active. */
public final class IbrahimBufferPostOptionHandler {
    private static final String OPTION_NAME = "None";
    private static final String MENU_SETTING_ID =
            "newx.post_actions_media.ibrahim_buffer.show_in_video_menu";
    private static final String URT_POST_CLASS = "com.x.models.timelines.items.UrtTimelinePost";
    private static final String OPTION_LABEL = "إعدادات بفر إبراهيم";

    private IbrahimBufferPostOptionHandler() {
    }

    public static List<?> addOption(List<?> groups) {
        return NewXPostOptions.addOption(groups, OPTION_NAME, isEnabled());
    }

    public static String labelFor(Object action, Object originalLabel) {
        if (isBufferAction(action)) return OPTION_LABEL;
        return originalLabel instanceof String ? (String) originalLabel : null;
    }

    public static boolean usesIcon(Object action) {
        return isBufferAction(action);
    }

    public static boolean handleOptionAction(Object presenter, Object action) {
        if (!isBufferAction(action)) return false;

        if (!IbrahimBufferControl.hasActivePlayer()) {
            Utils.showToastShort("افتح فيديو أولاً لاستخدام تحكم البفر");
            return true;
        }

        try {
            NewXUtils.PresenterData data = NewXUtils.findPresenterData(presenter, URT_POST_CLASS);
            Context context = data.getContext();
            Activity activity = NewXUtils.findUsableActivity(context);
            if (activity == null) {
                Utils.showToastShort("تعذر العثور على شاشة الفيديو الحالية");
                return true;
            }

            NewXUtils.runOnUiThread(() -> IbrahimBufferControl.showBufferSettings(activity));
            return true;
        } catch (Exception exception) {
            Utils.showToastShort("تعذر فتح إعدادات بفر إبراهيم");
            return true;
        }
    }

    private static boolean isEnabled() {
        return SettingsRegistry.getBooleanOrDefault(MENU_SETTING_ID, true)
                && IbrahimBufferControl.hasActivePlayer();
    }

    private static boolean isBufferAction(Object action) {
        return NewXPostOptions.isAction(action, OPTION_NAME);
    }
}
