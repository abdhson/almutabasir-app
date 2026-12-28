package com.openminis.app.backup

import com.openminis.app.logging.AppLogger
import java.io.File
import java.util.UUID

/**
 * Writes a package's file tree back onto the device.
 *
 * Split out of the importer because the two rules it enforces are the ones with
 * teeth, and they must apply identically to every category rather than being
 * re-stated per call site.
 */
object BackupRestoreFiles {

    private const val TAG = "Restore"

    data class Result(
        var written: Int = 0,
        var bytes: Long = 0,
        /**
         * Index entries whose content blob is MISSING from the package.
         *
         * The export is only a snapshot to the extent its cut-off holds: a file
         * recorded in files.index between the index pass and the blob copy can
         * be referenced and then never stored. This used to be worth a silent
         * skip; it is not. The file simply never appears and the restore still
         * reports success, which is the one outcome a backup tool must never
         * produce. Counted and surfaced instead (iOS review S7).
         */
        var missingBlobs: Int = 0,
        /** §3.4 tombstones — the export excluded these by the size cap. */
        var sizeSkippedInPackage: Int = 0,
        /** Tombstones for files that were not downloaded on the source device. */
        var notDownloadedInPackage: Int = 0,
        /** Entries refused because their path escaped the category root. */
        var rejectedPaths: Int = 0,
        /** Existing local files kept because the package did not prove it was newer. */
        var preservedExisting: Int = 0,
    )

    /**
     * Restore every [fileIndex] entry belonging to [category].
     *
     * @param destinationFor maps a package-relative logical path to its
     *   destination on this device, or null to ignore the entry.
     * @param containmentRoot every write must land inside this directory.
     */
    fun restore(
        packageRoot: File,
        fileIndex: List<BackupFileIndexEntry>,
        category: BackupCategory,
        containmentRoot: File,
        destinationFor: (String) -> File?,
    ): Result {
        val result = Result()
        val root = containmentRoot.canonicalFile

        for (entry in fileIndex) {
            if (entry.category != category.key) continue

            // Tombstones carry no content by design — counted, never written.
            if (entry.skipped != null) {
                when (entry.skipped) {
                    "size" -> result.sizeSkippedInPackage += 1
                    "not_downloaded" -> result.notDownloadedInPackage += 1
                    else -> result.sizeSkippedInPackage += 1
                }
                continue
            }

            val dest = destinationFor(entry.path) ?: continue

            // Path traversal via index CONTENT.
            //
            // `entry.path` comes from files.index.jsonl INSIDE the package,
            // which is attacker-controlled whenever a user restores a file
            // someone sent them — and this feature exists to accept packages
            // shared over messaging apps and Files. The ZIP extractor's own
            // traversal guard does NOT cover this: the archive's entry names
            // are all benign (`blobs/<xx>/<sha>`), and the malicious path lives
            // in the index content, not in an entry name.
            //
            // Checked on the canonical path, which is what the filesystem will
            // actually use.
            if (!isContained(dest, root)) {
                AppLogger.error(TAG, "[Restore] REJECTED path escaping its category root: ${entry.path}")
                result.rejectedPaths += 1
                continue
            }

            if (entry.isDirectory == true) {
                dest.mkdirs()
                continue
            }
            if (dest.exists() && !isSourceProvenNewer(entry.modifiedAt, dest.lastModified())) {
                result.preservedExisting += 1
                continue
            }
            val sha = entry.sha256 ?: continue
            val blob = File(File(File(packageRoot, "blobs"), sha.take(2)), sha)
            if (!blob.isFile) {
                AppLogger.info(
                    TAG,
                    "[Restore] index references a blob not in the package: ${entry.path} sha=${sha.take(12)}"
                )
                result.missingBlobs += 1
                continue
            }

            dest.parentFile?.mkdirs()
            if (writeViaStagedSwap(blob, dest, entry.path, entry.modifiedAt)) {
                result.written += 1
                result.bytes += entry.size
            }
        }
        return result
    }

    /** How one file is moved onto another; injectable so the failure paths are testable. */
    internal fun interface FileMover {
        fun move(from: File, to: File): Boolean
    }

    private val systemMover = FileMover { from, to -> from.renameTo(to) }

    /**
     * Copy to a sibling temp file, then move it over the destination.
     *
     * NOT delete-then-copy. That pair leaves the user's existing file
     * NON-EXISTENT for the whole duration of the copy, so a process kill in
     * that window deletes it permanently with nothing written back — and the
     * window is entered once per file. Merge idempotency does not help a file
     * that was deleted and never rewritten. A rename within one filesystem is
     * atomic, so the destination is either the old bytes or the new ones, never
     * missing (iOS review I2).
     *
     * Wave 3 closed the last hole in that story: the cross-filesystem fallback
     * used to `dest.delete()` and then retry the move. If the retry failed —
     * a full disk, a name the filesystem rejects, a file locked by another
     * process — the user's file was GONE, replaced by nothing. The fallback now
     * moves the old file ASIDE first (a rename, so its bytes are never
     * rewritten), puts the new file in place, and only then deletes the
     * aside copy. If the second move fails, the old file is moved back; if
     * even that fails, the aside copy is left on disk and named in the log
     * rather than deleted. At every exit the old bytes exist somewhere.
     */
    internal fun writeViaStagedSwap(
        source: File,
        dest: File,
        logicalPath: String,
        sourceModifiedAt: Long? = null,
        mover: FileMover = systemMover,
    ): Boolean {
        val token = UUID.randomUUID()
        val staged = File(dest.parentFile, ".restore-$token.tmp")
        return try {
            source.copyTo(staged, overwrite = true)
            // A directory where the package wants a file is a conflict the
            // restore must REPORT, not resolve: parking it aside would move the
            // user's directory (and everything under it) out of the way on the
            // strength of a package entry. Fail this file so the category rolls
            // back with the tree untouched.
            if (dest.isDirectory) throw BackupException("destination is a directory: $logicalPath")
            if (!mover.move(staged, dest)) {
                // Rename can fail across filesystems or when the destination is
                // a non-empty directory. Move the old file aside instead of
                // deleting it: a rename keeps every byte, and the copy is still
                // on disk if the second move fails too.
                var parked: File? = null
                if (dest.exists()) {
                    val candidate = File(dest.parentFile, ".restore-$token.bak")
                    if (!mover.move(dest, candidate)) {
                        throw BackupException("cannot set aside $logicalPath")
                    }
                    parked = candidate
                }
                if (!mover.move(staged, dest)) {
                    val kept = parked
                    if (kept != null && !mover.move(kept, dest)) {
                        // Both moves failed. The parked file holds the ONLY copy
                        // of what the user had, so it stays on disk.
                        AppLogger.error(
                            TAG,
                            "[Restore] could not restore $logicalPath; the previous file is " +
                                "kept as ${kept.name}",
                        )
                    }
                    throw BackupException("cannot finalise $logicalPath")
                }
                parked?.let { replaced ->
                    if (!replaced.delete()) {
                        AppLogger.warning(
                            TAG,
                            "[Restore] replaced $logicalPath but could not remove ${replaced.name}",
                        )
                    }
                }
            }
            sourceModifiedAt?.takeIf { it > 0 }?.let { dest.setLastModified(it) }
            true
        } catch (e: Exception) {
            AppLogger.error(TAG, "[Restore] failed to write $logicalPath: ${e.message}")
            staged.delete()
            false
        }
    }

    /**
     * Restore a plain package member (memory/MCP) with the same conflict policy
     * and staged replacement as blob-backed files. Existing files survive when
     * either timestamp is absent, unknown, or tied.
     */
    internal fun writeStandaloneIfNewer(
        source: File,
        dest: File,
        containmentRoot: File,
        logicalPath: String,
        sourceModifiedAt: Long?,
    ): StandaloneWriteResult {
        val root = containmentRoot.canonicalFile
        if (!isContained(dest, root)) {
            AppLogger.error(TAG, "[Restore] REJECTED path escaping its category root: $logicalPath")
            return StandaloneWriteResult.REJECTED_PATH
        }
        if (!source.isFile) return StandaloneWriteResult.FAILED
        if (dest.exists() && !isSourceProvenNewer(sourceModifiedAt, dest.lastModified())) {
            return StandaloneWriteResult.PRESERVED_EXISTING
        }
        dest.parentFile?.mkdirs()
        return if (writeViaStagedSwap(source, dest, logicalPath, sourceModifiedAt)) {
            StandaloneWriteResult.WRITTEN
        } else {
            StandaloneWriteResult.FAILED
        }
    }

    internal enum class StandaloneWriteResult { WRITTEN, PRESERVED_EXISTING, REJECTED_PATH, FAILED }

    private fun isSourceProvenNewer(sourceModifiedAt: Long?, destinationModifiedAt: Long): Boolean =
        sourceModifiedAt != null && sourceModifiedAt > 0 &&
            destinationModifiedAt > 0 && sourceModifiedAt > destinationModifiedAt

    /**
     * True when [candidate] resolves inside [root].
     *
     * Canonicalises both sides so `..` segments and symlinks are resolved the
     * way the kernel will resolve them. The parent is canonicalised when the
     * candidate does not exist yet, since a non-existent path has no canonical
     * form of its own on every filesystem.
     */
    private fun isContained(candidate: File, root: File): Boolean = runCatching {
        val rootPath = root.canonicalPath
        val target = if (candidate.exists()) {
            candidate.canonicalFile
        } else {
            File(candidate.parentFile?.canonicalFile ?: return false, candidate.name)
        }
        val path = target.path
        path == rootPath || path.startsWith(rootPath + File.separator)
    }.getOrDefault(false)
}
