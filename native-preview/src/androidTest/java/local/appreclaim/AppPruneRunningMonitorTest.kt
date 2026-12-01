package local.appreclaim

import android.app.UiAutomation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import java.util.regex.Pattern
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppPruneRunningMonitorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val pkg = context.packageName
    private val configurator = Configurator.getInstance()
    private val automationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
    private lateinit var device: UiDevice
    private lateinit var scenario: ActivityScenario<MainActivity>
    private var previousAutomationFlags = 0
    private var previousOverlay = true

    @Before
    fun open() {
        previousAutomationFlags = configurator.getUiAutomationFlags()
        configurator.setUiAutomationFlags(automationFlags)
        device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
        previousOverlay = WindowLocatorClient.read(context).overlayEnabled
        if (previousOverlay) assertTrue(WindowLocatorClient.setOverlayEnabled(context, false))
    }

    @After
    fun close() {
        try {
            if (::scenario.isInitialized) {
                try {
                    assertTrue(WindowLocatorClient.setOverlayEnabled(context, previousOverlay))
                } finally {
                    scenario.close()
                }
            }
        } finally {
            configurator.setUiAutomationFlags(previousAutomationFlags)
        }
    }

    @Test
    fun showsMonitorGroupsAndReturns() {
        openMonitor()
        view(appText(R.string.monitor_accessibility_scope))
        res("running-apps-accessibility")
        res("running-apps-refresh")
        val restartNote = By.pkg(pkg).res("running-apps-restart-note")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            assertEquals(context.getString(R.string.monitor_locator_restart_note), view(restartNote).text)
        } else {
            assertFalse(device.hasObject(restartNote))
        }
        assertEquals(
            "浮窗开关应跟随系统授权状态",
            WindowLocator.isAuthorized(context),
            res("running-apps-overlay").isEnabled,
        )
        saveScreenshot("monitor-preview.png")

        view(appText(R.string.monitor_foreground))
        view(appText(R.string.monitor_visible))
        val processHeader = appText(
            if (WindowLocatorClient.read(context).enabled) R.string.monitor_background
            else R.string.monitor_app_processes,
        )
        if (!device.hasObject(processHeader)) {
            view(By.pkg(pkg).scrollable(true)).scroll(Direction.DOWN, 0.65f)
        }
        view(processHeader)
        assertFalse(device.hasObject(By.pkg(pkg).res("detail-uninstall")))

        device.pressKeyCode(KeyEvent.KEYCODE_BACK)
        res("open-running-monitor")
        assertTrue(device.wait(Until.gone(By.pkg(pkg).res("running-apps-screen")), 4_000))
    }


    @Test
    fun monitorRowsOpenDetailsWithoutSelection() {
        openMonitor()
        val selector = By.pkg(pkg).res(Pattern.compile("running-apps-(foreground|visible|background)-app-" + Pattern.quote(pkg)))
        val list = view(By.pkg(pkg).scrollable(true))
        for (attempt in 1..12) {
            if (device.hasObject(selector)) break
            if (!list.scroll(Direction.DOWN, 0.72f)) break
        }

        view(selector).click()
        res("detail-dialog")
        view(appText(R.string.detail_installed_at))
        assertFalse("AppPrune 本身不可卸载", device.hasObject(By.pkg(pkg).res("detail-uninstall")))
        res("detail-close").click()
        assertTrue(device.wait(Until.gone(By.pkg(pkg).res("detail-dialog")), 4_000))

        view(selector).longClick()
        assertFalse(
            "监测页长按不应进入选择",
            device.hasObject(By.pkg(pkg).res("running-apps-selection")),
        )
    }

    @Test
    fun keepsAuthorizationWhileServiceIsDisconnected() {
        assumeTrue(
            "仅在预先配置的专用一加测试系统连接差异",
            InstrumentationRegistry.getArguments().getString("runInDedicatedOnePlus") == "true",
        )
        openMonitor()
        await("系统已授权的 AppPrune 服务没有连接") { WindowLocatorClient.read(context).enabled }
        assertTrue(WindowLocator.isAuthorized(context))

        try {
            configurator.setUiAutomationFlags(0)
            instrumentation.getUiAutomation(0)
            await("测试会话应当暂时断开无障碍服务") { !WindowLocatorClient.read(context).enabled }
            assertTrue("服务断开不应丢失授权", WindowLocator.isAuthorized(context))
            view(appText(R.string.monitor_accessibility_authorized))
            view(appText(R.string.monitor_locator_disconnected))
            res("running-apps-open-accessibility")
            val toggle = res("running-apps-overlay")
            assertTrue("已授权可以开关浮窗偏好", toggle.isEnabled)
            toggle.click()
            await("偏好应保留到服务连接时") { WindowLocatorClient.read(context).overlayEnabled }
            res("running-apps-overlay").click()
        } finally {
            configurator.setUiAutomationFlags(automationFlags)
            instrumentation.getUiAutomation(automationFlags)
        }
    }

    @Test
    fun tracksAndroidSettingsAndCopies() {
        assumeTrue(
            "剪贴板验收只在专用一加运行",
            InstrumentationRegistry.getArguments().getString("runInDedicatedOnePlus") == "true",
        )
        openMonitor()
        await("无障碍服务未连接，请先启用 AppPrune 前台定位") {
            WindowLocatorClient.read(context).enabled
        }
        view(appText(R.string.monitor_accessibility_authorized))
        res("running-apps-overlay").click()
        await("浮窗未启用") { WindowLocatorClient.read(context).overlayEnabled }

        val settingsPackage = "com.android.settings"
        val appLabel = context.packageManager.getApplicationLabel(
            context.packageManager.getApplicationInfo(settingsPackage, 0),
        ).toString()
        val copyLabel = context.getString(R.string.window_locator_copy_package, appLabel)
        val previousClip = readClipboard()
        var changedClipboard = false
        var settingsOpen = false

        try {
            if (clipboardText(previousClip) == settingsPackage) {
                changedClipboard = true
                writeClipboard(ClipData.newPlainText("AppPrune test", "appprune-locator-test"))
            }
            scenario.onActivity { activity ->
                activity.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            settingsOpen = true

            await("定位未将系统设置识别为前台应用") {
                WindowLocatorClient.read(context).foreground.firstOrNull() == settingsPackage
            }
            view(By.pkg(pkg).text(settingsPackage))
            val locator = By.res(pkg, "window_locator_card")
            val original = view(locator).visibleBounds
            assertEquals("定位窗应是正方形", original.width(), original.height())
            val expectedTheme = InstrumentationRegistry.getArguments().getString("expectedLocatorTheme")
            if (expectedTheme != null) {
                assertLocatorPalette(original, expectedTheme)
            }
            saveScreenshot("locator-preview.png")

            val header = view(By.res(pkg, "window_locator_header")).visibleBounds
            val x = header.left + header.width() / 11
            val y = header.centerY()
            assertTrue(device.swipe(x, y, x - original.width() / 3, y + original.height() / 4, 24))
            await("从标题图标拖动后浮窗应移动") { view(locator).visibleBounds.left < original.left - 20 }

            val moved = view(locator).visibleBounds
            val blankX = moved.centerX()
            val blankY = moved.top + moved.height() * 3 / 5
            assertTrue(device.swipe(
                blankX, blankY, blankX - moved.width() / 5, blankY + moved.height() / 6, 20,
            ))
            await("从单应用卡片留白处也应能拖动") { view(locator).visibleBounds.left < moved.left - 20 }

            val beforeZoom = view(locator).visibleBounds
            view(locator).pinchOpen(0.84f, 1800)
            await("双指张开应放大定位窗") { view(locator).visibleBounds.width() > beforeZoom.width() + 18 }
            val larger = view(locator).visibleBounds
            assertEquals(larger.width(), larger.height())

            view(locator).pinchClose(0.84f, 1800)
            await("双指捏合应缩小定位窗") { view(locator).visibleBounds.width() < larger.width() - 18 }
            val smaller = view(locator).visibleBounds
            assertEquals(smaller.width(), smaller.height())
            val density = context.resources.displayMetrics.density
            assertTrue("缩放不能小于最小边长", smaller.width() >= Math.round(160 * density) - 2)
            assertTrue("缩放不能超过最大边长", larger.width() <= Math.round(300 * density) + 2)

            changedClipboard = true
            view(By.pkg(pkg).desc(copyLabel)).click()

            returnToMonitor()
            settingsOpen = false
            assertTrue("剪贴板没有收到系统设置的包名", settingsPackage == clipboardText(readClipboard()))

            val dismiss = context.getString(R.string.window_locator_dismiss)
            view(By.pkg(pkg).desc(dismiss)).click()
            assertTrue("点击关闭后应移除浮窗", device.wait(Until.gone(locator), 4_000))
            assertFalse(WindowLocatorClient.read(context).overlayEnabled)
            res("running-apps-overlay").click()
            val reopened = view(locator).visibleBounds
            assertEquals("重新打开时应恢复缩放后的尺寸", smaller.width(), reopened.width())
            assertTrue(WindowLocatorClient.read(context).overlayEnabled)
        } finally {
            if (settingsOpen && !device.hasObject(By.pkg(pkg).res("running-apps-title"))) {
                returnToMonitor()
            }
            if (changedClipboard) {
                res("running-apps-title")
                writeClipboard(previousClip)
            }
        }
    }

    @Test
    fun longPressCopiesProjectAddress() {
        assumeTrue(
            "只在专用一加验收和恢复剪贴板",
            InstrumentationRegistry.getArguments().getString("runInDedicatedOnePlus") == "true",
        )
        val original = readClipboard()
        val address = context.getString(R.string.project_repository_url)
        try {
            if (clipboardText(original) == address) {
                writeClipboard(ClipData.newPlainText("AppPrune test", "repository-copy-test"))
            }
            res("settings").click()
            val link = res("repository-url")
            assertEquals(address, link.text)
            link.longClick()
            assertEquals("应复制完整项目地址", address, clipboardText(readClipboard()))
        } finally {
            writeClipboard(original)
        }
    }

    private fun returnToMonitor() {
        // Use the test shell to bring the existing task forward. Its activity can be in a different
        // process from the connected accessibility service and subject to background launch limits.
        val opened = device.executeShellCommand(
            "am start --user 0 -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $pkg/.MainActivity",
        )
        assertTrue("AppPrune 的现有任务没有恢复", opened.contains("Status: ok"))
        res("running-apps-title")
    }

    private fun openMonitor() {
        device.wait(Until.findObject(By.pkg(pkg).res("confirm-mode")), 1_500)?.click()
        await("AppPrune 尚未取得焦点") {
            var focused = false
            scenario.onActivity { focused = it.hasWindowFocus() }
            focused
        }
        assertTrue("浮窗应先移出测试入口",
            device.wait(Until.gone(By.res(pkg, "window_locator_card")), 4_000))
        val entry = view(By.pkg(pkg).res("open-running-monitor").enabled(true))
        entry.click()
        if (!device.wait(Until.hasObject(By.pkg(pkg).res("running-apps-title")), 8_000)) {
            saveScreenshot("monitor-entry-failure.png")
            val monitorVisible = device.hasObject(By.pkg(pkg).res("monitor-page"))
            error("无法进入运行监测。前台=" + device.currentPackageName + "，监测页=$monitorVisible")
        }
    }

    private fun appText(id: Int): BySelector = By.pkg(pkg).text(context.getString(id))

    private fun res(tag: String): UiObject2 = view(By.pkg(pkg).res(tag))

    private fun view(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), 8_000) ?: error("未找到界面元素 $selector")

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        assertTrue(message, condition())
    }

    private fun withClipboard(action: (ClipboardManager) -> Unit) {
        await("AppPrune 未恢复焦点") {
            var focused = false
            scenario.onActivity { focused = it.hasWindowFocus() }
            focused
        }
        scenario.onActivity { activity ->
            action(checkNotNull(activity.getSystemService(ClipboardManager::class.java)))
        }
    }

    private fun readClipboard(): ClipData? {
        var clip: ClipData? = null
        withClipboard { clip = it.primaryClip }
        return clip
    }

    private fun writeClipboard(clip: ClipData?) = withClipboard {
        if (clip == null) it.clearPrimaryClip() else it.setPrimaryClip(clip)
    }

    private fun clipboardText(clip: ClipData?): String? =
        clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    private fun assertLocatorPalette(bounds: Rect, expectedTheme: String) {
        val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val dark = expectedTheme == "dark"
        assertEquals("测试应使用指定的系统主题",
            if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO, nightMode)

        // Allow the overlay to finish appearing before sampling pixels from its empty center.
        SystemClock.sleep(200)
        val screenshot = checkNotNull(instrumentation.getUiAutomation(automationFlags).takeScreenshot())
        try {
            val color = screenshot.getPixel(bounds.centerX(), bounds.top + bounds.height() * 3 / 5)
            val luminance = Color.luminance(color)
            assertTrue("浮窗颜色应随系统主题切换，实际亮度 $luminance",
                if (dark) luminance < 0.25f else luminance > 0.65f)
        } finally {
            screenshot.recycle()
        }
    }

    private fun saveScreenshot(name: String) {
        val automation = instrumentation.getUiAutomation(automationFlags)
        val screenshot = checkNotNull(automation.takeScreenshot())
        try {
            val directory = checkNotNull(context.getExternalFilesDir(null))
            File(directory, name).outputStream().use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }
}
