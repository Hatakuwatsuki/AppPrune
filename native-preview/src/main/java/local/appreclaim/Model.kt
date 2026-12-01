package local.appreclaim

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import java.util.Locale

data class InstalledApp(
    val label: String,
    val pkg: String,
    val versionName: String,
    val versionCode: Long,
    val system: Boolean,
    val updated: Boolean,
    val firstInstall: Long,
    val lastUpdate: Long,
    val enabled: Boolean = true,
    @get:StringRes val protectionReason: Int? = null,
    val sourceUser: UserHandle? = null,
)

enum class Tier { CRITICAL, SYSTEM, USER }

object UserScope {
    fun isOwner(): Boolean = current() == UserHandle.getUserHandleForUid(0)
    internal fun current(): UserHandle = Process.myUserHandle()
}

internal data class ProtectedRoles(
    val reasons: Map<String, Int>,
    // Resolved roles must also be visible in the package inventory for this user.
    val resolvedPackages: Set<String>,
    val reliable: Boolean,
)

object Protection {
    private val critical = setOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.shell",
        "com.android.phone", "com.android.networkstack", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller", "com.android.packageinstaller",
        "com.google.android.packageinstaller", "com.android.providers.settings",
        "com.android.launcher3", "com.android.launcher", "com.miui.home",
        "com.miui.securitycenter", "com.miui.packageinstaller", "com.miui.securityadd",
        "com.miui.guardprovider", "com.xiaomi.account", "com.xiaomi.finddevice",
    )

    fun tier(app: InstalledApp, self: String): Tier = when {
        app.pkg == self || app.pkg in critical || app.protectionReason != null -> Tier.CRITICAL
        app.system -> Tier.SYSTEM
        else -> Tier.USER
    }

    @StringRes
    fun reason(app: InstalledApp): Int = app.protectionReason ?: when {
        app.pkg == "android" -> R.string.protected_android
        app.pkg.endsWith("systemui") -> R.string.protected_system_ui
        app.pkg.endsWith("settings") -> R.string.protected_settings
        app.pkg.contains("permissioncontroller") -> R.string.protected_permissions
        app.pkg.contains("packageinstaller") -> R.string.protected_installer
        else -> R.string.protected_core
    }

    @Suppress("DEPRECATION")
    internal fun roles(context: Context): ProtectedRoles {
        val pm = context.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val reasons = linkedMapOf(context.packageName to R.string.protected_self)
        val resolved = mutableSetOf<String>()
        var reliable = true

        try {
            val candidates = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                .mapNotNull { it.activityInfo?.packageName }
                .filter { it != "android" }.toSet()
            // ResolverActivity belongs to android when the user has no current default.
            val home = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName?.takeUnless { it == "android" }
            if (home != null) {
                reasons[home] = R.string.protected_home
                resolved += home
            } else {
                for (candidate in candidates) reasons[candidate] = R.string.protected_home_choice
                if (candidates.isEmpty()) reliable = false
            }
        } catch (_: RuntimeException) {
            reliable = false
        }

        try {
            val manager = context.getSystemService(InputMethodManager::class.java)
            val selected = if (Build.VERSION.SDK_INT >= 34) {
                manager?.currentInputMethodInfo?.packageName
            } else {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                    ?.let(ComponentName::unflattenFromString)?.packageName
            }
            if (selected != null) {
                reasons.putIfAbsent(selected, R.string.protected_ime)
                resolved += selected
            } else if (manager != null) {
                for (method in manager.enabledInputMethodList) {
                    reasons.putIfAbsent(method.packageName, R.string.protected_ime_enabled)
                }
            } else if (pm.hasSystemFeature(PackageManager.FEATURE_INPUT_METHODS)) {
                reliable = false
            }
        } catch (_: RuntimeException) {
            reliable = false
        }
        return ProtectedRoles(reasons, resolved, reliable)
    }

    /** Re-read the current user's installation and roles after the user confirms. */
    @StringRes
    fun rejection(context: Context, app: InstalledApp): Int? {
        if (app.sourceUser != UserScope.current()) return R.string.uninstall_app_space_changed
        if (!isAppPackage(app.pkg)) return R.string.uninstall_bad_package
        if (tier(app, context.packageName) == Tier.CRITICAL) return reason(app)
        if (Visibility.explicitlyRestricted(context)) return R.string.uninstall_list_access_missing
        val current = roles(context)
        val latest = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(app.pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: PackageManager.NameNotFoundException) {
            return R.string.uninstall_app_missing
        } catch (_: RuntimeException) {
            return R.string.uninstall_app_check_failed
        }
        // At this point all android-dependent reads are complete. Verify the immutable
        // selection against the fresh observation before invoking any uninstall path.
        return rejectionAfterRefresh(
            app,
            current,
            latest.applicationInfo != null && latest.packageName == app.pkg,
            latest.firstInstallTime,
            latest.longVersionCode,
            latest.lastUpdateTime,
        )
    }
}

private val androidPackageName = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")

internal fun isAppPackage(pkg: String): Boolean = androidPackageName.matches(pkg)

@StringRes
internal fun rejectionAfterRefresh(
    selected: InstalledApp,
    roles: ProtectedRoles,
    found: Boolean,
    firstInstall: Long,
    versionCode: Long,
    lastUpdate: Long,
): Int? = when {
    selected.pkg in roles.reasons -> roles.reasons.getValue(selected.pkg)
    !roles.reliable -> R.string.uninstall_role_check_failed
    !found -> R.string.uninstall_app_missing
    firstInstall != selected.firstInstall || versionCode != selected.versionCode ||
        lastUpdate != selected.lastUpdate -> R.string.uninstall_app_changed
    else -> null
}

enum class CatalogState { AVAILABLE, EMPTY, RESTRICTED, FAILED }

data class AppCatalogRead(val apps: List<InstalledApp>, val state: CatalogState)

internal fun classifyCatalog(visible: Set<String>?, expected: Set<String>, restricted: Boolean): CatalogState = when {
    visible == null -> CatalogState.FAILED
    restricted || !visible.containsAll(expected) -> CatalogState.RESTRICTED
    visible.isEmpty() -> CatalogState.EMPTY
    else -> CatalogState.AVAILABLE
}

object Apps {
    @Suppress("DEPRECATION")
    fun read(context: Context): AppCatalogRead {
        val pm = context.packageManager
        val restricted = Visibility.explicitlyRestricted(context)
        val inventory = try {
            pm.getInstalledPackages(0)
        } catch (_: SecurityException) {
            return AppCatalogRead(emptyList(), CatalogState.RESTRICTED)
        } catch (_: RuntimeException) {
            return AppCatalogRead(emptyList(), CatalogState.FAILED)
        }
        val roles = Protection.roles(context)
        val user = UserScope.current()
        val collator = java.text.Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
        val apps = inventory.mapNotNull { installed(pm, it, roles, user) }
            .sortedWith(compareBy<InstalledApp> { it.system }.thenComparator { a, b -> collator.compare(a.label, b.label) })
        val visible = apps.mapTo(mutableSetOf(), InstalledApp::pkg)
        val expected = if (visible.isEmpty()) emptySet() else roles.resolvedPackages + context.packageName
        return AppCatalogRead(apps, classifyCatalog(visible, expected, restricted))
    }

    private fun installed(
        pm: PackageManager,
        info: PackageInfo,
        roles: ProtectedRoles,
        user: UserHandle,
    ): InstalledApp? {
        val ai = info.applicationInfo ?: return null
        val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName)
        return InstalledApp(
            label = label,
            pkg = ai.packageName,
            versionName = info.versionName.orEmpty(),
            versionCode = info.longVersionCode,
            system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            updated = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
            firstInstall = info.firstInstallTime,
            lastUpdate = info.lastUpdateTime,
            enabled = ai.enabled,
            protectionReason = roles.reasons[ai.packageName],
            sourceUser = user,
        )
    }

    /** Includes flags and roles that can change without replacing an APK. */
    fun signature(list: List<InstalledApp>): String = buildString(list.size * 64) {
        for (app in list.sortedBy { it.pkg }) {
            append(app.pkg).append(':').append(app.versionCode).append(':').append(app.firstInstall)
                .append(':').append(app.lastUpdate).append(':').append(app.enabled)
                .append(':').append(app.protectionReason ?: 0).append(';')
        }
    }
}

/** Fine-grained type used to build categories for user apps. */
private enum class Fine(val title: String) {
    SOCIAL("社交与通讯"), MEDIA("影音娱乐"), GAME("游戏"), PHOTO("摄影与图片"),
    SHOP("购物与支付"), TRAVEL("出行与地图"), FINANCE("金融理财"), OFFICE("办公与学习"),
    NEWS("新闻与阅读"), LIFE("生活服务"), TOOLS("工具与效率"), DEV("开发与调试"), OTHER("其他"),
}

private val rules: List<Pair<Fine, List<String>>> = listOf(
    Fine.SOCIAL to listOf("wechat", "tencent.mm", "qq", "tim", "telegram", "whatsapp", "discord", "dingtalk", "feishu", "lark", "weibo", "soul", "momo", "club", "chat", "mail", "message", "微信", "聊天", "邮件", "短信"),
    Fine.GAME to listOf("game", "mihoyo", "supercell", "tencent.tmgp", "netease.gp", "bilibili.game", "游戏", "王者", "和平精英", "原神", "崩坏"),
    Fine.MEDIA to listOf("bili", "iqiyi", "qiyi", "youku", "tencentvideo", "qqlive", "music", "kugou", "kuwo", "douyin", "kuaishou", "youtube", "spotify", "netflix", "podcast", "video", "player", "audio", "音乐", "视频", "影视", "直播", "播放"),
    Fine.PHOTO to listOf("camera", "gallery", "photo", "album", "pic", "image", "meitu", "beauty", "screenshot", "相机", "相册", "图片", "修图", "美图", "截图"),
    Fine.SHOP to listOf("taobao", "tmall", "jd.", "jingdong", "pinduoduo", "pdd", "alipay", "wallet", "pay", "shop", "mall", "amazon", "ebay", "支付", "购物", "商城", "淘宝", "京东", "拼多多"),
    Fine.TRAVEL to listOf("map", "amap", "baidumap", "didi", "uber", "taxi", "metro", "railway", "12306", "trip", "travel", "flight", "导航", "地图", "出行", "打车", "公交", "地铁", "机票", "火车"),
    Fine.FINANCE to listOf("bank", "finance", "stock", "securities", "fund", "insurance", "broker", "银行", "证券", "基金", "保险", "理财", "股票"),
    Fine.OFFICE to listOf("office", "wps", "word", "excel", "powerpoint", "pdf", "notion", "evernote", "note", "docs", "drive", "study", "edu", "class", "dictionary", "translate", "办公", "笔记", "学习", "课堂", "词典", "翻译", "文档"),
    Fine.NEWS to listOf("news", "reader", "read", "zhihu", "toutiao", "novel", "comic", "book", "kindle", "新闻", "阅读", "小说", "漫画", "知乎", "头条"),
    Fine.LIFE to listOf("meituan", "eleme", "waimai", "food", "weather", "calendar", "health", "fitness", "sport", "run", "courier", "express", "外卖", "天气", "日历", "健康", "运动", "快递", "生活"),
    Fine.DEV to listOf("adb", "terminal", "shell", "developer", "debug", "logcat", "xposed", "magisk", "kernelsu", "apktool", "开发", "调试", "终端"),
    Fine.TOOLS to listOf("file", "clean", "browser", "input", "keyboard", "backup", "tool", "manager", "launcher", "vpn", "proxy", "settings", "文件", "清理", "浏览器", "输入法", "备份", "工具", "管理", "桌面", "加速"),
)

// English keys match complete words/package components, not arbitrary substrings.
// Chinese labels do not have word separators, so their keys match within the label.
private val wordSeparators = Regex("[^a-z0-9]+")

private class Matcher(app: InstalledApp) {
    private val pkg = app.pkg.lowercase(Locale.ROOT)
    private val label = app.label.lowercase(Locale.ROOT)
    private val parts = (pkg + " " + label).split(wordSeparators).toSet()

    fun matches(key: String): Boolean {
        if (key.any { it.code > 127 }) return label.contains(key)
        if ('.' in key) {
            val pattern = key.trim('.')
            return pkg == pattern || pkg.startsWith("$pattern.") ||
                pkg.endsWith(".$pattern") || pkg.contains(".$pattern.")
        }
        return key in parts
    }
}

private fun packageIs(pkg: String, prefix: String): Boolean =
    pkg == prefix || pkg.startsWith("$prefix.")

private fun fineOf(app: InstalledApp): Fine {
    val pkg = app.pkg.lowercase(Locale.ROOT)
    // These familiar apps have names shared with another category or no useful keyword.
    if (packageIs(pkg, "com.tencent.wework")) return Fine.OFFICE
    if (packageIs(pkg, "com.android.chrome") || packageIs(pkg, "com.google.android.apps.chrome")) return Fine.TOOLS
    val matcher = Matcher(app)
    for ((fine, keys) in rules) if (keys.any { matcher.matches(it) }) return fine
    return Fine.OTHER
}

/** Number of user apps decides how detailed the categories are. */
fun categoryLevel(count: Int): Int = when {
    count <= 10 -> 0
    count <= 30 -> 1
    count <= 80 -> 2
    count <= 200 -> 3
    else -> 4
}

private fun levelMap(level: Int): List<Pair<String, Set<Fine>>> = when (level) {
    1 -> listOf(
        "社交与通讯" to setOf(Fine.SOCIAL),
        "影音与游戏" to setOf(Fine.MEDIA, Fine.GAME),
        "生活与购物" to setOf(Fine.SHOP, Fine.TRAVEL, Fine.FINANCE, Fine.LIFE),
        "工具与效率" to setOf(Fine.TOOLS, Fine.OFFICE, Fine.NEWS, Fine.PHOTO, Fine.DEV),
        "其他" to setOf(Fine.OTHER),
    )
    2 -> listOf(
        "社交" to setOf(Fine.SOCIAL),
        "影音" to setOf(Fine.MEDIA),
        "游戏" to setOf(Fine.GAME),
        "摄影与图片" to setOf(Fine.PHOTO),
        "购物与生活" to setOf(Fine.SHOP, Fine.TRAVEL, Fine.FINANCE, Fine.LIFE),
        "办公与阅读" to setOf(Fine.OFFICE, Fine.NEWS),
        "工具" to setOf(Fine.TOOLS, Fine.DEV),
        "其他" to setOf(Fine.OTHER),
    )
    3 -> listOf(
        "社交" to setOf(Fine.SOCIAL), "影音" to setOf(Fine.MEDIA), "游戏" to setOf(Fine.GAME),
        "摄影与图片" to setOf(Fine.PHOTO), "购物支付" to setOf(Fine.SHOP), "出行地图" to setOf(Fine.TRAVEL),
        "办公学习" to setOf(Fine.OFFICE), "新闻阅读" to setOf(Fine.NEWS), "生活服务" to setOf(Fine.LIFE, Fine.FINANCE),
        "工具" to setOf(Fine.TOOLS, Fine.DEV), "其他" to setOf(Fine.OTHER),
    )
    else -> listOf(
        "社交与通讯" to setOf(Fine.SOCIAL), "影音娱乐" to setOf(Fine.MEDIA), "游戏" to setOf(Fine.GAME),
        "摄影与图片" to setOf(Fine.PHOTO), "购物与支付" to setOf(Fine.SHOP), "出行与地图" to setOf(Fine.TRAVEL),
        "金融理财" to setOf(Fine.FINANCE), "办公与学习" to setOf(Fine.OFFICE), "新闻与阅读" to setOf(Fine.NEWS),
        "生活服务" to setOf(Fine.LIFE), "工具与效率" to setOf(Fine.TOOLS), "开发与调试" to setOf(Fine.DEV),
        "其他" to setOf(Fine.OTHER),
    )
}

private enum class Sys(val title: String) {
    CORE("系统核心"), NETWORK("网络与通信"), INPUT("输入与界面"), MEDIA("相机与媒体"),
    SECURITY("安全与权限"), HARDWARE("硬件与驱动"), VENDOR("厂商服务"), UPDATE("更新与备份"), OTHER("其他系统"),
}

private val sysRules: List<Pair<Sys, List<String>>> = listOf(
    Sys.CORE to listOf("systemui", "settings", "permissioncontroller", "packageinstaller", "framework", "providers.settings", "shell", "launcher"),
    Sys.NETWORK to listOf("phone", "telephony", "network", "connectivity", "sim", "wifi", "bluetooth", "cellbroadcast", "ims", "carrier"),
    Sys.INPUT to listOf("inputmethod", "ime", "keyboard", "overlay", "theme", "wallpaper", "font", "ui", "accessibility"),
    Sys.MEDIA to listOf("camera", "media", "gallery", "audio", "video", "sound", "music", "codec", "photo", "drm"),
    Sys.SECURITY to listOf("security", "guard", "permission", "keychain", "credential", "fingerprint", "biometric", "drm", "safety"),
    Sys.HARDWARE to listOf("vendor", "hardware", "qti", "qualcomm", "sensor", "display", "power", "thermal", "usb", "nfc", "charging"),
    Sys.VENDOR to listOf("oneplus", "oplus", "coloros", "miui", "xiaomi", "redmi", "huawei", "honor", "oppo", "vivo"),
    Sys.UPDATE to listOf("update", "updater", "ota", "backup", "sync", "installer", "package", "更新", "备份"),
)

private fun sysOf(app: InstalledApp): Sys {
    if (app.pkg.equals("android", ignoreCase = true)) return Sys.CORE
    // A specific function takes precedence over the manufacturer's name.
    val order = listOf(Sys.CORE, Sys.NETWORK, Sys.INPUT, Sys.SECURITY, Sys.MEDIA, Sys.UPDATE, Sys.HARDWARE, Sys.VENDOR)
    val matcher = Matcher(app)
    for (sys in order) {
        val keys = sysRules.first { it.first == sys }.second
        if (keys.any { matcher.matches(it) }) return sys
    }
    return Sys.OTHER
}

data class Section(val title: String, val apps: List<InstalledApp>, val isFlat: Boolean = false)

/**
 * Builds the visible grouping. Every input entry appears once when its kind is shown;
 * empty categories are omitted. Input package names are expected to be unique.
 */
fun buildSections(apps: List<InstalledApp>, showUser: Boolean, showSystem: Boolean): List<Section> {
    val out = ArrayList<Section>()
    if (showUser) {
        val users = apps.filter { !it.system }
        val level = categoryLevel(users.size)
        if (level == 0) {
            if (users.isNotEmpty()) out += Section("应用", users, isFlat = true)
        } else {
            val map = levelMap(level)
            val buckets = HashMap<String, MutableList<InstalledApp>>()
            for (app in users) {
                val fine = fineOf(app)
                val title = map.firstOrNull { it.second.contains(fine) }?.first ?: "其他"
                buckets.getOrPut(title) { ArrayList() } += app
            }
            for ((title, _) in map) buckets[title]?.takeIf { it.isNotEmpty() }?.let { out += Section(title, it) }
        }
    }
    if (showSystem) {
        val systems = apps.filter { it.system }
        val buckets = HashMap<Sys, MutableList<InstalledApp>>()
        for (app in systems) buckets.getOrPut(sysOf(app)) { ArrayList() } += app
        for (sys in Sys.values()) {
            val list = buckets[sys] ?: continue
            out += Section(if (showUser) "系统 · ${sys.title}" else sys.title, list)
        }
    }
    return out
}
