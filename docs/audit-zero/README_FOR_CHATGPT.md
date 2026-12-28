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
