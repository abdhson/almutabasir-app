# Batch 19 — حدود صور Gemini وسجلات بث المزودين

## النطاق وطريقة الفحص

قُرئت بالكامل الملفات الإنتاجية `ImageBudget.kt`, `GeminiProvider.kt`, `OpenAIProvider.kt`, `AnthropicProvider.kt`, `JsonExt.kt`, `LLMProvider.kt`, `ProviderFactory.kt`, `ThinkPrefixStreamParser.kt`, و`XAIModelsApi.kt`. كما روجعت نطاقات callers ذات الصلة في `ChatViewModel.kt` و`ModelUseOffloadHandler.kt` لتحديد موضع تطبيق مخطط الصور وحدود تجاوزه. لم أعد تسجيل F-055 المتعلق بتسجيل ترويسات الاعتماد، ولم أفتح أي ملف محظور.

## F-076 — Medium — confirmed — سقف صور Gemini يحدّ الحجم المحسوب لا البايتات المرسلة

**المراجع:** `ImageBudget.kt:254-277`; `GeminiProvider.kt:366-381`; `ChatViewModel.kt:2817-2825`; `ModelUseOffloadHandler.kt:243-252,379-391`.

```kotlin
    fun planRequestBudget(
        images: List<BudgetImage>,
        maxBytes: Long = MAX_REQUEST_BYTES,
    ): RequestBudgetPlan {
        if (images.isEmpty()) {
            return RequestBudgetPlan(emptySet(), emptyMap(), 0L, 0L, 0, 0)
        }
        val dropped = HashSet<ImagePartId>()
        val droppedPaths = HashMap<ImagePartId, String?>()
        var kept = 0L
        var elided = 0L
        // Walk latest → eldest so most-recent images win the budget.
        for (img in images.asReversed()) {
            val id = ImagePartId.of(img.data)
            // Per-image cap-clamped size — same ceiling
            // `compressUnderBudget` would have produced if invoked.
            val effectiveSize = minOf(img.data.size.toLong(), MAX_PER_IMAGE_BYTES)
            if (kept + effectiveSize <= maxBytes) {
                kept += effectiveSize
            } else {
                dropped.add(id)
                droppedPaths[id] = img.linuxPath
                elided += effectiveSize
            }
        }
        if (dropped.isNotEmpty()) {
```

```kotlin
                        is AgentContentPart.ImageData -> {
                            parts.put(JSONObject().put("inlineData", JSONObject().apply {
                                put("mimeType", part.mimeType)
                                put("data", Base64.encodeToString(part.data, Base64.NO_WRAP))
                            }))
                        }
                    }
                }
            } else {
                // Legacy: plain text with optional images
                if (index == lastUserIndex && imageParts.isNotEmpty()) {
                    for (part in imageParts) {
                        val inlineData = JSONObject()
                        inlineData.put("mimeType", part.mimeType)
                        inlineData.put("data", Base64.encodeToString(part.data, Base64.NO_WRAP))
                        parts.put(JSONObject().put("inlineData", inlineData))
                    }
                }
```

**التتبع والأثر:** المخطط يقدّر `effectiveSize` بحد أقصى 5 MiB للصورة لأغراض قرار الاحتفاظ/الإسقاط؛ لا يعيد ترميز `img.data` ولا ينتج نسخة مضغوطة. في مسار الدردشة، إذا لم تسقط الخطة أي صورة، تعيد `applyRequestImageBudget` قائمة الرسائل الأصلية عند `!plan.mutated`؛ وفي Gemini تُرمّز `ImageData` و`imageParts` كما هي. وبالمثل يمرر `ModelUseOffloadHandler` `imageParts` إلى `sendMessage` مباشرةً. لذلك يمكن لصورة قديمة/مستعادة كبيرة (أو بيانات model-use) أن تكون أكبر من الحجم المحسوب، فتتجاوز طلبات Gemini السقف المقصود 25 MiB أو حد الصورة 5 MiB، وتفشل/تُرفض بعد احتساب غير صحيح. مسار ضغط ToolResult داخل Gemini منفصل ويستدعي `compressUnderBudget`؛ لا يغطي الفرعين المقتبسين.

**الشروط:** صور محفوظة/قديمة أو مدخلة عبر model-use ليست قد ضُغطت في composer؛ حجم صورة يتجاوز الحد الفعلي، أو مجموع بايتات الصور الفعلية يتجاوز ميزانية الطلب بينما الحجم المقيد المحسوب يبقيها. المرفق الجديد الذي ضغطه composer بنجاح ليس الحالة المقصودة.

## F-077 — Low — confirmed — تسجيل أجسام أحداث SSE الخام في OpenAI وAnthropic

**المراجع:** `OpenAIProvider.kt:1039-1050`; `AnthropicProvider.kt:204-217`.

```kotlin
                val event = try { JSONObject(payload) } catch (e: Exception) {
                    com.openminis.app.logging.AppLogger.warning(
                        "OpenAIProvider",
                        "[T321] SSE JSON parse failed: ${e.message} payload=${payload.take(300)}"
                    )
                    continue
                }
                android.util.Log.d("ToolChain[Provider]", "RAW SSE: $payload")
                sseEventCount++

                // T321: per-event delta-field summary. Only counts/lengths,
                // never the actual delta text — keeps log volume bounded.
```

```kotlin
            while (reader.readLine().also { line = it } != null) {
                val l = line ?: continue
                if (!l.startsWith("data: ")) continue
                val payload = l.removePrefix("data: ")
                if (payload == "[DONE]") {
                    sawTerminalSignal = true
                    break
                }

                val event = try { JSONObject(payload) } catch (_: Exception) { continue }
                android.util.Log.d("ToolChain[Provider]", "RAW SSE: $payload")
                val eventType = event.safeOptString("type", "")
```

**الأثر والشروط:** كل حدث SSE صالح يمر عبر `Log.d` مباشرةً وبلا شرط debug ظاهر، رغم أن تعليق OpenAI يقرر أن الملخصات لا تحفظ النص الفعلي. payload قد يحمل نص الرد، reasoning أو وسيطات الأدوات. إذا جُمعت سجلات الجهاز أو اطلع عليها شخص لديه وصول محلي/تشخيصي، يمكن كشف محتوى محادثة؛ هذه نتيجة منفصلة عن F-055 الذي يخص ترويسات اعتماد API.

## ملفات سليمة مُفحصة بالكامل

`JsonExt.kt`, `LLMProvider.kt`, `ProviderFactory.kt`, `ThinkPrefixStreamParser.kt`, و`XAIModelsApi.kt` — تمت قراءتها كاملة ولم يظهر فيها finding مستقل جديد ضمن النطاق.

## الخلاصة

النتائج الجديدة F-076 وF-077، وكلتاهما `ChatGPT_CrossCheck = PENDING`. لم يُعد تسجيل F-055، ولم تُعدّل ملفات تشغيلية أو قواعد بيانات، ولم تُشغّل اختبارات أو بناء أو GitHub Actions.
