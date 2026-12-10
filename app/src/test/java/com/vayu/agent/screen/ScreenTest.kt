package com.vayu.agent.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTest {
    private val screen = Box(0, 0, 1080, 2340)
    private val info = ScreenInfo("com.android.settings", "Settings", "Display", false)

    private fun row(y: Int, title: String, summary: String?, switchOn: Boolean? = null) = UiNode(
        cls = "android.widget.LinearLayout",
        bounds = Box(0, y, 1080, y + 150),
        clickable = true,
        children = listOfNotNull(
            UiNode(cls = "android.widget.TextView", text = title, bounds = Box(40, y + 20, 700, y + 70)),
            summary?.let { UiNode(cls = "android.widget.TextView", text = it, bounds = Box(40, y + 80, 700, y + 130)) },
            switchOn?.let {
                UiNode(cls = "android.widget.Switch", checkable = true, checked = it, bounds = Box(900, y + 40, 1040, y + 110))
            },
        ),
    )

    private fun settingsTree(dark: Boolean, extra: Boolean = false) = UiNode(
        cls = "android.widget.FrameLayout",
        bounds = screen,
        children = listOfNotNull(
            UiNode(cls = "android.widget.ImageButton", desc = "Navigate up", clickable = true, bounds = Box(0, 80, 140, 220)),
            UiNode(cls = "android.widget.TextView", text = "Display", bounds = Box(160, 100, 600, 200)),
            UiNode(
                cls = "androidx.recyclerview.widget.RecyclerView",
                resId = "com.android.settings:id/recycler_view",
                scrollable = true, canScrollFwd = true,
                bounds = Box(0, 240, 1080, 2340),
                children = listOfNotNull(
                    row(300, "Dark mode", "Will never turn on automatically", dark),
                    row(460, "Brightness", "Adaptive"),
                    if (extra) row(620, "Screen timeout", "30 seconds") else null,
                ),
            ),
            UiNode(cls = "android.widget.EditText", hint = "Search settings", text = "Search settings", editable = true, bounds = Box(0, 2200, 1080, 2300)),
        ),
    )

    private fun parse(dark: Boolean, extra: Boolean = false) = ScreenParser.parse(settingsTree(dark, extra), screen)

    @Test fun rowWithSwitchBecomesOneSwitchLine() {
        val els = parse(dark = false)
        val sw = els.single { it.role == "switch" }
        assertEquals("Dark mode · Will never turn on automatically", sw.label)
        assertEquals("off", sw.value)
        // The row's text children are not emitted separately.
        assertFalse(els.any { it.role == "text" && it.label == "Dark mode" })
    }

    @Test fun plainTextAndIconsAndLists() {
        val els = parse(dark = false)
        assertTrue(els.any { it.role == "icon" && it.label == "Navigate up" })
        assertTrue(els.any { it.role == "text" && it.label == "Display" })
        val list = els.single { it.role == "list" }
        assertEquals("recycler_view", list.label)
        assertEquals(listOf("more↓"), list.flags)
        assertTrue(els.any { it.role == "item" && it.label == "Brightness · Adaptive" })
    }

    @Test fun hintReportedAsTextIsEmptyField() {
        val f = parse(dark = false).single { it.role == "input" }
        assertEquals("Search settings", f.label)
        assertEquals("\"\"", f.value)
    }

    @Test fun compactFormat() {
        val snap = ScreenTracker().update(info, parse(false))
        val text = snap.format()
        assertTrue(text, text.startsWith("app: Settings (com.android.settings) · Display"))
        assertTrue(text, text.contains("] switch \"Dark mode · Will never turn on automatically\" =off"))
        // Roughly: header + 6 lines. Keep it small.
        assertTrue("too long: ${text.length}", text.length < 450)
    }

    @Test fun idsAreStableAndDiffShowsOnlyTheToggle() {
        val t = ScreenTracker()
        val a = t.update(info, parse(false))
        val switchId = a.elements.single { it.role == "switch" }.id
        val b = t.update(info, parse(true))
        assertEquals(switchId, b.elements.single { it.role == "switch" }.id)
        val d = ScreenTracker.diff(a, b)
        assertEquals("changed:\n~ [$switchId] switch \"Dark mode · Will never turn on automatically\" =on", d)
    }

    @Test fun diffAddedRowGetsNewIdAndNoChangeIsReported() {
        val t = ScreenTracker()
        val a = t.update(info, parse(false))
        val b = t.update(info, parse(false, extra = true))
        val d = ScreenTracker.diff(a, b)
        assertTrue(d, d.startsWith("changed:\n+ ["))
        assertTrue(d, d.contains("item \"Screen timeout · 30 seconds\""))
        val maxOld = a.elements.maxOf { it.id }
        assertTrue(b.elements.single { it.label.startsWith("Screen timeout") }.id > maxOld)
        val c = t.update(info, parse(false, extra = true))
        assertEquals("no visible change", ScreenTracker.diff(b, c))
    }

    @Test fun otherAppGivesFullScreen() {
        val t = ScreenTracker()
        val a = t.update(info, parse(false))
        val b = t.update(info.copy(pkg = "com.whatsapp", app = "WhatsApp", title = null), parse(false))
        assertTrue(ScreenTracker.diff(a, b).startsWith("screen:\napp: WhatsApp"))
        assertEquals(1, b.elements.minOf { it.id })
    }

    @Test fun laggingWindowTitleDoesNotForceFullScreen() {
        val t = ScreenTracker()
        val a = t.update(info.copy(title = "Dark theme"), parse(true))
        val b = t.update(info, parse(true))
        assertEquals("no visible change", ScreenTracker.diff(a, b))
    }

    @Test fun offscreenNodesAreSkipped() {
        val root = UiNode(
            cls = "android.widget.FrameLayout", bounds = screen,
            children = listOf(UiNode(cls = "android.widget.Button", text = "Hidden", clickable = true, bounds = Box(0, 3000, 200, 3100))),
        )
        assertTrue(ScreenParser.parse(root, screen).isEmpty())
    }

    @Test fun perLetterHeadingIsMergedAndSeparateLinesAreNot() {
        val letters = "Great!".mapIndexed { i, c ->
            UiNode(cls = "android.widget.TextView", text = c.toString(), bounds = Box(100 + i * 30, 300, 130 + i * 30, 360), visible = true)
        }
        val other = UiNode(cls = "android.widget.TextView", text = "Care report", bounds = Box(100, 500, 400, 560), visible = true)
        val root = UiNode(cls = "android.widget.FrameLayout", bounds = screen, visible = true, children = letters + other)
        val labels = ScreenParser.parse(root, screen).map { it.label }
        assertEquals(listOf("Great!", "Care report"), labels)
    }

    private fun root(vararg kids: UiNode) = UiNode(cls = "android.widget.FrameLayout", bounds = screen, children = kids.toList())

    @Test fun sliderAndProgressCarryPercent() {
        val els = ScreenParser.parse(root(
            UiNode(cls = "android.widget.SeekBar", desc = "Brightness", scrollable = true, rangeMin = 0f, rangeMax = 255f,
                rangeCur = 102f, canSetProgress = true, bounds = Box(40, 300, 1040, 380)),
            UiNode(cls = "android.widget.ProgressBar", rangeMin = 0f, rangeMax = 100f, rangeCur = 30f, bounds = Box(40, 500, 1040, 520)),
            UiNode(cls = "android.widget.ProgressBar", bounds = Box(500, 900, 580, 980)),
        ), screen)
        val slider = els.single { it.role == "slider" }
        assertEquals("Brightness", slider.label)
        assertEquals("40%", slider.value)
        assertTrue(slider.actionable)
        assertEquals(listOf("30%", null), els.filter { it.role == "progress" }.map { it.value })
        assertEquals("loading", els.last().label)
    }

    @Test fun sliderShowingOnlyItsValueIsNamedAfterTheLineAbove() {
        // Samsung's brightness bar: the item "Brightness", then a SeekBar whose description is "133".
        val els = ScreenParser.parse(root(
            UiNode(cls = "android.widget.TextView", text = "Dark mode settings", bounds = Box(40, 700, 600, 780)),
            // One UI: the "Brightness" row wraps its slider, so the row ends below the bar's middle.
            UiNode(cls = "android.widget.LinearLayout", clickable = true, bounds = Box(0, 880, 1080, 1100), children = listOf(
                UiNode(cls = "android.widget.TextView", text = "Brightness", bounds = Box(40, 900, 600, 960)))),
            UiNode(cls = "android.widget.SeekBar", desc = "133", scrollable = true, rangeMin = 0f, rangeMax = 255f,
                rangeCur = 133f, canSetProgress = true, bounds = Box(40, 980, 1040, 1060)),
        ), screen)
        assertEquals("Brightness", els.single { it.role == "slider" }.label)
    }

    @Test fun stateDescriptionBecomesValue() {
        val els = ScreenParser.parse(root(
            UiNode(cls = "android.widget.LinearLayout", desc = "Location", stateDesc = "Off", clickable = true, bounds = Box(0, 300, 300, 500)),
        ), screen)
        assertEquals("[0] item \"Location\" =off", els.single().line())
    }

    @Test fun longLabelsAreCutWhenPrintedButKeptWhole() {
        val long = "word ".repeat(80).trim()
        val e = ScreenParser.parse(root(UiNode(cls = "android.widget.TextView", text = long, bounds = Box(0, 300, 1080, 900))), screen).single()
        assertEquals(long, e.label)
        assertTrue(e.line().length < 220)
        assertTrue(e.line().endsWith("…\""))
        assertTrue(e.line(full = true).contains(long))
    }

    @Test fun webParagraphLinesAreJoined() {
        val web = UiNode(cls = "android.webkit.WebView", bounds = screen, children = listOf(
            UiNode(cls = "android.view.View", text = "First line of a paragraph", bounds = Box(40, 300, 1000, 350)),
            UiNode(cls = "android.view.View", text = "second line of it.", bounds = Box(40, 352, 700, 402)),
            UiNode(cls = "android.view.View", text = "Next section", bounds = Box(40, 600, 700, 650)),
        ))
        val labels = ScreenParser.parse(root(web), screen).filter { it.role == "text" }.map { it.label }
        assertEquals(listOf("First line of a paragraph second line of it.", "Next section"), labels)
    }

    @Test fun nativeLinesAreNotJoinedAsParagraphs() {
        val labels = ScreenParser.parse(root(
            UiNode(cls = "android.widget.TextView", text = "Alice", bounds = Box(40, 300, 1000, 350)),
            UiNode(cls = "android.widget.TextView", text = "See you at 5", bounds = Box(40, 352, 700, 402)),
        ), screen).map { it.label }
        assertEquals(listOf("Alice", "See you at 5"), labels)
    }

    @Test fun fieldShowingHintIsEmpty() {
        val f = ScreenParser.parse(root(
            UiNode(cls = "android.widget.EditText", text = "Message", showingHint = true, editable = true, bounds = Box(0, 2000, 900, 2100)),
        ), screen).single()
        assertEquals("Message", f.label)
        assertEquals("\"\"", f.value)
    }

    @Test fun headerShowsLockAndScreenOff() {
        assertTrue(Snapshot(info.copy(locked = true), emptyList()).header().endsWith(" · locked"))
        assertTrue(Snapshot(info.copy(locked = true, awake = false), emptyList()).header().endsWith(" · screen off"))
    }

    @Test fun quickSettingsTileTakesItsNameFromTheDescription() {
        val tile = ScreenParser.parse(root(
            UiNode(
                cls = "android.widget.Switch", text = "On", desc = "Wi-Fi,AndroidWifi,Limited connection",
                checkable = true, checked = true, clickable = true, bounds = Box(401, 446, 677, 738),
                children = listOf(UiNode(cls = "android.widget.TextView", text = "AndroidWifi", bounds = Box(453, 611, 624, 655))),
            ),
        ), screen).single()
        assertEquals("switch", tile.role)
        assertEquals("Wi-Fi, AndroidWifi, Limited connection", tile.label)
        assertEquals("on", tile.value)
    }
}
