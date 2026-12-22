package com.repdf.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

object PdfFiles {

    data class CachedPdf(val path: String, val displayName: String)

    suspend fun copyUriToCache(context: Context, uri: Uri): CachedPdf = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "document.pdf"
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
            }
        } catch (_: Exception) {
        }
        val dir = File(context.cacheDir, "pdfs").apply { mkdirs() }
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "document.pdf" }
        val file = File(dir, "${System.currentTimeMillis()}_$safe")
        val input = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        input.use { source ->
            file.outputStream().use { target -> source.copyTo(target) }
        }
        CachedPdf(file.absolutePath, name)
    }

    suspend fun copyAssetToCache(
        context: Context,
        assetPath: String,
        displayName: String,
        cacheFileName: String,
    ): CachedPdf = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "pdfs").apply { mkdirs() }
        val file = File(dir, cacheFileName)
        if (!file.exists() || file.length() == 0L) {
            context.assets.open(assetPath).use { source ->
                file.outputStream().use { target -> source.copyTo(target) }
            }
        }
        CachedPdf(file.absolutePath, displayName)
    }
}
