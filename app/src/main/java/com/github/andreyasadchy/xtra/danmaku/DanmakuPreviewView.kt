package com.github.andreyasadchy.xtra.danmaku

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.github.andreyasadchy.xtra.R
import io.github.zaochuan5854.danmaku.DanmakuSettings

class DanmakuPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        textAlign = Paint.Align.CENTER
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.DEFAULT_BOLD
    }
    private val sampleText = context.getString(R.string.danmaku_settings_preview_sample)
    private val density = resources.displayMetrics.density

    private var textColor = 0xFFFFFF
    private var outlineColor = 0x000000
    private var opacityPercent = 100
    private var textSizeSp = 28f

    fun setStyle(textColor: Int, outlineColor: Int, opacityPercent: Int, textSizeSp: Float) {
        this.textColor = textColor and 0xFFFFFF
        this.outlineColor = outlineColor and 0xFFFFFF
        this.opacityPercent = opacityPercent.coerceIn(0, 100)
        this.textSizeSp = textSizeSp.coerceIn(DanmakuSettings.TEXT_SIZE_RANGE)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            textSizeSp,
            resources.displayMetrics,
        )
        if (sizePx <= 0f) return
        fillPaint.textSize = sizePx
        outlinePaint.textSize = sizePx
        outlinePaint.strokeWidth = (sizePx * 0.08f).coerceAtLeast(2f * density)
        val alpha = (opacityPercent * 255 / 100).coerceIn(0, 255)
        fillPaint.color = Color.argb(alpha, Color.red(textColor), Color.green(textColor), Color.blue(textColor))
        outlinePaint.color = Color.argb(alpha, Color.red(outlineColor), Color.green(outlineColor), Color.blue(outlineColor))
        val metrics = fillPaint.fontMetrics
        val baseline = height / 2f - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(sampleText, width / 2f, baseline, outlinePaint)
        canvas.drawText(sampleText, width / 2f, baseline, fillPaint)
    }
}
