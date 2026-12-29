package com.dollchestra.aperire.ui.reader.engine

import com.dollchestra.aperire.domain.reader.ReaderOutboundEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WebBridgeHandlerTest {

    @Test
    fun testNavigationAckEventDispatch() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "NAV_ACK",
            payloadJson = """{"requestId":42,"chapterIndex":3}"""
        )

        assertNotNull(receivedEvent)
        assertTrue(receivedEvent is ReaderOutboundEvent.NavigationAck)
        val ack = receivedEvent as ReaderOutboundEvent.NavigationAck
        assertEquals(42L, ack.requestId)
        assertEquals(3, ack.chapterIndex)
    }

    @Test
    fun testProgressChangedEventDispatch() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"epoch":10,"chapterIndex":2,"progress":0.75,"blockIndex":12}"""
        )

        assertNotNull(receivedEvent)
        assertTrue(receivedEvent is ReaderOutboundEvent.ProgressChanged)
        val progress = receivedEvent as ReaderOutboundEvent.ProgressChanged
        assertEquals(10L, progress.epoch)
        assertEquals(2, progress.chapterIndex)
        assertEquals(0.75f, progress.progress, 0.001f)
        assertEquals(12, progress.blockIndex)
    }

    @Test
    fun testDeactivatedHandlerDropsEvents() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )
        handler.deactivate()

        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"epoch":10,"chapterIndex":2,"progress":0.75,"blockIndex":12}"""
        )
        org.junit.Assert.assertNull(receivedEvent)
    }

    @Test
    fun testTapCenterEventDispatch() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(type = "TAP_CENTER", payloadJson = null)

        assertNotNull(receivedEvent)
        assertTrue(receivedEvent is ReaderOutboundEvent.TapCenter)
    }

    @Test
    fun testNavigationAckSuccessAndFailureDispatch() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "NAV_ACK",
            payloadJson = """{"requestId":10,"chapterIndex":2,"success":false,"error":"Failed to load"}"""
        )
        assertNotNull(receivedEvent)
        assertTrue(receivedEvent is ReaderOutboundEvent.NavigationAck)
        val ackFail = receivedEvent as ReaderOutboundEvent.NavigationAck
        assertEquals(10L, ackFail.requestId)
        assertEquals(2, ackFail.chapterIndex)
        assertEquals(false, ackFail.success)
        assertEquals("Failed to load", ackFail.error)

        handler.onNativeEvent(
            type = "NAV_ACK",
            payloadJson = """{"requestId":11,"chapterIndex":3,"success":true}"""
        )
        val ackSuccess = receivedEvent as ReaderOutboundEvent.NavigationAck
        assertEquals(11L, ackSuccess.requestId)
        assertEquals(3, ackSuccess.chapterIndex)
        assertTrue(ackSuccess.success)
    }

    @Test
    fun testMalformedJsonDoesNotDispatchEvent() {
        var eventDispatched = false
        val handler = WebBridgeHandler(
            onEvent = { eventDispatched = true },
            dispatchToMain = { it() }
        )

        // 格式错误的 JSON 不应作为 UnknownEvent 被静默派发，而应被网关安全拦截
        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"chapterIndex":"not-a-number"}"""
        )
        assertFalse(eventDispatched)
    }

    @Test
    fun testNegativeChapterIndexDoesNotDispatchEvent() {
        var eventDispatched = false
        val handler = WebBridgeHandler(
            onEvent = { eventDispatched = true },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"chapterIndex": -1, "progress": 0.5}"""
        )
        assertFalse(eventDispatched)
    }

    @Test
    fun testImageLongPressEventDispatch() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "IMAGE_LONG_PRESS",
            payloadJson = """{"url":"https://reader.aperire.local/books/book-123/images/pic.png","alt":"Illustration","width":1080,"height":1920}"""
        )

        assertNotNull(receivedEvent)
        assertTrue(receivedEvent is ReaderOutboundEvent.ImageLongPress)
        val img = receivedEvent as ReaderOutboundEvent.ImageLongPress
        assertEquals("https://reader.aperire.local/books/book-123/images/pic.png", img.url)
        assertEquals("Illustration", img.alt)
        assertEquals(1080, img.width)
        assertEquals(1920, img.height)
    }

    @Test
    fun testUnknownEventDispatch() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "SOME_FUTURE_EXTENSION",
            payloadJson = """{"foo":"bar"}"""
        )
        assertNotNull(receivedEvent)
        assertTrue(receivedEvent is ReaderOutboundEvent.UnknownEvent)
        assertEquals("SOME_FUTURE_EXTENSION", (receivedEvent as ReaderOutboundEvent.UnknownEvent).rawType)
    }

    @Test
    fun testProgressAndPullConflationOnlyDispatchesLatestFrame() {
        val dispatchedEvents = mutableListOf<ReaderOutboundEvent>()
        val mainTasks = mutableListOf<() -> Unit>()

        val handler = WebBridgeHandler(
            onEvent = { dispatchedEvents.add(it) },
            dispatchToMain = { task -> mainTasks.add(task) }
        )

        // 模拟 120Hz 极速连续上报 3 帧 PROGRESS_CHANGED
        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"epoch":1,"chapterIndex":0,"progress":0.1,"blockIndex":1}"""
        )
        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"epoch":1,"chapterIndex":0,"progress":0.2,"blockIndex":2}"""
        )
        handler.onNativeEvent(
            type = "PROGRESS_CHANGED",
            payloadJson = """{"epoch":1,"chapterIndex":0,"progress":0.3,"blockIndex":3}"""
        )

        // 校验：调度队列只排队了 1 次主线程任务
        assertEquals(1, mainTasks.size)

        // 执行主线程调度
        mainTasks.removeAt(0).invoke()

        // 校验：主线程仅反序列化并消费了最新的第 3 帧
        assertEquals(1, dispatchedEvents.size)
        val progress = dispatchedEvents[0] as ReaderOutboundEvent.ProgressChanged
        assertEquals(0.3f, progress.progress, 0.001f)
        assertEquals(3, progress.blockIndex)
    }

    @Test
    fun testParseEventCoversCoreAndSelectionPayloads() {
        val ackEvent = WebBridgeHandler.parseEvent("NAV_ACK", """{"requestId":1001,"chapterIndex":3}""")
        assertNotNull(ackEvent)
        assertTrue(ackEvent is ReaderOutboundEvent.NavigationAck)
        assertEquals(1001L, (ackEvent as ReaderOutboundEvent.NavigationAck).requestId)
        assertEquals(3, ackEvent.chapterIndex)

        val progEvent = WebBridgeHandler.parseEvent(
            "PROGRESS_CHANGED",
            """{"chapterIndex":3,"progress":0.42,"blockIndex":15}"""
        )
        assertNotNull(progEvent)
        assertTrue(progEvent is ReaderOutboundEvent.ProgressChanged)
        assertEquals(3, (progEvent as ReaderOutboundEvent.ProgressChanged).chapterIndex)
        assertEquals(0.42f, progEvent.progress, 0.001f)
        assertEquals(15, progEvent.blockIndex)
        assertEquals(1, progEvent.currentPage)
        assertEquals(0, progEvent.totalPages)

        val mergedProgEvent = WebBridgeHandler.parseEvent(
            "PROGRESS_CHANGED",
            """{"chapterIndex":3,"progress":0.42,"blockIndex":15,"currentPage":2,"totalPages":8}"""
        )
        assertTrue(mergedProgEvent is ReaderOutboundEvent.ProgressChanged)
        val merged = mergedProgEvent as ReaderOutboundEvent.ProgressChanged
        assertEquals(2, merged.currentPage)
        assertEquals(8, merged.totalPages)

        assertSame(ReaderOutboundEvent.TapCenter, WebBridgeHandler.parseEvent("TAP_CENTER", ""))
        assertEquals(
            ReaderOutboundEvent.TapAction("toggle_tts"),
            WebBridgeHandler.parseEvent("TAP_ACTION", """{"action":"toggle_tts"}""")
        )
        assertSame(ReaderOutboundEvent.DoubleTap, WebBridgeHandler.parseEvent("DOUBLE_TAP", ""))

        val selectionJson = """
            {
                "active": true,
                "selectedText": "Hello World",
                "rect": {
                    "left": 10.0,
                    "top": 20.0,
                    "right": 100.0,
                    "bottom": 50.0,
                    "width": 90.0,
                    "height": 30.0
                },
                "anchor": {
                    "blockIndex": 2,
                    "startOffset": 5,
                    "endOffset": 16,
                    "textPrefix": "pre ",
                    "textExact": "Hello World",
                    "textSuffix": " post"
                }
            }
        """.trimIndent()
        val parsedSelection = WebBridgeHandler.parseEvent("TEXT_SELECTION_CHANGED", selectionJson)
        assertTrue(parsedSelection is ReaderOutboundEvent.TextSelectionChanged)
        val sel = parsedSelection as ReaderOutboundEvent.TextSelectionChanged
        assertTrue(sel.active)
        assertEquals("Hello World", sel.selectedText)
        assertNotNull(sel.rect)
        assertEquals(10f, sel.rect?.left ?: 0f, 0.01f)
        assertEquals(2, sel.anchor?.blockIndex)
        assertEquals("Hello World", sel.anchor?.textExact)
    }

    @Test
    fun testChapterActivatedAndAutoScrollFinishedEvents() {
        var receivedEvent: ReaderOutboundEvent? = null
        val handler = WebBridgeHandler(
            onEvent = { receivedEvent = it },
            dispatchToMain = { it() }
        )

        handler.onNativeEvent(
            type = "CHAPTER_ACTIVATED",
            payloadJson = """{"chapterIndex":4}"""
        )
        assertTrue(receivedEvent is ReaderOutboundEvent.ChapterActivated)
        assertEquals(4, (receivedEvent as ReaderOutboundEvent.ChapterActivated).chapterIndex)

        handler.onNativeEvent(type = "AUTO_SCROLL_FINISHED", payloadJson = "")
        assertSame(ReaderOutboundEvent.AutoScrollFinished, receivedEvent)

        receivedEvent = null
        handler.onNativeEvent(
            type = "CHAPTER_ACTIVATED",
            payloadJson = """{"chapterIndex":-1}"""
        )
        org.junit.Assert.assertNull(receivedEvent)
    }
}
