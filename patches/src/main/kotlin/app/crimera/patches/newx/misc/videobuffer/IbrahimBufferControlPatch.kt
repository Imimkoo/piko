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
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.registersUsed

private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val LOAD_PARAMETERS_DESCRIPTOR = "Landroidx/media3/exoplayer/v0;"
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
 * Both the standard timeline path and the vertical-video failover path call the same
 * Media3 DefaultLoadControl implementation. Hooking this common method avoids relying on
 * X's Timeline-only adapter, which the vertical swipe path bypasses.
 */
private val DEFAULT_LOAD_CONTROL_FINGERPRINT =
    Fingerprint(
        definingClass = "Landroidx/media3/exoplayer/i;",
        name = "b",
        returnType = "Z",
        parameters = listOf(LOAD_PARAMETERS_DESCRIPTOR),
    )

/**
 * Match every call site to Media3 PlayerView.setPlayer, irrespective of X's screen,
 * feed container, orientation or inline/fullscreen player implementation.
 */
private val PLAYER_VIEW_BINDING_FINGERPRINT =
    Fingerprint(
        filters = listOf(
            methodCall(
                definingClass = "Landroidx/media3/ui/PlayerView;",
                name = "setPlayer",
            ),
        ),
    )

@Suppress("unused")
val newXIbrahimBufferControlPatch =
    patch(
        name = "NewX: Ibrahim in-player buffer control",
        description =
            "Applies two-threshold forward-buffer control to the shared Media3 LoadControl path and installs the compact live-buffer chip on every Media3 PlayerView.",
    ) {
        unsupportedOnMount()
        compatibleWith(IBRAHIM_X_BUFFER_COMPATIBILITY)
        dependsOn(newXExtensionPatch)

        execute {
            val loadControlMatch =
                requireExactlyOne(
                    "NewX shared Media3 DefaultLoadControl.shouldContinueLoading method",
                    DEFAULT_LOAD_CONTROL_FINGERPRINT.scopedMatchAllOrNull().orEmpty(),
                )
            val loadControlMethod = loadControlMatch.method
            val parameterRegister = loadControlMethod.p0Register + 1
            if (loadControlMethod.parameterTypes.map(CharSequence::toString) != listOf(LOAD_PARAMETERS_DESCRIPTOR)) {
                throw PatchException(
                    "Unexpected DefaultLoadControl parameter layout: " + loadControlMethod.parameterTypes,
                )
            }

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

            val playerViewMethods =
                PLAYER_VIEW_BINDING_FINGERPRINT
                    .scopedMatchAllOrNull()
                    .orEmpty()
                    .distinctBy { match ->
                        val method = match.originalMethod
                        "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})"
                    }
            if (playerViewMethods.isEmpty()) {
                throw PatchException(
                    "No Media3 PlayerView.setPlayer call sites were found in X 12.48.1",
                )
            }

            var hookedPlayerViewCalls = 0
            playerViewMethods.forEach { match ->
                val method = match.method
                val setPlayerIndices =
                    method.instructions.mapIndexedNotNull { index, instruction ->
                        val reference = instruction.getReference<MethodReference>()
                        if (reference?.definingClass == "Landroidx/media3/ui/PlayerView;" &&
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
                        move(viewCopy, viewRegister, "Landroidx/media3/ui/PlayerView;")
                        invokeStatic(
                            methodReference("$BUFFER_CONTROL_DESCRIPTOR->attachPlayerView(Ljava/lang/Object;)V"),
                            viewCopy,
                        )
                    }
                    hookedPlayerViewCalls++
                }
            }
            if (hookedPlayerViewCalls == 0) {
                throw PatchException("Media3 PlayerView.setPlayer call-site scan returned no instructions")
            }

        }
    }


/**
 * Gives the cloned build an Ibrahim launcher mark instead of retaining the upstream Piko/X icon.
 * The clone patch separately supplies the package name and the visible app label.
 */
@Suppress("unused")
val newXIbrahimIdentityPatch =
    patch(
        name = "NewX: Ibrahim identity",
        description = "Replaces the launcher icon with Ibrahim's own monogram.",
    ) {
        unsupportedOnMount()
        compatibleWith(IBRAHIM_X_BUFFER_COMPATIBILITY)
        dependsOn(newXExtensionPatch)

        execute {
            resourceFile("res/drawable/ibrahim_launcher.xml", copy = false).writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <vector xmlns:android="http://schemas.android.com/apk/res/android"
                    android:width="108dp"
                    android:height="108dp"
                    android:viewportWidth="108"
                    android:viewportHeight="108">
                    <path android:fillColor="#FF101B2B" android:pathData="M0,0h108v108h-108z" />
                    <path android:fillColor="#FF38D6C2"
                        android:pathData="M24,28h60v12h-60z M24,72h60v12h-60z M48,40h12v32h-12z" />
                    <path android:fillColor="#FFFFFFFF"
                        android:pathData="M51,15h6v7h-6z" />
                </vector>
                """.trimIndent(),
            )
            resourceXml("AndroidManifest.xml").use { document ->
                val application = document.root.elements("application").first()
                application.setAttribute("android:icon", "@drawable/ibrahim_launcher")
                application.setAttribute("android:roundIcon", "@drawable/ibrahim_launcher")
            }
        }
    }
