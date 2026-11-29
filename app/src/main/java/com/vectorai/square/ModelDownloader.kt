package com.vectorai.square

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

object ModelDownloader {
    const val MODEL_NAME = "Qwen3-1.7B-Q4_K_M.gguf"
    private const val MODEL_URL =
        "https://huggingface.co/ggml-org/Qwen3-1.7B-GGUF/resolve/daeb8e2d528a760970442092f6bf1e55c3b659eb/Qwen3-1.7B-Q4_K_M.gguf"
    private const val EXPECTED_SHA256 =
        "d2387ca2dbfee2ffabce7120d3770dadca0b293052bc2f0e138fdc940d9bc7b5"

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models"), MODEL_NAME)

    suspend fun isModelReady(context: Context): Boolean = withContext(Dispatchers.IO) {
        val file = modelFile(context)
        file.isFile && file.length() > 0L
    }

    suspend fun partialBytes(context: Context): Long = withContext(Dispatchers.IO) {
        File(File(context.filesDir, "models"), "$MODEL_NAME.part").length()
    }

    suspend fun download(
        context: Context,
        onProgress: suspend (downloaded: Long, total: Long, speedBytesPerSecond: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "models")
        if (!directory.exists() && !directory.mkdirs()) {
            error("Не удалось создать папку для модели")
        }

        val destination = modelFile(context)
        val partial = File(directory, "$MODEL_NAME.part")
        if (destination.exists() && destination.length() > 0L) return@withContext

        var offset = partial.length()
        var connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "VectorAI-Android")
            if (offset > 0L) setRequestProperty("Range", "bytes=$offset-")
        }

        try {
            var response = connection.responseCode
            if (response == 416) {
                partial.delete()
                offset = 0L
                connection.disconnect()
                connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "VectorAI-Android")
                }
                response = connection.responseCode
            }

            if (response !in listOf(HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL)) {
                error("Сервер вернул HTTP $response")
            }

            if (offset > 0L && response == HttpURLConnection.HTTP_OK) {
                // The server ignored Range: restart cleanly to avoid corrupting the model.
                partial.delete()
                offset = 0L
            }

            val responseLength = connection.contentLengthLong
            val total = if (response == HttpURLConnection.HTTP_PARTIAL) {
                connection.getHeaderField("Content-Range")
                    ?.substringAfterLast('/')?.toLongOrNull() ?: (offset + responseLength)
            } else {
                responseLength
            }

            connection.inputStream.use { input ->
                RandomAccessFile(partial, "rw").use { output ->
                    output.seek(offset)
                    val buffer = ByteArray(256 * 1024)
                    var downloaded = offset
                    var lastReport = offset
                    var lastReportAt = System.nanoTime()
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        if (downloaded - lastReport >= 1024 * 1024 || (total > 0 && downloaded == total)) {
                            val now = System.nanoTime()
                            val elapsedSeconds = (now - lastReportAt).toDouble() / 1_000_000_000.0
                            val speed = if (elapsedSeconds > 0.0) ((downloaded - lastReport) / elapsedSeconds).toLong() else 0L
                            onProgress(downloaded, total, speed)
                            lastReport = downloaded
                            lastReportAt = now
                        }
                    }
                    output.fd.sync()
                    onProgress(downloaded, total, 0L)
                }
            }
        } finally {
            connection.disconnect()
        }

        val actualHash = sha256(partial)
        if (!actualHash.equals(EXPECTED_SHA256, ignoreCase = true)) {
            partial.delete()
            error("Проверка целостности не пройдена. Повторите загрузку.")
        }

        if (destination.exists()) destination.delete()
        if (!partial.renameTo(destination)) {
            error("Не удалось сохранить загруженную модель")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
