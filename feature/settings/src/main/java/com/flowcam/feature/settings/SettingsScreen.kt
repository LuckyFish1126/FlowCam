package com.flowcam.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import com.flowcam.core.database.PrivatePrints
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowcam.core.common.AspectRatio
import com.flowcam.core.common.CameraDeviceDiagnostic
import com.flowcam.core.common.ColorOSFluidCloudAdapter
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.flowcam.core.common.DevelopingDuration
import com.flowcam.core.common.PreviewDiagnosticsBus
import com.flowcam.core.common.PreviewRenderMode
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.designsystem.components.LiquidGlassCircleButton
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.theme.FlowCamColors
import com.flowcam.core.designsystem.theme.FlowCamSpacing
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    library: com.flowcam.core.database.PhotoLibraryRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    cameraDiagnostics: List<CameraDeviceDiagnostic> = emptyList()
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val presetMessage by viewModel.presetActionMessage.collectAsStateWithLifecycle()
    var showResetConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(FlowCamColors.ObsidianCanvas)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = FlowCamSpacing.md, vertical = FlowCamSpacing.md),
        verticalArrangement = Arrangement.spacedBy(FlowCamSpacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlowCamSpacing.md)
        ) {
            LiquidGlassCircleButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回相机",
                onClick = onBack,
                hapticEnabled = prefs.hapticsEnabled
            )
            Column {
                Text(
                    text = "相机设置",
                    style = MaterialTheme.typography.headlineSmall,
                    color = FlowCamColors.TextPrimary
                )
                Text(
                    text = "流影相机 · DataStore 本地持久化",
                    style = MaterialTheme.typography.bodySmall,
                    color = FlowCamColors.TextSecondary
                )
            }
        }

        SettingsSectionCard(title = "画幅与显影") {
            Text("默认照片画幅", style = MaterialTheme.typography.titleSmall, color = FlowCamColors.TextPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AspectRatio.entries.forEach { ratio ->
                    FilterChip(
                        selected = prefs.defaultAspectRatio == ratio,
                        onClick = { viewModel.setAspectRatio(ratio) },
                        label = { Text(ratio.displayLabel) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FlowCamColors.ShutterAmber,
                            selectedLabelColor = FlowCamColors.ViewfinderChassis
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text("拍立得显影时间", style = MaterialTheme.typography.titleSmall, color = FlowCamColors.TextPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DevelopingDuration.entries.forEach { duration ->
                    FilterChip(
                        selected = prefs.developingDuration == duration,
                        onClick = { viewModel.setDevelopingDuration(duration) },
                        label = { Text(duration.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FlowCamColors.ShutterAmber,
                            selectedLabelColor = FlowCamColors.ViewfinderChassis
                        )
                    )
                }
            }
        }

        SettingsSectionCard(title = "交互与性能") {
            val renderDiag by PreviewDiagnosticsBus.state.collectAsStateWithLifecycle()

            Text("实时预览渲染模式", style = MaterialTheme.typography.titleSmall, color = FlowCamColors.TextPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PreviewRenderMode.entries.forEach { mode ->
                    FilterChip(
                        selected = prefs.previewRenderMode == mode,
                        onClick = { viewModel.setPreviewRenderMode(mode) },
                        label = { Text(mode.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FlowCamColors.ShutterAmber,
                            selectedLabelColor = FlowCamColors.ViewfinderChassis
                        )
                    )
                }
            }
            Text(
                text = prefs.previewRenderMode.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = FlowCamColors.TextSecondary
            )
            Text(
                text = "当前引擎: ${renderDiag.activeEngine}\n诊断记录: ${renderDiag.lastDetail}",
                style = MaterialTheme.typography.bodySmall,
                color = if (renderDiag.fallbackTriggered) FlowCamColors.ShutterAmber else FlowCamColors.TextSecondary
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text("渲染质量等级", style = MaterialTheme.typography.titleSmall, color = FlowCamColors.TextPrimary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RenderQualityTier.entries.forEach { tier ->
                    FilterChip(
                        selected = prefs.renderQualityTier == tier,
                        onClick = { viewModel.setRenderQualityTier(tier) },
                        label = { Text(tier.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FlowCamColors.ShutterAmber,
                            selectedLabelColor = FlowCamColors.ViewfinderChassis
                        )
                    )
                }
            }

            SettingsSwitchRow(
                title = "开启物理动画",
                subtitle = "流体胶囊展开与机械出片动效",
                checked = prefs.animationsEnabled,
                onCheckedChange = viewModel::setAnimationsEnabled
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("机械动效速度倍率", style = MaterialTheme.typography.bodyMedium, color = FlowCamColors.TextPrimary)
                    Text(
                        String.format(java.util.Locale.US, "%.1f×", prefs.animationSpeed),
                        style = MaterialTheme.typography.labelMedium,
                        color = FlowCamColors.ShutterAmber
                    )
                }
                Slider(
                    value = prefs.animationSpeed,
                    onValueChange = viewModel::setAnimationSpeed,
                    valueRange = 0.5f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = FlowCamColors.ShutterAmber,
                        activeTrackColor = FlowCamColors.ShutterAmber
                    )
                )
            }
            SettingsSwitchRow(
                title = "机械触觉反馈",
                subtitle = "快门按压、调色归中与按钮震动",
                checked = prefs.hapticsEnabled,
                onCheckedChange = viewModel::setHapticsEnabled
            )
            SettingsSwitchRow(
                title = "机械快门音效",
                subtitle = "快门触发与出片滚轴声音",
                checked = prefs.shutterSoundEnabled,
                onCheckedChange = viewModel::setShutterSoundEnabled
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("背景模糊强度", style = MaterialTheme.typography.bodyMedium, color = FlowCamColors.TextPrimary)
                    Text(
                        "${(prefs.backgroundBlurIntensity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = FlowCamColors.ShutterAmber
                    )
                }
                Slider(
                    value = prefs.backgroundBlurIntensity,
                    onValueChange = viewModel::setBackgroundBlurIntensity,
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = FlowCamColors.ShutterAmber,
                        activeTrackColor = FlowCamColors.ShutterAmber
                    )
                )
            }
        }

        SettingsSectionCard(title = "导出与存储") {
            val context = androidx.compose.ui.platform.LocalContext.current
            val scope = rememberCoroutineScope()
            var bytes by remember { mutableStateOf(0L) }
            var confirm by remember { mutableStateOf(false) }
            var cleaning by remember { mutableStateOf(false) }
            var message by remember { mutableStateOf("") }
            fun sources() = PrivatePrints.directory(context).listFiles().orEmpty().filter { it.isFile && it.extension == "jpg" }
            LaunchedEffect(Unit) { bytes = withContext(Dispatchers.IO) { sources().sumOf { it.length() } } }
            Text("私有无框底片 · %.2f MiB".format(bytes / 1048576.0), color = FlowCamColors.TextPrimary)
            TextButton({ confirm = true }, enabled = bytes > 0 && !cleaning) { Text("清理私有底片") }
            if (message.isNotBlank()) Text(message, color = FlowCamColors.TextSecondary)
            if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                title = { Text("永久清理私有底片？") },
                text = { Text("系统相册成品仍会保留。清理后无法重新编辑这些照片的文字和相纸。") },
                dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
                confirmButton = { TextButton({
                    confirm = false
                    cleaning = true
                    scope.launch {
                        try {
                            bytes = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                                PrivatePrints.lock.withLock {
                                    sources().forEach { if (it.delete()) library.forgetSource(it.path) }
                                    sources().sumOf { it.length() }
                                }
                            }
                            message = if (bytes == 0L) "已清理底片" else "部分底片无法清理"
                        } catch (e: Exception) { message = "清理未完成，请重试" }
                        finally { cleaning = false }
                    }
                }) { Text("永久清理") } })
            SettingsSwitchRow(
                title = "保存原始照片",
                subtitle = "保留未经滤镜处理的原始拍摄图",
                checked = prefs.saveOriginalPhoto,
                onCheckedChange = viewModel::setSaveOriginal
            )
            SettingsSwitchRow(
                title = "保存滤镜成片",
                subtitle = "保存应用当前胶片调色后的高清成片",
                checked = prefs.saveFilteredPhoto,
                onCheckedChange = viewModel::setSaveFiltered
            )
            SettingsSwitchRow(
                title = "保存拍立得相框照",
                subtitle = "导出带纸张质感与签名的完整相纸",
                checked = prefs.saveFramedInstantPhoto,
                onCheckedChange = viewModel::setSaveFramed
            )
            SettingsSwitchRow(
                title = "拍摄时间水印",
                subtitle = "在相纸底边记录日期和时间",
                checked = prefs.dateWatermarkEnabled,
                onCheckedChange = viewModel::setDateWatermarkEnabled
            )
            SettingsSwitchRow("文字签名", "印在相纸下边框", prefs.signatureEnabled, { viewModel.watermark(enabled = it) })
            if (prefs.signatureEnabled) {
                var draft by remember(prefs.signatureText) { mutableStateOf(prefs.signatureText) }
                androidx.compose.material3.OutlinedTextField(
                    value = draft, onValueChange = { draft = it.take(14) }, singleLine = true,
                    label = { Text("签名 · 最多 14 字") },
                    trailingIcon = {
                        androidx.compose.material3.TextButton(enabled = draft != prefs.signatureText,
                            onClick = { viewModel.watermark(text = draft) }) { Text("保存") }
                    })
            }
            SettingsSwitchRow("等宽水印", "关闭后使用衬线体", prefs.monoWatermark, { viewModel.watermark(mono = it) })
            var replay by remember { mutableStateOf(false) }
            androidx.compose.material3.TextButton(onClick = { replay = true }) { Text("重看拍摄引导") }
            if (replay) com.flowcam.core.designsystem.components.CameraGuide(prefs.animationsEnabled) { replay = false }

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("JPEG 导出质量", style = MaterialTheme.typography.bodyMedium, color = FlowCamColors.TextPrimary)
                    Text("${prefs.jpegQuality}%", style = MaterialTheme.typography.labelMedium, color = FlowCamColors.ShutterAmber)
                }
                Slider(
                    value = prefs.jpegQuality.toFloat(),
                    onValueChange = { viewModel.setJpegQuality(it.roundToInt()) },
                    valueRange = 75f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = FlowCamColors.ShutterAmber,
                        activeTrackColor = FlowCamColors.ShutterAmber
                    )
                )
            }
        }

        SettingsSectionCard(title = "权限、流体云与预设导出/导入") {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val activity = ctx as? Activity
            val cameraPermission = android.Manifest.permission.CAMERA
            val notifPermission = android.Manifest.permission.POST_NOTIFICATIONS
            fun hasCameraPerm() = ctx.checkSelfPermission(cameraPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED
            fun hasNotifPerm() = Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(notifPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED
            fun openAppSettings() {
                runCatching {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", ctx.packageName, null)
                        )
                    )
                }
            }
            fun openNotificationSettings(preferPromotion: Boolean = false): Boolean {
                fun open(action: String) = runCatching {
                    ctx.startActivity(Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }.isSuccess
                if (preferPromotion && Build.VERSION.SDK_INT >= 36 && ColorOSFluidCloudAdapter.allowed(ctx) &&
                    open(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                ) return true
                return open(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            }

            var status by remember { mutableStateOf(ColorOSFluidCloudAdapter.status(ctx)) }
            var cameraGranted by remember { mutableStateOf(hasCameraPerm()) }
            var cameraRequestedOnce by remember { mutableStateOf(false) }
            var notifGranted by remember { mutableStateOf(hasNotifPerm()) }
            var notifRequestedOnce by remember { mutableStateOf(false) }

            LifecycleResumeEffect(ctx) {
                status = ColorOSFluidCloudAdapter.status(ctx)
                cameraGranted = hasCameraPerm()
                notifGranted = hasNotifPerm()
                onPauseOrDispose { }
            }

            val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                cameraRequestedOnce = true
                cameraGranted = granted || hasCameraPerm()
            }
            val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                notifRequestedOnce = true
                status = ColorOSFluidCloudAdapter.status(ctx)
                notifGranted = hasNotifPerm()
            }

            val cameraPermanentlyDenied = !cameraGranted && cameraRequestedOnce &&
                (activity == null || !ActivityCompat.shouldShowRequestPermissionRationale(activity, cameraPermission))
            val notifPermanentlyDenied = Build.VERSION.SDK_INT >= 33 && !notifGranted && notifRequestedOnce &&
                (activity == null || !ActivityCompat.shouldShowRequestPermissionRationale(activity, notifPermission))

            // 相机权限状态行：支持首次请求、拒绝后说明及永久拒绝直达系统应用权限页
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("相机权限", style = MaterialTheme.typography.titleSmall, color = FlowCamColors.TextPrimary)
                    Text(
                        text = when {
                            cameraGranted -> "已授权 · 可正常使用实时取景与拍摄"
                            cameraPermanentlyDenied -> "已被永久拒绝，请前往系统权限设置开启"
                            else -> "未授权 · 拍摄照片需要相机权限"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (cameraGranted) FlowCamColors.TextSecondary else FlowCamColors.ShutterAmber
                    )
                }
                TextButton(
                    onClick = {
                        if (cameraGranted || cameraPermanentlyDenied) {
                            openAppSettings()
                        } else {
                            cameraLauncher.launch(cameraPermission)
                        }
                    }
                ) {
                    Text(
                        when {
                            cameraGranted -> "系统设置"
                            cameraPermanentlyDenied -> "去开启"
                            else -> "授权相机"
                        }
                    )
                }
            }

            // 通知权限状态行：区分首次请求、普通拒绝与永久拒绝（永久拒绝直接跳系统通知设置）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("显影通知权限", style = MaterialTheme.typography.titleSmall, color = FlowCamColors.TextPrimary)
                    Text(
                        text = when {
                            notifGranted -> "已授权 · 后台显影与批量任务可展示进度"
                            notifPermanentlyDenied -> "已被系统永久拒绝，请前往系统通知设置开启"
                            else -> "未授权 · 用于后台显影和批量进度提醒"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (notifGranted) FlowCamColors.TextSecondary else FlowCamColors.ShutterAmber
                    )
                }
                if (!notifGranted) {
                    TextButton(
                        onClick = {
                            if (notifPermanentlyDenied) {
                                if (!openNotificationSettings(preferPromotion = false)) {
                                    status = "请在系统设置中管理流影相机通知"
                                }
                            } else {
                                notifLauncher.launch(notifPermission)
                            }
                        }
                    ) {
                        Text(if (notifPermanentlyDenied) "去系统开启" else "允许显影通知")
                    }
                }
            }
            androidx.compose.material3.TextButton(onClick = {
                if (!openNotificationSettings(preferPromotion = true)) {
                    status = "请在系统设置中管理流影相机通知"
                }
            }) { Text("管理通知与实时更新") }
            val clipboard = LocalClipboardManager.current
            Text(
                text = "$status\n取景胶囊为应用内模拟。显影时切到后台或锁屏才请求系统展示，能否显示流体云由系统决定。",
                style = MaterialTheme.typography.bodySmall,
                color = FlowCamColors.TextSecondary
            )
            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val json = prefs.savedFilterGradesJson.ifBlank { "{\"schemaVersion\":1,\"grades\":{}}" }
                        clipboard.setText(AnnotatedString(json))
                        viewModel.notifyPresetExported()
                    },
                shape = RoundedCornerShape(16.dp),
                darkStyle = false
            ) {
                Text(
                    text = "复制已保存滤镜预设 JSON 到剪贴板",
                    style = MaterialTheme.typography.labelLarge,
                    color = FlowCamColors.ShutterAmber,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 11.dp)
                )
            }
            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val pasted = clipboard.getText()?.text
                        viewModel.importFilterPresetsJson(pasted)
                    },
                shape = RoundedCornerShape(16.dp),
                darkStyle = false
            ) {
                Text(
                    text = "从剪贴板导入滤镜预设 JSON",
                    style = MaterialTheme.typography.labelLarge,
                    color = FlowCamColors.TextPrimary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 11.dp)
                )
            }
            presetMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = FlowCamColors.ShutterAmber
                )
            }
        }

        val density = LocalDensity.current
        val bar = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
        val cut = WindowInsets.displayCutout.getTop(density)
        val rects = LocalView.current.rootWindowInsets?.displayCutout?.boundingRects
        val holes = rects.orEmpty().joinToString { "${it.width()}×${it.height()}@${it.left},${it.top}" }
        SettingsSectionCard(title = "Camera2 硬件能力诊断（只读）") {
            Text("hole (宽×高@左,上) = ${holes.ifEmpty { "无" }} px\nbar = $bar px · cut = $cut px · density = ${density.density}", color = FlowCamColors.TextSecondary)
            if (cameraDiagnostics.isEmpty()) {
                Text(
                    text = "当前运行环境未检测到开放的 Camera2 硬件设备（真机安装后将自动展示实际 Camera ID、物理镜头、焦距、缩放区间、分辨率与预览帧率）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = FlowCamColors.TextSecondary
                )
            } else {
                cameraDiagnostics.forEach { dev ->
                    val physicalText = if (dev.physicalIds.isEmpty()) "无多摄物理子 ID" else dev.physicalIds.joinToString(", ")
                    val focalText = if (dev.focalLengthsMm.isEmpty()) "未知" else dev.focalLengthsMm.joinToString("/") { "${it}mm" }
                    val apertureText = if (dev.apertures.isEmpty()) "未知" else dev.apertures.joinToString("/") { "f/$it" }
                    Text(
                        text = "ID ${dev.cameraId} · ${dev.facingLabel} · ${dev.hardwareLevel}",
                        style = MaterialTheme.typography.titleSmall,
                        color = FlowCamColors.TextPrimary
                    )
                    Text(
                        text = "物理镜头: $physicalText\n焦距: $focalText · 光圈: $apertureText · 缩放: ${dev.zoomRangeLabel}\n最大 JPEG: ${dev.maxJpegResolution} · 帧率: ${dev.fpsRangesLabel}\nAF: ${if (dev.supportsAf) "支持" else "不支持"} · AE锁: ${if (dev.supportsAeLock) "支持" else "不支持"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = FlowCamColors.TextSecondary
                    )
                }
            }
        }

        SettingsSectionCard(title = "隐私与重置") {
            Text(
                text = "FlowCam 完全离线运行：所有相机处理、滤镜渲染与相册记录均在设备本地完成，不上传任何用户照片，不包含广告或第三方追踪 SDK。",
                style = MaterialTheme.typography.bodySmall,
                color = FlowCamColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(8.dp))
            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showResetConfirm = true },
                shape = RoundedCornerShape(16.dp),
                darkStyle = false
            ) {
                Text(
                    text = "恢复默认设置",
                    style = MaterialTheme.typography.labelLarge,
                    color = FlowCamColors.ShutterAmber,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 12.dp)
                )
            }
        }

        if (showResetConfirm) {
            AlertDialog(
                onDismissRequest = { showResetConfirm = false },
                title = { Text("恢复默认设置") },
                text = { Text("将重置画幅、显影时长、保存选项及已保存的滤镜调色参数（不会删除已拍摄的照片或照片墙布局）。确认继续吗？") },
                confirmButton = {
                    TextButton(onClick = {
                        showResetConfirm = false
                        viewModel.resetDefaults()
                    }) {
                        Text("确认恢复", color = FlowCamColors.ShutterAmber)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showResetConfirm = false }) {
                        Text("取消")
                    }
                }
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlowCamSpacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = FlowCamColors.ShutterAmber
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = FlowCamColors.TextPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = FlowCamColors.TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = FlowCamColors.ViewfinderChassis,
                checkedTrackColor = FlowCamColors.ShutterAmber
            )
        )
    }
}
