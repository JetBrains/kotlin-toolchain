/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */
package org.jetbrains.amper.frontend.project

import io.opentelemetry.api.common.Attributes
import org.jetbrains.amper.core.UsedInIdePlugin
import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.aomBuilder.readProject
import org.jetbrains.amper.frontend.api.TraceableString
import org.jetbrains.amper.frontend.asBuildProblemSource
import org.jetbrains.amper.frontend.catalogs.parseGradleVersionCatalog
import org.jetbrains.amper.frontend.diagnostics.UnresolvedModuleDeclaration
import org.jetbrains.amper.frontend.reportBundleError
import org.jetbrains.amper.frontend.schema.MavenPlugin
import org.jetbrains.amper.frontend.schema.Project
import org.jetbrains.amper.frontend.tree.TreeDiagnosticId
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.CollectingProblemReporter
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.NonIdealDiagnostic
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.problems.reporting.replayProblemsTo
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.useWithoutCoroutines
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.regex.PatternSyntaxException
import kotlin.io.path.absolute
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.relativeTo

@UsedInIdePlugin
class StandaloneAmperProjectContext(
    projectRootDir: Path,
    projectBuildDir: Path?,
    override val amperModuleFiles: List<Path>,
    override val enabledLocalAmperPluginModuleFiles: List<Path>,
    override val externalMavenPlugins: List<MavenPlugin>,
    override val contentProvider: FileContentProvider = FileContentProvider.FromDisk,
    /**
     * The reporter for the problems found when the [projectVersionsCatalog] is read.
     */
    private val problemReporter: ProblemReporter? = null,
) : AmperProjectContext {

    override val projectRoot by lazy {
        AmperFrontendProjectRoot(projectRootDir)
    }

    override val projectBuildDir: Path by lazy {
        (projectBuildDir ?: (projectRootDir / "build")).createDirectories()
    }

    /**
     * The catalog is read eagerly, at the context creation, so that its problems are reported to the
     * reporter of the context creation session, which the callers check for errors right after they
     * create the context. A lazy read would report them to whatever reporter is active when the
     * catalog is first accessed, which is too late: for example, the CLI checks the project file
     * errors immediately after finding the project context.
     */
    override val projectVersionsCatalog: VersionCatalog? =
        ((projectRootDir / "libs.versions.toml").takeIf { it.isRegularFile() }
            ?: (projectRootDir / "gradle" / "libs.versions.toml").takeIf { it.isRegularFile() })
            ?.let { parseGradleVersionCatalog(it, contentProvider, problemReporter) }

    companion object {
        context(problemReporter: ProblemReporter)
        internal fun find(
            start: Path,
            buildDir: Path?,
            contentProvider: FileContentProvider = FileContentProvider.FromDisk,
        ): AmperProjectContext? {
            val result = preSearchProjectRoot(start = start.canonicalPathOrNull() ?: start.absolute().normalize())
                ?: return null

            val potentialProjectProblemReporter = CollectingProblemReporter()
            val potentialContext = spanBuilder("Create candidate project context")
                .setAttribute("potential-root", result.potentialRoot.absolutePathString())
                .useWithoutCoroutines {
                    context(potentialProjectProblemReporter) {
                        create(result.potentialRoot, buildDir, contentProvider)
                    } ?: error("potentialRoot should point to a valid project root")
                }

            val startModuleFile = result.startModuleFile?.canonicalModuleFile()
            if (startModuleFile != null && startModuleFile !in potentialContext.amperModuleFiles) {
                // We found a module file while going up, and the project file higher up doesn't include it.
                // This means that the potential context (defined by the project file) is not our actual context,
                // we're just a single module project.
                return StandaloneAmperProjectContext(
                    projectRootDir = startModuleFile.parent,
                    projectBuildDir = buildDir,
                    amperModuleFiles = listOf(startModuleFile),
                    enabledLocalAmperPluginModuleFiles = emptyList(), // no plugins for the single-module project.
                    externalMavenPlugins = emptyList(), // no maven plugins for the single-module project.
                    contentProvider = contentProvider,
                    problemReporter = problemReporter,
                )
            }
            potentialProjectProblemReporter.replayProblemsTo(problemReporter)
            return potentialContext
        }

        /**
         * Creates an [AmperProjectContext] for the specified [rootDir] based on the contained project or module file.
         * If there is no project file nor module file in the given directory, null is returned and the caller is
         * responsible for handling the situation (only the caller knows whether this is a valid situation).
         *
         * A malformed project file doesn't prevent the creation: it is reported to the
         * [ProblemReporter] of this call, and the project is then read from the module files alone.
         */
        @OptIn(NonIdealDiagnostic::class)
        context(problemReporter: ProblemReporter)
        internal fun create(
            rootDir: Path,
            buildDir: Path?,
            contentProvider: FileContentProvider = FileContentProvider.FromDisk,
        ): AmperProjectContext? {
            val canonicalRootDir = rootDir.canonicalPathOrNull() ?: rootDir.absolute().normalize()
            val rootModuleFile = canonicalRootDir.findChildFile(kotlinModuleFileName)
            val projectFileParsing = context(contentProvider) {
                parseAmperProject(canonicalRootDir)
            }
            val amperProject = (projectFileParsing as? ProjectFileParsing.Parsed)?.project

            if (rootModuleFile == null && projectFileParsing is ProjectFileParsing.NoProjectFile) {
                return null
            }

            val explicitProjectModuleFiles = amperProject?.modulePaths(canonicalRootDir) ?: emptyList()
            val amperModuleFiles = listOfNotNull(rootModuleFile) + explicitProjectModuleFiles
            // For a malformed project file (already reported as such by [parseAmperProject]) the
            // missing-module problem would only mislead, so it is only reported when the project file
            // was actually read.
            if (amperModuleFiles.isEmpty() && amperProject != null) {
                problemReporter.reportBundleError(
                    source = amperProject.asBuildProblemSource(),
                    diagnosticId = ProjectDiagnosticId.ProjectHasNoModules,
                    messageKey = "project.has.no.modules",
                    level = Level.Warning,
                )
            }

            val explicitModulePaths = amperProject?.modules?.map {
                // `./` prefix shouldn't affect ordering
                it.value.removePrefix("./")
            }
            if (!explicitModulePaths.isNullOrEmpty()) {
                val sortedList = explicitModulePaths.sorted()
                if (sortedList != explicitModulePaths) {
                    problemReporter.reportBundleError(
                        source = amperProject.modulesDelegate.asBuildProblemSource(),
                        diagnosticId = ProjectDiagnosticId.ModuleListShouldBeSorted,
                        messageKey = "project.module.list.should.be.sorted",
                        level = Level.WeakWarning,
                    )
                }
            }

            val localPluginDependencies = amperProject?.plugins.orEmpty().mapNotNull { dependency ->
                val pluginModuleFile = dependency.path.findChildFile(kotlinModuleFileName)
                    ?.canonicalModuleFile()
                when (pluginModuleFile) {
                    null -> {
                        problemReporter.reportBundleError(
                            source = dependency.trace.asBuildProblemSource(),
                            diagnosticId = ProjectDiagnosticId.PluginDependencyNotFound,
                            messageKey = "plugin.dependency.not.found",
                            dependency.path.relativeTo(canonicalRootDir)
                        ); null
                    }
                    !in amperModuleFiles -> {
                        // TODO: Quickfix?
                        problemReporter.reportBundleError(
                            source = dependency.trace.asBuildProblemSource(),
                            diagnosticId = ProjectDiagnosticId.PluginDependencyNotIncludedAsModule,
                            messageKey = "plugin.dependency.not.included",
                            dependency.path.relativeTo(canonicalRootDir)
                        ); null
                    }
                    else -> pluginModuleFile
                }
            }

            return StandaloneAmperProjectContext(
                projectRootDir = canonicalRootDir,
                projectBuildDir = buildDir,
                amperModuleFiles = amperModuleFiles,
                enabledLocalAmperPluginModuleFiles = localPluginDependencies,
                externalMavenPlugins = amperProject?.mavenPlugins.orEmpty(),
                contentProvider = contentProvider,
                problemReporter = problemReporter,
            )
        }
    }
}

private data class RootSearchResult(
    /**
     * A directory containing either a project file or a module file, and that is a potential root for the project.
     * It might be the root of an unrelated project higher in the file system hierarchy, so we still need to verify that
     * [startModuleFile], if present, is part of that project.
     */
    val potentialRoot: Path,
    /**
     * The first module file that was found while going up the file system hierarchy (if any), and which must be
     * included in the current project.
     * It defines the root of the project unless a project file is found higher up and includes this module.
     */
    val startModuleFile: Path?,
)

/**
 * Attempts to find the project root directory in an Amper project from the given [start] point.
 *
 * In practice, this function goes up the file hierarchy and looks for module files or a project file along the way.
 * The returned [RootSearchResult] is a record of what was found.
 * If neither a project file nor a module file are found, we don't have an Amper project and null is returned.
 */
private fun preSearchProjectRoot(start: Path): RootSearchResult? = spanBuilder("Pre-search project root")
    .setAttribute("start", start.absolutePathString())
    .useWithoutCoroutines block@{ span ->
        var currentDir: Path? = if (start.isDirectory()) start else start.parent
        var closestModuleFile: Path? = null
        while (currentDir != null) {
            if (currentDir.findChildFile(kotlinProjectFileName) != null) {
                return@block RootSearchResult(potentialRoot = currentDir, startModuleFile = closestModuleFile)
            }
            if (closestModuleFile == null) {
                val moduleFile = currentDir.findChildFile(kotlinModuleFileName)
                if (moduleFile != null) {
                    span.addEvent(
                        "found start module file",
                        Attributes.builder().put("path", moduleFile.absolutePathString()).build()
                    )
                    closestModuleFile = moduleFile
                }
            }
            currentDir = currentDir.parent
        }
        if (closestModuleFile != null) {
            return@block RootSearchResult(potentialRoot = closestModuleFile.parent, startModuleFile = closestModuleFile)
        }
        null // neither project nor module file found
    }

/**
 * The result of parsing the project file of a candidate project root.
 */
private sealed interface ProjectFileParsing {
    /**
     * There is no project file in the directory.
     */
    data object NoProjectFile : ProjectFileParsing

    /**
     * The project file exists, but can't be parsed as YAML at all. The problem is already reported
     * to the [ProblemReporter] of the parsing call, and the project is then read from the module
     * files alone: the diagnostics derived from the empty project tree would only mislead.
     */
    data object MalformedProjectFile : ProjectFileParsing

    /**
     * The project file was read successfully.
     */
    data class Parsed(val project: Project) : ProjectFileParsing
}

context(problemReporter: ProblemReporter, contentProvider: FileContentProvider)
private fun parseAmperProject(projectRootDir: Path): ProjectFileParsing {
    val projectFile = projectRootDir.findChildFile(kotlinProjectFileName) ?: return ProjectFileParsing.NoProjectFile
    val collectingReporter = CollectingProblemReporter()
    val project = spanBuilder("Parse Kotlin project file")
        .setAttribute("project-file", projectFile.absolutePathString())
        .useWithoutCoroutines {
            context(collectingReporter, AmperFrontendProjectRoot(projectRootDir)) {
                readProject(projectFile)
            }
        }
    collectingReporter.replayProblemsTo(problemReporter)
    return if (collectingReporter.problems.any { it.diagnosticId == TreeDiagnosticId.MalformedYaml }) {
        ProjectFileParsing.MalformedProjectFile
    } else {
        ProjectFileParsing.Parsed(project)
    }
}

context(_: ProblemReporter)
private fun Project.modulePaths(projectRootDir: Path): List<Path> =
    spanBuilder("Resolve module paths from project file")
        .setAttribute("module-count", modules.size.toString())
        .useWithoutCoroutines {
            modules
                .flatMap { modulePathOrGlob -> projectRootDir.resolveMatchingModuleFiles(modulePathOrGlob) }
                .distinct() // TODO report error/warning for duplicates
        }

context(_: ProblemReporter)
private fun Path.resolveMatchingModuleFiles(relativeModulePathOrGlob: TraceableString): List<Path> {
    // avoid walking the file tree if it's just a plain path (not a glob)
    if (!relativeModulePathOrGlob.value.hasGlobCharacters()) {
        return listOfNotNull(resolveModuleFileOrNull(relativeModulePathOrGlob))
    }
    return resolveModuleFilesRecursively(relativeModulePathOrGlob)
}

context(problemReporter: ProblemReporter)
private fun Path.resolveModuleFileOrNull(relativeModulePath: TraceableString): Path? {
    val moduleDir = try {
        resolve(relativeModulePath.value).normalize()
    } catch (_: InvalidPathException) {
        null
    }
    if (moduleDir == null || !moduleDir.exists()) {
        problemReporter.reportMessage(UnresolvedModuleDeclaration(relativeModulePath))
        return null
    }
    if (!moduleDir.isDirectory()) {
        problemReporter.reportBundleError(
            source = relativeModulePath.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.ModuleReferenceIsNotDirectory,
            messageKey = "project.module.path.0.is.not.a.directory",
            relativeModulePath.value,
            level = Level.Error,
            problemType = BuildProblemType.TypeMismatch,
        )
        return null
    }
    val moduleFile = moduleDir.findChildFile(kotlinModuleFileName)
    if (moduleFile == null) {
        problemReporter.reportBundleError(
            source = relativeModulePath.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.ModuleDirectoryHasNoModuleFile,
            messageKey = "project.module.dir.0.has.no.module.file",
            relativeModulePath.value,
            level = Level.Error,
        )
        return null
    }
    if (moduleDir == this) {
        problemReporter.reportBundleError(
            source = relativeModulePath.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.ModuleRootIsIncludedByDefault,
            messageKey = "project.module.root.is.included.by.default",
            level = Level.WeakWarning,
            problemType = BuildProblemType.RedundantDeclaration,
        )
        return null
    }
    if (!moduleDir.startsWith(this)) {
        problemReporter.reportBundleError(
            source = relativeModulePath.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.ModuleDirectoryIsNotUnderRoot,
            messageKey = "project.module.dir.0.is.not.under.root",
            relativeModulePath.value,
            level = Level.Error,
        )
        return null
    }
    // We return the canonical path because we want paths to be normalized, also resolving symlinks on the
    // directories. Since our model parser normalizes paths, we rely on this "paths are normalized"
    // invariant throughout the frontend, so we need to respect it here (otherwise this breaks maps with paths as
    // keys).
    return moduleFile.canonicalModuleFile()
}

/**
 * The canonical version of this module file path: the *parent directory* is canonicalized, resolving symlinks on
 * the way to it, but the file name is kept as-is, so that a symlink on the module file itself doesn't move the
 * module to the symlink target's directory.
 */
private fun Path.canonicalModuleFile(): Path = parent?.canonicalPathOrNull()?.resolve(name) ?: this

context(problemReporter: ProblemReporter)
private fun Path.resolveModuleFilesRecursively(moduleDirGlob: TraceableString): List<Path> {
    val moduleFilesGlobPattern = "${moduleDirGlob.value}/$kotlinModuleFileName"
    val moduleFilesGlob = try {
        Glob(moduleFilesGlobPattern)
    } catch (_: PatternSyntaxException) {
        reportInvalidGlob(moduleDirGlob, moduleFilesGlobPattern)
        return emptyList()
    }
    if ("**" in moduleDirGlob.value) {
        problemReporter.reportBundleError(
            source = moduleDirGlob.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.DoubleStarNotSupportedInGlobs,
            messageKey = "project.module.glob.0.double.star.not.supported",
            moduleDirGlob.value,
            level = Level.Error,
        )
        return emptyList()
    }
    // The glob matches paths with exactly as many segments as the pattern has, and '**' is forbidden, so the walk
    // can be limited to that many directory levels. Counting all '/' characters, including those inside '{...}'
    // alternations, may only overestimate the depth, which is safe.
    val maxDepth = moduleFilesGlobPattern.count { it == '/' } + 1
    val matchingModuleFiles = filterDescendants(maxDepth = maxDepth, followLinks = true) { file ->
        val pathToTest = file.relativeTo(this)
        moduleFilesGlob.matches(pathToTest)
    }.map { it.canonicalModuleFile() }
    if (matchingModuleFiles.isEmpty()) {
        problemReporter.reportBundleError(
            source = moduleDirGlob.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.GlobMatchesNothing,
            messageKey = "project.module.glob.0.matches.nothing",
            moduleDirGlob.value,
            level = Level.WeakWarning,
            problemType = BuildProblemType.RedundantDeclaration,
        )
    }
    return matchingModuleFiles
}

context(problemReporter: ProblemReporter)
private fun reportInvalidGlob(moduleDirGlob: TraceableString, generatedModuleFilesGlob: String) {
    try {
        // we want to generate a glob syntax error for the exact user-provided string, not our own construction
        Glob.checkValid(moduleDirGlob.value)
        // If the user glob succeeds on its own, we have a bug in our code which creates an invalid glob for module files
        error("Invalid glob '$generatedModuleFilesGlob' constructed internally for a valid user-provided glob '${moduleDirGlob.value}'")
    } catch (e: PatternSyntaxException) {
        problemReporter.reportBundleError(
            source = moduleDirGlob.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.InvalidGlobPattern,
            messageKey = "project.module.glob.0.is.invalid.1",
            moduleDirGlob.value,
            e.message ?: "(no additional information)",
            level = Level.Error,
        )
    }
}
