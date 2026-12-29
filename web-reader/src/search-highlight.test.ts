import { describe, expect, it, beforeEach, afterEach } from 'bun:test';
import { applySearchHighlightsToSection, applySearchHighlightsToSections, clearSearchHighlights } from './search-highlight';
import { BLOCK_SELECTOR } from './utils';

class MockNode {
    nodeType: number;
    parentNode: MockElement | null = null;
    childNodes: MockNode[] = [];
    nodeValue: string | null = null;

    constructor(nodeType: number) {
        this.nodeType = nodeType;
    }
}

class MockText extends MockNode {
    constructor(text: string) {
        super(3);
        this.nodeValue = text;
    }
}

class MockElement extends MockNode {
    tagName: string;
    className = '';
    private _blocks: MockElement[] = [];

    constructor(tagName: string, children: MockNode[] = []) {
        super(1);
        this.tagName = tagName.toUpperCase();
        for (const child of children) {
            this.appendChild(child);
        }
    }

    appendChild(child: MockNode): MockNode {
        child.parentNode = this;
        this.childNodes.push(child);
        return child;
    }

    setQueryBlocks(blocks: MockElement[]): void {
        this._blocks = blocks;
    }

    querySelectorAll(selector: string): MockElement[] {
        return selector === BLOCK_SELECTOR ? this._blocks : [];
    }
}

class MockRange {
    startContainer: MockNode | null = null;
    startOffset = 0;
    endContainer: MockNode | null = null;
    endOffset = 0;
    mockRect: DOMRect = { left: 100, top: 200, right: 160, bottom: 224, width: 60, height: 24, x: 100, y: 200, toJSON: () => ({}) } as DOMRect;

    setStart(node: MockNode, offset: number): void {
        this.startContainer = node;
        this.startOffset = offset;
    }

    setEnd(node: MockNode, offset: number): void {
        this.endContainer = node;
        this.endOffset = offset;
    }

    getClientRects(): DOMRect[] {
        return [this.mockRect];
    }

    getBoundingClientRect(): DOMRect {
        return this.mockRect;
    }
}

class MockHighlight {
    readonly ranges: Range[];
    constructor(...ranges: Range[]) {
        this.ranges = ranges;
    }
}

describe('search-highlight', () => {
    const origDocument = globalThis.document;
    const origCSS = (globalThis as any).CSS;
    const origHighlight = (globalThis as any).Highlight;
    let highlightStore: Map<string, MockHighlight>;

    beforeEach(() => {
        highlightStore = new Map();
        (globalThis as any).Highlight = MockHighlight;
        (globalThis as any).CSS = {
            highlights: {
                set: (name: string, h: MockHighlight) => highlightStore.set(name, h),
                delete: (name: string) => highlightStore.delete(name),
                get: (name: string) => highlightStore.get(name)
            }
        };
        (globalThis as any).document = {
            documentElement: {
                style: {
                    setProperty: () => {}
                }
            },
            createRange: () => new MockRange()
        };
    });

    afterEach(() => {
        (globalThis as any).document = origDocument;
        (globalThis as any).CSS = origCSS;
        (globalThis as any).Highlight = origHighlight;
    });

    it('highlights matches across ruby furigana and inline tags while distinguishing the active match', () => {
        const satakeBase = new MockText('佐竹');
        const satakeRt = new MockText('さたけ');
        const ruby = new MockElement('ruby', [
            satakeBase,
            new MockElement('rt', [satakeRt])
        ]);
        const secondMatch = new MockText('佐竹同学');
        const em = new MockElement('em', [secondMatch]);

        const block0 = new MockElement('p', [new MockText('第一段内容。')]);
        const block1 = new MockElement('p', [
            new MockText('教室里和'),
            ruby,
            new MockText('同学打招呼，后来'),
            em,
            new MockText('也笑了。')
        ]);

        const section = new MockElement('section', [block0, block1]);
        section.setQueryBlocks([block0, block1]);

        const result = applySearchHighlightsToSection(section as unknown as HTMLElement, 2, {
            query: '佐竹同学',
            activeChapterIndex: 2,
            activeBlockIndex: 1,
            activeOccurrenceInBlock: 1,
            activeOccurrenceInChapter: 1
        });

        expect(result.totalMatches).toBe(2);
        expect(result.activeAnchor?.blockIndex).toBe(1);
        expect(result.activeAnchor?.getClientRect()?.left).toBe(100);

        const hitHighlight = highlightStore.get('mr-search-hit');
        const activeHighlight = highlightStore.get('mr-search-active');
        expect(hitHighlight?.ranges.length).toBe(1);
        expect(activeHighlight?.ranges.length).toBe(1);

        const firstRange = hitHighlight!.ranges[0] as unknown as MockRange;
        expect(firstRange.startContainer).toBe(satakeBase);
        expect(firstRange.startOffset).toBe(0);
        expect(firstRange.endOffset).toBe(2);

        const activeRange = activeHighlight!.ranges[0] as unknown as MockRange;
        expect(activeRange.startContainer).toBe(secondMatch);
        expect(activeRange.startOffset).toBe(0);
        expect(activeRange.endOffset).toBe(4);

        clearSearchHighlights(section as unknown as ParentNode);
        expect(highlightStore.size).toBe(0);
    });

    it('collapses HTML whitespace inside blocks and clears highlights on empty query', () => {
        const textNode = new MockText('Hello\n   world again');
        const block0 = new MockElement('p', [textNode]);
        const section = new MockElement('section', [block0]);
        section.setQueryBlocks([block0]);

        const result = applySearchHighlightsToSection(section as unknown as HTMLElement, 0, {
            query: 'hello world',
            activeChapterIndex: 0,
            activeBlockIndex: 0,
            activeOccurrenceInBlock: 0,
            activeOccurrenceInChapter: 0
        });

        expect(result.totalMatches).toBe(1);
        const activeHighlight = highlightStore.get('mr-search-active');
        expect(activeHighlight?.ranges.length).toBe(1);
        const r = activeHighlight!.ranges[0] as unknown as MockRange;
        expect(r.startOffset).toBe(0);
        expect(r.endOffset).toBe('Hello\n   world'.length);

        const cleared = applySearchHighlightsToSection(section as unknown as HTMLElement, 0, {
            query: '',
            activeChapterIndex: -1,
            activeBlockIndex: -1,
            activeOccurrenceInBlock: 0,
            activeOccurrenceInChapter: -1
        });
        expect(cleared.totalMatches).toBe(0);
        expect(highlightStore.size).toBe(0);
    });

    it('highlights matches across multiple mounted sections and anchors the active chapter match', () => {
        const block0 = new MockElement('p', [new MockText('alpha beta')]);
        const block1 = new MockElement('p', [new MockText('beta gamma')]);
        const section0 = new MockElement('section', [block0]);
        const section1 = new MockElement('section', [block1]);
        section0.setQueryBlocks([block0]);
        section1.setQueryBlocks([block1]);

        const result = applySearchHighlightsToSections([
            {
                section: section0 as unknown as HTMLElement,
                chapterIndex: 0,
                blocks: [block0 as unknown as HTMLElement]
            },
            {
                section: section1 as unknown as HTMLElement,
                chapterIndex: 1,
                blocks: [block1 as unknown as HTMLElement]
            }
        ], {
            query: 'beta',
            activeChapterIndex: 1,
            activeBlockIndex: 0,
            activeOccurrenceInBlock: 0,
            activeOccurrenceInChapter: 0
        });

        expect(result.totalMatches).toBe(2);
        expect(result.activeAnchor?.blockIndex).toBe(0);
        const hitHighlight = highlightStore.get('mr-search-hit');
        const activeHighlight = highlightStore.get('mr-search-active');
        expect(hitHighlight?.ranges.length).toBe(1);
        expect(activeHighlight?.ranges.length).toBe(1);
        const activeRange = activeHighlight!.ranges[0] as unknown as MockRange;
        expect(activeRange.startContainer).toBe(block1.childNodes[0]);
    });
});
