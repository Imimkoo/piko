/*
 * Copyright (C) 2026 Ibrahim X
 *
 * Ibrahim's buffer extension for Piko 3.14 / X 12.54.3.
 */

package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.removeFlags
import com.android.tools.smali.dexlib2.AccessFlags

private const val LOAD_CONTROL_CLASS = "Landroidx/media3/exoplayer/i;"
private const val LOAD_PARAMETERS_CLASS = "Landroidx/media3/exoplayer/x0;"
private const val BUFFER_CONTROL_CLASS = "Lapp/morphe/extension/newx/misc/IbrahimBufferControl;"
private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val INSTALL_HOOK = "$BUFFER_CONTROL_CLASS->install()V"
private const val START_HOOK =
    "$BUFFER_CONTROL_CLASS->beforeShouldStartPlayback(Ljava/lang/Object;Ljava/lang/Object;)V"
private const val CONTINUE_HOOK =
    "$BUFFER_CONTROL_CLASS->shouldThrottle(Ljava/lang/Object;)Z"

private val IBRAHIM_X_12543_COMPATIBILITY =
    Compatibility(
        name = "Ibrahim X Buffer Control",
        packageName = "com.twitter.android",
        apkFileType = ApkFileType.APKM,
        appIconColor = 0x000000,
        targets = listOf(AppTarget(version = "12.54.3-prod.01", minSdk = 29)),
    )

@Suppress("unused")
val ibrahimBufferControlPatch =
    patch(
        name = "Ibrahim: Buffer Control",
        description =
            "Adds a live buffer chip beside X playback speed controls, toggles 3/2 and 4/3 second presets, and limits Media3 prefetch for inline and immersive players.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(IBRAHIM_X_12543_COMPATIBILITY)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            val loadControl = mutableClassDefBy(LOAD_CONTROL_CLASS)
            val thresholdNames = setOf("h", "i", "j", "k")
            val thresholdFields =
                loadControl.fields.filter { field ->
                    field.name in thresholdNames &&
                        field.type == "J" &&
                        !AccessFlags.STATIC.isSet(field.accessFlags)
                }
            if (thresholdFields.size != 4) {
                throw PatchException(
                    "Ibrahim Buffer Control: expected Media3 threshold fields h/i/j/k, found " +
                        thresholdFields.joinToString { "${it.name}:${it.type}" },
                )
            }
            thresholdFields.forEach { field -> field.removeFlags(AccessFlags.FINAL) }

            val shouldContinueLoading =
                requireExactlyOne(
                    "X 12.54.3 Media3 DefaultLoadControl.shouldContinueLoading",
                    loadControl.methods.filter { method ->
                        method.name == "b" &&
                            method.returnType == "Z" &&
                            method.parameterTypes.map(CharSequence::toString) ==
                            listOf(LOAD_PARAMETERS_CLASS)
                    },
                )
            val continueParameterRegister = shouldContinueLoading.p0Register + 1
            shouldContinueLoading.insertHook(
                index = 0,
                excludedRegisters =
                    (shouldContinueLoading.p0Register until
                        (shouldContinueLoading.p0Register +
                            shouldContinueLoading.numberOfParameterRegisters)).toList(),
                relocateBranchTargets = false,
            ) {
                val throttleRegister = scratchRegister(RegisterLimit.BYTE)
                move(throttleRegister, continueParameterRegister, OBJECT_DESCRIPTOR)
                invokeStatic(methodReference(CONTINUE_HOOK), throttleRegister)
                moveResult(throttleRegister, "Z")
                ifEqz(throttleRegister, Target.Original)
                constInt(throttleRegister, 0)
                returnValue(throttleRegister)
            }

            val shouldStartPlayback =
                requireExactlyOne(
                    "X 12.54.3 Media3 DefaultLoadControl.shouldStartPlayback",
                    loadControl.methods.filter { method ->
                        method.name == "e" &&
                            method.returnType == "Z" &&
                            method.parameterTypes.map(CharSequence::toString) ==
                            listOf(LOAD_PARAMETERS_CLASS)
                    },
                )
            shouldStartPlayback.addInstructions(
                0,
                """
                    invoke-static {p0, p1}, $START_HOOK
                """.trimIndent(),
            )

            // The UI must be installed at Application.onCreate. Earlier builds only
            // patched the playback threshold method; that left the activity scanner
            // dormant, so the chip could be missing from the immersive player.
            newXInitHook.fingerprint.method.insertHook(
                index = 0,
                relocateBranchTargets = true,
            ) {
                invokeStatic(methodReference(INSTALL_HOOK))
            }
        }
    }
