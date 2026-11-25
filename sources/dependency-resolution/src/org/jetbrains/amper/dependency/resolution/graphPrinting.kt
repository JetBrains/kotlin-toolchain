/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

/**
 * Prints the graph below the node using a Gradle-like output style.
 */
fun DependencyNode.prettyPrint(forMavenNode: MavenCoordinates? = null): String = buildString {
    val allMavenDepsKeys = distinctBfsSequence()
        .map { it.unwrap() }
        .filterIsInstance<MavenDependencyNode>()
        .groupBy { it.key }
    prettyPrint(this, allMavenDepsKeys, forMavenNode = forMavenNode)
}

private fun DependencyNode.prettyPrint(
    builder: StringBuilder,
    allMavenDepsKeys: Map<Key<MavenDependency>, List<MavenDependencyNode>>,
    indent: StringBuilder = StringBuilder(),
    visited: MutableSet<Pair<Key<*>, Any?>> = mutableSetOf(),
    addLevel: Boolean = false,
    forMavenNode: MavenCoordinates? = null
) {
    val thisUnwrapped = unwrap()
    builder.append(indent).append(graphEntryName)

    // key doesn't include a version on purpose,
    // but different nodes referencing the same MavenDependency result in the same dependencies
    // => add no need to distinguish those while pretty printing
    val seen = !visited.add(key to ((thisUnwrapped as? MavenDependencyNode)?.groupingGraphEntryKey() ?: (thisUnwrapped as? MavenDependencyConstraintNode)?.dependencyConstraint))
    if (seen && children.any { it.shouldBePrinted(thisUnwrapped, allMavenDepsKeys, forMavenNode) }) {
        builder.append(" (*)")
    } else if (thisUnwrapped is MavenDependencyConstraintNode) {
        builder.append(" (c)")
    }
    builder.append('\n')
    if (seen || children.isEmpty()) {
        return
    }

    if (indent.isNotEmpty()) {
        indent.setLength(indent.length - 5)
        if (addLevel) {
            indent.append("│    ")
        } else {
            indent.append("     ")
        }
    }

    children
        .filter { it.shouldBePrinted(thisUnwrapped, allMavenDepsKeys, forMavenNode) }
        .let { filteredNodes ->
            filteredNodes.forEachIndexed { i, it ->
                val addAnotherLevel = i < filteredNodes.size - 1
                if (addAnotherLevel) {
                    indent.append("├─── ")
                } else {
                    indent.append("╰─── ")
                }
                it.prettyPrint(builder, allMavenDepsKeys, indent, visited, addAnotherLevel, forMavenNode)
                indent.setLength(indent.length - 5)
            }
        }
}

private fun DependencyNode.shouldBePrinted(
    parent: DependencyNode,
    allMavenDepsKeys: Map<Key<MavenDependency>, List<MavenDependencyNode>>,
    forMavenNode: MavenCoordinates? = null
): Boolean = unwrap().let {
    when(it) {
        is MavenDependencyConstraintNode -> !it.repeatsVersionVia(parent) && it.isConstraintAffectingTheGraph(allMavenDepsKeys, forMavenNode)
        is MavenDependencyNode -> !it.isSubstitutedByParent(parent)
        else -> true
    }
}

/**
 * Returns `true` if this node carries substitution pointing to its [parent] (see [MavenDependency.substitutedBy]).
 * Such a substitution node is added for platform-specific coordinates of KMP-library along
 * with root coordinates when KAR-based library is added to the resolution graph.
 * Substitution node is the way to ensure that legacy-published platform-specific library of old version
 * is aligned by version with KAR-based one and that platform-specific artifacts are taken from root coordinates
 * instead of platform-specific ones which don't exist for the new version.
 */
private fun MavenDependencyNode.isSubstitutedByParent(parent: DependencyNode): Boolean {
    val substitutedBy = (unwrap() as MavenDependencyNode).dependency.substitutedBy ?: return false
    val parentCoordinates = (parent.unwrap() as? MavenDependencyNode)?.dependency?.coordinates
    return substitutedBy == parentCoordinates
}

/**
 * Returns `true` if this constraint just repeats the version of the module its [parent] came from.
 * For example, a KMP platform module constraining its root module,
 * or a module of a library group aligning its dependent sibling module (as AndroidX libraries do).
 */
private fun MavenDependencyConstraintNode.repeatsVersionVia(parent: DependencyNode): Boolean =
    parent.parents.isNotEmpty()
            && parent.parents.all { it is MavenDependencyNode && it.group == group && it.module == module }

private fun MavenDependencyConstraintNode.isConstraintAffectingTheGraph(
    allMavenDepsKeys: Map<Key<MavenDependency>, List<MavenDependencyNode>>,
    forMavenNode: MavenCoordinates?
): Boolean =
    allMavenDepsKeys[this.key]?.let { affectedNode ->
        // If there is a dependency with the original version equal to the constraint version, then constraint is noop.
        affectedNode.none { dep ->
            dep.originalVersion == dep.dependency.version && dep.originalVersion == this.version.resolve()
        }
                &&
                // The constraint version is the same as the resulted dependency version,
                // and the original dependency version is different (⇒ constraint might have affected resolution)
                affectedNode.any { dep ->
                    this.version.resolve() == dep.dependency.version && dep.originalVersion != dep.dependency.version
                }
    } ?: forMavenNode?.let { group == it.groupId && module == it.artifactId }
    ?: false
