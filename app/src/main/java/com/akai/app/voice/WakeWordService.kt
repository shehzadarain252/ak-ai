package com.akai.app.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.akai.app.MainActivity
import com.akai.app.R
import com.akai.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * "Hey AK" wake-word listener.
 *
 * HONEST LIMITATION (also in README): Android has no public hotword
 * engine. This service keeps the normal speech recognizer running in a
 * loop and watches every recognized phrase for "hey ak" / "hey a k".
 * That means:
 *  - It only works while the phone is awake and the service is running.
 *  - It uses more battery than a hardware hotword (the mic stays open).
 *  - It needs internet for the recognizer, like normal speech input.
 * When it hears the wake phrase it posts a notification; tapping it
 * opens AK AI and starts listening immediately.
 *
 * The service runs ONLY while the user enables "Hey AK" in Settings,
 * and it stops the moment the toggle is switched off.
 */
class WakeWordService : Service() {

    companion object {
        const val ACTION_WAKE_WORD = "com.akai.app.WAKE_WORD"
        const val CHANNEL_ID = "ak_ai_wake_word"
        const val NOTIFICATION_ID = 1001
        private const val WAKE_NOTIFICATION_ID = 1002

        fun start(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var speechManager: SpeechManager? = null
    private var languageTag: String = "en-US"
    private var running = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification("Listening for “Hey AK”…")
        // The 3-arg startForeground with a service type needs API 29+;
        // older devices use the 2-arg call (the manifest attribute is
        // ignored there).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        scope.launch {
            val settings = SettingsStore(applicationContext)
            languageTag = resolveLanguage(settings.language.first())
            startLoop()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        speechManager?.stopListening()
        speechManager = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun resolveLanguage(tag: String): String {
        if (tag != "auto") return tag
        val locale = Locale.getDefault()
        val deviceTag = locale.toLanguageTag()
        // Prefer the device locale; fall back to US English.
        return if (deviceTag.isNotBlank()) deviceTag else "en-US"
    }

    private fun startLoop() {
        if (running) return
        running = true
        val manager = SpeechManager(applicationContext)
        speechManager = manager
        manager.listener = object : SpeechManager.Listener {
            override fun onReady() {}
            override fun onPartial(text: String) { checkWake(text) }
            override fun onFinal(text: String) {
                if (!checkWake(text)) restartListening()
            }

            override fun onRmsChanged(rmsDb: Float) {}
            override fun onError(message: String) {
                // Timeouts and no-match are normal in a listening loop:
                // just start again. Other errors also retry — the service
                // only stops when the user switches the toggle off.
                if (running) restartListening()
            }
        }
        manager.startListening(languageTag)
    }

    private fun restartListening() {
        if (!running) return
        // Small delay so the recognizer is fully released before restart.
        android.os.Handler(mainLooper).postDelayed({
            if (running) speechManager?.startListening(languageTag)
        }, 400)
    }

    /** Returns true when the wake phrase was heard. */
    private fun checkWake(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        val heard = lower.contains("hey ak") ||
            lower.contains("hey a k") ||
            lower.contains("hey ak ai") ||
            lower.contains("ok ak")
        if (!heard) return false
        onWakeWordHeard()
        return true
    }

    private fun onWakeWordHeard() {
        // Stop listening for a moment and tell the user (and the app).
        speechManager?.stopListening()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_AUTO_LISTEN, true)
        }
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AK AI")
            .setContentText("Heard “Hey AK” — tap to talk.")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(WAKE_NOTIFICATION_ID, notification)

        // Also broadcast so the app can react if it is already open.
        sendBroadcast(Intent(ACTION_WAKE_WORD).setPackage(packageName))

        // Resume the listening loop after a short pause.
        android.os.Handler(mainLooper).postDelayed({
            if (running) speechManager?.startListening(languageTag)
        }, 2000)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hey AK listener",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows while AK AI listens for the wake word “Hey AK”."
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AK AI")
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
