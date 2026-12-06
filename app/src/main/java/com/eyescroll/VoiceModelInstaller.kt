package com.eyescroll

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Downloads and safely extracts the small offline model once into app-private storage. */
internal object VoiceModelInstaller {
    private const val MODEL_NAME = "vosk-model-small-en-us-0.15"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
    private const val MAX_ARCHIVE_BYTES = 120L * 1024 * 1024
    private const val MAX_EXTRACTED_BYTES = 500L * 1024 * 1024

    @Throws(IOException::class)
    fun prepare(context: Context, onProgress: (Int) -> Unit): File {
        val modelDirectory = File(context.filesDir, MODEL_NAME)
        if (isCompleteModel(modelDirectory)) return modelDirectory

        val archive = File(context.filesDir, "$MODEL_NAME.zip")
        val partialArchive = File(context.filesDir, "$MODEL_NAME.zip.part")
        val extractionRoot = File(context.filesDir, "$MODEL_NAME.extracting")
        modelDirectory.deleteRecursively()
        archive.delete()
        extractionRoot.deleteRecursively()
        partialArchive.delete()

        try {
            download(partialArchive, onProgress)
            if (!partialArchive.renameTo(archive)) {
                throw IOException("Could not save downloaded voice model")
            }
            extractionRoot.mkdirsOrThrow()
            extractSafely(archive, extractionRoot)

            val extractedModel = File(extractionRoot, MODEL_NAME)
            if (!isCompleteModel(extractedModel)) {
                throw IOException("Downloaded voice model is incomplete")
            }
            if (!extractedModel.renameTo(modelDirectory)) {
                throw IOException("Could not install downloaded voice model")
            }
            onProgress(100)
            return modelDirectory
        } finally {
            partialArchive.delete()
            archive.delete()
            extractionRoot.deleteRecursively()
        }
    }

    private fun download(destination: File, onProgress: (Int) -> Unit) {
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) throw IOException("Model download returned HTTP $responseCode")
            val contentLength = connection.contentLengthLong
            if (contentLength > MAX_ARCHIVE_BYTES) throw IOException("Voice model archive is unexpectedly large")

            var downloaded = 0L
            var lastReportedPercent = -1
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(destination)).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > MAX_ARCHIVE_BYTES) throw IOException("Voice model archive is unexpectedly large")
                        output.write(buffer, 0, read)
                        if (contentLength > 0) {
                            val percent = ((downloaded * 100) / contentLength).toInt().coerceIn(0, 99)
                            if (percent != lastReportedPercent) {
                                onProgress(percent)
                                lastReportedPercent = percent
                            }
                        } else if (lastReportedPercent < 0) {
                            onProgress(-1)
                            lastReportedPercent = 0
                        }
                    }
                }
            }
            if (downloaded == 0L) throw IOException("Voice model download was empty")
        } finally {
            connection.disconnect()
        }
    }

    private fun extractSafely(archive: File, destination: File) {
        val destinationRoot = destination.canonicalFile
        val rootPrefix = destinationRoot.path + File.separator
        var extractedBytes = 0L
        ZipInputStream(BufferedInputStream(archive.inputStream())).use { input ->
            var entry = input.nextEntry
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (entry != null) {
                val outputFile = File(destination, entry.name).canonicalFile
                if (outputFile.path != destinationRoot.path && !outputFile.path.startsWith(rootPrefix)) {
                    throw IOException("Voice model archive contains an invalid path")
                }
                if (entry.isDirectory) {
                    outputFile.mkdirsOrThrow()
                } else {
                    outputFile.parentFile?.mkdirsOrThrow()
                    FileOutputStream(outputFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            extractedBytes += read
                            if (extractedBytes > MAX_EXTRACTED_BYTES) {
                                throw IOException("Extracted voice model is unexpectedly large")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                input.closeEntry()
                entry = input.nextEntry
            }
        }
    }

    private fun isCompleteModel(directory: File): Boolean =
        File(directory, "am/final.mdl").isFile && File(directory, "conf/model.conf").isFile

    private fun File.mkdirsOrThrow() {
        if (!exists() && !mkdirs()) throw IOException("Could not create model directory: $path")
    }
}
