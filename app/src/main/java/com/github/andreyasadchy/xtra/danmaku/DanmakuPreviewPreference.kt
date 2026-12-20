package com.github.andreyasadchy.xtra.danmaku

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.prefs

class DanmakuPreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {

    init {
        layoutResource = R.layout.danmaku_settings_preview
        isPersistent = false
        isSelectable = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val view = holder.itemView.findViewById<DanmakuPreviewView>(R.id.danmaku_settings_preview_view) ?: return
        val settings = DanmakuPrefs.read(context.prefs())
        view.setStyle(
            textColor = settings.textColor,
            outlineColor = settings.outlineColor,
            opacityPercent = settings.opacityPercent,
            textSizeSp = settings.textSizeSp,
        )
    }

    fun refresh() {
        notifyChanged()
    }
}
