package com.flowcam.feature.gallery

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.displayRatio
import com.flowcam.core.designsystem.components.FramedPhotoImage
import com.flowcam.core.designsystem.components.LiquidGlassCircleButton
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.components.ambientField
import com.flowcam.core.designsystem.theme.FlowCamColors
import com.flowcam.feature.coverflow.CoverFlowPhotoItem
import com.flowcam.feature.coverflow.CoverFlowScreen
import com.flowcam.feature.instantfilm.InstantFilmCatalog
import com.flowcam.feature.photowall.PhotoWallScreen
import com.flowcam.feature.photowall.PhotoWallTheme
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

private fun shareMultiple(context: Context, uris: List<Uri>, onFail: (String) -> Unit) {
    if (uris.isEmpty()) return
    runCatching {
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val arrayList = ArrayList(uris)
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayList)
                val clip = ClipData.newUri(context.contentResolver, "FlowCam Photos", arrayList.first())
                for (i in 1 until arrayList.size) {
                    clip.addItem(ClipData.Item(arrayList[i]))
                }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.startActivity(Intent.createChooser(intent, "分享 ${uris.size} 张拍立得照片"))
    }.onFailure {
        onFail("无法打开系统分享面板")
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun GalleryScreen(
    viewModel: GalleryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val photos by viewModel.photos.collectAsStateWithLifecycle()
    val favoritePhotos by viewModel.favoritePhotos.collectAsStateWithLifecycle()
    val photosLoaded by viewModel.photosLoaded.collectAsStateWithLifecycle()
    val favoritesLoaded by viewModel.favoritesLoaded.collectAsStateWithLifecycle()
    val mode by viewModel.selectedMode.collectAsStateWithLifecycle()
    val selectionMode by viewModel.selectionMode.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val lastRemoved by viewModel.lastRemovedRecord.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.reconcileWithMediaStore(context)
    }

    val visiblePhotos = if (mode == GalleryViewMode.FAVORITES) favoritePhotos else photos
    val supportsMultiSelect = mode == GalleryViewMode.GRID ||
        mode == GalleryViewMode.FAVORITES ||
        mode == GalleryViewMode.TIMELINE

    // 若可见列表缩减，清理已不存在的选中 ID
    LaunchedEffect(visiblePhotos, selectionMode) {
        if (selectionMode) {
            val validIds = visiblePhotos.map { it.id }.toSet()
            val stale = selectedIds - validIds
            if (stale.isNotEmpty()) {
                stale.forEach { viewModel.toggleSelection(it) }
            }
        }
    }

    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    val onPhotoClick: (String) -> Unit = remember(viewModel) {
        { id: String ->
            if (viewModel.selectionMode.value) viewModel.toggleSelection(id) else detailId = id
        }
    }
    val onPhotoLongClick: (String) -> Unit = remember(viewModel) {
        { id: String -> viewModel.enterSelection(id) }
    }
    var menuRecord by remember { mutableStateOf<PhotoRecordEntity?>(null) }
    var deleteDialogTarget by remember { mutableStateOf<PhotoRecordEntity?>(null) }
    var showBatchRestyleDialog by remember { mutableStateOf(false) }
    var showBatchMetadataDialog by remember { mutableStateOf(false) }
    var showBatchDeleteDialog by remember { mutableStateOf(false) }

    // 横屏全屏沉浸式 3D Cover Flow 独立占满全屏（不做多选）
    if (mode == GalleryViewMode.COVER_FLOW) {
        val coverItems = remember(photos) {
            photos.map { rec ->
                val style = InstantFilmCatalog.findById(rec.filmStyleId)
                val useMono = runCatching { JSONObject(rec.gradingParamsJson).optBoolean("mono") }.getOrDefault(false)
                CoverFlowPhotoItem(
                    id = rec.id,
                    mediaStoreUri = rec.mediaStoreUri,
                    dateLabel = Instant.ofEpochMilli(rec.createdAtEpochMs)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                        .toString(),
                    aspectRatio = rec.formatLabel(),
                    filterId = rec.filterName(),
                    ratio = rec.displayRatio,
                    captionText = rec.captionText,
                    locationLabel = rec.locationLabel,
                    weatherLabel = rec.weatherLabel,
                    backNote = rec.backNote,
                    filmStyleId = style.id,
                    paperColorHex = style.paperColorHex,
                    inkColorHex = style.inkColorHex,
                    cornerRadiusDp = style.cornerRadiusDp,
                    textureAlpha = style.textureAlpha,
                    isDarkPaper = style.isDarkPaper,
                    useMonospaceFont = useMono
                )
            }
        }
        BackHandler { viewModel.selectMode(GalleryViewMode.GRID) }
        CoverFlowScreen(
            photos = coverItems,
            onExit = { viewModel.selectMode(GalleryViewMode.GRID) },
            modifier = modifier
        )
        return
    }

    BackHandler(detailId != null) { detailId = null }
    BackHandler(detailId == null && selectionMode) { viewModel.exitSelection() }

    val selectedRecords = remember(visiblePhotos, selectedIds) {
        visiblePhotos.filter { it.id in selectedIds }
    }
    val allSelected = visiblePhotos.isNotEmpty() && selectedRecords.size == visiblePhotos.size

    Box(modifier.fillMaxSize().ambientField().safeDrawingPadding()) {
        Column(
            Modifier.fillMaxSize().padding(top = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 顶栏：多选态显示选择模式栏（退出、已选数量、全选），常规态显示返回与多选入口
            if (selectionMode && supportsMultiSelect) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        LiquidGlassCircleButton(Icons.Rounded.Close, "退出多选", viewModel::exitSelection, size = 40.dp)
                        Column {
                            Text(
                                text = "已选 ${selectedRecords.size} 张",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "长按或点按照片勾选 · 共 ${visiblePhotos.size} 张",
                                color = Color.White.copy(0.68f),
                                fontSize = 11.sp
                            )
                        }
                    }
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        color = FlowCamColors.ShutterAmber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(0.12f))
                            .clickable { viewModel.selectAll(visiblePhotos.map { it.id }) }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LiquidGlassCircleButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回相机", onBack)
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text("拍立得相册", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (mode == GalleryViewMode.FAVORITES) {
                                    "收藏 ${favoritePhotos.size} 张 · 共 ${photos.size} 张"
                                } else {
                                    "共 ${photos.size} 张 · 本地相册"
                                },
                                color = Color.White.copy(0.68f),
                                fontSize = 11.sp
                            )
                        }
                    }
                    if (supportsMultiSelect && visiblePhotos.isNotEmpty()) {
                        Text(
                            text = "多选",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(0.14f))
                                .clickable { viewModel.enterSelection() }
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            // 批量后台任务进度与结果汇总条（退页再回仍实时同步）
            GalleryBatchProgress(viewModel)

            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                items(GalleryViewMode.entries) { item ->
                    val selected = item == mode
                    val label = if (item == GalleryViewMode.FAVORITES && favoritePhotos.isNotEmpty()) {
                        "${item.label} ${favoritePhotos.size}"
                    } else {
                        item.label
                    }
                    Text(
                        text = label,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) FlowCamColors.ShutterAmber else Color.White.copy(.12f))
                            .clickable { viewModel.selectMode(item) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) Color.Black else Color.White
                    )
                }
            }

            when (mode) {
                GalleryViewMode.SCATTER_WALL -> GalleryWall(viewModel, photos, PhotoWallTheme.DESK_SCATTER)
                GalleryViewMode.CORKBOARD -> GalleryWall(viewModel, photos, PhotoWallTheme.CORKBOARD)

                GalleryViewMode.CALENDAR -> {
                    PhotographyCalendarView(
                        photos = photos,
                        onSelectPhoto = { detailId = it.id },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                GalleryViewMode.GRID, GalleryViewMode.FAVORITES, GalleryViewMode.TIMELINE -> {
                    val isListLoaded = if (mode == GalleryViewMode.FAVORITES) favoritesLoaded else photosLoaded
                    if (!isListLoaded && visiblePhotos.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                color = FlowCamColors.ShutterAmber,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    } else if (visiblePhotos.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(
                                text = if (mode == GalleryViewMode.FAVORITES) "还没有收藏的拍立得相纸" else "拍下第一张拍立得相纸吧",
                                color = Color.White.copy(0.8f),
                                fontSize = 14.sp
                            )
                        }
                    } else {
                        val timeline = if (mode == GalleryViewMode.TIMELINE) {
                            remember(visiblePhotos) { groupGalleryByDate(visiblePhotos) }
                        } else null
                        LazyVerticalStaggeredGrid(
                            columns = StaggeredGridCells.Adaptive(96.dp),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = if (selectionMode) 90.dp else 16.dp
                            ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalItemSpacing = 13.dp,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            if (timeline != null) {
                                timeline.forEach { (date, group) ->
                                    item(key = "date-$date", span = StaggeredGridItemSpan.FullLine) {
                                        val groupIds = remember(group) { group.map { it.id } }
                                        val allDaySelected = groupIds.all { it in selectedIds }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 6.dp, bottom = 2.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "$date · ${group.size} 张",
                                                color = FlowCamColors.FocusGold,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Text(
                                                text = if (allDaySelected) "取消当天" else "选当天",
                                                color = if (allDaySelected) Color.Black else FlowCamColors.ShutterAmber,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (allDaySelected) FlowCamColors.ShutterAmber
                                                        else Color.White.copy(0.12f)
                                                    )
                                                    .clickable { viewModel.toggleDateSelection(groupIds) }
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                    items(group, key = { it.id }) { photo ->
                                        SelectableGalleryTile(
                                            photo = photo,
                                            selectionMode = selectionMode,
                                            selected = photo.id in selectedIds,
                                            onClick = onPhotoClick,
                                            onLongClick = onPhotoLongClick
                                        )
                                    }
                                }
                            } else {
                                items(visiblePhotos, key = { it.id }) { photo ->
                                    SelectableGalleryTile(
                                        photo = photo,
                                        selectionMode = selectionMode,
                                        selected = photo.id in selectedIds,
                                        onClick = onPhotoClick,
                                        onLongClick = onPhotoLongClick
                                    )
                                }
                            }
                        }
                    }
                }

                GalleryViewMode.COVER_FLOW -> Unit
            }
        }

        // 底部批量操作栏（仅在网格/收藏/时间轴多选模式下显示）
        if (selectionMode && supportsMultiSelect) {
            val batch = viewModel.batchState.collectAsStateWithLifecycle()
            val batchRunning by remember(batch) { derivedStateOf { batch.value.running } }
            val hasSelection = selectedRecords.isNotEmpty()
            val allFavorites = hasSelection && selectedRecords.all { it.isFavorite }
            LiquidGlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(22.dp),
                darkStyle = true
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BatchActionPill("换相纸", hasSelection && !batchRunning, highlight = true) {
                        showBatchRestyleDialog = true
                    }
                    BatchActionPill("改配文/背面", hasSelection && !batchRunning) {
                        showBatchMetadataDialog = true
                    }
                    BatchActionPill(if (allFavorites) "取消收藏" else "收藏", hasSelection) {
                        viewModel.setBatchFavorite(selectedRecords, !allFavorites)
                    }
                    BatchActionPill("分享", hasSelection) {
                        val uris = viewModel.resolveShareUris(selectedRecords)
                        shareMultiple(context, uris, viewModel::postNotice)
                    }
                    BatchActionPill("导PNG", hasSelection && !batchRunning) {
                        viewModel.startBatchExportPng(context, selectedRecords.map { it.id })
                    }
                    BatchActionPill("设墙面", hasSelection) {
                        viewModel.putBatchOnWall(selectedRecords)
                    }
                    BatchActionPill("删除", hasSelection && !batchRunning, danger = true) {
                        showBatchDeleteDialog = true
                    }
                }
            }
        }

        detailId?.let { selectedId ->
            PhotoDetail(
                photos,
                selectedId,
                viewModel,
                { detailId = null },
                { menuRecord = it },
                { deleteDialogTarget = it }
            )
        }
        menuRecord?.let { record ->
            PhotoActions(
                record,
                viewModel,
                { menuRecord = null },
                { deleteDialogTarget = record },
                { detailId = null }
            )
        }

        // 单张删除确认弹窗
        deleteDialogTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { deleteDialogTarget = null },
                title = { Text("删除拍立得照片") },
                text = { Text("仅移出应用会保留系统相册文件，撤销期结束后清除私有底片。永久删除会同时删除这张照片关联的原图、滤镜图、相纸成品和私有底片，无法撤销。") },
                confirmButton = {
                    TextButton(onClick = {
                        deleteDialogTarget = null
                        detailId = null
                        viewModel.removeFromAppOnly(context, target)
                    }) {
                        Text("仅移出应用", color = FlowCamColors.ShutterAmber)
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            deleteDialogTarget = null
                            detailId = null
                            viewModel.deleteWithSystemOriginal(context, target)
                        }) {
                            Text("永久删除", color = FlowCamColors.StatusError)
                        }
                        TextButton(onClick = { deleteDialogTarget = null }) {
                            Text("取消")
                        }
                    }
                }
            )
        }

        // 批量换相纸弹窗
        if (showBatchRestyleDialog && selectedRecords.isNotEmpty()) {
            BatchRestyleDialog(
                selectedCount = selectedRecords.size,
                onDismiss = { showBatchRestyleDialog = false },
                onConfirm = { styleId ->
                    showBatchRestyleDialog = false
                    viewModel.startBatchRestyle(context, selectedRecords.map { it.id }, styleId)
                }
            )
        }

        // 批量改配文/地点/天气/备注弹窗
        if (showBatchMetadataDialog && selectedRecords.isNotEmpty()) {
            BatchMetadataEditDialog(
                selectedCount = selectedRecords.size,
                onDismiss = { showBatchMetadataDialog = false },
                onConfirm = { patch ->
                    showBatchMetadataDialog = false
                    viewModel.startBatchMetadataEdit(context, selectedRecords.map { it.id }, patch)
                }
            )
        }

        // 批量删除二选一弹窗
        if (showBatchDeleteDialog && selectedRecords.isNotEmpty()) {
            BatchDeleteDialog(
                selectedCount = selectedRecords.size,
                onDismiss = { showBatchDeleteDialog = false },
                onRemoveAppOnly = {
                    showBatchDeleteDialog = false
                    viewModel.removeBatchFromAppOnly(context, selectedRecords)
                },
                onDeleteSystemOriginals = {
                    showBatchDeleteDialog = false
                    viewModel.startBatchDeleteSystem(context, selectedRecords.map { it.id })
                }
            )
        }

        // 底部提示与撤销条
        notice?.let { msg ->
            LaunchedEffect(msg, lastRemoved) {
                delay(3600)
                viewModel.clearNotice()
            }
            LiquidGlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (selectionMode) 76.dp else 16.dp, start = 16.dp, end = 16.dp),
                shape = CircleShape
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(msg, color = Color.White, fontSize = 12.sp)
                    if (lastRemoved != null) {
                        Text(
                            text = "撤销",
                            color = FlowCamColors.ShutterAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { viewModel.undoRemoveFromApp() }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SelectableGalleryTile(
    photo: PhotoRecordEntity,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit
) {
    Box(
        modifier = Modifier
            .aspectRatio(photo.displayRatio)
            .then(
                if (selected) Modifier.border(2.5.dp, FlowCamColors.ShutterAmber, RoundedCornerShape(4.dp))
                else Modifier
            )
            .combinedClickable(onLongClick = { onLongClick(photo.id) }, onClick = { onClick(photo.id) })
    ) {
        FramedPhotoImage(
            uri = photo.mediaStoreUri,
            modifier = Modifier.fillMaxSize()
        )
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (selected) FlowCamColors.ShutterAmber else Color.Black.copy(0.45f))
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(Icons.Rounded.Check, "已选", Modifier.size(14.dp), tint = Color.Black)
                }
            }
        } else if (photo.isFavorite) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(0.48f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Favorite, "已收藏", Modifier.size(12.dp), tint = FlowCamColors.ShutterAmber)
            }
        }
    }
}

@Composable
private fun GalleryBatchProgress(viewModel: GalleryViewModel) {
    val context = LocalContext.current
    val pendingRecovery by viewModel.pendingBatchRecovery.collectAsStateWithLifecycle()
    val batchState by viewModel.batchState.collectAsStateWithLifecycle()
    pendingRecovery?.let { pending ->
        PendingBatchRecoveryCard(
            job = pending,
            onResume = { viewModel.resumePendingBatch(context) },
            onAbandon = { viewModel.abandonPendingBatch(context) }
        )
    }
    BatchProgressCard(
        state = batchState,
        onCancel = viewModel::cancelBatch,
        onRetryFailed = viewModel::retryBatchFailed,
        onDismiss = viewModel::dismissBatchReport
    )
}

@Composable
private fun GalleryWall(viewModel: GalleryViewModel, photos: List<PhotoRecordEntity>, theme: PhotoWallTheme) {
    val context = LocalContext.current
    val items = if (theme == PhotoWallTheme.DESK_SCATTER) viewModel.deskWallItems else viewModel.corkboardItems
    val savedItems by items.collectAsStateWithLifecycle()
    val seededWalls by viewModel.seededWallKeys.collectAsStateWithLifecycle()
    PhotoWallScreen(
        theme = theme,
        photos = photos,
        savedItems = savedItems,
        isWallSeeded = theme.wallKey in seededWalls,
        onSeedWall = { initial, manual -> viewModel.seedWall(theme, initial, manual) },
        onSaveItem = viewModel::saveWallItem,
        onRemoveItem = viewModel::removeWallItem,
        onWallExported = { uri, wallTheme -> viewModel.recordExportedWall(context, uri, wallTheme) },
        onExportNotice = viewModel::postNotice,
        modifier = Modifier.fillMaxSize()
    )
}

internal fun groupGalleryByDate(
    photos: List<PhotoRecordEntity>,
    zone: ZoneId = ZoneId.systemDefault()
): Map<LocalDate, List<PhotoRecordEntity>> =
    photos.groupBy { Instant.ofEpochMilli(it.createdAtEpochMs).atZone(zone).toLocalDate() }

@Composable
private fun BatchActionPill(
    label: String,
    enabled: Boolean,
    highlight: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val bg = when {
        !enabled -> Color.White.copy(0.06f)
        danger -> FlowCamColors.StatusError.copy(0.24f)
        highlight -> FlowCamColors.ShutterAmber
        else -> Color.White.copy(0.14f)
    }
    val fg = when {
        !enabled -> Color.White.copy(0.35f)
        danger -> Color(0xFFFF8A80)
        highlight -> Color.Black
        else -> Color.White
    }
    Text(
        text = label,
        color = fg,
        fontSize = 12.sp,
        fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium,
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp)
    )
}

@Composable
private fun PhotographyCalendarView(
    photos: List<PhotoRecordEntity>,
    onSelectPhoto: (PhotoRecordEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    var currentMonth by remember { mutableStateOf(YearMonth.now()) }
    var selectedDate by remember { mutableStateOf<LocalDate?>(null) }

    val byDate = remember(photos) { groupGalleryByDate(photos) }

    val firstDay = currentMonth.atDay(1)
    val leadingBlanks = (firstDay.dayOfWeek.value % 7)
    val daysInMonth = currentMonth.lengthOfMonth()

    Column(
        modifier = modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidGlassCircleButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "上个月",
                size = 40.dp,
                onClick = { currentMonth = currentMonth.minusMonths(1); selectedDate = null }
            )
            Text(
                text = "${currentMonth.year} 年 ${currentMonth.monthValue} 月",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            LiquidGlassCircleButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "下个月",
                size = 40.dp,
                onClick = { currentMonth = currentMonth.plusMonths(1); selectedDate = null }
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            listOf("日", "一", "二", "三", "四", "五", "六").forEach { d ->
                Text(d, color = Color.White.copy(0.6f), fontSize = 11.sp)
            }
        }

        val totalCells = leadingBlanks + daysInMonth
        val rows = (totalCells + 6) / 7
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (r in 0 until rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in 0 until 7) {
                        val dayNum = r * 7 + c - leadingBlanks + 1
                        if (dayNum in 1..daysInMonth) {
                            val date = currentMonth.atDay(dayNum)
                            val dayPhotos = byDate[date].orEmpty()
                            val isSelected = selectedDate == date
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        when {
                                            isSelected -> FlowCamColors.ShutterAmber
                                            dayPhotos.isNotEmpty() -> Color.White.copy(0.18f)
                                            else -> Color.White.copy(0.05f)
                                        }
                                    )
                                    .then(
                                        if (dayPhotos.isNotEmpty()) Modifier.border(
                                            1.dp,
                                            FlowCamColors.ShutterAmber.copy(0.75f),
                                            RoundedCornerShape(10.dp)
                                        ) else Modifier
                                    )
                                    .clickable { selectedDate = date },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = dayNum.toString(),
                                        color = if (isSelected) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = if (dayPhotos.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    if (dayPhotos.isNotEmpty()) {
                                        Text(
                                            text = "${dayPhotos.size}张",
                                            color = if (isSelected) Color.Black else FlowCamColors.FocusGold,
                                            fontSize = 8.sp
                                        )
                                    }
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        val listForDay = selectedDate?.let { byDate[it].orEmpty() }
            ?: byDate.entries.filter { YearMonth.from(it.key) == currentMonth }.flatMap { it.value }

        Text(
            text = if (selectedDate != null) "$selectedDate 拍摄 (${listForDay.size} 张)" else "本月拍摄 (${listForDay.size} 张)",
            color = FlowCamColors.FocusGold,
            fontSize = 12.sp
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            items(listForDay, key = { it.id }) { photo ->
                FramedPhotoImage(
                    uri = photo.mediaStoreUri,
                    modifier = Modifier
                        .width(104.dp)
                        .aspectRatio(photo.displayRatio)
                        .clickable { onSelectPhoto(photo) }
                )
            }
        }
    }
}
