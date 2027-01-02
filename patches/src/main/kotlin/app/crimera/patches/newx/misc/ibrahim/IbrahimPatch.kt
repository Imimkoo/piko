package app.crimera.patches.newx.misc.ibrahim

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.models.newXPostModelResolutionPatch
import app.crimera.patches.newx.models.resolvedNewXPostModels
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.Groups
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.settings.newXSettingsPatch
import app.crimera.patches.newx.utils.Constants.BOOKMARK_FOLDERS_DESCRIPTOR
import app.crimera.patches.newx.utils.Constants.OPEN_BOOKMARK_FOLDERS_ACTION_DESCRIPTOR
import app.crimera.patches.newx.misc.inlineactions.parameterRegister
import app.crimera.patches.newx.misc.inlineactions.provesParameterValue
import app.crimera.patches.settings.action
import app.crimera.patches.settings.group
import app.crimera.patches.settings.settingStrings
import app.crimera.patches.settings.toggle
import app.morphe.patcher.string
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val IBRAHIM_CLASS = "Lapp/morphe/extension/newx/misc/Ibrahim;"
private const val PLAYER_VIEW_CLASS = "Landroidx/media3/ui/PlayerView;"
private const val NATIVE_BACKGROUND_CONTROLLER_CLASS = "Lcom/x/media/controller/background/e;"
private const val NATIVE_BACKGROUND_SETTINGS_CLASS = "Lcom/x/media/playback/background/a;"
private const val BOOKMARK_FOLDERS_CLASS = "Lapp/morphe/extension/newx/bookmarks/BookmarkFolders;"
private const val DID_LONG_CLICK_INLINE_ACTION_LABEL = "DidLongClickInlineActionEntry(inlineActionEntry="
private val DIRECT_INVOKES = setOf(Opcode.INVOKE_DIRECT, Opcode.INVOKE_DIRECT_RANGE)

private object DidLongClickInlineActionEntryFingerprint : Fingerprint(
    name = "toString",
    returnType = "Ljava/lang/String;",
    parameters = emptyList(),
    filters = listOf(string(DID_LONG_CLICK_INLINE_ACTION_LABEL)),
)

private fun resolveIbrahimInlineActionEventHandler(longClickEventDescriptor: String): MutableMethod {
    val matches = Fingerprint(
        returnType = "V",
        custom = { method, _ ->
            com.android.tools.smali.dexlib2.AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.parameterTypes.isNotEmpty() &&
                method.implementation?.instructions?.any { instruction ->
                    instruction.opcode == Opcode.CHECK_CAST &&
                        instruction.getReference<com.android.tools.smali.dexlib2.iface.reference.TypeReference>()?.type == longClickEventDescriptor
                } == true
        },
    ).scopedMatchAll()
    return requireExactlyOne("Ibrahim inline-action event handler", matches).method
}

private val X_12544_COMPATIBILITY =
    Compatibility(
        name = "Ibrahim",
        packageName = "com.twitter.android",
        apkFileType = ApkFileType.APKM,
        appIconColor = 0x000000,
        targets = listOf(AppTarget(version = "12.54.4-prod.01", minSdk = 32)),
    )

private val PLAYER_VIEW_BINDING_FINGERPRINT =
    Fingerprint(
        filters = listOf(
            methodCall(
                definingClass = PLAYER_VIEW_CLASS,
                name = "setPlayer",
            ),
        ),
    )

@Suppress("unused")
val ibrahimPatch =
    patch(
        name = "Ibrahim",
        description = "Connects X's native player, background MediaSession, PiP and Piko video-folder events.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(X_12544_COMPATIBILITY)
        category("NewX patches")
        dependsOn(newXExtensionPatch, newXSettingsPatch, newXPostModelResolutionPatch)

        newXSettings {
            category(Categories.IBRAHIM) {
                group(Groups.IBRAHIM_FEATURES) {
                    toggle(
                        id = "ibrahim.watch_history.enabled",
                        strings = settingStrings("piko_newx_ibrahim_watch_history_title", summary = "piko_newx_ibrahim_watch_history_summary"),
                        order = 100,
                        defaultValue = true,
                    )
                    toggle(
                        id = "ibrahim.background_playback.enabled",
                        strings = settingStrings("piko_newx_ibrahim_background_title", summary = "piko_newx_ibrahim_background_summary"),
                        order = 200,
                        defaultValue = true,
                    )
                    toggle(
                        id = "ibrahim.buffer.enabled",
                        strings = settingStrings("piko_newx_ibrahim_buffer_title", summary = "piko_newx_ibrahim_buffer_summary"),
                        order = 300,
                        defaultValue = true,
                    )
                    toggle(
                        id = "ibrahim.home_seekbar.enabled",
                        strings = settingStrings("piko_newx_ibrahim_seekbar_title", summary = "piko_newx_ibrahim_seekbar_summary"),
                        order = 400,
                        defaultValue = true,
                    )
                    action(
                        id = "ibrahim.watch_history.open",
                        strings = settingStrings("piko_newx_ibrahim_history_open_title", summary = "piko_newx_ibrahim_history_open_summary"),
                        order = 500,
                        handlerClassDescriptor = OPEN_BOOKMARK_FOLDERS_ACTION_DESCRIPTOR,
                    )
                }
            }
        }

        execute {
            // Connect the existing X Media3 player at the exact point X assigns it to
            // its PlayerView. No view-tree traversal or periodic polling is installed.
            val playerViewMethods =
                PLAYER_VIEW_BINDING_FINGERPRINT
                    .scopedMatchAll()
                    .distinctBy { match ->
                        val method = match.originalMethod
                        "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})"
                    }
            if (playerViewMethods.isEmpty()) {
                throw PatchException("Ibrahim: X Media3 PlayerView.setPlayer hook was not found")
            }

            var attachedPlayers = 0
            playerViewMethods.forEach { match ->
                val method = match.method
                val indices =
                    method.instructions.mapIndexedNotNull { index, instruction ->
                        val reference = instruction.getReference<MethodReference>()
                        if (reference?.definingClass == PLAYER_VIEW_CLASS &&
                            reference.name == "setPlayer"
                        ) index else null
                    }
                indices.sortedDescending().forEach { index ->
                    val instruction = method.instructions[index]
                    val viewRegister = instruction.registersUsed.firstOrNull()
                        ?: throw PatchException("Ibrahim: PlayerView receiver register was not found in $method")
                    method.insertHook(
                        index = index + 1,
                        excludedRegisters = (
                            (method.p0Register until
                                (method.p0Register + method.numberOfParameterRegisters)).toList() +
                                viewRegister
                            ).distinct(),
                        relocateBranchTargets = false,
                    ) {
                        val viewCopy = scratchRegister(RegisterLimit.BYTE)
                        move(viewCopy, viewRegister, PLAYER_VIEW_CLASS)
                        invokeStatic(
                            methodReference("$IBRAHIM_CLASS->attachPlayerView(Ljava/lang/Object;)V"),
                            viewCopy,
                        )
                    }
                    attachedPlayers++
                }
            }
            if (attachedPlayers == 0) {
                throw PatchException("Ibrahim: no X PlayerView.setPlayer call was hooked")
            }

            // Register only the small feed-presenter hook needed for local daily history.
            val postModels = resolvedNewXPostModels()
            val longClickMatch = requireExactlyOne(
                "Ibrahim X inline-action event model",
                DidLongClickInlineActionEntryFingerprint.scopedMatchAll(),
            )
            val eventHandler = resolveIbrahimInlineActionEventHandler(longClickMatch.originalClassDef.type)
            val presenterDescriptor = eventHandler.parameterTypes[0].toString()
            val presenter = mutableClassDefBy(presenterDescriptor)
            val presenterConstructor = requireExactlyOne(
                "Ibrahim inline-action presenter constructor with ContextualPost",
                presenter.methods.filter { method ->
                    method.name == "<init>" &&
                        postModels.contextualPostDescriptor in method.parameterTypes.map(CharSequence::toString)
                },
            )
            val postParameterIndex = requireExactlyOne(
                "Ibrahim ContextualPost constructor parameter",
                presenterConstructor.parameterTypes.indices.filter {
                    presenterConstructor.parameterTypes[it].toString() == postModels.contextualPostDescriptor
                },
            )
            val postParameterRegister = presenterConstructor.parameterRegister(postParameterIndex)
            val presenterSuperClass = presenter.superclass
                ?: throw PatchException("Ibrahim inline-action presenter has no superclass")
            val instructions = presenterConstructor.instructions.toList()
            val superConstructorIndex = requireExactlyOne(
                "Ibrahim inline-action presenter super constructor",
                instructions.indices.filter { index ->
                    val instruction = instructions[index]
                    if (instruction.opcode !in DIRECT_INVOKES) return@filter false
                    val reference = instruction.getReference<MethodReference>() ?: return@filter false
                    if (reference.definingClass != presenterSuperClass || reference.name != "<init>") return@filter false
                    val receiver = instruction.registersUsed.firstOrNull() ?: return@filter false
                    presenterConstructor.provesParameterValue(index, receiver, presenterConstructor.p0Register)
                },
            )
            presenterConstructor.insertHook(
                superConstructorIndex + 1,
                excludedRegisters = listOf(postParameterRegister),
                relocateBranchTargets = true,
            ) {
                val post = scratchRegister(RegisterLimit.FOUR_BIT)
                move(post, postParameterRegister, postModels.contextualPostDescriptor)
                invokeStatic(
                    methodReference("$BOOKMARK_FOLDERS_CLASS->recordVisibleVideoPost(Ljava/lang/Object;)V"),
                    post,
                )
            }

            // Keep X's own background MediaSession and audio service. Only open the
            // native minimum-duration gate; do not create another service/player.
            val backgroundController = mutableClassDefBy(NATIVE_BACKGROUND_CONTROLLER_CLASS)
            val backgroundSettingsMethod =
                requireExactlyOne(
                    "X native background playback settings",
                    backgroundController.methods.filter { method ->
                        method.name == "b" &&
                            method.returnType == NATIVE_BACKGROUND_SETTINGS_CLASS &&
                            method.parameterTypes.isEmpty()
                    },
                )
            val thresholdReads =
                backgroundSettingsMethod.instructions.mapIndexedNotNull { index, instruction ->
                    if (instruction.opcode != Opcode.INVOKE_INTERFACE &&
                        instruction.opcode != Opcode.INVOKE_INTERFACE_RANGE
                    ) return@mapIndexedNotNull null
                    val reference = instruction.getReference<MethodReference>() ?: return@mapIndexedNotNull null
                    index.takeIf {
                        reference.definingClass == "Lcom/x/featureswitches/FeatureSwitchesRepository;" &&
                            reference.name == "getInt" &&
                            reference.returnType == "I"
                    }
                }
            if (thresholdReads.size != 2) {
                throw PatchException(
                    "Ibrahim: expected X's two native background thresholds, found ${thresholdReads.size}",
                )
            }
            thresholdReads.zip(listOf(1, 0)).sortedByDescending { it.first }.forEach { (index, value) ->
                val result =
                    backgroundSettingsMethod.instructions.getOrNull(index + 1) as? OneRegisterInstruction
                        ?: throw PatchException("Ibrahim: X background threshold has no move-result")
                if (result.opcode != Opcode.MOVE_RESULT) {
                    throw PatchException("Ibrahim: X background threshold result is not scalar")
                }
                if (value == 1) {
                    backgroundSettingsMethod.addInstructions(
                        index + 2,
                        """
                            invoke-static {}, $IBRAHIM_CLASS->nativeBackgroundMinimumDurationSeconds()I
                            move-result v${result.registerA}
                        """.trimIndent(),
                    )
                } else {
                    backgroundSettingsMethod.addInstructions(
                        index + 2,
                        "const/4 v${result.registerA}, 0x0",
                    )
                }
            }

        }
    }
