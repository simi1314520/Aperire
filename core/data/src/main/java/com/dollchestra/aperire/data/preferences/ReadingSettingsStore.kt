package com.dollchestra.aperire.data.preferences

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.SerializationException
import com.dollchestra.aperire.domain.reader.BookCssStyleFilter
import com.dollchestra.aperire.domain.reader.ChapterTurnMode
import com.dollchestra.aperire.domain.reader.ChineseConversionMode
import com.dollchestra.aperire.domain.reader.DarkImageMode
import com.dollchestra.aperire.domain.reader.DoubleTapAction
import com.dollchestra.aperire.domain.reader.PageMode
import com.dollchestra.aperire.domain.reader.PagedColumnMode
import com.dollchestra.aperire.domain.reader.PagedColumnTurnStep
import com.dollchestra.aperire.domain.reader.PunctuationTrimMode
import com.dollchestra.aperire.domain.reader.ScreenOrientation
import com.dollchestra.aperire.domain.reader.TextAlignMode
import com.dollchestra.aperire.domain.reader.WritingMode
import com.dollchestra.aperire.domain.reader.PageTurnAnimation
import com.dollchestra.aperire.domain.reader.DampedPullSensitivity
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.domain.reader.ReaderTapAction
import com.dollchestra.aperire.domain.reader.TapZoneLayout
import com.dollchestra.aperire.domain.reader.BatteryVariant
import com.dollchestra.aperire.domain.reader.ChapterPagesVariant
import com.dollchestra.aperire.domain.reader.ChapterEdgeRailMode
import com.dollchestra.aperire.domain.reader.JumpTrailDisplayMode
import com.dollchestra.aperire.domain.reader.SideEdgeComponent
import com.dollchestra.aperire.domain.reader.StatusBarComponent
import com.dollchestra.aperire.domain.reader.StatusBarLayoutPreset
import com.dollchestra.aperire.domain.reader.StatusBarSlot
import com.dollchestra.aperire.domain.reader.ProgressVariant
import com.dollchestra.aperire.domain.reader.ReadingTimerVariant
import com.dollchestra.aperire.domain.reader.TimeRemainingVariant
import com.dollchestra.aperire.domain.reader.ReaderThemeItem
import com.dollchestra.aperire.domain.reader.CustomFontItem
import com.dollchestra.aperire.domain.reader.ReaderDockAction
import com.dollchestra.aperire.domain.reader.ReaderDockMath
import com.dollchestra.aperire.domain.reader.ReaderJson
import com.dollchestra.aperire.domain.system.DarkModePreference

private const val DATA_STORE_NAME = "reading_settings"
private const val STATUS_BAR_NONE = "NONE"
private const val TAP_GRID_CELL_COUNT = 9
private const val CUSTOM_THEME_FIELD_COUNT = 7
private val DEFAULT_TAP_GRID_ACTIONS_SERIALIZED = ReadingSettings.DEFAULT.customTapGridActions.joinToString(",") { it.name }
internal val Context.readingDataStore by preferencesDataStore(name = DATA_STORE_NAME)

/**
 * 阅读器排版要素、翻页动效、触控交互与状态栏槽位偏好持久化数据源。
 */
class ReadingSettingsStore(context: Context) {
    private val context: Context = context.applicationContext
    private val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val FONT_SIZE = floatPreferencesKey("font_size_sp")
        val LINE_HEIGHT_MULTIPLIER = floatPreferencesKey("line_height_multiplier")
        val PARAGRAPH_SPACING = floatPreferencesKey("paragraph_spacing_dp")
        val PADDING_TOP = floatPreferencesKey("padding_top_dp")
        val PADDING_BOTTOM = floatPreferencesKey("padding_bottom_dp")
        val PADDING_LEFT = floatPreferencesKey("padding_left_dp")
        val PADDING_RIGHT = floatPreferencesKey("padding_right_dp")
        val VERTICAL_PADDING_TOP = floatPreferencesKey("vertical_padding_top_dp")
        val VERTICAL_PADDING_BOTTOM = floatPreferencesKey("vertical_padding_bottom_dp")
        val VERTICAL_PADDING_LEFT = floatPreferencesKey("vertical_padding_left_dp")
        val VERTICAL_PADDING_RIGHT = floatPreferencesKey("vertical_padding_right_dp")
        val SELECTED_THEME_ID = stringPreferencesKey("selected_theme_id")
        val CUSTOM_THEMES_SERIALIZED = stringPreferencesKey("custom_themes_serialized")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DARK_IMAGE_MODE = stringPreferencesKey("dark_image_mode")
        val EYE_CARE_WARMTH = floatPreferencesKey("eye_care_warmth")
        val PAGE_MODE = stringPreferencesKey("page_mode")
        val WRITING_MODE = stringPreferencesKey("writing_mode")

        // 翻页模式专属 (公共项)
        val DAMPED_PULL_SENSITIVITY = stringPreferencesKey("damped_pull_sensitivity")
        val PULL_TO_SWITCH_BOOK = booleanPreferencesKey("pull_to_switch_book")

        // 分页模式专属
        val PAGE_TURN_ANIMATION = stringPreferencesKey("page_turn_animation")
        val CHAPTER_TURN_MODE = stringPreferencesKey("chapter_turn_mode")
        val PAGED_COLUMN_MODE = stringPreferencesKey("paged_column_mode")
        val PAGED_COLUMN_TURN_STEP = stringPreferencesKey("paged_column_turn_step")
        val SCREEN_ORIENTATION = stringPreferencesKey("screen_orientation")

        // 连续滚动模式专属
        val SCROLL_STEP_FRACTION = floatPreferencesKey("scroll_step_fraction")
        val SCROLL_GUIDE_LINE = booleanPreferencesKey("scroll_guide_line")
        val EDGE_FADE_MASK = booleanPreferencesKey("edge_fade_mask")

        // 触控与点击翻页（通用）
        val TAP_SIDES_TO_TURN = booleanPreferencesKey("tap_sides_to_turn")
        val SWAP_TAP_ZONES = booleanPreferencesKey("swap_tap_zones")
        val ONE_HANDED_MODE = booleanPreferencesKey("one_handed_mode")
        val TAP_INSTANT_TURN = booleanPreferencesKey("tap_instant_turn")
        val TAP_ZONE_LAYOUT = stringPreferencesKey("tap_zone_layout")
        val CUSTOM_TAP_GRID_X1 = floatPreferencesKey("custom_tap_grid_x1")
        val CUSTOM_TAP_GRID_X2 = floatPreferencesKey("custom_tap_grid_x2")
        val CUSTOM_TAP_GRID_Y1 = floatPreferencesKey("custom_tap_grid_y1")
        val CUSTOM_TAP_GRID_Y2 = floatPreferencesKey("custom_tap_grid_y2")
        val CUSTOM_TAP_GRID_ACTIONS = stringPreferencesKey("custom_tap_grid_actions")

        // 自动翻页与手势
        val AUTO_TURN_ENABLED = booleanPreferencesKey("auto_turn_enabled")
        val AUTO_TURN_INTERVAL_SECONDS = intPreferencesKey("auto_turn_interval_seconds")
        val AUTO_SCROLL_ENABLED = booleanPreferencesKey("auto_scroll_enabled")
        val AUTO_SCROLL_SPEED_LINES_PER_MINUTE = intPreferencesKey("auto_scroll_speed_lines_per_minute")
        val DOUBLE_TAP_ACTION = stringPreferencesKey("double_tap_action")

        // 语音朗读 (TTS)
        val TTS_SPEECH_RATE = floatPreferencesKey("tts_speech_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val TTS_ENGINE_ID = stringPreferencesKey("tts_engine_id")
        val TTS_VOICE_ID = stringPreferencesKey("tts_voice_id")
        val TTS_AUTO_FOLLOW = booleanPreferencesKey("tts_auto_follow")

        // 通用按键与触控反馈
        val VOLUME_KEY_TURN = booleanPreferencesKey("volume_key_turn")
        val REVERSE_VOLUME_KEYS = booleanPreferencesKey("reverse_volume_keys")
        val HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback")
        val BOUNDARY_HAPTIC_FEEDBACK = booleanPreferencesKey("boundary_haptic_feedback")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val FOLLOW_SYSTEM_BRIGHTNESS = booleanPreferencesKey("follow_system_brightness")
        val CUSTOM_BRIGHTNESS = floatPreferencesKey("custom_brightness")

        val DOCK_ACTION_ORDER = stringPreferencesKey("dock_action_order")

        // 排版全要素 (Typography & Layout)
        val OVERRIDE_BOOK_FONT = booleanPreferencesKey("override_book_font")
        val FONT_PRESET = stringPreferencesKey("font_preset")
        val FALLBACK_FONT_PRESETS = stringPreferencesKey("fallback_font_presets")
        val CUSTOM_FONTS_SERIALIZED = stringPreferencesKey("custom_fonts_serialized")
        val CUSTOM_FONT_SPECIMEN_TEXT = stringPreferencesKey("custom_font_specimen_text")
        val FONT_WEIGHT = intPreferencesKey("font_weight")
        val CUSTOM_CSS_TIMESTAMP = longPreferencesKey("custom_css_timestamp")
        val OVERRIDE_BOOK_LAYOUT = booleanPreferencesKey("override_book_layout")
        val LETTER_SPACING = floatPreferencesKey("letter_spacing_sp")
        val WORD_SPACING = floatPreferencesKey("word_spacing_sp")
        val INDENT_CHARS = floatPreferencesKey("indent_chars")
        val TEXT_ALIGN = stringPreferencesKey("text_align")
        val IS_HYPHENATION_ENABLED = booleanPreferencesKey("is_hyphenation_enabled")
        val AUTO_SPACE_CJK_LATIN = booleanPreferencesKey("auto_space_cjk_latin")
        val PUNCTUATION_TRIM = stringPreferencesKey("punctuation_trim")
        val STRIP_LEADING_PARAGRAPH_SPACES = booleanPreferencesKey("strip_leading_paragraph_spaces")
        val CHINESE_CONVERSION = stringPreferencesKey("chinese_conversion")
        val COLLAPSE_BLANK_LINES = booleanPreferencesKey("collapse_blank_lines")
        val DISABLED_CSS_FILTERS = stringSetPreferencesKey("disabled_css_filters")

        // 阅读状态栏 (Header & Footer Status Bar)
        val HEADER_LEFT_COMPONENTS = stringPreferencesKey("status_bar_header_left")
        val HEADER_CENTER_COMPONENTS = stringPreferencesKey("status_bar_header_center")
        val HEADER_RIGHT_COMPONENTS = stringPreferencesKey("status_bar_header_right")
        val FOOTER_LEFT_COMPONENTS = stringPreferencesKey("status_bar_footer_left")
        val FOOTER_CENTER_COMPONENTS = stringPreferencesKey("status_bar_footer_center")
        val FOOTER_RIGHT_COMPONENTS = stringPreferencesKey("status_bar_footer_right")
        val STATUS_BAR_FONT_SIZE = floatPreferencesKey("status_bar_font_size_sp")
        val STATUS_BAR_FOLLOW_BOOK_FONT = booleanPreferencesKey("status_bar_follow_book_font")
        val STATUS_BAR_DIMMED = booleanPreferencesKey("status_bar_dimmed")
        val BATTERY_VARIANT = stringPreferencesKey("status_bar_battery_variant")
        val CHAPTER_PAGES_VARIANT = stringPreferencesKey("status_bar_chapter_pages_variant")
        val PROGRESS_VARIANT = stringPreferencesKey("status_bar_progress_variant")
        val TIME_REMAINING_VARIANT = stringPreferencesKey("status_bar_time_remaining_variant")
        val READING_TIMER_VARIANT = stringPreferencesKey("status_bar_reading_timer_variant")
        val STANDARD_PAGE_CHAR_COUNT = intPreferencesKey("status_bar_standard_page_char_count")
        val LEFT_EDGE_COMPONENTS = stringPreferencesKey("side_edge_left")
        val RIGHT_EDGE_COMPONENTS = stringPreferencesKey("side_edge_right")
        val JUMP_TRAIL_DISPLAY_MODE = stringPreferencesKey("jump_trail_display_mode")
        val CHAPTER_EDGE_RAIL_MODE = stringPreferencesKey("chapter_edge_rail_mode")
    }

    private fun filterFallbackFontPresetSequence(
        presets: Sequence<String>,
        primaryPreset: String,
        validCustomIds: Set<String>?
    ): List<String> = presets
        .map { it.trim() }
        .filter { id ->
            id.isNotEmpty() &&
                id != primaryPreset &&
                (validCustomIds == null || !id.startsWith("custom_") || id in validCustomIds)
        }
        .distinct()
        .take(ReadingSettings.MAX_FALLBACK_FONTS)
        .toList()

    private fun parseFallbackFontPresets(
        raw: String?,
        primaryPreset: String,
        customFonts: List<CustomFontItem>
    ): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val validCustomIds = customFonts.mapTo(HashSet()) { it.id }
        return filterFallbackFontPresetSequence(
            presets = raw.splitToSequence(","),
            primaryPreset = primaryPreset,
            validCustomIds = validCustomIds
        )
    }

    private fun serializeFallbackFontPresets(presets: List<String>, primaryPreset: String): String =
        filterFallbackFontPresetSequence(
            presets = presets.asSequence(),
            primaryPreset = primaryPreset,
            validCustomIds = null
        ).joinToString(",")

    private fun parseStatusBarComponents(
        raw: String?,
        default: List<StatusBarComponent>
    ): List<StatusBarComponent> {
        if (raw == null) return default
        if (raw == STATUS_BAR_NONE || raw.isBlank()) return emptyList()
        return raw.split(",")
            .mapNotNull { it.trim().toEnumOrNull<StatusBarComponent>() }
            .distinct()
            .take(ReadingSettings.MAX_COMPONENTS_PER_STATUS_BAR_SLOT)
    }

    private fun serializeStatusBarComponents(components: List<StatusBarComponent>): String {
        val normalized = components.distinct().take(ReadingSettings.MAX_COMPONENTS_PER_STATUS_BAR_SLOT)
        return if (normalized.isEmpty()) STATUS_BAR_NONE else normalized.joinToString(",") { it.name }
    }

    private fun parseSideEdgeComponents(
        raw: String?,
        default: List<SideEdgeComponent>
    ): List<SideEdgeComponent> {
        if (raw == null) return default
        if (raw == STATUS_BAR_NONE || raw.isBlank()) return emptyList()
        return raw.split(",")
            .mapNotNull { it.trim().toEnumOrNull<SideEdgeComponent>() }
            .distinct()
    }

    private fun serializeSideEdgeComponents(components: List<SideEdgeComponent>): String {
        val normalized = components.distinct().sortedBy { it.ordinal }
        return if (normalized.isEmpty()) STATUS_BAR_NONE else normalized.joinToString(",") { it.name }
    }

    private fun parseCustomTapGridActions(raw: String?, defaultActions: List<ReaderTapAction>): List<ReaderTapAction> {
        if (raw.isNullOrBlank() || raw == DEFAULT_TAP_GRID_ACTIONS_SERIALIZED) return defaultActions
        val names = raw.split(",")
        if (names.size != TAP_GRID_CELL_COUNT) return defaultActions
        return names.map { name ->
            name.trim().toEnumOrDefault(ReaderTapAction.ToggleControls)
        }
    }

    private fun parseCustomThemes(raw: String?): List<ReaderThemeItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size >= CUSTOM_THEME_FIELD_COUNT && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                ReaderThemeItem(
                    id = parts[0],
                    name = parts[1],
                    isBuiltIn = parts[2] == "1",
                    lightBgHex = parts[3],
                    lightTextHex = parts[4],
                    darkBgHex = parts[5],
                    darkTextHex = parts[6]
                )
            } else null
        }
    }

    private fun serializeCustomThemes(themes: List<ReaderThemeItem>): String {
        return themes.mapNotNull { theme ->
            val id = theme.id.replace("|", "").replace("\n", "").replace("\r", "").trim()
            val name = theme.name.replace("|", "").replace("\n", "").replace("\r", "").trim()
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
            val lightBg = theme.lightBgHex.replace("|", "").replace("\n", "").replace("\r", "").trim()
            val lightText = theme.lightTextHex.replace("|", "").replace("\n", "").replace("\r", "").trim()
            val darkBg = theme.darkBgHex.replace("|", "").replace("\n", "").replace("\r", "").trim()
            val darkText = theme.darkTextHex.replace("|", "").replace("\n", "").replace("\r", "").trim()
            "$id|$name|${if (theme.isBuiltIn) 1 else 0}|$lightBg|$lightText|$darkBg|$darkText"
        }.joinToString("\n")
    }

    private data class FontsCache(val raw: String, val items: List<CustomFontItem>)

    internal sealed interface CustomFontsParseResult {
        data class Valid(val items: List<CustomFontItem>) : CustomFontsParseResult
        data class Corrupted(val raw: String, val cause: Throwable) : CustomFontsParseResult
    }

    @Volatile
    private var fontsCache: FontsCache? = null

    internal fun parseCustomFontsResult(raw: String?): CustomFontsParseResult {
        if (raw.isNullOrBlank()) return CustomFontsParseResult.Valid(emptyList())
        val current = fontsCache
        if (current != null && current.raw == raw) return CustomFontsParseResult.Valid(current.items)
        return try {
            val parsed = ReaderJson.decodeFromString<List<CustomFontItem>>(raw)
            fontsCache = FontsCache(raw, parsed)
            CustomFontsParseResult.Valid(parsed)
        } catch (e: SerializationException) {
            Log.e(TAG, "Failed to deserialize custom fonts JSON", e)
            CustomFontsParseResult.Corrupted(raw, e)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Invalid custom fonts JSON payload", e)
            CustomFontsParseResult.Corrupted(raw, e)
        }
    }

    internal fun cachedFontsForRaw(raw: String): List<CustomFontItem>? =
        fontsCache?.takeIf { it.raw == raw }?.items

    internal fun serializeCustomFonts(fonts: List<CustomFontItem>): String =
        ReaderJson.encodeToString(fonts)

    val settingsFlow: Flow<ReadingSettings> = context.readingDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val default = ReadingSettings.DEFAULT
            val customTapGridActions = parseCustomTapGridActions(
                preferences[Keys.CUSTOM_TAP_GRID_ACTIONS],
                default.customTapGridActions
            )
            val customThemes = parseCustomThemes(preferences[Keys.CUSTOM_THEMES_SERIALIZED])
            val customFonts = when (val result = parseCustomFontsResult(preferences[Keys.CUSTOM_FONTS_SERIALIZED])) {
                is CustomFontsParseResult.Valid -> result.items
                is CustomFontsParseResult.Corrupted -> emptyList()
            }

            val fontPreset = preferences[Keys.FONT_PRESET] ?: default.fontPreset
            val (leftEdgeComponents, rightEdgeComponents) = ReadingSettings.normalizeSideEdgeSlots(
                left = parseSideEdgeComponents(preferences[Keys.LEFT_EDGE_COMPONENTS], default.leftEdgeComponents),
                right = parseSideEdgeComponents(preferences[Keys.RIGHT_EDGE_COMPONENTS], default.rightEdgeComponents)
            )

            ReadingSettings(
                fontSizeSp = (preferences[Keys.FONT_SIZE] ?: default.fontSizeSp)
                    .coerceIn(ReadingSettings.MIN_FONT_SIZE_SP, ReadingSettings.MAX_FONT_SIZE_SP),
                lineHeightMultiplier = (preferences[Keys.LINE_HEIGHT_MULTIPLIER] ?: default.lineHeightMultiplier)
                    .coerceIn(ReadingSettings.MIN_LINE_HEIGHT_MULTIPLIER, ReadingSettings.MAX_LINE_HEIGHT_MULTIPLIER),
                paragraphSpacingDp = (preferences[Keys.PARAGRAPH_SPACING] ?: default.paragraphSpacingDp)
                    .coerceIn(ReadingSettings.MIN_PARAGRAPH_SPACING_DP, ReadingSettings.MAX_PARAGRAPH_SPACING_DP),
                pagePaddingTopDp = preferences[Keys.PADDING_TOP] ?: default.pagePaddingTopDp,
                pagePaddingBottomDp = preferences[Keys.PADDING_BOTTOM] ?: default.pagePaddingBottomDp,
                pagePaddingLeftDp = preferences[Keys.PADDING_LEFT] ?: default.pagePaddingLeftDp,
                pagePaddingRightDp = preferences[Keys.PADDING_RIGHT] ?: default.pagePaddingRightDp,
                verticalPagePaddingTopDp = preferences[Keys.VERTICAL_PADDING_TOP] ?: default.verticalPagePaddingTopDp,
                verticalPagePaddingBottomDp = preferences[Keys.VERTICAL_PADDING_BOTTOM] ?: default.verticalPagePaddingBottomDp,
                verticalPagePaddingLeftDp = preferences[Keys.VERTICAL_PADDING_LEFT] ?: default.verticalPagePaddingLeftDp,
                verticalPagePaddingRightDp = preferences[Keys.VERTICAL_PADDING_RIGHT] ?: default.verticalPagePaddingRightDp,
                selectedThemeId = preferences[Keys.SELECTED_THEME_ID]?.takeIf { it.isNotBlank() } ?: default.selectedThemeId,
                customThemes = customThemes,
                themeMode = preferences[Keys.THEME_MODE].toEnumOrDefault(default.themeMode),
                darkImageMode = preferences[Keys.DARK_IMAGE_MODE].toEnumOrDefault(default.darkImageMode),
                eyeCareWarmth = (preferences[Keys.EYE_CARE_WARMTH] ?: default.eyeCareWarmth)
                    .coerceIn(ReadingSettings.MIN_EYE_CARE_WARMTH, ReadingSettings.MAX_EYE_CARE_WARMTH),
                pageMode = preferences[Keys.PAGE_MODE].toEnumOrDefault(default.pageMode),
                writingMode = preferences[Keys.WRITING_MODE].toEnumOrDefault(default.writingMode),
                dampedPullSensitivity = preferences[Keys.DAMPED_PULL_SENSITIVITY].toEnumOrDefault(default.dampedPullSensitivity),
                pullToSwitchBook = preferences[Keys.PULL_TO_SWITCH_BOOK] ?: default.pullToSwitchBook,
                pageTurnAnimation = preferences[Keys.PAGE_TURN_ANIMATION].toEnumOrDefault(default.pageTurnAnimation),
                chapterTurnMode = preferences[Keys.CHAPTER_TURN_MODE].toEnumOrDefault(default.chapterTurnMode),
                pagedColumnMode = preferences[Keys.PAGED_COLUMN_MODE].toEnumOrDefault(default.pagedColumnMode),
                pagedColumnTurnStep = preferences[Keys.PAGED_COLUMN_TURN_STEP].toEnumOrDefault(default.pagedColumnTurnStep),
                screenOrientation = preferences[Keys.SCREEN_ORIENTATION].toEnumOrDefault(default.screenOrientation),
                scrollStepFraction = (preferences[Keys.SCROLL_STEP_FRACTION] ?: default.scrollStepFraction)
                    .coerceIn(ReadingSettings.MIN_SCROLL_STEP_FRACTION, ReadingSettings.MAX_SCROLL_STEP_FRACTION),
                scrollGuideLine = preferences[Keys.SCROLL_GUIDE_LINE] ?: default.scrollGuideLine,
                edgeFadeMask = preferences[Keys.EDGE_FADE_MASK] ?: default.edgeFadeMask,
                tapSidesToTurn = preferences[Keys.TAP_SIDES_TO_TURN] ?: default.tapSidesToTurn,
                swapTapZones = preferences[Keys.SWAP_TAP_ZONES] ?: default.swapTapZones,
                oneHandedMode = preferences[Keys.ONE_HANDED_MODE] ?: default.oneHandedMode,
                tapInstantTurn = preferences[Keys.TAP_INSTANT_TURN] ?: default.tapInstantTurn,
                tapZoneLayout = preferences[Keys.TAP_ZONE_LAYOUT].toEnumOrDefault(default.tapZoneLayout),
                customTapGridX1 = preferences[Keys.CUSTOM_TAP_GRID_X1] ?: default.customTapGridX1,
                customTapGridX2 = preferences[Keys.CUSTOM_TAP_GRID_X2] ?: default.customTapGridX2,
                customTapGridY1 = preferences[Keys.CUSTOM_TAP_GRID_Y1] ?: default.customTapGridY1,
                customTapGridY2 = preferences[Keys.CUSTOM_TAP_GRID_Y2] ?: default.customTapGridY2,
                customTapGridActions = customTapGridActions,
                autoTurnEnabled = preferences[Keys.AUTO_TURN_ENABLED] ?: default.autoTurnEnabled,
                autoTurnIntervalSeconds = preferences[Keys.AUTO_TURN_INTERVAL_SECONDS] ?: default.autoTurnIntervalSeconds,
                autoScrollEnabled = preferences[Keys.AUTO_SCROLL_ENABLED] ?: default.autoScrollEnabled,
                autoScrollSpeedLinesPerMinute = preferences[Keys.AUTO_SCROLL_SPEED_LINES_PER_MINUTE]
                    ?: default.autoScrollSpeedLinesPerMinute,
                doubleTapAction = preferences[Keys.DOUBLE_TAP_ACTION].toEnumOrDefault(default.doubleTapAction),
                ttsSpeechRate = (preferences[Keys.TTS_SPEECH_RATE] ?: default.ttsSpeechRate)
                    .coerceIn(ReadingSettings.MIN_TTS_SPEECH_RATE, ReadingSettings.MAX_TTS_SPEECH_RATE),
                ttsPitch = (preferences[Keys.TTS_PITCH] ?: default.ttsPitch)
                    .coerceIn(ReadingSettings.MIN_TTS_PITCH, ReadingSettings.MAX_TTS_PITCH),
                ttsEngineId = preferences[Keys.TTS_ENGINE_ID] ?: default.ttsEngineId,
                ttsVoiceId = preferences[Keys.TTS_VOICE_ID] ?: default.ttsVoiceId,
                ttsAutoFollow = preferences[Keys.TTS_AUTO_FOLLOW] ?: default.ttsAutoFollow,
                volumeKeyTurn = preferences[Keys.VOLUME_KEY_TURN] ?: default.volumeKeyTurn,
                reverseVolumeKeys = preferences[Keys.REVERSE_VOLUME_KEYS] ?: default.reverseVolumeKeys,
                hapticFeedback = preferences[Keys.HAPTIC_FEEDBACK] ?: default.hapticFeedback,
                boundaryHapticFeedback = preferences[Keys.BOUNDARY_HAPTIC_FEEDBACK] ?: default.boundaryHapticFeedback,
                keepScreenOn = preferences[Keys.KEEP_SCREEN_ON] ?: default.keepScreenOn,
                followSystemBrightness = preferences[Keys.FOLLOW_SYSTEM_BRIGHTNESS] ?: default.followSystemBrightness,
                customBrightness = (preferences[Keys.CUSTOM_BRIGHTNESS] ?: default.customBrightness)
                    .coerceIn(ReadingSettings.MIN_CUSTOM_BRIGHTNESS, ReadingSettings.MAX_CUSTOM_BRIGHTNESS),
                dockActionOrder = ReaderDockMath.normalizeDockOrder(
                    (preferences[Keys.DOCK_ACTION_ORDER] ?: default.dockActionOrder.joinToString(",") { it.name })
                        .split(",")
                        .mapNotNull { it.trim().toEnumOrNull<ReaderDockAction>() }
                ),
                overrideBookFont = preferences[Keys.OVERRIDE_BOOK_FONT] ?: default.overrideBookFont,
                fontPreset = fontPreset,
                fallbackFontPresets = parseFallbackFontPresets(
                    raw = preferences[Keys.FALLBACK_FONT_PRESETS],
                    primaryPreset = fontPreset,
                    customFonts = customFonts
                ),
                customFonts = customFonts,
                customFontSpecimenText = preferences[Keys.CUSTOM_FONT_SPECIMEN_TEXT] ?: default.customFontSpecimenText,
                fontWeight = (preferences[Keys.FONT_WEIGHT] ?: default.fontWeight)
                    .coerceIn(ReadingSettings.MIN_FONT_WEIGHT, ReadingSettings.MAX_FONT_WEIGHT),
                customCssTimestamp = preferences[Keys.CUSTOM_CSS_TIMESTAMP] ?: default.customCssTimestamp,
                overrideBookLayout = preferences[Keys.OVERRIDE_BOOK_LAYOUT] ?: default.overrideBookLayout,
                letterSpacingSp = (preferences[Keys.LETTER_SPACING] ?: default.letterSpacingSp)
                    .coerceIn(ReadingSettings.MIN_LETTER_SPACING_SP, ReadingSettings.MAX_LETTER_SPACING_SP),
                wordSpacingSp = (preferences[Keys.WORD_SPACING] ?: default.wordSpacingSp)
                    .coerceIn(ReadingSettings.MIN_WORD_SPACING_SP, ReadingSettings.MAX_WORD_SPACING_SP),
                indentChars = (preferences[Keys.INDENT_CHARS] ?: default.indentChars)
                    .coerceIn(ReadingSettings.MIN_INDENT_CHARS, ReadingSettings.MAX_INDENT_CHARS),
                textAlign = preferences[Keys.TEXT_ALIGN].toEnumOrDefault(default.textAlign),
                isHyphenationEnabled = preferences[Keys.IS_HYPHENATION_ENABLED] ?: default.isHyphenationEnabled,
                autoSpaceCjkLatin = preferences[Keys.AUTO_SPACE_CJK_LATIN] ?: default.autoSpaceCjkLatin,
                punctuationTrim = preferences[Keys.PUNCTUATION_TRIM].toEnumOrDefault(default.punctuationTrim),
                stripLeadingParagraphSpaces = preferences[Keys.STRIP_LEADING_PARAGRAPH_SPACES] ?: default.stripLeadingParagraphSpaces,
                chineseConversion = preferences[Keys.CHINESE_CONVERSION].toEnumOrDefault(default.chineseConversion),
                collapseBlankLines = preferences[Keys.COLLAPSE_BLANK_LINES] ?: default.collapseBlankLines,
                disabledCssFilters = preferences[Keys.DISABLED_CSS_FILTERS]
                    ?.mapNotNull { it.toEnumOrNull<BookCssStyleFilter>() }
                    ?.toSet()
                    ?: default.disabledCssFilters,
                headerLeftComponents = parseStatusBarComponents(preferences[Keys.HEADER_LEFT_COMPONENTS], default.headerLeftComponents),
                headerCenterComponents = parseStatusBarComponents(preferences[Keys.HEADER_CENTER_COMPONENTS], default.headerCenterComponents),
                headerRightComponents = parseStatusBarComponents(preferences[Keys.HEADER_RIGHT_COMPONENTS], default.headerRightComponents),
                footerLeftComponents = parseStatusBarComponents(preferences[Keys.FOOTER_LEFT_COMPONENTS], default.footerLeftComponents),
                footerCenterComponents = parseStatusBarComponents(preferences[Keys.FOOTER_CENTER_COMPONENTS], default.footerCenterComponents),
                footerRightComponents = parseStatusBarComponents(preferences[Keys.FOOTER_RIGHT_COMPONENTS], default.footerRightComponents),
                statusBarFontSizeSp = preferences[Keys.STATUS_BAR_FONT_SIZE] ?: default.statusBarFontSizeSp,
                statusBarFollowBookFont = preferences[Keys.STATUS_BAR_FOLLOW_BOOK_FONT] ?: default.statusBarFollowBookFont,
                statusBarDimmed = preferences[Keys.STATUS_BAR_DIMMED] ?: default.statusBarDimmed,
                batteryVariant = preferences[Keys.BATTERY_VARIANT].toEnumOrDefault(default.batteryVariant),
                chapterPagesVariant = preferences[Keys.CHAPTER_PAGES_VARIANT].toEnumOrDefault(default.chapterPagesVariant),
                progressVariant = preferences[Keys.PROGRESS_VARIANT].toEnumOrDefault(default.progressVariant),
                timeRemainingVariant = preferences[Keys.TIME_REMAINING_VARIANT].toEnumOrDefault(default.timeRemainingVariant),
                readingTimerVariant = preferences[Keys.READING_TIMER_VARIANT].toEnumOrDefault(default.readingTimerVariant),
                standardPageCharCount = preferences[Keys.STANDARD_PAGE_CHAR_COUNT] ?: default.standardPageCharCount,
                leftEdgeComponents = leftEdgeComponents,
                rightEdgeComponents = rightEdgeComponents,
                jumpTrailDisplayMode = preferences[Keys.JUMP_TRAIL_DISPLAY_MODE].toEnumOrDefault(default.jumpTrailDisplayMode),
                chapterEdgeRailMode = preferences[Keys.CHAPTER_EDGE_RAIL_MODE].toEnumOrDefault(default.chapterEdgeRailMode)
            )
        }
        .distinctUntilChanged()

    @Volatile
    private var lastMirroredSettings: ReadingSettings? = null

    val settingsState: StateFlow<ReadingSettings> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val initial = readStartupMirrorOrNull(context)?.also { lastMirroredSettings = it }
            ?: ReadingSettings.DEFAULT
        settingsFlow
            .onEach { settings ->
                if (lastMirroredSettings != settings) {
                    lastMirroredSettings = settings
                    saveStartupMirrorSync(context, settings)
                }
            }
            .stateIn(
                scope = cacheScope,
                started = SharingStarted.Eagerly,
                initialValue = initial
            )
    }

    fun warmup() {
        settingsState
    }

    private suspend fun <T> updateKey(key: Preferences.Key<T>, value: T) {
        context.readingDataStore.edit { preferences ->
            if (preferences[key] == value) return@edit
            preferences[key] = value
        }
    }

    suspend fun updateSettings(settings: ReadingSettings) {
        context.readingDataStore.edit { preferences ->
            preferences.writeReadingSettings(settings, includeLocalFonts = true)
        }
    }

    /**
     * 写入跨设备通用的便携阅读器偏好，保留本机字体预设、自定义字体列表与预览示例文本。
     */
    suspend fun updatePortableSettings(settings: ReadingSettings) {
        context.readingDataStore.edit { preferences ->
            preferences.writeReadingSettings(settings, includeLocalFonts = false)
        }
    }

    private fun MutablePreferences.writeReadingSettings(
        settings: ReadingSettings,
        includeLocalFonts: Boolean
    ) {
        val customThemesSerialized = serializeCustomThemes(settings.customThemes)
        this[Keys.FONT_SIZE] = settings.fontSizeSp.coerceIn(
            ReadingSettings.MIN_FONT_SIZE_SP,
            ReadingSettings.MAX_FONT_SIZE_SP
        )
        this[Keys.LINE_HEIGHT_MULTIPLIER] = settings.lineHeightMultiplier.coerceIn(
            ReadingSettings.MIN_LINE_HEIGHT_MULTIPLIER,
            ReadingSettings.MAX_LINE_HEIGHT_MULTIPLIER
        )
        this[Keys.PARAGRAPH_SPACING] = settings.paragraphSpacingDp.coerceIn(
            ReadingSettings.MIN_PARAGRAPH_SPACING_DP,
            ReadingSettings.MAX_PARAGRAPH_SPACING_DP
        )
        this[Keys.PADDING_TOP] = settings.pagePaddingTopDp
        this[Keys.PADDING_BOTTOM] = settings.pagePaddingBottomDp
        this[Keys.PADDING_LEFT] = settings.pagePaddingLeftDp
        this[Keys.PADDING_RIGHT] = settings.pagePaddingRightDp
        this[Keys.VERTICAL_PADDING_TOP] = settings.verticalPagePaddingTopDp
        this[Keys.VERTICAL_PADDING_BOTTOM] = settings.verticalPagePaddingBottomDp
        this[Keys.VERTICAL_PADDING_LEFT] = settings.verticalPagePaddingLeftDp
        this[Keys.VERTICAL_PADDING_RIGHT] = settings.verticalPagePaddingRightDp
        this[Keys.SELECTED_THEME_ID] = settings.selectedThemeId
        this[Keys.CUSTOM_THEMES_SERIALIZED] = customThemesSerialized
        this[Keys.THEME_MODE] = settings.themeMode.name
        this[Keys.DARK_IMAGE_MODE] = settings.darkImageMode.name
        this[Keys.EYE_CARE_WARMTH] = settings.eyeCareWarmth.coerceIn(
            ReadingSettings.MIN_EYE_CARE_WARMTH,
            ReadingSettings.MAX_EYE_CARE_WARMTH
        )
        this[Keys.PAGE_MODE] = settings.pageMode.name
        this[Keys.WRITING_MODE] = settings.writingMode.name
        this[Keys.DAMPED_PULL_SENSITIVITY] = settings.dampedPullSensitivity.name
        this[Keys.PULL_TO_SWITCH_BOOK] = settings.pullToSwitchBook
        this[Keys.PAGE_TURN_ANIMATION] = settings.pageTurnAnimation.name
        this[Keys.CHAPTER_TURN_MODE] = settings.chapterTurnMode.name
        this[Keys.PAGED_COLUMN_MODE] = settings.pagedColumnMode.name
        this[Keys.PAGED_COLUMN_TURN_STEP] = settings.pagedColumnTurnStep.name
        this[Keys.SCREEN_ORIENTATION] = settings.screenOrientation.name
        this[Keys.SCROLL_STEP_FRACTION] = settings.scrollStepFraction.coerceIn(
            ReadingSettings.MIN_SCROLL_STEP_FRACTION,
            ReadingSettings.MAX_SCROLL_STEP_FRACTION
        )
        this[Keys.SCROLL_GUIDE_LINE] = settings.scrollGuideLine
        this[Keys.EDGE_FADE_MASK] = settings.edgeFadeMask
        this[Keys.TAP_SIDES_TO_TURN] = settings.tapSidesToTurn
        this[Keys.SWAP_TAP_ZONES] = settings.swapTapZones
        this[Keys.ONE_HANDED_MODE] = settings.oneHandedMode
        this[Keys.TAP_INSTANT_TURN] = settings.tapInstantTurn
        this[Keys.TAP_ZONE_LAYOUT] = settings.tapZoneLayout.name
        this[Keys.CUSTOM_TAP_GRID_X1] = settings.customTapGridX1
        this[Keys.CUSTOM_TAP_GRID_X2] = settings.customTapGridX2
        this[Keys.CUSTOM_TAP_GRID_Y1] = settings.customTapGridY1
        this[Keys.CUSTOM_TAP_GRID_Y2] = settings.customTapGridY2
        this[Keys.CUSTOM_TAP_GRID_ACTIONS] = settings.customTapGridActions.joinToString(",") { it.name }
        this[Keys.AUTO_TURN_ENABLED] = settings.autoTurnEnabled
        this[Keys.AUTO_TURN_INTERVAL_SECONDS] = settings.autoTurnIntervalSeconds
        this[Keys.AUTO_SCROLL_ENABLED] = settings.autoScrollEnabled
        this[Keys.AUTO_SCROLL_SPEED_LINES_PER_MINUTE] = settings.autoScrollSpeedLinesPerMinute
        this[Keys.DOUBLE_TAP_ACTION] = settings.doubleTapAction.name
        this[Keys.TTS_SPEECH_RATE] = settings.ttsSpeechRate.coerceIn(
            ReadingSettings.MIN_TTS_SPEECH_RATE,
            ReadingSettings.MAX_TTS_SPEECH_RATE
        )
        this[Keys.TTS_PITCH] = settings.ttsPitch.coerceIn(
            ReadingSettings.MIN_TTS_PITCH,
            ReadingSettings.MAX_TTS_PITCH
        )
        this[Keys.TTS_ENGINE_ID] = settings.ttsEngineId
        this[Keys.TTS_VOICE_ID] = settings.ttsVoiceId
        this[Keys.TTS_AUTO_FOLLOW] = settings.ttsAutoFollow
        this[Keys.VOLUME_KEY_TURN] = settings.volumeKeyTurn
        this[Keys.REVERSE_VOLUME_KEYS] = settings.reverseVolumeKeys
        this[Keys.HAPTIC_FEEDBACK] = settings.hapticFeedback
        this[Keys.BOUNDARY_HAPTIC_FEEDBACK] = settings.boundaryHapticFeedback
        this[Keys.KEEP_SCREEN_ON] = settings.keepScreenOn
        this[Keys.FOLLOW_SYSTEM_BRIGHTNESS] = settings.followSystemBrightness
        this[Keys.CUSTOM_BRIGHTNESS] = settings.customBrightness.coerceIn(
            ReadingSettings.MIN_CUSTOM_BRIGHTNESS,
            ReadingSettings.MAX_CUSTOM_BRIGHTNESS
        )
        this[Keys.DOCK_ACTION_ORDER] = settings.dockActionOrder.joinToString(",") { it.name }
        this[Keys.OVERRIDE_BOOK_FONT] = settings.overrideBookFont
        if (includeLocalFonts) {
            this[Keys.FONT_PRESET] = settings.fontPreset
            this[Keys.FALLBACK_FONT_PRESETS] = serializeFallbackFontPresets(
                settings.fallbackFontPresets,
                settings.fontPreset
            )
            this[Keys.CUSTOM_FONTS_SERIALIZED] = serializeCustomFonts(settings.customFonts)
            this[Keys.CUSTOM_FONT_SPECIMEN_TEXT] = settings.customFontSpecimenText
        }
        this[Keys.FONT_WEIGHT] = settings.fontWeight.coerceIn(
            ReadingSettings.MIN_FONT_WEIGHT,
            ReadingSettings.MAX_FONT_WEIGHT
        )
        this[Keys.CUSTOM_CSS_TIMESTAMP] = settings.customCssTimestamp
        this[Keys.OVERRIDE_BOOK_LAYOUT] = settings.overrideBookLayout
        this[Keys.LETTER_SPACING] = settings.letterSpacingSp.coerceIn(
            ReadingSettings.MIN_LETTER_SPACING_SP,
            ReadingSettings.MAX_LETTER_SPACING_SP
        )
        this[Keys.WORD_SPACING] = settings.wordSpacingSp.coerceIn(
            ReadingSettings.MIN_WORD_SPACING_SP,
            ReadingSettings.MAX_WORD_SPACING_SP
        )
        this[Keys.INDENT_CHARS] = settings.indentChars.coerceIn(
            ReadingSettings.MIN_INDENT_CHARS,
            ReadingSettings.MAX_INDENT_CHARS
        )
        this[Keys.TEXT_ALIGN] = settings.textAlign.name
        this[Keys.IS_HYPHENATION_ENABLED] = settings.isHyphenationEnabled
        this[Keys.AUTO_SPACE_CJK_LATIN] = settings.autoSpaceCjkLatin
        this[Keys.PUNCTUATION_TRIM] = settings.punctuationTrim.name
        this[Keys.STRIP_LEADING_PARAGRAPH_SPACES] = settings.stripLeadingParagraphSpaces
        this[Keys.CHINESE_CONVERSION] = settings.chineseConversion.name
        this[Keys.COLLAPSE_BLANK_LINES] = settings.collapseBlankLines
        this[Keys.DISABLED_CSS_FILTERS] = settings.disabledCssFilters.map { it.name }.toSet()
        this[Keys.HEADER_LEFT_COMPONENTS] = serializeStatusBarComponents(settings.headerLeftComponents)
        this[Keys.HEADER_CENTER_COMPONENTS] = serializeStatusBarComponents(settings.headerCenterComponents)
        this[Keys.HEADER_RIGHT_COMPONENTS] = serializeStatusBarComponents(settings.headerRightComponents)
        this[Keys.FOOTER_LEFT_COMPONENTS] = serializeStatusBarComponents(settings.footerLeftComponents)
        this[Keys.FOOTER_CENTER_COMPONENTS] = serializeStatusBarComponents(settings.footerCenterComponents)
        this[Keys.FOOTER_RIGHT_COMPONENTS] = serializeStatusBarComponents(settings.footerRightComponents)
        this[Keys.STATUS_BAR_FONT_SIZE] = settings.statusBarFontSizeSp
        this[Keys.STATUS_BAR_FOLLOW_BOOK_FONT] = settings.statusBarFollowBookFont
        this[Keys.STATUS_BAR_DIMMED] = settings.statusBarDimmed
        this[Keys.BATTERY_VARIANT] = settings.batteryVariant.name
        this[Keys.CHAPTER_PAGES_VARIANT] = settings.chapterPagesVariant.name
        this[Keys.PROGRESS_VARIANT] = settings.progressVariant.name
        this[Keys.TIME_REMAINING_VARIANT] = settings.timeRemainingVariant.name
        this[Keys.READING_TIMER_VARIANT] = settings.readingTimerVariant.name
        this[Keys.STANDARD_PAGE_CHAR_COUNT] = settings.standardPageCharCount
        val (normalizedLeft, normalizedRight) = ReadingSettings.normalizeSideEdgeSlots(
            left = settings.leftEdgeComponents,
            right = settings.rightEdgeComponents
        )
        this[Keys.LEFT_EDGE_COMPONENTS] = serializeSideEdgeComponents(normalizedLeft)
        this[Keys.RIGHT_EDGE_COMPONENTS] = serializeSideEdgeComponents(normalizedRight)
        this[Keys.JUMP_TRAIL_DISPLAY_MODE] = settings.jumpTrailDisplayMode.name
        this[Keys.CHAPTER_EDGE_RAIL_MODE] = settings.chapterEdgeRailMode.name
    }

    suspend fun updatePageMode(pageMode: PageMode) = updateKey(Keys.PAGE_MODE, pageMode.name)

    suspend fun updateWritingMode(writingMode: WritingMode) = updateKey(Keys.WRITING_MODE, writingMode.name)

    suspend fun updatePageTurnAnimation(animation: PageTurnAnimation) =
        updateKey(Keys.PAGE_TURN_ANIMATION, animation.name)

    suspend fun updateChapterTurnMode(mode: ChapterTurnMode) =
        updateKey(Keys.CHAPTER_TURN_MODE, mode.name)

    suspend fun updatePagedColumnMode(columnMode: PagedColumnMode) =
        updateKey(Keys.PAGED_COLUMN_MODE, columnMode.name)

    suspend fun updatePagedColumnTurnStep(step: PagedColumnTurnStep) =
        updateKey(Keys.PAGED_COLUMN_TURN_STEP, step.name)

    suspend fun updateScreenOrientation(orientation: ScreenOrientation) =
        updateKey(Keys.SCREEN_ORIENTATION, orientation.name)

    suspend fun updateScrollGuideLine(enabled: Boolean) = updateKey(Keys.SCROLL_GUIDE_LINE, enabled)

    suspend fun updateEdgeFadeMask(enabled: Boolean) = updateKey(Keys.EDGE_FADE_MASK, enabled)

    suspend fun updateTapSidesToTurn(enabled: Boolean) = updateKey(Keys.TAP_SIDES_TO_TURN, enabled)

    suspend fun updateSwapTapZones(enabled: Boolean) = updateKey(Keys.SWAP_TAP_ZONES, enabled)

    suspend fun updateOneHandedMode(enabled: Boolean) = updateKey(Keys.ONE_HANDED_MODE, enabled)

    suspend fun updateTapInstantTurn(enabled: Boolean) = updateKey(Keys.TAP_INSTANT_TURN, enabled)

    suspend fun updateTapZoneLayout(layout: TapZoneLayout) = updateKey(Keys.TAP_ZONE_LAYOUT, layout.name)

    suspend fun updateCustomTapGrid(
        x1: Float,
        x2: Float,
        y1: Float,
        y2: Float,
        actions: List<ReaderTapAction>
    ) {
        val serializedActions = actions.joinToString(",") { it.name }
        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.CUSTOM_TAP_GRID_X1] == x1 &&
                preferences[Keys.CUSTOM_TAP_GRID_X2] == x2 &&
                preferences[Keys.CUSTOM_TAP_GRID_Y1] == y1 &&
                preferences[Keys.CUSTOM_TAP_GRID_Y2] == y2 &&
                preferences[Keys.CUSTOM_TAP_GRID_ACTIONS] == serializedActions
            ) return@edit

            preferences[Keys.CUSTOM_TAP_GRID_X1] = x1
            preferences[Keys.CUSTOM_TAP_GRID_X2] = x2
            preferences[Keys.CUSTOM_TAP_GRID_Y1] = y1
            preferences[Keys.CUSTOM_TAP_GRID_Y2] = y2
            preferences[Keys.CUSTOM_TAP_GRID_ACTIONS] = serializedActions
        }
    }

    suspend fun resetCustomTapGrid() {
        context.readingDataStore.edit { preferences ->
            val default = ReadingSettings.DEFAULT
            if (preferences[Keys.CUSTOM_TAP_GRID_X1] == default.customTapGridX1 &&
                preferences[Keys.CUSTOM_TAP_GRID_X2] == default.customTapGridX2 &&
                preferences[Keys.CUSTOM_TAP_GRID_Y1] == default.customTapGridY1 &&
                preferences[Keys.CUSTOM_TAP_GRID_Y2] == default.customTapGridY2 &&
                (preferences[Keys.CUSTOM_TAP_GRID_ACTIONS] == null || preferences[Keys.CUSTOM_TAP_GRID_ACTIONS] == DEFAULT_TAP_GRID_ACTIONS_SERIALIZED)
            ) return@edit
            preferences[Keys.CUSTOM_TAP_GRID_X1] = default.customTapGridX1
            preferences[Keys.CUSTOM_TAP_GRID_X2] = default.customTapGridX2
            preferences[Keys.CUSTOM_TAP_GRID_Y1] = default.customTapGridY1
            preferences[Keys.CUSTOM_TAP_GRID_Y2] = default.customTapGridY2
            preferences[Keys.CUSTOM_TAP_GRID_ACTIONS] = DEFAULT_TAP_GRID_ACTIONS_SERIALIZED
        }
    }

    suspend fun updateAutoTurnEnabled(enabled: Boolean) = updateKey(Keys.AUTO_TURN_ENABLED, enabled)

    suspend fun updateAutoTurnIntervalSeconds(seconds: Int) =
        updateKey(Keys.AUTO_TURN_INTERVAL_SECONDS, seconds)

    suspend fun updateAutoScrollEnabled(enabled: Boolean) = updateKey(Keys.AUTO_SCROLL_ENABLED, enabled)

    suspend fun updateAutoScrollSpeedLinesPerMinute(linesPerMinute: Int) =
        updateKey(Keys.AUTO_SCROLL_SPEED_LINES_PER_MINUTE, linesPerMinute)

    suspend fun updateDoubleTapAction(action: DoubleTapAction) =
        updateKey(Keys.DOUBLE_TAP_ACTION, action.name)

    suspend fun updateVolumeKeyTurn(enabled: Boolean) = updateKey(Keys.VOLUME_KEY_TURN, enabled)

    suspend fun updateReverseVolumeKeys(enabled: Boolean) = updateKey(Keys.REVERSE_VOLUME_KEYS, enabled)

    suspend fun updateHapticFeedback(enabled: Boolean) = updateKey(Keys.HAPTIC_FEEDBACK, enabled)

    suspend fun updateBoundaryHapticFeedback(enabled: Boolean) =
        updateKey(Keys.BOUNDARY_HAPTIC_FEEDBACK, enabled)

    suspend fun updateKeepScreenOn(enabled: Boolean) = updateKey(Keys.KEEP_SCREEN_ON, enabled)

    suspend fun updateBrightness(followSystem: Boolean, brightness: Float) {
        val clamped = brightness.coerceIn(
            ReadingSettings.MIN_CUSTOM_BRIGHTNESS,
            ReadingSettings.MAX_CUSTOM_BRIGHTNESS
        )
        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.FOLLOW_SYSTEM_BRIGHTNESS] == followSystem &&
                preferences[Keys.CUSTOM_BRIGHTNESS] == clamped
            ) return@edit
            preferences[Keys.FOLLOW_SYSTEM_BRIGHTNESS] = followSystem
            preferences[Keys.CUSTOM_BRIGHTNESS] = clamped
        }
    }

    suspend fun updateBookStyleOverride(overrideFont: Boolean, overrideLayout: Boolean) {
        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.OVERRIDE_BOOK_FONT] == overrideFont &&
                preferences[Keys.OVERRIDE_BOOK_LAYOUT] == overrideLayout
            ) return@edit
            preferences[Keys.OVERRIDE_BOOK_FONT] = overrideFont
            preferences[Keys.OVERRIDE_BOOK_LAYOUT] = overrideLayout
        }
    }

    suspend fun updateDockActionOrder(order: List<ReaderDockAction>) =
        updateKey(Keys.DOCK_ACTION_ORDER, order.joinToString(",") { it.name })

    suspend fun updateOverrideBookFont(enabled: Boolean) = updateKey(Keys.OVERRIDE_BOOK_FONT, enabled)

    private fun MutablePreferences.cleanupFallbackFontPresetsIfNeeded(
        primaryPreset: String,
        validCustomIds: Set<String>?
    ): Boolean {
        val rawFallbacks = this[Keys.FALLBACK_FONT_PRESETS]
        if (rawFallbacks.isNullOrBlank()) return false
        val cleaned = filterFallbackFontPresetSequence(
            presets = rawFallbacks.splitToSequence(","),
            primaryPreset = primaryPreset,
            validCustomIds = validCustomIds
        ).joinToString(",")
        if (cleaned == rawFallbacks) return false
        this[Keys.FALLBACK_FONT_PRESETS] = cleaned
        return true
    }

    suspend fun updateFontPreset(preset: String) {
        val trimmed = preset.trim()
        if (trimmed.isEmpty()) return
        context.readingDataStore.edit { preferences ->
            var changed = false
            if (preferences[Keys.FONT_PRESET] != trimmed) {
                preferences[Keys.FONT_PRESET] = trimmed
                changed = true
            }
            if (preferences.cleanupFallbackFontPresetsIfNeeded(trimmed, validCustomIds = null)) {
                changed = true
            }
            if (!changed) return@edit
        }
    }

    suspend fun updateFallbackFontPresets(presets: List<String>) {
        context.readingDataStore.edit { preferences ->
            val primary = preferences[Keys.FONT_PRESET] ?: ReadingSettings.DEFAULT.fontPreset
            val serialized = serializeFallbackFontPresets(presets, primary)
            if (preferences[Keys.FALLBACK_FONT_PRESETS] == serialized) return@edit
            preferences[Keys.FALLBACK_FONT_PRESETS] = serialized
        }
    }

    suspend fun updateCustomFonts(
        fonts: List<CustomFontItem>,
        fontPreset: String? = null
    ) {
        val serialized = serializeCustomFonts(fonts)
        val trimmedPreset = fontPreset?.trim()?.takeIf { it.isNotEmpty() }
        val validCustomIds = fonts.mapTo(HashSet()) { it.id }
        context.readingDataStore.edit { preferences ->
            val existingRaw = preferences[Keys.CUSTOM_FONTS_SERIALIZED]
            if (parseCustomFontsResult(existingRaw) is CustomFontsParseResult.Corrupted) {
                throw IllegalStateException("Refusing to overwrite corrupted custom fonts preferences")
            }
            var changed = false
            if (existingRaw != serialized) {
                preferences[Keys.CUSTOM_FONTS_SERIALIZED] = serialized
                changed = true
            }
            val effectivePrimary = trimmedPreset ?: preferences[Keys.FONT_PRESET] ?: ReadingSettings.DEFAULT.fontPreset
            if (trimmedPreset != null && preferences[Keys.FONT_PRESET] != trimmedPreset) {
                preferences[Keys.FONT_PRESET] = trimmedPreset
                changed = true
            }
            if (preferences.cleanupFallbackFontPresetsIfNeeded(effectivePrimary, validCustomIds)) {
                changed = true
            }
            if (!changed) return@edit
        }
    }

    suspend fun updateCustomFontSpecimenText(text: String) =
        updateKey(Keys.CUSTOM_FONT_SPECIMEN_TEXT, text)

    suspend fun updateTypographySliderSettings(
        fontSizeSp: Float,
        fontWeight: Int,
        lineHeightMultiplier: Float,
        paragraphSpacingDp: Float,
        letterSpacingSp: Float,
        wordSpacingSp: Float,
        indentChars: Float
    ) {
        val clampedFontSize = fontSizeSp.coerceIn(ReadingSettings.MIN_FONT_SIZE_SP, ReadingSettings.MAX_FONT_SIZE_SP)
        val clampedFontWeight = fontWeight.coerceIn(ReadingSettings.MIN_FONT_WEIGHT, ReadingSettings.MAX_FONT_WEIGHT)
        val clampedLineHeight = lineHeightMultiplier.coerceIn(ReadingSettings.MIN_LINE_HEIGHT_MULTIPLIER, ReadingSettings.MAX_LINE_HEIGHT_MULTIPLIER)
        val clampedParagraphSpacing = paragraphSpacingDp.coerceIn(ReadingSettings.MIN_PARAGRAPH_SPACING_DP, ReadingSettings.MAX_PARAGRAPH_SPACING_DP)
        val clampedLetterSpacing = letterSpacingSp.coerceIn(ReadingSettings.MIN_LETTER_SPACING_SP, ReadingSettings.MAX_LETTER_SPACING_SP)
        val clampedWordSpacing = wordSpacingSp.coerceIn(ReadingSettings.MIN_WORD_SPACING_SP, ReadingSettings.MAX_WORD_SPACING_SP)
        val clampedIndentChars = indentChars.coerceIn(ReadingSettings.MIN_INDENT_CHARS, ReadingSettings.MAX_INDENT_CHARS)

        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.FONT_SIZE] == clampedFontSize &&
                preferences[Keys.FONT_WEIGHT] == clampedFontWeight &&
                preferences[Keys.LINE_HEIGHT_MULTIPLIER] == clampedLineHeight &&
                preferences[Keys.PARAGRAPH_SPACING] == clampedParagraphSpacing &&
                preferences[Keys.LETTER_SPACING] == clampedLetterSpacing &&
                preferences[Keys.WORD_SPACING] == clampedWordSpacing &&
                preferences[Keys.INDENT_CHARS] == clampedIndentChars
            ) return@edit

            preferences[Keys.FONT_SIZE] = clampedFontSize
            preferences[Keys.FONT_WEIGHT] = clampedFontWeight
            preferences[Keys.LINE_HEIGHT_MULTIPLIER] = clampedLineHeight
            preferences[Keys.PARAGRAPH_SPACING] = clampedParagraphSpacing
            preferences[Keys.LETTER_SPACING] = clampedLetterSpacing
            preferences[Keys.WORD_SPACING] = clampedWordSpacing
            preferences[Keys.INDENT_CHARS] = clampedIndentChars
        }
    }

    suspend fun updateControlsSliderSettings(
        sensitivity: DampedPullSensitivity,
        scrollStepFraction: Float,
        autoTurnInterval: Int
    ) {
        val clampedFraction = scrollStepFraction.coerceIn(
            ReadingSettings.MIN_SCROLL_STEP_FRACTION,
            ReadingSettings.MAX_SCROLL_STEP_FRACTION
        )
        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.DAMPED_PULL_SENSITIVITY] == sensitivity.name &&
                preferences[Keys.SCROLL_STEP_FRACTION] == clampedFraction &&
                preferences[Keys.AUTO_TURN_INTERVAL_SECONDS] == autoTurnInterval
            ) return@edit
            preferences[Keys.DAMPED_PULL_SENSITIVITY] = sensitivity.name
            preferences[Keys.SCROLL_STEP_FRACTION] = clampedFraction
            preferences[Keys.AUTO_TURN_INTERVAL_SECONDS] = autoTurnInterval
        }
    }

    suspend fun updateStatusBarSliderSettings(
        fontSizeSp: Float,
        standardPageCharCount: Int
    ) {
        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.STATUS_BAR_FONT_SIZE] == fontSizeSp &&
                preferences[Keys.STANDARD_PAGE_CHAR_COUNT] == standardPageCharCount
            ) return@edit
            preferences[Keys.STATUS_BAR_FONT_SIZE] = fontSizeSp
            preferences[Keys.STANDARD_PAGE_CHAR_COUNT] = standardPageCharCount
        }
    }

    suspend fun updatePullToSwitchBook(enabled: Boolean) = updateKey(Keys.PULL_TO_SWITCH_BOOK, enabled)

    suspend fun updateCustomCssTimestamp(timestamp: Long) = updateKey(Keys.CUSTOM_CSS_TIMESTAMP, timestamp)

    suspend fun updateOverrideBookLayout(enabled: Boolean) =
        updateKey(Keys.OVERRIDE_BOOK_LAYOUT, enabled)

    suspend fun updateTextAlign(align: TextAlignMode) = updateKey(Keys.TEXT_ALIGN, align.name)

    suspend fun updateHyphenationEnabled(enabled: Boolean) =
        updateKey(Keys.IS_HYPHENATION_ENABLED, enabled)

    suspend fun updateAutoSpaceCjkLatin(enabled: Boolean) =
        updateKey(Keys.AUTO_SPACE_CJK_LATIN, enabled)

    suspend fun updatePunctuationTrim(mode: PunctuationTrimMode) =
        updateKey(Keys.PUNCTUATION_TRIM, mode.name)

    suspend fun updateStripLeadingParagraphSpaces(enabled: Boolean) =
        updateKey(Keys.STRIP_LEADING_PARAGRAPH_SPACES, enabled)

    suspend fun updateChineseConversion(mode: ChineseConversionMode) =
        updateKey(Keys.CHINESE_CONVERSION, mode.name)

    suspend fun updateCollapseBlankLines(enabled: Boolean) =
        updateKey(Keys.COLLAPSE_BLANK_LINES, enabled)

    suspend fun updateDisabledCssFilters(filters: Set<BookCssStyleFilter>) =
        updateKey(Keys.DISABLED_CSS_FILTERS, filters.map { it.name }.toSet())

    suspend fun resetTypographySettings() {
        val default = ReadingSettings.DEFAULT
        val defaultFilters = default.disabledCssFilters.map { it.name }.toSet()
        context.readingDataStore.edit { preferences ->
            preferences[Keys.OVERRIDE_BOOK_FONT] = default.overrideBookFont
            preferences[Keys.FONT_PRESET] = default.fontPreset
            preferences[Keys.FALLBACK_FONT_PRESETS] = ""
            preferences[Keys.FONT_SIZE] = default.fontSizeSp
            preferences[Keys.FONT_WEIGHT] = default.fontWeight
            preferences[Keys.OVERRIDE_BOOK_LAYOUT] = default.overrideBookLayout
            preferences[Keys.LINE_HEIGHT_MULTIPLIER] = default.lineHeightMultiplier
            preferences[Keys.PARAGRAPH_SPACING] = default.paragraphSpacingDp
            preferences[Keys.LETTER_SPACING] = default.letterSpacingSp
            preferences[Keys.WORD_SPACING] = default.wordSpacingSp
            preferences[Keys.INDENT_CHARS] = default.indentChars
            preferences[Keys.TEXT_ALIGN] = default.textAlign.name
            preferences[Keys.IS_HYPHENATION_ENABLED] = default.isHyphenationEnabled
            preferences[Keys.AUTO_SPACE_CJK_LATIN] = default.autoSpaceCjkLatin
            preferences[Keys.PUNCTUATION_TRIM] = default.punctuationTrim.name
            preferences[Keys.STRIP_LEADING_PARAGRAPH_SPACES] = default.stripLeadingParagraphSpaces
            preferences[Keys.CHINESE_CONVERSION] = default.chineseConversion.name
            preferences[Keys.COLLAPSE_BLANK_LINES] = default.collapseBlankLines
            preferences[Keys.DISABLED_CSS_FILTERS] = defaultFilters
        }
    }

    suspend fun updateStatusBarSlot(slot: StatusBarSlot, components: List<StatusBarComponent>) {
        val key = when (slot) {
            StatusBarSlot.HeaderLeft -> Keys.HEADER_LEFT_COMPONENTS
            StatusBarSlot.HeaderCenter -> Keys.HEADER_CENTER_COMPONENTS
            StatusBarSlot.HeaderRight -> Keys.HEADER_RIGHT_COMPONENTS
            StatusBarSlot.FooterLeft -> Keys.FOOTER_LEFT_COMPONENTS
            StatusBarSlot.FooterCenter -> Keys.FOOTER_CENTER_COMPONENTS
            StatusBarSlot.FooterRight -> Keys.FOOTER_RIGHT_COMPONENTS
        }
        updateKey(key, serializeStatusBarComponents(components))
    }

    private fun MutablePreferences.writeStatusBarSlotsIfChanged(
        headerLeft: List<StatusBarComponent>,
        headerCenter: List<StatusBarComponent>,
        headerRight: List<StatusBarComponent>,
        footerLeft: List<StatusBarComponent>,
        footerCenter: List<StatusBarComponent>,
        footerRight: List<StatusBarComponent>
    ): Boolean {
        val hl = serializeStatusBarComponents(headerLeft)
        val hc = serializeStatusBarComponents(headerCenter)
        val hr = serializeStatusBarComponents(headerRight)
        val fl = serializeStatusBarComponents(footerLeft)
        val fc = serializeStatusBarComponents(footerCenter)
        val fr = serializeStatusBarComponents(footerRight)
        if (this[Keys.HEADER_LEFT_COMPONENTS] == hl &&
            this[Keys.HEADER_CENTER_COMPONENTS] == hc &&
            this[Keys.HEADER_RIGHT_COMPONENTS] == hr &&
            this[Keys.FOOTER_LEFT_COMPONENTS] == fl &&
            this[Keys.FOOTER_CENTER_COMPONENTS] == fc &&
            this[Keys.FOOTER_RIGHT_COMPONENTS] == fr
        ) {
            return false
        }
        this[Keys.HEADER_LEFT_COMPONENTS] = hl
        this[Keys.HEADER_CENTER_COMPONENTS] = hc
        this[Keys.HEADER_RIGHT_COMPONENTS] = hr
        this[Keys.FOOTER_LEFT_COMPONENTS] = fl
        this[Keys.FOOTER_CENTER_COMPONENTS] = fc
        this[Keys.FOOTER_RIGHT_COMPONENTS] = fr
        return true
    }

    suspend fun applyStatusBarPreset(preset: StatusBarLayoutPreset) {
        context.readingDataStore.edit { preferences ->
            preferences.writeStatusBarSlotsIfChanged(
                headerLeft = preset.headerLeft,
                headerCenter = preset.headerCenter,
                headerRight = preset.headerRight,
                footerLeft = preset.footerLeft,
                footerCenter = preset.footerCenter,
                footerRight = preset.footerRight
            )
        }
    }

    suspend fun updateBatteryVariant(variant: BatteryVariant) =
        updateKey(Keys.BATTERY_VARIANT, variant.name)

    suspend fun updateChapterPagesVariant(variant: ChapterPagesVariant) =
        updateKey(Keys.CHAPTER_PAGES_VARIANT, variant.name)

    suspend fun updateProgressVariant(variant: ProgressVariant) =
        updateKey(Keys.PROGRESS_VARIANT, variant.name)

    suspend fun updateTimeRemainingVariant(variant: TimeRemainingVariant) =
        updateKey(Keys.TIME_REMAINING_VARIANT, variant.name)

    suspend fun updateReadingTimerVariant(variant: ReadingTimerVariant) =
        updateKey(Keys.READING_TIMER_VARIANT, variant.name)

    suspend fun updateStatusBarFollowBookFont(follow: Boolean) =
        updateKey(Keys.STATUS_BAR_FOLLOW_BOOK_FONT, follow)

    suspend fun updateStatusBarDimmed(dimmed: Boolean) =
        updateKey(Keys.STATUS_BAR_DIMMED, dimmed)

    suspend fun updateSideEdgeSlots(
        left: List<SideEdgeComponent>,
        right: List<SideEdgeComponent>
    ) {
        val (normalizedLeft, normalizedRight) = ReadingSettings.normalizeSideEdgeSlots(left, right)
        val serializedLeft = serializeSideEdgeComponents(normalizedLeft)
        val serializedRight = serializeSideEdgeComponents(normalizedRight)
        context.readingDataStore.edit { preferences ->
            if (preferences[Keys.LEFT_EDGE_COMPONENTS] == serializedLeft &&
                preferences[Keys.RIGHT_EDGE_COMPONENTS] == serializedRight
            ) {
                return@edit
            }
            preferences[Keys.LEFT_EDGE_COMPONENTS] = serializedLeft
            preferences[Keys.RIGHT_EDGE_COMPONENTS] = serializedRight
        }
    }

    suspend fun updateJumpTrailDisplayMode(mode: JumpTrailDisplayMode) =
        updateKey(Keys.JUMP_TRAIL_DISPLAY_MODE, mode.name)

    suspend fun updateChapterEdgeRailMode(mode: ChapterEdgeRailMode) =
        updateKey(Keys.CHAPTER_EDGE_RAIL_MODE, mode.name)

    suspend fun resetStatusBarSettings() {
        context.readingDataStore.edit { preferences ->
            val default = ReadingSettings.DEFAULT
            val slotsChanged = preferences.writeStatusBarSlotsIfChanged(
                headerLeft = default.headerLeftComponents,
                headerCenter = default.headerCenterComponents,
                headerRight = default.headerRightComponents,
                footerLeft = default.footerLeftComponents,
                footerCenter = default.footerCenterComponents,
                footerRight = default.footerRightComponents
            )
            if (!slotsChanged && preferences.matchesDefaultStatusBarOptions(default)) return@edit

            preferences[Keys.STATUS_BAR_FONT_SIZE] = default.statusBarFontSizeSp
            preferences[Keys.STATUS_BAR_FOLLOW_BOOK_FONT] = default.statusBarFollowBookFont
            preferences[Keys.STATUS_BAR_DIMMED] = default.statusBarDimmed
            preferences[Keys.BATTERY_VARIANT] = default.batteryVariant.name
            preferences[Keys.CHAPTER_PAGES_VARIANT] = default.chapterPagesVariant.name
            preferences[Keys.PROGRESS_VARIANT] = default.progressVariant.name
            preferences[Keys.TIME_REMAINING_VARIANT] = default.timeRemainingVariant.name
            preferences[Keys.READING_TIMER_VARIANT] = default.readingTimerVariant.name
            preferences[Keys.STANDARD_PAGE_CHAR_COUNT] = default.standardPageCharCount
            preferences[Keys.LEFT_EDGE_COMPONENTS] = serializeSideEdgeComponents(default.leftEdgeComponents)
            preferences[Keys.RIGHT_EDGE_COMPONENTS] = serializeSideEdgeComponents(default.rightEdgeComponents)
            preferences[Keys.JUMP_TRAIL_DISPLAY_MODE] = default.jumpTrailDisplayMode.name
            preferences[Keys.CHAPTER_EDGE_RAIL_MODE] = default.chapterEdgeRailMode.name
        }
    }

    private fun Preferences.matchesDefaultStatusBarOptions(default: ReadingSettings): Boolean {
        val styleMatches = this[Keys.STATUS_BAR_FONT_SIZE] == default.statusBarFontSizeSp &&
            this[Keys.STATUS_BAR_FOLLOW_BOOK_FONT] == default.statusBarFollowBookFont &&
            this[Keys.STATUS_BAR_DIMMED] == default.statusBarDimmed
        val primaryVariantsMatch = this[Keys.BATTERY_VARIANT] == default.batteryVariant.name &&
            this[Keys.CHAPTER_PAGES_VARIANT] == default.chapterPagesVariant.name &&
            this[Keys.PROGRESS_VARIANT] == default.progressVariant.name
        val extraVariantsMatch = this[Keys.TIME_REMAINING_VARIANT] == default.timeRemainingVariant.name &&
            this[Keys.READING_TIMER_VARIANT] == default.readingTimerVariant.name &&
            this[Keys.STANDARD_PAGE_CHAR_COUNT] == default.standardPageCharCount
        val sideEdgeMatches = this[Keys.LEFT_EDGE_COMPONENTS] == serializeSideEdgeComponents(default.leftEdgeComponents) &&
            this[Keys.RIGHT_EDGE_COMPONENTS] == serializeSideEdgeComponents(default.rightEdgeComponents) &&
            this[Keys.JUMP_TRAIL_DISPLAY_MODE] == default.jumpTrailDisplayMode.name &&
            this[Keys.CHAPTER_EDGE_RAIL_MODE] == default.chapterEdgeRailMode.name
        return styleMatches && primaryVariantsMatch && extraVariantsMatch && sideEdgeMatches
    }

    suspend fun updateSelectedThemeId(themeId: String) {
        val trimmed = themeId.trim()
        if (trimmed.isEmpty()) return
        updateKey(Keys.SELECTED_THEME_ID, trimmed)
    }

    suspend fun addCustomTheme(theme: ReaderThemeItem) {
        context.readingDataStore.edit { preferences ->
            val existing = parseCustomThemes(preferences[Keys.CUSTOM_THEMES_SERIALIZED])
            val updated = listOf(theme) + existing.filterNot { it.id == theme.id }
            val serialized = serializeCustomThemes(updated)
            if (preferences[Keys.CUSTOM_THEMES_SERIALIZED] != serialized) {
                preferences[Keys.CUSTOM_THEMES_SERIALIZED] = serialized
            }
            if (preferences[Keys.SELECTED_THEME_ID] != theme.id) {
                preferences[Keys.SELECTED_THEME_ID] = theme.id
            }
        }
    }

    suspend fun renameCustomTheme(themeId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        context.readingDataStore.edit { preferences ->
            val existing = parseCustomThemes(preferences[Keys.CUSTOM_THEMES_SERIALIZED])
            val target = existing.firstOrNull { it.id == themeId } ?: return@edit
            if (target.name == trimmed) return@edit
            val updated = existing.map {
                if (it.id == themeId) it.copy(name = trimmed) else it
            }
            preferences[Keys.CUSTOM_THEMES_SERIALIZED] = serializeCustomThemes(updated)
        }
    }

    suspend fun deleteCustomTheme(themeId: String, fallbackThemeId: String) {
        val trimmedFallback = fallbackThemeId.trim().takeIf { it.isNotEmpty() }
            ?: ReadingSettings.DEFAULT_THEME_ID
        context.readingDataStore.edit { preferences ->
            val existing = parseCustomThemes(preferences[Keys.CUSTOM_THEMES_SERIALIZED])
            val updated = existing.filterNot { it.id == themeId }
            val serialized = serializeCustomThemes(updated)
            if (preferences[Keys.CUSTOM_THEMES_SERIALIZED] != serialized) {
                preferences[Keys.CUSTOM_THEMES_SERIALIZED] = serialized
            }
            if (preferences[Keys.SELECTED_THEME_ID] == themeId) {
                preferences[Keys.SELECTED_THEME_ID] = trimmedFallback
            }
        }
    }

    suspend fun updateThemeColors(
        themeId: String,
        lightBg: String,
        lightText: String,
        darkBg: String,
        darkText: String
    ) {
        context.readingDataStore.edit { preferences ->
            val existing = parseCustomThemes(preferences[Keys.CUSTOM_THEMES_SERIALIZED])
            val target = existing.firstOrNull { it.id == themeId } ?: return@edit
            if (target.lightBgHex == lightBg && target.lightTextHex == lightText &&
                target.darkBgHex == darkBg && target.darkTextHex == darkText
            ) return@edit

            val updated = existing.map {
                if (it.id == themeId) {
                    it.copy(
                        lightBgHex = lightBg,
                        lightTextHex = lightText,
                        darkBgHex = darkBg,
                        darkTextHex = darkText
                    )
                } else it
            }
            preferences[Keys.CUSTOM_THEMES_SERIALIZED] = serializeCustomThemes(updated)
        }
    }

    suspend fun updateThemeMode(mode: DarkModePreference) = updateKey(Keys.THEME_MODE, mode.name)

    suspend fun updateDarkImageMode(mode: DarkImageMode) = updateKey(Keys.DARK_IMAGE_MODE, mode.name)

    suspend fun updateEyeCareWarmth(warmth: Float) = updateKey(
        Keys.EYE_CARE_WARMTH,
        warmth.coerceIn(ReadingSettings.MIN_EYE_CARE_WARMTH, ReadingSettings.MAX_EYE_CARE_WARMTH)
    )

    suspend fun updatePageMargins(
        top: Float,
        bottom: Float,
        left: Float,
        right: Float,
        isVertical: Boolean = false
    ) {
        val entries = listOf(
            Pair(if (isVertical) Keys.VERTICAL_PADDING_TOP else Keys.PADDING_TOP, top),
            Pair(if (isVertical) Keys.VERTICAL_PADDING_BOTTOM else Keys.PADDING_BOTTOM, bottom),
            Pair(if (isVertical) Keys.VERTICAL_PADDING_LEFT else Keys.PADDING_LEFT, left),
            Pair(if (isVertical) Keys.VERTICAL_PADDING_RIGHT else Keys.PADDING_RIGHT, right)
        )
        context.readingDataStore.edit { preferences ->
            if (entries.all { (key, value) -> preferences[key] == value }) return@edit
            entries.forEach { (key, value) -> preferences[key] = value }
        }
    }

    suspend fun updateAllPageMargins(
        top: Float,
        bottom: Float,
        left: Float,
        right: Float,
        verticalTop: Float,
        verticalBottom: Float,
        verticalLeft: Float,
        verticalRight: Float
    ) {
        val entries = listOf(
            Pair(Keys.PADDING_TOP, top),
            Pair(Keys.PADDING_BOTTOM, bottom),
            Pair(Keys.PADDING_LEFT, left),
            Pair(Keys.PADDING_RIGHT, right),
            Pair(Keys.VERTICAL_PADDING_TOP, verticalTop),
            Pair(Keys.VERTICAL_PADDING_BOTTOM, verticalBottom),
            Pair(Keys.VERTICAL_PADDING_LEFT, verticalLeft),
            Pair(Keys.VERTICAL_PADDING_RIGHT, verticalRight)
        )
        context.readingDataStore.edit { preferences ->
            if (entries.all { (key, value) -> preferences[key] == value }) return@edit
            entries.forEach { (key, value) -> preferences[key] = value }
        }
    }

    suspend fun updateTtsSpeechRate(rate: Float) = updateKey(
        Keys.TTS_SPEECH_RATE,
        rate.coerceIn(ReadingSettings.MIN_TTS_SPEECH_RATE, ReadingSettings.MAX_TTS_SPEECH_RATE)
    )

    suspend fun updateTtsPitch(pitch: Float) = updateKey(
        Keys.TTS_PITCH,
        pitch.coerceIn(ReadingSettings.MIN_TTS_PITCH, ReadingSettings.MAX_TTS_PITCH)
    )

    suspend fun updateTtsEngineId(engineId: String) = updateKey(Keys.TTS_ENGINE_ID, engineId)

    suspend fun updateTtsVoiceId(voiceId: String) = updateKey(Keys.TTS_VOICE_ID, voiceId)

    suspend fun updateTtsAutoFollow(autoFollow: Boolean) = updateKey(Keys.TTS_AUTO_FOLLOW, autoFollow)

    suspend fun resetToDefaults() {
        context.readingDataStore.edit { it.clear() }
        saveStartupMirrorSync(context, ReadingSettings.DEFAULT)
    }

    companion object {
        private const val TAG = "ReadingSettingsStore"
        private const val SYNC_PREFS_NAME = "reading_settings_sync"
        private const val KEY_SETTINGS_JSON = "settings_json"

        fun preloadSyncMirror(context: Context) {
            context.applicationContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
        }

        fun getInitialSettingsSync(context: Context): ReadingSettings =
            readStartupMirrorOrNull(context) ?: ReadingSettings.DEFAULT

        private fun readStartupMirrorOrNull(context: Context): ReadingSettings? {
            val raw = context.applicationContext
                .getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SETTINGS_JSON, null)
                ?.takeIf { it.isNotBlank() }
                ?: return null
            return runCatching { ReaderJson.decodeFromString<ReadingSettings>(raw) }
                .onFailure { Log.w(TAG, "Failed to deserialize reading cold-boot mirror", it) }
                .getOrNull()
        }

        private fun saveStartupMirrorSync(context: Context, settings: ReadingSettings) {
            val serialized = runCatching { ReaderJson.encodeToString(settings) }
                .onFailure { Log.w(TAG, "Failed to serialize reading cold-boot mirror", it) }
                .getOrNull()
                ?: return
            val committed = context.applicationContext
                .getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SETTINGS_JSON, serialized)
                .commit()
            if (!committed) {
                Log.w(TAG, "Failed to commit reading cold-boot mirror synchronously")
            }
        }
    }
}
