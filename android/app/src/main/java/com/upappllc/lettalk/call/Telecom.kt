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
        val c = connection ?: return false
        return runCatching {
            c.setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE)
            true
        }.getOrDefault(false)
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
        val c = CallManager.call ?: return
        IncomingCallNotifier.show(c.otherName, c.isVideo, c.id)
    }

    /** Tell the system the call was (un)muted from the Let Talk screen. */
    fun onMuteFromApp(muted: Boolean) {
        // Self-managed connections report mute through their audio state; nothing else to do here.
    }

    override fun onAnswer() { CallManager.answer() }
    override fun onAnswer(videoState: Int) { CallManager.answer() }
    override fun onReject() { CallManager.decline() }
    override fun onDisconnect() { CallManager.hangUp() }
    override fun onAbort() { CallManager.hangUp() }

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(state: CallAudioState?) {
        state ?: return
        CallManager.onSystemAudioRoute(state.route == CallAudioState.ROUTE_SPEAKER)
        CallManager.onSystemMute(state.isMuted)
    }
}

class LetTalkConnectionService : ConnectionService() {
    private fun create(request: ConnectionRequest?, incoming: Boolean): Connection {
        val callId = Telecom.callIdOf(request) ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        // The call may already have ended before Telecom got here.
        if (CallManager.status in setOf(CallStatus.Idle, CallStatus.Ended, CallStatus.Failed)) {
            return Connection.createCanceledConnection()
        }
        val name = request?.extras?.getString("name") ?: CallManager.call?.otherName ?: "Let Talk"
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
