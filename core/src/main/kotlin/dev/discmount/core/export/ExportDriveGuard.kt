// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.core.export

import dev.discmount.core.scsi.ScsiException
import dev.discmount.core.scsi.ScsiSense
import dev.discmount.core.scsi.UsbProtocolException
import java.io.IOException

/** Checks a mounted source without treating a transient readiness failure as USB detach. */
class ExportDriveGuard(
    private val checkConnection: () -> Unit,
    private val testUnitReady: () -> ScsiSense?,
    private val pause: () -> Unit = { Thread.sleep(250) },
) {
    fun confirmReady() {
        for (attempt in 1..3) {
            checkConnection()
            val sense = try {
                testUnitReady()
            } catch (e: IOException) {
                checkConnection()
                if (attempt == 3) throw ExportException(ExportReason.DRIVE_UNRESPONSIVE, e.message.orEmpty(), e)
                pause()
                continue
            }
            checkConnection()
            if (sense == null) return
            if (sense.mediumNotPresent || sense.unitAttention) {
                throw ExportException(ExportReason.SOURCE_CHANGED, sense.toString())
            }
            if (!sense.becomingReady || attempt == 3) {
                throw ExportException(ExportReason.DRIVE_UNRESPONSIVE, sense.toString())
            }
            pause()
        }
    }

    fun <T> read(action: () -> T): T = try {
        action()
    } catch (e: IOException) {
        checkConnection()
        val sense = (e as? ScsiException)?.sense
        when {
            sense?.let { it.unitAttention || it.mediumNotPresent } == true ->
                throw ExportException(ExportReason.SOURCE_CHANGED, e.message.orEmpty(), e)
            e is UsbProtocolException || sense?.notReady == true ->
                throw ExportException(ExportReason.DRIVE_UNRESPONSIVE, e.message.orEmpty(), e)
            else -> throw e
        }
    }
}
