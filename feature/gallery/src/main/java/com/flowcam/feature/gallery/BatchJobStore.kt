package com.flowcam.feature.gallery

import android.content.Context
import com.flowcam.core.common.BatchItemIssue
import com.flowcam.core.common.BatchTaskKind
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 持久化批量任务快照（存储在应用私有 noBackupFilesDir/batch-jobs，支持强杀后手动继续或放弃） */
data class PersistedBatchJob(
    val taskId: String,
    val kind: BatchTaskKind,
    val photoIds: List<String>,
    val doneIds: List<String> = emptyList(),
    val failedItems: List<BatchItemIssue> = emptyList(),
    val skippedItems: List<BatchItemIssue> = emptyList(),
    val targetStyleId: String? = null,
    val metadataPatch: BatchMetadataPatch? = null,
    val stage: String = STAGE_RUNNING,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val processedCount: Int
        get() = (doneIds.toSet() + failedItems.map { it.photoId } + skippedItems.map { it.photoId }).size

    val remainingIds: List<String>
        get() {
            val finished = HashSet<String>(doneIds.size + failedItems.size + skippedItems.size)
            finished.addAll(doneIds)
            failedItems.forEach { finished.add(it.photoId) }
            skippedItems.forEach { finished.add(it.photoId) }
            return photoIds.filter { it !in finished }
        }

    companion object {
        const val STAGE_RUNNING = "RUNNING"
        const val STAGE_FAILED = "FAILED"
    }
}

/**
 * 批量任务原子持久化存储：
 * - 纯 Kotlin 转义序列化（无 Android org.json 依赖，纯 JVM 单元测试可直接覆盖）；
 * - 写入采用 .tmp + fd.sync + ATOMIC_MOVE/REPLACE_EXISTING，中断绝不残留半截不可解析文件；
 * - 发现损坏文件自动隔离至 corrupted-batch-*.txt，不造成启动死循环。
 */
class BatchJobStore internal constructor(private val dir: File) {

    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "batch-jobs"))

    private fun activeFile() = File(dir, "active-batch.v1")
    private fun tempFile() = File(dir, "active-batch.v1.tmp")

    @Synchronized
    fun save(job: PersistedBatchJob) {
        check(dir.isDirectory || dir.mkdirs()) { "无法创建批量任务目录" }
        val encoded = encode(job)
        val tmp = tempFile()
        tmp.outputStream().use { out ->
            out.write(encoded.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        val target = activeFile()
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @Synchronized
    fun loadPending(): PersistedBatchJob? {
        val file = activeFile()
        if (!file.isFile) return null
        return try {
            val text = file.readText(Charsets.UTF_8)
            decode(text)
        } catch (_: Exception) {
            quarantineCorrupt(file)
            null
        }
    }

    @Synchronized
    fun clear(): Boolean {
        runCatching { tempFile().delete() }
        val file = activeFile()
        return !file.exists() || file.delete()
    }

    private fun quarantineCorrupt(file: File) {
        runCatching {
            val dst = File(dir, "corrupted-batch-${System.currentTimeMillis()}.v1")
            Files.move(file.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            runCatching { file.delete() }
        }
    }

    companion object {
        private const val HEADER = "FLOWCAM_BATCH_V1"

        private fun esc(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
        }

        private fun unesc(raw: String): String = buildString(raw.length) {
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch == '\\' && i + 1 < raw.length) {
                    when (raw[i + 1]) {
                        '\\' -> append('\\')
                        'n' -> append('\n')
                        'r' -> append('\r')
                        't' -> append('\t')
                        else -> append(raw[i + 1])
                    }
                    i += 2
                } else {
                    append(ch)
                    i++
                }
            }
        }

        internal fun encode(job: PersistedBatchJob): String = buildString {
            appendLine(HEADER)
            appendLine("taskId\t${esc(job.taskId)}")
            appendLine("kind\t${job.kind.name}")
            appendLine("stage\t${esc(job.stage)}")
            appendLine("updatedAtMs\t${job.updatedAtMs}")
            if (job.targetStyleId != null) {
                appendLine("targetStyleId\t${esc(job.targetStyleId)}")
            }
            job.metadataPatch?.let { p ->
                appendLine("patch.applyCaption\t${p.applyCaption}")
                appendLine("patch.caption\t${esc(p.caption)}")
                appendLine("patch.applyLocation\t${p.applyLocation}")
                appendLine("patch.location\t${esc(p.location)}")
                appendLine("patch.applyWeather\t${p.applyWeather}")
                appendLine("patch.weather\t${esc(p.weather)}")
                appendLine("patch.applyBackNote\t${p.applyBackNote}")
                appendLine("patch.backNote\t${esc(p.backNote)}")
            }
            job.photoIds.forEach { appendLine("photo\t${esc(it)}") }
            job.doneIds.forEach { appendLine("done\t${esc(it)}") }
            job.failedItems.forEach { appendLine("failed\t${esc(it.photoId)}\t${esc(it.reason)}") }
            job.skippedItems.forEach { appendLine("skipped\t${esc(it.photoId)}\t${esc(it.reason)}") }
        }

        internal fun decode(text: String): PersistedBatchJob {
            val lines = text.lines().filter { it.isNotEmpty() }
            check(lines.firstOrNull() == HEADER) { "批量任务文件头无效" }
            var taskId = ""
            var kind: BatchTaskKind? = null
            var stage = PersistedBatchJob.STAGE_RUNNING
            var updatedAtMs = 0L
            var targetStyleId: String? = null
            var hasPatch = false
            var applyCaption = false
            var caption = ""
            var applyLocation = false
            var location = ""
            var applyWeather = false
            var weather = ""
            var applyBackNote = false
            var backNote = ""
            val photoIds = ArrayList<String>()
            val doneIds = ArrayList<String>()
            val failedItems = ArrayList<BatchItemIssue>()
            val skippedItems = ArrayList<BatchItemIssue>()

            for (i in 1 until lines.size) {
                val parts = lines[i].split('\t')
                when (parts[0]) {
                    "taskId" -> taskId = unesc(parts.getOrElse(1) { "" })
                    "kind" -> kind = BatchTaskKind.valueOf(parts.getOrElse(1) { "" })
                    "stage" -> stage = unesc(parts.getOrElse(1) { PersistedBatchJob.STAGE_RUNNING })
                    "updatedAtMs" -> updatedAtMs = parts.getOrElse(1) { "0" }.toLong()
                    "targetStyleId" -> targetStyleId = unesc(parts.getOrElse(1) { "" })
                    "patch.applyCaption" -> { hasPatch = true; applyCaption = parts.getOrElse(1) { "false" }.toBooleanStrict() }
                    "patch.caption" -> { hasPatch = true; caption = unesc(parts.getOrElse(1) { "" }) }
                    "patch.applyLocation" -> { hasPatch = true; applyLocation = parts.getOrElse(1) { "false" }.toBooleanStrict() }
                    "patch.location" -> { hasPatch = true; location = unesc(parts.getOrElse(1) { "" }) }
                    "patch.applyWeather" -> { hasPatch = true; applyWeather = parts.getOrElse(1) { "false" }.toBooleanStrict() }
                    "patch.weather" -> { hasPatch = true; weather = unesc(parts.getOrElse(1) { "" }) }
                    "patch.applyBackNote" -> { hasPatch = true; applyBackNote = parts.getOrElse(1) { "false" }.toBooleanStrict() }
                    "patch.backNote" -> { hasPatch = true; backNote = unesc(parts.getOrElse(1) { "" }) }
                    "photo" -> photoIds.add(unesc(parts.getOrElse(1) { "" }))
                    "done" -> doneIds.add(unesc(parts.getOrElse(1) { "" }))
                    "failed" -> failedItems.add(BatchItemIssue(unesc(parts.getOrElse(1) { "" }), unesc(parts.getOrElse(2) { "" })))
                    "skipped" -> skippedItems.add(BatchItemIssue(unesc(parts.getOrElse(1) { "" }), unesc(parts.getOrElse(2) { "" })))
                }
            }
            check(taskId.isNotBlank() && kind != null && photoIds.isNotEmpty()) { "批量任务缺少关键字段" }
            val patch = if (hasPatch) {
                BatchMetadataPatch(
                    applyCaption = applyCaption,
                    caption = caption,
                    applyLocation = applyLocation,
                    location = location,
                    applyWeather = applyWeather,
                    weather = weather,
                    applyBackNote = applyBackNote,
                    backNote = backNote
                )
            } else null
            return PersistedBatchJob(
                taskId = taskId,
                kind = requireNotNull(kind),
                photoIds = photoIds,
                doneIds = doneIds,
                failedItems = failedItems,
                skippedItems = skippedItems,
                targetStyleId = targetStyleId,
                metadataPatch = patch,
                stage = stage,
                updatedAtMs = updatedAtMs
            )
        }
    }
}
