package com.dollchestra.aperire.ui.reader.engine

import android.util.Log
import android.webkit.WebView
import com.dollchestra.aperire.domain.book.Chapter
import com.dollchestra.aperire.domain.reader.ChapterSeekMode
import com.dollchestra.aperire.domain.reader.HapticFeedbackType
import com.dollchestra.aperire.domain.reader.NavigationDirection
import com.dollchestra.aperire.domain.reader.READER_VIRTUAL_ORIGIN
import com.dollchestra.aperire.domain.reader.ReaderInboundCommand
import com.dollchestra.aperire.domain.reader.ReaderOutboundEvent
import com.dollchestra.aperire.domain.reader.ReaderSeekMath
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.domain.reader.ResolvedWritingLayout
import com.dollchestra.aperire.domain.reader.TtsHighlightTarget
import com.dollchestra.aperire.domain.reader.parseReaderTapActionToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// region 1. Protocol & Phase Contracts
interface WebHostBridge {
    val state: ReaderCanvasState
    val virtualOrigin: String get() = READER_VIRTUAL_ORIGIN
    fun resolveCustomCss(): String = ""
    fun onHaptic(type: String)
    fun onPageTurnRequest(forward: Boolean, tapFractionX: Float, tapFractionY: Float) {}
    fun onPageVisualSettled(chapterIndex: Int, currentPage: Int, totalPages: Int) {}
}

data class PendingChapterDispatch(
    val bookUuid: String,
    val chapter: Chapter,
    val chapters: List<Chapter>,
    val seekRequestId: Long,
    val initialProgress: Float,
    val initialCharOffset: Int,
    val targetImagePath: String? = null,
    val targetAnchor: String? = null,
    val conservativePreload: Boolean = false,
) {
    internal val toEnd: Boolean get() = initialCharOffset == Int.MAX_VALUE
    internal val isInitialAtFirstPage: Boolean get() = !toEnd && initialProgress <= 0.05f

    internal fun toNavigateCommand(direction: NavigationDirection): ReaderInboundCommand.Navigate {
        val effectiveAnchor = targetAnchor?.takeIf { it.isNotBlank() }
            ?: chapter.anchorId?.takeIf {
                it.isNotBlank() &&
                    !toEnd &&
                    initialProgress <= 0f &&
                    initialCharOffset <= 0 &&
                    targetImagePath.isNullOrBlank()
            }
        return ReaderInboundCommand.Navigate(
            requestId = seekRequestId,
            chapterIndex = chapter.index,
            url = BookAssetProvider.buildChapterUrl(bookUuid, chapter),
            direction = direction,
            toEnd = toEnd,
            initialProgress = initialProgress,
            initialCharOffset = initialCharOffset,
            targetImagePath = targetImagePath,
            targetAnchor = effectiveAnchor,
        )
    }
}

/**
 * Web 渲染引擎生命周期状态机（常驻 App Shell 模式）。
 */
sealed interface WebEnginePhase {
    data class Detached(
        val pendingDispatch: PendingChapterDispatch? = null,
        val queuedCommands: List<ReaderInboundCommand> = emptyList(),
        val lastKnownChapterIndex: Int? = null,
    ) : WebEnginePhase

    data class AwaitingLoad(
        val queuedCommands: List<ReaderInboundCommand> = emptyList(),
        val lastKnownChapterIndex: Int? = null,
    ) : WebEnginePhase

    data class LoadingDocument(
        val generation: Long,
        val chapterIndex: Int,
        val initialSeekRequestId: Long = 0L,
        val pendingNavigate: PendingChapterDispatch? = null,
        val queuedCommands: List<ReaderInboundCommand> = emptyList(),
        val isPageFinished: Boolean = false,
        val isInitReady: Boolean = false,
    ) : WebEnginePhase

    data class Ready(
        val generation: Long,
        val activeChapterIndex: Int,
        val activeBookUuid: String = "",
    ) : WebEnginePhase
}

internal interface WebViewTransport {
    fun loadUrl(url: String)
    fun sendCommand(command: ReaderInboundCommand)
    var isSelectionActive: Boolean
    fun updateBoundaryState(isAtFirstPage: Boolean, isAtLastPage: Boolean)
}

private class AndroidWebViewTransport(
    val webView: WebView,
) : WebViewTransport {
    override fun loadUrl(url: String) = webView.loadUrl(url)

    override fun sendCommand(command: ReaderInboundCommand) =
        WebBridgeCommander.sendCommand(webView, command)

    override var isSelectionActive: Boolean
        get() = (webView as? ReaderWebView)?.isSelectionActive == true
        set(value) { (webView as? ReaderWebView)?.isSelectionActive = value }

    override fun updateBoundaryState(isAtFirstPage: Boolean, isAtLastPage: Boolean) {
        (webView as? ReaderWebView)?.let { wv ->
            wv.isAtFirstPageInChapter = isAtFirstPage
            wv.isAtLastPageInChapter = isAtLastPage
        }
    }
}

private data class PendingSettingsInput(
    val settings: ReadingSettings,
    val bgHex: String,
    val fgHex: String,
    val isDark: Boolean,
    val resolvedLayout: ResolvedWritingLayout,
)
// endregion

// region 2. Controller State & Lifecycle
class WebEngineController : ReaderEngineHandle {

    private var hostBridge: WebHostBridge? = null
    private var transport: WebViewTransport? = null
    private var nextGeneration: Long = 1L

    private val _phase = MutableStateFlow<WebEnginePhase>(WebEnginePhase.Detached())
    val phase: StateFlow<WebEnginePhase> = _phase.asStateFlow()

    private val _selectionActive = MutableStateFlow(false)
    val selectionActive: StateFlow<Boolean> = _selectionActive.asStateFlow()

    private val _paintedBookUuid = MutableStateFlow<String?>(null)
    val paintedBookUuid: StateFlow<String?> = _paintedBookUuid.asStateFlow()

    private val _visualStyleSignature = MutableStateFlow(0)
    val visualStyleSignature: StateFlow<Int> = _visualStyleSignature.asStateFlow()

    val currentPhase: WebEnginePhase get() = _phase.value
    val isReady: Boolean get() = _phase.value is WebEnginePhase.Ready
    val isSelectionActive: Boolean get() = _selectionActive.value

    private var appliedStyleSnapshot: WarmedShellStyleSnapshot? = null
    private var appliedStyleInput: PendingSettingsInput? = null
    private var lastSettingsInput: PendingSettingsInput? = null
    private var configuredBookUuid: String? = null
    private var configuredChapterCount: Int = -1
    private var configuredExpandedPreload: Boolean = false
    private var configuredConservativePreload: Boolean = false

    internal val lastPaletteCommand: ReaderInboundCommand.ApplyPalette? get() = appliedStyleSnapshot?.paletteCommand
    internal val lastTypographyCommand: ReaderInboundCommand.ApplyTypography? get() = appliedStyleSnapshot?.typographyCommand
    internal val lastPageModeCommand: ReaderInboundCommand.SetPageMode? get() = appliedStyleSnapshot?.pageModeCommand
    internal val lastGesturesCommand: ReaderInboundCommand.UpdateGestures? get() = appliedStyleSnapshot?.gesturesCommand
    internal var lastSearchHighlightsCommand: ReaderInboundCommand.SetSearchHighlights? = null
        private set
    internal var lastTtsHighlightCommand: ReaderInboundCommand.SetTtsHighlight? = null
        private set
    internal var lastBookBoundariesCommand: ReaderInboundCommand.SetBookBoundaries? = null
        private set

    var bridgeHandler = WebBridgeHandler(onEvent = ::handleOutboundEvent)
        private set

    fun bindHost(bridge: WebHostBridge) {
        this.hostBridge = bridge
    }

    override fun clearSelection() {
        val activeTransport = transport ?: return
        if (_phase.value is WebEnginePhase.Ready) {
            activeTransport.sendCommand(ReaderInboundCommand.ClearSelection)
        }
    }

    override fun locateTtsHighlight(target: TtsHighlightTarget) {
        val command = ReaderInboundCommand.SetTtsHighlight(
            chapterIndex = target.chapterIndex,
            blockIndex = target.blockIndex,
            startOffset = target.startOffset,
            endOffset = target.endOffset,
            autoScroll = true,
        )
        lastTtsHighlightCommand = command
        sendCommandOrQueue(command)
    }

    fun recoverFromFailure(
        fallbackChapterIndex: Int? = null,
        forceReload: Boolean = false,
    ) {
        _phase.value = when (val current = _phase.value) {
            is WebEnginePhase.Detached -> current.copy(
                pendingDispatch = null,
                queuedCommands = emptyList(),
                lastKnownChapterIndex = fallbackChapterIndex ?: current.lastKnownChapterIndex,
            )
            is WebEnginePhase.AwaitingLoad -> current.copy(
                queuedCommands = emptyList(),
                lastKnownChapterIndex = fallbackChapterIndex ?: current.lastKnownChapterIndex,
            )
            is WebEnginePhase.LoadingDocument -> {
                resetConfiguredBook()
                WebEnginePhase.AwaitingLoad(lastKnownChapterIndex = fallbackChapterIndex)
            }
            is WebEnginePhase.Ready -> if (forceReload) {
                resetConfiguredBook()
                appliedStyleSnapshot = null
                appliedStyleInput = null
                _selectionActive.value = false
                _paintedBookUuid.value = null
                WebEnginePhase.AwaitingLoad(lastKnownChapterIndex = fallbackChapterIndex ?: current.activeChapterIndex)
            } else {
                current.copy(
                    generation = nextGeneration++,
                    activeChapterIndex = fallbackChapterIndex ?: current.activeChapterIndex,
                )
            }
        }
    }

    fun attachWebView(
        view: WebView,
        isPageFinished: Boolean = false,
        isInitReady: Boolean = false,
        isShellLoading: Boolean = false,
        warmedStyleSnapshot: WarmedShellStyleSnapshot? = null,
    ) {
        if ((transport as? AndroidWebViewTransport)?.webView === view && _phase.value !is WebEnginePhase.Detached) return
        attachTransport(
            transport = AndroidWebViewTransport(view),
            isPageFinished = isPageFinished,
            isInitReady = isInitReady,
            isShellLoading = isShellLoading,
            warmedStyleSnapshot = warmedStyleSnapshot,
        )
    }

    internal fun attachTransport(
        transport: WebViewTransport,
        isPageFinished: Boolean = false,
        isInitReady: Boolean = false,
        isShellLoading: Boolean = false,
        warmedStyleSnapshot: WarmedShellStyleSnapshot? = null,
    ) {
        if (!bridgeHandler.isActive) {
            bridgeHandler = WebBridgeHandler(onEvent = ::handleOutboundEvent)
        }
        this.transport = transport
        _selectionActive.value = transport.isSelectionActive

        val (pending, queued, lastChapter) = when (val current = _phase.value) {
            is WebEnginePhase.Detached -> Triple(current.pendingDispatch, current.queuedCommands, current.lastKnownChapterIndex)
            else -> {
                resetConfiguredBook()
                appliedStyleSnapshot = null
                appliedStyleInput = null
                _paintedBookUuid.value = null
                Triple(null, emptyList(), currentKnownChapterIndex())
            }
        }

        if (isPageFinished && isInitReady) {
            _phase.value = WebEnginePhase.Ready(
                generation = nextGeneration++,
                activeChapterIndex = pending?.chapter?.index ?: lastChapter ?: 0,
                activeBookUuid = "",
            )
            appliedStyleSnapshot = warmedStyleSnapshot
            appliedStyleInput = null
            lastSettingsInput?.let { input ->
                dispatchSettings(
                    settings = input.settings,
                    bgHex = input.bgHex,
                    fgHex = input.fgHex,
                    isDark = input.isDark,
                    resolvedLayout = input.resolvedLayout,
                    force = false,
                    virtualOrigin = hostBridge?.virtualOrigin ?: READER_VIRTUAL_ORIGIN,
                )
            }
            flushActiveCommands(transport, queued)
            if (pending != null) dispatchPendingSeek(pending)
            return
        }

        if (isShellLoading) {
            pending?.let {
                transport.updateBoundaryState(isAtFirstPage = it.isInitialAtFirstPage, isAtLastPage = it.toEnd)
            }
            _phase.value = WebEnginePhase.LoadingDocument(
                generation = nextGeneration++,
                chapterIndex = pending?.chapter?.index ?: lastChapter ?: 0,
                initialSeekRequestId = pending?.seekRequestId ?: 0L,
                pendingNavigate = pending,
                queuedCommands = retainStyleCommands(queued),
                isPageFinished = isPageFinished,
                isInitReady = isInitReady,
            )
            return
        }

        _phase.value = WebEnginePhase.AwaitingLoad(queuedCommands = queued, lastKnownChapterIndex = lastChapter)
        if (pending != null) dispatchPendingSeek(pending)
    }

    fun exportAppliedStyleSnapshot(): WarmedShellStyleSnapshot? =
        if (isReady) appliedStyleSnapshot else null

    fun detachWebView() {
        transport = null
        _selectionActive.value = false
        _paintedBookUuid.value = null
        val lastChapter = currentKnownChapterIndex()
        resetConfiguredBook()
        appliedStyleSnapshot = null
        appliedStyleInput = null
        _phase.value = WebEnginePhase.Detached(lastKnownChapterIndex = lastChapter)
    }

    fun onPageFinished(url: String?, virtualOrigin: String = READER_VIRTUAL_ORIGIN) {
        val current = _phase.value as? WebEnginePhase.LoadingDocument ?: return
        if (url == null || !url.startsWith(virtualOrigin, ignoreCase = true) ||
            url.substringBefore('#') != ReaderAssetCache.SHELL_URL
        ) return
        val updated = current.copy(isPageFinished = true)
        _phase.value = updated
        completeLoadingIfReady(updated)
    }

    fun onMainFrameError(url: String? = null) {
        val current = _phase.value as? WebEnginePhase.LoadingDocument ?: return
        if (url != null && url.substringBefore('#') != ReaderAssetCache.SHELL_URL) return
        Log.w(TAG, "Shell load failed for generation=${current.generation}")
        resetConfiguredBook()
        _phase.value = WebEnginePhase.AwaitingLoad(queuedCommands = retainStyleCommands(current.queuedCommands))
        val errorMessage = "Shell load failed for ${url ?: ReaderAssetCache.SHELL_URL}"
        if (current.initialSeekRequestId > 0L) {
            dispatchNavigationAck(current.initialSeekRequestId, current.chapterIndex, false, errorMessage)
        }
        val pendingNav = current.pendingNavigate
        if (pendingNav != null && pendingNav.seekRequestId > 0L && pendingNav.seekRequestId != current.initialSeekRequestId) {
            dispatchNavigationAck(pendingNav.seekRequestId, pendingNav.chapter.index, false, errorMessage)
        }
    }
// endregion

// region 3. Inbound Settings & Navigation Dispatch
    fun seedSettingsSnapshot(
        settings: ReadingSettings,
        bgHex: String,
        fgHex: String,
        isDark: Boolean,
        resolvedLayout: ResolvedWritingLayout = ResolvedWritingLayout.HORIZONTAL_LTR,
        virtualOrigin: String = READER_VIRTUAL_ORIGIN,
    ) {
        val input = PendingSettingsInput(settings, bgHex, fgHex, isDark, resolvedLayout)
        lastSettingsInput = input
        appliedStyleInput = input
        appliedStyleSnapshot = WarmedShellStyleSnapshot.from(settings, bgHex, fgHex, isDark, resolvedLayout, virtualOrigin)
        refreshVisualStyleSignature()
    }

    fun dispatchSettings(
        settings: ReadingSettings,
        bgHex: String,
        fgHex: String,
        isDark: Boolean,
        resolvedLayout: ResolvedWritingLayout = lastSettingsInput?.resolvedLayout ?: ResolvedWritingLayout.HORIZONTAL_LTR,
        force: Boolean = false,
        virtualOrigin: String = hostBridge?.virtualOrigin ?: READER_VIRTUAL_ORIGIN,
    ) {
        val input = PendingSettingsInput(settings, bgHex, fgHex, isDark, resolvedLayout)
        if (!force && appliedStyleInput == input && appliedStyleSnapshot != null) return
        lastSettingsInput = input
        val targetSnapshot = WarmedShellStyleSnapshot.from(settings, bgHex, fgHex, isDark, resolvedLayout, virtualOrigin)
        val commands = targetSnapshot.diffCommandsFrom(
            previous = appliedStyleSnapshot,
            force = force,
            resolveCustomCss = { hostBridge?.resolveCustomCss().orEmpty() },
        )
        appliedStyleSnapshot = targetSnapshot
        appliedStyleInput = input
        refreshVisualStyleSignature()
        for (command in commands) sendCommandOrQueue(command)
    }

    fun setBookBoundaries(
        canPullPrevBook: Boolean,
        canPullNextBook: Boolean,
    ) {
        val command = ReaderInboundCommand.SetBookBoundaries(
            canPullPrevBook = canPullPrevBook,
            canPullNextBook = canPullNextBook,
        )
        if (lastBookBoundariesCommand == command) return
        lastBookBoundariesCommand = command
        sendCommandOrQueue(command)
    }

    fun setSearchHighlights(
        query: String,
        activeChapterIndex: Int,
        activeBlockIndex: Int,
        activeOccurrenceInBlock: Int,
        activeOccurrenceInChapter: Int,
    ) {
        if (lastSearchHighlightsCommand == null && query.isEmpty()) return
        val command = ReaderInboundCommand.SetSearchHighlights(
            query = query,
            activeChapterIndex = activeChapterIndex,
            activeBlockIndex = activeBlockIndex,
            activeOccurrenceInBlock = activeOccurrenceInBlock,
            activeOccurrenceInChapter = activeOccurrenceInChapter,
        )
        if (lastSearchHighlightsCommand == command) return
        lastSearchHighlightsCommand = command
        refreshVisualStyleSignature()
        sendCommandOrQueue(command)
    }

    fun setTtsHighlight(
        chapterIndex: Int,
        blockIndex: Int,
        startOffset: Int,
        endOffset: Int,
        autoScroll: Boolean,
    ) {
        if (lastTtsHighlightCommand == null && chapterIndex < 0) return
        val command = ReaderInboundCommand.SetTtsHighlight(
            chapterIndex = chapterIndex,
            blockIndex = blockIndex,
            startOffset = startOffset,
            endOffset = endOffset,
            autoScroll = autoScroll,
        )
        if (lastTtsHighlightCommand == command) return
        lastTtsHighlightCommand = command
        refreshVisualStyleSignature()
        sendCommandOrQueue(command)
    }

    fun performSeek(
        bookUuid: String,
        chapter: Chapter,
        chapters: List<Chapter>,
        seekRequestId: Long,
        initialProgress: Float,
        initialCharOffset: Int,
        targetImagePath: String? = null,
        targetAnchor: String? = null,
        conservativePreload: Boolean = false,
    ) {
        val minIdx = ReaderSeekMath.resolveMinChapterIndex(chapters)
        if (chapter.isCover || chapter.index < minIdx) {
            clearPendingDispatches()
            if (seekRequestId > 0L) dispatchNavigationAck(seekRequestId, chapter.index, true, null)
            return
        }

        val dispatch = PendingChapterDispatch(
            bookUuid = bookUuid,
            chapter = chapter,
            chapters = chapters,
            seekRequestId = seekRequestId,
            initialProgress = initialProgress,
            initialCharOffset = initialCharOffset,
            targetImagePath = targetImagePath,
            targetAnchor = targetAnchor,
            conservativePreload = conservativePreload,
        )
        val configureCmd = buildConfigureCommandIfNeeded(bookUuid, chapters, minIdx, conservativePreload)

        when (val current = _phase.value) {
            is WebEnginePhase.Detached -> {
                _phase.value = current.copy(
                    pendingDispatch = dispatch,
                    queuedCommands = appendOptionalCommand(current.queuedCommands, configureCmd),
                )
            }
            is WebEnginePhase.AwaitingLoad -> {
                val activeTransport = transport ?: return
                activeTransport.updateBoundaryState(isAtFirstPage = dispatch.isInitialAtFirstPage, isAtLastPage = dispatch.toEnd)
                val baseQueue = retainStyleCommands(current.queuedCommands)
                _phase.value = WebEnginePhase.LoadingDocument(
                    generation = nextGeneration++,
                    chapterIndex = chapter.index,
                    initialSeekRequestId = seekRequestId,
                    pendingNavigate = dispatch,
                    queuedCommands = appendOptionalCommand(baseQueue, configureCmd),
                )
                activeTransport.loadUrl(ReaderAssetCache.SHELL_URL)
            }
            is WebEnginePhase.LoadingDocument -> {
                val activeTransport = transport ?: return
                activeTransport.updateBoundaryState(isAtFirstPage = dispatch.isInitialAtFirstPage, isAtLastPage = dispatch.toEnd)
                val baseQueue = retainStyleCommands(current.queuedCommands)
                _phase.value = current.copy(
                    pendingNavigate = dispatch,
                    queuedCommands = appendOptionalCommand(baseQueue, configureCmd),
                )
            }
            is WebEnginePhase.Ready -> dispatchReadySeek(current, dispatch, configureCmd)
        }
    }

    private fun dispatchReadySeek(
        current: WebEnginePhase.Ready,
        dispatch: PendingChapterDispatch,
        configureCmd: ReaderInboundCommand.ConfigureBook?,
    ) {
        val activeTransport = transport ?: return
        val direction = if (current.activeBookUuid == dispatch.bookUuid) {
            when (dispatch.chapter.index - current.activeChapterIndex) {
                1 -> NavigationDirection.NEXT
                -1 -> NavigationDirection.PREV
                else -> NavigationDirection.JUMP
            }
        } else {
            NavigationDirection.JUMP
        }
        activeTransport.updateBoundaryState(isAtFirstPage = dispatch.isInitialAtFirstPage, isAtLastPage = dispatch.toEnd)
        if (configureCmd != null) {
            activeTransport.sendCommand(configureCmd)
            lastBookBoundariesCommand?.let(activeTransport::sendCommand)
        }
        if (current.activeBookUuid != dispatch.bookUuid) {
            _paintedBookUuid.value = null
            _phase.value = current.copy(activeBookUuid = dispatch.bookUuid)
        }
        activeTransport.sendCommand(dispatch.toNavigateCommand(direction))
    }

    private fun appendOptionalCommand(
        existing: List<ReaderInboundCommand>,
        command: ReaderInboundCommand?,
    ): List<ReaderInboundCommand> = if (command != null) upsertCommand(existing, command) else existing

    fun onChapterChanged(
        bookUuid: String,
        chapter: Chapter,
        chapters: List<Chapter>,
        seekRequestId: Long,
        initialProgress: Float,
        initialCharOffset: Int,
        targetImagePath: String? = null,
        targetAnchor: String? = null,
        conservativePreload: Boolean = false,
    ) {
        val current = _phase.value
        if (current is WebEnginePhase.Ready && current.activeBookUuid == bookUuid && seekRequestId <= 0L) return
        performSeek(
            bookUuid = bookUuid,
            chapter = chapter,
            chapters = chapters,
            seekRequestId = seekRequestId,
            initialProgress = initialProgress,
            initialCharOffset = initialCharOffset,
            targetImagePath = targetImagePath,
            targetAnchor = targetAnchor,
            conservativePreload = conservativePreload,
        )
    }

    fun turnPage(forward: Boolean, instant: Boolean = false, silent: Boolean = false) =
        sendCommandOrQueue(ReaderInboundCommand.TurnPage(forward, instant, silent))

    private var lastAutoScrollCommand: ReaderInboundCommand.SetAutoScroll? = null

    fun setAutoScroll(enabled: Boolean, speedLinesPerMinute: Int) {
        val command = ReaderInboundCommand.SetAutoScroll(
            enabled = enabled,
            speedLinesPerMinute = speedLinesPerMinute.coerceIn(
                ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
                ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
            )
        )
        if (lastAutoScrollCommand == command) return
        lastAutoScrollCommand = command
        sendCommandOrQueue(command)
    }

    override fun seekInChapter(
        progress: Float,
        page: Int,
        mode: ChapterSeekMode
    ) {
        if (_phase.value !is WebEnginePhase.Ready) return
        transport?.sendCommand(
            ReaderInboundCommand.SeekInChapter(
                progress = progress.coerceIn(0f, 1f),
                page = page.coerceAtLeast(0),
                mode = mode
            )
        )
    }
// endregion

// region 4. Outbound Event Handling & Helpers
    fun handleOutboundEvent(event: ReaderOutboundEvent) {
        val bridge = hostBridge
        when (event) {
            is ReaderOutboundEvent.InitReady -> {
                val current = _phase.value as? WebEnginePhase.LoadingDocument ?: return
                val updated = current.copy(isInitReady = true)
                _phase.value = updated
                completeLoadingIfReady(updated)
            }
            is ReaderOutboundEvent.StageReady -> {
                val current = _phase.value
                val resolvedBookUuid = event.bookUuid?.takeIf { it.isNotEmpty() }
                    ?: configuredBookUuid
                    ?: (current as? WebEnginePhase.Ready)?.activeBookUuid
                if (current is WebEnginePhase.Ready) {
                    _phase.value = current.copy(activeChapterIndex = event.chapterIndex)
                }
                if (!resolvedBookUuid.isNullOrEmpty()) _paintedBookUuid.value = resolvedBookUuid
            }
            is ReaderOutboundEvent.NavigationAck -> {
                if (event.success) {
                    (_phase.value as? WebEnginePhase.Ready)?.let {
                        _phase.value = it.copy(activeChapterIndex = event.chapterIndex)
                    }
                } else {
                    Log.w(TAG, "Navigation failed for requestId=${event.requestId}, chapterIndex=${event.chapterIndex}: ${event.error}")
                }
                dispatchNavigationAck(event.requestId, event.chapterIndex, event.success, event.error)
            }
            is ReaderOutboundEvent.ProgressChanged -> {
                // 滚动进度高频回调：章节号未变化时不复制/不重发 StateFlow，
                // 避免带动宿主 WebView 子树无意义重组。
                val ready = _phase.value as? WebEnginePhase.Ready
                if (ready != null && ready.activeChapterIndex != event.chapterIndex) {
                    _phase.value = ready.copy(activeChapterIndex = event.chapterIndex)
                }
                transport?.updateBoundaryState(
                    isAtFirstPage = event.currentPage <= 1,
                    isAtLastPage = event.totalPages > 0 && event.currentPage >= event.totalPages,
                )
                bridge?.state?.onProgressUpdate?.invoke(
                    event.chapterIndex,
                    event.blockIndex,
                    event.progress,
                    event.currentPage,
                    event.totalPages,
                    event.epoch,
                    event.snippet.orEmpty()
                )
                bridge?.onPageVisualSettled(event.chapterIndex, event.currentPage, event.totalPages)
            }
            is ReaderOutboundEvent.TapCenter -> bridge?.state?.onToggleControls?.invoke()
            is ReaderOutboundEvent.TapAction -> parseReaderTapActionToken(event.action)?.let {
                bridge?.state?.onTapAction?.invoke(it)
            }
            is ReaderOutboundEvent.PageTurnRequest -> bridge?.onPageTurnRequest(
                forward = event.forward,
                tapFractionX = event.tapFractionX,
                tapFractionY = event.tapFractionY,
            )
            is ReaderOutboundEvent.DoubleTap -> bridge?.state?.onDoubleTap?.invoke()
            is ReaderOutboundEvent.ImageLongPress -> bridge?.state?.onImageLongPress?.invoke(event)
            is ReaderOutboundEvent.PrevChapter -> bridge?.state?.onPrevChapter?.invoke()
            is ReaderOutboundEvent.NextChapter -> bridge?.state?.onNextChapter?.invoke()
            is ReaderOutboundEvent.ChapterActivated -> {
                val ready = _phase.value as? WebEnginePhase.Ready
                if (ready != null && ready.activeChapterIndex != event.chapterIndex) {
                    _phase.value = ready.copy(activeChapterIndex = event.chapterIndex)
                }
                bridge?.state?.onChapterActivated?.invoke(event.chapterIndex)
            }
            is ReaderOutboundEvent.AutoScrollPaused -> bridge?.state?.onAutoScrollPaused?.invoke()
            is ReaderOutboundEvent.AutoScrollPauseState ->
                bridge?.state?.onAutoScrollPauseState?.invoke(event.paused)
            is ReaderOutboundEvent.AutoScrollFinished -> bridge?.state?.onAutoScrollFinished?.invoke()
            is ReaderOutboundEvent.Haptic -> bridge?.onHaptic(
                if (event.type == HapticFeedbackType.TURN) "turn" else "boundary"
            )
            is ReaderOutboundEvent.TextSelectionChanged -> {
                transport?.isSelectionActive = event.active
                _selectionActive.value = event.active
                bridge?.state?.onTextSelectionChanged?.invoke(event)
            }
            is ReaderOutboundEvent.Error -> Log.e(TAG, "Web Reader Error: ${event.message}${event.stack?.let { "\n$it" }.orEmpty()}")
            is ReaderOutboundEvent.UnknownEvent -> Unit
        }
    }

    private fun completeLoadingIfReady(loading: WebEnginePhase.LoadingDocument) {
        if (!loading.isPageFinished || !loading.isInitReady) return
        val activeTransport = transport ?: return

        val forcedStyleCommands = (
            appliedStyleSnapshot ?: lastSettingsInput?.let { input ->
                WarmedShellStyleSnapshot.from(
                    settings = input.settings,
                    bgHex = input.bgHex,
                    fgHex = input.fgHex,
                    isDark = input.isDark,
                    resolvedLayout = input.resolvedLayout,
                    virtualOrigin = hostBridge?.virtualOrigin ?: READER_VIRTUAL_ORIGIN,
                ).also { appliedStyleSnapshot = it }
            }
        )?.diffCommandsFrom(previous = null, force = true) { hostBridge?.resolveCustomCss().orEmpty() }.orEmpty()

        val settled = _phase.value as? WebEnginePhase.LoadingDocument ?: return
        if (settled.generation != loading.generation) return

        val pendingNav = settled.pendingNavigate
        val mergedQueue = forcedStyleCommands.fold(settled.queuedCommands, ::upsertCommand)
        val commandsToFlush = buildList {
            addAll(mergedQueue)
            appendActiveHighlights()
            if (pendingNav != null) {
                val minIdx = ReaderSeekMath.resolveMinChapterIndex(pendingNav.chapters)
                buildConfigureCommandIfNeeded(
                    pendingNav.bookUuid,
                    pendingNav.chapters,
                    minIdx,
                    pendingNav.conservativePreload
                )?.let { cfg ->
                    removeAll { it is ReaderInboundCommand.ConfigureBook }
                    add(cfg)
                }
                removeAll { it is ReaderInboundCommand.Navigate }
                add(pendingNav.toNavigateCommand(NavigationDirection.JUMP))
            }
        }.sortedBy(::commandTopologicalOrder)

        _phase.value = WebEnginePhase.Ready(
            generation = settled.generation,
            activeChapterIndex = pendingNav?.chapter?.index ?: settled.chapterIndex,
            activeBookUuid = pendingNav?.bookUuid ?: configuredBookUuid.orEmpty(),
        )
        for (cmd in commandsToFlush) activeTransport.sendCommand(cmd)
    }

    private fun flushActiveCommands(activeTransport: WebViewTransport, queued: List<ReaderInboundCommand>) {
        val commandsToFlush = buildList {
            addAll(queued)
            appendActiveHighlights()
        }.sortedBy(::commandTopologicalOrder)
        for (cmd in commandsToFlush) activeTransport.sendCommand(cmd)
    }

    private fun MutableList<ReaderInboundCommand>.appendActiveHighlights() {
        lastBookBoundariesCommand?.let { cmd ->
            if (none { it is ReaderInboundCommand.SetBookBoundaries }) add(cmd)
        }
        lastSearchHighlightsCommand?.let { cmd ->
            if (none { it is ReaderInboundCommand.SetSearchHighlights }) add(cmd)
        }
        lastTtsHighlightCommand?.let { cmd ->
            if (none { it is ReaderInboundCommand.SetTtsHighlight }) add(cmd)
        }
    }

    private fun dispatchPendingSeek(pending: PendingChapterDispatch) {
        performSeek(
            bookUuid = pending.bookUuid,
            chapter = pending.chapter,
            chapters = pending.chapters,
            seekRequestId = pending.seekRequestId,
            initialProgress = pending.initialProgress,
            initialCharOffset = pending.initialCharOffset,
            targetImagePath = pending.targetImagePath,
            targetAnchor = pending.targetAnchor,
            conservativePreload = pending.conservativePreload,
        )
    }

    private fun currentKnownChapterIndex(): Int? = when (val current = _phase.value) {
        is WebEnginePhase.Ready -> current.activeChapterIndex
        is WebEnginePhase.LoadingDocument -> current.chapterIndex
        is WebEnginePhase.AwaitingLoad -> current.lastKnownChapterIndex
        is WebEnginePhase.Detached -> current.lastKnownChapterIndex
    }

    private fun resetConfiguredBook() {
        nextGeneration++
        configuredBookUuid = null
        configuredChapterCount = -1
        configuredExpandedPreload = false
        configuredConservativePreload = false
    }

    private fun refreshVisualStyleSignature() {
        var hash = appliedStyleSnapshot?.visualSignatureHash() ?: 0
        hash = 31 * hash + (lastSearchHighlightsCommand?.hashCode() ?: 0)
        hash = 31 * hash + (lastTtsHighlightCommand?.hashCode() ?: 0)
        _visualStyleSignature.value = hash
    }

    private fun buildConfigureCommandIfNeeded(
        bookUuid: String,
        chapters: List<Chapter>,
        minIdx: Int,
        conservativePreload: Boolean = false,
    ): ReaderInboundCommand.ConfigureBook? {
        val expandedPreload = !conservativePreload && BookAssetProvider.expandedPreloadWindowEnabled
        val isSameBook = configuredBookUuid == bookUuid && configuredChapterCount == chapters.size
        val isSamePreload = configuredExpandedPreload == expandedPreload &&
            configuredConservativePreload == conservativePreload
        if (isSameBook && isSamePreload) {
            return null
        }
        configuredBookUuid = bookUuid
        configuredChapterCount = chapters.size
        configuredExpandedPreload = expandedPreload
        configuredConservativePreload = conservativePreload
        return ReaderInboundCommand.ConfigureBook(
            bookUuid = bookUuid,
            totalChapters = chapters.size,
            minChapterIndex = minIdx,
            chapterUrls = BookAssetProvider.resolveChapterUrls(bookUuid, chapters),
            expandedPreloadWindow = expandedPreload,
            conservativePreload = conservativePreload,
        )
    }

    private fun sendCommandOrQueue(command: ReaderInboundCommand) {
        when (val current = _phase.value) {
            is WebEnginePhase.Ready -> transport?.sendCommand(command)
            is WebEnginePhase.LoadingDocument -> _phase.value = current.copy(
                queuedCommands = upsertCommand(current.queuedCommands, command),
            )
            is WebEnginePhase.AwaitingLoad -> _phase.value = current.copy(
                queuedCommands = upsertCommand(current.queuedCommands, command),
            )
            is WebEnginePhase.Detached -> _phase.value = current.copy(
                queuedCommands = upsertCommand(current.queuedCommands, command),
            )
        }
    }

    private fun upsertCommand(
        existing: List<ReaderInboundCommand>,
        command: ReaderInboundCommand,
    ): List<ReaderInboundCommand> {
        val next = existing.filterNotTo(ArrayList(existing.size + 1)) { it::class == command::class }
        next.add(command)
        return next
    }

    private fun retainStyleCommands(existing: List<ReaderInboundCommand>): List<ReaderInboundCommand> =
        existing.filterNot {
            it is ReaderInboundCommand.Navigate ||
                it is ReaderInboundCommand.ReloadChapter ||
                it is ReaderInboundCommand.TurnPage ||
                it is ReaderInboundCommand.SeekInChapter ||
                it is ReaderInboundCommand.ClearSelection
        }

    private fun clearPendingDispatches() {
        when (val current = _phase.value) {
            is WebEnginePhase.Detached -> _phase.value = current.copy(pendingDispatch = null)
            is WebEnginePhase.LoadingDocument -> _phase.value = current.copy(
                pendingNavigate = null,
                queuedCommands = retainStyleCommands(current.queuedCommands),
            )
            else -> Unit
        }
    }

    private fun commandTopologicalOrder(command: ReaderInboundCommand): Int = when (command) {
        is ReaderInboundCommand.ResetStage -> 0
        is ReaderInboundCommand.ConfigureBook -> 1
        is ReaderInboundCommand.ApplyCustomCss,
        is ReaderInboundCommand.ApplyPalette,
        is ReaderInboundCommand.ApplyTypography,
        is ReaderInboundCommand.SetPageMode,
        is ReaderInboundCommand.UpdateGestures,
        is ReaderInboundCommand.SetBookBoundaries,
        is ReaderInboundCommand.SetSearchHighlights,
        is ReaderInboundCommand.SetTtsHighlight,
        is ReaderInboundCommand.SetAutoScroll,
        is ReaderInboundCommand.ReloadChapter -> 2
        is ReaderInboundCommand.Navigate -> 3
        is ReaderInboundCommand.TurnPage,
        is ReaderInboundCommand.SeekInChapter,
        is ReaderInboundCommand.ClearSelection -> 4
    }

    private fun dispatchNavigationAck(requestId: Long, chapterIndex: Int, success: Boolean, error: String?) {
        hostBridge?.state?.onNavigationAck?.invoke(requestId, chapterIndex, success, error)
    }

    companion object {
        private const val TAG = "WebEngineController"
    }
}
// endregion
