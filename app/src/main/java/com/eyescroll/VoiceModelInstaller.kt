package com.eyescroll

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Installs the four files needed by the offline streaming Sherpa-ONNX English model. */
internal object VoiceModelInstaller {
    private const val MODEL_NAME = "sherpa-onnx-streaming-zipformer-en-2023-06-26"
    private const val MODEL_BASE_URL = "https://huggingface.co/csukuangfj/$MODEL_NAME/resolve/main"
    private val modelFiles = listOf(
        ModelFile("encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", 65L * 1024 * 1024),
        ModelFile("decoder-epoch-99-avg-1-chunk-16-left-128.onnx", 1L * 1024 * 1024),
        ModelFile("joiner-epoch-99-avg-1-chunk-16-left-128.onnx", 200L * 1024),
        ModelFile("tokens.txt", 4L * 1024),
    )
    private val totalExpectedBytes = modelFiles.sumOf { it.minimumBytes }

    @Throws(IOException::class)
    fun prepare(context: Context, onProgress: (Int) -> Unit): File {
        val modelDirectory = File(context.filesDir, MODEL_NAME)
        if (isCompleteModel(modelDirectory)) return modelDirectory

        modelDirectory.deleteRecursively()
        if (!modelDirectory.mkdirs() && !modelDirectory.isDirectory) {
            throw IOException("Could not create Sherpa-ONNX model directory")
        }

        var completedBytes = 0L
        var lastReportedPercent = -1
        try {
            modelFiles.forEach { modelFile ->
                val destination = File(modelDirectory, modelFile.name)
                val partial = File(modelDirectory, "${modelFile.name}.part")
                partial.delete()
                download(modelFile, partial) { fileBytes ->
                    val percent = (((completedBytes + fileBytes) * 100) / totalExpectedBytes)
                        .toInt().coerceIn(0, 99)
                    if (percent != lastReportedPercent) {
                        lastReportedPercent = percent
                        onProgress(percent)
                    }
                }
                if (!partial.renameTo(destination)) throw IOException("Could not install ${modelFile.name}")
                completedBytes += destination.length()
            }
            if (!isCompleteModel(modelDirectory)) throw IOException("Downloaded Sherpa-ONNX model is incomplete")
            onProgress(100)
            return modelDirectory
        } catch (error: Exception) {
            modelDirectory.deleteRecursively()
            if (error is IOException) throw error
            throw IOException("Could not download the offline voice model", error)
        }
    }

    private fun download(modelFile: ModelFile, destination: File, onBytes: (Long) -> Unit) {
        val connection = (URL("$MODEL_BASE_URL/${modelFile.name}").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) throw IOException("Voice model download returned HTTP $responseCode")
            var downloaded = 0L
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(destination)).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > MAX_MODEL_FILE_BYTES) throw IOException("Unexpectedly large voice model file")
                        output.write(buffer, 0, count)
                        onBytes(downloaded)
                    }
                }
            }
            if (downloaded < modelFile.minimumBytes) {
                throw IOException("Voice model file ${modelFile.name} was incomplete")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun isCompleteModel(directory: File): Boolean =
        modelFiles.all { File(directory, it.name).isFile && File(directory, it.name).length() >= it.minimumBytes }

    private data class ModelFile(val name: String, val minimumBytes: Long)

    private const val MAX_MODEL_FILE_BYTES = 100L * 1024 * 1024
}
