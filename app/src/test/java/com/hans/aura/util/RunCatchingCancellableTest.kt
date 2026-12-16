package com.hans.aura.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RunCatchingCancellableTest {

    @Test
    fun `returns success result`() {
        val result = runCatchingCancellable { 42 }
        assertTrue(result.isSuccess)
        assertEquals(42, result.getOrNull())
    }

    @Test
    fun `returns failure result for regular exceptions`() {
        val failure = IllegalStateException("boom")
        val result = runCatchingCancellable { throw failure }
        assertTrue(result.isFailure)
        assertSame(failure, result.exceptionOrNull())
    }

    @Test
    fun `rethrows cancellation exception`() {
        val cancelled = CancellationException("cancelled")
        val thrown = assertThrows(CancellationException::class.java) {
            runCatchingCancellable { throw cancelled }
        }
        assertSame(cancelled, thrown)
    }

    @Test
    fun `rethrows coroutine cancellation from suspend block`() = runTest {
        var ranAfterBlock = false
        val job = launch {
            runCatchingCancellable {
                delay(1_000)
            }
            ranAfterBlock = true
        }
        advanceTimeBy(100)
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(ranAfterBlock)
    }
}
