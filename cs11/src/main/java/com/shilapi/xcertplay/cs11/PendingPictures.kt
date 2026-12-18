package com.shilapi.xcertplay.cs11

import java.util.ArrayDeque

/** One socket producer and one decoder. A reset invalidates even a frame already taken by the worker. */
internal class PendingPictures(private val maxFrames: Int = 12, private val maxBytes: Int = 4 * 1024 * 1024) {
    class Picture(val bytes: ByteArray, val arrived: Long, val generation: Long, val resync: Boolean)
    private val queue = ArrayDeque<Picture>()
    private var bytes = 0
    private var generation = 0L
    private var enabled = false
    private var draining = false
    private var resync = false
    var received = 0L
        private set
    var discarded = 0L
        private set

    @Synchronized fun reset(enabled: Boolean) {
        generation++
        this.enabled = enabled
        queue.clear()
        bytes = 0
        resync = false
    }

    /** The return value elects exactly one worker, even during a burst. */
    @Synchronized fun offer(data: ByteArray, now: Long): Boolean {
        if (data.isEmpty()) return false
        received++
        if (!enabled) return false
        if (queue.size >= maxFrames || data.size > maxBytes - bytes ||
            (queue.size >= 4 && now - queue.first.arrived >= 350)) {
            discarded += queue.size
            queue.clear()
            bytes = 0
            resync = true
        }
        if (data.size > maxBytes) {
            discarded++
            return false
        }
        queue.addLast(Picture(data, now, generation, resync))
        resync = false
        bytes += data.size
        if (draining) return false
        draining = true
        return true
    }

    @Synchronized fun poll(): Picture? {
        val next = queue.pollFirst()
        if (next == null) draining = false else bytes -= next.bytes.size
        return next
    }

    @Synchronized fun idle() = queue.isEmpty()
    @Synchronized fun current(picture: Picture) = enabled && picture.generation == generation
    @Synchronized fun summary() = "received=$received queued=${queue.size} discarded=$discarded"
}
