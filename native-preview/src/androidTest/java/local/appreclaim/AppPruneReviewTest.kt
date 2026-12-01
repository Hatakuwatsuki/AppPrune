package local.appreclaim

import android.content.Intent
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppPruneReviewTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val pkg = context.packageName
    private val device = UiDevice.getInstance(instrument)
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { it.setShowWhenLocked(true); it.setTurnScreenOn(true) }
        device.wakeUp()
    }

    @After fun close() { if (::scenario.isInitialized) scenario.close() }

    private fun view(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), 8_000) ?: error("未找到 $selector")
    private fun res(tag: String) = view(By.pkg(pkg).res(tag))
    private fun text(label: String) = view(By.pkg(pkg).text(label))

    private fun settle() {
        if (device.wait(Until.hasObject(By.pkg(pkg).res("confirm-mode")), 1_000)) {
            res("confirm-mode").click()
        }
        view(By.pkg(pkg).res("app-count").textStartsWith("共 "))
    }

    private fun search(packageName: String) {
        res("app-search").text = packageName
        view(By.pkg(pkg).res("app-search").text(packageName))
        res("app-list")
    }

    @Test fun defaultHomeIsProtectedAtTheDetailsEntrance() {
        settle()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val home = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName ?: error("没有解析到当前桌面")
        search(home)
        res("row-$home").click()
        text("重要系统应用")
        assertFalse("默认桌面的详情禁止提交卸载",
            device.hasObject(By.pkg(pkg).res("detail-uninstall")))
    }

    @Test fun normalSelectionExplainsPermissionsAndKeepsSubmitDisabled() {
        val settings = Settings(context)
        val previous = settings.mode
        try {
            settings.mode = Mode.NORMAL
            scenario.recreate()
            settle()
            val fixture = "local.appreclaim.fixture"
            assumeTrue("需要提前安装安全的空白夹具",
                runCatching { context.packageManager.getPackageInfo(fixture, 0) }.isSuccess)
            search(fixture)
            res("row-$fixture").longClick()
            view(By.pkg(pkg).textContains("一次卸载多个应用需要 Root 或 Shizuku 权限"))
            assertFalse("普通模式不能提交批量卸载", res("selection-uninstall").isEnabled)
        } finally {
            settings.mode = previous
        }
    }

    @Test fun batchShowsHiddenSelectionAndSurvivesRecreationUntilCancel() {
        assumeTrue("仅在显式批量验收运行",
            InstrumentationRegistry.getArguments().getString("reviewBatch") == "true")
        val packages = listOf("local.appreclaim.fixture", "local.appprune.fixture.uninstallprobe")
        for (fixture in packages) context.packageManager.getPackageInfo(fixture, 0)
        assertEquals("此验收需要已授权的 Root 模式", Mode.ROOT, Settings(context).mode)
        settle()
        search("fixture")
        res("row-${packages.first()}").longClick()
        res("row-${packages.last()}").click()
        text("已选 2 个应用")
        view(By.pkg(pkg).desc("清除搜索")).click()
        search(packages.first())
        assertTrue("搜索后第二个选择应在屏幕外",
            device.wait(Until.gone(By.pkg(pkg).res("row-" + packages.last())), 4000))
        text("已选 2 个应用")
        res("selection-uninstall").click()
        text("卸载 2 个应用？")
        for (fixture in packages) text(fixture)

        lateinit var original: UninstallViewModel
        scenario.onActivity { original = ViewModelProvider(it)[UninstallViewModel::class.java] }
        scenario.recreate()
        scenario.onActivity { assertSame(original, ViewModelProvider(it)[UninstallViewModel::class.java]) }
        text("卸载 2 个应用？")
        for (fixture in packages) text(fixture)
        checkNotNull(res("uninstall-confirmation").findObject(By.text("取消"))).click()
        text("已选 2 个应用")
        for (fixture in packages) context.packageManager.getPackageInfo(fixture, 0)
        assertTrue("取消保留两个测试应用", res("selection-count").isEnabled)
    }
}

