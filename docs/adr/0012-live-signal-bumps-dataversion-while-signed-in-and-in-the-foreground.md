# The live signal bumps DataVersion, and is open only while signed in and in the foreground — mirror of web issue #159

What another Account does — a mirrored Draft Transaction that arrives, changes or goes, a Contact link made or cut, a side turning Approved — reaches the open app without a manual refresh (ticket #96, web issue #159, web ADR-0040). The backend offers `GET /changes`, a Server-Sent Events stream authenticated with the bearer header, whose only event is a bare `changed` with no payload; a comment line every 20 s keeps it alive. The app holds that stream and, on each `changed`, bumps the same `DataVersion` a successful write bumps (ADR-0002). Every composed screen already re-fetches when `DataVersion` moves, so the signal needs no screen of its own and no mapping from events to data: the web bumps its cache clock (web ADR-0022) the same way. The event's content is never read.

## How the stream lives next to DataVersion

- **`ChangeStream`** (`data/api`) holds one connection and reads it line by line with OkHttp, not through Retrofit: Retrofit expects a body that ends, and the transport's write-bump interceptor must not see it (it is a GET, so it would not bump anyway). It counts a `changed` event once its blank line has arrived; keep-alive comments, other events and every `data` line are ignored.
- It uses **`ApiClient.streamingClient()`**: the transport's own client — same bearer interceptor, same connection pool — with a 60 s read timeout. The ordinary 20 s read timeout would race the 20 s keep-alive; no timeout at all would let a silently dead connection (a dropped Wi-Fi, a NAT that forgot it) hang forever. 60 s outlasts two missed keep-alives and still notices a dead one.
- **Reconnection** copies the web: a dropped or refused-by-5xx stream waits 1 s, doubling up to 30 s, and the wait starts over once a connection is up. When it is back it bumps once: whatever happened meanwhile was missed, and one re-read covers it. A 401 or 403 ends it — asking again with the same token will not help, and the next ordinary request or the next account check signs the app out.

## Its lifecycle

**`LiveSignal`** (`data/api`, one per process in `AppContainer`) opens the stream exactly while an Account is signed in **and** the app is in the foreground, and never holds more than one:

- **Signed in** comes from the auth state in `BudjetameApp`: `SignedIn` opens it, `SignedOut` (sign out, account deletion, a stored token the backend refused) closes it. `Checking`, the re-check after the Activity is re-created, leaves it alone.
- **Foreground** comes from `MainActivity.onStart`/`onStop`. A configuration change (a rotation) stops and restarts the Activity without leaving the foreground, so it leaves the stream alone. Quick Dictation's own Activity does not open it: a Draft it writes already bumps `DataVersion` through the transport.
- **Bumps on opening**: the first opening after a sign-in does not bump — the screens have only just loaded. Every later opening in the same sign-in (back from the background) bumps once, for the same reason a reconnection does.
- **A refused token** stops it until the next sign-in; going to the background and back does not retry it.

`LiveSignal` runs on the main dispatcher so its state is only touched from one thread; `ChangeStream` does its blocking I/O on `Dispatchers.IO`, and cancelling its coroutine cancels the OkHttp call, so a close is immediate.

## Considered Options

- **Keep the stream in the background, or a foreground service** — rejected: the spec has no notifications of any kind, and an app in the background has no composed screen to refresh. Coming back re-reads once instead.
- **Push (FCM)** — rejected for the same reason, and it would add a Google dependency and server work for a signal that only matters to an open app.
- **`ProcessLifecycleOwner` for the foreground** — not needed: `MainActivity` is the only Activity that shows the data, and its own start/stop says the same without a new dependency.
- **Polling** — rejected: it re-reads every screen on a timer whether anything changed or not, and still lags.
- **An okhttp-sse dependency** — unnecessary: the protocol used here is one event name and comment lines, read in a dozen lines.

## Consequences

- No notification, foreground service, WorkManager job or other background work is added.
- The acting Account's own other devices are not signalled (the backend's rule); its own writes bump through the transport as before.
- A rotation does not re-read; a trip to the background and back re-reads once.
- `ChangeStream` is covered against a MockWebServer serving an event stream (header, events, reconnection and backoff, 401/403, cancellation); `LiveSignal`'s lifecycle rules by JVM tests with a stand-in stream. No Gateway changed, so the androidTest fakes are untouched.
