package com.dollchestra.aperire.ui.reader

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dollchestra.aperire.data.AppDataRegistry
import com.dollchestra.aperire.data.extension.builder.OnlineChapterBundleFormatter
import com.dollchestra.aperire.data.extension.repo.ExtensionDownloadExecutor
import com.dollchestra.aperire.data.extension.repo.ExtensionRepositoryManager
import com.dollchestra.aperire.data.extension.repo.OnlineChapterAssetLoader
import com.dollchestra.aperire.data.preferences.BookshelfSettingsStore
import com.dollchestra.aperire.data.preferences.ReadingSettingsStore
import com.dollchestra.aperire.data.remote.CoverSearchService
import com.dollchestra.aperire.data.repository.AnnotationRepository
import com.dollchestra.aperire.data.repository.BookLibraryService
import com.dollchestra.aperire.data.repository.BookRepository
import com.dollchestra.aperire.data.repository.CategoryRepository
import com.dollchestra.aperire.data.tts.TtsPlaybackController
import com.dollchestra.aperire.domain.book.Book
import com.dollchestra.aperire.domain.book.BookFormat
import com.dollchestra.aperire.domain.book.BookIllustration
import com.dollchestra.aperire.domain.book.BookSource
import com.dollchestra.aperire.domain.book.BookSourceOrigin
import com.dollchestra.aperire.domain.book.Bookmark
import com.dollchestra.aperire.domain.book.Chapter
import com.dollchestra.aperire.domain.book.CoverProbeState
import com.dollchestra.aperire.domain.book.CoverSearchSource
import com.dollchestra.aperire.domain.book.ReadingProgress
import com.dollchestra.aperire.domain.book.RemoteCoverCandidate
import com.dollchestra.aperire.domain.book.buildFullTocTree
import com.dollchestra.aperire.domain.book.matchesOffset
import com.dollchestra.aperire.domain.extension.ExtensionAuthRequiredException
import com.dollchestra.aperire.domain.extension.ExtensionRateLimitException
import com.dollchestra.aperire.domain.extension.OnlineTocMapper
import com.dollchestra.aperire.domain.extension.RemoteTocNode
import com.dollchestra.aperire.domain.extension.RemoteWorkDetail
import com.dollchestra.aperire.domain.library.BookshelfCategory
import com.dollchestra.aperire.domain.library.BookshelfIndexLocale
import com.dollchestra.aperire.domain.library.BookshelfSettings
import com.dollchestra.aperire.domain.library.BookshelfTextBucketResolver
import com.dollchestra.aperire.domain.library.ReadingSession
import com.dollchestra.aperire.domain.library.bookshelfTextBucketResolver
import com.dollchestra.aperire.domain.library.resolveBookDetailCarouselBooks
import com.dollchestra.aperire.domain.library.resolveBookshelfIndexLocale
import com.dollchestra.aperire.domain.reader.BookSearchMatch
import com.dollchestra.aperire.domain.reader.BookSearchState
import com.dollchestra.aperire.domain.reader.DoubleTapAction
import com.dollchestra.aperire.domain.reader.PageMode
import com.dollchestra.aperire.domain.reader.ReaderDockAction
import com.dollchestra.aperire.domain.reader.ReaderPathMath
import com.dollchestra.aperire.domain.reader.ReaderSeekMath
import com.dollchestra.aperire.domain.reader.ReaderStatusBarMath
import com.dollchestra.aperire.domain.reader.ReaderTapAction
import com.dollchestra.aperire.domain.reader.ReadingAnchor
import com.dollchestra.aperire.domain.reader.ReadingJumpHistory
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.domain.reader.ReadingTimerSnapshot
import com.dollchestra.aperire.domain.reader.TtsPlaybackState
import com.dollchestra.aperire.ui.components.book.BOOK_COVER_VIRTUAL_URL
import com.dollchestra.aperire.ui.library.androidBookshelfTextBucketResolver
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModel(
    val bookId: Long,
    val initialChapterIndex: Int? = null,
    private val repository: BookRepository,
    private val annotationRepository: AnnotationRepository,
    private val bookLibraryService: BookLibraryService,
    private val settingsStore: ReadingSettingsStore,
    private val bookshelfSettingsStore: BookshelfSettingsStore,
    private val backgroundJob: CompletableJob = SupervisorJob(),
    private val backgroundScope: CoroutineScope = CoroutineScope(backgroundJob + Dispatchers.IO),
    private val navigationWatchdogTimeoutMs: Long = NAVIGATION_WATCHDOG_TIMEOUT_MS,
    private val sessionPauseGraceMs: Long = SESSION_PAUSE_GRACE_MS,
    private val minSessionDurationMs: Long = MIN_READING_SESSION_DURATION_MS,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val ensureBook: suspend (Long) -> Book? = bookLibraryService::ensureFreshBook,
    private val onReadingSessionFinished: (() -> Unit)? = null,
    private val ttsController: TtsPlaybackController? = null,
    private val coverSearchService: CoverSearchService? = null,
    val bookshelfCategoryKey: String? = null,
    private val categoryRepository: CategoryRepository? = null,
    private val textBucketResolverFactory: (BookshelfIndexLocale) -> BookshelfTextBucketResolver = ::bookshelfTextBucketResolver,
    val onlineExtensionId: String? = null,
    val onlineWorkId: String? = null,
    val onlineChapterId: String? = null,
    val onlineInitialTitle: String? = null,
    private val extensionRepository: ExtensionRepositoryManager? = null,
    private val extensionDownloadExecutor: ExtensionDownloadExecutor? = null,
    private val onlineChapterAssetLoader: OnlineChapterAssetLoader? = null,
) : ViewModel() {

    constructor(
        application: Application,
        bookId: Long,
        initialChapterIndex: Int? = null,
        bookshelfCategoryKey: String? = null,
        onlineExtensionId: String? = null,
        onlineWorkId: String? = null,
        onlineChapterId: String? = null,
        onlineInitialTitle: String? = null,
    ) : this(
        bookId = bookId,
        initialChapterIndex = initialChapterIndex,
        repository = AppDataRegistry.bookRepository(application),
        annotationRepository = AppDataRegistry.annotationRepository(application),
        bookLibraryService = AppDataRegistry.bookLibraryService(application),
        settingsStore = AppDataRegistry.readingSettingsStore(application),
        bookshelfSettingsStore = AppDataRegistry.bookshelfSettingsStore(application),
        onReadingSessionFinished = {
            AppDataRegistry.cloudAutoSyncManager(application).requestSyncAfterReading()
        },
        ttsController = AppDataRegistry.ttsPlaybackController(application),
        coverSearchService = AppDataRegistry.coverSearchService(application),
        bookshelfCategoryKey = bookshelfCategoryKey,
        categoryRepository = AppDataRegistry.categoryRepository(application),
        textBucketResolverFactory = ::androidBookshelfTextBucketResolver,
        onlineExtensionId = onlineExtensionId,
        onlineWorkId = onlineWorkId,
        onlineChapterId = onlineChapterId,
        onlineInitialTitle = onlineInitialTitle,
        extensionRepository = AppDataRegistry.extensionRepositoryManager(application),
        extensionDownloadExecutor = AppDataRegistry.extensionDownloadExecutor(application),
        onlineChapterAssetLoader = AppDataRegistry.onlineChapterAssetLoader(application),
    )

    companion object {
        private const val TAG = "ReaderViewModel"
        const val NAVIGATION_WATCHDOG_TIMEOUT_MS = 5000L
        const val ONLINE_NAVIGATION_WATCHDOG_TIMEOUT_MS = 20_000L
        const val SESSION_PAUSE_GRACE_MS = 500L
        const val MIN_READING_SESSION_DURATION_MS = 10_000L
        const val PROGRESS_PERSIST_INTERVAL_MS = 3000L
        const val PROGRESS_PERSIST_DEBOUNCE_MS = 300L
        const val AUTO_SCROLL_UI_UPDATE_INTERVAL_MS = 2000L
        const val FLOW_SUBSCRIPTION_TIMEOUT_MS = 5000L
        const val BOOKMARK_SNIPPET_LENGTH = 50
        const val SEARCH_DEBOUNCE_MS = 250L

        fun provideFactory(
            application: Application,
            bookId: Long,
            initialChapterIndex: Int? = null,
            bookshelfCategoryKey: String? = null,
            onlineExtensionId: String? = null,
            onlineWorkId: String? = null,
            onlineChapterId: String? = null,
            onlineInitialTitle: String? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                application = application,
                bookId = bookId,
                initialChapterIndex = initialChapterIndex,
                bookshelfCategoryKey = bookshelfCategoryKey,
                onlineExtensionId = onlineExtensionId,
                onlineWorkId = onlineWorkId,
                onlineChapterId = onlineChapterId,
                onlineInitialTitle = onlineInitialTitle,
            ) as T
        }
    }

    // region 1. Entry & State Contracts
    private val _activeBookId = MutableStateFlow(bookId)
    val activeBookId: Long
        get() = _activeBookId.value

    val settings: StateFlow<ReadingSettings> = settingsStore.settingsState

    val bookmarks: StateFlow<List<Bookmark>> = _activeBookId
        .flatMapLatest { id ->
            if (id <= 0L) flowOf(emptyList()) else annotationRepository.getBookmarks(id)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FLOW_SUBSCRIPTION_TIMEOUT_MS),
            initialValue = emptyList()
        )

    private val effectiveBookshelfSettings: StateFlow<BookshelfSettings> = bookshelfSettingsStore.settingsState
        .map { it.resolveForCategoryKey(bookshelfCategoryKey) }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FLOW_SUBSCRIPTION_TIMEOUT_MS),
            initialValue = BookshelfSettings.DEFAULT
        )

    private val activeCategoryBookIdsFlow = BookshelfCategory.Custom.parseIdOrNull(bookshelfCategoryKey)
        ?.let { customCategoryId ->
            categoryRepository?.observeCategoryBookIdMap()
                ?.map<Map<Long, Set<Long>>, Set<Long>?> { it[customCategoryId].orEmpty() }
                ?.distinctUntilChanged()
        }
        ?: flowOf(null)

    private val _uiState: MutableStateFlow<ReaderUiState>
    val uiState: StateFlow<ReaderUiState>

    // 锚定进入阅读器时的初始 bookId 作为队列作用域基准；剥离高频进度流并在 Default 线程重排，避免翻页触发全书架排序。
    val adjacentBooksState: StateFlow<ReaderAdjacentBooksState> = combine(
        _activeBookId,
        repository.getAllBooks(),
        effectiveBookshelfSettings,
        activeCategoryBookIdsFlow
    ) { currentId, books, shelfSettings, categoryBookIds ->
        if (currentId <= 0L || _uiState.value.isEphemeralOnline) {
            return@combine ReaderAdjacentBooksState()
        }
        val anchorId = if (bookId > 0L) bookId else currentId
        val anchorBook = books.firstOrNull { it.id == anchorId }
            ?: _uiState.value.book?.takeIf { it.id == anchorId }
            ?: return@combine ReaderAdjacentBooksState()

        val indexLocale = resolveBookshelfIndexLocale()
        val resolved = resolveBookDetailCarouselBooks(
            anchorBook = anchorBook,
            allBooks = books,
            settings = shelfSettings,
            activeBookId = currentId,
            categoryBookIds = categoryBookIds,
            indexLocale = indexLocale,
            textBucketResolver = textBucketResolverFactory(indexLocale)
        )
        val currentIdx = resolved.indexOfFirst { it.id == currentId }
        ReaderAdjacentBooksState(
            books = resolved,
            currentIndex = currentIdx,
            prevBook = resolved.getOrNull(currentIdx - 1),
            nextBook = if (currentIdx >= 0) resolved.getOrNull(currentIdx + 1) else null
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FLOW_SUBSCRIPTION_TIMEOUT_MS),
            initialValue = ReaderAdjacentBooksState()
        )

    val bookProgressMap: StateFlow<Map<Long, ReadingProgress>> = repository.getAllProgress()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FLOW_SUBSCRIPTION_TIMEOUT_MS),
            initialValue = emptyMap()
        )

    private val _searchState = MutableStateFlow(BookSearchState())
    val searchState: StateFlow<BookSearchState> = _searchState.asStateFlow()

    val ttsState: StateFlow<TtsPlaybackState> =
        ttsController?.state ?: MutableStateFlow(TtsPlaybackState.IDLE)

    val ttsSleepTimerRemainingSec: StateFlow<Int> =
        ttsController?.sleepTimerRemainingSec ?: MutableStateFlow(0)

    private var saveProgressJob: Job? = null
    private var searchJob: Job? = null
    private var loadBookJob: Job? = null
    private var stageTwoJob: Job? = null
    private var lastPersistTime: Long = 0L
    // 自动滚动期间冻结高频 UI 状态（ReaderScreen/状态栏/侧边轨）更新，降低宿主重组与 WebView 抢帧。
    // 持久化、阅读统计与 WPM 计算仍按原始进度节奏运行；暂停/切章/退出时立即冲刷最新 UI 进度。
    private var readingChromeBlocking: Boolean = false
    private var pendingAutoScrollUiProgress: PendingAutoScrollUiProgress? = null
    private var pendingAutoScrollWordsPerMinute: Float? = null
    private var lastAutoScrollUiEmitAt: Long = 0L
    private var watchdogJob: Job? = null

    private data class PendingAutoScrollUiProgress(
        val chapterIndex: Int,
        val charOffset: Int,
        val chapterProgress: Float,
        val currentPage: Int,
        val totalPages: Int,
        val progressPercent: Float,
        val snippet: String,
        val epoch: Long,
    )
    private var jumpHistoryExpiryJob: Job? = null
    private var isJumpTrailMenuExpanded: Boolean = false
    private val currentEpoch = AtomicLong(1L)
    private val bookLoadEpoch = AtomicLong(0L)
    private val bookmarkMutex = Mutex()
    private val addToShelfMutex = Mutex()
    private var sessionState: ReadingSessionState = ReadingSessionState.Inactive
    private val readTracker = ContinuousReadingTracker()
    private val chapterPageCounts = HashMap<Int, Int>()
    private val paceTracker = ReaderStatusBarMath.ReadingPaceTracker()
    private var paceBookId: Long = -1L
    private var ephemeralDetailCache: RemoteWorkDetail? = null
    private var ephemeralTocCache: List<RemoteTocNode>? = null
    private val isEphemeralActive: Boolean
        get() = _uiState.value.isEphemeralOnline || activeBookId <= 0L

    private val _readingWordsPerMinute = MutableStateFlow(ReaderStatusBarMath.DEFAULT_MIXED_WORDS_PER_MINUTE)
    val readingWordsPerMinute: StateFlow<Float> = _readingWordsPerMinute.asStateFlow()

    private val _sessionTimerState = MutableStateFlow(SessionTimerState())
    val readingTimerSnapshot: StateFlow<ReadingTimerSnapshot> = combine(
        _sessionTimerState,
        repository.observeReadingSessions()
    ) { sessionTimer, sessions ->
        val now = clockMillis()
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        ReadingTimerSnapshot(
            activeSessionStartedAtMs = sessionTimer.activeSessionStartedAtMs,
            pausedSessionDurationMs = sessionTimer.pausedSessionDurationMs,
            todayCompletedDurationMs = ReaderStatusBarMath.calculateTodayCompletedDurationMs(
                sessions = sessions,
                today = today,
                zone = zone
            ),
            todayEpochDay = today.toEpochDay()
        )
    }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FLOW_SUBSCRIPTION_TIMEOUT_MS),
            initialValue = ReadingTimerSnapshot()
        )

    init {
        val isOnlineLaunch = bookId <= 0L && !onlineExtensionId.isNullOrBlank() && !onlineWorkId.isNullOrBlank()
        val peekedBook = if (!isOnlineLaunch && bookId > 0L) repository.peekBook(bookId) else null
        val peekedChapters = if (!isOnlineLaunch && bookId > 0L) repository.peekChapters(bookId) else null
        val peekedProgress = if (!isOnlineLaunch && bookId > 0L) repository.peekProgress(bookId) else null
        val initialLoadGen = bookLoadEpoch.incrementAndGet()

        val initialSeeded: SeededReadySnapshot?
        val initialState = if (peekedBook != null && !peekedChapters.isNullOrEmpty()) {
            val state = buildStageOneReadyState(
                book = peekedBook,
                chapters = peekedChapters,
                progress = peekedProgress,
                landing = BookSwitchLanding.Resume,
                explicitInitialChapterIndex = initialChapterIndex
            )
            initialSeeded = SeededReadySnapshot(peekedBook, peekedChapters.size, peekedProgress)
            state
        } else {
            initialSeeded = null
            val parsedKey = peekedBook?.parseOnlineExtensionKey()
            ReaderUiState(
                book = peekedBook,
                navigationPhase = ReaderNavigationPhase.Idle(initialChapterIndex ?: 0),
                isEphemeralOnline = isOnlineLaunch,
                onlineExtensionId = onlineExtensionId ?: parsedKey?.first,
                onlineWorkId = onlineWorkId ?: parsedKey?.second,
            )
        }
        _uiState = MutableStateFlow(initialState)
        uiState = _uiState.asStateFlow()

        if (initialSeeded != null) {
            syncPaceBaselineIfNeeded(peekedBook, initialState.currentProgressPercent)
            (initialState.navigationPhase as? ReaderNavigationPhase.Seeking)?.let {
                startNavigationWatchdog(it.epoch)
            }
            beginReadingSessionIfReady()
            launchStageTwoMetadataEnrichment(peekedBook!!, peekedChapters!!, initialLoadGen)
        }

        viewModelScope.launch {
            var lastLayoutSignature: Int? = null
            settingsStore.settingsFlow.collect { readingSettings ->
                val currentSig = readingSettings.computeLayoutSignature()
                if (lastLayoutSignature != null && lastLayoutSignature != currentSig) {
                    chapterPageCounts.clear()
                }
                lastLayoutSignature = currentSig
            }
        }
        if (isOnlineLaunch) {
            loadOnlineEntry(
                extensionId = onlineExtensionId,
                workId = onlineWorkId,
                targetChapterId = onlineChapterId,
                explicitInitialChapterIndex = initialChapterIndex,
                loadGen = initialLoadGen,
            )
        } else {
            loadBook(
                targetBookId = bookId,
                landing = BookSwitchLanding.Resume,
                explicitInitialChapterIndex = initialChapterIndex,
                initialSeededSnapshot = initialSeeded,
                loadGen = initialLoadGen
            )
        }
    }
    // endregion

    // region 2. Public Actions & Interactions
    fun resumeReadingSession() {
        if (isEphemeralActive) return
        val now = clockMillis()
        when (val current = sessionState) {
            ReadingSessionState.Inactive -> {
                val state = _uiState.value
                if (state.contentState == BookContentState.Ready && state.chapters.isNotEmpty()) {
                    sessionState = createActiveSession(now = now, chapterIndex = state.currentChapterIndex)
                    syncSessionTimerState(now)
                    paceTracker.resetAnchor(now, state.currentProgressPercent)
                } else if (state.contentState is BookContentState.Loading) {
                    sessionState = ReadingSessionState.PendingStart
                    syncSessionTimerState(now)
                }
            }
            ReadingSessionState.PendingStart,
            is ReadingSessionState.Active -> Unit
            is ReadingSessionState.GracePaused -> {
                current.commitJob.cancel()
                sessionState = ReadingSessionState.Active(
                    snapshot = current.snapshot,
                    continuousWindowStartedAt = current.continuousWindowStartedAt ?: now
                )
                syncSessionTimerState(now)
                paceTracker.resetAnchor(now, _uiState.value.currentProgressPercent)
            }
        }
    }

    fun pauseReadingSession() {
        if (isEphemeralActive) return
        val pauseNow = clockMillis()
        when (val current = sessionState) {
            ReadingSessionState.Inactive,
            is ReadingSessionState.GracePaused -> Unit
            ReadingSessionState.PendingStart -> {
                sessionState = ReadingSessionState.Inactive
                syncSessionTimerState(pauseNow)
            }
            is ReadingSessionState.Active -> {
                lateinit var commitJob: Job
                commitJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
                    delay(sessionPauseGraceMs)
                    val paused = sessionState as? ReadingSessionState.GracePaused ?: return@launch
                    if (paused.commitJob !== commitJob) return@launch
                    val now = clockMillis()
                    sessionState = ReadingSessionState.Inactive
                    syncSessionTimerState(now)
                    val session = buildReadingSessionOrNull(paused.snapshot, endedAt = now) ?: return@launch
                    launchBackgroundIo("Failed to record reading session") {
                        repository.recordReadingSession(session)
                    }
                }
                sessionState = ReadingSessionState.GracePaused(
                    snapshot = current.snapshot,
                    continuousWindowStartedAt = current.continuousWindowStartedAt,
                    commitJob = commitJob
                )
                syncSessionTimerState(pauseNow)
                paceTracker.resetAnchor()
                commitJob.start()
            }
        }
    }

    fun switchToPrevBook(): Boolean {
        val target = adjacentBooksState.value.prevBook ?: return false
        switchToBook(target.id, BookSwitchLanding.End)
        return true
    }

    fun switchToNextBook(): Boolean {
        val target = adjacentBooksState.value.nextBook ?: return false
        switchToBook(target.id, BookSwitchLanding.Start)
        return true
    }

    fun selectRelatedBook(targetBookId: Long) {
        switchToBook(targetBookId, BookSwitchLanding.Resume)
    }

    fun switchToBook(
        targetBookId: Long,
        landing: BookSwitchLanding = BookSwitchLanding.Resume
    ) {
        val previousBookId = activeBookId
        if (targetBookId == previousBookId) return

        flushPendingAutoScrollUiProgress()
        val wasSessionTracking = sessionState !is ReadingSessionState.Inactive
        val settledSession = settleReadingSessionOnClear(previousBookId)
        val pendingProgress = currentReadingProgress(previousBookId)

        cancelTransientJobs(includeLoadAndSearch = true)
        _searchState.value = BookSearchState()
        persistOutgoingState(pendingProgress, settledSession)

        chapterPageCounts.clear()
        isJumpTrailMenuExpanded = false
        lastPersistTime = 0L
        currentEpoch.incrementAndGet()
        val loadGen = bookLoadEpoch.incrementAndGet()

        _activeBookId.value = targetBookId
        if (wasSessionTracking) {
            sessionState = ReadingSessionState.PendingStart
            syncSessionTimerState()
        }

        val peekedBook = repository.peekBook(targetBookId)
            ?: adjacentBooksState.value.books.firstOrNull { it.id == targetBookId }
        val peekedChapters = repository.peekChapters(targetBookId)
        val peekedProgress = repository.peekProgress(targetBookId)
            ?: bookProgressMap.value[targetBookId]

        val seededSnapshot = if (peekedBook != null && !peekedChapters.isNullOrEmpty()) {
            applyStageOneReady(
                book = peekedBook,
                chapters = peekedChapters,
                progress = peekedProgress,
                landing = landing,
                explicitInitialChapterIndex = null,
                loadGen = loadGen
            )
            SeededReadySnapshot(peekedBook, peekedChapters.size, peekedProgress)
        } else {
            _uiState.value = ReaderUiState(
                book = peekedBook,
                contentState = BookContentState.Loading
            )
            null
        }

        loadBook(
            targetBookId = targetBookId,
            landing = landing,
            explicitInitialChapterIndex = null,
            initialSeededSnapshot = seededSnapshot,
            loadGen = loadGen
        )
    }

    fun switchChapterToLastPage(chapterIndex: Int) {
        val isCover = _uiState.value.isChapterCover(chapterIndex)
        switchChapter(
            chapterIndex = chapterIndex,
            targetCharOffset = if (isCover) 0 else Int.MAX_VALUE,
            targetChapterProgress = if (isCover) 0f else 1.0f,
            isJump = false
        )
    }

    fun switchChapter(
        chapterIndex: Int,
        targetCharOffset: Int = 0,
        targetChapterProgress: Float = 0f,
        targetImagePath: String? = null,
        targetAnchor: String? = null,
        isJump: Boolean = true,
        recordHistory: Boolean = isJump
    ) {
        flushPendingAutoScrollUiProgress()
        val state = _uiState.value
        val total = state.chapters.size
        require(chapterIndex in 0 until total) { "Chapter index $chapterIndex out of bounds [0, $total)" }

        val now = clockMillis()
        val updatedJumpHistory = if (isJump && recordHistory && state.contentState == BookContentState.Ready) {
            val currentAnchor = buildCurrentAnchor(state, now)
            val destinationAnchor = ReadingAnchor(
                chapterIndex = chapterIndex,
                chapterTitle = state.chapters.getOrNull(chapterIndex)?.title.orEmpty(),
                charOffset = if (targetCharOffset == Int.MAX_VALUE) 0 else targetCharOffset,
                chapterProgress = targetChapterProgress,
                progressPercent = state.currentProgressPercent
            )
            if (ReadingJumpHistory.isEquivalentLocation(currentAnchor, destinationAnchor)) {
                ReadingJumpHistory.pruneExpired(state.jumpHistory, now)
            } else {
                ReadingJumpHistory.record(state.jumpHistory, currentAnchor, now)
            }
        } else {
            ReadingJumpHistory.pruneExpired(state.jumpHistory, now)
        }

        if (isJump) {
            resetContinuousReading()
            paceTracker.resetAnchor(now, progressPercent = null)
        }

        watchdogJob?.cancel()
        watchdogJob = null

        val percent = ReaderSeekMath.calculateGlobalProgress(
            chapterIndex = chapterIndex,
            chapterProgress = targetChapterProgress,
            chapterByteOffsets = state.chapterByteOffsets,
            totalBytes = state.totalBytes
        )

        val isToEnd = targetCharOffset == Int.MAX_VALUE
        val isCoverChapter = state.isChapterCover(chapterIndex)
        val (initialPage, knownTotalPages) = resolveInitialPageForChapter(
            chapterIndex = chapterIndex,
            targetChapterProgress = if (isCoverChapter) 0f else targetChapterProgress,
            isToEnd = isToEnd
        )

        if (isCoverChapter) {
            _uiState.update {
                it.copy(
                    currentChapterIndex = chapterIndex,
                    initialCharOffset = 0,
                    initialChapterProgress = 0f,
                    targetImagePath = null,
                    targetAnchor = null,
                    currentProgressPercent = percent,
                    currentChapterProgress = 0f,
                    currentCharOffset = 0,
                    currentSnippet = "",
                    navigationPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = chapterIndex),
                    currentPage = initialPage,
                    totalPages = knownTotalPages,
                    jumpHistory = updatedJumpHistory
                )
            }
            scheduleJumpHistoryExpiration()
            updateProgress(
                chapterIndex = chapterIndex,
                charOffset = 0,
                chapterProgress = 0f,
                currentPage = initialPage,
                totalPages = knownTotalPages,
                immediate = true
            )
            return
        }

        val epoch = currentEpoch.incrementAndGet()
        val confirmedChapter = state.navigationPhase.confirmedChapterIndex
        val nextLoadStatus = if (state.isOnlineStreaming) {
            ReaderChapterLoadStatus.Loading(chapterIndex)
        } else {
            ReaderChapterLoadStatus.Idle
        }
        _uiState.update {
            it.copy(
                initialCharOffset = targetCharOffset,
                initialChapterProgress = targetChapterProgress,
                targetImagePath = targetImagePath,
                targetAnchor = targetAnchor,
                currentProgressPercent = percent,
                currentChapterProgress = targetChapterProgress,
                currentCharOffset = if (isToEnd) 0 else targetCharOffset,
                currentSnippet = if (chapterIndex != state.currentChapterIndex) "" else state.currentSnippet,
                navigationPhase = ReaderNavigationPhase.Seeking(
                    confirmedChapterIndex = confirmedChapter,
                    targetChapterIndex = chapterIndex,
                    epoch = epoch,
                    isResync = false
                ),
                currentPage = initialPage,
                totalPages = knownTotalPages,
                jumpHistory = updatedJumpHistory,
                chapterLoadStatus = nextLoadStatus
            )
        }
        scheduleJumpHistoryExpiration()
        startNavigationWatchdog(epoch)

        if (!isToEnd) {
            updateProgress(
                chapterIndex = chapterIndex,
                charOffset = targetCharOffset,
                chapterProgress = targetChapterProgress,
                currentPage = initialPage,
                totalPages = knownTotalPages,
                immediate = true,
                epoch = epoch
            )
        }
    }

    fun jumpToTrailAnchor(index: Int): ReadingAnchor? {
        val state = _uiState.value
        val now = clockMillis()
        val currentAnchor = if (state.contentState == BookContentState.Ready) {
            buildCurrentAnchor(state, now)
        } else {
            null
        }
        val (anchor, remaining) = ReadingJumpHistory.select(
            history = state.jumpHistory,
            targetIndex = index,
            currentAnchor = currentAnchor,
            nowMs = now
        )
        if (anchor == null || anchor.chapterIndex !in state.chapters.indices) {
            if (remaining != state.jumpHistory) {
                _uiState.update { it.copy(jumpHistory = remaining) }
                scheduleJumpHistoryExpiration()
            }
            return null
        }
        _uiState.update { it.copy(jumpHistory = remaining) }
        switchChapter(
            chapterIndex = anchor.chapterIndex,
            targetCharOffset = anchor.charOffset,
            targetChapterProgress = anchor.chapterProgress,
            isJump = true,
            recordHistory = false
        )
        return anchor
    }

    fun jumpBack(): ReadingAnchor? = jumpToTrailAnchor(0)

    fun setJumpTrailMenuExpanded(expanded: Boolean) {
        if (isJumpTrailMenuExpanded == expanded) return
        isJumpTrailMenuExpanded = expanded
        if (expanded) {
            jumpHistoryExpiryJob?.cancel()
            jumpHistoryExpiryJob = null
        } else {
            pruneExpiredJumpHistory()
        }
    }

    fun pruneExpiredJumpHistory() {
        val now = clockMillis()
        val current = _uiState.value.jumpHistory
        val pruned = ReadingJumpHistory.pruneExpired(current, now)
        if (pruned != current) {
            _uiState.update { it.copy(jumpHistory = pruned) }
        }
        scheduleJumpHistoryExpiration()
    }

    fun recordInChapterJumpOrigin() {
        val state = _uiState.value
        if (state.chapters.isEmpty()) return
        val now = clockMillis()
        val updated = ReadingJumpHistory.record(state.jumpHistory, buildCurrentAnchor(state, now), now)
        if (updated != state.jumpHistory) {
            _uiState.update { it.copy(jumpHistory = updated) }
            scheduleJumpHistoryExpiration()
        }
    }

    fun seekToGlobalProgress(percent: Float) {
        val state = _uiState.value
        val target = ReaderSeekMath.seekToGlobalProgress(
            percent = percent,
            totalBytes = state.totalBytes,
            chapterByteOffsets = state.chapterByteOffsets,
            chaptersCount = state.chapters.size
        ) ?: return
        switchChapter(target.chapterIndex, targetChapterProgress = target.chapterProgress)
    }

    suspend fun toggleBookmark(charOffset: Int): Boolean = bookmarkMutex.withLock {
        if (isEphemeralActive) {
            val promotedId = addCurrentOnlineBookToShelf().getOrNull() ?: return@withLock false
            if (promotedId <= 0L) return@withLock false
        }
        val currentBookId = activeBookId
        if (currentBookId <= 0L) return@withLock false
        val chapterIndex = _uiState.value.currentChapterIndex
        val existingBookmarks = annotationRepository.getBookmarks(currentBookId).first()
        val found = existingBookmarks.find { it.matchesOffset(chapterIndex, charOffset) }
        if (found != null) {
            annotationRepository.deleteBookmark(found.id)
            false
        } else {
            val chapterTitle = _uiState.value.chapters.getOrNull(chapterIndex)?.title ?: "Chapter ${chapterIndex + 1}"
            val snippet = repository.getChapterSnippet(currentBookId, chapterIndex, BOOKMARK_SNIPPET_LENGTH)
                .ifBlank { chapterTitle }
            annotationRepository.addBookmark(
                Bookmark(
                    bookId = currentBookId,
                    chapterIndex = chapterIndex,
                    charOffset = charOffset,
                    title = chapterTitle,
                    snippet = snippet
                )
            )
            true
        }
    }

    /**
     * 临时在线试读一键入架：复用当前 `bookUuid` 落盘元数据与目录并迁移临时缓存，保持阅读画面原地无感转正。
     */
    suspend fun addCurrentOnlineBookToShelf(): Result<Long> = addToShelfMutex.withLock {
        val state = _uiState.value
        val currentBook = state.book
        if (!state.isEphemeralOnline && activeBookId > 0L) {
            return@withLock Result.success(activeBookId)
        }
        val executor = extensionDownloadExecutor
            ?: return@withLock Result.failure(IllegalStateException("Extension executor unavailable"))
        val extId = state.onlineExtensionId ?: currentBook?.parseOnlineExtensionKey()?.first
            ?: return@withLock Result.failure(IllegalStateException("Missing extension id"))
        val workId = state.onlineWorkId ?: currentBook?.parseOnlineExtensionKey()?.second
            ?: return@withLock Result.failure(IllegalStateException("Missing work id"))

        _uiState.update { it.copy(isAddingToShelf = true) }
        return@withLock try {
            val newBookId = executor.addWorkToShelf(
                extensionId = extId,
                workId = workId,
                preloadedDetail = ephemeralDetailCache,
                preloadedToc = ephemeralTocCache,
                ephemeralUuidToMigrate = currentBook?.bookUuid,
            )
            val persistedBook = repository.getBook(newBookId)
            val persistedChapters = repository.getChapters(newBookId)
            val latestState = _uiState.value
            val resolvedChapterIdx = latestState.currentChapterIndex
                .coerceIn(0, (persistedChapters.size - 1).coerceAtLeast(0))
            val now = clockMillis()
            val initialProgress = ReadingProgress(
                bookId = newBookId,
                resumeChapterIndex = resolvedChapterIdx,
                resumeCharOffset = latestState.currentCharOffset,
                resumeChapterProgress = latestState.currentChapterProgress,
                resumeProgressPercent = latestState.currentProgressPercent,
                readChapterIndex = resolvedChapterIdx,
                readCharOffset = latestState.currentCharOffset,
                readChapterProgress = latestState.currentChapterProgress,
                readProgressPercent = latestState.currentProgressPercent,
                updatedAt = now,
            )
            repository.saveProgress(initialProgress, force = true)
            repository.updateLastRead(newBookId, now)

            _activeBookId.value = newBookId
            _uiState.update { current ->
                current.copy(
                    book = persistedBook ?: current.book?.copy(id = newBookId),
                    chapters = persistedChapters.ifEmpty { current.chapters },
                    isEphemeralOnline = false,
                    isAddingToShelf = false,
                )
            }
            resumeReadingSession()
            Result.success(newBookId)
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(isAddingToShelf = false) }
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to add online book $extId/$workId to shelf", t)
            _uiState.update { it.copy(isAddingToShelf = false) }
            Result.failure(t)
        }
    }

    fun retryCurrentChapter() {
        val state = _uiState.value
        if (state.contentState is BookContentState.Error) {
            val extId = state.onlineExtensionId ?: onlineExtensionId
            val workId = state.onlineWorkId ?: onlineWorkId
            val loadGen = bookLoadEpoch.incrementAndGet()
            if (activeBookId <= 0L && !extId.isNullOrBlank() && !workId.isNullOrBlank()) {
                loadOnlineEntry(
                    extensionId = extId,
                    workId = workId,
                    targetChapterId = onlineChapterId,
                    explicitInitialChapterIndex = initialChapterIndex,
                    loadGen = loadGen,
                )
            } else if (activeBookId > 0L) {
                loadBook(
                    targetBookId = activeBookId,
                    landing = BookSwitchLanding.Resume,
                    explicitInitialChapterIndex = initialChapterIndex,
                    initialSeededSnapshot = null,
                    loadGen = loadGen,
                )
            }
            return
        }

        val failedIndex = (state.chapterLoadStatus as? ReaderChapterLoadStatus.Error)?.chapterIndex
            ?: state.currentChapterIndex
        if (failedIndex in state.chapters.indices) {
            switchChapter(
                chapterIndex = failedIndex,
                targetCharOffset = state.initialCharOffset,
                targetChapterProgress = state.initialChapterProgress,
                isJump = false,
                recordHistory = false,
            )
        }
    }

    fun onResumeAfterPotentialLogin() {
        val state = _uiState.value
        val authBlockedChapter =
            (state.chapterLoadStatus as? ReaderChapterLoadStatus.Error)?.kind == ReaderOnlineErrorKind.AUTH_REQUIRED
        val authBlockedContent =
            ((state.contentState as? BookContentState.Error)?.reason as? BookContentErrorReason.LoadFailed)
                ?.onlineErrorKind == ReaderOnlineErrorKind.AUTH_REQUIRED
        if (authBlockedChapter || authBlockedContent) {
            retryCurrentChapter()
        }
    }

    fun toggleBookmarkAtCurrentOffset() {
        val offset = _uiState.value.currentCharOffset
        viewModelScope.launch { toggleBookmark(offset) }
    }

    fun deleteBookmark(bookmarkId: Long) {
        viewModelScope.launch { annotationRepository.deleteBookmark(bookmarkId) }
    }

    fun jumpToBookmark(bookmark: Bookmark) {
        switchChapter(chapterIndex = bookmark.chapterIndex, targetCharOffset = bookmark.charOffset, isJump = true)
    }

    fun setAutoTurnEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) settingsStore.updateAutoScrollEnabled(false)
            settingsStore.updateAutoTurnEnabled(enabled)
        }
    }

    fun setAutoScrollEnabled(enabled: Boolean) {
        if (!enabled) {
            flushPendingAutoScrollUiProgress()
        }
        viewModelScope.launch {
            if (enabled) {
                settingsStore.updateAutoTurnEnabled(false)
                if (settings.value.pageMode != PageMode.Scroll) {
                    settingsStore.updatePageMode(PageMode.Scroll)
                }
            }
            settingsStore.updateAutoScrollEnabled(enabled)
        }
    }

    fun updateAutoScrollSpeedLinesPerMinute(linesPerMinute: Int) {
        val clamped = linesPerMinute.coerceIn(
            ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
            ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
        )
        viewModelScope.launch { settingsStore.updateAutoScrollSpeedLinesPerMinute(clamped) }
    }

    fun toggleAutoTurn() = setAutoTurnEnabled(!settings.value.autoTurnEnabled)

    fun updateAutoTurnIntervalSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(
            ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS,
            ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS
        )
        viewModelScope.launch { settingsStore.updateAutoTurnIntervalSeconds(clamped) }
    }

    fun cycleThemeMode() {
        viewModelScope.launch { settingsStore.updateThemeMode(settings.value.themeMode.next()) }
    }

    fun updateDockActionOrder(order: List<ReaderDockAction>) {
        viewModelScope.launch { settingsStore.updateDockActionOrder(order) }
    }

    fun updateBrightness(followSystem: Boolean, brightness: Float) {
        viewModelScope.launch { settingsStore.updateBrightness(followSystem, brightness) }
    }

    fun togglePageMode() {
        viewModelScope.launch {
            val nextMode = if (settings.value.pageMode == PageMode.Paged) PageMode.Scroll else PageMode.Paged
            settingsStore.updatePageMode(nextMode)
        }
    }

    fun toggleBookStyle() {
        viewModelScope.launch {
            val current = settings.value
            val nextOverride = !current.overrideBookFont && !current.overrideBookLayout
            settingsStore.updateBookStyleOverride(overrideFont = nextOverride, overrideLayout = nextOverride)
        }
    }

    fun toggleKeepScreenOn() {
        viewModelScope.launch { settingsStore.updateKeepScreenOn(!settings.value.keepScreenOn) }
    }

    fun toggleOneHandedMode() {
        viewModelScope.launch { settingsStore.updateOneHandedMode(!settings.value.oneHandedMode) }
    }

    fun ensureTtsCatalogLoaded() {
        ttsController?.ensureCatalogLoaded()
    }

    fun toggleTtsPlayPause() {
        withPersistedBookId { resolvedBookId ->
            val state = _uiState.value
            ttsController?.togglePlayPause(
                fallbackBookId = resolvedBookId,
                fallbackChapterIndex = state.currentChapterIndex,
                fallbackBlockIndex = state.currentCharOffset
            )
        }
    }

    fun startTtsFromAnchor(blockIndex: Int, charOffset: Int = 0) {
        withPersistedBookId { resolvedBookId ->
            ttsController?.startReading(
                bookId = resolvedBookId,
                chapterIndex = _uiState.value.currentChapterIndex,
                startBlockIndex = blockIndex.coerceAtLeast(0),
                startCharOffset = charOffset.coerceAtLeast(0)
            )
        }
    }

    fun stopTts() { ttsController?.stop() }

    fun skipTtsNextSentence() { ttsController?.skipNextSentence() }

    fun skipTtsPreviousSentence() { ttsController?.skipPreviousSentence() }

    fun updateTtsSpeechRate(rate: Float) { ttsController?.updateSpeechRate(rate) }

    fun selectTtsEngine(engineId: String) { ttsController?.selectEngine(engineId) }

    fun selectTtsVoice(voiceId: String) { ttsController?.selectVoice(voiceId) }

    fun setTtsSleepTimer(minutes: Int) { ttsController?.setSleepTimer(minutes) }

    fun updateSearchQuery(query: String, immediate: Boolean = false) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.value = BookSearchState(query = query)
            return
        }
        _searchState.value = BookSearchState(
            query = query,
            isSearching = true,
            searchedChapters = 0,
            totalChapters = _uiState.value.chapters.size
        )
        searchJob = viewModelScope.launch {
            val searchBookId = activeBookId
            val ephemeralBook = _uiState.value.book?.takeIf { isEphemeralActive }
            val ephemeralChapters = if (ephemeralBook != null) _uiState.value.chapters else emptyList()
            if (!immediate) delay(SEARCH_DEBOUNCE_MS)
            try {
                if (ephemeralBook != null) {
                    searchEphemeralOnlineChapters(ephemeralBook, ephemeralChapters, query, trimmed)
                    return@launch
                }

                val finalBatch = repository.searchBook(
                    bookId = searchBookId,
                    query = trimmed,
                    onProgress = { batch ->
                        _searchState.update { current ->
                            if (current.query != query || activeBookId != searchBookId) current else current.copy(
                                searchedChapters = batch.searchedChapters,
                                totalChapters = batch.totalChapters,
                                results = batch.matches,
                                hasMoreTruncated = batch.truncated,
                                skippedUncachedChapters = batch.skippedUncachedChapters,
                            )
                        }
                    }
                )
                _searchState.update { current ->
                    if (current.query != query || activeBookId != searchBookId) current else current.copy(
                        isSearching = false,
                        searchedChapters = finalBatch.searchedChapters,
                        totalChapters = finalBatch.totalChapters,
                        results = finalBatch.matches,
                        hasMoreTruncated = finalBatch.truncated,
                        skippedUncachedChapters = finalBatch.skippedUncachedChapters,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Book search failed for query: $trimmed", t)
                _searchState.update { current ->
                    if (current.query != query) current else current.copy(isSearching = false)
                }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        searchJob = null
        _searchState.value = BookSearchState()
    }

    fun jumpToSearchMatch(match: BookSearchMatch) {
        if (match.chapterIndex !in _uiState.value.chapters.indices) return
        _searchState.update { it.copy(activeMatch = match) }
        switchChapter(
            chapterIndex = match.chapterIndex,
            targetCharOffset = match.blockIndex,
            targetChapterProgress = match.chapterProgress,
            isJump = true
        )
    }

    fun handleDoubleTap() {
        when (settings.value.doubleTapAction) {
            DoubleTapAction.None -> Unit
            DoubleTapAction.ToggleBookmark -> toggleBookmarkAtCurrentOffset()
            DoubleTapAction.ToggleAutoTurn -> toggleAutoTurn()
            DoubleTapAction.ToggleTheme -> cycleThemeMode()
        }
    }

    fun handleTapAction(action: ReaderTapAction) {
        when (action) {
            ReaderTapAction.ToggleBookmark -> toggleBookmarkAtCurrentOffset()
            ReaderTapAction.ToggleAutoTurn -> toggleAutoTurn()
            ReaderTapAction.ToggleTheme -> cycleThemeMode()
            ReaderTapAction.ToggleTts -> toggleTtsPlayPause()
            else -> Unit
        }
    }

    fun updateProgress(
        chapterIndex: Int,
        charOffset: Int,
        chapterProgress: Float = 0f,
        currentPage: Int = 1,
        totalPages: Int = 0,
        immediate: Boolean = false,
        epoch: Long = 0L,
        snippet: String = ""
    ) {
        if (charOffset == Int.MAX_VALUE) return

        val state = _uiState.value
        if (state.chapters.isNotEmpty() && chapterIndex !in state.chapters.indices) return
        if (!isProgressEventValid(state, chapterIndex, immediate, epoch)) return

        val percent = ReaderSeekMath.calculateGlobalProgress(
            chapterIndex = chapterIndex,
            chapterProgress = chapterProgress,
            chapterByteOffsets = state.chapterByteOffsets,
            totalBytes = state.totalBytes
        )

        if (totalPages > 0 && !state.isChapterCover(chapterIndex)) {
            chapterPageCounts[chapterIndex] = totalPages
        }

        val now = clockMillis()
        val throttleAutoScrollUi = !immediate &&
            settings.value.autoScrollEnabled &&
            settings.value.pageMode == PageMode.Scroll &&
            !readingChromeBlocking

        updateSessionChapter(chapterIndex)
        readTracker.tryCommit(
            continuousWindowStartedAt = (sessionState as? ReadingSessionState.Active)?.continuousWindowStartedAt,
            now = now,
            chapterIndex = chapterIndex,
            charOffset = charOffset,
            chapterProgress = chapterProgress,
            progressPercent = percent
        )
        if (!state.isChapterCover(chapterIndex)) {
            if (immediate || state.navigationPhase is ReaderNavigationPhase.Seeking) {
                paceTracker.resetAnchor(now, percent)
            } else {
                val effectiveTotalWords = ReaderStatusBarMath.resolveEffectiveTotalWords(
                    bookWordCount = state.book?.wordCount ?: 0L,
                    totalBytes = state.totalBytes
                )
                val updatedWpm = paceTracker.recordProgress(now, effectiveTotalWords, percent)
                if (updatedWpm != _readingWordsPerMinute.value) {
                    if (throttleAutoScrollUi) {
                        pendingAutoScrollWordsPerMinute = updatedWpm
                    } else {
                        pendingAutoScrollWordsPerMinute = null
                        _readingWordsPerMinute.value = updatedWpm
                    }
                }
            }
        }

        if (throttleAutoScrollUi) {
            pendingAutoScrollUiProgress = PendingAutoScrollUiProgress(
                chapterIndex = chapterIndex,
                charOffset = charOffset,
                chapterProgress = chapterProgress,
                currentPage = currentPage,
                totalPages = totalPages,
                progressPercent = percent,
                snippet = snippet,
                epoch = epoch,
            )
            if (now - lastAutoScrollUiEmitAt >= AUTO_SCROLL_UI_UPDATE_INTERVAL_MS) {
                flushPendingAutoScrollUiProgress(at = now)
            }
        } else {
            pendingAutoScrollWordsPerMinute?.let { wpm ->
                pendingAutoScrollWordsPerMinute = null
                if (wpm != _readingWordsPerMinute.value) {
                    _readingWordsPerMinute.value = wpm
                }
            }
            pendingAutoScrollUiProgress = null
            applyProgressToUiState(
                chapterIndex = chapterIndex,
                charOffset = charOffset,
                chapterProgress = chapterProgress,
                currentPage = currentPage,
                totalPages = totalPages,
                progressPercent = percent,
                snippet = snippet,
                immediate = immediate,
                epoch = epoch,
            )
            lastAutoScrollUiEmitAt = now
        }

        if (isEphemeralActive) return

        val progress = buildReadingProgress(
            targetBookId = activeBookId,
            chapterIndex = chapterIndex,
            charOffset = charOffset,
            chapterProgress = chapterProgress,
            progressPercent = percent
        )

        saveProgressJob?.cancel()
        if (immediate || now - lastPersistTime >= PROGRESS_PERSIST_INTERVAL_MS) {
            saveProgressJob = null
            lastPersistTime = now
            launchBackgroundIo("Failed to save reading progress") {
                repository.saveProgress(progress)
            }
        } else {
            saveProgressJob = launchBackgroundIo("Failed to save debounced progress") {
                delay(PROGRESS_PERSIST_DEBOUNCE_MS)
                lastPersistTime = clockMillis()
                repository.saveProgress(progress)
            }
        }
    }

    /** 顶栏/底栏/Sheet 等阻塞式 UI 可见时立即冲刷自动滚动期间缓存的 UI 进度；隐藏后恢复低频更新。 */
    fun setReadingChromeBlocking(blocking: Boolean) {
        if (readingChromeBlocking == blocking) return
        readingChromeBlocking = blocking
        if (blocking) {
            flushPendingAutoScrollUiProgress()
        }
    }

    /** Web 侧暂停第一时间冲刷缓存进度，避免等待下一帧 Compose 状态传播。 */
    fun onAutoScrollPausedFromWeb(paused: Boolean) {
        if (!paused) return
        readingChromeBlocking = true
        flushPendingAutoScrollUiProgress()
    }

    fun onChapterActivatedFromWeb(chapterIndex: Int) {
        val state = _uiState.value
        if (state.chapters.isNotEmpty() && chapterIndex !in state.chapters.indices) return
        if (state.navigationPhase !is ReaderNavigationPhase.Idle) return
        if (state.currentChapterIndex == chapterIndex && state.chapterLoadStatus is ReaderChapterLoadStatus.Idle) return
        pendingAutoScrollUiProgress = null
        updateSessionChapter(chapterIndex)
        _uiState.update { current ->
            if (current.navigationPhase !is ReaderNavigationPhase.Idle) return@update current
            current.copy(
                currentChapterIndex = chapterIndex,
                navigationPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = chapterIndex),
                chapterLoadStatus = ReaderChapterLoadStatus.Idle
            )
        }
    }

    private fun flushPendingAutoScrollUiProgress(at: Long = clockMillis()) {
        pendingAutoScrollWordsPerMinute?.let { wpm ->
            pendingAutoScrollWordsPerMinute = null
            if (wpm != _readingWordsPerMinute.value) {
                _readingWordsPerMinute.value = wpm
            }
        }
        val pending = pendingAutoScrollUiProgress ?: return
        pendingAutoScrollUiProgress = null
        applyProgressToUiState(
            chapterIndex = pending.chapterIndex,
            charOffset = pending.charOffset,
            chapterProgress = pending.chapterProgress,
            currentPage = pending.currentPage,
            totalPages = pending.totalPages,
            progressPercent = pending.progressPercent,
            snippet = pending.snippet,
            immediate = false,
            epoch = pending.epoch,
        )
        lastAutoScrollUiEmitAt = at
    }

    private fun applyProgressToUiState(
        chapterIndex: Int,
        charOffset: Int,
        chapterProgress: Float,
        currentPage: Int,
        totalPages: Int,
        progressPercent: Float,
        snippet: String,
        immediate: Boolean,
        epoch: Long,
    ) {
        _uiState.update { current ->
            if (!isProgressEventValid(current, chapterIndex, immediate, epoch)) return@update current
            val validChapter = current.chapters.isEmpty() || chapterIndex in current.chapters.indices
            val updatedPhase = when (val currentPhase = current.navigationPhase) {
                is ReaderNavigationPhase.Idle -> ReaderNavigationPhase.Idle(
                    confirmedChapterIndex = if (validChapter) chapterIndex else currentPhase.confirmedChapterIndex
                )
                is ReaderNavigationPhase.Seeking -> currentPhase
            }
            val isIdleWithValidChapter =
                current.navigationPhase is ReaderNavigationPhase.Idle && chapterIndex in current.chapters.indices
            current.copy(
                currentChapterIndex = if (isIdleWithValidChapter) chapterIndex else current.currentChapterIndex,
                navigationPhase = updatedPhase,
                currentProgressPercent = progressPercent,
                currentChapterProgress = chapterProgress,
                currentCharOffset = charOffset,
                currentSnippet = snippet.ifBlank {
                    if (chapterIndex == current.currentChapterIndex) current.currentSnippet else ""
                },
                currentPage = if (currentPage > 0) currentPage else current.currentPage,
                totalPages = if (totalPages > 0) totalPages else current.totalPages
            )
        }
    }

    fun flushProgress() {
        flushPendingAutoScrollUiProgress()
        val pending = currentReadingProgress() ?: return
        saveProgressJob?.cancel()
        saveProgressJob = null
        launchBackgroundIo("Failed to flush reading progress") {
            repository.saveProgress(pending)
        }
    }

    suspend fun resolveImageBytes(urlOrPath: String): ByteArray? {
        val currentBook = _uiState.value.book
        val currentBookId = activeBookId
        if (urlOrPath == BOOK_COVER_VIRTUAL_URL) {
            return if (currentBookId > 0L) repository.readCoverBytes(currentBookId) else null
        }
        val cleanUrl = urlOrPath.substringBefore('?').substringBefore('#')
        val proxyIdx = cleanUrl.indexOf(OnlineChapterBundleFormatter.PROXY_IMAGE_PREFIX)
        if (proxyIdx >= 0 && currentBook != null && currentBook.isOnlineStreamable) {
            val loader = onlineChapterAssetLoader ?: return null
            val extId = _uiState.value.onlineExtensionId ?: currentBook.parseOnlineExtensionKey()?.first ?: return null
            return loader.loadProxiedImage(
                extensionId = extId,
                bookUuid = currentBook.bookUuid,
                relativePath = cleanUrl.substring(proxyIdx),
                isEphemeral = _uiState.value.isEphemeralOnline,
            )?.bytes
        }
        val targetPath = ReaderPathMath.normalizePath(
            if (cleanUrl.contains(".epub.local/")) cleanUrl.substringAfter(".epub.local/") else cleanUrl
        )
        if (targetPath.isEmpty() || currentBookId <= 0L) return null
        return repository.readEpubEntryBytes(currentBookId, targetPath)
    }

    suspend fun searchRemoteCovers(
        query: String,
        source: CoverSearchSource
    ): Result<List<RemoteCoverCandidate>> {
        val service = coverSearchService
            ?: return Result.failure(IllegalStateException("Cover search service unavailable"))
        return service.search(query, source)
    }

    suspend fun fetchRemoteCoverPreviewBytes(url: String, referer: String? = null): ByteArray? =
        coverSearchService?.fetchImageBytes(url, referer)?.getOrNull()

    suspend fun applyCoverFromUri(sourceUri: Uri): Result<Book> =
        updateCurrentBookCover { repository.replaceBookCoverFromUri(it, sourceUri) }

    suspend fun applyCoverFromBytes(rawBytes: ByteArray): Result<Book> =
        updateCurrentBookCover { repository.replaceBookCoverFromBytes(it, rawBytes) }

    suspend fun applyCoverFromRemoteCandidate(candidate: RemoteCoverCandidate): Result<Book> {
        val service = coverSearchService
            ?: return Result.failure(IllegalStateException("Cover search service unavailable"))
        val bytes = service.fetchCandidateImageBytes(candidate).getOrElse { return Result.failure(it) }
        return applyCoverFromBytes(bytes)
    }

    suspend fun restoreOriginalCover(): Result<Book> =
        updateCurrentBookCover { repository.restoreOriginalBookCover(it) }

    fun peekCachedCoverBitmaps(): BookRepository.CoverBitmapBundle? =
        repository.peekCoverBitmaps(activeBookId)

    suspend fun loadCoverBitmaps(reqWidth: Int, reqHeight: Int): BookRepository.CoverBitmapBundle? =
        repository.loadCoverBitmaps(activeBookId, reqWidth, reqHeight)

    fun onChaptersHarvested(illustrations: List<BookIllustration>) {
        val targetId = activeBookId
        val isArchiveBook = _uiState.value.book?.let { BookFormat.isArchiveFormat(it.format) } == true
        if (!isArchiveBook && illustrations.isEmpty()) return
        if (illustrations.isNotEmpty()) {
            _uiState.update { current ->
                if (current.book?.id == targetId && current.illustrations.isEmpty()) {
                    current.copy(illustrations = illustrations)
                } else {
                    current
                }
            }
        }
        launchBackgroundIo("Failed to save harvested illustrations") {
            repository.saveIllustrations(bookId = targetId, illustrations = illustrations)
        }
    }
    // endregion

    // region 3. Initialization & Navigation Lifecycle
    private fun loadOnlineEntry(
        extensionId: String,
        workId: String,
        targetChapterId: String?,
        explicitInitialChapterIndex: Int?,
        loadGen: Long,
    ) {
        loadBookJob?.cancel()
        loadBookJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    contentState = BookContentState.Loading,
                    isEphemeralOnline = true,
                    onlineExtensionId = extensionId,
                    onlineWorkId = workId,
                    chapterLoadStatus = ReaderChapterLoadStatus.Idle,
                )
            }
            try {
                val existingBinding = extensionDownloadExecutor?.getBindingByRemoteKey(extensionId, workId)
                val existingBook = existingBinding?.let { repository.getBookByUuid(it.bookUuid) }
                if (bookLoadEpoch.get() != loadGen) return@launch

                if (existingBook != null) {
                    _activeBookId.value = existingBook.id
                    var chapters = repository.getChapters(existingBook.id)
                    var resolvedIdx = explicitInitialChapterIndex
                    if (targetChapterId != null) {
                        var matched = chapters.indexOfFirst { OnlineTocMapper.extractRemoteChapterId(it) == targetChapterId }
                        if (matched < 0) {
                            chapters = extensionDownloadExecutor.syncOnlineBookToc(existingBook.id)
                            matched = chapters.indexOfFirst { OnlineTocMapper.extractRemoteChapterId(it) == targetChapterId }
                        }
                        if (matched >= 0) resolvedIdx = matched
                    }
                    loadBook(
                        targetBookId = existingBook.id,
                        landing = BookSwitchLanding.Resume,
                        explicitInitialChapterIndex = resolvedIdx,
                        initialSeededSnapshot = null,
                        loadGen = loadGen,
                    )
                    return@launch
                }

                val extRepo = extensionRepository
                    ?: throw IllegalStateException("Extension repository unavailable")
                val (detail, toc) = coroutineScope {
                    val detailDef = async { extRepo.getWorkDetail(extensionId, workId) }
                    val tocDef = async { extRepo.getToc(extensionId, workId) }
                    detailDef.await() to tocDef.await()
                }
                if (bookLoadEpoch.get() != loadGen) return@launch

                ephemeralDetailCache = detail
                ephemeralTocCache = toc

                val built = OnlineTocMapper.buildChaptersAndToc(bookId = 0L, tocNodes = toc)
                val (writingMode, pageProgression) = OnlineTocMapper.resolveWritingLayoutHints(detail.writingMode)
                val ephemeralBook = Book(
                    id = 0L,
                    bookUuid = UUID.randomUUID().toString(),
                    title = detail.title.ifBlank { onlineInitialTitle ?: workId },
                    author = detail.authorName.takeIf { it.isNotBlank() },
                    description = detail.description.takeIf { it.isNotBlank() },
                    coverProbeState = CoverProbeState.MISSING,
                    wordCount = OnlineTocMapper.parseWordCountFromMetrics(detail.metrics) ?: built.totalEstimatedChars,
                    totalChapters = built.chapters.size,
                    subtitle = detail.subtitle?.takeIf { it.isNotBlank() },
                    sourceUrl = detail.webUrl.takeIf { it.isNotBlank() },
                    language = detail.language.takeIf { it.isNotBlank() },
                    pageProgressionDirection = pageProgression,
                    primaryWritingMode = writingMode,
                    source = BookSource(
                        bookId = 0L,
                        originType = BookSourceOrigin.ONLINE_PLUGIN,
                        originUri = OnlineTocMapper.canonicalOriginUri(extensionId, workId),
                        originDisplayPath = detail.webUrl.takeIf { it.isNotBlank() },
                        localFileUri = null,
                        format = BookFormat.EPUB.extension,
                    ),
                    tocJson = Json.encodeToString(built.tocTree),
                )

                if (built.chapters.isEmpty()) {
                    applyEmptyChaptersState(ephemeralBook)
                    return@launch
                }

                val resolvedChapterIdx = when {
                    !targetChapterId.isNullOrBlank() -> built.chapters
                        .indexOfFirst { it.remoteChapterId == targetChapterId }
                        .takeIf { it >= 0 }
                    explicitInitialChapterIndex != null -> explicitInitialChapterIndex
                    else -> 0
                } ?: 0

                applyStageOneReady(
                    book = ephemeralBook,
                    chapters = built.chapters,
                    progress = null,
                    landing = BookSwitchLanding.Resume,
                    explicitInitialChapterIndex = resolvedChapterIdx,
                    loadGen = loadGen,
                    isEphemeralOnline = true,
                    onlineExtId = extensionId,
                    onlineWorkIdOverride = workId,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (bookLoadEpoch.get() != loadGen) return@launch
                Log.e(TAG, "Failed to load online entry $extensionId/$workId", t)
                _uiState.update {
                    it.copy(
                        contentState = BookContentState.Error(
                            BookContentErrorReason.LoadFailed(
                                message = t.message,
                                onlineErrorKind = classifyOnlineThrowable(t),
                            )
                        )
                    )
                }
                resetPendingSessionOnLoadAbort()
            }
        }
    }

    private suspend fun searchEphemeralOnlineChapters(
        ephemeralBook: Book,
        ephemeralChapters: List<Chapter>,
        rawQuery: String,
        trimmed: String,
    ) {
        val loader = onlineChapterAssetLoader
        val collected = ArrayList<BookSearchMatch>()
        var skipped = 0
        var truncated = false
        var index = 0
        while (index < ephemeralChapters.size && !truncated) {
            val remaining = BookRepository.DEFAULT_SEARCH_MAX_RESULTS - collected.size
            if (remaining <= 0) {
                truncated = true
            } else {
                val chapter = ephemeralChapters[index]
                val remoteId = OnlineTocMapper.extractRemoteChapterId(chapter)
                val cached = loader?.takeIf { remoteId != null }
                    ?.readCachedChapterContent(ephemeralBook.bookUuid, remoteId!!, isEphemeral = true)
                if (cached == null) {
                    skipped++
                } else {
                    val hits = OnlineChapterBundleFormatter.searchChapter(chapter, cached, trimmed, remaining + 1)
                    if (hits.size > remaining) {
                        collected.addAll(hits.take(remaining))
                        truncated = true
                    } else {
                        collected.addAll(hits)
                    }
                }
            }
            index++
        }
        _searchState.update { current ->
            if (current.query != rawQuery) {
                current
            } else {
                current.copy(
                    isSearching = false,
                    searchedChapters = ephemeralChapters.size,
                    totalChapters = ephemeralChapters.size,
                    results = collected,
                    hasMoreTruncated = truncated,
                    skippedUncachedChapters = skipped,
                )
            }
        }
    }

    private fun loadBook(
        targetBookId: Long,
        landing: BookSwitchLanding,
        explicitInitialChapterIndex: Int?,
        initialSeededSnapshot: SeededReadySnapshot?,
        loadGen: Long
    ) {
        loadBookJob?.cancel()
        loadBookJob = viewModelScope.launch {
            var readySnapshot: SeededReadySnapshot? = initialSeededSnapshot
            if (readySnapshot == null) {
                _uiState.update { it.copy(contentState = BookContentState.Loading) }
            }
            try {
                if (readySnapshot == null) {
                    readySnapshot = tryApplyFastStageOne(
                        targetBookId = targetBookId,
                        landing = landing,
                        explicitInitialChapterIndex = explicitInitialChapterIndex,
                        loadGen = loadGen,
                    )
                    if (isLoadStale(loadGen, targetBookId)) return@launch
                }

                val freshBook = ensureBook(targetBookId)
                if (isLoadStale(loadGen, targetBookId)) return@launch
                if (freshBook == null) {
                    applyBookNotFoundState()
                    return@launch
                }
                if (readySnapshot != null && readySnapshot.matchesBook(freshBook)) {
                    beginReadingSessionIfReady()
                    return@launch
                }

                val (chapters, progress) = loadChaptersAndProgress(targetBookId, freshBook)
                if (isLoadStale(loadGen, targetBookId)) return@launch
                if (chapters.isEmpty()) {
                    applyEmptyChaptersState(freshBook)
                    return@launch
                }
                val reloadedBook = repository.getBook(targetBookId) ?: freshBook
                applyStageOneReady(
                    book = reloadedBook,
                    chapters = chapters,
                    progress = progress,
                    landing = landing,
                    explicitInitialChapterIndex = explicitInitialChapterIndex,
                    loadGen = loadGen
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                handleBookLoadFailure(targetBookId, loadGen, readySnapshot, t)
            }
        }
    }

    private fun isLoadStale(loadGen: Long, targetBookId: Long): Boolean =
        bookLoadEpoch.get() != loadGen || activeBookId != targetBookId

    private suspend fun tryApplyFastStageOne(
        targetBookId: Long,
        landing: BookSwitchLanding,
        explicitInitialChapterIndex: Int?,
        loadGen: Long,
    ): SeededReadySnapshot? {
        val (fastBook, fastChapters, fastProgress) = coroutineScope {
            val bookDef = async { repository.getBook(targetBookId) }
            val chaptersDef = async { repository.getChapters(targetBookId) }
            val progressDef = async { repository.getProgress(targetBookId) }
            Triple(bookDef.await(), chaptersDef.await(), progressDef.await())
        }
        if (isLoadStale(loadGen, targetBookId) || fastBook == null || fastChapters.isEmpty()) {
            return null
        }
        applyStageOneReady(
            book = fastBook,
            chapters = fastChapters,
            progress = fastProgress,
            landing = landing,
            explicitInitialChapterIndex = explicitInitialChapterIndex,
            loadGen = loadGen
        )
        return SeededReadySnapshot(fastBook, fastChapters.size, fastProgress)
    }

    private suspend fun loadChaptersAndProgress(
        targetBookId: Long,
        freshBook: Book,
    ): Pair<List<Chapter>, ReadingProgress?> {
        var (chapters, progress) = coroutineScope {
            val chaptersDef = async { repository.getChapters(targetBookId) }
            val progressDef = async { repository.getProgress(targetBookId) }
            chaptersDef.await() to progressDef.await()
        }
        if (chapters.isEmpty() && freshBook.isOnlineStreamable && !freshBook.hasLocalSource) {
            extensionDownloadExecutor?.let { chapters = it.syncOnlineBookToc(targetBookId) }
        }
        return chapters to progress
    }

    private fun handleBookLoadFailure(
        targetBookId: Long,
        loadGen: Long,
        readySnapshot: SeededReadySnapshot?,
        error: Throwable,
    ) {
        if (isLoadStale(loadGen, targetBookId)) return
        Log.e(TAG, "Failed to load book $targetBookId", error)
        if (readySnapshot != null) return
        val isOnline = _uiState.value.isOnlineStreaming
        _uiState.update { current ->
            current.copy(
                contentState = BookContentState.Error(
                    BookContentErrorReason.LoadFailed(
                        message = error.message,
                        onlineErrorKind = if (isOnline) classifyOnlineThrowable(error) else null,
                    )
                )
            )
        }
        resetPendingSessionOnLoadAbort()
    }

    private fun applyStageOneReady(
        book: Book,
        chapters: List<Chapter>,
        progress: ReadingProgress?,
        landing: BookSwitchLanding,
        explicitInitialChapterIndex: Int?,
        loadGen: Long,
        isEphemeralOnline: Boolean = false,
        onlineExtId: String? = null,
        onlineWorkIdOverride: String? = null,
    ) {
        val parsedKey = book.parseOnlineExtensionKey()
        val readyState = buildStageOneReadyState(
            book = book,
            chapters = chapters,
            progress = progress,
            landing = landing,
            explicitInitialChapterIndex = explicitInitialChapterIndex,
            isEphemeralOnline = isEphemeralOnline,
            onlineExtId = onlineExtId ?: parsedKey?.first,
            onlineWorkIdOverride = onlineWorkIdOverride ?: parsedKey?.second,
        )
        _uiState.value = readyState
        syncPaceBaselineIfNeeded(book, readyState.currentProgressPercent)
        val seekingPhase = readyState.navigationPhase as? ReaderNavigationPhase.Seeking
        if (seekingPhase != null) {
            startNavigationWatchdog(seekingPhase.epoch)
        } else if (landing == BookSwitchLanding.Start) {
            updateProgress(
                chapterIndex = readyState.currentChapterIndex,
                charOffset = 0,
                chapterProgress = 0f,
                currentPage = 1,
                totalPages = readyState.totalPages,
                immediate = true
            )
        }
        beginReadingSessionIfReady()
        launchStageTwoMetadataEnrichment(book, chapters, loadGen)
    }

    private fun applyBookNotFoundState() {
        _uiState.update { current ->
            current.copy(
                book = null,
                chapters = emptyList(),
                tocTree = emptyList(),
                illustrations = emptyList(),
                contentState = BookContentState.Error(BookContentErrorReason.NotFound)
            )
        }
        resetPendingSessionOnLoadAbort()
    }

    private fun applyEmptyChaptersState(book: Book) {
        chapterPageCounts.clear()
        _uiState.update { current ->
            current.copy(
                book = book,
                chapters = emptyList(),
                tocTree = emptyList(),
                illustrations = emptyList(),
                chapterByteOffsets = LongArray(0),
                totalBytes = 1L,
                currentChapterIndex = 0,
                initialCharOffset = 0,
                initialChapterProgress = 0f,
                targetImagePath = null,
                targetAnchor = null,
                navigationPhase = ReaderNavigationPhase.Idle(0),
                currentPage = 1,
                totalPages = 0,
                currentProgressPercent = 0f,
                currentChapterProgress = 0f,
                currentCharOffset = 0,
                contentState = BookContentState.Empty,
                chapterBreakpoints = FloatArray(0),
                visibleDividers = emptyList()
            )
        }
        resetPendingSessionOnLoadAbort()
    }

    private fun buildStageOneReadyState(
        book: Book,
        chapters: List<Chapter>,
        progress: ReadingProgress?,
        landing: BookSwitchLanding,
        explicitInitialChapterIndex: Int?,
        isEphemeralOnline: Boolean = false,
        onlineExtId: String? = null,
        onlineWorkIdOverride: String? = null,
    ): ReaderUiState {
        readTracker.restore(
            chapterIndex = progress?.readChapterIndex ?: 0,
            charOffset = progress?.readCharOffset ?: 0,
            chapterProgress = progress?.readChapterProgress ?: 0f,
            progressPercent = progress?.readProgressPercent ?: 0f
        )

        val (offsets, totalBytes) = ReaderSeekMath.calculateOffsets(chapters)
        val parsedKey = book.parseOnlineExtensionKey()
        val resolvedExtId = onlineExtId ?: parsedKey?.first
        val resolvedWorkId = onlineWorkIdOverride ?: parsedKey?.second
        val isOnlineStreaming = !book.hasLocalSource && book.isOnlineStreamable

        val baseState = buildLandingReadyState(
            book = book,
            chapters = chapters,
            progress = progress,
            offsets = offsets,
            totalBytes = totalBytes,
            landing = landing,
            explicitInitialChapterIndex = explicitInitialChapterIndex
        )

        if (!isOnlineStreaming) {
            return baseState.copy(
                isEphemeralOnline = isEphemeralOnline,
                onlineExtensionId = resolvedExtId,
                onlineWorkId = resolvedWorkId,
            )
        }

        // 在线书首章分配显式 seek epoch，使首章网络请求具备 20s watchdog 与 401/断网内嵌恢复能力。
        val targetIdx = baseState.currentChapterIndex
        val phase = baseState.navigationPhase as? ReaderNavigationPhase.Seeking
            ?: ReaderNavigationPhase.Seeking(
                confirmedChapterIndex = targetIdx,
                targetChapterIndex = targetIdx,
                epoch = currentEpoch.incrementAndGet(),
                isResync = false,
            )
        return baseState.copy(
            navigationPhase = phase,
            isEphemeralOnline = isEphemeralOnline,
            onlineExtensionId = resolvedExtId,
            onlineWorkId = resolvedWorkId,
            chapterLoadStatus = ReaderChapterLoadStatus.Loading(targetIdx),
        )
    }

    private fun buildLandingReadyState(
        book: Book,
        chapters: List<Chapter>,
        progress: ReadingProgress?,
        offsets: LongArray,
        totalBytes: Long,
        landing: BookSwitchLanding,
        explicitInitialChapterIndex: Int?
    ): ReaderUiState {
        val chapterIndex: Int
        val initialCharOffset: Int
        val currentCharOffset: Int
        val chapterProgress: Float
        val progressPercent: Float
        val navPhase: ReaderNavigationPhase

        when (landing) {
            BookSwitchLanding.Start -> {
                chapterIndex = 0
                initialCharOffset = 0
                currentCharOffset = 0
                chapterProgress = 0f
                progressPercent = 0f
                navPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = 0)
            }
            BookSwitchLanding.End -> {
                val lastIdx = chapters.lastIndex
                val isLastCover = chapters[lastIdx].isCover ||
                    (lastIdx == 0 && book.coverPath != null && (!book.isOnlineStreamable || book.hasLocalSource))
                chapterIndex = lastIdx
                initialCharOffset = if (isLastCover) 0 else Int.MAX_VALUE
                currentCharOffset = 0
                chapterProgress = if (isLastCover) 0f else 1.0f
                progressPercent = ReaderSeekMath.calculateGlobalProgress(lastIdx, chapterProgress, offsets, totalBytes)
                navPhase = if (isLastCover) {
                    ReaderNavigationPhase.Idle(confirmedChapterIndex = lastIdx)
                } else {
                    ReaderNavigationPhase.Seeking(
                        confirmedChapterIndex = lastIdx,
                        targetChapterIndex = lastIdx,
                        epoch = currentEpoch.incrementAndGet(),
                        isResync = false
                    )
                }
            }
            BookSwitchLanding.Resume -> {
                val targetChapter = explicitInitialChapterIndex ?: progress?.resumeChapterIndex
                chapterIndex = targetChapter?.coerceIn(0, chapters.lastIndex) ?: 0
                val isCustomChapter =
                    explicitInitialChapterIndex != null && explicitInitialChapterIndex != progress?.resumeChapterIndex
                val charOffset = if (isCustomChapter) 0 else (progress?.resumeCharOffset ?: 0)
                initialCharOffset = charOffset
                currentCharOffset = charOffset
                chapterProgress = if (isCustomChapter) 0f else (progress?.resumeChapterProgress ?: 0f)
                progressPercent = if (isCustomChapter) {
                    ReaderSeekMath.calculateGlobalProgress(chapterIndex, chapterProgress, offsets, totalBytes)
                } else {
                    progress?.resumeProgressPercent ?: 0f
                }
                navPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = chapterIndex)
            }
        }

        return ReaderUiState(
            book = book,
            chapters = chapters,
            tocTree = book.tocTree,
            chapterByteOffsets = offsets,
            totalBytes = totalBytes,
            currentChapterIndex = chapterIndex,
            initialCharOffset = initialCharOffset,
            initialChapterProgress = chapterProgress,
            navigationPhase = navPhase,
            currentProgressPercent = progressPercent,
            currentChapterProgress = chapterProgress,
            currentCharOffset = currentCharOffset,
            contentState = BookContentState.Ready
        )
    }

    private fun launchStageTwoMetadataEnrichment(
        book: Book,
        chapters: List<Chapter>,
        loadGen: Long
    ) {
        stageTwoJob?.cancel()
        stageTwoJob = viewModelScope.launch(Dispatchers.Default) {
            val ruler = ReaderSeekMath.buildSeekRuler(chapters)
            val fullTocTree = buildFullTocTree(book.tocTree, chapters)
            val parsedIllustrations = book.illustrations

            _uiState.update { current ->
                if (bookLoadEpoch.get() != loadGen || current.book?.id != book.id || current.contentState != BookContentState.Ready) {
                    return@update current
                }
                val recalculatedPercent = ReaderSeekMath.calculateGlobalProgress(
                    chapterIndex = current.currentChapterIndex,
                    chapterProgress = current.currentChapterProgress,
                    chapterByteOffsets = ruler.chapterOffsets,
                    totalBytes = ruler.totalWeight
                )
                current.copy(
                    chapterByteOffsets = ruler.chapterOffsets,
                    totalBytes = ruler.totalWeight,
                    currentProgressPercent = recalculatedPercent,
                    chapterBreakpoints = ruler.breakpoints,
                    visibleDividers = ruler.staticDividers,
                    tocTree = fullTocTree,
                    illustrations = parsedIllustrations
                )
            }
        }
    }

    fun onNavigationAck(
        requestId: Long,
        chapterIndex: Int,
        success: Boolean = true,
        error: String? = null
    ) {
        val current = _uiState.value
        val phase = current.navigationPhase as? ReaderNavigationPhase.Seeking ?: return
        if (requestId != phase.epoch) return
        if (success && chapterIndex != phase.targetChapterIndex) return

        watchdogJob?.cancel()
        watchdogJob = null

        if (success) {
            _uiState.update { state ->
                val latestPhase = state.navigationPhase as? ReaderNavigationPhase.Seeking ?: return@update state
                if (latestPhase.epoch != requestId) return@update state
                state.copy(
                    currentChapterIndex = chapterIndex,
                    targetImagePath = null,
                    targetAnchor = null,
                    navigationPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = chapterIndex),
                    chapterLoadStatus = ReaderChapterLoadStatus.Idle,
                )
            }
        } else if (current.isOnlineStreaming) {
            val errorKind = parseOnlineErrorFromNavAck(error)
            val confirmedChapter = coerceConfirmedChapter(current, phase)
            _uiState.update { state ->
                val latestPhase = state.navigationPhase as? ReaderNavigationPhase.Seeking ?: return@update state
                if (latestPhase.epoch != requestId) return@update state
                state.copy(
                    navigationPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = confirmedChapter),
                    chapterLoadStatus = ReaderChapterLoadStatus.Error(
                        chapterIndex = chapterIndex,
                        kind = errorKind,
                        message = error,
                    ),
                )
            }
            Log.w(TAG, "Online chapter navigation failed for requestId=$requestId, chapter=$chapterIndex: $error")
        } else {
            val confirmedChapter = rollbackToConfirmedChapter(
                current = current,
                phase = phase,
                expectedEpoch = requestId
            ) { confirmed -> ReaderNavigationPhase.Idle(confirmedChapterIndex = confirmed) }
            if (confirmedChapter != null) {
                updateSessionChapter(confirmedChapter)
                flushProgress()
            }
            Log.w(TAG, "Navigation failed for requestId=$requestId, chapter=$chapterIndex (rolled back to $confirmedChapter): $error")
        }
    }

    private fun startNavigationWatchdog(epoch: Long) {
        watchdogJob?.cancel()
        val effectiveTimeoutMs = if (_uiState.value.isOnlineStreaming) {
            maxOf(navigationWatchdogTimeoutMs, ONLINE_NAVIGATION_WATCHDOG_TIMEOUT_MS)
        } else {
            navigationWatchdogTimeoutMs
        }
        watchdogJob = viewModelScope.launch {
            delay(effectiveTimeoutMs)
            val current = _uiState.value
            val phase = current.navigationPhase as? ReaderNavigationPhase.Seeking ?: return@launch
            if (phase.epoch != epoch) return@launch

            watchdogJob = null
            if (current.isOnlineStreaming) {
                val confirmedChapter = coerceConfirmedChapter(current, phase)
                _uiState.update { state ->
                    val latestPhase = state.navigationPhase as? ReaderNavigationPhase.Seeking ?: return@update state
                    if (latestPhase.epoch != epoch) return@update state
                    state.copy(
                        navigationPhase = ReaderNavigationPhase.Idle(confirmedChapterIndex = confirmedChapter),
                        chapterLoadStatus = ReaderChapterLoadStatus.Error(
                            chapterIndex = phase.targetChapterIndex,
                            kind = ReaderOnlineErrorKind.NETWORK_ERROR,
                            message = "Chapter load timed out",
                        ),
                    )
                }
                return@launch
            }

            if (!phase.isResync && !current.isChapterCover(phase.targetChapterIndex)) {
                val resyncEpoch = currentEpoch.incrementAndGet()
                rollbackToConfirmedChapter(
                    current = current,
                    phase = phase,
                    expectedEpoch = epoch
                ) { confirmed ->
                    ReaderNavigationPhase.Seeking(
                        confirmedChapterIndex = confirmed,
                        targetChapterIndex = confirmed,
                        epoch = resyncEpoch,
                        isResync = true
                    )
                }
                if ((_uiState.value.navigationPhase as? ReaderNavigationPhase.Seeking)?.epoch == resyncEpoch) {
                    flushProgress()
                    startNavigationWatchdog(resyncEpoch)
                }
            } else {
                val confirmedChapter = rollbackToConfirmedChapter(
                    current = current,
                    phase = phase,
                    expectedEpoch = epoch
                ) { confirmed -> ReaderNavigationPhase.Idle(confirmedChapterIndex = confirmed) }
                if (confirmedChapter != null) {
                    updateSessionChapter(confirmedChapter)
                    flushProgress()
                }
            }
        }
    }

    override fun onCleared() {
        flushPendingAutoScrollUiProgress()
        val wasEphemeral = isEphemeralActive
        val settledSession = if (wasEphemeral) null else settleReadingSessionOnClear()
        val pending = if (wasEphemeral) null else currentReadingProgress()
        cancelTransientJobs(includeLoadAndSearch = false)
        if (wasEphemeral) {
            backgroundJob.complete()
            return
        }
        val finish: () -> Unit = {
            try {
                onReadingSessionFinished?.invoke()
            } finally {
                backgroundJob.complete()
            }
        }
        if (pending != null || settledSession != null) {
            persistOutgoingState(pending, settledSession, onFinally = finish)
        } else {
            finish()
        }
    }
    // endregion

    // region 4. Session State Machine & Helpers
    private fun launchBackgroundIo(errorMessage: String, block: suspend () -> Unit): Job =
        backgroundScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, errorMessage, t)
            }
        }

    private fun persistOutgoingState(
        progress: ReadingProgress?,
        session: ReadingSession?,
        onFinally: (() -> Unit)? = null
    ) {
        if (progress == null && session == null) return
        backgroundScope.launch {
            try {
                if (progress != null) {
                    try {
                        repository.saveProgress(progress)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.e(TAG, "Failed to save outgoing book progress", t)
                    }
                }
                if (session != null) {
                    try {
                        repository.recordReadingSession(session)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.e(TAG, "Failed to record outgoing reading session", t)
                    }
                }
            } finally {
                onFinally?.invoke()
            }
        }
    }

    private fun cancelTransientJobs(includeLoadAndSearch: Boolean) {
        if (includeLoadAndSearch) {
            loadBookJob?.cancel()
            loadBookJob = null
            stageTwoJob?.cancel()
            stageTwoJob = null
            searchJob?.cancel()
            searchJob = null
        }
        watchdogJob?.cancel()
        watchdogJob = null
        jumpHistoryExpiryJob?.cancel()
        jumpHistoryExpiryJob = null
        saveProgressJob?.cancel()
        saveProgressJob = null
    }

    private fun isProgressEventValid(
        state: ReaderUiState,
        chapterIndex: Int,
        immediate: Boolean,
        epoch: Long
    ): Boolean = when (val phase = state.navigationPhase) {
        is ReaderNavigationPhase.Seeking -> epoch == phase.epoch && chapterIndex == phase.targetChapterIndex
        is ReaderNavigationPhase.Idle -> chapterIndex == state.currentChapterIndex && (immediate || !state.isCurrentChapterCover)
    }

    private fun coerceConfirmedChapter(
        state: ReaderUiState,
        phase: ReaderNavigationPhase.Seeking
    ): Int = if (state.chapters.isEmpty()) {
        phase.confirmedChapterIndex
    } else {
        phase.confirmedChapterIndex.coerceIn(0, state.chapters.lastIndex)
    }

    private fun rollbackToConfirmedChapter(
        current: ReaderUiState,
        phase: ReaderNavigationPhase.Seeking,
        expectedEpoch: Long,
        nextPhase: (confirmedChapter: Int) -> ReaderNavigationPhase
    ): Int? {
        val confirmedChapter = coerceConfirmedChapter(current, phase)
        val (fallbackPage, fallbackTotalPages) = if (current.chapters.isEmpty()) {
            1 to 0
        } else {
            resolveInitialPageForChapter(confirmedChapter, targetChapterProgress = 0f, isToEnd = false)
        }
        val fallbackPercent = ReaderSeekMath.calculateGlobalProgress(
            chapterIndex = confirmedChapter,
            chapterProgress = 0f,
            chapterByteOffsets = current.chapterByteOffsets,
            totalBytes = current.totalBytes
        )
        var applied = false
        _uiState.update { state ->
            val latestPhase = state.navigationPhase as? ReaderNavigationPhase.Seeking ?: return@update state
            if (latestPhase.epoch != expectedEpoch) return@update state
            applied = true
            state.copy(
                currentChapterIndex = confirmedChapter,
                initialCharOffset = 0,
                initialChapterProgress = 0f,
                targetImagePath = null,
                targetAnchor = null,
                currentProgressPercent = fallbackPercent,
                currentChapterProgress = 0f,
                currentCharOffset = 0,
                currentPage = fallbackPage,
                totalPages = fallbackTotalPages,
                navigationPhase = nextPhase(confirmedChapter)
            )
        }
        return if (applied) confirmedChapter else null
    }

    private inline fun withPersistedBookId(crossinline action: (Long) -> Unit) {
        if (!isEphemeralActive) {
            action(activeBookId)
            return
        }
        viewModelScope.launch {
            val promotedId = addCurrentOnlineBookToShelf().getOrNull() ?: return@launch
            action(promotedId)
        }
    }

    private suspend fun updateCurrentBookCover(action: suspend (Long) -> Result<Book>): Result<Book> {
        val targetId = activeBookId
        return action(targetId).onSuccess { updatedBook ->
            if (activeBookId == targetId) {
                _uiState.update { it.copy(book = updatedBook) }
            }
        }
    }

    private fun buildCurrentAnchor(state: ReaderUiState, nowMs: Long): ReadingAnchor = ReadingAnchor(
        chapterIndex = state.currentChapterIndex,
        chapterTitle = state.chapters.getOrNull(state.currentChapterIndex)?.title.orEmpty(),
        charOffset = state.currentCharOffset,
        chapterProgress = state.currentChapterProgress,
        progressPercent = state.currentProgressPercent,
        snippet = state.currentSnippet,
        lastVisitedAtMs = nowMs
    )

    private fun scheduleJumpHistoryExpiration() {
        jumpHistoryExpiryJob?.cancel()
        jumpHistoryExpiryJob = null
        if (isJumpTrailMenuExpanded) return
        val delayMs = ReadingJumpHistory.nextExpirationDelayMs(_uiState.value.jumpHistory, clockMillis())
            ?: return
        jumpHistoryExpiryJob = viewModelScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (!isJumpTrailMenuExpanded) pruneExpiredJumpHistory()
        }
    }

    private fun createActiveSession(now: Long, chapterIndex: Int): ReadingSessionState.Active =
        ReadingSessionState.Active(
            snapshot = ReadingSessionSnapshot(
                startedAt = now,
                startChapterIndex = chapterIndex,
                endChapterIndex = chapterIndex
            ),
            continuousWindowStartedAt = now
        )

    private fun beginReadingSessionIfReady() {
        if (isEphemeralActive || sessionState !== ReadingSessionState.PendingStart) return
        val state = _uiState.value
        if (state.contentState != BookContentState.Ready || state.chapters.isEmpty()) return
        val now = clockMillis()
        sessionState = createActiveSession(now = now, chapterIndex = state.currentChapterIndex)
        syncSessionTimerState(now)
        paceTracker.resetAnchor(now, state.currentProgressPercent)
    }

    private fun resetPendingSessionOnLoadAbort() {
        when (val current = sessionState) {
            ReadingSessionState.Inactive -> Unit
            ReadingSessionState.PendingStart,
            is ReadingSessionState.Active -> {
                sessionState = ReadingSessionState.Inactive
                syncSessionTimerState()
            }
            is ReadingSessionState.GracePaused -> {
                current.commitJob.cancel()
                sessionState = ReadingSessionState.Inactive
                syncSessionTimerState()
            }
        }
    }

    private fun updateSessionChapter(chapterIndex: Int) {
        sessionState = when (val current = sessionState) {
            is ReadingSessionState.Active -> current.copy(snapshot = current.snapshot.copy(endChapterIndex = chapterIndex))
            is ReadingSessionState.GracePaused -> current.copy(snapshot = current.snapshot.copy(endChapterIndex = chapterIndex))
            ReadingSessionState.Inactive,
            ReadingSessionState.PendingStart -> current
        }
    }

    private fun buildReadingSessionOrNull(
        snapshot: ReadingSessionSnapshot,
        endedAt: Long,
        targetBookId: Long = activeBookId
    ): ReadingSession? {
        if (endedAt - snapshot.startedAt < minSessionDurationMs) return null
        return ReadingSession(
            bookId = targetBookId,
            startedAt = snapshot.startedAt,
            endedAt = endedAt,
            startChapterIndex = snapshot.startChapterIndex,
            endChapterIndex = snapshot.endChapterIndex
        )
    }

    private fun settleReadingSessionOnClear(targetBookId: Long = activeBookId): ReadingSession? {
        val now = clockMillis()
        val snapshotToSettle = when (val current = sessionState) {
            ReadingSessionState.Inactive,
            ReadingSessionState.PendingStart -> {
                sessionState = ReadingSessionState.Inactive
                syncSessionTimerState(now)
                return null
            }
            is ReadingSessionState.Active -> {
                sessionState = ReadingSessionState.Inactive
                syncSessionTimerState(now)
                current.snapshot
            }
            is ReadingSessionState.GracePaused -> {
                current.commitJob.cancel()
                sessionState = ReadingSessionState.Inactive
                syncSessionTimerState(now)
                current.snapshot
            }
        }
        return buildReadingSessionOrNull(snapshotToSettle, endedAt = now, targetBookId = targetBookId)
    }

    private fun syncSessionTimerState(nowMs: Long = clockMillis()) {
        _sessionTimerState.value = when (val current = sessionState) {
            is ReadingSessionState.Active -> SessionTimerState(
                activeSessionStartedAtMs = current.snapshot.startedAt,
                pausedSessionDurationMs = 0L
            )
            is ReadingSessionState.GracePaused -> SessionTimerState(
                activeSessionStartedAtMs = null,
                pausedSessionDurationMs = (nowMs - current.snapshot.startedAt).coerceAtLeast(0L)
            )
            ReadingSessionState.Inactive,
            ReadingSessionState.PendingStart -> SessionTimerState()
        }
    }

    private fun syncPaceBaselineIfNeeded(book: Book?, initialProgress: Float) {
        if (book == null || book.id == paceBookId) return
        paceBookId = book.id
        val isVertical = book.resolveWritingLayout(settings.value.writingMode).isVertical
        val baseline = ReaderStatusBarMath.resolveBaselineWordsPerMinute(
            language = book.language,
            bookTitle = book.title,
            isVertical = isVertical
        )
        paceTracker.reset(baseline)
        paceTracker.resetAnchor(clockMillis(), initialProgress)
        _readingWordsPerMinute.value = paceTracker.wordsPerMinute
    }

    private fun buildReadingProgress(
        targetBookId: Long,
        chapterIndex: Int,
        charOffset: Int,
        chapterProgress: Float,
        progressPercent: Float
    ): ReadingProgress = ReadingProgress(
        bookId = targetBookId,
        resumeChapterIndex = chapterIndex,
        resumeCharOffset = charOffset,
        resumeChapterProgress = chapterProgress,
        resumeProgressPercent = progressPercent,
        readChapterIndex = readTracker.readChapterIndex,
        readCharOffset = readTracker.readCharOffset,
        readChapterProgress = readTracker.readChapterProgress,
        readProgressPercent = readTracker.readProgressPercent
    )

    private fun currentReadingProgress(targetBookId: Long = activeBookId): ReadingProgress? {
        if (targetBookId <= 0L || _uiState.value.isEphemeralOnline) return null
        val state = _uiState.value
        if (state.contentState != BookContentState.Ready || state.chapters.isEmpty()) return null
        return buildReadingProgress(
            targetBookId = targetBookId,
            chapterIndex = state.currentChapterIndex,
            charOffset = state.currentCharOffset,
            chapterProgress = state.currentChapterProgress,
            progressPercent = state.currentProgressPercent
        )
    }

    private fun resetContinuousReading() {
        val now = clockMillis()
        sessionState = when (val current = sessionState) {
            is ReadingSessionState.Active -> current.copy(continuousWindowStartedAt = now)
            is ReadingSessionState.GracePaused -> current.copy(continuousWindowStartedAt = null)
            ReadingSessionState.Inactive,
            ReadingSessionState.PendingStart -> current
        }
    }

    private fun resolveInitialPageForChapter(
        chapterIndex: Int,
        targetChapterProgress: Float,
        isToEnd: Boolean
    ): Pair<Int, Int> {
        val cachedTotal = chapterPageCounts[chapterIndex] ?: 0
        if (cachedTotal <= 0) return 1 to 0
        val initialPage = when {
            isToEnd -> cachedTotal
            targetChapterProgress > 0f -> ((targetChapterProgress.coerceIn(0f, 1f) * (cachedTotal - 1)).roundToInt() + 1)
                .coerceIn(1, cachedTotal)
            else -> 1
        }
        return initialPage to cachedTotal
    }

    internal fun cachedChapterPageCount(chapterIndex: Int): Int? = chapterPageCounts[chapterIndex]

    private fun parseOnlineErrorFromNavAck(error: String?): ReaderOnlineErrorKind {
        val text = error.orEmpty()
        return when {
            text.contains("401") || text.contains("AUTH_REQUIRED", ignoreCase = true) ->
                ReaderOnlineErrorKind.AUTH_REQUIRED
            text.contains("429") || text.contains("RATE_LIMIT", ignoreCase = true) ->
                ReaderOnlineErrorKind.RATE_LIMITED
            text.contains("503") || text.contains("NETWORK", ignoreCase = true) ||
                text.contains("Failed to fetch", ignoreCase = true) || text.contains("timed out", ignoreCase = true) ->
                ReaderOnlineErrorKind.NETWORK_ERROR
            else -> ReaderOnlineErrorKind.UNKNOWN
        }
    }

    private fun classifyOnlineThrowable(t: Throwable): ReaderOnlineErrorKind {
        var current: Throwable? = t
        var depth = 0
        while (current != null && depth < 8) {
            when (current) {
                is ExtensionAuthRequiredException -> return ReaderOnlineErrorKind.AUTH_REQUIRED
                is ExtensionRateLimitException -> return ReaderOnlineErrorKind.RATE_LIMITED
                is IOException -> return ReaderOnlineErrorKind.NETWORK_ERROR
            }
            val next = current.cause
            if (next === current) break
            current = next
            depth++
        }
        return parseOnlineErrorFromNavAck(t.message)
    }

    private data class SeededReadySnapshot(
        val book: Book,
        val chapterCount: Int,
        val progress: ReadingProgress?,
    ) {
        fun matchesBook(candidate: Book): Boolean =
            book.fileHash == candidate.fileHash &&
                book.fileSize == candidate.fileSize &&
                book.fileLastModified == candidate.fileLastModified &&
                book.coverPath == candidate.coverPath &&
                book.title == candidate.title &&
                book.totalChapters == candidate.totalChapters
    }

    private data class SessionTimerState(
        val activeSessionStartedAtMs: Long? = null,
        val pausedSessionDurationMs: Long = 0L
    )

    private data class ReadingSessionSnapshot(
        val startedAt: Long,
        val startChapterIndex: Int,
        val endChapterIndex: Int
    )

    private sealed interface ReadingSessionState {
        data object Inactive : ReadingSessionState
        data object PendingStart : ReadingSessionState
        data class Active(
            val snapshot: ReadingSessionSnapshot,
            val continuousWindowStartedAt: Long
        ) : ReadingSessionState
        data class GracePaused(
            val snapshot: ReadingSessionSnapshot,
            val continuousWindowStartedAt: Long?,
            val commitJob: Job
        ) : ReadingSessionState
    }
    // endregion
}

class ContinuousReadingTracker(
    private val minContinuousMs: Long = DEFAULT_MIN_CONTINUOUS_MS
) {
    companion object {
        const val DEFAULT_MIN_CONTINUOUS_MS = 30_000L
    }

    private var chapterIndex: Int = 0
    private var charOffset: Int = 0
    private var chapterProgress: Float = 0f
    private var progressPercent: Float = 0f

    val readChapterIndex: Int get() = chapterIndex
    val readCharOffset: Int get() = charOffset
    val readChapterProgress: Float get() = chapterProgress
    val readProgressPercent: Float get() = progressPercent

    fun restore(
        chapterIndex: Int,
        charOffset: Int,
        chapterProgress: Float,
        progressPercent: Float
    ) {
        this.chapterIndex = chapterIndex
        this.charOffset = charOffset
        this.chapterProgress = chapterProgress
        this.progressPercent = progressPercent
    }

    fun isContinuousReadingQualified(
        continuousWindowStartedAt: Long?,
        now: Long
    ): Boolean {
        val startedAt = continuousWindowStartedAt ?: return false
        return now - startedAt >= minContinuousMs
    }

    fun tryCommit(
        continuousWindowStartedAt: Long?,
        now: Long,
        chapterIndex: Int,
        charOffset: Int,
        chapterProgress: Float,
        progressPercent: Float
    ): Boolean {
        if (!isContinuousReadingQualified(continuousWindowStartedAt, now)) return false
        if (!(progressPercent > this.progressPercent)) return false

        this.chapterIndex = chapterIndex
        this.charOffset = charOffset
        this.chapterProgress = chapterProgress
        this.progressPercent = progressPercent
        return true
    }
}
