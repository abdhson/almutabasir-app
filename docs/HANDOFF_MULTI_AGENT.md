# Handoff — Reliability & Recovery

## الحالة الحالية

- المستودع: `abdhson/almutabasir-app`
- الحالة النهائية: batch2 مدموجة في `main`؛ فرع العمل السابق كان `fix/reliability-batch2`.
- نقطة البداية: `main` عند merge SHA `656ddb5014c5d28138de00752345584342ad8b47`
- commits تنفيذ batch2 الحالية: `d568f294`، `caf746d5`، `fd04089b`؛ وآخر commit كود هو `fd04089b`.
- لا يوجد بناء محلي أو emulator أو Maestro؛ بيئة التنفيذ `aarch64`، والتحقق المطلوب عبر Android CI فقط.

## الدفعة 1 — مدموجة

- PR #18: https://github.com/abdhson/almutabasir-app/pull/18
- merge SHA: `656ddb5014c5d28138de00752345584342ad8b47`
- Android CI: https://github.com/abdhson/almutabasir-app/actions/runs/51815309646
- النتيجة: `tests=2573, failures=0, errors=0, skipped=1`.
- أزيل فرع `fix/reliability-batch1` بعد الدمج.

## الدفعة 2 — منفذة في الفرع

1. **Checkpointing / Resume:** أضيف `resumeFromTurnId` دون أي schema أو migration جديدة. يقرأ `team_messages` الردود `FINAL` المرسلة للوكلاء من الجولة المنقطعة، يسجل `restart_of` و`resumed_final_bots` في trace `run_started` للجولة الجديدة، ويستبعد الوكلاء المكتملة عند استئناف `@all`. أضيف اختبار `resume all skips completed final agents and preserves all five replies`.
2. **عمر التشغيل:** أضيف `TeamExecutionScope` مملوكاً للتطبيق للجولات متعددة الأعضاء/الخطوات، فلا يلغي `onCleared` الجولة الطويلة؛ يبقى `cancel()` إلغاءً صريحاً وفورياً. لا تُشغّل الخدمة للجولات القصيرة المفردة بلا حاجة.
3. **OkHttp والأسرار:** أضيف `awaitClose { call.cancel() }` إلى Gemini وAnthropic. ينقح `LLMRequestLog` headers وURL query وbody، مع اختبار `credentials are masked in url headers and body`؛ لا توجد قيم اعتماد حقيقية في diff.
4. **Semaphore المشترك:** أضيف `LLMProvider.concurrencyKey` وأصبح القفل keyed حسب endpoint المطبّع، بحيث تتشارك نماذج/نسخ المزود نفسه سقف `2`. أضيف اختبار `different model provider instances share the same endpoint gate`.

## الدمج والتحقق النهائي

- PR #19: https://github.com/abdhson/almutabasir-app/pull/19
- Android CI الناجح على آخر commit كود: https://github.com/abdhson/almutabasir-app/actions/runs/51821824096
- النتيجة: `tests=2576, failures=0, errors=0, skipped=1`; نجحت assembleDebug وandroidTest compiles.
- أُصلح فشل compile صغير وفرعي اختبار فقط عبر `caf746d5` و`fd04089b`، وكلاهما موقّع؛ لم يُجرَ بناء محلي.
- PR #19 مدموج بــ merge commit `28e12b84e5c533d5c35e99aa5cb0bda2f1a67348`: https://github.com/abdhson/almutabasir-app/pull/19
- Android CI على `main`: https://github.com/abdhson/almutabasir-app/actions/runs/51824464725
- النتيجة على `main`: `tests=2576, failures=0, errors=0, skipped=1`.
- بعد نجاح CI سيُحذف `fix/reliability-batch2`، مع إبقاء `feature/e2e-maestro`.
- يجب إبقاء `feature/e2e-maestro` دون لمس.

## السجل السابق المهم

- إصلاح عزل `ControlState.isDuplicate()` في feature history: `643c85eff1d6d8ea46a921bb8d7f90271d73ab30`.
- تشغيل batch1 النهائي: https://github.com/abdhson/almutabasir-app/actions/runs/51815309646
- لا تُضمّن أي API key أو secret في commits أو تقارير أو artifacts.
