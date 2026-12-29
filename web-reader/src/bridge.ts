import type {
    TapAction,
    TapConfig,
    PageMode,
    WritingMode,
    ReadingProgression,
    PageTurnAnimationType,
    ChapterTurnMode,
    PagedColumnMode,
    PagedColumnTurnStep,
    CustomFontDto
} from './types';
import { scheduleFrame, cancelFrame, type FrameHandle } from './utils';

export interface NativeBridge {
    onNativeEvent(type: string, payloadJson: string): void;
}

export interface NormalizedImageRect {
    left: number;
    top: number;
    right: number;
    bottom: number;
}

export interface ReaderOutboundEventMap {
    INIT_READY: Record<string, never>;
    STAGE_READY: { chapterIndex: number; bookUuid?: string };
    NAV_ACK: { requestId: number; chapterIndex: number; success?: boolean; error?: string };
    PROGRESS_CHANGED: {
        epoch: number;
        chapterIndex: number;
        progress: number;
        blockIndex: number;
        currentPage?: number;
        totalPages?: number;
        snippet?: string;
    };
    TAP_CENTER: Record<string, never>;
    TAP_ACTION: { action: TapAction };
    PAGE_TURN_REQUEST: { forward: boolean; tapFractionX: number; tapFractionY: number };
    DOUBLE_TAP: Record<string, never>;
    IMAGE_LONG_PRESS: {
        url: string;
        alt?: string;
        width?: number;
        height?: number;
        rect?: NormalizedImageRect;
    };
    PREV_CHAPTER: Record<string, never>;
    NEXT_CHAPTER: Record<string, never>;
    CHAPTER_ACTIVATED: { chapterIndex: number };
    AUTO_SCROLL_PAUSED: Record<string, never>;
    AUTO_SCROLL_PAUSE_STATE: { paused: boolean };
    AUTO_SCROLL_FINISHED: Record<string, never>;
    HAPTIC: { type: 'boundary' | 'turn' };
    TEXT_SELECTION_CHANGED: {
        active: boolean;
        isScrolling?: boolean;
        selectedText?: string;
        rect?: {
            left: number;
            top: number;
            right: number;
            bottom: number;
            width: number;
            height: number;
            firstLineTop?: number;
            firstLineBottom?: number;
            lastLineTop?: number;
            lastLineBottom?: number;
        };
        anchor?: {
            blockIndex: number;
            startOffset: number;
            endOffset: number;
            textPrefix?: string;
            textExact: string;
            textSuffix?: string;
        };
    };
    ERROR: { message: string; stack?: string };
}

export type ReaderOutboundType = keyof ReaderOutboundEventMap;

export interface InboundConfigureBookCommand {
    type: 'CONFIGURE_BOOK';
    bookUuid: string;
    totalChapters: number;
    minChapterIndex: number;
    chapterUrls: (string | null)[];
    expandedPreloadWindow?: boolean;
    conservativePreload?: boolean;
}

export interface InboundSetBookBoundariesCommand {
    type: 'SET_BOOK_BOUNDARIES';
    canPullPrevBook: boolean;
    canPullNextBook: boolean;
}

export interface InboundResetStageCommand {
    type: 'RESET_STAGE';
    preserveCache?: boolean;
}

export interface InboundApplyPaletteCommand {
    type: 'APPLY_PALETTE';
    bgHex: string;
    fgHex: string;
    imgBrightness?: number;
    isDark?: boolean;
    darkImageMode?: 'original' | 'dimmed' | 'deep_dimmed' | 'invert';
}

export interface InboundApplyTypographyCommand {
    type: 'APPLY_TYPOGRAPHY';
    fontSizePx: number;
    lineHeight: number;
    paraSpacingPx: number;
    fontFamily?: string;
    fontWeight?: number;
    letterSpacingPx?: number;
    wordSpacingPx?: number;
    indentEm?: number;
    textAlign?: string;
    hyphens?: string;
    textAutospace?: string;
    textSpacingTrim?: string;
    styleClasses?: string[];
    customFonts?: CustomFontDto[];
}

export interface InboundReloadChapterCommand {
    type: 'RELOAD_CHAPTER';
}

export interface InboundApplyCustomCssCommand {
    type: 'APPLY_CUSTOM_CSS';
    cssText: string;
}

export interface InboundUpdateGesturesCommand {
    type: 'UPDATE_GESTURES';
    tapConfig: TapConfig;
}

export interface InboundSetPageModeCommand {
    type: 'SET_PAGE_MODE';
    mode: PageMode;
    writingMode?: WritingMode;
    progression?: ReadingProgression;
    animation: PageTurnAnimationType;
    chapterTurnMode?: ChapterTurnMode;
    columnMode?: PagedColumnMode;
    columnTurnStep?: PagedColumnTurnStep;
    scrollStepFraction?: number;
    scrollGuideLine?: boolean;
}

export interface InboundNavigateCommand {
    type: 'NAVIGATE';
    requestId: number;
    chapterIndex: number;
    url?: string;
    direction?: 'next' | 'prev' | 'jump';
    toEnd?: boolean;
    initialProgress?: number;
    initialCharOffset?: number;
    targetImagePath?: string;
    targetAnchor?: string;
}

export interface InboundTurnPageCommand {
    type: 'TURN_PAGE';
    forward: boolean;
    instant?: boolean;
    silent?: boolean;
}

export type ChapterSeekMode = 'preview' | 'commit' | 'cancel';

export interface InboundSetAutoScrollCommand {
    type: 'SET_AUTO_SCROLL';
    enabled: boolean;
    speedLinesPerMinute?: number;
}

export interface InboundSeekInChapterCommand {
    type: 'SEEK_IN_CHAPTER';
    progress: number;
    page?: number;
    mode?: ChapterSeekMode;
}

export interface InboundClearSelectionCommand {
    type: 'CLEAR_SELECTION';
}

export interface InboundSetSearchHighlightsCommand {
    type: 'SET_SEARCH_HIGHLIGHTS';
    query: string;
    activeChapterIndex?: number;
    activeBlockIndex?: number;
    activeOccurrenceInBlock?: number;
    activeOccurrenceInChapter?: number;
}

export interface InboundSetTtsHighlightCommand {
    type: 'SET_TTS_HIGHLIGHT';
    chapterIndex: number;
    blockIndex: number;
    startOffset: number;
    endOffset: number;
    autoScroll?: boolean;
}

export type ReaderInboundCommand =
    | InboundConfigureBookCommand
    | InboundSetBookBoundariesCommand
    | InboundResetStageCommand
    | InboundApplyPaletteCommand
    | InboundApplyTypographyCommand
    | InboundReloadChapterCommand
    | InboundApplyCustomCssCommand
    | InboundSetPageModeCommand
    | InboundUpdateGesturesCommand
    | InboundNavigateCommand
    | InboundTurnPageCommand
    | InboundSetAutoScrollCommand
    | InboundSeekInChapterCommand
    | InboundClearSelectionCommand
    | InboundSetSearchHighlightsCommand
    | InboundSetTtsHighlightCommand;

declare global {
    interface Window {
        ReaderBridge?: NativeBridge;
        onReaderCommand?(cmd: string | ReaderInboundCommand): void;
    }
}

function getBridge(): NativeBridge | null {
    if (typeof window === 'undefined') return null;
    return window.ReaderBridge ?? null;
}

let progressRafHandle: FrameHandle | null = null;
let pendingProgressPayload: ReaderOutboundEventMap['PROGRESS_CHANGED'] | null = null;
let lastDispatchedProgress: ReaderOutboundEventMap['PROGRESS_CHANGED'] | null = null;
// 自动滚动期间进度回传节流：逐帧/高频回传会让宿主反复重组状态栏、页码并写库，
// 与 WebView 滚动抢主线程，是自动滚动发顿的来源之一。这里降到 1Hz 且只保留最新一份；
// 暂停/关闭自动滚动时立即补发。
let autoScrollProgressThrottle = false;
let lastProgressDispatchAt = 0;
let progressThrottleTimer: ReturnType<typeof setTimeout> | null = null;
// 源侧时间线约每 1000ms 驱动一次进度，这里略小于 1s，避免同频抖动退化成额外定时器。
const AUTO_SCROLL_PROGRESS_INTERVAL_MS = 900;

function flushPendingProgress(): void {
    if (progressThrottleTimer !== null) {
        clearTimeout(progressThrottleTimer);
        progressThrottleTimer = null;
    }
    if (pendingProgressPayload && !isSameProgressPayload(lastDispatchedProgress, pendingProgressPayload)) {
        const toSend = pendingProgressPayload;
        pendingProgressPayload = null;
        lastDispatchedProgress = toSend;
        lastProgressDispatchAt = performance.now();
        Bridge.sendEvent('PROGRESS_CHANGED', toSend);
    } else {
        pendingProgressPayload = null;
    }
}

function isSameProgressPayload(
    a: ReaderOutboundEventMap['PROGRESS_CHANGED'] | null,
    b: ReaderOutboundEventMap['PROGRESS_CHANGED']
): boolean {
    if (!a) return false;
    return (
        a.epoch === b.epoch &&
        a.chapterIndex === b.chapterIndex &&
        a.blockIndex === b.blockIndex &&
        a.currentPage === b.currentPage &&
        a.totalPages === b.totalPages &&
        (a.snippet ?? '') === (b.snippet ?? '') &&
        Math.abs(a.progress - b.progress) < 0.0005
    );
}

export const Bridge = {
    sendEvent<K extends ReaderOutboundType>(
        type: K,
        ...args: ReaderOutboundEventMap[K] extends Record<string, never> ? [] : [payload: ReaderOutboundEventMap[K]]
    ): void {
        if (!type || typeof type !== 'string') {
            console.warn(`Bridge.sendEvent: Invalid event type: ${String(type)}`);
            return;
        }
        const bridge = getBridge();
        if (!bridge) {
            console.warn(`Bridge.sendEvent: ReaderBridge is not injected by Android host (dropping ${type})`);
            return;
        }
        const payload = args[0];
        const json = payload !== undefined ? JSON.stringify(payload) : '';
        bridge.onNativeEvent(type, json);
    },

    notifyInitReady(): void {
        this.sendEvent('INIT_READY');
    },

    notifyStageReady(chapterIndex: number, bookUuid?: string): void {
        if (!Number.isInteger(chapterIndex) || chapterIndex < 0) return;
        this.sendEvent('STAGE_READY', {
            chapterIndex,
            ...(bookUuid ? { bookUuid } : {})
        });
    },

    notifyNavAck(requestId: number, chapterIndex: number, success = true, error?: string): void {
        if (!requestId || requestId <= 0) return;
        this.sendEvent('NAV_ACK', { requestId, chapterIndex, success, error });
    },

    onTapCenter(): void {
        this.sendEvent('TAP_CENTER');
    },

    onTapAction(action: TapAction): void {
        this.sendEvent('TAP_ACTION', { action });
    },

    onPageTurnRequest(forward: boolean, tapFractionX: number, tapFractionY: number): void {
        this.sendEvent('PAGE_TURN_REQUEST', {
            forward,
            tapFractionX,
            tapFractionY,
        });
    },

    onDoubleTap(): void {
        this.sendEvent('DOUBLE_TAP');
    },

    onImageLongPress(
        url: string,
        alt?: string,
        width?: number,
        height?: number,
        rect?: NormalizedImageRect
    ): void {
        if (!url || typeof url !== 'string') return;
        this.sendEvent('IMAGE_LONG_PRESS', {
            url,
            alt: alt || undefined,
            width: width && width > 0 ? Math.round(width) : undefined,
            height: height && height > 0 ? Math.round(height) : undefined,
            rect: rect && rect.right > rect.left && rect.bottom > rect.top ? rect : undefined
        });
    },

    onPrevChapter(): void {
        this.sendEvent('PREV_CHAPTER');
    },

    onNextChapter(): void {
        this.sendEvent('NEXT_CHAPTER');
    },

    /** 无缝滚动跨过章节分界线后通知宿主更新当前章节状态（只更新状态，不触发重新加载）。 */
    notifyChapterActivated(chapterIndex: number): void {
        if (!Number.isInteger(chapterIndex) || chapterIndex < 0) return;
        this.sendEvent('CHAPTER_ACTIVATED', { chapterIndex });
    },

    onAutoScrollPaused(): void {
        this.sendEvent('AUTO_SCROLL_PAUSED');
    },

    /** 自动阅读暂停/恢复状态变化：宿主据此显示/隐藏顶栏底栏菜单。 */
    onAutoScrollPauseState(paused: boolean): void {
        this.sendEvent('AUTO_SCROLL_PAUSE_STATE', { paused });
    },

    /** 最后一章滚完：宿主关闭自动滚动开关，避免停在末尾反复重启。 */
    onAutoScrollFinished(): void {
        this.sendEvent('AUTO_SCROLL_FINISHED');
    },

    /** 自动滚动开关变化时调用：开启期间进度回传节流到约 1s 一次，关闭时立即补发最新进度。 */
    setAutoScrollProgressThrottle(active: boolean): void {
        autoScrollProgressThrottle = active;
        if (!active) {
            flushPendingProgress();
        }
    },

    onProgressUpdate(
        percent: number,
        blockIndex: number = 0,
        chapterIndex?: number,
        currentPage?: number,
        totalPages?: number,
        immediate: boolean = false,
        epoch: number = 0,
        snippet?: string
    ): void {
        if (!Number.isFinite(percent)) {
            console.warn(`Bridge.onProgressUpdate: Non-finite progress percentage: ${percent}`);
            return;
        }
        if (chapterIndex === undefined || !Number.isInteger(chapterIndex) || chapterIndex < 0) {
            console.warn(`Bridge.onProgressUpdate: Dropped invalid progress update with chapterIndex: ${chapterIndex}`);
            return;
        }
        const normalizedSnippet = snippet?.trim();
        const payload: ReaderOutboundEventMap['PROGRESS_CHANGED'] = {
            epoch,
            chapterIndex,
            progress: percent,
            blockIndex: Math.round(blockIndex),
            ...(currentPage !== undefined ? { currentPage: Math.round(currentPage) } : {}),
            ...(totalPages !== undefined ? { totalPages: Math.max(1, Math.round(totalPages)) } : {}),
            ...(normalizedSnippet ? { snippet: normalizedSnippet } : {})
        };

        if (immediate) {
            if (progressRafHandle !== null) {
                cancelFrame(progressRafHandle);
                progressRafHandle = null;
            }
            if (progressThrottleTimer !== null) {
                clearTimeout(progressThrottleTimer);
                progressThrottleTimer = null;
            }
            pendingProgressPayload = null;
            lastDispatchedProgress = payload;
            lastProgressDispatchAt = performance.now();
            this.sendEvent('PROGRESS_CHANGED', payload);
            return;
        }

        if (isSameProgressPayload(lastDispatchedProgress, payload)) {
            return;
        }

        pendingProgressPayload = payload;

        if (autoScrollProgressThrottle) {
            const wait = AUTO_SCROLL_PROGRESS_INTERVAL_MS - (performance.now() - lastProgressDispatchAt);
            if (wait <= 0) {
                flushPendingProgress();
            } else if (progressThrottleTimer === null) {
                progressThrottleTimer = setTimeout(flushPendingProgress, wait);
            }
            return;
        }

        if (progressRafHandle === null) {
            progressRafHandle = scheduleFrame(() => {
                progressRafHandle = null;
                if (pendingProgressPayload) {
                    if (!isSameProgressPayload(lastDispatchedProgress, pendingProgressPayload)) {
                        const toSend = pendingProgressPayload;
                        pendingProgressPayload = null;
                        lastDispatchedProgress = toSend;
                        lastProgressDispatchAt = performance.now();
                        this.sendEvent('PROGRESS_CHANGED', toSend);
                    } else {
                        pendingProgressPayload = null;
                    }
                }
            }, 16);
        }
    },

    reportError(message: string, stack?: string): void {
        this.sendEvent('ERROR', { message, stack });
    },

    onHaptic(type: 'boundary' | 'turn' = 'boundary'): void {
        this.sendEvent('HAPTIC', { type });
    }
};

export type CommandDispatcher = (cmd: ReaderInboundCommand) => void;

let commandDispatcher: CommandDispatcher | null = null;
let isClientReady = false;
let isReplaying = false;
const pendingCommands: ReaderInboundCommand[] = [];

function drainPendingCommands(): void {
    if (isReplaying || !isClientReady || !commandDispatcher) return;
    isReplaying = true;
    try {
        while (pendingCommands.length > 0) {
            const cmd = pendingCommands.shift()!;
            try {
                commandDispatcher(cmd);
            } catch (err: any) {
                console.error('[WebReader] Failed to replay pending command:', cmd, err);
                Bridge.reportError(err?.message || String(err), err?.stack);
            }
        }
    } finally {
        isReplaying = false;
    }
}

export function validateInboundCommand(cmd: any): boolean {
    if (!cmd || typeof cmd !== 'object' || typeof cmd.type !== 'string') return false;
    switch (cmd.type) {
        case 'CONFIGURE_BOOK':
            return (
                typeof cmd.bookUuid === 'string' &&
                typeof cmd.totalChapters === 'number' &&
                typeof cmd.minChapterIndex === 'number' &&
                Array.isArray(cmd.chapterUrls)
            );
        case 'SET_BOOK_BOUNDARIES':
            return (
                typeof cmd.canPullPrevBook === 'boolean' &&
                typeof cmd.canPullNextBook === 'boolean'
            );
        case 'RESET_STAGE':
            return true;
        case 'NAVIGATE':
            return (
                typeof cmd.requestId === 'number' &&
                typeof cmd.chapterIndex === 'number' &&
                cmd.chapterIndex >= 0
            );
        case 'APPLY_PALETTE':
            return typeof cmd.bgHex === 'string' && typeof cmd.fgHex === 'string';
        case 'APPLY_TYPOGRAPHY':
            return typeof cmd.fontSizePx === 'number' && typeof cmd.lineHeight === 'number';
        case 'RELOAD_CHAPTER':
            return true;
        case 'APPLY_CUSTOM_CSS':
            return typeof cmd.cssText === 'string';
        case 'SET_PAGE_MODE':
            return typeof cmd.mode === 'string' && typeof cmd.animation === 'string';
        case 'UPDATE_GESTURES':
            return !!cmd.tapConfig && typeof cmd.tapConfig === 'object';
        case 'TURN_PAGE':
            return typeof cmd.forward === 'boolean';
        case 'SET_AUTO_SCROLL':
            return (
                typeof cmd.enabled === 'boolean' &&
                (cmd.speedLinesPerMinute === undefined ||
                    (typeof cmd.speedLinesPerMinute === 'number' && Number.isFinite(cmd.speedLinesPerMinute)))
            );
        case 'SEEK_IN_CHAPTER':
            return (
                typeof cmd.progress === 'number' &&
                Number.isFinite(cmd.progress) &&
                (cmd.page === undefined || (typeof cmd.page === 'number' && Number.isFinite(cmd.page))) &&
                (cmd.mode === undefined || cmd.mode === 'preview' || cmd.mode === 'commit' || cmd.mode === 'cancel')
            );
        case 'CLEAR_SELECTION':
            return true;
        case 'SET_SEARCH_HIGHLIGHTS':
            return typeof cmd.query === 'string';
        case 'SET_TTS_HIGHLIGHT':
            return (
                typeof cmd.chapterIndex === 'number' &&
                typeof cmd.blockIndex === 'number' &&
                typeof cmd.startOffset === 'number' &&
                typeof cmd.endOffset === 'number'
            );
        default:
            return false;
    }
}

export function setupInboundBridge(dispatcher: CommandDispatcher): void {
    commandDispatcher = dispatcher;
    drainPendingCommands();
}

export function markInboundReady(): void {
    isClientReady = true;
    drainPendingCommands();
}

export function _resetInboundBridgeForTesting(): void {
    commandDispatcher = null;
    isClientReady = false;
    isReplaying = false;
    pendingCommands.length = 0;
    cancelFrame(progressRafHandle);
    progressRafHandle = null;
    pendingProgressPayload = null;
    lastDispatchedProgress = null;
}

export function handleReaderCommand(cmd: string | ReaderInboundCommand): void {
    try {
        if (!cmd) {
            throw new Error('Reader command payload cannot be empty');
        }
        const parsedCmd = typeof cmd === 'string' ? JSON.parse(cmd) : cmd;
        if (!parsedCmd || typeof parsedCmd.type !== 'string') {
            throw new Error(`Invalid ReaderInboundCommand: missing valid 'type' property: ${JSON.stringify(parsedCmd)}`);
        }
        if (!validateInboundCommand(parsedCmd)) {
            throw new Error(`Invalid ReaderInboundCommand payload: ${JSON.stringify(parsedCmd)}`);
        }

        if (commandDispatcher && isClientReady && !isReplaying && pendingCommands.length === 0) {
            commandDispatcher(parsedCmd);
        } else {
            pendingCommands.push(parsedCmd);
            drainPendingCommands();
        }
    } catch (err: any) {
        console.error('[WebReader] onReaderCommand failed:', err);
        Bridge.reportError(err?.message || String(err), err?.stack);
    }
}

if (typeof window !== 'undefined') {
    window.onReaderCommand = handleReaderCommand;
}
