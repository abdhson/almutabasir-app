# Batch 12 — Hub والخدمات والروابط العميقة

## النطاق وطريقة الفحص

قُرئت الملفات السبعة التالية كاملةً: `HubActions.kt` (469 سطرًا)، `HubService.kt` (120)، `DeepLinkCoordinator.kt` (87)، `DeepLinkHandler.kt` (245)، `OwnScheme.kt` (57)، `ForegroundServiceStarts.kt` (30)، و`WebPreviewShortcut.kt` (200). تتبعت استقبال أوامر Hub من `Hub.start` إلى `HubActions.handle`، ومسارات موافقة الأوامر البعيدة، ومعالجة deep links من `MainActivity` إلى التنقل، واستهلاك رابط HTML في `ChatScreen` ثم إعداد `WebViewHolder`. فُحص موضع استدعاء تثبيت الاختصار، وهو معطّل حاليًا بشرط `WEBAPP_PIN_ENTRY_ENABLED`. لم أفتح `RiskGate.kt` المحظور ولم أراجع ملفات XML أو إعدادات manifest؛ لذا لا أجزم بقابلية الوصول الخارجية للـActivity من تطبيق آخر.

## ملفات سليمة مُفحصة بالكامل

- `HubActions.kt`: تفصل أوامر التحكم عن بُعد؛ العمليات الحساسة في `GATED` تمر عبر فحص `RiskGate`، وأوامر المهمة تُشغّل على guarded agent، وكتابة/قراءة الملفات تمر عبر `SandboxPaths.host` مع حد حجم للتنزيل. فُحصت السلسلة الواردة من Hub، ولم أستنتج تجاوزًا مستقلاً من هذا النطاق.
- `HubService.kt`: يرفع الخدمة إلى foreground قبل متابعة العمل، يجمع حالة الاتصال وعدد الأجهزة في collector واحد، ويلغي النطاق عند التدمير، ويستخدم `PendingIntent` غير قابل للتغيير.
- `DeepLinkCoordinator.kt`: حالات pending محددة تُستهلك وتُصفّر؛ لا ينفذ side effect بذاته.
- `OwnScheme.kt`: يقبل فقط أسماء الأنظمة الثلاثة المحددة، ويبني intent صريحًا إلى `MainActivity` عند إنشاء الرابط داخليًا.
- `ForegroundServiceStarts.kt`: انتقالات البدء/الإيقاف/الترويج متزامنة، والتذكرة القديمة لا تمسح انتظار بدء أحدث.
- `WebPreviewShortcut.kt`: يفحص نوع الرابط `file://` ووجود المسار وsession ID، لكن لا يثبت containment تحت `/var/minis`؛ مسار الـdeep link الذي يقبل الملفات بلا containment مسجل ضمن F-057 أدناه. مسار زر التثبيت الحالي gated off (`WEBAPP_PIN_ENTRY_ENABLED`)، فلا أعده سطح استغلال مستقلًا نشطًا.

## F-057 — High — suspected — رابط HTML عميق قد يمرّر مسارًا خارج sandbox إلى WebView ذي وصول file واسع

**الملفات والسطور:** `DeepLinkHandler.kt:130-145`؛ `ChatScreen.kt:2338-2350`؛ `WebViewHolder.kt:49-62`.

**المقتطف الحرفي 1 — تركيب المسار من URI دون تحقق من `..`:**

```kotlin
                val segments = path.removePrefix("/")
                    .split('/')
                    .filter { it.isNotEmpty() }
                val sid = segments.firstOrNull()
                when {
                    sid.isNullOrBlank() -> DeepLinkAction.Unknown
                    segments.size == 1 -> DeepLinkAction.OpenSession(sid)
                    else -> {
                        val resourcePath = "/" + segments.drop(1).joinToString("/")
                        val title = uri.getQueryParameter("title").orEmpty()
                        DeepLinkAction.OpenHtmlPreview(sid, resourcePath, title)
                    }
                }
```

**المقتطف الحرفي 2 — تحويل القيمة مباشرة إلى ملف ورابط `file://`:**

```kotlin
        val absPath = "/var/minis" + pending.resourcePath
        val file = java.io.File(absPath)
        if (!file.exists()) {
            com.openminis.app.logging.AppLogger.warning(
                "ChatScreen",
                "pinned HTML preview path missing: $absPath",
            )
            return@LaunchedEffect
        }
        val url = "file://${file.absolutePath}"
        htmlPreviewHolder?.destroy()
        htmlPreviewHolder = com.openminis.app.ui.preview.WebViewHolder(appCtx, url)
```

**المقتطف الحرفي 3 — إعداد WebView يسمح لملف بقراءة ملفات أخرى والوصول للشبكة:**

```kotlin
    @SuppressLint("SetJavaScriptEnabled")
    val webView: WebView = WebView(appContext).apply {
        settings.javaScriptEnabled = true       // sandbox HTML demos rely on JS
        settings.domStorageEnabled = true
        settings.allowFileAccess = true         // file:// for sandbox previews
        settings.allowContentAccess = true
        // Same-origin file:// access is needed so `<script src="game.js">`
        // sitting next to a sandbox HTML loads correctly. We accept the small
        // attack surface because all paths come from PRoot-resolved sandbox
        // outputs, never untrusted user content from the network.
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = true
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = true
```

**سلسلة الاستدعاء والأثر:** `MainActivity` يمرر `intent.data` إلى `DeepLinkHandler.parse` → `DeepLinkHandler` يقبل رابط `session/<id>/<resource>` بعد التحقق من اسم scheme فقط → `AppNavigation` يضعه في `DeepLinkCoordinator` → `ChatScreen` يضيف القيمة إلى `/var/minis` ويحمّل الناتج في `WebViewHolder`. لا يوجد في هذه السلسلة فحص canonical/containment للمسار أو منع `..`، رغم أن إعدادات WebView تفعّل JavaScript و`allowUniversalAccessFromFileURLs`. لذلك قد يسمح رابط مصاغ بمسار متراجع بتحميل ملف خارج `/var/minis`، ومن ثم تعريض ملفات التطبيق المحلية التي يمكن للـWebView قراءتها لمحتوى الصفحة، وربما طلبات الشبكة التي تصدرها الصفحة. درجة الخطورة مرتفعة إن كان المدخل قابلًا للاستدعاء من جهة خارجية؛ لكن قابلية وصول تطبيق آخر إلى الـActivity لم تُثبت هنا لأن التحقق من manifest خارج نطاق الملفات المطلوب، لذلك الحالة **محتمل** لا مؤكدة. يستقبل `DeepLinkHandler` أيضًا `minis` و`nanomuse` و`almutabasir` بحسب `OwnScheme`; زر تثبيت الاختصار الذي ينشئ هذا الشكل مخفي حاليًا، لكن ذلك لا يمنع تكوين Intent مباشر إذا كان المدخل الخارجي متاحًا.

## النتيجة

النتائج الجديدة: F-057. قيمة `ChatGPT_CrossCheck = PENDING`. اكتمل الفحص السطري للملفات السبعة المحددة مع تتبع callers؛ لم تُجرَ تعديلات تشغيلية ولم تُشغّل GitHub Actions.
