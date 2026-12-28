# Audit status

## Current state

- Repository: `abdhson/almutabasir-app`
- Branch: `audit/zero-errors`
- Starting commit for continuation: `2f1e2b0f`
- Base: `f28aafaa2c8d8136264e479b710b3517cacc7fa0`
- Current phase: **Phase A inventory complete; batch-01 and batch-02 and batch-03 and batch-04 and batch-05..batch-09 complete; batch-10 deep review pending**
- Tracked files: **4133**
- Binary/gitlink artifacts documented: **289**
- Text files in ledger: **3852**
- Text lines in ledger: **2213889**
- GitHub Actions: not run.
- Operational code: not modified.

## Exact verifier result before deep batches

```text
Files Audited / Total = 31 / 3852 = 0.8%
Lines Audited / Total = 28484 / 2213889 = 1.3%
VERIFY FAILED: 5619 issue(s)
```

The remaining issues are the `PENDING` ledger ranges. A structural-only run that suppresses the PENDING diagnostic now passes, so there are no remaining missing-file, overlap, or line-range errors in the inventory.

## Distribution and priority

| الطبقة | الملفات | الأسطر | الأولوية |
|---|---:|---:|---|
| إنتاج Android (`PRODUCTION` + `BUILD` + Android resources) | 959 تقريبًا | 314648 تقريبًا | **P0 — يبدأ هنا** |
| إنتاج iOS (`IOS`) | 612 | 276437 | P2 |
| الاختبارات (`TEST`) | 367 | 45797 | P3 |
| موارد/ترجمات/أصول نصية (`RESOURCE`) | 104 | 63011 | P1 بعد كود Android |
| سكربتات/CI (`SCRIPT` + `CI`) | 506 | 191040 | P2 |
| توثيق وملفات إعداد ثانوية (`DOC_OR_CONFIG`) | 1425 | 1383839 | P4 |
| ثنائيات وgitlinks مستبعدة من مراجعة الأسطر | 289 | غير منطبق | موثقة فقط |

الأولوية العملية داخل Android: المصادقة والتخزين الحساس، `ProviderRepository`, مسارات البداية وحلقة الوكيل، الطرفية وPRoot، أدوات الملفات وJSON، المتصفح والحماية، ثم Compose والترجمات. لا تُحذف الملفات الثانوية من `COVERAGE_LEDGER.tsv`.

## Progress

| category | state | note |
|---|---|---|
| tracked-file inventory | complete | generated from `git ls-files`; all 4133 paths accounted for |
| binary/gitlink inventory | complete | 289 artifacts documented in `EXCLUDED_BINARIES.md` |
| line coverage ledger | in progress | reviewed ranges are marked; remaining ranges stay `PENDING` |
| static sweep | generated | production and tests separated; semantic review remains |
| batch-01 | complete | OAuth, xAI OAuth, JSON repair, browser input, tag wrapper, and strict JSON values reviewed; see batches/batch-01.md |
| batch-02 | complete | ProviderRepository fully reviewed; see batches/batch-02.md |
| batch-03 | complete | PersistentShell, stream support, ExecutionCoordinator, and ModelSupervisor reviewed; see batches/batch-03.md |
| batch-04 | complete | PRootKernel, RootfsManager, and NativeOffload reviewed; see batches/batch-04.md |
| batch-05 | complete | Terminal execution, PTY lifecycle, containment, seccomp fallback, and timeout policy reviewed; see batches/batch-05.md |
| batch-06 | complete | File tools, chat links, and env redaction reviewed; see batches/batch-06.md |
| batch-07 | complete | BrowserUseManager (all ranges), offload handler, BrowserGuard, and RiskGate reviewed; see batches/batch-07.md |
| batch-08 | complete | ChatViewModel.kt (all 17 ranges) and SessionConcurrencyManager reviewed; F-022..F-040; see batches/batch-08.md |
| batch-09 | complete | AttachmentMetadataXml, Backup pipeline, rclone/Drive destinations reviewed; F-041..F-049; see batches/batch-09.md |
| UI/translations | pending | later priority |
| iOS/build/CI/scripts | pending | later priority |
| tests | pending | later priority |

## Batch-01 headline findings

- F-001 (High, confirmed): `OAuthManager` accepts an OAuth callback when `state == null` despite a current state.
- F-002 (High, confirmed): `XAIOAuthManager` accepts an xAI callback when the expected state is present but callback state is null.
- F-003 (Medium, suspected): xAI dismissal timer uses a `GlobalScope` Job that is not retained/cancelled by login generation.
- F-004 (Low, suspected): JSON repair catches `Throwable` instead of a narrow parse exception.
- F-005 (Medium, suspected): browser input parser converts all parse/type failures to null without a field-level reason.

## Batch-02 headline findings

- F-006 (Medium, confirmed): `runBlocking` wraps Room/persistence work in synchronous APIs, including UI-reachable mutators and config loading.
- F-007 (High, confirmed): provider export includes API/OAuth credentials and sends the resulting file through Android `ACTION_SEND`.

## Batch-03 headline findings

- F-008 (Medium, suspected): `PersistentShell.pendingCallback` has unsynchronized ownership transitions across reader, cancellation, timeout, and stop paths.
- F-009 (Medium, confirmed): removing a session mutex during an active command permits a new mutex/shell for the same session ID before the old operation finishes.

## Batch-04 headline findings

- F-010 (High, confirmed): tar extraction accepts archive entry paths without rootfs containment validation.
- F-011 (Medium, suspected): read-only mount wrappers can be bypassed by relative target paths.

## Batch-05 headline findings

- F-012 (High, confirmed): global `ShellExecutor.currentProcess` can destroy or clear the process belonging to another concurrent command.
- F-013 (High, confirmed): `ShellExecutor` catches ordinary coroutine cancellation as `Exception` and returns an error result.
- F-014 (Medium, confirmed): `TerminalSession.start()` permits concurrent starts during `BOOTING`, overwriting PTY fd/pid state.

## Batch-06/07 headline findings

- F-015 (Medium, confirmed): file_read loads the whole file before max_length.
- F-016 (Medium, suspected): write/edit are non-atomic and can lose concurrent updates.
- F-017 (Low, improvement): edit reports char length as bytes.
- F-018 (Medium, confirmed): single navigationDeferred strands concurrent navigations.
- F-019 (Medium, confirmed): shared asyncJsDeferred swaps/loses execute_js and fetch results.
- F-020 (Medium, suspected): __minis__ bridge lets loaded pages forge tool results.
- F-021 (Medium, suspected): browser click/type guard fails open when description fails.
- F-022..F-040 (batch-08): High turn-ownership, queue, retry, fallback, draft-promotion, stale-restore, and supervisor-STOP bypass defects in ChatViewModel; Medium/Low: IO block mutation, dedupe counters, compaction marker, attachments, titles, IDs, cancellation swallowing, slot CAS race.
- F-041..F-049 (batch-09): shell-triggered unencrypted credential backup to remotes (F-041 High); delete-with-files cancelled by pop, file-restore overwrite, legacy chunked download ignores cancel, plaintext restore scratch left, progress-callback race, Stop not reaching uploads, cancellation swallowing.
- Context: ShellExecutor is production-reachable via HubActions.shell and ExecutionCoordinator.destroyCurrent; F-010 tar source is a bundled local asset (preventive hardening).

## Integrity rule

The project must not be described as 100% audited until `python3 docs/audit-zero/verify_coverage.py` exits 0. No operational code fix has been implemented from the findings.
