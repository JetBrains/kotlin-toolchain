/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.contexts.PathCtx
import org.jetbrains.amper.frontend.project.AmperFrontendProjectRoot
import org.jetbrains.amper.frontend.tree.jsonDump
import org.jetbrains.amper.frontend.types.SchemaTypingContext
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.problems.reporting.NoopProblemReporter
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.Path
import kotlin.io.path.absolute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

/**
 * Tests that the raw YAML documents of a file are parsed only once per documents cache, and that every
 * [readTree] call still builds its own tree on top of the cached documents.
 */
class ReadTreeCachingTest {

    private val base = Path("testResources/parser").absolute()
    private val file = base.resolve("0-single-platform.yaml")
    private val projectRoot = AmperFrontendProjectRoot(base)

    /**
     * A content provider that counts the [getContent] calls, so the tests can check that a cached file
     * is not read from the disk again.
     */
    private class CountingContentProvider : FileContentProvider {
        val readCount = AtomicInteger()

        override fun getContent(path: Path): String? {
            readCount.incrementAndGet()
            return FileContentProvider.FromDisk.getContent(path)
        }
    }

    @Test
    fun `documents are parsed once per file and trees are built independently on top`() {
        val types = SchemaTypingContext()
        val yamlCache = YamlDocumentsCache()
        val contentProvider = CountingContentProvider()
        val _ = context(NoopProblemReporter, contentProvider, projectRoot, yamlCache) {
            val first = readTree(file, types.moduleDeclaration)
            val second = readTree(file, types.moduleDeclaration)

            // The trees are distinct instances built independently on top of the same documents.
            assertNotSame(first, second)
            assertEquals(
                first.jsonDump(base) { it !is PathCtx },
                second.jsonDump(base) { it !is PathCtx },
            )

            // Reading with another declaration doesn't read or parse the file again either.
            readTree(file, DeclarationOfMinimalModule)
        }
        assertEquals(1, yamlCache.size)
        assertEquals(1, contentProvider.readCount.get())
    }

    @Test
    fun `readTree without a shared cache parses the file on every call`() {
        val types = SchemaTypingContext()
        val contentProvider = CountingContentProvider()
        val _ = context(NoopProblemReporter, contentProvider, projectRoot) {
            readTree(file, types.moduleDeclaration, yamlCache = YamlDocumentsCache())
            readTree(file, types.moduleDeclaration, yamlCache = YamlDocumentsCache())
        }
        assertEquals(2, contentProvider.readCount.get())
    }

    @Test
    fun `concurrent reads of the same file parse it only once`() {
        val yamlCache = YamlDocumentsCache()
        val file = Path("in-memory.yaml")
        val loadCount = AtomicInteger()
        val threadsStarted = CountDownLatch(8)
        val start = CountDownLatch(1)

        val threads = (1..8).map {
            thread(start = true, isDaemon = true) {
                threadsStarted.countDown()
                start.await()
                yamlCache.getOrLoad(file) {
                    loadCount.incrementAndGet()
                    parseSnakeYamlDocuments("product: jvm/app\n", file)
                }
            }
        }
        threadsStarted.await()
        start.countDown()
        threads.forEach { it.join() }

        assertEquals(1, loadCount.get())
        assertEquals(1, yamlCache.size)
    }

    @Test
    fun `concurrent reads of a malformed file report in every caller`() {
        val yamlCache = YamlDocumentsCache()
        val file = Path("malformed.yaml")
        val reportCount = AtomicInteger()
        val threadsStarted = CountDownLatch(4)
        val start = CountDownLatch(1)

        val threads = (1..4).map {
            thread(start = true, isDaemon = true) {
                threadsStarted.countDown()
                start.await()
                // A failed parse is reported by the loader, which represents the caller's problem reporter.
                yamlCache.getOrLoad(file) {
                    Thread.sleep(100)
                    reportCount.incrementAndGet()
                    null
                }
            }
        }
        threadsStarted.await()
        start.countDown()
        threads.forEach { it.join() }

        assertEquals(4, reportCount.get())
        assertEquals(0, yamlCache.size)
    }
}
