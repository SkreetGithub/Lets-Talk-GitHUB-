package com.upappllc.lettalk.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.Toast

/**
 * Opens something outside Let Talk (photo picker, browser, share sheet). Phones without an app for it
 * throw, which used to close Let Talk (found Dec 27 on a phone with no photo picker): say so instead.
 */
fun openSafely(context: Context, open: () -> Unit) {
    runCatching(open).onFailure {
        Log.w("LetTalk", "nothing on this phone can open this", it)
        Toast.makeText(context, t("No app on this phone can open this."), Toast.LENGTH_LONG).show()
    }
}

/** Let Talk's page in the phone's Settings: after "Don't allow" twice, Android never asks again and this is the only way. */
fun openAppSettings(context: Context) = openSafely(context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
