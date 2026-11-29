// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.discmount.core.DiscFile
import dev.discmount.core.DiscFileSystem
import dev.discmount.core.export.DiscExporter
import dev.discmount.core.export.ExportException
import dev.discmount.core.export.ExportIssue
import dev.discmount.core.export.ExportProgress
import dev.discmount.core.export.ExportReason
import dev.discmount.core.export.ExportReport
import dev.discmount.core.export.ExportVerification
import dev.discmount.core.scsi.DiscKind
import dev.discmount.core.scsi.ScsiException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Shared by Activity instances. All browser, mount, eject and export jobs use the same queue. */
internal object DiscIo {
    val worker = Executors.newSingleThreadExecutor()
    var mounting = false
        set(value) {
            field = value
            ExportTask.listeners.toList().forEach { it() }
        }
    @Volatile private var detached: AndroidUsbTransport? = null
    private var registered = false

    fun observeUsb(context: Context) {
        if (registered) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
                val device = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                }
                val transport = DiscSession.transport ?: return
                if (transport.deviceName != device?.deviceName) return
                detached = transport
                worker.execute { if (DiscSession.transport === transport) DiscSession.unmount() }
            }
        }
        val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        registered = true
    }

    fun isDetached(transport: AndroidUsbTransport) = detached === transport
}

internal object ExportTask {
    data class Request(
        val source: DiscFileSystem,
        val directory: String,
        val paths: Set<String>?,
        val verification: ExportVerification,
    )

    sealed interface State {
        data object Idle : State
        data class Picking(val request: Request) : State
        data class Running(
            val cancelled: AtomicBoolean = AtomicBoolean(),
            val progress: ExportProgress? = null,
            val capacityUnavailable: Boolean = false,
        ) : State
        data class Finished(val destination: Uri, val report: ExportReport, val capacityUnavailable: Boolean) : State
    }

    private val main = Handler(Looper.getMainLooper())
    private val notificationQueued = AtomicBoolean()
    val listeners = mutableSetOf<() -> Unit>()
    @Volatile var state: State = State.Idle
        private set

    val busy get() = state is State.Picking || state is State.Running

    private fun publish(value: State) {
        state = value
        if (notificationQueued.compareAndSet(false, true)) main.post {
            notificationQueued.set(false)
            listeners.toList().forEach { it() }
        }
    }

    fun supports(kind: DiscKind) = kind == DiscKind.DATA_CD || kind == DiscKind.DVD_DATA || kind == DiscKind.BLURAY_DATA

    fun pick(request: Request): Boolean {
        if (busy || DiscIo.mounting || DiscSession.fs !== request.source || !supports(DiscSession.kind)) return false
        publish(State.Picking(request))
        return true
    }

    fun cancel() {
        when (val current = state) {
            is State.Picking -> publish(State.Idle)
            is State.Running -> current.cancelled.set(true)
            else -> Unit
        }
    }

    fun selected(context: Context, uri: Uri?) {
        val pending = state as? State.Picking ?: return
        if (uri == null) {
            publish(State.Idle)
            return
        }

        val running = State.Running()
        publish(running)
        DiscIo.worker.execute {
            val request = pending.request
            val fs = request.source
            val drive = DiscSession.drive
            val transport = DiscSession.transport
            val usb = checkNotNull(context.getSystemService(UsbManager::class.java))
            var nextProbe = 0L

            fun checkpoint(force: Boolean = false) {
                if (drive == null || transport == null || DiscSession.fs !== fs ||
                    DiscSession.transport !== transport || DiscIo.isDetached(transport)) {
                    throw ExportException(ExportReason.SOURCE_CHANGED)
                }
                if (running.cancelled.get()) throw CancellationException()
                val now = SystemClock.elapsedRealtime()
                if (force || now >= nextProbe) {
                    nextProbe = now + 1000
                    if (!usb.deviceList.containsKey(transport.deviceName)) throw ExportException(ExportReason.SOURCE_CHANGED)
                    val sense = try {
                        drive.testUnitReady()
                    } catch (e: Exception) {
                        throw ExportException(ExportReason.SOURCE_CHANGED, e.message.orEmpty(), e)
                    }
                    if (sense != null) throw ExportException(ExportReason.SOURCE_CHANGED, sense.toString())
                }
            }

            fun <T> readMedium(action: () -> T): T = try {
                action()
            } catch (e: ScsiException) {
                if (e.sense?.let { it.unitAttention || it.notReady } == true) {
                    throw ExportException(ExportReason.SOURCE_CHANGED, e.message.orEmpty(), e)
                }
                throw e
            }

            val source = object : DiscFileSystem by fs {
                override fun list(path: String) = readMedium { fs.list(path) }
                override fun open(path: String): DiscFile {
                    val file = readMedium { fs.open(path) }
                    return object : DiscFile by file {
                        override fun read(pos: Long, dst: ByteArray, off: Int, len: Int) =
                            readMedium { file.read(pos, dst, off, len) }
                    }
                }
            }

            var capacityUnavailable = false
            val report = try {
                checkpoint(force = true)
                // Reject known content-protection layouts without invoking any decryption APIs.
                val protected = readMedium { fs.list("/").any { it.name.equals("AACS", true) || it.name.equals("BDSVM", true) } }
                if (protected || !supports(DiscSession.kind)) throw ExportException(ExportReason.UNSUPPORTED)
                val exporter = DiscExporter(source, { checkpoint() }, { checkpoint(force = true) })
                val plan = exporter.plan(request.directory, request.paths)
                val storage = SafExportStorage(context.contentResolver, uri)
                exporter.copy(plan, storage, request.verification,
                    onCapacity = {
                        capacityUnavailable = it == null
                        if (capacityUnavailable) publish(running.copy(capacityUnavailable = true))
                    },
                    onProgress = { publish(running.copy(progress = it, capacityUnavailable = capacityUnavailable)) })
            } catch (e: Exception) {
                val cancelled = e is CancellationException
                val issues = if (cancelled) emptyList() else listOf(
                    ExportIssue(request.directory, (e as? ExportException)?.reason ?: ExportReason.IO, e.message.orEmpty()),
                )
                ExportReport(request.verification, 0, 0, 0, issues.size, cancelled, 0, issues, 0)
            }
            if (report.issues.any { it.reason == ExportReason.SOURCE_CHANGED } && DiscSession.transport === transport) {
                DiscSession.unmount()
            }
            publish(State.Finished(uri, report, capacityUnavailable))
        }
    }
}
