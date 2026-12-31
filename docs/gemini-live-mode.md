# تقرير تنفيذ «جيمني لايف» والتحقق منه

**تاريخ التحقق:** 31 ديسمبر 2026<br>
**الفرع:** `feat/gemini-live-mode`<br>
**آخر commit للشفرة التي اجتازت Android:** `c9590f46`
**الحالة:** فحوص Android وTest Suite نجحت. PR #21 مفتوح ولم يُدمج.

## نطاق العمل

نُفّذ العمل على `feat/gemini-live-mode` فقط. لم يتغير `main`، ولم يُدمج PR #21. لم يتم الاتصال بـVPS، ولم تُعدّل إعدادات Relay أو Caddy أو النسخ الاحتياطي أو Google Cloud أو OAuth في Drive أو مسارات REST/Relay.

لا توجد مفاتيح API أو أسرار في المصدر أو السجلات أو هذا التقرير. يُستخدم مفتاح Gemini Live منفصل ويُخزّن محلياً مشفراً. لا تُحفظ إطارات الشاشة الملتقطة بعد الجلسة.

## البروتوكول ودورة الجلسة

يتصل التطبيق مباشرةً عبر WebSocket بنقطة `BidiGenerateContent`. يرسل رسالة `setup` للنموذج `models/gemini-live-1`، وينتظر `setupComplete` قبل تفعيل الجلسة. تُعاد نتائج استدعاءات الأدوات بصيغة `toolResponse` مع معرّف الاستدعاء واسمه.

تُرسل صور الشاشة بصيغة JPEG وBase64 inline، بحد أقصى إطار واحد في الثانية، عند تغير الشاشة أو بعد إجراء. يُرسل إدخال الميكروفون PCM أحادي القناة، 16 kHz و16-bit، بصيغة Base64 inline فقط. يخرج الصوت عبر `AudioTrack` بمعدل 24 kHz.

تُعرّف الأدوات بسلوك `BLOCKING` على مستوى `MINIMAL` و`NON_BLOCKING` للمستويات الأخرى. يقتصر إعداد التفكير على `thinkingLevel` ولا يرسل `thinking_budget`. يظهر تأكيد قبل الإجراءات الحساسة، ويعالج التطبيق إلغاء استدعاءات الأدوات.

يوقف التطبيق الجلسة عند `GoAway` أو خمول 120 ثانية أو `ACTION_SCREEN_OFF` أو أمر الإيقاف. ويحرر عند الإيقاف موارد `AudioRecord` و`AudioTrack` و`MediaProjection` وWebSocket.

## الواجهة

يظهر زر «جيمني لايف» في شاشة المحادثة الرئيسية بعد الدخول فقط. لا يظهر في الترحيب أو الدخول. تحقّق اختبار Compose من موضعه على الطرف الأيمن الفعلي في RTL، ومن احترامه لحافة شريط الحالة.

تضم اللوحة مفتاح Gemini Live مستقلاً مع الحفظ والمسح والإظهار والإخفاء وحالة التخزين. تعرض أذونات إمكانية الوصول والتراكب والميكروفون والتقاط الشاشة. يتيح الوضع «صوت + شاشة» أو «نص + شاشة فقط»، ويبدأ الإعداد على «اسألني أولاً» للإجراءات الحساسة. تشمل اللوحة النموذج ومستوى التفكير ومهلة الخمول.

يوضح الزر الرئيسي «بدء جيمني لايف» ما يلزم قبل البدء، ويبقى معطلاً عند نقص المتطلبات. يتحول إلى «إيقاف» أثناء الجلسة. تحتوي واجهة النشاط على كتم الميكروفون وإيقاف فوري. وتعرض اللوحة حدود الاستخدام المجاني: 5 جلسات متزامنة، 5 RPM، 65,000 TPM، و20 RPD، مع تنبيه احتمال استخدام Google بيانات الخطة المجانية لتحسين الخدمة.

## الملفات الرئيسية

- `android/src/android/app/src/main/java/com/openminis/app/live/LiveProtocol.kt`: إنشاء رسائل البروتوكول، تعريف الأدوات، استجابات الأدوات، وإشارات الإلغاء و`GoAway`.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveSession.kt`: WebSocket، الصوت، معالجة رسائل الخادم، مهلة الخمول وتنظيف الموارد.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveScreenCapture.kt`: إذن MediaProjection والتقاط الشاشة وإرسال JPEG مع منع التكرار وحد الإطارات.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveAccessibilityAdapter.kt`: ربط الأدوات بخدمة إمكانية الوصول وتأكيد الإجراءات الحساسة.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveController.kt`: شروط البدء، التخزين المشفر، الأذونات وتنفيذ الأدوات.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveForegroundService.kt`: الخدمة الأمامية وإشعار الجلسة والتحكم العائم.
- `android/src/android/app/src/main/java/com/openminis/app/live/LiveToggle.kt`: لوحة الإعدادات والتأكيدات العربية.
- `android/src/android/app/src/main/java/com/openminis/app/ui/chat/ChatScreen.kt` و`android/src/android/app/src/main/java/com/openminis/app/MainActivity.kt`: زر المحادثة الرئيسية وتموضع عناصر التحكم في RTL.
- `android/src/android/app/src/androidTest/java/com/openminis/app/live/LiveVisualArtifactsTest.kt`: لقطات Compose في RTL والوضع الداكن والتحقق من موضع زر Live.
- `android/src/android/app/src/test/java/com/openminis/app/live/LiveProtocolTest.kt`: اختبارات JVM للبروتوكول والأدوات والتأكيد والإلغاء والخمول.

## نتائج GitHub Actions

| الفحص | النتيجة | التفاصيل |
|---|---|---|
| Android — [التشغيل 52957555547](https://github.com/abdhson/almutabasir-app/actions/runs/52957555547) | **نجح** | نجح `compileDebugKotlin` وتجميع AndroidTest واختبار لقطات Live على محاكي x86_64 و`assembleDebug` لـarm64-v8a. |
| Test Suite — [التشغيل 52957555456](https://github.com/abdhson/almutabasir-app/actions/runs/52957555456) | **نجح** | نجحت وظائف الاختبارات متعددة المنصات وRelay. |
| Commits / DCO — [التشغيل 52957555460](https://github.com/abdhson/almutabasir-app/actions/runs/52957555460) | **فشل** | فشل فحص `Signed-off-by on every commit` بسبب ترويسات DCO المفقودة في تاريخ الفرع. لم أوقّع نيابةً عن المستخدم ولم أعد كتابة التاريخ. |
| Labels — [التشغيل 52957552456](https://github.com/abdhson/almutabasir-app/actions/runs/52957552456) | `startup_failure` | فشل بدء Action الخاص بالوسوم، وليس اختبار Android. |

اجتاز Android وTest Suite على `c9590f46`. فشل اختبار اللقطات في محاولتين وسيطتين أثناء ضبط لغة الاختبار وسياق مالك نتائج Activity؛ عولجتا قبل التشغيل الناجح. لا يدّعي هذا التقرير نجاح DCO.

## Artifacts واللقطات

رفع تشغيل Android الناجح Artifactين غير منتهيي الصلاحية:

- APK: `ALMUTABASIR-v2.11-73-91b6ee0-debug-apk`، حجمه 70,523,696 بايت.
- صور الواجهة: `gemini-live-visual-artifacts-91b6ee0bc1c038db368dbd54ef5cf058d202a809`، ويحتوي خمس لقطات PNG.

توجد الـArtifacts في [صفحة تشغيل Android الناجح](https://github.com/abdhson/almutabasir-app/actions/runs/52957555547). اكتمل تنزيل اللقطات محلياً ومراجعتها. أما تنزيل APK محلياً فانقطع قبل اكتماله؛ لذلك لا أرفق نسخة محلية غير صالحة، ويُستخدم Artifact المرفوع من صفحة التشغيل.

| اللقطة | المراجعة |
|---|---|
| `01-onboarding-login.png` | عربية وداكنة، ولا يظهر فيها زر Live. البطاقة الثالثة محجوبة جزئياً بأزرار الدخول الثابتة. لم تتغير ملفات onboarding أو Insets في هذا الفرع، لذلك تُرك هذا القص القائم دون تعديل. |
| `02-main-chat-rtl.png` | شاشة `ChatScreen` الرئيسية الفعلية؛ زر Live على الطرف الأيمن وتحت شريط الحالة. |
| `03-live-panel-key-permissions.png` | مفتاح Live المستقل وحالة المفتاح والأذونات بالعربية. |
| `03b-live-panel-modes-settings.png` | الوضعان وخيار «اسألني أولاً» والنموذج والتفكير والمهلة وحدود المجاني. |
| `04-live-active-controls.png` | واجهة حالة النشاط مع كتم الميكروفون والإيقاف. هذه لقطة لمكوّن Compose، وليست اختباراً للنافذة العائمة على جهاز فعلي. |

يحقق اختبار الترحيب عزل Live عن شاشة الدخول، لكن عبارة «شاشة الترحيب يجب أن تعود نظيفة 100%» لا تنطبق بصرياً على البطاقة المقصوصة في التخطيط السابق. لم أغيّرها لأن ملفات التخطيط وInsets الخاصة بها خارج تغييرات الفرع. أما معيار «زر رئيسي واضح: بدء جيمني لايف» فيظهر في اللوحة، ويُعطّل مع شرح عربي عند غياب المفتاح أو الأذونات.

## ما بقي على هاتف حقيقي

لم يُبنَ APK أو يُختبر على هاتف حقيقي. لا يتضمن AndroidTest اتصالاً فعلياً بمفتاح Gemini أو جلسة WebSocket إلى Google. يلزم اختبار جهاز فعلي للتحقق من سلوك MediaProjection وتراكب الخدمة وإحداثيات إيماءات Accessibility وتوجيه AudioTrack وإيقاف الجلسة عند قفل الشاشة أو الخمول، ثم اختبار اتصال Gemini بمفتاح يقدمه المستخدم.

## روابط المشروع

- الفرع: [feat/gemini-live-mode](https://github.com/abdhson/almutabasir-app/tree/feat/gemini-live-mode)
- PR #21: [مفتوح ولم يُدمج](https://github.com/abdhson/almutabasir-app/pull/21)
- لم يُعدّل `main` ولم يُغيّر مستوى رؤية المستودع.
