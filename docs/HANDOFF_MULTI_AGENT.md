

## التحقق النهائي بعد إصلاح عزل deduplication — 2026-12-25

- الإصلاح الوظيفي في `ControlState.isDuplicate()` موجود في commit `643c85eff1d6d8ea46a921bb8d7f90271d73ab30`: أصبحت `seenMessages` خريطة `botId -> set`، لذلك لا يقارن رد وكيل برد وكيل آخر. أبقيت `round` خارج المفتاح عمداً، لأن السلوك المقصود والاختبارات الحالية يمنعان تكرار الوكيل نفسه عبر الجولات داخل التشغيل الواحد، مع بقاء التشغيلات المنفصلة مستقلة.
- أُضيف اختبار `duplicate suppression is isolated per bot but catches repeats from one bot`: ردّان متطابقان من وكيلين مختلفين يُحفظان معاً، وتكرار الرد من الوكيل نفسه ينتج STATUS dedup. تم تصحيح assertion fallback في commit `98184a74b6519aaa7488529900dba4ca58162739`.
- الفرع المؤقت يحمل الإصلاح والـraw logging، وآخر SHA له هو `86ab489f4e8a82474dea078cb935d359b54e6215`؛ ما زال موجوداً ولم يُحذف.

### Android CI النهائي

- [التشغيل 51805735183](https://github.com/abdhson/almutabasir-app/actions/runs/51805735183) على `feature/multi-agent` / `98184a74b6519aaa7488529900dba4ca58162739`: **success**.
- JUnit: `tests=2571, failures=0, errors=0, skipped=1`. البناء و`assembleDebug` و`androidTest compiles` نجحت، ولم يُشغّل محاكي أو Maestro.

### live-jvm-check النهائي

- [التشغيل 51805740937](https://github.com/abdhson/almutabasir-app/actions/runs/51805740937) على `86ab489f4e8a82474dea078cb935d359b54e6215`: **failure بسبب markers التي لم يلتزم بها النموذج**، وليس بسبب deduplication أو البناء.
- بعد الإصلاح، لم يعد أي وكيل إلى `تم تجاهل رد مكرر من هذا الوكيل.`؛ الحالات الخمس كلها ظهرت `kind=FINAL` ومحفوظة باسم الوكيل نفسه. لكن `mistral-medium-free` أعاد marker الكاتب لكل الوكلاء:

| الوكيل | raw الفعلي قبل dedup | بعد dedup والحفظ |
|---|---|---|
| `captain` | JSON FINAL، `message=ROOM_ALL_WRITER_OK`، summary=`Writer's assigned response with marker.` | `FINAL: ROOM_ALL_WRITER_OK` |
| `researcher` | JSON FINAL، `message=ROOM_ALL_WRITER_OK`، summary=`Writer's confirmation of task completion with marker.` | `FINAL: ROOM_ALL_WRITER_OK` |
| `coder` | JSON FINAL، `message=ROOM_ALL_WRITER_OK`، summary=`Writer's final response with marker.` | `FINAL: ROOM_ALL_WRITER_OK` |
| `critic` | JSON داخل code fence، `message=ROOM_ALL_WRITER_OK`، summary=`Writer providing the final response with the required marker.` | `FINAL: ROOM_ALL_WRITER_OK` |
| `writer` | JSON داخل code fence، `message=ROOM_ALL_WRITER_OK`، summary=`Writer's final response with marker.` | `FINAL: ROOM_ALL_WRITER_OK` |

- `@all`: **FAIL contract text**، `HTTP 200=5`؛ لم تعد هناك رسائل dedup، لكن markers الخاصة بـcaptain/researcher/coder/critic لم تصل.
- `unified-chat`: **routing PASS / exact-marker assertion FAIL**، `HTTP 200=2`؛ الردان الفعليان كانا `Understood. Proceeding as the captain with the requested output.` و`Understood. Proceeding with the WhatsApp channel and no mentions.`، مع `routed=true`.
- `INTERRUPTED → restart_of`: **PASS**، `HTTP 200=2`؛ بقيت `INTERRUPT_MARKER_20261225`، ووصل `restart_of=5e4be11a-4dbb-41b6-adfe-2efe088ccdbb` و`INTERRUPT_RETRY_FINAL_20261225`.

### القرار والـSHA

- آخر SHA مدفوع على `feature/multi-agent`: `98184a74b6519aaa7488529900dba4ca58162739` قبل تحديث هذا الملف؛ سيأتي بعده commit توثيق موقّع.
- **القرار: غير جاهز للدمج في `main` الآن، ولا يُحذف `tmp/live-jvm-verify`**؛ إصلاح dedup وAndroid CI أخضران، لكن live contract ما زال يفشل لأن النموذج أعاد marker الكاتب لكل أعضاء `@all` ولم يُرجع markers الحرفية في `unified-chat`.
