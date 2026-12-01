package local.appreclaim

import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal data class IconKey(val pkg: String, val updatedAt: Long)
internal val InstalledApp.iconKey: IconKey get() = IconKey(pkg, lastUpdate)

/** Hits require no dispatcher hop, no observable map and no cache write from the UI thread. */
internal object IconStore {
    private const val SIZE = 72
    private const val LIMIT = 750
    private val cache = ConcurrentHashMap<IconKey, ImageBitmap>()
    private val order = ArrayDeque<IconKey>()
    private val writeLock = Any()
    private val decoders = Semaphore(2)

    fun cached(key: IconKey): ImageBitmap? = cache[key]

    suspend fun load(pm: PackageManager, key: IconKey): ImageBitmap? = cached(key) ?: withContext(Dispatchers.IO) {
        decoders.withPermit {
            cached(key) ?: runCatching {
                pm.getApplicationIcon(key.pkg).toBitmap(SIZE, SIZE).asImageBitmap()
            }.getOrNull()?.let { decoded ->
                synchronized(writeLock) {
                    cache[key] ?: decoded.also {
                        if (order.size == LIMIT) cache.remove(order.removeFirst())
                        order.addLast(key)
                        cache[key] = it
                    }
                }
            }
        }
    }

    suspend fun warmStart(pm: PackageManager, keys: List<IconKey>) {
        keys.forEachIndexed { index, key ->
            load(pm, key)
            if (index % 6 == 5) delay(12)
        }
    }
}
