package local.appreclaim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {
    private fun app(pkg: String, label: String, system: Boolean = false) = InstalledApp(
        label = label, pkg = pkg, versionName = "1.0", versionCode = 1,
        system = system, updated = false, firstInstall = 0, lastUpdate = 0,
    )

    @Test fun tenAppsStayFlatAndLevelsGrowWithCount() {
        assertEquals(0, categoryLevel(0))
        assertEquals(0, categoryLevel(9))
        assertEquals(0, categoryLevel(10))
        assertEquals(1, categoryLevel(11))
        assertEquals(1, categoryLevel(30))
        assertEquals(2, categoryLevel(31))
        assertEquals(2, categoryLevel(80))
        assertEquals(3, categoryLevel(81))
        assertEquals(3, categoryLevel(200))
        assertEquals(4, categoryLevel(201))
    }

    @Test fun tenUserAppsProduceOneFlatSection() {
        val apps = (1..10).map { app("demo.app$it", "应用$it") }
        val sections = buildSections(apps, showUser = true, showSystem = false)
        assertEquals(1, sections.size)
        assertEquals("应用", sections[0].title)
        assertTrue(sections[0].isFlat)
        assertEquals(10, sections[0].apps.size)
    }

    @Test fun groupingKeepsEveryAppAndUsesMoreCategoriesAsCountGrows() {
        val names = listOf(
            "com.tencent.mm" to "微信", "tv.danmaku.bili" to "哔哩哔哩",
            "com.tencent.tmgp.sgame" to "王者荣耀", "com.meituan" to "美团",
            "com.taobao.taobao" to "淘宝", "com.autonavi.minimap" to "高德地图",
            "com.microsoft.office" to "Office", "com.zhihu.android" to "知乎",
            "com.netease.cloudmusic" to "网易云音乐", "com.mihoyo.genshin" to "原神",
        )
        val apps = (1..4).flatMap { round -> names.map { (pkg, label) -> app("$pkg.$round", "$label$round") } }
        val sections = buildSections(apps, showUser = true, showSystem = false)
        assertEquals("40 个用户应用应使用第二档分类", 40, apps.size)
        assertTrue("应至少分出 5 个分类，实际 ${sections.size}", sections.size >= 5)
        assertEquals("分类不能丢应用", apps.size, sections.sumOf { it.apps.size })
        val all = sections.flatMap { it.apps }.map { it.pkg }.toSet()
        assertTrue("每个应用都要出现在某个分类里", all.containsAll(apps.map { it.pkg }))
    }

    @Test fun emptyInputsAndFiltersProduceNoEmptySections() {
        assertTrue(buildSections(emptyList(), true, true).isEmpty())
        val one = listOf(app("demo.one", "One"))
        assertTrue(buildSections(one, false, false).isEmpty())
        assertTrue(buildSections(one, false, true).isEmpty())
    }

    @Test fun everyThresholdKeepsEachPackageOnceWithoutEmptySections() {
        for (count in listOf(1, 9, 10, 11, 29, 30, 31, 79, 80, 81, 199, 200, 201)) {
            val apps = (1..count).map { app("demo.item$it", "应用$it") }
            val sections = buildSections(apps, true, false)
            assertTrue(sections.all { it.apps.isNotEmpty() })
            assertEquals(apps.map { it.pkg }.sorted(), sections.flatMap { it.apps }.map { it.pkg }.sorted())
            assertEquals(count <= 10, sections.single().isFlat)
        }
    }

    @Test fun familiarAppsAndShortWordsDoNotStealCategories() {
        val samples = listOf(
            app("com.tencent.wework", "企业微信") to "办公与学习",
            app("com.tencent.mm", "微信") to "社交与通讯",
            app("com.android.chrome", "Chrome") to "工具与效率",
            app("com.example.timer", "Timer") to "其他",
            app("com.example.picnic", "Picnic") to "其他",
            app("com.example.paymental", "Paymental") to "其他",
        )
        val padding = (1..195).map { app("test.item$it", "样本$it") }
        val sections = buildSections(samples.map { it.first } + padding, true, false)
        for ((sample, expected) in samples) {
            assertEquals(sample.pkg, expected, sections.single { sample in it.apps }.title)
        }
    }

    @Test fun systemOrderIsFixedAndCombinedViewIsTheTwoListsTogether() {
        val users = (1..11).map { app("demo.item$it", "样本$it") }
        val systems = listOf(
            app("com.xiaomi.updater", "更新", true),
            app("com.oneplus.camera", "相机", true),
            app("com.android.phone", "电话", true),
            app("android", "Android", true),
            app("com.example.simulation", "Simulation", true),
        )
        val separate = buildSections(users, true, false) + buildSections(systems, false, true)
        val combined = buildSections(users + systems, true, true)
        assertEquals(separate.flatMap { it.apps }.map { it.pkg }.sorted(), combined.flatMap { it.apps }.map { it.pkg }.sorted())
        assertEquals(listOf("系统核心", "网络与通信", "相机与媒体", "更新与备份", "其他系统"),
            buildSections(systems, false, true).map { it.title })
        assertEquals(buildSections(systems, false, true).map { it.title },
            buildSections(systems.reversed(), false, true).map { it.title })
        assertTrue(combined.none { it.apps.isEmpty() })
    }

    @Test fun systemAppsUseTheirOwnCategories() {
        val apps = listOf(
            app("com.android.systemui", "系统界面", system = true),
            app("com.android.phone", "电话", system = true),
            app("com.oneplus.camera", "相机", system = true),
        )
        val sections = buildSections(apps, showUser = false, showSystem = true)
        assertEquals(3, sections.sumOf { it.apps.size })
        assertTrue("系统分类应可读", sections.all { it.title.isNotBlank() })
    }
}
