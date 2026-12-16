/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */
package org.jetbrains.amper.cli.widgets.status.tracking

import com.github.ajalt.mordant.rendering.AnsiLevel
import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.TerminalRecorder
import org.jetbrains.amper.cli.widgets.status.StatusEntryState
import org.jetbrains.amper.testevents.TestDescriptor
import org.jetbrains.amper.testevents.TestFinished
import org.jetbrains.amper.testevents.TestId
import org.jetbrains.amper.testevents.TestStarted
import org.jetbrains.amper.testevents.TestSuiteFailed
import org.jetbrains.amper.testevents.TestSuiteFinished
import org.jetbrains.amper.testevents.TestSuiteStarted
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TestTimeSource
import kotlin.uuid.Uuid

class NestedTestStatesTrackerSinkTest {
    private val delegate = object : StatusTrackerDelegate {
        override val terminal = Terminal(terminalInterface = TerminalRecorder(ansiLevel = AnsiLevel.NONE))
        override val timeSource = TestTimeSource()
        override fun onStateUpdated() = Unit
    }

    private val runId = Uuid.random()
    private val ansiEscape = Regex("\u001B\\[[0-9;]*m")

    private val root = NestedTestStatesTrackerSink(delegate, testId = null)

    private fun id(value: String) = TestId(runId, value)

    private fun descriptor(id: String, parentId: String?) =
        TestDescriptor(id(id), parentId?.let(::id), displayName = id)

    /**
     * Represents the tracked entries as a tree: leaves are monikers, inner nodes are `moniker to children` pairs.
     */
    private fun tree(entries: Collection<StatusEntryState> = root.nestedEntries): List<Any> =
        entries.map { entry ->
            val moniker = entry.renderedMoniker.replace(ansiEscape, "")
            if (entry.nestedEntries.isEmpty()) moniker else moniker to tree(entry.nestedEntries)
        }

    @Test
    fun `finished tests in nested suites are removed`() {
        root.emit(TestSuiteStarted(descriptor("root", null)))
        root.emit(TestSuiteStarted(descriptor("inner", "root")))
        root.emit(TestStarted(descriptor("test1", "inner")))
        root.emit(TestStarted(descriptor("test2", "inner")))
        root.emit(TestStarted(descriptor("test3", "inner")))

        assertEquals(["suite root" to ["suite inner" to ["test1", "test2", "test3"]]], tree().sortedLeaves())

        root.emit(TestFinished.Succeeded(id("test1"), null))
        root.emit(TestFinished.Failed(id("test2"), null, "boom"))
        assertEquals(["suite root" to ["suite inner" to ["test3"]]], tree())

        root.emit(TestFinished.Aborted(id("test3"), null, "aborted"))
        assertEquals(["suite root" to ["suite inner"]], tree())

        root.emit(TestSuiteFinished(id("inner")))
        assertEquals(["suite root"], tree())

        root.emit(TestSuiteFinished(id("root")))
        assertEquals([], tree())
    }

    @Test
    fun `failed nested suite is removed`() {
        root.emit(TestSuiteStarted(descriptor("root", null)))
        root.emit(TestSuiteStarted(descriptor("inner", "root")))
        root.emit(TestStarted(descriptor("test1", "inner")))
        root.emit(TestSuiteFailed(id("inner"), null, "boom"))

        assertEquals(["suite root"], tree())
    }

    @Suppress("UNCHECKED_CAST")
    private fun List<Any>.sortedLeaves(): List<Any> = map {
        if (it is Pair<*, *>) it.first as Any to (it.second as List<Any>).sortedLeaves() else it
    }.sortedBy { it.toString() }
}
