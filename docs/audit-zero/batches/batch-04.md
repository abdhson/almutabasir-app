# Batch 04 — P0 sandbox / PRoot / rootfs / native offload

## نطاق القراءة والتتبع

قُرئت الملفات الإنتاجية التالية بالكامل سطرًا بسطر، مع تتبع callers في `TerminalSession`, `ExecutionCoordinator`, `MinisApp`, أدوات الملفات، وطبقة اختبارات PRoot/Rootfs:

- `PRootKernel.kt:1-958`.
- `RootfsManager.kt:1-688`.
- `NativeOffload.kt:1-344`.

لم تُعدّل أي ملفات تشغيلية، ولم تُشغّل GitHub Actions.

## F-010 — High — مؤكد — استخراج tar يسمح بمسار خارج rootfs

**الملف والسطور:** `RootfsManager.kt:496-516`.

**المقتطف الحرفي:**

```kotlin
            val name = extractString(header, 0, 100)
            val modeOctal = extractString(header, 100, 8)
            val sizeOctal = extractString(header, 124, 12)
            val typeFlag = header[156].toInt().toChar()
            val linkName = extractString(header, 157, 100)
            val mode = modeOctal.trim().toIntOrNull(8) ?: 0

            // Handle GNU/POSIX long names via prefix field (bytes 345-500)
            val prefix = extractString(header, 345, 155)
            val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name

            if (fullName.isEmpty()) break

            val size = sizeOctal.trim().toLongOrNull(8) ?: 0L
            // nanoMuse: skip entries outside the repair set, including all unrelated links.
            if (members != null && fullName.removePrefix("./") !in members) {
                skipFully(input, (size + 511) / 512 * 512)
                continue
            }
            val outFile = File(targetDir, fullName)
```

**التحليل:** اسم الإدخال من tar يُستخدم مباشرة في `File(targetDir, fullName)` من دون تطبيع canonical أو رفض `..` أو المسار المطلق. كذلك لا يوجد تحقق احتواء قبل إنشاء الملفات أو المجلدات أو الروابط الرمزية. الأصل الحالي bundled asset، لكن مسار الإصلاح وإعادة الاستخراج يعتمد على نفس parser؛ أي تلف أو تبديل للأصل قد يكتب خارج `rootfsDir` إلى ملفات التطبيق أو cache.

**سيناريو الفشل:** إدخال مثل `../../shared_prefs/prefs.xml` أو `/some/path` قد يجعل `File` يشير خارج rootfs، ثم يكتب extractor المحتوى أو ينشئ symlink خارج الجذر. حتى مع asset موثوق، هذا يظل حدًا أمنيًا غير مثبت في parser منخفض المستوى.

**الإصلاح المقترح دون تنفيذ:** تطبيع كل اسم بعد إزالة `./`، رفض المطلق و`..` وNUL، ثم تحقق `canonicalOut` من احتوائه داخل `canonicalTargetDir` قبل أي إنشاء. يجب تطبيق التحقق أيضًا على `linkName` أو تقييد الروابط الرمزية إلى أهداف داخل rootfs، وإضافة اختبارات traversal للملفات والروابط والـprefix.

## F-011 — Medium — محتمل — حارس الكتابة يمكن تجاوزه بمسار نسبي

**الملف والسطور:** `PRootKernel.kt:890-938`.

**المقتطف الحرفي:**

```kotlin
        for (name in guardedCmds) {
            val wrapper = File(binDir, name)
            wrapper.writeText(
                """#!/bin/sh
                |# $GUARD_MARKER — reject writes into read-only mounted folders.
                |# Auto-installed by MinisApp PRootKernel (T219-4).
                |cfg=/var/minis/.mount-readonly-prefixes
                |if [ -f "${'$'}cfg" ]; then
                |    for arg in "${'$'}@"; do
                |        case "${'$'}arg" in
                |            -*) continue;;  # skip flags
                |        esac
                |        while IFS= read -r prefix; do
                |            [ -z "${'$'}prefix" ] && continue
                |            case "${'$'}arg" in
                |                "${'$'}prefix"|"${'$'}prefix"/*)
                |                    echo "$name: ${'$'}arg: read-only mounted folder — writes are disabled" >&2
                |                    exit 1;;
                |            esac
                |        done < "${'$'}cfg"
                |    done
                |fi
                |exec /bin/busybox $name "${'$'}@"
                |""".trimMargin(),
            )
            wrapper.setExecutable(true, false)
        }
```

**التحليل:** الفحص يطابق arguments تبدأ بالبادئة Linux المطلقة فقط. أوامر مثل `cd /var/minis/mounts/locked && touch file` أو `touch ./file` لا تحمل في argv المسار المحمي، فيتجاوز wrapper الحارس. الحماية الفعلية تعتمد عندها على سلوك bind/host وEACCES، بينما تعليقات الكود تصف wrapper كدفاع واضح للمستخدم.

**التصنيف:** محتمل لأن صلاحية الكتابة النهائية تعتمد على نوع mount وطبقة PRoot، لكن مسار التجاوز موجود ومثبت من wrapper نفسه.

**الإصلاح المقترح دون تنفيذ:** حلّ كل target بالنسبة إلى `$PWD` داخل guest، canonicalize lexical path، ورفضه إذا كان داخل أي prefix محمي. يجب تغطية خيارات الأوامر متعددة الأشكال (`cp src dst`, `mv`, `ln`, `rm -r`) واختبار absolute/relative/`./`/`../` وredirection.

## مراجعة NativeOffload

- `NativeOffload.kt:1-344`: تمت مراجعة framing السلكي، حدود `argc/envc/string len`, اختيار handler، تمرير session id، إنشاء ملفات الرد، sweep بالـTTL، fallback socket، وإغلاق client. لم يظهر finding مؤكد جديد.
- حدود `readLEString` تمنع أطوالًا سالبة أو أكبر من 1 MiB، و`argc/envc` لهما حدود صريحة.
- `sweepStaleReplies` يحذف فقط ملفات البادئة المعروفة، ويُشغّل sweep شاملًا عند بدء server وTTL-gated أثناء التشغيل؛ لم أسجل تسريبًا جديدًا خارج هذا التصميم الموثق.

## ملفات سليمة مُفحصة بالكامل

- `NativeOffload.kt`: فُحصت دورة socket كاملة من bind/retry وaccept إلى framing والhandler والreply-file cleanup، ولم يظهر finding مؤكد جديد.
- `PRootKernel.kt`: فُحص boot والبيئة وbind mounts وحل المسارات وبناء command والـwrappers؛ النتيجتان F-011 وامتداد مسار F-010 في parser المنقول موثقتان أعلاه.
- `RootfsManager.kt`: فُحص install/reset/repair وDNS وoverlay وtar/progress؛ F-010 هو الخلل المؤكد، وبقية المسارات لم تُسجل finding إضافيًا.

## النتيجة

اكتملت قراءة 1,990 سطرًا عبر ثلاثة ملفات إنتاج Android P0. النتائج الجديدة: F-010 وF-011. بقيت قيم `ChatGPT_CrossCheck` في الفهرس `PENDING`.

## تحقق إضافي من مصدر الأرشيف وbind-mount

- `RootfsManager.kt` يفتح `alpine-minirootfs.tar.gz` أو fallback `alpine-minirootfs.tar` من `context.assets`؛ المصدر محلي مدمج داخل APK وليس تنزيلًا من الإنترنت. Parser يدعم symlink (`typeFlag '2'`) وhardlink (`typeFlag '1'`) لكنه لا يتحقق من containment لاسم الإدخال أو هدف symlink.
- `PRootKernel.buildProotCommand` و`TerminalSession.buildInteractiveCommand` يستخدمان `-b host:linux` فقط؛ لا يوجد bind-mount بخيار `ro` فعلي في PRoot. الحماية الحالية shell-level عبر wrappers، ولذلك يبقى F-011 قائمًا.
