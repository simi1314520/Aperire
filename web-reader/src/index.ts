import { initGestures } from './gestures';
import { initSelection, clearSelection } from './selection';
import { stageManager } from './stage';
import { initViewportVars, syncAllThemeToDom, applyCustomCssToDom } from './theme';
import {
    setupInboundBridge,
    markInboundReady,
    Bridge,
    type ReaderInboundCommand
} from './bridge';
import { readerStore, getMetadata } from './store';
import { setAutoScroll } from './auto-scroll';

export function handleReaderCommand(cmd: ReaderInboundCommand): void {
    switch (cmd.type) {
        case 'CONFIGURE_BOOK': {
            const prevUuid = getMetadata().bookUuid;
            const isBookChanged = Boolean(prevUuid && prevUuid !== cmd.bookUuid);
            if (isBookChanged) {
                stageManager.resetStage();
            }
            readerStore.update('metadata', {
                bookUuid: cmd.bookUuid,
                totalChapters: cmd.totalChapters,
                minChapterIndex: cmd.minChapterIndex,
                chapterUrls: cmd.chapterUrls,
                expandedPreloadWindow: Boolean(cmd.expandedPreloadWindow),
                conservativePreload: Boolean(cmd.conservativePreload),
                ...(isBookChanged ? { canPullPrevBook: false, canPullNextBook: false } : {}),
            });
            break;
        }
        case 'SET_BOOK_BOUNDARIES':
            readerStore.update('metadata', {
                canPullPrevBook: Boolean(cmd.canPullPrevBook),
                canPullNextBook: Boolean(cmd.canPullNextBook),
            });
            break;
        case 'RESET_STAGE': {
            const preserveCache = Boolean(cmd.preserveCache);
            stageManager.resetStage(preserveCache);
            if (!preserveCache) {
                readerStore.update('metadata', {
                    bookUuid: '',
                    totalChapters: 0,
                    minChapterIndex: 0,
                    chapterUrls: [],
                    canPullPrevBook: false,
                    canPullNextBook: false,
                    conservativePreload: false,
                });
            }
            break;
        }
        case 'APPLY_PALETTE':
            readerStore.update('palette', {
                bgHex: cmd.bgHex,
                fgHex: cmd.fgHex,
                imgBrightness: cmd.imgBrightness ?? 1.0,
                isDark: cmd.isDark ?? false,
                darkImageMode: cmd.darkImageMode ?? 'dimmed',
            });
            break;
        case 'APPLY_TYPOGRAPHY': {
            const canReanchor = stageManager.isStageSettled();
            const anchorBlockIndex = canReanchor ? stageManager.getVisibleBlockIndex() : -1;
            readerStore.update('typography', {
                fontSizePx: cmd.fontSizePx,
                lineHeight: cmd.lineHeight,
                paraSpacingPx: cmd.paraSpacingPx,
                fontFamily: cmd.fontFamily,
                fontWeight: cmd.fontWeight,
                letterSpacingPx: cmd.letterSpacingPx,
                wordSpacingPx: cmd.wordSpacingPx,
                indentEm: cmd.indentEm,
                textAlign: cmd.textAlign,
                hyphens: cmd.hyphens,
                textAutospace: cmd.textAutospace,
                textSpacingTrim: cmd.textSpacingTrim,
                styleClasses: cmd.styleClasses,
                customFonts: cmd.customFonts,
            });
            if (canReanchor && anchorBlockIndex >= 0) {
                stageManager.scheduleReanchor(anchorBlockIndex, true);
            } else {
                stageManager.cancelPendingReanchor();
            }
            break;
        }
        case 'RELOAD_CHAPTER':
            stageManager.reloadCurrentChapter().catch((err: any) => {
                console.error('[WebReader] RELOAD_CHAPTER failed:', err);
                Bridge.reportError(err?.message || String(err), err?.stack);
            });
            break;
        case 'APPLY_CUSTOM_CSS': {
            const canReanchor = stageManager.isStageSettled();
            const anchorBlockIndex = canReanchor ? stageManager.getVisibleBlockIndex() : -1;
            applyCustomCssToDom(cmd.cssText);
            if (canReanchor && anchorBlockIndex >= 0) {
                stageManager.pagedLayout.markDirty();
                stageManager.scrollLayout.markDirty();
                stageManager.scheduleReanchor(anchorBlockIndex, false);
            } else {
                stageManager.cancelPendingReanchor();
            }
            break;
        }
        case 'UPDATE_GESTURES':
            readerStore.update('gestures', cmd.tapConfig);
            break;
        case 'SET_PAGE_MODE': {
            const nextMode = cmd.mode === 'paged' ? 'paged' : 'scroll';
            const nextWritingMode = cmd.writingMode === 'vertical-rl' ? 'vertical-rl' : 'horizontal-tb';
            const nextProgression = cmd.progression === 'rtl' ? 'rtl' : 'ltr';
            const prevLayout = readerStore.getState().layout;
            const nextChapterTurnMode = cmd.chapterTurnMode === 'seamless' || cmd.chapterTurnMode === 'damped_pull'
                ? cmd.chapterTurnMode
                : prevLayout.chapterTurnMode;
            const nextColumnMode = cmd.columnMode === 'auto' || cmd.columnMode === 'single' || cmd.columnMode === 'double'
                ? cmd.columnMode
                : prevLayout.columnMode;
            const nextColumnTurnStep = cmd.columnTurnStep === 'column' || cmd.columnTurnStep === 'spread'
                ? cmd.columnTurnStep
                : prevLayout.columnTurnStep;
            if (
                prevLayout.mode !== nextMode ||
                prevLayout.writingMode !== nextWritingMode ||
                prevLayout.progression !== nextProgression ||
                prevLayout.columnMode !== nextColumnMode ||
                prevLayout.columnTurnStep !== nextColumnTurnStep
            ) {
                stageManager.cancelPendingReanchor();
            }
            readerStore.update('layout', {
                mode: nextMode,
                writingMode: nextWritingMode,
                progression: nextProgression,
                chapterTurnMode: nextChapterTurnMode,
                columnMode: nextColumnMode,
                columnTurnStep: nextColumnTurnStep,
                ...(cmd.animation ? { animation: cmd.animation } : {}),
                ...(typeof cmd.scrollStepFraction === 'number' && Number.isFinite(cmd.scrollStepFraction)
                    ? { scrollStepFraction: cmd.scrollStepFraction }
                    : {}),
                ...(typeof cmd.scrollGuideLine === 'boolean'
                    ? { scrollGuideLine: cmd.scrollGuideLine }
                    : {})
            });
            break;
        }
        case 'NAVIGATE':
            stageManager.navigate({
                requestId: cmd.requestId,
                chapterIndex: cmd.chapterIndex,
                url: cmd.url,
                direction: cmd.direction,
                toEnd: cmd.toEnd,
                initialProgress: cmd.initialProgress,
                initialCharOffset: cmd.initialCharOffset,
                targetImagePath: cmd.targetImagePath,
                targetAnchor: cmd.targetAnchor
            }).catch((err: any) => {
                console.error('[WebReader] NAVIGATE failed:', err);
                Bridge.reportError(err?.message || String(err), err?.stack);
                if (cmd.requestId && cmd.requestId > 0) {
                    Bridge.notifyNavAck(cmd.requestId, cmd.chapterIndex, false, err?.message || String(err));
                }
            });
            break;
        case 'TURN_PAGE': {
            const instant = Boolean(cmd.instant);
            const silent = Boolean(cmd.silent);
            if (cmd.forward) {
                stageManager.turnNextPage(0, 0, instant, silent);
            } else {
                stageManager.turnPrevPage(0, 0, instant, silent);
            }
            break;
        }
        case 'SET_AUTO_SCROLL':
            setAutoScroll(Boolean(cmd.enabled), cmd.speedLinesPerMinute ?? 40);
            break;
        case 'SEEK_IN_CHAPTER': {
            const mode = cmd.mode === 'commit' || cmd.mode === 'cancel' ? cmd.mode : 'preview';
            const page = typeof cmd.page === 'number' && Number.isFinite(cmd.page) && cmd.page >= 1
                ? Math.round(cmd.page)
                : undefined;
            stageManager.seekInChapter(cmd.progress, page, mode);
            break;
        }
        case 'CLEAR_SELECTION':
            clearSelection();
            break;
        case 'SET_SEARCH_HIGHLIGHTS':
            stageManager.setSearchHighlights({
                query: cmd.query,
                activeChapterIndex: cmd.activeChapterIndex ?? -1,
                activeBlockIndex: cmd.activeBlockIndex ?? -1,
                activeOccurrenceInBlock: cmd.activeOccurrenceInBlock ?? 0,
                activeOccurrenceInChapter: cmd.activeOccurrenceInChapter ?? -1
            });
            break;
        case 'SET_TTS_HIGHLIGHT':
            stageManager.setTtsHighlight({
                chapterIndex: cmd.chapterIndex,
                blockIndex: cmd.blockIndex,
                startOffset: cmd.startOffset,
                endOffset: cmd.endOffset,
                autoScroll: cmd.autoScroll ?? true
            });
            break;
        default: {
            const unknownCmd = cmd as { type?: string };
            throw new Error(`Unsupported ReaderInboundCommand type: ${unknownCmd?.type}`);
        }
    }
}

export function bootstrap(): void {
    stageManager.cancelPendingReanchor();
    syncAllThemeToDom();
    markInboundReady();
    Bridge.notifyInitReady();
}

if (typeof window !== 'undefined' && typeof document !== 'undefined' && document.head && document.documentElement) {
    initViewportVars();
    initGestures();
    initSelection();
    setupInboundBridge(handleReaderCommand);

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', () => bootstrap(), { once: true });
    } else {
        bootstrap();
    }
}
