import { describe, it, expect, beforeEach, afterEach, spyOn } from 'bun:test';
import { StageManager } from './index';
import { _resetInboundBridgeForTesting } from '../bridge';
import { DEFAULT_READER_STATE, readerStore, setMetadata } from '../store';
import { clearSelection, isSelectionActive, syncSelectionCoordinates } from '../selection';
import { isAutoScrollEnabled, isAutoScrollPaused, setAutoScroll } from '../auto-scroll';
import type { ChapterBundlePayload } from '../types';

interface PendingImageHandle {
    src: string;
    resolveLoad: () => void;
    resolveError: () => void;
}

interface MockElement {
    tagName: string;
    id: string;
    className: string;
    attributes: Record<string, string>;
    style: Record<string, string>;
    children: MockElement[];
    parentNode: MockElement | null;
    scrollWidth: number;
    offsetHeight: number;
    textContent: string;
    _innerHTML: string;
    classList: {
        add: (...tokens: string[]) => void;
        remove: (...tokens: string[]) => void;
        contains: (token: string) => boolean;
        toggle: (token: string, force?: boolean) => boolean;
        [Symbol.iterator]: () => IterableIterator<string>;
    };
    getAttribute: (name: string) => string | null;
    setAttribute: (name: string, val: string) => void;
    appendChild: (child: MockElement) => MockElement;
    insertBefore: (newChild: MockElement, refChild: MockElement | null) => MockElement;
    remove: () => void;
    replaceWith: (replacement: MockElement) => void;
    querySelector: (selector: string) => MockElement | null;
    querySelectorAll: (selector: string) => MockElement[];
    getAnimations: () => never[];
    getBoundingClientRect: () => { left: number; right: number; top: number; bottom: number; width: number; height: number };
    addEventListener: (type: string, cb: () => void) => void;
    removeEventListener: (type: string, cb: () => void) => void;
    src?: string;
    complete?: boolean;
    naturalHeight?: number;
    firstElementChild?: MockElement | null;
    innerHTML: string;
}

class TestStageHarness {
    readonly outboundEvents: Array<{ type: string; data: any }> = [];
    readonly historyCalls: string[] = [];
    readonly cancelledRafIds: number[] = [];
    readonly pendingImages = new Map<string, PendingImageHandle>();
    readonly sections: MockElement[] = [];
    readonly headElements: MockElement[] = [];
    readonly rafQueue = new Map<number, FrameRequestCallback>();
    readonly windowListeners = new Map<string, Set<() => void>>();
    readonly sectionHeights = new Map<number, number>();

    currentHref = 'https://book.epub.local/init.xhtml';
    scrollX = 0;
    scrollY = 0;
    now = 0;
    scrollHeightReads = 0;
    selectionText = '';
    selectionCollapsed = true;
    selectionRangeCount = 0;
    removeAllRangesCalls = 0;
    private nextRafId = 1;
    bodyEl!: MockElement;
    private headEl!: MockElement;
    private docEl!: MockElement;

    install(): void {
        const self = this;

        const createClassList = (el: MockElement) => {
            const getSet = () => new Set(el.className.split(/\s+/).filter(Boolean));
            const save = (set: Set<string>) => {
                el.className = Array.from(set).join(' ');
            };
            return {
                add: (...tokens: string[]) => {
                    const set = getSet();
                    tokens.forEach((t) => t && set.add(t));
                    save(set);
                },
                remove: (...tokens: string[]) => {
                    const set = getSet();
                    tokens.forEach((t) => set.delete(t));
                    save(set);
                },
                contains: (token: string) => getSet().has(token),
                toggle: (token: string, force?: boolean) => {
                    const set = getSet();
                    const next = force !== undefined ? force : !set.has(token);
                    if (next) set.add(token);
                    else set.delete(token);
                    save(set);
                    return next;
                },
                [Symbol.iterator]: function* () {
                    yield* getSet();
                }
            };
        };

        const matchesSelector = (el: MockElement, selector: string): boolean => {
            if (selector === 'section.mr-chapter') {
                return el.tagName === 'SECTION' && el.classList.contains('mr-chapter');
            }
            const chMatch = /^section\.mr-chapter\[data-chapter-index="(\d+)"\]$/.exec(selector);
            if (chMatch) {
                return el.tagName === 'SECTION'
                    && el.classList.contains('mr-chapter')
                    && el.getAttribute('data-chapter-index') === chMatch[1];
            }
            if (selector === 'img') {
                return el.tagName === 'IMG';
            }
            if (selector === 'image') {
                return el.tagName === 'IMAGE';
            }
            if (selector === 'p') {
                return el.tagName === 'P';
            }
            if (selector.includes('p, h1')) {
                return el.tagName === 'P';
            }
            if (selector === 'p, div') {
                return el.tagName === 'P' || el.tagName === 'DIV';
            }
            if (selector === 'link[data-mr-chapter-css="true"]') {
                return el.tagName === 'LINK' && el.getAttribute('data-mr-chapter-css') === 'true';
            }
            if (selector === 'style[data-chapter-index], link[data-chapter-index]') {
                return (el.tagName === 'STYLE' || el.tagName === 'LINK') && el.getAttribute('data-chapter-index') !== null;
            }
            if (selector.includes('data-chapter-index')) {
                return el.getAttribute('data-chapter-index') !== null;
            }
            if (selector.includes('link[rel="stylesheet"]')) {
                const isStylesheet = el.tagName === 'LINK' && el.getAttribute('rel') === 'stylesheet';
                if (!isStylesheet) return false;
                if (selector.includes(':not([href*="__aperire"])')) {
                    return !(el.getAttribute('href') || '').includes('__aperire');
                }
                return true;
            }
            if (selector.includes('style:not')) {
                return el.tagName === 'STYLE' && !['mr-initial-theme', 'mr-chapter-style', 'mr-custom-fonts', 'mr-custom-css'].includes(el.id);
            }
            return false;
        };

        const makeElement = (tagName: string): MockElement => {
            const listeners = new Map<string, Set<() => void>>();
            const el: MockElement = {
                tagName: tagName.toUpperCase(),
                id: '',
                className: '',
                attributes: {},
                style: {},
                children: [],
                parentNode: null,
                scrollWidth: 1200,
                offsetHeight: 2400,
                textContent: '',
                _innerHTML: '',
                classList: null as any,
                getAttribute(name: string) {
                    if (name === 'id') return el.id || null;
                    if (name === 'class') return el.className || null;
                    return el.attributes[name] ?? null;
                },
                setAttribute(name: string, val: string) {
                    if (name === 'id') el.id = val;
                    else if (name === 'class') el.className = val;
                    else el.attributes[name] = val;
                },
                appendChild(child: MockElement) {
                    child.parentNode = el;
                    el.children.push(child);
                    if (el === self.bodyEl && child.tagName === 'SECTION' && child.classList.contains('mr-chapter')) {
                        self.sections.push(child);
                        self.applySectionLayout(child);
                    }
                    if (el === self.headEl) {
                        self.headElements.push(child);
                    }
                    return child;
                },
                insertBefore(newChild: MockElement, refChild: MockElement | null) {
                    newChild.parentNode = el;
                    const idx = refChild ? el.children.indexOf(refChild) : -1;
                    if (idx >= 0) {
                        el.children.splice(idx, 0, newChild);
                    } else {
                        el.children.push(newChild);
                    }
                    if (el === self.bodyEl && newChild.tagName === 'SECTION' && newChild.classList.contains('mr-chapter')) {
                        const secIdx = refChild ? self.sections.indexOf(refChild) : -1;
                        if (secIdx >= 0) self.sections.splice(secIdx, 0, newChild);
                        else self.sections.push(newChild);
                        self.applySectionLayout(newChild);
                    }
                    if (el === self.headEl) {
                        const headIdx = refChild ? self.headElements.indexOf(refChild) : -1;
                        if (headIdx >= 0) self.headElements.splice(headIdx, 0, newChild);
                        else self.headElements.push(newChild);
                    }
                    return newChild;
                },
                remove() {
                    if (el.parentNode) {
                        el.parentNode.children = el.parentNode.children.filter((c) => c !== el);
                        el.parentNode = null;
                    }
                    const secIdx = self.sections.indexOf(el);
                    if (secIdx >= 0) self.sections.splice(secIdx, 1);
                    const headIdx = self.headElements.indexOf(el);
                    if (headIdx >= 0) self.headElements.splice(headIdx, 1);
                },
                replaceWith(replacement: MockElement) {
                    replacement.parentNode = el.parentNode;
                    if (el.parentNode) {
                        const idx = el.parentNode.children.indexOf(el);
                        if (idx >= 0) el.parentNode.children[idx] = replacement;
                    }
                    const secIdx = self.sections.indexOf(el);
                    if (secIdx >= 0) {
                        self.sections[secIdx] = replacement;
                    } else if (replacement.tagName === 'SECTION' && replacement.classList.contains('mr-chapter')) {
                        self.sections.push(replacement);
                    }
                    el.parentNode = null;
                },
                querySelector(selector: string) {
                    return el.querySelectorAll(selector)[0] ?? null;
                },
                querySelectorAll(selector: string) {
                    const out: MockElement[] = [];
                    const walk = (node: MockElement) => {
                        for (const child of node.children) {
                            if (matchesSelector(child, selector)) {
                                out.push(child);
                            }
                            walk(child);
                        }
                    };
                    walk(el);
                    return out;
                },
                getAnimations: () => [],
                getBoundingClientRect: () => ({ left: 0, right: 400, top: 0, bottom: 100, width: 400, height: 100 }),
                addEventListener(type: string, cb: () => void) {
                    let set = listeners.get(type);
                    if (!set) {
                        set = new Set();
                        listeners.set(type, set);
                    }
                    set.add(cb);
                },
                removeEventListener(type: string, cb: () => void) {
                    listeners.get(type)?.delete(cb);
                },
                get firstElementChild() {
                    return el.children[0] ?? null;
                },
                get innerHTML() {
                    return el._innerHTML;
                },
                set innerHTML(html: string) {
                    el._innerHTML = html;
                    el.children = [];
                    const secMatch = /<section\b([^>]*)>([\s\S]*?)<\/section>/i.exec(html);
                    if (!secMatch) return;
                    const sec = makeElement('section');
                    const attrs = secMatch[1];
                    const idMatch = /\bid=["']([^"']*)["']/.exec(attrs);
                    const classMatch = /\bclass=["']([^"']*)["']/.exec(attrs);
                    const idxMatch = /\bdata-chapter-index=["']([^"']*)["']/.exec(attrs);
                    if (idMatch) sec.id = idMatch[1];
                    if (classMatch) sec.className = classMatch[1];
                    if (idxMatch) sec.setAttribute('data-chapter-index', idxMatch[1]);

                    const inner = secMatch[2];
                    const pRegex = /<p\b[^>]*>([\s\S]*?)<\/p>/gi;
                    let pMatch: RegExpExecArray | null;
                    let pIndex = 0;
                    while ((pMatch = pRegex.exec(inner)) !== null) {
                        const p = makeElement('p');
                        const left = pIndex * 220;
                        p.textContent = pMatch[1];
                        p.getBoundingClientRect = () => ({
                            left,
                            right: left + 200,
                            top: pIndex * 80,
                            bottom: (pIndex + 1) * 80,
                            width: 200,
                            height: 80
                        });
                        pIndex++;
                        sec.appendChild(p);
                    }
                    const imgRegex = /<img\b([^>]*)>/gi;
                    let imgMatch: RegExpExecArray | null;
                    while ((imgMatch = imgRegex.exec(inner)) !== null) {
                        const imgAttrs = imgMatch[1];
                        const srcMatch = /\bsrc=["']([^"']*)["']/.exec(imgAttrs);
                        const wMatch = /\bwidth=["']([^"']*)["']/.exec(imgAttrs);
                        const hMatch = /\bheight=["']([^"']*)["']/.exec(imgAttrs);
                        const isSlow = /\bdata-slow=["']true["']/.test(imgAttrs);
                        const img = makeElement('img');
                        const src = srcMatch?.[1] ?? '';
                        img.src = src;
                        img.setAttribute('src', src);
                        if (wMatch) img.setAttribute('width', wMatch[1]);
                        if (hMatch) img.setAttribute('height', hMatch[1]);
                        img.complete = !isSlow;
                        img.naturalHeight = isSlow ? 0 : 600;
                        if (isSlow && src) {
                            self.pendingImages.set(src, {
                                src,
                                resolveLoad: () => {
                                    img.complete = true;
                                    img.naturalHeight = 600;
                                    const cbs = Array.from(imgListeners(img, 'load'));
                                    cbs.forEach((cb) => cb());
                                },
                                resolveError: () => {
                                    img.complete = true;
                                    img.naturalHeight = 0;
                                    const cbs = Array.from(imgListeners(img, 'error'));
                                    cbs.forEach((cb) => cb());
                                }
                            });
                        }
                        sec.appendChild(img);
                    }
                    el.appendChild(sec);
                }
            };
            const imgListeners = (node: MockElement, type: string): Set<() => void> => {
                return (node as any).__getListeners(type);
            };
            (el as any).__getListeners = (type: string) => listeners.get(type) ?? new Set<() => void>();
            el.classList = createClassList(el);
            return el;
        };

        this.headEl = makeElement('head');
        this.bodyEl = makeElement('body');
        this.docEl = makeElement('html');
        this.docEl.appendChild(this.headEl);
        this.docEl.appendChild(this.bodyEl);
        Object.defineProperty(this.docEl, 'scrollHeight', {
            get: () => {
                self.scrollHeightReads += 1;
                return self.sections.reduce((sum, sec) => sum + (sec.offsetHeight || 0), 0);
            }
        });
        Object.defineProperty(this.bodyEl, 'scrollHeight', {
            get: () => {
                self.scrollHeightReads += 1;
                return self.sections.reduce((sum, sec) => sum + (sec.offsetHeight || 0), 0);
            }
        });
        Object.defineProperty(this.docEl, 'scrollWidth', {
            get: () => self.sections.reduce((sum, sec) => sum + (sec.scrollWidth || 0), 0)
        });
        Object.defineProperty(this.bodyEl, 'scrollWidth', {
            get: () => self.sections.reduce((sum, sec) => sum + (sec.scrollWidth || 0), 0)
        });

        (globalThis as any).Element = class Element {};
        (globalThis as any).HTMLImageElement = class HTMLImageElement extends (globalThis as any).Element {};
        (globalThis as any).SVGImageElement = class SVGImageElement extends (globalThis as any).Element {};

        (globalThis as any).document = {
            head: this.headEl,
            body: this.bodyEl,
            documentElement: this.docEl,
            createElement: (tag: string) => makeElement(tag),
            getElementById: (id: string) => {
                const search = (node: MockElement): MockElement | null => {
                    if (node.id === id) return node;
                    for (const child of node.children) {
                        const found = search(child);
                        if (found) return found;
                    }
                    return null;
                };
                return search(this.docEl);
            },
            querySelector: (selector: string) => this.docEl.querySelector(selector),
            querySelectorAll: (selector: string) => this.docEl.querySelectorAll(selector)
        };

        (globalThis as any).window = {
            innerWidth: 400,
            innerHeight: 800,
            devicePixelRatio: 1,
            get scrollX() { return self.scrollX; },
            get scrollY() { return self.scrollY; },
            getSelection: () => ({
                get isCollapsed() { return self.selectionCollapsed; },
                get rangeCount() { return self.selectionRangeCount; },
                toString: () => self.selectionText,
                getRangeAt: () => ({
                    startContainer: { parentElement: self.sections[0]?.querySelector('p') ?? self.bodyEl },
                    startOffset: 0,
                    endOffset: self.selectionText.length,
                    getBoundingClientRect: () => ({ left: 10, top: 20, right: 110, bottom: 40, width: 100, height: 20 }),
                    getClientRects: () => [{ left: 10, top: 20, right: 110, bottom: 40, width: 100, height: 20 }]
                }),
                removeAllRanges: () => {
                    self.removeAllRangesCalls += 1;
                    self.selectionCollapsed = true;
                    self.selectionRangeCount = 0;
                    self.selectionText = '';
                }
            }),
            location: {
                get href() { return self.currentHref; }
            },
            history: {
                replaceState: (_state: any, _title: string, url?: string | URL | null) => {
                    const nextUrl = String(url ?? '');
                    self.historyCalls.push(nextUrl);
                    self.currentHref = nextUrl;
                }
            },
            scrollTo: (optsOrX: any, y?: number) => {
                if (typeof optsOrX === 'object' && optsOrX !== null) {
                    if (typeof optsOrX.left === 'number') self.scrollX = optsOrX.left;
                    if (typeof optsOrX.top === 'number') self.scrollY = optsOrX.top;
                } else {
                    self.scrollX = Number(optsOrX) || 0;
                    self.scrollY = Number(y) || 0;
                }
            },
            addEventListener: (type: string, cb: () => void) => {
                let set = self.windowListeners.get(type);
                if (!set) {
                    set = new Set();
                    self.windowListeners.set(type, set);
                }
                set.add(cb);
            },
            removeEventListener: (type: string, cb: () => void) => {
                self.windowListeners.get(type)?.delete(cb);
            },
            ReaderBridge: {
                onNativeEvent: (type: string, payloadJson: string) => {
                    const data = payloadJson ? JSON.parse(payloadJson) : {};
                    self.outboundEvents.push({ type, data });
                }
            }
        };

        (globalThis as any).requestAnimationFrame = (cb: FrameRequestCallback): number => {
            const id = self.nextRafId++;
            self.rafQueue.set(id, cb);
            return id;
        };

        (globalThis as any).cancelAnimationFrame = (id: number): void => {
            if (self.rafQueue.delete(id)) {
                self.cancelledRafIds.push(id);
            }
        };

        (globalThis as any).performance = {
            now: () => self.now
        };
    }

    setViewport(width: number, height: number): void {
        (globalThis as any).window.visualViewport = { width, height };
    }

    setSectionHeight(chapterIndex: number, height: number): void {
        this.sectionHeights.set(chapterIndex, height);
        for (const sec of this.sections) {
            if (sec.getAttribute('data-chapter-index') === String(chapterIndex)) {
                this.applySectionLayout(sec);
            }
        }
    }

    applySectionLayout(sec: MockElement): void {
        const self = this;
        const chapterIndex = Number(sec.getAttribute('data-chapter-index'));
        const height = this.sectionHeights.get(chapterIndex) ?? sec.offsetHeight ?? 2400;
        sec.offsetHeight = height;
        const sectionTop = (): number => {
            let top = 0;
            for (const candidate of self.sections) {
                if (candidate === sec) break;
                top += candidate.offsetHeight || 0;
            }
            return top;
        };
        sec.getBoundingClientRect = () => {
            const top = sectionTop();
            return {
                left: 0,
                right: 400,
                top: top - self.scrollY,
                bottom: top + height - self.scrollY,
                width: 400,
                height
            };
        };
        const blocks = sec.querySelectorAll('p');
        blocks.forEach((block, index) => {
            block.getBoundingClientRect = () => {
                const top = sectionTop() + index * 80;
                const left = index * 220;
                return {
                    left,
                    right: left + 200,
                    top: top - self.scrollY,
                    bottom: top + 80 - self.scrollY,
                    width: 200,
                    height: 80
                };
            };
        });
    }

    mountInitialSection(chapterIndex: number, options?: { slowImgSrc?: string; blocks?: number; scrollWidth?: number }): MockElement {
        const blocksCount = options?.blocks ?? 5;
        const paragraphs = Array.from({ length: blocksCount }, (_, idx) => `<p>Block ${idx}</p>`).join('');
        const imgTag = options?.slowImgSrc ? `<img data-slow="true" src="${options.slowImgSrc}"/>` : '';
        const container = (globalThis as any).document.createElement('div') as MockElement;
        container.innerHTML = `<section id="chapter-${chapterIndex}" class="mr-chapter" data-chapter-index="${chapterIndex}">${paragraphs}${imgTag}</section>`;
        const sec = container.firstElementChild!;
        if (options?.scrollWidth !== undefined) {
            sec.scrollWidth = options.scrollWidth;
        }
        this.bodyEl.appendChild(sec);
        return sec;
    }

    dispatchWindowEvent(type: string): void {
        const set = this.windowListeners.get(type);
        if (!set) return;
        for (const cb of Array.from(set)) {
            cb();
        }
    }

    activateSelection(text = 'Selected passage'): void {
        this.selectionText = text;
        this.selectionCollapsed = false;
        this.selectionRangeCount = 1;
        syncSelectionCoordinates(false);
    }

    async flushMicrotasks(turns = 20): Promise<void> {
        for (let i = 0; i < turns; i++) {
            await Promise.resolve();
        }
    }

    async flushNextRaf(timestamp: number = 16): Promise<boolean> {
        await this.flushMicrotasks();
        const first = this.rafQueue.entries().next();
        if (first.done) return false;
        const [id, cb] = first.value;
        this.rafQueue.delete(id);
        this.now = timestamp;
        cb(timestamp);
        await this.flushMicrotasks();
        return true;
    }

    async flushFrame(timestamp: number): Promise<number> {
        await this.flushMicrotasks();
        const entries = Array.from(this.rafQueue.entries());
        this.rafQueue.clear();
        this.now = timestamp;
        for (const [, cb] of entries) {
            cb(timestamp);
        }
        await this.flushMicrotasks();
        return entries.length;
    }

    async flushAllRafs(maxSteps = 20): Promise<number> {
        let count = 0;
        while (count < maxSteps) {
            const ran = await this.flushNextRaf();
            if (!ran) break;
            count++;
        }
        return count;
    }
}

function buildChapterBundle(
    chapterIndex: number,
    options?: {
        slowImgSrc?: string;
        sizedImg?: boolean;
        blocks?: number;
        externalCssUrls?: string[];
        inlineCss?: string;
    }
): ChapterBundlePayload {
    const blocksCount = options?.blocks ?? 5;
    const paragraphs = Array.from({ length: blocksCount }, (_, idx) => `<p>Chapter ${chapterIndex} block ${idx}</p>`).join('');
    const sizeAttrs = options?.sizedImg ? ' width="800" height="1200"' : '';
    const imgTag = options?.slowImgSrc ? `<img data-slow="true" src="${options.slowImgSrc}"${sizeAttrs}/>` : '';
    return {
        chapterIndex,
        externalCssUrls: options?.externalCssUrls ?? [],
        inlineCss: options?.inlineCss ?? '',
        bodyClasses: [],
        sectionHtml: `<section id="chapter-${chapterIndex}" class="mr-chapter" data-chapter-index="${chapterIndex}">${paragraphs}${imgTag}</section>`
    };
}

describe('StageManager Async Initialization, stageEpoch Guard & Seek Race Elimination', () => {
    let harness: TestStageHarness;
    let manager: StageManager;

    let origWindow: any;
    let origDocument: any;
    let origRaf: any;
    let origCancelRaf: any;
    let origFetch: any;
    let origElement: any;
    let origHtmlImg: any;
    let origSvgImg: any;
    let origPerformance: any;

    beforeEach(() => {
        origWindow = (globalThis as any).window;
        origDocument = (globalThis as any).document;
        origRaf = (globalThis as any).requestAnimationFrame;
        origCancelRaf = (globalThis as any).cancelAnimationFrame;
        origFetch = (globalThis as any).fetch;
        origElement = (globalThis as any).Element;
        origHtmlImg = (globalThis as any).HTMLImageElement;
        origSvgImg = (globalThis as any).SVGImageElement;
        origPerformance = (globalThis as any).performance;

        _resetInboundBridgeForTesting();
        harness = new TestStageHarness();
        harness.install();

        (globalThis as any).fetch = () => Promise.resolve({
            ok: false,
            status: 404,
            json: async () => ({}),
            text: async () => ''
        });

        readerStore.update('layout', { mode: 'paged', animation: 'none', scrollStepFraction: 0.9 });
        setMetadata({
            bookUuid: 'book-test',
            totalChapters: 5,
            minChapterIndex: 0,
            chapterUrls: [
                'https://reader.aperire.local/books/book-test/ch0.xhtml?__chapter=0',
                'https://reader.aperire.local/books/book-test/ch1.xhtml?__chapter=1',
                'https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2',
                'https://reader.aperire.local/books/book-test/ch3.xhtml?__chapter=3',
                'https://reader.aperire.local/books/book-test/ch4.xhtml?__chapter=4',
            ]
        });

        manager = new StageManager();
    });

    afterEach(() => {
        manager.destroy();
        clearSelection();
        _resetInboundBridgeForTesting();
        readerStore.update('layout', { ...DEFAULT_READER_STATE.layout });
        setMetadata({ ...DEFAULT_READER_STATE.metadata });
        (globalThis as any).window = origWindow;
        (globalThis as any).document = origDocument;
        (globalThis as any).requestAnimationFrame = origRaf;
        (globalThis as any).cancelAnimationFrame = origCancelRaf;
        (globalThis as any).fetch = origFetch;
        (globalThis as any).Element = origElement;
        (globalThis as any).HTMLImageElement = origHtmlImg;
        (globalThis as any).SVGImageElement = origSvgImg;
        (globalThis as any).performance = origPerformance;
    });

    it('should invalidate delayed navigate continuation when a newer navigate supersedes it', async () => {
        const slowCh0Img = 'https://reader.aperire.local/books/book-test/slow-ch0.jpg';
        manager.cache.set(0, buildChapterBundle(0, { slowImgSrc: slowCh0Img }));
        manager.cache.set(1, buildChapterBundle(1));

        const nav0 = manager.navigate({
            requestId: 1,
            chapterIndex: 0,
            url: 'https://reader.aperire.local/books/book-test/ch0.xhtml?__chapter=0',
            initialProgress: 0.25
        });
        await harness.flushMicrotasks();

        expect(manager.isTransitioning()).toBe(true);
        expect(manager.isStageSettled()).toBe(false);
        expect(manager.getStageEpoch()).toBe(1);

        const nav1 = manager.navigate({
            requestId: 2,
            chapterIndex: 1,
            url: 'https://reader.aperire.local/books/book-test/ch1.xhtml?__chapter=1',
            initialProgress: 0.75
        });

        await harness.flushAllRafs();
        await Promise.all([nav0, nav1]);

        expect(manager.getCurrentChapterIndex()).toBe(1);
        expect(manager.isStageSettled()).toBe(true);
        expect(manager.isTransitioning()).toBe(false);
        const offsetAfterNav = manager.pagedLayout.getCurrentOffsetX();
        expect(offsetAfterNav).toBeGreaterThan(0);

        harness.pendingImages.get(slowCh0Img)!.resolveLoad();
        await harness.flushAllRafs();

        expect(manager.getCurrentChapterIndex()).toBe(1);
        expect(manager.pagedLayout.getCurrentOffsetX()).toBe(offsetAfterNav);
        expect(manager.isTransitioning()).toBe(false);

        const ackEvents = harness.outboundEvents.filter((e) => e.type === 'NAV_ACK');
        expect(ackEvents).toEqual([
            { type: 'NAV_ACK', data: { requestId: 2, chapterIndex: 1, success: true } }
        ]);
        const progressChapters = harness.outboundEvents
            .filter((e) => e.type === 'PROGRESS_CHANGED')
            .map((e) => e.data.chapterIndex);
        expect(progressChapters.every((idx) => idx === 1)).toBe(true);
    });

    it('should not set isStageInitialized or history.replaceState before loadChapter completes, and roll back cleanly on failure', async () => {
        let rejectFetch!: (err: Error) => void;
        (globalThis as any).fetch = () => new Promise((_res, rej) => {
            rejectFetch = rej;
        });

        const navPromise = manager.navigate({
            requestId: 10,
            chapterIndex: 2,
            url: 'https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2'
        });

        expect(manager.isTransitioning()).toBe(true);
        expect(manager.isStageSettled()).toBe(false);
        expect(harness.historyCalls.length).toBe(0);

        rejectFetch(new Error('Network down'));

        await expect(navPromise).rejects.toThrow('Network down');
        expect(harness.historyCalls.length).toBe(0);
        expect(manager.isStageSettled()).toBe(false);
        expect(manager.isTransitioning()).toBe(false);
        expect(manager.getStagePhase()).toEqual({ kind: 'uninitialized' });
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 10, chapterIndex: 2, success: false, error: 'Network down' }
        });
    });

    it('should roll back cleanly when loadChapter returns null on uninitialized stage', async () => {
        const loadSpy = spyOn(manager.cache, 'loadChapter').mockResolvedValueOnce(null);

        await manager.navigate({
            requestId: 11,
            chapterIndex: 2
        });

        expect(harness.historyCalls.length).toBe(0);
        expect(manager.isStageSettled()).toBe(false);
        expect(manager.isTransitioning()).toBe(false);
        expect(manager.getStagePhase()).toEqual({ kind: 'uninitialized' });
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 11, chapterIndex: 2, success: false, error: 'Chapter bundle load failed' }
        });
        loadSpy.mockRestore();
    });

    it('should preserve previously settled chapter when subsequent navigate fails during loadChapter', async () => {
        manager.cache.set(0, buildChapterBundle(0));
        const initNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushAllRafs();
        await initNav;
        harness.historyCalls.length = 0;
        expect(manager.isStageSettled()).toBe(true);
        expect(manager.getCurrentChapterIndex()).toBe(0);

        (globalThis as any).fetch = () => Promise.reject(new Error('404 Not Found'));

        await expect(manager.navigate({
            requestId: 12,
            chapterIndex: 3,
            url: 'https://reader.aperire.local/books/book-test/ch3.xhtml?__chapter=3'
        })).rejects.toThrow('404 Not Found');

        expect(manager.getCurrentChapterIndex()).toBe(0);
        expect(manager.isStageSettled()).toBe(true);
        expect(manager.isTransitioning()).toBe(false);
        expect(harness.historyCalls).toEqual([]);
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 12, chapterIndex: 3, success: false, error: '404 Not Found' }
        });
    });

    it('should defer history.replaceState and settled state until loadChapter + mount + rAF complete for unsized images, and skip blocking for pre-sized images', async () => {
        let resolveFetch!: (val: { ok: boolean; status: number; json: () => Promise<ChapterBundlePayload> }) => void;
        (globalThis as any).fetch = () => new Promise((res) => {
            resolveFetch = res;
        });

        const slowCh2Img = 'https://reader.aperire.local/books/book-test/slow-ch2.jpg';
        const navPromise = manager.navigate({
            requestId: 15,
            chapterIndex: 2,
            url: 'https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2',
            initialProgress: 0.5
        });

        expect(harness.historyCalls).toEqual([]);
        expect(manager.isStageSettled()).toBe(false);
        expect(manager.isTransitioning()).toBe(true);

        resolveFetch({
            ok: true,
            status: 200,
            json: async () => buildChapterBundle(2, { slowImgSrc: slowCh2Img, sizedImg: false })
        });
        await harness.flushMicrotasks();

        expect(harness.historyCalls).toEqual(['https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2']);
        expect(manager.isTransitioning()).toBe(true);
        expect(manager.isStageSettled()).toBe(false);

        harness.pendingImages.get(slowCh2Img)!.resolveLoad();
        await harness.flushAllRafs();
        await navPromise;

        expect(manager.isTransitioning()).toBe(false);
        expect(manager.isStageSettled()).toBe(true);
        expect(manager.getCurrentChapterIndex()).toBe(2);
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 15, chapterIndex: 2, success: true }
        });

        const slowSizedImg = 'https://reader.aperire.local/books/book-test/slow-sized-ch3.jpg';
        manager.cache.set(3, buildChapterBundle(3, { slowImgSrc: slowSizedImg, sizedImg: true }));
        const navSized = manager.navigate({
            requestId: 16,
            chapterIndex: 3,
            url: 'https://reader.aperire.local/books/book-test/ch3.xhtml?__chapter=3'
        });
        await harness.flushAllRafs();
        await navSized;

        expect(manager.isStageSettled()).toBe(true);
        expect(manager.getCurrentChapterIndex()).toBe(3);
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 16, chapterIndex: 3, success: true }
        });
    });

    it('should hold transition lock during restoreProgress image wait + rAF and block unpositioned 0% progress leaks', async () => {
        const slowCh0Img = 'https://reader.aperire.local/books/book-test/slow-restore.jpg';
        manager.cache.set(0, buildChapterBundle(0, { slowImgSrc: slowCh0Img }));
        const initialNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushMicrotasks();
        harness.pendingImages.get(slowCh0Img)!.resolveLoad();
        await harness.flushAllRafs();
        await initialNav;
        harness.outboundEvents.length = 0;

        const imgEl = harness.sections[0].querySelectorAll('img')[0]!;
        imgEl.complete = false;
        const restorePromise = manager.restoreProgress(0.65, 3, 20, 0);

        expect(manager.isTransitioning()).toBe(true);

        harness.dispatchWindowEvent('scroll');
        harness.dispatchWindowEvent('resize');
        await harness.flushAllRafs();

        expect(manager.isTransitioning()).toBe(true);
        expect(harness.outboundEvents.filter((e) => e.type === 'PROGRESS_CHANGED')).toEqual([]);

        harness.pendingImages.get(slowCh0Img)!.resolveLoad();
        await harness.flushMicrotasks();
        expect(manager.isTransitioning()).toBe(true);

        harness.dispatchWindowEvent('scroll');
        await harness.flushAllRafs();
        await restorePromise;

        expect(manager.isTransitioning()).toBe(false);
        expect(manager.isStageSettled()).toBe(true);

        const progressEvents = harness.outboundEvents.filter((e) => e.type === 'PROGRESS_CHANGED');
        expect(progressEvents.length).toBeGreaterThanOrEqual(1);
        expect(progressEvents[0].data.epoch).toBe(20);
        expect(progressEvents[0].data.progress).toBeGreaterThan(0);
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 20, chapterIndex: 0, success: true }
        });
    });

    it('should release transition lock cleanly if restoreProgress throws inside layout engine', async () => {
        manager.cache.set(0, buildChapterBundle(0));
        const initNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushAllRafs();
        await initNav;
        harness.outboundEvents.length = 0;

        const spy = spyOn(manager.pagedLayout, 'restoreProgress').mockImplementationOnce(() => {
            throw new Error('Layout explode');
        });

        const restorePromise = manager.restoreProgress(0.5, 2, 25, 0);
        await harness.flushAllRafs();

        await expect(restorePromise).rejects.toThrow('Layout explode');
        expect(manager.isTransitioning()).toBe(false);
        expect(manager.isStageSettled()).toBe(true);
        expect(harness.outboundEvents).toContainEqual({
            type: 'NAV_ACK',
            data: { requestId: 25, chapterIndex: 0, success: false, error: 'Layout explode' }
        });

        spy.mockRestore();
    });

    it('should cancel pending transition rAFs when a new stageEpoch begins', async () => {
        manager.cache.set(1, buildChapterBundle(1));
        manager.cache.set(2, buildChapterBundle(2));

        const nav1 = manager.navigate({ requestId: 30, chapterIndex: 1, url: 'https://reader.aperire.local/books/book-test/ch1.xhtml?__chapter=1' });
        await harness.flushMicrotasks();

        const pendingBeforeCancel = Array.from(harness.rafQueue.keys());
        expect(pendingBeforeCancel.length).toBeGreaterThan(0);

        const nav2 = manager.navigate({ requestId: 31, chapterIndex: 2, url: 'https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2' });
        await harness.flushAllRafs();

        await Promise.all([nav1, nav2]);

        expect(harness.cancelledRafIds.some((id) => pendingBeforeCancel.includes(id))).toBe(true);
        expect(manager.getCurrentChapterIndex()).toBe(2);
        const acks = harness.outboundEvents.filter((e) => e.type === 'NAV_ACK');
        expect(acks).toEqual([
            { type: 'NAV_ACK', data: { requestId: 31, chapterIndex: 2, success: true } }
        ]);
    });

    it('should delegate same-chapter navigate during pending image wait to restoreProgress without re-fetching chapter 0', async () => {
        const slowCh0Img = 'https://reader.aperire.local/books/book-test/slow-same-ch.jpg';
        manager.cache.set(0, buildChapterBundle(0, { slowImgSrc: slowCh0Img }));
        const fetchedUrls: string[] = [];
        (globalThis as any).fetch = (url: string) => {
            fetchedUrls.push(String(url));
            return Promise.resolve({ ok: false, status: 404, json: async () => ({}), text: async () => '' });
        };

        const firstNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushMicrotasks();
        expect(manager.isTransitioning()).toBe(true);

        const sameChapterSeek = manager.navigate({
            requestId: 2,
            chapterIndex: 0,
            initialProgress: 0.5
        });

        expect(fetchedUrls.some((u) => u.includes('ch0'))).toBe(false);
        expect(manager.getStageEpoch()).toBe(2);

        harness.pendingImages.get(slowCh0Img)!.resolveLoad();
        await harness.flushAllRafs();
        await Promise.all([firstNav, sameChapterSeek]);

        expect(manager.isTransitioning()).toBe(false);
        expect(manager.isStageSettled()).toBe(true);
        expect(manager.pagedLayout.getCurrentOffsetX()).toBeGreaterThan(0);
        const acks = harness.outboundEvents.filter((e) => e.type === 'NAV_ACK');
        expect(acks).toEqual([
            { type: 'NAV_ACK', data: { requestId: 2, chapterIndex: 0, success: true } }
        ]);
    });

    it('should invalidate pending async continuations and cancel all rAFs on destroy()', async () => {
        let resolveFetch!: (val: { ok: boolean; status: number; json: () => Promise<ChapterBundlePayload> }) => void;
        (globalThis as any).fetch = () => new Promise((res) => {
            resolveFetch = res;
        });

        const navPromise = manager.navigate({
            requestId: 50,
            chapterIndex: 1,
            url: 'https://reader.aperire.local/books/book-test/ch1.xhtml?__chapter=1'
        });

        manager.destroy();

        resolveFetch({
            ok: true,
            status: 200,
            json: async () => buildChapterBundle(1)
        });
        await harness.flushAllRafs();
        await navPromise;

        expect(manager.isStageSettled()).toBe(false);
        expect(manager.isTransitioning()).toBe(false);
        expect(harness.historyCalls).toEqual([]);
        expect(harness.outboundEvents).toEqual([]);
    });

    it('should invalidate stale navigate whose loadChapter resolves or rejects after a newer epoch begins', async () => {
        let rejectCh1!: (err: Error) => void;
        let resolveCh2!: (val: { ok: boolean; status: number; json: () => Promise<ChapterBundlePayload> }) => void;

        (globalThis as any).fetch = (url: string) => {
            if (url.includes('ch1')) {
                return new Promise((_res, rej) => { rejectCh1 = rej; });
            }
            if (url.includes('ch2')) {
                return new Promise((res) => { resolveCh2 = res; });
            }
            return Promise.resolve({ ok: false, status: 404, json: async () => ({}), text: async () => '' });
        };

        const nav1 = manager.navigate({ requestId: 60, chapterIndex: 1, url: 'https://reader.aperire.local/books/book-test/ch1.xhtml?__chapter=1' });
        const nav2 = manager.navigate({ requestId: 61, chapterIndex: 2, url: 'https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2' });

        rejectCh1(new Error('Stale ch1 timeout'));
        await expect(nav1).resolves.toBeUndefined();
        expect(manager.isTransitioning()).toBe(true);
        expect(harness.historyCalls).toEqual([]);

        resolveCh2({
            ok: true,
            status: 200,
            json: async () => buildChapterBundle(2)
        });
        await harness.flushAllRafs();
        await nav2;

        expect(manager.getCurrentChapterIndex()).toBe(2);
        expect(manager.isTransitioning()).toBe(false);
        expect(manager.isStageSettled()).toBe(true);
        expect(harness.historyCalls).toEqual(['https://reader.aperire.local/books/book-test/ch2.xhtml?__chapter=2']);
        expect(harness.outboundEvents.filter((e) => e.type === 'NAV_ACK')).toEqual([
            { type: 'NAV_ACK', data: { requestId: 61, chapterIndex: 2, success: true } }
        ]);
    });

    it('should abort stale restoreProgress without unlocking or corrupting a superseding navigate', async () => {
        const slowCh0Img = 'https://reader.aperire.local/books/book-test/slow-restore-race.jpg';
        harness.mountInitialSection(0, { slowImgSrc: slowCh0Img });
        manager.cache.set(1, buildChapterBundle(1));

        const staleRestore = manager.restoreProgress(0.8, undefined, 70, 0);
        expect(manager.isTransitioning()).toBe(true);

        const navCh1 = manager.navigate({
            requestId: 71,
            chapterIndex: 1,
            url: 'https://book.epub.local/ch1.xhtml',
            initialProgress: 0.25
        });

        await harness.flushAllRafs();
        await navCh1;

        harness.pendingImages.get(slowCh0Img)!.resolveLoad();
        await harness.flushAllRafs();
        await staleRestore;

        expect(manager.getCurrentChapterIndex()).toBe(1);
        expect(manager.isTransitioning()).toBe(false);
        expect(harness.outboundEvents.filter((e) => e.type === 'NAV_ACK')).toEqual([
            { type: 'NAV_ACK', data: { requestId: 71, chapterIndex: 1, success: true } }
        ]);
    });

    it('should reuse identical external chapter stylesheet links across chapters and reset cleanly via resetStage()', async () => {
        const doc = (globalThis as any).document;
        const styleEl = doc.createElement('style');
        styleEl.id = 'mr-chapter-style';
        doc.head.appendChild(styleEl);

        const sharedCss = 'https://reader.aperire.local/books/book-test/Styles/main.css';
        manager.cache.set(0, buildChapterBundle(0, { externalCssUrls: [sharedCss], inlineCss: '.ch0 { color: red; }' }));
        manager.cache.set(1, buildChapterBundle(1, { externalCssUrls: [sharedCss], inlineCss: '.ch1 { color: blue; }' }));

        const nav0 = manager.navigate({ requestId: 80, chapterIndex: 0 });
        await harness.flushAllRafs();
        await nav0;

        const linksAfterCh0 = doc.head.querySelectorAll('link[data-mr-chapter-css="true"]');
        expect(linksAfterCh0.length).toBe(1);
        expect(linksAfterCh0[0].getAttribute('href')).toBe(sharedCss);
        expect(styleEl.textContent).toBe('.ch0 { color: red; }');

        const nav1 = manager.navigate({ requestId: 81, chapterIndex: 1 });
        await harness.flushAllRafs();
        await nav1;

        const linksAfterCh1 = doc.head.querySelectorAll('link[data-mr-chapter-css="true"]');
        expect(linksAfterCh1.length).toBe(1);
        expect(linksAfterCh1[0]).toBe(linksAfterCh0[0]);
        expect(styleEl.textContent).toBe('.ch1 { color: blue; }');

        manager.resetStage();
        expect(doc.head.querySelectorAll('link[data-mr-chapter-css="true"]').length).toBe(0);
        expect(styleEl.textContent).toBe('');
        expect(harness.sections.length).toBe(0);
        expect(manager.cache.has(0)).toBe(false);
        expect(manager.isStageSettled()).toBe(false);
    });

    it('should force clear active selection before async load and before mount on cross-chapter navigate()', async () => {
        manager.cache.set(0, buildChapterBundle(0));
        const initNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushAllRafs();
        await initNav;

        let resolveFetch!: (val: { ok: boolean; status: number; json: () => Promise<ChapterBundlePayload> }) => void;
        (globalThis as any).fetch = () => new Promise((res) => {
            resolveFetch = res;
        });

        harness.activateSelection('Cross chapter selection');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        const navPromise = manager.navigate({
            requestId: 100,
            chapterIndex: 1,
            url: 'https://reader.aperire.local/books/book-test/ch1.xhtml?__chapter=1'
        });

        expect(isSelectionActive()).toBe(false);
        expect(harness.selectionCollapsed).toBe(true);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });

        harness.activateSelection('Mid-flight selection');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        resolveFetch({
            ok: true,
            status: 200,
            json: async () => buildChapterBundle(1)
        });
        await harness.flushAllRafs();
        await navPromise;

        expect(manager.getCurrentChapterIndex()).toBe(1);
        expect(isSelectionActive()).toBe(false);
        expect(harness.selectionCollapsed).toBe(true);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });
    });

    it('should force clear active selection on same-chapter navigate() and direct restoreProgress()', async () => {
        manager.cache.set(0, buildChapterBundle(0));
        const initNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushAllRafs();
        await initNav;

        harness.activateSelection('Same chapter jump selection');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        const sameChapterPromise = manager.navigate({
            requestId: 101,
            chapterIndex: 0,
            initialProgress: 0.5
        });

        expect(isSelectionActive()).toBe(false);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });

        await harness.flushAllRafs();
        await sameChapterPromise;

        harness.activateSelection('Direct restore selection');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        const restorePromise = manager.restoreProgress(0.75, 2, 102, 0);
        expect(isSelectionActive()).toBe(false);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });

        await harness.flushAllRafs();
        await restorePromise;
    });

    it('should force clear active selection on onPageModeChanged() before re-mounting layout engine', async () => {
        manager.cache.set(0, buildChapterBundle(0));
        const initNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushAllRafs();
        await initNav;

        harness.activateSelection('Before scroll switch');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        let activeDuringMount: boolean | null = null;
        const mountSpy = spyOn(manager.scrollLayout, 'mount').mockImplementation(() => {
            activeDuringMount = isSelectionActive();
        });
        const restoreSpy = spyOn(manager.scrollLayout, 'restoreProgress').mockImplementation(() => {});

        readerStore.update('layout', { mode: 'scroll', animation: 'none', scrollStepFraction: 0.9 });
        manager.onPageModeChanged(true);

        expect(activeDuringMount).toBe(false);
        expect(isSelectionActive()).toBe(false);
        expect(harness.selectionCollapsed).toBe(true);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });

        mountSpy.mockRestore();
        restoreSpy.mockRestore();

        const visibleSpy = spyOn(manager.scrollLayout, 'getVisibleBlockIndex').mockReturnValueOnce(1);
        harness.activateSelection('Before paged switch');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        readerStore.update('layout', { mode: 'paged', animation: 'none', scrollStepFraction: 0.9 });
        manager.onPageModeChanged(false);

        expect(isSelectionActive()).toBe(false);
        expect(harness.selectionCollapsed).toBe(true);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });

        visibleSpy.mockRestore();
    });

    it('should force clear active selection on destroy()', async () => {
        manager.cache.set(0, buildChapterBundle(0));
        const initNav = manager.navigate({ requestId: 1, chapterIndex: 0 });
        await harness.flushAllRafs();
        await initNav;

        harness.activateSelection('Selection at destroy');
        expect(isSelectionActive()).toBe(true);
        harness.outboundEvents.length = 0;

        manager.destroy();

        expect(isSelectionActive()).toBe(false);
        expect(harness.selectionCollapsed).toBe(true);
        expect(harness.removeAllRangesCalls).toBeGreaterThanOrEqual(1);
        expect(harness.outboundEvents).toContainEqual({
            type: 'TEXT_SELECTION_CHANGED',
            data: { active: false }
        });
    });

    it('should emit STAGE_READY even when requestId is 0 and reuse retained section after resetStage(true)', async () => {
        setMetadata({ bookUuid: 'book-fast-reenter', totalChapters: 2, minChapterIndex: 0, chapterUrls: ['https://reader.aperire.local/ch0', 'https://reader.aperire.local/ch1'] });
        manager.cache.set(0, buildChapterBundle(0));

        const firstNav = manager.navigate({ requestId: 0, chapterIndex: 0 });
        await harness.flushAllRafs();
        await firstNav;

        expect(harness.outboundEvents).toContainEqual({
            type: 'STAGE_READY',
            data: { chapterIndex: 0, bookUuid: 'book-fast-reenter' }
        });
        const firstSection = harness.sections[0];
        expect(firstSection).toBeDefined();

        manager.resetStage(true);
        expect(harness.sections.length).toBe(0);

        const secondNav = manager.navigate({ requestId: 0, chapterIndex: 0 });
        await harness.flushAllRafs();
        await secondNav;

        expect(harness.sections[0]).toBe(firstSection);
    });

    it('should apply mr-fixed-layout scale variables for fixed-layout chapter bundles', async () => {
        manager.cache.set(0, {
            chapterIndex: 0,
            externalCssUrls: [],
            inlineCss: '',
            bodyClasses: [],
            sectionHtml: '<section class="mr-chapter" id="chapter-0" data-chapter-index="0"><div id="page">Comic</div></section>',
            isFixedLayout: true,
            viewportWidth: 800,
            viewportHeight: 1600
        });

        const navPromise = manager.navigate({ requestId: 31, chapterIndex: 0 });
        await harness.flushAllRafs();
        await navPromise;

        const sec = harness.sections[0];
        expect(sec.classList.contains('mr-fixed-layout')).toBe(true);
        expect(sec.getAttribute('data-fixed-width')).toBe('800');
        expect(sec.getAttribute('data-fixed-height')).toBe('1600');
    });

    it('should scroll to targetAnchor on navigate and via scrollToAnchor()', async () => {
        manager.cache.set(0, {
            chapterIndex: 0,
            externalCssUrls: [],
            inlineCss: '',
            bodyClasses: [],
            sectionHtml: '<section class="mr-chapter" id="chapter-0" data-chapter-index="0"><p id="intro">Intro</p><p id="sec2">Section 2</p></section>'
        });

        const navPromise = manager.navigate({ requestId: 32, chapterIndex: 0, targetAnchor: 'sec2' });
        await harness.flushAllRafs();
        await navPromise;

        expect(manager.isStageSettled()).toBe(true);
        expect(manager.scrollToAnchor('missing-id')).toBe(false);
    });

    it('should route handleDragEnd to Bridge.onPageTurnRequest when native page turn animation is active', async () => {
        readerStore.update('layout', { mode: 'paged', animation: 'cover', progression: 'ltr' });
        manager.cache.set(0, buildChapterBundle(0));
        const navPromise = manager.navigate({ requestId: 33, chapterIndex: 0 });
        await harness.flushAllRafs();
        await navPromise;

        harness.outboundEvents.length = 0;
        const turnNextSpy = spyOn(manager, 'turnNextPage');
        const turnPrevSpy = spyOn(manager, 'turnPrevPage');

        manager.handleDragEnd(-220, 120);
        manager.handleDragEnd(220, 120);

        expect(turnNextSpy).not.toHaveBeenCalled();
        expect(turnPrevSpy).not.toHaveBeenCalled();
        expect(harness.outboundEvents).toContainEqual({
            type: 'PAGE_TURN_REQUEST',
            data: { forward: true, tapFractionX: 0.5, tapFractionY: 0.5 }
        });
        expect(harness.outboundEvents).toContainEqual({
            type: 'PAGE_TURN_REQUEST',
            data: { forward: false, tapFractionX: 0.5, tapFractionY: 0.5 }
        });

        turnNextSpy.mockRestore();
        turnPrevSpy.mockRestore();
    });

    it('should resync scroll pagination when active section resizes or external stylesheet loads while settled', async () => {
        const origRO = (globalThis as any).ResizeObserver;
        let roCallback: ((entries: Array<{ contentRect: { width: number; height: number } }>) => void) | null = null;
        let disconnectedCount = 0;
        let observedTarget: any = null;
        (globalThis as any).ResizeObserver = class MockResizeObserver {
            constructor(cb: any) {
                roCallback = cb;
            }
            observe(target: any) {
                observedTarget = target;
            }
            disconnect() {
                disconnectedCount += 1;
            }
        };

        try {
            readerStore.update('layout', { mode: 'scroll', writingMode: 'horizontal-tb', progression: 'ltr' });
            manager.cache.set(0, {
                chapterIndex: 0,
                externalCssUrls: ['https://book.epub.local/styles/chapter.css'],
                inlineCss: '',
                bodyClasses: [],
                sectionHtml: '<section class="mr-chapter" id="chapter-0" data-chapter-index="0"><p>Paragraph</p></section>'
            });

            const navPromise = manager.navigate({ requestId: 34, chapterIndex: 0 });
            await harness.flushAllRafs();
            await navPromise;

            const sec = harness.sections[0];
            expect(observedTarget).toBe(sec);
            // Harness viewport height resolves via docEl.getBoundingClientRect().height (100px): 2400px -> 24 pages
            const initialProgress = harness.outboundEvents.filter((e) => e.type === 'PROGRESS_CHANGED').at(-1);
            expect(initialProgress?.data.totalPages).toBe(24);

            // Simulate initial RO observation at 2400 followed by late layout expansion to 4000px (40 pages)
            roCallback?.([{ contentRect: { width: 400, height: 2400 } }]);
            await harness.flushAllRafs();

            harness.outboundEvents.length = 0;
            sec.offsetHeight = 4000;
            roCallback?.([{ contentRect: { width: 400, height: 4000 } }]);
            await harness.flushAllRafs();

            const resizedProgress = harness.outboundEvents.filter((e) => e.type === 'PROGRESS_CHANGED').at(-1);
            expect(resizedProgress?.data.totalPages).toBe(40);

            // Simulate external stylesheet load changing height to 3200px (32 pages)
            harness.outboundEvents.length = 0;
            sec.offsetHeight = 3200;
            const cssLink = harness.headElements.find((el) => el.getAttribute('data-mr-chapter-css') === 'true');
            expect(cssLink).toBeDefined();
            const loadListeners = Array.from((cssLink as any).__getListeners('load')) as Array<() => void>;
            loadListeners.forEach((cb) => cb());
            await harness.flushAllRafs();

            const cssProgress = harness.outboundEvents.filter((e) => e.type === 'PROGRESS_CHANGED').at(-1);
            expect(cssProgress?.data.totalPages).toBe(32);

            const beforeDestroyDisconnects = disconnectedCount;
            manager.destroy();
            expect(disconnectedCount).toBeGreaterThan(beforeDestroyDisconnects);
        } finally {
            (globalThis as any).ResizeObserver = origRO;
        }
    });

    describe('Seamless scroll cross-chapter', () => {
        const chapterIndices = () => harness.sections.map((sec) => sec.getAttribute('data-chapter-index'));

        const setupChapters = (count: number, height = 2400) => {
            for (let i = 0; i < count; i++) {
                harness.setSectionHeight(i, height);
                manager.cache.set(i, buildChapterBundle(i));
            }
        };

        const navigateTo = async (chapterIndex: number, requestId = 1) => {
            const nav = manager.navigate({ requestId, chapterIndex });
            await harness.flushAllRafs();
            await nav;
        };

        const scrollTo = async (offset: number) => {
            harness.scrollY = offset;
            harness.dispatchWindowEvent('scroll');
            await harness.flushFrame(harness.now + 16);
        };

        const advanceAutoScroll = async (totalMs: number, stepMs = 100) => {
            const samples: number[] = [];
            let remaining = totalMs;
            while (remaining > 0) {
                const step = Math.min(stepMs, remaining);
                const ran = await harness.flushFrame(harness.now + step);
                if (ran === 0) break;
                samples.push(harness.scrollY);
                remaining -= step;
            }
            return samples;
        };

        beforeEach(() => {
            readerStore.update('layout', {
                mode: 'scroll',
                animation: 'none',
                scrollStepFraction: 0.9,
                writingMode: 'horizontal-tb'
            });
            harness.setViewport(400, 800);
        });

        afterEach(() => {
            setAutoScroll(false, 40);
        });

        it('appends the next chapter without replacing and activates it only after crossing the upper third', async () => {
            setupChapters(5);
            await navigateTo(0);
            expect(harness.sections.length).toBe(1);
            expect(manager.getCurrentChapterIndex()).toBe(0);

            harness.outboundEvents.length = 0;
            await scrollTo(800);
            expect(chapterIndices()).toEqual(['0', '1']);
            expect(manager.getCurrentChapterIndex()).toBe(0);
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);

            harness.outboundEvents.length = 0;
            await scrollTo(2200);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(chapterIndices()).toEqual(['0', '1']);
            expect(harness.outboundEvents).toContainEqual({
                type: 'CHAPTER_ACTIVATED',
                data: { chapterIndex: 1 }
            });
            const progress = harness.outboundEvents.filter((e) => e.type === 'PROGRESS_CHANGED').at(-1);
            expect(progress?.data.chapterIndex).toBe(1);
        });

        it('appends the next chapter instead of asking the host when tapping next at the document end', async () => {
            setupChapters(5);
            await navigateTo(0);
            harness.scrollY = 1600;
            harness.outboundEvents.length = 0;

            manager.turnNextPage();

            expect(chapterIndices()).toEqual(['0', '1']);
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);
        });

        it('preloads the next chapter when auto-scroll has about twenty seconds left beyond two screens', async () => {
            setupChapters(5);
            await navigateTo(0);
            expect(harness.sections.length).toBe(1);

            setAutoScroll(true, 300);
            await harness.flushNextRaf(harness.now + 16);

            expect(chapterIndices()).toEqual(['0', '1']);
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);
        });

        it('keeps the auto-scroll timeline continuous across a chapter boundary', async () => {
            setupChapters(5);
            await navigateTo(0);
            harness.outboundEvents.length = 0;

            setAutoScroll(true, 300);
            const samples = await advanceAutoScroll(16000, 100);

            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(chapterIndices()).toEqual(['0', '1', '2']);
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);
            expect(harness.outboundEvents).toContainEqual({
                type: 'CHAPTER_ACTIVATED',
                data: { chapterIndex: 1 }
            });
            expect(isAutoScrollEnabled()).toBe(true);
            expect(isAutoScrollPaused()).toBe(false);
            expect(samples.length).toBeGreaterThan(100);
            for (let i = 1; i < samples.length; i++) {
                expect(samples[i]).toBeGreaterThanOrEqual(samples[i - 1]);
                expect(samples[i] - samples[i - 1]).toBeLessThan(20);
            }
        });

        it('recycles offscreen chapters and compensates the scroll offset', async () => {
            setupChapters(5);
            await navigateTo(0);

            await scrollTo(800);
            expect(chapterIndices()).toEqual(['0', '1']);

            await scrollTo(3200);
            expect(chapterIndices()).toEqual(['0', '1', '2']);
            expect(manager.getCurrentChapterIndex()).toBe(1);

            await scrollTo(3200);
            expect(chapterIndices()).toEqual(['1', '2']);
            expect(harness.scrollY).toBe(800);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);
        });

        it('prepends the previous chapter when scrolling up near the top and compensates the offset', async () => {
            setupChapters(5);
            await navigateTo(1);
            expect(chapterIndices()).toEqual(['1']);
            expect(harness.scrollY).toBe(0);

            await scrollTo(0);
            expect(chapterIndices()).toEqual(['0', '1']);
            expect(harness.scrollY).toBe(2400);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(harness.outboundEvents.some((e) => e.type === 'PREV_CHAPTER')).toBe(false);
        });

        it('pauses at the chapter end with a retry banner when the next chapter fails to load', async () => {
            harness.setSectionHeight(0, 2400);
            harness.setSectionHeight(1, 2400);
            manager.cache.clear();
            manager.cache.set(0, buildChapterBundle(0));
            (globalThis as any).fetch = () => Promise.reject(new Error('offline'));

            await navigateTo(0);
            harness.outboundEvents.length = 0;
            setAutoScroll(true, 300);
            await advanceAutoScroll(12000, 100);

            expect(isAutoScrollPaused()).toBe(true);
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);
            const banner = harness.bodyEl.children.find((el) => el.getAttribute('data-mr-retry-banner') === 'true');
            expect(banner).toBeDefined();
            expect(harness.scrollY).toBeCloseTo(1600, 0);

            manager.cache.set(1, buildChapterBundle(1));
            const button = banner!.children.find((el) => el.tagName === 'BUTTON');
            expect(button).toBeDefined();
            const clickListeners = Array.from((button as any).__getListeners('click')) as Array<(event: any) => void>;
            clickListeners.forEach((cb) => cb({ preventDefault: () => {}, stopPropagation: () => {} }));
            await harness.flushMicrotasks();

            expect(chapterIndices()).toEqual(['0', '1']);
            expect(isAutoScrollPaused()).toBe(false);
            expect(isAutoScrollEnabled()).toBe(true);
            expect(harness.bodyEl.children.some((el) => el.getAttribute('data-mr-retry-banner') === 'true')).toBe(false);

            await advanceAutoScroll(1000, 100);
            expect(harness.scrollY).toBeGreaterThan(1600);
        });

        it('finishes auto-scroll normally at the end of the last chapter', async () => {
            setMetadata({
                bookUuid: 'book-test',
                totalChapters: 1,
                minChapterIndex: 0,
                chapterUrls: ['https://reader.aperire.local/books/book-test/ch0.xhtml?__chapter=0']
            });
            harness.setSectionHeight(0, 2400);
            manager.cache.set(0, buildChapterBundle(0));

            await navigateTo(0);
            harness.outboundEvents.length = 0;
            setAutoScroll(true, 300);
            await advanceAutoScroll(12000, 100);

            expect(harness.outboundEvents).toContainEqual({ type: 'AUTO_SCROLL_FINISHED', data: {} });
            expect(harness.outboundEvents.some((e) => e.type === 'NEXT_CHAPTER')).toBe(false);
            expect(isAutoScrollPaused()).toBe(true);
            const hint = harness.bodyEl.children.find((el) => el.textContent === '已到全书末尾');
            expect(hint).toBeDefined();
        });

        it('keeps steady auto-scroll free of per-frame layout reads', async () => {
            setupChapters(5);
            await navigateTo(0);

            let rectReads = 0;
            const section = harness.sections[0];
            const originalSectionRect = section.getBoundingClientRect;
            section.getBoundingClientRect = () => {
                rectReads += 1;
                return originalSectionRect();
            };
            for (const block of section.querySelectorAll('p')) {
                const originalBlockRect = block.getBoundingClientRect;
                block.getBoundingClientRect = () => {
                    rectReads += 1;
                    return originalBlockRect();
                };
            }

            setAutoScroll(true, 40);
            const readsAfterStart = harness.scrollHeightReads;
            await advanceAutoScroll(160, 16);

            expect(rectReads).toBe(0);
            expect(harness.scrollHeightReads).toBe(readsAfterStart);
        });

        it('compensates scroll when an image above the reading position loads with a new height', async () => {
            setMetadata({
                bookUuid: 'book-test',
                totalChapters: 1,
                minChapterIndex: 0,
                chapterUrls: ['https://reader.aperire.local/books/book-test/ch0.xhtml?__chapter=0']
            });
            const slowImgSrc = 'https://reader.aperire.local/books/book-test/slow.jpg';
            harness.setSectionHeight(0, 2400);
            manager.cache.set(0, buildChapterBundle(0, { slowImgSrc, sizedImg: true }));

            await navigateTo(0);
            await scrollTo(800);

            const img = harness.sections[0].querySelector('img');
            expect(img).toBeDefined();
            img!.getBoundingClientRect = () => ({
                left: 0,
                right: 400,
                top: 0,
                bottom: 300,
                width: 400,
                height: 300
            });
            harness.pendingImages.get(slowImgSrc)!.resolveLoad();
            await harness.flushMicrotasks();

            expect(harness.scrollY).toBe(1000);
            expect(manager.getCurrentChapterIndex()).toBe(0);
        });

        it('compensates scroll when a previous chapter resizes above the active chapter', async () => {
            const origRO = (globalThis as any).ResizeObserver;
            let roCallback: ((entries: Array<{ target?: any; contentRect: { width: number; height: number } }>) => void) | null = null;
            (globalThis as any).ResizeObserver = class MockResizeObserver {
                constructor(cb: any) {
                    roCallback = cb;
                }
                observe() {}
                unobserve() {}
                disconnect() {}
            };

            try {
                setupChapters(5);
                await navigateTo(0);
                await scrollTo(800);
                await scrollTo(2200);
                expect(manager.getCurrentChapterIndex()).toBe(1);
                expect(harness.scrollY).toBe(2200);

                const previousSection = harness.sections[0];
                harness.setSectionHeight(0, 2800);
                roCallback?.([{ target: previousSection, contentRect: { width: 400, height: 2800 } }]);
                await harness.flushMicrotasks();

                expect(harness.scrollY).toBe(2600);
                expect(manager.getCurrentChapterIndex()).toBe(1);
            } finally {
                (globalThis as any).ResizeObserver = origRO;
            }
        });

        it('keeps only the active chapter when switching between scroll and paged modes', async () => {
            setupChapters(5);
            await navigateTo(0);
            await scrollTo(800);
            await scrollTo(2200);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(chapterIndices()).toEqual(['0', '1']);

            readerStore.update('layout', { mode: 'paged', animation: 'none', scrollStepFraction: 0.9 });
            manager.onPageModeChanged(false);
            await harness.flushAllRafs();
            expect(chapterIndices()).toEqual(['1']);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(manager.scrollLayout.getChapterBoundaries().length).toBe(0);

            readerStore.update('layout', { mode: 'scroll', animation: 'none', scrollStepFraction: 0.9 });
            manager.onPageModeChanged(true);
            await harness.flushAllRafs();
            expect(chapterIndices()).toEqual(['1']);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(manager.scrollLayout.getChapterBoundaries().length).toBe(1);
        });

        it('reanchors typography changes inside the active appended chapter and annotates all mounted sections', async () => {
            setupChapters(5);
            const chapter1Bundle = buildChapterBundle(1);
            chapter1Bundle.sectionHtml = '<section id="chapter-1" class="mr-chapter" data-chapter-index="1"><p>Chapter 1 block 0</p><p> </p><p>Chapter 1 block 2</p></section>';
            manager.cache.set(1, chapter1Bundle);

            await navigateTo(0);
            await scrollTo(800);
            await scrollTo(2200);
            expect(manager.getCurrentChapterIndex()).toBe(1);
            expect(chapterIndices()).toEqual(['0', '1']);

            manager.onTypographyChanged(['collapse-blank-lines']);
            await harness.flushAllRafs();
            const blankParagraph = harness.sections[1].querySelectorAll('p')[1];
            expect(blankParagraph.classList.contains('mr-blank-line')).toBe(true);

            manager.scheduleReanchor(2, false);
            await harness.flushAllRafs();
            expect(harness.scrollY).toBe(2560);
            expect(manager.getCurrentChapterIndex()).toBe(1);
        });
    });
});
