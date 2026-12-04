package com.budjetame.android.data.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * When the live signal's stream is open (issue #96, ADR-0012): exactly while
 * an Account is signed in and the app is in the foreground — one stream,
 * never more. It closes on sign out and when the app goes to the
 * background; back in the foreground it reopens and bumps DataVersion once,
 * since whatever happened meanwhile was missed. A first opening after a
 * sign-in does not bump: the screens have only just loaded. A stream the
 * server refused (401/403) stays closed until the next sign-in.
 *
 * Nothing runs while the app is in the background: no notification, no
 * foreground service, no background work.
 *
 * Called from the main thread only (MainActivity for the foreground, the
 * auth state for the sign-in), with a [scope] on the main dispatcher, so
 * its state is never touched from two threads; the stream does its own I/O
 * off the main thread.
 *
 * @param stream [ChangeStream.run]: holds the stream until cancelled, and
 *   returns only when the server refused the token.
 */
class LiveSignal(
    private val scope: CoroutineScope,
    private val stream: suspend (bumpOnConnect: Boolean) -> Unit,
) {
    private var signedIn = false
    private var foreground = false

    /** This sign-in has had a stream before: the next opening bumps. */
    private var openedBefore = false

    /** The server refused this sign-in's token. */
    private var refused = false

    private var job: Job? = null

    fun setSignedIn(value: Boolean) {
        if (value == signedIn) return
        signedIn = value
        openedBefore = false
        refused = false
        update()
    }

    fun setForeground(value: Boolean) {
        if (value == foreground) return
        foreground = value
        update()
    }

    private fun update() {
        val wanted = signedIn && foreground && !refused
        val running = job?.isActive == true
        if (wanted && !running) {
            val bump = openedBefore
            openedBefore = true
            job = scope.launch {
                stream(bump)
                // Returning means the token was refused; cancelling throws past this.
                if (isActive) refused = true
            }
        } else if (!wanted && running) {
            job?.cancel()
            job = null
        }
    }
}
