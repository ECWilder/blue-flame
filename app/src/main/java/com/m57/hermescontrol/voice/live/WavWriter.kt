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

    // Written as literal BYTES, never as integers. Building this header with putInt(0x52494646) on a
    // little-endian buffer writes "FFIR": every tag came out byte-reversed and the gateway rejected
    // the file with ffmpeg's AVERROR_INVALIDDATA. Byte arrays make the mistake impossible.
    private val RIFF = byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte())
    private val WAVE = byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte())
    private val FMT = byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte())
    private val DATA = byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte())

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
                    put(RIFF)
                    putInt(HEADER_BYTES - 8 + pcm.size) // RIFF chunk size
                    put(WAVE)
                    put(FMT)
                    putInt(16) // PCM fmt chunk size
                    putShort(FORMAT_PCM.toShort())
                    putShort(CHANNELS_MONO.toShort())
                    putInt(sampleRate)
                    putInt(byteRate)
                    putShort(BYTES_PER_SAMPLE.toShort()) // block align
                    putShort(BITS_PER_SAMPLE.toShort())
                    put(DATA)
                    putInt(pcm.size)
                }.array()
        return header + pcm
    }

    private const val FORMAT_PCM = 1
    private const val CHANNELS_MONO = 1
    private const val BITS_PER_SAMPLE = 16
    private const val BYTES_PER_SAMPLE = 2
}
