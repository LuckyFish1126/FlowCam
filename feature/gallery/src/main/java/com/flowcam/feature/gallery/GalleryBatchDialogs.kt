package com.flowcam.feature.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowcam.core.common.BatchState
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.theme.FlowCamColors
import com.flowcam.feature.instantfilm.InstantFilmCatalog

@Composable
internal fun PendingBatchRecoveryCard(
    job: PersistedBatchJob,
    onResume: () -> Unit,
    onAbandon: () -> Unit,
    modifier: Modifier = Modifier
) {
    val total = job.photoIds.size
    val done = job.doneIds.size
    val remaining = job.remainingIds.size
    LiquidGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        darkStyle = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "上次中断的${job.kind.label}（已完成 $done/$total，剩余 $remaining）",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (job.kind == com.flowcam.core.common.BatchTaskKind.DELETE_SYSTEM) {
                            "永久删除不会自动继续，请确认是否继续或放弃。"
                        } else {
                            "可从断点继续处理剩余照片，或直接放弃。"
                        },
                        color = Color.White.copy(0.72f),
                        fontSize = 11.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onResume) {
                        Text(
                            text = "继续",
                            color = if (job.kind == com.flowcam.core.common.BatchTaskKind.DELETE_SYSTEM) {
                                FlowCamColors.StatusError
                            } else {
                                FlowCamColors.ShutterAmber
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    TextButton(onClick = onAbandon) {
                        Text("放弃", color = Color.White.copy(0.75f), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BatchProgressCard(
    state: BatchState,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.isActiveOrHasReport) return
    var showDetailDialog by remember { mutableStateOf(false) }

    LiquidGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        darkStyle = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = state.summaryText.ifBlank { state.kind?.label.orEmpty() },
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state.running) {
                        TextButton(onClick = onCancel) {
                            Text("取消", color = FlowCamColors.StatusError, fontSize = 12.sp)
                        }
                    } else {
                        if (state.failedItems.isNotEmpty() || state.skippedItems.isNotEmpty()) {
                            TextButton(onClick = { showDetailDialog = true }) {
                                Text("明细", color = Color.White.copy(0.85f), fontSize = 12.sp)
                            }
                        }
                        if (state.canRetryFailed) {
                            TextButton(onClick = onRetryFailed) {
                                Text("重试失败", color = FlowCamColors.ShutterAmber, fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = onDismiss) {
                            Text("关闭", color = Color.White.copy(0.7f), fontSize = 12.sp)
                        }
                    }
                }
            }
            if (state.running) {
                LinearProgressIndicator(
                    progress = { state.progressFraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = FlowCamColors.ShutterAmber,
                    trackColor = Color.White.copy(0.18f)
                )
            } else if (state.skipped > 0 || state.failed > 0) {
                val hint = buildList {
                    if (state.skipped > 0) add("跳过 ${state.skipped} 张（如无私有底片）")
                    if (state.failed > 0) add("失败 ${state.failed} 张（可点击重试）")
                }.joinToString(" · ")
                Text(text = hint, color = Color.White.copy(0.72f), fontSize = 11.sp)
            }
        }
    }

    if (showDetailDialog) {
        AlertDialog(
            onDismissRequest = { showDetailDialog = false },
            title = { Text("${state.kind?.label.orEmpty()}结果明细") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("总计 ${state.total} 张：成功 ${state.done} · 跳过 ${state.skipped} · 失败 ${state.failed}", fontSize = 13.sp)
                    if (state.skippedItems.isNotEmpty()) {
                        Text("跳过清单（${state.skippedItems.size}）", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        state.skippedItems.take(20).forEach { item ->
                            Text("• ${item.photoId.take(8)}：${item.reason}", fontSize = 11.sp)
                        }
                    }
                    if (state.failedItems.isNotEmpty()) {
                        Text("失败清单（${state.failedItems.size}）", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        state.failedItems.take(20).forEach { item ->
                            Text("• ${item.photoId.take(8)}：${item.reason}", fontSize = 11.sp)
                        }
                    }
                }
            },
            confirmButton = {
                if (state.canRetryFailed) {
                    TextButton(onClick = {
                        showDetailDialog = false
                        onRetryFailed()
                    }) { Text("重试失败项", color = FlowCamColors.ShutterAmber) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDetailDialog = false }) { Text("关闭") }
            }
        )
    }
}

@Composable
internal fun BatchRestyleDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (targetStyleId: String) -> Unit
) {
    var selectedStyleId by remember { mutableStateOf(InstantFilmCatalog.styles.first().id) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量更换相纸（已选 $selectedCount 张）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "选择目标相纸后将逐张从私有底片重绘并覆写系统相册原成品。覆写操作不可撤销；无私有底片的旧照片/导出图会自动跳过并计入跳过清单，退出相册后任务仍会在后台继续运行。",
                    fontSize = 12.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InstantFilmCatalog.styles.forEach { style ->
                        val chosen = style.id == selectedStyleId
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (chosen) FlowCamColors.ShutterAmber else Color.Black.copy(0.08f))
                                .border(
                                    1.dp,
                                    if (chosen) FlowCamColors.ShutterAmber else Color.Gray.copy(0.4f),
                                    CircleShape
                                )
                                .clickable { selectedStyleId = style.id }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(style.paperColorHex))
                                    .border(0.8.dp, Color.Black.copy(0.35f), CircleShape)
                            )
                            Text(
                                text = style.displayName,
                                fontSize = 12.sp,
                                color = if (chosen) Color.Black else Color.Unspecified,
                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedStyleId) }) {
                Text("确认覆写重绘", color = FlowCamColors.ShutterAmber)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
internal fun BatchMetadataEditDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (BatchMetadataPatch) -> Unit
) {
    var applyCaption by remember { mutableStateOf(false) }
    var caption by remember { mutableStateOf("") }
    var applyLocation by remember { mutableStateOf(false) }
    var location by remember { mutableStateOf("") }
    var applyWeather by remember { mutableStateOf(false) }
    var weather by remember { mutableStateOf("") }
    var applyBackNote by remember { mutableStateOf(false) }
    var backNote by remember { mutableStateOf("") }

    val patch = BatchMetadataPatch(
        applyCaption = applyCaption,
        caption = caption,
        applyLocation = applyLocation,
        location = location,
        applyWeather = applyWeather,
        weather = weather,
        applyBackNote = applyBackNote,
        backNote = backNote
    )

    @Composable
    fun FieldRow(
        label: String,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
        value: String,
        onValueChange: (String) -> Unit,
        maxLines: Int = 1
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onCheckedChange(!checked) }
            ) {
                Checkbox(checked = checked, onCheckedChange = onCheckedChange)
                Text("应用「$label」", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (checked) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = { Text("留空表示清空所选照片的$label", fontSize = 12.sp) },
                    singleLine = maxLines == 1,
                    maxLines = maxLines,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量修改配文与背面（已选 $selectedCount 张）") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "仅勾选开启的字段会写入所选照片，未勾选字段保留各自原有内容。将逐张重绘并覆写系统相册（不可撤销），无私有底片的照片会自动跳过。",
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(2.dp))
                FieldRow("正面配文", applyCaption, { applyCaption = it }, caption, { caption = it.take(36) })
                FieldRow("地点", applyLocation, { applyLocation = it }, location, { location = it.take(24) })
                FieldRow("天气", applyWeather, { applyWeather = it }, weather, { weather = it.take(16) })
                FieldRow("背面备注", applyBackNote, { applyBackNote = it }, backNote, { backNote = it.take(200) }, maxLines = 3)
            }
        },
        confirmButton = {
            TextButton(
                enabled = patch.hasAnyField,
                onClick = { onConfirm(patch) }
            ) {
                Text("确认批量写入", color = if (patch.hasAnyField) FlowCamColors.ShutterAmber else Color.Gray)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
internal fun BatchDeleteDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onRemoveAppOnly: () -> Unit,
    onDeleteSystemOriginals: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量删除 $selectedCount 张照片") },
        text = {
            Text(
                "仅移出应用会保留系统相册文件，撤销期结束后清除私有底片。" +
                    "永久删除会逐张删除所选照片关联的原图、滤镜图、相纸成品和私有底片，无法撤销。未能删除的项目会在汇总中列出。"
            )
        },
        confirmButton = {
            TextButton(onClick = onRemoveAppOnly) {
                Text("仅移出应用（可撤销）", color = FlowCamColors.ShutterAmber)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDeleteSystemOriginals) {
                    Text("永久删除", color = FlowCamColors.StatusError)
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}
