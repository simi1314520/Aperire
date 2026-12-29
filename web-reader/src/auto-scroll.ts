import { Bridge } from './bridge';
import { readerStore } from './store';

/**
 * 自动滚动阅读：requestAnimationFrame 帧同步、绝对时间线推进、真实文档滚动。
 * 位置由锚点（时刻+偏移）按速度直接算出，不逐帧累加 dt，
 * 掉帧后下一帧自动补齐到正确位置，不会一顿一顿地追赶。
 * 章末优先由 Stage 追加下一章并无缝续滚；仅当 Stage 未接管（无 endCallback）时才发出 NEXT_CHAPTER，
 * 由宿主切到下一章并在新章就绪（notifyChapterReady）后继续滚。
 *
 * 交互：自动阅读开启（armed）期间单击正文暂停、再单击恢复，宿主开关保持开启；
 * 手指按下先冻结滚动，拖动/滑动松手后保持暂停、停在用户位置，之后单击才恢复；
 * 暂停时长按正文呼出菜单（单击已被暂停/恢复占用）。
 *
 * 性能（顺滑度关键）：
 * - 稳定滚动期间不在 rAF 里读 scrollHeight / scrollY / 任何布局：metrics 只在开始、
 *   新章就绪、字体变化、窗口尺寸/内容尺寸失效时刷新一次；外部跳转由 Stage 显式通知。
 * - 不再依赖 scroll 事件回调逐帧检查进度；由本模块按 1Hz 节奏直接驱动进度回调，
 *   宿主进度/页码/状态栏更新降到 1Hz，避免每秒多次重组与 WebView 抢帧。
 * - 逐帧应用连续亚像素落点（不做物理像素取整、不跳帧），避免高刷下每帧 2/3 像素交替
 *   导致的步长抖动与“停一帧再跳一步”；复用 options 对象避免每帧分配。
 * - 进度回调延迟到下一宏任务（setTimeout 0），不占用 rAF、scrollTo 与当帧提交路径；
 *   暂停/关闭/章末时同步立即补报，保证宿主拿到最终位置。
 * - 自动滚动期间 Stage 按 2 屏/20 秒阈值预加载下一章，暂停或关闭后恢复完整邻章预取。
 *
 * 渲染：不再接管/transform 页面，也不冻结真实滚动。残影的根因在宿主侧：
 * WebView 被 setBackgroundColor(TRANSPARENT) 置为透明合成，且外层常驻
 * Compose graphicsLayer，逐帧小步长滚动时合成器只叠加新图块、不清掉旧像素。
 * 宿主现已把阅读态 WebView 原生背景设为不透明纸色并去掉常驻离屏层，这里只做
 * 普通文档滚动，并把落点对齐到物理像素，避免连续亚像素位移造成文字重采样发虚。
 * 注：物理像素取整在 120/144Hz 下会放大步长抖动，现已改为连续亚像素滚动；
 * 不透明底色仍由原生 WebView 背景 + 页面背景双保险承担。
 */

let enabled = false;
let paused = false;
let finished = false;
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

// 缓存的布局读数，避免滚动中逐帧或定时强制重排
let cachedMaxOffset = 0;
let cachedSpeedPxPerSecond = 0;
let cachedLineHeightPx = 0;
let cachedTypography: unknown = null;
let metricsDirty = false;
let lastAppliedOffset = Number.NaN;
let lastProgressAt = 0;
let progressReportTimer: ReturnType<typeof setTimeout> | null = null;

const MIN_CHAPTER_RUNTIME_MS = 1500;
const AUTO_SCROLL_PROGRESS_INTERVAL_MS = 1000;
const TAP_MAX_DURATION_MS = 350;
const TAP_MAX_MOVE_PX = 15;
const LONG_PRESS_MENU_MS = 600;

// 复用同一个 scrollTo options 对象，避免每帧分配；浏览器会同步读取参数。
const scrollToOptions: ScrollToOptions = { left: 0, top: 0, behavior: 'instant' };

type AutoScrollActivityListener = (armed: boolean) => void;
const activityListeners = new Set<AutoScrollActivityListener>();
let lastNotifiedArmed = false;

let progressCallback: ((immediate?: boolean) => void) | null = null;
let tickCallback: ((offset: number) => void) | null = null;
let endCallback: (() => void) | null = null;

/** StageManager 注入：按节流节奏上报当前章进度（不再依赖 scroll 事件）。 */
export function setAutoScrollProgressCallback(callback: ((immediate?: boolean) => void) | null): void {
    progressCallback = callback;
    if (!callback) clearScheduledProgressReport();
}

/** StageManager 注入：每帧推进后以时间线偏移回调，用于无布局读的跨章激活与预加载判定。 */
export function setAutoScrollTickCallback(callback: ((offset: number) => void) | null): void {
    tickCallback = callback;
}

/** StageManager 注入：滚动到达当前文档末尾时回调，由 Stage 决定续章、暂停重试或全书结束。 */
export function setAutoScrollEndCallback(callback: (() => void) | null): void {
    endCallback = callback;
}

/** 订阅自动滚动 armed 状态（开启且未暂停）；用于暂停/关闭后恢复完整邻章预取。 */
export function subscribeAutoScrollActivity(listener: AutoScrollActivityListener): () => void {
    activityListeners.add(listener);
    return () => {
        activityListeners.delete(listener);
    };
}

/** 自动滚动已开启且未暂停（包含手指按住的短暂冻结与章末等待切章）。 */
export function isAutoScrollArmed(): boolean {
    return enabled && !paused;
}

/** 自动滚动正在逐帧推进（触摸冻结/章末等待宿主切章时为 false）。 */
export function isAutoScrollDriving(): boolean {
    return enabled && !paused && !touchActive && !awaitingChapter;
}

/** 当前时间线偏移（CSS px），供 Stage 计算进度且不读取 scrollY/布局。 */
export function getAutoScrollOffset(): number {
    return virtualOffset;
}

/** 当前自动滚动速度（CSS px/s），供跨章预加载按“剩余约 20 秒”判定。 */
export function getAutoScrollSpeedPxPerSecond(): number {
    if (cachedSpeedPxPerSecond > 0) return cachedSpeedPxPerSecond;
    const lh = cachedLineHeightPx > 0 ? cachedLineHeightPx : lineHeightPx();
    return (speedLinesPerMinute * lh) / 60;
}

/** 章节回收/前插后文档坐标整体平移：同步平移时间线锚点，保持画面与速度连续。 */
export function shiftAutoScrollOffset(delta: number): void {
    if (!Number.isFinite(delta) || delta === 0) return;
    anchorOffset += delta;
    virtualOffset += delta;
    lastAppliedOffset = Number.NaN;
}

/**
 * 下一章已追加到文档末尾：刷新 metrics 并解除章末等待。
 * 不重置到章首、不重新从 scrollY 起算；若曾停在旧文档末尾，则从冻结偏移继续。
 */
export function notifyAutoScrollContentExtended(): void {
    metricsDirty = true;
    if (!enabled || paused || touchActive) return;
    if (awaitingChapter) {
        const now = performance.now();
        reanchor(now, virtualOffset);
        awaitingChapter = false;
        if (!rafId) rafId = requestAnimationFrame(tick);
    }
}

/** 下一章加载失败：停在章末并暂停，等待宿主/页面重试入口。 */
export function pauseAutoScrollForChapterError(): void {
    if (!enabled) return;
    awaitingChapter = false;
    setPaused(true);
}

/** 重试成功后从当前停留位置恢复自动滚动。 */
export function resumeAutoScrollAfterError(): void {
    if (!enabled || !paused) return;
    setPaused(false);
    start();
}

/** 最后一章滚完：正常停止并通知宿主关闭自动滚动开关。 */
export function finishAutoScrollAtEnd(): void {
    if (!enabled) return;
    awaitingChapter = false;
    finished = true;
    paused = true;
    stopRaf();
    clearScheduledProgressReport();
    updateHint();
    syncActivityListeners();
    Bridge.onAutoScrollFinished();
}

/** 窗口/字体/内容尺寸变化后标记 metrics 失效，下一帧或下次开始时刷新一次。 */
export function invalidateAutoScrollMetrics(): void {
    metricsDirty = true;
}

/** Stage 执行外部跳转（目录/进度条/边缘窥视/重锚定）后同步锚点，替代滚动中的 scrollY 轮询。 */
export function notifyAutoScrollExternalScroll(): void {
    if (!enabled || paused) return;
    const now = performance.now();
    const actual = isScrollModeActive() ? (window.scrollY || 0) : 0;
    reanchor(now, Math.min(cachedMaxOffset, Math.max(0, actual)));
}

function lineHeightPx(): number {
    const typography = readerStore.getState().typography;
    const px = typography.fontSizePx * typography.lineHeight;
    return Number.isFinite(px) && px > 0 ? px : 28;
}

function refreshMetrics(): void {
    const doc = document.documentElement;
    const total = Math.max(doc?.scrollHeight || 0, document.body?.scrollHeight || 0);
    cachedMaxOffset = Math.max(0, total - window.innerHeight);
    cachedTypography = readerStore.getState().typography;
    cachedLineHeightPx = lineHeightPx();
    cachedSpeedPxPerSecond = (speedLinesPerMinute * cachedLineHeightPx) / 60;
    metricsDirty = false;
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
    lastAppliedOffset = Number.NaN;
}

function syncActivityListeners(): void {
    const armed = isAutoScrollArmed();
    if (armed === lastNotifiedArmed) return;
    lastNotifiedArmed = armed;
    for (const listener of activityListeners) {
        try {
            listener(armed);
        } catch (err) {
            console.warn('[AutoScroll] activity listener failed:', err);
        }
    }
}

function clearScheduledProgressReport(): void {
    if (progressReportTimer !== null) {
        clearTimeout(progressReportTimer);
        progressReportTimer = null;
    }
}

/** 进度回调推迟到下一宏任务，避免在 rAF/scrollTo 当帧里同步跨桥与触发宿主更新。 */
function scheduleProgressReport(): void {
    if (!progressCallback || progressReportTimer !== null) return;
    progressReportTimer = setTimeout(() => {
        progressReportTimer = null;
        progressCallback?.();
    }, 0);
}

function notifyProgressNow(): void {
    clearScheduledProgressReport();
    lastProgressAt = performance.now();
    progressCallback?.(true);
}

function updateHint(): void {
    if (typeof document === 'undefined') return;
    if (!enabled || (!paused && !finished)) {
        hintEl?.remove();
        hintEl = null;
        return;
    }
    const hintText = finished ? '已到全书末尾' : '已暂停 · 点一下继续';
    if (!hintEl) {
        hintEl = document.createElement('div');
        hintEl.textContent = hintText;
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
    } else if (hintEl.textContent !== hintText) {
        hintEl.textContent = hintText;
    }
}

function setPaused(next: boolean): void {
    if (finished && next) return;
    const changed = paused !== next;
    paused = next;
    updateHint();
    if (paused) {
        stopRaf();
    }
    syncActivityListeners();
    if (changed && enabled) {
        // 暂停时补报一次真实位置（此时已不再是自动推进，按真实滚动位置读取）。
        if (paused) notifyProgressNow();
        // 暂停时宿主自动显示顶栏/底栏菜单，恢复时隐藏；单击正文仍可恢复。
        Bridge.onAutoScrollPauseState(paused);
    }
}

function setEnabled(next: boolean): void {
    const wasEnabled = enabled;
    enabled = next;
    if (!next) {
        paused = false;
        finished = false;
        updateHint();
    }
    if (next) {
        // 兜底：挂上自动滚动不透明背景前，用当前主题色重写 --reader-bg（纯黑主题为 #000000），
        // 避免 APPLY_PALETTE 与 SET_AUTO_SCROLL 命令乱序时背景回落到默认 transparent。
        const paletteBg = readerStore.getState().palette.bgHex;
        if (paletteBg) {
            document.documentElement?.style?.setProperty?.('--reader-bg', paletteBg, 'important');
        }
    }
    // 自动滚动期间让页面自身也保持不透明纸面，与宿主侧不透明 WebView 背景一致，
    // 让 Chromium 图块按不透明内容光栅化。
    document.documentElement?.classList?.toggle('mr-auto-scrolling', next);
    Bridge.setAutoScrollProgressThrottle(next);
    syncActivityListeners();
    if (wasEnabled && !next) {
        // 关闭/宿主收起控制前补报一次最终进度；此时 throttle 已解除。
        notifyProgressNow();
    }
}

function clearLongPress(): void {
    if (longPressTimer !== null) {
        clearTimeout(longPressTimer);
        longPressTimer = null;
    }
}

function onTouchStart(e: TouchEvent): void {
    if (!enabled || finished || e.touches.length !== 1) return;
    const target = e.target as Element | null;
    if (target && typeof target.closest === 'function' && target.closest('[data-mr-retry-banner]')) {
        return;
    }
    const touch = e.touches[0];
    touchActive = true;
    touchMoved = false;
    longPressFired = false;
    touchStartX = touch.clientX;
    touchStartY = touch.clientY;
    touchStartAt = performance.now();
    // 按下先冻结自动滚动，手指拖动/滑动由 WebView 原生滚动接管。
    stopRaf();
    clearScheduledProgressReport();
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
    if (!enabled || finished || !touchActive) return;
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
    metricsDirty = true;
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
    if (!enabled || paused || finished || touchActive || awaitingChapter) return;
    if (!isScrollModeActive()) {
        // 宿主切回分页模式时静默停下，开关状态由宿主决定。
        return;
    }

    // 字体/字号变化（设置面板已暂停滚动，这里兜底）：不读布局即可更新步速。
    const typography = readerStore.getState().typography;
    if (typography !== cachedTypography) {
        const before = anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000;
        cachedTypography = typography;
        cachedLineHeightPx = lineHeightPx();
        cachedSpeedPxPerSecond = (speedLinesPerMinute * cachedLineHeightPx) / 60;
        metricsDirty = true;
        reanchor(timestamp, Math.min(cachedMaxOffset, Math.max(0, before)));
    }

    if (metricsDirty) {
        // 只在窗口/内容/字体尺寸确实发生变化后刷新一次，不再每秒轮询 scrollHeight。
        const before = anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000;
        refreshMetrics();
        reanchor(timestamp, Math.min(cachedMaxOffset, Math.max(0, before)));
    }

    virtualOffset = Math.min(
        cachedMaxOffset,
        anchorOffset + (cachedSpeedPxPerSecond * (timestamp - anchorTime)) / 1000
    );
    // 连续亚像素落点：高刷（120/144Hz）下每帧位移小于 1 CSS px，取整到物理像素会让
    // 单帧步长在 2/3 物理像素间抖动甚至整帧不动；Chromium 滚动偏移本身就是浮点，直接应用。
    if (virtualOffset !== lastAppliedOffset) {
        lastAppliedOffset = virtualOffset;
        scrollToOptions.top = virtualOffset;
        window.scrollTo(scrollToOptions);
    }

    // 跨章激活与预加载判定：只做缓存边界算术，不读布局。
    tickCallback?.(virtualOffset);

    // 进度回传交给时间线统一节流，避免 scroll 事件每帧调度额外 rAF / 宿主重组。
    if (timestamp - lastProgressAt >= AUTO_SCROLL_PROGRESS_INTERVAL_MS) {
        lastProgressAt = timestamp;
        scheduleProgressReport();
    }

    if (virtualOffset >= cachedMaxOffset - 0.5) {
        if (endCallback) {
            // 冻结时间线在文档末尾，等待 Stage 追加下一章或判定全书结束。
            reanchor(timestamp, virtualOffset);
            awaitingChapter = true;
            stopRaf();
            notifyProgressNow();
            endCallback();
            return;
        }
        const runtime = performance.now() - chapterStartedAt;
        if (runtime >= MIN_CHAPTER_RUNTIME_MS) {
            awaitingChapter = true;
            stopRaf();
            notifyProgressNow();
            Bridge.onNextChapter();
            return;
        }
    }
    rafId = requestAnimationFrame(tick);
}

function start(): void {
    ensureListeners();
    if (rafId || awaitingChapter || paused || finished || touchActive) return;
    const now = performance.now();
    refreshMetrics();
    reanchor(now, window.scrollY || 0);
    chapterStartedAt = now;
    lastProgressAt = now;
    rafId = requestAnimationFrame(tick);
}

export function setAutoScroll(nextEnabled: boolean, nextSpeedLinesPerMinute: number): void {
    ensureListeners();
    if (Number.isFinite(nextSpeedLinesPerMinute) && nextSpeedLinesPerMinute > 0) {
        const clamped = Math.min(300, Math.max(5, nextSpeedLinesPerMinute));
        if (clamped !== speedLinesPerMinute) {
            const now = performance.now();
            const wasDriving = enabled && !paused && !touchActive && !awaitingChapter && rafId !== 0;
            const current = wasDriving
                ? Math.min(cachedMaxOffset, Math.max(0, anchorOffset + (cachedSpeedPxPerSecond * (now - anchorTime)) / 1000))
                : virtualOffset;
            speedLinesPerMinute = clamped;
            cachedLineHeightPx = cachedLineHeightPx > 0 ? cachedLineHeightPx : lineHeightPx();
            cachedSpeedPxPerSecond = (speedLinesPerMinute * cachedLineHeightPx) / 60;
            if (wasDriving) {
                // 速度变化时以当前位置重新锚定，新速度立即生效且不跳位，也不读布局。
                reanchor(now, current);
            }
        }
    }
    if (nextEnabled === enabled) {
        if (enabled && !paused && !finished && !rafId && !awaitingChapter) start();
        return;
    }
    if (nextEnabled) {
        paused = false;
        finished = false;
        awaitingChapter = false;
        updateHint();
        setEnabled(true);
        start();
    } else {
        awaitingChapter = false;
        finished = false;
        stopRaf();
        setEnabled(false);
    }
}

/** 新章挂载就绪后由 StageManager 调用：若正等着续滚，从章首继续。 */
export function notifyAutoScrollChapterReady(): void {
    if (!enabled || paused) return;
    if (awaitingChapter) {
        awaitingChapter = false;
        const now = performance.now();
        refreshMetrics();
        reanchor(now, window.scrollY || 0);
        chapterStartedAt = now;
        lastProgressAt = now;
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
