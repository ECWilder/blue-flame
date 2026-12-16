package com.m57.hermescontrol.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.m57.hermescontrol.R
import com.m57.hermescontrol.share.IncomingShare
import com.m57.hermescontrol.share.ShareInbox

private const val TAG = "HermesAssistant"
private const val CHANNEL_ID = "hermes_capture_diag"
private const val CHANNEL_NAME = "Assistant capture diagnostics"
private const val NOTIFICATION_ID = 7301

/**
 * Stamped into every report so one glance names the build it came from.
 *
 * This app cannot be identified any other way from the outside: debug APKs here are not reproducible
 * and land on identical byte sizes across different commits, and the `.dev` flavour reports the same
 * `1.0-dev-dev` version string for every build. Without a stamp, "the new code did not run" and "the
 * message did not appear" are indistinguishable. Bump on every change to these diagnostics.
 */
internal const val BUILD_TAG = "b10"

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
        val stamped = "[$BUILD_TAG] $message"
        Log.i(TAG, "DIAG $stamped")
        // No toast, no notification: the log is the channel now that adb works, and a half-dozen
        // toasts per press reads as spam. One staged line still goes to the composer from
        // reportAndStage, which is where it is useful to the person holding the phone.
    }

    /**
     * A report that also parks itself in the composer, for the branches where the capture produced
     * nothing to show.
     *
     * A toast lives three seconds and a notification tray keeps only the newest, so neither is
     * something the owner can read back later. Text parked in the composer survives, can be
     * screenshotted at leisure, and proves a second thing for free: that the composer's staging lane
     * works at all. Only used when the capture yielded nothing, so the composer never carries
     * diagnostic noise in place of a real capture.
     */
    fun reportAndStage(
        context: Context,
        message: String,
    ) {
        report(context, message)
        try {
            ShareInbox.offer(IncomingShare(text = "[assistant capture $BUILD_TAG] $message"))
        } catch (t: Throwable) {
            Log.e(TAG, "diag staging failed", t)
        }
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
