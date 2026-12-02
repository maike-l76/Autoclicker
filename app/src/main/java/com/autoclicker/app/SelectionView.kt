package com.autoclicker.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Full-screen view that draws OCR boxes over the scanned screen.
 * - Tap a box      -> selects that text (matched by text later)
 * - Tap empty area -> selects a small area around the tap
 * - Drag           -> selects a custom rectangle
 */
class SelectionView(
    context: Context,
    private val items: List<OcrItem>,
    private val onPick: (OcrItem?, Rect?) -> Unit
) : View(context) {

    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0xFF00E5FF.toInt()
    }
    private val pickPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = 0xFFFFC107.toInt()
    }
    private val dragPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = 0xFF66BB6A.toInt()
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 26f
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }
    private val dimPaint = Paint().apply { color = 0x22000000 }

    private var pickedItem: OcrItem? = null
    private var pickedRect: Rect? = null
    private var dragRect: RectF? = null
    private var downX = 0f
    private var downY = 0f

    fun clearSelection() {
        pickedItem = null
        pickedRect = null
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        for (item in items) {
            c.drawRect(item.rect, boxPaint)
            val ty = (item.rect.top - 4).toFloat().coerceAtLeast(26f)
            c.drawText(item.text.take(24), item.rect.left.toFloat(), ty, textPaint)
        }
        pickedItem?.let { c.drawRect(it.rect, pickPaint) }
        if (pickedItem == null) pickedRect?.let { c.drawRect(it, pickPaint) }
        dragRect?.let { c.drawRect(it, dragPaint) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragRect = null
            }
            MotionEvent.ACTION_MOVE -> {
                if (hypot(e.x - downX, e.y - downY) > 24f) {
                    dragRect = RectF(
                        minOf(downX, e.x), minOf(downY, e.y),
                        maxOf(downX, e.x), maxOf(downY, e.y)
                    )
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val moved = hypot(e.x - downX, e.y - downY)
                if (moved <= 24f) {
                    val x = e.x.toInt()
                    val y = e.y.toInt()
                    val hit = items
                        .filter { it.rect.contains(x, y) }
                        .minByOrNull { it.rect.width() * it.rect.height() }
                    if (hit != null) {
                        pickedItem = hit
                        pickedRect = null
                        onPick(hit, null)
                    } else {
                        val r = Rect(x - 60, y - 30, x + 60, y + 30)
                        pickedItem = null
                        pickedRect = r
                        onPick(null, r)
                    }
                } else {
                    val r = Rect(
                        minOf(downX, e.x).toInt(), minOf(downY, e.y).toInt(),
                        maxOf(downX, e.x).toInt(), maxOf(downY, e.y).toInt()
                    )
                    if (r.width() > 20 && r.height() > 20) {
                        pickedItem = null
                        pickedRect = r
                        onPick(null, r)
                    }
                }
                dragRect = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragRect = null
                invalidate()
            }
        }
        return true
    }
}
