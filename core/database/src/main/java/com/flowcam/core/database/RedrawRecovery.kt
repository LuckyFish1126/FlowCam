package com.flowcam.core.database

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val REDRAW_RECOVERY_TAG = "FlowCamRedrawRecovery"

/**
 * 重绘前保留旧成品与 .uri 日志，Room 提交后同目录改名为 .done，只待清理。
 * 若进程在提交和改名之间被杀，依据 Room 同次写入的 token 判定，避免回滚已提交的新图。
 * 恢复与重绘都在 PrivatePrints.lock 内运行，无法确认归属的备份留给人工处理。
 */
class RedrawRecovery internal constructor(
    private val recoveryDir: File,
    private val quarantineDir: File,
    private val legacyBackupDir: File? = null,
    private val openInput: (String) -> InputStream?,
    private val openOutput: (String) -> OutputStream?,
    private val touchMediaStore: (String) -> Unit = {},
    private val logger: (String, Throwable?) -> Unit = { _, _ -> }
) {
    constructor(context: Context) : this(
        recoveryDir = File(context.applicationContext.noBackupFilesDir, "redraw-recovery"),
        quarantineDir = File(context.applicationContext.noBackupFilesDir, "redraw-corrupted"),
        legacyBackupDir = context.applicationContext.noBackupFilesDir,
        openInput = { raw -> context.applicationContext.contentResolver.openInputStream(Uri.parse(raw)) },
        openOutput = { raw -> context.applicationContext.contentResolver.openOutputStream(Uri.parse(raw), "wt") },
        touchMediaStore = { raw ->
            val uri = Uri.parse(raw)
            if (uri.scheme == "content") {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                    }
                    context.applicationContext.contentResolver.update(uri, values, null, null)
                } catch (_: Throwable) {
                }
            }
        },
        logger = { msg, err ->
            if (err != null) Log.w(REDRAW_RECOVERY_TAG, msg, err) else Log.i(REDRAW_RECOVERY_TAG, msg)
        }
    )

    companion object {
        const val MAX_RECOVERY_ATTEMPTS = 3
        private const val TOKEN = "redrawToken"
        private const val UPDATED_AT = "redrawUpdatedAt"

        /** Room v4 没有更新时间列。保留原 outputs 等所有字段，随编辑结果一次提交。 */
        fun committedParams(params: String, token: String): String = JSONObject(params)
            .put(TOKEN, token)
            .put(UPDATED_AT, System.currentTimeMillis())
            .toString()

        /** 应用启动时执行的统一恢复入口（须在 MediaStoreReconciler 之前运行） */
        suspend fun recoverOnStartup(
            context: Context,
            library: PhotoLibraryRepository
        ): Int = withContext(Dispatchers.IO) {
            PrivatePrints.lock.withLock {
                RedrawRecovery(context).recoverAllPending { id ->
                    library.getPhotoById(id)?.let { record ->
                        val params = runCatching { JSONObject(record.gradingParamsJson) }.getOrNull() ?: return@let null
                        Target(record.mediaStoreUri, params.optString(TOKEN), params.optLong(UPDATED_AT))
                    }
                }
            }
        }
    }

    internal data class Target(val uri: String, val token: String = "", val updatedAt: Long = 0L)

    private fun journalFile(id: String) = File(recoveryDir, "redraw-$id.uri")
    private fun doneFile(id: String) = File(recoveryDir, "redraw-$id.done")
    private fun journalTmp(id: String) = File(recoveryDir, "redraw-$id.uri.tmp")
    fun backupFile(id: String) = File(recoveryDir, "restore-$id.jpg")
    private fun backupTmp(id: String) = File(recoveryDir, "restore-$id.jpg.tmp")
    private fun triesFile(id: String) = File(recoveryDir, "redraw-$id.tries")

    /**
     * 原子创建原成品备份与恢复日志。
     * 若此前已有同一照片的未清理旧备份，先归档隔离，避免永久阻塞后续重绘。
     */
    fun createBackup(id: String, targetUri: String, token: String? = null): File {
        check(recoveryDir.isDirectory || recoveryDir.mkdirs()) { "无法创建恢复目录" }
        if (doneFile(id).exists()) {
            check(complete(id)) { "上次重绘清理未完成" }
        } else if (backupFile(id).exists() || journalFile(id).exists()) {
            check(quarantine(id, "开始新重绘前发现残留备份")) { "上次重绘备份隔离失败" }
        }

        val tmpBackup = backupTmp(id)
        val targetBackup = backupFile(id)
        try {
            val copied = checkNotNull(openInput(targetUri)) { "无法读取原成品以创建备份" }.use { input ->
                tmpBackup.outputStream().use { out ->
                    val n = input.copyTo(out)
                    out.fd.sync()
                    n
                }
            }
            check(copied > 0L) { "原成品为空，拒绝覆写" }
            check(tmpBackup.renameTo(targetBackup)) { "无法提交原成品备份" }

            val tmpJournal = journalTmp(id)
            tmpJournal.outputStream().use { out ->
                out.write((if (token == null) targetUri else "$targetUri\n$token").toByteArray())
                out.fd.sync()
            }
            check(tmpJournal.renameTo(journalFile(id))) { "无法提交重绘日志" }
            return targetBackup
        } catch (t: Throwable) {
            complete(id)
            throw t
        }
    }

    fun markCommitted(id: String): Boolean {
        val marked = doneFile(id).isFile || journalFile(id).renameTo(doneFile(id))
        if (!marked) logger("重绘日志改名失败，启动时按 Room 提交标记复核 id=$id", null)
        return marked
    }

    fun restoreToTarget(id: String, targetUri: Uri): Boolean =
        restoreToTarget(id, targetUri.toString(), backupFile(id))

    /** 将备份字节还原回目标 URI，并通知 MediaStore 刷新修改时间 */
    private fun restoreToTarget(id: String, targetUri: String, backup: File): Boolean {
        if (!backup.isFile || backup.length() <= 0L) return false
        return runCatching {
            backup.inputStream().use { input ->
                checkNotNull(openOutput(targetUri)) { "无法打开目标 URI 执行回滚" }.use { out ->
                    check(input.copyTo(out) > 0L)
                    out.flush()
                }
            }
            touchMediaStore(targetUri)
            true
        }.onFailure { err ->
            logger("回滚原成品失败 id=$id uri=$targetUri", err)
        }.getOrDefault(false)
    }

    /** 必须先删数据再删索引。清理中断保留 .done，下次启动仍只做清理。 */
    fun complete(id: String): Boolean {
        val files = listOf(backupFile(id), backupTmp(id), journalTmp(id), triesFile(id), journalFile(id), doneFile(id))
        return files.all { file ->
            val removed = !file.exists() || file.delete()
            if (!removed) logger("重绘清理失败，保留日志等待重试：${file.name}", null)
            removed
        }
    }

    fun pendingIds(): List<String> {
        val ids = linkedSetOf<String>()
        recoveryDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("redraw-") && (it.extension == "uri" || it.extension == "done") }
            .sortedBy { it.lastModified() }
            .forEach { f ->
                ids.add(f.nameWithoutExtension.removePrefix("redraw-"))
            }
        return ids.toList()
    }

    private fun File?.backups(): List<File> = this?.listFiles().orEmpty()
        .filter { it.isFile && it.name.startsWith("restore-") && it.extension == "jpg" }

    /** 回滚失败时目标可能暂为 0 字节，对账不得误删对应记录和私有底片。 */
    fun protectedIds(): Set<String> = buildSet {
        addAll(pendingIds())
        legacyBackupDir.backups().mapTo(this) { it.nameWithoutExtension.removePrefix("restore-") }
        recoveryDir.backups().mapTo(this) { it.nameWithoutExtension.removePrefix("restore-") }
        quarantineDir.backups().mapTo(this) { it.nameWithoutExtension.removePrefix("restore-").substringBeforeLast('-') }
    }

    /** 只统计成功写回的张数，已提交日志的重试清理不计为回滚。 */
    internal suspend fun recoverAllPending(lookup: suspend (String) -> Target?): Int {
        var recovered = 0
        val pending = pendingIds().toSet()
        for (id in pending) {
            if (doneFile(id).isFile) {
                complete(id)
                continue
            }

            // fix5/6 的 .uri 仅有第一行，fix7 第二行是这次重绘独有的 token。
            val lines = try {
                journalFile(id).readLines()
            } catch (e: Exception) {
                logger("重绘日志读取失败，保留待重试 id=$id", e)
                continue
            }
            val uri = lines.firstOrNull()
            val token = lines.getOrNull(1)
            if (uri.isNullOrBlank() || lines.size > 2 || token?.isBlank() == true) {
                quarantine(id, "恢复日志损坏，无法确认归属")
                continue
            }
            if (token != null) {
                val record = try {
                    lookup(id)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logger("无法核实 Room 提交结果，保留日志待重试 id=$id", e)
                    continue
                }
                if (record == null || record.uri != uri) {
                    quarantine(id, "目标已不存在或记录 URI 已变更")
                    continue
                }
                if (record.token == token) {
                    if (markCommitted(id)) complete(id)
                    continue
                }
            }
            val backup = backupFile(id)
            if (!backup.isFile || backup.length() <= 0L) {
                quarantine(id, "恢复备份缺失或 0 字节")
                continue
            }
            val attempt = incrementAttempts(id) ?: continue
            if (attempt <= MAX_RECOVERY_ATTEMPTS && restoreToTarget(id, uri, backup)) {
                complete(id)
                recovered++
                logger("已回滚中断重绘 id=$id attempt=$attempt", null)
            } else if (attempt >= MAX_RECOVERY_ATTEMPTS) {
                quarantine(id, "目标写回失败已达上限")
            }
        }

        // fix4 没有日志，不能以拍摄时间代替最后更新时间。同一照片有新版日志时始终优先处理新版。
        for (file in legacyBackupDir.backups()) {
            val id = file.nameWithoutExtension.removePrefix("restore-")
            val record = try {
                lookup(id)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger("无法核实旧版备份，保留待重试 id=$id", e)
                continue
            }
            val retryId = "fix4-$id"
            if (id in pending || file.length() == 0L || record == null || record.uri.isBlank() ||
                record.updatedAt <= 0L || record.updatedAt >= file.lastModified()
            ) {
                if (quarantineFile(file, id, "旧版备份时间或归属无法确认，未覆写成品")) triesFile(retryId).delete()
                continue
            }
            val attempt = incrementAttempts(retryId) ?: continue
            if (attempt <= MAX_RECOVERY_ATTEMPTS && restoreToTarget(id, record.uri, file)) {
                if (file.delete()) triesFile(retryId).delete()
                recovered++
            } else if (attempt >= MAX_RECOVERY_ATTEMPTS && quarantineFile(file, id, "旧版备份写回失败已达上限")) {
                triesFile(retryId).delete()
            }
        }

        for (file in recoveryDir.backups()) {
            val id = file.nameWithoutExtension.removePrefix("restore-")
            if (id !in pending) quarantine(id, "缺少重绘日志，保留备份待人工核实")
        }
        recoveryDir.listFiles().orEmpty().filter { it.isFile && it.extension == "tmp" }.forEach {
            if (!it.delete()) logger("清理重绘临时文件失败：${it.name}", null)
        }
        return recovered
    }

    /** 先记录重试次数再打开截断流，计数写不进去时不再冒险覆写。 */
    private fun incrementAttempts(id: String): Int? = runCatching {
        check(recoveryDir.isDirectory || recoveryDir.mkdirs())
        val file = triesFile(id)
        val next = if (file.exists()) file.readText().trim().toInt() + 1 else 1
        val tmp = File(recoveryDir, "redraw-$id.tries.tmp")
        tmp.writeText(next.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        next
    }.onFailure { logger("无法记录重绘重试次数 id=$id", it) }.getOrNull()

    private fun quarantine(id: String, reason: String): Boolean {
        val backup = backupFile(id)
        if (backup.isFile && backup.length() > 0L && !quarantineFile(backup, id, reason)) return false
        return complete(id)
    }

    private fun quarantineFile(file: File, id: String, reason: String): Boolean = runCatching {
        check(quarantineDir.isDirectory || quarantineDir.mkdirs())
        val dst = File(quarantineDir, "restore-$id-${System.currentTimeMillis()}.jpg")
        check(!dst.exists() && file.renameTo(dst))
        File(quarantineDir, "restore-$id.reason.txt").writeText(reason)
        true
    }.onFailure { logger("重绘备份隔离失败 id=$id", it) }.getOrDefault(false)
}
