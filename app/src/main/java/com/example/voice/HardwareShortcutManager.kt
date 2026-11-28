package com.example.voice

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class HardwareShortcutPreset(
    val displayLabel: String,
    val keyCode: Int,
    val requireCtrl: Boolean,
    val requireAlt: Boolean,
    val requireShift: Boolean,
    val requireMeta: Boolean
) {
    CTRL_SPACE("Ctrl + Space", KeyEvent.KEYCODE_SPACE, true, false, false, false),
    ALT_G("Alt + G", KeyEvent.KEYCODE_G, false, true, false, false),
    META_SPACE("Win/Meta + Space", KeyEvent.KEYCODE_SPACE, false, false, false, true),
    CTRL_SHIFT_G("Ctrl + Shift + G", KeyEvent.KEYCODE_G, true, false, true, false),
    F9("F9 Key", KeyEvent.KEYCODE_F9, false, false, false, false)
}

data class HardwareShortcutConfig(
    val enabled: Boolean = true,
    val keyCode: Int = KeyEvent.KEYCODE_SPACE,
    val requireCtrl: Boolean = true,
    val requireAlt: Boolean = false,
    val requireShift: Boolean = false,
    val requireMeta: Boolean = false,
    val mediaButtonBackgroundEnabled: Boolean = true,
    val assistIntentEnabled: Boolean = true
) {
    fun formattedComboLabel(): String {
        val parts = mutableListOf<String>()
        if (requireCtrl) parts.add("Ctrl")
        if (requireAlt) parts.add("Alt")
        if (requireShift) parts.add("Shift")
        if (requireMeta) parts.add("Meta")
        parts.add(formatKeyCodeName(keyCode))
        return parts.joinToString(" + ")
    }

    fun matchesKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        return matchesKeyInputs(
            keyCode = event.keyCode,
            isCtrlPressed = event.isCtrlPressed,
            isAltPressed = event.isAltPressed,
            isShiftPressed = event.isShiftPressed,
            isMetaPressed = event.isMetaPressed,
            repeatCount = event.repeatCount
        )
    }

    fun matchesKeyInputs(
        keyCode: Int,
        isCtrlPressed: Boolean,
        isAltPressed: Boolean,
        isShiftPressed: Boolean,
        isMetaPressed: Boolean,
        repeatCount: Int = 0
    ): Boolean {
        if (!enabled) return false
        if (repeatCount != 0) return false
        if (keyCode != this.keyCode) return false
        if (requireCtrl != isCtrlPressed) return false
        if (requireAlt != isAltPressed) return false
        if (requireShift != isShiftPressed) return false
        if (requireMeta != isMetaPressed) return false
        return true
    }

    companion object {
        fun formatKeyCodeName(keyCode: Int): String {
            return when (keyCode) {
                KeyEvent.KEYCODE_SPACE -> "Space"
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "Enter"
                KeyEvent.KEYCODE_F1 -> "F1"
                KeyEvent.KEYCODE_F2 -> "F2"
                KeyEvent.KEYCODE_F3 -> "F3"
                KeyEvent.KEYCODE_F4 -> "F4"
                KeyEvent.KEYCODE_F5 -> "F5"
                KeyEvent.KEYCODE_F6 -> "F6"
                KeyEvent.KEYCODE_F7 -> "F7"
                KeyEvent.KEYCODE_F8 -> "F8"
                KeyEvent.KEYCODE_F9 -> "F9"
                KeyEvent.KEYCODE_F10 -> "F10"
                KeyEvent.KEYCODE_F11 -> "F11"
                KeyEvent.KEYCODE_F12 -> "F12"
                else -> {
                    val raw = KeyEvent.keyCodeToString(keyCode)
                        .removePrefix("KEYCODE_")
                        .replace('_', ' ')
                    raw.ifBlank { "Key($keyCode)" }
                }
            }
        }

        fun isModifierOnlyKey(keyCode: Int): Boolean = keyCode in setOf(
            KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_ALT_LEFT,
            KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_SHIFT_LEFT,
            KeyEvent.KEYCODE_SHIFT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT,
            KeyEvent.KEYCODE_META_RIGHT
        )
    }
}

/**
 * Play-Creator-compliant customizable hardware keyboard & background Media/Assist shortcut
 * manager (#1) for Galaxy Note 20 5G DeX / external keyboards and Lenovo IdeaTab Gen 2 keyboards.
 */
object HardwareShortcutManager {

    const val EXTRA_HARDWARE_SHORTCUT_CAPTURE = "com.example.voice.extra.HARDWARE_SHORTCUT_CAPTURE"
    private const val PREFS_NAME = "gemi_hardware_shortcut_prefs_v1"
    private const val KEY_CONFIG_JSON = "hardware_shortcut_config_json"

    private val lock = Any()
    @Volatile
    private var initialized = false

    private val _config = MutableStateFlow(HardwareShortcutConfig())
    val config: StateFlow<HardwareShortcutConfig> = _config.asStateFlow()

    private val _lastTriggeredLabel = MutableStateFlow<String?>(null)
    val lastTriggeredLabel: StateFlow<String?> = _lastTriggeredLabel.asStateFlow()

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val raw = prefs(context).getString(KEY_CONFIG_JSON, null)
            _config.value = fromJson(raw)
            initialized = true
        }
    }

    fun getConfig(context: Context): HardwareShortcutConfig {
        ensureInitialized(context)
        return _config.value
    }

    fun formatKeyLabel(keyCode: Int): String = HardwareShortcutConfig.formatKeyCodeName(keyCode)

    fun updateConfig(context: Context?, updated: HardwareShortcutConfig) {
        _config.value = updated
        if (context != null) {
            ensureInitialized(context)
            prefs(context).edit().putString(KEY_CONFIG_JSON, toJson(updated)).apply()
        }
    }

    fun applyPreset(context: Context?, preset: HardwareShortcutPreset) {
        val cur = _config.value
        updateConfig(
            context,
            cur.copy(
                enabled = true,
                keyCode = preset.keyCode,
                requireCtrl = preset.requireCtrl,
                requireAlt = preset.requireAlt,
                requireShift = preset.requireShift,
                requireMeta = preset.requireMeta
            )
        )
    }

    fun recordTriggeredSource(sourceLabel: String) {
        _lastTriggeredLabel.value = sourceLabel
    }

    fun toJson(config: HardwareShortcutConfig): String = JSONObject().apply {
        put("enabled", config.enabled)
        put("keyCode", config.keyCode)
        put("requireCtrl", config.requireCtrl)
        put("requireAlt", config.requireAlt)
        put("requireShift", config.requireShift)
        put("requireMeta", config.requireMeta)
        put("mediaButtonBackgroundEnabled", config.mediaButtonBackgroundEnabled)
        put("assistIntentEnabled", config.assistIntentEnabled)
    }.toString()

    fun fromJson(raw: String?): HardwareShortcutConfig {
        if (raw.isNullOrBlank()) return HardwareShortcutConfig()
        return runCatching {
            val obj = JSONObject(raw)
            HardwareShortcutConfig(
                enabled = obj.optBoolean("enabled", true),
                keyCode = obj.optInt("keyCode", KeyEvent.KEYCODE_SPACE),
                requireCtrl = obj.optBoolean("requireCtrl", true),
                requireAlt = obj.optBoolean("requireAlt", false),
                requireShift = obj.optBoolean("requireShift", false),
                requireMeta = obj.optBoolean("requireMeta", false),
                mediaButtonBackgroundEnabled = obj.optBoolean("mediaButtonBackgroundEnabled", true),
                assistIntentEnabled = obj.optBoolean("assistIntentEnabled", true)
            )
        }.getOrDefault(HardwareShortcutConfig())
    }

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext ?: context
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}
