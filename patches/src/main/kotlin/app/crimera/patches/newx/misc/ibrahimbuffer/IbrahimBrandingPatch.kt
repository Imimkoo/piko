package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.patches.newx.settings.newXSettingsPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.patch.resourceXmlOrNull

@Suppress("unused")
val ibrahimBrandingPatch =
    patch(
        name = "Ibrahim: Brand Identity",
        description = "Changes the launcher identity to Ibrahim X without changing X's package or sign-in flow.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXSettingsPatch)

        execute {
            fun writeResource(path: String, content: String) {
                val file = resourceFile(path, copy = false)
                file.parentFile?.mkdirs()
                file.writeText(content)
            }

            resourceXml("AndroidManifest.xml").use { document ->
                val application = document.elements("application").firstOrNull()
                    ?: throw IllegalStateException("X application manifest node was not found")
                application.setAttribute("android:label", "إبراهيم X")
                application.setAttribute("android:icon", "@mipmap/ibrahim_x_icon")
                application.setAttribute("android:roundIcon", "@mipmap/ibrahim_x_icon_round")
            }

            fun replacePikoBrand(strings: app.morphe.patcher.xml.ResourceXml) {
                strings.elements("string").forEach { element ->
                    val value = element.text ?: return@forEach
                    element.text = value
                        .replace("Piko NewX", "Ibrahim X")
                        .replace("Piko", "Ibrahim X")
                        .replace("piko", "ibrahimx")
                }
                strings.resourceOrNull("piko_newx_settings_title")?.text = "إعدادات إبراهيم X"
                strings.resourceOrNull("piko_newx_patch_version")?.text = "إبراهيم X %s"
                strings.resourceOrNull("piko_newx_settings_open_failed")?.text = "تعذر فتح إعدادات إبراهيم X"
                strings.resourceOrNull("piko_newx_backup_restore_summary")?.text =
                    "حفظ إعدادات إبراهيم X أو استعادتها"
            }
            resourceXml("res/values/strings.xml").use(::replacePikoBrand)
            resourceXmlOrNull("res/values-ar-rSA/strings.xml")?.use(::replacePikoBrand)

            // Add the new value through Patcher's resource XML API. Writing a fresh
            // values XML with resourceFile() stages the bytes but does not register its
            // resource-table entry; resourceXml(copy = false) does.
            resourceXml("res/values/ibrahim_x_icon_colors.xml", copy = false).use { colors ->
                colors.root.appendChild("color") {
                    setAttribute("name", "ibrahim_x_icon_background")
                    text = "#101820"
                }
            }
            writeResource(
                "res/drawable/ibrahim_x_icon_foreground.xml",
                """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M25,20h13v68h-13z" />
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M55,20h14l-18,29 20,39h-15l-12,-25 -15,25h-15l23,-39 -17,-29h15l10,18z" />
    <path
        android:fillColor="#FF1D9BF0"
        android:pathData="M76,20h9v68h-9z" />
</vector>
""",
            )
            val adaptiveIcon = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ibrahim_x_icon_background" />
    <foreground android:drawable="@drawable/ibrahim_x_icon_foreground" />
</adaptive-icon>
"""
            writeResource("res/mipmap-anydpi-v26/ibrahim_x_icon.xml", adaptiveIcon)
            writeResource("res/mipmap-anydpi-v26/ibrahim_x_icon_round.xml", adaptiveIcon)
        }
    }
