import type { ChapterBundlePayload } from '../types';
import { getMetadata, readerStore } from '../store';
import { annotateSectionIfEnabled } from './blank-lines';
import { isAutoScrollArmed } from '../auto-scroll';

const IMG_SRC_GLOBAL_REGEX = /<img\b[^>]*?\bsrc=["']([^"']+)["']/gi;
const DEFAULT_MAX_CACHED_CHAPTERS = 10;
const EXPANDED_MAX_CACHED_CHAPTERS = 20;
const DEFAULT_MAX_CACHE_BYTES = 2 * 1024 * 1024;
const EXPANDED_MAX_CACHE_BYTES = 4 * 1024 * 1024;
const MAX_PREPARED_SECTION_CHARS = 96 * 1024;
const MAX_PREPARED_SECTION_CHILDREN = 600;
const MAX_PREWARM_IMAGES_PER_CHAPTER = 3;
const MAX_PREPARED_IMAGES_PER_CHAPTER = 8;
const MAX_PREPARED_SECTIONS = 2;
const MAX_WARMED_RESOURCE_URLS = 256;

function estimateBundleBytes(bundle: ChapterBundlePayload): number {
    return (bundle.sectionHtml.length + (bundle.inlineCss?.length ?? 0)) * 2;
}

interface IdleHandle {
    readonly id: number;
    readonly isIdle: boolean;
}

function scheduleIdleTask(cb: () => void): IdleHandle {
    const g = globalThis as unknown as {
        requestIdleCallback?: (fn: () => void, opts?: { timeout: number }) => number;
    };
    if (typeof g.requestIdleCallback === 'function') {
        return { id: g.requestIdleCallback(cb, { timeout: 350 }), isIdle: true };
    }
    return { id: setTimeout(cb, 0) as unknown as number, isIdle: false };
}

function cancelIdleTask(handle: IdleHandle | null): void {
    if (!handle) return;
    const g = globalThis as unknown as { cancelIdleCallback?: (id: number) => void };
    if (handle.isIdle && typeof g.cancelIdleCallback === 'function') {
        g.cancelIdleCallback(handle.id);
    } else {
        clearTimeout(handle.id as unknown as ReturnType<typeof setTimeout>);
    }
}

export function parseChapterSection(bundle: ChapterBundlePayload, chapterIndex: number): HTMLElement | null {
    if (typeof document === 'undefined' || typeof document.createElement !== 'function') return null;
    let section: HTMLElement | null = null;
    const template = document.createElement('template') as HTMLTemplateElement;
    if (template && 'content' in template && template.content) {
        template.innerHTML = bundle.sectionHtml;
        section = template.content.firstElementChild as HTMLElement | null;
    } else {
        const temp = document.createElement('div');
        temp.innerHTML = bundle.sectionHtml;
        section = temp.firstElementChild as HTMLElement | null;
    }
    if (section && !section.getAttribute('data-chapter-index')) {
        section.setAttribute('data-chapter-index', `${chapterIndex}`);
    }
    return section;
}

/**
 * ChapterCache - 有界章节载荷内存缓存、并发拉取去重与错峰邻章资源预热。
 */
export class ChapterCache {
    private bundleCache = new Map<number, ChapterBundlePayload>();
    private bundleByteSizes = new Map<number, number>();
    private totalBundleBytes = 0;
    private loadingPromises = new Map<number, Promise<ChapterBundlePayload | null>>();
    private preparedSections = new Map<number, HTMLElement>();
    private warmedResourceUrls = new Set<string>();
    private lastAnchorIndex = 0;
    private preloadGeneration = 0;
    private pendingIdleHandle: IdleHandle | null = null;
    private pendingPrepareHandle: IdleHandle | null = null;

    has(chapterIndex: number): boolean {
        return this.bundleCache.has(chapterIndex);
    }

    get(chapterIndex: number): ChapterBundlePayload | undefined {
        return this.bundleCache.get(chapterIndex);
    }

    set(chapterIndex: number, bundle: ChapterBundlePayload): void {
        this.storeBundle(chapterIndex, bundle);
        this.evictFarthestIfNeeded(chapterIndex);
    }

    private storeBundle(chapterIndex: number, bundle: ChapterBundlePayload): void {
        const prevBytes = this.bundleByteSizes.get(chapterIndex) ?? 0;
        const nextBytes = estimateBundleBytes(bundle);
        this.bundleCache.set(chapterIndex, bundle);
        this.bundleByteSizes.set(chapterIndex, nextBytes);
        this.totalBundleBytes += nextBytes - prevBytes;
    }

    private deleteBundle(chapterIndex: number): void {
        const prevBytes = this.bundleByteSizes.get(chapterIndex);
        if (prevBytes !== undefined) {
            this.totalBundleBytes = Math.max(0, this.totalBundleBytes - prevBytes);
            this.bundleByteSizes.delete(chapterIndex);
        }
        this.bundleCache.delete(chapterIndex);
        this.preparedSections.delete(chapterIndex);
    }

    isLoading(chapterIndex: number): boolean {
        return this.loadingPromises.has(chapterIndex);
    }

    async loadChapter(
        chapterIndex: number,
        fallbackUrl?: string
    ): Promise<ChapterBundlePayload | null> {
        const cached = this.bundleCache.get(chapterIndex);
        if (cached !== undefined) return cached;

        const inFlight = this.loadingPromises.get(chapterIndex);
        if (inFlight) return inFlight;

        const meta = getMetadata();
        const url = ((chapterIndex >= 0 && chapterIndex < meta.chapterUrls.length)
            ? meta.chapterUrls[chapterIndex]
            : null) || fallbackUrl || null;
        if (!url) return null;

        let promise: Promise<ChapterBundlePayload | null>;
        try {
            promise = fetch(url)
                .then(async (res) => {
                    if (!res.ok) {
                        throw new Error(`Failed to load chapter ${chapterIndex} from ${url}: HTTP ${res.status}`);
                    }
                    const payload = typeof res.json === 'function'
                        ? await res.json() as ChapterBundlePayload
                        : JSON.parse(await res.text()) as ChapterBundlePayload;
                    this.storeBundle(chapterIndex, payload);
                    this.evictFarthestIfNeeded(chapterIndex);
                    return payload;
                })
                .finally(() => {
                    this.loadingPromises.delete(chapterIndex);
                });
            this.loadingPromises.set(chapterIndex, promise);
        } catch (err) {
            this.loadingPromises.delete(chapterIndex);
            return Promise.reject(err);
        }
        return promise;
    }

    retainPreparedSection(chapterIndex: number, section: HTMLElement): void {
        if (chapterIndex < 0) return;
        if (section.style) {
            section.style.transform = '';
            section.style.opacity = '';
            section.style.willChange = '';
        }
        const cachedBundle = this.bundleCache.get(chapterIndex);
        const childCount = typeof section.childElementCount === 'number' ? section.childElementCount : 0;
        if (
            (cachedBundle && cachedBundle.sectionHtml.length > MAX_PREPARED_SECTION_CHARS) ||
            childCount > MAX_PREPARED_SECTION_CHILDREN
        ) {
            this.preparedSections.delete(chapterIndex);
            return;
        }
        this.preparedSections.delete(chapterIndex);
        this.preparedSections.set(chapterIndex, section);
        this.trimPreparedSections(chapterIndex);
    }

    scheduleWindowPreload(centerIndex: number): void {
        this.lastAnchorIndex = centerIndex;
        this.evictFarthestIfNeeded(centerIndex);
        this.cancelScheduledPreload();
        // 自动滚动期间不做邻章加载/资源预热：fetch + JSON.parse + image decode 会与
        // 逐帧滚动抢主线程/CPU/GPU。等暂停或关闭自动滚动后由 Stage 重新调度。
        if (isAutoScrollArmed()) return;

        const meta = getMetadata();
        const total = meta.totalChapters;
        const minIdx = meta.minChapterIndex;
        const conservative = Boolean(meta.conservativePreload);
        const expanded = !conservative && Boolean(meta.expandedPreloadWindow);
        const offsets = conservative ? [1] : (expanded ? [1, -1, 2, 3, -2, 4] : [1, -1, 2]);
        const queue = offsets
            .map((offset) => centerIndex + offset)
            .filter((idx) => idx >= minIdx && idx < total);

        if (queue.length === 0) return;

        const generation = this.preloadGeneration;
        let cursor = 0;

        const runNext = () => {
            if (generation !== this.preloadGeneration || cursor >= queue.length) {
                this.pendingIdleHandle = null;
                return;
            }
            const idx = queue[cursor++];
            const shouldWarmAssets = conservative
                ? (idx === centerIndex + 1)
                : expanded
                    ? (idx === centerIndex + 1 || idx === centerIndex - 1 || idx === centerIndex + 2)
                    : (idx === centerIndex + 1 || idx === centerIndex - 1);
            const cached = this.bundleCache.get(idx);

            const scheduleStep = () => {
                if (generation !== this.preloadGeneration || cursor >= queue.length) {
                    this.pendingIdleHandle = null;
                    return;
                }
                this.pendingIdleHandle = scheduleIdleTask(runNext);
            };

            if (cached) {
                if (shouldWarmAssets) this.prewarmBundleAssets(cached);
                scheduleStep();
                return;
            }
            if (this.isLoading(idx)) {
                scheduleStep();
                return;
            }

            this.loadChapter(idx)
                .then((bundle) => {
                    if (generation === this.preloadGeneration && bundle && shouldWarmAssets) {
                        this.prewarmBundleAssets(bundle);
                    }
                })
                .catch(() => {})
                .finally(scheduleStep);
        };

        this.pendingIdleHandle = scheduleIdleTask(runNext);
    }

    takePreparedSection(chapterIndex: number): HTMLElement | null {
        const section = this.preparedSections.get(chapterIndex) ?? null;
        if (section) this.preparedSections.delete(chapterIndex);
        return section;
    }

    schedulePrepareNextChapter(chapterIndex: number): void {
        if (this.preparedSections.has(chapterIndex)) return;
        const meta = getMetadata();
        if (chapterIndex < meta.minChapterIndex || chapterIndex >= meta.totalChapters) return;
        // 自动滚动期间不预解析下一章 DOM（innerHTML/template 解析与注释是明显的主线程卡顿源）。
        if (isAutoScrollArmed()) return;

        cancelIdleTask(this.pendingPrepareHandle);
        const generation = this.preloadGeneration;
        this.pendingPrepareHandle = scheduleIdleTask(() => {
            this.pendingPrepareHandle = null;
            if (generation !== this.preloadGeneration) return;
            const cached = this.bundleCache.get(chapterIndex);
            if (cached) {
                this.buildPreparedSection(chapterIndex, cached);
                return;
            }
            this.loadChapter(chapterIndex)
                .then((bundle) => {
                    if (bundle && generation === this.preloadGeneration) {
                        this.buildPreparedSection(chapterIndex, bundle);
                    }
                })
                .catch(() => {});
        });
    }

    private buildPreparedSection(chapterIndex: number, bundle: ChapterBundlePayload): void {
        if (this.preparedSections.has(chapterIndex)) return;
        this.prewarmBundleAssets(bundle, MAX_PREPARED_IMAGES_PER_CHAPTER);
        if (bundle.sectionHtml.length > MAX_PREPARED_SECTION_CHARS) return;
        const section = parseChapterSection(bundle, chapterIndex);
        if (!section) return;
        annotateSectionIfEnabled(section, readerStore.getState().typography.styleClasses);
        this.preparedSections.set(chapterIndex, section);
        this.trimPreparedSections(chapterIndex);
    }

    private trimPreparedSections(protectedChapterIndex: number): void {
        while (this.preparedSections.size > MAX_PREPARED_SECTIONS) {
            const oldestKey = this.preparedSections.keys().next().value;
            if (oldestKey === undefined || oldestKey === protectedChapterIndex) break;
            this.preparedSections.delete(oldestKey);
        }
    }

    cancelPendingWork(): void {
        this.cancelScheduledPreload();
    }

    private cancelScheduledPreload(): void {
        this.preloadGeneration += 1;
        cancelIdleTask(this.pendingIdleHandle);
        this.pendingIdleHandle = null;
        cancelIdleTask(this.pendingPrepareHandle);
        this.pendingPrepareHandle = null;
    }

    private evictFarthestIfNeeded(protectedIndex: number): void {
        const expanded = Boolean(getMetadata().expandedPreloadWindow);
        const maxCached = expanded ? EXPANDED_MAX_CACHED_CHAPTERS : DEFAULT_MAX_CACHED_CHAPTERS;
        const maxBytes = expanded ? EXPANDED_MAX_CACHE_BYTES : DEFAULT_MAX_CACHE_BYTES;
        while (this.bundleCache.size > maxCached || this.totalBundleBytes > maxBytes) {
            let victimKey: number | null = null;
            let maxDistance = -1;
            for (const key of this.bundleCache.keys()) {
                if (key === protectedIndex || key === this.lastAnchorIndex) continue;
                const dist = Math.abs(key - this.lastAnchorIndex);
                if (dist > maxDistance) {
                    maxDistance = dist;
                    victimKey = key;
                }
            }
            if (victimKey === null) break;
            this.deleteBundle(victimKey);
        }
    }

    private trackWarmedUrl(url: string): boolean {
        if (this.warmedResourceUrls.has(url)) return false;
        if (this.warmedResourceUrls.size >= MAX_WARMED_RESOURCE_URLS) {
            const oldest = this.warmedResourceUrls.values().next().value;
            if (oldest !== undefined) this.warmedResourceUrls.delete(oldest);
        }
        this.warmedResourceUrls.add(url);
        return true;
    }

    private prewarmBundleAssets(
        bundle: ChapterBundlePayload,
        maxImages: number = MAX_PREWARM_IMAGES_PER_CHAPTER
    ): void {
        if (typeof fetch !== 'function') return;
        for (let i = 0; i < bundle.externalCssUrls.length; i++) {
            const cssUrl = bundle.externalCssUrls[i];
            if (cssUrl && this.trackWarmedUrl(cssUrl)) {
                fetch(cssUrl)
                    .then((res) => { if (!res.ok) this.warmedResourceUrls.delete(cssUrl); })
                    .catch(() => { this.warmedResourceUrls.delete(cssUrl); });
            }
        }

        IMG_SRC_GLOBAL_REGEX.lastIndex = 0;
        let warmedImages = 0;
        let match: RegExpExecArray | null;
        while (warmedImages < maxImages && (match = IMG_SRC_GLOBAL_REGEX.exec(bundle.sectionHtml)) !== null) {
            const imgSrc = match[1];
            if (!imgSrc || imgSrc.startsWith('data:')) continue;
            warmedImages += 1;
            if (!this.trackWarmedUrl(imgSrc)) continue;
            if (typeof Image === 'function') {
                const img = new Image();
                const release = () => { this.warmedResourceUrls.delete(imgSrc); };
                img.onerror = release;
                img.src = imgSrc;
                if (typeof img.decode === 'function') {
                    img.decode().catch(release);
                }
            } else {
                fetch(imgSrc)
                    .then((res) => { if (!res.ok) this.warmedResourceUrls.delete(imgSrc); })
                    .catch(() => { this.warmedResourceUrls.delete(imgSrc); });
            }
        }
    }

    clear(): void {
        this.cancelScheduledPreload();
        this.bundleCache.clear();
        this.bundleByteSizes.clear();
        this.totalBundleBytes = 0;
        this.preparedSections.clear();
        this.loadingPromises.clear();
        this.warmedResourceUrls.clear();
    }
}
