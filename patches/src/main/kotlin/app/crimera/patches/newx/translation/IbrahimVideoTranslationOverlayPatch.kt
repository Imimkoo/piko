/*
 * Copyright (C) 2027 Ibrahim X
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.translation

import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.models.newXPostModelResolutionPatch
import app.crimera.patches.newx.models.newXTimelineModelResolutionPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.patch

/**
 * Reads X's existing translated-post model and stores its Arabic text for the active
 * Media3 video overlay. It does not replace X's translator or issue translation requests.
 */
@Suppress("unused")
val ibrahimVideoTranslationOverlayPatch =
    patch(
        name = "Ibrahim: Video Translation Overlay",
        description = "Shows X's existing translated post text over the playing video.",
        default = false,
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(
            newXExtensionPatch,
            newXTimelineModelResolutionPatch,
            newXPostModelResolutionPatch,
        )

        execute {
            val path = resolveTranslationPath()
            val automaticPath = resolveAutomaticTranslationPath(path)
            patchVideoTranslationCache(path, automaticPath)
        }
    }
