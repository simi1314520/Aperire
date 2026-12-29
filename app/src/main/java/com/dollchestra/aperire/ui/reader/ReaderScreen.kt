package com.dollchestra.aperire.ui.reader

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dollchestra.aperire.R
import com.dollchestra.aperire.domain.book.Book
import com.dollchestra.aperire.domain.book.Bookmark
import com.dollchestra.aperire.domain.book.CoverSearchSource
import com.dollchestra.aperire.domain.book.ReadingProgress
import com.dollchestra.aperire.domain.book.RemoteCoverCandidate
import com.dollchestra.aperire.domain.book.matchesOffset
import com.dollchestra.aperire.domain.reader.BookSearchMatch
import com.dollchestra.aperire.domain.reader.BookSearchState
import com.dollchestra.aperire.domain.reader.ChapterSeekMode
import com.dollchestra.aperire.domain.reader.JumpTrailDisplayMode
import com.dollchestra.aperire.domain.reader.PageMode
import com.dollchestra.aperire.domain.reader.ReaderDockAction
import com.dollchestra.aperire.domain.reader.ReaderOutboundEvent
import com.dollchestra.aperire.domain.reader.ReaderStatusBarMath
import com.dollchestra.aperire.domain.reader.ReadingAnchor
import com.dollchestra.aperire.domain.reader.ReadingJumpHistory
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.domain.reader.ReadingTimerSnapshot
import com.dollchestra.aperire.domain.reader.SelectionAnchorMath
import com.dollchestra.aperire.domain.reader.SideEdgeComponent
import com.dollchestra.aperire.domain.reader.SideEdgeSlot
import com.dollchestra.aperire.domain.reader.StatusBarComponent
import com.dollchestra.aperire.domain.reader.TtsHighlightTarget
import com.dollchestra.aperire.domain.reader.TtsPlaybackState
import com.dollchestra.aperire.domain.system.DarkModePreference
import com.dollchestra.aperire.ui.components.book.BOOK_COVER_VIRTUAL_URL
import com.dollchestra.aperire.ui.components.book.BookImageAnchor
import com.dollchestra.aperire.ui.components.book.BookImagePreview
import com.dollchestra.aperire.ui.components.book.BookImageViewer
import com.dollchestra.aperire.ui.components.labelRes
import com.dollchestra.aperire.ui.designsystem.icons.AperireIcons
import com.dollchestra.aperire.ui.designsystem.kit.PredictiveBackProgressState
import com.dollchestra.aperire.ui.designsystem.kit.ScopedNavigationBackHandler
import com.dollchestra.aperire.ui.designsystem.kit.rememberPredictiveBackProgressState
import com.dollchestra.aperire.ui.designsystem.theme.AperireHaptics
import com.dollchestra.aperire.ui.navigation.findActivity
import com.dollchestra.aperire.ui.reader.chrome.DockActionItem
import com.dollchestra.aperire.ui.reader.chrome.ProcessTextHelper
import com.dollchestra.aperire.ui.reader.chrome.ReaderAutoTurnPanel
import com.dollchestra.aperire.ui.reader.chrome.ReaderBrightnessPanel
import com.dollchestra.aperire.ui.reader.chrome.ReaderDock
import com.dollchestra.aperire.ui.reader.chrome.ReaderDockPanel
import com.dollchestra.aperire.ui.reader.chrome.ReaderJumpTrailOverlay
import com.dollchestra.aperire.ui.reader.chrome.ReaderNavigationSheet
import com.dollchestra.aperire.ui.reader.chrome.ReaderNavigationTab
import com.dollchestra.aperire.ui.reader.chrome.ReaderSearchPanel
import com.dollchestra.aperire.ui.reader.chrome.ReaderSelectionToolbar
import com.dollchestra.aperire.ui.reader.chrome.ReaderSideEdgeRails
import com.dollchestra.aperire.ui.reader.chrome.SideEdgeTokens
import com.dollchestra.aperire.ui.reader.chrome.ReaderStatusBarMetrics
import com.dollchestra.aperire.ui.reader.chrome.ReaderStatusBarOverlay
import com.dollchestra.aperire.ui.reader.chrome.ReaderTopBar
import com.dollchestra.aperire.ui.reader.chrome.ReaderTtsMiniBar
import com.dollchestra.aperire.ui.reader.chrome.ReaderTtsPanel
import com.dollchestra.aperire.ui.reader.engine.ReaderCanvas
import com.dollchestra.aperire.ui.reader.engine.ReaderCanvasState
import com.dollchestra.aperire.ui.reader.engine.ReaderEngineHandle
import com.dollchestra.aperire.ui.reader.settings.ReaderSettingsSheet
import com.dollchestra.aperire.ui.reader.settings.rememberReaderSettingsSheetState
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private val SCROLL_EDGE_FADE_SIZE = 28.dp
private val DEFAULT_SELECTION_TOOLBAR_WIDTH = 180.dp
private val DEFAULT_SELECTION_TOOLBAR_HEIGHT = 44.dp
private const val ONLINE_LOADING_DELAY_MS = 250L

// region 1. Entry & Orchestration
@Composable
fun ReaderScreen(
    viewModel: ReaderViewModel,
    isOpeningAsCover: Boolean = false,
    onBack: () -> Unit,
    onNavigateToBookDetail: ((Long) -> Unit)? = null,
    onNavigateToDiscoverWorkDetail: ((extensionId: String, workId: String) -> Unit)? = null,
    onOpenExtensionLogin: ((extensionId: String) -> Unit)? = null,
    onActiveBookChange: (Long) -> Unit = {},
    onNavigateToCustomCss: () -> Unit = {},
    onNavigateToFontSettings: () -> Unit = {},
    coverBackdropAlphaProvider: () -> Float = { 1f },
    coverBlurAlphaProvider: () -> Float = { 1f },
    isCoverFlightActive: Boolean = false,
    isTransitionTargetVisible: Boolean = true,
    isParentTransitioning: Boolean = false,
    onCoverChapterChanged: (Boolean) -> Unit = {},
    appDarkTheme: Boolean? = null,
    onInitialContentReady: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val adjacentBooksState by viewModel.adjacentBooksState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val ttsState by viewModel.ttsState.collectAsState()

    val latestOnActiveBookChange by rememberUpdatedState(onActiveBookChange)
    LaunchedEffect(uiState.book?.id) {
        uiState.book?.id?.takeIf { it > 0L }?.let(latestOnActiveBookChange)
    }

    val isCurrentBookTtsActive = ttsState.isActive && ttsState.bookId == uiState.book?.id
    val activeTtsHighlight = remember(ttsState, uiState.book?.id) {
        ttsState.highlightTargetFor(uiState.book?.id)
    }

    val context = LocalContext.current
    val haptics = AperireHaptics.current

    var previewFollowSystemBrightness by remember(settings.followSystemBrightness) {
        mutableStateOf(settings.followSystemBrightness)
    }
    var previewCustomBrightness by remember(settings.customBrightness, settings.followSystemBrightness) {
        mutableFloatStateOf(
            if (settings.followSystemBrightness) {
                readSystemBrightnessFraction(context) ?: settings.customBrightness
            } else {
                settings.customBrightness
            }
        )
    }

    ReaderBrightnessEffect(followSystem = previewFollowSystemBrightness, brightness = previewCustomBrightness)
    ReaderScreenOrientationEffect(orientation = settings.screenOrientation)
    ReaderKeepScreenOnEffect(keepScreenOn = settings.keepScreenOn)
    val sessionKey = remember(viewModel) { Any() }
    ReaderReadingSessionEffect(
        sessionKey = sessionKey,
        isParentTransitioning = isParentTransitioning,
        onResumeSession = viewModel::resumeReadingSession,
        onPauseSession = viewModel::pauseReadingSession,
        onPruneJumpHistory = viewModel::pruneExpiredJumpHistory,
        onResumeAfterLogin = viewModel::onResumeAfterPotentialLogin,
        onFlushProgress = viewModel::flushProgress
    )

    var chromeMode by rememberSaveable(stateSaver = ReaderChromeModeSaver) {
        mutableStateOf<ReaderChromeMode>(ReaderChromeMode.Immersive)
    }
    var engineController by remember { mutableStateOf<ReaderEngineHandle?>(null) }
    var canvasBoundsInRoot by remember { mutableStateOf(Rect.Zero) }
    var activeGalleryAnchor by remember { mutableStateOf<BookImageAnchor?>(null) }
    var isJumpTrailMenuOpen by remember { mutableStateOf(false) }
    var activeSideEdgeDragSide by remember { mutableStateOf<SideEdgeSlot?>(null) }

    val isControlsVisible = chromeMode is ReaderChromeMode.Controls
    val activeDockPanel = (chromeMode as? ReaderChromeMode.Controls)?.activePanel ?: ReaderDockPanel.Progress
    val isSearchPanelOpen = activeDockPanel == ReaderDockPanel.ActionConfig(ReaderDockAction.Search)
    val isChromeBlockingReading = isControlsVisible || chromeMode is ReaderChromeMode.Modal
    LaunchedEffect(isChromeBlockingReading) {
        viewModel.setReadingChromeBlocking(isChromeBlockingReading)
    }
    val isContentReady = uiState.contentState is BookContentState.Ready
    val isTerminalFailure = uiState.contentState is BookContentState.Empty || uiState.contentState is BookContentState.Error
    val activeSearchHighlights = if (isSearchPanelOpen) {
        viewModel.searchState.collectAsState().value
    } else {
        BookSearchState()
    }

    val resolvedWritingLayout = remember(
        uiState.book?.primaryWritingMode,
        uiState.book?.pageProgressionDirection,
        settings.writingMode
    ) {
        uiState.book?.resolveWritingLayout(settings.writingMode)
    }
    val isVerticalWriting = resolvedWritingLayout?.isVertical == true

    LaunchedEffect(isCurrentBookTtsActive, ttsState.autoFollow, ttsState.chapterIndex, isContentReady) {
        if (isCurrentBookTtsActive && ttsState.autoFollow && isContentReady) {
            val targetChapter = ttsState.chapterIndex
            if (targetChapter in uiState.chapters.indices && targetChapter != uiState.currentChapterIndex) {
                viewModel.switchChapter(
                    chapterIndex = targetChapter,
                    targetCharOffset = ttsState.currentSegment?.blockIndex ?: 0,
                    isJump = false
                )
            }
        }
    }

    LaunchedEffect(isTerminalFailure) {
        if (isTerminalFailure && chromeMode !is ReaderChromeMode.Immersive) {
            chromeMode = ReaderChromeMode.Immersive
        }
    }

    var isControlsPrewarmed by remember { mutableStateOf(false) }
    LaunchedEffect(isParentTransitioning) {
        if (!isParentTransitioning && !isControlsPrewarmed) {
            withFrameNanos { }
            isControlsPrewarmed = true
        }
    }
    val isActionsReady = (isControlsVisible || isControlsPrewarmed) && isContentReady

    val currentOnBack by rememberUpdatedState(onBack)
    val handleBack: () -> Unit = remember { { currentOnBack() } }

    val chromeControlsActions = remember(viewModel) {
        ReaderChromeControlsActions(
            onEnsureTtsCatalogLoaded = viewModel::ensureTtsCatalogLoaded,
            onToggleBookmark = viewModel::toggleBookmarkAtCurrentOffset,
            onCycleThemeMode = viewModel::cycleThemeMode,
            onTogglePageMode = viewModel::togglePageMode,
            onJumpBack = viewModel::jumpBack,
            onToggleBookStyle = viewModel::toggleBookStyle,
            onToggleKeepScreenOn = viewModel::toggleKeepScreenOn,
            onToggleOneHandedMode = viewModel::toggleOneHandedMode,
            onAddOnlineBookToShelf = viewModel::addCurrentOnlineBookToShelf,
            onSeekToGlobalProgress = viewModel::seekToGlobalProgress,
            onSwitchChapter = { index, offset ->
                viewModel.switchChapter(chapterIndex = index, targetCharOffset = offset, isJump = false)
            },
            onUpdateDockActionOrder = viewModel::updateDockActionOrder,
            onSetAutoTurnEnabled = viewModel::setAutoTurnEnabled,
            onUpdateAutoTurnIntervalSeconds = viewModel::updateAutoTurnIntervalSeconds,
            onSetAutoScrollEnabled = viewModel::setAutoScrollEnabled,
            onUpdateAutoScrollSpeedLinesPerMinute = viewModel::updateAutoScrollSpeedLinesPerMinute,
            onToggleTtsPlayPause = viewModel::toggleTtsPlayPause,
            onStopTts = viewModel::stopTts,
            onSkipTtsPreviousSentence = viewModel::skipTtsPreviousSentence,
            onSkipTtsNextSentence = viewModel::skipTtsNextSentence,
            onUpdateTtsSpeechRate = viewModel::updateTtsSpeechRate,
            onSetTtsSleepTimer = viewModel::setTtsSleepTimer,
            onSelectTtsEngine = viewModel::selectTtsEngine,
            onSelectTtsVoice = viewModel::selectTtsVoice,
            onUpdateBrightness = viewModel::updateBrightness,
            onUpdateSearchQuery = viewModel::updateSearchQuery,
            onClearSearch = viewModel::clearSearch,
            onJumpToSearchMatch = viewModel::jumpToSearchMatch
        )
    }

    val modalsActions = remember(viewModel) {
        ReaderModalsActions(
            onSelectChapter = viewModel::switchChapter,
            onSelectBookmark = viewModel::jumpToBookmark,
            onDeleteBookmark = viewModel::deleteBookmark,
            onSelectRelatedBook = viewModel::selectRelatedBook,
            onResolveImageBytes = viewModel::resolveImageBytes,
            onJumpToImageLocation = { chapterIndex, blockIndex, imagePath ->
                viewModel.switchChapter(
                    chapterIndex = chapterIndex,
                    targetCharOffset = blockIndex,
                    targetImagePath = imagePath
                )
            },
            onSearchRemoteCovers = viewModel::searchRemoteCovers,
            onLoadRemotePreviewBytes = viewModel::fetchRemoteCoverPreviewBytes,
            onApplyCoverFromUri = viewModel::applyCoverFromUri,
            onApplyCoverFromBytes = viewModel::applyCoverFromBytes,
            onApplyCoverFromRemoteCandidate = viewModel::applyCoverFromRemoteCandidate,
            onRestoreOriginalCover = viewModel::restoreOriginalCover
        )
    }

    val chromeBackProgressState = rememberPredictiveBackProgressState()
    ScopedNavigationBackHandler(
        progressState = chromeBackProgressState,
        isBackEnabled = chromeMode !is ReaderChromeMode.Immersive || isJumpTrailMenuOpen,
        onBackComplete = {
            if (isJumpTrailMenuOpen) {
                isJumpTrailMenuOpen = false
                return@ScopedNavigationBackHandler
            }
            val shouldClearSelection = chromeMode is ReaderChromeMode.TextSelection
            chromeMode = chromeMode.reduce(ChromeEvent.HandleBack)
            if (shouldClearSelection) {
                engineController?.clearSelection()
            }
        },
    )
    val latestChromeMode by rememberUpdatedState(chromeMode)

    ReadingThemeProvider(settings = settings) {
        val readingColors = LocalReadingColors.current

        val isCoverChapter = when (uiState.contentState) {
            is BookContentState.Empty, is BookContentState.Error -> false
            is BookContentState.Loading -> if (uiState.book != null && uiState.chapters.isNotEmpty()) {
                uiState.isCurrentChapterCover
            } else {
                isOpeningAsCover
            }
            is BookContentState.Ready -> uiState.isCurrentChapterCover
        }

        val latestOnCoverChapterChanged by rememberUpdatedState(onCoverChapterChanged)
        LaunchedEffect(isCoverChapter) { latestOnCoverChapterChanged(isCoverChapter) }

        val latestOnInitialContentReady by rememberUpdatedState(onInitialContentReady)
        LaunchedEffect(isTerminalFailure, isContentReady, isCoverChapter) {
            if (isTerminalFailure || (isContentReady && isCoverChapter)) {
                latestOnInitialContentReady()
            }
        }

        ReaderSystemBarsSyncEffect(
            isParentTransitioning = isParentTransitioning,
            isTransitionTargetVisible = isTransitionTargetVisible,
            isControlsVisible = isControlsVisible,
            isDarkReadingTheme = readingColors.isDark,
            isCoverChapter = isCoverChapter,
            appDarkTheme = appDarkTheme
        )

        val currentChapterTitle = uiState.chapters.getOrNull(uiState.currentChapterIndex)?.title.orEmpty()
        val loginActionForAuthError: ((Boolean) -> (() -> Unit)?) = { isAuthError ->
            val extId = uiState.onlineExtensionId
            if (isAuthError && !extId.isNullOrBlank() && onOpenExtensionLogin != null) {
                { onOpenExtensionLogin(extId) }
            } else {
                null
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            ReaderBackgroundLayer(
                targetColor = readingColors.background,
                isCoverChapter = isCoverChapter,
                coverBackdropAlphaProvider = coverBackdropAlphaProvider
            )

            if (isTerminalFailure) {
                val loadFailedReason = (uiState.contentState as? BookContentState.Error)
                    ?.reason as? BookContentErrorReason.LoadFailed
                ReaderContentFallbackView(
                    contentState = uiState.contentState,
                    onBack = handleBack,
                    onRetry = if (uiState.isOnlineStreaming) viewModel::retryCurrentChapter else null,
                    onLogin = loginActionForAuthError(
                        loadFailedReason?.onlineErrorKind == ReaderOnlineErrorKind.AUTH_REQUIRED
                    ),
                )
            } else {
                val canvasState = remember(
                    uiState.book?.id,
                    uiState.book?.bookUuid,
                    uiState.chapters,
                    uiState.isEphemeralOnline,
                    uiState.chapterLoadStatus,
                    uiState.currentChapterIndex,
                    uiState.seekRequestId,
                    uiState.initialCharOffset,
                    uiState.initialChapterProgress,
                    uiState.targetImagePath,
                    uiState.contentState,
                    settings,
                    isChromeBlockingReading,
                    isCoverChapter,
                    activeSearchHighlights,
                    activeTtsHighlight,
                    ttsState.autoFollow,
                    isCurrentBookTtsActive,
                    ttsState.isPlaying,
                    adjacentBooksState.prevBook,
                    adjacentBooksState.nextBook
                ) {
                    ReaderCanvasState(
                        uiState = uiState,
                        settings = settings,
                        showControls = isChromeBlockingReading,
                        searchState = activeSearchHighlights,
                        ttsHighlight = activeTtsHighlight,
                        ttsAutoFollow = ttsState.autoFollow,
                        isTtsPlaying = isCurrentBookTtsActive && ttsState.isPlaying,
                        onPeekCoverBitmaps = viewModel::peekCachedCoverBitmaps,
                        onResolveCoverBitmaps = viewModel::loadCoverBitmaps,
                        onToggleControls = {
                            if (uiState.contentState is BookContentState.Ready) {
                                if (chromeMode is ReaderChromeMode.TextSelection) {
                                    engineController?.clearSelection()
                                }
                                chromeMode = chromeMode.reduce(ChromeEvent.ToggleControls)
                            }
                        },
                        onTapAction = { action ->
                            if (uiState.contentState is BookContentState.Ready) {
                                if (settings.hapticFeedback) haptics.click()
                                viewModel.handleTapAction(action)
                            }
                        },
                        onDoubleTap = {
                            if (uiState.contentState is BookContentState.Ready) {
                                if (settings.hapticFeedback) haptics.click()
                                viewModel.handleDoubleTap()
                            }
                        },
                        onCoverLongPress = { coverRectInRoot, coverBitmap ->
                            if (uiState.contentState is BookContentState.Ready) {
                                activeGalleryAnchor = coverRectInRoot?.let {
                                    BookImageAnchor(rectInRoot = it, placeholder = coverBitmap)
                                }
                                chromeMode = chromeMode.reduce(
                                    ChromeEvent.OpenGallery(
                                        BookImagePreview(url = BOOK_COVER_VIRTUAL_URL, alt = uiState.book?.title)
                                    )
                                )
                            }
                        },
                        onImageLongPress = { event ->
                            if (uiState.contentState is BookContentState.Ready) {
                                if (chromeMode is ReaderChromeMode.TextSelection) {
                                    engineController?.clearSelection()
                                }
                                val normRect = event.rect
                                activeGalleryAnchor = if (normRect != null && normRect.isValid && !canvasBoundsInRoot.isEmpty) {
                                    BookImageAnchor(
                                        rectInRoot = Rect(
                                            left = canvasBoundsInRoot.left + normRect.left * canvasBoundsInRoot.width,
                                            top = canvasBoundsInRoot.top + normRect.top * canvasBoundsInRoot.height,
                                            right = canvasBoundsInRoot.left + normRect.right * canvasBoundsInRoot.width,
                                            bottom = canvasBoundsInRoot.top + normRect.bottom * canvasBoundsInRoot.height
                                        )
                                    )
                                } else {
                                    null
                                }
                                chromeMode = chromeMode.reduce(
                                    ChromeEvent.OpenGallery(
                                        BookImagePreview(
                                            url = event.url,
                                            alt = event.alt,
                                            width = event.width,
                                            height = event.height
                                        )
                                    )
                                )
                            }
                        },
                        onPrevChapter = {
                            if (uiState.contentState is BookContentState.Ready && uiState.currentChapterIndex > 0) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                                viewModel.switchChapterToLastPage(uiState.currentChapterIndex - 1)
                            }
                        },
                        onNextChapter = {
                            val canAdvance = uiState.contentState is BookContentState.Ready &&
                                uiState.currentChapterIndex < uiState.chapters.lastIndex
                            if (canAdvance) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                                viewModel.switchChapter(uiState.currentChapterIndex + 1, isJump = false)
                            }
                        },
                        onChapterActivated = { chapterIndex ->
                            viewModel.onChapterActivatedFromWeb(chapterIndex)
                        },
                        onAutoScrollPaused = { viewModel.setAutoScrollEnabled(false) },
                        onAutoScrollPauseState = { paused ->
                            viewModel.onAutoScrollPausedFromWeb(paused)
                            // 自动阅读暂停时自动显示顶栏/底栏，恢复时隐藏；
                            // 暂停中单击正文仍可恢复，菜单区域可正常操作。
                            chromeMode = when {
                                paused && chromeMode is ReaderChromeMode.Immersive ->
                                    ReaderChromeMode.Controls()
                                !paused && chromeMode is ReaderChromeMode.Controls ->
                                    ReaderChromeMode.Immersive
                                else -> chromeMode
                            }
                        },
                        onAutoScrollFinished = { viewModel.setAutoScrollEnabled(false) },
                        prevBook = adjacentBooksState.prevBook,
                        nextBook = adjacentBooksState.nextBook,
                        onPrevBook = {
                            if (uiState.contentState is BookContentState.Ready && settings.pullToSwitchBook) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                                viewModel.switchToPrevBook()
                            }
                        },
                        onNextBook = {
                            if (uiState.contentState is BookContentState.Ready && settings.pullToSwitchBook) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                                viewModel.switchToNextBook()
                            }
                        },
                        onSelectChapter = { newIndex ->
                            if (uiState.contentState is BookContentState.Ready && newIndex in uiState.chapters.indices) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                                viewModel.switchChapter(newIndex)
                            }
                        },
                        onSelectChapterWithAnchor = { newIndex, anchor ->
                            if (uiState.contentState is BookContentState.Ready && newIndex in uiState.chapters.indices) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                                viewModel.switchChapter(newIndex, targetAnchor = anchor)
                            }
                        },
                        onProgressUpdate = { chapterIndex, offset, chapterProgress, currentPage, totalPages, epoch, snippet ->
                            viewModel.updateProgress(
                                chapterIndex = chapterIndex,
                                charOffset = offset,
                                chapterProgress = chapterProgress,
                                currentPage = currentPage,
                                totalPages = totalPages,
                                epoch = epoch,
                                snippet = snippet
                            )
                        },
                        onNavigationAck = { requestId, chapterIndex, success, error ->
                            if (!success) {
                                chromeMode = chromeMode.reduce(ChromeEvent.ChapterChanged)
                            }
                            viewModel.onNavigationAck(requestId, chapterIndex, success, error)
                        },
                        onResolveCurrentProgress = {
                            viewModel.uiState.value.currentCharOffset to viewModel.uiState.value.currentChapterProgress
                        },
                        onChaptersHarvested = viewModel::onChaptersHarvested,
                        onTextSelectionChanged = { event ->
                            if (event.active && isCoverChapter) {
                                engineController?.clearSelection()
                            } else {
                                chromeMode = chromeMode.reduce(ChromeEvent.SelectionChanged(event))
                            }
                        },
                        onBindController = { engineController = it },
                        onCanvasBoundsChanged = { canvasBoundsInRoot = it }
                    )
                }

                ReaderCanvas(
                    state = canvasState,
                    isOpeningAsCover = isOpeningAsCover,
                    coverBlurAlphaProvider = coverBlurAlphaProvider,
                    isCoverFlightActive = isCoverFlightActive,
                    onWebEngineReady = latestOnInitialContentReady,
                ) { pageContent ->
                    val isImmersiveReading = chromeMode is ReaderChromeMode.Immersive &&
                        isContentReady &&
                        !isCoverChapter &&
                        !isJumpTrailMenuOpen
                    val suppressIdleChapterRail = isJumpTrailMenuOpen &&
                        settings.sideOf(SideEdgeComponent.JumpTrail) == settings.sideOf(SideEdgeComponent.ChapterEdgeRail)
                    ReaderSideEdgeRails(
                        enabled = isImmersiveReading,
                        idleVisible = !isControlsVisible && isContentReady && !isCoverChapter,
                        settings = settings,
                        isVerticalWriting = isVerticalWriting,
                        currentPage = uiState.currentPage,
                        totalPages = uiState.totalPages,
                        currentChapterProgress = uiState.currentChapterProgress,
                        isScrollMode = settings.pageMode == PageMode.Scroll,
                        chapterBookmarkFractions = emptyList(),
                        indicatorColor = readingColors.onBackground,
                        suppressIdleChapterRail = suppressIdleChapterRail,
                        resolveStartBrightness = {
                            if (previewFollowSystemBrightness) {
                                readSystemBrightnessFraction(context) ?: previewCustomBrightness
                            } else {
                                previewCustomBrightness
                            }
                        },
                        onPreviewBrightness = { follow, value ->
                            previewFollowSystemBrightness = follow
                            previewCustomBrightness = value
                        },
                        onCommitBrightness = { follow, value ->
                            previewFollowSystemBrightness = follow
                            previewCustomBrightness = value
                            viewModel.updateBrightness(follow, value)
                        },
                        onPreviewChapterPeek = { progress, page ->
                            engineController?.seekInChapter(progress, page, ChapterSeekMode.PREVIEW)
                        },
                        onCommitChapterPeek = { progress, page ->
                            viewModel.recordInChapterJumpOrigin()
                            engineController?.seekInChapter(progress, page, ChapterSeekMode.COMMIT)
                        },
                        onCancelChapterPeek = { originProgress, originPage ->
                            engineController?.seekInChapter(originProgress, originPage, ChapterSeekMode.CANCEL)
                        },
                        onActiveDragSideChange = { activeSideEdgeDragSide = it }
                    ) {
                        ReaderStatusBarHost(
                            visible = !isControlsVisible && isContentReady && !isCoverChapter,
                            uiState = uiState,
                            settings = settings,
                            isVerticalWriting = isVerticalWriting,
                            readingWordsPerMinuteFlow = viewModel.readingWordsPerMinute,
                            readingTimerSnapshotFlow = viewModel.readingTimerSnapshot
                        ) {
                            pageContent()
                            if (settings.pageMode == PageMode.Scroll && settings.edgeFadeMask && !settings.autoScrollEnabled && !isCoverChapter) {
                                ReaderScrollEdgeFadeMask(
                                    backgroundColor = readingColors.background,
                                    isVerticalWriting = isVerticalWriting
                                )
                            }
                        }
                    }
                }

                ReaderEyeCareOverlay(
                    warmth = settings.eyeCareWarmth,
                    isDark = readingColors.isDark,
                )
            }

            ReaderOnlineStatusOverlay(
                isOnlineStreaming = uiState.isOnlineStreaming,
                contentState = uiState.contentState,
                chapterLoadStatus = uiState.chapterLoadStatus,
                isTerminalFailure = isTerminalFailure,
                onRetry = viewModel::retryCurrentChapter,
                onLoginProvider = loginActionForAuthError,
                onBack = handleBack
            )

            AnimatedVisibility(
                visible = isControlsVisible && isContentReady,
                enter = fadeIn(animationSpec = tween(durationMillis = 150)),
                exit = fadeOut(animationSpec = tween(durationMillis = 200))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = {
                                    if (latestChromeMode is ReaderChromeMode.Controls) {
                                        chromeMode = latestChromeMode.reduce(ChromeEvent.HandleBack)
                                    }
                                }
                            )
                        }
                )
            }

            if (isActionsReady) {
                ReaderChromeControlsOverlay(
                    uiState = uiState,
                    settings = settings,
                    ttsState = ttsState,
                    ttsSleepTimerRemainingSec = viewModel.ttsSleepTimerRemainingSec,
                    isCurrentBookTtsActive = isCurrentBookTtsActive,
                    activeTtsHighlight = activeTtsHighlight,
                    searchState = activeSearchHighlights,
                    bookmarksFlow = viewModel.bookmarks,
                    chromeMode = chromeMode,
                    currentChapterTitle = currentChapterTitle,
                    brightnessPreview = BrightnessPreviewState(
                        followSystem = previewFollowSystemBrightness,
                        brightness = previewCustomBrightness,
                        onPreview = { follow, value ->
                            previewFollowSystemBrightness = follow
                            previewCustomBrightness = value
                        }
                    ),
                    chromeBackProgressState = chromeBackProgressState,
                    engineController = engineController,
                    actions = chromeControlsActions,
                    onBack = handleBack,
                    onNavigateToBookDetail = onNavigateToBookDetail,
                    onNavigateToDiscoverWorkDetail = onNavigateToDiscoverWorkDetail,
                    onResetGalleryAnchor = { activeGalleryAnchor = null },
                    onChromeEvent = { event -> chromeMode = chromeMode.reduce(event) }
                )
            }

            ReaderTtsMiniBar(
                visible = !isControlsVisible && isContentReady && isCurrentBookTtsActive && !isCoverChapter &&
                    chromeMode is ReaderChromeMode.Immersive,
                state = ttsState,
                onOpenPanel = { chromeMode = chromeMode.reduce(ChromeEvent.OpenReadAloud) },
                onTogglePlayPause = viewModel::toggleTtsPlayPause,
                onStop = viewModel::stopTts,
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            ReaderJumpTrailHost(
                uiState = uiState,
                settings = settings,
                chromeMode = chromeMode,
                isContentReady = isContentReady,
                isCoverChapter = isCoverChapter,
                isVerticalWriting = isVerticalWriting,
                activeEdgeDragSide = activeSideEdgeDragSide,
                indicatorColor = readingColors.onBackground,
                isMenuOpen = isJumpTrailMenuOpen,
                onNotifyMenuOpen = viewModel::setJumpTrailMenuExpanded,
                onPruneExpiredHistory = viewModel::pruneExpiredJumpHistory,
                hasJumpBackProvider = { viewModel.uiState.value.canJumpBack },
                onJumpToAnchor = { viewModel.jumpToTrailAnchor(it) },
                onMenuOpenChange = { isJumpTrailMenuOpen = it }
            )

            if (isContentReady) {
                ReaderModalsHost(
                    uiState = uiState,
                    adjacentBooksState = adjacentBooksState,
                    bookmarksFlow = viewModel.bookmarks,
                    bookProgressMapFlow = viewModel.bookProgressMap,
                    chromeMode = chromeMode,
                    currentChapterTitle = currentChapterTitle,
                    isRtlReading = resolvedWritingLayout?.isRtl,
                    isVerticalWriting = resolvedWritingLayout?.isVertical,
                    activeGalleryAnchor = activeGalleryAnchor,
                    actions = modalsActions,
                    onClearGalleryAnchor = { activeGalleryAnchor = null },
                    onChromeEvent = { event -> chromeMode = chromeMode.reduce(event) },
                    onNavigateToCustomCss = onNavigateToCustomCss,
                    onNavigateToFontSettings = onNavigateToFontSettings
                )

                ReaderSelectionToolbarHost(
                    chromeMode = chromeMode,
                    isCoverChapter = isCoverChapter,
                    canvasBoundsInRoot = canvasBoundsInRoot,
                    currentCharOffset = uiState.currentCharOffset,
                    engineController = engineController,
                    onStartTtsFromAnchor = viewModel::startTtsFromAnchor,
                    onSearchQuery = { query -> viewModel.updateSearchQuery(query, immediate = true) },
                    onChromeEvent = { event -> chromeMode = chromeMode.reduce(event) }
                )
            }
        }
    }
}
// endregion

// region 2. Isolated Sub-Hosts & Effects
@Immutable
private data class BrightnessPreviewState(
    val followSystem: Boolean,
    val brightness: Float,
    val onPreview: (Boolean, Float) -> Unit
)

@Immutable
private data class ReaderChromeControlsActions(
    val onEnsureTtsCatalogLoaded: () -> Unit,
    val onToggleBookmark: () -> Unit,
    val onCycleThemeMode: () -> Unit,
    val onTogglePageMode: () -> Unit,
    val onJumpBack: () -> ReadingAnchor?,
    val onToggleBookStyle: () -> Unit,
    val onToggleKeepScreenOn: () -> Unit,
    val onToggleOneHandedMode: () -> Unit,
    val onAddOnlineBookToShelf: suspend () -> Result<Long>,
    val onSeekToGlobalProgress: (Float) -> Unit,
    val onSwitchChapter: (chapterIndex: Int, targetCharOffset: Int) -> Unit,
    val onUpdateDockActionOrder: (List<ReaderDockAction>) -> Unit,
    val onSetAutoTurnEnabled: (Boolean) -> Unit,
    val onUpdateAutoTurnIntervalSeconds: (Int) -> Unit,
    val onSetAutoScrollEnabled: (Boolean) -> Unit,
    val onUpdateAutoScrollSpeedLinesPerMinute: (Int) -> Unit,
    val onToggleTtsPlayPause: () -> Unit,
    val onStopTts: () -> Unit,
    val onSkipTtsPreviousSentence: () -> Unit,
    val onSkipTtsNextSentence: () -> Unit,
    val onUpdateTtsSpeechRate: (Float) -> Unit,
    val onSetTtsSleepTimer: (Int) -> Unit,
    val onSelectTtsEngine: (String) -> Unit,
    val onSelectTtsVoice: (String) -> Unit,
    val onUpdateBrightness: (Boolean, Float) -> Unit,
    val onUpdateSearchQuery: (String, Boolean) -> Unit,
    val onClearSearch: () -> Unit,
    val onJumpToSearchMatch: (BookSearchMatch) -> Unit
)

@Immutable
private data class ReaderModalsActions(
    val onSelectChapter: (Int) -> Unit,
    val onSelectBookmark: (Bookmark) -> Unit,
    val onDeleteBookmark: (Long) -> Unit,
    val onSelectRelatedBook: (Long) -> Unit,
    val onResolveImageBytes: suspend (String) -> ByteArray?,
    val onJumpToImageLocation: (chapterIndex: Int, blockIndex: Int, imagePath: String) -> Unit,
    val onSearchRemoteCovers: suspend (String, CoverSearchSource) -> Result<List<RemoteCoverCandidate>>,
    val onLoadRemotePreviewBytes: suspend (String, String?) -> ByteArray?,
    val onApplyCoverFromUri: suspend (Uri) -> Result<Book>,
    val onApplyCoverFromBytes: suspend (ByteArray) -> Result<Book>,
    val onApplyCoverFromRemoteCandidate: suspend (RemoteCoverCandidate) -> Result<Book>,
    val onRestoreOriginalCover: suspend () -> Result<Book>
)

@Composable
private fun ReaderBackgroundLayer(
    targetColor: Color,
    isCoverChapter: Boolean,
    coverBackdropAlphaProvider: () -> Float
) {
    // 仅封面章节背板需要随封面淡出改变透明度；普通阅读不额外套一层 graphicsLayer。
    val layerModifier = if (isCoverChapter) {
        Modifier.graphicsLayer { alpha = coverBackdropAlphaProvider().coerceIn(0f, 1f) }
    } else {
        Modifier
    }
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .then(layerModifier)
            .drawBehind { drawRect(targetColor) }
    )
}

@Composable
private fun ReaderReadingSessionEffect(
    sessionKey: Any,
    isParentTransitioning: Boolean,
    onResumeSession: () -> Unit,
    onPauseSession: () -> Unit,
    onPruneJumpHistory: () -> Unit,
    onResumeAfterLogin: () -> Unit,
    onFlushProgress: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestIsParentTransitioning by rememberUpdatedState(isParentTransitioning)
    val latestResume by rememberUpdatedState(onResumeSession)
    val latestPause by rememberUpdatedState(onPauseSession)
    val latestPrune by rememberUpdatedState(onPruneJumpHistory)
    val latestResumeAfterLogin by rememberUpdatedState(onResumeAfterLogin)
    val latestFlush by rememberUpdatedState(onFlushProgress)

    DisposableEffect(lifecycleOwner, sessionKey) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (!latestIsParentTransitioning) {
                        latestResume()
                        latestPrune()
                        latestResumeAfterLogin()
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    latestPause()
                    latestFlush()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            latestPause()
        }
    }

    LaunchedEffect(sessionKey, isParentTransitioning) {
        if (isParentTransitioning) {
            latestPause()
        } else {
            latestResume()
            latestPrune()
        }
    }
}

@Composable
private fun ReaderSystemBarsSyncEffect(
    isParentTransitioning: Boolean,
    isTransitionTargetVisible: Boolean,
    isControlsVisible: Boolean,
    isDarkReadingTheme: Boolean,
    isCoverChapter: Boolean,
    appDarkTheme: Boolean?
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentView = LocalView.current
    val insetsController = remember(currentView) {
        currentView.context.findActivity()?.window?.let { WindowCompat.getInsetsController(it, currentView) }
    }
    val prevLightStatusBars = remember(insetsController, appDarkTheme) {
        appDarkTheme?.let { !it } ?: (insetsController?.isAppearanceLightStatusBars ?: true)
    }
    val prevLightNavBars = remember(insetsController, appDarkTheme) {
        appDarkTheme?.let { !it } ?: (insetsController?.isAppearanceLightNavigationBars ?: true)
    }

    var windowSyncState by remember(lifecycleOwner, currentView) {
        mutableStateOf(
            ReaderSystemBarsState(
                isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                hasWindowFocus = currentView.hasWindowFocus(),
            )
        )
    }

    val systemBarsState = remember(
        isParentTransitioning,
        isTransitionTargetVisible,
        isControlsVisible,
        isDarkReadingTheme,
        isCoverChapter,
        windowSyncState
    ) {
        windowSyncState.copy(
            isParentTransitioning = isParentTransitioning,
            isTransitionTargetVisible = isTransitionTargetVisible,
            isControlsVisible = isControlsVisible,
            isDarkReadingTheme = isDarkReadingTheme,
            isCoverChapter = isCoverChapter,
        )
    }
    val systemBarPolicy = systemBarsState.policy
    val effectiveSyncGeneration = systemBarsState.effectiveSyncGeneration

    val latestSystemBarPolicy by rememberUpdatedState(systemBarPolicy)
    val latestEffectiveSyncGeneration by rememberUpdatedState(effectiveSyncGeneration)
    val syncTracker = remember(insetsController, currentView) { SystemBarSyncTracker() }

    DisposableEffect(lifecycleOwner, currentView, insetsController, prevLightStatusBars, prevLightNavBars) {
        if (latestSystemBarPolicy is ReaderSystemBarPolicy.ImmersiveSynced) {
            applySystemBarPolicy(
                insetsController = insetsController,
                view = currentView,
                policy = latestSystemBarPolicy,
                prevLightStatusBars = prevLightStatusBars,
                prevLightNavBars = prevLightNavBars,
            )
            syncTracker.lastApplied = latestSystemBarPolicy to latestEffectiveSyncGeneration
        }

        var isObserverActive = false
        val observer = LifecycleEventObserver { _, event ->
            if (!isObserverActive) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_RESUME -> windowSyncState = windowSyncState.onLifecycleResumed()
                Lifecycle.Event.ON_PAUSE -> windowSyncState = windowSyncState.onLifecyclePaused()
                else -> Unit
            }
        }
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            windowSyncState = windowSyncState.onWindowFocusChanged(hasFocus)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isObserverActive = true
        currentView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            currentView.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            syncTracker.lastApplied = null
            applySystemBarPolicy(
                insetsController = insetsController,
                view = currentView,
                policy = ReaderSystemBarPolicy.Restored,
                prevLightStatusBars = prevLightStatusBars,
                prevLightNavBars = prevLightNavBars,
            )
        }
    }

    LaunchedEffect(insetsController, systemBarPolicy, effectiveSyncGeneration, prevLightStatusBars, prevLightNavBars) {
        val targetSyncState = systemBarPolicy to effectiveSyncGeneration
        if (syncTracker.lastApplied == targetSyncState) return@LaunchedEffect
        if (systemBarPolicy is ReaderSystemBarPolicy.Restored && syncTracker.lastApplied == null) {
            return@LaunchedEffect
        }
        applySystemBarPolicy(
            insetsController = insetsController,
            view = currentView,
            policy = systemBarPolicy,
            prevLightStatusBars = prevLightStatusBars,
            prevLightNavBars = prevLightNavBars,
        )
        syncTracker.lastApplied = targetSyncState
    }
}

@Composable
private fun ReaderStatusBarHost(
    visible: Boolean,
    uiState: ReaderUiState,
    settings: ReadingSettings,
    isVerticalWriting: Boolean,
    readingWordsPerMinuteFlow: StateFlow<Float>,
    readingTimerSnapshotFlow: StateFlow<ReadingTimerSnapshot>,
    content: @Composable BoxScope.() -> Unit
) {
    val needsTimeRemaining = remember(settings) {
        settings.hasStatusBarComponent(StatusBarComponent.TimeRemaining)
    }
    val needsReadingTimer = remember(settings) {
        settings.hasStatusBarComponent(StatusBarComponent.ReadingTimer)
    }
    val readingWordsPerMinute = if (visible && needsTimeRemaining) {
        readingWordsPerMinuteFlow.collectAsState().value
    } else {
        ReaderStatusBarMath.DEFAULT_MIXED_WORDS_PER_MINUTE
    }
    val readingTimerSnapshot = if (visible && needsReadingTimer) {
        readingTimerSnapshotFlow.collectAsState().value
    } else {
        ReadingTimerSnapshot()
    }
    val metrics = remember(
        uiState.book?.title,
        uiState.book?.wordCount,
        uiState.chapters,
        uiState.chapterByteOffsets,
        uiState.currentChapterIndex,
        uiState.currentChapterProgress,
        uiState.currentPage,
        uiState.totalPages,
        uiState.currentProgressPercent,
        uiState.totalBytes,
        settings.standardPageCharCount,
        readingWordsPerMinute
    ) {
        ReaderStatusBarMetrics.from(
            uiState = uiState,
            standardPageCharCount = settings.standardPageCharCount,
            readingWordsPerMinute = readingWordsPerMinute
        )
    }

    ReaderStatusBarOverlay(
        visible = visible,
        metrics = metrics,
        settings = settings,
        isVerticalWriting = isVerticalWriting,
        readingTimerSnapshot = readingTimerSnapshot,
        content = content
    )
}

@Composable
private fun ReaderScrollEdgeFadeMask(
    backgroundColor: Color,
    isVerticalWriting: Boolean
) {
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val fadePx = SCROLL_EDGE_FADE_SIZE.toPx()
                if (isVerticalWriting) {
                    val startBrush = Brush.horizontalGradient(
                        colors = listOf(backgroundColor, Color.Transparent),
                        startX = 0f,
                        endX = fadePx
                    )
                    val endBrush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, backgroundColor),
                        startX = (size.width - fadePx).coerceAtLeast(0f),
                        endX = size.width
                    )
                    onDrawBehind {
                        drawRect(brush = startBrush, size = Size(fadePx, size.height))
                        drawRect(
                            brush = endBrush,
                            topLeft = Offset((size.width - fadePx).coerceAtLeast(0f), 0f),
                            size = Size(fadePx, size.height)
                        )
                    }
                } else {
                    val topBrush = Brush.verticalGradient(
                        colors = listOf(backgroundColor, Color.Transparent),
                        startY = 0f,
                        endY = fadePx
                    )
                    val bottomBrush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, backgroundColor),
                        startY = (size.height - fadePx).coerceAtLeast(0f),
                        endY = size.height
                    )
                    onDrawBehind {
                        drawRect(brush = topBrush, size = Size(size.width, fadePx))
                        drawRect(
                            brush = bottomBrush,
                            topLeft = Offset(0f, (size.height - fadePx).coerceAtLeast(0f)),
                            size = Size(size.width, fadePx)
                        )
                    }
                }
            }
    )
}

@Composable
private fun BoxScope.ReaderOnlineStatusOverlay(
    isOnlineStreaming: Boolean,
    contentState: BookContentState,
    chapterLoadStatus: ReaderChapterLoadStatus,
    isTerminalFailure: Boolean,
    onRetry: () -> Unit,
    onLoginProvider: (Boolean) -> (() -> Unit)?,
    onBack: () -> Unit
) {
    val isOnlineBusy = isOnlineStreaming && (
        contentState is BookContentState.Loading ||
            chapterLoadStatus is ReaderChapterLoadStatus.Loading
        )
    var showDelayedOnlineLoading by remember { mutableStateOf(false) }
    LaunchedEffect(isOnlineBusy) {
        if (isOnlineBusy) {
            delay(ONLINE_LOADING_DELAY_MS)
            showDelayedOnlineLoading = true
        } else {
            showDelayedOnlineLoading = false
        }
    }

    AnimatedVisibility(
        visible = showDelayedOnlineLoading && !isTerminalFailure && chapterLoadStatus !is ReaderChapterLoadStatus.Error,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(150)),
        modifier = Modifier.align(Alignment.Center),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
            tonalElevation = 4.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.2.dp)
                Text(
                    text = stringResource(R.string.reader_online_loading_chapter),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }

    val chapterError = chapterLoadStatus as? ReaderChapterLoadStatus.Error
    if (chapterError != null && !isTerminalFailure) {
        OnlineChapterErrorOverlay(
            error = chapterError,
            onRetry = onRetry,
            onLogin = onLoginProvider(chapterError.kind == ReaderOnlineErrorKind.AUTH_REQUIRED),
            onBack = onBack,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
private fun BoxScope.ReaderChromeControlsOverlay(
    uiState: ReaderUiState,
    settings: ReadingSettings,
    ttsState: TtsPlaybackState,
    ttsSleepTimerRemainingSec: StateFlow<Int>,
    isCurrentBookTtsActive: Boolean,
    activeTtsHighlight: TtsHighlightTarget?,
    searchState: BookSearchState,
    bookmarksFlow: StateFlow<List<Bookmark>>,
    chromeMode: ReaderChromeMode,
    currentChapterTitle: String,
    brightnessPreview: BrightnessPreviewState,
    chromeBackProgressState: PredictiveBackProgressState,
    engineController: ReaderEngineHandle?,
    actions: ReaderChromeControlsActions,
    onBack: () -> Unit,
    onNavigateToBookDetail: ((Long) -> Unit)? = null,
    onNavigateToDiscoverWorkDetail: ((extensionId: String, workId: String) -> Unit)? = null,
    onResetGalleryAnchor: () -> Unit = {},
    onChromeEvent: (ChromeEvent) -> Unit = {}
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val screenScope = rememberCoroutineScope()

    val isControlsVisible = chromeMode is ReaderChromeMode.Controls
    val activeDockPanel = (chromeMode as? ReaderChromeMode.Controls)?.activePanel ?: ReaderDockPanel.Progress
    val bookmarks by bookmarksFlow.collectAsState()
    val isCurrentBookmarked = remember(bookmarks, uiState.currentChapterIndex, uiState.currentCharOffset) {
        bookmarks.any { it.matchesOffset(uiState.currentChapterIndex, uiState.currentCharOffset) }
    }

    val dockActions = remember(
        chromeMode,
        isCurrentBookTtsActive,
        settings.autoTurnEnabled,
        settings.autoScrollEnabled,
        settings.dockActionOrder,
        settings.themeMode,
        settings.pageMode,
        settings.overrideBookFont,
        settings.overrideBookLayout,
        settings.keepScreenOn,
        settings.oneHandedMode,
        brightnessPreview.followSystem,
        isCurrentBookmarked,
        uiState.illustrations,
        uiState.canJumpBack,
        uiState.isCurrentChapterCover,
        uiState.book,
        resources
    ) {
        buildReaderDockActions(
            context = context,
            resources = resources,
            uiState = uiState,
            settings = settings,
            chromeMode = chromeMode,
            isCurrentBookTtsActive = isCurrentBookTtsActive,
            isCurrentBookmarked = isCurrentBookmarked,
            brightnessPreview = brightnessPreview,
            actions = actions,
            onResetGalleryAnchor = onResetGalleryAnchor,
            onChromeEvent = onChromeEvent
        )
    }

    val openDetailAction = resolveOpenDetailAction(
        uiState = uiState,
        onNavigateToBookDetail = onNavigateToBookDetail,
        onNavigateToDiscoverWorkDetail = onNavigateToDiscoverWorkDetail,
        onDismissControls = { onChromeEvent(ChromeEvent.DismissControls) }
    )

    ReaderTopBar(
        visible = isControlsVisible,
        title = uiState.book?.title.orEmpty(),
        onBack = onBack,
        backProgressState = chromeBackProgressState,
        isBackTarget = { activeDockPanel == ReaderDockPanel.Progress },
        onOpenDetail = openDetailAction,
        showAddToShelf = uiState.isEphemeralOnline,
        isAddingToShelf = uiState.isAddingToShelf,
        onAddToShelf = {
            screenScope.launch {
                val msgRes = if (actions.onAddOnlineBookToShelf().isSuccess) {
                    R.string.reader_added_to_shelf_toast
                } else {
                    R.string.reader_add_to_shelf_failed_toast
                }
                Toast.makeText(context, resources.getString(msgRes), Toast.LENGTH_SHORT).show()
            }
        },
        modifier = Modifier.align(Alignment.TopCenter)
    )

    ReaderDock(
        visible = isControlsVisible,
        currentChapterTitle = currentChapterTitle,
        currentProgressPercent = uiState.currentProgressPercent,
        currentChapterIndex = uiState.currentChapterIndex,
        chapters = uiState.chapters,
        chapterBreakpoints = uiState.chapterBreakpoints,
        visibleDividers = uiState.visibleDividers,
        canPrevChapter = uiState.currentChapterIndex > 0,
        canNextChapter = uiState.currentChapterIndex < uiState.chapters.lastIndex,
        onProgressChange = actions.onSeekToGlobalProgress,
        onPrevChapter = {
            if (uiState.currentChapterIndex > 0) {
                actions.onSwitchChapter(uiState.currentChapterIndex - 1, 0)
            }
        },
        onNextChapter = {
            if (uiState.currentChapterIndex < uiState.chapters.lastIndex) {
                actions.onSwitchChapter(uiState.currentChapterIndex + 1, 0)
            }
        },
        actions = dockActions,
        activePanel = activeDockPanel,
        onSelectPanel = { onChromeEvent(ChromeEvent.SelectDockPanel(it)) },
        onReorderActions = actions.onUpdateDockActionOrder,
        backProgressState = chromeBackProgressState,
        actionConfigContent = { action ->
            ReaderDockActionConfigContent(
                action = action,
                uiState = uiState,
                settings = settings,
                ttsState = ttsState,
                ttsSleepTimerRemainingSec = ttsSleepTimerRemainingSec,
                isCurrentBookTtsActive = isCurrentBookTtsActive,
                activeTtsHighlight = activeTtsHighlight,
                searchState = searchState,
                brightnessPreview = brightnessPreview,
                engineController = engineController,
                actions = actions,
                onDismissControls = { onChromeEvent(ChromeEvent.DismissControls) }
            )
        },
        modifier = Modifier.align(Alignment.BottomCenter)
    )
}

@Composable
private fun ReaderDockActionConfigContent(
    action: ReaderDockAction,
    uiState: ReaderUiState,
    settings: ReadingSettings,
    ttsState: TtsPlaybackState,
    ttsSleepTimerRemainingSec: StateFlow<Int>,
    isCurrentBookTtsActive: Boolean,
    activeTtsHighlight: TtsHighlightTarget?,
    searchState: BookSearchState,
    brightnessPreview: BrightnessPreviewState,
    engineController: ReaderEngineHandle?,
    actions: ReaderChromeControlsActions,
    onDismissControls: () -> Unit
) {
    when (action) {
        ReaderDockAction.AutoTurn -> ReaderAutoTurnPanel(
            enabled = settings.autoTurnEnabled,
            intervalSeconds = settings.autoTurnIntervalSeconds,
            onToggleEnabled = { nextEnabled ->
                actions.onSetAutoTurnEnabled(nextEnabled)
                if (nextEnabled) onDismissControls()
            },
            onCommitIntervalSeconds = actions.onUpdateAutoTurnIntervalSeconds,
            autoScrollEnabled = settings.autoScrollEnabled,
            autoScrollSpeedLinesPerMinute = settings.autoScrollSpeedLinesPerMinute,
            onToggleAutoScrollEnabled = { nextEnabled ->
                actions.onSetAutoScrollEnabled(nextEnabled)
                if (nextEnabled) onDismissControls()
            },
            onCommitAutoScrollSpeedLinesPerMinute = actions.onUpdateAutoScrollSpeedLinesPerMinute
        )
        ReaderDockAction.ReadAloud -> ReaderTtsPanel(
            state = ttsState,
            sleepTimerRemainingFlow = ttsSleepTimerRemainingSec,
            isCurrentBookActive = isCurrentBookTtsActive,
            onEnsureCatalogLoaded = actions.onEnsureTtsCatalogLoaded,
            onTogglePlayPause = actions.onToggleTtsPlayPause,
            onStop = actions.onStopTts,
            onPrevSentence = actions.onSkipTtsPreviousSentence,
            onNextSentence = actions.onSkipTtsNextSentence,
            onLocateCurrentSentence = {
                val highlight = activeTtsHighlight ?: return@ReaderTtsPanel
                if (highlight.chapterIndex != uiState.currentChapterIndex &&
                    highlight.chapterIndex in uiState.chapters.indices
                ) {
                    actions.onSwitchChapter(highlight.chapterIndex, highlight.blockIndex)
                } else {
                    engineController?.locateTtsHighlight(highlight)
                }
            },
            onCommitSpeechRate = actions.onUpdateTtsSpeechRate,
            onSelectSleepTimer = actions.onSetTtsSleepTimer,
            onSelectEngine = actions.onSelectTtsEngine,
            onSelectVoice = actions.onSelectTtsVoice
        )
        ReaderDockAction.Brightness -> ReaderBrightnessPanel(
            followSystem = brightnessPreview.followSystem,
            brightness = brightnessPreview.brightness,
            onPreviewBrightness = brightnessPreview.onPreview,
            onCommitBrightness = actions.onUpdateBrightness
        )
        ReaderDockAction.Search -> ReaderSearchPanel(
            searchState = searchState,
            onQueryChange = { actions.onUpdateSearchQuery(it, false) },
            onSubmitQuery = { actions.onUpdateSearchQuery(it, true) },
            onClearQuery = actions.onClearSearch,
            onSelectMatch = actions.onJumpToSearchMatch
        )
        else -> Unit
    }
}

private fun resolveOpenDetailAction(
    uiState: ReaderUiState,
    onNavigateToBookDetail: ((Long) -> Unit)?,
    onNavigateToDiscoverWorkDetail: ((extensionId: String, workId: String) -> Unit)?,
    onDismissControls: () -> Unit
): (() -> Unit)? {
    val extId = uiState.onlineExtensionId
    val workId = uiState.onlineWorkId
    val hasOnlineTarget = uiState.isEphemeralOnline && !extId.isNullOrBlank() && !workId.isNullOrBlank()
    if (hasOnlineTarget && onNavigateToDiscoverWorkDetail != null) {
        return {
            onDismissControls()
            onNavigateToDiscoverWorkDetail(extId, workId)
        }
    }
    val bookId = uiState.book?.id?.takeIf { it > 0L } ?: return null
    val detailNavigator = onNavigateToBookDetail ?: return null
    return {
        onDismissControls()
        detailNavigator(bookId)
    }
}

private fun buildReaderDockActions(
    context: Context,
    resources: Resources,
    uiState: ReaderUiState,
    settings: ReadingSettings,
    chromeMode: ReaderChromeMode,
    isCurrentBookTtsActive: Boolean,
    isCurrentBookmarked: Boolean,
    brightnessPreview: BrightnessPreviewState,
    actions: ReaderChromeControlsActions,
    onResetGalleryAnchor: () -> Unit,
    onChromeEvent: (ChromeEvent) -> Unit
): List<DockActionItem> {
    val activeDockPanel = (chromeMode as? ReaderChromeMode.Controls)?.activePanel ?: ReaderDockPanel.Progress
    val isSearchPanelOpen = activeDockPanel == ReaderDockPanel.ActionConfig(ReaderDockAction.Search)
    val isBrightnessPanelOpen = activeDockPanel == ReaderDockPanel.ActionConfig(ReaderDockAction.Brightness)
    val isAutoTurnPanelOpen = activeDockPanel == ReaderDockPanel.ActionConfig(ReaderDockAction.AutoTurn)
    val isReadAloudPanelOpen = activeDockPanel == ReaderDockPanel.ActionConfig(ReaderDockAction.ReadAloud)

    fun togglePanel(action: ReaderDockAction, isOpen: Boolean) {
        val nextPanel = if (isOpen) ReaderDockPanel.Progress else ReaderDockPanel.ActionConfig(action)
        onChromeEvent(ChromeEvent.SelectDockPanel(nextPanel))
    }

    val isScrollPageMode = settings.pageMode == PageMode.Scroll
    val pageModeLabel = resources.getString(
        if (isScrollPageMode) R.string.reader_settings_page_mode_scroll else R.string.reader_settings_page_mode_paged
    )
    val themeModeLabel = resources.getString(settings.themeMode.labelRes)
    val autoTurnDesc = resources.getString(R.string.reader_action_auto_turn)
    val readAloudDesc = resources.getString(R.string.reader_action_read_aloud)
    val brightnessDesc = resources.getString(R.string.reader_action_brightness)
    val searchDesc = resources.getString(R.string.reader_action_search)
    val bookStyleDesc = resources.getString(R.string.reader_action_book_style)
    val keepScreenOnDesc = resources.getString(R.string.reader_action_keep_screen_on)
    val oneHandedModeDesc = resources.getString(R.string.reader_action_one_handed_mode)

    val builders: Map<ReaderDockAction, DockActionItem> = mapOf(
        ReaderDockAction.Toc to DockActionItem.SheetLauncher(
            action = ReaderDockAction.Toc,
            icon = AperireIcons.Toc,
            contentDescription = resources.getString(R.string.reader_toc),
            isSheetOpen = chromeMode is ReaderChromeMode.Modal.Navigation,
            onClick = { onChromeEvent(ChromeEvent.OpenNavigation(ReaderNavigationTab.Toc)) }
        ),
        ReaderDockAction.Gallery to DockActionItem.SheetLauncher(
            action = ReaderDockAction.Gallery,
            icon = AperireIcons.PhotoLibrary,
            contentDescription = resources.getString(R.string.reader_action_gallery),
            isSheetOpen = chromeMode is ReaderChromeMode.Modal.Gallery,
            onClick = {
                openGalleryEntry(context, resources, uiState, onResetGalleryAnchor, onChromeEvent)
            }
        ),
        ReaderDockAction.AutoTurn to DockActionItem.PanelLauncher(
            action = ReaderDockAction.AutoTurn,
            icon = if (settings.autoTurnEnabled || settings.autoScrollEnabled) AperireIcons.Pause else AperireIcons.PlayArrow,
            contentDescription = autoTurnDesc,
            label = autoTurnDesc,
            isPanelOpen = isAutoTurnPanelOpen,
            isHighlighted = isAutoTurnPanelOpen || settings.autoTurnEnabled || settings.autoScrollEnabled,
            onOpenPanel = { togglePanel(ReaderDockAction.AutoTurn, isAutoTurnPanelOpen) }
        ),
        ReaderDockAction.ReadAloud to DockActionItem.PanelLauncher(
            action = ReaderDockAction.ReadAloud,
            icon = AperireIcons.Headphones,
            contentDescription = readAloudDesc,
            label = readAloudDesc,
            isPanelOpen = isReadAloudPanelOpen,
            isHighlighted = isReadAloudPanelOpen || isCurrentBookTtsActive,
            onOpenPanel = { togglePanel(ReaderDockAction.ReadAloud, isReadAloudPanelOpen) }
        ),
        ReaderDockAction.Bookmark to DockActionItem.ToggleShortcut(
            action = ReaderDockAction.Bookmark,
            inactiveIcon = AperireIcons.BookmarkBorder,
            activeIcon = AperireIcons.Bookmark,
            contentDescription = resources.getString(R.string.reader_action_bookmark),
            isActive = isCurrentBookmarked,
            onToggle = actions.onToggleBookmark
        ),
        ReaderDockAction.Settings to DockActionItem.SheetLauncher(
            action = ReaderDockAction.Settings,
            icon = AperireIcons.Tune,
            contentDescription = resources.getString(R.string.reader_settings),
            isSheetOpen = chromeMode is ReaderChromeMode.Modal.Settings,
            onClick = { onChromeEvent(ChromeEvent.OpenSettings) }
        ),
        ReaderDockAction.ThemeMode to DockActionItem.CycleShortcut(
            action = ReaderDockAction.ThemeMode,
            icon = settings.themeMode.dockIcon(),
            contentDescription = resources.getString(R.string.appearance_theme_mode_toggle, themeModeLabel),
            label = themeModeLabel,
            onCycle = actions.onCycleThemeMode
        ),
        ReaderDockAction.Brightness to DockActionItem.PanelLauncher(
            action = ReaderDockAction.Brightness,
            icon = if (brightnessPreview.followSystem) AperireIcons.BrightnessAuto else AperireIcons.Brightness6,
            contentDescription = brightnessDesc,
            label = brightnessDesc,
            isPanelOpen = isBrightnessPanelOpen,
            onOpenPanel = {
                syncSystemBrightnessIfNeeded(context, isBrightnessPanelOpen, brightnessPreview)
                togglePanel(ReaderDockAction.Brightness, isBrightnessPanelOpen)
            }
        ),
        ReaderDockAction.PageMode to DockActionItem.CycleShortcut(
            action = ReaderDockAction.PageMode,
            icon = if (isScrollPageMode) AperireIcons.SwipeVertical else AperireIcons.Swipe,
            contentDescription = pageModeLabel,
            label = pageModeLabel,
            onCycle = actions.onTogglePageMode
        ),
        ReaderDockAction.Search to DockActionItem.PanelLauncher(
            action = ReaderDockAction.Search,
            icon = AperireIcons.Search,
            contentDescription = searchDesc,
            label = searchDesc,
            isPanelOpen = isSearchPanelOpen,
            onOpenPanel = { togglePanel(ReaderDockAction.Search, isSearchPanelOpen) }
        ),
        ReaderDockAction.JumpBack to DockActionItem.SheetLauncher(
            action = ReaderDockAction.JumpBack,
            icon = AperireIcons.Undo,
            contentDescription = resources.getString(R.string.reader_action_jump_back),
            enabled = uiState.canJumpBack,
            dismissOnInvoke = false,
            onClick = { performJumpBackWithToast(context, resources, actions.onJumpBack) }
        ),
        ReaderDockAction.BookStyle to DockActionItem.ToggleShortcut(
            action = ReaderDockAction.BookStyle,
            inactiveIcon = AperireIcons.Style,
            activeIcon = AperireIcons.Style,
            contentDescription = bookStyleDesc,
            label = bookStyleDesc,
            isActive = !settings.overrideBookFont && !settings.overrideBookLayout,
            onToggle = actions.onToggleBookStyle
        ),
        ReaderDockAction.KeepScreenOn to DockActionItem.ToggleShortcut(
            action = ReaderDockAction.KeepScreenOn,
            inactiveIcon = AperireIcons.Lightbulb,
            activeIcon = AperireIcons.Lightbulb,
            contentDescription = keepScreenOnDesc,
            label = keepScreenOnDesc,
            isActive = settings.keepScreenOn,
            onToggle = actions.onToggleKeepScreenOn
        ),
        ReaderDockAction.OneHandedMode to DockActionItem.ToggleShortcut(
            action = ReaderDockAction.OneHandedMode,
            inactiveIcon = AperireIcons.TouchApp,
            activeIcon = AperireIcons.TouchApp,
            contentDescription = oneHandedModeDesc,
            label = oneHandedModeDesc,
            isActive = settings.oneHandedMode,
            onToggle = actions.onToggleOneHandedMode
        )
    )
    return settings.dockActionOrder.mapNotNull { builders[it] }
}

private fun DarkModePreference.dockIcon(): ImageVector = when (this) {
    DarkModePreference.System -> AperireIcons.BrightnessAuto
    DarkModePreference.Light -> AperireIcons.LightMode
    DarkModePreference.Dark -> AperireIcons.DarkMode
}

private fun openGalleryEntry(
    context: Context,
    resources: Resources,
    uiState: ReaderUiState,
    onResetGalleryAnchor: () -> Unit,
    onChromeEvent: (ChromeEvent) -> Unit
) {
    val preview = resolveGalleryEntryPreview(uiState)
    if (preview != null) {
        onResetGalleryAnchor()
        onChromeEvent(ChromeEvent.OpenGallery(preview))
    } else {
        Toast.makeText(context, resources.getString(R.string.reader_no_illustrations), Toast.LENGTH_SHORT).show()
    }
}

private fun syncSystemBrightnessIfNeeded(
    context: Context,
    isBrightnessPanelOpen: Boolean,
    brightnessPreview: BrightnessPreviewState
) {
    if (!isBrightnessPanelOpen && brightnessPreview.followSystem) {
        readSystemBrightnessFraction(context)?.let { brightnessPreview.onPreview(true, it) }
    }
}

private fun performJumpBackWithToast(
    context: Context,
    resources: Resources,
    onJumpBack: () -> ReadingAnchor?
) {
    val restored = onJumpBack() ?: return
    val label = restored.chapterTitle.ifBlank { resources.getString(R.string.reader_action_jump_back) }
    Toast.makeText(context, resources.getString(R.string.reader_jump_back_toast, label), Toast.LENGTH_SHORT).show()
}

private fun resolveGalleryEntryPreview(uiState: ReaderUiState): BookImagePreview? {
    val firstIllust = uiState.illustrations.firstOrNull()
    return when {
        uiState.isCurrentChapterCover || (firstIllust == null && uiState.book != null) ->
            BookImagePreview(url = BOOK_COVER_VIRTUAL_URL, alt = uiState.book?.title)
        firstIllust != null -> BookImagePreview(
            url = firstIllust.path,
            alt = firstIllust.alt,
            width = firstIllust.width,
            height = firstIllust.height
        )
        else -> null
    }
}

private data class JumpTrailLayout(
    val side: SideEdgeSlot,
    val edgeMarginDp: Float,
    val verticalBias: Float
)

private fun computeJumpTrailLayout(
    settings: ReadingSettings,
    totalPages: Int,
    isVerticalWriting: Boolean
): JumpTrailLayout {
    val jumpTrailSide = settings.sideOf(SideEdgeComponent.JumpTrail)
    val chapterRailSide = settings.sideOf(SideEdgeComponent.ChapterEdgeRail)
    val brightnessSide = settings.sideOf(SideEdgeComponent.EdgeBrightness)
    val hasInteractiveChapterRail = settings.pageMode == PageMode.Scroll || totalPages > 1
    val sharesSideWithVerticalRail = jumpTrailSide != null && (
        jumpTrailSide == brightnessSide ||
            (jumpTrailSide == chapterRailSide && hasInteractiveChapterRail)
        )
    val effectiveSide = jumpTrailSide ?: SideEdgeSlot.Right
    val trailMargins = settings.pageMarginsFor(isVerticalWriting)
    return JumpTrailLayout(
        side = effectiveSide,
        edgeMarginDp = if (effectiveSide == SideEdgeSlot.Left) trailMargins.leftDp else trailMargins.rightDp,
        verticalBias = if (sharesSideWithVerticalRail) {
            SideEdgeTokens.SHARED_JUMP_TRAIL_VERTICAL_BIAS
        } else {
            SideEdgeTokens.TRACK_VERTICAL_BIAS
        }
    )
}

@Composable
private fun rememberAutoHideJumpRailVisible(
    isEligible: Boolean,
    latestTrailTimestamp: Long,
    currentChapterIndex: Int,
    currentPage: Int,
    displayMode: JumpTrailDisplayMode,
    isMenuOpen: Boolean,
    onCloseMenu: () -> Unit
): Boolean {
    var isAutoHideRailVisible by remember { mutableStateOf(false) }
    var lastShownTrailTimestamp by remember { mutableLongStateOf(0L) }
    var autoHideAnchorChapter by remember { mutableIntStateOf(-1) }
    var autoHideAnchorPage by remember { mutableIntStateOf(-1) }
    val latestOnCloseMenu by rememberUpdatedState(onCloseMenu)

    LaunchedEffect(latestTrailTimestamp) {
        if (latestTrailTimestamp == 0L) {
            isAutoHideRailVisible = false
            lastShownTrailTimestamp = 0L
            latestOnCloseMenu()
        }
    }

    LaunchedEffect(isEligible, isMenuOpen) {
        if (!isEligible && isMenuOpen) latestOnCloseMenu()
    }

    LaunchedEffect(isEligible, latestTrailTimestamp, displayMode) {
        if (isEligible && latestTrailTimestamp > 0L && latestTrailTimestamp != lastShownTrailTimestamp) {
            lastShownTrailTimestamp = latestTrailTimestamp
            autoHideAnchorChapter = currentChapterIndex
            autoHideAnchorPage = currentPage
            if (displayMode == JumpTrailDisplayMode.AutoHide) {
                isAutoHideRailVisible = true
            }
        }
    }

    val isCountdownActive = displayMode == JumpTrailDisplayMode.AutoHide && isAutoHideRailVisible && !isMenuOpen
    LaunchedEffect(currentChapterIndex, currentPage, isCountdownActive) {
        val movedPastAnchor = currentChapterIndex != autoHideAnchorChapter ||
            abs(currentPage - autoHideAnchorPage) >= 2
        if (isCountdownActive && autoHideAnchorChapter >= 0 && movedPastAnchor) {
            isAutoHideRailVisible = false
        }
    }

    LaunchedEffect(latestTrailTimestamp, isCountdownActive, isEligible) {
        if (isCountdownActive && isEligible) {
            delay(ReadingJumpHistory.AUTO_HIDE_TIMEOUT_MS)
            isAutoHideRailVisible = false
        }
    }

    return isAutoHideRailVisible
}

@Composable
private fun ReaderJumpTrailHost(
    uiState: ReaderUiState,
    settings: ReadingSettings,
    chromeMode: ReaderChromeMode,
    isContentReady: Boolean,
    isCoverChapter: Boolean,
    isVerticalWriting: Boolean,
    activeEdgeDragSide: SideEdgeSlot?,
    indicatorColor: Color,
    isMenuOpen: Boolean,
    onNotifyMenuOpen: (Boolean) -> Unit,
    onPruneExpiredHistory: () -> Unit,
    hasJumpBackProvider: () -> Boolean,
    onJumpToAnchor: (Int) -> Unit,
    onMenuOpenChange: (Boolean) -> Unit
) {
    val latestOnNotifyMenuOpen by rememberUpdatedState(onNotifyMenuOpen)
    LaunchedEffect(isMenuOpen) { latestOnNotifyMenuOpen(isMenuOpen) }

    val jumpTrailSide = settings.sideOf(SideEdgeComponent.JumpTrail)
    val isEligible = chromeMode is ReaderChromeMode.Immersive &&
        isContentReady &&
        !isCoverChapter &&
        uiState.canJumpBack &&
        jumpTrailSide != null
    val latestTrailTimestamp = uiState.jumpHistory.firstOrNull()?.lastVisitedAtMs ?: 0L

    val isAutoHideRailVisible = rememberAutoHideJumpRailVisible(
        isEligible = isEligible,
        latestTrailTimestamp = latestTrailTimestamp,
        currentChapterIndex = uiState.currentChapterIndex,
        currentPage = uiState.currentPage,
        displayMode = settings.jumpTrailDisplayMode,
        isMenuOpen = isMenuOpen,
        onCloseMenu = { onMenuOpenChange(false) }
    )

    val showJumpTrailRail = isEligible && activeEdgeDragSide != jumpTrailSide && when (settings.jumpTrailDisplayMode) {
        JumpTrailDisplayMode.AutoHide -> isAutoHideRailVisible
        JumpTrailDisplayMode.Always -> true
    }
    val layout = computeJumpTrailLayout(settings, uiState.totalPages, isVerticalWriting)

    ReaderJumpTrailOverlay(
        railVisible = showJumpTrailRail,
        menuExpanded = isMenuOpen && isEligible,
        anchors = uiState.jumpHistory,
        edgeMarginDp = layout.edgeMarginDp,
        side = layout.side,
        indicatorColor = indicatorColor,
        verticalBias = layout.verticalBias,
        onToggleMenu = {
            if (!isMenuOpen) {
                onPruneExpiredHistory()
                if (hasJumpBackProvider()) onMenuOpenChange(true)
            } else {
                onMenuOpenChange(false)
            }
        },
        onDismissMenu = { onMenuOpenChange(false) },
        onSelectAnchor = { index ->
            onMenuOpenChange(false)
            onJumpToAnchor(index)
        }
    )
}

@Composable
private fun ReaderModalsHost(
    uiState: ReaderUiState,
    adjacentBooksState: ReaderAdjacentBooksState,
    bookmarksFlow: StateFlow<List<Bookmark>>,
    bookProgressMapFlow: StateFlow<Map<Long, ReadingProgress>>,
    chromeMode: ReaderChromeMode,
    currentChapterTitle: String,
    isRtlReading: Boolean?,
    isVerticalWriting: Boolean?,
    activeGalleryAnchor: BookImageAnchor?,
    actions: ReaderModalsActions,
    onClearGalleryAnchor: () -> Unit,
    onChromeEvent: (ChromeEvent) -> Unit,
    onNavigateToCustomCss: () -> Unit,
    onNavigateToFontSettings: () -> Unit
) {
    val settingsSheetState = rememberReaderSettingsSheetState()
    ReaderSettingsSheet(
        visible = chromeMode is ReaderChromeMode.Modal.Settings,
        onDismiss = { onChromeEvent(ChromeEvent.DismissModal) },
        state = settingsSheetState,
        isRtlReading = isRtlReading,
        isVerticalWriting = isVerticalWriting,
        onNavigateToCustomCss = {
            onChromeEvent(ChromeEvent.DismissModal)
            onNavigateToCustomCss()
        },
        onNavigateToFontSettings = {
            onChromeEvent(ChromeEvent.DismissModal)
            onNavigateToFontSettings()
        }
    )

    val navMode = chromeMode as? ReaderChromeMode.Modal.Navigation
    var lastNavTab by rememberSaveable { mutableStateOf(ReaderNavigationTab.Toc) }
    LaunchedEffect(navMode?.tab) {
        navMode?.tab?.let { lastNavTab = it }
    }
    val navBookmarks = if (navMode != null) bookmarksFlow.collectAsState().value else emptyList()
    val navBookProgress = if (navMode != null) bookProgressMapFlow.collectAsState().value else emptyMap()
    ReaderNavigationSheet(
        visible = navMode != null,
        initialTab = navMode?.tab ?: lastNavTab,
        tocTree = uiState.tocTree,
        currentChapterIndex = uiState.currentChapterIndex,
        bookmarks = navBookmarks,
        chapterByteOffsets = uiState.chapterByteOffsets,
        totalBytes = uiState.totalBytes,
        onSelectChapter = actions.onSelectChapter,
        onSelectBookmark = actions.onSelectBookmark,
        onDeleteBookmark = actions.onDeleteBookmark,
        relatedBooks = adjacentBooksState.books,
        currentBookId = uiState.book?.id ?: 0L,
        progressByBookId = navBookProgress,
        onSelectBook = { targetBookId ->
            onChromeEvent(ChromeEvent.ChapterChanged)
            actions.onSelectRelatedBook(targetBookId)
        },
        onDismiss = { onChromeEvent(ChromeEvent.DismissModal) }
    )

    val galleryMode = chromeMode as? ReaderChromeMode.Modal.Gallery
    BookImageViewer(
        preview = galleryMode?.preview,
        bookId = uiState.book?.id ?: 0L,
        book = uiState.book,
        isFirstChapterCover = uiState.isChapterCover(0),
        illustrations = uiState.illustrations,
        currentChapterIndex = uiState.currentChapterIndex,
        currentChapterTitle = currentChapterTitle,
        onLoadImageBytes = actions.onResolveImageBytes,
        onJumpToLocation = { chapterIndex, blockIndex, imagePath ->
            onClearGalleryAnchor()
            onChromeEvent(ChromeEvent.DismissModal)
            actions.onJumpToImageLocation(chapterIndex, blockIndex, imagePath)
        },
        onSearchRemoteCovers = actions.onSearchRemoteCovers,
        onLoadRemotePreviewBytes = actions.onLoadRemotePreviewBytes,
        onApplyCoverFromUri = actions.onApplyCoverFromUri,
        onApplyCoverFromBytes = actions.onApplyCoverFromBytes,
        onApplyCoverFromRemoteCandidate = actions.onApplyCoverFromRemoteCandidate,
        onRestoreOriginalCover = actions.onRestoreOriginalCover,
        initialSourceAnchor = activeGalleryAnchor,
        onDismiss = {
            onClearGalleryAnchor()
            onChromeEvent(ChromeEvent.DismissModal)
        }
    )
}

@Composable
private fun ReaderSelectionToolbarHost(
    chromeMode: ReaderChromeMode,
    isCoverChapter: Boolean,
    canvasBoundsInRoot: Rect,
    currentCharOffset: Int,
    engineController: ReaderEngineHandle?,
    onStartTtsFromAnchor: (blockIndex: Int, charOffset: Int) -> Unit,
    onSearchQuery: (String) -> Unit,
    onChromeEvent: (ChromeEvent) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val density = LocalDensity.current
    val clipboardManager = LocalClipboardManager.current
    val haptics = AperireHaptics.current
    val containerSize = LocalWindowInfo.current.containerSize

    val currentSelection = (chromeMode as? ReaderChromeMode.TextSelection)?.event
    val activeSelectionRect = currentSelection
        ?.takeIf { it.active && !it.isScrolling && !isCoverChapter }
        ?.rect
    var measuredToolbarSize by remember { mutableStateOf(IntSize.Zero) }

    // 缓存最后一次有效选区与锚点，确保退出动画期间工具栏停留在原位平滑收起。
    val lastToolbarCache = remember {
        object {
            var position = SelectionAnchorMath.ToolbarPosition(
                x = 0f,
                y = 0f,
                placement = SelectionAnchorMath.VerticalPlacement.ABOVE
            )
            var selection: ReaderOutboundEvent.TextSelectionChanged? = null
        }
    }

    val toolbarPos = if (activeSelectionRect != null) {
        val absoluteRect = remember(activeSelectionRect, canvasBoundsInRoot) {
            val offset = canvasBoundsInRoot.topLeft
            activeSelectionRect.copy(
                left = activeSelectionRect.left + offset.x,
                top = activeSelectionRect.top + offset.y,
                right = activeSelectionRect.right + offset.x,
                bottom = activeSelectionRect.bottom + offset.y,
                firstLineTop = activeSelectionRect.firstLineTop + offset.y,
                firstLineBottom = activeSelectionRect.firstLineBottom + offset.y,
                lastLineTop = activeSelectionRect.lastLineTop + offset.y,
                lastLineBottom = activeSelectionRect.lastLineBottom + offset.y
            )
        }
        val topInset = WindowInsets.statusBars.getTop(density).toFloat()
        val bottomInset = WindowInsets.navigationBars.getBottom(density).toFloat()
        val toolbarWidthPx = if (measuredToolbarSize.width > 0) {
            measuredToolbarSize.width.toFloat()
        } else {
            with(density) { DEFAULT_SELECTION_TOOLBAR_WIDTH.toPx() }
        }
        val toolbarHeightPx = if (measuredToolbarSize.height > 0) {
            measuredToolbarSize.height.toFloat()
        } else {
            with(density) { DEFAULT_SELECTION_TOOLBAR_HEIGHT.toPx() }
        }

        remember(
            absoluteRect,
            toolbarWidthPx,
            toolbarHeightPx,
            containerSize.width,
            containerSize.height,
            topInset,
            bottomInset
        ) {
            SelectionAnchorMath.calculatePosition(
                selectionRect = absoluteRect,
                toolbarWidthPx = toolbarWidthPx,
                toolbarHeightPx = toolbarHeightPx,
                viewportWidthPx = containerSize.width,
                viewportHeightPx = containerSize.height,
                topSafeInsetPx = topInset,
                bottomSafeInsetPx = bottomInset
            )
        }.also { computed ->
            lastToolbarCache.position = computed
            lastToolbarCache.selection = currentSelection
        }
    } else {
        lastToolbarCache.position
    }

    fun dispatchTextAction(action: (String) -> Unit) {
        val text = (currentSelection ?: lastToolbarCache.selection)?.selectedText.orEmpty()
        action(text)
        onChromeEvent(ChromeEvent.ClearSelection)
        engineController?.clearSelection()
    }

    ReaderSelectionToolbar(
        visible = activeSelectionRect != null,
        position = toolbarPos,
        onCopy = {
            dispatchTextAction { text ->
                clipboardManager.setText(AnnotatedString(text))
                haptics.confirm()
                Toast.makeText(context, resources.getString(R.string.reader_selection_copied_toast), Toast.LENGTH_SHORT).show()
            }
        },
        onReadAloud = {
            val anchor = (currentSelection ?: lastToolbarCache.selection)?.anchor
            engineController?.clearSelection()
            onChromeEvent(ChromeEvent.ClearSelection)
            onStartTtsFromAnchor(anchor?.blockIndex ?: currentCharOffset, anchor?.startOffset ?: 0)
        },
        onSearch = {
            val query = (currentSelection ?: lastToolbarCache.selection)?.selectedText.orEmpty().trim()
            engineController?.clearSelection()
            if (query.isNotEmpty()) {
                onSearchQuery(query)
                onChromeEvent(ChromeEvent.OpenSearch)
            } else {
                onChromeEvent(ChromeEvent.ClearSelection)
            }
        },
        onShare = { dispatchTextAction { ProcessTextHelper.executeShare(context, it) } },
        onWebSearch = { dispatchTextAction { ProcessTextHelper.executeWebSearch(context, it) } },
        onProcessTextAction = { action ->
            dispatchTextAction { ProcessTextHelper.executeProcessText(context, it, action.component) }
        },
        onSizeMeasured = { measuredToolbarSize = it }
    )
}
// endregion

// region 3. Chrome Mode & System Bar Policies
sealed interface ReaderChromeMode {
    data object Immersive : ReaderChromeMode

    data class TextSelection(
        val event: ReaderOutboundEvent.TextSelectionChanged
    ) : ReaderChromeMode

    data class Controls(
        val activePanel: ReaderDockPanel = ReaderDockPanel.Progress
    ) : ReaderChromeMode

    sealed interface Modal : ReaderChromeMode {
        data class Navigation(val tab: ReaderNavigationTab) : Modal
        data object Settings : Modal
        data class Gallery(val preview: BookImagePreview) : Modal
    }

    fun reduce(event: ChromeEvent): ReaderChromeMode = when (event) {
        ChromeEvent.ToggleControls -> when (this) {
            is Immersive, is TextSelection -> Controls()
            is Controls -> if (activePanel != ReaderDockPanel.Progress) Controls(ReaderDockPanel.Progress) else Immersive
            is Modal -> this
        }
        ChromeEvent.DismissControls -> if (this is Controls) Immersive else this
        is ChromeEvent.SelectDockPanel -> if (this is Controls) copy(activePanel = event.panel) else this
        is ChromeEvent.OpenNavigation -> Modal.Navigation(event.tab)
        ChromeEvent.OpenSettings -> Modal.Settings
        is ChromeEvent.OpenGallery -> Modal.Gallery(event.preview)
        ChromeEvent.OpenSearch -> Controls(activePanel = ReaderDockPanel.ActionConfig(ReaderDockAction.Search))
        ChromeEvent.OpenReadAloud -> Controls(activePanel = ReaderDockPanel.ActionConfig(ReaderDockAction.ReadAloud))
        ChromeEvent.DismissModal -> if (this is Modal) Immersive else this
        is ChromeEvent.SelectionChanged -> if (event.event.active) {
            when (this) {
                is Immersive, is TextSelection -> TextSelection(event.event)
                is Controls, is Modal -> this
            }
        } else {
            if (this is TextSelection) Immersive else this
        }
        ChromeEvent.ClearSelection,
        ChromeEvent.ChapterChanged -> if (this is TextSelection) Immersive else this
        ChromeEvent.HandleBack -> when (this) {
            is Immersive, is TextSelection, is Modal -> Immersive
            is Controls -> if (activePanel != ReaderDockPanel.Progress) Controls(ReaderDockPanel.Progress) else Immersive
        }
    }
}

sealed interface ChromeEvent {
    data object ToggleControls : ChromeEvent
    data object DismissControls : ChromeEvent
    data class SelectDockPanel(val panel: ReaderDockPanel) : ChromeEvent
    data class OpenNavigation(val tab: ReaderNavigationTab) : ChromeEvent
    data object OpenSettings : ChromeEvent
    data class OpenGallery(val preview: BookImagePreview) : ChromeEvent
    data object OpenSearch : ChromeEvent
    data object OpenReadAloud : ChromeEvent
    data object DismissModal : ChromeEvent
    data class SelectionChanged(val event: ReaderOutboundEvent.TextSelectionChanged) : ChromeEvent
    data object ClearSelection : ChromeEvent
    data object ChapterChanged : ChromeEvent
    data object HandleBack : ChromeEvent
}

internal sealed interface ReaderSystemBarPolicy {
    data object Restored : ReaderSystemBarPolicy

    data class ImmersiveSynced(
        val barsVisible: Boolean,
        val lightSystemIcons: Boolean,
    ) : ReaderSystemBarPolicy
}

internal data class ReaderSystemBarsState(
    val isParentTransitioning: Boolean = false,
    val isTransitionTargetVisible: Boolean = true,
    val isControlsVisible: Boolean = false,
    val isDarkReadingTheme: Boolean = false,
    val isCoverChapter: Boolean = false,
    val isResumed: Boolean = true,
    val hasWindowFocus: Boolean = true,
    val syncGeneration: Long = 0L,
) {
    val policy: ReaderSystemBarPolicy
        get() = resolveReaderSystemBarPolicy(this)

    val effectiveSyncGeneration: Long
        get() = if (policy is ReaderSystemBarPolicy.ImmersiveSynced) syncGeneration else 0L

    fun onLifecycleResumed(): ReaderSystemBarsState =
        copy(isResumed = true, syncGeneration = syncGeneration + 1L)

    fun onLifecyclePaused(): ReaderSystemBarsState =
        copy(isResumed = false)

    fun onWindowFocusChanged(hasFocus: Boolean): ReaderSystemBarsState =
        if (hasFocus) {
            copy(hasWindowFocus = true, syncGeneration = syncGeneration + 1L)
        } else {
            copy(hasWindowFocus = false)
        }
}
// endregion

// region 4. Fallback & Error Cards
@Composable
private fun OnlineChapterErrorOverlay(
    error: ReaderChapterLoadStatus.Error,
    onRetry: () -> Unit,
    onLogin: (() -> Unit)?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (icon, titleRes, descRes) = when (error.kind) {
        ReaderOnlineErrorKind.AUTH_REQUIRED -> Triple(
            AperireIcons.Lock,
            R.string.reader_online_error_auth_title,
            R.string.reader_online_error_auth_desc,
        )
        ReaderOnlineErrorKind.RATE_LIMITED -> Triple(
            AperireIcons.ErrorOutline,
            R.string.reader_online_error_rate_limit_title,
            R.string.reader_online_error_rate_limit_desc,
        )
        ReaderOnlineErrorKind.NETWORK_ERROR,
        ReaderOnlineErrorKind.UNKNOWN -> Triple(
            AperireIcons.CloudOff,
            R.string.reader_online_error_network_title,
            R.string.reader_online_error_network_desc,
        )
    }

    ReaderErrorStatusCard(
        icon = icon,
        iconTint = MaterialTheme.colorScheme.primary,
        title = stringResource(titleRes),
        description = stringResource(descRes),
        onBack = onBack,
        onRetry = onRetry,
        onLogin = onLogin,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
        modifier = modifier.padding(horizontal = 28.dp).fillMaxWidth()
    )
}

@Composable
private fun ReaderContentFallbackView(
    contentState: BookContentState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onLogin: (() -> Unit)? = null,
) {
    val isEmpty = contentState is BookContentState.Empty
    val titleRes = when (contentState) {
        is BookContentState.Empty -> R.string.reader_empty_book
        is BookContentState.Error -> when (contentState.reason) {
            BookContentErrorReason.NotFound -> R.string.reader_book_not_found
            is BookContentErrorReason.LoadFailed -> R.string.reader_book_load_failed
        }
        BookContentState.Loading, BookContentState.Ready -> return
    }
    val detailMessage = ((contentState as? BookContentState.Error)?.reason as? BookContentErrorReason.LoadFailed)
        ?.message
        ?.takeIf { it.isNotBlank() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        ReaderErrorStatusCard(
            icon = if (isEmpty) AperireIcons.Info else AperireIcons.ErrorOutline,
            iconTint = if (isEmpty) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            title = stringResource(titleRes),
            description = detailMessage,
            onBack = onBack,
            onRetry = onRetry,
            onLogin = onLogin,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 2.dp,
            descriptionMaxLines = 3
        )
    }
}

@Composable
private fun ReaderErrorStatusCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    description: String?,
    onBack: () -> Unit,
    onRetry: (() -> Unit)?,
    onLogin: (() -> Unit)?,
    containerColor: Color,
    tonalElevation: Dp,
    modifier: Modifier = Modifier,
    descriptionMaxLines: Int = Int.MAX_VALUE
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = tonalElevation,
        modifier = modifier.widthIn(max = 360.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = descriptionMaxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onLogin != null) {
                    Button(onClick = onLogin) {
                        Text(text = stringResource(R.string.reader_online_action_login))
                    }
                    if (onRetry != null) {
                        FilledTonalButton(onClick = onRetry) {
                            Text(text = stringResource(R.string.reader_online_action_retry))
                        }
                    } else {
                        TextButton(onClick = onBack) {
                            Text(text = stringResource(R.string.reader_back))
                        }
                    }
                } else if (onRetry != null) {
                    Button(onClick = onRetry) {
                        Text(text = stringResource(R.string.reader_online_action_retry))
                    }
                    TextButton(onClick = onBack) {
                        Text(text = stringResource(R.string.reader_back))
                    }
                } else {
                    Button(onClick = onBack) {
                        Text(text = stringResource(R.string.reader_back))
                    }
                }
            }
            if (onLogin != null && onRetry != null) {
                TextButton(onClick = onBack) {
                    Text(text = stringResource(R.string.reader_back))
                }
            }
        }
    }
}
// endregion

// region 5. Low-Level System Bar & State Savers
private val ReaderChromeModeSaver: Saver<ReaderChromeMode, Any> = listSaver(
    save = { mode ->
        when (mode) {
            is ReaderChromeMode.Immersive,
            is ReaderChromeMode.TextSelection -> listOf("immersive")
            is ReaderChromeMode.Controls -> when (val panel = mode.activePanel) {
                ReaderDockPanel.Progress -> listOf("controls", "progress")
                ReaderDockPanel.MoreActions -> listOf("controls", "more_actions")
                is ReaderDockPanel.ActionConfig -> listOf("controls", "action_config", panel.action.name)
            }
            is ReaderChromeMode.Modal.Navigation -> listOf("navigation", mode.tab.name)
            is ReaderChromeMode.Modal.Settings -> listOf("settings")
            is ReaderChromeMode.Modal.Gallery -> listOf(
                "gallery",
                mode.preview.url,
                mode.preview.alt != null,
                mode.preview.alt.orEmpty(),
                mode.preview.width,
                mode.preview.height
            )
        }
    },
    restore = { saved ->
        when (saved.firstOrNull() as? String) {
            "controls" -> {
                val panel = when (saved.getOrNull(1) as? String) {
                    "more_actions" -> ReaderDockPanel.MoreActions
                    "action_config" -> {
                        val actionName = saved.getOrNull(2) as? String
                        ReaderDockAction.entries.firstOrNull { it.name == actionName }
                            ?.let { ReaderDockPanel.ActionConfig(it) }
                            ?: ReaderDockPanel.Progress
                    }
                    else -> ReaderDockPanel.Progress
                }
                ReaderChromeMode.Controls(activePanel = panel)
            }
            "navigation" -> {
                val tabName = saved.getOrNull(1) as? String
                ReaderNavigationTab.entries.firstOrNull { it.name == tabName }
                    ?.let { ReaderChromeMode.Modal.Navigation(it) }
                    ?: ReaderChromeMode.Immersive
            }
            "settings" -> ReaderChromeMode.Modal.Settings
            "gallery" -> {
                val url = saved.getOrNull(1) as? String
                if (url != null) {
                    val hasAlt = saved.getOrNull(2) as? Boolean ?: false
                    val alt = if (hasAlt) saved.getOrNull(3) as? String else null
                    val width = saved.getOrNull(4) as? Int ?: 0
                    val height = saved.getOrNull(5) as? Int ?: 0
                    ReaderChromeMode.Modal.Gallery(BookImagePreview(url, alt, width, height))
                } else {
                    ReaderChromeMode.Immersive
                }
            }
            else -> ReaderChromeMode.Immersive
        }
    }
)

internal fun resolveReaderSystemBarPolicy(
    state: ReaderSystemBarsState,
): ReaderSystemBarPolicy {
    if (state.isParentTransitioning || !state.isTransitionTargetVisible) {
        return ReaderSystemBarPolicy.Restored
    }
    return ReaderSystemBarPolicy.ImmersiveSynced(
        barsVisible = state.isControlsVisible,
        lightSystemIcons = state.isCoverChapter || state.isDarkReadingTheme,
    )
}

private class SystemBarSyncTracker {
    var lastApplied: Pair<ReaderSystemBarPolicy, Long>? = null
}

private fun applySystemBarPolicy(
    insetsController: WindowInsetsControllerCompat?,
    view: View?,
    policy: ReaderSystemBarPolicy,
    prevLightStatusBars: Boolean,
    prevLightNavBars: Boolean,
) {
    insetsController ?: return
    when (policy) {
        ReaderSystemBarPolicy.Restored -> {
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            insetsController.show(WindowInsetsCompat.Type.systemBars())
            insetsController.isAppearanceLightStatusBars = prevLightStatusBars
            insetsController.isAppearanceLightNavigationBars = prevLightNavBars
            view?.requestApplyInsets()
        }
        is ReaderSystemBarPolicy.ImmersiveSynced -> {
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            if (policy.barsVisible) {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            } else {
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
            }
            val appearanceLightBars = !policy.lightSystemIcons
            insetsController.isAppearanceLightStatusBars = appearanceLightBars
            insetsController.isAppearanceLightNavigationBars = appearanceLightBars
        }
    }
}
// endregion
