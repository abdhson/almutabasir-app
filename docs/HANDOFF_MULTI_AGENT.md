# تسليم عمل Multi-Agent

## حالة Git عند التسليم

- الفرع الجاري: `feature/multi-agent`.
- رأس الفرع قبل إضافة ملف التسليم: `a5fa5688942086bd909de7cc8936a7addaf92826` (`ci(android): run on multi-agent and deduplicate PR builds`). كان العمل المحلي نظيفاً ومتزامناً مع `origin/feature/multi-agent` قبل إضافة هذا الملف.
- رأس `origin/feature/e2e-maestro`: `922554ee3d6ed65f471102ec890c7af2d8914b5d`.
- لا يوجد فرع بعيد `wip/terminal-handoff` وقت الفحص، ولم تكن هناك تعديلات تطبيقية محلية غير مكتملة تستدعي إنشاءه.
- هذا الملف هو التغيير الوحيد المضاف للتسليم؛ سيُحفظ على `feature/multi-agent` بعملية commit واحدة مع `Signed-off-by`. لم يُشغّل CI بعد ذلك بناءً على طلب عدم الانتظار.
- لم يتم تبديل الفرع أو تعديل `main`.

## الحالة السابقة المثبتة في سياق المهمة

- سُجل دمج `fix/multi-agent-reliability` ضمن تاريخ `feature/multi-agent`.
- نتيجة Android CI السابقة المشار إليها: نجاح `:app:testDebugUnitTest` بالكامل، **2,569 اختباراً ناجحاً و0 فشل** على `a5fa5688`.
- Maestro `#51783021661`: وفق ملخص التشغيل المقدم، نجح pre-flight وكانت الطلبات الـ13 إلى `/chat/completions` بحالة HTTP 200؛ نجح اختبار `@captain` وحفظ الجلسة و`INTERRUPTED` مع زر إعادة المحاولة، وكان `logcat` خالياً من Crash/ANR/OOM/403/Cloudflare 1010.
- Maestro `#51791034400`: فشل عند `app-setup` بسبب `Device server died … UNAVAILABLE` أثناء `takeScreenshot`؛ لم تُكرر الجولة.

## ما أُنجز في الطرفية في هذه الجلسة

- تحقق `/models` على NaraRouter وأعاد HTTP 200، مع 52 نموذجاً ظاهراً؛ من النماذج المجانية التي انتهت أسماؤها بـ`free`: `glm-5.3-flash-free` و`gpt-6-luna-free` و`mistral-medium-free`.
- لم تُرسل أي طلبات `/chat/completions` لهذه المهمة، ولم تبدأ اختبارات `@all` أو `unified-chat` أو `INTERRUPTED` → retry.
- محاولة `./gradlew :app:testDebugUnitTest --no-daemon` لم تبدأ الاختبارات؛ توقفت أثناء تهيئة المشروع لغياب Android SDK (`SDK location not found`). لم يُستخدم محاكي أو Maestro.
- لم يُجرَ أي تعديل في كود التطبيق، ولم يُنشأ سكربت اختبار حي.

## المهام المتبقية — الطرفية فقط، بلا محاكي أو Maestro

1. **اختبار حي على المسارات الفعلية:** تشغيل `TeamOrchestrator` و`LlmAgentInvoker` مع DAO/مستودع in-memory أو SQLite واتصال حقيقي إلى `https://router.bynara.id/v1`، باستخدام `User-Agent: ALMUTABASIR/CI-test` و`mistral-medium-free` أو نموذج مجاني آخر مثبت في الكتالوج:
   - `@all` بخمسة أعضاء والتحقق من الردود المحفوظة والعلامات `ROOM_ALL_CAPTAIN_OK`, `ROOM_ALL_RESEARCHER_OK`, `ROOM_ALL_CODER_OK`, `ROOM_ALL_CRITIC_OK`, `ROOM_ALL_WRITER_OK`.
   - تدفق `unified-chat`: `@captain` مع `CAPTAIN-ONLY-OK` ثم `@coder` مع `CHANNEL=WhatsApp` والتحقق من التوجيه والحفظ والرد.
   - مقاطعة الطلب `INTERRUPT_MARKER_20261225` حتى `INTERRUPTED`، إبقاء الرسائل السابقة، ثم إعادة المحاولة الفعلية عبر `restart_of` والتحقق من انتقال الطلب والقيود وظهور `INTERRUPT_RETRY_FINAL_20261225`.
2. **إصلاح auto-scroll وإضافة اختبار JUnit:** في `android/src/android/app/src/main/java/com/openminis/app/multiagent/ui/AgentTeamRoomScreen.kt:98-103` يجب قياس القرب من نهاية القائمة اعتماداً على الحالة السابقة قبل زيادة عدد العناصر، ثم إضافة اختبار JVM سريع لهذا المنطق.
3. إذا ظهر عطل حقيقي في التوجيه أو الاستعادة أو حفظ الردود، أصلحه مع اختبار؛ لا تُجرِ ترقيعاً لصياغة النموذج وحدها.
4. احذف أي harness حي مؤقت بعد الاختبار، افحص diff بحثاً عن الأسرار، ثم ادفع التغيير على `feature/multi-agent` بعملية `commit -s` وشغّل Android CI الكامل عند الحاجة. لا تلمس `main` ولا تستخدم المحاكي أو Maestro.

## الأسرار والخصوصية

لا يحتوي هذا الملف على مفتاح API أو بيانات اعتماد. لم يظهر المفتاح المرفق في ملفات شجرة العمل أثناء فحصها؛ أُلغي فحص كائنات Git الشامل لأنه كان بطيئاً. يجب ألا يُنسخ أي سر إلى المستودع أو سجلات الاختبار أو التقارير.
