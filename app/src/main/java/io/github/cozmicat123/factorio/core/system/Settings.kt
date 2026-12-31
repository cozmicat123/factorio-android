// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/system/Settings.kt), GPL-3.0.
// Every key here maps directly to an active UI control and runtime consumer. Zero telemetry.
package io.github.cozmicat123.factorio.core.system

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONObject
import kotlin.enums.enumEntries
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class Settings(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(prefs(context))

    var backend by prefs.choice(BACKEND, BackendChoice.LTW_NATIVE)
    var customDriverId by prefs.string(CUSTOM_DRIVER_ID, "")
    var resolutionScale by prefs.int(RESOLUTION_SCALE, DisplaySize.DEFAULT_SCALE)
    var spriteQuality by prefs.choice(SPRITE_QUALITY, SpriteQuality.HIGH)
    var lightGraphics by prefs.bool(LIGHT_GRAPHICS, false)
    var lightLoading by prefs.bool(LIGHT_LOADING, false)
    var fastStart by prefs.bool(FAST_START, true)
    var astcCache by prefs.bool(ASTC_CACHE, true)
    var useAngle by prefs.bool(USE_ANGLE, false)
    var ignoreNotch by prefs.bool(IGNORE_NOTCH, false)
    var sustainedPerformance by prefs.bool(SUSTAINED_PERFORMANCE, false)
    var bigCoreAffinity by prefs.bool(BIG_CORE_AFFINITY, false)
    var freedrenoSysmem by prefs.bool(FREEDRENO_SYSMEM, false)
    var freedrenoUbwcFix by prefs.bool(FREEDRENO_UBWC_FIX, false)
    var useQglConfig by prefs.bool(USE_QGL_CONFIG, false)
    var pauseInBackground by prefs.bool(PAUSE_IN_BG, true)
    var detailedLogs by prefs.bool(DETAILED_LOGS, false)
    var defaultsApplied by prefs.bool(DEFAULTS_APPLIED, false)
    var skipNotificationPrompt by prefs.bool(SKIP_NOTIFICATION_PROMPT, false)
    var selectedSave by prefs.string(SELECTED_SAVE, "")
    var consecutiveEarlyCrashes by prefs.int(EARLY_CRASHES, 0)
    var systemZinkCapReason by prefs.string(SYS_ZINK_REASON, "")
    var systemZinkCapOk by prefs.bool(SYS_ZINK_OK, false)
    var systemZinkProbed by prefs.bool(SYS_ZINK_PROBED, false)

    fun driverOptions(driverKey: String): String =
        prefs.getString("drv_opts_$driverKey", "").orEmpty()

    fun setDriverOptions(driverKey: String, value: String) = prefs.edit(commit = true) {
        val clean = value.trim()
        if (clean.isEmpty()) remove("drv_opts_$driverKey") else putString("drv_opts_$driverKey", clean)
    }

    fun driverCheckJson(driverKey: String): JSONObject? =
        jsonOrNull(prefs.getString("drv_check_$driverKey", null))

    fun setDriverCheckJson(driverKey: String, json: JSONObject?) = prefs.edit(commit = true) {
        if (json == null) remove("drv_check_$driverKey") else putString("drv_check_$driverKey", json.toString())
    }

    fun applyAutoPresets(
        ramGb: Int,
        lowRam: Boolean,
        hasNativeBc: Boolean,
        defaultBackend: BackendChoice,
        onlyUnset: Boolean,
    ) = prefs.edit(commit = true) {
        fun putBool(key: String, value: Boolean) {
            if (!onlyUnset || !prefs.contains(key)) putBoolean(key, value)
        }
        fun putStr(key: String, value: String) {
            if (!onlyUnset || !prefs.contains(key)) putString(key, value)
        }
        fun putIntVal(key: String, value: Int) {
            if (!onlyUnset || !prefs.contains(key)) putInt(key, value)
        }
        val tier = when {
            lowRam || ramGb <= 4 -> SpriteQuality.LOW
            ramGb <= 6 -> SpriteQuality.MEDIUM
            else -> SpriteQuality.HIGH
        }
        putStr(BACKEND, defaultBackend.id)
        if (!onlyUnset) putString(CUSTOM_DRIVER_ID, "")
        putIntVal(RESOLUTION_SCALE, if (lowRam || ramGb <= 4) 65 else DisplaySize.DEFAULT_SCALE)
        putStr(SPRITE_QUALITY, tier.id)
        putBool(LIGHT_LOADING, lowRam || ramGb <= 4)
        putBool(LIGHT_GRAPHICS, lowRam || ramGb <= 4)
        putBool(ASTC_CACHE, !hasNativeBc)
        putBoolean(DEFAULTS_APPLIED, true)
    }

    fun resetGraphicsSafeMode() = prefs.edit(commit = true) {
        putString(BACKEND, BackendChoice.LTW_NATIVE.id)
        putString(CUSTOM_DRIVER_ID, "")
        putBoolean(USE_ANGLE, false)
        putBoolean(FREEDRENO_SYSMEM, false)
        putBoolean(FREEDRENO_UBWC_FIX, false)
        putBoolean(USE_QGL_CONFIG, false)
        putInt(RESOLUTION_SCALE, 65)
        putString(SPRITE_QUALITY, SpriteQuality.LOW.id)
        putBoolean(LIGHT_GRAPHICS, true)
        putBoolean(LIGHT_LOADING, true)
        putInt(EARLY_CRASHES, 0)
    }

    interface Stored {
        val id: String
    }

    enum class SpriteQuality(override val id: String) : Stored {
        HIGH("high"), MEDIUM("medium"), LOW("low");

        val label get() = id.replaceFirstChar(Char::uppercase)

        /** Factorio 2.x uses high and medium; Low halves sprites in libfactorio_gl_layer.so (native BC only). */
        val gameQuality get() = when (this) {
            HIGH -> "high"
            MEDIUM, LOW -> "medium"
        }

        companion object {
            @JvmStatic
            fun fromId(id: String?): SpriteQuality = choiceOf(id, HIGH)
        }
    }

    enum class BackendChoice(override val id: String, val label: String) : Stored {
        FREEDRENO_KGSL("freedreno-kgsl", "Freedreno (KGSL)"),
        ZINK_CUSTOM("zink-custom", "Zink (Vulkan)"),
        ZINK_SYSTEM("zink-system", "Zink (System Vulkan)"),
        GL_CUSTOM("gl-custom", "Custom OpenGL / EGL"),
        LTW_NATIVE("ltw-native", "LTW (OpenGL ES 3)"),
    }

    companion object {
        inline fun <reified E> choiceOf(id: String?, default: E): E where E : Enum<E>, E : Stored =
            enumEntries<E>().firstOrNull { it.id == id } ?: default

        fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences("factorio_android", Context.MODE_PRIVATE)

        /** Dedicated to :game applied-config markers so :main SharedPreferences writes never clobber them. */
        fun gameStatePrefs(context: Context): SharedPreferences =
            context.getSharedPreferences("factorio_game_state", Context.MODE_PRIVATE)

        private const val BACKEND = "backend"
        private const val CUSTOM_DRIVER_ID = "customDriverId"
        private const val RESOLUTION_SCALE = "resolutionScale"
        private const val SPRITE_QUALITY = "spriteQuality"
        private const val LIGHT_GRAPHICS = "lightGraphics"
        private const val LIGHT_LOADING = "lightLoading"
        private const val FAST_START = "fastStart"
        private const val ASTC_CACHE = "astcCache"
        private const val USE_ANGLE = "useAngle"
        private const val IGNORE_NOTCH = "ignoreNotch"
        private const val SUSTAINED_PERFORMANCE = "sustainedPerformance"
        private const val BIG_CORE_AFFINITY = "bigCoreAffinity"
        private const val FREEDRENO_SYSMEM = "freedrenoSysmem"
        private const val FREEDRENO_UBWC_FIX = "freedrenoUbwcFix"
        private const val USE_QGL_CONFIG = "useQglConfig"
        private const val PAUSE_IN_BG = "pauseInBackground"
        private const val DETAILED_LOGS = "detailedLogs"
        private const val DEFAULTS_APPLIED = "defaultsApplied"
        private const val SKIP_NOTIFICATION_PROMPT = "skipNotificationPrompt"
        private const val SELECTED_SAVE = "selectedSave"
        private const val EARLY_CRASHES = "consecutiveEarlyCrashes"
        private const val SYS_ZINK_REASON = "systemZinkCapReason"
        private const val SYS_ZINK_OK = "systemZinkCapOk"
        private const val SYS_ZINK_PROBED = "systemZinkProbed"
    }
}

private fun SharedPreferences.bool(key: String, default: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getBoolean(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) = edit(commit = true) { putBoolean(key, value) }
}

private fun SharedPreferences.int(key: String, default: Int) = object : ReadWriteProperty<Any?, Int> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getInt(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = edit(commit = true) { putInt(key, value) }
}

private fun SharedPreferences.string(key: String, default: String) = object : ReadWriteProperty<Any?, String> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getString(key, default) ?: default
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = edit(commit = true) { putString(key, value) }
}

private inline fun <reified E> SharedPreferences.choice(key: String, default: E) where E : Enum<E>, E : Settings.Stored =
    object : ReadWriteProperty<Any?, E> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = Settings.choiceOf(getString(key, null), default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: E) = edit(commit = true) { putString(key, value.id) }
    }
