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

### v5.1.1 fork debug — current, built 2026-12-14 (release publish pending)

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

## Install caveats

Debug builds enable cleartext traffic and carry a `-dev` version suffix. Treat
this as a test build, not the daily driver, until we decide to produce a proper
signed release from the fork. The `.dev` package means it appears as a second
app icon; both can coexist.
