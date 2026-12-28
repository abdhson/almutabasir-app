# Batch 16 — BrowserTabPool ومساعدات Browser/WebView

## النطاق وطريقة الفحص

قُرئت كاملةً: `BrowserTabPool.kt` (1–1269)، `BrowserAction.kt` (1–111)، `BrowserActionResult.kt` (1–36)، `BrowserHistory.kt` (1–148)، `BrowserUseJS.kt` (1–463)، `GoogleAuthRouter.kt` (1–69)، `InterceptedDialogQueue.kt` (1–114)، `NavigationOutcome.kt` (1–34)، `BrowserDownloadsSheet.kt` (1–248)، `BrowserExternalSchemeHandler.kt` (1–265)، `BrowserHistorySheet.kt` (1–213)، `BrowserSettingsSheet.kt` (1–692)، `BrowserSheet.kt` (1–642)، `BrowserWebView.kt` (1–86)، `WebPreviewBottomSheet.kt` (1–503)، `WebPreviewFullscreenScreen.kt` (1–369)، `WebViewHolder.kt` (1–437)، و`BrowserHandOver.kt` (1–89). تتبعت كذلك callers ذات الصلة عبر `BrowserUseManager`, `ChatViewModel`, `UrlPreviewSheet`، وحالة UI للتنزيلات.

## حسم F-057 من AndroidManifest.xml

تعديل الثقة: **F-057 مؤكد من جهة الوصول الخارجي**. `MainActivity` معلنة `android:exported="true"`، ويقبل intent-filter طلب `VIEW` مع `DEFAULT` و`BROWSABLE` للمخططين `nanomuse` و`almutabasir`. كلاهما من المخططات التي يقبلها `DeepLinkHandler`؛ لذا يستطيع تطبيق/رابط خارجي تمرير المسار إلى السلسلة التي تنتهي بتحميله في WebView. المخطط `minis` مذكور في تعليق manifest بأنه يبقى داخلياً، لكنه لا ينفي تعرض المخططين الآخرين. تصبح F-057 **High — confirmed**، دون إعادة ترقيمها أو تسجيلها كمسألة جديدة.

```xml
        <activity
            android:name=".MainActivity"
            android:configChanges="screenSize|smallestScreenSize|screenLayout|orientation"
            android:exported="true"
            android:launchMode="singleTask"
            android:resizeableActivity="true"
            android:theme="@style/Theme.Minis"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="nanomuse" />
                <data android:scheme="almutabasir" />
            </intent-filter>
        </activity>
```

## توضيح F-007: ملف التصدير المؤقت

في `ProviderDetailScreen.kt:1051-1077`، يُكتب JSON إلى `cacheDir/shared/<safeLabel>.json`، ثم يُنشأ `content://` URI ويُرسل عبر `ACTION_SEND` وchooser. بعد `startActivity(chooser)` تعود الدالة مباشرةً ولا تستدعي `delete()` للملف؛ لذلك يبقى الملف في cache بعد المشاركة، إلى أن يُحذف خارج هذا المسار أو يزيله النظام مع تنظيف cache. يؤكد ذلك بقاء ملاحظة F-007 الخاصة بتصدير بيانات الاعتماد؛ لا أُنشئ finding مكررًا.

## ملفات سليمة مُفحصة بالكامل

`BrowserAction.kt`, `BrowserActionResult.kt`, `BrowserHistory.kt`, `BrowserUseJS.kt`, `GoogleAuthRouter.kt`, `InterceptedDialogQueue.kt`, `NavigationOutcome.kt`, `BrowserDownloadsSheet.kt`, `BrowserHistorySheet.kt`, `BrowserSettingsSheet.kt`, `BrowserSheet.kt`, `BrowserWebView.kt`, `WebPreviewBottomSheet.kt`, `WebPreviewFullscreenScreen.kt`, و`BrowserHandOver.kt` — تمت قراءتها بالكامل ولم يظهر فيها finding مستقل جديد ضمن هذا النطاق. `BrowserExternalSchemeHandler.kt` و`WebViewHolder.kt` ضمن F-065 أدناه؛ و`BrowserTabPool.kt` ضمن F-066..F-068، إضافةً إلى F-064 السابقة.

## F-065 — Medium — confirmed — تنقل تلقائي في معاينة WebView يُعامل كأنه نقرة مستخدم

**المراجع:** `WebViewHolder.kt:99-124`; المصب `BrowserExternalSchemeHandler.kt:121-129,248-264`; caller `UrlPreviewSheet.kt:19-29`.

```kotlin
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: android.webkit.WebResourceRequest,
            ): Boolean {
                val urlStr = request.url?.toString()
                // T234: Google permanently disallows WebView for sign-in /
                // OAuth. Hand auth-domain navigation to Chrome Custom Tab.
                if (com.openminis.app.browser.GoogleAuthRouter.shouldRouteExternally(urlStr)) {
                    if (urlStr != null) {
                        com.openminis.app.browser.GoogleAuthRouter.openInCustomTab(view.context, urlStr)
                    }
                    return true
                }
                // T134: intent:// / market:// / tel: / mailto: get routed
                // out instead of trying to load as a page.
                // [T-android-user-initiated-scheme-dispatch] This WebView is
                // on screen and the user tapped the link inside it.
                return com.openminis.app.ui.browser
                    .BrowserExternalSchemeHandler
                    .handle(
                        view.context,
                        request.url,
                        com.openminis.app.ui.browser.BrowserExternalSchemeHandler
                            .Origin.USER_INITIATED,
                    )
            }
```

**السلسلة والأثر والشروط:** يفتح المستخدم URL في المعاينة، ثم يرسل المحتوى redirect أو يغير `location` إلى scheme خارجي. كل طلب `shouldOverrideUrlLoading` يُمرر إلى handler بوسم `USER_INITIATED` من دون تحقق gesture أو نقرة مستقلة؛ عندها يمكن للـhandler إطلاق `ACTION_VIEW`/`startActivity`، بما في ذلك تحليل `intent:`. قد يُفتح تطبيق خارجي نتيجة تنقل برمجي من الصفحة لا لتفاعل مباشر مع الرابط الخارجي. يتطلب ذلك صفحة معاينة تستطيع إصدار هذا التنقل وscheme يقبله handler.

## F-066 — Medium — confirmed — المهلة التسلسلية تضم مدة الإجراء لا انتظار القفل وحده

**المراجع:** `BrowserTabPool.kt:541-571,582-611`; callers `BrowserUseManager.kt:769-800,1935-1985`; `wait_for_dom_stable` يسمح بميزانية حتى 60,000 ms (`BrowserUseManager.kt:84-85`).

```kotlin
    private suspend fun executeSerialized(tabId: Int, input: BrowserActionInput): BrowserActionResult {
        val mutex = lockForTab(tabId)
        val result = withTimeoutOrNull(TAB_SERIAL_WAIT_TIMEOUT_MS) {
            mutex.withLock {
                // [T-browser-readaction-follow-tab-and-yolo-android] Pin
                // acquisition to the locked tab id. The follow-selected and
                // YOLO paths resolve a target tab id whose lock we hold here,
                // but input.tabId may be null (tab-less call) — without this
                // override acquireTab(null) would re-run the fan-out and could
                // land on a DIFFERENT tab than the one we locked, defeating
                // both the serialization and the follow-tab fix.
                runAcquiredAction(input, implicitTab = false, acquireTabId = tabId)
            }
        }
        return result ?: BrowserActionResult.error(
            context.getString(
                R.string.browser_use_tab_busy_timeout,
                tabId,
                (TAB_SERIAL_WAIT_TIMEOUT_MS / 1000L).toInt(),
            ),
        )
    }
```

**الأثر والشروط:** `withTimeoutOrNull` يحيط بـ`mutex.withLock { runAcquiredAction(...) }` كاملاً؛ لذا تُلغى العملية نفسها عند بلوغ 60 ثانية إجمالاً، وليس فقط عند طول انتظار القفل. قد تفشل عملية `wait_for_dom_stable` بطول 60 ثانية أو عملية أبطأ بينما يظهر الخطأ للمستدعي على أنه `tab busy timeout`. يتوقف الأثر على اختيار الحد الأعلى أو استهلاك انتظار القفل جزءاً من المهلة.

## F-067 — Low — confirmed — تحديثات قائمة التنزيلات read-modify-write غير ذرية

**المراجع:** `BrowserTabPool.kt:304-330,499-503`; مستمع لكل WebView عبر `BrowserUseManager.kt:232-253` وتنزيلات coroutine مستقلة عند 407-450 و469-484.

```kotlin
    private fun registerDownload(dest: File, totalBytes: Long): Long {
        val id = nextDownloadId.getAndIncrement()
        val entry = DownloadEntry(
            id = id,
            filename = dest.name,
            destination = dest,
            bytesDone = 0L,
            totalBytes = totalBytes,
            state = DownloadState.DOWNLOADING,
            startedAt = System.currentTimeMillis(),
        )
        _downloads.value = listOf(entry) + _downloads.value
        _activeDownload.value = DownloadUiState(dest.name, if (totalBytes > 0) 0f else -1f)
        return id
    }

    private fun updateDownloadEntry(id: Long, transform: (DownloadEntry) -> DownloadEntry) {
        _downloads.value = _downloads.value.map { if (it.id == id) transform(it) else it }
    }

    private fun updateDownloadProgress(id: Long, name: String, copied: Long, total: Long) {
        updateDownloadEntry(id) { it.copy(bytesDone = copied, totalBytes = total) }
        _activeDownload.value = DownloadUiState(
            name,
            if (total > 0) (copied.toFloat() / total).coerceIn(0f, 1f) else -1f,
        )
    }
```

**الأثر والشروط:** عمليتا قراءة-تعديل-كتابة متزامنتان على `_downloads.value` قد تقرآن snapshot واحدة ثم تكتب إحداهما فوق تحديث الأخرى؛ setter الخاص بـStateFlow لا يجعل التسلسل المركب ذريًا. عند تنزيلات متزامنة من callbacks/coroutines، قد تختفي خانة تنزيل أو تبقى حالتها قديمة رغم حفظ الملف. الأثر على حالة UI/السجل، لا يثبت فقد ملف التنزيل نفسه.

## F-068 — Low — confirmed — خريطة mutex تحتفظ بأقفال التبويبات المغلقة

**المراجع:** `BrowserTabPool.kt:98-110,541-571,591-593,795,866-880,1075-1092`.

```kotlin
    /**
     * [T-browser-use-per-tab-serial-android] Per-tab-id serial locks. Parallel
     * tool execution can fire two browser_use calls at the same explicit tab id;
     * letting both drive the one WebView corrupts state, so calls targeting the
     * SAME existing tab id run one-at-a-time through that tab's Mutex. Different
     * tab ids keep their own Mutex and still run concurrently. Calls with NO
     * tab_id are deliberately NOT funneled through a shared lock — they fan out
     * to separate (free / freshly-created) tabs in [acquireTab] so two
     * tab-less navigates run in parallel instead of deadlocking on one tab.
     */
    private val tabLocks = ConcurrentHashMap<Int, Mutex>()

    private fun lockForTab(id: Int): Mutex = tabLocks.getOrPut(id) { Mutex() }
```

**الأثر والشروط:** `lockForTab` يحتفظ mutex عند أول استعمال، ولا يحذف الإغلاق أو eviction التبويب المفتاح من الخريطة. مع فتح وإغلاق تبويبات كثيرة في جلسة طويلة، تتراكم locks بعدد التبويبات التاريخية بدلاً من الحية، باستهلاك ذاكرة محدود لكل تبويب؛ الأثر تراكمي ومنخفض.

## النتيجة

النتائج الجديدة في هذه الدفعة: F-065..F-068. كما رُفعت الثقة في F-057 إلى **High — confirmed** استناداً إلى manifest. جميع قيم `ChatGPT_CrossCheck = PENDING`. لم تُعدّل ملفات تشغيلية ولم تُشغّل GitHub Actions.
