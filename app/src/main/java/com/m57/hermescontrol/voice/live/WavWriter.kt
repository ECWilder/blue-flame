package com.m57.hermescontrol.voice.live

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wraps raw little-endian PCM16 mono in a RIFF/WAVE container.
 *
 * The live call captures streaming PCM and has no AAC encoder, so rather than add one it writes the
 * 44-byte canonical header onto what it already has. Verified against the gateway on 2026-12-17: a
 * WAV clipped this way POSTs to `/api/audio/transcribe` as `audio/wav` and transcribes correctly.
 */
internal object WavWriter {
    private const val HEADER_BYTES = 44
    private const val RIFF = 0x52494646 // "RIFF"
    private const val WAVE = 0x57415645 // "WAVE"
    private const val FMT = 0x666D7420 // "fmt "
    private const val DATA = 0x64617461 // "data"

    /** Canonical PCM WAV around [pcm], which must be 16-bit little-endian mono at [sampleRate]. */
    fun pcm16Mono(
        pcm: ByteArray,
        sampleRate: Int,
    ): ByteArray {
        require(sampleRate > 0) { "Sample rate must be positive: $sampleRate" }
        val byteRate = sampleRate * BYTES_PER_SAMPLE
        val header =
            ByteBuffer
                .allocate(HEADER_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    putInt(RIFF)
                    putInt(HEADER_BYTES - 8 + pcm.size) // RIFF chunk size
                    putInt(WAVE)
                    putInt(FMT)
                    putInt(16) // PCM fmt chunk size
                    putShort(1) // format: PCM
                    putShort(1) // channels: mono
                    putInt(sampleRate)
                    putInt(byteRate)
                    putShort(BYTES_PER_SAMPLE.toShort()) // block align
                    putShort(16) // bits per sample
                    putInt(DATA)
                    putInt(pcm.size)
                }.array()
        return header + pcm
    }

    private const val BYTES_PER_SAMPLE = 2
}
