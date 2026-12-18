package com.shilapi.xcertplay.media

internal object MicrophoneOpusEncoders {
    /**
     * Android's MediaCodec Opus encoder exists only from Android 10 (API 29). Wireless CarPlay sends
     * calls and Siri as Opus, so older head units fall back to the bundled software encoder.
     */
    fun create(
        bitrate: Int,
        platform: (Int) -> MicrophoneOpusEncoder = { OpusEncoder(it) },
        software: (Int) -> MicrophoneOpusEncoder = { SoftwareOpusEncoder(it) },
    ): MicrophoneOpusEncoder? {
        val platformEncoder = platform(bitrate)
        if (platformEncoder.available) return platformEncoder
        platformEncoder.close()
        val softwareEncoder = software(bitrate)
        if (softwareEncoder.available) return softwareEncoder
        softwareEncoder.close()
        return null
    }
}
