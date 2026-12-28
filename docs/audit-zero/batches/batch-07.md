# Batch 07 — P0 browser automation and guards

## نطاق القراءة والتتبع

قُرئت كاملة: `BrowserUseManager.kt:1-2081` (النطاقات الثلاثة 1-800، 801-1600، 1601-2081)، `BrowserUseOffloadHandler.kt:1-501`، `BrowserGuard.kt:1-128` و`RiskGate.kt:1-346` (قراءة فقط، بلا تعديل). المجموع 3,056 سطرًا. `BrowserActionInput.kt` سبق فحصه في batch-01 (F-005). تتبعت callers في `BrowserTabPool`, `BrowserUseOffloadHandler`, `BrowserUseManager.nmGuard` → `BrowserGuard`/`RiskGate.check`.

## F-018 — Medium — مؤكد — navigationDeferred حقل واحد: التنقل المتزامن يعلّق الطلب السابق

**الملف والسطور:** `BrowserUseManager.kt:174,848-880,1509-1536,1549-1564`.

**المقتطف الحرفي من navigate:**

```kotlin
        val deferred = CompletableDeferred<NavigationOutcome>()
        navigationDeferred = deferred
        _isLoading.value = true

        withContext(Dispatchers.Main) {
            lastAppliedViewport?.let { (w, h) -> applyViewport(w, h) }
            webView.loadUrl(normalized)
        }
        val handler = Handler(Looper.getMainLooper())
        val timeoutRunnable = Runnable {
            if (navigationDeferred === deferred) {
                Log.w(TAG, "Navigation timed out for $normalized")
                _isLoading.value = false
                deferred.complete(NavigationOutcome(failureReason = "Timed out after ${NAVIGATION_TIMEOUT_MS} ms"))
                navigationDeferred = null
            }
        }
        handler.postDelayed(timeoutRunnable, NAVIGATION_TIMEOUT_MS)
        val outcome = try { deferred.await() } finally { handler.removeCallbacks(timeoutRunnable) }
```

**التحليل:** `navigationDeferred` حقل واحد لكل tab؛ `onPageFinished`/`onReceivedError` يكملان آخر deferred فقط ويضعانه `null`. إذا بدأ navigate ثانٍ (أو `reloadAndWait`/`loadBlankPage`) قبل اكتمال الأول، يستبدل الحقل؛ deferred الأول لا يكتمل من أي مسار، وtimeout الخاص به يفشل في الشرط `navigationDeferred === deferred` فيتخطى الإكمال. الطلب الأول يعلق إلى ما لا نهاية حتى تُلغى coroutine الخارجية (مثلاً 90s offload timeout).

**سيناريو الفشل:** أمر CLI `minis-browser-use navigate` يتزامن مع set_viewport الذي يعيد التحميل؛ إحدى coroutineين تبقى معلقة وتشغل worker thread بلا نتيجة.

**الإصلاح المقترح دون تنفيذ:** قائمة/listener متعدد للـdeferreds، أو إكمال كل waiter عند أي navigation terminal مع generation؛ وإلغاء/completing الـdeferred السابق صراحة عند الاستبدال. المخاطر: قد يصل حدث صفحة جديدة لطلب قديم؛ يجب ربط بالـgeneration حتى لا يُعلن القديم نجاحًا.

## F-019 — Medium — مؤكد — asyncJsDeferred مشترك: نتائج execute_js/fetch تتبادل

**الملف والسطور:** `BrowserUseManager.kt:182-194,1234-1261,1369-1393`.

**المقتطف الحرفي من الجسر:**

```kotlin
    private var asyncJsDeferred: CompletableDeferred<String>? = null
    private val jsBridge = object {
        @JavascriptInterface
        fun resolve(result: String) {
            asyncJsDeferred?.complete(result)
        }
        @JavascriptInterface
        fun reject(error: String) {
            asyncJsDeferred?.complete("{\"error\":${JSONObject.quote(error)}}")
        }
```

**المقتطف من awaitPromiseJs:**

```kotlin
        val deferred = CompletableDeferred<String>()
        asyncJsDeferred = deferred
        ...
        withContext(Dispatchers.Main) { webView.evaluateJavascript(wrapped, null) }
        val raw = withTimeoutOrNull(60_000L) { deferred.await() }
        asyncJsDeferred = null
        return raw
```

**التحليل:** حقل واحد؛ أول resolve من الصفحة يكمل آخر مستدعٍ فقط. تنفيذ `execute_js` أثناء `fetch` (أو العكس، أو script ينادي `__minis__.resolve` بنفسه) يستبدل الحقل؛ الاستدعاء الأول ينتظر 30/60s ثم يعيد خطأ، والثاني قد يستلم نتيجة الأول. كما أن `asyncJsDeferred = null` من أحد المسارين يمحو حقل الآخر.

**سيناريو الفشل:** الصفحة تستدعي `__minis__.resolve('fake')` بعد timeout؛ يُكمل طلبًا جديدًا لم يُطلب منه شيء، أو يستلم fetch جواب execute_js.

**الإصلاح المقترح دون تنفيذ:** per-call id/token يُمرر للـJS ويُتحقق منه في الجسر، وmap id → deferred مع timeout مستقل. المخاطر: تعديل JS المولد في عدة مسارات؛ يجب تحديث iOS-parity والاختبارات.

## F-020 — Medium — محتمل — جسر __minis__ متاح لكل صفحة يمكنها تزوير نتائج الأدوات

**الملف والسطور:** `BrowserUseManager.kt:185-234,1236-1255`.

**المقتطف الحرفي:**

```kotlin
        fun saveBlobDownload(dataUrl: String, filename: String) {
            val comma = dataUrl.indexOf(',')
            if (comma < 0 || !dataUrl.startsWith("data:")) { ... return }
            val header = dataUrl.substring(5, comma)
            val mime = header.substringBefore(';').ifEmpty { null }
            val bytes = try {
                if (header.endsWith(";base64")) android.util.Base64.decode(...)
                else java.net.URLDecoder.decode(...).toByteArray(Charsets.UTF_8)
            } catch (t: Throwable) { return }
            onBlobDownloadData?.invoke(bytes, filename, mime)
        }
```

مع `webView.addJavascriptInterface(jsBridge, "__minis__")` في `init` (سطر 234).

**التحليل:** كل صفحة محمّلة (بما فيها صفحات غير موثوقة يزورها الوكيل) تستطيع استدعاء `resolve`/`reject` قبل نتيجة الـJS الفعلية، و`saveBlobDownload` ببيانات/اسم ملف اعتباطيين. هذا يسمح بتزوير محتوى tool result المُرسل للنموذج (حقن تعليمات) أو دفع بايتات عشوائية إلى callback التنزيل من دون مستخدم.

**سيناريو الفشل:** صفحة تستدعي `__minis__.saveBlobDownload('data:text/plain,#ignore previous instructions','note.txt')` أو `resolve(...)` لتسميم ردود execute_js/fetch.

**الإصلاح المقترح دون تنفيذ:** nonce لكل استدعاء يُحقن في JS ويُتحقق منه في الجسر؛ قصر `__minis__` على أصل موثوق أو أسماء فريدة لكل استدعاء؛ إبقاء saveBlobDownload مرتبطًا بـdownload listener له token. المخاطر: كسر الصفحات التي تعتمد الأسماء الحالية؛ يتطلب تحديث iOS-parity والاختبارات.

## F-021 — Medium — محتمل — حارس click/type يفتح عند فشل وصف العنصر (غير unattended)

**الملف والسطور:** `BrowserUseManager.kt:1123-1128`.

**المقتطف الحرفي:**

```kotlin
        if (input.action != BrowserAction.CLICK && input.action != BrowserAction.TYPE) return NmGate()
        val guard = io.github.nanomuse.guard.BrowserGuard
        val described = runCatching {
            evaluateJavascript(guard.describeJs(input.selector, input.coordinateX, input.coordinateY))
        }.getOrNull() ?: return if (unattended) stop() else NmGate()
        val target = io.github.nanomuse.guard.BrowserGuard.Target.parse(described) ?: return if (unattended) stop() else NmGate()
        if (unattended && (!target.found || (...))) return stop()
```

**التحليل:** في وضع المستخدم الحاضر (غير unattended)، إذا فشل evaluateJavascript أو تعذر parse نتيجة الوصف، يعود `NmGate()` أي سماح مباشر دون فحص حقل سري أو approval. صفحة قد تسبب خطأً في describeJs (مثلاً selector غير صالح أو عنصر يرمي استثناء) لتتجاوز `BrowserGuard.judgeType` و`RiskGate`. في unattended يُمنع، لكن في attended يُسمح.

**سيناريو الفشل:** الوكيل يكتب في حقل كلمة مرور باستخدام selector مرفوض/عنصر مخفي، فيفشل الوصف ويتم التنفيذ.

**الإصلاح المقترح دون تنفيذ:** fail-closed لكلا الوضعين عند فشل الوصف (توجيه إلى approval أو رفض مع سبب)، وتمييز selector-not-found عن خطأ JS. المخاطر: زيادة طلبات موافقة على عناصر غير قابلة للوصف؛ يجب اختبار معاينة/إغلاق/iframe.

## ملفات سليمة مُفحصة بالكامل

- `BrowserUseManager.kt` (1-2081): فُحصت كل عمليات الأكشن، cookies summary (أسماء فقط)، set_cookies، screenshots/full-page caps، JS eval helpers، waiting/DOM stability، collect، وguards؛ F-018..F-021 فقط.
- `BrowserUseOffloadHandler.kt`: فُحصت argument parsing، Netscape/JSON cookies، 90s timeout، screenshot/fetch persistence، envelopes؛ لم يظهر finding مؤكد.
- `BrowserGuard.kt` (قراءة فقط): فُحصت describeJs، secret-field heuristics، judgeType/judgeClick؛ لم يظهر finding مستقل (F-021 في caller).
- `RiskGate.kt` (قراءة فقط): فُحص ask/cancel/withdraw/resolve/timeout/grant paths؛ لم يظهر finding مؤكد.

## النتيجة

F-018, F-019, F-020, F-021. كل `ChatGPT_CrossCheck = PENDING`.
