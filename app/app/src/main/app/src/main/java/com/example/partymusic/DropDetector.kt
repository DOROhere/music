package com.example.partymusic

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

class AnalysisResult(val drops: List<Double>, val durationSec: Double)

object DropDetector {
    private const val WINDOW_SEC = 0.1     // one energy value per 0.1 s
    private const val BEFORE = 40           // 4 s of quiet before a drop
    private const val AFTER = 20            // 2 s of loud after it
    private const val MIN_GAP_SEC = 15.0    // drops closer than this are merged

    fun analyse(context: Context, uri: Uri): AnalysisResult {
        val energy = ArrayList<Float>()
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var track = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) { track = i; break }
        }
        require(track >= 0) { "No audio track" }
        extractor.selectTrack(track)

        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()

        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var windowSize = (sampleRate * WINDOW_SEC).toInt()
        var alpha = lowPassAlpha(sampleRate)

        var lp = 0f
        var sumSq = 0.0
        var count = 0
        var totalFrames = 0L
        var inputDone = false
        var outputDone = false
        val info = MediaCodec.BufferInfo()

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10000)
                if (outIdx >= 0) {
                    val out = codec.getOutputBuffer(outIdx)!!
                    out.position(info.offset)
                    out.limit(info.offset + info.size)
                    val shorts = out.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val frames = shorts.remaining() / channels
                    for (f in 0 until frames) {
                        var mono = 0f
                        for (c in 0 until channels) mono += shorts.get() / 32768f
                        mono /= channels
                        lp += alpha * (mono - lp)          // keeps roughly the bass only
                        sumSq += (lp * lp).toDouble()
                        count++
                        totalFrames++
                        if (count >= windowSize) {
                            energy.add(sqrt(sumSq / count).toFloat())
                            sumSq = 0.0
                            count = 0
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    sampleRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    windowSize = (sampleRate * WINDOW_SEC).toInt()
                    alpha = lowPassAlpha(sampleRate)
                }
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }

        val duration = totalFrames.toDouble() / sampleRate
        return AnalysisResult(findDrops(energy), duration)
    }

    private fun lowPassAlpha(sampleRate: Int): Float {
        val x = 2.0 * Math.PI * 150.0 / sampleRate   // about 150 Hz cutoff
        return (x / (1.0 + x)).toFloat()
    }

    private fun findDrops(raw: List<Float>): List<Double> {
        if (raw.size < BEFORE + AFTER + 2) return emptyList()
        val peak = raw.max()
        val e = FloatArray(raw.size) { raw[it] / (peak + 1e-9f) }

        // Prefix sums make the averages fast.
        val prefix = DoubleArray(e.size + 1)
        for (i in e.indices) prefix[i + 1] = prefix[i] + e[i]
        fun avg(from: Int, to: Int) = (prefix[to] - prefix[from]) / (to - from)

        val score = FloatArray(e.size)
        for (i in BEFORE until e.size - AFTER) {
            score[i] = (avg(i, i + AFTER) - avg(i - BEFORE, i)).toFloat()
        }

        val threshold = max(0.15f, (score.max()) * 0.45f)
        val peaks = ArrayList<Int>()
        for (i in 1 until score.size - 1) {
            if (score[i] >= threshold && score[i] >= score[i - 1] && score[i] >= score[i + 1]) peaks.add(i)
        }

        val chosen = ArrayList<Double>()
        for (i in peaks.sortedByDescending { score[it] }) {
            val t = i * WINDOW_SEC
            if (chosen.all { kotlin.math.abs(t - it) >= MIN_GAP_SEC }) chosen.add(t)
        }
        chosen.sort()
        return chosen
    }
}
