@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package local.appreclaim

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppPruneTest {
    private lateinit var device: UiDevice
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val pkg = "local.appreclaim"
    private val fixture = "local.appreclaim.fixture"
    private val fixtureLabel = "腾空间测试专用包"

    @Before fun open() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { it.setShowWhenLocked(true); it.setTurnScreenOn(true) }
        device.wakeUp()
    }

    @After fun close() { if (::scenario.isInitialized) scenario.close() }

    private fun find(selector: BySelector, label: String): UiObject2 =
        device.wait(Until.findObject(selector), 8000) ?: error("未找到控件：$label")
    private fun shown(text: String) = find(By.pkg(pkg).text(text), text)
    private fun res(name: String) = find(By.pkg(pkg).res(name), name)
    private fun hasText(text: String) = device.hasObject(By.pkg(pkg).textContains(text))

    private fun settle() {
        if (device.wait(Until.hasObject(By.pkg(pkg).text("选择卸载方式")), 3000)) {
            shown("开始使用").click()
        }
        find(By.pkg(pkg).textContains("共 "), "应用总数")
    }

    private fun search(term: String) {
        val field = find(By.pkg(pkg).clazz("android.widget.EditText"), "搜索框")
        field.click()
        field.text = term
        device.pressBack()
    }

    @Test fun firstLaunchAsksForMode() {
        assertTrue("首次启动应询问工作模式",
            device.wait(Until.hasObject(By.pkg(pkg).text("选择卸载方式")), 6000))
        assertTrue("普通模式应当可用", hasText("可用"))
        shown("开始使用").click()
        find(By.pkg(pkg).textContains("共 "), "应用总数")
        assertTrue("普通模式不应出现模式提示条", !hasText("模式已生效") && !hasText("模式未生效"))
    }

    @Test fun settingsShowsModeStateAndClosesBackToList() {
        settle()
        shown("AppPrune")
        res("settings").click()
        shown("卸载方式")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val versionName = app.packageManager.getPackageInfo(app.packageName, 0).versionName
        assertEquals("AppPrune $versionName", res("version").text)
        assertEquals("ShadyM_M", res("developer-credit").text)
        val repository = res("repository-url")
        assertEquals("https://github.com/Hatakuwatsuki/AppPrune", repository.text)
        assertTrue("项目地址可长按复制", repository.isLongClickable)
        shown("普通模式")
        assertFalse("设置页应移除卸载动画预览", hasText("卸载动画预览"))
        assertTrue("设置无需为普通模式显示状态",
            !device.hasObject(By.pkg(pkg).text("可用")))
        assertEquals("已开放目录必须显示为已开启", "已开启", res("list-permission-status").text)
        assertFalse("已开启状态不能重复申请", device.hasObject(By.pkg(pkg).res("list-permission")))
        val page = res("settings-page").visibleBounds
        val version = res("version").visibleBounds
        assertTrue("版本栏应在设置页中线", kotlin.math.abs(page.centerX() - version.centerX()) <= 2)
        assertTrue("设置不再显示重复的工作模式说明", !hasText("同一时间只生效一种模式"))
        find(By.pkg(pkg).desc("返回应用列表"), "返回").click()
        assertTrue("返回后设置抽屉应完全退场", device.wait(Until.gone(By.pkg(pkg).res("settings-page")), 4000))
        find(By.pkg(pkg).textContains("共 "), "应用总数")
    }

    /** A mode the phone cannot support must explain itself instead of silently switching. */
    @Test fun unsupportedShizukuOffersGuide() {
        settle()
        res("settings").click()
        shown("卸载方式")
        val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
        val installed = runCatching {
            pm.getPackageInfo("moe.shizuku.privileged.api", 0); true
        }.getOrDefault(false)
        res("mode-SHIZUKU").click()
        if (!installed) {
            shown("连接 Shizuku")
            assertTrue("教程应说明怎么启动 Shizuku", hasText("无线调试"))
        } else {
            assertTrue("已安装时应能看到授权入口", device.wait(Until.hasObject(By.pkg(pkg).textContains("Shizuku")), 3000))
        }
    }

    @Test fun refreshWithoutChangesKeepsOrder() {
        settle()
        res("refresh").click()
        find(By.pkg(pkg).textContains("没有变化"), "刷新提示")
    }

    @Test fun bothTabsShowCategories() {
        settle()
        find(By.pkg(pkg).text("普通应用"), "用户标签").click()
        assertTrue("用户列表应有分类标题", device.wait(Until.hasObject(By.pkg(pkg).res("section")), 6000))
        find(By.pkg(pkg).text("系统应用"), "系统标签").click()
        assertTrue("系统列表应有分类标题", device.wait(Until.hasObject(By.pkg(pkg).res("section")), 6000))
    }

    @Test fun fixtureUninstallAskCancelKeepsIt() {
        settle()
        search(fixture)
        shown(fixtureLabel)
        res("row-$fixture").click()
        shown("应用详情")
        shown("普通应用")
        val uninstall = res("detail-uninstall")
        val dialogCenter = res("detail-dialog").visibleBounds.centerX()
        assertTrue("详情卸载按钮应居中", Math.abs(uninstall.visibleBounds.centerX() - dialogCenter) <= 2)
        uninstall.click()
        shown("卸载「$fixtureLabel」？")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mode = Settings(context).mode
        shown(context.getString(uninstallDescription(mode, system = false)))
        assertFalse("确认框不应显示内部用户号", hasText("用户 0"))
        shown("取消").click()
        assertTrue("取消后测试应用应仍在列表",
            device.wait(Until.hasObject(By.pkg(pkg).text(fixtureLabel)), 4000))
        shown("应用详情")
        res("detail-close").click()
        assertTrue(device.wait(Until.gone(By.pkg(pkg).text("应用详情")), 4000))
        res("row-$fixture")
        val button = res("uninstall-$fixture").visibleBounds
        assertTrue(device.click(button.right - 3, button.centerY()))
        shown("卸载「$fixtureLabel」？")
        shown("取消").click()
        res("row-$fixture")
        find(By.pkg(pkg).desc("清除搜索"), "清除搜索").click()
        if (device.hasObject(By.pkg(pkg).res("list-scroll-rail"))) {
            scenario.onActivity {
                val root = checkNotNull(it.window.decorView.composeRoot()).semanticsOwner.unmergedRootSemanticsNode
                val list = checkNotNull(root.tagged("app-list")).config
                val index = list[SemanticsProperties.IndexForKey](fixture)
                assertTrue("全部展开时未找到测试包", index >= 0)
                assertTrue(list[SemanticsActions.ScrollToIndex].action?.invoke(index) == true)
            }
            val activeButton = res("uninstall-$fixture").visibleBounds
            assertTrue("用例未覆盖按钮与手势区重叠", activeButton.right - 3 > res("list-scroll-rail").visibleBounds.left)
            assertTrue(device.click(activeButton.right - 3, activeButton.centerY()))
            shown("卸载「$fixtureLabel」？")
            shown("取消").click()
            res("row-$fixture").click()
            shown("应用详情")
            res("detail-close").click()
        }
    }

    @Test fun failedUninstallExplainsThatTheAppIsStillOnThePhone() {
        val target = InstalledApp(fixtureLabel, fixture, "1.0", 1, false, false, 0, 0)
        val failure = assessUninstall(
            CommandResult(CommandState.EXITED, 1, "Failure [DELETE_FAILED_OWNER_BLOCKED]", "", false),
            PackagePresence.INSTALLED,
        )
        val result = UninstallWork.Finished(
            UninstallPlan(Mode.ROOT, listOf(target)),
            listOf(UninstallOutcome(target, failure.status, failure.messageRes)),
        )
        scenario.onActivity { activity ->
            activity.setContent { MaterialTheme { UninstallReportDialog(result, onDismiss = {}) } }
        }
        shown("卸载失败")
        shown(fixtureLabel)
        shown("这个应用还在手机上。如果你开过卸载保护，请关掉后再试。")
        assertFalse("系统错误码不应出现在用户提示里", hasText("DELETE_FAILED"))
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val screenshot = checkNotNull(automation.takeScreenshot())
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            File(context.getExternalFilesDir(null), "uninstall-failure.png").outputStream().use {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally {
            screenshot.recycle()
        }
    }

    @Test fun doubleTapTitleReturnsCurrentListToTop() {
        settle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val title = res("list-title").visibleBounds
        val bottomLabel = instrumentation.targetContext.getString(R.string.list_bottom)
        lateinit var tree: RootForTest
        scenario.onActivity { tree = checkNotNull(it.window.decorView.composeRoot()) }

        fun listConfig() = checkNotNull(tree.semanticsOwner.unmergedRootSemanticsNode.tagged("app-list")).config

        fun scrollOffset(): Float {
            var offset = 0f
            instrumentation.runOnMainSync {
                offset = listConfig()[SemanticsProperties.VerticalScrollAxisRange].value()
            }
            return offset
        }

        fun tapTitle() {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(
                    down, SystemClock.uptimeMillis(), action, title.centerX().toFloat(), title.centerY().toFloat(), 0,
                )
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
                } finally {
                    event.recycle()
                }
            }
        }

        fun returnFromBottom(checkSingleTap: Boolean) {
            instrumentation.runOnMainSync {
                assertTrue(listConfig()[SemanticsActions.CustomActions].single { it.label == bottomLabel }.action())
            }
            res("app-footer")
            val before = scrollOffset()
            assertTrue("用例需要一个可滚动的列表", before > 0)
            if (checkSingleTap) {
                tapTitle()
                SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 50)
                assertEquals("单击标题不应滚动", before, scrollOffset(), 0f)
            }

            tapTitle()
            SystemClock.sleep(80)
            tapTitle()
            val deadline = SystemClock.uptimeMillis() + 1200
            var offset = scrollOffset()
            while (offset > 0f && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(16)
                offset = scrollOffset()
            }
            assertEquals("双击标题应快速回到列表顶部", 0f, offset, 0f)
        }

        returnFromBottom(checkSingleTap = true)
        val query = "provider"
        search(query)
        find(By.pkg(pkg).desc("清除搜索"), "搜索词已生效")
        returnFromBottom(checkSingleTap = false)
        assertEquals("回到顶部应保留搜索词", query, res("app-search").text)
    }

    @Test fun groupsToggleIndividuallyAndTogether() {
        settle()
        res("toggle-fold").click()
        val row = By.pkg(pkg).res(java.util.regex.Pattern.compile("row-.*"))
        assertTrue("收起后不应显示分类内应用", device.wait(Until.gone(row), 3000))
        res("section").click()
        find(row, "展开首组的应用")
        res("section").click()
        assertTrue(device.wait(Until.gone(row), 3000))
        res("toggle-fold").click()
        find(row, "全部展开后的应用")
    }

    @Test fun searchExpandsMatchesAndKeepsListStateThroughDialogs() {
        settle()
        res("toggle-fold").click()
        search(fixture)
        res("row-$fixture").click()
        val detail = res("detail-dialog").visibleBounds
        assertTrue("详情不是页面", detail.width() < device.displayWidth && detail.height() < device.displayHeight)
        res("detail-scroll")
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.pkg(pkg).text("应用详情")), 4000))
        val position = res("row-$fixture").visibleBounds
        res("settings").click()
        shown("卸载方式")
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.pkg(pkg).text("卸载方式")), 4000))
        assertTrue("设置返回后列表应回到原位置", position == res("row-$fixture").visibleBounds)
        find(By.pkg(pkg).desc("清除搜索"), "清除搜索").click()
        assertTrue("清空搜索后应恢复之前的全收起状态",
            device.wait(Until.gone(By.pkg(pkg).res(java.util.regex.Pattern.compile("row-.*"))), 4000))
    }

    /** Long press selects the row. Taps toggle the mark and a tap outside clears the mode. */
    @Test fun selectionModeRowTapSelectsAndClearKeepsApps() {
        settle()
        search(fixture)
        val card = res("row-$fixture").visibleBounds
        val label = shown(fixtureLabel).visibleBounds
        val hint = res("home-selection-hint").visibleBounds
        val fold = res("toggle-fold").visibleBounds
        assertTrue("长按提示应在展开或收起按钮左侧", hint.right <= fold.left)
        assertTrue("长按提示应与展开或收起按钮同行", hint.top < fold.bottom && hint.bottom > fold.top)
        assertEquals("长按应用可选择", res("home-selection-hint").text)
        val list = res("app-list").visibleBounds
        res("row-$fixture").longClick()
        res("mark-$fixture")
        find(By.pkg(pkg).text("已选 1 个应用"), "已选数量")
        assertEquals("进入选择模式不改变卡片尺寸和位置", card, res("row-$fixture").visibleBounds)
        assertEquals("切换操作不移动文字", label, shown(fixtureLabel).visibleBounds)
        assertEquals("进入选择模式不移动长按提示", hint, res("home-selection-hint").visibleBounds)
        res("row-$fixture").click()
        assertTrue("点击已选卡片取消选中",
            device.wait(Until.gone(By.pkg(pkg).res("selection-count")), 4000))
        res("row-$fixture").click()
        find(By.pkg(pkg).text("已选 1 个应用"), "已选数量")
        val capsule = res("selection-capsule").visibleBounds
        assertTrue("浮栏两侧应显示列表", capsule.left > list.left && capsule.right < list.right)
        assertEquals("浮栏不改变列表视口", list, res("app-list").visibleBounds)
        assertEquals("选中不改变卡片尺寸和位置", card, res("row-$fixture").visibleBounds)
        res("selection-uninstall")
        assertTrue("卡片与左边缘之间需要有可点击空白", card.left - list.left > 1)
        device.click((list.left + card.left) / 2, card.centerY())
        assertTrue("取消后批量条应收起",
            device.wait(Until.gone(By.pkg(pkg).res("selection-capsule")), 4000))
        assertEquals("浮栏退出不移动列表", list, res("app-list").visibleBounds)
        assertEquals("取消后卡片保持原位", card, res("row-$fixture").visibleBounds)
    }

    @Test fun selectionModeExitClearsSelectionAndRestoresDetailTaps() {
        settle()
        search(fixture)
        res("row-$fixture").longClick()
        find(By.pkg(pkg).text("已选 1 个应用"), "已选数量")
        device.pressBack()
        assertTrue("退出选择后批量条应收起",
            device.wait(Until.gone(By.pkg(pkg).res("selection-count")), 4000))
        res("row-$fixture").click()
        shown("应用详情")
        res("detail-close").click()
        assertTrue(device.wait(Until.gone(By.pkg(pkg).text("应用详情")), 4000))
    }
}
