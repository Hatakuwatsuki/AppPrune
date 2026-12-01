@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package local.appreclaim

import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun View.composeRoot(): RootForTest? {
    if (this is RootForTest) return this
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).composeRoot()?.let { return it }
    return null
}
internal fun SemanticsNode.tagged(tag: String): SemanticsNode? {
    if (config.getOrNull(SemanticsProperties.TestTag) == tag) return this
    for (child in children) child.tagged(tag)?.let { return it }
    return null
}

@RunWith(AndroidJUnit4::class)
class FastScrollDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(inst)
    private val pkg = "local.appreclaim"

    private fun waitFor(check: () -> Boolean) {
        val limit = SystemClock.uptimeMillis() + 4000
        while (!check()) {
            check(SystemClock.uptimeMillis() < limit) { "等待布局超时" }
            SystemClock.sleep(12)
        }
    }

    private fun touch(action: Int, x: Int, y: Int, down: Long, sync: Boolean = true): Long {
        val time = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(down, time, action, x.toFloat(), y.toFloat(), 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { assertTrue(inst.uiAutomation.injectInputEvent(event, sync)) } finally { event.recycle() }
        return time
    }

    private fun thumbLength(image: Bitmap, rail: Rect, thumbX: Int): Int {
        var top = -1
        var bottom = -1
        for (y in rail.top until rail.bottom) {
            val fill = image.getPixel(thumbX, y)
            val background = image.getPixel(rail.right - 2, y)
            val contrast = abs(Color.red(fill) - Color.red(background)) +
                abs(Color.green(fill) - Color.green(background)) + abs(Color.blue(fill) - Color.blue(background))
            if (contrast > 90) {
                if (top == -1) top = y
                bottom = y
            }
        }
        return if (top < 0) 0 else bottom - top + 1
    }

    private fun checkGripPixels(rail: Rect, thumbX: Int, minLength: Int, fileName: String?) {
        val deadline = SystemClock.uptimeMillis() + 900
        while (true) {
            val pressed = checkNotNull(inst.uiAutomation.takeScreenshot())
            try {
                val length = thumbLength(pressed, rail, thumbX)
                if (length >= minLength) {
                    if (fileName != null) saveFrame(pressed, fileName)
                    return
                }
                assertTrue("按住后滑块还没有拉长 $length/$minLength", SystemClock.uptimeMillis() < deadline)
            } finally {
                pressed.recycle()
            }
        }
    }

    private fun saveWindow(name: String) {
        val image = checkNotNull(inst.uiAutomation.takeScreenshot())
        try { saveFrame(image, name) } finally { image.recycle() }
    }

    private fun saveFrame(image: Bitmap, name: String) {
        File(inst.targetContext.getExternalFilesDir(null), name).outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private data class Sample(val time: Long, val y: Int, val list: Float)
    private data class Input(val time: Long, val action: Int, val y: Int)
    @Test fun expanded() = runCase("expanded")
    @Test fun searchResults() = runCase("search")

    @Test fun shortListsUseOrdinaryScrollingWithoutFastControl() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setTurnScreenOn(true)
                it.setShowWhenLocked(true)
                it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            device.wakeUp()
            fun obj(tag: String) = checkNotNull(device.wait(Until.findObject(By.pkg(pkg).res(tag)), 6000)) { tag }

            val context = inst.targetContext
            val expand = context.getString(R.string.expand)
            val collapse = context.getString(R.string.collapse)
            val railSelector = By.pkg(pkg).res("list-scroll-rail")
            obj("app-count")
            fun hasLabel(label: String) = device.hasObject(By.pkg(pkg).text(label))
            if (hasLabel(expand)) obj("toggle-fold").click()
            obj("list-scroll-rail")
            waitFor { hasLabel(collapse) }
            obj("toggle-fold").click()
            assertTrue("全部收起后不应保留快滚", device.wait(Until.gone(railSelector), 3000))
            waitFor { hasLabel(expand) }

            lateinit var tree: RootForTest
            scenario.onActivity { tree = checkNotNull(it.window.decorView.composeRoot()) }
            fun listNode() = checkNotNull(tree.semanticsOwner.unmergedRootSemanticsNode.tagged("app-list"))
            fun offset(): Float {
                var value = 0f
                inst.runOnMainSync { value = listNode().config[SemanticsProperties.VerticalScrollAxisRange].value() }
                return value
            }
            fun goToTop() {
                inst.runOnMainSync {
                    listNode().config.getOrNull(SemanticsActions.CustomActions)
                        ?.firstOrNull { it.label == context.getString(R.string.list_top) }?.action()
                }
                obj("app-search")
                waitFor { offset() == 0f }
            }
            val listBounds = obj("app-list").visibleBounds
            val density = context.resources.displayMetrics.density
            val edgeX = listBounds.right - (12 * density).roundToInt()
            val startY = listBounds.top + listBounds.height() * 3 / 4
            val endY = listBounds.top + listBounds.height() / 4
            // Wait for the fold transition before comparing offsets.
            SystemClock.sleep(350)
            val beforeTap = offset()
            assertTrue(device.click(edgeX, startY))
            assertEquals("边缘点按不应跳到列表末尾", beforeTap, offset(), 0f)
            assertTrue(device.swipe(edgeX, startY, edgeX, endY, 27))
            waitFor { offset() > beforeTap }
            assertFalse("短列表普通滑动时出现了快滚", device.hasObject(railSelector))
            saveWindow("rail-collapsed.png")

            goToTop()
            val system = context.getString(R.string.filter_system)
            checkNotNull(device.wait(Until.findObject(By.pkg(pkg).text(system)), 3000)).click()
            waitFor { hasLabel(expand) }
            assertTrue("系统应用收起后不应显示快滚", device.wait(Until.gone(railSelector), 2000))
            device.swipe(edgeX, startY, edgeX, endY, 27)
            assertFalse("少量系统应用滑动时出现了快滚", device.hasObject(railSelector))
            saveWindow("rail-system-collapsed.png")

            goToTop()
            checkNotNull(device.wait(Until.findObject(By.pkg(pkg).text(context.getString(R.string.filter_all))), 3000)).click()
            val field = checkNotNull(device.wait(Until.findObject(By.pkg(pkg).clazz("android.widget.EditText")), 6000))
            field.click()
            field.text = "local.appreclaim.fixture"
            try {
                obj("row-local.appreclaim.fixture")
            } catch (error: IllegalStateException) {
                saveWindow("rail-fitting-search-failure.png")
                throw error
            }
            scenario.onActivity {
                WindowCompat.getInsetsController(it.window, it.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
            obj("row-local.appreclaim.fixture")
            assertFalse("一屏内的搜索结果不应出现快滚", device.hasObject(railSelector))
            saveWindow("rail-fitting-search.png")
        }
    }

    private fun runCase(mode: String) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setTurnScreenOn(true)
                it.setShowWhenLocked(true)
                it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            device.wakeUp()
            fun obj(tag: String) = device.wait(Until.findObject(By.pkg(pkg).res(tag)), 6000)
                ?: error("Missing $tag")
            obj("app-count")
            val toggle = obj("toggle-fold")
            val folded = device.hasObject(By.pkg(pkg).text("展开"))
            if (folded) toggle.click()
            assertTrue(device.wait(Until.hasObject(By.pkg(pkg).text("收起")), 4000))
            if (mode == "search") {
                obj("app-search").click()
                obj("app-search").text = "provider"
                device.pressBack()
                assertTrue(device.wait(Until.hasObject(By.pkg(pkg).desc("清除搜索")), 4000))
            }
            SystemClock.sleep(500)
            val rail = obj("list-scroll-rail").visibleBounds
            val listBox = obj("app-list").visibleBounds
            val handle = obj("list-scroll-handle").visibleBounds
            val travel = rail.height() - handle.height()
            val top = rail.top + handle.height() / 2
            val bottom = top + travel
            val density = inst.targetContext.resources.displayMetrics.density
            assertTrue(rail.width() >= (48 * density).roundToInt() - 1)
            assertTrue(rail.height() > listBox.height() * .75 && rail.top > listBox.top && rail.bottom < listBox.bottom)
            assertTrue("滑块应约 6 dp 宽", abs(handle.width() - 6 * density) <= 1.5f)
            val slotDp = handle.height() / density
            assertTrue("中等与长列表的滑块长度应有区分",
                if (mode == "search") slotDp in 65f..79f else slotDp in 57f..63f)
            val searchBox = obj("app-search").visibleBounds
            assertTrue("滑块与控件之间没有空隙", handle.left - searchBox.right >= 5 * density)
            assertTrue("滑块与屏幕边缘之间没有空隙", rail.right - handle.right >= 5 * density)
            assertTrue("搜索框两侧留白不对称", abs((searchBox.left - listBox.left) - (listBox.right - searchBox.right)) <= 2)
            val x = rail.left + (4 * density).roundToInt()
            lateinit var tree: RootForTest
            lateinit var decor: View
            scenario.onActivity { decor = it.window.decorView; tree = checkNotNull(decor.composeRoot()) }
            fun node(tag: String) = checkNotNull(tree.semanticsOwner.unmergedRootSemanticsNode.tagged(tag)) { tag }
            lateinit var list: SemanticsNode
            lateinit var knob: SemanticsNode
            scenario.onActivity { list = node("app-list"); knob = node("list-scroll-handle") }
            fun sample(): Sample {
                val bounds = knob.boundsInWindow
                return Sample(SystemClock.uptimeMillis(), bounds.center.y.roundToInt(),
                    list.config[SemanticsProperties.VerticalScrollAxisRange].value())
            }
            fun read(): Sample {
                lateinit var value: Sample
                inst.runOnMainSync { value = sample() }
                return value
            }
            fun reference(label: String, marker: String): Sample {
                inst.runOnMainSync {
                    assertTrue(list.config[SemanticsActions.CustomActions].single { it.label == label }.action())
                }
                obj(marker)
                device.waitForIdle()
                return read()
            }
            val last = reference(inst.targetContext.getString(R.string.list_bottom), "app-footer")
            val edge = SystemClock.uptimeMillis()
            try {
                touch(MotionEvent.ACTION_DOWN, rail.right - 4, bottom, edge)
                SystemClock.sleep(170)
                saveWindow("rail-$mode-endpoint.png")
                val visibleEnd = read()
                assertEquals("点按末尾改变了实际列表末尾 $last $visibleEnd", last.list, visibleEnd.list, 0f)
                assertTrue("可见滑块的末尾位置 $visibleEnd vs $bottom", abs(visibleEnd.y - bottom) <= 2)
            } finally {
                touch(MotionEvent.ACTION_UP, rail.right - 4, bottom, edge)
            }
            val first = reference(inst.targetContext.getString(R.string.list_top), "app-search")
            assertTrue("列表无可测行程 $first $last", first.list < last.list)
            fun isThumbShown(): Boolean {
                var shown = false
                inst.runOnMainSync {
                    shown = node("list-scroll-handle").config.getOrNull(SemanticsProperties.ContentDescription) != null
                }
                return shown
            }
            waitFor { !isThumbShown() }
            if (mode == "expanded") {
                waitFor {
                    val image = checkNotNull(inst.uiAutomation.takeScreenshot())
                    try {
                        val hidden = thumbLength(image, rail, handle.centerX()) == 0
                        if (hidden) saveFrame(image, "rail-idle.png")
                        hidden
                    } finally {
                        image.recycle()
                    }
                }
            }
            device.swipe(listBox.centerX(), listBox.centerY(), listBox.centerX(), listBox.centerY()-listBox.height()/4, 26)
            waitFor { read().list > first.list && isThumbShown() }
            reference(inst.targetContext.getString(R.string.list_top), "app-search")

            val frames = mutableListOf<Sample>()
            val inputs = mutableListOf<Input>()
            lateinit var capture: RailPixels
            lateinit var rendered: List<RailPixels.Frame>
            scenario.onActivity { capture = RailPixels(it.window, listBox, rail, handle.centerX()) }
            capture.start()
            val listener = ViewTreeObserver.OnDrawListener { frames.add(sample()) }
            inst.runOnMainSync { decor.viewTreeObserver.addOnDrawListener(listener) }
            try {
                repeat(2) { cycle ->
                    var y = if (cycle == 0) top else bottom
                    if (cycle == 0) {
                        // The outer margin can wake the thumb while the list is idle.
                        val reveal = SystemClock.uptimeMillis()
                        touch(MotionEvent.ACTION_DOWN, rail.right - 4, y, reveal)
                        SystemClock.sleep(90)
                        touch(MotionEvent.ACTION_UP, rail.right - 4, y, reveal)
                        waitFor { isThumbShown() }
                        SystemClock.sleep(150)
                    }
                    var moveInward = false
                    val down = SystemClock.uptimeMillis()
                    fun send(action: Int, dest: Int, sync: Boolean = true) {
                        val fingerX = when {
                            cycle == 1 -> rail.right - 2
                            moveInward -> x - rail.width() / 2
                            else -> x
                        }
                        inputs.add(Input(touch(action, fingerX, dest, down, sync), action, dest))
                        y = dest
                    }
                    if (cycle == 0) {
                        val visible = checkNotNull(inst.uiAutomation.takeScreenshot())
                        try {
                            val length = thumbLength(visible, rail, handle.centerX())
                            assertTrue("松开时滑块应比抓取槽短约 6 dp",
                                handle.height() - length in (5 * density).roundToInt()..(8 * density).roundToInt())
                            saveFrame(visible, "rail-$mode-visible.png")
                        } finally {
                            visible.recycle()
                        }
                    }
                    send(MotionEvent.ACTION_DOWN, y)
                    lateinit var landing: Sample
                    try {
                        if (cycle == 0) {
                            // A touch over list content stays available to controls until it moves vertically.
                            assertEquals(first.list, read().list, 0f)
                            send(MotionEvent.ACTION_MOVE, y + (14 * density).roundToInt())
                        }
                        val grabbedText = inst.targetContext.getString(R.string.scroll_grabbed)
                        waitFor {
                            var grabbed = false
                            inst.runOnMainSync {
                                val node = node("list-scroll-handle")
                                grabbed = node.config.getOrNull(SemanticsProperties.StateDescription) == grabbedText
                                if (grabbed) {
                                    assertTrue("按住时滑块被加宽了", abs(node.boundsInWindow.width - handle.width()) <= 1f)
                                    assertNull(tree.semanticsOwner.unmergedRootSemanticsNode.tagged("list-scroll-readout"))
                                }
                            }
                            grabbed && abs(read().y - y) <= 3
                        }
                        checkGripPixels(rail, handle.centerX(), handle.height() - (2 * density).roundToInt(),
                            fileName = if (cycle == 0) "rail-$mode-grab.png" else null)
                        moveInward = true
                        fun tracked(dest: Int): Sample {
                            send(MotionEvent.ACTION_MOVE, dest)
                            waitFor { abs(read().y - dest.coerceIn(top,bottom)) <= 3 }
                            return read()
                        }
                        val end = if (cycle == 0) bottom else top
                        val dir = if (cycle == 0) 1 else -1
                        val start = read()
                        val fine = tracked(y + dir * (travel / 45).coerceAtLeast(4))
                        assertTrue("微调时只有滑块移动", (fine.list - start.list) * dir > 0)
                        // Stream inputs without waiting for rendering; include a quick reversal.
                        val origin = y
                        for (i in 1..20) {
                            send(MotionEvent.ACTION_MOVE, origin + dir * travel * i / 40, false)
                            SystemClock.sleep(12)
                        }
                        for (i in 1..5) {
                            send(MotionEvent.ACTION_MOVE, y - dir * travel / 30, false)
                            SystemClock.sleep(12)
                        }
                        val at = tracked(end)
                        assertEquals("列表端点与无障碍基准不同", if (dir > 0) last.list else first.list, at.list, 0f)
                        send(MotionEvent.ACTION_MOVE, end + dir * handle.height()/2)
                        // Reverse immediately after overshooting the physical endpoint.
                        val reverseY = y - dir * travel / 40
                        send(MotionEvent.ACTION_MOVE, reverseY)
                        waitFor { (at.y - read().y) * dir > 2 }
                        val reversed = read()
                        assertTrue("贴边反向时列表停住", (at.list - reversed.list) * dir > 0)
                        SystemClock.sleep(220)
                        val paused = read()
                        assertEquals("停顿漂移", reversed.list, paused.list, 0f)
                        assertEquals(reversed.y, paused.y)
                        if (cycle == 0) {
                            send(MotionEvent.ACTION_MOVE, bottom + handle.height()/2)
                            waitFor { read().list == last.list }
                        }
                        landing = read()
                    } finally {
                        send(MotionEvent.ACTION_UP, y)
                    }
                    val released = read()
                    SystemClock.sleep(230)
                    val idle = read()
                    assertEquals("松手改变了抓取中的落点", landing.list, idle.list, 0f)
                    assertEquals("松手改变了滑块落点", landing.y, idle.y)
                    assertEquals("松手列表漂移", released.list, idle.list, 0f)
                    assertEquals("松手滑块漂移", released.y, idle.y)
                }
            } finally {
                inst.runOnMainSync { decor.viewTreeObserver.removeOnDrawListener(listener) }
                rendered = capture.finish()
                val file = File(inst.targetContext.getExternalFilesDir(null), "rail-$mode.csv")
                file.bufferedWriter().use { out ->
                    out.appendLine("kind,uptime_ms,y_px,list_axis_or_pixel_hash")
                    frames.forEach { out.appendLine("draw,${it.time},${it.y},${it.list}") }
                    inputs.forEach { out.appendLine("input-${it.action},${it.time},${it.y},") }
                    rendered.forEach { out.appendLine("pixels,${it.ms},${it.centerY},${it.content}") }
                }
            }
            val moving = rendered.zipWithNext().filter { (a,b) -> abs(a.centerY-b.centerY) > 4 }
            assertTrue("没有捕获足够的移动帧 ${moving.size}", moving.size >= 12)
            assertTrue("同一屏幕采样中滑块动而卡片未动 ${moving.filter { (a,b) -> a.content == b.content }}",
                moving.all { (a,b) -> a.content != b.content })
        }
    }
}
