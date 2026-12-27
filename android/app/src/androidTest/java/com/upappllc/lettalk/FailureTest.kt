package com.upappllc.lettalk

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import android.os.Build
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Outbox
import com.upappllc.lettalk.data.Session
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.ui.tour.Tour
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A pretend Supabase inside the app's own HTTP client: nothing ever leaves the phone (the address doesn't exist either).
 * It answers the way the real one does for sign-in, profiles, chats and messages, and can fail on purpose.
 * It does NOT check the real server's rules (RLS): that is the whole-journey test's job.
 */
internal class PretendServer : Interceptor {
    companion object { const val URL = "https://pretend.lettalk.invalid" }
    class Person(val id: String, val email: String, val password: String, val meta: JSONObject = JSONObject())

    val people = CopyOnWriteArrayList<Person>()
    val tables = mutableMapOf<String, MutableList<JSONObject>>()
    val log = CopyOnWriteArrayList<String>()

    @Volatile var offline = false
    /** Requests whose "METHOD path" starts with this never arrive. */
    @Volatile var lost: String? = null
    /** These arrive, but the phone never hears the answer. */
    @Volatile var answerLost: String? = null
    /** Status for the next refresh requests instead of a new token. */
    @Volatile var refuseRefresh: Int? = null
    /** Tokens handed out before now are "too old" (401). */
    @Volatile var goodToken = 1
    @Volatile var refuseMessages = false
    val numberTaken = AtomicInteger(0)
    private var tokens = 0

    fun rows(t: String) = synchronized(this) { tables.getOrPut(t) { mutableListOf() }.toList() }
    fun add(t: String, o: JSONObject) = synchronized(this) { tables.getOrPut(t) { mutableListOf() } += o }

    private fun session(p: Person) = JSONObject().put("access_token", "t${++tokens}").put("refresh_token", "r$tokens").put("expires_in", 3600)
        .put("user", JSONObject().put("id", p.id).put("email", p.email).put("user_metadata", p.meta))

    private class No(val status: Int, val body: String) : Exception()

    override fun intercept(chain: Interceptor.Chain): Response {
        val q = chain.request()
        val path = q.url.encodedPath
        val name = "${q.method} $path"
        if (offline || lost?.let { name.startsWith(it) } == true) throw IOException("no internet")
        val sent = Buffer().also { q.body?.writeTo(it) }.readUtf8()
        val (status, text) = try { 200 to synchronized(this) { answer(q.method, path, q.url.queryParameterNames.associateWith { q.url.queryParameter(it) ?: "" }, sent, q.header("Authorization") ?: "") } }
        catch (e: No) { e.status to e.body }
        log += "$name $status"
        if (answerLost?.let { name.startsWith(it) } == true) throw IOException("connection lost")
        return Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(status).message("-")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }

    private fun answer(method: String, path: String, query: Map<String, String>, sent: String, auth: String): String {
        if (path.startsWith("/auth/v1/")) return auth(path, query, sent)
        val n = auth.removePrefix("Bearer t").toIntOrNull() ?: 0
        if (n < goodToken) throw No(401, """{"code":"PGRST301","message":"JWT expired"}""")
        if (path.startsWith("/rest/v1/rpc/numbers_available")) return JSONObject(sent).getJSONArray("candidates").toString()
        if (path.startsWith("/rest/v1/rpc/")) return ""
        if (path == "/functions/v1/translate") return JSONObject().put("translatedText", JSONObject(sent).getString("text")).toString()
        if (path.startsWith("/functions/")) return "{}"
        if (!path.startsWith("/rest/v1/")) throw No(404, "{}")
        val t = path.removePrefix("/rest/v1/")
        val list = tables.getOrPut(t) { mutableListOf() }
        fun match(o: JSONObject) = query.all { (k, v) ->
            when {
                k == "select" || k == "order" || k == "limit" || k == "on_conflict" -> true
                v.startsWith("eq.") -> o.optString(k) == v.drop(3)
                v.startsWith("in.(") -> v.drop(4).dropLast(1).split(",").any { it.trim('"') == o.optString(k) }
                v.startsWith("cs.{") -> o.optJSONArray(k)?.toString().orEmpty().contains(v.drop(4).dropLast(1))
                v == "is.null" -> o.isNull(k)
                else -> true
            }
        }
        return when (method) {
            "GET" -> {
                val hits = list.filter(::match)
                JSONArray(if (query["order"] == "timestamp.desc") hits.reversed() else hits).toString()
            }
            "POST" -> {
                val o = JSONObject(sent)
                if (t == "messages" && refuseMessages) throw No(403, """{"code":"42501","message":"new row violates row-level security policy"}""")
                val old = list.firstOrNull { it.optString("id") == o.optString("id") && o.has("id") }
                if (old != null && !query.containsKey("on_conflict")) throw No(409, """{"code":"23505","message":"duplicate key value violates unique constraint"}""")
                if (old != null) o.keys().forEach { old.put(it, o.get(it)) } else list += o
                ""
            }
            "PATCH" -> {
                val o = JSONObject(sent)
                if (t == "profiles" && o.has("phone") && numberTaken.getAndUpdate { maxOf(0, it - 1) } > 0)
                    throw No(409, """{"code":"23505","message":"duplicate key value violates unique constraint \"profiles_number_unique\""}""")
                list.filter(::match).forEach { row -> o.keys().forEach { row.put(it, o.get(it)) } }
                ""
            }
            else -> { list.removeAll(::match); "" }
        }
    }

    private fun auth(path: String, query: Map<String, String>, sent: String): String {
        val o = if (sent.isBlank()) JSONObject() else JSONObject(sent)
        return when {
            path.endsWith("/signup") -> {
                if (people.any { it.email == o.getString("email") }) throw No(422, """{"code":422,"error_code":"user_already_exists","msg":"User already registered"}""")
                val p = Person("00000000-0000-4000-8000-0000000001%02d".format(people.size), o.getString("email"), o.getString("password"), o.getJSONObject("data"))
                people += p
                session(p).toString()
            }
            query["grant_type"] == "password" -> {
                val p = people.firstOrNull { it.email == o.getString("email") && it.password == o.getString("password") }
                    ?: throw No(400, """{"code":400,"error_code":"invalid_credentials","msg":"Invalid login credentials"}""")
                session(p).toString()
            }
            query["grant_type"] == "refresh_token" -> {
                refuseRefresh?.let { throw No(it, """{"code":$it,"error_code":"refresh_token_not_found","msg":"Invalid Refresh Token"}""") }
                session(people.first()).toString()
            }
            else -> "{}"
        }
    }
}

/** What people see and what is kept when something goes wrong, with the app's real screens and real requests. */
@RunWith(AndroidJUnit4::class)
class FailureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val server = PretendServer()
    private val me = "00000000-0000-4000-8000-0000000000aa"
    private val ana = "00000000-0000-4000-8000-0000000000bb"
    private var wasReady = true

    @Before
    fun setUp() {
        instrumentation.runOnMainSync {
            Demo.disable()
            CallManager.hangUp()
            wasReady = AppState.alwaysReady
            AppState.changeAlwaysReady(false)
            AppState.changeLanguage("en")
            AppState.changeAiConsent(true)
            Outbox.clear()
            Supa.useServerForTests(PretendServer.URL, OkHttpClient.Builder().addInterceptor(server).build())
        }
        server.people += PretendServer.Person(me, "me@example.com", "right-password")
        server.add("profiles", JSONObject().put("id", me).put("email", "me@example.com").put("name", "Demo User").put("phone", "(404) 555-0100"))
        server.add("profiles", JSONObject().put("id", ana).put("email", "ana@example.com").put("name", "Ana Ruiz").put("phone", "(404) 555-0111"))
        server.add("chats", JSONObject().put("id", Db.chatId(me, ana)).put("participants", JSONArray(listOf(me, ana)))
            .put("last_message", JSONObject().put("content", "See you at noon").put("sender_id", ana).put("type", "text")))
        server.add("messages", JSONObject().put("id", "M1").put("chat_id", Db.chatId(me, ana)).put("sender_id", ana).put("receiver_id", me)
            .put("content", "See you at noon").put("type", "text").put("timestamp", "2026-12-27T10:00:00Z").put("metadata", """{"lang":"en"}"""))
        listOf(me, "00000000-0000-4000-8000-000000000101").forEach { Tour.finish(context, it) }
        device.pressHome()
    }

    @After
    fun tearDown() {
        server.offline = false
        instrumentation.runOnMainSync {
            CallManager.stopWatchingIncoming()
            GroupCallManager.stopWatchingIncoming()
            CallManager.errorMessage = null
            Outbox.clear()
            Supa.useServerForTests(null)
            AppState.signedOut()
            AppState.sessionEnded = false
            AppState.changeAlwaysReady(wasReady)
            AppState.changeAiConsent(false)
        }
        // The next test opens its own screens; this one must not stay on top of them.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.wait(Until.hasObject(By.text("Sign In")), 10_000)
        device.pressHome()
    }

    private fun shot(name: String) {
        Thread.sleep(700)
        device.takeScreenshot(File(File(context.filesDir, "screenshots").apply { mkdirs() }, "f_$name.png"))
    }

    private fun find(s: BySelector, what: String, timeout: Long = 20_000): UiObject2 =
        device.wait(Until.findObject(s), timeout / 2) ?: run {
            if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            device.wait(Until.findObject(s), timeout / 2)
        } ?: run { shot("FAILED"); fail("not on screen: $what. Server: ${server.log.takeLast(12)}"); throw IllegalStateException() }

    private fun see(t: String) = find(By.textContains(t), t)
    private fun gone(t: String) {
        if (device.wait(Until.gone(By.textContains(t)), 15_000) != true) { shot("FAILED"); fail("still on screen: $t") }
    }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(100) }
        shot("FAILED"); fail("never happened: $what. Server: ${server.log.takeLast(12)}")
    }

    private fun open() = context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    private fun fields(n: Int): List<UiObject2> {
        until("$n text fields") { device.findObjects(By.clazz("android.widget.EditText")).size >= n }
        return device.findObjects(By.clazz("android.widget.EditText"))
    }

    private fun signedIn(expiresInSec: Long = 3600) =
        Supa.useSessionForTests(Session("t1", "r1", System.currentTimeMillis() / 1000 + expiresInSec, me, "me@example.com"))

    private fun sentMessages() = server.rows("messages").filter { it.optString("sender_id") == me }.map { it.getString("content") }

    private fun type(text: String) {
        fields(1).last().text = text
        find(By.desc("Send"), "Send").click()
    }

    /** Back closes the keyboard first when it is open. */
    private fun backToChats() {
        repeat(3) { if (!device.wait(Until.hasObject(By.text("Search conversations")), if (it == 0) 200 else 3_000)) device.pressBack() }
        see("Search conversations")
    }

    private fun scrollFor(s: BySelector, what: String): UiObject2 {
        repeat(15) {
            device.wait(Until.findObject(s), 1_000)?.let { return it }
            device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.6f)
        }
        return find(s, what, 2_000)
    }

    @Test
    fun wrongPasswordThenNoInternetThenIn() {
        open()
        find(By.text("Sign In"), "Sign In")
        fields(2).let { it[0].text = "me@example.com"; it[1].text = "wrong-password" }
        find(By.text("Sign In"), "Sign In").click()
        see("Wrong email or password.")
        shot("wrong_password")
        assertNull(Supa.session)

        server.offline = true
        fields(2)[1].text = "right-password"
        find(By.text("Sign In"), "Sign In").click()
        see("Please check your connection")
        gone("Wrong email")

        server.offline = false
        find(By.text("Sign In"), "Sign In").click()
        see("Ana Ruiz")
    }

    /** The internet goes right after the account was made. Trying again used to say "already exists". */
    @Test
    fun signUpGoesOnAfterLosingTheInternet() {
        open()
        find(By.text("Sign In"), "Sign In")
        scrollFor(By.textContains("Don't have an account"), "Sign Up").click()   // below the fold on a small phone
        see("Create your account")
        shot("sign_up")
        fields(1)[0].text = "New Person"
        find(By.text("Female"), "Female").click()
        repeat(2) { device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 1f) }
        fields(3).takeLast(3).let { it[0].text = "new@example.com"; it[1].text = "secret-1"; it[2].text = "secret-1" }
        server.lost = "POST /rest/v1/profiles"
        fun create() {
            repeat(3) { if (!device.hasObject(By.text("Create Account"))) device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 1f) }
            find(By.text("Create Account"), "Create Account").click()
        }
        create()
        see("Please check your connection")
        server.lost = null
        create()
        see("Get Your Let Talk Number")
        assertEquals("one account", 2, server.people.size)
        val id = server.people.last().id
        assertEquals("New Person", server.rows("profiles").first { it.getString("id") == id }.getString("name"))

        // The number is taken by someone else at the last moment, then a new one works.
        find(By.text("Alaska"), "Alaska").click()
        scrollFor(By.text("907"), "907").click()
        fun pickAndHold() {
            val n = java.util.regex.Pattern.compile("\\(907\\) \\d{3}-\\d{4}")
            scrollFor(By.text(n), "a free number").click()
            val hold = find(By.text("Hold to Lock In"), "Hold to Lock In").visibleCenter
            shot("number_picked")
            device.swipe(hold.x, hold.y, hold.x, hold.y, 500)
        }
        server.numberTaken.set(1)
        pickAndHold()
        until("the first number was refused") { server.numberTaken.get() == 0 && server.log.any { it.startsWith("PATCH /rest/v1/profiles 409") } }
        Thread.sleep(1_500)   // new numbers are being looked up
        pickAndHold()
        find(By.text("Chats"), "the app")
        assertTrue(server.rows("profiles").first { it.getString("id") == id }.getString("phone").startsWith("(907) "))
    }

    /** Opening the app without internet used to show a spinner forever. */
    @Test
    fun openedWithoutInternet() {
        signedIn()
        server.offline = true
        open()
        see("Connection Error")
        shot("chats_offline")
        find(By.text("Calls"), "Calls").click(); see("Connection Error")
        find(By.text("Contacts"), "Contacts").click(); see("Connection Error")
        assertNotNull("still signed in", Supa.session)
        server.offline = false
        find(By.text("Chats"), "Chats").click()
        see("Ana Ruiz")
        // And lost again afterwards: the list stays, with a line saying so.
        server.offline = true
        see("Please check your connection")
        see("Ana Ruiz")
        shot("chats_lost_internet")
        server.offline = false
        gone("Please check your connection")
    }

    /** A message written without internet stays, also when the chat is closed, and arrives exactly once. */
    @Test
    fun messageIsNeverLostOrDoubled() {
        signedIn()
        open()
        see("Ana Ruiz").click()
        see("See you at noon")

        server.lost = "POST /rest/v1/messages"
        type("I am running late")
        see("Retry")
        see("Your message wasn't sent")
        shot("message_not_sent")
        backToChats()
        see("Ana Ruiz").click()
        see("I am running late")
        assertEquals(emptyList<String>(), sentMessages())

        // As if Android had closed the app: read back from the phone's storage.
        Thread.sleep(500)
        instrumentation.runOnMainSync { Outbox.init(context) }
        see("I am running late")

        // This time it arrives but the answer is lost, so the phone thinks it failed and tries again.
        server.lost = null
        server.answerLost = "POST /rest/v1/messages"
        find(By.textContains("Retry"), "Retry").click()
        until("the message arrived") { sentMessages().size == 1 }
        // The app sees its own message on the server and finishes the job by itself.
        server.answerLost = null
        until("nothing is waiting any more") { Outbox.items.isEmpty() }
        gone("Retry")
        see("I am running late")
        assertEquals("exactly once", listOf("I am running late"), sentMessages())
        assertTrue(Outbox.items.isEmpty())
        assertEquals("the chat list shows it", "I am running late",
            server.rows("chats")[0].getJSONObject("last_message").getString("content"))

        // The other person doesn't accept messages from me: not "check your connection".
        server.refuseMessages = true
        type("Are you there?")
        see("can't be delivered")
        server.refuseMessages = false
    }

    /** Leaving the chat right after pressing Send must not stop it half way. */
    @Test
    fun leavingRightAfterSending() {
        signedIn()
        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        type("On my way")
        device.pressBack()
        until("sent, with the other person's notification") { sentMessages() == listOf("On my way") && server.log.any { it.startsWith("POST /functions/v1/send-message-push") } }
    }

    /** The server ends the sign-in (password changed elsewhere): the app says so instead of staying empty. */
    @Test
    fun endedSignInGoesToSignIn() {
        signedIn()
        open()
        see("Ana Ruiz")
        // Too busy, or broken: that is no reason to sign anyone out.
        server.goodToken = 1000
        listOf(429, 503).forEach { status ->
            server.refuseRefresh = status
            val before = server.log.size
            until("asked for a new token, got $status") { server.log.drop(before).any { it.endsWith("token $status") } }
            Thread.sleep(500)
            assertNotNull("still signed in after $status", Supa.session)
        }
        server.refuseRefresh = 400
        see("You were signed out")
        find(By.text("Sign In"), "Sign In")
        shot("signed_out_by_server")
        assertNull(Supa.session)
    }

    /** A token the server finds too old (this phone's clock is behind) is swapped quietly, once, for all requests. */
    @Test
    fun oldTokenIsSwappedQuietly() {
        signedIn()
        server.goodToken = 2
        runBlocking { Supa.signIn("me@example.com", "right-password") }   // hands out t1, so the next one is t2
        signedIn()
        assertEquals(1, runBlocking { Db.chats() }.size)
        assertEquals("one swap", 1, server.log.count { it.contains("/auth/v1/token") } - 1)
        assertEquals("t2", Supa.session?.accessToken)
    }

    /** Signing out leaves nothing of mine for the next person on this phone. */
    @Test
    fun signOutForgetsMessages() {
        signedIn()
        instrumentation.runOnMainSync { server.offline = true; Outbox.send(me, ana, "secret") { } }
        until("kept as unsent") { Outbox.items.any { it.failed } }
        server.offline = false
        val done = java.util.concurrent.CountDownLatch(1)
        Outbox.scope.launch { Db.signOut(); done.countDown() }
        assertTrue(done.await(15, java.util.concurrent.TimeUnit.SECONDS))
        assertNull(Supa.session)
        assertTrue(Outbox.items.isEmpty())
    }
}
