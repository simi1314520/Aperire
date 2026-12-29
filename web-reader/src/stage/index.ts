import type { ChapterBundlePayload } from '../types';
import { LAYOUT_MANAGED_CLASSES } from '../types';
import type { StageEntry, LayoutEngine, ScrollProgressInfo } from './types';
import { PagedLayout } from './paged-layout';
import { ScrollLayout } from './scroll-layout';
import { ChapterCache, parseChapterSection } from './cache';
import { annotateSectionIfEnabled } from './blank-lines';
import { unwrapMultiImagePages } from './multi-image';
import { Bridge } from '../bridge';
import {
    finishAutoScrollAtEnd,
    getAutoScrollOffset,
    getAutoScrollSpeedPxPerSecond,
    invalidateAutoScrollMetrics,
    isAutoScrollArmed,
    isAutoScrollDriving,
    isAutoScrollEnabled,
    isAutoScrollPaused,
    notifyAutoScrollChapterReady,
    notifyAutoScrollContentExtended,
    pauseAutoScrollForChapterError,
    resumeAutoScrollAfterError,
    setAutoScrollEndCallback,
    setAutoScrollProgressCallback,
    setAutoScrollTickCallback,
    shiftAutoScrollOffset,
    subscribeAutoScrollActivity
} from '../auto-scroll';
import { readerStore, getMetadata, isPaged, isVerticalWriting, isRtlProgression, getScrollStepFraction, isScrollGuideLineEnabled, usesNativePageTurnAnimation } from '../store';
import { subscribeViewportResize, upsertHeadStyle } from '../theme';
import {
    ensureImagesLoaded,
    findAnchorElement,
    getViewportHeight,
    getViewportWidth,
    scheduleFrame,
    cancelFrame,
    syncBodyClasses,
    type FrameHandle
} from '../utils';
import { animateChapterTransition } from '../motion';
import { clearSelection } from '../selection';
import {
    applySearchHighlightsToSections,
    clearSearchHighlights,
    type SearchHighlightSection,
    type SearchHighlightTarget,
    type SearchMatchAnchor
} from '../search-highlight';
import {
    applyTtsHighlightToSection,
    clearTtsHighlight,
    type TtsHighlightAnchor,
    type TtsHighlightTarget
} from '../tts-highlight';

export { ChapterCache } from './cache';

export interface NavigationOptions {
    requestId?: number;
    chapterIndex: number;
    url?: string;
    direction?: 'next' | 'prev' | 'jump';
    toEnd?: boolean;
    initialProgress?: number;
    initialCharOffset?: number;
    targetImagePath?: string;
    targetAnchor?: string;
}

export type StagePhase =
    | { readonly kind: 'uninitialized' }
    | { readonly kind: 'transitioning'; readonly epoch: number; readonly hasMountedStage: boolean }
    | { readonly kind: 'settled'; readonly epoch: number };

function hasUnsizedMedia(section: HTMLElement): boolean {
    const imgs = section.querySelectorAll<HTMLImageElement>('img');
    for (let i = 0; i < imgs.length; i++) {
        const img = imgs[i];
        if (!img.getAttribute('width') || !img.getAttribute('height')) {
            return true;
        }
    }
    return section.querySelectorAll('image').length > 0;
}

function warmSizedImagesAsync(section: HTMLElement): void {
    const imgs = section.querySelectorAll<HTMLImageElement>('img');
    for (let i = 0; i < imgs.length; i++) {
        const img = imgs[i];
        if (typeof img.decode === 'function') {
            img.decode().catch(() => {});
        }
    }
}

interface ScrollChapterEntry {
    chapterIndex: number;
    section: HTMLElement;
    bundle: ChapterBundlePayload;
    top: number;
    height: number;
}

interface ReadingAnchor {
    chapterIndex: number;
    blockIndex: number;
    viewportOffset: number;
}

interface ObservedImage {
    img: HTMLImageElement;
    lastTop: number;
    lastHeight: number;
    cleanup: () => void;
}

const MAX_MOUNTED_SCROLL_CHAPTERS = 3;
const SCROLL_PRELOAD_SCREENS = 2;
const SCROLL_PRELOAD_SECONDS = 20;
const SCROLL_ANCHOR_CAPTURE_DELAY_MS = 150;
const SCROLL_CHAPTER_GAP_TOLERANCE_PX = 0.5;

/**
 * 统一舞台控制器与策略路由器。
 *
 * 状态不变量：
 * - `stageEpoch` 为 Web 微内核内部单调递增代际，每次生命周期跃迁自增并立即作废所有前序异步续体与 rAF。
 * - `activeRequestId` 仅承载 Native 宿主下发的 seek requestId，用于 `PROGRESS_CHANGED.epoch` 与 `NAV_ACK` 对齐。
 */
export class StageManager {
    readonly cache = new ChapterCache();
    private stageEpoch = 0;
    private phase: StagePhase = { kind: 'uninitialized' };
    private currentChapterIndex = -1;
    private activeSection: HTMLElement | null = null;
    private lastAckRequestId = 0;
    private activeRequestId = 0;
    private userInteractionEpoch = 0;

    private scrollRafHandle: FrameHandle | null = null;
    private resizeRafHandle: FrameHandle | null = null;
    private typographyRafHandle: FrameHandle | null = null;
    private pendingTransitionRafHandle: FrameHandle | null = null;
    private silentPeekActive = false;
    private silentPeekReleaseRaf: FrameHandle | null = null;
    private pendingTransitionRafResolve: ((executed: boolean) => void) | null = null;

    private reanchorToken = 0;
    private reanchorPending = false;
    private reanchorRafHandle: FrameHandle | null = null;
    private cleanupReanchorListeners: (() => void) | null = null;
    private unsubscribeViewportResize: (() => void) | null = null;
    private sectionResizeObserver: ResizeObserver | null = null;
    private observedSection: HTMLElement | null = null;
    private observedSectionExtents = new Map<HTMLElement, number>();

    private scrollChapters: ScrollChapterEntry[] = [];
    private seamlessGeneration = 0;
    private seamlessNextLoadPromise: Promise<void> | null = null;
    private seamlessNextLoadIndex = -1;
    private seamlessPrevLoadPromise: Promise<void> | null = null;
    private seamlessPrevLoadIndex = -1;
    private seamlessFailedChapterIndex = -1;
    private seamlessFailedDirection: 'next' | 'prev' = 'next';
    private seamlessRetryBanner: HTMLElement | null = null;
    private seamlessRetryTextEl: HTMLElement | null = null;
    private seamlessRetryInFlight = false;
    private seamlessPausedForError = false;
    private lastRecycledLeadingChapterIndex = -1;
    private lastSeamlessOffset = 0;
    private seamlessAnchorCaptureTimer: ReturnType<typeof setTimeout> | null = null;
    private readingAnchor: ReadingAnchor | null = null;
    private observedImages = new Map<HTMLElement, ObservedImage[]>();
    private scrollExternalCssRefs = new Map<string, { link: HTMLLinkElement; chapters: Set<number> }>();
    private scrollInlineStyles = new Map<number, HTMLStyleElement>();

    private lastExternalCssKey = '';
    private lastInlineCss = '';
    private lastReportedPercent = 0;
    private searchHighlightTarget: SearchHighlightTarget | null = null;
    private activeSearchAnchor: SearchMatchAnchor | null = null;
    private ttsHighlightTarget: TtsHighlightTarget | null = null;
    private activeTtsAnchor: TtsHighlightAnchor | null = null;

    readonly pagedLayout = new PagedLayout();
    readonly scrollLayout = new ScrollLayout();

    constructor() {
        if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
            window.addEventListener('scroll', this.onScrollPassive, { passive: true });
            window.addEventListener('wheel', this.onUserInteraction, { passive: true });
            window.addEventListener('keydown', this.onUserInteraction, { passive: true });
        }
        if (typeof document !== 'undefined' && typeof document.fonts?.addEventListener === 'function') {
            document.fonts.addEventListener('loadingdone', this.onExternalAssetSettled);
        }
        this.unsubscribeViewportResize = subscribeViewportResize(this.onResizeDebounced);

        const callbacks = {
            onProgress: (info: ScrollProgressInfo, immediate?: boolean) => {
                if (!this.isStageSettled()) return;
                this.lastReportedPercent = info.percent;
                const nearEnd = info.percent >= 0.72 ||
                    (typeof info.totalPages === 'number' && info.totalPages > 0 &&
                        typeof info.currentPage === 'number' && info.currentPage >= info.totalPages - 1);
                if (nearEnd && info.chapterIndex >= 0) {
                    this.cache.schedulePrepareNextChapter(info.chapterIndex + 1);
                }
                Bridge.onProgressUpdate(
                    info.percent,
                    info.blockIndex,
                    info.chapterIndex,
                    info.currentPage,
                    info.totalPages,
                    immediate,
                    this.activeRequestId,
                    info.snippet
                );
            },
            onBoundary: (direction: 'next' | 'prev') => {
                if (!isPaged() && this.scrollChapters.length > 0) {
                    const meta = getMetadata();
                    if (direction === 'next') {
                        const lastEntry = this.scrollChapters[this.scrollChapters.length - 1];
                        const nextIndex = lastEntry.chapterIndex + 1;
                        if (nextIndex < meta.totalChapters) {
                            const cached = this.cache.get(nextIndex);
                            if (cached) this.tryAppendScrollChapter(nextIndex, cached);
                            else void this.ensureNextScrollChapterLoaded(nextIndex);
                            return;
                        }
                        if (this.currentChapterIndex < meta.totalChapters - 1) return;
                    } else {
                        const firstEntry = this.scrollChapters[0];
                        const prevIndex = firstEntry.chapterIndex - 1;
                        if (prevIndex >= meta.minChapterIndex) {
                            const cached = this.cache.get(prevIndex);
                            if (cached) this.tryPrependScrollChapter(prevIndex, cached);
                            else void this.ensurePreviousScrollChapterLoaded(prevIndex);
                            return;
                        }
                        if (this.currentChapterIndex > meta.minChapterIndex) return;
                    }
                }
                if (direction === 'next') Bridge.onNextChapter();
                else Bridge.onPrevChapter();
            },
            onHaptic: (type: 'boundary' | 'turn') => {
                Bridge.onHaptic(type);
            }
        };
        this.pagedLayout.setCallbacks(callbacks);
        this.scrollLayout.setCallbacks(callbacks);

        // 自动滚动按自身时间线节流驱动进度，不再由 scroll 事件逐帧触发检查。
        setAutoScrollProgressCallback((immediate) => {
            if (this.isStageSettled() && this.hasMountedStage()) {
                this.checkScrollState(immediate);
            }
        });

        // 自动滚动每帧推进后做跨章激活/预加载判定：只读缓存边界，不读布局。
        setAutoScrollTickCallback((offset) => {
            if (this.isStageSettled() && !isPaged()) {
                this.handleSeamlessScrollTick(offset);
            }
        });

        // 自动滚动到达文档末尾：由 Stage 决定续章、暂停重试或全书结束。
        setAutoScrollEndCallback(() => {
            this.handleAutoScrollDocumentEnd();
        });

        // 自动滚动期间不再取消预加载；暂停或关闭后恢复当前章的邻章预取。
        subscribeAutoScrollActivity((armed) => {
            if (armed || !this.hasMountedStage()) return;
            const idx = this.getCurrentChapterIndex();
            this.cache.scheduleWindowPreload(idx);
            if (this.lastReportedPercent >= 0.72) {
                this.cache.schedulePrepareNextChapter(idx + 1);
            }
        });
    }

    isStageSettled(): boolean {
        return this.phase.kind === 'settled';
    }

    isTransitioning(): boolean {
        return this.phase.kind === 'transitioning';
    }

    hasMountedStage(): boolean {
        return this.phase.kind === 'settled'
            || (this.phase.kind === 'transitioning' && this.phase.hasMountedStage);
    }

    getStageEpoch(): number {
        return this.stageEpoch;
    }

    getStagePhase(): StagePhase {
        return this.phase;
    }

    private resolveActiveSection(chapterIndex?: number): HTMLElement | null {
        const targetIdx = chapterIndex ?? this.currentChapterIndex;
        if (this.activeSection && this.activeSection.isConnected !== false) {
            if (targetIdx < 0 || this.activeSection.getAttribute('data-chapter-index') === String(targetIdx)) {
                return this.activeSection;
            }
        }
        if (typeof document === 'undefined' || typeof document.querySelector !== 'function') {
            return null;
        }
        const found = (targetIdx >= 0
            ? document.querySelector<HTMLElement>(`section.mr-chapter[data-chapter-index="${targetIdx}"]`)
            : null) || document.querySelector<HTMLElement>('section.mr-chapter');
        if (found) {
            this.activeSection = found;
        }
        return found;
    }

    private cancelPendingTransitionRaf(): void {
        if (this.pendingTransitionRafHandle) {
            cancelFrame(this.pendingTransitionRafHandle);
            this.pendingTransitionRafHandle = null;
        }
        if (this.pendingTransitionRafResolve) {
            const resolve = this.pendingTransitionRafResolve;
            this.pendingTransitionRafResolve = null;
            resolve(false);
        }
    }

    private detachReanchorListeners(): void {
        if (this.cleanupReanchorListeners) {
            this.cleanupReanchorListeners();
            this.cleanupReanchorListeners = null;
        }
    }

    cancelPendingReanchor(): void {
        this.reanchorToken += 1;
        this.reanchorPending = false;
        cancelFrame(this.reanchorRafHandle);
        this.reanchorRafHandle = null;
        this.detachReanchorListeners();
    }

    private isReanchorValid(token: number, capturedChapter: number, capturedEpoch: number): boolean {
        return (
            token === this.reanchorToken &&
            this.isStageSettled() &&
            this.getCurrentChapterIndex() === capturedChapter &&
            this.stageEpoch === capturedEpoch
        );
    }

    scheduleReanchor(anchorBlockIndex: number, awaitFontsReady: boolean): void {
        this.cancelPendingReanchor();
        if (!this.isStageSettled() || anchorBlockIndex < 0) return;

        // 取消冗余的无锚点排版刷新，避免重锚定前出现错位帧进度抖动
        cancelFrame(this.typographyRafHandle);
        this.typographyRafHandle = null;

        const token = this.reanchorToken;
        const capturedChapter = this.getCurrentChapterIndex();
        const capturedEpoch = this.stageEpoch;
        this.reanchorPending = true;

        const targetWindow = typeof window !== 'undefined' && typeof window.addEventListener === 'function' ? window : null;
        const targetDocument = typeof document !== 'undefined' && typeof document.addEventListener === 'function' ? document : null;
        if (targetWindow || targetDocument) {
            const onInteract = () => {
                if (token === this.reanchorToken) this.cancelPendingReanchor();
            };
            targetWindow?.addEventListener('wheel', onInteract, { passive: true });
            targetWindow?.addEventListener('keydown', onInteract, { passive: true });
            targetWindow?.addEventListener('touchmove', onInteract, { passive: true });
            targetDocument?.addEventListener('touchmove', onInteract, { passive: true });
            this.cleanupReanchorListeners = () => {
                if (targetWindow && typeof targetWindow.removeEventListener === 'function') {
                    targetWindow.removeEventListener('wheel', onInteract);
                    targetWindow.removeEventListener('keydown', onInteract);
                    targetWindow.removeEventListener('touchmove', onInteract);
                }
                if (targetDocument && typeof targetDocument.removeEventListener === 'function') {
                    targetDocument.removeEventListener('touchmove', onInteract);
                }
            };
        }

        const scheduleFrameStep = () => {
            if (!this.isReanchorValid(token, capturedChapter, capturedEpoch)) {
                if (token === this.reanchorToken) this.cancelPendingReanchor();
                return;
            }
            this.reanchorRafHandle = scheduleFrame(() => {
                if (token === this.reanchorToken) {
                    this.reanchorRafHandle = null;
                    this.reanchorPending = false;
                    this.detachReanchorListeners();
                }
                if (!this.isReanchorValid(token, capturedChapter, capturedEpoch)) return;
                if (!isPaged()) {
                    this.recomputeScrollChapterBoundaries();
                }
                this.scrollToBlock(anchorBlockIndex);
            });
        };

        const fontsReady = awaitFontsReady && typeof document !== 'undefined' ? document.fonts?.ready : undefined;
        if (fontsReady && typeof fontsReady.then === 'function') {
            fontsReady.then(scheduleFrameStep, scheduleFrameStep);
        } else {
            scheduleFrameStep();
        }
    }

    private cancelPendingRafs(): void {
        this.cancelPendingTransitionRaf();
        this.cancelPendingReanchor();
        cancelFrame(this.scrollRafHandle);
        this.scrollRafHandle = null;
        cancelFrame(this.resizeRafHandle);
        this.resizeRafHandle = null;
        cancelFrame(this.typographyRafHandle);
        this.typographyRafHandle = null;
        cancelFrame(this.silentPeekReleaseRaf);
        this.silentPeekReleaseRaf = null;
        this.silentPeekActive = false;
        this.scrollLayout.stopScroll();
    }

    private beginTransition(requestId?: number, mounted?: boolean): number {
        this.cancelPendingRafs();
        this.stageEpoch += 1;
        const epoch = this.stageEpoch;
        if (typeof requestId === 'number' && requestId > 0) {
            this.activeRequestId = requestId;
        }
        const hasMountedStage = mounted ?? this.hasMountedStage();
        this.phase = { kind: 'transitioning', epoch, hasMountedStage };
        return epoch;
    }

    private markStageMounted(epoch: number): boolean {
        if (epoch !== this.stageEpoch) return false;
        if (this.phase.kind === 'transitioning') {
            this.phase = { kind: 'transitioning', epoch, hasMountedStage: true };
        }
        return true;
    }

    private finishTransition(epoch: number, hasMountedStage: boolean): boolean {
        if (epoch !== this.stageEpoch) return false;
        this.phase = hasMountedStage ? { kind: 'settled', epoch } : { kind: 'uninitialized' };
        return true;
    }

    private waitForTransitionFrame(epoch: number): Promise<boolean> {
        if (epoch !== this.stageEpoch) return Promise.resolve(false);
        this.cancelPendingTransitionRaf();
        return new Promise<boolean>((resolve) => {
            this.pendingTransitionRafResolve = resolve;
            this.pendingTransitionRafHandle = scheduleFrame(() => {
                this.pendingTransitionRafHandle = null;
                this.pendingTransitionRafResolve = null;
                resolve(epoch === this.stageEpoch);
            });
        });
    }

    notifyUserInteraction(): void {
        this.userInteractionEpoch = this.stageEpoch;
        this.cancelPendingReanchor();
    }

    private onUserInteraction = (): void => {
        this.userInteractionEpoch = this.stageEpoch;
    };

    private onScrollPassive = (): void => {
        // 自动滚动由 auto-scroll 的 rAF 直接推进并按 1Hz 驱动进度；
        // 这里不再为每个程序化 scroll 事件排一次额外 rAF 和布局检查。
        if (isAutoScrollDriving()) return;
        if (!this.isStageSettled() || this.scrollRafHandle || this.silentPeekActive) return;
        const epoch = this.stageEpoch;
        this.scrollRafHandle = scheduleFrame(() => {
            this.scrollRafHandle = null;
            if (epoch !== this.stageEpoch || !this.isStageSettled()) return;
            if (!isPaged()) {
                this.handleSeamlessScrollTick(this.scrollLayout.getCurrentLogicalOffset());
            }
            this.checkScrollState();
        });
        if (!isPaged()) {
            this.scheduleReadingAnchorCapture();
        }
    };

    private onResizeDebounced = (): void => {
        cancelFrame(this.resizeRafHandle);
        const epoch = this.stageEpoch;
        this.resizeRafHandle = scheduleFrame(() => {
            this.resizeRafHandle = null;
            if (epoch !== this.stageEpoch || !this.hasMountedStage()) return;
            this.updateFixedLayoutScale(this.resolveActiveSection());
            this.pagedLayout.markDirty();
            this.scrollLayout.markDirty();
            this.getActiveLayoutEngine().updateMetrics();
            if (!isPaged()) {
                this.recomputeScrollChapterBoundaries();
                this.restoreReadingAnchor();
                this.handleSeamlessScrollTick(this.scrollLayout.getCurrentLogicalOffset());
            }
            invalidateAutoScrollMetrics();
            this.checkScrollState();
        });
    };

    private onExternalAssetSettled = (): void => {
        if (!this.isStageSettled() || this.reanchorPending) return;
        this.onResizeDebounced();
    };

    private observeActiveSectionResize(section: HTMLElement | null): void {
        if (this.observedSection === section) return;
        if (this.observedSection) {
            this.unobserveScrollSection(this.observedSection);
        }
        this.observedSection = section;
        if (!section) return;
        this.observeScrollSection(section);
    }

    onTypographyChanged(styleClasses?: readonly string[]): void {
        if (styleClasses) {
            if (!isPaged() && this.scrollChapters.length > 0) {
                for (const entry of this.scrollChapters) {
                    annotateSectionIfEnabled(entry.section, styleClasses);
                }
            } else {
                const section = this.resolveActiveSection();
                if (section) annotateSectionIfEnabled(section, styleClasses);
            }
        }
        if (!this.hasMountedStage()) return;
        this.pagedLayout.markDirty();
        this.scrollLayout.markDirty();
        if (this.reanchorPending) return;
        cancelFrame(this.typographyRafHandle);
        const epoch = this.stageEpoch;
        this.typographyRafHandle = scheduleFrame(() => {
            this.typographyRafHandle = null;
            if (epoch !== this.stageEpoch || !this.isStageSettled() || this.reanchorPending) return;
            if (!isPaged()) {
                this.recomputeScrollChapterBoundaries();
            }
            this.getVisibleBlockIndex();
            this.checkScrollState();
        });
    }

    private notifyNavigationComplete(requestId?: number, chapterIndex?: number, success = true, error?: string): void {
        if (!requestId || requestId <= 0 || requestId <= this.lastAckRequestId) return;
        this.lastAckRequestId = requestId;
        Bridge.notifyNavAck(requestId, chapterIndex ?? this.currentChapterIndex, success, error);
    }

    private getActiveLayoutEngine(): LayoutEngine {
        return isPaged() ? this.pagedLayout : this.scrollLayout;
    }

    isAnimating(): boolean {
        return this.pagedLayout.getIsAnimating();
    }

    setAnimating(val: boolean): void {
        this.pagedLayout.setIsAnimating(val);
    }

    getVisibleBlockIndex(): number {
        return this.getActiveLayoutEngine().getVisibleBlockIndex();
    }

    scrollToBlock(blockIndex: number): void {
        this.getActiveLayoutEngine().scrollToBlock(blockIndex);
    }

    scrollToAnchor(anchor: string): boolean {
        if (!this.hasMountedStage() || !anchor) return false;
        const section = this.resolveActiveSection();
        if (!section || !findAnchorElement(section, anchor)) return false;
        this.notifyUserInteraction();
        this.getActiveLayoutEngine().restoreProgress(0, undefined, this.currentChapterIndex, undefined, undefined, anchor);
        return true;
    }

    private updateFixedLayoutScale(section: HTMLElement | null): void {
        if (!section || !section.classList?.contains('mr-fixed-layout')) return;
        const fixedW = parseFloat(section.getAttribute('data-fixed-width') || '0');
        const fixedH = parseFloat(section.getAttribute('data-fixed-height') || '0');
        if (fixedW <= 0 || fixedH <= 0) return;
        const vw = Math.max(1, getViewportWidth());
        const vh = Math.max(1, getViewportHeight());
        const scale = Math.min(vw / fixedW, vh / fixedH);
        if (section.style && typeof section.style.setProperty === 'function') {
            section.style.setProperty('--mr-fixed-w', `${fixedW}px`);
            section.style.setProperty('--mr-fixed-h', `${fixedH}px`);
            section.style.setProperty('--mr-fixed-scale', `${scale}`);
        }
    }

    seekInChapter(progress: number, page?: number, mode: 'preview' | 'commit' | 'cancel' = 'preview'): void {
        if (!this.hasMountedStage()) return;
        cancelFrame(this.silentPeekReleaseRaf);
        this.silentPeekReleaseRaf = null;
        if (mode === 'preview') {
            this.silentPeekActive = true;
            this.getActiveLayoutEngine().seekInChapter(progress, page, false);
            return;
        }
        if (mode === 'cancel') {
            this.silentPeekActive = true;
            this.getActiveLayoutEngine().seekInChapter(progress, page, false);
            const epoch = this.stageEpoch;
            this.silentPeekReleaseRaf = scheduleFrame(() => {
                this.silentPeekReleaseRaf = null;
                if (epoch === this.stageEpoch) {
                    this.silentPeekActive = false;
                }
            });
            return;
        }
        this.silentPeekActive = false;
        this.getActiveLayoutEngine().seekInChapter(progress, page, true);
    }

    private getMountedHighlightSections(): SearchHighlightSection[] {
        if (!isPaged() && this.scrollChapters.length > 0) {
            const activeBlocks = this.getActiveLayoutEngine().getCachedBlocks();
            return this.scrollChapters.map((entry) => ({
                section: entry.section,
                chapterIndex: entry.chapterIndex,
                blocks: entry.section === this.activeSection ? activeBlocks : undefined
            }));
        }
        const chapterIdx = this.getCurrentChapterIndex();
        const section = this.resolveActiveSection(chapterIdx);
        if (!section) return [];
        return [{
            section,
            chapterIndex: chapterIdx,
            blocks: this.getActiveLayoutEngine().getCachedBlocks()
        }];
    }

    private findMountedSection(chapterIndex: number): HTMLElement | null {
        if (!isPaged() && this.scrollChapters.length > 0) {
            return this.scrollChapters.find((entry) => entry.chapterIndex === chapterIndex)?.section ?? null;
        }
        if (chapterIndex !== this.getCurrentChapterIndex()) return null;
        return this.resolveActiveSection(chapterIndex);
    }

    setSearchHighlights(target: SearchHighlightTarget): void {
        this.searchHighlightTarget = target;
        if (!target.query.trim()) {
            clearSearchHighlights();
            this.activeSearchAnchor = null;
            return;
        }
        const sections = this.getMountedHighlightSections();
        if (sections.length === 0) {
            clearSearchHighlights();
            this.activeSearchAnchor = null;
            return;
        }
        this.activeSearchAnchor = applySearchHighlightsToSections(sections, target).activeAnchor;
    }

    setTtsHighlight(target: TtsHighlightTarget): void {
        if (target.chapterIndex < 0 || target.blockIndex < 0 || target.endOffset <= target.startOffset) {
            this.ttsHighlightTarget = null;
            this.activeTtsAnchor = null;
            clearTtsHighlight();
            return;
        }
        this.ttsHighlightTarget = target;
        const targetSection = this.findMountedSection(target.chapterIndex);
        if (!targetSection) {
            clearTtsHighlight();
            this.activeTtsAnchor = null;
            return;
        }
        const cachedBlocks = targetSection === this.activeSection
            ? this.getActiveLayoutEngine().getCachedBlocks()
            : undefined;
        const anchor = applyTtsHighlightToSection(targetSection, target.chapterIndex, target, cachedBlocks);
        this.activeTtsAnchor = anchor;
        if (anchor && target.autoScroll && this.isStageSettled()) {
            const rect = anchor.getClientRect();
            if (rect) {
                this.getActiveLayoutEngine().ensureRectVisible?.(rect, anchor.blockIndex, target.chapterIndex);
            }
        }
    }

    private syncHighlightsForSection(section: HTMLElement | null | undefined, chapterIndex: number): SearchMatchAnchor | null {
        if (!section) {
            this.activeSearchAnchor = null;
            this.activeTtsAnchor = null;
            clearSearchHighlights();
            clearTtsHighlight();
            return null;
        }
        const sections = this.getMountedHighlightSections();
        if (this.searchHighlightTarget?.query.trim() && sections.length > 0) {
            this.activeSearchAnchor = applySearchHighlightsToSections(sections, this.searchHighlightTarget).activeAnchor;
        } else {
            this.activeSearchAnchor = null;
            clearSearchHighlights();
        }
        if (this.ttsHighlightTarget) {
            const targetSection = this.findMountedSection(this.ttsHighlightTarget.chapterIndex);
            if (targetSection) {
                const cachedBlocks = targetSection === this.activeSection
                    ? this.getActiveLayoutEngine().getCachedBlocks()
                    : undefined;
                this.activeTtsAnchor = applyTtsHighlightToSection(
                    targetSection,
                    this.ttsHighlightTarget.chapterIndex,
                    this.ttsHighlightTarget,
                    cachedBlocks
                );
            } else {
                this.activeTtsAnchor = null;
                clearTtsHighlight();
            }
        } else {
            this.activeTtsAnchor = null;
            clearTtsHighlight();
        }
        return this.activeSearchAnchor;
    }

    getCurrentChapterIndex(): number {
        const minIdx = getMetadata().minChapterIndex;
        if (this.currentChapterIndex >= minIdx) {
            return this.currentChapterIndex;
        }
        const first = this.resolveActiveSection(-1);
        if (first) {
            const parsed = parseInt(first.getAttribute('data-chapter-index') || '', 10);
            if (!isNaN(parsed) && parsed >= minIdx) {
                this.currentChapterIndex = parsed;
                return parsed;
            }
        }
        return minIdx;
    }

    scheduleWindowPreload(centerIndex: number): void {
        this.cache.scheduleWindowPreload(centerIndex);
    }

    private resetSeamlessScrollState(): void {
        this.seamlessGeneration += 1;
        this.seamlessNextLoadPromise = null;
        this.seamlessNextLoadIndex = -1;
        this.seamlessPrevLoadPromise = null;
        this.seamlessPrevLoadIndex = -1;
        this.seamlessFailedChapterIndex = -1;
        this.seamlessFailedDirection = 'next';
        this.seamlessRetryInFlight = false;
        this.seamlessPausedForError = false;
        this.lastRecycledLeadingChapterIndex = -1;
        this.lastSeamlessOffset = 0;
        this.hideSeamlessRetryBanner();
        this.clearScrollChapterAssets();
        this.clearObservedImages();
        this.clearObservedSections();
        this.scrollChapters = [];
        this.readingAnchor = null;
        if (this.seamlessAnchorCaptureTimer !== null) {
            clearTimeout(this.seamlessAnchorCaptureTimer);
            this.seamlessAnchorCaptureTimer = null;
        }
        this.scrollLayout.clearChapterBoundaries();
    }

    private getScrollChapterEntry(chapterIndex: number): ScrollChapterEntry | null {
        return this.scrollChapters.find((entry) => entry.chapterIndex === chapterIndex) ?? null;
    }

    private measureSectionLogicalTop(section: HTMLElement, offset: number): number {
        const rect = section.getBoundingClientRect();
        if (isVerticalWriting()) {
            return offset + (getViewportWidth() - rect.right);
        }
        return offset + rect.top;
    }

    private measureSectionLogicalExtent(section: HTMLElement): number {
        const rect = section.getBoundingClientRect();
        if (isVerticalWriting()) {
            return Math.max(rect.width, section.offsetWidth || 0);
        }
        return Math.max(rect.height, section.offsetHeight || 0);
    }

    private recomputeScrollChapterBoundaries(): boolean {
        if (isPaged() || this.scrollChapters.length === 0) return false;
        const offset = this.scrollLayout.readDocumentLogicalOffset();
        const viewportWidth = isVerticalWriting() ? getViewportWidth() : 0;
        let changed = false;
        for (const entry of this.scrollChapters) {
            const rect = entry.section.getBoundingClientRect();
            const top = isVerticalWriting() ? offset + (viewportWidth - rect.right) : offset + rect.top;
            const height = isVerticalWriting()
                ? Math.max(rect.width, entry.section.offsetWidth || 0)
                : Math.max(rect.height, entry.section.offsetHeight || 0);
            if (Math.abs(entry.top - top) > 0.5 || Math.abs(entry.height - height) > 0.5) {
                changed = true;
            }
            entry.top = top;
            entry.height = height;
        }
        this.updateScrollLayoutBoundaries();
        return changed;
    }

    private updateScrollLayoutBoundaries(): void {
        this.scrollLayout.setChapterBoundaries(this.scrollChapters.map((entry) => ({
            chapterIndex: entry.chapterIndex,
            section: entry.section,
            top: entry.top,
            height: entry.height
        })));
        this.scrollLayout.updateMetrics();
    }

    private syncScrollBodyClasses(): void {
        if (typeof document === 'undefined' || !document.body) return;
        const classes = new Set<string>();
        for (const entry of this.scrollChapters) {
            for (const cls of entry.bundle.bodyClasses) {
                if (cls) classes.add(cls);
            }
        }
        syncBodyClasses(Array.from(classes), LAYOUT_MANAGED_CLASSES);
    }

    private handleSeamlessScrollTick(offset: number): void {
        if (!this.isStageSettled() || isPaged() || this.scrollChapters.length === 0) return;
        this.updateActiveScrollChapter(offset);
        const removedLeading = this.recycleOffscreenScrollChapters(offset, 2);
        const currentOffset = this.scrollLayout.getCurrentLogicalOffset();
        if (!removedLeading && currentOffset < this.lastSeamlessOffset - 1) {
            this.lastRecycledLeadingChapterIndex = -1;
        }
        this.lastSeamlessOffset = currentOffset;
        this.maybePreloadNextScrollChapter(currentOffset);
        if (!removedLeading) {
            this.maybePreloadPreviousScrollChapter(currentOffset);
        }
    }

    private updateActiveScrollChapter(offset: number): void {
        if (this.scrollChapters.length === 0) return;
        const viewportExtent = this.scrollLayout.getCachedViewportExtent();
        const boundaryLine = offset + viewportExtent / 3;
        let active = this.scrollChapters[0];
        for (let i = 0; i < this.scrollChapters.length; i++) {
            const entry = this.scrollChapters[i];
            if (entry.top <= boundaryLine + SCROLL_CHAPTER_GAP_TOLERANCE_PX) {
                active = entry;
            } else {
                break;
            }
        }
        if (active.chapterIndex === this.currentChapterIndex && this.activeSection === active.section) return;
        this.currentChapterIndex = active.chapterIndex;
        this.activeSection = active.section;
        this.scrollLayout.setActiveChapter(active.chapterIndex, active.section, true);
        this.lastReportedPercent = 0;
        const url = getMetadata().chapterUrls[active.chapterIndex];
        if (url && typeof window !== 'undefined' && window.history?.replaceState) {
            window.history.replaceState(null, '', url);
        }
        this.syncHighlightsForSection(active.section, active.chapterIndex);
        Bridge.notifyChapterActivated(active.chapterIndex);
        this.checkScrollState(true);
        this.captureReadingAnchor(this.scrollLayout.getLastVisibleBlockIndex());
    }

    private maybePreloadNextScrollChapter(offset: number): void {
        if (this.scrollChapters.length === 0) return;
        const meta = getMetadata();
        const lastEntry = this.scrollChapters[this.scrollChapters.length - 1];
        const nextIndex = lastEntry.chapterIndex + 1;
        if (nextIndex < meta.minChapterIndex || nextIndex >= meta.totalChapters) return;
        if (this.scrollChapters.some((entry) => entry.chapterIndex === nextIndex)) return;
        if (this.seamlessFailedChapterIndex === nextIndex && this.seamlessFailedDirection === 'next') return;
        if (this.seamlessNextLoadPromise && this.seamlessNextLoadIndex === nextIndex) return;

        const viewportExtent = this.scrollLayout.getCachedViewportExtent();
        const remaining = lastEntry.top + lastEntry.height - offset;
        let shouldPreload = remaining <= viewportExtent * SCROLL_PRELOAD_SCREENS;
        if (!shouldPreload && isAutoScrollEnabled()) {
            const speed = getAutoScrollSpeedPxPerSecond();
            if (speed > 0 && remaining / speed <= SCROLL_PRELOAD_SECONDS) {
                shouldPreload = true;
            }
        }
        if (!shouldPreload) return;

        const cached = this.cache.get(nextIndex);
        if (cached) {
            this.tryAppendScrollChapter(nextIndex, cached);
            return;
        }
        void this.ensureNextScrollChapterLoaded(nextIndex);
    }

    private maybePreloadPreviousScrollChapter(offset: number): void {
        if (this.scrollChapters.length === 0 || isAutoScrollDriving()) return;
        const meta = getMetadata();
        const firstEntry = this.scrollChapters[0];
        const prevIndex = firstEntry.chapterIndex - 1;
        if (prevIndex < meta.minChapterIndex || prevIndex >= meta.totalChapters) return;
        if (this.scrollChapters.some((entry) => entry.chapterIndex === prevIndex)) return;
        if (prevIndex === this.lastRecycledLeadingChapterIndex) return;
        if (this.seamlessFailedChapterIndex === prevIndex && this.seamlessFailedDirection === 'prev') return;
        if (this.seamlessPrevLoadPromise && this.seamlessPrevLoadIndex === prevIndex) return;

        const viewportExtent = this.scrollLayout.getCachedViewportExtent();
        const remaining = offset - firstEntry.top;
        if (remaining > viewportExtent * SCROLL_PRELOAD_SCREENS) return;

        const cached = this.cache.get(prevIndex);
        if (cached) {
            this.tryPrependScrollChapter(prevIndex, cached);
            return;
        }
        void this.ensurePreviousScrollChapterLoaded(prevIndex);
    }

    private ensureNextScrollChapterLoaded(nextIndex: number): Promise<void> {
        if (this.seamlessNextLoadPromise && this.seamlessNextLoadIndex === nextIndex) {
            return this.seamlessNextLoadPromise;
        }
        const meta = getMetadata();
        if (nextIndex < meta.minChapterIndex || nextIndex >= meta.totalChapters) return Promise.resolve();
        if (this.scrollChapters.some((entry) => entry.chapterIndex === nextIndex)) return Promise.resolve();
        const generation = this.seamlessGeneration;
        const epoch = this.stageEpoch;
        const url = meta.chapterUrls[nextIndex] ?? undefined;
        this.seamlessNextLoadIndex = nextIndex;
        const promise = this.cache.loadChapter(nextIndex, url)
            .then((bundle) => {
                if (generation !== this.seamlessGeneration || epoch !== this.stageEpoch) return;
                if (isPaged()) return;
                if (!bundle) {
                    throw new Error('Chapter bundle load failed');
                }
                this.tryAppendScrollChapter(nextIndex, bundle);
            })
            .catch((err: unknown) => {
                if (generation !== this.seamlessGeneration || epoch !== this.stageEpoch) return;
                this.handleSeamlessChapterLoadFailure(nextIndex, 'next', err);
            })
            .finally(() => {
                if (this.seamlessNextLoadPromise === promise) {
                    this.seamlessNextLoadPromise = null;
                    this.seamlessNextLoadIndex = -1;
                }
            });
        this.seamlessNextLoadPromise = promise;
        return promise;
    }

    private ensurePreviousScrollChapterLoaded(prevIndex: number): Promise<void> {
        if (this.seamlessPrevLoadPromise && this.seamlessPrevLoadIndex === prevIndex) {
            return this.seamlessPrevLoadPromise;
        }
        const meta = getMetadata();
        if (prevIndex < meta.minChapterIndex || prevIndex >= meta.totalChapters) return Promise.resolve();
        if (this.scrollChapters.some((entry) => entry.chapterIndex === prevIndex)) return Promise.resolve();
        const generation = this.seamlessGeneration;
        const epoch = this.stageEpoch;
        const url = meta.chapterUrls[prevIndex] ?? undefined;
        this.seamlessPrevLoadIndex = prevIndex;
        const promise = this.cache.loadChapter(prevIndex, url)
            .then((bundle) => {
                if (generation !== this.seamlessGeneration || epoch !== this.stageEpoch) return;
                if (isPaged()) return;
                if (!bundle) {
                    throw new Error('Chapter bundle load failed');
                }
                this.tryPrependScrollChapter(prevIndex, bundle);
            })
            .catch((err: unknown) => {
                if (generation !== this.seamlessGeneration || epoch !== this.stageEpoch) return;
                this.handleSeamlessChapterLoadFailure(prevIndex, 'prev', err);
            })
            .finally(() => {
                if (this.seamlessPrevLoadPromise === promise) {
                    this.seamlessPrevLoadPromise = null;
                    this.seamlessPrevLoadIndex = -1;
                }
            });
        this.seamlessPrevLoadPromise = promise;
        return promise;
    }

    private prepareScrollChapterSection(section: HTMLElement, bundle: ChapterBundlePayload): void {
        unwrapMultiImagePages(section);
        section.style.transform = '';
        section.style.opacity = '1';
        if (bundle.isFixedLayout && bundle.viewportWidth && bundle.viewportHeight) {
            section.classList?.add('mr-fixed-layout');
            section.setAttribute('data-fixed-width', `${bundle.viewportWidth}`);
            section.setAttribute('data-fixed-height', `${bundle.viewportHeight}`);
            this.updateFixedLayoutScale(section);
        } else {
            annotateSectionIfEnabled(section, readerStore.getState().typography.styleClasses);
        }
    }

    private tryAppendScrollChapter(nextIndex: number, bundle: ChapterBundlePayload): void {
        if (isPaged() || !this.isStageSettled()) return;
        if (this.scrollChapters.some((entry) => entry.chapterIndex === nextIndex)) return;
        if (this.scrollChapters.length >= MAX_MOUNTED_SCROLL_CHAPTERS) {
            const offset = this.scrollLayout.getCurrentLogicalOffset();
            this.recycleOffscreenScrollChapters(offset, 2);
            if (this.scrollChapters.length >= MAX_MOUNTED_SCROLL_CHAPTERS) {
                const viewportExtent = this.scrollLayout.getCachedViewportExtent();
                const lastEntry = this.scrollChapters[this.scrollChapters.length - 1];
                const needsMoreContent = lastEntry.top + lastEntry.height - offset <= viewportExtent;
                if (!needsMoreContent) return;
            }
        }
        const section = this.cache.takePreparedSection(nextIndex) ?? parseChapterSection(bundle, nextIndex);
        if (!section) {
            this.handleSeamlessChapterLoadFailure(nextIndex, 'next', new Error('Chapter section parse failed'));
            return;
        }
        this.prepareScrollChapterSection(section, bundle);
        this.applyScrollChapterAssets(nextIndex, bundle.externalCssUrls, bundle.inlineCss);
        document.body.appendChild(section);
        const entry: ScrollChapterEntry = {
            chapterIndex: nextIndex,
            section,
            bundle,
            top: 0,
            height: 0
        };
        this.scrollChapters.push(entry);
        this.syncScrollBodyClasses();
        this.observeScrollSection(section);
        this.observeSectionImages(section);
        this.syncHighlightsForSection(this.activeSection, this.currentChapterIndex);
        this.recomputeScrollChapterBoundaries();
        this.lastSeamlessOffset = this.scrollLayout.getCurrentLogicalOffset();
        notifyAutoScrollContentExtended();
        this.clearSeamlessFailureIfMatches(nextIndex, 'next');
        this.checkScrollState();
    }

    private tryPrependScrollChapter(prevIndex: number, bundle: ChapterBundlePayload): void {
        if (isPaged() || !this.isStageSettled()) return;
        if (this.scrollChapters.some((entry) => entry.chapterIndex === prevIndex)) return;
        if (this.scrollChapters.length >= MAX_MOUNTED_SCROLL_CHAPTERS) {
            const offset = this.scrollLayout.getCurrentLogicalOffset();
            this.recycleOffscreenScrollChapters(offset, 2);
            if (this.scrollChapters.length >= MAX_MOUNTED_SCROLL_CHAPTERS) {
                const viewportExtent = this.scrollLayout.getCachedViewportExtent();
                const first = this.scrollChapters[0];
                const needsMoreContent = offset - first.top <= viewportExtent;
                if (!needsMoreContent) return;
            }
        }
        const firstEntry = this.scrollChapters[0];
        if (!firstEntry) return;
        const section = this.cache.takePreparedSection(prevIndex) ?? parseChapterSection(bundle, prevIndex);
        if (!section) {
            this.handleSeamlessChapterLoadFailure(prevIndex, 'prev', new Error('Chapter section parse failed'));
            return;
        }
        const oldFirstTop = firstEntry.top;
        const oldOffset = this.scrollLayout.getCurrentLogicalOffset();
        this.prepareScrollChapterSection(section, bundle);
        this.applyScrollChapterAssets(prevIndex, bundle.externalCssUrls, bundle.inlineCss);
        document.body.insertBefore(section, firstEntry.section);
        const entry: ScrollChapterEntry = {
            chapterIndex: prevIndex,
            section,
            bundle,
            top: 0,
            height: 0
        };
        this.scrollChapters.unshift(entry);
        this.syncScrollBodyClasses();
        this.observeScrollSection(section);
        this.observeSectionImages(section);
        this.syncHighlightsForSection(this.activeSection, this.currentChapterIndex);
        this.recomputeScrollChapterBoundaries();
        const delta = firstEntry.top - oldFirstTop;
        if (Math.abs(delta) > 0.5) {
            const newOffset = Math.max(0, oldOffset + delta);
            this.scrollLayout.setLogicalOffsetInstant(newOffset, false);
            if (isAutoScrollEnabled()) shiftAutoScrollOffset(delta);
            invalidateAutoScrollMetrics();
            this.scrollLayout.updateMetrics();
            this.lastSeamlessOffset = newOffset;
        }
        if (prevIndex === this.lastRecycledLeadingChapterIndex) {
            this.lastRecycledLeadingChapterIndex = -1;
        }
        this.clearSeamlessFailureIfMatches(prevIndex, 'prev');
        this.checkScrollState();
    }

    private handleSeamlessChapterLoadFailure(
        chapterIndex: number,
        direction: 'next' | 'prev',
        error: unknown
    ): void {
        if (isPaged()) return;
        this.seamlessFailedChapterIndex = chapterIndex;
        this.seamlessFailedDirection = direction;
        const message = error instanceof Error ? error.message : String(error);
        this.showSeamlessRetryBanner(chapterIndex, direction, message);
        if (isAutoScrollEnabled() && !isAutoScrollPaused()) {
            const offset = getAutoScrollOffset();
            const maxOffset = this.scrollLayout.getMetrics().maxScroll;
            if (offset >= maxOffset - 1) {
                this.seamlessPausedForError = true;
                pauseAutoScrollForChapterError();
            }
        }
    }

    private clearSeamlessFailureIfMatches(chapterIndex: number, direction: 'next' | 'prev'): void {
        if (this.seamlessFailedChapterIndex !== chapterIndex || this.seamlessFailedDirection !== direction) return;
        this.seamlessFailedChapterIndex = -1;
        this.hideSeamlessRetryBanner();
        if (this.seamlessPausedForError) {
            this.seamlessPausedForError = false;
            if (isAutoScrollEnabled() && isAutoScrollPaused()) {
                resumeAutoScrollAfterError();
            }
        }
    }

    private showSeamlessRetryBanner(chapterIndex: number, direction: 'next' | 'prev', message: string): void {
        if (typeof document === 'undefined' || !document.body) return;
        if (!this.seamlessRetryBanner) {
            const banner = document.createElement('div');
            banner.setAttribute('data-mr-retry-banner', 'true');
            banner.style.cssText = [
                'position:fixed',
                'left:50%',
                'bottom:96px',
                'transform:translateX(-50%)',
                'z-index:2147483646',
                'display:flex',
                'align-items:center',
                'gap:12px',
                'padding:10px 16px',
                'border-radius:16px',
                'background:var(--reader-bg, #ffffff)',
                'color:var(--reader-fg, #111111)',
                'border:1px solid color-mix(in srgb, var(--reader-fg, #111111) 20%, transparent)',
                'box-shadow:0 4px 16px rgba(0,0,0,0.18)',
                'font-size:14px',
                'line-height:1.4',
                'max-width:calc(100vw - 32px)',
                'box-sizing:border-box'
            ].join(';');
            const text = document.createElement('span');
            text.setAttribute('data-mr-retry-text', 'true');
            const button = document.createElement('button');
            button.setAttribute('type', 'button');
            button.setAttribute('data-mr-retry-button', 'true');
            button.textContent = '重试';
            button.style.cssText = [
                'border:none',
                'border-radius:999px',
                'padding:6px 14px',
                'background:var(--reader-fg, #111111)',
                'color:var(--reader-bg, #ffffff)',
                'font-size:14px',
                'font-weight:600',
                'cursor:pointer'
            ].join(';');
            const retry = (event: Event) => {
                event.preventDefault();
                event.stopPropagation();
                this.retrySeamlessChapter();
            };
            button.addEventListener('click', retry);
            button.addEventListener('touchend', retry, { passive: false });
            banner.appendChild(text);
            banner.appendChild(button);
            document.body.appendChild(banner);
            this.seamlessRetryBanner = banner;
            this.seamlessRetryTextEl = text;
        }
        const label = direction === 'next' ? '下一章加载失败' : '上一章加载失败';
        if (this.seamlessRetryTextEl) {
            this.seamlessRetryTextEl.textContent = `${label} · 点击重试`;
        }
        this.seamlessRetryBanner.setAttribute('data-mr-retry-chapter', `${chapterIndex}`);
        this.seamlessRetryBanner.setAttribute('data-mr-retry-direction', direction);
        this.seamlessRetryBanner.setAttribute('title', message);
    }

    private hideSeamlessRetryBanner(): void {
        this.seamlessRetryBanner?.remove();
        this.seamlessRetryBanner = null;
        this.seamlessRetryTextEl = null;
    }

    private retrySeamlessChapter(): void {
        if (this.seamlessRetryInFlight) return;
        const chapterIndex = this.seamlessFailedChapterIndex;
        const direction = this.seamlessFailedDirection;
        if (chapterIndex < 0) return;
        this.seamlessRetryInFlight = true;
        const clear = () => {
            this.seamlessRetryInFlight = false;
        };
        if (direction === 'next') {
            void this.ensureNextScrollChapterLoaded(chapterIndex).finally(clear);
        } else {
            void this.ensurePreviousScrollChapterLoaded(chapterIndex).finally(clear);
        }
    }

    private handleAutoScrollDocumentEnd(): void {
        if (isPaged() || this.scrollChapters.length === 0) {
            finishAutoScrollAtEnd();
            return;
        }
        const meta = getMetadata();
        const lastEntry = this.scrollChapters[this.scrollChapters.length - 1];
        const nextIndex = lastEntry.chapterIndex + 1;
        if (nextIndex >= meta.totalChapters) {
            finishAutoScrollAtEnd();
            return;
        }
        if (this.seamlessFailedChapterIndex === nextIndex && this.seamlessFailedDirection === 'next') {
            this.seamlessPausedForError = true;
            pauseAutoScrollForChapterError();
            this.showSeamlessRetryBanner(nextIndex, 'next', '');
            return;
        }
        const cached = this.cache.get(nextIndex);
        if (cached) {
            this.tryAppendScrollChapter(nextIndex, cached);
            return;
        }
        void this.ensureNextScrollChapterLoaded(nextIndex);
    }

    private recycleOffscreenScrollChapters(offset: number, keepCount: number): boolean {
        if (isPaged() || this.scrollChapters.length <= keepCount) return false;
        const viewportExtent = this.scrollLayout.getCachedViewportExtent();
        let removedLeading = false;
        while (this.scrollChapters.length > keepCount) {
            const first = this.scrollChapters[0];
            if (first.chapterIndex === this.currentChapterIndex) break;
            if (first.top + first.height > offset + SCROLL_CHAPTER_GAP_TOLERANCE_PX) break;
            this.removeLeadingScrollChapter(first, offset);
            removedLeading = true;
            offset = this.scrollLayout.getCurrentLogicalOffset();
        }
        while (this.scrollChapters.length > keepCount) {
            const last = this.scrollChapters[this.scrollChapters.length - 1];
            if (last.chapterIndex === this.currentChapterIndex) break;
            if (last.top < offset + viewportExtent - SCROLL_CHAPTER_GAP_TOLERANCE_PX) break;
            this.removeTrailingScrollChapter(last);
        }
        return removedLeading;
    }

    private removeLeadingScrollChapter(entry: ScrollChapterEntry, offset: number): void {
        const index = this.scrollChapters.indexOf(entry);
        if (index < 0) return;
        const nextEntry = this.scrollChapters[index + 1] ?? null;
        const oldNextTop = nextEntry ? nextEntry.top : entry.top + entry.height;
        this.detachScrollChapter(entry);
        this.scrollChapters.splice(index, 1);
        this.syncScrollBodyClasses();
        this.syncHighlightsForSection(this.activeSection, this.currentChapterIndex);
        if (!nextEntry) {
            this.updateScrollLayoutBoundaries();
            return;
        }
        const offsetAfterRemoval = this.scrollLayout.readDocumentLogicalOffset();
        const newNextTop = this.measureSectionLogicalTop(nextEntry.section, offsetAfterRemoval);
        const delta = newNextTop - oldNextTop;
        for (const item of this.scrollChapters) {
            item.top += delta;
        }
        const newOffset = Math.max(0, offset + delta);
        this.scrollLayout.setLogicalOffsetInstant(newOffset, false);
        if (isAutoScrollEnabled()) shiftAutoScrollOffset(delta);
        invalidateAutoScrollMetrics();
        this.updateScrollLayoutBoundaries();
        this.lastRecycledLeadingChapterIndex = entry.chapterIndex;
        this.lastSeamlessOffset = newOffset;
    }

    private removeTrailingScrollChapter(entry: ScrollChapterEntry): void {
        const index = this.scrollChapters.indexOf(entry);
        if (index < 0) return;
        this.detachScrollChapter(entry);
        this.scrollChapters.splice(index, 1);
        this.syncScrollBodyClasses();
        this.syncHighlightsForSection(this.activeSection, this.currentChapterIndex);
        invalidateAutoScrollMetrics();
        this.updateScrollLayoutBoundaries();
    }

    private detachScrollChapter(entry: ScrollChapterEntry): void {
        this.cleanupSectionImages(entry.section);
        this.unobserveScrollSection(entry.section);
        this.removeScrollChapterAssets(entry.chapterIndex);
        entry.section.remove();
    }

    private applyScrollChapterAssets(
        chapterIndex: number,
        externalCssUrls: readonly string[],
        inlineCss: string
    ): void {
        if (typeof document === 'undefined' || !document.head) return;
        const chapterStyleEl = document.getElementById('mr-chapter-style') as HTMLStyleElement | null;
        for (const href of externalCssUrls) {
            if (!href) continue;
            let entry = this.scrollExternalCssRefs.get(href);
            if (!entry) {
                const link = document.createElement('link');
                link.setAttribute('rel', 'stylesheet');
                link.setAttribute('href', href);
                link.setAttribute('data-mr-chapter-css', 'true');
                link.addEventListener?.('load', this.onExternalAssetSettled, { once: true });
                if (chapterStyleEl && chapterStyleEl.parentNode === document.head && typeof document.head.insertBefore === 'function') {
                    document.head.insertBefore(link, chapterStyleEl);
                } else {
                    document.head.appendChild(link);
                }
                entry = { link, chapters: new Set<number>() };
                this.scrollExternalCssRefs.set(href, entry);
            }
            entry.chapters.add(chapterIndex);
        }
        let styleEl = this.scrollInlineStyles.get(chapterIndex);
        if (inlineCss) {
            if (!styleEl) {
                styleEl = document.createElement('style');
                styleEl.setAttribute('data-mr-chapter-css-for', `${chapterIndex}`);
                document.head.appendChild(styleEl);
                this.scrollInlineStyles.set(chapterIndex, styleEl);
            }
            styleEl.textContent = inlineCss;
        } else if (styleEl) {
            styleEl.remove();
            this.scrollInlineStyles.delete(chapterIndex);
        }
    }

    private removeScrollChapterAssets(chapterIndex: number): void {
        const styleEl = this.scrollInlineStyles.get(chapterIndex);
        if (styleEl) {
            styleEl.remove();
            this.scrollInlineStyles.delete(chapterIndex);
        }
        for (const [href, entry] of Array.from(this.scrollExternalCssRefs.entries())) {
            if (!entry.chapters.delete(chapterIndex)) continue;
            if (entry.chapters.size === 0) {
                entry.link.remove();
                this.scrollExternalCssRefs.delete(href);
            }
        }
    }

    private clearScrollChapterAssets(): void {
        for (const styleEl of this.scrollInlineStyles.values()) {
            styleEl.remove();
        }
        this.scrollInlineStyles.clear();
        for (const entry of this.scrollExternalCssRefs.values()) {
            entry.link.remove();
        }
        this.scrollExternalCssRefs.clear();
    }

    private ensureSectionResizeObserver(): ResizeObserver | null {
        if (typeof ResizeObserver === 'undefined') return null;
        if (!this.sectionResizeObserver) {
            this.sectionResizeObserver = new ResizeObserver((entries) => {
                const entry = entries[entries.length - 1];
                if (!entry) return;
                const target = (entry.target as HTMLElement | undefined) ?? this.observedSection;
                if (!target) return;
                const nextExtent = isVerticalWriting()
                    ? entry.contentRect.width
                    : entry.contentRect.height;
                if (nextExtent <= 0) return;
                const prevExtent = this.observedSectionExtents.get(target) ?? 0;
                this.observedSectionExtents.set(target, nextExtent);
                if (prevExtent > 0 && Math.abs(nextExtent - prevExtent) <= 1) return;
                if (!this.isStageSettled() || isPaged() || this.reanchorPending) return;
                if (this.scrollChapters.length > 1 && this.scrollChapters.some((item) => item.section === target)) {
                    this.handleScrollContentResized(target);
                } else {
                    this.onResizeDebounced();
                }
            });
        }
        return this.sectionResizeObserver;
    }

    private observeScrollSection(section: HTMLElement): void {
        const observer = this.ensureSectionResizeObserver();
        if (!observer) return;
        if (!this.observedSectionExtents.has(section)) {
            this.observedSectionExtents.set(section, 0);
        }
        observer.observe(section);
    }

    private unobserveScrollSection(section: HTMLElement): void {
        this.observedSectionExtents.delete(section);
        if (this.sectionResizeObserver && typeof this.sectionResizeObserver.unobserve === 'function') {
            this.sectionResizeObserver.unobserve(section);
        }
    }

    private clearObservedSections(): void {
        for (const section of Array.from(this.observedSectionExtents.keys())) {
            if (this.sectionResizeObserver && typeof this.sectionResizeObserver.unobserve === 'function') {
                this.sectionResizeObserver.unobserve(section);
            }
        }
        this.observedSectionExtents.clear();
        this.observedSection = null;
    }

    private observeSectionImages(section: HTMLElement): void {
        if (this.observedImages.has(section)) return;
        const imgs = Array.from(section.querySelectorAll<HTMLImageElement>('img'));
        if (imgs.length === 0) {
            this.observedImages.set(section, []);
            return;
        }
        const offset = this.scrollLayout.readDocumentLogicalOffset();
        const viewportWidth = isVerticalWriting() ? getViewportWidth() : 0;
        const observed: ObservedImage[] = [];
        for (const img of imgs) {
            const rect = img.getBoundingClientRect();
            const top = isVerticalWriting() ? offset + (viewportWidth - rect.right) : offset + rect.top;
            const height = isVerticalWriting() ? rect.width : rect.height;
            const item: ObservedImage = {
                img,
                lastTop: top,
                lastHeight: height,
                cleanup: () => {}
            };
            const onLoad = () => this.handleScrollImageLoaded(section, item);
            const onError = () => this.handleScrollImageLoaded(section, item);
            img.addEventListener('load', onLoad, { once: true });
            img.addEventListener('error', onError, { once: true });
            item.cleanup = () => {
                img.removeEventListener('load', onLoad);
                img.removeEventListener('error', onError);
            };
            observed.push(item);
        }
        this.observedImages.set(section, observed);
    }

    private handleScrollImageLoaded(section: HTMLElement, item: ObservedImage): void {
        if (!this.isStageSettled() || isPaged()) return;
        if (!this.scrollChapters.some((entry) => entry.section === section)) return;
        const offset = this.scrollLayout.readDocumentLogicalOffset();
        const rect = item.img.getBoundingClientRect();
        const viewportWidth = isVerticalWriting() ? getViewportWidth() : 0;
        const newTop = isVerticalWriting() ? offset + (viewportWidth - rect.right) : offset + rect.top;
        const newHeight = isVerticalWriting() ? rect.width : rect.height;
        const oldTop = item.lastTop;
        const delta = newHeight - item.lastHeight;
        item.lastTop = newTop;
        item.lastHeight = newHeight;
        if (Math.abs(delta) <= 0.5) return;
        const viewportExtent = this.scrollLayout.getCachedViewportExtent();
        const readingOffset = this.scrollLayout.getCurrentLogicalOffset();
        if (oldTop < readingOffset + viewportExtent * 0.5) {
            const newOffset = Math.max(0, offset + delta);
            this.scrollLayout.setLogicalOffsetInstant(newOffset, false);
            if (isAutoScrollEnabled()) shiftAutoScrollOffset(delta);
            invalidateAutoScrollMetrics();
        }
        this.recomputeScrollChapterBoundaries();
        this.lastSeamlessOffset = this.scrollLayout.getCurrentLogicalOffset();
        this.handleSeamlessScrollTick(this.scrollLayout.getCurrentLogicalOffset());
        this.checkScrollState();
    }

    private cleanupSectionImages(section: HTMLElement): void {
        const observed = this.observedImages.get(section);
        if (!observed) return;
        for (const item of observed) {
            item.cleanup();
        }
        this.observedImages.delete(section);
    }

    private clearObservedImages(): void {
        for (const observed of this.observedImages.values()) {
            for (const item of observed) {
                item.cleanup();
            }
        }
        this.observedImages.clear();
    }

    private handleScrollContentResized(section: HTMLElement): void {
        if (!this.isStageSettled() || isPaged()) return;
        if (!this.scrollChapters.some((entry) => entry.section === section)) return;
        const wasDriving = isAutoScrollDriving();
        const activeEntry = this.getScrollChapterEntry(this.currentChapterIndex);
        const oldActiveTop = activeEntry?.top ?? 0;
        this.recomputeScrollChapterBoundaries();
        if (activeEntry && section !== activeEntry.section) {
            const delta = activeEntry.top - oldActiveTop;
            if (Math.abs(delta) > 0.5) {
                const offset = this.scrollLayout.readDocumentLogicalOffset();
                this.scrollLayout.setLogicalOffsetInstant(Math.max(0, offset + delta), false);
                if (isAutoScrollEnabled()) shiftAutoScrollOffset(delta);
                invalidateAutoScrollMetrics();
                this.scrollLayout.updateMetrics();
            }
        }
        if (!wasDriving) {
            this.restoreReadingAnchor();
        }
        this.lastSeamlessOffset = this.scrollLayout.getCurrentLogicalOffset();
        invalidateAutoScrollMetrics();
        this.handleSeamlessScrollTick(this.scrollLayout.getCurrentLogicalOffset());
        this.checkScrollState();
    }

    private captureReadingAnchor(blockIndexOverride?: number): void {
        if (!this.isStageSettled() || isPaged() || this.scrollChapters.length === 0) return;
        const section = this.activeSection;
        if (!section) return;
        const blocks = this.scrollLayout.getCachedBlocks();
        const blockIndex = blockIndexOverride ?? this.scrollLayout.getVisibleBlockIndex(section);
        const block = blocks[blockIndex];
        if (!block) return;
        const rect = block.getBoundingClientRect();
        const viewportOffset = isVerticalWriting() ? (getViewportWidth() - rect.right) : rect.top;
        this.readingAnchor = {
            chapterIndex: this.currentChapterIndex,
            blockIndex,
            viewportOffset
        };
    }

    private scheduleReadingAnchorCapture(): void {
        if (this.seamlessAnchorCaptureTimer !== null) {
            clearTimeout(this.seamlessAnchorCaptureTimer);
        }
        this.seamlessAnchorCaptureTimer = setTimeout(() => {
            this.seamlessAnchorCaptureTimer = null;
            if (this.isStageSettled() && !isPaged() && !isAutoScrollDriving()) {
                this.captureReadingAnchor();
            }
        }, SCROLL_ANCHOR_CAPTURE_DELAY_MS);
    }

    private restoreReadingAnchor(): void {
        if (!this.isStageSettled() || isPaged() || isAutoScrollDriving()) return;
        const anchor = this.readingAnchor;
        if (!anchor || anchor.chapterIndex !== this.currentChapterIndex) return;
        const blocks = this.scrollLayout.getCachedBlocks();
        const block = blocks[anchor.blockIndex];
        if (!block) return;
        const offset = this.scrollLayout.readDocumentLogicalOffset();
        const rect = block.getBoundingClientRect();
        const logicalTop = isVerticalWriting()
            ? offset + (getViewportWidth() - rect.right)
            : offset + rect.top;
        const boundary = this.scrollLayout.getActiveChapterBoundary();
        const viewportExtent = this.scrollLayout.getCachedViewportExtent();
        const maxOffset = boundary
            ? boundary.top + Math.max(0, boundary.height - viewportExtent)
            : this.scrollLayout.getMetrics().maxScroll;
        const targetOffset = Math.min(maxOffset, Math.max(0, logicalTop - anchor.viewportOffset));
        if (Math.abs(targetOffset - offset) > 0.5) {
            this.scrollLayout.setLogicalOffsetInstant(targetOffset, true);
            this.lastSeamlessOffset = targetOffset;
        }
    }

    private applyChapterAssets(externalCssUrls: readonly string[], inlineCss: string): void {
        if (typeof document === 'undefined' || !document.head) return;

        const externalKey = externalCssUrls.join('\n');
        const chapterStyleEl = document.getElementById('mr-chapter-style') as HTMLStyleElement | null;

        if (externalKey !== this.lastExternalCssKey) {
            this.lastExternalCssKey = externalKey;
            document.head.querySelectorAll<HTMLLinkElement>('link[data-mr-chapter-css="true"]').forEach((link) => link.remove());

            for (let i = 0; i < externalCssUrls.length; i++) {
                const href = externalCssUrls[i];
                if (!href) continue;
                const link = document.createElement('link');
                link.setAttribute('rel', 'stylesheet');
                link.setAttribute('href', href);
                link.setAttribute('data-mr-chapter-css', 'true');
                link.addEventListener?.('load', this.onExternalAssetSettled, { once: true });
                if (chapterStyleEl && chapterStyleEl.parentNode === document.head && typeof document.head.insertBefore === 'function') {
                    document.head.insertBefore(link, chapterStyleEl);
                } else {
                    document.head.appendChild(link);
                }
            }
        }

        if (inlineCss !== this.lastInlineCss) {
            this.lastInlineCss = inlineCss;
            upsertHeadStyle('mr-chapter-style', inlineCss);
        }
    }

    private clearChapterAssets(): void {
        this.lastExternalCssKey = '';
        this.lastInlineCss = '';
        if (typeof document === 'undefined' || !document.head) return;
        if (typeof document.head.querySelectorAll === 'function') {
            document.head.querySelectorAll<HTMLLinkElement>('link[data-mr-chapter-css="true"]').forEach((link) => link.remove());
        }
        upsertHeadStyle('mr-chapter-style', '');
    }

    private mountChapterBundle(
        bundle: ChapterBundlePayload,
        chapterIndex: number
    ): { section: HTMLElement; bodyClasses: string[] } {
        this.resetSeamlessScrollState();
        if (isPaged()) {
            this.applyChapterAssets(bundle.externalCssUrls, bundle.inlineCss);
        } else {
            this.clearChapterAssets();
            this.applyScrollChapterAssets(chapterIndex, bundle.externalCssUrls, bundle.inlineCss);
        }

        const newSection = this.cache.takePreparedSection(chapterIndex) ?? parseChapterSection(bundle, chapterIndex)!;

        const existingSections = document.body.querySelectorAll<HTMLElement>('section.mr-chapter');
        if (existingSections.length > 0) {
            existingSections[0].replaceWith(newSection);
            for (let i = 1; i < existingSections.length; i++) {
                existingSections[i].remove();
            }
        } else {
            document.body.appendChild(newSection);
        }

        if (newSection) {
            if (bundle.isFixedLayout && bundle.viewportWidth && bundle.viewportHeight) {
                newSection.classList?.add('mr-fixed-layout');
                newSection.setAttribute('data-fixed-width', `${bundle.viewportWidth}`);
                newSection.setAttribute('data-fixed-height', `${bundle.viewportHeight}`);
                this.updateFixedLayoutScale(newSection);
            } else {
                annotateSectionIfEnabled(newSection, readerStore.getState().typography.styleClasses);
            }
        }

        this.activeSection = newSection;
        this.observeActiveSectionResize(newSection);
        if (!isPaged()) {
            this.scrollChapters = [{
                chapterIndex,
                section: newSection,
                bundle,
                top: 0,
                height: 0
            }];
            this.observeSectionImages(newSection);
            this.syncScrollBodyClasses();
        }
        return { section: newSection, bodyClasses: bundle.bodyClasses };
    }

    private async mountAndPositionSection(params: {
        bundle: ChapterBundlePayload;
        chapterIndex: number;
        url: string;
        epoch: number;
        toEnd: boolean;
        initialProgress: number;
        initialCharOffset?: number;
        targetImagePath?: string;
        targetAnchor?: string;
        direction?: 'next' | 'prev' | 'jump';
        playTransition: boolean;
        updateHistory: boolean;
    }): Promise<boolean> {
        const {
            bundle,
            chapterIndex,
            url,
            epoch,
            toEnd,
            initialProgress,
            initialCharOffset,
            targetImagePath,
            targetAnchor,
            direction = 'jump',
            playTransition,
            updateHistory
        } = params;

        clearSelection();
        const { section, bodyClasses } = this.mountChapterBundle(bundle, chapterIndex);
        const engine = this.getActiveLayoutEngine();
        const entry: StageEntry = {
            chapterIndex,
            section,
            newBodyClasses: bodyClasses,
            url
        };
        engine.mount(entry);
        this.currentChapterIndex = chapterIndex;
        this.lastReportedPercent = 0;
        this.markStageMounted(epoch);

        if (updateHistory && typeof window !== 'undefined' && window.history?.replaceState && url) {
            window.history.replaceState(null, '', url);
        }

        if (!isPaged()) {
            this.recomputeScrollChapterBoundaries();
        }

        const activeSearchAnchor = this.syncHighlightsForSection(section, chapterIndex);
        const hasExplicitTarget = toEnd ||
            activeSearchAnchor != null ||
            initialProgress > 0 ||
            (typeof initialCharOffset === 'number' && initialCharOffset >= 0) ||
            (typeof targetImagePath === 'string' && targetImagePath.length > 0) ||
            (typeof targetAnchor === 'string' && targetAnchor.length > 0);

        engine.scrollToChapter(section, toEnd, initialProgress, initialCharOffset, targetImagePath, activeSearchAnchor, targetAnchor);
        // 自动滚动续章时不做 transform/opacity 过渡：避免新建合成层与文档滚动叠加，
        // 新章首帧直接以不透明纸面呈现并继续匀速滚动；手动切章仍保留原过渡动画。
        if (playTransition && !isAutoScrollArmed()) {
            animateChapterTransition(section, direction, { verticalWriting: isVerticalWriting() }).catch((animErr) => {
                console.warn('[StageManager] chapter transition animation failed:', animErr);
            });
        }

        if (hasUnsizedMedia(section)) {
            await ensureImagesLoaded(section);
            if (epoch !== this.stageEpoch || this.currentChapterIndex !== chapterIndex) {
                return false;
            }
            const activeEngine = this.getActiveLayoutEngine();
            if (!isPaged()) {
                this.recomputeScrollChapterBoundaries();
            }
            activeEngine.updateMetrics(section);
            if (hasExplicitTarget || this.userInteractionEpoch !== epoch) {
                activeEngine.scrollToChapter(section, toEnd, initialProgress, initialCharOffset, targetImagePath, this.activeSearchAnchor, targetAnchor);
            }
        } else {
            warmSizedImagesAsync(section);
        }

        const frameActive = await this.waitForTransitionFrame(epoch);
        return frameActive && epoch === this.stageEpoch;
    }

    async navigate(options: NavigationOptions): Promise<void> {
        clearSelection();
        const {
            requestId,
            chapterIndex,
            url,
            direction = 'jump',
            toEnd = false,
            initialProgress = 0,
            initialCharOffset,
            targetImagePath,
            targetAnchor
        } = options;

        const meta = getMetadata();
        const resolvedChapter = Math.max(meta.minChapterIndex, chapterIndex);
        const currentHref = typeof window !== 'undefined' ? (window.location?.href || '') : '';
        const isSameChapter = this.hasMountedStage() && this.currentChapterIndex === resolvedChapter;
        const validUrl = (resolvedChapter >= 0 && resolvedChapter < meta.chapterUrls.length)
            ? meta.chapterUrls[resolvedChapter]
            : null;
        const effectiveUrl = url || validUrl || currentHref;

        if (isSameChapter && !toEnd && (effectiveUrl === currentHref || !url)) {
            return this.restoreProgress(initialProgress, initialCharOffset, requestId, resolvedChapter, targetImagePath, targetAnchor);
        }

        const wasMounted = this.hasMountedStage();
        let hasMounted = wasMounted;
        const epoch = this.beginTransition(requestId, wasMounted);

        try {
            const bundle = await this.cache.loadChapter(resolvedChapter, effectiveUrl);
            if (epoch !== this.stageEpoch) return;
            if (!bundle) {
                console.warn(`[StageManager] Failed to load chapter bundle for index: ${resolvedChapter}`);
                this.finishTransition(epoch, hasMounted);
                if (requestId && requestId > 0) {
                    this.notifyNavigationComplete(requestId, resolvedChapter, false, 'Chapter bundle load failed');
                }
                return;
            }

            hasMounted = true;
            const ready = await this.mountAndPositionSection({
                bundle,
                chapterIndex: resolvedChapter,
                url: effectiveUrl,
                epoch,
                toEnd,
                initialProgress,
                initialCharOffset,
                targetImagePath,
                targetAnchor,
                direction,
                playTransition: wasMounted,
                updateHistory: true
            });
            if (!ready) return;

            this.finishTransition(epoch, true);
            Bridge.notifyStageReady(resolvedChapter, meta.bookUuid);
            notifyAutoScrollChapterReady();
            this.notifyNavigationComplete(requestId, resolvedChapter, true);
            this.cache.scheduleWindowPreload(resolvedChapter);
            if (!isPaged()) {
                this.captureReadingAnchor();
            }
            if (this.activeTtsAnchor && this.ttsHighlightTarget?.autoScroll && this.ttsHighlightTarget.chapterIndex === resolvedChapter) {
                const ttsRect = this.activeTtsAnchor.getClientRect();
                if (ttsRect) {
                    this.getActiveLayoutEngine().ensureRectVisible?.(ttsRect, this.activeTtsAnchor.blockIndex, resolvedChapter);
                }
            }
            this.checkScrollState();
        } catch (err: any) {
            if (epoch !== this.stageEpoch) return;
            this.finishTransition(epoch, hasMounted);
            const errMsg = err?.message || String(err);
            console.error(`[StageManager] navigate failed for index: ${resolvedChapter}`, err);
            if (requestId && requestId > 0) {
                this.notifyNavigationComplete(requestId, resolvedChapter, false, errMsg);
            }
            throw err;
        }
    }

    async reloadCurrentChapter(): Promise<void> {
        this.cache.clear();
        if (!this.hasMountedStage() || this.currentChapterIndex < 0) return;
        clearSelection();
        const targetChapter = this.currentChapterIndex;
        const anchorBlockIndex = Math.max(0, this.getVisibleBlockIndex());
        const meta = getMetadata();
        const effectiveUrl = (targetChapter >= 0 && targetChapter < meta.chapterUrls.length)
            ? (meta.chapterUrls[targetChapter] || '')
            : '';

        const epoch = this.beginTransition(undefined, true);
        try {
            const bundle = await this.cache.loadChapter(targetChapter, effectiveUrl || undefined);
            if (epoch !== this.stageEpoch) return;
            if (!bundle) {
                this.finishTransition(epoch, true);
                return;
            }

            const ready = await this.mountAndPositionSection({
                bundle,
                chapterIndex: targetChapter,
                url: effectiveUrl,
                epoch,
                toEnd: false,
                initialProgress: 0,
                initialCharOffset: anchorBlockIndex,
                playTransition: false,
                updateHistory: false
            });
            if (!ready) return;

            this.finishTransition(epoch, true);
            this.cache.scheduleWindowPreload(targetChapter);
            this.checkScrollState();
        } catch (err) {
            if (epoch !== this.stageEpoch) return;
            this.finishTransition(epoch, true);
            console.warn(`[StageManager] reloadCurrentChapter failed for index: ${targetChapter}`, err);
        }
    }

    async restoreProgress(
        progress: number,
        blockIndex?: number,
        requestId?: number,
        chapterIndex?: number,
        targetImagePath?: string,
        targetAnchor?: string
    ): Promise<void> {
        clearSelection();
        const meta = getMetadata();
        const minIdx = meta.minChapterIndex;
        let targetChapter = (typeof chapterIndex === 'number' && !isNaN(chapterIndex) && chapterIndex >= minIdx)
            ? chapterIndex
            : this.currentChapterIndex;
        if (targetChapter < minIdx) targetChapter = minIdx;

        const wasMounted = this.hasMountedStage();
        const epoch = this.beginTransition(requestId, wasMounted);
        this.currentChapterIndex = targetChapter;
        const currentSection = this.resolveActiveSection(targetChapter);

        try {
            if (currentSection && hasUnsizedMedia(currentSection)) {
                await ensureImagesLoaded(currentSection);
                if (epoch !== this.stageEpoch) return;
            }

            const frameActive = await this.waitForTransitionFrame(epoch);
            if (!frameActive || epoch !== this.stageEpoch) return;

            const activeEngine = this.getActiveLayoutEngine();
            if (!isPaged()) {
                this.recomputeScrollChapterBoundaries();
            }
            activeEngine.updateMetrics(currentSection ?? undefined);
            const activeSearchAnchor = this.syncHighlightsForSection(currentSection, this.currentChapterIndex);
            this.finishTransition(epoch, wasMounted);
            activeEngine.restoreProgress(progress, blockIndex, this.currentChapterIndex, targetImagePath, activeSearchAnchor, targetAnchor);
            Bridge.notifyStageReady(this.currentChapterIndex, meta.bookUuid);
            notifyAutoScrollChapterReady();
            if (requestId && requestId > 0) {
                this.notifyNavigationComplete(requestId, this.currentChapterIndex, true);
            }
            if (!isPaged()) {
                this.captureReadingAnchor();
            }
            this.checkScrollState();
        } catch (err: any) {
            if (epoch !== this.stageEpoch) return;
            this.finishTransition(epoch, wasMounted);
            const errMsg = err?.message || String(err);
            console.error(`[StageManager] restoreProgress failed for index: ${this.currentChapterIndex}`, err);
            if (requestId && requestId > 0) {
                this.notifyNavigationComplete(requestId, this.currentChapterIndex, false, errMsg);
            }
            throw err;
        }
    }

    checkScrollState(immediate?: boolean): void {
        if (!this.isStageSettled()) return;
        this.getActiveLayoutEngine().checkScrollState(this.currentChapterIndex, immediate);
    }

    reportProgress(
        current: number,
        max: number,
        blockIndex?: number,
        section?: HTMLElement | null,
        chapterIndex?: number,
        immediate?: boolean
    ): void {
        const targetChapter = (typeof chapterIndex === 'number' && chapterIndex >= 0)
            ? chapterIndex
            : (this.currentChapterIndex >= 0 ? this.currentChapterIndex : undefined);
        this.getActiveLayoutEngine().reportProgress(current, max, blockIndex, section, targetChapter, immediate);
    }

    private buildTurnPageContext(fromX: number, velocity: number, instant: boolean, silent: boolean) {
        const { totalChapters, minChapterIndex } = getMetadata();
        return {
            currentChapterIndex: this.currentChapterIndex,
            minChapterIndex,
            totalChapters,
            scrollStepFraction: getScrollStepFraction(),
            scrollGuideLine: isScrollGuideLineEnabled(),
            fromX,
            velocity,
            instant,
            silent,
        };
    }

    turnNextPage(fromX: number = 0, velocity: number = 0, instant: boolean = false, silent: boolean = false): void {
        this.notifyUserInteraction();
        this.getActiveLayoutEngine().turnNextPage(this.buildTurnPageContext(fromX, velocity, instant, silent));
    }

    turnPrevPage(fromX: number = 0, velocity: number = 0, instant: boolean = false, silent: boolean = false): void {
        this.notifyUserInteraction();
        this.getActiveLayoutEngine().turnPrevPage(this.buildTurnPageContext(fromX, velocity, instant, silent));
    }

    dragFollow(dx: number): void {
        this.notifyUserInteraction();
        if (isPaged()) this.pagedLayout.dragFollow?.(dx);
    }

    cancelDrag(): void {
        if (isPaged()) this.pagedLayout.cancelDrag?.();
    }

    springBack(fromX: number): void {
        if (isPaged()) this.pagedLayout.springBack?.(fromX);
    }

    handleDragEnd(dx: number, duration: number): void {
        const gestureSpan = isVerticalWriting()
            ? getViewportWidth()
            : (isPaged() ? this.pagedLayout.getMetrics().step : getViewportWidth());
        const velocity = duration > 0 ? dx / duration : 0;
        const threshold = gestureSpan * 0.20;
        const sign = isRtlProgression() ? 1 : -1;
        const forwardDx = dx * sign;
        const forwardVel = velocity * sign;

        if ((forwardDx > threshold || forwardVel > 0.40) && forwardDx > 0) {
            if (usesNativePageTurnAnimation()) {
                Bridge.onPageTurnRequest(true, 0.5, 0.5);
            } else {
                this.turnNextPage(dx, Math.abs(velocity));
            }
        } else if ((forwardDx < -threshold || forwardVel < -0.40) && forwardDx < 0) {
            if (usesNativePageTurnAnimation()) {
                Bridge.onPageTurnRequest(false, 0.5, 0.5);
            } else {
                this.turnPrevPage(dx, Math.abs(velocity));
            }
        } else {
            this.springBack(dx);
        }
    }

    scrollToEnd(): void {
        if (isPaged()) {
            this.pagedLayout.scrollToEnd();
        } else {
            const epoch = this.stageEpoch;
            ensureImagesLoaded(document.body).then(() => {
                if (epoch !== this.stageEpoch || isPaged()) return;
                this.scrollLayout.scrollToEnd();
            }).catch(() => {});
        }
    }

    stopScroll(): void {
        this.scrollLayout.stopScroll();
        this.pagedLayout.cancelDrag?.();
    }

    onPageModeChanged(wasPaged?: boolean): void {
        clearSelection();
        this.cancelPendingReanchor();
        this.scrollLayout.clearScrollGuide();
        const currentIdx = this.getCurrentChapterIndex();
        const currentSection = this.resolveActiveSection(currentIdx);
        const currentEntry = this.getScrollChapterEntry(currentIdx);
        let currentBlockIndex = 0;
        if (currentSection) {
            const isPrevPaged = wasPaged ?? !isPaged();
            currentBlockIndex = (isPrevPaged ? this.pagedLayout : this.scrollLayout).getVisibleBlockIndex(currentSection);
            currentSection.style.transform = '';
        }
        const currentBundle = currentEntry?.bundle ?? this.cache.get(currentIdx) ?? {
            chapterIndex: currentIdx,
            externalCssUrls: [],
            inlineCss: '',
            bodyClasses: [],
            sectionHtml: ''
        };
        this.resetSeamlessScrollState();
        if (typeof document !== 'undefined' && document.body) {
            const sections = Array.from(document.body.querySelectorAll<HTMLElement>('section.mr-chapter'));
            for (const sec of sections) {
                if (sec !== currentSection) sec.remove();
            }
        }

        if (typeof window !== 'undefined' && typeof window.scrollTo === 'function') {
            window.scrollTo({ left: 0, top: 0, behavior: 'instant' });
        }

        if (currentSection) {
            if (isPaged()) {
                this.clearScrollChapterAssets();
                this.applyChapterAssets(currentBundle.externalCssUrls, currentBundle.inlineCss);
            } else {
                this.clearChapterAssets();
                this.applyScrollChapterAssets(currentIdx, currentBundle.externalCssUrls, currentBundle.inlineCss);
            }
            const engine = this.getActiveLayoutEngine();
            engine.markDirty();
            engine.mount({
                chapterIndex: currentIdx,
                section: currentSection,
                newBodyClasses: Array.from(currentSection.classList).filter(
                    (cls) => !cls.startsWith('mr-') && !LAYOUT_MANAGED_CLASSES.has(cls)
                )
            });
            this.observeActiveSectionResize(currentSection);
            if (!isPaged()) {
                this.scrollChapters = [{
                    chapterIndex: currentIdx,
                    section: currentSection,
                    bundle: currentBundle,
                    top: 0,
                    height: 0
                }];
                this.observeSectionImages(currentSection);
                this.syncScrollBodyClasses();
                this.recomputeScrollChapterBoundaries();
            }
            engine.restoreProgress(0, currentBlockIndex, currentIdx);
            if (!isPaged()) {
                this.captureReadingAnchor();
            }
        } else {
            this.cancelPendingRafs();
            this.stageEpoch += 1;
            this.phase = { kind: 'uninitialized' };
        }
    }

    resetStage(preserveCache: boolean = false): void {
        clearSelection();
        clearSearchHighlights();
        clearTtsHighlight();
        this.activeSearchAnchor = null;
        this.activeTtsAnchor = null;
        this.ttsHighlightTarget = null;
        this.activeSection = null;
        this.observeActiveSectionResize(null);
        this.resetSeamlessScrollState();
        this.stageEpoch += 1;
        this.cancelPendingRafs();
        this.scrollLayout.destroy();
        this.pagedLayout.cancelDrag?.();
        this.clearChapterAssets();
        if (preserveCache) {
            this.cache.cancelPendingWork();
        } else {
            this.cache.clear();
        }
        if (typeof document !== 'undefined' && document.body) {
            const sections = Array.from(document.body.querySelectorAll<HTMLElement>('section.mr-chapter'));
            if (preserveCache && this.currentChapterIndex >= 0 && sections.length > 0) {
                const activeSection = sections.find((sec) => sec.getAttribute('data-chapter-index') === String(this.currentChapterIndex)) ?? sections[0];
                activeSection.remove();
                this.cache.retainPreparedSection(this.currentChapterIndex, activeSection);
                for (const sec of sections) {
                    if (sec !== activeSection) sec.remove();
                }
            } else {
                sections.forEach((sec) => sec.remove());
            }
        }
        if (typeof window !== 'undefined' && typeof window.scrollTo === 'function') {
            window.scrollTo({ left: 0, top: 0, behavior: 'instant' });
        }
        this.phase = { kind: 'uninitialized' };
        this.currentChapterIndex = -1;
        this.lastReportedPercent = 0;
        this.lastAckRequestId = 0;
        this.activeRequestId = 0;
        this.userInteractionEpoch = 0;
    }

    destroy(): void {
        clearSelection();
        this.unsubscribeViewportResize?.();
        this.unsubscribeViewportResize = null;
        this.sectionResizeObserver?.disconnect();
        this.sectionResizeObserver = null;
        this.observedSection = null;
        this.observedSectionExtents.clear();
        setAutoScrollTickCallback(null);
        setAutoScrollEndCallback(null);
        setAutoScrollProgressCallback(null);
        if (typeof document !== 'undefined' && typeof document.fonts?.removeEventListener === 'function') {
            document.fonts.removeEventListener('loadingdone', this.onExternalAssetSettled);
        }
        if (typeof window !== 'undefined' && typeof window.removeEventListener === 'function') {
            window.removeEventListener('scroll', this.onScrollPassive);
            window.removeEventListener('wheel', this.onUserInteraction);
            window.removeEventListener('keydown', this.onUserInteraction);
        }
        this.resetStage();
    }
}

export const stageManager = new StageManager();

readerStore.subscribeKey('layout', (curr, prev) => {
    if (!stageManager.hasMountedStage()) return;
    if (
        (curr.mode === 'paged') !== (prev.mode === 'paged') ||
        curr.writingMode !== prev.writingMode ||
        curr.progression !== prev.progression ||
        (curr.mode === 'paged' && curr.columnMode !== prev.columnMode) ||
        (curr.mode === 'paged' && curr.columnTurnStep !== prev.columnTurnStep)
    ) {
        stageManager.onPageModeChanged(prev.mode === 'paged');
    } else if (curr.scrollStepFraction !== prev.scrollStepFraction) {
        stageManager.checkScrollState();
    } else if (curr.scrollGuideLine !== prev.scrollGuideLine && !curr.scrollGuideLine) {
        stageManager.scrollLayout.clearScrollGuide();
    }
});

readerStore.subscribeKey('typography', (curr) => {
    stageManager.onTypographyChanged(curr.styleClasses);
});
