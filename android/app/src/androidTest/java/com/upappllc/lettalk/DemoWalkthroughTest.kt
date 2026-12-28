package com.upappllc.lettalk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.demo.DemoBackend
import com.upappllc.lettalk.ui.tour.Tour
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Walks through the app in DEMO MODE (no server, no key) on an emulator, the way a person would,
 * and saves a screenshot of each screen to <app files>/screenshots (pulled by CI as an artifact).
 *
 * Covers: sign-in → chats → chat with an incoming message translated (+ Show Original) → sending →
 * voice call (ringing, then connected with a translated subtitle) → contacts → add contact →
 * settings → switching the app to Arabic (right-to-left) and back.
 */
@RunWith(AndroidJUnit4::class)
class DemoWalkthroughTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.READ_CONTACTS)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val shots = File(context.filesDir, "screenshots").apply { mkdirs() }
    private var step = 0
    private var prefix = "a"   // a = main walkthrough, g = group calls, t = tour

    @Before
    fun setUp() {
        instrumentation.runOnMainSync { AppState.changeLanguage("en") }
        device.pressHome()
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { AppState.changeLanguage("en") }
    }

    private fun shot(name: String) {
        device.waitForIdle()
        Thread.sleep(600)
        device.takeScreenshot(File(shots, String.format(Locale.US, "%s%02d_%s.png", prefix, ++step, name)))
    }

    /**
     * Android 16's test tool sometimes keeps an old picture of the screen (run 52105972079: "Got it" was on the
     * screenshot but "not found"). Half way, its memory is emptied and it looks again.
     */
    private fun waitFor(selector: BySelector, what: String, timeout: Long = 20_000): UiObject2 =
        device.wait(Until.findObject(selector), timeout / 2) ?: run {
            if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            device.wait(Until.findObject(selector), timeout / 2)
        } ?: run {
            shot("FAILED_waiting_for_" + what.replace(Regex("[^A-Za-z0-9]"), "_").take(40))
            fail("Timed out waiting for: $what"); throw IllegalStateException()
        }

    /** Finds it and taps it; looks again if the screen redrew between the two (still fails if it isn't there). */
    private inner class Target(private val selector: BySelector, private val what: String) {
        private val first = waitFor(selector, what)
        val text: String get() = first.text
        val visibleCenter get() = first.visibleCenter
        fun click() {
            var o = first
            repeat(3) {
                try { o.click(); return } catch (e: StaleObjectException) { o = waitFor(selector, what) }
            }
            o.click()
        }
    }

    private fun text(t: String) = Target(By.text(t), t)
    private fun textContains(t: String) = Target(By.textContains(t), t)
    private fun desc(d: String) = Target(By.desc(d), d)

    // Compose merges a clickable row's texts into one accessibility node ("Maria Lopez, 3:05 PM, …"),
    // so rows are found with textContains; single labels with text.

    private fun arabic(id: Int): String {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) }
        return context.createConfigurationContext(config).getString(id)
    }

    private fun editTexts(count: Int): List<UiObject2> {
        device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 10_000)
        val fields = device.findObjects(By.clazz("android.widget.EditText"))
        assertTrue("expected $count text fields, found ${fields.size}", fields.size >= count)
        return fields
    }

    /** The Save button can sit below the fold (or under the keyboard): scroll the page down. */
    private fun scrollToBottom() {
        repeat(3) { device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 1f) }
        device.waitForIdle()
    }

    /** Scrolls down the page until something matching `selector` is on screen. */
    private fun scrollTo(selector: BySelector, what: String, direction: Direction = Direction.DOWN): UiObject2 {
        repeat(8) {
            device.wait(Until.findObject(selector), 1_500)?.let { return it }
            device.findObject(By.scrollable(true))?.scroll(if (it < 4) direction else Direction.DOWN, 0.6f)
        }
        return waitFor(selector, what, 2_000)
    }

    @Test
    fun demoWalkthrough() {
        // The first-run tour shows once per user: make sure it shows in this run.
        Tour.resetSeen(context, DemoBackend.ME)
        // Starts at Sign In, whatever ran before it in this process.
        instrumentation.runOnMainSync { Demo.disable() }
        // Launch in demo mode.
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("lettalk_demo", true)
        )

        // 1. Sign in
        text("Sign In")
        text("Sign in with Google")
        shot("sign_in")
        val fields = editTexts(2)
        fields[0].text = "demo@lettalk.app"
        fields[1].text = "demo1234"
        text("Sign In").click()

        // 1b. First-run product tour: one screenshot per step, then "Got it".
        text("Next")
        val steps = Tour.steps
        steps.forEachIndexed { i, id ->
            textContains("${i + 1} of ${steps.size}")
            prefix = "t"
            shot("tour_${i + 1}_$id")
            prefix = "a"
            text(if (i == steps.lastIndex) "Got it" else "Next").click()
        }
        device.wait(Until.gone(By.text("Got it")), 5_000)

        // 2. Chats (last message already translated into English)
        textContains("Maria Lopez")
        textContains("Are you going to be at the store")
        shot("chats")

        // 3. Chat with translation + Show Original
        textContains("Maria Lopez").click()
        textContains("Are you going to be at the store at 3pm?")
        textContains("Show Original")
        shot("chat_translated")
        device.findObjects(By.textContains("Show Original")).maxByOrNull { it.visibleCenter.y }!!.click()   // the lowest one
        textContains("¿Vas a estar en la tienda a las 3 p.m.?")
        shot("chat_show_original")

        // Send a message
        val composer = editTexts(1).last()
        composer.text = "See you there!"
        desc("Send").click()
        textContains("See you there!")
        shot("chat_sent")

        // 4. Voice call: ringing, then connected with a translated subtitle
        desc("Voice Call").click()
        textContains("Calling")
        shot("call_ringing")
        waitFor(By.textContains("Connected"), "Connected", 15_000)
        text("Hi, can you hear me well?")
        shot("call_connected_subtitle")
        desc("End call").click()
        device.wait(Until.gone(By.text("Hi, can you hear me well?")), 10_000)
        Thread.sleep(2500)   // "Call ended" stays on screen for a moment
        device.pressBack()

        // 5. Contacts + Add Contact
        text("Contacts").click()
        textContains("Kenji Sato")
        shot("contacts")
        desc("Add Contact").click()
        textContains("Scan QR Code")
        textContains("From My")
        shot("add_contact")
        scrollToBottom()                 // the form is below the ways to scan; a small phone shows only its first field
        val form = editTexts(3)
        form[0].text = "Test Friend"
        form[1].text = "(404) 555-0123"
        scrollToBottom()
        text("Save").click()
        textContains("Test Friend")
        shot("contact_added")

        // 6. Settings
        text("More").click()
        textContains("My Let Talk Number")
        shot("settings")

        // 6b. The phone's Back from a Settings page returns to Settings (it used to close the app).
        textContains("Audio & Video").click()
        device.wait(Until.gone(By.textContains("My Let Talk Number")), 5_000)
        shot("settings_audio_video")
        device.pressBack()
        textContains("My Let Talk Number")

        // 7. Language switch to Arabic (right-to-left) and back
        textContains("Language & Translation").click()
        scrollTo(By.textContains("العربية"), "Arabic").click()
        val settingsAr = text(arabic(R.string.s_settings))
        val chatsTab = text(arabic(R.string.s_chats))
        val width = device.displayWidth
        assertTrue(
            "Arabic should lay out right-to-left: the first tab (Chats) must be on the right " +
                "(x=${chatsTab.visibleCenter.x}, width=$width)",
            chatsTab.visibleCenter.x > width / 2
        )
        assertTrue(settingsAr.text == arabic(R.string.s_settings))
        shot("settings_arabic_rtl")
        textContains(arabic(R.string.s_language_translation)).click()
        scrollTo(By.textContains("English"), "English", Direction.UP).click()
        textContains("My Let Talk Number")
        shot("settings_english_again")
    }

    /** The screens the walkthrough doesn't open, in the dark theme. */
    @Test
    fun otherScreensInTheDark() {
        prefix = "d"
        device.executeShellCommand("cmd uimode night yes")
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("lettalk_demo", true)
            )
            if (device.wait(Until.hasObject(By.text("Sign In")), 6_000)) {
                val fields = editTexts(2)
                fields[0].text = "demo@lettalk.app"
                fields[1].text = "demo1234"
                text("Sign In").click()
            }
            if (device.wait(Until.hasObject(By.text("Skip")), 4_000)) text("Skip").click()
            textContains("Maria Lopez")
            shot("chats")
            textContains("Maria Lopez").click()
            textContains("Show Original")
            shot("chat")
            device.pressBack()
            text("Calls").click()
            textContains("Missed")
            shot("calls")
            text("Translator").click()
            editTexts(1)[0].text = "ありがとう、また明日！"
            text("Translate")
            shot("translator")
            text("Contacts").click()
            desc("Add Contact").click()
            shot("add_contact")
            textContains("From My").click()
            textContains("None of your contacts")
            shot("find_friends")
            device.pressBack(); textContains("From My"); device.pressBack()
            text("More").click()
            textContains("My Let Talk Number")
            shot("settings")
            textContains("Language & Translation").click()
            textContains("Deutsch")
            shot("language")
            device.pressBack()
            textContains("My QR Code").click()
            textContains("Friends scan this")
            shot("qr")
            device.pressBack()
            scrollTo(By.text("Sign Out"), "Sign Out").click()
            textContains("Are you sure")
            shot("sign_out")
            text("Cancel").click()
        } finally {
            device.executeShellCommand("cmd uimode night no")
        }
    }

    /** Group calls (demo mode): New group call from Contacts → 2×2 grid; "Add person" during a 1-on-1 call. */
    @Test
    fun groupCallGrid() {
        prefix = "g"
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("lettalk_demo", true)
        )
        // Signed in already if the other test ran first in this process.
        if (device.wait(Until.hasObject(By.text("Sign In")), 6_000)) {
            val fields = editTexts(2)
            fields[0].text = "demo@lettalk.app"
            fields[1].text = "demo1234"
            text("Sign In").click()
        }
        if (device.wait(Until.hasObject(By.text("Skip")), 4_000)) text("Skip").click()
        text("Contacts").click()
        desc("New group call").click()
        textContains("Maria Lopez").click()
        textContains("Kenji Sato").click()
        textContains("Amira Haddad").click()
        shot("group_pick_people")
        text("Call").click()
        textContains("Group call")
        textContains("Hi everyone, can you all hear me?")
        shot("group_grid_2x2_subtitles")
        desc("Leave call").click()
        device.wait(Until.gone(By.textContains("Group call")), 10_000)
        Thread.sleep(1500)

        // "Add person" during a 1-on-1 call moves both people into a group call.
        text("Chats").click()
        textContains("Maria Lopez").click()
        desc("Voice Call").click()
        waitFor(By.textContains("Connected"), "Connected", 15_000)
        desc("Add person").click()
        textContains("Kenji Sato").click()
        shot("one_to_one_add_person")
        text("Call").click()
        textContains("Group call")
        shot("group_after_add_person")
        desc("Leave call").click()
        device.wait(Until.gone(By.textContains("Group call")), 10_000)
    }
}
