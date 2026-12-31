# Gemini Live mode — implementation report

## Scope and safety

Work was performed on `feat/gemini-live-mode` only. No VPS, Relay, Caddy, SQLite backup timer, Google Drive OAuth configuration, or API secret was accessed or modified. The Live transport receives the existing encrypted Gemini API-key value at runtime, never writes it to logs or source, and does not persist captured JPEG frames.

## Repository audit

The Android module is under `android/src/android`, uses namespace `com.openminis.app` with downstream application id `io.github.almutabasir.app`, compile SDK 36, target SDK 35, Kotlin/JVM 17, Compose, OkHttp 4.12, and existing encrypted provider storage. The current `MinisAccessibilityService` is retained and is checked before Live mode starts. Existing REST/Relay provider and foreground-agent paths were not changed.

The implementation follows the official Gemini Live WebSocket contract: the first message is `setup`, the model is `models/gemini-live-1`, the client waits for `setupComplete`, and tool results are returned through `toolResponse`. The setup uses the documented `generationConfig.responseModalities` and `thinkingConfig.thinkingLevel = "MINIMAL"` fields.

## Files added or modified

- `android/src/android/app/src/main/java/com/openminis/app/live/LiveProtocol.kt`: pure JSON protocol helpers, tool-call parsing, confirmation gate, inactivity guard.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveSession.kt`: direct OkHttp WebSocket session, optional PCM 16 kHz microphone capture, AudioTrack 24 kHz output, changed-screen JPEG sender capped at 1 FPS, screen-off/inactivity shutdown, clean resource shutdown, and GoAway handling.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveAccessibilityAdapter.kt`: tool-call adapter for tap/click, swipe/drag, write/type, back, home, open-app, read, and capture-screen actions; sensitive actions require confirmation before `toolResponse`.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveScreenCapture.kt`: permission-gated MediaProjection/ImageReader capture with in-memory JPEG encoding, duplicate-frame suppression, and a maximum of one frame per second.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveController.kt`: preflight checks, encrypted Gemini provider-key lookup, Accessibility/overlay/audio gates, and conservative tool-call response behavior.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveForegroundService.kt`: ongoing notification, right-side floating stop control, and Android 14+ `microphone|mediaProjection` foreground-service types when applicable.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveToggle.kt`: Arabic Compose toggle, MediaProjection consent flow, optional audio mode, and sensitive-action confirmation UI.
- `android/src/android/app/src/main/java/com/openminis/app/MainActivity.kt`: root overlay at `Alignment.TopStart`, which is the physical right edge in RTL.
- `android/src/android/app/src/main/AndroidManifest.xml`: MediaProjection and microphone permissions plus the Live foreground-service declaration.
- `android/src/android/app/src/test/java/com/openminis/app/live/LiveProtocolTest.kt`: JVM tests for setup, tool calls/responses, sensitive-action gate, GoAway, and inactivity.
- `android/src/android/app/src/androidTest/java/com/openminis/app/live/LiveRtlAlignmentTest.kt`: Compose UI test proving the Live control is at the physical right edge in an RTL root.

## Validation

`compileDebugKotlin` and `assembleDebug` passed in GitHub Actions for commit `89a0c6b7`. The first Android run then exposed one manifest-count assertion: the existing test expected two `android:stopWithTask="false"` declarations, while the new Live foreground service correctly adds a third. That expectation is updated to three; the revised commit must be rechecked by Actions. Local Gradle validation remains unavailable because this sandbox has no Android SDK.

## Remaining phone validation

MediaProjection remains permission-gated and is never requested silently. A real phone is still required to validate OEM-specific MediaProjection row padding, Accessibility gesture coordinates, overlay permission behavior, AudioTrack routing, screen-off/inactivity behavior, and the exact Gemini account/API configuration. The Android instrumented RTL test is source-checked in CI; no emulator execution is claimed here.

## Phone smoke test

1. Configure a Gemini API key through the existing Providers screen; no key is included in source or logs.
2. Enable `MinisAccessibilityService` in Android Accessibility settings and grant microphone and “display over other apps” only if those modes are selected.
3. Tap **جيمني لايف** on the physical right edge. Verify the Live state, the persistent notification, and the small right-side floating stop control.
4. Test text + screen mode, then optional audio mode. Confirm AudioTrack playback and that JPEG frames are sent only after screen changes or actions, at no more than 1 FPS.
5. Trigger a normal tool call and a sensitive tool call; confirm the latter waits for the confirmation dialog and returns its result through `toolResponse`.
6. Lock the screen and leave the session idle; verify automatic shutdown. Stop again from the in-app control, floating control, and notification action.

Branch: `https://github.com/abdhson/almutabasir-app/tree/feat/gemini-live-mode`
PR: `https://github.com/abdhson/almutabasir-app/pull/21`
