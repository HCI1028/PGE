package com.pge.emulator.player

import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.pge.emulator.core.GameRecord
import org.kivy.android.PythonActivity
import org.libsdl.app.SDLActivity

/**
 * Isolated (:game process) SDL2 + CPython Activity that executes the selected Pygame game
 * via runtime/pge_bootstrap/main.py and overlays the toggleable VirtualGamepadOverlay.
 */
class GamePlayerActivity : PythonActivity() {

    private lateinit var gamepadPrefs: GamepadPreferences
    private var gamepadOverlay: VirtualGamepadOverlay? = null
    private var toggleGamepadBtn: TextView? = null
    private var gameId: String = "default"
    private var gameName: String = "Pygame"

    override fun onCreate(savedInstanceState: Bundle?) {
        gameId = intent.getStringExtra(EXTRA_GAME_ID) ?: "default"
        gameName = intent.getStringExtra(EXTRA_GAME_NAME) ?: "Pygame"
        val orientation = intent.getStringExtra(EXTRA_ORIENTATION) ?: GameRecord.ORIENTATION_LANDSCAPE

        requestedOrientation = if (orientation == GameRecord.ORIENTATION_PORTRAIT) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        super.onCreate(savedInstanceState)

        gamepadPrefs = GamepadPreferences(this, gameId)
        attachOverlayControls()
    }

    private fun attachOverlayControls() {
        val rootLayout: ViewGroup = SDLActivity.mLayout ?: return

        val overlay = VirtualGamepadOverlay(
            context = this,
            onKeyDown = { keyCode -> SDLActivity.onNativeKeyDown(keyCode) },
            onKeyUp = { keyCode -> SDLActivity.onNativeKeyUp(keyCode) }
        ).apply {
            updateMappings(gamepadPrefs.loadMappings())
            setOverlayOpacity(gamepadPrefs.opacity)
            visibility = if (gamepadPrefs.visible) View.VISIBLE else View.GONE
        }
        gamepadOverlay = overlay

        rootLayout.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Floating top-right mini HUD bar (Toggle Gamepad, Settings, Exit)
        val hudBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
            background = GradientDrawable().apply {
                setColor(Color.argb(150, 15, 23, 42))
                cornerRadius = 40f
            }
        }

        val btnToggle = createHudPill(if (gamepadPrefs.visible) "手把:開" else "手把:關") {
            val nextVisible = !gamepadPrefs.visible
            gamepadPrefs.visible = nextVisible
            if (!nextVisible) {
                gamepadOverlay?.releaseAllKeys()
            }
            gamepadOverlay?.visibility = if (nextVisible) View.VISIBLE else View.GONE
            toggleGamepadBtn?.text = if (nextVisible) "手把:開" else "手把:關"
        }
        toggleGamepadBtn = btnToggle

        val btnSettings = createHudPill("按鍵設定") {
            showGamepadSettingsDialog()
        }

        val btnExit = createHudPill("結束") {
            confirmExitGame()
        }

        hudBar.addView(btnToggle)
        hudBar.addView(btnSettings)
        hudBar.addView(btnExit)

        val hudParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = 20
            marginEnd = 20
        }
        rootLayout.addView(hudBar, hudParams)
    }

    private fun createHudPill(text: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(20, 10, 20, 10)
            setOnClickListener { onClick() }
        }
    }

    private fun showGamepadSettingsDialog() {
        val presets = GamepadPreset.entries
        val names = presets.map { it.displayName }.toTypedArray()
        val currentIdx = presets.indexOf(gamepadPrefs.preset).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("虛擬控制器設定 — $gameName")
            .setSingleChoiceItems(names, currentIdx) { dialog, which ->
                val selected = presets[which]
                gamepadPrefs.preset = selected
                gamepadOverlay?.updateMappings(gamepadPrefs.loadMappings())
                if (selected == GamepadPreset.CUSTOM) {
                    dialog.dismiss()
                    showCustomKeyRemapperDialog()
                }
            }
            .setNeutralButton("透明度調整") { _, _ -> showOpacityDialog() }
            .setPositiveButton("完成", null)
            .show()
    }

    private fun showOpacityDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        val label = TextView(this).apply {
            text = "透明度：${(gamepadPrefs.opacity * 100).toInt()}%"
        }
        val seekBar = SeekBar(this).apply {
            max = 80
            progress = ((gamepadPrefs.opacity - 0.2f) * 100).toInt().coerceIn(0, 80)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val alphaVal = 0.2f + (progress / 100f)
                    gamepadPrefs.opacity = alphaVal
                    gamepadOverlay?.setOverlayOpacity(alphaVal)
                    label.text = "透明度：${(alphaVal * 100).toInt()}%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        container.addView(label)
        container.addView(seekBar)

        AlertDialog.Builder(this)
            .setTitle("調整虛擬按鍵透明度")
            .setView(container)
            .setPositiveButton("確定", null)
            .show()
    }

    private fun showCustomKeyRemapperDialog() {
        val mappings = gamepadPrefs.loadMappings()
        val buttonOrder = listOf("up", "down", "left", "right", "a", "b", "x", "y", "start", "select")
        val items = buttonOrder.map { id ->
            val current = mappings[id]
            "${id.uppercase()}  →  ${current?.label ?: "?"}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("選擇要自訂的虛擬按鍵")
            .setItems(items) { _, index ->
                val targetId = buttonOrder[index]
                showPickKeyCodeDialog(targetId)
            }
            .setPositiveButton("完成", null)
            .show()
    }

    private fun showPickKeyCodeDialog(buttonId: String) {
        val choices = GamepadPreferences.AVAILABLE_KEYS
        val labels = choices.map { it.first }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("指定 ${buttonId.uppercase()} 對應鍵盤按鍵")
            .setItems(labels) { _, which ->
                val (label, keyCode) = choices[which]
                val shortLabel = label.substringBefore(" ").take(5).uppercase()
                gamepadPrefs.saveCustomButton(buttonId, shortLabel, keyCode)
                gamepadOverlay?.updateMappings(gamepadPrefs.loadMappings())
                showCustomKeyRemapperDialog()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmExitGame() {
        AlertDialog.Builder(this)
            .setTitle("結束遊戲")
            .setMessage("確定要結束「$gameName」並返回模擬器主畫面？")
            .setPositiveButton("結束遊戲") { _, _ ->
                gamepadOverlay?.releaseAllKeys()
                finish()
            }
            .setNegativeButton("繼續遊玩", null)
            .show()
    }

    override fun onPause() {
        gamepadOverlay?.releaseAllKeys()
        super.onPause()
    }

    override fun onDestroy() {
        gamepadOverlay?.releaseAllKeys()
        super.onDestroy()
        // Kill the isolated :game process so the next game launches with a fresh CPython/SDL2 runtime
        Process.killProcess(Process.myPid())
    }

    companion object {
        const val EXTRA_GAME_ID = "extra_game_id"
        const val EXTRA_GAME_NAME = "extra_game_name"
        const val EXTRA_ORIENTATION = "extra_orientation"
    }
}
