package com.github.andreyasadchy.xtra.danmaku

import android.content.Context
import android.content.SharedPreferences
import android.view.SurfaceView
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.ui.chat.ChatViewModel
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import io.github.zaochuan5854.danmaku.DanmakuMessage
import io.github.zaochuan5854.danmaku.DanmakuSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient

/**
 * プレーヤーと [DanmakuSession] をつなぐ。
 *
 * - [ChatViewModel.danmakuMessages] (ライブのチャット受信) だけを変換して流す。
 * - ライブ以外・チャット無効・画面非表示・音声のみ・最小化・PiP (設定により) では描画を止める。
 * - [DanmakuPrefs.ENABLED] が false のときは供給元を止めて描画も止める。
 * - SharedPreferences の変更を監視して設定と有効状態を反映する。
 *
 * すべてのメソッドはメインスレッドから呼ぶ。ウィンドウに attach される前の
 * [SurfaceView] を渡して作る。
 */
class DanmakuController(
    context: Context,
    surfaceView: SurfaceView,
    okHttpClient: OkHttpClient,
    private val onStateChanged: (UiState) -> Unit = {},
) {
    data class UiState(
        val buttonVisible: Boolean,
        val enabled: Boolean,
    )

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.prefs()
    private val session = DanmakuSession(surfaceView, okHttpClient)

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
        if (key == null || released) return@OnSharedPreferenceChangeListener
        when {
            key == DanmakuPrefs.ENABLED ||
                key == DanmakuPrefs.BUTTON ||
                key == DanmakuPrefs.HIDE_IN_PIP ||
                key == C.CHAT_DISABLE -> update()

            key in DanmakuPrefs.SETTINGS_KEYS ->
                session.updateSettings(DanmakuPrefs.read(sharedPreferences))
        }
    }

    private var released = false
    private var playbackLive = false
    private var screenVisible = false
    private var minimized = false
    private var audioOnly = false
    private var inPictureInPicture = false
    private var chatViewModel: ChatViewModel? = null
    private var chatChannelKey: String? = null
    private var startedViewModel: ChatViewModel? = null
    private var renderingEnabled: Boolean? = null
    private var lastUiState: UiState? = null

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        session.updateSettings(DanmakuPrefs.read(prefs))
        update()
    }

    fun setLive(live: Boolean) {
        if (released || playbackLive == live) return
        playbackLive = live
        update()
    }

    fun setScreenVisible(visible: Boolean) {
        if (released || screenVisible == visible) return
        screenVisible = visible
        update()
    }

    fun setMinimized(minimized: Boolean) {
        if (released || this.minimized == minimized) return
        this.minimized = minimized
        update()
    }

    /** 音声のみ (または動画を表示しない画質) のとき true。 */
    fun setAudioOnly(audioOnly: Boolean) {
        if (released || this.audioOnly == audioOnly) return
        this.audioOnly = audioOnly
        update()
    }

    fun setInPictureInPicture(inPictureInPicture: Boolean) {
        if (released || this.inPictureInPicture == inPictureInPicture) return
        this.inPictureInPicture = inPictureInPicture
        update()
    }

    fun refreshSettings() {
        if (released) return
        session.updateSettings(DanmakuPrefs.read(prefs))
    }

    fun bindChat(viewModel: ChatViewModel, channelKey: String?) {
        if (released) return
        val previousChannelKey = this.chatChannelKey
        val channelChanged = previousChannelKey != null &&
            channelKey != null &&
            previousChannelKey != channelKey
        val viewModelChanged = chatViewModel !== viewModel
        chatViewModel = viewModel
        chatChannelKey = channelKey
        if (channelChanged) {
            session.clear()
        }
        if (viewModelChanged && startedViewModel != null) {
            startedViewModel = null
        }
        if (viewModelChanged || previousChannelKey != channelKey) {
            prefetchThirdPartyEmotes(viewModel)
        }
        update()
    }

    fun unbindChat() {
        if (released) return
        chatViewModel = null
        chatChannelKey = null
        session.prefetchEmotes(emptyList())
        update()
    }

    fun toggleEnabled() {
        if (released) return
        val enabled = prefs.getBoolean(DanmakuPrefs.ENABLED, DanmakuPrefs.DEFAULT_ENABLED)
        prefs.edit { putBoolean(DanmakuPrefs.ENABLED, !enabled) }
        update()
    }

    fun release() {
        if (released) return
        released = true
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        chatViewModel = null
        startedViewModel = null
        session.release()
    }

    private fun update() {
        if (released) return
        val enabled = prefs.getBoolean(DanmakuPrefs.ENABLED, DanmakuPrefs.DEFAULT_ENABLED)
        val chatUsable = !prefs.getBoolean(C.CHAT_DISABLE, false) &&
            chatViewModel != null &&
            !chatChannelKey.isNullOrBlank()
        val live = playbackLive && chatUsable
        val buttonVisible = live && prefs.getBoolean(DanmakuPrefs.BUTTON, DanmakuPrefs.DEFAULT_BUTTON)
        val viewModel = chatViewModel

        val hideInPip = prefs.getBoolean(DanmakuPrefs.HIDE_IN_PIP, DanmakuPrefs.DEFAULT_HIDE_IN_PIP)
        val render = enabled && live && viewModel != null &&
            screenVisible &&
            !minimized &&
            !audioOnly &&
            !(inPictureInPicture && hideInPip)
        if (render) {
            if (startedViewModel !== viewModel) {
                session.start(messagesFlow(viewModel!!))
                startedViewModel = viewModel
            }
            applyRendering(true)
        } else {
            // 描画しない間は購読もやめる (変換やエモート取得の無駄をなくす)。
            if (startedViewModel != null) {
                session.stop()
                startedViewModel = null
                session.prefetchEmotes(emptyList())
            }
            applyRendering(false)
        }

        val state = UiState(buttonVisible = buttonVisible, enabled = enabled)
        if (state != lastUiState) {
            lastUiState = state
            onStateChanged(state)
        }
    }

    private fun applyRendering(enabled: Boolean) {
        if (renderingEnabled != enabled) {
            renderingEnabled = enabled
            session.setRenderingEnabled(enabled)
        }
    }

    /**
     * [ChatViewModel.danmakuMessages] を変換して流す。エモートの索引はエモート一覧が変わったとき
     * ([ChatViewModel.thirdPartyEmotesUpdated]、または一覧の件数の変化) だけ作り直す。
     */
    private fun messagesFlow(viewModel: ChatViewModel): Flow<DanmakuMessage> = channelFlow {
        val dirty = AtomicBoolean(true)
        launch { viewModel.thirdPartyEmotesUpdated.collect { dirty.set(true) } }
        var index = DanmakuEmoteIndex.EMPTY
        var builtSizes = -1L
        viewModel.danmakuMessages.collect { chatMessage ->
            val sizes = emoteListSizes(viewModel)
            if (dirty.getAndSet(false) || sizes != builtSizes) {
                index = buildIndex(viewModel)
                builtSizes = sizes
                prefetchThirdPartyEmotes(viewModel)
            }
            val converted = DanmakuMessageConverter.convert(
                message = chatMessage,
                index = index,
                personalEmoteSetIdOf = { userId ->
                    synchronized(viewModel.stvUsers) {
                        viewModel.stvUsers.find { it.userId == userId }?.emoteSetId
                    }
                },
            )
            if (converted != null) send(converted)
        }
    }

    private fun emoteListSizes(viewModel: ChatViewModel): Long {
        val local = synchronized(viewModel.localTwitchEmotes) { viewModel.localTwitchEmotes.size }
        val thirdParty = synchronized(viewModel.thirdPartyEmotes) { viewModel.thirdPartyEmotes.size }
        val personal = synchronized(viewModel.personalEmoteSets) { viewModel.personalEmoteSets.size }
        return (local.toLong() shl 42) or (thirdParty.toLong() shl 21) or personal.toLong()
    }

    private fun buildIndex(viewModel: ChatViewModel): DanmakuEmoteIndex {
        val localTwitchEmotes = synchronized(viewModel.localTwitchEmotes) {
            viewModel.localTwitchEmotes.toList()
        }
        val thirdPartyEmotes = synchronized(viewModel.thirdPartyEmotes) {
            viewModel.thirdPartyEmotes.toList()
        }
        val personalEmoteSets = synchronized(viewModel.personalEmoteSets) {
            viewModel.personalEmoteSets.toMap()
        }
        return DanmakuEmoteIndex.build(localTwitchEmotes, thirdPartyEmotes, personalEmoteSets)
    }

    /** 7TV / BTTV / FFZ のエモートをディスクキャッシュに先読みする (Twitch のエモートは一覧が無いので対象外)。 */
    private fun prefetchThirdPartyEmotes(viewModel: ChatViewModel) {
        val thirdPartyEmotes = synchronized(viewModel.thirdPartyEmotes) {
            viewModel.thirdPartyEmotes.toList()
        }
        session.prefetchEmotes(DanmakuMessageConverter.prefetchEmotes(thirdPartyEmotes))
    }
}
