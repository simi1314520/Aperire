import type { ChapterBundlePayload } from '../types';
import { LAYOUT_MANAGED_CLASSES } from '../types';
import type { StageEntry, LayoutEngine, ScrollProgressInfo } from './types';
import { PagedLayout } from './paged-layout';
import { ScrollLayout } from './scroll-layout';
import { ChapterCache, parseChapterSection } from './cache';
import { annotateSectionIfEnabled } from './blank-lines';
import { Bridge } from '../bridge';
import {
    invalidateAutoScrollMetrics,
    isAutoScrollArmed,
    isAutoScrollDriving,
    notifyAutoScrollChapterReady,
    setAutoScrollProgressCallback,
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
    type FrameHandle
} from '../utils';
import { animateChapterTransition } from '../motion';
import { clearSelection } from '../selection';
import {
    applySearchHighlightsToSection,
    clearSearchHighlights,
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
    private observedSectionExtent = 0;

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
                // 自动滚动中不触发下一章加载/预解析，暂停或关闭后再补上。
                if (nearEnd && info.chapterIndex >= 0 && !isAutoScrollArmed()) {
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

        // 自动滚动期间取消邻章预取/预解析；暂停或关闭后恢复当前章的邻章预取。
        subscribeAutoScrollActivity((armed) => {
            if (armed) {
                this.cache.cancelPendingWork();
                return;
            }
            if (!this.hasMountedStage()) return;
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
            this.checkScrollState();
        });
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
        this.sectionResizeObserver?.disconnect();
        this.observedSection = section;
        this.observedSectionExtent = 0;
        if (!section || typeof ResizeObserver === 'undefined') return;
        if (!this.sectionResizeObserver) {
            this.sectionResizeObserver = new ResizeObserver((entries) => {
                const entry = entries[entries.length - 1];
                if (!entry) return;
                const nextExtent = isVerticalWriting()
                    ? entry.contentRect.width
                    : entry.contentRect.height;
                if (nextExtent <= 0) return;
                const prevExtent = this.observedSectionExtent;
                this.observedSectionExtent = nextExtent;
                if (prevExtent > 0 && Math.abs(nextExtent - prevExtent) <= 1) return;
                if (!this.isStageSettled() || isPaged() || this.reanchorPending) return;
                this.onResizeDebounced();
            });
        }
        this.sectionResizeObserver.observe(section);
    }

    onTypographyChanged(styleClasses?: readonly string[]): void {
        const section = this.resolveActiveSection();
        if (section && styleClasses) {
            annotateSectionIfEnabled(section, styleClasses);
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

    setSearchHighlights(target: SearchHighlightTarget): void {
        this.searchHighlightTarget = target;
        if (!target.query.trim()) {
            clearSearchHighlights();
            this.activeSearchAnchor = null;
            return;
        }
        const chapterIdx = this.getCurrentChapterIndex();
        const currentSection = this.resolveActiveSection(chapterIdx);
        if (!currentSection) {
            clearSearchHighlights();
            this.activeSearchAnchor = null;
            return;
        }
        const cachedBlocks = this.getActiveLayoutEngine().getCachedBlocks();
        this.activeSearchAnchor = applySearchHighlightsToSection(currentSection, chapterIdx, target, cachedBlocks).activeAnchor;
    }

    setTtsHighlight(target: TtsHighlightTarget): void {
        if (target.chapterIndex < 0 || target.blockIndex < 0 || target.endOffset <= target.startOffset) {
            this.ttsHighlightTarget = null;
            this.activeTtsAnchor = null;
            clearTtsHighlight();
            return;
        }
        this.ttsHighlightTarget = target;
        const chapterIdx = this.getCurrentChapterIndex();
        const currentSection = this.resolveActiveSection(chapterIdx);
        if (!currentSection || chapterIdx !== target.chapterIndex) {
            clearTtsHighlight();
            this.activeTtsAnchor = null;
            return;
        }
        const cachedBlocks = this.getActiveLayoutEngine().getCachedBlocks();
        const anchor = applyTtsHighlightToSection(currentSection, chapterIdx, target, cachedBlocks);
        this.activeTtsAnchor = anchor;
        if (anchor && target.autoScroll && this.isStageSettled()) {
            const rect = anchor.getClientRect();
            if (rect) {
                this.getActiveLayoutEngine().ensureRectVisible?.(rect, anchor.blockIndex, chapterIdx);
            }
        }
    }

    private syncHighlightsForSection(section: HTMLElement | null | undefined, chapterIndex: number): SearchMatchAnchor | null {
        if (!section) {
            this.activeSearchAnchor = null;
            this.activeTtsAnchor = null;
            return null;
        }
        const cachedBlocks = this.getActiveLayoutEngine().getCachedBlocks();
        if (this.searchHighlightTarget?.query.trim()) {
            this.activeSearchAnchor = applySearchHighlightsToSection(
                section,
                chapterIndex,
                this.searchHighlightTarget,
                cachedBlocks
            ).activeAnchor;
        } else {
            this.activeSearchAnchor = null;
            clearSearchHighlights();
        }
        if (this.ttsHighlightTarget && this.ttsHighlightTarget.chapterIndex === chapterIndex) {
            this.activeTtsAnchor = applyTtsHighlightToSection(
                section,
                chapterIndex,
                this.ttsHighlightTarget,
                cachedBlocks
            );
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
        this.applyChapterAssets(bundle.externalCssUrls, bundle.inlineCss);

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
            activeEngine.updateMetrics(currentSection ?? undefined);
            const activeSearchAnchor = this.syncHighlightsForSection(currentSection, this.currentChapterIndex);
            this.finishTransition(epoch, wasMounted);
            activeEngine.restoreProgress(progress, blockIndex, this.currentChapterIndex, targetImagePath, activeSearchAnchor, targetAnchor);
            Bridge.notifyStageReady(this.currentChapterIndex, meta.bookUuid);
            notifyAutoScrollChapterReady();
            if (requestId && requestId > 0) {
                this.notifyNavigationComplete(requestId, this.currentChapterIndex, true);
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
        let currentBlockIndex = 0;
        if (currentSection) {
            const isPrevPaged = wasPaged ?? !isPaged();
            currentBlockIndex = (isPrevPaged ? this.pagedLayout : this.scrollLayout).getVisibleBlockIndex(currentSection);
            currentSection.style.transform = '';
        }

        if (typeof window !== 'undefined' && typeof window.scrollTo === 'function') {
            window.scrollTo({ left: 0, top: 0, behavior: 'instant' });
        }

        if (currentSection) {
            const engine = this.getActiveLayoutEngine();
            engine.markDirty();
            engine.mount({
                chapterIndex: currentIdx,
                section: currentSection,
                newBodyClasses: Array.from(currentSection.classList).filter(
                    (cls) => !cls.startsWith('mr-') && !LAYOUT_MANAGED_CLASSES.has(cls)
                )
            });
            engine.restoreProgress(0, currentBlockIndex, currentIdx);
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
            const sections = document.body.querySelectorAll<HTMLElement>('section.mr-chapter');
            if (preserveCache && this.currentChapterIndex >= 0 && sections.length > 0) {
                const activeSection = sections[0];
                activeSection.remove();
                this.cache.retainPreparedSection(this.currentChapterIndex, activeSection);
                for (let i = 1; i < sections.length; i++) {
                    sections[i].remove();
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
        this.observedSectionExtent = 0;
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
