package com.autoclicker.app

import android.graphics.Rect

/** One recognised line of text on screen, with its bounding box in screen pixels. */
data class OcrItem(val text: String, val rect: Rect)

/** A saved click target. If [label] is non-empty it is re-found by text; otherwise [rect] is used. */
data class Target(
    val id: Long,
    val name: String,
    val label: String,
    val rect: Rect,
    val enabled: Boolean
)

object Keys {
    const val FILE = "autoclicker_prefs"
    const val CLICKS = "clicks_per_target"
    const val INTERVAL = "interval_ms"
    const val REPEAT = "repeat_cycles"
}
