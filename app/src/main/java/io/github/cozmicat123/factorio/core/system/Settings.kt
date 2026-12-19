// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/system/Settings.kt), GPL-3.0.
// Hybrid of PocketFoundry gameplay/memory options + MojoLauncher native backend/driver options.
// Zero telemetry settings.
package io.github.cozmicat123.factorio.core.system

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlin.enums.enumEntries
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class Settings(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(prefs(context))

    var backend by prefs.choice(BACKEND, BackendChoice.AUTO)
    var customDriverId by prefs.string("customDriverId", "")
    var resolutionScale by prefs.int("resolutionScale", 100)
    var spriteQuality by prefs.choice(SPRITE_QUALITY, SpriteQuality.HIGH)
    var lightGraphics by prefs.bool(LIGHT_GRAPHICS, false)
    var lightLoading by prefs.bool(LIGHT_LOADING, false)
    var fastStart by prefs.bool("fastStart", true)
    var astcCache by prefs.bool(ASTC_CACHE, true)
    var useAngle by prefs.bool("useAngle", false)
    var bigCoreAffinity by prefs.bool("bigCoreAffinity", true)
    var freedrenoSysmem by prefs.bool("freedrenoSysmem", false)
    var freedrenoUbwcFix by prefs.bool("freedrenoUbwcFix", false)
    var useQglConfig by prefs.bool("useQglConfig", false)
    var pauseInBackground by prefs.bool("pauseInBackground", true)
    var detailedLogs by prefs.bool("detailedLogs", false)
    var defaultsApplied by prefs.bool("defaultsApplied", false)
    var consecutiveEarlyCrashes by prefs.int("consecutiveEarlyCrashes", 0)
    var systemZinkCapReason by prefs.string("systemZinkCapReason", "")
    var systemZinkCapOk by prefs.bool("systemZinkCapOk", false)
    var systemZinkProbed by prefs.bool("systemZinkProbed", false)

    fun applyAutoPresets(ramGb: Int, lowRam: Boolean, hasNativeBc: Boolean, onlyUnset: Boolean) = prefs.edit {
        fun putBool(key: String, value: Boolean) {
            if (!onlyUnset || !prefs.contains(key)) putBoolean(key, value)
        }
        fun putStr(key: String, value: String) {
            if (!onlyUnset || !prefs.contains(key)) putString(key, value)
        }
        val tier = when {
            lowRam || ramGb <= 4 -> SpriteQuality.LOW
            ramGb <= 6 -> SpriteQuality.MEDIUM
            else -> SpriteQuality.HIGH
        }
        putStr(SPRITE_QUALITY, tier.id)
        putBool(LIGHT_LOADING, lowRam || ramGb <= 4)
        putBool(LIGHT_GRAPHICS, lowRam || ramGb <= 4)
        putBool(ASTC_CACHE, !hasNativeBc)
        putBoolean("defaultsApplied", true)
    }

    fun resetGraphicsSafeMode() = prefs.edit {
        putString(BACKEND, BackendChoice.LTW_NATIVE.id)
        putString("customDriverId", "")
        putBoolean("useAngle", false)
        putBoolean("freedrenoSysmem", false)
        putBoolean("freedrenoUbwcFix", false)
        putBoolean("useQglConfig", false)
        putString(SPRITE_QUALITY, SpriteQuality.LOW.id)
        putBoolean(LIGHT_GRAPHICS, true)
        putBoolean(LIGHT_LOADING, true)
        putInt("consecutiveEarlyCrashes", 0)
    }

    interface Stored {
        val id: String
    }

    enum class SpriteQuality(override val id: String) : Stored {
        HIGH("high"), MEDIUM("medium"), LOW("low");

        val label get() = id.replaceFirstChar(Char::uppercase)

        /** Factorio itself has high and normal (medium); Low halves sprites in libfactorio_gl_layer.so. */
        val gameQuality get() = when (this) {
            HIGH -> "high"
            MEDIUM, LOW -> "normal"
        }
    }

    enum class BackendChoice(override val id: String, val label: String) : Stored {
        AUTO("auto", "Auto (recommended)"),
        FREEDRENO_KGSL("freedreno-kgsl", "Freedreno KGSL (Mesa 26.3)"),
        ZINK_CUSTOM("zink-custom", "Zink + Custom Vulkan Driver"),
        ZINK_SYSTEM("zink-system", "Zink + System Vulkan"),
        LTW_NATIVE("ltw-native", "Patched LTW (Native GLES)"),
        LTW_ANGLE("ltw-angle", "Patched LTW (ANGLE)"),
    }

    companion object {
        val RESOLUTION_SCALES = listOf(100, 85, 75, 65, 50)

        inline fun <reified E> choiceOf(id: String?, default: E): E where E : Enum<E>, E : Stored =
            enumEntries<E>().firstOrNull { it.id == id } ?: default

        fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences("factorio_android", Context.MODE_PRIVATE)

        private const val BACKEND = "backend"
        private const val SPRITE_QUALITY = "spriteQuality"
        private const val LIGHT_GRAPHICS = "lightGraphics"
        private const val LIGHT_LOADING = "lightLoading"
        private const val ASTC_CACHE = "astcCache"
    }
}

private fun SharedPreferences.bool(key: String, default: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getBoolean(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) = edit { putBoolean(key, value) }
}

private fun SharedPreferences.int(key: String, default: Int) = object : ReadWriteProperty<Any?, Int> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getInt(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = edit { putInt(key, value) }
}

private fun SharedPreferences.string(key: String, default: String) = object : ReadWriteProperty<Any?, String> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getString(key, default) ?: default
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = edit { putString(key, value) }
}

private inline fun <reified E> SharedPreferences.choice(key: String, default: E) where E : Enum<E>, E : Settings.Stored =
    object : ReadWriteProperty<Any?, E> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = Settings.choiceOf(getString(key, null), default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: E) = edit { putString(key, value.id) }
    }
