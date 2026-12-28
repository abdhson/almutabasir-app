# ALL_FINDINGS_MASTER

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| Z-01 | Medium | suspected | OAuthManager.kt:164-176 | GlobalScope around OAuth exchange | PENDING |
| Z-02 | Medium | suspected | XAIOAuthManager.kt:543-553 | GlobalScope dismissal timer | PENDING |
| Z-03 | Medium | suspected | ChatViewModel.kt:894-907 | Supervisor result forced unwrap | PENDING |
| Z-04 | Medium | suspected | ProviderRepository.kt:259,575,1642+ | runBlocking around provider I/O | PENDING |
| Z-05 | Medium | suspected | ChatViewModel.kt:4118+,4328+,4449+ | session diagnostics through println | PENDING |
| Z-06 | Medium | suspected | BrowserActionInput.kt:41-85 | broad parse failure swallowing | PENDING |
| Z-07 | Medium | suspected | PersistentShell.kt:445-468 | reader error becomes exit -1 | PENDING |
| Z-08 | Medium | suspected | ExecutionCoordinator.kt:112+,174+ | session/path diagnostics | PENDING |
| Z-09 | Low | suspected | ToolJsonRepair.kt:117-125 | catches Throwable | PENDING |
| Z-10 | Low | improvement | Compose files listed in prior report | Static English UI strings | PENDING |

No finding is marked cross-checked until the corresponding source ranges are reread in a completed deep-review batch.

## Findings added by batch-01

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-001 | High | confirmed | OAuthManager.kt:164-184 | callback accepts missing OAuth state | PENDING |
| F-002 | High | confirmed | XAIOAuthManager.kt:493-501 | xAI callback accepts missing expected state | PENDING |
| F-003 | Medium | suspected | XAIOAuthManager.kt:528-575 | GlobalScope dismissal timer is not cancellable by login generation | PENDING |
| F-004 | Low | suspected | ToolJsonRepair.kt:120-124 | catches Throwable for JSON parse repair | PENDING |
| F-005 | Medium | suspected | BrowserActionInput.kt:53-87 | broad parse catch loses field-level reason | PENDING |

## Findings added by batch-02

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-006 | Medium | confirmed | ProviderRepository.kt:504-535,537-592,1642-1716 | runBlocking and blocking persistence can run on caller/UI paths | PENDING |
| F-007 | High | confirmed | ProviderRepository.kt:2589-2617; ProviderDetailScreen.kt:1041-1073 | provider export shares API/OAuth credentials through ACTION_SEND; temporary JSON remains in cacheDir after sharing | PENDING |

## Findings added by batch-03

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-008 | Medium | suspected | PersistentShell.kt:425-468,527-568 | pendingCallback can race reader completion with cancellation/timeout/stop | PENDING |
| F-009 | Medium | confirmed | ExecutionCoordinator.kt:98-165,270-303 | removing a session mutex during an active command breaks per-session serialization | PENDING |

## Findings added by batch-04

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-010 | High | confirmed | RootfsManager.kt:496-516 | tar extraction joins untrusted entry names without containment validation, allowing traversal outside rootfs | PENDING |
| F-011 | Medium | suspected | PRootKernel.kt:890-938 | read-only mount shell wrappers inspect only absolute argv paths and can be bypassed with relative targets | PENDING |

## Findings added by batch-05

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-012 | High | confirmed | ShellExecutor.kt:27-29,142-187,202-210 | global currentProcess lets concurrent commands destroy or clear the wrong process | PENDING |
| F-013 | High | confirmed | ShellExecutor.kt:141-189 | broad Exception catch swallows coroutine cancellation and returns an error result | PENDING |
| F-014 | Medium | confirmed | TerminalSession.kt:123-135,174-193 | start is not guarded during BOOTING, allowing concurrent PTYs to overwrite fd/pid state | PENDING |

## Findings added by batch-06

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-015 | Medium | confirmed | FileReadTool.kt:96-113 | file_read loads the whole file before applying max_length, risking heap exhaustion on large text files | PENDING |
| F-016 | Medium | suspected | FileWriteTool.kt:111-115; FileEditTool.kt:88-118 | read-modify-write and direct truncating writes are non-atomic and can lose concurrent updates | PENDING |
| F-017 | Low | improvement | FileEditTool.kt:118-123 | edit result reports UTF-16 char length as bytes | PENDING |

## Findings added by batch-07

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-018 | Medium | confirmed | BrowserUseManager.kt:174,848-880,1509-1536 | single navigationDeferred slot lets concurrent navigations strand the earlier caller | PENDING |
| F-019 | Medium | confirmed | BrowserUseManager.kt:182-194,1234-1261,1369-1393 | shared asyncJsDeferred lets concurrent execute_js/fetch swap or lose results | PENDING |
| F-020 | Medium | suspected | BrowserUseManager.kt:185-234,1236-1255 | __minis__ JS bridge is reachable by any loaded page and can forge tool results | PENDING |
| F-021 | Medium | suspected | BrowserUseManager.kt:1123-1128 | click/type guard fails open when element description fails outside unattended mode | PENDING |

## Findings added by batch-08

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-022 | High | confirmed | ChatViewModel.kt:12291-12322 | cancelStream releases busy state before the cancelled stream job has settled | PENDING |
| F-023 | High | confirmed | ChatViewModel.kt:12689-12718 | resume and post-cancel drain claim streaming only after async preparation | PENDING |
| F-024 | Medium | confirmed | ChatViewModel.kt:10331-10362 | shell output and Hands progress mutate the shared block list on IO | PENDING |
| F-025 | High | confirmed | ChatViewModel.kt:6303-6334 | cancelled or failed drain discards claimed queued prompts before durable commit | PENDING |
| F-026 | High | confirmed | ChatViewModel.kt:12797-12826 | empty-session exit cleanup can delete a session that just received a message | PENDING |
| F-027 | High | confirmed | ChatViewModel.kt:7542-7571 | retryLast can delete the current user prompt when the failed assistant had no DB row | PENDING |
| F-028 | High | confirmed | ChatViewModel.kt:8999-9028 | fallback info insertion shifts turnStartBlockIndex and persists the previous turn block | PENDING |
| F-029 | High | confirmed | ChatViewModel.kt:3951-3980 | concurrent draft promotion can create two sessions and corrupt the VM alias | PENDING |
| F-030 | High | confirmed | ChatViewModel.kt:5303-5332 | retry and tool-rerun setup jobs are not registered as cancellation owners | PENDING |
| F-031 | High | confirmed | ChatViewModel.kt:5598-5627 | clear/delete can be overwritten by a restore started during the mutation, and idle compaction can republish | PENDING |
| F-032 | High | confirmed | ChatViewModel.kt:9826-9855 | queued-turn injection runs before a supervisor STOP is evaluated | PENDING |
| F-033 | Medium | confirmed | ChatViewModel.kt:8876-8905 | transient retry and fallback keep tool dedupe counters and input rings from the failed attempt | PENDING |
| F-034 | Medium | confirmed | ChatViewModel.kt:2493-2522 | cancellation after a committed compact marker leaves the durable marker ahead of memory | PENDING |
| F-035 | Medium | confirmed | ChatViewModel.kt:13066-13091 | captionless non-image attachments vanish from the user bubble after reload | PENDING |
| F-036 | Medium | confirmed | ChatViewModel.kt:11974-11996 | automatic title generation overwrites a manual rename finished while the request ran | PENDING |
| F-037 | Low | confirmed | ChatViewModel.kt:2140-2169 | system-info notices can reuse message and block IDs within one millisecond | PENDING |
| F-038 | Low | confirmed | ChatViewModel.kt:6841-6866 | first-conversation seeding converts cancellation into a successful continuation | PENDING |
| F-039 | Medium | confirmed | SessionConcurrencyManager.kt:31-42 | SessionConcurrencyManager.acquireSlot fast path is a non-atomic check-then-set | PENDING |
| F-040 | Medium | confirmed | ChatViewModel.kt:2677-2706 | compact revert hides DB and cancellation failures as missing-marker errors | PENDING |

## Findings added by batch-09

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-041 | High | confirmed | BackupRun.kt:88-106 | sandbox-triggered backup exports unencrypted provider credentials to enabled remotes | PENDING |
| F-042 | Medium | confirmed | BackupViewModel.kt:463-482 | remove-with-files runs on a screen-scoped ViewModel that is cleared by the pop | PENDING |
| F-043 | Medium | confirmed | BackupImporter.kt:607-630 | file-category restore replaces newer device files while the UI promises newer-only merge | PENDING |
| F-044 | Medium | confirmed | RcloneChunkedUpload.kt:595-629 | legacy chunked downloads ignore the cancel flag | PENDING |
| F-045 | Medium | confirmed | BackupImporter.kt:797-815 | decrypted restore scratch (including secrets.json) is left in cacheDir | PENDING |
| F-046 | Low | confirmed | BackupViewModel.kt:951-968 | restore cancellation is reported as a restore failure | PENDING |
| F-047 | Medium | confirmed | BackupViewModel.kt:426-441 | upload-progress callback races the shared log list and can persist RUNNING after terminal | PENDING |
| F-048 | Medium | confirmed | BackupViewModel.kt:302-316 | Stop Backup does not reach delivery: cancellation is only observed after all uploads | PENDING |
| F-049 | Low | confirmed | BackupRun.kt:119-145 | BackupRun.run swallows coroutine cancellation and records FAILED | PENDING |

## Findings added by batch-10

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-050 | Medium | confirmed | AccessibilityRecoveryManager.kt:248-269 | Failed read of enabled accessibility services is treated as empty before Shizuku overwrites the full setting | PENDING |
| F-051 | Medium | confirmed | MinisAccessibilityService.kt:290-309 | Timed-out gesture remains queued on main looper and may execute after caller receives failure | PENDING |
| F-052 | Low | confirmed | NodeRegistry.kt:23-47 | Full registry scan on every put makes large accessibility dumps quadratic | PENDING |
| F-053 | Medium | confirmed | SoulStore.kt:125-147,182-183 | SOUL metadata parser strips quotes but does not reverse serializer escaping | PENDING |
| F-054 | Low | confirmed | SoulStore.kt:354-388 | save publishes raw legacy identity to cache while load normalizes it | PENDING |

## Findings added by batch-11

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-055 | Medium | confirmed | AnthropicModelsApi.kt:82-95 | debug logging prints request headers including Anthropic API key or OAuth bearer token | PENDING |
| F-056 | Low | confirmed | ModelReleaseIndex.kt:65-85; ModelsDevApi.kt:291-300 | release rank index freezes its initial registry snapshot and is not invalidated after background catalog refresh | PENDING |

## Findings added by batch-12

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-057 | High | confirmed | DeepLinkHandler.kt:130-145; ChatScreen.kt:2338-2350; WebViewHolder.kt:49-62; AndroidManifest.xml:221-246 | High — confirmed externally (MainActivity exported / BROWSABLE); deep-link resource path lacks containment before loading in JavaScript-enabled WebView with universal file access | PENDING |

## ملاحظات إغلاق وتسليم

- F-001: كود خامل حاليًا بلا مستدعٍ إنتاجي حالي؛ لا يظهر استدعاء إنتاجي لـ`OAuthManager.startLogin`.
- F-010: مصدر محلي مدمج في assets — تحصين وقائي؛ تبقى الحاجة إلى حماية `symlink`/`hardlink` واحتواء المسارات.
- F-012/F-013: مسار حي عبر `HubActions.shell` و`ExecutionCoordinator.stopCurrentCommand(null)`.

## Findings added by batch-13

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-058 | Low | confirmed | NotificationOffloadHandler.kt:265-294 | hash-derived requestCode collision plus PendingIntent extras update lets one scheduled alert replace another | PENDING |

## Findings added by batch-14

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-059 | High | confirmed | ModelUseOffloadHandler.kt:1622-1648 | image_url fallback reads a host file after the sandbox path resolver rejects it, then sends the bytes to the model provider | PENDING |
| F-060 | Medium | confirmed | ModelUseOffloadHandler.kt:1281-1288,417-427 | session-scoped --output path is joined without traversal/canonical containment checks | PENDING |
| F-061 | Medium | confirmed | NotificationOffloadHandler.kt:69-89,447-493,515-539 | list path exposes notification contents without an agent permission gate | PENDING |
| F-062 | Medium | confirmed | OffloadPermissionManager.kt:122,381-395; NativeOffload.kt:216-233 | concurrent ASK_ONCE requests overwrite the single pending continuation and may hang a CLI worker | PENDING |
| F-063 | Medium | confirmed | LocationOffloadHandler.kt:241-251,275-279 | per-request location executor is never shut down, allowing worker thread accumulation | PENDING |

## Findings added by batch-15

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-064 | Medium | confirmed | BrowserTabPool.kt:371-388,454-483 | untrusted blob filename is joined to workspace without containment validation before writing downloaded bytes | PENDING |


## Findings added by batch-16

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-065 | Medium | confirmed | WebViewHolder.kt:99-124; BrowserExternalSchemeHandler.kt:121-129,248-264 | WebView page redirects are dispatched to external apps as USER_INITIATED without checking a user gesture | PENDING |
| F-066 | Medium | confirmed | BrowserTabPool.kt:582-611 | 60-second withTimeoutOrNull wraps both lock acquisition and the page action, so it can cancel a slow action despite the comment promising only lock-wait timeout | PENDING |
| F-067 | Low | confirmed | BrowserTabPool.kt:304-330,499-503 | concurrent non-atomic StateFlow read-modify-write can lose download-list updates | PENDING |
| F-068 | Low | confirmed | BrowserTabPool.kt:98-110,541-571,866-880,1075-1092 | tabLocks retains per-tab mutexes after tab close/eviction and grows with historical tab IDs | PENDING |


## Findings added by batch-17

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-069 | High | confirmed | PhotosOffloadHandler.kt:633-655,686-719 | Photos import opens a guest-supplied host path as the app UID and copies the file into MediaStore without sandbox containment | PENDING |
| F-070 | High | confirmed | NativeOffload.kt:252-285; OffloadGate.kt:40-50; PhotosOffloadHandler.kt:526-541 | untrusted MINIS_CHAT_SESSION_ID env is used as an authorization session key and export-path component without binding/containment | PENDING |
| F-071 | Medium | potential | SessionsOffloadHandler.kt:41-81,152-217 | sessions CLI exposes list/search/transcripts across session IDs without permission gate; intended cross-session access remains a product-policy question | PENDING |


## Findings added by batch-18

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-072 | Medium | confirmed | ProviderSync.kt:533-542,685-703; ProviderRepository.kt:646-650 | canonical IDs collide for multiple official-provider instances and sync collection keeps only one per ID | PENDING |
| F-073 | Medium | confirmed | ProviderSync.kt:416-445; ProviderRepository.kt:1251-1264 | sync merges remote model additions without removing deleted models and local removal does not trigger sync | PENDING |
| F-074 | Medium | confirmed | ProviderSync.kt:370-407 | update of a linked instance omits mapping.providerType while create applies it | PENDING |
| F-075 | Medium | confirmed | RemoteDeviceTask.kt:18-39; HubClient.kt:121-124,300-303 | unbounded event queues permit memory accumulation from fast/long-lived remote task streams | PENDING |


## Findings added by batch-19

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-076 | Medium | confirmed | ImageBudget.kt:254-277; GeminiProvider.kt:366-381; ChatViewModel.kt:2817-2825; ModelUseOffloadHandler.kt:243-252,379-391 | planner caps accounted size but Gemini serializes original bytes; oversized stored/model-use images may exceed intended request limits | PENDING |
| F-077 | Low | confirmed | OpenAIProvider.kt:1039-1047; AnthropicProvider.kt:204-217 | raw SSE payloads are emitted to device logs, potentially exposing response/reasoning/tool data to local log collection | PENDING |


## Findings added by batch-20

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-078 | Medium | confirmed | OAuthCallbackServer.kt:42-64,100-121; MCPOAuthController.kt:81-91 | loopback OAuth callback server binds wildcard interfaces and accepts the first code-bearing request | PENDING |
| F-079 | Low | confirmed | OAuthRedirectActivity.kt:26-50; OAuthCallbackServer.kt:62-64; AndroidManifest.xml:422-436 | redirect URI and raw local callback request can log OAuth code/state | PENDING |
| F-080 | Medium | confirmed | MCPOAuthConfig.kt:24-27; MCPOAuthController.kt:127-138; AndroidManifest.xml:199-200 | MCP token endpoint is only checked for nonblank; HTTP permits token/client-secret exchange without TLS | PENDING |
| F-081 | Medium | confirmed | BackupCrypto.kt:125-143,153-160; BackupPackageReader.kt:89-108 | untrusted backup manifest controls uncapped PBKDF2 iterations before verifier/MAC validation | PENDING |
| F-082 | Medium | confirmed | ShareReceiverActivity.kt:48-65,291-306; AndroidManifest.xml:310-393 | exported share receiver synchronously copies unbounded ContentResolver streams on Compose UI path | PENDING |
| F-083 | Medium | confirmed | AgentForegroundService.kt:179-200,203-220,276-296,663-675; SessionActivityTracker.kt:32-46 | sticky service revival with empty in-memory sessions can retain foreground service and no-timeout wakelock | PENDING |
| F-084 | Medium | confirmed | MCPIntegrationsScreen.kt:186-201; MCPRepository.kt:293-298; MCPOAuthStore.kt:38-39,87-90 | deleting MCP config omits purge of OAuth tokens/client secret keyed by the server ID | PENDING |
| F-085 | Low | confirmed | ShareReceiverActivity.kt:235-248; ShareCoordinator.kt:108-129,132-133 | share diagnostics logs the first 100 characters of inline shared text | PENDING |


## Batch-21 review note

No new finding was confirmed in the fully reviewed scheduled-agent, agent-tool, shell-helper, and agent-model source files. The next new finding ID remains F-086. F-007 now notes that the temporary JSON export remains in cacheDir after ACTION_SEND. F-057 is explicitly classified High — confirmed externally (MainActivity exported / BROWSABLE).


## Batch-22 review note

RelayAddress, RelayRefusal, RelayRequestPolicy, and AllowanceSignal were fully reviewed with their callers; no independent new finding was confirmed. The next finding ID remains F-086.


## Findings added by batch-23

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-086 | Medium | confirmed | ThinkingRuleResolver.kt:488-492; ThinkingRuleEditor.kt:244-251 | UI exposes wire formats that the OpenAI thinking emitter rejects with an exception, failing the model request locally | PENDING |
| F-087 | Medium | potential | ProviderConfigMapping.kt:196-205; ProviderConfig.kt:85-95; ProviderRepository.kt:304-345 | unknown provider enum from newer persisted data fails DB conversion and may also prevent JSON-mirror fallback on older app | PENDING |
| F-088 | Medium | potential | SoulIcon.kt:155-183; ConfigBuiltins.kt:1042-1069 | sensitive soul.icon accepts unbounded string/image input and decodes Base64/image without a pre-decode size bound, risking memory exhaustion after user approval | PENDING |
| F-089 | Low | confirmed | SoulIcon.kt:267-275,376-385 | any multi-codepoint cluster containing ZWJ is accepted as an emoji, including non-emoji text joined by ZWJ | PENDING |

### F-086 evidence excerpt

```kotlin
// ThinkingRuleEditor.kt:244-251
    OMIT(R.string.thinking_fmt_omit_title, R.string.thinking_fmt_omit_desc),
    REASONING_EFFORT(R.string.thinking_fmt_effort_title, R.string.thinking_fmt_effort_desc),
    REASONING_EFFORT_NESTED(R.string.thinking_fmt_effort_nested_title, R.string.thinking_fmt_effort_nested_desc),
    BOOLEAN_TOGGLE(R.string.thinking_fmt_bool_title, R.string.thinking_fmt_bool_desc),
    EXTRA_BODY_TOGGLE(R.string.thinking_fmt_extrabody_title, R.string.thinking_fmt_extrabody_desc),
    DEEPSEEK_SIBLING(R.string.thinking_fmt_deepseek_title, R.string.thinking_fmt_deepseek_desc),
    QWEN_DUAL(R.string.thinking_fmt_qwen_title, R.string.thinking_fmt_qwen_desc),
    CUSTOM_PATH(R.string.thinking_fmt_custom_title, R.string.thinking_fmt_custom_desc);
```

```kotlin
// ThinkingRuleResolver.kt:488-492
            else -> {
                // Phase 1: declared for vocabulary completeness, never resolved to on this
                // path. Reaching here means the registry named a format the OpenAI emitter
                // cannot produce — a programmer error, not a runtime condition.
                error("ThinkingWireFormat $format is not emitted on the OpenAI path in Phase 1")
            }
```

### F-087 evidence excerpt

```kotlin
// ProviderConfigMapping.kt:196-205
fun ProviderConfigSnapshot.toProviderConfig(jsonForBlobs: Json): ProviderConfig {
    val instances = this.instances.map { row ->
        ProviderInstance(
            id = row.id,
            label = row.label,
            providerType = ProviderType.valueOf(row.providerType),
            credentialType = ProviderCredential.valueOf(row.credentialType),
            isEnabled = row.isEnabled != 0,
            createdAt = row.createdAt,
            customBaseURL = row.customBaseURL,
            appendV1Suffix = row.appendV1Suffix != 0,
```

### F-088 evidence excerpt

```kotlin
// ConfigBuiltins.kt:1042-1054
                valueSchema = ConfigSchema.Str(),
                risk = ConfigRisk.SENSITIVE,
                revertable = false,
                reader = {
                    val raw = loadCurrent().metadata.icon
                    ConfigValue.Str(
                        if (com.openminis.app.agent.SoulIcon.isDataUri(raw)) "<image>" else raw,
                    )
                },
                writer = { v ->
                    val raw = (v as? ConfigValue.Str)?.value
                        ?: throw ConfigError.TypeMismatch("string")
                    val trimmed = raw.trim()
```

```kotlin
// SoulIcon.kt:178-183
    private fun decodeBase64(s: String): ByteArray? = runCatching {
        Base64.decode(s.trim(), Base64.DEFAULT)
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun looksLikeBareBase64(v: String): Boolean =
        v.length >= 32 && v.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
```

### F-089 evidence excerpt

```kotlin
// SoulIcon.kt:267-275
        if (codePoints.size > 1) {
            // A variation selector-16 or keycap makes an otherwise-text base
            // render as emoji; a ZWJ or regional-indicator pair is emoji by
            // construction.
            if (codePoints.any { it == 0xFE0F || it == 0x20E3 || it == 0x200D }) return true
            if (codePoints.all { it in 0x1F1E6..0x1F1FF }) return true
            return codePoints.any { hasEmojiPresentation(it) }
        }
        return hasEmojiPresentation(codePoints[0])
```


## Findings added by batch-24

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-090 | Medium | confirmed | MediaOffloadHandler.kt:139-167; NativeOffload.kt:278-284; SandboxPaths.kt:42-54 | sessionId is interpolated into media attachment paths; containment checks only the shared minis-sessions root, allowing cross-session attachment access | PENDING |
| F-091 | Medium | confirmed | ProviderSpeechRecognitionEngine.kt:405-411,518-523; VoiceActivityDetector.kt:596-620 | manual VAD stop cancels capture without emitting onVoiceEnd for an active segment, so the partial utterance can be lost and FINISHING may not settle | PENDING |
| F-092 | Medium | confirmed | VoiceCorrectionEngine.kt:76-94 | catch(Throwable) converts coroutine cancellation into a normal correction error result | PENDING |

### F-090 evidence excerpt

```kotlin
// MediaOffloadHandler.kt:139-147
    private fun attachmentsDir(sessionId: String?): File? =
        if (sessionId != null) File(context.filesDir, "minis-sessions/$sessionId/attachments")
        else PRootKernel.resolveHostPath("/var/minis/attachments")

    private fun save(sessionId: String?, name: String, write: (java.io.OutputStream) -> Unit): File? {
        val dir = attachmentsDir(sessionId) ?: return null
        dir.mkdirs()
        val file = File(dir, name)
        return runCatching { file.outputStream().use(write); file }.getOrNull()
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

### F-091 evidence excerpt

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
// VoiceActivityDetector.kt:596-612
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
```

### F-092 evidence excerpt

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


## Findings added by batch-25

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-093 | Medium | potential | AppDatabase.kt:256-309,318-325; DatabaseVersionGuard.kt:20-26,100-112 | Empty 12→11 migration may fail older Room schema validation despite the documented nullable additive columns; no runtime downgrade test was run | PENDING |
| F-094 | Medium | confirmed | ScheduledTaskStore.kt:39-55; ScheduledTasksViewModel.kt:141-156; ScheduledTaskManager.kt:36-59,86-95,100+ | unsynchronized SharedPreferences JSON read-modify-write can lose concurrent task/run-record updates and race alarm state | PENDING |
| F-095 | Low | confirmed | ProviderDebugMethods.kt:58-77; ProviderMutationMethods.kt:55-64 | provider.types advertises Anthropic custom base URL support while provider.create rejects it | PENDING |

### F-093 evidence excerpt

```kotlin
// AppDatabase.kt:297-309
         * does NOT cover renames, drops, type changes, or changes to the
         * MEANING of existing data (Room cannot detect the last one at all).
         * Those need a real reverse migration — or the version pre-check in
         * [com.openminis.app.data.db.DatabaseVersionGuard], which is the
         * backstop for exactly this case.
         */
        val MIGRATION_12_11 = object : Migration(12, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Intentionally empty. See the doc comment above — the four
                // columns added by MIGRATION_11_12 are left in place.
            }
        }
```

### F-094 evidence excerpt

```kotlin
// ScheduledTaskStore.kt:37-55
    fun get(taskId: String): ScheduledTask? = all().firstOrNull { it.id == taskId }

    fun upsert(task: ScheduledTask) {
        val current = all().filter { it.id != task.id }
        write(current + task)
    }

    fun delete(taskId: String) {
        write(all().filter { it.id != taskId })
    }

    fun clear() {
        prefs.edit().remove(KEY_TASKS).apply()
    }

    private fun write(tasks: List<ScheduledTask>) {
        val arr = JSONArray()
        for (t in tasks) arr.put(t.toJson())
        prefs.edit().putString(KEY_TASKS, arr.toString()).apply()
    }
```

```kotlin
// ScheduledTasksViewModel.kt:141-156
    fun setEnabled(taskId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { manager.setEnabled(taskId, enabled) }
    }

    fun delete(taskId: String) {
        viewModelScope.launch(Dispatchers.IO) { manager.delete(taskId) }
    }

    suspend fun get(taskId: String): ScheduledTask? = withContext(Dispatchers.IO) {
        manager.get(taskId)
    }

    suspend fun upsert(task: ScheduledTask, isNew: Boolean): ScheduledTask =
        withContext(Dispatchers.IO) {
            if (isNew) manager.create(task) else manager.update(task)
        }
```

### F-095 evidence excerpt

```kotlin
// ProviderDebugMethods.kt:58-77
        // T192: Anthropic now supports custom base URL too (Anthropic-
        // compatible endpoints like DeepSeek-anthropic, Bailian-anthropic).
        // iOS LLMProviderFactory.makeAnthropicProvider has always allowed
        // this — Android was the only platform reporting the field as
        // unsupported via RPC `provider.types`.
        val customBaseSupported = type == ProviderType.openAI || type == ProviderType.anthropic
        return JSONObject().apply {
            put("id", type.name)
            put("displayName", type.displayName)
            put("supportedCredentials", supportedCreds)
            put("oauthFlow", when (type) {
                ProviderType.anthropic -> "claude"
                ProviderType.openAI -> "codex"
                else -> JSONObject.NULL
            })
            put("defaultBaseURL", defaultBaseURL(type))
            put("customBaseURLSupported", customBaseSupported)
            put("appendV1SuffixConfigurable", customBaseSupported)
            put("builtInModelIds", builtInIds)
        }
```

```kotlin
// ProviderMutationMethods.kt:55-64
        val customBaseURL = params.optString("customBaseURL", "").ifEmpty { null }
        val appendV1Suffix = params.optBoolean("appendV1Suffix", true)
        val isEnabled = params.optBoolean("isEnabled", true)
        val useResponsesAPI = params.optBoolean("useResponsesAPI", false)
        val seedBuiltInModels = params.optBoolean("seedBuiltInModels", true)

        // Mirrors iOS gating: customBaseURL only honored on OpenAI-shape types.
        if (customBaseURL != null && type != ProviderType.openAI) {
            throw RPCException(-32602, "customBaseURL only supported for providerType=openAI")
        }
```
