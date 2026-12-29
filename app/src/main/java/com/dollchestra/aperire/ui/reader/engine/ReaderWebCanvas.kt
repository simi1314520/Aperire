package com.dollchestra.aperire.ui.reader.engine

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import com.dollchestra.aperire.data.diagnostics.AppLog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dollchestra.aperire.LocalStartupSplashCleared
import com.dollchestra.aperire.data.AppDataRegistry
import com.dollchestra.aperire.data.storage.ReaderResourceStorage
import com.dollchestra.aperire.domain.reader.ChapterTurnMode
import com.dollchestra.aperire.domain.reader.PageMode
import com.dollchestra.aperire.domain.reader.READER_VIRTUAL_ORIGIN
import com.dollchestra.aperire.domain.reader.ReaderSeekMath
import com.dollchestra.aperire.ui.designsystem.theme.AperireHaptics
import com.dollchestra.aperire.ui.designsystem.theme.LocalPowerSaveMode
import com.dollchestra.aperire.ui.reader.LocalReadingColors
import com.dollchestra.aperire.ui.reader.ReaderAutoTurnEffect
import com.dollchestra.aperire.ui.reader.ReaderAutoScrollHighRefreshEffect
import com.dollchestra.aperire.ui.reader.ReaderFrameRateEffect
import com.dollchestra.aperire.ui.reader.ReaderFrameRateMode
import com.dollchestra.aperire.ui.reader.ReaderNavigationPhase
import com.dollchestra.aperire.ui.reader.ReaderVolumeKeyEffect
import kotlinx.coroutines.delay

private const val CHROME_EXIT_SNAPSHOT_SETTLE_MS = 380L
private const val LOCAL_INITIAL_PAINT_TIMEOUT_MS = 6_000L

private class AcquiredWebViewHolder(var value: AcquiredReaderWebView? = null)

private class AppliedWebBackground(var value: Int = Int.MIN_VALUE)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReaderWebCanvas(
    state: ReaderCanvasState,
    dampedPullController: DampedPullController,
    modifier: Modifier = Modifier,
    isCoverOverlayActive: Boolean = state.uiState.isCurrentChapterCover,
    onEngineReady: () -> Unit = {},
) {
    val book = state.uiState.book ?: return
    val chapters = state.uiState.chapters
    val targetIndex = (state.uiState.navigationPhase as? ReaderNavigationPhase.Seeking)?.targetChapterIndex
        ?: state.uiState.currentChapterIndex
    val chapter = chapters.getOrNull(targetIndex)
        ?: chapters.getOrNull(state.uiState.currentChapterIndex)
        ?: return
    val settings = state.settings
    val initialCharOffset = state.uiState.initialCharOffset
    val initialChapterProgress = state.uiState.initialChapterProgress
    val targetImagePath = state.uiState.targetImagePath
    val targetAnchor = state.uiState.targetAnchor
    val navigationPhase = state.uiState.navigationPhase
    val seekRequestId = state.uiState.seekRequestId
    val showControls = state.showControls
    val isCover = state.uiState.isCurrentChapterCover
    val warmupChapter = if (isCover && seekRequestId == 0L) {
        chapters.getOrNull(ReaderSeekMath.resolveMinChapterIndex(chapters)) ?: chapter
    } else {
        chapter
    }
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val haptics = AperireHaptics.current
    val readingColors = LocalReadingColors.current
    val isPowerSaveMode = LocalPowerSaveMode.current
    val latestPowerSaveMode by rememberUpdatedState(isPowerSaveMode)
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    val coroutineScope = rememberCoroutineScope()

    val bgHex = remember(readingColors.background) { readingColors.background.toRgbHex() }
    val fgHex = remember(readingColors.onBackground) { readingColors.onBackground.toRgbHex() }
    // 阅读态 WebView 原生背景使用不透明纸色：透明背景会让 Chromium 走透明合成，
    // 逐帧滚动时旧图块不清屏、新字叠在旧字上（重影）。封面叠加态仍保持透明。
    val paperColorArgb = remember(readingColors.background) {
        readingColors.background.copy(alpha = 1f).toArgb()
    }
    val latestPaperColorArgb by rememberUpdatedState(paperColorArgb)
    val bookVirtualBase = remember(book.bookUuid) { BookAssetProvider.getVirtualDomain(book.bookUuid) }

    val latestStateRef = rememberUpdatedState(state)
    val latestContextRef = rememberUpdatedState(context)
    val latestHapticsRef = rememberUpdatedState(haptics)
    val latestDensityRef = rememberUpdatedState(density)

    // 控制栏与 In-Window 设置/导航 Sheet 具备 200~320ms 退场动画，退场净空前禁止 GPU PixelCopy 截屏。
    var isChromeExitSettled by remember { mutableStateOf(!showControls) }
    LaunchedEffect(showControls) {
        if (showControls) {
            isChromeExitSettled = false
        } else if (!isChromeExitSettled) {
            delay(CHROME_EXIT_SNAPSHOT_SETTLE_MS)
            isChromeExitSettled = true
        }
    }
    val isStartupSplashCleared = LocalStartupSplashCleared.current
    var isSplashSurfaceSettled by remember { mutableStateOf(isStartupSplashCleared) }
    LaunchedEffect(isStartupSplashCleared) {
        if (!isStartupSplashCleared) {
            isSplashSurfaceSettled = false
        } else if (!isSplashSurfaceSettled) {
            // splashScreenViewProvider.remove() 在当帧主线程执行，需等待 2 帧 VSync 确保 Window Surface 提交无开屏层画面。
            withFrameNanos { }
            withFrameNanos { }
            isSplashSurfaceSettled = true
        }
    }
    val isPullOverlayActive = dampedPullController.isVisible || dampedPullController.isOverlayRendered
    val isWindowClearForSnapshot = isSplashSurfaceSettled &&
        isChromeExitSettled &&
        !showControls &&
        !isCoverOverlayActive &&
        !isPullOverlayActive
    val latestWindowClearRef = rememberUpdatedState(isWindowClearForSnapshot)

    var webViewRecreateEpoch by remember { mutableIntStateOf(0) }
    var renderProcessCrashed by remember(webViewRecreateEpoch) { mutableStateOf(false) }

    val resolvedLayout = remember(book.primaryWritingMode, book.pageProgressionDirection, settings.writingMode) {
        book.resolveWritingLayout(settings.writingMode)
    }
    val latestResolvedLayout by rememberUpdatedState(resolvedLayout)

    val sessionKey = book.bookUuid.ifBlank { book.id.toString() }
    val activeWebViewHolder = remember(sessionKey) { AcquiredWebViewHolder() }
    var activeWebView by remember(sessionKey) { mutableStateOf<ReaderWebView?>(null) }
    lateinit var pageTurnController: NativePageTurnController

    val controller = remember(sessionKey) {
        WebEngineController().apply {
            seedSettingsSnapshot(
                settings = settings,
                bgHex = bgHex,
                fgHex = fgHex,
                isDark = readingColors.isDark,
                resolvedLayout = resolvedLayout,
                virtualOrigin = READER_VIRTUAL_ORIGIN,
            )
            bindHost(
                object : WebHostBridge {
                    override val state: ReaderCanvasState get() = latestStateRef.value
                    override val virtualOrigin: String get() = READER_VIRTUAL_ORIGIN
                    override fun resolveCustomCss(): String =
                        ReaderResourceStorage.readCustomCss(latestContextRef.value)

                    override fun onHaptic(type: String) {
                        val currentSettings = latestStateRef.value.settings
                        if (type == "turn") {
                            if (currentSettings.hapticFeedback) {
                                latestHapticsRef.value.tick()
                            }
                        } else if (currentSettings.boundaryHapticFeedback) {
                            latestHapticsRef.value.longPress()
                        }
                    }

                    override fun onPageTurnRequest(forward: Boolean, tapFractionX: Float, tapFractionY: Float) {
                        pageTurnController.requestProgrammaticTurn(
                            forward = forward,
                            tapFractionY = tapFractionY,
                        )
                    }

                    override fun onPageVisualSettled(chapterIndex: Int, currentPage: Int, totalPages: Int) {
                        pageTurnController.onPageVisualSettled(chapterIndex, currentPage, totalPages)
                    }
                }
            )
        }
    }

    pageTurnController = remember(sessionKey, controller) {
        NativePageTurnController(
            scope = coroutineScope,
            host = object : NativePageTurnHost {
                override val currentAnimation get() = latestStateRef.value.settings.pageTurnAnimation
                override val isPagedMode get() = latestStateRef.value.settings.pageMode == PageMode.Paged
                override val isPowerSaveMode get() = latestPowerSaveMode
                override val isRtlProgression get() = latestResolvedLayout.isRtl
                override val isCaptureAllowed: Boolean
                    get() = latestWindowClearRef.value &&
                        !controller.isSelectionActive &&
                        controller.currentPhase is WebEnginePhase.Ready &&
                        controller.paintedBookUuid.value == latestStateRef.value.uiState.book?.bookUuid
                override val isAtFirstPageInChapter: Boolean
                    get() = activeWebViewHolder.value?.webView?.isAtFirstPageInChapter ?: true
                override val isAtLastPageInChapter: Boolean
                    get() = activeWebViewHolder.value?.webView?.isAtLastPageInChapter ?: true
                override val density: Float get() = latestDensityRef.value
                override val webView: ReaderWebView? get() = activeWebViewHolder.value?.webView

                override fun turnWebPage(forward: Boolean, instant: Boolean, silent: Boolean) {
                    controller.turnPage(forward = forward, instant = instant, silent = silent)
                }

                override fun performTurnHaptic() {
                    if (latestStateRef.value.settings.hapticFeedback) {
                        latestHapticsRef.value.tick()
                    }
                }
            }
        )
    }

    DisposableEffect(pageTurnController) {
        onDispose { pageTurnController.dispose() }
    }

    DisposableEffect(lifecycleOwner, activeWebViewHolder) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isLifecycleStarted = true
                    activeWebViewHolder.value?.webView?.let(ReaderEngineWarmup::wakeWebViewForActiveUse)
                }
                Lifecycle.Event.ON_STOP -> {
                    isLifecycleStarted = false
                    activeWebViewHolder.value?.webView?.let(ReaderEngineWarmup::suspendWebViewForBackground)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(controller) {
        latestStateRef.value.onBindController?.invoke(controller)
    }

    val onlineChapterLoader = remember(context) {
        AppDataRegistry.onlineChapterAssetLoader(context)
    }
    val assetProvider = remember(sessionKey, book.fileUri) {
        BookAssetProvider(
            context = context,
            book = book,
            chaptersProvider = { latestStateRef.value.uiState.chapters },
            chineseConversionProvider = { latestStateRef.value.settings.chineseConversion },
            onlineChapterLoader = onlineChapterLoader,
            isEphemeralOnline = state.uiState.isEphemeralOnline,
        )
    }
    LaunchedEffect(assetProvider, book.id, state.uiState.isEphemeralOnline) {
        if (!state.uiState.isEphemeralOnline && book.id > 0L) {
            assetProvider.promoteToPersistedBook(book.id)
        }
    }
    DisposableEffect(assetProvider) {
        onDispose { assetProvider.close() }
    }

    SideEffect {
        controller.dispatchSettings(
            settings = settings,
            bgHex = bgHex,
            fgHex = fgHex,
            isDark = readingColors.isDark,
            resolvedLayout = resolvedLayout,
            virtualOrigin = READER_VIRTUAL_ORIGIN,
        )
    }

    var lastDispatchedSeekId by remember(controller) { mutableLongStateOf(0L) }
    val enginePhase by controller.phase.collectAsState()
    val paintedBookUuid by controller.paintedBookUuid.collectAsState()
    val isSelectionActive by controller.selectionActive.collectAsState()
    val visualStyleSignature by controller.visualStyleSignature.collectAsState()
    val isBookPainted = paintedBookUuid == book.bookUuid
    val isOnlineStreamingBook = !book.hasLocalSource && book.isOnlineStreamable
    val latestOnEngineReady by rememberUpdatedState(onEngineReady)
    LaunchedEffect(isBookPainted) {
        if (isBookPainted) latestOnEngineReady()
    }
    LaunchedEffect(webViewRecreateEpoch, book.bookUuid, isBookPainted, isCover, isOnlineStreamingBook) {
        val needsLocalPaintWatchdog = !isBookPainted && !isCover && !isOnlineStreamingBook
        if (!needsLocalPaintWatchdog || webViewRecreateEpoch > 0) return@LaunchedEffect
        delay(LOCAL_INITIAL_PAINT_TIMEOUT_MS)
        if (!renderProcessCrashed && controller.paintedBookUuid.value != book.bookUuid) {
            AppLog.w(
                "ReaderWebCanvas",
                "Local book initial paint timed out after ${LOCAL_INITIAL_PAINT_TIMEOUT_MS}ms; recreating WebView",
            )
            renderProcessCrashed = true
            controller.bridgeHandler.deactivate()
            controller.recoverFromFailure(forceReload = true)
            webViewRecreateEpoch++
        }
    }

    val canPullPrevBook = settings.pullToSwitchBook && state.prevBook != null
    val canPullNextBook = settings.pullToSwitchBook && state.nextBook != null
    LaunchedEffect(controller, canPullPrevBook, canPullNextBook) {
        controller.setBookBoundaries(
            canPullPrevBook = canPullPrevBook,
            canPullNextBook = canPullNextBook,
        )
    }

    val searchHighlightQuery = state.searchState.query.trim()
    val activeSearchMatch = state.searchState.activeMatch
    LaunchedEffect(controller, searchHighlightQuery, activeSearchMatch) {
        controller.setSearchHighlights(
            query = searchHighlightQuery,
            activeChapterIndex = activeSearchMatch?.chapterIndex ?: -1,
            activeBlockIndex = activeSearchMatch?.blockIndex ?: -1,
            activeOccurrenceInBlock = activeSearchMatch?.occurrenceIndexInBlock ?: 0,
            activeOccurrenceInChapter = activeSearchMatch?.occurrenceIndexInChapter ?: -1,
        )
    }

    val ttsHighlight = state.ttsHighlight
    val ttsAutoFollow = state.ttsAutoFollow
    var hasDispatchedTtsHighlight by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller, ttsHighlight, ttsAutoFollow, isLifecycleStarted) {
        if (!isLifecycleStarted) return@LaunchedEffect
        if (ttsHighlight != null) {
            hasDispatchedTtsHighlight = true
            controller.setTtsHighlight(
                chapterIndex = ttsHighlight.chapterIndex,
                blockIndex = ttsHighlight.blockIndex,
                startOffset = ttsHighlight.startOffset,
                endOffset = ttsHighlight.endOffset,
                autoScroll = ttsAutoFollow,
            )
        } else if (hasDispatchedTtsHighlight) {
            hasDispatchedTtsHighlight = false
            controller.setTtsHighlight(-1, -1, 0, 0, false)
        }
    }

    LaunchedEffect(pageTurnController, visualStyleSignature) {
        pageTurnController.updateStyleSignature(visualStyleSignature)
    }

    val isNativePagedActive = settings.pageMode == PageMode.Paged &&
        !isPowerSaveMode &&
        settings.pageTurnAnimation.usesNativeSnapshot
    val isCaptureObstructed = !isWindowClearForSnapshot || isSelectionActive
    LaunchedEffect(pageTurnController, isNativePagedActive, isCaptureObstructed, isBookPainted) {
        if (!isNativePagedActive) {
            pageTurnController.cancelAndClear()
            pageTurnController.clearSnapshots()
        } else if (isCaptureObstructed) {
            pageTurnController.cancelAndClear()
        }
        pageTurnController.onChromeOrCoverChanged(isNativePagedActive && !isCaptureObstructed && isBookPainted)
    }

    LaunchedEffect(seekRequestId) {
        if (seekRequestId > 0L && seekRequestId != lastDispatchedSeekId) {
            pageTurnController.cancelAndClear()
            lastDispatchedSeekId = seekRequestId
            val seekingPhase = navigationPhase as? ReaderNavigationPhase.Seeking
            if (seekingPhase?.isResync == true) {
                controller.recoverFromFailure(seekingPhase.confirmedChapterIndex)
            }
            val conservativePreload = !book.hasLocalSource && book.isOnlineStreamable
            controller.performSeek(
                bookUuid = book.bookUuid,
                chapter = chapter,
                chapters = chapters,
                seekRequestId = seekRequestId,
                initialProgress = initialChapterProgress,
                initialCharOffset = initialCharOffset,
                targetImagePath = targetImagePath,
                targetAnchor = targetAnchor,
                conservativePreload = conservativePreload,
            )
        }
    }

    ReaderVolumeKeyEffect(
        enabled = settings.volumeKeyTurn && !showControls && !isCover,
        reverse = settings.reverseVolumeKeys,
        onTurnPage = { forward -> pageTurnController.requestProgrammaticTurn(forward = forward) },
    )

    ReaderAutoTurnEffect(
        enabled = settings.autoTurnEnabled,
        intervalSeconds = settings.autoTurnIntervalSeconds,
        paused = showControls || isCover || state.isTtsPlaying || enginePhase !is WebEnginePhase.Ready || isSelectionActive,
        onTurnPage = { pageTurnController.requestProgrammaticTurn(forward = true) },
    )

    val autoScrollActive = settings.autoScrollEnabled &&
        settings.pageMode == PageMode.Scroll &&
        !showControls && !isCover && !state.isTtsPlaying &&
        enginePhase is WebEnginePhase.Ready && !isSelectionActive
    val latestAutoScrollActiveRef = rememberUpdatedState(autoScrollActive)

    // 自动滚动期间只预取下一章，避免邻章窗口与逐帧渲染抢资源；暂停/关闭后恢复完整窗口预取。
    LaunchedEffect(assetProvider, warmupChapter.index, isBookPainted, autoScrollActive) {
        if (!isBookPainted) return@LaunchedEffect
        if (autoScrollActive) {
            assetProvider.preloadNextChapterAsync(scope = this, centerChapterIndex = warmupChapter.index)
        } else {
            assetProvider.preloadWindowAsync(scope = this, centerChapterIndex = warmupChapter.index)
        }
    }

    LaunchedEffect(assetProvider) {
        assetProvider.harvestBookIllustrationsAsync(
            scope = this,
            initialCenterChapterIndex = warmupChapter.index,
            isSuspended = { latestAutoScrollActiveRef.value },
            onHarvestComplete = { latestStateRef.value.onChaptersHarvested?.invoke(it) },
        )
    }

    LaunchedEffect(controller, autoScrollActive, settings.autoScrollSpeedLinesPerMinute) {
        controller.setAutoScroll(
            enabled = autoScrollActive,
            speedLinesPerMinute = settings.autoScrollSpeedLinesPerMinute
        )
    }

    var acquiredFromPool by remember(webViewRecreateEpoch, controller) { mutableStateOf(false) }
    val appliedWebBackground = remember(sessionKey, controller, webViewRecreateEpoch) { AppliedWebBackground() }
    // 仅在目标颜色变化时下发，避免进度更新引发的重组反复 setBackgroundColor 触发整页重绘。
    val applyWebBackground: (ReaderWebView) -> Unit = { webView ->
        val desiredColor = if (latestStateRef.value.uiState.isCurrentChapterCover) {
            AndroidColor.TRANSPARENT
        } else {
            latestPaperColorArgb
        }
        if (appliedWebBackground.value != desiredColor) {
            webView.setBackgroundColor(desiredColor)
            appliedWebBackground.value = desiredColor
        }
    }
    val developerSettings by remember(context) {
        AppDataRegistry.developerSettingsStore(context).settingsState
    }.collectAsState()
    val isScrollMode = settings.pageMode == PageMode.Scroll
    val isPageTurnAnimating = pageTurnController.activeTransition != null
    val autoScrollFrameRateActive = autoScrollActive && !isPowerSaveMode
    val autoScrollContentVelocityPxPerSec = remember(
        autoScrollFrameRateActive,
        settings.autoScrollSpeedLinesPerMinute,
        settings.fontSizeSp,
        settings.lineHeightMultiplier,
        density,
    ) {
        if (!autoScrollFrameRateActive) {
            0f
        } else {
            val lineHeightCssPx = settings.fontSizeSp * settings.lineHeightMultiplier
            val cssPxPerSecond = (settings.autoScrollSpeedLinesPerMinute * lineHeightCssPx) / 60f
            (cssPxPerSecond * density).coerceAtLeast(0f)
        }
    }
    ReaderAutoScrollHighRefreshEffect(
        active = autoScrollFrameRateActive,
        webView = activeWebView,
        contentVelocityPxPerSec = autoScrollContentVelocityPxPerSec,
    )
    val readerFrameRateMode = when {
        // 自动滚动期间向系统请求高刷新率档位，让 rAF 时间线与屏幕 vsync 对齐、单帧步长更小。
        autoScrollFrameRateActive -> ReaderFrameRateMode.High
        isScrollMode -> ReaderFrameRateMode.Default
        isPageTurnAnimating || isPullOverlayActive || showControls || isCoverOverlayActive ->
            if (isPowerSaveMode) ReaderFrameRateMode.Normal else ReaderFrameRateMode.High
        else -> ReaderFrameRateMode.Low
    }
    ReaderFrameRateEffect(mode = readerFrameRateMode)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                latestStateRef.value.onCanvasBoundsChanged?.invoke(coordinates.boundsInRoot())
            }
    ) {
        key(webViewRecreateEpoch, controller) {
            AndroidView(
                factory = { ctx ->
                    val acquired = ReaderEngineWarmup.acquireWebView(ctx, controller.bridgeHandler)
                    activeWebViewHolder.value = acquired
                    activeWebView = acquired.webView
                    acquiredFromPool = acquired.acquiredFromPool
                    acquired.webView.apply {
                        applyWebBackground(this)
                        onNativePageTurnDown = pageTurnController::onTouchDown
                        onNativePageTurnDragStart = pageTurnController::beginDrag
                        onNativePageTurnDragMove = pageTurnController::updateDrag
                        onNativePageTurnDragEnd = pageTurnController::endDrag
                        onOverscrollPullDelta = { rawDeltaPx, dir, thresholdPx ->
                            val currentState = latestStateRef.value
                            val bookTarget = resolveOverscrollBookTarget(
                                state = currentState,
                                isNext = dir.isNextChapter(latestResolvedLayout.isRtl),
                            )
                            val effectiveThresholdPx = if (bookTarget != null) {
                                thresholdPx * BOOK_SWITCH_PULL_THRESHOLD_MULTIPLIER
                            } else {
                                thresholdPx
                            }
                            val step = dampedPullController.onPullDelta(
                                rawDeltaPx = rawDeltaPx,
                                pullDirection = dir,
                                thresholdPx = effectiveThresholdPx,
                                onBoundaryHaptic = {
                                    if (currentState.settings.boundaryHapticFeedback) {
                                        latestHapticsRef.value.threshold()
                                    }
                                },
                                bookTarget = bookTarget,
                            )
                            if (!step.isActive) notifyOverscrollExited()
                            step.deltaDampedOffsetPx
                        }
                        onOverscrollRelease = {
                            dampedPullController.onRelease(
                                isRtl = latestResolvedLayout.isRtl,
                                onTurnHaptic = {
                                    if (latestStateRef.value.settings.hapticFeedback) {
                                        latestHapticsRef.value.tick()
                                    }
                                },
                                onPrevChapter = latestStateRef.value.onPrevChapter,
                                onNextChapter = latestStateRef.value.onNextChapter,
                                onPrevBook = latestStateRef.value.onPrevBook,
                                onNextBook = latestStateRef.value.onNextBook,
                            )
                        }
                        onOverscrollReset = { dampedPullController.reset() }

                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                val msg = consoleMessage?.message()
                                val line = consoleMessage?.lineNumber()
                                val src = consoleMessage?.sourceId()
                                val text = "$msg -- line $line [$src]"
                                when (consoleMessage?.messageLevel()) {
                                    ConsoleMessage.MessageLevel.ERROR -> AppLog.e("ReaderConsole", text)
                                    ConsoleMessage.MessageLevel.WARNING -> AppLog.w("ReaderConsole", text)
                                    else -> AppLog.d("ReaderConsole", text)
                                }
                                return true
                            }
                        }

                        webViewClient = BookWebViewClient(
                            bookVirtualBase = bookVirtualBase,
                            chaptersProvider = { latestStateRef.value.uiState.chapters },
                            assetProvider = assetProvider,
                            onSelectChapter = { latestStateRef.value.onSelectChapter?.invoke(it) },
                            onSelectChapterWithAnchor = { index, anchor ->
                                val handler = latestStateRef.value.onSelectChapterWithAnchor
                                if (handler != null) {
                                    handler.invoke(index, anchor)
                                } else {
                                    latestStateRef.value.onSelectChapter?.invoke(index)
                                }
                            },
                            onPageFinished = { view, url ->
                                if (url != null && url.startsWith(READER_VIRTUAL_ORIGIN, ignoreCase = true)) {
                                    (view as? ReaderWebView)?.syncTouchSlopToWeb()
                                }
                                controller.onPageFinished(url, READER_VIRTUAL_ORIGIN)
                            },
                            onMainFrameError = controller::onMainFrameError,
                            onRenderProcessCrashed = {
                                renderProcessCrashed = true
                                controller.bridgeHandler.deactivate()
                                controller.recoverFromFailure(forceReload = true)
                                webViewRecreateEpoch++
                            },
                        )

                        controller.attachWebView(
                            view = this,
                            isPageFinished = acquired.isPageFinished,
                            isInitReady = acquired.isInitReady,
                            isShellLoading = acquired.isShellLoading,
                            warmedStyleSnapshot = acquired.warmedStyleSnapshot,
                        )
                        if (acquired.isPageFinished && acquired.isInitReady) {
                            syncTouchSlopToWeb()
                        }
                        // 首帧同步直推首章指令，省去等下一帧 LaunchedEffect 的 1~2 帧延迟。
                        dispatchInitialChapter(
                            controller = controller,
                            state = latestStateRef.value,
                            onExplicitSeekDispatched = { lastDispatchedSeekId = it },
                        )
                    }
                },
                update = { webView ->
                    applyWebBackground(webView)
                    webView.isScrollMode = isScrollMode
                    webView.isVerticalWriting = resolvedLayout.isVertical
                    webView.isRtlProgression = resolvedLayout.isRtl
                    webView.useNativePageTurn = !isScrollMode &&
                        !isPowerSaveMode &&
                        settings.pageTurnAnimation.usesNativeSnapshot
                    webView.pullThresholdDp = settings.dampedPullSensitivity.thresholdDp
                    val isDampedChapterPull = isScrollMode || settings.chapterTurnMode == ChapterTurnMode.DampedPull
                    val hasPrevChapter = warmupChapter.index > 0
                    val hasNextChapter = chapters.isEmpty() || warmupChapter.index < chapters.size - 1
                    webView.canPullPrev = (isDampedChapterPull && hasPrevChapter) || (!hasPrevChapter && canPullPrevBook)
                    webView.canPullNext = (isDampedChapterPull && hasNextChapter) || (!hasNextChapter && canPullNextBook)
                },
                onRelease = { webView ->
                    pageTurnController.cancelAndClear()
                    val shellReadyNow = controller.isReady
                    val paintedBeforeRelease = controller.paintedBookUuid.value != null
                    val wasCoverOnlySession = latestStateRef.value.uiState.isCurrentChapterCover
                    val healthyForPool = shellReadyNow && (paintedBeforeRelease || wasCoverOnlySession)
                    val appliedStyleSnapshot = controller.exportAppliedStyleSnapshot()
                    controller.bridgeHandler.deactivate()
                    controller.detachWebView()
                    val acquired = activeWebViewHolder.value
                    if (acquired != null && acquired.webView === webView) {
                        activeWebViewHolder.value = null
                        activeWebView = null
                        ReaderEngineWarmup.releaseWebView(
                            acquired = acquired,
                            crashed = renderProcessCrashed || !healthyForPool,
                            shellReadyNow = shellReadyNow,
                            appliedStyleSnapshot = appliedStyleSnapshot,
                        )
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        NativePageTurnOverlay(
            transition = pageTurnController.activeTransition,
            paperColor = readingColors.background,
            isDark = readingColors.isDark,
            modifier = Modifier.fillMaxSize(),
        )

        // 就绪即刻撤幕零延迟直出，不再叠放 120ms 淡出幕布遮挡已绘制正文。
        if (!isBookPainted && !isCover) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(readingColors.background)
            )
        }

        if (developerSettings.readerDebugHudEnabled) {
            ReaderDebugHudOverlay(
                enginePhase = enginePhase,
                chapterIndex = state.uiState.currentChapterIndex,
                totalChapters = chapters.size,
                charOffset = state.uiState.currentCharOffset,
                chapterProgress = state.uiState.currentChapterProgress,
                pageMode = settings.pageMode,
                isVertical = resolvedLayout.isVertical,
                isRtl = resolvedLayout.isRtl,
                acquiredFromPool = acquiredFromPool,
                poolDisabled = developerSettings.disableWebViewPrewarm,
                expandedPreload = developerSettings.expandedChapterPreload,
                renderCrashCount = ReaderEngineWarmup.diagnosticSnapshot().renderProcessCrashCount,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

private fun dispatchInitialChapter(
    controller: WebEngineController,
    state: ReaderCanvasState,
    onExplicitSeekDispatched: (Long) -> Unit,
) {
    val currentBook = state.uiState.book ?: return
    val currentChapters = state.uiState.chapters
    if (currentChapters.isEmpty()) return

    val currentSeekId = state.uiState.seekRequestId
    val isExplicitSeek = currentSeekId > 0L
    val isWarmupOnCover = state.uiState.isCurrentChapterCover && !isExplicitSeek
    val activeIdx = (state.uiState.navigationPhase as? ReaderNavigationPhase.Seeking)?.targetChapterIndex
        ?: state.uiState.currentChapterIndex
    val resolvedChapter = if (isWarmupOnCover) {
        currentChapters.getOrNull(ReaderSeekMath.resolveMinChapterIndex(currentChapters))
            ?: currentChapters.getOrNull(activeIdx)
    } else {
        currentChapters.getOrNull(activeIdx) ?: currentChapters.getOrNull(state.uiState.currentChapterIndex)
    } ?: return

    val (latestOffset, latestProgress) = if (isWarmupOnCover) {
        0 to 0f
    } else {
        state.onResolveCurrentProgress?.invoke()
            ?: (state.uiState.currentCharOffset to state.uiState.currentChapterProgress)
    }
    val seekingPhase = state.uiState.navigationPhase as? ReaderNavigationPhase.Seeking
    if (seekingPhase?.isResync == true) {
        controller.recoverFromFailure(seekingPhase.confirmedChapterIndex)
    }
    if (isExplicitSeek) onExplicitSeekDispatched(currentSeekId)
    controller.onChapterChanged(
        bookUuid = currentBook.bookUuid,
        chapter = resolvedChapter,
        chapters = currentChapters,
        seekRequestId = currentSeekId,
        initialProgress = if (isExplicitSeek) state.uiState.initialChapterProgress else latestProgress,
        initialCharOffset = if (isExplicitSeek) state.uiState.initialCharOffset else latestOffset,
        targetImagePath = if (isWarmupOnCover) null else state.uiState.targetImagePath,
        targetAnchor = if (isWarmupOnCover) null else state.uiState.targetAnchor,
        conservativePreload = !currentBook.hasLocalSource && currentBook.isOnlineStreamable,
    )
}

private fun resolveOverscrollBookTarget(
    state: ReaderCanvasState,
    isNext: Boolean,
): DampedPullBookTarget? {
    if (!state.settings.pullToSwitchBook) return null
    val currentChapterIndex = state.uiState.currentChapterIndex
    val totalChapters = state.uiState.chapters.size
    return when {
        !isNext && currentChapterIndex == 0 -> state.prevBook?.toDampedPullTarget(isNext = false)
        isNext && totalChapters > 0 && currentChapterIndex >= totalChapters - 1 ->
            state.nextBook?.toDampedPullTarget(isNext = true)
        else -> null
    }
}

@Composable
private fun ReaderDebugHudOverlay(
    enginePhase: WebEnginePhase,
    chapterIndex: Int,
    totalChapters: Int,
    charOffset: Int,
    chapterProgress: Float,
    pageMode: PageMode,
    isVertical: Boolean,
    isRtl: Boolean,
    acquiredFromPool: Boolean,
    poolDisabled: Boolean,
    expandedPreload: Boolean,
    renderCrashCount: Int,
    modifier: Modifier = Modifier,
) {
    val phaseLabel = when (enginePhase) {
        is WebEnginePhase.Ready -> "READY"
        is WebEnginePhase.LoadingDocument -> "LOADING"
        is WebEnginePhase.AwaitingLoad -> "AWAIT"
        is WebEnginePhase.Detached -> "DETACHED"
    }
    val modeLabel = if (pageMode == PageMode.Scroll) "Scroll" else "Paged"
    val dirLabel = when {
        isVertical -> "V-RTL"
        isRtl -> "H-RTL"
        else -> "H-LTR"
    }
    val poolLabel = when {
        poolDisabled -> "off"
        acquiredFromPool -> "hit"
        else -> "cold"
    }
    val preloadLabel = if (expandedPreload) "wide" else "std"
    val percent = (chapterProgress * 100f).toInt().coerceIn(0, 100)
    val line1 = "$phaseLabel · ch ${chapterIndex + 1}/$totalChapters · char $charOffset ($percent%)"
    val line2 = buildString {
        append("$modeLabel $dirLabel · pool:$poolLabel · preload:$preloadLabel")
        if (renderCrashCount > 0) append(" · crash:$renderCrashCount")
    }

    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.78f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = line1,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            lineHeight = 13.sp,
        )
        Text(
            text = line2,
            color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.88f),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            lineHeight = 13.sp,
        )
    }
}
