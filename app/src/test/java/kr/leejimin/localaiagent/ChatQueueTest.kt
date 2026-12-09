package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.MessageQueue
import kr.leejimin.localaiagent.core.SendWhileBusy
import org.junit.Assert.*
import org.junit.Test

/** Unit tests for messages typed while the model is still answering. */
class ChatQueueTest {

    @Test
    fun enqueueKeepsOrderAndIgnoresBlankMessages() {
        val queue = MessageQueue()
        assertNull(queue.enqueue("   "))
        val first = queue.enqueue("첫 번째", now = 1)
        val second = queue.enqueue("두 번째", now = 2)
        assertNotNull(first)
        assertEquals(2, queue.size)
        assertEquals(listOf("첫 번째", "두 번째"), queue.items().map { it.text })
        assertEquals(listOf(1L, 2L), queue.items().map { it.createdAt })
        assertNotEquals(first!!.id, second!!.id)
    }

    @Test
    fun pollReturnsOldestFirstAndShrinks() {
        val queue = MessageQueue()
        queue.enqueue("a")
        queue.enqueue("b")
        queue.enqueue("c")
        assertEquals("a", queue.poll()?.text)
        assertEquals("b", queue.poll()?.text)
        assertEquals(1, queue.size)
        assertEquals("c", queue.poll()?.text)
        assertNull(queue.poll())
        assertTrue(queue.isEmpty)
    }

    @Test
    fun cancelRemovesOnlyThatMessage() {
        val queue = MessageQueue()
        val keep = queue.enqueue("남겨둘 것")!!
        val drop = queue.enqueue("취소할 것")!!
        assertTrue(queue.cancel(drop.id))
        assertEquals(1, queue.size)
        assertEquals("남겨둘 것", queue.peek()?.text)
        assertEquals(keep.id, queue.peek()?.id)
        assertFalse(queue.cancel(999L))
    }

    @Test
    fun clearEmptiesEverything() {
        val queue = MessageQueue()
        queue.enqueue("a")
        queue.enqueue("b")
        val removed = queue.clear()
        assertEquals(2, removed.size)
        assertTrue(queue.isEmpty)
        assertNull(queue.peek())
    }

    @Test
    fun previewCollapsesNewlinesAndShortens() {
        val queue = MessageQueue()
        val message = queue.enqueue("아주 긴 메시지\n두 번째 줄이고 계속 이어지는 내용입니다 정말로 길어요", now = 0)!!
        assertFalse(message.preview().contains('\n'))
        assertTrue(message.preview().length <= 33)
    }

    @Test
    fun sendModeParsesStoredValueWithDefault() {
        assertEquals(SendWhileBusy.QUEUE, SendWhileBusy.from(null))
        assertEquals(SendWhileBusy.QUEUE, SendWhileBusy.from("queue"))
        assertEquals(SendWhileBusy.INTERRUPT, SendWhileBusy.from("INTERRUPT"))
        assertEquals(SendWhileBusy.QUEUE, SendWhileBusy.from("garbage"))
        assertEquals("queue", SendWhileBusy.QUEUE.wire)
    }
}
