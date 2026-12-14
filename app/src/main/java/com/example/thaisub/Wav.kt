package com.example.thaisub

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16비트 모노 PCM 데이터를 WAV 파일 바이트로 감싼다. */
object Wav {
    fun fromPcm16(pcm: ByteArray, sampleRate: Int): ByteArray {
        val bb = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + pcm.size)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)                 // fmt 청크 크기
        bb.putShort(1.toShort())      // PCM
        bb.putShort(1.toShort())      // 모노
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)     // 초당 바이트
        bb.putShort(2.toShort())      // 블록 정렬
        bb.putShort(16.toShort())     // 비트 수
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(pcm.size)
        bb.put(pcm)
        return bb.array()
    }
}
