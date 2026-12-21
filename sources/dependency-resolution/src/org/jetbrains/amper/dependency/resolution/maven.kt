/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.jetbrains.amper.dependency.resolution.attributes.AndroidBuildType
import org.jetbrains.amper.dependency.resolution.attributes.Attribute
import org.jetbrains.amper.dependency.resolution.attributes.AttributeValue
import org.jetbrains.amper.dependency.resolution.attributes.Category
import org.jetbrains.amper.dependency.resolution.attributes.DependencyBundling
import org.jetbrains.amper.dependency.resolution.attributes.DependencyBundling.External
import org.jetbrains.amper.dependency.resolution.attributes.KarCompressionMethod
import org.jetbrains.amper.dependency.resolution.attributes.KotlinNativeTarget
import org.jetbrains.amper.dependency.resolution.attributes.KotlinPlatformType
import org.jetbrains.amper.dependency.resolution.attributes.KotlinWasmTarget
import org.jetbrains.amper.dependency.resolution.attributes.PUBLISHED_SUFFIX
import org.jetbrains.amper.dependency.resolution.attributes.PluginApiVersion
import org.jetbrains.amper.dependency.resolution.attributes.Usage
import org.jetbrains.amper.dependency.resolution.attributes.getAttributeValue
import org.jetbrains.amper.dependency.resolution.attributes.hasKotlinNativeTarget
import org.jetbrains.amper.dependency.resolution.attributes.hasKotlinPlatformType
import org.jetbrains.amper.dependency.resolution.attributes.hasKotlinWasmTarget
import org.jetbrains.amper.dependency.resolution.attributes.hasNoAttribute
import org.jetbrains.amper.dependency.resolution.attributes.isDocumentation
import org.jetbrains.amper.dependency.resolution.diagnostics.BomDeclaredAsRegularDependency
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.DependencyIsNotMultiplatform
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.FailedRepackagingKMPLibrary
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.IncompleteKotlinArchive
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.InvalidKotlinArchive
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.InvalidValueInMetadata
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.KotlinMetadataHashNotResolved
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.KotlinMetadataMissing
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.KotlinMetadataNotResolved
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.KotlinProjectStructureMetadataMissing
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.ModuleFileNotDownloaded
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.MoreThanOneVariant
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.NoMatchingVariantForPlatform
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.NoVariantForPlatform
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.PomWasFoundButMetadataIsMissing
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.PomWasNotFound
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.SeveralKotlinArchives
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnableToDetermineDependencyVersion
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnableToDetermineDependencyVersionForKotlinLibrary
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnableToParseMetadata
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnexpectedDependencyFormat
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnresolvedMavenDependencyPackagingType
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnsupportedCapabilities
import org.jetbrains.amper.dependency.resolution.diagnostics.DiagnosticReporter
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.MetadataResolvedWithPomErrors
import org.jetbrains.amper.dependency.resolution.diagnostics.PlatformsAreNotSupported
import org.jetbrains.amper.dependency.resolution.diagnostics.PomResolvedWithMetadataErrors
import org.jetbrains.amper.dependency.resolution.diagnostics.RegularDependencyDeclaredAsBom
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.SimpleDiagnosticDescriptor
import org.jetbrains.amper.dependency.resolution.diagnostics.UnableToResolveDependency
import org.jetbrains.amper.dependency.resolution.diagnostics.asMessage
import org.jetbrains.amper.dependency.resolution.diagnostics.hasErrors
import org.jetbrains.amper.dependency.resolution.files.KotlinArchiveExtraction
import org.jetbrains.amper.dependency.resolution.files.produceFileWithDoubleLockAndHash
import org.jetbrains.amper.dependency.resolution.maven.resolvePom
import org.jetbrains.amper.dependency.resolution.metadata.xml.Project
import org.jetbrains.amper.dependency.resolution.metadata.xml.localRepository
import org.jetbrains.amper.dependency.resolution.metadata.xml.parseSettings
import org.jetbrains.amper.dependency.resolution.swiftpm.SwiftPMDependenciesMetadataNodeImpl
import org.jetbrains.amper.incrementalcache.getDynamicInputs
import org.jetbrains.amper.telemetry.use
import org.jetbrains.gradle.module.metadata.format.AvailableAt
import org.jetbrains.gradle.module.metadata.format.Capability
import org.jetbrains.gradle.module.metadata.format.Dependency
import org.jetbrains.gradle.module.metadata.format.File
import org.jetbrains.gradle.module.metadata.format.Module
import org.jetbrains.gradle.module.metadata.format.Variant
import org.jetbrains.gradle.module.metadata.format.Version
import org.jetbrains.gradle.module.metadata.format.parseMetadata
import org.jetbrains.kotlin.archive.InvalidKotlinArchiveException
import org.jetbrains.kotlin.archive.KotlinArchiveLayout
import org.jetbrains.kotlin.metadata.format.projectStructure.KotlinProjectStructureMetadata
import org.jetbrains.kotlin.metadata.format.projectStructure.SourceSet
import org.jetbrains.kotlin.metadata.format.projectStructure.parseKmpLibraryMetadata
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

private val logger = LoggerFactory.getLogger("dr/maven.kt")

interface MavenDependencyNode : DependencyNode {
    val originalVersion: String?
    val versionFromBom: String?
    val isBom: Boolean

    val dependency: MavenDependency

    /**
     * Contains nodes that override this node's version and were exact ground for resolving the conflict.
     *
     * Note: There could be other nodes of the resolved version in the same graph not included in this set.
     * Such nodes might have been added to the graph after the conflict was resolved at the conflict resolution wave.
     * Such a node won't produce new conflict, and the next conflict resolution wave will leave overriddenBy untouched.
     */
    val overriddenBy: Set<DependencyNode>

    override val key: Key<MavenDependency>

    override val graphEntryName: String
        get() = (if (dependency.version == originalVersion) {
            dependency.coordinates.copy(packagingType = null)
                .toPrettyString()
        } else {
            getOriginalMavenCoordinates().copy(packagingType = null)
                .toPrettyString(overridingVersion = dependency.version)
        }) + (dependency.substitutedBy?.let { " (substituted by ${it.toPrettyString()})" } ?: "")

    fun getOriginalMavenCoordinates(): MavenCoordinates = dependency.coordinates.copy(version = originalVersion)

    fun getMavenCoordinatesForPublishing(): MavenCoordinates

    fun getParentKmpLibraryCoordinates(): MavenCoordinates?

    /**
     * This key is the same as used for the resolving unique [MavenDependencyNode]
     * from the module cache during resolution with one difference:
     * it contains an empty packaging type instead of a declared one.
     *
     * This helps to group similar nodes corresponding to the same dependency with different packaging types.
     * In the graph such dependencies have the same representation (the same list of dependencies, graphEntryName, etc...),
     * but are presented with different [MavenDependencyNode] referencing different [MavenDependency]
     * and might be resolved to different sets of files.
     * Such nodes don't conflict with each other logically,
     * their related files (artifacts) are combined when it comes to classpath calculation.
     */
    fun groupingGraphEntryKey(): String =
        dependency.coordinates
            .copy(packagingType = null)
            .uniqueResolutionKey(
                resolutionConfig = dependency.resolutionConfig,
                isBom = isBom,
            )
}

internal fun MavenCoordinates.uniqueResolutionKey(
    resolutionConfig: ResolutionConfig,
    isBom: Boolean,
) =
    toPrettyString() +
            ":$isBom" +
            "${resolutionConfig.scope}:${resolutionConfig.platforms.joinToString { it.pretty }}"

internal fun MavenDependencyNode.getKey(): Key<MavenDependency> = Key<MavenDependency>("$group:$module")

val MavenDependencyNode.group
    get() = dependency.group
val MavenDependencyNode.module
    get() = dependency.module
val MavenDependencyNode.classifier
    get() = dependency.classifier

@Serializable
@SerialName("MDN")
internal class SerializableMavenDependencyNode internal constructor(
    override val originalVersion: String?,
    override val versionFromBom: String? = null,
    override val isBom: Boolean = false,
    override val messages: List<Message> = emptyList(),
    private val dependencyRef: MavenDependencyReference,
    override val childrenRefs: MutableList<DependencyNodeReference> = mutableListOf(),
    internal val overriddenByRefs: MutableSet<DependencyNodeReference> = mutableSetOf(),
    private val coordinatesForPublishing: MavenCoordinates? = null,
    private val parentKmpLibraryCoordinates: MavenCoordinates? = null,
    @Transient
    private val graphContext: DependencyGraphContext = currentGraphContext()
) : MavenDependencyNode, SerializableDependencyNodeBase(graphContext) {

    override val key by lazy { getKey() }

    override fun getMavenCoordinatesForPublishing(): MavenCoordinates = coordinatesForPublishing ?: getOriginalMavenCoordinates()
    override fun getParentKmpLibraryCoordinates(): MavenCoordinates? = parentKmpLibraryCoordinates

    override val overriddenBy: Set<DependencyNode> by lazy { overriddenByRefs.map { it.toNodePlain(graphContext) }.toSet() }
    override val dependency: MavenDependency by lazy { dependencyRef.toNodePlain(graphContext) }
}

/**
 * Serves as a holder for a dependency defined by Maven coordinates, namely, group, module, and version.
 * While each node in a graph is expected to be unique, its [dependency] can be shared across other nodes
 * as long as their groups and modules match.
 * A version discrepancy might occur if a conflict resolution algorithm intervenes and is expected.
 *
 * The node doesn't do actual work but simply delegates to the [dependency] that can change over time.
 * This allows reusing dependency resolution results but still holding information about the origin.
 *
 * It's the responsibility of the caller to set a parent for this node if none was provided via the constructor.
 *
 * @see [DependencyNodeHolderWithContext]
 */
class MavenDependencyNodeWithContext internal constructor(
    templateContext: Context,
    dependency: MavenDependencyImpl,
    parentNodes: Set<DependencyNodeWithContext> = emptySet(),
) : MavenDependencyNode, DependencyNodeWithContext {

    internal constructor(
        templateContext: Context,
        coordinates: MavenCoordinates,
        isBom: Boolean,
        parentNodes: Set<DependencyNodeWithContext> = emptySet(),
    ) : this(
        templateContext,
        templateContext.createOrReuseDependency(coordinates, isBom),
        parentNodes,
    )

    override val context: Context = templateContext.copyWithNewNodeCache(parentNodes)

    override val parents: Set<DependencyNode> get() = context.nodeParents

    @Volatile
    override var dependency: MavenDependencyImpl = dependency
        private set(value) {
            assert(group == value.group) { "Groups don't match. Expected: $group, actual: ${value.group}" }
            assert(module == value.module) { "Modules don't match. Expected: $module, actual: ${value.module}" }
            field = value
        }

    /**
     * This method is intended to be used when the dependency version is updated
     * (due to conflict resolution or due to unspecified version substitution).
     * It updates dependency reference and recalculates children immediately
     * causes actualizing parents of old children no longer referenced from this node after update.
     */
    internal fun updateDependency(dependency: MavenDependencyImpl) {
        this.dependency = dependency
        children // causes actualizing parents of old children no longer referenced from this node
    }

    override val originalVersion: String? = dependency.version

    override val isBom: Boolean = dependency.isBom

    override val key = getKey()

    /**
     * This version taken from imported BOM is set to this field by dependency resolution (on the build graph stage)
     * for those nodes having an original version unspecified.
     *
     * Resolved node version is taken from [dependency] anyway, since it could be overridden during conflict resolution.
     * This field is used as additional information representing the intermediate version taken from BOM.
     */
    override var versionFromBom: String? = null
        internal set

    override var overriddenBy: Set<DependencyNode> = emptySet()
        internal set

    override val children: List<DependencyNodeWithContext> by PropertyWithDependencyGeneric(
        dependencyProviders = listOf(
            { thisRef: MavenDependencyNodeWithContext -> thisRef.dependency.children },
            { thisRef: MavenDependencyNodeWithContext -> thisRef.dependency.dependencyConstraints },
            { thisRef: MavenDependencyNodeWithContext -> thisRef.dependency.swiftPMDependenciesMetadata },
        ),
        valueProvider = { dependencies ->
            val children = dependencies[0] as List<*>
            val dependencyConstraints = dependencies[1] as List<*>
            val swiftPMDependenciesMetadata = dependencies[2] as DependencyFileImpl?
            val parentsClosure = this.withTransitiveParents()
            children.map { it as MavenDependencyImpl }.mapNotNull { mavenDependency ->
                // The parent edge is added only for a kept child: a dropped child never becomes a
                // parent, so the nodes computing their children concurrently never see the edge
                // the drop removes.
                context.getOrCreateNode(mavenDependency)
                    .takeIf { child -> !child.formsCycle(parentsClosure) }
                    ?.also { child -> child.context.nodeParents.add(this) }
            } + dependencyConstraints.map {
                context.getOrCreateConstraintNode(it as MavenDependencyConstraintImpl, this)
            } + swiftPMDependenciesMetadata?.let {
                listOf(SwiftPMDependenciesMetadataNodeImpl(it, this@MavenDependencyNodeWithContext, templateContext))
            }.orEmpty()
        },
        onValueRecalculated = { oldValue, newValue ->
            if (oldValue != null) {
                (oldValue - newValue.toSet()).forEach { it.context.nodeParents.remove(this) }
            }
        }
    )

    /**
     * The messages of the [dependency] without those that are not reported for transitive dependencies
     * if this node is transitive (see [Message.reportTransitive]).
     */
    override val messages: List<Message>
        get() = dependency.messages.filter { it.reportTransitive || !isTransitive }

    override suspend fun resolveChildren(level: ResolutionLevel, transitive: Boolean) {
        dependency.resolveChildren(context, level, transitive)
    }

    override suspend fun downloadDependencies(level: ResolutionLevel, downloadSources: Boolean) =
        context.debugSpanBuilder("MavenDependencyNode.downloadDependencies")
            .setAttribute("coordinates", dependency.toString())
            .use {
                dependency.downloadDependencies(context, level, downloadSources)
            }

    override fun toString(): String = graphEntryName

    override val cacheEntryKey: CacheEntryKey
        get() = CacheEntryKey.CompositeCacheEntryKey(listOf(
            getOriginalMavenCoordinates(),
            isBom
        ))

    /**
     * Check that adding the node is safe, i.e., doesn't lead to a cycle in the dependency graph.
     *
     * This method uses the precalculated ancestors of the potential parent (if the node has no parents
     * yet) to optimize performance (avoiding traversing parents' hierarchy for each child).
     * If it has any parents, then the actual parents closure is calculated
     * (because the node might have been referenced from several places and not all of them are known
     * at the moment precalculated new parent closure is calculated.)
     */
    private fun DependencyNode.formsCycle(precalculatedNewParentClosure: Set<DependencyNode>): Boolean {
        return if (this.parents.isEmpty()) {
            precalculatedNewParentClosure.any { it.key == this.key }
        } else {
            // The potential parent's ancestors are checked together with the child's own ones: the
            // parent edge is added to the graph only for a kept child, so the walk can't see it here.
            (this.transitiveParents() + precalculatedNewParentClosure).any { it.key == this.key }
        }
    }

    private fun DependencyNode.withTransitiveParents(): Set<DependencyNode> {
        return transitiveParents() + this
    }

    /**
     * NB: This method currently works properly only in the single-platform (or jvm+android) resolution context.
     *
     * todo (AB) : Replace with proper isKmpLibrary() condition that takes multi-platform context into account
     */
    fun isKmpLibrary(): Boolean = when {
        context.settings.isSinglePlatformContext() -> dependency.filesRaw(false).isEmpty()
        else -> false
    }

    /**
     * For a platform-specific artifact introduced into the resolution by a KMP library
     * (as one of its `available-at`), this method returns the coordinates of such a KMP library.
     *
     * This method is useful for IDE to find out if the library can be introduced to a module by depending on the
     * original multiplatform library (e.g., if the symbol from the platform-specific part was found).
     *
     * This is the counterpart of [getMavenCoordinatesForPublishing].
     *
     * If the current node is not a platform-specific variant of a KMP library, `null` is returned.
     */
    override fun getParentKmpLibraryCoordinates(): MavenCoordinates? {
        // When the node is resolved in the multiplatform context, it's unlikely that any platforms-specific artifacts
        // will be resolved for KMP libraries. Thus, there will be no nodes to call this method on.
        if (!context.settings.isSinglePlatformContext()) return null

        // A substituted node stands for the module of the library that takes its place (see [MavenDependency.substitutedBy]).
        dependency.substitutedBy?.let { return it }

        val thisCoordinates = dependency.coordinates
        for (parent in parents) {
            if (parent !is MavenDependencyNodeWithContext) continue

            if (parent.isKmpLibrary()) {
                val availableAtCoordinates = with(parent.dependency) { variants.withoutDocumentationAndMetadata }
                    .mapNotNull { it.`available-at`?.toCoordinates() }

                if (availableAtCoordinates.any { it == thisCoordinates }) {
                    return parent.dependency.coordinates
                }
            }
        }

        return null
    }

    /**
     * Publishing of a KMP library involves publishing various variants of this library for different platforms.
     * JVM single-platform variant might be consumed by a simple Maven/Gradle project that is not aware of KMP at all.
     * That means, JVM variant, when it comes to declaring dependencies during publication, should not refer to other KMP libraries,
     * but instead it should declare dependencies on JVM-specific variants of those libraries.
     *
     * This method provides coordinates of platform-specific variant for the KMP library.
     *
     * Method is supposed to be called on a maven dependency node from the resolved dependencies graph.
     * If the dependency is a KMP library, but resolution is done in a single-platform context,
     * then this method returns coordinates of the platform-specific library variant.
     * Otherwise (non KMP dependency or multi-platform resolution context), the original dependency coordinates are returned.
     *
     * Returned coordinates should be used while declaring dependency of the platform-specific variant being published
     * instead of the reference on the KMP library itself.
     *
     * Note: Returned maven coordinates contain an original dependency version, which is declared in the configuration file,
     * not the actual one that might have been changed due to a conflict resolution process.
     * This is because declared dependencies are published, not resolved ones.
     */
    override fun getMavenCoordinatesForPublishing(): MavenCoordinates {
        // Note: no exception for jvm+android context here (original dependency coordinates are returned)
        if (context.settings.platforms.size == 1 && isKmpLibrary()) {
            val childrenOriginalCoordinates = children
                .filterIsInstance<MavenDependencyNodeWithContext>()
                .mapNotNull { nested ->
                    nested.originalVersion()?.let { nested.dependency.coordinates.copy(version = it) }
                }
            val singlePlatformCoordinates = with(dependency) { variants.withoutDocumentationAndMetadata }
                .mapNotNull { it.`available-at`?.toCoordinates() }
                .singleOrNull { it in childrenOriginalCoordinates }

            // todo (AB): [KTC-5270] Take corresponding entry from childrenOriginalCoordinates and check its _single_ file extension.
            //  If it is AAR then add it as a packaging type to the return coordinates for publishing.
            //  (maybe not only AAR? maybe KLib as well?)
            //  Ensure, that specified packaging type is actually used on publication for filling dependency.type.
            if (singlePlatformCoordinates != null) return singlePlatformCoordinates
        }

        return getOriginalMavenCoordinates()
    }
}

interface MavenDependencyConstraintNode : DependencyNode {
    val group: String
    val module: String
    val version: Version

    val dependencyConstraint: MavenDependencyConstraint

    /**
     * Contains nodes that override this node's version and were exact ground for resolving the conflict.
     *
     * Note: There could be other nodes of the resolved version in the same graph not included in this set.
     * Such nodes might have been added to the graph after the conflict was resolved at the conflict resolution wave.
     * Such a node won't produce new conflict, and the next conflict resolution wave will leave overriddenBy untouched.
     */
    val overriddenBy: Set<DependencyNode>

    override val key: Key<MavenDependency>

    override val graphEntryName: String
        get() = if (dependencyConstraint.version == version) {
            "$group:$module:${version.resolve()}"
        } else {
            "$group:$module:${version.asString()} -> ${dependencyConstraint.version.asString()}"
        }
}

internal fun MavenDependencyConstraintNode.getKey(): Key<MavenDependency> = Key<MavenDependency>("$group:$module") // reusing the same key as MavenDependencyNode

@Serializable(with = MavenDependencyConstraintReference.Serializer::class)
class MavenDependencyConstraintReference(
    override val index: MavenDependencyConstraintIndex
): GraphEntryReference {
    fun toNodePlain(graphContext: DependencyGraphContext): MavenDependencyConstraint =
        graphContext.getMavenDependencyConstraint(index)

    internal companion object Serializer : ReferenceSerializer<MavenDependencyConstraintReference>() {
        override fun Int.toReference() = MavenDependencyConstraintReference(this)
        override fun getReferenceClass() = MavenDependencyConstraintReference::class
    }
}


@Serializable
@SerialName("MDCN")
internal class SerializableMavenDependencyConstraintNode internal constructor(
    override val group: String,
    override val module: String,
    override val version: Version,
    private val dependencyConstraintRef: MavenDependencyConstraintReference,
    override val childrenRefs: List<DependencyNodeReference> = mutableListOf(),
    internal val overriddenByRefs: MutableSet<DependencyNodeReference> = mutableSetOf(),
    override val messages: List<Message> = emptyList(),
    @Transient
    private val graphContext: DependencyGraphContext = currentGraphContext()
) : MavenDependencyConstraintNode, SerializableDependencyNodeBase(graphContext) {

    override val dependencyConstraint: MavenDependencyConstraint by lazy { dependencyConstraintRef.toNodePlain(graphContext) }

    override val key: Key<MavenDependency> by lazy { getKey() } // reusing the same key as MavenDependencyConstraintNode

    override val overriddenBy: Set<DependencyNode> by lazy { overriddenByRefs.map { it.toNodePlain(graphContext) }.toSet() }

}

class MavenDependencyConstraintNodeWithContext internal constructor(
    templateContext: Context,
    dependencyConstraint: MavenDependencyConstraintImpl,
    parentNodes: Set<DependencyNodeWithContext> = emptySet(),
):  MavenDependencyConstraintNode, DependencyNodeWithContext {

    override val context: Context = templateContext.copyWithNewNodeCache(parentNodes)

    @Volatile
    override var dependencyConstraint: MavenDependencyConstraintImpl = dependencyConstraint
        set(value) {
            assert(group == value.group) { "Groups don't match. Expected: $group, actual: ${value.group}" }
            assert(module == value.module) { "Modules don't match. Expected: $module, actual: ${value.module}" }
            field = value
        }

    override val group: String = dependencyConstraint.group
    override val module: String = dependencyConstraint.module
    override val version: Version = dependencyConstraint.version

    override val key: Key<MavenDependency> = getKey() // reusing the same key as MavenDependencyConstraintNode

    override var overriddenBy: Set<DependencyNode> = emptySet()
        internal set

    override val children: List<DependencyNodeWithContext> = emptyList()
    override val messages: List<Message> = emptyList()


    override suspend fun resolveChildren(level: ResolutionLevel, transitive: Boolean) {}

    override suspend fun downloadDependencies(level: ResolutionLevel, downloadSources: Boolean) {}

    override fun toString(): String = graphEntryName

    override val cacheEntryKey: CacheEntryKey
        get() = CacheEntryKey.CompositeCacheEntryKey(listOf(group, module, version))
}

private typealias DependencyProvider<T> = (T) -> Any?

/**
 * A lazy property that's recalculated if its dependency changes.
 */
private class PropertyWithDependencyGeneric<T, V : Any>(
    val dependencyProviders: List<DependencyProvider<T>>,
    val valueProvider: (List<Any?>) -> V,
    val onValueRecalculated: (V?, V) -> Unit = { _, _ -> },
) : ReadOnlyProperty<T, V> {

    @Volatile
    private lateinit var dependencies: List<Any?>

    @Volatile
    private lateinit var value: V

    override fun getValue(thisRef: T, property: KProperty<*>): V {
        val newDependencies = dependencyProviders.map { it.invoke(thisRef) }
        if (shouldRecalculate(newDependencies)) {
            synchronized(this) {
                if (shouldRecalculate(newDependencies)) {
                    dependencies = newDependencies
                    val oldValue = if (::value.isInitialized) value else null
                    value = valueProvider(dependencies)
                    onValueRecalculated(oldValue, value)
                }
            }
        }
        return value
    }

    private fun shouldRecalculate(newDependencies: List<Any?>): Boolean =
        !this::value.isInitialized || !this::dependencies.isInitialized || newDependencies.anyIndexed { index, dep -> dep != dependencies[index] }

    private inline fun <T> Iterable<T>.anyIndexed(action: (index: Int, T) -> Boolean): Boolean {
        var index = 0
        for (item in this) {
            if (action(index++, item)) return true
        }
        return false
    }
}

/**
 * Creates a new [MavenDependencyImpl] for the given [coordinates], or reuses an existing one.
 *
 * The cache key doesn't include [substitutedBy] on purpose: a substituted dependency competes for
 * the version of its module as any other, and the nodes it aligns reuse it here, so they resolve
 * as substituted without extra logic. The dependency created first for the coordinates decides:
 * a plain one takes the name, and a later claim of another module withdraws
 * (see [MavenDependency.substitutedBy]).
 */
fun Context.createOrReuseDependency(
    coordinates: MavenCoordinates,
    isBom: Boolean = false,
    substitutedBy: MavenCoordinates? = null,
): MavenDependencyImpl =
    this.resolutionCache.computeIfAbsent(Key<MavenDependencyImpl>(
        coordinates.uniqueResolutionKey(settings, isBom)
    )) {
        MavenDependencyImpl(this.settings, coordinates, isBom, substitutedBy)
    }

internal fun Context.createOrReuseDependencyConstraint(
    group: String,
    module: String,
    version: Version
): MavenDependencyConstraintImpl =
    this.resolutionCache.computeIfAbsent(Key<MavenDependencyConstraintImpl>(
        "$group:$module:$version"
    )) {
        MavenDependencyConstraintImpl(group, module, version)
    }

interface MavenDependencyConstraint {
    val group: String
    val module: String
    val version: Version

    /**
     * Constraints equal by content share a single graph entry, whatever their implementation
     * (a serialized graph might combine nodes restored from the cache with nodes resolved anew).
     */
    fun toSerializableReference(graphContext: DependencyGraphContext): MavenDependencyConstraintReference {
        val constraintPlain = MavenDependencyConstraintPlain(group, module, version)
        return graphContext.getMavenDependencyConstraintReference(constraintPlain)
            ?: graphContext.registerMavenDependencyConstraintPlain(constraintPlain, constraintPlain)
    }
}

data class MavenDependencyConstraintImpl(
    override val group: String,
    override val module: String,
    override val version: Version
) : MavenDependencyConstraint

@Serializable
@SerialName("MDC")
data class MavenDependencyConstraintPlain(
    override val group: String,
    override val module: String,
    override val version: Version
) : MavenDependencyConstraint

internal fun shouldIgnoreDependency(group: String, module: String, context: Context): Boolean {
    return MavenGroupAndArtifact(group, module) in context.settings.dependenciesBlocklist
}

internal fun AvailableAt.shouldIgnoreDependency(context: Context) = shouldIgnoreDependency(group, module, context)

/**
 * The name of the KMP source set represented by the given dependency file.
 */
val KmpSourceSetName = Key<String>("KmpSourceSetName")

/**
 * Represents the list of platforms supported by the given source set.
 *
 * It is required for IDE to know about the capabilities of the dependency, which allows properly suggesting it
 * for adding as a dependency found by the unresolved reference search.
 */
val KmpPlatforms = Key<Set<ResolutionPlatform>>("KmpPlatforms")

interface MavenDependency {
    val coordinates: MavenCoordinates
    val packaging: String?
    val resolutionConfig: ResolutionConfig
    val messages: List<Message>
    val state: ResolutionState
    val pomPath: Path?

    /**
     * The coordinates of the module that takes the place of this dependency:
     * a substituted dependency has no metadata, files or diagnostics of its own,
     * its single child is the module [substitutedBy] resolved in the same context.
     */
    val substitutedBy: MavenCoordinates? get() = null

    /**
     * Returns all files belonging to the dependency.
     *
     * This method being called after resolution is finished,
     * guarantied for each returned file that
     * - it either points to the existing path [DependencyFile.resolvedPath]
     * - or the error occurred during file resolution is presented in [messages]
     *   (in that case, [DependencyFile.resolvedPath] might either not exist or be left unspecified)
     *
     * If it is called before resolution is finished,
     * then a list of files that is going to be resolved is returned.
     *
     * @param withSources if set to true and resolution was requested to include sources, then sources will be returned as well.
     * otherwise, only classpath artifacts are returned.
     */
    fun files(withSources: Boolean = false): List<DependencyFile>

    /**
     * Archives with KMP resources of this dependency, they are published as a separate variant
     * for native, JS and Wasm targets only (resources of JVM and Android targets are packed into the main artifact).
     *
     * These files are not a part of [files] on purpose: they are not meant to be put on a compilation classpath,
     * they are archives to be unpacked by a consumer.
     */
    val kmpResourcesFiles: List<DependencyFile> get() = emptyList()

    fun toSerializableReference(graphContext: DependencyGraphContext): MavenDependencyReference {
        return graphContext.getMavenDependencyReference(this)
            ?: run {
                // 1. register plain
                val mavenDependencyPlain = MavenDependencyPlain(
                    coordinates,
                    packaging,
                    messages,
                    files(true).map { DependencyFilePlain(it) },
                    kmpResourcesFiles.map { DependencyFilePlain(it) },
                    substitutedBy,
                    pomPath?.absolutePathString(),
                    resolutionConfig.toSerializableReference(graphContext),
                    state,
                    graphContext
                )
                graphContext.registerMavenDependencyPlain(this, mavenDependencyPlain)

                // 2. enrich it with references
            }
    }
}

val MavenDependency.group
    get() = coordinates.groupId
val MavenDependency.module
    get() = coordinates.artifactId
val MavenDependency.version
    get() = coordinates.version
val MavenDependency.classifier
    get() = coordinates.classifier
val MavenDependency.packagingType
    get() = coordinates.packagingType

@Serializable
@SerialName("MD")
class MavenDependencyPlain internal constructor (
    override val coordinates: MavenCoordinates,
    override val packaging: String? = null,
    override val messages: List<Message> = emptyList(),
    val files: List<DependencyFilePlain>,
    val kmpResourcesFilesPlain: List<DependencyFilePlain> = emptyList(),
    override val substitutedBy: MavenCoordinates? = null,
    private val pomPathAsString: String? = null,
    private val resolutionConfigReference: ResolutionConfigReference,
    override val state: ResolutionState = ResolutionState.RESOLVED,
    @Transient
    private val graphContext: DependencyGraphContext = currentGraphContext()
) : MavenDependency {

    @Transient
    override val pomPath: Path? = pomPathAsString?.let { Path(it) }

    override val resolutionConfig by lazy { resolutionConfigReference.toNodePlain(graphContext) }

    override fun files(withSources: Boolean): List<DependencyFile> {
        return if (withSources) files else files.filterNot { it.isDocumentation }
    }

    override val kmpResourcesFiles: List<DependencyFile> get() = kmpResourcesFilesPlain

    override fun toString() = coordinates.toPrettyString(effectivePackagingType = packaging)
}

@Serializable(with = MavenDependencyReference.Serializer::class)
class MavenDependencyReference(
    override val index: MavenDependencyIndex
): GraphEntryReference {
    fun toNodePlain(graphContext: DependencyGraphContext): MavenDependency =
        graphContext.getMavenDependency(index)

    internal companion object Serializer : ReferenceSerializer<MavenDependencyReference>() {
        override fun Int.toReference() = MavenDependencyReference(this)
        override fun getReferenceClass() = MavenDependencyReference::class
    }
}

/**
 * An actual Maven dependency that can be resolved, that is, populated with children according to the requested
 * [ResolutionScope] and platform.
 * That means MavenDependency is bound to dependency resolution context, i.e., the instance of the class resolved for one context
 * could not be reused in another one.
 * Its [resolve] method contains the resolution algorithm.
 *
 * @see [DependencyFile]
 */
class MavenDependencyImpl internal constructor(
    val settings: Settings,
    override val coordinates: MavenCoordinates,
    val isBom: Boolean,
    override val substitutedBy: MavenCoordinates? = null
): MavenDependency {
    internal constructor(
        settings: Settings,
        groupId: String,
        artifactId: String,
        version: String?,
        isBom: Boolean = false,
    ) : this(settings, MavenCoordinates(groupId, artifactId, version), isBom)

    override val resolutionConfig: ResolutionConfig
        get() = settings

    @Volatile
    override var state: ResolutionState = ResolutionState.INITIAL
        private set

    @Volatile
    private var downloadState: DownloadState = DownloadState.INITIAL

    @Volatile
    internal var variants: List<Variant> = emptyList()

    @Volatile

    internal var sourceSetsFiles: List<DependencyFileImpl> = emptyList()
        private set

    /**
     * It is resolved from pom.xml (and left null if resolution is done via Gradle metadata).
     */
    @Volatile
    private var pomPackagingType: PomPackagingType? = null

    /**
     * Contains either:
     * - a packaging type explicitly specified by dependency coordinates.
     * - `null` - if none is specified in coordinates, and dependency is resolved via Gradle metadata,
     * - the actual packaging type used for resolving dependency if resolution is performed using pom.xml,
     *   packaging type is determined as:
     *     - the value of the packaging element of the pom.xml.
     *     - 'jar' if it is not specified in the pom.xml.
     */
    override val packaging: String? get() = coordinates.packagingType ?: pomPackagingType?.value

    @Volatile
    var children: List<MavenDependencyImpl> = emptyList()
        private set

    @Volatile
    var swiftPMDependenciesMetadata: DependencyFileImpl? = null
        private set

    /**
     * Variants KMP resources of this dependency are published in.
     *
     * KMP resources are published as a separate variant for native, JS and Wasm targets only;
     * resources of JVM and Android targets are packed into the main artifact.
     */
    @Volatile
    internal var kmpResourcesVariants: List<Variant> = emptyList()
        private set

    /**
     * The klibs and the KMP resources extracted from the Kotlin Archive of this dependency
     * for the leaf-platform resolution context, see [extractKotlinArchiveFiles].
     * They appear among the files instead of the KAR file itself (see [filesProvider] and [kmpResourcesFilesProvider]).f
     */
    private var kotlinArchiveFiles: KotlinArchiveFiles? = null

    @Volatile
    internal var dependencyConstraints: List<MavenDependencyConstraintImpl> = emptyList()
        private set

    internal var metadataResolutionFailureMessage: Message? = null
    private var invalidCoordinatesMessage: Message? = null

    override val messages: List<Message>
        get() = if (version == null) {
            listOf(DependencyResolutionDiagnostics.UnspecifiedDependencyVersion.asMessage("$group:$module"))
        } else {
            (invalidCoordinatesMessage ?: metadataResolutionFailureMessage)
                ?.let { listOf(it) }
                ?: (pom.diagnosticsReporter.getMessages() +
                        moduleFile.diagnosticsReporter.getMessages() +
                        (files(withSources = true) + kmpResourcesFiles)
                            .flatMap { it.diagnosticsReporter.getMessages() })
        }

    private val mutex = Mutex()

    // Must be initialized before [moduleFile] and [pom] below: their initializers call [getDependencyFile].
    private val cachedFiles: ConcurrentHashMap<DependencyFileKey, DependencyFileImpl> = ConcurrentHashMap()

    internal val moduleFile = getDependencyFile(
        nameWithoutExtension = getMetadataFileNameWithoutExtension(),
        extension = "module"
    )
    private var moduleMetadata: Module? = null
    val pom = getDependencyFile(
        nameWithoutExtension = getMetadataFileNameWithoutExtension(),
        extension = "pom"
    )
    private var pomText: String? = null
    override val pomPath: Path?
        get() = pom.resolvedPath

    override fun files(withSources: Boolean): List<DependencyFileImpl> =
        filesRaw(withSources = withSources).filterByExistence()

    /**
     * Internal method that provides an ability to skip filtering of non-existing files.
     * It is useful when a resolution is in progress and have intermediate state.
     * External callers are intended to call publicly available [MavenDependency.files]
     * (that returns a list of resolved existing files after resolution had finished or a raw list if it is not yet started)
     */
    internal fun filesRaw(withSources: Boolean = false) =
        if (withSources)
            _files.classpathFiles + _files.documentationAndMetadataFiles
        else
            _files.classpathFiles.filterNot { it.hasSourcesFilename() }

    private fun List<DependencyFileImpl>.filterByExistence(): List<DependencyFileImpl>  {
        val isDownloadFinished = downloadState in [DownloadState.WITHOUT_SOURCES, DownloadState.COMPLETE ]
        if (!isDownloadFinished) return this

        return filter {
            // If an error was detected while resolving this file, return it and skip the existence check.
            // (it might be an error on downloading, or something else that prevented the file from existing locally,
            // the error will be propagated to the main dependency node, see [MavenDependencyImpl.messages])
            val resolvedWithAnError = it.diagnosticsReporter.getMessages().any { it.severity >= Severity.ERROR }
            if (resolvedWithAnError) return@filter true

            val exists = it.resolvedPath?.exists() == true
            // Check below raises a hard error only in case a file returned by DR is supposed to exist, but it doesn't.
            // It indicates some internal inconsistency and treated as an illegal state, that should never happen.
            check(
                exists
                        // a missing optional file is not an internal issue, there was no error detected during its resolution,
                        // the file simply doesn't exist.
                        || it.isOptional
                        // Missing of auto-added documentation doesn't lead to an error no matter what
                        || it.isAutoAddedDocumentation
                        // Missing of documentation doesn't lead to an error no matter what
                        || it.isDocumentation
            ) {
                "File '$it' was returned from dependency resolution, but is missing on disk"
            }
            exists
        }
    }

    private fun DependencyFileImpl.hasSourcesFilename(): Boolean =
        fileName.endsWith("-sources.jar") || fileName.endsWith("-javadoc.jar")

    private val _files: Files by filesProvider()

    /**
     * Archives with KMP resources of this dependency (see [kmpResourcesVariants]).
     *
     * These files are not a part of [files] on purpose: they are not meant to be put on a compilation classpath,
     * they are archives to be unpacked by a consumer.
     */
    override val kmpResourcesFiles: List<DependencyFileImpl> by kmpResourcesFilesProvider()

    private fun kmpResourcesFilesProvider() =
        PropertyWithDependencyGeneric(
            dependencyProviders = listOf(
                { thisRef: MavenDependencyImpl -> thisRef.kmpResourcesVariants },
                { thisRef: MavenDependencyImpl -> thisRef.kotlinArchiveFiles },
            ),
            valueProvider = { dependencies ->
                val kmpResourcesVariants = dependencies[0] as List<*>
                val kotlinArchiveFiles = dependencies[1] as KotlinArchiveFiles?
                val dependency = this@MavenDependencyImpl
                kmpResourcesVariants
                    .map { it as Variant }
                    .flatMap { it.files }
                    .distinctBy { it.url }
                    .flatMap { file ->
                        if (!file.isKotlinArchive()) {
                            listOf(getDependencyFile(dependency, file))
                        } else {
                            // The '.kar' archive is an intermediate format, it never appears among the KMP
                            // resources: the resources of the platform extracted from it appear instead.
                            listOfNotNull(kotlinArchiveFiles?.resources)
                        }
                    }
            }
        )

    private fun filesProvider() =
        PropertyWithDependencyGeneric(
            dependencyProviders = listOf(
                { thisRef: MavenDependencyImpl -> thisRef.variants },
                { thisRef: MavenDependencyImpl -> thisRef.pomPackagingType },
                { thisRef: MavenDependencyImpl -> thisRef.sourceSetsFiles },
                { thisRef: MavenDependencyImpl -> thisRef.kotlinArchiveFiles }
            ),
            valueProvider = { dependencies ->
                val variants = dependencies[0] as List<*>
                val pomPackagingType = dependencies[1] as PomPackagingType?
                val sourceSetsFiles = dependencies[2] as List<*>
                val kotlinArchiveFiles = dependencies[3] as KotlinArchiveFiles?
                val dependency = this@MavenDependencyImpl

                val classpathFiles = mutableListOf<DependencyFileImpl>()
                val documentationAndMetadataFiles = mutableListOf<DependencyFileImpl>()

                variants.takeIf { it.isNotEmpty() }?.let {
                    // Resolution is performed based on Gradle metadata (single-platform or BOM)
                    if (!isBom && (classifier != null || packagingType != null)) {
                        // Either classifier or packaging type are explicitly declared,
                        // file URL is reconstructed from coordinates, files belonging to selected variants are ignored.
                        val isDocumentationOrMetadata = classifier == "sources" || classifier == "javadoc"
                        val targetList = if (isDocumentationOrMetadata) documentationAndMetadataFiles else classpathFiles
                        val nameWithoutExtension = dependency.coordinates.getNameWithoutExtension()
                        val actualPackagingType = coordinates.packagingType ?: "jar"
                        val extension = resolveArtifactExtension(actualPackagingType)
                        targetList.add(dependency.getDependencyFile(nameWithoutExtension, extension, isDocumentation = isDocumentationOrMetadata))
                    } else {
                        it.map { it as Variant }
                        .let {
                            val areSourcesMissing = it.documentationOnly.isEmpty()
                            // The url identifies a file: the same file declared by several of the variants,
                            // or several times in one, is taken into the classpath once.
                            val processedClasspathUrls = mutableSetOf<String>()
                            it.forEach { variant ->
                                val isDocumentationOrMetadata = variant.isDocumentationOrMetadata
                                val targetList = if (isDocumentationOrMetadata) documentationAndMetadataFiles else classpathFiles
                                variant.files.forEach { file ->
                                    if (isDocumentationOrMetadata || processedClasspathUrls.add(file.url)) {
                                        if (file.isKotlinArchive()) {
                                            // The '.kar' archive is an intermediate format, it never appears among
                                            // the files: the klibs extracted from it appear instead
                                            // (see [extractKotlinArchiveFiles]).
                                            targetList.addAll(kotlinArchiveFiles?.klibs.orEmpty())
                                        } else {
                                            targetList.add(getDependencyFile(dependency, file, isDocumentation = isDocumentationOrMetadata))
                                        }
                                    }
                                    if (!isDocumentationOrMetadata && areSourcesMissing) {
                                        documentationAndMetadataFiles.add(getAutoAddedSourcesDependencyFile())
                                    }
                                }
                            }
                        }
                    }
                }

                pomPackagingType?.let {
                    if (coordinates.packagingType == "pom" || isBom) {
                        // skip resolving any artifact if dependency type is explicitly set to 'pom'.
                        return@let
                    }

                    val actualPackagingType = coordinates.packagingType
                    // Preferring packaging type resolved from pom.xml (Gradle like) to the default
                    // dependency type 'jar'.
                    // Falling back to 'jar' if pom.xml declares packaging type 'pom'.
                        ?: pomPackagingType.value.takeIf { it != "pom" }
                        ?: "jar"

                    val extension = resolveArtifactExtension(actualPackagingType)

                    // Library published with packaging type equal to 'pom' may or may not contain actual artifacts.
                    // We try to resolve the default artifact, but it is OK if it doesn't exist.
                    val isOptional = coordinates.packagingType == null && pomPackagingType.value == "pom"

                    // todo (AB): [KTC-5270]
                    //  Packaging type might also imply classifier (if it is not specified explicitly yet)
                    //  It might affect coordinates and thus [getNameWithoutExtension] used in getDependencyFile by default
                    //  See https://maven.apache.org/repositories/dependencies.html
                    classpathFiles.add(dependency.getDependencyFile(extension = extension, isOptional = isOptional))
                    if (extension == "jar") {
                        documentationAndMetadataFiles.add(getAutoAddedSourcesDependencyFile())
                    }
                }

                sourceSetsFiles.map { it as DependencyFileImpl }.forEach {
                    val targetList = if (it.isDocumentation) documentationAndMetadataFiles else classpathFiles
                    targetList.add(it)
                }

                Files(
                    classpathFiles = classpathFiles,
                    documentationAndMetadataFiles = documentationAndMetadataFiles,
                )
            }
        )

    private data class Files(
        val classpathFiles: List<DependencyFileImpl>,
        val documentationAndMetadataFiles: List<DependencyFileImpl>,
    )

    private suspend fun ensureResolvedPaths() {
        _files.ensureResolvedPaths()
        kmpResourcesFiles.forEach { it.getOrResolvePath() }
    }

    private suspend fun Files.ensureResolvedPaths() {
        classpathFiles.forEach { it.getOrResolvePath() }
        documentationAndMetadataFiles.forEach { it.getOrResolvePath() }
    }

    /**
     * The repository module/pom file was downloaded from.
     * If we download a module/pom file from some repository,
     * then it would be optimal to try downloading resolved variants and hashes from the same repository first as well,
     * instead of traversing the list in an original order.
     */
    @Volatile
    internal var repository: Repository? = null
        set(value) {
            if (field == null && value != null) {
                field = value
            }
        }

    override fun toString(): String = coordinates.toPrettyString(effectivePackagingType = packaging)

    suspend fun resolveChildren(
        context: Context,
        level: ResolutionLevel,
        transitive: Boolean = true,
    ) {
        if (state < getTargetState(level, transitive)) {
            mutex.withLock {
                if (state < getTargetState(level, transitive)) {
                    context.debugSpanBuilder("MavenDependencyNode.resolveChildren")
                        .setAttribute("coordinates", this.toString())
                        .use {
                            resolve(context, level, transitive)
                        }
                }
            }
        }
    }

    private fun getMetadataFileNameWithoutExtension() =
        coordinates.copy(classifier = null).getNameWithoutExtension()

    /**
     * A substituted dependency has no metadata and no files of its own.
     * Its single child is the substitute, resolved in the same [context],
     * so the actual artifacts come from that child.
     *
     * The child is added even when the resolution isn't transitive: without it the dependency would
     * have nothing at all.
     */
    private fun resolveAsSubstitution(context: Context, substitutedBy: MavenCoordinates, level: ResolutionLevel, transitive: Boolean) {
        children = if (shouldIgnoreDependency(substitutedBy.groupId, substitutedBy.artifactId, context)) {
            emptyList()
        } else {
            [context.createOrReuseDependency(substitutedBy)]
        }

        state = getTargetState(level, transitive)
    }

    private suspend fun resolve(context: Context, level: ResolutionLevel, transitive: Boolean) {
        if (substitutedBy != null) {
            resolveAsSubstitution(context, substitutedBy, level, transitive)
            return
        }
        try {
            if (version == null || !validateCoordinates())
                return

            resetMetadataDiagnostics()

            val settings = context.settings
            // 1. Download pom.
            val pomText = if (pom.isDownloadedOrDownload(level, context, pom.diagnosticsReporter)) {
                pom.readText()
            } else {
                if (level != ResolutionLevel.NETWORK) {
                    pom.diagnosticsReporter.addMessage(
                        PomWasNotFound.asMessage(
                            this,
                            extra = DependencyResolutionBundle.message(
                                "extra.repositories",
                                settings.repositoryUrls.joinToString()
                            ),
                        )
                    )
                }
                null
            }
            this.pomText = pomText

            // 2. If pom is missing or mentions metadata, use it.
            if (pomText == null || pomText.contains("do_not_remove: published-with-gradle-metadata")) {
                if (moduleFile.isDownloadedOrDownload(level, context, moduleFile.diagnosticsReporter)) {
                    resolveUsingMetadata(context, level, transitive, moduleFile.diagnosticsReporter)
                    return
                }
                if (pomText != null) {
                    if (level != ResolutionLevel.NETWORK) {
                        moduleFile.diagnosticsReporter.addMessage(
                            PomWasFoundButMetadataIsMissing.asMessage(
                                this,
                                extra = DependencyResolutionBundle.message(
                                    "extra.repositories",
                                    settings.repositoryUrls.joinToString()
                                ),
                            )
                        )
                    }
                }
            }
            // 3. If metadata can't be used, use pom.
            if (pomText != null) {
                resolveUsingPom(pomText, context, level, transitive, pom.diagnosticsReporter)
                return
            }
        } finally {
            // Covers the paths that return before the state is published (e.g. a failed metadata download).
            ensureResolvedPaths()
            // 4. if neither pom nor module file were downloaded
            if (state < getTargetState(level, transitive)) {
                metadataResolutionFailureMessage = UnableToResolveDependency(
                    coordinates = this.coordinates,
                    repositoryUrls = context.settings.repositoryUrls,
                    resolutionLevel = level,
                    childMessages = pom.diagnosticsReporter.getMessages() + moduleFile.diagnosticsReporter.getMessages(),
                )
            }
        }
    }

    private fun getTargetState(level: ResolutionLevel, transitive: Boolean) =
        when (level) {
            ResolutionLevel.LOCAL -> ResolutionState.UNSURE
            ResolutionLevel.NETWORK -> if (transitive) ResolutionState.RESOLVED else ResolutionState.RESOLVED_WITHOUT_CHILDREN
        }

    private fun getTargetDownloadState(downloadSources: Boolean): DownloadState =
        if (downloadSources) DownloadState.COMPLETE else DownloadState.WITHOUT_SOURCES

    private fun resetMetadataDiagnostics() {
        metadataResolutionFailureMessage = null
        invalidCoordinatesMessage = null
        pom.diagnosticsReporter.reset()
        moduleFile.diagnosticsReporter.reset()
    }

    internal fun validateCoordinates(): Boolean {
        coordinates.invalidCoordinatesMessage()?.also { invalidCoordinatesMessage = it }
        return invalidCoordinatesMessage == null
    }

    private fun List<Variant>.filterWithFallbackScope(scope: ResolutionScope): List<Variant> {
        val scopeVariants = this.filter { scope.matches(it) }
        return scopeVariants.takeIf { it.withoutDocumentationAndMetadata.isNotEmpty() }
            ?: scope.fallback()?.let { fallbackScope ->
                this.filter { fallbackScope.matches(it) }.takeIf { it.withoutDocumentationAndMetadata.isNotEmpty() }
            }
            ?: scopeVariants
    }

    private fun List<Variant>.filterWithFallbackPlatform(platform: ResolutionPlatform): List<Variant> {
        val platformVariants = this.filter { platform.type.matches(it) }
        return when {
            platformVariants.withoutDocumentationAndMetadata.isNotEmpty()
                    || platform.type.fallback == null -> platformVariants

            else -> this.filter { platform.type.fallback.matches(it) }
        }
    }

    private fun List<Variant>.filterWithFallbackJvmEnvironment(platform: ResolutionPlatform): List<Variant> {
        val platformVariants = this.filter { platform.type.matchesJvmEnvironment(it) }
        return when {
            platformVariants.withoutDocumentationAndMetadata.isNotEmpty()
                    || platform.type.fallback == null -> platformVariants

            else -> this.filter { platform.type.fallback.matchesJvmEnvironment(it) }
        }
    }

    private fun List<Variant>.filterWellKnowSpecialLibraries(group: String, module: String): List<Variant> {
        if (withoutDocumentationAndMetadata.size <= 1) return this

        if (group == "org.jetbrains.kotlin"
            && (module == "kotlin-gradle-plugin" || module == "fus-statistics-gradle-plugin")
        ) {
            val nonVersionVariants = filter { it.hasNoAttribute(PluginApiVersion) }
            if (nonVersionVariants.withoutDocumentationAndMetadata.size == 1) return nonVersionVariants
        }

        return this
    }

    private fun List<Variant>.filterMultipleVariantsByUnusedAttributes(): List<Variant> {
        return when {
            (this.withoutDocumentationAndMetadata.size == 1) -> this
            else -> {
                val usedAttributes = setOf(
                    "org.gradle.category",
                    "org.gradle.usage",
                    "org.jetbrains.kotlin.native.target",
                    "org.jetbrains.kotlin.platform.type",
                    "org.gradle.jvm.environment"
                )
                val minUnusedAttrsCount = this.minOfOrNull { v ->
                    v.attributes.count { it.key !in usedAttributes }
                }
                this.filter { v -> v.attributes.count { it.key !in usedAttributes } == minUnusedAttrsCount }
                    .let {
                        if (it.withoutDocumentationAndMetadata.size == 1) {
                            it
                        } else {
                            this
                        }
                    }
            }
        }
    }

    /**
     * It is intended to be called as the last resort in case several variants are still in play.
     * If all those variants have the same attribute and a single variant has the attribute with a preferred value,
     * then such a variant is selected.
     * Otherwise, the original variants list is returned.
     *
     * The release variant is preferred among the Android build types,
     * since the Android build type of the consumer is not taken into account by the resolution.
     */
    private fun List<Variant>.filterMultipleVariantsByAttributePreferredValue(): List<Variant> {
        return if (this.withoutDocumentationAndMetadata.size > 1) {
            filterMultipleVariantsByAttribute(attribute = DependencyBundling, preferredValue = External)
                .filterMultipleVariantsByAttribute(attribute = AndroidBuildType, preferredValue = AndroidBuildType.Release)
        } else {
            this
        }
    }

    private inline fun <reified T : AttributeValue> List<Variant>.filterMultipleVariantsByAttribute(
        attribute: Attribute<T>, preferredValue: T
    ): List<Variant> {
        if (this.withoutDocumentationAndMetadata.all { v -> v.getAttributeValue(attribute) != null }) {
            // All variants contain the attribute, so we could try resolving the best match
            this.filter { v ->
                v.hasNoAttribute(attribute)
                        || v.getAttributeValue(attribute) == preferredValue
            }.let {
                if (it.withoutDocumentationAndMetadata.size == 1) {
                    return it
                }
            }
        }

        return this
    }

    private suspend fun resolveUsingMetadata(
        context: Context,
        level: ResolutionLevel,
        transitive: Boolean,
        diagnosticsReporter: DiagnosticReporter,
    ) {
        val moduleMetadata = parseModuleMetadata(context, level, diagnosticsReporter, true)
        this.moduleMetadata = moduleMetadata

        if (moduleMetadata == null) return

        if (context.settings.platforms.isEmpty()) {
            throw AmperDependencyResolutionException("Target platform is not specified.")
        } else if (context.settings.platforms.singleOrNull() == ResolutionPlatform.COMMON) {
            throw AmperDependencyResolutionException(
                "Dependency resolution can not be run for COMMON platform. " +
                        "Set of actual target platforms should be specified."
            )
        }

        val processedAsSpecialCase = processSpecialKmpLibraries(context, moduleMetadata, level, transitive, diagnosticsReporter)
        if (processedAsSpecialCase) {
            // Do nothing, dependency was already processed
        } else if (isBom) {
            val validVariants = resolveBomVariants(moduleMetadata, context.settings)
            if (validVariants.isEmpty()) {
                diagnosticsReporter.addMessage(RegularDependencyDeclaredAsBom(this.coordinates))
            } else {
                validVariants.also {
                    variants = it
                    if (it.withoutDocumentationAndMetadata.size > 1) {
                        diagnosticsReporter.addMessage(
                            MoreThanOneVariant.asMessage(
                                this,
                                extra = it.withoutDocumentationAndMetadata.joinToString { variant -> variant.name },
                            )
                        )
                    }
                }
                // Import platform/BOM dependency constraints
                validVariants
                    .withoutDocumentationAndMetadata
                    .let { variants ->
                        variants.flatMap {
                            it.dependencyConstraints
                        }.mapNotNull {
                            it.toMavenDependencyConstraint(context)
                        }.let {
                            dependencyConstraints = it
                        }
                    }

                // BOM declared in Gradle metadata as a dependency of type 'platform' can depend on other BOMs
                validVariants.flatMap {
                    // resolve transitive BOM dependencies even if isTransitive is set to false,
                    // because BOM sequence is an atomic thing that ia intended to be applied to the graph as a whole thing.
                    it.dependencies(context, level, diagnosticsReporter)
                    // `available-at` doesn't make sense for the BOM dependency, skip its processing
                }.map {
                    it.toMavenDependency(context, diagnosticsReporter)
                }.let {
                    children = it
                }
            }
        } else {
            if (context.settings.isSinglePlatformContext()) {
                val swiftPMMetadata = moduleMetadata.variants.firstOrNull { it.getAttributeValue(Usage) == Usage.SwiftPMDependenciesMetadata }
                if (swiftPMMetadata != null) {
                    swiftPMDependenciesMetadata = getDependencyFile(this, swiftPMMetadata.files.single(), false)
                }

                val platform =
                    if (context.settings.platforms == setOf(ResolutionPlatform.JVM, ResolutionPlatform.ANDROID))
                        // Even if the KMP library has a commonMain sourceSet resolvable in the jvm+android context,
                        // we should not use it because it could contain fewer symbols than jvm-specific variant
                        // which is still suitable for both platforms.
                        ResolutionPlatform.JVM
                    else
                        context.settings.platforms.single()

                val validVariants = resolveVariants(moduleMetadata, context.settings, platform)

                if (validVariants.withoutDocumentationAndMetadata.isEmpty()) {
                    reportVariantMismatchForLibrary(diagnosticsReporter, moduleMetadata, context.settings, setOf(platform))
                } else {
                    validVariants.also {
                        variants = it
                        if (it.withoutDocumentationAndMetadata.size > 1) {
                            diagnosticsReporter.addMessage(
                                MoreThanOneVariant.asMessage(
                                    this,
                                    extra = it.withoutDocumentationAndMetadata.joinToString { it.name },
                                )
                            )
                        }
                    }
                    // One platform case
                    validVariants
                        .withoutDocumentationAndMetadata
                        .let { variants ->
                            variants.flatMap {
                                val dependencies = if (transitive)
                                    it.dependencies(
                                        context,
                                        level,
                                        diagnosticsReporter,
                                    ) else emptyList()
                                dependencies + listOfNotNull(
                                    it.`available-at`?.takeIf { !it.shouldIgnoreDependency(context) }?.asDependency()
                                )
                            }.map {
                                it.toMavenDependency(context, diagnosticsReporter)
                            }.let {
                                children = it + listOfNotNull(variants.substitutedByKarDependency(context))
                            }

                            variants.flatMap {
                                it.dependencyConstraints
                            }.mapNotNull {
                                it.toMavenDependencyConstraint(context)
                            }.let {
                                dependencyConstraints = it + listOfNotNull(moduleMetadata.componentConstraint(context))
                            }
                        }

                    // KMP resources are taken from the very same graph, only the artifact is chosen differently.
                    // Dependencies declared by a resources-variant are deliberately ignored:
                    // they duplicate (or, for JS and Wasm, widen) the dependencies of the main variant.
                    kmpResourcesVariants = resolveVariants(moduleMetadata, context.settings, platform, isResource = true)
                }
            } else {
                // Multiplatform case
                dependencyConstraints = listOfNotNull(moduleMetadata.componentConstraint(context))

                val [kotlinMetadataVariant, kmpMetadataVariantFile] =
                    detectKotlinMetadataLibrary(
                        context,
                        ResolutionPlatform.COMMON,
                        moduleMetadata,
                        level,
                        diagnosticsReporter
                    ) ?: (null to null)

                if (kotlinMetadataVariant != null && kmpMetadataVariantFile != null) {
                    resolveKmpLibrary(
                        kmpMetadataVariantFile,
                        context,
                        moduleMetadata,
                        level,
                        transitive,
                        kotlinMetadataVariant,
                        diagnosticsReporter
                    )
                } else {
                    // source sets were not resolved, a corresponding error was reported
                }
            }
        }

        // We have used a module metadata file for resolving dependency, => lower severity of pom-related issues.
        if (pom.diagnosticsReporter.hasErrors()) {
            pom.diagnosticsReporter.suppress { suppressedMessages ->
                MetadataResolvedWithPomErrors(coordinates, suppressedMessages)
            }
        }

        ensureResolvedPaths()

        state = getTargetState(level, transitive)
    }

    /**
     * Reports each platform the library has no variant resolved for ([missingPlatforms]), depending on the reason:
     * - its variant is blocked by capabilities: [UnsupportedCapabilities];
     * - the library declares no platforms: [NoVariantForPlatform]
     *   (library's variants lack Kotlin platform type attribute [KotlinPlatformType] which is true for pure jvm libraries);
     * - the library declares some platforms, but not this one: [PlatformsAreNotSupported];
     * - the library declares the platform, but none of its variants can be used: [NoMatchingVariantForPlatform].
     */
    private fun reportVariantMismatchForLibrary(
        diagnosticsReporter: DiagnosticReporter,
        module: Module,
        settings: Settings,
        missingPlatforms: Set<ResolutionPlatform>,
    ) {
        val groupedByCategory = module.variants.groupBy { it.getAttributeValue(Category) }
        val libraryVariants = buildList {
            groupedByCategory[Category.Library]?.let { addAll(it) }
            // Old versions of Kotlin libraries might not have the proper category attribute set.
            groupedByCategory[null]?.let { addAll(it) }
        }
        if (libraryVariants.isEmpty() && groupedByCategory[Category.Platform] != null) {
            diagnosticsReporter.addMessage(BomDeclaredAsRegularDependency(this.coordinates))
            return
        }

        // Checked first: a variant without the Kotlin platform type (e.g., of a Java library) matches any platform,
        // it is not among the declared platforms, but might be blocked by capabilities
        val platformsBlockedByCapabilities = missingPlatforms.filter { platform ->
            findBlockingFilter(module, settings, platform) == VariantFilter.Capability
        }.toSet()
        if (platformsBlockedByCapabilities.isNotEmpty()) {
            diagnosticsReporter.addMessage(
                UnsupportedCapabilities.asMessage(this, platformsBlockedByCapabilities.joinToString { it.pretty })
            )
        }
        // The rest of the platforms are missing for other reasons
        val otherMissingPlatforms = missingPlatforms - platformsBlockedByCapabilities
        if (otherMissingPlatforms.isEmpty()) return

        // The platforms the library declares, whether their variants match the resolution or not
        val declaredPlatforms = buildSet {
            libraryVariants.mapNotNullTo(this) { variant -> getLeafPlatformFromVariant(variant) }
            // This check might be more sophisticated,
            // but for the time being we suppose that all JVM libraries can be used on Android
            if (ResolutionPlatform.JVM in this) {
                add(ResolutionPlatform.ANDROID)
            }
        }
        if (declaredPlatforms.isEmpty()) {
            // The library declares no platform known to the Kotlin Toolchain
            // (Kotlin platform type attribute [KotlinPlatformType] is missing)
            reportForPlatforms(diagnosticsReporter, NoVariantForPlatform, otherMissingPlatforms)
            return
        }

        val unsupportedMissingPlatforms = otherMissingPlatforms - declaredPlatforms
        if (unsupportedMissingPlatforms.isNotEmpty()) {
            diagnosticsReporter.addMessage(
                PlatformsAreNotSupported(
                    coordinates = coordinates,
                    requestedUnsupportedPlatforms = unsupportedMissingPlatforms,
                    supportedPlatforms = declaredPlatforms,
                    // Not reported for a transitive dependency for a shared fragment: the library is just left out of it (as KGP does)
                    reportTransitive = settings.isSinglePlatformContext(),
                )
            )
        }

        val supportedMissingPlatforms = otherMissingPlatforms intersect declaredPlatforms
        // The library declares these platforms, but none of their variants matches the resolution
        reportForPlatforms(diagnosticsReporter, NoMatchingVariantForPlatform, supportedMissingPlatforms)
    }

    private fun reportForPlatforms(
        diagnosticsReporter: DiagnosticReporter,
        diagnostic: SimpleDiagnosticDescriptor,
        platforms: Set<ResolutionPlatform>,
    ) {
        platforms.forEach {
            diagnosticsReporter.addMessage(diagnostic.asMessage(it.pretty, this))
        }
    }

    private fun getLeafPlatformFromVariant(variant: Variant): ResolutionPlatform? {
        val kotlinPlatform = variant.getAttributeValue(KotlinPlatformType) as? KotlinPlatformType.Known ?: return null
        return when (kotlinPlatform.platformType) {
            PlatformType.COMMON -> null
            PlatformType.JVM -> ResolutionPlatform.JVM
            PlatformType.ANDROID_JVM -> ResolutionPlatform.ANDROID
            PlatformType.JS -> ResolutionPlatform.JS
            PlatformType.WASM -> {
                val wasmTarget =
                    variant.getAttributeValue(KotlinWasmTarget) as? KotlinWasmTarget.Known ?: return null
                wasmTarget.platform
            }

            PlatformType.NATIVE -> {
                val nativeTarget =
                    variant.getAttributeValue(KotlinNativeTarget) as? KotlinNativeTarget.Known ?: return null
                nativeTarget.platform
            }
        }
    }

    fun getAutoAddedSourcesDependencyFile() =
        getDependencyFile(
            // Sources are published once for all classifiers, this is why 'moduleFile'.'nameWithoutExtension' is taken
            "${this.moduleFile.nameWithoutExtension}-sources",
            "jar",
            isDocumentation = true,
            isAutoAddedDocumentation = true
        )

    /**
     * Some pretty basic libraries that are used in a KMP world mimic for pure JVM libraries,
     * those cases should be processed in a custom way.
     *
     * If this method returns true, it means such a library was detected and processed
     * (library dependencies are registered to graph); no further processing by a usual way is needed.
     *
     * @return true, in case a Kmp library that needs special treatment was detected and processed, false - otherwise
     * @see isSpecialKmpLibrary
     */
    private suspend fun processSpecialKmpLibraries(
        context: Context,
        moduleMetadata: Module,
        level: ResolutionLevel,
        transitive: Boolean,
        diagnosticsReporter: DiagnosticReporter,
    ): Boolean {
        if (isSpecialKmpLibrary()) {
            moduleMetadata
                .variants
                .let {
                    if (transitive) {
                        it.flatMap {
                            it.dependencies(context, level, diagnosticsReporter)
                        }.map {
                            it.toMavenDependency(context, diagnosticsReporter)
                        }.let {
                            children = it
                        }
                    }

                    it.flatMap {
                        it.dependencyConstraints
                    }.mapNotNull {
                        it.toMavenDependencyConstraint(context)
                    }.let {
                        dependencyConstraints = it
                    }
                }
            return true
        }

        return false
    }

    private fun Dependency.toMavenDependencyConstraint(context: Context): MavenDependencyConstraintImpl? {
        return version?.let { context.createOrReuseDependencyConstraint(group, module, it) }
    }

    private fun Dependency.toMavenDependency(
        context: Context,
        reportError: (reason: String) -> Unit = {},
    ): MavenDependencyImpl {
        val coordinates = toMavenCoordinates(reportError)
        return context.createOrReuseDependency(coordinates, isBom())
    }

    private fun Dependency.toMavenCoordinates(
        reportError: (reason: String) -> Unit = {},
    ): MavenCoordinates {
        val resolvedVersion = resolveVersion(reportError)
        val classifier = thirdPartyCompatibility?.artifactSelector?.classifier
        val extension = thirdPartyCompatibility?.artifactSelector?.extension
        return mavenCoordinatesTrimmed(
            groupId = group, artifactId = module, version = resolvedVersion, classifier = classifier, packagingType = extension)
    }

    private fun Dependency.toMavenDependency(
        context: Context,
        diagnosticsReporter: DiagnosticReporter,
    ): MavenDependencyImpl {
        val dependency = this
        return toMavenDependency(context) { reason ->
            val coordinates = this@MavenDependencyImpl.coordinates
            val dependency = "${dependency.group}:${dependency.module}"
            diagnosticsReporter.addMessage(
                UnableToDetermineDependencyVersion.asMessage(
                    coordinates,
                    dependency,
                    reason,
                )
            )
        }
    }

    private suspend fun Variant.bomDependencyConstraints(
        context: Context,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter,
    ): List<MavenDependencyConstraintImpl> =
        dependencies.mapNotNull {
            if (!it.isBom()) {
                null
            } else {
                withResolvedVersion(it)
                    .takeIf { it.version != null }
                    ?.toMavenDependency(context, diagnosticsReporter)
                    ?.let {
                        it.resolveChildren(context, level, true)
                        it.dependencyConstraints
                    }
            }
        }.flatten().takeIf { it.isNotEmpty() }
        // try to resolve constraints from '.pom' - descriptor
            ?: pomText?.let { resolveDependenciesConstraintsUsingPom(it, context, level, diagnosticsReporter) }
            ?: emptyList()

    private suspend fun Variant.dependencies(
        context: Context,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter
    ): List<Dependency> =
        dependencies.filterNot { shouldIgnoreDependency(it.group, it.module, context) }.map {
            withResolvedVersion(it) { bomDependencyConstraints(context, level, diagnosticsReporter) }
        }

    /**
     * Resolve a dependency version.
     *
     * Usually it is defined right on a dependency declaration, and in this case, we just return the dependency as is.
     * If it is not defined on a dependency, then we try to resolve it via dependency constraints
     * declared for current node metadata.
     * If a version is still not resolved (neither directly nor via constraints),
     * then BOM dependencies are resolved, and the version is taken from them (if any).
     *
     * BOM dependencies are lazily resolved at this stage if a version can't be resolved via current node metadata only.
     */
    private suspend fun Variant.withResolvedVersion(
        dep: Dependency,
        bomDependencyConstraints: suspend () -> List<MavenDependencyConstraintImpl> = { emptyList() }
    ): Dependency =
        if (dep.version != null) {
            dep
        } else {
            val versionFromConstraint = dependencyConstraints
                .firstOrNull { dep.module == it.module && dep.group == it.group && it.version != null }
                ?.version
                ?: bomDependencyConstraints()
                    .firstOrNull { dep.module == it.module && dep.group == it.group }
                    ?.version
            if (versionFromConstraint != null) {
                dep.copy(version = versionFromConstraint)
            } else {
                dep
            }
        }

    private fun Dependency.resolveVersion(reportError: (reason: String) -> Unit): String? {
        return if (version == null) {
            // An empty version of transitive dependency might be resolved from some BOM file from the dependency graph
            null
        } else {
            val resolvedVersion = version!!.resolve()
            if (resolvedVersion == null) {
                reportError(DependencyResolutionBundle.message("version.attributes.not.defined"))
                return null
            }
            resolvedVersion
        }
    }

    private suspend fun parseModuleMetadata(
        context: Context,
        level: ResolutionLevel,
        diagnosticReporter: DiagnosticReporter,
        skipIsDownloadedCheck: Boolean = false,
    ): Module? {
        if (skipIsDownloadedCheck || moduleFile.isDownloadedOrDownload(level, context, diagnosticReporter)) {
            try {
                return computeIfAbsentInResolutionCache(context, "parsedMetadata") {
                    moduleFile.readText().parseMetadata().withHexHashesOnly()
                }?.takeIf { validateVariantFiles(it, diagnosticReporter) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = UnableToParseMetadata.asMessage(
                    moduleFile,
                    extra = DependencyResolutionBundle.message("extra.exception", e),
                    exception = e,
                )
                logger.warn(message.message, e)
                diagnosticReporter.addMessage(message)
            }
        } else {
            diagnosticReporter.addMessage(
                ModuleFileNotDownloaded.asMessage(
                    this,
                    extra = DependencyResolutionBundle.message(
                        "extra.repositories",
                        context.settings.repositoryUrls.joinToString()
                    ),
                    overrideSeverity = Severity.WARNING.takeIf { level != ResolutionLevel.NETWORK },
                )
            )
        }
        return null
    }

    private  inline fun <reified T: Any> Context.retrieveCachedEntry(key: String): T? = resolutionCache[Key<T>(key)]

    internal suspend inline fun <reified T: Any> MavenDependencyImpl.computeIfAbsentInResolutionCache(
        context: Context,
        keyName: String,
        crossinline block: suspend () -> T?
    ): T? {
        contract {
            callsInPlace(block, InvocationKind.AT_MOST_ONCE)
//             returnsResultOf(block)
        }
        val keyScope = "$coordinates:$isBom"
        val scopedKey = "$keyScope:keyName=$keyName"

        return context.retrieveCachedEntry(scopedKey)
            ?: run {
                val mutex = context.resolutionCache.computeIfAbsent(Key<Mutex>(scopedKey)) { Mutex() }
                mutex.withLock {
                    context.retrieveCachedEntry(scopedKey)
                        ?: block()
                            ?.also { context.resolutionCache[Key<T>(scopedKey)] = it }
                }
            }
    }

    private suspend fun detectKotlinMetadataLibrary(
        context: Context,
        platform: ResolutionPlatform,
        moduleMetadata: Module,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter,
    ): Pair<Variant, DependencyFileImpl>? {
        val kotlinMetadataVariant =
            getKotlinMetadataVariant(moduleMetadata.variants, platform, diagnosticsReporter)
                ?: return null  // the children list is empty in case kmp common variant is not resolved
        val kotlinMetadataFile = getKotlinMetadataFile(kotlinMetadataVariant, diagnosticsReporter)
            ?: return null  // the children list is empty if kmp common variant file is not resolved

        val kmpMetadataDependencyFile = getDependencyFile(this, kotlinMetadataFile)

        return (kotlinMetadataVariant to kmpMetadataDependencyFile).takeIf {
            it.second.isDownloadedOrDownload(
                level,
                context,
                it.second.diagnosticsReporter
            )
        }
            ?: run {
                diagnosticsReporter.addMessage(
                    KotlinMetadataMissing.asMessage(
                        kmpMetadataDependencyFile.fileName,
                        this,
                        overrideSeverity = Severity.WARNING.takeIf { level != ResolutionLevel.NETWORK },
                        childMessages = kmpMetadataDependencyFile.diagnosticsReporter.getMessages(),
                    )
                )
                null
            }
    }

    private suspend fun resolveKmpLibrary(
        kmpMetadataVariantFile: DependencyFileImpl,
        context: Context,
        moduleMetadata: Module,
        level: ResolutionLevel,
        transitive: Boolean,
        kotlinMetadataVariant: Variant,
        diagnosticsReporter: DiagnosticReporter
    ) {
        val allMetadataArchive = kmpMetadataVariantFile.getOrResolvePath()
            ?.let { kmpMetadataFilePath ->
                kotlinMetadataVariant.allMetadataArchive(kmpMetadataFilePath)
            } ?: run {
                diagnosticsReporter.addMessage(KotlinProjectStructureMetadataMissing.asMessage(kmpMetadataVariantFile.fileName))
                return
            }

        val kotlinProjectStructureMetadata: KotlinProjectStructureMetadata =
            computeIfAbsentInResolutionCache(context, "kotlinProjectStructureMetadata") {
                readJarEntry(
                    allMetadataArchive.path,
                    if (allMetadataArchive.isKotlinArchive) KotlinArchiveLayout.PROJECT_STRUCTURE_METADATA_PATH
                    else "META-INF/kotlin-project-structure-metadata.json",
                )?.parseKmpLibraryMetadata()
            } ?: run {
                diagnosticsReporter.addMessage(KotlinProjectStructureMetadataMissing.asMessage(kmpMetadataVariantFile.fileName))
                return
            }

        // Resolving all leaf platform variants
        val resolvedVariants = context.settings.platforms.associateWith {
            resolveVariants(moduleMetadata, context.settings, it).withoutDocumentationAndMetadata
        }
        val platformsWithoutVariants = resolvedVariants.filterValues { it.isEmpty() }
        if (platformsWithoutVariants.isNotEmpty()) {
            reportVariantMismatchForLibrary(diagnosticsReporter, moduleMetadata, context.settings, platformsWithoutVariants.keys)
            // The library is not visible in the source set shared between the platforms, some of which it doesn't support
            // (as in KGP): it contributes neither files nor dependencies.
            return
        }

        val allPsmVariants = kotlinProjectStructureMetadata.projectStructure.variants.associateBy { it.name }

        // Mapping leaf platforms to visible sourceSets:
        //  - variants declared in Gradle metadata, but missing in PSM are ignored,
        //  - variants in PSM declaring empty list of visible "sourceSets" are ignored (those declarations make no sense)
        val resolvedPlatformSourceSets = resolvedVariants.mapValues {
            // join together visible source sets from multiple variants of the same platform
            it.value
                .mapNotNull { gradleVariant ->
                    allPsmVariants[gradleVariant.name]
                        ?: allPsmVariants[gradleVariant.name.removeSuffix(PUBLISHED_SUFFIX)]
                }.flatMap { it.sourceSet }.toSet()
        }

        val allSourceSets = kotlinProjectStructureMetadata.projectStructure.sourceSets.associateBy { it.name }

        // Selecting source sets visible for all target platforms (intersection).
        val sourceSetsIntersection = resolvedPlatformSourceSets.values
            .filter { it.isNotEmpty() }
            .let {
                if (it.isEmpty()) emptySet() else it.reduce { l1, l2 -> l1.intersect(l2) }
            }
            .filter { it in allSourceSets }.toSet()


        val allMatchingSourceSetNames = buildList {
            addAll(sourceSetsIntersection.sortFromMostSpecificSourceSet(allSourceSets))
            resolveCinteropSourceSet(sourceSetsIntersection, kotlinProjectStructureMetadata)?.let {
                // The cinterop metadata directory is not a source set and thus has no place in the 'dependsOn' hierarchy,
                // it is kept at the end of the list.
                add(it)
            }
        }

        // Transforming it right here, since it doesn't require network access in most cases.
        sourceSetsFiles = coroutineScope {
            allMatchingSourceSetNames
                .map {
                    async(Dispatchers.IO) {
                        toDependencyFile(
                            sourceSetName = it,
                            kmpMetadataVariantFile,
                            allMetadataArchive,
                            moduleMetadata,
                            kotlinProjectStructureMetadata,
                            context,
                            level,
                            diagnosticsReporter
                        )
                    }
                }
        }.awaitAll()
            .mapNotNull { it }
            .flatten()

        if (transitive) {
            // Find source sets dependencies
            children = kotlinProjectStructureMetadata.projectStructure.sourceSets
                .filter { it.name in sourceSetsIntersection }
                .flatMap { it.moduleDependency }
                .toSet()
                .mapNotNull { rawDep ->
                    val parts = rawDep.split(":")
                    if (parts.size != 2) {
                        diagnosticsReporter.addMessage(UnexpectedDependencyFormat.asMessage(this, rawDep))
                        null
                    } else {
                        val dependencyGroup = parts[0]
                        val dependencyModule = parts[1]
                        kotlinMetadataVariant.dependencies(context, level, diagnosticsReporter)
                            .filterNot { shouldIgnoreDependency(it.group, it.module, context) }
                            .firstOrNull { it.group == dependencyGroup && it.module == dependencyModule }
                            ?.toMavenDependency(context) { reason ->
                                diagnosticsReporter.addMessage(
                                    UnableToDetermineDependencyVersionForKotlinLibrary.asMessage(
                                        this,
                                        rawDep,
                                        reason,
                                    )
                                )
                            }
                    }
                }
            // todo (AB) : take kotlinMetadataVariant.dependencyConstraints into account as well? What subset on constraints should be taken into account?
        }

        // Add KMP sources
        val sourcesDependencyFile =
            getKotlinMetadataSourcesVariant(moduleMetadata.variants, ResolutionPlatform.COMMON)
                ?.let { getKotlinMetadataFile(it, diagnosticsReporter) }
                ?.let { getDependencyFile(this, it, isDocumentation = true) }
                ?: getAutoAddedSourcesDependencyFile()

        sourceSetsFiles = sourceSetsFiles.toMutableList() + listOf(sourcesDependencyFile)
    }

    /**
     * Orders the given sourceSet names from the most specific source sets to the most general ones,
     * so that the root source set (`commonMain` normally) comes last.
     *
     * Specificity is defined by the position of a source set in the `dependsOn` hierarchy: the longer the chain of
     * `dependsOn` edges leading from a source set to a root one, the more specific this source set is.
     * Source sets that are equally specific are ordered by name so that the result is deterministic.
     */
    private fun Collection<String>.sortFromMostSpecificSourceSet(
        psmSourceSets: Map<String, SourceSet>,
    ): List<String> {
        if (size < 2) return toList()

        val depths = mutableMapOf<String, Int>()

        fun depth(sourceSetName: String): Int = depths[sourceSetName] ?: run {
            // the temporary 0 guards against infinite recursion in case of a cycle in a malformed metadata
            depths[sourceSetName] = 0
            // source sets missing in the metadata are treated as root ones
            (psmSourceSets[sourceSetName]?.dependsOn?.maxOfOrNull { depth(it) + 1 } ?: 0)
                .also { depths[sourceSetName] = it }
        }

        return sortedWith(compareByDescending<String> { depth(it) }.thenBy { it })
    }

    /**
     * Cinterop source set is packaged differently from the regular sourceSets.
     * Each cinterop sourceSet has all available APIs.
     * For instance, macosSourceSet would have not only macOS-related API, but also apple, native and common ones.
     *
     * This way we have to select a single cinterop sourceSet - the most specific one matching target platforms.
     *
     * The code is inspired by the similar code from KGP plugin:
     * https://jetbrains.team/p/kt/repositories/kotlin/files/e8edf53610f82ecabfc2f8ae7aea8dc6f68409f2/libraries/tools/kotlin-gradle-plugin/src/common/kotlin/org/jetbrains/kotlin/gradle/targets/native/internal/CInteropMetadataDependencyClasspath.kt?tab=source&line=66&lines-count=1
     */
    private fun resolveCinteropSourceSet(
        sourceSetNames: Set<String>,
        kotlinProjectStructureMetadata: KotlinProjectStructureMetadata,
    ): String? {
        val sourceSetsWithCinterop = kotlinProjectStructureMetadata.projectStructure.sourceSets
            .filter { it.name in sourceSetNames && it.sourceSetCInteropMetadataDirectory != null }

        // All dependencies of given sourceSets
        val dependsOnSourceSets = sourceSetsWithCinterop
            .flatMap { it.dependsOn }
            .toSet()

        // Choose a sourceSet that nobody depends on from the list of matching sourceSets with cinterop,
        // such a source set contains the reachest API surface available for target platforms.
        val bottomSourceSets = sourceSetsWithCinterop.filter { it.name !in dependsOnSourceSets }.toSet()

        // Select the source set participating in the least number of variants (the most special one)
        val cinteropSourceSet = bottomSourceSets.minByOrNull { sourceSet ->
            kotlinProjectStructureMetadata.projectStructure.variants.count {
                sourceSet.name in it.sourceSet
            }
        }

        return cinteropSourceSet?.sourceSetCInteropMetadataDirectory
    }

    private fun getKotlinMetadataFile(kotlinMetadataVariant: Variant, diagnosticReporter: DiagnosticReporter) =
        kotlinMetadataVariant.files.singleOrNull()
            ?: run {
                diagnosticReporter.addMessage(KotlinMetadataNotResolved.asMessage(this))
                null
            }

    private fun getKotlinMetadataVariant(
        validVariants: List<Variant>,
        platform: ResolutionPlatform,
        diagnosticReporter: DiagnosticReporter,
    ): Variant? {
        if (this.isKotlinTestAnnotationsCommon()) return null

        val metadataVariant = validVariants.firstOrNull { it.isKotlinMetadata(platform) }
        if (metadataVariant == null) {
            diagnosticReporter.addMessage(DependencyIsNotMultiplatform.asMessage(this))
        }

        return metadataVariant
    }

    private fun getKotlinMetadataSourcesVariant(
        validVariants: List<Variant>,
        platform: ResolutionPlatform,
    ): Variant? {
        if (this.isKotlinTestAnnotationsCommon()) return null
        return validVariants.firstOrNull { it.isKotlinMetadataSources(platform) }
    }

    // todo (AB) : All this logic might be wrapped into ExecuteOnChange
    // todo (AB) : in order to skip metadata resolution in case targetFile exists already
    private suspend fun toDependencyFile(
        sourceSetName: String,
        kmpLibraryFile: DependencyFileImpl,
        sourceSetsArchive: SourceSetsArchive,
        moduleMetadata: Module,
        kotlinProjectStructureMetadata: KotlinProjectStructureMetadata? = null, // is empty for sources only
        context: Context,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter,
    ): List<DependencyFileImpl>? {
        if (!sourceSetName.isValidPathSegment()) {
            diagnosticsReporter.addMessage(InvalidValueInMetadata.asMessage(kmpLibraryFile.fileName, "source set name", sourceSetName))
            return null
        }
        val group = kmpLibraryFile.dependency.group
        val module = kmpLibraryFile.dependency.module
        val version = kmpLibraryFile.dependency.version
        // kmpLibraryFile hash
        val sha1 = context.debugSpanBuilder("toDependencyFile -> getExpectedHash")
            .setAttribute("fileName", kmpLibraryFile.fileName)
            .use {
                kmpLibraryFile.getExpectedHash(getSha1Algorithm())
            }
            ?: kmpLibraryFile.getOrResolvePath()?.let { path ->
                context.debugSpanBuilder("toDependencyFile -> computeHash")
                    .setAttribute("fileName", kmpLibraryFile.fileName)
                    .use {
                        computeHash(path, getSha1Algorithm()).hash
                    }
            }
            ?: run {
                diagnosticsReporter.addMessage(
                    KotlinMetadataHashNotResolved.asMessage(
                        kmpLibraryFile.dependency,
                        overrideSeverity = Severity.INFO.takeIf { level != ResolutionLevel.NETWORK },
                    )
                )
                return null
            }
        val kmpLibraryWithSourceSet = context.debugSpanBuilder("resolveKmpLibraryWithSourceSet")
            .use {
                kmpLibraryFile.dependency.computeIfAbsentInResolutionCache(
                    context,
                    "kmp:$sourceSetName:$level:${kotlinProjectStructureMetadata == null}:${kmpLibraryFile.fileName}"
                ) {
                    resolveKmpLibraryWithSourceSet(
                        sourceSetName,
                        sourceSetsArchive,
                        context,
                        kotlinProjectStructureMetadata,
                        moduleMetadata,
                        level,
                        diagnosticsReporter
                    )
                }?: run {
                    logger.debug("Source set $sourceSetName for Kotlin Multiplatform library ${kmpLibraryFile.fileName} is not found")
                    return@use null
                }
            } ?: return null

        val isSources = kmpLibraryFile.hasSourcesFilename()
        val sourcesSuffix = if (isSources) "-sources" else ""

        val targetDirectory = kmpLibraryFile.dependency.settings.fileCache.amperCache
            .resolve("kotlin/kotlinTransformedMetadataLibraries/")
            .resolve(group)
            .resolve(module)
            .resolve(version.orUnspecified())
            .resolve(sha1)

        val sourceSetFile = if (!sourceSetName.endsWith("-cinterop")) {
            // todo (AB) : Add test for downloading of KMP library sources of SNAPSHOT version
            // todo (AB) : (before the change such sources were incorrectly represented with regular DependencyFile)
            // regular sourceSet
            listOf(
                repackageSourceSet(
                    kmpLibraryFile,
                    sourceSetName,
                    kotlinProjectStructureMetadata,
                    moduleMetadata,
                    context,
                    kmpLibraryWithSourceSet,
                    targetDirectory,
                    "$module-$sourceSetName-$version$sourcesSuffix",
                    diagnosticsReporter,
                    pathInKmpLibrary = sourceSetsArchive.sourceSetEntry(sourceSetName),
                )
            )
        } else {
            // todo (AB) : Check how it works with cinterop sources.
            // cinterop sourceSet
            val cinteropDirectoryName = "${kmpLibraryFile.dependency.module}-$sourceSetName$sourcesSuffix"
            val topLevelDirectories = getNestedDirectories(kmpLibraryWithSourceSet, Path(sourceSetsArchive.sourceSetEntry(sourceSetName)))
            topLevelDirectories.firstOrNull { !it.isValidPathSegment() }
                ?.also {
                    diagnosticsReporter.addMessage(InvalidValueInMetadata.asMessage(kmpLibraryFile.fileName, "cinterop directory", it))
                    return null
                }

            topLevelDirectories.map { cinteropName ->
                repackageSourceSet(
                    kmpLibraryFile,
                    sourceSetName,
                    kotlinProjectStructureMetadata,
                    moduleMetadata,
                    context,
                    kmpLibraryWithSourceSet,
                    targetDirectory.resolve(cinteropDirectoryName),
                    "$cinteropName$sourcesSuffix",
                    diagnosticsReporter,
                    pathInKmpLibrary = sourceSetsArchive.sourceSetEntry("$sourceSetName/$cinteropName"),
                )
            }
        }
        return sourceSetFile
    }

    /**
     * The archive holding the metadata of the source sets of a KMP library, see [SourceSetsArchive]:
     * - it is a regular all-metadata jar in case of non-KAR publication,
     * - or, for a Kotlin Archive publication, it is an archive containing the content
     *   of  'metadata' subfolder of the kar archive (see [KotlinArchiveExtraction.decompressedArchive]).
     */
    private suspend fun Variant.allMetadataArchive(kmpMetadataFilePath: Path): SourceSetsArchive {
        return if (isKotlinArchive()) {
            // KAR archive contains top-level folder 'metadata' with all library metadata.
            SourceSetsArchive(
                KotlinArchiveExtraction.decompressedArchive(kmpMetadataFilePath),
                "${KotlinArchiveLayout.METADATA_DIRECTORY}/",
                true
            )
        } else {
            // Non-KAR plain jar with metadata on top level.
            SourceSetsArchive(kmpMetadataFilePath, "", false)
        }
    }

    private suspend fun repackageSourceSet(
        kmpLibraryFile: DependencyFileImpl,
        sourceSetName: String,
        kotlinProjectStructureMetadata: KotlinProjectStructureMetadata?,
        moduleMetadata: Module,
        context: Context,
        kmpLibraryWithSourceSet: Path,
        targetDirectory: Path,
        targetFileNameWithoutExtension: String,
        diagnosticsReporter: DiagnosticReporter,
        pathInKmpLibrary: String = sourceSetName,
    ): DependencyFileImpl {
        val isSources = kmpLibraryFile.hasSourcesFilename()
        val extension = if (isSources) "jar" else "klib"

        val sourceSetFile = kmpLibraryFile.dependency.getDependencyFile(
            targetFileNameWithoutExtension,
            extension,
            isDocumentation = isSources
        )
        sourceSetFile.settings[KmpSourceSetName] = sourceSetName
        if (kotlinProjectStructureMetadata != null) {
            sourceSetFile.settings[KmpPlatforms] = retrievePlatforms(
                kotlinProjectStructureMetadata,
                moduleMetadata,
                sourceSetName,
            )
        }

        val targetFileName = "$targetFileNameWithoutExtension.$extension"
        val targetPath = targetDirectory.resolve(targetFileName)

        context.debugSpanBuilder("produceFileWithDoubleLockAndHash").use {
            produceFileWithDoubleLockAndHash(
                target = targetPath,
                tempDir = { sourceSetFile.getTempDir() },
            ) { _, fileChannel ->
                try {
                    copyJarEntryDirToJar(fileChannel, pathInKmpLibrary, kmpLibraryWithSourceSet)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = FailedRepackagingKMPLibrary.asMessage(
                        kmpLibraryWithSourceSet.name,
                        extra = DependencyResolutionBundle.message("extra.exception", e),
                        exception = e,
                        preventCaching = true,
                    )
                    logger.warn(message.message, e)
                    diagnosticsReporter.addMessage(message)
                    false
                }
            }
        }

        sourceSetFile.onFileDownloaded(targetPath)
        return sourceSetFile
    }

    /**
     * Retrieves all platforms supported by the given [sourceSetName] in the dependency.
     */
    private fun retrievePlatforms(
        kotlinProjectStructureMetadata: KotlinProjectStructureMetadata,
        moduleMetadata: Module,
        sourceSetName: String,
    ): Set<ResolutionPlatform> {
        val sourceSetVariants = kotlinProjectStructureMetadata.projectStructure
            .variants
            .filter { sourceSetName in it.sourceSet }
            .map { it.name }
        return moduleMetadata.variants
            .filter { it.name.removeSuffix(PUBLISHED_SUFFIX) in sourceSetVariants }
            .mapNotNull { getLeafPlatformFromVariant(it) }
            .toSet()
    }

    /**
     * This method returns a Kotlin metadata library that contains a given sourceSet.
     *
     * Usually, a Kotlin metadata library contains both:
     * - sourceSets' descriptor: META-INF/kotlin-project-structure-metadata.json
     * - and sourceSets itself
     *
     * And in that case,
     * a path of the given [sourceSetsArchive] (representing the Kotlin metadata library) is simply returned.
     *
     * But iOS sourceSet might be missing (for historical reasons);
     * in that case, sourceSets are stored in platform-specific kotlin metadata variants.
     * This method resolves such a platform-specific library and returns its path.
     *
     *  For example, let's consider a library
     *  org.jetbrains.compose.ui:ui-uikit:1.6.10
     *
     *  Its kotlin metadata variant defines sourceSet 'uikitMain', but it doesn't include sourceSet itself.
     *  (https://maven.pkg.jetbrains.space/public/p/compose/dev/org/jetbrains/compose/ui/ui-uikit/1.6.10/ui-uikit-1.6.10.jar),
     *
     *  Instead, sourceSet 'uikitMain' is included in the kotlin metadata variant of
     *  Each platform-specific dependency of the ui-uikit common library
     *  (for instance, in org.jetbrains.compose.ui:ui-uikit-uikitarm64:1.6.10)
     *  (https://maven.pkg.jetbrains.space/public/p/compose/dev/org/jetbrains/compose/ui/ui-uikit-uikitarm64/1.6.10/ui-uikit-uikitarm64-1.6.10-metadata.jar)
     */
    private suspend fun resolveKmpLibraryWithSourceSet(
        sourceSetName: String,
        sourceSetsArchive: SourceSetsArchive,
        context: Context,
        kotlinProjectStructureMetadata: KotlinProjectStructureMetadata?,
        moduleMetadata: Module,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter,
    ) = if (hasJarEntry(sourceSetsArchive.path, sourceSetsArchive.sourceSetEntry(sourceSetName))) {
        sourceSetsArchive.path
    } else if (kotlinProjectStructureMetadata == null
        // Kotlin Toolchain doesn't support native leaf platform metadata files.
        // All existing source sets are packed in the all-metadata JAR.
        // If sourceSet is not found there, then it is empty.
        || moduleMetadata.createdBy?.kotlinToolchain != null
        // A Kotlin Archive always has all source sets as well:
        // if the source set isn't in `metadata/`, it is empty.
        || sourceSetsArchive.isKotlinArchive)
    {
        null
    } else {
        val contextApplePlatforms = allApplePlatforms.intersect(context.settings.platforms)
        if (contextApplePlatforms.isNotEmpty()) {
            // 1. Find names of all variants that declare this sourceSet
            val variantsWithSourceSet = kotlinProjectStructureMetadata.projectStructure.variants
                .filter { it.sourceSet.contains(sourceSetName.removeSuffix("-cinterop")) }
                .map { it.name }

            // 2. Find Apple variants for actual Apple platforms
            val appleVariants = contextApplePlatforms.flatMap { platform ->
                resolveVariants(moduleMetadata, context.settings, platform)
                    .withoutDocumentationAndMetadata
                    .map { it to platform }
            }

            appleVariants.firstOrNull {
                // 3. Filter the first variant that declares sourceSet
                it.first.name.removeSuffix(PUBLISHED_SUFFIX) in variantsWithSourceSet
            }?.let {
                val platform = it.second
                // 4. Try to download artifact from that variant and resolve dependency from that
                it.first
                    .`available-at`
                    ?.asDependency()
                    ?.toMavenDependency(context, diagnosticsReporter)
                    ?.takeIf { it.validateCoordinates(diagnosticsReporter) }
                    ?.let { dependency ->
                        val depModuleMetadata = dependency.parseModuleMetadata(context, level, diagnosticsReporter)
                        depModuleMetadata?.let {
                            dependency.detectKotlinMetadataLibrary(
                                context,
                                platform,
                                depModuleMetadata,
                                level,
                                diagnosticsReporter
                            )
                        }
                    }?.let {
                        it.second.getOrResolvePath()?.takeIf { hasJarEntry(it, sourceSetName) }
                    }
            }
        } else null
    }

    private fun resolveVariants(
        module: Module,
        settings: Settings,
        platform: ResolutionPlatform,
        isResource: Boolean = false,
        excludedFilter: VariantFilter? = null,
    ): List<Variant> {
        val validVariants = VariantFilter.entries
            .fold(module.variants) { variants, filter ->
                if (filter != excludedFilter) variants.applyFilter(filter, settings, platform, isResource) else variants
            }
            .filterMultipleVariantsByUnusedAttributes()
            .filterWellKnowSpecialLibraries(this.group, this.module)
            .let {
                // If there are duplicates still.
                // We try to choose the best match by well-known attributes (not checked before)
                // that have a kind of "preferred" value.
                // This is intended to be the last step of variants' resolution
                it.filterMultipleVariantsByAttributePreferredValue()
            }

        return validVariants
    }

    private fun List<Variant>.applyFilter(
        filter: VariantFilter,
        settings: Settings,
        platform: ResolutionPlatform,
        isResource: Boolean,
    ): List<Variant> = when (filter) {
        VariantFilter.Capability -> filter { capabilityMatches(it) }
        VariantFilter.NativeTarget -> filter { nativeTargetMatches(it, platform) }
        VariantFilter.WasmJsTarget -> filter { wasmJsTargetMatches(it, platform) }
        VariantFilter.Category -> filter { categoryMatches(it) }
        VariantFilter.PlatformType -> filterWithFallbackPlatform(platform)
        VariantFilter.JvmEnvironment -> filterWithFallbackJvmEnvironment(platform)
        VariantFilter.Scope -> if (isResource) filterKmpResources(platform) else filterWithFallbackScope(settings.scope)
    }

    /**
     * Finds the filter of the variant resolution that alone prevents selecting any variant for the given [platform].
     * Filters are checked in the order of their declaration in [VariantFilter].
     *
     * @return null if no variant is selected even with any single filter excluded
     */
    private fun findBlockingFilter(module: Module, settings: Settings, platform: ResolutionPlatform): VariantFilter? =
        VariantFilter.entries.firstOrNull { filter ->
            resolveVariants(module, settings, platform, excludedFilter = filter)
                .withoutDocumentationAndMetadata
                .isNotEmpty()
        }

    private fun resolveBomVariants(
        module: Module,
        settings: Settings,
    ): List<Variant> = module.variants
        .filter { categoryMatches(it) }
        .filterWithFallbackScope(settings.scope)

    /**
     * KMP resources are published as a separate variant with a dedicated usage that is not related to a scope,
     * thus there is nothing to fall back to: a module that publishes no resources has no such variant at all,
     * the same holds for a module built for a platform that packs resources into its main artifact.
     *
     * An empty result means "there are no KMP resources"; it is not a resolution failure.
     */
    private fun List<Variant>.filterKmpResources(platform: ResolutionPlatform): List<Variant> =
        Usage.kmpResourcesUsage(platform)
            ?.let { usage -> filter { it.getAttributeValue(Usage) == usage } }
            ?: emptyList()

    private fun Variant.isOneOfExceptions() = isKotlinException() || isGuavaException() || isHibernateException()

    private fun Variant.isKotlinException() =
        isKotlinTestJunit() && capabilities.sortedBy { it.name } == listOf(
            Capability(group, "kotlin-test-framework-impl", version.orUnspecified()),
            toCapability()
        )

    // Skip metadata un-packaging for kotlin-test annotations.
    private fun isKotlinTestJunit() =
        group == "org.jetbrains.kotlin" && (module in setOf("kotlin-test-junit", "kotlin-test-junit5"))

    private fun isKotlinTestAnnotationsCommon() =
        group == "org.jetbrains.kotlin" && module == "kotlin-test-annotations-common"

    private fun isKotlinStdlibCommon() =
        group == "org.jetbrains.kotlin" && module == "kotlin-stdlib-common"

    private fun isKotlinStdlib() =
        group == "org.jetbrains.kotlin" && module == "kotlin-stdlib"

    private fun Variant.isGuavaException() =
        isGuava()
                && capabilities.contains(toCapability())
                && capabilities.contains(
            Capability(
                "com.google.collections",
                "google-collections",
                version.orUnspecified()
            )
        )

    private fun isGuava() = group == "com.google.guava" && module == "guava"

    /**
     * Hibernate ORM was published under the group `org.hibernate` until version 6, and under `org.hibernate.orm`
     * since then. To keep capability-based conflict detection working against the old coordinates, its variants
     * declare the legacy `org.hibernate:<module>` capability in addition to the current `org.hibernate.orm:<module>`
     * one.
     * This is a same-library rename that could in general produce a real capability conflict.
     * Being ignored, it could lead to adding classes from both old and new libraries on the classpath
     * in case the dependency graph includes both libraries (since those are not aligned by version automatically).
     * But in the case of Hibernate, the migration was done smoothly and transparently.
     * This is why a new version of a Hibernate library declaring capabilities
     * could be added to the dependency graph without any issues.
     *
     * How it works:
     * A new version of the library published to group `org.hibernate.orm` not only declares capabilities
     * but also declares dependency on `hibernate-platform` (BOM)
     * that among others defines a constraint for the OLD library as well.
     *
     * "dependencyConstraints": [
     *    ...
     *    {
     *     "group": "org.hibernate",
     *     "module": "hibernate-core",
     *     "version": {
     *       "requires": "7.4.1.Final"
     *      }
     *    },
     * ]
     *
     * This way any OLD library met in the graph is automatically aligned with the version of the new library.
     * And, as a final piece of the puzzle, the old Hibernate library with group `org.hibernate` is kept publishing
     * with its new version as well.
     * But only pom.xml is published, and it is empty.
     * A single purpose of this stub pom is to serve as a relocation marker
     * and as a stub for dependency resolution. After the conflict is solved and a new version of old `org.hibernate` library
     * is resolved, the empty pom.xml comes into play and makes the resolution process happy.
     *
     * Note: Without this exception, [capabilityMatches] would reject the `apiElements`/`runtimeElements` variants (which
     * declare both capabilities) and keep only the capability-less `sources`/`javadoc` variants, silently dropping
     * the main jar related to the new Hibernate library from the classpath.
     */
    private fun Variant.isHibernateException() =
        isHibernate()
                && capabilities.contains(toCapability())
                && capabilities.contains(Capability("org.hibernate", module, version.orUnspecified()))

    /**
     * By default, a KAR-based variant declares two capabilities:
     * - the root coordinates capability,
     * - and the platform-specific one replaced by this variant (`g:lib` next to `g:lib-iosarm64`).
     *
     * [capabilityMatches] accepts such a variant, because both capabilities represent the same library,
     * the second one just describes a platform-specific module of this library
     * that might have been published before in a legacy format.
     *
     * Keeping KAR-related variants with capabilities is the first part, it allows variants to be resolved.
     * The second part is the actual alignment of versions between KAR-based root coordinates
     * and legacy platform-specific ones.
     * That part will be supported by attaching platform-specific substitution node
     * while adding a root KMP library dependency.
     *
     * Details:
     *
     * A Kotlin Archive (KAR) publication has no separate platform modules for its native, JS and Wasm targets.
     * Their klibs, KMP resources and metadata are packed into a single xz-compressed archive and are defined in the
     * root module metadata.
     * Every variant of these target platforms (KMP resources included) declares two capabilities:
     * - the root coordinates capability,
     * - and the platform-specific one.
     * The second capability makes a consumer treat the KAR root and the legacy platform-specific module as one library,
     * not as two coexisting in the same dependency graph.
     *
     * The JVM and Android targets stay published as platform modules, reached through `available-at`.
     * The root metadata variants and the `available-at` variants declare no capabilities,
     * and hence are out of scope for this check.
     *
     * The replaced platform-specific module is not published separately:
     * the capability declared by the replacing variant is the only trace of its coordinates.
     *
     * The variant matches when all of the following hold:
     *  - it declares the compression attribute [KarCompressionMethod] itself (its files are stored in the archive);
     *  - the variant declares exactly two capabilities;
     *  - one of them is the own capability of the root module;
     *  - the other has the same group and the same version as the own one;
     *  - and its name starts with the root module name and a dash.
     *
     * The condition above allows the KAR-specific capability pair while still guarding against
     * a third capability declared next to the KAR pair,
     * and against a capability not derived from the root module name.
     * Anything else is a foreign capability, and the variant is rejected.
     *
     * Note:
     * 1. The sources variants of a KAR publication also declare the pair of capabilities, but store their files
     *    in a plain jar published next to the archive, so they declare no compression attribute
     *    and don't pass this check. They don't need to: documentation variants are exempt from
     *    the capability check entirely (see [capabilityMatches]).
     */
    private fun Variant.isKotlinArchiveException(): Boolean {
        if (!isKotlinArchive()) return false

        val own = toCapability()
        if (capabilities.size != 2 || own !in capabilities) return false
        val replaced = capabilities.singleOrNull { it != own } ?: return false
        if (replaced.group != group || replaced.version != own.version) return false

        return replaced.name.startsWith("$module-")
    }

    private fun Variant.isKotlinArchive(): Boolean = getAttributeValue(KarCompressionMethod) != null

    private fun isHibernate() = group == "org.hibernate.orm"

    private fun MavenDependency.toCapability() = Capability(group, module, version.orUnspecified())

    /**
     * Returns a constraint for the component this module is a part of
     * (its `component` section in Gradle metadata, e.g.,
     *  the root module of a KMP library for a platform-specific module)
     *
     * Conflict resolution doesn't align them automatically since their `group:module` differ,
     * so without the constraint a newer platform-specific module could co-exist with an older root module in the graph.
     *
     * Returns `null` if the module isn't a part of another component or if that component is blocklisted.
     */
    private fun Module.componentConstraint(context: Context): MavenDependencyConstraintImpl? {
        if (component.url == null) return null
        if (component.group == group && component.module == module) return null
        if (shouldIgnoreDependency(component.group, component.module, context)) return null

        return context.createOrReuseDependencyConstraint(
            component.group,
            component.module,
            Version(requires = component.version),
        )
    }

    /**
     * Returns the dependency of the platform-specific module (pre-KAR format) that the current KAR module replaces.
     * Coordinates of substituted dependency are taken from
     * the platform-specific capability declared by KAR-based variant (see [capabilityMatches]).
     *
     * This way in case of conflicts with older platform-specific versions of this library,
     * this substitution will be used, and it points to the root library coordinates instead of
     * non-existing platform-specific coordinates never published for this KAR-based winning version of the library.
     *
     * Returns `null` if either
     * - none of the selected variants packs its files into a Kotlin Archive
     *   (e.g., the platform stays published as its own module, reached through `available-at`),
     * - or the platform-specific module is blocklisted,
     * - or if the dependency with platform-specific coordinates was already created and stored in cache,
     *   but carries no substitution.
     *   (It might happen if the node was added by mistake as a direct platform-specific dependency,
     *    though it was never published, but was replaced by root KAR-based coordinates, in this case such a node
     *    will be reported with the ERROR diagnostic).
     */
    private fun List<Variant>.substitutedByKarDependency(context: Context): MavenDependencyImpl? {
        // All the variants of the platform that pack their files into the archive declare the
        // same claimed module next to their own capability (see [isKotlinArchiveException]).
        val claimedModule = withoutDocumentationAndMetadata
            .filter { it.isKotlinArchiveException() }
            .flatMap { it.capabilities.asSequence() }
            .filter { it != toCapability() }
            .toSet()
            .singleOrNull() ?: return null

        if (shouldIgnoreDependency(claimedModule.group, claimedModule.name, context)) return null

        val substitute = MavenCoordinates(group, module, version)
        val claimed = context.createOrReuseDependency(
            MavenCoordinates(claimedModule.group, claimedModule.name, claimedModule.version),
            substitutedBy = substitute,
        )

        return claimed.takeIf { it.substitutedBy == substitute }
    }

    private fun nativeTargetMatches(variant: Variant, platform: ResolutionPlatform) =
        !variant.hasKotlinPlatformType(PlatformType.NATIVE)
                || variant.hasNoAttribute(KotlinNativeTarget)
                || variant.hasKotlinNativeTarget(platform)

    private fun wasmJsTargetMatches(variant: Variant, platform: ResolutionPlatform) =
        !variant.hasKotlinPlatformType(PlatformType.WASM)
                || variant.hasNoAttribute(KotlinWasmTarget)
                || variant.hasKotlinWasmTarget(platform)

    private fun categoryMatches(variant: Variant) = variant.isBom() == isBom

    /**
     * Check that either dependency defines no capability, or its capability is equal to the library itself,
     * multiple capabilities are prohibited (apart from several well-known exceptional cases).
     * Documentation variants are skipped (always match): their capabilities are not taken into account,
     * the library is admitted (or rejected) by its non-documentation variants,
     * and a documentation jar only accompanies them.
     *
     * Allowing libraries with multiple capabilities in a graph would lead to a potential runtime conflict
     * (when libraries with the same capabilities are added to the runtime).
     * Resolution of conflict between libraries with the same capability should be explicitly supported in Amper DR.
     * Until that, such libraries are denied.
     *
     * todo (AB): Support Gradle capabilities (see https://github.com/gradlex-org/jvm-dependency-conflict-resolution)
     */
    private fun capabilityMatches(variant: Variant) =
        variant.isDocumentation()
                || variant.capabilities.isEmpty()
                || variant.capabilities == listOf(toCapability())
                || variant.isOneOfExceptions()
                || variant.isKotlinArchiveException()

    private fun AvailableAt.asDependency() = Dependency(group, module, Version(version))

    /**
     * These libraries are applicable in the KMP context but don't have metadata with the set of supported platforms
     * as they're expected to always support everything.
     *
     * Thus, they can be erroneously treated as JVM-only, which isn't the case.
     */
    private fun isSpecialKmpLibrary(): Boolean = isKotlinTestAnnotationsCommon() || isKotlinStdlibCommon()

    /**
     * JAR-packed dependencies without metadata can't be compiled against on non-JVM platforms
     * (the JAR stays among the files of the dependency though, it might contain resources, e.g., of Skiko runtime).
     */
    private fun isJarResolvedForNonJvmPlatforms(): Boolean =
        packaging == "jar"
                && !isSpecialKmpLibrary()
                && !settings.platforms.all { it.isJvmLike() }

    private fun ResolutionPlatform.isJvmLike() = this == ResolutionPlatform.JVM || this == ResolutionPlatform.ANDROID

    private suspend fun resolveUsingPom(
        text: String,
        context: Context,
        level: ResolutionLevel,
        transitive: Boolean,
        diagnosticsReporter: DiagnosticReporter,
    ) {
        val project = resolvePom(text, context, level, diagnosticsReporter)
            ?.takeIf { validatePackaging(it, diagnosticsReporter) }
            ?: return

        if (isBom) {
            dependencyConstraints = project.resolveDependenciesConstraints(context)
        } else {
            if (transitive) {
                (project.dependencies?.dependencies ?: emptyList()).filter {
                    context.settings.scope.matches(it)
                }.filterNot {
                    shouldIgnoreDependency(it.groupId, it.artifactId, context)
                }.filter {
                    it.optional != true
                }.map {
                    context.createOrReuseDependency(it.coordinates, false)
                }.let {
                    children = it
                }
            }
        }

        // packaging type resolved from pom.xml
        pomPackagingType = project.packaging
            ?.let { PomPackagingType.FromPom(it) }
            ?: PomPackagingType.Unspecified

        // todo (AB): [KTC-5270]
        //  1. Do not resolve transitive dependencies of the library
        //  if its effective packaging type is among { 'fat', 'war', 'ear' }.
        //  Corresponding Maven ArtifactHandler specifies includesDependencies = true
        //  (i.e., resolved artifact includes dependencies already)
        //  2. Don't add resolved dependency artifact to the Graph
        //  if effective dependency packaging type is among { zip, rar, java-source }.
        //  Corresponding Maven ArtifactHandler specifies addedToClasspath = false

        if (isJarResolvedForNonJvmPlatforms()) {
            diagnosticsReporter.addMessage(
                PlatformsAreNotSupported(
                    coordinates = coordinates,
                    requestedUnsupportedPlatforms = settings.platforms.filterNot { it.isJvmLike() }.toSet(),
                    supportedPlatforms = setOf(ResolutionPlatform.ANDROID, ResolutionPlatform.JVM),
                    // the JAR is not used by non-JVM compilations (the compile tasks skip it)
                    reportTransitive = false,
                )
            )
        }

        // We have used a pom file for resolving dependency, => lower severity of module-metadata-related issues.
        if (moduleFile.diagnosticsReporter.hasErrors()) {
            moduleFile.diagnosticsReporter.suppress { suppressedMessages ->
                PomResolvedWithMetadataErrors(coordinates, suppressedMessages)
            }
        }

        ensureResolvedPaths()

        state = getTargetState(level, transitive)
    }

    private suspend fun resolveDependenciesConstraintsUsingPom(
        text: String, context: Context, level: ResolutionLevel, diagnosticsReporter: DiagnosticReporter
    ): List<MavenDependencyConstraintImpl> = resolvePom(text, context, level, diagnosticsReporter)
        ?.resolveDependenciesConstraints(context)
        ?: emptyList()

    private fun Project.resolveDependenciesConstraints(context: Context): List<MavenDependencyConstraintImpl> {
        return (dependencyManagement?.dependencies?.dependencies ?: emptyList()).filter {
            it.version != null && it.optional != true
        }.map {
            context.createOrReuseDependencyConstraint(it.groupId, it.artifactId, Version(requires = it.version))
        }
    }

    internal val Collection<Variant>.withoutDocumentationAndMetadata: List<Variant>
        get() = filterNot { it.isDocumentationOrMetadata }

    private val Variant.isDocumentationOrMetadata: Boolean
        get() =
            isDocumentation() ||
                    getAttributeValue(Usage) == Usage.KotlinApi
                    && hasKotlinPlatformType(PlatformType.COMMON)

    private val Collection<Variant>.documentationOnly: List<Variant>
        get() = filter { it.isDocumentation() }

    suspend fun downloadDependencies(context: Context, level: ResolutionLevel, downloadSources: Boolean = false) {
        if (downloadState < getTargetDownloadState(downloadSources)) {
            mutex.withLock {
                if (downloadState < getTargetDownloadState(downloadSources)) {
                    context.debugSpanBuilder("MavenDependencyNode.downloadDependencies")
                        .setAttribute("coordinates", this.toString())
                        .use {
                            downloadDependenciesImpl(context, level, downloadSources)
                        }
                }
            }
        }
    }

    private suspend fun downloadDependenciesImpl(context: Context, level: ResolutionLevel, downloadSources: Boolean = false) {
        val withSources = downloadSources || alwaysDownloadSources()

        // KMP resources are downloaded together with the main artifacts, but are not returned from [files],
        // see [kmpResourcesFiles]
        val allFiles = filesRaw(withSources) + kmpResourcesFiles
        val notDownloaded = allFiles
            .filter {
                (context.settings.isSinglePlatformContext() // Verification of multiplatform hash is done at the file-producing stage
                        || it.settings[KmpSourceSetName] == null) // (except for artifact with all sources that is not marked with any kmpSourceSet)
                        && !it.isDownloadedWithVerification(level, settings = context.settings)
            }

        if (level == ResolutionLevel.NETWORK) {
            notDownloaded.forEach {
                it.diagnosticsReporter.reset()
                it.download(context, it.diagnosticsReporter)
            }
        }

        // The Kotlin Archive is not among the files (see [filesProvider]): it is downloaded
        // here, and the files of the platform extracted from it appear instead
        // (see [extractKotlinArchiveFiles]).
        downloadAndExtractKotlinArchiveFiles(level, context)

        allFiles.forEach { it.postProcess(context, withSources, level, it.diagnosticsReporter) }

        // Ensures that DependencyFile.resolvedPath is correctly set for all resulting files
        // (including those produced by post-processing)
        ensureResolvedPaths()

        trackMissingFiles(withSources)

        // todo (AB) : Do we need to repackage platform-specific sources?
        //  Before KAR, sources contained reachable sourceSets only, but with KAR, all-in-one sources contains all
        //  sourceSets. unrelated sources from different platform might be potentially mixed up.

        if (level == ResolutionLevel.NETWORK) {
            downloadState = getTargetDownloadState(downloadSources)
        }
    }

    private suspend fun trackMissingFiles(withSources: Boolean) {
        buildList {
            addAll(filesRaw(withSources))
            addAll(kmpResourcesFiles)
            add(pom)
            add(moduleFile)
        }.forEach { file ->
            file.getOrResolvePath()?.takeIf { !it.exists() }?.let {
                getDynamicInputs().checkPathExistence(it)  // records the location of a still-missing file
            }
        }
    }

    private fun alwaysDownloadSources() = isKotlinStdlib()

    private suspend fun DependencyFileImpl.postProcess(
        context: Context,
        downloadSources: Boolean,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter,
    ) {
        repackageKmpLibrarySources(context, downloadSources, level, diagnosticsReporter)
    }

    private suspend fun DependencyFileImpl.repackageKmpLibrarySources(
        context: Context,
        downloadSources: Boolean,
        level: ResolutionLevel,
        diagnosticsReporter: DiagnosticReporter,
    ) {
        if (!context.settings.isSinglePlatformContext()
            && downloadSources
            && this.settings[KmpSourceSetName] == null
            && this.isSourcesDependencyFile()
            // The all-in-one sources JAR is optional: its coordinates might have been merely guessed
            // (see [getAutoAddedSourcesDependencyFile]), or the publication might simply be missing it.
            // A library published without sources has nothing to repackage, which is not an error.
            && this.getOrResolvePath()?.exists() == true
        ) {
            // repackage KMP library sources.
            val kmpSourcesFile = this
            val sourceSetsSources = context.debugSpanBuilder("repackageKmpLibrarySources")
                .setAttribute("fileName", fileName)
                .use {
                    coroutineScope {
                        sourceSetsFiles
                            .map { sourceSetsFile ->
                                async(Dispatchers.IO) {
                                    context.debugSpanBuilder("toDependencyFile")
                                        .use {
                                            val sourceSetName =
                                                sourceSetsFile.settings[KmpSourceSetName] ?: return@use null
                                            val moduleMetadata =
                                                moduleMetadata ?: error("moduleMetadata wasn't initialized")

                                            // Extract sources from this DependencyFile and package extracted sources to separate location
                                            toDependencyFile(
                                                sourceSetName,
                                                kmpSourcesFile,
                                                SourceSetsArchive(kmpSourcesFile.getOrResolvePath() ?: return@use null, "", false),
                                                moduleMetadata,
                                                null,
                                                context,
                                                level,
                                                diagnosticsReporter
                                            )
                                        }
                                }
                            }
                    }.awaitAll()
                        .mapNotNull { it }
                        .flatten()
                }
            // replace all-in-one sources file with per-sourceSet files
            sourceSetsFiles = sourceSetsFiles - this + sourceSetsSources
        }
    }

    private fun DependencyFileImpl.isSourcesDependencyFile(): Boolean =
        !files(withSources = false).map { it.fileName }.contains(this.fileName)

    /**
     * Whether the file referenced by a variant is the compressed Kotlin Archive of the publication,
     * by its `.kar.xz` extension ([KotlinArchiveLayout.COMPRESSED_EXTENSION]).
     */
    private fun File.isKotlinArchive() = url.endsWith(".${KotlinArchiveLayout.COMPRESSED_EXTENSION}")

    /**
     * Downloads the Kotlin Archive the resolved variants point to.
     * Extracts the files of the only platform of the context from it (see [extractKotlinArchiveFiles]).
     * (multiplatform metadata is resolved separately at graph construction time)
     *
     * The archive is an intermediate format and is not among the files (see [filesProvider] and
     * [kmpResourcesFilesProvider]), so it is downloaded through the variants here.
     * A publication has the single Kotlin Archive with the files of all its platforms, so every variant
     * points to the same file, and a library with several distinct archives is reported
     * ([SeveralKotlinArchives]) and has no files.
     * The archive is processed once: whatever the outcome, it is remembered (see [kotlinArchiveFiles]),
     * so a later download cycle (see [getTargetDownloadState]) neither downloads nor extracts it again.
     */
    private suspend fun downloadAndExtractKotlinArchiveFiles(level: ResolutionLevel, context: Context) {
        if (kotlinArchiveFiles != null) return
        val archives = variants.asSequence().plus(kmpResourcesVariants.asSequence())
            .flatMap { it.files.asSequence() }
            .filter { it.isKotlinArchive() }
            .distinctBy { it.url }
            .toList()
        if (archives.size > 1) {
            moduleFile.diagnosticsReporter.addMessage(
                SeveralKotlinArchives.asMessage(this, archives.size, archives.joinToString { it.url })
            )
            // The malformed publication is remembered like a broken archive, so it is not reported again.
            kotlinArchiveFiles = KotlinArchiveFiles(klibs = emptyList(), resources = null)
            return
        }
        val archive = archives.singleOrNull() ?: return
        extractKotlinArchiveFiles(getDependencyFile(this, archive), level, context)
    }

    /**
     * Downloads the Kotlin Archive [archiveFile] if it is not downloaded yet,
     * extracts the klibs and the KMP resources of the only platform of the context from it,
     * and stores them in [kotlinArchiveFiles].
     * Only repackaged files appear among the [MavenDependencyImpl.files] instead of the originally downloaded '.kar.xz' archive.
     * Only a context of a single platform has anything to extract:
     * the source sets of a multiplatform context are repacked from the metadata of the archive instead (see [resolveKmpLibrary]), and the
     * JVM and Android platforms are served by the separate JVM module of the publication, never by the
     * archive.
     *
     * An archive with no klibs of the platform is published incomplete:
     * [IncompleteKotlinArchive] is reported, and the library is left with empty files list.
     *
     * An archive that can't be read is reported as [InvalidKotlinArchive], with the name of the archive
     * and the reason of the failure; the library has no files as well.
     *
     * The extraction layer doesn't cache such errors, but the extraction is run once per dependency.
     * An archive that failed to download leaves the library without files as well: the messages of its
     * failed download are forwarded to the '.module' file's reporter,
     * since the archive is not among the files to carry them itself.
     */
    private suspend fun extractKotlinArchiveFiles(archiveFile: DependencyFileImpl, level: ResolutionLevel, context: Context) {
        val platform = settings.platforms.singleOrNull() ?: return
        if (level == ResolutionLevel.NETWORK && !archiveFile.isDownloadedWithVerification(level, context.settings)) {
            archiveFile.diagnosticsReporter.reset()
            archiveFile.download(context, archiveFile.diagnosticsReporter)
        }
        val karXzPath = archiveFile.getOrResolvePath()
        val karXz = karXzPath
            ?.takeIf { it.exists() }
            ?: run {
                karXzPath?.let { getDynamicInputs().checkPathExistence(it) }  // records the location of a still-missing file
                if (level == ResolutionLevel.NETWORK) {
                    moduleFile.diagnosticsReporter.addMessages(archiveFile.diagnosticsReporter.getMessages())
                }
                // The failed download is remembered like a broken archive, so it is not attempted again.
                kotlinArchiveFiles = KotlinArchiveFiles(klibs = emptyList(), resources = null)
                return
            }

        try {
            val kar = KotlinArchiveExtraction.decompressedArchive(karXz)
            val extractionDirectory = settings.fileCache.amperCache
                .resolve("kotlin/kotlinArchives/")
                .resolve(group)
                .resolve(module)
                .resolve(version.orUnspecified())
                .resolve(archiveFile.getExpectedHash(getSha1Algorithm()) ?: computeHash(karXz, getSha1Algorithm()).hash)

            val platformName = platform.kotlinArchivePlatformName
            val files = KotlinArchiveExtraction.platformFiles(kar, platformName, extractionDirectory)
            if (files.klibs.isEmpty()) {
                moduleFile.diagnosticsReporter.addMessage(IncompleteKotlinArchive.asMessage(archiveFile.fileName, this, platform.pretty))
                kotlinArchiveFiles = KotlinArchiveFiles(klibs = emptyList(), resources = null)
                return
            }

            kotlinArchiveFiles = KotlinArchiveFiles(
                klibs = files.klibs.map { klib ->
                    this.getDependencyFile(klib.name.removeSuffix(".klib"), "klib").also { it.onFileDownloaded(klib) }
                },
                resources = files.resources?.let { resource ->
                    this.getDependencyFile(resource.name.removeSuffix(".zip"), "zip").also { it.onFileDownloaded(resource) }
                },
            )
        } catch (e: InvalidKotlinArchiveException) {
            moduleFile.diagnosticsReporter.addMessage(
                InvalidKotlinArchive.asMessage(
                    archiveFile.fileName,
                    extra = DependencyResolutionBundle.message("extra.exception", e),
                    exception = e,
                    preventCaching = true,
                )
            )
            kotlinArchiveFiles = KotlinArchiveFiles(klibs = emptyList(), resources = null)
        }
    }

    private fun resolveArtifactExtension(packagingType: String): String {
        val actualPackagingType = when {
            // a not-substituted packaging type might be a result of referencing property
            // declared in the not yes supported active Maven profiles
            packagingType.contains("$") -> "jar".also {
                logger.warn("Packaging type of dependency $this is not resolved: $packagingType, falls back to $it")
                pom.diagnosticsReporter.addMessage(
                    UnresolvedMavenDependencyPackagingType.asMessage(this, packagingType, it)
                )
            }

            // Dependency packaging type (and further extension) is either specified explicitly
            // or resolved from the corresponding pom.xml
            else -> packagingType // by default get packaging type from pom (Maven uses "jar" by default)
        }
        return MavenCoordinates.resolveArtifactExtension(actualPackagingType)
    }

    private data class DependencyFileKey(
        private val nameWithoutExtension: String,
        private val extension: String,
        private val isDocumentation: Boolean = false,
        private val isAutoAddedDocumentation: Boolean = false,
        private val isOptional: Boolean = false,
    )

    fun getDependencyFile(
        nameWithoutExtension: String = coordinates.getNameWithoutExtension(),
        extension: String,
        isDocumentation: Boolean = false,
        isAutoAddedDocumentation: Boolean = false,
        isOptional: Boolean = false,
    ) =
        // todo (AB) : What if version is not specified, but later we will find out that it ends with "-SNAPSHOT",
        // todo (AB) : such a dependency file should be converted to SnapshotDependency
        //  (does it matter? Unversioned MavenDependencyImpl instance won't be used anyway after correct version is set)
        cachedFiles.computeIfAbsent(
            DependencyFileKey(nameWithoutExtension, extension, isDocumentation, isAutoAddedDocumentation, isOptional)
        ) {
            if (version?.endsWith("-SNAPSHOT") == true) {
                SnapshotDependencyFileImpl(
                    this,
                    nameWithoutExtension,
                    extension,
                    isDocumentation = isDocumentation,
                    isAutoAddedDocumentation = isAutoAddedDocumentation,
                    isOptional = isOptional,
                )
            } else {
                DependencyFileImpl(
                    this, nameWithoutExtension, extension,
                    isDocumentation = isDocumentation, isAutoAddedDocumentation = isAutoAddedDocumentation,
                    isOptional = isOptional
                )
            }
        }

    companion object {
        sealed class PomPackagingType {
            object Unspecified : PomPackagingType() {
                const val DEFAULT: String = "jar"
            }
            data class FromPom(val value: String) : PomPackagingType()
        }

        val PomPackagingType.value: String
            get() = when(this) {
                PomPackagingType.Unspecified -> PomPackagingType.Unspecified.DEFAULT
                is PomPackagingType.FromPom -> value
            }
    }
}

fun mavenCoordinatesTrimmed(groupId: String, artifactId: String,version: String?, classifier: String? = null, packagingType: String? = null) =
    MavenCoordinates(
        groupId = groupId.trim(),
        artifactId = artifactId.trim(),
        version = version?.trim(),
        classifier = classifier?.trim(),
        packagingType = packagingType?.trim()
    )

/**
 * Describes coordinates of a Maven artifact.
 */
@Serializable
data class MavenCoordinates(
    val groupId: String,
    val artifactId: String,
    val version: String?,
    /*
     * Represents maven dependency packaging type (https://maven.apache.org/repositories/dependencies.html#dependency-types).
     * It might be explicitly defined as a part of a dependency declaration.
     *
     * Note: It is used for resolving maven dependency via its pom.xml descriptor only,
     * the value is ignored by DR if resolution is done via Gradle metadata (i.e.,
     * it is used only in case maven dependency is published without Gradle metadata).
     */
    val packagingType: String? = null,
    val classifier: String? = null,
) {
    override fun toString(): String = toPrettyString()

    fun toPrettyString(
        overridingVersion: String? = null,
        effectivePackagingType: String? = packagingType,
    ): String {
        return "$groupId:$artifactId" +
                ":${version.orUnspecified()}" +
                (overridingVersion?.let { " -> $it" } ?: "") +
                (if (classifier != null) ":$classifier" else "") +
                (effectivePackagingType
                    ?.takeIf { resolveArtifactExtension(it) != "jar" } // No need to print default packaging type value
                    ?.let { "@$it" }
                    ?: "")
    }

    companion object {
        /**
         * The list includes well-known Maven packaging types that are represented with the artifact with jar extension
         * See default package types mapping https://maven.apache.org/ref/3.9.11/maven-core/artifact-handlers.html
         * Additionally, "bundle" is added here
         */
        private val packageTypeWithJavaExtension =
            setOf(
                "test-jar", "ejb", "ejb-client", "maven-plugin", "bundle",
                // since maven 4.1.0
                "classpath-jar", "module-jar", "processor", "classpath-processor", "modular-processor"
            )

        private val packageTypeToExtension: Map<String, String> = buildMap {
            packageTypeWithJavaExtension.forEach { put(it, "jar") }
        }

        internal fun resolveArtifactExtension(packagingType: String): String {
            val extension = when {
                packagingType == "jar" -> "jar"
                packageTypeToExtension.contains(packagingType) -> packageTypeToExtension[packagingType]!!
                packagingType.endsWith("-plugin") -> "jar"
                packagingType.endsWith("-jar") -> "jar"
                else -> packagingType
            }

            return extension
        }
    }
}

/**
 * The format of the 'available-at' element is described by the following link
 * https://github.com/gradle/gradle/blob/master/platforms/documentation/docs/src/docs/design/gradle-module-metadata-latest-specification.md#available-at-value
 * It doesn't have a built-in notion of classifier.
 */
internal fun AvailableAt.toCoordinates() =
    mavenCoordinatesTrimmed(group, module, version)

private fun Dependency.isBom(): Boolean = getAttributeValue(Category) == Category.Platform
private fun Variant.isBom(): Boolean = getAttributeValue(Category) == Category.Platform

private val allApplePlatforms = ResolutionPlatform.entries.filter {
    it.name.startsWith("IOS_")
            || it.name.startsWith("MACOS_")
            || it.name.startsWith("TVOS_")
            || it.name.startsWith("WATCHOS_")
}

// todo (AB) : 'strictly' should have special support (we have to take this into account during conflict resolution)
internal fun Version.resolve() = strictly?.resolveSingleVersion()
    ?: requires?.resolveSingleVersion()
    ?: prefers?.resolveSingleVersion()

/**
 * Single platform (or jvm+android) context, the dependency is resolved to its platform variant.
 * [KTC-4474] jvm+android fragments support JVM dependencies.
 */
private fun Settings.isSinglePlatformContext() =
    platforms.size == 1 || platforms == setOf(ResolutionPlatform.JVM, ResolutionPlatform.ANDROID)

internal fun Version.asString(): String =
    strictly?.let { "{strictly $strictly} -> $strictly" }
        ?: resolve()
        ?: "null"

internal fun String.resolveSingleVersion() = removeSquareBracketsForSingleValue()
    .reduceInterval()
    .takeIf { !it.isInterval() }

private fun String.isInterval() = startsWith("[") || startsWith("]")

private fun String.removeSquareBracketsForSingleValue() = when {
    startsWith("[") && endsWith("]") && !contains(",") -> substring(1, length - 1)
    else -> this
}

/**
 * Until intervals are fully supported, we try our best to interpret it at least as some viable version
 */
private fun String.reduceInterval() = when {
    startsWith("[") && contains(",") -> substring(1, this.indexOf(","))
    endsWith("]") && contains(",") -> substring(lastIndexOf(",") + 1, length - 1)
    else -> this
}

// todo (AB) :
// - interval are not implemented and we need to warn/show error to user about it
// - now strictly is treated as requires, should be supported properly

/**
 * Finds the path to the local .m2 repository as configured in Maven.
 * See the documentation of [findPath] for details.
 */
object LocalM2RepositoryFinder {
    /**
     * Finds the path to the local .m2 repository as configured in Maven.
     *
     * The location for the repository is determined in the same way as Gradle's mavenLocal() publications.
     * It looks at the following locations, in order of precedence:
     *
     * 1. The value of system property 'maven.repo.local' if set;
     * 2. The value of element `<localRepository>` of `~/.m2/settings.xml` if this file exists and an element is set;
     * 3. The value of element `<localRepository>` of `$M2_HOME/conf/settings.xml` (where `$M2_HOME` is the value of the
     *    environment variable with that name) if this file exists and an element is set;
     * 4. The path `<user.home>/.m2/repository` (where the user home is taken from the system property `user.home`)
     */
    fun findPath(): Path = Path(findLocalM2RepoPathString())

    private fun findLocalM2RepoPathString() = readFromSystemProperty()
        ?: parseFromUserHomeM2Settings()
        ?: parseFromM2HomeConfSettings()
        ?: "${System.getProperty("user.home")}/.m2/repository"

    private fun readFromSystemProperty() = System.getProperty("maven.repo.local")?.takeIf { it.isNotBlank() }

    private fun parseFromUserHomeM2Settings(): String? {
        val userHome = System.getProperty("user.home") ?: return null
        val userHomeSettingsXml = Path("$userHome/.m2/settings.xml")
        return parseLocalRepoIfExists(userHomeSettingsXml)
    }

    private fun parseFromM2HomeConfSettings(): String? {
        val m2Home = System.getenv("M2_HOME")?.takeIf { it.isNotBlank() } ?: return null
        val m2HomeSettingsXml = Path("$m2Home/conf/settings.xml")
        return parseLocalRepoIfExists(m2HomeSettingsXml)
    }

    private fun parseLocalRepoIfExists(settingsXml: Path): String? = resolveSafeOrNull {
        settingsXml
            .takeIf { it.exists() }
            ?.readText()
            ?.parseSettings()
            ?.localRepository()
    }
}

fun String?.orUnspecified(): String = this ?: "unspecified"

internal val org.jetbrains.amper.dependency.resolution.metadata.xml.Dependency.coordinates: MavenCoordinates
    get() = mavenCoordinatesTrimmed(groupId = groupId, artifactId = artifactId, version = version,
        classifier = classifier, packagingType = type)

fun DependencyNode.transitiveParents(
    visited: MutableSet<DependencyNode> = mutableSetOf(),
): Set<DependencyNode> {
    parents.forEach {
        if (visited.add(it)) {
            it.transitiveParents(visited)
        }
    }
    return visited
}

/**
 * A step of the variant resolution that rejects variants not suitable for the requested platform and scope.
 * Steps are applied in the order of declaration.
 * The order matters since some steps fall back to less specific criteria depending on the variants left.
 */
private enum class VariantFilter {
    Capability,
    NativeTarget,
    WasmJsTarget,
    Category,
    PlatformType,
    JvmEnvironment,
    Scope,
}

/**
 * The archive holding the per-source-set entries of a KMP library, and the prefix of the source set
 * entries inside it:
 * - no prefix in case of the non-kar all-metadata jar
 * - no prefix in case of the all-sources jar (when repackaging sources),
 * - prefix `metadata/` in case of the kar-based all-metadata jar
 *   that is stored inside decompressed archive (see [KotlinArchiveExtraction.decompressedArchive], [KotlinArchiveLayout.METADATA_DIRECTORY]).
 */
private class SourceSetsArchive(
    val path: Path,
    val sourceSetEntryPrefix: String,
    val isKotlinArchive: Boolean,
) {
    fun sourceSetEntry(sourceSetName: String): String = "$sourceSetEntryPrefix$sourceSetName"
}

/**
 * The files extracted from the Kotlin Archive of a publication: the klibs of the resolved platform
 * (with its cinterop klibs) and the archive of its KMP resources.
 */
private class KotlinArchiveFiles(
    val klibs: List<DependencyFileImpl>,
    val resources: DependencyFileImpl?,
)
