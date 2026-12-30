package com.flowcam.feature.capture

import android.content.Context
import android.net.Uri
import com.flowcam.core.common.AspectRatio
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.database.PhotoOutputs
import com.flowcam.core.datastore.FlowCamPreferences
import com.flowcam.core.graphics.FilmGradingSerializer
import com.flowcam.feature.filter.FilterCatalogRepository
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 私有持久导出队列（存储在 noBackupFilesDir/pending，支持进程重启后幂等恢复）。
 *
 * 容错与防死循环策略：
 * 1. 参数 JSON 经临时文件原子替换写入，杜绝写盘中途强杀产生半截 JSON；
 * 2. 上次发布的每个 URI 都须确认已删或不存在，无法确认时保留账本，下次启动重试；
 * 3. 记录每条任务的恢复尝试次数，超过上限或遇到 0 字节/损坏文件时隔离至 corrupted 目录，
 *    保留原始字节供排查且彻底杜绝每次启动无限死循环。
 */
internal class CaptureSpool(
    private val dir: File,
    private val quarantineDir: File,
    private val deleteUri: (String) -> Boolean
) {
    constructor(context: Context) : this(
        dir = File(context.noBackupFilesDir, "pending"),
        quarantineDir = File(context.noBackupFilesDir, "corrupted"),
        deleteUri = { raw -> PhotoOutputs.deleteUri(context, Uri.parse(raw)) }
    )

    companion object {
        const val MAX_RECOVERY_ATTEMPTS = 3
    }

    private fun job(id: String) = File(dir, "$id.json")
    private fun jobTmp(id: String) = File(dir, "$id.json.tmp")
    private fun ledger(id: String) = File(dir, "$id.uris")
    private fun ledgerTmp(id: String) = File(dir, "$id.uris.tmp")
    private fun tries(id: String) = File(dir, "$id.tries")
    fun file(id: String) = File(dir, "shot-$id.jpg")

    fun pending(): List<String> = dir.listFiles().orEmpty()
        .filter { it.extension == "json" }
        .sortedBy { it.lastModified() }
        .map { it.nameWithoutExtension }

    fun prepare(id: String, ui: CaptureUiModel, prefs: FlowCamPreferences): File {
        check(dir.isDirectory || dir.mkdirs())
        val payload = JSONObject().apply {
            put("ratio", ui.aspectRatio.name)
            put("filter", ui.selectedFilter.id)
            put("grade", FilmGradingSerializer.encodeParams(ui.gradingParams))
            put("raw", prefs.saveOriginalPhoto)
            put("film", prefs.saveFilteredPhoto)
            put("paper", prefs.saveFramedInstantPhoto)
            put("quality", prefs.jpegQuality)
            put("tier", prefs.renderQualityTier.name)
            put("style", prefs.instantFilmStyleId)
            put("date", prefs.dateWatermarkEnabled)
            put("signature", if (prefs.signatureEnabled) prefs.signatureText else "")
            put("mono", prefs.monoWatermark)
        }.toString()
        val tmp = jobTmp(id)
        tmp.writeText(payload)
        val target = job(id)
        if (!tmp.renameTo(target)) {
            target.writeText(payload)
            runCatching { tmp.delete() }
        }
        return file(id)
    }

    /** 最多三行。整份写入后同步并原子替换，避免强杀截断 URI 末尾数字而误删其他照片。 */
    fun track(id: String, uri: String) {
        val target = ledger(id)
        val tmp = ledgerTmp(id)
        tmp.outputStream().use { out ->
            if (target.exists()) target.inputStream().use { it.copyTo(out) }
            out.write("$uri\n".toByteArray())
            out.flush()
            out.fd.sync()
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** 返回未确认删除的项数。整本保留时，已删除项在下次复核为不存在即可安全通过。 */
    fun clearLedgerUris(id: String): Int {
        val ledgerFile = ledger(id)
        if (!ledgerFile.exists()) return 0
        return runCatching {
            val failed = ledgerFile.readLines().filter(String::isNotBlank).distinct().count { raw ->
                !runCatching { deleteUri(raw) }.getOrDefault(false)
            }
            if (failed == 0 && !ledgerFile.delete()) 1 else failed
        }.getOrDefault(1)
    }

    fun incrementAttempts(id: String): Int {
        val next = (runCatching { tries(id).readText().trim().toInt() }.getOrDefault(0) + 1)
        runCatching {
            if (dir.isDirectory || dir.mkdirs()) {
                tries(id).writeText(next.toString())
            }
        }
        return next
    }

    fun restore(id: String): Pair<CaptureUiModel, FlowCamPreferences> {
        val j = JSONObject(job(id).readText())
        return CaptureUiModel(
            aspectRatio = AspectRatio.valueOf(j.getString("ratio")),
            selectedFilter = FilterCatalogRepository.findById(j.getString("filter")),
            gradingParams = FilmGradingSerializer.decodeParams(j.getString("grade"))
        ) to FlowCamPreferences(
            saveOriginalPhoto = j.getBoolean("raw"),
            saveFilteredPhoto = j.getBoolean("film"),
            saveFramedInstantPhoto = j.getBoolean("paper"),
            jpegQuality = j.getInt("quality"),
            renderQualityTier = RenderQualityTier.valueOf(j.getString("tier")),
            instantFilmStyleId = j.getString("style"),
            dateWatermarkEnabled = j.getBoolean("date"),
            signatureText = j.optString("signature"),
            signatureEnabled = j.optString("signature").isNotEmpty(),
            monoWatermark = j.optBoolean("mono")
        )
    }

    /** 将损坏或超过最大重试次数的任务隔离至 corrupted 目录，防止启动无限重试且不粗暴销毁原片 */
    fun quarantine(id: String, reason: String) {
        // 回收失败的账本必须继续由 job 索引，避免失去重试入口。
        if (ledger(id).exists()) return
        runCatching {
            if (quarantineDir.isDirectory || quarantineDir.mkdirs()) {
                val srcFile = file(id)
                if (srcFile.exists() && srcFile.length() > 0L) {
                    val dst = File(quarantineDir, srcFile.name)
                    if (!srcFile.renameTo(dst)) {
                        srcFile.copyTo(dst, overwrite = true)
                        srcFile.delete()
                    }
                } else {
                    srcFile.delete()
                }
                File(quarantineDir, "$id.reason.txt").writeText(reason)
            }
        }
        runCatching { job(id).delete() }
        runCatching { jobTmp(id).delete() }
        runCatching { ledgerTmp(id).delete() }
        runCatching { tries(id).delete() }
    }

    fun complete(id: String) {
        runCatching { job(id).delete() }
        runCatching { jobTmp(id).delete() }
        runCatching { ledger(id).delete() }
        runCatching { ledgerTmp(id).delete() }
        runCatching { tries(id).delete() }
        runCatching { file(id).delete() }
    }
}
