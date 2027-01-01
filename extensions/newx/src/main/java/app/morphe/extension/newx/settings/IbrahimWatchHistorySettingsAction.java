package app.morphe.extension.newx.settings;

import android.app.Activity;

import app.morphe.extension.crimera.settings.SettingsActionHandler;
import app.morphe.extension.newx.bookmarks.BookmarkFolders;

/** Opens the locally stored Ibrahim watch history. */
public final class IbrahimWatchHistorySettingsAction implements SettingsActionHandler {
    @Override
    public void run(Activity activity) {
        BookmarkFolders.openWatchHistory(activity);
    }
}
