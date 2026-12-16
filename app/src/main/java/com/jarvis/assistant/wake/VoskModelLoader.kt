package com.jarvis.assistant.wake

import android.content.Context
import android.content.res.AssetManager
import org.vosk.Model
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

object VoskModelLoader {

    private const val ASSET_MODEL_DIR = "model-en-us"
    private const val DEST_DIR_NAME = "vosk-model-en-us"
    private const val UNPACKED_MARKER = ".unpacked_v1"

    @Volatile
    private var cachedModel: Model? = null

    @Synchronized
    fun loadModel(context: Context): Model {
        cachedModel?.let { return it }

        val destDir = File(context.filesDir, DEST_DIR_NAME)
        val markerFile = File(destDir, UNPACKED_MARKER)

        if (!markerFile.exists()) {
            if (destDir.exists()) {
                destDir.deleteRecursively()
            }
            destDir.mkdirs()
            copyAssetDir(context.assets, ASSET_MODEL_DIR, destDir)
            markerFile.writeText("ok")
        }

        val model = Model(destDir.absolutePath)
        cachedModel = model
        return model
    }

    private fun copyAssetDir(assets: AssetManager, assetPath: String, destDir: File) {
        val entries = assets.list(assetPath) ?: emptyArray()
        if (entries.isEmpty()) {
            copyAssetFile(assets, assetPath, destDir)
            return
        }
        if (!destDir.exists()) {
            destDir.mkdirs()
        }
        for (entry in entries) {
            val childAsset = "$assetPath/$entry"
            val childEntries = assets.list(childAsset) ?: emptyArray()
            val childDest = File(destDir, entry)
            if (childEntries.isNotEmpty()) {
                copyAssetDir(assets, childAsset, childDest)
            } else {
                copyAssetFile(assets, childAsset, childDest)
            }
        }
    }

    private fun copyAssetFile(assets: AssetManager, assetPath: String, destFile: File) {
        destFile.parentFile?.mkdirs()
        try {
            assets.open(assetPath).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
        } catch (e: IOException) {
            throw IOException("Failed to unpack Vosk asset: $assetPath", e)
        }
    }
}
