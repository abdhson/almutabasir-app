# Batch 03 — startup/runtime/shell/supervisor

## نطاق القراءة والتتبع

قُرئت الملفات التشغيلية التالية كاملة سطرًا بسطر:

- `PersistentShell.kt:1-626`.
- `PersistentShellStreamSupport.kt:1-187`.
- `ExecutionCoordinator.kt:1-346`.
- `ModelSupervisor.kt:1-438`.

وتتبعت callers الظاهرة في الإنتاج والاختبارات، بما فيها `ChatViewModel`, `DebugRPCHandler`, `TerminalSession`, ومسارات الإلغاء/إنهاء الجلسة. لم تُعدّل أي ملفات تشغيلية.

## F-008 — Medium — محتمل — سباق pendingCallback بين القارئ والإلغاء/timeout

**الملف والسطور:** `PersistentShell.kt:425-468` و`527-568`.

**المقتطف الحرفي من readLoop:**

```kotlin
    private fun readLoop(p: Process) {
        val decoder = StreamingUtf8Decoder()
        fun processText(text: String) {
            if (text.isEmpty()) return
            appendTail(text)

            val cb = pendingCallback ?: return
            val scan = cb.scan(text) ?: return
            val callback = cb.lineCallback
            if (callback != null && scan.output.isNotEmpty()) {
                cb.appendLiveOutput(scan.output).forEach(callback)
            }

            if (scan.exitCode != null) {
                cb.finishLiveOutput().forEach { callback?.invoke(it) }
                cb.onComplete?.invoke(cb.closeAndSnapshot(includeCarry = false), scan.exitCode)
                pendingCallback = null
            }
        }

        try {
            val buffer = ByteArray(4096)
            val stream = p.inputStream
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                processText(decoder.decode(buffer, n))
            }
```

**المقتطف الحرفي من مسار الإلغاء/timeout:**

```kotlin
                    pendingCallback = cb

                    cont.invokeOnCancellation {
                        pendingCallback = null
                    }

                    try {
                        writer.write(wrappedCommand)
                        writer.flush()
                    } catch (e: Exception) {
                        pendingCallback = null
                        if (cont.isActive) {
                            cont.resume(PersistentShellCommandResult("[Write error: ${e.message}]", -1))
                        }
                    }
                }
            }

            if (result == null) {
                // The command may still be running and could consume output
                // belonging to a later command. Kill this shell; its owner
                // removes it from the session registry before returning 124.
                pendingCallback = null
                val partialOutput = cb.closeAndSnapshot()
                val timedOutProcess = process
                stop()
                if (timedOutProcess != null) {
                    runCatching { timedOutProcess.waitFor() }
                }
                PersistentShellCommandResult(partialOutput, 124, timedOut = true)
            } else {
                result
            }
```

**التحليل:** `pendingCallback` معلن `@Volatile`، لكن التسلسل `read -> scan -> onComplete -> pendingCallback = null` وعمليات `pendingCallback = null` ليست CAS ولا محمية بقفل مشترك. يمكن أن يتزامن وصول marker أو EOF/decoder finish مع cancellation أو `stop()`. `cont.isActive` يمنع استئناف continuation الملغاة، لكنه لا يمنع line callbacks أو استدعاء `onComplete` من أكثر من مسار، ولا يجعل ملكية callback ذرية.

**سيناريو الفشل:** يصل marker في اللحظة التي ينفذ فيها timeout إلغاء continuation؛ يلتقط `readLoop` callback، ثم يمسح timeout المسار أو يستدعي `stop()` الإكمال مرة أخرى. قد تصل أسطر إضافية إلى `lineCallback` بعد أن اعتبر المستدعي الأمر منتهيًا، أو تتكرر نهاية callback. الخطر محدود لأن `ExecutionCoordinator` ينتظر توقف العملية قبل إعادة استخدام shell، لذلك صنفته محتملًا لا مؤكدًا.

**الإصلاح المقترح دون تنفيذ:** استخدام state machine ذرية/lock واحدة لامتلاك callback، مع انتقال واحد فقط إلى `Completed`, `Cancelled`, `TimedOut`, أو `ReaderFailed`. يجب فصل إغلاق process عن إكمال continuation، واختبار التداخل بين marker وEOF وtimeout وdecoder failure.

## F-009 — Medium — مؤكد — حذف mutex أثناء تنفيذ أمر يكسر تسلسل الجلسة

**الملف والسطور:** `ExecutionCoordinator.kt:270-303`، مع `execute:98-165` و`getOrCreateShell:172-202`.

**المقتطف الحرفي:**

```kotlin
    /**
     * Called when a session is closed. Stops and removes the shell.
     */
    fun sessionDidTerminate(sessionId: String) {
        val shell = shells.remove(sessionId)
        mutexes.remove(sessionId)
        // nanoMuse: this cache contains only the session's disposable, read-only Feed mirror.
        FeedSandboxScope.clear(appContext, sessionId)
        // T124a: drop the snapshot too — a future shell for the same id
        // restarts from a clean baseline, so the next applyEnvironment
        // shouldn't try to `unset` keys that don't exist in the new shell.
        lastInjectedKeys.remove(sessionId)
        shell?.stop()
        if (shell != null) Log.i(TAG, "[$sessionId] Shell terminated")
    }

    /**
     * Stop the shell for a specific session (e.g. user tapped cancel).
     * The shell process is killed; next command will recreate it.
     */
    fun stopCurrentCommand(sessionId: String? = null) {
        if (sessionId != null) {
            val shell = shells.remove(sessionId)
            // T124a: snapshot belongs to the now-dead shell.
            lastInjectedKeys.remove(sessionId)
            shell?.stop()
            Log.i(TAG, "[$sessionId] Shell stopped by user")
        } else {
            // Stop all sessions (legacy/fallback)
            shells.values.forEach { it.stop() }
            shells.clear()
            lastInjectedKeys.clear()
            ShellExecutor.destroyCurrent()
        }
```

**التحليل:** ضمان التصميم يقول إن لكل `sessionId` mutex واحدًا. لكن `sessionDidTerminate` و`stopCurrentCommand` يحذفان mutex من الخريطة بلا تنسيق مع coroutine موجودة داخل `mutex.withLock`. إذا بدأ execute جديد بعد الحذف وقبل انتهاء القديم، يحصل على Mutex جديد؛ وبذلك يمكن أن يعمل shell قديم وجديد لنفس session بالتوازي. كما أن `shells.remove` ثم `getOrCreateShell` قد ينشئ shell جديدًا بينما الأمر القديم لم يخرج بعد من مساره.

**سيناريو الفشل:** إلغاء/إغلاق جلسة يتزامن مع queued tool call أو debug command لنفس session ID. مسار الإلغاء يحذف mutex ويوقف shell، ثم ينشئ الاستدعاء الجديد mutex/shell آخر؛ قد تتداخل الكتابات، snapshots الخاصة بالبيئة، أو نتائج shell القديمة والجديدة، وتعود نتيجة متأخرة إلى مستدعٍ لم يعد يملك الجلسة.

**الإصلاح المقترح دون تنفيذ:** إبقاء سجل session state ثابتًا حتى تنتهي العمليات الجارية، واستخدام state/generation أو `Mutex` لا يُحذف إلا بعد انتظار owner الحالي. يجب أن يميز `execute` بين session active/terminated ويرفض الجيل القديم، مع اختبار terminate-vs-execute وstop-vs-recreate.

## مراجعة ModelSupervisor

قُرئت كل مسارات فك الغلاف والتشخيص والسياسة:

- `supervisorVisibleArgs` يفصل display-only copy عن `call.args` الأصلي، ويستخدم `unwrapToolValueTag` للـ path و`unwrapToolTextValueTag` للحقول النصية، بينما `shell_execute` يمر عبر `normalizeShellCommandValueWrapper`.
- `parseDecision` يرفض المفاتيح الزائدة، action غير المعروف، reason الفارغ، وREDIRECT بلا directive. غلاف Markdown المسموح محدود ومغلق.
- `checkWhenEnabled` يميز `CancellationException`، يعالج timeout، invalid JSON، provider failure، وprovider factory/prompt failure. لا يظهر null/timeout غير معالج في القراءة الحالية.
- `failureModeForCalls` لا يسمح بالفشل الصامت إلا عندما تكون كل الاستدعاءات read-only؛ وجود side-effect tool يؤدي إلى STOP.
- `sanitizeAndTrim` يمرر المحتوى عبر TerminalSanitizer وEnvVarRedactor ويحجب bearer/API/GitHub/JWT/base64/image data وبعض تعيينات الأسرار.

لم أسجل finding مؤكدًا جديدًا في `ModelSupervisor.kt` أو `PersistentShellStreamSupport.kt`.

## مراجعة PersistentShellStreamSupport

- `BoundedCommandOutput` يحد الذاكرة ويحافظ على head/tail مع marker واضح.
- `CompleteLineBuffer` يحذف السطر الطويل من live UI بدل تمرير محتوى غير محدود.
- `StreamingUtf8Decoder` يحمل bytes الناقصة بين القراءات ويتحقق من حدود UTF-8؛ لم يظهر خلل مؤكد في القراءة.

## إعادة فحص النتائج السابقة

- Z-07 تأكد جزئيًا وأُعيد توسيعه إلى F-008: reader failure وEOF يتحولان إلى exit `-1`، لكن السباق بين مسارات الإكمال هو موضع الخطر الجديد.
- Z-08 بقي ضمن نطاق المراجعة التشخيصية؛ لم أسجل تسريبًا مؤكدًا جديدًا من `debugBindMount` وحده، لكن F-009 يعالج lifecycle/session registry.
- Z-03 وZ-04 وZ-05 وZ-06 وZ-09 وZ-10 لم تكن ملفاتها ضمن هذه الدفعة.

## النتيجة

اكتملت قراءة 1,597 سطرًا عبر أربعة ملفات إنتاج Android. النتائج الجديدة: F-008 وF-009. الملفات الأربعة لا تزال تحتاج cross-check خارجي، لذلك بقيت كل قيم `ChatGPT_CrossCheck` في الفهرس `PENDING`.
