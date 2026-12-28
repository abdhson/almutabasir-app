# Batch 13 — الإشعارات والتنبيهات المجدولة

## النطاق وطريقة الفحص

قُرئت الملفات الستة التالية كاملةً: `BackgroundTaskNotifier.kt` (190 سطرًا)، `ConfigConfirmNotifier.kt` (135)، `AlarmOffloadManager.kt` (336)، `AlarmReceiver.kt` (93)، `ScheduledNotificationReceiver.kt` (109)، و`ScheduledNotificationStore.kt` (85). تتبعت إعدادها ومستخدميها في `MinisApp.kt`، ومسار الإشعارات المؤجلة في `NotificationOffloadHandler.kt`، وتسجيل المستقبلات. قُرئت الأسطر 265–294 فقط من `NotificationOffloadHandler.kt` لتحديد بناء `PendingIntent`؛ سيُستكمل التدقيق الكامل لهذا الملف في دفعة offload التالية.

## ملفات سليمة مُفحصة بالكامل

- `BackgroundTaskNotifier.kt`: لا finding جديد؛ تهيئة القناة والإشعار متسقة مع الاستدعاءات التي فُحصت.
- `ConfigConfirmNotifier.kt`: لا finding جديد؛ أنماط الإشعار والتحديث والإلغاء متوافقة مع `ConfigConfirmationGate`.
- `AlarmOffloadManager.kt`: لا finding جديد ضمن التنفيذ المفحوص؛ مسار `AlarmOffloadHandler` الحالي لا يستخدم جدولة المدير القديمة.
- `AlarmReceiver.kt`: لا finding مستقل جديد؛ استدعاءات التنظيف لا تغيّر نتيجة الجدولة المحددة أدناه.
- `ScheduledNotificationReceiver.kt`: لا finding مستقل جديد؛ يستقبل extras التي أُنشئت في caller.
- `ScheduledNotificationStore.kt`: لا finding مستقل؛ يحتفظ بالسجلات المعلقة، ما يكشف أثر اصطدام معرّفات `PendingIntent`.

## F-058 — Low — confirmed — تصادم requestCode يسمح باستبدال تنبيه مجدول آخر

**الموقع:** `NotificationOffloadHandler.kt:265-294`؛ المستقبل المتأثر `ScheduledNotificationReceiver.kt`.

**المقتطف الحرفي (30 سطرًا):**

```kotlin
        val id = args.get("id") ?: UUID.randomUUID().toString()
        val requestCode = id.hashCode() and 0x7FFFFFFF

        val intent = Intent(context, ScheduledNotificationReceiver::class.java).apply {
            putExtra(ScheduledNotificationReceiver.EXTRA_ID, id)
            putExtra(ScheduledNotificationReceiver.EXTRA_TITLE, title)
            putExtra(ScheduledNotificationReceiver.EXTRA_BODY, body)
        }
        val pi = PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
        } catch (e: SecurityException) {
            val errBody = JSONObject().put("error", "exact_alarm_denied")
                .put("message", "Exact alarms blocked. On Android 14+ grant 'Alarms & reminders' in Settings; on Xiaomi/Huawei/Oppo/OnePlus/Vivo also enable autostart and disable battery optimization. Underlying: ${e.message}")
                .toString()
            return NativeOffloadResult(77, OffloadOutput.formatBody(errBody, args) + "\n")
        }

        val entry = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("body", body)
            .put("trigger_at_ms", triggerAtMs)
            .put("trigger_at", formatIso(triggerAtMs))
            .put("request_code", requestCode)
        store.add(entry)
```

**السلسلة والأثر:** يشتق `requestCode` من 31 بت فقط من `String.hashCode()`؛ يمكن لمعرّفين مختلفين أن يتصادما، مثلاً `
Aa` و`BB` لهما hash يساوي 2112، وهو requestCode نفسه بعد القناع. `PendingIntent` يطابق على خصائص intent ومكوّنه وrequestCode لا على extras؛ لذلك يعيد `FLAG_UPDATE_CURRENT` الرمز نفسه ويستبدل بياناته، ثم يحل موعد AlarmManager الجديد محل القديم. في المقابل يحفظ `ScheduledNotificationStore` سجلين بمعرّفين مختلفين، فيمكن أن يبقى أحدهما ظاهراً كمعلق من دون تنفيذه. يتطلب الأثر تمرير معرّفات مصطدمة إلى أمر `schedule`؛ كل من Hash التصادمي واستبدال المنبه مؤكدان، والأثر محصور في فقد/استبدال جدولة مستخدم، لذا صُنّف Low.

## النتيجة

النتائج الجديدة: F-058. `ChatGPT_CrossCheck = PENDING`. اكتملت المراجعة السطرية للملفات الستة أعلاه؛ لم تُعد مراجعة `NotificationOffloadHandler.kt` كاملةً بعد. لم تُجرَ تعديلات تشغيلية ولم تُشغّل GitHub Actions.
