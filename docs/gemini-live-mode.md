# تقرير تسليم Gemini Live — PR #21

**تاريخ التحقق:** 31 ديسمبر 2026
**الفرع:** `feat/gemini-live-mode`
**SHA الشفرة التي اجتازت Android:** `97db1d1bdca099c409feb83de82381464c411b4e`
**الحالة:** Android وTest Suite ناجحان. PR #21 مفتوح ولم يُدمج.

## الخلاصة

أُضيف اتصال Gemini Live المباشر عبر Bidi WebSocket، وتحميل ديناميكي للنماذج، وفحص اتصال وتشخيص منقح، وحفظ غير حاجب للمفتاح، وإدارة لدورة الصوت والتقاط الشاشة. أُصلحت أيضاً مشكلة جمع صور المحاكي، ثم تحققت بصرياً من صور الترحيب والمنتقي وحالتي التشخيص.

بقي فحصا Commits وLabels غير ناجحين. فحص Commits يطلب ترويسة DCO في تاريخ الفرع؛ لم أضف `Signed-off-by` نيابةً عن المستخدم ولم أعد كتابة التاريخ. أما Labels فانتهى بـ`startup_failure`.

## أسباب العلل التي عولجت

- **فشل الاتصال:** كان بناء WebSocket يغيّر مخطط `HttpUrl` إلى `wss`. OkHttp 4.12 لا يقبل إلا `http` و`https` في هذا الموضع، فيرمي `IllegalArgumentException`. يستخدم التنفيذ عنوان HTTPS عند تمريره إلى `newWebSocket` ليُجري OkHttp ترقية WebSocket.
- **انقطاع الإعداد أو غياب الرد:** يتطلب Bidi إرسال `responseModalities: ["AUDIO"]`، حتى في وضع النص؛ وفي هذه الحالة تُقرأ الاستجابة من `outputTranscription`. كما ينتظر العميل `setupComplete` قبل بدء مدخلات الصوت أو الشاشة. عولجت كذلك أحرف `thinkingLevel` الكبيرة وسلوك `NON_BLOCKING` للأدوات في مستويات التفكير الأعلى.
- **عدم ظهور النماذج أو اختيار نموذج غير متوافق:** استُبدل الاعتماد على اختيار ثابت بجلب صفحات `/v1beta/models` حتى حد 10 صفحات، ثم فرز نماذج Bidi والتفريغ الصوتي وREST وLive Interactions في أقسام منفصلة. لا يُعرض REST أو Transcribe كخيار Bidi.
- **التوقف أثناء حفظ المفتاح أو الفحص:** نُقلت عمليات Keystore والتخزين والشبكة وتحليل النتائج إلى مسارات IO غير حاجبة، مع حالة انتظار للحفظ والمسح والجلب. لا يُعاد التخزين عند كل حرف.
- **اللقطات الناقصة أو المضللة:** كان Workflow يسحب الملفات بمجرد ظهور لقطة `04`، قبل انتهاء الاختبار الآخر؛ ثم كان يتخطى السحب الأخير إذا وجد PNG واحدة. أضيفت علامة إتمام من مجموعة الاختبارات وأصبح السحب قبل إزالة بيانات التطبيق. كذلك كانت صورة `decorView` وحدها تستبعد نافذة `ModalBottomSheet`؛ تستخدم لقطة الشاشة الكاملة للمنتقي فقط، والتقاط `decorView` للشاشات العادية. أضيفت تأكيدات مرئية لحالتي المفتاح الجاهز والخطأ.

## الملفات المعدلة

- **البروتوكول والجلب والحالة:** `LiveProtocol.kt`، `LiveSession.kt`، `LiveConnectionTester.kt`، `LiveDiagnostics.kt`، `LiveModelCatalog.kt`، `LiveSettingsStore.kt`، `LiveController.kt`.
- **الصوت والشاشة والصلاحيات:** `LiveScreenCapture.kt`، `LiveForegroundService.kt`، `LiveAccessibilityAdapter.kt`، `AndroidManifest.xml`.
- **الواجهة والتموضع:** `LiveToggle.kt`، `ChatScreen.kt`، `MainActivity.kt`، `NmHomeChrome.kt`، `NanoMuseHome.kt`.
- **الاختبارات:** `LiveConnectionTesterTest.kt`، `LiveDiagnosticsTest.kt`، `LiveModelCatalogTest.kt`، `LiveProtocolTest.kt`، `LiveRtlAlignmentTest.kt`، `LiveVisualArtifactsTest.kt`، `ToolStepBubbleTest.kt`، `AccessibilityServiceDiagnosticsTest.kt`.
- **البناء والتوثيق:** `.github/workflows/android.yml`، `docs/gemini-live-mode.md`.

## نتائج GitHub Actions

| الفحص | النتيجة | التفاصيل |
|---|---|---|
| [Android — تشغيل 52997048091](https://github.com/abdhson/almutabasir-app/actions/runs/52997048091) | **نجح** | `compileDebugKotlin`، اختبارات الوحدة، تجميع AndroidTest، اختبارا المحاكي، فحص PRoot وبيانات APK، و`assembleDebug`. |
| [Test Suite — تشغيل 52997048087](https://github.com/abdhson/almutabasir-app/actions/runs/52997048087) | **نجح** | نجحت وظائف الاختبارات متعددة المنصات وRelay. |
| [Commits — تشغيل 52997048114](https://github.com/abdhson/almutabasir-app/actions/runs/52997048114) | **فشل** | فشل `Signed-off-by on every commit` لغياب ترويسات DCO في تاريخ الفرع. لم أوقّع نيابةً عن المستخدم. |
| [Labels — تشغيل 52997044317](https://github.com/abdhson/almutabasir-app/actions/runs/52997044317) | `startup_failure` | تعذر بدء Action الخاص بالوسوم. |

أحصى تشغيل Android النهائي 2,789 اختبار وحدة ناجحاً، وصفر إخفاقات، واختباراً واحداً متخطى. اجتاز اختبارا Android المرئيان على محاكي x86_64. لم تُدمج PR #21.

## APK واللقطات

رفع تشغيل Android النهائي Artifactين غير منتهيي الصلاحية:

- **APK arm64-v8a:** [`ALMUTABASIR-v2.11-73-5decf7f-debug-apk`](https://github.com/abdhson/almutabasir-app/actions/runs/52997048091/artifacts/18342594750). الحجم بعد التنزيل 75,650,871 بايت. تحقق Workflow من بيانات الإصدار ووجود مكتبات PRoot الثلاث. بصمة SHA-256: `144fe1a17bd9441feb477734471c2b561f403b66f8910e19e991a8427ae5457b`.
- **صور المحاكي:** [`gemini-live-visual-artifacts-5decf7fc9a8216c12c9622abba7efa387b6166fb`](https://github.com/abdhson/almutabasir-app/actions/runs/52997048091/artifacts/18343772686). يحتوي تسع صور PNG بدقة 1080×1920.

راجعت الصور بعد تنزيلها. تتضمن اللقطات الترحيب بلا عناصر Live، والزر في الرئيسية RTL، واللوحة، والمنتقي المفتوح، وخيارات الأوضاع والتفكير، وحالة المفتاح الجاهز و403، وعناصر الجلسة النشطة. اختلفت لقطتا الجاهز والخطأ بصرياً بعد تأكيد نص الحالة في الاختبار.

| ملف اللقطة | ما تحققت منه |
|---|---|
| `01-onboarding-login.png` | شاشة الترحيب الفعلية؛ لا يظهر زر أو تراكب Live. تبقى البطاقة الثالثة محجوبة جزئياً بأزرار الدخول الثابتة القائمة. |
| `02-main-chat-rtl.png` | شاشة المحادثة الفعلية؛ زر Live على الطرف الأيمن وتحت شريط الحالة. |
| `03-live-panel-key-permissions.png` | إعداد المفتاح المستقل وحالة المفتاح والصلاحيات. |
| `03c-live-model-picker-open.png` | نافذة المنتقي المنبثقة ظاهرة، مع نموذج Bidi المختار وحدود السياق وأقسام النماذج. |
| `03d-live-mode-thinking-contrast.png` و`03b-live-panel-modes-settings.png` | تباين الاختيارات وحدود الإعدادات والوضع والتفكير والمهلة. |
| `03e-live-diagnostics-ready.png` و`03f-live-diagnostics-error.png` | حالة «صالح ومرتبط» وحالة «غير صالح (401/403)» ظاهرتان ومختلفتان. |
| `04-live-active-controls.png` | لقطة لمكوّن Compose النشط مع التحكم بالكتم والإيقاف؛ لا تختبر نافذة التحكم العائمة على هاتف فعلي. |

## ما بقي لاختبار هاتف حقيقي

لم يُختبر التطبيق على هاتف فعلي، ولم يُستخدم مفتاح Gemini حقيقي لإجراء اتصال بالشبكة. يلزم اختبار موافقة MediaProjection الجديدة لكل جلسة، وبدء الخدمة الأمامية على Android 14+، وإيقاف الجلسة عند قفل الشاشة والخمول، والتقاط الشاشة والصوت، وتراكب عناصر التحكم وإيماءات Accessibility على جهاز فعلي. يختبر المحاكي واجهة الفحص والنماذج عبر بيانات اصطناعية، ولا يثبت نجاح اتصال Google الفعلي.

## حدود النطاق وحالة المستودع

اقتصر العمل على `feat/gemini-live-mode`. لم أعدّل `main` أو أدمج PR #21 أو أغيّر رؤية المستودع. لم أتصل بـVPS ولم ألمس Relay أو Caddy أو SQLite أو `.env` أو النسخ الاحتياطي أو Google Cloud أو OAuth الخاص بـDrive أو وضع REST/Relay القائم. لم تُسجّل مفاتيح API أو أجزاء منها في المصدر أو Logcat أو Git أو التشخيص الظاهر.

- الفرع: [feat/gemini-live-mode](https://github.com/abdhson/almutabasir-app/tree/feat/gemini-live-mode)
- PR #21: [مفتوح ولم يُدمج](https://github.com/abdhson/almutabasir-app/pull/21)
- SHA الذي اجتاز Android: `97db1d1bdca099c409feb83de82381464c411b4e`
