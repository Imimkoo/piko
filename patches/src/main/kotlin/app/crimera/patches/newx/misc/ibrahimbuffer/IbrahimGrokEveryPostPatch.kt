/*
 * Ibrahim X: expose the native X/Grok action on every post.
 *
 * The action is still handled by X's own post-action pipeline; this patch only
 * enables the model flags that decide whether X renders its Grok action.
 */
package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.bytecode.insertHook
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.models.fieldForOutlinedToStringField
import app.crimera.patches.newx.models.toStringModelFingerprint
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.removeFlags
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val GROK_POST_MODEL = "C109105z6"
private const val BOOLEAN_DESCRIPTOR = "Z"

private val grokPostModelFingerprint =
    toStringModelFingerprint(
        GROK_POST_MODEL,
        "grokPostId",
        "showAskGrokButton",
        "showsAskGrokInActionBar",
    )

@Suppress("unused")
val ibrahimGrokEveryPostPatch =
    patch(
        name = "Ibrahim: Grok on Every Post",
        description = "Enables X's native Ask Grok action and action-bar entry on every post model.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            val modelMatch =
                requireExactlyOne(
                    "Ibrahim X 12.54.3 Grok post model",
                    grokPostModelFingerprint.scopedMatchAllOrNull().orEmpty(),
                ) { it.originalClassDef.type }

            val showAskGrokField =
                modelMatch.originalMethod.fieldForOutlinedToStringField("showAskGrokButton")
            val showAskGrokInActionBarField =
                modelMatch.originalMethod.fieldForOutlinedToStringField("showsAskGrokInActionBar")

            if (showAskGrokField.type != BOOLEAN_DESCRIPTOR ||
                showAskGrokInActionBarField.type != BOOLEAN_DESCRIPTOR
            ) {
                throw PatchException(
                    "Ibrahim Grok: expected boolean X model fields, got " +
                        "$showAskGrokField and $showAskGrokInActionBarField",
                )
            }

            val model = mutableClassDefBy(modelMatch.originalClassDef.type)
            listOf(showAskGrokField, showAskGrokInActionBarField).forEach { field ->
                val declaration =
                    requireExactlyOne(
                        "Ibrahim Grok field declaration",
                        model.fields.filter {
                            it.name == field.name && it.type == field.type && it.definingClass == field.definingClass
                        },
                    )
                declaration.removeFlags(AccessFlags.FINAL)
            }

            val constructor =
                requireExactlyOne(
                    "Ibrahim Grok post-model primary constructor",
                    model.methods.filter { method ->
                        if (method.name != "<init>") return@filter false
                        val instructions = method.instructions
                        listOf(showAskGrokField, showAskGrokInActionBarField).all { field ->
                            instructions.any { instruction ->
                                instruction.opcode == Opcode.IPUT_BOOLEAN &&
                                    instruction.getReference<FieldReference>()?.toString() == field.toString()
                            }
                        }
                    },
                ) { it.toString() }

            val receiverRegister = constructor.p0Register
            val implementation =
                constructor.implementation
                    ?: throw PatchException("Ibrahim Grok post-model constructor has no implementation")
            if (implementation.registerCount < 2) {
                throw PatchException("Ibrahim Grok post-model constructor has too few registers")
            }

            val targetReceiver = if (receiverRegister <= 15) receiverRegister else 0
            val scratch = if (receiverRegister <= 15) {
                if (receiverRegister == 0) 1 else 0
            } else {
                1
            }
            val returnIndices =
                constructor.instructions.indices
                    .filter { constructor.instructions[it].opcode == Opcode.RETURN_VOID }
                    .sortedDescending()
            if (returnIndices.isEmpty()) {
                throw PatchException("Ibrahim Grok post-model constructor has no return-void")
            }

            returnIndices.forEach { returnIndex ->
                constructor.insertHook(index = returnIndex, relocateBranchTargets = true) {
                    if (receiverRegister > 15) {
                        move(targetReceiver, receiverRegister, model.type)
                    }
                    constInt(scratch, 1)
                    iput(scratch, targetReceiver, showAskGrokField)
                    iput(scratch, targetReceiver, showAskGrokInActionBarField)
                }
            }
        }
    }
