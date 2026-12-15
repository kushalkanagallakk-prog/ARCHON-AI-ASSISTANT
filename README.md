# ARCHON AI Assistant — V2 development

ARCHON is being rebuilt as a voice-first Android personal AI assistant.

## V2 direction
- Hey Google-style custom wake phrase and hands-free interaction.
- Three successful owner voice enrollment samples, with real speech-quality validation.
- On-device wake phrase detection and separate owner speaker verification.
- Persistent microphone foreground service with a notification and explicit controls.
- App UI may be closed while the foreground service remains active, subject to Android and OEM background restrictions.
- Telugu, English, and code-mixed commands where supported by the speech and AI providers.
- AI task planning plus a permissioned Android action registry.
- Confirmation for consequential actions and clear reporting of actual execution results.

## Development
- `main` preserves the previous experimental implementation.
- `archon-v2` is the clean V2 development line.
- Read [ARCHON_V2_BLUEPRINT.md](ARCHON_V2_BLUEPRINT.md) for product requirements, architecture, state machine, safety rules, and release gates.

## Important status
The V2 branch has been created and its engineering blueprint and CI workflow are in place. This is not yet a completed assistant or a device-tested APK. Existing source code is still being replaced and validated milestone by milestone.

## Android constraints
Android requires explicit microphone permission and a user-visible foreground service notification. OS Force Stop, permission revocation, reboot, and OEM battery management can interrupt background operation. Voice matching is not a replacement for Android biometrics or device credentials.

## Build
GitHub Actions builds a debug APK on pushes to `main` and `archon-v2`. A successful CI build confirms compilation only; device testing is required before calling a release ready.
