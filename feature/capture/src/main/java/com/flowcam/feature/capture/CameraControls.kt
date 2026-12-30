package com.flowcam.feature.capture

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowcam.core.camera.*
import com.flowcam.core.common.*
import com.flowcam.core.designsystem.components.*
import com.flowcam.core.designsystem.theme.*
import kotlinx.coroutines.delay
import kotlin.math.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.*
import com.flowcam.core.graphics.model.ColorGradingParams
import java.util.Locale

@Composable
internal fun CameraControls(
    m: FinderLayout, frameHeight: Float, draft: MutableState<ColorGradingParams?>, ui: CaptureUiModel, vm: CaptureViewModel, camera: CameraXController,
    haptics: Boolean, active: Boolean, ready: Boolean, settings: () -> Unit, shoot: () -> Unit
) {
    val hw by camera.hardwareProfile.collectAsStateWithLifecycle()
    val zoom by camera.ratio.collectAsStateWithLifecycle()
    val gap = m.gap(frameHeight).dp
    val enabled = active && ready
    val onCycleFlash = remember(vm) { vm::cycleFlashMode }
    val onCycleTimer = remember(vm) { vm::cycleTimerSeconds }
    val onResetGrading = remember(vm) { vm::resetGradingToPreset }
    val onToggleLens = remember(camera) { camera::toggleLensFacing }
    val onSelectFilter = remember(vm) { { preset: com.flowcam.core.graphics.model.FilterPreset -> vm.selectFilter(preset) } }
    val onUpdateXY = remember(vm) { { tx: Float, sy: Float -> vm.updateGradingXY(tx, sy) } }
    val onUpdateIntensity = remember(vm) { { v: Float -> vm.updateFilterIntensity(v) } }
    Column(Modifier.width(m.controls.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(gap*2.45f))
        val stops = hw.availableLenses
        Row(Modifier.fillMaxWidth().height(m.lens.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            if (ready) {
                val closest = stops.minByOrNull { abs(zoom-it.zoomRatio) }
                stops.forEach { stop ->
                    val selected = stop == closest
                    val label = if (selected) String.format(Locale.US,"%.1f×",zoom) else stop.label
                    LiquidGlassSurface(Modifier.width(42.dp).fillMaxHeight()
                        .clip(CircleShape).clickable(enabled = enabled) { camera.requestZoomRatio(stop.zoomRatio) }
                        .semantics { contentDescription = "缩放 $label" }
                        .then(if (selected) Modifier.background(Color.White) else Modifier),
                        CircleShape,false) {
                        Text(label,Modifier.align(Alignment.Center), maxLines = 1,
                            color = if (selected) Color.Black else Color.White,fontWeight = FontWeight.Medium,fontSize = 14.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(gap*1.48f))
        Row(Modifier.fillMaxWidth().height(m.shutter.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            @Composable fun control(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String,
                available: Boolean, highlight: Boolean = false, click: () -> Unit) {
                Box(Modifier.size(max(48f,m.button).dp),contentAlignment = Alignment.Center) {
                    LiquidGlassCircleButton(icon,description,click,size = m.button.dp,active = highlight,
                        enabled = available, hapticEnabled = haptics)
                }
            }
            control(when (if (hw.hasFlashUnit) ui.flashMode else FlashMode.OFF) {
                FlashMode.ON -> Icons.Rounded.FlashOn
                FlashMode.AUTO -> Icons.Rounded.FlashAuto
                FlashMode.OFF -> Icons.Rounded.FlashOff
            }, "闪光灯 " + ui.flashMode.label, enabled && hw.hasFlashUnit, ui.flashMode == FlashMode.ON, onCycleFlash)
            control(Icons.Rounded.Settings,"设置",active, click = settings)
            AmberShutterButton(shoot, Modifier.size(m.shutter.dp), enabled, haptics)
            Box {
                control(Icons.Rounded.Timer,"定时 ${ui.timerSeconds} 秒",active, ui.timerSeconds > 0,onCycleTimer)
                if (ui.timerSeconds > 0) Text("${ui.timerSeconds}s",Modifier.align(Alignment.TopEnd)
                    .background(Color(0xFF382816),CircleShape).padding(horizontal = 3.dp),fontSize = 10.sp,color = FlowCamColors.FocusGold)
            }
            control(Icons.Rounded.Cameraswitch,"切换前后镜头",enabled && hw.canFlip, click = onToggleLens)
        }
        Spacer(Modifier.height(gap*.96f))
        val p = ui.gradingParams
        val presets = vm.filterPresets
        val selected = presets.indexOf(ui.selectedFilter).coerceAtLeast(0)
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (selected-2).coerceIn(0, presets.size-5))
        LaunchedEffect(selected) { list.scrollToItem((selected-2).coerceIn(0, presets.size-5)) }
        val textSize = (m.controls*.035f).coerceIn(10f,14f).sp
        Row(Modifier.fillMaxWidth().height(m.summary.dp),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LiquidGlassSurface(Modifier.weight(1f).fillMaxHeight().clickable(active) { onResetGrading() },
                CircleShape,false) {
                Row(Modifier.fillMaxSize().padding(horizontal = 7.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    for ((label,v) in listOf("色温" to p.temperature,"饱和度" to p.saturation,"强度" to p.intensity)) {
                        Text("$label ${(v*100).roundToInt()}",fontSize = textSize,color = Color.White,maxLines = 1)
                    }
                    Icon(Icons.Rounded.RestartAlt,"恢复预设",Modifier.size(19.dp),tint = Color.White)
                }
            }
            LiquidGlassSurface(Modifier.width((m.controls*.252f).dp).fillMaxHeight()
                .clickable(active) { onSelectFilter(presets[(selected+1)%presets.size]) },CircleShape,false) {
                Row(Modifier.align(Alignment.Center),verticalAlignment = Alignment.CenterVertically) {
                    val name = ui.selectedFilter.displayNameZh
                    if (name.length < 4) {
                        Icon(Icons.Rounded.FilterVintage,"下一个滤镜",Modifier.size(14.dp),Color.White)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(name,color = Color.White,fontSize = textSize,maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(gap*.94f))
        LazyRow(Modifier.fillMaxWidth().height((m.filter+10).dp),state = list) {
            itemsIndexed(presets,key = { _,item -> item.id }) { i, preset ->
                val on = i == selected
                Box(Modifier.width((m.controls/5).dp).fillMaxHeight().selectableFilter(on,active) {
                    onSelectFilter(preset)
                },contentAlignment = Alignment.Center) {
                    Box(Modifier.size((m.filter+10).dp).then(if (on) Modifier.border(2.dp,Color.White,CircleShape)
                        else Modifier),contentAlignment = Alignment.Center) {
                        Box(Modifier.size(m.filter.dp).background(filmTones[i], CircleShape),
                            contentAlignment = Alignment.Center) {
                            Text(if (preset.displayNameZh.length == 4) preset.displayNameZh.chunked(2).joinToString("\n")
                                else preset.displayNameZh, maxLines = 2, color = Color.White, fontSize = textSize,
                                lineHeight = textSize,fontWeight = FontWeight.SemiBold,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.width((m.filter*.88f).dp),
                                style = androidx.compose.ui.text.TextStyle(shadow = Shadow(Color.Black.copy(.42f),Offset(0f,1f),5f)))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(gap*.97f))
        GradingPad(
            p = p, draft = draft, onBegin = vm::beginGrading,
            onUpdateXY = onUpdateXY,
            onUpdateIntensity = onUpdateIntensity,
            onReset = onResetGrading,
            haptics = haptics,
            active = active,
            modifier = Modifier.fillMaxWidth().height(m.pad(frameHeight).dp)
        )
        Box(Modifier.height(18.dp),contentAlignment = Alignment.Center) {
            Box(Modifier.size(19.dp,2.dp).background(Color.White.copy(.52f),CircleShape))
        }
    }
}

private fun Modifier.selectableFilter(on: Boolean, enabled: Boolean, action: () -> Unit) =
    semantics { selected = on }.clip(CircleShape).clickable(enabled = enabled,onClick = action)

@Composable
private fun GradingPad(
    p: ColorGradingParams, draft: MutableState<ColorGradingParams?>, onBegin: () -> Unit,
    onUpdateXY: (Float, Float) -> Unit,
    onUpdateIntensity: (Float) -> Unit,
    onReset: () -> Unit,
    haptics: Boolean,
    active: Boolean,
    modifier: Modifier
) {
    val feedback = LocalHapticFeedback.current
    val current by rememberUpdatedState(p)
    val latestTemp by rememberUpdatedState(draft.value?.temperature ?: p.temperature)
    val latestSat by rememberUpdatedState(draft.value?.saturation ?: p.saturation)
    DisposableEffect(active, haptics) { onDispose { draft.value = null } }
    fun Modifier.padInput(vertical: Boolean) = pointerInput(active, haptics) {
        if (!active) return@pointerInput
        var centered = false
        fun update(pos: Offset) {
            val radius = 8.dp.toPx()
            val nx = ((pos.x-radius)/(size.width-2*radius).coerceAtLeast(1f)).coerceIn(0f,1f)*2-1
            val ny = 1-((pos.y-radius)/(size.height-2*radius).coerceAtLeast(1f)).coerceIn(0f,1f)*2
            if (vertical) draft.value = current.copy(intensity = (ny+1)/2) else {
                val center = abs(nx)<.055f && abs(ny)<.08f
                if (haptics && center && !centered) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                centered = center
                draft.value = current.copy(temperature = if (center) 0f else nx, saturation = if (center) 0f else ny)
            }
        }
        detectDragGestures(
            onDragStart = { centered = false; onBegin(); update(it) },
            onDragEnd = {
                draft.value?.let {
                    if (vertical) onUpdateIntensity(it.intensity) else onUpdateXY(it.temperature, it.saturation)
                }
                draft.value = null
            },
            onDragCancel = { draft.value = null }
        ) { c, _ -> c.consume(); update(c.position) }
    }.pointerInput(active) {
        if (active) detectTapGestures(onDoubleTap = { onReset() }, onTap = {
            val radius = 8.dp.toPx()
            val y = 1-((it.y-radius)/(size.height-2*radius)).coerceIn(0f,1f)
            if (vertical) onUpdateIntensity(y) else onUpdateXY(
                ((it.x-radius)/(size.width-2*radius)).coerceIn(0f,1f)*2-1, y*2-1)
        })
    }
    LiquidGlassSurface(modifier, OpticalShape(.205f)) {
        Row(Modifier.fillMaxSize().padding(12.dp),verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(32.dp).fillMaxHeight().clip(CircleShape)
                .background(Color.Black.copy(.22f)).border(.6.dp,Color.White.copy(.26f),CircleShape)
                .semantics { contentDescription = "滤镜强度" }.padInput(true),contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(draft.value?.intensity ?: p.intensity).background(Brush.verticalGradient(listOf(
                    Color(0xC4E0DAC5),Color(0x60404143)))))
            }
            Spacer(Modifier.width(13.dp))
            // 使用 drawWithCache 预计算并缓存二维点阵坐标数组，消除每帧 250+ 次 Offset 分配
            Spacer(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .semantics { contentDescription = "色温与饱和度" }
                    .padInput(false)
                    .drawWithCache {
                        val r = 8.dp.toPx()
                        val w = (size.width - r * 2f).coerceAtLeast(1f)
                        val h = (size.height - r * 2f).coerceAtLeast(1f)
                        val columns = 24
                        val rows = (h * columns / w).roundToInt().coerceIn(5, 14)
                        val count = (columns + 1) * (rows + 1)
                        val dotXs = FloatArray(count)
                        val dotYs = FloatArray(count)
                        var idx = 0
                        for (i in 0..columns) {
                            val dx = r + i * w / columns
                            for (j in 0..rows) {
                                dotXs[idx] = dx
                                dotYs[idx] = r + j * h / rows
                                idx++
                            }
                        }
                        val colStep = w / columns
                        val distScale = w * 0.31f
                        val baseDotR = 0.7.dp.toPx()
                        val boostDotR = 1.6.dp.toPx()
                        val centerRingR = 3.3.dp.toPx()
                        val centerStroke = Stroke(1.25.dp.toPx())
                        val shadowDy = 1.dp.toPx()
                        onDrawBehind {
                            val x = r + (latestTemp + 1f) * w * 0.5f
                            val y = r + (1f - latestSat) * h * 0.5f
                            for (k in 0 until count) {
                                val dx = dotXs[k]
                                val dy = dotYs[k]
                                val adx = abs(dx - x)
                                val ady = abs(dy - y)
                                val cross = min(adx, ady)
                                val distance = hypot(adx, ady)
                                val light = exp(-cross / colStep * 2f) * exp(-distance / distScale)
                                drawCircle(
                                    Color.White.copy(alpha = 0.16f + 0.84f * light),
                                    baseDotR + boostDotR * light,
                                    Offset(dx, dy)
                                )
                            }
                            drawCircle(Color.White.copy(0.48f), centerRingR, style = centerStroke)
                            drawCircle(Color.Black.copy(0.2f), r, Offset(x, y + shadowDy))
                            drawCircle(Color.White, r * 0.92f, Offset(x, y))
                        }
                    }
            )
        }
    }
}
