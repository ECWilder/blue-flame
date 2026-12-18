# Build / install tracker (Adora's phone)

Track exactly which build is on the device and which is built-and-available.
Update this whenever a new build is sideloaded, so we always know what the
phone is running and what we have ready for it.

## Currently installed on the device (re-verified over adb 2026-12-15 12:44 MST)

Two packages, side by side.

- **`com.m57.hermescontrol` — versionName `5.1.1`** (production, no `.dev` suffix).
  Source: maker's F-Droid channel; `lastUpdateTime 2026-12-14 09:41:59`. **This entry
  previously claimed 3.7.1 and was stale** — the F-Droid app auto-updates, so the tracker
  lagged what the phone actually runs. Verified over adb today. It is the package holding
  the Android ASSISTANT role (`settings get secure assistant` →
  `com.m57.hermescontrol/.assistant.AssistantService`).
- **`com.m57.hermescontrol.dev` — versionName `1.0-dev-dev`**, our fork debug build,
  `lastUpdateTime 2026-12-15 12:44:06`, installed by adb over the previous `.dev` build.
  Installs alongside production; does not overwrite it.
- **Note:** the device has still NOT been switched to a fork build as its *daily driver*.
  The `.dev` package is present for testing the assistant work; production stays the
  F-Droid release until Adora says otherwise.

## Built and available (not yet installed)

### `v5.2.0-nar.28` — 2026-12-17 (PUBLISHED as Latest, INSTALL PENDING)

The assistant gesture becomes a setting, and barge-in gets the fix it never actually had.

- **Barge-in was impossible, not mistuned.** The capture callback feeds the level meter for every
  frame, but `onLevel` returned early while `speaking` — so `bargeInRun` could never be incremented
  and the gate never reached its threshold. The nar.27 sustained gate was correct in intent and
  unreachable in practice. Fixed by measuring the hold in wall-clock (`bargeInHoldMs = 160`) instead
  of a raw frame count, so the same code means the same amount of audio on a device whose capture
  cadence differs from `frameMs`. Audio chunks are still dropped during playback, so our own TTS is
  never submitted as her speech.
- **Cancellation is no longer an error.** `speak()` caught every `Exception` and reported
  `e.message` — so a barge-in, a replacement reply, or a screen rotation (which tears down the
  speech job) put a raw `StandaloneCoroutine was cancelled` in front of her. `CancellationException`
  is now caught first, logged at info, and rethrown.
- **`AssistantGestureAction`** — the long-press gesture branches instead of always opening the last
  chat: resume-last-and-call (default), new-chat-and-call, the one-shot question panel, or plain open.
  The live-call paths route through `MainActivity` into the chat screen's own lifecycle so audio
  focus, mute and hang-up behave exactly as the in-chat call button. A deferred request in
  `ChatVoiceLiveDelegate` honours a gesture that arrives before engine status has loaded, instead of
  silently doing nothing.
- **Settings:** new `AssistantGestureSection` under Settings → Behaviour → *Assistant Gesture*, a
  single radio picker. Stored by enum name, so reordering the enum cannot silently change a saved
  choice, and an unknown value falls back to the default rather than throwing.

**Verification.** First-pass CI compile, no errors, on a nine-file change.
`Assemble debug APK` succeeded; run `50191337239` on `Septa-Serpenta-Seraph/hermes-mobile-build`,
commit `746dfeec`.

sha256 `abb54681669f625127e61f92bdf985e83c83e9edff6575b520ca5eb92f3a0184`, 93,572,714 bytes —
identical in the CI artifact and in the published release (checked both, same digest).

In-APK checks (dex literals and `resources.arsc`, both stores, since the two kinds of change land in
different places): ` frames (~`, `ms) at `, `speech stream cancelled after` present; `frames at `
absent, proving the old no-wall-clock call site is gone rather than duplicated. All four settings
labels present in the resource table.

**Not yet done:** installed on the device (adb wireless was refused while the phone was off the
desk — that port only opens when wireless debugging is toggled), and field-tested. Barge-in needs
her ears, not a diff. Install via the in-app updater: the release is Published and marked Latest.

### Live voice, `v5.2.0-nar.26` — 2026-12-17 (INSTALLED, working)

The chained live call works end to end: greeting out loud, her speech transcribed and handed to
Hermes as a normal turn, reply spoken back. Three fixes after nar.23, each found on the device:

- **nar.24** — instrumentation at every stage (tag `NarusyaLive`), capture callbacks wrapped so a
  throw cannot kill the audio thread, and an adaptive VAD floor replacing a hardcoded 0.06 that
  could never fire on quiet phone speech.
- **nar.25** — the WAV header was byte-reversed (`putInt(0x52494646)` little-endian writes `FFIR`);
  tags are now literal bytes, verified with ffprobe. And chained calls select SPEAKER after audio
  focus, because `CallAudioRoute.EARPIECE` is the platform default and made the greeting inaudible
  (device telemetry: `UsingDevice#1`, `TotalTime#3627`).
- **nar.26** — barge-in threshold 0.18 → 0.06; her speech sits at 0.06-0.28, so a raised-voice gate
  never cut speech.

sha256 nar.26 `6e28cbbea5c7903a42eda8f8a61fa688d0e7ed9cdc445c454b26b5a142d91bdd`, 93,550,846 bytes.

### Chained live voice, `v5.2.0-nar.23` — 2026-12-17 (PUBLISHED + VERIFIED, not installed)

A live voice call served by our own gateway at last, with no vendor engine: the transport listens,
transcribes, hands the words to Hermes, and speaks the reply in azelma off the local GPU. The button
had been hidden by **four independent gates** — see `hermes-mobile-fork-build` for all four and for
the transcription endpoint contract.

- **Release:** `v5.2.0-nar.23`, published 2026-12-17T08:36:13Z on `Septa-Serpenta-Seraph/hermes-mobile`.
  Releases land on the **source** repo; querying the build mirror returns nothing.
- **APK:** `hermes-dev-5.2.0-nar.23.apk` — 93,550,846 bytes,
  sha256 `7089437992d2434e769b6fb5dd85c8bc179ca86ae85d76792e5599083a9806a4`
- **Build:** mirror run `50011035208`, `success`; commit `2619bbb8`. This was the first compile of the
  new transport, done entirely by CI — the local toolchain has no Kotlin compiler at all.
- **Verified in the shipped binary, not just in the tree:** the downloaded asset re-hashes to the
  published `SHA256SUMS`, and `ChainedLiveTransport`, `WavWriter` and `UtteranceAssembler` all appear
  in `classes12.dex`. Probing **nar.21** for `ChainedLiveTransport` reports it missing — the
  differential proof that the feature is genuinely new here.
- **Declared identity:** versionName `5.2.0-nar.23-dev`. The fork's debug marker tracks the upstream
  version it was merged onto; it is no longer the pre-merge `1.0-dev-dev`.
- Signed by the committed `app/debug.keystore`, so it installs in place over nar.19/21/22.

### Unrecorded v5.2.0 builds, backfilled 2026-12-17

Published but never written down here. Digests read from each release's `SHA256SUMS`:

| tag | published | bytes | sha256 (first 12) |
|---|---|---|---|
| `v5.2.0-nar.19` | 2026-12-16T21:31:00Z | 93,534,462 | `3ef2f7f422d8` |
| `v5.2.0-nar.21` | 2026-12-17T07:50:00Z | 93,534,458 | `f88b12452a0c` |
| `v5.2.0-nar.22` | 2026-12-17T07:59:32Z | 93,534,462 | `6c160f356a98` |
| `v5.2.0-nar.23` | 2026-12-17T08:36:13Z | 93,550,846 | `7089437992d2` |

nar.19 and nar.22 share a byte count exactly and still differ in digest — size is not identity.

### Assistant capture, build b4 — 2026-12-15 (STAGED + VERIFIED, awaiting an install test)

Three faults stacked, each invisible under the one before it. Full write-up:
`references/apk-verification-pitfalls.md`.

| # | fault | evidence | fix |
|---|---|---|---|
| 1 | `onShow` launched the app **and** `finish()`; Android delivers the structure after `onShow`, and `finish` nulls the session so every callback was dropped at `if (mSession == null) return;` | capture unreachable, no exception | launch in `onShow`, finish in the callback, 2 s fallback timer |
| 2 | the gesture's show request carried **no `SHOW_WITH_ASSIST`** (`flags=4` only), so the framework called `doHandleAssistWithoutData` and handed over deliberate nulls | on-device toasts: `session shown, flags=4` then `got=false windows=0` | the session requests it itself: `show(Bundle(), SHOW_WITH_ASSIST)` |
| 3 | the capture path logged nothing, so every failure looked identical | — | `CaptureReporter`: toast + notification, later also parked in the composer |

- **Build b4** = fault 2's fix plus a `[b4]` stamp on every report and failure text parked in the
  composer via `ShareInbox` (toasts die in 3 s, and the notification tray keeps only the newest, so
  neither survives as evidence). Commit `134a4bc8`.
- **Runs:** fork-build `49664167354` success; CI `49664171973` success, all jobs green.
- **APK:** 49,660,522 bytes, sha256 `1e159a35712fadd0…`, staged at
  `/tmp/apk-serve/hermes-dev-b4.apk` and served over the tailnet (no wifi, no adb).
- **Verified in `classes16.dex`:** `assistant capture `, `gesture requested no screen data`,
  `no assist callback within`.
- **Device facts that constrain this:** the assistant role holder is **`com.m57.hermescontrol.dev`**
  (our fork), and `Use screen and app data` is **ON** and names Hermes Dev specifically — so the
  user-side gate is open and the remaining gate is the show-request flags.
- **Open question this build answers:** whether the installed APK ever actually replaces the previous
  one. Every build so far reports the same `1.0-dev-dev`, so the `[b4]` stamp is the only way to tell
  a fresh install from a stale one.
- **Superseded:** `hermes-dev-115afc7f.apk`, `hermes-dev-diag.apk`, `hermes-dev-screen.apk` (all still
  on the server; only b4 should be installed).

### Assistant capture lifecycle fix — 2026-12-15 (BUILT + DEX-VERIFIED, staged, not installed)

- **The bug:** `onShow()` launched the app and called `finish()`, and Android delivers the
  `AssistStructure` *after* `onShow` returns. `finish` nulls the server-side session, so every later
  assist callback was dropped at `if (mSession == null) return;` — the capture was unreachable. No
  exception, no log, just the app opening with an empty composer.
- **The fix:** `onShow` launches and waits; captures happen in the callbacks that carry the structure;
  a 1.5 s fallback finishes a session that receives nothing. `setUiEnabled(false)` in
  `onPrepareShow` (the documented place — NOT the constructor, and NOT `hide()`, which cancels the
  assist request being waited on). `AssistState` filtered on `isFocused` (Q+ delivers one per
  activity) with the skip logged, so a filtered-out window can't be mistaken for a capture that ran
  and found nothing.
- **Commit:** `115afc7f`, pushed to `origin` and the `build` mirror.
- **Build:** run `49650323453` `Fork Debug Build` → **success**.
- **CI:** run `49650330183` → **success**, every job green including `ktlint — Code Style` (the seven
  `function-signature` violations from `49646361394` are fixed in `a6bbb411`) and
  `Unit & Integration Tests`.
- **APK:** `app-debug.apk`, 49,660,522 bytes, identity probes OK, staged at
  `/tmp/apk-fixed-115afc7f/hermes-mobile-fork-debug/app-debug.apk`.
- **Verified IN the binary** (`classes16.dex`): `AssistTextExtractor`, `AssistantSession`, and all
  five lifecycle strings — `no assist callback within`, `assist state not focused`,
  `assist structure transfer failed`, `capture staged`, `assistant session shown flags=`.
- **This build is both instrumented and fixed on purpose**, so one install answers it either way: on
  success the composer fills with the captured screen; on failure the log still says which callback
  fired and whether a structure arrived.
- **Install blocked on:** wireless debugging off + port re-read from Developer options.

### Assistant capture instrumentation — 2026-12-15 (BUILT + DEX-VERIFIED, not installed yet)

- **Why:** both triggers (corner swipe, power button) opened the app with an empty composer, and the
  installed build logs **nothing** on the capture path, so "the structure never arrived", "the screen
  was blank", and "it threw" were indistinguishable. That silence was the actual blocker.
- **Change:** `onShow` logs; each `onHandleAssist` overload logs which callback it was; the extractor
  result logs `gotStructure`/`windows`/`chars`; a successful stage logs its length. `captureScreen` is
  wrapped in try/catch that logs loudly, so a throw can no longer take the session down silently.
- **Built from:** `main` at `493a9d23`. Run `49644417709`, `Fork Debug Build`, conclusion `success`.
- **APK:** `app-debug.apk`, 49,644,138 bytes, identity probes OK, staged at
  `/tmp/apk-instr-493a9d23/hermes-mobile-fork-debug/app-debug.apk`.
- **Instrumentation verified IN the binary**, not just in the tree — these strings are present in
  `classes16.dex`: `assistant session shown`, `capture staged`, `gotStructure=`, `HermesAssistant`.
- **Install blocked on:** wireless debugging being off (port `:34905` refused, bridge `:8765` down after
  she left with the phone). Needs the port re-read from Developer options.

### Assistant screen-capture — 2026-12-15 (BUILT, DEX-VERIFIED, INSTALLED as `.dev`)

- **What it adds:** the invoked-from screen now travels with the question. Android hands an
  assistant the view hierarchy as an `AssistStructure`; `AssistantSession` used to receive it
  and drop it. `AssistTextExtractor` walks the node tree, caps the text at 4 000 chars, and
  skips any node carrying the password autofill hint together with its whole subtree rather
  than trusting the platform to redact it. The captured block is parked in the existing
  `ShareInbox` (#1601) lane, so it lands in the composer and is never auto-sent.
- **Built from:** `main` at `2770b7db`.
- **Build:** run `49629843001`, `Fork Debug Build`, conclusion `success`, mirror
  `Septa-Serpenta-Seraph/hermes-mobile-build`.
- **First attempt, run `49628636926`: FAILED to compile**, one error —
  `AssistantSession.kt:59:29 Unresolved reference 'structure' on receiver of type
  'VoiceInteractionSession.AssistState'`. The getter is `getAssistStructure()`. Fixed in
  `2770b7db`. Kept in this record because the compile failure is the useful half.
- **APK:** `app-debug.apk`, 49,644,138 bytes, sha256 starts `2d50ee3e4265f88e…`, 381 entries,
  21 DEX files.
- **DEX probes:** `AssistTextExtractor` **and** `asPromptBlock` both present in
  `classes16.dex` — the feature is in *this* binary, not merely in the tree.
- **Installed:** yes. `adb install -r` at 2026-12-15 12:44:06; `versionName=1.0-dev-dev` read
  back from the device.
- **Two things still open.** (1) The unit test file has never been compiled:
  `fork-debug-build.yml` runs `:app:assembleDebug` only, which does not compile the unit-test
  source set. The mirror's other workflow (`android.yml`) runs `./gradlew test`, so a test
  verdict is available and has not been dispatched yet. (2) The `.dev` package needs a
  signed-in profile (server URL `http://127.0.0.1:9119/` plus the dashboard password) before
  it can show a composer — that login is Adora's to give, not ours.


### Baseline rebuild — 2026-12-15 (build-path check for the assistant-role work, no code change)

- **Purpose:** Phase 0 of `~/.hermes/plans/2026-12-15_005200-hermes-mobile-assistant-role.md`
  — prove the build path is still green *before* any assistant code depends on it.
- **Built from:** unchanged `main` at `44bd6a49` (identical tree to the v5.1.1 build below).
- **Build:** GitHub Actions run `49593739217`, `Fork Debug Build`, conclusion `success`
  (~6 min end to end), in the build mirror `Septa-Serpenta-Seraph/hermes-mobile-build`.
- **APK:** `app-debug.apk`, 49,644,138 bytes, sha256
  `1437c0d7ce37428606729b29f17efb296a4a3cf71557ddb6836c385f074c29f3`, 381 entries,
  21 DEX files, v2/v3 signing block present.
- **Same size, different digest** from the 2026-12-14 build of the same commit
  (`47dd67ce…`). Android debug builds are not reproducible; compare digest and
  content, never byte size alone.
- **DEX probes:** all four assistant classes present —
  `assistant/AssistantService`, `assistant/AssistantSessionService`,
  `assistant/AssistantSession`, `assistant/AssistantRecognitionService`. This is the
  binary the assistant-role work will change.
- **Local build path stays closed:** no `java` on the VM, and `/mnt/data/android-sdk`
  contains only `platform-tools` (no `platforms/`, no `build-tools/`). Installing a
  JDK or the SDK needs sudo, which the daemon cannot supply unattended. Every build
  therefore goes through the mirror — ~6 min per iteration, and a local branch change
  only reaches it via a push, so compile-checking new code requires a window where
  Adora is present.

### v5.1.1 fork debug — superseded by the v5.2.0-nar.* builds (kept for history), built 2026-12-14

- **Version:** `1.0-dev-dev`, package `com.m57.hermescontrol.dev` (installs
  alongside the production app, does not overwrite it)
- **Upstream base:** v5.1.1 — carries the fix for the issue Adora filed
  (`#2069`): `prompt.history` `-32601` banners are silenced, the latch clears on
  reconnect/profile switch; plus `picker_usage` gating and a `groups.create`
  membership fix from upstream PR `#2072`. Also includes v5.1.0's
  gateway-contract surfaces (usage, OAuth, history, plugins, cron) and its
  chat/draft + WS-firewall hardening.
- **Built from:** this fork, `main` at `0bb05392` (Merge tag `v5.1.1`)
- **Build:** GitHub Actions run `49339752666`, `Fork Debug Build`, conclusion
  `success` — run in `Septa-Serpenta-Seraph/hermes-mobile-build`, a build mirror,
  because **GitHub Actions is disabled on the fork repository itself** (all three
  workflows return HTTP 422 `Actions has been disabled for this repository` while
  the repo API reports `enabled: true`; other repos dispatch fine, so it is
  repo-specific and fork-related). Publishing to the mirror does not change the
  fork's role for PRs and issues.
- **APK:** `app-debug.apk`, 49,644,138 bytes (48 MB), 381 entries, 21 DEX files,
  sha256 `47dd67cefa4c8f518d3857cd040d5f7d1b0548e3947fac1ee0f639574b51bd1b`.
  Verified by parsing the APK bytes with
  `~/.hermes/scripts/verify_fork_apk.py`: `APK Sig Block 42` present (v2/v3
  signing, committed `app/debug.keystore`); binary manifest contains
  `com.m57.hermescontrol.dev` and versionName `1.0-dev-dev`; all five widget
  receivers present (`DailyActivityWidget`, `NewChatWidget`,
  `SessionActivityWidget`, `SystemStatsWidget`, `TokenUsageWidget`) plus their
  settings activities; and the `#2069` fix is compiled in —
  `PromptHistoryRepository` + `JSON_RPC_METHOD_NOT_FOUND` in `classes14.dex`.
- **Review notes:** permissions unchanged from v5.0.0 (10 → 10, checked before
  merging); merge of upstream tag `v5.1.1` was conflict-free.
- **Status:** APK is built, verified and sitting locally; the GitHub release was
  **not** published — remote release creation needs Adora present to approve.
- **Rollback:** `v5.0.0-fork-release` asset remains published.

### v5.0.0 fork debug — previous, 2026-12-12

- **Version:** `1.0-dev-dev`, package `com.m57.hermescontrol.dev` (installs
  alongside the production app, does not overwrite it)
- **Upstream base:** v5.0.0 (new-chat / token-usage / daily-activity /
  system-stats / session-activity home-screen widgets, MCP + toolset quick
  toggles in the chat overflow, `include_unconfigured` model-catalog toggle,
  custom theme editor for everyone, gateway-stored bot avatars, hosted-room
  scroll fixes, self-hosted UnifiedPush relay script)
- **Built from:** this fork, `main` at `ad00dfe5` (Merge tag `v5.0.0`)
- **Build:** GitHub Actions run `49027274305`, `Fork Debug Build`, conclusion
  `success` (5 min)
- **APK:** `app-debug.apk`, 49,489,118 bytes, sha256
  `52a67529608ddb6f8d312c59f11fbb6ff224f4b57d93f81ae3eaa162b71ba093`,
  21 DEX files, v2 signature (committed debug keystore). Verified by parsing the
  APK bytes: `APK Sig Block 42` present, manifest contains
  `com.m57.hermescontrol.dev`, and `NewChatWidget` + `TokenUsageWidget` are in
  the DEX (proves v5 compiled in, not merely merged).
- **Release asset (verified HTTP 200, downloaded and re-hashed to the same
  sha256):**
  https://github.com/Septa-Serpenta-Seraph/hermes-mobile/releases/download/v5.0.0-fork-release/app-debug.apk
- **Release page:**
  https://github.com/Septa-Serpenta-Seraph/hermes-mobile/releases/tag/v5.0.0-fork-release
- **Review notes:** permissions byte-identical to v4.0.0 (nothing added or
  removed); new manifest surface is five widget receivers plus settings
  activities, all `exported="false"`; no new hardcoded endpoints; no
  `productFlavors`, so `assembleDebug` stays unambiguous.
- **Rollback:** `v4.0.0-fork-debug` asset remains published.

### v4.0.0 fork debug — previous, 2026-12-03

- **Version:** `1.0-dev-dev`, package `com.m57.hermescontrol.dev` (installs
  alongside the production app, does not overwrite it)
- **Upstream base:** v4.0.0 (pinch-to-zoom transcript text size, explicit HTTP
  gateway connections, opt-in cron alerts across gateways, Play distribution
  flavor, Kotlin warning cleanup)
- **Built from:** this fork, merge commit `431fff39`
- **Build:** GitHub Actions run `47177272761`, `Fork Debug Build` workflow,
  conclusion `success`. `assembleDebug` still works despite the new
  `app/src/play/` source dir (no productFlavors added).
- **APK:** `app-debug.apk`, 46,717,337 bytes, 347 entries, v2 signature
  (committed debug keystore). Verified by parsing APK bytes: package
  `com.m57.hermescontrol.dev`, versionName `1.0-dev-dev`, and
  `CronGatewayNotificationActivity` present in the manifest (confirms the new
  cron-alert code actually compiled in).
- **Release asset (verified HTTP 200):**
  https://github.com/Septa-Serpenta-Seraph/hermes-mobile/releases/download/v4.0.0-fork-debug/app-debug.apk
- **Release page:**
  https://github.com/Septa-Serpenta-Seraph/hermes-mobile/releases/tag/v4.0.0-fork-debug
- **Review notes:** no new permissions (new activity is `exported=false`), no new
  external endpoints, no credential-handling changes, Play variant removes
  `REQUEST_INSTALL_PACKAGES`. `usesCleartextTraffic` became hardcoded `true` but
  `network_security_config` already permitted cleartext globally, so no practical
  change. Upstream CI green at `c81f739f`.

### v3.8.0 fork debug — superseded, 2026-12-01

- **Version:** `1.0-dev-dev`, package `com.m57.hermescontrol.dev` (installs
  alongside the production app, does not overwrite it)
- **Upstream base:** v3.8.0 (provider usage chip above composer, Gradle wrapper
  9.9.2 → 9.9.3, gateway contract snapshot)
- **Built from:** this fork, merge commit `e98a808e`
- **Build:** GitHub Actions run `46736880435`, `Fork Debug Build` workflow,
  conclusion `success`
- **APK:** `app-debug.apk`, 46,524,621 bytes, 347 entries, v2 signature
  (committed debug keystore). Verified by parsing APK bytes: package
  `com.m57.hermescontrol.dev`, versionName `1.0-dev-dev`
- **Release asset (verified HTTP 200):**
  https://github.com/Septa-Serpenta-Seraph/hermes-mobile/releases/download/v3.8.0-fork-debug/app-debug.apk
- **Release page:**
  https://github.com/Septa-Serpenta-Seraph/hermes-mobile/releases/tag/v3.8.0-fork-debug
- **Review notes:** no AndroidManifest change (no new permissions), no new
  network endpoints, no credential/keystore handling in the diff. Upstream CI
  passed at the release commit.

### v3.7.1 fork debug — superseded, 2026-11-29

- Built from `b1924494`, run `46358044056`, 46,491,853 bytes, verified HTTP 200.
  Kept for rollback.

### Assistant screen capture, builds b6 → b8 — 2026-12-15 (installed on the test device)

The assist API never delivers screen content on this OEM. The gesture's show request carries no
`SHOW_WITH_ASSIST`, and the session's own request (`SHOW_WITH_ASSIST`, then that plus
`SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT` = 256) is accepted and answered with an **empty band**
in about 5 ms, with no error: the OEM's own screen-recognition service claims the content first and
the platform allows only one voice-interaction service at a time. Not fixable from inside an app.
Full write-up, including the accessibility route that does work:
[`docs/assistant-screen-capture.md`](docs/assistant-screen-capture.md).

| build | commit | change | verified in the APK |
|---|---|---|---|
| b6 | `41122f59` | request screen CONTENT (`SHOW_WITH_ASSIST or 256`); press-loop debounce (one press: 865 `session shown` lines before, 12 across three presses after) | `empty band, still waiting` in `classes16.dex` |
| b7 | `5692acca` | `ScreenReaderService`: an accessibility reader used once, as a last resort, before this app's activity is brought forward | `screen reader staged` in `classes16.dex` |
| b8 | `44c6aa49` | name the last session on launch (`ACTION_OPEN_CHAT_FROM_NOTIFICATION` + `EXTRA_SESSION_ID`) so capture lands in the conversation the person was in, not a fresh draft | `opening the last chat session` in `classes16.dex` |

- **Captured on device:** `screen reader: 25 lines -> 869 chars`, staged as a 968-char block in the
  composer. The reader is the working path; the assist path is abandoned on this OEM.
- **Both user-side prerequisites, in order:** allow restricted settings
  (`Settings → App Management → <app> → ⋮ → Allow restricted settings`), then enable the service
  (`Settings → Accessibility → Downloaded apps`).
- **Builds:** fork-build `49676642616` (b6), `49677943595` (b7), `49681251886` (b8), all success.
- **Verification note:** `cmd accessibility list services` does not exist on this OEM
  (`Unknown command: list`), so an empty grep over it is a false negative. Use
  `settings get secure enabled_accessibility_services` and `dumpsys accessibility`.

## Install caveats

Debug builds enable cleartext traffic and carry a `-dev` version suffix. Treat
this as a test build, not the daily driver, until we decide to produce a proper
signed release from the fork. The `.dev` package means it appears as a second
app icon; both can coexist.
