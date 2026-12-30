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
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.hardware.*
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.viewinterop.AndroidView
import com.flowcam.core.graphics.filmMatrix
import java.util.Locale

@Composable
internal fun BoxScope.Bezel(m: FinderLayout, ui: CaptureUiModel, enabled: Boolean,
    aspect: () -> Unit, guides: () -> Unit, gallery: () -> Unit) {
    val ink = Color.White.copy(.68f)
    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(m.bezel.dp)
        .padding(horizontal = (m.bezel*.55f).dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).fillMaxHeight().clickable(enabled = enabled, onClick = gallery),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Collections, "相册", Modifier.size(15.dp), tint = ink)
        }
        Text(ui.aspectRatio.displayLabel, Modifier.clickable(enabled = enabled, onClick = aspect)
            .padding(horizontal = 4.dp), fontSize = 12.sp, lineHeight = 13.sp, color = ink)
        Box(Modifier.weight(1f).fillMaxHeight().clickable(enabled = enabled, onClick = guides),
            contentAlignment = Alignment.Center) {
            Icon(if (ui.guides >= 2) Icons.Rounded.Straighten else Icons.Rounded.Grid3x3,
                "切换九宫格与水平仪", Modifier.size(16.dp),
                tint = if (ui.guides > 0) FlowCamColors.FocusGold else ink)
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        for (sign in listOf(-1,1)) {
            val corner = Offset(if (sign < 0) size.width*.064f else size.width*.936f, size.height*.934f)
            rotate(sign * -45f, corner) {
                for (line in 0..1) {
                    val mid = corner + Offset(0f,line*4.dp.toPx())
                    val v = Offset((if (line == 0) 5 else 3).dp.toPx(),0f)
                    drawLine(Color.White.copy(.48f), mid-v, mid+v, 1.45.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.FinderContent(
    preview: PreviewView, camera: CameraXController, ui: CaptureUiModel, active: Boolean, busy: Boolean,
    draft: androidx.compose.runtime.State<com.flowcam.core.graphics.model.ColorGradingParams?>
) {
    val locked by camera.locked.collectAsStateWithLifecycle()
    val hw by camera.hardwareProfile.collectAsStateWithLifecycle()
    val exposure by camera.exposureIndex.collectAsStateWithLifecycle()
    val gpuActive by camera.gpuPipelineActive.collectAsStateWithLifecycle()
    var point by remember { mutableStateOf<Offset?>(null) }
    var event by remember { mutableIntStateOf(0) }
    val scale = remember { Animatable(1f) }
    val params = if (gpuActive) ui.gradingParams else draft.value ?: ui.gradingParams
    val fallbackEffect = remember(params, gpuActive) {
        if (gpuActive) null
        else RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(filmMatrix(params)))
    }
    AndroidView(
        factory = {
            (preview.parent as? android.view.ViewGroup)?.removeView(preview)
            preview
        },
        modifier = Modifier.fillMaxSize(),
        update = { it.setRenderEffect(fallbackEffect) }
    )
    LaunchedEffect(event, locked, exposure, active) {
        if (!active) point = null
        if (point != null) {
            scale.snapTo(1.45f)
            scale.animateTo(1f, tween(185))
            if (!locked) { delay(2800); point = null }
        }
    }
    Box(Modifier.fillMaxSize().pointerInput(active) {
        if (active) detectTapGestures(
            onTap = { point = it; event++; camera.focus(preview,it.x,it.y,false) },
            onLongPress = { point = it; event++; camera.focus(preview,it.x,it.y,true) }
        )
    }.pointerInput(active) {
        if (active) awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pinchToken: Int? = null
            try {
                do {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (e.changes.count { it.pressed } >= 2) {
                        val token = pinchToken ?: camera.beginPinch().also { pinchToken = it }
                        val zoom = e.calculateZoom()
                        if (zoom.isFinite() && zoom > 0f && zoom != 1f) camera.pinch(token, zoom)
                    }
                    // 第二指落下后吞掉余下抬指事件，避免误触对焦。
                    if (pinchToken != null) e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            } finally {
                pinchToken?.let(camera::endPinch)
            }
        }
    }) {
        val level = if (ui.guides >= 2 && active) levelAngle() else null
        Canvas(Modifier.fillMaxSize()) {
            if (ui.guides == 1 || ui.guides == 3) for (i in 1..2) {
                val x = size.width * i / 3
                val y = size.height * i / 3
                drawLine(Color.White.copy(.46f),Offset(x,0f), Offset(x,size.height),1.dp.toPx())
                drawLine(Color.White.copy(.46f),Offset(0f,y), Offset(size.width,y),1.dp.toPx())
            }
            if (level != null) {
                val dx = Offset(size.minDimension*.17f,0f)
                drawLine(Color.White.copy(.55f),center-dx*1.4f,center+dx*1.4f,1.dp.toPx())
                rotate(level) {
                    drawLine(if (abs(level)<1.5f) FlowCamColors.FocusGold else Color.White,
                        center-dx,center+dx,2.dp.toPx(), StrokeCap.Round)
                }
            }
            point?.let {
                val r = minOf(23.dp.toPx()*scale.value, size.minDimension*.42f)
                val pos = Offset(it.x.coerceIn(r,size.width-r),it.y.coerceIn(r,size.height-r))
                drawCircle(FlowCamColors.FocusGold, r, pos, style = Stroke(1.4.dp.toPx()))
                drawCircle(FlowCamColors.FocusGold, 2.dp.toPx(), pos)
            }
        }
        if (point != null && hw.exposure.first != hw.exposure.last && !locked) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                .background(Color(0x97000000), CircleShape), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Remove,"降低曝光",Modifier.size(36.dp).clickable { camera.compensate(-1) }.padding(8.dp),Color.White)
                Text(String.format(Locale.US,"%+.1f EV",exposure * hw.evStep), color = Color.White,fontSize = 12.sp)
                Icon(Icons.Rounded.Add,"提高曝光",Modifier.size(36.dp).clickable { camera.compensate(1) }.padding(8.dp),Color.White)
            }
        }
        if (locked) Text("AE / AF 锁定", Modifier.align(Alignment.TopCenter).padding(10.dp)
            .background(Color.Black.copy(.58f),CircleShape).padding(horizontal = 12.dp,vertical = 4.dp),
            color = FlowCamColors.FocusGold,fontSize = 12.sp)
        if (busy) {
            if (ui.countdown > 0) Text(ui.countdown.toString(),Modifier.align(Alignment.Center),color = Color.White,fontSize = 52.sp)
            else {
                val flash = remember { Animatable(.84f) }
                LaunchedEffect(Unit) { flash.animateTo(.1f,tween(155)) }
                Box(Modifier.fillMaxSize().background(Color.White.copy(flash.value)))
            }
        }
    }
}

@Composable
private fun levelAngle(): Float? {
    val context = LocalContext.current
    var angle by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(context) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) angle = null
            }
            override fun onSensorChanged(e: SensorEvent) {
                val x = e.values[0]
                val y = e.values[1]
                angle = if (hypot(x,y) > 2f) Math.toDegrees(atan2(-x,y).toDouble()).toFloat() else null
            }
        }
        if (sensor != null) manager?.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_UI)
        onDispose { manager?.unregisterListener(listener) }
    }
    return angle
}
