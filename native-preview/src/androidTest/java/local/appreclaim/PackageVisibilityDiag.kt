package local.appreclaim

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/** Temporary: records what the platform's package APIs actually return on this device. */
@RunWith(AndroidJUnit4::class)
class PackageVisibilityDiag {
    @Test fun reportCounts() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = ctx.packageManager
        fun line(name: String, block: () -> Any?) {
            val value = runCatching(block).fold({ it.toString() }, { "${it.javaClass.simpleName}: ${it.message}" })
            Log.i("AppPruneDiag", "$name = $value")
        }
        Log.i("AppPruneDiag", "sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE}")
        line("getInstalledPackages(0)") { pm.getInstalledPackages(0).size }
        line("getInstalledPackages(MATCH_UNINSTALLED)") {
            pm.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES).size
        }
        line("getInstalledApplications(0)") { pm.getInstalledApplications(0).size }
        line("getInstalledApplications(MATCH_UNINSTALLED)") {
            pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES).size
        }
        line("launcherActivities") {
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
            ).size
        }
        line("selfOnly") { pm.getInstalledPackages(0).map { it.packageName }.take(5) }
    }
}
