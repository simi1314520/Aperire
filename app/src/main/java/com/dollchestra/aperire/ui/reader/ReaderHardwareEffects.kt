package com.dollchestra.aperire.ui.reader

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dollchestra.aperire.domain.reader.ReadingSettings
import com.dollchestra.aperire.domain.reader.ScreenOrientation
import com.dollchestra.aperire.ui.navigation.findActivity
import com.dollchestra.aperire.ui.reader.engine.ReaderWebView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val MILLIS_PER_SECOND = 1000L
private const val SYSTEM_BRIGHTNESS_MAX = 255f

fun interface VolumeKeyDispatcher {
    fun setListener(listener: ((keyCode: Int, isDown: Boolean) -> Boolean)?)
}

val LocalVolumeKeyDispatcher = staticCompositionLocalOf<VolumeKeyDispatcher?> { null }

class VolumeKeyManager : VolumeKeyDispatcher {
    private var listener: ((keyCode: Int, isDown: Boolean) -> Boolean)? = null

    override fun setListener(listener: ((keyCode: Int, isDown: Boolean) -> Boolean)?) {
        this.listener = listener
    }

    fun handleKeyEvent(keyCode: Int, isDown: Boolean): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return listener?.invoke(keyCode, isDown) == true
        }
        return false
    }
}

@Composable
fun ReaderVolumeKeyEffect(
    enabled: Boolean,
    reverse: Boolean,
    volumeDispatcher: VolumeKeyDispatcher? = LocalVolumeKeyDispatcher.current,
    onTurnPage: (forward: Boolean) -> Unit
) {
    val currentOnTurnPage by rememberUpdatedState(onTurnPage)
    DisposableEffect(volumeDispatcher, enabled, reverse) {
        if (enabled && volumeDispatcher != null) {
            volumeDispatcher.setListener { keyCode, isDown ->
                if (!isDown) return@setListener true
                when (keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        currentOnTurnPage(reverse)
                        true
                    }
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        currentOnTurnPage(!reverse)
                        true
                    }
                    else -> false
                }
            }
        }
        onDispose {
            volumeDispatcher?.setListener(null)
        }
    }
}

@Composable
fun ReaderAutoTurnEffect(
    enabled: Boolean,
    intervalSeconds: Int,
    paused: Boolean,
    onTurnPage: () -> Unit
) {
    val currentOnTurnPage by rememberUpdatedState(onTurnPage)
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(lifecycleOwner, enabled, intervalSeconds, paused) {
        if (!enabled || paused) return@LaunchedEffect
        val intervalMs = intervalSeconds.coerceIn(
            ReadingSettings.MIN_AUTO_TURN_INTERVAL_SECONDS,
            ReadingSettings.MAX_AUTO_TURN_INTERVAL_SECONDS
        ) * MILLIS_PER_SECOND
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                delay(intervalMs)
                currentOnTurnPage()
            }
        }
    }
}

fun readSystemBrightnessFraction(context: Context): Float? {
    val raw = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull() ?: return null
    if (raw < 0) return null
    return (raw / SYSTEM_BRIGHTNESS_MAX).coerceIn(
        ReadingSettings.MIN_CUSTOM_BRIGHTNESS,
        ReadingSettings.MAX_CUSTOM_BRIGHTNESS
    )
}

@Composable
fun ReaderBrightnessEffect(
    followSystem: Boolean,
    brightness: Float
) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }

    DisposableEffect(window) {
        val originalBrightness = window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        onDispose {
            val targetWindow = window ?: return@onDispose
            val params = targetWindow.attributes
            if (params.screenBrightness != originalBrightness) {
                params.screenBrightness = originalBrightness
                targetWindow.attributes = params
            }
        }
    }

    DisposableEffect(window, followSystem, brightness) {
        val targetWindow = window
        if (targetWindow != null) {
            val targetBrightness = if (followSystem) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                brightness.coerceIn(
                    ReadingSettings.MIN_CUSTOM_BRIGHTNESS,
                    ReadingSettings.MAX_CUSTOM_BRIGHTNESS
                )
            }
            val params = targetWindow.attributes
            if (params.screenBrightness != targetBrightness) {
                params.screenBrightness = targetBrightness
                targetWindow.attributes = params
            }
        }
        onDispose {}
    }
}

@Composable
fun ReaderScreenOrientationEffect(orientation: ScreenOrientation) {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }

    DisposableEffect(activity) {
        onDispose {
            // 配置变更触发 Activity 重建时不重置方向，避免锁定状态反复横跳
            if (activity != null && !activity.isChangingConfigurations) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    DisposableEffect(activity, orientation) {
        if (activity != null) {
            val targetOrientation = when (orientation) {
                ScreenOrientation.System -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ScreenOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                ScreenOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            if (activity.requestedOrientation != targetOrientation) {
                activity.requestedOrientation = targetOrientation
            }
        }
        onDispose {}
    }
}

@Composable
fun ReaderKeepScreenOnEffect(keepScreenOn: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose {
            view.keepScreenOn = false
        }
    }
}

enum class ReaderFrameRateMode {
    Low,
    Normal,
    High,
    Default,
}

/**
 * 基于 Android 15+ (API 35) ARR 无闪烁帧率投票，引导 LTPO / 高刷屏在静态翻页阅读时回落低刷，
 * 仅在翻页动画与交互期请求高刷；低版本不主动切换显示模式，避免 OEM 屏切模黑闪。
 */
@Composable
fun ReaderFrameRateEffect(mode: ReaderFrameRateMode) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
    val view = LocalView.current
    DisposableEffect(view) {
        onDispose {
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
    }
    DisposableEffect(view, mode) {
        view.requestedFrameRate = when (mode) {
            ReaderFrameRateMode.Low -> View.REQUESTED_FRAME_RATE_CATEGORY_LOW
            ReaderFrameRateMode.Normal -> View.REQUESTED_FRAME_RATE_CATEGORY_NORMAL
            ReaderFrameRateMode.High -> View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            ReaderFrameRateMode.Default -> View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
        onDispose {}
    }
}

/**
 * 自动滚动高刷新率请求（双重保障）：
 * 1. ARR 投票必须落在真正逐帧重绘的 ReaderWebView 上（ViewGroup 的投票不会自动传播给子 View），
 *    并由 ReaderWebView.draw 每帧刷新 frameContentVelocity；
 * 2. Android 15+ 同步设置窗口 preferredRefreshRate 为当前分辨率可用的最高刷新率，
 *    兼容未实现 ARR 投票、只读取窗口刷新率偏好的 OEM（如 iQOO/OriginOS）。退出/暂停后恢复原值。
 */
@Composable
fun ReaderAutoScrollHighRefreshEffect(
    active: Boolean,
    webView: ReaderWebView?,
    contentVelocityPxPerSec: Float,
) {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }

    SideEffect {
        webView?.applyAutoScrollFrameRate(active, contentVelocityPxPerSec)
    }
    DisposableEffect(webView) {
        onDispose {
            webView?.applyAutoScrollFrameRate(false, 0f)
        }
    }

    DisposableEffect(activity, active) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return@DisposableEffect onDispose {}
        }
        val window = activity?.window
        if (window == null || !active) return@DisposableEffect onDispose {}

        val originalPreferredRefreshRate = window.attributes.preferredRefreshRate
        val targetRefreshRate = runCatching { resolveHighestSameResolutionRefreshRate(activity) }.getOrNull()
        if (targetRefreshRate == null || targetRefreshRate <= 0f) {
            return@DisposableEffect onDispose {}
        }
        val currentRefreshRate = runCatching { activity.display?.refreshRate ?: 0f }.getOrDefault(0f)
        if (targetRefreshRate <= currentRefreshRate + 0.5f) {
            return@DisposableEffect onDispose {}
        }
        val updatedParams = window.attributes
        if (updatedParams.preferredRefreshRate != targetRefreshRate) {
            updatedParams.preferredRefreshRate = targetRefreshRate
            window.attributes = updatedParams
        }
        onDispose {
            val restoredParams = window.attributes
            if (restoredParams.preferredRefreshRate != originalPreferredRefreshRate) {
                restoredParams.preferredRefreshRate = originalPreferredRefreshRate
                window.attributes = restoredParams
            }
        }
    }
}

private fun resolveHighestSameResolutionRefreshRate(activity: android.app.Activity): Float? {
    val display = activity.display ?: return null
    val currentMode = display.mode ?: return null
    val modes = display.supportedModes ?: return null
    var best = 0f
    for (mode in modes) {
        if (mode == null) continue
        if (
            mode.physicalWidth != currentMode.physicalWidth ||
            mode.physicalHeight != currentMode.physicalHeight
        ) {
            continue
        }
        val rate = mode.refreshRate
        if (rate.isFinite() && rate > best) {
            best = rate
        }
    }
    return best.takeIf { it > 0f }
}
