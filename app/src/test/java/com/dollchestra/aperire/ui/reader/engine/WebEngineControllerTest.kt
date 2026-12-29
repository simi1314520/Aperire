package com.dollchestra.aperire.ui.reader.engine

import com.dollchestra.aperire.domain.book.Chapter
import com.dollchestra.aperire.domain.reader.EpubSliceMapper
import com.dollchestra.aperire.domain.reader.HapticFeedbackType
import com.dollchestra.aperire.domain.reader.NavigationDirection
import com.dollchestra.aperire.domain.reader.READER_VIRTUAL_ORIGIN
import com.dollchestra.aperire.domain.reader.ReaderInboundCommand
import com.dollchestra.aperire.domain.reader.ReaderOutboundEvent
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.ui.reader.ReaderUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebEngineControllerTest {

    private class RecordingTransport : WebViewTransport {
        val loadedUrls = mutableListOf<String>()
        val sentCommands = mutableListOf<ReaderInboundCommand>()
        override var isSelectionActive: Boolean = false
        var lastAtFirstPage: Boolean? = null
        var lastAtLastPage: Boolean? = null
        val boundaryUpdates = mutableListOf<Pair<Boolean, Boolean>>()

        override fun loadUrl(url: String) {
            loadedUrls.add(url)
        }

        override fun sendCommand(command: ReaderInboundCommand) {
            sentCommands.add(command)
        }

        override fun updateBoundaryState(isAtFirstPage: Boolean, isAtLastPage: Boolean) {
            lastAtFirstPage = isAtFirstPage
            lastAtLastPage = isAtLastPage
            boundaryUpdates.add(isAtFirstPage to isAtLastPage)
        }
    }

    private data class AckRecord(
        val requestId: Long,
        val chapterIndex: Int,
        val success: Boolean,
        val error: String?
    )

    private fun sampleChapters(): List<Chapter> = listOf(
        Chapter(bookId = 1, index = 0, title = "Cover", resourcePath = "cover.xhtml"),
        Chapter(bookId = 1, index = 1, title = "Chapter 1", resourcePath = "text/ch1.xhtml"),
        Chapter(bookId = 1, index = 2, title = "Chapter 2", resourcePath = "text/ch2.xhtml"),
        Chapter(bookId = 1, index = 3, title = "Chapter 3", resourcePath = "text/ch3.xhtml")
    )

    private fun createTestController(
        onNavigationAck: ((Long, Int, Boolean, String?) -> Unit)? = null,
        onProgressUpdate: ((Int, Int, Float, Int, Int, Long, String) -> Unit)? = null,
        onToggleControls: () -> Unit = {},
        onDoubleTap: (() -> Unit)? = null,
        onImageLongPress: ((ReaderOutboundEvent.ImageLongPress) -> Unit)? = null,
        onPrevChapter: () -> Unit = {},
        onNextChapter: () -> Unit = {},
        onChapterActivated: ((Int) -> Unit)? = null,
        onAutoScrollFinished: (() -> Unit)? = null,
        onHaptic: (String) -> Unit = {},
        onTextSelectionChanged: ((ReaderOutboundEvent.TextSelectionChanged) -> Unit)? = null
    ): WebEngineController {
        val controller = WebEngineController()
        val mockState = ReaderCanvasState(
            uiState = ReaderUiState(),
            settings = ReadingSettings(),
            showControls = false,
            onToggleControls = onToggleControls,
            onDoubleTap = onDoubleTap,
            onImageLongPress = onImageLongPress,
            onPrevChapter = onPrevChapter,
            onNextChapter = onNextChapter,
            onChapterActivated = onChapterActivated,
            onAutoScrollFinished = onAutoScrollFinished,
            onProgressUpdate = onProgressUpdate ?: { _, _, _, _, _, _, _ -> },
            onNavigationAck = onNavigationAck,
            onTextSelectionChanged = onTextSelectionChanged
        )
        controller.bindHost(object : WebHostBridge {
            override val state: ReaderCanvasState = mockState
            override fun onHaptic(type: String) = onHaptic(type)
        })
        return controller
    }

    private fun bootToReady(
        controller: WebEngineController,
        transport: RecordingTransport,
        chapter: Chapter,
        chapters: List<Chapter>,
        bookUuid: String = BOOK_UUID,
        seekRequestId: Long = 0L
    ): WebEnginePhase.Ready {
        controller.attachTransport(transport)
        controller.onChapterChanged(
            bookUuid = bookUuid,
            chapter = chapter,
            chapters = chapters,
            seekRequestId = seekRequestId,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        return controller.currentPhase as WebEnginePhase.Ready
    }

    @Test
    fun testNavigationAckEventRoutingAndReadyUpdate() {
        var ackRequestId = 0L
        var ackChapterIndex = -1
        var ackSuccess = false
        val controller = createTestController(
            onNavigationAck = { reqId, chIdx, success, _ ->
                ackRequestId = reqId
                ackChapterIndex = chIdx
                ackSuccess = success
            }
        )
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        bootToReady(controller, transport, chapters[1], chapters)

        controller.handleOutboundEvent(ReaderOutboundEvent.NavigationAck(requestId = 42L, chapterIndex = 3))

        assertEquals(42L, ackRequestId)
        assertEquals(3, ackChapterIndex)
        assertTrue(ackSuccess)
        val ready = controller.currentPhase as WebEnginePhase.Ready
        assertEquals(3, ready.activeChapterIndex)
    }

    @Test
    fun testChapterActivatedAndAutoScrollFinishedRouting() {
        var activatedChapter = -1
        var finishedCount = 0
        val controller = createTestController(
            onChapterActivated = { activatedChapter = it },
            onAutoScrollFinished = { finishedCount += 1 }
        )
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        bootToReady(controller, transport, chapters[1], chapters)

        controller.handleOutboundEvent(ReaderOutboundEvent.ChapterActivated(chapterIndex = 2))

        assertEquals(2, activatedChapter)
        val ready = controller.currentPhase as WebEnginePhase.Ready
        assertEquals(2, ready.activeChapterIndex)

        controller.handleOutboundEvent(ReaderOutboundEvent.AutoScrollFinished)
        assertEquals(1, finishedCount)
    }

    @Test
    fun testNavigationAckFailurePreservesActiveChapterIndex() {
        var ackRequestId = 0L
        var ackChapterIndex = -1
        var ackSuccess = true
        val controller = createTestController(
            onNavigationAck = { reqId, chIdx, success, _ ->
                ackRequestId = reqId
                ackChapterIndex = chIdx
                ackSuccess = success
            }
        )
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        bootToReady(controller, transport, chapters[2], chapters)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.NavigationAck(
                requestId = 43L,
                chapterIndex = 3,
                success = false,
                error = "Chapter entry load failed"
            )
        )

        assertEquals(43L, ackRequestId)
        assertEquals(3, ackChapterIndex)
        assertFalse(ackSuccess)
        val ready = controller.currentPhase as WebEnginePhase.Ready
        assertEquals(2, ready.activeChapterIndex)
    }

    @Test
    fun testProgressChangedEventRoutingAndUpdatesReadyChapterIndex() {
        var progressChapter = -1
        var progressBlock = -1
        var progressVal = 0f
        var curPage = 0
        var totPage = 0
        var progressEpoch = -1L
        var progressSnippet = ""

        val controller = createTestController(
            onProgressUpdate = { chIdx, blkIdx, prog, cur, tot, epoch, snippet ->
                progressChapter = chIdx
                progressBlock = blkIdx
                progressVal = prog
                curPage = cur
                totPage = tot
                progressEpoch = epoch
                progressSnippet = snippet
            }
        )
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        bootToReady(controller, transport, chapters[1], chapters)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 88L,
                chapterIndex = 3,
                blockIndex = 10,
                progress = 0.65f,
                currentPage = 4,
                totalPages = 15,
                snippet = "Sample visible line"
            )
        )

        assertEquals(88L, progressEpoch)
        assertEquals("Sample visible line", progressSnippet)
        assertEquals(3, progressChapter)
        assertEquals(10, progressBlock)
        assertEquals(0.65f, progressVal, 0.0001f)
        assertEquals(4, curPage)
        assertEquals(15, totPage)
        assertEquals(3, (controller.currentPhase as WebEnginePhase.Ready).activeChapterIndex)
    }

    @Test
    fun testSimpleOutboundEventRouting() {
        var controlsToggled = false
        var doubleTapped = false
        var clickedUrl = ""
        var clickedAlt: String? = null
        var clickedWidth = 0
        var clickedHeight = 0
        var hapticType = ""

        val controller = createTestController(
            onToggleControls = { controlsToggled = true },
            onDoubleTap = { doubleTapped = true },
            onImageLongPress = { event ->
                clickedUrl = event.url
                clickedAlt = event.alt
                clickedWidth = event.width
                clickedHeight = event.height
            },
            onHaptic = { hapticType = it }
        )

        controller.handleOutboundEvent(ReaderOutboundEvent.TapCenter)
        controller.handleOutboundEvent(ReaderOutboundEvent.DoubleTap)
        controller.handleOutboundEvent(
            ReaderOutboundEvent.ImageLongPress(
                url = "https://reader.aperire.local/books/test/cover.jpg",
                alt = "Alt text",
                width = 600,
                height = 800
            )
        )
        controller.handleOutboundEvent(ReaderOutboundEvent.Haptic(type = HapticFeedbackType.TURN))

        assertTrue(controlsToggled)
        assertTrue(doubleTapped)
        assertEquals("https://reader.aperire.local/books/test/cover.jpg", clickedUrl)
        assertEquals("Alt text", clickedAlt)
        assertEquals(600, clickedWidth)
        assertEquals(800, clickedHeight)
        assertEquals("turn", hapticType)
    }

    @Test
    fun testPageFinishedShellUrlMatching() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.attachTransport(transport)
        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 0L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        assertFalse(controller.isReady)

        controller.onPageFinished("about:blank", READER_VIRTUAL_ORIGIN)
        assertFalse(controller.isReady)

        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        assertTrue(controller.isReady)
    }

    @Test
    fun testWarmPoolHitSkipsLoadUrlAndDispatchesConfigureBookImmediately() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.seedSettingsSnapshot(
            settings = ReadingSettings(),
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )

        controller.attachTransport(
            transport = transport,
            isPageFinished = true,
            isInitReady = true,
            isShellLoading = true
        )
        assertTrue(controller.isReady)
        assertTrue(transport.loadedUrls.isEmpty())

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 10L,
            initialProgress = 0.25f,
            initialCharOffset = 40
        )

        assertTrue(transport.loadedUrls.isEmpty())
        val cfgIdx = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.ConfigureBook }
        val navIdx = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.Navigate }
        assertTrue(cfgIdx >= 0)
        assertTrue(navIdx > cfgIdx)
        val cfg = transport.sentCommands[cfgIdx] as ReaderInboundCommand.ConfigureBook
        assertEquals(BOOK_UUID, cfg.bookUuid)
        assertEquals(4, cfg.totalChapters)
        val nav = transport.sentCommands[navIdx] as ReaderInboundCommand.Navigate
        assertEquals(10L, nav.requestId)
        assertEquals(1, nav.chapterIndex)
        assertEquals(BookAssetProvider.buildChapterUrl(BOOK_UUID, chapters[1]), nav.url)
    }

    @Test
    fun testInFlightPoolShellWaitsForRemainingSignalWithoutReloading() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()

        controller.attachTransport(
            transport = transport,
            isPageFinished = false,
            isInitReady = true,
            isShellLoading = true
        )
        assertTrue(controller.currentPhase is WebEnginePhase.LoadingDocument)
        assertTrue(transport.loadedUrls.isEmpty())

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 15L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertTrue("Must not re-trigger loadUrl when pooled shell is already loading", transport.loadedUrls.isEmpty())
        assertTrue(transport.sentCommands.isEmpty())

        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        assertTrue(controller.isReady)
        val cfgIdx = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.ConfigureBook }
        val navIdx = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.Navigate }
        assertTrue(cfgIdx >= 0)
        assertTrue(navIdx > cfgIdx)
    }

    @Test
    fun testCoverChapterSeekAcksSuccessImmediately() {
        var ackRequestId = 0L
        var ackChapterIndex = -1
        var ackSuccess = false
        val controller = createTestController(
            onNavigationAck = { reqId, chIdx, success, _ ->
                ackRequestId = reqId
                ackChapterIndex = chIdx
                ackSuccess = success
            }
        )
        val chapters = sampleChapters()

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[0],
            chapters = chapters,
            seekRequestId = 999L,
            initialProgress = 0f,
            initialCharOffset = 0
        )

        assertEquals(999L, ackRequestId)
        assertEquals(0, ackChapterIndex)
        assertTrue(ackSuccess)
        assertNull((controller.currentPhase as WebEnginePhase.Detached).pendingDispatch)
    }

    @Test
    fun testDetachedBuffersPendingDispatchAndFlushesOnAttach() {
        val controller = WebEngineController()
        val chapters = sampleChapters()

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 123L,
            initialProgress = 0.5f,
            initialCharOffset = 42
        )

        val detached = controller.currentPhase as WebEnginePhase.Detached
        val pending = detached.pendingDispatch
        assertNotNull(pending)
        assertEquals(1, pending!!.chapter.index)
        assertEquals(123L, pending.seekRequestId)

        val transport = RecordingTransport()
        controller.attachTransport(transport)

        assertEquals(listOf(ReaderAssetCache.SHELL_URL), transport.loadedUrls)
        val loading = controller.currentPhase as WebEnginePhase.LoadingDocument
        assertEquals(1, loading.chapterIndex)
    }

    @Test
    fun testInitReadyBeforePageFinishedFollowedByFastSeekQueuesAndFlushesTopologically() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        val initialSettings = ReadingSettings()
        controller.seedSettingsSnapshot(
            settings = initialSettings,
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        controller.attachTransport(transport)

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 1L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        val gen1 = (controller.currentPhase as WebEnginePhase.LoadingDocument).generation
        assertEquals(listOf(ReaderAssetCache.SHELL_URL), transport.loadedUrls)

        // InitReady arrives from DOMContentLoaded before onPageFinished: still LoadingDocument.
        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        val stillLoadingGen1 = controller.currentPhase as WebEnginePhase.LoadingDocument
        assertTrue(stillLoadingGen1.isInitReady)
        assertFalse(stillLoadingGen1.isPageFinished)
        assertFalse(controller.isReady)

        // Fast seek while shell is loading updates pendingNavigate without re-loading shellUrl.
        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[2],
            chapters = chapters,
            seekRequestId = 2L,
            initialProgress = 0f,
            initialCharOffset = 0
        )

        val loadingAfterSeek = controller.currentPhase as WebEnginePhase.LoadingDocument
        assertEquals(gen1, loadingAfterSeek.generation)
        assertEquals(2, loadingAfterSeek.pendingNavigate?.chapter?.index)
        assertEquals(listOf(ReaderAssetCache.SHELL_URL), transport.loadedUrls)
        assertTrue("No commands may be sent while loading", transport.sentCommands.isEmpty())

        // Queue turn page, settings update, and seek to ch2 progress 0.6 while shell is loading.
        controller.turnPage(forward = true)
        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[2],
            chapters = chapters,
            seekRequestId = 3L,
            initialProgress = 0.6f,
            initialCharOffset = 100
        )
        val updatedSettings = initialSettings.copy(fontSizeSp = initialSettings.fontSizeSp + 2f)
        controller.dispatchSettings(
            settings = updatedSettings,
            bgHex = "#111111",
            fgHex = "#eeeeee",
            isDark = true
        )
        controller.turnPage(forward = true)
        assertTrue("Commands must queue until shell reaches Ready", transport.sentCommands.isEmpty())

        // onPageFinished completes handshake and flushes ConfigureBook -> Settings -> Navigate -> TurnPage.
        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        val ready = controller.currentPhase as WebEnginePhase.Ready
        assertEquals(gen1, ready.generation)
        assertEquals(2, ready.activeChapterIndex)

        assertTrue(transport.sentCommands.isNotEmpty())
        val cfgIndex = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.ConfigureBook }
        val navIndex = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.Navigate }
        val turnIndex = transport.sentCommands.indexOfFirst { it is ReaderInboundCommand.TurnPage }
        assertTrue(cfgIndex == 0)
        assertTrue(navIndex > cfgIndex)
        assertTrue(turnIndex > navIndex)
        assertTrue(
            transport.sentCommands.subList(cfgIndex + 1, navIndex).all {
                it is ReaderInboundCommand.ApplyPalette ||
                    it is ReaderInboundCommand.ApplyTypography ||
                    it is ReaderInboundCommand.SetPageMode ||
                    it is ReaderInboundCommand.UpdateGestures ||
                    it is ReaderInboundCommand.ApplyCustomCss
            }
        )
        val flushedNav = transport.sentCommands[navIndex] as ReaderInboundCommand.Navigate
        assertEquals(3L, flushedNav.requestId)
        assertEquals(0.6f, flushedNav.initialProgress, 0.0001f)
    }

    @Test
    fun testNavigationAckAloneDoesNotPromoteLoadingDocumentToReady() {
        var ackReceived = false
        val controller = createTestController(
            onNavigationAck = { _, _, success, _ -> ackReceived = success }
        )
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.attachTransport(transport)

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 1001L,
            initialProgress = 0f,
            initialCharOffset = 0
        )

        controller.handleOutboundEvent(
            ReaderOutboundEvent.NavigationAck(requestId = 1001L, chapterIndex = 1, success = true)
        )

        assertTrue(ackReceived)
        assertFalse(controller.isReady)
        assertTrue(controller.currentPhase is WebEnginePhase.LoadingDocument)
    }

    @Test
    fun testMainFrameErrorTransitionsToAwaitingLoadAndNextSeekReloadsCleanly() {
        val acks = mutableListOf<AckRecord>()
        val controller = createTestController(
            onNavigationAck = { reqId, chIdx, success, error ->
                acks.add(AckRecord(reqId, chIdx, success, error))
            }
        )
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.attachTransport(transport)

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 20L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 22L,
            initialProgress = 0.4f,
            initialCharOffset = 50
        )
        assertEquals(20L, (controller.currentPhase as WebEnginePhase.LoadingDocument).initialSeekRequestId)

        controller.onMainFrameError(ReaderAssetCache.SHELL_URL)

        assertTrue(controller.currentPhase is WebEnginePhase.AwaitingLoad)
        assertFalse(controller.isReady)
        assertEquals(2, acks.size)
        assertEquals(AckRecord(20L, 1, false, acks[0].error), acks[0])
        assertEquals(AckRecord(22L, 1, false, acks[1].error), acks[1])
        assertNotNull(acks[0].error)

        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        assertFalse(controller.isReady)
        assertTrue(controller.currentPhase is WebEnginePhase.AwaitingLoad)

        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 21L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertEquals(
            listOf(ReaderAssetCache.SHELL_URL, ReaderAssetCache.SHELL_URL),
            transport.loadedUrls
        )
        assertTrue(transport.sentCommands.none { it is ReaderInboundCommand.Navigate })
    }

    @Test
    fun testRecoverFromFailureOnLoadingDocumentVsReadySpaStall() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.attachTransport(transport)

        // Case 1: initial shell load stalled before Ready -> resync recovery must force clean loadUrl.
        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 30L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        val stalledGen = (controller.currentPhase as WebEnginePhase.LoadingDocument).generation
        controller.recoverFromFailure(fallbackChapterIndex = 1)
        assertTrue(controller.currentPhase is WebEnginePhase.AwaitingLoad)

        // Late events from stalled generation must be ignored.
        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        assertFalse(controller.isReady)

        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 31L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        val reloaded = controller.currentPhase as WebEnginePhase.LoadingDocument
        assertTrue(reloaded.generation > stalledGen)
        assertEquals(2, transport.loadedUrls.size)
        assertTrue(transport.sentCommands.isEmpty())

        // Finish loading shell into Ready.
        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        assertTrue(controller.isReady)

        // Case 2: Ready SPA stall with forceReload=false stays Ready and issues SPA Navigate.
        controller.recoverFromFailure(fallbackChapterIndex = 2, forceReload = false)
        assertTrue(controller.isReady)
        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[3],
            chapters = chapters,
            seekRequestId = 32L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertEquals(2, transport.loadedUrls.size)
        val spaNav = transport.sentCommands.last() as ReaderInboundCommand.Navigate
        assertEquals(NavigationDirection.NEXT, spaNav.direction)
        assertEquals(3, spaNav.chapterIndex)

        // Case 3: Ready with forceReload=true drops back to AwaitingLoad and triggers loadUrl on next seek.
        controller.recoverFromFailure(fallbackChapterIndex = 2, forceReload = true)
        assertTrue(controller.currentPhase is WebEnginePhase.AwaitingLoad)
        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[2],
            chapters = chapters,
            seekRequestId = 33L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertEquals(3, transport.loadedUrls.size)
        assertEquals(ReaderAssetCache.SHELL_URL, transport.loadedUrls.last())
    }

    @Test
    fun testDetachResetsReadyStateAndClearsCommandSnapshots() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.seedSettingsSnapshot(
            settings = ReadingSettings(),
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        bootToReady(controller, transport, chapters[1], chapters)
        assertTrue(controller.isReady)

        controller.detachWebView()
        assertFalse(controller.isReady)
        val detached = controller.currentPhase as WebEnginePhase.Detached
        assertEquals(1, detached.lastKnownChapterIndex)
        assertNull(controller.lastPaletteCommand)
        assertNull(controller.lastTypographyCommand)
        assertNull(controller.lastPageModeCommand)
        assertNull(controller.lastGesturesCommand)
    }

    @Test
    fun testSeededSnapshotComputesIdenticalCommands() {
        val controller = WebEngineController()
        val settings = ReadingSettings()
        val bgHex = "#ffffff"
        val fgHex = "#000000"
        val isDark = false

        controller.seedSettingsSnapshot(
            settings = settings,
            bgHex = bgHex,
            fgHex = fgHex,
            isDark = isDark
        )

        assertEquals(
            EpubSliceMapper.createPaletteCommand(bgHex, fgHex, isDark),
            controller.lastPaletteCommand
        )
        assertEquals(
            EpubSliceMapper.createTypographyCommand(settings),
            controller.lastTypographyCommand
        )
        assertEquals(
            EpubSliceMapper.createPageModeCommand(settings),
            controller.lastPageModeCommand
        )
        assertEquals(
            EpubSliceMapper.createGesturesCommand(settings),
            controller.lastGesturesCommand
        )
    }

    @Test
    fun testRecoverFromFailureInDetachedClearsPendingDispatchAndCommands() {
        val controller = WebEngineController()
        val chapters = sampleChapters()
        controller.dispatchSettings(
            settings = ReadingSettings(),
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false,
            force = true
        )
        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 123L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        val beforeRecover = controller.currentPhase as WebEnginePhase.Detached
        assertTrue(beforeRecover.queuedCommands.isNotEmpty())
        assertNotNull(beforeRecover.pendingDispatch)

        controller.recoverFromFailure(fallbackChapterIndex = 1)
        val afterRecover = controller.currentPhase as WebEnginePhase.Detached
        assertEquals(1, afterRecover.lastKnownChapterIndex)
        assertTrue(afterRecover.queuedCommands.isEmpty())
        assertNull(afterRecover.pendingDispatch)
    }

    @Test
    fun testBoundaryStateDrivenSolelyByControllerAcrossSingleAndMultiPageChapters() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        val settings = ReadingSettings()
        controller.seedSettingsSnapshot(
            settings = settings,
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )

        bootToReady(controller, transport, chapters[1], chapters)
        assertEquals(listOf(true to false), transport.boundaryUpdates)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 1L,
                chapterIndex = 1,
                blockIndex = 0,
                progress = 0f,
                currentPage = 1,
                totalPages = 1
            )
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        controller.dispatchSettings(
            settings = settings,
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 20L,
            initialProgress = 1f,
            initialCharOffset = Int.MAX_VALUE
        )
        assertEquals(false, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 2L,
                chapterIndex = 1,
                blockIndex = 0,
                progress = 0f,
                currentPage = 1,
                totalPages = 1
            )
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[2],
            chapters = chapters,
            seekRequestId = 21L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(false, transport.lastAtLastPage)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 3L,
                chapterIndex = 2,
                blockIndex = 0,
                progress = 0f,
                currentPage = 1,
                totalPages = 3
            )
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(false, transport.lastAtLastPage)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 4L,
                chapterIndex = 2,
                blockIndex = 5,
                progress = 0.5f,
                currentPage = 2,
                totalPages = 3
            )
        )
        assertEquals(false, transport.lastAtFirstPage)
        assertEquals(false, transport.lastAtLastPage)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 5L,
                chapterIndex = 2,
                blockIndex = 10,
                progress = 1f,
                currentPage = 3,
                totalPages = 3
            )
        )
        assertEquals(false, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        assertEquals(
            listOf(
                true to false,
                true to true,
                false to true,
                true to true,
                true to false,
                true to false,
                false to false,
                false to true
            ),
            transport.boundaryUpdates
        )
    }

    @Test
    fun testPendingNavigateFlushInCompleteLoadingIfReadySyncsBoundaryState() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        controller.attachTransport(transport)

        controller.onChapterChanged(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 50L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(false, transport.lastAtLastPage)

        controller.performSeek(
            bookUuid = BOOK_UUID,
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 51L,
            initialProgress = 1f,
            initialCharOffset = Int.MAX_VALUE
        )
        assertEquals(false, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        controller.handleOutboundEvent(ReaderOutboundEvent.InitReady)
        controller.onPageFinished(ReaderAssetCache.SHELL_URL, READER_VIRTUAL_ORIGIN)
        assertTrue(controller.isReady)
        assertEquals(false, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)

        controller.handleOutboundEvent(
            ReaderOutboundEvent.ProgressChanged(
                epoch = 10L,
                chapterIndex = 1,
                blockIndex = 0,
                progress = 0f,
                currentPage = 1,
                totalPages = 1
            )
        )
        assertEquals(true, transport.lastAtFirstPage)
        assertEquals(true, transport.lastAtLastPage)
    }

    @Test
    fun testStageReadyTracksPaintedBookUuidAndResetsOnBookSwitchOrDetach() {
        val controller = createTestController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        bootToReady(controller, transport, chapters[1], chapters, bookUuid = BOOK_UUID)

        assertNull(controller.paintedBookUuid.value)

        controller.handleOutboundEvent(ReaderOutboundEvent.StageReady(chapterIndex = 1, bookUuid = BOOK_UUID))
        assertEquals(BOOK_UUID, controller.paintedBookUuid.value)

        controller.performSeek(
            bookUuid = "book-2",
            chapter = chapters[1],
            chapters = chapters,
            seekRequestId = 0L,
            initialProgress = 0f,
            initialCharOffset = 0
        )
        assertNull(controller.paintedBookUuid.value)

        controller.handleOutboundEvent(ReaderOutboundEvent.StageReady(chapterIndex = 1, bookUuid = "book-2"))
        assertEquals("book-2", controller.paintedBookUuid.value)

        controller.detachWebView()
        assertNull(controller.paintedBookUuid.value)
    }

    @Test
    fun testInitialEmptySearchAndTtsHighlightsSkipRedundantIpc() {
        val controller = createTestController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        bootToReady(controller, transport, chapters[1], chapters)
        transport.sentCommands.clear()

        controller.setSearchHighlights("", -1, -1, 0, -1)
        controller.setTtsHighlight(-1, -1, 0, 0, false)
        assertTrue(transport.sentCommands.isEmpty())

        controller.setSearchHighlights("hello", 1, 2, 0, 0)
        assertEquals(1, transport.sentCommands.size)
        controller.setSearchHighlights("", -1, -1, 0, -1)
        assertEquals(2, transport.sentCommands.size)
    }

    @Test
    fun testVisualStyleSignatureTracksVisualChangesAndIgnoresGestureOnlyChanges() {
        val controller = createTestController()
        val transport = RecordingTransport()
        val chapters = sampleChapters()
        val baseSettings = ReadingSettings()
        controller.seedSettingsSnapshot(
            settings = baseSettings,
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        bootToReady(controller, transport, chapters[1], chapters)

        val initialSig = controller.visualStyleSignature.value

        controller.dispatchSettings(
            settings = baseSettings.copy(tapSidesToTurn = !baseSettings.tapSidesToTurn),
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        assertEquals(initialSig, controller.visualStyleSignature.value)

        controller.dispatchSettings(
            settings = baseSettings.copy(darkImageMode = com.dollchestra.aperire.domain.reader.DarkImageMode.DeepDimmed),
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        val afterVisualChange = controller.visualStyleSignature.value
        assertNotEquals(initialSig, afterVisualChange)

        controller.setSearchHighlights("keyword", 1, 0, 0, 0)
        val afterSearch = controller.visualStyleSignature.value
        assertNotEquals(afterVisualChange, afterSearch)

        controller.setTtsHighlight(1, 0, 0, 5, autoScroll = true)
        assertNotEquals(afterSearch, controller.visualStyleSignature.value)
    }

    @Test
    fun testWarmPoolHitDispatchesStyleDiffWhenSeededSettingsDifferFromPoolSnapshot() {
        val controller = WebEngineController()
        val transport = RecordingTransport()
        val baseSettings = ReadingSettings(fontSizeSp = 18f)
        val targetSettings = ReadingSettings(fontSizeSp = 22f)
        val pooledSnapshot = WarmedShellStyleSnapshot.from(
            settings = baseSettings,
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false,
            resolvedLayout = com.dollchestra.aperire.domain.reader.ResolvedWritingLayout.HORIZONTAL_LTR
        )

        controller.seedSettingsSnapshot(
            settings = targetSettings,
            bgHex = "#ffffff",
            fgHex = "#000000",
            isDark = false
        )
        controller.attachTransport(
            transport = transport,
            isPageFinished = true,
            isInitReady = true,
            isShellLoading = true,
            warmedStyleSnapshot = pooledSnapshot
        )

        assertTrue(transport.sentCommands.any { it is ReaderInboundCommand.ApplyTypography })
    }

    companion object {
        private const val BOOK_UUID = "book-1"
    }
}
