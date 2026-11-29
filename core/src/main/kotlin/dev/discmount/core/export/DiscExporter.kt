// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.core.export

import dev.discmount.core.DiscEntry
import dev.discmount.core.DiscFileSystem
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CancellationException

/** IDs are opaque. Implementors must only create new children inside the chosen root. */
interface ExportStorage {
    val root: String
    fun availableBytes(): Long?
    fun children(parent: String): List<ExportDocument>
    fun create(parent: String, name: String, directory: Boolean): String
    fun displayName(id: String): String
    fun write(file: String): OutputStream
    fun read(file: String): InputStream
    fun size(file: String): Long?
    fun delete(file: String): Boolean
}

data class ExportDocument(val id: String, val name: String)
enum class ExportVerification { SIZE, SHA256 }
enum class ExportReason(val stopsExport: Boolean = false) {
    COLLISION, RENAMED, UNSAFE, SOURCE_CHANGED(true), USB_DISCONNECTED(true), DRIVE_UNRESPONSIVE(true),
    UNSUPPORTED, LIMIT, SPACE, SIZE, HASH, READBACK, IO, CANCELLED,
}
class ExportException(val reason: ExportReason, val detail: String = "", cause: Throwable? = null) :
    IOException(detail, cause)

data class ExportProgress(
    val path: String,
    val checking: Boolean,
    val filesProcessed: Int,
    val totalFiles: Int,
    val bytesWritten: Long,
    val totalBytes: Long,
    val bytesPerSecond: Double?,
    val secondsLeft: Long?,
)

data class ExportIssue(val path: String, val reason: ExportReason, val detail: String = "", val partial: String? = null)
data class ExportReport(
    val verification: ExportVerification,
    val successfulFiles: Int,
    val successfulDirectories: Int,
    val skipped: Int,
    val errors: Int,
    val cancelled: Boolean,
    val bytesVerified: Long,
    val issues: List<ExportIssue>,
    val omittedIssues: Int,
    val renamed: Int = 0,
)

class ExportPlan internal constructor(
    internal val entries: List<PlannedEntry>,
    val files: Int,
    val bytes: Long,
)
internal data class PlannedEntry(val entry: DiscEntry, val children: List<PlannedEntry> = emptyList())

class DiscExporter(
    private val source: DiscFileSystem,
    private val checkpoint: () -> Unit = {},
    private val confirmSource: () -> Unit = checkpoint,
) {
    /** Null selection means the contents of the given directory, excluding the directory itself. */
    fun plan(directory: String = "/", selection: Set<String>? = null): ExportPlan {
        var count = 0
        var files = 0
        var bytes = 0L
        val seen = HashSet<String>()
        fun scan(parent: String, selected: Set<String>?, depth: Int): List<PlannedEntry> {
            checkpoint()
            if (depth > 64) throw ExportException(ExportReason.LIMIT, parent)
            val names = HashSet<String>()
            val children = source.list(parent).filter { selected == null || it.path in selected }
            if (selected != null && children.mapTo(HashSet()) { it.path } != selected) {
                throw ExportException(ExportReason.SOURCE_CHANGED, parent)
            }
            return children.map { entry ->
                checkpoint()
                if (++count > 100_000) throw ExportException(ExportReason.LIMIT, parent)
                val expected = "${parent.trimEnd('/')}/${entry.name}"
                if (!safeComponent(entry.name) || entry.path != expected) {
                    throw ExportException(ExportReason.UNSAFE, entry.path)
                }
                if (!seen.add(entry.path) || !names.add(nameKey(entry.name))) {
                    throw ExportException(ExportReason.COLLISION, entry.path)
                }
                if (entry.isDirectory) {
                    PlannedEntry(entry, scan(entry.path, null, depth + 1))
                } else {
                    if (entry.size < 0 || Long.MAX_VALUE - bytes < entry.size) {
                        throw ExportException(ExportReason.SIZE, entry.path)
                    }
                    bytes += entry.size
                    files++
                    PlannedEntry(entry)
                }
            }
        }
        if (!directory.startsWith('/') || (directory != "/" && directory.drop(1).split('/').any { !safeComponent(it) })) {
            throw ExportException(ExportReason.UNSAFE, directory)
        }
        val entries = scan(directory, selection, 0)
        checkpoint()
        return ExportPlan(entries, files, bytes)
    }

    fun copy(
        plan: ExportPlan,
        storage: ExportStorage,
        verification: ExportVerification,
        onCapacity: (Long?) -> Unit = {},
        onProgress: (ExportProgress) -> Unit = {},
    ): ExportReport {
        var successfulFiles = 0
        var successfulDirectories = 0
        var skipped = 0
        var renamed = 0
        var errors = 0
        var cancelled = false
        var verified = 0L
        var written = 0L
        var processed = 0
        var omitted = 0
        val issues = mutableListOf<ExportIssue>()
        val createdIds = HashSet<String>()
        val buffer = ByteArray(256 * 1024)
        val initialTime = System.nanoTime()
        var lastUpdate = initialTime
        var lastBytes = 0L
        var speed = 0.0

        fun issue(item: ExportIssue) {
            if (issues.size < 200 || item.partial != null || item.reason.stopsExport) issues += item
            else omitted++
        }

        fun progress(path: String, checking: Boolean = false, force: Boolean = false) {
            val now = System.nanoTime()
            val interval = (now - lastUpdate) / 1e9
            if (interval >= 0.5) {
                val sample = (written - lastBytes) / interval
                speed = if (speed == 0.0) sample else speed * 0.7 + sample * 0.3
                lastUpdate = now
                lastBytes = written
            } else if (!force) return
            val remaining = (plan.bytes - written).coerceAtLeast(0)
            val eta = if (errors == 0 && skipped == 0 && speed > 0 && now - initialTime >= 2_000_000_000L && !checking) {
                (remaining / speed).toLong()
            } else null
            onProgress(ExportProgress(path, checking, processed, plan.files, written, plan.bytes, speed.takeIf { it > 0 }, eta))
        }

        fun skipTree(node: PlannedEntry) {
            skipped++
            if (!node.entry.isDirectory) processed++
            node.children.forEach(::skipTree)
        }

        fun walk(parent: String, relativeParent: String, nodes: List<PlannedEntry>) {
            if (nodes.isEmpty()) return
            checkpoint()
            val existing = storage.children(parent)
            val names = existing.mapTo(HashSet()) { nameKey(it.name) }
            val sourceNames = nodes.mapTo(HashSet()) { nameKey(it.entry.name) }
            val ids = existing.mapTo(HashSet()) { it.id }
            for (node in nodes) {
                checkpoint()
                val entry = node.entry
                val requestedName = reserveName(entry, names, sourceNames)
                if (requestedName == null) {
                    issue(ExportIssue(relativeParent + entry.name, ExportReason.COLLISION))
                    skipTree(node)
                    continue
                }
                val path = relativeParent + requestedName
                var createdId: String? = null
                var actualName = requestedName
                try {
                    val id = storage.create(parent, requestedName, entry.isDirectory)
                    if (id == parent || id == storage.root || !ids.add(id) || !createdIds.add(id)) {
                        throw ExportException(ExportReason.COLLISION)
                    }
                    createdId = id
                    actualName = storage.displayName(id)
                    names.add(nameKey(actualName))
                    if (actualName != requestedName) throw ExportException(ExportReason.COLLISION, actualName)
                    if (entry.isDirectory) {
                        successfulDirectories++
                        createdId = null
                    } else {
                        confirmSource()
                        progress(path, force = true)
                        val digest = if (verification == ExportVerification.SHA256) MessageDigest.getInstance("SHA-256") else null
                        source.open(entry.path).use { file ->
                            if (file.size != entry.size) throw ExportException(ExportReason.SIZE, "${file.size} / ${entry.size}")
                            storage.write(id).use { output ->
                                var position = 0L
                                while (position < entry.size) {
                                    checkpoint()
                                    val requested = minOf(buffer.size.toLong(), entry.size - position).toInt()
                                    val n = file.read(position, buffer, 0, requested)
                                    if (n <= 0 || n > requested) throw ExportException(ExportReason.SIZE, "$position / ${entry.size}")
                                    output.write(buffer, 0, n)
                                    digest?.update(buffer, 0, n)
                                    position += n
                                    written += n
                                    progress(path)
                                }
                            }
                        }
                        checkpoint()
                        progress(path, checking = true, force = true)
                        val reported = storage.size(id)
                        if (reported != null && reported != entry.size) {
                            throw ExportException(ExportReason.SIZE, "$reported / ${entry.size}")
                        }
                        if (digest != null || reported == null) {
                            verifyReadback(storage, id, entry.size, digest?.digest(), buffer) {
                                progress(path, checking = true)
                            }
                        }
                        confirmSource()
                        verified += entry.size
                        successfulFiles++
                    }
                    if (requestedName != entry.name) {
                        renamed++
                        issue(ExportIssue(entry.path, ExportReason.RENAMED, path))
                    }
                    if (entry.isDirectory) walk(id, "$path/", node.children)
                } catch (e: Exception) {
                    val partial = createdId?.takeUnless { id ->
                        !entry.isDirectory && runCatching { storage.delete(id) }.getOrDefault(false)
                    }?.let { relativeParent + actualName }
                    val problem = e as? ExportException
                    val stopping = e is CancellationException || problem?.reason?.stopsExport == true
                    val reason = problem?.reason ?: if (stopping) ExportReason.CANCELLED else ExportReason.IO
                    if (!stopping || partial != null) issue(ExportIssue(path, reason, e.message.orEmpty(), partial))
                    if (stopping) throw e
                    errors++
                    if (entry.isDirectory) node.children.forEach(::skipTree)
                }
                if (!entry.isDirectory) processed++
            }
        }

        try {
            confirmSource()
            val capacity = storage.availableBytes()
            onCapacity(capacity)
            if (capacity != null && capacity < plan.bytes) throw ExportException(ExportReason.SPACE, "$capacity / ${plan.bytes}")
            walk(storage.root, "", plan.entries)
            confirmSource()
        } catch (_: CancellationException) {
            cancelled = true
        } catch (e: Exception) {
            errors++
            issue(ExportIssue("/", (e as? ExportException)?.reason ?: ExportReason.IO, e.message.orEmpty()))
        }
        return ExportReport(verification, successfulFiles, successfulDirectories, skipped, errors, cancelled, verified, issues, omitted, renamed)
    }

    private fun verifyReadback(
        storage: ExportStorage, id: String, expected: Long, expectedHash: ByteArray?, buffer: ByteArray, tick: () -> Unit,
    ) {
        val digest = expectedHash?.let { MessageDigest.getInstance("SHA-256") }
        try {
            storage.read(id).use { input ->
                var size = 0L
                while (true) {
                    checkpoint()
                    val n = input.read(buffer)
                    if (n == -1) break
                    if (n <= 0) throw ExportException(ExportReason.READBACK)
                    if (n > expected - size) throw ExportException(ExportReason.SIZE, "> $expected")
                    size += n
                    digest?.update(buffer, 0, n)
                    tick()
                }
                if (size != expected) throw ExportException(ExportReason.SIZE, "$size / $expected")
            }
        } catch (e: IOException) {
            if (e is ExportException) throw e
            throw ExportException(ExportReason.READBACK, e.message.orEmpty(), e)
        } catch (e: SecurityException) {
            throw ExportException(ExportReason.READBACK, e.message.orEmpty(), e)
        }
        if (digest != null && !MessageDigest.isEqual(digest.digest(), expectedHash)) {
            throw ExportException(ExportReason.HASH)
        }
    }
}

private fun safeComponent(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it.isISOControl() }

private fun nameKey(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)

private fun reserveName(entry: DiscEntry, occupied: MutableSet<String>, sourceNames: Set<String>): String? {
    if (occupied.add(nameKey(entry.name))) return entry.name
    val dot = entry.name.lastIndexOf('.')
    val split = if (!entry.isDirectory && dot in 1 until entry.name.lastIndex) dot else entry.name.length
    val stem = entry.name.substring(0, split)
    val extension = entry.name.substring(split)
    for (number in 1..10_000) {
        val candidate = "$stem ($number)$extension"
        val key = nameKey(candidate)
        if (key !in sourceNames && occupied.add(key)) return candidate
    }
    return null
}
