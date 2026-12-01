package local.appreclaim

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val READ = "read"
private const val SET_OVERLAY = "set_overlay"
private const val CONNECTED = "connected"
private const val FOREGROUND = "foreground"
private const val OVERLAY_ENABLED = "overlay_enabled"
private const val REFRESH_MILLIS = 2_000L

private fun locatorUri(context: Context): Uri =
    Uri.Builder().scheme("content").authority("${context.packageName}.locator").appendPath("state").build()

private fun credentialStorageAvailable(context: Context): Boolean =
    context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

internal object WindowLocatorClient {
    fun read(context: Context): WindowLocatorState {
        val result = call(context, READ) ?: return WindowLocatorState()
        return WindowLocatorState(
            enabled = result.getBoolean(CONNECTED),
            foreground = result.getStringArrayList(FOREGROUND).orEmpty(),
            overlayEnabled = result.getBoolean(OVERLAY_ENABLED, true),
        )
    }

    fun observe(context: Context): Flow<WindowLocatorState> {
        val app = context.applicationContext
        return callbackFlow {
            val resolver = app.contentResolver
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    trySend(Unit)
                }
            }
            val registered = try {
                if (credentialStorageAvailable(app)) {
                    resolver.registerContentObserver(locatorUri(app), false, observer)
                    true
                } else {
                    false
                }
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
            // The locator process can disappear without sending a notification.
            val poll = launch {
                while (isActive) {
                    trySend(Unit)
                    delay(REFRESH_MILLIS)
                }
            }
            awaitClose {
                poll.cancel()
                if (registered) resolver.unregisterContentObserver(observer)
            }
        }.conflate().map { read(app) }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    fun setOverlayEnabled(context: Context, enabled: Boolean): Boolean =
        call(context, SET_OVERLAY, Bundle().apply { putBoolean(OVERLAY_ENABLED, enabled) }) != null

    internal fun notifyStateChanged(context: Context) {
        if (!credentialStorageAvailable(context)) return
        try {
            context.contentResolver.notifyChange(locatorUri(context), null, 0)
        } catch (_: SecurityException) {
            // Active clients also refresh periodically.
        } catch (_: IllegalArgumentException) {
            // The provider might be unavailable during an update.
        }
    }

    private fun call(context: Context, method: String, extras: Bundle? = null): Bundle? {
        if (!credentialStorageAvailable(context)) return null
        return try {
            context.contentResolver.call(locatorUri(context), method, null, extras)
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }
}

class WindowLocatorProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context ?: return null
        if (Binder.getCallingUid() != Process.myUid() || !credentialStorageAvailable(app)) return null
        return when (method) {
            READ -> {
                val state = WindowLocator.state.value
                val overlayEnabled = WindowLocator.preferences(app).getBoolean(WindowLocator.OVERLAY_KEY, true)
                Bundle().apply {
                    putBoolean(CONNECTED, state.enabled)
                    putStringArrayList(FOREGROUND, ArrayList(state.foreground))
                    putBoolean(OVERLAY_ENABLED, overlayEnabled)
                }
            }
            SET_OVERLAY -> {
                if (extras?.containsKey(OVERLAY_ENABLED) != true) return null
                WindowLocator.setOverlayEnabled(app, extras.getBoolean(OVERLAY_ENABLED))
                Bundle.EMPTY
            }
            else -> null
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
