package com.simplechat.app.ui.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure-JVM concurrency contract for the share/export runner added on top of
 * `OperationGate` (main e49c4a2's export protection, adapted to the pure-Kotlin
 * workflow-state controller).
 *
 * Only the request that still owns the gate may commit results, hints or clear
 * `busy`; a replaced/finished request's late result, error and `finally` are
 * all inert and cannot clear a newer busy flag or overwrite newer output.
 */
class ShareExportRunnerTest {
    private fun runnerFor(tools: MessageShareToolsController) = ShareExportRunner(tools)

    @Test
    fun beginIsSingleFlightAndRejectsOverlappingExports() {
        val tools = MessageShareToolsController()
        try {
            val runner = runnerFor(tools)
            val first = checkNotNull(runner.begin(ShareExportTask.COPY))
            assertEquals(ShareExportTask.COPY, runner.activeTask)
            assertTrue(tools.busy)
            assertTrue(runner.isActive(first))

            // A second export cannot start while the first owns the gate.
            assertNull(runner.begin(ShareExportTask.MARKDOWN))
            assertNull(runner.begin(ShareExportTask.COPY))
            assertEquals(ShareExportTask.COPY, runner.activeTask)
            assertTrue(tools.busy)

            assertTrue(runner.finish(first))
            assertFalse(tools.busy)
            assertNull(runner.activeTask)
            assertFalse(runner.isActive(first))
            assertFalse(runner.finish(first))

            // A fresh export starts only after the previous ticket was released.
            val second = checkNotNull(runner.begin(ShareExportTask.MARKDOWN))
            assertNotEquals(first, second)
            assertEquals(ShareExportTask.MARKDOWN, runner.activeTask)
            assertTrue(tools.busy)
            assertTrue(runner.finish(second))
            assertFalse(tools.busy)
        } finally {
            tools.close()
        }
    }

    @Test
    fun commitAndFailOnlyApplyToTheActiveOwnerAndBeginClearsOldHint() {
        val tools = MessageShareToolsController()
        try {
            val runner = runnerFor(tools)
            val first = checkNotNull(runner.begin(ShareExportTask.COPY))
            assertTrue(runner.commit(first) { tools.setHint("Copied") })
            assertEquals("Copied", tools.hint)
            assertTrue(runner.finish(first))
            assertEquals("Copied", tools.hint)

            // Starting a new export clears the previous hint.
            val second = checkNotNull(runner.begin(ShareExportTask.MARKDOWN))
            assertNull(tools.hint)
            assertTrue(tools.busy)

            // The finished request's late callbacks are inert.
            assertFalse(runner.commit(first) {
                tools.setHint("late copied")
                tools.showPreview(generatedWallpaper = true)
            })
            assertFalse(runner.fail(first, "late failure"))
            assertFalse(runner.finish(first))
            assertNull(tools.hint)
            assertFalse(tools.preview)
            assertTrue(tools.busy)
            assertEquals(ShareExportTask.MARKDOWN, runner.activeTask)
            assertTrue(runner.isActive(second))

            // The current owner may commit, and only the current owner clears busy.
            assertTrue(runner.commit(second) { tools.setHint("Saved") })
            assertEquals("Saved", tools.hint)
            assertTrue(runner.fail(second, "Share failed: disk full"))
            assertEquals("Share failed: disk full", tools.hint)
            assertTrue(runner.finish(second))
            assertFalse(tools.busy)
            assertNull(runner.activeTask)
            assertEquals("Share failed: disk full", tools.hint)
        } finally {
            tools.close()
        }
    }

    @Test
    fun replacementRevokesOldResultsErrorsAndFinally() {
        val tools = MessageShareToolsController()
        try {
            val runner = runnerFor(tools)
            val old = checkNotNull(runner.begin(ShareExportTask.COPY))
            var replacement = 0L
            var oldOnErrorCalled = false
            runBlocking {
                runner.execute(
                    requestId = old,
                    onError = {
                        oldOnErrorCalled = true
                        "old failed"
                    },
                ) { id ->
                    // The excerpt effect replaces the in-flight export while its
                    // block is still running.
                    replacement = runner.beginOrReplace(ShareExportTask.EXCERPT)
                    assertEquals(ShareExportTask.EXCERPT, runner.activeTask)
                    assertTrue(tools.busy)
                    assertNull(tools.hint)
                    assertFalse(runner.isActive(id))
                    assertFalse(runner.isActive(old))
                    assertTrue(runner.isActive(replacement))

                    // The replaced request cannot commit results or hints.
                    assertFalse(runner.commit(id) {
                        tools.setHint("stale copy")
                        tools.showPreview(generatedWallpaper = true)
                    })
                    assertNull(tools.hint)
                    assertFalse(tools.preview)
                    throw IllegalStateException("late failure")
                }
            }
            // The stale onError callback is not even evaluated, its hint is not
            // committed, and its late finally did not clear the new busy flag.
            assertFalse(oldOnErrorCalled)
            assertNull(tools.hint)
            assertFalse(tools.preview)
            assertTrue(tools.busy)
            assertEquals(ShareExportTask.EXCERPT, runner.activeTask)
            assertTrue(runner.isActive(replacement))

            // The replacement owner still commits and finishes normally.
            assertTrue(runner.commit(replacement) {
                tools.setHint("Saved")
                tools.showPreview(generatedWallpaper = true)
            })
            assertEquals("Saved", tools.hint)
            assertTrue(tools.preview && tools.generatedWallpaper)
            assertTrue(runner.finish(replacement))
            assertFalse(tools.busy)
            assertNull(runner.activeTask)
            assertFalse(runner.finish(old))
        } finally {
            tools.close()
        }
    }

    @Test
    fun executeCommitsOnlyWhileActiveAndAlwaysReleasesItsOwnBusy() {
        val tools = MessageShareToolsController()
        try {
            val runner = runnerFor(tools)
            runBlocking {
                val id = checkNotNull(runner.begin(ShareExportTask.IMAGES))
                runner.execute(
                    requestId = id,
                    onError = { "Share failed: ${it.message}" },
                ) { ticket ->
                    assertTrue(runner.isActive(ticket))
                    runner.commit(ticket) { tools.showPreview(generatedWallpaper = true) }
                }
                assertTrue(tools.preview && tools.generatedWallpaper)
                assertNull(tools.hint)
                assertFalse(tools.busy)
                assertNull(runner.activeTask)
            }

            runBlocking {
                val id = checkNotNull(runner.begin(ShareExportTask.IMAGES))
                runner.execute(
                    requestId = id,
                    onError = { "Share failed: ${it.message}" },
                ) {
                    throw IllegalStateException("no space")
                }
                assertEquals("Share failed: no space", tools.hint)
                assertFalse(tools.busy)
                assertNull(runner.activeTask)
            }
        } finally {
            tools.close()
        }
    }

    @Test
    fun cancellationRethrowsAndReleasesAnActiveTicket() {
        val tools = MessageShareToolsController()
        try {
            val runner = runnerFor(tools)
            val id = checkNotNull(runner.begin(ShareExportTask.IMAGES))
            try {
                runBlocking {
                    runner.execute(
                        requestId = id,
                        onError = { "should not commit" },
                    ) {
                        throw CancellationException("cancelled")
                    }
                }
                fail("expected cancellation to propagate")
            } catch (_: CancellationException) {
                // Expected: cancellation is rethrown, not turned into a hint.
            }
            assertNull(tools.hint)
            assertFalse(tools.busy)
            assertNull(runner.activeTask)
            assertFalse(runner.isActive(id))
        } finally {
            tools.close()
        }
    }

    @Test
    fun restoredBusyStateDoesNotDeadlockAFreshRunner() {
        // A controller restored mid-export keeps busy=true, while the new
        // composition's runner starts with an idle gate. A fresh export must be
        // able to acquire a ticket and clear the stale busy/hint state.
        val tools = MessageShareToolsController(
            """{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
        )
        try {
            assertTrue(tools.busy)
            assertEquals("Saved", tools.hint)
            val runner = runnerFor(tools)
            val id = checkNotNull(runner.begin(ShareExportTask.MARKDOWN))
            assertTrue(tools.busy)
            assertNull(tools.hint)
            assertTrue(runner.isActive(id))
            assertTrue(runner.finish(id))
            assertFalse(tools.busy)
            assertNull(runner.activeTask)
        } finally {
            tools.close()
        }
    }
}
