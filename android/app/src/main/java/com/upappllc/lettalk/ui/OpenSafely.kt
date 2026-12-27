package com.upappllc.lettalk.ui

import android.content.Context
import android.util.Log
import android.widget.Toast

/**
 * Opens something outside Let Talk (photo picker, browser, share sheet). Phones without an app for it
 * throw, which used to close Let Talk (found Dec 27 on a phone with no photo picker): say so instead.
 */
fun openSafely(context: Context, open: () -> Unit) {
    runCatching(open).onFailure {
        Log.w("LetTalk", "nothing on this phone can open this", it)
        Toast.makeText(context, "No app on this phone can open this.", Toast.LENGTH_LONG).show()
    }
}
