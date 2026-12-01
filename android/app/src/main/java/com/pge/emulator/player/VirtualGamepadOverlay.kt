package com.pge.emulator.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Multi-touch virtual gamepad overlay rendered above SDL2's SurfaceView.
 *
 * Key properties:
 *  - Supports simultaneous multi-touch (e.g., D-pad + jump/attack at the same time).
 *  - Passes touches outside virtual buttons through (`return false`) so native SDL2
 *    touch-to-mouse clicks continue to work seamlessly.
 *  - Tracks active keyCodes strictly so hiding or cancelling always fires matching KeyUp
 *    events (no stuck keys).
 */
class VirtualGamepadOverlay(
    context: Context,
    private val onKeyDown: (Int) -> Unit,
    private val onKeyUp: (Int) -> Unit
) : View(context) {

    private data class ButtonZone(
        val id: String,
        val rect: RectF,
        val isRound: Boolean
    )

    private var mappings: Map<String, VirtualButtonMapping> = GamepadPreset.ARROWS_ZX.defaultMappings()
    private val zones = mutableListOf<ButtonZone>()

    // pointerId -> buttonId currently held by that finger
    private val pointerToButton = mutableMapOf<Int, String>()
    // keyCode -> active press reference count
    private val pressedKeyCounts = mutableMapOf<Int, Int>()

    private var overlayAlpha: Float = 0.65f

    private val fillNormalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(115, 30, 41, 59)
    }
    private val fillPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 56, 189, 248)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(200, 148, 163, 184)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun updateMappings(newMappings: Map<String, VirtualButtonMapping>) {
        releaseAllKeys()
        mappings = newMappings
        invalidate()
    }

    fun setOverlayOpacity(alphaValue: Float) {
        overlayAlpha = alphaValue.coerceIn(0.2f, 1.0f)
        alpha = overlayAlpha
        invalidate()
    }

    fun releaseAllKeys() {
        val activeCodes = pressedKeyCounts.keys.toList()
        pressedKeyCounts.clear()
        pointerToButton.clear()
        activeCodes.forEach { code -> onKeyUp(code) }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout(w.toFloat(), h.toFloat())
    }

    private fun rebuildLayout(w: Float, h: Float) {
        zones.clear()
        if (w <= 0f || h <= 0f) return

        val unit = minOf(w, h) * 0.145f
        val margin = unit * 0.55f

        // Bottom-left D-Pad cross
        val dpadCenterX = margin + unit * 1.5f
        val dpadCenterY = h - margin - unit * 1.5f
        val padHalf = unit * 0.48f

        zones.add(ButtonZone("up", rectAround(dpadCenterX, dpadCenterY - unit, padHalf), false))
        zones.add(ButtonZone("down", rectAround(dpadCenterX, dpadCenterY + unit, padHalf), false))
        zones.add(ButtonZone("left", rectAround(dpadCenterX - unit, dpadCenterY, padHalf), false))
        zones.add(ButtonZone("right", rectAround(dpadCenterX + unit, dpadCenterY, padHalf), false))

        // Bottom-right ABXY diamond
        val actCenterX = w - margin - unit * 1.5f
        val actCenterY = h - margin - unit * 1.5f
        val btnRadius = unit * 0.50f

        zones.add(ButtonZone("y", rectAround(actCenterX, actCenterY - unit * 0.92f, btnRadius), true))
        zones.add(ButtonZone("a", rectAround(actCenterX, actCenterY + unit * 0.92f, btnRadius), true))
        zones.add(ButtonZone("x", rectAround(actCenterX - unit * 0.95f, actCenterY, btnRadius), true))
        zones.add(ButtonZone("b", rectAround(actCenterX + unit * 0.95f, actCenterY, btnRadius), true))

        // Bottom-center Select & Start pills
        val pillW = unit * 1.15f
        val pillH = unit * 0.52f
        val pillY = h - margin * 0.7f - pillH / 2f
        zones.add(
            ButtonZone(
                "select",
                RectF(w / 2f - pillW - unit * 0.25f, pillY - pillH / 2f, w / 2f - unit * 0.25f, pillY + pillH / 2f),
                false
            )
        )
        zones.add(
            ButtonZone(
                "start",
                RectF(w / 2f + unit * 0.25f, pillY - pillH / 2f, w / 2f + pillW + unit * 0.25f, pillY + pillH / 2f),
                false
            )
        )

        textPaint.textSize = unit * 0.36f
    }

    private fun rectAround(cx: Float, cy: Float, half: Float): RectF =
        RectF(cx - half, cy - half, cx + half, cy + half)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pressedButtons = pointerToButton.values.toSet()

        for (zone in zones) {
            val mapping = mappings[zone.id] ?: continue
            val isPressed = zone.id in pressedButtons
            val fill = if (isPressed) fillPressedPaint else fillNormalPaint

            if (zone.isRound) {
                val radius = minOf(zone.rect.width(), zone.rect.height()) / 2f
                canvas.drawCircle(zone.rect.centerX(), zone.rect.centerY(), radius, fill)
                canvas.drawCircle(zone.rect.centerX(), zone.rect.centerY(), radius, strokePaint)
            } else {
                val corner = zone.rect.height() * 0.28f
                canvas.drawRoundRect(zone.rect, corner, corner, fill)
                canvas.drawRoundRect(zone.rect, corner, corner, strokePaint)
            }

            val textY = zone.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(mapping.label, zone.rect.centerX(), textY, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                val hit = findZoneAt(event.getX(index), event.getY(index))
                if (hit != null) {
                    assignPointer(pointerId, hit.id)
                    invalidate()
                    return true
                }
                // Let SDL2 receive native touch/mouse events when tapping outside buttons
                return pointerToButton.isNotEmpty()
            }

            MotionEvent.ACTION_MOVE -> {
                if (pointerToButton.isEmpty()) return false
                for (i in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(i)
                    if (pointerId in pointerToButton) {
                        val hit = findZoneAt(event.getX(i), event.getY(i))
                        assignPointer(pointerId, hit?.id)
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                val hadPointer = pointerId in pointerToButton
                assignPointer(pointerId, null)
                invalidate()
                return hadPointer
            }

            MotionEvent.ACTION_CANCEL -> {
                val hadAny = pointerToButton.isNotEmpty()
                releaseAllKeys()
                return hadAny
            }
        }
        return false
    }

    private fun findZoneAt(x: Float, y: Float): ButtonZone? {
        // Slightly expand hit box for comfortable thumb control
        val slop = 12f
        return zones.firstOrNull { zone ->
            x >= zone.rect.left - slop && x <= zone.rect.right + slop &&
                y >= zone.rect.top - slop && y <= zone.rect.bottom + slop
        }
    }

    private fun assignPointer(pointerId: Int, newButtonId: String?) {
        val oldButtonId = pointerToButton[pointerId]
        if (oldButtonId == newButtonId) return

        if (oldButtonId != null) {
            pointerToButton.remove(pointerId)
            val oldCode = mappings[oldButtonId]?.keyCode
            if (oldCode != null) decrementKey(oldCode)
        }
        if (newButtonId != null) {
            pointerToButton[pointerId] = newButtonId
            val newCode = mappings[newButtonId]?.keyCode
            if (newCode != null) incrementKey(newCode)
        }
    }

    private fun incrementKey(keyCode: Int) {
        val prev = pressedKeyCounts[keyCode] ?: 0
        pressedKeyCounts[keyCode] = prev + 1
        if (prev == 0) {
            onKeyDown(keyCode)
        }
    }

    private fun decrementKey(keyCode: Int) {
        val prev = pressedKeyCounts[keyCode] ?: return
        if (prev <= 1) {
            pressedKeyCounts.remove(keyCode)
            onKeyUp(keyCode)
        } else {
            pressedKeyCounts[keyCode] = prev - 1
        }
    }
}
