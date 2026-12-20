package com.github.andreyasadchy.xtra.danmaku

import android.content.Context
import android.graphics.drawable.GradientDrawable

object DanmakuColorSwatch {
    private const val STROKE_COLOR = 0xFF808080.toInt()

    fun create(context: Context, rgb: Int): GradientDrawable {
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f * density
            setColor(rgb or 0xFF000000.toInt())
            setStroke((1.5f * density).toInt().coerceAtLeast(1), STROKE_COLOR)
        }
    }
}
