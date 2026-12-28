# Batch 22 — Relay address, request policy, and refusal handling

## النطاق وطريقة الفحص

قُرئت كاملةً ملفات الإنتاج التالية ضمن `android/src/android/app/src/main/`:

| الملف | النطاق المقروء |
|---|---:|
| `io/github/nanomuse/cloud/RelayAddress.kt` | 1–102 |
| `io/github/nanomuse/cloud/RelayRefusal.kt` | 1–266 |
| `io/github/nanomuse/cloud/RelayRequestPolicy.kt` | 1–56 |
| `io/github/nanomuse/cloud/AllowanceSignal.kt` | 1–93 |

تتبعت الاستدعاءات إلى `CloudSignInScreen`, `NanoMuseCloud`, `AllowanceSignal`, ومحللات أخطاء مزودي النماذج، وفُحص استخدام `retryAfterS` و`RelayRequestPolicy`. ظهر أن محللات أخطاء مزودي النماذج تستخدم `parseRetryAfterSeconds` المقيد بالحد الافتراضي، بينما بقيت معالجة الـrefusal في `AllowanceSignal` ضمن سياق العرض ولم أجد مساراً مستقلاً يثبت تجاوزاً أمنياً. لم يظهر finding جديد قابل للإثبات في الملفات المقروءة.

## ملفات سليمة مُفحصة بالكامل

`RelayAddress.kt`, `RelayRefusal.kt`, `RelayRequestPolicy.kt`, و`AllowanceSignal.kt` — تمت مراجعتها كاملةً مع caller tracing؛ لا findings مستقلة جديدة في هذا النطاق. لا تتضمن هذه الدفعة إعادة تصنيف أو تعديل معرفات سابقة.

## النتيجة

لا توجد معرفات Findings جديدة في batch-22؛ يبقى أول معرف متاح `F-086`. تظل جميع قيم `ChatGPT_CrossCheck` في السجل `PENDING`. لم تُعدّل ملفات تشغيلية أو موارد أو إعدادات.
