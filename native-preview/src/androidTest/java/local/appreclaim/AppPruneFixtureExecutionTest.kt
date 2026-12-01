package local.appreclaim

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppPruneFixtureExecutionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = "local.appreclaim"
    private val fixture = "local.appprune.fixture.uninstallprobe"

    private fun installedFixture(): ApplicationInfo? = try {
        instrumentation.targetContext.packageManager.getApplicationInfo(fixture, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun control(tag: String): UiObject2 =
        device.wait(Until.findObject(By.pkg(pkg).res(tag)), 8000) ?: error("未找到控件 $tag")

    @Test fun appReallyUninstallsOnlyThePreparedProbe() {
        assertEquals("必须由专用验收入口准备空白包", fixture,
            InstrumentationRegistry.getArguments().getString("appPruneOwnedProbe"))
        assertEquals("只在机主用户的专用测试环境执行", UserHandle.getUserHandleForUid(0), Process.myUserHandle())
        val probe = checkNotNull(installedFixture()) { "空白卸载验收包未安装" }
        assertTrue("夹具必须是用户应用", (probe.flags and ApplicationInfo.FLAG_SYSTEM) == 0)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.setTurnScreenOn(true) }
            val field = control("app-search")
            field.click()
            field.text = fixture
            device.pressBack()
            control("row-$fixture").click()
            val uninstall = control("detail-uninstall")
            assertTrue("需要在专用测试机上先选用已授权的特权模式", uninstall.isEnabled)
            uninstall.click()
            assertTrue("确认页必须列出独占夹具包名", device.wait(Until.hasObject(By.pkg(pkg).text(fixture)), 6000))
            control("confirm-uninstall").click()

            val deadline = SystemClock.uptimeMillis() + 25000
            while (installedFixture() != null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(150)
            assertTrue("通过 AppPrune 确认后，系统包管理器仍能找到空白夹具", installedFixture() == null)
            assertTrue("卸载后项目夹具仍出现在列表",
                device.wait(Until.gone(By.pkg(pkg).res("row-$fixture")), 6000))
        }
    }
}
