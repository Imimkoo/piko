package app.crimera.patches.newx.misc.videosize

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.Groups
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.choice
import app.crimera.patches.settings.group
import app.crimera.patches.settings.settingStrings
import app.crimera.patches.settings.singleChoice
import app.crimera.patches.settings.toggle
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.p0Register

private const val PLAYER_VIEW_DESCRIPTOR = "Landroidx/media3/ui/PlayerView;"
private const val PLAYER_CONFIG_DESCRIPTOR = "Lcom/x/media/playback/y0;"
private const val CONTROL_HELPER_DESCRIPTOR =
    "Lapp/morphe/extension/newx/misc/NewXInlinePlayerControls;"

private val playerViewUpdateFingerprint = Fingerprint(
    definingClass = "Lcom/x/media/playback/s3;",
    name = "x",
    returnType = "V",
    parameters = listOf(PLAYER_VIEW_DESCRIPTOR, PLAYER_CONFIG_DESCRIPTOR),
)

@Suppress("unused")
val newXInlineVideoControlsPatch =
    patch(
        name = "NewX: Inline video controls and buffer manager",
        description =
            "Adds a seek timeline to inline videos and applies separate live buffer profiles at 1x, 1.5x and 2x playback speed.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXExtensionPatch)
        category("NewX patches")

        newXSettings {
            category(Categories.POST_ACTIONS_MEDIA) {
                group(Groups.VIDEO_PLAYBACK) {
                    toggle(
                        id = "newx.video.inline_seek_bar",
                        strings = settingStrings(
                            "piko_newx_inline_seek_bar_title",
                            summary = "piko_newx_inline_seek_bar_summary",
                        ),
                        order = 100,
                        defaultValue = true,
                    )
                    toggle(
                        id = "newx.video.buffering_enabled",
                        strings = settingStrings(
                            "piko_newx_buffering_enabled_title",
                            summary = "piko_newx_buffering_enabled_summary",
                        ),
                        order = 200,
                        defaultValue = true,
                    )
                    singleChoice(
                        id = "newx.video.buffering_1x",
                        strings = settingStrings(
                            "piko_newx_buffering_1x_title",
                            summary = "piko_newx_buffering_1x_summary",
                        ),
                        order = 300,
                        defaultValue = "balanced",
                        options = listOf(
                            choice("balanced", "piko_newx_buffering_balanced"),
                            choice("high", "piko_newx_buffering_high"),
                            choice("maximum", "piko_newx_buffering_maximum"),
                        ),
                    )
                    singleChoice(
                        id = "newx.video.buffering_1_5x",
                        strings = settingStrings(
                            "piko_newx_buffering_1_5x_title",
                            summary = "piko_newx_buffering_1_5x_summary",
                        ),
                        order = 400,
                        defaultValue = "high",
                        options = listOf(
                            choice("balanced", "piko_newx_buffering_balanced"),
                            choice("high", "piko_newx_buffering_high"),
                            choice("maximum", "piko_newx_buffering_maximum"),
                        ),
                    )
                    singleChoice(
                        id = "newx.video.buffering_2x",
                        strings = settingStrings(
                            "piko_newx_buffering_2x_title",
                            summary = "piko_newx_buffering_2x_summary",
                        ),
                        order = 500,
                        defaultValue = "maximum",
                        options = listOf(
                            choice("balanced", "piko_newx_buffering_balanced"),
                            choice("high", "piko_newx_buffering_high"),
                            choice("maximum", "piko_newx_buffering_maximum"),
                        ),
                    )
                }
            }
        }

        execute {
            val match = requireExactlyOne(
                "NewX shared PlayerView update method",
                playerViewUpdateFingerprint.scopedMatchAll(),
            ) { it.originalMethod.toString() }
            val method = match.method
            val playerViewRegister = method.p0Register

            // The same X update method is used by the embedded feed player and post-detail player.
            // attach() reuses an existing overlay when Compose recomposes or recycles a PlayerView.
            method.insertHook(0, relocateBranchTargets = false) {
                invokeStatic(
                    methodReference("$CONTROL_HELPER_DESCRIPTOR->attach(Ljava/lang/Object;)V"),
                    playerViewRegister,
                )
            }
        }
    }
