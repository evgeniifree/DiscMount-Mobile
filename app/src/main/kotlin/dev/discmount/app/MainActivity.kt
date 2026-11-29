// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2025-2026 DiscMount contributors

package dev.discmount.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.discmount.core.CachedBlockDevice
import dev.discmount.core.DiscEntry
import dev.discmount.core.DiscFileSystem
import dev.discmount.core.DiscFileSystems
import dev.discmount.core.bd.AacsResult
import dev.discmount.core.export.ExportVerification
import dev.discmount.core.scsi.DiscKind
import dev.discmount.core.scsi.CdText
import dev.discmount.core.scsi.CdToc
import java.io.IOException

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var pathView: TextView
    private lateinit var list: ListView
    private lateinit var mountBtn: Button
    private lateinit var ejectBtn: Button
    private lateinit var upBtn: Button
    private lateinit var menuBtn: Button
    private lateinit var playBtn: Button
    private lateinit var exportPanel: MobileExportPanel
    private lateinit var kindTitle: TextView
    private var playAction: (() -> Unit)? = null
    private var trackMode = false

    private val io = DiscIo.worker
    private val usb by lazy { getSystemService(Context.USB_SERVICE) as UsbManager }
    private val permissionAction get() = "$packageName.USB_PERMISSION"

    private var currentPath = "/"
    private var entries: List<DiscEntry> = emptyList()
    private val selected = linkedSetOf<String>()
    private var listing = false
    private var listingRequest = 0
    private var shownGeneration = -1L

    private val exportListener: () -> Unit = { updateControls() }
    private val discListener: () -> Unit = { runOnUiThread { if (!isDestroyed) applyDisc() } }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != permissionAction) return
            if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) mountFirstDrive()
            else setStatus(I18n.t("usb_denied"))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        I18n.load(this)
        DiscIo.observeUsb(applicationContext)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        status = TextView(this).apply { textSize = 14f }
        kindTitle = TextView(this).apply {
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            text = I18n.t("no_disc")
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(kindTitle, LinearLayout.LayoutParams(0, -2, 1f))
        }
        menuBtn = mobileButton("⋮") { showMenu() }.apply {
            minimumWidth = dp(48)
            contentDescription = I18n.t("mobile_menu")
        }
        header.addView(menuBtn)
        mountBtn = mobileButton(I18n.t("mobile_mount")) { mountFirstDrive() }
        ejectBtn = mobileButton(I18n.t("mobile_eject")) { eject() }
        playBtn = mobileButton("") { playAction?.invoke() }.apply { visibility = View.GONE }
        exportPanel = MobileExportPanel(this,
            onSelect = {
                selected.addAll(entries.map { it.path })
                updateSelection()
            },
            onClear = {
                selected.clear()
                updateSelection()
            },
            onCopy = ::pickDestination,
        )
        upBtn = mobileButton(I18n.t("mobile_up")) { goUp() }
        pathView = TextView(this).apply {
            textSize = 15f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.START
        }
        list = ListView(this).apply {
            isFocusable = true
            itemsCanFocus = true
            setOnItemClickListener { _, _, pos, _ -> onEntryClick(entries[pos]) }
        }
        val sidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(status)
            addButtonRow(mountBtn, ejectBtn, playBtn)
            addView(exportPanel)
        }
        val browser = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(upBtn)
                addView(pathView, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            resources.configuration.screenWidthDp >= 540) {
            root.orientation = LinearLayout.HORIZONTAL
            root.addView(ScrollView(this).apply { addView(sidebar) },
                LinearLayout.LayoutParams(dp(minOf(340, resources.configuration.screenWidthDp * 45 / 100)), -1))
            browser.setPadding(dp(8), 0, 0, 0)
            root.addView(browser, LinearLayout.LayoutParams(0, -1, 1f))
        } else {
            root.addView(sidebar)
            root.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)

        val filter = IntentFilter(permissionAction)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(permissionReceiver, filter)

        if (savedInstanceState != null) {
            exportPanel.verification = if (savedInstanceState.getBoolean("verifyHash")) ExportVerification.SHA256 else ExportVerification.SIZE
            if (savedInstanceState.getLong("discGeneration", -1) == DiscSession.generation && DiscSession.fs != null) {
                shownGeneration = DiscSession.generation
                currentPath = savedInstanceState.getString("discPath", "/")
                selected.addAll(savedInstanceState.getStringArrayList("discSelection").orEmpty())
            }
        }

        ExportTask.listeners.add(exportListener)
        DiscSession.listeners.add(discListener)
        setStatus(I18n.t("mobile_hint"))
        if (DiscSession.drive != null) applyDisc()
        else if (savedInstanceState == null && UsbManager.ACTION_USB_DEVICE_ATTACHED == intent?.action) mountFirstDrive()
        updateControls()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && DiscSession.drive == null) mountFirstDrive()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("discGeneration", shownGeneration)
        outState.putString("discPath", currentPath)
        // The active copy plan is held by ExportTask. Bound the UI state sent via Binder.
        var characters = 0
        val savedSelection = selected.takeWhile {
            characters += it.length
            characters <= 48_000
        }
        outState.putStringArrayList("discSelection", ArrayList(savedSelection))
        outState.putBoolean("verifyHash", exportPanel.verification == ExportVerification.SHA256)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && ExportTask.state is ExportTask.State.Running) ExportTask.cancel()
    }

    override fun onDestroy() {
        DiscSession.listeners.remove(discListener)
        ExportTask.listeners.remove(exportListener)
        unregisterReceiver(permissionReceiver)
        super.onDestroy()
    }

    private fun showMenu() {
        val prefs = getSharedPreferences("discmount", MODE_PRIVATE)
        val openSl = prefs.getString("aout", "auto") == "opensles"
        val count = KeyDbStore.cachedCount(this)
        PopupMenu(this, menuBtn).apply {
            menu.add(0, 1, 0, I18n.t("browse_btn"))
            menu.add(0, 2, 1, I18n.t(if (openSl) "audio_opensles" else "audio_auto"))
            menu.add(0, 3, 2, when {
                count > 0 -> I18n.t("keydb_n", count)
                count == 0 -> I18n.t("keydb_import")
                else -> I18n.t("keydb_change")
            })
            menu.add(0, 4, 3, I18n.t("language"))
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> startActivity(Intent(this@MainActivity, FileBrowserActivity::class.java)
                        .putExtra(FileBrowserActivity.EXTRA_MODE, FileBrowserActivity.MODE_MEDIA))
                    2 -> prefs.edit().putString("aout", if (openSl) "auto" else "opensles").apply()
                    3 -> pickKeyDb()
                    4 -> LanguagePicker.show(this@MainActivity) { recreate() }
                }
                true
            }
            show()
        }
    }

    private fun pickKeyDb() {
        try {
            // Explorador propio que empieza en la raíz del sistema; devuelve el fichero elegido igual que el selector de Android.
            startActivityForResult(Intent(this, FileBrowserActivity::class.java).putExtra(FileBrowserActivity.EXTRA_MODE, FileBrowserActivity.MODE_CFG), REQ_KEYDB)
        } catch (e: Exception) {
            setStatus(I18n.t("no_picker", getExternalFilesDir(null)?.path ?: ""))
        }
    }

    private fun setStatus(s: String) = runOnUiThread { if (!isDestroyed) status.text = s }

    private fun mountFirstDrive() {
        if (DiscIo.mounting || ExportTask.busy) return
        val c = UsbDrives.candidates(usb).firstOrNull()
        if (c == null) { setStatus(I18n.t("no_drive")); return }
        if (!usb.hasPermission(c.device)) {
            val pi = PendingIntent.getBroadcast(
                this, 0, Intent(permissionAction).setPackage(packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            setStatus(I18n.t("req_perm", c.name))
            usb.requestPermission(c.device, pi)
            return
        }
        DiscIo.mounting = true
        io.execute {
            try {
                if (DiscSession.drive != null) DiscSession.unmount()
                setStatus(I18n.t("opening", c.name))
                val (drive, transport) = UsbDrives.open(usb, c)
                try {
                    val inq = drive.inquiry()
                    if (!inq.isOptical) throw IOException(I18n.t("not_optical", inq.deviceType))
                    val s = drive.waitUntilReady(90_000) { setStatus(I18n.t("preparing", inq.toString())) }
                    if (s != null) throw IOException(if (s.mediumNotPresent) I18n.t("no_medium") else I18n.t("not_ready", s.toString()))
                    runCatching { drive.readCapacity() }
                    drive.preventRemoval(true)
                    val profile = drive.currentProfile()
                    setStatus(I18n.t("reading_disc"))
                    // En un CD se lee el TOC para saber si hay pistas de audio.
                    var toc: CdToc? = null
                    if (profile.isCd || profile == dev.discmount.core.scsi.DiscProfile.UNKNOWN) toc = runCatching { drive.readToc() }.getOrNull()
                    val audio = toc?.hasAudio == true
                    val fs = try {
                        DiscFileSystems.open(CachedBlockDevice(drive))
                    } catch (e: IOException) {
                        if (!audio) throw e
                        null
                    }
                    val kind = DiscKind.detect(profile, drive.blockCount, toc, fs)
                    val text = if (audio) runCatching { drive.readCdText() }.getOrDefault(CdText.EMPTY) else CdText.EMPTY
                    if (!usb.deviceList.containsKey(transport.deviceName)) throw IOException(I18n.t("mobile_detached"))
                    DiscSession.mount(fs, drive, transport, inq.toString(), profile, kind, toc, text)
                    if (!usb.deviceList.containsKey(transport.deviceName)) DiscSession.unmount()
                } catch (e: Exception) {
                    transport.close()
                    throw e
                }
            } catch (e: Exception) {
                setStatus(I18n.t("error", e.message ?: ""))
            } finally {
                runOnUiThread { DiscIo.mounting = false }
            }
        }
    }

    private fun eject() {
        if (ExportTask.busy || DiscIo.mounting) return
        val drive = DiscSession.drive ?: return
        DiscIo.mounting = true
        io.execute {
            val message = try {
                drive.preventRemoval(false)
                drive.startStop(load = false, eject = true)
                I18n.t("ejected")
            } catch (e: Exception) {
                I18n.t("error", e.message.orEmpty())
            } finally {
                DiscSession.unmount()
                runOnUiThread { DiscIo.mounting = false }
            }
            setStatus(message)
        }
    }

    private fun applyDisc() {
        val kind = DiscSession.kind
        val fs = DiscSession.fs
        val generation = DiscSession.generation
        if (shownGeneration != generation) {
            shownGeneration = generation
            currentPath = "/"
            selected.clear()
            entries = emptyList()
            listing = false
            list.adapter = null
        }
        playBtn.visibility = View.GONE
        playAction = null
        trackMode = kind == DiscKind.AUDIO_CD
        if (DiscSession.drive == null) {
            kindTitle.text = I18n.t("no_disc")
            status.text = I18n.t("mobile_detached")
            pathView.text = ""
            updateControls()
            return
        }
        kindTitle.text = "${I18n.kindLabel(kind)} · ${I18n.kindDetail(kind)}"
        status.text = buildList {
            add(I18n.profile(DiscSession.profile))
            if (fs != null) {
                add(fs.type)
                if (fs.label.isNotBlank()) add("«${fs.label}»")
            }
            DiscSession.toc?.takeIf { trackMode }?.let { add(I18n.t("tracks_n", it.audioTracks.size)) }
            add(DiscSession.driveName)
        }.joinToString(" · ")

        if (trackMode) {
            playBtn.text = I18n.t("play_cd")
            playBtn.visibility = View.VISIBLE
            playAction = { playTracks(0) }
            showTracks()
        } else if (fs != null) {
            showDirectory(currentPath)
            if (kind == DiscKind.BLURAY_VIDEO || kind == DiscKind.DVD_VIDEO) io.execute {
                val aacs = if (kind == DiscKind.BLURAY_VIDEO) DiscSession.aacs(applicationContext) else null
                val dvd = if (kind == DiscKind.DVD_VIDEO) DvdHelper.mainTitle(fs) else null
                val bd = kind == DiscKind.BLURAY_VIDEO && fs.stat("/BDMV/PLAYLIST") != null
                runOnUiThread {
                    if (isDestroyed || DiscSession.fs !== fs) return@runOnUiThread
                    if (dvd != null || bd) {
                        playBtn.text = I18n.t(if (bd) "play_bd" else "play_dvd")
                        playBtn.visibility = View.VISIBLE
                        playAction = {
                            startActivity(Intent(this, PlayerActivity::class.java)
                                .putExtra(PlayerActivity.EXTRA_PATH, if (bd) PlayerActivity.BD_MAIN else dvd))
                        }
                    }
                    when (aacs) {
                        is AacsResult.Ok -> status.append(" · " + I18n.t("aacs_ready", aacs.keys.title))
                        is AacsResult.Failed -> status.append(" · AACS: " + I18n.aacs(aacs))
                        else -> Unit
                    }
                }
            }
        }
        updateControls()
    }

    private fun trackTitle(t: dev.discmount.core.scsi.CdTrack): String {
        val text = DiscSession.cdText
        val name = text.titles[t.number]
        val artist = text.performers[t.number]
        val base = "%02d. ".format(t.number) + (if (name != null) (if (artist != null) "$artist – $name" else name) else I18n.t("track", t.number))
        val s = t.seconds.toInt()
        return "$base   (${s / 60}:${"%02d".format(s % 60)})"
    }

    private fun showTracks() {
        val toc = DiscSession.toc ?: return
        val album = DiscSession.cdText.titles[0]
        val tracks = toc.audioTracks
        entries = tracks.map {
            DiscEntry(trackTitle(it), "cdda:${it.number}", false, 44 + it.sectors * 2352)
        }
        currentPath = "/"
        pathView.text = album ?: I18n.t("audio_tracks")
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, entries.map { "♪ " + it.name })
        list.requestFocus()
    }

    private fun playTracks(index: Int) {
        val tracks = entries.filter { it.path.startsWith("cdda:") }
        if (tracks.isEmpty()) return
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_PATH, tracks[index].path)
                .putStringArrayListExtra(PlayerActivity.EXTRA_PLAYLIST, ArrayList(tracks.map { it.path }))
                .putStringArrayListExtra(PlayerActivity.EXTRA_TITLES, ArrayList(tracks.map { it.name }))
                .putExtra(PlayerActivity.EXTRA_INDEX, index)
        )
    }

    private fun showDirectory(path: String) {
        val fs = DiscSession.fs ?: return
        if (ExportTask.busy && entries.isNotEmpty()) return
        val request = ++listingRequest
        listing = true
        updateControls()
        io.execute {
            val result = runCatching { fs.list(path).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) }
            runOnUiThread {
                if (isDestroyed || DiscSession.fs !== fs || listingRequest != request) return@runOnUiThread
                listing = false
                result.onSuccess { items ->
                    if (path != currentPath) selected.clear()
                    currentPath = path
                    entries = items
                    selected.retainAll(items.mapTo(HashSet()) { it.path })
                    pathView.text = I18n.t("mobile_path", path)
                    list.adapter = EntryAdapter(items)
                }.onFailure { setStatus(I18n.t("err_reading", path, it.message.orEmpty())) }
                updateControls()
            }
        }
    }

    private inner class EntryAdapter(private val items: List<DiscEntry>) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                val label = TextView(context).apply {
                    textSize = 16f
                    minHeight = dp(48)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(4), dp(6), dp(4))
                }
                addView(label, LinearLayout.LayoutParams(0, -2, 1f))
                addView(CheckBox(context).apply {
                    minWidth = dp(48)
                    minHeight = dp(48)
                })
            }
            val entry = getItem(position)
            (row.getChildAt(0) as TextView).apply {
                text = if (entry.isDirectory) "📁 ${entry.name}"
                    else "${entry.name}  (${formatDiscBytes(entry.size)})"
                setOnClickListener { if (!listing && !ExportTask.busy) onEntryClick(entry) }
            }
            (row.getChildAt(1) as CheckBox).apply {
                setOnCheckedChangeListener(null)
                visibility = if (ExportTask.supports(DiscSession.kind)) View.VISIBLE else View.GONE
                isChecked = entry.path in selected
                isEnabled = !listing && !ExportTask.busy && !DiscIo.mounting
                contentDescription = I18n.t("mobile_select_entry", entry.name)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(entry.path) else selected.remove(entry.path)
                    updateControls(redrawEntries = false)
                }
            }
            return row
        }
    }

    private fun updateSelection() = updateControls()

    private fun updateControls(redrawEntries: Boolean = true) {
        val busy = ExportTask.busy || DiscIo.mounting
        mountBtn.isEnabled = !busy
        ejectBtn.isEnabled = !busy && DiscSession.drive != null
        menuBtn.isEnabled = !busy
        playBtn.isEnabled = !busy
        upBtn.isEnabled = !busy && !listing && !trackMode && DiscSession.fs != null && currentPath != "/"
        exportPanel.update(!busy && !listing && DiscSession.fs != null && ExportTask.supports(DiscSession.kind),
            entries.isNotEmpty(), selected.isNotEmpty())
        if (redrawEntries) (list.adapter as? EntryAdapter)?.notifyDataSetChanged()
        if (ExportTask.state is ExportTask.State.Running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun ext(e: DiscEntry) = e.name.substringAfterLast('.', "").lowercase()

    private fun onEntryClick(e: DiscEntry) {
        if (ExportTask.busy || DiscIo.mounting || listing) return
        when {
            e.path.startsWith("cdda:") -> playTracks(entries.filter { it.path.startsWith("cdda:") }.indexOfFirst { it.path == e.path }.coerceAtLeast(0))
            e.isDirectory -> showDirectory(e.path)
            ext(e) in AUDIO_EXT -> {
                // Lista de reproducción con los audios de la carpeta; al acabar una pista sigue la siguiente.
                val songs = entries.filter { !it.isDirectory && ext(it) in AUDIO_EXT }
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .putExtra(PlayerActivity.EXTRA_PATH, e.path)
                        .putStringArrayListExtra(PlayerActivity.EXTRA_PLAYLIST, ArrayList(songs.map { it.path }))
                        .putStringArrayListExtra(PlayerActivity.EXTRA_TITLES, ArrayList(songs.map { it.name }))
                        .putExtra(PlayerActivity.EXTRA_INDEX, songs.indexOfFirst { it.path == e.path }.coerceAtLeast(0))
                )
            }
            ext(e) in VIDEO_EXT ->
                startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_PATH, e.path))
            ext(e) in IMAGE_EXT -> {
                val imgs = entries.filter { !it.isDirectory && ext(it) in IMAGE_EXT }
                startActivity(
                    Intent(this, ImageActivity::class.java)
                        .putStringArrayListExtra(ImageActivity.EXTRA_PATHS, ArrayList(imgs.map { it.path }))
                        .putExtra(ImageActivity.EXTRA_INDEX, imgs.indexOfFirst { it.path == e.path }.coerceAtLeast(0))
                )
            }
            ExportTask.supports(DiscSession.kind) -> {
                if (!selected.add(e.path)) selected.remove(e.path)
                updateSelection()
            }
        }
    }

    private fun pickDestination(wholeDisc: Boolean) {
        if (ExportTask.busy || listing) return
        val fs = DiscSession.fs ?: return
        val paths = if (wholeDisc) null else selected.toSet()
        if (paths?.isEmpty() == true) return
        val request = ExportTask.Request(fs, if (wholeDisc) "/" else currentPath, paths, exportPanel.verification)
        AlertDialog.Builder(this)
            .setTitle(I18n.t("mobile_pick_title"))
            .setMessage(I18n.t("mobile_pick"))
            .setNegativeButton(I18n.t("mobile_cancel"), null)
            .setPositiveButton(I18n.t("mobile_pick_button")) { _, _ ->
                if (ExportTask.pick(request)) {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    try {
                        startActivityForResult(intent, REQ_COPY)
                    } catch (_: android.content.ActivityNotFoundException) {
                        ExportTask.cancel()
                        setStatus(I18n.t("mobile_pick_error"))
                    }
                } else setStatus(I18n.t("mobile_source_changed"))
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_KEYDB) {
            val u = data?.data
            if (resultCode != RESULT_OK || u == null) return
            io.execute {
                try {
                    val n = KeyDbStore.import(this, u)
                    DiscSession.resetAacs()
                    setStatus(I18n.t("keydb_imported", n))
                    runOnUiThread { if (!isDestroyed && DiscSession.fs != null) applyDisc() }
                } catch (ex: Exception) { setStatus(I18n.t("keydb_err", ex.message ?: "")) }
            }
            return
        }
        if (requestCode != REQ_COPY) return
        val uri = data?.data?.takeIf { resultCode == RESULT_OK }
        if (uri == null) {
            ExportTask.selected(applicationContext, null)
            Toast.makeText(this, I18n.t("mobile_pick_cancelled"), Toast.LENGTH_SHORT).show()
        } else if (ExportTask.state is ExportTask.State.Picking) {
            ExportTask.selected(applicationContext, uri)
        } else setStatus(I18n.t("mobile_source_changed"))
    }

    private fun goUp() {
        if (upBtn.isEnabled) showDirectory(currentPath.substringBeforeLast('/').ifEmpty { "/" })
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (ExportTask.state is ExportTask.State.Running) {
            ExportTask.cancel()
        } else if (upBtn.isEnabled) goUp()
        else super.onBackPressed()
    }

    companion object {
        private const val REQ_COPY = 1
        private const val REQ_KEYDB = 2
        val VIDEO_EXT = setOf("mkv", "mp4", "m4v", "avi", "mov", "wmv", "ts", "m2ts", "mts", "vob", "mpg", "mpeg", "flv", "webm", "3gp", "ogv", "divx", "asf")
        val AUDIO_EXT = setOf(
            "mp3", "mp2", "flac", "wav", "ogg", "oga", "m4a", "m4b", "aac", "wma", "opus", "ac3", "eac3", "dts", "mka",
            "ape", "wv", "tta", "tak", "mpc", "aif", "aiff", "aifc", "caf", "amr", "au", "snd", "ra", "mid", "midi",
            "dsf", "dff", "dsd", "shn", "alac", "weba", "spx", "mlp", "thd",
        )
        val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic")
    }
}
