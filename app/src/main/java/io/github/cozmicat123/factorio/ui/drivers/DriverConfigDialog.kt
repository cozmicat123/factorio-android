// Adapted from MojoLauncher/MojoLauncher@803b104c (DriverConfigDialog.java & DriverViewAdapter.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.drivers

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.mojo.PackageAdapter
import io.github.cozmicat123.factorio.ui.mojo.PackageSelector
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout

class DriverConfigDialog(
    private val launcher: LauncherActivity,
    private val onChanged: () -> Unit,
) : PackageSelector() {
    private val paths = Paths(launcher)
    private val settings = Settings(launcher)

    override fun getTitleRes(): Int = R.string.driver_config_title
    override fun getPositiveButtonText(): Int = R.string.driver_config_import
    override fun getNeutralButtonText(): Int = R.string.driver_config_delete
    override fun getEditingButtonLabel(): Int = R.string.driver_config_select

    override fun createAdapter(context: Context, dialog: PackageSelector): PackageAdapter<*> =
        DriverAdapter(this)

    override fun refresh() {
        (mAdapter as? DriverAdapter)?.reload()
        super.refresh()
    }

    override fun onPositive(context: Context, unusedLauncher: ActivityResultLauncher<Any>?) {
        if (!ProgressLayout.ensureNoOngoingTasks(launcher)) return
        val vendor = launcher.deviceVendor()
        val sources = DriverCatalog.sourcesFor(vendor)
        val labels = ArrayList<String>().apply {
            add("Import driver archive (.zip)")
            for (src in sources) {
                add("Download ${src.name}")
            }
        }.toTypedArray()

        AlertDialog.Builder(launcher)
            .setTitle("Add graphics driver")
            .setItems(labels) { _, which ->
                if (which == 0) {
                    launcher.pickDriverZip { uri -> importZip(uri) }
                } else {
                    downloadSource(sources[which - 1])
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importZip(uri: Uri) {
        ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, 0, "Importing driver…")
        background("import-driver", {
            DriverStore.importFromUri(launcher, uri, launcher.deviceVendor())
        }) { res ->
            ProgressLayout.clearProgress(ProgressLayout.DRIVER_INSTALL)
            res.onSuccess { drv ->
                selectDriver(drv)
                LauncherLog.write(paths.launcherLog, "Imported driver: ${drv.name} (${drv.kind.id})")
                Toast.makeText(launcher, "Installed ${drv.name}", Toast.LENGTH_SHORT).show()
                onChanged()
                show()
            }.onFailure { err ->
                Toast.makeText(launcher, err.message ?: "Driver import failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun downloadSource(src: DriverCatalog.Source) {
        ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, 0, "Checking ${src.name}…")
        background("dl-driver", {
            val rel = DriverCatalog.resolveLatest(src)
            ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, 5, "Downloading ${rel.assetName}…")
            DriverStore.downloadAndInstall(paths, rel, launcher.deviceVendor()) { pct ->
                ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, pct, "Downloading ${src.name}: $pct%")
            }
        }) { res ->
            ProgressLayout.clearProgress(ProgressLayout.DRIVER_INSTALL)
            res.onSuccess { drv ->
                selectDriver(drv)
                LauncherLog.write(paths.launcherLog, "Downloaded driver: ${drv.name} (${drv.releaseTag})")
                Toast.makeText(launcher, "Installed ${drv.name}", Toast.LENGTH_SHORT).show()
                onChanged()
                show()
            }.onFailure { err ->
                Toast.makeText(launcher, err.message ?: "Download failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun selectDriver(drv: DriverStore.InstalledDriver) {
        settings.backend = drv.backendChoice
        settings.customDriverId = drv.id
    }

    private fun showDriverDetails(drv: DriverStore.InstalledDriver) {
        val key = DriverProbe.driverKey(drv.backendChoice, drv.id)
        val rec = DriverProbe.readRecord(settings, key)
        val src = DriverCatalog.SOURCES.firstOrNull { it.id == drv.sourceId }
        val info = buildString {
            append("Type: ").append(if (drv.kind == DriverStore.DriverKind.OPENGL) "OpenGL / EGL" else "Vulkan (Zink)")
            if (drv.version.isNotBlank()) append("\nVersion: ").append(drv.version)
            if (drv.releaseTag.isNotBlank()) append("\nRelease: ").append(drv.releaseTag)
            append("\nLibrary: ").append(drv.libraryName)
            if (rec != null) {
                append("\nLast check: ").append(rec.brief)
                if (rec.renderer.isNotBlank()) append("\nRenderer: ").append(rec.renderer)
                if (rec.speed.isNotEmpty()) append("\nSpeed: ").append(rec.speedSummary())
            }
            val opts = settings.driverOptions(key)
            if (opts.isNotBlank()) append("\nEnv options: ").append(opts)
        }
        AlertDialog.Builder(launcher)
            .setTitle(drv.name)
            .setMessage(info)
            .setPositiveButton("Test") { _, _ -> runCheckForDriver(drv) }
            .setNeutralButton("Env options") { _, _ -> editDriverOptions(drv, key) }
            .apply {
                if (src != null) setNegativeButton("Update") { _, _ -> downloadSource(src) }
                else setNegativeButton(android.R.string.ok, null)
            }
            .show()
    }

    private fun editDriverOptions(drv: DriverStore.InstalledDriver, key: String) {
        val input = EditText(launcher).apply {
            setSingleLine(true)
            hint = "NAME=value …"
            setText(settings.driverOptions(key))
        }
        AlertDialog.Builder(launcher)
            .setTitle("${drv.name} env options")
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                settings.setDriverOptions(key, input.text.toString())
                onChanged()
            }
            .setNeutralButton("Clear") { _, _ ->
                settings.setDriverOptions(key, "")
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runCheckForDriver(drv: DriverStore.InstalledDriver) {
        if (!ProgressLayout.ensureNoOngoingTasks(launcher)) return
        close()
        ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, 0, "Checking ${drv.name}…")
        background("check-driver", {
            DriverProbe.runFullCheck(launcher, drv.backendChoice, drv) { step, frac ->
                ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, (frac * 100).toInt(), "${drv.name}: $step")
            }
        }) { res ->
            ProgressLayout.clearProgress(ProgressLayout.DRIVER_CHECK)
            onChanged()
            res.onSuccess { rec ->
                val summary = buildString {
                    append("Result: ").append(rec.brief)
                    if (rec.renderer.isNotBlank()) append("\nRenderer: ").append(rec.renderer)
                    if (rec.speed.isNotEmpty()) append("\nSpeed: ").append(rec.speedSummary())
                    if (rec.gated && rec.gatedReason.isNotBlank()) append("\nReason: ").append(rec.gatedReason)
                }
                AlertDialog.Builder(launcher)
                    .setTitle(drv.name)
                    .setMessage(summary)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }.onFailure { err ->
                Toast.makeText(launcher, err.message ?: "Driver check failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private inner class DriverAdapter(dialog: PackageSelector) : PackageAdapter<DriverAdapter.Holder>(dialog) {
        private val items = ArrayList<DriverStore.InstalledDriver>()

        init {
            reload()
        }

        fun reload() {
            val vendor = launcher.deviceVendor()
            items.clear()
            items.addAll(
                DriverStore.list(paths).filter {
                    it.vendor == DriverCatalog.Vendor.UNKNOWN || it.vendor == vendor
                },
            )
        }

        override fun getItemCount(): Int = items.size.coerceAtLeast(1)

        override fun abstractHolder(recyclableView: View): Holder = Holder(recyclableView)

        override fun onBindViewHolder(holder: Holder, position: Int) {
            if (items.isEmpty()) holder.bind(null, position) else holder.bind(items[position], position)
        }

        inner class Holder(itemView: View) : AbstractHolder<DriverStore.InstalledDriver?>(itemView) {
            private var current: DriverStore.InstalledDriver? = null

            init {
                mSetDefaultButton.setOnClickListener {
                    val drv = current ?: return@setOnClickListener
                    selectDriver(drv)
                    onChanged()
                    dialog.close()
                }
                mDeleteButton.setOnClickListener {
                    val drv = current ?: return@setOnClickListener
                    DriverStore.remove(paths, drv.id)
                    if (settings.customDriverId == drv.id) {
                        settings.customDriverId = ""
                        if (settings.backend == Settings.BackendChoice.ZINK_CUSTOM ||
                            settings.backend == Settings.BackendChoice.GL_CUSTOM
                        ) {
                            settings.backend = BackendPlanner.defaultBackendFor(launcher.deviceProfile())
                        }
                    }
                    reload()
                    onChanged()
                    @SuppressLint("NotifyDataSetChanged")
                    notifyDataSetChanged()
                }
                itemView.setOnClickListener {
                    val drv = current ?: return@setOnClickListener
                    if (!isEditing()) showDriverDetails(drv)
                }
            }

            override fun bind(entry: DriverStore.InstalledDriver?, pos: Int) {
                current = entry
                if (entry == null) {
                    mNameTextView.text = "No custom drivers installed"
                    mExtraNameTextView.text = "Tap ADD to import a .zip or download recommended"
                    mSetDefaultButton.visibility = View.GONE
                    mDeleteButton.visibility = View.GONE
                    return
                }
                val key = DriverProbe.driverKey(entry.backendChoice, entry.id)
                val rec = DriverProbe.readRecord(settings, key)
                val kindLabel = if (entry.kind == DriverStore.DriverKind.OPENGL) "OpenGL" else "Vulkan"
                val extra = listOfNotNull(
                    kindLabel,
                    entry.version.takeIf { it.isNotBlank() } ?: entry.releaseTag.takeIf { it.isNotBlank() },
                    rec?.brief,
                ).joinToString(" · ")

                mNameTextView.text = entry.name
                mExtraNameTextView.text = extra

                val active = settings.customDriverId == entry.id && settings.backend == entry.backendChoice
                mSetDefaultButton.visibility = if (isEditing()) View.GONE else View.VISIBLE
                mDeleteButton.visibility = if (isEditing()) View.VISIBLE else View.GONE
                mSetDefaultButton.isEnabled = !active
                mSetDefaultButton.setText(if (active) R.string.driver_config_already_used else R.string.driver_config_use)
            }
        }
    }
}
