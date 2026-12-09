package kr.leejimin.localaiagent.core

/** What a send does while the model is still answering. */
enum class SendWhileBusy(val wire: String) {
    /** Keep the message in a queue and send it when the current answer finishes. */
    QUEUE("queue"),

    /** Cancel the running answer (keeping what it already produced) and send at once. */
    INTERRUPT("interrupt");

    companion object {
        fun from(raw: String?): SendWhileBusy =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: QUEUE
    }
}

/** A message the user typed while the model was busy. */
data class QueuedMessage(
    val id: Long,
    val text: String,
    val attachments: List<Attachment> = emptyList(),
    val createdAt: Long = 0L,
) {
    val hasContent: Boolean get() = text.isNotBlank() || attachments.isNotEmpty()

    /** Short chip label — first line, capped. */
    fun preview(max: Int = 32): String {
        val oneLine = text.replace('\n', ' ').trim()
        val body = if (oneLine.length > max) oneLine.take(max - 1) + "…" else oneLine
        return if (body.isBlank() && attachments.isNotEmpty()) "📎 " + attachments.joinToString(", ") { it.name }
        else body
    }
}

/**
 * FIFO of messages typed during generation. Pure Kotlin so ordering, cancellation and draining are
 * unit-tested without the Android runtime; the ViewModel owns one instance and exposes [items] to the
 * chat screen chips.
 */
class MessageQueue(private val idGen: () -> Long = defaultIds()) {

    private val entries = ArrayList<QueuedMessage>()

    val size: Int get() = entries.size
    val isEmpty: Boolean get() = entries.isEmpty()

    fun items(): List<QueuedMessage> = entries.toList()

    /** Appends a message. A blank text with no attachment is ignored (returns null). */
    fun enqueue(
        text: String,
        attachments: List<Attachment> = emptyList(),
        now: Long = 0L,
    ): QueuedMessage? {
        val clean = text.trim()
        if (clean.isEmpty() && attachments.isEmpty()) return null
        val message = QueuedMessage(id = idGen(), text = clean, attachments = attachments, createdAt = now)
        entries += message
        return message
    }

    fun cancel(id: Long): Boolean = entries.removeAll { it.id == id }

    fun clear(): List<QueuedMessage> {
        val old = entries.toList()
        entries.clear()
        return old
    }

    fun peek(): QueuedMessage? = entries.firstOrNull()

    /** Removes and returns the oldest message, ready to send. */
    fun poll(): QueuedMessage? {
        if (entries.isEmpty()) return null
        return entries.removeAt(0)
    }

    companion object {
        private fun defaultIds(): () -> Long {
            var counter = 0L
            return { ++counter }
        }
    }
}
