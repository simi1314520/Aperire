import { BLOCK_SELECTOR, getElementFirstRect } from './utils';

export interface SearchHighlightTarget {
    query: string;
    activeChapterIndex: number;
    activeBlockIndex: number;
    activeOccurrenceInBlock: number;
    activeOccurrenceInChapter: number;
}

export interface SearchMatchAnchor {
    blockIndex: number;
    getClientRect: () => DOMRect | null;
}

export interface SearchHighlightResult {
    totalMatches: number;
    activeAnchor: SearchMatchAnchor | null;
}

interface TextSegment {
    node: Text;
    text: string;
}

export interface BlockTextModel {
    normalized: string;
    locateRange: (start: number, end: number) => Range | null;
}

interface FoundMatch {
    blockIndex: number;
    occurrenceInBlock: number;
    occurrenceInChapter: number;
    range: Range;
}

const HIGHLIGHT_HIT_NAME = 'mr-search-hit';
const HIGHLIGHT_ACTIVE_NAME = 'mr-search-active';
const SKIP_TAGS = new Set(['SCRIPT', 'STYLE', 'RT', 'RP']);
const WHITESPACE_NEEDS_NORM_REGEX = /^\s|\s$|[\r\n\t]|\s{2,}/;

export function supportsCustomHighlightApi(): boolean {
    return (
        typeof Highlight !== 'undefined' &&
        typeof CSS !== 'undefined' &&
        'highlights' in CSS &&
        CSS.highlights != null
    );
}

export function clearSearchHighlights(): void {
    if (!supportsCustomHighlightApi()) return;
    CSS.highlights.delete(HIGHLIGHT_HIT_NAME);
    CSS.highlights.delete(HIGHLIGHT_ACTIVE_NAME);
}

function collectBlockSegments(
    node: Node,
    rootBlock: HTMLElement,
    blockSet: Set<HTMLElement>,
    segments: TextSegment[]
): void {
    const childNodes = node.childNodes;
    for (let i = 0; i < childNodes.length; i++) {
        const child = childNodes[i];
        if (child.nodeType === 3) {
            const text = child.nodeValue;
            if (text && text.length > 0) {
                segments.push({ node: child as Text, text });
            }
            continue;
        }
        if (child.nodeType === 1) {
            const el = child as HTMLElement;
            if (SKIP_TAGS.has(el.tagName)) continue;
            if (el !== rootBlock && blockSet.has(el)) continue;
            collectBlockSegments(el, rootBlock, blockSet, segments);
        }
    }
}

function containsAllTokens(lowerHaystack: string, tokens: readonly string[]): boolean {
    for (let i = 0; i < tokens.length; i++) {
        if (lowerHaystack.indexOf(tokens[i]) < 0) return false;
    }
    return true;
}

export function buildBlockTextModel(
    block: HTMLElement,
    blockSet: Set<HTMLElement>,
    prefilterTokens?: readonly string[]
): BlockTextModel | null {
    if (typeof document === 'undefined' || typeof document.createRange !== 'function') {
        return null;
    }

    const segments: TextSegment[] = [];
    collectBlockSegments(block, block, blockSet, segments);
    if (segments.length === 0) return null;

    let rawTotal = '';
    for (let i = 0; i < segments.length; i++) {
        rawTotal += segments[i].text;
    }
    if (!rawTotal) return null;

    if (prefilterTokens && prefilterTokens.length > 0 && !containsAllTokens(rawTotal.toLowerCase(), prefilterTokens)) {
        return null;
    }

    if (!WHITESPACE_NEEDS_NORM_REGEX.test(rawTotal)) {
        const offsets = new Array<number>(segments.length);
        let acc = 0;
        for (let i = 0; i < segments.length; i++) {
            offsets[i] = acc;
            acc += segments[i].text.length;
        }
        const findPos = (offset: number, isEnd: boolean): { node: Text; offset: number } | null => {
            for (let i = 0; i < segments.length; i++) {
                const start = offsets[i];
                const len = segments[i].text.length;
                if ((isEnd ? offset <= start + len : offset < start + len) || i === segments.length - 1) {
                    return { node: segments[i].node, offset: Math.max(0, Math.min(len, offset - start)) };
                }
            }
            return null;
        };
        return {
            normalized: rawTotal,
            locateRange: (start: number, end: number): Range | null => {
                const s = findPos(start, false);
                const e = findPos(end, true);
                if (!s || !e) return null;
                const range = document.createRange();
                range.setStart(s.node, s.offset);
                range.setEnd(e.node, e.offset);
                return range;
            }
        };
    }

    const chars: string[] = [];
    const startSeg: number[] = [];
    const startOff: number[] = [];
    const endSeg: number[] = [];
    const endOff: number[] = [];

    let hasContent = false;
    let pendingSpace = false;
    let pendingSeg = 0;
    let pendingOff = 0;

    for (let sIdx = 0; sIdx < segments.length; sIdx++) {
        const text = segments[sIdx].text;
        for (let oIdx = 0; oIdx < text.length; oIdx++) {
            const ch = text[oIdx];
            if (/\s/.test(ch)) {
                if (hasContent && !pendingSpace) {
                    pendingSpace = true;
                    pendingSeg = sIdx;
                    pendingOff = oIdx;
                }
                continue;
            }
            if (pendingSpace) {
                chars.push(' ');
                startSeg.push(pendingSeg);
                startOff.push(pendingOff);
                endSeg.push(sIdx);
                endOff.push(oIdx);
                pendingSpace = false;
            }
            hasContent = true;
            chars.push(ch);
            startSeg.push(sIdx);
            startOff.push(oIdx);
            endSeg.push(sIdx);
            endOff.push(oIdx + 1);
        }
    }

    if (chars.length === 0) return null;

    return {
        normalized: chars.join(''),
        locateRange: (start: number, end: number): Range | null => {
            if (start < 0 || end <= start || end > chars.length) return null;
            const sSeg = segments[startSeg[start]];
            const eSeg = segments[endSeg[end - 1]];
            if (!sSeg || !eSeg) return null;
            const range = document.createRange();
            range.setStart(sSeg.node, startOff[start]);
            range.setEnd(eSeg.node, endOff[end - 1]);
            return range;
        }
    };
}

export interface SearchHighlightSection {
    section: HTMLElement;
    chapterIndex: number;
    blocks?: readonly HTMLElement[];
}

function selectActiveMatchForSections(
    matches: Array<FoundMatch & { chapterIndex: number }>,
    target: SearchHighlightTarget
): (FoundMatch & { chapterIndex: number }) | null {
    const chapterMatches = matches.filter((m) => m.chapterIndex === target.activeChapterIndex);
    if (chapterMatches.length === 0) return null;
    const byBlockAndOcc = chapterMatches.find(
        (m) => m.blockIndex === target.activeBlockIndex && m.occurrenceInBlock === target.activeOccurrenceInBlock
    );
    if (byBlockAndOcc) return byBlockAndOcc;
    if (target.activeOccurrenceInChapter >= 0) {
        const byChapterOcc = chapterMatches.find((m) => m.occurrenceInChapter === target.activeOccurrenceInChapter);
        if (byChapterOcc) return byChapterOcc;
    }
    return chapterMatches.find((m) => m.blockIndex === target.activeBlockIndex) ?? null;
}

export function applySearchHighlightsToSections(
    sections: readonly SearchHighlightSection[],
    target: SearchHighlightTarget | null | undefined
): SearchHighlightResult {
    clearSearchHighlights();

    if (!target || !supportsCustomHighlightApi()) {
        return { totalMatches: 0, activeAnchor: null };
    }
    const query = target.query.trim();
    if (!query) return { totalMatches: 0, activeAnchor: null };

    const lowerQuery = query.toLowerCase();
    const prefilterTokens = lowerQuery.split(/\s+/).filter(Boolean);
    const matches: Array<FoundMatch & { chapterIndex: number }> = [];

    for (const entry of sections) {
        if (!entry.section) continue;
        const blocks = entry.blocks && entry.blocks.length > 0
            ? entry.blocks
            : (typeof entry.section.querySelectorAll === 'function'
                ? Array.from(entry.section.querySelectorAll<HTMLElement>(BLOCK_SELECTOR))
                : []);
        if (blocks.length === 0) continue;

        const blockSet = new Set(blocks);
        let occurrenceInChapter = 0;
        for (let blockIndex = 0; blockIndex < blocks.length; blockIndex++) {
            const model = buildBlockTextModel(blocks[blockIndex], blockSet, prefilterTokens);
            if (!model) continue;

            const lowerText = model.normalized.toLowerCase();
            let searchFrom = 0;
            let occurrenceInBlock = 0;

            while (searchFrom <= lowerText.length - lowerQuery.length) {
                const found = lowerText.indexOf(lowerQuery, searchFrom);
                if (found < 0) break;
                const range = model.locateRange(found, found + lowerQuery.length);
                if (range) {
                    matches.push({
                        chapterIndex: entry.chapterIndex,
                        blockIndex,
                        occurrenceInBlock: occurrenceInBlock++,
                        occurrenceInChapter: occurrenceInChapter++,
                        range
                    });
                }
                searchFrom = found + lowerQuery.length;
            }
        }
    }

    if (matches.length === 0) return { totalMatches: 0, activeAnchor: null };

    const activeMatch = selectActiveMatchForSections(matches, target);
    const otherRanges = matches.filter((m) => m !== activeMatch).map((m) => m.range);
    if (otherRanges.length > 0) {
        CSS.highlights.set(HIGHLIGHT_HIT_NAME, new Highlight(...otherRanges));
    }
    if (activeMatch) {
        CSS.highlights.set(HIGHLIGHT_ACTIVE_NAME, new Highlight(activeMatch.range));
    }

    return {
        totalMatches: matches.length,
        activeAnchor: activeMatch
            ? { blockIndex: activeMatch.blockIndex, getClientRect: () => getElementFirstRect(activeMatch.range) }
            : null
    };
}

export function applySearchHighlightsToSection(
    section: HTMLElement | null | undefined,
    chapterIndex: number,
    target: SearchHighlightTarget | null | undefined,
    cachedBlocks?: readonly HTMLElement[]
): SearchHighlightResult {
    if (!section) {
        clearSearchHighlights();
        return { totalMatches: 0, activeAnchor: null };
    }
    return applySearchHighlightsToSections(
        [{ section, chapterIndex, blocks: cachedBlocks }],
        target
    );
}
