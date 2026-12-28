# Batch-24 — Android production: media offload and voice lifecycle

- Repository/branch: `abdhson/almutabasir-app` / `audit/zero-errors`.
- Scope: Kotlin production paths for session-scoped media attachments and speech/VAD capture, including relevant callers and containment helper behavior. Read-only review; no operational files changed.
- Outcome: three distinct findings, `F-090..F-092`. The reviewed `sessionId` source is the same environment-provided identity considered in F-070, but F-090 is a separate media read/write sink. The permission recheck in `OffloadPermissionManager` duplicates F-062 and is not assigned a new ID. The sessions CLI observation reinforces F-071 and is likewise not duplicated.

## F-090 — Medium — confirmed

**Location:** `MediaOffloadHandler.kt:139-167`; caller context `NativeOffload.kt:278-284`; containment helper `SandboxPaths.kt:34-48`.

`MINIS_CHAT_SESSION_ID` flows into `sessionId`; this handler interpolates that value directly into `minis-sessions/$sessionId/attachments`. `loadPicture` then calls `SandboxPaths.inside(context, file)`, whose allowed root is the common `filesDir/minis-sessions`, not the particular current session directory. A path traversal in the session ID can therefore read or write a sibling session's attachments while remaining under the global allowed root. This confirms cross-session access, not escape from app-private storage. It is a new media sink distinct from F-070's authorization/export-path concern.

```kotlin
// MediaOffloadHandler.kt:139-164
    private fun attachmentsDir(sessionId: String?): File? =
        if (sessionId != null) File(context.filesDir, "minis-sessions/$sessionId/attachments")
        else PRootKernel.resolveHostPath("/var/minis/attachments")

    private fun save(sessionId: String?, name: String, write: (java.io.OutputStream) -> Unit): File? {
        val dir = attachmentsDir(sessionId) ?: return null
        dir.mkdirs()
        val file = File(dir, name)
        return runCatching { file.outputStream().use(write); file }.getOrNull()
    }

    /**
     * A picture the agent points at: a sandbox path or an attachment link, inside the sandbox
     * only (a host path such as the app's own private files is not the agent's to read).
     */
    private fun loadPicture(path: String, sessionId: String?): Bitmap? {
        val linux = when {
            path.startsWith("minis://attachments/") -> "/var/minis/attachments/" + path.removePrefix("minis://attachments/")
            path.startsWith("minis://") -> path.removePrefix("minis://")
            else -> path
        }
```

```kotlin
// MediaOffloadHandler.kt:152-157
        val file = when {
            linux.startsWith("/var/minis/attachments/") && sessionId != null ->
                File(context.filesDir, "minis-sessions/$sessionId/attachments/" + SandboxPaths.normalise(linux.removePrefix("/var/minis/attachments")).removePrefix("/"))
                    .takeIf { SandboxPaths.inside(context, it) }
            else -> SandboxPaths.host(context, linux, sessionId)
        } ?: return null
```

## F-091 — Medium — confirmed

**Location:** `ProviderSpeechRecognitionEngine.kt:405-411,518-523`; `VoiceActivityDetector.kt:596-620`; `SpeechRecognitionManager.kt:388`.

Manual `stop()` flips `recording` off and stops the VAD. `VoiceActivityDetector.stopInternal()` cancels its capture job, clears backfill and tears down the detector; the documented contract says no new segment is emitted. The engine schedules transcription and terminal callbacks from `onVoiceEnd`; those callbacks are not reached for an active segment cut off by manual stop. The partial utterance can consequently be dropped, and the manager can remain in `FINISHING` while awaiting a terminal callback. This is distinct from the existing silence/session-limit completion paths.

```kotlin
// ProviderSpeechRecognitionEngine.kt:405-411
                    if (reason == SegmentEndReason.SILENCE_DETECTED) {
                        // Silence = the user stopped. Mic off, then transcribe.
                        stopVad()
                    }
                    transcribeJob = scope.launch {
                        transcribeSegment(merged, locale, repo, candidates, listener)
                    }
```

```kotlin
// ProviderSpeechRecognitionEngine.kt:518-523
    override fun stop() {
        // Flip the capture loop off; the capture coroutine then hands the take
        // to the transcription step, which delivers onFinal/onError.
        recording.set(false)
        detector?.let { runCatching { it.stop() } }
        detector = null
    }
```

```kotlin
// VoiceActivityDetector.kt:596-620
    /** Stop capture. Any segment already delivered stands; nothing new is emitted. */
    fun stop() {
        stopInternal()
    }

    /** Stop and suppress any in-flight segment delivery. */
    fun cancel() {
        cancelled.set(true)
        stopInternal()
    }

    private fun stopInternal() {
        running.set(false)
        isSpeaking = false
        backfill.clear()
        backfillSamples = 0
        captureStartedAtMs = 0
        lastSpeechAtMs = 0
        backgroundedAtMs = 0
        captureJob?.let { runCatching { it.cancel() } }
        captureJob = null
        recorder = null
```

## F-092 — Medium — confirmed

**Location:** `VoiceCorrectionEngine.kt:76-94`.

The broad `catch (t: Throwable)` catches `CancellationException` as well as ordinary strategy failures, then returns an ordinary `CorrectionSuggestion` (`llm_error:...`). Parent cancellation is therefore converted into a normal result instead of propagating. This affects cancellation of background correction work and can make cancellation appear to have completed successfully.

```kotlin
// VoiceCorrectionEngine.kt:76-94
        val outcome = try {
            coroutineScope {
                val work = async(Dispatchers.IO) {
                    strategy.correct(text, candidates, context, locale)
                }
                val result = withTimeoutOrNull(VoiceCorrectionConfig.CORRECTION_BUDGET_MS) {
                    work.await()
                }
                if (result == null) work.cancel()
                result
            } ?: return timedOut(transcript, started)
        } catch (t: Throwable) {
            Log.w(TAG, "correction failed", t)
            return CorrectionSuggestion(
                transcript, transcript, false, "none",
                (System.currentTimeMillis() - started).toInt(),
                "llm_error:${t.javaClass.simpleName}",
            )
        }
```

## ملفات سليمة مُفحصة بالكامل

- `MediaModels.kt` — سياسات اختيار نماذج الصور والفيديو، إتاحة المزود، والاختيار المخزّن.
- `VideoGen.kt` — تكوين طلبات الفيديو، فحص النماذج، الرفع المؤقت، polling والتنزيل.
- `VoiceCorrectionConfig.kt` — حدود وميزانيات التصحيح الصوتي.
- `VoiceCorrectionDiff.kt` — مقارنة التصحيح وبناء أزواج الاستبدال.

## Tracking

- Added findings: `F-090`, `F-091`, `F-092`; every `ChatGPT_CrossCheck` remains `PENDING`.
- Duplicate observations of `F-062` and `F-071` were retained as corroborating context only, without assigning new IDs.
- No code, resource, or configuration file outside `docs/audit-zero/` was modified; GitHub Actions were not run.
- Next: batch-25.
