package uk.berrie.tv

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import uk.berrie.tv.data.AppState

class TvApp : Application(), ImageLoaderFactory {
    lateinit var state: AppState
        private set

    override fun onCreate() {
        super.onCreate()
        state = AppState(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = state.onForeground()
            override fun onStop(owner: LifecycleOwner) = state.onBackground()
        })
    }

    // channel logos: small memory cache (the S9 has 4 GB), 50 MB on disk
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.10).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("logos")).maxSizeBytes(50L * 1024 * 1024).build() }
        .crossfade(false)
        .build()
}

val android.content.Context.appState: AppState get() = (applicationContext as TvApp).state
