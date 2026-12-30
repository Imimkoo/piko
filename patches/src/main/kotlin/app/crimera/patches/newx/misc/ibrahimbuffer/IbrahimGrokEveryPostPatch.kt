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
import app.crimera.patches.newx.models.fieldForOutlinedToStringLabel
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.string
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
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val BOOLEAN_DESCRIPTOR = "Z"
private const val STRING_DESCRIPTOR = "Ljava/lang/String;"

private val grokPostModelFingerprint =
    Fingerprint(
        definingClass = "Lcom/p104x/urt/items/post/",
        name = "toString",
        returnType = STRING_DESCRIPTOR,
        parameters = emptyList(),
        filters = listOf(
            string("AvailablePost(entryId=", comparison = StringComparisonType.STARTS_WITH),
        ),
    )

private val grokNotificationPostFingerprint =
    Fingerprint(
        definingClass = "Lcom/p104x/urt/items/notification/",
        name = "toString",
        returnType = STRING_DESCRIPTOR,
        parameters = emptyList(),
        filters = listOf(
            string("PostMessage(icon=", comparison = StringComparisonType.STARTS_WITH),
        ),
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
            fun forceBooleanFields(modelDescriptor: String, fields: List<FieldReference>, label: String) {
                if (fields.isEmpty()) throw PatchException("Ibrahim Grok: no fields provided for $label")
                fields.forEach { field ->
                    if (field.type != BOOLEAN_DESCRIPTOR || field.definingClass != modelDescriptor) {
                        throw PatchException("Ibrahim Grok: unexpected field for $label: $field")
                    }
                }

                val model = mutableClassDefBy(modelDescriptor)
                fields.forEach { field ->
                    val declaration =
                        requireExactlyOne(
                            "Ibrahim Grok field declaration ($label)",
                            model.fields.filter {
                                it.name == field.name && it.type == field.type
                            },
                        )
                    declaration.removeFlags(AccessFlags.FINAL)
                }

                val constructor =
                    requireExactlyOne(
                        "Ibrahim Grok primary constructor ($label)",
                        model.methods.filter { method ->
                            if (method.name != "<init>") return@filter false
                            fields.all { field ->
                                method.instructions.any { instruction ->
                                    instruction.opcode == Opcode.IPUT_BOOLEAN &&
                                        instruction.getReference<FieldReference>()?.toString() == field.toString()
                                }
                            }
                        },
                    ) { it.toString() }

                val receiverRegister = constructor.p0Register
                val implementation =
                    constructor.implementation
                        ?: throw PatchException("Ibrahim Grok constructor has no implementation: $label")
                if (implementation.registerCount < 2) {
                    throw PatchException("Ibrahim Grok constructor has too few registers: $label")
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
                    throw PatchException("Ibrahim Grok constructor has no return-void: $label")
                }

                returnIndices.forEach { returnIndex ->
                    constructor.insertHook(index = returnIndex, relocateBranchTargets = true) {
                        if (receiverRegister > 15) {
                            move(targetReceiver, receiverRegister, model.type)
                        }
                        constInt(scratch, 1)
                        fields.forEach { field -> iput(scratch, targetReceiver, field) }
                    }
                }
            }

            val postModelMatches = grokPostModelFingerprint.scopedMatchAllOrNull().orEmpty()
            if (postModelMatches.size != 1) {
                throw PatchException(
                    "Ibrahim X 12.54.3 Grok post model: expected one match, found ${postModelMatches.size}",
                )
            }
            val postModelMatch = postModelMatches.single()
            val postModelDescriptor = postModelMatch.originalClassDef.type
            val showAskGrokField =
                postModelMatch.originalMethod.fieldForOutlinedToStringField("showAskGrokButton")
            val showAskGrokInActionBarField =
                postModelMatch.originalMethod.fieldForOutlinedToStringField("showsAskGrokInActionBar")
            forceBooleanFields(
                postModelDescriptor,
                listOf(showAskGrokField, showAskGrokInActionBarField),
                "timeline post",
            )

            val notificationModelMatches =
                grokNotificationPostFingerprint.scopedMatchAllOrNull().orEmpty()
            if (notificationModelMatches.size != 1) {
                throw PatchException(
                    "Ibrahim X 12.54.3 Grok notification-post model: expected one match, found " +
                        notificationModelMatches.size,
                )
            }
            val notificationModelMatch = notificationModelMatches.single()
            val notificationModelDescriptor = notificationModelMatch.originalClassDef.type
            val notificationGrokField =
                notificationModelMatch.originalMethod.fieldForOutlinedToStringLabel(
                    ", showsAskGrokInActionBar=",
                )
            forceBooleanFields(
                notificationModelDescriptor,
                listOf(notificationGrokField),
                "notification post",
            )
        }
    }
