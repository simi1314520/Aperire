package com.dollchestra.aperire.ui.reader.engine

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.dollchestra.aperire.domain.reader.ReaderInboundCommand
import com.dollchestra.aperire.domain.reader.ReaderJson
import com.dollchestra.aperire.domain.reader.ReaderOutboundEvent
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 引擎包内共享的主线程 Handler，按需懒初始化以保持纯 JVM 单元测试免依赖 Android Looper。
 */
internal object EngineMainLooper {
    val handler: Handler by lazy { Handler(Looper.getMainLooper()) }

    inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            handler.post { block() }
        }
    }

    fun post(block: () -> Unit) {
        handler.post(block)
    }
}

/**
 * 原生向 Web Reader 下发控制指令的执行器（Inbound Bridge Commander）。
 *
 * 将领域层强类型入站指令直接序列化为 JavaScript 对象字面量注入 `window.onReaderCommand`，
 * 自动路由至主线程执行。
 */
object WebBridgeCommander {
    private const val TAG = "WebBridgeCommander"

    fun sendCommand(
        webView: WebView?,
        command: ReaderInboundCommand,
        onEvaluated: (() -> Unit)? = null,
    ) {
        if (webView == null) {
            onEvaluated?.invoke()
            return
        }
        EngineMainLooper.runOnMain {
            runCatching {
                val currentUrl = webView.url
                if (currentUrl != null && !ReaderAssetCache.isReaderVirtualOrigin(currentUrl)) {
                    Log.w(TAG, "Blocked command ${command::class.simpleName} for untrusted WebView origin")
                    onEvaluated?.invoke()
                    return@runCatching
                }
                val json = ReaderJson.encodeToString(ReaderInboundCommand.serializer(), command)
                val script = "if (typeof window !== 'undefined' && window.onReaderCommand) { window.onReaderCommand($json); }"
                webView.evaluateJavascript(script, onEvaluated?.let { cb -> { _ -> cb() } })
            }.onFailure { e ->
                runCatching {
                    Log.w(TAG, "Failed to send command ${command::class.simpleName} to WebView: ${e.message}", e)
                }
                onEvaluated?.invoke()
            }
        }
    }
}

/**
 * Web Reader 出站通信网关（Outbound Bridge Gateway）。
 *
 * 承担 JavascriptInterface 事件接入、高刷帧 `PROGRESS_CHANGED` 单帧合流与主线程安全派发；
 * 失活瞬间通过 [activeFlag] 与 Looper Token 原子截断一切未决帧与残余主线程回调。
 */
class WebBridgeHandler(
    private val onEvent: (ReaderOutboundEvent) -> Unit,
    private val dispatchToMain: ((() -> Unit) -> Unit)? = null
) {

    private val activeFlag = AtomicBoolean(true)
    val isActive: Boolean
        get() = activeFlag.get()

    @Volatile
    var hasSeenInitReady: Boolean = false
        private set

    private val progressLock = Any()
    private var pendingProgressPayload: String? = null
    private var isProgressScheduled = false
    private val dispatchToken = Any()
    private val hasPostedToMainHandler = AtomicBoolean(false)

    fun deactivate() {
        synchronized(progressLock) {
            activeFlag.set(false)
            pendingProgressPayload = null
            isProgressScheduled = false
        }
        if (dispatchToMain == null && hasPostedToMainHandler.getAndSet(false)) {
            runCatching { EngineMainLooper.handler.removeCallbacksAndMessages(dispatchToken) }
        }
    }

    @JavascriptInterface
    fun onNativeEvent(type: String, payloadJson: String?) {
        if (!activeFlag.get()) return
        val rawType = type.trim()

        if (rawType == EVENT_INIT_READY) {
            hasSeenInitReady = true
        }

        if (rawType == EVENT_PROGRESS_CHANGED) {
            val shouldSchedule = synchronized(progressLock) {
                if (!activeFlag.get()) return
                pendingProgressPayload = payloadJson
                if (isProgressScheduled) {
                    false
                } else {
                    isProgressScheduled = true
                    true
                }
            }
            if (shouldSchedule) {
                postToMain {
                    val latestPayload = synchronized(progressLock) {
                        isProgressScheduled = false
                        val payload = pendingProgressPayload
                        pendingProgressPayload = null
                        if (activeFlag.get()) payload else null
                    }
                    if (activeFlag.get() && latestPayload != null) {
                        parseAndDispatch(EVENT_PROGRESS_CHANGED, latestPayload)
                    }
                }
            }
            return
        }

        postToMain {
            if (activeFlag.get()) {
                parseAndDispatch(rawType, payloadJson)
            }
        }
    }

    private inline fun postToMain(crossinline block: () -> Unit) {
        if (!activeFlag.get()) return
        val customDispatcher = dispatchToMain
        if (customDispatcher != null) {
            customDispatcher {
                if (activeFlag.get()) {
                    block()
                }
            }
        } else {
            hasPostedToMainHandler.set(true)
            val posted = EngineMainLooper.handler.postDelayed(
                {
                    if (activeFlag.get()) {
                        block()
                    }
                },
                dispatchToken,
                0L
            )
            if (!posted) {
                hasPostedToMainHandler.set(false)
            }
        }
    }

    private fun parseAndDispatch(rawType: String, payloadJson: String?) {
        if (!activeFlag.get()) return
        val event = runCatching { decodeEvent(rawType, payloadJson) }
            .getOrElse { e ->
                runCatching {
                    Log.w(TAG, "Dropped malformed payload for outbound event type='$rawType', payload='$payloadJson'", e)
                }
                return
            }
        if (activeFlag.get()) {
            onEvent(event)
        }
    }

    companion object {
        private const val TAG = "WebBridgeHandler"

        const val EVENT_NAV_ACK = "NAV_ACK"
        const val EVENT_PROGRESS_CHANGED = "PROGRESS_CHANGED"
        const val EVENT_TEXT_SELECTION_CHANGED = "TEXT_SELECTION_CHANGED"
        const val EVENT_INIT_READY = "INIT_READY"
        const val EVENT_STAGE_READY = "STAGE_READY"
        const val EVENT_TAP_CENTER = "TAP_CENTER"
        const val EVENT_TAP_ACTION = "TAP_ACTION"
        const val EVENT_PAGE_TURN_REQUEST = "PAGE_TURN_REQUEST"
        const val EVENT_DOUBLE_TAP = "DOUBLE_TAP"
        const val EVENT_IMAGE_LONG_PRESS = "IMAGE_LONG_PRESS"
        const val EVENT_PREV_CHAPTER = "PREV_CHAPTER"
        const val EVENT_NEXT_CHAPTER = "NEXT_CHAPTER"
        const val EVENT_CHAPTER_ACTIVATED = "CHAPTER_ACTIVATED"
        const val EVENT_AUTO_SCROLL_PAUSED = "AUTO_SCROLL_PAUSED"
        const val EVENT_AUTO_SCROLL_PAUSE_STATE = "AUTO_SCROLL_PAUSE_STATE"
        const val EVENT_AUTO_SCROLL_FINISHED = "AUTO_SCROLL_FINISHED"
        const val EVENT_HAPTIC = "HAPTIC"
        const val EVENT_ERROR = "ERROR"

        fun parseEvent(type: String, payloadJson: String?): ReaderOutboundEvent {
            val rawType = type.trim()
            return runCatching { decodeEvent(rawType, payloadJson) }
                .getOrElse { ReaderOutboundEvent.UnknownEvent(rawType) }
        }

        private fun decodeEvent(rawType: String, payloadJson: String?): ReaderOutboundEvent {
            val jsonStr = payloadJson?.trim().orEmpty()
            val safeJsonStr = if (jsonStr.isEmpty()) "{}" else jsonStr

            return when (rawType) {
                EVENT_NAV_ACK -> {
                    val ack = ReaderJson.decodeFromString<ReaderOutboundEvent.NavigationAck>(safeJsonStr)
                    require(ack.chapterIndex >= 0) { "NAV_ACK chapterIndex cannot be negative: ${ack.chapterIndex}" }
                    ack
                }
                EVENT_PROGRESS_CHANGED -> {
                    val progress = ReaderJson.decodeFromString<ReaderOutboundEvent.ProgressChanged>(safeJsonStr)
                    require(progress.chapterIndex >= 0) { "PROGRESS_CHANGED chapterIndex cannot be negative: ${progress.chapterIndex}" }
                    progress
                }
                EVENT_TEXT_SELECTION_CHANGED -> {
                    ReaderJson.decodeFromString<ReaderOutboundEvent.TextSelectionChanged>(safeJsonStr)
                }
                EVENT_INIT_READY -> ReaderOutboundEvent.InitReady
                EVENT_STAGE_READY -> {
                    val ready = ReaderJson.decodeFromString<ReaderOutboundEvent.StageReady>(safeJsonStr)
                    require(ready.chapterIndex >= 0) { "STAGE_READY chapterIndex cannot be negative: ${ready.chapterIndex}" }
                    ready
                }
                EVENT_TAP_CENTER -> ReaderOutboundEvent.TapCenter
                EVENT_TAP_ACTION -> {
                    val tapAction = ReaderJson.decodeFromString<ReaderOutboundEvent.TapAction>(safeJsonStr)
                    require(tapAction.action.isNotEmpty()) { "TAP_ACTION action cannot be empty" }
                    tapAction
                }
                EVENT_PAGE_TURN_REQUEST -> {
                    ReaderJson.decodeFromString<ReaderOutboundEvent.PageTurnRequest>(safeJsonStr)
                }
                EVENT_DOUBLE_TAP -> ReaderOutboundEvent.DoubleTap
                EVENT_IMAGE_LONG_PRESS -> {
                    val img = ReaderJson.decodeFromString<ReaderOutboundEvent.ImageLongPress>(safeJsonStr)
                    require(img.url.isNotEmpty()) { "IMAGE_LONG_PRESS url cannot be empty" }
                    img
                }
                EVENT_PREV_CHAPTER -> ReaderOutboundEvent.PrevChapter
                EVENT_NEXT_CHAPTER -> ReaderOutboundEvent.NextChapter
                EVENT_CHAPTER_ACTIVATED -> {
                    val activated = ReaderJson.decodeFromString<ReaderOutboundEvent.ChapterActivated>(safeJsonStr)
                    require(activated.chapterIndex >= 0) { "CHAPTER_ACTIVATED chapterIndex cannot be negative: ${activated.chapterIndex}" }
                    activated
                }
                EVENT_AUTO_SCROLL_PAUSED -> ReaderOutboundEvent.AutoScrollPaused
                EVENT_AUTO_SCROLL_PAUSE_STATE -> {
                    ReaderJson.decodeFromString<ReaderOutboundEvent.AutoScrollPauseState>(safeJsonStr)
                }
                EVENT_AUTO_SCROLL_FINISHED -> ReaderOutboundEvent.AutoScrollFinished
                EVENT_HAPTIC -> ReaderJson.decodeFromString<ReaderOutboundEvent.Haptic>(safeJsonStr)
                EVENT_ERROR -> ReaderJson.decodeFromString<ReaderOutboundEvent.Error>(safeJsonStr)
                else -> ReaderOutboundEvent.UnknownEvent(rawType)
            }
        }
    }
}
