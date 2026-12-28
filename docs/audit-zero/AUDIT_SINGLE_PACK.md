# حزمة فحص «مشروع 0 خطأ»

## المهمة: تجهيز حزمة فحص «مشروع 0 خطأ»

**المستودع:** `abdhson/almutabasir-app`
**نطاق التدقيق:** قراءة ساكنة وقراءة عميقة، دون تعديل كود تشغيلي.
**الالتزام الأساس:** `f28aafaa2c8d8136264e479b710b3517cacc7fa0`
**فرع التدقيق:** `audit/zero-errors`
**ملف التقرير:** `docs/audit-zero/AUDIT_SINGLE_PACK.md`
**GitHub Actions:** لم تُشغّل.

> هذا التقرير ملاحظة تدقيق قراءة-فقط. التوصيات أدناه لم تُنفّذ، ولا تعني أن كل إشارة آلية تمثل عطلاً مؤكدًا.

## 1. المنهجية والنطاق

أُجري مسح نصي بـ Python و`rg` على ملفات Kotlin وJava وSwift مع استبعاد `.git` و`build` و`.gradle` من الإحصاءات المصدرية. شمل الفحص مؤشرات forced non-null، و`GlobalScope`، و`runBlocking`، والطباعة والسجلات، وكتل `catch`، ثم جرت قراءة عميقة للملفات الأساسية المحددة في الطلب، مع فحص سريع غير تعديلي حول `AppDatabase` و`RiskGate` و`BrowserGuard`.

العدّ الآلي لا يثبت وجود خطأ: فهو يشمل اختبارات، ومسارات تنظيف متعمدة، وحالات best-effort، ورسائل تشخيصية. لذلك لم تُسجّل المشكلة إلا عندما كان السياق يشير إلى أثر قابل للتصوّر أو إلى ضعف واضح في دورة الحياة أو التشخيص أو التحقق.

## 2. ملخص المسح الساكن بالأرقام

| المؤشر | العدد | ملاحظة |
|---|---:|---|
| `!!` | 396 | في 132 ملفًا مصدرية؛ العدد الأعلى يتضمن الاختبارات وملفات واجهة، وليس كلّه إنتاجيًا |
| `GlobalScope` | 4 | موضعان إنتاجيان، كل منهما استعمالان: `OAuthManager.kt` و`XAIOAuthManager.kt` |
| `runBlocking` | 434 | في 81 ملفًا؛ كثير منها اختبارات أو offload handlers، و`ProviderRepository.kt` يحتوي 12 استعمالًا |
| `println(` | 45 | في 10 ملفات؛ `ChatViewModel.kt` يحتوي 9، وبعضها تشخيصات جلسات |
| `Log.` | 1178 | في 130 ملفًا؛ `ChatViewModel.kt` يحتوي 69 |
| `catch (` | 1203 | في 316 ملفًا؛ هذا عدّ للكتل وليس عدًّا للأخطاء المبتلعة |
| مفاتيح عربية ناقصة من `values-ar/strings.xml` | 2 | `update_error_forbidden_with_link` و`update_error_open_releases` |
| نصوص Compose ثابتة مهمة مؤكدة | عدة مواضع | أمثلة موثقة أدناه؛ ليست كلها خللًا وظيفيًا لكنها تكسر اكتمال التعريب |

### ملاحظة الترجمة

أظهر الفحص الأولي ستة أسماء غير موجودة داخل ملف `values-ar/strings.xml`، لكن أربعة منها (`bg_service_sessions` و`chat_delete_from_here_dialog_body` و`model_picker_models_count` و`model_picker_show_models`) موجودة في `values-ar/plurals.xml`. لذلك النقص المؤكد في موارد العربية ككل يقتصر على:

- `update_error_forbidden_with_link`
- `update_error_open_releases`

كما أن `values-zh` و`values-zh-rTW` أقل من الأساس بعدد أكبر، لكن هذا التقرير لا يصنف كل فرق لغة كخلل مؤكد دون مراجعة سياسة اكتمال تلك الموارد.

## 3. أخطر الملفات المرشحة

1. `android/src/android/app/src/main/java/com/openminis/app/auth/OAuthManager.kt` — coroutine عالمية بعد بدء OAuth.
2. `android/src/android/app/src/main/java/com/openminis/app/auth/XAIOAuthManager.kt` — مؤقت إلغاء عالمي مرتبط بدورة حياة التطبيق لا بدورة تسجيل الدخول.
3. `android/src/android/app/src/main/java/com/openminis/app/data/repository/ProviderRepository.kt` — عمليات Room/المرآة المتزامنة بواسطة `runBlocking` في واجهات غير معلنة كـ suspend.
4. `android/src/android/app/src/main/java/com/openminis/app/sandbox/PersistentShell.kt` — تحويل فشل القارئ إلى إكمال بخرج `-1` بعد تسجيل مختصر فقط.
5. `android/src/android/app/src/main/java/com/openminis/app/ui/chat/ChatViewModel.kt` — تشخيصات تطبع `sessionId` وبيانات مسار الطلب، إضافة إلى forced unwraps في مسارات طويلة.

## 4. النتائج التفصيلية

### Z-01 — خطورة: متوسط — coroutine عالمية في OAuth الأساسي

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/auth/OAuthManager.kt:164-176`

**المقتطف الحرفي:**

```kotlin
    suspend fun startLogin(onComplete: (Boolean) -> Unit) {
        callbackServer?.stop()
        callbackServer = OAuthCallbackServer(callbackPort) { code, state ->
            if (state != null && state != currentState) {
                Log.w(TAG, "State mismatch")
                onComplete(false)
                return@OAuthCallbackServer
            }
            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                val success = exchangeCode(code)
                withContext(Dispatchers.Main) { onComplete(success) }
            }
        }
        callbackServer?.start()

        val url = buildAuthorizationUrl()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
```

**لماذا هو مشتبه فيه:** `startLogin` دالة suspend، لكن عملية تبادل الرمز لا ترتبط بـ `coroutineContext` المستدعي ولا بـ lifecycle مالك الشاشة. إذا غادرت الشاشة أو أُغلقت عملية المصادقة أو بدأ تسجيل دخول ثانٍ، يمكن أن يستمر الطلب ثم يستدعي callback قديمًا.

**سيناريو الفشل:** يبدأ المستخدم OAuth ثم يغلق الشاشة أو يبدّل provider. تصل callback القديمة بعد ذلك، فتكتب نتيجة قديمة إلى واجهة أو حالة لم تعد مالكة لعملية الدخول.

**الإصلاح المقترح دون تنفيذ:** تمرير `CoroutineScope` مملوكًا لمالك المصادقة أو استخدام `coroutineScope { launch(Dispatchers.IO) { ... } }` مع إلغاء صريح عند `stop()`/إعادة البدء، وربط callback بهوية عملية login و`instanceId`.

### Z-02 — خطورة: متوسط — مؤقت XAIOAuth غير مرتبط بدورة حياة عملية الدخول

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/auth/XAIOAuthManager.kt:543-553`

**المقتطف الحرفي:**

```kotlin
            override fun onResume(owner: LifecycleOwner) {
                if (!sawBackgrounded) return
                // Give the loopback callback up to 1.5s to land —
                // covers the race where xAI's redirect arrives a beat
                // after the Custom Tab dismisses.
                GlobalScope.launch {
                    delay(1500)
                    val server = loginCallbackServer ?: return@launch
                    Log.w(TAG, "App resumed without OAuth callback — treating as user dismissal, stopping server")
                    server.stop()
                }
            }
        }
        dismissalObserver = observer
```

**لماذا هو مشتبه فيه:** التأخير قصير ومقصود لمعالجة race، لكنه يعيش في `GlobalScope` ولا يحمل مرجع Job لإلغائه عند نجاح callback أو عند `disarmDismissalDetector`. قد تنفذ مهام قديمة بعد بدء محاولة جديدة.

**سيناريو الفشل:** يعود التطبيق من Custom Tab، يبدأ callback الصحيح، ثم ينفذ مؤقت محاولة سابقة بعد 1.5 ثانية ويوقف `loginCallbackServer` الخاص بالمحاولة الجديدة.

**الإصلاح المقترح دون تنفيذ:** الاحتفاظ بـ Job لكل محاولة، إلغاؤه في `disarmDismissalDetector` وعند وصول callback، والتحقق من token/nonce للعملية قبل إيقاف الخادم.

### Z-03 — خطورة: متوسط — forced unwrap لنتيجة فحص المشرف

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/ui/chat/ChatViewModel.kt:894-907`

**المقتطف الحرفي:**

```kotlin
        return coroutineScope {
            val review = async(start = CoroutineStart.LAZY) {
                ModelSupervisor.checkWhenEnabled(
                    enabled = true,
                    failureMode = failureMode,
                    affectedTool = affectedTool,
                    providerFactory = ::createSupervisorProvider,
                    promptFactory = promptFactory,
                )!!
            }
            supervisorReviewJob = review
            try {
                review.start()
                review.await()
            } catch (cancelled: CancellationException) {
                if (!_supervisorEnabled.value) {
                    SupervisorCheckResult(
                        SupervisorDecision(SupervisorAction.ALLOW, "أُوقف المشرف؛ تابع المهمة من دون مراجعة."),
```

**لماذا هو مشتبه فيه:** `checkWhenEnabled` يعيد قيمة nullable بحسب عقده الظاهر من استعمال `!!`. الفحص السابق لـ `supervisorProviderData()` لا يضمن أن provider سيظل موجودًا أو أن factory لن تفشل أثناء coroutine المؤجلة.

**سيناريو الفشل:** يتغير إعداد provider أو حالة المشرف بين الفحص السابق وبدء `async`، فتعود النتيجة `null` ويؤدي `!!` إلى إلغاء مسار الطلب بدل تطبيق قرار فشل آمن.

**الإصلاح المقترح دون تنفيذ:** استبدال `!!` بتحويل صريح إلى قرار فشل آمن، أو توحيد contract الدالة بحيث تعيد non-null دائمًا مع اختبار سباق تغيير الإعدادات.

### Z-04 — خطورة: متوسط — `runBlocking` حول I/O وRoom في واجهات متزامنة

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/data/repository/ProviderRepository.kt:259-259` و`575-583` و`1642-1649`

**المقتطف الحرفي:**

```kotlin
    private fun loadConfig(): ProviderConfig = runBlocking { loadConfigSuspending() }

    /**
     * [T-android-provider-room-store] DB-first load with three-way
     * reconciliation between provider.db and the legacy JSON mirror:
     *
     *   - DB has rows AND meta.json_sync_hash matches the live mirror's
     *     hash → DB is in sync with what we last wrote. Use DB.
     *   - DB has rows but the hash mismatches → an older app build was
     *     installed at some point, wrote through the JSON path, and
     *     bypassed our DB. The JSON is fresher. Re-import JSON → rewrite
     *     DB → resync hash.
```

ومقتطف الحفظ:

```kotlin
            val canonical = try {
                runBlocking { persistToDbAndMirror(config) }
            } catch (e: Exception) {
                android.util.Log.e(
                    "ProviderRepo",
                    "[ProviderStore] saveConfig persistence failed; emitting in-memory only: ${e.message}",
                    e,
                )
                config
            }
```

**لماذا هو مشتبه فيه:** هذه واجهات synchronous وتنفذ تحميلًا/كتابة إلى Room ومرآة JSON. توجد تعليقات تفترض أن بعض المستدعين خارج خيط الواجهة، لكن العقد العام لا يفرض ذلك. `runBlocking` يحول أي استدعاء خاطئ من UI إلى حجب مباشر.

**سيناريو الفشل:** استدعاء `saveConfig` أو `thinkingRules` من callback واجهة أو main dispatcher يحجب الخيط أثناء disk I/O أو lock، فيظهر تجمد أو ANR، خصوصًا مع reconciliation أو ضغط التخزين.

**الإصلاح المقترح دون تنفيذ:** توفير APIs suspend صريحة، نقل الكتابة إلى scope/dispatcher مملوك للمستودع، وحصر wrappers المتزامنة في نقاط موثقة مع assertion أو اختبار يمنع استدعاء Main.

### Z-05 — خطورة: متوسط — تسريب معرّفات الجلسات وتشخيصات الطلب عبر stdout

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/ui/chat/ChatViewModel.kt:4118-4125` و`4328-4339` و`4449-4463`

**المقتطف الحرفي:**

```kotlin
            val tHangDiagStart = System.currentTimeMillis()
            println("[T-HANG-DIAG] loadSession ENTER session=$sessionId isDraft=$isDraft")
            com.openminis.app.diagnostics.PerfLongCtx.step(sessionId, "loadSession.enter", "isDraft=$isDraft")
            try {
            val config = providerRepository.config.value
            _availableGroups.value = config.modelGroups

            if (isDraft) {
                // Draft session: just set up provider using default group or first entry
                _sessionTitle.value = "New Chat"
```

ومقتطف آخر:

```kotlin
                    println("[T-HANG-DIAG] messages-shape session=$sessionId total=${headers.size} " +
                        "totalChars=$totalPartsChars maxChars=$maxChars")
                    snapshot = LoadedSessionData(
                        marker = chatRepository.dao.latestCompactMarker(sessionId),
                        headers = headers,
                        ordered = ordered,
                        llmHistory = llm,
```

ومقتطف البث:

```kotlin
                    println(
                        "[T-STALL-DIAG] stream REQUEST-OUT sid=$diagSid turn=$turn " +
                            "provider=${currentProvider.javaClass.simpleName} " +
                            "historySize=${agentHistory.size}",
                    )
                    val firstChunkWatchdog = viewModelScope.launch(Dispatchers.IO) {
                        var waited = 0L
                        while (!firstChunkSeen.get()) {
                            kotlinx.coroutines.delay(10_000L)
                            if (firstChunkSeen.get()) break
                            waited += 10_000L
                            println(
                                "[T-STALL-DIAG] stream NO-FIRST-CHUNK sid=$diagSid turn=$turn " +
```

**لماذا هو مشتبه فيه:** لا يظهر نص الرسائل أو مفاتيح API في هذه الأسطر، وهذا جيد، لكن `sessionId` وقياسات شكل التاريخ وهوية provider تُرسل إلى stdout/logcat. في بيئات الإنتاج أو تقارير الأعطال قد تسمح هذه المعرّفات بربط سجلات متعددة بجلسة مستخدم.

**سيناريو الفشل:** يرفع المستخدم logcat أو ملف تشخيص إلى طرف ثالث، فتظهر معرفات جلسات ثابتة وتفاصيل حجم التاريخ ومسار المزود، ما يزيد قابلية الربط أو كشف نمط استخدام.

**الإصلاح المقترح دون تنفيذ:** استخدام hash قصير أو token تشخيصي لكل تشغيل، وضع هذه السجلات خلف build flag أو redaction مركزي، واستبدال `println` بـ logger يطبق سياسة الخصوصية.

### Z-06 — خطورة: متوسط — محلل browser يخفي أخطاء النوع والتحقق

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/browser/BrowserActionInput.kt:41-85`

**المقتطف الحرفي:**

```kotlin
        fun parse(json: String): BrowserActionInput? {
            return try {
                val obj = JSONObject(json)
                val action = parseAction(obj.optString("action", "")) ?: return null

                BrowserActionInput(
                    action = action,
                    url = obj.optString("url").ifEmpty { null },
                    selector = obj.optString("selector").ifEmpty { null },
                    text = obj.optString("text").ifEmpty { null },
                    coordinateX = StrictJsonValues.optionalInt(obj, "coordinate_x"),
                    coordinateY = StrictJsonValues.optionalInt(obj, "coordinate_y"),
                    direction = obj.optString("direction").ifEmpty { null }?.let { ScrollDirection.fromString(it) },
                    amount = StrictJsonValues.optionalInt(obj, "amount"),
                    script = obj.optString("script").ifEmpty { null },
                    userAgent = obj.optString("user_agent").ifEmpty { null }?.let { UserAgentProfile.fromString(it) },
                    maxDepth = StrictJsonValues.optionalInt(obj, "max_depth"),
                    tabId = StrictJsonValues.optionalInt(obj, "tab_id"),
                    viewportWidth = StrictJsonValues.optionalInt(obj, "viewport_width"),
                    viewportHeight = StrictJsonValues.optionalInt(obj, "viewport_height"),
                    reset = StrictJsonValues.optionalBoolean(obj, "reset") ?: false,
                    keywords = obj.optJSONArray("keywords")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
                            .takeIf { it.isNotEmpty() }
                    },
                    fuzzy = StrictJsonValues.optionalBoolean(obj, "fuzzy") ?: false,
                    itemSelector = obj.optString("item_selector").ifEmpty { null },
                    scrollCount = StrictJsonValues.optionalInt(obj, "scroll_count"),
                    timeoutMs = StrictJsonValues.optionalInt(obj, "timeout"),
                    fullPage = StrictJsonValues.optionalBoolean(obj, "full_page") ?: false,
                    cookies = parseCookies(obj),
                )
            } catch (_: Exception) {
                null
            }
        }
```

**لماذا هو مشتبه فيه:** المحلل يستخدم accessors صارمة عمدًا، لكن كل `IllegalArgumentException` أو خطأ parsing ينتهي إلى `null` دون سبب أو اسم حقل. هذا يجعل الخطأ يبدو كـ “Invalid browser_use input” عام، ويصعب التمييز بين JSON فاسد، نوع خاطئ، أو قيمة خارج النطاق.

**سيناريو الفشل:** يرسل النموذج `timeout` كسلسلة أو `tab_id` خارج Int، فيفشل parser؛ يعاد خطأ عام وقد يعاد الطلب أو يتوقف المسار دون تشخيص قابل للإصلاح.

**الإصلاح المقترح دون تنفيذ:** إرجاع نوع نتيجة يحوي `Invalid(reasonCode, field)` بدل nullable، مع تسجيل منقح لا يتضمن cookie values أو script الخام.

### Z-07 — خطورة: متوسط — فشل قراءة shell قد يُعرض كإكمال ببيانات ناقصة

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/sandbox/PersistentShell.kt:445-468`

**المقتطف الحرفي:**

```kotlin
        try {
            val buffer = ByteArray(4096)
            val stream = p.inputStream
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                processText(decoder.decode(buffer, n))
            }
        } catch (e: Exception) {
            Log.d(TAG, "Reader loop ended: ${e.message}")
        }
        try {
            processText(decoder.finish())
        } catch (e: Exception) {
            Log.d(TAG, "UTF-8 decoder finish failed: ${e.message}")
        }

        // Process exited
        val cb = pendingCallback
        if (cb != null) {
            cb.finishLiveOutput().forEach { cb.lineCallback?.invoke(it) }
            cb.onComplete?.invoke(cb.closeAndSnapshot(), -1)
            pendingCallback = null
        }
```

**لماذا هو مشتبه فيه:** exception من `read()` أو decoder يُسجل على مستوى debug، ثم يُغلق callback كما لو أن العملية انتهت مع exit `-1`. لا توجد إشارة منفصلة بأن الخرج مبتور بسبب فشل القراءة.

**سيناريو الفشل:** ينقطع pipe أو يفشل decoder بعد جزء من output؛ يصل للمستدعي ناتج جزئي و`-1` فقط، وقد يفسره مسار أعلى كفشل أمر عادي بدل عطل shell/IO.

**الإصلاح المقترح دون تنفيذ:** حفظ سبب القراءة في نتيجة منفصلة (`readerFailed`/`ioError`)، رفع مستوى التسجيل إلى logger التشخيصي، ومنع إعادة استخدام shell المتضرر.

### Z-08 — خطورة: متوسط — سجلات bind mount تتضمن session IDs ومسارات host مطلقة

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/sandbox/ExecutionCoordinator.kt:112-123` و`174-200`

**المقتطف الحرفي:**

```kotlin
            // Keep command diagnostics non-reversible: never write command text to logs.
            Log.w(TAG, "execute sessionId=$sessionId commandLength=${command.length}")

            // Get or create shell — protected by globalLock to avoid duplicate creation
            val shell = getOrCreateShell(sessionId)

            // Inject user-defined environment variables as a *full snapshot*
            // (T124a). Pass the previously-injected key set so applyEnvironment
            // can `unset` anything the user has since removed from settings;
            // otherwise the long-lived shell would keep stale values.
```

```kotlin
        if (existing != null && existing.isAlive) {
            Log.w(TAG, "[diag] reuse existing shell for sessionId=$sessionId attachmentsMount=${existing.debugBindMount("/var/minis/attachments")}")
            return existing
        }

        // Slow path: need to create (or recreate after crash)
        return globalLock.withLock {
            // Double-check after acquiring lock
            val recheck = shells[sessionId]
            if (recheck != null && recheck.isAlive) {
                Log.w(TAG, "[diag] reuse existing shell (post-lock) for sessionId=$sessionId attachmentsMount=${recheck.debugBindMount("/var/minis/attachments")}")
                return@withLock recheck
            }
```

**لماذا هو مشتبه فيه:** عدم تسجيل command text قرار سليم، لكن `debugBindMount` قد يعيد مسارًا مطلقًا داخل مساحة ملفات التطبيق، و`sessionId` يكرر معرفًا ثابتًا. هذه معلومات تشخيصية أكثر من اللازم إذا انتقلت السجلات خارج الجهاز.

**سيناريو الفشل:** يتضمن logcat أو ملف الدعم مسارًا محليًا وsession ID؛ يمكن ربطه بملفات تشخيصية أخرى أو كشف بنية التخزين الداخلية.

**الإصلاح المقترح دون تنفيذ:** redaction موحد للمسارات، استبدال session ID بمعرف تشخيصي قصير، وقصر bind-mount diagnostics على builds التشخيصية أو ملفات داخلية محمية.

### Z-09 — خطورة: بسيط — `Throwable` أوسع من اللازم في إصلاح JSON

**الملف والسطور:** `android/src/android/app/src/main/java/com/openminis/app/provider/ToolJsonRepair.kt:117-125`

**المقتطف الحرفي:**

```kotlin
        for ((field, param) in toolDef.parameters) {
            if (!param.type.equals("integer", ignoreCase = true) || !args.has(field)) continue
            val raw = args.opt(field)
            if (raw !is String) continue
            val value = when (val parsed = unwrapToolValueTag(raw)) {
                is ToolValueTagResult.Ready -> parsed.value
                is ToolValueTagResult.Rejected -> continue
            }
            val integer = runCatching { StrictJsonValues.parseIntegerText(field, value) }.getOrNull() ?: continue
            args.put(field, integer)
            repairs.add("integer-coerce:$field")
        }

        return repairs
    }

    private fun tryParseObject(s: String): JSONObject? = try {
        JSONObject(s)
    } catch (_: Throwable) {
        null
    }
```

**لماذا هو مشتبه فيه:** إصلاح JSON يحتاج ابتلاع أخطاء malformed input، لكن `Throwable` يبتلع أيضًا أنواعًا أوسع من `JSONException`/`RuntimeException`، وقد يخفي أخطاء بيئية أو أخطاء قاتلة غير متوقعة.

**سيناريو الفشل:** يحدث خطأ غير متعلق بصحة JSON أثناء محاولة repair؛ يعاد `null` ويستمر preflight بمعلومة ناقصة بدل ظهور سبب العطل.

**الإصلاح المقترح دون تنفيذ:** حصر الالتقاط في الاستثناء المتوقع من `JSONObject`، وإضافة telemetry منقحة لعدد محاولات repair الفاشلة.

### Z-10 — خطورة: بسيط — نصوص واجهة ثابتة غير قابلة للتعريب

**الملفات والسطور المؤكدة:**

- `RootfsManagementScreen.kt:323` — `Text("Reset")`
- `BrowserSettingsSheet.kt:510` — `Text("Default (auto by UA)")`
- `BrowserSettingsSheet.kt:532` — `Text("Custom")`
- `BrowserSettingsSheet.kt:551` — `Text("Width")`
- `BrowserSettingsSheet.kt:566` — `Text("Height")`
- `FilePreviewScreen.kt:486` — `Text("Loading...")`
- `ChatToolDetailUI.kt:1026` — `Text("Loading...")`
- `MemoryManagementScreen.kt:333` — `Text("Save")`
- `FilePreviewScreen.kt:1148` — `Toast.makeText(..., "No app available to open this file.")`
- `StreamingMarkdownText.kt:380` — `Toast.makeText(..., "Copied: $preview")`
- `ModelGroupDetailScreen.kt:180` — `showSnackbar("Name saved")`
- `ChatScreen.kt:3170` — `Text("Skydive")`

**المقتطف الحرفي:**

```kotlin
// BrowserSettingsSheet.kt:510-566
Text("Default (auto by UA)", style = MaterialTheme.typography.bodyMedium)
// ...
Text("Custom", style = MaterialTheme.typography.bodyMedium)
// ...
label = { Text("Width") },
// ...
label = { Text("Height") },
```

```kotlin
// FilePreviewScreen.kt:1148
Toast.makeText(context, "No app available to open this file.", Toast.LENGTH_SHORT).show()

// StreamingMarkdownText.kt:380
Toast.makeText(context, "Copied: $preview", Toast.LENGTH_SHORT).show()
```

**الأثر:** عدم اكتمال العربية، مع احتمال ظهور نصوص إنجليزية للمستخدم العربي. هذه مشكلة جودة/تعريب وليست ثغرة تنفيذية مؤكدة.

**الإصلاح المقترح دون تنفيذ:** إضافة موارد `strings.xml` واستخدام `stringResource`/تنسيق placeholders، ثم إكمال المفتاحين العربيين الناقصين `update_error_forbidden_with_link` و`update_error_open_releases`.

## 5. ملاحظات على عناصر لم تُصنّف كأعطال مؤكدة

- `ToolValueTagWrapper.kt` يرفض nested/malformed markers ويفصل بين text value وpath value؛ القراءة تدعم أن التحقق مقصود ومحدد.
- `StrictJsonValues.kt` يرفض strings والأرقام الكسرية خارج Int، ويلتقط `ArithmeticException` و`NumberFormatException` المحددين؛ لم يظهر خلل مباشر في هذا المسار.
- `FileReadTool.kt` يطبق حدًا صلبًا 80,000 محرف، ويستخدم `resolveSessionHostPath`، مع paging/truncation؛ لم أعدّ ذلك finding.
- `FileWriteTool.kt` و`FileEditTool.kt` يطبقان فحص المسار، وFeed read-only، وحماية mount للقراءة فقط قبل التعديل؛ لم يُنفّذ أي تعديل عليهما.
- `ChatLinkResolver.kt` يسجل `schemePresent` و`queryPresent` بدل query الخام، وهذا نمط redaction جيد. ما يزال `ExternalApp` يعيد URL بحكم الوظيفة، لكن لم يظهر في القراءة أن query يُطبع خامًا.
- `ExecutionCoordinator.kt` لا يسجل command text، بل الطول فقط؛ الملاحظة الوحيدة هي session/path diagnostics المبينة في Z-08.
- `BrowserUseOffloadHandler.kt` يفرض timeout قدره 90 ثانية ويعيد أخطاء parsing صريحة في مسار CLI، لكن `BrowserActionInput.parse` الداخلي لا يزال يخفي سبب فشل النوع كما في Z-06.
- `PersistentShellStreamSupport.kt` يفرض حدودًا على output وlive line، ويحتفظ بحدود UTF-8 الجزئية بدل تقطيع code point؛ لم يظهر خلل مباشر في القراءة الساكنة.
- `AppDatabase.kt` و`RiskGate.kt` و`BrowserGuard.kt` قُرئت قراءة سريعة فقط وفق القيد، ولم تُعدّل. `BrowserGuard.Target.parse` يستخدم `runCatching` لإرجاع null عند JSON غير صالح، وهو متسق مع مسار رفض آمن ولم أرفعه كخلل مؤكد.
- `provider.db` لم يُلمس ولم تُنفذ عليه أي عملية تغيير.

## 6. الخلاصة التشغيلية

النتائج ذات الأولوية قبل ادعاء «0 خطأ» هي: إزالة `GlobalScope` من مسارات OAuth، جعل عمليات provider/Room غير حاجبة لخيط الواجهة، فصل فشل قراءة shell عن exit `-1` العادي، تضييق تشخيصات session/path، واستبدال nullable swallowing في `BrowserActionInput` بنتيجة خطأ قابلة للتشخيص. كما ينبغي إكمال موارد العربية وإزالة النصوص الثابتة المهمة من Compose.

لم تُنفّذ أي من هذه الإصلاحات في هذا الفرع. هذا الملف هو artifact التدقيق الوحيد الذي أُنشئ، ولم تُشغّل GitHub Actions.
