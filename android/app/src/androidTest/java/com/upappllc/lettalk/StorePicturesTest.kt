package com.upappllc.lettalk

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.TranslatorStore
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.demo.DemoBackend
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.ui.tour.Tour
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Full-size pictures of the real app with sample data, for Google Play (play/graphics). Group calls are hidden, as in the store version. Run alone by ci/run-emulator.sh. */
@RunWith(AndroidJUnit4::class)
class StorePicturesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext

    private fun shot(name: String) {
        device.waitForIdle()
        Thread.sleep(1_000)
        device.takeScreenshot(File(File(context.filesDir, "screenshots").apply { mkdirs() }, "s_$name.png"))
    }

    private fun find(s: BySelector, what: String): UiObject2 = device.wait(Until.findObject(s), 10_000) ?: run {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        device.wait(Until.findObject(s), 10_000)
    } ?: run { shot("FAILED"); fail("not on screen: $what"); throw IllegalStateException() }

    private fun bar(command: String) = device.executeShellCommand("am broadcast -a com.android.systemui.demo -e command $command")

    @Test
    fun pictures() {
        device.executeShellCommand("settings put global sysui_demo_allowed 1")
        bar("enter"); bar("clock -e hhmm 1000"); bar("notifications -e visible false")
        bar("battery -e level 100 -e plugged false"); bar("network -e wifi show -e level 4 -e fully true -e mobile hide")
        instrumentation.runOnMainSync {
            Demo.disable()
            GroupFlag.offForPictures = true
            AppState.changeLanguage("en"); AppState.changeAiConsent(true); AppState.changeTheme("light")
        }
        Tour.finish(context, DemoBackend.ME)
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("lettalk_demo", true)
            )
            find(By.text("Sign In"), "Sign In")
            val fields = device.findObjects(By.clazz("android.widget.EditText"))
            fields[0].text = "demo@lettalk.app"; fields[1].text = "demo1234"
            find(By.text("Sign In"), "Sign In").click()
            find(By.textContains("Are you going to be at the store"), "the chats, translated")
            shot("1_chats")
            find(By.textContains("Maria Lopez"), "Maria").click()
            find(By.textContains("Show Original"), "a translated message")
            shot("2_chat")
            find(By.desc("Voice Call"), "Voice Call").click()
            find(By.text("Hi, can you hear me well?"), "the subtitle")
            assertFalse("group calls are off in the store version", device.hasObject(By.desc("Add person")))
            shot("3_call")
            find(By.desc("End call"), "End call").click()
            device.wait(Until.gone(By.text("Hi, can you hear me well?")), 10_000)
            Thread.sleep(2_500)
            device.pressBack()
            find(By.text("Contacts"), "Contacts").click()
            find(By.textContains("Kenji Sato"), "Kenji")
            assertFalse("group calls are off in the store version", device.hasObject(By.desc("New group call")))
            shot("4_contacts")
            find(By.text("Translator"), "Translator").click()
            instrumentation.runOnMainSync { TranslatorStore.usePair("es", "en") }
            find(By.clazz("android.widget.EditText"), "the box").text = "¿Vas a estar en la tienda a las 3 p.m.?"
            find(By.text("Translate"), "Translate").click()
            find(By.text("Are you going to be at the store at 3pm?"), "the translation")
            shot("5_translator")
            find(By.text("More"), "More").click()
            find(By.textContains("Language & Translation"), "Language & Translation").click()
            find(By.textContains("Deutsch"), "the languages")
            shot("6_languages")
        } finally {
            instrumentation.runOnMainSync { GroupFlag.offForPictures = false; AppState.changeTheme("system"); AppState.changeAiConsent(false) }
            bar("exit")
        }
    }
}
