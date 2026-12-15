# Dev build — bug list

Living list for the Hermes Dev fork (`com.m57.hermescontrol.dev`). Grounded in evidence from the
device, not from memory: every entry names where it was observed. Shareable-safe — no names, no
addresses, no tokens.

Updated 2026-12-15.

| # | bug | evidence | cause | status |
|---|---|---|---|---|
| 1 | Assistant screen capture never arrives | `logcat -s HermesAssistant`: `session shown, flags=4`, then nulls | the gesture's show request carries no `SHOW_WITH_ASSIST`, so the platform fires `doHandleAssistWithoutData` — deliberate nulls, by design | open — see 2 |
| 2 | Self-request loops, 865 sessions per press | one press → 865 `session shown` lines in a burst; heap dump shows 497 `AssistantSession` refs and **2,242 live copies** of one message string, 74 MB | `show(Bundle(), SHOW_WITH_ASSIST)` creates a **new session**; its `onShow` again lacks the flag, and a per-instance guard resets with each new instance | **fixed** — process-wide 15 s debounce (`companion object`) |
| 3 | Diagnostic spam | owner: *"it spams the fuck out of me"*; composer held ~10 repeated diagnostic lines | every branch staged its own line, and the composer lane **appends**; toasts multiplied while 2 looped | partly fixed — one line per invocation now; toasts still fire per branch |
| 4 | `Attachment too large` resurfaces forever | pops up "randomly" minutes apart; `ChatViewModel.kt:5077` (10 MB cap), `:5072` relays the gateway cap (`web_routers/uploads.py:41`) | a 74 MB heap dump sits in the attachment queue, is refused, and **retries on every reconnect** | open |
| 5 | Dev app reconnects constantly | app's own log: `Already connected — skipping`; gateway sees only loopback peers | the app's profile SSH-tunnels through a second machine to reach a loopback address (`ssh_known_hosts` sits next to the profile), so any hiccup in that chain drops it | open — fix scoped |
| 6 | `session.usage` refused, shown as a chat banner | `JsonRpcError(-32601, unknown method: session.usage)` | a first-connection race: before the `session_authority` event lands, the app asks by the wrong name; the refusal is rendered as a card instead of being swallowed | open — one tolerance check, precedented twice in the same codebase |
| 7 | Permanent "update available" that isn't ours | `AppUpdateChecker.kt:170` points at the upstream repo; build reports `1.0-dev-dev` | version string is numerically below upstream's forever, so the nag never clears — and accepting it installs *upstream's* APK, not this fork's | open — one line |
| 8 | 194 MB of heap dumps on the gateway host | `~/.hermes-mobile-uploads`, root disk ~86 % | dumps land in the upload queue and are never pruned | housekeeping |

## Notes worth keeping

- **The 10 MB cap is a real wall, not a bug.** The bug is the *retry*: a refusal that cannot change
  by waiting should be terminal and silent after its first report.
- **Bug 4 and bug 5 feed each other.** The reconnects are what make the refusal "random": every
  reconnect re-offers the queued file. Fixing the connection path removes most of the popups even
  before the queue logic is touched.
- **Bug 1 is the actual goal.** 2, 3, 4 and 5 are all things the work to fix 1 walked through, and
  three of them were introduced by that work.
- **Bug 2's lesson generalises:** any guard that protects a *platform* call must survive session,
  activity or process recreation. A field on an object the framework recreates guards nothing.
- **Bug 3's lesson generalises:** a diagnostic channel that writes into the user's own input surface
  must be one line per attempt, and must have a ceiling, or a loop turns it into a flood.
