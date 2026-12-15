package com.dollchestra.aperire.ui.reader.chrome

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dollchestra.aperire.R
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.ui.designsystem.icons.AperireIcons
import com.dollchestra.aperire.ui.designsystem.kit.AperireCompactFilterChip
import com.dollchestra.aperire.ui.designsystem.theme.AperireHaptics
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private val AUTO_TURN_PRESET_SECONDS = listOf(3, 5, 10, 15, 20)

// 自动滚动速度滑杆映射：慢速区行程更长便于微调，往右加速明显。
private fun autoScrollSliderToLinesPerMinute(slider: Float): Int {
    val min = ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE.toDouble()
    val max = ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE.toDouble()
    val t = slider.coerceIn(0f, 1f).toDouble().pow(1.6)
    return (min * (max / min).pow(t)).roundToInt().coerceIn(
        ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
        ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
    )
}

private fun autoScrollLinesPerMinuteToSlider(linesPerMinute: Int): Float {
    val min = ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE.toDouble()
    val max = ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE.toDouble()
    val clamped = linesPerMinute.coerceIn(
        ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
        ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
    ).toDouble()
    return (ln(clamped / min) / ln(max / min)).pow(1.0 / 1.6).toFloat().coerceIn(0f, 1f)
}

@Composable
fun ReaderAutoTurnPanel(
    enabled: Boolean,
    intervalSeconds: Int,
    onToggleEnabled: (Boolean) -> Unit,
    onCommitIntervalSeconds: (Int) -> Unit,
    autoScrollEnabled: Boolean = false,
    autoScrollSpeedLinesPerMinute: Int = ReadingSettings.DEFAULT_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
    onToggleAutoScrollEnabled: (Boolean) -> Unit = {},
    onCommitAutoScrollSpeedLinesPerMinute: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptics = AperireHaptics.current
    val clamped = intervalSeconds.coerceIn(
        ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS,
        ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS
    )
    var previewInterval by remember(clamped) { mutableIntStateOf(clamped) }

    val commitStep: (Int) -> Unit = { target ->
        val next = target.coerceIn(
            ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS,
            ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS
        )
        if (next != previewInterval || next != clamped) {
            haptics.tick()
            previewInterval = next
            onCommitIntervalSeconds(next)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ChromePanelHeader(
            title = stringResource(R.string.reader_action_auto_turn),
            icon = if (enabled) AperireIcons.Pause else AperireIcons.PlayArrow,
            badges = {
                ChromePanelBadge(
                    text = stringResource(R.string.reader_settings_auto_turn_interval_val, previewInterval),
                    numericAnchor = previewInterval.toDouble(),
                )
            },
            trailing = {
                ChromePrimaryToggleButton(
                    active = enabled,
                    activeIcon = AperireIcons.Pause,
                    inactiveIcon = AperireIcons.PlayArrow,
                    label = stringResource(
                        if (enabled) R.string.reader_auto_turn_stop else R.string.reader_auto_turn_start
                    ),
                    onClick = {
                        haptics.toggle(!enabled)
                        if (previewInterval != clamped) {
                            onCommitIntervalSeconds(previewInterval)
                        }
                        onToggleEnabled(!enabled)
                    }
                )
            }
        )

        ChromeStepperSliderRow(
            value = previewInterval.toFloat(),
            valueRange = ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS.toFloat()..ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS.toFloat(),
            valueMapper = { raw ->
                raw.roundToInt().coerceIn(
                    ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS,
                    ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS
                ).toFloat()
            },
            onValueChange = { mapped ->
                val next = mapped.roundToInt()
                if (next != previewInterval) {
                    haptics.tick()
                    previewInterval = next
                }
            },
            onValueChangeFinished = { onCommitIntervalSeconds(previewInterval) },
            onDecrease = { commitStep(previewInterval - 1) },
            onIncrease = { commitStep(previewInterval + 1) },
            canDecrease = previewInterval > ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS,
            canIncrease = previewInterval < ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS,
            decreaseContentDescription = stringResource(R.string.reader_auto_turn_decrease_interval),
            increaseContentDescription = stringResource(R.string.reader_auto_turn_increase_interval)
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            AUTO_TURN_PRESET_SECONDS.forEach { preset ->
                AperireCompactFilterChip(
                    label = stringResource(R.string.reader_settings_auto_turn_interval_val, preset),
                    selected = previewInterval == preset,
                    onClick = { commitStep(preset) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        val clampedSpeed = autoScrollSpeedLinesPerMinute.coerceIn(
            ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
            ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
        )
        var previewSpeedSlider by remember(clampedSpeed) {
            mutableFloatStateOf(autoScrollLinesPerMinuteToSlider(clampedSpeed))
        }
        val previewSpeed = autoScrollSliderToLinesPerMinute(previewSpeedSlider)

        ChromePanelHeader(
            title = stringResource(R.string.reader_action_auto_scroll),
            icon = if (autoScrollEnabled) AperireIcons.Pause else AperireIcons.PlayArrow,
            badges = {
                ChromePanelBadge(
                    text = stringResource(R.string.reader_auto_scroll_speed_val, previewSpeed),
                    numericAnchor = previewSpeed.toDouble(),
                )
            },
            trailing = {
                ChromePrimaryToggleButton(
                    active = autoScrollEnabled,
                    activeIcon = AperireIcons.Pause,
                    inactiveIcon = AperireIcons.PlayArrow,
                    label = stringResource(
                        if (autoScrollEnabled) R.string.reader_auto_turn_stop else R.string.reader_auto_turn_start
                    ),
                    onClick = {
                        haptics.toggle(!autoScrollEnabled)
                        if (previewSpeed != clampedSpeed) {
                            onCommitAutoScrollSpeedLinesPerMinute(previewSpeed)
                        }
                        onToggleAutoScrollEnabled(!autoScrollEnabled)
                    }
                )
            }
        )

        ChromeStepperSliderRow(
            value = previewSpeedSlider,
            valueRange = 0f..1f,
            onValueChange = { next ->
                if (autoScrollSliderToLinesPerMinute(next) != previewSpeed) {
                    haptics.tick()
                }
                previewSpeedSlider = next
            },
            onValueChangeFinished = { onCommitAutoScrollSpeedLinesPerMinute(previewSpeed) },
            onDecrease = {
                val next = (previewSpeed - 1).coerceAtLeast(
                    ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
                )
                previewSpeedSlider = autoScrollLinesPerMinuteToSlider(next)
                onCommitAutoScrollSpeedLinesPerMinute(next)
            },
            onIncrease = {
                val next = (previewSpeed + 1).coerceAtMost(
                    ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE
                )
                previewSpeedSlider = autoScrollLinesPerMinuteToSlider(next)
                onCommitAutoScrollSpeedLinesPerMinute(next)
            },
            canDecrease = previewSpeed > ReadingSettings.MIN_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
            canIncrease = previewSpeed < ReadingSettings.MAX_AUTO_SCROLL_SPEED_LINES_PER_MINUTE,
            decreaseContentDescription = stringResource(R.string.reader_auto_scroll_decrease_speed),
            increaseContentDescription = stringResource(R.string.reader_auto_scroll_increase_speed)
        )
    }
}
