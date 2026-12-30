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

@Composable
internal fun ContactSheet(recent: List<String>, gallery: () -> Unit, expand: () -> Unit) {
    Column(Modifier.fillMaxWidth(.84f).padding(top = 42.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in (listOf("") + recent).chunked(3)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (index in 0..2) {
                    val slot = Modifier.weight(1f).aspectRatio(.88f)
                    when(val uri = row.getOrNull(index)) {
                        null -> Spacer(slot)
                        "" -> Box(slot.clip(OpticalShape(.09f)).border(1.dp,Color.White.copy(.38f),OpticalShape(.09f))
                            .background(Color.White.copy(.05f)).clickable(onClick = expand),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Add,"打开相机",Modifier.size(40.dp).background(Color.White.copy(.15f),CircleShape)
                                .padding(8.dp),Color.White)
                        }
                        else -> FramedPhotoImage(uri,slot.clickable(onClick = gallery))
                    }
                }
            }
        }
        LiquidGlassSurface(Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp)
            .clickable(onClick = gallery),CircleShape,false) {
            Text("查看相册", Modifier.padding(horizontal = 18.dp, vertical = 9.dp),color = Color.White,fontSize = 13.sp)
        }
    }
}
