package com.budjetame.android.data.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import java.io.IOException

/**
 * The live signal (issue #96, web #159, ADR-0012): one Server-Sent Events
 * stream, `GET /changes`, that says "something changed" when another
 * Account made or cut a Contact link with this one or touched one of its
 * Drafts. The event carries nothing and its content is never read: it bumps
 * the same [DataVersion] a local write bumps (ADR-0002), and every composed
 * screen re-fetches its own data as usual. It is not a notification.
 *
 * [run] holds the stream until its coroutine is cancelled (background, sign
 * out) or the server refuses the token (401/403), which asking again will
 * not fix. A dropped stream reconnects on its own, waiting 1 s, doubling up
 * to 30 s, as the web does, and bumps once when it is back: whatever
 * happened meanwhile was missed, so one re-read covers it.
 *
 * [client] must be the transport's [ApiClient.streamingClient]: it sends
 * the bearer header, and its read timeout outlasts the server's 20 s
 * keep-alive comment.
 */
class ChangeStream(
    private val client: OkHttpClient,
    baseUrl: String,
    private val onChanged: () -> Unit = DataVersion::bump,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val firstRetryDelayMs: Long = 1_000,
    private val maxRetryDelayMs: Long = 30_000,
) {
    private val request = Request.Builder()
        .url(baseUrl.trimEnd('/') + "/changes")
        .header("Accept", "text/event-stream")
        .get()
        .build()

    /** Hold the stream. [bumpOnConnect]: bump once when the first connection
     * is up — the app is back from the background and missed what happened
     * meanwhile. The first connection after sign-in does not bump: the
     * screens have only just loaded. Returns only on 401/403. */
    suspend fun run(bumpOnConnect: Boolean = false) {
        var bumpWhenUp = bumpOnConnect
        var retryDelay = firstRetryDelayMs
        while (true) {
            when (connectOnce(bumpWhenUp)) {
                Outcome.REFUSED -> return
                Outcome.CONNECTED -> retryDelay = firstRetryDelayMs
                Outcome.FAILED -> Unit
            }
            bumpWhenUp = true
            sleep(retryDelay)
            retryDelay = minOf(retryDelay * 2, maxRetryDelayMs)
        }
    }

    private enum class Outcome { CONNECTED, FAILED, REFUSED }

    /** One connection, read to its end. Cancelling the caller cancels the
     * call, which unblocks the read at once. */
    private suspend fun connectOnce(bumpWhenUp: Boolean): Outcome = coroutineScope {
        val call = client.newCall(request)
        val canceller = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        var connected = false
        try {
            runInterruptible(Dispatchers.IO) {
                call.execute().use { response ->
                    when {
                        response.code == 401 || response.code == 403 -> Outcome.REFUSED
                        !response.isSuccessful -> Outcome.FAILED
                        else -> {
                            connected = true
                            if (bumpWhenUp) onChanged()
                            readEvents(response.body.source())
                            Outcome.CONNECTED
                        }
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            // Offline, a proxy timeout, a server restart: all the same — try
            // again. A stream that was up before it dropped starts the
            // backoff over.
            if (connected) Outcome.CONNECTED else Outcome.FAILED
        } finally {
            canceller.cancel()
        }
    }

    /** Read the body to its end, bumping on each `changed` event once its
     * blank line has arrived. Comments (the keep-alives), other events and
     * every `data` line are ignored. */
    private fun readEvents(source: BufferedSource) {
        var changed = false
        while (true) {
            val line = source.readUtf8Line() ?: return
            if (line.isEmpty()) {
                if (changed) onChanged()
                changed = false
            } else if (CHANGED_LINE.matches(line)) {
                changed = true
            }
        }
    }

    private companion object {
        val CHANGED_LINE = Regex("""^event:\s*changed\s*$""")
    }
}
