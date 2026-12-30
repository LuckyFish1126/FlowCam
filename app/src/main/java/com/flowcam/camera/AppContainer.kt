package com.flowcam.camera

import android.content.Context
import com.flowcam.feature.capture.PhotoExporter
import com.flowcam.feature.gallery.BatchPhotoManager
import com.flowcam.core.common.DefaultDispatcherProvider
import com.flowcam.core.common.DispatcherProvider
import com.flowcam.core.database.PhotoLibraryRepository
import com.flowcam.core.datastore.DataStoreUserPreferencesRepository
import com.flowcam.core.datastore.UserPreferencesRepository

/**
 * 手动依赖注入容器（零注解开销，显式管理跨模块依赖链）。
 */
interface AppContainer {
    val exporter: PhotoExporter
    val batchPhotoManager: BatchPhotoManager
    val dispatchers: DispatcherProvider
    val userPreferencesRepository: UserPreferencesRepository
    val photoLibraryRepository: PhotoLibraryRepository
}

class DefaultAppContainer(context: Context) : AppContainer {
    override val exporter by lazy { PhotoExporter(appContext, photoLibraryRepository) }
    override val batchPhotoManager by lazy { BatchPhotoManager(appContext, photoLibraryRepository) }
    private val appContext = context.applicationContext

    override val dispatchers: DispatcherProvider by lazy {
        DefaultDispatcherProvider()
    }

    override val userPreferencesRepository: UserPreferencesRepository by lazy {
        DataStoreUserPreferencesRepository(appContext)
    }

    override val photoLibraryRepository: PhotoLibraryRepository by lazy {
        PhotoLibraryRepository.create(appContext)
    }
}
