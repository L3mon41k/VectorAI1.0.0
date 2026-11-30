package com.vectorai.square

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun interface NativeProgressCallback {
    fun onProgress(stage: String)
}

object LlamaEngine {
    init {
        System.loadLibrary("vectorai")
    }

    private external fun nativeLoadModel(path: String)
    private external fun nativeGenerate(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        callback: NativeProgressCallback
    ): String
    private external fun nativeUnloadModel()

    @Volatile
    private var loaded = false

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        if (!loaded) {
            val model = ModelDownloader.modelFile(context)
            check(model.isFile && model.length() > 0L) {
                "Сначала загрузите модель Qwen3."
            }
            nativeLoadModel(model.absolutePath)
            loaded = true
        }
    }

    suspend fun generate(
        prompt: String,
        deepThinking: Boolean,
        onStage: (String) -> Unit
    ): String = withContext(Dispatchers.Default) {
        check(loaded) { "Локальная модель ещё не загружена." }
        val callback = NativeProgressCallback { stage -> onStage(stage) }
        nativeGenerate(
            prompt,
            if (deepThinking) 512 else 256,
            if (deepThinking) 0.65f else 0.75f,
            callback
        ).trim()
    }

    suspend fun unload() = withContext(Dispatchers.IO) {
        if (loaded) {
            nativeUnloadModel()
            loaded = false
        }
    }
}
