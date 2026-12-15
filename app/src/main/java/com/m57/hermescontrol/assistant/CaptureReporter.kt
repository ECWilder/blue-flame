package com.m57.hermescontrol.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.m57.hermescontrol.R

private const val TAG = "HermesAssistant"
private const val CHANNEL_ID = "hermes_capture_diag"
private const val CHANNEL_NAME = "Assistant capture diagnostics"
private const val NOTIFICATION_ID = 7301

/**
 * Says out loud what the assistant capture actually did, on the device itself.
 *
 * The capture path has one recurring failure mode: it does nothing, silently. Log lines exist, but
 * reading them needs `adb logcat`, and the phone is often away from a machine that can run adb —
 * which is exactly when the question matters. So every branch reports through two channels that
 * need no cable and no wifi:
 *
 * - a **toast**, which is visible the instant the app comes to the front, and vanishes;
 * - a **notification**, which survives if the toast is missed and can be screenshotted later.
 *
 * Two channels on purpose: a toast can be suppressed while the app is in the background, and a
 * notification can be suppressed when POST_NOTIFICATIONS has not been granted. Either one landing
 * is enough to name the branch.
 *
 * Nothing captured from the screen is ever included here — only counts and branch names. A
 * notification sits on the lock screen, so it must never carry a preview of what was on screen.
 */
internal object CaptureReporter {
    fun report(
        context: Context,
        message: String,
    ) {
        Log.i(TAG, "DIAG $message")
        toast(context, message)
        notification(context, message)
    }

    private fun toast(
        context: Context,
        message: String,
    ) {
        try {
            Toast.makeText(context, "capture: $message", Toast.LENGTH_LONG).show()
        } catch (t: Throwable) {
            // A toast that cannot show must not take the capture down with it; the notification
            // and the log line are still standing.
            Log.e(TAG, "diag toast failed", t)
        }
    }

    private fun notification(
        context: Context,
        message: String,
    ) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "What the assistant screen capture did on the last invocation"
                    },
                )
            }
            // Built in statements rather than as one fluent chain: standard:chain-method-continuation
            // rejects the fluent form here, and the result is identical at runtime.
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            builder.setSmallIcon(R.drawable.ic_notification)
            builder.setContentTitle("Assistant capture")
            builder.setContentText(message)
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(message))
            builder.setAutoCancel(true)
            val notification = builder.build()
            manager.notify(NOTIFICATION_ID, notification)
        } catch (t: Throwable) {
            Log.e(TAG, "diag notification failed", t)
        }
    }
}
