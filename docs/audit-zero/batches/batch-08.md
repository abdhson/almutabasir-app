# Batch 08 — ChatViewModel.kt (all 17 ranges) + SessionConcurrencyManager.kt

## نطاق القراءة والتتبع

قُرئ `ChatViewModel.kt:1-13392` كاملًا سطرًا بسطر في 34 مقطعًا (17 نطاق ledger × 800 سطر)، مع تتبع المستدعين في `ChatScreen.kt`, `ChatDao.kt`, `ChatRepository.kt`, `ChatViewModelStore.kt`, `ConversationSync.kt`, `RemoteChatBridge.kt`, `HeadlessTurn.kt`, `AvatarFlow.kt`, `ContextMaintenance.kt`, `BrowserTabPool.kt` و`SessionConcurrencyManager.kt` (131 سطرًا). كل مقتطف أدناه مستخرج آليًا من الملف الحالي وتطابقت علاماته النصية مع المصدر.

ملاحظة فحص: `sessionId` ثابت لكل ViewModel، و`ensureSession()` يُنفَّذ قبل إطلاق streamJob؛ لا يوجد تبديل جلسة عشوائي داخل VM واحد. تسريبات/أخطاء المالك (`_isStreaming`, `streamJob`) هي للدورات المتتالية في نفس الـVM. `!!` في 8494-8498 محمي بشرط محلي غير معلّق؛ `904` مضمون غير null من `ModelSupervisor.checkWhenEnabled`؛ `10364` محمي بـ`healed is Available`.

## F-022 — High — confirmed — cancelStream releases busy state before the cancelled stream job has settled

**الملف والسطور:** `ChatViewModel.kt:12291-12322`.

**المقتطف الحرفي:**

```kotlin
        streamJob?.cancel()
        _isStreaming.value = false
        // T-streaming-side-channel: flush any in-flight delta back into the
        // canonical message so the rest of cancelStream's cleanup (publish
        // overlay excerpt, persist, retry-eligible state) sees the real
        // content rather than a stale pre-stream snapshot.
        flushAllStreamingDeltas()
        // T171: drop activity tracker immediately, don't wait for the
        // streamJob's finally block. When OkHttp is wedged in a blocking
        // execute() call.cancel() may unwind eventually but the finally
        // doesn't run until then — meanwhile RPC chat.session.status would
        // still report isRunning=true and the user thinks the stop button
        // did nothing.
        // [T-android-overlay-reply-status-34599] User-initiated cancel:
        // surface any reply we already streamed + tag outcome as
        // Cancelled so the overlay's glyph reflects the actual end
        // state (⊘) instead of carrying over the prior tool's outcome.
        // nanoMuse: cancellation must be recorded before the immediate tracker teardown.
        SessionActivityTracker.markReplyIncomplete(activeSessionId)
        publishOverlayReplyExcerpt(activeSessionId)
        SessionActivityTracker.clearToolRunning(com.openminis.app.service.ToolOutcome.Cancelled, sessionId = activeSessionId)
        SessionActivityTracker.setInactive(activeSessionId)
        if (isDraft && realSessionId.isNotEmpty() && activeSessionId != sessionId) {
            SessionActivityTracker.markReplyIncomplete(sessionId)
            SessionActivityTracker.setInactive(sessionId)
        }
        // Stop whichever shell the agent loop is actually dispatching against.
        // Before `ensureSession()` that is the draft id; after, the real id.
        // Stopping the wrong one leaves a runaway yt-dlp/ffmpeg alive.
        ExecutionCoordinator.stopCurrentCommand(activeSessionId)
        if (isDraft && realSessionId.isNotEmpty() && activeSessionId != sessionId) {
            // Mid-turn rename: sweep any lingering draft shell too.
```

**التحليل وسيناريو الفشل:** cancel() is asynchronous; _isStreaming flips false immediately while the old job may still be inside blocking OkHttp execute or persistence. A new send can replace streamJob; the old job then reaches its finally and publishes incomplete status / releases slot for the new turn.

**الإصلاح المقترح دون تنفيذ:** Separate stopping from running: keep a per-turn lease, publish stopped UI immediately, but block a replacement turn until the previous lease settles on a non-Main coroutine.

**المخاطر:** job.join() on Main can deadlock; keep Stop responsive.

## F-023 — High — confirmed — resume and post-cancel drain claim streaming only after async preparation

**الملف والسطور:** `ChatViewModel.kt:12689-12718`.

**المقتطف الحرفي:**

```kotlin
        viewModelScope.launch {
            val baseSystemPrompt = buildSystemPrompt()
            val systemPrompt =
                if ((provider as? com.openminis.app.provider.anthropic.AnthropicProvider)?.isOAuth == true) {
                    val prefix = io.github.nanomuse.cloud.ClaudeSignIn.identifier // nanoMuse: empty on a build without it, never throws; the provider refuses the send (#373)
                    if (baseSystemPrompt?.startsWith(prefix) == true) baseSystemPrompt
                    else "$prefix\n\n${baseSystemPrompt ?: ""}"
                } else baseSystemPrompt

            AppLogger.info(TAG_STREAM, "resume _isStreaming=true (sid=$activeSessionId)")
            nmStartStreaming() // nanoMuse: a live turn supersedes a disk reload.
            streamJob = launch(Dispatchers.IO) {
                AppLogger.info(TAG_STREAM, "resume streamJob ENTER sid=$activeSessionId")
                try {
                    SessionConcurrencyManager.acquireSlot(activeSessionId)
                    AppLogger.debug(TAG_STREAM, "resume streamJob slot acquired")
                    SessionActivityTracker.setActive(activeSessionId, onStop = { cancelStream() })
                    val activeFallbackStrategy = run {
                        val groupId = _selectedGroupId.value
                        groupId?.let {
                            providerRepository.config.value.modelGroups.find { g -> g.id == it }?.fallbackStrategy
                        } ?: com.openminis.app.data.model.FallbackStrategy.default
                    }
                    val fallbackProviders = buildFallbackProviders(provider)
                    try {
                        AppLogger.info(TAG_STREAM, "resume runAgentLoop CALL")
                        runAgentLoop(
                            provider = provider,
                            systemPrompt = systemPrompt,
                            fallbackProviders = fallbackProviders,
```

**التحليل وسيناريو الفشل:** resume() clears _canResume but claims _isStreaming only inside a later launched setup; a send can claim streaming in the gap, then resume overwrites streamJob. resumeQueueAfterCancel has the same gap across delay, OAuth token refresh and prompt prep.

**الإصلاح المقترح دون تنفيذ:** Reserve turn ownership synchronously at entry with a turn token; stale setup must abort without replacing streamJob.

**المخاطر:** Do not hold a global mutex across OAuth/network; Stop must stay responsive.

## F-024 — Medium — confirmed — shell output and Hands progress mutate the shared block list on IO

**الملف والسطور:** `ChatViewModel.kt:10331-10362`.

**المقتطف الحرفي:**

```kotlin
                        val safeUrl = com.openminis.app.data.EnvVarRedactor.redactContentIfEnabled(raw).first
                        MinisOpenUrlBroker.offer(safeUrl)
                    }
                    if (cleanedLine.isEmpty() && rawLine.isNotEmpty()) return@lc

                    val displayLine = com.openminis.app.data.EnvVarRedactor.redactContentIfEnabled(cleanedLine).first
                    val idx = toolBlocks.indexOfFirst { it.id == toolId }
                    if (idx >= 0) {
                        val current = toolBlocks[idx].content
                        val updated = if (current.isEmpty()) displayLine else "$current\n$displayLine"
                        // Keep last 50 lines for display
                        val trimmed = updated.lines().takeLast(50).joinToString("\n")
                        toolBlocks[idx] = toolBlocks[idx].copy(content = trimmed)
                        viewModelScope.launch(Dispatchers.Main) {
                            updateAssistantMessage(assistantId, currentText, true, toolBlocks)
                        }
                    }
                },
            )

            // [T-bash-on-demand] M5 self-heal: our bash wrapper returns sentinel
            // 119 when bash vanished (user apk del'd) after we cached it
            // available. Re-probe + reinstall once and rerun THIS command under
            // bash inline, so it still succeeds instead of failing.
            // Accept both the raw sentinel (119) and the wait(2)-encoded status
            // (119 << 8 = 30464) the coordinator may surface.
            if ((result.exitCode == BASH_MISSING_SENTINEL ||
                    result.exitCode == (BASH_MISSING_SENTINEL shl 8)) && bashScript != null) {
                OnDemandBash.markDisappeared()
                val executor = OnDemandBash.Executor { c, t ->
                    ExecutionCoordinator.execute(sessionId = dispatchSessionId, command = c, timeout = t).exitCode
                }
```

**التحليل وسيناريو الفشل:** The shell line callback runs on the agent-loop IO coroutine and edits MutableList<AssistantBlock> that Main callbacks read/copy; observeHandsProgress is launched UNDISPATCHED with no dispatcher, so its collector edits the same list on IO and updateAssistantMessage touches the plain HashMap streamFlushStates.

**الإصلاح المقترح دون تنفيذ:** Confine block mutation and streamFlushStates to Main (or an actor); publish immutable snapshots; launch progress with Main.immediate.

**المخاطر:** Keep sanitization/redaction off Main; guard against late progress overwriting final status.

## F-025 — High — confirmed — cancelled or failed drain discards claimed queued prompts before durable commit

**الملف والسطور:** `ChatViewModel.kt:6303-6334`.

**المقتطف الحرفي:**

```kotlin
        while (_promptQueue.value.isNotEmpty()) {
            val queued = _promptQueue.value
            _promptQueue.value = emptyList()
            Log.i(TAG, "📨[DRAIN] Draining ${queued.size} queued prompt(s): " +
                queued.joinToString(", ") { "${it.id}=\"${it.text.take(20)}...\"" })

            // Flip isQueued=false on corresponding chat messages so they render as sent.
            // T189: also clear queuedPromptId so a later retry of this bubble
            // doesn't try to drop a phantom queue entry (and so the field state
            // matches what retryFromMessage's truncate path now produces).
            val queuedIds = queued.map { it.id }.toSet()
            _messages.value = _messages.value.map { m ->
                if (m.queuedPromptId != null && queuedIds.contains(m.queuedPromptId)) {
                    m.copy(isQueued = false, queuedPromptId = null)
                } else m
            }

            // Build a combined user message (text + images from all queued prompts).
            // Persist as a single row.
            val sid = ensureSession()
            val combinedAttachments = queued.flatMap { it.attachments }
            val prepared = prepareUserAttachments(combinedAttachments, sid)

            // T132: same shape as sendMessage — caption(s) first, then for each
            // image emit "[attached image: <path>]" + ImageData, finally the
            // <user-attached-files> XML. Keeps caption adjacent to image and
            // lets the agent re-read the file via read_image.
            val combinedParts = mutableListOf<AgentContentPart>()
            val combinedText = StringBuilder()
            for (prompt in queued) {
                if (prompt.text.isNotEmpty()) {
                    if (combinedText.isNotEmpty()) combinedText.append("\n\n")
```

**التحليل وسيناريو الفشل:** drainQueuedPrompts snapshots and empties _promptQueue and flips placeholders, then suspends in ensureSession/prepare/appendMessage. Stop during that window cancels the drain; cancelStream sees an empty queue so it cannot restart it, and the prompts disappear with their attachments.

**الإصلاح المقترح دون تنفيذ:** Keep a claimed batch in-flight until the user row commits; on cancel/pre-commit failure restore queue and queued UI.

**المخاطر:** Blind replay can duplicate an ambiguous commit; reconcile by stable message ID.

## F-026 — High — confirmed — empty-session exit cleanup can delete a session that just received a message

**الملف والسطور:** `ChatViewModel.kt:12797-12826`.

**المقتطف الحرفي:**

```kotlin
        if (_isStreaming.value) return
        if (_attachments.value.isNotEmpty()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val count = chatRepository.messageCount(sid)
                if (count > 0) return@launch
                // nanoMuse: protection may have been enabled while the message count was loading.
                if (io.github.nanomuse.guard.SessionAccess.isProtected(sid)) return@launch
                AppLogger.info(
                    TAG,
                    "cleanupIfEmptyOnExit: deleting empty session $sid (no persisted messages)",
                )
                chatRepository.deleteSession(sid)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    ChatViewModelStore.release(sid)
                }
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "cleanupIfEmptyOnExit failed for $sid: ${t.message}")
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    private fun escapeJson(text: String): String {
        val sb = StringBuilder("\"")
        for (c in text) {
            when (c) {
```

**التحليل وسيناريو الفشل:** onDispose launches cleanup; the process-level store can return the same VM when the user re-enters, and send can append a user row after the messageCount read returns 0 but before deleteSession, cascading the fresh message away.

**الإصلاح المقترح دون تنفيذ:** Make empty-delete a conditional delete inside one transaction (count=0 AND not protected AND no active turn); release the store only after commit.

**المخاطر:** Never hold the transaction while touching Main.

## F-027 — High — confirmed — retryLast can delete the current user prompt when the failed assistant had no DB row

**الملف والسطور:** `ChatViewModel.kt:7542-7571`.

**المقتطف الحرفي:**

```kotlin
            if (poppedAssistant != null) {
                val dbMessages = chatRepository.loadMessages(sid)
                val trailingAssistantSortOrder = dbMessages
                    .lastOrNull { it.role == "assistant" }?.sortOrder
                if (trailingAssistantSortOrder != null) {
                    chatRepository.deleteMessagesAfter(sid, trailingAssistantSortOrder)
                    AppLogger.info(
                        TAG_STREAM,
                        "retryLast: deleted trailing assistant row sortOrder=$trailingAssistantSortOrder, kept ${trailingAssistantSortOrder} prior rows",
                    )
                }
            } else {
                AppLogger.info(
                    TAG_STREAM,
                    "retryLast: agentHistory tail was user(tool_result) — no DB cleanup needed",
                )
            }

            // Refresh OAuth token if needed
            if ((provider as? com.openminis.app.provider.anthropic.AnthropicProvider)?.isOAuth == true) {
                try {
                    val activeEntryId = _activeEntryId.value
                    val entry = activeEntryId?.let { id -> providerRepository.config.value.modelEntries.find { it.id == id } }
                    val instance = entry?.let { e -> providerRepository.config.value.instances.find { it.id == e.providerInstanceId } }
                    if (instance != null) {
                        val manager = com.openminis.app.auth.OAuthManager.forInstance(context, instance)
                        val freshToken = manager?.validAccessToken()
                        if (freshToken != null) {
                            val storedKey = providerRepository.loadApiKey(instance.id)
                            if (freshToken != storedKey) {
```

**التحليل وسيناريو الفشل:** An empty assistant turn returns null from persistAssistantTurn; retryLast pops the in-memory assistant, finds the previous completed assistant row and runs deleteMessagesAfter(that sortOrder), removing the current user message and tool results.

**الإصلاح المقترح دون تنفيذ:** Delete only by the failed assistant's exact persisted identity; if it has none, skip DB deletion.

**المخاطر:** Deletion by id must preserve tool_result dependencies and sync tombstones.

## F-028 — High — confirmed — fallback info insertion shifts turnStartBlockIndex and persists the previous turn block

**الملف والسطور:** `ChatViewModel.kt:8999-9028`.

**المقتطف الحرفي:**

```kotlin
                        allToolBlocks.removeAll { it.kind == "info" }
                        allToolBlocks.add(0, AssistantBlock(
                            id = "fallback_info_$turn",
                            kind = "info",
                            content = infoText,
                            toolTitle = "Switched model",
                            toolStatus = ToolBlockStatus.SUCCESS,
                        ))
                        // [T-android-fallback-text-rewind] Same as the retry-
                        // rollback path above: preserve this turn's streamed text
                        // (`turnTextSb`) on screen while we switch providers.
                        // `accumulatedText` hasn't folded it in yet, so bare
                        // `accumulatedText` would rewind the visible reply. The new
                        // provider streams into a fresh `turnTextSb` (reset just
                        // below) and re-publishes `accumulatedText + newTurnText`.
                        withContext(Dispatchers.Main) {
                            updateAssistantMessage(assistantId, accumulatedText + turnTextSb.toString(), true, allToolBlocks)
                        }
                        // Reset turn state for retry with new provider
                        turnTextSb.setLength(0)
                        currentTextBlockSb = null
                        // [T-android-tool-splits-reply-fix] Fresh stream from a
                        // different provider — and the add(0, info) above
                        // shifted every block index anyway.
                        turnTextBlockIdx = -1
                        turnThinking.clear()
                        toolCalls.clear()
                        toolCallSignatures.clear()  // [T-android-gemini3-thoughtsig / #179]
                        // loop continues — will retry collect with currentProvider
                    } else {
```

**التحليل وسيناريو الفشل:** turnStartBlockIndex was captured before the response; add(0, info) shifts all indices by one but the boundary is not incremented, so buildTurnParts starts one block early and duplicates the last block of the previous turn in the DB.

**الإصلاح المقترح دون تنفيذ:** Track turn membership by stable turn id or fix the boundary on every insertion before it.

**المخاطر:** Already-persisted duplicate rows may need separate repair.

## F-029 — High — confirmed — concurrent draft promotion can create two sessions and corrupt the VM alias

**الملف والسطور:** `ChatViewModel.kt:3951-3980`.

**المقتطف الحرفي:**

```kotlin
    private suspend fun ensureSession(): String {
        if (realSessionId.isNotEmpty()) return realSessionId
        val modelId = currentModel?.id ?: providerRepository.allVisibleEntries().firstOrNull()?.model?.id ?: "unknown"
        // [T-memory-global-toggle-settings-ui-android] Snapshot the
        // current in-memory `_memoryEnabled` into the new row. For a
        // draft VM this matches the global default we seeded at
        // construction; if the user flipped /memory on the draft
        // before first send, that choice wins.
        val session = chatRepository.createSession(
            modelId = modelId,
            memoryEnabled = _memoryEnabled.value,
        )
        realSessionId = session.id
        // "New Chat in Group": file the just-promoted draft into its folder.
        // Unconditional (vs iOS setFolderIfUnfiled) — the session is seconds
        // old and nothing else can have filed it yet.
        initialFolderId?.let { chatRepository.setFolderForSessions(it, listOf(session.id)) }
        // Move our cached VM from the draft key ("__new__...") to the real
        // sessionId so re-entering the session reuses the same instance.
        if (isDraft) {
            ChatViewModelStore.rename(sessionId, session.id)
            nmFirstConversation.rebind(fromDraft = sessionId, toReal = session.id) // nanoMuse
            // nanoMuse: the home shell's main chat may have been this draft;
            // prompt addenda (goal creation etc.) follow the id too.
            io.github.nanomuse.home.MainChat.onPromoted(context, sessionId, session.id)
            io.github.nanomuse.chat.SessionAddenda.rebind(sessionId, session.id)
            // Bring every disk/shell resource that was opened with the draft
            // id over to the real id *before* agent tools start running against
            // the persisted session — otherwise the first tool call (e.g.
            // yt-dlp writing into /var/minis/attachments) would land in
```

**التحليل وسيناريو الفشل:** On a draft, toggle memory/thinking and send immediately: both coroutines pass the empty realSessionId check and suspend in createSession. Two sessions A and B are created; the second ChatViewModelStore.rename no longer finds the draft key and overwrites the alias to B while the live store is A.

**الإصلاح المقترح دون تنفيذ:** Serialize promotion with one cancellable owner/Mutex and recheck inside the critical section.

**المخاطر:** A Main-blocking lock would deadlock DAO/migration hops to Main.

## F-030 — High — confirmed — retry and tool-rerun setup jobs are not registered as cancellation owners

**الملف والسطور:** `ChatViewModel.kt:5303-5332`.

**المقتطف الحرفي:**

```kotlin
        // Claim the streaming flag synchronously so a rapid second tap is
        // rejected by the entry guard (same rationale as retryFromMessage T145).
        AppLogger.info(TAG_STREAM, "rerunFromToolBlock _isStreaming=true (sync, sid=$activeSessionId)")
        nmStartStreaming() // nanoMuse: a live turn supersedes a disk reload.

        viewModelScope.launch {
            var streamLaunched = false
            try {
                val sid = realSessionId.takeIf { it.isNotEmpty() } ?: sessionId

                // Locate the DB assistant row holding the target tool_use, and
                // the parts-array index of that tool_use within it.
                val dbMessages = chatRepository.loadMessages(sid)
                var cutRow: MessageEntity? = null
                var cutPartIdx = -1
                outer@ for (entity in dbMessages) {
                    if (entity.role != "assistant") continue
                    val arr = try { org.json.JSONArray(entity.partsJson) } catch (_: Exception) { continue }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (o.optString("type") != "toolUse") continue
                        val tuId = o.optJSONObject("value")?.optString("toolUseId") ?: ""
                        if (tuId == targetToolUseId) {
                            cutRow = entity
                            cutPartIdx = i
                            break@outer
                        }
                    }
                }
                val row = cutRow
```

**التحليل وسيناريو الفشل:** retryFromMessage/rerunFromMessage set _isStreaming and launch a setup coroutine, but streamJob still points at the previous job until runRerunStreamTail assigns it. Clear Chat during the DB setup cancels the old job only; setup resumes and starts a new agent loop that Clear cannot stop.

**الإصلاح المقترح دون تنفيذ:** Assign the setup job to streamJob immediately on every entry path and recheck ownership before handing off.

**المخاطر:** A child launched after cancellation inherits a cancelled parent; use an ownership token.

## F-031 — High — confirmed — clear/delete can be overwritten by a restore started during the mutation, and idle compaction can republish

**الملف والسطور:** `ChatViewModel.kt:5598-5627`.

**المقتطف الحرفي:**

```kotlin
        nmInvalidateSessionRestore() // nanoMuse: deleted history cannot return from an older reload.
        val deletedMessages = messages.subList(index, messages.size).toList()

        // Truncate the UI to everything BEFORE the target message, and drop
        // any queued prompts that belonged to the deleted range so a later
        // auto-drain can't resurrect them.
        val retainedHead = messages.subList(0, index)
        for (m in deletedMessages) {
            m.queuedPromptId?.let { pid ->
                _promptQueue.value = _promptQueue.value.filterNot { it.id == pid }
            }
        }
        _messages.value = retainedHead

        // Scrub stream deltas pointing at truncated messages so they can't
        // resurface into a row that no longer exists.
        val keptIds = retainedHead.mapTo(mutableSetOf()) { it.id }
        retainStreamFlushStates(keptIds)
        if (_streamingById.value.isNotEmpty()) {
            _streamingById.value = _streamingById.value.filterKeys { it in keptIds }
        }

        revokeMemoryWritesInDeletedMessages(deletedMessages)

        val sid = activeSessionId ?: return
        viewModelScope.launch {
            val target = messages[index]
            val cutoffSortOrder = resolveDeleteCutoffSortOrder(sid, messages, index, target)
            if (cutoffSortOrder >= 0) {
                chatRepository.deleteMessagesAfter(sid, cutoffSortOrder)
```

**التحليل وسيناريو الفشل:** deleteFromMessage invalidates the restore running at entry, clears UI, then suspends in DB IO. A pulled-sync reload arriving after the invalidation starts a fresh restore that can read pre-delete rows and publish after the delete commits. clearChat has the same pattern and does not cancel idle compaction.

**الإصلاح المقترح دون تنفيذ:** Use a per-session revision barrier / mutation-pending gate covering writes, and cancel or reject superseded compaction publication.

**المخاطر:** A token captured when IO starts is insufficient; the barrier must cover pending writes.

## F-032 — High — confirmed — queued-turn injection runs before a supervisor STOP is evaluated

**الملف والسطور:** `ChatViewModel.kt:9826-9855`.

**المقتطف الحرفي:**

```kotlin
                if (handled != null) {
                    // Switch loop-scope state to the new bubble. Subsequent
                    // iterations populate `handled.newAssistantId` and slice
                    // `allToolBlocks` from the freshly-zeroed start index
                    // (turnStartBlockIndex captures allToolBlocks.size at
                    // iteration top, so clearing means new turn's blocks
                    // span [0..size).
                    assistantId = handled.newAssistantId
                    accumulatedText = ""
                    allToolBlocks.clear()
                    allToolInputs.clear()
                    toolInputChunkRings.clear()
                    _canResume.value = false
                    continue
                }
                // null return = empty-after-build / drain rejected; fall
                // through to normal next-turn dispatch so the queue doesn't
                // pin the loop indefinitely.
            }
            when (supervisorIntervention?.action) {
                SupervisorAction.REDIRECT -> continue@agentTurns
                SupervisorAction.STOP -> {
                    loopExitedNormally = true
                    break@agentTurns
                }
                else -> Unit
            }
        }
        // Two ways to leave the for-loop above:
        //   (a) `break` from the "no tool calls" happy-path → loopExitedNormally=true,
```

**التحليل وسيناريو الفشل:** When the supervisor blocks a tool with STOP and a prompt was queued, successful queue injection continues before the STOP branch, so the queued prompt starts a new API request after the person saw the stop decision. The new USER identity also resets ephemeralSupervisorSystemPrompt, discarding a REDIRECT scope.

**الإصلاح المقترح دون تنفيذ:** Evaluate terminal STOP before starting a queued task; preserve REDIRECT scope until delivered or explicitly completed.

**المخاطر:** Queued prompts are meant to interrupt old plans; only STOP precedence is a narrow safety fix.

## F-033 — Medium — confirmed — transient retry and fallback keep tool dedupe counters and input rings from the failed attempt

**الملف والسطور:** `ChatViewModel.kt:8876-8905`.

**المقتطف الحرفي:**

```kotlin
                        // Roll back partial blocks from the failed stream attempt so the retried
                        // stream's deltas don't double-append on top of stale content. Previous
                        // turns (everything before turnStartBlockIndex) are preserved.
                        if (allToolBlocks.size > turnStartBlockIndex) {
                            while (allToolBlocks.size > turnStartBlockIndex) {
                                allToolBlocks.removeAt(allToolBlocks.size - 1)
                            }
                            // [T-android-fallback-text-rewind] Keep this turn's
                            // already-streamed text on screen across the rollback.
                            // `accumulatedText` only folds in `turnTextSb` after the
                            // while loop completes successfully, so passing bare
                            // `accumulatedText` here would visibly rewind everything
                            // the user already read this turn. The next attempt
                            // streams into a fresh `turnTextSb` and re-publishes
                            // `accumulatedText + newTurnText`, so this transient
                            // value is overwritten cleanly (no duplication).
                            withContext(Dispatchers.Main) {
                                updateAssistantMessage(assistantId, accumulatedText + turnTextSb.toString(), true, allToolBlocks)
                            }
                        }
                        // T307: SB-based per-turn accumulators reset.
                        turnTextSb.setLength(0)
                        currentTextBlockSb = null
                        // [T-android-tool-splits-reply-fix] The tracked turn
                        // text block was just rolled back with the rest of
                        // this turn's partial blocks.
                        turnTextBlockIdx = -1
                        turnThinking.clear()
                        toolCalls.clear()
                        toolCallSignatures.clear()  // [T-android-gemini3-thoughtsig / #179]
```

**التحليل وسيناريو الفشل:** Partial tool blocks are removed on a transient failure, but dedupeStartCounts, dedupeCompleteCounts, inFlightRenamedId and toolInputChunkRings survive; the retry creates block raw-2 on start but raw on complete, so the executor cannot find the UI block. The fallback reset repeats the omission.

**الإصلاح المقترح دون تنفيذ:** Reset per-attempt tool counters, mappings and rings for both same-provider retry and fallback.

**المخاطر:** Do not clear allToolInputs: completed earlier turns need them.

## F-034 — Medium — confirmed — cancellation after a committed compact marker leaves the durable marker ahead of memory

**الملف والسطور:** `ChatViewModel.kt:2493-2522`.

**المقتطف الحرفي:**

```kotlin
                chatRepository.dao.insertCompactMarker(marker)
                _compactSummary.value = summary
                // Keep the marker in memory so effectiveAgentHistory() can
                // resolve the boundary on the very next outgoing turn.
                // Mirrors iOS `cachedLatestMarker = marker`.
                _cachedLatestMarker = marker
                withContext(Dispatchers.Main) {
                    // Gray out everything in the compacted range; the kept
                    // tail (last N user turns + tool/assistant follow-ups)
                    // stays full opacity. Determined by walking _messages
                    // until we pass the row whose id == lastCompactedDbId.
                    //
                    // Also drop any prior compact-divider system rows — a
                    // session shows at most one divider (the latest marker).
                    // Those old dividers are stored as system messages with
                    // a "compact" iconKind in toolBlocks[0].toolName.
                    val cutoffId: String = lastCompactedDbId
                    var passedCutoff = false   // anchor is guaranteed non-null in v2
                    val cleaned = _messages.value
                        .filterNot { msg ->
                            // Drop prior compact-divider rows; appendSystemInfo
                            // below will re-add the new one.
                            msg.role == "system" &&
                                msg.toolBlocks.firstOrNull()?.toolName == "compact"
                        }
                        .map { msg ->
                            if (msg.role == "system") msg
                            else if (passedCutoff) msg
                            else {
                                val grayed = if (msg.isCompactedHistory) msg
```

**التحليل وسيناريو الفشل:** insertCompactMarker suspends; a cancel delivered after SQLite commit but before the continuation runs skips the cache assignments, so the DB has the new marker while memory keeps the old history until another reload.

**الإصلاح المقترح دون تنفيذ:** Treat durable commit + local installation as one NonCancellable bounded section guarded by a version token.

**المخاطر:** Do not suppress cancellation for the whole summary run.

## F-035 — Medium — confirmed — captionless non-image attachments vanish from the user bubble after reload

**الملف والسطور:** `ChatViewModel.kt:13066-13091`.

**المقتطف الحرفي:**

```kotlin
                // (so the user can delete or scroll past it) but no longer
                // pulls megabytes through the layout pass.
                Log.w(
                    TAG,
                    "toChatMessages: failed to parse partsJson for id=${entity.id} " +
                        "len=${entity.partsJson.length} role=${entity.role}: ${e.javaClass.simpleName}: ${e.message}",
                )
                text = "(message could not be parsed: ${e.javaClass.simpleName}, " +
                    "${entity.partsJson.length} bytes)"
            }

            // Skip user messages with no visible content (toolResult-only internal messages,
            // or messages that were entirely a system-reminder). A user message that is
            // *only* an image attachment (no caption) still has visible content and must
            // not be skipped — restoredImageUris carries it.
            if (entity.role == "user" && text.isBlank() && restoredImageUris.isEmpty()) return@mapNotNull null
            // Skip assistant messages that became empty after stripping system-reminders
            // and have no tool / thinking blocks to fall back on — would otherwise
            // render as a phantom blank assistant bubble.
            if (entity.role == "assistant" && text.isBlank() && blocks.isEmpty()) return@mapNotNull null
            ChatMessage(
                id = entity.id,
                role = entity.role,
                content = text,
                imageUris = restoredImageUris,
                // Image names first, then file names — the invariant
```

**التحليل وسيناريو الفشل:** A captionless document/APK-only send is visible when sent, but on restore its mediaRef goes to restoredAttachmentUris, not restoredImageUris; the user-visibility guard returns null because text is blank and imageUris is empty.

**الإصلاح المقترح دون تنفيذ:** Include restoredAttachmentUris in the user visibility test.

**المخاطر:** Raw mediaRef presence could resurrect missing internal rows.

## F-036 — Medium — confirmed — automatic title generation overwrites a manual rename finished while the request ran

**الملف والسطور:** `ChatViewModel.kt:11974-11996`.

**المقتطف الحرفي:**

```kotlin
                val (title, category, folderName) = parseTitleResponse(response.text)
                if (title.isNotEmpty()) {
                    val sid = realSessionId.ifEmpty { sessionId }
                    chatRepository.updateSessionTitleAndCategory(sid, title, category)
                    withContext(Dispatchers.Main) {
                        _sessionTitle.value = title
                        _sessionCategory.value = category
                    }
                    AppLogger.info("TitleGen", "outcome=set title='$title' category='$category'")
                    // [T-android-auto-grouping] Group assignment is best-effort
                    // and strictly SUBORDINATE to the title: a name that
                    // resolves to nothing is silently dropped (never create a
                    // group from a model's answer), and setFolderIfUnfiled
                    // means a hand-filed session is never overridden by the
                    // model's guess. Mirrors iOS.
                    if (!folderName.isNullOrEmpty()) {
                        // findFolderByName rather than a local equals: it trims
                        // BOTH sides (models routinely echo "Work " with a
                        // trailing space, which an exact equals silently
                        // rejects — the feature then looks intermittently
                        // broken), and because listFolders is ORDER BY
                        // updated_at DESC its first hit is the most recently
                        // updated duplicate. That matters when two devices
```

**التحليل وسيناريو الفشل:** Title generation can take tens of seconds; if the user renames the chat meanwhile, the success path unconditionally writes the generated title, while only the fallback path respects an existing title.

**الإصلاح المقترح دون تنفيذ:** Apply generated titles with an atomic conditional update that fills only untitled rows.

**المخاطر:** A SELECT before UPDATE still races; do not overwrite imported names.

## F-037 — Low — confirmed — system-info notices can reuse message and block IDs within one millisecond

**الملف والسطور:** `ChatViewModel.kt:2140-2169`.

**المقتطف الحرفي:**

```kotlin
    private fun appendSystemInfo(text: String, iconKind: String, payload: String? = null) {
        val block = AssistantBlock(
            id = "sysinfo_${System.currentTimeMillis()}",
            kind = "info",
            content = text,
            toolName = iconKind,
            // Reuse toolArgs as a freeform payload slot — for `iconKind="compact"`
            // this carries the full summary text so the UI can show an info-icon
            // affordance opening a detail sheet (mirrors iOS CompactSummarySheet).
            toolArgs = payload.orEmpty(),
        )
        _messages.value = _messages.value + ChatMessage(
            id = "sysinfo_${System.currentTimeMillis()}",
            role = "system",
            content = "",
            toolBlocks = listOf(block),
        )
    }

    /**
     * Fold the current session history into a single summary stored in
     * `compact_markers`. Mirrors iOS `compactAll()` + Phase-B semantics:
     *
     *   1. Build a compact conversation transcript (role + parts preview).
     *   2. Call the **current provider's non-streaming `sendMessage`** with a
     *      hardcoded summarization system prompt that emphasises preserving
     *      paths/commands/IDs/decisions/errors/open tasks.
     *   3. Persist a `CompactMarkerEntity` via the DAO; publish via
     *      [_compactSummary] so [effectiveAgentHistory] starts injecting it.
     *   4. agentHistory itself is NOT truncated — the audit trail stays.
```

**التحليل وسيناريو الفشل:** Two notices dispatched on Main in the same millisecond (e.g. near-simultaneous download events) get identical message and block IDs, colliding LazyColumn keys.

**الإصلاح المقترح دون تنفيذ:** Generate identity once with UUID or a session-local sequence.

**المخاطر:** Low risk; do not re-randomize on recomposition.

## F-038 — Low — confirmed — first-conversation seeding converts cancellation into a successful continuation

**الملف والسطور:** `ChatViewModel.kt:6841-6866`.

**المقتطف الحرفي:**

```kotlin
    private suspend fun nmSeedFirstConversation() {
        val fc = nmFirstConversation
        val hasSessions = runCatching { chatRepository.observeSessions().first().isNotEmpty() }.getOrDefault(true)
        if (!fc.shouldShowIntro(sessionId, hasOtherSessions = hasSessions)) return
        fc.start(sessionId)
        val intro = fc.intro().mapIndexed { i, text ->
            ChatMessage(
                id = "nm_intro_$i",
                role = "assistant",
                content = text,
                toolBlocks = listOf(AssistantBlock(id = "nm_intro_${i}_text", kind = "text", content = text)),
            )
        }
        _messages.value = intro + _messages.value.filterNot { it.id.startsWith("nm_intro_") }
        if (fc.phase == io.github.nanomuse.onboarding.Phase.ASK_AGENT_NAME) nmShowNamingCard()
    }

    private fun nmShowNamingCard() {
        if (_messages.value.any { it.id == nmNamingCardId }) return
        _messages.value = _messages.value + ChatMessage(
            id = nmNamingCardId,
            role = "system",
            content = "",
            toolBlocks = listOf(AssistantBlock(id = "${nmNamingCardId}_block", kind = "nm_naming")),
        )
    }
```

**التحليل وسيناريو الفشل:** loadSession awaits observeSessions().first(); if the restore is cancelled, runCatching returns true and the non-suspending fc.start/state mutations still run, rebinding onboarding during a live send.

**الإصلاح المقترح دون تنفيذ:** Rethrow CancellationException; catch only DB exceptions.

**المخاطر:** Keep the DB-failure fallback.

## F-039 — Medium — confirmed — SessionConcurrencyManager.acquireSlot fast path is a non-atomic check-then-set

**الملف والسطور:** `SessionConcurrencyManager.kt:31-42`.

**المقتطف الحرفي:**

```kotlin
    suspend fun acquireSlot(sessionId: String) {
        if (_runningSessions.value.size < MAX_CONCURRENT) {
            _runningSessions.value = _runningSessions.value + sessionId
            // [T-STALL-DIAG] Fast path taken — record who now holds slots so a
            // later leak can be traced back to the turn that opened it.
            println(
                "[T-STALL-DIAG] slot ACQUIRED-fast sid=$sessionId " +
                    "running=${_runningSessions.value.size}/$MAX_CONCURRENT " +
                    "holders=${_runningSessions.value.joinToString(",")}",
            )
            return
        }
```

**التحليل وسيناريو الفشل:** Two concurrent acquireSlot calls on IO can both read the same set with free capacity and each compute a new set; the last write wins, so one session silently drops out of runningSessions. Its later releaseSlot then pops a queued waiter while capacity is actually full, over-admitting a sixth session. releaseSlot also pops a waiter when had=false.

**الإصلاح المقترح دون تنفيذ:** Synchronize the fast path (plain set or CAS loop) and only resume a waiter when a real slot was released.

**المخاطر:** Low risk; keep FIFO semantics and the diagnostic logs.

## F-040 — Medium — confirmed — compact revert hides DB and cancellation failures as missing-marker errors

**الملف والسطور:** `ChatViewModel.kt:2677-2706`.

**المقتطف الحرفي:**

```kotlin
        viewModelScope.launch(Dispatchers.IO) {
            AppLogger.info(TAG, "[Compact] ━━━ REVERT ━━━ session=${sid.take(8)} markerId=${current.id.take(8)} v=${current.version}")
            val removed = runCatching { chatRepository.dao.deleteCompactMarker(current.id) }.getOrNull() ?: 0
            if (removed <= 0) {
                Log.w(TAG, "[Compact] revert: deleteCompactMarker returned 0 rows for id=${current.id.take(8)}")
                withContext(Dispatchers.Main) {
                    appendSystemInfo("Revert failed: marker not found in DB.", "compact")
                }
                return@launch
            }

            // Refresh cache to next-most-recent marker (or null).
            val next = chatRepository.dao.latestCompactMarker(sid)
            _cachedLatestMarker = next
            _compactSummary.value = next?.summary

            // Rebuild UI from DB so the previous marker's divider re-emerges
            // (or all dividers vanish if there are no remaining markers).
            // Drop any stale compact-divider system rows first; the reload
            // path will re-insert one only if the new latest marker calls
            // for it.
            withContext(Dispatchers.Main) {
                _messages.value = _messages.value.filterNot { msg ->
                    msg.role == "system" &&
                        msg.toolBlocks.firstOrNull()?.toolName == "compact"
                }
            }

            // Reload session messages — the existing path runs Phase 2.5
            // graying via applyCompactMarkerGraying() with the new cached
```

**التحليل وسيناريو الفشل:** runCatching converts every deletion exception, including CancellationException and IO failures, to 0; the UI then says "marker not found" and continues, and a failure in the following latestCompactMarker query leaves stale local state.

**الإصلاح المقترح دون تنفيذ:** Rethrow cancellation, distinguish zero rows from IO failure, and keep a retryable reload path.

**المخاطر:** A committed delete cannot be rolled back by leaving the cache unchanged.

## ملاحظات تحسينية غير مرفوعة (بدون معرّف)

- صورة الدفعة تُطبَّق ImageBudget بعد قراءة/فك تشفير كل الصور كاملة (11412-11434, 11529-11562): ضغط ذاكرة مؤقت.
- first-chunk watchdog يعيش مع viewModelScope لا مع البث (8363-8375): سجلات كل 10s حتى إخلاء الـVM إن علق read.
- BrowserTabPool يملك scope مستقلًا (evict كل 60s) وonDownloadEvent يلتقط viewModelScope؛ لا dispose في onCleared (1415-1427, 12763-12772): احتباس VM.
- لصق >15000 حرف يكتب إلى cacheDir على خيط الواجهة (1099-1115) ولا يملك الملف؛ نسخ share المنقول على Main (5150-5173).
- pendingSend يحفظ النص والأصل دون نسخة من المرفقات رغم توثيق العكس (3463-3496).
- sessionLoaded يُفتح في finally دون علامة نجاح (4448-4452).
- رفض remote لرسالة queued بمرفقات يرمي المرفق (6507-6519)؛ Avatar يأخذ أول صورة فقط ويمسح الباقي (6567-6588).
- restore مؤجّل أثناء compact وTOCTOU بين cancelTrailingJob والpublish في streamFlushStates (730-740, 10771-10778): محتمل.
- drain/inject قد يرسل رسالة معلَّقة سحبها المستخدم خلال ensureSession/append (6123-6144, 6247-6254).
- drain برسالة مرفقات أصبحت غير قابلة للقراءة ينشر turn فارغًا دون حارس (6303-6372).
- التشخيص يسجل raw='${response.text.take(200)...}' (11974-11981)؛ عرف أنه مقطوع 200 حرف.

## F-022 — High — confirmed — cancelStream releases busy state before the cancelled stream job has settled

**الملف والسطور:** `ChatViewModel.kt:12291-12322`.

**المقتطف الحرفي:**

```kotlin
        streamJob?.cancel()
        _isStreaming.value = false
        // T-streaming-side-channel: flush any in-flight delta back into the
        // canonical message so the rest of cancelStream's cleanup (publish
        // overlay excerpt, persist, retry-eligible state) sees the real
        // content rather than a stale pre-stream snapshot.
        flushAllStreamingDeltas()
        // T171: drop activity tracker immediately, don't wait for the
        // streamJob's finally block. When OkHttp is wedged in a blocking
        // execute() call.cancel() may unwind eventually but the finally
        // doesn't run until then — meanwhile RPC chat.session.status would
        // still report isRunning=true and the user thinks the stop button
        // did nothing.
        // [T-android-overlay-reply-status-34599] User-initiated cancel:
        // surface any reply we already streamed + tag outcome as
        // Cancelled so the overlay's glyph reflects the actual end
        // state (⊘) instead of carrying over the prior tool's outcome.
        // nanoMuse: cancellation must be recorded before the immediate tracker teardown.
        SessionActivityTracker.markReplyIncomplete(activeSessionId)
        publishOverlayReplyExcerpt(activeSessionId)
        SessionActivityTracker.clearToolRunning(com.openminis.app.service.ToolOutcome.Cancelled, sessionId = activeSessionId)
        SessionActivityTracker.setInactive(activeSessionId)
        if (isDraft && realSessionId.isNotEmpty() && activeSessionId != sessionId) {
            SessionActivityTracker.markReplyIncomplete(sessionId)
            SessionActivityTracker.setInactive(sessionId)
        }
        // Stop whichever shell the agent loop is actually dispatching against.
        // Before `ensureSession()` that is the draft id; after, the real id.
        // Stopping the wrong one leaves a runaway yt-dlp/ffmpeg alive.
        ExecutionCoordinator.stopCurrentCommand(activeSessionId)
        if (isDraft && realSessionId.isNotEmpty() && activeSessionId != sessionId) {
            // Mid-turn rename: sweep any lingering draft shell too.
```

**التحليل وسيناريو الفشل:** cancel() is asynchronous; _isStreaming flips false immediately while the old job may still be inside blocking OkHttp execute or persistence. A new send can replace streamJob; the old job then reaches its finally and publishes incomplete status / releases slot for the new turn.

**الإصلاح المقترح دون تنفيذ:** Separate stopping from running: keep a per-turn lease, publish stopped UI immediately, but block a replacement turn until the previous lease settles on a non-Main coroutine.

**المخاطر:** job.join() on Main can deadlock; keep Stop responsive.

## F-023 — High — confirmed — resume and post-cancel drain claim streaming only after async preparation

**الملف والسطور:** `ChatViewModel.kt:12689-12718`.

**المقتطف الحرفي:**

```kotlin
        viewModelScope.launch {
            val baseSystemPrompt = buildSystemPrompt()
            val systemPrompt =
                if ((provider as? com.openminis.app.provider.anthropic.AnthropicProvider)?.isOAuth == true) {
                    val prefix = io.github.nanomuse.cloud.ClaudeSignIn.identifier // nanoMuse: empty on a build without it, never throws; the provider refuses the send (#373)
                    if (baseSystemPrompt?.startsWith(prefix) == true) baseSystemPrompt
                    else "$prefix\n\n${baseSystemPrompt ?: ""}"
                } else baseSystemPrompt

            AppLogger.info(TAG_STREAM, "resume _isStreaming=true (sid=$activeSessionId)")
            nmStartStreaming() // nanoMuse: a live turn supersedes a disk reload.
            streamJob = launch(Dispatchers.IO) {
                AppLogger.info(TAG_STREAM, "resume streamJob ENTER sid=$activeSessionId")
                try {
                    SessionConcurrencyManager.acquireSlot(activeSessionId)
                    AppLogger.debug(TAG_STREAM, "resume streamJob slot acquired")
                    SessionActivityTracker.setActive(activeSessionId, onStop = { cancelStream() })
                    val activeFallbackStrategy = run {
                        val groupId = _selectedGroupId.value
                        groupId?.let {
                            providerRepository.config.value.modelGroups.find { g -> g.id == it }?.fallbackStrategy
                        } ?: com.openminis.app.data.model.FallbackStrategy.default
                    }
                    val fallbackProviders = buildFallbackProviders(provider)
                    try {
                        AppLogger.info(TAG_STREAM, "resume runAgentLoop CALL")
                        runAgentLoop(
                            provider = provider,
                            systemPrompt = systemPrompt,
                            fallbackProviders = fallbackProviders,
```

**التحليل وسيناريو الفشل:** resume() clears _canResume but claims _isStreaming only inside a later launched setup; a send can claim streaming in the gap, then resume overwrites streamJob. resumeQueueAfterCancel has the same gap across delay, OAuth token refresh and prompt prep.

**الإصلاح المقترح دون تنفيذ:** Reserve turn ownership synchronously at entry with a turn token; stale setup must abort without replacing streamJob.

**المخاطر:** Do not hold a global mutex across OAuth/network; Stop must stay responsive.

## F-024 — Medium — confirmed — shell output and Hands progress mutate the shared block list on IO

**الملف والسطور:** `ChatViewModel.kt:10331-10362`.

**المقتطف الحرفي:**

```kotlin
                        val safeUrl = com.openminis.app.data.EnvVarRedactor.redactContentIfEnabled(raw).first
                        MinisOpenUrlBroker.offer(safeUrl)
                    }
                    if (cleanedLine.isEmpty() && rawLine.isNotEmpty()) return@lc

                    val displayLine = com.openminis.app.data.EnvVarRedactor.redactContentIfEnabled(cleanedLine).first
                    val idx = toolBlocks.indexOfFirst { it.id == toolId }
                    if (idx >= 0) {
                        val current = toolBlocks[idx].content
                        val updated = if (current.isEmpty()) displayLine else "$current\n$displayLine"
                        // Keep last 50 lines for display
                        val trimmed = updated.lines().takeLast(50).joinToString("\n")
                        toolBlocks[idx] = toolBlocks[idx].copy(content = trimmed)
                        viewModelScope.launch(Dispatchers.Main) {
                            updateAssistantMessage(assistantId, currentText, true, toolBlocks)
                        }
                    }
                },
            )

            // [T-bash-on-demand] M5 self-heal: our bash wrapper returns sentinel
            // 119 when bash vanished (user apk del'd) after we cached it
            // available. Re-probe + reinstall once and rerun THIS command under
            // bash inline, so it still succeeds instead of failing.
            // Accept both the raw sentinel (119) and the wait(2)-encoded status
            // (119 << 8 = 30464) the coordinator may surface.
            if ((result.exitCode == BASH_MISSING_SENTINEL ||
                    result.exitCode == (BASH_MISSING_SENTINEL shl 8)) && bashScript != null) {
                OnDemandBash.markDisappeared()
                val executor = OnDemandBash.Executor { c, t ->
                    ExecutionCoordinator.execute(sessionId = dispatchSessionId, command = c, timeout = t).exitCode
                }
```

**التحليل وسيناريو الفشل:** The shell line callback runs on the agent-loop IO coroutine and edits MutableList<AssistantBlock> that Main callbacks read/copy; observeHandsProgress is launched UNDISPATCHED with no dispatcher, so its collector edits the same list on IO and updateAssistantMessage touches the plain HashMap streamFlushStates.

**الإصلاح المقترح دون تنفيذ:** Confine block mutation and streamFlushStates to Main (or an actor); publish immutable snapshots; launch progress with Main.immediate.

**المخاطر:** Keep sanitization/redaction off Main; guard against late progress overwriting final status.

## F-025 — High — confirmed — cancelled or failed drain discards claimed queued prompts before durable commit

**الملف والسطور:** `ChatViewModel.kt:6303-6334`.

**المقتطف الحرفي:**

```kotlin
        while (_promptQueue.value.isNotEmpty()) {
            val queued = _promptQueue.value
            _promptQueue.value = emptyList()
            Log.i(TAG, "📨[DRAIN] Draining ${queued.size} queued prompt(s): " +
                queued.joinToString(", ") { "${it.id}=\"${it.text.take(20)}...\"" })

            // Flip isQueued=false on corresponding chat messages so they render as sent.
            // T189: also clear queuedPromptId so a later retry of this bubble
            // doesn't try to drop a phantom queue entry (and so the field state
            // matches what retryFromMessage's truncate path now produces).
            val queuedIds = queued.map { it.id }.toSet()
            _messages.value = _messages.value.map { m ->
                if (m.queuedPromptId != null && queuedIds.contains(m.queuedPromptId)) {
                    m.copy(isQueued = false, queuedPromptId = null)
                } else m
            }

            // Build a combined user message (text + images from all queued prompts).
            // Persist as a single row.
            val sid = ensureSession()
            val combinedAttachments = queued.flatMap { it.attachments }
            val prepared = prepareUserAttachments(combinedAttachments, sid)

            // T132: same shape as sendMessage — caption(s) first, then for each
            // image emit "[attached image: <path>]" + ImageData, finally the
            // <user-attached-files> XML. Keeps caption adjacent to image and
            // lets the agent re-read the file via read_image.
            val combinedParts = mutableListOf<AgentContentPart>()
            val combinedText = StringBuilder()
            for (prompt in queued) {
                if (prompt.text.isNotEmpty()) {
                    if (combinedText.isNotEmpty()) combinedText.append("\n\n")
```

**التحليل وسيناريو الفشل:** drainQueuedPrompts snapshots and empties _promptQueue and flips placeholders, then suspends in ensureSession/prepare/appendMessage. Stop during that window cancels the drain; cancelStream sees an empty queue so it cannot restart it, and the prompts disappear with their attachments.

**الإصلاح المقترح دون تنفيذ:** Keep a claimed batch in-flight until the user row commits; on cancel/pre-commit failure restore queue and queued UI.

**المخاطر:** Blind replay can duplicate an ambiguous commit; reconcile by stable message ID.

## F-026 — High — confirmed — empty-session exit cleanup can delete a session that just received a message

**الملف والسطور:** `ChatViewModel.kt:12797-12826`.

**المقتطف الحرفي:**

```kotlin
        if (_isStreaming.value) return
        if (_attachments.value.isNotEmpty()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val count = chatRepository.messageCount(sid)
                if (count > 0) return@launch
                // nanoMuse: protection may have been enabled while the message count was loading.
                if (io.github.nanomuse.guard.SessionAccess.isProtected(sid)) return@launch
                AppLogger.info(
                    TAG,
                    "cleanupIfEmptyOnExit: deleting empty session $sid (no persisted messages)",
                )
                chatRepository.deleteSession(sid)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    ChatViewModelStore.release(sid)
                }
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "cleanupIfEmptyOnExit failed for $sid: ${t.message}")
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    private fun escapeJson(text: String): String {
        val sb = StringBuilder("\"")
        for (c in text) {
            when (c) {
```

**التحليل وسيناريو الفشل:** onDispose launches cleanup; the process-level store can return the same VM when the user re-enters, and send can append a user row after the messageCount read returns 0 but before deleteSession, cascading the fresh message away.

**الإصلاح المقترح دون تنفيذ:** Make empty-delete a conditional delete inside one transaction (count=0 AND not protected AND no active turn); release the store only after commit.

**المخاطر:** Never hold the transaction while touching Main.

## F-027 — High — confirmed — retryLast can delete the current user prompt when the failed assistant had no DB row

**الملف والسطور:** `ChatViewModel.kt:7542-7571`.

**المقتطف الحرفي:**

```kotlin
            if (poppedAssistant != null) {
                val dbMessages = chatRepository.loadMessages(sid)
                val trailingAssistantSortOrder = dbMessages
                    .lastOrNull { it.role == "assistant" }?.sortOrder
                if (trailingAssistantSortOrder != null) {
                    chatRepository.deleteMessagesAfter(sid, trailingAssistantSortOrder)
                    AppLogger.info(
                        TAG_STREAM,
                        "retryLast: deleted trailing assistant row sortOrder=$trailingAssistantSortOrder, kept ${trailingAssistantSortOrder} prior rows",
                    )
                }
            } else {
                AppLogger.info(
                    TAG_STREAM,
                    "retryLast: agentHistory tail was user(tool_result) — no DB cleanup needed",
                )
            }

            // Refresh OAuth token if needed
            if ((provider as? com.openminis.app.provider.anthropic.AnthropicProvider)?.isOAuth == true) {
                try {
                    val activeEntryId = _activeEntryId.value
                    val entry = activeEntryId?.let { id -> providerRepository.config.value.modelEntries.find { it.id == id } }
                    val instance = entry?.let { e -> providerRepository.config.value.instances.find { it.id == e.providerInstanceId } }
                    if (instance != null) {
                        val manager = com.openminis.app.auth.OAuthManager.forInstance(context, instance)
                        val freshToken = manager?.validAccessToken()
                        if (freshToken != null) {
                            val storedKey = providerRepository.loadApiKey(instance.id)
                            if (freshToken != storedKey) {
```

**التحليل وسيناريو الفشل:** An empty assistant turn returns null from persistAssistantTurn; retryLast pops the in-memory assistant, finds the previous completed assistant row and runs deleteMessagesAfter(that sortOrder), removing the current user message and tool results.

**الإصلاح المقترح دون تنفيذ:** Delete only by the failed assistant's exact persisted identity; if it has none, skip DB deletion.

**المخاطر:** Deletion by id must preserve tool_result dependencies and sync tombstones.

## F-028 — High — confirmed — fallback info insertion shifts turnStartBlockIndex and persists the previous turn block

**الملف والسطور:** `ChatViewModel.kt:8999-9028`.

**المقتطف الحرفي:**

```kotlin
                        allToolBlocks.removeAll { it.kind == "info" }
                        allToolBlocks.add(0, AssistantBlock(
                            id = "fallback_info_$turn",
                            kind = "info",
                            content = infoText,
                            toolTitle = "Switched model",
                            toolStatus = ToolBlockStatus.SUCCESS,
                        ))
                        // [T-android-fallback-text-rewind] Same as the retry-
                        // rollback path above: preserve this turn's streamed text
                        // (`turnTextSb`) on screen while we switch providers.
                        // `accumulatedText` hasn't folded it in yet, so bare
                        // `accumulatedText` would rewind the visible reply. The new
                        // provider streams into a fresh `turnTextSb` (reset just
                        // below) and re-publishes `accumulatedText + newTurnText`.
                        withContext(Dispatchers.Main) {
                            updateAssistantMessage(assistantId, accumulatedText + turnTextSb.toString(), true, allToolBlocks)
                        }
                        // Reset turn state for retry with new provider
                        turnTextSb.setLength(0)
                        currentTextBlockSb = null
                        // [T-android-tool-splits-reply-fix] Fresh stream from a
                        // different provider — and the add(0, info) above
                        // shifted every block index anyway.
                        turnTextBlockIdx = -1
                        turnThinking.clear()
                        toolCalls.clear()
                        toolCallSignatures.clear()  // [T-android-gemini3-thoughtsig / #179]
                        // loop continues — will retry collect with currentProvider
                    } else {
```

**التحليل وسيناريو الفشل:** turnStartBlockIndex was captured before the response; add(0, info) shifts all indices by one but the boundary is not incremented, so buildTurnParts starts one block early and duplicates the last block of the previous turn in the DB.

**الإصلاح المقترح دون تنفيذ:** Track turn membership by stable turn id or fix the boundary on every insertion before it.

**المخاطر:** Already-persisted duplicate rows may need separate repair.

## F-029 — High — confirmed — concurrent draft promotion can create two sessions and corrupt the VM alias

**الملف والسطور:** `ChatViewModel.kt:3951-3980`.

**المقتطف الحرفي:**

```kotlin
    private suspend fun ensureSession(): String {
        if (realSessionId.isNotEmpty()) return realSessionId
        val modelId = currentModel?.id ?: providerRepository.allVisibleEntries().firstOrNull()?.model?.id ?: "unknown"
        // [T-memory-global-toggle-settings-ui-android] Snapshot the
        // current in-memory `_memoryEnabled` into the new row. For a
        // draft VM this matches the global default we seeded at
        // construction; if the user flipped /memory on the draft
        // before first send, that choice wins.
        val session = chatRepository.createSession(
            modelId = modelId,
            memoryEnabled = _memoryEnabled.value,
        )
        realSessionId = session.id
        // "New Chat in Group": file the just-promoted draft into its folder.
        // Unconditional (vs iOS setFolderIfUnfiled) — the session is seconds
        // old and nothing else can have filed it yet.
        initialFolderId?.let { chatRepository.setFolderForSessions(it, listOf(session.id)) }
        // Move our cached VM from the draft key ("__new__...") to the real
        // sessionId so re-entering the session reuses the same instance.
        if (isDraft) {
            ChatViewModelStore.rename(sessionId, session.id)
            nmFirstConversation.rebind(fromDraft = sessionId, toReal = session.id) // nanoMuse
            // nanoMuse: the home shell's main chat may have been this draft;
            // prompt addenda (goal creation etc.) follow the id too.
            io.github.nanomuse.home.MainChat.onPromoted(context, sessionId, session.id)
            io.github.nanomuse.chat.SessionAddenda.rebind(sessionId, session.id)
            // Bring every disk/shell resource that was opened with the draft
            // id over to the real id *before* agent tools start running against
            // the persisted session — otherwise the first tool call (e.g.
            // yt-dlp writing into /var/minis/attachments) would land in
```

**التحليل وسيناريو الفشل:** On a draft, toggle memory/thinking and send immediately: both coroutines pass the empty realSessionId check and suspend in createSession. Two sessions A and B are created; the second ChatViewModelStore.rename no longer finds the draft key and overwrites the alias to B while the live store is A.

**الإصلاح المقترح دون تنفيذ:** Serialize promotion with one cancellable owner/Mutex and recheck inside the critical section.

**المخاطر:** A Main-blocking lock would deadlock DAO/migration hops to Main.

## F-030 — High — confirmed — retry and tool-rerun setup jobs are not registered as cancellation owners

**الملف والسطور:** `ChatViewModel.kt:5303-5332`.

**المقتطف الحرفي:**

```kotlin
        // Claim the streaming flag synchronously so a rapid second tap is
        // rejected by the entry guard (same rationale as retryFromMessage T145).
        AppLogger.info(TAG_STREAM, "rerunFromToolBlock _isStreaming=true (sync, sid=$activeSessionId)")
        nmStartStreaming() // nanoMuse: a live turn supersedes a disk reload.

        viewModelScope.launch {
            var streamLaunched = false
            try {
                val sid = realSessionId.takeIf { it.isNotEmpty() } ?: sessionId

                // Locate the DB assistant row holding the target tool_use, and
                // the parts-array index of that tool_use within it.
                val dbMessages = chatRepository.loadMessages(sid)
                var cutRow: MessageEntity? = null
                var cutPartIdx = -1
                outer@ for (entity in dbMessages) {
                    if (entity.role != "assistant") continue
                    val arr = try { org.json.JSONArray(entity.partsJson) } catch (_: Exception) { continue }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (o.optString("type") != "toolUse") continue
                        val tuId = o.optJSONObject("value")?.optString("toolUseId") ?: ""
                        if (tuId == targetToolUseId) {
                            cutRow = entity
                            cutPartIdx = i
                            break@outer
                        }
                    }
                }
                val row = cutRow
```

**التحليل وسيناريو الفشل:** retryFromMessage/rerunFromMessage set _isStreaming and launch a setup coroutine, but streamJob still points at the previous job until runRerunStreamTail assigns it. Clear Chat during the DB setup cancels the old job only; setup resumes and starts a new agent loop that Clear cannot stop.

**الإصلاح المقترح دون تنفيذ:** Assign the setup job to streamJob immediately on every entry path and recheck ownership before handing off.

**المخاطر:** A child launched after cancellation inherits a cancelled parent; use an ownership token.

## F-031 — High — confirmed — clear/delete can be overwritten by a restore started during the mutation, and idle compaction can republish

**الملف والسطور:** `ChatViewModel.kt:5598-5627`.

**المقتطف الحرفي:**

```kotlin
        nmInvalidateSessionRestore() // nanoMuse: deleted history cannot return from an older reload.
        val deletedMessages = messages.subList(index, messages.size).toList()

        // Truncate the UI to everything BEFORE the target message, and drop
        // any queued prompts that belonged to the deleted range so a later
        // auto-drain can't resurrect them.
        val retainedHead = messages.subList(0, index)
        for (m in deletedMessages) {
            m.queuedPromptId?.let { pid ->
                _promptQueue.value = _promptQueue.value.filterNot { it.id == pid }
            }
        }
        _messages.value = retainedHead

        // Scrub stream deltas pointing at truncated messages so they can't
        // resurface into a row that no longer exists.
        val keptIds = retainedHead.mapTo(mutableSetOf()) { it.id }
        retainStreamFlushStates(keptIds)
        if (_streamingById.value.isNotEmpty()) {
            _streamingById.value = _streamingById.value.filterKeys { it in keptIds }
        }

        revokeMemoryWritesInDeletedMessages(deletedMessages)

        val sid = activeSessionId ?: return
        viewModelScope.launch {
            val target = messages[index]
            val cutoffSortOrder = resolveDeleteCutoffSortOrder(sid, messages, index, target)
            if (cutoffSortOrder >= 0) {
                chatRepository.deleteMessagesAfter(sid, cutoffSortOrder)
```

**التحليل وسيناريو الفشل:** deleteFromMessage invalidates the restore running at entry, clears UI, then suspends in DB IO. A pulled-sync reload arriving after the invalidation starts a fresh restore that can read pre-delete rows and publish after the delete commits. clearChat has the same pattern and does not cancel idle compaction.

**الإصلاح المقترح دون تنفيذ:** Use a per-session revision barrier / mutation-pending gate covering writes, and cancel or reject superseded compaction publication.

**المخاطر:** A token captured when IO starts is insufficient; the barrier must cover pending writes.

## F-032 — High — confirmed — queued-turn injection runs before a supervisor STOP is evaluated

**الملف والسطور:** `ChatViewModel.kt:9826-9855`.

**المقتطف الحرفي:**

```kotlin
                if (handled != null) {
                    // Switch loop-scope state to the new bubble. Subsequent
                    // iterations populate `handled.newAssistantId` and slice
                    // `allToolBlocks` from the freshly-zeroed start index
                    // (turnStartBlockIndex captures allToolBlocks.size at
                    // iteration top, so clearing means new turn's blocks
                    // span [0..size).
                    assistantId = handled.newAssistantId
                    accumulatedText = ""
                    allToolBlocks.clear()
                    allToolInputs.clear()
                    toolInputChunkRings.clear()
                    _canResume.value = false
                    continue
                }
                // null return = empty-after-build / drain rejected; fall
                // through to normal next-turn dispatch so the queue doesn't
                // pin the loop indefinitely.
            }
            when (supervisorIntervention?.action) {
                SupervisorAction.REDIRECT -> continue@agentTurns
                SupervisorAction.STOP -> {
                    loopExitedNormally = true
                    break@agentTurns
                }
                else -> Unit
            }
        }
        // Two ways to leave the for-loop above:
        //   (a) `break` from the "no tool calls" happy-path → loopExitedNormally=true,
```

**التحليل وسيناريو الفشل:** When the supervisor blocks a tool with STOP and a prompt was queued, successful queue injection continues before the STOP branch, so the queued prompt starts a new API request after the person saw the stop decision. The new USER identity also resets ephemeralSupervisorSystemPrompt, discarding a REDIRECT scope.

**الإصلاح المقترح دون تنفيذ:** Evaluate terminal STOP before starting a queued task; preserve REDIRECT scope until delivered or explicitly completed.

**المخاطر:** Queued prompts are meant to interrupt old plans; only STOP precedence is a narrow safety fix.

## F-033 — Medium — confirmed — transient retry and fallback keep tool dedupe counters and input rings from the failed attempt

**الملف والسطور:** `ChatViewModel.kt:8876-8905`.

**المقتطف الحرفي:**

```kotlin
                        // Roll back partial blocks from the failed stream attempt so the retried
                        // stream's deltas don't double-append on top of stale content. Previous
                        // turns (everything before turnStartBlockIndex) are preserved.
                        if (allToolBlocks.size > turnStartBlockIndex) {
                            while (allToolBlocks.size > turnStartBlockIndex) {
                                allToolBlocks.removeAt(allToolBlocks.size - 1)
                            }
                            // [T-android-fallback-text-rewind] Keep this turn's
                            // already-streamed text on screen across the rollback.
                            // `accumulatedText` only folds in `turnTextSb` after the
                            // while loop completes successfully, so passing bare
                            // `accumulatedText` here would visibly rewind everything
                            // the user already read this turn. The next attempt
                            // streams into a fresh `turnTextSb` and re-publishes
                            // `accumulatedText + newTurnText`, so this transient
                            // value is overwritten cleanly (no duplication).
                            withContext(Dispatchers.Main) {
                                updateAssistantMessage(assistantId, accumulatedText + turnTextSb.toString(), true, allToolBlocks)
                            }
                        }
                        // T307: SB-based per-turn accumulators reset.
                        turnTextSb.setLength(0)
                        currentTextBlockSb = null
                        // [T-android-tool-splits-reply-fix] The tracked turn
                        // text block was just rolled back with the rest of
                        // this turn's partial blocks.
                        turnTextBlockIdx = -1
                        turnThinking.clear()
                        toolCalls.clear()
                        toolCallSignatures.clear()  // [T-android-gemini3-thoughtsig / #179]
```

**التحليل وسيناريو الفشل:** Partial tool blocks are removed on a transient failure, but dedupeStartCounts, dedupeCompleteCounts, inFlightRenamedId and toolInputChunkRings survive; the retry creates block raw-2 on start but raw on complete, so the executor cannot find the UI block. The fallback reset repeats the omission.

**الإصلاح المقترح دون تنفيذ:** Reset per-attempt tool counters, mappings and rings for both same-provider retry and fallback.

**المخاطر:** Do not clear allToolInputs: completed earlier turns need them.

## F-034 — Medium — confirmed — cancellation after a committed compact marker leaves the durable marker ahead of memory

**الملف والسطور:** `ChatViewModel.kt:2493-2522`.

**المقتطف الحرفي:**

```kotlin
                chatRepository.dao.insertCompactMarker(marker)
                _compactSummary.value = summary
                // Keep the marker in memory so effectiveAgentHistory() can
                // resolve the boundary on the very next outgoing turn.
                // Mirrors iOS `cachedLatestMarker = marker`.
                _cachedLatestMarker = marker
                withContext(Dispatchers.Main) {
                    // Gray out everything in the compacted range; the kept
                    // tail (last N user turns + tool/assistant follow-ups)
                    // stays full opacity. Determined by walking _messages
                    // until we pass the row whose id == lastCompactedDbId.
                    //
                    // Also drop any prior compact-divider system rows — a
                    // session shows at most one divider (the latest marker).
                    // Those old dividers are stored as system messages with
                    // a "compact" iconKind in toolBlocks[0].toolName.
                    val cutoffId: String = lastCompactedDbId
                    var passedCutoff = false   // anchor is guaranteed non-null in v2
                    val cleaned = _messages.value
                        .filterNot { msg ->
                            // Drop prior compact-divider rows; appendSystemInfo
                            // below will re-add the new one.
                            msg.role == "system" &&
                                msg.toolBlocks.firstOrNull()?.toolName == "compact"
                        }
                        .map { msg ->
                            if (msg.role == "system") msg
                            else if (passedCutoff) msg
                            else {
                                val grayed = if (msg.isCompactedHistory) msg
```

**التحليل وسيناريو الفشل:** insertCompactMarker suspends; a cancel delivered after SQLite commit but before the continuation runs skips the cache assignments, so the DB has the new marker while memory keeps the old history until another reload.

**الإصلاح المقترح دون تنفيذ:** Treat durable commit + local installation as one NonCancellable bounded section guarded by a version token.

**المخاطر:** Do not suppress cancellation for the whole summary run.

## F-035 — Medium — confirmed — captionless non-image attachments vanish from the user bubble after reload

**الملف والسطور:** `ChatViewModel.kt:13066-13091`.

**المقتطف الحرفي:**

```kotlin
                // (so the user can delete or scroll past it) but no longer
                // pulls megabytes through the layout pass.
                Log.w(
                    TAG,
                    "toChatMessages: failed to parse partsJson for id=${entity.id} " +
                        "len=${entity.partsJson.length} role=${entity.role}: ${e.javaClass.simpleName}: ${e.message}",
                )
                text = "(message could not be parsed: ${e.javaClass.simpleName}, " +
                    "${entity.partsJson.length} bytes)"
            }

            // Skip user messages with no visible content (toolResult-only internal messages,
            // or messages that were entirely a system-reminder). A user message that is
            // *only* an image attachment (no caption) still has visible content and must
            // not be skipped — restoredImageUris carries it.
            if (entity.role == "user" && text.isBlank() && restoredImageUris.isEmpty()) return@mapNotNull null
            // Skip assistant messages that became empty after stripping system-reminders
            // and have no tool / thinking blocks to fall back on — would otherwise
            // render as a phantom blank assistant bubble.
            if (entity.role == "assistant" && text.isBlank() && blocks.isEmpty()) return@mapNotNull null
            ChatMessage(
                id = entity.id,
                role = entity.role,
                content = text,
                imageUris = restoredImageUris,
                // Image names first, then file names — the invariant
```

**التحليل وسيناريو الفشل:** A captionless document/APK-only send is visible when sent, but on restore its mediaRef goes to restoredAttachmentUris, not restoredImageUris; the user-visibility guard returns null because text is blank and imageUris is empty.

**الإصلاح المقترح دون تنفيذ:** Include restoredAttachmentUris in the user visibility test.

**المخاطر:** Raw mediaRef presence could resurrect missing internal rows.

## F-036 — Medium — confirmed — automatic title generation overwrites a manual rename finished while the request ran

**الملف والسطور:** `ChatViewModel.kt:11974-11996`.

**المقتطف الحرفي:**

```kotlin
                val (title, category, folderName) = parseTitleResponse(response.text)
                if (title.isNotEmpty()) {
                    val sid = realSessionId.ifEmpty { sessionId }
                    chatRepository.updateSessionTitleAndCategory(sid, title, category)
                    withContext(Dispatchers.Main) {
                        _sessionTitle.value = title
                        _sessionCategory.value = category
                    }
                    AppLogger.info("TitleGen", "outcome=set title='$title' category='$category'")
                    // [T-android-auto-grouping] Group assignment is best-effort
                    // and strictly SUBORDINATE to the title: a name that
                    // resolves to nothing is silently dropped (never create a
                    // group from a model's answer), and setFolderIfUnfiled
                    // means a hand-filed session is never overridden by the
                    // model's guess. Mirrors iOS.
                    if (!folderName.isNullOrEmpty()) {
                        // findFolderByName rather than a local equals: it trims
                        // BOTH sides (models routinely echo "Work " with a
                        // trailing space, which an exact equals silently
                        // rejects — the feature then looks intermittently
                        // broken), and because listFolders is ORDER BY
                        // updated_at DESC its first hit is the most recently
                        // updated duplicate. That matters when two devices
```

**التحليل وسيناريو الفشل:** Title generation can take tens of seconds; if the user renames the chat meanwhile, the success path unconditionally writes the generated title, while only the fallback path respects an existing title.

**الإصلاح المقترح دون تنفيذ:** Apply generated titles with an atomic conditional update that fills only untitled rows.

**المخاطر:** A SELECT before UPDATE still races; do not overwrite imported names.

## F-037 — Low — confirmed — system-info notices can reuse message and block IDs within one millisecond

**الملف والسطور:** `ChatViewModel.kt:2140-2169`.

**المقتطف الحرفي:**

```kotlin
    private fun appendSystemInfo(text: String, iconKind: String, payload: String? = null) {
        val block = AssistantBlock(
            id = "sysinfo_${System.currentTimeMillis()}",
            kind = "info",
            content = text,
            toolName = iconKind,
            // Reuse toolArgs as a freeform payload slot — for `iconKind="compact"`
            // this carries the full summary text so the UI can show an info-icon
            // affordance opening a detail sheet (mirrors iOS CompactSummarySheet).
            toolArgs = payload.orEmpty(),
        )
        _messages.value = _messages.value + ChatMessage(
            id = "sysinfo_${System.currentTimeMillis()}",
            role = "system",
            content = "",
            toolBlocks = listOf(block),
        )
    }

    /**
     * Fold the current session history into a single summary stored in
     * `compact_markers`. Mirrors iOS `compactAll()` + Phase-B semantics:
     *
     *   1. Build a compact conversation transcript (role + parts preview).
     *   2. Call the **current provider's non-streaming `sendMessage`** with a
     *      hardcoded summarization system prompt that emphasises preserving
     *      paths/commands/IDs/decisions/errors/open tasks.
     *   3. Persist a `CompactMarkerEntity` via the DAO; publish via
     *      [_compactSummary] so [effectiveAgentHistory] starts injecting it.
     *   4. agentHistory itself is NOT truncated — the audit trail stays.
```

**التحليل وسيناريو الفشل:** Two notices dispatched on Main in the same millisecond (e.g. near-simultaneous download events) get identical message and block IDs, colliding LazyColumn keys.

**الإصلاح المقترح دون تنفيذ:** Generate identity once with UUID or a session-local sequence.

**المخاطر:** Low risk; do not re-randomize on recomposition.

## F-038 — Low — confirmed — first-conversation seeding converts cancellation into a successful continuation

**الملف والسطور:** `ChatViewModel.kt:6841-6866`.

**المقتطف الحرفي:**

```kotlin
    private suspend fun nmSeedFirstConversation() {
        val fc = nmFirstConversation
        val hasSessions = runCatching { chatRepository.observeSessions().first().isNotEmpty() }.getOrDefault(true)
        if (!fc.shouldShowIntro(sessionId, hasOtherSessions = hasSessions)) return
        fc.start(sessionId)
        val intro = fc.intro().mapIndexed { i, text ->
            ChatMessage(
                id = "nm_intro_$i",
                role = "assistant",
                content = text,
                toolBlocks = listOf(AssistantBlock(id = "nm_intro_${i}_text", kind = "text", content = text)),
            )
        }
        _messages.value = intro + _messages.value.filterNot { it.id.startsWith("nm_intro_") }
        if (fc.phase == io.github.nanomuse.onboarding.Phase.ASK_AGENT_NAME) nmShowNamingCard()
    }

    private fun nmShowNamingCard() {
        if (_messages.value.any { it.id == nmNamingCardId }) return
        _messages.value = _messages.value + ChatMessage(
            id = nmNamingCardId,
            role = "system",
            content = "",
            toolBlocks = listOf(AssistantBlock(id = "${nmNamingCardId}_block", kind = "nm_naming")),
        )
    }
```

**التحليل وسيناريو الفشل:** loadSession awaits observeSessions().first(); if the restore is cancelled, runCatching returns true and the non-suspending fc.start/state mutations still run, rebinding onboarding during a live send.

**الإصلاح المقترح دون تنفيذ:** Rethrow CancellationException; catch only DB exceptions.

**المخاطر:** Keep the DB-failure fallback.

## F-039 — Medium — confirmed — SessionConcurrencyManager.acquireSlot fast path is a non-atomic check-then-set

**الملف والسطور:** `SessionConcurrencyManager.kt:31-42`.

**المقتطف الحرفي:**

```kotlin
    suspend fun acquireSlot(sessionId: String) {
        if (_runningSessions.value.size < MAX_CONCURRENT) {
            _runningSessions.value = _runningSessions.value + sessionId
            // [T-STALL-DIAG] Fast path taken — record who now holds slots so a
            // later leak can be traced back to the turn that opened it.
            println(
                "[T-STALL-DIAG] slot ACQUIRED-fast sid=$sessionId " +
                    "running=${_runningSessions.value.size}/$MAX_CONCURRENT " +
                    "holders=${_runningSessions.value.joinToString(",")}",
            )
            return
        }
```

**التحليل وسيناريو الفشل:** Two concurrent acquireSlot calls on IO can both read the same set with free capacity and each compute a new set; the last write wins, so one session silently drops out of runningSessions. Its later releaseSlot then pops a queued waiter while capacity is actually full, over-admitting a sixth session. releaseSlot also pops a waiter when had=false.

**الإصلاح المقترح دون تنفيذ:** Synchronize the fast path (plain set or CAS loop) and only resume a waiter when a real slot was released.

**المخاطر:** Low risk; keep FIFO semantics and the diagnostic logs.

## F-040 — Medium — confirmed — compact revert hides DB and cancellation failures as missing-marker errors

**الملف والسطور:** `ChatViewModel.kt:2677-2706`.

**المقتطف الحرفي:**

```kotlin
        viewModelScope.launch(Dispatchers.IO) {
            AppLogger.info(TAG, "[Compact] ━━━ REVERT ━━━ session=${sid.take(8)} markerId=${current.id.take(8)} v=${current.version}")
            val removed = runCatching { chatRepository.dao.deleteCompactMarker(current.id) }.getOrNull() ?: 0
            if (removed <= 0) {
                Log.w(TAG, "[Compact] revert: deleteCompactMarker returned 0 rows for id=${current.id.take(8)}")
                withContext(Dispatchers.Main) {
                    appendSystemInfo("Revert failed: marker not found in DB.", "compact")
                }
                return@launch
            }

            // Refresh cache to next-most-recent marker (or null).
            val next = chatRepository.dao.latestCompactMarker(sid)
            _cachedLatestMarker = next
            _compactSummary.value = next?.summary

            // Rebuild UI from DB so the previous marker's divider re-emerges
            // (or all dividers vanish if there are no remaining markers).
            // Drop any stale compact-divider system rows first; the reload
            // path will re-insert one only if the new latest marker calls
            // for it.
            withContext(Dispatchers.Main) {
                _messages.value = _messages.value.filterNot { msg ->
                    msg.role == "system" &&
                        msg.toolBlocks.firstOrNull()?.toolName == "compact"
                }
            }

            // Reload session messages — the existing path runs Phase 2.5
            // graying via applyCompactMarkerGraying() with the new cached
```

**التحليل وسيناريو الفشل:** runCatching converts every deletion exception, including CancellationException and IO failures, to 0; the UI then says "marker not found" and continues, and a failure in the following latestCompactMarker query leaves stale local state.

**الإصلاح المقترح دون تنفيذ:** Rethrow cancellation, distinguish zero rows from IO failure, and keep a retryable reload path.

**المخاطر:** A committed delete cannot be rolled back by leaving the cache unchanged.

## ملفات سليمة مُفحصة بالكامل

- `ChatViewModel.kt:1-13392`: فُحصت كل النطاقات (التزامن، الإلغاء، REDIRECT، sessionId، `!!`، المرفقات، الرسائل، التخزين، Hands، المزامنة، المرفقات المستعادة). 19 finding مرفوعة.
- `SessionConcurrencyManager.kt:1-131`: FIFO queue، invokeOnCancellation، watchdog يُلغى في finally؛ F-039 في المسار السريع/release فقط.
- `state == null` في OAuth و`onComplete(false)` في shell سبق فحصهما في batch-01/03؛ `pendingCallback` في PersistentShell سبق فحصه في batch-03 (F-008).

## النتيجة

F-022, F-023, F-024, F-025, F-026, F-027, F-028, F-029, F-030, F-031, F-032, F-033, F-034, F-035, F-036, F-037, F-038, F-039, F-040. كل `ChatGPT_CrossCheck = PENDING`.
