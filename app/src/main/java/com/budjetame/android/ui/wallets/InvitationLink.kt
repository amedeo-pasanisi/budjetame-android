package com.budjetame.android.ui.wallets

import java.net.URLEncoder

/*
 * A Contact Wallet's invitation link (issue #92, web #155): the web host's
 * `/join` path with the token as `invite` — the web's invitationLink.ts.
 * The phone only hands the link out: whoever opens it accepts it in the
 * browser, on the web join flow (no App Link, no in-app join step).
 */

/** The link to send for an invitation token. */
fun invitationLink(webOrigin: String, token: String): String =
    "$webOrigin/join?invite=${URLEncoder.encode(token, Charsets.UTF_8.name())}"

/** The web host serving the API at [apiBaseUrl] (`https://host/api/`):
 * the backend and the web app share one origin. */
fun webOriginOf(apiBaseUrl: String): String =
    apiBaseUrl.trimEnd('/').removeSuffix("/api")
