# Batch 15 — إعدادات المزود وتنزيلات blob

## النطاق وطريقة الفحص

قُرئت `ProviderDetailScreen.kt` كاملةً (1–1225) مع تتبع تصدير إعدادات المزوّد والملف المؤقت. لم يظهر finding جديد في الشاشة؛ أُعيد التحقق من F-007 المسجلة سابقًا، المتعلقة بتضمين بيانات الاعتماد في ملف التصدير ومشاركته. لفحص F-020 واسم تنزيل blob، راجعت `BrowserUseManager.kt` في 150–245 و276–325، و`BrowserTabPool.kt` في 250–555 و790–830 و895–930؛ لم يُدّع اكتمال مراجعة `BrowserTabPool.kt` كله (1–1269)، وتظل تغطيته الشاملة معلقة في ledger.

## ملفات سليمة مُفحصة بالكامل

- `ProviderDetailScreen.kt` (1–1225): لا finding جديد؛ تم فحص تنظيف ملف التصدير المؤقت في `cacheDir`، ومواضع F-007 السابقة. لا أعيد تسجيل F-007.
- `BrowserUseManager.kt` (النطاقات المذكورة فقط): لا finding جديد مستقل في تمرير callback؛ الخطر المحدد أدناه يقع في اسم الوجهة عند الكتابة.

## F-064 — Medium — confirmed — filename من blob قد يكتب خارج workspace

**الموقع:** `BrowserTabPool.kt:371-388,454-483`؛ caller chain في `BrowserUseManager.kt` وواجهة JavaScript المسجلة سابقًا في F-020.

**المقتطف الحرفي 1 — بناء الوجهة وإضافة الاسم دون containment (18 سطرًا):**

```kotlin
    private fun sessionWorkspaceDir(): File? {
        val sid = sessionId ?: return null
        return File(File(File(context.filesDir, "minis-sessions"), sid), "workspace")
            .apply { mkdirs() }
    }

    /** name.ext → name-1.ext → name-2.ext … until unused. */
    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$base-$i" else "$base-$i.$ext")
            i++
        }
        return f
    }
```

**المقتطف الحرفي 2 — كتابة bytes إلى `dest` المحسوب من الاسم (30 سطرًا):**

```kotlin
    internal fun saveBlobDownload(data: ByteArray, filename: String, mimeType: String?) {
        val dir = sessionWorkspaceDir() ?: run {
            Log.w(TAG, "blob download rejected: no session bound to pool")
            return
        }
        // guessFileName on a blob: URL yields "downloadfile.bin" — refine the
        // extension from the blob's actual MIME type when we have one.
        var name = filename
        if ((name.endsWith(".bin") || !name.contains('.')) && mimeType != null) {
            android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.let { ext ->
                name = name.substringBeforeLast('.') + "." + ext
            }
        }
        val dest = uniqueFile(dir, name)
        val id = registerDownload(dest, data.size.toLong())
        val job = downloadScope.launch {
            try {
                dest.writeBytes(data)
                finishDownload(id, dest)
            } catch (e: kotlinx.coroutines.CancellationException) {
                runCatching { dest.delete() }
                settleDownload(id, DownloadState.FAILED, reason = "Cancelled")
            } catch (t: Throwable) {
                Log.w(TAG, "blob download save failed: ${t.message}")
                runCatching { dest.delete() }
                settleDownload(id, DownloadState.FAILED, reason = t.message ?: "error")
                onDownloadEvent?.invoke("Download failed: ${middleTruncated(dest.name)} — ${t.message}")
            }
        }
        downloadJobs[id] = job
    }
```

**السلسلة والأثر والشروط:** صفحة ويب داخل WebView تستطيع طلب `__minis__.saveBlobDownload(dataUrl, filename)` عبر الجسر الموثق في F-020؛ يمرر `BrowserUseManager` الاسم إلى `onBlobDownloadData` ثم يصل إلى `BrowserTabPool.saveBlobDownload`. عند وجود session، يبني `dir` كمجلد `workspace` ثم يدمج `filename` مباشرةً في `File(dir, name)` دون تطبيع/رفض `..` أو canonical containment. اسم نسبي مثل `../sibling/loot.txt` قد يخرج من workspace إلى مجلد شقيق ضمن ملفات التطبيق، ويظل `uniqueFile` خارجه إذا صادف الوجهة موجودة. بعدها تكتب `dest.writeBytes(data)`. يلزم أن يصل المحتوى إلى WebView والجسر وأن توجد جلسة مرتبطة؛ الأثر كتابة داخل صلاحيات التطبيق فقط، لا تجاوز صلاحيات النظام. هذا خلل بحد الكتابة على القرص، مستقل عن تزوير نتائج الأدوات في F-020.

## النتيجة

النتائج الجديدة: F-064. `ChatGPT_CrossCheck = PENDING`. أُكمل الفحص الكامل لـ`ProviderDetailScreen.kt`؛ يظل الفحص الكامل لـ`BrowserTabPool.kt` معلّقًا، رغم تحقق نطاقات F-064. لم تُعدّل ملفات تشغيلية ولم تُشغّل GitHub Actions.
