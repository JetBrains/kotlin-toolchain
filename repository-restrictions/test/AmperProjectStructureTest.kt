/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.decodeFromStream
import kotlinx.serialization.Serializable
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.LocalModuleDependency
import org.jetbrains.amper.frontend.MavenDependency
import org.jetbrains.amper.frontend.Notation
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.frontend.schema.Repository.Companion.SpecialMavenLocalUrl
import org.jetbrains.amper.test.Dirs
import org.jetbrains.amper.test.runTestWithMdc
import org.jetbrains.amper.wrapper.AmperWrapperData
import org.slf4j.LoggerFactory
import java.nio.file.FileVisitResult
import java.nio.file.Path
import kotlin.io.path.absolute
import kotlin.io.path.absolutePathString
import kotlin.io.path.inputStream
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readLines
import kotlin.io.path.relativeTo
import kotlin.io.path.visitFileTree
import kotlin.io.path.walk
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.use

class AmperProjectStructureTest {

    private val logger = LoggerFactory.getLogger(javaClass)

    @Serializable
    data class ProjectFile(
        val modules: List<String>,
        val plugins: List<String>,
    )

    @Test
    fun `list of modules is alphabetically sorted`() {
        val projectYaml = Dirs.amperCheckoutRoot.resolve("project.yaml")
        val project = projectYaml.inputStream().use { Yaml.default.decodeFromStream<ProjectFile>(it) }
        val modules = project.modules
        assertAlphabeticalOrder(modules, "Modules in project.yaml")
    }

    @Test
    fun `list of plugins is alphabetically sorted`() {
        val projectYaml = Dirs.amperCheckoutRoot.resolve("project.yaml")
        val project = projectYaml.inputStream().use { Yaml.default.decodeFromStream<ProjectFile>(it) }
        val plugins = project.plugins
        assertAlphabeticalOrder(plugins, "Plugins in project.yaml")
    }

    @Test
    fun `DefaultVersions is alphabetically sorted`() {
        val usedVersionsKt = Dirs.amperSourcesRoot.resolve("frontend-api/src/org/jetbrains/amper/frontend/schema/DefaultVersions.kt")
        val versionLines = usedVersionsKt.readLines()
            .map { it.trim() }
            .filter { it.startsWith("/*magic_replacement*/ val ") }
        assertAlphabeticalOrder(versionLines, "Default versions")
    }

    @Test
    fun `all modules apply the common template`() {
        val modulesWithMissingTemplate = readAmperProjectModel().modules.filterNot { it.hasCommonTemplate() }
        if (modulesWithMissingTemplate.isNotEmpty()) {
            val modulesList = modulesWithMissingTemplate.joinToString("\n") { "- ${it.userReadableName}" }
            fail("All modules in the Amper project should apply the common template. " +
                    "It's missing in the following modules:\n$modulesList")
        }
    }

    private fun AmperModule.hasCommonTemplate(): Boolean {
        // For some reason using any method of VirtualFile leads to a dependency error.
        // Using toString() is fine, though.
        return usedTemplates.any { "$it".endsWith("common.module-template.yaml") }
    }

    @Test
    fun `modules used in IDEA should apply the used-in-idea template`() = runTestWithMdc {
        assertTransitiveTemplateUsage(
            consumerMoniker = "IDEA",
            templateFileName = "used-in-idea.module-template.yaml",
        )
    }

    @Test
    fun `modules used in the user's test JVM should apply the used-in-user-tests template`() = runTestWithMdc {
        assertTransitiveTemplateUsage(
            consumerMoniker = "User test JVM",
            templateFileName = "used-in-user-tests.module-template.yaml",
        )
    }

    @Test
    fun `modules used in Gradle should apply the used-in-gradle template`() = runTestWithMdc {
        assertTransitiveTemplateUsage(
            consumerMoniker = "Android Gradle delegated builds",
            templateFileName = "used-in-gradle.module-template.yaml",
        )
    }

    @Test
    fun `modules used in JIC process should apply the used-in-jic template`() = runTestWithMdc {
        assertTransitiveTemplateUsage(
            consumerMoniker = "JIC process",
            templateFileName = "used-in-jic.module-template.yaml",
        )
    }

    @Test
    fun `modules used in Kotlin Notebooks should apply the used-in-kotlin-notebook template`() = runTestWithMdc {
        assertTransitiveTemplateUsage(
            consumerMoniker = "Kotlin Notebooks",
            templateFileName = "used-in-kotlin-notebook.module-template.yaml",
        )
    }

    @Test
    fun `modules with UsedInIdePlugin annotation should be exported by amper-libraries-for-idea`() = runTestWithMdc {
        // Some libraries should not be exported by `amper-libraries-for-idea` because they are required in more
        // granular manner in some content modules.
        val knownExceptions = setOf(
            // Android SDK provisioning in the IDE excludes Android tooling libraries to use them from the Android plugin.
            // This, however, brings the Android plugin as a dependency to the library module
            // containing `amper-libraries-for-idea`.
            // To avoid such a dependency, we exclude it from the export.
            "amper-android-sdk-provisioning",
        )

        val modules = readAmperProjectModel().modules
        val ideaLibrariesModule = modules.find { it.userReadableName == "amper-libraries-for-idea" }
            ?: error("Module 'amper-libraries-for-idea' not found, please update this test if it was renamed")

        val ideaDependenciesByModule = ideaLibrariesModule.localModuleDependencies(includeTestDeps = false)
            .associate { it.module.userReadableName to it.exported }

        val modulesWithUsedInIdeaAnnotation = modules
            .filter { it.userReadableName !in knownExceptions }
            .filter { it.hasUsedInIdeaAnnotationInKotlinSources() }
        val missingDependencies = modulesWithUsedInIdeaAnnotation.filter { module ->
            ideaDependenciesByModule[module.userReadableName] != true
        }
        if (missingDependencies.isNotEmpty()) {
            val missingModulePaths = missingDependencies
                .map(::modulePathFromProjectRoot)
                .sorted()
                .joinToString("\n") { "  - $it: exported" }
            fail(
                "The following modules contain `@UsedInIdePlugin` mention in a `.kt` file and must be exported " +
                        "dependencies of //sources/amper-libraries-for-idea:\n\n$missingModulePaths"
            )
        }
    }

    private fun assertTransitiveTemplateUsage(
        consumerMoniker: String,
        templateFileName: String,
    ) {
        val modules = readAmperProjectModel().modules

        // module -> list of ancestors (dependent modules)
        val ancestorsByModule = modules
            .flatMap { m ->
                m.localModulesTransitiveClosure(includeTestDeps = false).map { it to m }
            }
            .groupBy(keySelector = { it.first }, valueTransform = { it.second })

        fun AmperModule.ancestorsWithTemplate(templateFileName: String) = ancestorsByModule
            .getOrElse(this) { emptyList() }
            .filter { it.hasTemplate(templateFileName) }

        val modulesMissingTemplate = modules.filter { module ->
            !module.hasTemplate(templateFileName)
                    && module.ancestorsWithTemplate(templateFileName).isNotEmpty()
        }

        if (modulesMissingTemplate.isNotEmpty()) {
            val list = modulesMissingTemplate.joinToString("\n") { module ->
                "  - ${module.userReadableName} (used in $consumerMoniker because of: " +
                        "${
                            module.ancestorsWithTemplate(templateFileName)
                                .joinToString(", ") { it.userReadableName }
                        })"
            }
            fail("The following modules are used in $consumerMoniker but didn't apply $templateFileName:\n\n$list")
        }
    }

    private fun AmperModule.hasTemplate(templateFileName: String): Boolean {
        // For some reason using any method of VirtualFile leads to a dependency error.
        // Using toString() is fine, though.
        return usedTemplates.any { "$it".endsWith(templateFileName) }
    }

    private fun AmperModule.hasUsedInIdeaAnnotationInKotlinSources(): Boolean = fragments
        .filterNot(Fragment::isTest)
        .flatMap { it.sourceRoots }
        .flatMap { it.walk() }
        .filter { it.name.endsWith(".kt") }
        .any { it.containsUsedInIdeaAnnotationMention() }

    private fun Path.containsUsedInIdeaAnnotationMention(): Boolean =
        readLines().any { usedInIdeaAnnotationRegex.containsMatchIn(it) }

    private fun modulePathFromProjectRoot(module: AmperModule): String =
        "//${module.source.moduleDir.relativeTo(Dirs.amperCheckoutRoot)}"

    private val usedInIdeaAnnotationRegex = Regex("""@(?:\w+:)?(?:[\w.]+\.)?UsedInIdePlugin\b""")

    @Test
    fun `KTC-agnostic library modules don't use the word Kotlin Toolchain, KTC, or Amper`() = runTestWithMdc {
        val invalidLines = readAmperProjectModel()
            .modules
            .filter { it.isKTCAgnosticLibrary() }
            .map { it to it.linesWithKtcWords() }
            .filter { it.second.isNotEmpty() }
        if (invalidLines.isNotEmpty()) {
            fail(
                "Some KTC-agnostic library modules contain words that relate them to the Kotlin Toolchain.\n\n" +
                    invalidLines.joinToString("\n\n") { [module, linesWithAmper] ->
                        "Module '${module.userReadableName}':\n" +
                                linesWithAmper.joinToString("\n") { "  - $it" }
                    } + "\n\nMake sure these modules are KTC-agnostic.")
        }
    }

    private fun AmperModule.linesWithKtcWords(): List<String> = fragments.flatMap { it.linesWithKtcWords() }

    private fun Fragment.linesWithKtcWords(): Sequence<String> =
        (sourceRoots.flatMap { it.walk() } + resourcesPath.walk())
            .flatMap { it.linesWithKtcWords() }
            .asSequence()

    /**
     * We are still in the Kotlin Toolchain repo, and the libraries are not yet (or maybe ever) separated from it,
     * so they still legitimately use the `org.jetbrains.amper` package root (or later `org.jetbrains.ktc` maybe).
     * Apart from that, there should be no Amper/Kotlin Toolchain reference.
     */
    private val amperExceptInPackageRegex = Regex("""\b(?:(?<!org\.jetbrains\.)[aA]mper|[kK]otlin [tT]oolchain|KTC(?!-\d+))\b""")

    /**
     * The only binary files allowed in the KTC-agnostic libraries: the KAR test fixtures, the xz-compressed
     * archives produced by their Gradle projects. The tests of the kotlin-archive library read the two copies
     * in its testResources, and the dependency-resolution tests resolve against the two copies in their
     * test repository.
     */
    private val whitelistedBinaryFiles = [
        "sources/libraries/kotlin-archive/testResources/kar-sample/kar-sample-2.0.kar.xz",
        "sources/libraries/kotlin-archive/testResources/kar-incomplete-sample/kar-incomplete-sample-1.0.kar.xz",
        "sources/dependency-resolution/testData/kar/repository/org/jetbrains/amper/test/kar-sample/2.0/kar-sample-2.0.kar.xz",
        "sources/dependency-resolution/testData/kar/repository/org/jetbrains/amper/test/kar-incomplete-sample/1.0/kar-incomplete-sample-1.0.kar.xz",
    ].map { Dirs.amperCheckoutRoot.resolve(it) }.toSet()

    /**
     * The words are looked up in text files only: a file with a NUL byte is a binary (the same heuristic Git uses).
     * A binary file cannot be checked for the words, so the only binaries allowed in the libraries are the KAR
     * test fixtures in [whitelistedBinaryFiles], and any other binary file is reported.
     */
    private fun Path.linesWithKtcWords(): List<String> {
        val bytes = readBytes()
        if (bytes.indexOf(0.toByte()) >= 0) {
            if (this in whitelistedBinaryFiles) {
                logger.info("Skipped a whitelisted binary file: {}", this)
                return emptyList()
            }
            return ["${absolutePathString()}: a binary file, only $whitelistedBinaryFiles are allowed"]
        }

        return bytes.decodeToString()
            .lineSequence()
            .withIndex()
            .filter { it.value.contains(amperExceptInPackageRegex) }
            .map { (index, value) -> "${absolutePathString()}:$index: $value" }
            .toList()
    }

    @Test
    fun `KTC-agnostic library modules don't depend on KTC-aware modules`() = runTestWithMdc {
        val invalidDeps = readAmperProjectModel()
            .modules
            .filter { it.isKTCAgnosticLibrary() }
            .map { it to it.nonLibraryDependencies(includeTestDeps = true) }
            .filter { it.second.isNotEmpty() }
        if (invalidDeps.isNotEmpty()) {
            fail(
                "Some KTC-agnostic library modules depend on KTC-aware modules.\n\n" +
                        invalidDeps.joinToString("\n\n") { [module, dependencies] ->
                            "Module '${module.userReadableName}' depends on KTC-aware module(s):\n" +
                                    dependencies.joinToString("\n") { "  - $it" }
                        } + "\n\nRemove these dependencies or move the modules out of the 'libraries' directory.")
        }
    }

    @Test
    fun `stdlib-extended library module doesn't depend on anything`() = runTestWithMdc {
        val stdlibExtendedModule = readAmperProjectModel().modules.find { it.userReadableName == "stdlib-extended" }
            ?: error("Module 'stdlib-extended' not found, please update this test if it was renamed")

        val deps = stdlibExtendedModule.fragments
            .filter { !it.isTest }
            .flatMap { it.externalDependencies }
            .filter { !it.isKotlinStdlib() }
        if (deps.isNotEmpty()) {
            fail(
                "Module 'stdlib-extended' should only depend on the stdlib, but it depends on these libraries:\n" +
                        "${deps.joinToString("\n") { "  - $it" }}\n\nPlease remove these dependencies, because this " +
                        "module is supposed to contain declarations that could in theory be added to the Kotlin stdlib."
            )
        }
    }

    private fun Notation.isKotlinStdlib(): Boolean = this is MavenDependency && isKotlinStdlib()

    private fun MavenDependency.isKotlinStdlib(): Boolean =
        coordinates.groupId == "org.jetbrains.kotlin" && coordinates.artifactId == "kotlin-stdlib"

    @Test
    fun `DR module doesn't depend on Amper-aware modules in its production dependencies`() = runTestWithMdc {
        val drModuleName = "dependency-resolution"
        val drModule = readAmperProjectModel().modules.find { it.userReadableName == drModuleName }
            ?: error("Module '$drModuleName' not found, please update this test if it was renamed")
        val invalidDeps = drModule.nonLibraryDependencies(includeTestDeps = false)
        if (invalidDeps.isNotEmpty()) {
            fail(
                "The '$drModuleName' module depends on the following Amper-aware modules:\n\n" +
                        invalidDeps.joinToString("\n") { "  - $it" } +
                        "\n\nPlease remove these dependencies, as we want DR to be independent of Amper.")
        }
    }

    @Test
    fun `mavenLocal repository resolved flag is false`() {
        assertTrue("mavenLocal repository must not be used for resolution") {
            readAmperProjectModel()
                .modules
                // plugins declare mavenLocal when the version is SNAPSHOT to resolve amper-extensibility-api.
                .filterNot { it.type == ProductType.JVM_AMPER_PLUGIN }
                .flatMap { it.mavenResolveRepositories }
                .none { it.url == SpecialMavenLocalUrl }
        }
    }

    private fun AmperModule.nonLibraryDependencies(includeTestDeps: Boolean): List<String> =
        localModuleDependencies(includeTestDeps)
            .filterNot { it.module.isKTCAgnosticLibrary() }
            .map { it.module.source.moduleDir.relativeTo(Dirs.amperCheckoutRoot).toString() }

    private fun AmperModule.isKTCAgnosticLibrary(): Boolean =
        source.moduleDir.absolute().startsWith(Dirs.amperCheckoutRoot.resolve("sources/libraries"))

    private fun AmperModule.localModuleDependencies(includeTestDeps: Boolean): List<LocalModuleDependency> = fragments
        .let { if (includeTestDeps) it else it.filterNot(Fragment::isTest) }
        .flatMap { it.externalDependencies }
        .filterIsInstance<LocalModuleDependency>()

    private fun AmperModule.localModulesTransitiveClosure(includeTestDeps: Boolean): Set<AmperModule> {
        val visited = mutableSetOf<AmperModule>()
        val queue = ArrayDeque<AmperModule>()
        queue.add(this)
        while (queue.isNotEmpty()) {
            val module = queue.removeFirst()
            if (module in visited) continue
            visited.add(module)
            queue.addAll(module.localModuleDependencies(includeTestDeps).map { it.module })
        }
        return visited - this
    }

    @Test
    fun sameVersionInEveryWrapper() {
        val versionToFiles = Dirs.amperCheckoutRoot.findWrapperFiles()
            .map { it to AmperWrapperData.parse(it).version }
            .groupBy({ it.second }, { it.first })
            .toList()
            .map { it.first to it.second.sorted() }
            .sortedByDescending { it.second.size }
        check(versionToFiles.size == 1) {
            "Wrapper files reference different versions:\n\n" +
                    versionToFiles.joinToString("\n\n") { "${it.first}:\n${it.second.joinToString("\n")}" }
        }
    }

    private val excludedDirs = setOf("build", "build-from-sources", ".gradle", ".kotlin", ".git", "shared test caches")

    private fun Path.findWrapperFiles(): List<Path> {
        val filesWithWrappers = mutableListOf<Path>()
        visitFileTree {
            onPreVisitDirectory { dir, _ ->
                if (dir.name in excludedDirs) {
                    FileVisitResult.SKIP_SUBTREE
                } else {
                    FileVisitResult.CONTINUE
                }
            }
            onVisitFile { file, _ ->
                if (file.name in setOf("kotlin", "kotlin.bat")) {
                    filesWithWrappers.add(file)
                }
                FileVisitResult.CONTINUE
            }
        }
        return filesWithWrappers
    }
}
