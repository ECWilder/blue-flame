# Assistant screen capture on Android 13+

What it takes for this app to read the screen when the assistant gesture fires, why the
platform's own assist API does not deliver on every device, and how to verify each step on a
real handset. Written after a day of device work on a OnePlus running ColorOS/OxygenOS 17
(Android 17, SDK 37).

## The intent

The user holds the power button or swipes the corner, and the text on screen arrives in the
composer, staged for them to send. Not auto-sent: the captured screen is parked and the user
presses send themselves.

## Attempt 1: the assist API (`VoiceInteractionSession`)

The documented path. Implement `VoiceInteractionSessionService` + `VoiceInteractionSession`,
declare `supportsAssist="true"`, and receive the hierarchy in `onHandleAssist`.

Three faults stacked here, each invisible under the one before it:

1. **`onShow()` launched the app and called `finish()`.** The framework delivers the structure
   *after* `onShow` returns, and `finish` nulls the session, so every later callback returned at
   `if (mSession == null) return;` — silently. Fix: launch in `onShow`, `finish()` in the callback,
   with a fallback timer.
2. **The gesture's show request carried no `SHOW_WITH_ASSIST`** (`flags=4`,
   `SHOW_SOURCE_ASSIST_GESTURE` only), so the framework deliberately handed over nulls. Fix: the
   session requests it itself. On recent Android, `SHOW_WITH_ASSIST` alone still starts a session
   *without* screen content; `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT = 256` must ride alongside
   it. That constant postdates some compile SDKs, so reference it as a literal.
3. **Nothing logged**, so every failure looked identical. Fix: stamp a build tag into every report
   (a `.dev` version string reads the same for every build) and park failure text somewhere that
   survives the 3-second toast.

With all three fixed, the callbacks fire, the loop is gone, and the request is **accepted** — and
the answer is an empty band in about 5 ms, with no error.

### Why: the OEM takes the content first

On ColorOS, the gesture-handle long press is handled by the OEM's own screen-recognition service,
not by the assistant framework, and the platform permits only one voice-interaction service at a
time. The content is claimed before a third-party session is given anything, while the request
still looks accepted. Community work in this space (an LSPosed module that patches exactly this
behavior) documents it as "OEM screen recognition: ColorOS keeps handling the gesture-handle long
press" with an option to stop pre-binding that service.

**This is not fixable from inside an app.** The published fix is a framework patch, i.e. root.
On an unrooted device, the assist API is a dead end for third-party screen context no matter which
flags or settings are used.

The assist path is also imperfect where it *does* work: Jetpack Compose virtual nodes report `0`
for left/top/width/height through `AssistStructure` (google issuetracker 263870891), so assist apps
cannot locate Compose content. Fixed per-app by updating Compose, not by the assistant.

## Attempt 2: an `AccessibilityService` (what works)

Declare a service with `android.permission.BIND_ACCESSIBILITY_SERVICE`, an intent-filter for
`android.accessibilityservice.AccessibilityService`, and a config with
`canRetrieveWindowContent="true"`. Read `rootInActiveWindow` on demand.

This is the ecosystem's standard route, not a workaround: Tasker and AutoInput read on-screen text
through `AccessibilityNodeInfo`, Automate dumps it as XML, and commercial AI assistants describe the
same model (read only when the user triggers a feature, never continuously, nothing stored beyond
the session).

Design rules that follow from that, all implemented here:

- **On demand only.** Subscribe to one event type because the platform requires one, then ignore
  every event. The service never streams and never reads on its own initiative.
- **One snapshot per invocation, taken at the gesture**, inside the session's own `onShow`, before
  anything of this app can be brought forward. Reading later loses a race that is easy to lose: the
  session our own `show()` call creates re-enters `onShow` with `flags=0`, and if that path launches
  the app, the foreground window is then this app and a late read returns **our own conversation**.
  Hold the early text process-wide (the second session is a different instance), consume it once, and
  prefer it over any later read.
- **Skip `isPassword` subtrees wholesale** rather than trusting platform redaction.
- **Write nothing down.** Stage into the composer; the text leaves the device only when the user
  presses send.
- **Reuse the same text pipeline as the assist path** (dedupe, cap, prompt block) so both sources
  produce identical output for identical screens.

### Enabling it: the sideloading wall

Android 13+ blocks accessibility services for apps not installed from a store:

> "App was denied access. Access to this permission can put your personal and financial info at
> risk."

The warning is generally correct, in the general case. The user path out of it:

1. Settings → App Management (or Apps) → App list → the app
2. three-dot menu → **Allow restricted settings** (device auth confirmation)
3. Settings → Accessibility → **Downloaded apps** → the service → On

The service appears under *Downloaded apps* with the manifest `android:label`. Do not enable it on
the user's behalf over ADB: that toggle *is* the informed-consent step.

## Verifying each step on a device

- **A green build proves compilation, not presence.** Search the DEX for the new log strings. Debug
  APKs are not reproducible and land on near-identical byte sizes, so compare digests and DEX
  strings, never size.
- **Manifest strings are UTF-16LE** in the AXML string pool. An ASCII byte search for
  `BIND_ACCESSIBILITY_SERVICE` over the APK will miss it; search for the UTF-16LE encoding, or read
  the declaration back with `dumpsys package <pkg> | grep -A3 AccessibilityService`.
- **`cmd accessibility list services` does not exist on every OEM** (ColorOS: `Unknown command:
  list`). An empty grep over its output is a false negative, not absence. Use
  `settings get secure enabled_accessibility_services` and `dumpsys accessibility` instead, both of
  which name bound services and their capabilities.
- **Confirm which build is installed**: `dumpsys package <pkg> | grep lastUpdateTime`. A debug
  package's version string rarely changes between builds.
- **Debug builds are `run-as` readable**, which is how you read the app's own persisted state to
  predict what it will do (`run-as <pkg> cat files/server_store.json`).

## Launching into the right conversation

Captured text that lands in a *new* chat is a different bug with the same symptom family. Two
Android facts to know:

- A "restore last session" preference typically covers a **cold start** only. A launch that uses
  `FLAG_ACTIVITY_CLEAR_TOP` re-enters the running app through `onNewIntent`, and that path never
  consults it.
- The app may already have a session-targeting launch path for its notification replies. Reuse it
  rather than inventing one: name the session explicitly in the launch intent, and the same routing
  that a notification tap uses (`onCreate` *and* `onNewIntent`) will open the right conversation.
  Prefer the **scoped** variant where one exists: it waits for the app's auth store to reach ready
  before navigating. The unscoped variant navigates immediately, and that navigation is dropped while
  the app is still starting, so the user lands on a fresh draft even though the session id was
  correct.
- Do not launch the app while an assist request is in flight. The request is dispatched against the
  focused activity, so this app becoming top is itself what makes the request come back empty. Wait
  for the answer, and let the timeout open the app.

## Verified end to end

Device log from the first working press, in order, with the numbers it produced:

```
session shown, flags=4                        <- the gesture
screen reader: 335 lines -> 3996 chars        <- read at the gesture, before any launch
waiting for the screen we asked for           <- no early launch stealing the screen
attempt ending without data                   <- the timeout, as designed
screen reader staged 4251 chars               <- the early read, staged into the composer
opening the last chat session, not a fresh draft
```

3,996 characters is the 4,000 cap doing its job. Three consecutive presses took the
session-targeted launch branch and none took the fallback. The staged text landed in the
conversation the user was already in, and nothing was auto-sent.

Verify by reading the app's own store for the last-opened session id, then confirm from the device
log that the launch took the session-targeted branch rather than the fallback.

## Sources

- <https://developer.android.com/training/articles/assistant> — assist API and its user-facing
  screen-content settings
- <https://developer.android.com/reference/android/accessibilityservice/AccessibilityService> —
  window content retrieval
- <https://issuetracker.google.com/issues/263870891> — Compose nodes and assist apps
- <https://github.com/Andrea-lyz/ColorOS-Assistant-Restore/blob/main/README_EN.md> — ColorOS
  gesture/OEM screen-recognition behavior
- <https://github.com/Nielk74/coloros-swipe-launcher> — ColorOS gesture internals
- <https://github.com/termux/termux-api/issues/828> — accessibility as the practical route
