# Gemini Live mode — implementation report

## Scope and safety

Work was performed on `feat/gemini-live-mode` only. No VPS, Relay, Caddy, SQLite backup timer, Google Drive OAuth configuration, or API secret was accessed or modified. The Live transport receives the existing encrypted Gemini API-key value at runtime, never writes it to logs or source, and does not persist captured JPEG frames.

## Repository audit

The Android module is under `android/src/android`, uses namespace `com.openminis.app` with downstream application id `io.github.almutabasir.app`, compile SDK 36, target SDK 35, Kotlin/JVM 17, Compose, OkHttp 4.12, and existing encrypted provider storage. The current `MinisAccessibilityService` is retained and is checked before Live mode starts. Existing REST/Relay provider and foreground-agent paths were not changed.

The repository had no checked-in Android Kotlin Gemini Live client. The official documentation confirms the raw WebSocket endpoint, `BidiGenerateContentSetup` first-message contract, `models/{model}` naming, `setupComplete`, `toolCall`/`toolResponse`, JPEG/video input, PCM 16 kHz input, `GoAway`, and the 120-second client inactivity rule.

## References and licensing

The implementation follows the official Google documentation and wire examples:

- [Get started with Gemini Live API using WebSockets](https://aistudio.google.com/docs/live-api/get-started-websocket)
- [Live API WebSocket reference](https://aistudio.google.com/api-reference/live)
- [Google Gemini Live API examples](https://github.com/google-gemini/gemini-live-api-examples)

The Google repository is a JavaScript/Python/Go reference collection and did not provide a suitable current Android Kotlin `AudioRecord`/`MediaProjection` sample with a clearly compatible Apache-2.0 or MIT license. No code was copied from it; only the documented wire patterns were reimplemented.

## Files added or modified

- `android/src/android/app/src/main/java/com/openminis/app/live/LiveProtocol.kt`: pure JSON protocol helpers, tool-call parsing, confirmation gate, inactivity guard.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveSession.kt`: direct OkHttp WebSocket session, optional PCM 16 kHz microphone capture, 1 FPS JPEG sender, clean resource shutdown, and GoAway handling.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveController.kt`: preflight checks, encrypted Gemini provider-key lookup, Accessibility/overlay/audio gates, and conservative tool-call response behavior.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveForegroundService.kt`: ongoing notification with one-touch stop action.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveToggle.kt`: Arabic Compose toggle.
- `android/src/android/app/src/main/java/com/openminis/app/MainActivity.kt`: root overlay at `Alignment.TopEnd`, which is the physical right edge in RTL.
- `android/src/android/app/src/main/AndroidManifest.xml`: Live foreground-service declaration and MediaProjection foreground permission.
- `android/src/android/app/src/test/java/com/openminis/app/live/LiveProtocolTest.kt`: JVM tests for setup, tool calls/responses, sensitive-action gate, GoAway, and inactivity.

## Validation

`git diff --check` passed. Local Gradle validation could not start because this sandbox has no Android SDK: `ANDROID_HOME` and `ANDROID_SDK_ROOT` are unset and no `sdkmanager`/`adb` exists. The attempted command was `./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon --stacktrace`; it failed during project configuration with `SDK location not found`, before Kotlin compilation. No GitHub Actions run was started because the required authenticated push/Actions decision was not made and local validation is blocked.

The repository's recent history contains prior Android build/APK-related fixes, but the current branch was not connected to a prior debug-build artifact in this sandbox.

## Important follow-up before release

The current first implementation intentionally keeps screen capture permission-gated and does not silently request MediaProjection. A device/CI pass should add the actual MediaProjection consent callback and an RTL screenshot/Roborazzi assertion. Tool calls must also be connected to the existing Accessibility adapter after the app's confirmation UI is wired for each sensitive action; unknown calls currently return a safe error rather than executing anything.

## Phone smoke test

1. Configure a Gemini API-key provider in the existing Providers screen.
2. Enable `MinisAccessibilityService` in Android Accessibility settings and grant microphone and “display over other apps” when prompted.
3. Tap **جيمني لايف** on the physical right edge. Confirm the button changes to **مباشر · إيقاف** and the persistent notification appears.
4. Stop from the in-app button and then from the notification action; verify the WebSocket, microphone, and service stop.
5. On Android 14+, test battery/background behavior and confirm the session does not remain active after the screen is locked.

Branch URL: `https://github.com/abdhson/almutabasir-app/tree/feat/gemini-live-mode` (to be available after push).
