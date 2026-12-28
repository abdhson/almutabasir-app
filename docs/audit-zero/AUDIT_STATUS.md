# Audit status

## Current state

- Repository: `abdhson/almutabasir-app`
- Branch: `audit/zero-errors`
- Starting commit for batch-16: `ad6db9e85e7216d3a7b62aafe23297ef6fdd9636` (branch HEAD before this batch)
- Base: `f28aafaa2c8d8136264e479b710b3517cacc7fa0`
- Current phase: **Phase A inventory complete; batch-01..batch-25 complete**
- Tracked files: **4159** (includes batch-25 report)
- Binary/gitlink artifacts documented: **289**
- Text files in ledger: **3870**
- Text lines in ledger: **2217172**
- GitHub Actions: not run.
- Operational code: not modified.

## Exact verifier result before deep batches

```text
Files Audited / Total = 43 / 3853 = 1.1%
Lines Audited / Total = 32378 / 2214255 = 1.5%
VERIFY FAILED: 5606 issue(s)
```

The remaining issues are the `PENDING` ledger ranges. A structural-only run that suppresses the PENDING diagnostic now passes, so there are no remaining missing-file, overlap, or line-range errors in the inventory.

## Latest verifier result after batch-15

```text
Files Audited / Total = 88 / 3860 = 2.3%
Lines Audited / Total = 47343 / 2215256 = 2.1%
VERIFY FAILED: 5556 issue(s)
```

The 10 pre-existing audit documents omitted from the original ledger are now represented; batches 01..08 remain `PENDING` under P4.

## Latest verifier result after batch-16

```text
Files Audited / Total = 107 / 3861 = 2.8%
Lines Audited / Total = 53323 / 2215448 = 2.4%
VERIFY FAILED: 5534 issue(s)
```

The 5534 verifier issues are the remaining `PENDING` review ranges. Structural-only verification passes after consolidating three duplicate full-file ProviderRepository ledger records and refreshing the stale README_FOR_CHATGPT.md range.

## Progress by layer

| الطبقة | النطاق | الملفات المكتملة / الإجمالي |
|---|---|---:|
| P0 | Android production + build | **193 / 830** |
| P1 | الموارد والترجمات | **0 / 104** |
| P2 | iOS + scripts + CI | **0 / 1118** |
| P3 | الاختبارات | **0 / 367** |
| P4 | التوثيق والإعدادات، بما فيها ملفات سجل التدقيق الجديدة | **19 / 1438** |
| مستبعد | الثنائيات وgitlinks | **289** موثقة، دون مراجعة أسطر |

أُضيفت إلى ledger عشرة مستندات تدقيق كانت متتبعة في الفرع الحالي لكنها غائبة عن الجرد الأصلي؛ بقيت الدفعات 01..08 `PENDING` ضمن P4. أولوية P0 مستمرة داخل كود Android، ثم P1 الموارد والترجمات، ثم P2 وP3 وP4. لا تُحذف الملفات الثانوية من `COVERAGE_LEDGER.tsv`.

## Progress

| category | state | note |
|---|---|---|
| tracked-file inventory | complete | reconciled with `git ls-files`; all 4159 paths accounted for, including batch-25 report |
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
| batch-10 | complete | AccessibilityRecoveryManager, MinisAccessibilityService, NodeRegistry, RestrictedSettingsManager, SoulStore reviewed with callers; F-050..F-054; see batches/batch-10.md |
| batch-11 | complete | Provider model APIs, caches, release index, and callers reviewed; F-055..F-056; see batches/batch-11.md |
| batch-12 | complete | HubActions, HubService, deep links, scheme handling and foreground-start bookkeeping reviewed; F-057; see batches/batch-12.md |
| batch-13 | complete | Scheduled notifications and background-task notifiers reviewed; F-058; see batches/batch-13.md |
| batch-14 | complete | Offload gates, notification, model-use, contacts, device and location handlers reviewed; F-059..F-063; see batches/batch-14.md |
| batch-15 | complete | ProviderDetailScreen and blob filename flow reviewed; F-064; see batches/batch-15.md |
| batch-16 | complete | BrowserTabPool full-file review, Browser/WebView helpers; F-065..F-068; F-057 external reachability confirmed; see batches/batch-16.md |
| batch-17 | complete | Photos/Sessions/offload handlers reviewed; F-069..F-071; see batches/batch-17.md |
| batch-18 | complete | ProviderSync and remote-device task paths reviewed; F-072..F-075; see batches/batch-18.md |
| batch-19 | complete | Image-budget bypass and raw SSE logging reviewed; F-076..F-077; see batches/batch-19.md |
| batch-20 | complete | OAuth/MCP/backup crypto/foreground service/share flows reviewed; F-078..F-085; see batches/batch-20.md |
| batch-21 | complete | ScheduledAgentRunner, scheduled task model, agent tool definitions, loop detectors, Bashism helpers, and OnDemandBash fully reviewed; no new findings; see batches/batch-21.md |
| batch-22 | complete | RelayAddress, RelayRefusal, RelayRequestPolicy, and AllowanceSignal reviewed with callers; no new findings; see batches/batch-22.md |
| batch-23 | complete | Agent-loop/provider persistence, thinking rules and soul-icon handling reviewed; F-086..F-089; see batches/batch-23.md |
| batch-24 | complete | Media attachment paths and speech/VAD lifecycle reviewed; F-090..F-092; duplicate F-062/F-071 observations not re-numbered; see batches/batch-24.md |
| batch-25 | complete | AppDatabase downgrade path (potential; not runtime-tested), scheduled-task storage concurrency, provider custom-base-URL capability mismatch; F-093..F-095; see batches/batch-25.md |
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


## Batch-16 headline findings

- F-065 (Medium, confirmed): WebView page navigation is dispatched externally as `USER_INITIATED` without checking a user gesture.
- F-066 (Medium, confirmed): the 60-second timeout encloses the serialized page action as well as lock acquisition.
- F-067/F-068 (Low, confirmed): download-list read-modify-write races; tab mutexes remain retained after close/eviction.
- F-057 revalidation: `MainActivity` is exported and has BROWSABLE filters for `nanomuse` and `almutabasir`; classify external reachability as confirmed.


## Batch-17 headline findings

- F-069/F-070 (High, confirmed): host-path Photos import; environment-sourced session identity reused for permission scope and export path.
- F-071 (Medium, potential): session CLI may expose transcripts across chats without an authorization gate; confirm intended product boundary.


## Latest verifier result after batch-17

```text
Files Audited / Total = 116 / 3862 = 3.0%
Lines Audited / Total = 59161 / 2215669 = 2.7%
VERIFY FAILED: 5523 issue(s)
```

Structural-only verification passes; the remaining failures are `PENDING` ledger rows.


## Latest verifier result after batch-20

```text
Files Audited / Total = 162 / 3865 = 4.2%
Lines Audited / Total = 76452 / 2216344 = 3.4%
VERIFY FAILED: 5473 issue(s)
```

The 5473 remaining verifier issues are `PENDING` ranges. A structural-only run initially exposed duplicate full-file entries for AnthropicProvider.kt and OpenAIProvider.kt; those rows were consolidated, and structural-only verification now passes.


## Batch-18 headline findings

- F-072..F-074 (Medium, confirmed): provider sync ID collision, stale deleted models, and stale provider type on existing instances.
- F-075 (Medium, confirmed): remote task stream events enter unbounded queues without back-pressure.


## Batch-19 headline findings

- F-076 (Medium, confirmed): Gemini request-budget accounting may cap the estimated image size without compressing bytes sent, especially for restored images and direct model-use imageParts.
- F-077 (Low, confirmed): OpenAI and Anthropic streaming providers log raw SSE events to Android logs.


## Batch-20 headline findings

- F-078/F-080/F-081/F-082/F-083/F-084 (Medium, confirmed): OAuth wildcard bind and cleartext endpoint; uncapped backup KDF work; unbounded UI share copy; sticky foreground/wakelock revival; MCP OAuth secrets not purged on deletion.
- F-079/F-085 (Low, confirmed): OAuth callback values and inline shared text are written to device logs.


## Latest verifier result after batch-22

```text
Files Audited / Total = 179 / 3867 = 4.6%
Lines Audited / Total = 79073 / 2216418 = 3.6%
VERIFY FAILED: 5458 issue(s)
```

The verifier still fails because remaining ledger ranges are `PENDING`. Structural-only validation passes after the self-coverage ranges are refreshed. No operational files or settings outside `docs/audit-zero/` were modified; GitHub Actions were not run.


## Latest verifier result after batch-23

```text
Files Audited / Total = 200 / 3868 = 5.2%
Lines Audited / Total = 83185 / 2216655 = 3.8%
VERIFY FAILED: 5438 issue(s)
```

Remaining verifier issues are `PENDING` ranges. Structural-only validation passes; this verification includes the staged batch-23 report.


## Batch-24 headline findings

- F-090 (Medium, confirmed): `MediaOffloadHandler` bounds media attachments to the shared `minis-sessions` root but does not bind the interpolated session ID to the current session, allowing cross-session attachment access.
- F-091 (Medium, confirmed): manual stop cancels active VAD capture without delivering the current segment's terminal callback; the utterance may be lost and `FINISHING` may persist.
- F-092 (Medium, confirmed): `VoiceCorrectionEngine` catches `Throwable`, converting cancellation into an ordinary error suggestion.

## Latest verifier result after batch-24

```text
Files Audited / Total = 210 / 3869 = 5.4%
Lines Audited / Total = 86177 / 2216924 = 3.9%
VERIFY FAILED: 5429 issue(s)
```

The remaining verifier failures are `PENDING` review ranges. Structural-only validation passes with no gaps, overlaps, or missing paths.

## Batch-25 headline findings

- F-093 (Medium, potential; not runtime-tested): the intentionally empty Room 12→11 downgrade may fail schema validation; documented nullable additive columns are a mitigating consideration.
- F-094 (Medium, confirmed): concurrent scheduled-task read-modify-write operations can lose task/run-record updates and race alarm state.
- F-095 (Low, confirmed): provider debug capabilities advertise Anthropic custom base URLs while provider creation rejects them.

## Latest verifier result after batch-25

```text
Files Audited / Total = 217 / 3870 = 5.6%
Lines Audited / Total = 87194 / 2217195 = 3.9%
VERIFY FAILED: 5427 issue(s)
```

The remaining verifier failures are `PENDING` review ranges. Batch-25 changes remain limited to `docs/audit-zero/`; no GitHub Actions were run.
