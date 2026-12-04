package com.budjetame.android.data.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the live signal's stream is open (issue #96, ADR-0012): only while
 * signed in and in the foreground, reopened with one bump on return. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveSignalTest {

    /** A stand-in for [ChangeStream.run]: records each opening's
     * `bumpOnConnect`, and how many are open now. */
    private class FakeStream {
        val openings = mutableListOf<Boolean>()
        var open = 0
        var refuse = false

        suspend fun run(bumpOnConnect: Boolean) {
            openings += bumpOnConnect
            if (refuse) return
            open++
            try {
                awaitCancellation()
            } finally {
                open--
            }
        }
    }

    private fun runSignal(block: suspend (LiveSignal, FakeStream) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            val stream = FakeStream()
            block(LiveSignal(backgroundScope, stream::run), stream)
        }

    @Test
    fun `it is not opened while signed out, even in the foreground`() = runSignal { signal, stream ->
        signal.setForeground(true)
        assertEquals(emptyList<Boolean>(), stream.openings)
    }

    @Test
    fun `signed in and in the foreground it holds one stream, without a bump`() = runSignal { signal, stream ->
        signal.setForeground(true)
        signal.setSignedIn(true)
        signal.setSignedIn(true)
        signal.setForeground(true)
        assertEquals(listOf(false), stream.openings)
        assertEquals(1, stream.open)
    }

    @Test
    fun `it closes in the background and reopens with one bump on return`() = runSignal { signal, stream ->
        signal.setSignedIn(true)
        signal.setForeground(true)
        signal.setForeground(false)
        assertEquals(0, stream.open)
        signal.setForeground(true)
        assertEquals(listOf(false, true), stream.openings)
        assertEquals(1, stream.open)
    }

    @Test
    fun `it closes on sign out and the next sign-in opens it fresh`() = runSignal { signal, stream ->
        signal.setForeground(true)
        signal.setSignedIn(true)
        signal.setSignedIn(false)
        assertEquals(0, stream.open)
        signal.setForeground(false)
        signal.setForeground(true)
        assertEquals(listOf(false), stream.openings)
        signal.setSignedIn(true)
        assertEquals(listOf(false, false), stream.openings)
    }

    @Test
    fun `a refused token stops it until the next sign-in`() = runSignal { signal, stream ->
        stream.refuse = true
        signal.setForeground(true)
        signal.setSignedIn(true)
        signal.setForeground(false)
        signal.setForeground(true)
        assertEquals(listOf(false), stream.openings)
        stream.refuse = false
        signal.setSignedIn(false)
        signal.setSignedIn(true)
        assertEquals(listOf(false, false), stream.openings)
        assertEquals(1, stream.open)
    }
}
