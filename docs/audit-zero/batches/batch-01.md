# Batch 01 — المصادقة والتحقق وإدخال أدوات المتصفح

## نطاق القراءة

قُرئت الملفات التالية كاملة، من أول سطر إلى آخر سطر، مع مراجعة callers/callees الظاهرة في الملف وعقود الدوال ذات الصلة:

- `android/src/android/app/src/main/java/com/openminis/app/auth/OAuthManager.kt` — الأسطر 1-425.
- `android/src/android/app/src/main/java/com/openminis/app/auth/XAIOAuthManager.kt` — الأسطر 1-576.
- `android/src/android/app/src/main/java/com/openminis/app/provider/ToolJsonRepair.kt` — الأسطر 1-162.
- `android/src/android/app/src/main/java/com/openminis/app/browser/BrowserActionInput.kt` — الأسطر 1-138.
- `android/src/android/app/src/main/java/com/openminis/app/tools/ToolValueTagWrapper.kt` — الأسطر 1-69.
- `android/src/android/app/src/main/java/com/openminis/app/util/StrictJsonValues.kt` — الأسطر 1-59.

لم تُجرَ أي تغييرات على ملفات التشغيل. جميع التوصيات أدناه غير منفذة.

## F-001 — High — مؤكد — OAuthManager يقبل callback بلا state

**الملف والسطور:** `OAuthManager.kt:164-184`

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

**التحليل:** الشرط يرفض state غير الفارغ إذا كان مختلفًا، لكنه يسمح صراحةً بـ `state == null`. هذا يضعف حماية CSRF في callback الذي سيستمر إلى `exchangeCode(code)`.

**سيناريو الفشل:** يصل طلب loopback بلا state أو يزيل وسيط state، فيُعامل كـ callback صالح وتُستبدل حالة OAuth/الرمز للحساب الجاري إذا استطاع المهاجم التأثير في مسار callback المحلي.

**الإصلاح المقترح دون تنفيذ:** اشتراط `state != null && state == currentState`، ورفض/إيقاف الخادم عند null أو mismatch، ثم مسح `currentState` بعد callback صالح أو فاشل. يجب اختبار callback المتأخر وإعادة الدخول حتى لا يكسر الإصلاح تجربة OAuth.

## F-002 — High — مؤكد — XAIOAuthManager يقبل state مفقودًا

**الملف والسطور:** `XAIOAuthManager.kt:493-501`

**المقتطف الحرفي:**

```kotlin
                loginCallbackServer?.stop()
                loginCallbackServer = null
                Log.i(TAG, "xAI callback received — code length: ${code.length}")

                if (expectedState.isNotEmpty() && state != null && state != expectedState) {
                    throw Exception("xAI OAuth state mismatch — possible CSRF, refusing to exchange")
                }

                exchangeCodeForToken(code)
            }

            Log.i(TAG, "=== xAI OAuth login complete (instance: $instanceId) ===")
            return accessToken
        } finally {
            isAuthenticating = false
            disarmDismissalDetector()
        }
```

**التحليل:** التحقق مشروط بثلاثة أمور، منها `state != null`. إذا كان `expectedState` موجودًا لكن callback يعيد null، يمر التنفيذ مباشرة إلى exchange.

**سيناريو الفشل:** callback غير مكتمل أو متلاعب به يصل بلا state؛ يبادل التطبيق code رغم أن login بدأ بـ state محفوظ.

**الإصلاح المقترح دون تنفيذ:** جعل الشرط رفضًا افتراضيًا: `if (expectedState.isEmpty() || state != expectedState) throw ...`. يجب الحفاظ على مسار إلغاء المستخدم منفصلًا عن مسار callback حتى لا يُفسر الإلغاء كـ CSRF.

## F-003 — Medium — محتمل — GlobalScope في مؤقت إلغاء xAI

**الملف والسطور:** `XAIOAuthManager.kt:528-575`

**المقتطف الحرفي:**

```kotlin
    private fun armDismissalDetector() {
        disarmDismissalDetector()
        val observer = object : DefaultLifecycleObserver {
            @Volatile var sawBackgrounded = false

            override fun onPause(owner: LifecycleOwner) { sawBackgrounded = true }
            override fun onStop(owner: LifecycleOwner) { sawBackgrounded = true }

            override fun onResume(owner: LifecycleOwner) {
                if (!sawBackgrounded) return
                GlobalScope.launch {
                    delay(1500)
                    val server = loginCallbackServer ?: return@launch
                    Log.w(TAG, "App resumed without OAuth callback — treating as user dismissal, stopping server")
                    server.stop()
                }
            }
        }
        dismissalObserver = observer
        try {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
            }
        } catch (e: Exception) {
            Log.w(TAG, "armDismissalDetector failed to attach observer: ${e.message}")
        }
    }

    private fun disarmDismissalDetector() {
        val observer = dismissalObserver ?: return
        dismissalObserver = null
        try {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                ProcessLifecycleOwner.get().lifecycle.removeObserver(observer)
            }
        } catch (_: Exception) {}
    }
```

**التحليل:** المؤقت محدود بـ 1.5 ثانية، لكن Job لا يُحتفظ به ولا يُلغى في `disarmDismissalDetector`. يعتمد الإغلاق على قراءة مشتركة لـ `loginCallbackServer`، ولذلك لا يمكن إثبات race من الملف وحده، لكنه يحتمل إيقاف server لمحاولة لاحقة.

**الإصلاح المقترح دون تنفيذ:** حفظ Job مرتبط بالمحاولة، إلغاؤه في `disarmDismissalDetector` وعند callback الناجح، وربط المؤقت برمز login generation لا بمجرد nullable server.

## F-004 — Low — تحسيني/محتمل — ابتلاع Throwable في إصلاح JSON

**الملف والسطور:** `ToolJsonRepair.kt:104-125`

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

**التحليل:** الاستثناء المتوقع هنا هو فشل parsing، لكن `Throwable` أوسع من الحاجة. الأثر الحالي غالبًا تشخيصي، لا يثبت crash مباشرًا.

**الإصلاح المقترح دون تنفيذ:** التقاط استثناء JSON المتوقع فقط، مع عداد منقح لمحاولات الإصلاح الفاشلة.

## F-005 — Medium — محتمل — BrowserActionInput يخفي سبب فشل النوع

**الملف والسطور:** `BrowserActionInput.kt:53-87`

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

**التحليل:** strict accessors مصممة لرفض النوع الخاطئ، لكن الغلاف يعيد `null` بلا اسم الحقل أو السبب. هذا يضعف إصلاح tool call ويجعل الخطأ العام غير قابل للتشخيص.

**الإصلاح المقترح دون تنفيذ:** نوع نتيجة `Parsed/Invalid(field, reasonCode)` بدل nullable، مع منع تسجيل النص الخام أو cookie values.

## ملفات سليمة مُفحصة بالكامل

- `ToolValueTagWrapper.kt:1-69`: فحص balanced/opening wrappers، nested/hash mismatch، وفصل text عن path؛ لم يظهر تجاوز مباشر في القراءة.
- `StrictJsonValues.kt:1-59`: فحص حدود Int، رفض fractional/out-of-range، ورفض Boolean النصي؛ السلوك صارم ومقصود.
- `OAuthManager.kt:1-425`: بالإضافة إلى F-001، راجعت PKCE، token/refresh storage، redaction، response closing، وmanual bearer export/import. لم أعتبر `sanitizeBody` تسريبًا مباشرًا في هذه الدفعة.
- `XAIOAuthManager.kt:1-576`: راجعت discovery endpoint validation، PKCE، callback cancellation، refresh، token persistence، وlifecycle observer؛ F-002 وF-003 هما النتيجتان المسجلتان.

## إعادة فحص Z-01..Z-10

- Z-01 وZ-02: تأكدا جزئيًا وتحوّلا إلى F-003 مع إضافة F-001 وF-002 كأعلى خطورة.
- Z-06: بقي مشتبهًا وأُعيد توثيقه كـ F-005.
- Z-09: بقي مشتبهًا وأُعيد توثيقه كـ F-004.
- Z-03 وZ-04 وZ-05 وZ-07 وZ-08 وZ-10: ملفاتها ليست ضمن هذه الدفعة، وستعاد مراجعتها في دفعاتها الفعلية.
