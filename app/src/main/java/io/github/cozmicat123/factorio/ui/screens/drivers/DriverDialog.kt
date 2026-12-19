// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (DriverDialog.kt), GPL-3.0.
// Supports built-in backends (Freedreno KGSL, Patched LTW Native/ANGLE, Zink) +
// curated on-demand AdrenoTools downloads (Turnip, PanVK, RADV) + manual .zip import.
package io.github.cozmicat123.factorio.ui.screens.drivers

import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.View
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.runtime.GLESProvider
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.Frame
import io.github.cozmicat123.factorio.ui.kit.Progress
import io.github.cozmicat123.factorio.ui.kit.SelectableList
import io.github.cozmicat123.factorio.ui.kit.Tone
import io.github.cozmicat123.factorio.ui.kit.WRAP
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.button
import io.github.cozmicat123.factorio.ui.kit.capped
import io.github.cozmicat123.factorio.ui.kit.column
import io.github.cozmicat123.factorio.ui.kit.heading
import io.github.cozmicat123.factorio.ui.kit.label
import io.github.cozmicat123.factorio.ui.kit.listAndDetails
import io.github.cozmicat123.factorio.ui.kit.say
import io.github.cozmicat123.factorio.ui.kit.scrollPane
import io.github.cozmicat123.factorio.ui.kit.shown
import io.github.cozmicat123.factorio.ui.kit.stack
import io.github.cozmicat123.factorio.ui.kit.statusLine
import io.github.cozmicat123.factorio.ui.kit.withNote
import java.io.File

class DriverDialog(private val launcher: LauncherActivity) {
    private val host = launcher.host
    private val paths = Paths(launcher)
    private val settings = Settings(launcher)

    private val list = SelectableList<String>(launcher, 8, ::selectKey)
    private val detailTitle = heading(launcher, "", 19f)
    private val detailSubtitle = label(launcher, "", 13f, Factorio.MUTED)
    private val detailBody = label(launcher, "", 14f)
    private val detailsView = stack(launcher, Frame.DEEP, padding = 10, gap = 6) {
        add(detailTitle)
        add(detailSubtitle)
        add(scrollPane(column(launcher) { add(detailBody) }), height = 0, weight = 1f)
    }

    private val status = statusLine(launcher)
    private val progress = Progress(launcher)
    private val importBtn = button(launcher, "Import .zip") {
        launcher.pickDriverZip { uri -> if (host.isOpen) importZip(uri) }
    }
    private val removeBtn = button(launcher, "Remove") { removeSelected() }
    private val actionBtn = button(launcher, "Use", Tone.GREEN) { applySelected() }

    private var selectedKey = ""
    private var busy = false

    fun show() {
        val phone = "${Gpu.name ?: "Unknown GPU"} · Android ${Build.VERSION.RELEASE}"
        val title = withNote("Graphics backend & drivers", phone, Factorio.FAINT, 14, gap = "   ")
        host.show(title, 660, "Close", importBtn, removeBtn, actionBtn) {
            listAndDetails(list, 250, detailsView, 250)
            add(status)
            add(progress.view)
        }
        status.shown = false
        progress.view.shown = false
        rebuildList()
    }

    private fun currentProfile(): BackendPlanner.DeviceProfile {
        val renderer = Gpu.renderer.orEmpty()
        return BackendPlanner.DeviceProfile(
            vendor = launcher.deviceVendor(),
            renderer = renderer,
            hasKgsl = File("/dev/kgsl-3d0").canRead(),
            hasVulkan11 = Gpu.hasVulkan(launcher),
            hasSystemAngle = GLESProvider.hasSystemAngle(),
            stockGlesIsAngle = renderer.startsWith("ANGLE ("),
            stockGlesHasBc = "BC" in Gpu.textureFormats,
            systemZinkSupported = settings.systemZinkProbed && settings.systemZinkCapOk,
            systemZinkReason = settings.systemZinkCapReason,
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    private fun rebuildList() {
        val profile = currentProfile()
        val installed = DriverStore.list(paths)
        val avail = BackendPlanner.availableBackends(profile, installed.isNotEmpty())
        list.clear()

        list.addHeading("Built-in backends")
        for (item in avail) {
            if (item.choice == BackendChoice.ZINK_CUSTOM) continue
            val key = "backend:${item.choice.id}"
            val tag = when {
                settings.backend == item.choice -> "In use"
                item.available -> "Ready"
                else -> "Gated"
            }
            list.addRow(key, item.choice.label, chip(tag, settings.backend == item.choice, !item.available))
        }

        if (installed.isNotEmpty()) {
            list.addHeading("Installed Vulkan drivers (Zink)")
            for (drv in installed) {
                val key = "installed:${drv.id}"
                val active = settings.backend == BackendChoice.ZINK_CUSTOM && settings.customDriverId == drv.id
                list.addRow(
                    key,
                    withNote(drv.name, drv.libraryName, Factorio.NOTE_ON_GREY, 11, gap = "\n"),
                    chip(if (active) "In use" else "Ready", active, false),
                    titleLines = 2,
                )
            }
        }

        val catalog = DriverCatalog.sourcesFor(profile.vendor)
        if (catalog.isNotEmpty()) {
            list.addHeading("Download for ${profile.vendor.label} (GitHub)")
            for (src in catalog) {
                list.addRow("catalog:${src.id}", src.name, chip("Get", false, false))
            }
        }

        if (selectedKey.isEmpty() || selectedKey !in list) {
            selectedKey = if (settings.backend == BackendChoice.ZINK_CUSTOM && settings.customDriverId.isNotBlank()) {
                "installed:${settings.customDriverId}"
            } else {
                "backend:${settings.backend.id}"
            }
            if (selectedKey !in list) selectedKey = "backend:${BackendChoice.AUTO.id}"
        }
        selectKey(selectedKey)
    }

    private fun selectKey(key: String) {
        selectedKey = key
        list.select(key)
        val profile = currentProfile()
        val installed = DriverStore.list(paths)
        removeBtn.shown = key.startsWith("installed:")

        when {
            key.startsWith("backend:") -> {
                val id = key.removePrefix("backend:")
                val choice = BackendChoice.entries.firstOrNull { it.id == id } ?: BackendChoice.AUTO
                val item = BackendPlanner.availableBackends(profile, installed.isNotEmpty()).first { it.choice == choice }
                detailTitle.text = choice.label
                detailSubtitle.text = if (item.available) "Built-in · Ready" else "Unavailable on this device"
                detailBody.text = item.reason
                actionBtn.text = if (settings.backend == choice) "In use" else "Use"
                actionBtn.isEnabled = !busy && item.available && settings.backend != choice
            }
            key.startsWith("installed:") -> {
                val drv = installed.firstOrNull { it.id == key.removePrefix("installed:") } ?: return
                val active = settings.backend == BackendChoice.ZINK_CUSTOM && settings.customDriverId == drv.id
                detailTitle.text = drv.name
                detailSubtitle.text = "${drv.libraryName} · ${drv.vendor.label}"
                detailBody.text = buildString {
                    append("Archive: ${drv.sourceFile}\n")
                    if (drv.version.isNotBlank()) append("Version: ${drv.version}\n")
                    append("Runs via Mesa 26.3 Zink + mojoexec isolated linker namespace.")
                }
                actionBtn.text = if (active) "In use" else "Use with Zink"
                actionBtn.isEnabled = !busy && !active
                removeBtn.isEnabled = !busy
            }
            key.startsWith("catalog:") -> {
                val src = DriverCatalog.SOURCES.firstOrNull { it.id == key.removePrefix("catalog:") } ?: return
                detailTitle.text = src.name
                detailSubtitle.text = "GitHub: ${src.repo}"
                detailBody.text = src.about + "\n\nDownloaded on-demand, verified for ARM64 ELF & GPU compatibility before install."
                actionBtn.text = "Download"
                actionBtn.isEnabled = !busy
            }
        }
    }

    private fun applySelected() {
        if (busy) return
        when {
            selectedKey.startsWith("backend:") -> {
                val id = selectedKey.removePrefix("backend:")
                settings.backend = BackendChoice.entries.firstOrNull { it.id == id } ?: BackendChoice.AUTO
                status.say("Selected ${settings.backend.label}. Applies on next launch.")
                rebuildList()
            }
            selectedKey.startsWith("installed:") -> {
                val id = selectedKey.removePrefix("installed:")
                settings.customDriverId = id
                settings.backend = BackendChoice.ZINK_CUSTOM
                status.say("Selected custom Vulkan driver with Zink. Applies on next launch.")
                rebuildList()
            }
            selectedKey.startsWith("catalog:") -> {
                val src = DriverCatalog.SOURCES.firstOrNull { it.id == selectedKey.removePrefix("catalog:") } ?: return
                downloadFromCatalog(src)
            }
        }
    }

    private fun removeSelected() {
        if (busy || !selectedKey.startsWith("installed:")) return
        val id = selectedKey.removePrefix("installed:")
        DriverStore.remove(paths, id)
        if (settings.customDriverId == id) {
            settings.customDriverId = ""
            if (settings.backend == BackendChoice.ZINK_CUSTOM) {
                settings.backend = BackendChoice.AUTO
            }
        }
        status.say("Removed driver.")
        selectedKey = ""
        rebuildList()
    }

    private fun importZip(uri: Uri) {
        if (busy) return
        busy = true
        status.say("Validating driver archive…")
        actionBtn.isEnabled = false
        importBtn.isEnabled = false
        val vendor = launcher.deviceVendor()
        background("import-driver", { DriverStore.importFromUri(launcher, uri, vendor) }) { res ->
            busy = false
            importBtn.isEnabled = true
            res.onSuccess { drv ->
                settings.customDriverId = drv.id
                settings.backend = BackendChoice.ZINK_CUSTOM
                LauncherLog.write(paths.launcherLog, "Imported custom driver: ${drv.name} (${drv.libraryName})")
                status.say("Imported ${drv.name} and selected for Zink.")
                selectedKey = "installed:${drv.id}"
                rebuildList()
            }.onFailure { err ->
                LauncherLog.write(paths.launcherLog, "Driver import rejected: ${err.message}")
                status.say(err.message ?: "Driver import failed.", error = true)
                selectKey(selectedKey)
            }
        }
    }

    private fun downloadFromCatalog(src: DriverCatalog.Source) {
        busy = true
        actionBtn.isEnabled = false
        importBtn.isEnabled = false
        progress.view.shown = true
        progress.show("Checking ${src.repo}…", 0f)
        val vendor = launcher.deviceVendor()
        background("dl-driver", {
            val rel = DriverCatalog.resolveLatest(src)
            launcher.runOnUiThread { progress.show("Downloading ${rel.assetName}", 0f) }
            DriverStore.downloadAndInstall(paths, rel, vendor) { pct ->
                launcher.runOnUiThread { progress.show("Downloading ${rel.assetName}", pct / 100f) }
            }
        }) { res ->
            busy = false
            importBtn.isEnabled = true
            progress.view.shown = false
            res.onSuccess { drv ->
                settings.customDriverId = drv.id
                settings.backend = BackendChoice.ZINK_CUSTOM
                LauncherLog.write(paths.launcherLog, "Downloaded driver: ${drv.name} (${drv.libraryName})")
                status.say("Installed ${drv.name} and selected for Zink.")
                selectedKey = "installed:${drv.id}"
                rebuildList()
            }.onFailure { err ->
                LauncherLog.write(paths.launcherLog, "Driver download failed (${src.repo}): ${err.message}")
                status.say(err.message ?: "Download failed.", error = true)
                selectKey(selectedKey)
            }
        }
    }

    private fun chip(text: String, active: Boolean, muted: Boolean): View =
        label(launcher, text, 12f, if (active) Tone.GREEN.dark else if (muted) Factorio.FAINT else Color.BLACK, 600).capped(1)
}
