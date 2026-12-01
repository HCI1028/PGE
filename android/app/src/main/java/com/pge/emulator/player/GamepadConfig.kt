package com.pge.emulator.player

import android.content.Context
import android.view.KeyEvent

/**
 * Defines a single virtual gamepad button and the Android KeyEvent keyCode
 * forwarded to SDLActivity.onNativeKeyDown / onNativeKeyUp.
 */
data class VirtualButtonMapping(
    val id: String,
    val label: String,
    val keyCode: Int
)

enum class GamepadPreset(val displayName: String) {
    ARROWS_ZX("方向鍵 + Z / X / 空白 / Enter"),
    WASD_ACTION("WASD + 空白 / Shift / E / Esc"),
    CUSTOM("自訂按鍵對應");

    fun defaultMappings(): Map<String, VirtualButtonMapping> = when (this) {
        ARROWS_ZX -> mapOf(
            "up" to VirtualButtonMapping("up", "▲", KeyEvent.KEYCODE_DPAD_UP),
            "down" to VirtualButtonMapping("down", "▼", KeyEvent.KEYCODE_DPAD_DOWN),
            "left" to VirtualButtonMapping("left", "◀", KeyEvent.KEYCODE_DPAD_LEFT),
            "right" to VirtualButtonMapping("right", "▶", KeyEvent.KEYCODE_DPAD_RIGHT),
            "a" to VirtualButtonMapping("a", "Z", KeyEvent.KEYCODE_Z),
            "b" to VirtualButtonMapping("b", "X", KeyEvent.KEYCODE_X),
            "x" to VirtualButtonMapping("x", "SPC", KeyEvent.KEYCODE_SPACE),
            "y" to VirtualButtonMapping("y", "ESC", KeyEvent.KEYCODE_ESCAPE),
            "start" to VirtualButtonMapping("start", "ENTER", KeyEvent.KEYCODE_ENTER),
            "select" to VirtualButtonMapping("select", "TAB", KeyEvent.KEYCODE_TAB)
        )
        WASD_ACTION, CUSTOM -> mapOf(
            "up" to VirtualButtonMapping("up", "W", KeyEvent.KEYCODE_W),
            "down" to VirtualButtonMapping("down", "S", KeyEvent.KEYCODE_S),
            "left" to VirtualButtonMapping("left", "A", KeyEvent.KEYCODE_A),
            "right" to VirtualButtonMapping("right", "D", KeyEvent.KEYCODE_D),
            "a" to VirtualButtonMapping("a", "SPC", KeyEvent.KEYCODE_SPACE),
            "b" to VirtualButtonMapping("b", "SHF", KeyEvent.KEYCODE_SHIFT_LEFT),
            "x" to VirtualButtonMapping("x", "E", KeyEvent.KEYCODE_E),
            "y" to VirtualButtonMapping("y", "ESC", KeyEvent.KEYCODE_ESCAPE),
            "start" to VirtualButtonMapping("start", "ENTER", KeyEvent.KEYCODE_ENTER),
            "select" to VirtualButtonMapping("select", "R", KeyEvent.KEYCODE_R)
        )
    }
}

/**
 * Persists virtual gamepad visibility, opacity, preset, and custom key mappings per game.
 */
class GamepadPreferences(context: Context, private val gameId: String) {
    private val prefs = context.getSharedPreferences("pge_gamepad_prefs", Context.MODE_PRIVATE)

    var visible: Boolean
        get() = prefs.getBoolean("${gameId}_visible", true)
        set(value) = prefs.edit().putBoolean("${gameId}_visible", value).apply()

    var opacity: Float
        get() = prefs.getFloat("${gameId}_opacity", 0.65f).coerceIn(0.2f, 1.0f)
        set(value) = prefs.edit().putFloat("${gameId}_opacity", value.coerceIn(0.2f, 1.0f)).apply()

    var preset: GamepadPreset
        get() {
            val saved = prefs.getString("${gameId}_preset", GamepadPreset.ARROWS_ZX.name)
            return runCatching { GamepadPreset.valueOf(saved ?: "") }.getOrDefault(GamepadPreset.ARROWS_ZX)
        }
        set(value) = prefs.edit().putString("${gameId}_preset", value.name).apply()

    fun loadMappings(): Map<String, VirtualButtonMapping> {
        val currentPreset = preset
        val base = currentPreset.defaultMappings().toMutableMap()
        if (currentPreset == GamepadPreset.CUSTOM) {
            base.keys.toList().forEach { id ->
                val savedCode = prefs.getInt("${gameId}_key_$id", -1)
                val savedLabel = prefs.getString("${gameId}_lbl_$id", null)
                if (savedCode > 0 && savedLabel != null) {
                    base[id] = VirtualButtonMapping(id, savedLabel, savedCode)
                }
            }
        }
        return base
    }

    fun saveCustomButton(id: String, label: String, keyCode: Int) {
        prefs.edit()
            .putString("${gameId}_preset", GamepadPreset.CUSTOM.name)
            .putInt("${gameId}_key_$id", keyCode)
            .putString("${gameId}_lbl_$id", label)
            .apply()
    }

    companion object {
        val AVAILABLE_KEYS: List<Pair<String, Int>> = listOf(
            "▲ Up" to KeyEvent.KEYCODE_DPAD_UP,
            "▼ Down" to KeyEvent.KEYCODE_DPAD_DOWN,
            "◀ Left" to KeyEvent.KEYCODE_DPAD_LEFT,
            "▶ Right" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "Space" to KeyEvent.KEYCODE_SPACE,
            "Enter" to KeyEvent.KEYCODE_ENTER,
            "Esc" to KeyEvent.KEYCODE_ESCAPE,
            "Shift" to KeyEvent.KEYCODE_SHIFT_LEFT,
            "Ctrl" to KeyEvent.KEYCODE_CTRL_LEFT,
            "Tab" to KeyEvent.KEYCODE_TAB,
            "W" to KeyEvent.KEYCODE_W,
            "A" to KeyEvent.KEYCODE_A,
            "S" to KeyEvent.KEYCODE_S,
            "D" to KeyEvent.KEYCODE_D,
            "Z" to KeyEvent.KEYCODE_Z,
            "X" to KeyEvent.KEYCODE_X,
            "C" to KeyEvent.KEYCODE_C,
            "E" to KeyEvent.KEYCODE_E,
            "Q" to KeyEvent.KEYCODE_Q,
            "R" to KeyEvent.KEYCODE_R,
            "J" to KeyEvent.KEYCODE_J,
            "K" to KeyEvent.KEYCODE_K,
            "1" to KeyEvent.KEYCODE_1,
            "2" to KeyEvent.KEYCODE_2
        )
    }
}
