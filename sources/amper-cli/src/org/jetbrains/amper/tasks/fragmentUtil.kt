/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.FragmentDependencyType
import org.jetbrains.amper.frontend.FragmentLink
import org.jetbrains.amper.frontend.LeafFragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.tasks.js.JsCompileKlibTask
import org.jetbrains.amper.tasks.jvm.JvmCompileTask
import org.jetbrains.amper.tasks.native.NativeCompileKlibTask
import org.jetbrains.amper.tasks.wasm.WasmJsCompileKlibTask
import org.jetbrains.amper.tasks.wasm.WasmWasiCompileKlibTask
import org.jetbrains.amper.util.BuildType

internal fun compilationTaskNameFor(
    module: AmperModule,
    platform: Platform,
    isTest: Boolean,
    buildType: BuildType,
): TaskName<TaskResult> = when {
    platform.isDescendantOf(Platform.ANDROID) -> JvmCompileTask.Name(
        Compilation(
            module = module,
            platform = platform,
            isTest = isTest,
            buildType = buildType,
        )
    )

    platform.isDescendantOf(Platform.NATIVE) -> NativeCompileKlibTask.Name(
        Compilation(
            module = module,
            platform = platform,
            isTest = isTest,
            buildType = buildType,
        )
    )

    platform == Platform.JVM -> JvmCompileTask.Name(Compilation(module, platform, isTest))

    platform == Platform.JS -> JsCompileKlibTask.Name(Compilation(module, platform, isTest))

    platform == Platform.WASM_JS -> WasmJsCompileKlibTask.Name(Compilation(module, platform, isTest))

    platform == Platform.WASM_WASI -> WasmWasiCompileKlibTask.Name(Compilation(module, platform, isTest))

    else -> error("Unsupported platform for compilation: $platform")
}

internal fun refinedLeafFragmentsDependingOn(fragment: Fragment): Collection<LeafFragment> {
    // Fast exit
    if (fragment is LeafFragment) return listOf(fragment)

    val seen = hashSetOf<Fragment>()
    val stack = mutableListOf(fragment)
    return buildList leaves@ {
        while (stack.isNotEmpty()) {  // DFS
            stack.removeLast().takeIf(seen::add)?.let { fragment ->
                if (fragment is LeafFragment)
                    this@leaves.add(fragment)
                fragment.fragmentDependants.asSequence()
                    .filter { it.type == FragmentDependencyType.REFINE }
                    .map(FragmentLink::target)
                    .apply(stack::addAll)
            }
        }
    }
}