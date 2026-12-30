package com.flowcam.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun CameraGuide(animate: Boolean, done: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val motion = remember { Animatable(0f) }
    LaunchedEffect(step, animate) {
        motion.snapTo(0f)
        if (animate) motion.animateTo(1f, tween(950)) else motion.snapTo(1f)
    }
    val titles = listOf("展开取景器", "按下快门", "翻面编辑")
    val hints = listOf("轻点胶囊，或从胶囊下沿向下拉。上滑可收起，屏幕顶缘留给通知栏。",
        "相纸从胶囊下方滑出，默认显影 3 秒。高清保存完成后即可分享。",
        "轻点翻面按钮写下备注。设置中可定制拍摄时间与文字签名。")
    AlertDialog(onDismissRequest = done, title = { Text("${step + 1} / 3   ${titles[step]}") },
        text = {
            Column {
                Canvas(Modifier.fillMaxWidth().height(136.dp)) {
                    val p = motion.value
                    val x = center.x
                    val u = size.height / 140
                    val w = when (step) {
                        0 -> 68 + p * 48
                        1 -> 94f
                        else -> 92 * kotlin.math.abs(1 - 2 * p)
                    } * u
                    val h = (if (step == 0) 20 + 94 * p else 112f) * u
                    drawRoundRect(Color(0xff131519), Offset(x - w/2, 4*u), Size(w,h), CornerRadius(12*u))
                    if (step == 1) drawRoundRect(Color(0xfff4ecd6), Offset(x-42*u, 14*u),
                        Size(84*u, p*108*u), CornerRadius(3*u))
                    if (step == 2 && p > .5f) drawLine(Color(0xfff5a623),
                        Offset(x-w/3, 85*u), Offset(x+w/3, 73*u), 3*u)
                }
                Text(hints[step])
            }
        },
        confirmButton = { TextButton(onClick = { if (step < 2) step++ else done() }) {
            Text(if (step < 2) "下一步" else "开始拍摄")
        } },
        dismissButton = { TextButton(onClick = done) { Text("跳过") } })
}
