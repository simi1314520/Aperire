import type { StageEntry, TurnPageContext, LayoutMetrics } from './types';
import { BaseLayoutEngine } from './layout-base';
import type { SearchMatchAnchor } from '../search-highlight';
import { JUMP_TO_END_SENTINEL, LAYOUT_MANAGED_CLASSES } from '../types';
import { SpringPhysicsTokens } from '../motion';
import {
    ReadZoneDimmer,
    mergeLineIntervals,
    resolveLogicalSpan,
    type LineInterval
} from './read-zone-dimmer';
import {
    DEFAULT_SCROLL_STEP_FRACTION,
    MAX_SCROLL_STEP_FRACTION,
    MIN_SCROLL_STEP_FRACTION,
    isVerticalWriting
} from '../store';
import {
    syncBodyClasses,
    resolveChapterIndexFromSection,
    findFirstVisibleBlock,
    findImageElementByPath,
    findAnchorElement,
    getElementFirstRect,
    getScrollY,
    getRtlScrollOffset,
    getViewportWidth,
    getViewportHeight,
    BLOCK_SELECTOR,
    type VisibleBlock
} from '../utils';
import { unwrapMultiImagePages } from './multi-image';
import {
    getAutoScrollOffset,
    isAutoScrollDriving,
    notifyAutoScrollExternalScroll
} from '../auto-scroll';

export { mergeLineIntervals, type LineInterval } from './read-zone-dimmer';

export interface ScrollChapterBoundary {
    chapterIndex: number;
    section: HTMLElement;
    top: number;
    height: number;
}

const SCROLL_GUIDE_MANUAL_DRIFT_PX = 2;
const LINE_BLOCK_SCAN_PADDING_PX = 36;
const MAX_LINE_SNAP_PX = 120;
const LINE_CUSHION_MAX_PX = 4;
const LINEAR_BLOCK_SCAN_LIMIT = 32;
const NON_TEXT_BLOCK_TAGS = new Set(['IMG', 'SVG', 'VIDEO', 'CANVAS', 'HR']);

export function alignOffsetWithLineIntervals(
    rawTarget: number,
    direction: 'next' | 'prev',
    baseOffset: number,
    rawStep: number,
    viewportExtent: number,
    intervals: readonly LineInterval[]
): number {
    if (intervals.length === 0) return rawTarget;

    const maxSnap = Math.min(MAX_LINE_SNAP_PX, Math.floor(viewportExtent * 0.25));
    const minProgress = Math.max(40, Math.round(rawStep * 0.5));
    const hitIndex = intervals.findIndex((item) => item.start < rawTarget && rawTarget < item.end);
    if (hitIndex < 0) return rawTarget;

    const hit = intervals[hitIndex];
    if (hit.end - hit.start > maxSnap) return rawTarget;

    if (direction === 'next') {
        const prevEnd = hitIndex > 0 ? intervals[hitIndex - 1].end : -Infinity;
        const cushion = hitIndex > 0
            ? Math.min(LINE_CUSHION_MAX_PX, Math.floor(Math.max(0, hit.start - prevEnd) / 2))
            : 2;
        const candidate = Math.max(0, Math.floor(hit.start) - cushion);
        return (candidate <= rawTarget && rawTarget - candidate <= maxSnap && candidate - baseOffset >= minProgress)
            ? candidate
            : rawTarget;
    }

    const nextStart = hitIndex + 1 < intervals.length ? intervals[hitIndex + 1].start : Infinity;
    const cushion = hitIndex + 1 < intervals.length
        ? Math.min(LINE_CUSHION_MAX_PX, Math.floor(Math.max(0, nextStart - hit.end) / 2))
        : 2;
    const candidate = Math.ceil(hit.end) + cushion;
    return (candidate >= rawTarget && candidate - rawTarget <= maxSnap && baseOffset - candidate >= minProgress)
        ? candidate
        : rawTarget;
}

function collectTextNodes(root: Node): Node[] {
    const result: Node[] = [];
    const stack: Node[] = [root];
    while (stack.length > 0) {
        const node = stack.pop()!;
        if (node.nodeType === 3) {
            if (node.nodeValue && node.nodeValue.trim().length > 0) {
                result.push(node);
            }
            continue;
        }
        const children = node.childNodes;
        if (children && children.length > 0) {
            for (let i = children.length - 1; i >= 0; i--) {
                stack.push(children[i]);
            }
        }
    }
    return result;
}

function locateBlockWindowStart(
    blocks: readonly HTMLElement[],
    windowStart: number,
    currentOffset: number,
    viewportWidth: number,
    vertical: boolean
): number {
    if (blocks.length <= LINEAR_BLOCK_SCAN_LIMIT) return 0;
    let lo = 0;
    let hi = blocks.length;
    while (lo < hi) {
        const mid = (lo + hi) >>> 1;
        const block = blocks[mid];
        const rect = typeof block?.getBoundingClientRect === 'function' ? block.getBoundingClientRect() : null;
        if (rect && (rect.width > 0 || rect.height > 0)) {
            const span = resolveLogicalSpan(rect, currentOffset, viewportWidth, vertical);
            if (span.end < windowStart) {
                lo = mid + 1;
                continue;
            }
        }
        hi = mid;
    }
    return Math.max(0, lo - 4);
}

function collectLineIntervalsNearOffset(
    blocks: readonly HTMLElement[],
    fallbackSection: HTMLElement | null,
    targetLogical: number,
    currentOffset: number,
    viewportWidth: number,
    vertical: boolean
): LineInterval[] {
    if (typeof document === 'undefined' || typeof document.createRange !== 'function') {
        return [];
    }

    const sourceBlocks: readonly HTMLElement[] = blocks.length > 0
        ? blocks
        : (fallbackSection ? [fallbackSection] : []);
    if (sourceBlocks.length === 0) return [];

    const windowStart = targetLogical - LINE_BLOCK_SCAN_PADDING_PX;
    const windowEnd = targetLogical + LINE_BLOCK_SCAN_PADDING_PX;
    const scanStartIdx = locateBlockWindowStart(sourceBlocks, windowStart, currentOffset, viewportWidth, vertical);
    const candidates: HTMLElement[] = [];
    let consecutivePastEnd = 0;

    for (let i = scanStartIdx; i < sourceBlocks.length; i++) {
        const block = sourceBlocks[i];
        if (!block || typeof block.getBoundingClientRect !== 'function') continue;
        if (NON_TEXT_BLOCK_TAGS.has(block.tagName?.toUpperCase?.() ?? '')) continue;
        const rect = block.getBoundingClientRect();
        if (!rect || (rect.width <= 0 && rect.height <= 0)) continue;
        const span = resolveLogicalSpan(rect, currentOffset, viewportWidth, vertical);
        if (span.end < windowStart) {
            consecutivePastEnd = 0;
            continue;
        }
        if (span.start > windowEnd) {
            if (++consecutivePastEnd >= 4) break;
            continue;
        }
        consecutivePastEnd = 0;
        candidates.push(block);
    }
    if (candidates.length === 0) return [];

    const leafCandidates = candidates.filter((block, idx) => {
        if (typeof block.contains !== 'function') return true;
        for (let j = 0; j < candidates.length; j++) {
            if (j !== idx && block.contains(candidates[j])) return false;
        }
        return true;
    });

    const range = document.createRange();
    if (!range || typeof range.selectNodeContents !== 'function' || typeof range.getClientRects !== 'function') {
        return [];
    }

    const rawIntervals: LineInterval[] = [];
    for (let i = 0; i < leafCandidates.length; i++) {
        const textNodes = collectTextNodes(leafCandidates[i]);
        for (let j = 0; j < textNodes.length; j++) {
            range.selectNodeContents(textNodes[j]);
            const rects = range.getClientRects();
            if (!rects) continue;
            for (let k = 0; k < rects.length; k++) {
                const rect = rects[k];
                if (!rect || rect.width <= 0 || rect.height <= 0) continue;
                rawIntervals.push(resolveLogicalSpan(rect, currentOffset, viewportWidth, vertical));
            }
        }
    }
    return mergeLineIntervals(rawIntervals);
}

function resolveScrollStepPx(viewportExtent: number, fraction: number): number {
    const safeFraction = Number.isFinite(fraction)
        ? Math.min(MAX_SCROLL_STEP_FRACTION, Math.max(MIN_SCROLL_STEP_FRACTION, fraction))
        : DEFAULT_SCROLL_STEP_FRACTION;
    return Math.max(150, Math.round(viewportExtent * safeFraction));
}

export function computeScrollPagination(
    currentOffset: number,
    totalExtent: number,
    viewportExtent: number
): { percent: number; currentPage: number; totalPages: number } {
    const safeViewport = Math.max(1, viewportExtent);
    const maxScroll = Math.max(0, totalExtent - safeViewport);
    const clamped = Math.min(maxScroll, Math.max(0, Number.isFinite(currentOffset) ? currentOffset : 0));
    const percent = maxScroll > 2 ? Math.min(1.0, Math.max(0.0, clamped / maxScroll)) : 0.0;
    const totalPages = Math.max(1, Math.ceil((totalExtent - 2) / safeViewport));
    const currentPage = totalPages <= 1
        ? 1
        : Math.min(totalPages, Math.max(1, Math.round(percent * (totalPages - 1)) + 1));

    return { percent, currentPage, totalPages };
}

export function findTopVisibleBlock(
    containerOrBlocks: HTMLElement | readonly HTMLElement[],
    vertical: boolean = isVerticalWriting(),
    viewportWidth: number = getViewportWidth()
): VisibleBlock | null {
    return findFirstVisibleBlock(
        containerOrBlocks,
        vertical ? (rect) => rect.left < viewportWidth - 120 : (rect) => rect.bottom > 120
    );
}

/**
 * ScrollLayout - 双轴单章连续滚动引擎
 * - 横排 (horizontal-tb)：沿 Y 轴上下滚动
 * - 竖排 (vertical-rl)：沿 X 轴 RTL 从右向左滚动（内部统一映射为非负逻辑位移 `[0, maxScroll]`）
 */
export class ScrollLayout extends BaseLayoutEngine {
    private virtualTargetOffset: number | null = null;
    private currentVelocity = 0;
    private scrollRafId = 0;
    private blocksSection: HTMLElement | null = null;
    private readonly readZoneDimmer = new ReadZoneDimmer();
    private chapterBoundaries: ScrollChapterBoundary[] = [];
    private activeChapterIndex = -1;

    private readLogicalOffset(): number {
        if (isVerticalWriting()) return getRtlScrollOffset();
        return getScrollY();
    }

    /** 读取真实文档滚动偏移（不依赖自动滚动时间线），供重排测量使用。 */
    readDocumentLogicalOffset(): number {
        return this.readLogicalOffset();
    }

    /** 当前逻辑偏移：自动滚动驱动时使用时间线偏移，避免读 scrollY。 */
    getCurrentLogicalOffset(): number {
        return isAutoScrollDriving() ? getAutoScrollOffset() : this.readLogicalOffset();
    }

    /** 缓存视口主轴尺寸，供逐帧跨章判定使用，不触发布局读取。 */
    getCachedViewportExtent(): number {
        const vertical = isVerticalWriting();
        const extent = vertical ? this.metrics.viewportWidth : this.metrics.viewportHeight;
        if (extent > 1) return extent;
        return vertical ? getViewportWidth() : getViewportHeight();
    }

    getCachedStep(): number {
        return this.metrics.step > 1 ? this.metrics.step : this.getCachedViewportExtent();
    }

    setChapterBoundaries(boundaries: readonly ScrollChapterBoundary[]): void {
        this.chapterBoundaries = boundaries.map((item) => ({ ...item }));
        this.markDirty();
    }

    clearChapterBoundaries(): void {
        this.chapterBoundaries = [];
        this.activeChapterIndex = -1;
        this.markDirty();
    }

    getChapterBoundaries(): readonly ScrollChapterBoundary[] {
        return this.chapterBoundaries;
    }

    getChapterBoundary(chapterIndex: number): ScrollChapterBoundary | null {
        if (this.chapterBoundaries.length === 0) return null;
        return this.chapterBoundaries.find((item) => item.chapterIndex === chapterIndex)
            ?? this.chapterBoundaries.find((item) => item.section === this.currentSection)
            ?? null;
    }

    getActiveChapterBoundary(): ScrollChapterBoundary | null {
        if (this.chapterBoundaries.length === 0) return null;
        return this.chapterBoundaries.find((item) => item.chapterIndex === this.activeChapterIndex)
            ?? this.chapterBoundaries.find((item) => item.section === this.currentSection)
            ?? null;
    }

    setActiveChapter(chapterIndex: number, section: HTMLElement, computeVisibleBlock: boolean = true): void {
        this.activeChapterIndex = chapterIndex;
        this.currentSection = section;
        if (this.blocksSection !== section) {
            this.cachedBlocks = Array.from(section.querySelectorAll<HTMLElement>(BLOCK_SELECTOR));
            this.blocksSection = section;
        }
        this.resetSnippetCache();
        this.lastVisibleBlockIndex = computeVisibleBlock ? this.getVisibleBlockIndex(section) : 0;
    }

    private applyLogicalOffsetInstant(offset: number): void {
        if (isVerticalWriting()) {
            window.scrollTo({ left: offset === 0 ? 0 : -offset, top: 0, behavior: 'instant' });
        } else {
            window.scrollTo({ top: offset, behavior: 'instant' });
        }
    }

    private scrollToLogicalOffsetInstant(offset: number): void {
        this.applyLogicalOffsetInstant(offset);
        // 目录/进度条/边缘窥视/字体重锚定等外部跳转：显式同步自动滚动锚点，
        // 替代滚动期间定时轮询 window.scrollY（会强制样式/布局更新）。
        notifyAutoScrollExternalScroll();
    }

    /** 回收/前插补偿：直接落位且不把自动滚动锚点重置到 scrollY，由调用方显式平移时间线。 */
    setLogicalOffsetInstant(offset: number, syncAutoScroll: boolean = true): void {
        this.applyLogicalOffsetInstant(offset);
        if (syncAutoScroll) notifyAutoScrollExternalScroll();
    }

    private scrollToLogicalOffsetFrame(offset: number): void {
        if (isVerticalWriting()) {
            window.scrollTo(offset === 0 ? 0 : -offset, 0);
        } else {
            window.scrollTo(0, offset);
        }
        this.readZoneDimmer.syncOffset(offset);
    }

    clearScrollGuide(): void {
        this.readZoneDimmer.clear();
    }

    private resolveRectLogicalOffset(rect: DOMRect, currentOffset: number, viewportWidth: number): number {
        return isVerticalWriting()
            ? currentOffset + (viewportWidth - rect.right)
            : rect.top + currentOffset;
    }

    stopScroll(): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
    }

    destroy(): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        this.cachedBlocks = [];
        this.currentSection = null;
        this.blocksSection = null;
        this.chapterBoundaries = [];
        this.activeChapterIndex = -1;
        this.resetSnippetCache();
    }

    isScrolling(): boolean {
        return this.scrollRafId !== 0;
    }

    private stopSmoothScroll(): void {
        if (this.scrollRafId) {
            cancelAnimationFrame(this.scrollRafId);
            this.scrollRafId = 0;
        }
        this.virtualTargetOffset = null;
        this.currentVelocity = 0;
    }

    private triggerSmoothScroll(targetOffset: number): void {
        const { maxScroll } = this.getMetrics();
        const clampedTarget = Math.max(0, Math.min(maxScroll, Math.round(targetOffset)));
        this.virtualTargetOffset = clampedTarget;

        if (this.scrollRafId) return;

        const nowInitial = this.readLogicalOffset();
        if (Math.abs(clampedTarget - nowInitial) < SpringPhysicsTokens.RestDistanceThreshold) {
            this.scrollToLogicalOffsetFrame(clampedTarget);
            this.stopSmoothScroll();
            return;
        }

        const getNow = () => (typeof performance !== 'undefined' && typeof performance.now === 'function')
            ? performance.now()
            : Date.now();
        let lastTime = getNow();
        let lastOffset = nowInitial;
        let stagnantFrames = 0;

        const tick = (now: number) => {
            if (this.virtualTargetOffset === null) {
                this.stopSmoothScroll();
                return;
            }

            const currentNow = typeof now === 'number' && Number.isFinite(now) ? now : getNow();
            const rawDt = (currentNow - lastTime) / 1000;
            const dt = Math.min(0.064, Math.max(0.001, Number.isFinite(rawDt) && rawDt > 0 ? rawDt : 0.016));
            lastTime = currentNow;

            const nowOffset = this.readLogicalOffset();
            const target = this.virtualTargetOffset;
            const dist = target - nowOffset;
            const absDist = Math.abs(dist);
            const absVel = Math.abs(this.currentVelocity);
            const { maxScroll: currentMaxScroll } = this.getMetrics();

            const isAtStartBoundary = nowOffset <= 0 && dist <= 0;
            const isAtEndBoundary = nowOffset >= currentMaxScroll && dist >= 0;
            if (isAtStartBoundary || isAtEndBoundary) {
                this.scrollToLogicalOffsetFrame(isAtStartBoundary ? 0 : currentMaxScroll);
                this.stopSmoothScroll();
                return;
            }

            if (
                (absDist < SpringPhysicsTokens.RestDistanceThreshold && absVel < SpringPhysicsTokens.RestVelocityThreshold) ||
                (absDist < 2.0 && absVel < 5.0)
            ) {
                this.scrollToLogicalOffsetFrame(target);
                this.stopSmoothScroll();
                return;
            }

            const delta = Math.abs(nowOffset - lastOffset);
            lastOffset = nowOffset;
            if (delta < 0.5) {
                stagnantFrames++;
                if (stagnantFrames >= 2 && (absDist < 5.0 || absVel < SpringPhysicsTokens.RestVelocityThreshold)) {
                    this.scrollToLogicalOffsetFrame(target);
                    this.stopSmoothScroll();
                    return;
                }
                if (stagnantFrames >= 4) {
                    this.stopSmoothScroll();
                    return;
                }
            } else {
                stagnantFrames = 0;
            }

            const force = SpringPhysicsTokens.Stiffness * dist - SpringPhysicsTokens.Damping * this.currentVelocity;
            this.currentVelocity = Math.max(
                -SpringPhysicsTokens.MaxVelocity,
                Math.min(SpringPhysicsTokens.MaxVelocity, this.currentVelocity + force * dt)
            );

            const newOffset = nowOffset + this.currentVelocity * dt;
            if ((target - nowOffset) * (target - newOffset) <= 0 && Math.abs(this.currentVelocity) < SpringPhysicsTokens.RestVelocityThreshold) {
                this.scrollToLogicalOffsetFrame(target);
                this.stopSmoothScroll();
                return;
            }

            this.scrollToLogicalOffsetFrame(newOffset);
            this.scrollRafId = requestAnimationFrame(tick);
        };

        this.scrollRafId = requestAnimationFrame(tick);
    }

    private readLiveTotalExtent(sec: HTMLElement | null, vertical: boolean): number {
        if (vertical) {
            return sec
                ? Math.max(sec.scrollWidth || 0, sec.offsetWidth || 0, document.documentElement?.scrollWidth || 0)
                : (document.documentElement?.scrollWidth || 0);
        }
        return sec
            ? Math.max(sec.offsetHeight || 0, document.documentElement?.scrollHeight || 0)
            : (document.documentElement?.scrollHeight || 0);
    }

    override getMetrics(): LayoutMetrics {
        if (this.isDirty) {
            return this.measureMetrics();
        }
        const step = Math.max(1, this.metrics.step);
        const liveExtent = Math.max(step, this.readLiveTotalExtent(this.currentSection, isVerticalWriting()));
        if (Math.abs(liveExtent - this.metrics.totalExtent) > 1) {
            const maxScroll = Math.max(0, liveExtent - step);
            const totalPages = Math.max(1, Math.ceil((liveExtent - 2) / step));
            this.metrics = {
                ...this.metrics,
                totalExtent: liveExtent,
                maxScroll,
                totalPages,
            };
        }
        return this.metrics;
    }

    measureMetrics(section?: HTMLElement): LayoutMetrics {
        const sec = section || this.currentSection;
        if (sec) {
            this.currentSection = sec;
            if (this.blocksSection !== sec) {
                this.cachedBlocks = Array.from(sec.querySelectorAll<HTMLElement>(BLOCK_SELECTOR));
                this.blocksSection = sec;
            }
        }
        const vw = Math.max(1, getViewportWidth());
        const vh = Math.max(1, getViewportHeight());
        const vertical = isVerticalWriting();

        const viewportExtent = vertical ? vw : vh;
        const totalExtent = this.readLiveTotalExtent(sec, vertical);
        const safeTotalExtent = Math.max(viewportExtent, totalExtent);
        const maxScroll = Math.max(0, safeTotalExtent - viewportExtent);
        const totalPages = Math.max(1, Math.ceil((safeTotalExtent - 2) / viewportExtent));

        this.metrics = {
            viewportWidth: vw,
            viewportHeight: vh,
            totalExtent: safeTotalExtent,
            maxScroll,
            totalPages,
            step: viewportExtent
        };
        this.isDirty = false;
        return this.metrics;
    }

    mount(entry: StageEntry): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        this.currentSection = entry.section;
        this.activeChapterIndex = entry.chapterIndex;
        this.chapterBoundaries = [];
        unwrapMultiImagePages(entry.section);
        entry.section.style.transform = '';
        entry.section.style.opacity = '1';
        syncBodyClasses(entry.newBodyClasses, LAYOUT_MANAGED_CLASSES);
        this.cachedBlocks = Array.from(entry.section.querySelectorAll<HTMLElement>(BLOCK_SELECTOR));
        this.blocksSection = entry.section;
        this.lastVisibleBlockIndex = 0;
        this.resetSnippetCache();
        this.markDirty();
    }

    getVisibleBlockIndex(section?: HTMLElement): number {
        const sec = section || this.currentSection;
        if (!sec) return this.lastVisibleBlockIndex;
        const blocks = this.cachedBlocks.length > 0 ? this.cachedBlocks : sec;
        const vertical = isVerticalWriting();
        const vw = this.metrics.viewportWidth > 1 ? this.metrics.viewportWidth : getViewportWidth();
        const idx = findTopVisibleBlock(blocks, vertical, vw)?.index ?? 0;
        this.lastVisibleBlockIndex = idx;
        return idx;
    }

    getLastVisibleBlockIndex(): number {
        return this.lastVisibleBlockIndex;
    }

    scrollToBlock(blockIndex: number): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        const { maxScroll, viewportWidth } = this.getMetrics();
        if (blockIndex < 0 || (this.cachedBlocks.length > 0 && blockIndex >= this.cachedBlocks.length)) {
            return;
        }
        const boundary = this.getActiveChapterBoundary();
        const chapterStart = boundary ? boundary.top : 0;
        const clamped = (blockIndex === 0 || this.cachedBlocks.length === 0)
            ? chapterStart
            : Math.min(
                maxScroll,
                Math.max(0, this.resolveRectLogicalOffset(this.cachedBlocks[blockIndex].getBoundingClientRect(), this.readLogicalOffset(), viewportWidth))
            );
        this.scrollToLogicalOffsetInstant(clamped);
        this.lastVisibleBlockIndex = blockIndex;
        this.reportProgress(clamped, maxScroll, blockIndex, this.currentSection);
    }

    ensureRectVisible(rect: DOMRect, blockIndex: number, chapterIndex: number): void {
        const { maxScroll, viewportWidth, viewportHeight } = this.getMetrics();
        const vertical = isVerticalWriting();
        const currentOffset = this.readLogicalOffset();
        const extent = vertical ? viewportWidth : viewportHeight;
        if (extent <= 0) return;

        const inSafeZone = vertical
            ? (rect.left >= extent * 0.15 && rect.right <= extent * 0.88)
            : (rect.top >= extent * 0.12 && rect.bottom <= extent * 0.85);
        if (inSafeZone) return;

        const boundary = this.getChapterBoundary(chapterIndex);
        const minOffset = boundary ? boundary.top : 0;
        const maxOffset = boundary ? boundary.top + Math.max(0, boundary.height - extent) : maxScroll;
        const targetOffset = Math.min(
            maxOffset,
            Math.max(minOffset, this.resolveRectLogicalOffset(rect, currentOffset, viewportWidth) - extent * 0.3)
        );
        this.lastVisibleBlockIndex = blockIndex;
        this.triggerSmoothScroll(targetOffset);
        this.reportProgress(targetOffset, maxScroll, blockIndex, this.currentSection, chapterIndex);
    }

    scrollToChapter(
        section: HTMLElement,
        toEnd: boolean,
        initialProgress: number = 0,
        initialBlockIndex?: number,
        targetImagePath?: string,
        searchAnchor?: SearchMatchAnchor | null,
        targetAnchor?: string
    ): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        const { maxScroll, step } = this.measureMetrics(section);
        const boundary = this.getActiveChapterBoundary();
        const chapterTop = boundary ? boundary.top : 0;
        const chapterMaxScroll = boundary ? Math.max(0, boundary.height - step) : maxScroll;
        if (toEnd) {
            if (boundary) {
                const target = chapterTop + chapterMaxScroll;
                this.scrollToLogicalOffsetInstant(target);
                this.reportProgress(target, maxScroll, 0, section);
            } else {
                this.scrollToEnd();
            }
        } else if (
            searchAnchor != null ||
            (typeof targetImagePath === 'string' && targetImagePath.length > 0) ||
            (typeof targetAnchor === 'string' && targetAnchor.length > 0) ||
            (typeof initialBlockIndex === 'number' && initialBlockIndex > 0)
        ) {
            const chIdx = resolveChapterIndexFromSection(section) ?? -1;
            this.restoreProgress(initialProgress, initialBlockIndex, chIdx, targetImagePath, searchAnchor, targetAnchor);
        } else if (initialProgress > 0) {
            const clamped = chapterTop + Math.min(chapterMaxScroll, Math.max(0, Math.floor(chapterMaxScroll * initialProgress)));
            this.scrollToLogicalOffsetInstant(clamped);
            this.reportProgress(clamped, maxScroll, 0, section);
        } else {
            this.scrollToLogicalOffsetInstant(chapterTop);
            this.reportProgress(chapterTop, maxScroll, 0, section);
        }
    }

    restoreProgress(
        progress: number,
        blockIndex?: number,
        currentChapterIndex?: number,
        targetImagePath?: string,
        searchAnchor?: SearchMatchAnchor | null,
        targetAnchor?: string
    ): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        const { maxScroll, viewportWidth, step } = this.getMetrics();
        const validChapterIndex = typeof currentChapterIndex === 'number' && currentChapterIndex >= 0
            ? currentChapterIndex
            : undefined;
        const currentSection = this.currentSection;
        const currentOffset = this.readLogicalOffset();
        const boundary = validChapterIndex !== undefined
            ? this.getChapterBoundary(validChapterIndex)
            : this.getActiveChapterBoundary();
        const chapterTop = boundary ? boundary.top : 0;
        const chapterMaxScroll = boundary ? Math.max(0, boundary.height - step) : maxScroll;

        const commitOffset = (offset: number, resolvedBlock?: number) => {
            const clamped = Math.min(chapterTop + chapterMaxScroll, Math.max(chapterTop, offset));
            this.scrollToLogicalOffsetInstant(clamped);
            if (resolvedBlock !== undefined) {
                this.lastVisibleBlockIndex = resolvedBlock;
            }
            this.reportProgress(clamped, maxScroll, resolvedBlock, currentSection, validChapterIndex);
        };

        if (blockIndex === JUMP_TO_END_SENTINEL) {
            commitOffset(chapterTop + chapterMaxScroll, 0);
            return;
        }
        if (searchAnchor) {
            const anchorRect = searchAnchor.getClientRect();
            if (anchorRect) {
                commitOffset(this.resolveRectLogicalOffset(anchorRect, currentOffset, viewportWidth) - step * 0.25, searchAnchor.blockIndex);
                return;
            }
        }
        if (currentSection && targetImagePath) {
            const targetImg = findImageElementByPath(currentSection, targetImagePath);
            if (targetImg) {
                commitOffset(this.resolveRectLogicalOffset(targetImg.getBoundingClientRect(), currentOffset, viewportWidth), blockIndex ?? 0);
                return;
            }
        }
        if (currentSection && targetAnchor) {
            const anchorEl = findAnchorElement(currentSection, targetAnchor);
            const anchorRect = getElementFirstRect(anchorEl) ?? anchorEl?.getBoundingClientRect?.() ?? null;
            if (anchorRect) {
                commitOffset(this.resolveRectLogicalOffset(anchorRect, currentOffset, viewportWidth), undefined);
                return;
            }
        }
        if (typeof blockIndex === 'number' && blockIndex > 0 && this.cachedBlocks[blockIndex]) {
            commitOffset(this.resolveRectLogicalOffset(this.cachedBlocks[blockIndex].getBoundingClientRect(), currentOffset, viewportWidth), blockIndex);
            return;
        }

        const clampedProgress = Math.min(1.0, Math.max(0.0, Number.isFinite(progress) ? progress : 0.0));
        const resolvedBlock = clampedProgress > 0 && (!blockIndex || blockIndex <= 0) ? undefined : blockIndex;
        commitOffset(chapterTop + Math.floor(chapterMaxScroll * clampedProgress), resolvedBlock);
    }

    checkScrollState(currentChapterIndex: number, immediate?: boolean): void {
        const boundary = this.getChapterBoundary(currentChapterIndex) ?? this.getActiveChapterBoundary();
        if (isAutoScrollDriving()) {
            // 自动滚动中由 auto-scroll 按 1Hz 驱动本函数：直接使用时间线偏移与缓存 metrics，
            // 不读 scrollY / offsetHeight / scrollHeight，避免任何布局读写打断滚动。
            const currentOffset = getAutoScrollOffset();
            const { step, totalExtent } = !this.isDirty ? this.metrics : this.getMetrics();
            const pagination = boundary
                ? computeScrollPagination(
                    Math.max(0, Math.min(Math.max(0, boundary.height - step), currentOffset - boundary.top)),
                    boundary.height,
                    step
                )
                : computeScrollPagination(currentOffset, totalExtent, step);
            const snippet = this.resolveSnippet(this.currentSection, this.lastVisibleBlockIndex);
            this.callbacks?.onProgress({
                percent: pagination.percent,
                blockIndex: this.lastVisibleBlockIndex,
                chapterIndex: currentChapterIndex,
                currentPage: pagination.currentPage,
                totalPages: pagination.totalPages,
                ...(snippet ? { snippet } : {})
            }, immediate);
            return;
        }
        const currentOffset = this.readLogicalOffset();
        if (
            this.readZoneDimmer.isActive() &&
            !this.isScrolling() &&
            Math.abs(currentOffset - this.readZoneDimmer.getLastOffset()) > SCROLL_GUIDE_MANUAL_DRIFT_PX
        ) {
            this.clearScrollGuide();
        }
        const { step, totalExtent } = this.getMetrics();
        const pagination = boundary
            ? computeScrollPagination(
                Math.max(0, Math.min(Math.max(0, boundary.height - step), currentOffset - boundary.top)),
                boundary.height,
                step
            )
            : computeScrollPagination(currentOffset, totalExtent, step);
        const snippet = this.resolveSnippet(this.currentSection, this.lastVisibleBlockIndex);

        this.callbacks?.onProgress({
            percent: pagination.percent,
            blockIndex: this.lastVisibleBlockIndex,
            chapterIndex: currentChapterIndex,
            currentPage: pagination.currentPage,
            totalPages: pagination.totalPages,
            ...(snippet ? { snippet } : {})
        }, immediate);
    }

    reportProgress(
        current: number,
        max: number,
        blockIndex?: number,
        section?: HTMLElement | null,
        chapterIndex?: number
    ): void {
        const boundary = chapterIndex !== undefined
            ? this.getChapterBoundary(chapterIndex)
            : this.getActiveChapterBoundary();
        if (boundary) {
            const step = this.getCachedStep();
            const chapterMax = Math.max(0, boundary.height - step);
            const chapterCurrent = Math.max(0, Math.min(chapterMax, current - boundary.top));
            this.emitProgress(
                'ScrollLayout',
                chapterCurrent,
                chapterMax,
                blockIndex,
                section,
                chapterIndex,
                true,
                (offset) => computeScrollPagination(offset, boundary.height, step)
            );
            return;
        }
        this.emitProgress(
            'ScrollLayout',
            current,
            max,
            blockIndex,
            section,
            chapterIndex,
            true,
            (offset, maxArg, { step, maxScroll }) => {
                const totalExtent = maxScroll > 0 ? maxScroll + step : step + Math.max(0, maxArg);
                return computeScrollPagination(offset, totalExtent, step);
            }
        );
    }

    private turnPage(direction: 'next' | 'prev', context: TurnPageContext): void {
        const { step, maxScroll, viewportWidth } = this.getMetrics();
        const scrollStep = resolveScrollStepPx(step, context.scrollStepFraction);
        const currentOffset = this.readLogicalOffset();
        const vertical = isVerticalWriting();

        const isRolling = this.virtualTargetOffset !== null && Math.abs(this.virtualTargetOffset - currentOffset) > 8;
        const baseOffset = isRolling ? (this.virtualTargetOffset as number) : currentOffset;

        const atBoundary = direction === 'next' ? baseOffset >= maxScroll - 5 : baseOffset <= 5;
        if (atBoundary) {
            this.stopSmoothScroll();
            this.clearScrollGuide();
            this.callbacks?.onBoundary(direction);
            return;
        }

        const rawTarget = direction === 'next'
            ? Math.min(maxScroll, baseOffset + scrollStep)
            : Math.max(0, baseOffset - scrollStep);

        const landsOnChapterEdge = direction === 'next' ? rawTarget >= maxScroll - 2 : rawTarget <= 2;
        let nextTarget = rawTarget;
        if (!landsOnChapterEdge) {
            const targetIntervals = collectLineIntervalsNearOffset(
                this.cachedBlocks,
                this.currentSection,
                rawTarget,
                currentOffset,
                viewportWidth,
                vertical
            );
            nextTarget = Math.max(
                0,
                Math.min(
                    maxScroll,
                    alignOffsetWithLineIntervals(rawTarget, direction, baseOffset, scrollStep, step, targetIntervals)
                )
            );
        }

        const boundary = this.getActiveChapterBoundary();
        const targetWithinActiveChapter = !boundary ||
            (nextTarget >= boundary.top && nextTarget <= boundary.top + boundary.height);
        if (context.scrollGuideLine && targetWithinActiveChapter) {
            this.readZoneDimmer.apply({
                section: this.currentSection,
                direction,
                baseOffset,
                nextTarget,
                currentOffset,
                viewportWidth,
                viewportExtent: step,
                vertical,
            });
        } else {
            this.clearScrollGuide();
        }

        if (context.instant) {
            this.stopSmoothScroll();
            this.scrollToLogicalOffsetInstant(nextTarget);
            this.readZoneDimmer.syncOffset(nextTarget);
            this.checkScrollState(context.currentChapterIndex);
            return;
        }

        this.triggerSmoothScroll(nextTarget);
    }

    turnNextPage(context: TurnPageContext): void {
        this.turnPage('next', context);
    }

    turnPrevPage(context: TurnPageContext): void {
        this.turnPage('prev', context);
    }

    scrollToEnd(): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        const { maxScroll } = this.measureMetrics(this.currentSection || undefined);
        this.scrollToLogicalOffsetInstant(maxScroll);
    }

    seekInChapter(progress: number, _page: number | undefined, report: boolean): void {
        this.stopSmoothScroll();
        this.clearScrollGuide();
        const { maxScroll } = this.getMetrics();
        const boundary = this.getActiveChapterBoundary();
        const step = this.getCachedStep();
        const chapterTop = boundary ? boundary.top : 0;
        const chapterMax = boundary ? Math.max(0, boundary.height - step) : maxScroll;
        const clampedProgress = Math.min(1, Math.max(0, Number.isFinite(progress) ? progress : 0));
        const targetOffset = chapterTop + Math.min(chapterMax, Math.max(0, Math.round(clampedProgress * chapterMax)));
        this.scrollToLogicalOffsetInstant(targetOffset);
        if (report) {
            const blockIdx = this.getVisibleBlockIndex();
            this.lastVisibleBlockIndex = blockIdx;
            this.reportProgress(targetOffset, maxScroll, blockIdx, this.currentSection, undefined);
        }
    }
}
