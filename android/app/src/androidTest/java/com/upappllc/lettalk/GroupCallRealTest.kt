package com.upappllc.lettalk

import android.Manifest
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
import com.upappllc.lettalk.call.Signaling
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.group.GroupInvite
import com.upappllc.lettalk.group.GroupParticipant
import com.upappllc.lettalk.group.GroupServer
import com.upappllc.lettalk.group.GroupSignal
import com.upappllc.lettalk.group.GroupSignaling
import com.upappllc.lettalk.group.GroupStatus
import com.upappllc.lettalk.group.GroupTile
import com.upappllc.lettalk.group.GroupTranslation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import org.webrtc.PeerConnection
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The app's REAL group-call code (GroupCallManager) with real WebRTC connections, on one phone: the app is
 * one person, and up to three made-up people (their own small implementation of docs/GROUP_CALLS_SPEC.md)
 * connect to it. The server is in memory and follows the rules of NOT_APPLIED_09_group_calls.sql.
 * Not covered here: the real Supabase server, two real phones, real voices.
 */
@RunWith(AndroidJUnit4::class)
class GroupCallRealTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val world = World()
    private val people = CopyOnWriteArrayList<GroupPerson>()

    private val me = "00000000-0000-4000-8000-0000000000aa"
    // One smaller and two bigger ids than mine, so both sides of the "who keeps their offer" rule run.
    private val ana = "00000000-0000-4000-8000-000000000001"
    private val ben = "00000000-0000-4000-8000-0000000000b0"
    private val chi = "00000000-0000-4000-8000-0000000000c0"
    private val dee = "00000000-0000-4000-8000-0000000000d0"

    // ================================================================= In-memory server

    private class Member(val id: String, var state: String, val by: String, var invitedAt: Instant, var joinedAt: Instant?)
    private class GroupCall(val id: String, val host: String, val kind: String) {
        var ended = false
        val members = linkedMapOf<String, Member>()
        val signals = mutableListOf<Triple<String, String, GroupSignal>>()   // from, to, signal
    }

    private inner class World {
        val calls = linkedMapOf<String, GroupCall>()
        val blocks = mutableSetOf<Pair<String, String>>()
        val offline: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val failSends = AtomicInteger(0)
        val slowCreateMs = AtomicLong(0)
        /** The list of people takes this long to arrive at my phone. */
        val slowListMs = AtomicLong(0)
        /** The server's clock compared to the phone's. */
        @Volatile var clockOffsetSeconds = 0L
        private var tick = 0L

        @Synchronized fun now(): Instant = Instant.now().plusSeconds(clockOffsetSeconds).plusNanos(++tick * 1000)
        @Synchronized fun state(call: String, user: String) = calls[call]?.members?.get(user)?.state
        private fun blocked(a: String, b: String) = a to b in blocks || b to a in blocks
        private fun ringing(m: Member) = m.state in setOf("invited", "ringing") && m.invitedAt.isAfter(now().minusSeconds(45))

        @Synchronized fun create(by: String, invitees: List<String>, kind: String): String {
            if (invitees.isEmpty()) error("GROUP_NO_INVITEES")
            if (invitees.size > 3) error("GROUP_FULL:4")
            val c = GroupCall(UUID.randomUUID().toString().uppercase(), by, kind)
            c.members[by] = Member(by, "joined", by, now(), now())
            invitees.filter { it != by && !blocked(it, by) }.forEach { c.members[it] = Member(it, "invited", by, now(), null) }
            if (c.members.size == 1) error("GROUP_NO_INVITEES")
            calls[c.id] = c
            return c.id
        }

        @Synchronized fun invite(by: String, call: String, user: String, checkBlocks: Boolean = true) {
            val c = calls.getValue(call)
            if (c.members[by]?.state != "joined") error("not in this call")
            if (c.ended) error("GROUP_ENDED")
            if (checkBlocks && blocked(by, user)) error("GROUP_BLOCKED")
            if (c.members.values.count { it.id != user && it.state in setOf("invited", "ringing", "joined") } >= 4) error("GROUP_FULL:4")
            val m = c.members[user]
            if (m == null) c.members[user] = Member(user, "invited", by, now(), null)
            else if (m.state in setOf("declined", "left", "missed")) { m.state = "invited"; m.invitedAt = now() }
        }

        @Synchronized fun set(user: String, call: String, state: String): String {
            val c = calls.getValue(call)
            val m = c.members[user] ?: error("not invited")
            if (state == "joined" && c.ended) error("GROUP_ENDED")
            m.state = state
            if (state == "joined") m.joinedAt = now()
            val joined = c.members.values.count { it.state == "joined" }
            val anyRinging = c.members.values.any { ringing(it) }
            if ((joined == 0 && !anyRinging) || (joined <= 1 && !anyRinging && state in setOf("left", "declined", "missed"))) c.ended = true
            return if (c.ended) "ended" else "active"
        }

        @Synchronized fun send(from: String, to: String, call: String, make: (Instant) -> GroupSignal) {
            val c = calls.getValue(call)
            if (c.members[from]?.state != "joined" || to !in c.members) error("row-level security")
            c.signals += Triple(from, to, make(now()))
        }

        @Synchronized fun incoming(user: String) = calls.values.filter { !it.ended }.mapNotNull { c ->
            c.members[user]?.takeIf { it.state == "invited" && ringing(it) }?.let { GroupInvite(c.id, c.host, it.by, c.kind, it.invitedAt) }
        }
        @Synchronized fun roster(call: String) = calls.getValue(call).let { c ->
            c.members.values.map { GroupParticipant(it.id, it.state, it.by, "en", it.invitedAt, it.joinedAt) } to c.ended
        }
        @Synchronized fun signals(user: String, call: String, since: Instant) =
            calls.getValue(call).signals.filter { it.second == user && !it.third.createdAt!!.isBefore(since) }.map { it.third }

        fun client(user: String): GroupServer = object : GroupServer {
            private fun net() { if (user in offline) throw IOException("no internet") }
            override val myId = user
            override suspend fun create(invitees: List<String>, kind: String, fromCallId: String?): String {
                net(); return this@World.create(user, invitees, kind).also { delay(slowCreateMs.get()) }
            }
            override suspend fun invite(callId: String, userId: String) { net(); this@World.invite(user, callId, userId) }
            override suspend fun setState(callId: String, state: String): String { net(); return this@World.set(user, callId, state) }
            override suspend fun supported(userIds: List<String>) = userIds.toSet()
            override suspend fun incoming(): List<GroupInvite> { net(); return this@World.incoming(user) }
            override suspend fun roster(callId: String): Pair<List<GroupParticipant>, Boolean> {
                net(); return this@World.roster(callId).also { if (user == me) delay(slowListMs.get()) }
            }
            override suspend fun signals(callId: String, since: Instant): List<GroupSignal> { net(); return this@World.signals(user, callId, since) }
            override suspend fun send(callId: String, to: String, type: String, sdp: String?, candidate: String?, mLine: Int?, mid: String?) {
                net()
                if (failSends.getAndUpdate { maxOf(0, it - 1) } > 0) throw IOException("request dropped")
                this@World.send(user, to, callId) { at -> GroupSignal(UUID.randomUUID().toString(), user, type, sdp, candidate, mLine, mid, at) }
            }
            override suspend fun profiles(ids: List<String>) = ids.mapNotNull { id -> names[id]?.let { id to Profile(id, "", it, "") } }.toMap()
            override suspend fun isBlocked(userId: String) = (user to userId) in blocks
            override suspend fun iceConfiguration() = rtcConfig()
        }
    }

    private val names = mapOf(me to "Demo User", ana to "Ana Ruiz", ben to "Ben Cole", chi to "Chi Tran", dee to "Dee Park")

    private fun rtcConfig() = PeerConnection.RTCConfiguration(emptyList()).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
    }

    private fun Person(id: String) = GroupPerson(id, world.client(id)).also { people += it }

    // ================================================================= Helpers

    private fun <T> ui(block: () -> T): T {
        val r = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { r.set(runCatching(block)) }
        return r.get().getOrThrow()
    }

    private val app get() = GroupCallManager
    private fun tile(id: String): GroupTile? = ui { app.tiles[id] }
    private fun isUp(id: String) = tile(id)?.let { it.connected && !it.reconnecting } == true
    private fun status() = ui { app.status }

    private fun until(what: String, seconds: Int = 25, check: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(150) }
        shot("FAILED")
        fail("Not within $seconds s: $what. status=${status()} message=${ui { app.message }} problem=${ui { app.problem }} tiles=${ui { app.tiles.values.toList() }}")
    }

    /** Both ends say connected, and sound packets from the app keep arriving at the other person. */
    private fun assertTalking(p: GroupPerson, seconds: Int = 25) {
        until("${names[p.id]} connected", seconds) { isUp(p.id) && p.links[me]?.connected == true }
        val before = p.links[me]!!.audioPackets()
        until("sound arriving at ${names[p.id]}", 15) { p.links[me]!!.audioPackets() > before + 20 }
    }

    private fun shot(name: String) {
        Thread.sleep(700)
        val dir = File(context.filesDir, "screenshots").apply { mkdirs() }
        device.takeScreenshot(File(dir, "r_$name.png"))
    }

    private fun shell(cmd: String) = device.executeShellCommand(cmd)

    @Before
    fun setUp() {
        ui {
            Demo.disable()
            AppState.changeLanguage("en")
            AppState.changeSpeakTranslations(false)
            AppState.profile = Profile(me, "", names[me]!!, "")
            GroupFlag.onForTests = true
            app.server = world.client(me)
            CallManager.factory()
        }
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.waitForIdle()
        Thread.sleep(1500)
        until("the last call to be over", 10) { status() == GroupStatus.Idle }
        forgetMissedCalls()
    }

    @After
    fun tearDown() {
        world.offline.clear()
        ui { app.leave(); app.stopWatchingIncoming() }
        people.forEach { it.stop() }
        Thread.sleep(2000)
        forgetMissedCalls()
        ui {
            app.server = GroupSignaling
            app.problem = null
            GroupFlag.onForTests = false
            AppState.changeSpeakTranslations(true)
            AppState.profile = null
        }
    }

    // ================================================================= Tests

    /** I start a call; people join one after the other, up to 4; mute and "audio only" reach late joiners; people leave; it ends. */
    @Test
    fun peopleJoinLateMuteAndLeave() {
        val a = Person(ana); val b = Person(ben); val c = Person(chi)
        ui { app.startNew(listOf(ana, ben), video = true) }
        until("my call to start") { status() == GroupStatus.InCall }
        val id = ui { app.callId }!!
        a.join(id)
        assertTalking(a)
        assertFalse("Ben hasn't answered yet", isUp(ben))
        assertEquals("microphone on, camera on", true to true, ui { app.sendingTo(ana) })

        ui { app.toggleMute(); app.toggleAudioOnly() }
        assertEquals("muted, audio only", false to false, ui { app.sendingTo(ana) })
        until("Ana sees I'm muted") { a.links[me]!!.last("mute")?.optString("on") == "1" }

        b.join(id)                                             // late
        assertTalking(b)
        assertTrue("Ana stayed connected", isUp(ana))
        until("Ana and Ben connected to each other") { a.links[ben]?.connected == true && b.links[ana]?.connected == true }
        assertEquals("a late joiner gets no sound or camera I switched off", false to false, ui { app.sendingTo(ben) })
        until("Ben sees I'm muted, camera off") { b.links[me]!!.last("mute")?.optString("on") == "1" && b.links[me]!!.last("video")?.optString("on") == "0" }
        ui { app.toggleMute(); app.toggleAudioOnly() }
        assertEquals("unmuted again", true to true, ui { app.sendingTo(ben) })
        until("Ben sees I'm not muted") { b.links[me]!!.last("mute")?.optString("on") == "0" }

        ui { app.addPerson(chi) }
        until("Chi is being called") { tile(chi) != null }
        c.join(id)
        assertTalking(c)
        // What I say goes to everyone once, also when the recognizer changes an earlier word or starts a new text.
        fun heardBy(p: GroupPerson) = p.links[me]!!.packets.filter { it.optString("type") == "subtitle" }.map { it.optString("original") }
        ui { GroupTranslation.heardForTests("good to see you") }
        until("my words reach everyone") { listOf(a, b, c).all { heardBy(it) == listOf("good to see you") } }
        ui { GroupTranslation.heardForTests("Good to see you, all of you") }
        until("only the new words") { listOf(a, b, c).all { heardBy(it).drop(1) == listOf("all of you") } }
        ui { GroupTranslation.sessionEndedForTests(); GroupTranslation.sessionEndedForTests() }
        Thread.sleep(1_000)
        assertEquals("nothing twice", 2, heardBy(a).size)
        a.links[me]!!.say(JSONObject().put("type", "subtitle").put("source", "en").put("original", "Good to see everyone").put("seq", 1))
        b.links[me]!!.say(JSONObject().put("type", "mute").put("on", "1"))
        until("Ana's words under her tile") { tile(ana)?.subtitle == "Good to see everyone" }
        until("Ben's muted icon") { tile(ben)?.muted == true }
        shot("01_four_people_connected")

        ui { app.addPerson(dee) }
        until("a fifth person is refused") { ui { app.message } == "A group call can have up to 4 people." }

        b.leave()
        until("Ben's tile gone", 5) { tile(ben) == null }
        Thread.sleep(3500)
        assertNull("Ben must not come back", tile(ben))
        assertTrue(isUp(ana) && isUp(chi))
        a.leave(); c.leave()
        until("the call ends when everyone left", 10) { status() == GroupStatus.Idle }
        assertNull(ui { app.callId })
        until("the server knows I left") { world.state(id, me) == "left" }
    }

    /** Translation in a group call: nothing I say or hear goes to a speech or translation service before I agree, not even after unmuting. */
    @Test
    fun translatesOnlyAfterIAgree() {
        val setting = "voice_recognition_service"
        val was = shell("settings get secure $setting").trim()
        val answers = PretendServer()
        // In English PretendEars hears "Good", then "Good morning", every time it is started.
        shell("settings put secure $setting com.upappllc.lettalk.test/com.upappllc.lettalk.PretendEars")
        try {
            answers.people += PretendServer.Person(me, "me@example.com", "x")
            answers.translations["Hola a todos"] = "Hello everyone"
            ui {
                com.upappllc.lettalk.data.Supa.useServerForTests(PretendServer.URL, okhttp3.OkHttpClient.Builder().addInterceptor(answers).build())
                com.upappllc.lettalk.data.Supa.useSessionForTests(com.upappllc.lettalk.data.Session("t1", "r1", System.currentTimeMillis() / 1000 + 3600, me, "me@example.com"))
                AppState.changeAiConsent(false)
            }
            val a = Person(ana)
            ui { app.startNew(listOf(ana), video = false) }
            until("my call to start") { status() == GroupStatus.InCall }
            a.join(ui { app.callId }!!)
            assertTalking(a)
            fun heardByAna() = a.links[me]!!.packets.filter { it.optString("type") == "subtitle" }.map { it.optString("original") }
            fun asked() = answers.log.count { "functions/v1/translate" in it }

            ui { app.toggleMute() }; Thread.sleep(500); ui { app.toggleMute() }
            a.links[me]!!.say(JSONObject().put("type", "subtitle").put("source", "es").put("original", "Hola a todos").put("seq", 1))
            until("her own words") { tile(ana)?.subtitle == "Hola a todos" }
            Thread.sleep(4_000)
            assertEquals("nothing I said was turned into text", emptyList<String>(), heardByAna())
            assertEquals("nothing went to the translation service", 0, asked())
            assertNotNull("it asks", device.wait(Until.findObject(By.text("Before we translate")), 5_000))
            shot("20_group_asks_before_translating")

            device.findObject(By.text("I Agree")).click()
            until("what I say reaches her") { heardByAna().take(2).joinToString(" ") == "Good morning" }
            a.links[me]!!.say(JSONObject().put("type", "subtitle").put("source", "es").put("original", "Hola a todos").put("seq", 2))
            until("her words in my language") { tile(ana)?.subtitle == "Hello everyone" }
            assertNull("the question is gone", device.findObject(By.text("Before we translate")))
        } finally {
            ui {
                app.leave()
                com.upappllc.lettalk.data.Supa.useServerForTests(null)
                AppState.changeAiConsent(false)
            }
            shell(if (was.isEmpty() || was == "null") "settings delete secure $setting" else "settings put secure $setting $was")
        }
    }

    /** It rings, I answer and connect to both; I leave; they call me back into the same call. The phone's clock is 10 minutes off. */
    @Test
    fun ringsAnswerLeaveAndComeBack() {
        world.clockOffsetSeconds = -600
        val a = Person(ana); val b = Person(ben)
        val id = a.host(listOf(me, ben))
        b.join(id)
        ui { app.startWatchingIncoming() }
        until("ringing") { status() == GroupStatus.Incoming }
        assertEquals("Ana Ruiz", ui { app.hostName })
        until("the server knows it rings") { world.state(id, me) == "ringing" }
        shot("02_ringing")
        ui { app.accept(false); app.accept(false) }
        assertTalking(a); assertTalking(b)
        shot("03_answered")

        ui { app.leave() }
        until("back out of the call", 5) { status() == GroupStatus.Idle }
        until("the server knows I left") { world.state(id, me) == "left" }
        until("they closed my connection") { a.links[me] == null && b.links[me] == null }
        Thread.sleep(2000)
        assertEquals("must not ring again by itself", GroupStatus.Idle, status())

        a.invite(me)
        until("ringing again for the same call") { status() == GroupStatus.Incoming }
        ui { app.accept(false) }
        assertTalking(a); assertTalking(b)
    }

    /**
     * Ben came in after me, so his offer to me is still on the server when I leave and come back. It must not run a second time, also when
     * the list of people (with my new time) arrives later than the messages. Seen for real with the desktop app in run 52767888837.
     */
    @Test
    fun comingBackDoesNotRepeatOldMessages() {
        val a = Person(ana); val b = Person(ben)
        val id = a.host(listOf(me, ben))
        ui { app.startWatchingIncoming() }
        until("ringing") { status() == GroupStatus.Incoming }
        ui { app.accept(false) }
        assertTalking(a)
        b.join(id)
        assertTalking(b)
        fun fromMe(to: String) = synchronized(world) { world.calls.getValue(id).signals.filter { it.first == me && it.second == to }.map { it.third.type } }
        assertTrue("the first time he offered and I answered", "answer" in fromMe(ben) && "offer" !in fromMe(ben))

        ui { app.leave() }
        until("the server knows I left") { world.state(id, me) == "left" }
        until("they closed my connection") { a.links[me] == null && b.links[me] == null }
        val before = fromMe(ben).size
        world.slowListMs.set(900)
        a.invite(me)
        until("ringing again") { status() == GroupStatus.Incoming }
        Thread.sleep(1500)      // the list with my first time is here by now
        ui { app.accept(false) }
        assertTalking(a, 9); assertTalking(b, 9)      // sooner than a stuck connection would be started anew (about 15 s)
        val now = fromMe(ben).drop(before).filter { it != "iceCandidate" }
        assertEquals("I'm the newest: one offer from me, no answer to his old one", listOf("offer"), now)
        world.slowListMs.set(0)
    }

    /** Declining, being called again, and the caller giving up while it rings. */
    @Test
    fun declineAndCallerGivesUp() {
        val a = Person(ana); val b = Person(ben)
        val id = a.host(listOf(me, ben))
        b.join(id)
        ui { app.startWatchingIncoming() }
        until("ringing") { status() == GroupStatus.Incoming }
        ui { app.decline() }
        until("declined") { status() == GroupStatus.Idle && world.state(id, me) == "declined" }
        a.invite(me)
        until("ringing again") { status() == GroupStatus.Incoming }
        a.leave(); b.leave()
        until("stops ringing when nobody is there any more", 8) { status() == GroupStatus.Idle }
        until("counted as missed") { world.state(id, me) == "missed" }
    }

    private fun notification(id: Int) = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.any { it.id == id }

    /** Let Talk is in the background: Decline and Answer on the notification, the call goes on after leaving the app, and a missed one is noted. */
    @Test
    fun groupCallInTheBackground() {
        val a = Person(ana); val b = Person(ben)
        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        val id = a.host(listOf(me, ben))
        b.join(id)
        ui { app.startWatchingIncoming() }
        until("ringing with a notification") { status() == GroupStatus.Incoming && notification(4202) }
        tapOnTheNotification("decline") { shot("09_$it") }
        until("declined") { world.state(id, me) == "declined" && status() == GroupStatus.Idle }
        until("the notification is gone", 5) { !notification(4202) }
        assertFalse("the app stayed closed", com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground)
        assertEquals("declined is not missed", emptyList<Any>(), missedCalls())
        device.pressHome()

        a.invite(me)
        until("ringing again with a notification") { status() == GroupStatus.Incoming && notification(4202) }
        tapOnTheNotification("answer") { shot("09_$it") }
        assertTalking(a); assertTalking(b)
        until("the ringing notification is gone", 5) { !notification(4202) }

        device.pressHome()
        until("the 'in a call' notification", 5) { notification(4201) }
        Thread.sleep(8000)
        assertTalking(a); assertTalking(b)
        ui { app.leave() }
        until("over") { status() == GroupStatus.Idle && world.state(id, me) == "left" }
        until("no notification left", 5) { !notification(4201) && !notification(4202) }

        a.invite(me)
        until("ringing once more") { status() == GroupStatus.Incoming && notification(4202) }
        a.leave(); b.leave()
        until("stops ringing") { status() == GroupStatus.Idle && !notification(4202) }
        until("a missed call from Ana", 5) { missedCalls() == listOf("Ana Ruiz" to "Missed Call · Audio") }
    }

    /** Locked with a PIN, screen off: a group call lights up the screen and can be answered; after it only the lock screen is left. */
    @Test
    fun groupCallOnALockedPhone() = onALockedPhone({ what, check -> until(what, check = check) }) { keys ->
        val front = com.upappllc.lettalk.call.IncomingCallNotifier
        val a = Person(ana)
        val id = a.host(listOf(me))
        ui { app.startWatchingIncoming() }
        until("the group call on the locked screen") { status() == GroupStatus.Incoming && device.isScreenOn && front.appInForeground }
        assertTrue("still locked", keys.isDeviceLocked)
        Thread.sleep(3_000)                                      // the lock screen's clock should have faded by now
        shot("10_ringing_locked")
        val answer = device.wait(Until.findObject(By.desc("Voice Call")), 8_000) ?: device.findObject(By.text("Voice Call"))
        assertNotNull("Voice Call", answer)
        answer.click()
        assertTalking(a)
        assertTrue("answered without unlocking", keys.isDeviceLocked)
        shot("11_in_call_locked")
        device.sleep()
        until("screen off") { !device.isScreenOn }
        a.leave()
        ui { app.leave() }
        until("over") { status() == GroupStatus.Idle && world.state(id, me) == "left" }
        Thread.sleep(1_000)
        wakeUpAndLetTalkStaysHidden()
    }

    @Test
    fun blockedPeopleCannotBeAddedOrRing() {
        world.blocks += me to ana
        val a = Person(ana); val b = Person(ben)
        ui { app.startNew(listOf(ana), video = false) }
        until("a call with only a blocked person doesn't start") { status() == GroupStatus.Idle && ui { app.problem } != null }
        ui { app.problem = null; app.startNew(listOf(ben), video = false) }
        until("in call") { status() == GroupStatus.InCall }
        val id = ui { app.callId }!!
        b.join(id)
        assertTalking(b)
        ui { app.addPerson(ana) }
        until("refused") { ui { app.message } == "That person can't be added." }
        assertNull(tile(ana))
        b.leave()
        until("over", 10) { status() == GroupStatus.Idle }

        // Even if the server let a blocked person's invite through, the phone doesn't ring.
        val other = a.host(listOf(ben))
        world.invite(ana, other, me, checkBlocks = false)
        ui { app.startWatchingIncoming() }
        until("declined for me") { world.state(other, me) == "declined" }
        assertEquals(GroupStatus.Idle, status())
    }

    /** Dropped requests, an app that dies and comes back, and someone who never comes back. */
    @Test
    fun droppedRequestsCrashAndGhost() {
        val a = Person(ana); val b = Person(ben)
        val id = a.host(listOf(me, ben))
        ui { app.startWatchingIncoming() }
        until("ringing") { status() == GroupStatus.Incoming }
        world.failSends.set(2)                                 // my first two sends get lost
        ui { app.accept(false) }
        assertTalking(a)
        b.join(id)
        assertTalking(b)

        b.vanish()
        until("Ben shows as reconnecting", 20) { tile(ben)?.reconnecting == true }
        shot("04_reconnecting")
        assertTrue("Ana isn't affected", isUp(ana))
        b.join(id)                                             // his app opens again
        assertTalking(b, 30)

        a.vanish(); b.vanish()                                 // nobody says goodbye, nobody comes back
        until("the call ends instead of hanging forever", 90) { status() == GroupStatus.Idle }
    }

    /** The phone really loses its internet (airplane mode) during a call, then gets it back. */
    @Test
    fun internetGoesAwayAndComesBack() {
        val a = Person(ana); val b = Person(ben)
        val id = a.host(listOf(me, ben))
        ui { app.startWatchingIncoming() }
        until("ringing") { status() == GroupStatus.Incoming }
        ui { app.accept(false) }
        assertTalking(a)                                       // I called Ana: I repair that one
        b.join(id)
        assertTalking(b)
        try {
            world.offline += listOf(me, ana, ben)
            Internet.off({ shell(it) }) { tile(ana)?.reconnecting == true }
            until("shows it is reconnecting", 30) { tile(ana)?.reconnecting == true }
            shot("05_no_internet")
            Thread.sleep(8000)
            assertEquals("the call is kept", GroupStatus.InCall, status())
        } finally {
            Internet.on { shell(it) }
            Thread.sleep(6000)
            world.offline.clear()
        }
        assertTalking(a, 60)
        assertEquals(GroupStatus.InCall, status())
        shot("06_internet_back")
    }

    /** Hanging up while the call is still being created must not leave me in a call I can't see. */
    @Test
    fun hangUpWhileStarting() {
        world.slowCreateMs.set(2500)
        ui { app.startNew(listOf(ben), video = false) }
        Thread.sleep(500)
        assertEquals(GroupStatus.Joining, status())
        ui { app.leave() }
        until("closed", 4) { status() == GroupStatus.Idle }
        val id = world.calls.keys.single()
        until("the server knows I left") { world.state(id, me) == "left" }
        Thread.sleep(1000)
        assertEquals(GroupStatus.Idle, status())
    }

    /** No internet when starting: a clear message, not a stuck screen. */
    @Test
    fun noInternetWhenStarting() {
        world.offline += me
        ui { app.startNew(listOf(ben), video = false) }
        until("a clear message") { status() == GroupStatus.Idle && ui { app.problem } == "Couldn't start the group call. Please try again." }
        shot("07_could_not_start")
    }

    // ================================================================= "Add person": a 1-on-1 call becomes a group call

    private val calls = CallWorld(names)

    private fun oneToOneWithAna(): Pair<CallPerson, String> {
        ui { CallManager.server = calls.client(me); CallManager.startCall(ana, "Ana Ruiz", null, false) }
        val id = ui { CallManager.call }!!.id
        until("the 1-on-1 call on the server") { calls.status(id) == "initiated" }
        val p = CallPerson(ana, calls)
        p.answer(id)
        until("talking 1-on-1") { ui { CallManager.status } == CallStatus.Connected && p.connected }
        return p to id
    }

    private fun assertMoved(a: GroupPerson, oneToOne: String) {
        assertTalking(a)
        until("the 1-on-1 call is over") { calls.status(oneToOne) == "ended" && ui { CallManager.status } == CallStatus.Idle }
        assertEquals(GroupStatus.InCall, status())
        assertNull(ui { CallManager.errorMessage })
        val service = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.any { it.id == 4201 }
        assertTrue("the microphone service keeps running for the group call", service)
        Thread.sleep(3000)
        assertTalking(a)
    }

    /** I'm in a group call: Ben's group call and Chi's 1-on-1 call don't disturb it, and neither is forgotten. */
    @Test
    fun othersCallDuringAGroupCall() {
        val a = Person(ana); val b = Person(ben); val d = Person(dee)
        val c = CallPerson(chi, calls)
        ui { CallManager.server = calls.client(me); app.startNew(listOf(ana), video = false) }
        try {
            until("my call to start") { status() == GroupStatus.InCall }
            val mine = ui { app.callId }!!
            a.join(mine)
            assertTalking(a)
            ui { app.startWatchingIncoming(); CallManager.startWatchingIncoming() }

            // Ben gives up.
            val first = b.host(listOf(me, dee))
            Thread.sleep(9_000)
            assertEquals("my call goes on", mine to GroupStatus.InCall, ui { app.callId } to status())
            assertEquals("he is not turned away", "invited", world.state(first, me))
            assertEquals("not missed while he still waits", emptyList<Any>(), missedCalls())
            b.leave()
            until("a missed call from Ben") { missedCalls() == listOf("Ben Cole" to "Missed Call · Audio") }
            until("the server knows") { world.state(first, me) == "missed" }
            forgetMissedCalls()

            // Chi calls only me, and gives up.
            c.call(me)
            Thread.sleep(6_000)
            assertEquals("not missed while it still rings", emptyList<Any>(), missedCalls())
            c.hangUp()
            until("a missed call from Chi") { missedCalls() == listOf("Chi Tran" to "Missed Call · Audio") }
            assertTalking(a)
            assertEquals(mine, ui { app.callId })
            forgetMissedCalls()

            // Ben and Dee stay in their call: my invitation runs out. Then they invite me again, I hang up, and it rings.
            val second = b.host(listOf(me, dee))
            d.join(second)
            until("the invitation ran out", 70) { missedCalls() == listOf("Ben Cole" to "Missed Call · Audio") }
            until("the server knows, or nobody could invite me again") { world.state(second, me) == "missed" }
            shot("12_missed_during_a_call")
            forgetMissedCalls()
            assertTalking(a)
            b.invite(me)
            assertEquals("invited", world.state(second, me))
            Thread.sleep(5_000)
            assertEquals("still in my call", mine to GroupStatus.InCall, ui { app.callId } to status())
            ui { app.leave() }
            until("now Ben's call rings") { status() == GroupStatus.Incoming && ui { app.callId } == second }
            ui { app.accept(false) }
            assertTalking(b)
            Thread.sleep(5_000)
            assertEquals("I got through, so nothing was missed", emptyList<Any>(), missedCalls())
        } finally {
            c.stop()
            ui { CallManager.stopWatchingIncoming(); CallManager.hangUp() }
            Thread.sleep(1500)
            ui { CallManager.server = Signaling }
        }
    }

    /** I'm in a 1-on-1 call: a group call I'm invited to becomes a missed call, unless I blocked the person. */
    @Test
    fun aGroupCallsWhileITalkToOnePerson() {
        val b = Person(ben); val d = Person(dee)
        val (old, id) = oneToOneWithAna()
        try {
            ui { app.startWatchingIncoming() }
            world.blocks += me to dee
            val bad = d.host(listOf(chi))
            world.invite(dee, bad, me, checkBlocks = false)
            Thread.sleep(6_000)
            d.leave()
            until("over for the blocked person too") { world.state(bad, me) == "missed" }
            Thread.sleep(1_000)
            assertEquals("a blocked person leaves nothing", emptyList<Any>(), missedCalls())

            val other = b.host(listOf(me, chi))
            Thread.sleep(6_000)
            assertEquals("invited", world.state(other, me))
            assertEquals("no group call on the screen", GroupStatus.Idle, status())
            b.leave()
            until("a missed call from Ben") { missedCalls() == listOf("Ben Cole" to "Missed Call · Audio") }
            assertTrue("still talking to Ana", ui { CallManager.status } == CallStatus.Connected && old.connected)
            assertEquals("answered", calls.status(id))
        } finally { old.stop(); ui { CallManager.hangUp() }; Thread.sleep(1500); ui { CallManager.server = Signaling } }
    }

    /** I add Ben during a call with Ana: we both move, Ben is rung, the old call ends. */
    @Test
    fun iAddAPersonToACall() {
        val a = Person(ana); val b = Person(ben)
        val (old, id) = oneToOneWithAna()
        try {
            ui { app.upgradeFromOneToOne(ben, "Ben Cole") }
            until("Ana is told where to go") { old.last("group") != null }
            val group = old.last("group")!!.getString("call_id")
            a.join(group)
            assertMoved(a, id)
            b.join(group)
            assertTalking(b)
            shot("08_added_a_person")
        } finally { old.stop(); ui { CallManager.hangUp() }; Thread.sleep(1500); ui { CallManager.server = Signaling } }
    }

    /** Ana adds Ben: my phone moves by itself, without ringing. */
    @Test
    fun sheAddsAPersonToOurCall() {
        val a = Person(ana)
        val (old, id) = oneToOneWithAna()
        try {
            ui { app.startWatchingIncoming() }
            val group = a.host(listOf(me, ben))
            Thread.sleep(5_000)                                // the invitation is seen before she says where to go
            old.say(JSONObject().put("type", "group").put("call_id", group))
            assertTalking(a)
            old.hangUp()                                       // her phone ends the old call once we're connected
            assertMoved(a, id)
            Thread.sleep(3_000)
            assertEquals("the call I moved into is not a missed call", emptyList<Any>(), missedCalls())
            assertEquals("joined", world.state(group, me))
        } finally { old.stop(); ui { CallManager.hangUp() }; Thread.sleep(1500); ui { CallManager.server = Signaling } }
    }
}
