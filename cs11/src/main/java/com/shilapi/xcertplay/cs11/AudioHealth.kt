package com.shilapi.xcertplay.cs11

/** API 19 has no underrun counter. Require both a drained track and repeated late input. */
internal class MusicBuffer(private val limitMs: Int) {
    private var lastWrite = -1L
    private var lastGap = -1L
    private var lastFill = -1L
    private var target = 0

    fun prefillMillis(now: Long, drained: Boolean, packetMs: Long): Int {
        val gap = now - lastWrite
        val first = lastWrite < 0
        lastWrite = now
        if (first || gap > 750 || gap < 0) {
            lastGap = -1
            target = 0
            return 0
        }
        if (!drained || gap < maxOf(40L, packetMs + 20L)) return 0
        val repeated = lastGap >= 0 && now - lastGap <= 5000
        lastGap = now
        if (!repeated || (lastFill >= 0 && now - lastFill < 3000)) return 0
        if (lastFill >= 0 && now - lastFill > 30_000) target = 0
        lastFill = now
        target = minOf(target + 20, limitMs / 2, 60)
        return target
    }
}

/** Count actual samples instead of assuming every capture block is exactly 20 ms. */
internal class SilenceMeter {
    private var zeroSamples = 0L
    private var warned = false
    fun observe(peak: Int, samples: Int, rate: Int): Boolean {
        if (peak != 0) {
            zeroSamples = 0
            warned = false
        } else {
            zeroSamples += samples
            if (!warned && zeroSamples >= rate * 3L) {
                warned = true
                return true
            }
        }
        return false
    }
}

/** Numeric counters only. Microphone samples never leave the capture/packetization loop here. */
internal class AudioHealth {
    private var source = -1
    private var hz = 0
    private var echo = false
    private var silence = 0
    private var refills = 0
    private var refillMs = 0
    private var failures = 0
    @Synchronized fun record(source: Int, hz: Int, echo: Boolean) {
        this.source = source
        this.hz = hz
        this.echo = echo
    }
    @Synchronized fun silence() { silence++ }
    @Synchronized fun error() { failures++ }
    @Synchronized fun refill(ms: Int) { refills++; refillMs = ms }
    @Synchronized fun summary() = "audioErrors=$failures refills=$refills lastRefillMs=$refillMs\n" +
        "micSource=$source rate=$hz echo=$echo silentPeriods=$silence"
}
