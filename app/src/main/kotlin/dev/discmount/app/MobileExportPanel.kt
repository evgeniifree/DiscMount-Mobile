// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.provider.DocumentsContract
import android.text.TextUtils
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.discmount.core.export.ExportVerification
import kotlin.math.roundToInt

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.mobileButton(label: String, action: () -> Unit): Button = Button(this).apply {
    text = label
    setAllCaps(false)
    minHeight = dp(48)
    minimumHeight = dp(48)
    setOnClickListener { action() }
}

internal fun LinearLayout.addButtonRow(vararg buttons: Button) {
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
    })
}

internal fun formatDiscBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1 shl 20 -> "%.1f KiB".format(bytes / 1024.0)
    bytes < 1L shl 30 -> "%.1f MiB".format(bytes / 1048576.0)
    else -> "%.2f GiB".format(bytes / 1073741824.0)
}

internal class MobileExportPanel(
    private val activity: Activity,
    onSelect: () -> Unit,
    onClear: () -> Unit,
    onCopy: (Boolean) -> Unit,
) : LinearLayout(activity) {
    private val select = activity.mobileButton(I18n.t("mobile_select_all"), onSelect)
    private val clear = activity.mobileButton(I18n.t("mobile_clear"), onClear)
    private val copy = activity.mobileButton(I18n.t("mobile_copy_selected")) { onCopy(false) }
    private val whole = activity.mobileButton(I18n.t("mobile_copy_disc")) { onCopy(true) }
    private val cancel = activity.mobileButton(I18n.t("mobile_cancel")) {
        ExportTask.cancel()
        renderTask(ExportTask.state)
    }
    private val details = activity.mobileButton(I18n.t("mobile_details")) {
        (ExportTask.state as? ExportTask.State.Finished)?.let(::showReport)
    }
    private val hash = CheckBox(activity).apply {
        text = I18n.t("mobile_verify")
        minHeight = context.dp(48)
    }
    private val indicator = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
    private val summary = TextView(activity).apply { maxLines = 5; ellipsize = TextUtils.TruncateAt.END }

    var verification: ExportVerification
        get() = if (hash.isChecked) ExportVerification.SHA256 else ExportVerification.SIZE
        set(value) { hash.isChecked = value == ExportVerification.SHA256 }

    init {
        orientation = VERTICAL
        addButtonRow(select, clear)
        addButtonRow(copy, whole)
        addView(LinearLayout(context).apply {
            addView(hash, LayoutParams(0, -2, 1f))
            addView(cancel, LayoutParams(-2, -2))
            addView(details, LayoutParams(-2, -2))
        })
        addView(summary)
        addView(indicator)
    }

    fun update(canCopy: Boolean, canSelect: Boolean, hasSelection: Boolean) {
        val state = ExportTask.state
        val available = canCopy && !ExportTask.busy
        select.isEnabled = available && canSelect
        clear.isEnabled = available && hasSelection
        copy.isEnabled = available && hasSelection
        whole.isEnabled = available
        hash.isEnabled = available
        renderTask(state)
    }

    private fun renderTask(state: ExportTask.State) {
        val running = state as? ExportTask.State.Running
        val finished = state as? ExportTask.State.Finished
        cancel.isEnabled = running != null && !running.cancelled.get()
        details.visibility = if (finished == null) View.GONE else View.VISIBLE
        cancel.visibility = if (finished == null) View.VISIBLE else View.GONE
        indicator.visibility = if (running != null) View.VISIBLE else View.GONE
        summary.visibility = if (running != null || finished != null) View.VISIBLE else View.GONE
        when {
            running != null -> {
                val progress = running.progress
                indicator.isIndeterminate = progress == null
                val percent = progress?.let {
                    when {
                        it.totalBytes > 0 -> (it.bytesWritten.toDouble() * 100 / it.totalBytes).roundToInt().coerceIn(0, 100)
                        it.totalFiles > 0 -> it.filesProcessed * 100 / it.totalFiles
                        else -> 100
                    }
                }
                if (percent != null) indicator.progress = percent
                summary.text = buildList {
                    if (running.cancelled.get()) add(I18n.t("mobile_cancelling"))
                    else if (progress == null) add(I18n.t("mobile_scanning"))
                    if (progress != null) {
                        val key = if (progress.checking) "mobile_checking" else "mobile_writing"
                        add(I18n.t(key, progress.path))
                        val counters = I18n.t("mobile_progress", progress.filesProcessed, progress.totalFiles,
                            formatDiscBytes(progress.bytesWritten), formatDiscBytes(progress.totalBytes))
                        add(listOfNotNull(counters, percent?.let { "$it%" },
                            progress.bytesPerSecond?.let { I18n.t("mobile_rate", formatDiscBytes(it.toLong())) },
                            progress.secondsLeft?.let { I18n.t("mobile_eta", it) }).joinToString(" · "))
                    }
                    if (running.capacityUnavailable) add(I18n.t("mobile_capacity"))
                }.joinToString("\n")
            }
            finished != null -> summary.text = totals(finished)
        }
    }

    private fun totals(done: ExportTask.State.Finished): String {
        val report = done.report
        return buildString {
            appendLine(I18n.t(if (report.cancelled) "mobile_cancelled" else "mobile_finished"))
            append(I18n.t("mobile_totals", report.successfulFiles, report.successfulDirectories, report.skipped,
                report.errors, formatDiscBytes(report.bytesVerified)))
            if (report.renamed > 0) append("\n" + I18n.t("mobile_renamed_count", report.renamed))
        }
    }

    private fun showReport(done: ExportTask.State.Finished) {
        val report = done.report
        val message = buildString {
            appendLine(totals(done))
            appendLine(I18n.t(if (report.verification == ExportVerification.SHA256) "mobile_hash_mode" else "mobile_size_mode"))
            appendLine(runCatching { DocumentsContract.getTreeDocumentId(done.destination) }.getOrDefault(done.destination.toString()))
            if (done.capacityUnavailable) appendLine(I18n.t("mobile_capacity"))
            for (issue in report.issues) {
                appendLine()
                appendLine("${issue.path} · ${I18n.t("mobile_" + issue.reason.name.lowercase(java.util.Locale.ROOT))}")
                if (issue.detail.isNotBlank()) appendLine(issue.detail)
                if (issue.partial != null) appendLine(I18n.t("mobile_partial", issue.partial))
            }
            if (report.omittedIssues > 0) appendLine(I18n.t("mobile_omitted", report.omittedIssues))
        }
        AlertDialog.Builder(activity)
            .setTitle(I18n.t("mobile_report"))
            .setMessage(message)
            .setPositiveButton(I18n.t("mobile_close"), null)
            .show()
    }
}
