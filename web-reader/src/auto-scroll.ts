import { Bridge } from './bridge';
import { readerStore } from './store';

/**
 * 自动滚动阅读：requestAnimationFrame 帧同步、绝对时间线推进、真实文档滚动。
 * 位置由锚点（时刻+偏移）按速度直接算出，不逐帧累加 dt，
 * 掉帧后下一帧自动补齐到正确位置，不会一顿一顿地追赶。
 * 章末发出 NEXT_CHAPTER，由宿主切到下一章；新章就绪（notifyChapterReady）后继续滚。
 *
 * 交互：自动阅读开启（armed）期间单击正文暂停、再单击恢复，宿主开关保持开启；
 * 手指按下先冻结滚动，拖动/滑动松手后保持暂停、停在用户位置，之后单击才恢复；
 * 暂停时长按正文呼出菜单（单击已被暂停/恢复占用）。
 *
 * 性能：scrollHeight / 行高不逐帧读——读 scrollHeight 会强制同步重排。
 * max 与速度每秒最多刷新一次，外部跳转对齐每 300ms 查一次。
 *
 * 渲染：不再接管/transform 页面，也不冻结真实滚动。残影的根因在宿主侧：
 * WebView 被 setBackgroundColor(TRANSPARENT) 置为透明合成，且外层常驻
 * Compose graphicsLayer，逐帧小步长滚动时合成器只叠加新图块、不清掉旧像素。
 * 宿主现已把阅读态 WebView 原生背景设为不透明纸色并去掉常驻离屏层，这里只做
 * 普通文档滚动，并把落点对齐到物理像素，避免连续亚像素位移造成文字重采样发虚。
 */

let enabled = false;
let paused = false;
let speedLinesPerMinute = 40;
let rafId = 0;
let awaitingChapter = false;
let chapterStartedAt = 0;
let touchListenerInstalled = false;

// 触摸跟踪：按下冻结，松手按单击/滑动判定
let touchStartX = 0;
let touchStartY = 0;
let touchStartAt = 0;
let touchMoved = false;
let touchActive = false;
let longPressTimer: ReturnType<typeof setTimeout> | null = null;
let longPressFired = false;

let hintEl: HTMLElement | null = null;

// 绝对时间线锚点：virtualOffset = anchorOffset + speedPx * (now - anchorTime)
let anchorTime = 0;
let anchorOffset = 0;
let virtualOffset = 0;

// 缓存的布局读数，避免逐帧强制重排
let cachedMaxOffset = 0;
let cachedSpeedPxPerSecond = 0;
let metricsCachedAt = 0;
let lastAlignCheckAt = 0;

const MIN_CHAPTER_RUNTIME_MS = 1500;
const METRICS_REFRESH_MS = 1000;
const ALIGN_CHECK_MS = 300;
const ALIGN_JUMP_THRESHOLD_PX = 48;
const TAP_MAX_DURATION_MS = 350;
const TAP_MAX_MOVE_PX = 15;
const LONG_PRESS_MENU_MS = 600;

function lineHeightPx(): number {
    const typography = readerStore.getState().typography;
    const px = typography.fontSizePx * typography.lineHeight;
    return Number.isFinite(px) && px > 0 ? px : 28;
}

function refreshMetrics(now: number): void {
    const doc = document.documentElement;
    const total = Math.max(doc?.scrollHeight || 0, document.body?.scrollHeight || 0);
    cachedMaxOffset = Math.max(0, total - window.innerHeight);
    cachedSpeedPxPerSecond = (speedLinesPerMinute * lineHeightPx()) / 60;
    metricsCachedAt = now;
}

function isScrollModeActive(): boolean {
    const layout = readerStore.getState().layout;
    return layout.mode === 'scroll' && layout.writingMode !== 'vertical-rl';
}

/** 把滚动落点对齐到物理像素，保留亚像素时间线精度同时避免文字每帧重采样。 */
function snapToDevicePixel(offset: number): number {
    const dpr = typeof window !== 'undefined' && Number.isFinite(window.devicePixelRatio) && window.devicePixelRatio > 0
        ? window.devicePixelRatio
        : 1;
    return Math.round(offset * dpr) / dpr;
}

function stopRaf(): void {
    if (rafId) {
        cancelAnimationFrame(rafId);
        rafId = 0;
    }
}

/** 以当前虚拟位置为新锚点（速度变化/外部跳转/新章时调用）。 */
function reanchor(now: number, offset: number): void {
    anchorTime = now;
    anchorOffset = offset;
    virtualOffset = offset;
}

function updateHint(): void {
    if (typeof document === 'undefined') return;
    if (!enabled || !paused) {
        hintEl?.remove();
        hintEl = null;
        return;
    }
    if (!hintEl) {
        hintEl = document.createElement('div');
        hintEl.textContent = '已暂停 · 点一下继续';
        hintEl.style.cssText = [
            'position:fixed',
            'left:50%',
            'bottom:168px',
            'transform:translateX(-50%)',
            'z-index:2147483647',
            'pointer-events:none',
            'padding:8px 16px',
            'border-radius:999px',
            'background:rgba(0,0,0,0.55)',
            'color:#fff',
            'font-size:14px',
            'line-height:1.4',
            'white-space:nowrap'
        ].join(';');
        document.body?.appendChild(hintEl);
    }
}

function setPaused(next: boolean): void {
    const changed = paused !== next;
    paused = next;
    updateHint();
    if (paused) {
        stopRaf();
    }
    if (changed && enabled) {
        // 暂停时宿主自动显示顶栏/底栏菜单，恢复时隐藏；单击正文仍可恢复。
        Bridge.onAutoScrollPauseState(paused);
    }
}

function setEnabled(next: boolean): void {
    enabled = next;
    if (!next) {
        paused = false;
        updateHint();
    }
    // 自动滚动期间让页面自身也保持不透明纸面，与宿主侧不透明 WebView 背景一致，
    // 让 Chromium 图块按不透明内容光栅化。
    document.documentElement?.classList?.toggle('mr-auto-scrolling', next);
    Bridge.setAutoScrollProgressThrottle(next);
}

function clearLongPress(): void {
    if (longPressTimer !== null) {
        clearTimeout(longPressTimer);
        longPressTimer = null;
    }
}

function onTouchStart(e: TouchEvent): void {
    if (!enabled || e.touches.length !== 1) return;
    const touch = e.touches[0];
    touchActive = true;
    touchMoved = false;
    longPressFired = false;
    touchStartX = touch.clientX;
    touchStartY = touch.clientY;
    touchStartAt = performance.now();
    // 按下先冻结自动滚动，手指拖动/滑动由 WebView 原生滚动接管。
    stopRaf();
    if (!paused) {
        const now = performance.now();
        virtualOffset = Math.min(
            cachedMaxOffset,
            anchorOffset + (cachedSpeedPxPerSecond * (now - anchorTime)) / 1000
        );
    }
    clearLongPress();
    if (paused) {
        longPressTimer = setTimeout(() => {
            longPressTimer = null;
            if (!touchActive || touchMoved || !enabled || !paused) return;
            longPressFired = true;
            Bridge.onTapCenter();
        }, LONG_PRESS_MENU_MS);
    }
}

function onTouchMove(e: TouchEvent): void {
    if (!enabled || !touchActive || e.touches.length !== 1) return;
    const touch = e.touches[0];
    if (
        Math.abs(touch.clientX - touchStartX) >= TAP_MAX_MOVE_PX ||
        Math.abs(touch.clientY - touchStartY) >= TAP_MAX_MOVE_PX
    ) {
        touchMoved = true;
        clearLongPress();
    }
}

function onTouchEnd(e: TouchEvent): void {
    if (!enabled || !touchActive) return;
    touchActive = false;
    clearLongPress();
    if (longPressFired) {
        // 已呼出菜单，保持暂停，松手不切换。
        longPressFired = false;
        return;
    }
    const duration = performance.now() - touchStartAt;
    const isTap = !touchMoved && duration < TAP_MAX_DURATION_MS && e.changedTouches.length === 1;
    if (isTap) {
        // 单击切换暂停/恢复；恢复时从当前停留位置继续。
        setPaused(!paused);
        if (!paused) start();
    } else {
        // 拖动/滑动/长按松手：保持暂停，停在用户位置，之后单击才恢复。
        setPaused(true);
    }
}

function onTouchCancel(): void {
    if (!enabled || !touchActive) return;
    touchActive = false;
    clearLongPress();
    setPaused(true);
}

function onWheel(): void {
    if (!enabled) return;
    setPaused(true);
}

function onResize(): void {
    metricsCachedAt = 0;
}

function ensureListeners(): void {
    if (touchListenerInstalled || typeof window === 'undefined') return;
    touchListenerInstalled = true;
    window.addEventListener('touchstart', onTouchStart, { passive: true });
    window.addEventListener('touchmove', onTouchMove, { passive: true });
    window.addEventListener('touchend', onTouchEnd, { passive: true });
    window.addEventListener('touchcancel', onTouchCancel, { passive: true });
    window.addEventListener('wheel', onWheel, { passive: true });
    window.addEventListener('resize', onResize, { passive: true });
}

function tick(timestamp: number): void {
    rafId = 0;
    if (!enabled || paused || touchActive || awaitingChapter) return;
    if (!isScrollModeActive()) {
        // 宿主切回分页模式时静默停下，开关状态由宿主决定。
        return;
    }
    if (timestamp - metricsCachedAt >= METRICS_REFRESH_MS) {
        // 刷新速度前先把锚点推进到当前时刻，避免字号变化引起位置跳变。
        const before = anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000;
        refreshMetrics(timestamp);
        reanchor(timestamp, Math.min(cachedMaxOffset, Math.max(0, before)));
    }

    if (timestamp - lastAlignCheckAt >= ALIGN_CHECK_MS) {
        lastAlignCheckAt = timestamp;
        const actual = window.scrollY || 0;
        const expected = anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000;
        if (Math.abs(actual - expected) > ALIGN_JUMP_THRESHOLD_PX) {
            // 外部跳转（目录/搜索/进度条）改了 scrollY：以宿主位置为准重新对齐。
            reanchor(timestamp, actual);
        }
    }

    virtualOffset = Math.min(
        cachedMaxOffset,
        anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000
    );
    window.scrollTo({ left: 0, top: snapToDevicePixel(virtualOffset), behavior: 'instant' });

    if (virtualOffset >= cachedMaxOffset - 0.5) {
        const runtime = performance.now() - chapterStartedAt;
        if (runtime >= MIN_CHAPTER_RUNTIME_MS) {
            awaitingChapter = true;
            stopRaf();
            Bridge.onNextChapter();
            return;
        }
    }
    rafId = requestAnimationFrame(tick);
}

function start(): void {
    ensureListeners();
    if (rafId || awaitingChapter || paused || touchActive) return;
    const now = performance.now();
    refreshMetrics(now);
    reanchor(now, window.scrollY || 0);
    chapterStartedAt = now;
    lastAlignCheckAt = now;
    rafId = requestAnimationFrame(tick);
}

export function setAutoScroll(nextEnabled: boolean, nextSpeedLinesPerMinute: number): void {
    ensureListeners();
    if (Number.isFinite(nextSpeedLinesPerMinute) && nextSpeedLinesPerMinute > 0) {
        const clamped = Math.min(300, Math.max(5, nextSpeedLinesPerMinute));
        if (clamped !== speedLinesPerMinute) {
            speedLinesPerMinute = clamped;
            if (enabled && rafId) {
                // 速度变化时以当前位置重新锚定，新速度立即生效且不跳位。
                const now = performance.now();
                const current = anchorOffset + (cachedSpeedPxPerSecond * (now - anchorTime)) / 1000;
                refreshMetrics(now);
                reanchor(now, Math.min(cachedMaxOffset, Math.max(0, current)));
            }
        }
    }
    if (nextEnabled === enabled) {
        if (enabled && !paused && !rafId && !awaitingChapter) start();
        return;
    }
    setEnabled(nextEnabled);
    if (enabled) {
        paused = false;
        updateHint();
        start();
    } else {
        awaitingChapter = false;
        stopRaf();
    }
}

/** 新章挂载就绪后由 StageManager 调用：若正等着续滚，从章首继续。 */
export function notifyAutoScrollChapterReady(): void {
    if (!enabled || paused) return;
    if (awaitingChapter) {
        awaitingChapter = false;
        const now = performance.now();
        refreshMetrics(now);
        reanchor(now, window.scrollY || 0);
        chapterStartedAt = now;
        lastAlignCheckAt = now;
        if (!rafId) rafId = requestAnimationFrame(tick);
    } else if (!rafId) {
        start();
    }
}

/** 自动阅读是否开启（包含暂停状态）；开启期间单击由自动滚动接管，不呼出菜单/翻页。 */
export function isAutoScrollEnabled(): boolean {
    return enabled;
}

export function isAutoScrollPaused(): boolean {
    return enabled && paused;
}
