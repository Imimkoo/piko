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
import app.crimera.patches.settings.SettingReadRegisterConstraint
import app.crimera.patches.settings.injectRead
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference

private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
private const val PLAYER_CONFIG = "Lcom/x/media/playback/y0;"
private const val VIDEO_OUTPUT_MODIFIER =
    "Lcom/x/media/playback/videooutput/y;->h($MODIFIER" +
        "Lkotlin/jvm/functions/Function0;)$MODIFIER"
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
    val outputCall = requireExactlyOne(
        "NewX inline PlayerView modifier attachment",
        code.mapIndexedNotNull { index, instruction ->
            val reference = instruction.reference as? MethodReference ?: return@mapIndexedNotNull null
            index.takeIf {
                instruction.opcode in setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE) &&
                    reference.toString() == VIDEO_OUTPUT_MODIFIER
            }
        },
    )
    val modifierResult = outputCall + 1
    val resultInstruction = code.getOrNull(modifierResult)
        ?: throw IllegalStateException("NewX inline PlayerView modifier result is missing")
    if (resultInstruction.opcode != Opcode.MOVE_RESULT_OBJECT) {
        throw IllegalStateException("NewX inline PlayerView modifier result is not an object")
    }
    val modifierResultRegister = (resultInstruction as com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction).registerA

    val configParameterIndex = method.parameterTypes.indexOfFirst { it.toString() == PLAYER_CONFIG }
    val configRegister = method.p0Register + configParameterIndex
    if (configRegister < method.p0Register) {
        throw IllegalStateException("NewX inline PlayerView configuration parameter was not found")
    }

    val settingRead = setting.injectRead(
        method = method,
        index = modifierResult + 1,
        registerConstraint = SettingReadRegisterConstraint.FOUR_BIT,
    )

    method.insertHook(settingRead.nextIndex, relocateBranchTargets = false) {
        // Disabled means retain X's exact native sizing. Full-screen playback is already full width.
        ifEqz(settingRead.register, Target.Original)

        val isFullScreen = scratchRegister(RegisterLimit.FOUR_BIT)
        iget(
            isFullScreen,
            configRegister,
            ImmutableFieldReference(PLAYER_CONFIG, "s", "Z"),
        )
        ifNez(isFullScreen, Target.Original)

        val modifierRegister = scratchRegister(RegisterLimit.FOUR_BIT)
        val widthRegister = scratchRegister(RegisterLimit.FOUR_BIT)
        val offsetXRegister = scratchRegister(RegisterLimit.FOUR_BIT)
        val offsetYRegister = scratchRegister(RegisterLimit.FOUR_BIT)

        move(modifierRegister, modifierResultRegister, MODIFIER)
        invokeStatic(methodReference(SCREEN_WIDTH_HELPER))
        moveResult(widthRegister, "F")

        // Compose's requiredWidth modifier: SizeElement with equal min/max width.
        invokeStatic(
            methodReference(
                "Landroidx/compose/foundation/layout/s3;->v($MODIFIER" +
                    "F)$MODIFIER",
            ),
            modifierRegister,
            widthRegister,
        )
        moveResult(modifierRegister, MODIFIER)

        // The inline post's media column is inset by 8dp; offset only the video frame to align
        // its left edge with the viewport. The post text and action bar are untouched.
        constInt(offsetXRegister, java.lang.Float.floatToIntBits(-8.0f))
        constInt(offsetYRegister, 0)
        invokeStatic(
            methodReference(
                "Landroidx/compose/foundation/layout/s3;->a($MODIFIER" +
                    "FF)$MODIFIER",
            ),
            modifierRegister,
            offsetXRegister,
            offsetYRegister,
        )
        moveResult(modifierRegister, MODIFIER)
        move(modifierResultRegister, modifierRegister, MODIFIER)
    }
}
