# Batch 09 — Attachments XML, Backup pipeline and Google Drive (rclone) destinations

## نطاق القراءة والتتبع

قُرئ كاملًا: `AttachmentMetadataXml.kt` (28)، `BackupRun.kt` (190)، `BackupOffloadHandler.kt` (107)، `RestoreRecovery.kt` (99)، `ExportResume.kt` (113)، `AndroidRestoreRecovery.kt` (161)، `BackupHints.kt` (20)، `BackupLabels.kt` (18)، `BackupResumeActions.kt` (47)، `BackupViewModel.kt` (1010، نطاقا ledger). تتبعت المستدعين/المتصلين: `AppNavigation.kt`, `BackupAndRestoreScreen.kt`, `BackupExporter.kt`, `BackupImporter.kt`, `BackupRestoreFiles.kt`, `BackupZip.kt`, `BackupHistory.kt`, `RcloneChunkedUpload.kt`, `RcloneRemoteStore.kt`, `RcloneBridge.kt`.

ملاحظة Google Drive OAuth: لا يوجد كود Drive OAuth مخصص في Android؛ Drive destination يُضاف كـrclone remote (rclone يدير OAuth/refresh token بنفسه)، لذا يغطيه F-041/F-048 من جهة الاستخدام. التنفيذ المضمّن لـrclone (Go) غير موجود في هذا checkout فلم يُقرأ.

## ملفات سليمة مُفحصة بالكامل

- `AttachmentMetadataXml.kt`: escapes `& < > " ' \t \n \r`, drops non-XML-1.0 code points, advances by code point (surrogate pairs)؛ سليم.
- `RestoreRecovery.kt`: journal بالاسم لا بالمسار، snapshot→rename ذري، recover idempotent من snapshot ثابت، رفض symlink وcontainment؛ سليم.
- `ExportResume.kt`: regex على runId وcategory، canonical containment، SHA-256 للبيانات المحفوظة، atomic move، index truncate+verify؛ سليم.
- `AndroidRestoreRecovery.kt`: أهداف ثابتة داخل filesDir، قفل، ProviderRecoveryTarget عبر rows JSON داخل transaction وسيطة schema-change check؛ سليم (قراءة فقط لـprovider.db).
- `BackupHints.kt` / `BackupLabels.kt` / `BackupResumeActions.kt`: سليم.
- `BackupRun.kt`: منطق التاريخ/الحذف المحلي بعد نجاح كل الأهداف سليم؛ F-041/F-049 فقط.
- `BackupOffloadHandler.kt`: parsing، حد 1..100 للسجل، envelopes؛ سليم (runBlocking مقصود على خيط offload).
- `BackupViewModel.kt` / `BackupImporter.kt` / `RcloneChunkedUpload.kt`: F-042..F-048؛ traversal (`BackupZip.safeResolve`) وchat newer-wins سليمان.

## F-041 — High — confirmed — sandbox-triggered backup exports unencrypted provider credentials to enabled remotes

**الملف والسطور:** `BackupRun.kt:88-106`.

**المقتطف الحرفي:**

```kotlin
        try {
            note(app.getString(R.string.nm_backup_run_started))
            val summary = BackupExporter(app, AppDatabase.getInstance(app)).export(
                BackupExporter.Options(
                    categories = choices.categories,
                    maxFileBytes = choices.maxFileBytes,
                    chatFiles = choices.chatFiles,
                    includeCredentials = true,
                    passphrase = null,
                ),
            ) { line -> note(line) }

            val outcomes = deliver(app, summary.packageFile, summary.backupId, choices.destinations, ::note)
            outcomes.forEach {
                note(
                    if (it.succeeded) "Delivered to ${it.name}" else "Delivery to ${it.name} failed: ${it.detail}",
                    problem = !it.succeeded,
                )
            }
```

**التحليل وسيناريو الفشل:** `nanomuse-backup run` (offload handler -> BackupRun.run) exports with includeCredentials=true and passphrase=null: secrets.json (provider keys, env values) is written UNENCRYPTED (BackupExporter.kt:117-121,182-183,652-658) and delivered to every enabled rclone destination, including Google Drive. Any agent turn or sandbox script can therefore push all provider secrets and OAuth-backed rclone destinations with one command, no UI confirmation. The page refuses encryption without a passphrase but the offload path accepts unencrypted credentials silently.

**الإصلاح المقترح دون تنفيذ:** Refuse includeCredentials when no passphrase is supplied on the shell path, or require an explicit per-run approval (RiskGate-style) for credential-bearing shell backups.

**المخاطر:** A passphrase cannot be passed via argv safely; the approval must come from the app, not the shell. Keep the page behaviour unchanged.

## F-042 — Medium — confirmed — remove-with-files runs on a screen-scoped ViewModel that is cleared by the pop

**الملف والسطور:** `BackupViewModel.kt:463-482`.

**المقتطف الحرفي:**

```kotlin
    fun removeHistoryRecordWithFiles(id: String) {
        val record = history.records().firstOrNull { it.id == id }
        val name = record?.packageName
        if (record == null || name.isNullOrEmpty()) {
            removeHistoryRecord(id)
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.openminis.app.backup.remote.RcloneRemoteStore(getApplication())
                    store.syncToRclone()
                    val uploader =
                        com.openminis.app.backup.remote.RcloneChunkedUpload(getApplication())
                    for (outcome in record.destinations.filter { it.succeeded }) {
                        val remote = store.remotes.firstOrNull { it.name == outcome.name }
                            ?: continue
                        runCatching { uploader.deletePackage(remote, name) }
                            .onFailure {
                                AppLogger.error(
```

**التحليل وسيناريو الفشل:** AppNavigation.kt:901-904 calls vm.removeHistoryRecordWithFiles(id) then immediately safePopBackStack(); vm is viewModel() scoped to the popped entry (AppNavigation.kt:889-893). onCleared cancels viewModelScope, so the launched deletion is cancelled during the blocking rclone deletePackage (first destination may be deleted, the rest not), and the history record is removed regardless. A RUNNING record removed this way is re-added by the export finalizer (line 424).

**الإصلاح المقترح دون تنفيذ:** Run the deletion in an app-scoped job (or await it before popping), pass an immutable snapshot of the record, and reject removal of RUNNING records.

**المخاطر:** Network deletion keeps the screen; use stable id + idempotent deletePackage.

## F-043 — Medium — confirmed — file-category restore replaces newer device files while the UI promises newer-only merge

**الملف والسطور:** `BackupImporter.kt:607-630`.

**المقتطف الحرفي:**

```kotlin
    private fun importMemory(root: File): CategoryReport {
        val report = CategoryReport(BackupCategory.MEMORY.key)
        val src = File(root, "data/memory")
        if (!src.isDirectory) return report
        val dest = File(context.filesDir, "minis-global/memory").apply { mkdirs() }
        val destRoot = dest.canonicalFile
        for (file in src.walkTopDown().filter { it.isFile }) {
            val rel = file.relativeTo(src).path.replace(File.separatorChar, '/')
            val out = File(dest, rel)
            // Same containment rule as the blob path: `data/memory` names come
            // from inside the package too.
            val parent = out.parentFile?.let { it.mkdirs(); it.canonicalFile }
            if (parent == null || !(parent.path == destRoot.path ||
                    parent.path.startsWith(destRoot.path + File.separator))
            ) {
                report.rejectedPaths += 1
                continue
            }
            file.copyTo(out, overwrite = true)
            report.filesWritten += 1
            report.bytesWritten += file.length()
        }
        return report
    }
```

**التحليل وسيناريو الفشل:** The restore screen says existing items are replaced only when the backup copy is newer (chats do implement newer updatedAt wins), but shared files, skills, memory (this excerpt) and mcp_servers.json are copied with overwrite=true regardless of timestamps: restoring an old package silently rolls back newer shared files, skills, memory and MCP configuration.

**الإصلاح المقترح دون تنفيذ:** Enforce a documented conflict policy per category (newer-wins needs per-entry mtime/hash metadata; otherwise require explicit replace confirmation).

**المخاطر:** Packages lack per-entry version metadata; skipping all existing files would block legitimate restores.

## F-044 — Medium — confirmed — legacy chunked downloads ignore the cancel flag

**الملف والسطور:** `RcloneChunkedUpload.kt:595-629`.

**المقتطف الحرفي:**

```kotlin
        if (!pkg.isChunked) {
            downloadWholeFile(pkg, remote, destination, cancelFlag, onProgress)
            return
        }

        val listing = RcloneBridge.rpc(
            "operations/list", mapOf("fs" to remote.fsSpec, "remote" to pkg.key)
        ).optJSONArray("list")
        val names = (0 until (listing?.length() ?: 0))
            .mapNotNull { listing?.optJSONObject(it)?.optString("Name") }
            .filter { it.isNotEmpty() }
            .sorted()
        if (names.size != pkg.partCount) {
            throw UploadException(
                "Expected ${pkg.partCount} parts but found ${names.size} — the upload is incomplete."
            )
        }

        val scratch = File(context.cacheDir, "minis-dl-${pkg.displayName}").apply { mkdirs() }
        try {
            destination.outputStream().buffered().use { out ->
                var written = 0L
                for (name in names) {
                    RcloneBridge.rpc(
                        "operations/copyfile",
                        mapOf(
                            "srcFs" to remote.fsSpec, "srcRemote" to "${pkg.key}/$name",
                            "dstFs" to scratch.absolutePath, "dstRemote" to name,
                        ),
                    )
                    val local = File(scratch, name)
                    local.inputStream().buffered().use { it.copyTo(out) }
                    written += local.length()
                    local.delete() // one part on disk at a time
                    onProgress?.invoke(Progress(written, pkg.size))
```

**التحليل وسيناريو الفشل:** download() forwards cancelFlag only to downloadWholeFile; the chunked branch loops blocking copyfile RPCs and local copies without checking it. Cancel on a legacy .minis-parts package sets a flag nobody reads, the transfer keeps running, and the package can still become pending after the user stopped it.

**الإصلاح المقترح دون تنفيذ:** Check the flag before and between each part, and suppress the follow-up open once cancellation is accepted.

**المخاطر:** Blocking per-part RPC cleanup must finish before deleting partial files.

## F-045 — Medium — confirmed — decrypted restore scratch (including secrets.json) is left in cacheDir

**الملف والسطور:** `BackupImporter.kt:797-815`.

**المقتطف الحرفي:**

```kotlin
    private fun decryptMembers(root: File, keys: BackupCrypto.Keys): File {
        val work = File(context.cacheDir, "restore-work").apply {
            deleteRecursively(); mkdirs()
        }
        val base = root.canonicalFile
        for (file in base.walkTopDown().filter { it.isFile }) {
            val rel = file.relativeTo(base).path.replace(File.separatorChar, '/')
            val out = File(work, rel.removeSuffix(".enc")).apply { parentFile?.mkdirs() }
            if (rel.endsWith(".enc")) {
                val logical = rel.removeSuffix(".enc")
                val key = if (logical == "secrets.json") keys.secretsKey else keys.dataKey
                // AAD binds to the name the member ships under, `.enc` included.
                BackupCrypto.decryptFile(file, out, key, rel)
            } else {
                file.copyTo(out, overwrite = true)
            }
        }
        return work
    }
```

**التحليل وسيناريو الفشل:** decryptMembers writes every member of an encrypted package in plaintext to cacheDir/restore-work (secrets.json included). BackupViewModel.startRestore deletes only pending.extractedRoot after success; restore-work is never deleted afterwards, so API credentials stay in app cache until the next encrypted restore recreates it.

**الإصلاح المقترح دون تنفيذ:** Return the scratch dir as an owned restore resource and delete it in a finally covering success, failure and cancellation.

**المخاطر:** Deletion must run after all readers finish and off Main.

## F-046 — Low — confirmed — restore cancellation is reported as a restore failure

**الملف والسطور:** `BackupViewModel.kt:951-968`.

**المقتطف الحرفي:**

```kotlin
                    BackupImporter(getApplication(), db).import(
                        pending.extractedRoot,
                        BackupImporter.Options(categories = cats, passphrase = passphrase),
                        onProgress = { line -> _statusText.value = line },
                        onCount = { _restoreProgress.value = it },
                    )
                }
                _report.value = report
                _restoreProgress.value = null
                _pending.value?.extractedRoot?.deleteRecursively()
                _pending.value = null
                _statusText.value = null
            } catch (e: Exception) {
                AppLogger.error(TAG, "[Restore] failed: ${e.message}")
                _errorText.value = e.message ?: "Restore failed."
                _statusText.value = null
            } finally {
                _isRunning.value = false
```

**التحليل وسيناريو الفشل:** If the scope is cancelled after category writes committed but before withContext returns, CancellationException is caught by the generic handler, shown as "Restore failed", and _pending is kept, misreporting an applied restore. Similar generic catches exist in list/load paths of this file.

**الإصلاح المقترح دون تنفيذ:** Add a CancellationException branch that rethrows after cleanup.

**المخاطر:** Restore is not transactional across categories; do not relabel committed work as not restored.

## F-047 — Medium — confirmed — upload-progress callback races the shared log list and can persist RUNNING after terminal

**الملف والسطور:** `BackupViewModel.kt:426-441`.

**المقتطف الحرفي:**

```kotlin
                _isRunning.value = false
            }
        }
    }

    /**
     * Write the in-flight record so the history list reflects it live.
     *
     * Cheap enough per progress line (one small JSON file), and the alternative
     * — updating only at the end — is what left a running backup invisible in
     * the very list that exists to report it.
     */
    private fun publishRunning(base: BackupHistory.Record, log: List<BackupHistory.LogEntry>) {
        val snapshot = base.copy(log = log.toList())
        history.upsert(snapshot)
        _historyRecords.value = history.records()
```

**التحليل وسيناريو الفشل:** deliverToRemotes passes a callback that does note(log.add)/publishRunning(record, log); RcloneChunkedUpload invokes it from a separate progress Thread, while the caller also invokes it. log is a plain ArrayList: concurrent add/toList can lose entries or throw, and a late callback can upsert a RUNNING snapshot after the finally wrote the terminal record.

**الإصلاح المقترح دون تنفيذ:** Serialize progress consumption (conflated channel or single thread) and stop/await the producer before the terminal upsert.

**المخاطر:** Unbounded queues grow; coalesce progress lines.

## F-048 — Medium — confirmed — Stop Backup does not reach delivery: cancellation is only observed after all uploads

**الملف والسطور:** `BackupViewModel.kt:302-316`.

**المقتطف الحرفي:**

```kotlin
                        publishRunning(record, log)
                    }
                }

                // Deliver to every enabled rclone remote. Failures are surfaced
                // but do NOT discard the local package — the user can still
                // Share / Save it, and re-run delivery later. Mirrors iOS's
                // "package is ready even if a destination failed" behaviour.
                val outcomes = withContext(Dispatchers.IO) {
                    deliverToRemotes(summary.packageFile, summary.backupId) { line ->
                        _statusText.value = line
                        note(line)
                        publishRunning(record, log)
                    }
                }
```

**التحليل وسيناريو الفشل:** stopExport() cancels exportJob while the coroutine is inside withContext(IO) delivery; there is no ensureActive between destinations and uploader.upload is called without a cancellation predicate, so every enabled remote (e.g. Google Drive) keeps uploading after Stop; cancellation is observed only on return at line 317.

**الإصلاح المقترح دون تنفيذ:** Pass a predicate tied to the export job into uploader.upload and check it between destinations.

**المخاطر:** Aborted transfers leave partial remote objects; never record them as succeeded.

## F-049 — Low — confirmed — BackupRun.run swallows coroutine cancellation and records FAILED

**الملف والسطور:** `BackupRun.kt:119-145`.

**المقتطف الحرفي:**

```kotlin
            record = record.copy(
                backupId = summary.backupId,
                finishedAt = System.currentTimeMillis(),
                status = if (failed.isEmpty() && summary.skippedFiles == 0) {
                    BackupHistory.Status.SUCCEEDED
                } else {
                    BackupHistory.Status.COMPLETED_WITH_ISSUES
                },
                totalBytes = summary.totalBytes,
                skippedFiles = summary.skippedFiles,
                skippedEntries = summary.skippedPaths.map { BackupHistory.SkippedEntry(it.path, it.size) },
                packageName = summary.packageFile.name,
                destinations = outcomes,
                log = log.toList(),
            )
        } catch (e: Exception) {
            AppLogger.error(TAG, "[Backup] run failed: ${e.message}")
            log.add(BackupHistory.LogEntry(System.currentTimeMillis(), e.message ?: "Backup failed.", true))
            record = record.copy(
                finishedAt = System.currentTimeMillis(),
                status = BackupHistory.Status.FAILED,
                errorMessage = e.message,
                log = log.toList(),
            )
        } finally {
            history.upsert(record)
        }
```

**التحليل وسيناريو الفشل:** The generic catch around export/delivery also catches CancellationException (process shutdown, scope cancel), logs it as a failed run and returns a FAILED record instead of propagating cancellation; a cancelled runBlocking caller in the offload handler waits for the record anyway.

**الإصلاح المقترح دون تنفيذ:** Rethrow CancellationException after writing the terminal history record.

**المخاطر:** Do not leave a RUNNING record behind on cancellation.

## النتيجة

F-041, F-042, F-043, F-044, F-045, F-046, F-047, F-048, F-049. كل `ChatGPT_CrossCheck = PENDING`.
