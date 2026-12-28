# Batch 05 — P0 terminal execution and sandbox policies

## نطاق القراءة والتتبع

قُرئت الملفات التالية بالكامل سطرًا بسطر، مع تتبع callers في `TerminalScreen`, `MinisApp`, `ExecutionCoordinator`, أدوات الملفات، واختبارات sandbox:

- `MountedFolderCoordinator.kt:1-81`.
- `SandboxPathContainment.kt:1-51`.
- `SeccompFallbackPolicy.kt:1-129`.
- `ShellExecutor.kt:1-212`.
- `ShellTimeoutPolicy.kt:1-116`.
- `TerminalSession.kt:1-430`.

المجموع: 1,019 سطرًا. لم تُعدّل أي ملفات تشغيلية، ولم تُشغّل GitHub Actions.

## F-012 — High — مؤكد — currentProcess عالمي يخلط الإيقاف بين أوامر متزامنة

**الملف والسطور:** `ShellExecutor.kt:27-29,142-187,202-210`.

**المقتطف الحرفي:**

```kotlin
    /** The currently running process, if any. Can be destroyed to stop execution. */
    @Volatile
    var currentProcess: Process? = null
        private set

    suspend fun execute(
        context: Context,
        command: String,
        timeout: Long = DEFAULT_TIMEOUT_MS,
        environment: Map<String, String> = emptyMap(),
        lineCallback: ((String) -> Unit)? = null
    ): ShellResult = withContext(Dispatchers.IO) {
        check(PRootKernel.isBooted) { "PRootKernel must be booted before executing commands" }
        val first = runOnce(context, command, timeout, environment, lineCallback, noSeccomp = false)
```

**المقتطف الحرفي من الإسناد والإيقاف:**

```kotlin
                val process = processBuilder.start()
                currentProcess = process

                try {
                    InputStreamReader(process.inputStream, StandardCharsets.UTF_8).use { reader ->
                        // output is consumed until EOF
                    }
                    exitCode = process.waitFor()
                } finally {
                    currentProcess = null
                }
```

**التحليل:** `currentProcess` واحد عالمي لكل عمليات `ShellExecutor`. إذا نفذ مستدعيان `runOnce` بالتوازي، يكتب الثاني فوق المرجع. استدعاء `destroyCurrent()` أو timeout من العملية الأولى قد يدمر العملية الثانية، ثم يمسح المرجع بينما الأولى لا تزال تعمل. `@Volatile` يضمن رؤية المرجع فقط ولا يربط المرجع بمالك أو generation.

**سيناريو الفشل:** أمر طويل من جلسة A يتزامن مع أمر من جلسة B. عند إلغاء A، ينفذ `destroyCurrent()` فيقتل B، بينما تعود A بنتيجة timeout أو -1 بصورة مضللة. والعكس ممكن عند انتهاء A، إذ يمسح `currentProcess` الخاص بـB.

**الإصلاح المقترح دون تنفيذ:** جعل مقبض العملية محليًا لكل تنفيذ، وتمريره إلى مسار الإلغاء مع token/generation أو سجل per-session؛ لا يجوز أن يوقف cancel الخاص بأمر عملية أخرى. يجب إبقاء API legacy `destroyCurrent` محددًا بمالك أو رفضه عند تعدد الجلسات، مع اختبارات تزامن.

## F-013 — High — مؤكد — ابتلاع CancellationException وتحويل الإلغاء إلى نتيجة خطأ

**الملف والسطور:** `ShellExecutor.kt:141-189`.

**المقتطف الحرفي:**

```kotlin
        try {
            withTimeout(timeout) {
                val process = processBuilder.start()
                currentProcess = process
                try {
                    InputStreamReader(process.inputStream, StandardCharsets.UTF_8).use { reader ->
                        val buf = CharArray(4096)
                        var n: Int
                        while (reader.read(buf).also { n = it } != -1) {
                            output.append(buf, 0, n)
                        }
                    }
                    exitCode = process.waitFor()
                } finally {
                    currentProcess = null
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            Log.w(TAG, "Command timed out after ${timeout}ms: $command")
            currentProcess?.destroyForcibly()
            currentProcess = null
            output.appendLine("\n[Command timed out after ${timeout / 1000}s]")
            exitCode = 124
        } catch (e: Exception) {
            Log.e(TAG, "Command failed: $command", e)
            currentProcess?.destroyForcibly()
            currentProcess = null
            output.appendLine("\n[Error: ${e.message}]")
            exitCode = -1
        }
```

**التحليل:** `TimeoutCancellationException` يُلتقط أولًا، لكن إلغاء coroutine العادي (`CancellationException`) يدخل في `catch (Exception)`. بذلك تُعاد `ShellResult` بدل إعادة رمي الإلغاء، وقد يستمر المستدعي في معالجة نتيجة فشل مصطنعة، كما أن `destroyForcibly()` يستخدم المرجع العالمي نفسه المتأثر بـF-012.

**سيناريو الفشل:** يغلق المستخدم الشاشة أو يلغي queued tool call أثناء القراءة. بدل أن تنتشر cancellation إلى `ExecutionCoordinator`، تُحوّل إلى exit `-1` ونص `[Error: ...]`، وقد تُعامل كفشل أداة عادي أو تُسجّل تشخيصًا زائدًا، مع احتمال قتل عملية جلسة أخرى.

**الإصلاح المقترح دون تنفيذ:** أضف `catch (CancellationException) { processForThisInvocation.destroyForcibly(); throw e }` قبل catch العام، واجعل cleanup في `finally`. أبقِ timeout منفصلًا كحالة exit 124 فقط عندما يكون timeout المقصود هو الذي انتهى.

## F-014 — Medium — مؤكد — بدء TerminalSession متوازٍ أثناء BOOTING يبدّل fd/pid

**الملف والسطور:** `TerminalSession.kt:123-135,174-193`.

**المقتطف الحرفي:**

```kotlin
    fun start(sessionId: String? = null, initialCols: Int = DEFAULT_COLS, initialRows: Int = DEFAULT_ROWS) {
        if (_state.value == State.RUNNING) return
        _state.value = State.BOOTING
        cols = initialCols
        rows = initialRows
        sawOutput = false

        scope.launch {
            try {
                PRootKernel.boot(context)
                if (sessionId != null) {
                    ExecutionCoordinator.envVarRepository?.allAsDict()?.let { envVars ->
                        PRootKernel.customEnvironment.putAll(envVars)
                    }
                }
                val cmdList = buildInteractiveCommand()
                val cmd = cmdList.first()
                val argv = cmdList.toTypedArray()
```

**المقتطف الحرفي من تثبيت الحالة:**

```kotlin
                val outPid = IntArray(1)
                val fd = PtyBridge.forkExec(cmd, argv, envp, cwd, cols, rows, outPid)
                if (fd < 0) {
                    Log.e(TAG, "forkExec failed: errno=${-fd}")
                    _outputBytes.emit("Failed to start PTY: errno=${-fd}\r\n".toByteArray())
                    _state.value = State.STOPPED
                    return@launch
                }
                masterFd = fd
                childPid = outPid[0]
                _state.value = State.RUNNING
                liveSessions.add(WeakReference(this@TerminalSession))
                readerJob = scope.launch { readLoop() }
```

**التحليل:** الحارس يمنع start فقط عند `RUNNING`، وليس عند `BOOTING`. استدعاءان قريبان يطلقان coroutineين؛ كلاهما يقرأ/يكتب الحقول المشتركة `cols`, `rows`, `masterFd`, `childPid`, و`readerJob`. آخر fd يطغى على الأول، بينما يبقى child الأول بلا owner واضح، وقد يقرأ reader أحدهما من fd الآخر أو يرسل stop إلى العملية الخطأ.

**سيناريو الفشل:** recomposition أو double tap أو retry يطلق `start()` مرتين قبل اكتمال boot. ينشأ PTYان، وتصبح `childPid` الأخيرة هي المرجع الوحيد؛ `stop()` يغلق fd الأخير فقط، ويظل الأول حيًا حتى ينتهي من تلقاء نفسه.

**الإصلاح المقترح دون تنفيذ:** اجعل الانتقال IDLE/STOPPED → BOOTING ذريًا عبر lock أو atomic state، واحتفظ بـstart Job واحد يمكن إلغاؤه. عند الفشل أو stop أثناء BOOTING يجب تنظيف fd/pid الناتجين من ذلك الجيل فقط، مع اختبار double-start وstop-during-boot.

## ملفات سليمة مُفحصة بالكامل

- `MountedFolderCoordinator.kt`: فُحص تطابق أسماء mounts، writable enforcement، وbind snapshot؛ لم يظهر finding مؤكد جديد.
- `SandboxPathContainment.kt`: فُحص lexical/canonical containment وsymlink awareness وURI percent-decoding؛ لم يظهر finding مؤكد جديد.
- `SeccompFallbackPolicy.kt`: فُحصت إشارات retry، شرط early/no-output، منع retry بعد الإلغاء، ورسالة التشخيص؛ لم يظهر finding مؤكد جديد.
- `ShellTimeoutPolicy.kt`: فُحصت كل جداول التصنيف، pipeline parsing، install/build/long-running tiers؛ لم يظهر finding مؤكد جديد.
- `TerminalSession.kt`: فُحصت دورة PTY والقراءة والكتابة والإشارات وresize والـbroadcast؛ F-014 هو الخلل الجديد، ولم أسجل finding إضافيًا.

## تحقق F-010 وF-011

- مصدر tar محلي مدمج داخل APK عبر `context.assets.open("alpine-minirootfs.tar.gz")` مع fallback إلى `alpine-minirootfs.tar`؛ لا يوجد تنزيل من الإنترنت في `RootfsManager.kt`. Parser يدعم regular files وsymlink (`typeFlag '2'`) وhard-link (`typeFlag '1'`) لكنه لا يفرض containment على الاسم أو هدف symlink.
- لا يظهر في `PRootKernel.buildProotCommand` أو `TerminalSession.buildInteractiveCommand` خيار bind-mount للقراءة فقط؛ جميع bind mounts تُبنى بصيغة `-b host:linux`. حارس الكتابة shell-level فقط وليس `ro` فعليًا من PRoot.

## النتيجة

اكتملت قراءة 1,019 سطرًا عبر ستة ملفات إنتاج Android P0. النتائج الجديدة: F-012 وF-013 وF-014. بقيت قيم `ChatGPT_CrossCheck` في الفهرس `PENDING`.
