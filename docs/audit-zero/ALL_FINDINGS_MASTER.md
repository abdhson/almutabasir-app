# ALL_FINDINGS_MASTER

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| Z-01 | Medium | suspected | OAuthManager.kt:164-176 | GlobalScope around OAuth exchange | PENDING |
| Z-02 | Medium | suspected | XAIOAuthManager.kt:543-553 | GlobalScope dismissal timer | PENDING |
| Z-03 | Medium | suspected | ChatViewModel.kt:894-907 | Supervisor result forced unwrap | PENDING |
| Z-04 | Medium | suspected | ProviderRepository.kt:259,575,1642+ | runBlocking around provider I/O | PENDING |
| Z-05 | Medium | suspected | ChatViewModel.kt:4118+,4328+,4449+ | session diagnostics through println | PENDING |
| Z-06 | Medium | suspected | BrowserActionInput.kt:41-85 | broad parse failure swallowing | PENDING |
| Z-07 | Medium | suspected | PersistentShell.kt:445-468 | reader error becomes exit -1 | PENDING |
| Z-08 | Medium | suspected | ExecutionCoordinator.kt:112+,174+ | session/path diagnostics | PENDING |
| Z-09 | Low | suspected | ToolJsonRepair.kt:117-125 | catches Throwable | PENDING |
| Z-10 | Low | improvement | Compose files listed in prior report | Static English UI strings | PENDING |

No finding is marked cross-checked until the corresponding source ranges are reread in a completed deep-review batch.

## Findings added by batch-01

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-001 | High | confirmed | OAuthManager.kt:164-184 | callback accepts missing OAuth state | PENDING |
| F-002 | High | confirmed | XAIOAuthManager.kt:493-501 | xAI callback accepts missing expected state | PENDING |
| F-003 | Medium | suspected | XAIOAuthManager.kt:528-575 | GlobalScope dismissal timer is not cancellable by login generation | PENDING |
| F-004 | Low | suspected | ToolJsonRepair.kt:120-124 | catches Throwable for JSON parse repair | PENDING |
| F-005 | Medium | suspected | BrowserActionInput.kt:53-87 | broad parse catch loses field-level reason | PENDING |

## Findings added by batch-02

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-006 | Medium | confirmed | ProviderRepository.kt:504-535,537-592,1642-1716 | runBlocking and blocking persistence can run on caller/UI paths | PENDING |
| F-007 | High | confirmed | ProviderRepository.kt:2589-2617; ProviderDetailScreen.kt:1041-1073 | provider export shares API/OAuth credentials through ACTION_SEND | PENDING |

## Findings added by batch-03

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-008 | Medium | suspected | PersistentShell.kt:425-468,527-568 | pendingCallback can race reader completion with cancellation/timeout/stop | PENDING |
| F-009 | Medium | confirmed | ExecutionCoordinator.kt:98-165,270-303 | removing a session mutex during an active command breaks per-session serialization | PENDING |

## Findings added by batch-04

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-010 | High | confirmed | RootfsManager.kt:496-516 | tar extraction joins untrusted entry names without containment validation, allowing traversal outside rootfs | PENDING |
| F-011 | Medium | suspected | PRootKernel.kt:890-938 | read-only mount shell wrappers inspect only absolute argv paths and can be bypassed with relative targets | PENDING |

## Findings added by batch-05

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-012 | High | confirmed | ShellExecutor.kt:27-29,142-187,202-210 | global currentProcess lets concurrent commands destroy or clear the wrong process | PENDING |
| F-013 | High | confirmed | ShellExecutor.kt:141-189 | broad Exception catch swallows coroutine cancellation and returns an error result | PENDING |
| F-014 | Medium | confirmed | TerminalSession.kt:123-135,174-193 | start is not guarded during BOOTING, allowing concurrent PTYs to overwrite fd/pid state | PENDING |

## Findings added by batch-06

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-015 | Medium | confirmed | FileReadTool.kt:96-113 | file_read loads the whole file before applying max_length, risking heap exhaustion on large text files | PENDING |
| F-016 | Medium | suspected | FileWriteTool.kt:111-115; FileEditTool.kt:88-118 | read-modify-write and direct truncating writes are non-atomic and can lose concurrent updates | PENDING |
| F-017 | Low | improvement | FileEditTool.kt:118-123 | edit result reports UTF-16 char length as bytes | PENDING |

## Findings added by batch-07

| id | severity | status | file:lines | summary | ChatGPT_CrossCheck |
|---|---|---|---|---|---|
| F-018 | Medium | confirmed | BrowserUseManager.kt:174,848-880,1509-1536 | single navigationDeferred slot lets concurrent navigations strand the earlier caller | PENDING |
| F-019 | Medium | confirmed | BrowserUseManager.kt:182-194,1234-1261,1369-1393 | shared asyncJsDeferred lets concurrent execute_js/fetch swap or lose results | PENDING |
| F-020 | Medium | suspected | BrowserUseManager.kt:185-234,1236-1255 | __minis__ JS bridge is reachable by any loaded page and can forge tool results | PENDING |
| F-021 | Medium | suspected | BrowserUseManager.kt:1123-1128 | click/type guard fails open when element description fails outside unattended mode | PENDING |

