package com.budjetame.android.data.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The live signal's stream (issue #96, ADR-0012) against a MockWebServer
 * serving `GET /api/changes` as Server-Sent Events. */
class ChangeStreamTest {

    private lateinit var server: MockWebServer
    private val bumps = AtomicInteger(0)
    private val waits = mutableListOf<Long>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun stream(token: String? = "secret-token") = ChangeStream(
        client = ApiClient(server.url("/api/").toString()) { token }.streamingClient(),
        baseUrl = server.url("/api/").toString(),
        onChanged = { bumps.incrementAndGet() },
        sleep = { ms -> synchronized(waits) { waits += ms } },
    )

    private fun events(body: String) =
        MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)

    /** A connection whose headers never arrive: the stream stays waiting on it. */
    private fun hold() = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met in time" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `the stream asks for the changes with the bearer header`() = runBlocking {
        server.enqueue(hold())
        val job = launch(Dispatchers.IO) { stream().run() }
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        job.cancelAndJoin()
        assertEquals("/api/changes", request.path)
        assertEquals("GET", request.method)
        assertEquals("Bearer secret-token", request.getHeader("Authorization"))
        assertEquals("text/event-stream", request.getHeader("Accept"))
    }

    @Test
    fun `each changed event bumps once and nothing else does`() = runBlocking {
        server.enqueue(
            events(
                ": connected\n\n" +
                    "event: changed\ndata:\n\n" +
                    ": keep-alive\n\n" +
                    "event: other\ndata: changed\n\n" +
                    "event: changed\r\ndata: {\"ignored\": true}\r\n\r\n",
            ),
        )
        server.enqueue(hold())
        val job = launch(Dispatchers.IO) { stream().run() }
        waitUntil { server.requestCount >= 2 }
        job.cancelAndJoin()
        assertEquals(2, bumps.get())
    }

    @Test
    fun `the first connection does not bump unless asked to`() = runBlocking {
        server.enqueue(events(": connected\n\n"))
        server.enqueue(hold())
        val job = launch(Dispatchers.IO) { stream().run(bumpOnConnect = false) }
        waitUntil { server.requestCount >= 2 }
        job.cancelAndJoin()
        assertEquals(0, bumps.get())
    }

    @Test
    fun `a connection reopened from the background bumps once`() = runBlocking {
        server.enqueue(events(": connected\n\n"))
        server.enqueue(hold())
        val job = launch(Dispatchers.IO) { stream().run(bumpOnConnect = true) }
        waitUntil { server.requestCount >= 2 }
        job.cancelAndJoin()
        assertEquals(1, bumps.get())
    }

    @Test
    fun `a dropped stream reconnects and bumps once when it is back`() = runBlocking {
        server.enqueue(events(": connected\n\n"))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(events(": connected\n\n"))
        server.enqueue(hold())
        val job = launch(Dispatchers.IO) { stream().run() }
        waitUntil { server.requestCount >= 4 }
        job.cancelAndJoin()
        // The first drop and the refused retry make one gap; one re-read
        // on each successful reconnection covers it.
        assertEquals(1, bumps.get())
    }

    @Test
    fun `reconnection backs off from 1 s doubling to 30 s and resets once connected`() = runBlocking {
        repeat(7) { server.enqueue(MockResponse().setResponseCode(502)) }
        server.enqueue(events(": connected\n\n"))
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(hold())
        val job = launch(Dispatchers.IO) { stream().run() }
        waitUntil { server.requestCount >= 10 }
        job.cancelAndJoin()
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 1_000L, 2_000L),
            synchronized(waits) { waits.toList() },
        )
    }

    @Test
    fun `a refused token stops the stream for good`() = runBlocking {
        for (status in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(status))
            withTimeout(5_000) { stream().run() }
        }
        assertEquals(2, server.requestCount)
        assertEquals(0, bumps.get())
    }

    @Test
    fun `cancelling closes an open stream at once`() = runBlocking {
        // A body still arriving, one byte every 10 s: the stream is reading it.
        server.enqueue(events(": connected\n\n: keep-alive\n\n").throttleBody(1, 10, TimeUnit.SECONDS))
        val job = launch(Dispatchers.IO) { stream().run() }
        waitUntil { server.requestCount >= 1 }
        Thread.sleep(100)
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `the stream's read timeout outlasts the server's 20 s keep-alive`() {
        val client = ApiClient(server.url("/api/").toString()) { null }.streamingClient()
        assertTrue(client.readTimeoutMillis == 0 || client.readTimeoutMillis > 20_000)
    }
}
