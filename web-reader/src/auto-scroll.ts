import { Bridge } from './bridge';
import { readerStore } from './store';

/**
 * 自动滚动阅读：requestAnimationFrame 帧同步、绝对时间线推进。
 * 位置由锚点（时刻+偏移）按速度直接算出，不逐帧累加 dt，
 * 掉帧后下一帧自动补齐到正确位置，不会一顿一顿地追赶。
 * 章末发出 NEXT_CHAPTER，由宿主切到下一章；新章就绪（notifyChapterReady）后继续滚。
 *
 * 交互：自动阅读开启（armed）期间单击正文暂停、再单击恢复，宿主开关保持开启；
 * 手指按下先冻结滚动，拖动/滑动松手后保持暂停、停在用户位置，之后单击才恢复；
 * 暂停时长按正文呼出菜单（单击已被暂停/恢复占用）。
 *
 * 性能：scrollHeight / 行高 / scrollY 都不逐帧读——读 scrollHeight 会强制同步重排，
 * 是长章节下每帧掉帧的主因。max 与速度每秒最多刷新一次，外部跳转对齐每 300ms 查一次。
 *
 * 渲染：逐帧写 scrollTop 在部分 WebView 上图块光栅擦除不净、残影叠字（前两轮
 * 不透明背景+节流仍未消除）。改为 transform 驱动：滚动期间冻结 window scrollY，
 * 对 section.mr-chapter 施加 translate3d(0, -(virtual-base), 0) 独立合成层推进，
 * 合成器只移动已光栅图块、不逐帧重绘文字。暂停/退出/章末时把偏移落回真实
 * scrollTop（同帧完成不跳位）；transform 位移超过阈值时 rebase 一次，避免
 * 合成层位移无限增长。进度读取经 getAutoScrollVirtualOffset 暴露虚拟偏移。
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
const TRANSFORM_REBASE_PX = 2400;
const PROGRESS_NOTIFY_MS = 250;

// transform 驱动状态：engaged 时 window scrollY 冻结在 baseScrollY，
// 正文靠 section 的 translate3d 推进；virtualOffset 始终是逻辑位置。
let transformEl: HTMLElement | null = null;
let transformEngaged = false;
let baseScrollY = 0;
let progressListener: (() => void) | null = null;
let lastProgressNotifyAt = 0;

function applyTransform(): void {
    if (!transformEl) return;
    const delta = virtualOffset - baseScrollY;
    transformEl.style.transform = `translate3d(0, ${-delta}px, 0)`;
}

function engageTransform(): void {
    if (typeof document === 'undefined') return;
    const el = document.querySelector<HTMLElement>('section.mr-chapter');
    if (!el) {
        transformEngaged = false;
        transformEl = null;
        return;
    }
    transformEl = el;
    baseScrollY = window.scrollY || 0;
    el.style.willChange = 'transform';
    transformEngaged = true;
    applyTransform();
}

function clearTransformStyle(): void {
    if (transformEl) {
        transformEl.style.transform = '';
        transformEl.style.willChange = '';
    }
    transformEl = null;
    transformEngaged = false;
}

/** 把 transform 偏移落回真实 scrollTop（同帧完成，视觉不跳位）。 */
function commitTransform(): void {
    if (!transformEngaged) return;
    window.scrollTo(0, virtualOffset);
    clearTransformStyle();
}

/** 外部跳转/换章时释放 transform，保留宿主已设置的 scrollY 为新位置。 */
function releaseTransform(): void {
    clearTransformStyle();
}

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
        // 暂停后回到真实滚动，手动滑动/选区/链接都按普通页面工作。
        commitTransform();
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
    // 自动滚动期间给页面加不透明背景（CSS .mr-auto-scrolling）：WebView 本身透明、
    // 靠原生层垫底，透明图层逐帧滚动时合成器容易残影叠字，不透明后走普通图块重绘。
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
    // 按下先冻结并落回真实 scrollTop，避免 transform 与手指拖动互相抢位置。
    stopRaf();
    if (!paused) {
        const now = performance.now();
        virtualOffset = Math.min(
            cachedMaxOffset,
            anchorOffset + (cachedSpeedPxPerSecond * (now - anchorTime)) / 1000
        );
    }
    commitTransform();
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
        commitTransform();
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
        if (transformEngaged) {
            // section 被替换（换章/重挂载）时旧 transform 已失效，重新接管新 section。
            const current = document.querySelector<HTMLElement>('section.mr-chapter');
            if (current !== transformEl) {
                releaseTransform();
                reanchor(timestamp, actual);
                engageTransform();
            } else if (Math.abs(actual - baseScrollY) > ALIGN_JUMP_THRESHOLD_PX) {
                // 外部跳转（目录/搜索/进度条）改了 scrollY：以宿主位置为准重新对齐。
                releaseTransform();
                reanchor(timestamp, actual);
                engageTransform();
            }
        } else {
            const expected = anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000;
            if (Math.abs(actual - expected) > ALIGN_JUMP_THRESHOLD_PX) {
                reanchor(timestamp, actual);
            }
            // section 迟到挂载时补接管 transform。
            engageTransform();
        }
    }

    virtualOffset = Math.min(
        cachedMaxOffset,
        anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000
    );
    if (transformEngaged) {
        if (Math.abs(virtualOffset - baseScrollY) > TRANSFORM_REBASE_PX) {
            // 位移过大时落回真实 scrollTop 再重新接管，合成层位移保持有界。
            commitTransform();
            engageTransform();
        } else {
            applyTransform();
        }
    } else {
        window.scrollTo(0, virtualOffset);
    }

    if (progressListener && timestamp - lastProgressNotifyAt >= PROGRESS_NOTIFY_MS) {
        // transform 期间没有 scroll 事件，主动通知宿主刷新进度/预取下一章。
        lastProgressNotifyAt = timestamp;
        progressListener();
    }

    if (virtualOffset >= cachedMaxOffset - 0.5) {
        const runtime = performance.now() - chapterStartedAt;
        if (runtime >= MIN_CHAPTER_RUNTIME_MS) {
            awaitingChapter = true;
            stopRaf();
            commitTransform();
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
    lastProgressNotifyAt = now;
    engageTransform();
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
        commitTransform();
    }
}

/** 新章挂载就绪后由 StageManager 调用：若正等着续滚，从章首继续。 */
export function notifyAutoScrollChapterReady(): void {
    if (!enabled || paused) return;
    if (awaitingChapter) {
        awaitingChapter = false;
        // 新章 section 已替换，旧 transform 失效，先释放再从章首接管。
        releaseTransform();
        const now = performance.now();
        refreshMetrics(now);
        reanchor(now, window.scrollY || 0);
        chapterStartedAt = now;
        lastAlignCheckAt = now;
        lastProgressNotifyAt = now;
        engageTransform();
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

/** transform 驱动期间的逻辑偏移；未接管时返回 null，调用方回退到 scrollY。 */
export function getAutoScrollVirtualOffset(): number | null {
    return enabled && !paused && transformEngaged ? virtualOffset : null;
}

/** Stage 注册进度刷新回调：transform 期间无 scroll 事件，由 tick 节流通知。 */
export function setAutoScrollProgressListener(listener: (() => void) | null): void {
    progressListener = listener;
}
