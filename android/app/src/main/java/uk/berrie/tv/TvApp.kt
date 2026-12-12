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
        // keep the stack trace of a crash; it is sent to the server on the next start
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                filesDir.resolve(CRASH_FILE).writeText(
                    "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} " +
                        "Android ${android.os.Build.VERSION.RELEASE}, thread ${thread.name}\n" + e.stackTraceToString().take(12_000))
            }
            previous?.uncaughtException(thread, e)
        }
        state = AppState(this)
        registerActivityLifecycleCallbacks(uk.berrie.tv.remote.RemoteTarget.tracker)     // the phone as a remote: the activity on screen
        // downloads: resume unfinished ones, follow the Wi-Fi-only setting
        uk.berrie.tv.download.Downloads.init(this)
        state.launch {
            uk.berrie.tv.download.Downloads.manager(this@TvApp)
            uk.berrie.tv.download.Downloads.refresh()
            state.settings.collect { uk.berrie.tv.download.Downloads.setWifiOnly(it.downloadWifiOnly) }
        }
        uk.berrie.tv.notify.Notify.channels(this)
        uk.berrie.tv.notify.Notify.scheduleUpdates(this)        // "New version available" (phone and TV)
        if (!AppState.isTv(this)) {
            uk.berrie.tv.notify.Notify.schedule(this)
            state.launch { runCatching { uk.berrie.tv.notify.Reminders.rescheduleAll(this@TvApp) } }
        } else {
            uk.berrie.tv.notify.Notify.scheduleServerWatch(this)   // "Berrie server is not reachable" on the TV box too
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = state.onForeground()
            override fun onStop(owner: LifecycleOwner) = state.onBackground()
        })
    }

    // channel logos and film covers: small memory cache (the S9 has 4 GB), 600 MB on disk (all ~6,000
    // provider covers, 78 kB each), so they show at once the next time
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.10).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(600L * 1024 * 1024).build() }
        .crossfade(false)
        .build()
}

const val CRASH_FILE = "last-crash.txt"

val android.content.Context.appState: AppState get() = (applicationContext as TvApp).state
