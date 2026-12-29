/*
 * Copyright (C) 2026 Ibrahim X
 *
 * The patch is an independent extension for Piko/Morphe. It modifies only the
 * Media3 shouldStartPlayback threshold path used by X 12.53.0.
 */

package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.removeFlags
import com.android.tools.smali.dexlib2.AccessFlags

private const val LOAD_CONTROL_CLASS = "Landroidx/media3/exoplayer/i;"
private const val PLAYBACK_INFO_CLASS = "Landroidx/media3/exoplayer/x0;"
private const val BUFFER_HOOK =
    "Lapp/morphe/extension/newx/misc/IbrahimBufferControl;->beforeShouldStartPlayback(Ljava/lang/Object;Ljava/lang/Object;)V"

@Suppress("unused")
val ibrahimBufferControlPatch =
    patch(
        name = "Ibrahim: Buffer Control",
        description = "Adds live buffer readout and real forward/resume thresholds to every X Media3 player.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            val loadControl = mutableClassDefBy(LOAD_CONTROL_CLASS)
            val thresholdNames = setOf("h", "i", "j", "k")
            val thresholdFields = loadControl.fields.filter { field ->
                field.name in thresholdNames && field.type == "J" &&
                    !AccessFlags.STATIC.isSet(field.accessFlags)
            }
            if (thresholdFields.size != 4) {
                throw PatchException(
                    "Ibrahim Buffer Control: expected four Media3 threshold fields h/i/j/k, found " +
                        thresholdFields.joinToString { "${it.name}:${it.type}" },
                )
            }
            thresholdFields.forEach { field -> field.removeFlags(AccessFlags.FINAL) }

            val shouldStartPlayback = loadControl.methods.singleOrNull { method ->
                method.name == "e" &&
                    method.returnType == "Z" &&
                    method.parameterTypes.map(CharSequence::toString) == listOf(PLAYBACK_INFO_CLASS)
            } ?: throw PatchException(
                "Ibrahim Buffer Control: Media3 DefaultLoadControl.shouldStartPlayback fingerprint changed",
            )

            val hasHook = shouldStartPlayback.implementation?.instructions?.any { instruction ->
                instruction.toString().contains("IbrahimBufferControl")
            } == true
            if (!hasHook) {
                shouldStartPlayback.addInstructions(
                    0,
                    """
                        invoke-static {p0, p1}, $BUFFER_HOOK
                    """.trimIndent(),
                )
            }
        }
    }
