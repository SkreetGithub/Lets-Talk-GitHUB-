package com.upappllc.lettalk

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull

/** Heads-up first (it goes away by itself), else the notification shade. */
internal fun tapOnTheNotification(label: String, shot: (String) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val device = UiDevice.getInstance(instrumentation)
    val context = instrumentation.targetContext
    // Android 15 and 16 put an icon and invisible marks inside the text; there the plain word is the description (seen in run 52165545903).
    val b = if (android.os.Build.VERSION.SDK_INT >= 35) By.desc(java.util.regex.Pattern.compile("(?i)$label"))
        else By.text(java.util.regex.Pattern.compile("(?is).*\\b$label\\b.*"))
    if (device.wait(Until.hasObject(b), 3_000) != true) device.openNotification()
    Thread.sleep(1_500)
    if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
    val found = device.wait(Until.findObject(b), 10_000)
    shot("08_notification_$label")
    if (found != null) {
        android.util.Log.w("LetTalkDump", "$label: tapped with a finger")
        (device.findObject(b) ?: found).click()
        return
    }
    // Not found: say what it does find, then do what the button does.
    val dump = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString()
    Regex("<node [^>]*>").findAll(dump).map { it.value }.filter { Regex("(?i)(text|content-desc)=\"[^\"]+\"").containsMatchIn(it) || it.contains("action") }
        .take(60).forEach { android.util.Log.w("LetTalkDump", it.replace(Regex("(checkable|checked|clickable|enabled|focusable|focused|scrollable|long-clickable|password|selected|index|NAF)=\"[^\"]*\" ?"), "")) }
    val n = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.first { it.id == 4202 }.notification
    @Suppress("DEPRECATION")
    val action = n.actions?.firstOrNull { it.title.toString().contains(label, true) }?.actionIntent
        ?: n.extras.getParcelable<android.app.PendingIntent>("android.${label}Intent")
    assertNotNull("the $label button does something", action)
    android.util.Log.w("LetTalkDump", "$label: NOT tapped, its own action was sent")
    val options = if (android.os.Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic()
        .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
    action!!.send(context, 0, null, null, null, null, options)
    device.executeShellCommand("cmd statusbar collapse")
}

/** The "Missed call" notifications that are up: name to text. */
internal fun missedCalls(): List<Pair<String, String>> =
    InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.app.NotificationManager::class.java).activeNotifications
        .filter { it.id == 4204 }.map { it.notification.extras.getCharSequence("android.title").toString() to it.notification.extras.getCharSequence("android.text").toString() }

internal fun forgetMissedCalls() = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.app.NotificationManager::class.java)
    .let { m -> m.activeNotifications.filter { it.id == 4204 }.forEach { m.cancel(it.tag, it.id) } }

/** A phone locked with a PIN and its screen off, Let Talk in the background. Always unlocked again: every other test needs that. */
internal fun onALockedPhone(until: (String, () -> Boolean) -> Unit, test: (android.app.KeyguardManager) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val device = UiDevice.getInstance(instrumentation)
    val keys = instrumentation.targetContext.getSystemService(android.app.KeyguardManager::class.java)
    fun say(command: String) = android.util.Log.w("LetTalkDump", "$command: " + device.executeShellCommand(command).trim())
    try {
        say("locksettings set-pin 1234")
        until("the phone has a PIN") { keys.isDeviceSecure }
        device.pressHome()
        until("Let Talk is in the background") { !com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground }
        device.sleep()
        until("locked, screen off") { !device.isScreenOn && keys.isDeviceLocked }
        test(keys)
    } finally {
        say("locksettings clear --old 1234")
        // Without a PIN Android still shows a lock screen to swipe away, and "dismiss-keyguard" alone didn't remove it: every later
        // test then looked at the lock screen (run 52406309877). So switch it off, and off and on again makes that count.
        say("locksettings set-disabled true")
        for (n in 1..4) {
            device.wakeUp()
            say("wm dismiss-keyguard")
            val end = System.currentTimeMillis() + 5_000
            while (keys.isKeyguardLocked && System.currentTimeMillis() < end) Thread.sleep(200)
            if (!keys.isKeyguardLocked) break
            device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5, device.displayWidth / 2, device.displayHeight / 5, 20)
            Thread.sleep(1_500)
            if (!keys.isKeyguardLocked) break
            device.sleep()
            Thread.sleep(2_000)
        }
        android.util.Log.w("LetTalkDump", "unlocked again: secure=${keys.isDeviceSecure} locked=${keys.isKeyguardLocked}")
        device.pressHome()
    }
}

/** The screen is switched on: Let Talk must not be seen, not even for a moment. */
internal fun wakeUpAndLetTalkStaysHidden() {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    device.wakeUp()
    val end = System.currentTimeMillis() + 3_000
    while (System.currentTimeMillis() < end) {
        org.junit.Assert.assertFalse("Let Talk over the lock screen without a call", com.upappllc.lettalk.call.IncomingCallNotifier.appInForeground)
        Thread.sleep(20)
    }
}
