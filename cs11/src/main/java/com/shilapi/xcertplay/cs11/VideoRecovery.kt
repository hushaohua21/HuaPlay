package com.shilapi.xcertplay.cs11

/** Count sustained input without output. A static map or a background surface is not a stall. */
internal class VideoRecovery {
    private var lastInput = -1L
    private var since = 0L
    private var count = 0
    private var retries = 0

    fun reset() {
        lastInput = -1L
        retries = 0
    }

    fun stalled(now: Long, progressed: Boolean): Boolean {
        if (progressed) {
            reset()
            return false
        }
        if (lastInput < 0 || now - lastInput > 700) {
            since = now
            count = 0
        }
        lastInput = now
        count++
        if (retries >= 2 || count < 8 || now - since < (if (retries == 0) 1500 else 3000)) return false
        retries++
        since = now
        count = 0
        return true
    }
}
