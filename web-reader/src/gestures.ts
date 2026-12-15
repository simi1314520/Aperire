import type { TapAction, TapConfig } from './types';
import { Bridge } from './bridge';
import {
    readerStore,
    getMetadata,
    getChapterTurnMode,
    isPaged,
    isRtlProgression,
    usesNativePageTurnAnimation
} from './store';
import {
    getViewportWidth,
    getViewportHeight,
    scheduleFrame,
    cancelFrame,
    type FrameHandle
} from './utils';
import { stageManager } from './stage';
import { isAutoScrollEnabled } from './auto-scroll';
import { isSelectionActive, clearSelection } from './selection';

declare global {
    interface Window {
        __MR_DRAG_SLOP_CSS_PX__?: number;
    }
}

export const DEFAULT_DRAG_SLOP_CSS_PX = 10;
const MIN_DRAG_SLOP_CSS_PX = 8;
const BOUNDARY_SCROLL_TOLERANCE_PX = 8;

export function getDragSlopCssPx(): number {
    if (typeof window !== 'undefined') {
        const raw = window.__MR_DRAG_SLOP_CSS_PX__;
        if (typeof raw === 'number' && Number.isFinite(raw) && raw > 0) {
            return Math.max(MIN_DRAG_SLOP_CSS_PX, raw);
        }
    }
    return DEFAULT_DRAG_SLOP_CSS_PX;
}

function isInteractiveElement(target: EventTarget | null): boolean {
    return Boolean(
        target &&
        target instanceof Element &&
        target.closest('a, button, [role="button"], input, select, textarea')
    );
}

export interface ImageTargetInfo {
    url: string;
    alt?: string;
    width?: number;
    height?: number;
    rect?: {
        left: number;
        top: number;
        right: number;
        bottom: number;
    };
}

function toNormalizedViewportRect(rect: DOMRect): ImageTargetInfo['rect'] {
    const vw = getViewportWidth();
    const vh = getViewportHeight();
    if (vw <= 1 || vh <= 1 || rect.width <= 0 || rect.height <= 0) return undefined;
    return {
        left: rect.left / vw,
        top: rect.top / vh,
        right: rect.right / vw,
        bottom: rect.bottom / vh,
    };
}

export function findImageTargetAtPoint(clientX: number, clientY: number): ImageTargetInfo | null {
    if (typeof document === 'undefined' || typeof document.elementFromPoint !== 'function') return null;
    const el = document.elementFromPoint(clientX, clientY);
    if (!el || !(el instanceof Element)) return null;

    const imgEl = el.closest('img');
    if (imgEl instanceof HTMLImageElement) {
        const src = imgEl.currentSrc || imgEl.src;
        if (!src) return null;
        const rect = imgEl.getBoundingClientRect();
        const displayW = rect.width;
        const displayH = rect.height;
        const naturalW = imgEl.naturalWidth || displayW;
        const naturalH = imgEl.naturalHeight || displayH;
        if (
            displayW < 16 || displayH < 16 ||
            (displayW < 48 && displayH < 48) ||
            (naturalW > 0 && naturalH > 0 && naturalW < 48 && naturalH < 48)
        ) {
            return null;
        }
        return {
            url: src,
            alt: imgEl.alt || undefined,
            width: naturalW || displayW,
            height: naturalH || displayH,
            rect: toNormalizedViewportRect(rect),
        };
    }

    const svgImg = el.closest('image');
    if (svgImg instanceof SVGImageElement) {
        const rawHref = svgImg.getAttribute('href') || svgImg.getAttribute('xlink:href');
        if (!rawHref) return null;
        const rect = svgImg.getBoundingClientRect();
        if (rect.width < 16 || rect.height < 16 || (rect.width < 48 && rect.height < 48)) {
            return null;
        }
        let resolvedUrl = rawHref;
        try {
            resolvedUrl = new URL(rawHref, document.baseURI).href;
        } catch {
            resolvedUrl = rawHref;
        }
        return {
            url: resolvedUrl,
            width: rect.width,
            height: rect.height,
            rect: toNormalizedViewportRect(rect),
        };
    }

    return null;
}

export function resolveTapAction(
    fractionX: number,
    fractionY: number,
    config: TapConfig,
    isRtl: boolean = false
): TapAction {
    if (!config.tapSidesToTurn) return 'toggle';

    const fx = Math.max(0, Math.min(1, fractionX));
    const fy = Math.max(0, Math.min(1, fractionY));
    const leftAction: TapAction = isRtl ? 'next' : 'prev';
    const rightAction: TapAction = isRtl ? 'prev' : 'next';

    let baseAction: TapAction = 'toggle';
    switch (config.tapZoneLayout) {
        case 'left_right':
            baseAction = fx < 0.30 ? leftAction : (fx > 0.70 ? rightAction : 'toggle');
            break;
        case 'up_down':
            baseAction = fy < 0.30 ? 'prev' : (fy > 0.70 ? 'next' : 'toggle');
            break;
        case 'edge_only':
            baseAction = fx < 0.15 ? leftAction : (fx > 0.85 ? rightAction : 'toggle');
            break;
        case 'right_handed_l':
            baseAction = (fx >= 2 / 3 || fy >= 2 / 3) ? 'next' : ((fx >= 1 / 3 && fy >= 1 / 3) ? 'toggle' : 'prev');
            break;
        case 'left_handed_l':
            baseAction = (fx < 1 / 3 || fy >= 2 / 3) ? 'next' : ((fx < 2 / 3 && fy >= 1 / 3) ? 'toggle' : 'prev');
            break;
        case 'custom': {
            const col = fx < (config.customTapGridX1 ?? 0.33) ? 0 : (fx < (config.customTapGridX2 ?? 0.67) ? 1 : 2);
            const row = fy < (config.customTapGridY1 ?? 0.33) ? 0 : (fy < (config.customTapGridY2 ?? 0.67) ? 1 : 2);
            baseAction = config.customTapGridActions?.[row * 3 + col] ?? 'toggle';
            break;
        }
        default:
            baseAction = 'toggle';
    }

    if (baseAction !== 'prev' && baseAction !== 'next') return baseAction;
    if (config.oneHandedMode) return 'next';
    if (config.swapTapZones) return baseAction === 'prev' ? 'next' : 'prev';
    return baseAction;
}

function handleTap(fractionX: number, fractionY: number): void {
    const gestures = readerStore.getState().gestures;
    const action = resolveTapAction(fractionX, fractionY, gestures, isRtlProgression());
    if (action === 'none') return;
    if (action === 'toggle') {
        Bridge.onTapCenter();
        return;
    }
    const instant = Boolean(gestures.tapInstantTurn);
    if (action === 'prev' || action === 'next') {
        const forward = action === 'next';
        if (!instant && usesNativePageTurnAnimation()) {
            Bridge.onPageTurnRequest(forward, fractionX, fractionY);
            return;
        }
        if (forward) {
            stageManager.turnNextPage(0, 0, instant);
        } else {
            stageManager.turnPrevPage(0, 0, instant);
        }
    } else {
        Bridge.onTapAction(action);
    }
}

export type GestureMode = 'undecided' | 'boundary' | 'drag';

export interface TouchState {
    identifier: number;
    startX: number;
    startY: number;
    startTime: number;
    startScrollX: number;
    gestureMode: GestureMode;
    boundarySide?: 'left' | 'right';
    boundaryExtremeX?: number;
    boundary?: BoundaryState;
    consumed: boolean;
}

function createTouchState(touch: Touch): TouchState {
    return {
        identifier: touch.identifier,
        startX: touch.clientX,
        startY: touch.clientY,
        startTime: performance.now(),
        startScrollX: isPaged() ? stageManager.pagedLayout.getCurrentOffsetX() : 0,
        gestureMode: 'undecided',
        consumed: false,
    };
}

function findTouchById(list: TouchList, id: number): Touch | null {
    for (let i = 0; i < list.length; i++) {
        if (list[i].identifier === id) return list[i];
    }
    return null;
}

interface BoundaryState {
    /** 物理向右拉 (dx > 0) 触发跨章边界：LTR 首页拉回上一章；RTL 末页拉进下一章 */
    canBoundaryPullRight: boolean;
    /** 物理向左拉 (dx < 0) 触发跨章边界：LTR 末页拉进下一章；RTL 首页拉回上一章 */
    canBoundaryPullLeft: boolean;
}

function getBoundaryState(state: TouchState): BoundaryState {
    if (state.boundary) return state.boundary;
    const maxScroll = stageManager.pagedLayout.getMetrics().maxScroll;
    const currentChapterIdx = stageManager.getCurrentChapterIndex();
    const { totalChapters, canPullPrevBook, canPullNextBook } = getMetadata();

    const isAtFirstPage = state.startScrollX <= BOUNDARY_SCROLL_TOLERANCE_PX;
    const isAtLastPage = state.startScrollX >= maxScroll - BOUNDARY_SCROLL_TOLERANCE_PX;
    const dampedChapterPull = getChapterTurnMode() === 'damped_pull';
    const hasPrevChapter = currentChapterIdx > 0;
    const hasNextChapter = totalChapters === 0 || currentChapterIdx < totalChapters - 1;
    const canPullPrev = (dampedChapterPull && hasPrevChapter) || (!hasPrevChapter && Boolean(canPullPrevBook));
    const canPullNext = (dampedChapterPull && hasNextChapter) || (!hasNextChapter && Boolean(canPullNextBook));
    const isRtl = isRtlProgression();

    state.boundary = {
        canBoundaryPullRight: isRtl ? (isAtLastPage && canPullNext) : (isAtFirstPage && canPullPrev),
        canBoundaryPullLeft: isRtl ? (isAtFirstPage && canPullPrev) : (isAtLastPage && canPullNext),
    };
    return state.boundary;
}

function enterBoundaryMode(state: TouchState, side: 'left' | 'right', currentX: number): void {
    state.gestureMode = 'boundary';
    state.boundarySide = side;
    state.boundaryExtremeX = currentX;
    stageManager.cancelDrag();
}

function exitBoundaryToDrag(state: TouchState, resetStartToX?: number): void {
    if (resetStartToX !== undefined) {
        state.startX = resetStartToX;
    }
    state.gestureMode = 'drag';
    state.boundarySide = undefined;
    state.boundaryExtremeX = undefined;
}

function handlePagedMove(state: TouchState, dx: number, absDx: number, absDy: number): void {
    if (isSelectionActive()) return;

    const currentX = state.startX + dx;
    const dragSlop = getDragSlopCssPx();

    if (state.gestureMode === 'undecided') {
        if (absDx < dragSlop || absDx <= absDy) return;

        const { canBoundaryPullRight, canBoundaryPullLeft } = getBoundaryState(state);
        if (dx > 0 && canBoundaryPullRight) {
            enterBoundaryMode(state, 'left', currentX);
            return;
        }
        if (dx < 0 && canBoundaryPullLeft) {
            enterBoundaryMode(state, 'right', currentX);
            return;
        }
        state.gestureMode = 'drag';
    } else if (state.gestureMode === 'boundary') {
        const side = state.boundarySide;
        if (side !== 'left' && side !== 'right') return;

        const { canBoundaryPullRight, canBoundaryPullLeft } = getBoundaryState(state);
        // side === 'left' 代表向右拉进左边界 (sign = +1)，反方向为左拖 (dx < 0)
        const sign = side === 'left' ? 1 : -1;
        const extremeX = state.boundaryExtremeX ?? currentX;
        if ((currentX - extremeX) * sign >= 0) {
            state.boundaryExtremeX = currentX;
            return;
        }
        const canDragOpposite = side === 'left' ? !canBoundaryPullLeft : !canBoundaryPullRight;
        if (!canDragOpposite) return;

        if (dx * sign < 0) {
            exitBoundaryToDrag(state);
        } else if ((extremeX - currentX) * sign >= dragSlop) {
            exitBoundaryToDrag(state, currentX);
            dx = 0;
        } else {
            return;
        }
    }

    if (state.gestureMode === 'drag') {
        const { canBoundaryPullRight, canBoundaryPullLeft } = getBoundaryState(state);
        if (dx > 0 && canBoundaryPullRight) {
            enterBoundaryMode(state, 'left', currentX);
            return;
        }
        if (dx < 0 && canBoundaryPullLeft) {
            enterBoundaryMode(state, 'right', currentX);
            return;
        }
        stageManager.dragFollow(dx);
    }
}

export const DOUBLE_TAP_TIMEOUT_MS = 280;
export const DOUBLE_TAP_DISTANCE_THRESHOLD_PX = 36;

let singleTapTimer: ReturnType<typeof setTimeout> | null = null;
let lastTapTimestamp = 0;
let lastTapX = 0;
let lastTapY = 0;

export function clearPendingSingleTap(): void {
    if (singleTapTimer !== null) {
        clearTimeout(singleTapTimer);
        singleTapTimer = null;
    }
}

export function resetDoubleTapState(): void {
    clearPendingSingleTap();
    lastTapTimestamp = 0;
    lastTapX = 0;
    lastTapY = 0;
}

function tryDispatchTap(clientX: number, clientY: number, dx: number, dy: number, duration: number): boolean {
    const tapSlop = Math.max(15, getDragSlopCssPx());
    if (duration >= 350 || Math.abs(dx) >= tapSlop || Math.abs(dy) >= tapSlop) {
        return false;
    }

    if (isSelectionActive()) {
        clearSelection();
        resetDoubleTapState();
        return true;
    }

    if (isInteractiveElement(document.elementFromPoint(clientX, clientY))) {
        resetDoubleTapState();
        return true;
    }

    // 自动阅读开启期间单击由自动滚动接管（暂停/恢复），不呼出菜单、不翻页；
    // 暂停时长按呼出菜单（见 auto-scroll.ts）。
    if (isAutoScrollEnabled()) {
        resetDoubleTapState();
        return true;
    }

    const vw = getViewportWidth();
    const vh = getViewportHeight();
    const fractionX = vw > 0 ? clientX / vw : 0.5;
    const fractionY = vh > 0 ? clientY / vh : 0.5;

    const doubleTapAction = readerStore.getState().gestures.doubleTapAction;
    if (!doubleTapAction || doubleTapAction === 'none') {
        resetDoubleTapState();
        handleTap(fractionX, fractionY);
        return true;
    }

    const now = performance.now();
    if (
        now - lastTapTimestamp < DOUBLE_TAP_TIMEOUT_MS &&
        Math.hypot(clientX - lastTapX, clientY - lastTapY) < DOUBLE_TAP_DISTANCE_THRESHOLD_PX &&
        singleTapTimer !== null
    ) {
        resetDoubleTapState();
        Bridge.onDoubleTap();
        return true;
    }

    clearPendingSingleTap();
    lastTapTimestamp = now;
    lastTapX = clientX;
    lastTapY = clientY;
    singleTapTimer = setTimeout(() => {
        singleTapTimer = null;
        lastTapTimestamp = 0;
        handleTap(fractionX, fractionY);
    }, DOUBLE_TAP_TIMEOUT_MS);
    return true;
}

function handlePagedEnd(state: TouchState, clientX: number, clientY: number, dx: number, dy: number, duration: number): void {
    if (state.consumed) {
        if (state.gestureMode === 'drag') {
            stageManager.cancelDrag();
            state.gestureMode = 'undecided';
        }
        return;
    }
    if (state.gestureMode === 'boundary') return;
    if (state.gestureMode === 'drag') {
        stageManager.handleDragEnd(dx, duration);
        return;
    }
    tryDispatchTap(clientX, clientY, dx, dy, duration);
}

let activeGestureCleanup: (() => void) | null = null;

export function destroyGestures(): void {
    if (activeGestureCleanup) {
        const cleanup = activeGestureCleanup;
        activeGestureCleanup = null;
        cleanup();
    }
}

export function isGesturesMounted(): boolean {
    return activeGestureCleanup !== null;
}

export function initGestures(): () => void {
    destroyGestures();
    if (typeof document === 'undefined') return () => {};

    let touchState: TouchState | null = null;
    let holdTimer: ReturnType<typeof setTimeout> | null = null;
    let imageLongPressTimer: ReturnType<typeof setTimeout> | null = null;
    let touchEndRafHandle: FrameHandle | null = null;
    let didHoldBrake = false;
    let isMultiTouchLocked = false;

    const clearTouchTimers = () => {
        if (holdTimer !== null) {
            clearTimeout(holdTimer);
            holdTimer = null;
        }
        if (imageLongPressTimer !== null) {
            clearTimeout(imageLongPressTimer);
            imageLongPressTimer = null;
        }
    };

    const resetMultiTouchDefense = () => {
        resetDoubleTapState();
        clearTouchTimers();
        cancelFrame(touchEndRafHandle);
        touchEndRafHandle = null;
        if (touchState) {
            if (touchState.gestureMode === 'drag') {
                stageManager.cancelDrag();
            }
            touchState = null;
        }
    };

    const onContextMenu = (e: Event) => {
        e.preventDefault();
    };

    const onTouchStart = (e: TouchEvent) => {
        didHoldBrake = false;
        clearTouchTimers();
        cancelFrame(touchEndRafHandle);
        touchEndRafHandle = null;

        if (e.touches.length > 1) {
            isMultiTouchLocked = true;
            resetMultiTouchDefense();
            return;
        }
        if (isMultiTouchLocked) return;

        if (touchState === null && e.touches.length === 1) {
            const touch = e.touches[0];
            touchState = createTouchState(touch);
            const clientX = touch.clientX;
            const clientY = touch.clientY;

            if (!isPaged()) {
                holdTimer = setTimeout(() => {
                    didHoldBrake = true;
                    stageManager.stopScroll();
                }, 180);
            }

            imageLongPressTimer = setTimeout(() => {
                imageLongPressTimer = null;
                if (!touchState || touchState.consumed) return;
                const imgTarget = findImageTargetAtPoint(clientX, clientY);
                if (imgTarget) {
                    resetDoubleTapState();
                    touchState.consumed = true;
                    if (touchState.gestureMode === 'drag') {
                        stageManager.cancelDrag();
                        touchState.gestureMode = 'undecided';
                    }
                    Bridge.onHaptic('boundary');
                    Bridge.onImageLongPress(imgTarget.url, imgTarget.alt, imgTarget.width, imgTarget.height, imgTarget.rect);
                }
            }, 500);
        }
    };

    const handleMovedPastSlop = (absDx: number, absDy: number, paged: boolean) => {
        const slop = getDragSlopCssPx();
        if (absDx <= slop && absDy <= slop) return;
        resetDoubleTapState();
        if (imageLongPressTimer !== null) {
            clearTimeout(imageLongPressTimer);
            imageLongPressTimer = null;
        }
        if (!paged) {
            if (holdTimer !== null) {
                clearTimeout(holdTimer);
                holdTimer = null;
            }
            stageManager.stopScroll();
        }
    };

    // 滚动模式专用被动 touchmove：分页模式下直接跳过，避免与 onPagedTouchMove 同帧双触发
    const onTouchMovePassive = (e: TouchEvent) => {
        if (isPaged()) return;
        if (e.touches.length > 1) {
            isMultiTouchLocked = true;
            resetMultiTouchDefense();
            return;
        }
        if (isMultiTouchLocked || !touchState || touchState.consumed) return;

        const targetTouch = findTouchById(e.touches, touchState.identifier);
        if (!targetTouch) return;

        const absDx = Math.abs(targetTouch.clientX - touchState.startX);
        const absDy = Math.abs(targetTouch.clientY - touchState.startY);
        handleMovedPastSlop(absDx, absDy, false);
    };

    // 分页模式专用非被动 touchmove：滚动模式下完全卸载，释放硬件滚动合成器
    const onPagedTouchMove = (e: TouchEvent) => {
        if (!isPaged()) return;
        if (e.touches.length > 1) {
            isMultiTouchLocked = true;
            resetMultiTouchDefense();
            return;
        }
        if (isMultiTouchLocked || !touchState || touchState.consumed) return;

        const targetTouch = findTouchById(e.touches, touchState.identifier);
        if (!targetTouch) return;

        const dx = targetTouch.clientX - touchState.startX;
        const absDx = Math.abs(dx);
        const absDy = Math.abs(targetTouch.clientY - touchState.startY);
        handleMovedPastSlop(absDx, absDy, true);

        handlePagedMove(touchState, dx, absDx, absDy);
        if (touchState.gestureMode === 'drag' && e.cancelable) {
            e.preventDefault();
        }
    };

    // 滚动/分页互斥挂载 touchmove：分页仅挂 non-passive，滚动仅挂 passive，避免双监听器调度
    let activeMoveMode: 'paged' | 'scroll' | null = null;
    const syncTouchMoveListener = (mode: 'paged' | 'scroll' | null) => {
        if (typeof document === 'undefined' || activeMoveMode === mode) return;
        if (activeMoveMode === 'paged') {
            document.removeEventListener?.('touchmove', onPagedTouchMove);
        } else if (activeMoveMode === 'scroll') {
            document.removeEventListener?.('touchmove', onTouchMovePassive);
        }
        if (mode === 'paged') {
            document.addEventListener?.('touchmove', onPagedTouchMove, { passive: false });
        } else if (mode === 'scroll') {
            document.addEventListener?.('touchmove', onTouchMovePassive, { passive: true });
        }
        activeMoveMode = mode;
    };

    const onTouchCancel = (e: TouchEvent) => {
        resetDoubleTapState();
        clearTouchTimers();
        didHoldBrake = false;
        if (e.touches.length === 0) isMultiTouchLocked = false;
        if (!touchState) return;
        try {
            if (touchState.gestureMode === 'drag') stageManager.cancelDrag();
        } finally {
            touchState = null;
        }
    };

    const onTouchEnd = (e: TouchEvent) => {
        clearTouchTimers();
        if (e.touches.length === 0) isMultiTouchLocked = false;
        if (!touchState) return;

        const paged = isPaged();
        try {
            const targetTouch = findTouchById(e.changedTouches, touchState.identifier);
            if (targetTouch) {
                const clientX = targetTouch.clientX;
                const clientY = targetTouch.clientY;
                const dx = clientX - touchState.startX;
                const dy = clientY - touchState.startY;
                const duration = Math.max(1, performance.now() - touchState.startTime);

                if (paged) {
                    handlePagedEnd(touchState, clientX, clientY, dx, dy, duration);
                } else if (didHoldBrake) {
                    didHoldBrake = false;
                } else if (!touchState.consumed) {
                    tryDispatchTap(clientX, clientY, dx, dy, duration);
                }
            } else if (e.touches.length === 0 && touchState.gestureMode === 'drag') {
                stageManager.cancelDrag();
            }
        } finally {
            touchState = null;
            didHoldBrake = false;
            if (!paged) {
                const epoch = stageManager.getStageEpoch();
                cancelFrame(touchEndRafHandle);
                touchEndRafHandle = scheduleFrame(() => {
                    touchEndRafHandle = null;
                    if (stageManager.getStageEpoch() === epoch && stageManager.isStageSettled()) {
                        stageManager.getVisibleBlockIndex();
                    }
                });
            }
        }
    };

    const onDocumentClick = (e: MouseEvent) => {
        const target = e.target;
        if (!target || !(target instanceof Element)) return;
        const anchorEl = target.closest('a[href]');
        if (!anchorEl) return;
        const rawHref = anchorEl.getAttribute('href')?.trim() || '';
        if (!rawHref.startsWith('#') || rawHref.length <= 1) return;
        const targetId = rawHref.slice(1);
        if (stageManager.scrollToAnchor(targetId)) {
            e.preventDefault();
            e.stopPropagation();
        }
    };

    if (typeof document.addEventListener === 'function') {
        document.addEventListener('click', onDocumentClick);
        document.addEventListener('contextmenu', onContextMenu);
        document.addEventListener('touchstart', onTouchStart, { passive: true });
        document.addEventListener('touchcancel', onTouchCancel, { passive: true });
        document.addEventListener('touchend', onTouchEnd, { passive: true });
    }

    syncTouchMoveListener(isPaged() ? 'paged' : 'scroll');
    const unsubscribeLayout = readerStore.subscribeKey('layout', (curr) => {
        syncTouchMoveListener(curr.mode === 'paged' ? 'paged' : 'scroll');
    });

    let isDisposed = false;
    const cleanup = () => {
        if (isDisposed) return;
        isDisposed = true;
        if (activeGestureCleanup === cleanup) activeGestureCleanup = null;
        unsubscribeLayout();
        if (typeof document !== 'undefined' && typeof document.removeEventListener === 'function') {
            document.removeEventListener('click', onDocumentClick);
            document.removeEventListener('contextmenu', onContextMenu);
            document.removeEventListener('touchstart', onTouchStart);
            syncTouchMoveListener(null);
            document.removeEventListener('touchcancel', onTouchCancel);
            document.removeEventListener('touchend', onTouchEnd);
        }
        resetMultiTouchDefense();
        didHoldBrake = false;
        isMultiTouchLocked = false;
    };

    activeGestureCleanup = cleanup;
    return cleanup;
}
