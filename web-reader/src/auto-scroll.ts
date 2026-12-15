import { Bridge } from './bridge';
import { readerStore } from './store';

/**
 * 自动滚动阅读：requestAnimationFrame 帧同步、亚像素累积连续推进。
 * 章末发出 NEXT_CHAPTER，由宿主切到下一章；新章就绪（notifyChapterReady）后继续滚。
 * 手指触摸正文立即暂停并通知宿主关闭开关。
 */

let enabled = false;
let speedLinesPerMinute = 40;
let rafId = 0;
let lastTimestamp = 0;
let virtualOffset = 0;
let awaitingChapter = false;
let chapterStartedAt = 0;
let touchListenerInstalled = false;

const MIN_CHAPTER_RUNTIME_MS = 1500;

function lineHeightPx(): number {
    const typography = readerStore.getState().typography;
    const px = typography.fontSizePx * typography.lineHeight;
    return Number.isFinite(px) && px > 0 ? px : 28;
}

function speedPxPerSecond(): number {
    return (speedLinesPerMinute * lineHeightPx()) / 60;
}

function maxScrollOffset(): number {
    const doc = document.documentElement;
    const total = Math.max(doc?.scrollHeight || 0, document.body?.scrollHeight || 0);
    return Math.max(0, total - window.innerHeight);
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
    lastTimestamp = 0;
}

function onTouchStart(): void {
    if (!enabled) return;
    enabled = false;
    awaitingChapter = false;
    stopRaf();
    Bridge.onAutoScrollPaused();
}

function ensureTouchListener(): void {
    if (touchListenerInstalled || typeof window === 'undefined') return;
    touchListenerInstalled = true;
    window.addEventListener('touchstart', onTouchStart, { passive: true });
    window.addEventListener('wheel', onTouchStart, { passive: true });
}

function tick(timestamp: number): void {
    rafId = 0;
    if (!enabled || awaitingChapter) return;
    if (!isScrollModeActive()) {
        // 宿主切回分页模式时静默停下，开关状态由宿主决定。
        return;
    }
    const dt = lastTimestamp > 0
        ? Math.min(0.064, Math.max(0, (timestamp - lastTimestamp) / 1000))
        : 0;
    lastTimestamp = timestamp;

    const actual = window.scrollY || 0;
    if (Math.abs(actual - virtualOffset) > 2) {
        // 外部跳转/定位后重新对齐，避免把页面拽回去。
        virtualOffset = actual;
    }

    const max = maxScrollOffset();
    virtualOffset = Math.min(max, virtualOffset + speedPxPerSecond() * dt);
    window.scrollTo(0, virtualOffset);

    if (virtualOffset >= max - 0.5) {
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
    ensureTouchListener();
    if (rafId || awaitingChapter) return;
    virtualOffset = window.scrollY || 0;
    chapterStartedAt = performance.now();
    lastTimestamp = 0;
    rafId = requestAnimationFrame(tick);
}

export function setAutoScroll(nextEnabled: boolean, nextSpeedLinesPerMinute: number): void {
    if (Number.isFinite(nextSpeedLinesPerMinute) && nextSpeedLinesPerMinute > 0) {
        speedLinesPerMinute = Math.min(300, Math.max(5, nextSpeedLinesPerMinute));
    }
    if (nextEnabled === enabled) {
        if (enabled && !rafId && !awaitingChapter) start();
        return;
    }
    enabled = nextEnabled;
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
        virtualOffset = window.scrollY || 0;
        chapterStartedAt = performance.now();
        lastTimestamp = 0;
        if (!rafId) rafId = requestAnimationFrame(tick);
    } else if (!rafId) {
        start();
    }
}

export function isAutoScrollEnabled(): boolean {
    return enabled;
}
