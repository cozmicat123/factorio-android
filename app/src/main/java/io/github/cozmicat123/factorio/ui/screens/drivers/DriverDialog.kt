// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (DriverDialog.kt + DriverDetails.kt), GPL-3.0.
// 880 dp 3-tab dialog (Running / About / Settings) with colored status chips,
// clean GPU categorization, on-demand AdrenoTools downloads, and native Check + Speed test.
package io.github.cozmicat123.factorio.ui.screens.drivers

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.system.DisplaySize
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.Frame
import io.github.cozmicat123.factorio.ui.kit.FrameTabs
import io.github.cozmicat123.factorio.ui.kit.MATCH
import io.github.cozmicat123.factorio.ui.kit.Progress
import io.github.cozmicat123.factorio.ui.kit.SMALL_HEIGHT
import io.github.cozmicat123.factorio.ui.kit.SelectableList
import io.github.cozmicat123.factorio.ui.kit.Tone
import io.github.cozmicat123.factorio.ui.kit.WRAP
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.button
import io.github.cozmicat123.factorio.ui.kit.capped
import io.github.cozmicat123.factorio.ui.kit.checkBox
import io.github.cozmicat123.factorio.ui.kit.column
import io.github.cozmicat123.factorio.ui.kit.dpi
import io.github.cozmicat123.factorio.ui.kit.heading
import io.github.cozmicat123.factorio.ui.kit.label
import io.github.cozmicat123.factorio.ui.kit.link
import io.github.cozmicat123.factorio.ui.kit.listAndDetails
import io.github.cozmicat123.factorio.ui.kit.pad
import io.github.cozmicat123.factorio.ui.kit.row
import io.github.cozmicat123.factorio.ui.kit.say
import io.github.cozmicat123.factorio.ui.kit.scrollPane
import io.github.cozmicat123.factorio.ui.kit.shown
import io.github.cozmicat123.factorio.ui.kit.spacer
import io.github.cozmicat123.factorio.ui.kit.stack
import io.github.cozmicat123.factorio.ui.kit.statusLine
import io.github.cozmicat123.factorio.ui.kit.textField
import io.github.cozmicat123.factorio.ui.kit.withNote

class DriverDialog(private val launcher: LauncherActivity) {
    private sealed interface Entry {
        val key: String
        val name: String
        val subline: String

        data class BuiltIn(
            val choice: BackendChoice,
            override val name: String,
            override val subline: String,
            val forGpuOnly: Boolean,
            val available: Boolean,
            val unavailableReason: String,
            val about: String,
            val libraryName: String,
        ) : Entry {
            override val key: String = "builtin:${choice.id}"
        }

        data class Installed(
            val driver: DriverStore.InstalledDriver,
            val catalogSource: DriverCatalog.Source? = null,
        ) : Entry {
            override val key: String = "installed:${driver.id}"
            override val name: String = catalogSource?.name ?: driver.name
            override val subline: String = driver.releaseTag.ifBlank { driver.version.ifBlank { driver.libraryName } }
        }

        data class Catalog(
            val source: DriverCatalog.Source,
        ) : Entry {
            override val key: String = "catalog:${source.id}"
            override val name: String = source.name
            override val subline: String = "GitHub · ${source.author}"
        }
    }

    private val host = launcher.host
    private val paths = Paths(launcher)
    private val settings = Settings(launcher)

    private val list = SelectableList<String>(launcher, ROW_PAD, ::viewKey)
    private val entries = LinkedHashMap<String, Entry>()
    private var viewing = ""
    private var busy = false
    private var updatingOptions = false

    // Details pane (3 tabs: Running / About / Settings)
    private val detailName = heading(launcher, "", 20f).capped(1)
    private val detailChip = stateChip(launcher)
    private val detailSub = label(launcher, "", 13f, Factorio.MUTED).capped(1)

    private val facts = column(launcher, gap = 9)
    private val runningPane = scrollPane(facts)

    private val aboutByline = row(launcher) {}
    private val aboutText = label(launcher, "", 14f)
    private val aboutMeta = label(launcher, "", 13f, Factorio.FAINT)
    private val aboutPane = scrollPane(column(launcher, gap = 8) {
        add(aboutByline)
        add(aboutText)
        add(aboutMeta, top = 6)
    })

    private val checkboxes = column(launcher, gap = 6)
    private val optionsField = textField(launcher, "NAME=value …", 13f).apply {
        typeface = Typeface.MONOSPACE
        imeOptions = imeOptions or EditorInfo.IME_ACTION_DONE
        doAfterTextChanged {
            if (updatingOptions) return@doAfterTextChanged
            currentDriverKey()?.let { k -> settings.setDriverOptions(k, it?.toString().orEmpty()) }
        }
        setOnEditorActionListener { view, _, _ ->
            view.clearFocus()
            launcher.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
            true
        }
    }
    private val settingsNote = label(launcher, "For testing: NAME=value pairs, set when Factorio or Check runs.", 13f, Factorio.FAINT)
    private val resetBtn = button(launcher, "Reset", size = 14f) { resetDriverSettings() }
    private val settingsPane = scrollPane(column(launcher, gap = 6) {
        add(checkboxes)
        add(label(launcher, "Options", 13f, Factorio.MUTED, 600), top = 8)
        add(stack(launcher, Frame.SHALLOW, padding = 4) { add(optionsField) })
        add(settingsNote)
        add(row(launcher) {
            spacer()
            add(resetBtn, height = SMALL_HEIGHT)
        }, top = 6)
    })

    private val panes = listOf(runningPane, aboutPane, settingsPane)
    private val paneHolder = FrameLayout(launcher).apply {
        panes.forEach { add(it, MATCH, MATCH) }
    }
    private val tabs = FrameTabs(launcher, listOf("Running", "About", "Settings"), Frame.DEEP, vertical = false, ::showTab)

    private val detailsView = column(launcher) {
        add(tabs, WRAP, WRAP)
        add(stack(launcher, Frame.DEEP, padding = 12, gap = 10) {
            add(column(launcher, gap = 2) {
                add(row(launcher) {
                    add(detailName, 0, WRAP, weight = 1f)
                    add(detailChip, start = 8)
                })
                add(detailSub)
            })
            add(paneHolder, height = 0, weight = 1f)
        }, height = 0, weight = 1f).apply {
            (layoutParams as MarginLayoutParams).topMargin = -launcher.dpi(FrameTabs.OVERLAP)
        }
    }

    private val status = statusLine(launcher)
    private val progress = Progress(launcher)
    private val importBtn = button(launcher, "Import") {
        launcher.pickDriverZip { uri -> if (host.isOpen) importZip(uri) }
    }
    private val removeBtn = button(launcher, "Remove") { removeSelected() }
    private val checkBtn = button(launcher, "Check") { checkSelected() }
    private val useBtn = button(launcher, "Use", Tone.GREEN) { useSelected() }

    init {
        showTab(0)
    }

    fun show() {
        val phone = "${Gpu.name ?: "Unknown GPU"} · Android ${Build.VERSION.RELEASE}"
        val title = withNote(TITLE, phone, Factorio.FAINT, 15, gap = "   ")
        host.show(title, WIDTH, "Close", importBtn, removeBtn, checkBtn, useBtn) {
            listAndDetails(list, LIST_WIDTH, detailsView, PANES_HEIGHT)
            add(status)
            add(progress.view)
        }
        status.shown = false
        progress.view.shown = false
        rebuildList()
    }

    private fun showTab(index: Int) {
        tabs.selected = index
        panes.forEachIndexed { i, pane -> pane.shown = i == index }
    }

    private fun isEntryActive(entry: Entry): Boolean = when (entry) {
        is Entry.BuiltIn -> settings.backend == entry.choice
        is Entry.Installed -> settings.backend == entry.driver.backendChoice && settings.customDriverId == entry.driver.id
        is Entry.Catalog -> false
    }

    private fun driverKeyFor(entry: Entry): String? = when (entry) {
        is Entry.BuiltIn -> DriverProbe.driverKey(entry.choice)
        is Entry.Installed -> DriverProbe.driverKey(entry.driver.backendChoice, entry.driver.id)
        is Entry.Catalog -> null
    }

    private fun currentDriverKey(): String? = entries[viewing]?.let(::driverKeyFor)

    private fun stateOf(entry: Entry): ChipState {
        if (isEntryActive(entry)) return ChipState("In use", Tone.GREEN.face, Tone.GREEN.dark)
        val rec = driverKeyFor(entry)?.let { DriverProbe.readRecord(settings, it) }
        return when (entry) {
            is Entry.BuiltIn -> when {
                !entry.available -> ChipState("Gated", Tone.RED.face, Tone.RED.dark)
                rec != null && !rec.passed -> ChipState("Failed", Tone.RED.face, Tone.RED.dark)
                else -> ChipState("Ready", CHIP_BG, CHIP_INK)
            }
            is Entry.Installed -> when {
                rec != null && !rec.passed -> ChipState("Failed", Tone.RED.face, Tone.RED.dark)
                else -> ChipState("Ready", CHIP_BG, CHIP_INK)
            }
            is Entry.Catalog -> ChipState("Download", CHIP_BG, CHIP_INK)
        }
    }

    private fun rebuildList() {
        val profile = launcher.deviceProfile()
        val installed = DriverStore.list(paths)
        val avail = BackendPlanner.availableBackends(
            profile,
            hasCustomDriver = installed.any { it.kind == DriverStore.DriverKind.VULKAN },
            hasCustomGlDriver = installed.any { it.kind == DriverStore.DriverKind.OPENGL },
        ).associateBy { it.choice }
        entries.clear()
        list.clear()

        val forYourGpu = ArrayList<Entry>()
        val forAnyGpu = ArrayList<Entry>()

        if (profile.vendor == Vendor.ADRENO) {
            val kgsl = avail.getValue(BackendChoice.FREEDRENO_KGSL)
            forYourGpu += Entry.BuiltIn(
                choice = BackendChoice.FREEDRENO_KGSL,
                name = "Freedreno KGSL",
                subline = "Mesa 26.3.2 · KGSL",
                forGpuOnly = true,
                available = kgsl.available,
                unavailableReason = kgsl.reason,
                about = "Mesa 26.3.2 Gallium Freedreno OpenGL driver running directly over /dev/kgsl-3d0.",
                libraryName = "libEGL_mesa.so",
            )
        }

        val catalogSources = DriverCatalog.sourcesFor(profile.vendor)
        val matchedSourceIds = HashSet<String>()
        for (drv in installed) {
            val matched = if (drv.kind == DriverStore.DriverKind.VULKAN) {
                catalogSources.firstOrNull { src ->
                    src.id !in matchedSourceIds && matchesCatalog(drv, src)
                }
            } else null
            if (matched != null) matchedSourceIds += matched.id
            if (drv.kind == DriverStore.DriverKind.OPENGL && drv.vendor == Vendor.UNKNOWN) {
                forAnyGpu += Entry.Installed(drv, null)
            } else {
                forYourGpu += Entry.Installed(drv, matched)
            }
        }
        for (src in catalogSources) {
            if (src.id !in matchedSourceIds) {
                forYourGpu += Entry.Catalog(src)
            }
        }

        val sysVk = avail.getValue(BackendChoice.ZINK_SYSTEM)
        forAnyGpu += Entry.BuiltIn(
            choice = BackendChoice.ZINK_SYSTEM,
            name = "Phone's Vulkan",
            subline = "Mesa 26.3.2 · Zink",
            forGpuOnly = false,
            available = sysVk.available,
            unavailableReason = sysVk.reason,
            about = "Mesa 26.3.2 Zink OpenGL-over-Vulkan driver using the device's system Vulkan driver.",
            libraryName = "libEGL_mesa.so",
        )

        val ltwNative = avail.getValue(BackendChoice.LTW_NATIVE)
        forAnyGpu += Entry.BuiltIn(
            choice = BackendChoice.LTW_NATIVE,
            name = "Phone's OpenGL ES",
            subline = "LTW",
            forGpuOnly = false,
            available = ltwNative.available,
            unavailableReason = ltwNative.reason,
            about = "LTW OpenGL-to-GLES 3 wrapper running on the device's native OpenGL ES driver.",
            libraryName = "libltw.so",
        )

        fun addSection(headingText: String, items: List<Entry>) {
            if (items.isEmpty()) return
            list.addHeading(headingText)
            for (item in items) {
                entries[item.key] = item
                val chip = stateChip(launcher).apply { paint(stateOf(item)) }
                list.addRow(item.key, twoLineRow(item.name, item.subline), chip, titleLines = 2)
            }
        }

        addSection("For your GPU", forYourGpu)
        addSection("For any GPU", forAnyGpu)

        if (viewing.isEmpty() || viewing !in entries) {
            viewing = entries.values.firstOrNull(::isEntryActive)?.key ?: entries.keys.firstOrNull().orEmpty()
        }
        if (viewing.isNotEmpty()) viewKey(viewing)
    }

    private fun twoLineRow(title: String, sub: String): CharSequence =
        SpannableStringBuilder(withNote(title, sub, NOTE, 12, gap = "\n")).apply {
            setSpan(TypefaceSpan(Factorio.font(launcher, 400)), title.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    private fun viewKey(key: String) {
        val entry = entries[key] ?: return
        viewing = key
        list.select(key)

        val active = isEntryActive(entry)
        detailName.text = entry.name
        detailChip.paint(stateOf(entry))
        detailSub.text = entry.subline

        showRunning(entry, active)
        showAbout(entry)
        showSettings(entry)

        removeBtn.shown = entry is Entry.Installed
        removeBtn.isEnabled = !busy

        val canCheck = when (entry) {
            is Entry.BuiltIn -> entry.available || entry.choice == BackendChoice.ZINK_SYSTEM
            is Entry.Installed -> true
            is Entry.Catalog -> false
        }
        checkBtn.shown = canCheck
        checkBtn.isEnabled = !busy

        useBtn.text = when {
            active -> "In use"
            entry is Entry.Catalog -> "Download"
            else -> "Use"
        }
        useBtn.isEnabled = !busy && !active && (entry !is Entry.BuiltIn || entry.available)
    }

    private fun showRunning(entry: Entry, inUse: Boolean) {
        facts.removeAllViews()
        val profile = launcher.deviceProfile()
        val key = driverKeyFor(entry)
        val rec = key?.let { DriverProbe.readRecord(settings, it) }

        when (entry) {
            is Entry.Catalog -> {
                fact("Status", "Not downloaded")
                fact("Source", entry.source.repo)
            }
            is Entry.BuiltIn -> {
                fact("Driver check", when {
                    !entry.available -> entry.unavailableReason
                    rec != null -> rec.brief
                    else -> "Not checked yet"
                })
                if (rec != null && rec.speed.isNotEmpty()) fact("Speed test", rec.speedSummary())
                if (rec != null && rec.memoryTotalMb > 0) {
                    fact("GPU memory", "${rec.memoryTotalMb} MB (${rec.memoryAvailMb} MB free)")
                }
                if (rec != null && rec.vulkanFormats.isNotEmpty()) fact("Formats", rec.vulkanFormats)
                if (inUse) fact("Resolution", activeResolution())
                fact("Textures", textureModeSummary(entry.choice, profile, rec))
                val drvSettings = perDriverSettingsSummary(entry)
                if (drvSettings != null) fact("Settings", drvSettings)
                key?.let { settings.driverOptions(it) }?.takeIf { it.isNotEmpty() }?.let { fact("Options", it) }
            }
            is Entry.Installed -> {
                fact("Driver check", rec?.brief ?: "Not checked yet")
                if (rec != null && rec.speed.isNotEmpty()) fact("Speed test", rec.speedSummary())
                if (rec != null && rec.memoryTotalMb > 0) {
                    fact("GPU memory", "${rec.memoryTotalMb} MB (${rec.memoryAvailMb} MB free)")
                }
                if (rec != null && rec.vulkanFormats.isNotEmpty()) fact("Formats", rec.vulkanFormats)
                if (inUse) fact("Resolution", activeResolution())
                fact("Textures", textureModeSummary(entry.driver.backendChoice, profile, rec, entry.driver))
                val drvSettings = perDriverSettingsSummary(entry)
                if (drvSettings != null) fact("Settings", drvSettings)
                key?.let { settings.driverOptions(it) }?.takeIf { it.isNotEmpty() }?.let { fact("Options", it) }
                entry.catalogSource?.let { src ->
                    val updateBtn = button(launcher, "Check for update", size = 14f) {
                        checkForUpdate(entry.driver, src)
                    }.apply { isEnabled = !busy }
                    facts.add(row(launcher) {
                        add(label(launcher, "Updates", 15f, Factorio.FAINT), FACT_LABEL, WRAP)
                        add(updateBtn, WRAP, SMALL_HEIGHT)
                    })
                }
            }
        }
    }

    private fun showAbout(entry: Entry) {
        aboutByline.removeAllViews()
        when (entry) {
            is Entry.BuiltIn -> {
                aboutByline.add(label(launcher, "Bundled · ${entry.libraryName}", 13f, Factorio.FAINT))
                aboutText.text = entry.about
                aboutMeta.text = if (!entry.available) entry.unavailableReason else ""
            }
            is Entry.Installed -> {
                val src = entry.catalogSource
                if (src != null) {
                    aboutByline.add(label(launcher, "by ", 13f, Factorio.FAINT))
                    aboutByline.add(link(launcher, src.author, src.url, 13f))
                    aboutText.text = src.about
                } else if (entry.driver.kind == DriverStore.DriverKind.OPENGL) {
                    aboutByline.add(label(launcher, "External OpenGL/EGL · ${entry.driver.libraryName}", 13f, Factorio.FAINT))
                    aboutText.text = buildString {
                        append("External Bionic OpenGL/EGL driver loaded in an isolated linker namespace.")
                        if (entry.driver.mesaDriver.isNotBlank()) append(" Gallium driver: ${entry.driver.mesaDriver}.")
                        if (entry.driver.isGlesWrapper) append(" OpenGL-over-GLES wrapper route.")
                    }
                } else {
                    aboutByline.add(label(launcher, "Library: ${entry.driver.libraryName}", 13f, Factorio.FAINT))
                    aboutText.text = "AdrenoTools Vulkan driver running through Mesa 26.3.2 Zink."
                }
                aboutMeta.text = listOfNotNull(
                    "Library: ${entry.driver.libraryName}",
                    entry.driver.sourceFile.takeIf { it.isNotBlank() }?.let { "Archive: $it" },
                    entry.driver.releaseTag.ifBlank { entry.driver.version }.takeIf { it.isNotBlank() }?.let { "Version: $it" },
                ).joinToString(" · ")
            }
            is Entry.Catalog -> {
                aboutByline.add(label(launcher, "by ", 13f, Factorio.FAINT))
                aboutByline.add(link(launcher, entry.source.author, entry.source.url, 13f))
                aboutText.text = entry.source.about
                aboutMeta.text = "Repository: ${entry.source.repo}"
            }
        }
    }

    private fun showSettings(entry: Entry) {
        checkboxes.removeAllViews()
        val key = driverKeyFor(entry)
        val configurable = key != null

        when (entry) {
            is Entry.BuiltIn -> when (entry.choice) {
                BackendChoice.FREEDRENO_KGSL -> {
                    addDriverCheck("Sysmem rendering", "Render directly into system memory (FD_MESA_DEBUG=sysmem).", settings.freedrenoSysmem) {
                        settings.freedrenoSysmem = it
                        showRunning(entry, isEntryActive(entry))
                    }
                    addDriverCheck("Adreno 740 UBWC hint", "Enable tp_ubwc_flag_hint (keep off on Adreno 750).", settings.freedrenoUbwcFix) {
                        settings.freedrenoUbwcFix = it
                        showRunning(entry, isEntryActive(entry))
                    }
                }
                BackendChoice.LTW_NATIVE -> {
                    if (!launcher.deviceProfile().stockGlesHasBc) {
                        addDriverCheck("ASTC 4x4 texture cache", "Compress RGBA sprite atlases to ASTC 4x4 on disk.", settings.astcCache) {
                            settings.astcCache = it
                            showRunning(entry, isEntryActive(entry))
                        }
                    }
                }
                else -> {}
            }
            is Entry.Installed -> {
                if (entry.driver.isQualcommProprietary) {
                    val hint = if (paths.qglConfig.isFile) "Redirect qgl_config.txt via libfopenhook.so."
                    else "Place qgl_config.txt in app files to use this."
                    addDriverCheck("Use qgl_config.txt", hint, settings.useQglConfig) {
                        settings.useQglConfig = it
                        showRunning(entry, isEntryActive(entry))
                    }
                } else if (entry.driver.kind == DriverStore.DriverKind.OPENGL &&
                    entry.driver.isGlesWrapper &&
                    !launcher.deviceProfile().stockGlesHasBc
                ) {
                    addDriverCheck("ASTC 4x4 texture cache", "Compress RGBA sprite atlases to ASTC 4x4 on disk.", settings.astcCache) {
                        settings.astcCache = it
                        showRunning(entry, isEntryActive(entry))
                    }
                }
            }
            is Entry.Catalog -> {}
        }

        checkboxes.shown = checkboxes.childCount > 0
        optionsField.isEnabled = configurable
        resetBtn.isEnabled = configurable
        updatingOptions = true
        optionsField.setText(key?.let { settings.driverOptions(it) }.orEmpty())
        updatingOptions = false
    }

    private fun addDriverCheck(title: String, note: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        checkboxes.add(row(launcher) {
            add(label(launcher, title, 14f), 0, WRAP, weight = 1f)
            add(checkBox(launcher, checked, onChange))
        })
        if (note.isNotEmpty()) checkboxes.add(label(launcher, note, 13f, Factorio.FAINT))
    }

    private fun resetDriverSettings() {
        val entry = entries[viewing] ?: return
        val key = driverKeyFor(entry) ?: return
        settings.setDriverOptions(key, "")
        when (entry) {
            is Entry.BuiltIn -> when (entry.choice) {
                BackendChoice.FREEDRENO_KGSL -> {
                    settings.freedrenoSysmem = false
                    settings.freedrenoUbwcFix = false
                }
                BackendChoice.LTW_NATIVE -> {
                    settings.astcCache = !launcher.deviceProfile().stockGlesHasBc
                }
                else -> {}
            }
            is Entry.Installed -> when {
                entry.driver.isQualcommProprietary -> settings.useQglConfig = false
                entry.driver.kind == DriverStore.DriverKind.OPENGL && entry.driver.isGlesWrapper ->
                    settings.astcCache = !launcher.deviceProfile().stockGlesHasBc
            }
            is Entry.Catalog -> {}
        }
        viewKey(viewing)
    }

    private fun activeResolution(): CharSequence {
        val (w, h) = DisplaySize.scaled(launcher, settings.resolutionScale)
        val note = when (settings.resolutionScale) {
            100 -> "native"
            DisplaySize.DEFAULT_SCALE -> "default"
            else -> "${settings.resolutionScale}%"
        }
        return withNote("$w × $h", "· $note", Factorio.FAINT, 13, gap = " ")
    }

    private fun textureModeSummary(
        choice: BackendChoice,
        profile: BackendPlanner.DeviceProfile,
        rec: DriverProbe.Record?,
        custom: DriverStore.InstalledDriver? = null,
    ): String {
        val hasBc = when (choice) {
            BackendChoice.FREEDRENO_KGSL, BackendChoice.ZINK_CUSTOM, BackendChoice.ZINK_SYSTEM -> true
            BackendChoice.GL_CUSTOM -> (custom?.isGlesWrapper != true) || profile.stockGlesHasBc
            BackendChoice.LTW_NATIVE -> profile.stockGlesHasBc
        }
        val low = hasBc && settings.spriteQuality == SpriteQuality.LOW
        val astc = !hasBc && settings.astcCache
        val gpuComp = BackendPlanner.canUseGpuCompression(profile, choice, rec, low, astc)
        return when {
            low -> "Low sprites (half-size BC)"
            hasBc && gpuComp -> "Compressed (BC / GPU)"
            hasBc -> "Compressed (BC / CPU)"
            astc && settings.spriteQuality == SpriteQuality.LOW -> "Normal sprites · ASTC 4x4 cache"
            astc -> "ASTC 4x4 cache"
            else -> "Uncompressed"
        }
    }

    private fun perDriverSettingsSummary(entry: Entry): String? = when (entry) {
        is Entry.BuiltIn -> when (entry.choice) {
            BackendChoice.FREEDRENO_KGSL -> listOfNotNull(
                "Sysmem".takeIf { settings.freedrenoSysmem },
                "A740 UBWC".takeIf { settings.freedrenoUbwcFix },
            ).joinToString(", ").ifEmpty { "Default" }
            BackendChoice.LTW_NATIVE -> {
                if (launcher.deviceProfile().stockGlesHasBc) null
                else if (settings.astcCache) "ASTC 4x4 cache" else "Default"
            }
            else -> null
        }
        is Entry.Installed -> when {
            entry.driver.isQualcommProprietary -> if (settings.useQglConfig) "qgl_config.txt" else "Default"
            entry.driver.kind == DriverStore.DriverKind.OPENGL &&
                entry.driver.isGlesWrapper &&
                !launcher.deviceProfile().stockGlesHasBc ->
                if (settings.astcCache) "ASTC 4x4 cache" else "Default"
            else -> null
        }
        is Entry.Catalog -> null
    }

    private fun fact(what: String, value: CharSequence) = facts.add(row(launcher, Gravity.TOP) {
        add(label(launcher, what, 15f, Factorio.FAINT), FACT_LABEL, WRAP)
        add(label(launcher, value, 15f), 0, WRAP, weight = 1f)
    })

    private fun useSelected() {
        if (busy) return
        when (val entry = entries[viewing] ?: return) {
            is Entry.BuiltIn -> {
                settings.backend = entry.choice
                status.say("Selected ${entry.name}. Applies on next launch.")
                rebuildList()
            }
            is Entry.Installed -> {
                settings.customDriverId = entry.driver.id
                settings.backend = entry.driver.backendChoice
                status.say("Selected ${entry.name}. Applies on next launch.")
                rebuildList()
            }
            is Entry.Catalog -> downloadFromCatalog(entry.source)
        }
    }

    private fun checkSelected() {
        if (busy) return
        val entry = entries[viewing] ?: return
        val (choice, custom) = when (entry) {
            is Entry.BuiltIn -> entry.choice to null
            is Entry.Installed -> entry.driver.backendChoice to entry.driver
            is Entry.Catalog -> return
        }
        startWork("Checking ${entry.name}")
        background("driver-check", {
            DriverProbe.runFullCheck(launcher, choice, custom) { text, done ->
                launcher.runOnUiThread { progress.show(text, done) }
            }
        }) { res ->
            finishWork()
            res.onSuccess { rec ->
                val speed = rec.speedSummary().takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                status.say("${rec.brief}$speed. See Logs → Driver check.", error = !rec.passed)
            }.onFailure { err ->
                status.say(err.message ?: "Driver check failed.", error = true)
            }
            rebuildList()
        }
    }

    private fun removeSelected() {
        if (busy) return
        val entry = entries[viewing] as? Entry.Installed ?: return
        val key = DriverProbe.driverKey(entry.driver.backendChoice, entry.driver.id)
        DriverStore.remove(paths, entry.driver.id)
        settings.setDriverCheckJson(key, null)
        settings.setDriverOptions(key, "")
        if (settings.customDriverId == entry.driver.id) {
            settings.customDriverId = ""
            if (settings.backend == entry.driver.backendChoice) {
                settings.backend = BackendPlanner.defaultBackendFor(launcher.deviceProfile())
            }
        }
        status.say("Removed ${entry.name}.")
        viewing = ""
        rebuildList()
    }

    private fun importZip(uri: Uri) {
        if (busy) return
        startWork("Validating driver archive")
        val vendor = launcher.deviceVendor()
        background("import-driver", { DriverStore.importFromUri(launcher, uri, vendor) }) { res ->
            finishWork()
            res.onSuccess { drv ->
                settings.customDriverId = drv.id
                settings.backend = drv.backendChoice
                LauncherLog.write(paths.launcherLog, "Imported custom driver: ${drv.name} (${drv.libraryName})")
                status.say("Added ${drv.name}.")
                viewing = "installed:${drv.id}"
                rebuildList()
            }.onFailure { err ->
                LauncherLog.write(paths.launcherLog, "Driver import rejected: ${err.message}")
                status.say(err.message ?: "Driver import failed.", error = true)
                viewKey(viewing)
            }
        }
    }

    private fun downloadFromCatalog(src: DriverCatalog.Source) {
        startWork("Checking ${src.repo}")
        val vendor = launcher.deviceVendor()
        background("dl-driver", {
            val rel = DriverCatalog.resolveLatest(src)
            launcher.runOnUiThread { progress.show("Downloading ${rel.assetName}", 0f) }
            DriverStore.downloadAndInstall(paths, rel, vendor) { pct ->
                launcher.runOnUiThread { progress.show("Downloading ${rel.assetName}", pct / 100f) }
            }
        }) { res ->
            finishWork()
            res.onSuccess { drv ->
                settings.customDriverId = drv.id
                settings.backend = drv.backendChoice
                LauncherLog.write(paths.launcherLog, "Downloaded driver: ${drv.name} (${drv.libraryName})")
                status.say("Installed ${drv.name}.")
                viewing = "installed:${drv.id}"
                rebuildList()
            }.onFailure { err ->
                LauncherLog.write(paths.launcherLog, "Driver download failed (${src.repo}): ${err.message}")
                status.say(err.message ?: "Download failed.", error = true)
                viewKey(viewing)
            }
        }
    }

    private fun matchesCatalog(drv: DriverStore.InstalledDriver, src: DriverCatalog.Source): Boolean {
        if (drv.sourceId.isNotBlank()) return drv.sourceId == src.id
        if (drv.sourceFile.isBlank()) return false
        return src.assetKeywords.all { kw -> drv.sourceFile.contains(kw, ignoreCase = true) } &&
            src.excludeKeywords.none { ex -> drv.sourceFile.contains(ex, ignoreCase = true) }
    }

    private fun checkForUpdate(drv: DriverStore.InstalledDriver, src: DriverCatalog.Source) {
        if (busy) return
        startWork("Checking ${src.repo}")
        val vendor = launcher.deviceVendor()
        background("update-driver", {
            val rel = DriverCatalog.resolveLatest(src)
            val alreadyLatest = (drv.assetSha256.isNotBlank() && rel.expectedSha256 != null &&
                drv.assetSha256.equals(rel.expectedSha256, ignoreCase = true)) ||
                (drv.releaseTag.isNotBlank() && drv.releaseTag == rel.tag && drv.sourceFile == rel.assetName) ||
                (drv.releaseTag.isBlank() && drv.sourceFile == rel.assetName)
            if (alreadyLatest) {
                rel to null
            } else {
                launcher.runOnUiThread { progress.show("Downloading ${rel.assetName}", 0f) }
                val updated = DriverStore.downloadAndInstall(paths, rel, vendor) { pct ->
                    launcher.runOnUiThread { progress.show("Downloading ${rel.assetName}", pct / 100f) }
                }
                rel to updated
            }
        }) { res ->
            finishWork()
            res.onSuccess { (rel, updated) ->
                if (updated == null) {
                    status.say("Already up to date (${rel.tag}).")
                    viewKey(viewing)
                } else {
                    if (updated.id != drv.id) {
                        val oldKey = DriverProbe.driverKey(drv.backendChoice, drv.id)
                        val newKey = DriverProbe.driverKey(updated.backendChoice, updated.id)
                        val oldOpts = settings.driverOptions(oldKey)
                        if (oldOpts.isNotBlank()) settings.setDriverOptions(newKey, oldOpts)
                        settings.setDriverOptions(oldKey, "")
                        settings.setDriverCheckJson(oldKey, null)
                        if (settings.customDriverId == drv.id) settings.customDriverId = updated.id
                        DriverStore.remove(paths, drv.id)
                    }
                    LauncherLog.write(paths.launcherLog, "Updated ${src.name} to ${rel.tag} (${updated.libraryName})")
                    status.say("Updated ${src.name} to ${rel.tag}.")
                    viewing = "installed:${updated.id}"
                    rebuildList()
                }
            }.onFailure { err ->
                LauncherLog.write(paths.launcherLog, "Update check failed (${src.repo}): ${err.message}")
                status.say(err.message ?: "Update check failed.", error = true)
                viewKey(viewing)
            }
        }
    }

    private fun startWork(labelText: String) {
        busy = true
        useBtn.isEnabled = false
        checkBtn.isEnabled = false
        removeBtn.isEnabled = false
        importBtn.isEnabled = false
        status.shown = false
        progress.show(labelText, 0f)
        progress.view.shown = true
    }

    private fun finishWork() {
        busy = false
        importBtn.isEnabled = true
        progress.view.shown = false
    }

    private data class ChipState(val text: String, val face: Int, val ink: Int)

    private fun stateChip(context: Context) = label(context, "", 12f, weight = 600).apply { pad(6, 2) }

    private fun TextView.paint(state: ChipState) {
        text = state.text
        setBackgroundColor(state.face)
        setTextColor(state.ink)
    }

    private companion object {
        const val TITLE = "Graphics driver"
        const val NOTE = 0xFF2A2A2A.toInt()
        const val CHIP_BG = 0xFF555455.toInt()
        const val CHIP_INK = 0xFFE6E1DA.toInt()
        const val WIDTH = 880
        const val LIST_WIDTH = 340
        const val PANES_HEIGHT = 330
        const val ROW_PAD = 11
        const val FACT_LABEL = 118
    }
}
