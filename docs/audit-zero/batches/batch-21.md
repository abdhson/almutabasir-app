# Batch 21 — وكيل المهام المجدولة وأدوات الوكيل وطبقة shell

## النطاق وطريقة الفحص

قُرئت كاملةً ملفات Kotlin الإنتاجية التالية ضمن `android/src/android/app/src/main/`:

- `com/openminis/app/scheduled/ScheduledAgentRunner.kt` (1–365)
- `com/openminis/app/scheduled/ScheduledTask.kt` (1–373)
- `com/openminis/app/tools/AgentTools.kt` (1–146)
- `com/openminis/app/agent/InterruptedTailDetector.kt` (1–94)
- `com/openminis/app/agent/ToolLoopDetector.kt` (1–418)
- `com/openminis/app/agent/shell/OnDemandBash.kt` (1–143)
- `com/openminis/app/agent/shell/BashismDetector.kt` (1–171)
- `com/openminis/app/agent/shell/BashismReminder.kt` (1–55)
- `com/openminis/app/data/model/AgentContentPart.kt` (1–88)
- `com/openminis/app/data/model/AgentToolDefinition.kt` (1–96)
- `com/openminis/app/data/model/AgentTypes.kt` (1–81)

قُرئ `ScheduledTaskAlarmReceiver.kt` (1–131) لإعادة التحقق من caller في سياق الحدث؛ كان مسجلاً مراجعاً في batch-20، فاحتُفظ بإسناد التغطية السابق. جرى تتبع استدعاءات `ScheduledAgentRunner` إلى receiver وواجهات التشغيل والـFeed والـGoals، واستدعاءات أدوات الوكيل و`OnDemandBash` و`ToolLoopDetector` في `ChatViewModel` وامتداداته. لم يظهر في النطاق المقروء عيب مستقل قابل للإثبات؛ لا تُضاف نتائج جديدة في هذه الدفعة.

## ملفات سليمة مُفحصة بالكامل

`ScheduledAgentRunner.kt`, `ScheduledTask.kt`, `AgentTools.kt`, `InterruptedTailDetector.kt`, `ToolLoopDetector.kt`, `OnDemandBash.kt`, `BashismDetector.kt`, `BashismReminder.kt`, `AgentContentPart.kt`, `AgentToolDefinition.kt`, و`AgentTypes.kt` — تمت مراجعتها كاملةً، مع فحص مسارات الاستدعاء ذات الصلة؛ لم يظهر finding مستقل جديد في هذه الدفعة. `ScheduledTaskAlarmReceiver.kt` أعيدت قراءته للتحقق من مسار handoff السابق، مع الإبقاء على تسجيله في batch-20.

## النتيجة

لا توجد معرفات Findings جديدة في batch-21؛ يبقى تسلسل النتائج التالية عند `F-086`. جميع النتائج المسجلة سابقاً تحتفظ بحالة `ChatGPT_CrossCheck = PENDING`. اقتصر التغيير على توثيق `docs/audit-zero/` ودفتر التغطية.
