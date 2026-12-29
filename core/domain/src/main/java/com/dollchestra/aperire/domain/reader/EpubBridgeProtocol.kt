package com.dollchestra.aperire.domain.reader

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 跨端跳转至章节末尾的哨兵常量（取 [Int.MAX_VALUE]），与 Web Reader L0 JUMP_TO_END_SENTINEL 严格对齐。
 */
const val JUMP_TO_END_SENTINEL: Int = Int.MAX_VALUE
const val READER_VIRTUAL_ORIGIN: String = "https://reader.aperire.local/"
const val READER_INTERNAL_PREFIX: String = "__aperire/"
const val READER_FONTS_PREFIX: String = "${READER_INTERNAL_PREFIX}fonts/"
const val READER_CHAPTER_QUERY_PARAM: String = "__chapter"

private val DEFAULT_TAP_GRID_ACTIONS_STR: List<String> = listOf(
    "prev", "prev", "next",
    "prev", "toggle", "next",
    "prev", "next", "next"
)

@Serializable
enum class ReaderPageMode {
    @SerialName("paged")
    PAGED,
    @SerialName("scroll")
    SCROLL
}

@Serializable
enum class ReaderWritingMode {
    @SerialName("horizontal-tb")
    HORIZONTAL_TB,
    @SerialName("vertical-rl")
    VERTICAL_RL
}

@Serializable
enum class ReaderProgression {
    @SerialName("ltr")
    LTR,
    @SerialName("rtl")
    RTL
}

@Serializable
enum class ReaderPageTurnAnimation {
    @SerialName("slide")
    SLIDE,
    @SerialName("cover")
    COVER,
    @SerialName("fade")
    FADE,
    @SerialName("curl")
    CURL,
    @SerialName("none")
    NONE
}

@Serializable
enum class ReaderPagedColumnMode {
    @SerialName("auto")
    AUTO,
    @SerialName("single")
    SINGLE,
    @SerialName("double")
    DOUBLE
}

@Serializable
enum class ReaderChapterTurnMode {
    @SerialName("damped_pull")
    DAMPED_PULL,
    @SerialName("seamless")
    SEAMLESS
}

@Serializable
enum class ReaderPagedColumnTurnStep {
    @SerialName("spread")
    SPREAD,
    @SerialName("column")
    COLUMN
}

@Serializable
enum class ReaderDarkImageMode {
    @SerialName("original")
    ORIGINAL,
    @SerialName("dimmed")
    DIMMED,
    @SerialName("deep_dimmed")
    DEEP_DIMMED,
    @SerialName("invert")
    INVERT
}

@Serializable
enum class NavigationDirection {
    @SerialName("next")
    NEXT,
    @SerialName("prev")
    PREV,
    @SerialName("jump")
    JUMP
}

@Serializable
enum class ChapterSeekMode {
    @SerialName("preview")
    PREVIEW,
    @SerialName("commit")
    COMMIT,
    @SerialName("cancel")
    CANCEL
}

@Serializable
enum class HapticFeedbackType {
    @SerialName("boundary")
    BOUNDARY,
    @SerialName("turn")
    TURN
}

@Serializable
enum class ReaderTextAlign {
    @SerialName("auto")
    AUTO,
    @SerialName("left")
    LEFT,
    @SerialName("justify")
    JUSTIFY
}

@Serializable
enum class ReaderHyphens {
    @SerialName("auto")
    AUTO,
    @SerialName("none")
    NONE
}

@Serializable
enum class ReaderTextAutospace {
    @SerialName("normal")
    NORMAL,
    @SerialName("no-autospace")
    NO_AUTOSPACE
}

@Serializable
enum class ReaderPunctuationTrim {
    @SerialName("space-all")
    SPACE_ALL,
    @SerialName("trim-start")
    TRIM_START,
    @SerialName("normal")
    NORMAL
}

/**
 * Native 宿主与 Web Reader 之间的跨端 IPC 强类型 JSON 序列化器。
 */
val ReaderJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

/**
 * 传递给 Web Reader 的点击与滑动交互热区配置契约。
 */
@Serializable
data class TapConfig(
    val tapSidesToTurn: Boolean,
    val swapTapZones: Boolean,
    val oneHandedMode: Boolean,
    val tapInstantTurn: Boolean = false,
    val tapZoneLayout: String,
    val customTapGridX1: Float = 0.33f,
    val customTapGridX2: Float = 0.67f,
    val customTapGridY1: Float = 0.33f,
    val customTapGridY2: Float = 0.67f,
    val customTapGridActions: List<String> = emptyList(),
    val doubleTapAction: String = "none"
)

@Serializable
data class CustomFontDto(
    val id: String,
    val url: String,
    val format: String,
    val isVariable: Boolean = false,
    val minWeight: Int? = null,
    val maxWeight: Int? = null,
    val nativeWeight: Int? = null
)

/**
 * 数据层输出给 Web Reader 舞台的终态章节结构化载荷，消除客户端 HTML 拼接与正则二次拆包。
 */
@Serializable
data class ChapterBundlePayload(
    val chapterIndex: Int,
    val externalCssUrls: List<String> = emptyList(),
    val inlineCss: String = "",
    val bodyClasses: List<String> = emptyList(),
    val sectionHtml: String,
    val isFixedLayout: Boolean = false,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0
)

/**
 * Native 宿主发送给 Web Reader 的强类型入站指令集 (Inbound Commands)。
 */
@Serializable
sealed class ReaderInboundCommand {

    @Serializable
    @SerialName("CONFIGURE_BOOK")
    data class ConfigureBook(
        val bookUuid: String,
        val totalChapters: Int,
        val minChapterIndex: Int,
        val chapterUrls: List<String?>,
        val expandedPreloadWindow: Boolean = false,
        val conservativePreload: Boolean = false,
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("SET_BOOK_BOUNDARIES")
    data class SetBookBoundaries(
        val canPullPrevBook: Boolean = false,
        val canPullNextBook: Boolean = false
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("RESET_STAGE")
    data class ResetStage(
        val preserveCache: Boolean = false
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("APPLY_PALETTE")
    data class ApplyPalette(
        val bgHex: String,
        val fgHex: String,
        val imgBrightness: Float = 1.0f,
        val isDark: Boolean = false,
        val darkImageMode: ReaderDarkImageMode = ReaderDarkImageMode.DIMMED
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("APPLY_TYPOGRAPHY")
    data class ApplyTypography(
        val fontSizePx: Float,
        val lineHeight: Float,
        val paraSpacingPx: Float,
        val fontFamily: String,
        val fontWeight: Int,
        val letterSpacingPx: Float,
        val wordSpacingPx: Float,
        val indentEm: Float,
        val textAlign: ReaderTextAlign,
        val hyphens: ReaderHyphens,
        val textAutospace: ReaderTextAutospace = ReaderTextAutospace.NO_AUTOSPACE,
        val textSpacingTrim: ReaderPunctuationTrim = ReaderPunctuationTrim.SPACE_ALL,
        val styleClasses: List<String>,
        val customFonts: List<CustomFontDto> = emptyList()
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("RELOAD_CHAPTER")
    data object ReloadChapter : ReaderInboundCommand()

    @Serializable
    @SerialName("UPDATE_GESTURES")
    data class UpdateGestures(
        val tapConfig: TapConfig
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("SET_PAGE_MODE")
    data class SetPageMode(
        val mode: ReaderPageMode,
        val writingMode: ReaderWritingMode = ReaderWritingMode.HORIZONTAL_TB,
        val progression: ReaderProgression = ReaderProgression.LTR,
        val animation: ReaderPageTurnAnimation,
        val chapterTurnMode: ReaderChapterTurnMode = ReaderChapterTurnMode.DAMPED_PULL,
        val columnMode: ReaderPagedColumnMode = ReaderPagedColumnMode.AUTO,
        val columnTurnStep: ReaderPagedColumnTurnStep = ReaderPagedColumnTurnStep.SPREAD,
        val scrollStepFraction: Float = ReadingSettings.DEFAULT_SCROLL_STEP_FRACTION,
        val scrollGuideLine: Boolean = true
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("NAVIGATE")
    data class Navigate(
        val requestId: Long,
        val chapterIndex: Int,
        val url: String? = null,
        val direction: NavigationDirection = NavigationDirection.JUMP,
        val toEnd: Boolean = false,
        val initialProgress: Float = 0f,
        val initialCharOffset: Int = 0,
        val targetImagePath: String? = null,
        val targetAnchor: String? = null
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("TURN_PAGE")
    data class TurnPage(
        val forward: Boolean,
        val instant: Boolean = false,
        val silent: Boolean = false
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("SET_AUTO_SCROLL")
    data class SetAutoScroll(
        val enabled: Boolean,
        val speedLinesPerMinute: Int = ReadingSettings.DEFAULT_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("SEEK_IN_CHAPTER")
    data class SeekInChapter(
        val progress: Float,
        val page: Int = 0,
        val mode: ChapterSeekMode = ChapterSeekMode.PREVIEW
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("CLEAR_SELECTION")
    data object ClearSelection : ReaderInboundCommand()

    @Serializable
    @SerialName("APPLY_CUSTOM_CSS")
    data class ApplyCustomCss(
        val cssText: String
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("SET_SEARCH_HIGHLIGHTS")
    data class SetSearchHighlights(
        val query: String,
        val activeChapterIndex: Int = -1,
        val activeBlockIndex: Int = -1,
        val activeOccurrenceInBlock: Int = 0,
        val activeOccurrenceInChapter: Int = -1
    ) : ReaderInboundCommand()

    @Serializable
    @SerialName("SET_TTS_HIGHLIGHT")
    data class SetTtsHighlight(
        val chapterIndex: Int = -1,
        val blockIndex: Int = -1,
        val startOffset: Int = 0,
        val endOffset: Int = 0,
        val autoScroll: Boolean = true
    ) : ReaderInboundCommand()
}

@Serializable
data class SelectionRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val width: Float,
    val height: Float,
    val firstLineTop: Float = top,
    val firstLineBottom: Float = top,
    val lastLineTop: Float = bottom,
    val lastLineBottom: Float = bottom
)

@Serializable
data class TextAnchorPayload(
    val blockIndex: Int = 0,
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    val textPrefix: String? = null,
    val textExact: String = "",
    val textSuffix: String? = null
)

/**
 * Web Reader 渲染引擎通过 JavascriptInterface 回调给 Native 宿主的强类型出站事件集 (Outbound Events)。
 */
@Serializable
sealed class ReaderOutboundEvent {

    @Serializable
    @SerialName("INIT_READY")
    data object InitReady : ReaderOutboundEvent()

    @Serializable
    @SerialName("STAGE_READY")
    data class StageReady(
        val chapterIndex: Int,
        val bookUuid: String? = null
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("NAV_ACK")
    data class NavigationAck(
        val requestId: Long,
        val chapterIndex: Int,
        val success: Boolean = true,
        val error: String? = null
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("PROGRESS_CHANGED")
    data class ProgressChanged(
        val epoch: Long = 0L,
        val chapterIndex: Int,
        val progress: Float,
        val blockIndex: Int = 0,
        val currentPage: Int = 1,
        val totalPages: Int = 0,
        val snippet: String? = null
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("TEXT_SELECTION_CHANGED")
    data class TextSelectionChanged(
        val active: Boolean,
        val isScrolling: Boolean = false,
        val selectedText: String? = null,
        val rect: SelectionRect? = null,
        val anchor: TextAnchorPayload? = null
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("TAP_CENTER")
    data object TapCenter : ReaderOutboundEvent()

    @Serializable
    @SerialName("TAP_ACTION")
    data class TapAction(
        val action: String
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("PAGE_TURN_REQUEST")
    data class PageTurnRequest(
        val forward: Boolean,
        val tapFractionX: Float = 0.5f,
        val tapFractionY: Float = 0.5f
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("DOUBLE_TAP")
    data object DoubleTap : ReaderOutboundEvent()

    @Serializable
    data class NormalizedRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val isValid: Boolean
            get() = right > left && bottom > top
    }

    @Serializable
    @SerialName("IMAGE_LONG_PRESS")
    data class ImageLongPress(
        val url: String,
        val alt: String? = null,
        val width: Int = 0,
        val height: Int = 0,
        val rect: NormalizedRect? = null
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("PREV_CHAPTER")
    data object PrevChapter : ReaderOutboundEvent()

    @Serializable
    @SerialName("NEXT_CHAPTER")
    data object NextChapter : ReaderOutboundEvent()

    @Serializable
    @SerialName("CHAPTER_ACTIVATED")
    data class ChapterActivated(
        val chapterIndex: Int
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("AUTO_SCROLL_PAUSED")
    data object AutoScrollPaused : ReaderOutboundEvent()

    @Serializable
    @SerialName("AUTO_SCROLL_PAUSE_STATE")
    data class AutoScrollPauseState(
        val paused: Boolean = false
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("AUTO_SCROLL_FINISHED")
    data object AutoScrollFinished : ReaderOutboundEvent()

    @Serializable
    @SerialName("HAPTIC")
    data class Haptic(
        val type: HapticFeedbackType = HapticFeedbackType.BOUNDARY
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("ERROR")
    data class Error(
        val message: String,
        val stack: String? = null
    ) : ReaderOutboundEvent()

    @Serializable
    @SerialName("UNKNOWN_EVENT")
    data class UnknownEvent(
        val rawType: String
    ) : ReaderOutboundEvent()
}

/**
 * EPUB 配置切片映射：统一将 [ReadingSettings] 领域配置映射为 Web Reader 所需的协议契约。
 */
object EpubSliceMapper {

    private const val DARK_MODE_IMAGE_BRIGHTNESS: Float = 0.82f
    private const val DARK_MODE_DEEP_DIM_BRIGHTNESS: Float = 0.65f
    private const val DARK_MODE_INVERT_BRIGHTNESS: Float = 0.92f
    private const val LIGHT_MODE_IMAGE_BRIGHTNESS: Float = 1.0f

    fun mapFontFamily(
        fontPreset: String,
        fallbackFontPresets: List<String> = emptyList()
    ): String {
        val primary = fontPreset.trim()
        val normalizedFallbacks = fallbackFontPresets
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != primary }
            .distinct()
            .take(ReadingSettings.MAX_FALLBACK_FONTS)
            .toList()

        if (normalizedFallbacks.isEmpty()) {
            return mapSingleFontPreset(primary)
        }

        val orderedPresets = listOf(primary) + normalizedFallbacks
        val tokens = LinkedHashSet<String>()
        var hasCustom = false
        for (preset in orderedPresets) {
            if (preset.startsWith("custom_")) {
                hasCustom = true
                tokens.add("'$preset'")
            } else {
                mapSingleFontPreset(preset)
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { tokens.add(it) }
            }
        }
        if (hasCustom) {
            tokens.add("serif")
            tokens.add("sans-serif")
        }
        return tokens.joinToString(", ")
    }

    private fun mapSingleFontPreset(fontPreset: String): String = when {
        fontPreset == "system" || fontPreset.isEmpty() -> "system-ui, -apple-system, sans-serif"
        fontPreset == "serif" -> "serif"
        fontPreset.startsWith("custom_") -> "'$fontPreset', serif, sans-serif"
        fontPreset == "noto_sans" -> "sans-serif"
        fontPreset == "noto_serif" -> "serif"
        fontPreset == "kaiti" -> "STKaiti, 'KaiTi', '楷体', cursive, serif"
        else -> fontPreset
    }

    fun mapTextAlign(textAlign: TextAlignMode): ReaderTextAlign = when (textAlign) {
        TextAlignMode.Auto -> ReaderTextAlign.AUTO
        TextAlignMode.Left -> ReaderTextAlign.LEFT
        TextAlignMode.Justify -> ReaderTextAlign.JUSTIFY
    }

    fun mapHyphens(isHyphenationEnabled: Boolean): ReaderHyphens =
        if (isHyphenationEnabled) ReaderHyphens.AUTO else ReaderHyphens.NONE

    fun mapTextAutospace(autoSpaceCjkLatin: Boolean): ReaderTextAutospace =
        if (autoSpaceCjkLatin) ReaderTextAutospace.NORMAL else ReaderTextAutospace.NO_AUTOSPACE

    fun mapPunctuationTrim(mode: PunctuationTrimMode): ReaderPunctuationTrim = when (mode) {
        PunctuationTrimMode.All -> ReaderPunctuationTrim.SPACE_ALL
        PunctuationTrimMode.StartOnly -> ReaderPunctuationTrim.TRIM_START
        PunctuationTrimMode.None -> ReaderPunctuationTrim.NORMAL
    }

    fun mapStyleClasses(
        overrideFont: Boolean,
        overrideLayout: Boolean,
        disabledCssFilters: Collection<BookCssStyleFilter>,
        collapseBlankLines: Boolean = false,
        stripLeadingParagraphSpaces: Boolean = false,
        textAlign: TextAlignMode = TextAlignMode.Justify
    ): List<String> = buildList {
        if (overrideFont) add("override-font")
        if (overrideLayout) add("override-layout")
        if (collapseBlankLines) add("collapse-blank-lines")
        if (stripLeadingParagraphSpaces) add("strip-leading-spaces")
        if (textAlign == TextAlignMode.Auto) add("align-auto")
        for (filter in disabledCssFilters) {
            add(filter.cssClassName)
        }
    }

    fun mapPageMode(pageMode: PageMode): ReaderPageMode =
        if (pageMode == PageMode.Paged) ReaderPageMode.PAGED else ReaderPageMode.SCROLL

    fun mapWritingMode(direction: WritingDirection): ReaderWritingMode =
        if (direction == WritingDirection.VerticalRl) ReaderWritingMode.VERTICAL_RL else ReaderWritingMode.HORIZONTAL_TB

    fun mapProgression(progression: ReadingProgression): ReaderProgression =
        if (progression == ReadingProgression.Rtl) ReaderProgression.RTL else ReaderProgression.LTR

    fun mapPageTurnAnimation(animation: PageTurnAnimation): ReaderPageTurnAnimation = when (animation) {
        PageTurnAnimation.Slide -> ReaderPageTurnAnimation.SLIDE
        PageTurnAnimation.Cover -> ReaderPageTurnAnimation.COVER
        PageTurnAnimation.Fade -> ReaderPageTurnAnimation.FADE
        PageTurnAnimation.Curl -> ReaderPageTurnAnimation.CURL
        PageTurnAnimation.None -> ReaderPageTurnAnimation.NONE
    }

    fun mapPagedColumnMode(columnMode: PagedColumnMode): ReaderPagedColumnMode = when (columnMode) {
        PagedColumnMode.Auto -> ReaderPagedColumnMode.AUTO
        PagedColumnMode.Single -> ReaderPagedColumnMode.SINGLE
        PagedColumnMode.Double -> ReaderPagedColumnMode.DOUBLE
    }

    fun mapChapterTurnMode(mode: ChapterTurnMode): ReaderChapterTurnMode = when (mode) {
        ChapterTurnMode.DampedPull -> ReaderChapterTurnMode.DAMPED_PULL
        ChapterTurnMode.Seamless -> ReaderChapterTurnMode.SEAMLESS
    }

    fun mapPagedColumnTurnStep(step: PagedColumnTurnStep): ReaderPagedColumnTurnStep = when (step) {
        PagedColumnTurnStep.Spread -> ReaderPagedColumnTurnStep.SPREAD
        PagedColumnTurnStep.Column -> ReaderPagedColumnTurnStep.COLUMN
    }

    fun mapDarkImageMode(mode: DarkImageMode): ReaderDarkImageMode = when (mode) {
        DarkImageMode.Original -> ReaderDarkImageMode.ORIGINAL
        DarkImageMode.Dimmed -> ReaderDarkImageMode.DIMMED
        DarkImageMode.DeepDimmed -> ReaderDarkImageMode.DEEP_DIMMED
        DarkImageMode.Invert -> ReaderDarkImageMode.INVERT
    }

    fun mapImageBrightness(
        isDark: Boolean,
        darkImageMode: DarkImageMode = DarkImageMode.Dimmed
    ): Float = if (!isDark) {
        LIGHT_MODE_IMAGE_BRIGHTNESS
    } else {
        when (darkImageMode) {
            DarkImageMode.Original -> LIGHT_MODE_IMAGE_BRIGHTNESS
            DarkImageMode.Dimmed -> DARK_MODE_IMAGE_BRIGHTNESS
            DarkImageMode.DeepDimmed -> DARK_MODE_DEEP_DIM_BRIGHTNESS
            DarkImageMode.Invert -> DARK_MODE_INVERT_BRIGHTNESS
        }
    }

    fun createPaletteCommand(
        bgHex: String,
        fgHex: String,
        isDark: Boolean,
        darkImageMode: DarkImageMode = DarkImageMode.Dimmed
    ): ReaderInboundCommand.ApplyPalette = ReaderInboundCommand.ApplyPalette(
        bgHex = bgHex,
        fgHex = fgHex,
        imgBrightness = mapImageBrightness(isDark, darkImageMode),
        isDark = isDark,
        darkImageMode = mapDarkImageMode(darkImageMode)
    )

    fun mapCustomFonts(
        customFonts: List<CustomFontItem>,
        virtualOrigin: String = READER_VIRTUAL_ORIGIN
    ): List<CustomFontDto> = customFonts.map { font ->
        val formatStr = when {
            font.fileName.endsWith(".otf", ignoreCase = true) -> "opentype"
            font.fileName.endsWith(".woff2", ignoreCase = true) -> "woff2"
            font.fileName.endsWith(".woff", ignoreCase = true) -> "woff"
            else -> "truetype"
        }
        CustomFontDto(
            id = font.id,
            url = "${virtualOrigin}${READER_FONTS_PREFIX}${font.fileName}",
            format = formatStr,
            isVariable = font.isVariable,
            minWeight = font.minWeight,
            maxWeight = font.maxWeight,
            nativeWeight = font.nativeWeight
        )
    }

    fun createTypographyCommand(
        settings: ReadingSettings,
        virtualOrigin: String = READER_VIRTUAL_ORIGIN
    ): ReaderInboundCommand.ApplyTypography = ReaderInboundCommand.ApplyTypography(
        fontSizePx = settings.fontSizeSp,
        lineHeight = settings.lineHeightMultiplier,
        paraSpacingPx = settings.paragraphSpacingDp,
        fontFamily = mapFontFamily(settings.fontPreset, settings.fallbackFontPresets),
        fontWeight = settings.fontWeight,
        letterSpacingPx = settings.letterSpacingSp,
        wordSpacingPx = settings.wordSpacingSp,
        indentEm = settings.indentChars,
        textAlign = mapTextAlign(settings.textAlign),
        hyphens = mapHyphens(settings.isHyphenationEnabled),
        textAutospace = mapTextAutospace(settings.autoSpaceCjkLatin),
        textSpacingTrim = mapPunctuationTrim(settings.punctuationTrim),
        styleClasses = mapStyleClasses(
            overrideFont = settings.overrideBookFont,
            overrideLayout = settings.overrideBookLayout,
            disabledCssFilters = settings.disabledCssFilters,
            collapseBlankLines = settings.collapseBlankLines,
            stripLeadingParagraphSpaces = settings.stripLeadingParagraphSpaces,
            textAlign = settings.textAlign
        ),
        customFonts = if (virtualOrigin.isNotEmpty()) mapCustomFonts(settings.customFonts, virtualOrigin) else emptyList()
    )

    fun createPageModeCommand(
        settings: ReadingSettings,
        resolvedLayout: ResolvedWritingLayout = ResolvedWritingLayout.HORIZONTAL_LTR
    ): ReaderInboundCommand.SetPageMode = ReaderInboundCommand.SetPageMode(
        mode = mapPageMode(settings.pageMode),
        writingMode = mapWritingMode(resolvedLayout.writingDirection),
        progression = mapProgression(resolvedLayout.progression),
        animation = mapPageTurnAnimation(settings.pageTurnAnimation),
        chapterTurnMode = mapChapterTurnMode(settings.chapterTurnMode),
        columnMode = mapPagedColumnMode(settings.pagedColumnMode),
        columnTurnStep = mapPagedColumnTurnStep(settings.pagedColumnTurnStep),
        scrollStepFraction = settings.scrollStepFraction.coerceIn(
            ReadingSettings.MIN_SCROLL_STEP_FRACTION,
            ReadingSettings.MAX_SCROLL_STEP_FRACTION
        ),
        scrollGuideLine = settings.scrollGuideLine
    )

    fun createGesturesCommand(settings: ReadingSettings): ReaderInboundCommand.UpdateGestures =
        ReaderInboundCommand.UpdateGestures(
            tapConfig = settings.toTapConfig()
        )

    fun computeLayoutSignature(settings: ReadingSettings): Int =
        settings.computeLayoutSignature()
}

fun ReaderTapAction.toBridgeToken(): String = when (this) {
    ReaderTapAction.None -> "none"
    ReaderTapAction.PrevPage -> "prev"
    ReaderTapAction.NextPage -> "next"
    ReaderTapAction.ToggleControls -> "toggle"
    ReaderTapAction.ToggleBookmark -> "toggle_bookmark"
    ReaderTapAction.ToggleTheme -> "toggle_theme"
    ReaderTapAction.ToggleTts -> "toggle_tts"
    ReaderTapAction.ToggleAutoTurn -> "toggle_auto_turn"
}

fun parseReaderTapActionToken(token: String): ReaderTapAction? = when (token.trim()) {
    "none" -> ReaderTapAction.None
    "prev" -> ReaderTapAction.PrevPage
    "next" -> ReaderTapAction.NextPage
    "toggle" -> ReaderTapAction.ToggleControls
    "toggle_bookmark" -> ReaderTapAction.ToggleBookmark
    "toggle_theme" -> ReaderTapAction.ToggleTheme
    "toggle_tts" -> ReaderTapAction.ToggleTts
    "toggle_auto_turn" -> ReaderTapAction.ToggleAutoTurn
    else -> null
}

fun ReadingSettings.toTapConfig(): TapConfig {
    val layoutStr = when (tapZoneLayout) {
        TapZoneLayout.LeftRight -> "left_right"
        TapZoneLayout.UpDown -> "up_down"
        TapZoneLayout.EdgeOnly -> "edge_only"
        TapZoneLayout.RightHandedL -> "right_handed_l"
        TapZoneLayout.LeftHandedL -> "left_handed_l"
        TapZoneLayout.Custom -> "custom"
    }
    val actionsStr = if (customTapGridActions == DEFAULT_CUSTOM_TAP_GRID_ACTIONS) {
        DEFAULT_TAP_GRID_ACTIONS_STR
    } else {
        customTapGridActions.map(ReaderTapAction::toBridgeToken)
    }
    val doubleTapStr = when (doubleTapAction) {
        DoubleTapAction.None -> "none"
        DoubleTapAction.ToggleBookmark -> "toggle_bookmark"
        DoubleTapAction.ToggleAutoTurn -> "toggle_auto_turn"
        DoubleTapAction.ToggleTheme -> "toggle_theme"
    }
    return TapConfig(
        tapSidesToTurn = tapSidesToTurn,
        swapTapZones = swapTapZones,
        oneHandedMode = oneHandedMode,
        tapInstantTurn = tapInstantTurn,
        tapZoneLayout = layoutStr,
        customTapGridX1 = customTapGridX1,
        customTapGridX2 = customTapGridX2,
        customTapGridY1 = customTapGridY1,
        customTapGridY2 = customTapGridY2,
        customTapGridActions = actionsStr,
        doubleTapAction = doubleTapStr
    )
}
