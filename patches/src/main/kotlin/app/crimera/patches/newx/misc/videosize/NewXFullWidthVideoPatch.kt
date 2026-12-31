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
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference

private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
private const val PLAYER_CONFIG = "Lcom/x/media/playback/y0;"
private const val ASPECT_RATIO_METHOD =
    "Landroidx/compose/foundation/layout/s3;->e($MODIFIER" +
        "F)$MODIFIER"
private const val VIDEO_CONFIG_DESCRIPTOR = "Lcom/x/media/playback/y0;"
private const val VIDEO_ASPECT_RATIO_FIELD =
    "Lcom/x/media/playback/y0;->p:Ljava/lang/Float;"
private const val FLOAT_VALUE_METHOD = "Ljava/lang/Float;->floatValue()F"

private const val SCREEN_WIDTH_HELPER =
    "Lapp/morphe/extension/newx/videosize/NewXVideoDisplay;->screenWidthDp()F"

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
        description = "Lets inline videos expand to the screen width while preserving their source aspect ratio.",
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
    val aspectCall = requireExactlyOne(
        "NewX inline video aspect-ratio modifier",
        code.mapIndexedNotNull { index, instruction ->
            val reference = instruction.getReference<MethodReference>() ?: return@mapIndexedNotNull null
            index.takeIf {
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

        val ratioObjectRegister = scratchRegister(RegisterLimit.FOUR_BIT)
        move(ratioObjectRegister, configRegister, VIDEO_CONFIG_DESCRIPTOR)
        iget(
            ratioObjectRegister,
            ratioObjectRegister,
            ImmutableFieldReference(VIDEO_CONFIG_DESCRIPTOR, "p", "Ljava/lang/Float;"),
        )
        // A missing/invalid ratio falls back to X's native 1:1 setting rather than crashing.
        ifEqz(ratioObjectRegister, Target.Original)
        invokeVirtual(methodReference(FLOAT_VALUE_METHOD), ratioObjectRegister)
        moveResult(11, "F")
    }
}
