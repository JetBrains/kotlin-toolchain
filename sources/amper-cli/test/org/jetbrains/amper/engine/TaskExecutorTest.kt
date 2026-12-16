/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jetbrains.amper.cli.UserReadableError
import org.jetbrains.amper.core.extract.DirectoryInUseException
import org.jetbrains.amper.engine.TaskExecutor.Mode
import org.jetbrains.amper.events.sink.NoopEventSink
import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.problems.reporting.NoopProblemReporter
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.test.runTestWithMdc
import org.junit.jupiter.api.assertThrows
import java.nio.file.FileSystemException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.Path
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TaskExecutorTest {

    @Test
    fun simpleTaskDependencies() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B")))
        builder.registerTestTask("B", dependsOn = listOf(testTaskName("C")))
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("D")))
        builder.registerTestTask("D")
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.GREEDY)

        executed.clear()
        executor.run(setOf(TaskId("A")))
        assertEquals(listOf("D", "C", "B", "A"), executed)

        executed.clear()
        executor.run(setOf(TaskId("B")))
        assertEquals(listOf("D", "C", "B"), executed)

        executed.clear()
        executor.run(setOf(TaskId("C")))
        assertEquals(listOf("D", "C"), executed)
    }

    @Test
    fun diamondTaskDependencies() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B"), testTaskName("C")))
        builder.registerTestTask("B", dependsOn = listOf(testTaskName("D")))
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("D")))
        builder.registerTestTask("D")
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.GREEDY)
        executor.run(setOf(TaskId("A")))

        if (executed != listOf("D", "B", "C", "A") && executed != listOf("D", "C", "B", "A")) {
            fail("Wrong execution order: $executed")
        }
    }

    @Test
    fun complexTaskDependencies() = runTestWithMdc {
        executed.clear()

        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B")))
        builder.registerTestTask("B", dependsOn = listOf(testTaskName("C"), testTaskName("E")))
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("D"), testTaskName("E")))
        builder.registerTestTask("D", dependsOn = listOf(testTaskName("F")))
        builder.registerTestTask("E", dependsOn = listOf(testTaskName("F")))
        builder.registerTestTask("F")
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.FAIL_FAST)
        executor.run(setOf(TaskId("A")))

        if (executed != listOf("F", "E", "D", "C", "B", "A") && executed != listOf("F", "D", "E", "C", "B", "A")) {
            fail("Wrong execution order: $executed")
        }
    }

    @Test
    fun failedTaskCancelsDependentChain() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B")))
        builder.registerTestTask("B", dependsOn = listOf(testTaskName("C")))
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("D"))) { error("test failure") }
        builder.registerTestTask("D")
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.GREEDY)
        val result = executor.run(setOf(TaskId("A")))

        assertIs<ExecutionResult.Success>(result.getValue(TaskId("D")))

        val resultC = result.getValue(TaskId("C"))
        assertIs<ExecutionResult.Failure>(resultC)
        assertIs<IllegalStateException>(resultC.exception)

        val resultB = result.getValue(TaskId("B"))
        assertIs<ExecutionResult.DependencyFailed>(resultB)
        assertEquals(setOf(resultC), resultB.unsuccessfulDependencies)
        assertEquals(setOf(resultC), resultB.transitiveFailures)

        val resultA = result.getValue(TaskId("A"))
        assertIs<ExecutionResult.DependencyFailed>(resultA)
        assertEquals(setOf(resultB), resultA.unsuccessfulDependencies)
        assertEquals(setOf(resultC), resultA.transitiveFailures)
    }

    @Test
    fun executesAllPossibleTasksOnTaskFailureInGreedyMode() = runTestWithMdc {
        // Given the task graph dependencies:
        // A -> B
        // A -> C
        // C -> D
        // if D fails, B should be still executed

        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B"), testTaskName("C")))
        builder.registerTestTask("B") { delay(500) } // add enough time for D to cancel execution of itself
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("D")))
        builder.registerTestTask("D") { error("throw") }
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.GREEDY)
        val result = executor.run(setOf(TaskId("A")))

        val resultD = result.getValue(TaskId("D"))
        assertIs<ExecutionResult.Failure>(resultD)

        val resultC = result.getValue(TaskId("C"))
        assertIs<ExecutionResult.DependencyFailed>(resultC)
        assertEquals(setOf(resultD), resultC.unsuccessfulDependencies)
        assertEquals(setOf(resultD), resultC.transitiveFailures)

        val resultB = result.getValue(TaskId("B"))
        assertIs<ExecutionResult.Success>(resultB)

        val resultA = result.getValue(TaskId("A"))
        assertIs<ExecutionResult.DependencyFailed>(resultA)
        assertEquals(setOf(resultC), resultA.unsuccessfulDependencies)
        assertEquals(setOf(resultD), resultA.transitiveFailures)
    }

    @Test
    fun stopsOnFirstTaskFailureInFailFastMode() = runTestWithMdc {
        // Given the task graph dependencies:
        // A -> B
        // A -> C
        // C -> D
        // if D fails, B should not be still executed because of FAIL_FAST mode

        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B"), testTaskName("C")))
        builder.registerTestTask("B") { delay(500.milliseconds) } // add enough time for D to cancel execution of itself
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("D")))
        builder.registerTestTask("D") { error("throw") }
        val graph = builder.build()
        val executor = TaskExecutor(graph, TaskExecutor.Mode.FAIL_FAST)
        val result = assertFailsWith(TaskExecutor.TaskExecutionFailed::class) {
            executor.run(setOf(TaskId("A")))
        }
        assertEquals("Task 'D' failed: java.lang.IllegalStateException: throw", result.message)
    }

    @Test
    fun failsOnTaskDependencyCycle() = runTestWithMdc {
        // Given the task graph dependencies:
        // D -> C
        // C -> B
        // B -> A
        // A -> D
        // it should fail

        val builder = TaskGraphBuilder()
        builder.registerTestTask("D", dependsOn = listOf(testTaskName("C")))
        builder.registerTestTask("C", dependsOn = listOf(testTaskName("B")))
        builder.registerTestTask("B", dependsOn = listOf(testTaskName("A")))
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("D")))
        val error = assertThrows<UserReadableError> {
            builder.build()
        }

        val expectedError =  """
            Task dependency loop is detected:
            B
            ╰> A
               ╰> D
                  ╰> C
                     ╰> B
        """.trimIndent()
        assertEquals(expectedError, error.message)
    }

    @Test
    fun rootTasksExecuteInParallel() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        val parallelTasks = setOf("A", "B", "C")
        parallelTasks.forEach { name ->
            builder.registerTestTask(name) { withTimeout(10.seconds) {
                    while (maxParallelTasksCount.get() < parallelTasks.size) {
                        delay(10)
                    }
                } }
        }
        val graph = builder.build()
        val executor = TaskExecutor(graph, TaskExecutor.Mode.FAIL_FAST)
        executor.run(setOf(TaskId("A"), TaskId("B"), TaskId("C")))
        assertEquals(3, maxParallelTasksCount.get())
    }

    @Test
    fun directoryInUseFailureIsUserReadableInFailFastMode() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B")))
        builder.registerTestTask("B") { throw directoryInUseException() }
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.FAIL_FAST)
        val error = assertFailsWith<UserReadableError> {
            executor.run(setOf(TaskId("A")))
        }
        assertTrue("in use" in error.message, error.message)
    }

    @Test
    fun directoryInUseFailureIsUserReadableInGreedyMode() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTestTask("A", dependsOn = listOf(testTaskName("B")))
        builder.registerTestTask("B") { throw directoryInUseException() }
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.GREEDY)
        val error = assertFailsWith<UserReadableError> {
            executor.runTasksAndReportOnFailure(setOf(TaskId("A")))
        }
        assertTrue("in use" in error.message, error.message)
    }

    @Test
    fun internalErrorIsNotHiddenByInUseFailureInGreedyMode() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTestTask("A") { throw IllegalStateException("internal error") }
        builder.registerTestTask("B") { throw directoryInUseException() }
        val graph = builder.build()

        val executor = TaskExecutor(graph, TaskExecutor.Mode.GREEDY)
        val error = assertFailsWith<IllegalStateException> {
            executor.runTasksAndReportOnFailure(setOf(TaskId("A"), TaskId("B")))
        }

        val inUseError = error.suppressedExceptions.filterIsInstance<UserReadableError>().single()
        assertTrue("in use" in inUseError.message, inUseError.message)
    }

    @Test
    fun typedDependencyResultIsAvailableInRun() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 42) }
        val sum = builder.registerTask {
            SumTask(SumTaskName("C"), operands = listOf(dependOn(ConstantTaskName("P"))))
        }
        val graph = builder.build()

        val results = TaskExecutor(graph, Mode.FAIL_FAST).run(setOf(sum.id))

        assertEquals(42, results[sum].value)
        assertEquals(listOf("P", "C"), executed)
    }

    @Test
    fun typedDependencyResultsAreDeliveredOnEveryRun() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 1) }
        val sum = builder.registerTask {
            SumTask(SumTaskName("C"), operands = listOf(dependOn(ConstantTaskName("P"))))
        }
        val executor = TaskExecutor(builder.build(), Mode.FAIL_FAST)

        assertEquals(1, executor.run(setOf(sum.id))[sum].value)
        assertEquals(1, executor.run(setOf(sum.id))[sum].value)
    }

    @Test
    fun typedAndOrderingOnlyDependenciesCanBeCombined() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 7) }
        val sum = builder.registerTask {
            SumTask(SumTaskName("C"), operands = listOf(dependOn(ConstantTaskName("P"))))
        }
        builder.registerTask {
            val _ = dependOn(sum)
            TestTask("L")
        }
        val graph = builder.build()

        val results = TaskExecutor(graph, Mode.FAIL_FAST).run(setOf(testTaskName("L").id))

        assertEquals(7, results[sum].value)
        assertEquals(listOf("P", "C", "L"), executed)
    }

    @Test
    fun typedDiamondRunsEachTaskOnce() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        val d = ConstantTaskName("D")
        builder.registerTask { ConstantTask(d, value = 1) }
        val b = builder.registerTask { SumTask(SumTaskName("B"), listOf(dependOn(d))) }
        val c = builder.registerTask { SumTask(SumTaskName("C"), listOf(dependOn(d))) }
        val a = builder.registerTask {
            SumTask(SumTaskName("A"), listOf(dependOn(b), dependOn(c)))
        }
        val graph = builder.build()

        val results = TaskExecutor(graph, Mode.FAIL_FAST).run(setOf(a.id))

        assertEquals(2, results[a].value)
        assertEquals(listOf("A", "B", "C", "D"), executed.sorted())
    }

    @Test
    fun registeringDuplicateTypedNameThrowsAfterCreatingTheTask() {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 1) }
        var created = false
        val error = assertFailsWith<IllegalStateException> {
            builder.registerTask {
                created = true
                ConstantTask(ConstantTaskName("P"), value = 2)
            }
        }
        assertEquals("Task 'P' already exists", error.message)
        assertTrue(created)
    }

    @Test
    fun registeringTaskReturnsCreatedTaskName() {
        val builder = TaskGraphBuilder()
        val taskName = builder.registerTask {
            ConstantTask(ConstantTaskName("Q"), value = 1)
        }
        assertEquals("Q", taskName.id.value)
    }

    @Test
    fun readingDependencyResultInAnotherExecutionContextThrows() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 1) }
        lateinit var dependency: TaskDependency<NumberResult>
        val sum = builder.registerTask {
            dependency = dependOn(ConstantTaskName("P"))
            SumTask(SumTaskName("C"), listOf(dependency))
        }
        val executor = TaskExecutor(builder.build(), Mode.FAIL_FAST)
        executor.run(setOf(sum.id))

        val foreignContext = TaskGraphExecutionContext(NoopProblemReporter, NoopEventSink, DefaultTaskGraphExecutionUtils())
        val error = assertFailsWith<IllegalStateException> {
            context(foreignContext) { dependency.result }
        }
        assertEquals("Unknown dependency ${ConstantTaskName("P")}", error.message)
    }

    @Test
    fun readingDependencyLeakedToAnotherTaskThrows() = runTestWithMdc {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 1) }
        lateinit var dependency: TaskDependency<NumberResult>
        builder.registerTask {
            dependency = dependOn(ConstantTaskName("P"))
            SumTask(SumTaskName("C"), listOf(dependency))
        }
        val leaking = builder.registerTask {
            SumTask(SumTaskName("D"), listOf(dependOn(SumTaskName("C")), dependency))
        }
        val executor = TaskExecutor(builder.build(), Mode.FAIL_FAST)

        val error = assertFailsWith<TaskExecutor.TaskExecutionFailed> { executor.run(setOf(leaking.id)) }
        val cause = assertIs<IllegalStateException>(error.exception)
        assertEquals("Unknown dependency ${ConstantTaskName("P")}", cause.message)
    }

    @Test
    fun creatingDependencyAfterRegistrationThrows() {
        val builder = TaskGraphBuilder()
        builder.registerTask { ConstantTask(ConstantTaskName("P"), value = 1) }
        lateinit var leakedBuilder: TaskDependencyBuilder
        builder.registerTask {
            leakedBuilder = contextOf<TaskDependencyBuilder>()
            SumTask(SumTaskName("C"), emptyList())
        }
        val error = assertFailsWith<IllegalStateException> {
            leakedBuilder.dependOn(ConstantTaskName("P"))
        }
        assertEquals("Dependencies can only be created while a task is being registered", error.message)
    }

    @Test
    fun typedDependencyOnUnregisteredTaskFailsOnBuild() {
        val builder = TaskGraphBuilder()
        builder.registerTask {
            SumTask(SumTaskName("C"), listOf(dependOn(ConstantTaskName("P"))))
        }
        val error = assertFailsWith<UserReadableError> { builder.build() }
        assertEquals("Task 'TaskId(C)' depends on task 'TaskId(P)' which does not exist", error.message)
    }

    private fun directoryInUseException(): DirectoryInUseException =
        DirectoryInUseException(
            directory = Path("extracted-lib"),
            message = "the path 'extracted-lib\\lib.jar' is in use by another process",
            cause = FileSystemException("extracted-lib\\lib.jar"),
        )

    private val executed = mutableListOf<String>()
    private val runningTasksCount = AtomicInteger(0)
    private val maxParallelTasksCount = AtomicInteger(0)

    private fun testTaskName(name: String) = TestTaskName(name)

    private fun TaskGraphBuilder.registerTestTask(
        name: String,
        dependsOn: List<TestTaskName> = [],
        action: suspend () -> Unit = {},
    ): TaskName<TaskResult> = registerTask {
        dependsOn.forEach { val _ = dependOn(it) }
        TestTask(name, action)
    }

    private class TestTaskName(name: String) : ProjectTaskName<TaskResult>(name, name)

    private inner class TestTask(
        val name: String,
        val body: suspend () -> Unit = {},
    ): Task<TaskResult> {
        override val executionPool: ExecutionPool
            get() = ExecutionPool.IoIntensive

        override val taskName: TaskName<TaskResult>
            get() = testTaskName(name)

        context(executionContext: TaskGraphExecutionContext)
        override suspend fun run(): TaskResult {
            val currentTasksCount = runningTasksCount.incrementAndGet()
            maxParallelTasksCount.updateAndGet { max -> max(max, currentTasksCount) }
            try {
                synchronized(executed) {
                    executed.add(name)
                }
                body()
                return TestTaskResult(taskName)
            } finally {
                runningTasksCount.decrementAndGet()
            }
        }
    }

    private class TestTaskResult(val taskName: TaskName<TaskResult>) : TaskResult

    private class NumberResult(val value: Int) : TaskResult

    private class ConstantTaskName(name: String) : ProjectTaskName<NumberResult>(name, name)

    private class SumTaskName(name: String) : ProjectTaskName<NumberResult>(name, name)

    private inner class ConstantTask(
        override val taskName: ConstantTaskName,
        private val value: Int,
    ) : Task<NumberResult> {
        override val executionPool: ExecutionPool
            get() = ExecutionPool.IoIntensive

        context(executionContext: TaskGraphExecutionContext)
        override suspend fun run(): NumberResult {
            synchronized(executed) { executed.add(taskName.id.value) }
            return NumberResult(value)
        }
    }

    private inner class SumTask(
        override val taskName: SumTaskName,
        private val operands: List<TaskDependency<NumberResult>>,
    ) : Task<NumberResult> {

        override val executionPool: ExecutionPool
            get() = ExecutionPool.IoIntensive

        context(executionContext: TaskGraphExecutionContext)
        override suspend fun run(): NumberResult {
            synchronized(executed) { executed.add(taskName.id.value) }
            return NumberResult(operands.sumOf { it.result.value })
        }
    }

    private fun TaskExecutor(
        graph: TaskGraph,
        mode: Mode,
    ) = TaskExecutor(
        graph = graph,
        mode = mode,
        problemReporter = NoopProblemReporter,
        globalEventSink = NoopEventSink,
    )
}
