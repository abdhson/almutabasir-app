# Batch 11 — واجهات كتالوج النماذج والشبكة

## النطاق وطريقة الفحص

قُرئت الملفات التسعة التالية كاملةً سطرًا بسطر: `ModelsDevApi.kt` (514 سطرًا)، `ModelReleaseIndex.kt` (183)، `ProviderModelsCache.kt` (64)، `AnthropicModelsApi.kt` (223)، `AnthropicModelsCache.kt` (57)، `AntigravityModelsApi.kt` (124)، `GeminiModelsApi.kt` (104)، `OpenAIModelsApi.kt` (259)، و`OpenRouterModelsApi.kt` (123). تتبعت الاستدعاءات الإنتاجية في `ProviderRepository.refreshModels`، وتهيئة `ModelsDevApi` في `MinisApp`، واستخدام `ModelReleaseIndex` في ترتيب قوائم النماذج. تحققت من عدم وجود مستدعٍ لـ`ModelReleaseIndex.invalidate()` في شجرة Kotlin الإنتاجية. لم أعد فتح أي ملف محظور ولم أجرِ تعديلات تشغيلية.

## ملفات سليمة مُفحصة بالكامل

- `ProviderModelsCache.kt`: مفتاح الملف SHA-256، وليس الاعتماد الخام؛ المجلد ضمن `cacheDir`، والأخطاء في فك الترميز والقراءة والكتابة تُعامل كفشل cache غير قاتل، مع TTL محدود.
- `AnthropicModelsCache.kt`: يخزن قائمة النماذج لا الاعتماد، ويستخدم SHA-256 للاسم و`cacheDir` وTTL سبعة أيام.
- `AntigravityModelsApi.kt`: يتحقق من رمز HTTP قبل التحليل، يبطل cache عند 401/403، ولا يُظهر البحث عن مستدعٍ حالي مستهلكًا إنتاجيًا لهذه الواجهة؛ الملف موصوف كهيكل تمهيدي.
- `GeminiModelsApi.kt`: مسارات API key وOAuth وCloud Code Assist موثقة، وتعود بقائمة محلية عند إخفاق التحليل أو 403 لـOAuth؛ يتعامل مستدعٍ `ProviderRepository.refreshModels` مع الاستثناءات ويحافظ على مسار fallback.
- `OpenAIModelsApi.kt`: جلب Codex الحي يعيد `CancellationException`، ويستخدم `Response.use`؛ مسارات `/models` تُستهلك من `ProviderRepository` مع احتفاظه بالمدخلات الحالية إذا لم تُرجع API نماذج.
- `OpenRouterModelsApi.kt`: يعتمد اعتماد Bearer ويجزّئ cache بمفتاح hash، ويطبّع الوسائط قبل الإرجاع؛ لم يظهر عيب مستقل مؤكّد في نطاق الملف.

## F-055 — Medium — confirmed — سجل debug في Anthropic يطبع ترويسات الطلب بما فيها الاعتماد

**الملف والسطور:** `AnthropicModelsApi.kt:82-95`.

**المقتطف الحرفي:**

```kotlin
            if (isOAuth) {
                // OAuth: Bearer token + required beta header (mirrors iOS fetchModels(oauthToken:))
                requestBuilder.header("Authorization", "Bearer $apiKey")
                requestBuilder.header("anthropic-beta", "oauth-2025-04-20")
            } else if (candidate != null) {
                // Custom endpoint: Bearer auth
                requestBuilder.header("Authorization", "Bearer $apiKey")
            } else {
                // Standard Anthropic API key
                requestBuilder.header("x-api-key", apiKey)
            }

            val request = requestBuilder.build()
            android.util.Log.d("AnthropicModels", "Fetching models (level=$idx): ${request.url} isOAuth=$isOAuth headers=${request.headers}")
```

**سلسلة المستدعين والأثر:** `ProviderRepository.refreshModels` (فرع `ProviderType.anthropic`) → `AnthropicModelsApi.fetchModels`، ويصل الاعتماد إما كـOAuth Bearer أو API key. يمرر السطر 95 كائن `Headers` كاملًا إلى سجل Android `Log.d`؛ وبذلك يطبع `Authorization` أو `x-api-key` صراحةً عند جلب القائمة. ظهور الاعتماد في logcat يزيد فرص التقاطه من سجلات تشخيصية/ADB أو أدوات جمع السجلات، خلافًا لبقية مزودي النماذج التي لا تسجل ترويسات الطلب في الملفات المفحوصة هنا. تحقق العيب مؤكد من تركيب الرأس وتمريره كاملًا إلى logger.

## F-056 — Low — confirmed — فهرس ترتيب الإصدارات يحتفظ بلقطة الكتالوج الأولى ولا يُبطل بعد تحديثها

**الملف والسطور:** `ModelReleaseIndex.kt:65-85`؛ التحديث الخلفي للكتالوج في `ModelsDevApi.kt:291-300`.

**المقتطف الحرفي:**

```kotlin
    @Synchronized
    private fun ensureIndex() {
        if (built) return
        val full = HashMap<String, Entry>()
        val tail = HashMap<String, Entry>()
        for (provider in ModelsDevApi.registrySnapshot().values) {
            for ((rawId, m) in provider.models) {
                val day = parseReleaseDay(m.releaseDate) ?: continue
                val e = Entry(day, m.outputCost, m.contextWindow)
                val id = rawId.lowercase()
                full[id]?.let { if (it.day >= day) return@let else full[id] = e } ?: run { full[id] = e }
                val t = id.substringAfterLast('/')
                tail[t]?.let { if (it.day >= day) return@let else tail[t] = e } ?: run { tail[t] = e }
            }
        }
        byFullId = full
        byTail = tail
        built = true
```

**سلسلة المستدعين والأثر:** `ProviderRepository.entriesFor` و`visibleEntries` و`allVisibleEntries` ترتب القوائم عبر `releaseRankOrder` → `ModelReleaseIndex.rank` → `ensureIndex`. عند بناء الفهرس، قد يعيد `ModelsDevApi.registrySnapshot()` نسخة الكتالوج المخبأة أو المضمّنة ويبدأ تحديثًا خلفيًا. يبدّل `ModelsDevApi.refreshFromNetwork` الكتالوج الداخلي بعد نجاح الجلب، لكن البحث في جميع مصادر Kotlin الإنتاجية لم يجد استدعاءً لـ`ModelReleaseIndex.invalidate()`؛ ويوقف `built` أي إعادة بناء لاحقة. لذلك تظل ترتيب النتائج مبنيًا على اللقطة الأقدم طوال عمر العملية، حتى بعد تحديث الكتالوج. الأثر يقتصر على الترتيب/حداثة بيانات الرتبة، لا على السماح باستدعاء نموذج غير متاح؛ لذا الخطورة Low.

## النتيجة

النتائج الجديدة: F-055..F-056. جميع قيم `ChatGPT_CrossCheck = PENDING`. اكتمل فحص الملفات التسعة المذكورة في النطاق، مع تتبع callers؛ لم تُعدّل ملفات تشغيلية ولم تُشغّل GitHub Actions.
