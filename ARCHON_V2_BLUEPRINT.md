# ARCHON V2 — Product and Engineering Blueprint

## Product definition
ARCHON is a voice-first Android personal AI agent. It combines an always-ready, on-device wake phrase detector with owner-speaker verification, conversational AI, and permissioned Android task execution.

## Non-negotiable product requirements
- Android-first; never assume a POCO-only implementation.
- A user chooses a wake phrase during setup.
- Owner enrollment uses exactly three successful speech samples. Silence, noise, clipped speech, and failed analysis must never count as a sample.
- Wake phrase detection and speaker verification are separate stages.
- After setup, the user explicitly enables ARCHON. A visible microphone foreground-service notification remains while the microphone is active.
- Closing the activity or removing its task from Recents must not intentionally stop an active service. Android Force Stop, permission revocation, OS/OEM process management, and reboot behavior must be handled honestly.
- Screen-off listening is supported only while Android grants the foreground microphone service continued operation.
- Every command returns to the wake listener after completion, failure, or cancellation.
- The assistant supports Telugu, English, and code-mixed Telugu-English as far as the selected speech/AI providers support them.
- Simple commands should use local Android APIs for low latency. Complex requests use an AI planner.
- Actions must be permissioned, observable, cancellable where possible, and verified before reporting success.
- Sending messages, placing calls, purchases, deletion, payments, and other consequential actions require confirmation or Android authentication.
- Voice matching is a convenience gate, not secure biometric authentication.
- No API secrets are embedded in the APK. Cloud AI credentials are handled through a secure backend or user-provided configuration with clear disclosure.

## Experience
1. First launch: explain microphone use and background operation.
2. User chooses a wake phrase.
3. Android microphone permission is requested in context.
4. Enrollment presents one phrase at a time, records only after explicit user action, uses voice-activity detection, validates sample duration/quality, and asks to retry invalid samples.
5. After three valid samples, build and locally store a speaker profile.
6. Explain battery optimization and OEM background settings without claiming these can guarantee uptime.
7. User presses Enable ARCHON while the app is visible. Start a microphone foreground service and display a persistent notification with status and Stop/Pause controls.
8. The app UI can be closed; the service remains active subject to Android rules.
9. On wake phrase: verify owner, capture one command, transcribe, plan, request confirmation when required, execute through a registered action, verify outcome, speak a concise result, and resume wake detection.

## Architecture
- UI: Kotlin + Jetpack Compose; setup, assistant status, permissions, settings, privacy controls.
- Lifecycle: foreground microphone service started from a visible activity after permission; explicit start/stop actions; notification channel and notification actions.
- Wake engine: on-device keyword spotting with model/phrase compatibility validation; one audio owner at a time.
- Audio: a single serialized microphone pipeline; voice activity detection; bounded buffers; explicit states; no overlapping AudioRecord sessions.
- Speaker verification: on-device speaker embedding model; three-sample profile; quality checks and conservative threshold; log similarity only in debug builds and never store raw recordings.
- Speech recognition: provider abstraction with language selection, online/offline capability reporting, and a clear fallback path.
- AI planner: provider abstraction; structured task plan; allowlisted action registry; no arbitrary code execution.
- Android actions: intents and supported platform APIs first; Accessibility only for user-enabled workflows where no supported API exists, with clear disclosure and no hidden actions.
- TTS: Android TextToSpeech with robust initialization, interruption, and callback handling.
- Persistence: DataStore for preferences; encrypted local storage for sensitive voice profile; no raw voice samples persisted.
- Diagnostics: structured logs, crash-safe cleanup, state-machine transitions, and user-visible failure reasons.

## Runtime state machine
STOPPED -> STARTING_FOREGROUND -> LOADING_WAKE_MODEL -> LISTENING_WAKE
LISTENING_WAKE -> VERIFYING_OWNER -> LISTENING_COMMAND -> PLANNING
PLANNING -> AWAITING_CONFIRMATION (if needed) -> EXECUTING -> SPEAKING_RESULT
SPEAKING_RESULT -> LISTENING_WAKE
Any active state -> STOPPING -> STOPPED
Recoverable errors return to LISTENING_WAKE only after releasing audio resources. Fatal errors stop the service and report the cause.

## Engineering gates
- No APK is called ready based only on a successful CI compile.
- Unit tests for state transitions, VAD validation, phrase normalization, action policy, and cancellation.
- Instrumentation/device tests for permission flow, notification controls, app task dismissal, screen-off behavior, audio ownership, and repeated wake-command cycles.
- Test at least one AOSP-like Android device and one OEM-skinned device; POCO F7 is an initial test target, not the only supported device.
- Never claim guaranteed sub-second responses. Optimize local wake detection and local commands; network AI latency depends on connectivity and provider response.
- Before release: inspect crash logs, test cold start and repeated sessions, verify no leaked microphone/audio thread, and document known Android restrictions.

## First implementation milestones
1. Establish a clean V2 branch and modular architecture.
2. Implement a reliable foreground-service lifecycle and persistent notification with explicit Stop action.
3. Implement a deterministic audio state machine and robust cleanup.
4. Build enrollment VAD/quality validation and retry UX.
5. Integrate and validate wake-word model loading/detection.
6. Integrate owner verification.
7. Add speech/AI provider interfaces and a safe action registry.
8. Add real Android actions incrementally, with tests and confirmations.
9. Device testing, performance tuning, and release signing.

## Current status
This file defines the V2 target. It is not a claim that these features are already implemented or device-tested.
