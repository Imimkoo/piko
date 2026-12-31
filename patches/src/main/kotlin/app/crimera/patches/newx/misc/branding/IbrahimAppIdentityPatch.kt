/*
 * Copyright (C) 2026 Ibrahim / Piko contributors.
 *
 * See the repository NOTICE for applicable license terms.
 */

package app.crimera.patches.newx.misc.branding

import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import java.io.File

private const val ICON_NAME = "ibrahim_launcher_icon"
private const val ICON_FOREGROUND = "ibrahim_launcher_image"
private const val DISPLAY_NAME = "إبراهيم X"

private const val ADAPTIVE_ICON_XML = """
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ibrahim_launcher_background" />
    <foreground>
        <inset
            android:drawable="@drawable/ibrahim_launcher_image"
            android:inset="4%" />
    </foreground>
</adaptive-icon>
"""

private const val ICON_COLORS_XML = """
<resources>
    <color name="ibrahim_launcher_background">#06172D</color>
</resources>
"""

@Suppress("unused")
val ibrahimAppIdentityPatch =
    patch(
        name = "NewX: Ibrahim identity",
        description = "Applies Ibrahim's app name and custom adaptive launcher icon.",
        default = false,
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            val embeddedIcon =
                object {}.javaClass.getResourceAsStream("/newx/ibrahim/ibrahim_launcher_image.webp")
                    ?: throw IllegalStateException("Embedded Ibrahim launcher icon is missing")

            val iconFile = resourceFile("res/drawable-nodpi/$ICON_FOREGROUND.webp", copy = false)
            iconFile.parentFile?.mkdirs()
            embeddedIcon.use { input -> iconFile.outputStream().use { output -> input.copyTo(output) } }

            val colorFile = resourceFile("res/values/ibrahim_launcher_colors.xml", copy = false)
            colorFile.parentFile?.mkdirs()
            colorFile.writeText(ICON_COLORS_XML.trimIndent())

            val adaptiveIcon = resourceFile(
                "res/mipmap-anydpi-v26/$ICON_NAME.xml",
                copy = false,
            )
            adaptiveIcon.parentFile?.mkdirs()
            adaptiveIcon.writeText(ADAPTIVE_ICON_XML.trimIndent())

            resourceXml("AndroidManifest.xml").use { document ->
                val application = document.root.elements("application").firstOrNull()
                    ?: throw IllegalStateException("AndroidManifest.xml has no application element")

                application.setAttribute("android:label", DISPLAY_NAME)
                application.setAttribute("android:icon", "@mipmap/$ICON_NAME")
                application.setAttribute("android:roundIcon", "@mipmap/$ICON_NAME")

                // X declares multiple launcher aliases for its seasonal/custom icons. Point all
                // of them to the same identity so an alternate alias cannot restore X branding.
                application.elements("activity-alias").forEach { alias ->
                    if (alias.attribute("android:icon") != null ||
                        alias.attribute("android:roundIcon") != null
                    ) {
                        alias.setAttribute("android:icon", "@mipmap/$ICON_NAME")
                        alias.setAttribute("android:roundIcon", "@mipmap/$ICON_NAME")
                    }
                }
            }
        }
    }
