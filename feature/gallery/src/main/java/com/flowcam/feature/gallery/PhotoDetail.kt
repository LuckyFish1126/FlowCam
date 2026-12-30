package com.flowcam.feature.gallery

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowcam.core.database.PrivatePrints
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.displayRatio
import com.flowcam.core.designsystem.components.PolaroidBackContent
import com.flowcam.core.designsystem.components.PolaroidBackSurface
import com.flowcam.core.designsystem.components.PrintBackdrop
import com.flowcam.core.designsystem.components.ZoomablePrint
import com.flowcam.core.designsystem.theme.FlowCamColors
import com.flowcam.feature.filter.FilterCatalogRepository
import com.flowcam.feature.instantfilm.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun PhotoRecordEntity.filterName() = when (filterId.lowercase()) {
    "original" -> "原色"
    "wall" -> "照片墙"
    else -> FilterCatalogRepository.presets.find { it.id.equals(filterId, true) }?.displayNameZh ?: "自定义"
}

internal fun PhotoRecordEntity.formatLabel() = aspectRatio.takeIf { ':' in it } ?: "自由画幅"

internal fun PhotoRecordEntity.session(): InstantFilmSession {
    val info = runCatching { JSONObject(gradingParamsJson) }.getOrNull()
    return InstantFilmSession(
        id, mediaStoreUri, aspectRatio, displayRatio, filterName(), filmStyleId,
        InstantFilmMetadata(
            info?.optString("dateText").orEmpty(),
            captionText,
            weatherLabel,
            locationLabel,
            backNote,
            useMonospaceFont = info?.optBoolean("mono") == true
        )
    )
}

private fun share(context: Context, vm: GalleryViewModel, record: PhotoRecordEntity) {
    runCatching {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, vm.resolveShareUri(record))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "分享照片"))
    }.onFailure { vm.postNotice("无法打开分享面板") }
}

@Composable
internal fun PhotoActions(
    record: PhotoRecordEntity,
    vm: GalleryViewModel,
    close: () -> Unit,
    delete: (PhotoRecordEntity) -> Unit,
    exitDetail: () -> Unit
) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    AlertDialog(onDismissRequest = close, title = { Text("照片操作") }, text = {
        Column {
            TextButton({ close(); vm.toggleFavorite(record) }) {
                Text(if (record.isFavorite) "取消收藏" else "加入收藏")
            }
            TextButton({ close(); share(context, vm, record) }) { Text("分享") }
            TextButton({ close(); vm.exportPng(context, record) }, enabled = !busy) { Text("导出正面 PNG") }
            TextButton({ close(); vm.exportBackPng(context, record) }, enabled = !busy) { Text("导出背面 PNG") }
            TextButton({ close(); exitDetail(); vm.putOnWall(record) }) { Text("设为墙面") }
            TextButton({ close(); delete(record) }, enabled = !busy) { Text("删除") }
        }
    }, confirmButton = { TextButton(close) { Text("取消") } })
}

@Composable
internal fun PhotoDetail(
    photos: List<PhotoRecordEntity>,
    id: String,
    vm: GalleryViewModel,
    close: () -> Unit,
    menu: (PhotoRecordEntity) -> Unit,
    delete: (PhotoRecordEntity) -> Unit
) {
    if (photos.isEmpty()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val pager = rememberPagerState(initialPage = photos.indexOfFirst { it.id == id }.coerceAtLeast(0)) { photos.size }
    LaunchedEffect(photos.size) {
        if (photos.isNotEmpty() && pager.currentPage >= photos.size) {
            pager.scrollToPage(photos.lastIndex)
        }
    }
    val safePage = pager.currentPage.coerceIn(0, photos.lastIndex)
    val photo = photos[safePage]
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    var zoomed by remember(photo.id) { mutableStateOf(false) }
    var back by remember(photo.id) { mutableStateOf(false) }
    var editingBack by remember(photo.id) { mutableStateOf(false) }
    var edit by remember(photo) { mutableStateOf(photo.session()) }
    val editable by key(photo.privateSourcePath) {
        produceState(false) {
            value = withContext(Dispatchers.IO) { PrivatePrints.file(context, photo.privateSourcePath) != null }
        }
    }
    LaunchedEffect(back) {
        if (back) zoomed = false else editingBack = false
    }
    BackHandler(back) {
        if (!busy) {
            if (editingBack) editingBack = false else back = false
        }
    }
    val activeStyle = InstantFilmCatalog.findById(if (editingBack) edit.styleId else photo.filmStyleId)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        key(photo) { PrintBackdrop(photo.mediaStoreUri) }
        Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(
                    onClick = {
                        when {
                            editingBack -> editingBack = false
                            back -> back = false
                            else -> close()
                        }
                    },
                    enabled = !busy
                ) {
                    Text(
                        when {
                            editingBack -> "取消编辑"
                            back -> "看正面"
                            else -> "关闭"
                        },
                        color = Color.White
                    )
                }
                val date = Instant.ofEpochMilli(photo.createdAtEpochMs).atZone(ZoneId.systemDefault()).toLocalDate()
                Text("$date   ${safePage + 1} / ${photos.size}", color = Color.White, fontSize = 13.sp)
                when {
                    editingBack -> {
                        TextButton(
                            onClick = {
                                vm.redraw(context, photo, edit) {
                                    editingBack = false
                                    back = false
                                }
                            },
                            enabled = editable && !busy
                        ) {
                            Text("保存", color = if (editable) FlowCamColors.ShutterAmber else Color.Gray)
                        }
                    }
                    back -> {
                        TextButton(
                            onClick = { editingBack = true },
                            enabled = editable && !busy
                        ) {
                            Text("编辑", color = if (editable) FlowCamColors.ShutterAmber else Color.Gray)
                        }
                    }
                    else -> TextButton({ menu(photo) }, enabled = !busy) { Text("更多", color = Color.White) }
                }
            }

            if (back) {
                if (editingBack && editable) {
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            InstantFilmCatalog.styles.forEach { style ->
                                FilterChip(
                                    selected = edit.styleId == style.id,
                                    onClick = { edit = edit.copy(styleId = style.id) },
                                    label = { Text(style.displayName) }
                                )
                            }
                        }
                        PolaroidBackEditorCard(activeStyle, edit, 4.dp, { edit = it })
                    }
                } else {
                    // 纯净背面查看态：四项全空时仅呈现相纸质感零文字，部分有内容居中自然排版
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        PolaroidBackSurface(
                            content = PolaroidBackContent(
                                caption = photo.captionText,
                                location = photo.locationLabel,
                                weather = photo.weatherLabel,
                                backNote = photo.backNote
                            ),
                            paperColorHex = activeStyle.paperColorHex,
                            inkColorHex = activeStyle.inkColorHex,
                            cornerRadiusDp = activeStyle.cornerRadiusDp,
                            textureAlpha = activeStyle.textureAlpha,
                            isDarkPaper = activeStyle.isDarkPaper,
                            styleSeed = activeStyle.id.hashCode(),
                            useMonospaceFont = edit.metadata.useMonospaceFont,
                            elevationDp = 10.dp,
                            modifier = Modifier
                                .fillMaxWidth(0.86f)
                                .aspectRatio(photo.displayRatio.coerceIn(0.45f, 1.8f))
                        )
                    }
                    if (!editable) {
                        Text("无私有底片，仅可查看背面，无法编辑", color = Color.LightGray, fontSize = 12.sp)
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton({ editingBack = true }, enabled = editable && !busy) {
                            Text("编辑背面", color = if (editable) FlowCamColors.ShutterAmber else Color.Gray)
                        }
                        TextButton({ vm.exportBackPng(context, photo) }, enabled = !busy) {
                            Text("导出背面 PNG", color = Color.White)
                        }
                        TextButton({ back = false }, enabled = !busy) {
                            Text("看正面", color = Color.White)
                        }
                    }
                }
            } else {
                HorizontalPager(
                    pager,
                    Modifier.weight(1f).fillMaxWidth(),
                    userScrollEnabled = !zoomed && !busy,
                    key = { photos.getOrNull(it)?.id ?: it }
                ) { index ->
                    val item = photos.getOrNull(index) ?: return@HorizontalPager
                    key(item) {
                        ZoomablePrint(
                            item.mediaStoreUri,
                            item.displayRatio,
                            Modifier.fillMaxSize().padding(12.dp),
                            { zoomed = it },
                            { if (!busy) menu(item) }
                        )
                    }
                }
                val style = InstantFilmCatalog.styles.find { it.id == photo.filmStyleId }?.displayName
                val info = listOfNotNull(
                    photo.captionText,
                    photo.locationLabel,
                    photo.weatherLabel,
                    photo.filterName(),
                    photo.formatLabel(),
                    style
                ).filter { it.isNotBlank() }
                Text(
                    info.joinToString(" · "),
                    Modifier.padding(horizontal = 12.dp),
                    color = Color.White,
                    maxLines = 2,
                    fontSize = 13.sp
                )
                if (!editable) Text("无私有底片，仅可查看背面，无法编辑", color = Color.LightGray, fontSize = 12.sp)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { vm.toggleFavorite(photo) }, enabled = !busy) {
                        Icon(
                            imageVector = if (photo.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (photo.isFavorite) "取消收藏" else "收藏",
                            tint = if (photo.isFavorite) FlowCamColors.ShutterAmber else Color.White
                        )
                    }
                    TextButton({ back = true }, enabled = !busy) {
                        Text("背面", color = Color.White)
                    }
                    if (editable) {
                        TextButton({ back = true; editingBack = true }, enabled = !busy) {
                            Text("翻面编辑", color = FlowCamColors.ShutterAmber)
                        }
                    }
                    TextButton({ share(context, vm, photo) }, enabled = !busy) { Text("分享", color = Color.White) }
                    TextButton({ vm.exportPng(context, photo) }, enabled = !busy) { Text("导出 PNG", color = Color.White) }
                    TextButton({ delete(photo) }, enabled = !busy) { Text("删除", color = Color.White) }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
