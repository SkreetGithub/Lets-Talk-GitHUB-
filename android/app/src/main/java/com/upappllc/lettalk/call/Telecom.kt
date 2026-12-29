package com.upappllc.lettalk.call

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupStatus

/**
 * Android's own call system (Telecom, "self-managed" ConnectionService): Let Talk calls are real
 * calls to the phone, so Bluetooth headsets, car kits and headset buttons can answer/hang up, the
 * system routes audio (earpiece, speaker, Bluetooth), other apps pause, and calls appear in the
 * phone's call log (Android 11+). Let Talk still shows its own call screen (self-managed apps must).
 *
 * Everything here is best effort: if Telecom refuses (old phone, permission), the call goes on
 * exactly as before without it.
 */
object Telecom {
    private const val TAG = "LetTalkTelecom"
    private const val SCHEME = "lettalk"
    private lateinit var appContext: Context
    private var handle: PhoneAccountHandle? = null

    @Volatile
    var connection: LetTalkConnection? = null
        internal set

    private val telecom: TelecomManager? get() = appContext.getSystemService(TelecomManager::class.java)

    fun init(context: Context) {
        appContext = context.applicationContext
        register()
    }

    /**
     * Also before every call, not only at the start: on Android 11 the call system once didn't know Let Talk any more and refused the call
     * ("placeCall: … CALL_PHONE", run 52422915854); probably forgotten when the app was installed over an older one. The call itself went on,
     * but without Bluetooth and car buttons.
     */
    private fun register() {
        runCatching {
            val h = PhoneAccountHandle(ComponentName(appContext, LetTalkConnectionService::class.java), "lettalk")
            val extras = Bundle()
            if (Build.VERSION.SDK_INT >= 30) extras.putBoolean(PhoneAccount.EXTRA_LOG_SELF_MANAGED_CALLS, true)
            val account = PhoneAccount.builder(h, "Let Talk")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED or PhoneAccount.CAPABILITY_VIDEO_CALLING)
                .setSupportedUriSchemes(listOf(SCHEME))
                .setExtras(extras)
                .build()
            telecom?.registerPhoneAccount(account)
            handle = h
        }.onFailure { Log.w(TAG, "phone account not registered", it) }
    }

    private fun address(callId: String): Uri = Uri.fromParts(SCHEME, callId, null)

    fun reportIncoming(callId: String, name: String, video: Boolean) {
        if (Demo.on) return
        register()
        val h = handle ?: return
        runCatching {
            val tm = telecom ?: return
            if (Build.VERSION.SDK_INT >= 26 && !tm.isIncomingCallPermitted(h)) return
            val extras = Bundle().apply {
                putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, address(callId))
                putString("name", name)
                putInt(TelecomManager.EXTRA_INCOMING_VIDEO_STATE, if (video) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY)
            }
            tm.addNewIncomingCall(h, extras)
        }.onFailure { Log.w(TAG, "incoming not reported", it) }
    }

    fun placeOutgoing(callId: String, name: String, video: Boolean) {
        if (Demo.on) return
        register()
        val h = handle ?: return
        runCatching {
            val extras = Bundle().apply {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, h)
                putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, if (video) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY)
                putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, Bundle().apply { putString("name", name) })
            }
            telecom?.placeCall(address(callId), extras)
        }.onFailure { Log.w(TAG, "outgoing not placed", it) }
    }

    fun setActive() { runCatching { connection?.setActive() } }

    fun ended(missedOrRejected: Boolean = false) {
        val c = connection ?: return
        connection = null
        runCatching {
            c.setDisconnected(DisconnectCause(if (missedOrRejected) DisconnectCause.MISSED else DisconnectCause.LOCAL))
            c.destroy()
        }
    }

    /** Speaker on/off through Telecom while it owns the call's audio; false if there's no call. */
    @Suppress("DEPRECATION")
    fun setSpeaker(on: Boolean): Boolean {
        wantSpeaker = on
        val c = connection ?: return false
        return runCatching {
            c.setAudioRoute(routeFor(on, c.callAudioState?.supportedRouteMask ?: 0))
            true
        }.getOrDefault(false)
    }

    /** What the person chose on the call screen or in Settings; Android's call system only takes it once it knows the call. */
    @Volatile
    internal var wantSpeaker = false

    /** Speaker off means back to the headset that is connected (cable first, then Bluetooth), and only without one to the ear. */
    @Suppress("DEPRECATION")
    internal fun routeFor(speaker: Boolean, available: Int): Int = when {
        speaker -> CallAudioState.ROUTE_SPEAKER
        available and CallAudioState.ROUTE_WIRED_HEADSET != 0 -> CallAudioState.ROUTE_WIRED_OR_EARPIECE
        available and CallAudioState.ROUTE_BLUETOOTH != 0 -> CallAudioState.ROUTE_BLUETOOTH
        else -> CallAudioState.ROUTE_WIRED_OR_EARPIECE
    }

    internal fun callIdOf(request: ConnectionRequest?): String? =
        request?.address?.takeIf { it.scheme == SCHEME }?.schemeSpecificPart
}

class LetTalkConnection(val callId: String) : Connection() {
    init {
        connectionProperties = PROPERTY_SELF_MANAGED
        audioModeIsVoip = true
        connectionCapabilities = CAPABILITY_MUTE
    }

    /** Self-managed apps show their own ringing UI: our full-screen call notification. */
    override fun onShowIncomingCallUi() {
        if (group && (GroupCallManager.status != GroupStatus.Incoming || "group:${GroupCallManager.callId}" != callId)) return      // the same for a group call
        if (group) { IncomingCallNotifier.show(GroupCallManager.hostName, GroupCallManager.kind == "video", callId); return }
        val c = CallManager.call ?: return
        if (c.id != callId || CallManager.status != CallStatus.Incoming) return     // answered or over before Android got here
        IncomingCallNotifier.show(c.otherName, c.isVideo, c.id)
    }

    /** Tell the system the call was (un)muted from the Let Talk screen. */
    fun onMuteFromApp(muted: Boolean) {
        // Self-managed connections report mute through their audio state; nothing else to do here.
    }

    private val group get() = callId.startsWith("group:")
    private var systemMuted = false
    private var settled = false
    private var corrections = 0

    override fun onAnswer() { if (group) GroupCallManager.accept(false) else CallManager.answer() }
    override fun onAnswer(videoState: Int) {
        if (group) GroupCallManager.accept(videoState != VideoProfile.STATE_AUDIO_ONLY) else CallManager.answer()
    }
    override fun onReject() { if (group) GroupCallManager.decline() else CallManager.decline() }
    override fun onDisconnect() { if (group) GroupCallManager.leave() else CallManager.hangUp() }
    override fun onAbort() { if (group) GroupCallManager.leave() else CallManager.hangUp() }

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(state: CallAudioState?) {
        state ?: return
        val speaker = state.route == CallAudioState.ROUTE_SPEAKER
        Log.i("LetTalkTelecom", "sound goes to ${state.route} of ${state.supportedRouteMask}, speaker wanted: ${Telecom.wantSpeaker}")
        // Chosen before Android knew the call ("Start Calls on Speaker", a video call): it starts at the ear and has to be told.
        // With a headset the sound stays there. After that, what Android or the car says counts.
        if (!settled && Telecom.wantSpeaker && state.route == CallAudioState.ROUTE_EARPIECE && corrections++ < 3) {
            setAudioRoute(CallAudioState.ROUTE_SPEAKER)
            return
        }
        if (getState() == STATE_ACTIVE) settled = true
        if (group) GroupCallManager.onSystemAudioRoute(speaker) else CallManager.onSystemAudioRoute(speaker)
        // Android also calls this when only the route changes (headset plugged in). Muting on the Let Talk
        // screen isn't known to the system, so only a real change of the system's own mute counts;
        // otherwise plugging in a headset would switch a muted microphone back on.
        if (state.isMuted == systemMuted) return
        systemMuted = state.isMuted
        if (group) GroupCallManager.onSystemMute(state.isMuted) else CallManager.onSystemMute(state.isMuted)
    }
}

class LetTalkConnectionService : ConnectionService() {
    private fun create(request: ConnectionRequest?, incoming: Boolean): Connection {
        val callId = Telecom.callIdOf(request) ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        // The call may already have ended before Telecom got here.
        val isGroup = callId.startsWith("group:")
        if (if (isGroup) !GroupCallManager.isBusy else CallManager.status in setOf(CallStatus.Idle, CallStatus.Ended, CallStatus.Failed) || CallManager.call?.id != callId) {
            return Connection.createCanceledConnection()
        }
        val name = request?.extras?.getString("name") ?: (if (isGroup) GroupCallManager.hostName else CallManager.call?.otherName) ?: "Let Talk"
        val c = LetTalkConnection(callId)
        c.setAddress(request?.address, TelecomManager.PRESENTATION_ALLOWED)
        c.setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
        c.videoState = request?.videoState ?: VideoProfile.STATE_AUDIO_ONLY
        if (incoming) c.setRinging() else c.setDialing()
        Telecom.connection = c
        if (CallManager.status == CallStatus.Connected) c.setActive()
        return c
    }

    override fun onCreateIncomingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection =
        create(request, incoming = true)

    override fun onCreateOutgoingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection =
        create(request, incoming = false)

    override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        Log.w("LetTalkTelecom", "incoming connection refused by the system (busy?)")
    }

    override fun onCreateOutgoingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        Log.w("LetTalkTelecom", "outgoing connection refused by the system")
    }
}
