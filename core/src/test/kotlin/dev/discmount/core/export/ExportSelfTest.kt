// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.core.export

import dev.discmount.core.DiscEntry
import dev.discmount.core.DiscFile
import dev.discmount.core.DiscFileSystem
import dev.discmount.core.DiscFileSystems
import dev.discmount.core.Extent
import dev.discmount.core.FakeBotDevice
import dev.discmount.core.FileBlockDevice
import dev.discmount.core.scsi.BotTransport
import dev.discmount.core.scsi.ScsiDrive
import dev.discmount.core.scsi.ScsiException
import dev.discmount.core.scsi.ScsiSense
import dev.discmount.core.scsi.UsbProtocolException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

private class FakeDisc(vararg val entries: DiscEntry) : DiscFileSystem {
    override val label = "Test disc"
    override val type = "fake"
    var reader: ((Long, ByteArray, Int, Int) -> Int)? = null
    var sourceCloses = 0
    var highestOffset = 0L
    var closeError = false

    override fun list(path: String) = entries.filter { it.path.substringBeforeLast('/').ifEmpty { "/" } == path }
    override fun stat(path: String) = entries.find { it.path == path }
    override fun locate(path: String) = emptyList<Extent>()
    override fun open(path: String): DiscFile = object : DiscFile {
        override val size = stat(path)!!.size
        override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            check(len <= 256 * 1024 && pos + len <= size)
            highestOffset = maxOf(highestOffset, pos)
            return reader?.invoke(pos, dst, off, len) ?: len
        }
        override fun close() {
            sourceCloses++
            if (closeError) throw IOException("source close failed")
        }
    }
}

private class FakeStorage : ExportStorage {
    data class Item(val parent: String, val name: String, val directory: Boolean) {
        var size = 0L
        val bytes = ByteArrayOutputStream()
    }

    val items = mutableMapOf<String, Item>()
    override val root = ""
    var free: Long? = null
    var reportSize = true
    var storeBytes = true
    var deleteFails = false
    var writeFails = false
    var closeFails = false
    var readFails = false
    var corrupt = false
    var truncate = false
    var onWrite: () -> Unit = {}
    var outputCloses = 0
    var readCount = 0

    override fun availableBytes() = free
    override fun children(parent: String) = items.filterValues { it.parent == parent }
        .map { (id, item) -> ExportDocument(id, item.name) }
    override fun create(parent: String, name: String, directory: Boolean): String {
        val id = "$parent/$name"
        check(id !in items)
        items[id] = Item(parent, name, directory)
        return id
    }
    override fun displayName(id: String) = items.getValue(id).name
    override fun size(file: String) = if (reportSize) items.getValue(file).size else null
    override fun delete(file: String) = !deleteFails && items.remove(file) != null
    override fun read(file: String): ByteArrayInputStream {
        readCount++
        if (readFails) throw IOException("readback unavailable")
        val data = items.getValue(file).bytes.toByteArray()
        if (corrupt) data[0] = (data[0] + 1).toByte()
        return ByteArrayInputStream(data)
    }

    override fun write(file: String): OutputStream = object : OutputStream() {
        val entry = items.getValue(file)
        override fun write(b: Int) = error("Expected block writes")
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (writeFails) throw IOException("write failed")
            val count = if (truncate) len - 1 else len
            entry.size += count
            if (storeBytes) entry.bytes.write(b, off, count)
            onWrite()
        }
        override fun close() {
            outputCloses++
            if (closeFails) throw IOException("close failed")
        }
    }
}

private fun file(path: String, size: Long) = DiscEntry(path.substringAfterLast('/'), path, false, size)
private fun folder(path: String) = DiscEntry(path.substringAfterLast('/'), path, true, 0)

fun main(args: Array<String>) {
    val tests = linkedMapOf<String, () -> Unit>()
    val small = FakeDisc(file("/file.bin", 10), folder("/Фото"), folder("/Фото/空"), file("/Фото/ёж", 4), file("/empty", 0))
    val exporter = DiscExporter(small)

    tests["single file and short reads"] = {
        small.reader = { pos, dst, off, len ->
            val n = minOf(3, len)
            repeat(n) { dst[off + it] = (pos + it).toByte() }
            n
        }
        val storage = FakeStorage()
        val plan = exporter.plan("/", setOf("/file.bin"))
        val report = exporter.copy(plan, storage, ExportVerification.SIZE)
        check(report.successfulFiles == 1 && report.bytesVerified == 10L && report.errors == 0)
        check(storage.items.getValue("/file.bin").bytes.toByteArray().contentEquals(ByteArray(10) { it.toByte() }))
        small.reader = null
    }
    tests["several selections, Unicode, nesting, empty folder and zero bytes"] = {
        val storage = FakeStorage()
        val plan = exporter.plan("/", setOf("/Фото", "/empty"))
        val report = exporter.copy(plan, storage, ExportVerification.SIZE)
        check(report.successfulFiles == 2 && report.successfulDirectories == 2 && report.bytesVerified == 4L)
        check(storage.items.keys == setOf("/Фото", "/Фото/空", "/Фото/ёж", "/empty"))
    }
    tests["whole disc and subdirectory selection"] = {
        val storage = FakeStorage()
        val report = exporter.copy(exporter.plan(), storage, ExportVerification.SIZE)
        check(report.successfulFiles == 3 && report.successfulDirectories == 2 && report.bytesVerified == 14L)
        val subset = FakeStorage()
        val nested = exporter.plan("/Фото", setOf("/Фото/ёж"))
        check(exporter.copy(nested, subset, ExportVerification.SIZE).bytesVerified == 4L)
        check(subset.items.keys == setOf("/ёж"))
    }
    tests["synthetic file larger than 4 GiB"] = {
        val bytes = (1L shl 32) + 256 * 1024 + 23L
        val source = FakeDisc(file("/large", bytes))
        val big = DiscExporter(source)
        val storage = FakeStorage().apply { storeBytes = false }
        val plan = big.plan()
        val report = big.copy(plan, storage, ExportVerification.SIZE)
        check(source.highestOffset > (1L shl 32) && plan.bytes == bytes && report.bytesVerified == bytes)
        check(storage.items.getValue("/large").size == bytes)
    }
    tests["early EOF and zero-length read are errors"] = {
        for (failure in listOf(-1, 0)) {
            val fs = FakeDisc(file("/short", 30))
            fs.reader = { pos, _, _, _ -> if (pos == 0L) 3 else failure }
            val ex = DiscExporter(fs)
            val storage = FakeStorage()
            val report = ex.copy(ex.plan(), storage, ExportVerification.SIZE)
            check(report.errors == 1 && report.successfulFiles == 0 && storage.items.isEmpty())
            check(report.issues.single().reason == ExportReason.SIZE && fs.sourceCloses == 1 && storage.outputCloses == 1)
        }
    }
    tests["write failure, output close failure, source close failure and destination truncation"] = {
        for (failure in 0..3) {
            val fs = FakeDisc(file("/file", 30))
            val ex = DiscExporter(fs)
            val storage = FakeStorage().apply {
                writeFails = failure == 0
                closeFails = failure == 1
                truncate = failure == 3
            }
            fs.closeError = failure == 2
            val report = ex.copy(ex.plan(), storage, ExportVerification.SIZE)
            check(report.errors == 1 && report.successfulFiles == 0 && storage.items.isEmpty())
            check(storage.outputCloses == 1 && fs.sourceCloses == 1)
        }
    }
    tests["cancel cleans only the incomplete file and reports denied deletion"] = {
        for (deleteFails in listOf(false, true)) {
            var cancelled = false
            val ex = DiscExporter(FakeDisc(file("/first", 0), file("/stop", 70)), checkpoint = {
                if (cancelled) throw CancellationException()
            })
            val storage = FakeStorage().apply {
                this.deleteFails = deleteFails
                onWrite = { cancelled = true }
            }
            val report = ex.copy(ex.plan(), storage, ExportVerification.SIZE)
            check(report.cancelled && report.successfulFiles == 1 && report.bytesVerified == 0L)
            check(storage.items.keys == if (deleteFails) setOf("/first", "/stop") else setOf("/first"))
            check(report.issues.singleOrNull()?.partial == if (deleteFails) "stop" else null)
        }
    }
    tests["fully occupied destination copies files and folders under new names"] = {
        val storage = FakeStorage()
        storage.create("", "фото", true)
        storage.create("/фото", "saved", false)
        storage.create("", "file.bin", false)
        storage.create("", "file (1).bin", false)
        storage.create("", "empty", false)
        storage.items.getValue("/file.bin").size = 42
        val report = exporter.copy(exporter.plan(), storage, ExportVerification.SIZE)
        check(report.skipped == 0 && report.successfulFiles == 3 && report.successfulDirectories == 2 && report.errors == 0)
        check(report.renamed == 3 && report.issues.all { it.reason == ExportReason.RENAMED })
        check(storage.items.getValue("/file.bin").size == 42L)
        check(storage.items.getValue("/file (2).bin").size == 10L)
        check(storage.items.getValue("/Фото (1)/ёж").size == 4L)
        check("/Фото (1)/空" in storage.items && "/фото/saved" in storage.items && "/empty (1)" in storage.items)
    }
    tests["generated names do not take the original names of other selected files"] = {
        val source = DiscExporter(FakeDisc(file("/file.bin", 1), file("/file (1).bin", 2)))
        val storage = FakeStorage()
        storage.create("", "file.bin", false)
        val result = source.copy(source.plan(), storage, ExportVerification.SIZE)
        check(result.renamed == 1 && result.successfulFiles == 2 && result.errors == 0)
        check(storage.items.getValue("/file (1).bin").size == 2L)
        check(storage.items.getValue("/file (2).bin").size == 1L)
    }
    tests["unsafe names and inconsistent paths are rejected before writing"] = {
        for (name in listOf(".", "..", "evil\\name", "evil/name", "\u0000name", " ")) {
            val ex = DiscExporter(FakeDisc(DiscEntry(name, "/different", false, 0)))
            check((runCatching { ex.plan() }.exceptionOrNull() as ExportException).reason == ExportReason.UNSAFE)
        }
        val ex = DiscExporter(FakeDisc(DiscEntry("good", "/different", false, 0)))
        check((runCatching { ex.plan() }.exceptionOrNull() as ExportException).reason == ExportReason.UNSAFE)
    }
    tests["case and normalized Unicode collisions in the source"] = {
        val ex = DiscExporter(FakeDisc(file("/É", 1), file("/E\u0301", 1)))
        check((runCatching { ex.plan() }.exceptionOrNull() as ExportException).reason == ExportReason.COLLISION)
    }
    tests["depth limit and aggregate overflow"] = {
        val entries = (1..66).map { folder("/a".repeat(it)) }
        val ex = DiscExporter(FakeDisc(*entries.toTypedArray()))
        check((runCatching { ex.plan() }.exceptionOrNull() as ExportException).reason == ExportReason.LIMIT)
        val huge = DiscExporter(FakeDisc(file("/a", Long.MAX_VALUE), file("/b", 1)))
        check((runCatching { huge.plan() }.exceptionOrNull() as ExportException).reason == ExportReason.SIZE)
    }
    tests["capacity checked before creating files"] = {
        val storage = FakeStorage().apply { free = 2 }
        var available: Long? = null
        val report = exporter.copy(exporter.plan(), storage, ExportVerification.SIZE, onCapacity = { available = it })
        check(available == 2L && report.issues.single().reason == ExportReason.SPACE && storage.items.isEmpty())
    }
    tests["session changes before and during export"] = {
        for (before in listOf(true, false)) {
            var changed = false
            val ex = DiscExporter(FakeDisc(file("/one", 12), file("/two", 6)), checkpoint = {
                if (changed) throw ExportException(ExportReason.SOURCE_CHANGED)
            })
            val plan = ex.plan()
            changed = before
            val storage = FakeStorage().apply { onWrite = { changed = true } }
            val report = ex.copy(plan, storage, ExportVerification.SIZE)
            check(report.errors == 1 && report.successfulFiles == 0 && storage.items.isEmpty())
            check(report.issues.single().reason == ExportReason.SOURCE_CHANGED)
        }
    }
    tests["a transient USB or spin-up error can recover without dropping the source"] = {
        var polls = 0
        var pauses = 0
        val guard = ExportDriveGuard({}, {
            when (++polls) {
                1 -> throw UsbProtocolException("timeout")
                2 -> ScsiSense(2, 0x04, 1)
                else -> null
            }
        }, { pauses++ })
        guard.confirmReady()
        check(polls == 3 && pauses == 2)
    }
    tests["USB detach, medium removal and repeated timeouts are distinct"] = {
        var connected = true
        var polls = 0
        val guard = ExportDriveGuard({
            if (!connected) throw ExportException(ExportReason.USB_DISCONNECTED)
        }, { polls++; throw UsbProtocolException("timeout") }, {})
        val timeout = runCatching { guard.confirmReady() }.exceptionOrNull() as ExportException
        check(timeout.reason == ExportReason.DRIVE_UNRESPONSIVE && polls == 3)

        val unplugged = runCatching {
            guard.read { connected = false; throw UsbProtocolException("bulk read failed") }
        }.exceptionOrNull() as ExportException
        check(unplugged.reason == ExportReason.USB_DISCONNECTED)

        connected = true
        val removed = runCatching {
            guard.read { throw ScsiException(ScsiSense(2, 0x3A, 0), "no medium") }
        }.exceptionOrNull() as ExportException
        check(removed.reason == ExportReason.SOURCE_CHANGED)
    }
    tests["USB interruption stops the export and only removes its incomplete file"] = {
        for (reason in listOf(ExportReason.USB_DISCONNECTED, ExportReason.DRIVE_UNRESPONSIVE)) {
            var failed = false
            val fs = FakeDisc(file("/saved", 0), file("/partial", 70), file("/later", 4))
            val ex = DiscExporter(fs, checkpoint = { if (failed) throw ExportException(reason) })
            val storage = FakeStorage().apply { onWrite = { failed = true } }
            val report = ex.copy(ex.plan(), storage, ExportVerification.SIZE)
            check(report.errors == 1 && report.successfulFiles == 1 && report.issues.single().reason == reason)
            check(storage.items.keys == setOf("/saved"))
        }
    }
    tests["SHA-256 rereads target and detects mismatch"] = {
        for (corrupt in listOf(false, true)) {
            val storage = FakeStorage().apply { this.corrupt = corrupt }
            val selection = exporter.plan("/", setOf("/file.bin"))
            val report = exporter.copy(selection, storage, ExportVerification.SHA256)
            check(storage.readCount == 1)
            if (corrupt) check(report.issues.single().reason == ExportReason.HASH && storage.items.isEmpty())
            else check(report.bytesVerified == 10L && report.successfulFiles == 1)
        }
    }
    tests["unreadable SHA-256 target fails rather than reporting size verification"] = {
        val storage = FakeStorage().apply { readFails = true }
        val report = exporter.copy(exporter.plan("/", setOf("/file.bin")), storage, ExportVerification.SHA256)
        check(report.issues.single().reason == ExportReason.READBACK && report.successfulFiles == 0)
    }
    tests["size verification rereads target without size metadata"] = {
        val storage = FakeStorage().apply { reportSize = false }
        val report = exporter.copy(exporter.plan("/", setOf("/file.bin")), storage, ExportVerification.SIZE)
        check(report.successfulFiles == 1 && storage.readCount == 1)
    }
    tests["export from ISO and UDF through simulated USB"] = {
        val images = File(args.single())
        for (name in listOf("iso_joliet.iso", "iso_plain.iso", "udf250_metadata.img", "udf_bridge.iso")) {
            val image = File(images, name)
            FileBlockDevice(image.path).use { blocks ->
                ScsiDrive(BotTransport(FakeBotDevice(blocks))).use { drive ->
                    check(drive.waitUntilReady(10_000) == null)
                    drive.readCapacity()
                    val realExporter = DiscExporter(DiscFileSystems.open(drive))
                    val storage = FakeStorage()
                    val report = realExporter.copy(realExporter.plan(), storage, ExportVerification.SHA256)
                    val files = File(images, "$name.manifest").readLines().filter { it.isNotBlank() }
                    check(report.errors == 0 && report.successfulFiles == files.size)
                    for ((path, size, expected) in files.map { it.split('\t') }) {
                        val saved = storage.items.getValue(path)
                        val hash = MessageDigest.getInstance("SHA-256").digest(saved.bytes.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                        check(saved.size == size.toLong() && hash == expected) { "$name $path" }
                    }
                }
            }
        }
    }

    tests.forEach { (name, test) ->
        try {
            test()
            println("OK: $name")
        } catch (e: Throwable) {
            throw AssertionError("FAILED: $name", e)
        }
    }
    println("${tests.size} export tests passed")
}
