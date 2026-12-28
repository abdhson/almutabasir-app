# HANDOFF_NEXT_ACCOUNT

## حالة التسليم

هذه حزمة إغلاق وتسليم سريعة وخفيفة الرصيد لمراجعة القراءة فقط. لم يُعدّل أي كود تشغيلي، ولم تُشغّل GitHub Actions، ولم تُتابع `batch-10`.

- المستودع: `abdhson/almutabasir-app`
- الفرع الحالي: `audit/zero-errors`
- الالتزام الحالي قبل حزمة التسليم: `424290cb0a5780756b4ded41a85a6b8196273b59`
- الفرع `feat/supervisor-integrated`: `f28aafaa2c8d8136264e479b710b3517cacc7fa0`
- حالة الفرع قبل التوثيق: نظيف، ومتطابق مع `origin/audit/zero-errors` عند `424290cb...`.

## القيود المحمية

ممنوع لمس `AppDatabase.kt` أو `provider.db` أو `RiskGate.kt` أو `BrowserGuard.kt`. كما لم تُلمس الفروع المحمية: `main`، `clean/v2.10-pre-bots`، `fix/chat-core`، `feat/model-supervisor`، و`feat/supervisor-integrated`.

## المقاطع الأربعة التي جرى استكمالها

### 1. F-007 — تصدير بيانات الاعتماد

**`android/src/android/app/src/main/java/com/openminis/app/data/repository/ProviderRepository.kt:2613-2638`**

```kotlin
            run {
                val mgr = oauthManagerFor(instance)
                mgr?.exportStoredTokensJson()?.let { tokenJson ->
                    put("oauthToken", Base64.encodeToString(tokenJson.toByteArray(), Base64.NO_WRAP))
                }
                // Gemini also stores the resolved account email + GCP project as
                // separate OAuth strings (mirrors iOS oauthEmail / oauthGcpProject);
                // carry them so the imported instance can call the API.
                if (instance.providerType == ProviderType.gemini && mgr != null) {
                    mgr.exportOAuthString("email")?.takeIf { it.isNotEmpty() }?.let {
                        put("oauthEmail", Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP))
                    }
                    mgr.exportOAuthString("gcp_project")?.takeIf { it.isNotEmpty() }?.let {
                        put("oauthGcpProject", Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP))
                    }
                }
            }
            instance.customBaseURL?.let { put("customBaseURL", it) }
            if (!instance.appendV1Suffix) put("appendV1Suffix", false)
            if (instance.useResponsesAPI) put("useResponsesAPI", true)
            instance.customUserAgent?.takeIf { it.isNotBlank() }?.let { put("customUserAgent", it) }
        }
        return obj.toString(2)
```

**`android/src/android/app/src/main/java/com/openminis/app/ui/settings/ProviderDetailScreen.kt:1041-1073`**

```kotlin
private fun exportProviderInstance(
    context: android.content.Context,
    providerRepository: ProviderRepository,
    instance: com.openminis.app.data.model.ProviderInstance,
) {
    val json = providerRepository.exportInstanceJSON(instance.id) ?: return
    val safeLabel = instance.label.ifBlank { "provider" }
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dir = java.io.File(context.cacheDir, "shared").apply { mkdirs() }
    val file = java.io.File(dir, "$safeLabel.json")
    runCatching { file.writeText(json) }.onFailure { return }

    val uri = try {
        androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
    } catch (_: Throwable) {
        return
    }

    val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        putExtra(android.content.Intent.EXTRA_SUBJECT, "$safeLabel.json")
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
```

الخلاصة: تُضمَّن رموز OAuth وبيانات Gemini الإضافية بترميز Base64 داخل JSON، ثم يُكتب الملف في cache ويُسلّم إلى Android share sheet عبر `ACTION_SEND` و`FileProvider`.

### 2. F-020 — حفظ تنزيلات data URL

**`android/src/android/app/src/main/java/com/openminis/app/browser/BrowserUseManager.kt:202-224`**

```kotlin
        fun saveBlobDownload(dataUrl: String, filename: String) {
            val comma = dataUrl.indexOf(',')
            if (comma < 0 || !dataUrl.startsWith("data:")) {
                Log.w(TAG, "blob download: malformed data URL (len=${dataUrl.length})")
                return
            }
            val header = dataUrl.substring(5, comma)
            val mime = header.substringBefore(';').ifEmpty { null }
            val bytes = try {
                if (header.endsWith(";base64")) {
                    android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
                } else {
                    java.net.URLDecoder.decode(dataUrl.substring(comma + 1), "UTF-8")
                        .toByteArray(Charsets.UTF_8)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "blob download: payload decode failed: ${t.message}")
                return
            }
            Log.i(TAG, "blob download decoded: $filename (${bytes.size} bytes, mime=$mime)")
            onBlobDownloadData?.invoke(bytes, filename, mime)
        }
```

الخلاصة: الدالة تتحقق من `data:` والفاصلة، تفك Base64 أو النص المرمّز، ثم تمرر البايتات والاسم وMIME إلى `onBlobDownloadData`؛ وتلتقط أي `Throwable` أثناء الفك.

### 3. F-002 — رابط xAI OAuth وقيمة state

**`android/src/android/app/src/main/java/com/openminis/app/auth/XAIOAuthManager.kt:201-218`**

```kotlin
    private suspend fun buildXAIAuthorizationUrl(): String {
        val (_, challenge) = generateAndSavePKCE()
        val state = generateState()
        saveOAuthString("state", state)
        val nonce = generateNonce()
        val authEndpoint = resolveAuthEndpoint()
        return "$authEndpoint?" + listOf(
            "response_type=code",
            "client_id=$clientId",
            "redirect_uri=${Uri.encode(redirectUri)}",
            "scope=${Uri.encode(scopes)}",
            "state=$state",
            "nonce=$nonce",
            "code_challenge=$challenge",
            "code_challenge_method=S256",
            "plan=generic",
            "referrer=minis",
        ).joinToString("&")
    }
```

وفي `performLogin` عند `XAIOAuthManager.kt:425-427` تُقرأ قيمة `expectedState` من التخزين بعد بناء الرابط. النتيجة: معامل `state` يُرسل دائمًا، وهو نفس القيمة التي حُفظت؛ لكن callback الحالي لا يرفض `state == null` لأن الرفض مشروط بأن يكون `state` غير فارغ.

### 4. F-010 — معالجة symlink وhardlink في استخراج rootfs

**`android/src/android/app/src/main/java/com/openminis/app/sandbox/RootfsManager.kt:517-568`**

```kotlin
            when (typeFlag) {
                '5', 'D' -> {
                    // Directory
                    outFile.mkdirs()
                }
                '2' -> {
                    // Symbolic link
                    outFile.parentFile?.mkdirs()
                    try {
                        java.nio.file.Files.createSymbolicLink(
                            outFile.toPath(),
                            java.nio.file.Paths.get(linkName)
                        )
                    } catch (_: Exception) {
                        Log.w(TAG, "Failed to create symlink: $fullName -> $linkName")
                    }
                }
                '0', '\u0000' -> {
                    // Regular file (type '0' or null/legacy)
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { output ->
                        var remaining = size
                        val buf = ByteArray(8192)
                        while (remaining > 0) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = input.read(buf, 0, toRead)
                            if (n < 0) throw java.io.EOFException("Incomplete rootfs entry: $fullName")
                            output.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    if (mode and 0b001_001_001 != 0) outFile.setExecutable(true, false)
                    val remainder = (size % 512).toInt()
                    if (remainder != 0) skipFully(input, (512 - remainder).toLong())
                    continue
                }
                '1' -> {
                    // Hard link — create a copy
                    outFile.parentFile?.mkdirs()
                    val linkTarget = File(targetDir, linkName)
                    if (linkTarget.exists()) {
                        linkTarget.copyTo(outFile, overwrite = true)
                    }
                }
```

الخلاصة: يوجد دعم صريح للـsymlink والـhardlink، لكن لا يوجد تحقق containment لـ`fullName` أو `linkName` قبل الإنشاء/النسخ. لذلك لا ينبغي أن يكسر الإصلاح روابط BusyBox الشرعية؛ يجب أن يقيّد فقط الأهداف داخل rootfs ويمنع المسارات المطلقة و`..` خارج الجذر. المصدر الحالي tar محلي مدمج في assets، لذا التوصيف العملي هو «تحصين وقائي».

## الحالة والمخاطر المعروفة

- التقدم: `43 / 3853` ملفًا.
- النطاقات الموثقة: `F-001..F-049`.
- الدفعة التالية: `batch-10`، ولم تُنفّذ في هذه المهمة.
- `F-001`: `OAuthManager.startLogin` كود خامل بلا مستدعٍ إنتاجي حاليًا.
- `F-012/F-013`: المسار حي عبر `HubActions.shell` و`ExecutionCoordinator.stopCurrentCommand(null)`.
- جميع قيم `ChatGPT_CrossCheck` ما زالت `PENDING`.

## خريطة العمل للحساب التالي

### الموجة 1

أنشئ فرعًا جديدًا `fix/audit-wave-1` من `f28aafaa2c8d8136264e479b710b3517cacc7fa0`، وابدأ بالمراجعة/الإصلاح بعد موافقة المراجع لهذه البنود:

`F-041`, `F-002`, `F-045`, `F-018`, `F-019`, `F-020`, `F-015`, `F-016`, `F-017`, `F-010`.

### الموجة 2

بعد مراجعة ChatGPT، راجع مسارات `ChatViewModel` و`ProviderRepository` والطرفية، ثم عالج `F-007` وفق قرار واضح حول تصدير الأسرار.

## سجل التغيير

هذا الملف، مع التحديثات السطرية في `ALL_FINDINGS_MASTER.md`، هو التغيير التوثيقي الوحيد في مهمة الإغلاق الحالية. لا توجد تعديلات على `COVERAGE_LEDGER.tsv` أو `AUDIT_STATUS.md` أو أي كود تشغيلي.
