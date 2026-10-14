package com.blindassist.app.detect

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** Runs the YOLOv8n TFLite model from assets on the phone (LiteRT, CPU). */
class YoloDetector(context: Context, modelAsset: String = MODEL_ASSET) : Closeable {

    private val interpreter: Interpreter
    private val inputSize: Int
    /** litert-torch exports keep PyTorch's NCHW layout; older TF-based exports use NHWC. */
    private val channelsFirst: Boolean
    private val numChannels: Int
    private val numAnchors: Int
    private val inputBuffer: ByteBuffer
    private val pixels: IntArray
    private val postProcessor = YoloPostProcessor()

    /** Mean luminance (0..1) of the last frame; used to detect low-light conditions. */
    @Volatile var lastMeanLuma: Float = 1f
        private set

    init {
        interpreter = Interpreter(loadModel(context, modelAsset), Interpreter.Options().setNumThreads(4))
        val inTensor = interpreter.getInputTensor(0)
        require(inTensor.dataType() == DataType.FLOAT32) {
            "Expected a float32-input model, got ${inTensor.dataType()}"
        }
        val inShape = inTensor.shape()
        channelsFirst = inShape[1] == 3 // [1, 3, H, W] vs [1, H, W, 3]
        inputSize = if (channelsFirst) inShape[2] else inShape[1]
        val outShape = interpreter.getOutputTensor(0).shape() // [1, 84, N]
        numChannels = outShape[1]
        numAnchors = outShape[2]
        inputBuffer = ByteBuffer.allocateDirect(4 * inputSize * inputSize * 3).order(ByteOrder.nativeOrder())
        pixels = IntArray(inputSize * inputSize)
    }

    @Synchronized
    fun detect(frame: Bitmap): List<Detection> {
        // Stretch to the square input; boxes come back normalised so they map straight onto the frame.
        val scaled = Bitmap.createScaledBitmap(frame, inputSize, inputSize, true)
        scaled.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        if (scaled !== frame) scaled.recycle()

        inputBuffer.rewind()
        val plane = pixels.size
        var lumaSum = 0f
        for ((i, p) in pixels.withIndex()) {
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            if (channelsFirst) {
                inputBuffer.putFloat(4 * i, r)
                inputBuffer.putFloat(4 * (plane + i), g)
                inputBuffer.putFloat(4 * (2 * plane + i), b)
            } else {
                inputBuffer.putFloat(r)
                inputBuffer.putFloat(g)
                inputBuffer.putFloat(b)
            }
            lumaSum += 0.299f * r + 0.587f * g + 0.114f * b
        }
        lastMeanLuma = lumaSum / pixels.size

        val output = Array(1) { Array(numChannels) { FloatArray(numAnchors) } }
        inputBuffer.rewind()
        interpreter.run(inputBuffer, output)
        return postProcessor.process(output[0], inputSize)
    }

    override fun close() = interpreter.close()

    private fun loadModel(context: Context, asset: String): MappedByteBuffer {
        context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).use { stream ->
                return stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    companion object {
        const val MODEL_ASSET = "yolov8n.tflite"
    }
}
