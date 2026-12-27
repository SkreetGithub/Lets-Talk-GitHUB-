package com.upappllc.lettalk.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.BuildConfig
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.demo.DemoBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** An HTTP error from Supabase, with the server's message (PostgREST puts the Postgres error in it). */
class ApiException(val status: Int, val body: String) : Exception("HTTP $status: ${body.take(300)}")

/** Thrown when no one is signed in (or the session can't be refreshed). */
class NotSignedInException : Exception("Please sign in again.")

/**
 * The signed-in session. Stored in the app's private preferences (backups are off in the manifest).
 * IDs are lower-cased, the same as the iPhone app (`uuidString.lowercased()`).
 */
data class Session(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,        // epoch seconds
    val userId: String,
    val email: String,
)

/**
 * A small Supabase client over plain HTTPS: Auth (GoTrue), the database (PostgREST), Storage and
 * Edge Functions. Same project and same public anon key as the iPhone app. No service-role key
 * is ever used here; every request runs as the signed-in user, under the same RLS rules.
 */
object Supa {
    @Volatile
    var url: String = BuildConfig.SUPABASE_URL.trimEnd('/')
        private set
    @Volatile
    var anonKey: String = BuildConfig.SUPABASE_ANON_KEY
        private set

    /** Where Supabase sends the user back after Google (already allowed for the iPhone app). */
    const val AUTH_CALLBACK = "lettalk://auth-callback"

    val isConfigured: Boolean get() = anonKey.isNotBlank() || Demo.on

    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val realHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    @Volatile
    var http: OkHttpClient = realHttp
        private set

    /** Emulator tests only: the app's real requests go to a pretend server (null = back to normal). Forgets the session. */
    @androidx.annotation.VisibleForTesting
    internal fun useServerForTests(testUrl: String?, client: OkHttpClient? = null) {
        saveSession(null)
        clockOffsetMs = 0
        url = testUrl ?: BuildConfig.SUPABASE_URL.trimEnd('/')
        anonKey = if (testUrl != null) "test-key" else BuildConfig.SUPABASE_ANON_KEY
        http = client ?: realHttp
    }

    /** Emulator tests only: as if this session had been saved by an earlier launch. */
    @androidx.annotation.VisibleForTesting
    internal fun useSessionForTests(s: Session) = saveSession(s)

    private lateinit var prefs: SharedPreferences
    private val refreshLock = Mutex()

    @Volatile
    var session: Session? = null
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("lettalk_session", Context.MODE_PRIVATE)
        session = prefs.getString("session", null)?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                Session(o.getString("a"), o.getString("r"), o.getLong("e"), o.getString("u"), o.optString("m"))
            }.getOrNull()
        }
    }

    private fun saveSession(s: Session?) {
        session = s
        if (!::prefs.isInitialized) return
        if (s == null) {
            prefs.edit().remove("session").apply()
        } else {
            val o = JSONObject().put("a", s.accessToken).put("r", s.refreshToken).put("e", s.expiresAt)
                .put("u", s.userId).put("m", s.email)
            prefs.edit().putString("session", o.toString()).apply()
        }
    }

    val userId: String? get() = session?.userId

    // ---------------------------------------------------------------- HTTP

    /** How far this phone's clock is from the server's (from the last answer). */
    @Volatile
    private var clockOffsetMs = 0L

    /**
     * The server's answer says when it was made, but only in whole seconds. So it tells between which two values the difference
     * lies, and ours only moves when it is outside them. (Taking the answer as exact made this clock jump up to a second with
     * every request, and messages sent right after each other ended up in the wrong order.)
     */
    @Synchronized
    private fun learnClock(serverSecondMs: Long, askedAt: Long, answeredAt: Long) {
        val least = serverSecondMs - answeredAt
        val most = serverSecondMs + 999 - askedAt
        if (least <= most) clockOffsetMs = clockOffsetMs.coerceIn(least, most)
    }

    /** The server's time: "invited less than 45 s ago" must work on a phone whose clock is wrong. */
    fun serverNow(): java.time.Instant = java.time.Instant.now().plusMillis(clockOffsetMs)

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        val askedAt = System.currentTimeMillis()
        http.newCall(request).execute().use { response ->
            response.headers.getDate("Date")?.let { learnClock(it.time, askedAt, System.currentTimeMillis()) }
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ApiException(response.code, text)
            text
        }
    }

    private fun base(path: String, auth: String?): Request.Builder =
        Request.Builder()
            .url(url + path)
            .header("apikey", anonKey)
            .header("Authorization", "Bearer ${auth ?: anonKey}")

    /** A valid access token, refreshed if it expires within a minute. */
    suspend fun accessToken(): String {
        val s = session ?: throw NotSignedInException()
        return if (s.expiresAt - 60 > serverNow().epochSecond) s.accessToken else refresh(s.accessToken)
    }

    /** Swaps [old] for a new token, once, however many requests ask at the same time. */
    private suspend fun refresh(old: String): String = refreshLock.withLock {
        val current = session ?: throw NotSignedInException()
        if (current.accessToken != old) return@withLock current.accessToken
        try {
            val body = JSONObject().put("refresh_token", current.refreshToken)
            val text = execute(base("/auth/v1/token?grant_type=refresh_token", null).post(body.json()).build())
            val refreshed = parseSession(JSONObject(text))
            // Signed out while we were asking: stay signed out.
            if (session?.refreshToken != current.refreshToken) throw NotSignedInException()
            saveSession(refreshed)
            refreshed.accessToken
        } catch (e: ApiException) {
            // Only a real "no" ends the session. "Too many requests" (429) or a server problem doesn't.
            if (e.status !in listOf(400, 401, 403)) throw e
            if (session?.refreshToken == current.refreshToken) {
                saveSession(null)
                AppState.sessionEnded = true
            }
            throw NotSignedInException()
        }
    }

    /** Runs a request as the signed-in user. If the server says the token is too old, gets a new one and tries once more. */
    private suspend fun asUser(build: (token: String) -> Request): String {
        val token = accessToken()
        return try {
            execute(build(token))
        } catch (e: ApiException) {
            if (e.status != 401) throw e
            execute(build(refresh(token)))
        }
    }

    private fun JSONObject.json(): RequestBody = toString().toRequestBody(JSON)
    private fun JSONArray.json(): RequestBody = toString().toRequestBody(JSON)

    private fun parseSession(o: JSONObject): Session {
        val user = o.getJSONObject("user")
        val expiresAt = if (o.has("expires_at")) o.getLong("expires_at")
        else System.currentTimeMillis() / 1000 + o.optLong("expires_in", 3600)
        return Session(
            accessToken = o.getString("access_token"),
            refreshToken = o.getString("refresh_token"),
            expiresAt = expiresAt,
            userId = user.getString("id").lowercase(),
            email = user.optString("email"),
        )
    }

    // ---------------------------------------------------------------- Auth

    suspend fun signIn(email: String, password: String): Session {
        if (Demo.on) return demoSignIn()
        val body = JSONObject().put("email", email.trim()).put("password", password)
        val text = execute(base("/auth/v1/token?grant_type=password", null).post(body.json()).build())
        return parseSession(JSONObject(text)).also { saveSession(it) }
    }

    /**
     * Creates the account. Name, phone and gender also go in the auth user's metadata (like iOS),
     * so the profile can be created later if email confirmation is on.
     * Returns the session, or null when Supabase wants the email confirmed first.
     */
    suspend fun signUp(email: String, password: String, metadata: JSONObject): Session? {
        val body = JSONObject().put("email", email.trim()).put("password", password).put("data", metadata)
        val text = execute(base("/auth/v1/signup", null).post(body.json()).build())
        val o = JSONObject(text)
        return if (o.has("access_token")) parseSession(o).also { saveSession(it) } else null
    }

    suspend fun resetPassword(email: String) {
        val body = JSONObject().put("email", email.trim())
        execute(base("/auth/v1/recover", null).post(body.json()).build())
    }

    /** The auth user (for metadata such as name/full_name from Google). */
    suspend fun authUser(): JSONObject {
        return JSONObject(asUser { token -> base("/auth/v1/user", token).get().build() })
    }

    suspend fun signOut() {
        val s = session
        saveSession(null)
        if (s != null) runCatching {
            execute(base("/auth/v1/logout", s.accessToken).post("{}".toRequestBody(JSON)).build())
        }
    }

    /** Demo mode only: a pretend session kept in memory (never saved, never sent anywhere). */
    fun demoSignIn(): Session {
        check(Demo.on)
        return Session("demo", "demo", Long.MAX_VALUE / 2, DemoBackend.ME, DemoBackend.me.email).also { session = it }
    }

    /** Forget the session locally (e.g. after the account was deleted on the server). */
    fun clearSession() { if (Demo.on) session = null else saveSession(null) }

    // Sign in with Google: OAuth + PKCE in a Custom Tab, back through lettalk://auth-callback.
    private var pkceVerifier: String?
        get() = if (::prefs.isInitialized) prefs.getString("pkce", null) else null
        set(value) { if (::prefs.isInitialized) prefs.edit().putString("pkce", value).apply() }

    fun googleSignInUrl(): Uri {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        pkceVerifier = verifier
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        return Uri.parse("$url/auth/v1/authorize").buildUpon()
            .appendQueryParameter("provider", "google")
            .appendQueryParameter("redirect_to", AUTH_CALLBACK)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "s256")
            .appendQueryParameter("prompt", "select_account")
            .build()
    }

    /** Handles lettalk://auth-callback?code=… (or an error) from the browser. */
    suspend fun completeGoogleSignIn(callback: Uri): Session {
        if (callback.getQueryParameter("error") == "access_denied") throw Exception(t("Google sign-in was cancelled."))
        if (callback.getQueryParameter("error") != null) throw Exception(t("Please try Sign in with Google again."))
        val code = callback.getQueryParameter("code") ?: throw Exception(t("Google sign-in was cancelled."))
        val verifier = pkceVerifier ?: throw Exception(t("Please try Sign in with Google again."))
        val body = JSONObject().put("auth_code", code).put("code_verifier", verifier)
        val text = execute(base("/auth/v1/token?grant_type=pkce", null).post(body.json()).build())
        pkceVerifier = null
        return parseSession(JSONObject(text)).also { saveSession(it) }
    }

    // ---------------------------------------------------------------- Database (PostgREST)

    /** GET /rest/v1/<table>?<query>. `query` is a list of (name, value) pairs, values unencoded. */
    suspend fun select(table: String, vararg query: Pair<String, String>): JSONArray {
        val u = "$url/rest/v1/$table".toHttpUrl().newBuilder()
        query.forEach { (k, v) -> u.addQueryParameter(k, v) }
        return JSONArray(asUser { token ->
            Request.Builder().url(u.build())
                .header("apikey", anonKey).header("Authorization", "Bearer $token")
                .get().build()
        })
    }

    suspend fun insert(table: String, row: JSONObject, onConflict: String? = null, ignoreDuplicates: Boolean = false, merge: Boolean = false) {
        val u = "$url/rest/v1/$table".toHttpUrl().newBuilder()
        onConflict?.let { u.addQueryParameter("on_conflict", it) }
        val prefer = buildList {
            add("return=minimal")
            if (ignoreDuplicates) add("resolution=ignore-duplicates")
            else if (merge) add("resolution=merge-duplicates")
        }.joinToString(",")
        asUser { token ->
            Request.Builder().url(u.build())
                .header("apikey", anonKey).header("Authorization", "Bearer $token")
                .header("Prefer", prefer)
                .post(row.json()).build()
        }
    }

    suspend fun update(table: String, values: JSONObject, vararg filters: Pair<String, String>) {
        val u = "$url/rest/v1/$table".toHttpUrl().newBuilder()
        filters.forEach { (k, v) -> u.addQueryParameter(k, v) }
        asUser { token ->
            Request.Builder().url(u.build())
                .header("apikey", anonKey).header("Authorization", "Bearer $token")
                .header("Prefer", "return=minimal")
                .patch(values.json()).build()
        }
    }

    suspend fun delete(table: String, vararg filters: Pair<String, String>) {
        val u = "$url/rest/v1/$table".toHttpUrl().newBuilder()
        filters.forEach { (k, v) -> u.addQueryParameter(k, v) }
        asUser { token ->
            Request.Builder().url(u.build())
                .header("apikey", anonKey).header("Authorization", "Bearer $token")
                .header("Prefer", "return=minimal")
                .delete().build()
        }
    }

    /** POST /rest/v1/rpc/<fn>. Returns the raw JSON text ("" for void functions). */
    suspend fun rpc(fn: String, params: JSONObject): String {
        return asUser { token -> base("/rest/v1/rpc/$fn", token).post(params.json()).build() }
    }

    // ---------------------------------------------------------------- Edge Functions

    /** POST /functions/v1/<name> with the user's JWT, like iOS `Backend.call`. */
    suspend fun function(name: String, body: JSONObject = JSONObject()): JSONObject {
        val text = asUser { token -> base("/functions/v1/$name", token).post(body.json()).build() }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    // ---------------------------------------------------------------- Storage

    suspend fun upload(bucket: String, path: String, bytes: ByteArray, contentType: String, upsert: Boolean = false) {
        asUser { token ->
            base("/storage/v1/object/$bucket/${encodePath(path)}", token)
                .header("x-upsert", upsert.toString())
                .post(bytes.toRequestBody(contentType.toMediaType())).build()
        }
    }

    /** A signed URL that works for `seconds` (private buckets: chat-files, chat-audio, profile-photos). */
    suspend fun signedUrl(bucket: String, path: String, seconds: Int = 3600): String {
        val body = JSONObject().put("expiresIn", seconds)
        val text = asUser { token -> base("/storage/v1/object/sign/$bucket/${encodePath(path)}", token).post(body.json()).build() }
        val signed = JSONObject(text).optString("signedURL", JSONObject(text).optString("signedUrl"))
        return if (signed.startsWith("http")) signed else "$url/storage/v1$signed"
    }

    suspend fun list(bucket: String, prefix: String): List<String> {
        val body = JSONObject().put("prefix", prefix).put("limit", 100).put("offset", 0)
        val arr = JSONArray(asUser { token -> base("/storage/v1/object/list/$bucket", token).post(body.json()).build() })
        return (0 until arr.length()).mapNotNull { arr.getJSONObject(it).optString("name").ifBlank { null } }
    }

    suspend fun remove(bucket: String, paths: List<String>) {
        if (paths.isEmpty()) return
        val body = JSONObject().put("prefixes", JSONArray(paths))
        asUser { token -> base("/storage/v1/object/$bucket", token).delete(body.json()).build() }
    }

    private fun encodePath(path: String) = path.split("/").joinToString("/") { Uri.encode(it) }
}
