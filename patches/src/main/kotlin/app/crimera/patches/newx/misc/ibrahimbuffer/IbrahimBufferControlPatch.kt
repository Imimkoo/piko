package app.crimera.patches.newx.misc.ibrahimbuffer

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.removeFlags
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.Opcode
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
private const val IMMERSIVE_VIDEO_MENU_CLASS = "Lcom/x/video/tab/id;"
private const val IMMERSIVE_VIDEO_MENU_OPTION_DESCRIPTOR =
    "Lapp/morphe/extension/newx/misc/IbrahimVideoMenuOption;"
private const val LIST_DESCRIPTOR = "Ljava/util/List;"

private val PLAYER_VIEW_BINDING_FINGERPRINT =
    Fingerprint(
        filters = listOf(
            methodCall(
                definingClass = PLAYER_VIEW_CLASS,
                name = "setPlayer",
            ),
        ),
    )

private val IBRAHIM_X_12544_COMPATIBILITY =
    Compatibility(
        name = "Ibrahim Buffer and Feed Seekbar",
        packageName = "com.twitter.android",
        apkFileType = ApkFileType.APKM,
        appIconColor = 0x000000,
        targets = listOf(AppTarget(version = "12.54.4-prod.01", minSdk = 32)),
    )

@Suppress("unused")
val ibrahimBufferControlPatch =
    patch(
        name = "Ibrahim: Buffer",
        description = "Restores the feed-only seek bar and opens the Ibrahim buffer panel from X's native video options menu.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(IBRAHIM_X_12544_COMPATIBILITY)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            // Reuse X's Media3 DefaultLoadControl. Only its four buffering thresholds
            // and the native loading decision are changed; X keeps its player/service.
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
                    "Ibrahim Buffer: expected Media3 threshold fields h/i/j/k, found " +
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

            // Attach only to X's own PlayerView.setPlayer binding. The Java extension
            // performs one local lookup after layout and then listens to native player
            // events; it does not run timers or Activity-wide view scans.
            val playerViewMethods =
                PLAYER_VIEW_BINDING_FINGERPRINT
                    .scopedMatchAllOrNull()
                    .orEmpty()
                    .distinctBy { match ->
                        val method = match.originalMethod
                        "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})"
                    }
            if (playerViewMethods.isEmpty()) {
                throw PatchException("Ibrahim Buffer: no Media3 PlayerView.setPlayer call sites found")
            }

            var hookedCalls = 0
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
                    val invoke = method.instructions[index]
                    val viewRegister = invoke.registersUsed.firstOrNull()
                        ?: throw PatchException("Ibrahim Buffer: PlayerView receiver was not found in $method")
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
                    hookedCalls++
                }
            }
            if (hookedCalls == 0) {
                throw PatchException("Ibrahim Buffer: PlayerView.setPlayer hook contained no instructions")
            }

            // Append one Ibrahim action to the same menu list X renders for the
            // currently playing immersive video. The control panel is not inserted
            // into the speed/audio button row.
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
                    val reference = instruction.getReference<MethodReference>()
                        ?: return@mapIndexedNotNull null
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
        }
    }
