/**
 * web-reader Layer 4: 舞台排版层专用内部契约与接口
 *
 * 专注于排版执行引擎 (LayoutEngine)、章节条目 (StageEntry) 与舞台排版上下文。
 * 此文件收拢 L4 内部协作契约，避免舞台实现细节下沉泄露至 L0 全局契约。
 */

import type { SearchMatchAnchor } from '../search-highlight';

export interface StageEntry {
    chapterIndex: number;
    section: HTMLElement;
    newBodyClasses: string[];
    url?: string;
}

export interface LayoutMetrics {
    readonly viewportWidth: number;
    readonly viewportHeight: number;
    readonly totalExtent: number;
    readonly maxScroll: number;
    readonly totalPages: number;
    readonly step: number;
}

export interface TurnPageContext {
    currentChapterIndex: number;
    minChapterIndex?: number;
    totalChapters: number;
    scrollStepFraction: number;
    scrollGuideLine?: boolean;
    fromX?: number;
    velocity?: number;
    instant?: boolean;
    silent?: boolean;
}

export interface ScrollProgressInfo {
    percent: number;
    blockIndex: number;
    chapterIndex: number;
    currentPage: number;
    totalPages: number;
    snippet?: string;
}

export interface LayoutEngineCallbacks {
    onProgress: (info: ScrollProgressInfo, immediate?: boolean) => void;
    onBoundary: (direction: 'next' | 'prev') => void;
    onHaptic?: (type: 'boundary' | 'turn') => void;
}

export interface LayoutEngine {
    setCallbacks(callbacks: LayoutEngineCallbacks): void;
    mount(entry: StageEntry): void;
    getMetrics(): LayoutMetrics;
    markDirty(): void;
    getVisibleBlockIndex(section?: HTMLElement): number;
    scrollToChapter(
        section: HTMLElement,
        toEnd: boolean,
        initialProgress?: number,
        initialBlockIndex?: number,
        targetImagePath?: string,
        searchAnchor?: SearchMatchAnchor | null,
        targetAnchor?: string
    ): void;
    restoreProgress(
        progress: number,
        blockIndex?: number,
        chapterIndex?: number,
        targetImagePath?: string,
        searchAnchor?: SearchMatchAnchor | null,
        targetAnchor?: string
    ): void;
    checkScrollState(currentChapterIndex: number, immediate?: boolean): void;
    reportProgress(
        current: number,
        max: number,
        blockIndex?: number,
        section?: HTMLElement | null,
        chapterIndex?: number,
        immediate?: boolean
    ): void;
    turnNextPage(context: TurnPageContext): void;
    turnPrevPage(context: TurnPageContext): void;
    seekInChapter(progress: number, page: number | undefined, report: boolean): void;
    scrollToBlock(blockIndex: number): void;
    ensureRectVisible?(rect: DOMRect, blockIndex: number, chapterIndex: number): void;
    updateMetrics(section?: HTMLElement): LayoutMetrics;
    getCachedBlocks(): readonly HTMLElement[];
    dragFollow?(dx: number): void;
    cancelDrag?(): void;
    springBack?(fromX: number): void;
    scrollToEnd(): void;
    stopScroll?(): void;
}
