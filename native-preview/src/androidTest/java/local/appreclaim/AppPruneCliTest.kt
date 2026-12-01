package local.appreclaim

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppPruneCliTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val authority = "content://" + app.packageName + ".cli"

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command))
            .bufferedReader(Charsets.UTF_8).use { it.readText().trim() }

    private fun read(path: String) = JSONObject(shell("content read --user 0 --uri $authority/v1/$path"))

    private fun call(args: String): JSONObject {
        val reply = shell("content call --user 0 --uri $authority --method v1.uninstall $args")
        val prefix = "Result: Bundle[{json="
        assertTrue("Unexpected content call output: $reply", reply.startsWith(prefix) && reply.endsWith("}]"))
        return JSONObject(reply.removePrefix(prefix).removeSuffix("}]"))
    }

    @Test fun authorizedTerminalCanReadTheAppCatalog() {
        val help = read("help")
        assertTrue(help.getBoolean("ok"))
        assertEquals(1, help.getInt("apiVersion"))
        val status = read("status")
        val expectedCaller = when (val uid = shell("id -u")) {
            "0" -> "root"
            "2000" -> "shell"
            else -> error("Test command is not running as root or shell: $uid")
        }
        assertEquals(expectedCaller, status.getString("caller"))
        assertEquals(0, status.getInt("user"))
        val list = read("list")
        assertTrue("Catalog status: " + list.getString("code"), list.getBoolean("ok"))
        val apps = list.getJSONArray("apps")
        assertTrue((0 until apps.length()).any { apps.getJSONObject(it).getString("package") == app.packageName })
        val self = read("info/" + app.packageName).getJSONObject("app")
        assertEquals("critical", self.getString("tier"))
        assertEquals("not_found", read("info/local.appprune.missing.test").getString("code"))
        assertEquals("unknown_command", read("wrong").getString("code"))
    }

    @Test fun uninstallChecksTheExactTargetAndRespectsProtection() {
        assertEquals("invalid_package", call("--arg bad_target").getString("code"))
        val unknown = "local.appprune.missing.test"
        assertEquals("confirmation_required", call("--arg $unknown").getString("code"))
        assertEquals("not_found", call("--arg $unknown --extra confirm:s:$unknown").getString("code"))
        val protected = app.packageName
        val rejected = call("--arg $protected --extra confirm:s:$protected")
        assertFalse(rejected.getBoolean("ok"))
        assertEquals("protected", rejected.getString("code"))
        assertTrue(read("info/$protected").getBoolean("ok"))
    }

    @Test fun ordinaryAppUidCannotUseTheCli() {
        val resolver = app.contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.openFileDescriptor(Uri.parse("$authority/v1/status"), "r")?.close()
        }
        assertThrows(SecurityException::class.java) {
            resolver.call(Uri.parse(authority), "v1.uninstall", app.packageName, null)
        }
    }
}
