/*
 * Copyright (C) 2026 Ibrahim X
 *
 * Ibrahim's buffer extension for Piko 3.14 / X 12.54.4.
 */

package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.Groups
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.settings.action
import app.crimera.patches.settings.choice
import app.crimera.patches.settings.singleChoice
import app.crimera.patches.settings.group
import app.crimera.patches.settings.settingStrings
import app.crimera.patches.settings.toggle
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.registersUsed
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.Opcode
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
private const val START_HOOK =
    "$BUFFER_CONTROL_CLASS->beforeShouldStartPlayback(Ljava/lang/Object;Ljava/lang/Object;)V"
private const val CONTINUE_HOOK =
    "$BUFFER_CONTROL_CLASS->shouldThrottle(Ljava/lang/Object;)Z"
private const val PLAYER_VIEW_CLASS = "Landroidx/media3/ui/PlayerView;"
private const val ATTACH_PLAYER_HOOK =
    "$BUFFER_CONTROL_CLASS->attachPlayerView(Ljava/lang/Object;)V"

private const val BUFFER_SETTINGS_ACTION_DESCRIPTOR =
    "Lapp/morphe/extension/newx/settings/IbrahimBufferSettingsAction;"
private const val BUFFER_MENU_SETTING_ID =
    "newx.post_actions_media.ibrahim_buffer.show_in_video_menu"
private const val IMMERSIVE_VIDEO_MENU_CLASS = "Lcom/x/video/tab/id;"
private const val IMMERSIVE_VIDEO_MENU_OPTION_DESCRIPTOR =
    "Lapp/morphe/extension/newx/misc/IbrahimVideoMenuOption;"
private const val LIST_DESCRIPTOR = "Ljava/util/List;"
private const val NATIVE_BACKGROUND_COMPOSABLE_CLASS = "Lcom/x/android/firebase/q;"
private const val NATIVE_BACKGROUND_CONTROLLER_CLASS = "Lcom/x/media/controller/background/e;"
private const val NATIVE_BACKGROUND_SETTINGS_CLASS = "Lcom/x/media/playback/background/a;"
private const val NATIVE_PIP_CONTROLLER_CLASS = "Lcom/x/media/playback/pip/p;"
private const val NATIVE_PIP_FLOW_DESCRIPTOR = "Lkotlinx/coroutines/flow/k;"

private val PLAYER_VIEW_BINDING_FINGERPRINT =
    Fingerprint(
        filters = listOf(
            methodCall(
                definingClass = PLAYER_VIEW_CLASS,
                name = "setPlayer",
            ),
        ),
    )

private val IBRAHIM_X_12543_COMPATIBILITY =
    Compatibility(
        name = "Ibrahim X Buffer Control",
        packageName = "com.twitter.android",
        apkFileType = ApkFileType.APKM,
        appIconColor = 0x000000,
        targets = listOf(AppTarget(version = "12.54.4-prod.01", minSdk = 32)),
    )

@Suppress("unused")
val ibrahimBufferControlPatch =
    patch(
        name = "Ibrahim: Buffer Control",
        description =
            "Adds buffer settings to X immersive video options and registers audio-only background playback with X native media service.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(IBRAHIM_X_12543_COMPATIBILITY)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        newXSettings {
            category(Categories.POST_ACTIONS_MEDIA) {
                group(Groups.IBRAHIM_BUFFER) {
                    toggle(
                        id = BUFFER_MENU_SETTING_ID,
                        strings = settingStrings(
                            "piko_newx_ibrahim_buffer_menu_title",
                            summary = "piko_newx_ibrahim_buffer_menu_summary",
                        ),
                        order = 100,
                        defaultValue = true,
                    )
                    singleChoice(
                        id = "newx.post_actions_media.ibrahim_buffer.background_mode",
                        strings = settingStrings(
                            "piko_newx_ibrahim_background_mode_title",
                            summary = "piko_newx_ibrahim_background_mode_summary",
                        ),
                        order = 150,
                        defaultValue = "always",
                        options = listOf(
                            choice("always", "piko_newx_ibrahim_background_mode_always"),
                            choice("headphones", "piko_newx_ibrahim_background_mode_headphones"),
                            choice("off", "piko_newx_ibrahim_background_mode_off"),
                        ),
                    )
                    action(
                        id = "newx.post_actions_media.ibrahim_buffer.open_settings",
                        strings = settingStrings(
                            "piko_newx_ibrahim_buffer_open_title",
                            summary = "piko_newx_ibrahim_buffer_open_summary",
                        ),
                        order = 200,
                        handlerClassDescriptor = BUFFER_SETTINGS_ACTION_DESCRIPTOR,
                    )
                }
            }
        }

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
                    "X 12.54.4 Media3 DefaultLoadControl.shouldContinueLoading",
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
                    "X 12.54.4 Media3 DefaultLoadControl.shouldStartPlayback",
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

            // Initialize only after X has bound a real PlayerView. This guarantees
            // that the view's Activity context exists; an Application.onCreate hook
            // can run before the shared extension publishes Utils.getContext().
            val playerViewMethods =
                PLAYER_VIEW_BINDING_FINGERPRINT
                    .scopedMatchAllOrNull()
                    .orEmpty()
                    .distinctBy { match ->
                        val method = match.originalMethod
                        "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})"
                    }
            if (playerViewMethods.isEmpty()) {
                throw PatchException("No Media3 PlayerView.setPlayer call sites were found in X 12.54.4")
            }

            var hookedPlayerViewCalls = 0
            playerViewMethods.forEach { match ->
                val method = match.method
                val setPlayerIndices =
                    method.instructions.mapIndexedNotNull { index, instruction ->
                        val reference = instruction.getReference<MethodReference>()
                        if (reference?.definingClass == PLAYER_VIEW_CLASS &&
                            reference.name == "setPlayer"
                        ) index else null
                    }
                setPlayerIndices.sortedDescending().forEach { index ->
                    val invoke = method.instructions[index]
                    val viewRegister = invoke.registersUsed.firstOrNull()
                        ?: throw PatchException("Could not identify PlayerView receiver register in $method")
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
                        invokeStatic(methodReference(ATTACH_PLAYER_HOOK), viewCopy)
                    }
                    hookedPlayerViewCalls++
                }
            }
            if (hookedPlayerViewCalls == 0) {
                throw PatchException("Media3 PlayerView.setPlayer call-site scan returned no instructions")
            }

            // Start the Activity/WebView scanner after the shared extension has published
            // Utils.getContext(). This enables article auto-translation before any video opens.
            val applicationOnCreate = newXInitHook.fingerprint.method
            val returnIndices =
                applicationOnCreate.instructions.indices
                    .filter {
                        applicationOnCreate.instructions[it].opcode ==
                            com.android.tools.smali.dexlib2.Opcode.RETURN_VOID
                    }
                    .sortedDescending()
            if (returnIndices.isEmpty()) {
                throw PatchException("Ibrahim Buffer Control: X Application.onCreate has no return-void")
            }
            returnIndices.forEach { index ->
                applicationOnCreate.addInstructions(
                    index,
                    "invoke-static {}, $BUFFER_CONTROL_CLASS->install()V",
                )
            }

            // Add Ibrahim to the exact immersive video-options sheet used by X's player.
            // The list is created for this sheet, then passed to its Compose renderer.
            val immersiveMenu = mutableClassDefBy(IMMERSIVE_VIDEO_MENU_CLASS)
            val immersiveMenuBuilder =
                requireExactlyOne(
                    "X immersive video options builder",
                    immersiveMenu.methods.filter { method ->
                        method.name == "a" &&
                            method.returnType == "V" &&
                            method.parameterTypes.map(CharSequence::toString) ==
                                listOf(
                                    "Lkotlin/jvm/functions/Function0;",
                                    "Lcom/x/video/tab/qd;",
                                    "Lkotlin/jvm/functions/Function0;",
                                    "Lkotlin/jvm/functions/Function1;",
                                    "Lkotlin/jvm/functions/Function1;",
                                    "Lkotlin/jvm/functions/Function1;",
                                    "Lkotlin/jvm/functions/Function1;",
                                    "Lkotlin/jvm/functions/Function1;",
                                    "Landroidx/compose/runtime/Composer;",
                                    "I",
                                )
                    },
                )
            val listBuildCalls =
                immersiveMenuBuilder.instructions.mapIndexedNotNull { index, instruction ->
                    if (instruction.opcode != Opcode.INVOKE_STATIC &&
                        instruction.opcode != Opcode.INVOKE_STATIC_RANGE
                    ) return@mapIndexedNotNull null
                    val reference = instruction.getReference<MethodReference>() ?: return@mapIndexedNotNull null
                    index.takeIf {
                        reference.definingClass == "Lkotlin/collections/CollectionsKt;" &&
                            reference.name == "build" &&
                            reference.returnType == LIST_DESCRIPTOR &&
                            reference.parameterTypes.map(CharSequence::toString) == listOf(LIST_DESCRIPTOR)
                    }
                }
            val listBuildIndex =
                requireExactlyOne("X immersive video menu list build call", listBuildCalls)
            val listResult =
                immersiveMenuBuilder.instructions.getOrNull(listBuildIndex + 1) as? OneRegisterInstruction
                    ?: throw PatchException("X immersive video menu list has no move-result object")
            if (listResult.opcode != Opcode.MOVE_RESULT_OBJECT) {
                throw PatchException("X immersive video menu list build result is not an object")
            }
            val listRegister = listResult.registerA
            immersiveMenuBuilder.insertHook(
                index = listBuildIndex + 2,
                excludedRegisters =
                    (immersiveMenuBuilder.p0Register until
                        (immersiveMenuBuilder.p0Register +
                            immersiveMenuBuilder.numberOfParameterRegisters)).toList() + listRegister,
                relocateBranchTargets = false,
            ) {
                invokeStatic(
                    methodReference(
                        "$IMMERSIVE_VIDEO_MENU_OPTION_DESCRIPTOR->appendIbrahimBufferOption(Ljava/util/List;)Ljava/util/List;",
                    ),
                    listRegister,
                )
                moveResult(listRegister, LIST_DESCRIPTOR)
            }

            // Capture the exact native X background controller and PiP state flow from
            // the existing Compose host. Reuse these inputs rather than creating an
            // independent MediaSessionService or bypassing X's player lifecycle.
            val nativeBackgroundComposable = mutableClassDefBy(NATIVE_BACKGROUND_COMPOSABLE_CLASS)
            val backgroundComposeMethod =
                requireExactlyOne(
                    "X native background playback Compose host",
                    nativeBackgroundComposable.methods.filter { method ->
                        method.name == "s0" &&
                            method.returnType == "Landroidx/compose/runtime/q1;" &&
                            method.parameterTypes.map(CharSequence::toString) ==
                                listOf(
                                    "Lcom/x/media/playback/background/g;",
                                    "Landroidx/compose/runtime/Composer;",
                                )
                    },
                )
            val nativeControllerRegisters =
                backgroundComposeMethod.instructions.mapNotNull { instruction ->
                    if (instruction.opcode != Opcode.CHECK_CAST) return@mapNotNull null
                    val reference = instruction.getReference<com.android.tools.smali.dexlib2.iface.reference.TypeReference>()
                        ?: return@mapNotNull null
                    if (reference.type == "Lcom/x/media/playback/background/e;") {
                        (instruction as? OneRegisterInstruction)?.registerA
                    } else {
                        null
                    }
                }
            val nativeControllerRegister =
                requireExactlyOne("X native background controller local", nativeControllerRegisters)

            val pipFlowCallIndices =
                backgroundComposeMethod.instructions.mapIndexedNotNull { index, instruction ->
                    if (instruction.opcode != Opcode.INVOKE_INTERFACE &&
                        instruction.opcode != Opcode.INVOKE_INTERFACE_RANGE
                    ) return@mapIndexedNotNull null
                    val reference = instruction.getReference<MethodReference>() ?: return@mapIndexedNotNull null
                    index.takeIf {
                        reference.definingClass == NATIVE_PIP_CONTROLLER_CLASS &&
                            reference.name == "d" &&
                            reference.returnType == NATIVE_PIP_FLOW_DESCRIPTOR &&
                            reference.parameterTypes.isEmpty()
                    }
                }
            val pipFlowCall =
                requireExactlyOne("X native PiP active-state flow", pipFlowCallIndices)
            val pipFlowResult =
                backgroundComposeMethod.instructions.getOrNull(pipFlowCall + 1) as? OneRegisterInstruction
                    ?: throw PatchException("X PiP state flow has no move-result object")
            if (pipFlowResult.opcode != Opcode.MOVE_RESULT_OBJECT) {
                throw PatchException("X PiP active-state flow result is not an object")
            }
            val pipFlowRegister = pipFlowResult.registerA
            backgroundComposeMethod.insertHook(
                index = pipFlowCall + 2,
                excludedRegisters =
                    (backgroundComposeMethod.p0Register until
                        (backgroundComposeMethod.p0Register +
                            backgroundComposeMethod.numberOfParameterRegisters)).toList() +
                        backgroundComposeMethod.p0Register + nativeControllerRegister + pipFlowRegister,
                relocateBranchTargets = false,
            ) {
                invokeStatic(
                    methodReference(
                        "$BUFFER_CONTROL_CLASS->captureBackgroundPlaybackContext(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                    ),
                    backgroundComposeMethod.p0Register,
                    nativeControllerRegister,
                    pipFlowRegister,
                )
            }

            // X's rollout thresholds default to zero when the background-audio feature
            // is not enabled for an account. Keep the native fallback path available
            // with a minimal one-second qualification and no additional elapsed delay.
            val nativeBackgroundController = mutableClassDefBy(NATIVE_BACKGROUND_CONTROLLER_CLASS)
            val backgroundSettingsMethod =
                requireExactlyOne(
                    "X native background playback settings",
                    nativeBackgroundController.methods.filter { method ->
                        method.name == "b" &&
                            method.returnType == NATIVE_BACKGROUND_SETTINGS_CLASS &&
                            method.parameterTypes.isEmpty()
                    },
                )
            val backgroundThresholdReads =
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
            if (backgroundThresholdReads.size != 2) {
                throw PatchException(
                    "X native background thresholds changed; expected two getInt reads, found " +
                        backgroundThresholdReads.size,
                )
            }
            backgroundThresholdReads.zip(listOf(1, 0)).sortedByDescending { it.first }.forEach { (index, value) ->
                val result =
                    backgroundSettingsMethod.instructions.getOrNull(index + 1) as? OneRegisterInstruction
                        ?: throw PatchException("X background threshold read has no move-result")
                if (result.opcode != Opcode.MOVE_RESULT) {
                    throw PatchException("X background threshold getInt result is not a scalar")
                }
                if (value == 1) {
                    backgroundSettingsMethod.addInstructions(
                        index + 2,
                        """
                            invoke-static {}, $BUFFER_CONTROL_CLASS->getNativeBackgroundMinDurationSeconds()I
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
