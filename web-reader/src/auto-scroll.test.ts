import { describe, it, expect, beforeAll, afterAll, beforeEach, afterEach, spyOn } from 'bun:test';
import {
    setAutoScroll,
    notifyAutoScrollChapterReady,
    notifyAutoScrollExternalScroll,
    setAutoScrollProgressCallback,
    subscribeAutoScrollActivity,
    isAutoScrollEnabled,
    isAutoScrollPaused,
} from './auto-scroll';
import { Bridge } from './bridge';
import { readerStore } from './store';

interface ScrollToCall {
    left: number;
    top: number;
    behavior?: ScrollBehavior;
}

class AutoScrollHarness {
    scrollY = 0;
    scrollHeight = 10000;
    innerHeight = 1000;
    innerWidth = 800;
    devicePixelRatio = 3;
    now = 1000;
    nextRafId = 1;
    rafQueue = new Map<number, FrameRequestCallback>();
    scrollToCalls: ScrollToCall[] = [];
    scrollYReads = 0;
    scrollHeightReads = 0;
    listeners = new Map<string, Set<(event: any) => void>>();
    htmlClasses = new Set<string>();
    styleProperties = new Map<string, { value: string; priority?: string }>();
    appended: any[] = [];
    private cleanupFns: Array<() => void> = [];

    install(): void {
        const origWindow = (globalThis as any).window;
        const origDocument = (globalThis as any).document;
        const origRaf = (globalThis as any).requestAnimationFrame;
        const origCancelRaf = (globalThis as any).cancelAnimationFrame;
        const origPerf = (globalThis as any).performance;
        const harness = this;

        (globalThis as any).requestAnimationFrame = (cb: FrameRequestCallback): number => {
            const id = this.nextRafId++;
            this.rafQueue.set(id, cb);
            return id;
        };
        (globalThis as any).cancelAnimationFrame = (id: number): void => {
            this.rafQueue.delete(id);
        };
        (globalThis as any).performance = { now: () => this.now };

        const docEl = {
            get scrollHeight() { harness.scrollHeightReads += 1; return harness.scrollHeight; },
            style: {
                setProperty: (name: string, value: string, priority?: string) => {
                    harness.styleProperties.set(name, { value, priority });
                },
            },
            classList: {
                toggle: (token: string, force?: boolean) => {
                    const next = force === undefined ? !harness.htmlClasses.has(token) : force;
                    if (next) harness.htmlClasses.add(token);
                    else harness.htmlClasses.delete(token);
                    return next;
                },
                contains: (token: string) => harness.htmlClasses.has(token),
            },
        };
        (globalThis as any).document = {
            documentElement: docEl,
            body: {
                get scrollHeight() { harness.scrollHeightReads += 1; return harness.scrollHeight; },
                appendChild: (el: any) => {
                    harness.appended.push(el);
                    return el;
                },
                classList: {
                    add: () => {},
                    remove: () => {},
                    contains: () => false,
                },
            },
            createElement: () => ({
                textContent: '',
                style: { cssText: '' },
                remove: () => {},
            }),
            querySelector: () => null,
        };
        (globalThis as any).window = {
            get scrollY() { harness.scrollYReads += 1; return harness.scrollY; },
            get innerHeight() { return harness.innerHeight; },
            get innerWidth() { return harness.innerWidth; },
            get devicePixelRatio() { return harness.devicePixelRatio; },
            addEventListener: (type: string, fn: (event: any) => void) => {
                let set = harness.listeners.get(type);
                if (!set) {
                    set = new Set();
                    harness.listeners.set(type, set);
                }
                set.add(fn);
            },
            removeEventListener: (type: string, fn: (event: any) => void) => {
                harness.listeners.get(type)?.delete(fn);
            },
            scrollTo: (optsOrX: any, y?: number) => {
                let top = 0;
                let left = 0;
                let behavior: ScrollBehavior | undefined;
                if (typeof optsOrX === 'object' && optsOrX !== null) {
                    left = Number(optsOrX.left) || 0;
                    top = Number(optsOrX.top) || 0;
                    behavior = optsOrX.behavior;
                } else {
                    left = Number(optsOrX) || 0;
                    top = Number(y) || 0;
                }
                harness.scrollY = top;
                harness.scrollToCalls.push({ left, top, behavior });
            },
        };

        this.cleanupFns.push(() => {
            (globalThis as any).window = origWindow;
            (globalThis as any).document = origDocument;
            (globalThis as any).requestAnimationFrame = origRaf;
            (globalThis as any).cancelAnimationFrame = origCancelRaf;
            (globalThis as any).performance = origPerf;
        });
    }

    uninstall(): void {
        this.cleanupFns.splice(0).forEach((fn) => fn());
    }

    reset(): void {
        this.scrollY = 0;
        this.scrollHeight = 10000;
        this.innerHeight = 1000;
        this.innerWidth = 800;
        this.devicePixelRatio = 3;
        this.now = 1000;
        this.rafQueue.clear();
        this.scrollToCalls = [];
        this.scrollYReads = 0;
        this.scrollHeightReads = 0;
        this.htmlClasses.clear();
        this.styleProperties.clear();
        this.appended = [];
    }

    advanceFrame(dtMs: number): void {
        this.now += dtMs;
        const entries = Array.from(this.rafQueue.entries());
        this.rafQueue.clear();
        for (const [, cb] of entries) {
            cb(this.now);
        }
    }

    /** 模拟真实 rAF 节奏（约 60fps）推进总时长。 */
    runFor(totalMs: number, stepMs = 16): void {
        let remaining = totalMs;
        while (remaining > 0) {
            const step = Math.min(stepMs, remaining);
            this.advanceFrame(step);
            remaining -= step;
        }
    }

    emit(type: string, event: any): void {
        for (const fn of this.listeners.get(type) ?? []) {
            fn(event);
        }
    }

    async flushTimers(): Promise<void> {
        await new Promise<void>((resolve) => setTimeout(resolve, 0));
    }
}

function touchEvent(x: number, y: number, active = true) {
    return {
        touches: active ? [{ clientX: x, clientY: y }] : [],
        changedTouches: [{ clientX: x, clientY: y }],
    };
}

describe('auto-scroll document scrolling & interaction', () => {
    const harness = new AutoScrollHarness();
    let spies: Array<{ mockRestore: () => void }> = [];

    beforeAll(() => {
        harness.install();
    });

    afterAll(() => {
        harness.uninstall();
    });

    beforeEach(() => {
        readerStore.update('layout', { mode: 'scroll', writingMode: 'horizontal-tb' });
        harness.reset();
        spies = [
            spyOn(Bridge, 'setAutoScrollProgressThrottle').mockImplementation(() => {}),
            spyOn(Bridge, 'onAutoScrollPauseState').mockImplementation(() => {}),
            spyOn(Bridge, 'onNextChapter').mockImplementation(() => {}),
            spyOn(Bridge, 'onTapCenter').mockImplementation(() => {}),
        ];
    });

    afterEach(() => {
        setAutoScroll(false, 40);
        for (const spy of spies) spy.mockRestore();
        spies = [];
        readerStore.update('layout', { mode: 'paged', writingMode: 'horizontal-tb' });
    });

    it('advances with real instant document scrolling at the timeline speed', () => {
        const lineHeightPx = readerStore.getState().typography.fontSizePx * readerStore.getState().typography.lineHeight;
        const expectedPerSecond = (200 * lineHeightPx) / 60;

        setAutoScroll(true, 200);
        expect(isAutoScrollEnabled()).toBe(true);
        expect(harness.htmlClasses.has('mr-auto-scrolling')).toBe(true);

        // 62 帧 × 16ms = 992ms，便于检查逐帧步长是否均匀。
        harness.runFor(992, 16);
        expect(harness.scrollToCalls.length).toBeGreaterThanOrEqual(60);
        const call = harness.scrollToCalls[0];
        expect(call.left).toBe(0);
        expect(call.behavior).toBe('instant');
        // 200 行/分 * 28px 行高 = 93.33px/s；连续亚像素落点，逐帧位移应均匀（无物理像素取整抖动）。
        expect(harness.scrollY).toBeCloseTo((expectedPerSecond * 992) / 1000, 1);
        const tops = harness.scrollToCalls.map((item) => item.top);
        expect(tops.some((top) => Math.abs(top * 3 - Math.round(top * 3)) > 1e-4)).toBe(true);
        const deltas = tops.slice(1).map((top, index) => top - tops[index]);
        expect(Math.max(...deltas) - Math.min(...deltas)).toBeLessThan(0.01);
    });

    it('tap pauses/resumes and swipe keeps paused', () => {
        setAutoScroll(true, 200);
        harness.runFor(500);

        // 单击暂停
        harness.emit('touchstart', touchEvent(400, 500));
        harness.emit('touchend', touchEvent(400, 500, false));
        expect(isAutoScrollPaused()).toBe(true);
        expect(Bridge.onAutoScrollPauseState).toHaveBeenCalledWith(true);
        harness.runFor(500);
        const pausedScrollY = harness.scrollY;
        harness.runFor(500);
        expect(harness.scrollY).toBe(pausedScrollY);

        // 再单击恢复
        harness.emit('touchstart', touchEvent(400, 500));
        harness.emit('touchend', touchEvent(400, 500, false));
        expect(isAutoScrollPaused()).toBe(false);
        expect(Bridge.onAutoScrollPauseState).toHaveBeenCalledWith(false);
        harness.runFor(1000);
        expect(harness.scrollY).toBeGreaterThan(pausedScrollY);

        // 滑动后保持暂停
        harness.emit('touchstart', touchEvent(400, 500));
        harness.emit('touchmove', touchEvent(400, 620));
        harness.emit('touchend', touchEvent(400, 620, false));
        expect(isAutoScrollPaused()).toBe(true);
    });

    it('requests next chapter at chapter end and resumes once the new chapter is ready', () => {
        harness.scrollHeight = 3000;
        harness.innerHeight = 1000;
        setAutoScroll(true, 300);

        harness.runFor(16000);
        expect(Bridge.onNextChapter).toHaveBeenCalledTimes(1);
        expect(harness.rafQueue.size).toBe(0);

        // 宿主切到新章：滚动归零，内容就绪后继续滚
        harness.scrollY = 0;
        harness.scrollHeight = 6000;
        notifyAutoScrollChapterReady();
        expect(harness.rafQueue.size).toBe(1);

        harness.runFor(1000);
        expect(harness.scrollY).toBeGreaterThan(0);
        expect(harness.scrollY).toBeLessThan(200);
    });

    it('keeps steady scrolling free of layout reads and reports progress at 1Hz', async () => {
        const progressAt: number[] = [];
        setAutoScrollProgressCallback(() => progressAt.push(harness.now));
        setAutoScroll(true, 200);
        const scrollYReadsAfterStart = harness.scrollYReads;
        const scrollHeightReadsAfterStart = harness.scrollHeightReads;

        for (let i = 0; i < 4; i += 1) {
            harness.runFor(1000);
            await harness.flushTimers();
        }

        expect(harness.scrollYReads).toBe(scrollYReadsAfterStart);
        expect(harness.scrollHeightReads).toBe(scrollHeightReadsAfterStart);
        expect(progressAt.length).toBeGreaterThanOrEqual(3);
        expect(progressAt.length).toBeLessThanOrEqual(4);

        // 外部跳转（目录/进度条/边缘窥视）显式同步锚点，不再靠定时读 scrollY 发现。
        harness.scrollY = 2000;
        notifyAutoScrollExternalScroll();
        harness.runFor(1000);
        expect(harness.scrollY).toBeGreaterThan(2000);
        expect(harness.scrollY).toBeLessThan(2200);
        setAutoScrollProgressCallback(null);
    });

    it('reapplies the theme background before auto-scroll and flushes progress immediately on pause', () => {
        readerStore.update('palette', { bgHex: '#000000', fgHex: '#ADADAD', isDark: true });
        const progressEvents: Array<{ now: number; immediate: boolean }> = [];
        setAutoScrollProgressCallback((immediate) => {
            progressEvents.push({ now: harness.now, immediate: Boolean(immediate) });
        });

        setAutoScroll(true, 200);
        expect(harness.htmlClasses.has('mr-auto-scrolling')).toBe(true);
        expect(harness.styleProperties.get('--reader-bg')?.value).toBe('#000000');
        expect(harness.styleProperties.get('--reader-bg')?.priority).toBe('important');

        harness.runFor(500);
        harness.emit('touchstart', touchEvent(400, 500));
        harness.emit('touchend', touchEvent(400, 500, false));
        expect(isAutoScrollPaused()).toBe(true);
        const lastEvent = progressEvents.at(-1);
        expect(lastEvent?.immediate).toBe(true);
        expect(lastEvent?.now).toBe(harness.now);
        setAutoScrollProgressCallback(null);
    });

    it('publishes armed state changes for prefetch gating', () => {
        const states: boolean[] = [];
        const unsubscribe = subscribeAutoScrollActivity((armed) => states.push(armed));

        setAutoScroll(true, 200);
        expect(states.at(-1)).toBe(true);

        harness.emit('touchstart', touchEvent(400, 500));
        harness.emit('touchend', touchEvent(400, 500, false));
        expect(states.at(-1)).toBe(false);

        harness.emit('touchstart', touchEvent(400, 500));
        harness.emit('touchend', touchEvent(400, 500, false));
        expect(states.at(-1)).toBe(true);

        unsubscribe();
    });
});
