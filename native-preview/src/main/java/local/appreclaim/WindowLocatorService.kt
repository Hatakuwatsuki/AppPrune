package local.appreclaim

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Region
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import android.provider.Settings as AndroidSettings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityWindowInfo
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class WindowLocatorState(
    val enabled: Boolean = false,
    val foreground: List<String> = emptyList(),
    val overlayEnabled: Boolean = true
)

internal object WindowLocator {
    internal const val OVERLAY_KEY = "show_overlay"
    private val mutableState = MutableStateFlow(WindowLocatorState())
    val state: StateFlow<WindowLocatorState> = mutableState.asStateFlow()

    fun isAuthorized(context: Context): Boolean {
        val component = ComponentName(context, WindowLocatorService::class.java)
        val configured = try {
            AndroidSettings.Secure.getString(
                context.contentResolver,
                AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        } catch (_: SecurityException) {
            null
        }
        // The configured services remain enabled while Android is still binding them.
        if (configured != null) {
            return configured.splitToSequence(':').any { ComponentName.unflattenFromString(it) == component }
        }
        if (state.value.enabled) return true
        val manager = context.getSystemService(AccessibilityManager::class.java)
        return manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .orEmpty().any { ComponentName.unflattenFromString(it.id) == component }
    }

    fun observeAuthorization(context: Context): Flow<Boolean> {
        val app = context.applicationContext
        return callbackFlow {
            val resolver = app.contentResolver
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    trySend(Unit)
                }
            }
            val registered = try {
                val uri = AndroidSettings.Secure.getUriFor(AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                resolver.registerContentObserver(uri, false, observer)
                true
            } catch (_: SecurityException) {
                false
            }
            trySend(Unit)
            awaitClose {
                if (registered) resolver.unregisterContentObserver(observer)
            }
        }.conflate().map { isAuthorized(app) }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    fun setOverlayEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(OVERLAY_KEY, enabled).apply()
        syncOverlayPreference(context)
    }

    fun syncOverlayPreference(context: Context) {
        val enabled = preferences(context).getBoolean(OVERLAY_KEY, true)
        val previous = mutableState.getAndUpdate { it.copy(overlayEnabled = enabled) }
        if (previous.overlayEnabled != enabled) WindowLocatorClient.notifyStateChanged(context)
    }

    internal fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences("window_locator", Context.MODE_PRIVATE)

    internal fun publish(context: Context, connected: Boolean, packages: List<String>) {
        val previous = mutableState.getAndUpdate { it.copy(enabled = connected, foreground = packages) }
        if (previous.enabled != connected || previous.foreground != packages) {
            WindowLocatorClient.notifyStateChanged(context)
        }
    }
}

class WindowLocatorService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val overlayDelegate = lazy { LocatorOverlay(this) }
    private val overlay by overlayDelegate
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val userManager by lazy { getSystemService(UserManager::class.java) }
    private var observedPreferences: SharedPreferences? = null
    private var connected = false
    private var refreshScheduled = false
    private var readingWindows = false
    private var refreshAgain = false
    private var screenGeneration = 0
    private var defaultHomePackage: String? = null
    private var pendingOverlayPackages: List<String>? = null
    private val commitOverlayChanges = Runnable {
        val packages = pendingOverlayPackages
        pendingOverlayPackages = null
        if (packages != null && WindowLocator.state.value.foreground == packages && canShowOverlay()) {
            overlay.show(packages)
        }
    }
    private val pendingRefresh = Runnable {
        refreshScheduled = false
        refresh()
    }

    private val overlayPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == WindowLocator.OVERLAY_KEY) {
            WindowLocator.syncOverlayPreference(this)
            renderOverlay(WindowLocator.state.value.foreground, preferenceChanged = true)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!connected) return
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                clearScreen()
            } else {
                refresh()
                scheduleRefresh()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!connected) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_USER_UNLOCKED)
            }
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            connected = true
            WindowLocator.publish(this, true, emptyList())
        }
        refresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!connected) return
        if (!screenAvailable()) {
            clearScreen()
            return
        }
        // Moving our own window changes its bounds. App and focus changes still refresh while dragging.
        if (overlay.isChangingBounds && event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            event.windowChanges == AccessibilityEvent.WINDOWS_CHANGE_BOUNDS
        ) return
        scheduleRefresh()
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (connected) {
            cancelOverlayChange()
            if (overlayDelegate.isInitialized()) {
                if (canShowOverlay()) overlay.redraw() else overlay.hide()
            }
            refresh()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun disconnect() {
        if (!connected) return
        connected = false
        clearScreen()
        unregisterReceiver(screenReceiver)
        observedPreferences?.unregisterOnSharedPreferenceChangeListener(overlayPreferenceListener)
        observedPreferences = null
    }

    private fun clearScreen() {
        screenGeneration++
        mainHandler.removeCallbacks(pendingRefresh)
        refreshScheduled = false
        refreshAgain = false
        cancelOverlayChange()
        if (overlayDelegate.isInitialized()) overlay.hide()
        WindowLocator.publish(this, connected, emptyList())
    }

    private fun scheduleRefresh() {
        if (refreshScheduled) return
        refreshScheduled = true
        mainHandler.postDelayed(pendingRefresh, 48)
    }

    private fun userUnlocked(): Boolean = userManager?.isUserUnlocked == true

    private fun screenAvailable(): Boolean =
        userUnlocked() && power?.isInteractive == true && keyguard?.isKeyguardLocked == false

    private fun observePreferencesAfterUnlock() {
        if (observedPreferences != null) return
        // The service may be connected before credential-protected preferences are accessible.
        val preferences = WindowLocator.preferences(this)
        preferences.registerOnSharedPreferenceChangeListener(overlayPreferenceListener)
        observedPreferences = preferences
        WindowLocator.syncOverlayPreference(this)
    }

    private fun refresh() {
        if (!connected) return
        if (userUnlocked()) observePreferencesAfterUnlock()
        if (!screenAvailable()) {
            clearScreen()
            return
        }
        if (readingWindows) {
            refreshAgain = true
            return
        }
        val generation = screenGeneration
        readingWindows = true
        serviceScope.launch {
            try {
                // An unresponsive app's window may take time to answer the system request.
                val previousPrimary = WindowLocator.state.value.foreground.firstOrNull()
                val previousHome = defaultHomePackage
                val (packages, home) = withContext(Dispatchers.IO) {
                    val result = if (screenAvailable()) visibleApplicationPackages() else emptyList()
                    val nextPrimary = result.firstOrNull()
                    val resolvedHome = if (nextPrimary != null && nextPrimary != previousPrimary) {
                        resolveDefaultHome()
                    } else previousHome
                    result to resolvedHome
                }
                if (connected && generation == screenGeneration && screenAvailable()) {
                    defaultHomePackage = home
                    WindowLocator.publish(this@WindowLocatorService, true, packages)
                    renderOverlay(packages)
                }
            } finally {
                readingWindows = false
                if (refreshAgain) {
                    refreshAgain = false
                    if (connected) scheduleRefresh()
                }
            }
        }
    }

    private fun canShowOverlay(): Boolean =
        connected && WindowLocator.state.value.overlayEnabled && screenAvailable()

    private fun renderOverlay(packages: List<String>, preferenceChanged: Boolean = false) {
        if (!connected || !screenAvailable()) {
            cancelOverlayChange()
            if (overlayDelegate.isInitialized()) overlay.hide()
            return
        }
        if (!WindowLocator.state.value.overlayEnabled) {
            cancelOverlayChange()
            if (preferenceChanged && overlayDelegate.isInitialized()) overlay.dismiss()
            return
        }
        val visible = overlay.shownPrimaryPackage
        val primary = packages.firstOrNull()
        val settleMillis = when {
            preferenceChanged || visible == null || primary == visible -> 0L
            primary == null -> 140L
            primary == defaultHomePackage -> 280L
            else -> 0L
        }
        if (settleMillis == 0L) {
            cancelOverlayChange()
            overlay.show(packages)
        } else if (pendingOverlayPackages != packages) {
            cancelOverlayChange()
            pendingOverlayPackages = packages
            mainHandler.postDelayed(commitOverlayChanges, settleMillis)
        }
    }

    private fun cancelOverlayChange() {
        if (pendingOverlayPackages == null) return
        mainHandler.removeCallbacks(commitOverlayChanges)
        pendingOverlayPackages = null
    }

    @Suppress("DEPRECATION")
    private fun resolveDefaultHome(): String? = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            ?.takeUnless { it == "android" }
    } catch (_: SecurityException) {
        null
    }

    @Suppress("DEPRECATION")
    private fun visibleApplicationPackages(): List<String> {
        val currentWindows = windows
        val touchable = Region()
        try {
            return currentWindows
                .asSequence()
                .filter {
                    if (it.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@filter false
                    it.getRegionInScreen(touchable)
                    !touchable.isEmpty
                }
                .sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer })
                .mapNotNull { window ->
                    if (!screenAvailable()) return@mapNotNull null
                    // No descendant prefetch on versions that expose the option.
                    val root = if (Build.VERSION.SDK_INT >= 33) window.getRoot(0) else window.root
                    try {
                        root?.packageName?.toString()?.takeIf(String::isNotBlank)
                    } finally {
                        if (Build.VERSION.SDK_INT < 33) root?.recycle()
                    }
                }
                .distinct()
                .toList()
        } catch (_: SecurityException) {
            return emptyList()
        } finally {
            if (Build.VERSION.SDK_INT < 33) currentWindows.forEach { it.recycle() }
        }
    }
}

private const val OVERLAY_SIZE_DP = "overlay_size_dp"
private const val DEFAULT_SIDE_DP = 210
private const val MIN_SIDE_DP = 160
private const val MAX_SIDE_DP = 300

private class LocatorOverlay(private val context: Context) {
    private val preferences = WindowLocator.preferences(context)
    private val windowManager = requireNotNull(context.getSystemService(WindowManager::class.java))
    private val foreground get() = context.getColor(R.color.window_locator_foreground)
    private val secondary get() = context.getColor(R.color.window_locator_secondary)
    private val actionColor get() = context.getColor(R.color.window_locator_action)
    private val frontColor get() = context.getColor(R.color.window_locator_primary_marker)
    private val margin get() = dp(9)
    private val fitInsets = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(fitInsets)
        setFitInsetsIgnoringVisibility(true)
        title = "AppPrune locator"
    }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var view: LocatorCard? = null
    private var dismissal: Any? = null
    private var body: FrameLayout? = null
    private var shownPackages: List<String>? = null
    private var positioned = false
    private var viewportSize = Point()
    private var activePointer = -1
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var pendingX = 0
    private var pendingY = 0
    private var pendingSide = 0
    private var layoutScheduled = false
    private val applyLayout = Runnable {
        layoutScheduled = false
        updateLayout(pendingX, pendingY, pendingSide)
    }
    private var isDragging = false

    val isChangingBounds: Boolean
        get() = isDragging || view?.receivingScale == true

    val shownPrimaryPackage: String?
        get() = shownPackages?.firstOrNull()

    fun show(packages: List<String>, animateAppearance: Boolean = true) {
        if (view == null && !attach(animateAppearance)) return
        if (dismissal != null) {
            dismissal = null
            view?.let(::animateIn)
        }
        if (shownPackages == packages) return
        val content = body ?: return
        val switching = shownPackages != null
        shownPackages = packages
        content.animate().cancel()
        content.removeAllViews()
        when (packages.size) {
            0 -> content.addView(text(context.getString(R.string.window_locator_empty), 12f, secondary).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), 0, dp(8), 0)
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            1 -> content.addView(singlePanel(packages.single()), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            else -> content.addView(multipleRows(packages), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        content.alpha = if (switching) 0.72f else 1f
        content.translationY = if (switching) dp(4).toFloat() else 0f
        if (switching) content.animate().alpha(1f).translationY(0f)
            .setInterpolator(DecelerateInterpolator()).setDuration(160).start()
    }

    fun redraw() {
        val packages = shownPackages ?: return
        hide()
        show(packages, animateAppearance = false)
    }

    fun dismiss() {
        val card = view ?: return
        if (dismissal != null) return
        finishDrag()
        if (view !== card) return

        val token = Any()
        dismissal = token
        card.animate().cancel()
        card.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).translationY(dp(5).toFloat())
            .setInterpolator(AccelerateInterpolator()).setDuration(115).withEndAction {
                if (view === card && dismissal === token) hide()
            }.start()
    }

    fun hide() {
        val card = view ?: return
        view = null
        dismissal = null
        card.animate().cancel()
        body?.animate()?.cancel()
        card.removeCallbacks(applyLayout)
        layoutScheduled = false
        activePointer = -1
        isDragging = false
        body = null
        shownPackages = null
        try {
            windowManager.removeViewImmediate(card)
        } catch (_: IllegalArgumentException) {
            // The system can remove the service's windows during disconnect.
        }
    }

    private fun attach(animateAppearance: Boolean): Boolean {
        viewportSize = viewport()
        val savedSide = preferences.getInt(OVERLAY_SIZE_DP, DEFAULT_SIDE_DP).coerceIn(MIN_SIDE_DP, MAX_SIDE_DP)
        val side = limitSide(dp(savedSide))
        params.width = side
        params.height = side
        if (!positioned) {
            params.x = viewportSize.x - side - margin
            params.y = margin + dp(44)
        }
        params.x = constrain(params.x, viewportSize.x, side)
        params.y = constrain(params.y, viewportSize.y, side)

        val card = LocatorCard().apply {
            id = R.id.window_locator_card
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                context.getColor(R.color.window_locator_card_top),
                context.getColor(R.color.window_locator_card_middle),
                context.getColor(R.color.window_locator_card_bottom),
            )).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), context.getColor(R.color.window_locator_card_stroke))
            }
            elevation = dp(7).toFloat()
            clipToOutline = true
            isForceDarkAllowed = false
            if (animateAppearance) {
                alpha = 0f
                scaleX = 0.97f
                scaleY = 0.97f
                translationY = dp(5).toFloat()
            }
        }
        attachDragHandle(card)
        val header = LinearLayout(context).apply {
            id = R.id.window_locator_header
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        attachDragHandle(header)
        header.addView(ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(23), dp(23)).apply { marginEnd = dp(6) })
        header.addView(text(context.getString(R.string.window_locator_title), 13f, foreground).apply {
            gravity = Gravity.CENTER_VERTICAL
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        header.addView(button(context.getString(R.string.window_locator_dismiss_symbol), 19f).apply {
            contentDescription = context.getString(R.string.window_locator_dismiss)
            setOnClickListener { WindowLocator.setOverlayEnabled(context, false) }
        }, LinearLayout.LayoutParams(dp(44), MATCH_PARENT))
        card.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)))

        val content = FrameLayout(context)
        card.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
            bottomMargin = dp(8)
        })
        try {
            windowManager.addView(card, params)
        } catch (error: WindowManager.BadTokenException) {
            Log.w("AppPruneLocator", "Locator window could not be attached", error)
            return false
        } catch (error: WindowManager.InvalidDisplayException) {
            Log.w("AppPruneLocator", "Locator display unavailable", error)
            return false
        }
        view = card
        body = content
        positioned = true
        if (animateAppearance) animateIn(card)
        return true
    }

    private fun animateIn(card: View) {
        card.animate().cancel()
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setInterpolator(DecelerateInterpolator()).setDuration(150).start()
    }

    @Suppress("DEPRECATION")
    private fun singlePanel(pkg: String): View {
        val pm = context.packageManager
        val app = try {
            pm.getApplicationInfo(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val label = app?.loadLabel(pm)?.toString() ?: pkg
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(8), dp(9), dp(9))
            background = rounded(context.getColor(R.color.window_locator_panel), 13).apply {
                setStroke(dp(1), context.getColor(R.color.window_locator_panel_stroke))
            }

            val summary = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            if (app != null) {
                summary.addView(ImageView(context).apply {
                    setImageDrawable(app.loadIcon(pm))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(7) })
            }
            summary.addView(packageDetails(label, pkg, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(summary, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
            addView(Space(context), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(copyButton(label, pkg).apply {
                background = buttonBackground(context.getColor(R.color.window_locator_copy_background))
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
        }
    }

    private fun multipleRows(packages: List<String>): View {
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        packages.forEachIndexed { index, pkg ->
            list.addView(packageRow(pkg, index == 0), LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply {
                if (index > 0) topMargin = dp(4)
            })
        }
        return ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = false
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun packageRow(pkg: String, primary: Boolean): View {
        val label = applicationLabel(pkg)
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), 0, dp(2), 0)
            val rowColor = if (primary) R.color.window_locator_primary_row else R.color.window_locator_row
            background = rounded(context.getColor(rowColor), 11)
            if (primary) {
                addView(View(context).apply {
                    background = rounded(frontColor, 4)
                    contentDescription = context.getString(R.string.window_locator_primary)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                }, LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(5) })
            } else {
                addView(Space(context), LinearLayout.LayoutParams(dp(11), 1))
            }
            addView(packageDetails(label, pkg, 13f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(copyButton(label, pkg), LinearLayout.LayoutParams(dp(43), dp(44)))
        }
    }

    private fun packageDetails(label: String, pkg: String, nameSize: Float) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(label, nameSize, this@LocatorOverlay.foreground).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(text(pkg, 10f, secondary).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.MONOSPACE
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(3) })
    }

    private fun copyButton(label: String, pkg: String) =
        button(context.getString(R.string.window_locator_copy), 12f).apply {
            contentDescription = context.getString(R.string.window_locator_copy_package, label)
            setOnClickListener { copyPackage(pkg) }
        }

    @Suppress("DEPRECATION")
    private fun applicationLabel(pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun copyPackage(pkg: String) {
        val copied = try {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("AppPrune", pkg))
            clipboard != null
        } catch (_: SecurityException) {
            false
        }
        if (!copied) {
            Toast.makeText(context, R.string.window_locator_copy_failed, Toast.LENGTH_SHORT).show()
        } else if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, R.string.window_locator_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun viewport(): Point {
        val metrics = windowManager.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(fitInsets)
        return Point(bounds.width() - insets.left - insets.right, bounds.height() - insets.top - insets.bottom)
    }

    private fun limitSide(value: Int): Int {
        val maximum = minOf(viewportSize.x - margin * 2, viewportSize.y - margin * 2, dp(MAX_SIDE_DP))
            .coerceAtLeast(1)
        return value.coerceIn(minOf(dp(MIN_SIDE_DP), maximum), maximum)
    }

    private fun constrain(position: Int, length: Int, side: Int): Int {
        val padding = minOf(margin, ((length - side) / 2).coerceAtLeast(0))
        return position.coerceIn(padding, (length - side - padding).coerceAtLeast(padding))
    }

    private fun scheduleLayout(x: Int, y: Int, side: Int) {
        val card = view ?: return
        pendingX = x
        pendingY = y
        pendingSide = side
        if (!layoutScheduled) {
            layoutScheduled = true
            card.postOnAnimation(applyLayout)
        }
    }

    private fun flushLayout() {
        if (!layoutScheduled) return
        view?.removeCallbacks(applyLayout)
        applyLayout.run()
    }

    private fun updateLayout(x: Int, y: Int, side: Int) {
        val card = view ?: return
        val targetX = constrain(x, viewportSize.x, side)
        val targetY = constrain(y, viewportSize.y, side)
        if (params.x == targetX && params.y == targetY && params.width == side) return
        params.x = targetX
        params.y = targetY
        params.width = side
        params.height = side
        try {
            windowManager.updateViewLayout(card, params)
        } catch (_: IllegalArgumentException) {
            hide()
        }
    }

    private inner class LocatorCard : LinearLayout(this@LocatorOverlay.context) {
        var receivingScale = false
            private set

        private var sideAtStart = 0
        private var size = 0f
        private var windowXAtStart = 0
        private var windowYAtStart = 0
        private var focusX = 0f
        private var focusY = 0f
        private val detector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!receivingScale) return false
                sideAtStart = params.width
                size = sideAtStart.toFloat()
                windowXAtStart = params.x
                windowYAtStart = params.y
                focusX = (detector.focusX / sideAtStart).coerceIn(0f, 1f)
                focusY = (detector.focusY / sideAtStart).coerceIn(0f, 1f)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val candidate = size * detector.scaleFactor
                if (!candidate.isFinite()) return false
                val target = limitSide(candidate.roundToInt())
                // Keep subpixels until the accumulated gesture reaches the next window size.
                size = if (target == candidate.roundToInt()) candidate else target.toFloat()
                val offset = sideAtStart - target
                scheduleLayout(
                    windowXAtStart + (offset * focusX).roundToInt(),
                    windowYAtStart + (offset * focusY).roundToInt(),
                    target,
                )
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (view !== this@LocatorCard) return
                flushLayout()
                if (params.width != sideAtStart) {
                    val sideDp = (params.width / resources.displayMetrics.density).roundToInt()
                    preferences.edit().putInt(OVERLAY_SIZE_DP, sideDp.coerceIn(MIN_SIDE_DP, MAX_SIDE_DP)).apply()
                }
            }
        }).apply {
            isQuickScaleEnabled = false
            isStylusScaleEnabled = false
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (dismissal != null) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) receivingScale = false
            if (!receivingScale && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN &&
                event.pointerCount == 2 && (0 until event.pointerCount).all {
                    event.getX(it) >= 0f && event.getX(it) < width &&
                        event.getY(it) >= 0f && event.getY(it) < height
                }
            ) {
                // Cancel a pending tap or drag before both pointers control the window.
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
                finishDrag()
                receivingScale = true
            }
            detector.onTouchEvent(event)
            if (!receivingScale) return super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                receivingScale = false
            }
            return true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragHandle(handle: View) {
        handle.setOnTouchListener { _, event ->
            if (dismissal != null) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointer = event.getPointerId(0)
                    downX = event.getRawX(0)
                    downY = event.getRawY(0)
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(activePointer)
                    if (index >= 0) {
                        val dx = event.getRawX(index) - downX
                        val dy = event.getRawY(index) - downY
                        isDragging = isDragging || abs(dx) > slop || abs(dy) > slop
                        if (isDragging) {
                            scheduleLayout(startX + dx.roundToInt(), startY + dy.roundToInt(), params.width)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointer) finishDrag()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    finishDrag()
                    true
                }
                else -> true
            }
        }
    }

    private fun finishDrag() {
        flushLayout()
        activePointer = -1
        isDragging = false
    }

    private fun dp(value: Int): Int = (context.resources.displayMetrics.density * value).roundToInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = size
        includeFontPadding = false
        setTextColor(color)
    }

    private fun buttonBackground(color: Int) =
        RippleDrawable(
            ColorStateList.valueOf(context.getColor(R.color.window_locator_ripple)),
            rounded(color, 8),
            rounded(-1, 8),
        )

    private fun button(value: String, size: Float) = text(value, size, actionColor).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isFocusable = true
        background = buttonBackground(0x00000000)
    }
}
