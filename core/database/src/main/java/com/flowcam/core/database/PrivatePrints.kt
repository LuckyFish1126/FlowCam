package com.flowcam.core.database

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import kotlinx.coroutines.sync.Mutex

/** 仅管理本应用无框底片，禁止用数据库中任意路径删除文件。 */
object PrivatePrints {
    val lock = Mutex()
    fun directory(context: Context) = File(context.applicationContext.noBackupFilesDir, "print-sources")
    fun file(context: Context, path: String?): File? = path?.let { File(it) }
        ?.takeIf { it.parentFile == directory(context) && it.extension == "jpg" && it.isFile }

    fun delete(context: Context, path: String?): Boolean {
        if (path.isNullOrBlank()) return true
        val candidate = File(path)
        if (candidate.parentFile != directory(context) || candidate.extension != "jpg") return false
        return !candidate.exists() || (candidate.isFile && candidate.delete())
    }

    /** 调用方持锁，且必须先成功读取 Room 全部路径。撤销窗口内不触发重复扫描。 */
    internal fun sweep(directory: File, referenced: Set<String>): Int {
        if (!directory.exists()) return 0
        val files = directory.listFiles() ?: return 1
        return files.count {
            it.isFile && it.extension == "jpg" && it.absolutePath !in referenced && !it.delete()
        }
    }

    fun ratio(context: Context, uri: Uri): Float {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth.toFloat() / bounds.outHeight else 0f
    }
}
