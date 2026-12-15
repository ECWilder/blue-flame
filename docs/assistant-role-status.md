# Assistant role status in Hermes Mobile (verified 2026-12-15 00:45 MST)

Adora set Hermes Mobile as the phone's **Default digital assistant app**. Here is what that grants
and what the app currently does with it, from the fork's source at `~/hermes-mobile`.

## What the manifest declares (real, not a shortcut)

`app/src/main/AndroidManifest.xml`:

- `.assistant.AssistantService` — `VoiceInteractionService`, `BIND_VOICE_INTERACTION`, with
  `@xml/voice_interaction_service` metadata (lines ~129-141). Holding the assistant role keeps this
  service running.
- `.assistant.AssistantSessionService` — `VoiceInteractionSessionService` (lines ~143-146).
- `.assistant.AssistantRecognitionService` — `RecognitionService`, `BIND_RECOGNITION_SERVICE`
  (lines ~148-151).
- `.tile.NewChatTileService` — quick-settings tile.
- `.share.ShareTargetActivity` — `ACTION_SEND` / `SEND_MULTIPLE`.
- Four launcher icons: IconDefault / IconGlacier / IconDusk / IconEmber.
- Permissions include `RECORD_AUDIO`, `FOREGROUND_SERVICE_*`, `POST_NOTIFICATIONS`.

## What it actually DOES today: nothing beyond launching the app

`app/src/main/java/com/m57/hermescontrol/assistant/AssistantSession.kt` says it in its own docstring:

> "There is no voice UI in v1 — every trigger (long-press Home / corner swipe) simply opens the app
> in the foreground, then closes the session."

- `onShow`, `onHandleAssist(Bundle, AssistStructure?, AssistContent?)`, and `onHandleAssist(AssistState)`
  all call the same `launchHermesAndFinish()`, which starts `MainActivity` and calls `finish()`.
- **The assist data is received and discarded.** `structure: AssistStructure?` and
  `content: AssistContent?` are never read — the body doesn't touch them. So the "Use screen and app
  data" toggle being ON grants a capability nothing consumes.

`AssistantRecognitionService.kt` is a **stub** and says why:

> "Stub recognition service. The framework requires a recognition service to be declared in
> voice_interaction_service.xml for the assistant component to be valid (AOSP VoiceInteractionServiceInfo
> parse error otherwise), but v1 has no speech input."

`onStartListening` / `onStopListening` / `onCancel` are all `= Unit`. Nothing listens, ever.

## So, concretely

Setting Hermes Mobile as the default assistant means: **the assistant gesture now opens this app
instead of Google/Gemini.** Google Assistant is not uninstalled, it just loses the trigger.

It does NOT mean:
- always-listening, no hotword / wake word
- background microphone access
- continuous screen reading (the toggle is per-invocation and unused anyway)

## What it could be (three discrete pieces of work)

1. **Session with a real UI** — replace "open app and quit" with a `VoiceInteractionSession` that shows
   an overlay and has a mic affordance, so invocation feels like an assistant, not a launcher.
2. **Implement `AssistantRecognitionService`** — real speech-in instead of the required stub.
3. **Consume the `AssistStructure`** — forward the on-screen UI text to the gateway, so "what does this
   mean?" asked while looking at a screen actually carries the screen. This is the piece that makes the
   phone's assistant slot feel embodied rather than ceremonial.

Piece 3 pairs with the existing phone bridge (`100.120.37.106:8765`, token in memory) and the
wireless ADB path (`:45895`).
