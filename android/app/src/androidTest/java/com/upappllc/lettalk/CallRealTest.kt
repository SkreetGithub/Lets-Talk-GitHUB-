package com.upappllc.lettalk

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallStatus
import com.upappllc.lettalk.call.LiveTranslation
import com.upappllc.lettalk.call.Signaling
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.demo.Demo
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * The app's REAL 1-on-1 call code (CallManager) with real WebRTC connections, on one phone: the app is one
 * person, a made-up person with the iPhone's protocol is the other. The server is in memory.
 * Not covered here: the real Supabase server, two real phones, real voices.
 */
@RunWith(AndroidJUnit4::class)
class CallRealTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val me = "00000000-0000-4000-8000-0000000000aa"
    private val ana = "00000000-0000-4000-8000-000000000001"
    private val world = CallWorld(mapOf(me to "Demo User", ana to "Ana Ruiz"))
    private lateinit var her: CallPerson
    private val app get() = CallManager

    private fun <T> ui(block: () -> T): T {
        val r = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { r.set(runCatching(block)) }
        return r.get().getOrThrow()
    }

    private fun status() = ui { app.status }

    private fun until(what: String, seconds: Int = 25, check: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(100) }
        val links = Internet.links()
        shot("FAILED")
        fail("Not within $seconds s: $what. network=$links status=${status()} error=${ui { app.errorMessage }} server=${world.ids().map { world.status(it) }}")
    }

    /** Both ends say connected, and sound packets from the app keep arriving. */
    private fun assertTalking(seconds: Int = 25) {
        until("connected", seconds) { status() == CallStatus.Connected && her.connected }
        val before = her.audioPackets()
        until("sound arriving at Ana", 15) { her.audioPackets() > before + 20 }
    }

    private fun shot(name: String) {
        Thread.sleep(700)
        val dir = File(context.filesDir, "screenshots").apply { mkdirs() }
        device.takeScreenshot(File(dir, "c_$name.png"))
    }

    private fun call(video: Boolean = false): String {
        ui { app.startCall(ana, "Ana Ruiz", null, video) }
        return ui { app.call }!!.id
    }

    private fun tap(label: String) {
        val b = device.wait(Until.findObject(By.desc(label)), 8000)
        assertNotNull("button $label", b)
        b.click()
    }

    private fun openApp(callId: String? = null) = context.startActivity(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (callId != null) putExtra("call_id", callId) else addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) }
    )

    private fun notification(id: Int) = context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == id }

    @Before
    fun setUp() {
        ui {
            Demo.disable()
            AppState.changeLanguage("en")
            AppState.changeSpeakTranslations(false)
            AppState.profile = Profile(me, "", "Demo User", "")
            app.server = world.client(me)
            app.errorMessage = null
            app.factory()
        }
        her = CallPerson(ana, world)
        openApp()
        device.waitForIdle()
        Thread.sleep(1500)
        until("the last call to be over", 10) { status() == CallStatus.Idle }
        forgetMissedCalls()
    }

    @After
    fun tearDown() {
        world.offline.clear()
        world.dropWrites.set(0)
        ui { app.hangUp() }
        her.stop()
        Thread.sleep(2000)
        forgetMissedCalls()
        ui {
            app.stopWatchingIncoming()
            app.server = Signaling
            app.errorMessage = null
            AppState.changeSpeakTranslations(true)
            AppState.profile = null
        }
    }

    /** I call, muted while it rings; she answers, we talk, she turns her camera on, a subtitle arrives; she hangs up. */
    @Test
    fun iCallSheAnswersSheHangsUp() {
        val id = call()
        ui { app.startCall(ana, "Ana Ruiz", null, false); app.errorMessage = null }     // second tap
        ui { app.toggleMute() }
        until("the server has the call") { world.status(id) == "initiated" }
        assertEquals("one call, not two", 1, world.ids().size)
        shot("01_calling")
        her.answer(id)
        assertTalking()
        assertEquals("muted before it connected: stays muted, camera off", false to false, ui { app.sending() })
        ui { app.toggleMute() }
        assertEquals("unmuted", true to false, ui { app.sending() })
        until("she knows my camera is off") { her.last("video")?.optString("on") == "0" }
        her.say(JSONObject().put("type", "subtitle").put("lang", "en").put("source", "es").put("original", "Hola").put("translated", "Hello from Ana"))
        until("her words on my screen") { ui { LiveTranslation.subtitle } == "Hello from Ana" }
        shot("02_connected")
        ui { app.setVideo(true) }
        until("she sees my camera is on") { her.last("video")?.optString("on") == "1" }
        her.say(JSONObject().put("type", "video").put("on", "1"))
        until("her camera is on") { ui { app.remoteVideoOn } }

        her.hangUp()
        until("the call closes when she hangs up", 6) { status() == CallStatus.Idle }
        assertNull("no error for a normal end", ui { app.errorMessage })
        assertNull(ui { app.call })
        assertEquals("ended", world.status(id))
    }

    /** She calls, I tap Answer, we talk, I tap End; right after that she can call again. */
    @Test
    fun sheCallsIAnswerIHangUp() {
        val id = her.call(me)
        until("ringing") { status() == CallStatus.Incoming }
        assertEquals("Ana Ruiz", ui { app.call }?.otherName)
        shot("03_incoming")
        tap("Answer")
        ui { app.answer() }                                    // a second tap changes nothing
        assertTalking()
        assertEquals("answered", world.status(id))
        tap("End call")
        until("closed at once", 3) { status() == CallStatus.Ended || status() == CallStatus.Idle }
        until("the server knows") { world.status(id) == "ended" }
        her.vanish()
        val again = her.call(me)
        until("ringing again") { status() == CallStatus.Incoming && ui { app.call }?.id == again }
        ui { app.answer() }
        assertTalking()
    }

    /** I decline; she gives up while it rings; she gives up in the same second I answer. */
    @Test
    fun declineAndCallerGivesUp() {
        val first = her.call(me)
        until("ringing") { status() == CallStatus.Incoming }
        tap("Decline")
        until("declined") { world.status(first) == "rejected" && status() == CallStatus.Idle }

        her.vanish()
        val second = her.call(me)
        until("ringing") { status() == CallStatus.Incoming }
        her.hangUp()
        until("stops ringing", 6) { status() == CallStatus.Idle }
        assertEquals("ended", world.status(second))

        val third = her.call(me)
        until("ringing") { status() == CallStatus.Incoming }
        her.hangUp()
        ui { app.answer() }
        until("no stuck 'Connecting'", 8) { status() == CallStatus.Idle }
        assertEquals("a call that was over stays over", "ended", world.status(third))
        assertNull(ui { app.errorMessage })
    }

    /** She declines; then nobody answers for 45 seconds. */
    @Test
    fun sheDeclinesThenNobodyAnswers() {
        val first = call()
        until("the server has it") { world.status(first) == "initiated" }
        her.reject(first)
        until("closes when she declines", 6) { status() == CallStatus.Idle }

        val second = call()
        Thread.sleep(35_000)
        assertEquals("still ringing", CallStatus.Initiating, status())
        until("closes by itself when nobody answers", 20) { status() == CallStatus.Idle }
        until("counted as missed") { world.status(second) == "missed" }
    }

    @Test
    fun blockedCallerDoesNotRing() {
        world.blocks += me to ana
        val id = her.call(me)
        ui { app.onIncomingPush(id) }                          // also not through the background service
        until("declined for me") { world.status(id) == "rejected" }
        repeat(20) { assertEquals(CallStatus.Idle, status()); Thread.sleep(100) }
    }

    /** Hanging up while the call is still being created must stop her phone from ringing. */
    @Test
    fun hangUpWhileStarting() {
        world.slowCreateMs.set(2500)
        val id = call()
        Thread.sleep(600)
        ui { app.hangUp() }
        until("closed at once", 3) { status() == CallStatus.Idle }
        until("the server has the call and it is over", 8) { world.status(id) == "ended" }
        assertEquals("nothing was sent for it", 0, world.offers(id))
        assertEquals(CallStatus.Idle, status())
        // Again, now in the moment it goes out: starting and stopping the call service must not close the app.
        world.slowCreateMs.set(0)
        repeat(5) {
            val next = call()
            until("created") { world.status(next) != null }
            ui { app.hangUp() }
            until("over") { world.status(next) == "ended" && status() == CallStatus.Idle }
        }
    }

    /** Lost requests: when calling, when answering, and a call that was created without the phone hearing it. */
    @Test
    fun droppedRequests() {
        world.flaky = me
        world.dropWrites.set(3)
        val id = call()
        until("the server has it") { world.status(id) == "initiated" }
        her.answer(id)
        assertTalking()
        world.dropWrites.set(1)
        ui { app.hangUp() }
        until("she is told even though the first try got lost") { world.status(id) == "ended" }
        until("closed") { status() == CallStatus.Idle }
        her.vanish()

        her.call(me)
        until("ringing") { status() == CallStatus.Incoming }
        world.dropWrites.set(3)
        ui { app.answer() }
        assertTalking()
        her.hangUp()
        until("closed") { status() == CallStatus.Idle }

        world.loseCreateAnswer = true
        val ghost = call()
        until("a clear message") { ui { app.errorMessage } == "The call couldn't be started. Check your internet and try again." }
        until("her phone stops ringing") { world.status(ghost) == "ended" }
    }

    @Test
    fun noInternetWhenStarting() {
        world.offline += me
        call()
        until("a clear message") { status() == CallStatus.Idle && ui { app.errorMessage } == "The call couldn't be started. Check your internet and try again." }
        shot("04_no_internet")
    }

    /** The phone really loses its internet (airplane mode) during a call, then gets it back. */
    @Test
    fun internetGoesAwayAndComesBack() {
        val id = call()
        until("the server has it") { world.status(id) == "initiated" }
        her.answer(id)
        assertTalking()
        try {
            world.offline += listOf(me, ana)
            Internet.off({ device.executeShellCommand(it) }) { status() == CallStatus.Disconnected }
            until("shows it is disconnected", 30) { status() == CallStatus.Disconnected }
            shot("05_disconnected")
            Thread.sleep(5000)
            assertEquals("the call is kept", CallStatus.Disconnected, status())
        } finally {
            Internet.on { device.executeShellCommand(it) }
            Thread.sleep(5000)
            world.offline.clear()
        }
        assertTalking(35)
    }

    /** Her phone dies: the call doesn't hang forever, and says why it ended. */
    @Test
    fun herPhoneDies() {
        val id = call()
        until("the server has it") { world.status(id) == "initiated" }
        her.answer(id)
        assertTalking()
        her.vanish()
        until("ends by itself", 90) { status() == CallStatus.Idle }
        assertEquals("The connection was lost.", ui { app.errorMessage })
        shot("06_lost")
        until("the server knows") { world.status(id) == "ended" }
    }

    /** Decline works without opening the app; Answer opens the call and answers it. */
    @Test
    fun answerAndDeclineOnTheNotification() {
        device.pressHome()
        Thread.sleep(2500)
        val first = her.call(me)
        until("ringing with a notification") { status() == CallStatus.Incoming && notification(4202) }
        tapOnTheNotification("decline") { shot(it) }
        until("declined") { world.status(first) == "rejected" && status() == CallStatus.Idle }
        until("the notification is gone", 5) { !notification(4202) }
        assertFalse("the app stayed closed", com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground)
        assertEquals("declined is not missed", emptyList<Any>(), missedCalls())
        her.vanish()
        device.pressHome()

        val second = her.call(me)
        until("ringing with a notification") { status() == CallStatus.Incoming && notification(4202) }
        tapOnTheNotification("answer") { shot(it) }
        assertTalking()
        assertEquals("answered", world.status(second))
        tap("End call")
        until("closed") { status() == CallStatus.Idle }
    }

    /** She gives up while it rings and Let Talk is not open: her name stays as a missed call. Not when I answered on another phone. */
    @Test
    fun missedCallLeavesANotification() {
        device.pressHome()
        Thread.sleep(2500)
        val first = her.call(me)
        until("ringing") { status() == CallStatus.Incoming && notification(4202) }
        world.client(me).let { other -> kotlinx.coroutines.runBlocking { other.answer(first, false) } }      // my other phone
        until("stops ringing here") { status() == CallStatus.Idle && !notification(4202) }
        assertEquals("answered elsewhere is not missed", emptyList<Any>(), missedCalls())
        her.vanish()

        her.call(me)
        until("ringing") { status() == CallStatus.Incoming && notification(4202) }
        her.hangUp()
        until("stops ringing") { status() == CallStatus.Idle && !notification(4202) }
        until("a missed call from Ana", 5) { missedCalls() == listOf("Ana Ruiz" to "Missed Call · Audio") }
    }

    /** Ringtone and vibration, each only when wanted; with call notifications off the phone stays quiet until I open Let Talk. */
    @Test
    fun ringingVibrationAndQuietCalls() {
        val ringer = com.upappllc.lettalk.call.Ringer
        fun settings(json: String) = ui { AppState.useAccountSettings(JSONObject(json)) }
        try {
            settings("{}")
            val first = her.call(me)
            until("ringing") { status() == CallStatus.Incoming }
            assertEquals("sound and vibration", true to true, ui { ringer.ringing to ringer.vibrating })
            Thread.sleep(500)
            val service = if (android.os.Build.VERSION.SDK_INT >= 31) "vibrator_manager" else "vibrator"      // what Android itself says, for the log
            device.executeShellCommand("dumpsys $service").lines().filter { it.contains("lettalk") || it.contains("urrentVibration") }.take(6)
                .forEach { android.util.Log.w("LetTalkDump", "vibration: " + it.trim()) }
            tap("Decline")
            until("declined") { world.status(first) == "rejected" && status() == CallStatus.Idle }
            assertEquals("both stop", false to false, ui { ringer.ringing to ringer.vibrating })
            her.vanish()

            settings("""{"audio":{"vibration":false}}""")
            val second = her.call(me)
            until("ringing") { status() == CallStatus.Incoming }
            assertEquals("sound only", true to false, ui { ringer.ringing to ringer.vibrating })
            tap("Decline")
            until("declined") { world.status(second) == "rejected" && status() == CallStatus.Idle }
            her.vanish()

            settings("""{"notifications":{"calls":false}}""")
            device.pressHome()
            Thread.sleep(2500)
            val third = her.call(me)
            until("the call is known") { status() == CallStatus.Incoming }
            Thread.sleep(3000)                                       // Android's own call system answers a little later
            assertEquals("quiet", false to false, ui { ringer.ringing to ringer.vibrating })
            assertFalse("no notification", notification(4202))
            assertEquals("not turned away", "initiated", world.status(third))
            openApp(third)
            tap("Answer")
            assertTalking()
            her.hangUp()
            until("closed", 6) { status() == CallStatus.Idle }
        } finally { ui { AppState.useAccountSettings(null) } }
    }

    /** The app is in the background: it rings with a notification, and a call goes on after leaving the app. */
    @Test
    fun appInBackground() {
        device.pressHome()
        Thread.sleep(2500)
        val id = her.call(me)
        until("ringing") { status() == CallStatus.Incoming }
        until("a call notification") { notification(4202) }
        shot("07_ringing_in_background")
        openApp(id)
        tap("Answer")
        assertTalking()
        assertFalse("the ringing notification is gone", notification(4202))
        device.pressHome()
        until("the 'in a call' notification", 5) { notification(4201) }
        Thread.sleep(8000)
        assertTalking()
        her.hangUp()
        until("closed", 6) { status() == CallStatus.Idle }
        until("no notification left", 5) { !notification(4201) && !notification(4202) }
        assertTrue(world.status(id) == "ended")
    }

    /** Locked with a PIN, screen off: the call lights up the screen, can be answered without the PIN, and nothing else of Let Talk shows. */
    @Test
    fun ringsOnALockedPhone() = onALockedPhone({ what, check -> until(what, check = check) }) { keys ->
        val front = com.upappllc.lettalk.call.IncomingCallNotifier
        val first = her.call(me)
        until("the call on the locked screen") { status() == CallStatus.Incoming && device.isScreenOn && front.appInForeground }
        assertTrue("still locked", keys.isDeviceLocked)
        Thread.sleep(3_000)                                      // the lock screen's clock should have faded by now
        shot("09_ringing_locked")
        tap("Answer")
        assertTalking()
        assertEquals("answered", world.status(first))
        assertTrue("answered without unlocking", keys.isDeviceLocked)
        shot("10_connected_locked")
        device.sleep()
        until("screen off") { !device.isScreenOn }
        assertTalking()                                          // the call goes on in the pocket
        her.hangUp()
        until("closed", 6) { status() == CallStatus.Idle }
        Thread.sleep(1_000)
        wakeUpAndLetTalkStaysHidden()
        her.vanish()

        device.sleep()
        until("screen off") { !device.isScreenOn }
        her.call(me)
        until("the second call on the locked screen") { status() == CallStatus.Incoming && device.isScreenOn && front.appInForeground }
        her.hangUp()
        until("stops ringing") { status() == CallStatus.Idle }
        until("the lock screen is back") { !front.appInForeground }
        assertTrue("still locked", keys.isDeviceLocked)
        assertEquals("she is not forgotten", listOf("Ana Ruiz" to "Missed Call · Audio"), missedCalls())
        shot("11_missed_locked")
    }
}
