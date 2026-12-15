package com.dollchestra.aperire.domain.reader

import com.dollchestra.aperire.domain.system.DarkModePreference
import kotlinx.serialization.Serializable

/**
 * 阅读器交互形态：分页或连续滚动（与书写方向正交）。
 */
@Serializable
enum class PageMode {
    Paged,
    Scroll
}

/**
 * 用户排版方向偏好。
 */
@Serializable
enum class WritingMode {
    Auto,
    Horizontal,
    VerticalRtl
}

/**
 * 渲染层有效文字排布方向（映射至 CSS `writing-mode`）。
 */
@Serializable
enum class WritingDirection {
    HorizontalTb,
    VerticalRl
}

/**
 * 渲染层与手势层有效翻页/滚动推进方向。
 */
@Serializable
enum class ReadingProgression {
    Ltr,
    Rtl
}

/**
 * 结合书籍元数据与用户偏好裁决后的终态书写与推进契约。
 */
@Serializable
data class ResolvedWritingLayout(
    val writingDirection: WritingDirection = WritingDirection.HorizontalTb,
    val progression: ReadingProgression = ReadingProgression.Ltr
) {
    val isVertical: Boolean
        get() = writingDirection == WritingDirection.VerticalRl

    val isRtl: Boolean
        get() = progression == ReadingProgression.Rtl

    companion object {
        val HORIZONTAL_LTR = ResolvedWritingLayout(
            writingDirection = WritingDirection.HorizontalTb,
            progression = ReadingProgression.Ltr
        )
        val HORIZONTAL_RTL = ResolvedWritingLayout(
            writingDirection = WritingDirection.HorizontalTb,
            progression = ReadingProgression.Rtl
        )
        val VERTICAL_RTL = ResolvedWritingLayout(
            writingDirection = WritingDirection.VerticalRl,
            progression = ReadingProgression.Rtl
        )

        fun resolve(
            preference: WritingMode,
            bookPrimaryWritingMode: String?,
            bookPageProgressionDirection: String?
        ): ResolvedWritingLayout = when (preference) {
            WritingMode.Horizontal -> HORIZONTAL_LTR
            WritingMode.VerticalRtl -> VERTICAL_RTL
            WritingMode.Auto -> {
                val wm = bookPrimaryWritingMode?.trim()?.lowercase().orEmpty()
                val ppd = bookPageProgressionDirection?.trim()?.lowercase().orEmpty()
                when {
                    wm.contains("vertical") -> VERTICAL_RTL
                    wm.contains("horizontal") && ppd == "rtl" -> HORIZONTAL_RTL
                    ppd == "rtl" -> VERTICAL_RTL
                    else -> HORIZONTAL_LTR
                }
            }
        }
    }
}

/**
 * 分页模式下的动效风格。
 */
@Serializable
enum class PageTurnAnimation {
    Slide,
    Cover,
    Fade,
    Curl,
    None;

    val usesNativeSnapshot: Boolean
        get() = this == Cover || this == Fade || this == Curl
}

/**
 * 分页模式下的分栏布局策略（横排生效，竖排始终单栏）。
 */
@Serializable
enum class PagedColumnMode {
    Auto,
    Single,
    Double
}

/**
 * 分页模式下滑动跨章的切换方式（全书首尾跨书始终保留阻尼防误触）。
 */
@Serializable
enum class ChapterTurnMode {
    DampedPull,
    Seamless
}

/**
 * 双栏分页模式下的每次翻页步进单位。
 */
@Serializable
enum class PagedColumnTurnStep {
    Spread,
    Column
}

/**
 * 阅读界面屏幕方向锁定策略。
 */
@Serializable
enum class ScreenOrientation {
    System,
    Portrait,
    Landscape
}

/**
 * 边界过冲阻尼拉动灵敏度预设（灵敏度越高，触发换章所需的物理拉动距离越短）。
 */
@Serializable
enum class DampedPullSensitivity(val thresholdDp: Float) {
    Low(96f),
    Medium(72f),
    High(56f)
}

/**
 * 屏幕点击交互抽象意图。
 */
@Serializable
enum class ReaderTapAction {
    None,
    PrevPage,
    NextPage,
    ToggleControls,
    ToggleBookmark,
    ToggleTheme,
    ToggleTts,
    ToggleAutoTurn;

    val isTurnAction: Boolean
        get() = this == PrevPage || this == NextPage
}

/** 默认自定义九宫格点击映射预设 */
val DEFAULT_CUSTOM_TAP_GRID_ACTIONS: List<ReaderTapAction> = listOf(
    ReaderTapAction.PrevPage, ReaderTapAction.PrevPage, ReaderTapAction.NextPage,
    ReaderTapAction.PrevPage, ReaderTapAction.ToggleControls, ReaderTapAction.NextPage,
    ReaderTapAction.PrevPage, ReaderTapAction.NextPage, ReaderTapAction.NextPage
)

/**
 * 屏幕翻页热区几何划分模式。
 */
@Serializable
enum class TapZoneLayout {
    LeftRight,
    UpDown,
    EdgeOnly,
    RightHandedL,
    LeftHandedL,
    Custom
}

/**
 * 屏幕双击快捷动作配置。
 */
@Serializable
enum class DoubleTapAction {
    None,
    ToggleBookmark,
    ToggleAutoTurn,
    ToggleTheme
}

/**
 * 正文段落水平对齐偏好。
 */
@Serializable
enum class TextAlignMode {
    Auto,
    Justify,
    Left
}

/**
 * CJK 全角标点挤压策略（映射至 CSS `text-spacing-trim`）。
 */
@Serializable
enum class PunctuationTrimMode {
    All,
    StartOnly,
    None
}

/**
 * 正文中文简繁转换模式。
 */
@Serializable
enum class ChineseConversionMode {
    None,
    ToSimplified,
    ToTraditional
}

/**
 * 电子书内部 CSS 样式禁用选项 (6 大精细维度)。
 */
@Serializable
enum class BookCssStyleFilter(val cssClassName: String) {
    Colors("filter-colors"),
    Fonts("filter-fonts"),
    Sizes("filter-sizes"),
    Margins("filter-margins"),
    Alignment("filter-align"),
    Decorations("filter-decorations")
}

/**
 * 状态栏原子组件类型。
 */
@Serializable
enum class JumpTrailDisplayMode {
    AutoHide,
    Always
}

@Serializable
enum class ChapterEdgeRailMode {
    OnDrag,
    Always
}

@Serializable
enum class SideEdgeComponent(val isVerticalDragGesture: Boolean) {
    JumpTrail(isVerticalDragGesture = false),
    EdgeBrightness(isVerticalDragGesture = true),
    ChapterEdgeRail(isVerticalDragGesture = true)
}

@Serializable
enum class SideEdgeSlot {
    Left,
    Right;

    val opposite: SideEdgeSlot
        get() = when (this) {
            Left -> Right
            Right -> Left
        }
}

@Serializable
enum class StatusBarComponent {
    BookTitle,
    ChapterTitle,
    ChapterPages,
    ReadingProgress,
    TimeRemaining,
    ReadingTimer,
    Time,
    Battery;

    val isFlexibleTitle: Boolean
        get() = this == BookTitle || this == ChapterTitle
}

/**
 * 阅读界面顶部与底部状态栏的插槽位置枚举。
 */
@Serializable
enum class StatusBarSlot {
    HeaderLeft, HeaderCenter, HeaderRight,
    FooterLeft, FooterCenter, FooterRight
}

/**
 * 电量指示器的展示形态。
 */
@Serializable
enum class BatteryVariant {
    IconOnly,
    PercentageOnly,
    IconAndPercentage
}

/**
 * 本章页码的展示形态。
 */
@Serializable
enum class ChapterPagesVariant {
    CurrentAndTotal,
    Remaining
}

/**
 * 全书阅读进度的展示形态。
 */
@Serializable
enum class ProgressVariant {
    TotalPercentage,
    TotalChapters,
    StandardPages
}

/**
 * 预计剩余阅读时间的统计范围。
 */
@Serializable
enum class TimeRemainingVariant {
    Chapter,
    Book
}

/**
 * 阅读计时的统计范围。
 */
@Serializable
enum class ReadingTimerVariant {
    Session,
    Today
}

/**
 * 页眉与页脚快捷布局预设。
 */
enum class StatusBarLayoutPreset(
    val headerLeft: List<StatusBarComponent>,
    val headerCenter: List<StatusBarComponent>,
    val headerRight: List<StatusBarComponent>,
    val footerLeft: List<StatusBarComponent>,
    val footerCenter: List<StatusBarComponent>,
    val footerRight: List<StatusBarComponent>
) {
    Standard(
        headerLeft = listOf(StatusBarComponent.ChapterTitle, StatusBarComponent.ChapterPages),
        headerCenter = emptyList(),
        headerRight = emptyList(),
        footerLeft = listOf(StatusBarComponent.Time, StatusBarComponent.Battery),
        footerCenter = emptyList(),
        footerRight = listOf(StatusBarComponent.ReadingProgress)
    ),
    Book(
        headerLeft = listOf(StatusBarComponent.BookTitle),
        headerCenter = emptyList(),
        headerRight = listOf(StatusBarComponent.ChapterTitle),
        footerLeft = listOf(StatusBarComponent.ChapterPages),
        footerCenter = emptyList(),
        footerRight = listOf(StatusBarComponent.ReadingProgress)
    ),
    Minimal(
        headerLeft = emptyList(),
        headerCenter = emptyList(),
        headerRight = emptyList(),
        footerLeft = emptyList(),
        footerCenter = emptyList(),
        footerRight = listOf(StatusBarComponent.ReadingProgress)
    ),
    Clean(
        headerLeft = emptyList(),
        headerCenter = emptyList(),
        headerRight = emptyList(),
        footerLeft = emptyList(),
        footerCenter = emptyList(),
        footerRight = emptyList()
    );

    fun matches(settings: ReadingSettings): Boolean =
        settings.headerLeftComponents == headerLeft &&
            settings.headerCenterComponents == headerCenter &&
            settings.headerRightComponents == headerRight &&
            settings.footerLeftComponents == footerLeft &&
            settings.footerCenterComponents == footerCenter &&
            settings.footerRightComponents == footerRight
}

/**
 * 字体排版风格分类（依据 OpenType OS/2 国际标准识别）。
 */
@Serializable
enum class FontClassification {
    Serif,
    SansSerif,
    Script
}

/**
 * 自定义导入的本地字体项。
 */
@Serializable
data class CustomFontItem(
    val id: String,
    val name: String,
    val fileName: String,
    val fileSize: Long = 0L,
    val classification: FontClassification? = null,
    val isVariable: Boolean = false,
    val minWeight: Int = 400,
    val maxWeight: Int = 400,
    val nativeWeight: Int = 400
)

@Serializable
enum class DarkImageMode {
    Original,
    Dimmed,
    DeepDimmed,
    Invert
}

/**
 * 自定义阅读配色主题项。
 */
@Serializable
data class ReaderThemeItem(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean,
    val lightBgHex: String,
    val lightTextHex: String,
    val darkBgHex: String,
    val darkTextHex: String
)

@Serializable
data class PageMargins(
    val topDp: Float,
    val bottomDp: Float,
    val leftDp: Float,
    val rightDp: Float
)

/**
 * 阅读器全局排版、主题、手势与状态栏综合配置模型。
 */
@Serializable
data class ReadingSettings(
    val fontSizeSp: Float = 17.5f,
    val lineHeightMultiplier: Float = 1.65f,
    val paragraphSpacingDp: Float = 12f,
    val pagePaddingTopDp: Float = 24f,
    val pagePaddingBottomDp: Float = 24f,
    val pagePaddingLeftDp: Float = 24f,
    val pagePaddingRightDp: Float = 24f,
    val verticalPagePaddingTopDp: Float = 56f,
    val verticalPagePaddingBottomDp: Float = 56f,
    val verticalPagePaddingLeftDp: Float = 16f,
    val verticalPagePaddingRightDp: Float = 16f,
    val selectedThemeId: String = DEFAULT_THEME_ID,
    val customThemes: List<ReaderThemeItem> = emptyList(),
    val themeMode: DarkModePreference = DarkModePreference.System,
    val darkImageMode: DarkImageMode = DarkImageMode.Dimmed,
    val eyeCareWarmth: Float = DEFAULT_EYE_CARE_WARMTH,
    val pageMode: PageMode = PageMode.Paged,
    val writingMode: WritingMode = WritingMode.Auto,

    val dampedPullSensitivity: DampedPullSensitivity = DampedPullSensitivity.Medium,
    val pullToSwitchBook: Boolean = true,
    val pageTurnAnimation: PageTurnAnimation = PageTurnAnimation.Slide,
    val chapterTurnMode: ChapterTurnMode = ChapterTurnMode.DampedPull,
    val pagedColumnMode: PagedColumnMode = PagedColumnMode.Auto,
    val pagedColumnTurnStep: PagedColumnTurnStep = PagedColumnTurnStep.Spread,
    val screenOrientation: ScreenOrientation = ScreenOrientation.System,
    val scrollStepFraction: Float = DEFAULT_SCROLL_STEP_FRACTION,
    val scrollGuideLine: Boolean = true,
    val edgeFadeMask: Boolean = false,

    val tapSidesToTurn: Boolean = true,
    val swapTapZones: Boolean = false,
    val oneHandedMode: Boolean = false,
    val tapInstantTurn: Boolean = false,
    val tapZoneLayout: TapZoneLayout = TapZoneLayout.LeftRight,
    val customTapGridX1: Float = 0.33f,
    val customTapGridX2: Float = 0.67f,
    val customTapGridY1: Float = 0.33f,
    val customTapGridY2: Float = 0.67f,
    val customTapGridActions: List<ReaderTapAction> = DEFAULT_CUSTOM_TAP_GRID_ACTIONS,

    val autoTurnEnabled: Boolean = false,
    val autoTurnIntervalSeconds: Int = DEFAULT_AUTO_TURN_INTERVAL_SECONDS,
    val autoScrollEnabled: Boolean = false,
    val autoScrollSpeedLinesPerMinute: Int = DEFAULT_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
    val doubleTapAction: DoubleTapAction = DoubleTapAction.None,

    val ttsSpeechRate: Float = DEFAULT_TTS_SPEECH_RATE,
    val ttsPitch: Float = DEFAULT_TTS_PITCH,
    val ttsEngineId: String = "",
    val ttsVoiceId: String = "",
    val ttsAutoFollow: Boolean = true,

    val volumeKeyTurn: Boolean = true,
    val reverseVolumeKeys: Boolean = false,
    val hapticFeedback: Boolean = false,
    val boundaryHapticFeedback: Boolean = true,
    val keepScreenOn: Boolean = true,
    val followSystemBrightness: Boolean = true,
    val customBrightness: Float = DEFAULT_CUSTOM_BRIGHTNESS,

    val dockActionOrder: List<ReaderDockAction> = DEFAULT_DOCK_ACTION_ORDER,

    val overrideBookFont: Boolean = false,
    val fontPreset: String = "system",
    val fallbackFontPresets: List<String> = emptyList(),
    val customFonts: List<CustomFontItem> = emptyList(),
    val customFontSpecimenText: String = "",
    val fontWeight: Int = 400,
    val customCssTimestamp: Long = 0L,
    val overrideBookLayout: Boolean = false,
    val letterSpacingSp: Float = 0f,
    val wordSpacingSp: Float = 0f,
    val indentChars: Float = 2f,
    val textAlign: TextAlignMode = TextAlignMode.Justify,
    val isHyphenationEnabled: Boolean = true,
    val autoSpaceCjkLatin: Boolean = false,
    val punctuationTrim: PunctuationTrimMode = PunctuationTrimMode.All,
    val stripLeadingParagraphSpaces: Boolean = false,
    val chineseConversion: ChineseConversionMode = ChineseConversionMode.None,
    val collapseBlankLines: Boolean = false,
    val disabledCssFilters: Set<BookCssStyleFilter> = emptySet(),

    val headerLeftComponents: List<StatusBarComponent> = StatusBarLayoutPreset.Standard.headerLeft,
    val headerCenterComponents: List<StatusBarComponent> = StatusBarLayoutPreset.Standard.headerCenter,
    val headerRightComponents: List<StatusBarComponent> = StatusBarLayoutPreset.Standard.headerRight,
    val footerLeftComponents: List<StatusBarComponent> = StatusBarLayoutPreset.Standard.footerLeft,
    val footerCenterComponents: List<StatusBarComponent> = StatusBarLayoutPreset.Standard.footerCenter,
    val footerRightComponents: List<StatusBarComponent> = StatusBarLayoutPreset.Standard.footerRight,
    val statusBarFontSizeSp: Float = 11f,
    val statusBarFollowBookFont: Boolean = false,
    val statusBarDimmed: Boolean = true,
    val batteryVariant: BatteryVariant = BatteryVariant.IconOnly,
    val chapterPagesVariant: ChapterPagesVariant = ChapterPagesVariant.CurrentAndTotal,
    val progressVariant: ProgressVariant = ProgressVariant.TotalPercentage,
    val timeRemainingVariant: TimeRemainingVariant = TimeRemainingVariant.Chapter,
    val readingTimerVariant: ReadingTimerVariant = ReadingTimerVariant.Session,
    val standardPageCharCount: Int = 800,
    val leftEdgeComponents: List<SideEdgeComponent> = DEFAULT_LEFT_EDGE_COMPONENTS,
    val rightEdgeComponents: List<SideEdgeComponent> = DEFAULT_RIGHT_EDGE_COMPONENTS,
    val jumpTrailDisplayMode: JumpTrailDisplayMode = JumpTrailDisplayMode.AutoHide,
    val chapterEdgeRailMode: ChapterEdgeRailMode = ChapterEdgeRailMode.Always
) {
    fun getSlotComponents(slot: StatusBarSlot): List<StatusBarComponent> = when (slot) {
        StatusBarSlot.HeaderLeft -> headerLeftComponents
        StatusBarSlot.HeaderCenter -> headerCenterComponents
        StatusBarSlot.HeaderRight -> headerRightComponents
        StatusBarSlot.FooterLeft -> footerLeftComponents
        StatusBarSlot.FooterCenter -> footerCenterComponents
        StatusBarSlot.FooterRight -> footerRightComponents
    }

    fun withSlotComponents(slot: StatusBarSlot, components: List<StatusBarComponent>): ReadingSettings {
        val normalized = components.distinct().take(MAX_COMPONENTS_PER_STATUS_BAR_SLOT)
        return when (slot) {
            StatusBarSlot.HeaderLeft -> copy(headerLeftComponents = normalized)
            StatusBarSlot.HeaderCenter -> copy(headerCenterComponents = normalized)
            StatusBarSlot.HeaderRight -> copy(headerRightComponents = normalized)
            StatusBarSlot.FooterLeft -> copy(footerLeftComponents = normalized)
            StatusBarSlot.FooterCenter -> copy(footerCenterComponents = normalized)
            StatusBarSlot.FooterRight -> copy(footerRightComponents = normalized)
        }
    }

    fun withStatusBarPreset(preset: StatusBarLayoutPreset): ReadingSettings = copy(
        headerLeftComponents = preset.headerLeft,
        headerCenterComponents = preset.headerCenter,
        headerRightComponents = preset.headerRight,
        footerLeftComponents = preset.footerLeft,
        footerCenterComponents = preset.footerCenter,
        footerRightComponents = preset.footerRight
    )

    fun activeStatusBarComponents(): Set<StatusBarComponent> = buildSet {
        addAll(headerLeftComponents)
        addAll(headerCenterComponents)
        addAll(headerRightComponents)
        addAll(footerLeftComponents)
        addAll(footerCenterComponents)
        addAll(footerRightComponents)
    }

    fun hasStatusBarComponent(component: StatusBarComponent): Boolean =
        component in headerLeftComponents ||
            component in headerCenterComponents ||
            component in headerRightComponents ||
            component in footerLeftComponents ||
            component in footerCenterComponents ||
            component in footerRightComponents

    fun getSideEdgeComponents(slot: SideEdgeSlot): List<SideEdgeComponent> = when (slot) {
        SideEdgeSlot.Left -> leftEdgeComponents
        SideEdgeSlot.Right -> rightEdgeComponents
    }

    fun sideOf(component: SideEdgeComponent): SideEdgeSlot? = when {
        component in leftEdgeComponents -> SideEdgeSlot.Left
        component in rightEdgeComponents -> SideEdgeSlot.Right
        else -> null
    }

    fun hasSideEdgeComponent(component: SideEdgeComponent): Boolean = sideOf(component) != null

    /**
     * 在指定侧边槽位切换组件：
     * - 已在目标槽位则移除（关闭）；
     * - 否则移入目标槽位（若在对侧则自动迁移）；
     * - 若目标槽位已存在另一纵向拖拽手势组件（亮度与本章进度轨互斥），将其自动交换到对侧。
     */
    fun toggleSideEdgeComponent(slot: SideEdgeSlot, component: SideEdgeComponent): ReadingSettings {
        val currentTarget = getSideEdgeComponents(slot)
        val currentOpposite = getSideEdgeComponents(slot.opposite)
        val (nextTarget, nextOpposite) = if (component in currentTarget) {
            (currentTarget - component) to currentOpposite
        } else {
            val cleanedOpposite = currentOpposite - component
            val conflicting = if (component.isVerticalDragGesture) {
                currentTarget.firstOrNull { it.isVerticalDragGesture && it != component }
            } else {
                null
            }
            val updatedTarget = if (conflicting != null) {
                (currentTarget - conflicting) + component
            } else {
                currentTarget + component
            }
            val updatedOpposite = if (
                conflicting != null &&
                cleanedOpposite.none { it.isVerticalDragGesture }
            ) {
                cleanedOpposite + conflicting
            } else {
                cleanedOpposite
            }
            updatedTarget to updatedOpposite
        }
        val (rawLeft, rawRight) = when (slot) {
            SideEdgeSlot.Left -> nextTarget to nextOpposite
            SideEdgeSlot.Right -> nextOpposite to nextTarget
        }
        val (normalizedLeft, normalizedRight) = normalizeSideEdgeSlots(rawLeft, rawRight)
        return copy(
            leftEdgeComponents = normalizedLeft,
            rightEdgeComponents = normalizedRight
        )
    }

    fun clearSideEdgeSlot(slot: SideEdgeSlot): ReadingSettings = when (slot) {
        SideEdgeSlot.Left -> copy(leftEdgeComponents = emptyList())
        SideEdgeSlot.Right -> copy(rightEdgeComponents = emptyList())
    }

    fun matchedStatusBarPreset(): StatusBarLayoutPreset? =
        StatusBarLayoutPreset.entries.firstOrNull { it.matches(this) }

    val hasHeaderContent: Boolean
        get() = headerLeftComponents.isNotEmpty() ||
            headerCenterComponents.isNotEmpty() ||
            headerRightComponents.isNotEmpty()

    val hasFooterContent: Boolean
        get() = footerLeftComponents.isNotEmpty() ||
            footerCenterComponents.isNotEmpty() ||
            footerRightComponents.isNotEmpty()

    fun hasCustomTypography(): Boolean {
        val default = DEFAULT
        return overrideBookFont != default.overrideBookFont ||
            fontPreset != default.fontPreset ||
            fallbackFontPresets != default.fallbackFontPresets ||
            fontSizeSp != default.fontSizeSp ||
            fontWeight != default.fontWeight ||
            overrideBookLayout != default.overrideBookLayout ||
            lineHeightMultiplier != default.lineHeightMultiplier ||
            paragraphSpacingDp != default.paragraphSpacingDp ||
            letterSpacingSp != default.letterSpacingSp ||
            wordSpacingSp != default.wordSpacingSp ||
            indentChars != default.indentChars ||
            textAlign != default.textAlign ||
            isHyphenationEnabled != default.isHyphenationEnabled ||
            autoSpaceCjkLatin != default.autoSpaceCjkLatin ||
            punctuationTrim != default.punctuationTrim ||
            stripLeadingParagraphSpaces != default.stripLeadingParagraphSpaces ||
            chineseConversion != default.chineseConversion ||
            collapseBlankLines != default.collapseBlankLines ||
            disabledCssFilters != default.disabledCssFilters
    }

    fun withResetTypography(): ReadingSettings {
        val default = DEFAULT
        return copy(
            overrideBookFont = default.overrideBookFont,
            fontPreset = default.fontPreset,
            fallbackFontPresets = default.fallbackFontPresets,
            fontSizeSp = default.fontSizeSp,
            fontWeight = default.fontWeight,
            overrideBookLayout = default.overrideBookLayout,
            lineHeightMultiplier = default.lineHeightMultiplier,
            paragraphSpacingDp = default.paragraphSpacingDp,
            letterSpacingSp = default.letterSpacingSp,
            wordSpacingSp = default.wordSpacingSp,
            indentChars = default.indentChars,
            textAlign = default.textAlign,
            isHyphenationEnabled = default.isHyphenationEnabled,
            autoSpaceCjkLatin = default.autoSpaceCjkLatin,
            punctuationTrim = default.punctuationTrim,
            stripLeadingParagraphSpaces = default.stripLeadingParagraphSpaces,
            chineseConversion = default.chineseConversion,
            collapseBlankLines = default.collapseBlankLines,
            disabledCssFilters = default.disabledCssFilters
        )
    }

    fun withResetStatusBar(): ReadingSettings {
        val default = DEFAULT
        return copy(
            headerLeftComponents = default.headerLeftComponents,
            headerCenterComponents = default.headerCenterComponents,
            headerRightComponents = default.headerRightComponents,
            footerLeftComponents = default.footerLeftComponents,
            footerCenterComponents = default.footerCenterComponents,
            footerRightComponents = default.footerRightComponents,
            statusBarFontSizeSp = default.statusBarFontSizeSp,
            statusBarFollowBookFont = default.statusBarFollowBookFont,
            statusBarDimmed = default.statusBarDimmed,
            batteryVariant = default.batteryVariant,
            chapterPagesVariant = default.chapterPagesVariant,
            progressVariant = default.progressVariant,
            timeRemainingVariant = default.timeRemainingVariant,
            readingTimerVariant = default.readingTimerVariant,
            standardPageCharCount = default.standardPageCharCount,
            leftEdgeComponents = default.leftEdgeComponents,
            rightEdgeComponents = default.rightEdgeComponents,
            jumpTrailDisplayMode = default.jumpTrailDisplayMode,
            chapterEdgeRailMode = default.chapterEdgeRailMode
        )
    }

    fun pageMarginsFor(isVertical: Boolean): PageMargins = if (isVertical) {
        PageMargins(
            topDp = verticalPagePaddingTopDp,
            bottomDp = verticalPagePaddingBottomDp,
            leftDp = verticalPagePaddingLeftDp,
            rightDp = verticalPagePaddingRightDp
        )
    } else {
        PageMargins(
            topDp = pagePaddingTopDp,
            bottomDp = pagePaddingBottomDp,
            leftDp = pagePaddingLeftDp,
            rightDp = pagePaddingRightDp
        )
    }

    /**
     * 解析当前视口下的有效页边距：宽矮横屏下对竖排天地留白按视口高度收束，避免版心过扁。
     */
    fun resolveEffectivePageMargins(
        isVertical: Boolean,
        viewportWidthDp: Float,
        viewportHeightDp: Float
    ): PageMargins {
        val base = pageMarginsFor(isVertical)
        if (!isVertical || viewportWidthDp <= viewportHeightDp || viewportHeightDp <= 0f) {
            return base
        }
        val landscapeVerticalCap = maxOf(
            LANDSCAPE_VERTICAL_MARGIN_MIN_CAP_DP,
            viewportHeightDp * LANDSCAPE_VERTICAL_MARGIN_MAX_RATIO
        )
        return base.copy(
            topDp = minOf(base.topDp, landscapeVerticalCap),
            bottomDp = minOf(base.bottomDp, landscapeVerticalCap)
        )
    }

    /**
     * 计算影响章节物理分页度量的统一排版布局签名。
     */
    fun computeLayoutSignature(): Int {
        var result = fontSizeSp.hashCode()
        result = 31 * result + lineHeightMultiplier.hashCode()
        result = 31 * result + paragraphSpacingDp.hashCode()
        result = 31 * result + fontPreset.hashCode()
        result = 31 * result + fallbackFontPresets.hashCode()
        result = 31 * result + customFonts.hashCode()
        result = 31 * result + fontWeight.hashCode()
        result = 31 * result + customCssTimestamp.hashCode()
        result = 31 * result + letterSpacingSp.hashCode()
        result = 31 * result + wordSpacingSp.hashCode()
        result = 31 * result + indentChars.hashCode()
        result = 31 * result + textAlign.hashCode()
        result = 31 * result + isHyphenationEnabled.hashCode()
        result = 31 * result + autoSpaceCjkLatin.hashCode()
        result = 31 * result + punctuationTrim.hashCode()
        result = 31 * result + stripLeadingParagraphSpaces.hashCode()
        result = 31 * result + chineseConversion.hashCode()
        result = 31 * result + collapseBlankLines.hashCode()
        result = 31 * result + overrideBookFont.hashCode()
        result = 31 * result + overrideBookLayout.hashCode()
        result = 31 * result + disabledCssFilters.hashCode()
        result = 31 * result + pageMode.hashCode()
        result = 31 * result + writingMode.hashCode()
        result = 31 * result + pagedColumnMode.hashCode()
        result = 31 * result + pagedColumnTurnStep.hashCode()
        result = 31 * result + scrollStepFraction.hashCode()
        result = 31 * result + pagePaddingTopDp.hashCode()
        result = 31 * result + pagePaddingBottomDp.hashCode()
        result = 31 * result + pagePaddingLeftDp.hashCode()
        result = 31 * result + pagePaddingRightDp.hashCode()
        result = 31 * result + verticalPagePaddingTopDp.hashCode()
        result = 31 * result + verticalPagePaddingBottomDp.hashCode()
        result = 31 * result + verticalPagePaddingLeftDp.hashCode()
        result = 31 * result + verticalPagePaddingRightDp.hashCode()
        return result
    }

    companion object {
        const val DEFAULT_THEME_ID = "wheat"
        const val MIN_EYE_CARE_WARMTH = 0f
        const val MAX_EYE_CARE_WARMTH = 1f
        const val DEFAULT_EYE_CARE_WARMTH = 0f
        const val MAX_COMPONENTS_PER_STATUS_BAR_SLOT = 2
        const val MAX_FALLBACK_FONTS = 4
        const val MIN_CUSTOM_BRIGHTNESS = 0.01f
        const val MAX_CUSTOM_BRIGHTNESS = 1.0f
        const val DEFAULT_CUSTOM_BRIGHTNESS = 0.5f
        const val MIN_AUTO_TURN_INTERVAL_SECONDS = 3
        const val MAX_AUTO_TURN_INTERVAL_SECONDS = 30
        const val DEFAULT_AUTO_TURN_INTERVAL_SECONDS = 5
        const val MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE = 5
        const val MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE = 300
        const val DEFAULT_AUTO_SCROLL_SPEED_LINES_PER_MINUTE = 40
        const val MIN_TTS_SPEECH_RATE = 0.5f
        const val MAX_TTS_SPEECH_RATE = 3.0f
        const val DEFAULT_TTS_SPEECH_RATE = 1.0f
        const val MIN_TTS_PITCH = 0.5f
        const val MAX_TTS_PITCH = 2.0f
        const val DEFAULT_TTS_PITCH = 1.0f
        const val MIN_FONT_SIZE_SP = 12f
        const val MAX_FONT_SIZE_SP = 36f
        const val MIN_FONT_WEIGHT = 100
        const val MAX_FONT_WEIGHT = 900
        const val MIN_LINE_HEIGHT_MULTIPLIER = 1.2f
        const val MAX_LINE_HEIGHT_MULTIPLIER = 2.4f
        const val MIN_PARAGRAPH_SPACING_DP = 0f
        const val MAX_PARAGRAPH_SPACING_DP = 32f
        const val MIN_LETTER_SPACING_SP = -1f
        const val MAX_LETTER_SPACING_SP = 5f
        const val MIN_WORD_SPACING_SP = 0f
        const val MAX_WORD_SPACING_SP = 8f
        const val MIN_INDENT_CHARS = 0f
        const val MAX_INDENT_CHARS = 4f
        const val MIN_PAGE_PADDING_VERTICAL_DP = 0f
        const val MAX_PAGE_PADDING_VERTICAL_DP = 64f
        const val MAX_VERTICAL_WRITING_PADDING_VERTICAL_DP = 120f
        const val MIN_PAGE_PADDING_HORIZONTAL_DP = 8f
        const val MAX_PAGE_PADDING_HORIZONTAL_DP = 48f
        const val LANDSCAPE_VERTICAL_MARGIN_MAX_RATIO = 0.05f
        const val LANDSCAPE_VERTICAL_MARGIN_MIN_CAP_DP = 24f
        const val MIN_SCROLL_STEP_FRACTION = 0.5f
        const val MAX_SCROLL_STEP_FRACTION = 1.0f
        const val DEFAULT_SCROLL_STEP_FRACTION = 0.9f
        const val MIN_STATUS_BAR_FONT_SIZE_SP = 10f
        const val MAX_STATUS_BAR_FONT_SIZE_SP = 14f
        const val MIN_STANDARD_PAGE_CHAR_COUNT = 300
        const val MAX_STANDARD_PAGE_CHAR_COUNT = 2000
        const val MAX_COMPONENTS_PER_SIDE_EDGE_SLOT = 2
        val DEFAULT_LEFT_EDGE_COMPONENTS = listOf(SideEdgeComponent.EdgeBrightness)
        val DEFAULT_RIGHT_EDGE_COMPONENTS = listOf(
            SideEdgeComponent.JumpTrail,
            SideEdgeComponent.ChapterEdgeRail
        )
        val DEFAULT = ReadingSettings()

        fun normalizeSideEdgeSlots(
            left: List<SideEdgeComponent>,
            right: List<SideEdgeComponent>
        ): Pair<List<SideEdgeComponent>, List<SideEdgeComponent>> {
            val used = HashSet<SideEdgeComponent>()
            fun sanitize(source: List<SideEdgeComponent>): List<SideEdgeComponent> {
                var hasDragGesture = false
                val kept = ArrayList<SideEdgeComponent>(MAX_COMPONENTS_PER_SIDE_EDGE_SLOT)
                for (item in source) {
                    val canKeep = item !in used && (!item.isVerticalDragGesture || !hasDragGesture)
                    if (canKeep) {
                        used.add(item)
                        if (item.isVerticalDragGesture) hasDragGesture = true
                        kept.add(item)
                    }
                }
                return kept.sortedBy { it.ordinal }
            }
            return sanitize(left) to sanitize(right)
        }
    }
}
