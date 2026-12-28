package com.upappllc.lettalk

import android.app.Application
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.IncomingCallNotifier
import com.upappllc.lettalk.call.LiveTranslation
import com.upappllc.lettalk.call.Telecom
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupTranslation
import com.upappllc.lettalk.ready.ReadyService
import com.upappllc.lettalk.call.VoicePlayer
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.ui.L10n
import com.upappllc.lettalk.data.MessageTranslator
import com.upappllc.lettalk.data.Outbox
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.TranslatorStore

class LetTalkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Supa.init(this)
        AppState.init(this)
        L10n.use(L10n.wrap(this, AppState.language))      // notifications, before any screen was opened
        MessageTranslator.init(this)
        Outbox.init(this)
        TranslatorStore.init(this)
        CallManager.init(this)
        LiveTranslation.init(this)
        VoicePlayer.init(this)
        IncomingCallNotifier.init(this)
        Telecom.init(this)
        GroupCallManager.init(this)
        GroupTranslation.init(this)
        ReadyService.start(this)
    }
}
