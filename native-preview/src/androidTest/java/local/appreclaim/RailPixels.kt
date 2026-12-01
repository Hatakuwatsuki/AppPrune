package local.appreclaim

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Window
import kotlin.math.abs

// Sample the composited window. Layout and accessibility can already describe
// the next frame while the screen still shows the previous one.
internal class RailPixels(private val window: Window, private val list: Rect, rail: Rect, thumbCenterX: Int) {
    data class Frame(val ms: Long, val centerY: Int, val content: Int)
    private val thread = HandlerThread("Rail pixel samples").apply { start() }
    private val handler = Handler(thread.looper)
    private val image = Bitmap.createBitmap(list.width() / 3, list.height() / 3, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(image.width * image.height)
    private val thumbX = (thumbCenterX - list.left) / 3
    private val backgroundX = (rail.right - 5 - list.left) / 3
    private val scanStart = (rail.top - list.top) / 3
    private val scanEnd = ((rail.bottom - list.top) / 3).coerceAtMost(image.height)
    private val captured = mutableListOf<Frame>()
    @Volatile private var active = true

    fun start() { handler.post(::copy) }
    private fun copy() {
        if (!active) return
        PixelCopy.request(window, list, image, { result ->
            if (result == PixelCopy.SUCCESS) {
                image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                var first = -1
                var last = -1
                for (y in scanStart until scanEnd) {
                    val row = y * image.width
                    val a = pixels[row + thumbX]
                    val b = pixels[row + backgroundX]
                    if (abs(Color.red(a)-Color.red(b)) + abs(Color.green(a)-Color.green(b)) +
                        abs(Color.blue(a)-Color.blue(b)) > 90) {
                        if (first < 0) first = y
                        last = y
                    }
                }
                if (first >= 0 && last - first >= 5) {
                    var signature = 1
                    // Text and card edges. Exclude the clock, icons, readout and rail.
                    for (y in 2 until image.height - 2 step 2) {
                        for (x in image.width / 3 until image.width * 3 / 5 step 3) {
                            signature = 31 * signature + pixels[y * image.width + x]
                        }
                    }
                    captured.add(Frame(SystemClock.uptimeMillis(), list.top + (first+last+1)*3/2, signature))
                }
            }
            if (active) handler.postDelayed(::copy, 5)
        }, handler)
    }

    fun finish(): List<Frame> {
        active = false
        thread.quitSafely()
        thread.join()
        return captured.toList()
    }
}
