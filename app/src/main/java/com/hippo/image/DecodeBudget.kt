package com.hippo.image

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CompletableDeferred

/** Limits competing full-page decodes, not ownership of their completed images. */
internal class DecodeBudget(heapBytes: Long, private val targetSide: Int = Int.MAX_VALUE) {
    private class Ticket(val slots: Int, val visible: () -> Boolean) {
        val ready = CompletableDeferred<Unit>()
        var bypasses = 0
        var granted = false
    }

    private val waiting = mutableListOf<Ticket>()
    private var free = 4
    private val slotBytes = (heapBytes / 4).coerceIn(32L shl 20, 128L shl 20) / 4

    // Reserve atomically. Let at most two smaller jobs use otherwise idle slots ahead of
    // any blocked ticket. A stream of small requests must not starve a large one.
    private fun schedule(ticket: Ticket, enqueue: Boolean) {
        val grants = synchronized(waiting) {
            if (enqueue) waiting.add(ticket)
            else if (ticket.granted) free += ticket.slots else waiting.remove(ticket)
            buildList {
                while (waiting.isNotEmpty() && free > 0) {
                    // Re-evaluate archive visibility after a turn, not just at enqueue time.
                    var i = -1
                    for ((index, candidate) in waiting.withIndex()) {
                        if (candidate.slots <= free) {
                            if (i < 0) i = index
                            if (candidate.visible()) {
                                i = index
                                break
                            }
                        }
                        if (candidate.bypasses >= 2) break
                    }
                    if (i < 0) break
                    repeat(i) { waiting[it].bypasses++ }
                    val next = waiting.removeAt(i)
                    next.granted = true
                    free -= next.slots
                    add(next)
                }
            }
        }
        grants.forEach { it.ready.complete(Unit) }
    }

    suspend fun <T> decode(header: ByteBuffer?, visible: () -> Boolean = { true }, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val ticket = Ticket(permits(header), visible)
        schedule(ticket, true)
        try {
            ticket.ready.await()
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            schedule(ticket, false)
        }
    }

    // Admission hint only. Never use these dimensions for drawing, allocation or format selection.
    internal fun permits(header: ByteBuffer?): Int {
        val b = header?.slice() ?: return 4
        val n = minOf(b.remaining(), HEADER_LIMIT)
        fun u(i: Int) = b.get(i).toInt() and 255
        fun be(i: Int) = u(i) * 256 + u(i + 1)
        fun le(i: Int) = u(i) + u(i + 1) * 256
        fun cost(w: Int, h: Int): Int {
            if (w <= 0 || h <= 0 || targetSide <= 0 || w > 65535 || h > 65535) return 4
            // FILL on a square uses the shorter side. Round down to a power-of-two
            // sample, round output dimensions up, and still allow F16 (8 bytes/px).
            val sample = Integer.highestOneBit((minOf(w, h) / targetSide).coerceAtLeast(1))
            val pixels = ((w + sample - 1) / sample).toLong() * ((h + sample - 1) / sample)
            return ((pixels * 8 + slotBytes - 1) / slotBytes).coerceAtMost(4).toInt()
        }
        if (n >= 4 && be(0) == 0xffd8) {
            var i = 2
            while (i + 4 <= n && u(i) == 0xff) {
                val marker = u(i + 1)
                val length = be(i + 2)
                if (length < 2 || marker == 0xda || marker == 0xd9) break
                if (marker in 0xc0..0xc2 && length >= 11 && i + 11 <= n) return cost(be(i + 7), be(i + 5))
                i += length + 2
            }
        } else if (n >= 33 && b.getLong(0) == 0x89504e470d0a1a0aUL.toLong() && b.getInt(12) == 0x49484452) {
            // Only a static PNG with a visible IDAT before any animation control chunk.
            var i = 33
            while (i + 8 <= n) {
                val length = b.getInt(i)
                if (length < 0 || b.getInt(i + 4) == 0x6163544c) break
                if (b.getInt(i + 4) == 0x49444154) return cost(b.getInt(16), b.getInt(20))
                if (length > n - i - 12) break
                i += 12 + length
            }
        } else if (n >= 30 && b.getInt(0) == 0x52494646 && b.getInt(8) == 0x57454250) {
            when (b.getInt(12)) {
                0x56503820 -> if (be(23) == 0x9d01 && u(25) == 0x2a) return cost(le(26) and 16383, le(28) and 16383)
                0x5650384c -> if (u(20) == 0x2f) return cost((le(21) and 16383) + 1, ((le(22) shr 6) + (u(24) and 15) * 1024) + 1)
                0x56503858 -> if (u(20) and 2 == 0) return cost(le(24) + u(26) * 65536 + 1, le(27) + u(29) * 65536 + 1)
            }
        }
        return 4 // Animation, unknown dimensions, non-local source or incomplete header.
    }

    companion object {
        private const val HEADER_LIMIT = 16384

        fun localHeader(path: String?): ByteBuffer? = try {
            path?.let { File(it) }?.takeIf { it.isFile }?.inputStream()?.use {
                val bytes = ByteArray(HEADER_LIMIT)
                ByteBuffer.wrap(bytes, 0, it.read(bytes).coerceAtLeast(0))
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
