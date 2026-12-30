package com.flowcam.core.database

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.flowcam.core.database.entity.PhotoRecordEntity
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/** 只处理具体的 MediaStore 图片行。查询异常或未知协议不能证明记录已丢失。 */
object PhotoOutputs {
    private enum class Status { ABSENT, EMPTY, PRESENT, UNKNOWN }

    private fun isImage(uri: Uri) = uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
        uri.pathSegments.let { it.size == 4 && it[1] == "images" && it[2] == "media" && it[3].toLongOrNull() != null }

    private fun status(context: Context, uri: Uri): Status = try {
        when {
            uri.scheme == "file" && !uri.path.isNullOrBlank() -> {
                val file = File(requireNotNull(uri.path))
                when {
                    !file.exists() -> Status.ABSENT
                    file.length() == 0L -> Status.EMPTY
                    else -> Status.PRESENT
                }
            }
            isImage(uri) -> context.contentResolver.query(
                uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null
            )?.use {
                when {
                    !it.moveToFirst() -> Status.ABSENT
                    it.isNull(0) -> Status.UNKNOWN
                    it.getLong(0) > 0 -> Status.PRESENT
                    else -> Status.EMPTY
                }
            } ?: Status.UNKNOWN
            else -> Status.UNKNOWN
        }
    } catch (e: Exception) {
        Log.w("PhotoOutputs", "无法核实图片，保留记录", e)
        Status.UNKNOWN
    }

    fun isMissing(context: Context, uri: Uri, protectEmpty: Boolean = false): Boolean = when (status(context, uri)) {
        Status.ABSENT -> true
        Status.EMPTY -> !protectEmpty
        else -> false
    }

    fun deleteUri(context: Context, uri: Uri): Boolean {
        if (!isImage(uri)) return status(context, uri) == Status.ABSENT
        val deleted = try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (e: Exception) {
            Log.w("PhotoOutputs", "图片删除失败，复核是否已移除", e)
            false
        }
        return deleted || status(context, uri) == Status.ABSENT
    }

    internal fun deleteCopies(primary: String, outputs: List<String>, delete: (String) -> Boolean): List<String> {
        val failed = outputs.distinct().filter { it.isNotBlank() && it != primary && !delete(it) }
        // 副本有失败时保留主图和记录，下次重试仍可看见。
        return if (failed.isEmpty() && !delete(primary)) listOf(primary) else failed
    }

    fun deleteAll(context: Context, record: PhotoRecordEntity): List<String> {
        val outputs = runCatching { JSONObject(record.gradingParamsJson).optJSONObject("outputs") }.getOrNull()
        val copies = outputs?.keys()?.asSequence()?.mapNotNull { outputs.opt(it) as? String }?.toList().orEmpty()
        return deleteCopies(record.mediaStoreUri, copies) { deleteUri(context, Uri.parse(it)) }
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "pending-prints")
    private fun marker(context: Context, id: String): File {
        require(id.isNotBlank() && '/' !in id)
        return File(directory(context), "$id.uri")
    }

    /** 在 insert 前同步写下唯一文件名，返回 URI 后立刻替换。随后的 Room 提交决定是否回收。 */
    fun track(context: Context, id: String, value: String) {
        val file = marker(context, id)
        val dir = file.parentFile!!
        check(dir.isDirectory || dir.mkdirs())
        val tmp = File(dir, "$id.tmp")
        tmp.outputStream().use { it.write(value.toByteArray()); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun finish(context: Context, id: String): Boolean {
        val file = marker(context, id)
        return !file.exists() || file.delete()
    }

    // 只有 insert 返回后、URI 落盘前进程终止才需按应用独占的随机文件名查询。
    private fun targets(context: Context, value: String): List<Uri> {
        if (value.startsWith("content://")) return listOf(Uri.parse(value))
        require(value.startsWith("FLOWCAM_"))
        val media = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val query = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "_display_name=? AND relative_path=? AND owner_package_name=?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(value, "Pictures/FlowCam/", context.packageName))
        }
        return checkNotNull(context.contentResolver.query(media, arrayOf("_id"), query, null)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(android.content.ContentUris.withAppendedId(media, cursor.getLong(0))) }
        }
    }

    fun rollback(context: Context, id: String): Boolean = try {
        val file = marker(context, id)
        !file.exists() || (targets(context, file.readText()).all { deleteUri(context, it) } && finish(context, id))
    } catch (e: Exception) {
        Log.w("PhotoOutputs", "保留待恢复相纸账本", e)
        false
    }

    /** 调用方持 PrivatePrints.lock。单独分享的输出发布后无须等 Room 入册。 */
    suspend fun recoverPending(context: Context, library: PhotoLibraryRepository): Boolean {
        val dir = directory(context)
        if (!dir.exists()) return true
        val files = dir.listFiles() ?: return false
        var ok = true
        for (file in files) {
            if (file.extension != "uri") continue
            val id = file.nameWithoutExtension
            val recovered = try {
                val value = file.readText()
                val committed = if (id.startsWith("share-") && value.startsWith("content://")) {
                    checkNotNull(context.contentResolver.query(
                        Uri.parse(value), arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null
                    )).use { !it.moveToFirst() || it.getInt(0) == 0 }
                } else library.getPhotoById(id)?.mediaStoreUri == value
                if (committed) finish(context, id) else rollback(context, id)
            } catch (e: Exception) {
                Log.w("PhotoOutputs", "相纸账本恢复失败", e)
                false
            }
            if (!recovered) ok = false
        }
        return ok
    }
}
