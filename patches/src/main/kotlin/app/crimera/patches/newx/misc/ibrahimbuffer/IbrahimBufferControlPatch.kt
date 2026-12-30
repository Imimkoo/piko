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
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.misc.postoptions.BROWSE_OBJECT_ACTION
import app.crimera.patches.newx.misc.postoptions.newXPostOption
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.Groups
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.settings.action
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
private const val BACKGROUND_AUDIO_LISTENER_CLASS = "Lcom/x/media/playback/background/l;"
private const val BACKGROUND_AUDIO_HOOK =
    "$BUFFER_CONTROL_CLASS->shouldKeepBackgroundAudio(Ljava/lang/Object;)Z"

private const val BUFFER_POST_OPTION_HANDLER_DESCRIPTOR =
    "Lapp/morphe/extension/newx/misc/IbrahimBufferPostOptionHandler;"
private const val BUFFER_SETTINGS_ACTION_DESCRIPTOR =
    "Lapp/morphe/extension/newx/settings/IbrahimBufferSettingsAction;"
private const val BUFFER_MENU_SETTING_ID =
    "newx.post_actions_media.ibrahim_buffer.show_in_video_menu"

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
        targets = listOf(AppTarget(version = "12.54.3-prod.01", minSdk = 29)),
    )

@Suppress("unused")
val ibrahimBufferControlPatch =
    patch(
        name = "Ibrahim: Buffer Control",
        description =
            "Adds Ibrahim Buffer to the video post menu and Piko Settings, with independent buffer profiles for 1x, 1.5x and 2x playback.",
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

        newXPostOption(
            handlerDescriptor = BUFFER_POST_OPTION_HANDLER_DESCRIPTOR,
            actionName = BROWSE_OBJECT_ACTION,
            iconResourceName = "piko_ic_vector_settings_stroke",
            order = 270,
        )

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
                throw PatchException("No Media3 PlayerView.setPlayer call sites were found in X 12.54.3")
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

            // X has a native background-audio gate that disables the audio track for
            // players it does not recognize as an approved background-audio player.
            // The screen-off handler disables the video track for Ibrahim-managed
            // players, so allow those players to retain their audio track.
            val backgroundAudioClass = mutableClassDefBy(BACKGROUND_AUDIO_LISTENER_CLASS)
            val backgroundAudioCallbacks =
                backgroundAudioClass.methods.filter { method ->
                    method.name != "<init>" &&
                        method.returnType == "V" &&
                        method.parameterTypes.size == 2 &&
                        method.parameterTypes.all { it.startsWith("L") }
                }
            if (backgroundAudioCallbacks.size != 1) {
                throw PatchException(
                    "Ibrahim background audio: expected one X Media3 listener callback, found " +
                        backgroundAudioCallbacks.joinToString { method ->
                            "${method.name}(${method.parameterTypes.joinToString()})"
                        },
                )
            }
            val backgroundAudioCallback = backgroundAudioCallbacks.single()
            val callbackPlayerRegister = backgroundAudioCallback.p0Register + 1
            val nullCheckIndex =
                backgroundAudioCallback.instructions.indexOfFirst { instruction ->
                    val reference = instruction.getReference<MethodReference>()
                    reference?.name == "getClass" &&
                        reference.parameterTypes.isEmpty() &&
                        reference.returnType == "Ljava/lang/Class;"
                }
            if (nullCheckIndex < 0) {
                throw PatchException(
                    "Ibrahim background audio: could not locate the player null-check in " +
                        backgroundAudioCallback,
                )
            }
            backgroundAudioCallback.insertHook(
                index = nullCheckIndex + 1,
                excludedRegisters = listOf(backgroundAudioCallback.p0Register),
                relocateBranchTargets = true,
            ) {
                // The native callback has already performed getClass() on p1; this argument
                // is dead after the null-check, so the bytecode hook may safely reuse it.
                val keepAudioRegister = scratchRegister(RegisterLimit.BYTE)
                move(keepAudioRegister, callbackPlayerRegister, OBJECT_DESCRIPTOR)
                invokeStatic(methodReference(BACKGROUND_AUDIO_HOOK), keepAudioRegister)
                moveResult(keepAudioRegister, "Z")
                ifEqz(keepAudioRegister, Target.Original)
                returnVoid()
            }
        }
    }
