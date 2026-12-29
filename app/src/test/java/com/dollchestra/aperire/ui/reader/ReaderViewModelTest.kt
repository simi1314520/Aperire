package com.dollchestra.aperire.ui.reader

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.dollchestra.aperire.data.db.AppDatabase
import com.dollchestra.aperire.data.db.BookEntity
import com.dollchestra.aperire.data.db.BookSourceEntity
import com.dollchestra.aperire.data.db.ChapterEntity
import com.dollchestra.aperire.data.preferences.BookshelfSettingsStore
import com.dollchestra.aperire.data.preferences.ReadingSettingsStore
import com.dollchestra.aperire.data.repository.AnnotationRepository
import com.dollchestra.aperire.data.repository.BookLibraryService
import com.dollchestra.aperire.data.repository.BookRepository
import com.dollchestra.aperire.data.repository.CategoryRepository
import com.dollchestra.aperire.domain.book.Book
import com.dollchestra.aperire.domain.book.Bookmark
import com.dollchestra.aperire.domain.book.Chapter
import com.dollchestra.aperire.domain.book.CoverProbeState
import com.dollchestra.aperire.domain.book.ReadingProgress
import com.dollchestra.aperire.domain.book.matchesOffset
import com.dollchestra.aperire.domain.library.BookshelfGroupBy
import com.dollchestra.aperire.domain.library.BookshelfSortBy
import com.dollchestra.aperire.domain.library.BookshelfSortOrder
import com.dollchestra.aperire.domain.reader.ReaderSeekMath
import com.dollchestra.aperire.testutil.pumpUntil
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class ReaderViewModelTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var bookLibraryService: BookLibraryService
    private lateinit var readingSettingsStore: ReadingSettingsStore
    private lateinit var bookshelfSettingsStore: BookshelfSettingsStore

    private val activeStores = mutableListOf<ViewModelStore>()
    private val activeBgJobs = mutableListOf<Job>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = AppDatabase.getInstance(context)
        runBlocking(Dispatchers.IO) {
            database.clearAllTables()
        }
        val categoryRepository = CategoryRepository(context)
        bookRepository = BookRepository(context)
        annotationRepository = AnnotationRepository(context)
        bookLibraryService = BookLibraryService(
            context = context,
            categoryRepository = categoryRepository,
            bookRepository = bookRepository
        )
        readingSettingsStore = ReadingSettingsStore(context)
        bookshelfSettingsStore = BookshelfSettingsStore(context)
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        runBlocking {
            activeBgJobs.forEach { job ->
                job.cancel()
                job.join()
            }
        }
        activeBgJobs.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun seedBookWithChapters(
        title: String = "测试书名",
        author: String? = null,
        series: String? = null,
        seriesPosition: Float? = null,
        chapterTitles: List<String> = listOf("封面", "第一章", "第二章", "第三章"),
        format: String = "txt",
        coverPath: String? = null,
        coverProbeState: CoverProbeState = if (coverPath != null) CoverProbeState.READY else CoverProbeState.UNPROBED
    ): Long =
        runBlocking(Dispatchers.IO) {
            val uuid = UUID.randomUUID().toString()
            val bookId = database.bookDao().insertBook(
                BookEntity(
                    bookUuid = uuid,
                    title = title,
                    totalChapters = chapterTitles.size,
                    author = author,
                    series = series,
                    seriesPosition = seriesPosition,
                    coverPath = coverPath,
                    coverProbeState = coverProbeState
                )
            )
            database.bookDao().upsertSource(
                BookSourceEntity(
                    bookId = bookId,
                    localFileUri = "/nonexistent/$uuid.$format",
                    originalFileName = "test.$format",
                    fileSize = 4096L,
                    format = format,
                    charset = "UTF-8"
                )
            )
            val chapters = chapterTitles.mapIndexed { index, title ->
                ChapterEntity(
                    bookId = bookId,
                    index = index,
                    title = title,
                    startByteOffset = index * 1000L,
                    byteLength = 1000L,
                    resourcePath = "text/ch$index.xhtml",
                    charCount = 500L
                )
            }
            database.bookDao().insertChapters(chapters)
            bookId
        }

    private data class ViewModelHarness(
        val viewModel: ReaderViewModel,
        val store: ViewModelStore,
        val backgroundJob: Job
    )

    private fun createViewModel(
        bookId: Long,
        initialChapterIndex: Int? = 1,
        watchdogTimeoutMs: Long = 80L,
        sessionGraceMs: Long = 80L,
        minSessionDurationMs: Long = 10_000L,
        clockMillis: () -> Long = System::currentTimeMillis,
        ensureBook: suspend (Long) -> Book? = bookLibraryService::ensureFreshBook,
        waitForTerminalOrReady: Boolean = true
    ): ViewModelHarness {
        val bgJob = SupervisorJob()
        val scope = CoroutineScope(bgJob + Dispatchers.IO)
        val viewModel = ReaderViewModel(
            bookId = bookId,
            initialChapterIndex = initialChapterIndex,
            repository = bookRepository,
            annotationRepository = annotationRepository,
            bookLibraryService = bookLibraryService,
            settingsStore = readingSettingsStore,
            bookshelfSettingsStore = bookshelfSettingsStore,
            backgroundJob = bgJob,
            backgroundScope = scope,
            navigationWatchdogTimeoutMs = watchdogTimeoutMs,
            sessionPauseGraceMs = sessionGraceMs,
            minSessionDurationMs = minSessionDurationMs,
            clockMillis = clockMillis,
            ensureBook = ensureBook
        )
        val store = ViewModelStore()
        store.put("reader", viewModel)
        activeStores.add(store)
        activeBgJobs.add(bgJob)
        if (waitForTerminalOrReady) {
            drainMainUntil { viewModel.uiState.value.contentState !is BookContentState.Loading }
        }
        return ViewModelHarness(viewModel, store, bgJob)
    }

    private fun drainMainUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
        pumpUntil(timeoutMs, predicate)
    }

    @Test
    fun testReaderUiStateDefaultProgressValues() {
        val state = ReaderUiState()
        assertEquals(0f, state.currentProgressPercent, 0.0001f)
        assertEquals(0f, state.currentChapterProgress, 0.0001f)
        assertEquals(0, state.currentCharOffset)
        assertEquals(ReaderNavigationPhase.Idle(0), state.navigationPhase)
        assertEquals(0L, state.seekRequestId)
    }

    @Test
    fun testReaderUiStateProgressEqualityAndHashCode() {
        val baseState = ReaderUiState(
            currentProgressPercent = 0.45f,
            currentChapterProgress = 0.5f,
            currentCharOffset = 1200
        )

        val identicalState = baseState.copy()
        assertEquals(baseState, identicalState)
        assertEquals(baseState.hashCode(), identicalState.hashCode())

        val diffPercent = baseState.copy(currentProgressPercent = 0.46f)
        assertNotEquals(baseState, diffPercent)
        assertNotEquals(baseState.hashCode(), diffPercent.hashCode())

        val diffChapterProgress = baseState.copy(currentChapterProgress = 0.6f)
        assertNotEquals(baseState, diffChapterProgress)
        assertNotEquals(baseState.hashCode(), diffChapterProgress.hashCode())

        val diffCharOffset = baseState.copy(currentCharOffset = 1201)
        assertNotEquals(baseState, diffCharOffset)
        assertNotEquals(baseState.hashCode(), diffCharOffset.hashCode())
    }

    @Test
    fun testOnChapterActivatedFromWebUpdatesStateWithoutReloadAndAcceptsProgress() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)

        vm.onChapterActivatedFromWeb(2)

        assertEquals(2, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(2), vm.uiState.value.navigationPhase)
        assertEquals(ReaderChapterLoadStatus.Idle, vm.uiState.value.chapterLoadStatus)

        vm.updateProgress(
            chapterIndex = 2,
            charOffset = 100,
            chapterProgress = 0.5f,
            currentPage = 1,
            totalPages = 10,
            immediate = true
        )
        assertEquals(2, vm.uiState.value.currentChapterIndex)
        assertEquals(0.5f, vm.uiState.value.currentChapterProgress, 0.0001f)

        vm.switchChapter(chapterIndex = 3)
        assertTrue(vm.uiState.value.navigationPhase is ReaderNavigationPhase.Seeking)
        vm.onChapterActivatedFromWeb(2)
        assertEquals(2, vm.uiState.value.currentChapterIndex)
        assertTrue(vm.uiState.value.navigationPhase is ReaderNavigationPhase.Seeking)
    }

    @Test
    fun testSwitchChapterAndNavigationAckTransitionsPhaseAndConfirmedChapter() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)

        assertEquals(1, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(1), vm.uiState.value.navigationPhase)
        assertEquals(0L, vm.uiState.value.seekRequestId)

        vm.switchChapter(chapterIndex = 3, targetCharOffset = 120, targetChapterProgress = 0.25f)

        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        assertEquals(1, seeking.confirmedChapterIndex)
        assertEquals(3, seeking.targetChapterIndex)
        assertFalse(seeking.isResync)
        assertEquals(seeking.epoch, vm.uiState.value.seekRequestId)
        // SSOT：Seeking 期间 currentChapterIndex 保持已确认章节，ACK 落定后才切到目标章
        assertEquals(1, vm.uiState.value.currentChapterIndex)

        // 过期与错章 ACK 均被拦截
        vm.onNavigationAck(requestId = seeking.epoch - 1L, chapterIndex = 3, success = true)
        assertEquals(seeking, vm.uiState.value.navigationPhase)

        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 2, success = true)
        assertEquals(seeking, vm.uiState.value.navigationPhase)

        // 匹配代际与目标章节的 ACK 落稳为 Idle
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 3, success = true)
        assertEquals(ReaderNavigationPhase.Idle(3), vm.uiState.value.navigationPhase)
        assertEquals(0L, vm.uiState.value.seekRequestId)
        assertEquals(3, vm.uiState.value.currentChapterIndex)
    }

    @Test
    fun testNavigationFailureAckRollsBackToConfirmedChapter() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)

        vm.switchChapter(chapterIndex = 3, targetCharOffset = 88, targetChapterProgress = 0.3f)
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking

        vm.onNavigationAck(
            requestId = seeking.epoch,
            chapterIndex = 3,
            success = false,
            error = "Entry load error"
        )

        val rolledBack = vm.uiState.value
        assertEquals(1, rolledBack.currentChapterIndex)
        assertEquals(0, rolledBack.currentCharOffset)
        assertEquals(ReaderNavigationPhase.Idle(1), rolledBack.navigationPhase)
        assertEquals(0L, rolledBack.seekRequestId)
    }

    @Test
    fun testSwitchToCoverChapterCancelsWatchdogAndDropsStaleWebAcks() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1, watchdogTimeoutMs = 80L)

        vm.switchChapter(chapterIndex = 2)
        val staleSeeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking

        vm.switchChapter(chapterIndex = 0)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)
        assertEquals(0L, vm.uiState.value.seekRequestId)

        // Web 此前残留的成功/失败 ACK 均被精确丢弃，绝不穿透封面态
        vm.onNavigationAck(requestId = staleSeeking.epoch, chapterIndex = 2, success = true)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)

        vm.onNavigationAck(requestId = staleSeeking.epoch, chapterIndex = 2, success = false)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)
    }

    @Test
    fun testWatchdogTimeoutTriggersResyncThenIdleWithoutInfiniteLoop() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1, watchdogTimeoutMs = 80L)

        // 1. 首次超时进入 isResync 强制对齐，随后成功 ACK 收敛回 Idle
        vm.switchChapter(chapterIndex = 3)
        val initialSeeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        assertFalse(initialSeeking.isResync)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(85, TimeUnit.MILLISECONDS)
        val resyncSeeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        assertTrue(resyncSeeking.isResync)
        assertTrue(resyncSeeking.epoch > initialSeeking.epoch)
        assertEquals(1, resyncSeeking.confirmedChapterIndex)
        assertEquals(1, resyncSeeking.targetChapterIndex)
        assertEquals(1, vm.uiState.value.currentChapterIndex)

        vm.onNavigationAck(requestId = resyncSeeking.epoch, chapterIndex = 1, success = true)
        assertEquals(ReaderNavigationPhase.Idle(1), vm.uiState.value.navigationPhase)

        // 2. isResync 本身再次超时时落入 Idle，杜绝无限递归
        vm.switchChapter(chapterIndex = 2)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(85, TimeUnit.MILLISECONDS)
        val secondResync = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        assertTrue(secondResync.isResync)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(85, TimeUnit.MILLISECONDS)
        assertEquals(ReaderNavigationPhase.Idle(1), vm.uiState.value.navigationPhase)
        assertEquals(1, vm.uiState.value.currentChapterIndex)
        assertEquals(0L, vm.uiState.value.seekRequestId)

        // 3. isResync 收到失败 ACK 时直接落入 Idle，不再二次回滚
        vm.switchChapter(chapterIndex = 3)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(85, TimeUnit.MILLISECONDS)
        val thirdResync = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        assertTrue(thirdResync.isResync)

        vm.onNavigationAck(requestId = thirdResync.epoch, chapterIndex = 1, success = false, error = "Web dead")
        assertEquals(ReaderNavigationPhase.Idle(1), vm.uiState.value.navigationPhase)
        assertEquals(1, vm.uiState.value.currentChapterIndex)
    }

    @Test
    fun testUpdateProgressDuringSeekingBlocksLaggedEventsAndProtectsConfirmedChapter() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)

        vm.switchChapter(chapterIndex = 3, targetCharOffset = 50, targetChapterProgress = 0.1f)
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking

        // 滞后事件即使带 immediate=true，只要未命中当前寻址代际与目标章节均严禁污染 confirmedChapterIndex
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 999,
            chapterProgress = 0.9f,
            currentPage = 9,
            totalPages = 10,
            immediate = true,
            epoch = 0L
        )
        assertEquals(1, vm.uiState.value.currentChapterIndex)
        assertEquals(50, vm.uiState.value.currentCharOffset)
        assertEquals(1, vm.uiState.value.navigationPhase.confirmedChapterIndex)

        vm.updateProgress(
            chapterIndex = 2,
            charOffset = 777,
            chapterProgress = 0.7f,
            immediate = true,
            epoch = seeking.epoch - 1L
        )
        assertEquals(1, vm.uiState.value.currentChapterIndex)
        assertEquals(50, vm.uiState.value.currentCharOffset)
        assertEquals(1, vm.uiState.value.navigationPhase.confirmedChapterIndex)

        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 888,
            chapterProgress = 0.8f,
            immediate = true,
            epoch = seeking.epoch
        )
        assertEquals(1, vm.uiState.value.currentChapterIndex)
        assertEquals(50, vm.uiState.value.currentCharOffset)
        assertEquals(1, vm.uiState.value.navigationPhase.confirmedChapterIndex)

        // 匹配当前代际的目标章节更新仅刷新 UI 偏移，不得提前推进 confirmedChapterIndex
        vm.updateProgress(
            chapterIndex = 3,
            charOffset = 80,
            chapterProgress = 0.2f,
            currentPage = 2,
            totalPages = 8,
            immediate = false,
            epoch = seeking.epoch
        )
        assertEquals(80, vm.uiState.value.currentCharOffset)
        assertEquals(2, vm.uiState.value.currentPage)
        assertEquals(seeking, vm.uiState.value.navigationPhase)
        assertEquals(1, vm.uiState.value.navigationPhase.confirmedChapterIndex)

        // 仅成功 ACK 或 Idle 正常推进才改变 confirmedChapterIndex
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 3, success = true)
        assertEquals(ReaderNavigationPhase.Idle(3), vm.uiState.value.navigationPhase)

        vm.updateProgress(
            chapterIndex = 3,
            charOffset = 120,
            chapterProgress = 0.35f,
            currentPage = 3,
            totalPages = 8,
            immediate = false
        )
        assertEquals(120, vm.uiState.value.currentCharOffset)
        assertEquals(ReaderNavigationPhase.Idle(3), vm.uiState.value.navigationPhase)

        // Idle 位于封面章节时，非主动进度事件受封面保护不得篡改当前章节
        vm.switchChapter(chapterIndex = 0)
        vm.updateProgress(chapterIndex = 1, charOffset = 10, chapterProgress = 0.1f, immediate = false)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)
    }

    @Test
    fun testReadingSessionDebounceGracePauseResumeAndClearSettlement() {
        val bookId = seedBookWithChapters()
        var nowMs = 1_000_000L
        val (vm, store, bgJob) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            sessionGraceMs = 80L,
            minSessionDurationMs = 10_000L,
            clockMillis = { nowMs }
        )

        vm.resumeReadingSession()

        // 500ms 宽限窗口内恢复：取消挂起提交并保持原 startedAt 不断档
        nowMs += 5_000L
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
        vm.resumeReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)

        val historyBeforeLongPause = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertTrue(historyBeforeLongPause.isEmpty())

        // 跨越章节后真正挂起超过宽限期，结算满足 10s 阈值的单一完整会话
        vm.switchChapter(chapterIndex = 2)
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 2, success = true)

        nowMs += 7_000L
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(90, TimeUnit.MILLISECONDS)

        drainMainUntil {
            runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories().size == 1 }
        }
        val persistedAfterPause = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertEquals(1, persistedAfterPause.size)
        assertEquals(1_000_000L, persistedAfterPause[0].startedAt)
        assertEquals(1_012_000L, persistedAfterPause[0].endedAt)
        assertEquals(1, persistedAfterPause[0].startChapterIndex)
        assertEquals(2, persistedAfterPause[0].endChapterIndex)

        // onCleared() 在 GracePaused 期内立即强制结算落库，无需等待 500ms 延迟
        nowMs = 2_000_000L
        vm.resumeReadingSession()
        nowMs += 15_000L
        vm.pauseReadingSession()
        store.clear()
        runBlocking { bgJob.join() }

        val persistedAfterClear = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertEquals(2, persistedAfterClear.size)
        assertEquals(2_000_000L, persistedAfterClear[1].startedAt)
        assertEquals(2_015_000L, persistedAfterClear[1].endedAt)
    }

    @Test
    fun testReadingSessionBelowThresholdIsDiscardedOnPauseAndClear() {
        val bookId = seedBookWithChapters()
        var nowMs = 3_000_000L
        val (vm, store, bgJob) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            sessionGraceMs = 80L,
            minSessionDurationMs = 10_000L,
            clockMillis = { nowMs }
        )

        vm.resumeReadingSession()
        nowMs += 4_000L
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(90, TimeUnit.MILLISECONDS)

        nowMs += 5_000L
        vm.resumeReadingSession()
        nowMs += 9_999L
        store.clear()
        runBlocking { bgJob.join() }

        val histories = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertTrue(histories.isEmpty())
    }

    @Test
    fun testWatchdogTimeoutConstantIsFiveSeconds() {
        assertEquals(5000L, ReaderViewModel.NAVIGATION_WATCHDOG_TIMEOUT_MS)
        assertEquals(500L, ReaderViewModel.SESSION_PAUSE_GRACE_MS)
    }

    @Test
    fun testSwitchChapterToLastPageResetsStateResidue() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)
        vm.updateProgress(chapterIndex = 1, charOffset = 850, chapterProgress = 0.5f, immediate = true)

        vm.switchChapterToLastPage(chapterIndex = 2)
        val state = vm.uiState.value
        // SSOT：Seeking 期间仅更新目标偏移快照，已确认章节保持不变
        assertEquals(1, state.currentChapterIndex)
        assertEquals(Int.MAX_VALUE, state.initialCharOffset)
        assertEquals(1.0f, state.initialChapterProgress, 0.0001f)
        val seeking = state.navigationPhase as ReaderNavigationPhase.Seeking
        assertEquals(2, seeking.targetChapterIndex)
        assertEquals(1, seeking.confirmedChapterIndex)

        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 2, success = true)
        val lastPageState = vm.uiState.value
        assertEquals(2, lastPageState.currentChapterIndex)
        assertEquals(0, lastPageState.currentCharOffset)
        assertEquals(1.0f, lastPageState.currentChapterProgress, 0.0001f)

        // 封面章节跳转到末尾时强制重置为首位
        vm.switchChapterToLastPage(chapterIndex = 0)
        val coverState = vm.uiState.value
        assertEquals(0, coverState.currentChapterIndex)
        assertEquals(0, coverState.initialCharOffset)
        assertEquals(0f, coverState.initialChapterProgress, 0.0001f)
    }

    @Test
    fun testUpdateProgressOutOfBoundsSafelyIgnored() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)

        vm.updateProgress(chapterIndex = -1, charOffset = 10, immediate = true)
        assertEquals(1, vm.uiState.value.currentChapterIndex)

        vm.updateProgress(chapterIndex = 99, charOffset = 10, immediate = true)
        assertEquals(1, vm.uiState.value.currentChapterIndex)
    }

    @Test
    fun testResolveInitialPageForChapterContract() {
        fun resolveInitialPageForChapter(
            chapterIndex: Int,
            targetChapterProgress: Float,
            isToEnd: Boolean,
            cachedPageCounts: Map<Int, Int>
        ): Pair<Int, Int> {
            val cachedTotal = cachedPageCounts[chapterIndex] ?: 0
            if (cachedTotal <= 0) return Pair(1, 0)
            val initialPage = when {
                isToEnd -> cachedTotal
                targetChapterProgress > 0f -> ((targetChapterProgress.coerceIn(0f, 1f) * (cachedTotal - 1)).roundToInt() + 1).coerceIn(1, cachedTotal)
                else -> 1
            }
            return Pair(initialPage, cachedTotal)
        }

        val cache = mapOf(1 to 10, 2 to 20)
        assertEquals(Pair(1, 0), resolveInitialPageForChapter(3, 0f, false, cache))
        assertEquals(Pair(10, 10), resolveInitialPageForChapter(1, 1.0f, true, cache))
        assertEquals(Pair(6, 10), resolveInitialPageForChapter(1, 0.5f, false, cache))
    }

    @Test
    fun testReadingProgressCalculatesGlobalProgressAndLatestProgress() {
        val offsets = longArrayOf(0L, 1000L, 3000L, 6000L)
        val totalBytes = 6000L
        val percent = ReaderSeekMath.calculateGlobalProgress(
            chapterIndex = 2,
            chapterProgress = 0f,
            chapterByteOffsets = offsets,
            totalBytes = totalBytes
        )
        assertEquals(0.5f, percent, 0.0001f)

        val progress = ReadingProgress(
            bookId = 1L,
            resumeChapterIndex = 2,
            resumeCharOffset = 0,
            resumeChapterProgress = 0f,
            resumeProgressPercent = percent
        )
        assertEquals(2, progress.resumeChapterIndex)
        assertEquals(0.5f, progress.resumeProgressPercent, 0.0001f)
    }

    @Test
    fun testBookmarkMatchesExactOffsetAndCoverPageCountsIsolation() {
        val bookmark = Bookmark(
            id = 1,
            bookId = 1,
            chapterIndex = 3,
            charOffset = 5,
            title = "Chapter 3",
            snippet = "Test"
        )
        assertTrue(bookmark.matchesOffset(targetChapterIndex = 3, targetCharOffset = 5))
        assertFalse(bookmark.matchesOffset(targetChapterIndex = 3, targetCharOffset = 6))
        assertFalse(bookmark.matchesOffset(targetChapterIndex = 4, targetCharOffset = 5))

        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 1)
        vm.updateProgress(chapterIndex = 1, charOffset = 100, chapterProgress = 0.5f, currentPage = 3, totalPages = 6, immediate = false)
        assertEquals(6, vm.cachedChapterPageCount(1))

        vm.switchChapter(chapterIndex = 0)
        vm.updateProgress(chapterIndex = 0, charOffset = 0, chapterProgress = 0f, currentPage = 1, totalPages = 1, immediate = true)
        assertNull(vm.cachedChapterPageCount(0))
    }

    @Test
    fun testBookWithCoverPathAndNonCoverChapterZeroUsesUnifiedCoverContract() {
        val bookId = seedBookWithChapters(
            chapterTitles = listOf("楔子", "第一章", "第二章"),
            format = "txt",
            coverPath = "covers/txt_cover.jpg",
            coverProbeState = CoverProbeState.READY
        )
        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = 0, watchdogTimeoutMs = 80L)

        // 1. 即使 chapters[0].isCover == false，只要 book.coverPath != null，第 0 章即为封面，第 1+ 章非封面
        val initialState = vm.uiState.value
        assertFalse(initialState.chapters[0].isCover)
        assertTrue(initialState.isCurrentChapterCover)
        assertTrue(initialState.isChapterCover(0))
        assertFalse(initialState.isChapterCover(1))
        assertEquals(0, initialState.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), initialState.navigationPhase)
        assertEquals(0L, initialState.seekRequestId)

        // 2. 停留在封面时，后台预热 WebView 上报的第 1 章进度（含 immediate）及第 0 章非主动进度不得拉离封面态
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 20,
            chapterProgress = 0.1f,
            currentPage = 1,
            totalPages = 12,
            immediate = false
        )
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)

        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 40,
            chapterProgress = 0.2f,
            currentPage = 2,
            totalPages = 12,
            immediate = true
        )
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)

        vm.updateProgress(
            chapterIndex = 0,
            charOffset = 30,
            chapterProgress = 0.15f,
            currentPage = 1,
            totalPages = 8,
            immediate = false
        )
        assertEquals(0, vm.uiState.value.currentCharOffset)
        assertNull(vm.cachedChapterPageCount(0))

        // 3. 切到正文第 1 章进入 Seeking 并确认 ACK 后，再切回第 0 章立即落稳为 Idle(0) 且不触发看门狗
        vm.switchChapter(chapterIndex = 1)
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        // SSOT：Seeking 期间仍停留在封面章节，ACK 落定后才离开封面态
        assertTrue(vm.uiState.value.isCurrentChapterCover)
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 1, success = true)
        assertEquals(ReaderNavigationPhase.Idle(1), vm.uiState.value.navigationPhase)
        assertFalse(vm.uiState.value.isCurrentChapterCover)

        vm.switchChapter(chapterIndex = 0)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertTrue(vm.uiState.value.isCurrentChapterCover)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)
        assertEquals(0L, vm.uiState.value.seekRequestId)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)

        // 4. switchChapterToLastPage(0) 对 coverPath 封面同样直接落入 Idle(0) 首位
        vm.switchChapter(chapterIndex = 2)
        val seekingTwo = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        vm.onNavigationAck(requestId = seekingTwo.epoch, chapterIndex = 2, success = true)

        vm.switchChapterToLastPage(chapterIndex = 0)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(0, vm.uiState.value.initialCharOffset)
        assertEquals(0f, vm.uiState.value.initialChapterProgress, 0.0001f)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)
        assertEquals(0L, vm.uiState.value.seekRequestId)
    }

    @Test
    fun testLoadBookNotFoundEmitsErrorAndClearsPendingSession() {
        var nowMs = 1_000_000L
        val (vm, store, bgJob) = createViewModel(
            bookId = 99_999L,
            initialChapterIndex = 0,
            minSessionDurationMs = 10_000L,
            clockMillis = { nowMs },
            waitForTerminalOrReady = false
        )
        vm.resumeReadingSession()

        drainMainUntil { vm.uiState.value.contentState !is BookContentState.Loading }

        val state = vm.uiState.value
        assertEquals(BookContentState.Error(BookContentErrorReason.NotFound), state.contentState)
        assertNull(state.book)
        assertTrue(state.chapters.isEmpty())

        nowMs += 20_000L
        vm.pauseReadingSession()
        store.clear()
        runBlocking { bgJob.join() }

        val histories = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertTrue(histories.isEmpty())
        val progress = runBlocking(Dispatchers.IO) { bookRepository.getProgress(99_999L) }
        assertNull(progress)
    }

    @Test
    fun testLoadBookWithZeroChaptersEmitsEmptyWithoutPhaseTwoOrSession() {
        val bookId = seedBookWithChapters(
            chapterTitles = emptyList(),
            coverPath = "covers/empty_cover.jpg",
            coverProbeState = CoverProbeState.READY
        )
        var nowMs = 2_000_000L
        val (vm, store, bgJob) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 0,
            minSessionDurationMs = 10_000L,
            clockMillis = { nowMs },
            ensureBook = { id -> bookRepository.getBook(id) },
            waitForTerminalOrReady = false
        )
        vm.resumeReadingSession()

        drainMainUntil { vm.uiState.value.contentState !is BookContentState.Loading }

        val state = vm.uiState.value
        assertEquals(BookContentState.Empty, state.contentState)
        assertEquals(bookId, state.book?.id)
        assertTrue(state.chapters.isEmpty())
        assertFalse(state.isCurrentChapterCover)
        assertEquals(0, state.chapterBreakpoints.size)
        assertTrue(state.visibleDividers.isEmpty())

        nowMs += 20_000L
        vm.pauseReadingSession()
        store.clear()
        runBlocking { bgJob.join() }

        val histories = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertTrue(histories.isEmpty())
        val progress = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertNull(progress)
    }

    @Test
    fun testLoadBookExceptionEmitsLoadFailedAndCancellationRethrows() {
        var nowMs = 3_000_000L
        val (vm, store, bgJob) = createViewModel(
            bookId = 101L,
            initialChapterIndex = 0,
            minSessionDurationMs = 10_000L,
            clockMillis = { nowMs },
            ensureBook = { throw IllegalStateException("Archive read error") },
            waitForTerminalOrReady = false
        )
        vm.resumeReadingSession()

        drainMainUntil { vm.uiState.value.contentState !is BookContentState.Loading }

        assertEquals(
            BookContentState.Error(BookContentErrorReason.LoadFailed("Archive read error")),
            vm.uiState.value.contentState
        )

        nowMs += 20_000L
        vm.pauseReadingSession()
        store.clear()
        runBlocking { bgJob.join() }
        val histories = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertTrue(histories.isEmpty())

        val (cancelVm, _, _) = createViewModel(
            bookId = 102L,
            initialChapterIndex = 0,
            ensureBook = { throw CancellationException("Cancelled") },
            waitForTerminalOrReady = false
        )
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        assertEquals(BookContentState.Loading, cancelVm.uiState.value.contentState)
    }

    @Test
    fun testPhaseTwoSeekRulerRecalculatesCurrentProgressPercentAtomically() {
        val bookId = runBlocking(Dispatchers.IO) {
            val uuid = UUID.randomUUID().toString()
            val id = database.bookDao().insertBook(
                BookEntity(
                    bookUuid = uuid,
                    title = "分卷权重量化测试",
                    totalChapters = 3
                )
            )
            database.bookDao().upsertSource(
                BookSourceEntity(
                    bookId = id,
                    localFileUri = "/nonexistent/$uuid.txt",
                    originalFileName = "ruler.txt",
                    fileSize = 10_000L,
                    format = "txt",
                    charset = "UTF-8"
                )
            )
            database.bookDao().insertChapters(
                listOf(
                    ChapterEntity(bookId = id, index = 0, title = "封面", startByteOffset = 0L, byteLength = 200L, resourcePath = "ch0.xhtml", charCount = 50L),
                    ChapterEntity(bookId = id, index = 1, title = "第一章", startByteOffset = 200L, byteLength = 1000L, resourcePath = "ch1.xhtml", charCount = 500L),
                    ChapterEntity(bookId = id, index = 2, title = "第二章", startByteOffset = 1200L, byteLength = 8800L, resourcePath = "ch2.xhtml", charCount = 4400L)
                )
            )
            bookRepository.saveProgress(
                ReadingProgress(
                    bookId = id,
                    resumeChapterIndex = 1,
                    resumeCharOffset = 250,
                    resumeChapterProgress = 0.5f,
                    resumeProgressPercent = 0.99f
                )
            )
            id
        }

        val (vm, _, _) = createViewModel(bookId = bookId, initialChapterIndex = null)

        drainMainUntil {
            vm.uiState.value.contentState == BookContentState.Ready &&
                kotlin.math.abs(vm.uiState.value.currentProgressPercent - 0.99f) > 0.01f
        }

        val phaseTwoState = vm.uiState.value
        val expectedPercent = ReaderSeekMath.calculateGlobalProgress(
            chapterIndex = phaseTwoState.currentChapterIndex,
            chapterProgress = phaseTwoState.currentChapterProgress,
            chapterByteOffsets = phaseTwoState.chapterByteOffsets,
            totalBytes = phaseTwoState.totalBytes
        )
        assertEquals(expectedPercent, phaseTwoState.currentProgressPercent, 0.0001f)
        assertTrue(kotlin.math.abs(phaseTwoState.currentProgressPercent - 0.99f) > 0.01f)

        // 首次正文翻页后全局百分比与 Phase 2 对齐标尺完全一致，无跳变
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 250,
            chapterProgress = 0.5f,
            immediate = false
        )
        assertEquals(expectedPercent, vm.uiState.value.currentProgressPercent, 0.0001f)
    }

    @Test
    fun testSwitchChapterToLastPageDoesNotPersistPlaceholderBeforeRealUpdateProgress() {
        val bookId = seedBookWithChapters()
        val (vm, _, _) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            watchdogTimeoutMs = 5_000L
        )

        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 300,
            chapterProgress = 0.6f,
            currentPage = 3,
            totalPages = 5,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeChapterIndex == 1 && saved.resumeCharOffset == 300
        }

        vm.switchChapterToLastPage(chapterIndex = 2)
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking

        // 切章后未收到 Web 真实排版上报前，不得将占位的 (charOffset=0, chapterProgress=1.0f) 落库
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
        Thread.sleep(30)
        assertEquals(seeking, vm.uiState.value.navigationPhase)
        val progressBeforeReport = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(1, progressBeforeReport?.resumeChapterIndex)
        assertEquals(300, progressBeforeReport?.resumeCharOffset)
        assertEquals(0.6f, progressBeforeReport?.resumeChapterProgress ?: 0f, 0.0001f)

        // Web 确认导航并上报真实末页字符偏移与进度后正常持久化
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 2, success = true)
        vm.updateProgress(
            chapterIndex = 2,
            charOffset = 420,
            chapterProgress = 0.84f,
            currentPage = 5,
            totalPages = 5,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeChapterIndex == 2 && saved.resumeCharOffset == 420
        }

        val persistedAfterReport = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(2, persistedAfterReport?.resumeChapterIndex)
        assertEquals(420, persistedAfterReport?.resumeCharOffset)
        assertEquals(0.84f, persistedAfterReport?.resumeChapterProgress ?: 0f, 0.0001f)
    }

    @Test
    fun testGracePausedJumpAndQuickResumeRebuildsContinuousWindowWithoutFreezingReadProgress() {
        val bookId = seedBookWithChapters()
        var nowMs = 1_000_000L
        val (vm, _, _) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            sessionGraceMs = 80L,
            clockMillis = { nowMs }
        )

        vm.resumeReadingSession()
        nowMs += 35_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 200,
            chapterProgress = 0.4f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.readChapterIndex == 1 && saved.readCharOffset == 200
        }

        // 宽限期内触发跳章并在宽限期结束前迅速返回
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
        vm.switchChapter(
            chapterIndex = 3,
            targetCharOffset = 0,
            targetChapterProgress = 0f,
            isJump = true
        )
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 3, success = true)

        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeChapterIndex == 3 && saved.readChapterIndex == 1
        }

        nowMs += 300L
        vm.resumeReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)

        // 回归后未满 30s 阈值前不得误提交跳转目标章节
        nowMs += 15_000L
        vm.updateProgress(
            chapterIndex = 3,
            charOffset = 100,
            chapterProgress = 0.2f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeChapterIndex == 3 && saved.resumeCharOffset == 100
        }
        val beforeThreshold = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(1, beforeThreshold?.readChapterIndex)
        assertEquals(200, beforeThreshold?.readCharOffset)

        // 回归后持续阅读满 30s，已读进度必须正常推进而非永久冻结
        nowMs += 15_000L
        vm.updateProgress(
            chapterIndex = 3,
            charOffset = 250,
            chapterProgress = 0.5f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.readChapterIndex == 3 && saved.readCharOffset == 250
        }

        val progressed = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(3, progressed?.readChapterIndex)
        assertEquals(250, progressed?.readCharOffset)
        assertEquals(0.5f, progressed?.readChapterProgress ?: 0f, 0.0001f)
    }

    @Test
    fun testGracePausedWithoutJumpAndQuickResumePreservesContinuousWindow() {
        val bookId = seedBookWithChapters()
        var nowMs = 1_000_000L
        val (vm, _, _) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            sessionGraceMs = 80L,
            clockMillis = { nowMs }
        )

        vm.resumeReadingSession()
        nowMs += 20_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 150,
            chapterProgress = 0.3f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeChapterIndex == 1 && saved.resumeCharOffset == 150
        }
        val beforePause = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(0, beforePause?.readChapterIndex)
        assertEquals(0f, beforePause?.readProgressPercent ?: -1f, 0.0001f)

        // 宽限期内未跳章且迅速返回：保留原连续窗口起点，累计达 30s 即可提交
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
        nowMs += 200L
        vm.resumeReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)

        nowMs += 9_800L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 300,
            chapterProgress = 0.6f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.readChapterIndex == 1 && saved.readCharOffset == 300
        }

        val committed = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(1, committed?.readChapterIndex)
        assertEquals(300, committed?.readCharOffset)
        assertEquals(0.6f, committed?.readChapterProgress ?: 0f, 0.0001f)
    }

    @Test
    fun testGracePausedTimeoutSettlesSessionClosesWindowAndReopensFreshWindowOnResume() {
        val bookId = seedBookWithChapters()
        var nowMs = 1_000_000L
        val (vm, _, _) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            sessionGraceMs = 80L,
            minSessionDurationMs = 10_000L,
            clockMillis = { nowMs }
        )

        vm.resumeReadingSession()
        nowMs += 20_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 100,
            chapterProgress = 0.2f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeCharOffset == 100
        }

        // 超时后旧会话落盘并进入 Inactive，连续窗口关闭
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(90, TimeUnit.MILLISECONDS)
        drainMainUntil {
            runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories().size == 1 }
        }
        val histories = runBlocking(Dispatchers.IO) { database.readingHistoryDao().getAllHistories() }
        assertEquals(1_000_000L, histories[0].startedAt)
        assertEquals(1_020_000L, histories[0].endedAt)

        nowMs += 20_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 180,
            chapterProgress = 0.36f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeCharOffset == 180
        }
        val whileInactive = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(0, whileInactive?.readChapterIndex)
        assertEquals(0f, whileInactive?.readProgressPercent ?: -1f, 0.0001f)

        // 再次恢复阅读开启全新连续窗口，重新累计满 30s 才可提交
        nowMs = 2_000_000L
        vm.resumeReadingSession()
        nowMs += 15_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 220,
            chapterProgress = 0.44f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeCharOffset == 220
        }
        val beforeFreshThreshold = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(0, beforeFreshThreshold?.readChapterIndex)
        assertEquals(0f, beforeFreshThreshold?.readProgressPercent ?: -1f, 0.0001f)

        nowMs += 15_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 350,
            chapterProgress = 0.7f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.readChapterIndex == 1 && saved.readCharOffset == 350
        }

        val afterFreshThreshold = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(1, afterFreshThreshold?.readChapterIndex)
        assertEquals(350, afterFreshThreshold?.readCharOffset)
        assertEquals(0.7f, afterFreshThreshold?.readChapterProgress ?: 0f, 0.0001f)
    }

    @Test
    fun testGracePausedJumpToCoverChapterThenQuickResumeRebuildsWindow() {
        val bookId = seedBookWithChapters(
            coverPath = "covers/test_cover.jpg",
            coverProbeState = CoverProbeState.READY
        )
        var nowMs = 1_000_000L
        val (vm, _, _) = createViewModel(
            bookId = bookId,
            initialChapterIndex = 1,
            sessionGraceMs = 80L,
            clockMillis = { nowMs }
        )

        vm.resumeReadingSession()
        nowMs += 35_000L
        vm.updateProgress(
            chapterIndex = 1,
            charOffset = 120,
            chapterProgress = 0.24f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.readChapterIndex == 1 && saved.readCharOffset == 120
        }

        // 宽限期内跳至封面章节（命中 isCoverChapter 早返回路径）并快速返回
        vm.pauseReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
        vm.switchChapter(chapterIndex = 0, isJump = true)
        assertEquals(0, vm.uiState.value.currentChapterIndex)
        assertEquals(ReaderNavigationPhase.Idle(0), vm.uiState.value.navigationPhase)

        nowMs += 200L
        vm.resumeReadingSession()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)

        vm.switchChapter(chapterIndex = 2, isJump = false)
        val seeking = vm.uiState.value.navigationPhase as ReaderNavigationPhase.Seeking
        vm.onNavigationAck(requestId = seeking.epoch, chapterIndex = 2, success = true)

        nowMs += 15_000L
        vm.updateProgress(
            chapterIndex = 2,
            charOffset = 80,
            chapterProgress = 0.16f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.resumeChapterIndex == 2 && saved.resumeCharOffset == 80
        }
        val beforeThreshold = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(1, beforeThreshold?.readChapterIndex)
        assertEquals(120, beforeThreshold?.readCharOffset)

        nowMs += 15_000L
        vm.updateProgress(
            chapterIndex = 2,
            charOffset = 220,
            chapterProgress = 0.44f,
            immediate = true
        )
        drainMainUntil {
            val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
            saved?.readChapterIndex == 2 && saved.readCharOffset == 220
        }
        val afterThreshold = runBlocking(Dispatchers.IO) { bookRepository.getProgress(bookId) }
        assertEquals(2, afterThreshold?.readChapterIndex)
        assertEquals(220, afterThreshold?.readCharOffset)
    }

    @Test
    fun testSeriesAdjacentBookSwitchingStartEndAndResumeLandings() {
        val vol1Id = seedBookWithChapters(
            title = "风之谷 第一卷",
            series = "风之谷",
            seriesPosition = 1f,
            chapterTitles = listOf("封面", "第一章", "第二章"),
            coverPath = "covers/v1.jpg",
            coverProbeState = CoverProbeState.READY
        )
        val vol2Id = seedBookWithChapters(
            title = "风之谷 第二卷",
            series = "风之谷",
            seriesPosition = 2f,
            chapterTitles = listOf("封面", "序章", "终章"),
            coverPath = "covers/v2.jpg",
            coverProbeState = CoverProbeState.READY
        )
        runBlocking(Dispatchers.IO) {
            bookRepository.saveProgress(
                ReadingProgress(
                    bookId = vol2Id,
                    resumeChapterIndex = 2,
                    resumeCharOffset = 180,
                    resumeChapterProgress = 0.5f,
                    resumeProgressPercent = 0.8f,
                    readChapterIndex = 2,
                    readCharOffset = 180,
                    readChapterProgress = 0.5f,
                    readProgressPercent = 0.8f
                )
            )
        }

        val (vm, _, _) = createViewModel(bookId = vol1Id, initialChapterIndex = 2)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectorScope.launch { vm.adjacentBooksState.collect { } }
        try {
            drainMainUntil { vm.adjacentBooksState.value.books.size == 2 }
            assertEquals(listOf(vol1Id, vol2Id), vm.adjacentBooksState.value.books.map { it.id })
            assertNull(vm.adjacentBooksState.value.prevBook)
            assertEquals(vol2Id, vm.adjacentBooksState.value.nextBook?.id)

            // 1. 向后跨书：落在下一卷开头（封面 chapter 0），且不破坏其既有最远阅读进度
            assertTrue(vm.switchToNextBook())
            drainMainUntil {
                vm.activeBookId == vol2Id &&
                    vm.uiState.value.book?.id == vol2Id &&
                    vm.uiState.value.contentState == BookContentState.Ready
            }
            assertEquals(0, vm.uiState.value.currentChapterIndex)
            assertTrue(vm.uiState.value.isCurrentChapterCover)
            drainMainUntil {
                val saved = runBlocking(Dispatchers.IO) { bookRepository.getProgress(vol2Id) }
                saved?.resumeChapterIndex == 0 && saved.readChapterIndex == 2
            }

            // 2. 向前跨书：落在上一卷末章末页（Seeking + Int.MAX_VALUE）
            drainMainUntil { vm.adjacentBooksState.value.prevBook?.id == vol1Id }
            assertTrue(vm.switchToPrevBook())
            drainMainUntil {
                vm.activeBookId == vol1Id &&
                    vm.uiState.value.book?.id == vol1Id &&
                    vm.uiState.value.contentState == BookContentState.Ready
            }
            assertEquals(2, vm.uiState.value.currentChapterIndex)
            assertEquals(Int.MAX_VALUE, vm.uiState.value.initialCharOffset)
            val endSeeking = vm.uiState.value.navigationPhase as? ReaderNavigationPhase.Seeking
            assertEquals(2, endSeeking?.targetChapterIndex)

            // 3. 书单主动点选：恢复目标书保存的阅读进度
            runBlocking(Dispatchers.IO) {
                bookRepository.saveProgress(
                    ReadingProgress(
                        bookId = vol2Id,
                        resumeChapterIndex = 1,
                        resumeCharOffset = 90,
                        resumeChapterProgress = 0.25f,
                        resumeProgressPercent = 0.4f,
                        readChapterIndex = 2,
                        readCharOffset = 180,
                        readChapterProgress = 0.5f,
                        readProgressPercent = 0.8f
                    )
                )
            }
            vm.selectRelatedBook(vol2Id)
            drainMainUntil {
                vm.activeBookId == vol2Id &&
                    vm.uiState.value.book?.id == vol2Id &&
                    vm.uiState.value.contentState == BookContentState.Ready &&
                    vm.uiState.value.currentChapterIndex == 1
            }
            assertEquals(90, vm.uiState.value.currentCharOffset)
            assertEquals(ReaderNavigationPhase.Idle(1), vm.uiState.value.navigationPhase)
        } finally {
            collectorScope.cancel()
        }
    }

    @Test
    fun testNonSeriesBookFallsBackToBookshelfAuthorGroup() {
        runBlocking(Dispatchers.IO) {
            bookshelfSettingsStore.updateGroupBy(BookshelfGroupBy.Author)
            bookshelfSettingsStore.updateSortBy(BookshelfSortBy.Title)
            bookshelfSettingsStore.updateSortOrder(BookshelfSortOrder.Ascending)
        }
        val bookA = seedBookWithChapters(title = "Alpha", author = "Author X")
        val bookB = seedBookWithChapters(title = "Beta", author = "Author X")
        seedBookWithChapters(title = "Series Book", author = "Author X", series = "My Series", seriesPosition = 1f)

        val (vm, _, _) = createViewModel(bookId = bookA, initialChapterIndex = 1)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectorScope.launch { vm.adjacentBooksState.collect { } }
        try {
            drainMainUntil { vm.adjacentBooksState.value.books.size == 2 }
            assertEquals(listOf(bookA, bookB), vm.adjacentBooksState.value.books.map { it.id })
            assertEquals(bookB, vm.adjacentBooksState.value.nextBook?.id)
        } finally {
            collectorScope.cancel()
        }
    }
}
