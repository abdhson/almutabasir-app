# README_FOR_CHATGPT

راجع هذا الفرع كحزمة تدقيق خارجية، ولا تعتبر الجرد الآلي تدقيقًا عميقًا.

- Repository: `abdhson/almutabasir-app`
- Branch: `audit/zero-errors`
- Base commit: `f28aafaa2c8d8136264e479b710b3517cacc7fa0`
- Required verifier: `python3 docs/audit-zero/verify_coverage.py`
- Coverage ledger: `COVERAGE_LEDGER.tsv`
- Binary inventory: `EXCLUDED_BINARIES.md`
- Static inventory: `STATIC_SWEEP_FULL.md`
- Findings index: `ALL_FINDINGS_MASTER.md`
- Batch reports: `batches/batch-*.md`

لا تعدل `AppDatabase.kt` أو `provider.db` أو `RiskGate.kt` أو `BrowserGuard.kt`، ولا الفروع المحمية. لا تشغّل GitHub Actions.

## Prompt

اقرأ `COVERAGE_LEDGER.tsv` و`ALL_FINDINGS_MASTER.md`، ثم افحص الكود الفعلي في كل نطاق. لا تعتبر أي finding صحيحًا تلقائيًا: صنّفه إلى إنذار كاذب أو عطل مؤكد أو ثغرة فائتة، وراجع أثر أي إصلاح على التزامن والأمان والتوافق. أخرج قرارات `أصلح فوراً / أجّل / ارفض` مع دليل أسطر فعلي. لا تعلن 100% إلا بعد نجاح `verify_coverage.py`.

## Latest completed batch

- `batch-09`: AttachmentMetadataXml + Backup/rclone (Google Drive) destinations; new F-041..F-049. Prior: `batch-08`: ChatViewModel.kt all ranges + SessionConcurrencyManager; new F-022..F-040. Prior: `batch-07`: BrowserUseManager, BrowserUseOffloadHandler, BrowserGuard, RiskGate; new F-018..F-021. Prior: `batch-06` file tools (F-015..F-017), `batch-05`: P0 sandbox terminal execution and policies; reviewed `MountedFolderCoordinator.kt`, `SandboxPathContainment.kt`, `SeccompFallbackPolicy.kt`, `ShellExecutor.kt`, `ShellTimeoutPolicy.kt`, and `TerminalSession.kt`.
- New findings batch-05: F-012, F-013, F-014; batch-06: F-015..F-017; batch-07: F-018..F-021; batch-08: F-022..F-040; batch-09: F-041..F-049; all `ChatGPT_CrossCheck` values remain `PENDING`.
- F-010 quick check: rootfs tar is bundled in APK assets, not downloaded; symlink/hardlink entries are supported without containment validation.
- F-011 quick check: PRoot bind arguments have no actual `ro` flag; protection is shell-wrapper based.
