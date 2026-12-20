package com.github.andreyasadchy.xtra.danmaku

import android.content.Context
import android.content.DialogInterface
import android.content.res.TypedArray
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import io.github.zaochuan5854.danmaku.DanmakuSettings

class DanmakuColorPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {

    private var defaultHex: String = DanmakuPrefs.DEFAULT_TEXT_COLOR

    init {
        widgetLayoutResource = R.layout.danmaku_settings_color_widget
        defaultHex = keyDefaultHex()
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): Any? = a.getString(index)

    override fun onSetInitialValue(defaultValue: Any?) {
        val keyDefault = keyDefaultHex()
        defaultHex = (defaultValue as? String)?.takeIf { DanmakuPrefs.parseColor(it) != null } ?: keyDefault
        val stored = if (shouldPersist()) getPersistedString(defaultHex) else defaultHex
        setSummary(DanmakuPrefs.formatColor(colorFrom(stored)))
    }

    private fun keyDefaultHex(): String = when (key) {
        DanmakuPrefs.OUTLINE_COLOR -> DanmakuPrefs.DEFAULT_OUTLINE_COLOR
        else -> DanmakuPrefs.DEFAULT_TEXT_COLOR
    }

    fun currentColor(): Int {
        val stored = if (shouldPersist()) getPersistedString(defaultHex) else defaultHex
        return colorFrom(stored)
    }

    fun setColor(rgb: Int) {
        val hex = DanmakuPrefs.formatColor(rgb)
        if (!callChangeListener(hex)) return
        if (shouldPersist()) persistString(hex)
        setSummary(hex)
        notifyChanged()
    }

    private fun colorFrom(value: String?): Int =
        DanmakuPrefs.parseColor(value) ?: DanmakuPrefs.parseColor(defaultHex) ?: 0xFFFFFF

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val swatch = holder.itemView.findViewById<View>(R.id.danmaku_settings_color_swatch) ?: return
        swatch.background = DanmakuColorSwatch.create(context, currentColor())
    }

    override fun onClick() {
        showColorListDialog()
    }

    private fun showColorListDialog() {
        val ctx = context
        val options = DanmakuSettings.COLOR_PRESETS.map { rgb ->
            val hex = DanmakuPrefs.formatColor(rgb)
            val name = colorName(ctx, rgb)
            ColorOption(rgb, if (name != null) "$name ($hex)" else hex, false)
        } + ColorOption(null, ctx.getString(R.string.danmaku_settings_color_custom), true)
        val adapter = ColorOptionAdapter(ctx, options)
        var dialog: AlertDialog? = null
        val builder = ctx.getAlertDialogBuilder()
            .setTitle(title)
            .setAdapter(adapter) { _, which ->
                val option = options.getOrNull(which) ?: return@setAdapter
                if (option.isCustom) {
                    dialog?.dismiss()
                    showCustomColorDialog()
                } else {
                    option.rgb?.let { setColor(it) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
        val created = builder.create()
        dialog = created
        created.show()
    }

    private fun showCustomColorDialog() {
        val ctx = context
        val view = LayoutInflater.from(ctx).inflate(R.layout.danmaku_settings_color_dialog, null)
        val inputLayout = view.findViewById<TextInputLayout>(R.id.danmaku_settings_color_input_layout)
        val input = view.findViewById<EditText>(R.id.danmaku_settings_color_input)
        input.setText(DanmakuPrefs.formatColor(currentColor()))
        input.setSelection(input.text?.length ?: 0)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (inputLayout.error != null) {
                    inputLayout.error = null
                }
            }
        })
        val dialog = ctx.getAlertDialogBuilder()
            .setTitle(title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                val parsed = DanmakuPrefs.parseColor(input.text?.toString())
                if (parsed == null) {
                    inputLayout.error = ctx.getString(R.string.danmaku_settings_color_invalid)
                    input.requestFocus()
                } else {
                    setColor(parsed)
                    dialog.dismiss()
                }
            }
            input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.performClick()
                true
            } else {
                false
            }
        }
        dialog.show()
    }

    private fun colorName(context: Context, rgb: Int): String? = when (rgb and 0xFFFFFF) {
        0xFFFFFF -> context.getString(R.string.danmaku_settings_color_white)
        0xFF0000 -> context.getString(R.string.danmaku_settings_color_red)
        0xFF8080 -> context.getString(R.string.danmaku_settings_color_pink)
        0xFFC000 -> context.getString(R.string.danmaku_settings_color_orange)
        0xFFFF00 -> context.getString(R.string.danmaku_settings_color_yellow)
        0x00FF00 -> context.getString(R.string.danmaku_settings_color_green)
        0x00FFFF -> context.getString(R.string.danmaku_settings_color_cyan)
        0x0000FF -> context.getString(R.string.danmaku_settings_color_blue)
        0xC000FF -> context.getString(R.string.danmaku_settings_color_purple)
        0x000000 -> context.getString(R.string.danmaku_settings_color_black)
        else -> null
    }

    private data class ColorOption(
        val rgb: Int?,
        val label: String,
        val isCustom: Boolean,
    )

    private class ColorOptionAdapter(
        context: Context,
        private val options: List<ColorOption>,
    ) : ArrayAdapter<ColorOption>(context, 0, options) {
        private val inflater = LayoutInflater.from(context)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: inflater.inflate(R.layout.danmaku_settings_color_item, parent, false)
            val option = options[position]
            val swatch = view.findViewById<View>(R.id.danmaku_settings_color_item_swatch)
            if (option.rgb != null) {
                swatch.visibility = View.VISIBLE
                swatch.background = DanmakuColorSwatch.create(view.context, option.rgb)
            } else {
                swatch.visibility = View.INVISIBLE
            }
            view.findViewById<TextView>(R.id.danmaku_settings_color_item_text).text = option.label
            return view
        }
    }
}
