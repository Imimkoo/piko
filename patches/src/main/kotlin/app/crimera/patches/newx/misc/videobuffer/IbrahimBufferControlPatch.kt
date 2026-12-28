/*
 * Copyright (C) 2026 Ibrahim / Piko contributors.
 *
 * See the repository NOTICE for applicable license terms.
 */

package app.crimera.patches.newx.misc.videobuffer

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register

private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val LOAD_PARAMETERS_DESCRIPTOR = "Landroidx/media3/exoplayer/v0;"
private const val MEDIA_CONFIG_DESCRIPTOR = "Lcom/x/media/playback/fs/a;"
private const val DEFAULT_LOAD_CONTROL_DESCRIPTOR = "Landroidx/media3/exoplayer/w0;"
private const val DEFAULT_LOAD_CONTROL_BUILDER_RESULT_DESCRIPTOR = "Landroidx/media3/exoplayer/i;"
private const val BUFFER_CONTROL_DESCRIPTOR = "Lapp/morphe/extension/newx/misc/IbrahimBufferControl;"

private val IBRAHIM_X_BUFFER_COMPATIBILITY =
    Compatibility(
        name = "Ibrahim X Buffer Control",
        packageName = "com.twitter.android",
        apkFileType = ApkFileType.APKM,
        appIconColor = 0x000000,
        targets = listOf(AppTarget(version = "12.48.1-prod.01", minSdk = 29)),
    )

/**
 * X 12.48.1's Timeline pool supplies this adapter as its LoadControl. Its b(v0) method delegates
 * to a per-player DefaultLoadControl; the Failover branch constructs DefaultLoadControl directly
 * and does not pass through this class.
 */
private val TIMELINE_LOAD_CONTROL_FINGERPRINT =
    Fingerprint(
        definingClass = "Lcom/x/media/playback/exoplayerpool/g;",
        name = "b",
        returnType = "Z",
        parameters = listOf(LOAD_PARAMETERS_DESCRIPTOR),
        filters = listOf(
            methodCall(
                definingClass = "Landroidx/media3/exoplayer/i;",
                name = "b",
                parameters = listOf(LOAD_PARAMETERS_DESCRIPTOR),
                returnType = "Z",
            ),
        ),
    )

/**
 * Failover's player factory builds a stock DefaultLoadControl (10 seconds on the swipe-feed
 * path). Replace only that result with X's own per-player LoadControl adapter. The adapter
 * preserves X's existing size/bandwidth policy and exposes the same shouldContinueLoading hook
 * already used by Timeline.
 */
private val FAILOVER_LOAD_CONTROL_BUILD_FINGERPRINT =
    Fingerprint(
        definingClass = "Lcom/x/media/playback/exoplayerpool/e;",
        name = "j",
        returnType = "Landroidx/media3/exoplayer/j0;",
        parameters = emptyList(),
        filters = listOf(
            methodCall(
                definingClass = "Landroidx/media3/exoplayer/f;",
                name = "a",
                parameters = emptyList(),
                returnType = DEFAULT_LOAD_CONTROL_BUILDER_RESULT_DESCRIPTOR,
            ),
        ),
    )

/**
 * The common inline PlayerView binding lambda used by the X media playback Compose component.
 * This callback receives the actual PlayerView instance in its sole Object argument.
 */
private val PLAYER_VIEW_BINDING_FINGERPRINT =
    Fingerprint(
        definingClass = "Lcom/x/media/playback/v1;",
        name = "invoke",
        returnType = OBJECT_DESCRIPTOR,
        parameters = listOf(OBJECT_DESCRIPTOR),
        filters = listOf(
            methodCall(
                definingClass = "Landroidx/media3/ui/PlayerView;",
                name = "setPlayer",
            ),
        ),
    )

/**
 * X 12.48.1 has two PlayerView Compose entry points. Both create the same v1 binding callback:
 * x2.a is the first playback surface and x2.e is the second (used by the alternate feed path).
 * Keep explicit fingerprints for both so a future X refactor cannot silently drop one surface.
 */
private val FIRST_PLAYER_VIEW_COMPOSABLE_FINGERPRINT =
    Fingerprint(
        definingClass = "Lcom/x/media/playback/x2;",
        name = "a",
        filters = listOf(
            methodCall(
                definingClass = "Lcom/x/media/playback/v1;",
                name = "<init>",
            ),
        ),
    )

private val SECOND_PLAYER_VIEW_COMPOSABLE_FINGERPRINT =
    Fingerprint(
        definingClass = "Lcom/x/media/playback/x2;",
        name = "e",
        filters = listOf(
            methodCall(
                definingClass = "Lcom/x/media/playback/v1;",
                name = "<init>",
            ),
        ),
    )

@Suppress("unused")
val newXIbrahimBufferControlPatch =
    patch(
        name = "NewX: Ibrahim in-player buffer control",
        description =
            "Adds a live codec/buffer pill and applies the same two-threshold pre-buffer policy to Timeline and vertical-swipe Failover playback.",
    ) {
        unsupportedOnMount()
        compatibleWith(IBRAHIM_X_BUFFER_COMPATIBILITY)
        dependsOn(newXExtensionPatch)

        execute {
            val loadControlMatch =
                requireExactlyOne(
                    "NewX Timeline LoadControl shouldContinueLoading method",
                    TIMELINE_LOAD_CONTROL_FINGERPRINT.scopedMatchAllOrNull().orEmpty(),
                )
            val loadControlMethod = loadControlMatch.method
            val parameterRegister = loadControlMethod.p0Register + 1
            if (loadControlMethod.parameterTypes.map(CharSequence::toString) != listOf(LOAD_PARAMETERS_DESCRIPTOR)) {
                throw PatchException(
                    "Unexpected NewX Timeline LoadControl parameter layout: " +
                        loadControlMethod.parameterTypes,
                )
            }

            // Early-return false only while the Ibrahim hysteresis policy is holding the Timeline
            // loader. Otherwise the original per-player DefaultLoadControl runs unchanged.
            loadControlMethod.insertHook(
                index = 0,
                excludedRegisters = (loadControlMethod.p0Register until
                    (loadControlMethod.p0Register + loadControlMethod.numberOfParameterRegisters)).toList(),
                relocateBranchTargets = false,
            ) {
                val throttleRegister = scratchRegister(RegisterLimit.BYTE)
                move(throttleRegister, parameterRegister, OBJECT_DESCRIPTOR)
                invokeStatic(
                    methodReference("$BUFFER_CONTROL_DESCRIPTOR->shouldThrottle(Ljava/lang/Object;)Z"),
                    throttleRegister,
                )
                moveResult(throttleRegister, "Z")
                ifEqz(throttleRegister, Target.Original)
                constInt(throttleRegister, 0)
                returnValue(throttleRegister)
            }


            // X uses a different LoadControl when a video is opened in the vertical swipe feed.
            // In 12.48.1 that Failover branch builds the stock 10-second DefaultLoadControl.
            // Wrap only that builder result in the same X adapter used by Timeline.
            val failoverMatch =
                requireExactlyOne(
                    "NewX Failover LoadControl builder",
                    FAILOVER_LOAD_CONTROL_BUILD_FINGERPRINT.scopedMatchAllOrNull().orEmpty(),
                )
            val failoverMethod = failoverMatch.method
            val builderCall =
                requireExactlyOne(
                    "NewX Failover DefaultLoadControl build call",
                    failoverMatch.instructionMatches,
                )
            val builderIndex = builderCall.index
            val resultInstruction = failoverMethod.instructions.getOrNull(builderIndex + 1)
            if (resultInstruction?.opcode != Opcode.MOVE_RESULT_OBJECT) {
                throw PatchException(
                    "NewX Failover LoadControl build call no longer has an object result: $failoverMethod",
                )
            }
            val loadControlRegister =
                (resultInstruction as? OneRegisterInstruction)?.registerA
                    ?: throw PatchException("NewX Failover LoadControl result has no destination register")

            val configField =
                requireExactlyOne(
                    "NewX Failover media configuration field",
                    failoverMethod.instructions.mapIndexedNotNull { index, instruction ->
                        if (instruction.opcode == Opcode.IGET_OBJECT &&
                            instruction.getReference<FieldReference>()?.toString() ==
                                "Lcom/x/media/playback/exoplayerpool/c;->f:$MEDIA_CONFIG_DESCRIPTOR"
                        ) {
                            (instruction as? OneRegisterInstruction)?.registerA?.let { index to it }
                        } else {
                            null
                        }
                    },
                )
            if (configField.first >= builderIndex) {
                throw PatchException(
                    "NewX Failover media configuration is not loaded before DefaultLoadControl construction: $failoverMethod",
                )
            }

            failoverMethod.insertHook(
                index = builderIndex + 2,
                excludedRegisters = (failoverMethod.p0Register until
                    (failoverMethod.p0Register + failoverMethod.numberOfParameterRegisters)).toList() +
                    loadControlRegister + configField.second,
                relocateBranchTargets = false,
            ) {
                val configScratch = scratchRegister(RegisterLimit.FOUR_BIT)
                val loadControlScratch = scratchRegister(RegisterLimit.FOUR_BIT)
                move(configScratch, configField.second, MEDIA_CONFIG_DESCRIPTOR)
                move(loadControlScratch, loadControlRegister, DEFAULT_LOAD_CONTROL_DESCRIPTOR)
                invokeStatic(
                    methodReference(
                        "$BUFFER_CONTROL_DESCRIPTOR->wrapFailoverLoadControl(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                    ),
                    configScratch,
                    loadControlScratch,
                )
                moveResult(loadControlScratch, OBJECT_DESCRIPTOR)
                checkCast(loadControlScratch, DEFAULT_LOAD_CONTROL_DESCRIPTOR)
                move(loadControlRegister, loadControlScratch, DEFAULT_LOAD_CONTROL_DESCRIPTOR)
            }

            requireExactlyOne(
                "NewX first PlayerView Compose entry point (x2.a)",
                FIRST_PLAYER_VIEW_COMPOSABLE_FINGERPRINT.scopedMatchAllOrNull().orEmpty(),
            )
            requireExactlyOne(
                "NewX alternate PlayerView Compose entry point (x2.e)",
                SECOND_PLAYER_VIEW_COMPOSABLE_FINGERPRINT.scopedMatchAllOrNull().orEmpty(),
            )

            val playerViewMethods =
                PLAYER_VIEW_BINDING_FINGERPRINT
                    .scopedMatchAllOrNull()
                    .orEmpty()
                    .distinctBy { match ->
                        val method = match.originalMethod
                        "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})"
                    }
            if (playerViewMethods.size != 1) {
                throw PatchException(
                    "Expected one X PlayerView binding callback, found ${playerViewMethods.size}: " +
                        playerViewMethods.joinToString { it.originalMethod.toString() },
                )
            }

            val playerViewMethod = playerViewMethods.single().method
            val setPlayerIndices =
                playerViewMethod.instructions.mapIndexedNotNull { index, instruction ->
                    val reference = instruction.getReference<MethodReference>()
                    if (reference?.definingClass == "Landroidx/media3/ui/PlayerView;" &&
                        reference.name == "setPlayer"
                    ) {
                        index
                    } else {
                        null
                    }
                }
            if (setPlayerIndices.size != 2) {
                throw PatchException(
                    "Expected both X PlayerView.setPlayer branches, found ${setPlayerIndices.size} in " +
                        playerViewMethod,
                )
            }

            // Inject from the later callsite to the earlier one because both branches live in the
            // same synthetic callback and each insertion shifts the following instruction indexes.
            setPlayerIndices.sortedDescending().forEach { index ->
                if (playerViewMethod.parameterTypes.map(CharSequence::toString) != listOf(OBJECT_DESCRIPTOR)) {
                    throw PatchException(
                        "Unexpected X PlayerView binding callback parameters: ${playerViewMethod.parameterTypes}",
                    )
                }
                val viewRegister = playerViewMethod.p0Register + 1
                playerViewMethod.insertHook(
                    index = index + 1,
                    excludedRegisters = (playerViewMethod.p0Register until
                        (playerViewMethod.p0Register + playerViewMethod.numberOfParameterRegisters)).toList(),
                    relocateBranchTargets = false,
                ) {
                    val viewCopy = scratchRegister(RegisterLimit.BYTE)
                    move(viewCopy, viewRegister, OBJECT_DESCRIPTOR)
                    invokeStatic(
                        methodReference("$BUFFER_CONTROL_DESCRIPTOR->attachPlayerView(Ljava/lang/Object;)V"),
                        viewCopy,
                    )
                }
            }
        }
    }
