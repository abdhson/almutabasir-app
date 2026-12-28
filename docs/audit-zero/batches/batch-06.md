# Batch 06 — P0 file tools, chat links, env redaction

## نطاق القراءة والتتبع

قُرئت الملفات كاملة سطرًا بسطر: `FileReadTool.kt:1-199`, `FileWriteTool.kt:1-143`, `FileEditTool.kt:1-128`, `ChatLinkResolver.kt:1-221`, `EnvVarRedactor.kt:1-92` (783 سطرًا). تتبعت callers: `AgentTools.kt`, `ChatViewModel.kt:9952-9970`, `ChatScreen.kt:2378`, `ModelSupervisor.kt:336`, `PersistentShell.kt:479`, `HandsChatTool.kt:61`, `MinisApp.kt:497`.

تحديث سياق F-012/F-013: `ShellExecutor` مستدعى في الإنتاج من `HubActions.shell` عبر `runBlocking`، ويستخدم `ExecutionCoordinator.stopCurrentCommand(null)` → `ShellExecutor.destroyCurrent()`؛ لذلك يمكن أن يتداخل إيقاف جلسة وكيل مع أمر Hub قائم. F-010: مصدر محلي مدمج في assets — تحصين وقائي.

## F-015 — Medium — مؤكد — file_read يقرأ الملف كاملًا قبل تطبيق الحد

**الملف والسطور:** `FileReadTool.kt:96-113`.

**المقتطف الحرفي:**

```kotlin
            val size = file.length()
            // Binary detection: check first 8192 bytes for null bytes
            val isBinary = file.extension.lowercase() in setOf("apk", "zip") || file.inputStream().use { input ->
                val buf = ByteArray(minOf(8192L, size).toInt())
                val read = input.read(buf)
                if (read > 0) buf.take(read).any { it == 0.toByte() } else false
            }
            if (isBinary) {
                return ToolExecutionResult(
                    "[$path | $size bytes | binary file | cannot display contents]",
                    true, toolTitle = toolTitle
                )
            }
            val allLines = file.readLines()
            val totalLines = allLines.size
```

**التحليل:** الكشف الثنائي يقرأ أول 8192 بايت فقط، لكن النص النصي الكبير يُقرأ كاملًا إلى `List<String>` ثم إلى `String` ثم يُقص. `max_length` يحد الناتج المرسل للنموذج فقط، وليس الذاكرة المستخدمة. ملف نصي بحجم عشرات/مئات الميغابايت (log، CSV، dump) يسبب ضغط heap/OOM أو ANR عند تنفيذ الأداة على خيط القراءة.

**سيناريو الفشل:** أمر النموذج `file_read` على log ضخم مع `max_length=1000`؛ تنفجر الذاكرة قبل القص.

**الإصلاح المقترح دون تنفيذ:** حد أقصى لحجم الملف قبل القراءة (رفض مع توجيه إلى `shell_execute head/tail`)، وقراءة stream مع حدود chars/lines لحساب العدد دون تحميل كامل. المخاطر: حساب `totalLines` للـ header قد يتطلب مرورين؛ يجب إبقاء سلوك `offset`/`tail` متوافقًا مع iOS.

## F-016 — Medium — محتمل — write/edit غير ذريين ويفقدان تحديثات متزامنة

**الملف والسطور:** `FileWriteTool.kt:111-115`، `FileEditTool.kt:88-118`.

**المقتطف الحرفي من FileEditTool:**

```kotlin
            val content = file.readText()
            var count = 0
            var searchFrom = 0
            while (true) {
                val idx = content.indexOf(oldString, searchFrom)
                if (idx < 0) break
                count++
                searchFrom = idx + oldString.length
            }
            if (count == 0) {
                return ToolExecutionResult("Error: old_string not found in $path", false, toolTitle = toolTitle)
            }
            if (count > 1 && !replaceAll) {
                return ToolExecutionResult(
                    "Error: old_string found $count times in $path. Use replace_all=true to replace all occurrences, " +
                        "or provide a more specific old_string that matches exactly once.",
                    false, toolTitle = toolTitle
                )
            }
            val newContent = if (replaceAll) content.replace(oldString, newString) else content.replaceFirst(oldString, newString)
            file.writeText(newContent)
```

**التحليل:** `readText` → تعديل → `writeText` من دون lock أو rename ذري. `File.writeText` يفتح بكتابة مباشرة (truncate ثم كتابة)؛ انقطاع العملية أثناء الكتابة يترك ملفًا مبتورًا، وتزامن أداة/مستخدم/shell على نفس الملف يفقد التعديل الآخر بصمت. لا توجد تحقق من تعديل الملف بين القراءة والكتابة.

**سيناريو الفشل:** جلسة تعدّل config.kt بينما writes أخرى/الطرفية تكتب عليه؛ آخر write يطغى على الأول؛ أو قتل العملية أثناء write يُفسد الملف.

**الإصلاح المقترح دون تنفيذ:** كتابة إلى ملف مؤقت في نفس المجلد ثم `renameTo`/`Files.move(ATOMIC_MOVE)` مع الحفاظ على الصلاحيات؛ وتحصين متزامن per-path أو تحقق mtime/hash قبل الاستبدال. المخاطر: فقدان mode/owner للـrootfs وعدم دعم `ATOMIC_MOVE` على FUSE؛ يجب fallback مع حفظ الصلاحيات.

## F-017 — Low — تحسيني — رسالة edit تسمي الأحرف bytes

**الملف والسطور:** `FileEditTool.kt:118-123`.

**المقتطف الحرفي:**

```kotlin
            val newContent = if (replaceAll) {
                content.replace(oldString, newString)
            } else {
                content.replaceFirst(oldString, newString)
            }

            file.writeText(newContent)
            val replacements = if (replaceAll) count else 1
            ToolExecutionResult(
                "Edited $path ($replacements replacement(s), ${newContent.length} bytes)",
                true, toolTitle = toolTitle
            )
```

**التحليل:** `String.length` عدد UTF-16 chars وليس بايتات UTF-8؛ تقرير حجم مضلل للنموذج/المستخدم عند وجود عربي/إيموجي، وقد يعتمد عليه النموذج في قرارات لاحقة.

**سيناريو الفشل:** ملف عربي؛ الرسالة تقول حجمًا أقل من الحقيقي.

**الإصلاح المقترح دون تنفيذ:** `newContent.toByteArray(UTF_8).size` أو تسمية الوحدة `chars`. المخاطر: حساب إضافي صغير فقط.

## ملفات سليمة مُفحصة بالكامل

- `FileWriteTool.kt`: فُحصت wrapper/strict parsing وحجب `/tmp` وFeed وread-only mounts وsession resolver وauto-mkdir؛ لم يظهر finding مؤكد جديد خارج F-016.
- `ChatLinkResolver.kt`: فُحص ترتيب deep link/sandbox/external/web، scheme filtering، decode مرتين، path containment، log تشخيصي؛ لم يظهر finding مؤكد.
- `EnvVarRedactor.kt`: فُحص mask، MIN_MATCH_LEN، longest-first، de-dup، privacy gate، reminder؛ لم يظهر finding مؤكد.

## النتيجة

اكتملت قراءة 783 سطرًا. F-015, F-016, F-017. كل `ChatGPT_CrossCheck = PENDING`.
