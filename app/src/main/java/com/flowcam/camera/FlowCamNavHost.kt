package com.flowcam.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.flowcam.core.camera.Camera2DiagnosticsProbe
import com.flowcam.core.common.AppRoutes
import com.flowcam.core.common.CameraDeviceDiagnostic
import com.flowcam.core.common.FlowCamEvent
import com.flowcam.core.database.MediaStoreReconciler
import com.flowcam.core.database.RedrawRecovery
import com.flowcam.core.designsystem.components.ThumbnailMemoryCache
import com.flowcam.feature.capture.CaptureScreen
import com.flowcam.feature.capture.CaptureViewModel
import com.flowcam.feature.gallery.GalleryScreen
import com.flowcam.feature.gallery.GalleryViewModel
import com.flowcam.feature.settings.SettingsScreen
import com.flowcam.feature.settings.SettingsViewModel
import kotlinx.coroutines.withContext

@Composable
fun FlowCamNavHost(container: AppContainer) {
    val appContext = LocalContext.current
    val navController = rememberNavController()
    val captureViewModel: CaptureViewModel = viewModel(
        factory = CaptureViewModel.factory(container.userPreferencesRepository, container.photoLibraryRepository, container.exporter)
    )

    // 应用启动时优先恢复中断的重绘备份，再执行 MediaStore <-> Room 对账，最后检查持久化的未完成批量任务
    LaunchedEffect(appContext) {
        withContext(container.dispatchers.io) {
            val recovered = RedrawRecovery.recoverOnStartup(appContext, container.photoLibraryRepository)
            if (recovered > 0) {
                ThumbnailMemoryCache.clear()
            }
            MediaStoreReconciler.reconcileGhostRecords(appContext, container.photoLibraryRepository, startup = true)
            container.batchPhotoManager.checkPendingRecovery()
        }
    }

    NavHost(
        navController = navController,
        startDestination = AppRoutes.CAPTURE
    ) {
        composable(AppRoutes.CAPTURE) {
            CaptureScreen(
                viewModel = captureViewModel,
                onOpenGallery = { navController.navigate(AppRoutes.GALLERY) },
                onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) }
            )
        }

        composable(AppRoutes.GALLERY) {
            val galleryViewModel: GalleryViewModel = viewModel(
                factory = GalleryViewModel.factory(
                    container.photoLibraryRepository,
                    container.userPreferencesRepository,
                    container.batchPhotoManager
                )
            )
            BackHandler {
                captureViewModel.dispatch(FlowCamEvent.CloseGallery)
                navController.popBackStack()
            }
            GalleryScreen(
                viewModel = galleryViewModel,
                onBack = {
                    captureViewModel.dispatch(FlowCamEvent.CloseGallery)
                    navController.popBackStack()
                }
            )
        }

        composable(AppRoutes.SETTINGS) {
            val context = LocalContext.current
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.factory(container.userPreferencesRepository)
            )
            var diagnostics by remember { mutableStateOf<List<CameraDeviceDiagnostic>>(emptyList()) }
            LaunchedEffect(context) {
                diagnostics = withContext(container.dispatchers.io) {
                    Camera2DiagnosticsProbe.inspectAll(context)
                }
            }
            SettingsScreen(
                viewModel = settingsViewModel,
                library = container.photoLibraryRepository,
                onBack = { navController.popBackStack() },
                cameraDiagnostics = diagnostics
            )
        }
    }
}
