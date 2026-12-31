package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch

private const val SUBTITLE_VIEW_CLASS = "Landroidx/media3/ui/SubtitleView;"
private const val CUES_HOOK =
    "Lapp/morphe/extension/newx/misc/IbrahimCaptionTranslator;->onCues(Ljava/lang/Object;Ljava/util/List;)V"

@Suppress("unused")
val ibrahimCaptionPatch =
    patch(
        name = "Ibrahim: Arabic Captions",
        description = "Automatically translates video captions to Arabic.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            val setters =
                mutableClassDefBy(SUBTITLE_VIEW_CLASS).methods.filter { method ->
                    method.returnType == "V" &&
                        method.parameterTypes.map(CharSequence::toString) == listOf("Ljava/util/List;")
                }
            if (setters.size != 1) {
                throw PatchException(
                    "Ibrahim Arabic Captions: expected one SubtitleView cue setter, found " +
                        setters.joinToString { it.name },
                )
            }
            setters.single().addInstructions(
                0,
                "invoke-static/range {p0 .. p1}, $CUES_HOOK",
            )
        }
    }
