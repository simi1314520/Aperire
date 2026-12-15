import { Bridge } from './bridge';
import { readerStore } from './store';

/**
 * 自动滚动阅读：requestAnimationFrame 帧同步、绝对时间线推进。
 * 位置由锚点（时刻+偏移）按速度直接算出，不逐帧累加 dt，
 * 掉帧后下一帧自动补齐到正确位置，不会一顿一顿地追赶。
 * 章末发出 NEXT_CHAPTER，由宿主切到下一章；新章就绪（notifyChapterReady）后继续滚。
 * 手指触摸正文立即暂停并通知宿主关闭开关。
 *
 * 性能：scrollHeight / 行高 / scrollY 都不逐帧读——读 scrollHeight 会强制同步重排，
 * 是长章节下每帧掉帧的主因。max 与速度每秒最多刷新一次，外部跳转对齐每 300ms 查一次。
 */

let enabled = false;
let speedLinesPerMinute = 40;
let rafId = 0;
let awaitingChapter = false;
let chapterStartedAt = 0;
let touchListenerInstalled = false;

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

function setEnabled(next: boolean): void {
    enabled = next;
    // 自动滚动期间给页面加不透明背景（CSS .mr-auto-scrolling）：WebView 本身透明、
    // 靠原生层垫底，透明图层逐帧滚动时合成器容易残影叠字，不透明后走普通图块重绘。
    document.documentElement?.classList?.toggle('mr-auto-scrolling', next);
    Bridge.setAutoScrollProgressThrottle(next);
}

function onTouchStart(): void {
    if (!enabled) return;
    setEnabled(false);
    awaitingChapter = false;
    stopRaf();
    Bridge.onAutoScrollPaused();
}

function onResize(): void {
    metricsCachedAt = 0;
}

function ensureListeners(): void {
    if (touchListenerInstalled || typeof window === 'undefined') return;
    touchListenerInstalled = true;
    window.addEventListener('touchstart', onTouchStart, { passive: true });
    window.addEventListener('wheel', onTouchStart, { passive: true });
    window.addEventListener('resize', onResize, { passive: true });
}

function tick(timestamp: number): void {
    rafId = 0;
    if (!enabled || awaitingChapter) return;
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
            // 外部跳转/定位后重新对齐，避免把页面拽回去。
            reanchor(timestamp, actual);
        }
    }

    virtualOffset = Math.min(
        cachedMaxOffset,
        anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000
    );
    window.scrollTo(0, virtualOffset);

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
    if (rafId || awaitingChapter) return;
    const now = performance.now();
    refreshMetrics(now);
    reanchor(now, window.scrollY || 0);
    chapterStartedAt = now;
    lastAlignCheckAt = now;
    rafId = requestAnimationFrame(tick);
}

export function setAutoScroll(nextEnabled: boolean, nextSpeedLinesPerMinute: number): void {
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
        if (enabled && !rafId && !awaitingChapter) start();
        return;
    }
    setEnabled(nextEnabled);
    if (enabled) {
        start();
    } else {
        awaitingChapter = false;
        stopRaf();
    }
}

/** 新章挂载就绪后由 StageManager 调用：若正等着续滚，从章首继续。 */
export function notifyAutoScrollChapterReady(): void {
    if (!enabled) return;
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

export function isAutoScrollEnabled(): boolean {
    return enabled;
}
