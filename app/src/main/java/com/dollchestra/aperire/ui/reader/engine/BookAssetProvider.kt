package com.dollchestra.aperire.ui.reader.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceResponse
import com.dollchestra.aperire.data.extension.builder.OnlineChapterBundleFormatter
import com.dollchestra.aperire.data.extension.repo.OnlineChapterAssetLoader
import com.dollchestra.aperire.data.extension.repo.OnlineChapterBundleResult
import com.dollchestra.aperire.data.parser.BookArchive
import com.dollchestra.aperire.data.parser.BookSession
import com.dollchestra.aperire.data.parser.BookSessionPool
import com.dollchestra.aperire.data.parser.CachedChapterBundle
import com.dollchestra.aperire.data.parser.ChineseScriptConverter
import com.dollchestra.aperire.data.parser.epub.EpubChapterPipeline
import com.dollchestra.aperire.domain.book.Book
import com.dollchestra.aperire.domain.book.BookFormat
import com.dollchestra.aperire.domain.book.BookIllustration
import com.dollchestra.aperire.domain.book.Chapter
import com.dollchestra.aperire.domain.reader.ChineseConversionMode
import com.dollchestra.aperire.domain.reader.READER_CHAPTER_QUERY_PARAM
import com.dollchestra.aperire.domain.reader.READER_FONTS_PREFIX
import com.dollchestra.aperire.domain.reader.READER_INTERNAL_PREFIX
import com.dollchestra.aperire.domain.reader.READER_VIRTUAL_ORIGIN
import com.dollchestra.aperire.domain.reader.ReaderPathMath
import java.io.ByteArrayInputStream
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private const val TAG = "BookAssetProvider"

class BookAssetProvider(
    private val context: Context,
    private val book: Book,
    private val chaptersProvider: () -> List<Chapter>,
    pipeline: EpubChapterPipeline? = null,
    archiveFactory: (() -> BookArchive)? = null,
    txtChannelFactory: (() -> FileChannel)? = null,
    private val chineseConversionProvider: () -> ChineseConversionMode = { ChineseConversionMode.None },
    private val onlineChapterLoader: OnlineChapterAssetLoader? = null,
    isEphemeralOnline: Boolean = false
) : AutoCloseable {
    private val isOnlineStreamingBook: Boolean = !book.hasLocalSource && book.isOnlineStreamable
    private val onlineExtensionKey: Pair<String, String>? = book.parseOnlineExtensionKey()
    @Volatile
    private var activeBookId: Long = book.id
    @Volatile
    private var ephemeralOnlineFlag: Boolean = isEphemeralOnline

    private val isPooledSession = !isOnlineStreamingBook && archiveFactory == null && txtChannelFactory == null
    private val session: BookSession = if (isPooledSession) {
        BookSessionPool.acquire(context.applicationContext, book) { pipeline ?: EpubChapterPipeline() }
    } else {
        BookSession(
            context = context.applicationContext,
            book = book,
            pipeline = pipeline ?: EpubChapterPipeline(),
            archiveFactory = archiveFactory,
            txtChannelFactory = txtChannelFactory
        ).apply { refCount = 1 }
    }

    private val isClosed = AtomicBoolean(false)

    val closed: Boolean
        get() = isClosed.get()

    val virtualDomain: String = getVirtualDomain(book.bookUuid)
    val resourcePrefix: String = getResourcePrefix(book.bookUuid)

    fun promoteToPersistedBook(realBookId: Long) {
        activeBookId = realBookId
        ephemeralOnlineFlag = false
    }

    internal fun hasOpenArchive(): Boolean = session.hasOpenArchive()

    internal fun hasOpenTxtChannel(): Boolean = session.hasOpenTxtChannel()

    fun preloadWindowAsync(
        scope: CoroutineScope,
        centerChapterIndex: Int = 0
    ): Job {
        return scope.launch(Dispatchers.IO) {
            if (!isActive || isClosed.get()) return@launch
            val chapters = chaptersProvider()
            if (chapters.isEmpty()) return@launch

            if (isOnlineStreamingBook) {
                preloadNextOnlineChapter(chapters, centerChapterIndex)
                return@launch
            }

            val windowIndices = buildWindowIndices(centerChapterIndex, chapters.indices)
            if (BookFormat.isArchiveFormat(book.format)) {
                preloadArchiveWindow(chapters, windowIndices)
            } else if (book.format.equals("txt", ignoreCase = true)) {
                preloadTxtWindow(chapters, windowIndices)
            }
        }
    }

    fun preloadNextChapterAsync(
        scope: CoroutineScope,
        centerChapterIndex: Int = 0
    ): Job {
        return scope.launch(Dispatchers.IO) {
            if (!isActive || isClosed.get()) return@launch
            val chapters = chaptersProvider()
            if (chapters.isEmpty()) return@launch
            val nextIndex = centerChapterIndex + 1
            if (nextIndex !in chapters.indices) return@launch

            if (isOnlineStreamingBook) {
                preloadNextOnlineChapter(chapters, centerChapterIndex)
                return@launch
            }

            if (BookFormat.isArchiveFormat(book.format)) {
                preloadArchiveWindow(chapters, listOf(nextIndex))
            } else if (book.format.equals("txt", ignoreCase = true)) {
                preloadTxtWindow(chapters, listOf(nextIndex))
            }
        }
    }

    private suspend fun preloadNextOnlineChapter(
        chapters: List<Chapter>,
        centerChapterIndex: Int,
    ) {
        val loader = onlineChapterLoader ?: return
        val (extensionId, workId) = onlineExtensionKey ?: return
        val nextChapter = chapters.getOrNull(centerChapterIndex + 1) ?: return
        if (!currentCoroutineContext().isActive || isClosed.get()) return
        runCatching {
            loader.loadChapterBundle(
                extensionId = extensionId,
                workId = workId,
                bookId = activeBookId,
                bookUuid = book.bookUuid,
                chapter = nextChapter,
                resourcePrefix = resourcePrefix,
                isEphemeral = ephemeralOnlineFlag,
            )
        }
    }

    private suspend fun preloadArchiveWindow(
        chapters: List<Chapter>,
        windowIndices: List<Int>,
    ) {
        val archive = session.resolveArchive() ?: return
        for (idx in windowIndices) {
            if (!currentCoroutineContext().isActive || isClosed.get()) return
            if (archive.hasPendingForegroundRead()) {
                delay(FOREGROUND_YIELD_WINDOW_MS)
            }
            val ch = chapters[idx]
            try {
                session.pipeline.processChapterBundle(
                    archive = archive,
                    bookId = book.id,
                    targetPath = ch.primaryResourcePath,
                    chapters = chapters,
                    resourcePrefix = resourcePrefix,
                    resolvedChapter = ch
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Preload chapter window bundle failed for idx=$idx: ${e.message}")
            }
        }
    }

    private suspend fun preloadTxtWindow(
        chapters: List<Chapter>,
        windowIndices: List<Int>,
    ) {
        val channel = session.resolveTxtChannel() ?: return
        for (idx in windowIndices) {
            if (!currentCoroutineContext().isActive || isClosed.get()) return
            session.getOrLoadTxtBundle(channel, chapters[idx])
        }
    }

    fun harvestBookIllustrationsAsync(
        scope: CoroutineScope,
        initialCenterChapterIndex: Int = 0,
        initialDelayMs: Long = DEFAULT_HARVEST_START_DELAY_MS,
        isSuspended: () -> Boolean = { false },
        onHarvestComplete: ((illustrations: List<BookIllustration>) -> Unit)? = null
    ): Job {
        return scope.launch(Dispatchers.IO) {
            if (!shouldStartIllustrationHarvest(onHarvestComplete)) return@launch
            if (initialDelayMs > 0L) delay(initialDelayMs)
            if (!isActive || isClosed.get()) return@launch

            val chapters = chaptersProvider()
            if (chapters.isEmpty()) return@launch
            val archive = session.resolveArchive() ?: return@launch

            val orderedIndices = chapters.indices.sortedBy { abs(it - initialCenterChapterIndex) }
            val chapterIllustrations = Array<List<BookIllustration>>(chapters.size) { emptyList() }
            for (idx in orderedIndices) {
                if (!awaitHarvestSlot(archive, isSuspended)) return@launch
                chapterIllustrations[idx] = harvestChapterSafe(archive, chapters[idx], idx)
            }

            if (isActive && !isClosed.get()) {
                val allIllustrations = EpubChapterPipeline.aggregateBookIllustrations(
                    chapterIllustrations = chapterIllustrations.asList(),
                    coverPath = book.coverPath
                )
                onHarvestComplete?.invoke(allIllustrations)
            }
        }
    }

    private fun shouldStartIllustrationHarvest(
        onHarvestComplete: ((illustrations: List<BookIllustration>) -> Unit)?
    ): Boolean = !isClosed.get() &&
        onHarvestComplete != null &&
        book.hasLocalSource &&
        BookFormat.isArchiveFormat(book.format) &&
        book.illustrationsJson == null

    private suspend fun awaitHarvestSlot(
        archive: BookArchive,
        isSuspended: () -> Boolean,
    ): Boolean {
        while (!isClosed.get()) {
            // 自动滚动期间整本插图收割会让 IO/CPU 与逐帧渲染抢资源，先挂起，暂停或关闭后继续。
            if (isSuspended()) {
                delay(HARVEST_SUSPENDED_POLL_MS)
                continue
            }
            if (!archive.hasPendingForegroundRead()) return true
            delay(FOREGROUND_YIELD_HARVEST_MS)
        }
        return false
    }

    private fun harvestChapterSafe(
        archive: BookArchive,
        chapter: Chapter,
        idx: Int
    ): List<BookIllustration> = try {
        session.pipeline.harvestChapterIllustrations(archive = archive, bookId = book.id, chapter = chapter)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Harvest chapter illustrations failed for idx=$idx: ${e.message}")
        emptyList()
    }

    private fun buildWindowIndices(centerChapterIndex: Int, validRange: IntRange): List<Int> = buildList {
        val candidates = if (expandedPreloadWindowEnabled) {
            intArrayOf(
                centerChapterIndex,
                centerChapterIndex + 1,
                centerChapterIndex - 1,
                centerChapterIndex + 2,
                centerChapterIndex + 3,
                centerChapterIndex - 2,
                centerChapterIndex + 4,
            )
        } else {
            intArrayOf(
                centerChapterIndex,
                centerChapterIndex + 1,
                centerChapterIndex - 1,
                centerChapterIndex + 2,
            )
        }
        for (c in candidates) {
            if (c in validRange && !contains(c)) add(c)
        }
    }

    override fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        if (isPooledSession) {
            BookSessionPool.release(session)
        } else {
            session.close()
        }
    }

    fun provideAsset(
        url: String?,
        requestHeaders: Map<String, String>? = null
    ): WebResourceResponse? {
        val reqUrl = url ?: return null
        if (!ReaderAssetCache.isReaderVirtualOrigin(reqUrl)) return ReaderAssetCache.createForbiddenResponse()
        if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()

        val originRel = reqUrl.substring(READER_VIRTUAL_ORIGIN.length).substringBefore('?').substringBefore('#')
        if (originRel.startsWith(READER_INTERNAL_PREFIX) || originRel.startsWith(READER_FONTS_PREFIX)) {
            return ReaderAssetCache.provideGlobalAsset(context, reqUrl)
        }

        if (!reqUrl.startsWith(virtualDomain, ignoreCase = true)) {
            return ReaderAssetCache.createNotFoundResponse()
        }

        val rawRelPath = reqUrl.substring(virtualDomain.length).substringBefore('?').substringBefore('#')
        val relPath = Uri.decode(rawRelPath) ?: rawRelPath
        val chapterParam = extractChapterQueryParam(reqUrl)
        val targetPath = ReaderPathMath.normalizePath(relPath)

        if (isOnlineStreamingBook) {
            return provideOnlineAsset(targetPath, chapterParam)
        }
        if (BookFormat.isArchiveFormat(book.format)) {
            return provideArchiveAsset(targetPath, chapterParam, requestHeaders)
        }
        if (book.format.equals("txt", ignoreCase = true)) {
            return provideTxtAsset(targetPath, chapterParam)
        }
        return ReaderAssetCache.createNotFoundResponse()
    }

    private fun provideArchiveAsset(
        targetPath: String,
        chapterParam: Int?,
        requestHeaders: Map<String, String>?,
    ): WebResourceResponse {
        val archive = session.resolveArchive() ?: return ReaderAssetCache.createNotFoundResponse()
        if (isChapterRequestPath(targetPath, chapterParam, allowXhtml = true)) {
            if (!archive.hasEntry(targetPath)) return ReaderAssetCache.createNotFoundResponse()
            val chapters = chaptersProvider()
            val resolvedChapter = chapterParam?.let { chapters.getOrNull(it) }
            val bundle = try {
                archive.withForegroundPriority {
                    session.pipeline.processChapterBundle(
                        archive = archive,
                        bookId = book.id,
                        targetPath = targetPath,
                        chapters = chapters,
                        resourcePrefix = resourcePrefix,
                        resolvedChapter = resolvedChapter
                    )
                }
            } catch (e: Exception) {
                if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()
                Log.w(TAG, "Failed to process archive chapter '$targetPath': ${e.message}", e)
                return createChapterErrorResponse(500, "Internal Server Error", e.message ?: "Chapter parse failed")
            }
            if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()
            return buildBundleResponse(bundle)
        }

        if (!archive.hasEntry(targetPath)) return ReaderAssetCache.createNotFoundResponse()
        val ext = targetPath.substringAfterLast('.', "").lowercase()
        if (ext == "js" || ext == "mjs") return ReaderAssetCache.createNotFoundResponse()

        val mimeType = getMimeType(targetPath)
        val bytes = try {
            archive.withForegroundPriority {
                if (ext == "css") {
                    val cssText = archive.readTextLenient(targetPath)
                    val sanitized = EpubChapterPipeline.sanitizeCss(cssText)
                    val rebased = EpubChapterPipeline.rebaseRootAbsoluteCssUrls(sanitized, resourcePrefix)
                    rebased.toByteArray(Charsets.UTF_8)
                } else {
                    archive.readBytes(targetPath)
                }
            }
        } catch (e: Exception) {
            if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()
            Log.w(TAG, "Failed to read archive asset '$targetPath': ${e.message}", e)
            return ReaderAssetCache.createNotFoundResponse()
        }
        if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()
        buildRangeResponse(mimeType, bytes, requestHeaders)?.let { return it }

        val encoding = if (mimeType.startsWith("text/")) "UTF-8" else null
        val extraHeaders = if (ext == "svg") ACCEPT_RANGES_HEADER + SVG_SANDBOX_CSP_HEADER else ACCEPT_RANGES_HEADER
        return ReaderAssetCache.createBytesResponse(
            mimeType = mimeType,
            encoding = encoding,
            bytes = bytes,
            cacheControl = MEDIA_CACHE_CONTROL,
            extraHeaders = extraHeaders
        )
    }

    private fun provideTxtAsset(
        targetPath: String,
        chapterParam: Int?,
    ): WebResourceResponse {
        if (!isChapterRequestPath(targetPath, chapterParam, allowXhtml = false)) {
            return ReaderAssetCache.createNotFoundResponse()
        }
        val matchedChapter = findMatchedChapter(chaptersProvider(), chapterParam, targetPath)
            ?: return ReaderAssetCache.createNotFoundResponse()
        val channel = session.resolveTxtChannel() ?: return ReaderAssetCache.createNotFoundResponse()
        val bundle = session.getOrLoadTxtBundle(channel, matchedChapter)
            ?: return ReaderAssetCache.createNotFoundResponse()
        if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()
        return buildBundleResponse(bundle)
    }

    private fun buildRangeResponse(
        mimeType: String,
        bytes: ByteArray,
        requestHeaders: Map<String, String>?,
    ): WebResourceResponse? {
        val rangeHeader = requestHeaders?.entries?.firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value
        if (rangeHeader == null || !rangeHeader.startsWith("bytes=") || bytes.isEmpty()) return null
        val parts = rangeHeader.removePrefix("bytes=").trim().split('-')
        val start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
        val end = parts.getOrNull(1)?.toLongOrNull() ?: (bytes.size - 1L)
        val safeStart = start.coerceIn(0L, bytes.size - 1L).toInt()
        val safeEnd = end.coerceIn(safeStart.toLong(), bytes.size - 1L).toInt()
        val chunkLen = safeEnd - safeStart + 1
        return WebResourceResponse(mimeType, null, ByteArrayInputStream(bytes, safeStart, chunkLen)).apply {
            setStatusCodeAndReasonPhrase(206, "Partial Content")
            responseHeaders = mapOf(
                "Content-Range" to "bytes $safeStart-$safeEnd/${bytes.size}",
                "Content-Length" to chunkLen.toString(),
                "Accept-Ranges" to "bytes",
                "Cache-Control" to MEDIA_CACHE_CONTROL
            )
        }
    }

    private fun isChapterRequestPath(targetPath: String, chapterParam: Int?, allowXhtml: Boolean): Boolean =
        chapterParam != null ||
            (allowXhtml && (targetPath.endsWith(".xhtml", ignoreCase = true) || targetPath.endsWith(".xml", ignoreCase = true))) ||
            targetPath.endsWith(".html", ignoreCase = true) ||
            targetPath.endsWith(".htm", ignoreCase = true)

    private fun createChapterErrorResponse(statusCode: Int, reason: String, message: String): WebResourceResponse {
        val payload = """{"error":"CHAPTER_PARSE_ERROR","message":${org.json.JSONObject.quote(message)}}"""
        val bytes = payload.toByteArray(Charsets.UTF_8)
        return WebResourceResponse("application/json", "UTF-8", ByteArrayInputStream(bytes)).apply {
            setStatusCodeAndReasonPhrase(statusCode, reason)
            responseHeaders = mapOf(
                "Cache-Control" to "no-store",
                "Content-Length" to bytes.size.toString()
            )
        }
    }

    private fun findMatchedChapter(chapters: List<Chapter>, chapterParam: Int?, targetPath: String): Chapter? =
        chapterParam?.let { idx ->
            chapters.getOrNull(idx)?.takeIf { it.index == idx } ?: chapters.find { it.index == idx }
        } ?: chapters.find { it.primaryResourcePath.equals(targetPath, ignoreCase = true) }

    private fun provideOnlineAsset(
        targetPath: String,
        chapterParam: Int?
    ): WebResourceResponse {
        val loader = onlineChapterLoader ?: return ReaderAssetCache.createNotFoundResponse()
        val (extensionId, workId) = onlineExtensionKey ?: return ReaderAssetCache.createNotFoundResponse()

        if (targetPath.startsWith(OnlineChapterBundleFormatter.PROXY_IMAGE_PREFIX)) {
            val image = runCatching {
                runBlocking(Dispatchers.IO) {
                    loader.loadProxiedImage(
                        extensionId = extensionId,
                        bookUuid = book.bookUuid,
                        relativePath = targetPath,
                        isEphemeral = ephemeralOnlineFlag,
                    )
                }
            }.getOrNull() ?: return ReaderAssetCache.createNotFoundResponse()
            if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()
            return ReaderAssetCache.createBytesResponse(
                mimeType = image.mimeType,
                encoding = null,
                bytes = image.bytes,
                cacheControl = MEDIA_CACHE_CONTROL,
                extraHeaders = ACCEPT_RANGES_HEADER,
            )
        }

        if (!isChapterRequestPath(targetPath, chapterParam, allowXhtml = true)) {
            return ReaderAssetCache.createNotFoundResponse()
        }

        val matchedChapter = findMatchedChapter(chaptersProvider(), chapterParam, targetPath)
            ?: return ReaderAssetCache.createNotFoundResponse()

        val result = runBlocking(Dispatchers.IO) {
            loader.loadChapterBundle(
                extensionId = extensionId,
                workId = workId,
                bookId = activeBookId,
                bookUuid = book.bookUuid,
                chapter = matchedChapter,
                resourcePrefix = resourcePrefix,
                isEphemeral = ephemeralOnlineFlag,
            )
        }
        if (isClosed.get()) return ReaderAssetCache.createNotFoundResponse()

        return when (result) {
            is OnlineChapterBundleResult.Success -> buildJsonResponse(result.bundleJson)
            is OnlineChapterBundleResult.Failure -> {
                val payload = """{"error":"${result.kind.name}","message":${org.json.JSONObject.quote(result.message)}}"""
                val bytes = payload.toByteArray(Charsets.UTF_8)
                WebResourceResponse(
                    "application/json",
                    "UTF-8",
                    ByteArrayInputStream(bytes)
                ).apply {
                    setStatusCodeAndReasonPhrase(result.kind.httpStatus, result.kind.reasonPhrase)
                    responseHeaders = buildMap {
                        put("Cache-Control", "no-store")
                        put("Content-Length", bytes.size.toString())
                        result.retryAfterMs?.let { put("X-Retry-After-Ms", it.toString()) }
                    }
                }
            }
        }
    }

    private fun buildBundleResponse(bundle: CachedChapterBundle): WebResourceResponse =
        ReaderAssetCache.createBytesResponse(
            mimeType = "application/json",
            encoding = "UTF-8",
            bytes = bundle.toUtf8Bytes(chineseConversionProvider()),
            cacheControl = "no-cache"
        )

    private fun buildJsonResponse(json: String): WebResourceResponse {
        val converted = ChineseScriptConverter.convertBundleJson(json, chineseConversionProvider())
        val bytes = converted.toByteArray(Charsets.UTF_8)
        return ReaderAssetCache.createBytesResponse(
            mimeType = "application/json",
            encoding = "UTF-8",
            bytes = bytes,
            cacheControl = "no-cache"
        )
    }

    private fun extractChapterQueryParam(url: String): Int? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        val prefix = "$READER_CHAPTER_QUERY_PARAM="
        for (part in query.split('&')) {
            if (part.startsWith(prefix)) {
                return part.substring(prefix.length).toIntOrNull()
            }
        }
        return null
    }

    companion object {
        @Volatile
        var expandedPreloadWindowEnabled: Boolean = false

        private const val MEDIA_CACHE_CONTROL = "public, max-age=86400, immutable"
        private const val DEFAULT_HARVEST_START_DELAY_MS = 1_500L
        private const val FOREGROUND_YIELD_WINDOW_MS = 16L
        private const val FOREGROUND_YIELD_HARVEST_MS = 25L
        private const val HARVEST_SUSPENDED_POLL_MS = 120L
        private val ACCEPT_RANGES_HEADER = mapOf("Accept-Ranges" to "bytes")
        private val SVG_SANDBOX_CSP_HEADER = mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'")

        fun getResourcePrefix(bookUuid: String): String = "/books/${bookUuid.lowercase()}/"

        fun getVirtualDomain(bookUuid: String): String = "${READER_VIRTUAL_ORIGIN}books/${bookUuid.lowercase()}/"

        fun buildChapterUrl(bookUuid: String, chapter: Chapter): String {
            val base = getVirtualDomain(bookUuid)
            val rawEntryPath = chapter.primaryResourcePath
                .let { raw ->
                    val anchor = chapter.anchorId
                    when {
                        anchor.isNullOrEmpty() -> raw
                        raw.endsWith("#$anchor") -> raw.removeSuffix("#$anchor")
                        else -> raw.substringBeforeLast('#')
                    }
                }
                .removePrefix("/")
            val encodedPath = ReaderPathMath.encodePathSegments(rawEntryPath)
            return "$base$encodedPath?$READER_CHAPTER_QUERY_PARAM=${chapter.index}"
        }

        fun resolveChapterUrls(bookUuid: String, chapters: List<Chapter>): List<String?> {
            return chapters.map { ch -> buildChapterUrl(bookUuid, ch) }
        }

        fun getMimeType(path: String): String {
            return when (path.substringAfterLast('.', "").lowercase()) {
                "css" -> "text/css"
                "js" -> "application/javascript"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                "avif" -> "image/avif"
                "bmp" -> "image/bmp"
                "ico" -> "image/x-icon"
                "xhtml", "html", "htm" -> "text/html"
                "xml" -> "application/xml"
                "otf" -> "font/otf"
                "ttf", "ttc" -> "font/ttf"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "eot" -> "application/vnd.ms-fontobject"
                "sfnt" -> "font/sfnt"
                "mp3" -> "audio/mpeg"
                "m4a", "aac" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                "wav" -> "audio/wav"
                "mp4", "m4v" -> "video/mp4"
                "webm" -> "video/webm"
                else -> "application/octet-stream"
            }
        }
    }
}
