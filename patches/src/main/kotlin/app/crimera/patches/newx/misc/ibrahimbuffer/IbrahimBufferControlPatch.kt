package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.removeFlags
import com.android.tools.smali.dexlib2.AccessFlags

private const val LOAD_CONTROL_DESCRIPTOR = "Landroidx/media3/exoplayer/i;"
private const val LOAD_PARAMETERS_DESCRIPTOR = "Landroidx/media3/exoplayer/x0;"
private const val BUFFER_CONTROL_DESCRIPTOR =
    "Lapp/morphe/extension/newx/misc/IbrahimBufferControl;"
private const val APPLY_THRESHOLDS_METHOD =
    "$BUFFER_CONTROL_DESCRIPTOR->applyLoadControlThresholds(Ljava/lang/Object;Ljava/lang/Object;)V"
private const val INSTALL_METHOD = "$BUFFER_CONTROL_DESCRIPTOR->install()V"

/**
 * Hooks Media3 DefaultLoadControl.shouldStartPlayback for the pinned X 12.53.0 build.
 * The NewX player pool shares this LoadControl implementation across timeline and immersive video.
 */
@Suppress("unused")
val ibrahimBufferControlPatch =
    patch(
        name = "Ibrahim: Buffer Control",
        description = "Adds per-video Forward Buffer and Resume Buffer controls, with a one-second 2x adjustment.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            // newXExtensionPatch inserts Utils.setContext at index 0 during finalization.
            // Insert at index 0 now so the final order is setContext(), then install().
            newXInitHook.fingerprint.method.insertHook(index = 0, relocateBranchTargets = true) {
                invokeStatic(methodReference(INSTALL_METHOD))
            }

            val loadControlClass = mutableClassDefBy(LOAD_CONTROL_DESCRIPTOR)
            // These thresholds are FINAL in stock Media3. Remove FINAL so the
            // runtime helper can update the values on the existing shared LoadControl instance.
            val thresholdFields = loadControlClass.fields.filter { it.name in setOf("h", "i", "j", "k") }
            if (thresholdFields.size != 4 || thresholdFields.any { it.type != "J" }) {
                throw IllegalStateException(
                    "Unexpected X 12.53.0 Media3 buffer fields: " +
                        thresholdFields.joinToString { "${it.name}:${it.type}" }
                )
            }
            thresholdFields.forEach { field ->
                field.removeFlags(AccessFlags.FINAL)
            }

            val startPlaybackMethod = requireExactlyOne(
                "X 12.53.0 Media3 DefaultLoadControl.shouldStartPlayback",
                loadControlClass.methods.filter { method ->
                    method.name == "e" &&
                        method.returnType == "Z" &&
                        method.parameterTypes.map(CharSequence::toString) ==
                            listOf(LOAD_PARAMETERS_DESCRIPTOR)
                },
            ) { it.toString() }

            val receiver = startPlaybackMethod.p0Register
            startPlaybackMethod.insertHook(index = 0, relocateBranchTargets = true) {
                invokeStatic(
                    methodReference(APPLY_THRESHOLDS_METHOD),
                    receiver,
                    receiver + 1,
                )
            }
        }
    }
