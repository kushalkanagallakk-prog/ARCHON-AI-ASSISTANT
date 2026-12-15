# ARCHON AI Assistant

A separate Android app project for a customizable, voice-first personal assistant. The original ARCHON repository is not modified.

## Current foundation
- Native Kotlin + Jetpack Compose Android application.
- Minimal dark AI-inspired interface with animated assistant orb.
- User-defined wake phrase field.
- Three audio sample enrollment flow saved locally.
- Foreground microphone service scaffold and GitHub Actions APK build.

## Important implementation status
The three recordings are stored as an enrollment profile; they do **not** train a robust custom wake-word model or provide secure speaker verification. The current foreground service is a scaffold and does not yet detect the wake phrase or execute phone actions. Android restricts microphone foreground-service starts and background microphone use, especially on newer Android versions. Reliable screen-off wake detection requires an actual on-device wake-word engine/model and device-specific testing.

The next implementation work is the custom wake-word detection pipeline, owner verification, online AI provider connection, and explicitly permissioned Android action integrations. Sensitive actions should use Android biometric/device confirmation; voice matching alone is not secure.

## Build
GitHub Actions builds a debug APK on every push to `main` and uploads it as an artifact.
