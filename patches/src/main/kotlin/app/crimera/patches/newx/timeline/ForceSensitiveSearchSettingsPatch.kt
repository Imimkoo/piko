package app.crimera.patches.newx.timeline

import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val BOOLEAN_CLASS = "Ljava/lang/Boolean;"
private const val BOOLEAN_FALSE = "Ljava/lang/Boolean;->FALSE:Ljava/lang/Boolean;"
private const val SEARCH_SAFETY_SETTINGS = "Lcom/x/models/search/t0;"
private const val SEARCH_SAFETY_COLUMN = "Lcom/x/repositories/search/safety/g;"

/**
 * X 12.53.0 keeps search-safety preferences in response models separate from the
 * media-warning model. Override the client-side values before those models are read:
 * hideSensitiveContent=false, removeBlockedAndMutedAccounts=false,
 * optInFiltering=false and optInBlocking=false.
 *
 * This can expose results X actually returns to the client. It cannot retrieve posts
 * that the X service itself omitted from the response.
 */
@Suppress("unused")
val newXForceSensitiveSearchSettingsPatch =
    patch(
        name = "NewX: Force sensitive search settings",
        description = "Disables client-side sensitive-search filtering and blocked/muted result removal.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")

        execute {
            forceSearchSafetyFields(
                SEARCH_SAFETY_SETTINGS,
                listOf(
                    ForcedField("a", BOOLEAN_CLASS, false, "hideSensitiveContent"),
                    ForcedField("b", "Z", false, "removeBlockedAndMutedAccounts"),
                ),
                listOf(
                    "SearchSafetySettings(hideSensitiveContent=",
                    ", removeBlockedAndMutedAccounts=",
                ),
            )
            forceSearchSafetyFields(
                SEARCH_SAFETY_COLUMN,
                listOf(
                    ForcedField("a", BOOLEAN_CLASS, false, "optInFiltering"),
                    ForcedField("b", BOOLEAN_CLASS, false, "optInBlocking"),
                ),
                listOf(
                    "SearchSafetyColumn(optInFiltering=",
                    ", optInBlocking=",
                ),
            )
        }
    }

private data class ForcedField(
    val name: String,
    val type: String,
    val objectBoolean: Boolean,
    val label: String,
)

private fun forceSearchSafetyFields(
    classDescriptor: String,
    forcedFields: List<ForcedField>,
    expectedLabels: List<String>,
) {
    val model = mutableClassDefBy(classDescriptor)

    val toStringMatches = model.methods.filter { method ->
        method.name == "toString" &&
            expectedLabels.all { label ->
                method.instructions.any { instruction ->
                    instruction.getReference<StringReference>()?.string == label
                }
            }
    }
    if (toStringMatches.size != 1) {
        throw PatchException(
            "Expected one $classDescriptor search-safety toString model with labels " +
                expectedLabels.joinToString(), 
        )
    }

    forcedFields.forEach { forced ->
        val field = model.fields.singleOrNull { it.name == forced.name && it.type == forced.type }
            ?: throw PatchException(
                "Expected one $classDescriptor field ${forced.name}:${forced.type}",
            )
        var patchedWrites = 0
        val constructors = model.methods.filter { it.name == "<init>" && it.implementation != null }
        constructors.forEach { method ->
            val writes = method.instructions.withIndex()
                .filter { (_, instruction) ->
                    val expectedOpcode = if (forced.type == "Z") Opcode.IPUT_BOOLEAN else Opcode.IPUT_OBJECT
                    instruction.opcode == expectedOpcode &&
                        instruction.getReference<FieldReference>()?.toString() == field.toString()
                }
                .sortedByDescending { it.index }

            writes.forEach { (index, instruction) ->
                val write = instruction as? TwoRegisterInstruction
                    ?: throw PatchException(
                        "Unexpected search-safety field write for ${forced.label} in $method",
                    )
                val sourceRegister = write.registerA
                val replacement = if (forced.objectBoolean) {
                    "sget-object v$sourceRegister, $BOOLEAN_FALSE"
                } else {
                    "const/16 v$sourceRegister, 0x0"
                }
                method.addInstructions(index, replacement)
                patchedWrites++
            }
        }
        if (patchedWrites == 0) {
            throw PatchException(
                "Could not force any constructor writes for ${forced.label} in $classDescriptor",
            )
        }
    }
}
