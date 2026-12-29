package com.dollchestra.aperire.ui.reader.engine

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import com.dollchestra.aperire.data.repository.BookRepository
import com.dollchestra.aperire.domain.book.Book
import com.dollchestra.aperire.domain.book.BookIllustration
import com.dollchestra.aperire.domain.reader.BookSearchState
import com.dollchestra.aperire.domain.reader.ChapterSeekMode
import com.dollchestra.aperire.domain.reader.ReaderOutboundEvent
import com.dollchestra.aperire.domain.reader.ReaderTapAction
import com.dollchestra.aperire.domain.reader.ReaderTapZoneMath
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.domain.reader.TtsHighlightTarget
import com.dollchestra.aperire.ui.reader.BookContentState
import com.dollchestra.aperire.ui.reader.ReaderUiState

private class BooleanLatch(var latched: Boolean)

interface ReaderEngineHandle {
    fun clearSelection()
    fun locateTtsHighlight(target: TtsHighlightTarget)
    fun seekInChapter(
        progress: Float,
        page: Int = 0,
        mode: ChapterSeekMode = ChapterSeekMode.PREVIEW
    )
}

@Immutable
data class ReaderCanvasState(
    val uiState: ReaderUiState,
    val settings: ReadingSettings,
    val showControls: Boolean,
    val searchState: BookSearchState = BookSearchState(),
    val ttsHighlight: TtsHighlightTarget? = null,
    val ttsAutoFollow: Boolean = true,
    val isTtsPlaying: Boolean = false,
    val onPeekCoverBitmaps: (() -> BookRepository.CoverBitmapBundle?)? = null,
    val onResolveCoverBitmaps: (suspend (reqWidth: Int, reqHeight: Int) -> BookRepository.CoverBitmapBundle?)? = null,
    val onToggleControls: () -> Unit,
    val onTapAction: ((ReaderTapAction) -> Unit)? = null,
    val onDoubleTap: (() -> Unit)? = null,
    val onCoverLongPress: ((coverRectInRoot: Rect?, coverBitmap: ImageBitmap?) -> Unit)? = null,
    val onImageLongPress: ((ReaderOutboundEvent.ImageLongPress) -> Unit)? = null,
    val onPrevChapter: () -> Unit,
    val onNextChapter: () -> Unit,
    val onChapterActivated: ((Int) -> Unit)? = null,
    val onAutoScrollPaused: (() -> Unit)? = null,
    val onAutoScrollPauseState: ((Boolean) -> Unit)? = null,
    val onAutoScrollFinished: (() -> Unit)? = null,
    val prevBook: Book? = null,
    val nextBook: Book? = null,
    val onPrevBook: (() -> Unit)? = null,
    val onNextBook: (() -> Unit)? = null,
    val onSelectChapter: ((Int) -> Unit)? = null,
    val onSelectChapterWithAnchor: ((Int, String?) -> Unit)? = null,
    val onProgressUpdate: (
        chapterIndex: Int,
        charOffset: Int,
        chapterProgress: Float,
        currentPage: Int,
        totalPages: Int,
        epoch: Long,
        snippet: String
    ) -> Unit,
    val onNavigationAck: ((requestId: Long, chapterIndex: Int, success: Boolean, error: String?) -> Unit)? = null,
    val onResolveCurrentProgress: (() -> Pair<Int, Float>)? = null,
    val onChaptersHarvested: ((illustrations: List<BookIllustration>) -> Unit)? = null,
    val onTextSelectionChanged: ((ReaderOutboundEvent.TextSelectionChanged) -> Unit)? = null,
    val onBindController: ((ReaderEngineHandle) -> Unit)? = null,
    val onCanvasBoundsChanged: ((Rect) -> Unit)? = null,
) {
    val pullPrevBook: Book?
        get() = prevBook.takeIf { settings.pullToSwitchBook }

    val pullNextBook: Book?
        get() = nextBook.takeIf { settings.pullToSwitchBook }
}

@Composable
fun ReaderCanvas(
    state: ReaderCanvasState,
    modifier: Modifier = Modifier,
    isOpeningAsCover: Boolean = false,
    coverBlurAlphaProvider: () -> Float = { 1f },
    isCoverFlightActive: Boolean = false,
    onWebEngineReady: () -> Unit = {},
    pageWrapper: @Composable (@Composable () -> Unit) -> Unit = { it() },
) {
    val contentState = state.uiState.contentState
    if (contentState is BookContentState.Empty || contentState is BookContentState.Error) return
    val book = state.uiState.book
    if (book == null) {
        if (isOpeningAsCover) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = coverBlurAlphaProvider().coerceIn(0f, 1f) }
                    .background(Color.Black.copy(alpha = 0.65f))
            )
        }
        return
    }
    val isLoading = contentState is BookContentState.Loading
    val hasChapters = state.uiState.chapters.isNotEmpty()
    val isCover = if (hasChapters) state.uiState.isCurrentChapterCover else isOpeningAsCover
    if (!hasChapters && !isCover) return
    if (isLoading && !isCover) return

    val sessionKey = book.bookUuid.ifBlank { book.id.toString() }
    val dampedPullController = remember(sessionKey) { DampedPullController() }
    LaunchedEffect(state.uiState.currentChapterIndex, state.settings.pageMode, isCover) {
        dampedPullController.reset()
    }

    // 封面飞书结束后当帧直出挂载底层 WebView 静默就绪；封面盖在上方时保持 0.01f 避免 HWUI 节流 rAF。
    val webMountedLatch = remember(sessionKey) { BooleanLatch(!isCover) }
    val shouldMountWeb = hasChapters && (webMountedLatch.latched || !isCover || (!isLoading && !isCoverFlightActive))
    if (shouldMountWeb) {
        webMountedLatch.latched = true
    }

    var isCoverOverlayMounted by remember(sessionKey) { mutableStateOf(isCover) }
    val isCoverOverlayActive = isCover || isCoverOverlayMounted

    Box(modifier = modifier.fillMaxSize()) {
        pageWrapper {
            if (shouldMountWeb) {
                // 仅封面盖在上方时用 0.01f 离屏层避免 HWUI 节流 rAF；正文阅读期间不挂
                // 常驻 graphicsLayer，让 WebView 直接参与窗口合成，避免整页被额外合成层包住。
                val webCanvasModifier = remember(isCover) {
                    if (isCover) {
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0.01f }
                    } else {
                        Modifier.fillMaxSize()
                    }
                }
                ReaderWebCanvas(
                    state = state,
                    dampedPullController = dampedPullController,
                    isCoverOverlayActive = isCoverOverlayActive,
                    onEngineReady = onWebEngineReady,
                    modifier = webCanvasModifier,
                )
            }
        }

        AnimatedVisibility(
            visible = isCover,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(durationMillis = 200, easing = FastOutSlowInEasing)),
        ) {
            DisposableEffect(Unit) {
                isCoverOverlayMounted = true
                onDispose { isCoverOverlayMounted = false }
            }
            ReaderCoverCanvas(
                book = book,
                settings = state.settings,
                dampedPullController = dampedPullController,
                isInteractive = isCover && hasChapters,
                hasNextChapter = state.uiState.chapters.size > 1,
                prevBook = state.pullPrevBook,
                nextBook = state.pullNextBook,
                onPeekCoverBitmaps = state.onPeekCoverBitmaps,
                onResolveCoverBitmaps = state.onResolveCoverBitmaps,
                onToggleControls = state.onToggleControls,
                onTapAction = state.onTapAction,
                onDoubleTap = state.onDoubleTap,
                onLongPress = state.onCoverLongPress,
                onNextChapter = state.onNextChapter,
                onPrevChapter = state.onPrevChapter,
                onPrevBook = state.onPrevBook,
                onNextBook = state.onNextBook,
                coverBlurAlphaProvider = coverBlurAlphaProvider,
                isCoverFlightActive = isCoverFlightActive,
                modifier = Modifier.fillMaxSize(),
            )
        }

        DampedPullOverlay(controller = dampedPullController)
    }
}

fun resolveTapAction(
    offset: Offset,
    size: IntSize,
    settings: ReadingSettings,
    isRtl: Boolean = false,
): ReaderTapAction {
    if (!settings.tapSidesToTurn || size.width <= 0 || size.height <= 0) {
        return ReaderTapAction.ToggleControls
    }
    return ReaderTapZoneMath.resolveTapAction(
        fractionX = offset.x / size.width,
        fractionY = offset.y / size.height,
        layout = settings.tapZoneLayout,
        tapSidesToTurn = settings.tapSidesToTurn,
        swapTapZones = settings.swapTapZones,
        oneHandedMode = settings.oneHandedMode,
        isRtl = isRtl,
        customGridX1 = settings.customTapGridX1,
        customGridX2 = settings.customTapGridX2,
        customGridY1 = settings.customTapGridY1,
        customGridY2 = settings.customTapGridY2,
        customGridActions = settings.customTapGridActions,
    )
}
