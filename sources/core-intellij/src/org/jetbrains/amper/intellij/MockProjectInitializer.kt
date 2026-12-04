/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

@file:Suppress("UnstableApiUsage")

package org.jetbrains.amper.intellij

import com.intellij.core.CoreApplicationEnvironment
import com.intellij.core.CoreProjectEnvironment
import com.intellij.lang.LanguageASTFactory
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.mock.MockApplication
import com.intellij.mock.MockProject
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.util.ReadActionCache
import com.intellij.util.ProcessingContext
import com.intellij.util.ui.EDT
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.useWithoutCoroutines
import org.jetbrains.yaml.YAMLFileType
import org.jetbrains.yaml.YAMLLanguage
import org.jetbrains.yaml.YAMLParserDefinition
import org.slf4j.LoggerFactory
import org.toml.lang.TomlLanguage
import org.toml.lang.parse.TomlParserDefinition
import org.toml.lang.psi.TomlFileType
import org.toml.lang.psi.impl.TomlASTFactory
import java.lang.invoke.MethodHandles

open class IntelliJApplicationConfigurator {
    open fun registerApplicationExtensions(application: MockApplication) {}
    open fun registerProjectExtensions(project: MockProject) {}

    companion object {
        val EMPTY = IntelliJApplicationConfigurator()
    }
}

object MockProjectInitializer {

    private var latestConfigurator: IntelliJApplicationConfigurator? = null

    private var ourDisposable: Disposable? = null

    private var currentProject: Project? = null

    private val projectCreationLock = Any()

    fun initMockProject(intelliJApplicationConfigurator: IntelliJApplicationConfigurator): Project =
        synchronized(projectCreationLock) {
            val latest = latestConfigurator
            check(latest == null || latest === intelliJApplicationConfigurator) {
                """
                Only one configurator can be used at a time.
                old: ${latest?.javaClass?.name} $latest
                new: ${intelliJApplicationConfigurator.javaClass.name} $intelliJApplicationConfigurator
            """.trimIndent()
            }

            val previousDisposable = ourDisposable
            if (previousDisposable != null) {
                // If the MockProjectInitializer.initMockProject is called more than once within the current JVM session,
                // we want to fully initialize new instances of the IntelliJ MockApplication and the MockProject.
                // Since the Application is a singleton saved in the ApplicationManager.getApplication() we first need
                // to dispose and nullify the previous one.
                //
                // initMockProject can be called again in the following situation:
                // In delegated Gradle builds there is a Gradle daemon that reuses the current JVM (and thus doesn't create
                // a new instance of the MockProjectInitializer singleton) between different KTC commands.

                Disposer.dispose(previousDisposable)
                @Suppress("UnstableApiUsage")
                ApplicationManager.setApplication(null)
            }

            return spanBuilder("Init mock IntelliJ project").useWithoutCoroutines {
                // We don't want the Mock IDEA logs to be printed to the stdout without the terminal;
                // Thus we force them to the org.slf4j.Logger.
                // And we use DEBUG level to hide them from the users by default.
                Logger.setFactory { DebugLogger() }

                System.setProperty("idea.home.path", "") // TODO: Is it correct?

                // Tells the IntelliJ Platform code not to use the APIs added to the IntelliJ coroutine fork on top of Kotlin
                // vanilla coroutines. We exclude the IntelliJ fork from dependencies in Amper, so only vanilla coroutines APIs are available
                System.setProperty("ide.can.use.coroutines.fork", "false")

                disableEdtChecks()

                val disposable = Disposer.newDisposable()
                val appEnv = CoreApplicationEnvironment(disposable)
                ourDisposable = disposable
                appEnv.registerLangAppServices()
                @Suppress("UnstableApiUsage")
                appEnv.application.registerService(ReadActionCache::class.java, ReadActionCacheImpl())
                intelliJApplicationConfigurator.registerApplicationExtensions(appEnv.application)

                val projectEnv = CoreProjectEnvironment(appEnv.parentDisposable, appEnv)
                intelliJApplicationConfigurator.registerProjectExtensions(projectEnv.project)

                @Suppress("UnstableApiUsage")
                Registry.markAsLoaded()

                latestConfigurator = intelliJApplicationConfigurator
                currentProject = projectEnv.project
                projectEnv.project
            }
        }

    fun getOrCreateMockProject(intelliJApplicationConfigurator: IntelliJApplicationConfigurator): Project =
        synchronized(projectCreationLock) {
            currentProject ?: initMockProject(intelliJApplicationConfigurator)
        }

    private fun disableEdtChecks() {
        val edt = EDT::class.java
        val disableCheck = MethodHandles.privateLookupIn(edt, MethodHandles.lookup())
            .findStaticVarHandle(edt, "ourDisableEdtChecks", Boolean::class.java)
        disableCheck.set(true)
    }

    private fun CoreApplicationEnvironment.registerLangAppServices() {
        // Register YAML support
        LanguageParserDefinitions.INSTANCE.addExplicitExtension(YAMLLanguage.INSTANCE, YAMLParserDefinition())
        LanguageParserDefinitions.INSTANCE.addExplicitExtension(TomlLanguage, TomlParserDefinition())
        registerFileType(YAMLFileType.YML, "yaml")

        // Register TOML support
        LanguageASTFactory.INSTANCE.addExplicitExtension(TomlLanguage, TomlASTFactory())
        registerFileType(TomlFileType, "toml")

        // Register mock Kotlin file type to allow loading Kotlin files as non-binary Documents
        registerFileType(MockKotlinFileType, "kt")
    }

    private object MockKotlinFileType : FileType {
        override fun getName() = "Mock Kotlin"
        override fun getDescription() = ""
        override fun getDefaultExtension() = "kt"
        override fun getIcon(): Nothing? = null
        override fun isBinary() = false
    }

    // Copy-pasted from IDEA (lack of this service causes PSI Scalar elements textValue calculation failure)
    private class ReadActionCacheImpl : ReadActionCache {
        private val threadProcessingContext: ThreadLocal<ProcessingContext> = ThreadLocal()

        override val processingContext: ProcessingContext?
            get() {
                threadProcessingContext.get()?.let { return it }
                if (ApplicationManager.getApplication().isWriteIntentLockAcquired) return writeActionProcessingContext
                if (!ApplicationManager.getApplication().isReadAccessAllowed) return null
                threadProcessingContext.set(ProcessingContext())
                return threadProcessingContext.get()
            }

        private var writeActionProcessingContext: ProcessingContext? = null

        override fun <T> allowInWriteAction(supplier: () -> T): T {
            return if (!ApplicationManager.getApplication().isWriteIntentLockAcquired || writeActionProcessingContext != null) {
                supplier.invoke()
            } else try {
                writeActionProcessingContext = ProcessingContext()
                supplier.invoke()
            } finally {
                writeActionProcessingContext = null
            }
        }

        override fun allowInWriteAction(runnable: Runnable) {
            allowInWriteAction(runnable::run)
        }
    }

    private class DebugLogger() : Logger() {
        private val logger = LoggerFactory.getLogger("com.intellij.openapi.diagnostic.Logger")
        override fun isDebugEnabled() = logger.isDebugEnabled
        override fun debug(message: String?, t: Throwable?) = logger.debug(message, t)
        override fun info(message: String?, t: Throwable?) = logger.debug("INFO: $message", t)
        override fun warn(message: String?, t: Throwable?) = logger.debug("WARN: $message", t)
        override fun error(message: String?, t: Throwable?, vararg details: String?) {
            logger.debug("ERROR: $message", t)
            for (string in details) logger.debug("ERROR: (detail) $string")
        }
    }
}
