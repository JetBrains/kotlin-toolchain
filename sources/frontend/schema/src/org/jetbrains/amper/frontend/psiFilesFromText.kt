/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import com.intellij.lang.Language
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import org.jetbrains.amper.frontend.api.saveAssociatedFilePath
import org.jetbrains.amper.intellij.IntelliJApplicationConfigurator
import org.jetbrains.amper.intellij.MockProjectInitializer
import org.jetbrains.yaml.YAMLLanguage
import org.jetbrains.yaml.psi.YAMLFile
import org.toml.lang.TomlLanguage
import org.toml.lang.psi.TomlFile
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Creates an in-memory [YAMLFile] for [path] from the given [content], without going through the IntelliJ virtual
 * file system.
 *
 * The parsing machinery doesn't resolve references or use any other context that requires a real virtual file,
 * so a file constructed in place is enough for parsing (KTC-6106). The created file reports [path] as its original
 * file path, so traces and diagnostics point to the right location.
 *
 * The [parsingProject] is the IntelliJ project used as the PSI machinery for the created file. Hosts that run
 * inside IntelliJ must pass their own project; `null` falls back to the mock project.
 */
internal fun createYamlFile(path: Path, content: String, parsingProject: Project?): YAMLFile =
    createPsiFile(path, content, YAMLLanguage.INSTANCE, parsingProject) as YAMLFile

/**
 * Creates an in-memory [TomlFile] for [path] from the given [content], without going through the IntelliJ virtual
 * file system. See [createYamlFile] for the details.
 */
internal fun createTomlFile(path: Path, content: String, parsingProject: Project?): TomlFile =
    createPsiFile(path, content, TomlLanguage, parsingProject) as TomlFile

private fun createPsiFile(path: Path, content: String, language: Language, parsingProject: Project?): PsiFile {
    // The project must be resolved before the ApplicationManager singleton is used: the fallback below creates
    // the mock project, which initializes the application.
    val project = parsingProject ?: defaultParsingProject
    val psiFile = ApplicationManager.getApplication().runReadAction(Computable {
        PsiFileFactory.getInstance(project)
            .createFileFromText(
                path.name, language,
                StringUtil
                    // IntelliJ document machinery only accepts `\n` as line separators
                    .convertLineSeparators(content)
                    // IntelliJ PSI parser can't skip BOM, so we have to remove it manually
                    .removePrefix("\uFEFF"),
            )
    }) ?: error("Cannot create a PSI file for $path and the given content")
    psiFile.saveAssociatedFilePath(path)
    return psiFile
}

/**
 * The mock project used when the host hasn't provided its own one
 * (see [FileContentProvider.parsingProject]).
 */
private val defaultParsingProject: Project
    get() = MockProjectInitializer.getOrCreateMockProject(IntelliJApplicationConfigurator.EMPTY)
