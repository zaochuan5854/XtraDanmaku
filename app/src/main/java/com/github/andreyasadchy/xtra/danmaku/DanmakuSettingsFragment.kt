package com.github.andreyasadchy.xtra.danmaku

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.navigation.fragment.findNavController
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.SettingsNavGraphDirections
import com.github.andreyasadchy.xtra.ui.settings.MaterialPreferenceFragment
import com.github.andreyasadchy.xtra.ui.settings.SettingsActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.appbar.AppBarLayout
import io.github.zaochuan5854.danmaku.DanmakuFrameRateOption
import io.github.zaochuan5854.danmaku.DanmakuFrameRates

class DanmakuSettingsFragment : MaterialPreferenceFragment() {

    private var frameRateOptions: List<DanmakuFrameRateOption> = emptyList()

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null) {
            when {
                key == C.CHAT_DISABLE -> updateWarningVisibility()
                key == DanmakuPrefs.PRESET -> {
                    updateCustomEnabled()
                    markChanged()
                }
                key == DanmakuPrefs.CUSTOM_FPS_DIVISOR -> {
                    refreshFrameRateSummary()
                    markChanged()
                }
                key in PREVIEW_KEYS -> {
                    updatePreview()
                    markChanged()
                }
                key in DANMAKU_KEYS -> markChanged()
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.danmaku_preferences, rootKey)
        setupPreferences()
    }

    private fun setupPreferences() {
        val options = DanmakuFrameRates.options(requireContext())
        frameRateOptions = options
        setupNoticePreferences()
        setupSeekBars()
        setupPreset(options)
        setupFrameRates(options)
        setupReset()
        updateWarningVisibility()
        updateCustomEnabled()
    }

    private fun setupNoticePreferences() {
        findPreference<Preference>(KEY_LIVE_ONLY)?.apply {
            isPersistent = false
            isSelectable = false
        }
        findPreference<Preference>(KEY_CHAT_WARNING)?.setOnPreferenceClickListener {
            requireActivity().findViewById<AppBarLayout>(R.id.appBar)?.setExpanded(true)
            findNavController().navigate(SettingsNavGraphDirections.actionGlobalChatSettingsFragment())
            true
        }
    }

    private fun setupSeekBars() {
        listOf(
            DanmakuPrefs.DURATION,
            DanmakuPrefs.TEXT_SIZE,
            DanmakuPrefs.DISPLAY_AREA,
            DanmakuPrefs.OPACITY,
            DanmakuPrefs.CUSTOM_MAX_COMMENTS,
        ).forEach { key ->
            val pref = findPreference<SeekBarPreference>(key) ?: return@forEach
            pref.summary = seekBarSummary(key, pref.value)
            pref.setOnPreferenceChangeListener { preference, newValue ->
                if (newValue is Int) {
                    preference.summary = seekBarSummary(key, newValue)
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun refreshSeekBarSummaries() {
        listOf(
            DanmakuPrefs.DURATION,
            DanmakuPrefs.TEXT_SIZE,
            DanmakuPrefs.DISPLAY_AREA,
            DanmakuPrefs.OPACITY,
            DanmakuPrefs.CUSTOM_MAX_COMMENTS,
        ).forEach { key ->
            findPreference<SeekBarPreference>(key)?.let { it.summary = seekBarSummary(key, it.value) }
        }
    }

    private fun seekBarSummary(key: String, value: Int): String = when (key) {
        DanmakuPrefs.DURATION -> getString(R.string.danmaku_settings_duration_summary, value)
        DanmakuPrefs.TEXT_SIZE -> getString(R.string.danmaku_settings_text_size_summary, value)
        DanmakuPrefs.DISPLAY_AREA -> getString(R.string.danmaku_settings_display_area_summary, value)
        DanmakuPrefs.OPACITY -> getString(R.string.danmaku_settings_opacity_summary, value)
        DanmakuPrefs.CUSTOM_MAX_COMMENTS -> getString(R.string.danmaku_settings_custom_max_comments_summary, value)
        else -> value.toString()
    }

    private fun setupPreset(options: List<DanmakuFrameRateOption>) {
        val pref = findPreference<ListPreference>(DanmakuPrefs.PRESET) ?: return
        val entries = DanmakuPrefs.PRESET_VALUES.map { value ->
            when (value) {
                "performance" -> getString(
                    R.string.danmaku_settings_preset_entry_performance,
                    fpsLabel(DanmakuSettingsFormat.resolvePresetFps(value, options)),
                )
                "balance" -> getString(
                    R.string.danmaku_settings_preset_entry_balance,
                    fpsLabel(DanmakuSettingsFormat.resolvePresetFps(value, options)),
                )
                "battery" -> getString(
                    R.string.danmaku_settings_preset_entry_battery,
                    fpsLabel(DanmakuSettingsFormat.resolvePresetFps(value, options)),
                )
                "custom" -> getString(R.string.danmaku_settings_preset_entry_custom)
                else -> value
            }
        }.toTypedArray()
        pref.entries = entries
        pref.entryValues = DanmakuPrefs.PRESET_VALUES.toTypedArray()
        pref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        if (pref.value?.let { it in DanmakuPrefs.PRESET_VALUES } != true) {
            pref.value = DanmakuPrefs.DEFAULT_PRESET
        }
        pref.setOnPreferenceChangeListener { _, newValue ->
            updateCustomEnabled(newValue as? String == "custom")
            true
        }
    }

    private fun setupFrameRates(options: List<DanmakuFrameRateOption>) {
        val pref = findPreference<ListPreference>(DanmakuPrefs.CUSTOM_FPS_DIVISOR) ?: return
        val choices = DanmakuSettingsFormat.buildFrameRateChoices(options) { fps ->
            getString(R.string.danmaku_settings_fps, DanmakuSettingsFormat.formatFps(fps))
        }
        pref.entries = choices.map { it.label }.toTypedArray()
        pref.entryValues = choices.map { it.value }.toTypedArray()
        pref.summary = frameRateSummary(pref.value, options)
        pref.setOnPreferenceChangeListener { preference, newValue ->
            preference.summary = frameRateSummary(newValue as? String, options)
            true
        }
    }

    private fun refreshFrameRateSummary() {
        val pref = findPreference<ListPreference>(DanmakuPrefs.CUSTOM_FPS_DIVISOR) ?: return
        pref.summary = frameRateSummary(pref.value, frameRateOptions)
    }

    private fun frameRateSummary(value: String?, options: List<DanmakuFrameRateOption>): String =
        DanmakuSettingsFormat.frameRateLabelForValue(value, options) { fps ->
            getString(R.string.danmaku_settings_fps, DanmakuSettingsFormat.formatFps(fps))
        } ?: getString(R.string.danmaku_settings_fps_unknown)

    private fun fpsLabel(fps: Float?): String =
        if (fps == null) {
            getString(R.string.danmaku_settings_fps_unknown)
        } else {
            getString(R.string.danmaku_settings_fps, DanmakuSettingsFormat.formatFps(fps))
        }

    private fun setupReset() {
        findPreference<Preference>(KEY_RESET)?.setOnPreferenceClickListener {
            requireContext().getAlertDialogBuilder()
                .setTitle(R.string.danmaku_settings_reset_title)
                .setMessage(R.string.danmaku_settings_reset_confirm)
                .setPositiveButton(R.string.danmaku_settings_reset_positive) { _, _ -> resetToDefaults() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun resetToDefaults() {
        findPreference<SwitchPreferenceCompat>(DanmakuPrefs.BUTTON)?.isChecked = DanmakuPrefs.DEFAULT_BUTTON
        findPreference<SwitchPreferenceCompat>(DanmakuPrefs.HIDE_IN_PIP)?.isChecked = DanmakuPrefs.DEFAULT_HIDE_IN_PIP
        findPreference<SeekBarPreference>(DanmakuPrefs.DURATION)?.value = DanmakuPrefs.DEFAULT_DURATION
        findPreference<SeekBarPreference>(DanmakuPrefs.TEXT_SIZE)?.value = DanmakuPrefs.DEFAULT_TEXT_SIZE
        findPreference<SeekBarPreference>(DanmakuPrefs.DISPLAY_AREA)?.value = DanmakuPrefs.DEFAULT_DISPLAY_AREA
        findPreference<SeekBarPreference>(DanmakuPrefs.OPACITY)?.value = DanmakuPrefs.DEFAULT_OPACITY
        DanmakuPrefs.parseColor(DanmakuPrefs.DEFAULT_TEXT_COLOR)?.let { color ->
            findPreference<DanmakuColorPreference>(DanmakuPrefs.TEXT_COLOR)?.setColor(color)
        }
        DanmakuPrefs.parseColor(DanmakuPrefs.DEFAULT_OUTLINE_COLOR)?.let { color ->
            findPreference<DanmakuColorPreference>(DanmakuPrefs.OUTLINE_COLOR)?.setColor(color)
        }
        findPreference<ListPreference>(DanmakuPrefs.PRESET)?.value = DanmakuPrefs.DEFAULT_PRESET
        findPreference<ListPreference>(DanmakuPrefs.CUSTOM_FPS_DIVISOR)?.apply {
            value = DanmakuPrefs.DEFAULT_CUSTOM_FPS_DIVISOR
            summary = frameRateSummary(value, frameRateOptions)
        }
        findPreference<SeekBarPreference>(DanmakuPrefs.CUSTOM_MAX_COMMENTS)?.value =
            DanmakuPrefs.DEFAULT_CUSTOM_MAX_COMMENTS
        findPreference<SwitchPreferenceCompat>(DanmakuPrefs.CUSTOM_EMOTES)?.isChecked = DanmakuPrefs.DEFAULT_CUSTOM_EMOTES
        findPreference<SwitchPreferenceCompat>(DanmakuPrefs.CUSTOM_ADPF)?.isChecked = DanmakuPrefs.DEFAULT_CUSTOM_ADPF
        findPreference<SwitchPreferenceCompat>(DanmakuPrefs.CUSTOM_LOW_RESOLUTION)?.isChecked =
            DanmakuPrefs.DEFAULT_CUSTOM_LOW_RESOLUTION
        refreshSeekBarSummaries()
        updateCustomEnabled()
        updatePreview()
        Toast.makeText(requireContext(), R.string.danmaku_settings_reset_done, Toast.LENGTH_SHORT).show()
    }

    private fun updateWarningVisibility() {
        val chatDisabled = context?.prefs()?.getBoolean(C.CHAT_DISABLE, false) ?: false
        findPreference<Preference>(KEY_CHAT_WARNING)?.isVisible = chatDisabled
    }

    private fun currentPreset(): String =
        findPreference<ListPreference>(DanmakuPrefs.PRESET)?.value ?: DanmakuPrefs.DEFAULT_PRESET

    private fun updateCustomEnabled(isCustom: Boolean = currentPreset() == "custom") {
        CUSTOM_KEYS.forEach { key ->
            findPreference<Preference>(key)?.isEnabled = isCustom
        }
    }

    private fun updatePreview() {
        findPreference<DanmakuPreviewPreference>(KEY_PREVIEW)?.refresh()
    }

    private fun markChanged() {
        (activity as? SettingsActivity)?.onSettingsChanged()
    }

    override fun onStart() {
        super.onStart()
        context?.prefs()?.registerOnSharedPreferenceChangeListener(prefsListener)
        updateWarningVisibility()
        updateCustomEnabled()
        updatePreview()
    }

    override fun onStop() {
        context?.prefs()?.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onStop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            listView.updatePadding(bottom = insets.bottom)
            WindowInsetsCompat.CONSUMED
        }
        requireActivity().findViewById<AppBarLayout>(R.id.appBar)?.let { appBar ->
            if (requireContext().prefs().getBoolean(C.UI_THEME_APPBAR_LIFT, true)) {
                listView.let {
                    appBar.setLiftOnScrollTargetView(it)
                    it.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                            super.onScrolled(recyclerView, dx, dy)
                            appBar.isLifted = recyclerView.canScrollVertically(-1)
                        }
                    })
                    it.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        appBar.isLifted = it.canScrollVertically(-1)
                    }
                }
            } else {
                appBar.setLiftable(false)
                appBar.background = null
            }
        }
    }

    companion object {
        private const val KEY_PREVIEW = "danmaku_settings_preview"
        private const val KEY_CHAT_WARNING = "danmaku_settings_chat_disabled_warning"
        private const val KEY_LIVE_ONLY = "danmaku_settings_live_only"
        private const val KEY_RESET = "danmaku_settings_reset"

        private val PREVIEW_KEYS = setOf(
            DanmakuPrefs.TEXT_SIZE,
            DanmakuPrefs.OPACITY,
            DanmakuPrefs.TEXT_COLOR,
            DanmakuPrefs.OUTLINE_COLOR,
        )
        private val CUSTOM_KEYS = listOf(
            DanmakuPrefs.CUSTOM_FPS_DIVISOR,
            DanmakuPrefs.CUSTOM_MAX_COMMENTS,
            DanmakuPrefs.CUSTOM_EMOTES,
            DanmakuPrefs.CUSTOM_ADPF,
            DanmakuPrefs.CUSTOM_LOW_RESOLUTION,
        )
        private val DANMAKU_KEYS = DanmakuPrefs.SETTINGS_KEYS + setOf(
            DanmakuPrefs.BUTTON,
            DanmakuPrefs.HIDE_IN_PIP,
        )
    }
}
