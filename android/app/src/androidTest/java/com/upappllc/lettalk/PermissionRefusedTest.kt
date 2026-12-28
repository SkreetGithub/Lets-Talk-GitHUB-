package com.upappllc.lettalk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.demo.DemoBackend
import com.upappllc.lettalk.ui.tour.Tour
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * Someone taps "Don't allow" on Android's own questions. Run alone by ci/run-emulator.sh, which takes the
 * permissions away first (a running app can't lose them without being closed).
 */
@RunWith(AndroidJUnit4::class)
class PermissionRefusedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext

    private fun shot(name: String) {
        Thread.sleep(700)
        device.takeScreenshot(File(File(context.filesDir, "screenshots").apply { mkdirs() }, "p_$name.png"))
    }

    private fun find(s: BySelector, what: String): UiObject2 = device.wait(Until.findObject(s), 15_000) ?: run {
        shot("FAILED"); fail("not on screen: $what"); throw IllegalStateException()
    }

    private fun refuse() {
        val button = By.res(Pattern.compile(".*:id/permission_deny.*button"))
        find(button, "Android's Don't allow button")
        // Android ignores taps while its question is still sliding in (seen on the 16 KB emulator).
        repeat(4) {
            Thread.sleep(700)
            runCatching { device.findObject(button)?.click() }
            if (device.wait(Until.gone(button), 2_000) == true) return
        }
    }

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    @Test
    fun everythingRefused() {
        assertFalse("the microphone must be refused for this test", has(Manifest.permission.RECORD_AUDIO))
        assertFalse("contacts must be refused for this test", has(Manifest.permission.READ_CONTACTS))
        assertFalse("location must be refused for this test", has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION))
        instrumentation.runOnMainSync { AppState.changeLanguage("en") }
        Tour.finish(context, DemoBackend.ME)
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("lettalk_demo", true)
        )
        find(By.text("Sign In"), "Sign In")
        val fields = device.findObjects(By.clazz("android.widget.EditText"))
        fields[0].text = "demo@lettalk.app"; fields[1].text = "demo1234"
        find(By.text("Sign In"), "Sign In").click()

        // A call without the microphone: no call, a reason, and the way to turn it on.
        find(By.textContains("Maria Lopez"), "Maria").click()
        find(By.desc("Voice Call"), "Voice Call").click()
        refuse()
        find(By.text("Let Talk needs the microphone for calls."), "the reason")
        find(By.text("Open Settings"), "Open Settings")
        shot("call_no_microphone")
        assertFalse(CallManager.isBusy)
        find(By.text("OK"), "OK").click()

        // A voice message. Android may or may not ask a second time.
        find(By.desc("Voice Message"), "Voice Message").click()
        if (device.wait(Until.hasObject(By.res(Pattern.compile(".*:id/permission_deny.*button"))), 4_000) == true) refuse()
        find(By.textContains("Microphone access is off"), "the reason")
        shot("voice_message_no_microphone")
        find(By.text("Open Settings"), "Open Settings").click()
        device.wait(Until.hasObject(By.pkg(Pattern.compile(".*settings.*"))), 10_000)
        assertEquals("the phone's Settings opened", true, device.currentPackageName.contains("settings"))
        device.pressBack()
        find(By.desc("Voice Message"), "back in the chat")

        // Taking a photo.
        find(By.desc("Add"), "Add").click()
        find(By.text("Take Photo"), "Take Photo").click()
        refuse()
        find(By.text("Turn on Camera for Let Talk in Settings to take a photo."), "the reason")
        find(By.text("Open Settings"), "Open Settings")
        shot("photo_no_camera")

        // My location.
        find(By.desc("Add"), "Add").click()
        find(By.text("My Location"), "My Location").click()
        refuse()
        find(By.textContains("Location access is off for Let Talk"), "the reason")
        find(By.text("Open Settings"), "Open Settings")
        shot("location_refused")
        find(By.text("Cancel"), "Cancel").click()
        find(By.desc("Voice Message"), "still in the chat")
        device.pressBack()

        // Find Friends without the address book.
        find(By.text("Contacts"), "Contacts").click()
        find(By.desc("Add Contact"), "Add Contact").click()
        find(By.text("Scan QR Code"), "Scan QR Code").click()
        // The second question about the camera: Android may or may not ask again.
        if (device.wait(Until.hasObject(By.res(Pattern.compile(".*:id/permission_deny.*button"))), 5_000) == true) refuse()
        find(By.text("Let Talk needs the camera to scan a QR code."), "the reason")
        find(By.text("Open Settings"), "Open Settings")
        shot("qr_no_camera")
        find(By.textContains("From My"), "From My Phone Contacts").click()
        find(By.text("Continue"), "Continue").click()
        refuse()
        find(By.text("Open Settings"), "Open Settings")
        shot("contacts_refused")

        // Speaking into the translator.
        repeat(4) { if (!device.hasObject(By.text("Translator"))) { device.pressBack(); device.wait(Until.hasObject(By.text("Translator")), 2_000) } }
        find(By.text("Translator"), "Translator").click()
        find(By.desc("Voice input"), "Voice input").click()
        if (device.wait(Until.hasObject(By.text("I Agree")), 3_000) == true) find(By.text("I Agree"), "I Agree").click()
        if (device.wait(Until.hasObject(By.res(Pattern.compile(".*:id/permission_deny.*button"))), 4_000) == true) refuse()
        find(By.textContains("Turn on Microphone for Let Talk"), "the reason")
        find(By.text("Open Settings"), "Open Settings")
        shot("translator_no_microphone")
        find(By.text("Cancel"), "Cancel").click()

        // Scanning text. The camera was refused before, so Android may not ask again.
        find(By.desc("Scan Text"), "Scan Text").click()
        find(By.text("Take Photo"), "Take Photo").click()
        if (device.wait(Until.hasObject(By.res(Pattern.compile(".*:id/permission_deny.*button"))), 4_000) == true) refuse()
        find(By.textContains("Let Talk needs the camera to scan text"), "the reason")
        find(By.text("Open Settings"), "Open Settings")
        shot("scan_text_no_camera")
        find(By.text("Cancel"), "Cancel").click()
    }

    /** Someone calls, I tap Answer but not the microphone: she isn't left waiting, and I see why. */
    @Test
    fun answeringWithoutTheMicrophone() {
        assertFalse("the microphone must be refused for this test", has(Manifest.permission.RECORD_AUDIO))
        val me = "00000000-0000-4000-8000-0000000000aa"; val ana = "00000000-0000-4000-8000-000000000001"
        val world = CallWorld(mapOf(me to "Demo User", ana to "Ana Ruiz"))
        instrumentation.runOnMainSync {
            com.upappllc.lettalk.demo.Demo.disable()
            AppState.changeLanguage("en")
            CallManager.server = world.client(me)
        }
        try {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val id = kotlinx.coroutines.runBlocking { world.client(ana).let { s -> s.newCallId().also { s.createCall(it, me, false) } } }
            find(By.desc("Answer"), "Answer").click()
            // After two refusals Android doesn't ask any more: then the answer is "no" at once.
            if (device.wait(Until.hasObject(By.res(Pattern.compile(".*:id/permission_deny.*button"))), 5_000) == true) refuse()
            find(By.text("Let Talk needs the microphone for calls."), "the reason")
            find(By.text("Open Settings"), "Open Settings")
            shot("answer_no_microphone")
            assertEquals("she is told", "rejected", world.status(id))
            find(By.text("OK"), "OK").click()
        } finally {
            instrumentation.runOnMainSync { CallManager.stopWatchingIncoming(); CallManager.server = com.upappllc.lettalk.call.Signaling }
        }
    }
}
