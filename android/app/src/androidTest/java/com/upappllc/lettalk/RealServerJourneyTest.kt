package com.upappllc.lettalk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallRow
import com.upappllc.lettalk.call.CallServer
import com.upappllc.lettalk.call.CallStatus
import com.upappllc.lettalk.call.SignalRow
import com.upappllc.lettalk.call.Signaling
import com.upappllc.lettalk.data.ApiException
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.CallDirection
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.UserFacingException
import com.upappllc.lettalk.data.objects
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.group.GroupInvite
import com.upappllc.lettalk.group.GroupParticipant
import com.upappllc.lettalk.group.GroupServer
import com.upappllc.lettalk.group.GroupSignal
import com.upappllc.lettalk.group.GroupSignaling
import com.upappllc.lettalk.group.GroupStatus
import com.upappllc.lettalk.ui.tour.Tour
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.webrtc.PeerConnection
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * The whole journey with the app's own code, over real HTTP, against a throwaway server (android/e2e): a real Postgres built
 * from this project's SQL files with all its access rules, and the project's own Edge Functions. Made-up people, no real keys.
 * Not covered: the live Supabase project (it may differ from the SQL files), Google sign-in, pushes, real translation.
 * Runs only with `-e server http://10.0.2.2:5431` (ci/run-journey.sh).
 */
@RunWith(AndroidJUnit4::class)
class RealServerJourneyTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val url: String? = InstrumentationRegistry.getArguments().getString("server")
    private val http = OkHttpClient()
    private val stop = mutableListOf<() -> Unit>()
    private var wasReady = true

    /** A made-up person with an account on the throwaway server. */
    private class Human(val name: String, val email: String, val id: String, val token: String, val number: String)

    private fun <T> app(block: suspend CoroutineScope.() -> T): T = runBlocking(block = block)
    private fun <T> ui(block: () -> T): T {
        val r = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { r.set(runCatching(block)) }
        return r.get().getOrThrow()
    }

    private fun raw(method: String, path: String, token: String?, body: String? = null, prefer: String = "return=minimal"): Pair<Int, ByteArray> {
        val b = Request.Builder().url(if (path.startsWith("http")) path else url + path).header("Prefer", prefer)
        if (token != null) b.header("Authorization", "Bearer $token")
        b.method(method, body?.toRequestBody("application/json".toMediaType()))
        return http.newCall(b.build()).execute().use { it.code to (it.body?.bytes() ?: ByteArray(0)) }
    }

    /** Looking straight into the database, past the access rules. */
    private fun table(t: String, query: String): List<JSONObject> = JSONArray(String(raw("GET", "/__test/table/$t?$query", null).second)).objects()
    /** The call has been going for two hours as far as the server knows, and its hourly cleaning (v13) has just run. */
    private fun hoursPass(call: String) {
        val n = JSONObject(String(raw("GET", "/__test/hours-pass?call=$call", null).second))
        assertTrue("there was connection data to remove: $n", n.getInt("before") > 0)
        assertEquals("it is gone: $n", 0, n.getInt("left"))
    }
    private fun files(): List<String> = JSONArray(String(raw("GET", "/__test/files", null).second)).let { a -> (0 until a.length()).map { a.getString(it) } }

    private fun shot(name: String) {
        Thread.sleep(700)
        device.takeScreenshot(File(File(context.filesDir, "screenshots").apply { mkdirs() }, "j_$name.png"))
    }

    private fun until(what: String, seconds: Int = 25, check: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(150) }
        shot("FAILED")
        fail("Not within $seconds s: $what. call=${ui { CallManager.status }} ${ui { CallManager.errorMessage }} group=${ui { GroupCallManager.status }} ${ui { GroupCallManager.message }} ${ui { GroupCallManager.problem }}")
    }

    private fun see(text: String) = device.wait(Until.findObject(By.textContains(text)), 25_000) ?: run { shot("FAILED"); fail("not on screen: $text"); throw IllegalStateException() }

    private inline fun <reified T : Throwable> refused(what: String, crossinline block: suspend () -> Unit): T {
        try { app { block() } } catch (e: Throwable) { if (e is T) return e; throw AssertionError("$what: $e", e) }
        throw AssertionError("$what: it was allowed")
    }

    private fun openApp() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.waitForIdle()
    }

    private val run = System.currentTimeMillis().toString(36)

    /** Signs up through the app's own code and picks a number. The app is that person afterwards. */
    private fun join(name: String, gender: String = "female", email: String = "${name.lowercase()}.$run.${UUID.randomUUID().toString().take(6)}@example.test"): Human {
        if (Supa.session != null) app { Db.signOut() }
        assertTrue("signed in right away", app { Db.signUp(name, gender, email, PASSWORD) })
        val number = app { Db.numbersAvailable((1..5).map { "(907) %03d-%04d".format((200..999).random(), (0..9999).random()) }) }!!.first()
        app { Db.setNumber(number) }
        val s = Supa.session!!
        Tour.finish(context, s.userId)
        return Human(name, email, s.userId, s.accessToken, number)
    }

    /** Signs out whoever is in and signs [h] in, with email and password. */
    private fun be(h: Human) {
        if (Supa.session != null) app { Db.signOut() }
        app { Supa.signIn(h.email, PASSWORD); Db.loadProfile(); Db.refreshBlocks() }
        assertEquals(h.id, Supa.userId)
    }

    @Before
    fun setUp() {
        assumeTrue("only with the throwaway server", url != null)
        ui {
            Demo.disable()
            CallManager.hangUp()
            wasReady = AppState.alwaysReady
            AppState.changeAlwaysReady(false)
            AppState.changeLanguage("en")
            AppState.changeAiConsent(true)
            AppState.changeSpeakTranslations(false)
            Supa.useServerForTests(url)
            CallManager.server = Signaling
            GroupCallManager.server = GroupSignaling
            CallManager.factory()
        }
    }

    @After
    fun tearDown() {
        if (url == null) return
        ui { CallManager.hangUp(); GroupCallManager.leave(); CallManager.stopWatchingIncoming(); GroupCallManager.stopWatchingIncoming() }
        stop.forEach { it() }
        Thread.sleep(2000)
        ui {
            Supa.useServerForTests(null)
            AppState.signedOut()
            AppState.sessionEnded = false
            GroupFlag.onForTests = false
            CallManager.errorMessage = null
            GroupCallManager.problem = null
            AppState.changeAlwaysReady(wasReady)
            AppState.changeSpeakTranslations(true)
            AppState.changeLanguage("en")
        }
        openApp()
        device.pressHome()
    }

    // ================================================================= Tests

    @Test
    fun accountsNumbersAndContacts() {
        val ana = join("Ana")
        val row = table("profiles", "id=eq.${ana.id}").single()
        assertEquals(listOf("Ana", "female", "female-1", "en", ana.number), listOf("name", "gender", "voice_id", "language", "phone").map { row.getString(it) })
        assertTrue("a second change within a year is refused", refused<ApiException>("changing it again") { Db.setNumber("(907) 200-0000") }.body.contains("NUMBER_CHANGE_LIMIT"))
        app { Db.updateName("Ana Ruiz"); Db.updateVoice("female-3") }

        val tag = "$run${(100..999).random()}"
        val decoy = join("Decoy", email = "benxlee.$tag@example.test")
        val ben = join("Ben", "male", "ben_lee.$tag@example.test")
        assertEquals("her number isn't offered to anyone", emptyList<String>(), app { Db.numbersAvailable(listOf(ana.number)) })
        refused<ApiException>("signing up twice") { Supa.signUp(ana.email, PASSWORD, JSONObject()) }
        refused<ApiException>("wrong password") { Supa.signIn(ana.email, "wrong") }

        be(ana)
        assertEquals("not the look-alike", ben.id, app { Db.userIdForQuery(ben.email.uppercase()) })
        assertEquals(decoy.id, app { Db.userIdForQuery(decoy.email) })
        assertEquals("typed without brackets", ben.id, app { Db.userIdForQuery("+1 " + ben.number.filter(Char::isDigit)) })
        refused<UserFacingException>("nobody") { Db.userIdForQuery("nobody.$tag@example.test") }

        app { Db.addContactByUserId(ben.id); Db.addContactByUserId(ben.id); Db.addContact("Cousin", ben.number, "") }
        assertEquals("the same code twice adds one", listOf("Ben", "Cousin"), app { Db.contacts() }.map { it.name })
        assertEquals("found from the address book", listOf(ben.id), app { Db.matchContacts(listOf(Db.phoneHash(ben.number)!!, Db.phoneHash("404 555 0100")!!)) }.map { it.userId })
        app { Db.deleteContact(Db.contacts().first { it.name == "Cousin" }.id) }

        val photo = jpeg(0xFF2E7D32.toInt())
        app { Db.setProfilePhoto(photo) }
        Thread.sleep(1_100)     // the name of the file is the time in seconds
        app { Db.setProfilePhoto(photo) }
        assertEquals("the old photo is gone", 1, files().count { it.startsWith("profile-photos/${ana.id}/") })

        be(ben)
        assertEquals("contacts are private", 0, app { Db.contacts() }.size)
        val seen = app { Db.profile(ana.id) }!!
        assertEquals("Ana Ruiz" to "female-3", seen.name to seen.voiceId)
        assertArrayEquals("he sees her photo", photo, raw("GET", app { Db.mediaUrl(seen.photoUrl) }!!, null).second)
        app { Db.block(ana.id) }
        assertEquals(1, table("blocks", "blocker_id=eq.${ben.id}").size)
        app { Db.report(ana.id, "Spam", "made up") }
        assertEquals("Spam", table("reports", "reporter_id=eq.${ben.id}").single().getString("reason"))
        be(ana)
        assertEquals("he blocked her: her address book doesn't find him", 0, app { Db.matchContacts(listOf(Db.phoneHash(ben.number)!!)) }.size)
        be(ben)
        app { Db.unblock(ana.id) }
        assertEquals(0, table("blocks", "blocker_id=eq.${ben.id}").size)
    }

    @Test
    fun chattingBothWays() {
        val ben = join("Ben", "male"); val stranger = join("Chi"); val ana = join("Ana")
        val chat = Db.chatId(ana.id, ben.id)
        val photo = jpeg(0xFFEF6C00.toInt()); val voice = ByteArray(4000) { it.toByte() }; val file = "hello".toByteArray()
        ui { AppState.changeLanguage("es") }
        val id = UUID.randomUUID().toString().uppercase()
        app {
            Db.sendMessage(ben.id, "Hola Ben", id = id)
            Db.sendMessage(ben.id, "Hola Ben", id = id)      // the answer got lost and it is sent again
            Db.sendImage(ben.id, photo)
            Db.sendVoice(ben.id, voice)
            Db.sendFile(ben.id, file, "notes & plans.txt", "text/plain")
            Db.sendMessage(ben.id, "40.7,-74.0", "location")
        }
        ui { AppState.changeLanguage("en") }
        assertEquals("sent twice, there once", 5, table("messages", "chat_id=eq.$chat").size)

        be(stranger)
        assertEquals("a stranger reads nothing", 0, app { Db.messages(chat) }.size)
        val photoRef = JSONArray(table("messages", "chat_id=eq.$chat&type=eq.image").single().getString("attachments")).getJSONObject(0).getString("url")
        assertNull("and opens nothing", app { Db.mediaUrl(photoRef) })
        refused<ApiException>("writing as Ana") {
            Supa.insert("messages", JSONObject().put("id", UUID.randomUUID().toString()).put("chat_id", chat).put("sender_id", ana.id).put("receiver_id", ben.id).put("content", "fake"))
        }

        be(ben)
        val list = app { Db.chats() }.single { it.id == chat }
        assertEquals("Ana" to 5, list.otherName to list.unread)
        val got = app { Db.messages(chat) }
        assertEquals(listOf("text", "image", "audio", "file", "location"), got.map { it.type })
        assertEquals("es", got[0].lang)
        fun bytes(i: Int) = raw("GET", app { Db.mediaUrl(got[i].attachments[0].url) }!!, null).second
        assertArrayEquals(photo, bytes(1)); assertArrayEquals(voice, bytes(2)); assertArrayEquals(file, bytes(3))

        // The notification is in his language too.
        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        val shade = context.getSystemService(android.app.NotificationManager::class.java)
        app { com.upappllc.lettalk.ready.MessageNotifier.notify(context, table("messages", "id=eq.$id").single()) }
        until("a translated notification") { shade.activeNotifications.any { it.id == ana.id.hashCode() && it.notification.extras.getCharSequence("android.text").toString() == "[en] Hola Ben" } }
        shade.cancel(ana.id.hashCode())

        // The real screens: her message arrives translated, is marked read, and he answers.
        openApp()
        see("Ana").click()
        until("translated on his screen") { device.hasObject(By.textContains("[en] Hola Ben")) || device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.UP, 0.7f).let { false } }
        shot("translated")
        until("marked read") { table("messages", "chat_id=eq.$chat&read_at=is.null").isEmpty() }
        device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000).text = "Hi Ana"
        device.wait(Until.findObject(By.desc("Send")), 5_000).click()
        until("his answer on the server") { table("messages", "chat_id=eq.$chat&sender_id=eq.${ben.id}").singleOrNull()?.getString("content") == "Hi Ana" }
        see("Hi Ana")
        shot("answered")
        device.pressHome()

        app { Db.hideChat(chat); Db.block(ana.id) }
        assertTrue("gone from his list", app { Db.chats() }.none { it.id == chat })
        be(ana)
        assertEquals("she keeps it", "Hi Ana", app { Db.chats() }.single { it.id == chat }.lastContent)
        assertTrue("and sees he read it", app { Db.messages(chat) }.filter { it.senderId == ana.id }.all { it.readAt != null })
        app { Db.sendMessage(ben.id, "Are you there?") }
        be(ben)
        assertTrue("blocked: he doesn't see what she writes", app { Db.messages(chat) }.none { it.content == "Are you there?" })
        app { Db.unblock(ana.id) }
        assertEquals("a new message brings the chat back", "Are you there?", app { Db.chats() }.single { it.id == chat }.lastContent)
    }

    @Test
    fun callingAndBeingCalled() {
        val ben = join("Ben", "male"); val ana = join("Ana")
        val his = Calls(ben); val he = CallPerson(ben.id, his).also { stop += it::stop }
        fun state(id: String) = table("calls", "id=eq.$id").single().getString("status")
        fun talking() {
            until("connected") { ui { CallManager.status } == CallStatus.Connected && he.connected }
            val before = he.audioPackets()
            until("sound arriving at Ben", 15) { he.audioPackets() > before + 20 }
        }
        fun idle() = until("the call is over") { ui { CallManager.status } == CallStatus.Idle }
        openApp()
        see("Chats")

        ui { CallManager.startCall(ben.id, "Ben", null, false) }
        val first = ui { CallManager.call }!!.id
        until("Ben's phone sees it") { app { his.incomingCalls() }.any { it.id == first } }
        he.answer(first)
        talking()
        shot("call")
        he.hangUp()
        idle()
        assertEquals("ended", state(first))

        val second = he.call(ana.id)
        until("it rings here") { ui { CallManager.status } == CallStatus.Incoming && ui { CallManager.call?.id } == second }
        assertEquals("Ben", ui { CallManager.call }!!.otherName)
        ui { CallManager.answer() }
        talking()
        hoursPass(second)
        Thread.sleep(4_000)      // both sides ask the server again a few times
        talking()
        ui { CallManager.hangUp() }
        until("ended on the server") { state(second) == "ended" }
        he.vanish(); idle()

        val third = he.call(ana.id)
        until("it rings again") { ui { CallManager.status } == CallStatus.Incoming }
        ui { CallManager.decline() }
        until("declined on the server") { state(third) == "rejected" }
        he.vanish(); idle()

        app { Db.saveSetting("privacy", "allowCalls", false); Db.saveSetting("privacy", "showOnlineStatus", false) }
        val refusedCall = he.call(ana.id)
        until("no calls wanted: turned away") { state(refusedCall) == "rejected" }
        assertEquals("without ringing", CallStatus.Idle, ui { CallManager.status })
        assertFalse("others see me as away", table("profiles", "id=eq.${ana.id}").single().getBoolean("is_online"))
        he.vanish()
        app { Db.saveSetting("privacy", "allowCalls", true) }

        app { Db.block(ben.id) }
        val fourth = he.call(ana.id)
        until("a blocked caller is turned away") { state(fourth) == "rejected" }
        assertEquals("without ringing", CallStatus.Idle, ui { CallManager.status })
        he.vanish()

        val history = app { Db.calls() }.associateBy { it.id }
        assertEquals(CallDirection.Outgoing to CallDirection.Incoming, history[first]!!.direction to history[second]!!.direction)
        assertEquals("the call I declined", CallDirection.Missed, history[third]!!.direction)
        assertTrue("how long we talked: ${history[first]!!.durationSec}", history[first]!!.durationSec in 1..60)
        app { Db.hideCall(first) }
        assertNull("deleted for me", app { Db.calls() }.firstOrNull { it.id == first })
        assertEquals("not for him", 5, JSONArray(String(raw("GET", "/rest/v1/calls?select=id", ben.token).second)).length())
    }

    @Test
    fun groupCalling() {
        val ben = join("Ben", "male"); val chi = join("Chi"); val dee = join("Dee"); val eve = join("Eve"); val ana = join("Ana")
        ui { GroupFlag.onForTests = true }
        val g = GroupCallManager
        fun person(h: Human) = GroupPerson(h.id, Groups(h)).also { stop += it::stop }
        val b = person(ben); val c = person(chi); val d = person(dee)
        fun talking(p: GroupPerson) {
            until("connected", 30) { ui { g.tiles[p.id] }?.let { it.connected && !it.reconnecting } == true && p.links[ana.id]?.connected == true }
            val before = p.links[ana.id]!!.audioPackets()
            until("sound arriving", 15) { p.links[ana.id]!!.audioPackets() > before + 20 }
        }
        fun state(call: String, h: Human) = table("group_call_participants", "call_id=eq.$call&user_id=eq.${h.id}").singleOrNull()?.getString("state")
        fun over(call: String) = !table("group_calls", "id=eq.$call").single().isNull("ended_at")

        app { GroupSignaling.registerDevice(context) }
        assertEquals("only people whose app can do it", setOf(ana.id), app { GroupSignaling.supported(listOf(ana.id, ben.id)) })
        openApp()
        see("Chats")

        // I start; people join one after the other; the fourth later; a fifth doesn't fit.
        ui { g.startNew(listOf(ben.id, chi.id), video = false) }
        until("my call to start") { ui { g.status } == GroupStatus.InCall }
        val call = ui { g.callId }!!
        b.join(call); talking(b)
        c.join(call); talking(c)
        hoursPass(call)
        Thread.sleep(4_000)
        talking(b); talking(c)      // and Dee comes in after it
        ui { g.addPerson(dee.id) }
        until("Dee is invited") { state(call, dee) == "invited" }
        d.join(call); talking(d)
        shot("group_of_four")
        ui { g.addPerson(eve.id) }
        until("a fifth is refused") { ui { g.message } != null }
        assertNull(state(call, eve))
        assertEquals("a stranger sees nothing of it", 0, JSONArray(String(raw("GET", "/rest/v1/group_call_participants?call_id=eq.$call", eve.token).second)).length())

        // Leaving makes room; Eve's phone is off, so she can be rung again after 45 seconds (needs 09b).
        d.leave()
        until("Dee left") { state(call, dee) == "left" && ui { g.tiles[dee.id] }?.connected != true }
        fun ring() = table("group_call_participants", "call_id=eq.$call&user_id=eq.${eve.id}").singleOrNull()?.getString("invited_at")
        ui { g.addPerson(eve.id) }
        until("Eve is rung") { ring() != null }
        val rung = ring()
        Thread.sleep(47_000)
        ui { g.addPerson(eve.id) }
        until("Eve is rung again") { ring() != rung }
        b.leave(); c.leave()
        until("over for me too", 70) { ui { g.status } == GroupStatus.Idle }
        until("over on the server") { over(call) }

        // Ben starts one: it rings here, I answer, I leave.
        val his = b.host(listOf(ana.id, chi.id))
        until("it rings here") { ui { g.status } == GroupStatus.Incoming && ui { g.callId } == his }
        ui { g.accept(video = false) }
        talking(b)
        ui { g.leave() }
        until("I left") { state(his, ana) == "left" }
        b.leave()
        until("idle") { ui { g.status } == GroupStatus.Idle }

        // Blocked: the server doesn't let either of us add the other.
        app { Db.block(chi.id) }
        ui { g.startNew(listOf(chi.id), video = false) }
        until("a call with only a blocked person doesn't start") { ui { g.status } == GroupStatus.Idle && ui { g.problem } != null }
        val hers = c.host(listOf(ana.id, ben.id))
        assertNull("she can't ring me", state(hers, ana))
        c.leave()
    }

    // ================================================================= With the real desktop app (LT-12)

    /** Asks one of the desktop windows (e2e/desktop.mjs, on the test computer) for one thing. Says what it saw, or fails with why not. */
    private fun desk(who: String?, what: String, vararg more: Pair<String, Any>, seconds: Int = 60): String {
        val o = JSONObject().put("what", what).put("who", who)
        more.forEach { (k, v) -> o.put(k, if (v is List<*>) JSONArray(v) else v) }
        val id = JSONObject(String(raw("POST", "/__test/desk", null, o.toString()).second)).getInt("id")
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            val j = JSONObject(String(raw("GET", "/__test/desk?id=$id", null).second))
            if (j.has("ok")) { if (!j.getBoolean("ok")) { shot("desktop_FAILED"); throw AssertionError("desktop $who $what $o: ${j.optString("note")}") }; return j.optString("note") }
            Thread.sleep(150)
        }
        throw AssertionError("the desktop app didn't answer in $seconds s: $who $what")
    }

    /**
     * One group call between this app and three windows of the real desktop app (branch web/desktop-ready), on the throwaway server.
     * Ben speaks Spanish; Cam's computer clock is two minutes fast, Dee's two minutes slow. Every step is tried even when an earlier one failed.
     * Runs only with `-e desktop true`. Not covered: a real phone, real voices, two different networks.
     */
    @Test
    fun groupCallWithDesktop() {
        assumeTrue("only with the desktop app", InstrumentationRegistry.getArguments().getString("desktop") == "true")
        val failed = mutableListOf<String>()
        fun step(what: String, run: () -> Unit) {
            val e = runCatching(run).exceptionOrNull()
            android.util.Log.w("LetTalkDump", "WITH DESKTOP: ${if (e == null) "PASS" else "FAIL"}  $what ${e?.message.orEmpty()}")
            if (e != null) failed += "$what: ${e.message}"
        }
        val g = GroupCallManager
        val ids = JSONObject(desk(null, "hello", seconds = 240)); val ben = ids.getString("ben"); val cam = ids.getString("cam"); val dee = ids.getString("dee")
        ui { GroupFlag.onForTests = true }
        // Somebody else used this phone before and the server never heard that she signed out: the phone is Ana's all the same.
        val before = join("Before")
        app { GroupSignaling.registerDevice(context) }
        val ana = join("Ana")
        app { GroupSignaling.registerDevice(context) }
        step("the next person on this phone can get group calls, the last one no longer here") {
            assertEquals(listOf(ana.id), table("group_call_devices", "user_id=in.(${ana.id},${before.id})").map { it.getString("user_id") })
        }
        desk("ben", "knows", "name" to "Ana", "user" to ana.id); desk("ben", "knows", "name" to "Cam Doe", "user" to cam); desk("cam", "knows", "name" to "Ana", "user" to ana.id)
        fun tile(id: String) = ui { g.tiles[id] }
        fun up(vararg who: String) = until("connected here", 30) { who.all { id -> tile(id)?.let { it.connected && !it.reconnecting } == true } }
        /** The desktop's pretend microphone beeps once a second; the app marks whoever it really hears. */
        fun hear(who: String) = until("hearing ${tile(who)?.name}", 20) { ui { g.activeSpeaker } == who }
        fun read(who: String, text: String) = until("$text under ${tile(who)?.name}, there is ${tile(who)?.subtitle}", 10) { tile(who)?.subtitle == text }
        openApp()
        see("Chats")

        step("the server says both desktop people can take group calls") { assertEquals(setOf(ben, cam), app { GroupSignaling.supported(listOf(ben, cam)) }) }
        step("I call two desktop people: both ring with my name, answer, and hear me") {
            ui { g.startNew(listOf(ben, cam), video = false) }
            until("my call to start") { ui { g.status } == GroupStatus.InCall }
            desk("ben", "rings", "from" to "Ana"); desk("cam", "rings", "from" to "Ana")
            desk("ben", "answer"); desk("cam", "answer")
            desk("ben", "talks", "to" to listOf("Ana", "Cam Doe")); desk("cam", "talks", "to" to listOf("Ana", "Ben Solano"))
            up(ben, cam)
            assertEquals("Ben Solano" to "Cam Doe", tile(ben)!!.name to tile(cam)!!.name)
        }
        step("I hear each of them, and nothing from someone who muted") {
            desk("cam", "microphone"); hear(ben)
            Thread.sleep(1_500)
            repeat(30) { assertEquals("Cam is muted", ben, ui { g.activeSpeaker }); Thread.sleep(150) }
            desk("cam", "microphone"); desk("ben", "microphone"); hear(cam)
            desk("ben", "microphone")
        }
        step("The crossed-out microphone: I see who muted, they see that I did, and it goes away again") {
            desk("ben", "muted", "name" to "Ana", "on" to false)
            assertFalse("nobody is muted yet", tile(ben)!!.muted || tile(cam)!!.muted)
            desk("cam", "microphone"); until("Cam shown as muted", 8) { tile(cam)?.muted == true }
            assertFalse("only Cam", tile(ben)!!.muted)
            shot("desktop_1_cam_muted")
            desk("cam", "microphone"); until("Cam not muted any more", 8) { tile(cam)?.muted == false }
            ui { g.toggleMute() }
            desk("ben", "muted", "name" to "Ana", "on" to true); desk("cam", "muted", "name" to "Ana", "on" to true); desk("ben", "muted", "name" to "Cam Doe", "on" to false)
            desk("ben", "picture", "name" to "1_ben_sees_ana_muted")
            ui { g.toggleMute() }
            desk("ben", "muted", "name" to "Ana", "on" to false); desk("cam", "muted", "name" to "Ana", "on" to false)
        }
        step("Ben's camera: his picture arrives here, and is taken away when he switches it off") {
            val frames = java.util.concurrent.atomic.AtomicInteger()
            desk("ben", "camera")
            until("his camera is on") { tile(ben)?.videoOn == true && ui { g.remoteVideo(ben) } != null }
            val sink = org.webrtc.VideoSink { if (it.rotatedWidth > 0) frames.incrementAndGet() }
            ui { g.addRemoteSink(ben, sink) }
            until("moving pictures", 15) { frames.get() > 10 }
            shot("desktop_1_ben_camera"); desk("cam", "picture", "name" to "1_cam_sees")
            ui { g.removeRemoteSink(ben, sink) }
            desk("ben", "camera")
            until("his camera is off") { tile(ben)?.videoOn == false }
        }
        step("Translation both ways, each in their own language") {
            desk("ben", "say", "text" to "Buenos días"); read(ben, "[en] Buenos días")
            // Cam's microphone is ignored while Ben's translation plays out loud there, so she may have to say it again.
            for (n in 1..5) { desk("cam", "say", "text" to "Morning from Cam"); if (runCatching { until("her words", 3) { tile(cam)?.subtitle == "Morning from Cam" } }.isSuccess) break }
            read(cam, "Morning from Cam")
            ui { com.upappllc.lettalk.group.GroupTranslation.heardForTests("Good to see you") }
            desk("ben", "reads", "from" to "Ana", "text" to "[es] Good to see you")
            assertFalse("Cam speaks English too", "[" in desk("cam", "reads", "from" to "Ana", "text" to "Good to see you"))
            shot("desktop_2_words")
        }
        step("Ben's window is closed: he is gone here; I add him again and we talk") {
            desk("ben", "restart")
            until("Ben's tile is gone", 15) { tile(ben) == null }
            desk("cam", "talks", "to" to listOf("Ana"))
            ui { g.addPerson(ben) }
            desk("ben", "rings", "from" to "Ana"); desk("ben", "answer"); up(ben)
            desk("ben", "talks", "to" to listOf("Ana", "Cam Doe"))
        }
        step("What he says after coming back still shows") { desk("ben", "say", "text" to "Otra vez"); read(ben, "[en] Otra vez") }
        step("I leave and Cam adds me again: it rings here, and my words still reach them") {
            ui { g.leave() }
            until("I'm out") { ui { g.status } == GroupStatus.Idle }
            desk("cam", "alone", "without" to "Ana")
            desk("ben", "microphone")      // he mutes while I'm away: I have to see it when I come back
            desk("cam", "add", "name" to "Ana")
            until("it rings here") { ui { g.status } == GroupStatus.Incoming }
            ui { g.accept(video = false) }
            up(ben, cam)
            until("Ben still shown as muted", 8) { tile(ben)?.muted == true }
            assertFalse("Cam isn't", tile(cam)!!.muted)
            desk("ben", "microphone"); until("Ben not muted any more", 8) { tile(ben)?.muted == false }
            desk("cam", "talks", "to" to listOf("Ana", "Ben Solano"))
            ui { com.upappllc.lettalk.group.GroupTranslation.heardForTests("I am back") }
            desk("ben", "reads", "from" to "Ana", "text" to "[es] I am back")
        }
        step("Cam's computer gets the list of people late: my new connection comes up and stays") {
            ui { g.leave() }
            until("I'm out") { ui { g.status } == GroupStatus.Idle }
            desk("cam", "alone", "without" to "Ana")
            desk("cam", "add", "name" to "Ana")
            until("it rings here") { ui { g.status } == GroupStatus.Incoming }
            raw("GET", "/__test/old-list?user=$cam&seconds=4", null); Thread.sleep(1_700)
            ui { g.accept(video = false) }
            Thread.sleep(6_000)      // past the 4 seconds: from here on it has to hold
            up(ben, cam); desk("cam", "talks", "to" to listOf("Ana", "Ben Solano"))
        }
        // The server says "saved" and the message never arrives. Whoever offered starts the connection anew after 10 seconds; the other side has to follow.
        fun lose(type: String, from: String, to: String) { raw("GET", "/__test/lose?type=$type&from=$from&to=$to", null) }
        fun allWereLost(n: Int) = JSONObject(String(raw("GET", "/__test/lose", null).second)).let { assertEquals("messages that really got lost", "$n lost, 0 waiting", "${it.getInt("lost")} lost, ${it.getInt("waiting")} waiting") }
        step("My offer to Ben and Cam's answer to me get lost: I start both connections anew") {
            ui { g.leave() }
            until("I'm out") { ui { g.status } == GroupStatus.Idle }
            desk("cam", "alone", "without" to "Ana"); desk("ben", "alone", "without" to "Ana")
            lose("offer", ana.id, ben); lose("answer", cam, ana.id)
            desk("cam", "add", "name" to "Ana")
            until("it rings here") { ui { g.status } == GroupStatus.Incoming }
            ui { g.accept(video = false) }
            up(ben, cam); allWereLost(2)
            desk("ben", "talks", "to" to listOf("Ana", "Cam Doe")); desk("cam", "talks", "to" to listOf("Ana", "Ben Solano"))
        }
        step("Ben's offer to me gets lost: his computer starts anew and I follow") {
            desk("ben", "leave"); until("Ben is gone") { tile(ben) == null }
            lose("offer", ben, ana.id)
            ui { g.addPerson(ben) }
            desk("ben", "rings", "from" to "Ana"); desk("ben", "answer")
            up(ben); allWereLost(3)
            desk("ben", "talks", "to" to listOf("Ana", "Cam Doe"))
        }
        step("My answer to Ben gets lost: his computer starts anew and I let go of the half connection") {
            desk("ben", "leave"); until("Ben is gone") { tile(ben) == null }
            lose("answer", ana.id, ben)
            ui { g.addPerson(ben) }
            desk("ben", "rings", "from" to "Ana"); desk("ben", "answer")
            up(ben); allWereLost(4)
            desk("ben", "talks", "to" to listOf("Ana", "Cam Doe")); desk("cam", "talks", "to" to listOf("Ana", "Ben Solano"))
        }
        step("Two hours into the call the server removes the old connection data: everybody still talks") {
            hoursPass(ui { g.callId }!!)
            Thread.sleep(5_000)
            up(ben, cam)
            desk("ben", "talks", "to" to listOf("Ana", "Cam Doe")); desk("cam", "talks", "to" to listOf("Ana", "Ben Solano"))
        }
        step("Dee joins as the fourth, from a computer whose clock is two minutes slow") {
            ui { g.addPerson(dee) }
            desk("dee", "rings", "from" to "Ana"); desk("dee", "answer")
            up(ben, cam, dee)
            desk("dee", "talks", "to" to listOf("Ana", "Ben Solano", "Cam Doe"))
            shot("desktop_3_four_people"); desk("dee", "picture", "name" to "3_dee_sees")
        }
        step("Someone who comes late sees who is already muted") {
            desk("dee", "leave"); until("Dee is gone") { tile(dee) == null }
            ui { g.toggleMute() }; desk("cam", "microphone")
            until("Cam shown as muted", 8) { tile(cam)?.muted == true }
            ui { g.addPerson(dee) }
            desk("dee", "rings", "from" to "Ana"); desk("dee", "answer"); up(ben, cam, dee)
            desk("dee", "muted", "name" to "Ana", "on" to true); desk("dee", "muted", "name" to "Cam Doe", "on" to true); desk("dee", "muted", "name" to "Ben Solano", "on" to false)
            assertFalse("Dee isn't muted", tile(dee)!!.muted)
            shot("desktop_3_two_muted"); desk("dee", "picture", "name" to "3_dee_sees_two_muted")
            ui { g.toggleMute() }; desk("cam", "microphone")
            desk("dee", "muted", "name" to "Ana", "on" to false); desk("dee", "muted", "name" to "Cam Doe", "on" to false)
            desk("dee", "talks", "to" to listOf("Ana", "Ben Solano", "Cam Doe"))
        }
        step("Everyone else leaves: the call ends here too, and on the server") {
            val id = ui { g.callId }!!
            desk("dee", "leave"); desk("ben", "leave"); desk("cam", "leave")
            until("over here", 20) { ui { g.status } == GroupStatus.Idle }
            until("over on the server") { !table("group_calls", "id=eq.$id").single().isNull("ended_at") }
        }
        ui { if (g.status != GroupStatus.Idle) g.leave() }
        step("Ben calls us from the desktop, with video: it rings here, I answer by voice and see and hear him") {
            desk("ben", "over"); desk("cam", "over")
            desk("ben", "call", "names" to listOf("Ana", "Cam Doe"), "video" to true)
            until("it rings here") { ui { g.status } == GroupStatus.Incoming }
            assertEquals("Ben Solano", ui { g.hostName })
            shot("desktop_4_rings")
            ui { g.accept(video = false) }
            desk("cam", "rings", "from" to "Ben Solano"); desk("cam", "answer")
            up(ben, cam); desk("ben", "talks", "to" to listOf("Ana", "Cam Doe"))
            until("his camera") { tile(ben)?.videoOn == true }
            desk("cam", "leave")
            until("Cam's tile is gone") { tile(cam) == null }
            desk("ben", "talks", "to" to listOf("Ana"))
            ui { g.leave() }
            desk("ben", "over")
        }
        step("No desktop window had an error") { desk(null, "errors") }
        runCatching { desk(null, "bye") }
        assertEquals("steps that failed", "", failed.joinToString("\n"))
    }

    @Test
    fun deletingMyAccount() {
        val ben = join("Ben", "male"); val ana = join("Ana")
        val chat = Db.chatId(ana.id, ben.id)
        app {
            Db.sendImage(ben.id, jpeg(0xFF1565C0.toInt()))
            Db.sendVoice(ben.id, ByteArray(500))
            Db.setProfilePhoto(jpeg(0xFF1565C0.toInt()))
            Db.addContactByUserId(ben.id)
        }
        be(ben)
        app { Db.sendMessage(ana.id, "Bye"); Db.addContactByUserId(ana.id) }
        be(ana)
        assertEquals("photo, voice message, profile photo", 3, files().count { chat in it || "/${ana.id}/" in it })
        val old = Supa.session!!
        app { Db.deleteAccount() }
        assertNull("signed out", Supa.session)
        assertEquals("nothing of hers is left", listOf(0, 0, 0, 0, 0), listOf(
            table("profiles", "id=eq.${ana.id}").size, table("messages", "chat_id=eq.$chat").size, table("chats", "id=eq.$chat").size,
            table("contacts", "or=(owner_id.eq.${ana.id},contact_user_id.eq.${ana.id})").size, files().count { chat in it || "/${ana.id}/" in it }))
        refused<ApiException>("signing in again") { Supa.signIn(ana.email, PASSWORD) }
        // Another phone that was still signed in: it must end at Sign In, not make a new empty account.
        Supa.useSessionForTests(old.copy(expiresAt = 0))
        refused<Exception>("using the old sign-in") { Db.loadProfile() }
        assertNull(Supa.session)
        assertEquals(0, table("profiles", "id=eq.${ana.id}").size)
        be(ben)
        assertNotNull(app { Db.profile(ben.id) })
        assertFalse(app { Db.chats() }.any { it.id == chat })
    }

    private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()

    // ================================================================= The other people's phones: their own small client, their own sign-in

    private fun ice() = PeerConnection.RTCConfiguration(emptyList()).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
    }

    private open inner class Client(val h: Human) {
        fun get(path: String): List<JSONObject> { val (code, b) = raw("GET", "/rest/v1/$path", h.token); check(code == 200) { "$code ${String(b)}" }; return JSONArray(String(b)).objects() }
        fun write(method: String, path: String, o: JSONObject): String { val (code, b) = raw(method, "/rest/v1/$path", h.token, o.toString()); check(code in 200..299) { "$code ${String(b)}" }; return String(b).trim().trim('"') }
        fun text(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.optString(k)
        fun time(s: String?): Instant? = s?.let { java.time.OffsetDateTime.parse(it).toInstant() }
        fun line(o: JSONObject): Int? = if (o.isNull("sdp_mline_index")) null else o.getInt("sdp_mline_index")
        fun enc(i: Instant): String = URLEncoder.encode(i.toString(), "UTF-8")
        fun newId() = UUID.randomUUID().toString().uppercase()
    }

    private inner class Calls(h: Human) : Client(h), CallServer {
        override val myId = h.id
        override fun newCallId() = newId()
        override suspend fun createCall(callId: String, calleeId: String, isVideo: Boolean) {
            write("POST", "calls", JSONObject().put("id", callId).put("caller_id", h.id).put("callee_id", calleeId).put("is_video", isVideo)
                .put("status", "initiated").put("created_at", Instant.now().toString()).put("participants", JSONArray(listOf(h.id, calleeId))))
        }
        override suspend fun wakeCallee(callId: String, calleeId: String, isVideo: Boolean, callerName: String) {}
        private fun set(callId: String, status: String, stamp: String) { write("PATCH", "calls?id=eq.$callId", JSONObject().put("status", status).put(stamp, Instant.now().toString())) }
        override suspend fun answer(callId: String, isVideo: Boolean) = set(callId, "answered", "answered_at")
        override suspend fun end(callId: String) = set(callId, "ended", "ended_at")
        override suspend fun reject(callId: String) = set(callId, "rejected", "rejected_at")
        override suspend fun markMissed(callId: String) = set(callId, "missed", "ended_at")
        private fun signal(callId: String, type: String) = JSONObject().put("id", newId()).put("call_id", callId).put("type", type).put("sender_id", h.id).put("timestamp", Instant.now().toString())
        override suspend fun sendSdp(callId: String, type: String, sdp: String) { write("POST", "call_signals", signal(callId, type).put("sdp", sdp)) }
        override suspend fun sendCandidate(callId: String, candidate: String, sdpMLineIndex: Int, sdpMid: String?) {
            write("POST", "call_signals", signal(callId, "iceCandidate").put("candidate", candidate).put("sdp_mline_index", sdpMLineIndex).put("sdp_mid", sdpMid ?: ""))
        }
        override suspend fun call(callId: String) = get("calls?id=eq.$callId").firstOrNull()?.let(CallRow::from)
        override suspend fun incomingCalls() = get("calls?callee_id=eq.${h.id}&status=eq.initiated").map(CallRow::from)
        override suspend fun signals(callId: String) = get("call_signals?call_id=eq.$callId&order=timestamp.asc").map(SignalRow::from)
        override suspend fun isBlocked(callerId: String) = false
        override suspend fun profile(userId: String): Profile? = null
        override suspend fun iceConfiguration() = ice()
    }

    private inner class Groups(h: Human) : Client(h), GroupServer {
        override val myId = h.id
        override suspend fun create(invitees: List<String>, kind: String, fromCallId: String?) = write("POST", "rpc/create_group_call", JSONObject().put("p_invitees", JSONArray(invitees)).put("p_kind", kind))
        override suspend fun invite(callId: String, userId: String) { write("POST", "rpc/invite_to_group_call", JSONObject().put("p_call_id", callId).put("p_user_id", userId)) }
        override suspend fun setState(callId: String, state: String) = write("POST", "rpc/set_group_call_state", JSONObject().put("p_call_id", callId).put("p_state", state))
        override suspend fun supported(userIds: List<String>) = userIds.toSet()
        override suspend fun incoming(): List<GroupInvite> = emptyList()
        override suspend fun roster(callId: String): Pair<List<GroupParticipant>, Boolean> =
            get("group_call_participants?call_id=eq.$callId").map(GroupParticipant::from) to !get("group_calls?id=eq.$callId").single().isNull("ended_at")
        override suspend fun signals(callId: String, since: Instant) = get("group_call_signals?call_id=eq.$callId&to_id=eq.${h.id}&created_at=gte.${enc(since)}&order=created_at.asc")
            .map { GroupSignal(it.getString("id"), it.getString("from_id"), it.getString("type"), text(it, "sdp"), text(it, "candidate"), line(it), text(it, "sdp_mid"), time(text(it, "created_at"))) }
        override suspend fun send(callId: String, to: String, type: String, sdp: String?, candidate: String?, mLine: Int?, mid: String?) {
            write("POST", "group_call_signals", JSONObject().put("id", newId()).put("call_id", callId).put("from_id", h.id).put("to_id", to).put("type", type)
                .apply { if (sdp != null) put("sdp", sdp); if (candidate != null) put("candidate", candidate).put("sdp_mline_index", mLine ?: 0).put("sdp_mid", mid ?: "") })
        }
        override suspend fun profiles(ids: List<String>): Map<String, Profile> = emptyMap()
        override suspend fun isBlocked(userId: String) = false
        override suspend fun iceConfiguration() = ice()
    }

    private companion object { const val PASSWORD = "made-up-1" }
}
