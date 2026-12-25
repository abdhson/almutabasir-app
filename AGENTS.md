# قواعد مستودع ALMUTABASIR

## الهوية الرسمية
- الاسم الرسمي بالإنكليزي: **ALMUTABASIR**.
- الاسم الرسمي بالعربي: **المتبصر**.
- يُمنع ظهور `nanoMuse` أو `nanomuse` أو `NanoMuse` أو `nano-muse` أو `nano_muse` أو `نانو موس` أو `نانو موسى` أو `nanomuse.cn` أو روابط GitHub/سياسة الخصوصية القديمة في النصوص الظاهرة، موارد `strings.xml`، هوية المساعد، System Prompt، Persona، الروابط القابلة للنقر، About، الإشعارات، أو اسم Artifact.
- أسماء الحزم، مفاتيح قاعدة البيانات، والثوابت التقنية الداخلية القديمة محفوظة للتوافق فقط، ولا تُظهر للمستخدم ولا تحذف عشوائياً.

## الروابط الرسمية
- Telegram: `https://t.me/master_abdo`
- TikTok: `https://tiktok.com/@abdlsamea`
- Facebook: `https://www.facebook.com/bdalsmyhajmhmd`

## التصميم واللغة
- الثيم: `#0B1220` للخلفية، `#131E33` للبطاقات، `#D4AF37` للعناصر النشطة، `#F8FAFC` للعناوين، `#94A3B8` للوصف.
- لا تستخدم رمز العين أو شخصية التنين الكرتونية في أي شاشة جديدة؛ استخدم شعار ALMUTABASIR الذهبي.
- الواجهة عربية، مع السماح فقط بالمصطلحات التقنية العالمية مثل ALMUTABASIR وAPI وMCP وSkydive وOAuth وURL وJSON وأسماء النماذج والمزوّدين الرسمية.

## الإصدارات وArtifacts
- التعديلات والبناء على `feature/skydive-voice` فقط، ولا تلمس `main`.
- كل build يرفع `versionCode` بمقدار واحد، وتسلسل `versionName` هو `v2.0` ثم `v2.1` ثم `v2.2`.
- يجب أن يظهر `versionName` مع أول 7 أحرف من commit، مثل `v2.0 (abc1234)`، أسفل الإعدادات وفي About.
- اسم Artifact: `ALMUTABASIR-<versionName>-<short_sha>-debug-apk`.

## الملفات والقيم المحمية
- لا تعدّل `HandsEpoch.kt` أو `HandsCapsule.kt` أو منطق Barge-In أو `NetworkMonitor.sharedLLMConnectionPool`.
- حافظ على `ACTION_RESPONSE_MAX_TOKENS = 1_536` و`VOICE_ACTION_RESPONSE_MAX_TOKENS = 768`.
- حافظ على `HandsVisionImage` بقيم `720 / 50` و`576 / 42`.

## التحقق
- يجب أن يفشل حارس الهوية الآلي إذا ظهرت الهوية القديمة في موارد النصوص أو النصوص الظاهرة أو System Prompt/Persona.
- بعد الدفع، انتظر `Android` و`Test Suite` حتى `completed / success`، وافحص Gmail بحثاً عن فشل جديد.
