package local.appreclaim

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/** Versioned CLI for Android's authorized shell and root. */
class AppPruneCliProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/json"
    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = throw UnsupportedOperationException("Use content read.")
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private fun requireAuthorizedCaller(): Int {
        val uid = Binder.getCallingUid()
        if ((uid != rootUid && uid != shellUid) || !UserScope.isOwner()) {
            throw SecurityException("AppPrune CLI requires an authorized Android shell in the main user.")
        }
        return uid
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val caller = requireAuthorizedCaller()
        if (mode != "r") throw FileNotFoundException("AppPrune CLI files are read-only.")
        val app = requireNotNull(context).applicationContext
        return openPipeHelper(uri, "application/json", null, Unit) { fd, request, _, _, _ ->
            val json = try {
                read(app, caller, request)
            } catch (_: Exception) {
                reply(false, "read_failed")
            }
            try {
                FileOutputStream(fd.fileDescriptor).write((json.toString() + "\n").toByteArray(Charsets.UTF_8))
            } catch (_: IOException) {
                // The command may close its end of the pipe before the reply is written.
            }
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = requireAuthorizedCaller()
        val app = requireNotNull(context).applicationContext
        val identity = Binder.clearCallingIdentity()
        val json = try {
            if (method == "v1.uninstall") uninstall(app, caller, arg, extras?.getString("confirm"))
            else reply(false, "unknown_command")
        } catch (_: Exception) {
            reply(false, "uninstall_unverified")
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        return Bundle().apply { putString("json", json.toString()) }
    }

    private fun read(context: Context, caller: Int, uri: Uri): JSONObject {
        val segments = uri.pathSegments
        val callerName = if (caller == rootUid) "root" else "shell"
        return when {
            segments == listOf("v1", "help") -> reply(true, "ok").put("commands", JSONObject()
                .put("read", JSONArray(listOf("/v1/help", "/v1/status", "/v1/list", "/v1/info/<package>")))
                .put("call", "v1.uninstall"))
            segments == listOf("v1", "status") -> reply(true, "ok")
                .put("caller", callerName)
                .put("user", 0)
                .put("mode", Settings(context).mode.name.lowercase())
                .put("listAccessRestricted", Visibility.explicitlyRestricted(context))
                .put("shizukuState", ShizukuAccess.state(context.packageManager).name.lowercase())
            segments == listOf("v1", "list") -> {
                val catalog = Apps.read(context)
                catalogError(catalog) ?: reply(true, "ok")
                    .put("catalogState", catalog.state.name.lowercase())
                    .put("apps", JSONArray(catalog.apps.map { appJson(context, it) }))
            }
            segments.size == 3 && segments[0] == "v1" && segments[1] == "info" -> {
                val catalog = Apps.read(context)
                catalogError(catalog) ?: catalog.apps.firstOrNull { it.pkg == segments[2] }?.let {
                    reply(true, "ok").put("app", appJson(context, it))
                } ?: reply(false, "not_found")
            }
            else -> reply(false, "unknown_command")
        }
    }

    private fun uninstall(context: Context, caller: Int, pkg: String?, confirmation: String?): JSONObject {
        if (pkg == null || !isAppPackage(pkg)) return reply(false, "invalid_package")
        if (pkg != confirmation) return reply(false, "confirmation_required").put("package", pkg)
        val catalog = Apps.read(context)
        catalogError(catalog)?.let { return it }
        val app = catalog.apps.firstOrNull { it.pkg == pkg } ?: return reply(false, "not_found").put("package", pkg)
        val tier = Protection.tier(app, context.packageName)
        if (tier == Tier.CRITICAL) {
            return reply(false, "protected").put("package", pkg).put("message", context.getString(Protection.reason(app)))
        }

        val mode = Settings(context).mode
        if (mode == Mode.NORMAL) return reply(false, "confirm_in_app").put("package", pkg)
        val shizuku = if (mode == Mode.SHIZUKU) {
            runCatching { ShizukuAccess.pinPackageCommands() }.getOrElse {
                return reply(false, "shizuku_unavailable").put("package", pkg)
            }
        } else null
        val executor = shizuku?.uid ?: rootUid
        if (executor != shellUid && executor != rootUid) return reply(false, "mode_unavailable").put("package", pkg)
        if (executor == rootUid && caller != rootUid) return reply(false, "root_caller_required").put("package", pkg)

        val result = runBlocking { PrivilegedUninstall.run(context, mode, app, pinnedShizuku = shizuku) }
        val code = when {
            result.messageRes == R.string.uninstall_busy -> "busy"
            result.ok -> "uninstalled"
            else -> result.status.name.lowercase()
        }
        return reply(result.ok, code).put("package", pkg).put("message", context.getString(result.messageRes))
    }

    private fun catalogError(catalog: AppCatalogRead): JSONObject? = when (catalog.state) {
        CatalogState.RESTRICTED -> reply(false, "catalog_restricted")
        CatalogState.FAILED -> reply(false, "catalog_failed")
        CatalogState.AVAILABLE, CatalogState.EMPTY -> null
    }

    private fun appJson(context: Context, app: InstalledApp): JSONObject {
        val tier = Protection.tier(app, context.packageName)
        return JSONObject().put("package", app.pkg).put("label", app.label)
            .put("versionName", app.versionName).put("versionCode", app.versionCode)
            .put("system", app.system).put("enabled", app.enabled).put("tier", tier.name.lowercase())
            .apply { if (tier == Tier.CRITICAL) put("protection", context.getString(Protection.reason(app))) }
    }

    private fun reply(ok: Boolean, code: String) = JSONObject().put("apiVersion", 1).put("ok", ok).put("code", code)

    private companion object {
        const val rootUid = 0
        const val shellUid = 2000
    }
}
