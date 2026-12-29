package com.upappllc.lettalk

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.VideoQuality
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Outbox
import com.upappllc.lettalk.data.Session
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.TranslatorStore
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.ui.theme.AppTheme
import com.upappllc.lettalk.ui.theme.BubbleColor
import com.upappllc.lettalk.ui.theme.CallBackground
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
import org.junit.Assert.assertFalse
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
    /** A real network needs time; an instant answer hides mistakes. */
    @Volatile var slowMs = 0L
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
    val translations = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var tokens = 0
    /** Storage: "bucket/path" -> size. */
    val uploads = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun rows(t: String) = synchronized(this) { tables.getOrPut(t) { mutableListOf() }.toList() }
    fun add(t: String, o: JSONObject) = synchronized(this) { tables.getOrPut(t) { mutableListOf() } += o }

    private fun session(p: Person) = JSONObject().put("access_token", "t${++tokens}").put("refresh_token", "r$tokens").put("expires_in", 3600)
        .put("user", JSONObject().put("id", p.id).put("email", p.email).put("user_metadata", p.meta))

    private class No(val status: Int, val body: String) : Exception()

    override fun intercept(chain: Interceptor.Chain): Response {
        val q = chain.request()
        val path = q.url.encodedPath
        val name = "${q.method} $path"
        if (slowMs > 0) Thread.sleep(slowMs)
        if (offline || lost?.let { name.startsWith(it) } == true) throw IOException("no internet")
        val sent = Buffer().also { q.body?.writeTo(it) }.readUtf8()
        val size = q.body?.contentLength()?.toInt() ?: 0
        val (status, text) = try { 200 to synchronized(this) { if (path.startsWith("/storage/v1/object/")) storage(q.method, path.removePrefix("/storage/v1/object/"), size) else answer(q.method, path, q.url.queryParameterNames.associateWith { q.url.queryParameter(it) ?: "" }, sent, q.header("Authorization") ?: "") } }
        catch (e: No) { e.status to e.body }
        log += "$name $status"
        if (answerLost?.let { name.startsWith(it) } == true) throw IOException("connection lost")
        return Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(status).message("-")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }

    private fun storage(method: String, path: String, size: Int): String = when {
        path.startsWith("sign/") -> JSONObject().put("signedURL", "/object/$path?token=x").toString()
        path.startsWith("list/") || method != "POST" -> "[]"
        uploads.putIfAbsent(path, size) != null -> throw No(400, """{"statusCode":"409","error":"Duplicate","message":"The resource already exists"}""")
        else -> "{}"
    }

    private fun answer(method: String, path: String, query: Map<String, String>, sent: String, auth: String): String {
        if (path.startsWith("/auth/v1/")) return auth(path, query, sent)
        val n = auth.removePrefix("Bearer t").toIntOrNull() ?: 0
        if (n < goodToken) throw No(401, """{"code":"PGRST301","message":"JWT expired"}""")
        if (path.startsWith("/rest/v1/rpc/numbers_available")) return JSONObject(sent).getJSONArray("candidates").toString()
        if (path.startsWith("/rest/v1/rpc/")) return ""
        if (path == "/functions/v1/translate") return JSONObject().put("translatedText", JSONObject(sent).getString("text").let { translations[it] ?: it }).toString()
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
            query["grant_type"] == "pkce" -> {
                if (o.optString("code_verifier").isBlank()) throw No(400, """{"code":400,"msg":"code verifier missing"}""")
                val p = Person("00000000-0000-4000-8000-000000000201", "g@example.com", "", JSONObject().put("full_name", "Google Person"))
                people += p
                session(p).toString()
            }
            path.endsWith("/user") -> people.last().let { JSONObject().put("id", it.id).put("email", it.email).put("user_metadata", it.meta).toString() }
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
            AppState.changeTheme("system")
            AppState.themeSaved("system")
            TranslatorStore.delete(me)
            Outbox.clear()
            Supa.useServerForTests(PretendServer.URL, OkHttpClient.Builder().addInterceptor(server).build())
        }
        server.slowMs = 150      // an instant answer hid a real bug once (Google sign-in, run 52208252802)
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
            forgetMissedCalls()
            Supa.useServerForTests(null)
            AppState.signedOut()
            AppState.sessionEnded = false
            AppState.changeAlwaysReady(wasReady)
            AppState.changeAiConsent(false)
            AppState.changeTheme("system")
            AppState.themeSaved("system")
            TranslatorStore.delete(me)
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

    /** The chat redraws itself all the time; what was just found may already be a new one. */
    private fun press(t: String) {
        repeat(4) { try { find(By.text(t), t).click(); return } catch (e: androidx.test.uiautomator.StaleObjectException) { Thread.sleep(200) } }
        find(By.text(t), t).click()
    }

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

    /** Turning the phone (or Android restarting its own screen) used to empty every field. */
    @Test
    fun turningThePhoneKeepsWhatITyped() {
        fun turn() {
            try { device.setOrientationLeft(); Thread.sleep(1_500); device.setOrientationNatural(); Thread.sleep(1_500) } finally { device.unfreezeRotation() }
        }
        open()
        find(By.text("Sign In"), "Sign In")
        fields(2)[0].text = "me@example.com"
        turn()
        see("me@example.com")

        signedIn()
        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        fields(1).last().text = "Half a sentence"
        turn()
        see("Half a sentence")
        see("See you at noon")
        assertTrue("not sent by itself", sentMessages().isEmpty())
    }

    /** Sign Up says what people agree to, above the button that makes the account, and both pages open. */
    @Test
    fun signUpShowsTheTerms() {
        val opened = java.util.Collections.synchronizedList(mutableListOf<String>())
        val monitor = outside { i -> if (i.action == Intent.ACTION_VIEW && i.data?.host == "lettalkapp.com") Intent().also { opened += i.dataString!! } else null }
        try {
            open()
            find(By.text("Sign In"), "Sign In")
            scrollFor(By.textContains("Don't have an account"), "Sign Up").click()
            see("Create your account")
            val create = scrollFor(By.text("Create Account"), "Create Account").visibleBounds
            val terms = still(By.text("Terms of Service"), "the terms")
            find(By.text("By continuing you agree to our"), "what it means")
            shot("sign_up_terms")
            assertTrue("above the button", terms.visibleBounds.top < find(By.text("Create Account"), "Create Account, was at $create").visibleBounds.top)
            terms.click()
            until("the terms opened") { opened.toList() == listOf("https://lettalkapp.com/terms") }
            find(By.text("Privacy Policy"), "the privacy policy").click()
            until("the privacy policy opened") { opened.size == 2 && opened[1] == "https://lettalkapp.com/privacy" }
        } finally { instrumentation.removeMonitor(monitor) }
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

    // ------------------------------------------------------------------ Photos, files, voice

    /** Whatever the app opens outside itself (picker, scanner) answers at once with [answer]. */
    private fun outside(answer: (Intent) -> Intent?): Instrumentation.ActivityMonitor {
        val m = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                answer(intent)?.let { Instrumentation.ActivityResult(Activity.RESULT_OK, it) }
        }
        instrumentation.addMonitor(m)
        return m
    }

    private fun mine(type: String) = server.rows("messages").filter { it.optString("sender_id") == me && it.optString("type") == type }

    /** Fails without internet, then twice with the answer lost, each time followed by "Try Again": it arrives once. */
    private fun failsThenArrivesOnce(type: String, bucket: String, picture: String? = null) {
        val before = server.uploads.size
        fun told() = server.log.count { it.startsWith("POST /functions/v1/send-message-push") }
        val toldBefore = told()
        see("Couldn't send it")
        picture?.let { shot(it) }
        assertEquals("nothing arrived yet", before, server.uploads.size)
        server.lost = null
        server.answerLost = "POST /storage/v1/object/$bucket"
        press("Try Again")
        until("the upload arrived") { server.uploads.size == before + 1 }
        see("Couldn't send it")
        server.answerLost = "POST /rest/v1/messages"
        press("Try Again")
        until("the message arrived") { mine(type).size == 1 }
        see("Couldn't send it")
        server.answerLost = null
        // The app sees its own message on the server and may finish by itself before the tap: both are right, once.
        runCatching { device.findObject(By.text("Try Again"))?.click() }
        gone("Couldn't send it")
        until("the other person is told") { told() == toldBefore + 1 }
        assertEquals("one upload", before + 1, server.uploads.size)
        assertEquals("one message", 1, mine(type).size)
        val upload = server.uploads.entries.first { it.key.contains(mine(type)[0].getString("id")) }
        assertTrue("not empty", upload.value > 0)
        assertTrue("the message points at it: ${mine(type)[0]}", mine(type)[0].getString("attachments").replace("\\/", "/").contains("lettalk-media://${upload.key}"))
    }

    @Test
    fun photoAndFileTryAgain() {
        val photo = File(context.filesDir, "test-photo.jpg")
        photo.outputStream().use { Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2E7D32.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        val monitor = outside { i -> if (i.action.orEmpty().let { it.contains("PICK") || it.contains("OPEN_DOCUMENT") }) Intent().setData(Uri.fromFile(photo)) else null }
        try {
            signedIn()
            open()
            see("Ana Ruiz").click()
            see("See you at noon")
            server.lost = "POST /storage/"
            find(By.desc("Add"), "Add").click()
            find(By.text("Photo"), "Photo").click()
            failsThenArrivesOnce("image", Db.CHAT_FILES, "photo_not_sent")
            server.lost = "POST /storage/"
            find(By.desc("Add"), "Add").click()
            find(By.text("Document"), "Document").click()
            failsThenArrivesOnce("file", Db.CHAT_FILES)
        } finally { instrumentation.removeMonitor(monitor); photo.delete() }
    }

    @Test
    fun voiceMessageTryAgain() {
        signedIn()
        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        server.lost = "POST /storage/"
        find(By.desc("Voice Message"), "microphone").click()
        see("Recording")
        shot("recording")
        Thread.sleep(1_500)
        find(By.desc("Send"), "stop and send").click()
        failsThenArrivesOnce("audio", Db.CHAT_AUDIO)
    }

    /** A photo that failed used to be lost when the chat was closed. "Delete" gives up on it. */
    @Test
    fun photoStaysWhenTheChatIsClosed() {
        val photo = File(context.filesDir, "test-photo2.jpg")
        photo.outputStream().use { Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFEF6C00.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        val monitor = outside { i -> if (i.action.orEmpty().let { it.contains("PICK") || it.contains("OPEN_DOCUMENT") }) Intent().setData(Uri.fromFile(photo)) else null }
        val kept = File(context.filesDir, "outbox")
        fun pick() { find(By.desc("Add"), "Add").click(); find(By.text("Photo"), "Photo").click(); see("Retry") }
        try {
            signedIn()
            open()
            see("Ana Ruiz").click()
            see("See you at noon")
            server.lost = "POST /storage/"
            pick()
            backToChats()
            Thread.sleep(500)
            instrumentation.runOnMainSync { Outbox.init(context) }      // as if Android had closed the app
            see("Ana Ruiz").click()
            see("Retry")
            shot("photo_kept")
            assertEquals("nothing arrived yet", 0, server.uploads.size)
            server.lost = null
            find(By.textContains("Retry"), "Retry").click()
            until("it arrived") { mine("image").size == 1 && server.uploads.size == 1 }
            assertTrue("the whole photo: ${server.uploads}", server.uploads.values.first() > 500)
            gone("Retry")
            until("no copy stays behind") { kept.listFiles().orEmpty().isEmpty() }

            server.lost = "POST /storage/"
            pick()
            find(By.text("Delete"), "Delete").click()
            gone("Retry")
            until("deleted from the phone") { Outbox.items.isEmpty() && kept.listFiles().orEmpty().isEmpty() }
            server.lost = null
            Thread.sleep(2_500)
            assertEquals("never sent", 1, mine("image").size)
        } finally { instrumentation.removeMonitor(monitor); photo.delete() }
    }

    // ------------------------------------------------------------------ Location and contact cards

    private fun fromAna(id: String, type: String, content: String) = server.add("messages", JSONObject().put("id", id).put("chat_id", Db.chatId(me, ana))
        .put("sender_id", ana).put("receiver_id", me).put("content", content).put("type", type)
        .put("timestamp", com.upappllc.lettalk.data.nowIso()).put("metadata", """{"lang":"en"}"""))

    /** What an iPhone sends is shown and can be used; nonsense doesn't close the app. */
    @Test
    fun locationAndContactFromAnIphone() {
        // Exactly what Swift's JSONEncoder makes of Contact.swift (a date is a number there).
        fromAna("L1", "location", "40.6892494,-74.0445004")
        fromAna("C1", "contact", """{"id":"9C0D","name":"Bo Chen","phone":"(404) 555-0122","email":"bo@example.com","lastSeen":788918400.5,"isOnline":true}""")
        val opened = CopyOnWriteArrayList<String>()
        val monitor = outside { i -> if (i.action == Intent.ACTION_VIEW && i.data != null) { opened += i.data.toString(); Intent() } else null }
        try {
            signedIn()
            open()
            see("Ana Ruiz").click()
            see("Bo Chen")
            shot("location_and_contact")
            see("Tap to Open").click()
            until("the map opens there") { opened.isNotEmpty() }
            assertEquals("geo:40.6892494,-74.0445004?q=40.6892494,-74.0445004", opened[0])

            see("Bo Chen").click()
            see("bo@example.com")
            server.lost = "POST /rest/v1/contacts"
            find(By.text("Add Contact"), "Add Contact").click()
            see("Please check your connection")
            assertTrue(server.rows("contacts").isEmpty())
            server.lost = null
            find(By.text("Add Contact"), "Add Contact").click()
            see("Added: Bo Chen")
            shot("contact_added")
            assertEquals(listOf("(404) 555-0122"), server.rows("contacts").map { it.getString("phone") })
            find(By.text("Close"), "Close").click()

            fromAna("L2", "location", "999,abc")
            fromAna("C2", "contact", "not a contact")
            find(By.text("Location"), "a broken location, without a map")
            find(By.text("Contact"), "a broken contact")
            see("Bo Chen")
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test
    fun sendingAContact() {
        signedIn()
        server.lost = "GET /rest/v1/contacts"
        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        fun choose() { find(By.desc("Add"), "Add").click(); find(By.text("Contact"), "Contact").click() }
        choose()
        see("Please check your connection")
        server.lost = null
        press("Try Again")
        see("Add contacts in the Contacts tab first.")
        find(By.text("Cancel"), "Cancel").click()
        server.add("contacts", JSONObject().put("id", "K1").put("owner_id", me).put("name", "Cy Young").put("phone", "(404) 555-0133")
            .put("email", JSONObject.NULL).put("contact_user_id", "00000000-0000-4000-8000-0000000000CC"))
        choose()
        see("Cy Young")
        shot("share_contact")
        server.lost = "POST /rest/v1/messages"
        see("Cy Young").click()
        see("Retry")
        server.lost = null
        find(By.textContains("Retry"), "Retry").click()
        until("it arrived") { mine("contact").size == 1 }
        val o = JSONObject(mine("contact")[0].getString("content"))
        // Contact.swift refuses the whole card when one of these is missing or not text.
        listOf("id", "name", "phone", "email").forEach { assertTrue("$it is text: $o", o.opt(it) is String) }
        assertTrue("isOnline is true or false: $o", o.opt("isOnline") is Boolean)
        assertEquals("Cy Young", o.getString("name"))
        assertEquals("00000000-0000-4000-8000-0000000000cc", o.getString("userId"))
        backToChats()
        Thread.sleep(3_500)   // the list refreshes every 3 seconds
        assertTrue("the chat list says Contact, not the raw data", !device.hasObject(By.textContains("555-0133")))
        shot("chat_list_contact")
    }

    @Test
    fun sendingMyLocation() {
        val manager = context.getSystemService(android.location.LocationManager::class.java)
        fun shell(c: String) = device.executeShellCommand(c)
        fun location(on: Boolean) { shell("settings put secure location_mode ${if (on) 3 else 0}"); shell("cmd location set-location-enabled $on"); until("location is $on") { manager.isLocationEnabled == on } }
        fun choose() { find(By.desc("Add"), "Add").click(); find(By.text("My Location"), "My Location").click() }
        shell("appops set ${context.packageName} android:mock_location allow")
        Thread.sleep(500)
        val pretend = mutableListOf<String>()
        var running = true
        var walker: Thread? = null
        try {
            signedIn()
            open()
            see("Ana Ruiz").click()
            see("See you at noon")
            location(false)
            // Google's own "No location access" question comes up on Android 15 and 16, over whatever app is open.
            if (device.wait(Until.hasObject(By.text("Turn on location")), 6_000) == true) { find(By.text("Close"), "Google's Close").click(); gone("Turn on location") }
            choose()
            see("Location is turned off on this phone.")
            shot("location_off")
            find(By.text("Cancel"), "Cancel").click()

            location(true)
            // Every way Android has of finding the place says the same: New York.
            manager.allProviders.filter { it != "passive" }.forEach { p ->
                runCatching { manager.addTestProvider(p, false, false, false, false, false, false, false, 1, 1); manager.setTestProviderEnabled(p, true) }
                    .onSuccess { pretend += p }.onFailure { android.util.Log.w("LetTalkDump", "no pretend $p: $it") }
            }
            assertTrue("a pretend place", "gps" in pretend)
            walker = Thread {
                while (running) {
                    pretend.forEach { p -> runCatching { manager.setTestProviderLocation(p, android.location.Location(p).apply {
                        latitude = 40.7128; longitude = -74.006; accuracy = 5f; time = System.currentTimeMillis(); elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos() }) } }
                    Thread.sleep(300)
                }
            }.also { it.start() }
            choose()
            see("ready to send")
            shot("location_ready")
            assertTrue("nothing is sent before I say so", mine("location").isEmpty())
            server.lost = "POST /rest/v1/messages"
            find(By.text("Send My Location"), "Send My Location").click()
            see("Retry")
            shot("location_not_sent")
            server.lost = null
            find(By.textContains("Retry"), "Retry").click()
            until("it arrived") { mine("location").size == 1 }
            assertEquals("the iPhone's format", "40.7128,-74.006", mine("location")[0].getString("content"))
            backToChats()
            see("Location")
        } finally {
            running = false; walker?.join(2_000)
            pretend.forEach { runCatching { manager.removeTestProvider(it) } }
            shell("appops set ${context.packageName} android:mock_location default")
            location(true)
        }
    }

    /** The notification says "Location", not a row of numbers or JSON. */
    @Test
    fun notificationNamesTheKind() {
        signedIn()
        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun text() = manager.activeNotifications.firstOrNull { it.id == ana.hashCode() }?.notification?.extras?.getCharSequence("android.text")?.toString()
        try {
            listOf("location" to "Location", "contact" to "Contact", "image" to "Photo", "text" to "40,40").forEach { (type, says) ->
                runBlocking { com.upappllc.lettalk.ready.MessageNotifier.notify(context, JSONObject().put("id", "N-$type").put("sender_id", ana).put("type", type).put("content", "40,40")) }
                until("$type says $says") { text() == says }
            }
        } finally { manager.cancel(ana.hashCode()) }
    }

    /** The notification is in my language, with the original when it can't be translated, and nothing is sent out before I agreed. */
    @Test
    fun messageNotificationInMyLanguage() {
        signedIn()
        server.translations["See you at noon"] = "Nos vemos al mediodía"
        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun text() = manager.activeNotifications.firstOrNull { it.id == ana.hashCode() }?.notification?.extras?.getCharSequence("android.text")?.toString()
        fun asked() = server.log.count { it.startsWith("POST /functions/v1/translate") }
        fun arrives(id: String, content: String, lang: String) = runBlocking {
            com.upappllc.lettalk.ready.MessageNotifier.notify(context, JSONObject().put("id", id).put("sender_id", ana).put("type", "text").put("content", content).put("metadata", """{"lang":"$lang"}"""))
        }
        try {
            instrumentation.runOnMainSync { AppState.changeLanguage("es"); AppState.changeAiConsent(false) }
            arrives("L-1", "See you at noon", "en")
            until("the original before I agreed") { text() == "See you at noon" }
            assertEquals("nothing sent to translate", 0, asked())

            instrumentation.runOnMainSync { AppState.changeAiConsent(true) }
            arrives("L-2", "See you at noon", "en")
            until("in Spanish") { text() == "Nos vemos al mediodía" }
            val before = asked()
            assertTrue(before > 0)
            arrives("L-3", "Ya voy", "es")
            until("already Spanish: as it is") { text() == "Ya voy" }
            assertEquals("and not sent out", before, asked())

            server.lost = "POST /functions/v1/translate"
            arrives("L-4", "Call me later", "en")
            until("the original when it can't be translated") { text() == "Call me later" }
        } finally {
            server.lost = null
            manager.cancel(ana.hashCode())
            instrumentation.runOnMainSync { AppState.changeLanguage("en") }
        }
    }

    /** Tapping a missed call opens the list of calls, also from inside a chat, and then the notification has done its job. */
    @Test
    fun missedCallOpensTheCallsTab() {
        signedIn()
        open()
        find(By.text("Ana Ruiz"), "Ana Ruiz").click()
        see("See you at noon")
        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        instrumentation.runOnMainSync { com.upappllc.lettalk.call.IncomingCallNotifier.missed("Ana Ruiz", true, "missed-1") }
        until("a missed call") { missedCalls() == listOf("Ana Ruiz" to "Missed Call · Video") }
        device.openNotification()
        Thread.sleep(1_500)
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        find(By.textContains("Missed Call · Video"), "the notification")
        shot("missed_call")
        find(By.textContains("Missed Call · Video"), "the notification").click()
        see("Search calls")
        until("the notification is gone") { missedCalls().isEmpty() }
    }

    /** Android 14 and newer can keep calls from filling the locked screen: Settings says so and leads to Android's own switch. */
    @Test
    fun fullScreenCallsNotAllowed() {
        if (Build.VERSION.SDK_INT < 34) return           // older phones have no such switch
        // "--uid": that is what Android's own switch sets, and it wins over the value for the package (run 52383080434 set only that one).
        fun allow(on: Boolean) {
            val said = device.executeShellCommand("cmd appops set --uid ${context.packageName} USE_FULL_SCREEN_INTENT ${if (on) "allow" else "deny"}")
            android.util.Log.w("LetTalkDump", "full screen $on: $said" + device.executeShellCommand("cmd appops get ${context.packageName} USE_FULL_SCREEN_INTENT").replace('\n', ' '))
        }
        val allowed = { com.upappllc.lettalk.call.IncomingCallNotifier.fullScreenAllowed(context) }
        val asked = CopyOnWriteArrayList<Intent>()
        val monitor = outside { i -> if (i.action == "android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT") { asked += i; Intent() } else null }
        try {
            allow(false)
            until("Android says no") { !allowed() }
            signedIn()
            open()
            find(By.text("More"), "More").click()
            scrollFor(By.text("Audio & Video"), "Audio & Video").click()
            val button = scrollFor(By.text("Allow full-screen calls"), "Allow full-screen calls")
            shot("full_screen_calls")
            button.click()
            until("Android's switch for Let Talk") { asked.size == 1 && asked[0].data.toString() == "package:${context.packageName}" }
            find(By.text("Allow full-screen calls"), "still there: nothing was switched on")
            allow(true)
            until("Android says yes") { allowed() }
            find(By.text("Allow full-screen calls"), "Allow full-screen calls").click()       // coming back looks again
            gone("Allow full-screen calls")
        } finally { allow(true); instrumentation.removeMonitor(monitor) }
    }

    /** Hidden is only shown when the server has it, the iPhone's other settings stay, and it holds for calls and notifications. */
    @Test
    fun privacySettings() {
        server.rows("profiles")[0].put("settings", JSONObject("""{"theme":"dark","privacy":{"showOnlineStatus":true,"shareLocation":false}}""")).put("is_online", true)
        fun saved() = server.rows("profiles")[0].getJSONObject("settings")
        signedIn()
        open()
        find(By.text("More"), "More").click()
        scrollFor(By.text("Privacy & Safety"), "Privacy & Safety").click()
        server.lost = "PATCH /rest/v1/profiles"
        find(By.text("Show Online Status"), "Show Online Status").click()
        see("Please check your connection")
        assertTrue("still shown as on", AppState.showOnline)
        server.lost = null
        find(By.text("Show Online Status"), "Show Online Status").click()
        until("others see me as away") { !AppState.showOnline && !server.rows("profiles")[0].getBoolean("is_online") }
        gone("Please check your connection")
        find(By.text("Messages"), "Messages").click()
        until("saved") { saved().optJSONObject("notifications")?.optBoolean("messages", true) == false }
        until("the switch for calls") { device.findObjects(By.text("Calls")).size >= 2 }
        device.findObjects(By.text("Calls")).minByOrNull { it.visibleCenter.y }!!.click()      // the other one is the tab
        until("calls saved") { !AppState.notifyCalls && saved().getJSONObject("notifications").optBoolean("calls", true) == false }
        find(By.text("Allow Incoming Calls"), "Allow Incoming Calls").click()
        until("saved too") { !saved().getJSONObject("privacy").optBoolean("allowCalls", true) }
        shot("privacy")
        assertEquals("the rest is untouched", listOf("dark", "false", "false"), listOf(saved().getString("theme"), saved().getJSONObject("privacy").getString("shareLocation"), saved().getJSONObject("privacy").getString("showOnlineStatus")))
        assertIphoneCanReadIt(saved())

        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        runBlocking { com.upappllc.lettalk.ready.MessageNotifier.notify(context, JSONObject().put("id", "N-off").put("sender_id", ana).put("type", "text").put("content", "Quiet")) }
        Thread.sleep(1_000)
        assertTrue("no notification", context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.none { it.id == ana.hashCode() })
        instrumentation.runOnMainSync { AppState.signedOut() }
        assertTrue("the next person starts with everything on", AppState.showOnline && AppState.allowCalls && AppState.notifyMessages && AppState.notifyCalls)
    }

    /**
     * The iPhone reads its settings all or nothing (AppSettings in "Let Talk 3.0/SettingsManager.swift"): one missing name, or a number
     * where it wants text, and it ignores everything saved here and writes its own over it.
     */
    private fun assertIphoneCanReadIt(o: JSONObject) {
        val wanted = mapOf(
            "" to "theme:s sourceLanguage:s targetLanguage:s language:s lastUpdated:s",
            "notifications" to "messages:b calls:b translations:b push:b",
            "privacy" to "showOnlineStatus:b allowCalls:b allowMessages:b shareLocation:b",
            "audio" to "volume:n ringtone:s vibration:b speakerMode:b",
            "video" to "quality:s autoStart:b mirrorFrontCamera:b",
            "translation" to "autoTranslate:b provider:s voiceEnabled:b confidence:n",
            "chatBubbles" to "sentColor:s receivedColor:s cornerRadius:n fontSize:n",
            "callInterface" to "background:s buttonColor:s textColor:s showWaveform:b",
        )
        wanted.forEach { (group, names) ->
            val part = if (group.isEmpty()) o else o.getJSONObject(group)
            names.split(" ").forEach { n ->
                val (key, kind) = n.split(":")
                val v = part.opt(key)
                assertTrue("$group.$key is $v", when (kind) { "s" -> v is String; "b" -> v is Boolean; else -> v is Number })
            }
        }
        java.time.Instant.parse(o.getString("lastUpdated"))
    }

    /** A sheet of paper with these lines printed on it, as a JPEG. `sideways`: stored turned, with the note that says so, like a real camera does. */
    private fun paper(lines: List<String>, sideways: Boolean = false): ByteArray {
        var b = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFF4F1EA.toInt()) }
        val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202020.toInt(); textSize = 84f }
        lines.forEachIndexed { i, l -> android.graphics.Canvas(b).drawText(l, 100f, 500f + i * 160f, ink) }
        if (sideways) b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(-90f) }, true)
        val file = File(context.cacheDir, "test-paper.jpg")
        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        if (sideways) androidx.exifinterface.media.ExifInterface(file.path).apply { setAttribute("Orientation", "6"); saveAttributes() }
        return file.readBytes().also { file.delete() }
    }

    /** The reader inside the app, with a real picture for every kind of letters it says it can read. */
    @Test
    fun readingEveryKindOfLetters() {
        val told = mutableListOf<String>()
        fun squeeze(s: String) = s.filterNot { it.isWhitespace() }
        for ((language, line) in listOf("en" to "Where is the station", "es" to "¿Dónde está el baño?", "fr" to "Où est la gare", "de" to "Straße gesperrt", "pt" to "Atenção ao degrau",
            "zh" to "火车站在哪里", "ja" to "駅はどこですか", "ko" to "역이 어디에 있습니까", "hi" to "स्टेशन कहाँ है")) {
            val got = runCatching { runBlocking { com.upappllc.lettalk.data.PictureText.read(paper(listOf(line)), language) } }.getOrElse { "$it" }
            android.util.Log.w("LetTalkDump", "picture text $language: '$line' -> '$got'")
            if (squeeze(got) != squeeze(line)) told += "$language: '$line' read as '$got'"
        }
        assertTrue("$told", told.isEmpty())
        assertEquals("an empty sheet", "", runBlocking { com.upappllc.lettalk.data.PictureText.read(paper(emptyList()), "en") })
    }

    /** Text from a picture into the translator: camera, library, nothing to read, not a picture, a language it can't read, too long. */
    @Test
    fun scanningTextInTheTranslator() {
        var photo: ByteArray? = null
        val saved = File(context.filesDir, "test-library.jpg")
        var cameraOpened = 0
        val monitor = outside { i ->
            when {
                i.action == android.provider.MediaStore.ACTION_IMAGE_CAPTURE -> {
                    cameraOpened++
                    @Suppress("DEPRECATION") val to = i.getParcelableExtra<Uri>(android.provider.MediaStore.EXTRA_OUTPUT)!!
                    photo?.let { p -> context.contentResolver.openOutputStream(to)!!.use { it.write(p) } }
                    Intent()
                }
                i.action.orEmpty().let { it.contains("PICK") || it.contains("OPEN_DOCUMENT") } -> Intent().setData(Uri.fromFile(saved))
                else -> null
            }
        }
        fun scan(how: String) { reach(By.desc("Scan Text"), "Scan Text").click(); find(By.text(how), how).click() }
        try {
            server.translations["Where is the station\nTickets here"] = "Dónde está la estación. Billetes aquí"
            signedIn()
            open()
            see("Ana Ruiz")
            find(By.text("Translator"), "Translator").click()
            instrumentation.runOnMainSync { TranslatorStore.usePair("en", "es") }
            reach(By.desc("Scan Text"), "Scan Text").click()
            see("Point the camera at printed text")
            shot("scan_text")
            find(By.text("Take Photo"), "Take Photo").click()             // the camera closes without a photo
            until("the camera was opened") { cameraOpened == 1 }
            reach(By.desc("Scan Text"), "back in the translator")
            assertFalse("no error for changing my mind", device.wait(Until.hasObject(By.textContains("photo.")), 1_500) == true)

            photo = paper(listOf("Where is the station", "Tickets here"), sideways = true)
            scan("Take Photo")
            until("the printed text is in the box") { fields(1)[0].text == "Where is the station\nTickets here" }
            assertTrue("the picture stays on the phone", server.uploads.isEmpty())
            assertTrue("and isn't kept", File(context.cacheDir, "camera").listFiles().orEmpty().isEmpty())
            reach(By.text("Translate"), "Translate").click()
            see("Billetes aquí")
            shot("scanned_and_translated")

            saved.writeBytes(paper(emptyList()))
            scan("Choose from Library")
            reach(By.textContains("No text was found in that image."), "the reason")
            assertEquals("what was there stays", "Where is the station\nTickets here", fields(1)[0].text)
            saved.writeText("not a photo")
            scan("Choose from Library")
            reach(By.text("Couldn't open that photo."), "the reason")
            saved.writeBytes(paper(listOf("Platform 9")))
            scan("Choose from Library")
            until("text from a saved photo") { fields(1)[0].text == "Platform 9" }
            gone("Couldn't open that photo.")

            val before = cameraOpened
            instrumentation.runOnMainSync { TranslatorStore.usePair("ru", "en") }
            reach(By.desc("Scan Text"), "Scan Text").click()
            reach(By.textContains("can't read this language from a picture"), "the reason")
            shot("scan_text_russian")
            assertFalse("no menu that can't work", device.hasObject(By.text("Take Photo")))
            assertEquals(before, cameraOpened)

            val asked = server.log.count { it.contains("/translate") }
            fields(1)[0].click()                                          // typed the way a person does it: the keyboard is open
            fields(1)[0].text = "word ".repeat(1_001)
            still(By.text("Translate"), "Translate").click()
            reach(By.textContains("too long to translate at once"), "the reason")
            assertEquals("not even sent", asked, server.log.count { it.contains("/translate") })
        } finally { instrumentation.removeMonitor(monitor); saved.delete() }
    }

    /** Vibration and the mirrored camera go with the account, the rest of what the iPhone saved stays, and the next person starts fresh. */
    @Test
    fun audioAndVideoSettings() {
        server.rows("profiles")[0].put("settings", JSONObject("""{"audio":{"volume":0.3},"chatBubbles":{"sentColor":"pink"}}"""))
        fun saved() = server.rows("profiles")[0].getJSONObject("settings")
        signedIn()
        open()
        find(By.text("More"), "More").click()
        scrollFor(By.text("Audio & Video"), "Audio & Video").click()
        server.lost = "PATCH /rest/v1/profiles"
        find(By.text("Vibration"), "Vibration").click()
        see("Please check your connection")
        assertTrue("still shown as on", AppState.vibration)
        server.lost = null
        find(By.text("Vibration"), "Vibration").click()
        until("vibration off") { !AppState.vibration && !saved().getJSONObject("audio").getBoolean("vibration") }
        assertEquals("the account's own volume is used", 0.3f, AppState.volume, 0.001f)
        reach(By.text("Medium (480p)"), "Medium (480p)").click()
        until("medium") { VideoQuality.current == VideoQuality.Medium && saved().getJSONObject("video").getString("quality") == "medium" }
        reach(By.text("Mirror Front Camera"), "Mirror Front Camera").click()
        until("mirror off") { !AppState.mirrorFrontCamera && !saved().getJSONObject("video").getBoolean("mirrorFrontCamera") }
        shot("audio_video")
        assertEquals("the iPhone's volume stays", 0.3, saved().getJSONObject("audio").getDouble("volume"), 0.001)
        assertEquals("pink", saved().getJSONObject("chatBubbles").getString("sentColor"))
        server.lost = "PATCH /rest/v1/profiles"
        slide("Volume", toEnd = true)
        reach(By.textContains("Please check your connection"), "the reason")
        reach(By.text("30%"), "back to what is saved")
        assertEquals(0.3f, AppState.volume, 0.001f)
        server.lost = null
        slide("Volume", toEnd = true)
        until("loud") { AppState.volume == 1f && saved().getJSONObject("audio").getDouble("volume") == 1.0 }
        // A tap on the line works too, not only dragging.
        find(By.desc("Volume"), "the slider").visibleBounds.let { b ->
            device.click(b.centerX(), b.centerY())
            Thread.sleep(1_500)
            android.util.Log.w("LetTalkDump", "slider tapped at ${b.centerX()}, ${b.centerY()} in $b: volume=${AppState.volume}")
        }
        until("half") { kotlin.math.abs(AppState.volume - 0.5f) < 0.06f && saved().getJSONObject("audio").getDouble("volume") < 0.6 }
        assertIphoneCanReadIt(saved())
        instrumentation.runOnMainSync { AppState.signedOut() }
        assertTrue("the next person starts with everything on", AppState.vibration && AppState.mirrorFrontCamera && AppState.volume == 0.8f && VideoQuality.current == VideoQuality.High)
    }

    /** Drags the slider's thumb to one of its ends, like a finger. The dump says where, and what was saved before and after. */
    private fun slide(name: String, toEnd: Boolean) {
        reach(By.desc(name), "the slider $name")
        Thread.sleep(1_000)                                          // the page may still be scrolling or moving up
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        val b = find(By.desc(name), "the slider $name").visibleBounds
        fun now() = "volume=${AppState.volume} corner=${AppState.bubbleCorner} font=${AppState.bubbleFont}"
        val at = when (name) { "Volume" -> AppState.volume; "Corner Radius" -> (AppState.bubbleCorner - 8) / 16f; else -> (AppState.bubbleFont - 12) / 8f }
        val from = (b.left + 12 + at * (b.width() - 24)).toInt()
        val before = now(); val asked = server.log.count { it.contains("/profiles") }
        val done = device.swipe(from, b.centerY(), if (toEnd) b.right - 2 else b.left + 2, b.centerY(), 40)
        Thread.sleep(1_500)
        android.util.Log.w("LetTalkDump", "slider $name $b from $from swiped=$done: $before -> ${now()}, profile requests ${server.log.count { it.contains("/profiles") } - asked}")
        shot("slider_${name.replace(' ', '_')}")
    }

    /** How much of the screen has (nearly) this color, 0…1. */
    private fun share(color: Int): Float {
        val b = (instrumentation.uiAutomation.takeScreenshot() ?: return -1f).copy(Bitmap.Config.ARGB_8888, false)
        var hits = 0; var all = 0
        for (y in 0 until b.height step 6) for (x in 0 until b.width step 6) {
            val c = b.getPixel(x, y); all++
            if (listOf(16, 8, 0).all { kotlin.math.abs((c shr it and 255) - (color shr it and 255)) <= 6 }) hits++
        }
        return hits.toFloat() / all
    }

    /** Bubble color, corners, letter size and the call screen's color: saved for the iPhone too, and really used in a chat and in a call. */
    @Test
    fun chatAndCallStyle() {
        fun argb(c: androidx.compose.ui.graphics.Color) = c.value.toLong().ushr(32).toInt()
        server.rows("profiles")[0].put("settings", JSONObject("""{"chatBubbles":{"sentColor":"red","receivedColor":"teal"},"audio":{"volume":0.3}}"""))
        fun bubbles() = server.rows("profiles")[0].getJSONObject("settings").getJSONObject("chatBubbles")
        signedIn()
        open()
        see("Ana Ruiz")
        until("the account's own color") { BubbleColor.current == BubbleColor.Red }
        find(By.text("More"), "More").click()
        scrollFor(By.text("Appearance"), "Appearance").click()
        reach(By.text("Chat & Call Style"), "Chat & Call Style").click()
        find(By.desc("Purple"), "Purple")
        server.lost = "PATCH /rest/v1/profiles"
        find(By.desc("Purple"), "Purple").click()
        see("Please check your connection")
        assertEquals("still red", BubbleColor.Red, BubbleColor.current)
        server.lost = null
        find(By.desc("Purple"), "Purple").click()
        until("purple") { BubbleColor.current == BubbleColor.Purple && bubbles().getString("sentColor") == "purple" }
        gone("Please check your connection")
        slide("Corner Radius", toEnd = false)
        until("sharp corners") { AppState.bubbleCorner == 8 && bubbles().getInt("cornerRadius") == 8 }
        slide("Font Size", toEnd = true)
        until("big letters") { AppState.bubbleFont == 20 && bubbles().getInt("fontSize") == 20 }
        shot("style_bubbles")
        reach(By.text("Mint"), "Mint").click()
        until("mint calls") { CallBackground.current == CallBackground.Mint && server.rows("profiles")[0].getJSONObject("settings").getJSONObject("callInterface").getString("background") == "mint" }
        shot("style_call")
        assertEquals("the rest is untouched", "teal", bubbles().getString("receivedColor"))
        assertIphoneCanReadIt(server.rows("profiles")[0].getJSONObject("settings"))
        device.pressBack()                                          // one page up, not out of Settings
        see("Sunset")                                               // Appearance again; the row that led here is further down on a small phone

        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        type("Look at my new letters")
        until("sent") { sentMessages().contains("Look at my new letters") }
        see("Look at my new letters")
        until("a purple bubble") { share(argb(BubbleColor.Purple.color)) > 0.005f }
        shot("style_chat")
        find(By.desc("Voice Call"), "Voice Call").click()
        until("calling Ana") { server.rows("calls").any { it.optString("status") == "initiated" } }
        until("a mint call screen") { share(argb(CallBackground.Mint.color)) > 0.4f }
        shot("style_calling")
        instrumentation.runOnMainSync { CallManager.hangUp() }
        until("the call is over") { !CallManager.isBusy }

        // White letters on every one of these colors can be read, and the iPhone knows every name.
        fun white(c: androidx.compose.ui.graphics.Color) = androidx.core.graphics.ColorUtils.calculateContrast(-1, argb(c))
        BubbleColor.entries.forEach { assertTrue("${it.id} ${white(it.color)}", white(it.color) >= 4.5) }
        CallBackground.entries.forEach { assertTrue("${it.id} ${white(it.color)}", white(it.color) >= 4.5) }
        instrumentation.runOnMainSync { AppState.useAccountSettings(JSONObject("""{"chatBubbles":{"sentColor":"plaid","cornerRadius":900,"fontSize":"x"},"callInterface":{"background":null},"audio":{"volume":-4}}""")) }
        assertEquals("nonsense from the server does no harm", listOf<Any>(BubbleColor.Blue, 24, 16, CallBackground.Dark, 0f), listOf(BubbleColor.current, AppState.bubbleCorner, AppState.bubbleFont, CallBackground.current, AppState.volume))
    }

    /** Quick Pairs, and the history as a file: out, cleared, in again, also a file from an iPhone and files that are something else. */
    @Test
    fun quickPairsAndTranslationsAsAFile() {
        val file = File(context.filesDir, "test-translations.json").apply { delete() }
        val monitor = outside { i -> if (i.action == Intent.ACTION_CREATE_DOCUMENT || i.action == Intent.ACTION_OPEN_DOCUMENT) Intent().setData(Uri.fromFile(file)) else null }
        fun bring(says: String) { reach(By.text("Import Translation History"), "Import").click(); see(says); find(By.text("OK"), "OK").click(); gone(says) }
        try {
            signedIn()
            open()
            see("Ana Ruiz")
            instrumentation.runOnMainSync { TranslatorStore.use(me); TranslatorStore.usePair("de", "es") }
            find(By.text("Translator"), "Translator").click()
            fun favorites() = reach(By.desc("Favorites"), "Favorites").click()
            favorites()
            reach(By.text("Save Current Pair"), "Save Current Pair").click()
            reach(By.text("Deutsch → Español"), "the new pair")
            shot("quick_pairs")
            assertEquals(6, TranslatorStore.pairs.size)
            reach(By.text("English → Français"), "English → Français").click()
            until("both languages at once") { TranslatorStore.pair == ("en" to "fr") }
            reach(By.desc("Swap Languages"), "back on the Translator")
            instrumentation.runOnMainSync { TranslatorStore.use("someone-else") }
            assertEquals("someone else has only the first five", 5, TranslatorStore.pairs.size)
            instrumentation.runOnMainSync { TranslatorStore.use(me) }      // from disk
            assertTrue("kept", ("de" to "es") in TranslatorStore.pairs)
            favorites()
            reach(By.desc("Remove Pair: Deutsch → Español"), "remove it").click()
            until("gone") { ("de" to "es") !in TranslatorStore.pairs }

            open()
            see("Ana Ruiz")
            find(By.text("More"), "More").click()
            scrollFor(By.text("Data & Storage"), "Data & Storage").click()
            find(By.text("Export Translation History"), "Export").click()
            see("No Translations Yet")
            find(By.text("OK"), "OK").click()
            assertTrue("no empty file", !file.exists())
            instrumentation.runOnMainSync { TranslatorStore.add("Good \"morning\"", "Buenos días", "en", "es"); TranslatorStore.add("Thanks", "谢谢", "en", "zh") }
            val before = TranslatorStore.history
            shot("data_storage")
            find(By.text("Export Translation History"), "Export").click()
            see("Your translations are saved in that file.")
            find(By.text("OK"), "OK").click()
            val row = JSONObject(file.readText()).getJSONArray("translations").getJSONObject(1)
            assertEquals(listOf("Good \"morning\"", "Buenos días", "en", "es"), listOf("sourceText", "translatedText", "sourceLanguage", "targetLanguage").map { row.getString(it) })
            assertTrue("a time the iPhone can read: ${row.getString("timestamp")}", Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ").matches(row.getString("timestamp")))
            bring("No new translations found in that file.")
            assertEquals("nothing twice", 2, TranslatorStore.history.size)

            find(By.text("Clear Translation History"), "Clear").click()
            see("This will permanently delete")
            find(By.text("Clear"), "Clear").click()
            until("empty") { TranslatorStore.history.isEmpty() }
            bring("Imported translations: 2")
            assertEquals(before.map { listOf(it.source, it.result, it.from, it.to, it.at / 1000) }.toSet(), TranslatorStore.history.map { listOf(it.source, it.result, it.from, it.to, it.at / 1000) }.toSet())

            // From an iPhone: an older one, one in a language only the iPhone has, and a damaged one.
            file.writeText("""{"translations":[{"id":"A","sourceText":"Water","translatedText":"Agua","sourceLanguage":"en","targetLanguage":"es","timestamp":"2026-01-02T03:04:05Z"},
                {"id":"B","sourceText":"Water","translatedText":"Vatten","sourceLanguage":"en","targetLanguage":"sv","timestamp":"2026-01-02T03:04:06Z"},{"sourceText":7}]}""")
            bring("Imported translations: 1")
            assertEquals("the oldest is last", "Agua", TranslatorStore.history.last().result)
            file.writeText("""{"photos":[]}""")
            bring("That file isn't a Let Talk translation export.")
            file.writeBytes(ByteArray(6 * 1024 * 1024))
            bring("Couldn't read that file.")
            file.delete()
            bring("Couldn't read that file.")
            assertEquals(3, TranslatorStore.history.size)
        } finally { instrumentation.removeMonitor(monitor); file.delete() }
    }

    // ------------------------------------------------------------------ Password, Google, QR, profile, block, report, delete

    @Test
    fun forgotPassword() {
        open()
        find(By.text("Sign In"), "Sign In")
        fields(2)[0].text = "me@example.com"
        server.offline = true
        scrollFor(By.text("Forgot password?"), "Forgot password?").click()
        find(By.text("Send Reset Email"), "Send Reset Email").click()
        see("Please check your connection")
        shot("forgot_password")
        server.offline = false
        find(By.text("Send Reset Email"), "Send Reset Email").click()
        see("Check your email for the reset link.")
        assertEquals(1, server.log.count { it == "POST /auth/v1/recover 200" })
        find(By.text("OK"), "OK").click()
        gone("reset link")
    }

    private fun googleComesBack(query: String) = context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse("lettalk://auth-callback?$query"), context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** The browser part can't run here; this is everything after it: cancelled, internet gone, then in, and the code is used once. */
    @Test
    fun googleSignIn() {
        open()
        find(By.text("Sign In"), "Sign In")
        googleComesBack("error=access_denied&error_description=The+user+denied")
        see("Google sign-in was cancelled.")
        scrollFor(By.textContains("Don't have an account"), "Sign Up").click()
        see("Create your account")
        instrumentation.runOnMainSync { Supa.googleSignInUrl() }      // what tapping the button does before the browser opens
        server.offline = true
        googleComesBack("code=abc")
        scrollFor(By.textContains("Please check your connection"), "the reason, also on Sign Up")
        assertNull(Supa.session)
        server.offline = false
        server.slowMs = 700                                           // like a real network: the screen redraws many times meanwhile
        googleComesBack("code=abc")
        see("Get Your Let Talk Number")
        server.slowMs = 150
        assertEquals("Google Person", server.rows("profiles").first { it.optString("email") == "g@example.com" }.getString("name"))
        try { device.setOrientationLeft(); Thread.sleep(3_000) } finally { device.setOrientationNatural(); device.unfreezeRotation() }
        Thread.sleep(2_000)
        assertEquals("the code is used once", 1, server.log.count { it.contains("/auth/v1/token") })
        assertNotNull(Supa.session)
    }

    @Test
    fun scanningQrCodes() {
        var code = "https://example.com"
        val monitor = outside { i -> if (i.component?.className.orEmpty().contains("CaptureActivity")) Intent().putExtra("SCAN_RESULT", code) else null }
        fun scan(payload: String, says: String) { code = payload; find(By.text("Scan QR Code"), "Scan QR Code").click(); see(says) }
        try {
            signedIn()
            open()
            find(By.text("Contacts"), "Contacts").click()
            find(By.desc("Add Contact"), "Add Contact").click()
            scan("https://example.com", "That isn't a Let Talk QR code.")
            scan("lettalk:add:$me", "That's your own QR code.")
            scan("lettalk:add:00000000-0000-4000-8000-0000000000ff", "no longer exists")
            server.lost = "GET /rest/v1/profiles"
            scan("lettalk:add:$ana", "Couldn't Save Contact")          // not "no longer exists": only the internet is gone
            shot("qr_no_internet")
            server.lost = null
            scan("lettalk:add:$ana", "Added: Ana Ruiz")
            scan("lettalk:add:$ana", "Added: Ana Ruiz")
            assertEquals("added once", 1, server.rows("contacts").size)
        } finally { instrumentation.removeMonitor(monitor) }
    }

    /** A code in a saved photo, also a small one in a big photo; then into the phone's own Contacts, filled in. */
    @Test
    fun qrCodeFromAPhoto() {
        val file = File(context.filesDir, "test-qr.jpg")
        var toPhone: Intent? = null
        fun picture(code: String?, size: Int = 300, paper: Int = 0xFFE8E0D0.toInt()) {
            val b = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888).apply { eraseColor(paper) }
            if (code != null) android.graphics.Canvas(b).drawBitmap(com.upappllc.lettalk.ui.main.LetTalkQR.bitmap(code, size), 500f, 700f, null)
            file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        }
        val monitor = outside { i ->
            when {
                i.action == Intent.ACTION_INSERT -> { toPhone = i; Intent() }
                i.action.orEmpty().let { it.contains("PICK") || it.contains("OPEN_DOCUMENT") } -> Intent().setData(Uri.fromFile(file))
                else -> null
            }
        }
        fun pick(says: String) { find(By.text("Scan from Photo"), "Scan from Photo").click(); see(says) }
        try {
            signedIn()
            open()
            find(By.text("Contacts"), "Contacts").click()
            find(By.desc("Add Contact"), "Add Contact").click()
            picture(null)
            pick("No QR code found in that photo.")
            file.writeText("not a photo")
            pick("Couldn't open that photo.")
            picture("https://example.com")
            pick("That isn't a Let Talk QR code.")
            assertTrue("nobody added", server.rows("contacts").isEmpty())
            picture("lettalk:add:$ana", 160)
            pick("Added: Ana Ruiz")
            shot("qr_from_photo")
            assertEquals("added once", 1, server.rows("contacts").size)
            find(By.text("Also save to Android Contacts"), "Also save to Android Contacts").click()
            until("the phone's Contacts app is asked") { toPhone != null }
            assertEquals(listOf("Ana Ruiz", "(404) 555-0111", "ana@example.com"), listOf("name", "phone", "email").map { toPhone!!.getStringExtra(it) })
        } finally { instrumentation.removeMonitor(monitor); file.delete() }
    }

    private fun clip(): String? {
        var text: String? = null
        instrumentation.runOnMainSync { text = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
        return text
    }

    /** Android 13 and newer show copied text in a small window of their own: only look in Let Talk. */
    private fun inApp(t: String) = find(By.pkg(context.packageName).text(t), t)

    /** Long press on a message: Copy takes what is on the screen; Report names the message. */
    @Test
    fun copyAndReportAMessage() {
        server.translations["Nos vemos a las doce"] = "See you at twelve"
        server.add("messages", JSONObject().put("id", "M2").put("chat_id", Db.chatId(me, ana)).put("sender_id", ana).put("receiver_id", me)
            .put("content", "Nos vemos a las doce").put("type", "text").put("timestamp", "2026-12-27T10:01:00Z").put("metadata", """{"lang":"es"}"""))
        signedIn()
        open()
        see("Ana Ruiz").click()
        see("See you at twelve").longClick()
        find(By.text("Copy"), "Copy")
        shot("message_menu")
        find(By.text("Copy"), "Copy").click()
        until("the translation was copied, not ${clip()}") { clip() == "See you at twelve" }
        find(By.textContains("Show Original"), "Show Original").click()
        inApp("Nos vemos a las doce").longClick()
        find(By.text("Copy"), "Copy").click()
        until("the original was copied, not ${clip()}") { clip() == "Nos vemos a las doce" }

        inApp("Nos vemos a las doce").longClick()
        find(By.text("Report"), "Report").click()
        find(By.text("Submit Report"), "Submit Report").click()
        see("Report sent")
        find(By.text("OK"), "OK").click()
        assertEquals(listOf("M2"), server.rows("reports").map { it.optString("message_id") })

        // One of mine that failed: Send Again. And no "Report" for my own.
        server.lost = "POST /rest/v1/messages"
        type("Good idea")
        see("Retry")
        find(By.text("Good idea"), "my message").longClick()
        server.lost = null
        find(By.text("Send Again"), "Send Again")
        assertNull("I can't report myself", device.findObject(By.text("Report")))
        find(By.text("Send Again"), "Send Again").click()
        until("it arrived once") { sentMessages() == listOf("Good idea") }
        gone("Retry")
        // Reporting the person afterwards must not name the old message.
        find(By.desc("More"), "menu").click()
        find(By.text("Report"), "Report").click()
        find(By.text("Submit Report"), "Submit Report").click()
        see("Report sent")
        find(By.text("OK"), "OK").click()
        assertEquals(listOf("M2", ""), server.rows("reports").map { it.optString("message_id") })
    }

    /** Calls > dial pad: typing, a number nobody has, my own, no internet, then a real call on its way. */
    @Test
    fun dialPad() {
        server.add("contacts", JSONObject().put("id", "C1").put("owner_id", me).put("name", "Ana from work").put("phone", "404-555-0111").put("email", ""))
        signedIn()
        open()
        see("Ana Ruiz")
        find(By.text("Calls"), "Calls").click()
        find(By.desc("Dialpad"), "Dialpad").click()
        see("Enter number")
        fun dial(n: String) = n.forEach { d -> find(By.text("$d"), "key $d").click() }
        fun clear() { find(By.desc("Delete digit"), "Delete digit").longClick(); see("Enter number") }
        fun press(what: String) = find(By.desc(what), what).click()

        dial("4045550199")
        see("(404) 555-0199")
        press("Audio Call")
        see("No one on Let Talk has this number.")
        find(By.desc("Delete digit"), "Delete digit").click()
        see("(404) 555-019")
        gone("No one on Let Talk")
        press("Audio Call")                                     // not a whole number yet: nothing happens
        clear()
        dial("4045550100")
        press("Audio Call")
        see("That's your own number.")
        clear()
        dial("14045550111")
        see("1 (404) 555-0111")
        see("Ana from work")
        shot("dial_pad")
        server.offline = true
        press("Audio Call")
        see("Please check your connection")
        assertTrue("no call yet", server.rows("calls").isEmpty())
        server.offline = false
        press("Audio Call")
        until("the call is on its way to Ana") { server.rows("calls").any { it.toString().contains(ana) && it.optString("status") == "initiated" } }
        see("Ana from work")
        shot("dialed")
        instrumentation.runOnMainSync { CallManager.hangUp() }
        until("the call is over") { !CallManager.isBusy && server.rows("calls").single().optString("status") == "ended" }
    }

    /** "Take Photo" in a chat and for my profile. The phone's camera app is played by the test: it writes into the file it was given. */
    @Test
    fun takingAPhoto() {
        val camera = File(context.cacheDir, "camera")
        val sideways = File(context.cacheDir, "test-sideways.jpg")
        sideways.outputStream().use { Bitmap.createBitmap(4000, 3000, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.JPEG, 60, it) }
        androidx.exifinterface.media.ExifInterface(sideways.path).apply { setAttribute("Orientation", "6"); saveAttributes() }
        // A big photo taken upright: made smaller, and turned the right way.
        val small = runBlocking { com.upappllc.lettalk.ui.components.loadJpeg(context, Uri.fromFile(sideways)) }!!
        android.graphics.BitmapFactory.decodeByteArray(small, 0, small.size).let { assertEquals("1200 x 1600", "${it.width} x ${it.height}") }

        var takes = false
        val monitor = outside { i ->
            if (i.action != android.provider.MediaStore.ACTION_IMAGE_CAPTURE) null
            else {
                @Suppress("DEPRECATION") val to = i.getParcelableExtra<Uri>(android.provider.MediaStore.EXTRA_OUTPUT)!!
                if (takes) context.contentResolver.openOutputStream(to)!!.use { out -> sideways.inputStream().use { it.copyTo(out) } }
                Intent()
            }
        }
        try {
            signedIn()
            open()
            see("Ana Ruiz").click()
            see("See you at noon")
            fun take() { find(By.desc("Add"), "Add").click(); find(By.text("Take Photo"), "Take Photo").click() }
            take()                                              // the camera closes without a photo
            Thread.sleep(1_500)
            assertTrue("nothing is sent", server.uploads.isEmpty() && mine("image").isEmpty())
            takes = true
            server.lost = "POST /storage/"
            take()
            failsThenArrivesOnce("image", Db.CHAT_FILES)
            assertTrue("the photo doesn't stay in the phone's cache", camera.listFiles().orEmpty().isEmpty())
            backToChats()

            find(By.text("More"), "More").click()
            see("Tap to edit profile").click()
            find(By.text("Add Photo"), "Add Photo").click()
            find(By.text("Choose from Library"), "Choose from Library")
            shot("profile_photo_menu")
            server.lost = "POST /storage/"
            find(By.text("Take Photo"), "Take Photo").click()
            see("Photo Not Saved")
            server.lost = null
            find(By.text("Add Photo"), "Add Photo").click()
            find(By.text("Take Photo"), "Take Photo").click()
            until("the photo is mine now") { server.rows("profiles")[0].optString("photo_url").contains("profile-photos/$me/") }
            see("Change Photo")
        } finally { instrumentation.removeMonitor(monitor); sideways.delete() }
    }

    @Test
    fun editProfileWithoutInternet() {
        signedIn()
        open()
        find(By.text("More"), "More").click()
        see("Tap to edit profile").click()
        fields(1)[0].text = "New Name"
        server.lost = "PATCH /rest/v1/profiles"
        scrollFor(By.text("Save"), "Save").click()       // below the fold on a small phone
        see("Please check your connection")
        shot("edit_profile")
        assertEquals("Demo User", server.rows("profiles")[0].getString("name"))
        server.lost = null
        scrollFor(By.text("Save"), "Save").click()       // below the fold on a small phone
        see("Tap to edit profile")
        see("New Name")
        assertEquals("New Name", server.rows("profiles")[0].getString("name"))
    }

    @Test
    fun reportThenBlockThenUnblock() {
        signedIn()
        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        find(By.desc("More"), "menu").click()
        find(By.text("Report"), "Report").click()
        find(By.text("Harassment or bullying"), "a reason").click()
        server.lost = "POST /rest/v1/reports"
        find(By.text("Submit Report"), "Submit Report").click()
        scrollFor(By.textContains("Couldn't send report"), "the reason")
        shot("report")
        server.lost = null
        find(By.text("Submit Report"), "Submit Report").click()
        see("Report sent")
        find(By.text("OK"), "OK").click()
        assertEquals(listOf("Harassment or bullying"), server.rows("reports").map { it.getString("reason") })

        fun block() {
            find(By.desc("More"), "menu").click()
            find(By.text("Block Ana Ruiz"), "Block").click()
            find(By.text("Block"), "Block").click()
        }
        server.lost = "POST /rest/v1/blocks"
        block()
        see("Please check your connection")
        assertTrue("not shown as blocked when it isn't", ana !in AppState.blocked)
        server.lost = null
        block()
        until("blocked") { server.rows("blocks").size == 1 && ana in AppState.blocked }
        until("no calling someone I blocked") { device.findObject(By.desc("Voice Call"))?.let { generateSequence(it) { p -> p.parent }.take(3).any { n -> !n.isEnabled } } == true }
        backToChats()

        find(By.text("More"), "More").click()
        scrollFor(By.text("Blocked Users"), "Blocked Users").click()
        server.lost = "DELETE /rest/v1/blocks"
        find(By.text("Unblock"), "Unblock").click()
        see("Please check your connection")
        assertEquals(1, server.rows("blocks").size)
        server.lost = null
        find(By.text("Unblock"), "Unblock").click()
        see("No Blocked Users")
        assertTrue(server.rows("blocks").isEmpty())
    }

    @Test
    fun deleteAccountWithoutInternet() {
        signedIn()
        open()
        find(By.text("More"), "More").click()
        fun delete() {
            scrollFor(By.text("Delete Account"), "Delete Account").click()
            find(By.text("Delete"), "Delete").click()
        }
        server.lost = "POST /functions/v1/delete-account"
        delete()
        see("Something Went Wrong")
        shot("delete_failed")
        assertNotNull("still signed in", Supa.session)
        find(By.text("OK"), "OK").click()
        server.lost = null
        delete()
        find(By.text("Sign In"), "Sign In")
        assertNull(Supa.session)
        assertEquals(1, server.log.count { it == "POST /functions/v1/delete-account 200" })
    }

    /** Slow internet, and I open a chat before the app has finished starting: on Android 13 and newer that closed the app. */
    @Test
    fun openingAChatWhileTheAppIsStillStarting() {
        signedIn()
        server.slowMs = 1_000
        open()
        see("Ana Ruiz").click()
        see("See you at noon")
        Thread.sleep(9_000)                                          // everything the start still had to ask
        type("Still here")
        until("sent") { sentMessages().contains("Still here") }
        backToChats()
    }

    /** Let Talk is opened again while it is still asking the server who I am: that closed the app (whole journey, run 52413081356). */
    @Test
    fun openedAgainWhileStarting() {
        signedIn()
        server.slowMs = 1_500
        repeat(5) { open(); Thread.sleep(500L + 250 * it) }
        see("Ana Ruiz")
        server.offline = true                                        // the same with a request that fails
        repeat(3) { open(); Thread.sleep(700) }
        server.offline = false
        see("Ana Ruiz")
    }

    /** A message from someone who writes Spanish: being translated, not possible, Retry, done. The original can be read all the time. */
    @Test
    fun chatSaysWhatTheTranslationIsDoing() {
        val long = "¿Dónde estás? " + "Te espero en la estación, al lado de la puerta grande. ".repeat(12).trim()
        server.translations[long] = "Where are you? " + "I am waiting at the station, next to the big door. ".repeat(12).trim()
        server.add("messages", JSONObject().put("id", "M2").put("chat_id", Db.chatId(me, ana)).put("sender_id", ana).put("receiver_id", me)
            .put("content", long).put("type", "text").put("timestamp", "2026-12-27T10:05:00Z").put("metadata", "{\"lang\":\"es\"}"))
        com.upappllc.lettalk.data.MessageTranslator.let { m -> instrumentation.runOnMainSync { m.clear() } }
        signedIn()
        server.lost = "POST /functions/v1/translate"
        open()
        see("Ana Ruiz").click()
        see("¿Dónde estás?")
        see("Translation is unavailable right now.")
        shot("chat_translation_failed")
        server.lost = null
        server.slowMs = 3_000
        see("Retry").click()
        see("Translating...")
        see("¿Dónde estás?")
        shot("chat_translating")
        see("Where are you?")
        server.slowMs = 150
        gone("Translating...")
        gone("Translation is unavailable")
        find(By.textContains("Show Original"), "Show Original")
        shot("chat_translated")
        val asked = server.log.count { it.contains("/functions/v1/translate") }
        Thread.sleep(6_000)
        assertEquals("translated once, not every 2 seconds", asked, server.log.count { it.contains("/functions/v1/translate") })
    }

    /** The chat list and the chat show the same message: it is sent to the translation service once, not twice (every time costs money). */
    @Test
    fun eachMessageIsTranslatedOnce() {
        server.translations["Llego en diez minutos"] = "I will be there in ten minutes"
        com.upappllc.lettalk.data.MessageTranslator.let { m -> instrumentation.runOnMainSync { m.clear() } }
        server.rows("chats")[0].put("last_message", JSONObject().put("content", "Llego en diez minutos").put("sender_id", ana).put("type", "text"))
        server.add("messages", JSONObject().put("id", "M3").put("chat_id", Db.chatId(me, ana)).put("sender_id", ana).put("receiver_id", me)
            .put("content", "Llego en diez minutos").put("type", "text").put("timestamp", "2026-12-27T10:07:00Z").put("metadata", "{\"lang\":\"es\"}"))
        fun asked() = server.log.count { it.startsWith("POST /functions/v1/translate") }
        signedIn()
        open()
        see("I will be there in ten minutes")
        assertEquals("for the chat list", 1, asked())
        see("Ana Ruiz").click()
        see("Show Original")
        see("I will be there in ten minutes")
        Thread.sleep(5_000)
        assertEquals("the chat uses it again", 1, asked())
    }

    /** Translator with a long text and the keyboard open: working, the answer in view, a failure with its reason, and again. */
    @Test
    fun translatorStatesWithTheKeyboardOpen() {
        val long = "Please tell me where the next train to the airport leaves. ".repeat(40).trim()
        server.translations[long] = "Dígame de dónde sale el próximo tren al aeropuerto. ".repeat(40).trim() + " FIN"
        signedIn()
        open()
        see("Ana Ruiz")
        find(By.text("Translator"), "Translator").click()
        instrumentation.runOnMainSync { TranslatorStore.usePair("en", "es") }
        fun keyboard() = device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")
        fields(1)[0].click()
        val end = System.currentTimeMillis() + 8_000
        while (!keyboard() && System.currentTimeMillis() < end) Thread.sleep(200)
        android.util.Log.w("LetTalkDump", "translator: keyboard open=${keyboard()}")
        fields(1)[0].text = long
        server.slowMs = 3_000
        still(By.text("Translate"), "Translate").click()      // the box grows and the keyboard moves the page
        find(By.text("Translating..."), "Translating...")
        shot("translator_working")
        see("Dígame de dónde sale")
        Thread.sleep(1_000)
        val answer = see("Dígame de dónde sale").visibleBounds
        assertTrue("the answer can be seen: $answer", answer.height() > 150)
        shot("translator_long_answer")

        server.slowMs = 150
        server.lost = "POST /functions/v1/translate"
        still(By.text("Translate"), "Translate").click()      // the box grows and the keyboard moves the page
        see("Translation is unavailable right now.")
        shot("translator_failed")
        server.lost = null
        still(By.text("Translate"), "Translate").click()      // the box grows and the keyboard moves the page
        gone("Translation is unavailable right now.")
        see("Dígame de dónde sale")
    }

    /** How bright the page is (0..1), at a spot with nothing on it: the left edge, half way down. */
    private fun brightness(): Float {
        val b = instrumentation.uiAutomation.takeScreenshot() ?: return -1f
        return android.graphics.Color.luminance(b.copy(Bitmap.Config.ARGB_8888, false).getPixel(3, b.height / 2))
    }

    /** Light, dark and colors: the screen really changes, the account keeps it (the iPhone's settings stay), and no internet doesn't undo it. */
    @Test
    fun appearance() {
        server.rows("profiles")[0].put("settings", JSONObject("""{"theme":"light","privacy":{"shareLocation":false}}"""))
        fun saved() = server.rows("profiles")[0].getJSONObject("settings")
        signedIn()
        open()
        see("Ana Ruiz")
        until("the account's own theme") { AppState.theme == "light" }
        find(By.text("More"), "More").click()
        scrollFor(By.text("Appearance"), "Appearance").click()
        find(By.text("Dark"), "Dark").click()
        until("a dark screen, brightness ${brightness()}") { brightness() in 0f..0.05f }
        until("saved with the account") { saved().getString("theme") == "dark" }
        assertEquals("the rest is untouched", false, saved().getJSONObject("privacy").getBoolean("shareLocation"))
        shot("appearance_dark")
        find(By.text("Arctic"), "Arctic").click()
        until("a light screen") { brightness() > 0.8f }
        until("saved") { saved().getString("theme") == "arctic" }

        server.lost = "PATCH /rest/v1/profiles"
        find(By.text("Sunset"), "Sunset").click()
        until("changed without internet") { AppState.theme == "sunset" && AppState.themeUnsaved && server.log.none { it.startsWith("PATCH") && it.contains("sunset") } }
        Thread.sleep(1_000)
        shot("appearance_sunset")
        assertEquals("arctic", saved().getString("theme"))
        server.lost = null
        open()                                                       // the next start brings it to the server
        until("saved later") { saved().getString("theme") == "sunset" && !AppState.themeUnsaved }
        Thread.sleep(1_500)
        assertEquals("the older one from the server doesn't win", "sunset", AppState.theme)
        see("Ana Ruiz").click()
        see("See you at noon")
        type("On my way")
        until("sent") { sentMessages().contains("On my way") }
        shot("chat_sunset")

        // White letters on my messages, and buttons on both kinds of screen, can be read in every color theme.
        fun contrast(a: Int, b: Int) = androidx.core.graphics.ColorUtils.calculateContrast(a, b)
        AppTheme.entries.filter { it.colored }.forEach {
            val solid = it.solid.value.toLong().ushr(32).toInt(); val onDark = it.onDark.value.toLong().ushr(32).toInt()
            assertTrue("${it.id}: white on it ${contrast(-1, solid)}", contrast(-1, solid) >= 4.5)
            assertTrue("${it.id}: on black ${contrast(onDark, -0x1000000)}", contrast(onDark, -0x1000000) >= 4.5)
        }
    }

    /** Like find, for a page that is a little longer than a small screen: also looks further down, then further up. */
    private fun reach(s: BySelector, what: String): UiObject2 {
        fun look(ms: Long): UiObject2? = device.wait(Until.findObject(s), ms) ?: run {
            // Android's list of what is on the screen can be an old one after scrolling: the page had moved down to "Mint" and back up,
            // and nobody had seen it (16 KB phone, run 52413081356).
            if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            device.findObject(s)
        }
        look(3_000)?.let { return it }
        for (d in listOf(androidx.test.uiautomator.Direction.DOWN, androidx.test.uiautomator.Direction.UP)) repeat(if (d == androidx.test.uiautomator.Direction.UP) 8 else 3) {      // back past where it started
            val more = device.findObject(By.scrollable(true))?.scroll(d, 0.7f)
            look(1_000)?.let { return it }
            android.util.Log.w("LetTalkDump", "looking for $what: scrolled $d, more to come: $more")
        }
        return find(s, what)
    }

    /** Like reach, for something that just moved: a box that grows pushes the button down, and a tap on its old place hits the box. */
    private fun still(s: BySelector, what: String): UiObject2 {
        // Drawn again between finding it and asking where it is: then it is still moving (Android 11, run 52429066726).
        fun place(): android.graphics.Rect? = try { reach(s, what).visibleBounds } catch (e: androidx.test.uiautomator.StaleObjectException) { null }
        var last = place(); var calm = 0
        val end = System.currentTimeMillis() + 15_000
        while (calm < 4 && System.currentTimeMillis() < end) {
            Thread.sleep(250)
            val now = place()
            calm = if (now != null && now == last) calm + 1 else 0; last = now
        }
        if (calm < 4) { shot("FAILED"); fail("never stood still: $what at $last") }
        return find(s, what)
    }

    /**
     * Speaking into the translator, through Android's real speech path to a pretend speech service (PretendEars, in the test app).
     * Then history and favorites, which must still be there after the memory was emptied, and never for someone else.
     */
    @Test
    fun translatorSpeakHistoryAndFavorites() {
        val setting = "voice_recognition_service"
        val was = device.executeShellCommand("settings get secure $setting").trim()
        device.executeShellCommand("settings put secure $setting com.upappllc.lettalk.test/com.upappllc.lettalk.PretendEars")
        try {
            server.translations["Good morning"] = "Buenos días"
            server.translations["Where is the station"] = "Dónde está la estación"
            signedIn()
            open()
            see("Ana Ruiz")
            find(By.text("Translator"), "Translator").click()
            reach(By.desc("Voice input"), "Voice input").click()
            until("the spoken words are in the box") { fields(1)[0].text == "Good morning" }
            reach(By.desc("Voice input"), "it stopped by itself")
            reach(By.text("Translate"), "Translate").click()
            see("Buenos días")
            reach(By.desc("Save to Favorites"), "the heart").click()
            reach(By.desc("Remove from Favorites"), "the filled heart")
            shot("translator_spoken")

            // Typing wins over the microphone, and a second translation is on top in History.
            reach(By.desc("Clear"), "Clear").click()
            gone("Buenos días")
            fields(1)[0].text = "Where is the station"
            reach(By.text("Translate"), "Translate").click()
            see("Dónde está la estación")

            // From disk, not from memory.
            instrumentation.runOnMainSync { TranslatorStore.use("someone-else") }
            assertTrue("someone else sees nothing", TranslatorStore.history.isEmpty() && TranslatorStore.favorites.isEmpty())
            open()
            see("Ana Ruiz")
            find(By.text("Translator"), "Translator").click()
            reach(By.desc("History"), "History").click()
            see("Where is the station")
            assertEquals(listOf("Where is the station", "Good morning"), TranslatorStore.history.map { it.source })
            shot("translator_history")
            find(By.text("Good morning"), "the older one").click()
            until("it is back") { fields(1)[0].text == "Good morning" }
            see("Buenos días")
            reach(By.desc("Swap Languages"), "Swap").click()
            until("swapped") { fields(1)[0].text == "Buenos días" }
            see("Good morning")
            reach(By.desc("Swap Languages"), "Swap back").click()

            reach(By.desc("History"), "History").click()
            reach(By.text("Clear History"), "Clear History").click()
            see("Clear all translation history?")
            find(By.text("Clear"), "Clear").click()
            see("No Translations Yet")
            device.pressBack()
            reach(By.desc("Favorites"), "Favorites").click()
            see("Buenos días")
            reach(By.text("TOP 5 LANGUAGES"), "Top 5 Languages")
            shot("translator_favorites")
            reach(By.desc("Delete"), "Delete").click()
            see("Tap the heart on a translation")
            device.pressBack()

            // Nothing said: a reason, not silence. Then: the internet is gone, and the words stay.
            instrumentation.runOnMainSync { TranslatorStore.usePair("fr", "es") }
            reach(By.desc("Clear"), "Clear").click()
            reach(By.desc("Voice input"), "Voice input").click()
            see("Nothing was heard")
            // German: PretendEars keeps listening until I tap Stop, and only then says what it heard.
            instrumentation.runOnMainSync { TranslatorStore.usePair("de", "es") }
            reach(By.desc("Voice input"), "Voice input").click()
            see("Listening")
            shot("translator_listening")
            reach(By.desc("Stop listening"), "Stop listening").click()
            until("what was heard until then") { fields(1)[0].text == "Guten Tag" }
            server.offline = true
            reach(By.text("Translate"), "Translate").click()
            see("Translation is unavailable right now.")
            assertEquals("Guten Tag", fields(1)[0].text)
            shot("translator_offline")
            assertTrue("a failed one is not in History", TranslatorStore.history.isEmpty())

            // Leaving the tab stops the microphone.
            reach(By.desc("Voice input"), "Voice input").click()
            see("Listening")
            find(By.text("Contacts"), "Contacts").click()
            server.offline = false
            find(By.text("Translator"), "Translator").click()
            reach(By.desc("Voice input"), "not listening any more")
        } finally {
            device.executeShellCommand(if (was.isEmpty() || was == "null") "settings delete secure $setting" else "settings put secure $setting $was")
        }
    }
}
