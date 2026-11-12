package com.blindassist.app.ask

/** Order of the sentences of one answer; separate from [AnswerPlayer] so it can be unit tested. */
class SentenceQueue {
    sealed class Next {
        class Play(val wav: ByteArray) : Next()
        object Wait : Next()
        object Finished : Next()
    }

    private val pending = ArrayDeque<ByteArray>()
    private var ended = false

    fun reset() {
        pending.clear()
        ended = false
    }

    fun add(wav: ByteArray) {
        if (!ended) pending.addLast(wav)
    }

    fun end() {
        ended = true
    }

    fun next(): Next = when {
        pending.isNotEmpty() -> Next.Play(pending.removeFirst())
        ended -> Next.Finished
        else -> Next.Wait
    }
}
