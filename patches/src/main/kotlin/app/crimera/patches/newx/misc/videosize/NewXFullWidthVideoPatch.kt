/*
 * Copyright (C) 2026 Ibrahim
 * NewX inline video sizing control.
 */

package app.crimera.patches.newx.misc.videosize

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.methodReference
import app.crimera.bytecode.insertHook
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.parameterDescriptors
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXToggle
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.settings.SettingReadRegisterConstraint
import app.crimera.patches.settings.injectRead
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.getReference
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
private const val PLAYER_CONFIG = "Lcom/x/media/playback/y0;"
private const val ASPECT_RATIO_METHOD =
    "Landroidx/compose/foundation/layout/s3;->e($MODIFIER" +
        "F)$MODIFIER"
private const val VIDEO_OUTPUT_MODIFIER =
    "Lcom/x/media/playback/videooutput/y;->h($MODIFIER" +
        "Lkotlin/jvm/functions/Function0;)$MODIFIER"
private const val VIDEO_CONFIG_DESCRIPTOR = "Lcom/x/media/playback/y0;"
private const val ASPECT_RATIO_HELPER =
    "Lapp/morphe/extension/newx/videosize/NewXVideoDisplay;->originalAspectRatio(Ljava/lang/Object;)F"

private val inlinePlayerFingerprint = Fingerprint(
    definingClass = "Lcom/x/media/playback/s3;",
    name = "g",
    returnType = "V",
    custom = { method, _ ->
        AccessFlags.STATIC.isSet(method.accessFlags) && method.parameterDescriptors() == listOf(
            "Landroidx/media3/exoplayer/ExoPlayer;",
            "Lkotlin/jvm/functions/Function0;",
            "Z",
            "Lkotlin/jvm/functions/Function1;",
            "Lkotlin/jvm/functions/Function1;",
            PLAYER_CONFIG,
            "Z",
            "Landroidx/compose/runtime/Composer;",
            "I",
        )
    },
)

@Suppress("unused")
val newXFullWidthVideoPatch =
    patch(
        name = "NewX: Original-size inline videos",
        description = "Displays inline videos using the source aspect ratio instead of X square feed frame.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXExtensionPatch)
        category("NewX patches")

        val fullWidthVideo = newXToggle(
            id = "newx.video.full_width_inline",
            category = Categories.POST_ACTIONS_MEDIA,
            strings = settingStrings(
                "piko_newx_full_width_video_title",
                summary = "piko_newx_full_width_video_summary",
            ),
            order = 150,
            defaultValue = false,
        )

        execute {
            val match = requireExactlyOne(
                "NewX inline PlayerView composable",
                inlinePlayerFingerprint.scopedMatchAll(),
            ) { it.originalMethod.toString() }

            patchInlinePlayer(match.method, fullWidthVideo)
        }
    }

private fun patchInlinePlayer(
    method: MutableMethod,
    setting: app.crimera.patches.settings.ToggleSettingDefinition,
) {
    val code = method.instructions
    val videoOutputCall = requireExactlyOne(
        "NewX inline video output modifier attachment",
        code.mapIndexedNotNull { index, instruction ->
            val reference = instruction.getReference<MethodReference>() ?: return@mapIndexedNotNull null
            index.takeIf {
                instruction.opcode in setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE) &&
                    reference.toString() == VIDEO_OUTPUT_MODIFIER
            }
        },
    )
    // The composable contains another aspectRatio() for an unrelated child. Only the aspect ratio
    // immediately before the actual video-output modifier belongs to the inline video frame.
    val aspectCall = requireExactlyOne(
        "NewX inline video frame aspect-ratio modifier",
        code.mapIndexedNotNull { index, instruction ->
            val reference = instruction.getReference<MethodReference>() ?: return@mapIndexedNotNull null
            index.takeIf {
                it < videoOutputCall &&
                    instruction.opcode in setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE) &&
                    reference.toString() == ASPECT_RATIO_METHOD
            }
        },
    )
    // X currently feeds a constant 1.0f to Modifier.aspectRatio(), forcing every feed video
    // into a square parent. The player config already contains the source ratio in y0.p.
    val settingRead = setting.injectRead(
        method = method,
        index = aspectCall,
        registerConstraint = SettingReadRegisterConstraint.FOUR_BIT,
    )
    val configParameterIndex = method.parameterTypes.indexOfFirst {
        it.toString() == VIDEO_CONFIG_DESCRIPTOR
    }
    if (configParameterIndex < 0) {
        throw IllegalStateException("NewX inline player config parameter was not found")
    }
    val configRegister = method.p0Register + configParameterIndex

    method.insertHook(settingRead.nextIndex, relocateBranchTargets = false) {
        // X's default (1:1) behavior remains untouched when the toggle is off.
        ifEqz(settingRead.register, Target.Original)

        val configLowRegister = scratchRegister(RegisterLimit.FOUR_BIT)
        move(configLowRegister, configRegister, VIDEO_CONFIG_DESCRIPTOR)
        // The helper validates null, NaN and zero ratios and falls back to X's native 1:1 ratio.
        invokeStatic(methodReference(ASPECT_RATIO_HELPER), configLowRegister)
        moveResult(11, "F")
    }
}
