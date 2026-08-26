package com.timelinereplay.app.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.timelinereplay.app.render.FilmRenderer
import java.io.File

class VideoExportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Renders every frame produced by a [FilmRenderer] and encodes it into an
 * H.264 MP4 using the device hardware encoder.
 *
 * Strategy: draw each frame into an ARGB Bitmap, convert it to YUV420 (BT.601,
 * limited range) directly into the encoder's input [android.media.Image]
 * planes — honouring arbitrary row/pixel strides so both fully-planar (I420)
 * and semi-planar (NV12) encoders work — then mux the elementary stream with
 * MediaMuxer.
 */
class VideoExporter {

    fun export(
        renderer: FilmRenderer,
        outFile: File,
        onProgress: (framesDone: Int, totalFrames: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): File {
        val width = renderer.width
        val height = renderer.height
        val fps = renderer.fps
        val total = renderer.totalFrames

        val bitrate = (width * height * fps * 0.18).toInt().coerceIn(3_500_000, 9_000_000)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(width * height)

        try {
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val info = MediaCodec.BufferInfo()
            var muxerTrack = -1
            var muxerStarted = false
            var frame = 0
            var eosSent = false
            var sawEos = false
            val timeoutUs = 10_000L

            while (!sawEos) {
                if (isCancelled()) throw InterruptedException("Export cancelled")

                // ---- feed ----
                if (!eosSent) {
                    val inIdx = encoder.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        if (frame < total) {
                            val image = try {
                                encoder.getInputImage(inIdx)
                            } catch (e: Exception) {
                                null
                            } ?: throw VideoExportException(
                                "This device's video encoder does not support the required " +
                                    "image-input mode."
                            )
                            renderAndConvert(renderer, frame, bitmap, canvas, pixels, image)
                            encoder.queueInputBuffer(
                                inIdx, 0, width * height * 3 / 2,
                                presentationUs(frame, fps), 0
                            )
                            frame++
                            onProgress(frame, total)
                        } else {
                            encoder.queueInputBuffer(
                                inIdx, 0, 0,
                                presentationUs(frame, fps) + 1,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            eosSent = true
                        }
                    }
                }

                // ---- drain ----
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(info, if (eosSent) timeoutUs else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            muxerTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                info.size = 0
                            }
                            val encoded = encoder.getOutputBuffer(outIdx)
                            if (encoded != null && info.size > 0 && muxerStarted) {
                                encoded.position(info.offset)
                                encoded.limit(info.offset + info.size)
                                muxer.writeSampleData(muxerTrack, encoded, info)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                sawEos = true
                            }
                            if (sawEos) break
                        }
                        else -> break
                    }
                }
            }

            if (!muxerStarted) {
                throw VideoExportException(
                    "The video encoder produced no output. Try again, or restart the app."
                )
            }
            return outFile
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            bitmap.recycle()
        }
    }

    // ------------------------------------------------------------------
    // Frame rendering + colour conversion
    // ------------------------------------------------------------------

    private fun renderAndConvert(
        renderer: FilmRenderer,
        frame: Int,
        bitmap: Bitmap,
        canvas: Canvas,
        pixels: IntArray,
        image: android.media.Image
    ) {
        renderer.drawFrame(frame, canvas)
        val w = bitmap.width
        val h = bitmap.height
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        // --- Luma plane ---
        val yPlane = image.planes[0]
        val yBuf = yPlane.buffer
        val yRowStride = yPlane.rowStride
        var p = 0
        for (row in 0 until h) {
            val base = row * yRowStride
            for (col in 0 until w) {
                val c = pixels[p++]
                yBuf.put(base + col, yOf(c).toByte())
            }
        }

        // --- Chroma planes (2×2 box-filtered) ---
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val uPix = uPlane.pixelStride
        val vPix = vPlane.pixelStride
        val cw = w / 2
        val chh = h / 2
        for (row in 0 until chh) {
            val uBase = row * uPlane.rowStride
            val vBase = row * vPlane.rowStride
            for (col in 0 until cw) {
                val i00 = row * 2 * w + col * 2
                val c0 = pixels[i00]
                val c1 = pixels[i00 + 1]
                val c2 = pixels[i00 + w]
                val c3 = pixels[i00 + w + 1]
                val r = ((c0 shr 16 and 0xFF) + (c1 shr 16 and 0xFF) +
                    (c2 shr 16 and 0xFF) + (c3 shr 16 and 0xFF)) shr 2
                val g = ((c0 shr 8 and 0xFF) + (c1 shr 8 and 0xFF) +
                    (c2 shr 8 and 0xFF) + (c3 shr 8 and 0xFF)) shr 2
                val b = ((c0 and 0xFF) + (c1 and 0xFF) +
                    (c2 and 0xFF) + (c3 and 0xFF)) shr 2
                uBuf.put(uBase + col * uPix, uOf(r, g, b).toByte())
                vBuf.put(vBase + col * vPix, vOf(r, g, b).toByte())
            }
        }
    }

    private fun presentationUs(frame: Int, fps: Int): Long = frame * 1_000_000L / fps

    /* BT.601 limited-range integer conversion (Y:16-235, UV:128-centred). */
    private fun yOf(c: Int): Int =
        ((66 * (c shr 16 and 0xFF) + 129 * (c shr 8 and 0xFF) + 25 * (c and 0xFF) + 128) shr 8) + 16

    private fun uOf(r: Int, g: Int, b: Int): Int =
        ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128

    private fun vOf(r: Int, g: Int, b: Int): Int =
        ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
}
