package app.tvplayer.demo

import app.tvplayer.core.channels.ChannelVariants
import app.tvplayer.data.db.ProgrammeEntity
import app.tvplayer.data.db.ProgressEntity
import app.tvplayer.data.db.PlaylistEntity
import app.tvplayer.ui.components.FailedPictures
import app.tvplayer.ui.components.PosterCopies
import app.tvplayer.ui.components.NotWhileFlyingPast
import app.tvplayer.player.CallSteps
import app.tvplayer.ui.components.GpuProbe
import app.tvplayer.ui.components.KeyTrace
import app.tvplayer.ui.SpeedTest
import app.tvplayer.ui.components.FrameWatch
import app.tvplayer.ui.components.PictureStats
import app.tvplayer.ui.components.SmallerPictures
import app.tvplayer.player.BoxMemory
import app.tvplayer.player.VodItem
import app.tvplayer.player.soundIsEnough
import app.tvplayer.core.intro.IntroDb
import app.tvplayer.ui.components.Quiet
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import app.tvplayer.CrashLog
import java.time.LocalDate
import app.tvplayer.ui.theme.christmasCountdown
import app.tvplayer.core.seasonal.Christmas
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.data.BoxCopy
import app.tvplayer.data.OpenSubtitlesAccount
import org.robolectric.shadows.ShadowSystemClock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import app.tvplayer.data.PhoneLinkServer
import app.tvplayer.data.db.VodRow
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.core.vod.RealQuality
import app.tvplayer.ui.vod.versionLabel
import app.tvplayer.data.SeenQuality
import app.tvplayer.ui.vod.CategoryHidden
import app.tvplayer.core.mylist.Reminder
import org.junit.rules.TestName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.ui.home.Tile
import app.tvplayer.ui.home.LastHome
import app.tvplayer.data.db.HistoryEntity
import app.tvplayer.AppContainer
import app.tvplayer.NorthlightApp
import app.tvplayer.ui.AppRoot
import app.tvplayer.ui.components.Dest
import app.tvplayer.data.FavouriteOrder
import app.tvplayer.data.ViewingHabits
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.ThemeId
import coil.Coil
import coil.ImageLoader
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A walk through every area of the app with the remote, on the build machine (Robolectric), at the
 * Shield's screen size and filled with made-up content. Each step checks where focus landed and what
 * is on screen, and saves a picture to app/build/screenshots. A wrong step is recorded and the walk
 * carries on, so one problem doesn't hide the rest; the test fails at the end listing every problem.
 *
 * Run with ./gradlew :app:testDebugUnitTest --tests 'app.tvplayer.demo.ScreenshotTest'.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ScreenshotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val testName = TestName()

    private val app: NorthlightApp get() = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }
    private val art = File("src/test/resources/demo").absoluteFile
    private val problems = ArrayList<String>()

    private fun image(name: String) = "file://${File(art, name).path}"

    @Before
    fun fill() {
        Coil.setImageLoader(ImageLoader.Builder(app).allowHardware(false).crossfade(false).build())
        app.container.testResponder = DemoData.responder()
        // The welcome test starts from a fresh install with no playlist.
        if (testName.methodName != "welcome") runBlocking(Dispatchers.IO) { DemoData.fill(app.container, ::image) }
        // Films and Series open as a library; the older walks go through the categories view (still offered
        // in Settings › Appearance), and the library has walks of its own.
        runBlocking(Dispatchers.IO) { app.container.settings.setLibraryView(testName.methodName.startsWith("library")) }
    }

    @After
    fun report() {
        if (problems.isNotEmpty()) fail("Problems found:\n" + problems.joinToString("\n") { "  • $it" })
    }

    // ---- Driving the app ----

    private fun open(dest: Dest, theme: ThemeId = ThemeId.SKYFALL) {
        leaveTouchMode()
        rule.setContent {
            AppTheme(themeId = theme) {
                AppRoot(themeId = theme, onThemeChange = {}, container = app.container, startAt = dest)
            }
        }
        settle()
    }

    /** Lets database reads, artwork loading and animations finish. */
    private fun settle(rounds: Int = 10) {
        repeat(rounds) {
            rule.mainClock.advanceTimeBy(400)
            rule.waitForIdle()
            Thread.sleep(150)
        }
        rule.waitForIdle()
    }

    private val keys = mapOf(
        "right" to Key.DirectionRight, "left" to Key.DirectionLeft, "up" to Key.DirectionUp,
        "down" to Key.DirectionDown, "ok" to Key.DirectionCenter,
    )

    private fun press(vararg names: String, rounds: Int = 10) {
        for (name in names) {
            if (name == "back") {
                // Back goes through Android's back handling, as the remote's Back button does.
                rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            } else {
                val key = keys.getValue(name)
                val target = if (focusCount() > 0) rule.onNode(isFocused()) else rule.onRoot()
                runCatching { target.performKeyInput { pressKey(key) } }
                    .onFailure { problems += "Key $name wasn't delivered: $it" }
            }
            settle(rounds)
            println("  after $name: focus on \"${focusedText()}\"")
        }
    }

    /**
     * Presses [key] and watches frame by frame (as the TV would draw them) that no guide row is ever
     * shown without its programmes: a category's listings change in one go, already filled in.
     */
    private fun pressWatchingRows(key: String, step: String) {
        val target = if (focusCount() > 0) rule.onNode(isFocused()) else rule.onRoot()
        rule.mainClock.autoAdvance = false
        try {
            target.performKeyInput { pressKey(keys.getValue(key)) }
            repeat(90) {
                rule.mainClock.advanceTimeBy(16)
                Thread.sleep(6)
                val waiting = rule.onAllNodesWithTag("guide-row-waiting", useUnmergedTree = true).fetchSemanticsNodes().size
                if (waiting > 0) {
                    problems += "$step: $waiting guide rows were drawn before their programmes were ready"
                    return
                }
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        settle()
        println("  after $key (watched): focus on \"${focusedText()}\"")
    }

    /** Every player button is fully on screen without scrolling, from the first 5 min to Sleep. */
    private fun expectButtonsFit(step: String) {
        val screenWidth = rule.onRoot().fetchSemanticsNode().size.width
        for (label in listOf("5 min", "Sleep")) {
            for (node in rule.onAllNodesWithText(label, substring = true).fetchSemanticsNodes()) {
                // What's visible (cut to the row's edges) against the button's whole width.
                val b = node.boundsInRoot
                println("  $step: \"$label\" visible ${b.left}–${b.right} of ${node.size.width} wide, screen $screenWidth")
                if (b.left < 0f || b.right > screenWidth || b.width < node.size.width - 1f) {
                    problems += "$step: the \"$label\" button should be fully on screen (${b.width} of ${node.size.width} showing)"
                }
            }
        }
    }

    /** Hands a key event to the app's screen directly (as the test's own key presses do). */
    private fun sendKey(event: android.view.KeyEvent) {
        fun find(v: android.view.View): androidx.compose.ui.platform.ViewRootForTest? =
            (v as? androidx.compose.ui.platform.ViewRootForTest)
                ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val root = find(rule.activity.window.decorView) ?: run {
            problems += "No screen to send keys to"
            return
        }
        root.sendKeyEvent(androidx.compose.ui.input.key.KeyEvent(event))
    }

    /** Holds OK down for most of a second, as the remote does when OK is held. */
    private fun holdOk(rounds: Int = 10) {
        // What a remote sends: the press, repeats of it every so often while held, then the release.
        runCatching {
            rule.runOnUiThread {
                val code = android.view.KeyEvent.KEYCODE_DPAD_CENTER
                val t = android.os.SystemClock.uptimeMillis()
                for ((after, repeat) in listOf(0L to 0, 500L to 1, 550L to 2, 600L to 3)) {
                    sendKey(android.view.KeyEvent(t, t + after, android.view.KeyEvent.ACTION_DOWN, code, repeat))
                }
                sendKey(android.view.KeyEvent(t, t + 700, android.view.KeyEvent.ACTION_UP, code, 0))
            }
        }.onFailure { problems += "Holding OK wasn't delivered: $it" }
        settle(rounds)
        println("  after holding ok: focus on \"${focusedText()}\"")
    }

    /** Holds a direction down for most of a second, as the remote sends it (the press, repeats, the release). */
    private fun holdKey(code: Int) {
        runCatching {
            rule.runOnUiThread {
                val t = android.os.SystemClock.uptimeMillis()
                for ((after, repeat) in listOf(0L to 0, 500L to 1, 550L to 2, 600L to 3)) {
                    sendKey(android.view.KeyEvent(t, t + after, android.view.KeyEvent.ACTION_DOWN, code, repeat))
                }
                sendKey(android.view.KeyEvent(t, t + 700, android.view.KeyEvent.ACTION_UP, code, 0))
            }
        }.onFailure { problems += "Holding the key wasn't delivered: $it" }
        // Briefly: what shows while it's held only stays up a moment.
        settle(1)
        println("  after holding $code: focus on \"${focusedText()}\"")
    }

    /** Where a piece of text starts across the screen, in pixels. */
    private fun leftOf(text: String): Float =
        rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.left ?: Float.NaN

    /** Presses [key] until focus is on [text], up to [max] times. */
    private fun moveTo(text: String, key: String, max: Int = 8, step: String) {
        repeat(max) {
            if (focusedText().contains(text, ignoreCase = true)) return
            press(key)
        }
        expectFocus(text, step)
    }

    private fun type(text: String) {
        val fields = rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
        if (fields.isEmpty()) {
            problems += "No text field to type \"$text\" into"
            return
        }
        rule.onAllNodes(hasSetTextAction())[0].performTextReplacement(text)
        settle(16)
    }

    // ---- Checks ----

    private fun focusCount() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().size

    private fun textOf(node: SemanticsNode): String {
        val own = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        return (listOf(own) + node.children.map { textOf(it) }).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun focusedText(): String =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull()?.let { textOf(it) } ?: "(nothing focused)"

    private fun expectFocus(text: String, step: String) {
        val now = focusedText()
        if (!now.contains(text, ignoreCase = true)) problems += "$step: expected focus on \"$text\", but it was on \"$now\""
    }

    private fun expectChannel(now: String, wanted: String, step: String) {
        if (!Regex("(^|\\s)${Regex.escape(wanted)}(\\s|$)").containsMatchIn(now)) problems += "$step: expected \"$wanted\", but it was \"$now\""
    }

    private fun isShown(text: String) =
        rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty()

    private fun expectShown(text: String, step: String) {
        val found = rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes()
        if (found.isEmpty()) problems += "$step: expected \"$text\" on screen"
    }

    private fun expectHidden(text: String, step: String) {
        val found = rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes()
        if (found.isNotEmpty()) problems += "$step: didn't expect \"$text\" on screen"
    }

    /** The side panel is open when its menu sits on screen, and tucked away when it's pushed off the left edge. */
    private fun expectPanel(open: Boolean, step: String) {
        val menu = rule.onAllNodesWithText("Recents").fetchSemanticsNodes().firstOrNull()
        val left = menu?.boundsInRoot?.left ?: Float.NaN
        val isOpen = left >= 0f
        if (isOpen != open) problems += "$step: expected the side panel ${if (open) "open" else "tucked away"} (menu at x=$left)"
    }

    // ---- Pictures ----

    private fun shot(name: String) {
        val bitmap = runCatching { pixelCopy() }.onFailure { println("PixelCopy failed: $it") }.getOrNull()
            ?: runCatching { rule.onRoot().captureToImage().asAndroidBitmap() }.getOrElse {
                val view = rule.activity.window.decorView
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Saved $name.png — focus on \"${focusedText()}\"")
    }

    // Pop-ups have a window of their own, which the keys above don't reach: these go to it.

    private fun popUpWindow() = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window

    private fun popUpFocus(): String =
        rule.onAllNodes(isFocused().and(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog()))).fetchSemanticsNodes()
            .firstOrNull()?.let { textOf(it) } ?: "(nothing focused)"

    private fun expectPopUpFocus(text: String, step: String) {
        val now = popUpFocus()
        if (!now.contains(text, ignoreCase = true)) problems += "$step: expected the pop-up's focus on \"$text\", but it was on \"$now\""
    }

    private fun popUpPress(vararg names: String) {
        val codes = mapOf(
            "right" to android.view.KeyEvent.KEYCODE_DPAD_RIGHT, "left" to android.view.KeyEvent.KEYCODE_DPAD_LEFT, "up" to android.view.KeyEvent.KEYCODE_DPAD_UP,
            "down" to android.view.KeyEvent.KEYCODE_DPAD_DOWN, "ok" to android.view.KeyEvent.KEYCODE_DPAD_CENTER,
        )
        for (name in names) {
            val window = popUpWindow()
            if (window == null) problems += "No pop-up to press $name in"
            rule.runOnUiThread {
                for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
                    window?.superDispatchKeyEvent(android.view.KeyEvent(action, codes.getValue(name)))
                }
            }
            settle()
            println("  after $name in the pop-up: focus on \"${popUpFocus()}\"")
        }
    }

    private fun popUpShot(name: String) {
        val window = popUpWindow() ?: return
        File(outDir, "$name.png").outputStream().use { pixelCopy(window).compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Saved $name.png — pop-up focus on \"${popUpFocus()}\"")
    }

    /** Copies the window as the screen shows it (Robolectric draws it with its hardware renderer). */
    private fun pixelCopy(window: android.view.Window = rule.activity.window): Bitmap {
        val view = window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var result: Int? = null
        rule.runOnUiThread {
            PixelCopy.request(window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
        }
        repeat(50) {
            if (result != null) return@repeat
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        check(result == PixelCopy.SUCCESS) { "PixelCopy result $result" }
        return bitmap
    }

    /** What a remote press does on a real box: takes the window out of touch mode, so focus can show. */
    private fun leaveTouchMode() {
        val view = rule.activity.window.decorView
        runCatching {
            val root = View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(view)!!
            val method = generateSequence<Class<*>>(root.javaClass) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .first { (it.name == "ensureTouchModeLocally" || it.name == "ensureTouchMode") && it.parameterTypes.size == 1 }
            method.isAccessible = true
            rule.runOnUiThread { method.invoke(root, false) }
        }.onFailure { println("Couldn't leave touch mode: $it") }
    }

    // ---- The walk ----

    @Test fun home() {
        open(Dest.HOME)
        expectFocus("Home", "Start-up")
        expectPanel(open = true, step = "Start-up")
        expectShown("Ember Valley", "Home hero")
        shot("01-home-menu")

        press("right")
        expectFocus("Resume", "Right from the menu")
        expectPanel(open = false, step = "Browsing Home")
        expectShown("Live: Meridian One", "The hero's live button names the channel it opens")
        shot("02-home-browsing")

        // No row of Live TV / TV guide / Films / Series / Search buttons: they're the menu's items.
        expectHidden("Live TV", "Home has no shortcut buttons repeating the menu")
        if (Christmas.inSeason(LocalDate.now())) {
            press("down")
            expectFocus("Christmas collection", "Down from the hero to the big Christmas banner")
            shot("03d-home-christmas-banner")
        }
        press("down")
        expectFocus("Ember Valley", "Down to Continue watching")
        if (Christmas.inSeason(LocalDate.now())) {
            moveTo("Paper Moons", "down", max = 3, step = "Down to the Christmas row")
            expectShown("Christmas films and series", "The seasonal row, from November")
            shot("03b-home-christmas")
        }
        press("down")
        expectShown("Because you watched Ember Valley", "Suggestions from what's been watched")
        expectFocus("Signal Lost", "Down to the suggestions")
        shot("03a-home-suggestions")
        // The genre watched most gets a row of its own ("More thriller for you"), when the playlists have enough.
        // More suggestion rows may follow (other titles watched, the genre watched most): down past them.
        repeat(4) { if (!focusedText().contains("Meridian One")) press("down") }
        expectFocus("Meridian One", "Down to Recent channels")
        shot("03-home-rails")

        press("left")
        expectFocus("Home", "Left back to the menu")
        expectPanel(open = true, step = "Back in the menu")
        press("down")
        expectFocus("TV guide", "Down the menu")
        expectShown("All channels", "Previewing the TV guide from the menu")
        shot("04-menu-previews-guide")
    }

    /** Skyfall opens on Home as it was last time, before anything has been read; then the real thing takes over. */
    @Test
    fun homeOpensAsItWasLastTime() {
        val file = File(app.noBackupFilesDir, "last-home.json")
        val now = System.currentTimeMillis()
        fun channel(name: String, on: String, until: Long) = Tile(title = name, caption = on, color = 0xFF2F7D50, channelKey = "1|x", until = until)
        file.writeText(
            LastHome(
                day = java.time.LocalDate.now().toString(), hasTitles = true, progress = emptyList(),
                history = listOf(HistoryEntity("1|kept", "Kept One", null, 7, 1, null, now)),
                heroFor = null, hero = null, recent = emptyList(), favourites = true,
                channels = listOf(channel("Kept Channel", "Still On", now + 600_000), channel("Other Kept", "Long Over", now - 600_000)),
                // (The same two again in the row that's on screen without moving down.)
                usual = listOf(channel("Kept Channel", "Still On", now + 600_000), channel("Other Kept", "Long Over", now - 600_000)), myList = emptyList(), airing = emptyList(), christmas = emptyList(), suggestions = emptyList(),
            ).write(),
        )
        leaveTouchMode()
        // As if Skyfall had just been started.
        val started = AppContainer(app).also { it.testResponder = app.container.testResponder }
        // The database kept busy, as it is for a second or so on a small box (here it answers before the first frame).
        val busy = java.util.concurrent.CountDownLatch(1)
        val held = java.util.concurrent.CountDownLatch(1)
        val holding = Thread { started.database.runInTransaction { held.countDown(); busy.await(30, java.util.concurrent.TimeUnit.SECONDS) } }
        holding.start()
        held.await(20, java.util.concurrent.TimeUnit.SECONDS)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(themeId = ThemeId.SKYFALL) { AppRoot(themeId = ThemeId.SKYFALL, onThemeChange = {}, container = started, startAt = Dest.HOME) }
        }
        rule.mainClock.advanceTimeByFrame()
        expectShown("Kept One", "First moment")
        rule.mainClock.advanceTimeBy(300)
        expectShown("Kept Channel", "First moment")
        expectShown("Still On", "First moment")
        // A programme that's finished since isn't said to be on.
        expectHidden("Long Over", "First moment")
        expectHidden("Loading", "First moment")
        shot("00e-home-first-moment")
        busy.countDown()
        holding.join(10_000)
        rule.mainClock.autoAdvance = true
        settle(20)
        expectHidden("Kept Channel", "Once it's been read")
        expectHidden("Kept One", "Once it's been read")
        // Leaving keeps it as it now is.
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        val until = System.currentTimeMillis() + 10_000
        var kept: LastHome? = null
        while (System.currentTimeMillis() < until) {
            kept = LastHome.read(file)
            if (kept != null && kept.channels.none { it.title == "Kept Channel" }) break
            Thread.sleep(200)
        }
        if (kept == null || kept.channels.isEmpty() || kept.channels.any { it.title == "Kept Channel" }) problems += "Home wasn't kept on leaving"
        // Closed and opened again without Skyfall having stopped: as it was left, not as it was before that.
        started.opening()
        started.opening()
        val again = started.lastHome()
        if (again == null || again.channels.isEmpty() || again.channels.any { it.title == "Kept Channel" }) problems += "Opened again, Home should be as it was left"
        println("  kept: ${kept?.channels?.size} channels, ${kept?.history?.size} recent, hero ${kept?.heroFor != null}")
    }

    @Test fun welcome() {
        open(Dest.HOME)
        expectShown("Welcome to Skyfall", "Fresh install")
        // The phone's code is there without a press, and the first button has the highlight.
        if (!isShown("phone's browser") && !isShown("isn't connected to a network")) {
            problems += "A fresh install should show the phone's code straight away (or say there's no network)"
        }
        expectFocus("Type them on this TV", "A fresh install starts on the set-up's first button")
        expectHidden("CHRISTMAS COLLECTION", "No Christmas banner with nothing to put in it")
        shot("00a-welcome")
        press("down", "ok")
        expectShown("Its code", "Copying from another box asks for its code")
        shot("00d-copy-from-box")
        press("back")
        expectFocus("Type them on this TV", "Back from copying returns to the set-up's buttons")
        press("ok")
        expectFocus("Add Xtream Codes account", "Typing the details goes straight to adding a playlist")
        expectHidden("Welcome to Skyfall", "Typing the details leaves Home")
        shot("00b-welcome-to-playlists")
        // Adding from a phone: a QR code and a page to type the details into.
        expectShown("Add from your phone", "Playlists offers adding from a phone")
        rule.onNodeWithText("Add from your phone").performClick()
        settle()
        if (!isShown("Point your phone's camera") && !isShown("isn't on a network")) {
            problems += "Add from your phone should show the QR code (or say there's no network)"
        }
        shot("00c-add-from-phone")
        rule.onNodeWithText("Done").performClick()
        settle()
        expectShown("Add Xtream Codes account", "Done returns to the playlists")
        if (BoxCopy.clean(" ABC 23d ") != "abc23d" || BoxCopy.clean("abc") != null) problems += "A box's code should be read however it's typed"
        // What the phone sends is read as typed, spaces and symbols included.
        val form = PhoneLinkServer.parseForm("type=xtream&name=My+TV&server=http%3A%2F%2Fexample.com%3A8080&username=a%40b&password=p%26ss")
        if (form != mapOf("type" to "xtream", "name" to "My TV", "server" to "http://example.com:8080", "username" to "a@b", "password" to "p&ss")) {
            problems += "The phone's form should be read as typed: $form"
        }
    }

    @Test fun homeShortcuts() {
        open(Dest.HOME)
        // Films from the menu, then Back to Home.
        moveTo("Films", "down", max = 6, step = "Down the menu to Films")
        press("ok")
        expectShown("New releases", "Films opens from the menu")
        expectHidden("CARRY ON WATCHING", "Films leaves Home")
        open2Guide()
    }

    /** Back to Home from Films, then the TV Guide from the menu. */
    private fun open2Guide() {
        // Back once returns to the menu, again goes Home.
        press("back", "back")
        expectShown("CARRY ON WATCHING", "Back from Films returns to Home")
        expectFocus("Home", "The menu highlight follows Back to Home")
        press("down")
        expectFocus("TV Guide", "TV guide is next in the menu")
        press("ok")
        // It opens on the categories; OK on one shows its listings.
        expectShown("Meridian One", "The TV guide opens from the menu")
        expectFocus("All channels", "The TV guide opens on the categories")
        press("ok")
        expectHidden("Favourites", "OK on a category shows just the listings")
    }

    /** Up and Down while watching stay in the category the channel was chosen from. */
    @Test fun zapWithinCategory() {
        open(Dest.GUIDE)
        press("right")
        moveTo("Sport", "down", max = 8, step = "Down to the Sport category")
        press("ok", "ok")
        settle(16)
        press("up")
        expectShown("In Sport", "The banner says which channels Up and Down are going through")
        expectShown("Atlas Sport 2", "Up from Atlas Sport 1 is the next sport channel")
        shot("09d-browse-within-category")
        press("up")
        expectHidden("Harbour Movies", "Up again stays in Sport")
    }

    /** A finished episode leaves the next one in Continue watching, marked "Next episode". */
    @Test fun nextEpisodeInContinueWatching() {
        runBlocking(Dispatchers.IO) {
            app.container.channels.saveProgress(
                ProgressEntity(
                    url = "http://demo.invalid/series/0/e4", title = "Cobalt Street · S1 E4", poster = null,
                    positionMs = 0, durationMs = 0, updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        open(Dest.RECENTS)
        expectShown("Next episode", "The episode after a finished one waits in Continue watching")
    }

    /** A category always opens at its first poster, however far down the last one was left; Back returns to the same view. */
    @Test fun categoriesOpenAtTheTop() {
        runBlocking(Dispatchers.IO) {
            val db = app.container.database
            val pid = db.playlists().getAllBlocking().first().id
            db.channels().insertAllBlocking(
                listOf("Aardvark tales" to "Aard", "Badger tales" to "Badger").flatMapIndexed { g, (group, word) ->
                    (1..80).map { n ->
                        val name = "$word ${n.toString().padStart(3, '0')}"
                        ChannelEntity(
                            playlistId = pid, kind = ChannelEntity.KIND_MOVIE, name = name, baseName = name,
                            variantKey = name.lowercase(), quality = 1, url = "http://demo.invalid/movie/${5000 + g * 100 + n}.mkv",
                            remoteId = 5000L + g * 100 + n, logo = null, groupName = group, number = 0, guideId = null, epgId = null,
                            position = 5000 + g * 100 + n,
                        )
                    }
                },
            )
            db.playlists().updateBlocking(db.playlists().getBlocking(pid)!!.copy(refreshedAt = System.currentTimeMillis()))
        }
        open(Dest.FILMS)
        press("right")
        moveTo("Aardvark tales", "down", max = 20, step = "Down the categories")
        settle()
        press("right")
        repeat(9) { press("down") }
        val far = focusedText()
        if (far.contains("Aard 001")) problems += "Down should have moved through the posters"
        press("ok", "back")
        if (focusedText() != far) problems += "Back should return to \"$far\", but it was \"${focusedText()}\""
        repeat(8) { if (!focusedText().contains("Aardvark tales")) press("left") }
        press("down")
        expectFocus("Badger tales", "The next category")
        settle()
        expectShown("Badger 001", "A category opens at its first poster")
    }

    /** The last of nine seasons, chosen the moment the page opens, before its row has been made. */
    @Test fun seriesLastSeasonAtOnce() {
        open(Dest.SERIES)
        press("right", "right")
        press("ok", rounds = 1)
        settle(2)
        repeat(8) { if (!focusedText().contains("▾")) press("left", rounds = 1) }
        press("ok", rounds = 1)
        moveTo("Season 9", "down", max = 10, step = "Down the season list")
        press("ok")
        expectShown("SEASON 9 · EPISODE 1", "The last season can be chosen at once")
        if (focusCount() == 0) problems += "The highlight should be on an episode"
        press("up")
        expectShown("SEASON 8 · EPISODE", "Up goes back a season")
    }

    /** Taps a direction [times] times, [gap] ms apart, as a quick thumb does. */
    private fun quickTaps(code: Int, times: Int, gap: Long = 100) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            for (i in 0 until times) {
                sendKey(android.view.KeyEvent(t + i * gap, t + i * gap, android.view.KeyEvent.ACTION_DOWN, code, 0))
                sendKey(android.view.KeyEvent(t + i * gap, t + i * gap + 40, android.view.KeyEvent.ACTION_UP, code, 0))
            }
        }
        settle()
    }

    /** Back from a poster on Home returns to that poster, not to the Films or Series library. */
    @Test fun homePosterBackReturnsToIt() {
        open(Dest.HOME)
        press("right")
        moveTo("Signal Lost", "down", max = 10, step = "Down to the suggestions")
        press("ok")
        expectHidden("Because you watched Ember Valley", "A suggestion opens its page")
        press("back")
        expectFocus("Signal Lost", "Back from its page returns to the poster on Home")
        expectPanel(open = false, step = "Back on Home")
    }

    /** A title from an actor's page: Back returns to the actor, then to the film before. */
    @Test fun actorTitleBackReturnsToTheActor() {
        open(Dest.FILMS)
        press("right", "right", "right", "ok")
        expectFocus("Play", "Opening a film")
        press("down", "ok")
        expectShown("in your playlists", "The actor's page")
        press("ok")
        expectHidden("in your playlists", "A title of theirs opens")
        press("back")
        expectShown("in your playlists", "Back returns to the actor")
        press("back")
        expectFocus("Play", "Back again returns to the film")
        press("back")
        expectFocus("Harbour of Glass", "And again to its poster")
    }

    /** Quick taps down the menu stop where they stop, and OK goes into that section. */
    @Test fun menuQuickTaps() {
        open(Dest.HOME)
        quickTaps(android.view.KeyEvent.KEYCODE_DPAD_DOWN, 3)
        expectFocus("Films", "Three quick taps down from Home")
        press("ok")
        expectPanel(open = false, step = "OK goes into Films")
        expectHidden("CARRY ON WATCHING", "Films is what opened")
    }

    /** Removing a reminder leaves the highlight on something. */
    @Test fun reminderRemovedKeepsHighlight() {
        val now = System.currentTimeMillis()
        for ((i, name) in listOf("Quiz at Nine", "Late Film").withIndex()) app.container.myList.toggleReminder(
            Reminder("1|meridian one", "Meridian One", null, name, now + (i + 1) * 3_600_000, now + (i + 2) * 3_600_000),
        )
        open(Dest.MY_LIST)
        press("right")
        moveTo("Quiz at Nine", "down", step = "Down to the first reminder")
        press("right", "ok")
        expectHidden("Quiz at Nine", "Removed")
        expectFocus("Late Film", "The highlight goes to the next reminder")
        press("right", "ok")
        if (focusCount() == 0) problems += "After removing the last reminder something should be highlighted"
    }

    /** A section of Settings opens at its top, however far down the one before was scrolled. */
    @Test fun settingsSectionsOpenAtTheirTop() {
        open(Dest.SETTINGS)
        press("right", "right")
        repeat(8) { press("down") }
        // (Along a row of choices first, if that's where Down ended.)
        repeat(6) { if (!focusedText().startsWith("Playlists")) press("left") }
        expectFocus("Playlists", "Left returns to the section's name")
        press("down")
        val heading = rule.onAllNodesWithText("How the guide looks").fetchSemanticsNodes().filter { it.boundsInRoot.top >= 0f && it.boundsInRoot.height > 0f }
        if (heading.isEmpty()) problems += "The TV guide section should open at its top"
    }

    /** Down moves the highlight in the very next picture drawn, not a few later. */
    @Test fun guideHighlightMovesAtOnce() {
        open(Dest.GUIDE)
        press("right", "ok")
        val from = focusedChannel()
        rule.mainClock.autoAdvance = false
        try {
            rule.runOnUiThread {
                val t = android.os.SystemClock.uptimeMillis()
                sendKey(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN, 0))
                sendKey(android.view.KeyEvent(t, t + 20, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN, 0))
            }
            rule.mainClock.advanceTimeByFrame()
            if (focusedChannel() == from) problems += "Down should move the highlight in the next frame, but it was still on \"$from\""
        } finally {
            rule.mainClock.autoAdvance = true
        }
        settle()
        if (focusCount() == 0) problems += "After Down, a programme should be highlighted"
    }

    /** Choosing another day never says "No programme information" while its programmes are being read. */
    @Test fun guideDayChangeSaysNothingFalse() {
        open(Dest.GUIDE)
        press("right", "ok", "up", "right")
        fun saying() = rule.onAllNodesWithText("No programme information", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
        val before = saying()
        var most = 0
        val target = rule.onNode(isFocused())
        rule.mainClock.autoAdvance = false
        try {
            target.performKeyInput { pressKey(Key.DirectionCenter) }
            repeat(40) {
                rule.mainClock.advanceTimeBy(16)
                Thread.sleep(4)
                most = maxOf(most, saying())
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        settle()
        val after = saying()
        if (most > maxOf(before, after)) problems += "Changing day: $most channels briefly said they had no programmes ($before before, $after after)"
    }

    private fun savedFavourites() = runBlocking(Dispatchers.IO) { app.container.channels.favouriteKeys.first() }

    /** One press of a key the walkthrough's own list doesn't have (Play, Pause...). */
    private fun remoteKey(code: Int) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            sendKey(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, code, 0))
            sendKey(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, code, 0))
        }
        settle()
    }

    private fun openFilmControls() {
        open(Dest.FILMS)
        press("right", "right", "right", "ok")
        expectFocus("Play", "Opening a film")
        press("ok", "ok")
        expectShown("30 s", "OK shows the film's controls")
    }

    /** The highlight can't leave an open panel for the buttons hidden under it. */
    @Test fun playerPanelsKeepTheHighlight() {
        openFilmControls()
        press("down")
        for ((name, inside) in listOf("Subtitles" to listOf("Off", "Find on OpenSubtitles"), "Audio" to listOf("Adjust sync", "Off", "louder", "Loudest"), "Speed" to listOf("Normal", "×"))) {
            moveTo(name, if (name == "Subtitles") "left" else "right", max = 12, step = "Along to $name")
            press("ok")
            repeat(8) { press("down") }
            press("left")
            if (inside.none { focusedText().contains(it, ignoreCase = true) }) problems += "Down and Left in $name should stay in it, but went to \"${focusedText()}\""
            press("back")
            expectFocus(name, "Back closes $name and returns to its button")
        }
    }

    /** Up to the progress bar and down again is Pause, not whichever button is under its middle. */
    @Test fun playerDownFromTheBar() {
        open(Dest.GUIDE)
        press("right", "ok", "ok", "ok")
        expectShown("Subtitles", "OK shows the player controls")
        press("down", "up")
        val pause = focusedText()
        press("up")
        // (Nothing to move along here when the channel isn't being recorded.)
        if (focusedText() == pause) return
        press("down")
        if (focusedText() != pause) problems += "Down from the progress bar should go to \"$pause\", but went to \"${focusedText()}\""
    }

    /** Pause and Play on the remote do what they say with the controls up. */
    @Test fun playerMediaKeysWithControls() {
        openFilmControls()
        remoteKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        remoteKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        expectShown("30 s", "The controls stay up")
        press("back")
        expectShown("Paused", "Pause pauses, and a second Pause doesn't play")
    }

    /** A slow OK shows the controls and leaves it at that. */
    @Test fun playerSlowOk() {
        open(Dest.FILMS)
        press("right", "right", "right", "ok", "ok")
        expectShown("OK for controls", "The film's banner")
        holdKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER, repeats = 6)
        expectShown("30 s", "A slow OK shows the controls")
        if (focusedText().contains("Pause") || focusedText().contains("Play")) problems += "A slow OK should show the controls without pressing Pause"
    }

    /** Taking a favourite off in the player's Favourites list leaves the highlight on it, and Right puts it back. */
    @Test fun playerFavouriteTakenOffKeepsItsPlace() {
        open(Dest.GUIDE)
        press("right", "ok", "ok", "left")
        press("left")
        repeat(20) { if (!focusedText().startsWith("All channels")) press("up") }
        moveTo("Favourites", "down", max = 3, step = "Down the groups to Favourites")
        press("ok")
        fun name() = focusedText().replace("★", "").replace(Regex("\\s+"), " ")
        val before = name()
        val saved = savedFavourites()
        press("right")
        if (savedFavourites() == saved) problems += "Right should take the channel off Favourites"
        if (name() != before) problems += "The highlight should stay on \"$before\", but went to \"${focusedText()}\""
        press("right")
        if (savedFavourites() != saved) problems += "Right again should put it back"
    }

    @Test fun recents() {
        open(Dest.RECENTS)
        expectShown("Recent channels", "Recents")
        expectShown("Continue watching", "Recents shows what to carry on with")
        press("right")
        expectPanel(open = false, step = "Browsing Recents")
        // Films and episodes to carry on with are big tiles, much wider than the channel tiles.
        val channelWidth = rule.onAllNodesWithText("Meridian One", substring = true).fetchSemanticsNodes().firstOrNull()?.size?.width ?: 0
        val resumeWidth = rule.onAllNodesWithText("Ember Valley", substring = true).fetchSemanticsNodes().firstOrNull()?.size?.width ?: 0
        if (resumeWidth < channelWidth * 1.5) problems += "Carry-on tiles should be bigger than channel tiles ($resumeWidth vs $channelWidth wide)"
        shot("05-recents")

        // An episode in Continue watching opens its series page (where Resume carries on with it),
        // not just the one episode.
        repeat(3) { if (!focusedText().contains("Cobalt Street", ignoreCase = true) && !focusedText().contains("Ember Valley", ignoreCase = true)) press("down") }
        moveTo("Cobalt Street", "right", step = "Along Continue watching to the episode")
        press("ok")
        settle()
        expectShown("Season 1", "An episode from Recents opens its series page")
        expectShown("Cold Case", "The series page lists the episodes")
        shot("05a-recents-episode-opens-series")
        press("back")
        expectFocus("Cobalt Street", "Back from the series page returns to its tile")
    }

    @Test fun guide() {
        open(Dest.GUIDE)
        expectShown("Meridian One", "Guide channels")
        shot("06-guide-menu")

        // Right from the menu: the categories, on the one in use.
        press("right")
        expectPanel(open = false, step = "Into the guide")
        expectFocus("All channels", "Into the guide lands on the categories")
        expectShown("Favourites", "The guide opens on its categories")
        // OK on a category: just the listings, no menu or categories.
        press("ok")
        expectHidden("Favourites", "The categories step aside in the listings")
        if (isCategory(focusedText())) problems += "OK on a category: focus stayed on the categories"
        // Holding OK on what's on now, on a channel with catch-up, offers it from the start.
        expectShown("hold OK to watch from the start", "The guide says a programme can be started again")
        holdOk()
        // (Exact words: the hint above the listings also ends "watch from the start".)
        if (rule.onAllNodesWithText("Watch from the start").fetchSemanticsNodes().isEmpty()) problems += "Holding OK on what's on now offers it from its beginning: no such button"
        expectShown("Watch live", "Holding OK offers it live too")
        shot("07m-guide-restart")
        rule.onNodeWithText("Cancel").performClick()
        settle()
        expectHidden("Watch live", "Cancel closes the choices")
        // On a channel without catch-up, holding OK adds it to Favourites (without playing it); again takes it off.
        press("down", "down", "down", "down")
        val heldOn = focusedText()
        if (!isShown("★ Favourite · hold OK to remove")) expectShown("Hold OK to make it a favourite", "The guide says how to add a favourite")
        // What's saved, read straight from the database (the screen catches up a moment later).
        fun savedFavourites() = runBlocking(Dispatchers.IO) { app.container.channels.favouriteKeys.first() }
        val before = savedFavourites()
        holdOk()
        if (savedFavourites() == before) problems += "Holding OK should add or remove the channel from Favourites"
        if (focusedText() != heldOn) problems += "Holding OK should stay on \"$heldOn\", but focus was on \"${focusedText()}\""
        shot("07a-guide-favourite")
        holdOk()
        if (savedFavourites() != before) problems += "Holding OK again should undo it"
        press("up", "up", "up", "up")
        // Down keeps to what's on now, whatever the lengths of the programmes above
        // (the demo guide changes with the time of day, so this checks the header says "On now").
        val startedOn = focusedText()
        press("down")
        expectShown("On now", "Down lands on what's on now")
        press("down")
        expectShown("On now", "Down again lands on what's on now")
        press("up", "up")
        if (focusedText() != startedOn) problems += "Up twice should return to \"$startedOn\", but focus was on \"${focusedText()}\""
        press("down", "down")
        shot("07-guide-listings")

        // Back down the list: the top channel, still on what's on now.
        val third = focusedChannel()
        press("back")
        val topChannel = focusedChannel()
        println("  Back from \"$third\" went to \"$topChannel\"")
        if (topChannel == third || isCategory(focusedText())) problems += "Back down the list should go to the top channel, but focus was on \"${focusedText()}\" ($topChannel)"
        expectShown("On now", "Back to the top channel lands on what's on now")
        expectHidden("Favourites", "Back to the top channel keeps the listings full width")
        // Back again, on the top channel: the categories, with the one in use highlighted.
        press("back")
        expectFocus("All channels", "Back from the listings goes to the categories")
        expectShown("Favourites", "The categories come back")
        // The listings move aside for the categories, clear of them.
        if (!(leftOf("Meridian One") > (rule.onAllNodesWithText("Favourites").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.right ?: Float.MAX_VALUE))) {
            problems += "With the categories showing, the listings should sit to their right"
        }
        press("down")
        pressWatchingRows("down", "Changing category")
        expectFocus("News", "Down the categories")
        expectShown("Atlas News", "Resting on News shows its channels")
        shot("08-guide-categories")

        // OK on a category: its listings fill the screen.
        val beside = leftOf("Atlas News")
        press("ok")
        if (!(leftOf("Atlas News") < beside)) problems += "Into the listings, they should slide left to fill the screen"
        expectHidden("Favourites", "Choosing a category hides the categories")
        expectShown("Atlas News", "News category shows news channels")
        expectHidden("Meridian Two", "News category hides other channels")
        expectPanel(open = false, step = "Choosing a category")
        shot("08b-guide-news-listings")

        // Back twice: the categories, then the side menu.
        press("back")
        expectFocus("News", "Back returns to the chosen category")
        // Right on a category goes in just as OK does: the top channel, on what's on now.
        press("right")
        expectHidden("Favourites", "Right on a category goes into its listings")
        expectShown("On now", "Right on a category lands on what's on now")
        press("back")
        expectFocus("News", "Back from the listings returns to the category again")
        press("back")
        expectFocus("TV guide", "Back again goes to the side menu")
        expectPanel(open = true, step = "Back in the side menu")

        // Play the news channel and open the player controls.
        press("right")
        expectFocus("News", "Right from the menu returns to the chosen category")
        press("ok", "ok")
        expectShown("Atlas News", "Playing shows the channel")
        shot("09-playing-live")
        // Up: another channel's programmes, without switching; Back stays on this one.
        press("up")
        expectShown("OK to watch", "Up shows another channel without switching")
        shot("09a-browse-channels")
        press("back")
        expectHidden("OK to watch", "Back closes the browse banner")
        expectPanel(open = false, step = "Back from browsing stays full screen")
        // Up, OK: switch to that channel; Right twice jumps straight back to the last one.
        press("up")
        press("ok")
        expectHidden("OK to watch", "OK on the browse banner switches channel")
        press("right")
        expectShown("again: back to Atlas News", "The banner says Right again goes back to the last channel")
        shot("09a2-banner-back-hint")
        // (Briefly: the note only stays up a few seconds.)
        press("right", rounds = 2)
        expectShown("Back to Atlas News", "Right twice jumps back to the last channel")
        expectShown("again: back to Atlas Sport 1", "After jumping back, Right twice would return to the other channel")
        // Holding OK makes the channel a favourite (and holding it again takes it off).
        val favouritesBefore = savedFavourites()
        // (Briefly: the note only stays up a few seconds.)
        holdOk(rounds = 2)
        expectShown("favourites", "Holding OK while watching says the favourite was added or removed")
        if (savedFavourites() == favouritesBefore) problems += "Holding OK while watching should add or remove the channel from Favourites"
        shot("09a3-hold-ok-favourite")
        holdOk()
        if (savedFavourites() != favouritesBefore) problems += "Holding OK again while watching should undo it"
        settle(8)
        press("ok")
        expectShown("Subtitles", "OK shows the player controls")
        expectShown("Channels", "The controls offer the channel list")
        expectShown("min left", "The controls show the programme's times")
        if (focusedText().contains("Pause")) problems += "The controls opened with Pause already highlighted"
        expectButtonsFit("When the controls open")
        shot("09b-player-controls")
        // OK again pauses, with Play highlighted; OK once more carries on.
        press("ok")
        expectShown("Subtitles", "OK again keeps the controls open")
        // (The demo channel has no real video, so whether it shows Play or Pause depends on the test player.)
        if (!focusedText().contains("Pause") && !focusedText().contains("Play")) {
            problems += "OK again should pause and highlight Play, but focus was on \"${focusedText()}\""
        }
        shot("09b2-paused")
        press("ok")
        if (!focusedText().contains("Pause") && !focusedText().contains("Play")) {
            problems += "OK on Play/Pause moved focus to \"${focusedText()}\""
        }
        // Down to the options, on the first of them.
        press("down")
        expectFocus("From the start", "Down from Play goes to the first option: here, the programme from its beginning")
        shot("09b7-player-options")
        // Atlas News comes in two copies: the Stream button lists them, and choosing one plays it first from then on.
        moveTo("Stream", "right", max = 8, step = "Along the options to Stream")
        press("ok")
        expectShown("Automatic (best quality first)", "The Stream list offers the usual order")
        expectShown("Atlas News FHD", "The Stream list shows the FHD copy")
        expectShown("Atlas News HD", "The Stream list shows the HD copy")
        expectShown("Playing now", "The Stream list says which copy is playing")
        shot("09b5-stream-copies")
        // Choose the HD copy: it's then marked as the one that plays first.
        moveTo("Atlas News HD", "down", max = 4, step = "Down the Stream list to the HD copy")
        press("ok")
        expectHidden("Automatic (best quality first)", "Choosing a copy closes the list")
        expectFocus("Stream", "Closing the Stream list goes back to its button")
        press("ok")
        expectShown("Plays first", "The chosen copy is marked as playing first")
        // Back to the usual order.
        moveTo("Automatic", "up", max = 4, step = "Up the Stream list to Automatic")
        press("ok")
        // The star adds the channel to Favourites, and takes it off again.
        fun starSays() = when {
            isShown("In Favourites") -> "in"
            isShown("Add to Favourites") -> "out"
            else -> null
        }
        moveTo("Favourites", "right", max = 6, step = "Along the options to Favourites")
        val starBefore = starSays()
        if (starBefore == null) problems += "Along the controls to the favourite star: it should say what it does"
        press("ok")
        if (starSays() == starBefore) problems += "The star should add or remove the channel from Favourites"
        shot("09b4-favourite-star")
        press("ok")
        if (starSays() != starBefore) problems += "The star again should undo it"
        // The Audio panel has the volume boost, kept for this channel.
        moveTo("Audio", "left", max = 8, step = "Back along the controls to Audio")
        press("ok")
        expectShown("Volume boost", "The Audio panel has a volume boost")
        expectShown("Kept for this channel", "The Audio panel says its choices are kept for the channel")
        shot("09b6-audio-boost")
        press("back")
        // Picture has its own button on live TV too (it used to be at the bottom of Audio).
        press("right")
        expectFocus("Picture", "Picture is next to Audio on live TV")
        press("ok")
        expectShown("Zoom to fill", "Live TV's picture can be zoomed")
        press("back")
        // The last button, Sleep, is on screen and can be reached.
        moveTo("Sleep", "right", max = 12, step = "Along the controls to Sleep")
        expectButtonsFit("Moved along to Sleep")
        press("ok")
        expectShown("Sleep 30m", "Sleep sets 30 minutes")
        shot("09b3-sleep-timer")
        press("ok", "ok", "ok", "ok")
        expectFocus("Sleep", "Sleep goes back to off")
        moveTo("Subtitles", "left", step = "Back along the controls to Subtitles")
        press("ok")
        expectShown("Off", "The subtitles menu")
        expectShown("isn't sending any subtitles", "The subtitles menu explains there are none")
        shot("09c-subtitles-menu")
        press("back", "back")
        expectHidden("Subtitles", "Back closes the menu, then the controls")
        // Back from full-screen TV goes straight into the guide, on the channel playing and what's on now.
        press("back")
        expectPanel(open = false, step = "Back from full-screen TV")
        expectHidden("Favourites", "Back from TV: the guide shows the playing channel's listings")
        expectShown("· Atlas News", "Back from TV lands on the channel playing")
        expectShown("On now", "Back from TV lands on what's on now")
        if (isCategory(focusedText())) problems += "Back from TV should land in the listings, not on \"${focusedText()}\""
        shot("10b-guide-on-playing-channel")
        press("back")
        expectFocus("News", "Back from there goes to the playing channel's category")
        press("back")
        expectFocus("TV guide", "Back from the categories goes to the menu")
        expectPanel(open = true, step = "Back to the menu with the picture showing")
        shot("10-picture-in-panel")
        press("down")
        expectFocus("Recents", "Down the menu with the picture showing")
    }

    /** The start-up screen (Android draws it from the window background, so it's drawn here directly). */
    @Test fun startScreen() {
        val splash = androidx.core.content.ContextCompat.getDrawable(app, SplashRes) ?: return fail("No start-up screen")
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        splash.setBounds(0, 0, 1920, 1080)
        splash.draw(Canvas(bitmap))
        File(outDir, "00-start-screen.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** With nothing playing, the picture spot in the menu names the last channel watched. */
    @Test fun menuPictureSpotNamesLastChannel() {
        open(Dest.HOME)
        expectShown("Last watched: Meridian One", "The menu's picture spot names the last channel watched")
        shot("01b-menu-last-channel")
    }

    /** Holding Down on the menu, then letting go: it stops where it was let go, without jumping back a place. */
    @Test fun menuHold() {
        open(Dest.HOME)
        expectFocus("Home", "The menu starts on Home")
        // What a remote sends while Down is held: the press, quick repeats, then letting go.
        rule.runOnUiThread {
            val code = android.view.KeyEvent.KEYCODE_DPAD_DOWN
            val t = android.os.SystemClock.uptimeMillis()
            for (repeat in 0..4) {
                sendKey(android.view.KeyEvent(t, t + repeat * 50L, android.view.KeyEvent.ACTION_DOWN, code, repeat))
            }
        }
        settle(2)
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            sendKey(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN, 0))
        }
        settle()
        expectFocus("Documentaries", "Holding Down five places and letting go stays there")
        settle()
        expectFocus("Documentaries", "A moment later, still there")
    }

    /** The channel on the guide row that has focus, read from the channel names beside the listings. */
    private fun focusedChannel(): String {
        val focused = rule.onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull() ?: return "(nothing focused)"
        val y = focused.boundsInRoot.center.y
        return rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.right <= focused.boundsInRoot.left && y in it.boundsInRoot.top..it.boundsInRoot.bottom }
            .sortedBy { it.boundsInRoot.left }
            .joinToString(" ") { textOf(it) }
            .ifBlank { "(no channel beside it)" }
    }

    /** Holds Up or Down for the given number of the remote's repeats (one every 50 ms), then lets go. */
    private fun holdKey(code: Int, repeats: Int) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            for (repeat in 0..repeats) {
                sendKey(android.view.KeyEvent(t, t + repeat * 50L, android.view.KeyEvent.ACTION_DOWN, code, repeat))
            }
            sendKey(android.view.KeyEvent(t, t + repeats * 50L + 20, android.view.KeyEvent.ACTION_UP, code, 0))
        }
        settle()
    }

    /** A big, untidy guide: opening it, moving around, sliding in time and changing category mustn't crash. */
    @Test fun largeGuide() {
        runBlocking(Dispatchers.IO) { DemoData.fillLarge(app.container) }
        open(Dest.HOME)
        // In from the menu with OK, and with Right; from Home's shortcut.
        press("down", "ok")
        expectShown("All channels", "OK on TV guide opens the guide")
        press("ok")
        val top = focusedChannel()
        println("  top of the guide: \"$top\"")
        press("down", "down", "down", "down", "down", "down", "down", "down", "down", "down", "down", "down")
        press("left", "left", "left", "right", "right", "right", "right", "right")
        shot("07d-large-guide")
        // Holding Down runs through a long list quickly: every repeat of the remote moves on, and
        // after a second and a half, two channels at a time. Two seconds held: 1 + 30 + 2×10 = 51 channels.
        holdKey(android.view.KeyEvent.KEYCODE_DPAD_DOWN, 8)
        val before = focusedChannel()
        val start = Regex("Extra Channel (\\d+)").find(before)?.groupValues?.get(1)?.toInt()
        if (start == null) problems += "Holding Down: expected to be on an extra channel first, but it was \"$before\""
        holdKey(android.view.KeyEvent.KEYCODE_DPAD_DOWN, 40)
        val after = focusedChannel()
        println("  held Down for 2 seconds: from \"$before\" to \"$after\"")
        if (start != null) expectChannel(after, "Extra Channel ${start + 51}", "Holding Down for 2 seconds moves 51 channels")
        shot("07k-guide-held-down")
        // And back up the same way, a shorter hold: 1 + 20 = 21 channels.
        holdKey(android.view.KeyEvent.KEYCODE_DPAD_UP, 20)
        val back = focusedChannel()
        println("  held Up for 1 second: to \"$back\"")
        if (start != null) expectChannel(back, "Extra Channel ${start + 30}", "Holding Up for 1 second moves 21 channels")
        // Back, far down the list: moved to another time, the first Back returns to now; then the next
        // jumps to the top channel; and Back there, to the categories.
        press("back")
        if (focusedChannel() != top) press("back")
        val atTop = focusedChannel()
        println("  Back from far down the list: \"$atTop\"")
        if (atTop != top) problems += "Back far down the list should jump to the top channel \"$top\", but it was on \"$atTop\""
        shot("07l-guide-back-to-top")
        press("back")
        if (!isCategory(focusedText())) problems += "Back on the top channel should go to the categories, but focus was on \"${focusedText()}\""
        // After scrolling down the listings, hovering another category (one with lots of channels)
        // shows its listings at now.
        moveTo("Entertainment", "down", max = 4, step = "Down the categories to Entertainment")
        shot("07j-guide-hover-after-scrolling")
        // A category far down the list, then back to it.
        repeat(29) { press("down") }
        expectFocus("Group 23", "Far down the categories")
        press("ok", "down", "back", "back")
        expectFocus("Group 23", "Back from a far-down category's listings returns to it (via its top channel)")
        press("back")
        expectFocus("TV guide", "Back again goes to the side menu")
        press("right")
        expectFocus("Group 23", "Right from the menu returns to the chosen category")
        press("back", "back")
        press("down", "right", "ok", "back", "back")
    }

    @Test fun reminders() {
        open(Dest.GUIDE)
        press("right", "ok")
        // Right moves to the next programme, still to come.
        press("right")
        expectShown("OK to set a reminder", "A programme still to come offers a reminder")
        press("ok")
        expectShown("Reminder set", "OK sets the reminder")
        shot("07f-guide-reminder")
        // Up from the top channel reaches the days.
        press("up")
        expectFocus("Today", "Up from the top channel lands on today")
        press("right")
        expectFocus("Tomorrow", "Along the days to Tomorrow")
        press("ok")
        shot("07g-guide-tomorrow")
    }

    @Test fun myList() {
        val now = System.currentTimeMillis()
        app.container.myList.toggleReminder(
            Reminder("1|meridian one", "Meridian One", null, "Quiz at Nine", now + 3_600_000, now + 7_200_000),
        )
        app.container.myList.toggleWatch(WatchItem("movie", "Harbour of Glass", null, "http://demo.invalid/movie/demo/demo/2.mkv", now))
        app.container.myList.toggleWatch(WatchItem("series", "Cobalt Street", null, "", now))
        // Watched to the end: a tick; a series with episodes added since last time: a badge.
        app.container.watched.mark("http://demo.invalid/movie/demo/demo/2.mkv", true)
        app.getSharedPreferences("new_episodes", 0).edit().putStringSet("flagged", setOf("series|cobalt street")).commit()
        open(Dest.MY_LIST)
        press("right")
        expectShown("Quiz at Nine", "My list shows reminders")
        expectShown("Harbour of Glass", "My list shows the watchlist")
        expectShown("NEW EPISODES", "A series with new episodes is flagged")
        shot("28-my-list")
    }

    @Test fun newEpisodeTonight() {
        app.container.myList.toggleWatch(WatchItem("series", "Cobalt Street", null, "", System.currentTimeMillis()))
        open(Dest.HOME)
        settle()
        settle()
        val airing = runBlocking { app.container.airingToday.today(app.container.myList.watchlist.value) }
        if (airing.none { it.item.name == "Cobalt Street" && it.episode.code == "S2 E5" }) {
            problems += "TVmaze's next episode of Cobalt Street (S2 E5, tonight) wasn't found: $airing"
        }
        val title = runBlocking(Dispatchers.IO) { app.container.channels.findTitle("series", "Cobalt Street", "") }
        if (title == null) problems += "Cobalt Street (in My list) wasn't found in the playlist"
        // Scroll Home down to the row (it sits below Continue watching and My list).
        val row = androidx.compose.ui.test.hasText("On TV today", ignoreCase = true)
        val lists = rule.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction())
        for (i in 0 until lists.fetchSemanticsNodes().size) {
            if (runCatching { lists[i].performScrollToNode(row) }.isSuccess) break
        }
        settle(3)
        if (rule.onAllNodesWithText("On TV today", ignoreCase = true).fetchSemanticsNodes().isEmpty()) {
            problems += "Rows on Home: " + rule.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes().map { textOf(it) }.take(40)
        }
        expectShown("On TV today", "Home has a row for series in My list with an episode out today")
        expectShown("S2 E5", "The row says which episode")
        shot("28a-new-episode-tonight")
    }

    /** Background work holds off while keys are pressed, and the box's memory decides the buffer size. */
    @Test fun quietWhileBrowsing() {
        open(Dest.HOME)
        press("down")
        if (!Quiet.busy()) problems += "Background work should hold off just after a key is pressed"
        BoxMemory.isSmall(app)
    }

    /** TMDB pictures are fetched at the size shown, and the speed test's posters line says how many. */
    @Test fun smallerTmdbPictures() {
        open(Dest.FILMS)
        PictureStats.reset()
        PictureStats.fromTmdb.set(3)
        PictureStats.madeSmaller.set(2)
        val line = PictureStats.summary()
        if ("3 TMDB pictures, 2 fetched smaller" !in line) problems += "Posters line should count smaller TMDB pictures: $line"
        PictureStats.reset()
        if ("none hosted by TMDB" !in PictureStats.summary()) problems += "Posters line should say when no pictures come from TMDB"
        // The walkthrough swaps in a plain picture loader, so check the one Skyfall itself builds.
        val loader = app.newImageLoader()
        if (loader.components.interceptors.none { it === SmallerPictures }) problems += "Picture loader should fetch TMDB pictures at the size shown"
        if (loader.components.interceptors.none { it === PosterCopies }) problems += "Picture loader should keep small copies of provider pictures"
        if (loader.components.interceptors.firstOrNull() !== FailedPictures) problems += "Pictures that can't be had should be dealt with first of all"
        if (loader.components.interceptors.lastOrNull() !== NotWhileFlyingPast) problems += "Pictures flying past should be held back last of all"
        PictureStats.waited.set(9)
        PictureStats.stayed.set(2)
        if ("7 flew past" !in PictureStats.summary() && PictureStats.unpacked.get() > 0) problems += "Posters line should say how many flew past: ${PictureStats.summary()}"
        PictureStats.reset()
        loader.shutdown()
    }

    /** The speed test names the box and says where the time went in slow frames. */
    @Test fun speedTestExplainsSlowFrames() {
        open(Dest.FILMS)
        val box = SpeedTest.box(rule.activity.window.decorView)
        if (!box.startsWith("Box: ") || " Hz" !in box) problems += "Speed test should name the box: $box"
        val watch = FrameWatch("test")
        watch.slow = 2
        watch.waitNs = 4_000_000
        watch.appNs = 28_000_000
        watch.handNs = 12_000_000
        watch.syncNs = 2_000_000
        watch.commandNs = 6_000_000
        watch.chipNs = 20_000_000
        watch.chipKnown = true
        val split = watch.split()
        if (split != "slow frames spent 2 ms waiting, 14 ms on Skyfall's work, 6 ms handing over (1 ms getting ready, 3 ms giving orders, 2 ms waiting for the screen), 10 ms in the graphics chip") {
            problems += "Slow frames should be split into where the time went: $split"
        }
        watch.clearSplit()
        if (watch.split() != null) problems += "A fresh count should have no slow frames"
        // Pressing Down on Films while the speed test listens: each key's handling is timed and split.
        KeyTrace.active = true
        KeyTrace.reset()
        rule.runOnUiThread {
            KeyTrace.begin()
            rule.activity.window.decorView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            KeyTrace.end()
            rule.activity.window.decorView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        }
        KeyTrace.active = false
        // The with-and-without comparison: each part can be left out and put back without trouble.
        if (GpuProbe.hide != null) problems += "Nothing should be left out of the screen outside the speed test"
        for (part in GpuProbe.Part.entries) {
            GpuProbe.hide = part
            rule.waitForIdle()
        }
        GpuProbe.hide = null
        rule.waitForIdle()
        watch.allFrames = 4
        watch.allChipNs = 40_000_000
        watch.frames = 20
        watch.late = 5
        val compared = SpeedTest.lateAndChip(watch)
        if (compared != "25% late, graphics chip 10 ms a frame") problems += "Comparison line should read plainly: $compared"
        // Where a provider's answer time went, in plain words.
        val steps = CallSteps.Steps().apply {
            addressMillis = 120; connectMillis = 300; newConnections = 2; answerMillis = 1500; requests = 2
        }.describe()
        if (steps != "address 120 ms, connecting 300 ms (2 new), provider working 1500 ms, handed over once") {
            problems += "Provider's answer should be split into steps: $steps"
        }
        val keys = KeyTrace.summary()
        if (keys == null || !keys.startsWith("each key took ")) problems += "Speed test should time each key: $keys"
        if (keys != null && "finding the next item" !in keys) problems += "Speed test should split a key into finding and after moving: $keys"
        KeyTrace.reset()
    }

    /** The speed test's results run off the bottom of the screen: Down walks through them, scrolling. */
    @Test fun speedTestResultsScroll() {
        val lines = listOf("Run Wed 2 Dec 21:18", "Box: Test box, Android 14, 1920 x 1080 at 59 Hz, 1.4 GB") +
            (1..14).map { "Step $it: 40% of frames late, worst 33 ms" } + "Films categories compared: as normal: 40% late"
        app.getSharedPreferences("speed_test", android.content.Context.MODE_PRIVATE).edit()
            .putString("latest", lines.joinToString("\n")).commit()
        open(Dest.SETTINGS)
        press("right")
        repeat(10) { if (!focusedText().contains("Updates and diagnostics", ignoreCase = true)) press("down") }
        expectFocus("Updates and diagnostics", "Down to Updates and diagnostics")
        press("right")
        // Right lands level with the section name, which may be above or below the button.
        repeat(20) { if (!focusedText().contains("Run speed test", ignoreCase = true)) press("up") }
        repeat(10) { if (!focusedText().contains("Run speed test", ignoreCase = true)) press("down") }
        expectFocus("Run speed test", "Down to Run speed test")
        repeat(3) { if (!focusedText().contains("Box: Test box", ignoreCase = true)) press("down") }
        expectFocus("Box: Test box", "Down from Run speed test goes into the results")
        repeat(20) { if (!focusedText().contains("Films categories compared", ignoreCase = true)) press("down") }
        expectFocus("Films categories compared", "Down reaches the last result line")
        expectShown("Films categories compared", "The last result line scrolls into view")
        shot("22f-speed-test-results")
        press("left")
        expectFocus("Updates and diagnostics", "Left from the results returns to Updates and diagnostics")
    }

    @Test fun copiesShowTags() {
        runBlocking(Dispatchers.IO) {
            val db = app.container.database
            val pid = db.playlists().getAllBlocking().first().id
            db.channels().insertAllBlocking(
                listOf("EN - Copper Sky (2022)" to 1901L, "4K - Copper Sky (2022) [HDR]" to 1902L).map { (name, id) ->
                    ChannelEntity(
                        playlistId = pid, kind = ChannelEntity.KIND_MOVIE, name = name, baseName = name,
                        variantKey = name.lowercase(), quality = 1, url = "http://demo.invalid/movie/$id.mkv",
                        remoteId = id, logo = null, groupName = "Thriller", number = 0, guideId = null, epgId = null, position = id.toInt(),
                    )
                },
            )
            db.playlists().updateBlocking(db.playlists().getBlocking(pid)!!.copy(refreshedAt = System.currentTimeMillis()))
        }
        open(Dest.SEARCH)
        press("right")
        press("ok")
        type("copper")
        settle()
        expectShown("Copper Sky", "Search finds the film")
        if (rule.onAllNodesWithText("EN - Copper Sky", substring = true).fetchSemanticsNodes().isNotEmpty()) {
            problems += "Film names should be shown tidy, without the provider's \"EN - \" in front"
        }
        // Its copies are one result: the best version (4K), saying so and how many versions there are.
        val results = runBlocking(Dispatchers.IO) { app.container.channels.search("copper").count { it.name.contains("Copper Sky") } }
        if (results != 1) problems += "The film's copies should be one result, but there were $results"
        expectShown("4K · HDR · 3 versions", "The result says its best version's quality and how many versions there are")
        shot("18c-search-copies")
        // Its versions, best first: the 4K one (no language marked counts as English), then the English HD one.
        runBlocking(Dispatchers.IO) {
            val shown = app.container.channels.search("copper").first { it.name.contains("Copper Sky") }
            val versions = app.container.channels.versionsOf(shown).map { it.name }
            if (versions.size != 3 || !versions.first().startsWith("4K") || versions[1] != "EN - Copper Sky (2022)") {
                problems += "Copper Sky's versions should be the 4K one, then the English one, then the rest, but were $versions"
            }
        }
    }

    /**
     * The provider lists the second film under the first one's name, so Skyfall joined them: said on the film's
     * page, that copy leaves it for the right film, and can be put back.
     */
    @Test fun wrongFilm() {
        val db = app.container.database
        val url = "http://demo.invalid/movie/demo/demo/1903.mkv"
        val listed = "EN - Copper Sky (2022) [4K]"
        runBlocking(Dispatchers.IO) {
            val pid = db.playlists().getAllBlocking().first().id
            db.channels().insertAllBlocking(
                listOf(
                    ChannelEntity(
                        playlistId = pid, kind = ChannelEntity.KIND_MOVIE, name = listed, baseName = listed,
                        variantKey = ChannelVariants.keyOf(listed), url = url,
                        remoteId = 1903L, logo = null, groupName = "Thriller", number = 0, guideId = null, epgId = null, position = 1903,
                    ),
                ),
            )
            db.playlists().updateBlocking(db.playlists().getBlocking(pid)!!.copy(refreshedAt = System.currentTimeMillis()))
        }
        val demo = app.container.testResponder!!
        app.container.testResponder = okhttp3.Interceptor { chain ->
            val path = chain.request().url.encodedPath
            fun reply(body: String) = okhttp3.Response.Builder()
                .request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toByteArray().toResponseBody("application/json".toMediaType())).build()
            val first = """"id":5011,"title":"Copper Sky","release_date":"2022-03-01","vote_count":900"""
            val second = """"id":7999,"title":"Copper Sky 2","release_date":"2025-03-01","vote_count":400"""
            when {
                chain.request().url.host != "api.themoviedb.org" -> demo.intercept(chain)
                path.endsWith("/search/movie") -> reply("""{"results":[{$first},{"id":7998,"title":"A Copper Sky at Night","release_date":"1999-03-01","vote_count":5000},{$second}]}""")
                path.endsWith("/movie/5011") -> reply("""{$first,"overview":"A retired marshal is pulled back for one last job."}""")
                path.endsWith("/movie/7999") -> reply("""{$second,"overview":"The marshal rides again.","runtime":118}""")
                else -> demo.intercept(chain)
            }
        }
        fun names() = runBlocking(Dispatchers.IO) { app.container.channels.search("copper").map { it.name } }
        fun stored() = runBlocking(Dispatchers.IO) { db.channels().vodByUrls(listOf(url)).map { it.name } }
        if (names().size != 1) problems += "To begin with the two are one film, but were ${names()}"
        // A remote, not a finger: pop-ups opened from here on show their highlight.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

        open(Dest.SEARCH)
        press("right")
        press("ok")
        type("copper")
        press("back")
        press("down")
        press("ok")
        expectFocus("Play", "The film's page")
        moveTo("Wrong film?", "right", step = "Along to Wrong film?")
        press("ok")
        settle()
        expectShown(listed, "It says what the provider calls this copy")
        expectPopUpFocus("It plays a different film", "The first choice is highlighted")
        popUpShot("18d-wrong-film")
        popUpPress("ok")
        expectPopUpFocus("plays now", "Which copy: the one that plays now is highlighted")
        popUpShot("18e-wrong-film-copy")
        popUpPress("ok")
        settle()
        expectPopUpFocus("Copper Sky 2 (2025)", "The rest of the series is offered first")
        popUpShot("18f-wrong-film-which")
        popUpPress("ok")
        settle()
        expectShown("Now listed as Copper Sky 2 (2025)", "It says what's happened")
        expectPopUpFocus("Open Copper Sky 2", "Opening it is highlighted")
        popUpShot("18g-wrong-film-done")
        if (stored() != listOf("Copper Sky 2 (2025) [EN] [4K]")) problems += "The copy should have the right name, but is ${stored()}"
        if (names().size != 2) problems += "They should be two films now, but were ${names()}"
        popUpPress("right", "ok")
        settle()
        expectFocus("Play", "Staying on the first film")
        expectHidden("Version:", "The first film has one copy left")
        shot("18h-wrong-film-first")

        // The second film has its own page and details, and can go back to what the provider said.
        press("back")
        moveTo("copper", "up", max = 3, step = "Up to what was searched for")
        if (rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()) press("up", "ok")
        type("copper sky 2")
        press("back")
        press("down")
        press("ok")
        settle()
        expectShown("The marshal rides again", "The second film's own page")
        shot("18i-wrong-film-moved")
        moveTo("Wrong film?", "right", step = "Along to Wrong film? again")
        press("ok")
        settle()
        expectShown(listed, "Still says what the provider calls it")
        popUpPress("down", "down")
        expectPopUpFocus("Go back to your provider's name", "Down to going back")
        popUpShot("18j-wrong-film-back")
        popUpPress("ok")
        settle()
        expectShown("your provider's own name for it again", "It says it's gone back")
        if (stored() != listOf(listed)) problems += "The provider's name should be back, but it's ${stored()}"
        if (names().size != 1) problems += "They should be one film again, but were ${names()}"
        app.container.testResponder = demo
    }

    @Test fun missingChannelLogos() = runBlocking<Unit>(Dispatchers.IO) {
        val db = app.container.database
        val pid = db.playlists().getAllBlocking().first().id
        db.channels().insertAllBlocking(
            listOf(
                ChannelEntity(
                    playlistId = pid, kind = ChannelEntity.KIND_LIVE, name = "UK: Kestrel News HD", baseName = "UK: Kestrel News",
                    variantKey = "kestrel news", quality = 1, url = "http://demo.invalid/live/demo/demo/900.ts",
                    remoteId = 900L, logo = null, groupName = "News", number = 190, guideId = null, epgId = null, position = 900,
                ),
            ),
        )
        db.playlists().updateBlocking(db.playlists().getBlocking(pid)!!.copy(refreshedAt = System.currentTimeMillis()))
        app.container.channels.findMissingLogos()
        val logo = app.container.channels.lineup().channels.firstOrNull { it.name.contains("Kestrel News") }?.logo
        if (logo != "https://demo.invalid/kestrel-news.png") problems += "A channel without a logo should get one from the channel library, but had $logo"
    }

    /** A second provider: its copy of a film says whose it is, and the same channel joins up with the first's. */
    @Test fun secondProvider() {
        runBlocking<Unit>(Dispatchers.IO) {
            val db = app.container.database
            val first = db.playlists().getAllBlocking().first()
            val second = db.playlists().insertBlocking(
                PlaylistEntity(name = "Second provider", type = PlaylistEntity.TYPE_M3U, address = "http://demo2.invalid/list.m3u", addedAt = System.currentTimeMillis(), refreshedAt = System.currentTimeMillis()),
            )
            db.channels().insertAllBlocking(
                listOf(
                    ChannelEntity(
                        playlistId = second, kind = ChannelEntity.KIND_LIVE, name = "Meridian One FHD", baseName = "Meridian One",
                        variantKey = "meridian one", quality = 3, url = "http://demo2.invalid/live/1.ts",
                        remoteId = null, logo = null, groupName = "Entertainment", number = null, guideId = null, epgId = null, position = 1,
                    ),
                    ChannelEntity(
                        playlistId = second, kind = ChannelEntity.KIND_MOVIE, name = "Copper Sky", baseName = "Copper Sky",
                        variantKey = "copper sky", url = "http://demo2.invalid/movie/1.mkv",
                        remoteId = null, logo = null, groupName = "Thriller", number = null, guideId = null, epgId = null, position = 2,
                    ),
                ),
            )
            db.playlists().updateBlocking(first.copy(refreshedAt = System.currentTimeMillis()))
            val meridian = app.container.channels.lineup().channels.filter { it.name == "Meridian One" }
            if (meridian.size != 1 || meridian.first().providers != 2 || meridian.first().variantIds.size < 2) {
                problems += "The same channel from two providers should be one channel with both copies, but was $meridian"
            }
        }
        open(Dest.SEARCH)
        press("right")
        press("ok")
        type("copper")
        settle()
        // Its copies from both providers are one result, saying how many versions there are (whose each is shows in Versions).
        expectShown("2 versions", "A film from two providers is one result with two versions")
        shot("23-second-provider-search")
        // Kept separate when asked.
        runBlocking<Unit>(Dispatchers.IO) {
            app.container.settings.setLinkProviders(false)
            app.container.channels.setLinkProviders(false)
            val meridian = app.container.channels.lineup().channels.filter { it.name == "Meridian One" }
            if (meridian.size != 2) problems += "Kept separate, each provider's Meridian One should be listed, but found ${meridian.size}"
            app.container.settings.setLinkProviders(true)
        }
    }

    /** Catch-up on a channel with two copies: if the first won't play the programme, the other copy is tried. */
    @Test fun catchupTriesOtherCopies() = runBlocking<Unit>(Dispatchers.IO) {
        val db = app.container.database
        val first = db.channels().getBlocking(app.container.channels.lineup().channels.first { (it.catchupDays ?: 0) > 0 }.variantIds.first())!!
        db.channels().insertAllBlocking(
            listOf(first.copy(id = 0, name = first.baseName + " SD", quality = 1, url = first.url.replace(".ts", "-sd.ts"), remoteId = 9_900L)),
        )
        db.playlists().updateBlocking(db.playlists().getBlocking(first.playlistId)!!.copy(refreshedAt = System.currentTimeMillis()))
        val channel = app.container.channels.lineup().channels.first { first.id in it.variantIds }
        val programme = ProgrammeEntity(
            playlistId = first.playlistId, channelGuideId = channel.guideId ?: "x",
            start = System.currentTimeMillis() - 7_200_000, stop = System.currentTimeMillis() - 3_600_000, title = "Earlier",
        )
        val item = app.container.playlists.catchupItem(channel, programme, preferId = null)
        if (item.alternatives.size != channel.variantIds.size - 1) {
            problems += "Catch-up should keep the channel's other copies to try, but had ${item.alternatives.size} of ${channel.variantIds.size - 1}"
        }
        if (item.alternatives.any { it.catchupPlan == null }) problems += "Each other copy should be a catch-up of the same programme"
    }

    @Test fun reminderPopup() {
        val now = System.currentTimeMillis()
        app.container.myList.toggleReminder(
            Reminder("1|meridian one", "Meridian One", null, "Quiz at Nine", now + 30_000, now + 3_600_000, "Tonight's quiz."),
        )
        open(Dest.HOME)
        expectShown("Watch now", "A reminder pops up as its programme starts")
        expectShown("Quiz at Nine", "The pop-up names the programme")
        shot("29-reminder-popup")
    }

    @Test fun sport() {
        open(Dest.SPORT)
        press("right")
        expectFocus("All sport", "Into Sport")
        expectShown("Football", "Sport sorts events by sport")
        moveTo("Football", "right", step = "Along to Football")
        press("ok")
        expectShown("Harbour City v Kestrel United", "Sport finds matches in the guide")
        expectHidden("Cricket: Second Test", "The Football filter shows only football")
        // The live score from ESPN, on the match's card (when the demo guide has it on now: the demo's
        // channels take turns through the day).
        val time = System.currentTimeMillis()
        val onNow = runBlocking { app.container.channels.sport() }.any { it.title.contains("Harbour City") && time in it.start until it.stop }
        if (onNow) {
            expectShown("HAR 2–1 KES", "A match on now shows its live score")
            expectShown("· 20'", "The live score says how far into the match it is")
        } else {
            println("  the demo match isn't on now, so its live score isn't checked this time")
            expectHidden("HAR 2–1 KES", "A match not on now shows no score")
        }
        shot("30-sport")
    }

    /** A channel the channel check found not working is left off the Sport tab (it stays in the guide). */
    @Test fun sportLeavesOutChannelsNotWorking() {
        val sport1 = runBlocking { app.container.channels.lineup() }.channels.first { it.name.startsWith("Atlas Sport 1") }
        // (As the check marks them; its marks were read as Skyfall opened.)
        val marks = app.container.channelCheck.let { check -> check.javaClass.getDeclaredField("deadState").apply { isAccessible = true }.get(check) }
        @Suppress("UNCHECKED_CAST")
        (marks as kotlinx.coroutines.flow.MutableStateFlow<Set<String>>).value = setOf(sport1.key)
        open(Dest.SPORT)
        expectHidden("Harbour City v Kestrel United", "A match only on a channel that isn't working is left off Sport")
        expectShown("left out", "Sport says channels that aren't working are left out")
        shot("30b-sport-not-working-left-out")
    }

    @Test fun catchup() {
        open(Dest.GUIDE)
        press("right", "ok")
        expectFocus("", "Into the listings")
        // Left goes back in time; past programmes on catch-up channels can be played again.
        var found = false
        repeat(6) {
            if (!found) {
                press("left")
                found = rule.onAllNodesWithText("Catch-up · OK to watch from the start", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        if (!found) problems += "Left in the guide didn't reach a catch-up programme"
        shot("07b-guide-catch-up")
        press("ok")
        expectShown("Meridian One ·", "OK on a past programme plays it from the start")
        shot("07c-catch-up-playing")

        // The controls: Up goes to the progress bar; Left/Right move a marker along it.
        press("ok")
        press("up")
        expectShown("Left/Right to move along", "Up from the controls highlights the progress bar")
        // Catch-up moves a minute at a time (the server works in whole minutes).
        press("right", "right")
        expectShown("2:00", "Right moves along the programme a minute at a time")
        shot("07e-catch-up-scrub")
    }

    @Test fun movieNight() {
        open(Dest.MOVIE_NIGHT)
        press("right")
        expectFocus("Let's start", "Into Movie night")
        shot("25b-movie-night-intro")
        press("ok")
        expectShown("QUESTION 1 OF 10", "The first question")
        expectFocus("A film", "The first answer is highlighted")
        shot("26-movie-night-question")
        // Answer all ten with the first choice each time.
        repeat(10) { press("ok") }
        expectShown("YOUR SHORTLIST", "A shortlist after the last question")
        expectHidden("Ember Valley", "Titles already watched are left out")
        expectShown("★", "The shortlist shows ratings")
        expectShown("1h", "The shortlist shows running times")
        shot("27-movie-night-shortlist")
        press("right")
        expectShown("YOUR SHORTLIST", "Moving along the shortlist")
        press("ok")
        expectFocus("Play", "OK on a pick opens its page")
        press("back")
        expectShown("YOUR SHORTLIST", "Back from the page returns to the shortlist")
        press("back")
        expectShown("QUESTION 10 OF 10", "Back from the shortlist goes to the last question")

        // Same answers, different titles.
        press("ok")
        expectShown("YOUR SHORTLIST", "The shortlist again")
        moveTo("Show me others", "right", max = 12, step = "Along to Show me others")
        press("ok")
        if (!isShown("YOUR SHORTLIST") && !isShown("That's everything")) problems += "Show me others gave neither titles nor a message"
        shot("27b-movie-night-others")

        // Home from the shortlist.
        if (isShown("YOUR SHORTLIST")) {
            moveTo("Show me others", "right", max = 12, step = "Back along to Show me others")
            moveTo("Home", "down", max = 3, step = "Down to Home")
            press("ok")
            expectHidden("YOUR SHORTLIST", "Home leaves Movie night")
            expectShown("CARRY ON WATCHING", "Home from the shortlist goes Home")
        }
    }

    /** The crash note says which box it was, where the cause was, and never carries addresses. */
    @Test fun crashNote() {
        val cause = IllegalStateException("bad state at http://user:secret@example.invalid/live/1.ts")
        val error = RuntimeException("Wrapped", cause)
        val note = CrashLog.describe(app, Thread.currentThread(), error)
        if ("Caused by IllegalStateException" !in note) problems += "The crash note should name the underlying cause"
        if (android.os.Build.MODEL !in note) problems += "The crash note should name the TV box model"
        if ("secret" in note || "example.invalid" in note) problems += "The crash note must not contain addresses"
        // Nothing recorded by Android means nothing is noted.
        CrashLog.clear(app)
        CrashLog.noteExitReason(app)
        if (CrashLog.read(app) != null) problems += "No exit reason should leave no crash note"
    }

    /** Back after moving to another time in the guide returns to what's on now, on the same channel. */
    @Test fun guideBackToNow() {
        open(Dest.GUIDE)
        press("right", "ok")
        press("down")
        val channel = focusedText()
        press("left", "left", "left", "left")
        shot("07h-guide-earlier")
        press("back")
        expectShown("On now", "Back returns to what's on now")
        expectHidden("Favourites", "Back to now stays in the listings")
        shot("07i-guide-back-to-now")
        if (channel.isEmpty()) problems += "No programme was highlighted before moving back in time"
        // Then (on the second channel) Back goes to the top channel, and Back again to the categories.
        press("back")
        expectHidden("Favourites", "Back on the second channel goes to the top channel, still in the listings")
        press("back")
        expectShown("Favourites", "Back again goes to the categories")
    }

    /** Holding Left on a programme jumps back a day, to the same time; Back returns to now. */
    @Test fun guideHoldForDays() {
        open(Dest.GUIDE)
        press("right", "ok")
        press("down")
        expectShown("Hold ◀ ▶ to change day", "The guide says Left and Right can be held to change day")
        val channel = focusedText()
        holdKey(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        expectShown("Keep holding to go further", "Holding Left shows the day jumped to")
        expectShown("◀  Yesterday  ▶", "Holding Left jumps to yesterday")
        shot("07j-guide-hold-for-yesterday")
        settle()
        if (focusCount() == 0) problems += "After jumping a day, a programme should still be highlighted"
        if (focusedText() == channel) println("  (same programme text after the jump: $channel)")
        press("back")
        expectShown("On now", "Back after jumping a day returns to what's on now")
    }

    /** Favourites can be put in any order (Settings › TV guide), and the guide follows it. */
    @Test fun arrangeFavourites() {
        // The demo's favourites, in the playlist's order.
        val lineup = runBlocking(Dispatchers.IO) { app.container.channels.lineup() }
        val saved = runBlocking(Dispatchers.IO) { app.container.channels.favouriteKeys.first() }
        val favourites = lineup.channels.filter { it.key in saved }
        if (favourites.size < 2) problems += "The demo should have at least two favourites to arrange (it has ${favourites.size})"
        val first = favourites[0]
        val second = favourites[1]
        open(Dest.SETTINGS)
        press("right", "down")
        expectFocus("TV guide", "Down to the TV guide section")
        expectShown("Arrange favourites", "TV guide section can arrange favourites")
        press("right")
        moveTo(second.name, "down", max = 40, step = "Down to the second favourite")
        press("ok")
        expectShown("move · OK to put down", "OK picks a favourite up to move it")
        press("up")
        expectFocus(second.name, "Moving a favourite keeps it highlighted")
        press("ok")
        val order = FavouriteOrder.order.value
        if (order.firstOrNull() != second.key) problems += "Moving ${second.name} up should put it first, but the order was $order"
        shot("22g-arrange-favourites")
        val sorted = FavouriteOrder.sort(listOf(first, second))
        if (sorted.first().key != second.key) problems += "The guide's Favourites should follow the arranged order"
    }

    /** Settings › Backup › Sync: start syncing shows a code to type on the other boxes; it can be stopped again. */
    @Test fun syncBetweenBoxes() {
        open(Dest.SETTINGS)
        press("right")
        repeat(7) { if (!focusedText().contains("Backup and restore")) press("down") }
        expectFocus("Backup and restore", "Down to Backup and restore")
        expectShown("Sync with your other boxes", "Backup section offers sync between boxes")
        press("right")
        moveTo("Start syncing on this box", "right", max = 3, step = "Onto Start syncing")
        press("ok")
        val code = app.container.sync.code.value
        if (code == null || code.length != 6) problems += "Starting sync should make a six-character code, but it was $code"
        expectShown("Sync code", "The sync code is shown to type on the other boxes")
        code?.let { expectShown(it.chunked(3).joinToString(" "), "The code itself is on screen") }
        shot("22h-sync-code")
        moveTo("Stop syncing on this box", "right", max = 4, step = "Along to Stop syncing")
        press("ok")
        if (app.container.sync.code.value != null) problems += "Stop syncing should turn it off"
        expectShown("Join with a code", "After stopping, this box can join with a code instead")
    }

    /** Channels watched at this time of the week before are offered on Home. */
    @Test fun usualChannelsOnHome() {
        val channel = runBlocking(Dispatchers.IO) { app.container.channels.lineup() }.channels[2]
        repeat(3) { ViewingHabits.record(channel.key) }
        open(Dest.HOME)
        settle()
        // It comes after Continue watching and My list: down to it.
        press("right")
        repeat(6) {
            if (rule.onAllNodesWithText("Usually on around now").fetchSemanticsNodes().isEmpty()) press("down")
        }
        expectShown("Usually on around now", "Home offers the channels usually watched at this time")
        shot("01d-home-usually-on")
    }

    /**
     * Skip times from the databases, and what's learnt from the viewer where they don't know: choosing
     * the next episode a minute and a half before the end teaches when the series' credits start.
     */
    @Test fun skipTimesLearntFromTheViewer() = runBlocking<Unit>(Dispatchers.IO) {
        val length = 40 * 60_000L
        val item = VodItem(url = "http://demo.invalid/cobalt/s1e2.mp4", title = "Cobalt Street · S1 E2")
        val before = app.container.intros.segments(item, length)
        if (before.intro.isEmpty()) problems += "TheIntroDB's intro should be found for the episode"
        if (IntroDb.creditsStart(before, length) != length - 30_000) problems += "Without credit times, Up next should come 30 seconds before the end"
        app.container.intros.learnCredits(item, 90_000, length)
        val after = app.container.intros.segments(item, length)
        if (after.creditsLengthMs != 90_000L) problems += "Next episode chosen 90 seconds early should be learnt as the credits, but was ${after.creditsLengthMs}"
        if (IntroDb.creditsStart(after, length) != length - 90_000) problems += "Up next should then come 90 seconds before the end"
        // Another episode of the same series uses it too.
        val next = app.container.intros.segments(item.copy(url = "http://demo.invalid/cobalt/s1e3.mp4", title = "Cobalt Street · S1 E3"), length)
        if (next.creditsLengthMs != 90_000L) problems += "What's learnt should apply to the series' other episodes"
        println("  skip times from: ${app.container.intros.lastSources}")
    }

    /** Holding OK on a Home tile: quick actions without opening it (here, a channel: favourite, or off Recent channels). */
    @Test fun holdOkOnHomeTiles() {
        open(Dest.HOME)
        press("right")
        moveTo("Meridian One", "down", max = 10, step = "Down to a channel tile on Home")
        holdOk()
        expectShown("Remove from Recent channels", "Holding OK on a channel tile offers to take it off Recent channels")
        expectShown("favourites", "Holding OK on a channel tile offers to favourite it")
        shot("03c-home-tile-actions")
        rule.onNodeWithText("Cancel").performClick()
        settle()
        expectHidden("Remove from Recent channels", "Cancel closes the quick actions")
        // Holding OK on Continue watching takes it off there and then, without opening Films or Series.
        moveTo("Ember Valley", "up", max = 10, step = "Up to Continue watching")
        press("right")
        expectFocus("Cobalt Street", "Along Continue watching")
        holdOk()
        expectShown("Remove from Continue watching", "Holding OK on Continue watching offers to remove it")
        shot("03e-home-continue-watching-hold")
        rule.onNodeWithText("Remove from Continue watching").performClick()
        settle()
        expectHidden("Cobalt Street · S1 E3", "Removed from Continue watching straight from Home")
        if (focusCount() == 0) problems += "After removing a tile, the next should be highlighted"
        expectPanel(open = false, step = "After removing a tile")
    }

    /** Quit part-way through the questions. */
    @Test fun movieNightQuit() {
        open(Dest.MOVIE_NIGHT)
        press("right", "ok")
        press("ok", "ok")
        expectShown("QUESTION 3 OF 10", "Part-way through the quiz")
        moveTo("Quit quiz", "down", max = 6, step = "Down to Quit quiz")
        shot("26b-movie-night-quit")
        press("ok")
        expectHidden("QUESTION", "Quit leaves the quiz")
        expectShown("CARRY ON WATCHING", "Quit goes Home")
    }

    private fun isCategory(text: String) = listOf(
        "Favourites", "All channels", "Entertainment", "News", "Sport", "Movies", "Kids", "Documentaries", "Music",
    ).any { text.trim() == it }

    @Test fun films() {
        open(Dest.FILMS)
        expectShown("The Lantern Coast", "Films")
        shot("11-films-menu")

        press("right")
        // Films open on what's been added most recently, newest first, with the playlist's own categories below.
        expectFocus("Recently added", "Right from the menu into Films lands on Recently added")
        expectHidden("Showing:", "The demo's categories have no provider labels, so there's nothing to narrow them by")
        expectShown("New releases", "The playlist's own categories are still listed")
        press("right")
        expectFocus("The Lantern Coast", "Right into the posters")
        expectShown("Added today", "Recently added says when the highlighted film was added")
        expectPanel(open = false, step = "Browsing films")
        press("right")
        expectFocus("Harbour of Glass", "Next poster")
        expectShown("estranged sisters", "Header follows the highlighted poster")
        expectShown("Added yesterday", "The next film was added the day before")
        shot("12-films-browsing")

        press("ok")
        expectFocus("Play", "Opening a film")
        expectShown("Ends at ", "A film's page says when it would finish if started now")
        expectHidden("CARRY ON WATCHING", "Opening a film shouldn't go Home")
        expectShown("Films like", "A film's page suggests films like it from the playlists")
        settle()
        expectShown("TMDB", "The film page shows TMDB's rating")
        expectShown("IMDb 7.8", "The film page shows IMDb beside TMDB")
        expectShown("Rotten Tomatoes 91%", "The film page shows Rotten Tomatoes beside TMDB")
        expectShown("Metacritic 74", "The film page shows Metacritic beside TMDB")
        shot("13-film-page")

        press("down")
        val chip = focusedText()
        if (chip.contains("Play")) problems += "Down from Play didn't reach the cast"
        press("ok")
        expectShown("Harbour of Glass", "Person page lists their titles")
        shot("14-person-page")

        press("back")
        expectFocus("Play", "Back from the person page")

        // Save it to My list.
        press("right")
        expectFocus("+ My list", "Next to Play, + My list")
        press("ok")
        expectShown("In My list", "The film is on My list")
        // Its trailer plays inside Skyfall, over everything; Back closes it and returns to the button.
        press("right")
        expectFocus("Trailer", "Next along, the trailer")
        press("ok")
        expectShown("Loading trailer", "The trailer opens inside Skyfall")
        expectHidden("CARRY ON WATCHING", "The trailer stays on the film's page")
        shot("13a-trailer")
        press("back")
        expectHidden("Loading trailer", "Back closes the trailer")
        expectFocus("Trailer", "Back from the trailer returns to its button")
        press("left", "left")
        expectFocus("Play", "Back to Play")

        // Play the film: its banner shows (title, time, and the info line once the stream says what it is).
        press("ok")
        expectShown("OK for controls", "Playing a film shows its banner")
        // Open its controls; subtitles offer OpenSubtitles.
        press("ok")
        expectShown("Subtitles", "OK shows the film's controls")
        expectShown("30 s", "The film's controls skip 30 seconds")
        expectShown("5 min", "The film's controls skip 5 minutes")
        expectShown("Harbour of Glass", "The film's controls show its title")
        expectShown("Loading…", "A film says it's loading")
        expectHidden("Tuning…", "Only channels are tuned")
        expectShown("Backup player", "A film can be switched to the backup player from its controls")
        // Picture: zoom or stretch, kept for the film.
        press("down")
        moveTo("Picture", "right", max = 12, step = "Along the film controls to Picture")
        press("ok")
        expectShown("Zoom to fill", "Picture offers zoom")
        expectShown("Stretch to fill", "Picture offers stretch")
        shot("13b2-film-picture")
        press("back")
        shot("13b-film-controls")
        moveTo("Subtitles", "left", step = "Along the film controls to Subtitles")
        press("ok")
        expectShown("Find on OpenSubtitles", "Films can search OpenSubtitles")
        press("down", "ok")
        expectShown("Add your free OpenSubtitles API key", "Without a key, it says how to add one")
        shot("13c-opensubtitles-no-key")
        press("back", "back", "back", "back")
        expectFocus("Play", "Back from the film returns to its page")
        press("back")
        expectFocus("Harbour of Glass", "Back from the film page")
        shot("15-back-to-films")

        press("left", "left")
        expectFocus("Recently added", "Left from the posters returns to the open category")
        // Next, "Trending now": TMDB's trending films that are in the playlists.
        press("down")
        expectFocus("Trending now", "Under Recently added, Trending now")
        settle()
        expectShown("Northbound", "Trending now lists TMDB's trending films from the playlists")
        shot("15a-films-trending")
        // Down to a category of the playlist's own: its films, without the dates.
        press("down")
        expectFocus("New releases", "Down to the playlist's first category")
        expectHidden("Added today", "Only Recently added shows the dates")
        press("up")
        press("left")
        expectFocus("Films", "Left back to the menu")
        expectPanel(open = true, step = "Back in the menu from Films")
    }

    /**
     * Films as a library: the featured title large at the top, then rows (Continue watching, Top 10 this
     * week, then each category). A title's page and Back return to the same tile; All categories opens
     * the categories view, and Back returns to the library.
     */
    @Test fun library() {
        app.container.myList.toggleWatch(WatchItem("movie", "Kingfisher", null, "", System.currentTimeMillis()))
        open(Dest.FILMS)
        press("right")
        expectShown("My list", "My list has a button at the top right of the library")
        expectFocus("Ember Valley", "Into the Films library: Continue watching comes first")
        expectShown("Continue watching", "The library has a Continue watching row")
        expectShown("CONTINUE WATCHING", "The featured title says it's being watched")
        expectShown("When wildfire cuts off", "The featured title shows its description")
        shot("11a-films-library")

        // Holding OK on a Continue watching tile offers to take it off the row.
        holdOk()
        expectShown("Remove from Continue watching", "Holding OK on Continue watching offers to remove it")
        // (The walkthrough's keys reach the main screen, not pop-ups, so the choice is clicked.)
        rule.onNodeWithText("Cancel").performClick()
        settle()
        expectHidden("Remove from Continue watching", "Cancel keeps it")
        expectFocus("Ember Valley", "Back on the tile after Cancel")
        expectShown("Continue watching", "Still on Continue watching")
        press("down")
        expectShown("Top 10 films this week", "TMDB's trending films make a Top 10 row")
        expectFocus("The Lantern Coast", "Down to the Top 10, at number one")
        expectShown("NO. 1 · TOP 10 FILMS THIS WEEK", "The featured title says where it is in the Top 10")
        press("right")
        expectFocus("Harbour of Glass", "Along the Top 10")
        expectShown("estranged sisters", "The featured title follows the highlight")
        expectShown("IMDb", "The featured title shows its IMDb score")
        shot("11b-films-top10")

        // The curated rows: a short list, not every category.
        for (row in listOf("Because you watched Ember Valley", "New on Skyfall", "Trending today", "Top 10 this month", "Critically acclaimed", "Browse by category")) {
            if (!library(row)) problems += "The Films library should have a \"$row\" row"
        }
        press("down")
        expectShown("BECAUSE YOU WATCHED", "Down to Because you watched")
        val picked = focusedText()
        if (picked == "(nothing focused)" || picked.contains("Harbour")) problems += "Down from the Top 10 should reach Because you watched: $picked"
        press("ok")
        expectFocus("Play", "A poster in the library opens its film's page")
        press("back")
        val back = focusedText()
        if (back != picked) problems += "Back from a film's page should return to the same poster: was \"$picked\", now \"$back\""

        // New on Skyfall ends with See all, which opens Recently added in the categories view.
        press("down")
        expectShown("NEW ON SKYFALL", "Down to New on Skyfall")
        moveTo("See all", "right", max = 30, step = "Along New on Skyfall to See all")
        press("ok")
        expectShown("Added ", "See all opens Recently added in the categories view (it shows when each title was added)")
        expectPanel(open = false, step = "The categories view from the library")
        press("back")
        expectFocus("See all", "Back from the categories view returns to See all")

        // Browse by category, at the bottom: a category's tile opens it.
        repeat(16) { if (!(focusedText().endsWith("titles") && !focusedText().contains("See all"))) press("down") }
        val category = focusedText()
        if (!category.endsWith("titles")) problems += "Down to Browse by category: focus on \"$category\""
        shot("11c-library-categories-row")
        press("ok")
        expectPanel(open = false, step = "A category tile opens the categories view")
        press("back")
        expectFocus(category, "Back returns to the category's tile")

        // All categories, above the rows.
        repeat(20) { if (!focusedText().contains("All categories") && !focusedText().contains("My list")) press("up") }
        expectShown("My list (1)", "My list sits at the top right, with how many are on it")
        if (focusedText().contains("All categories")) press("left")
        expectFocus("My list", "My list is beside All categories")
        // Down from the buttons goes to the start of the first row, not whichever tile is below them.
        press("down")
        expectFocus("Ember Valley", "Down from My list lands on the first tile of Continue watching")
        // My list from the library: Back returns to the library, on the My list button.
        press("up")
        if (focusedText().contains("My list")) {
            press("ok")
            expectShown("Kingfisher", "My list opens with the saved film")
            press("back")
            expectFocus("My list", "Back from My list returns to the library's My list button")
            press("right")
        }
        expectFocus("All categories", "Up to All categories")
        press("ok")
        shot("11d-library-all-categories")
        press("back")
        expectFocus("All categories", "Back returns to the library")
        press("left")
        expectFocus("My list", "Left from All categories to My list, beside it")
        press("left")
        expectPanel(open = true, step = "Left from the library's buttons to the menu")
    }

    /** Documentaries: films and series together, as a library of their own, in the menu after Series. */
    @Test fun documentaries() {
        open(Dest.DOCUMENTARIES)
        expectShown("Documentaries", "Documentaries is in the menu")
        press("right")
        expectShown("Top 10 documentaries right now", "Documentaries has its own Top 10")
        expectShown("NO. 1 · TOP 10 DOCUMENTARIES RIGHT NOW", "Into Documentaries at number one")
        expectHidden("All categories", "Documentaries gathers everything itself, with no categories view")
        shot("11e-documentaries")
        press("ok")
        expectFocus("Play", "A documentary opens its page")
        press("back")
        expectShown("Top 10 documentaries right now", "Back from the page returns to Documentaries")
        // A playlist loaded again stores its titles under new numbers: the rows must still be there after.
        runBlocking(Dispatchers.IO) {
            app.container.database.openHelper.writableDatabase.execSQL("UPDATE channels SET id = id + 1000000")
            app.container.database.openHelper.writableDatabase.execSQL("UPDATE playlists SET refreshedAt = refreshedAt + 1000")
        }
        press("left")
        moveTo("Films", "up", max = 8, step = "Up the menu to Films")
        press("right")
        settle()
        press("left")
        moveTo("Documentaries", "down", max = 8, step = "Back down the menu to Documentaries")
        press("right")
        settle(6)
        expectHidden("Nothing here yet", "Documentaries keeps its rows after a playlist is loaded again")
        expectShown("Top 10 documentaries right now", "Documentaries' Top 10 is back after a playlist is loaded again")
    }

    /**
     * Holding OK: on a category, hide it (and bring hidden ones back); on a poster, My list and watched
     * without opening the page.
     */
    @Test fun holdOkQuickActions() {
        open(Dest.FILMS)
        // Past Recently added and Trending now (Skyfall's own lists, which can't be hidden).
        press("right", "down", "down")
        val category = focusedText()
        holdOk()
        expectShown("Hide this category", "Holding OK on a category offers to hide it")
        rule.onNodeWithText("Hide this category").performClick()
        settle()
        val hidden = CategoryHidden.get(app, ChannelEntity.KIND_MOVIE)
        if (hidden.none { it != null && category.startsWith(it) }) problems += "\"$category\" should be hidden: $hidden"
        expectShown("1 hidden · OK to show", "Hidden categories can be brought back")
        rule.onNodeWithText("1 hidden · OK to show").performClick()
        settle()
        if (CategoryHidden.get(app, ChannelEntity.KIND_MOVIE).isNotEmpty()) problems += "OK to show should bring the hidden categories back"
        expectHidden("1 hidden", "Nothing hidden any more")

        // A poster: My list and watched.
        press("right")
        val title = focusedText()
        holdOk()
        expectShown("Add to My list", "Holding OK on a poster offers My list")
        expectShown("Mark as watched", "Holding OK on a film's poster offers to mark it watched")
        shot("19a-poster-quick-actions")
        rule.onNodeWithText("Add to My list").performClick()
        settle()
        if (app.container.myList.watchlist.value.none { title.contains(it.name) || it.name.contains(title) }) {
            problems += "\"$title\" should be on My list after Add to My list: ${app.container.myList.watchlist.value.map { it.name }}"
        }
    }

    /** A copy whose name says 4K but played at 1080p is called out, and copies are tried best picture first. */
    @Test fun realQualityCheck() {
        open(Dest.HOME)
        val fake = VodRow(0, 0, ChannelEntity.KIND_MOVIE, "4K - Lantern Test (2020)", "", null, "http://demo.invalid/fake4k.mkv", null, null, null)
        val real = VodRow(1, 0, ChannelEntity.KIND_MOVIE, "FHD - Lantern Test (2020)", "", null, "http://demo.invalid/real.mkv", null, null, null)
        SeenQuality.record(app, fake.url, 1080)
        SeenQuality.record(app, real.url, 2160)
        val label = versionLabel(fake, listOf(fake, real))
        if (!label.contains("really 1080p")) problems += "A 4K that played at 1080p should say so: \"$label\""
        val order = RealQuality.order(
            listOf(fake, real),
            { SeenQuality.heightOf(app, it.url) },
            { VodVersions.quality(it.name) },
        )
        if (order.first() != real) problems += "The copy that really played in 4K should come first: ${order.map { it.name }}"
    }

    /** Removing a playlist takes it off the list at once, then clears its channels in the background. */
    @Test fun playlistRemovesAtOnce() {
        open(Dest.HOME)
        val playlists = app.container.playlists
        val id = runBlocking { playlists.playlists.first() }.firstOrNull()?.id
        if (id == null) {
            problems += "The demo should have a playlist to remove"
            return
        }
        playlists.remove(id)
        if (runBlocking { playlists.playlists.first() }.any { it.id == id }) problems += "A removed playlist should leave the list straight away"
        val finished = runBlocking(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(30_000) { while (id in playlists.removing.value) kotlinx.coroutines.delay(100) }
        }
        if (finished == null) problems += "Removing the demo playlist should finish within 30 seconds"
        if (runBlocking { playlists.playlists.first() }.any { it.id == id }) problems += "The removed playlist came back"
    }

    /** Holding OK on a Continue watching tile and choosing Remove takes it off the row. */
    @Test fun libraryRemoveFromContinueWatching() {
        open(Dest.FILMS)
        press("right")
        expectFocus("Ember Valley", "Into the Films library at Continue watching")
        holdOk()
        expectShown("Remove from Continue watching", "Holding OK offers to remove it")
        rule.onNodeWithText("Remove from Continue watching").performClick()
        settle()
        expectHidden("Continue watching", "Removed: the only film on the row, so the row goes")
        val left = focusedText()
        if (left == "(nothing focused)") problems += "After removing, focus should land on the library's first row"
    }

    /** How far along the screen the highlighted item starts, in dp. */
    private fun focusedLeft(): Int =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull()?.let { (it.boundsInRoot.left / it.layoutInfo.density.density).toInt() } ?: Int.MAX_VALUE

    /** Down into a row starts at its first tile, however far along the row above; Up goes back to the tile that was left. */
    @Test fun libraryCarouselsStartAtTheirFirstTile() {
        open(Dest.FILMS)
        press("right", "down")
        expectFocus("The Lantern Coast", "The Top 10 starts at number one")
        press("right", "right")
        val above = focusedText()
        press("down")
        expectShown("BECAUSE YOU WATCHED", "Down to the next row")
        val first = focusedText()
        press("right", "right")
        if (focusedText() == first) problems += "Right should move along the second row"
        press("up")
        expectFocus(above, "Up goes back to the tile that was left")
        press("down")
        expectFocus(first, "Down again starts at the first tile, though the row was left part-way along")
        // On down the page: each row in turn, from part-way along the one above.
        repeat(4) {
            press("right", "right")
            val before = focusedText()
            press("down")
            if (focusedLeft() > 160) problems += "Down from \"$before\" landed on \"${focusedText()}\", ${focusedLeft()} dp along: not the first tile"
        }
        shot("11f-carousel-first-tile")
    }

    /** Down at the bottom of a page stays there: only Left goes to the menu. */
    @Test fun downAtTheBottomStaysPut() {
        open(Dest.FILMS)
        press("right", "down", "right", "right")
        expectFocus("Harbour of Glass", "Along a category with one row of films")
        press("down")
        expectFocus("Harbour of Glass", "Down with nothing below stays put")
        press("up")
        expectFocus("Harbour of Glass", "Up with nothing above stays put")
        press("left", "left", "left")
        expectFocus("Films", "Left still goes to the menu")
    }

    /** Right at the end of a row stays on its last tile (it used to go up to the My list button). */
    @Test fun libraryRowEndStaysPut() {
        open(Dest.FILMS)
        press("right")
        expectFocus("Ember Valley", "Continue watching, with one film in it")
        press("right")
        expectFocus("Ember Valley", "Right at the end of the row stays put")
        press("up")
        if (!focusedText().contains("My list") && !focusedText().contains("All categories")) problems += "Up from the first row should still reach the buttons, not \"${focusedText()}\""
    }

    /** The same on Home. */
    @Test fun homeCarouselsStartAtTheirFirstTile() {
        open(Dest.HOME)
        press("right")
        moveTo("Ember Valley", "down", step = "Down to Continue watching")
        press("right")
        expectFocus("Cobalt Street", "Along Continue watching")
        press("down")
        if (focusedLeft() > 160) problems += "Down from the second tile landed on \"${focusedText()}\", ${focusedLeft()} dp along: not the first tile"
    }

    /** What's playing can be started again from the player itself: a film resumed part-way, and what's on live TV. */
    @Test fun playerFromTheStart() {
        open(Dest.HOME)
        press("right")
        expectFocus("Resume", "Home opens on carrying on with the film")
        press("ok")
        expectShown("from the start", "A film resumed part-way says how to start it again")
        press("ok", "down")
        expectFocus("From the start", "Down from Play, part-way through a film, offers its beginning")
        shot("13e-film-from-the-start")
        press("ok")
        press("ok")
        expectShown("0:00 /", "The film is back at its beginning")
        shot("13e2-film-started-again")
    }

    /**
     * A film that really plays (a silent recording, sent as the provider would): a subtitle file chosen from
     * OpenSubtitles shows by itself, though subtitles were turned off, and heads the list under its own name;
     * and the sound and subtitles are moved from a bar at the top while it plays.
     */
    @Test fun subtitlesAndSync() {
        val progress = app.container.database.progress()
        val partWay = runBlocking(Dispatchers.IO) {
            progress.all().first { it.title == "Ember Valley" }.copy(positionMs = 40_000, durationMs = 3_600_000).also { progress.save(it) }
        }
        val film = partWay.url
        // (Put back at the end: settings outlast a test. And no VLC here, which can't be loaded.)
        runBlocking(Dispatchers.IO) { app.container.settings.setOpenSubtitles(OpenSubtitlesAccount("key", "", "")); app.container.settings.setBackupPlayer(false) }
        app.getSharedPreferences("per_title", 0).edit().putString("subs|v|ember valley", "off").commit()
        val demo = app.container.testResponder!!
        // (There's no picture in it: the player isn't to say so over the next step.)
        soundIsEnough = true
        // The same words every minute, the last staying on past the end. (Few of them: the sound plays in leaps here,
        // and the player reads one line at a time.)
        val lines = (0 until 10).joinToString("\n") { i ->
            fun at(seconds: Int) = "00:%02d:%02d,000".format(seconds / 60, seconds % 60)
            "${i + 1}\n${at(i * 60)} --> ${if (i == 9) at(3_600) else at(i * 60 + 60)}\nIt came down off the ridge.\n"
        }
        app.container.testResponder = okhttp3.Interceptor { chain ->
            val url = chain.request().url
            fun reply(body: ByteArray, type: String, code: Int = 200, range: String? = null) = okhttp3.Response.Builder()
                .request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("OK")
                .header("Accept-Ranges", "bytes").apply { range?.let { header("Content-Range", it) } }
                .body(body.toResponseBody(type.toMediaType())).build()
            when {
                url.toString() == film -> {
                    val from = chain.request().header("Range")?.substringAfter("bytes=")?.substringBefore("-")?.toIntOrNull() ?: 0
                    val all = silence
                    if (from == 0) reply(all, "video/mp4") else reply(all.copyOfRange(from.coerceAtMost(all.size), all.size), "video/mp4", 206, "bytes $from-${all.size - 1}/${all.size}")
                }
                url.host == "api.opensubtitles.com" && url.encodedPath.endsWith("/subtitles") -> reply(
                    """{"data":[{"attributes":{"language":"en","release":"Ember.Valley.2024.1080p.BluRay.x264-LANTERN","download_count":900,"files":[{"file_id":77,"file_name":"a.srt"}]}},
                    {"attributes":{"language":"en","release":"Ember.Valley.2024.WEB-DL","download_count":400,"files":[{"file_id":78,"file_name":"b.srt"}]}}]}""".toByteArray(), "application/json",
                )
                url.host == "api.opensubtitles.com" -> reply("""{"link":"https://dl.opensubtitles.test/77.srt"}""".toByteArray(), "application/json")
                url.host == "dl.opensubtitles.test" -> reply(lines.toByteArray(), "text/plain")
                else -> demo.intercept(chain)
            }
        }
        // (The player's clock only moves here when it's told to: on until the subtitles show, and no further.)
        fun play() = repeat(300) {
            if (isShown("It came down off the ridge")) return@repeat
            ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(60))
            Thread.sleep(40)
            rule.waitForIdle()
        }
        open(Dest.HOME)
        press("right")
        expectFocus("Resume", "Home opens on carrying on with the film")
        press("ok")
        // (Paused, as sound plays in leaps of minutes here and would be at the end before the subtitles came.)
        remoteKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        settle(5)
        press("ok", "down")
        moveTo("Subtitles", "right", step = "Along to Subtitles")
        press("ok")
        moveTo("Find on OpenSubtitles", "down", step = "Down to finding subtitles")
        press("ok")
        settle(10)
        expectShown("BluRay.x264-LANTERN", "The files found are listed by name")
        shot("13f-opensubtitles-results")
        press("ok")
        repeat(10) { if (isShown("BluRay.x264-LANTERN")) settle(5) }
        play()
        settle(5)
        expectHidden("Downloading", "Once it's downloaded the film carries on")
        expectHidden("5 min", "The controls close, so the subtitles can be seen")
        // (The film's paused, and a paused player doesn't always draw a file that comes in late until it's next
        // moved: that they're on is checked by the tick below, and that they show as soon as they're moved.)
        // In the list: straight under Off, ticked, by its own name.
        press("ok", "down")
        moveTo("Subtitles", "right", step = "Along to Subtitles again")
        press("ok")
        expectFocus("Off", "The list opens at its top")
        press("down")
        expectFocus("BluRay.x264-LANTERN", "The downloaded file is next, by its own name")
        expectFocus("✓", "The downloaded file is the one chosen")
        shot("13g-subtitles-downloaded")
        // Moved while watching: the controls go, a bar at the top takes the keys.
        press("down")
        expectFocus("Adjust sync", "Then moving them")
        press("ok")
        expectShown("Subtitle sync", "The bar for moving subtitles opens")
        expectHidden("30 s", "The controls are out of the way")
        expectHidden("OK for controls", "So is the film's banner")
        press("right", "right", "right")
        expectShown("0.15 seconds later", "Each press moves the subtitles a twentieth of a second")
        play()
        expectShown("It came down off the ridge", "The subtitles can be seen as they're moved")
        shot("13h-subtitle-sync")
        press("left")
        expectShown("0.10 seconds later", "Left brings them back")
        press("down", "right")
        expectFocus("Back to normal", "Down to the buttons")
        press("ok")
        expectShown("As they come", "Back to normal puts them back")
        press("back")
        expectHidden("Subtitle sync", "Back closes the bar")
        // The sound, the same way.
        press("ok", "down")
        moveTo("Audio", "right", step = "Along to Audio")
        press("ok")
        moveTo("Adjust sync", "down", step = "To moving the sound")
        press("ok")
        expectShown("Audio sync", "The bar for moving the sound opens")
        press("right", "right", "right")
        expectShown("30 ms later", "Each press moves the sound a hundredth of a second")
        shot("13i-audio-sync")
        press("ok")
        expectHidden("Audio sync", "OK closes the bar")
        press("ok", "down")
        moveTo("Audio", "right", step = "Along to Audio again")
        press("ok")
        expectShown("30 ms later", "The Audio panel says how far it's moved")
        shot("13j-audio-panel")
        press("back", "back", "back")
        // Watched again later: the file's still there.
        runBlocking(Dispatchers.IO) { progress.save(partWay.copy(updatedAt = System.currentTimeMillis())) }
        settle(10)
        expectFocus("Resume", "Back on Home")
        press("ok")
        settle(5)
        press("ok", "down")
        moveTo("Subtitles", "right", step = "Along to Subtitles, the film opened again")
        press("ok", "down")
        expectFocus("BluRay.x264-LANTERN", "Opened again, the film still has its downloaded subtitles")
        expectFocus("✓", "And they're still the ones chosen")
        runBlocking(Dispatchers.IO) { app.container.settings.setOpenSubtitles(OpenSubtitlesAccount("", "", "")); app.container.settings.setBackupPlayer(true) }
        soundIsEnough = false
    }

    /** Ten minutes of silence, as a WAV file. */
    private val silence: ByteArray by lazy {
        // (Long enough that it never gets to the end, in leaps of minutes.)
        val length = 4_000 * 3_600
        java.nio.ByteBuffer.allocate(44 + length).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + length).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(4_000).putInt(4_000).putShort(1).putShort(8)
            .put("data".toByteArray()).putInt(length).array().also { java.util.Arrays.fill(it, 44, it.size, 128.toByte()) }
    }

    @Test fun liveFromTheStart() {
        open(Dest.HOME)
        press("right", "right")
        expectFocus("Live", "Home's live channel")
        press("ok")
        expectShown("watch from the start", "The channel's banner says how to watch from the start")
        shot("09g-live-from-the-start")
        // A channel the provider keeps no recordings of says why there's no such button.
        press("up", "up", "up", "up", "ok")
        settle(10)
        press("ok")
        expectShown("it can't be played from the start", "It says why it can't be done")
        press("down")
        expectFocus("Subtitles", "No From the start button there: the options begin with Subtitles")
        shot("09g2-live-no-catch-up")
    }

    /** Moving into Films before its first row has been found: the highlight moves up to that row when it arrives. */
    @Test fun libraryFirstRowArrivesLate() {
        val progress = app.container.database.progress()
        val film = runBlocking(Dispatchers.IO) {
            progress.all().first { it.title == "Ember Valley" }.also { progress.delete(it.url) }
        }
        open(Dest.FILMS)
        // (The rows from TMDB and the playlists arrive after the categories: the page still opens at its top.)
        settle(10)
        press("right")
        if (focusedText().startsWith("Recently added")) problems += "Into Films: the highlight landed on the categories, below the rows"
        expectHidden("CONTINUE WATCHING", "No Continue watching to begin with")
        runBlocking(Dispatchers.IO) { progress.save(film) }
        settle(20)
        expectShown("Continue watching", "Continue watching arrives above the other rows")
        expectFocus("Ember Valley", "The highlight moves up to the first row when nothing has been pressed")
        // Once the viewer has moved, it's left where they put it.
        press("down")
        val chosen = focusedText()
        runBlocking(Dispatchers.IO) { progress.delete(film.url) }
        settle(20)
        if (focusedText() != chosen) problems += "The highlight should stay on \"$chosen\", but it moved to \"${focusedText()}\""
    }

    /** Whether the library has a row called [title] (rows further down aren't drawn until scrolled to, so asks the screen's list). */
    private fun library(title: String): Boolean {
        if (isShown(title)) return true
        val shelves = app.container.metadata.let { runBlocking(Dispatchers.IO) { it.savedShelves(ChannelEntity.KIND_MOVIE) } }?.second.orEmpty()
        val ids = mapOf(
            "Because you watched Ember Valley" to "because", "New on Skyfall" to "recent", "Trending today" to "trending-day",
            "Top 10 this month" to "top-month", "Critically acclaimed" to "acclaimed",
        )
        return ids[title]?.let { !shelves[it].isNullOrEmpty() } ?: (title == "Browse by category")
    }

    @Test fun series() {
        open(Dest.SERIES)
        // M3U episodes are gathered into one poster per show.
        expectHidden("S01 E01", "Episodes aren't listed as separate posters")
        shot("16-series-menu")
        press("right", "right")
        expectFocus("Cobalt Street", "Into the series posters")

        // An Xtream series: episodes fetched from the server.
        press("ok")
        expectFocus("Play S1 E1", "Opening a series lands on Play for its first episode")
        expectShown("Season 1", "The season picker shows the season")
        expectShown("Cold Case", "Episode titles from the server")
        expectShown("Cast:", "The page names the cast")
        shot("17-series-page")
        // The season picker (at the end of the row of buttons, as on a film's page) opens a list of seasons.
        // The episode in view can be ticked as watched (and unticked) from the buttons.
        expectShown("Mark S1 E1 watched", "The series page offers to mark the episode in view as watched")
        moveTo("Mark S1 E1", "right", step = "Along the buttons to Mark as watched")
        press("ok")
        expectShown("✓ Watched S1 E1", "Marking an episode as watched ticks it")
        press("ok")
        expectShown("Mark S1 E1 watched", "Marking it again takes the tick off")
        // The seasons always sit first, on the left of the buttons, saying how many there are.
        repeat(8) { if (!focusedText().contains("▾")) press("left") }
        expectFocus("Season 1 ▾", "The season picker is the left-most button")
        expectShown("(9)", "The season picker says how many seasons there are")
        press("ok")
        expectShown("Season 2", "The season list shows every season")
        shot("17a-series-seasons")
        moveTo("Season 2", "down", step = "Down the season list")
        press("ok")
        expectShown("SEASON 2 · EPISODE 1", "Choosing a season goes straight to its episodes")
        expectShown("Season 2 ▾", "The picker says which season is in view")
        // Every season's episodes are listed in turn: Down goes on to the next season.
        press("down")
        expectShown("SEASON 3 · EPISODE", "Down from a season's episodes goes on to the next season")
        expectShown("Season 3 ▾", "The picker follows the season in view")
        shot("17b-series-episodes")
        // Back up to the picker, and on to the last of nine seasons.
        repeat(12) { if (!focusedText().contains("▾")) press("up") }
        repeat(8) { if (!focusedText().contains("▾")) press("left") }
        expectFocus("▾", "Up from the episodes to the season picker")
        press("ok")
        moveTo("Season 9", "down", max = 10, step = "Down the season list to the last season")
        shot("17a2-series-many-seasons")
        press("ok")
        expectShown("SEASON 9 · EPISODE 1", "The last season can be chosen")
        press("back")
        expectFocus("Cobalt Street", "Back from a series returns to its poster")

        // A series whose server sends seasons as numbered objects.
        press("right", "ok")
        expectShown("Season 1", "Seasons sent as numbered objects still list")
        expectFocus("Play S1 E1", "Play for its first episode")
        press("back")

        // An M3U series: its separate episode entries gathered by season.
        press("right", "ok")
        expectShown("Season 1", "An M3U series lists its seasons")
        expectShown("Episode 4", "An M3U series lists its episodes")
        expectFocus("Play S1 E1", "Play for its first episode")
        shot("17d-m3u-series-page")

        // Playing an episode offers Skip intro while the intro runs.
        press("ok")
        expectShown("Skip intro", "An episode with a known intro offers Skip intro")
        shot("17c-skip-intro")
        // Back closes the offer and nothing else: OK then opens the controls, and it doesn't come back after them.
        press("back")
        expectHidden("Skip intro", "Back closes Skip intro")
        expectHidden("Season 1", "Back on Skip intro doesn't leave the episode")
        press("ok")
        expectShown("Subtitles", "With Skip intro closed, OK opens the controls")
        expectHidden("Skip intro", "Skip intro stays closed while the controls are up")
        shot("17c2-skip-intro-closed")
        press("back")
        expectHidden("Subtitles", "Back closes the controls")
        expectHidden("Skip intro", "Skip intro stays closed after the controls")
        // Back once more stops the episode; playing it again offers it again.
        press("back")
        expectFocus("S1 E1", "With Skip intro closed, Back stops the episode")
        press("ok")
        expectShown("Skip intro", "Playing it again offers Skip intro again")
        press("ok")
        expectHidden("Skip intro", "OK skips the intro")
        // The episodes inside the player: the next one first, then every episode.
        press("ok", "down")
        expectFocus("Episodes", "Down from Play is the episode list")
        press("ok")
        expectShown("Next: ", "The player's episode list starts with the next episode")
        expectFocus("Next: ", "The next episode is highlighted, so OK plays it")
        shot("17f-player-episodes")
        press("back")
        expectHidden("Next: ", "Back closes the episode list")
        moveTo("Speed", "right", max = 8, step = "Along the options to Speed")
        press("ok")
        expectFocus("Normal", "Speed opens on the speed it's playing at")
        moveTo("1.5×", "down", max = 6, step = "Down to 1.5×")
        shot("17g-player-speed")
        press("ok")
        expectFocus("Speed 1.5×", "The Speed button says how fast it's playing")
        press("back")
        // Back on the page, the button offers to resume it (skipping the intro moved it to 1:30).
        press("back")
        expectFocus("Resume S1 E1", "Back from an episode offers to resume it")
        expectShown("Start over", "A part-watched episode can be started over")
        shot("17e-series-resume")
        // Every button in the row full size (a long row slides along rather than squashing the last one).
        val wrongInfo = rule.onAllNodesWithText("Wrong info?").fetchSemanticsNodes().firstOrNull()
        if (wrongInfo == null || wrongInfo.size.width < 60) {
            problems += "The series page's last button should be full size, not squashed (width ${wrongInfo?.size?.width})"
        }
    }

    /**
     * Opening a search result and coming back never shows a mostly black screen for a frame: each frame
     * drawn (as the TV would) is checked for how much of the screen is black.
     */
    @Test fun searchNoBlackFlashes() {
        open(Dest.SEARCH)
        press("right")
        press("ok")
        type("the")
        press("back")
        val resting = darkShare(pixelCopy())
        println("  black share at rest on Search: $resting%")
        for ((label, key) in listOf("open a film" to "down", "back to search" to "back", "open again" to "ok", "back again" to "back")) {
            if (key == "down") { press("down"); watchFrames(label, "ok") } else watchFrames(label, key)
        }
    }

    /**
     * The steps that flashed the Shield's screen black: a channel opened from Search, then Back to the
     * guide, its top, its categories, the menu, and OK on Search. Every frame of each step is checked.
     */
    @Test fun searchChannelBackNoBlackFlashes() {
        open(Dest.SEARCH)
        press("right")
        press("ok")
        type("atlas")
        press("back")
        press("down")
        println("  search result highlighted: \"${focusedText()}\"")
        // Full screen, the video fills it (black here, with no real video), so that step isn't checked.
        watchFrames("play the channel", "ok", check = false)
        for (step in listOf("Back to the guide", "Back to the top of the guide", "Back to the categories", "Back to the menu")) {
            watchFrames(step, "back")
        }
        moveTo("Search", "down", max = 12, step = "Down the menu to Search")
        watchFrames("OK on Search", "ok")
    }

    /**
     * The remote's voice key listens once. Coming back to Search later (from the menu, or after a channel
     * opened from Search) mustn't listen again: on the Shield that opened Google's voice screen each
     * time, flashing the screen black and restarting the channel.
     */
    @Test fun voiceKeyListensOnce() {
        open(Dest.HOME)
        fun voiceAsks() = shadowOf(rule.activity).lastRequestedPermission
        val before = voiceAsks()
        rule.runOnUiThread {
            sendKey(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_SEARCH))
            sendKey(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_SEARCH))
        }
        settle()
        val first = voiceAsks()
        if (first == null || first === before) problems += "The remote's voice key should start listening (asking for the microphone here)"
        // Away to the guide and back to Search through the menu.
        press("back")
        moveTo("TV guide", "up", max = 12, step = "Up the menu to the TV guide")
        press("ok")
        press("back")
        moveTo("Search", "down", max = 12, step = "Down the menu to Search")
        press("ok")
        expectShown("Search", "Back in Search")
        if (voiceAsks() !== first) problems += "Coming back to Search listened again for the same press of the voice key"
        // A new press listens again.
        rule.runOnUiThread {
            sendKey(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_SEARCH))
            sendKey(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_SEARCH))
        }
        settle()
        if (voiceAsks() === first) problems += "A new press of the voice key should listen again"
    }

    /** Opening Skyfall checks for an update and, if there's a newer build, offers it; Later puts it off. */
    @Test fun updateOfferedOnOpening() {
        DemoData.offerUpdate = true
        try {
            open(Dest.HOME)
            expectShown("Skyfall build 999 is ready", "Opening Skyfall offers the newer build")
            expectShown("Update now", "The offer can install it straight away")
            shot("40-update-offered")
            // The pop-up has its own window, which the test's keys don't reach: choose Later directly.
            rule.onNodeWithText("Later").performClick()
            settle()
            expectHidden("Skyfall build 999 is ready", "Later puts the offer away")
        } finally {
            DemoData.offerUpdate = false
        }
    }

    /** The share of the screen (in %) that's black or nearly. */
    private fun darkShare(bitmap: Bitmap): Int {
        var dark = 0
        var all = 0
        for (y in 0 until bitmap.height step 6) for (x in 0 until bitmap.width step 6) {
            val c = bitmap.getPixel(x, y)
            all++
            if (maxOf(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c)) < 16) dark++
        }
        return dark * 100 / all.coerceAtLeast(1)
    }

    /**
     * Presses [key] and checks every frame for 0.8 s: none may be mostly black (after the first, which
     * can still show a full-screen video leaving).
     */
    private fun watchFrames(step: String, key: String, check: Boolean = true) {
        rule.mainClock.autoAdvance = false
        val shares = ArrayList<Int>()
        try {
            if (key == "back") {
                rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            } else {
                val target = if (focusCount() > 0) rule.onNode(isFocused()) else rule.onRoot()
                target.performKeyInput { pressKey(keys.getValue(key)) }
            }
            repeat(50) {
                rule.mainClock.advanceTimeBy(16)
                shares += runCatching { darkShare(pixelCopy()) }.getOrDefault(-1)
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        settle()
        println("  $step: black share per frame: ${shares.joinToString(" ")}; focus now \"${focusedText()}\"")
        val worst = shares.drop(1).maxOrNull() ?: 0
        if (check && worst >= 60) problems += "$step: a frame was ${worst}% black"
    }

    /** Programmes in the TV guide are found by name: on now, coming up (OK reminds), and catch-up. */
    @Test fun searchOnTv() {
        open(Dest.SEARCH)
        press("right")
        press("ok")
        type("news at")
        expectShown("On TV (", "Search finds programmes in the TV guide")
        expectShown("News at One", "Search finds News at One")
        press("back")
        moveTo("On TV (", "right", max = 6, step = "Along the filter to On TV")
        press("ok")
        shot("18d-search-on-tv")
        press("down")
        expectFocus("News at One", "Down to the programmes found")
    }

    @Test fun search() {
        open(Dest.SEARCH)
        press("right")
        expectPanel(open = false, step = "Into Search")
        press("ok")
        type("the")
        expectShown("The Quiet Orchard", "Searching \"the\" finds films")
        expectShown("The Archivist", "Searching \"the\" finds series")
        shot("18-search-titles")
        // Only series (or films, channels, people): the filter under the search box.
        press("back")
        expectShown("Everything", "Search results can be filtered")
        // The filter is beside the search box (Right, past the microphone), so Down goes straight to the results.
        moveTo("Series (", "right", max = 6, step = "Right from the search box along to Series")
        press("ok")
        expectShown("The Archivist", "Only series: the series are shown")
        expectHidden("The Quiet Orchard", "Only series: films are left out")
        shot("18c-search-only-series")
        moveTo("Everything", "left", max = 5, step = "Back along the filter")
        // Still on only series, a new search with no series in it shows everything rather than an empty page.
        press("left", "left")
        press("ok")
        type("quiet orchard")
        expectShown("The Quiet Orchard", "A new search with no series in it shows everything, not an empty page")
        type("the")
        // Finishing typing remembers the search.
        press("back")
        // Results start at the top, with films and series.
        expectShown("Films and series", "Search results start at the top, with films and series")
        // Opening a result and coming back returns to the search, on that result.
        press("down")
        val openedResult = focusedText()
        press("ok")
        expectHidden("Recent searches", "A search result opens its page")
        press("back")
        expectShown("Films and series", "Back from a result returns to the search")
        expectFocus(openedResult, "Back from a result highlights it again")
        // Spaces and punctuation don't matter: run together, spaced out, or words in another order.
        press("up")
        press("ok")
        type("quietorchard")
        expectShown("The Quiet Orchard", "Searching with no spaces still finds the film")
        type("lan tern coast")
        expectShown("The Lantern Coast", "Searching with extra spaces still finds the film")
        type("orchard quiet")
        expectShown("The Quiet Orchard", "Searching the words in another order still finds the film")
        shot("18b-search-spacing")
        type("priya")
        expectShown("Priya Desai", "Searching a name finds the person")
        expectHidden("Nothing found", "A person found isn't reported as nothing found")
        shot("19-search-people")
        press("back")
        // With the box emptied, the earlier searches are listed; OK on one searches again.
        press("ok")
        type("")
        press("back")
        expectShown("Recent searches", "Earlier searches are listed")
        expectShown("priya", "The last search is remembered")
        expectShown("the", "The search before is remembered")
        shot("19a-search-history")
        press("down")
        expectFocus("priya", "Down from the search box to the most recent search")
        press("ok")
        expectShown("Priya Desai", "OK on an earlier search searches again")
        // Leaving Search and opening it again from the menu starts it blank (the earlier searches stay listed).
        press("back")
        moveTo("TV guide", "up", max = 12, step = "Up the menu to the TV guide")
        press("ok")
        press("back")
        moveTo("Search", "down", max = 12, step = "Down the menu to Search")
        press("ok")
        expectHidden("Priya Desai", "Opening Search again starts with no results")
        expectShown("Recent searches", "Opening Search again lists the earlier searches")
        expectHidden("Films and series", "Opening Search again starts with an empty box")
        shot("19b-search-fresh")
    }

    /** The Speed report shows how long the guide's parts took, once the guide has been opened. */
    @Test fun speedReport() {
        open(Dest.GUIDE)
        press("right", "ok")
        press("down", "down", "down", "up")
        // Back: the top channel, the categories, then the side menu.
        press("back", "back", "back")
        expectFocus("TV guide", "Back three times from the listings reaches the side menu")
        moveTo("Settings", "down", max = 14, step = "Down the menu to Settings")
        press("right")
        moveTo("Updates and diagnostics", "down", max = 10, step = "Down the Settings sections to Updates and diagnostics")
        expectShown("Speed", "Updates and diagnostics shows the speed notes")
        expectShown("TV guide: channel list", "The Speed report shows how long the guide's channel list took")
        expectShown("TV guide: programmes", "The Speed report shows how long the guide's programmes took")
        println("  Speed report: " + rule.onAllNodesWithText(":", substring = true).fetchSemanticsNodes().map { textOf(it) }.filter { "ms" in it || "Compiled" in it || "frames" in it }.joinToString(" | "))
        shot("22e-settings-speed")
    }

    @Test fun settings() {
        open(Dest.SETTINGS)
        press("right")
        expectFocus("Playlists", "Into Settings")
        expectShown("Demo playlist", "Playlists section")
        expectShown("Subscription ends", "Playlists section shows when the subscription ends")
        expectShown("1 of 2 streams in use", "Playlists section shows the streams in use")
        expectShown("Keep playlists up to date", "Playlists section has how often they refresh")
        shot("20-settings-playlists")

        // Like the side menu, moving onto a section shows it.
        press("down")
        expectFocus("TV guide", "Down to the TV guide section")
        expectShown("How the guide looks", "TV guide section has the guide's look")
        expectShown("Programme details at the top", "TV guide section can hide the guide's details")
        expectShown("Catch-up timing", "TV guide section has the catch-up timing")
        expectShown("No change", "Catch-up timing starts unchanged")
        expectShown("Check channels", "TV guide section has the channel check")
        expectShown("Arrange favourites", "TV guide section can arrange favourites")
        expectShown("Category order", "TV guide section can list categories A to Z")
        expectShown("Sport channels (", "The channel check offers every sport channel together")
        // Every channel is the first choice, before favourites and each category.
        val chips = rule.onAllNodesWithText("(", substring = true).fetchSemanticsNodes()
            .map { textOf(it) }.filter { Regex(".+ \\(\\d+\\)$").matches(it) }
        if (chips.firstOrNull()?.startsWith("All channels") != true) problems += "The channel check should offer All channels first, but the first choice was ${chips.firstOrNull()}"
        shot("22c-settings-guide")

        press("down")
        expectFocus("Player", "Down to the Player section")
        expectShown("Pause and rewind live TV", "Player opens on its live TV settings")
        expectShown("After 4 hours", "Live TV asks whether anyone's still watching after 4 hours unless changed")
        // The design system: a chosen setting carries a tick, the same on every settings screen.
        if (rule.onAllNodesWithText("✓").fetchSemanticsNodes().isEmpty()) problems += "Chosen settings should show a tick"
        press("right")
        expectFocus("Live TV", "Right goes to the pages of Player")
        press("right")
        expectShown("Smooth resizing", "Picture page offers smooth resizing")
        expectShown("Match frame rate", "Picture page has frame-rate matching")
        press("right")
        expectShown("This box decodes it", "Sound page lets the box decode surround sound (for soundbars that pop when paused)")
        expectShown("Sound language", "Sound page has the sound language")
        expectShown("As the stream sets", "Sound language starts as the stream sets it")
        expectShown("Sound in sync", "Sound page has lip sync")
        press("right")
        expectShown("Backup player", "Playback page has the backup player setting")
        expectShown("When the picture stops", "Playback page has how long a stopped picture waits")
        expectShown("15 seconds", "A stopped picture waits 15 seconds unless changed")
        expectShown("Still watching?", "Playback page can ask whether anyone's still watching before more episodes play")
        expectShown("Keep playing", "Playback page can turn the still-watching question off")
        expectShown("Buffer", "Playback page has the buffer size")
        expectShown("Largest", "Playback page offers a bigger buffer")
        shot("22a-settings-player")
        press("left", "left", "left", "left")
        expectFocus("Player", "Left from the pages returns to Player")

        press("down")
        expectFocus("Subtitles", "Down to the Subtitles section")
        expectShown("How subtitles look", "Subtitles section")
        expectShown("Subtitles on by themselves", "Subtitles can turn on by themselves in a chosen language")
        expectShown("Netflix style", "Subtitles section has the subtitle look")
        shot("22f-settings-subtitles")

        press("down")
        expectFocus("Online services", "Down to Online services")
        expectShown("Type these on your phone", "The keys can be typed on a phone")
        expectShown("OMDb: more ratings", "Online services offers more ratings")
        expectShown("OMDb key", "Online services has a place for the OMDb key")
        expectShown("OpenSubtitles API key", "Online services has the subtitles key")
        shot("21-settings-online")

        press("down")
        expectFocus("Appearance", "Down to Appearance")
        expectShown("Lagoon", "Appearance section has the themes")
        expectShown("Start on", "Appearance chooses where Skyfall opens")
        expectShown("Last channel", "Skyfall can open on the last channel")
        expectShown("Films and Series", "Appearance chooses the library or the categories")
        shot("22-settings-appearance")

        press("down")
        expectShown("Save a backup now", "Backup section")
        expectShown("Sync with your other boxes", "Backup section offers sync between boxes")
        expectShown("Copy from another box", "Backup section can copy another box's set-up")
        shot("22d-settings-backup")

        DemoData.offerUpdate = true
        press("down")
        expectFocus("Updates and diagnostics", "Down to Updates and diagnostics")
        expectShown("Run speed test", "Updates and diagnostics offers the speed test")
        press("right")
        // Right from a section name lands on the page's first control: here, Check for updates.
        expectFocus("Check for updates", "Right from Updates and diagnostics lands on Check for updates")
        expectShown("GitHub access token", "Updates can use a GitHub access token while the repository is private")
        // Left from a button low on the page comes back to this section, not whichever name is level with it.
        repeat(8) { if (!focusedText().contains("Run speed test", ignoreCase = true)) press("down") }
        press("left")
        expectFocus("Updates and diagnostics", "Left from Run speed test returns to Updates and diagnostics")
        press("right")
        repeat(8) { if (!focusedText().contains("Check for updates", ignoreCase = true)) press("up") }
        press("ok")
        expectShown("Build 999 is ready", "Updates finds the newer build")
        expectShown("Download and install", "Updates offers to install it")
        shot("22b-settings-updates")
    }

    @Test fun lagoon() {
        open(Dest.HOME, ThemeId.LAGOON)
        shot("23-theme-lagoon")
    }

    @Test fun orchid() {
        open(Dest.HOME, ThemeId.ORCHID)
        shot("24-theme-orchid")
    }

    @Test fun midnight() {
        open(Dest.HOME, ThemeId.MIDNIGHT)
        shot("25-theme-midnight")
    }

    @Test fun christmas() {
        open(Dest.HOME, ThemeId.CHRISTMAS)
        shot("25c-theme-christmas")
        press("right")
        expectFocus("Resume", "The Christmas theme works like any other")
        christmasCountdown(LocalDate.now())?.let { expectShown(it, "Home counts down to Christmas in the Christmas theme") }
        shot("25d-theme-christmas-browsing")
        if (Christmas.inSeason(LocalDate.now())) {
            // The Holiday Collection, from the big banner under the hero.
            press("down")
            expectFocus("Christmas collection", "Down to the Christmas banner")
            press("ok")
            settle(6)
            expectShown("Christmas", "The Holiday collection opens with Christmas rows")
            shot("25e-holiday-collection")
            moveTo("Paper Moons", "down", max = 4, step = "Down to the Holiday collection's Top 10")
            settle()
            shot("25f-holiday-collection-tile")
            press("back")
            expectShown("CARRY ON WATCHING", "Back from the Holiday collection returns Home")
        }
    }
}

/** The start-up screen picture (named here, where "app" isn't the test's own app property). */
private val SplashRes = app.tvplayer.R.drawable.splash
